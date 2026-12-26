package com.feelime.ime.engine

/** Short confirmed Han selections only. Each stored value contains the last
 * update day and a fixed-point count with a 30-day half life. */
internal class SelectionHistory(
    initial: Map<String, *>,
    private val persist: (String, Long?, String?) -> Unit,
    private val today: () -> Long = { System.currentTimeMillis() / 86_400_000L },
) {
    private val entries = LinkedHashMap<String, Long>()
    private val byCode = hashMapOf<String, MutableSet<String>>()

    init {
        initial.entries.filter { it.value is Long }
            .takeLast(LIMIT).forEach {
                val key = it.key
                val code = key.substringBeforeLast('|', "")
                val text = key.substringAfterLast('|')
                if (code.isNotEmpty() && eligible(text)) {
                    entries[key] = it.value as Long
                    byCode.getOrPut(code) { linkedSetOf() }.add(text)
                }
            }
    }

    @Synchronized
    fun preferred(code: String, text: String): Boolean {
        val entry = entries["$code|$text"] ?: return false
        return weight(entry, today()) >= 1.5 * UNIT
    }

    private fun eligible(text: String): Boolean = text.isNotEmpty() && text.length <= 24 &&
        text.codePointCount(0, text.length) <= 12 &&
        text.codePoints().allMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }

    private fun weight(value: Long, now: Long): Double {
        val days = (now - (value ushr 32)).coerceAtLeast(0L)
        return (value and 0xffffffffL) * Math.pow(0.5, days / 30.0)
    }

    private fun drop(key: String) {
        entries.remove(key)
        val code = key.substringBeforeLast('|')
        byCode[code]?.let { words ->
            words.remove(key.substringAfterLast('|'))
            if (words.isEmpty()) byCode.remove(code)
        }
    }

    @Synchronized
    fun record(code: String, word: String) {
        if (!eligible(word)) return
        val now = today()
        val key = "$code|$word"
        val score = (entries.remove(key)?.let { weight(it, now) } ?: 0.0) + UNIT
        val packed = (now shl 32) or score.toLong().coerceAtMost(0xffffffffL)
        entries[key] = packed
        byCode.getOrPut(code) { linkedSetOf() }.add(word)
        val evicted = if (entries.size > LIMIT) entries.keys.first().also(::drop) else null
        persist(key, packed, evicted)
    }

    @Synchronized
    fun remove(code: String, word: String): Boolean {
        val key = "$code|$word"
        if (!entries.containsKey(key)) return false
        drop(key)
        persist(key, null, null)
        return true
    }

    @Synchronized
    fun suggestions(code: String): List<String> {
        val words = byCode[code] ?: return emptyList()
        val now = today()
        return words.map { it to weight(entries.getValue("$code|$it"), now) }
            .filter { it.second >= UNIT / 8 }.sortedByDescending { it.second }.map { it.first }
    }

    private companion object {
        const val LIMIT = 2048
        const val UNIT = 1024
    }
}

internal class LearnedDecoder(
    private val base: CodeDecoder,
    private val scheme: String,
    private val load: () -> SelectionHistory,
) : CodeDecoder by base {
    private lateinit var history: SelectionHistory
    override fun open() {
        history = load()
        base.open()
    }

    private fun code(keys: String) = "$scheme|$keys"

    override fun query(keys: String): List<PinyinChoice> {
        val baseChoices = base.query(keys)
        if (keys.isEmpty()) return baseChoices
        val learned = history.suggestions(code(keys))
        if (learned.isEmpty()) return baseChoices
        // One accidental tap should not replace the ordinary top choice.
        // A repeated choice can lead until its decayed count falls back.
        val keepHead = !history.preferred(code(keys), learned.first()) &&
            baseChoices.firstOrNull()?.consumed == keys.length
        val first = if (keepHead) baseChoices.take(1) else emptyList()
        val extra = learned.filterNot { it == first.firstOrNull()?.text }.map {
            PinyinChoice(keys.length, it, Double.NEGATIVE_INFINITY, true)
        }
        return first + extra + baseChoices.drop(first.size).filterNot { it.text in learned }
    }

    override fun learn(keys: String, text: String) {
        if (keys.length in 1..48) history.record(code(keys), text)
    }

    override fun forget(keys: String, text: String) = history.remove(code(keys), text)
}
