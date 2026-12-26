package com.feelime.ime.engine

import android.content.Context
import com.feelime.ime.BuildConfig
import java.io.FileInputStream
import java.nio.channels.FileChannel

internal object PinyinBackend {
    private const val KEY = "full_pinyin_engine"

    fun current(context: Context): String? {
        if (!BuildConfig.EXPERIMENTAL_PINYIN) return null
        val prefs = context.getSharedPreferences(DoublePinyinScheme.PREF_FILE, Context.MODE_PRIVATE)
        return if (runCatching { prefs.getString(KEY, null) }.getOrNull() == "feelime") "feelime" else "rime"
    }

    fun set(context: Context, value: String) {
        if (!BuildConfig.EXPERIMENTAL_PINYIN || value !in setOf("rime", "feelime")) return
        context.getSharedPreferences(DoublePinyinScheme.PREF_FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY, value).apply()
    }

    fun create(context: Context): TextEngine {
        val decoder = PinyinDecoder {
            context.assets.openFd("pinyin.fpy").use { asset ->
                FileInputStream(asset.fileDescriptor).use { stream ->
                    stream.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
                }
            }
        }
        val ranking = if (BuildConfig.PINYIN_NEURAL) AndroidPinyinRanking(context.assets) else null
        return FeelimeTextEngine(decoder, ranking)
    }
}
