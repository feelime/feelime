package com.feelime.ime.engine

import org.json.JSONObject

/** Derived only from confirmed selections. The original database key owns the score. */
internal class SelectionSpellings(private val readings: JSONObject, codes: JSONObject) {
    private val schemes = DoublePinyinScheme.schemaIds.entries.associate { it.value to it.key } +
        ("pinyin" to "full")
    private class Syllable(val name: String, val spellings: Map<String, List<String>>)
    private val syllables = HashMap<String, Syllable>()
    private val initials = HashMap<String, MutableMap<String, MutableSet<Char>>>()
    private val leading = HashMap<String, MutableMap<Char, MutableSet<Char>>>()
    private var longest = 0
    private val buckets = HashMap<Int, MutableMap<String, Array<Syllable>>>()

    init {
        for (name in codes.keys()) {
            val row = codes.getJSONObject(name)
            val forms = schemes.values.associateWith { scheme ->
                if (scheme == "full") {
                    buildSet {
                        add(name)
                        add(name.take(1))
                        if (name.startsWith("zh") || name.startsWith("ch") || name.startsWith("sh")) add(name.take(2))
                    }.toList()
                } else {
                    val list = row.optJSONArray(scheme)
                    if (list == null) emptyList() else List(list.length()) { list.getString(it) }.filter { it.isNotEmpty() }
                }
            }
            syllables[name] = Syllable(name, forms)
            for ((scheme, variants) in forms) {
                val table = initials.getOrPut(scheme) { hashMapOf() }
                val leads = leading.getOrPut(scheme) { hashMapOf() }
                for (form in variants) {
                    longest = maxOf(longest, form.length)
                    table.getOrPut(form) { hashSetOf() }.add(name.first())
                    leads.getOrPut(form.first()) { hashSetOf() }.add(name.first())
                }
            }
        }
    }

    private fun bucket(first: Char, second: Char) = first.code * 128 + second.code

    // Validate the actual keys against each character, including polyphones. Do not
    // invent a pronunciation if several readings explain the same abbreviated input.
    private fun resolve(scheme: String, keys: String, word: String): Array<Syllable>? {
        if (word.length !in 1..12 || keys.length < word.length) return null
        val path = ArrayList<Syllable>(word.length)
        var answer: Array<Syllable>? = null
        val failed = LongArray(word.length)
        fun visit(i: Int, start: Int): Boolean {
            if (i == word.length) {
                if (start == keys.length) {
                    val current = path.toTypedArray()
                    val previous = answer
                    if (previous != null && !previous.contentEquals(current)) return false
                    answer = current
                }
                return true
            }
            if (start >= keys.length || failed[i] and (1L shl start) != 0L) return true
            val options = readings.optJSONArray(word[i].toString()) ?: return true
            val pos = if (i > 0 && keys[start] == '\'') start + 1 else start
            for (j in 0 until options.length()) {
                val syllable = syllables[options.getString(j)] ?: continue
                if (word.length == 1 && scheme == "full" && keys != syllable.name) continue
                for (form in syllable.spellings.getValue(scheme)) {
                    if (!keys.startsWith(form, pos)) continue
                    path.add(syllable)
                    if (!visit(i + 1, pos + form.length)) return false
                    path.removeAt(i)
                }
            }
            if (answer == null) failed[i] = failed[i] or (1L shl start)
            return true
        }
        return if (visit(0, 0)) answer else null
    }

    fun add(entry: String) {
        val scheme = schemes[entry.substringBefore('|')] ?: return
        val path = resolve(scheme, entry.substringAfter('|').substringBefore('|'), entry.substringAfterLast('|')) ?: return
        val id = bucket(path[0].name.first(), path.getOrNull(1)?.name?.first() ?: SINGLE)
        buckets.getOrPut(id) { hashMapOf() }[entry] = path
    }

    fun clear() = buckets.clear()

    fun remove(entry: String) {
        forEachBucket(entry.substringBeforeLast('|')) { it.remove(entry) }
    }

    // A double-pinyin zero initial can have multiple key lengths and spellings.
    private inline fun forEachBucket(code: String, visit: (MutableMap<String, Array<Syllable>>) -> Unit) {
        val scheme = schemes[code.substringBefore('|')] ?: return
        val keys = code.substringAfter('|')
        if (keys.length !in 1..48) return
        val table = initials.getValue(scheme)
        val leads = leading.getValue(scheme)
        for (x in table[keys].orEmpty()) buckets[bucket(x, SINGLE)]?.let(visit)
        for (end in 1..minOf(longest, keys.lastIndex)) {
            val first = table[keys.substring(0, end)] ?: continue
            val start = if (keys[end] == '\'') end + 1 else end
            val second = leads[keys.getOrNull(start)] ?: continue
            for (x in first) for (y in second) buckets[bucket(x, y)]?.let(visit)
        }
    }

    fun matches(code: String): Set<String> {
        val scheme = schemes[code.substringBefore('|')] ?: return emptySet()
        val keys = code.substringAfter('|')
        val found = linkedSetOf<String>()
        forEachBucket(code) { entries ->
            for ((entry, path) in entries) {
                if (matches(path, scheme, keys)) found.add(entry)
            }
        }
        return found
    }

    // Bit i means the previous syllables can consume exactly i keys. This avoids
    // materializing all full/short combinations (up to 3^12 per word).
    private fun matches(path: Array<Syllable>, scheme: String, keys: String): Boolean {
        if (path.size > keys.length) return false
        // A single initial should not promote every learned single character.
        if (path.size == 1 && scheme == "full") return keys == path.first().name
        var positions = 1L
        for (syllable in path) {
            var next = 0L
            val forms = syllable.spellings.getValue(scheme)
            while (positions != 0L) {
                val offset = java.lang.Long.numberOfTrailingZeros(positions)
                positions = positions and (positions - 1)
                val start = if (offset > 0 && keys.getOrNull(offset) == '\'') offset + 1 else offset
                for (form in forms) {
                    if (keys.startsWith(form, start)) next = next or (1L shl (start + form.length))
                }
            }
            if (next == 0L) return false
            positions = next
        }
        return positions and (1L shl keys.length) != 0L
    }

    private companion object {
        const val SINGLE = '\u0000'
    }
}
