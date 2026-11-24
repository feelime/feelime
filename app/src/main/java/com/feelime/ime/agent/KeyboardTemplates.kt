package com.feelime.ime.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * AI 定制键盘的起始模板。
 *
 * v2 直出键盘没有拼音/候选引擎，所以“从标准键盘复制”只复制键位排列：
 * T9 点按输出数字、长按选字母；26 键点按小写、上滑大写；14 键整键只发
 * 组代表字母，其余字母在长按弹层里选。模板生成的布局与安装器走同一份
 * 校验，避免预览能跑、装包被拒。
 */
object KeyboardTemplates {
    const val BLANK = "blank"
    const val T9 = "t9"
    const val QWERTY = "qwerty"
    const val COPY = "copy"
    const val PINYIN26 = "pinyin26"
    const val PINYIN14 = "pinyin14"
    const val DP26 = "dp26"
    const val DP14 = "dp14"

    val kinds = setOf(BLANK, T9, QWERTY, PINYIN26, PINYIN14, DP26, DP14)
    val engineKinds = setOf(PINYIN26, PINYIN14, DP26, DP14)

    /** 分组键盘依赖随包的分组 schema/prism（组内字母映射到代表码）。 */
    const val ENGINE_BASE_PINYIN14 = "org.feelime.group14.pinyin"
    const val ENGINE_BASE_DP14 = "org.feelime.group14.doublepinyin"

    /** 草稿的输入模式："direct" / "pinyin" / "double-pinyin"。 */
    fun inputMode(kind: String): String = when (kind) {
        PINYIN26, PINYIN14 -> "pinyin"
        DP26, DP14 -> "double-pinyin"
        else -> "direct"
    }

    /** 引擎来源包：分组模板非空，26 键模板为空（直接用随包单字母 schema）。 */
    fun engineBase(kind: String): String = when (kind) {
        PINYIN14 -> ENGINE_BASE_PINYIN14
        DP14 -> ENGINE_BASE_DP14
        else -> ""
    }

    fun engineGroups(layout: JSONObject): List<String> =
        com.feelime.ime.engine.EngineKeyboardLayout.groups(layout)

    fun layout(kind: String): JSONObject = if (kind in engineKinds) {
        engineLayout(kind)
    } else {
        directLayout(kind)
    }

    private fun directLayout(kind: String): JSONObject = when (kind) {
        BLANK -> layoutOf(
            row("r1", key("k1", "待设置", action = none())),
        )
        T9 -> layoutOf(
            row("r1", t9Key(1), t9Key(2), t9Key(3)),
            row("r2", t9Key(4), t9Key(5), t9Key(6)),
            row("r3", t9Key(7), t9Key(8), t9Key(9), spaceKey(), backspaceKey(), enterKey()),
        )
        QWERTY -> layoutOf(
            row("r1", *"qwertyuiop".map { letterKey(it) }.toTypedArray()),
            row("r2", *"asdfghjkl".map { letterKey(it) }.toTypedArray()),
            row(
                "r3",
                *"zxcvbnm".map { letterKey(it) }.toTypedArray(),
                spaceKey(), backspaceKey(), enterKey(),
            ),
        )
        else -> throw AgentException("BAD_TEMPLATE", "unknown keyboard template")
    }.let { source ->
        // 模板自身也必须过安装器同款校验；模板写错时在创建阶段就暴露。
        val rows = com.feelime.ime.engine.DirectKeyboardLayout.validate(source)
        JSONObject().put("formatVersion", 2).put("rows", rows)
    }

    /** 拼音/双拼模板：字母流交给随包引擎，键面只决定分组。 */
    private fun engineLayout(kind: String): JSONObject {
        val grouped = kind == PINYIN14 || kind == DP14
        val rows = JSONArray()
        if (grouped) {
            rows.put(engineRow(listOf("qw", "er", "ty", "ui", "op")))
            rows.put(engineRow(listOf("as", "df", "gh", "jk", "l"), indent = true))
            rows.put(
                engineRow(
                    listOf("zx", "cv", "bn", "m"),
                    shift = true,
                    backspace = true,
                ),
            )
        } else {
            rows.put(engineRow("qwertyuiop".map { it.toString() }))
            rows.put(
                engineRow("asdfghjkl".map { it.toString() }, indent = true),
            )
            rows.put(
                engineRow(
                    "zxcvbnm".map { it.toString() },
                    shift = true,
                    backspace = true,
                ),
            )
        }
        val layout = JSONObject()
            .put("formatVersion", 1)
            .put("rows", rows)
        if (grouped) layout.put("alts", ENGINE_ALTS)
        return com.feelime.ime.engine.EngineKeyboardLayout.normalize(layout)
    }

    private fun engineRow(
        keys: List<String>,
        indent: Boolean = false,
        shift: Boolean = false,
        backspace: Boolean = false,
    ): JSONObject = JSONObject().put("keys", JSONArray(keys)).apply {
        if (indent) put("indent", true)
        if (shift) put("shift", true)
        if (backspace) put("backspace", true)
    }

    private val ENGINE_ALTS: JSONObject = defaultEngineAlts()

    private fun defaultEngineAlts(): JSONObject = JSONObject().apply {
        put("q", "0"); put("e", "1"); put("t", "2"); put("u", "3").put("o", "4")
        put("a", "5"); put("d", "6"); put("g", "7"); put("j", "8"); put("l", "9")
        put("z", "！"); put("c", "@"); put("b", "-"); put("m", "?")
    }

    fun defaultName(kind: String): Pair<String, String> = when (kind) {
        BLANK -> "新键盘" to "New keyboard"
        T9 -> "九宫格直出" to "T9 direct"
        QWERTY -> "26 键直出" to "QWERTY direct"
        PINYIN26 -> "26 键全拼" to "26-key Pinyin"
        PINYIN14 -> "14 键全拼" to "14-key Pinyin"
        DP26 -> "26 键双拼" to "26-key Double Pinyin"
        DP14 -> "14 键双拼" to "14-key Double Pinyin"
        else -> "新键盘" to "New keyboard"
    }

    private fun layoutOf(vararg rows: JSONObject): JSONObject =
        JSONObject().put("formatVersion", 2).put("rows", JSONArray().apply { rows.forEach { put(it) } })

    private fun row(id: String, vararg keys: JSONObject): JSONObject =
        JSONObject().put("id", id).put("keys", JSONArray().apply { keys.forEach { put(it) } })

    private fun key(id: String, label: String, action: JSONObject): JSONObject =
        JSONObject().put("id", id).put("label", label).put("tap", action)

    private fun none(): JSONObject = JSONObject().put("type", "none")

    private fun text(value: String): JSONObject =
        JSONObject().put("type", "text").put("text", value)

    private fun edit(name: String): JSONObject =
        JSONObject().put("type", "edit").put("name", name)

    /** 所有字母/数字模板都保留分词（空格）、退格、回车（v2 最多 3 行，
     *  所以并进最后一行）。 */
    private fun spaceKey(): JSONObject =
        key("k_space", "空格", text(" ")).put("width", 3)

    private fun backspaceKey(): JSONObject = key("k_backspace", "退格", edit("backspace"))

    private fun enterKey(): JSONObject = key("k_enter", "回车", edit("enter"))

    private fun letterKey(letter: Char): JSONObject =
        JSONObject()
            .put("id", "k_$letter")
            .put("label", letter.lowercaseChar().toString())
            .put("tap", text(letter.lowercaseChar().toString()))
            .put("up", text(letter.uppercaseChar().toString()))

    private fun t9Key(digit: Int): JSONObject {
        val letters = T9_GROUPS[digit].orEmpty()
        val key = JSONObject()
            .put("id", "k$digit")
            .put("label", digit.toString())
            .put("tap", text(digit.toString()))
        when {
            letters.isNotEmpty() -> {
                key.put("altText", letters.uppercase())
                key.put(
                    "hold",
                    JSONObject().put("type", "choices").put(
                        "items",
                        JSONArray().apply {
                            letters.forEach { letter ->
                                put(
                                    JSONObject()
                                        .put("id", letter.toString())
                                        .put("label", letter.toString())
                                        .put("text", letter.toString()),
                                )
                            }
                        },
                    ),
                )
            }
            digit == 1 -> {
                key.put("altText", "@#.")
                key.put(
                    "hold",
                    JSONObject().put("type", "choices").put(
                        "items",
                        JSONArray()
                            .put(choice("at", "@"))
                            .put(choice("hash", "#"))
                            .put(choice("dot", ".")),
                    ),
                )
            }
        }
        return key
    }

    private fun choice(id: String, text: String): JSONObject =
        JSONObject().put("id", id).put("label", text).put("text", text)

    private val T9_GROUPS = mapOf(
        2 to "abc",
        3 to "def",
        4 to "ghi",
        5 to "jkl",
        6 to "mno",
        7 to "pqrs",
        8 to "tuv",
        9 to "wxyz",
    )
}
