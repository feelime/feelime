package com.feelime.ime.engine

import java.io.Reader

/** The two fixed text dictionaries in the bundled t2s.json, in priority order.
 * Keep identity phrases such as 乾隆, which protect a character from conversion. */
internal class SimplifiedChinese(read: (String) -> Reader) {
    private val characters = IntArray(65536)
    private val supplementary = HashMap<Int, Int>()
    private val phrases = HashMap<Char, MutableList<Pair<String, String>>>()

    init {
        read("TSCharacters.txt").forEachLine { line ->
            if (line.isBlank() || line.startsWith('#')) return@forEachLine
            val key = line.codePointAt(0)
            val value = line.codePointAt(line.indexOf('\t') + 1)
            if (key != value) {
                if (key < characters.size) characters[key] = value else supplementary[key] = value
            }
        }
        read("TSPhrases.txt").forEachLine { line ->
            if (line.isBlank() || line.startsWith('#')) return@forEachLine
            val key = line.substringBefore('\t')
            val value = line.substringAfter('\t').substringBefore(' ')
            phrases.getOrPut(key[0]) { mutableListOf() }.add(key to value)
            characters[key[0].code] = characters[key[0].code] or PHRASE
        }
        phrases.values.forEach { list -> list.sortByDescending { it.first.length } }
    }

    fun convert(text: String): String {
        var out: StringBuilder? = null
        var start = 0
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            val entry = characters[ch.code]
            if (entry == 0 && !ch.isHighSurrogate()) {
                i++
                continue
            }
            if (entry and PHRASE != 0) {
                val match = phrases.getValue(ch).firstOrNull { text.startsWith(it.first, i) }
                if (match != null) {
                    if (match.first != match.second) {
                        if (out == null) out = StringBuilder(text.length)
                        out.append(text, start, i).append(match.second)
                        start = i + match.first.length
                    }
                    i += match.first.length
                    continue
                }
            }
            val cp = text.codePointAt(i)
            val replacement = if (cp < characters.size) entry and PHRASE.inv() else supplementary[cp] ?: 0
            if (replacement != 0) {
                if (out == null) out = StringBuilder(text.length)
                out.append(text, start, i).appendCodePoint(replacement)
                start = i + Character.charCount(cp)
            }
            i += Character.charCount(cp)
        }
        return out?.append(text, start, text.length)?.toString() ?: text
    }

    private companion object {
        const val PHRASE = 1 shl 21
    }
}

/** Convert after phrase injection and learning, before generating candidate IDs. */
internal class SimplifiedDecoder(
    private val base: CodeDecoder,
    private val load: () -> SimplifiedChinese,
) : CodeDecoder by base {
    private lateinit var table: SimplifiedChinese

    override fun open() {
        table = load()
        base.open()
    }

    override fun query(keys: String) = convert(base.query(keys))

    // Leave cross-page deduplication to CodeSession. An empty batch means EOF.
    override fun moreChoices() = convert(base.moreChoices())

    private fun convert(input: List<PinyinChoice>): List<PinyinChoice> {
        var output: MutableList<PinyinChoice>? = null
        for (i in input.indices) {
            val item = input[i]
            val text = table.convert(item.text)
            if (text === item.text) continue
            if (output == null) output = input.toMutableList()
            output[i] = item.copy(text = text)
        }
        return output?.distinctBy { it.consumed to it.text } ?: input
    }

    override fun forget(keys: String, matches: (String) -> Boolean) =
        base.forget(keys) { matches(table.convert(it)) }
}
