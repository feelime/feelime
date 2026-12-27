package com.feelime.ime.engine

import android.content.Context
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

/**
 * Deploys the bundled engine data from APK assets into app-private storage
 * using the staging/rename harness proven by the native smoke spike: copying
 * happens in the background while the no-learning Direct engine keeps the
 * keyboard inputable, and a language only becomes selectable once its data
 * is deployed and hash-verified. Any deployed byte that no longer matches
 * the bundled manifest flips [mismatched], which surfaces to the coordinator
 * as ENGINE_DATA_MISMATCH (the N01 production trigger).
 */
object EngineDataStore {
    private const val ASSET_ROOT = "engine-data"
    private const val MANIFEST_ASSET = "$ASSET_ROOT/MANIFEST.json"

    private const val JAPANESE = "mozc/mozc.data"
    private const val REVISION = "49847927dc03ae20f2cedf93d2de34b607fa26e3"
    private const val DATA_PATH = "app/src/main/assets/engine-data/$JAPANESE"
    private val japaneseSources = listOf(
        "https://cdn.jsdelivr.net/gh/feelime/feelime@$REVISION/$DATA_PATH",
        "https://raw.githubusercontent.com/feelime/feelime/$REVISION/$DATA_PATH",
    )
    private var nextSource = 0

    @Volatile private var mismatch = false
    @Volatile private var deployFailed = false

    fun ensureAsync(context: Context, onComplete: () -> Unit = {}) {
        val appContext = context.applicationContext
        Thread {
            runCatching { ensure(appContext) }
            onComplete()
        }.apply { isDaemon = true }.start()
    }

    /** 同步部署（词库导入入口用）：ensureAsync 只挂在 IME service 的
     *  onCreate——装新 APK 后直接进设置页（service 未起）时部署从未
     *  跑过，verifyGroup 恒 null，导入必报 ENGINE_NOT_READY。已在
     *  worker 线程，阻塞拷贝可接受。 */
    fun ensureSync(context: Context) {
        runCatching { ensure(context.applicationContext) }
    }

    fun mismatched(): Boolean = mismatch

    /** Fast pointer check used for the HTML mode menu (no hashing). */
    fun isModeReady(context: Context, mode: InputMode, forRime: Boolean = false): Boolean {
        if (!forRime && PinyinBackend.useFeelime(context)) {
            when (mode) {
                InputMode.PINYIN, InputMode.DOUBLE_PINYIN, InputMode.T9, InputMode.STROKE -> return true
                InputMode.FLYPY -> return PinyinBackend.shapeTable(context).isFile
                else -> Unit
            }
        }
        val root = readyRoot(context) ?: return false
        return when (mode) {
            InputMode.DIRECT -> true
            // 外挂键盘是独立菜单项，就绪由键盘目录的 available 字段判定；
            // 内置 26 键只认自己的 schema，不被外挂安装状态影响。
            InputMode.PINYIN -> File(root, "rime/luna_pinyin.schema.yaml").isFile
            InputMode.DOUBLE_PINYIN ->
                File(root, "rime/${DoublePinyinScheme.schemaId(context)}.schema.yaml").isFile
            // #35：基底自定义时 T9 就绪看 staging 产物（大词库跳编 T9 后
            // 模式自动隐藏；shared 的 t9 prism 是按内置 table 编的，
            // 配自定义 table 会错位候选，不能拿来用）。
            InputMode.T9 ->
                if (File(context.filesDir, "rime-user/build/luna_pinyin.table.bin").isFile)
                    File(context.filesDir, "rime-user/build/luna_pinyin_t9.prism.bin").isFile
                else File(root, "rime/luna_pinyin_t9.schema.yaml").isFile
            InputMode.STROKE -> File(root, "rime/feelime_stroke.schema.yaml").isFile
            // #20 音形码表：产物不在 engine-data（用户设备端编译），就绪 =
            // staging 里 table 存在（未导入时模式菜单不显示）。
            InputMode.FLYPY -> BaseDictInstaller.isFlypyInstalled(context)
            InputMode.FRENCH -> File(root, "hunspell/fr.aff").isFile
            InputMode.RUSSIAN -> File(root, "hunspell/ru_RU.aff").isFile
            InputMode.JAPANESE -> japaneseReady(context)
            // 手写（design/handwriting.md §3）不在 engine-data：就绪 =
            // 模型内置资产落地，由 FeelimeService 按 OchwproEngine 判定。
            InputMode.HANDWRITING -> false
        }
    }

    private fun japaneseReady(context: Context): Boolean {
        val file = readyFile(context, JAPANESE) ?: return false
        return file.length() == manifest(context)?.files?.get(JAPANESE)?.bytes
    }

    @Volatile private var download = "missing"

    fun japaneseStatus(context: Context): String = if (japaneseReady(context)) "ready" else download

    @Synchronized
    fun downloadJapanese(context: Context, complete: () -> Unit) {
        if (download.startsWith("loading") || japaneseReady(context)) return
        // Only change source on explicit retry. Never spend another 18 MiB automatically.
        val url = japaneseSources[nextSource]
        nextSource = (nextSource + 1) % japaneseSources.size
        download = "loading0"
        val app = context.applicationContext
        kotlin.concurrent.thread(name = "MozcDictionary") {
            download = try {
                ensure(app)
                val entry = checkNotNull(manifest(app)?.files?.get(JAPANESE))
                val file = File(checkNotNull(readyRoot(app)), JAPANESE)
                val conn = java.net.URL(url).openConnection() as javax.net.ssl.HttpsURLConnection
                try {
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    conn.instanceFollowRedirects = false
                    check(conn.responseCode == 200)
                    DictionaryFile.install(file, entry.bytes, entry.sha256, { download = "loading$it" }) {
                        conn.inputStream
                    }
                } finally {
                    conn.disconnect()
                }
                "missing" // readiness is determined by the file, including after a restart
            } catch (e: Exception) {
                android.util.Log.w("FeelimeEngine", "Japanese dictionary download failed", e)
                "error"
            }
            complete()
        }
    }

    /** 已部署版本目录内经 MANIFEST 校验部署的文件；未就绪返回 null。 */
    fun readyFile(context: Context, path: String): File? {
        val root = readyRoot(context) ?: return null
        return File(root, path).takeIf { it.isFile }
    }

    /** 模糊音开启时返回 schema id，并把该掩码的预编译 prism 物化为
     * schema 期望的文件名（运行时只加载 prism，不重跑 algebra）。
     * 掩码为 0 或数据未就绪/变体缺失时返回 null（调用方回落严格全拼）。
     * 变体源两处（issue #23 基底换装）：用户自定义词库的设备端编译产物
     * （`rime-user/build/`，与用户 table 同场编译，优先）或内置 frost 的
     * 预编译变体（shared 根）。物化目标仍是 shared 根的 active 名——
     * librime 按 user/build > shared 顺序找 prism，但 active 由本机制
     * 管理（不在 MANIFEST、不进 build）。 */
    fun fuzzySchemaId(context: Context): String? =
        fuzzyVariantSchemaId(context, FuzzyPinyin.SCHEMA_ID)

    /** T9 九宫格的模糊 schema（issue #73：模糊音扩展到全部拼音类键盘，
     *  双拼除外）：与全拼同掩码同机制；变体缺失（资产未部署 / custom
     *  补编未完成或被 T9 内存门跳过）时返回 null，调用方回落严格 T9。 */
    fun t9FuzzySchemaId(context: Context): String? =
        fuzzyVariantSchemaId(context, FuzzyPinyin.T9_SCHEMA_ID)

    /** 全拼与 T9 共用的模糊变体物化（schemaId = luna_pinyin_fuzzy 或
     *  luna_pinyin_t9_fuzzy），语义同上。 */
    private fun fuzzyVariantSchemaId(context: Context, schemaId: String): String? {
        val mask = FuzzyPinyin.mask(context)
        if (mask == 0) return null
        val root = readyRoot(context) ?: return null
        if (!File(root, "rime/$schemaId.schema.yaml").isFile) return null
        val userVariant = File(
            context.filesDir, "rime-user/build/${schemaId}_m$mask.prism.bin",
        )
        val sharedVariant = File(root, "rime/${schemaId}_m$mask.prism.bin")
        // codex 二轮 P2-C：基底是用户自定义（staging 有自编 table）时只认
        // 自编变体——shared 变体是按内置 table 编的，跨基底配对出错位候选。
        // 缺口返回 null 走严格形态，补编由 ensureFuzzyVariantIfNeeded 负责。
        val customBase = File(context.filesDir, "rime-user/build/luna_pinyin.table.bin").isFile
        // codex 三轮 P1-2：自编变体还要无编译事务位（半截 prism 不可用）。
        val userIntact = !customBase ||
            com.feelime.ime.engine.BaseDictInstaller.fuzzyVariantIntact(context, mask, schemaId)
        val variant = userVariant.takeIf { it.isFile && userIntact }
            ?: sharedVariant.takeIf { it.isFile && !customBase }
        val active = File(root, "rime/$schemaId.prism.bin")
        if (variant == null) return null
        // active 不在 MANIFEST 里，长度相等的内容损坏无法被启动校验发现：
        // 以内容一致为准，不一致就一律从已校验的变体重新物化
        // （codex round-1 P2-5）。
        if (!active.isFile || active.length() != variant.length() ||
            !active.inputStream().use { it.readBytes() }.contentEquals(
                variant.inputStream().use { it.readBytes() })
        ) {
            android.util.Log.w("FeelimeEngine", "fuzzy prism re-materialize: ${active.name} (mask=$mask)")
            variant.copyTo(active, overwrite = true)
        }
        return schemaId
    }

    /**
     * Full hash verification for one engine group ("rime"/"hunspell"/"mozc").
     * Returns the ready data root, or null when the group is not deployed;
     * a hash mismatch sets the mismatch flag and also returns null.
     */
    fun verifyGroup(context: Context, group: String): File? {
        val root = readyRoot(context) ?: return null
        val manifest = manifest(context) ?: return null
        manifest.files.forEach { (path, entry) ->
            if (!path.startsWith("$group/")) return@forEach
            val file = File(root, path)
            if (!file.isFile || file.length() != entry.bytes || sha256(file) != entry.sha256) {
                if (path == JAPANESE) {
                    if (file.isFile) file.delete()
                    return null
                }
                mismatch = true
                return null
            }
        }
        return root
    }

    private fun readyRoot(context: Context): File? {
        // the CURRENT APK manifest hash is the only pointer. Never
        // select by directory-name ordering — an older version whose hash
        // sorts later would win forever and report a permanent mismatch.
        val parsed = manifest(context) ?: return null
        val version = parsed.version
        val target = File(File(context.filesDir, "engine-data/versions"), version)
        return if (File(target, ".ready").isFile) target else null
    }

    @Synchronized
    private fun ensure(context: Context) {
        val manifest = manifest(context) ?: run {
            android.util.Log.w("FeelimeEngine", "engine data deploy: manifest unreadable")
            deployFailed = true
            return
        }
        val version = manifest.version
        val versions = File(context.filesDir, "engine-data/versions").apply { mkdirs() }
        val target = File(versions, version)
        if (File(target, ".ready").isFile) return
        val staging = File(versions, ".staging-$version")
        staging.deleteRecursively()
        staging.mkdirs()
        manifest.files.forEach { (path, entry) ->
            if (path == JAPANESE) {
                // Reuse a verified download (or the old bundled copy) across manifest updates.
                val old = versions.listFiles()?.asSequence()?.filter { File(it, ".ready").isFile }
                    ?.map { File(it, path) }?.firstOrNull {
                        it.isFile && it.length() == entry.bytes && sha256(it) == entry.sha256
                    }
                if (old != null) runCatching { old.copyTo(File(staging, path)) }
                    .onFailure { File(staging, path).delete() }
                return@forEach
            }
            val outFile = File(staging, path)
            outFile.parentFile?.mkdirs()
            // 资产缺包（如 aapt2 改名 .gz）必须响亮：静默吞掉会退化成
            // 「引擎永远 init 失败」的远端症状（2026-09-13 实录）。
            val stream = runCatching { context.assets.open("$ASSET_ROOT/$path") }
                .onFailure {
                    android.util.Log.w(
                        "FeelimeEngine",
                        "engine data deploy: asset missing $path (${it.message})",
                    )
                }.getOrNull() ?: run {
                deployFailed = true
                staging.deleteRecursively()
                return
            }
            stream.use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                    // durable deploy — every byte is on disk before
                    // the version can be marked ready.
                    output.fd.sync()
                }
            }
            if (outFile.length() != entry.bytes || sha256(outFile) != entry.sha256) {
                android.util.Log.w(
                    "FeelimeEngine",
                    "engine data deploy: hash mismatch $path",
                )
                mismatch = true
                staging.deleteRecursively()
                return
            }
        }
        File(staging, ".ready").outputStream().use { output ->
            output.write("ok\n".toByteArray())
            output.fd.sync()
        }
        syncDirectory(staging)
        if (target.isDirectory) target.deleteRecursively()
        if (!staging.renameTo(target)) {
            staging.deleteRecursively()
            deployFailed = true
            return
        }
        syncDirectory(versions)
        // Only now is the current version complete and hash-verified, so any
        // other deployed version is safe to reclaim (cleanup rule).
        versions.listFiles { file -> file.isDirectory }
            ?.filter { it.name != version && !it.name.startsWith(".staging-") }
            ?.forEach { it.deleteRecursively() }
        versions.listFiles { file -> file.name.startsWith(".staging-") }
            ?.forEach { it.deleteRecursively() }
    }

    private fun syncDirectory(dir: File) {
        // Best-effort POSIX directory fsync so the rename itself survives
        // power loss; failures are non-fatal on filesystems that refuse it.
        runCatching {
            val fd = android.system.Os.open(dir.absolutePath, android.system.OsConstants.O_RDONLY, 0)
            try {
                android.system.Os.fsync(fd)
            } finally {
                android.system.Os.close(fd)
            }
        }
    }

    internal data class ParsedManifest(val version: String, val files: Map<String, Entry>) {
        data class Entry(val sha256: String, val bytes: Long)
    }

    @Volatile private var cachedManifest: ParsedManifest? = null
    // 首次查询只等清单解析，不能被 ensure 持有的部署锁拖到复制/fsync 结束。
    private val manifestLock = Any()

    private fun manifest(context: Context): ParsedManifest? = manifest { readManifest(context) }

    internal fun manifest(read: () -> ParsedManifest?): ParsedManifest? {
        cachedManifest?.let { return it }
        return synchronized(manifestLock) {
            cachedManifest ?: read()?.also { cachedManifest = it }
        }
    }

    private fun readManifest(context: Context): ParsedManifest? {
        val raw = runCatching { context.assets.open(MANIFEST_ASSET).use { it.readBytes() } }
            .getOrNull() ?: return null
        return runCatching {
            val json = JSONObject(String(raw, Charsets.UTF_8))
            val filesObject = json.getJSONObject("files")
            val files = mutableMapOf<String, ParsedManifest.Entry>()
            for (key in filesObject.keys()) {
                val entry = filesObject.getJSONObject(key)
                files[key] = ParsedManifest.Entry(entry.getString("sha256"), entry.getLong("bytes"))
            }
            ParsedManifest(sha256(raw), files)
        }.getOrNull()
    }

    private fun sha256(file: File): String =
        file.inputStream().use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
