package com.feelime.ime.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.feelime.ime.accel.InferenceAccelerator
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Adaptive contextual neural reranker backed by feelime-ml M1 v0.4.1 (ELECTRA-small RTD)
 * and [InferenceAccelerator] (auto-selecting WebGPU FP16 / QNN NPU / CPU INT8).
 *
 * Non-blocking design:
 * - If the model is not installed or disabled, returns false in O(1) with zero overhead.
 * - Cold model loading runs asynchronously without blocking the first keystroke.
 * - Warm queries publish as soon as inference completes (typically ~29 ms on flagship GPU,
 *   ~70 ms on mid-range GPU) and time out gracefully to the statistical top candidate at 150 ms.
 */
internal class ContextPinyinRanking(context: Context) : PinyinRanking {
    private val appContext = context.applicationContext

    override fun submit(leftContext: String, choices: List<PinyinChoice>, publish: (Int) -> Unit): Boolean {
        if (!ContextRerankStore.isEnabled(appContext) || !ContextRerankStore.isInstalled(appContext)) {
            return false
        }
        val now = SystemClock.uptimeMillis()
        if (now < retryAfter || !busy.compareAndSet(false, true)) return false

        val warm = loaded != null
        val deadline = now + DEADLINE_MS
        var delivered = false // main looper only
        fun finish(best: Int) {
            if (delivered) return
            delivered = true
            publish(if (SystemClock.uptimeMillis() < deadline) best else 0)
        }
        if (warm) main.postAtTime({ finish(0) }, deadline)

        worker.execute {
            var best = 0
            try {
                val model = loaded ?: loadReranker(appContext).also { loaded = it }
                if (warm && SystemClock.uptimeMillis() < deadline) {
                    val result = model.rank(leftContext, choices)
                    if (result != null) {
                        best = result.bestIndex
                        ContextRerankStore.activeBackend = result.backend
                        ContextRerankStore.lastLatencyMs = result.elapsedMs
                    }
                }
            } catch (err: IllegalArgumentException) {
                Log.w(TAG, "Context reranker verification failed", err)
                retryAfter = SystemClock.uptimeMillis() + 60_000
            } catch (err: LinkageError) {
                Log.w(TAG, "Context reranker runtime linkage error", err)
                retryAfter = Long.MAX_VALUE
            } catch (err: OutOfMemoryError) {
                Log.w(TAG, "Context reranker OOM", err)
                retryAfter = Long.MAX_VALUE
            } catch (err: Exception) {
                Log.w(TAG, "Context reranker inference error", err)
                retryAfter = SystemClock.uptimeMillis() + 30_000
            } finally {
                release?.cancel(false)
                release = worker.schedule({
                    val old = loaded
                    loaded = null
                    old?.close()
                }, IDLE_RELEASE_SEC, TimeUnit.SECONDS)
                busy.set(false)
                if (warm) main.post { finish(best) }
            }
        }
        return warm
    }

    companion object {
        private const val TAG = "FeelimeContextM1"
        private const val DEADLINE_MS = 150L
        private const val IDLE_RELEASE_SEC = 60L

        private val main = Handler(Looper.getMainLooper())
        private val busy = AtomicBoolean(false)
        private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
        @Volatile private var retryAfter = 0L
        @Volatile private var loaded: ContextReranker? = null
        private var release: ScheduledFuture<*>? = null

        /** Drops any cached ORT session so backend or model changes apply on the next query. */
        fun invalidate() {
            retryAfter = 0L
            worker.execute {
                release?.cancel(false)
                release = null
                val old = loaded
                loaded = null
                old?.close()
                ContextRerankStore.activeBackend = null
            }
        }

        private fun loadReranker(context: Context): ContextReranker {
            val vocabBytes = ContextRerankStore.readVerified(
                ContextRerankStore.vocabFile(context),
                ContextRerankStore.VOCAB_BYTES,
                ContextRerankStore.VOCAB_SHA256,
            )
            val vocab = ContextRerankerEncoding.parseVocab(vocabBytes)
            val gpuFile = ContextRerankStore.gpuModelFile(context)
            val fp16Provider: (() -> ByteArray)? = if (ContextRerankStore.isGpuModelInstalled(context)) {
                {
                    ContextRerankStore.readVerified(
                        gpuFile,
                        ContextRerankStore.GPU_MODEL_BYTES,
                        ContextRerankStore.GPU_MODEL_SHA256,
                    )
                }
            } else null
            val (session, backend) = InferenceAccelerator.createSession(
                context = context,
                cpuModel = {
                    ContextRerankStore.readVerified(
                        ContextRerankStore.cpuModelFile(context),
                        ContextRerankStore.CPU_MODEL_BYTES,
                        ContextRerankStore.CPU_MODEL_SHA256,
                    )
                },
                fp16Model = fp16Provider,
            )
            ContextRerankStore.activeBackend = backend
            return ContextReranker(session, backend, vocab)
        }
    }
}
