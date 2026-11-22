package com.feelime.ime

/** Which full-sentence model corrects a recording. Both engines share the
 *  streaming Zipformer preview (hotwords, short utterances, latency are
 *  tuned there). DEFAULT corrects with the bilingual Paraformer and then
 *  restores punctuation with a separate model. XASR (issue #120) corrects
 *  with the offline X-ASR transducer, which punctuates on its own - measured
 *  clearly better on zh/en mixed sentences, but silent on sub-second speech,
 *  where the engine keeps the streaming result instead. */
enum class AsrEngineKind(val value: String) {
    DEFAULT("default"),
    XASR("xasr");

    fun finalRole(): String = if (this == XASR) "asr-final-xasr" else "asr-final"

    /** null = no punctuation model is consulted (the final model
     *  punctuates itself). */
    fun punctuationRole(): String? = if (this == XASR) null else "punctuation"

    companion object {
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

    /** The engine this recording can actually run: a selected X-ASR whose
     *  final model is not installed falls back to DEFAULT (voice must keep
     *  working, and X-ASR without its model would also lose punctuation). */
    fun effectiveEngine(): AsrEngineKind {
        if (engine == AsrEngineKind.XASR && sourceFor(engine.finalRole()) == null) {
            return AsrEngineKind.DEFAULT
        }
        return engine
    }

    companion object {
        val ROLES = listOf("asr-streaming", "asr-final", "punctuation")
        val XASR_ROLES = listOf("asr-final-xasr")

        fun capture(
            backend: ModelBackend,
            manifest: ModelManifest,
            engine: AsrEngineKind = AsrEngineKind.DEFAULT,
            sourceFor: (String) -> ModelSource?,
        ): AsrModelSnapshot {
            // DEFAULT never touches the X-ASR roles: capturing them would
            // invalidate the warm chain whenever they are installed/removed.
            val names = if (engine == AsrEngineKind.XASR) ROLES + XASR_ROLES else ROLES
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
