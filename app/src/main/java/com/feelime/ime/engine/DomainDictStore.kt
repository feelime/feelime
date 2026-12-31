package com.feelime.ime.engine

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap

/**
 * Optional specialty / domain dictionaries stacked onto libfeelime via read-only FPY1 overlays.
 * Downloaded on demand from pinned upstream GPL-3.0 rime-frost cell tables, compiled locally
 * with libfeelime's native compiler in milliseconds, and toggled instantaneously without
 * recompiling the base dictionary.
 */
internal object DomainDictStore {
    const val ACTION_DOMAIN_DICTS_CHANGED = "com.feelime.ime.DOMAIN_DICTS_CHANGED"
    private const val PREF_FILE = "feelime_domain_dicts"
    private const val KEY_ENABLED = "enabled_ids"
    private const val STORAGE_DIR = "models/domain-dicts"
    private const val FROST_COMMIT = "cc4e98a43832c7ad69986d74b311767ea21211f4"

    private val RAW_BASES = listOf(
        "https://gh-proxy.com/https://raw.githubusercontent.com/gaboolic/rime-frost/$FROST_COMMIT/",
        "https://raw.githubusercontent.com/gaboolic/rime-frost/$FROST_COMMIT/",
    )

    data class DomainPack(
        val id: String,
        val titleZh: String,
        val titleEn: String,
        val descZh: String,
        val descEn: String,
        val upstreamPaths: List<String>,
        val approxKb: Int,
        val penalty: Float,
    )

    val CATALOG: List<DomainPack> = listOf(
        DomainPack(
            id = "tech",
            titleZh = "计算机与 AI 扩展",
            titleEn = "CS & AI Extended",
            descZh = "补充开发术语、AI 模型名、输入法与高频网络新词",
            descEn = "Extra engineering, AI, input-method and modern tech terms",
            upstreamPaths = listOf(
                "cn_dicts_cell/computer.dict.yaml",
                "cn_dicts_cell/inputmethod.dict.yaml",
                "cn_dicts/others.dict.yaml",
            ),
            approxKb = 155,
            penalty = 1.0f,
        ),
        DomainPack(
            id = "medical",
            titleZh = "医学与药学",
            titleEn = "Medical & Pharma",
            descZh = "疾病名称、临床术语、药品与解剖词汇",
            descEn = "Clinical, disease, drug and anatomy terminology",
            upstreamPaths = listOf("cn_dicts_cell/medication.dict.yaml"),
            approxKb = 5400,
            penalty = 1.5f,
        ),
        DomainPack(
            id = "stem",
            titleZh = "数理化与理工",
            titleEn = "Math, Physics & Chemistry",
            descZh = "数学、物理、化学与工程学科专有名词",
            descEn = "Mathematics, physics, chemistry and engineering terms",
            upstreamPaths = listOf("cn_dicts_cell/shulihua.dict.yaml"),
            approxKb = 1300,
            penalty = 1.5f,
        ),
        DomainPack(
            id = "culture",
            titleZh = "历史、文学与成语",
            titleEn = "History, Literature & Idioms",
            descZh = "历史人名典故、古籍诗词与成语扩展",
            descEn = "Historical terms, classical literature and idioms",
            upstreamPaths = listOf(
                "cn_dicts_cell/history.dict.yaml",
                "cn_dicts_cell/literature.dict.yaml",
                "cn_dicts_cell/idiom.dict.yaml",
            ),
            approxKb = 3450,
            penalty = 1.5f,
        ),
        DomainPack(
            id = "places",
            titleZh = "地名、地铁站与地质",
            titleEn = "Places, Metro & Geology",
            descZh = "城市地铁站点、街道地标与地理地质术语",
            descEn = "Metro stations, local landmarks and geology terms",
            upstreamPaths = listOf(
                "cn_dicts_cell/place.dict.yaml",
                "cn_dicts_cell/geography.dict.yaml",
            ),
            approxKb = 270,
            penalty = 1.5f,
        ),
        DomainPack(
            id = "food",
            titleZh = "美食与菜谱",
            titleEn = "Food & Cuisine",
            descZh = "地方菜名、食材、饮品与餐饮词汇",
            descEn = "Dishes, ingredients and culinary vocabulary",
            upstreamPaths = listOf("cn_dicts_cell/food.dict.yaml"),
            approxKb = 4470,
            penalty = 1.5f,
        ),
        DomainPack(
            id = "acg",
            titleZh = "游戏与二次元",
            titleEn = "Games & Anime",
            descZh = "游戏术语、动漫角色名与战国/奇幻人名（自动降权，不干扰日常词）",
            descEn = "Gaming terms and anime/character names (down-weighted)",
            upstreamPaths = listOf(
                "cn_dicts_cell/game.dict.yaml",
                "cn_dicts_cell/name2.dict.yaml",
            ),
            approxKb = 5850,
            penalty = 2.5f,
        ),
    )

    private val busyPacks = ConcurrentHashMap<String, Int>() // id -> progress 0..100
    private val errorPacks = ConcurrentHashMap<String, String>()
    private val mappedCache = ConcurrentHashMap<String, Pair<Long, ByteBuffer>>() // id -> (mtime, buf)

    fun findPack(id: String): DomainPack? = CATALOG.firstOrNull { it.id == id }

    fun storageDir(context: Context): File = File(context.applicationContext.filesDir, STORAGE_DIR)

    fun fpyFile(context: Context, id: String): File = File(storageDir(context), "$id.fpy")

    fun enabledIds(context: Context): Set<String> =
        context.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .getStringSet(KEY_ENABLED, emptySet())
            .orEmpty()
            .filter { findPack(it) != null }
            .toSet()

    fun setEnabled(context: Context, id: String, enabled: Boolean) {
        if (findPack(id) == null) return
        val prefs = context.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val next = enabledIds(context).toMutableSet()
        if (enabled) next.add(id) else next.remove(id)
        prefs.edit().putStringSet(KEY_ENABLED, next).apply()
    }

    fun isInstalled(context: Context, id: String): Boolean {
        val f = fpyFile(context, id)
        return f.isFile && f.length() >= 8L
    }

    fun isBusy(id: String): Boolean = busyPacks.containsKey(id)

    fun statusJson(context: Context): JSONObject {
        val enabled = enabledIds(context)
        val items = JSONArray()
        for (pack in CATALOG) {
            val file = fpyFile(context, pack.id)
            val installed = file.isFile && file.length() >= 8L
            items.put(JSONObject().apply {
                put("id", pack.id)
                put("titleZh", pack.titleZh)
                put("titleEn", pack.titleEn)
                put("descZh", pack.descZh)
                put("descEn", pack.descEn)
                put("approxKb", pack.approxKb)
                put("installed", installed)
                put("fpyBytes", if (installed) file.length() else 0L)
                put("enabled", pack.id in enabled && installed)
                put("busy", busyPacks.containsKey(pack.id))
                put("progress", busyPacks[pack.id] ?: 0)
                put("error", errorPacks[pack.id] ?: "")
            })
        }
        return JSONObject().apply {
            put("supported", PinyinBackend.useFeelime(context))
            put("items", items)
        }
    }

    /** Returns validated read-only overlay ByteBuffers for all currently enabled & installed domain packs. */
    @Synchronized
    fun activeOverlays(context: Context): List<Pair<ByteBuffer, Float>> {
        val enabled = enabledIds(context)
        if (enabled.isEmpty()) return emptyList()
        val out = ArrayList<Pair<ByteBuffer, Float>>(enabled.size)
        for (pack in CATALOG) {
            if (pack.id !in enabled) continue
            val file = fpyFile(context, pack.id)
            if (!file.isFile || file.length() !in 8L..(128L shl 20)) continue
            val mtime = file.lastModified()
            val cached = mappedCache[pack.id]
            val buf = if (cached != null && cached.first == mtime) {
                cached.second
            } else {
                val mapped = runCatching {
                    FileInputStream(file).use {
                        it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size())
                    }
                }.getOrNull() ?: continue
                if (!CompiledBase.validateBuffer(mapped)) continue
                mappedCache[pack.id] = mtime to mapped
                mapped
            }
            out.add(buf.asReadOnlyBuffer() to pack.penalty)
        }
        return out
    }

    /** Downloads upstream GPL-3.0 YAML(s) and compiles to `<id>.fpy` via libfeelime. */
    fun downloadAndInstall(
        context: Context,
        id: String,
        onProgress: (Int) -> Unit = {},
    ): Boolean {
        val pack = findPack(id) ?: return false
        if (busyPacks.putIfAbsent(id, 0) != null) return false
        errorPacks.remove(id)
        val app = context.applicationContext
        val staging = File(app.cacheDir, "domain-dict-$id-${System.nanoTime()}")
        staging.mkdirs()
        try {
            val downloaded = ArrayList<File>(pack.upstreamPaths.size)
            val totalFiles = pack.upstreamPaths.size
            for ((idx, rel) in pack.upstreamPaths.withIndex()) {
                val localFile = File(staging, rel.substringAfterLast('/'))
                var lastErr: Throwable? = null
                var ok = false
                for (base in RAW_BASES) {
                    val res = runCatching {
                        downloadFile(base + rel, localFile) { filePct ->
                            val overall = (((idx * 100) + filePct) * 80) / (totalFiles * 100)
                            busyPacks[id] = overall.coerceIn(0, 80)
                            onProgress(overall.coerceIn(0, 80))
                        }
                    }
                    if (res.isSuccess) {
                        ok = true
                        break
                    }
                    lastErr = res.exceptionOrNull()
                }
                if (!ok) {
                    errorPacks[id] = (lastErr?.message ?: "download_failed").take(120)
                    return false
                }
                downloaded.add(localFile)
            }
            busyPacks[id] = 85
            onProgress(85)
            val syllables = app.assets.open("engine-data/rime/luna_pinyin.prism.txt").use { it.readBytes() }
            val dest = fpyFile(app, id)
            dest.parentFile?.mkdirs()
            CompiledBase.compileOverlay(downloaded, syllables, dest)
            mappedCache.remove(id)
            setEnabled(app, id, true)
            busyPacks[id] = 100
            onProgress(100)
            return true
        } catch (t: Throwable) {
            errorPacks[id] = (t.message ?: t.javaClass.simpleName).take(120)
            return false
        } finally {
            staging.deleteRecursively()
            busyPacks.remove(id)
        }
    }

    fun deletePack(context: Context, id: String) {
        if (findPack(id) == null) return
        setEnabled(context, id, false)
        mappedCache.remove(id)
        errorPacks.remove(id)
        fpyFile(context, id).delete()
    }

    private fun downloadFile(rawUrl: String, dest: File, onProgress: (Int) -> Unit) {
        val conn = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
        }
        try {
            val code = conn.responseCode
            require(code in 200..299) { "HTTP $code" }
            val total = conn.contentLengthLong
            var readTotal = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        readTotal += n
                        if (total > 0) {
                            val pct = ((readTotal * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }
}
