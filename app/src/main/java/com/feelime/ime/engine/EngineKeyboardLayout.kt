package com.feelime.ime.engine

import org.json.JSONArray
import org.json.JSONObject

/**
 * 拼音/双拼/九宫格键盘（引擎键盘）在 AI 草稿里的可编辑布局。
 *
 * 与直出键盘不同，这类键盘上屏的是字母，候选由 librime 按输入模式与
 * 双拼方案产生。布局只决定「哪个键发出哪几个字母」：每个键是一组
 * 1-3 个字母，点按发组首字母；26 个字母必须恰好各出现一次，否则有
 * 字母打不出来。
 *
 * 九宫格（T9）是另一种引擎键面：每个键是一组同数字的 2-4 个字母，
 * 点按发送该数字，由 T9 schema 的 xlit 还原音节。分组固定为
 * 2-9 的八组，只能调换它们在九宫格里的位置。
 *
 * 26 个单字母键可以直接引用随包 schema；分组键不只是键面：点按只发送
 * 组代表字母，引擎侧必须有一份投影到这些代表码的 prism。v3 声明式包
 * 在安装/启用时按当前词库现场生成（见 DeclarativeKeyboard），不再要求
 * 草稿指定来源包；`engineBase` 只保留为复制模板时的来源提示。
 */
object EngineKeyboardLayout {
    const val FORMAT_VERSION = 1
    // 4 行 = 自带底行（宿主不再补 123/空格/中英/回车）；1-3 行沿用旧语义。
    const val MAX_ROWS = 4
    const val MAX_KEYS_PER_ROW = 12
    const val MAX_GROUP = 3
    const val MAX_ALT = 8

    const val MODE_T9 = "t9"

    /** T9 九宫格的八组字母（2-9 键），组内字母同属一个数字。 */
    val T9_GROUPS = listOf("abc", "def", "ghi", "jkl", "mno", "pqrs", "tuv", "wxyz")

    data class Normalized(val rows: JSONArray, val alts: JSONObject, val keyOptions: JSONObject)

    fun validate(layout: JSONObject, mode: String = "pinyin"): Normalized {
        val maxGroup = if (mode == MODE_T9) 4 else MAX_GROUP
        rejectUnknown(layout, setOf("formatVersion", "rows", "alts", "keyOptions"), "layout")
        if (layout.opt("formatVersion") != FORMAT_VERSION) {
            throw AddonException("BAD_LAYOUT", "layout formatVersion must be 1")
        }
        val rows = layout.optJSONArray("rows")
            ?: throw AddonException("BAD_LAYOUT", "layout rows are missing")
        if (rows.length() !in 1..MAX_ROWS) {
            throw AddonException("BAD_LAYOUT", "layout has an unsupported row count")
        }
        val letters = HashMap<Char, String>()
        val reps = HashSet<Char>()
        val groupsOut = ArrayList<String>()
        val keyIds = HashSet<String>()
        val rowsOut = JSONArray()
        for (r in 0 until rows.length()) {
            val row = rows.optJSONObject(r)
                ?: throw AddonException("BAD_LAYOUT", "row $r is not an object")
            rejectUnknown(row, setOf("keys", "indent", "shift", "backspace"), "row $r")
            val keys = row.optJSONArray("keys")
                ?: throw AddonException("BAD_LAYOUT", "row $r has no keys")
            if (keys.length() !in 1..MAX_KEYS_PER_ROW) {
                throw AddonException("BAD_LAYOUT", "row $r has an unsupported key count")
            }
            val keysOut = JSONArray()
            for (k in 0 until keys.length()) {
                val raw = keys.opt(k)
                if (raw is JSONObject) {
                    // 混排的直出键（emoji、短语、系统键）：不参与字母
                    // 覆盖与 prism 投影，动作语义与 v2 直出键一致。
                    if (mode == MODE_T9) {
                        throw AddonException(
                            "BAD_LAYOUT",
                            "T9 layouts only accept letter groups",
                        )
                    }
                    keysOut.put(
                        DirectKeyboardLayout.validateKey(
                            raw,
                            keyIds,
                            "row $r key $k",
                            allowShift = false,
                        ),
                    )
                    continue
                }
                if (raw !is String) {
                    throw AddonException(
                        "BAD_LAYOUT",
                        "row $r key $k must be a letter group or a key object",
                    )
                }
                if (raw.length !in 1..maxGroup) {
                    throw AddonException("BAD_LAYOUT", "row $r key $k must be 1-$maxGroup letters")
                }
                for (c in raw) {
                    if (c !in 'a'..'z') {
                        throw AddonException("BAD_LAYOUT", "row $r key $k must use a-z")
                    }
                    if (letters.put(c, raw) != null) {
                        throw AddonException("BAD_LAYOUT", "letter $c appears more than once")
                    }
                }
                reps.add(raw[0])
                groupsOut += raw
                keysOut.put(raw)
            }
            val out = JSONObject().put("keys", keysOut)
            for (flag in listOf("indent", "shift", "backspace")) {
                if (row.has(flag)) {
                    if (row.opt(flag) !is Boolean) {
                        throw AddonException("BAD_LAYOUT", "row $r $flag must be a boolean")
                    }
                    out.put(flag, row.optBoolean(flag))
                }
            }
            rowsOut.put(out)
        }
        if (letters.size != 26) {
            throw AddonException("BAD_LAYOUT", "layout must cover a-z exactly once")
        }
        if (mode == MODE_T9 && groupsOut.sorted() != T9_GROUPS.sorted()) {
            throw AddonException(
                "BAD_LAYOUT",
                "T9 layout must use the eight digit groups; only their positions can change",
            )
        }
        val altsOut = JSONObject()
        layout.optJSONObject("alts")?.let { alts ->
            val entries = ArrayList<Pair<String, String>>()
            val keys = alts.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = alts.opt(key)
                if (value !is String || value.isEmpty() || value.length > MAX_ALT ||
                    key.length != 1 || key[0] !in reps
                ) {
                    throw AddonException("BAD_LAYOUT", "invalid key alt $key")
                }
                if (value.any { Character.isISOControl(it.code) }) {
                    throw AddonException("BAD_LAYOUT", "key alt $key has a control character")
                }
                entries.add(key to value)
            }
            // 固定顺序，导出字节可复现。
            entries.sortedBy { it.first }.forEach { (key, value) -> altsOut.put(key, value) }
        }
        val options = if (layout.has("keyOptions")) KeyAppearance.options(layout.get("keyOptions"), reps, "keyOptions") else JSONObject()
        return Normalized(rowsOut, altsOut, options)
    }

    fun normalize(layout: JSONObject, mode: String = "pinyin"): JSONObject {
        val out = validate(layout, mode)
        return JSONObject()
            .put("formatVersion", FORMAT_VERSION)
            .put("rows", out.rows)
            .apply {
                if (out.alts.length() > 0) put("alts", out.alts)
                if (out.keyOptions.length() > 0) put("keyOptions", out.keyOptions)
            }
    }

    /** 已校验布局的分组集合（只取字母组，按行序；直出键跳过）。 */
    fun groups(layout: JSONObject): List<String> {
        val rows = layout.getJSONArray("rows")
        val out = ArrayList<String>()
        for (r in 0 until rows.length()) {
            val keys = rows.getJSONObject(r).getJSONArray("keys")
            for (k in 0 until keys.length()) {
                val value = keys.opt(k)
                if (value is String) out += value
            }
        }
        return out
    }

    private fun rejectUnknown(obj: JSONObject, allowed: Set<String>, where: String) {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in allowed) {
                throw AddonException("BAD_LAYOUT", "$where has an unknown field $key")
            }
        }
    }
}
