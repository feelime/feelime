package com.feelime.ime.engine

/** All offsets refer to typed ASCII keys, including explicit separators. */
internal interface CodeDecoder {
    fun open()
    fun close()
    fun query(keys: String): List<PinyinChoice>
    /** A decoder may defer materializing later pages until they are visible. */
    fun ensureChoices(count: Int) {}
    /** More matches for the last query, before phrase and learning overrides. */
    fun moreChoices(): List<PinyinChoice> = emptyList()
    fun prepareLearning(keys: String, text: String): (() -> Unit)? = null
    fun forget(keys: String, matches: (String) -> Boolean): Boolean = false
    fun accepts(key: Char): Boolean = key in 'a'..'z'
    fun endsInPick(keys: String): Boolean = false
    fun display(keys: String): String = keys
    fun visibleText(raw: String): String = raw
    fun punctuation(key: Char): String = key.toString()
    val maxCodeLength: Int get() = 256
    val separator: Boolean get() = true
    val autoSelectUnique: Boolean get() = false
}
