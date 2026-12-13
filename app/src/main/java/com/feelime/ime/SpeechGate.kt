package com.feelime.ime

import java.util.ArrayDeque

/** 16 kHz mono. Delay five frames so a late speech onset can still keep the first consonant.
 * After speech, pass a short tail then clean silence for both recognizers' endpoint clocks.
 * A pause never stops the microphone. */
internal class SpeechGate(private val probability: (ShortArray) -> Float) {
    private val pending = ArrayDeque<ShortArray>()
    private val frame = ShortArray(512)
    private var used = 0
    private var tail = 0
    private var silence = 0
    private var hits = 0

    fun append(samples: ShortArray, emit: (ShortArray) -> Unit) {
        var offset = 0
        while (offset < samples.size) {
            val n = minOf(samples.size - offset, frame.size - used)
            samples.copyInto(frame, used, offset, offset + n)
            used += n
            offset += n
            if (used == frame.size) process(emit)
        }
    }

    fun finish(emit: (ShortArray) -> Unit) {
        if (used > 0) {
            frame.fill(0, used)
            process(emit)
        }
        pending.clear()
    }

    private fun process(emit: (ShortArray) -> Unit) {
        val score = probability(frame)
        val block = frame.copyOf(used)
        used = 0
        hits = if (score >= .5f) hits + 1 else 0
        if (hits >= 2 || (tail > 0 && score >= .35f)) {
            while (pending.isNotEmpty()) emit(pending.removeFirst())
            tail = 6
            silence = 82 // 2.624 s, covers the longest silence rule on both streaming engines.
        }
        if (tail > 0) {
            tail--
            emit(block)
        } else {
            pending.addLast(block)
            if (pending.size > 5) {
                val expired = pending.removeFirst()
                if (silence > 0) {
                    silence--
                    emit(ShortArray(expired.size))
                }
            }
        }
    }
}
