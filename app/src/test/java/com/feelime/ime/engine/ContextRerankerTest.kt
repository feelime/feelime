package com.feelime.ime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextRerankerTest {
    @Test
    fun neuralLeftTailStripsNewlinesAndBoundsLength() {
        assertEquals("需要", neuralLeftTail("第一行\n需要"))
        assertEquals("部署在", neuralLeftTail("  部署在"))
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
}
