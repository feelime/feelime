package com.feelime.ime.engine

/** A session owns its editing state. The native search caches only the unselected suffix. */
internal class FeelimeTextEngine(private val decoder: PinyinDecoder) : NativeTextEngine() {
    private var keys = ""
    private var caret = 0
    private val selected = mutableListOf<PinyinChoice>()
    private var choices = emptyList<PinyinChoice>()
    private var undoSelection = false
    private var page = 0
    private val shown = mutableMapOf<String, PinyinChoice>()
    private var generation = 0L
    private val offset get() = selected.sumOf { it.consumed }
    private val prefix get() = selected.joinToString("") { it.text }

    @Synchronized
    override fun startNative() = decoder.open()

    @Synchronized
    override fun closeNative() = decoder.close()

    private fun refresh() {
        generation++
        page = 0
        shown.clear()
        choices = decoder.query(keys.substring(offset))
    }

    private fun finish(text: String): String {
        undoSelection = false
        selected.clear()
        keys = ""
        caret = 0
        refresh()
        return text
    }

    private fun select(choice: PinyinChoice): String? {
        undoSelection = true
        selected.add(choice)
        if (offset == keys.length) return finish(prefix)
        caret = keys.length
        refresh()
        return null
    }

    private fun state(commit: String?): EngineState {
        val start = page * PAGE_SIZE
        val items = choices.drop(start).take(PAGE_SIZE).mapIndexed { i, value ->
            val id = stableCandidateId("feelime-$generation", page, i, value.text)
            shown[id] = value
            Candidate(id, value.text)
        }
        val display = prefix + keys.substring(offset)
        return EngineState(
            composing = display, rawInput = keys, inputKeys = keys,
            candidates = items, hasPreviousPage = page > 0,
            hasNextPage = start + items.size < choices.size, commit = commit,
            inputCaret = caret, preeditCaret = prefix.length + caret - offset,
        )
    }

    @Synchronized
    override fun handle(request: EngineRequest, emit: (EngineEvent) -> Unit): DispatchAck {
        var commit: String? = null
        var consumed = true
        var code = EngineCode.OK
        when (val command = request.command) {
            EngineCommand.Close -> {
                close(emit)
                return DispatchAck.Accepted
            }
            EngineCommand.Reset -> finish("")
            is EngineCommand.Key -> {
                val cp = command.unicodeScalar
                if (cp !in 0..0x10ffff || cp in 0xd800..0xdfff || Character.isISOControl(cp)) {
                    return DispatchAck.Rejected(EngineCode.INVALID_COMMAND)
                }
                if (cp in 'a'.code..'z'.code || (cp == 39 && keys.isNotEmpty())) {
                    val next = keys.substring(0, caret) + cp.toChar() + keys.substring(caret)
                    if (next.length > 256 || next.startsWith("'") || "''" in next ||
                        next.getOrNull(offset) == '\'') {
                        return DispatchAck.Rejected(EngineCode.INVALID_COMMAND)
                    }
                    undoSelection = false
                    keys = next
                    caret++
                    refresh()
                } else {
                    val top = choices.firstOrNull()
                    val text = if (top == null) keys.substring(offset)
                        else top.text + keys.substring(offset + top.consumed)
                    commit = finish(prefix + text + String(Character.toChars(cp)))
                }
            }
            EngineCommand.Backspace -> when {
                keys.isEmpty() -> {
                    code = EngineCode.EMPTY_COMPOSING
                    consumed = false
                }
                selected.isNotEmpty() && (caret == offset || undoSelection) -> {
                    selected.removeAt(selected.lastIndex)
                    undoSelection = selected.isNotEmpty()
                    refresh()
                }
                caret > offset -> {
                    keys = keys.removeRange(caret - 1, caret)
                    caret--
                    if (keys.getOrNull(caret) == '\'' && (caret == offset || keys[caret - 1] == '\'')) {
                        keys = keys.removeRange(caret, caret + 1)
                    }
                    refresh()
                }
            }
            is EngineCommand.MovePreeditCursor -> {
                undoSelection = false
                caret = (caret.toLong() + command.steps).coerceIn(offset.toLong(), keys.length.toLong()).toInt()
                page = 0
            }
            EngineCommand.Space -> {
                val top = choices.firstOrNull()
                commit = if (top == null) finish((prefix + keys.substring(offset)).ifEmpty { " " })
                    else select(top)
            }
            EngineCommand.EnterRaw -> if (keys.isNotEmpty()) commit = finish(keys) else consumed = false
            is EngineCommand.Choose -> {
                // Prefetch advances the revision, so a tap may reference an earlier visible page.
                if (command.expectedRevision > currentRevision()) return staleRevision()
                commit = select(shown[command.candidateId] ?: return staleRevision())
            }
            is EngineCommand.PageNext, is EngineCommand.PagePrevious -> {
                val next = command is EngineCommand.PageNext
                val rev = if (command is EngineCommand.PageNext) command.expectedRevision
                    else (command as EngineCommand.PagePrevious).expectedRevision
                if (rev != currentRevision()) return staleRevision()
                val dest = page + if (next) 1 else -1
                if (dest < 0 || dest * PAGE_SIZE >= choices.size) {
                    code = EngineCode.PAGE_BOUNDARY
                    consumed = false
                } else page = dest
            }
            is EngineCommand.DeleteCandidate, EngineCommand.DeleteHighlighted -> {
                code = EngineCode.NOT_DELETABLE
                consumed = false
            }
            else -> return DispatchAck.Rejected(EngineCode.INVALID_COMMAND)
        }
        emit(event(Phase.READY, state(commit), consumed, code))
        return DispatchAck.Accepted
    }

    private companion object {
        const val PAGE_SIZE = 5
    }
}
