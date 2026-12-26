package com.feelime.ime.engine

/** Build aliases from the same canonical syllables and five rule groups used
 * by imported dictionaries. No user-supplied expressions are evaluated. */
internal object SpellingTable {
    /** Project a grouped layout onto its physical keys, while keeping the
     * picker channel exact even when several syllables share a key group. */
    fun project(source: ByteArray, mapping: String, marker: String): ByteArray {
        require(mapping.length == 26 && mapping.all { it in 'a'..'z' })
        require(marker == "X" || marker == "vv")
        val rows = linkedMapOf<Pair<String, String>, String>()
        val priority = listOf("-", "fuzzy", "typo", "c")
        var original = ""
        var code = ""
        source.toString(Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val fields = line.split('\t')
            if (fields[0].isNotEmpty()) {
                original = fields[0]
                code = buildString {
                    for (key in fields[0]) append(if (key in 'a'..'z') mapping[key - 'a'] else key)
                }
            }
            val syllable = fields[1]
            val kind = fields[2]
            require(kind in priority)
            fun add(spelling: String) {
                val pair = spelling to syllable
                val old = rows[pair]
                if (old == null || priority.indexOf(kind) < priority.indexOf(old)) rows[pair] = kind
            }
            add(code)
            // Legacy v1 derive rules retain the original spellings too.
            if (marker == "vv" && original != code) add(original)
            rows[marker + syllable to syllable] = "-"
        }
        return encode(rows)
    }

    fun build(source: ByteArray, mask: Int, nineKey: Boolean): ByteArray {
        require(mask in 0..BaseDictFiles.MASK_MAX)
        val rules = BaseDictFiles.algebraFor(emptyList(), mask).map { rule ->
            val parts = rule.split('/')
            check(parts.first() == "derive")
            Regex(parts[1]) to parts[2]
        }
        val rows = linkedMapOf<Pair<String, String>, String>()
        fun add(keys: String, syllable: String, kind: String) {
            val pair = keys to syllable
            if (pair !in rows || kind == "-") rows[pair] = kind
        }
        var code = ""
        source.toString(Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val fields = line.split('\t')
            if (fields[0].isNotEmpty()) code = fields[0]
            val syllable = fields[1]
            if (fields[2] == "c" || code != syllable) {
                if (!nineKey) add(code, syllable, if (fields[2] == "c") "c" else "typo")
                return@forEach
            }
            val variants = linkedSetOf(syllable)
            for ((pattern, replacement) in rules) {
                for (value in variants.toList()) variants.add(pattern.replaceFirst(value, replacement))
            }
            for (value in variants) {
                add(value, syllable, if (value == syllable) "-" else "fuzzy")
                if (value.length > 1) add(value.take(1), syllable, "c")
                if (value.length > 2 && value[0] in "zcs" && value[1] == 'h') {
                    add(value.take(2), syllable, "c")
                }
            }
        }
        return encode(rows)
    }

    private fun encode(rows: Map<Pair<String, String>, String>): ByteArray {
        check(rows.isNotEmpty())
        return buildString {
            for ((pair, kind) in rows) {
                append(pair.first).append('\t').append(pair.second).append('\t').append(kind).append('\n')
            }
        }.toByteArray()
    }
}
