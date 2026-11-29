package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Test

/** CyIME's text cleanup (ported from SpeechSegmentationTest /
 *  SpeechPunctuationTest / NoisySecondPassTest), plus the raw output shapes
 *  of the X-ASR model of the XASR set. */
class CyimeTextTest {
    // ---- cleanup, marks dropped (model punctuation becomes spacing) ----

    @Test
    fun `word boundaries and punctuation become one space without final punctuation`() {
        assertEquals("hello world 你好 再见", cyimeCleanText("<|zh|>hello world，你好。 再见！"))
    }

    @Test
    fun `model token spaces do not replace actual pause separators`() {
        assertEquals("うちの中学は弁当制で 持っていけない場合は50円", cyimeCleanModelText("うち の 中学 は 弁当 制 で、 持っ てい けない 場 合は 50 円。"))
        assertEquals("hello world 你好 世界", cyimeCleanModelText("hello world，你 好，世界。"))
    }

    @Test
    fun `no speech metadata rejects hallucinated words before cleanup`() {
        for (language in listOf("<|nospeech|>", "nospeech")) {
            assertEquals("", cyimeCleanModelText("Yeah.", language))
            assertEquals("", cyimeCleanModelText("谢谢观看", language))
        }
        assertEquals("", cyimeCleanModelText("<|nospeech|><|NEUTRAL|><|Event_UNK|>Yeah"))
    }

    @Test
    fun `real short words and mixed language speech are not blacklisted`() {
        assertEquals("Yeah", cyimeCleanModelText("Yeah!", "<|en|>"))
        assertEquals("嗯", cyimeCleanModelText("嗯。", "<|zh|>"))
        assertEquals("Yeah 可以", cyimeCleanModelText("Yeah，可以。", "<|zh|>"))
        assertEquals("Yeah", cyimeCleanModelText("Yeah")) // Missing metadata is not proof of silence.
    }

    // ---- cleanup with marks kept (whole-sentence finalization) ----

    @Test
    fun `kept marks become full width after Chinese and survive repeated cleanup`() {
        val once = cyimeCleanModelText("<|zh|><|NEUTRAL|><|Speech|><|withitn|>今天天气不错, 我们出去走走吧.", keepMarks = true)
        assertEquals("今天天气不错，我们出去走走吧。", once)
        assertEquals(once, cyimeCleanText(once, keepMarks = true))
        assertEquals("今天天气不错 我们出去走走吧", cyimeCleanText(once))
    }

    @Test
    fun `number notation is not mistaken for sentence marks`() {
        assertEquals("体温36.5度，比昨天高了20%，会议10:30开始，花了1,200元。",
            cyimeCleanText("体温36.5度，比昨天高了20%，会议10:30开始，花了1,200元。", keepMarks = true))
        assertEquals("版本是1.14。", cyimeCleanText("版本是1.14.", keepMarks = true))
    }

    @Test
    fun `mixed Chinese and English keep ASCII marks after Latin words`() {
        assertEquals("我用 iPhone, 很好用。", cyimeCleanText("我用 iPhone，很好用。", keepMarks = true))
        assertEquals("这个 bug 太严重了！", cyimeCleanText("这个 bug 太严重了!", keepMarks = true))
    }

    @Test
    fun `apostrophes inside English words stay`() {
        assertEquals("you'd I'll can't", cyimeCleanText("you'd, I'll, can't."))
        assertEquals("I'll go, you'd stay.", cyimeCleanText("I'll go, you'd stay.", keepMarks = true))
        assertEquals("don’t", cyimeCleanText("don’t"))
        assertEquals("he said yes", cyimeCleanText("he said 'yes'")) // quotes around a word are not kept
    }

    @Test
    fun `a run of marks collapses to the strongest one`() {
        assertEquals("真的吗？", cyimeCleanText("真的吗，？", keepMarks = true))
        assertEquals("好的。", cyimeCleanText("。好的。。", keepMarks = true))
    }

    @Test
    fun `raw X-ASR output comes out as CyIME commits it`() {
        // X-ASR: cased English, marks followed by a space, ASCII and full-width commas mixed.
        assertEquals("昨天是 Monday, today is 礼拜二，the day after tomorrow 是星期三。",
            cyimeCleanModelText("昨天是 Monday, today is 礼拜二， the day after tomorrow 是星期三。", keepMarks = true))
        // Repeated cleanup is idempotent, as the same text is cleaned more than once.
        val once = cyimeCleanModelText("这是第一种， 第二种叫呃与 always， always 什么意思啊？", keepMarks = true)
        assertEquals("这是第一种，第二种叫呃与 always, always 什么意思啊？", once)
        assertEquals(once, cyimeCleanText(once, keepMarks = true))
    }
}
