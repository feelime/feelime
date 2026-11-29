package com.feelime.ime

import kotlin.math.abs

/** Keep every sample while splitting final-only recordings at pauses or 20 s.
 * Each native decode stays bounded even when the user records for minutes. */
internal class AsrFinalOnlyBuffer(
    sampleRate: Int,
    private val maxSamples: Int = sampleRate * 20,
    private val pauseSamples: Int = sampleRate,
) {
    private val buffer = FloatSampleBuffer(maxSamples)
    private var quietSamples = 0

    init {
        require(maxSamples > 0 && pauseSamples > 0)
    }

    fun append(samples: FloatArray): List<FloatArray> {
        val complete = mutableListOf<FloatArray>()
        var offset = 0
        while (offset < samples.size) {
            val count = minOf(samples.size - offset, maxSamples - buffer.size)
            val block = samples.copyOfRange(offset, offset + count)
            buffer.append(block)
            for (sample in block) quietSamples = if (abs(sample) < .01f) quietSamples + 1 else 0
            offset += count
            if (buffer.size == maxSamples || quietSamples >= pauseSamples) {
                complete += takeAndClear()
            }
        }
        return complete
    }

    fun takeAndClear(): FloatArray {
        quietSamples = 0
        return buffer.takeAndClear()
    }
}
