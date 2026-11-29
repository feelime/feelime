package com.feelime.ime

import android.app.Activity
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.VersionInfo
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** A fresh private benchmark process per run; never resets the production IME.
 * Serial/2-worker/3-worker runs use identical models, configs and verification.
 * RSS includes shared pages: compare fresh runs on the SAME device only. */
class AsrLoadBenchmarkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!File("/proc/self/cmdline").readText().substringBefore('\u0000').endsWith(":asrBenchmark")) {
            File(filesDir, "asr-load-result.json").writeText("{\"error\":\"benchmark requires a private process\"}")
            finish()
            return
        }
        Thread({ benchmark() }, "feelime-asr-benchmark").start()
    }

    private fun benchmark() {
        val result = JSONObject()
        result.put("pid", Process.myPid())
        var streaming: OnlineRecognizer? = null
        var final: FinalPassRecognizer? = null
        var punctuation: TranscriptPostProcessor? = null
        val sampling = AtomicBoolean(true)
        fun rss(): Long = File("/proc/self/status").useLines { lines ->
            lines.first { it.startsWith("VmRSS:") }.trim().split(Regex("\\s+"))[1].toLong()
        }
        val initialRss = rss()
        val peak = AtomicLong(initialRss)
        val sampler = Thread({
            while (sampling.get()) {
                peak.accumulateAndGet(rss(), ::maxOf)
                Thread.sleep(20)
            }
        }, "feelime-asr-rss")
        sampler.start()
        try {
            val workers = intent.getIntExtra("workers", 1)
            require(workers in 1..3)
            result.put("workers", workers).put("native", VersionInfo.version)
            val store = ModelStore(applicationContext)
            val prepared = SystemClock.elapsedRealtime()
            val streamingSource = checkNotNull(store.sourceFor("asr-xasr-streaming"))
            val finalSource = checkNotNull(store.sourceFor("asr-xasr-final"))
            val punctSource = checkNotNull(store.sourceFor("punctuation"))
            result.put("verifyMs", SystemClock.elapsedRealtime() - prepared)
            val durations = ConcurrentHashMap<String, Long>()
            fun job(name: String, block: () -> Unit): () -> Unit = {
                val start = SystemClock.elapsedRealtime()
                try { block() } finally { durations[name] = SystemClock.elapsedRealtime() - start }
            }
            val started = SystemClock.elapsedRealtime()
            runAsrModelLoads(listOf(
                job("streaming") {
                    streaming = OnlineRecognizer(modelAssetManager(applicationContext, streamingSource),
                        xasrStreamingConfig(streamingSource, AsrHotwords.xasrVocabPath(applicationContext, streamingSource)))
                },
                job("final") { final = FinalPassRecognizer(applicationContext, store, finalSource, AsrEngineKind.XASR) },
                job("punctuation") { punctuation = TranscriptPostProcessor(applicationContext, store, punctSource) },
            ), workers)
            result.put("loadMs", SystemClock.elapsedRealtime() - started)
                .put("partsMs", JSONObject(durations.toMap()))
                .put("initialRssKiB", initialRss).put("loadedRssKiB", rss())
            // Decode the same private WAV with the exact production hotwords.
            val wave = com.k2fsa.sherpa.onnx.WaveReader.readWave(File(filesDir, "asr-load.wav").absolutePath)
            val hot = AsrHotwords.encodeXasr(applicationContext, streamingSource)
            val text = checkNotNull(final).recognize(wave.samples, hot.streamText).text
            result.put("finalText", text)
            val recognizer = checkNotNull(streaming)
            val stream = recognizer.createStream(hot.streamText)
            try {
                for (offset in wave.samples.indices step 1600) {
                    stream.acceptWaveform(wave.samples.copyOfRange(offset, minOf(offset + 1600, wave.samples.size)), SAMPLE_RATE_ASR)
                    while (recognizer.isReady(stream)) recognizer.decode(stream)
                }
                stream.acceptWaveform(FloatArray(SAMPLE_RATE_ASR), SAMPLE_RATE_ASR)
                stream.inputFinished()
                while (recognizer.isReady(stream)) recognizer.decode(stream)
                result.put("streamingText", recognizer.getResult(stream).text)
            } finally { stream.release() }
            result.put("punctuatedText", checkNotNull(punctuation).final(text))
        } catch (error: Throwable) {
            result.put("error", error.stackTraceToString())
        } finally {
            sampling.set(false)
            sampler.join()
            result.put("peakRssKiB", peak.get())
            runCatching { punctuation?.release() }
            runCatching { final?.release() }
            runCatching { streaming?.release() }
            File(filesDir, "asr-load-result.json").writeText(result.toString())
            Log.i("FeelimeAsrLoadTest", result.toString())
            // This Activity has its own :asrBenchmark process, never the IME PID.
            Process.killProcess(Process.myPid())
        }
    }
}
