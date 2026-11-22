package com.feelime.ime

/** What one cyime recording needs from the recognizers: CyIME's
 *  LocalSpeechEngine for the streaming-preview + X-ASR case. Every call comes
 *  from the thread that drives [CyimeSession]. */
internal interface CyimeEngine {
    fun detector(): SpeechDetector

    /** Region audio for the streaming preview; returns its text so far. */
    fun accept(samples: FloatArray): String

    /** Ends the preview of the open region: the text as far as the stream
     *  heard it (CyIME's finishStream). */
    fun finishStream(): String

    /** X-ASR on a whole region or re-read block, cleaned the CyIME way
     *  (CyIME's refinePunctuated). Throws when the decode fails. */
    fun refinePunctuated(samples: FloatArray): String
}

/**
 * One cyime recording: a port of CyIME's LocalSpeechSession with whole-
 * sentence finalization (issue #120), on a single thread.
 *
 * Silero VAD opens and closes speech regions. While a region is spoken its
 * audio goes to the streaming preview ([CyimeEngine.accept]); at the region's
 * end X-ASR writes the region's text, which [onFinal] appends. A second pass
 * that heard less than half of the preview, or answered in another script,
 * leaves the preview (noise, not a correction). Because the second pass only
 * sees one pause segment, the mark it always ends with says nothing about the
 * sentence: pause marks are dropped while speaking, and when the input ends
 * the whole recording - VAD or not - is decoded once more in blocks cut at
 * real pauses. That result replaces everything through [onTranscript]; if it
 * is over budget, comes back empty or mostly empty, fails, or answers in
 * another script, the text finalized at the pauses stays and the region open
 * at stop keeps its preview (CyIME does not decode it twice).
 *
 * A second pass that throws at a pause ends the take after its preview has
 * been retracted: an unverified preview is never committed, as in CyIME.
 * Nothing is delivered once [abandoned] says so, including for a pass that
 * was still running.
 *
 * [onPartial] receives the preview of the region being spoken, which replaces
 * the previous one; it is void after every [onFinal] - which is also how a
 * region whose final text is empty takes its preview back.
 */
internal class CyimeSession(
    private val engine: CyimeEngine,
    private val onFinal: (String) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onTranscript: (String) -> Unit,
    /** True once the recording must not deliver anything anymore. */
    private val abandoned: () -> Boolean = { false },
    /** End-of-input re-read budget; past it the text finalized at the pauses stays.
     *  It decides whether the re-read's result is adopted: a decode that is
     *  already running cannot be interrupted. */
    private val wholeSessionBudgetMs: Long = WHOLE_SESSION_BUDGET_MS,
    /** Monotonic clock (ns); tests move it instead of sleeping. */
    private val nanoTime: () -> Long = System::nanoTime,
    /** Diagnostic lines holding transcript text; the caller decides where they go. */
    private val trace: (String) -> Unit = {},
) {
    private class Region(val id: Long, val samples: FloatArray, val preview: String)

    /** Everything shown: finalized regions plus the preview of the open one. */
    private val transcript = CyimeTranscript(keepMarks = true, pauseMarks = false)
    /** Text already appended through [onFinal]. */
    private var delivered = ""
    /** Preview last sent through [onPartial]. */
    private var displayed = ""
    private var regionId = 0L
    private var regionOpen = false
    /** The region open at stop: the re-read decodes the same audio, so it
     *  only keeps its preview when that re-read yields nothing. */
    private var pendingStop: Region? = null
    // Whole recording for the end-of-input re-read, VAD or not.
    private val sessionAudio = ArrayList<FloatArray>()
    private var sessionSamples = 0
    private var sessionOverflow = false
    private val sessionPauses = mutableListOf<Int>()
    /** VAD opened at least one region. None means nothing was said: the re-read
     *  does not run (X-ASR answers 「我。」 to near-silence). */
    private var heardSpeech = false

    private val segmenter = CyimeSegmenter(
        engine.detector(),
        onAudio = { samples ->
            if (!regionOpen) {
                regionOpen = true
                regionId += 1
            }
            publish(engine.accept(samples))
        },
        onEnd = { samples, boundary -> endRegion(samples, boundary) },
    )

    val isSpeaking: Boolean get() = segmenter.isSpeaking

    /** Feed a capture chunk. */
    fun accept(samples: FloatArray) {
        if (abandoned()) return
        if (!sessionOverflow) {
            if (sessionSamples + samples.size > WHOLE_SESSION_MAX_SAMPLES) {
                sessionOverflow = true
                sessionAudio.clear()
            } else {
                sessionAudio.add(samples)
                sessionSamples += samples.size
            }
        }
        segmenter.accept(samples)
    }

    /** End of input: closes the open region, then runs the re-read. */
    fun finishInput() {
        segmenter.finishInput()
        val whole = wholeSessionText()
        if (abandoned()) return
        if (whole != null) {
            onTranscript(whole)
        } else {
            // The re-read decided nothing: the stop region keeps its preview.
            pendingStop?.let { confirm(transcript.update(it.id, it.preview, SegmentBoundary.STOP)) }
        }
    }

    private fun publish(text: String) = publish(regionId, text, null)

    private fun publish(id: Long, text: String, boundary: SegmentBoundary?) {
        if (abandoned()) return
        val full = transcript.update(id, text, boundary)
        val preview = if (full.length > delivered.length) full.substring(delivered.length) else ""
        if (preview != displayed) {
            displayed = preview
            onPartial(preview)
        }
    }

    private fun confirm(full: String) {
        if (abandoned()) return
        // Regions close in order and only the last one changes, so the text
        // behind the last [onFinal] can only grow: deliver the difference.
        check(full.startsWith(delivered)) { "transcript shrank" }
        val delta = full.substring(delivered.length)
        if (delta.isNotBlank()) {
            onFinal(delta)
        } else if (displayed.isNotEmpty()) {
            // The region ended up empty (noise the second pass did not
            // confirm): nothing to append, but its preview has to go.
            onPartial("")
        }
        delivered = full
        // The consumer drops the preview at every final; the next one is new even if equal.
        displayed = ""
    }

    private fun retractPreview() {
        if (displayed.isNotEmpty() && !abandoned()) onPartial("")
        displayed = ""
    }

    private fun endRegion(samples: FloatArray, boundary: SegmentBoundary) {
        regionOpen = false
        heardSpeech = true
        // The region ends inside the current capture chunk, after at least 1 s of quiet.
        if (boundary == SegmentBoundary.PAUSE) sessionPauses.add(sessionSamples)
        val preview = engine.finishStream()
        publish(regionId, preview, boundary)
        val region = Region(regionId, samples, preview)
        if (boundary == SegmentBoundary.STOP && !sessionOverflow) pendingStop = region else finalizeRegion(region, boundary)
    }

    private fun finalizeRegion(region: Region, boundary: SegmentBoundary) {
        val refined = try {
            engine.refinePunctuated(region.samples)
        } catch (failure: Exception) {
            retractPreview()
            throw failure
        }
        // Chinese speech never comes back in kana or Hangul: such a second pass is dropped.
        val second = keepChinese(region.preview, refined)
        // A second pass that heard less than half of the shown words is noise, not a correction.
        val kept = secondPassLostText(region.preview, second)
        trace("region=${region.id} boundary=$boundary preview=[${region.preview}] second=[$second] keptPreview=$kept")
        confirm(transcript.update(region.id, if (kept) region.preview else second, boundary))
    }

    /** CyIME's wholeSessionText: the whole recording decoded in blocks cut at
     *  real pauses. Null keeps the text finalized at the pauses - also when a
     *  block fails (CyIME catches too) or comes back in another script. */
    private fun wholeSessionText(): String? {
        if (sessionOverflow || sessionSamples == 0 || !heardSpeech) return null
        val pcm = FloatArray(sessionSamples)
        var offset = 0
        sessionAudio.forEach { it.copyInto(pcm, offset); offset += it.size }
        val budgetEnd = nanoTime() + wholeSessionBudgetMs * 1_000_000
        fun expired() = abandoned() || nanoTime() > budgetEnd
        val chunks = wholeSessionChunks(sessionSamples, sessionPauses)
        val merged = try {
            val whole = CyimeTranscript(keepMarks = true)
            var id = 0L
            for ((start, end) in chunks) {
                if (expired()) return null
                val part = engine.refinePunctuated(pcm.copyOfRange(start, end))
                if (hasForeignScript(part)) return null
                whole.update(++id, part, SegmentBoundary.PAUSE)
            }
            if (expired()) return null
            whole.text()
        } catch (failure: Exception) {
            return null
        }
        // Compared against everything on screen, the stop region's preview included.
        val lost = secondPassLostText(transcript.text(), merged)
        trace("reread blocks=${chunks.size} lost=$lost text=[$merged]")
        return if (lost) null else merged.ifEmpty { null }
    }
}
