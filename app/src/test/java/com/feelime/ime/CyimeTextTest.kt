package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CyIME's text cleanup, transcript stitching and re-read chunking (ported
 *  from SpeechSegmentationTest / SpeechPunctuationTest /
 *  WholeSessionRereadTest / NoisySecondPassTest), plus the raw output shapes
 *  of the two models of the set. */
class CyimeTextTest {
    private fun pause() = SegmentBoundary.PAUSE
    private fun limit() = SegmentBoundary.LIMIT
    private fun stop() = SegmentBoundary.STOP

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

    @Test
    fun `second pass and region assembly preserve decimals and dictated names`() {
        val t = CyimeTranscript()
        t.update(1, "零点零五")
        val corrected = cyimeCleanModelText("<|zh|>0.05 句 号。")
        assertEquals("0.05句号", corrected)
        assertEquals("0.05句号", t.update(1, corrected, pause()))
        val result = t.update(2, "5-2=3，问号。", stop())
        assertEquals("0.05句号 5-2=3 问号", result)
        assertEquals(result, cyimeCleanText(result))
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
    fun `raw X-ASR and Paraformer output come out as CyIME commits them`() {
        // X-ASR: cased English, marks followed by a space, ASCII and full-width commas mixed.
        assertEquals("昨天是 Monday, today is 礼拜二，the day after tomorrow 是星期三。",
            cyimeCleanModelText("昨天是 Monday, today is 礼拜二， the day after tomorrow 是星期三。", keepMarks = true))
        // Streaming Paraformer: lowercase, no punctuation.
        assertEquals("昨天是 monday today is 零八二 the day after tomorrow 是星期",
            cyimeCleanModelText("昨天是 monday today is 零八二 the day after tomorrow 是星期", keepMarks = true))
        // Repeated cleanup is idempotent, as region text is cleaned more than once.
        val once = cyimeCleanModelText("这是第一种， 第二种叫呃与 always， always 什么意思啊？", keepMarks = true)
        assertEquals("这是第一种，第二种叫呃与 always, always 什么意思啊？", once)
        assertEquals(once, cyimeCleanText(once, keepMarks = true))
    }

    // ---- region stitching ----

    @Test
    fun `late correction replaces its own region without repeating the next phrase`() {
        val t = CyimeTranscript()
        t.update(1, "错误预览", pause())
        t.update(2, "下一句话", pause())
        assertEquals("正确结果 下一句话", t.update(1, "正确结果", pause()))
        assertEquals("正确结果 下一句话", t.update(2, "下一句话", pause()))
    }

    @Test
    fun `forced window cut does not insert a fake Chinese word boundary`() {
        val t = CyimeTranscript()
        t.update(1, "都不会", limit())
        assertEquals("都不会打字了", t.update(2, "打字了", pause()))
        assertEquals("都不会打字了 怎么", t.update(3, "怎么", stop()))
    }

    @Test
    fun `empty final removes only the unsupported preview`() {
        val t = CyimeTranscript()
        t.update(1, "第一句", pause())
        t.update(2, "错误的日语预览", pause())
        assertEquals("第一句", t.update(2, ""))
    }

    @Test
    fun `regions never repeat a mark and need no space after a mark`() {
        val t = CyimeTranscript(keepMarks = true)
        t.update(1, "今天天气不错。", pause())
        assertEquals("今天天气不错，我们出去吧。", t.update(2, "。我们出去吧。", pause()))
        val preview = CyimeTranscript(keepMarks = true)
        preview.update(1, "第一句。", pause())
        assertEquals("第一句，第二句还在说", preview.update(2, "第二句还在说")) // streaming preview has no marks yet
    }

    @Test
    fun `a pause inside a sentence does not leave a full stop behind`() {
        val t = CyimeTranscript(keepMarks = true)
        t.update(1, "你之前好好给我保证了，说的。", pause())
        t.update(2, "不用流式，用整句识别。", pause())
        t.update(3, "那肯定是哪里有问题的？", pause())
        assertEquals("你之前好好给我保证了，说的，不用流式，用整句识别，那肯定是哪里有问题的？你看这能看吗。",
            t.update(4, "你看这能看吗。", pause())) // the latest segment keeps its stop; ？ always stays
        val english = CyimeTranscript(keepMarks = true)
        english.update(1, "hello world.", pause())
        assertEquals("hello world, next one.", english.update(2, "next one.", limit()))
    }

    @Test
    fun `pause segments shown while speaking keep no mark of their own`() {
        // A lone pause segment always ends with a mark; only marks inside a segment, ？！ and the
        // final stop stay, and the end-of-input re-read decides the sentence marks.
        val t = CyimeTranscript(keepMarks = true, pauseMarks = false)
        t.update(1, "你之前好好给我保证了，说的。", pause())
        t.update(2, "不用流式，用整句识别。", limit())
        t.update(3, "那肯定是哪里有问题的？", pause())
        assertEquals("你之前好好给我保证了，说的 不用流式，用整句识别那肯定是哪里有问题的？你看这能看吗。",
            t.update(4, "你看这能看吗。", stop()))
        val streaming = CyimeTranscript(keepMarks = true, pauseMarks = false)
        streaming.update(1, "第一句。", pause())
        assertEquals("第一句 第二句还在说", streaming.update(2, "第二句还在说"))
        val english = CyimeTranscript(keepMarks = true, pauseMarks = false)
        english.update(1, "hello world.", pause())
        assertEquals("hello world next one.", english.update(2, "next one.", stop()))
    }

    // ---- end-of-input re-read ----

    @Test
    fun `long input is cut at the last pause before 28 s and covers every sample once`() {
        val s = 16000
        assertEquals(
            listOf(0 to 25 * s, 25 * s to 40 * s, 40 * s to 60 * s, 60 * s to 70 * s),
            wholeSessionChunks(70 * s, listOf(12 * s, 25 * s, 40 * s, 60 * s)),
        )
        assertEquals(listOf(0 to 28 * s, 28 * s to 56 * s, 56 * s to 70 * s), wholeSessionChunks(70 * s, emptyList()))
        assertEquals(listOf(0 to 5 * s), wholeSessionChunks(5 * s, listOf(2 * s)))
    }

    @Test
    fun `a second pass that heard almost nothing keeps the visible text`() {
        assertTrue(secondPassLostText("今天下午三点开会", ""))
        assertTrue(secondPassLostText("今天下午三点开会", "嗯。"))
        assertFalse(secondPassLostText("今天下午三点开会", "今天下午开会。"))
        // 已显示的不到 4 个字：照旧听第二遍（噪音里流式模型冒出的一两个字要能被清掉）。
        assertFalse(secondPassLostText("嗯啊", ""))
        // 标点、空格不算字。
        assertFalse(secondPassLostText("你好，世界。", "你好世界"))
        assertNotEquals(0L, WHOLE_SESSION_BUDGET_MS)
    }
}
