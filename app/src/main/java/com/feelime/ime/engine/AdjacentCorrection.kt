package com.feelime.ime.engine

import android.content.Context
import kotlin.math.exp
import kotlin.math.ln

/** Offset is measured in thousandths of the key width from the center. */
internal data class Neighbor(val index: Int, val key: Char, val offset: Int)
internal data class Correction(val code: String, val text: String, val confidence: Double, val historyKey: String? = null) {
    val first get() = confidence >= 0.80
}

internal object AdjacentRanking {
    // Relative log frequency plus a spatial penalty, expressed as odds against the original.
    // This is a ranking estimate, not a calibrated measurement of user intent.
    fun personal(base: PinyinChoice?, code: String, history: SelectionHistory, phrase: String?): PinyinChoice? {
        val word = history.suggestions(code).firstOrNull()
        val count = word?.let { history.strength(code, it) } ?: 0.0
        val preferred = phrase ?: word?.takeIf { count >= 1.5 || it == base?.text } ?: return base
        val bonus = if (phrase != null) 3.2 else (1.8 * kotlin.math.ln1p(count)).coerceAtMost(5.0)
        val prior = base?.score ?: -15.0
        return PinyinChoice(code.substringAfter('|').length, preferred,
            maxOf(prior, -13.0) + bonus, true)
    }

    fun liveHead(raw: String, head: String, choice: PinyinChoice?): PinyinChoice? {
        if (head == choice?.text || head.none { it in '㐀'..'鿿' }) return choice
        // Different engines often segment mistyped keys differently. A disagreement
        // alone is weak evidence when the dictionary only found fragments.
        val whole = choice?.single == true && choice.consumed == raw.length
        val floor = if (whole) -12.0 else -15.0
        return PinyinChoice(raw.length, head, maxOf(floor, choice?.score ?: floor) + 1.8, true)
    }

    private fun variants(raw: String, taps: List<Neighbor>, limit: Int): Map<String, Double> {
        val valid = taps.filter { it.index in raw.indices && it.offset in 350..500 &&
            it.key in 'a'..'z' && it.key != raw[it.index] }.distinctBy { it.index }.take(3)
        val result = linkedMapOf<String, Double>()
        // Three strongest boundary taps bound the work to 3, 6 or 7 lookups.
        for (mask in 1 until (1 shl valid.size)) {
            val count = Integer.bitCount(mask)
            if (count > limit.coerceIn(1, 3)) continue
            val code = raw.toCharArray()
            var penalty = 0.45 + (count - 1) * 0.95
            valid.forEachIndexed { i, tap ->
                if (mask and (1 shl i) != 0) {
                    code[tap.index] = tap.key
                    penalty += (500 - tap.offset) * 0.022
                }
            }
            result[String(code)] = penalty
        }
        return result
    }

    fun best(raw: String, taps: List<Neighbor>, context: Map<String, Double> = emptyMap(), limit: Int = 2,
             lookup: (String) -> PinyinChoice?): Correction? {
        val original = lookup(raw)?.takeIf { it.consumed == raw.length }
        val matches = variants(raw, taps, limit).mapNotNull { (code, penalty) ->
            val alt = lookup(code) ?: return@mapNotNull null
            if (!alt.single || alt.consumed != raw.length || alt.text == original?.text) return@mapNotNull null
            Triple(code, penalty, alt)
        }
        // Cap the best frequency advantage without flattening differences between variants.
        val peak = matches.maxOfOrNull { it.third.score } ?: return null
        val reference = maxOf(original?.score ?: (peak - 3.0), peak - 3.5)
        val alternatives = matches.mapNotNull { (code, penalty, alt) ->
            val gain = alt.score - reference
            val prior = (context[alt.text] ?: 0.0) - (context[original?.text] ?: 0.0)
            if (gain + prior <= 0) return@mapNotNull null
            Correction(code, alt.text, exp(gain + prior - penalty))
        }
        val winner = alternatives.maxByOrNull { it.confidence } ?: return null
        val probability = winner.confidence / (1.0 + alternatives.sumOf { it.confidence })
        return if (probability < 0.35) null else winner.copy(confidence = probability)
    }

    fun english(raw: String, taps: List<Neighbor>, ranks: Map<String, Int>,
                context: Map<String, Double>, limit: Int = 2): Correction? {
        val word = raw.lowercase()
        if (word in ranks || raw.length < 4 || raw.drop(1).any { it !in 'a'..'z' }) return null
        val answer = best(word, taps, context, limit) { code ->
            if (code == word) PinyinChoice(code.length, word, 0.0, true)
            else ranks[code]?.let { rank -> PinyinChoice(code.length, code, 3.5 - 0.20 * ln(rank.toDouble()), true) }
        } ?: return null
        return if (raw.first().isUpperCase()) answer.copy(text = answer.text.replaceFirstChar { it.uppercaseChar() }) else answer
    }
}

/** Session-only transitions, discarded on editor changes. No surrounding text is stored. */
internal class CorrectionContext {
    private var previous = ""
    private var letters = ""
    private val pairs = linkedMapOf<Pair<String, String>, Int>()

    fun reset() { previous = ""; letters = ""; pairs.clear() }
    fun englishReplacement(word: String) { letters = word.lowercase() }
    fun commit(text: String, direct: Boolean) {
        if (text.isEmpty()) return
        if (direct && text.length == 1 && text.first().isLetter()) {
            letters = (letters + text.lowercase()).takeLast(32)
            return
        }
        val word = if (direct && text == " ") letters else if (!direct && text.length <= 12 &&
            text.all { it in '㐀'..'鿿' }) text else ""
        letters = ""
        if (word.isNotEmpty() && previous.isNotEmpty()) {
            val key = previous to word
            pairs[key] = ((pairs[key] ?: 0) + 1).coerceAtMost(8)
            if (pairs.size > 64) pairs.remove(pairs.keys.first())
        }
        previous = word
    }

    fun weights(): Map<String, Double> {
        val result = mutableMapOf<String, Double>()
        if (previous.isEmpty()) return result
        AssociationStore.forCorrection(previous).forEachIndexed { index, word ->
            result[word] = 1.4 - index * 0.12
        }
        for ((pair, n) in pairs) if (pair.first == previous) {
            result[pair.second] = (result[pair.second] ?: 0.0) + ln(1.0 + n)
        }
        return result
    }
}

/** Owned by the IME's single correction worker. No editor or UI objects cross threads. */
internal class AdjacentDictionary(private val context: Context) {
    private var activeSchema: String? = null
    private var decoder: CodeDecoder? = null
    private val english by lazy {
        val words = CustomPhraseStore.DEFAULT_ENGLISH_WORDS + CustomPhraseStore.DAILY_ENGLISH_WORDS +
            CustomPhraseStore.COLLIDING_ENGLISH_WORDS + CustomPhraseStore.frequencyEnglishWords(context)
        buildMap<String, Int> {
            words.forEachIndexed { i, pair -> putIfAbsent(pair.first.lowercase(), i + 1) }
        }
    }

    fun suggest(mode: InputMode, raw: String, taps: List<Neighbor>, head: String, prior: Map<String, Double>): Correction? {
        val limit = com.feelime.ime.InputExperiencePrefs.number(context, "correctionLimit")
        if (mode == InputMode.DIRECT) return AdjacentRanking.english(raw, taps, english, prior, limit)
        val schema = if (mode == InputMode.DOUBLE_PINYIN) DoublePinyinScheme.schemaId(context) else null
        if (decoder == null || activeSchema != schema) {
            close()
            activeSchema = schema
            decoder = PinyinBackend.correctionDecoder(context, schema).also { it.open() }
        }
        val history = SelectionStore.open(context)
        val phrases = CustomPhraseStore.phraseIndex(context, false, null)
        val scheme = schema ?: "pinyin"
        val result = AdjacentRanking.best(raw, taps, prior, limit) { keys ->
            val base = decoder?.query(keys)?.firstOrNull()
            val phrase = phrases?.match(keys)?.firstOrNull { w -> w.all { it in '㐀'..'鿿' } }
            val choice = AdjacentRanking.personal(base, "$scheme|$keys", history, phrase)
            if (keys == raw) AdjacentRanking.liveHead(raw, head, choice) else choice
        } ?: return null
        return result.copy(historyKey = "$scheme|${result.code}")
    }

    fun close() {
        decoder?.close()
        decoder = null
    }
}
