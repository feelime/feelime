package com.feelime.ime

/**
 * Text cleanup for the XASR engine's X-ASR output (issue #124). Ported from
 * CyIME's SpeechSegmentation.kt / LocalSpeechSession.kt (Cyletix/CyIME,
 * GPL-3.0, commit 3a88673) so that engine commits what CyIME commits. Pure
 * string logic, JVM-testable.
 */

private val cyimeRichTags = Regex("<\\|[^|]*\\|>")
private val speechPunctuation = Regex("[\\p{P}]")
private val speechWhitespace = Regex("[\\p{Z}\\s]+")

/** Sentence and clause marks kept with [keepMarks] (full-width after Chinese text). */
private val keptMarks = mapOf(',' to '，', '，' to '，', '。' to '。', '.' to '。', '？' to '？', '?' to '？',
    '！' to '！', '!' to '！', '、' to '、', '；' to '；', ';' to '；', '：' to '：', ':' to '：')

/** Model-added sentence punctuation becomes spacing; numeric notation keeps its meaning.
 * [keepMarks] (整句定稿): clause/sentence marks stay - full-width after Chinese, ASCII after
 * Latin - and a run of marks collapses to its strongest one, so repeated cleanup is idempotent. */
internal fun cyimeCleanText(text: String, keepMarks: Boolean = false): String {
    if (keepMarks) return keepSpeechMarks(speechTextOnly(markPlaceholders(text)))
    return speechTextOnly(text)
}

// Marks are swapped for private-use placeholders, the ordinary cleanup runs (numbers, tags,
// spacing), then the placeholders become real marks again. Numeric '.', ',' and ':' are left
// alone here so the ordinary cleanup still decides them.
private val placeholder = keptMarks.values.distinct().withIndex().associate { (i, m) -> m to (PLACEHOLDER_BASE + i) }
private val fromPlaceholder = placeholder.entries.associate { (m, p) -> p to m }
private fun markPlaceholders(text: String): String = buildString {
    text.forEachIndexed { i, c ->
        val mark = keptMarks[c]
        val numeric = c in ".,:" && text.getOrNull(i - 1)?.isDigit() == true && text.getOrNull(i + 1)?.isDigit() == true
        append(if (mark != null && !numeric) placeholder.getValue(mark) else c)
    }
}

/** Private-use characters standing in for marks during cleanup (see [markPlaceholders]). */
private const val PLACEHOLDER_BASE = '\uE000'

private val strength = "、，；：。！？"

private fun keepSpeechMarks(text: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < text.length) {
        val mark = fromPlaceholder[text[i]]
        if (mark == null) { out.append(text[i]); i++; continue }
        // Collapse a run of marks (and the spaces between them) into the strongest one.
        var best: Char = mark
        var j = i + 1
        while (j < text.length && (fromPlaceholder[text[j]] != null || text[j] == ' ')) {
            fromPlaceholder[text[j]]?.let { if (strength.indexOf(it) > strength.indexOf(best)) best = it }
            j++
        }
        while (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1)
        val left = out.lastOrNull()
        // Digits are neutral: "版本 1.14。" stays Chinese, "version 2." stays ASCII.
        val word = out.lastOrNull { !it.isDigit() && it != ' ' && it != '.' }
        if (left != null) {
            if (word != null && word.code < 128 && word.isLetter()) {
                out.append(when (best) { '，', '、' -> ','; '。' -> '.'; '？' -> '?'; '！' -> '!'; '；' -> ';'; else -> ':' })
                if (j < text.length) out.append(' ')
            } else out.append(best)
        }
        i = j
    }
    return out.toString().trim()
}

private fun speechTextOnly(text: String): String {
    val plain = cyimeRichTags.replace(text, "")
    fun neighbor(from: Int, step: Int): Char? {
        var index = from
        while (index in plain.indices) {
            if (!plain[index].isWhitespace()) return plain[index]
            index += step
        }
        return null
    }
    fun startsNumber(from: Int): Boolean {
        var index = from
        while (index in plain.indices && plain[index].isWhitespace()) index++
        if (plain.getOrNull(index) in listOf('+', '-', '−', '－')) index++
        while (index in plain.indices && plain[index].isWhitespace()) index++
        val first = plain.getOrNull(index)
        return first?.isDigit() == true || first == '(' || first == '（' ||
            (first == '.' && plain.getOrNull(index + 1)?.isDigit() == true)
    }
    return speechWhitespace.replace(buildString {
        plain.forEachIndexed { i, c ->
            if (!speechPunctuation.matches(c.toString())) {
                append(c)
                return@forEachIndexed
            }
            val before = plain.getOrNull(i - 1)
            val after = plain.getOrNull(i + 1)
            val left = neighbor(i - 1, -1)
            val right = neighbor(i + 1, 1)
            val numeric = when (c) {
                '.', '．' -> after?.isDigit() == true && (before?.isDigit() == true ||
                    before == null || before.isWhitespace() || before in "+-−×÷/*=(（")
                ',' -> before?.isDigit() == true && after?.isDigit() == true
                '-', '－' -> startsNumber(i + 1)
                '/', '／', '*', '＊' -> (left?.isDigit() == true || left == ')' || left == '）') &&
                    startsNumber(i + 1)
                ':', '：' -> left?.isDigit() == true && right?.isDigit() == true
                '%', '％' -> left?.isDigit() == true
                '(', '（' -> startsNumber(i + 1)
                ')', '）' -> left?.isDigit() == true || left == '%' || left == '％' || left == ')' || left == '）'
                // 英文缩写里的撇号是词的一部分（you'd、can't、I'll），只在两边都是字母时留着。
                '\'', '’' -> before?.isLetter() == true && after?.isLetter() == true
                else -> false
            }
            append(if (numeric) c else ' ')
        }
    }, " ").trim()
}

/** Cleanup for the recognizers' own output (CyIME's cleanSenseVoiceText): a no-speech
 *  label counts as silence, rich labels go, and the token spacing models put between CJK
 *  characters is removed while Latin word spacing is never removed. */
internal fun cyimeCleanModelText(text: String, detectedLanguage: String = "", keepMarks: Boolean = false): String {
    if (detectedLanguage.removePrefix("<|").removeSuffix("|>").equals("nospeech", ignoreCase = true) ||
        text.contains("<|nospeech|>", ignoreCase = true)) return ""
    val plain = cyimeRichTags.replace(text, "")
    fun cjk(c: Char) = c in '\u3040'..'\u30ff' || c in '\u3400'..'\u9fff'
    val joined = buildString {
        var i = 0
        while (i < plain.length) {
            val c = plain[i]
            if (!c.isWhitespace()) { append(c); i++; continue }
            var next = i + 1
            while (next < plain.length && plain[next].isWhitespace()) next++
            val left = lastOrNull()
            val right = plain.getOrNull(next)
            val tokenSpace = left != null && right != null &&
                (cjk(left) && (cjk(right) || right.isDigit()) || left.isDigit() && cjk(right))
            if (!tokenSpace) append(' ')
            i = next
        }
    }
    return cyimeCleanText(joined, keepMarks)
}

