package com.feelime.ime

import android.content.Context
import android.util.Log
import com.feelime.ime.engine.ChineseNumberItn
import com.feelime.ime.engine.ItnClassifier
import com.k2fsa.sherpa.onnx.OfflinePunctuation
import com.k2fsa.sherpa.onnx.OfflinePunctuationConfig
import com.k2fsa.sherpa.onnx.OfflinePunctuationModelConfig
import java.util.Locale

/** Restores readable sentence marks for mixed Chinese-English transcripts while
 * keeping the existing English normalization and sentence-ending policy.
 * 句尾句号默认剥掉（ 的行为），可在「语音识别设置」
 *  里关闭（feelime_asr/strip_final_period=false 时保留模型给的标点）。 */
class TranscriptPostProcessor(
    context: Context,
    modelStore: ModelStore? = null,
    source: ModelSource? = (modelStore ?: ModelStore(context)).sourceFor("punctuation"),
) {
    private val appContext = context.applicationContext
    // Model source precedence (design §12.3): assets win, else the verified filesDir download;
    // with neither, punctuation degrades to no-op instead of feeding sherpa
    // a missing file (sherpa exit(-1)s the process on those).
    private val punctuation = source?.let {
        runCatching {
            OfflinePunctuation(
                if (it is ModelSource.Assets) context.assets else null,
                OfflinePunctuationConfig(
                    OfflinePunctuationModelConfig(
                        ctTransformer = it.pathFor("punctuation/model.int8.onnx"),
                        numThreads = 1,
                        provider = "cpu",
                    ),
                ),
            )
        }.onFailure { Log.w(TAG, "Punctuation model unavailable", it) }.getOrNull()
    }

    fun partial(text: String): String = EnglishTextNormalizer.normalize(text)

    /** [punctuated]: the text already carries its model's punctuation
     *  (X-ASR output); the punctuation model and its digit-spacing repair are
     *  skipped, ITN and the sentence-ending policy still apply - except that
     *  no question mark is guessed: a pause segment whose own marks were
     *  dropped (「你知道吗」) must not gain one CyIME would not write.
     *  [keepCase]: the model's own English casing stays (the cyime engine
     *  keeps what CyIME commits) instead of the lowercase normalization. */
    fun final(text: String, punctuated: Boolean = false, keepCase: Boolean = false): String {
        val normalized = if (keepCase) text.trim() else partial(text)
        if (normalized.isBlank()) return ""
        // 数字 ITN（#78）在标点恢复之前：识别原文里数字段以词界/句尾收束，
        // 标点模型插逗号后句尾裸段规则（「一共十二」）会失配；模型对含
        // 阿拉伯数字的输入同样在域内。关闭开关则原文进标点模型。
        val itnEnabled = appContext.getSharedPreferences("feelime_asr", Context.MODE_PRIVATE)
            .getBoolean(AsrSettings.KEY_ITN, false)
        val converted = if (itnEnabled) {
            val forceAll = AsrSettings.itnForceAll(appContext)
            // 开放面分类器随语音后处理器加载（资源缺失静默降级严格 KEEP）
            if (!forceAll && !ItnClassifier.loaded) {
                ItnClassifier.load(appContext)
                ChineseNumberItn.classifier = ItnClassifier
            }
            ChineseNumberItn.apply(normalized, forceAll = forceAll)
        } else normalized
        val restored = if (punctuated) converted else EnglishTextNormalizer.normalizeDigitPunctSpacing(
            punctuation?.addPunctuation(converted)?.trim().orEmpty().ifBlank { converted },
            converted,
        )
        val stripPeriod = appContext.getSharedPreferences("feelime_asr", Context.MODE_PRIVATE)
            .getBoolean(AsrSettings.KEY_STRIP_FINAL_PERIOD, true)
        if (!stripPeriod) return restored
        // 模型自带标点的文本只剥句尾句号，不猜问号（见 EnglishTextNormalizer.stripTrailingPeriod）。
        return if (punctuated) EnglishTextNormalizer.stripTrailingPeriod(restored)
        else EnglishTextNormalizer.ensureTerminalPunctuation(restored)
    }

    fun release() {
        punctuation?.release()
    }

    private companion object {
        const val TAG = "FeelimePostProcess"
    }
}

object EnglishTextNormalizer {
    private val spacedSuffix = Regex(
        "\\b(i|you|we|they|he|she|it|what|that|there|here|who|where|when|why|how)\\s+" +
            "(m|re|ve|ll|d|s)\\b",
    )
    private val spacedNegative = Regex("\\b(can|could|would|should|do|does|did|is|are|was|were|have|has|had|wo)\\s+t\\b")
    private val bareContractions = linkedMapOf(
        "whats" to "what's", "thats" to "that's", "theres" to "there's",
        "heres" to "here's", "whos" to "who's", "wheres" to "where's",
        "hows" to "how's", "im" to "i'm", "youre" to "you're",
        "youve" to "you've", "youll" to "you'll",
        "weve" to "we've", "theyre" to "they're", "theyve" to "they've",
        "hes" to "he's", "shes" to "she's", "dont" to "don't",
        "doesnt" to "doesn't", "didnt" to "didn't", "cant" to "can't",
        "couldnt" to "couldn't", "wouldnt" to "wouldn't", "shouldnt" to "shouldn't",
        "wont" to "won't", "isnt" to "isn't", "arent" to "aren't",
        "wasnt" to "wasn't", "werent" to "weren't", "havent" to "haven't",
        "hasnt" to "hasn't", "hadnt" to "hadn't",
    )
    private val whitespace = Regex("\\s+")
    private val contractionPatterns = bareContractions.map { (plain, replacement) ->
        Regex("\\b$plain\\b") to replacement
    }
    private val terminalPunctuation = Regex("[.!?。！？…]$")
    private val englishQuestion = Regex(
        "^(what|who|whose|where|when|why|how|is|are|am|was|were|do|does|did|" +
            "can|could|would|will|should|have|has|had)\\b",
    )

    fun normalize(text: String): String {
        var value = text.trim().replace(whitespace, " ").lowercase(Locale.ENGLISH)
        value = spacedSuffix.replace(value) { "${it.groupValues[1]}'${it.groupValues[2]}" }
        value = spacedNegative.replace(value) {
            val stem = it.groupValues[1]
            if (stem == "wo") "won't" else "${stem}n't"
        }
        contractionPatterns.forEach { (pattern, contraction) ->
            value = pattern.replace(value, contraction)
        }
        return value
    }

    // 纯环视收集（零宽）：链式 1.2.3 的重叠 run（1.2 与 2.3）都要拿到
    // ——普通 findAll 非重叠，第二个 run 会被第一个 match 消费掉。
    private val digitPunctRun = Regex("(?=(\\d)([.,])(\\d))")

    /** 标点模型输出归一：只恢复「标点处理前（converted）本就连续」的
     *  数字-标点-数字串——口语标点模型把 ITN 产物 1.23 排成 "1 . 23"
     *  （英文标点空格习惯），中文数字排版无空格。以 converted 为白名
     *  单而不是无条件压空格：句点两侧数字也可能是相邻的两句（「他选
     *  1 . 2个人弃权」——模型自插的英文句点），不能并成小数（codex
     *  P2）。同构 run 多次出现一次 replace 全恢复；链式 1 . 2 . 3 由
     *  多个 run 依次复原。 */
    fun normalizeDigitPunctSpacing(text: String, converted: String): String {
        var out = text
        for (m in digitPunctRun.findAll(converted)) {
            val (a, p, b) = m.destructured
            out = out.replace(Regex("$a\\s*${Regex.escape(p)}\\s*$b"), "$a$p$b")
        }
        return out
    }

    /** 模型自带标点的文本（cyime 的 X-ASR 输出）：只剥句尾句号。不猜问号——
     *  停顿片段自己的标点已按 CyIME 的规则去掉（「你知道吗」），再补一个「？」
     *  就是写了模型没写的标点。 */
    fun stripTrailingPeriod(text: String): String {
        val clean = text.trimEnd()
        return if (clean.isNotEmpty() && clean.last() in ".。") clean.dropLast(1).trimEnd() else clean
    }

    fun ensureTerminalPunctuation(text: String): String {
        val clean = text.trim()
        if (clean.isEmpty()) return clean
        if (terminalPunctuation.containsMatchIn(clean)) {
            // 语音结果默认不以句号收尾 —— 标点模型（或上一版
            // 的兜底）给的句尾句号剥掉；问号/叹号/省略号自带语义，保留。
            // 剥掉后 trimEnd："ok ." 这类模型输出不留尾巴。
            return if (clean.last() in ".。") clean.dropLast(1).trimEnd() else clean
        }
        val lower = clean.lowercase(Locale.ENGLISH)
        return when {
            clean.last() in "吗呢么" -> "$clean？"
            englishQuestion.containsMatchIn(lower) -> "$clean?"
            else -> clean
        }
    }
}
