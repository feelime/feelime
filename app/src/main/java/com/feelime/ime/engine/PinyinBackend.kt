package com.feelime.ime.engine

import android.content.Context
import com.feelime.ime.BuildConfig
import java.io.File
import java.nio.channels.FileChannel

internal object PinyinBackend {
    private const val KEY = "full_pinyin_engine"

    fun current(context: Context): String {
        if (BuildConfig.FEELIME_ONLY) return "feelime"
        val prefs = context.getSharedPreferences(DoublePinyinScheme.PREF_FILE, Context.MODE_PRIVATE)
        return if (runCatching { prefs.getString(KEY, null) }.getOrNull() == "feelime") "feelime" else "rime"
    }

    fun useFeelime(context: Context) = current(context) == "feelime" || BaseDictInstaller.restoringRime(context)

    fun set(context: Context, value: String) {
        if (value !in setOf("rime", "feelime")) return
        context.getSharedPreferences(DoublePinyinScheme.PREF_FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY, value).apply()
    }

    fun shapeTable(context: Context) =
        BaseDictInstaller.shapeTable(context)

    fun create(context: Context, mode: InputMode, allowPersonalization: Boolean): TextEngine? = when (mode) {
        InputMode.PINYIN, InputMode.T9 -> pinyin(context, allowPersonalization, nineKey = mode == InputMode.T9)
        InputMode.DOUBLE_PINYIN -> pinyin(context, allowPersonalization, DoublePinyinScheme.schemaId(context))
        InputMode.STROKE -> FeelimeTextEngine(StrokeDecoder {
            context.assets.open("engine-data/rime/stroke.dict.yaml")
        })
        InputMode.FLYPY -> FeelimeTextEngine(FlypyDecoder {
            shapeTable(context).inputStream()
        })
        else -> null
    }

    fun addon(context: Context, resolved: ResolvedKeyboard, allowPersonalization: Boolean): TextEngine {
        val addon = checkNotNull(resolved.addon)
        val schema = if (resolved.mode == InputMode.DOUBLE_PINYIN) {
            checkNotNull(DeclarativeKeyboard.baseFor(resolved.mode, checkNotNull(resolved.scheme)))
        } else null
        val marker = DeclarativeKeyboard.pickPrefix(addon, resolved.schemaId)
        val projection = marker?.let { DeclarativeKeyboard.mapping(addon.rows) }
        return pinyin(context, allowPersonalization, schema, resolved.mode == InputMode.T9, projection, marker, resolved.schemaId)
    }

    fun prepareBase(context: Context, slot: java.io.File) = CompiledBase.open(slot) {
        context.assets.open("engine-data/rime/luna_pinyin.prism.txt").use { it.readBytes() }
    }

    private var simplified: SimplifiedChinese? = null

    @Synchronized
    private fun simplified(context: Context): SimplifiedChinese = simplified ?: SimplifiedChinese {
        context.assets.open("engine-data/rime/opencc/$it").bufferedReader()
    }.also { simplified = it }

    private fun mapDictionary(context: Context): java.nio.ByteBuffer {
        val dir = File(context.noBackupFilesDir, "pinyin")
        val index = File(dir, BuildConfig.PINYIN_SHA256 + ".fpy")
        if (!index.isFile || index.length() != BuildConfig.PINYIN_BYTES) {
            DictionaryFile.install(index, BuildConfig.PINYIN_BYTES, BuildConfig.PINYIN_SHA256) {
                context.assets.open("pinyin.fpy")
            }
            dir.listFiles()?.filter { it != index && it.extension == "fpy" }?.forEach { it.delete() }
        }
        return index.inputStream().use { stream ->
            stream.channel.map(FileChannel.MapMode.READ_ONLY, 0, BuildConfig.PINYIN_BYTES)
        }
    }

    // Independent cursor over the shared mapping. Never disturb the live candidate pages.
    fun correctionDecoder(context: Context, schema: String?): CodeDecoder {
        val table = schema?.let { id ->
            { context.assets.open("engine-data/rime/$id.prism.txt").use { it.readBytes() } }
        }
        return SimplifiedDecoder(PinyinDecoder(table) { mapDictionary(context) }) { simplified(context) }
    }

    private fun pinyin(
        context: Context, allowPersonalization: Boolean, schema: String? = null, nineKey: Boolean = false,
        projection: String? = null, marker: String? = null, sessionSchema: String? = null,
    ): TextEngine {
        val mappings = {
            val id = schema ?: FuzzyPinyin.STRICT_SCHEMA_ID
            val text = context.assets.open("engine-data/rime/$id.prism.txt").use { it.readBytes() }
            val base = if (schema == null) SpellingTable.build(text, FuzzyPinyin.mask(context), nineKey) else text
            if (projection != null && marker != null) SpellingTable.project(base, projection, marker) else base
        }
        val semicolon = schema == "double_pinyin_sogou" || schema == "double_pinyin_ziguang"
        val decoder = PinyinDecoder(mappings, semicolon, nineKey, marker) {
            mapDictionary(context)
        }.withBase(schema == null && !nineKey && projection == null) {
            BaseDictInstaller.activeSourceDir(context)?.let { slot ->
                // A legacy Rime slot can have no usable pinyin records.
                // Keep typing available without changing or removing the slot.
                CompiledBase.forSession(slot) { prepareBase(context, slot) }
            }
        }.withOverlays {
            DomainDictStore.activeOverlays(context)
        }
        val ranking: PinyinRanking = if (BuildConfig.PINYIN_NEURAL) {
            AndroidPinyinRanking(context.assets)
        } else {
            ContextPinyinRanking(context)
        }
        val scheme = sessionSchema ?: schema ?: if (nineKey) "t9" else "pinyin"
        val personalized = if (allowPersonalization) {
            LearnedDecoder(decoder, scheme) { SelectionStore.open(context) }
        } else decoder
        val phrases = PhraseDecoder(personalized) { CustomPhraseStore.phraseIndex(context, nineKey, projection) }
        return FeelimeTextEngine(SimplifiedDecoder(phrases) { simplified(context) }, ranking, sessionSchema)
    }
}
