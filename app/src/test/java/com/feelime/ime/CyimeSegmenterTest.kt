package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The cyime segmenter's frame logic, ported from the segmenter half of
 *  CyIME's SpeechSegmentationTest so the port is guarded by the same cases. */
class CyimeSegmenterTest {
    /** Speech = any non-zero sample. */
    private class Detector : SpeechDetector {
        override fun speech(frame: FloatArray) = frame.any { it != 0f }
        override fun reset() {}
    }

    @Test
    fun `continuous speech has bounded regions without duplicated or missing samples`() {
        val sent = ArrayList<Float>()
        val closed = ArrayList<Float>()
        val boundaries = ArrayList<SegmentBoundary>()
        val s = CyimeSegmenter(
            Detector(),
            { a -> sent.addAll(a.toList()) },
            { a, b ->
                closed.addAll(a.toList())
                boundaries.add(b)
            },
            pauseMs = 600, maxSegmentMs = 1000, hardLimitMs = 3000,
        )
        val input = FloatArray(16000 * 11 + 117) { .05f + (it % 17) * .0001f }
        input.asList().chunked(937).forEach { s.accept(it.toFloatArray()) }
        s.finishInput()
        assertEquals(input.toList(), sent)
        assertEquals(sent, closed)
        assertTrue(boundaries.count { it == SegmentBoundary.LIMIT } >= 3)
        assertEquals(SegmentBoundary.STOP, boundaries.last())
    }

    @Test
    fun `natural pause ends a region and short final PCM is retained`() {
        val regions = mutableListOf<Pair<FloatArray, SegmentBoundary>>()
        val s = CyimeSegmenter(Detector(), { _ -> }, { a, b -> regions.add(a to b) }, pauseMs = 600)
        s.accept(FloatArray(16000) { .1f })
        s.accept(FloatArray(16000))
        s.accept(FloatArray(1117) { .2f })
        s.finishInput()
        assertEquals(2, regions.size)
        assertEquals(SegmentBoundary.PAUSE, regions[0].second)
        assertEquals(1117, regions[1].first.count { it == .2f })
        assertEquals(16000, regions[0].first.count { it == .1f })
    }

    @Test
    fun `silence does not become a phrase`() {
        var count = 0
        val s = CyimeSegmenter(Detector(), { _ -> count++ }, { _, _ -> count++ })
        s.accept(FloatArray(16000 * 20))
        s.finishInput()
        assertEquals(0, count)
    }

    @Test
    fun `VAD approved quiet speech is retained after a louder phrase`() {
        val sent = mutableListOf<Float>()
        val s = CyimeSegmenter(
            Detector(),
            { a -> sent.addAll(a.toList()) },
            { _, _ -> },
            pauseMs = 600,
        )
        val loud = FloatArray(16000) { .1f }
        val quiet = FloatArray(32000) { .00006f }
        s.accept(loud)
        s.accept(FloatArray(16000))
        s.accept(quiet)
        s.finishInput()
        assertEquals(quiet.size, sent.count { it == .00006f })
        assertEquals(loud.size, sent.count { it == .1f })
    }

    @Test
    fun `VAD only mode cannot open a silent region during trailing hangover`() {
        val regions = mutableListOf<FloatArray>()
        val detector = object : SpeechDetector {
            override fun speech(frame: FloatArray) = true
            override fun reset() {}
        }
        val s = CyimeSegmenter(detector, { _ -> }, { a, _ -> regions.add(a) }, maxSegmentMs = 1000, hardLimitMs = 3000)
        s.accept(FloatArray(94 * 512) { .1f })
        s.accept(FloatArray(16000))
        s.finishInput()
        assertEquals(1, regions.size)
    }

    @Test
    fun `detector history is cleared on real pauses but kept across forced cuts`() {
        var resets = 0
        val detector = object : SpeechDetector {
            override fun speech(frame: FloatArray) = frame.any { it != 0f }
            override fun reset() {
                resets++
            }
        }
        val s = CyimeSegmenter(detector, { _ -> }, { _, _ -> }, pauseMs = 600, maxSegmentMs = 1000, hardLimitMs = 3000)
        s.accept(FloatArray(94 * 512) { .1f }) // 3 s forced cut
        assertEquals(0, resets)
        s.accept(FloatArray(16000) { .001f })
        s.accept(FloatArray(16000))
        assertEquals(1, resets)
        s.finishInput()
        assertEquals(2, resets)
    }

    @Test
    fun `hard limit cannot use a padded stop tail to start a silent region`() {
        val regions = mutableListOf<FloatArray>()
        val segmenter = CyimeSegmenter(Detector(), { _ -> }, { pcm, _ -> regions.add(pcm) }, maxSegmentMs = 1000, hardLimitMs = 3000)
        // First forced cut at ceil(3000 ms * 16 / 512) frames, then a sub-frame silent tail.
        segmenter.accept(FloatArray(94 * 512) { .1f })
        segmenter.accept(FloatArray(73))
        segmenter.finishInput()
        assertEquals(1, regions.size)
        assertTrue(regions.single().all { it == .1f })
    }

    @Test
    fun `VAD hangover after a hard limit cannot turn low energy silence into speech`() {
        val regions = mutableListOf<FloatArray>()
        val hangover = object : SpeechDetector {
            override fun speech(frame: FloatArray) = true
            override fun reset() {}
        }
        val segmenter = CyimeSegmenter(hangover, { _ -> }, { pcm, _ -> regions.add(pcm) }, maxSegmentMs = 1000, hardLimitMs = 3000)
        segmenter.accept(FloatArray(94 * 512) { .1f })
        segmenter.accept(FloatArray(16000))
        segmenter.finishInput()
        assertEquals(1, regions.size)
    }

    @Test
    fun `new short speech after a forced cut and silence still reaches decoder`() {
        val regions = mutableListOf<FloatArray>()
        val segmenter = CyimeSegmenter(Detector(), { _ -> }, { pcm, _ -> regions.add(pcm) }, maxSegmentMs = 1000, hardLimitMs = 3000)
        segmenter.accept(FloatArray(94 * 512) { .1f })
        segmenter.accept(FloatArray(16000))
        segmenter.accept(FloatArray(4000) { .2f })
        segmenter.finishInput()
        assertEquals(2, regions.size)
        assertEquals(4000, regions[1].count { it == .2f })
        assertFalse(regions.any { region -> region.all { it == 0f } })
    }

    @Test
    fun `production parameters cut at 28 s on a short lull and hard at 30 s`() {
        var speech = true
        val detector = object : SpeechDetector {
            override fun speech(frame: FloatArray) = speech
            override fun reset() {}
        }
        val regions = mutableListOf<Pair<Int, SegmentBoundary>>()
        val s = CyimeSegmenter(detector, { _ -> }, { a, b -> regions.add(a.size to b) })
        s.accept(FloatArray(28 * 16000) { .1f })
        assertEquals("no lull yet: not cut", 0, regions.size)
        speech = false
        s.accept(FloatArray(1600))
        s.accept(FloatArray(1600))
        assertEquals("200 ms lull is shorter than the 256 ms wanted", 0, regions.size)
        s.accept(FloatArray(1600))
        assertEquals(1, regions.size)
        assertEquals(SegmentBoundary.PAUSE, regions[0].second)
        assertTrue(regions[0].first >= WHOLE_SENTENCE_MAX_SEGMENT_MS * 16)
        speech = true
        repeat(31) { s.accept(FloatArray(16000) { .1f }) }
        assertTrue(regions.toString(), regions.size >= 2)
        assertEquals(SegmentBoundary.LIMIT, regions[1].second)
        // The hard cut lands on the next 32 ms frame: at most 30 s + 512 samples.
        assertTrue(regions.toString(), regions[1].first <= (WHOLE_SENTENCE_MAX_SEGMENT_MS + 2000) * 16 + 512)
        s.finishInput()
        assertEquals(SegmentBoundary.STOP, regions.last().second)
    }

    @Test
    fun `detection gain lifts quiet speech for the VAD only and never attenuates`() {
        val level = SpeechDetectionLevel()
        val quiet = FloatArray(512) { .01f }
        // 0.2 peak target with a 16x cap: 0.01 would need 20x.
        assertEquals(.16f, level.process(quiet).maxOfOrNull { abs(it) }!!, 1e-6f)
        val normal = FloatArray(512) { .2f }
        assertSame(normal, level.process(normal))
        val loud = FloatArray(512) { .9f }
        assertSame(loud, level.process(loud))
        // One loud sound masks the next quiet frames only while its peak decays.
        assertSame(quiet, level.process(quiet))
        var lifted = false
        repeat(20) { if (level.process(quiet).maxOfOrNull { v -> abs(v) }!! > .01f) lifted = true }
        assertTrue(lifted)
    }
}
