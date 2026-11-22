package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.abs

/** One cyime recording end to end with fake recognizers. Ported from CyIME's
 *  session tests (SpeechSegmentationTest / WholeSessionRereadTest /
 *  NoisySecondPassTest) for the streaming-preview + X-ASR case. The consumer
 *  is FeelimeService's voice session reduced to its text: finals append, a
 *  partial replaces the preview and is void after every final, a transcript
 *  replaces everything; what is on screen is finalized text + preview. */
class CyimeSessionTest {
    private open class FakeEngine(var preview: String = "预览", var second: String = "最终结果") : CyimeEngine {
        var streamSamples = 0
        /** Samples per finishStream call: one entry per region. */
        val finalizedSizes = mutableListOf<Int>()
        /** Every X-ASR input that ran: each region at its end, then the re-read blocks. */
        val refined = mutableListOf<FloatArray>()
        var detector: SpeechDetector = object : SpeechDetector {
            override fun speech(frame: FloatArray) = frame.any { it != 0f }
            override fun reset() {}
        }
        /** The recording is abandoned from inside the second pass of a block this long. */
        var abandonAbove = Int.MAX_VALUE
        /** The second pass throws for inputs this long. */
        var failAbove = Int.MAX_VALUE
        var abandoned = false

        override fun detector(): SpeechDetector = detector

        override fun accept(samples: FloatArray): String {
            streamSamples += samples.size
            return preview
        }

        override fun finishStream(): String {
            finalizedSizes.add(streamSamples)
            streamSamples = 0
            return preview
        }

        override fun refinePunctuated(samples: FloatArray): String {
            refined.add(samples)
            if (samples.size > abandonAbove) abandoned = true
            if (samples.size > failAbove) throw IllegalStateException("decode failed")
            return second
        }
    }

    /** FeelimeService's onPartial / onFinal / onTranscript, without the editor. */
    private class Screen {
        /** Every callback the session made, before the consumer's own guards. */
        var calls = 0
        var finalized = ""
        var partial = ""
        var text = ""
        val finals = mutableListOf<String>()
        /** Previews the screen actually changed to. */
        val partials = mutableListOf<String>()
        val transcripts = mutableListOf<String>()

        fun onPartial(value: String) {
            calls += 1
            if (partial == value && text == finalized + value) return
            text = finalized + value
            partial = value
            partials += value
        }

        fun onFinal(value: String) {
            calls += 1
            if (value.isBlank()) return
            finals += value
            finalized += value
            text = finalized
            partial = ""
        }

        fun onTranscript(value: String) {
            calls += 1
            if (value.isBlank()) return
            transcripts += value
            finalized = value
            text = value
            partial = ""
        }
    }

    private class Run(
        val engine: FakeEngine,
        budgetMs: Long = WHOLE_SESSION_BUDGET_MS,
        nanoTime: () -> Long = System::nanoTime,
    ) {
        val screen = Screen()
        val session = CyimeSession(
            engine,
            onFinal = screen::onFinal,
            onPartial = screen::onPartial,
            onTranscript = screen::onTranscript,
            abandoned = { engine.abandoned },
            wholeSessionBudgetMs = budgetMs,
            nanoTime = nanoTime,
        )

        fun accept(vararg chunks: FloatArray) = chunks.forEach(session::accept)

        /** Stops the recording; returns what is left on screen. */
        fun finish(): String {
            session.finishInput()
            return text
        }

        val text: String get() = screen.text
        val finals get() = screen.finals
        val partials get() = screen.partials
        val transcripts get() = screen.transcripts
        val calls get() = screen.calls
    }

    private fun pcm(samples: Int, value: Float = .1f) = FloatArray(samples) { value }

    /** 0.049 FS is speech for the VAD; 0.009 FS is not (quiet speech the re-read still gets). */
    private fun hearingDetector() = object : SpeechDetector {
        override fun speech(frame: FloatArray) = frame.any { abs(it) > .03f }
        override fun reset() {}
    }

    @Test
    fun `stop flushes the partial frame and the re-read covers it once`() {
        val run = Run(FakeEngine(preview = "第一遍", second = "第二遍"))
        run.accept(pcm(16000 + 73))
        assertEquals("第二遍", run.finish())
        assertEquals(listOf(16073), run.engine.finalizedSizes)
        assertEquals(listOf(16073), run.engine.refined.map { it.size })
        assertEquals(listOf("第一遍"), run.partials)
        assertEquals(listOf<String>(), run.finals)
    }

    @Test
    fun `end of input re-reads all audio including speech the VAD missed`() {
        val engine = object : FakeEngine() {
            override fun refinePunctuated(samples: FloatArray): String {
                val perRegion = super.refinePunctuated(samples)
                return if (samples.size >= 4 * 16000) "整段识别的结果。" else perRegion
            }
        }
        engine.detector = hearingDetector()
        val run = Run(engine)
        run.accept(pcm(16000, .049f))
        run.accept(pcm(32000, .009f))
        run.accept(pcm(16000, .049f))
        assertEquals("整段识别的结果。", run.finish())
        assertEquals(64000, run.engine.refined.last().size) // every captured sample, once
    }

    @Test
    fun `a quiet room with no speech region commits nothing and is not re-read`() {
        // X-ASR answers 「我。」 to near-silence: a tablet's 2 s of room noise must stay empty.
        val engine = FakeEngine(second = "我。")
        engine.detector = hearingDetector()
        val run = Run(engine)
        run.accept(pcm(32000, .009f))
        assertEquals("", run.finish())
        assertTrue(run.engine.refined.isEmpty())
        assertFalse(run.text.contains("我。"))
    }

    @Test
    fun `over budget keeps the text finalized at the pauses and the stop preview`() {
        var blocks = 0
        var clock = 0L
        val engine = object : FakeEngine(second = "段") {
            override fun refinePunctuated(samples: FloatArray): String {
                if (samples.size >= 4 * 16000) {
                    blocks += 1
                    clock += 200_000_000L // the re-read block takes 200 ms
                    return "太慢"
                }
                return super.refinePunctuated(samples)
            }
        }
        engine.detector = hearingDetector()
        val run = Run(engine, budgetMs = 50, nanoTime = { clock })
        run.accept(pcm(16000, .049f))
        run.accept(pcm(32000, .009f))
        run.accept(pcm(16000, .049f))
        // The re-read ran once and was dropped; the stop region keeps its preview
        // instead of being decoded a second time without a budget (CyIME).
        assertEquals("段 预览", run.finish())
        assertTrue(run.transcripts.isEmpty())
        assertEquals(1, blocks)
        // Only the region that ended at the pause went to X-ASR (the first quiet
        // frame still holds 208 loud samples, so the pause closes 512 samples later).
        assertEquals(listOf(32768), run.engine.refined.map { it.size })
    }

    @Test
    fun `manual stop in noise keeps the preview when the whole re-read comes back nearly empty`() {
        val run = Run(FakeEngine(preview = "今天下午三点开会别迟到", second = "嗯。"))
        run.accept(pcm(48000)) // no pause at all, then the user stops
        assertEquals("今天下午三点开会别迟到", run.finish())
        assertTrue(run.transcripts.isEmpty())
    }

    @Test
    fun `continuous noise past the 30 s cut keeps every visible sentence`() {
        val engine = FakeEngine(preview = "一直在说话没有停顿", second = "")
        engine.detector = object : SpeechDetector {
            override fun speech(frame: FloatArray) = true // the VAD hears speech in the noise all the time
            override fun reset() {}
        }
        val run = Run(engine)
        repeat(35) { run.accept(pcm(16000)) } // 35 s: one forced cut at ~30 s, then the stop region
        // A forced cut is mid-sentence: the two regions are joined without a space.
        assertEquals("一直在说话没有停顿一直在说话没有停顿", run.finish())
    }

    @Test
    fun `a real correction that is a little shorter still replaces the preview`() {
        val run = Run(FakeEngine(preview = "我想吃饭了吧吧吧", second = "我想吃饭了"))
        run.accept(pcm(16000))
        run.accept(pcm(32000, 0f))
        assertEquals("我想吃饭了", run.text) // at the pause already, before the re-read
        assertEquals("我想吃饭了", run.finish())
    }

    @Test
    fun `a short noise preview is still cleared by an empty second pass`() {
        val run = Run(FakeEngine(preview = "嗯啊", second = ""))
        run.accept(pcm(16000))
        run.accept(pcm(32000, 0f))
        // Gone from the screen at the pause already, not only when the recording ends.
        assertEquals("", run.text)
        assertEquals(listOf("嗯啊", ""), run.partials)
        assertEquals("", run.finish())
        assertEquals(listOf<String>(), run.finals)
    }

    @Test
    fun `per pause an empty second pass no longer erases the preview`() {
        val run = Run(FakeEngine(preview = "今天下午三点开会", second = ""))
        run.accept(pcm(16000))
        run.accept(pcm(32000, 0f)) // a real pause ends the region
        assertEquals("今天下午三点开会", run.text)
        assertEquals("今天下午三点开会", run.finish())
        assertFalse("the preview never disappears on screen", run.partials.contains(""))
    }

    @Test
    fun `pause marks are dropped while speaking and the re-read decides them`() {
        val engine = object : FakeEngine() {
            override fun refinePunctuated(samples: FloatArray): String =
                if (samples.size > 3 * 16000) "你好，世界，你好，世界。" else cyimeCleanModelText("你好，世界。", keepMarks = true)
        }
        val run = Run(engine)
        val loud = pcm(16000)
        val silence = pcm(24000, 0f)
        run.accept(loud)
        run.accept(silence)
        run.accept(loud)
        assertEquals("你好，世界，你好，世界。", run.finish())
        // The pause segment's own 。 is not shown; the preview of the next region follows a space.
        assertEquals(listOf("预览", " 预览"), run.partials)
        assertEquals(listOf("你好，世界"), run.finals)
        assertEquals(listOf("你好，世界，你好，世界。"), run.transcripts)
    }

    @Test
    fun `a second pass in another script is dropped`() {
        // Short phone-quality Mandarin can come back as kana (CyIME's lockedChinese guard).
        val engine = object : FakeEngine(preview = "你好", second = "こんにちは") {
            override fun refinePunctuated(samples: FloatArray): String =
                if (samples.size > 3 * 16000) "こんにちは。" else super.refinePunctuated(samples)
        }
        val run = Run(engine)
        run.accept(pcm(16000))
        run.accept(pcm(32000, 0f)) // pause: the region keeps its preview
        assertEquals("你好", run.text)
        assertEquals("你好", run.finish()) // and the re-read in kana is not adopted either
        assertTrue(run.transcripts.isEmpty())
        assertFalse(run.partials.any { it.contains("こん") })
    }

    @Test
    fun `a failing second pass at a pause ends the take with the preview retracted`() {
        val run = Run(FakeEngine(preview = "没校验的预览", second = "定稿").apply { failAbove = 0 })
        run.accept(pcm(16000))
        try {
            run.accept(pcm(32000, 0f)) // the pause's second pass fails
            fail("the take must fail instead of leaving an unverified preview")
        } catch (expected: IllegalStateException) {
            assertEquals("decode failed", expected.message)
        }
        assertEquals(listOf("没校验的预览", ""), run.partials)
        assertEquals(listOf<String>(), run.finals)
        assertEquals("", run.text)
    }

    @Test
    fun `a failing re-read keeps the text finalized at the pauses and the stop preview`() {
        val run = Run(FakeEngine(second = "段").apply { failAbove = 3 * 16000 })
        run.accept(pcm(16000))
        run.accept(pcm(32000, 0f))
        run.accept(pcm(16000))
        assertEquals("段 预览", run.finish())
        assertTrue(run.transcripts.isEmpty())
        assertEquals(listOf("段", " 预览"), run.finals)
    }

    @Test
    fun `abandoning during the re-read leaves no late result`() {
        val engine = FakeEngine(second = "迟到").apply { abandonAbove = 3 * 16000 }
        val run = Run(engine)
        run.accept(pcm(16000))
        run.accept(pcm(24000, 0f))
        run.accept(pcm(16000))
        run.finish()
        // The region finalized before the abandon stays; the preview still on
        // screen is the canceller's to clear, no late delivery replaces anything.
        assertEquals(listOf("迟到"), run.finals)
        assertEquals(listOf<String>(), run.transcripts)
        // preview, final, preview - then the abandon, then nothing at all
        assertEquals(3, run.calls)
    }

    @Test
    fun `abandoning during a pause finalization delivers nothing late`() {
        val run = Run(FakeEngine(second = "迟到").apply { abandonAbove = 0 })
        run.accept(pcm(16000))
        run.accept(pcm(32000, 0f)) // the pause's second pass is where the abandon happens
        run.finish()
        assertEquals(listOf<String>(), run.finals)
        assertEquals(listOf<String>(), run.transcripts)
        assertEquals(1, run.calls) // the region's preview only
    }

    @Test
    fun `whole sentence still cuts continuous speech within the 30 s limit`() {
        val run = Run(FakeEngine())
        repeat(45) { run.accept(pcm(16000)) } // 45 s without any pause
        run.finish()
        val sizes = run.engine.finalizedSizes
        assertTrue(sizes.toString(), sizes.size >= 2)
        // The hard cut lands on the next 32 ms frame: at most 30 s + 512 samples.
        assertTrue(sizes.toString(), sizes.all { it <= (WHOLE_SENTENCE_MAX_SEGMENT_MS + 2000) * 16 + 512 })
        assertTrue(sizes.first() >= WHOLE_SENTENCE_MAX_SEGMENT_MS * 16)
        assertEquals(45 * 16000, sizes.sum()) // every sample decoded exactly once per pass
        // The stop region is left to the re-read; earlier regions were each decoded once.
        val reread = run.engine.refined.drop(sizes.size - 1)
        assertEquals(45 * 16000, reread.sumOf { it.size })
        assertTrue(reread.all { it.size <= WHOLE_SENTENCE_MAX_SEGMENT_MS * 16 })
    }

    @Test
    fun `silence after a region never asks the second pass to invent another phrase`() {
        val engine = object : FakeEngine() {
            override fun refinePunctuated(samples: FloatArray): String {
                super.refinePunctuated(samples)
                return if (samples.any { it != 0f }) "有效语音" else "Yeah"
            }
        }
        val run = Run(engine)
        run.accept(pcm(128000)) // 8 s speech, then silence to the stop
        run.accept(pcm(16000, 0f))
        assertEquals("有效语音", run.finish())
        assertTrue(run.engine.refined.isNotEmpty())
        assertTrue(run.engine.refined.all { audio -> audio.any { it != 0f } })
    }

    @Test
    fun `a recording past five minutes keeps the text finalized at the pauses`() {
        val run = Run(FakeEngine(preview = "一句话", second = "一句话。"))
        repeat(31) { run.accept(pcm(10 * 16000)) }
        run.finish()
        assertTrue(run.transcripts.isEmpty())
        // Every region was finalized once at its cut; no re-read block ran.
        assertEquals(run.engine.finalizedSizes, run.engine.refined.map { it.size })
        assertEquals(31 * 10 * 16000, run.engine.refined.sumOf { it.size })
    }
}
