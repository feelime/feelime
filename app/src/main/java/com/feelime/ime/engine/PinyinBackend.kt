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

    fun shapeTable(context: Context) =
        java.io.File(context.filesDir, "rime-flypy-source/" + BaseDictFiles.FLYPY_DICT)

    fun create(context: Context, mode: InputMode): TextEngine? = when (mode) {
        InputMode.PINYIN -> pinyin(context)
        InputMode.DOUBLE_PINYIN -> pinyin(context, DoublePinyinScheme.schemaId(context))
        InputMode.STROKE -> FeelimeTextEngine(StrokeDecoder {
            context.assets.open("engine-data/rime/stroke.dict.yaml")
        })
        InputMode.FLYPY -> FeelimeTextEngine(FlypyDecoder {
            shapeTable(context).inputStream()
        })
        else -> null
    }

    private fun pinyin(context: Context, schema: String? = null): TextEngine {
        val mappings = schema?.let { id ->
            { context.assets.open("engine-data/rime/$id.prism.txt").use { it.readBytes() } }
        }
        val semicolon = schema == "double_pinyin_sogou" || schema == "double_pinyin_ziguang"
        val decoder = PinyinDecoder(mappings, semicolon) {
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
