package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrDiagnosticsTest {
    @Test fun wrappedFailureDoesNotExportMessagesOrTranscript() {
        val trace = AsrDiagnostics().apply {
            selected = AsrEngineKind.XASR
            actual = AsrEngineKind.DEFAULT
            mode = AsrRecognitionMode.FINAL_ONLY
            stage = AsrDiagnostics.Stage.FINAL_DECODE
        }
        val error = IllegalStateException("sensitive transcription", OutOfMemoryError("/private/model"))
        assertEquals("stage=FINAL_DECODE code=OUT_OF_MEMORY selected=xasr engine=default mode=final_only",
            trace.outcome(error, false))
    }

    @Test fun captureAndCancellationAreDistinct() {
        val trace = AsrDiagnostics().apply { stage = AsrDiagnostics.Stage.AUDIO_INPUT }
        for (code in listOf(AsrDiagnostics.Code.MIC_READ_FAILED, AsrDiagnostics.Code.AUDIO_QUEUE_FULL)) {
            val error = AsrDiagnostics.Failure(code, "private")
            assertTrue(trace.outcome(error, false).startsWith("stage=AUDIO_INPUT code=$code "))
            assertTrue(trace.outcome(error, true).startsWith("stage=END code=CANCELLED "))
        }
    }

    @Test fun noFinalIsNotAnEngineFailure() {
        val trace = AsrDiagnostics()
        assertTrue(trace.outcome(null, false).contains("code=STOPPED_BEFORE_LISTENING "))
        trace.listening = true
        assertTrue(trace.outcome(null, false).contains("code=NO_FINAL "))
        trace.producedFinal = true
        assertTrue(trace.outcome(null, false).contains("code=FINAL "))
    }

    @Test fun unknownCauseNeverUsesFreeText() {
        val trace = AsrDiagnostics()
        val missing = AsrDiagnostics.Failure(AsrDiagnostics.Code.MODEL_MISSING, "private")
        assertEquals("MODEL_MISSING", trace.failureCode(IllegalStateException("fallback", missing)))
        assertEquals("UNKNOWN_ERROR", trace.failureCode(RuntimeException("private")))
        assertEquals("LINKAGE_ERROR", trace.failureCode(UnsatisfiedLinkError("private")))
        assertEquals("PERMISSION_DENIED", trace.failureCode(SecurityException("private")))
    }
}
