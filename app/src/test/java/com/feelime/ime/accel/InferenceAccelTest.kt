package com.feelime.ime.accel

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceAccelTest {
    private class MemoryPrefs : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String, defValue: String?): String? = (data[key] as? String) ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String): Boolean = key in data
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { removed += key }
            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                removed.forEach { data.remove(it) }
                pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
            }
        }
    }

    @Test
    fun choosesFastestVerifiedBackendAboveMargin() {
        val benchmarks = listOf(
            BackendBenchmark(AccelBackend.CPU, ProbeStatus.OK, p50Ms = 45.0, cosSim = 1.0),
            BackendBenchmark(AccelBackend.GPU, ProbeStatus.OK, p50Ms = 26.0, cosSim = 0.9999),
            BackendBenchmark(AccelBackend.NPU, ProbeStatus.OK, p50Ms = 3.5, cosSim = 0.9995),
        )
        assertEquals(AccelBackend.NPU, AccelDecision.chooseRecommended(benchmarks))
        assertEquals(AccelBackend.GPU, AccelDecision.chooseRecommended(benchmarks, setOf(AccelBackend.NPU)))
    }

    @Test
    fun rejectsInaccurateOrMarginalAccelerator() {
        val inaccurate = listOf(
            BackendBenchmark(AccelBackend.CPU, ProbeStatus.OK, p50Ms = 45.0, cosSim = 1.0),
            BackendBenchmark(AccelBackend.NPU, ProbeStatus.OK, p50Ms = 3.0, cosSim = 0.92),
            BackendBenchmark(AccelBackend.GPU, ProbeStatus.OK, p50Ms = 42.0, cosSim = 0.9999),
        )
        // NPU fails accuracy; GPU is only 6.7% faster (< 15% threshold) -> keep CPU
        assertEquals(AccelBackend.CPU, AccelDecision.chooseRecommended(inaccurate))
    }

    @Test
    fun accuracyMetricsRejectsNonFiniteOutputs() {
        val (cosOk, errOk) = AccelDecision.accuracyMetrics(floatArrayOf(1f, -2f, 3f), floatArrayOf(1.01f, -1.99f, 3.01f))
        assertTrue(cosOk > 0.999)
        assertTrue(errOk < 0.02)

        val (cosNan, _) = AccelDecision.accuracyMetrics(floatArrayOf(1f, 2f), floatArrayOf(1f, Float.NaN))
        assertEquals(0.0, cosNan, 1e-9)
    }

    @Test
    fun crashTombstoneBlacklistsCrashingBackendAndFallsBackToCpu() {
        val prefs = MemoryPrefs()
        val store = InferenceAccelStore(prefs, "fp-1", "TestPhone · SM8650")
        store.saveBenchmarks(
            listOf(
                BackendBenchmark(AccelBackend.CPU, ProbeStatus.OK, p50Ms = 50.0, cosSim = 1.0),
                BackendBenchmark(AccelBackend.GPU, ProbeStatus.OK, p50Ms = 25.0, cosSim = 0.9999),
                BackendBenchmark(AccelBackend.NPU, ProbeStatus.MISSING_RUNTIME),
            ),
            probeSource = "builtin",
            testedAt = 1000L,
        )
        assertEquals(AccelBackend.GPU, store.readState().effectiveBackend)

        // Simulate native SIGSEGV right after markProbing(GPU) without clearProbing()
        store.markProbing(AccelBackend.GPU)
        // A settings refresh during session creation must leave the marker intact.
        assertEquals(AccelBackend.GPU, store.readState().effectiveBackend)
        assertTrue(store.readBlacklist().isEmpty())
        val afterRestart = InferenceAccelStore(prefs, "fp-1", "TestPhone · SM8650").readState()
        assertEquals(AccelBackend.CPU, afterRestart.effectiveBackend)
        assertTrue(AccelBackend.GPU in afterRestart.blacklist)

        // Resetting blacklist restores GPU recommendation
        store.resetBlacklist()
        val afterReset = store.readState()
        assertEquals(AccelBackend.GPU, afterReset.effectiveBackend)
        assertTrue(afterReset.blacklist.isEmpty())
    }

    @Test
    fun forceCpuOverridesFasterRecommendedBackendAndStaleFingerprintInvalidatesCache() {
        val prefs = MemoryPrefs()
        val store = InferenceAccelStore(prefs, "fp-1", "TestPhone")
        store.saveBenchmarks(
            listOf(
                BackendBenchmark(AccelBackend.CPU, ProbeStatus.OK, p50Ms = 60.0, cosSim = 1.0),
                BackendBenchmark(AccelBackend.GPU, ProbeStatus.OK, p50Ms = 28.0, cosSim = 0.9999),
                BackendBenchmark(AccelBackend.NPU, ProbeStatus.UNSUPPORTED),
            ),
            probeSource = "builtin",
            testedAt = 2000L,
        )
        store.setMode(AccelMode.CPU)
        val forced = store.readState()
        assertEquals(AccelMode.CPU, forced.mode)
        assertEquals(AccelBackend.CPU, forced.effectiveBackend)
        assertEquals(AccelBackend.GPU, forced.recommendedBackend)
        assertFalse(forced.cacheStale)

        // Simulate OS / app upgrade (fingerprint changes)
        val upgraded = InferenceAccelStore(prefs, "fp-2", "TestPhone").readState()
        assertTrue(upgraded.cacheStale)
        assertEquals(0L, upgraded.testedAt)
        assertEquals(AccelBackend.CPU, upgraded.recommendedBackend)
    }

    @Test
    fun oldForcedNpuUsesAutoUntilAVerifiedResultExists() {
        val store = InferenceAccelStore(MemoryPrefs(), "fp", "TestPhone")
        store.setMode(AccelMode.NPU)
        assertEquals(AccelMode.AUTO, store.readState().mode)
        val gpu = BackendBenchmark(AccelBackend.GPU, ProbeStatus.OK, p50Ms = 10.0, cosSim = 1.0)
        val npu = BackendBenchmark(AccelBackend.NPU, ProbeStatus.MISSING_RUNTIME)
        store.saveBenchmarks(listOf(gpu, npu), "builtin", 1L)
        val state = store.readState()
        assertEquals(AccelMode.AUTO, state.mode)
        assertEquals(AccelBackend.GPU, state.effectiveBackend)
        assertEquals("", state.fallbackReason)
        store.saveBenchmarks(listOf(gpu, npu.copy(status = ProbeStatus.OK, p50Ms = 20.0, cosSim = 1.0)), "builtin", 2L)
        assertEquals(AccelMode.NPU, store.readState().mode)
        assertEquals(AccelBackend.NPU, store.readState().effectiveBackend)
    }

    @Test
    fun runtimeFailuresTripCircuitBreakerAfterThreshold() {
        val prefs = MemoryPrefs()
        val store = InferenceAccelStore(prefs, "fp-1", "TestPhone")
        assertFalse(store.recordRuntimeFailure(AccelBackend.GPU, "vulkan_err"))
        assertFalse(store.recordRuntimeFailure(AccelBackend.GPU, "vulkan_err"))
        assertTrue(store.recordRuntimeFailure(AccelBackend.GPU, "vulkan_err"))
        assertEquals("vulkan_err", store.readBlacklist()[AccelBackend.GPU])
    }
}
