package com.feelime.ime

import com.k2fsa.sherpa.onnx.Vad
import kotlin.math.abs
import kotlin.math.max

/** VAD decision for one 512-sample (32 ms) frame; wrapped so the state
 *  machine below is testable without sherpa. */
internal interface SpeechDetector {
    fun speech(frame: FloatArray): Boolean
    fun reset()
}

/** Bounded gain for the VAD only - recognizers always get the original PCM
 *  (CyIME's SpeechDetectionLevel): the 0.2 peak target with a 16x cap opens
 *  attenuated speech without lifting near-zero noise to full scale, and the
 *  peak decays 10 % per frame so one loud sound cannot mask the next phrase. */
internal class SpeechDetectionLevel {
    private var peak = 0f

    fun process(frame: FloatArray): FloatArray {
        peak = max(frame.maxOfOrNull { abs(it) } ?: 0f, peak * .9f)
        val gain = (TARGET / peak.coerceAtLeast(TARGET / 16f)).coerceIn(1f, 16f)
        return if (gain == 1f) frame else FloatArray(frame.size) { frame[it] * gain }
    }

    fun reset() {
        peak = 0f
    }

    private companion object {
        const val TARGET = .2f
    }
}

/** Silero VAD with CyIME's parameters (threshold .6, 64 ms silence / 150 ms
 *  speech minimum, 30 s max speech); the detector answers per 32 ms frame. */
internal class SileroSpeechDetector(private val vad: Vad) : SpeechDetector {
    private val level = SpeechDetectionLevel()

    override fun speech(frame: FloatArray): Boolean {
        vad.acceptWaveform(level.process(frame))
        val active = vad.isSpeechDetected()
        while (!vad.empty()) vad.pop()
        return active
    }

    override fun reset() {
        vad.reset()
        level.reset()
    }
}

internal enum class SegmentBoundary { PAUSE, LIMIT, STOP }

/**
 * Port of CyIME's SpeechSegmenter for the cyime engine: a region opens on the
 * first speech frame (carrying 1 s of pre-roll) and closes after
 * [pauseMs] of quiet, or at [maxSegmentMs] at the first short lull, hard at
 * [hardLimitMs]. Audio inside a region goes to [onAudio] (the streaming
 * preview); the whole region goes to [onEnd] (the X-ASR finalizer). Frames
 * outside regions are never decoded. Silence alone never opens a region.
 */
internal class CyimeSegmenter(
    private val detector: SpeechDetector,
    private val onAudio: (FloatArray) -> Unit,
    private val onEnd: (FloatArray, SegmentBoundary) -> Unit,
    private val pauseMs: Int = 1_000,
    private val maxSegmentMs: Int = 28_000,
    private val hardLimitMs: Int = 30_000,
) {
    private val preRoll = ArrayDeque<FloatArray>()
    private val audio = ArrayList<FloatArray>()
    private val pending = FloatArray(FRAME)
    private var pendingSize = 0
    private var samples = 0
    private var quietFrames = 0
    private var speaking = false

    val isSpeaking: Boolean get() = speaking

    /** Feed capture chunks of any size; frames are cut at 512 samples. */
    fun accept(input: FloatArray) {
        var offset = 0
        while (offset < input.size) {
            val count = minOf(FRAME - pendingSize, input.size - offset)
            input.copyInto(pending, pendingSize, offset, offset + count)
            offset += count
            pendingSize += count
            if (pendingSize == FRAME) {
                frame(pending.copyOf())
                pendingSize = 0
            }
        }
    }

    /** End of input: the open region, if any, closes with STOP. */
    fun finishInput() {
        if (pendingSize > 0) {
            frame(pending.copyOf(pendingSize))
            pendingSize = 0
        }
        if (speaking) finish(SegmentBoundary.STOP)
        preRoll.clear()
        detector.reset()
    }

    private fun frame(pcm: FloatArray) {
        // Only the VAD needs a full window. Do not invent PCM at stop or
        // feed padding into the next segment.
        val active = detector.speech(if (pcm.size == FRAME) pcm else pcm.copyOf(FRAME))
        // Exact digital silence cannot start a region during the VAD's
        // trailing hangover.
        val quiet = !active || pcm.all { it == 0f }
        if (!speaking) {
            preRoll.addLast(pcm)
            while (preRoll.size > PRE_ROLL_FRAMES) preRoll.removeFirst()
            if (quiet) return
            speaking = true
            quietFrames = 0
            for (part in preRoll) {
                audio.add(part)
                samples += part.size
                onAudio(part)
            }
            preRoll.clear()
        } else {
            audio.add(pcm)
            samples += pcm.size
            onAudio(pcm)
            quietFrames = if (quiet) quietFrames + 1 else 0
        }
        when {
            quietFrames * FRAME_MS >= pauseMs -> finish(SegmentBoundary.PAUSE)
            // Prefer a low-energy break near the cap before a forced cut.
            samples >= maxSegmentMs * 16 && quietFrames >= 8 -> finish(SegmentBoundary.PAUSE)
            samples >= hardLimitMs * 16 -> finish(SegmentBoundary.LIMIT)
        }
    }

    private fun finish(reason: SegmentBoundary) {
        val all = FloatArray(samples)
        var offset = 0
        audio.forEach { it.copyInto(all, offset); offset += it.size }
        onEnd(all, reason)
        audio.clear()
        preRoll.clear()
        samples = 0
        quietFrames = 0
        speaking = false
        // A real pause clears the VAD state so softer speech after it opens
        // a region on its own; a forced cut keeps it warm.
        if (reason == SegmentBoundary.PAUSE) detector.reset()
    }

    private companion object {
        const val FRAME = 512
        const val FRAME_MS = 32
        const val PRE_ROLL_FRAMES = 32
    }
}
