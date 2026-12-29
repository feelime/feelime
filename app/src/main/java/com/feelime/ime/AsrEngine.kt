package com.feelime.ime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.feelime.ime.AsrDiagnostics.Code
import com.feelime.ime.AsrDiagnostics.Failure
import com.feelime.ime.AsrDiagnostics.Stage
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/** The AssetManager for asset-mode sources; null switches sherpa to its
 * file-path constructor (newFromFile JNI branch, design §12.3 thin builds). */
internal fun modelAssetManager(context: Context, source: ModelSource) =
    if (source is ModelSource.Assets) context.assets else null

/** AudioRecord source selection: raw MIC by default for ROM compatibility,
 *  VOICE_COMMUNICATION when the user opts into echo cancellation (#139). */
internal fun resolveAsrAudioSource(echoCancellation: Boolean): Int =
    if (echoCancellation) MediaRecorder.AudioSource.VOICE_COMMUNICATION
    else MediaRecorder.AudioSource.MIC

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

/** X-ASR streaming transducer. The raw, CJK-separated hotword protocol and
 * text BPE vocabulary also work on the pinned sherpa-onnx 1.13.6. */
internal fun xasrStreamingConfig(source: ModelSource, hotwordVocab: String, directory: String = AsrEngineKind.XASR.streamingDirectory): OnlineRecognizerConfig {
    fun path(file: String) = source.pathFor("${directory}/$file")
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
            modelType = "zipformer2",
            modelingUnit = "bpe",
            bpeVocab = hotwordVocab,
        ),
        endpointConfig = EndpointConfig(
            rule1 = EndpointRule(false, 2.4f, 0f),
            rule2 = EndpointRule(true, 1.2f, 0f),
            rule3 = EndpointRule(false, 0f, 20f),
        ),
        enableEndpoint = true,
        decodingMethod = AsrHotwords.XASR_DECODING_METHOD,
        // Context participates before pruning, without boosting blank frames.
        maxActivePaths = 16,
        hotwordsScore = 1.5f,
    )
}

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
        fun onLevel(level: Float)
        fun onStopped()
        fun onError(message: String, missingModel: Boolean)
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
    @Volatile private var echoCanceler: AcousticEchoCanceler? = null
    @Volatile private var noiseSuppressor: NoiseSuppressor? = null
    @Volatile private var audioQueue: AsrAudioQueue? = null
    private var recognizer: OnlineRecognizer? = null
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
        chainReady() && loadedModels == selectedModels()

    private var tiny: TinyAsr? = null

    private fun chainReady(): Boolean = tiny != null || loadedModels?.mode?.isReady(
        streamingReady = recognizer != null,
        finalReady = finalPassRecognizer?.isReady == true,
    ) == true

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
            val trace = AsrDiagnostics()
            val failure = try {
                if (!released.get() && ensureRecognizer(trace) && !stopRequested.get() && !cancelRequested.get()) {
                    Diagnostics.log("asr", "ready ${trace.configuration()}")
                    if (loadedEngine == AsrEngineKind.TINYASR) recordTiny(trace)
                    else runCatching { SileroVad(context) }
                        .onFailure {
                            Diagnostics.log("asr", "stage=VAD_LOAD code=${trace.failureCode(it)} fallback=unfiltered")
                            Log.w(TAG, "VAD unavailable, continuing without filtering", it)
                        }
                        .getOrNull().use { vad ->
                            if (loadedModels?.mode == AsrRecognitionMode.FINAL_ONLY) recordFinalOnlyLoop(vad, trace) else recordLoop(vad, trace)
                        }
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
            Diagnostics.log("asr", trace.outcome(failure, cancelled))
            starting.set(false)
            if (released.get()) idleUnload.close() else {
                refreshIdleUnloadSetting()
                idleUnload.becameIdle()
            }
            if (failure != null && !cancelled) {
                listener.onError(failure.message ?: failure.javaClass.simpleName,
                    failure is Failure && failure.code == Code.MODEL_MISSING)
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
        tiny?.close()
        tiny = null
        runCatching { postProcessor?.release() }.onFailure { Log.w(TAG, "Punctuation release failed", it) }
        postProcessor = null
        runCatching { finalPassRecognizer?.release() }.onFailure { Log.w(TAG, "Final-pass release failed", it) }
        finalPassRecognizer = null
        runCatching { recognizer?.release() }.onFailure { Log.w(TAG, "Streaming release failed", it) }
        recognizer = null
        loadedModels = null
    }

    private fun selectedModels(): AsrModelSnapshot {
        val engine = AsrEngineKind.fromValue(preferences.getString(AsrSettings.KEY_ENGINE, null))
        if (engine == AsrEngineKind.TINYASR) {
            val mode = if (preferences.getBoolean(AsrSettings.KEY_TINY_STREAMING, false))
                AsrRecognitionMode.TWO_PASS else AsrRecognitionMode.FINAL_ONLY
            val language = preferences.getString(AsrSettings.KEY_TINY_LANGUAGE, null) ?: AsrSettings.DEFAULT_TINY_LANGUAGE
            val pack = modelStore.manifest().models.firstOrNull { language in it.languages }
                ?: return AsrModelSnapshot(modelStore.modelBackend(), engine, mode, emptyList(), language)
            val role = AsrModelSnapshot.Role(pack.role, modelStore.sourceFor(pack.role), pack.id, pack.version, pack.files)
            return AsrModelSnapshot(modelStore.modelBackend(), engine, mode, listOf(role), language)
        }
        val mode = AsrSettings.recognitionMode(context)
        // Settings can change while a large downloaded file is verified.
        // Retry a changed backend instead of constructing a mixed chain.
        repeat(3) {
            val backend = modelStore.modelBackend()
            val snapshot = AsrModelSnapshot.capture(backend, modelStore.manifest(), engine, mode, modelStore::sourceFor)
            if (backend == modelStore.modelBackend()) return snapshot
        }
        error(t(context, "模型来源正在切换，请稍后再试", "The model source is changing. Try again shortly."))
    }

    /** Resolve all roles at each start: optional downloads and backend
     * changes must take effect without restarting the IME service. */
    private fun ensureRecognizer(trace: AsrDiagnostics): Boolean {
        val selected = selectedModels()
        trace.selected = selected.engine
        trace.mode = selected.mode
        trace.stage = Stage.MODEL_LOAD
        if (chainReady() && loadedModels == selected) {
            trace.actual = loadedEngine
            return true
        }
        // onLoading 只在真要加载时推（缓存命中的热启动不推）——例行
        // 等待 ~100ms 就转聆听，推 loading 只会让浮层「闪一下」（用户
        // 实测）。startVoice 侧同口径（isWarm 时跳过 loading 态推送）。
        listener.onLoading()
        releaseRecognizerChain()
        val started = SystemClock.elapsedRealtime()
        val engine = selected.effectiveEngine()
        if (engine != selected.engine) {
            Diagnostics.log("asr", "stage=MODEL_LOAD code=MODEL_MISSING fallback=default")
            Log.w(TAG, "engine ${selected.engine.value} models missing; using ${engine.value}")
        }
        // Set when this is the first load failure the user hears about.
        var announceFailure = false
        val loaded = try {
            // The XASR set is all or nothing: without the roles its mode
            // needs, the chain would be a different engine, so a set that
            // fails to load falls back to DEFAULT.
            if (engine == AsrEngineKind.TINYASR) {
                val role = selected.roles.singleOrNull()
                val source = role?.source ?: throw Failure(Code.MODEL_MISSING, t(context,
                    "请先下载所选语言的 TinyASR 模型", "Download the selected TinyASR language pack first"))
                tiny = TinyAsr(context, source.pathFor(role.files.single().path), checkNotNull(selected.language))
                engine
            } else if (engine == AsrEngineKind.XASR) {
                val xasrFailure = loadXasrChain(selected)
                if (xasrFailure == null) {
                    AsrEngineKind.XASR
                } else {
                    releaseRecognizerChain()
                    Diagnostics.log("asr", "stage=MODEL_LOAD code=XASR_LOAD_FAILED fallback=default")
                    Log.w(TAG, "engine xasr failed to load ($xasrFailure); using default")
                    // Recorded before DEFAULT loads: the settings page must
                    // not call XASR in effect even where DEFAULT cannot load.
                    announceFailure = preferences.getString(AsrSettings.KEY_ENGINE_LOAD_FAILURE, null).isNullOrEmpty()
                    preferences.edit().putString(AsrSettings.KEY_ENGINE_LOAD_FAILURE, xasrFailure).apply()
                    try {
                        loadDefaultChain(selected)
                    } catch (fallback: Throwable) {
                        throw IllegalStateException(t(context,
                            "X-ASR 引擎的语音模型加载失败，标准引擎的语音模型也不可用",
                            "The X-ASR engine's speech models failed to load; the standard engine's speech models are unavailable too",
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
        if (loaded == AsrEngineKind.XASR) {
            preferences.edit().remove(AsrSettings.KEY_ENGINE_LOAD_FAILURE).apply()
        }
        // The user chose this set to compare it: say so now rather than let
        // them compare the default engine by mistake. The settings page keeps
        // explaining the fallback for the recordings after this one.
        trace.actual = loaded
        if (announceFailure) {
            throw Failure(Code.XASR_FALLBACK, t(context,
                "X-ASR 引擎的语音模型加载失败，已改用标准引擎",
                "The X-ASR engine's speech models failed to load; the standard engine is in use",
            ))
        }
        return true
    }

    /** The shipped chain, loading only the roles [selected.mode] needs:
     *  streaming Zipformer preview (hotwords) and the Paraformer final pass
     *  for two-pass; a single model for the streaming-only / final-only modes. */
    private fun loadDefaultChain(selected: AsrModelSnapshot) {
        if (selected.mode.usesStreaming) {
            val source = selected.sourceFor("asr-streaming")
            if (source == null) {
                throw Failure(Code.MODEL_MISSING, t(context,
                    "语音模型未安装：请在 设置 → 语音识别 中下载或切换模型来源",
                    "Speech model is not installed. Download it or change its source in Settings → Speech recognition.",
                ))
            }
            recognizer = OnlineRecognizer(
                modelAssetManager(context, source),
                streamingRecognizerConfig(source, AsrHotwords.vocabPath(context, source)),
            )
        }
        if (selected.mode.usesFinal) {
            val source = selected.sourceFor("asr-final")
            if (selected.mode == AsrRecognitionMode.FINAL_ONLY) {
                if (source == null) throw Failure(Code.MODEL_MISSING, t(context,
                    "整句识别模型未安装，请先在语音识别设置中下载",
                    "Download the sentence recognition model in Speech recognition settings first.",
                ))
                finalPassRecognizer = FinalPassRecognizer(context, modelStore, source)
                if (finalPassRecognizer?.isReady != true) throw Failure(Code.MODEL_NOT_READY, "整句识别模型未就绪")
            } else {
                finalPassRecognizer = source?.let {
                    runCatching { FinalPassRecognizer(context, modelStore, it) }
                        .onFailure { Log.w(TAG, "Final-pass model unavailable; using streaming result", it) }.getOrNull()
                }
            }
            postProcessor = TranscriptPostProcessor(context, modelStore, selected.sourceFor("punctuation"))
        } else {
            postProcessor = TranscriptPostProcessor(context, modelStore, null)
        }
    }

    /** The XASR set (issue #124): streaming X-ASR Zipformer2 preview and the
     *  offline X-ASR finalizer, loaded per [AsrModelSnapshot.mode]. Null when
     *  the chain is up, else why it is not - the caller then runs DEFAULT.
     *  Every native handle is stored in its member as soon as it exists.
     *  The distributed non-punct models use the shared punctuation model. */
    private fun loadXasrChain(selected: AsrModelSnapshot): String? {
        // Resolve the immutable snapshot before starting independent native
        // constructors. Each job owns a different field; failure cleanup and
        // fallback wait for every job to finish (including stop/release).
        val streamingSource = selected.sourceFor(AsrEngineKind.XASR.streamingRole)
        val finalSource = selected.sourceFor(AsrEngineKind.XASR.finalRole)
        if (selected.mode.usesStreaming && streamingSource == null) return "streaming model missing"
        if (selected.mode.usesFinal && finalSource == null) return "final model missing"
        val jobs = mutableListOf<() -> Unit>()
        fun job(label: String, block: () -> Unit) {
            jobs += {
                val started = SystemClock.elapsedRealtime()
                try { block() }
                finally { Log.i(TAG, "Model part $label finished in ${SystemClock.elapsedRealtime() - started} ms") }
            }
        }
        if (selected.mode.usesStreaming) {
            job("streaming") {
                val source = checkNotNull(streamingSource)
                recognizer = runCatching {
                    OnlineRecognizer(modelAssetManager(context, source), xasrStreamingConfig(source, AsrHotwords.xasrVocabPath(context, source)))
                }.onFailure { Log.w(TAG, "X-ASR streaming unavailable", it) }
                    .getOrElse { throw IllegalStateException("X-ASR streaming failed to load", it) }
            }
        }
        if (selected.mode.usesFinal) {
            job("final") {
                finalPassRecognizer = runCatching {
                    FinalPassRecognizer(context, modelStore, checkNotNull(finalSource), AsrEngineKind.XASR)
                }.onFailure { Log.w(TAG, "X-ASR offline unavailable", it) }
                    .getOrElse { throw IllegalStateException("X-ASR offline failed to load", it) }
            }
        }
        postProcessor = TranscriptPostProcessor(context, modelStore, null)
        return runCatching { runAsrModelLoads(jobs) }.exceptionOrNull()?.let {
            it.message ?: "X-ASR models failed to load"
        }
    }

    /** Capture keeps its own bounded queue. VAD runs on the consumer so slow inference
     * cannot block AudioRecord. Drain partial frames on Stop, never on Cancel. */
    private fun speechChunks(queue: AsrAudioQueue, vad: SileroVad?): () -> ShortArray? {
        if (vad == null) return queue::take
        val gate = SpeechGate(vad::probability)
        val ready = java.util.ArrayDeque<ShortArray>()
        return {
            while (ready.isEmpty() && !cancelRequested.get() && !released.get()) {
                val raw = queue.take()
                if (raw == null) {
                    gate.finish { ready.addLast(it) }
                    break
                }
                gate.append(raw) { ready.addLast(it) }
            }
            ready.pollFirst()
        }
    }

    private fun recordTiny(trace: AsrDiagnostics) {
        val recognizer = checkNotNull(tiny)
        val strip = preferences.getBoolean(AsrSettings.KEY_STRIP_FINAL_PERIOD, true)
        check(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED) { "请先在 Feelime 设置页授予麦克风权限" }
        trace.stage = Stage.MIC_START
        val activeRecorder = startRecorder()
        val queue = AsrAudioQueue(MAX_PENDING_CHUNKS)
        audioQueue = queue
        var captureThread: Thread? = null
        try {
            running.set(true)
            if (stopRequested.get() || cancelRequested.get()) { running.set(false); return }
            trace.stage = Stage.AUDIO_INPUT
            captureThread = startCapture(activeRecorder, queue)
            noteRecordingEngine()
            trace.listening = true
            listener.onListening()
            fun cancelled() = released.get() || cancelRequested.get()
            fun emitFinal(text: String) {
                val result = if (strip && !text.endsWith("...")) EnglishTextNormalizer.stripTrailingPeriod(text) else text
                if (result.isNotBlank() && !cancelled()) {
                    trace.producedFinal = true
                    listener.onFinal(result)
                }
            }
            if (loadedModels?.mode == AsrRecognitionMode.FINAL_ONLY) {
                trace.stage = Stage.FINAL_DECODE
                recognizer.recordFinal(queue::take, ::cancelled, ::emitFinal)
            } else {
                trace.stage = Stage.STREAM_DECODE
                recognizer.record(queue::take, ::cancelled) { text, final ->
                    if (final) emitFinal(text) else listener.onPartial(text)
                }
            }
            if (!cancelRequested.get() && !released.get()) listener.onPartial("")
        } finally {
            running.set(false)
            queue.cancel()
            runCatching { activeRecorder.stop() }
            captureThread?.join()
            audioQueue = null
            releaseRecorder()
            listener.onLevel(0f)
        }
    }

    private fun recordLoop(vad: SileroVad?, trace: AsrDiagnostics) {
        trace.stage = Stage.HOTWORDS
        check(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        ) { "请先在 Feelime 设置页授予麦克风权限" }

        // Hotword tokens must come from the same source as the loaded
        // recognizer, even if the settings page changes during this recording.
        val source = checkNotNull(loadedModels?.sourceFor(loadedEngine.streamingRole)) { "语音模型未安装" }
        val hotwords = when (loadedEngine) {
            AsrEngineKind.TINYASR -> error("TinyASR owns its streaming pass")
            AsrEngineKind.DEFAULT -> AsrHotwords.encode(context, source)
            AsrEngineKind.XASR -> AsrHotwords.encodeXasr(context, source)
        }
        // Snapshot once per recording: the stream protocol string and the
        // plain phrase list for final-pass preservation both come from the
        // same parse, so settings edits mid-recording cannot desync them.

        trace.stage = Stage.MIC_START
        val activeRecorder = startRecorder()
        // Raw phrases are encoded once by the configured native tokenizer.
        trace.stage = Stage.STREAM_DECODE
        val stream = checkNotNull(recognizer).createStream(hotwords.streamText)
        val queue = AsrAudioQueue(MAX_PENDING_CHUNKS)
        audioQueue = queue
        val nextSpeech = speechChunks(queue, vad)
        var captureThread: Thread? = null
        var rawPartial = ""
        var currentPartial = ""
        var previousRawPartial: String? = null
        var previousDisplayedPartial = ""
        var previousFinal = ""
        val compactLetters = AsrSettings.compactSingleLetters(context)
        var chunks = 0
        var lastAudioLogMs = 0L
        val utterance = FloatSampleBuffer(MAX_UTTERANCE_SAMPLES)
        fun emitFinal(text: String) {
            if (text.isBlank()) return
            // Keep the stored segment unprefixed: each partial/final callback
            // is derived from the recognizer's current raw segment, so a
            // correction cannot accumulate another separator.
            trace.producedFinal = true
            listener.onFinal(AsrSegmentSpacing.forNext(previousFinal, text, compactLetters))
            previousFinal = text
        }
        try {
            running.set(true)
            if (stopRequested.get() || cancelRequested.get()) {
                running.set(false)
                return
            }
            // Decode and final-pass work can exceed the recorder's small
            // hardware buffer. Keep reading independently, then drain every
            // captured block on Stop before producing the final transcript.
            trace.stage = Stage.AUDIO_INPUT
            captureThread = startCapture(activeRecorder, queue)
            noteRecordingEngine()
            trace.listening = true
            listener.onListening()

            while (!released.get() && !cancelRequested.get()) {
                trace.stage = Stage.AUDIO_INPUT
                val pcm = nextSpeech() ?: break
                // The gate emits zero padding for endpoint clocks. After reset there
                // is no utterance left to flush, so never start another one on padding.
                if (utterance.size == 0 && pcm.all { it == 0.toShort() }) continue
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
                trace.stage = Stage.STREAM_DECODE
                stream.acceptWaveform(samples, SAMPLE_RATE)
                decodeReady(stream)
                chunks += 1
                rawPartial = checkNotNull(recognizer).getResult(stream).text.trim()
                if (rawPartial != previousRawPartial) {
                    currentPartial = if (loadedEngine == AsrEngineKind.XASR) cyimeCleanModelText(rawPartial, keepMarks = true)
                        else checkNotNull(postProcessor).partial(rawPartial)
                    previousRawPartial = rawPartial
                }
                val displayed = AsrSegmentSpacing.forNext(previousFinal, currentPartial, compactLetters)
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
                    trace.stage = Stage.FINAL_DECODE
                    val refined = refine(endpointSamples, rawPartial, hotwords)
                    trace.stage = Stage.POST_PROCESS
                    val finalText = checkNotNull(postProcessor).final(
                        refined,
                        punctuated = loadedEngine.intrinsicPunctuation,
                        keepCase = loadedEngine.intrinsicPunctuation,
                    )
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
            if (utterance.size == 0) {
                listener.onPartial("")
                return
            }
            // The 960 ms model still has right-context audio buffered at Stop.
            if (loadedEngine == AsrEngineKind.XASR) stream.acceptWaveform(FloatArray(SAMPLE_RATE), SAMPLE_RATE)
            trace.stage = Stage.STREAM_DECODE
            stream.inputFinished()
            decodeReady(stream)
            val tail = checkNotNull(recognizer).getResult(stream).text.trim()
            val streamTail = tail.ifBlank { rawPartial }
            trace.stage = Stage.FINAL_DECODE
            val refined = refine(utterance.takeAndClear(), streamTail, hotwords)
            trace.stage = Stage.POST_PROCESS
            val finalText = checkNotNull(postProcessor).final(
                refined,
                punctuated = loadedEngine.intrinsicPunctuation,
                keepCase = loadedEngine.intrinsicPunctuation,
            )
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

    /** Runs the offline finalizer on [samples]; null when there is no final
     *  model or the decode failed. X-ASR's raw output is cleaned the CyIME
     *  way (token spacing between CJK removed, marks kept); the DEFAULT
     *  Paraformer text is returned as-is for the hotword-preserving choice. */
    private fun runFinalPass(samples: FloatArray, hotwords: String = "", required: Boolean = false): String? {
        if (samples.isEmpty()) return ""
        val finalPass = finalPassRecognizer
        if (required && finalPass?.isReady != true) throw Failure(Code.MODEL_NOT_READY, "整句识别模型未就绪，请重新下载")
        if (finalPass == null) return null
        val result = runCatching { finalPass.recognize(samples, hotwords) }
            .onSuccess { result ->
                val audioMs = samples.size * 1_000L / SAMPLE_RATE
                Log.i(TAG, "final-pass audioMs=$audioMs elapsedMs=${result.elapsedMs}")
                transcriptLog(result.text.length) { "final-pass text=[${result.text}]" }
            }
            .onFailure {
                if (required) throw IllegalStateException(t(context, "整句识别失败，请重试", "Sentence recognition failed. Try again."), it)
                Diagnostics.log("asr", "stage=FINAL_DECODE code=DECODE_FAILED fallback=streaming")
                Log.w(TAG, "Final-pass recognition failed; using streaming result", it)
            }
            .getOrNull()
            ?: return null
        return if (loadedEngine == AsrEngineKind.XASR) cyimeCleanModelText(result.text, keepMarks = true)
            else result.text
    }

    private fun refine(samples: FloatArray, streamingText: String, hotwords: AsrHotwords.EncodedHotwords): String {
        if (samples.size < MIN_FINAL_PASS_SAMPLES) return streamingText
        val context = if (loadedEngine == AsrEngineKind.XASR) hotwords.streamText else ""
        val final = runFinalPass(samples, context) ?: return streamingText
        // X-ASR's offline decoder received the same context and may reject a
        // false streaming match (e.g. a name heard inside spoken digits).
        return AsrHotwords.selectFinalText(streamingText, final, hotwords.phrases,
            finalHasHotwords = loadedEngine == AsrEngineKind.XASR)
    }

    /** One recording's 16 kHz mono recorder. ColorOS applies a privacy/voice
     *  processing path to VOICE_RECOGNITION when the recorder belongs to an
     *  IME: the level still moves, but the recognizer receives unusable PCM.
     *  MIC gives the same raw 16 kHz samples as the working model self-test
     *  and standalone benchmark. The optional communication route is only
     *  usable after its echo canceler attaches and recording actually starts. */
    private fun startRecorder(): AudioRecord {
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        check(minBytes > 0) { "设备不支持 16 kHz 单声道录音" }
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        fun startForSource(source: Int, withEchoCancellation: Boolean): AudioRecord {
            val active = AudioRecord.Builder()
                .setAudioSource(source)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBytes * 2, CHUNK_SAMPLES * 4))
                .build()
            recorder = active
            try {
                check(active.state == AudioRecord.STATE_INITIALIZED) { "录音初始化失败" }
                if (withEchoCancellation) attachAudioEffects(active.audioSessionId)
                active.startRecording()
                check(active.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "麦克风启动失败" }
                if (withEchoCancellation && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    check(active.activeRecordingConfiguration?.isClientSilenced != true) {
                        "Communication recording silenced by Android"
                    }
                }
                Log.i(TAG, "Recording started (source=$source, AEC=$withEchoCancellation)")
                return active
            } catch (error: Exception) {
                releaseRecorder()
                throw error
            }
        }

        if (AsrSettings.echoCancellation(context)) {
            try {
                return startForSource(resolveAsrAudioSource(true), withEchoCancellation = true)
            } catch (error: Exception) {
                Log.w(TAG, "Communication capture unavailable; using MIC", error)
            }
        }
        return startForSource(resolveAsrAudioSource(false), withEchoCancellation = false)
    }

    private fun attachAudioEffects(audioSessionId: Int) {
        val effect = checkNotNull(AcousticEchoCanceler.create(audioSessionId)) { "System AEC unavailable" }
        echoCanceler = effect
        check(effect.enabled || effect.setEnabled(true) == AudioEffect.SUCCESS && effect.enabled) {
            "System AEC could not be enabled"
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(audioSessionId)
                noiseSuppressor?.setEnabled(true)
            }
        }.onFailure { Log.w(TAG, "NoiseSuppressor unavailable", it) }
    }

    private fun releaseAudioEffects() {
        echoCanceler?.let { runCatching { it.release() } }
        echoCanceler = null
        noiseSuppressor?.let { runCatching { it.release() } }
        noiseSuppressor = null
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
                        throw Failure(Code.MIC_READ_FAILED,
                            t(context, "麦克风读取失败，请重试", "Microphone read failed. Try again."))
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
                        throw Failure(Code.AUDIO_QUEUE_FULL, t(context,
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

    /** Final-only recordings use bounded utterances. Capture keeps running
     * while a completed utterance is decoded; Stop drains the tail. */
    private fun recordFinalOnlyLoop(vad: SileroVad?, trace: AsrDiagnostics) {
        trace.stage = Stage.HOTWORDS
        check(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED) { "请先在 Feelime 设置页授予麦克风权限" }
        val activePostProcessor = checkNotNull(postProcessor)
        val source = checkNotNull(loadedModels?.sourceFor(loadedEngine.finalRole)) { "整句识别模型未安装" }
        val hotwords = if (loadedEngine == AsrEngineKind.XASR)
            AsrHotwords.encodeXasr(context, source, final = true).streamText else ""
        trace.stage = Stage.MIC_START
        val activeRecorder = startRecorder()
        val queue = AsrAudioQueue(MAX_PENDING_CHUNKS)
        audioQueue = queue
        val nextSpeech = speechChunks(queue, vad)
        var captureThread: Thread? = null
        val utterances = AsrFinalOnlyBuffer(SAMPLE_RATE)
        var previousFinal = ""
        val compactLetters = AsrSettings.compactSingleLetters(context)
        fun emit(samples: FloatArray) {
            if (released.get() || cancelRequested.get() || samples.all { it == 0f }) return
            trace.stage = Stage.FINAL_DECODE
            val raw = checkNotNull(runFinalPass(samples, hotwords, required = true))
            trace.stage = Stage.POST_PROCESS
            val text = activePostProcessor.final(raw,
                punctuated = loadedEngine.intrinsicPunctuation, keepCase = loadedEngine.intrinsicPunctuation)
            if (text.isNotBlank() && !released.get() && !cancelRequested.get()) {
                trace.producedFinal = true
                listener.onFinal(AsrSegmentSpacing.forNext(previousFinal, text, compactLetters))
                previousFinal = text
            }
        }
        try {
            running.set(true)
            if (stopRequested.get() || cancelRequested.get()) { running.set(false); return }
            trace.stage = Stage.AUDIO_INPUT
            captureThread = startCapture(activeRecorder, queue)
            noteRecordingEngine()
            trace.listening = true
            listener.onListening()
            while (!released.get() && !cancelRequested.get()) {
                trace.stage = Stage.AUDIO_INPUT
                val pcm = nextSpeech() ?: break
                for (segment in utterances.append(FloatArray(pcm.size) { pcm[it] / 32768.0f })) emit(segment)
            }
            if (released.get() || cancelRequested.get()) return
            emit(utterances.takeAndClear())
            Log.i(TAG, "stopped")
            listener.onPartial("")
        } finally {
            running.set(false)
            queue.cancel()
            runCatching { activeRecorder.stop() }
            captureThread?.join()
            audioQueue = null
            releaseRecorder()
            listener.onLevel(0f)
        }
    }

    private fun releaseRecorder() {
        releaseAudioEffects()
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
    }
}
