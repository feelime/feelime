package com.feelime.ime

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.WaveReader
import com.k2fsa.sherpa.onnx.VersionInfo
import java.io.File

/** Debug-only entry point used by adb to validate the packaged final-pass model. */
class ModelSmokeTestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Thread({ runTest() }, "feelime-model-smoke-test").start()
    }

    private fun runTest() {
        val lines = ArrayList<String>()
        runCatching {
            val xasr = AsrEngineKind.fromValue(intent.getStringExtra("engine")) == AsrEngineKind.XASR
            val engine = if (xasr) AsrEngineKind.XASR else AsrEngineKind.DEFAULT
            val store = ModelStore(applicationContext)
            val source = checkNotNull(store.sourceFor(if (xasr) "asr-xasr-streaming" else "asr-streaming")) {
                "streaming model not installed (thin build)"
            }
            val words = intent.getStringExtra("hotwords")?.lines() ?: AsrHotwords.load(applicationContext)
            val hotwords = if (xasr) AsrHotwords.encodeXasr(applicationContext, source, words)
                else AsrHotwords.EncodedHotwords("", emptyList())
            lines += "engine=${engine.value} native=${VersionInfo.version}"
            val wave = WaveReader.readWave(File(filesDir, TEST_WAVE).absolutePath)
            check(wave.sampleRate == 16_000) { "Expected 16 kHz, got ${wave.sampleRate}" }
            val samples = if (intent.getBooleanExtra("vad", false)) {
                val filtered = FloatSampleBuffer(wave.samples.size)
                val pcm = ShortArray(wave.samples.size) { (wave.samples[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort() }
                fun collect(block: ShortArray) = filtered.append(FloatArray(block.size) { block[it] / 32768f })
                SileroVad(applicationContext).use { vad ->
                    val gate = SpeechGate(vad::probability)
                    gate.append(pcm, ::collect)
                    gate.finish(::collect)
                }
                lines += "vad input=${pcm.size} kept=${filtered.size}"
                if (filtered.size == 0) return@runCatching
                filtered.takeAndClear()
            } else wave.samples
            var finalText = ""
            FinalPassRecognizer(applicationContext, store,
                store.sourceFor(if (xasr) "asr-xasr-final" else "asr-final"), engine).let { recognizer ->
                try {
                    val result = recognizer.recognize(samples, hotwords.streamText)
                    finalText = result.text
                    lines += "final-pass elapsedMs=${result.elapsedMs} text=[${result.text}]"
                } finally {
                    recognizer.release()
                }
            }
            // Thin builds load the streaming model from the
            // downloaded copy - construct and decode one wave through the SAME
            // ModelStore resolution AsrEngine uses.
            val config = if (xasr) xasrStreamingConfig(source, AsrHotwords.xasrVocabPath(applicationContext, source))
                else streamingRecognizerConfig(source, AsrHotwords.vocabPath(applicationContext, source))
            OnlineRecognizer(modelAssetManager(applicationContext, source), config).let {
                try {
                    // Feed in 100 ms chunks exactly like AsrEngine.recordLoop.
                    val stream = it.createStream(hotwords.streamText)
                    try {
                        var offset = 0
                        while (offset < samples.size) {
                            val end = minOf(offset + SAMPLE_RATE_ASR / 10, samples.size)
                            val chunk = samples.copyOfRange(offset, end)
                            stream.acceptWaveform(chunk, SAMPLE_RATE_ASR)
                            while (it.isReady(stream)) it.decode(stream)
                            offset = end
                        }
                        if (xasr) stream.acceptWaveform(FloatArray(SAMPLE_RATE_ASR), SAMPLE_RATE_ASR)
                        stream.inputFinished()
                        while (it.isReady(stream)) it.decode(stream)
                        val text = it.getResult(stream).text
                        lines += "streaming mode=${source.javaClass.simpleName} text=[$text]"
                        val selected = AsrHotwords.selectFinalText(text, finalText, hotwords.phrases,
                            finalHasHotwords = xasr)
                        lines += "two-pass text=[$selected]"
                    } finally {
                        stream.release()
                    }
                } finally {
                    it.release()
                }
            }
        }.onSuccess {
            val message = lines.joinToString("\n")
            File(filesDir, RESULT_FILE).writeText(message)
            Log.i(TAG, message)
        }.onFailure { error ->
            val message = "ERROR ${error.stackTraceToString()}"
            File(filesDir, RESULT_FILE).writeText(message)
            Log.e(TAG, "Model smoke test failed", error)
        }
        finish()
    }

    private companion object {
        const val TAG = "FeelimeModelTest"
        const val TEST_WAVE = "asr-smoke.wav"
        const val RESULT_FILE = "asr-smoke-result.txt"
    }
}
