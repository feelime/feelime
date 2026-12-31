package com.feelime.ime.engine

import java.io.Reader

/** Index only the normalized rows produced by CustomPhraseStore. Keep one
 * snapshot per active layout, independent of native dictionary lifetimes. */
internal class PhraseIndex(reader: Reader, private val nineKey: Boolean, projection: String?) {
    private class Entry(val text: String, val code: String)
    private val entries = hashMapOf<String, MutableList<Entry>>()

    private fun bucket(code: String): String = if (!nineKey) code else buildString(code.length) {
        for (c in code) append(if (c in 'a'..'z') "22233344455566677778889999"[c - 'a'] else c)
    }

    init {
        reader.forEachLine { line ->
            val tab = line.indexOf('\t')
            if (tab < 1) return@forEachLine
            val raw = line.substring(tab + 1).substringBefore('\t')
            if (raw.isEmpty() || raw.any { it !in 'a'..'z' && it != ';' }) return@forEachLine
            val code = if (projection == null) raw else buildString(raw.length) {
                for (c in raw) append(if (c == ';') c else projection[c - 'a'])
            }
            entries.getOrPut(bucket(code)) { mutableListOf() }.add(Entry(line.substring(0, tab), code))
        }
    }

    fun match(keys: String): List<String> {
        if (keys.isEmpty()) return emptyList()
        val group = entries[bucket(keys)] ?: return emptyList()
        return group.asSequence().filter { entry ->
            !nineKey || keys.indices.all { keys[it] in '2'..'9' || keys[it] == entry.code[it] }
        }.map { it.text }.distinct().toList()
    }
}

internal class PhraseDecoder(
    private val base: CodeDecoder,
    private val snapshot: () -> PhraseIndex?,
) : CodeDecoder by base {
    private var index: PhraseIndex? = null

    override fun open() {
        index = snapshot()
        base.open()
    }

    override fun close() {
        index = null
        base.close()
    }

    override fun query(keys: String): List<PinyinChoice> {
        val choices = base.query(keys)
        val code = base.visibleText(keys).replace("'", "")
        val words = index?.match(code).orEmpty()
        if (words.isEmpty()) return choices
        // Keep literal English entries behind Chinese for ambiguous codes.
        // Symbol ranks are still applied by the keyboard to the combined pool.
        val extras = words.map { PinyinChoice(keys.length, it, Double.NEGATIVE_INFINITY, true, pinned = true) }
        val (primary, secondary) = extras.partition { item ->
            item.text.codePoints().anyMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }
        }
        val split = choices.take(3).takeWhile { it.consumed == keys.length }.size
        return (primary + choices.take(split) + secondary + choices.drop(split)).distinctBy { it.text }
    }
}
