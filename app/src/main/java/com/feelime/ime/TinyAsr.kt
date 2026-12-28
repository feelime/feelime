package com.feelime.ime

import android.content.Context
import java.io.File
import org.json.JSONArray

internal object TinyNative {
    init { System.loadLibrary("tinyasr") }
    external fun load(path: String, vad: String): Long
    external fun start(model: Long, language: String): Long
    external fun decode(session: Long, samples: FloatArray?): ByteArray
    external fun end(session: Long)
    external fun unload(model: Long)
}

/** Owned by the ASR worker. Each recording has its own session and built-in VAD. */
internal class TinyAsr(context: Context, path: String, private val language: String) : AutoCloseable {
    private val model = File.createTempFile("tiny-vad-", ".onnx", context.cacheDir).let { vad ->
        try {
            context.assets.open("silero_vad.onnx").use { input ->
                vad.outputStream().use { input.copyTo(it) }
            }
            TinyNative.load(path, vad.absolutePath)
        } finally {
            vad.delete()
        }
    }

    override fun close() = TinyNative.unload(model)

    fun record(next: () -> ShortArray?, cancelled: () -> Boolean, emit: (String, Boolean) -> Unit) {
        val session = TinyNative.start(model, language)
        try {
            var committed = false
            while (!cancelled()) {
                val pcm = next()
                if (cancelled()) return
                val samples = pcm?.let { FloatArray(it.size) { i -> pcm[i] / 32768f } }
                val events = JSONArray(TinyNative.decode(session, samples).decodeToString())
                for (i in 0 until events.length()) {
                    if (cancelled()) return
                    val event = events.getJSONObject(i)
                    when (event.getString("type")) {
                        "commit" -> {
                            val text = buildString { words(event.getJSONArray("words"), committed) }
                            if (text.isNotBlank()) {
                                emit(text, true)
                                committed = true
                            }
                        }
                        "partial" -> emit(buildString {
                            words(event.getJSONArray("open"), committed)
                            words(event.getJSONArray("tail"), committed)
                        }, false)
                    }
                }
                if (pcm == null) break
            }
        } finally {
            TinyNative.end(session)
        }
    }

    private fun StringBuilder.words(items: JSONArray, committed: Boolean) {
        for (i in 0 until items.length()) {
            val word = items.getJSONObject(i)
            if ((committed || isNotEmpty()) && !word.optBoolean("join")) append(' ')
            append(word.getString("text"))
        }
    }
}
