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
    private const val EMPTY = "feelime-v1.empty"
    private class EmptyDictionary : Exception()
    private var cached: Pair<File, ByteBuffer>? = null
    private var failedSlot: File? = null
    private var retryAfter = 0L

    private external fun compile(
        sources: Array<ByteArray>, columns: IntArray, syllables: ByteArray, destination: ByteArray,
    ): Int
    private external fun validate(buffer: ByteBuffer): Boolean

    private fun map(file: File): ByteBuffer = FileInputStream(file).use {
        it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size())
    }

    @Synchronized
    fun open(slot: File, syllables: () -> ByteArray): ByteBuffer {
        val target = File(slot, INDEX)
        cached?.takeIf { it.first == target && target.isFile }?.let { return it.second }
        System.loadLibrary("feelime")
        val existing = if (target.length() in 8L..(256L shl 20)) map(target).takeIf(::validate) else null
        val result = existing ?: build(slot, target, syllables())
        failedSlot = null
        cached = target to result
        return result
    }

    /** Preserve an incompatible legacy slot for Rime. The marker follows
     * the immutable source and index format, not the engine preference. */
    fun prepareSwitch(slot: File, load: () -> ByteBuffer): Boolean {
        return try {
            load()
            true
        } catch (_: EmptyDictionary) {
            File(slot, EMPTY).createNewFile()
            false
        }
    }

    /** Legacy slots can contain no encodable records. Avoid redoing a full
     * scan on every editor change. Explicit activation still retries now. */
    @Synchronized
    fun forSession(slot: File, load: () -> ByteBuffer): ByteBuffer? {
        if (File(slot, EMPTY).isFile && !File(slot, INDEX).isFile) return null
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
            val oldSha = runCatching { JSONObject(current.readText()).getString("sha") }
                .getOrNull()?.takeIf { it.isNotBlank() }
            check(sha.isNotBlank())
            if (oldSha != null) {
                check(oldSha == sha)
            } else {
                // A legacy migration could publish the tables but lose meta.json.
                // Never infer identity from the 12-character directory alone.
                fun tables(dir: File) = checkNotNull(dir.listFiles())
                    .filter { it.isFile && it.name.endsWith(".dict.yaml") }.associateBy { it.name }
                val incoming = tables(source)
                val live = tables(slot)
                check(incoming.isNotEmpty() && live.keys == incoming.keys)
                check(incoming.all { (name, file) ->
                    val original = live.getValue(name)
                    file.length() == original.length() && BaseDictCache.sha(file) == BaseDictCache.sha(original)
                })
            }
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
        System.loadLibrary("feelime")
        build(source, File(source, INDEX), syllables)
    }

    fun validateBuffer(buffer: ByteBuffer): Boolean {
        System.loadLibrary("feelime")
        return validate(buffer)
    }

    /** Compiles one or more `.dict.yaml` files into a standalone validated FPY1 overlay file. */
    fun compileOverlay(files: List<File>, syllables: ByteArray, destination: File) {
        check(files.isNotEmpty())
        System.loadLibrary("feelime")
        val fields = files.flatMap { file ->
            val names = DictColumns.read(file)
            listOf(names.indexOf("text"), names.indexOf("code"), names.indexOf("weight"))
        }.toIntArray()
        destination.parentFile?.mkdirs()
        val tmp = File.createTempFile("feelime-overlay-", ".tmp", destination.parentFile)
        try {
            val result = compile(files.map { it.path.toByteArray() }.toTypedArray(), fields, syllables, tmp.path.toByteArray())
            if (result == -1) throw EmptyDictionary()
            check(result == 1)
            val verified = map(tmp)
            check(validate(verified))
            if (destination.exists()) destination.delete()
            check(tmp.renameTo(destination))
        } finally {
            tmp.delete()
        }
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
            val result = compile(files.map { it.path.toByteArray() }.toTypedArray(), fields, syllables, tmp.path.toByteArray())
            if (result == -1) throw EmptyDictionary()
            check(result == 1)
            val verified = map(tmp)
            check(validate(verified))
            check(tmp.renameTo(target))
            return verified
        } finally {
            tmp.delete()
        }
    }
}
