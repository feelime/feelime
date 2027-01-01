package com.feelime.ime

import android.content.Context
import org.json.JSONObject

/** Input options shared by SettingsBridge, the keyboard hello and clipboard storage. */
object InputExperiencePrefs {
    const val PASTE_CODE_POINTS = 100_000
    private val booleans = mapOf(
        "hwTools" to false, "hwVoice" to false, "systemKeyHaptic" to false,
        "adjacentCorrection" to true, "autoNumpad" to true, "numberFirst" to false, "inkPinyin" to true,
        "clipboardSuggestion" to true, "cursorFeedback" to false,
        "clipboardClearHaptic" to true, "clipboardBackground" to true,
        "panelSmallIcons" to false, "panelSeparators" to true,
    )
    private val integers = mapOf(
        "correctionLimit" to (2 to 1..3),
        "clipboardMaxItems" to (200 to 50..2000),
        "clipboardBudgetMiB" to (4 to 1..16),
        "hapticAmplitude" to (31 to 1..100),
        "hapticDuration" to (18 to 1..60),
    )
    private fun prefs(context: Context) = context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
    private fun key(name: String) = "input_$name"
    fun enabled(context: Context, name: String): Boolean {
        val prefs = prefs(context)
        if (name == "numberFirst" && prefs.getBoolean(PREF_BOTTOM_SYM_SPLIT, false)) return false
        return prefs.getBoolean(key(name), booleans.getValue(name))
    }
    fun number(context: Context, name: String): Int {
        val (default, range) = integers.getValue(name)
        val fallback = if (name == "hapticAmplitude") intArrayOf(31, 63, 100)[readKeyHapticStrength(context)] else default
        return prefs(context).getInt(key(name), fallback).coerceIn(range)
    }
    fun writeState(out: JSONObject, context: Context) {
        booleans.keys.forEach { out.put(it, enabled(context, it)) }
        integers.keys.forEach { out.put(it, number(context, it)) }
        out.put("clipboardPasteLimit", PASTE_CODE_POINTS)
    }
    fun set(context: Context, name: String, value: String): Boolean {
        val edit = prefs(context).edit()
        when {
            name in booleans -> {
                val on = when (value) { "1" -> true; "0" -> false; else -> return false }
                edit.putBoolean(key(name), on)
                if (name == "numberFirst" && on) edit.putBoolean(PREF_BOTTOM_SYM_SPLIT, false)
            }
            name in integers -> {
                val n = value.toIntOrNull() ?: return false
                if (n !in integers.getValue(name).second) return false
                edit.putInt(key(name), n)
            }
            else -> return false
        }
        return edit.commit()
    }
}
