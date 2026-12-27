package com.feelime.ime

import android.content.Context
import com.feelime.ime.engine.DirectTextEngine
import com.feelime.ime.engine.DoublePinyinScheme
import com.feelime.ime.engine.FuzzyPinyin
import com.feelime.ime.engine.HunspellTextEngine
import com.feelime.ime.engine.InputMode
import com.feelime.ime.engine.KeyboardCatalog
import com.feelime.ime.engine.MozcTextEngine
import com.feelime.ime.engine.PinyinBackend
import com.feelime.ime.engine.RimeTextEngine
import com.feelime.ime.engine.TextEngine
import com.feelime.ime.engine.StartupFallback
import com.feelime.ime.engine.BaseDictInstaller
import com.feelime.ime.engine.KeyboardAddonStore

object InputModeBridge {
    private val byWire = InputMode.entries.associateBy { it.wireName }
    fun fromWire(wire: String): InputMode? = byWire[wire]
}

object EngineFactory {
    /**
     * [keyboardId] 是用户选中的键盘身份（`addon:<pkgId>` 或内置模式名）。
     * 外挂键盘必须解析出本次会话实际使用的 schema；解析失败直接抛错，由
     * 上层保留上一块可用键盘——不能键面显示分组键、引擎却静默用内置 schema。
     */
    fun create(context: Context, mode: InputMode, keyboardId: String?, allowPersonalization: Boolean): TextEngine {
        fun guarded(schema: String?, primary: () -> TextEngine, rime: () -> TextEngine?): TextEngine {
            if (BuildConfig.FEELIME_ONLY) return primary()
            return StartupFallback(schema, primary, {
                if (BaseDictInstaller.rimeAvailable(context, mode)) rime() else null
            }) {
                android.os.Handler(context.mainLooper).post {
                    android.widget.Toast.makeText(context, t(context,
                        "Feelime 启动失败，本次输入已切换到 Rime",
                        "Feelime failed to start. Using Rime for this session."),
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
        if (KeyboardCatalog.isAddonId(keyboardId)) {
            val resolved = KeyboardCatalog.resolve(
                context, keyboardId!!, DoublePinyinScheme.resolve(context),
            )
            if (resolved.mode != mode) {
                throw IllegalStateException("keyboard ${resolved.id} is not a ${mode.wireName} keyboard")
            }
            val schema = resolved.schemaId
            // v2 直出包没有 schema：键面上屏的就是文字/编辑动作，引擎
            // 仍是内置 Direct（用来承载退格、回车与宿主提交）。
            if (schema == null) {
                if (resolved.mode == InputMode.DIRECT) return DirectTextEngine()
                throw IllegalStateException("keyboard ${resolved.id} has no schema")
            }
            fun addonRime() = RimeTextEngine(
                context,
                schema,
                resolved.addon?.let {
                    com.feelime.ime.engine.DeclarativeKeyboard.pickPrefix(it, schema)
                },
                readOnly = !allowPersonalization,
            )
            if (!PinyinBackend.useFeelime(context)) return addonRime()
            return guarded(schema, { PinyinBackend.addon(context, resolved, allowPersonalization) }) {
                val addon = checkNotNull(resolved.addon)
                if (KeyboardCatalog.canDeployRime(context, addon) &&
                    KeyboardAddonStore.ensureDeployed(context, addon, resolved.scheme)) addonRime() else null
            }
        }
        if (mode in setOf(InputMode.PINYIN, InputMode.DOUBLE_PINYIN, InputMode.T9, InputMode.STROKE, InputMode.FLYPY)
            && PinyinBackend.useFeelime(context)) {
            return guarded(null, { checkNotNull(PinyinBackend.create(context, mode, allowPersonalization)) }) {
                standard(context, mode, !allowPersonalization)
            }
        }
        return standard(context, mode, !allowPersonalization)
    }

    private fun standard(context: Context, mode: InputMode, readOnly: Boolean): TextEngine =
        when (mode) {
            InputMode.DIRECT -> DirectTextEngine()
            // 模糊音开启时用预编译的 fuzzy 变体（按掩码物化 prism）；其资产缺失
            // （部署不完整/变体缺失）时回落正宫，保证全拼模式始终可用。
            InputMode.PINYIN -> RimeTextEngine(
                context,
                com.feelime.ime.engine.EngineDataStore.fuzzySchemaId(context)
                    ?: FuzzyPinyin.STRICT_SCHEMA_ID,
                readOnly = readOnly,
            )
            InputMode.DOUBLE_PINYIN -> RimeTextEngine(
                context, DoublePinyinScheme.schemaId(context),
                readOnly = readOnly,
            )
            // T9 九宫格：数字键面（schema 侧 xlit 把音节表映射成数字串）。
            InputMode.T9 -> RimeTextEngine(
                context,
                com.feelime.ime.engine.EngineDataStore.t9FuzzySchemaId(context)
                    ?: com.feelime.ime.engine.FuzzyPinyin.T9_STRICT_SCHEMA_ID,
                readOnly = readOnly,
            )
            InputMode.STROKE -> RimeTextEngine(context, "feelime_stroke", readOnly = readOnly)
            InputMode.FLYPY -> RimeTextEngine(
                context, com.feelime.ime.engine.BaseDictFiles.FLYPY_SCHEMA,
                readOnly = readOnly,
            )
            InputMode.FRENCH -> HunspellTextEngine(context, "fr", "bonjour")
            InputMode.RUSSIAN -> HunspellTextEngine(context, "ru_RU", "ёлка")
            InputMode.JAPANESE -> MozcTextEngine(context)
            InputMode.HANDWRITING -> DirectTextEngine()
        }
}
