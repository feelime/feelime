package com.feelime.ime

/** Worker-local recording state. Only fixed codes and enum values enter the export. */
internal class AsrDiagnostics {
    enum class Stage { MODEL_SELECTION, MODEL_LOAD, HOTWORDS, MIC_START, AUDIO_INPUT, STREAM_DECODE, FINAL_DECODE, POST_PROCESS }
    enum class Code { MIC_READ_FAILED, AUDIO_QUEUE_FULL, MODEL_MISSING, MODEL_NOT_READY, XASR_FALLBACK }
    class Failure(val code: Code, message: String) : IllegalStateException(message)

    var stage = Stage.MODEL_SELECTION
    var selected: AsrEngineKind? = null
    var mode: AsrRecognitionMode? = null
    var actual: AsrEngineKind? = null
    var listening = false
    var producedFinal = false

    fun configuration() = "selected=${selected?.value ?: "unknown"} engine=${actual?.value ?: "none"} mode=${mode?.value ?: "unknown"}"

    fun outcome(failure: Throwable?, cancelled: Boolean): String {
        val code = when {
            cancelled -> "CANCELLED"
            failure != null -> failureCode(failure)
            !listening -> "STOPPED_BEFORE_LISTENING"
            !producedFinal -> "NO_FINAL"
            else -> "FINAL"
        }
        val at = if (failure != null && !cancelled) stage.name else "END"
        return "stage=$at code=$code ${configuration()}"
    }

    // JNI exceptions and nested causes may contain paths, hotwords or speech.
    // Never serialize their messages, class names or stack traces.
    fun failureCode(error: Throwable): String {
        var cause = error
        repeat(5) {
            when (val current = cause) {
                is Failure -> return current.code.name
                is OutOfMemoryError -> return "OUT_OF_MEMORY"
                is LinkageError -> return "LINKAGE_ERROR"
                is SecurityException -> return "PERMISSION_DENIED"
                is java.io.IOException -> return "IO_ERROR"
                is IllegalArgumentException -> return "INVALID_ARGUMENT"
            }
            cause = cause.cause ?: return if (cause is IllegalStateException) "INVALID_STATE" else "UNKNOWN_ERROR"
        }
        return "UNKNOWN_ERROR"
    }
}
