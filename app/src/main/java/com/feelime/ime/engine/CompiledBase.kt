package com.feelime.ime.engine

import java.io.File
import org.json.JSONObject
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** A slot owns immutable source tables and one disposable native index.
 * Never truncate an existing mapping, including when repairing a bad cache. */
internal object CompiledBase {
    const val INDEX = "feelime-v1.fpy"
    private var cached: Pair<File, ByteBuffer>? = null
    private var failedSlot: File? = null
    private var retryAfter = 0L

    private external fun compile(
        sources: Array<ByteArray>, columns: IntArray, syllables: ByteArray, destination: ByteArray,
    ): Boolean
    private external fun validate(buffer: ByteBuffer): Boolean

    private fun map(file: File): ByteBuffer = FileInputStream(file).use {
        it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size())
    }

    @Synchronized
    fun open(slot: File, syllables: () -> ByteArray): ByteBuffer {
        val target = File(slot, INDEX)
        cached?.takeIf { it.first == target && target.isFile }?.let { return it.second }
        System.loadLibrary("feelime_pinyin")
        val existing = if (target.length() in 8L..(256L shl 20)) map(target).takeIf(::validate) else null
        val result = existing ?: build(slot, target, syllables())
        failedSlot = null
        cached = target to result
        return result
    }

    /** Legacy slots can contain no encodable records. Avoid redoing a full
     * scan on every editor change. Explicit activation still retries now. */
    @Synchronized
    fun forSession(slot: File, load: () -> ByteBuffer): ByteBuffer? {
        if (slot == failedSlot && System.nanoTime() - retryAfter < 0) return null
        return try {
            load().also { failedSlot = null }
        } catch (_: Exception) {
            failedSlot = slot
            retryAfter = System.nanoTime() + 60_000_000_000L
            null
        }
    }

    @Synchronized
    fun publish(source: File, slot: File, metadata: String) {
        val meta = File(source, "meta.json")
        meta.writeText(metadata)
        if (slot.isDirectory) {
            // Reimporting the same content never rewrites live source files.
            // A 12-digit directory prefix alone cannot establish identity.
            val current = File(slot, meta.name)
            val sha = JSONObject(metadata).getString("sha")
            check(sha.isNotBlank() && JSONObject(current.readText()).getString("sha") == sha)
            val index = File(source, INDEX)
            if (index.isFile) check(index.renameTo(File(slot, INDEX)))
            check(meta.renameTo(current))
        } else {
            slot.parentFile?.mkdirs()
            check(source.renameTo(slot))
        }
        cached = null
        failedSlot = null
    }

    // Only the installer worker writes staging. Live sessions use published
    // slots and must not wait for this possibly multi-million-row operation.
    fun stage(source: File, syllables: ByteArray) {
        System.loadLibrary("feelime_pinyin")
        build(source, File(source, INDEX), syllables)
    }

    private fun build(slot: File, target: File, syllables: ByteArray): ByteBuffer {
        // open() serializes live builds. stage() owns a private directory.
        slot.listFiles()?.filter {
            it.isFile && it.name.startsWith("feelime-") && it.name.endsWith(".tmp")
        }?.forEach { check(it.delete()) }
        val files = slot.listFiles().orEmpty().filter {
            it.isFile && it.name.endsWith(".dict.yaml") && it.length() > 0
        }.sortedBy { it.name }
        check(files.isNotEmpty() && files.sumOf { it.length() } <= 150L * 1024 * 1024)
        val fields = files.flatMap { file ->
            val names = DictColumns.read(file)
            listOf(names.indexOf("text"), names.indexOf("code"), names.indexOf("weight"))
        }.toIntArray()
        val tmp = File.createTempFile("feelime-", ".tmp", slot)
        try {
            check(compile(files.map { it.path.toByteArray() }.toTypedArray(), fields, syllables, tmp.path.toByteArray()))
            val verified = map(tmp)
            check(validate(verified))
            check(tmp.renameTo(target))
            return verified
        } finally {
            tmp.delete()
        }
    }
}
