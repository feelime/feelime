package com.feelime.ime.accel

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.sqrt

/** User-selectable inference acceleration mode. */
enum class AccelMode(val wire: String) {
    AUTO("auto"),
    NPU("npu"),
    GPU("gpu"),
    CPU("cpu");

    companion object {
        fun fromWire(value: String?): AccelMode =
            entries.firstOrNull { it.wire == value } ?: AUTO
    }
}

/** Concrete ONNX Runtime execution backend. */
enum class AccelBackend(val wire: String) {
    NPU("npu"),
    GPU("gpu"),
    CPU("cpu");

    companion object {
        fun fromWire(value: String?): AccelBackend? =
            entries.firstOrNull { it.wire == value }
    }
}

/** Outcome of probing one backend in the isolated :inferenceProbe process. */
enum class ProbeStatus(val wire: String) {
    OK("ok"),
    UNSUPPORTED("unsupported"),
    MISSING_RUNTIME("missing_runtime"),
    ACCURACY_FAIL("accuracy_fail"),
    CRASHED("crashed"),
    ERROR("error"),
    NOT_TESTED("not_tested");

    companion object {
        fun fromWire(value: String?): ProbeStatus =
            entries.firstOrNull { it.wire == value } ?: NOT_TESTED
    }
}

data class BackendBenchmark(
    val backend: AccelBackend,
    val status: ProbeStatus,
    val p50Ms: Double = 0.0,
    val p95Ms: Double = 0.0,
    val loadMs: Double = 0.0,
    val firstRunMs: Double = 0.0,
    val cosSim: Double = 0.0,
    val maxErr: Double = 0.0,
    val reason: String = "",
    val testedAt: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("backend", backend.wire)
        put("status", status.wire)
        put("p50Ms", p50Ms)
        put("p95Ms", p95Ms)
        put("loadMs", loadMs)
        put("firstRunMs", firstRunMs)
        put("cosSim", cosSim)
        put("maxErr", maxErr)
        put("reason", reason)
        put("testedAt", testedAt)
    }

    companion object {
        fun fromJson(obj: JSONObject): BackendBenchmark? {
            val backend = AccelBackend.fromWire(obj.optString("backend")) ?: return null
            return BackendBenchmark(
                backend = backend,
                status = ProbeStatus.fromWire(obj.optString("status")),
                p50Ms = obj.optDouble("p50Ms", 0.0),
                p95Ms = obj.optDouble("p95Ms", 0.0),
                loadMs = obj.optDouble("loadMs", 0.0),
                firstRunMs = obj.optDouble("firstRunMs", 0.0),
                cosSim = obj.optDouble("cosSim", 0.0),
                maxErr = obj.optDouble("maxErr", 0.0),
                reason = obj.optString("reason", ""),
                testedAt = obj.optLong("testedAt", 0L),
            )
        }
    }
}

data class AccelState(
    val mode: AccelMode,
    val effectiveBackend: AccelBackend,
    val recommendedBackend: AccelBackend,
    val fallbackReason: String,
    val deviceSummary: String,
    val probeSource: String,
    val benchmarks: List<BackendBenchmark>,
    val blacklist: Map<AccelBackend, String>,
    val testedAt: Long,
    val cacheStale: Boolean,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("mode", mode.wire)
        put("effectiveBackend", effectiveBackend.wire)
        put("recommendedBackend", recommendedBackend.wire)
        put("fallbackReason", fallbackReason)
        put("deviceSummary", deviceSummary)
        put("probeSource", probeSource)
        put("testedAt", testedAt)
        put("cacheStale", cacheStale)
        put("benchmarks", JSONArray().apply { benchmarks.forEach { put(it.toJson()) } })
        put("blacklist", JSONObject().apply {
            blacklist.forEach { (k, v) -> put(k.wire, v) }
        })
    }
}

internal object AccelDecision {
    /** Minimum cosine similarity vs CPU reference required for GPU/NPU acceptance. */
    const val MIN_COSINE_SIMILARITY = 0.99

    /**
     * Require a meaningful margin over CPU before switching to GPU/NPU so minor
     * measurement noise does not incur extra driver/power overhead.
     */
    const val MIN_SPEEDUP_RATIO = 0.85
    const val MIN_ABSOLUTE_GAIN_MS = 0.5

    fun chooseRecommended(
        benchmarks: List<BackendBenchmark>,
        blacklist: Set<AccelBackend> = emptySet(),
    ): AccelBackend {
        val byBackend = benchmarks.associateBy { it.backend }
        val cpu = byBackend[AccelBackend.CPU]
        val eligible = listOf(AccelBackend.NPU, AccelBackend.GPU).mapNotNull { b ->
            if (b in blacklist) return@mapNotNull null
            val item = byBackend[b] ?: return@mapNotNull null
            if (item.status != ProbeStatus.OK || item.p50Ms <= 0.0 || !item.p50Ms.isFinite()) {
                return@mapNotNull null
            }
            if (item.cosSim < MIN_COSINE_SIMILARITY) return@mapNotNull null
            item
        }
        if (eligible.isEmpty()) return AccelBackend.CPU
        val bestAccel = eligible.minBy { it.p50Ms }
        if (cpu == null || cpu.status != ProbeStatus.OK || cpu.p50Ms <= 0.0) {
            return bestAccel.backend
        }
        val ratioOk = bestAccel.p50Ms <= cpu.p50Ms * MIN_SPEEDUP_RATIO
        val absOk = (cpu.p50Ms - bestAccel.p50Ms) >= MIN_ABSOLUTE_GAIN_MS
        return if (ratioOk && absOk) bestAccel.backend else AccelBackend.CPU
    }

    fun resolveEffective(
        mode: AccelMode,
        recommended: AccelBackend,
        benchmarks: List<BackendBenchmark>,
        blacklist: Map<AccelBackend, String>,
    ): Pair<AccelBackend, String> {
        val byBackend = benchmarks.associateBy { it.backend }
        return when (mode) {
            AccelMode.CPU -> AccelBackend.CPU to ""
            AccelMode.AUTO -> {
                if (recommended in blacklist) {
                    AccelBackend.CPU to (blacklist[recommended] ?: "blacklisted")
                } else {
                    recommended to ""
                }
            }
            AccelMode.GPU, AccelMode.NPU -> {
                val target = if (mode == AccelMode.NPU) AccelBackend.NPU else AccelBackend.GPU
                val blocked = blacklist[target]
                if (blocked != null) {
                    return AccelBackend.CPU to blocked
                }
                val item = byBackend[target]
                if (item != null && item.status != ProbeStatus.OK && item.status != ProbeStatus.NOT_TESTED) {
                    return AccelBackend.CPU to item.reason.ifBlank { item.status.wire }
                }
                target to ""
            }
        }
    }

    fun accuracyMetrics(reference: FloatArray, actual: FloatArray): Pair<Double, Double> {
        if (reference.isEmpty() || reference.size != actual.size) return 0.0 to Double.POSITIVE_INFINITY
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        var maxErr = 0.0
        for (i in reference.indices) {
            val a = reference[i]
            val b = actual[i]
            if (!a.isFinite() || !b.isFinite()) return 0.0 to Double.POSITIVE_INFINITY
            dot += a.toDouble() * b.toDouble()
            normA += a.toDouble() * a.toDouble()
            normB += b.toDouble() * b.toDouble()
            val err = abs(a - b).toDouble()
            if (err > maxErr) maxErr = err
        }
        val denom = sqrt(normA) * sqrt(normB)
        val cos = if (denom > 1e-12) dot / denom else 0.0
        return cos to maxErr
    }
}
