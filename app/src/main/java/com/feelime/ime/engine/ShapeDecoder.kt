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
        index = rows.copyOf(size).also { it.sort() }
    }

    override fun close() {
        bytes = ByteArray(0)
        index = LongArray(0)
    }

    override fun query(keys: String): List<PinyinChoice> {
        if (keys.isEmpty()) return emptyList()
        val low = code(keys)
        val high = code(keys.padEnd(4, 'z'))
        val left = index.binarySearch(low.toLong() shl 32).let { if (it < 0) it.inv() else it }
        val right = index.binarySearch((high + 1L) shl 32).let { if (it < 0) it.inv() else it }
        val byWord = linkedMapOf<String, PinyinChoice>()
        for (i in left until right) {
            val start = index[i].toInt()
            var end = start
            while (end < bytes.size && bytes[end] != 10.toByte()) end++
            val row = String(bytes, start, end - start, Charsets.UTF_8).split('\t')
            val weight = row[2].removeSuffix("%").toDoubleOrNull()?.takeIf { it.isFinite() } ?: 1.0
            val exact = row[1] == keys
            val prev = byWord[row[0]]
            if (prev == null || (exact && !prev.single) || (exact == prev.single && weight > prev.score)) {
                byWord[row[0]] = PinyinChoice(keys.length, row[0], weight, exact)
            }
        }
        return byWord.values.sortedWith(compareByDescending<PinyinChoice> { it.single }.thenByDescending { it.score })
    }
}
