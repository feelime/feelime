package com.feelime.ime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextRerankerTest {
    @Test
    fun neuralLeftTailStripsNewlinesAndBoundsLength() {
        assertEquals("需要", neuralLeftTail("第一行\n需要"))
        assertEquals("部署在", neuralLeftTail("  部署在"))
        assertEquals("", neuralLeftTail("123。"))
        assertEquals("", neuralLeftTail("中文\nhello "))
        assertEquals("使用 GPU", neuralLeftTail("使用 GPU"))
        val longText = "这是一段超过二十四个字符的中文上文用来测试截断逻辑保留末尾"
        val tail = neuralLeftTail(longText)
        assertEquals(24, tail.codePointCount(0, tail.length))
        assertTrue(longText.endsWith(tail))
    }

    @Test
    fun encodeBatchBuildsExpectedMasksAndPriorFeatures() {
        val vocab = mapOf(
            "[PAD]" to 0, "[UNK]" to 100, "[CLS]" to 101, "[SEP]" to 102,
            "需" to 10, "要" to 11, "在" to 12, "再" to 13, "解" to 14, "释" to 15, "一" to 16, "下" to 17,
        )
        val choices = listOf(
            PinyinChoice(10, "在解释一下", -16.1, false),
            PinyinChoice(10, "再解释一下", -18.29, false),
        )
        val batch = ContextRerankerEncoding.encodeBatch(vocab, "需要", choices)
        assertEquals(2, batch.batchSize)
        // [CLS] 需 要 在 解 释 一 下 [SEP] => 9 tokens
        assertEquals(9, batch.seqLen)
        // Row 0 ids: [101, 10, 11, 12, 14, 15, 16, 17, 102]
        assertEquals(101L, batch.inputIds[0])
        assertEquals(10L, batch.inputIds[1])
        assertEquals(12L, batch.inputIds[3])
        assertEquals(102L, batch.inputIds[8])
        // candMask is 1.0 only over candidate positions [3..7]
        assertEquals(0f, batch.candMask[0], 1e-6f)
        assertEquals(0f, batch.candMask[2], 1e-6f)
        assertEquals(1f, batch.candMask[3], 1e-6f)
        assertEquals(1f, batch.candMask[7], 1e-6f)
        assertEquals(0f, batch.candMask[8], 1e-6f)
        // priorFeats: row 0 = (0.0, 0.0), row 1 = (-0.219, 0.0)
        assertEquals(0f, batch.priorFeats[0], 1e-5f)
        assertEquals(-0.219f, batch.priorFeats[2], 1e-3f)
    }

    @Test
    fun stableFreqDiffClampsExtremeNegativeDelta() {
        assertEquals(0f, ContextRerankerEncoding.stableFreqDiff(-10.0, -10.0), 1e-6f)
        assertEquals(-2f, ContextRerankerEncoding.stableFreqDiff(-100.0, -10.0), 1e-6f)
    }

    @Test
    fun orderedCandidatesPicksFastestInAutoAndRespectsManualPreference() {
        val autoHfFast = ContextRerankStore.orderedCandidates(
            ContextRerankStore.SOURCE_AUTO,
            mapOf(ContextRerankStore.SOURCE_MODELSCOPE to 320L, ContextRerankStore.SOURCE_HUGGINGFACE to 85L),
        )
        assertEquals(ContextRerankStore.SOURCE_HUGGINGFACE, autoHfFast[0].first)
        assertEquals(ContextRerankStore.SOURCE_MODELSCOPE, autoHfFast[1].first)

        val autoMsFast = ContextRerankStore.orderedCandidates(
            ContextRerankStore.SOURCE_AUTO,
            mapOf(ContextRerankStore.SOURCE_MODELSCOPE to 62L, ContextRerankStore.SOURCE_HUGGINGFACE to -1L),
        )
        assertEquals(ContextRerankStore.SOURCE_MODELSCOPE, autoMsFast[0].first)
        assertEquals(ContextRerankStore.SOURCE_HUGGINGFACE, autoMsFast[1].first)

        val manualHf = ContextRerankStore.orderedCandidates(
            ContextRerankStore.SOURCE_HUGGINGFACE,
            mapOf(ContextRerankStore.SOURCE_MODELSCOPE to 20L, ContextRerankStore.SOURCE_HUGGINGFACE to 300L),
        )
        assertEquals(ContextRerankStore.SOURCE_HUGGINGFACE, manualHf[0].first)
        assertEquals(ContextRerankStore.SOURCE_MODELSCOPE, manualHf[1].first)
    }

    @Test
    fun gpuCandidatesUseLooseFp16UrlsWithoutRefetchingCpu() {
        val candidates = ContextRerankStore.gpuCandidates(
            ContextRerankStore.SOURCE_AUTO,
            mapOf(ContextRerankStore.SOURCE_MODELSCOPE to 320L, ContextRerankStore.SOURCE_HUGGINGFACE to 85L),
        )
        assertEquals(ContextRerankStore.SOURCE_HUGGINGFACE, candidates[0].first)
        assertEquals(
            ContextRerankStore.SOURCE_BASES.getValue(ContextRerankStore.SOURCE_HUGGINGFACE) +
                ContextRerankStore.GPU_MODEL_FILE,
            candidates[0].second,
        )
        // Every target is the loose fp16 file; the release zip (which would
        // re-download the bundled CPU model) is never used here.
        assertTrue(candidates.all { it.second.endsWith(ContextRerankStore.GPU_MODEL_FILE) })
        assertEquals(4, candidates.size) // 2 primary sources + 2 release fallbacks
    }

    @Test
    fun selectBestIndexRequiresMarginAboveTopCandidate() {
        val choices = listOf(
            PinyinChoice(4, "已经", -7.0, true),
            PinyinChoice(4, "易经", -12.65, true),
            PinyinChoice(4, "一经", -7.8, true),
        )
        fun best(vararg scores: Float) = ContextRerankerEncoding.selectBestIndex(scores, choices)
        assertEquals(0, best(0f, 4.14f, -1f))
        assertEquals(1, best(0f, 6f, -1f))
        assertEquals(0, best(0f, -1f, 1f))
        assertEquals(2, best(0f, -1f, 1.01f))
        // A rejected winner must not promote a different runner-up.
        assertEquals(0, best(0f, 4f, 3f))
    }

    @Test
    fun selectRerankCandidatesProtectsExactWordsAndPinnedChoices() {
        // Exact word 为什么 (-7.70) has no other single=true within 6.0 log-prob -> skip rerank completely!
        val wzufme = listOf(
            PinyinChoice(6, "为什么", -7.70, single = true),
            PinyinChoice(6, "喂什么", -16.54, single = true),
            PinyinChoice(6, "伪什么", -19.07, single = false),
            PinyinChoice(6, "维什么", -19.31, single = false),
        )
        assertTrue(selectRerankCandidates(wzufme, 6, "升级到 1.8后没有复现").isEmpty())

        // Exact word 作为 (-7.28): 座位 (-11.17, gap 3.89) can compete, but rare 作伪 (-15.20, gap 7.92) & non-word 做为 are excluded
        val zowz = listOf(
            PinyinChoice(4, "作为", -7.28, single = true),
            PinyinChoice(4, "座位", -11.17, single = true),
            PinyinChoice(4, "做为", -13.68, single = false),
            PinyinChoice(4, "作伪", -15.20, single = true),
        )
        val zowzSelected = selectRerankCandidates(zowz, 4, "easytier网络的其他节点")
        assertEquals(listOf("作为", "座位"), zowzSelected.map { it.text })

        // Pinned custom phrase or -Infinity choice at index 0 must skip rerank (never drop choices[0]!)
        val pinnedHead = listOf(
            PinyinChoice(4, "自造词", Double.NEGATIVE_INFINITY, single = true, pinned = true),
            PinyinChoice(4, "座位", -11.17, single = true),
            PinyinChoice(4, "作伪", -15.20, single = true),
        )
        assertTrue(selectRerankCandidates(pinnedHead, 4, "测试上下文").isEmpty())

        // Composed phrase 在解释一下 vs 再解释一下 (gap 2.19 <= 8.0) stays eligible
        val composed = listOf(
            PinyinChoice(13, "在解释一下", -16.10, single = false),
            PinyinChoice(13, "再解释一下", -18.29, single = false),
            PinyinChoice(13, "灾解释一下", -28.00, single = false),
        )
        assertEquals(listOf("在解释一下", "再解释一下"), selectRerankCandidates(composed, 13, "需要").map { it.text })
    }

    @Test
    fun repeatedSelectionsSurviveEvenAnAdversarialReranker() {
        val history = SelectionHistory(emptyMap<String, Long>(), { _, _, _ -> }, { 100L })
        history.record("zrm|zowz", "作为")
        repeat(3) { history.record("zrm|xmbxds", "先别动") }
        val base = object : CodeDecoder {
            override fun open() {}
            override fun close() {}
            override fun query(keys: String): List<PinyinChoice> = when (keys) {
                "zowz" -> listOf(
                    PinyinChoice(4, "作为", -7.28, single = true),
                    PinyinChoice(4, "座位", -11.17, single = true),
                    PinyinChoice(4, "作伪", -15.20, single = true),
                )
                "xmbxds" -> listOf(
                    PinyinChoice(6, "先别动", -21.67, single = false),
                    PinyinChoice(6, "线别动", -22.81, single = false),
                    PinyinChoice(6, "县别动", -24.86, single = false),
                )
                else -> emptyList()
            }
        }
        val submittedBatches = mutableListOf<List<PinyinChoice>>()
        val ranking = PinyinRanking { _, choices, publish ->
            submittedBatches.add(choices)
            publish(1)
            true
        }
        val engine = FeelimeTextEngine(LearnedDecoder(base, "zrm") { history }, ranking)
        val stamp = EngineStamp(1, 1, InputMode.DOUBLE_PINYIN)
        lateinit var last: EngineEvent
        fun send(cmd: EngineCommand) {
            engine.dispatch(EngineRequest(stamp, cmd)) { last = it }
        }
        send(EngineCommand.Start)
        engine.beginWord("easytier网络的其他节点", "")
        "zowz".forEach { send(EngineCommand.Key(it.code, 0)) }
        // A single selection must not freeze a common homophone.
        assertEquals(listOf("作为", "座位"), submittedBatches.single().map { it.text })
        assertEquals("座位", last.state.candidates.first().text)
        history.record("zrm|zowz", "作为")
        submittedBatches.clear()
        for ((keys, expected) in listOf("zowz" to "作为", "xmbxds" to "先别动")) {
            send(EngineCommand.Reset)
            engine.beginWord("请你", "")
            keys.forEach { send(EngineCommand.Key(it.code, 0)) }
            assertEquals(expected, last.state.candidates.first().text)
            assertTrue(submittedBatches.isEmpty())
        }

        // Also protect a learned winner that originally ranked below the dictionary head.
        repeat(3) { history.record("zrm|zowz", "座位") }
        send(EngineCommand.Reset)
        engine.beginWord("这个", "")
        "zowz".forEach { send(EngineCommand.Key(it.code, 0)) }
        assertEquals("座位", last.state.candidates.first().text)
        assertTrue(submittedBatches.isEmpty())
    }
}
