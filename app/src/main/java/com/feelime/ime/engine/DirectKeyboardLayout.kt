package com.feelime.ime.engine

import org.json.JSONArray
import org.json.JSONObject

/**
 * 直出键盘包（formatVersion 2）的布局校验。
 *
 * 与 v1 的分组字母键不同，v2 每个键都是一个封闭的动作声明：文字、退格、
 * 回车或空动作；上滑/下滑/长按可各自绑定。本类只做静态校验，不做任何
 * 执行——安装器和 Agent 草稿共用同一份判定，保证「预览能跑」与「装得上」
 * 是同一套语义。
 *
 * 字段与限额（HTML/沙箱）见 docs/design/keyboard-addons.md §6。
 */
object DirectKeyboardLayout {
    const val FORMAT_VERSION = 2
    // 4 行 = 自带底行（宿主不再补 123/空格/中英/回车）；1-3 行沿用
    // 旧语义，宿主底行照旧。四行总高与内置 26 键一致。
    const val MAX_ROWS = 4
    const val MAX_KEYS_PER_ROW = 12
    const val MAX_KEYS_TOTAL = 48
    const val MAX_LABEL = 12
    const val MAX_ALT = 8
    const val MAX_LITERAL = 128
    const val MAX_CHOICES = 8

    /** 宿主能力键：符号面板、数字键盘、中英/快捷切换。可以放在任意行，
     *  也可以不放——四行布局由用户完全决定底行内容。 */
    val SYSTEM_ACTIONS = setOf("symbols", "numpad", "imeSwitch", "keyboardMenu")

    private val ID = Regex("^[a-z][a-z0-9_]{0,31}$")

    /** 校验并返回规范化后的 rows（默认 width=1 已显式写入）。 */
    fun validate(layout: JSONObject): JSONArray {
        rejectUnknown(layout, setOf("formatVersion", "rows"), "layout")
        if (layout.opt("formatVersion") != FORMAT_VERSION) {
            throw AddonException("BAD_LAYOUT", "layout formatVersion must be 2")
        }
        val rows = layout.optJSONArray("rows")
            ?: throw AddonException("BAD_LAYOUT", "layout rows are missing")
        if (rows.length() !in 1..MAX_ROWS) {
            throw AddonException("BAD_LAYOUT", "layout has an unsupported row count")
        }
        val rowsOut = JSONArray()
        val rowIds = HashSet<String>()
        val keyIds = HashSet<String>()
        for (r in 0 until rows.length()) {
            val row = rows.optJSONObject(r)
                ?: throw AddonException("BAD_LAYOUT", "row $r is not an object")
            rejectUnknown(row, setOf("id", "keys"), "row $r")
            val rowId = string(row, "id", "row $r")
            if (!ID.matches(rowId) || !rowIds.add(rowId)) {
                throw AddonException("BAD_LAYOUT", "row $r has an invalid or duplicate id")
            }
            val keys = row.optJSONArray("keys")
                ?: throw AddonException("BAD_LAYOUT", "row $rowId has no keys")
            if (keys.length() !in 1..MAX_KEYS_PER_ROW) {
                throw AddonException("BAD_LAYOUT", "row $rowId has an unsupported key count")
            }
            val keysOut = JSONArray()
            for (k in 0 until keys.length()) {
                val key = keys.optJSONObject(k)
                    ?: throw AddonException("BAD_LAYOUT", "row $rowId key $k is not an object")
                keysOut.put(validateKey(key, keyIds, "row $rowId key $k"))
            }
            rowsOut.put(JSONObject().put("id", rowId).put("keys", keysOut))
        }
        if (keyIds.size > MAX_KEYS_TOTAL) {
            throw AddonException("BAD_LAYOUT", "too many keys")
        }
        return rowsOut
    }

    /** 也供引擎键盘（v1 布局里混排的直出键）复用。 */
    internal fun validateKey(
        key: JSONObject,
        seen: MutableSet<String>,
        where: String,
        allowShift: Boolean = true,
    ): JSONObject {
        rejectUnknown(
            key,
            setOf("id", "label", "altText", "width", "tap", "up", "down", "hold", "style", "face", "inheritGestures", "horizontalGesture", "icon"),
            where,
        )
        val id = string(key, "id", where)
        if (!ID.matches(id) || !seen.add(id)) {
            throw AddonException("BAD_LAYOUT", "$where has an invalid or duplicate id")
        }
        val label = string(key, "label", where)
        display(label, MAX_LABEL, 1, "$where label")
        val out = JSONObject().put("id", id).put("label", label)
        if (key.has("altText")) {
            val altText = string(key, "altText", where)
            display(altText, MAX_ALT, 0, "$where altText")
            out.put("altText", altText)
        }
        val width = if (key.has("width")) {
            val raw = key.opt("width")
            if (raw !is Int) throw AddonException("BAD_LAYOUT", "$where width must be an integer")
            raw as Int
        } else 1
        if (width !in 1..4) throw AddonException("BAD_LAYOUT", "$where width must be 1-4")
        out.put("width", width)
        if (key.has("style")) out.put("style", KeyAppearance.style(key.get("style"), "$where.style"))
        if (key.has("icon")) {
            val icon = key.opt("icon")
            if (icon !in setOf("none", "backspace", "enter", "shift", "globe", "keyboard", "symbols")) {
                throw AddonException("BAD_LAYOUT", "$where.icon is unsupported")
            }
            out.put("icon", icon)
        }
        if (key.has("face")) {
            val face = key.opt("face")
            if (face !in setOf("text", "imeSwitch")) throw AddonException("BAD_LAYOUT", "$where.face is unsupported")
            out.put("face", face)
        }
        if (key.has("inheritGestures")) {
            if (key.opt("inheritGestures") !is Boolean) throw AddonException("BAD_LAYOUT", "$where.inheritGestures must be boolean")
            out.put("inheritGestures", key.getBoolean("inheritGestures"))
        }
        if (key.has("horizontalGesture")) {
            val gesture = key.opt("horizontalGesture")
            if (gesture !in setOf("cursor", "delete", "none")) throw AddonException("BAD_LAYOUT", "$where.horizontalGesture is unsupported")
            out.put("horizontalGesture", gesture)
        }
        for (gesture in listOf("tap", "up", "down", "hold")) {
            if (!key.has(gesture)) {
                if (gesture == "tap") throw AddonException("BAD_LAYOUT", "$where has no tap action")
                continue
            }
            val action = key.optJSONObject(gesture)
                ?: throw AddonException("BAD_LAYOUT", "$where $gesture is not an object")
            val validated = validateAction(action, "$where $gesture")
            if (!allowShift && validated.optString("type") == "edit" &&
                validated.optString("name") in setOf("shift", "capsLock")
            ) {
                throw AddonException("BAD_LAYOUT", "$where shift is not supported here")
            }
            // 候选弹层是长按专属：上/下滑与单击上的 choices 没有执行语义。
            if (validated.optString("type") == "choices" && gesture != "hold") {
                throw AddonException("BAD_LAYOUT", "$where $gesture cannot use choices")
            }
            out.put(gesture, validated)
        }
        return out
    }

    internal fun validateAction(action: JSONObject, where: String): JSONObject {
        val type = string(action, "type", where)
        return when (type) {
            "text" -> {
                rejectUnknown(action, setOf("type", "text"), where)
                val text = string(action, "text", where)
                literal(text, "$where text")
                JSONObject().put("type", "text").put("text", text)
            }
            "edit" -> {
                rejectUnknown(action, setOf("type", "name"), where)
                val name = string(action, "name", where)
                // shift 只对直出键面的一键大写有意义；引擎键盘校验时
                // 通过 allowShift=false 拒绝。
                if (name !in setOf("backspace", "enter", "shift", "capsLock", "undo", "redo", "cut", "copy", "paste", "selectAll", "clear", "cursorLeft", "cursorRight", "lineStart", "lineEnd", "share", "deleteBeforeCursor", "undoDeleteBeforeCursor")) {
                    throw AddonException("BAD_LAYOUT", "$where has an unknown edit action")
                }
                JSONObject().put("type", "edit").put("name", name)
            }
            "system" -> {
                rejectUnknown(action, setOf("type", "name"), where)
                val name = string(action, "name", where)
                if (name !in SYSTEM_ACTIONS) {
                    throw AddonException("BAD_LAYOUT", "$where has an unknown system action")
                }
                JSONObject().put("type", "system").put("name", name)
            }
            "none" -> {
                rejectUnknown(action, setOf("type"), where)
                JSONObject().put("type", "none")
            }
            "sequence" -> {
                rejectUnknown(action, setOf("type", "steps"), where)
                JSONObject().put("type", "sequence").put("steps", KeyCommand.steps(action.opt("steps"), "$where.steps"))
            }
            "choices" -> {
                rejectUnknown(action, setOf("type", "items"), where)
                val items = action.optJSONArray("items")
                    ?: throw AddonException("BAD_LAYOUT", "$where has no choices")
                if (items.length() !in 1..MAX_CHOICES) {
                    throw AddonException("BAD_LAYOUT", "$where has an unsupported choice count")
                }
                val ids = HashSet<String>()
                val itemsOut = JSONArray()
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i)
                        ?: throw AddonException("BAD_LAYOUT", "$where choice $i is not an object")
                    rejectUnknown(item, setOf("id", "label", "text"), "$where choice $i")
                    val itemId = string(item, "id", "$where choice $i")
                    if (!ID.matches(itemId) || !ids.add(itemId)) {
                        throw AddonException("BAD_LAYOUT", "$where choice $i has an invalid or duplicate id")
                    }
                    val itemLabel = string(item, "label", "$where choice $i")
                    display(itemLabel, MAX_LABEL, 1, "$where choice $i label")
                    val itemText = string(item, "text", "$where choice $i")
                    literal(itemText, "$where choice $i text")
                    itemsOut.put(
                        JSONObject()
                            .put("id", itemId)
                            .put("label", itemLabel)
                            .put("text", itemText),
                    )
                }
                JSONObject().put("type", "choices").put("items", itemsOut)
            }
            else -> throw AddonException("BAD_LAYOUT", "$where has an unknown action type")
        }
    }

    /** org.json 的 optString 会把数字/布尔强转成文本；包格式要求显式
     *  字符串，拒绝这种「装得上但语义变了」的输入。 */
    private fun string(obj: JSONObject, field: String, where: String): String {
        val value = obj.opt(field)
        if (value !is String) {
            throw AddonException("BAD_LAYOUT", "$where.$field must be a string")
        }
        return value
    }

    private fun display(value: String, max: Int, min: Int, where: String) {
        val count = codePointCount(value, where)
        if (count !in min..max) {
            throw AddonException("BAD_LAYOUT", "$where must be $min-$max characters")
        }
        checkCharacters(value, where)
    }

    private fun literal(value: String, where: String) {
        val count = codePointCount(value, where)
        if (count !in 1..MAX_LITERAL) {
            throw AddonException("BAD_LAYOUT", "$where must be 1-$MAX_LITERAL characters")
        }
        checkCharacters(value, where)
    }

    private fun codePointCount(value: String, where: String): Int {
        // 孤立代理项无法编码成 UTF-8；先在这里拒绝，避免上游 replace 成 '?'
        // 后用户看到与导出包不一致的文字。
        var i = 0
        while (i < value.length) {
            val c = value[i]
            when {
                Character.isHighSurrogate(c) -> {
                    if (i + 1 >= value.length || !Character.isLowSurrogate(value[i + 1])) {
                        throw AddonException("BAD_LAYOUT", "$where has a lone surrogate")
                    }
                    i += 2
                }
                Character.isLowSurrogate(c) ->
                    throw AddonException("BAD_LAYOUT", "$where has a lone surrogate")
                else -> i += 1
            }
        }
        return value.codePointCount(0, value.length)
    }

    private fun checkCharacters(value: String, where: String) {
        var i = 0
        while (i < value.length) {
            val cp = value.codePointAt(i)
            if (Character.isISOControl(cp) ||
                cp in 0x202A..0x202E || cp in 0x2066..0x2069
            ) {
                throw AddonException("BAD_LAYOUT", "$where has a control character")
            }
            i += Character.charCount(cp)
        }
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
