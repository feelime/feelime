package com.feelime.ime

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Each job owns a different model field. The caller may publish the chain,
 * release partial handles or start a fallback only AFTER this function returns.
 * Native constructors cannot be cancelled safely: drain every submitted job
 * even when a sibling fails or the waiting thread is interrupted. */
internal fun runAsrModelLoads(jobs: List<() -> Unit>, parallelism: Int = 2) {
    require(parallelism > 0)
    if (jobs.size <= 1 || parallelism == 1) {
        jobs.forEach { it() }
        return
    }
    val executor = Executors.newFixedThreadPool(minOf(parallelism, jobs.size)) {
        Thread(it, "feelime-asr-load")
    }
    val futures = mutableListOf<Future<*>>()
    var failure: Throwable? = null
    var interrupted = false
    try {
        jobs.forEach { job -> futures += executor.submit { job() } }
    } catch (error: Throwable) {
        failure = error
    } finally {
        executor.shutdown()
    }
    for (future in futures) {
        while (true) {
            try {
                future.get()
                break
            } catch (error: InterruptedException) {
                interrupted = true
                if (failure == null) failure = error
            } catch (error: ExecutionException) {
                if (failure == null) failure = error.cause ?: error
                break
            }
        }
    }
    if (interrupted) Thread.currentThread().interrupt()
    failure?.let { throw it }
}
