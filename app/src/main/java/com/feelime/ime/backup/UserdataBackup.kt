package com.feelime.ime.backup

import com.feelime.ime.AsrSettings
import com.feelime.ime.BOTTOM_PAD_STEPS
import com.feelime.ime.FEEL_HOLD_STEPS
import com.feelime.ime.KEYCAP_FONT_RANGE
import com.feelime.ime.PREF_KEYCAP_FONT
import com.feelime.ime.PREF_PINYIN_LOWERCASE
import com.feelime.ime.PREF_ASSOCIATION
import com.feelime.ime.PREF_BOTTOM_PAD_DP
import com.feelime.ime.PREF_BOTTOM_PAD_DP_LANDSCAPE
import com.feelime.ime.PREF_BOTTOM_PAD_DP_PORTRAIT
import com.feelime.ime.PREF_FEEL_HOLD_MS
import com.feelime.ime.PREF_FEEL_POPUP_SNAP
import com.feelime.ime.PREF_FEEL_SCRUB_SPEED
import com.feelime.ime.PREF_KEY_HAPTIC
import com.feelime.ime.PREF_KEY_SOUND
import com.feelime.ime.PREF_PAIRED_SYMBOLS
import com.feelime.ime.PREF_PAIRED_SYMBOLS_CN
import com.feelime.ime.PREF_PAIRED_SYMBOLS_EN
import com.feelime.ime.engine.SelectionHistory
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 设计 docs/design/userdata.md §1: 设置/常用语/词库打包成单个带版本的
 * JSON。prefs 访问抽象成接口（值保留 Java 类型）让收集/恢复逻辑在 JVM
 * 单测里跑（无 Android）。
 *
 * 恢复是「先全量校验，后一次性提交」：base64 解码、路径、类型契约全部
 * 通过才开始写 prefs / 暂存目录，任何一步失败都不留下半份备份。
 */
interface PrefsAccess {
    /** 值类型：String / Boolean / Int / Long / Float / Set<String>，null=键不存在。 */
    fun all(prefsName: String): Map<String, Any?>
    fun put(prefsName: String, key: String, value: Any?)
}

class UserdataBackup(
    private val prefs: PrefsAccess,
    private val filesDir: File,
    /** 信息性字段：记录从哪版 App 导出，恢复逻辑不依赖它。 */
    private val appVersion: String = "",
    /** input_stats 段的提交回调（issue #71）：缺省 null 时该段照常走
     *  prefs.put（JVM 单测路径）。宿主传回调时，统计段的写入委托给
     *  InputStats 的受控恢复方法——统计的进程内缓存必须与这次覆盖写
     *  在同一把统计锁内 flush+失效，否则恢复窗口内任意一次 persist
     *  都会用陈旧缓存把备份值冲掉。回调只拿该段的原始 JSON 串，
     *  校验（类型契约）已在此前完成。 */
    private val onStatsRestore: ((String) -> Unit)? = null,
) {

    sealed class RestoreResult {
        class Ok(val engineRestartNeeded: Boolean) : RestoreResult()
        class Fail(val code: String, val detail: String) : RestoreResult()
    }

    fun export(selections: Map<String, Long>? = null): JSONObject {
        val settings = JSONObject()
        for (name in PREFS_FILES) {
            settings.put(name, encodePrefs(filtered(name)))
        }
        val favorites = JSONArray()
        for (item in com.feelime.ime.panel.PanelCodec.parse(
            // FavoritesStore.KEY 是 private companion，这里用字面量保持同源。
            prefs.all(FAVORITES_PREFS)["items"] as? String ?: "",
        )) {
            favorites.put(
                JSONObject()
                    .put("id", item.id)
                    .put("time", item.time)
                    .put("text", item.text)
                    .put("code", item.code)
                    .put("rank", item.rank)
                    .put("privateHint", item.privateHint),
            )
        }
        // userdb / favorites / webviewStores 即使为空也要写出：备份表达
        // 「导出方的完整状态」，空列表的恢复语义就是清空目标（覆盖）。
        val userdb = JSONObject()
        collectDir(File(filesDir, RIME_USER_DIR), excludeBuild = true)?.let { userdb.put("rime", it) }
        collectDir(File(filesDir, MOZC_USER_DIR))?.let { userdb.put("mozc", it) }
        if (selections != null) {
            // Preserve eviction order and all 64 bits even through JSON editors.
            val rows = JSONArray()
            for ((key, value) in selections) {
                rows.put(JSONArray().put(key).put(value.toString()))
            }
            userdb.put("feelime", rows)
        }
        val root = JSONObject()
            .put("kind", KIND)
            .put("version", VERSION)
        if (appVersion.isNotEmpty()) root.put("appVersion", appVersion)
        root.put("settings", settings)
        root.put("favorites", favorites)
        root.put("webviewStores", webviewValues())
        root.put("userdb", userdb)
        return root
    }

    /** settings/favorites/customKeys/webviewStores 立即生效；rime 词库写进
     * 暂存目录（rime-user.import），由 IME 在关会话→换目录→开新会话的中间
     * 点换入（返回 engineRestartNeeded）。mozc 的 JNI 全局不随会话重建，
     * 恢复的词库文件在其输入法进程下次启动时生效（设计 §1.3）。 */
    fun restore(
        raw: ByteArray,
        mergeSelections: ((Map<String, Long>) -> Boolean)? = null,
        restoreSelections: ((Map<String, Long>) -> Boolean)? = null,
    ): RestoreResult {
        // ---- 阶段一：全量校验，不碰任何状态 ----
        val root = try {
            JSONObject(raw.toString(Charsets.UTF_8))
        } catch (exception: org.json.JSONException) {
            return RestoreResult.Fail("FORMAT", exception.message ?: "parse")
        }
        // Never pass a partial migration through the full restore path:
        // absent favorites and WebView stores mean "clear" in a normal backup.
        if (root.optString("kind") == "feelime-selection-import") {
            if (mergeSelections == null || root.opt("version") != 1 || root.length() != 3) {
                return RestoreResult.Fail("SCHEMA", "selection-import")
            }
            val entries = selectionRows(root.optJSONArray("entries"))
            if (entries.isNullOrEmpty()) return RestoreResult.Fail("SCHEMA", "selection-import")
            return if (mergeSelections(entries)) RestoreResult.Ok(false)
                else RestoreResult.Fail("IO_ERROR", "selection-import")
        }
        if (root.optString("kind") != KIND) return RestoreResult.Fail("KIND", root.optString("kind"))
        if (!root.has("version")) return RestoreResult.Fail("VERSION", "missing")
        val version = root.optInt("version", -1)
        if (version < 1 || version > VERSION) return RestoreResult.Fail("VERSION", "$version")

        val settings = JSONObject()
        val importedSettings = root.optJSONObject("settings") ?: JSONObject()
        for (name in importedSettings.keys()) {
            // prefs 文件白名单：未知段落直接忽略（前向兼容），已知段落里的
            // 键按类型契约校验——合法 JSON 不能把 IME 写成持续崩溃。
            if (name !in PREFS_FILES) continue
            val section = importedSettings.optJSONObject(name) ?: continue
            for (key in section.keys()) {
                if (!isBackupPreference(name, key)) continue
                val value = section.opt(key) ?: continue
                val checked = try {
                    // input_stats.stats 是唯一 String 契约键（#71 review P1）：
                    // 通用分支放行 Int/Boolean 会让非串值直写 prefs（绕过恢复
                    // 回调的缓存换装），读侧 getString 当场抛类型异常——整包拒绝。
                    if (name == STATS_PREFS && key == STATS_KEY && value !is String) {
                        throw RestoreException("SCHEMA", "$name/$key")
                    }
                    checkValue(name, key, value) ?: continue
                } catch (exception: RestoreException) {
                    return RestoreResult.Fail(exception.code, exception.detail)
                }
                val merged = settings.optJSONObject(name) ?: JSONObject().also { settings.put(name, it) }
                merged.put(key, checked)
            }
        }

        val favorites = ArrayList<com.feelime.ime.panel.PanelItem>()
        val favoritesJson = root.optJSONArray("favorites") ?: JSONArray()
        for (index in 0 until favoritesJson.length()) {
            val entry = favoritesJson.optJSONObject(index) ?: continue
            val text = entry.optString("text")
            if (text.isEmpty()) continue
            favorites.add(
                com.feelime.ime.panel.PanelItem(
                    id = entry.optString("id").ifEmpty { "f$index" },
                    time = entry.optLong("time", 0L),
                    text = text.take(200),
                    code = entry.optString("code"),
                    rank = entry.optInt("rank", 1).coerceIn(1, 99),
                    privateHint = if (entry.isNull("privateHint")) null else entry.optString("privateHint").take(24),
                ),
            )
        }

        val stores = root.optJSONObject("webviewStores") ?: JSONObject()
        for (key in stores.keys()) {
            if (key !in WEBVIEW_STORE_KEYS) return RestoreResult.Fail("STORES", key)
            if (stores.opt(key) !is String) return RestoreResult.Fail("STORES", key)
        }

        val userdb = root.optJSONObject("userdb") ?: JSONObject()
        // base64/gzip 解码与路径校验提前做：坏数据在校验阶段就失败，不落半个文件。
        val stagedBytes = HashMap<String, Map<String, ByteArray>>()
        for (engine in listOf("rime", "mozc")) {
            val entries = userdb.optJSONObject(engine) ?: JSONObject()
            val files = HashMap<String, ByteArray>()
            for (relative in entries.keys()) {
                if (relative.startsWith("/") || relative.split('/', '\\').any { it == ".." || it == "." }) {
                    return RestoreResult.Fail("PATH", "$engine/$relative")
                }
                files[relative] = decodeUserdbEntry(entries.opt(relative))
                    ?: return RestoreResult.Fail("BASE64", "$engine/$relative")
            }
            stagedBytes[engine] = files
        }

        // Missing in older backups. Only an explicit empty array means clear.
        val selections = if (userdb.has("feelime")) {
            selectionRows(userdb.optJSONArray("feelime"))
                ?: return RestoreResult.Fail("SCHEMA", "userdb/feelime")
        } else null

        // Do the irreversible learning replacement last. In particular, a
        // failed stage or preference commit must not clear existing history.
        if (selections != null && restoreSelections == null) return RestoreResult.Fail("IO_ERROR", "userdb/feelime")
        val before = linkedMapOf<Pair<String, String>, Any?>()
        fun put(name: String, key: String, value: Any?) {
            val id = name to key
            if (id !in before) before[id] = prefs.all(name)[key]
            prefs.put(name, key, value)
        }
        val staged = mutableListOf<String>()
        var committed = false
        var pendingStats: String? = null
        var previousStats: String? = null
        try {
            for ((name, section) in settings.toMap()) {
                if (name == STATS_PREFS && onStatsRestore != null) {
                    // 统计段委托回调（#71）；段内其余键照常直写，不静默丢弃。
                    for (key in section.keys()) {
                        val value = section.opt(key)
                        if (key == STATS_KEY && value is String) pendingStats = value
                        else put(name, key, value)
                    }
                    continue
                }
                for (key in section.keys()) {
                    put(name, key, section.opt(key))
                }
            }
            // FavoritesStore 同款上限（MAX_ITEMS=200），超出截断。空列表也写：
            // 「导出方没有常用语」的恢复语义就是清空目标。
            put(FAVORITES_PREFS, "items",
                com.feelime.ime.panel.PanelCodec.serialize(favorites.take(200)))
            // webviewStores 镜像带 rev：键盘页 hello 时按 rev 决定拉取/推送方向
            // （设计 §1.5），导入后 rev+1 保证旧页面下次握手必然 adopt 恢复值。
            val currentRev = webviewMirror().optInt("rev", 0)
            put(WEBVIEW_PREFS, WEBVIEW_KEY,
                JSONObject().put("rev", currentRev + 1).put("values", stores).toString())

            var engineRestartNeeded = false
            if (userdb.has("rime")) {
                staged.add(RIME_IMPORT_DIR)
                stageDir("rime", stagedBytes["rime"] ?: emptyMap(), RIME_IMPORT_DIR)
                    ?.let { error -> return error }
                engineRestartNeeded = true
            }
            if (userdb.has("mozc")) {
                staged.add(MOZC_IMPORT_DIR)
                stageDir("mozc", stagedBytes["mozc"] ?: emptyMap(), MOZC_IMPORT_DIR)
                    ?.let { error -> return error }
            }
            if (pendingStats != null && onStatsRestore != null) {
                previousStats = prefs.all(STATS_PREFS)[STATS_KEY] as? String ?: "{}"
                onStatsRestore(pendingStats)
            }
            if (selections != null && restoreSelections?.invoke(selections) != true) {
                return RestoreResult.Fail("IO_ERROR", "userdb/feelime")
            }
            committed = true
            return RestoreResult.Ok(engineRestartNeeded)
        } catch (_: java.io.IOException) {
            return RestoreResult.Fail("IO_ERROR", "restore")
        } finally {
            if (!committed) {
                previousStats?.let { runCatching { onStatsRestore?.invoke(it) } }
                for (dir in staged) File(filesDir, dir).deleteRecursively()
                for ((id, old) in before) runCatching { prefs.put(id.first, id.second, old) }
            }
        }
    }

    private fun selectionRows(rows: JSONArray?): Map<String, Long>? {
        if (rows == null) return null
        if (rows.length() > SelectionHistory.LIMIT) return null
        val today = System.currentTimeMillis() / 86_400_000L
        val entries = linkedMapOf<String, Long>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONArray(i) ?: return null
            if (row.length() != 2) return null
            val key = row.opt(0) as? String ?: return null
            val rawScore = row.opt(1) as? String ?: return null
            if (rawScore.length !in 1..19) return null
            val score = rawScore.toLongOrNull() ?: return null
            val normalized = SelectionHistory.importedScore(key, score, today) ?: return null
            if (entries.put(key, normalized) != null) return null
        }
        return entries
    }

    /** 是否有待换入的词库暂存（以 .ready 标记为准——半写的暂存不算数）。 */
    fun hasPendingUserdb(): Boolean =
        File(filesDir, RIME_IMPORT_DIR).let { it.isDirectory && File(it, READY_MARKER).isFile } ||
            File(filesDir, MOZC_IMPORT_DIR).let { it.isDirectory && File(it, READY_MARKER).isFile }

    /** IME 启动时（引擎建立前）或收到恢复广播、且引擎会话已关闭后调用：
     * 把暂存的 userdb 换成正式目录。返回是否发生了替换。
     * 上一轮的 .old 目录在此顺带清理——引擎可能还握着旧文件句柄，
     * 不能在换目录的同一拍删。 */
    fun applyPendingUserdb(): Boolean =
        swap(RIME_IMPORT_DIR, RIME_USER_DIR) or swap(MOZC_IMPORT_DIR, MOZC_USER_DIR)

    // ---- prefs 编解码 ----------------------------------------------------

    private fun filtered(prefsName: String): Map<String, Any?> =
        prefs.all(prefsName).filterKeys { isBackupPreference(prefsName, it) }

    private fun isBackupPreference(prefsName: String, key: String): Boolean = when (prefsName) {
        UPDATE_PREFS -> key in UPDATE_KEEP
        AsrSettings.PREFS -> key !in ASR_RUNTIME_KEYS
        else -> true
    }

    /** Android 的 JSONObject 不是 Map（putAll 在设备上不存在），显式循环；
     * 值按 Java 类型编码，保证恢复后 getString/getBoolean/getInt 不串型。 */
    private fun encodePrefs(values: Map<String, Any?>): JSONObject {
        val section = JSONObject()
        for ((key, value) in values) {
            when (value) {
                null -> {}
                is Set<*> -> section.put(key, JSONArray(value.toList()))
                else -> section.put(key, value)
            }
        }
        return section
    }

    /** 导入侧的类型契约。返回 null = 键可忽略；抛 RestoreResult 之外用
     * Fail 表达（通过 [pending] 收集）。约定：
     * - INT_KEYS 的键必须是 Int 且在界内（读侧 getInt）；
     * - BOOL_KEYS 的键必须是 Boolean（读侧 getBoolean）；
     * - 其余键只接受 String/Boolean/Int——Long/浮点/嵌套结构一律拒绝。 */
    private fun checkValue(prefsName: String, key: String, value: Any): Any? {
        if (prefsName == "feelime_engine" && key == "full_pinyin_engine" && value != "rime" && value != "feelime") {
            throw RestoreException("SCHEMA", "$prefsName/$key")
        }
        val allowed = DISCRETE_INT_KEYS[prefsName]?.get(key)
        if (allowed != null) {
            if (value !is Int || !allowed.contains(value)) {
                throw RestoreException("SCHEMA", "$prefsName/$key")
            }
            return value
        }
        val range = INT_KEYS[prefsName]?.get(key)
        if (range != null) {
            if (value !is Int || value < range.first || value > range.last) {
                throw RestoreException("SCHEMA", "$prefsName/$key")
            }
            return value
        }
        if (prefsName in BOOL_KEYS && key in BOOL_KEYS.getValue(prefsName)) {
            if (value !is Boolean) throw RestoreException("SCHEMA", "$prefsName/$key")
            return value
        }
        if (prefsName in STRING_KEYS && key in STRING_KEYS.getValue(prefsName)) {
            if (value !is String) throw RestoreException("SCHEMA", "$prefsName/$key")
            return value
        }
        if (value is String || value is Boolean || value is Int) return value
        throw RestoreException("SCHEMA", "$prefsName/$key")
    }

    private class RestoreException(val code: String, val detail: String) : RuntimeException(detail)

    // ---- webviewStores 镜像 ----------------------------------------------

    /** 导出用：只取白名单值（不带 rev）。兼容旧镜像（纯值对象）。 */
    private fun webviewValues(): JSONObject {
        val mirror = webviewMirror()
        return mirror.optJSONObject("values") ?: JSONObject(mirror.toString())
    }

    private fun webviewMirror(): JSONObject = try {
        JSONObject(prefs.all(WEBVIEW_PREFS)[WEBVIEW_KEY] as? String ?: "{}")
    } catch (exception: org.json.JSONException) {
        JSONObject()
    }

    // ---- userdb 目录 -----------------------------------------------------

    /** 逐文件编码（issue #10）：可压缩的词库文件（mozc 预分配的稀疏 DB、
     * leveldb .ldb）gzip 后 base64，写成熟悉的 `{"gz": …}` 对象——320KB 的
     * 稀疏库能缩到几百字节；压不动的小文件保持 v1 的纯 base64 字符串。
     * LOCK/LOG/LOG.old 是 leveldb 可再生文件，跳过。空目录/不存在返回
     * null（导出里就不写这个键）。 */
    /** [excludeBuild] 只对 rime 目录开：基底词库的设备端编译产物
     *  （issue #23）是几十 MB 的可再生 table/prism，恢复后词库状态本来
     *  就要复位，不进备份；mozc 的 build/ 不是这回事，不排除。 */
    private fun collectDir(dir: File, excludeBuild: Boolean = false): JSONObject? {
        if (!dir.isDirectory) return null
        val out = JSONObject()
        dir.walkTopDown().filter { it.isFile }.forEach { file ->
            val relative = file.relativeTo(dir).invariantSeparatorsPath
            if (file.name in REGENERABLE_FILES) return@forEach
            if (excludeBuild && relative.startsWith("build/")) return@forEach
            out.put(relative, encodeUserdbFile(file.readBytes()))
        }
        return if (out.length() > 0) out else null
    }

    private fun encodeUserdbFile(bytes: ByteArray): Any {
        val compressed = ByteArrayOutputStream().use { buffer ->
            GZIPOutputStream(buffer).use { gzip -> gzip.write(bytes) }
            buffer.toByteArray()
        }
        return if (compressed.size < bytes.size) {
            JSONObject().put("gz", Base64.getEncoder().encodeToString(compressed))
        } else {
            Base64.getEncoder().encodeToString(bytes)
        }
    }

    /** v1 = 纯 base64 字符串；v2 = `{"gz": base64(gzip(bytes))}` 对象。
     * 任何一层坏掉都归 BASE64 错误（校验阶段拒绝，不落半个文件）。 */
    private fun decodeUserdbEntry(entry: Any?): ByteArray? {
        val encoded = when (entry) {
            is JSONObject -> entry.opt("gz") as? String ?: return null
            is String -> entry
            else -> return null
        }
        val bytes = try {
            Base64.getDecoder().decode(encoded)
        } catch (exception: IllegalArgumentException) {
            return null
        }
        if (entry !is JSONObject) return bytes
        return try {
            GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
        } catch (exception: java.io.IOException) {
            return null
        }
    }

    /** 写暂存目录；.ready 标记最后落盘，半写的暂存永远不会被换入。 */
    private fun stageDir(engine: String, files: Map<String, ByteArray>, importDir: String): RestoreResult.Fail? {
        val staging = File(filesDir, importDir)
        staging.deleteRecursively()
        if (!staging.mkdirs()) {
            return RestoreResult.Fail("IO_ERROR", "mkdir $engine")
        }
        for ((relative, bytes) in files) {
            val target = File(staging, relative)
            if (!target.canonicalPath.startsWith(staging.canonicalPath + File.separator)) {
                staging.deleteRecursively()
                return RestoreResult.Fail("PATH", "$engine/$relative")
            }
            target.parentFile?.mkdirs()
            target.writeBytes(bytes)
        }
        File(staging, READY_MARKER).writeBytes(ByteArray(0))
        return null
    }

    private fun swap(importDir: String, userDir: String): Boolean {
        File(filesDir, "$userDir.old").deleteRecursively()
        val staging = File(filesDir, importDir)
        if (!staging.isDirectory || !File(staging, READY_MARKER).isFile) return false
        val target = File(filesDir, userDir)
        if (target.isDirectory) target.renameTo(File(filesDir, "$userDir.old"))
        val moved = staging.renameTo(target)
        if (moved) {
            File(target, READY_MARKER).delete()
        } else if (!target.isDirectory) {
            // 换入失败且旧目录已让位：把旧目录找回来，宁可要旧数据也别空着。
            File(filesDir, "$userDir.old").renameTo(target)
        }
        return moved
    }

    companion object {
        const val KIND = "feelime-userdata"
        const val VERSION = 2
        const val WEBVIEW_PREFS = "feelime_webview_stores"
        const val WEBVIEW_KEY = "stores"
        const val READY_MARKER = ".ready"

        /** leveldb 可再生文件（issue #10）：LOCK 是锁句柄、LOG 是人类可读
         * 运行日志，换机后没有意义，导出时跳过、恢复时由引擎自己重建。
         * 小写的 *.log 是 write-ahead 日志（含未压实的数据），必须保留。 */
        private val REGENERABLE_FILES = setOf("LOCK", "LOG", "LOG.old")

        private const val FAVORITES_PREFS = "feelime_favorites"
        private const val UPDATE_PREFS = "keyboard_update"
        /** 输入统计 prefs 文件名与唯一键（InputStats.PREFS/KEY_JSON 同源，
         *  那边是 private，这里用字面量保持同源，与 FAVORITES_PREFS 同款）。 */
        private const val STATS_PREFS = "input_stats"
        private const val STATS_KEY = "stats"
        private const val RIME_USER_DIR = "rime-user"
        private const val MOZC_USER_DIR = "mozc-user"
        private const val RIME_IMPORT_DIR = "rime-user.import"
        private const val MOZC_IMPORT_DIR = "mozc-user.import"

        /** 热更配置只搬地址类键；过程状态(update_state/hash/指针)必须重新校验，
         * 直接恢复会把新设备钉死在失效的热更上（设计 §1.1）。 */
        private val UPDATE_KEEP = setOf("update_url", "update_source_url", "update_auto_check_enabled")

        // The last recording describes this installation, not a restorable setting.
        // Older backups include an epoch Long that the preference schema rejects.
        private val ASR_RUNTIME_KEYS = setOf(
            AsrSettings.KEY_LAST_ENGINE, AsrSettings.KEY_LAST_ENGINE_AT, AsrSettings.KEY_ENGINE_LOAD_FAILURE,
        )

        /** 读侧 getInt 的键（FeelimeService.storedKeyboardHeight）。 */
        private val INT_KEYS = mapOf(
            "feelime_keyboard" to mapOf(
                "keyboard_height_portrait" to (0..100000),
                "keyboard_height_landscape" to (0..100000),
                // #61 亮度偏移（readThemeL/readKeyL 读侧 getInt）：未登记时
                // 恢复流程会把字符串值原样入库，下次 getInt 抛类型异常
                // （review #61-P6）。
                "theme_l" to (-50..50),
                "key_l" to (-50..50),
                // #70 键帽字号：连续区间（与 SettingsBridge.KEYCAP_FONT_RANGE
                // 同源）。登记的意义：范围钳制 + 拒绝错误类型——通用分支对
                // 未登记键连字符串 "120" 都放行，读侧 getInt 才会崩（#61 P6）。
                PREF_KEYCAP_FONT to KEYCAP_FONT_RANGE,
                "input_clipboardMaxItems" to (50..2000),
                "input_clipboardBudgetMiB" to (1..16),
                "input_hapticAmplitude" to (1..100),
                "input_hapticDuration" to (1..60),
            ),
        )

        /** 读侧 getInt 且档位离散的键（mode-fallback §3/§4：底部留白/手感
         *  参数）。范围校验会放过 1/13 这类非法档位，必须逐一比对。 */
        private val DISCRETE_INT_KEYS = mapOf(
            "feelime_keyboard" to mapOf(
                PREF_BOTTOM_PAD_DP to BOTTOM_PAD_STEPS,
                PREF_BOTTOM_PAD_DP_PORTRAIT to BOTTOM_PAD_STEPS,
                PREF_BOTTOM_PAD_DP_LANDSCAPE to BOTTOM_PAD_STEPS,
                PREF_FEEL_SCRUB_SPEED to intArrayOf(1, 2, 3, 4, 5),
                PREF_FEEL_HOLD_MS to FEEL_HOLD_STEPS,
                PREF_FEEL_POPUP_SNAP to intArrayOf(0, 1, 2),
            ),
        )

        /** 读侧 getString 的键：备份里类型不符会串型（Boolean/Int 落进
         *  getString 直接 ClassCastException），导入阶段就拒绝。成对符号
         *  分组勾选集（2026-11-20）在此登记。 */
        private val STRING_KEYS = mapOf(
            "feelime_ui" to setOf("agent_last_tab"),
            "feelime_keyboard" to setOf(
                PREF_PAIRED_SYMBOLS_CN,
                PREF_PAIRED_SYMBOLS_EN,
                "kb_layout",
                "dp_layout", // 旧键名（readKbLayout 的兼容读取）
            ),
            // 这些键会被 getString 直接读取；通用分支允许任意 String/
            // Boolean/Int，一旦收到错类型，服务每次启动都会 ClassCastException。
            "feelime_engine" to setOf(
                "full_pinyin_engine",
                "dp_scheme",
                "selected_input_mode",
            ),
            "feelime_custom_keys" to setOf("symbol_categories"),
        )

        /** 读侧 getBoolean 的键（CustomKeysStore/AsrSettings/自动检查）。 */
        private val BOOL_KEYS = mapOf(
            "feelime_custom_keys" to setOf("enabled"),
            "feelime_asr" to setOf("strip_final_period", "idle_unload", "compact_single_letters", "asr_number_itn_force_all", "echo_cancellation"),
            "feelime_keyboard" to setOf(
                PREF_ASSOCIATION,
                PREF_KEY_SOUND,
                PREF_KEY_HAPTIC,
                PREF_PAIRED_SYMBOLS,
                PREF_PINYIN_LOWERCASE,
                "input_autoNumpad", "input_numberFirst", "input_inkPinyin", "input_clipboardSuggestion", "input_clipboardBackground",
                "input_cursorFeedback", "input_clipboardClearHaptic",
                "input_panelSmallIcons", "input_panelSeparators", "input_clipboardLongPressEdit",
            ),
            UPDATE_PREFS to setOf("update_auto_check_enabled"),
        )

        val PREFS_FILES = listOf(
            "feelime_ui",
            "feelime_keyboard",
            "feelime_engine",
            "feelime_asr",
            "feelime_custom_keys",
            "feelime_favorites",
            // 输入统计（#41）：整段 JSON（total/keystrokes/daily/since）
            // 随备份走——换机/重装不丢「相伴天数」与累计字数。恢复为
            // 覆盖语义（整键替换），跨设备导入不会双计；#71 起恢复提交
            // 委托 onStatsRestore（统计缓存与覆盖写同锁换装）。
            STATS_PREFS,
            UPDATE_PREFS,
        )

        /** 键盘 WebView localStorage 里设置级的键（见设计 §1.4）。
         * 键盘高度走原生 feelime_keyboard（物理px），JS 副本是 CSS px，
         * 单位不同不进备份。色彩模式已迁 theme_mode（feelime_keyboard.xml，
         * PREFS_FILES 打包），localStorage 值是迁移前遗留，不进备份。 */
        val WEBVIEW_STORE_KEYS = listOf(
            "feelime_ui_locale",
            "feelime_scrub_speed",
            "feelime_quick_pair",
            "feelime_menu_modes",
            "feelime_mode_order",
        )
    }
}

private fun JSONObject.toMap(): Map<String, JSONObject> {
    val out = HashMap<String, JSONObject>()
    for (name in keys()) optJSONObject(name)?.let { out[name] = it }
    return out
}

/** SharedPreferences 适配。put 按值类型选 put* 方法：读侧有
 * getBoolean（custom_keys.enabled、asr.strip_final_period、auto_check）和
 * getInt（feelime_keyboard 键盘高度），串型会直接 ClassCastException。 */
class AndroidPrefs(private val context: android.content.Context) : PrefsAccess {
    override fun all(prefsName: String): Map<String, Any?> =
        context.getSharedPreferences(prefsName, android.content.Context.MODE_PRIVATE)
            .all

    override fun put(prefsName: String, key: String, value: Any?) {
        val editor = context.getSharedPreferences(prefsName, android.content.Context.MODE_PRIVATE)
            .edit()
        when (value) {
            null -> editor.remove(key)
            is String -> editor.putString(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Double -> editor.putFloat(key, value.toFloat())
            is Set<*> -> editor.putStringSet(key, value.map { it.toString() }.toSet())
            else -> editor.putString(key, value.toString())
        }
        // 同步落盘（codex 终审 P0-2）：恢复是用户显式操作，进程中途被杀
        // 不能丢已写键；恢复自带暂存目录幂等重放。键量级几十，开销可忽略。
        if (!editor.commit()) throw java.io.IOException("preference commit failed")
    }
}
