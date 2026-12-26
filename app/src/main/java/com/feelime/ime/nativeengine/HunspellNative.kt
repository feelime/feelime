package com.feelime.ime.nativeengine

/** Loads only the spelling dictionary and its JNI adapter, independently of Rime. */
internal object HunspellNative {
    init { System.loadLibrary("feelime_hunspell_jni") }

    @JvmStatic external fun create(aff: String, dic: String): Long
    @JvmStatic external fun destroy(handle: Long)
    @JvmStatic private external fun spellUtf8(handle: Long, word: ByteArray): Int
    @JvmStatic private external fun suggestUtf8(handle: Long, word: ByteArray): ByteArray?

    fun spell(handle: Long, word: String) = spellUtf8(handle, "$word\u0000".encodeToByteArray())
    fun suggest(handle: Long, word: String) =
        suggestUtf8(handle, "$word\u0000".encodeToByteArray())?.decodeToString().orEmpty()
}
