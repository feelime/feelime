package com.feelime.ime.engine

/** All offsets refer to typed ASCII keys, including explicit separators. */
internal interface CodeDecoder {
    fun open()
    fun close()
    fun query(keys: String): List<PinyinChoice>
    fun accepts(key: Char): Boolean = key in 'a'..'z'
    fun display(keys: String): String = keys
    fun punctuation(key: Char): String = key.toString()
    val maxCodeLength: Int get() = 256
    val separator: Boolean get() = true
    val autoSelectUnique: Boolean get() = false
}
