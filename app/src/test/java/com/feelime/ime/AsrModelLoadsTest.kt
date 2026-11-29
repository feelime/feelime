package com.feelime.ime

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class AsrModelLoadsTest {
    @Test fun independentConstructorsOverlapAndPublishAllResults() {
        val entered = CountDownLatch(3)
        val results = IntArray(3)
        runAsrModelLoads((0..2).map { index -> {
            entered.countDown()
            check(entered.await(3, TimeUnit.SECONDS)) { "constructors did not overlap" }
            results[index] = index + 1
        } }, parallelism = 3)
        assertArrayEquals(intArrayOf(1, 2, 3), results)
    }

    @Test fun failureWaitsForSiblingBeforeCallerMayReleaseHandles() {
        val failed = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val finished = AtomicBoolean(false)
        val returned = CountDownLatch(1)
        val observed = AtomicReference<Throwable?>()
        val error = IllegalStateException("bad model")
        val caller = Thread {
            try {
                runAsrModelLoads(listOf(
                    { failed.countDown(); throw error },
                    { check(finish.await(3, TimeUnit.SECONDS)); finished.set(true) },
                ))
            } catch (t: Throwable) { observed.set(t) }
            finally { returned.countDown() }
        }
        caller.start()
        try {
            assertTrue(failed.await(3, TimeUnit.SECONDS))
            assertFalse(returned.await(100, TimeUnit.MILLISECONDS))
        } finally { finish.countDown() }
        assertTrue(returned.await(3, TimeUnit.SECONDS))
        assertTrue(finished.get())
        assertSame(error, observed.get())
        caller.join()
    }

    @Test fun interruptionDrainsNativeConstructionAndRestoresInterrupt() {
        val entered = CountDownLatch(2)
        val finish = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val interrupted = AtomicBoolean(false)
        val observed = AtomicReference<Throwable?>()
        val caller = Thread {
            try {
                runAsrModelLoads(List(2) { { entered.countDown(); check(finish.await(3, TimeUnit.SECONDS)) } })
            } catch (t: Throwable) { observed.set(t) }
            finally { interrupted.set(Thread.currentThread().isInterrupted); returned.countDown() }
        }
        caller.start()
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            caller.interrupt()
            assertFalse(returned.await(100, TimeUnit.MILLISECONDS))
        } finally { finish.countDown() }
        assertTrue(returned.await(3, TimeUnit.SECONDS))
        assertTrue(observed.get() is InterruptedException)
        assertTrue(interrupted.get())
        caller.join()
    }

    @Test fun singleModelStaysOnCallerThread() {
        val caller = Thread.currentThread()
        runAsrModelLoads(listOf({ assertSame(caller, Thread.currentThread()) }))
        runAsrModelLoads(emptyList())
    }
}
