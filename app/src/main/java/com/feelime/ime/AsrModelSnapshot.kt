package com.feelime.ime

/** Standard and X-ASR bilingual recognition chains. X-ASR's streaming and
 * sentence models both restore punctuation without a separate model. */
enum class AsrEngineKind(val value: String) {
    DEFAULT("default"),
    XASR("xasr"),
    TINYASR("tinyasr");

    val streamingRole: String get() = if (this == XASR) "asr-xasr-streaming" else "asr-streaming"
    val finalRole: String get() = if (this == XASR) "asr-xasr-final" else "asr-final"
    val punctuationRole: String get() = "punctuation"
    val intrinsicPunctuation: Boolean get() = this == XASR
    val streamingDirectory: String get() = if (this == XASR) "xasr-punct-streaming" else "asr-model"
    val finalDirectory: String get() = if (this == XASR) "xasr-punct-final" else "final-model"

    /** The roles a recording of this engine loads under [mode]. */
    fun rolesFor(mode: AsrRecognitionMode): List<String> = buildList {
        if (this@AsrEngineKind == TINYASR) return@buildList // Language selects the pack.
        if (mode.usesStreaming) add(streamingRole)
        if (mode.usesFinal) {
            add(finalRole)
            if (!intrinsicPunctuation) add(punctuationRole)
        }
    }

    companion object {
        /** DEFAULT's three roles, for the DefaultModelSet card. */
        val DEFAULT_ROLES = listOf("asr-streaming", "asr-final", "punctuation")

        fun fromValue(value: String?): AsrEngineKind = when (value) {
            // "cyime" is issue #120's old value, migrated to XASR.
            "tinyasr" -> TINYASR
            null, "xasr", "cyime" -> XASR
            else -> DEFAULT
        }
    }
}

/** How a recording runs, orthogonal to the engine: two-pass (streaming
 *  preview + whole-sentence final pass), streaming-only, or final-only. The
 *  last two let low-memory devices skip the unused recognition model. */
enum class AsrRecognitionMode(val value: String) {
    TWO_PASS("two_pass"),
    STREAMING_ONLY("streaming_only"),
    FINAL_ONLY("final_only");

    val usesStreaming: Boolean get() = this != FINAL_ONLY
    val usesFinal: Boolean get() = this != STREAMING_ONLY

    // A two-pass chain can still use streaming if the optional finalizer fails.
    fun isReady(streamingReady: Boolean, finalReady: Boolean): Boolean =
        if (this == FINAL_ONLY) finalReady else streamingReady

    companion object {
        /** A saved choice wins. An unset/automatic mode follows physical RAM. */
        fun forMemory(value: String?, totalBytes: Long): AsrRecognitionMode =
            entries.firstOrNull { it.value == value }
                ?: if (totalBytes >= 10L * 1024 * 1024 * 1024) TWO_PASS else FINAL_ONLY

        fun fromValue(value: String?): AsrRecognitionMode =
            entries.firstOrNull { it.value == value } ?: TWO_PASS
    }
}

/** One immutable model choice for an entire recording. A downloaded optional
 * role becoming available, backend switch, mode change, or manifest revision
 * invalidates the cached recognizer chain before the next recording starts. */
internal data class AsrModelSnapshot(
    val backend: ModelBackend,
    val engine: AsrEngineKind,
    val mode: AsrRecognitionMode,
    val roles: List<Role>,
    val language: String? = null,
) {
    data class Role(
        val name: String,
        val source: ModelSource?,
        val modelId: String?,
        val version: String?,
        val files: List<ModelFileSpec>,
    )

    fun sourceFor(role: String): ModelSource? = roles.firstOrNull { it.name == role }?.source

    /** The engine this recording can actually run: a selected XASR set that
     *  is missing any role it needs falls back to DEFAULT (voice must keep
     *  working). */
    fun effectiveEngine(): AsrEngineKind {
        if (engine == AsrEngineKind.XASR && engine.rolesFor(mode).any { sourceFor(it) == null }) {
            return AsrEngineKind.DEFAULT
        }
        return engine
    }

    /** The snapshot a chain built from this one is cached as, where [loaded]
     *  is the engine that really came up. A XASR set that failed to load is
     *  not cached under its own selection: the next recording retries it, so
     *  switching away and back, or a re-download, needs no other signal. A set
     *  that is merely not installed is cached as selected - there is nothing
     *  to retry until the snapshot changes.
     *
     *  The DEFAULT view is cut from this snapshot, not captured again: the
     *  fallback chain was loaded from the sources seen here, and a fresh
     *  capture might already list a model installed while the chain loaded. */
    fun cachedAs(loaded: AsrEngineKind): AsrModelSnapshot =
        if (loaded == effectiveEngine()) this
        else AsrModelSnapshot(
            backend, AsrEngineKind.DEFAULT, mode,
            roles.filter { it.name in AsrEngineKind.DEFAULT.rolesFor(mode) },
        )

    companion object {
        fun capture(
            backend: ModelBackend,
            manifest: ModelManifest,
            engine: AsrEngineKind = AsrEngineKind.DEFAULT,
            mode: AsrRecognitionMode = AsrRecognitionMode.TWO_PASS,
            sourceFor: (String) -> ModelSource?,
        ): AsrModelSnapshot {
            require(engine != AsrEngineKind.TINYASR) { "TinyASR requires a language" }
            // DEFAULT never touches the XASR roles: capturing them would
            // invalidate the warm chain whenever they are installed/removed.
            // XASR captures both sets because it may fall back to DEFAULT.
            val names = if (engine == AsrEngineKind.XASR) {
                (AsrEngineKind.DEFAULT.rolesFor(mode) + AsrEngineKind.XASR.rolesFor(mode)).distinct()
            } else {
                AsrEngineKind.DEFAULT.rolesFor(mode)
            }
            return AsrModelSnapshot(
                backend,
                engine,
                mode,
                names.map { name ->
                    val spec = manifest.byRole(name)
                    Role(name, sourceFor(name), spec?.id, spec?.version, spec?.files?.toList().orEmpty())
                },
            )
        }
    }
}
