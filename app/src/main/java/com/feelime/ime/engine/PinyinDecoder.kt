package com.feelime.ime.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class PinyinChoice(
    val consumed: Int,
    val text: String,
    val score: Double,
    val single: Boolean,
    val pinned: Boolean = false,
)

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
    private var overlays: (() -> List<Pair<ByteBuffer, Float>>)? = null
    private var literalCodes = false

    fun withBase(literal: Boolean, load: () -> ByteBuffer?): PinyinDecoder = apply {
        check(handle == 0L)
        literalCodes = literal
        custom = load
    }

    fun withOverlays(load: () -> List<Pair<ByteBuffer, Float>>): PinyinDecoder = apply {
        check(handle == 0L)
        overlays = load
    }

    @Synchronized
    override fun open() {
        check(handle == 0L)
        System.loadLibrary("feelime")
        val replacement = custom?.invoke()
        val buffer = replacement ?: bundled(map)
        handle = createSpelling(buffer, nineKey, replacement != null && literalCodes, mappings?.invoke()?.also { check(it.isNotEmpty()) } ?: ByteArray(0))
        check(handle != 0L)
        overlays?.invoke()?.forEach { (overlayBuf, penalty) ->
            attachOverlay(handle, overlayBuf, penalty)
        }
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
        return parseChoices(checkNotNull(decodeBatch(handle, keys, marker != null)))
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0L
    }

    private external fun createSpelling(buffer: ByteBuffer, nineKey: Boolean, literal: Boolean, mappings: ByteArray): Long
    private external fun attachOverlay(handle: Long, buffer: ByteBuffer, penalty: Float): Boolean
    private external fun decodeBatch(handle: Long, keys: ByteArray?, grouped: Boolean): ByteArray?
    private external fun destroy(handle: Long)

    companion object {
        // See appendChoice in feelime.cpp. Length is measured in UTF-8 bytes.
        internal fun parseChoices(bytes: ByteArray): List<PinyinChoice> {
            if (bytes.isEmpty()) return emptyList()
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val choices = ArrayList<PinyinChoice>(32)
            while (data.hasRemaining()) {
                check(data.remaining() >= 12)
                val keys = data.short.toInt()
                val single = data.short.toInt()
                val length = data.int
                val score = data.float.toDouble()
                check(keys in 1..256 && single in 0..1 && length in 1..data.remaining() && score.isFinite())
                val text = String(bytes, data.position(), length, Charsets.UTF_8)
                data.position(data.position() + length)
                choices.add(PinyinChoice(keys, text, score, single == 1))
            }
            return choices
        }

        // A single immutable bundled mapping per process. Never cache a session or input.
        private var dictionary: ByteBuffer? = null

        @Synchronized
        private fun bundled(map: () -> ByteBuffer): ByteBuffer {
            dictionary?.let { return it }
            val buffer = map().asReadOnlyBuffer()
            buffer.clear()
            // Gradle pins the asset and extraction verifies it before publishing.
            // Imported mappings still go through CompiledBase.validate.
            check(buffer.isDirect && buffer.remaining() >= 8)
            dictionary = buffer
            return buffer
        }
    }
}
