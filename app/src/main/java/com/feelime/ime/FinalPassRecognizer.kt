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
 *  X-ASR Zipformer2 transducer (Gilgamesh-J/X-ASR, Apache-2.0). X-ASR
 *  punctuates and cases its English itself; its text is returned raw and
 *  cleaned by the caller (AsrEngine's xasr path).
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
                AsrEngineKind.DEFAULT -> paraformerConfig(it)
                AsrEngineKind.XASR -> xasrOfflineConfig(it)
            },
        )
    }

    fun recognize(samples: FloatArray, hotwords: String = ""): Result {
        val active = checkNotNull(recognizer) { "整句纠错模型未安装" }
        if (samples.isEmpty()) return Result("", 0)
        val started = SystemClock.elapsedRealtime()
        // Hotwords are best-effort here - a paraformer without contextual
        // support ignores (or rejects) them; reject falls back. X-ASR keeps
        // greedy search (upstream benchmark protocol) instead of re-biasing;
        // its hotwords survive the pass via AsrEngine.refine's selectFinalText.
        val stream = if (hotwords.isEmpty() || engine != AsrEngineKind.DEFAULT) {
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

/** XASR's X-ASR offline finalizer (issue #124): Zipformer2 transducer, greedy
 *  search (upstream's benchmark protocol), two threads since it only runs at a
 *  pause. Punctuates itself. No contextual biasing here - the streaming pass
 *  biases, and AsrEngine.refine keeps the streaming text when this greedy pass
 *  drops a hotword (selectFinalText). */
private fun xasrOfflineConfig(source: ModelSource) = OfflineRecognizerConfig(
    featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
    modelConfig = OfflineModelConfig(
        transducer = OfflineTransducerModelConfig(
            encoder = source.pathFor("xasr-final/encoder-epoch-99-avg-1.int8.onnx"),
            decoder = source.pathFor("xasr-final/decoder-epoch-99-avg-1.onnx"),
            joiner = source.pathFor("xasr-final/joiner-epoch-99-avg-1.int8.onnx"),
        ),
        tokens = source.pathFor("xasr-final/tokens.txt"),
        numThreads = 2,
        provider = "cpu",
    ),
    decodingMethod = "greedy_search",
)
