package com.feelime.ime.engine

import java.io.InputStream

internal abstract class ShapeDecoder : CodeDecoder {
    override fun punctuation(key: Char) = when (key) {
        ',' -> "，"
        '.' -> "。"
        else -> key.toString()
    }
}

/** The bundled table is frequency ordered. Match wildcards on original rows
 * instead of retaining all 145k expanded rows in the IME heap. */
internal class StrokeDecoder(private val source: () -> InputStream) : ShapeDecoder() {
    private data class Row(val code: String, val text: String)
    private var rows = emptyList<Row>()
    override fun open() {
        rows = source().bufferedReader().useLines { lines ->
            lines.mapNotNull { line ->
                val end = line.indexOf('\t')
                if (end <= 0 || '*' in line) return@mapNotNull null
                Row(line.substring(end + 1).substringBefore('\t'), line.substring(0, end))
            }.toList()
        }
        check(rows.isNotEmpty())
    }

    override fun close() { rows = emptyList() }
    override fun accepts(key: Char) = key in "hspnz*"
    override fun display(keys: String) = buildString {
        for (key in keys) append("一丨丿丶乙".getOrNull("hspnz".indexOf(key)) ?: key)
    }

    private fun matches(code: String, keys: String, start: Int, length: Int): Boolean {
        if (code.length < length) return false
        for (i in 0 until length) {
            val key = keys[start + i]
            if (key != '*' && key != code[i]) return false
        }
        return true
    }

    private fun lookup(keys: String): List<String> {
        val exact = linkedSetOf<String>()
        val longer = linkedSetOf<String>()
        for (row in rows) {
            if (!matches(row.code, keys, 0, keys.length)) continue
            if (row.code.length == keys.length) exact.add(row.text) else longer.add(row.text)
        }
        exact.addAll(longer)
        return exact.toList()
    }

    // Prefer the fewest exact characters, allowing completion on the final segment.
    private fun sentence(keys: String): String? {
        val best = arrayOfNulls<String>(keys.length + 1)
        val count = IntArray(keys.length + 1) { Int.MAX_VALUE }
        count[0] = 0
        best[0] = ""
        for (start in keys.indices) {
            val prefix = best[start] ?: continue
            for (row in rows) {
                val end = minOf(start + row.code.length, keys.length)
                if (count[end] <= count[start] + 1 || !matches(row.code, keys, start, end - start)) continue
                count[end] = count[start] + 1
                best[end] = prefix + row.text
            }
        }
        return best.last()
    }

    override fun query(keys: String): List<PinyinChoice> {
        if (keys.isEmpty()) return emptyList()
        val first = keys.substringBefore('\'')
        val words = lookup(first)
        val consumed = minOf(keys.length, first.length + 1)
        return buildList {
            if (consumed < keys.length || words.isEmpty()) {
                val phrase = StringBuilder()
                for (part in keys.trimEnd('\'').split('\'')) {
                    val text = lookup(part).firstOrNull() ?: sentence(part) ?: return@buildList
                    phrase.append(text)
                }
                if (phrase.isNotEmpty()) add(PinyinChoice(keys.length, phrase.toString(), 0.0, false))
            }
            for (word in words) add(PinyinChoice(consumed, word, 0.0, true))
        }
    }
}

/** Normalized, private flypy.dict.yaml. Index original UTF-8 row offsets,
 * never materialize a map of every word and every possible prefix. */
internal class FlypyDecoder(private val source: () -> InputStream) : ShapeDecoder() {
    override val maxCodeLength = 4
    override val separator = false
    override val autoSelectUnique = true
    private var bytes = ByteArray(0)
    private var index = LongArray(0)
    private var weights = FloatArray(0)
    private var order = LongArray(0)
    private var cursor = 0
    private var length = 0
    private var exactCount = 0
    private val visible = mutableListOf<PinyinChoice>()
    private val seen = hashSetOf<String>()

    // Four base-27 digits, zero padded so a prefix covers a continuous interval.
    private fun code(keys: String): Int {
        var value = 0
        for (i in 0..3) value = value * 27 + (keys.getOrNull(i)?.let { it - 'a' + 1 } ?: 0)
        return value
    }

    override fun open() {
        bytes = source().use { it.readBytes() }
        val rows = LongArray(bytes.count { it == 10.toByte() } + 1)
        var size = 0
        var start = 0
        var body = false
        for (end in 0..bytes.size) {
            if (end < bytes.size && bytes[end] != 10.toByte()) continue
            if (!body) {
                body = end - start == 3 && String(bytes, start, 3, Charsets.UTF_8) == "..."
            } else if (end > start) {
                var tab = start
                while (tab < end && bytes[tab] != 9.toByte()) tab++
                var next = tab + 1
                while (next < end && bytes[next] != 9.toByte()) next++
                if (tab > start && next < end && next - tab in 2..5) {
                    val keys = String(bytes, tab + 1, next - tab - 1, Charsets.US_ASCII)
                    if (keys.all { it in 'a'..'z' }) {
                        rows[size++] = (code(keys).toLong() shl 32) or start.toLong()
                    }
                }
            }
            start = end + 1
        }
        check(size > 0)
        rows.sort(0, size)
        index = rows
        weights = FloatArray(size) { i ->
            var start = index[i].toInt()
            repeat(2) {
                while (bytes[start] != 9.toByte()) start++
                start++
            }
            var end = start
            while (end < bytes.size && bytes[end] != 10.toByte()) end++
            if (end > start && bytes[end - 1] == 37.toByte()) end--
            String(bytes, start, end - start, Charsets.US_ASCII).toFloatOrNull()?.takeIf { it.isFinite() } ?: 1f
        }
    }

    override fun close() {
        bytes = ByteArray(0)
        index = LongArray(0)
        weights = FloatArray(0)
        query("")
    }

    private fun lowerBound(value: Int): Int {
        val i = index.binarySearch(value.toLong() shl 32, 0, weights.size)
        return if (i < 0) i.inv() else i
    }

    override fun query(keys: String): List<PinyinChoice> {
        visible.clear()
        seen.clear()
        cursor = 0
        length = keys.length
        if (keys.isEmpty()) {
            order = LongArray(0)
            return visible
        }
        val low = code(keys)
        val left = lowerBound(low)
        val right = lowerBound(code(keys.padEnd(4, 'z')) + 1)
        exactCount = lowerBound(low + 1) - left
        // Signed, monotonically sortable bits for descending finite Float
        // weights. The low half preserves source order for equal codes.
        order = LongArray(right - left) { n ->
            val i = left + n
            val bits = (-weights[i]).toRawBits()
            val sortable = bits xor ((bits shr 31) and Int.MAX_VALUE)
            (sortable.toLong() shl 32) or i.toLong()
        }
        order.sort(0, exactCount)
        order.sort(exactCount, order.size)
        ensureChoices(2) // Distinguish unique four-key words before auto-commit.
        return visible
    }

    override fun ensureChoices(count: Int) {
        while (cursor < order.size && visible.size < count) {
            val exact = cursor < exactCount
            val i = order[cursor++].toInt()
            val start = index[i].toInt()
            var end = start
            while (bytes[end] != 9.toByte()) end++
            val word = String(bytes, start, end - start, Charsets.UTF_8)
            if (seen.add(word)) visible.add(PinyinChoice(length, word, weights[i].toDouble(), exact))
        }
    }
}
