package com.feelime.ime

/** Which recognizers a recording runs. DEFAULT is the shipped chain
 *  (streaming Zipformer preview with hotwords → Paraformer full-sentence
 *  correction → punctuation model). CYIME (issue #120) swaps the whole set
 *  for CyIME's: silero-VAD segmentation, a streaming Paraformer preview and
 *  the offline X-ASR transducer as the finalizer, which punctuates itself -
 *  no hotwords, no punctuation model. Kept as a parallel engine so the two
 *  can be compared on real speech. */
enum class AsrEngineKind(val value: String) {
    DEFAULT("default"),
    CYIME("cyime");

    companion object {
        const val CYIME_ROLE = "asr-cyime"
        val ROLES = listOf("asr-streaming", "asr-final", "punctuation")

        fun fromValue(value: String?): AsrEngineKind = entries.firstOrNull { it.value == value } ?: DEFAULT
    }
}

/** One immutable model choice for an entire recording. A downloaded optional
 * role becoming available, backend switch, or manifest revision invalidates
 * the cached recognizer chain before the next recording starts. */
internal data class AsrModelSnapshot(
    val backend: ModelBackend,
    val engine: AsrEngineKind,
    val roles: List<Role>,
) {
    data class Role(
        val name: String,
        val source: ModelSource?,
        val modelId: String?,
        val version: String?,
        val files: List<ModelFileSpec>,
    )

    fun sourceFor(role: String): ModelSource? = roles.firstOrNull { it.name == role }?.source

    /** The engine this recording can actually run: a selected CyIME set that
     *  is not installed falls back to DEFAULT (voice must keep working). */
    fun effectiveEngine(): AsrEngineKind {
        if (engine == AsrEngineKind.CYIME && sourceFor(AsrEngineKind.CYIME_ROLE) == null) {
            return AsrEngineKind.DEFAULT
        }
        return engine
    }

    /** The snapshot a chain built from this one is cached as, where [loaded]
     *  is the engine that really came up. A CyIME set that failed to load is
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
        else AsrModelSnapshot(backend, AsrEngineKind.DEFAULT, roles.filter { it.name in AsrEngineKind.ROLES })

    companion object {
        fun capture(
            backend: ModelBackend,
            manifest: ModelManifest,
            engine: AsrEngineKind = AsrEngineKind.DEFAULT,
            sourceFor: (String) -> ModelSource?,
        ): AsrModelSnapshot {
            // DEFAULT never touches the CyIME role: capturing it would
            // invalidate the warm chain whenever it is installed/removed.
            // CYIME captures both sets because it may fall back to DEFAULT.
            val names = if (engine == AsrEngineKind.CYIME) AsrEngineKind.ROLES + AsrEngineKind.CYIME_ROLE else AsrEngineKind.ROLES
            return AsrModelSnapshot(
                backend,
                engine,
                names.map { name ->
                    val spec = manifest.byRole(name)
                    Role(name, sourceFor(name), spec?.id, spec?.version, spec?.files?.toList().orEmpty())
                },
            )
        }
    }
}
