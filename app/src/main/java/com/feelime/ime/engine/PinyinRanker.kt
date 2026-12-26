package com.feelime.ime.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest

/** One worker owns the session. Input contains only paths covering the full key sequence. */
class PinyinRanker(model: ByteArray, vocabulary: ByteArray) : AutoCloseable {
    data class Choice(val text: String, val score: Double)
    data class Result(val best: Int, val nodes: Int, val scored: Int)

    private val tokens: Map<String, Int>
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        fun verify(bytes: ByteArray, sha: String) {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            require(digest.joinToString("") { "%02x".format(it) } == sha)
        }
        verify(model, "7cd96bf53a456873062e729cfd3f914928b93bf06d3e6b896a3031b46a759bb8")
        verify(vocabulary, "19dcc77a208c458ef8a17593e642fb2ab560e6f2bbbef6f3190acbcb7826da43")
        tokens = vocabulary.decodeToString().lineSequence().withIndex().associate { it.value to it.index }
        session = OrtSession.SessionOptions().use {
            it.setIntraOpNumThreads(1)
            it.setInterOpNumThreads(1)
            env.createSession(model, it)
        }
    }

    // Return null to keep the original first candidate without running inference.
    fun rank(choices: List<Choice>, budget: Int, trim: Boolean): Result? {
        require(budget in 1..288)
        val edges = HashMap<Long, Int>()
        val parent = IntArray(budget)
        val target = LongArray(budget)
        val depth = LongArray(budget)
        val leaves = mutableListOf<Int>()
        paths@ for (choice in choices) {
            var prev = -1
            var pos = 0
            var offset = 0
            val text = choice.text
            require(text.isNotEmpty())
            while (offset < text.length) {
                val end = offset + Character.charCount(text.codePointAt(offset))
                val token = tokens[text.substring(offset, end)] ?: 3
                val key = (prev.toLong() shl 32) or token.toLong()
                val existing = edges[key]
                if (existing != null) {
                    prev = existing
                } else {
                    if (edges.size == budget) {
                        if (!trim) return null
                        break@paths
                    }
                    val index = edges.size
                    edges[key] = index
                    parent[index] = prev
                    target[index] = token.toLong()
                    depth[index] = pos.toLong()
                    prev = index
                }
                pos++
                offset = end
            }
            leaves.add(prev)
        }
        if (leaves.size < 2) return null
        // New nodes are appended in order. Exclude any partial last path.
        val n = leaves.maxOrNull()!! + 1
        val stride = n + 1
        val mask = FloatArray(n * stride) { Float.NEGATIVE_INFINITY }
        val ids = LongArray(n)
        for (i in 0 until n) {
            val p = parent[i]
            ids[i] = if (p < 0) 1 else target[p]
            if (p >= 0) mask.copyInto(mask, i * stride, p * stride, (p + 1) * stride)
            mask[i * stride + i + 1] = 0f
        }
        val inputs = mutableMapOf<String, OnnxTensor>()
        fun vector(data: LongArray) =
            OnnxTensor.createTensor(env, LongBuffer.wrap(data, 0, n), longArrayOf(n.toLong()))
        fun past() = OnnxTensor.createTensor(env, FloatBuffer.allocate(1024), longArrayOf(4, 4, 1, 64))
        try {
            inputs["ids"] = vector(ids)
            inputs["pos"] = vector(depth)
            inputs["tgt"] = vector(target)
            inputs["past_k"] = past()
            inputs["past_v"] = past()
            inputs["mask"] = OnnxTensor.createTensor(env, FloatBuffer.wrap(mask),
                longArrayOf(n.toLong(), stride.toLong()))
            session.run(inputs, setOf("logp")).use { result ->
                val logits = result[0].value as FloatArray
                check(logits.size == n && logits.all { it.isFinite() })
                val sums = DoubleArray(n)
                for (i in 0 until n) {
                    sums[i] = logits[i] + if (parent[i] < 0) 0.0 else sums[parent[i]]
                }
                val best = leaves.indices.maxBy { choices[it].score + 2.05 * sums[leaves[it]] }
                return Result(best, n, leaves.size)
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    override fun close() = session.close()
}
