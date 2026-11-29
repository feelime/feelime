package com.feelime.ime

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrFinalOnlyBufferTest {
    @Test fun recordingBeyond24SecondsKeepsAllSamplesIncludingOversizedChunks() {
        val input = FloatArray(47 * 100) { (it + 1).toFloat() }
        val buffer = AsrFinalOnlyBuffer(sampleRate = 100)
        val segments = buffer.append(input) + listOf(buffer.takeAndClear())
        assertEquals(listOf(2000, 2000, 700), segments.map { it.size })
        assertArrayEquals(input, segments.flatMap { it.toList() }.toFloatArray(), 0f)
    }

    @Test fun pauseSplitsAndStopDrainsTheLastUtterance() {
        val buffer = AsrFinalOnlyBuffer(sampleRate = 10)
        assertTrue(buffer.append(FloatArray(5) { 1f }).isEmpty())
        val complete = buffer.append(FloatArray(10))
        assertEquals(1, complete.size)
        assertEquals(15, complete.single().size)
        assertTrue(buffer.append(floatArrayOf(.5f, .6f)).isEmpty())
        assertArrayEquals(floatArrayOf(.5f, .6f), buffer.takeAndClear(), 0f)
        assertTrue(buffer.takeAndClear().isEmpty())
    }
}
