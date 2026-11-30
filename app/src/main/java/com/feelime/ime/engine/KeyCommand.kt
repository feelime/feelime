package com.feelime.ime.engine

import org.json.JSONArray
import org.json.JSONObject

/** 现有定制键步骤执行器的声明式输入；没有脚本、循环或任意原生代码。 */
object KeyCommand {
    val EDITS = setOf("undo", "redo", "cut", "copy", "paste", "selectAll", "clear", "cursorLeft", "cursorRight", "lineStart", "lineEnd", "share")
    val PANELS = setOf("clipboard", "favorites", "kaomoji", "edit", "control", "emoji", "custom")
    private val MODIFIERS = setOf("Ctrl", "Alt", "Shift", "Meta")
    private val KEYS = setOf("Escape", "Tab", "Enter", "Space", "Backspace", "Del", "ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown", "Home", "End", "PageUp", "PageDown") + (1..12).map { "F$it" } + ('A'..'Z').map { it.toString() }

    fun steps(raw: Any?, where: String): JSONArray {
        val source = raw as? JSONArray ?: throw AddonException("BAD_LAYOUT", "$where must be an array")
        if (source.length() !in 1..32) throw AddonException("BAD_LAYOUT", "$where must contain 1-32 steps")
        val out = JSONArray()
        for (i in 0 until source.length()) {
            val step = source.optJSONObject(i) ?: throw AddonException("BAD_LAYOUT", "$where/$i must be an object")
            val names = step.keys().asSequence().toList()
            if (names.size != 1) throw AddonException("BAD_LAYOUT", "$where/$i must have one operation")
            val name = names.single()
            if (name == "combo") {
                val parts = step.optJSONArray(name) ?: throw AddonException("BAD_LAYOUT", "$where/$i combo must be an array")
                val values = (0 until parts.length()).map { parts.opt(it) }
                if (values.size !in 1..5 || values.any { it !is String } || values.last() !in KEYS || values.dropLast(1).any { it !in MODIFIERS } || values.dropLast(1).distinct().size != values.size-1) {
                    throw AddonException("BAD_LAYOUT", "$where/$i has an unsupported key combination")
                }
                out.put(JSONObject().put(name,JSONArray(values)))
                continue
            }
            val value = step.opt(name) as? String ?: throw AddonException("BAD_LAYOUT", "$where/$i value must be a string")
            val valid = when (name) {
                "text" -> { DirectKeyboardLayout.validateAction(JSONObject().put("type","text").put("text",value), "$where/$i"); true }
                "edit" -> value in EDITS
                "panel" -> value in PANELS
                "openSetup" -> value.matches(Regex("^[A-Za-z0-9_-]{1,64}$"))
                "open" -> {
                    val scheme = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):").find(value)?.groupValues?.get(1)?.lowercase()
                    value.length <= 512 && value.none { it.isWhitespace() || it in "[]" || Character.isISOControl(it) } && scheme != null && scheme !in setOf("intent","javascript","file","content","about","data","android-app","blob")
                }
                else -> false
            }
            if (!valid) throw AddonException("BAD_LAYOUT", "$where/$i has an unsupported $name operation")
            out.put(JSONObject().put(name,value))
        }
        return out
    }
}
