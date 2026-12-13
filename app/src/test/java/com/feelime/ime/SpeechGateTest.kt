package com.feelime.ime

import org.junit.Assert.*
import org.junit.Test

class SpeechGateTest {
    private fun filter(input: ShortArray): List<Short> {
        val output = mutableListOf<Short>()
        val gate = SpeechGate { if (it.first() == 9.toShort()) .9f else .05f }
        input.toList().chunked(1600).forEach { chunk ->
            gate.append(chunk.toShortArray()) { output.addAll(it.toList()) }
        }
        gate.finish { output.addAll(it.toList()) }
        return output
    }

    @Test fun ignoresNoiseAndIsolatedSpikes() {
        assertTrue(filter(ShortArray(512 * 24) { if (it / 512 == 8) 9 else 1 }).isEmpty())
    }

    @Test fun preRollAndPartialTailSurviveChunkBoundaries() {
        val input = ShortArray(512 * 8 + 133) { if (it >= 512 * 4) 9 else 2 }
        assertEquals(input.toList(), filter(input))
    }

    @Test fun pauseFeedsBoundedSilenceAndSpeechCanResume() {
        val voice = ShortArray(512 * 4) { 9 }
        val result = filter(voice + ShortArray(512 * 200) { 1 } + voice)
        assertEquals(voice.size * 2, result.count { it == 9.toShort() })
        assertEquals(82 * 512, result.count { it == 0.toShort() })
        assertTrue(result.size < 512 * 110)
    }
}
