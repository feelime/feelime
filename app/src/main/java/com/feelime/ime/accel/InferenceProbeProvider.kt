package com.feelime.ime.accel

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Runs ONNX Runtime backend probes in an isolated `:inferenceProbe` process so a driver
 * SIGSEGV / GPU hang / DSP fault cannot bring down the live keyboard or settings process.
 */
class InferenceProbeProvider : ContentProvider() {
    override fun onCreate() = true

    @Synchronized
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        require(method == METHOD_PROBE) { "Unsupported probe method: $method" }
        val app = checkNotNull(context).applicationContext
        val backend = AccelBackend.fromWire(arg)
            ?: return resultBundle(AccelBackend.CPU, ProbeStatus.ERROR, reason = "unknown_backend")
        val ref = extras?.getFloatArray(EXTRA_REFERENCE_OUTPUT)
        return runProbe(app, backend, ref)
    }

    private fun runProbe(context: Context, backend: AccelBackend, reference: FloatArray?): Bundle {
        val available = runCatching { OrtEnvironment.getAvailableProviders() }.getOrElse {
            return resultBundle(backend, ProbeStatus.ERROR, reason = "ort_init: ${it.message}")
        }
        return when (backend) {
            AccelBackend.CPU -> runCpu(context)
            AccelBackend.GPU -> runWebGpu(context, available, reference)
            AccelBackend.NPU -> runQnnNpu(context, available, reference)
        }
    }

    private fun useRealM1(context: Context): Boolean =
        com.feelime.ime.engine.ContextRerankStore.isInstalled(context) &&
            com.feelime.ime.engine.ContextRerankStore.isGpuModelInstalled(context)

    private fun runCpu(context: Context): Bundle {
        val realM1 = useRealM1(context)
        val modelBytes = if (realM1) {
            runCatching { com.feelime.ime.engine.ContextRerankStore.readCpuModel(context) }.getOrNull()
        } else {
            loadAsset(context, PROBE_INT8_ASSET)
        } ?: return resultBundle(AccelBackend.CPU, ProbeStatus.ERROR, reason = "missing_probe_int8")
        return executeAndMeasure(
            backend = AccelBackend.CPU,
            modelBytes = modelBytes,
            realM1 = realM1,
            reference = null,
            configure = { opts ->
                opts.setIntraOpNumThreads(DEFAULT_CPU_THREADS)
                opts.addConfigEntry("session.intra_op.allow_spinning", "0")
                opts.setInterOpNumThreads(1)
            },
        )
    }

    private fun runWebGpu(
        context: Context,
        available: Set<OrtProvider>,
        reference: FloatArray?,
    ): Bundle {
        if (OrtProvider.WEBGPU !in available) {
            return resultBundle(AccelBackend.GPU, ProbeStatus.UNSUPPORTED, reason = "webgpu_ep_unavailable")
        }
        val realM1 = useRealM1(context)
        val modelBytes = if (realM1) {
            runCatching { com.feelime.ime.engine.ContextRerankStore.readGpuModel(context) }.getOrNull()
        } else {
            loadAsset(context, PROBE_FP16_ASSET)
        } ?: return resultBundle(AccelBackend.GPU, ProbeStatus.ERROR, reason = "missing_probe_fp16")
        return executeAndMeasure(
            backend = AccelBackend.GPU,
            modelBytes = modelBytes,
            realM1 = realM1,
            reference = reference,
            configure = { opts ->
                opts.setIntraOpNumThreads(DEFAULT_CPU_THREADS)
                opts.setInterOpNumThreads(1)
                opts.addWebGPU(emptyMap())
            },
        )
    }

    private fun runQnnNpu(
        context: Context,
        available: Set<OrtProvider>,
        reference: FloatArray?,
    ): Bundle {
        if (!isQualcommDevice()) {
            return resultBundle(AccelBackend.NPU, ProbeStatus.UNSUPPORTED, reason = "non_qualcomm_soc")
        }
        if (OrtProvider.QNN !in available) {
            return resultBundle(AccelBackend.NPU, ProbeStatus.MISSING_RUNTIME, reason = "qnn_ep_not_bundled")
        }
        val qnnLib = findQnnHtpLibrary(context)
            ?: return resultBundle(AccelBackend.NPU, ProbeStatus.MISSING_RUNTIME, reason = "qnn_runtime_not_installed")
        val realM1 = useRealM1(context)
        val modelBytes = if (realM1) {
            runCatching { com.feelime.ime.engine.ContextRerankStore.readGpuModel(context) }.getOrNull()
        } else {
            loadAsset(context, PROBE_FP16_ASSET)
        } ?: return resultBundle(AccelBackend.NPU, ProbeStatus.ERROR, reason = "missing_probe_fp16")
        return executeAndMeasure(
            backend = AccelBackend.NPU,
            modelBytes = modelBytes,
            realM1 = realM1,
            reference = reference,
            configure = { opts ->
                opts.setIntraOpNumThreads(DEFAULT_CPU_THREADS)
                opts.setInterOpNumThreads(1)
                opts.addQnn(
                    mapOf(
                        "backend_path" to qnnLib.absolutePath,
                        "htp_performance_mode" to "burst",
                        "enable_htp_fp16_precision" to "1",
                    ),
                )
            },
        )
    }

    private fun executeAndMeasure(
        backend: AccelBackend,
        modelBytes: ByteArray,
        realM1: Boolean,
        reference: FloatArray?,
        configure: (OrtSession.SessionOptions) -> Unit,
    ): Bundle {
        val env = OrtEnvironment.getEnvironment()
        val tLoad0 = SystemClock.elapsedRealtimeNanos()
        val session = try {
            OrtSession.SessionOptions().use { opts ->
                configure(opts)
                env.createSession(modelBytes, opts)
            }
        } catch (t: Throwable) {
            return resultBundle(
                backend = backend,
                status = ProbeStatus.UNSUPPORTED,
                reason = (t.message ?: t.javaClass.simpleName).take(120),
            )
        }
        val loadMs = (SystemClock.elapsedRealtimeNanos() - tLoad0) / 1e6

        val batch = if (realM1) M1_PROBE_BATCH else PROBE_BATCH
        val seq = PROBE_SEQ
        val ids = LongArray(batch * seq) { i ->
            if (realM1) {
                val col = i % seq
                when (col) {
                    0 -> 101L
                    seq - 1 -> 102L
                    else -> (1000 + ((i * 37 + 13) % 4000)).toLong()
                }
            } else {
                ((i * 7 + 3) % PROBE_VOCAB).toLong()
            }
        }
        val mask = FloatArray(batch * seq) { 1.0f }
        val candMask = if (realM1) FloatArray(batch * seq) { i -> if (i % seq in 4..10) 1.0f else 0.0f } else null
        val prior = if (realM1) FloatArray(batch * 2) { i -> if (i % 2 == 0) -(i / 2) * 0.1f else 0.0f } else null
        val measureIters = if (realM1) M1_MEASURE_ITERS else MEASURE_ITERS

        val tensors = mutableListOf<OnnxTensor>()
        try {
            session.use { s ->
                val shape2d = longArrayOf(batch.toLong(), seq.toLong())
                val idsT = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape2d).also { tensors += it }
                val maskT = OnnxTensor.createTensor(env, FloatBuffer.wrap(mask), shape2d).also { tensors += it }
                val inputs = LinkedHashMap<String, OnnxTensor>(4)
                inputs["input_ids"] = idsT
                inputs["attention_mask"] = maskT
                if (realM1 && candMask != null && prior != null) {
                    inputs["cand_mask"] = OnnxTensor.createTensor(env, FloatBuffer.wrap(candMask), shape2d).also { tensors += it }
                    inputs["prior_feats"] = OnnxTensor.createTensor(env, FloatBuffer.wrap(prior), longArrayOf(batch.toLong(), 2L)).also { tensors += it }
                }

                var firstRunMs = 0.0
                for (w in 0 until WARMUP_ITERS) {
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    s.run(inputs).use { }
                    val dt = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
                    if (w == 0) firstRunMs = dt
                }

                val times = DoubleArray(measureIters)
                var captured: FloatArray? = null
                for (it in 0 until measureIters) {
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    s.run(inputs).use { res ->
                        if (it == 0) {
                            val buf = (res[0] as OnnxTensor).floatBuffer
                            captured = FloatArray(buf.remaining()).also { arr -> buf.get(arr) }
                        }
                    }
                    times[it] = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
                }

                val output = captured
                    ?: return resultBundle(backend, ProbeStatus.ERROR, reason = "empty_output")
                if (!output.all(Float::isFinite)) {
                    return resultBundle(
                        backend = backend,
                        status = ProbeStatus.ACCURACY_FAIL,
                        loadMs = loadMs,
                        firstRunMs = firstRunMs,
                        reason = "non_finite_output",
                    )
                }

                times.sort()
                val p50 = times[times.size / 2]
                val p95 = times[((times.size - 1) * 95) / 100]

                var cosSim = 1.0
                var maxErr = 0.0
                if (reference != null) {
                    val (c, e) = AccelDecision.accuracyMetrics(reference, output)
                    cosSim = c
                    maxErr = e
                    if (cosSim < AccelDecision.MIN_COSINE_SIMILARITY) {
                        return resultBundle(
                            backend = backend,
                            status = ProbeStatus.ACCURACY_FAIL,
                            p50Ms = p50,
                            p95Ms = p95,
                            loadMs = loadMs,
                            firstRunMs = firstRunMs,
                            cosSim = cosSim,
                            maxErr = maxErr,
                            reason = "low_cosine_similarity",
                        )
                    }
                }

                return resultBundle(
                    backend = backend,
                    status = ProbeStatus.OK,
                    p50Ms = p50,
                    p95Ms = p95,
                    loadMs = loadMs,
                    firstRunMs = firstRunMs,
                    cosSim = cosSim,
                    maxErr = maxErr,
                    output = if (backend == AccelBackend.CPU) output else null,
                )
            }
        } catch (t: Throwable) {
            return resultBundle(
                backend = backend,
                status = ProbeStatus.ERROR,
                loadMs = loadMs,
                reason = (t.message ?: t.javaClass.simpleName).take(120),
            )
        } finally {
            tensors.forEach { runCatching { it.close() } }
        }
    }

    private fun loadAsset(context: Context, path: String): ByteArray? =
        runCatching { context.assets.open(path).use { it.readBytes() } }.getOrNull()

    private fun isQualcommDevice(): Boolean {
        val hw = Build.HARDWARE.lowercase()
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MANUFACTURER.lowercase() else ""
        return "qcom" in hw || "qualcomm" in soc || "snapdragon" in soc
    }

    private fun findQnnHtpLibrary(context: Context): File? {
        val candidates = listOf(
            File(context.filesDir, "models/qnn-runtime/libQnnHtp.so"),
            File(context.noBackupFilesDir, "qnn-runtime/libQnnHtp.so"),
        )
        return candidates.firstOrNull { it.isFile && it.canRead() }
    }

    private fun resultBundle(
        backend: AccelBackend,
        status: ProbeStatus,
        p50Ms: Double = 0.0,
        p95Ms: Double = 0.0,
        loadMs: Double = 0.0,
        firstRunMs: Double = 0.0,
        cosSim: Double = 0.0,
        maxErr: Double = 0.0,
        reason: String = "",
        output: FloatArray? = null,
    ): Bundle = Bundle().apply {
        putString(KEY_BACKEND, backend.wire)
        putString(KEY_STATUS, status.wire)
        putDouble(KEY_P50_MS, p50Ms)
        putDouble(KEY_P95_MS, p95Ms)
        putDouble(KEY_LOAD_MS, loadMs)
        putDouble(KEY_FIRST_RUN_MS, firstRunMs)
        putDouble(KEY_COS_SIM, cosSim)
        putDouble(KEY_MAX_ERR, maxErr)
        putString(KEY_REASON, reason)
        if (output != null) putFloatArray(KEY_OUTPUT, output)
    }

    companion object {
        const val METHOD_PROBE = "probe"
        const val EXTRA_REFERENCE_OUTPUT = "ref_output"
        const val KEY_BACKEND = "backend"
        const val KEY_STATUS = "status"
        const val KEY_P50_MS = "p50_ms"
        const val KEY_P95_MS = "p95_ms"
        const val KEY_LOAD_MS = "load_ms"
        const val KEY_FIRST_RUN_MS = "first_run_ms"
        const val KEY_COS_SIM = "cos_sim"
        const val KEY_MAX_ERR = "max_err"
        const val KEY_REASON = "reason"
        const val KEY_OUTPUT = "output"

        const val PROBE_INT8_ASSET = "accel/probe_int8.onnx"
        const val PROBE_FP16_ASSET = "accel/probe_fp16.onnx"
        const val PROBE_SOURCE_BUILTIN = "builtin_transformer_24x32"
        const val PROBE_SOURCE_M1 = "m1_v0.4.1_12x32"
        const val PROBE_BATCH = 24
        const val M1_PROBE_BATCH = 12
        const val PROBE_SEQ = 32
        const val PROBE_VOCAB = 64
        const val DEFAULT_CPU_THREADS = 3
        const val WARMUP_ITERS = 3
        const val MEASURE_ITERS = 12
        const val M1_MEASURE_ITERS = 8
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
