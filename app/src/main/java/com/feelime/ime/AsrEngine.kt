package com.feelime.ime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/** The AssetManager for asset-mode sources; null switches sherpa to its
 * file-path constructor (newFromFile JNI branch, design §12.3 thin builds). */
internal fun modelAssetManager(context: Context, source: ModelSource) =
    if (source is ModelSource.Assets) context.assets else null

/** Streaming recognizer config shared by AsrEngine and the debug model
 * smoke test (paths resolve per ModelSource). */
internal fun streamingRecognizerConfig(source: ModelSource, hotwordVocab: String): OnlineRecognizerConfig {
    fun path(file: String) = source.pathFor("asr-model/$file")
    return OnlineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = SAMPLE_RATE_ASR, featureDim = 80),
        modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = path("encoder.int8.onnx"),
                decoder = path("decoder.onnx"),
                joiner = path("joiner.int8.onnx"),
            ),
            tokens = path("tokens.txt"),
            numThreads = 1,
            provider = "cpu",
            modelType = "zipformer",
            modelingUnit = "cjkchar+bpe",
            bpeVocab = hotwordVocab,
        ),
        endpointConfig = EndpointConfig(
            rule1 = EndpointRule(false, 2.4f, 0f),
            rule2 = EndpointRule(true, 1.2f, 0f),
            rule3 = EndpointRule(false, 0f, 20f),
        ),
        enableEndpoint = true,
        decodingMethod = "modified_beam_search",
        // decoder 先选 top-k，再加入本次热词分，窄 beam 可能提前淘汰目标路径。
        // #79 姚程样本：TTS 音频 beam=8 即临界（2/8~4/8），12 才 8/8；
        // 用户真声（「程」发音近 chén，声学差距更大）12/score5 仍 6/8~7/8，
        // 16/score5 达 8/8 且扰动矩阵稳定，误插入/回归面全绿，故采用。
        maxActivePaths = 16,
        hotwordsScore = 5.0f,
    )
}

/** Streaming preview of the cyime engine (CyIME's Paraformer wiring): the
 *  bilingual streaming Paraformer, one fresh stream per VAD region and no
 *  sherpa endpointing - the segmenter decides where regions end. */
internal fun cyimeStreamingConfig(source: ModelSource): OnlineRecognizerConfig = OnlineRecognizerConfig(
    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE_ASR, featureDim = 80),
    modelConfig = OnlineModelConfig(
        paraformer = OnlineParaformerModelConfig(
            encoder = source.pathFor("cyime/paraformer-encoder.int8.onnx"),
            decoder = source.pathFor("cyime/paraformer-decoder.int8.onnx"),
        ),
        tokens = source.pathFor("cyime/paraformer-tokens.txt"),
        numThreads = 1,
        provider = "cpu",
    ),
    enableEndpoint = false,
)

internal const val SAMPLE_RATE_ASR = 16_000

/** Offline streaming recognizer using the bilingual zh/en Zipformer model. */
class AsrEngine(
    private val context: Context,
    private val listener: Listener,
) {
    interface Listener {
        fun onLoading()
        fun onListening()
        fun onPartial(text: String)
        fun onFinal(text: String)
        /** The whole recording's text replaces every segment delivered so far
         *  (the cyime engine's end-of-input re-read, issue #120). */
        fun onTranscript(text: String) {}
        fun onLevel(level: Float)
        fun onStopped()
        fun onError(message: String)
    }

    private val worker = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "feelime-asr") }
    private val modelStore = ModelStore(context)
    private val preferences = context.getSharedPreferences(AsrSettings.PREFS, Context.MODE_PRIVATE)
    private val idleUnload = AsrIdleUnload(
        schedule = { delay, block ->
            val task = worker.schedule(block, delay, java.util.concurrent.TimeUnit.MILLISECONDS)
            val cancel: () -> Unit = { task.cancel(false); Unit }
            cancel
        },
        unload = { if (!released.get() && !starting.get()) unloadModels() },
    )
    private val preferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AsrSettings.KEY_IDLE_UNLOAD && !released.get()) {
            runCatching { worker.execute { if (!released.get()) refreshIdleUnloadSetting() } }
        }
    }

    init {
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
    }

    private fun refreshIdleUnloadSetting() {
        idleUnload.setEnabled(preferences.getBoolean(AsrSettings.KEY_IDLE_UNLOAD, false))
    }

    /** 仅卸载模型链，保留 worker；下一次 start 会按当前模型来源重新加载。 */
    private fun unloadModels() {
        check(!running.get())
        releaseRecognizerChain()
    }

    /** transcripts never reach release logs; only lengths are recorded. */
    private inline fun transcriptLog(len: Int, debugLine: () -> String) {
        if (BuildConfig.DEBUG) {
            Log.i(TAG, debugLine())
        } else {
            Log.i(TAG, "transcript len=$len")
        }
    }
    private val running = AtomicBoolean(false)
    private val starting = AtomicBoolean(false)
    /** A normal stop drains captured audio; cancellation drops it. */
    private val stopRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var audioQueue: AsrAudioQueue? = null
    private var recognizer: OnlineRecognizer? = null
    /** Silero VAD of the cyime chain (null for DEFAULT). */
    private var vad: Vad? = null
    private var finalPassRecognizer: FinalPassRecognizer? = null
    private var postProcessor: TranscriptPostProcessor? = null
    private var loadedModels: AsrModelSnapshot? = null
    /** Engine the loaded chain runs (the snapshot's effective engine,
     *  which may be the fallback). */
    private var loadedEngine: AsrEngineKind = AsrEngineKind.DEFAULT

    /** 最近一次「真加载」（recognizer 缓存未命中、从盘重建链）完成的
     *  时间戳（elapsedRealtime，0=尚未加载过）。语音就绪震动（公众号
     *  NULL）用它区分「未加载→已加载」与「每次 startVoice 例行走的
     *  loading 态」——后者不震。空闲卸载后的重载同样算真加载。 */
    @Volatile var lastHardLoadAtMs: Long = 0
        private set

    /** 引擎当前是否已就绪（recognizer 在内存且与当前模型选择一致）。
     *  startVoice 据此跳过例行的 loading 态推送——例行等待只有
     *  ~100ms，推 loading 会让语音浮层「闪一下」（用户实测），引擎
     *  已热时 UI 直接从 idle 到聆听。 */
    @Synchronized fun isWarm(): Boolean =
        recognizer != null && loadedModels == selectedModels()

    /** 记下这次录音真正跑的引擎（可能是回落后的 DEFAULT）：切换引擎时链
     *  已在内存就不会重新加载，用户在键盘上看不出差别，设置页读这两项
     *  显示「上次录音用的是哪一套」。只在录音真的开始时写。 */
    private fun noteRecordingEngine() {
        preferences.edit()
            .putString(AsrSettings.KEY_LAST_ENGINE, loadedEngine.value)
            .putLong(AsrSettings.KEY_LAST_ENGINE_AT, System.currentTimeMillis())
            .apply()
    }

    @Synchronized fun start() {
        if (released.get()) return
        if (running.get() || !starting.compareAndSet(false, true)) return
        stopRequested.set(false)
        cancelRequested.set(false)
        worker.execute {
            idleUnload.becameActive()
            val failure = try {
                if (!released.get() && ensureRecognizer() && !stopRequested.get() && !cancelRequested.get()) {
                    if (loadedEngine == AsrEngineKind.CYIME) recordCyimeLoop() else recordLoop()
                }
                null
            } catch (error: Throwable) {
                error
            }
            // Capture this recording's result before reopening the start
            // gate. A new start may reset the flags as soon as it is open.
            // Do not clear the gate again after notifying the listener: that
            // would clear the next recording's ownership on a quick restart.
            val cancelled = cancelRequested.get() || released.get()
            starting.set(false)
            if (released.get()) idleUnload.close() else {
                refreshIdleUnloadSetting()
                idleUnload.becameIdle()
            }
            if (failure != null && !cancelled) {
                listener.onError(failure.message ?: failure.javaClass.simpleName)
            } else {
                listener.onStopped()
            }
        }
    }

    fun stop() {
        stopRequested.set(true)
        running.set(false)
    }

    /** Stop immediately without decoding or emitting the captured tail. */
    fun cancel() {
        stopRequested.set(true)
        cancelRequested.set(true)
        running.set(false)
        audioQueue?.cancel()
        runCatching { recorder?.stop() }
    }

    @Synchronized fun release() {
        if (!released.compareAndSet(false, true)) return
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        stopRequested.set(true)
        cancelRequested.set(true)
        running.set(false)
        audioQueue?.cancel()
        runCatching { recorder?.stop() }
        worker.execute {
            idleUnload.close()
            releaseRecorder()
            releaseRecognizerChain()
            // 先在 worker 上撤完空闲任务再关调度器，避免录音收尾与 release
            // 交错时向已关闭的调度器注册计时任务。
            worker.shutdown()
        }
    }

    /** Called only on the ASR worker, after the previous recording has
     * released its recorder/stream. Never replace native handles mid-decode. */
    private fun releaseRecognizerChain() {
        runCatching { postProcessor?.release() }.onFailure { Log.w(TAG, "Punctuation release failed", it) }
        postProcessor = null
        runCatching { finalPassRecognizer?.release() }.onFailure { Log.w(TAG, "Final-pass release failed", it) }
        finalPassRecognizer = null
        runCatching { recognizer?.release() }.onFailure { Log.w(TAG, "Streaming release failed", it) }
        recognizer = null
        runCatching { vad?.release() }.onFailure { Log.w(TAG, "VAD release failed", it) }
        vad = null
        loadedModels = null
    }

    private fun selectedModels(): AsrModelSnapshot {
        val engine = AsrEngineKind.fromValue(preferences.getString(AsrSettings.KEY_ENGINE, null))
        // Settings can change while a large downloaded file is verified.
        // Retry a changed backend instead of constructing a mixed chain.
        repeat(3) {
            val backend = modelStore.modelBackend()
            val snapshot = AsrModelSnapshot.capture(backend, modelStore.manifest(), engine, modelStore::sourceFor)
            if (backend == modelStore.modelBackend()) return snapshot
        }
        error(t(context, "模型来源正在切换，请稍后再试", "The model source is changing. Try again shortly."))
    }

    /** Resolve all roles at each start: optional downloads and backend
     * changes must take effect without restarting the IME service. */
    private fun ensureRecognizer(): Boolean {
        val selected = selectedModels()
        if (recognizer != null && loadedModels == selected) return true
        // onLoading 只在真要加载时推（缓存命中的热启动不推）——例行
        // 等待 ~100ms 就转聆听，推 loading 只会让浮层「闪一下」（用户
        // 实测）。startVoice 侧同口径（isWarm 时跳过 loading 态推送）。
        listener.onLoading()
        releaseRecognizerChain()
        val started = SystemClock.elapsedRealtime()
        val engine = selected.effectiveEngine()
        if (engine != selected.engine) {
            Log.w(TAG, "engine ${selected.engine.value} models missing; using ${engine.value}")
        }
        // Set when this is the first load failure the user hears about.
        var announceFailure = false
        val loaded = try {
            // The CyIME set is all or nothing: without its finalizer the chain
            // would be a different engine, so a set that fails to load falls
            // back to DEFAULT.
            if (engine == AsrEngineKind.CYIME) {
                val cyimeFailure = loadCyimeChain(selected)
                if (cyimeFailure == null) {
                    AsrEngineKind.CYIME
                } else {
                    releaseRecognizerChain()
                    Log.w(TAG, "engine cyime failed to load ($cyimeFailure); using default")
                    // Recorded before DEFAULT loads: the settings page must
                    // not call CyIME in effect even where DEFAULT cannot load.
                    announceFailure = preferences.getString(AsrSettings.KEY_CYIME_LOAD_FAILURE, null).isNullOrEmpty()
                    preferences.edit().putString(AsrSettings.KEY_CYIME_LOAD_FAILURE, cyimeFailure).apply()
                    try {
                        loadDefaultChain(selected)
                    } catch (fallback: Throwable) {
                        throw IllegalStateException(t(context,
                            "新方案的语音模型加载失败，默认方案的语音模型也不可用",
                            "The new plan's speech models failed to load; the default plan's speech models are unavailable too",
                        ), fallback)
                    }
                    AsrEngineKind.DEFAULT
                }
            } else {
                loadDefaultChain(selected)
                AsrEngineKind.DEFAULT
            }
        } catch (failure: Throwable) {
            releaseRecognizerChain()
            throw failure
        }
        // A set that failed to load is not cached under its own selection
        // (AsrModelSnapshot.cachedAs): the next recording retries it.
        loadedModels = selected.cachedAs(loaded)
        loadedEngine = loaded
        lastHardLoadAtMs = SystemClock.elapsedRealtime()
        Log.i(TAG, "Models ready in ${SystemClock.elapsedRealtime() - started} ms (engine=${loaded.value})")
        if (loaded == AsrEngineKind.CYIME) {
            preferences.edit().remove(AsrSettings.KEY_CYIME_LOAD_FAILURE).apply()
        }
        // The user chose this set to compare it: say so now rather than let
        // them compare the default engine by mistake. The settings page keeps
        // explaining the fallback for the recordings after this one.
        if (announceFailure) {
            throw IllegalStateException(t(context,
                "新方案的语音模型加载失败，已改用默认方案",
                "The new plan's speech models failed to load; the default plan is in use",
            ))
        }
        return true
    }

    /** The shipped chain: streaming Zipformer preview (hotwords) and the
     *  Paraformer final pass. */
    private fun loadDefaultChain(selected: AsrModelSnapshot) {
        val source = selected.sourceFor("asr-streaming")
        if (source == null) {
            error(t(context,
                "语音模型未安装：请在 设置 → 语音识别 中下载或切换模型来源",
                "Speech model is not installed. Download it or change its source in Settings → Speech recognition.",
            ))
        }
        recognizer = OnlineRecognizer(
            modelAssetManager(context, source),
            streamingRecognizerConfig(source, AsrHotwords.vocabPath(context, source)),
        )
        finalPassRecognizer = runCatching {
            FinalPassRecognizer(context, modelStore, selected.sourceFor("asr-final"))
        }.onFailure { Log.w(TAG, "Final-pass model unavailable; using streaming result", it) }
            .getOrNull()
        postProcessor = TranscriptPostProcessor(context, modelStore, selected.sourceFor("punctuation"))
    }

    /** The CyIME set (issue #120): streaming Paraformer preview, X-ASR
     *  finalizer and the bundled silero VAD. Null when the chain is up, else
     *  why it is not - the caller then runs DEFAULT. Every native handle is
     *  stored in its member as soon as it exists, so a later step failing
     *  still has releaseRecognizerChain() free the earlier ones. */
    private fun loadCyimeChain(selected: AsrModelSnapshot): String? {
        val source = checkNotNull(selected.sourceFor(AsrEngineKind.CYIME_ROLE))
        // sherpa exits the process on a missing asset: prove the VAD is there first.
        if (!runCatching { context.assets.open(CYIME_VAD_ASSET).close() }.isSuccess) return "VAD asset missing"
        finalPassRecognizer = runCatching { FinalPassRecognizer(context, modelStore, source, AsrEngineKind.CYIME) }
            .onFailure { Log.w(TAG, "X-ASR unavailable", it) }
            .getOrNull() ?: return "X-ASR failed to load"
        recognizer = runCatching {
            OnlineRecognizer(modelAssetManager(context, source), cyimeStreamingConfig(source))
        }.onFailure { Log.w(TAG, "streaming Paraformer unavailable", it) }
            .getOrNull() ?: return "streaming Paraformer failed to load"
        // X-ASR punctuates itself: no punctuation model in this chain.
        postProcessor = TranscriptPostProcessor(context, modelStore, null)
        vad = runCatching {
            Vad(
                context.assets,
                VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = CYIME_VAD_ASSET,
                        threshold = .6f,
                        minSilenceDuration = .064f,
                        minSpeechDuration = .15f,
                        windowSize = 512,
                        maxSpeechDuration = 30f,
                    ),
                ),
            )
        }.onFailure { Log.w(TAG, "VAD unavailable", it) }
            .getOrNull() ?: return "VAD failed to load"
        return null
    }

    private fun recordLoop() {
        check(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        ) { "请先在 Feelime 设置页授予麦克风权限" }

        // Hotword tokens must come from the same source as the loaded
        // recognizer, even if the settings page changes during this recording.
        val source = checkNotNull(loadedModels?.sourceFor("asr-streaming")) { "语音模型未安装" }
        val hotwords = AsrHotwords.encode(context, source)
        // Snapshot once per recording: the stream protocol string and the
        // plain phrase list for final-pass preservation both come from the
        // same parse, so settings edits mid-recording cannot desync them.

        val activeRecorder = newRecorder()
        recorder = activeRecorder
        // Raw phrases are encoded once by the configured native tokenizer.
        val stream = checkNotNull(recognizer).createStream(hotwords.streamText)
        val queue = AsrAudioQueue(MAX_PENDING_CHUNKS)
        audioQueue = queue
        var captureThread: Thread? = null
        var rawPartial = ""
        var currentPartial = ""
        var previousRawPartial: String? = null
        var previousDisplayedPartial = ""
        var previousFinal = ""
        var chunks = 0
        var lastAudioLogMs = 0L
        val utterance = FloatSampleBuffer(MAX_UTTERANCE_SAMPLES)
        fun emitFinal(text: String) {
            if (text.isBlank()) return
            // Keep the stored segment unprefixed: each partial/final callback
            // is derived from the recognizer's current raw segment, so a
            // correction cannot accumulate another separator.
            listener.onFinal(AsrSegmentSpacing.forNext(previousFinal, text))
            previousFinal = text
        }
        try {
            activeRecorder.startRecording()
            check(activeRecorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "麦克风启动失败" }
            running.set(true)
            if (stopRequested.get() || cancelRequested.get()) {
                running.set(false)
                return
            }
            // Decode and final-pass work can exceed the recorder's small
            // hardware buffer. Keep reading independently, then drain every
            // captured block on Stop before producing the final transcript.
            captureThread = startCapture(activeRecorder, queue)
            noteRecordingEngine()
            listener.onListening()

            while (!released.get() && !cancelRequested.get()) {
                val pcm = queue.take() ?: break
                val count = pcm.size
                val samples = FloatArray(count)
                var sumSquares = 0.0
                for (index in 0 until count) {
                    val sample = pcm[index] / 32768.0f
                    samples[index] = sample
                    sumSquares += sample * sample
                }
                val rms = sqrt(sumSquares / count).toFloat()
                utterance.append(samples)
                stream.acceptWaveform(samples, SAMPLE_RATE)
                decodeReady(stream)
                chunks += 1
                rawPartial = checkNotNull(recognizer).getResult(stream).text.trim()
                if (rawPartial != previousRawPartial) {
                    currentPartial = checkNotNull(postProcessor).partial(rawPartial)
                    previousRawPartial = rawPartial
                }
                val displayed = AsrSegmentSpacing.forNext(previousFinal, currentPartial)
                if (displayed != previousDisplayedPartial) {
                    transcriptLog(currentPartial.length) { "partial=[$currentPartial]" }
                    listener.onPartial(displayed)
                    previousDisplayedPartial = displayed
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastAudioLogMs >= 1_000L) {
                    Log.d(TAG, "audio chunks=$chunks rms=$rms resultLength=${currentPartial.length}")
                    lastAudioLogMs = now
                }

                if (checkNotNull(recognizer).isEndpoint(stream)) {
                    if (cancelRequested.get()) return
                    val endpointSamples = utterance.takeAndClear()
                    checkNotNull(recognizer).reset(stream)
                    val refined = refine(endpointSamples, rawPartial, hotwords.phrases)
                    val finalText = checkNotNull(postProcessor).final(refined)
                    Log.i(TAG, "endpoint")
                    transcriptLog(finalText.length) { "endpoint stream=[$rawPartial] refined=[$refined] final=[$finalText]" }
                    emitFinal(finalText)
                    rawPartial = ""
                    currentPartial = ""
                    previousRawPartial = null
                    previousDisplayedPartial = ""
                    listener.onPartial("")
                }
            }

            if (released.get() || cancelRequested.get()) return
            stream.inputFinished()
            decodeReady(stream)
            val tail = checkNotNull(recognizer).getResult(stream).text.trim()
            val streamTail = tail.ifBlank { rawPartial }
            val refined = refine(utterance.takeAndClear(), streamTail, hotwords.phrases)
            val finalText = checkNotNull(postProcessor).final(refined)
            Log.i(TAG, "stopped")
            transcriptLog(finalText.length) { "stopped stream=[$streamTail] refined=[$refined] final=[$finalText]" }
            emitFinal(finalText)
            listener.onPartial("")
        } finally {
            running.set(false)
            queue.cancel()
            runCatching { activeRecorder.stop() }
            captureThread?.join()
            audioQueue = null
            stream.release()
            releaseRecorder()
            listener.onLevel(0f)
        }
    }

    private fun decodeReady(stream: OnlineStream) {
        val active = checkNotNull(recognizer)
        while (active.isReady(stream)) active.decode(stream)
    }

    private fun refine(samples: FloatArray, streamingText: String, phrases: List<String> = emptyList()): String {
        // Avoid repeatedly running the offline model on rule-1 endpoints while
        // the microphone is open in a quiet room.
        if (streamingText.isBlank()) return ""
        if (samples.size < MIN_FINAL_PASS_SAMPLES) return streamingText
        val finalPass = finalPassRecognizer ?: return streamingText
        val result = runCatching { finalPass.recognize(samples) }
            .onSuccess { result ->
                val audioMs = samples.size * 1_000L / SAMPLE_RATE
                Log.i(TAG, "final-pass audioMs=$audioMs elapsedMs=${result.elapsedMs}")
                transcriptLog(result.text.length) { "final-pass text=[${result.text}]" }
            }
            .onFailure { Log.w(TAG, "Final-pass recognition failed; using streaming result", it) }
            .getOrNull()
            ?: return streamingText
        return AsrHotwords.selectFinalText(streamingText, result.text, phrases)
    }

    /** One recording's 16 kHz mono recorder. ColorOS applies a privacy/voice
     *  processing path to VOICE_RECOGNITION when the recorder belongs to an
     *  IME: the level still moves, but the recognizer receives unusable PCM.
     *  MIC gives the same raw 16 kHz samples as the working model self-test
     *  and standalone benchmark. */
    private fun newRecorder(): AudioRecord {
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        check(minBytes > 0) { "设备不支持 16 kHz 单声道录音" }
        return AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBytes * 2, CHUNK_SAMPLES * 4))
            .build()
            .also { check(it.state == AudioRecord.STATE_INITIALIZED) { "录音初始化失败" } }
    }

    /** Reads 100 ms blocks into [queue] until [running] clears; reports the
     *  input level to the listener and ends the queue with the first failure. */
    private fun startCapture(activeRecorder: AudioRecord, queue: AsrAudioQueue): Thread =
        Thread({
            var failure: Throwable? = null
            try {
                val buffer = ShortArray(CHUNK_SAMPLES)
                while (running.get()) {
                    val count = activeRecorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    if (count <= 0) {
                        if (!running.get()) break
                        error(t(context, "麦克风读取失败，请重试", "Microphone read failed. Try again."))
                    }
                    val pcm = buffer.copyOf(count)
                    var sumSquares = 0.0
                    for (sample in pcm) {
                        val value = sample / 32768.0
                        sumSquares += value * value
                    }
                    listener.onLevel((sqrt(sumSquares / count).toFloat() * 7.5f).coerceIn(0f, 1f))
                    if (!queue.offer(pcm)) {
                        if (released.get()) break
                        error(t(context,
                            "设备识别速度不足，录音已停止，请分段重试",
                            "Recognition cannot keep up. Recording stopped; try shorter segments.",
                        ))
                    }
                }
            } catch (error: Throwable) {
                if (!released.get()) failure = error
            } finally {
                running.set(false)
                runCatching { activeRecorder.stop() }
                queue.finish(failure)
            }
        }, "feelime-audio").also { it.start() }

    /** The cyime engine's recording (issue #120), CyIME's dictation session
     *  with whole-sentence finalization. Everything runs on this worker: the
     *  X-ASR pass at a pause and the re-read at stop are synchronous, so the
     *  capture queue buffers the audio that arrives meanwhile. */
    private fun recordCyimeLoop() {
        check(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        ) { "请先在 Feelime 设置页授予麦克风权限" }
        val activeRecognizer = checkNotNull(recognizer)
        val finalizer = checkNotNull(finalPassRecognizer) { "X-ASR 模型未安装" }
        val activePostProcessor = checkNotNull(postProcessor)
        val detector = SileroSpeechDetector(checkNotNull(vad))
        // One streaming stream per VAD region, recreated when the next region opens.
        var stream: OnlineStream? = null
        fun xasr(audio: FloatArray): String {
            val result = finalizer.recognize(audio)
            val audioMs = audio.size * 1_000L / SAMPLE_RATE
            Log.i(TAG, "final-pass audioMs=$audioMs elapsedMs=${result.elapsedMs}")
            transcriptLog(result.text.length) { "final-pass text=[${result.text}]" }
            return cyimeCleanModelText(result.text, keepMarks = true)
        }
        fun final(text: String): String {
            // The transcript separates pause segments with a space (CyIME's
            // 「停顿处空一格」); it is layout for the consumer, not text to clean.
            val lead = if (text.startsWith(' ')) " " else ""
            val finalText = lead + activePostProcessor.final(text.trim(), punctuated = true, keepCase = true)
            transcriptLog(finalText.length) { "final=[$finalText]" }
            return finalText
        }
        /** A failing X-ASR pass ends the take (CyIME does not promote an
         *  unverified preview either); the user gets a sentence, not a stack top. */
        fun failed(cause: Exception): Nothing = throw IllegalStateException(
            t(context,
                "新方案整句识别失败，请重试或切回默认方案",
                "The new plan's sentence recognition failed. Try again or switch back to the default plan.",
            ),
            cause,
        )
        val session = CyimeSession(
            engine = object : CyimeEngine {
                override fun detector(): SpeechDetector = detector

                override fun accept(samples: FloatArray): String {
                    val active = stream ?: activeRecognizer.createStream().also { stream = it }
                    active.acceptWaveform(samples, SAMPLE_RATE)
                    decodeReady(active)
                    return activeRecognizer.getResult(active).text
                }

                override fun finishStream(): String {
                    val active = stream ?: return ""
                    stream = null
                    return try {
                        active.setOption("is_final", "1")
                        active.inputFinished()
                        decodeReady(active)
                        activeRecognizer.getResult(active).text
                    } finally {
                        active.release()
                    }
                }

                override fun refinePunctuated(samples: FloatArray): String = xasr(samples)
            },
            onFinal = { text -> listener.onFinal(final(text)) },
            onPartial = { text ->
                transcriptLog(text.length) { "partial=[$text]" }
                listener.onPartial(text)
            },
            onTranscript = { text -> listener.onTranscript(final(text)) },
            abandoned = { released.get() || cancelRequested.get() },
            trace = { line -> transcriptLog(line.length) { line } },
        )

        val activeRecorder = newRecorder()
        recorder = activeRecorder
        val queue = AsrAudioQueue(MAX_PENDING_CHUNKS)
        audioQueue = queue
        var captureThread: Thread? = null
        try {
            activeRecorder.startRecording()
            check(activeRecorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "麦克风启动失败" }
            running.set(true)
            if (stopRequested.get() || cancelRequested.get()) {
                running.set(false)
                return
            }
            captureThread = startCapture(activeRecorder, queue)
            noteRecordingEngine()
            listener.onListening()

            var chunks = 0
            var lastAudioLogMs = 0L
            while (!released.get() && !cancelRequested.get()) {
                val pcm = queue.take() ?: break
                try {
                    session.accept(FloatArray(pcm.size) { pcm[it] / 32768.0f })
                } catch (failure: Exception) {
                    throw failed(failure)
                }
                chunks += 1
                val now = SystemClock.elapsedRealtime()
                if (now - lastAudioLogMs >= 1_000L) {
                    Log.d(TAG, "audio chunks=$chunks speaking=${session.isSpeaking}")
                    lastAudioLogMs = now
                }
            }

            if (released.get() || cancelRequested.get()) return
            Log.i(TAG, "stopped")
            try {
                session.finishInput()
            } catch (failure: Exception) {
                throw failed(failure)
            }
            listener.onPartial("")
        } finally {
            running.set(false)
            queue.cancel()
            runCatching { activeRecorder.stop() }
            captureThread?.join()
            audioQueue = null
            stream?.release()
            // A cancelled recording leaves the VAD mid-speech.
            detector.reset()
            releaseRecorder()
            listener.onLevel(0f)
        }
    }

    private fun releaseRecorder() {
        recorder?.let { active ->
            runCatching {
                if (active.recordingState == AudioRecord.RECORDSTATE_RECORDING) active.stop()
            }
            active.release()
        }
        recorder = null
    }

    private companion object {
        const val TAG = "FeelimeAsr"
        const val SAMPLE_RATE = 16_000
        const val CHUNK_SAMPLES = 1_600
        // At most 24 seconds / 768 KB of pending PCM; overload is explicit.
        const val MAX_PENDING_CHUNKS = 240
        const val MIN_FINAL_PASS_SAMPLES = SAMPLE_RATE / 4
        const val MAX_UTTERANCE_SAMPLES = SAMPLE_RATE * 24
        /** Silero VAD bundled for the cyime engine in every package variant
         *  (the engine's recognizers are download-only). */
        const val CYIME_VAD_ASSET = "asr-vad/silero_vad.onnx"
    }
}
