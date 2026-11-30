package com.feelime.ime.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * AI 定制键盘的起始模板。
 *
 * v2 直出键盘没有拼音/候选引擎，所以“从标准键盘复制”只复制键位排列：
 * 26 键点按小写、上滑大写。拼音类模板（26/14/T9）把字母流交给随包
 * 引擎：26/14 键点按发字母，T9 点按发数字、由 T9 schema 还原音节。
 * 模板生成的布局与安装器走同一份校验，避免预览能跑、装包被拒。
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
    val engineKinds = setOf(T9, PINYIN26, PINYIN14, DP26, DP14)

    /** 分组键盘依赖随包的分组 schema/prism（组内字母映射到代表码）。 */
    const val ENGINE_BASE_PINYIN14 = "org.feelime.group14.pinyin"
    const val ENGINE_BASE_DP14 = "org.feelime.group14.doublepinyin"

    /** 草稿的输入模式："direct" / "pinyin" / "double-pinyin" / "t9"。 */
    fun inputMode(kind: String): String = when (kind) {
        T9 -> "t9"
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
        // 空白模板只留一个空格键作为可编辑起点；新建页不画它的预览
        // （见 settings.js），避免把占位文案当成成品键帽。
        BLANK -> layoutOf(
            row("r1", spaceKey()),
        )
        QWERTY -> layoutOf(
            row("r1", *"qwertyuiop".map { letterKey(it) }.toTypedArray()),
            row("r2", *"asdfghjkl".map { letterKey(it) }.toTypedArray()),
            row(
                "r3",
                shiftKey(),
                *"zxcvbnm".map { letterKey(it) }.toTypedArray(),
                backspaceKey(),
            ),
            bottomRow("r4"),
        )
        else -> throw AgentException("BAD_TEMPLATE", "unknown keyboard template")
    }.let { source ->
        // 模板自身也必须过安装器同款校验；模板写错时在创建阶段就暴露。
        val rows = com.feelime.ime.engine.DirectKeyboardLayout.validate(source)
        JSONObject().put("formatVersion", 2).put("rows", rows)
    }

    /** 拼音/双拼/九宫格模板：字母流交给随包引擎，键面只决定分组。 */
    private fun engineLayout(kind: String): JSONObject {
        val grouped = kind == PINYIN14 || kind == DP14
        val rows = JSONArray()
        if (kind == T9) {
            // 八组按 3/3/2 摆成九宫格；点按发送组首字母对应的数字，
            // 组内映射由 T9 schema 的 xlit 负责。
            com.feelime.ime.engine.EngineKeyboardLayout.T9_GROUPS
                .chunked(3).forEach { rows.put(engineRow(it)) }
        } else if (grouped) {
            rows.put(engineRow(listOf("qw", "er", "ty", "ui", "op")))
            rows.put(engineRow(listOf("as", "df", "gh", "jk", "l"), indent = true))
            rows.put(
                engineRow(
                    listOf("zx", "cv", "bn", "m"),
                    shift = true,
                    backspace = true,
                ),
            )
            rows.put(bottomRow("r4", withId = false))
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
            rows.put(bottomRow("r4", withId = false))
        }
        val layout = JSONObject()
            .put("formatVersion", 1)
            .put("rows", rows)
        if (grouped) layout.put("alts", ENGINE_ALTS)
        return com.feelime.ime.engine.EngineKeyboardLayout.normalize(layout, inputMode(kind))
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
        T9 -> "九宫格全拼" to "T9 Pinyin"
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

    private fun text(value: String): JSONObject =
        JSONObject().put("type", "text").put("text", value)

    private fun edit(name: String): JSONObject =
        JSONObject().put("type", "edit").put("name", name)

    /** 四行模板自带底行，宿主不再补底行；这些按键也完全可再编辑。
     *  引擎布局的行没有 id 字段，直接键仍带全局唯一 id。 */
    private fun bottomRow(id: String, withId: Boolean = true): JSONObject {
        val keys = JSONArray().apply {
            put(key("b_sym", "123", system("symbols")).put("hold", system("numpad")))
            put(key("b_dot", ".", text(".")))
            put(spaceKey())
            put(key("b_ime", "中/英", system("imeSwitch")))
            put(key("b_enter", "回车", edit("enter")))
        }
        return JSONObject().put("keys", keys).apply {
            if (withId) put("id", id)
        }
    }

    private fun spaceKey(): JSONObject =
        key("k_space", "空格", text(" ")).put("width", 3)

    private fun backspaceKey(): JSONObject = key("k_backspace", "退格", edit("backspace"))

    private fun enterKey(): JSONObject = key("k_enter", "回车", edit("enter"))

    /** 直出 26 键的一键大写；组件在本地消费，不发给原生。 */
    private fun shiftKey(): JSONObject = key("k_shift", "⇧", edit("shift"))

    private fun system(name: String): JSONObject =
        JSONObject().put("type", "system").put("name", name)

    private fun letterKey(letter: Char): JSONObject =
        JSONObject()
            .put("id", "k_$letter")
            .put("label", letter.lowercaseChar().toString())
            .put("tap", text(letter.lowercaseChar().toString()))
            .put("altText", com.feelime.ime.engine.BuiltinKeyboardFacts.alt(letter))
            .put("up", text(com.feelime.ime.engine.BuiltinKeyboardFacts.alt(letter)))
            .put("down", text(letter.uppercaseChar().toString()))

}
