package com.feelime.ime.engine

import android.content.res.AssetManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The first visible result wins. No inference queues, no live candidate replacement. */
internal class AndroidPinyinRanking(private val assets: AssetManager) : PinyinRanking {
    override fun submit(leftContext: String, choices: List<PinyinChoice>, publish: (Int) -> Unit): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now < retryAfter || !busy.compareAndSet(false, true)) return false
        // A cold load is longer than the first-page budget. Return immediately
        // and prepare the session for the next eligible input.
        val warm = loaded != null
        val deadline = now + 12
        var delivered = false // touched only by the main looper
        fun finish(best: Int) {
            if (delivered) return
            delivered = true
            publish(if (SystemClock.uptimeMillis() < deadline) best else 0)
        }
        if (warm) main.postAtTime({ finish(0) }, deadline)
        worker.execute {
            var best = 0
            try {
                val model = loaded ?: PinyinRanker(
                    assets.open("pinyin.onnx").use { it.readBytes() },
                    assets.open("pinyin.vocab").use { it.readBytes() },
                ).also { loaded = it }
                if (warm && SystemClock.uptimeMillis() < deadline) {
                    val paths = choices.map { PinyinRanker.Choice(it.text, it.score) }
                    best = model.rank(paths, budget = 48, trim = true)?.best ?: 0
                }
            } catch (_: IllegalArgumentException) {
                retryAfter = Long.MAX_VALUE // Invalid pinned assets cannot change in this process.
            } catch (_: LinkageError) {
                retryAfter = Long.MAX_VALUE
            } catch (_: OutOfMemoryError) {
                retryAfter = Long.MAX_VALUE
            } catch (_: Exception) {
                retryAfter = SystemClock.uptimeMillis() + 60_000
            } finally {
                release?.cancel(false)
                release = worker.schedule({
                    val old = loaded
                    loaded = null
                    old?.close()
                }, 30, TimeUnit.SECONDS)
                busy.set(false)
                if (warm) main.post { finish(best) }
            }
        }
        return warm
    }

    private companion object {
        val main = Handler(Looper.getMainLooper())
        val busy = AtomicBoolean()
        val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
        @Volatile var retryAfter = 0L
        // Only the worker uses the model. The UI reads its presence.
        @Volatile var loaded: PinyinRanker? = null
        var release: java.util.concurrent.ScheduledFuture<*>? = null
    }
}
