package com.feelime.ime.engine

import android.content.Context
import com.feelime.ime.accel.AccelBackend
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

/**
 * Manages feelime-ml M1 v0.4.1 contextual reranker files under `files/models/pinyin-context/`,
 * including SHA-256 verification, enable/disable preference, and on-demand release download.
 */
internal object ContextRerankStore {
    const val ACTION_CONTEXT_RERANK_CHANGED = "com.feelime.ime.CONTEXT_RERANK_CHANGED"
    private const val PREF_FILE = "feelime_context_rerank"
    private const val KEY_ENABLED = "enabled"
    private const val MODEL_DIR = "models/pinyin-context"
    private const val ASSET_DIR = "pinyin-context"

    const val VERSION = "v0.4.1"
    const val CPU_MODEL_FILE = "electra-rtd-m1-cpu.int8.onnx"
    const val GPU_MODEL_FILE = "electra-rtd-m1-webgpu.fp16.onnx"
    const val VOCAB_FILE = "context.vocab"

    const val CPU_MODEL_BYTES = 13_104_085L
    const val CPU_MODEL_SHA256 = "98c9442df48432a54ea105a71c26fdb3f91e2731d282f506566a5c7949c87dbf"
    const val GPU_MODEL_BYTES = 25_095_836L
    const val GPU_MODEL_SHA256 = "810c016f7a2f5658833267b39fcef2409bf4ff69ade8adf9109660e03082b334"
    const val VOCAB_BYTES = 109_540L
    const val VOCAB_SHA256 = "45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c"
    const val RELEASE_ZIP_BYTES = 33_648_293L

    val RELEASE_URLS: List<String> = listOf(
        "https://modelscope.cn/models/feelime/pinyin-context/resolve/master/v0.4.1/feelime-m1-v0.4.1-release.zip",
        "https://huggingface.co/Feelime/pinyin-context/resolve/main/v0.4.1/feelime-m1-v0.4.1-release.zip",
        "https://gh-proxy.com/https://github.com/feelime/feelime-ml/releases/download/v0.4.1/feelime-m1-v0.4.1-release.zip",
        "https://github.com/feelime/feelime-ml/releases/download/v0.4.1/feelime-m1-v0.4.1-release.zip",
    )

    private val downloading = AtomicBoolean(false)
    @Volatile private var downloadProgress = 0
    @Volatile private var lastError = ""
    @Volatile var activeBackend: AccelBackend? = null
    @Volatile var lastLatencyMs: Double = 0.0

    fun modelDir(context: Context): File = File(context.applicationContext.filesDir, MODEL_DIR)

    fun cpuModelFile(context: Context): File = File(modelDir(context), CPU_MODEL_FILE)
    fun gpuModelFile(context: Context): File = File(modelDir(context), GPU_MODEL_FILE)
    fun vocabFile(context: Context): File = File(modelDir(context), VOCAB_FILE)

    private fun hasBundledAsset(context: Context, name: String): Boolean =
        runCatching {
            val list = context.applicationContext.assets.list(ASSET_DIR)
            list != null && name in list
        }.getOrDefault(false)

    fun isDownloaded(context: Context): Boolean {
        val cpu = cpuModelFile(context)
        val vocab = vocabFile(context)
        return cpu.isFile && cpu.length() == CPU_MODEL_BYTES &&
            vocab.isFile && vocab.length() == VOCAB_BYTES
    }

    fun isBundled(context: Context): Boolean =
        hasBundledAsset(context, CPU_MODEL_FILE) && hasBundledAsset(context, VOCAB_FILE)

    fun isInstalled(context: Context): Boolean =
        isDownloaded(context) || isBundled(context)

    fun isGpuModelInstalled(context: Context): Boolean {
        val gpu = gpuModelFile(context)
        return (gpu.isFile && gpu.length() == GPU_MODEL_BYTES) ||
            hasBundledAsset(context, GPU_MODEL_FILE)
    }

    fun readCpuModel(context: Context): ByteArray {
        val file = cpuModelFile(context)
        if (file.isFile && file.length() == CPU_MODEL_BYTES) {
            return readVerified(file, CPU_MODEL_BYTES, CPU_MODEL_SHA256)
        }
        return readVerifiedAsset(context, CPU_MODEL_FILE, CPU_MODEL_BYTES, CPU_MODEL_SHA256)
    }

    fun readGpuModel(context: Context): ByteArray? {
        val file = gpuModelFile(context)
        if (file.isFile && file.length() == GPU_MODEL_BYTES) {
            return readVerified(file, GPU_MODEL_BYTES, GPU_MODEL_SHA256)
        }
        if (hasBundledAsset(context, GPU_MODEL_FILE)) {
            return readVerifiedAsset(context, GPU_MODEL_FILE, GPU_MODEL_BYTES, GPU_MODEL_SHA256)
        }
        return null
    }

    fun readVocab(context: Context): ByteArray {
        val file = vocabFile(context)
        if (file.isFile && file.length() == VOCAB_BYTES) {
            return readVerified(file, VOCAB_BYTES, VOCAB_SHA256)
        }
        return readVerifiedAsset(context, VOCAB_FILE, VOCAB_BYTES, VOCAB_SHA256)
    }

    private fun readVerifiedAsset(
        context: Context,
        name: String,
        expectedBytes: Long,
        expectedSha256: String,
    ): ByteArray {
        val bytes = context.applicationContext.assets.open("$ASSET_DIR/$name").use { it.readBytes() }
        require(bytes.size.toLong() == expectedBytes && sha256Hex(bytes) == expectedSha256) {
            "Bundled context reranker verification failed for $name"
        }
        return bytes
    }

    fun isEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun isDownloading(): Boolean = downloading.get()

    fun statusJson(context: Context): JSONObject = JSONObject().apply {
        val downloaded = isDownloaded(context)
        val bundled = isBundled(context)
        val installed = downloaded || bundled
        val gpuReady = isGpuModelInstalled(context)
        put("version", VERSION)
        put("installed", installed)
        put("bundled", bundled)
        put("downloaded", downloaded)
        put("gpuModelReady", gpuReady)
        put("enabled", isEnabled(context))
        put("downloading", downloading.get())
        put("progress", downloadProgress)
        put("activeBackend", activeBackend?.wire ?: "")
        put("lastLatencyMs", lastLatencyMs)
        put("error", lastError)
        put("downloadBytes", RELEASE_ZIP_BYTES)
    }

    /** Reads and SHA-256 verifies a pinned model file before handing bytes to ORT. */
    fun readVerified(file: File, expectedBytes: Long, expectedSha256: String): ByteArray {
        require(file.isFile && file.length() == expectedBytes) {
            "Context reranker file missing or size mismatch: ${file.name}"
        }
        val bytes = file.readBytes()
        val digest = sha256Hex(bytes)
        require(digest == expectedSha256) {
            "Context reranker SHA-256 mismatch for ${file.name}"
        }
        return bytes
    }

    /** Atomically unpacks and SHA-256 verifies `feelime-m1-v0.4.1-release.zip` into `files/models/pinyin-context`. */
    fun installFromZip(context: Context, zipStream: InputStream) {
        val root = modelDir(context)
        val staging = File(root.parentFile, "${root.name}.staging.${System.nanoTime()}")
        staging.mkdirs()
        try {
            val wanted = mapOf(
                CPU_MODEL_FILE to (CPU_MODEL_BYTES to CPU_MODEL_SHA256),
                GPU_MODEL_FILE to (GPU_MODEL_BYTES to GPU_MODEL_SHA256),
                VOCAB_FILE to (VOCAB_BYTES to VOCAB_SHA256),
            )
            val seen = HashSet<String>()
            ZipInputStream(BufferedInputStream(zipStream)).use { zis ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val baseName = entry.name.substringAfterLast('/')
                    val spec = wanted[baseName]
                    if (!entry.isDirectory && spec != null) {
                        val dest = File(staging, baseName)
                        val md = MessageDigest.getInstance("SHA-256")
                        var total = 0L
                        FileOutputStream(dest).use { out ->
                            while (true) {
                                val read = zis.read(buf)
                                if (read < 0) break
                                out.write(buf, 0, read)
                                md.update(buf, 0, read)
                                total += read
                            }
                        }
                        val digest = md.digest().joinToString("") { "%02x".format(it) }
                        require(total == spec.first && digest == spec.second) {
                            "Verification failed for $baseName (bytes=$total)"
                        }
                        seen.add(baseName)
                    }
                    zis.closeEntry()
                }
            }
            require(CPU_MODEL_FILE in seen && VOCAB_FILE in seen) {
                "Release archive missing required M1 model files"
            }
            root.mkdirs()
            for (name in seen) {
                val src = File(staging, name)
                val dst = File(root, name)
                if (dst.exists()) dst.delete()
                check(src.renameTo(dst)) { "Failed to publish $name" }
            }
            lastError = ""
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Downloads and installs M1 v0.4.1 release zip with automatic mirror fallback. */
    fun downloadAndInstall(
        context: Context,
        urls: List<String> = RELEASE_URLS,
        onProgress: (Int) -> Unit = {},
    ): Boolean {
        if (!downloading.compareAndSet(false, true)) return false
        downloadProgress = 0
        lastError = ""
        val tmpZip = File(context.applicationContext.cacheDir, "feelime-m1-$VERSION.zip.part")
        try {
            var lastFailure: Throwable? = null
            for (rawUrl in urls) {
                val ok = runCatching {
                    downloadToFile(rawUrl, tmpZip) { pct ->
                        downloadProgress = pct
                        onProgress(pct)
                    }
                    tmpZip.inputStream().use { installFromZip(context, it) }
                }.onFailure { lastFailure = it }.isSuccess
                if (ok) {
                    downloadProgress = 100
                    onProgress(100)
                    return true
                }
            }
            lastError = (lastFailure?.message ?: "download_failed").take(140)
            return false
        } finally {
            tmpZip.delete()
            downloading.set(false)
        }
    }

    fun uninstall(context: Context) {
        modelDir(context).deleteRecursively()
        activeBackend = null
        lastLatencyMs = 0.0
        lastError = ""
    }

    private fun downloadToFile(rawUrl: String, dest: File, onProgress: (Int) -> Unit) {
        dest.parentFile?.mkdirs()
        val conn = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
        }
        try {
            val code = conn.responseCode
            require(code in 200..299) { "HTTP $code from $rawUrl" }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: RELEASE_ZIP_BYTES
            var readTotal = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        readTotal += n
                        val pct = ((readTotal * 95) / total).toInt().coerceIn(0, 95)
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
