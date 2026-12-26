package com.feelime.ime.engine

import java.nio.ByteBuffer
import java.security.MessageDigest

internal data class PinyinChoice(val consumed: Int, val text: String, val score: Double, val single: Boolean)

/** The verified, read-only mapping must outlive every native access. */
internal class PinyinDecoder @JvmOverloads constructor(
    private val mappings: (() -> ByteArray)? = null,
    private val semicolon: Boolean = false,
    private val nineKey: Boolean = false,
    private val marker: String? = null,
    private val map: () -> ByteBuffer,
) : CodeDecoder {
    override fun accepts(key: Char) = super.accepts(key) || mappings != null && ((semicolon && key == ';') ||
        (nineKey && key in '2'..'9') || (marker == "X" && key == 'X'))

    override fun endsInPick(keys: String): Boolean {
        val prefix = marker ?: return false
        val last = keys.lastIndexOf('\'') + 1
        return keys.length > last + prefix.length && keys.startsWith(prefix, last)
    }

    override fun visibleText(raw: String): String = when (marker) {
        "X" -> raw.replace("X", "")
        "vv" -> raw.split('\'').joinToString("'") { it.removePrefix("vv") }
        else -> raw
    }
    private var handle = 0L
    private var custom: (() -> ByteBuffer?)? = null
    private var literalCodes = false

    fun withBase(literal: Boolean, load: () -> ByteBuffer?): PinyinDecoder = apply {
        check(handle == 0L)
        literalCodes = literal
        custom = load
    }

    @Synchronized
    override fun open() {
        check(handle == 0L)
        System.loadLibrary("feelime_pinyin")
        val replacement = custom?.invoke()
        val buffer = replacement ?: verified(map)
        handle = createSpelling(buffer, nineKey, replacement != null && literalCodes, mappings?.invoke()?.also { check(it.isNotEmpty()) } ?: ByteArray(0))
        check(handle != 0L)
    }

    @Synchronized
    override fun query(keys: String): List<PinyinChoice> {
        return decode(keys.toByteArray(Charsets.US_ASCII))
    }

    // null advances the current dictionary cursor. Empty input resets it.
    @Synchronized
    override fun moreChoices() = decode(null)

    private fun decode(keys: ByteArray?): List<PinyinChoice> {
        check(handle != 0L)
        val bytes = checkNotNull(decodeKeys(handle, keys, marker != null))
        return bytes.toString(Charsets.UTF_8).lineSequence().filter { it.isNotEmpty() }.map {
            val parts = it.split('\t', limit = 4)
            PinyinChoice(parts[0].toInt(), parts[3], parts[1].toDouble(), parts[2] == "1")
        }.toList()
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0L
    }

    private external fun createSpelling(buffer: ByteBuffer, nineKey: Boolean, literal: Boolean, mappings: ByteArray): Long
    private external fun decodeKeys(handle: Long, keys: ByteArray?, grouped: Boolean): ByteArray?
    private external fun destroy(handle: Long)

    companion object {
        // A single immutable APK mapping per process. Never cache a session or input.
        private var dictionary: ByteBuffer? = null

        @Synchronized
        private fun verified(map: () -> ByteBuffer): ByteBuffer {
            dictionary?.let { return it }
            val buffer = map().asReadOnlyBuffer()
            buffer.clear()
            check(buffer.isDirect && buffer.capacity() == 25022463)
            val digest = MessageDigest.getInstance("SHA-256").apply { update(buffer.duplicate()) }
            if (digest.digest().joinToString("") { "%02x".format(it) } != SHA256) {
                throw EngineFailure(EngineCode.ENGINE_DATA_MISMATCH)
            }
            dictionary = buffer
            return buffer
        }

        private const val SHA256 = "e771be5b71d37894ea84675bb043da62f8f388c07c44ccca66a61e024e0a5819"
    }
}
