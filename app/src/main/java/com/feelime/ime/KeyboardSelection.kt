package com.feelime.ime

import android.content.Context
import com.feelime.ime.backup.AndroidPrefs
import com.feelime.ime.backup.UserdataBackup
import com.feelime.ime.engine.InputMode
import org.json.JSONArray
import org.json.JSONObject

/** 当前键盘（`addon:<pkgId>` 或内置模式名）。 */
const val PREF_CURRENT_KEYBOARD = "current_keyboard_id"

fun readCurrentKeyboardId(context: Context): String {
    val stored = context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getString(PREF_CURRENT_KEYBOARD, null)
    if (!stored.isNullOrEmpty()) return stored
    // 旧版本只存了模式：升级后先落到同名的内置键盘，用户再自己选外挂。
    val raw = runCatching {
        context.getSharedPreferences("feelime_engine", Context.MODE_PRIVATE)
            .getString("selected_input_mode", null)
    }.getOrNull()
    val mode = raw?.let { runCatching { InputMode.valueOf(it) }.getOrNull() }
    return (mode ?: InputMode.DIRECT).wireName
}

fun writeCurrentKeyboardId(context: Context, id: String) {
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .edit().putString(PREF_CURRENT_KEYBOARD, id).commit()
}

/**
 * 键盘启用集合/顺序/快捷对（WebView localStorage 的原生镜像）。
 * 安装键盘后自动进入菜单（用户拍板：安装即启用、不切换）；删除/停用时
 * 同步修正三个列表，避免菜单里留下指向不存在键盘的 id。
 */
object KeyboardSelectionStore {
    private const val DEFAULT_MENU = "direct,pinyin,double-pinyin,t9,stroke"

    fun values(context: Context): JSONObject = synchronized(StoreMirrorLock) {
        readMirror(context).optJSONObject("values") ?: JSONObject()
    }

    private fun readMirror(context: Context): JSONObject {
        val raw = AndroidPrefs(context)
            .all(UserdataBackup.WEBVIEW_PREFS)
            .get(UserdataBackup.WEBVIEW_KEY) as? String
        return runCatching { JSONObject(raw ?: "{}") }.getOrDefault(JSONObject())
    }

    fun enabledIds(context: Context): List<String> {
        val raw = values(context).optString("feelime_menu_modes")
        return if (raw.isEmpty()) DEFAULT_MENU.split(',')
        else runCatching { JSONArray(raw) }.getOrNull()
            ?.let { arr -> (0 until arr.length()).mapNotNull { arr.optString(it, "") } }
            ?.filter { it.isNotEmpty() } ?: emptyList()
    }

    fun appendEnabled(context: Context, id: String) = update(context) { values ->
        val menu = stringList(values.optString("feelime_menu_modes"), DEFAULT_MENU.split(','))
        if (id !in menu) values.put("feelime_menu_modes", JSONArray(menu + id).toString())
        val order = stringList(values.optString("feelime_mode_order"), DEFAULT_MENU.split(','))
        if (id !in order) values.put("feelime_mode_order", JSONArray(order + id).toString())
    }

    fun remove(context: Context, id: String) = update(context) { values ->
        val menu = stringList(values.optString("feelime_menu_modes"), DEFAULT_MENU.split(','))
            .filterNot { it == id }
        val order = stringList(values.optString("feelime_mode_order"), DEFAULT_MENU.split(','))
            .filterNot { it == id }
        values.put("feelime_menu_modes", JSONArray(menu).toString())
        values.put("feelime_mode_order", JSONArray(order).toString())
        val pair = stringList(values.optString("feelime_quick_pair"), listOf("pinyin", "direct"))
            .filterNot { it == id }
            .toMutableList()
        while (pair.size < 2) {
            val next = (menu + DEFAULT_MENU.split(',')).firstOrNull { it !in pair } ?: "direct"
            pair += next
        }
        values.put("feelime_quick_pair", JSONArray(pair.take(2)).toString())
    }

    fun replaceValues(context: Context, menu: String, pair: String, order: String?) =
        update(context) { values ->
            values.put("feelime_menu_modes", menu)
            values.put("feelime_quick_pair", pair)
            if (!order.isNullOrEmpty()) values.put("feelime_mode_order", order)
        }

    private fun update(context: Context, block: (JSONObject) -> Unit) = synchronized(StoreMirrorLock) {
        val mirror = readMirror(context)
        val current = mirror.optJSONObject("values") ?: JSONObject()
        block(current)
        AndroidPrefs(context).put(
            UserdataBackup.WEBVIEW_PREFS,
            UserdataBackup.WEBVIEW_KEY,
            JSONObject()
                .put("rev", mirror.optInt("rev", 0) + 1)
                .put("values", current)
                .toString(),
        )
    }

    private fun stringList(raw: String, fallback: List<String>): MutableList<String> {
        if (raw.isEmpty()) return fallback.toMutableList()
        return runCatching { JSONArray(raw) }.getOrNull()
            ?.let { arr -> (0 until arr.length()).mapNotNull { arr.optString(it, "") } }
            ?.filter { it.isNotEmpty() }
            ?.toMutableList() ?: fallback.toMutableList()
    }
}
