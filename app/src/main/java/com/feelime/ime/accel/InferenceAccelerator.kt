package com.feelime.ime.accel

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.Bundle
import android.os.DeadObjectException
import android.os.RemoteException
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Main-process entry point for adaptive NPU / GPU / CPU inference selection and verification.
 */
internal object InferenceAccelerator {
    private const val TAG = "FeelimeAccel"
    private val benchmarkRunning = AtomicBoolean(false)

    // One owner per process. Only its first initialization can recover a previous crash.
    private var owner: InferenceAccelStore? = null

    @Synchronized
    private fun storeFor(context: Context): InferenceAccelStore =
        owner ?: InferenceAccelStore(context).also { owner = it }

    fun state(context: Context): AccelState = storeFor(context).readState()

    fun setMode(context: Context, mode: AccelMode): AccelState {
        val store = storeFor(context)
        store.setMode(mode)
        return store.readState()
    }

    fun resetBlacklist(context: Context): AccelState {
        val store = storeFor(context)
        store.resetBlacklist()
        return store.readState()
    }

    fun isBenchmarkRunning(): Boolean = benchmarkRunning.get()

    /**
     * Probe CPU -> GPU -> NPU sequentially inside the isolated `:inferenceProbe` process.
     * Any native crash kills only the child process and automatically blacklists that backend.
     */
    fun runBenchmark(context: Context): AccelState {
        val app = context.applicationContext
        val store = storeFor(app)
        if (!benchmarkRunning.compareAndSet(false, true)) {
            return store.readState()
        }
        try {
            val now = System.currentTimeMillis()
            val results = mutableListOf<BackendBenchmark>()
            var cpuReference: FloatArray? = null

            for (backend in listOf(AccelBackend.CPU, AccelBackend.GPU, AccelBackend.NPU)) {
                val (bench, output) = probeSingleInChild(app, store, backend, cpuReference, now)
                results += bench
                if (backend == AccelBackend.CPU && bench.status == ProbeStatus.OK) {
                    cpuReference = output
                }
            }

            val probeSource = if (com.feelime.ime.engine.ContextRerankStore.isInstalled(app) &&
                com.feelime.ime.engine.ContextRerankStore.isGpuModelInstalled(app)
            ) {
                InferenceProbeProvider.PROBE_SOURCE_M1
            } else {
                InferenceProbeProvider.PROBE_SOURCE_BUILTIN
            }
            store.saveBenchmarks(results, probeSource, now)
            return store.readState()
        } finally {
            benchmarkRunning.set(false)
        }
    }

    /**
     * Create an ORT session respecting the resolved backend (AUTO / NPU / GPU / CPU),
     * automatically falling back to CPU on runtime errors and blacklisting flaky drivers.
     */
    fun createSession(
        context: Context,
        cpuModel: () -> ByteArray,
        fp16Model: (() -> ByteArray)? = null,
        threads: Int = InferenceProbeProvider.DEFAULT_CPU_THREADS,
    ): Pair<OrtSession, AccelBackend> {
        val app = context.applicationContext
        val store = storeFor(app)
        val current = store.readState()
        val env = OrtEnvironment.getEnvironment()

        if (current.effectiveBackend == AccelBackend.GPU && fp16Model != null) {
            store.markProbing(AccelBackend.GPU)
            val gpuSession = runCatching {
                OrtSession.SessionOptions().use { opts ->
                    opts.setIntraOpNumThreads(threads)
                    opts.setInterOpNumThreads(1)
                    opts.addWebGPU(emptyMap())
                    env.createSession(fp16Model(), opts)
                }
            }
            store.clearProbing()
            gpuSession.onSuccess { session ->
                store.recordRuntimeSuccess(AccelBackend.GPU)
                return session to AccelBackend.GPU
            }.onFailure { err ->
                Log.w(TAG, "WebGPU session creation failed; falling back to CPU", err)
                store.recordRuntimeFailure(AccelBackend.GPU, err.message ?: err.javaClass.simpleName)
            }
        } else if (current.effectiveBackend == AccelBackend.NPU && fp16Model != null) {
            val qnnLib = listOf(
                File(app.filesDir, "models/qnn-runtime/libQnnHtp.so"),
                File(app.noBackupFilesDir, "qnn-runtime/libQnnHtp.so"),
            ).firstOrNull { it.isFile && it.canRead() }
            if (qnnLib != null) {
                store.markProbing(AccelBackend.NPU)
                val npuSession = runCatching {
                    OrtSession.SessionOptions().use { opts ->
                        opts.setIntraOpNumThreads(threads)
                        opts.setInterOpNumThreads(1)
                        opts.addQnn(
                            mapOf(
                                "backend_path" to qnnLib.absolutePath,
                                "htp_performance_mode" to "burst",
                                "enable_htp_fp16_precision" to "1",
                            ),
                        )
                        env.createSession(fp16Model(), opts)
                    }
                }
                store.clearProbing()
                npuSession.onSuccess { session ->
                    store.recordRuntimeSuccess(AccelBackend.NPU)
                    return session to AccelBackend.NPU
                }.onFailure { err ->
                    Log.w(TAG, "QNN HTP session creation failed; falling back to CPU", err)
                    store.recordRuntimeFailure(AccelBackend.NPU, err.message ?: err.javaClass.simpleName)
                }
            }
        }

        val cpuSession = OrtSession.SessionOptions().use { opts ->
            opts.setIntraOpNumThreads(threads)
            if (threads > 1) opts.addConfigEntry("session.intra_op.allow_spinning", "0")
            opts.setInterOpNumThreads(1)
            env.createSession(cpuModel(), opts)
        }
        return cpuSession to AccelBackend.CPU
    }

    private fun probeSingleInChild(
        context: Context,
        store: InferenceAccelStore,
        backend: AccelBackend,
        reference: FloatArray?,
        testedAt: Long,
    ): Pair<BackendBenchmark, FloatArray?> {
        val authority = "${context.packageName}.inferenceprobe"
        // Child death is reported by Binder. Keep the main process session marker intact.
        try {
            val client = context.contentResolver.acquireUnstableContentProviderClient(authority)
                ?: return BackendBenchmark(
                    backend = backend,
                    status = ProbeStatus.ERROR,
                    reason = "probe_provider_unavailable",
                    testedAt = testedAt,
                ) to null
            client.use { provider ->
                val extras = Bundle().apply {
                    if (reference != null) putFloatArray(InferenceProbeProvider.EXTRA_REFERENCE_OUTPUT, reference)
                }
                val reply = provider.call(InferenceProbeProvider.METHOD_PROBE, backend.wire, extras)
                    ?: return BackendBenchmark(
                        backend = backend,
                        status = ProbeStatus.ERROR,
                        reason = "empty_probe_reply",
                        testedAt = testedAt,
                    ) to null
                val bench = BackendBenchmark(
                    backend = backend,
                    status = ProbeStatus.fromWire(reply.getString(InferenceProbeProvider.KEY_STATUS)),
                    p50Ms = reply.getDouble(InferenceProbeProvider.KEY_P50_MS, 0.0),
                    p95Ms = reply.getDouble(InferenceProbeProvider.KEY_P95_MS, 0.0),
                    loadMs = reply.getDouble(InferenceProbeProvider.KEY_LOAD_MS, 0.0),
                    firstRunMs = reply.getDouble(InferenceProbeProvider.KEY_FIRST_RUN_MS, 0.0),
                    cosSim = reply.getDouble(InferenceProbeProvider.KEY_COS_SIM, 0.0),
                    maxErr = reply.getDouble(InferenceProbeProvider.KEY_MAX_ERR, 0.0),
                    reason = reply.getString(InferenceProbeProvider.KEY_REASON, "").orEmpty(),
                    testedAt = testedAt,
                )
                return bench to reply.getFloatArray(InferenceProbeProvider.KEY_OUTPUT)
            }
        } catch (dead: DeadObjectException) {
            Log.w(TAG, "Isolated probe process crashed for $backend", dead)
            store.blacklistBackend(backend, InferenceAccelStore.REASON_PREVIOUS_CRASH)
            return BackendBenchmark(
                backend = backend,
                status = ProbeStatus.CRASHED,
                reason = InferenceAccelStore.REASON_PREVIOUS_CRASH,
                testedAt = testedAt,
            ) to null
        } catch (remote: RemoteException) {
            Log.w(TAG, "Isolated probe IPC failed for $backend", remote)
            store.blacklistBackend(backend, "probe_ipc_error")
            return BackendBenchmark(
                backend = backend,
                status = ProbeStatus.CRASHED,
                reason = "probe_ipc_error",
                testedAt = testedAt,
            ) to null
        } catch (t: Throwable) {
            Log.w(TAG, "Probe failed for $backend", t)
            return BackendBenchmark(
                backend = backend,
                status = ProbeStatus.ERROR,
                reason = (t.message ?: t.javaClass.simpleName).take(120),
                testedAt = testedAt,
            ) to null
        }
    }
}
