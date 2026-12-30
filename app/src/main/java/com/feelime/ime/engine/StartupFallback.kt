package com.feelime.ime.engine

/** Both native adapters complete Start synchronously on the warmup executor.
 * Keep the first attempt private until one engine owns this session's revisions. */
internal class StartupFallback(
    private val schema: String?,
    private val primary: () -> TextEngine,
    private val alternate: () -> TextEngine?,
    private val notify: () -> Unit,
) : TextEngine {
    @Volatile private var active: TextEngine? = null
    private var started = false

    override fun schemaId() = active?.schemaId() ?: schema

    override fun beginWord(readLeft: () -> String, confirmed: String) {
        active?.beginWord(readLeft, confirmed)
    }

    override fun prepareLearning(event: EngineEvent) = active?.prepareLearning(event)

    @Synchronized
    override fun dispatch(request: EngineRequest, emit: (EngineEvent) -> Unit): DispatchAck {
        if (request.command != EngineCommand.Start) {
            return active?.dispatch(request, emit) ?: DispatchAck.Rejected(EngineCode.STALE_STAMP)
        }
        if (started) return DispatchAck.Rejected(EngineCode.STALE_STAMP)
        started = true
        val events = mutableListOf<EngineEvent>()
        fun tryStart(create: () -> TextEngine?): Boolean {
            var engine: TextEngine? = null
            val ready = try {
                engine = create() ?: return false
                events.clear()
                engine.dispatch(request) { events.add(it) } == DispatchAck.Accepted &&
                    events.lastOrNull()?.phase == Phase.READY
            } catch (_: Exception) {
                false
            } catch (_: LinkageError) {
                false
            }
            if (ready) active = engine
            else runCatching { engine?.dispatch(request.copy(command = EngineCommand.Close)) {} }
            return ready
        }
        if (!tryStart(primary)) {
            if (tryStart(alternate)) runCatching { notify() }
            else if (events.lastOrNull()?.phase != Phase.ERROR) {
                return DispatchAck.Rejected(EngineCode.ENGINE_INIT_FAILED)
            }
        }
        events.forEach(emit)
        return DispatchAck.Accepted
    }
}
