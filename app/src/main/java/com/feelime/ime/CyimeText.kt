package com.feelime.ime

/**
 * Text cleanup, region stitching and the chunking of the end-of-input
 * re-read for the cyime engine (issue #120). Ported from CyIME's
 * SpeechSegmentation.kt / LocalSpeechSession.kt (Cyletix/CyIME, GPL-3.0,
 * commit 3a88673) so that engine commits what CyIME commits. Pure string
 * and sample-index logic, JVM-testable.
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

/** Text in a script Chinese speech never produces: kana, Hangul, Thai, Lao, Myanmar, Khmer, Indic, Arabic, Cyrillic, Hebrew. */
private val FOREIGN_SCRIPT = Regex("[\u0400-\u04FF\u0590-\u06FF\u0900-\u0D7F\u0E00-\u0EFF\u1000-\u109F\u1780-\u17FF\u3040-\u30FF\u1100-\u11FF\u3130-\u318F\uAC00-\uD7AF]")
internal fun hasForeignScript(text: String): Boolean = FOREIGN_SCRIPT.containsMatchIn(text)

/**
 * Hard guard for Chinese speech (CyIME's lockedChinese): the second pass can still answer in
 * another script on short, phone-quality Mandarin. Such a result is dropped and the streaming
 * text (or nothing) stays.
 */
internal fun keepChinese(preview: String, refined: String): String =
    if (hasForeignScript(refined)) preview else refined

/** 字数：字母、数字、汉字，不算标点和空格。 */
private fun spokenUnits(text: String): Int = text.count { it.isLetterOrDigit() }

/**
 * 第二遍（按停顿或结束时整段）的字数不到已显示文字的一半：多半是噪音大、第二遍没听出来，
 * 不是改错。这时留下已显示的文字，不让它被吞掉（CyIME 2026-11-16 用户：噪音大时手动结束，
 * 说过的话没了）。已显示的不到 4 个字时照旧以第二遍为准：噪音里流式模型冒出的一两个字
 * 仍会被第二遍清掉。
 */
internal fun secondPassLostText(shown: String, second: String): Boolean {
    val before = spokenUnits(shown)
    return before >= 4 && spokenUnits(second) * 2 < before
}

/** Identified regions allow late second-pass results to replace exactly their preview.
 * [pauseMarks] = false (整句定稿时显示的文字): the second pass sees one pause segment alone
 * and always ends it with a mark, so that mark says nothing about the sentence. It is dropped
 * at every pause or forced cut (？！ stay); marks inside a segment stay, and the end-of-input
 * re-read puts the real sentence marks back (CyIME 2026-11-18 用户：断句太碎导致全是逗号句号). */
internal class CyimeTranscript(private val keepMarks: Boolean = false, private val pauseMarks: Boolean = true) {
    private data class Region(var text: String = "", var boundary: SegmentBoundary = SegmentBoundary.STOP)
    private val regions = sortedMapOf<Long, Region>()

    fun update(id: Long, text: String, boundary: SegmentBoundary? = null): String {
        val region = regions.getOrPut(id) { Region() }
        region.text = cyimeCleanText(text, keepMarks)
        if (boundary != null) region.boundary = boundary
        return text()
    }

    fun text(): String = buildString {
        var previous = SegmentBoundary.STOP
        for (region in regions.values) {
            val regionText = if (keepMarks && !pauseMarks && region.boundary != SegmentBoundary.STOP) {
                region.text.trimEnd(*pauseOnlyMarks)
            } else region.text
            if (regionText.isNotEmpty()) {
                // The second pass ends every pause segment with a full stop, but most pauses fall
                // inside a sentence. Once more speech follows, the stop reads as a comma; ？！ stay.
                if (keepMarks && isNotEmpty() && previous != SegmentBoundary.STOP && last() in "。.") {
                    val ascii = last() == '.'
                    setLength(length - 1)
                    append(if (ascii) ',' else '，')
                }
                // A kept mark already separates the sentences: no space, and never two marks in a row.
                if (keepMarks && isNotEmpty() && last() in "，。？！、；：") {
                    append(regionText.trimStart('，', '。', '？', '！', '、', '；', '：'))
                    previous = region.boundary
                    continue
                }
                // A forced cut (LIMIT) lands mid-sentence: no word boundary, unless both
                // sides are Latin words that cannot be glued together.
                if (isNotEmpty() && (previous != SegmentBoundary.LIMIT ||
                        last().isLetterOrDigit() && last().code < 128 && regionText.first().code < 128)) append(' ')
                append(regionText)
            }
            previous = region.boundary
        }
    }
}

/** Marks a lone pause segment always ends with; ？！ depend on the words, so they stay. */
private val pauseOnlyMarks = charArrayOf('，', '。', '、', '；', '：', ',', '.', ';', ':')

/** 整句定稿：停顿处整句识别，一口气说得很长时在 28 s 后的第一个短停顿切，最迟 30 s 硬切。 */
internal const val WHOLE_SENTENCE_MAX_SEGMENT_MS = 28000

/** 一整句（最长 30 s）结束后整段重识别的时间预算，超出就保留按停顿定稿的文字。 */
internal const val WHOLE_SESSION_BUDGET_MS = 15000L

/** 整段重识别最多保留 5 分钟原始音频（约 19 MB）；更长的这次输入只用按停顿定稿的文字。 */
internal const val WHOLE_SESSION_MAX_SAMPLES = 5 * 60 * 16000

/**
 * Splits [total] samples into blocks of at most [maxSamples] for the end-of-input re-read: each
 * cut is the last real pause (a region end, from [pauses]) at least 8 s into the block, else a
 * hard cut at the limit. Blocks are contiguous and cover every sample once.
 */
internal fun wholeSessionChunks(
    total: Int,
    pauses: List<Int>,
    maxSamples: Int = WHOLE_SENTENCE_MAX_SEGMENT_MS * 16,
): List<Pair<Int, Int>> {
    val chunks = mutableListOf<Pair<Int, Int>>()
    var start = 0
    while (total - start > maxSamples) {
        val cut = pauses.filter { it > start + 8 * 16000 && it <= start + maxSamples }.maxOrNull() ?: (start + maxSamples)
        chunks.add(start to cut)
        start = cut
    }
    if (total > start) chunks.add(start to total)
    return chunks
}
