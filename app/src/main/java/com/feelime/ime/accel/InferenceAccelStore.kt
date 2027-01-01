package com.feelime.ime.accel

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.feelime.ime.BuildConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * Single-process owner of inference acceleration preferences, cached benchmark results,
 * and native crash tombstones. The isolated :inferenceProbe process never writes here.
 */
internal class InferenceAccelStore(
    private val prefs: SharedPreferences,
    private val currentFingerprint: String,
    private val deviceSummary: String,
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        currentFingerprint = "${Build.FINGERPRINT}|${BuildConfig.VERSION_NAME}",
        deviceSummary = buildDeviceSummary(),
    )

    init { consumeCrashTombstone() }

    private fun readMode(): AccelMode = AccelMode.fromWire(prefs.getString(KEY_MODE, AccelMode.AUTO.wire))

    fun setMode(mode: AccelMode) {
        prefs.edit().putString(KEY_MODE, mode.wire).apply()
    }

    /**
     * Write a synchronous crash tombstone before invoking a native backend.
     * If the process dies with SIGSEGV, [consumeCrashTombstone] blacklists that backend on process restart.
     */
    fun markProbing(backend: AccelBackend) {
        prefs.edit()
            .putString(KEY_PROBING_BACKEND, backend.wire)
            .putString(KEY_PROBING_FINGERPRINT, currentFingerprint)
            .commit()
    }

    fun clearProbing() {
        prefs.edit()
            .remove(KEY_PROBING_BACKEND)
            .remove(KEY_PROBING_FINGERPRINT)
            .commit()
    }

    private fun consumeCrashTombstone(): AccelBackend? {
        val pending = AccelBackend.fromWire(prefs.getString(KEY_PROBING_BACKEND, null)) ?: return null
        val fp = prefs.getString(KEY_PROBING_FINGERPRINT, null)
        clearProbing()
        if (fp == currentFingerprint && pending != AccelBackend.CPU) {
            blacklistBackend(pending, REASON_PREVIOUS_CRASH)
            return pending
        }
        return null
    }

    fun readBlacklist(): Map<AccelBackend, String> {
        val fp = prefs.getString(KEY_BLACKLIST_FINGERPRINT, null)
        if (fp != currentFingerprint) return emptyMap()
        val raw = prefs.getString(KEY_BLACKLIST, null) ?: return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = linkedMapOf<AccelBackend, String>()
        for (backend in AccelBackend.entries) {
            if (backend == AccelBackend.CPU) continue
            val reason = obj.optString(backend.wire, "")
            if (reason.isNotEmpty()) out[backend] = reason
        }
        return out
    }

    fun blacklistBackend(backend: AccelBackend, reason: String) {
        if (backend == AccelBackend.CPU) return
        val map = readBlacklist().toMutableMap()
        map[backend] = reason.ifBlank { REASON_PREVIOUS_CRASH }
        val json = JSONObject().apply { map.forEach { (k, v) -> put(k.wire, v) } }
        prefs.edit()
            .putString(KEY_BLACKLIST, json.toString())
            .putString(KEY_BLACKLIST_FINGERPRINT, currentFingerprint)
            .commit()
    }

    fun resetBlacklist() {
        prefs.edit()
            .remove(KEY_BLACKLIST)
            .remove(KEY_BLACKLIST_FINGERPRINT)
            .remove(KEY_RUNTIME_FAIL_COUNTS)
            .apply()
    }

    /** Record a runtime inference failure; after [MAX_RUNTIME_FAILURES], auto-blacklist the backend. */
    fun recordRuntimeFailure(backend: AccelBackend, reason: String): Boolean {
        if (backend == AccelBackend.CPU) return false
        val counts = readFailureCounts().toMutableMap()
        val next = (counts[backend] ?: 0) + 1
        counts[backend] = next
        val obj = JSONObject().apply { counts.forEach { (k, v) -> put(k.wire, v) } }
        prefs.edit().putString(KEY_RUNTIME_FAIL_COUNTS, obj.toString()).apply()
        if (next >= MAX_RUNTIME_FAILURES) {
            blacklistBackend(backend, reason.ifBlank { "runtime_failures_$next" })
            return true
        }
        return false
    }

    fun recordRuntimeSuccess(backend: AccelBackend) {
        val counts = readFailureCounts()
        if (backend !in counts) return
        val next = counts.toMutableMap().apply { remove(backend) }
        val obj = JSONObject().apply { next.forEach { (k, v) -> put(k.wire, v) } }
        prefs.edit().putString(KEY_RUNTIME_FAIL_COUNTS, obj.toString()).apply()
    }

    fun saveBenchmarks(benchmarks: List<BackendBenchmark>, probeSource: String, testedAt: Long) {
        val arr = JSONArray().apply { benchmarks.forEach { put(it.toJson()) } }
        prefs.edit()
            .putString(KEY_BENCHMARKS, arr.toString())
            .putString(KEY_BENCHMARK_FINGERPRINT, currentFingerprint)
            .putString(KEY_PROBE_SOURCE, probeSource)
            .putLong(KEY_TESTED_AT, testedAt)
            .apply()
    }

    fun readState(): AccelState {
        val blacklist = readBlacklist()
        val cachedFp = prefs.getString(KEY_BENCHMARK_FINGERPRINT, null)
        val stale = cachedFp != currentFingerprint
        val benchmarks = if (stale) defaultNotTested() else parseBenchmarks(prefs.getString(KEY_BENCHMARKS, null))
        val testedAt = if (stale) 0L else prefs.getLong(KEY_TESTED_AT, 0L)
        val probeSource = if (stale) "" else prefs.getString(KEY_PROBE_SOURCE, "").orEmpty()
        // An older build may have saved forced NPU. Until this build verifies it,
        // use the same automatic selection that the settings page displays.
        val mode = readMode().let { saved ->
            if (saved == AccelMode.NPU && benchmarks.none {
                    it.backend == AccelBackend.NPU && it.status == ProbeStatus.OK
                }) AccelMode.AUTO else saved
        }
        val recommended = AccelDecision.chooseRecommended(benchmarks, blacklist.keys)
        val (effective, fallbackReason) = AccelDecision.resolveEffective(mode, recommended, benchmarks, blacklist)
        return AccelState(
            mode = mode,
            effectiveBackend = effective,
            recommendedBackend = recommended,
            fallbackReason = fallbackReason,
            deviceSummary = deviceSummary,
            probeSource = probeSource,
            benchmarks = benchmarks,
            blacklist = blacklist,
            testedAt = testedAt,
            cacheStale = stale,
        )
    }

    private fun readFailureCounts(): Map<AccelBackend, Int> {
        val raw = prefs.getString(KEY_RUNTIME_FAIL_COUNTS, null) ?: return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = linkedMapOf<AccelBackend, Int>()
        for (b in AccelBackend.entries) {
            val n = obj.optInt(b.wire, 0)
            if (n > 0) out[b] = n
        }
        return out
    }

    private fun parseBenchmarks(raw: String?): List<BackendBenchmark> {
        if (raw.isNullOrBlank()) return defaultNotTested()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return defaultNotTested()
        val parsed = linkedMapOf<AccelBackend, BackendBenchmark>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i)?.let(BackendBenchmark::fromJson) ?: continue
            parsed[item.backend] = item
        }
        return AccelBackend.entries.map { b ->
            parsed[b] ?: BackendBenchmark(b, ProbeStatus.NOT_TESTED)
        }
    }

    private fun defaultNotTested(): List<BackendBenchmark> =
        AccelBackend.entries.map { BackendBenchmark(it, ProbeStatus.NOT_TESTED) }

    companion object {
        const val PREFS_NAME = "feelime_inference_accel"
        const val KEY_MODE = "mode"
        const val KEY_BENCHMARKS = "benchmarks"
        const val KEY_BENCHMARK_FINGERPRINT = "benchmark_fingerprint"
        const val KEY_PROBE_SOURCE = "probe_source"
        const val KEY_TESTED_AT = "tested_at"
        const val KEY_PROBING_BACKEND = "probing_backend"
        const val KEY_PROBING_FINGERPRINT = "probing_fingerprint"
        const val KEY_BLACKLIST = "blacklist"
        const val KEY_BLACKLIST_FINGERPRINT = "blacklist_fingerprint"
        const val KEY_RUNTIME_FAIL_COUNTS = "runtime_fail_counts"
        const val MAX_RUNTIME_FAILURES = 3
        const val REASON_PREVIOUS_CRASH = "probe_crash"

        fun buildDeviceSummary(): String {
            val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                listOfNotNull(
                    Build.SOC_MANUFACTURER.takeIf { it.isNotBlank() && it != Build.UNKNOWN },
                    Build.SOC_MODEL.takeIf { it.isNotBlank() && it != Build.UNKNOWN },
                ).joinToString(" ")
            } else ""
            val hw = Build.HARDWARE.takeIf { it.isNotBlank() && it != Build.UNKNOWN }.orEmpty()
            val model = Build.MODEL.takeIf { it.isNotBlank() && it != Build.UNKNOWN }.orEmpty()
            return listOf(model, soc.ifBlank { hw }).filter { it.isNotBlank() }.joinToString(" · ")
        }
    }
}
