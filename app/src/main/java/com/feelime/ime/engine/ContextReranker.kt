package com.feelime.ime.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.feelime.ime.accel.AccelBackend
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Pure encoding utilities for feelime-ml M1 (ELECTRA-small RTD contextual reranker).
 * Kept Android-free so JVM unit tests verify tokenization, masks, and prior features directly.
 */
internal object ContextRerankerEncoding {
    const val DEFAULT_MAX_LEN = 48
    const val DEFAULT_MAX_CANDIDATES = 12
    const val DEFAULT_MIN_PROMOTE_MARGIN = 1.0f
    const val DEFAULT_PAD_ID = 0
    const val DEFAULT_UNK_ID = 100
    const val DEFAULT_CLS_ID = 101
    const val DEFAULT_SEP_ID = 102

    /**
     * Picks the winning candidate index from M1 logits.
     * Keep the head unless the winner clears both the noise floor and its dictionary
     * deficit. This is an empirical guard for M1 v0.4.1, not a probability conversion.
     */
    fun selectBestIndex(
        scores: FloatArray,
        choices: List<PinyinChoice>,
    ): Int {
        if (scores.size < 2) return 0
        var best = 0
        var bestScore = scores[0]
        for (i in 1 until scores.size) {
            if (scores[i] > bestScore) {
                bestScore = scores[i]
                best = i
            }
        }
        if (best == 0) return 0
        val deficit = (choices.first().score - choices[best].score).toFloat()
        return if (bestScore > scores[0] + maxOf(DEFAULT_MIN_PROMOTE_MARGIN, deficit)) best else 0
    }

    data class EncodedBatch(
        val batchSize: Int,
        val seqLen: Int,
        val inputIds: LongArray,
        val attentionMask: FloatArray,
        val candMask: FloatArray,
        val priorFeats: FloatArray,
    )

    fun parseVocab(bytes: ByteArray): Map<String, Int> {
        val map = HashMap<String, Int>(24_000)
        var idx = 0
        bytes.decodeToString().lineSequence().forEach { line ->
            val token = line.trimEnd('\r')
            if (token.isNotEmpty() || idx == 0) {
                map.putIfAbsent(token, idx)
            }
            idx++
        }
        return map
    }

    /** Matches feelime-ml v0.4.1 training/eval preprocessing: clamp(score - f_max, -20, 0) / 10. */
    fun stableFreqDiff(score: Double, maxScore: Double): Float {
        if (!score.isFinite() || !maxScore.isFinite()) return 0f
        return ((score - maxScore).coerceIn(-20.0, 0.0) / 10.0).toFloat()
    }

    fun encodeBatch(
        vocab: Map<String, Int>,
        leftContext: String,
        choices: List<PinyinChoice>,
        maxLen: Int = DEFAULT_MAX_LEN,
        maxCandidates: Int = DEFAULT_MAX_CANDIDATES,
    ): EncodedBatch {
        require(choices.isNotEmpty()) { "choices must not be empty" }
        val slice = if (choices.size > maxCandidates) choices.subList(0, maxCandidates) else choices
        val clsId = vocab["[CLS]"] ?: DEFAULT_CLS_ID
        val sepId = vocab["[SEP]"] ?: DEFAULT_SEP_ID
        val unkId = vocab["[UNK]"] ?: DEFAULT_UNK_ID
        val padId = vocab["[PAD]"] ?: DEFAULT_PAD_ID

        val fMax = slice.maxOf { if (it.score.isFinite()) it.score else Double.NEGATIVE_INFINITY }
            .let { if (it.isFinite()) it else 0.0 }

        val leftCodePoints = toCodePointStrings(leftContext)
        val rows = ArrayList<Triple<IntArray, Int, Int>>(slice.size)
        var seqLen = 4

        for (choice in slice) {
            val candCps = toCodePointStrings(choice.text)
            val candIds = IntArray(candCps.size) { vocab[candCps[it]] ?: unkId }
            val budget = (maxLen - 2 - candIds.size).coerceAtLeast(0)
            val leftKeep = minOf(leftCodePoints.size, budget)
            val leftStart = leftCodePoints.size - leftKeep
            val rawLen = minOf(maxLen, 2 + leftKeep + candIds.size)
            val ids = IntArray(rawLen)
            var p = 0
            ids[p++] = clsId
            for (i in 0 until leftKeep) {
                if (p >= rawLen - 1) break
                ids[p++] = vocab[leftCodePoints[leftStart + i]] ?: unkId
            }
            val candStart = p
            for (id in candIds) {
                if (p >= rawLen - 1) break
                ids[p++] = id
            }
            val candEnd = p
            if (p < rawLen) ids[p] = sepId
            rows.add(Triple(ids, candStart, candEnd))
            if (ids.size > seqLen) seqLen = ids.size
        }

        val b = slice.size
        val inputIds = LongArray(b * seqLen) { padId.toLong() }
        val attentionMask = FloatArray(b * seqLen)
        val candMask = FloatArray(b * seqLen)
        val priorFeats = FloatArray(b * 2)

        for (i in 0 until b) {
            val (ids, st, ed) = rows[i]
            val rowOff = i * seqLen
            for (j in ids.indices) {
                inputIds[rowOff + j] = ids[j].toLong()
                attentionMask[rowOff + j] = 1f
            }
            for (j in st until minOf(ed, seqLen)) {
                candMask[rowOff + j] = 1f
            }
            priorFeats[i * 2] = stableFreqDiff(slice[i].score, fMax)
            priorFeats[i * 2 + 1] = 0f
        }

        return EncodedBatch(b, seqLen, inputIds, attentionMask, candMask, priorFeats)
    }

    private fun toCodePointStrings(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<String>(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val len = Character.charCount(cp)
            out.add(text.substring(i, i + len))
            i += len
        }
        return out
    }
}

/**
 * Runtime wrapper around an ORT session running feelime-ml M1 v0.4.1 (ELECTRA-small RTD).
 * Single-threaded per session; closed and recreated when the acceleration backend changes.
 */
internal class ContextReranker(
    private val session: OrtSession,
    val backend: AccelBackend,
    private val vocab: Map<String, Int>,
) : AutoCloseable {
    data class Result(
        val bestIndex: Int,
        val scores: FloatArray,
        val elapsedMs: Double,
        val backend: AccelBackend,
    )

    private val env = OrtEnvironment.getEnvironment()

    fun rank(
        leftContext: String,
        choices: List<PinyinChoice>,
        maxLen: Int = ContextRerankerEncoding.DEFAULT_MAX_LEN,
        maxCandidates: Int = ContextRerankerEncoding.DEFAULT_MAX_CANDIDATES,
    ): Result? {
        if (choices.size < 2) return null
        val batch = ContextRerankerEncoding.encodeBatch(vocab, leftContext, choices, maxLen, maxCandidates)
        val shape2d = longArrayOf(batch.batchSize.toLong(), batch.seqLen.toLong())
        val shapePrior = longArrayOf(batch.batchSize.toLong(), 2L)
        val inputs = HashMap<String, OnnxTensor>(4)
        val startedNs = System.nanoTime()
        try {
            inputs["input_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(batch.inputIds), shape2d)
            inputs["attention_mask"] = OnnxTensor.createTensor(env, FloatBuffer.wrap(batch.attentionMask), shape2d)
            inputs["cand_mask"] = OnnxTensor.createTensor(env, FloatBuffer.wrap(batch.candMask), shape2d)
            inputs["prior_feats"] = OnnxTensor.createTensor(env, FloatBuffer.wrap(batch.priorFeats), shapePrior)
            session.run(inputs, setOf("scores")).use { output ->
                val raw = output[0].value
                val scores = when (raw) {
                    is FloatArray -> raw
                    is Array<*> -> FloatArray(raw.size) { idx ->
                        val row = raw[idx] as? FloatArray
                        row?.firstOrNull() ?: Float.NEGATIVE_INFINITY
                    }
                    else -> return null
                }
                if (scores.size != batch.batchSize || scores.any { !it.isFinite() }) return null
                val best = ContextRerankerEncoding.selectBestIndex(scores, choices)
                val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000.0
                return Result(best, scores, elapsedMs, backend)
            }
        } finally {
            inputs.values.forEach { runCatching { it.close() } }
        }
    }

    override fun close() {
        runCatching { session.close() }
    }
}
