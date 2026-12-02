package com.feelime.ime.engine

import org.json.JSONObject

/** 声明式键面选项：只接受排版数值和颜色，不执行 CSS/HTML。 */
object KeyAppearance {
    val FONTS = setOf("inherit", "sans-serif", "serif", "monospace", "user")
    private val COLORS = setOf("color", "backgroundColor", "altColor", "pressedBackgroundColor")
    private val NUMBERS = mapOf("fontSize" to 8..64, "altFontSize" to 6..32, "fontWeight" to 100..900)
    private val COLOR = Regex("^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{4}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")

    fun style(raw: Any?, where: String): JSONObject {
        val obj = raw as? JSONObject ?: throw AddonException("BAD_LAYOUT", "$where must be an object")
        val out = JSONObject()
        for (name in obj.keys().asSequence().toList().sorted()) {
            val value = obj.get(name)
            when {
                name == "fontFamily" -> {
                    if (value !is String || value !in FONTS) throw AddonException("BAD_LAYOUT", "$where.fontFamily is unsupported")
                    out.put(name, value)
                }
                name in NUMBERS -> {
                    val number = value as? Number
                    val integer = number?.toDouble()?.takeIf { it.isFinite() && it % 1.0 == 0.0 }?.toInt()
                    if (integer == null || integer !in NUMBERS.getValue(name)) {
                        throw AddonException("BAD_LAYOUT", "$where.$name must be in ${NUMBERS.getValue(name)}")
                    }
                    out.put(name, integer)
                }
                name in COLORS -> out.put(name, color(value, "$where.$name"))
                else -> throw AddonException("BAD_LAYOUT", "$where has an unknown field $name")
            }
        }
        return out
    }

    /** 字母组的显示与手势覆盖；编码仍由 rows 中的字符串决定。 */
    fun options(raw: Any?, representatives: Set<Char>, where: String): JSONObject {
        val obj = raw as? JSONObject ?: throw AddonException("BAD_LAYOUT", "$where must be an object")
        val out = JSONObject()
        val keys = obj.keys().asSequence().toList().sorted()
        checkGroupKeys(keys, representatives, where,
            "Use each group's first letter only; put action-key options on the key object in rows.")
        for (key in keys) {
            val fields = obj.optJSONObject(key) ?: throw AddonException("BAD_LAYOUT", "$where.$key must be an object")
            val synthetic = JSONObject(fields.toString()).put("id", "group_$key")
                .apply { if (!has("label")) put("label", key.uppercase()) }
                .put("tap", JSONObject().put("type", "none"))
            val forbidden = setOf("id", "tap", "width", "face", "icon")
            if (fields.keys().asSequence().any { it in forbidden }) throw AddonException("BAD_LAYOUT", "$where.$key cannot change its letter-group action")
            val normalized = DirectKeyboardLayout.validateKey(synthetic, HashSet(), "$where.$key", allowShift = false)
            normalized.remove("id"); normalized.remove("tap"); normalized.remove("width")
            if (!fields.has("label")) normalized.remove("label")
            out.put(key, normalized)
        }
        return out
    }

    internal fun checkGroupKeys(keys: List<String>, representatives: Set<Char>, where: String, hint: String) {
        val invalid = keys.filter { it.length != 1 || it[0] !in representatives }
        if (invalid.isNotEmpty()) throw AddonException(
            "BAD_LAYOUT",
            "$where has non-representative keys: ${invalid.joinToString(", ")}. " +
                "Allowed group representatives: ${representatives.sorted().joinToString(", ")}. $hint",
        )
    }

    private fun color(raw: Any?, where: String): Any {
        if (raw is String && COLOR.matches(raw)) return raw.lowercase()
        if (raw is JSONObject) {
            val out = JSONObject()
            for (theme in raw.keys().asSequence().toList().sorted()) {
                val value = raw.opt(theme)
                if (theme !in setOf("light", "dark") || value !is String || !COLOR.matches(value)) {
                    throw AddonException("BAD_LAYOUT", "$where accepts only light/dark hex colors")
                }
                out.put(theme, value.lowercase())
            }
            if (out.length() > 0) return out
        }
        throw AddonException("BAD_LAYOUT", "$where must be a hex color or light/dark colors")
    }
}
