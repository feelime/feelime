package com.feelime.ime.engine

/** Short confirmed Han selections only. Each stored value contains the last
 * update day and a fixed-point count with a 30-day half life. */
internal class SelectionHistory(
    initial: Map<String, *>,
    private val persist: (String, Long?, String?) -> Unit,
    private val today: () -> Long = { System.currentTimeMillis() / 86_400_000L },
    private val spellings: SelectionSpellings? = null,
) {
    private val entries = LinkedHashMap<String, Long>()
    private val byCode = hashMapOf<String, MutableSet<String>>()

    private val contexts = ContextCounts()
    private var revision = 0L

    init { replace(initial) }

    // A restore, deletion or newer choice must supersede an outstanding receipt.
    @Synchronized
    fun prepare(code: String, word: String, confirmed: String = "", manual: Boolean = false): (() -> Unit)? {
        if (!validKey(code, word)) return null
        val expected = revision
        return {
            synchronized(this) {
                if (revision == expected) {
                    val source = recordSelection(code, word)
                    contexts.record(code, word, confirmed, manual, today(), source)
                }
            }
        }
    }

    @Synchronized
    fun snapshot(): Map<String, Long> = LinkedHashMap(entries)

    // Imported records occupy spare slots only. Keep existing scores and order,
    // and evict the least frequent imported words before any local selection.
    @Synchronized
    fun merged(imported: Map<String, Long>): Map<String, Long>? {
        val additions = imported.entries.filter { it.key !in entries }
        if (additions.isNotEmpty() && entries.size == LIMIT) return null
        val result = linkedMapOf<String, Long>()
        for ((key, value) in additions.sortedBy { it.value and 0xffffffffL }.takeLast(LIMIT - entries.size)) {
            result[key] = value
        }
        result.putAll(entries)
        return result
    }

    @Synchronized
    fun replace(initial: Map<String, *>) {
        revision++
        contexts.clear()
        entries.clear()
        byCode.clear()
        spellings?.clear()
        initial.entries.filter { it.value is Long }
            .takeLast(LIMIT).forEach {
                val key = it.key
                val code = key.substringBeforeLast('|', "")
                val text = key.substringAfterLast('|')
                if (validKey(code, text)) {
                    entries[key] = it.value as Long
                    byCode.getOrPut(code) { linkedSetOf() }.add(key)
                    spellings?.add(key)
                }
            }
    }

    private fun matching(code: String): Set<String> {
        val exact = byCode[code].orEmpty()
        val aliases = spellings?.matches(code).orEmpty()
        return if (aliases.isEmpty()) exact else exact + aliases
    }

    @Synchronized
    fun strength(code: String, text: String): Double {
        val now = today()
        return matching(code).filter { it.substringAfterLast('|') == text }
            .sumOf { weight(entries.getValue(it), now) } / UNIT
    }

    fun preferred(code: String, text: String) = strength(code, text) >= 1.5

    private fun weight(value: Long, now: Long): Double {
        val days = (now - (value ushr 32)).coerceAtLeast(0L)
        return (value and 0xffffffffL) * Math.pow(0.5, days / 30.0)
    }

    private fun drop(key: String) {
        entries.remove(key)
        spellings?.remove(key)
        val code = key.substringBeforeLast('|')
        contexts.remove(code, key.substringAfterLast('|'))
        byCode[code]?.let { words ->
            words.remove(key)
            if (words.isEmpty()) byCode.remove(code)
        }
    }

    @Synchronized
    fun record(code: String, word: String) {
        if (!validKey(code, word)) return
        recordSelection(code, word)
    }

    private fun recordSelection(code: String, word: String): String {
        // Keep the original spelling (and its reading) when choosing an alias.
        val source = matching(code).firstOrNull { it.substringAfterLast('|') == word }
        val original = source?.substringBeforeLast('|') ?: code
        add(original, word, today(), UNIT.toDouble())
        return original
    }

    // A failed first open leaves a bounded in-memory history. When storage
    // returns, add those confirmed taps on top of the original disk scores.
    @Synchronized
    fun reconnect(disk: Map<String, Long>) {
        val pending = snapshot()
        replace(disk)
        val now = today()
        for ((key, score) in pending) {
            val delta = weight(score, now)
            if (delta >= 1) add(key.substringBeforeLast('|'), key.substringAfterLast('|'), now, delta)
        }
    }

    private fun add(code: String, word: String, now: Long, delta: Double) {
        val key = "$code|$word"
        revision++
        val score = (entries.remove(key)?.let { weight(it, now) } ?: 0.0) + delta
        val packed = (now shl 32) or score.toLong().coerceAtMost(0xffffffffL)
        entries[key] = packed
        val words = byCode.getOrPut(code) { linkedSetOf() }
        if (words.add(key)) spellings?.add(key)
        else { words.remove(key); words.add(key) }
        val evicted = if (entries.size > LIMIT) entries.keys.first().also(::drop) else null
        persist(key, packed, evicted)
    }

    fun remove(code: String, word: String) = removeMatching(code) { it == word }

    @Synchronized
    fun removeMatching(code: String, matches: (String) -> Boolean): Boolean {
        val keys = matching(code).filter { matches(it.substringAfterLast('|')) }
        if (keys.isEmpty()) return false
        revision++
        for (key in keys) {
            drop(key)
            persist(key, null, null)
        }
        return true
    }

    @Synchronized
    fun contextualHead(code: String, words: List<String>, left: String) =
        contexts.preferred(code, words, left, today())

    @Synchronized
    fun suggestions(code: String): List<String> {
        val keys = matching(code)
        if (keys.isEmpty()) return emptyList()
        val now = today()
        val scores = linkedMapOf<String, Double>()
        for (key in keys) {
            val word = key.substringAfterLast('|')
            scores[word] = (scores[word] ?: 0.0) + weight(entries.getValue(key), now)
        }
        return scores.filterValues { it >= UNIT / 8 }.keys.sortedByDescending { scores[it] }
    }

    companion object {
        const val LIMIT = 20_000
        private const val UNIT = 1024
        private val codePattern = Regex("[a-zA-Z0-9_-]{1,96}\\|[a-zX2-9;']{1,48}")

        private fun validKey(code: String, text: String) = codePattern.matches(code) && eligible(text)

        fun importedScore(key: String, score: Long, today: Long): Long? {
            if (key.length > 170 || score <= 0 || (score and 0xffffffffL) == 0L) return null
            if (!validKey(key.substringBeforeLast('|', ""), key.substringAfterLast('|'))) return null
            // A new device's clock may be behind. Never let a future date
            // disable decay. Reject dates beyond the year 9999.
            val day = score ushr 32
            if (day > 2932896L) return null
            return (minOf(today, day) shl 32) or (score and 0xffffffffL)
        }

        private fun eligible(text: String): Boolean = text.isNotEmpty() && text.length <= 24 &&
            text.codePointCount(0, text.length) <= 12 &&
            text.codePoints().allMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }
    }
}

internal class LearnedDecoder(
    private val base: CodeDecoder,
    private val scheme: String,
    private val load: () -> SelectionHistory,
) : CodeDecoder by base {
    override val wordContext = WordContext()
    private lateinit var history: SelectionHistory
    override fun open() {
        history = load()
        base.open()
    }

    private fun code(keys: String) = "$scheme|$keys"

    override fun query(keys: String): List<PinyinChoice> {
        val baseChoices = base.query(keys)
        if (keys.isEmpty()) return baseChoices
        val usual = history.suggestions(code(keys))
        if (usual.isEmpty()) return baseChoices
        val left = if (wordContext.prefix.isEmpty()) wordContext.left else hanTail(wordContext.left + wordContext.prefix)
        val head = history.contextualHead(code(keys), usual, left)
        val learned = if (head == null || head == usual.first()) usual else listOf(head) + (usual - head)
        // One accidental tap should not replace the ordinary top choice.
        // A repeated choice can lead until its decayed count falls back.
        val keepHead = head == null && !history.preferred(code(keys), learned.first()) &&
            baseChoices.firstOrNull()?.consumed == keys.length
        val first = if (keepHead) baseChoices.take(1) else emptyList()
        // Preserve each learned word's real dictionary score/single flag when present in
        // baseChoices so neural reranking compares it fairly at index 0 instead of dropping
        // it as -Infinity. Explicitly trained contextual heads and out-of-vocab learned
        // phrases are marked pinned so neural reranking never demotes them.
        val baseByText = baseChoices
            .filter { it.consumed == keys.length && it.score.isFinite() }
            .associateBy { it.text }
        val extra = learned.filterNot { it == first.firstOrNull()?.text }.map { word ->
            val orig = baseByText[word]
            val isPinned = (word == head) || orig == null
            if (orig != null) {
                orig.copy(pinned = isPinned)
            } else {
                PinyinChoice(keys.length, word, Double.NEGATIVE_INFINITY, true, pinned = true)
            }
        }
        return first + extra + baseChoices.drop(first.size).filterNot { it.text in learned }
    }

    override fun prepareLearning(keys: String, text: String): (() -> Unit)? =
        if (keys.length in 1..48) history.prepare(code(keys), text, wordContext.confirmed, wordContext.manual) else null

    override fun forget(keys: String, matches: (String) -> Boolean) = history.removeMatching(code(keys), matches)
}
