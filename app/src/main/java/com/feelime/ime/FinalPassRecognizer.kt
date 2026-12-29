package com.feelime.ime

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig

/** Re-decodes a complete utterance with a stronger model: the bilingual
 *  Paraformer (DEFAULT) or, for the XASR set (issue #124), the offline
 *  X-ASR Zipformer2 transducer (Gilgamesh-J/X-ASR, Apache-2.0). The distributed X-ASR
 *  model restores punctuation itself; DEFAULT uses a separate punctuation model.
 *  Model source (design §12.3): the model comes from APK assets (full builds) or the
 *  verified filesDir download (thin builds); with neither present the
 *  constructor stays a no-op and recognize() reports the model as missing -
 *  constructing sherpa against missing files would exit(-1) the process
 *  (教训). */
class FinalPassRecognizer(
    context: Context,
    modelStore: ModelStore? = null,
    source: ModelSource? = (modelStore ?: ModelStore(context)).sourceFor("asr-final"),
    private val engine: AsrEngineKind = AsrEngineKind.DEFAULT,
) {

    private val recognizer: OfflineRecognizer? = source?.let {
        OfflineRecognizer(
            if (it is ModelSource.Assets) context.assets else null,
            when (engine) {
                AsrEngineKind.TINYASR -> error("TinyASR owns its final pass")
                AsrEngineKind.DEFAULT -> paraformerConfig(it)
                AsrEngineKind.XASR -> xasrOfflineConfig(it, AsrHotwords.xasrVocabPath(context, it, final = true))
            },
        )
    }

    val isReady: Boolean get() = recognizer != null

    fun recognize(samples: FloatArray, hotwords: String = ""): Result {
        val active = checkNotNull(recognizer) { "整句纠错模型未安装" }
        if (samples.isEmpty()) return Result("", 0)
        val started = SystemClock.elapsedRealtime()
        // X-ASR accepts raw BPE hotwords in both recording modes. Paraformer
        // has no contextual decoder; its two-pass path preserves stream hotwords.
        val stream = if (hotwords.isEmpty()) {
            active.createStream()
        } else {
            runCatching { active.createStream(hotwords) }
                .onFailure { Log.w(TAG, "Final-pass hotwords unsupported; using plain stream", it) }
                .getOrElse { active.createStream() }
        }
        return try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            active.decode(stream)
            val raw = active.getResult(stream).text
            Result(
                text = if (engine == AsrEngineKind.XASR) raw else raw.trim(),
                elapsedMs = SystemClock.elapsedRealtime() - started,
            )
        } finally {
            stream.release()
        }
    }

    fun release() = recognizer?.release()

    data class Result(val text: String, val elapsedMs: Long)

    private companion object {
        const val TAG = "FeelimeFinalPass"
        const val SAMPLE_RATE = 16_000
    }
}

private fun paraformerConfig(source: ModelSource) = OfflineRecognizerConfig(
    featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
    modelConfig = OfflineModelConfig(
        paraformer = OfflineParaformerModelConfig(
            model = source.pathFor("final-model/model.int8.onnx"),
        ),
        tokens = source.pathFor("final-model/tokens.txt"),
        numThreads = 2,
        provider = "cpu",
        modelType = "paraformer",
    ),
)

/** Use contextual decoding so sentence-only recordings can apply hotwords
 * without loading a streaming model. */
internal fun xasrOfflineConfig(source: ModelSource, hotwordVocab: String, directory: String = AsrEngineKind.XASR.finalDirectory) = OfflineRecognizerConfig(
    featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
    modelConfig = OfflineModelConfig(
        transducer = OfflineTransducerModelConfig(
                encoder = source.pathFor("${directory}/encoder-epoch-99-avg-1.int8.onnx"),
                decoder = source.pathFor("${directory}/decoder-epoch-99-avg-1.onnx"),
                joiner = source.pathFor("${directory}/joiner-epoch-99-avg-1.int8.onnx"),
        ),
        tokens = source.pathFor("${directory}/tokens.txt"),
        numThreads = 2,
        provider = "cpu",
        modelingUnit = "bpe",
        bpeVocab = hotwordVocab,
    ),
    decodingMethod = AsrHotwords.XASR_DECODING_METHOD,
    maxActivePaths = 16,
    hotwordsScore = 1.5f,
)
