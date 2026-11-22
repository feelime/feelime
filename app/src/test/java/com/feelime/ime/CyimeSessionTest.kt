package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** One cyime recording end to end with fake recognizers. Ported from CyIME's
 *  session tests (SpeechSegmentationTest / WholeSessionRereadTest /
 *  NoisySecondPassTest) for the streaming-preview + X-ASR case; the consumer
 *  contract is feelime's: finals append, a partial replaces the preview of
 *  the region being spoken, a transcript replaces everything. */
class CyimeSessionTest {
    private open class FakeEngine(var preview: String = "预览", var second: String = "最终结果") : CyimeEngine {
        var streamSamples = 0
        /** Samples per finishStream call: one entry per region. */
        val finalizedSizes = mutableListOf<Int>()
        /** Every X-ASR input: each region at its end, then the re-read blocks. */
        val refined = mutableListOf<FloatArray>()
        var detector: SpeechDetector = object : SpeechDetector {
            override fun speech(frame: FloatArray) = frame.any { it != 0f }
            override fun reset() {}
        }
        /** The recording is abandoned from inside the second pass of a block this long. */
        var abandonAbove = Int.MAX_VALUE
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
            return second
        }
    }

    private class Run(val engine: FakeEngine, budgetMs: Long = WHOLE_SESSION_BUDGET_MS) {
        val finals = mutableListOf<String>()
        val partials = mutableListOf<String>()
        val transcripts = mutableListOf<String>()
        val session = CyimeSession(
            engine,
            onFinal = { finals += it },
            onPartial = { partials += it },
            onTranscript = { transcripts += it },
            abandoned = { engine.abandoned },
            wholeSessionBudgetMs = budgetMs,
        )

        fun accept(vararg chunks: FloatArray) = chunks.forEach(session::accept)

        fun finish(): String {
            session.finishInput()
            return text
        }

        /** What the consumer ends up with: the re-read's text, else the appended finals. */
        val text: String get() = transcripts.lastOrNull() ?: finals.joinToString("")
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
    fun `over budget keeps the text finalized at the pauses`() {
        val engine = object : FakeEngine(second = "段") {
            override fun refinePunctuated(samples: FloatArray): String {
                if (samples.size >= 4 * 16000) {
                    Thread.sleep(200)
                    return "太慢"
                }
                return super.refinePunctuated(samples)
            }
        }
        engine.detector = hearingDetector()
        val run = Run(engine, budgetMs = 50)
        run.accept(pcm(16000, .049f))
        run.accept(pcm(32000, .009f))
        run.accept(pcm(16000, .049f))
        assertEquals("段 段", run.finish())
        assertTrue(run.transcripts.isEmpty())
    }

    @Test
    fun `manual stop in noise keeps the preview when the whole re-read comes back nearly empty`() {
        val run = Run(FakeEngine(preview = "今天下午三点开会别迟到", second = "嗯。"))
        run.accept(pcm(48000)) // no pause at all, then the user stops
        assertEquals("今天下午三点开会别迟到", run.finish())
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
        assertEquals("我想吃饭了", run.finish())
    }

    @Test
    fun `a short noise preview is still cleared by an empty second pass`() {
        val run = Run(FakeEngine(preview = "嗯啊", second = ""))
        run.accept(pcm(16000))
        run.accept(pcm(32000, 0f))
        assertEquals("", run.finish())
        assertEquals(listOf<String>(), run.finals)
    }

    @Test
    fun `per pause an empty second pass no longer erases the preview`() {
        val run = Run(FakeEngine(preview = "今天下午三点开会", second = ""))
        run.accept(pcm(16000))
        run.accept(pcm(32000, 0f)) // a real pause ends the region
        assertEquals("今天下午三点开会", run.finish())
        assertFalse("the preview never disappears on screen", run.finals.contains(""))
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
    fun `abandoning during the re-read leaves no late result`() {
        val engine = FakeEngine(second = "迟到").apply { abandonAbove = 3 * 16000 }
        val run = Run(engine)
        run.accept(pcm(16000))
        run.accept(pcm(24000, 0f))
        run.accept(pcm(16000))
        assertEquals("迟到", run.finish()) // the region finalized before the abandon stays
        assertEquals(listOf<String>(), run.transcripts)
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
