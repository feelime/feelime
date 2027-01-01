package com.feelime.ime.engine

/** Keep only the contiguous Han suffix, including supplementary-plane characters. */
internal fun hanTail(text: String): String {
    var i = text.length
    repeat(2) {
        if (i == 0) return text
        val cp = text.codePointBefore(i)
        if (Character.UnicodeScript.of(cp) != Character.UnicodeScript.HAN) return text.substring(i)
        i -= Character.charCount(cp)
    }
    return text.substring(i)
}

/** Own-app editors mirror composition. The cursor can already be past the first
 * key when a background snapshot arrives. Never feed those keys back into M1. */
internal fun leftOfWord(text: CharSequence, offset: Int, caret: Int, wordStart: Int): String {
    if (offset < 0 || caret !in 0..text.length) return ""
    val end = wordStart - offset
    if (end !in 1..caret) return ""
    return text.subSequence(maxOf(0, end - 24), end).toString()
}

/** Keep up to [maxChars] code points before the cursor after the last newline for neural reranking. */
internal fun neuralLeftTail(text: String, maxChars: Int = 24): String {
    if (text.isEmpty() || maxChars <= 0) return ""
    val afterBreak = maxOf(text.lastIndexOf('\n'), text.lastIndexOf('\r')).let { idx ->
        if (idx >= 0) text.substring(idx + 1) else text
    }.trimStart()
    if (afterBreak.isEmpty()) return ""
    var i = afterBreak.length
    var count = 0
    var hasHan = false
    while (i > 0 && count < maxChars) {
        val cp = afterBreak.codePointBefore(i)
        if (!hasHan) hasHan = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN
        i -= Character.charCount(cp)
        count++
    }
    // Numbers and punctuation alone are poor evidence for Chinese homophones.
    return if (hasHan) afterBreak.substring(i) else ""
}

internal class WordContext {
    var left = ""
    var neuralLeft = ""
    var confirmed = ""
    var prefix = ""
    var manual = false
}

/** Process-local, bounded separately from the user dictionary. No editor text
 * in the database or backups. Access only under SelectionHistory's monitor. */
internal class ContextCounts {
    private data class Key(val code: String, val word: String, val tail: String)
    private data class Count(val day: Long, val value: Double, val source: String) {
        fun at(now: Long) = value * Math.pow(0.5, (now - day).coerceAtLeast(0L) / 30.0)
    }
    private val counts = linkedMapOf<Key, Count>()

    fun clear() = counts.clear()

    fun remove(code: String, word: String) {
        // Aliases share a stored entry even when their context scores are separate.
        counts.entries.removeAll { (key, count) ->
            (count.source == code && key.word == word) || word.endsWith(key.tail)
        }
    }

    private inline fun tails(left: String, visit: (String) -> Unit) {
        if (left.isEmpty()) return
        val last = left.offsetByCodePoints(left.length, -1)
        visit(left.substring(last))
        if (last > 0) visit(left)
    }

    fun record(code: String, word: String, confirmed: String, manual: Boolean, now: Long, source: String) {
        tails(confirmed) {
            val key = Key(code, word, it)
            val old = counts.remove(key)?.at(now) ?: 0.0
            counts[key] = Count(now, old + if (manual) 1.0 else 0.2, source)
            if (counts.size > 4096) counts.remove(counts.keys.first())
        }
    }

    fun preferred(code: String, words: List<String>, left: String, now: Long): String? {
        if (left.isEmpty() || counts.isEmpty()) return null
        var best: String? = null
        var highest = 1.5
        for (word in words) {
            fun evidence(tail: String) = counts[Key(code, word, tail)]?.at(now) ?: 0.0
            val exact = evidence(left)
            val last = left.offsetByCodePoints(left.length, -1)
            // A shared final character alone must not displace the usual head.
            val score = if (last == 0) exact
                else 0.75 * exact + 0.25 * evidence(left.substring(last)).coerceAtMost(6.0)
            if (score > highest) {
                best = word
                highest = score
            }
        }
        return best
    }
}
