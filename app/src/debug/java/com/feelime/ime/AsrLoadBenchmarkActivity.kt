package com.feelime.ime

import android.app.Activity
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.VersionInfo
import com.k2fsa.sherpa.onnx.WaveReader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Fresh private process per run. Baseline and current models use the same
 * production configs, native library, thread counts and WAV chunking.
 * The optional private input JSON supplies cases and the old Kotlin protocol.
 * No production settings, models or IME process are changed. */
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
        val result = JSONObject().put("pid", Process.myPid()).put("native", VersionInfo.version)
        var streaming: OnlineRecognizer? = null
        var final: OfflineRecognizer? = null
        var post: TranscriptPostProcessor? = null
        val sampling = AtomicBoolean(true)
        fun rss(): Long = File("/proc/self/status").useLines { lines ->
            lines.first { it.startsWith("VmRSS:") }.trim().split(Regex("\\s+"))[1].toLong()
        }
        val initialRss = rss()
        result.put("initialRssKiB", initialRss).put("initialPssKiB", Debug.getPss())
        val peak = AtomicLong(initialRss)
        val sampler = Thread({
            while (sampling.get()) {
                peak.accumulateAndGet(rss(), ::maxOf)
                Thread.sleep(20)
            }
        }, "feelime-asr-rss")
        sampler.start()
        try {
            val workers = intent.getIntExtra("workers", 2)
            require(workers in 1..3)
            val mode = AsrRecognitionMode.fromValue(intent.getStringExtra("mode"))
            val baseline = intent.getBooleanExtra("baseline", false)
            val input = File(filesDir, "asr-benchmark.json").takeIf { it.isFile }?.let { JSONObject(it.readText()) }
            result.put("workers", workers).put("mode", mode.value).put("variant", if (baseline) "old" else "punct")
            val store = ModelStore(applicationContext)
            val prepared = SystemClock.elapsedRealtime()
            val root = File(filesDir, "models")
            val manifest = if (baseline) ModelManifest.parse(assets.open("asr-baseline-manifest.json").bufferedReader().use { it.readText() })
                else store.manifest()
            fun source(role: String): ModelSource {
                if (!baseline) return checkNotNull(store.sourceFor(role)) { "$role missing" }
                val spec = checkNotNull(manifest.byRole(role))
                val dir = File(root, spec.dir)
                val record = checkNotNull(ModelStore.InstallRecord.parse(File(dir, "INSTALL.json").readText()))
                check(record.matches(spec))
                spec.files.forEach { file ->
                    val path = File(root, file.path)
                    val digest = MessageDigest.getInstance("SHA-256")
                    path.inputStream().buffered().use { stream ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            digest.update(buffer, 0, n)
                        }
                    }
                    val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
                    check(path.length() == file.bytes && sha256 == file.sha256) { "Invalid baseline ${file.path}" }
                }
                return ModelSource.Directory(root.absolutePath)
            }
            val streamingSource = if (mode.usesStreaming) source("asr-xasr-streaming") else null
            val finalSource = if (mode.usesFinal) source("asr-xasr-final") else null
            val punctSource = if (baseline && mode.usesFinal) source("punctuation") else null
            val vocab = if (baseline) {
                val file = File(filesDir, "asr-hotwords/xasr-baseline-bpe.vocab")
                file.parentFile!!.mkdirs()
                file.writeBytes(assets.open("asr-hotwords/xasr-bpe.vocab").use { it.readBytes() })
                file.absolutePath
            } else AsrHotwords.xasrVocabPath(applicationContext, checkNotNull(streamingSource ?: finalSource), final = !mode.usesStreaming)
            result.put("verifyMs", SystemClock.elapsedRealtime() - prepared)
            val durations = ConcurrentHashMap<String, Long>()
            fun job(name: String, block: () -> Unit): () -> Unit = {
                val start = SystemClock.elapsedRealtime()
                try { block() } finally { durations[name] = SystemClock.elapsedRealtime() - start }
            }
            val jobs = mutableListOf<() -> Unit>()
            streamingSource?.let { src -> jobs += job("streaming") {
                streaming = OnlineRecognizer(modelAssetManager(applicationContext, src),
                    xasrStreamingConfig(src, vocab, if (baseline) "xasr-streaming" else AsrEngineKind.XASR.streamingDirectory))
            } }
            finalSource?.let { src -> jobs += job("final") {
                final = OfflineRecognizer(modelAssetManager(applicationContext, src),
                    xasrOfflineConfig(src, vocab, if (baseline) "xasr-final" else AsrEngineKind.XASR.finalDirectory))
            } }
            if (punctSource != null) jobs += job("punctuation") { post = TranscriptPostProcessor(applicationContext, store, punctSource) }
            val started = SystemClock.elapsedRealtime()
            runAsrModelLoads(jobs, workers)
            if (post == null) post = TranscriptPostProcessor(applicationContext, store, null)
            result.put("loadMs", SystemClock.elapsedRealtime() - started).put("partsMs", JSONObject(durations.toMap()))
                .put("loadedRssKiB", rss()).put("loadedPssKiB", Debug.getPss())
            val hot = if (baseline) checkNotNull(input).getString("oldHotwords")
                else AsrHotwords.encodeXasr(applicationContext, checkNotNull(streamingSource ?: finalSource),
                    input?.optString("hotwords")?.lines() ?: AsrHotwords.load(applicationContext), final = !mode.usesStreaming).streamText
            result.put("hotwords", hot)
            val cases = input?.getJSONArray("cases") ?: JSONArray().put(JSONObject().put("id", "single").put("wav", "asr-load.wav"))
            val rows = JSONArray()
            repeat(input?.optInt("repeats", 2) ?: 1) { repeat ->
                for (i in 0 until cases.length()) {
                    val case = cases.getJSONObject(i)
                    val file = File(filesDir, case.getString("wav"))
                    check(file.canonicalPath.startsWith(filesDir.canonicalPath + "/"))
                    val wave = WaveReader.readWave(file.absolutePath)
                    check(wave.sampleRate == SAMPLE_RATE_ASR)
                    val row = JSONObject().put("id", case.getString("id")).put("repeat", repeat)
                        .put("durationMs", wave.samples.size / 16.0)
                    val start = SystemClock.elapsedRealtimeNanos()
                    var streamText = ""
                    var firstPartialMs: Double? = null
                    streaming?.let { recognizer ->
                        val stream = recognizer.createStream(hot)
                        try {
                            for (offset in wave.samples.indices step 1600) {
                                stream.acceptWaveform(wave.samples.copyOfRange(offset, minOf(offset + 1600, wave.samples.size)), SAMPLE_RATE_ASR)
                                while (recognizer.isReady(stream)) recognizer.decode(stream)
                                if (firstPartialMs == null && recognizer.getResult(stream).text.isNotBlank()) {
                                    // Amount of audio needed; replay does not sleep in real time.
                                    firstPartialMs = minOf(offset + 1600, wave.samples.size) / 16.0
                                }
                            }
                            val tail = SystemClock.elapsedRealtimeNanos()
                            stream.acceptWaveform(FloatArray(SAMPLE_RATE_ASR), SAMPLE_RATE_ASR)
                            stream.inputFinished()
                            while (recognizer.isReady(stream)) recognizer.decode(stream)
                            streamText = recognizer.getResult(stream).text
                            row.put("tailMs", (SystemClock.elapsedRealtimeNanos() - tail) / 1e6)
                        } finally { stream.release() }
                    }
                    row.put("streamingMs", (SystemClock.elapsedRealtimeNanos() - start) / 1e6)
                        .put("firstPartialAudioMs", firstPartialMs).put("streamingText", streamText)
                    val finalStart = SystemClock.elapsedRealtimeNanos()
                    val text = final?.let { recognizer ->
                        val stream = recognizer.createStream(hot)
                        try {
                            stream.acceptWaveform(wave.samples, SAMPLE_RATE_ASR)
                            recognizer.decode(stream)
                            recognizer.getResult(stream).text
                        } finally { stream.release() }
                    }.orEmpty()
                    row.put("finalMs", (SystemClock.elapsedRealtimeNanos() - finalStart) / 1e6).put("finalText", text)
                    val selected = if (text.isBlank()) streamText else text
                    val postStart = SystemClock.elapsedRealtimeNanos()
                    val cleaned = if (baseline) selected else cyimeCleanModelText(selected, keepMarks = true)
                    val output = checkNotNull(post).final(cleaned, punctuated = !baseline, keepCase = !baseline)
                    row.put("postMs", (SystemClock.elapsedRealtimeNanos() - postStart) / 1e6)
                        .put("text", output).put("totalMs", (SystemClock.elapsedRealtimeNanos() - start) / 1e6)
                    rows.put(row)
                    result.put("finalText", text).put("streamingText", streamText).put("punctuatedText", output)
                }
            }
            result.put("cases", rows).put("decodedRssKiB", rss()).put("decodedPssKiB", Debug.getPss())
        } catch (error: Throwable) {
            result.put("error", error.stackTraceToString())
        } finally {
            sampling.set(false)
            sampler.join()
            result.put("peakRssKiB", peak.get())
            runCatching { post?.release() }
            runCatching { final?.release() }
            runCatching { streaming?.release() }
            File(filesDir, "asr-load-result.json").writeText(result.toString())
            Log.i("FeelimeAsrLoadTest", "Completed ${result.optString("variant")} ${result.optString("mode")}, error=${result.has("error")}")
            Process.killProcess(Process.myPid())
        }
    }
}
