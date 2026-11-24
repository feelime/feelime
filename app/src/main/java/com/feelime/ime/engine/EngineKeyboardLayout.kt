package com.feelime.ime.engine

import org.json.JSONArray
import org.json.JSONObject

/**
 * 拼音/双拼/九宫格键盘（引擎键盘）在 AI 草稿里的可编辑布局。
 *
 * 与直出键盘不同，这类键盘上屏的是字母，候选由 librime 按输入模式与
 * 双拼方案产生。布局只决定「哪个键发出哪几个字母」：每个键是一组
 * 1-2 个字母，单击发首字母、上滑发次字母；26 个字母必须恰好各出现
 * 一次，否则有字母打不出来。
 *
 * 九宫格（T9）是另一种引擎键面：每个键是一组同数字的 2-4 个字母，
 * 点按发送该数字，由 T9 schema 的 xlit 还原音节。分组固定为
 * 2-9 的八组，只能调换它们在九宫格里的位置。
 *
 * 26 个单字母键可以直接引用随包 schema；分组键不只是键面：点按只发送
 * 组代表字母，必须由配套的分组 schema/prism（组内字母映射到代表码）
 * 才能还原音节。因此分组草稿带 `engineBase`，导出时复制随包分组包的
 * schema/prism；单字母草稿才使用 `builtin` 方案。
 */
object EngineKeyboardLayout {
    const val FORMAT_VERSION = 1
    const val MAX_ROWS = 3
    const val MAX_KEYS_PER_ROW = 12
    const val MAX_GROUP = 2
    const val MAX_ALT = 8

    const val MODE_T9 = "t9"

    /** T9 九宫格的八组字母（2-9 键），组内字母同属一个数字。 */
    val T9_GROUPS = listOf("abc", "def", "ghi", "jkl", "mno", "pqrs", "tuv", "wxyz")

    data class Normalized(val rows: JSONArray, val alts: JSONObject)

    fun validate(layout: JSONObject, mode: String = "pinyin"): Normalized {
        val maxGroup = if (mode == MODE_T9) 4 else MAX_GROUP
        rejectUnknown(layout, setOf("formatVersion", "rows", "alts"), "layout")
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
                if (raw !is String) {
                    throw AddonException("BAD_LAYOUT", "row $r key $k must be a string")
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
        return Normalized(rowsOut, altsOut)
    }

    fun normalize(layout: JSONObject, mode: String = "pinyin"): JSONObject {
        val out = validate(layout, mode)
        return JSONObject()
            .put("formatVersion", FORMAT_VERSION)
            .put("rows", out.rows)
            .apply { if (out.alts.length() > 0) put("alts", out.alts) }
    }

    /** 已校验布局的分组集合（逐键原样，按行序）。 */
    fun groups(layout: JSONObject): List<String> {
        val rows = layout.getJSONArray("rows")
        val out = ArrayList<String>()
        for (r in 0 until rows.length()) {
            val keys = rows.getJSONObject(r).getJSONArray("keys")
            for (k in 0 until keys.length()) out += keys.getString(k)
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
