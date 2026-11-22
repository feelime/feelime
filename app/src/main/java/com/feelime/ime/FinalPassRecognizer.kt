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
 *  Paraformer (DEFAULT) or the offline X-ASR transducer (issue #120), which
 *  also punctuates and cases its output itself.
 *  Model source (design §12.3): the model comes from APK assets (full builds) or the
 *  verified filesDir download (thin builds); with neither present the
 *  constructor stays a no-op and recognize() reports the model as missing -
 *  constructing sherpa against missing files would exit(-1) the process
 *  ( 教训). */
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
                AsrEngineKind.XASR -> xasrConfig(it)
            },
        )
    }

    fun recognize(samples: FloatArray, hotwords: String = ""): Result {
        val active = checkNotNull(recognizer) { "整句纠错模型未安装" }
        if (samples.isEmpty()) return Result("", 0)
        val started = SystemClock.elapsedRealtime()
        // Below X-ASR's usable length there is nothing to correct with:
        // report blank so the caller keeps its streaming text (DEFAULT
        // has no such floor).
        val input = if (engine == AsrEngineKind.XASR) xasrInput(samples) else samples
        if (input == null) return Result("", 0)
        // Hotwords are best-effort here - a paraformer without
        // contextual support ignores (or rejects) them; reject falls back.
        val stream = if (hotwords.isEmpty() || engine == AsrEngineKind.XASR) {
            active.createStream()
        } else {
            runCatching { active.createStream(hotwords) }
                .onFailure { Log.w(TAG, "Final-pass hotwords unsupported; using plain stream", it) }
                .getOrElse { active.createStream() }
        }
        return try {
            stream.acceptWaveform(input, SAMPLE_RATE)
            active.decode(stream)
            Result(
                text = active.getResult(stream).text.trim(),
                elapsedMs = SystemClock.elapsedRealtime() - started,
            )
        } finally {
            stream.release()
        }
    }

    /** X-ASR is a chunked model: on short utterances it stays silent or emits
     *  noise (host probe, speech + the 1.2 s endpoint silence: 0.9 s -> "Gee.",
     *  1.1 s -> all correct), while the streaming Zipformer already reads
     *  those fine - so segments under 2.4 s keep the streaming text. Its
     *  offline graph also aborts on < 1440 samples and >= ~40 s of input
     *  (CyIME's finding); the engine's own 24 s buffer already sits inside
     *  that window, the cap only keeps other callers from exiting the process. */
    private fun xasrInput(samples: FloatArray): FloatArray? = when {
        samples.size < MIN_XASR_SAMPLES -> null
        samples.size > MAX_XASR_SAMPLES -> samples.copyOf(MAX_XASR_SAMPLES)
        else -> samples
    }

    fun release() = recognizer?.release()

    data class Result(val text: String, val elapsedMs: Long)

    private companion object {
        const val TAG = "FeelimeFinalPass"
        const val SAMPLE_RATE = 16_000
        const val MIN_XASR_SAMPLES = SAMPLE_RATE * 24 / 10
        const val MAX_XASR_SAMPLES = SAMPLE_RATE * 30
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

/** Upstream deploys X-ASR with greedy search (its benchmark protocol);
 *  no hotwords: the model's BPE vocabulary differs from the shipped
 *  hotword encoder's (AsrHotwords pins tokens.txt), so phase 1 ships none. */
private fun xasrConfig(source: ModelSource) = OfflineRecognizerConfig(
    featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
    modelConfig = OfflineModelConfig(
        transducer = OfflineTransducerModelConfig(
            encoder = source.pathFor("xasr-final/encoder.int8.onnx"),
            decoder = source.pathFor("xasr-final/decoder.onnx"),
            joiner = source.pathFor("xasr-final/joiner.int8.onnx"),
        ),
        tokens = source.pathFor("xasr-final/tokens.txt"),
        numThreads = 2,
        provider = "cpu",
    ),
    decodingMethod = "greedy_search",
)
