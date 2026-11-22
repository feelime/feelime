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
 *  Paraformer (DEFAULT) or, for the CyIME set (issue #120), the offline
 *  X-ASR transducer. X-ASR punctuates and cases its English itself; its
 *  text is returned raw and cleaned by the caller (AsrEngine's cyime path,
 *  CyIME's cleanSenseVoiceText).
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
                AsrEngineKind.CYIME -> xasrConfig(it)
            },
        )
    }

    fun recognize(samples: FloatArray, hotwords: String = ""): Result {
        val active = checkNotNull(recognizer) { "整句纠错模型未安装" }
        if (samples.isEmpty()) return Result("", 0)
        val started = SystemClock.elapsedRealtime()
        // X-ASR aborts outside its input window (see xasrInput); DEFAULT
        // takes the samples as they are.
        val input = if (engine == AsrEngineKind.CYIME) xasrInput(samples) else samples
        // Hotwords are best-effort here - a paraformer without
        // contextual support ignores (or rejects) them; reject falls back.
        val stream = if (hotwords.isEmpty() || engine == AsrEngineKind.CYIME) {
            active.createStream()
        } else {
            runCatching { active.createStream(hotwords) }
                .onFailure { Log.w(TAG, "Final-pass hotwords unsupported; using plain stream", it) }
                .getOrElse { active.createStream() }
        }
        return try {
            stream.acceptWaveform(input, SAMPLE_RATE)
            active.decode(stream)
            val raw = active.getResult(stream).text
            Result(
                text = if (engine == AsrEngineKind.CYIME) raw else raw.trim(),
                elapsedMs = SystemClock.elapsedRealtime() - started,
            )
        } finally {
            stream.release()
        }
    }

    /** The X-ASR int8 export aborts in its encoder below 1440 samples and at
     *  40.2 s or more (CyIME's scan): short regions are padded with silence
     *  (CyIME's XASR_MIN_SAMPLES); input is capped where the segmenter's 30 s
     *  hard cut lands at the latest (one 32 ms frame later), far below the abort. */
    private fun xasrInput(samples: FloatArray): FloatArray = when {
        samples.size < MIN_XASR_SAMPLES -> samples.copyOf(MIN_XASR_SAMPLES)
        samples.size > MAX_XASR_SAMPLES -> samples.copyOf(MAX_XASR_SAMPLES)
        else -> samples
    }

    fun release() = recognizer?.release()

    data class Result(val text: String, val elapsedMs: Long)

    private companion object {
        const val TAG = "FeelimeFinalPass"
        const val SAMPLE_RATE = 16_000
        const val MIN_XASR_SAMPLES = 4_000
        const val MAX_XASR_SAMPLES = SAMPLE_RATE * 31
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

/** CyIME's X-ASR finalizer verbatim: offline transducer, greedy search
 *  (upstream's benchmark protocol), two threads since it only runs at a
 *  pause. No hotwords - neither model of the set has a channel for them. */
private fun xasrConfig(source: ModelSource) = OfflineRecognizerConfig(
    featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
    modelConfig = OfflineModelConfig(
        transducer = OfflineTransducerModelConfig(
            encoder = source.pathFor("cyime/xasr-encoder.int8.onnx"),
            decoder = source.pathFor("cyime/xasr-decoder.onnx"),
            joiner = source.pathFor("cyime/xasr-joiner.int8.onnx"),
        ),
        tokens = source.pathFor("cyime/xasr-tokens.txt"),
        numThreads = 2,
        provider = "cpu",
    ),
    decodingMethod = "greedy_search",
)
