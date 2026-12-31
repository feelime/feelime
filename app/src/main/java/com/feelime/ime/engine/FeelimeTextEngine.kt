package com.feelime.ime.engine

internal fun interface PinyinRanking {
    /** Return false for immediate statistical results, or publish exactly one index later. */
    fun submit(leftContext: String, choices: List<PinyinChoice>, publish: (Int) -> Unit): Boolean
}

/** A session owns its editing state. The native search caches only the unselected suffix. */
internal class FeelimeTextEngine @JvmOverloads constructor(
    decoder: CodeDecoder,
    ranking: PinyinRanking? = null,
    private val schema: String? = null,
) : TextEngine {
    override fun schemaId(): String? = schema

    private val context = decoder.wordContext
    override fun beginWord(readLeft: () -> String, confirmed: String) {
        val state = context ?: return
        val raw = readLeft()
        state.left = hanTail(raw)
        state.neuralLeft = neuralLeftTail(raw)
        state.confirmed = confirmed.takeIf { state.left.endsWith(it) }.orEmpty()
    }

    private val session = CodeSession(decoder, ranking)

    override fun prepareLearning(event: EngineEvent) = synchronized(session) { session.confirm(event) }

    // Cover the stamp and revision checks as well as the native handle.
    // A background Close and a delayed first-page result use the same monitor.
    override fun dispatch(request: EngineRequest, emit: (EngineEvent) -> Unit): DispatchAck =
        synchronized(session) { session.dispatch(request, emit) }
}

private class CodeSession(
    private val decoder: CodeDecoder,
    private val ranking: PinyinRanking?,
) : NativeTextEngine() {
    private var pending: Pair<Long, String>? = null

    fun confirm(event: EngineEvent): (() -> Unit)? {
        val selection = pending ?: return null
        if (selection.first != event.revision || event.revision != currentRevision()) return null
        pending = null
        val text = event.state.commit ?: return null
        return decoder.prepareLearning(selection.second, text)
    }

    private var keys = ""
    private var caret = 0
    private var implicitSeparator = -1
    private val selected = mutableListOf<PinyinChoice>()
    private var choices = emptyList<PinyinChoice>()
    private var extended: MutableList<PinyinChoice>? = null
    private var seen: MutableSet<Pair<Int, String>>? = null
    private var exhausted = true
    private var undoSelection = false
    private var page = 0
    private val shown = mutableMapOf<String, PinyinChoice>()
    private var generation = 0L
    private val offset get() = selected.sumOf { it.consumed }
    private val prefix get() = selected.joinToString("") { it.text }

    override fun startNative() = decoder.open()

    override fun closeNative() = decoder.close()

    // Only reached after spelling keys (including separators and scheme-specific
    // semicolons) have been handled. Paired quotes belong to this editor session.
    private var singleOpen = false
    private var doubleOpen = false

    private fun punctuation(key: Char): String = when (key) {
        ',' -> "，"
        '.' -> "。"
        '?' -> "？"
        '!' -> "！"
        ':' -> "："
        ';' -> "；"
        '\'' -> (if (singleOpen) "’" else "‘").also { singleOpen = !singleOpen }
        '"' -> (if (doubleOpen) "”" else "“").also { doubleOpen = !doubleOpen }
        '(' -> "（"
        ')' -> "）"
        '<' -> "《"
        '>' -> "》"
        '[' -> "「"
        ']' -> "」"
        '{' -> "『"
        '}' -> "』"
        '/', '\\' -> "、"
        '^' -> "……"
        '_' -> "——"
        '|' -> "·"
        else -> key.toString()
    }

    private fun refresh() {
        generation++
        page = 0
        shown.clear()
        decoder.wordContext?.prefix = hanTail(prefix)
        choices = decoder.query(keys.substring(offset))
        extended = null
        seen = null
        exhausted = choices.isEmpty()
    }

    private fun finish(text: String): String {
        undoSelection = false
        selected.clear()
        keys = ""
        caret = 0
        implicitSeparator = -1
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
        val needed = start + PAGE_SIZE + 1
        decoder.ensureChoices(needed)
        // Append after phrase injection, learning and any neural promotion.
        // Keep every published index stable across prefetch and backtracking.
        while (!exhausted && choices.size < needed) {
            val batch = decoder.moreChoices()
            if (batch.isEmpty()) {
                exhausted = true
                break
            }
            val output = extended ?: choices.toMutableList().also { extended = it; choices = it }
            // A label that consumes only the first syllable must not
            // hide a full commit with the same text, or vice versa.
            val existing = seen ?: output.mapTo(hashSetOf()) { it.consumed to it.text }.also { seen = it }
            batch.filterTo(output) { existing.add(it.consumed to it.text) }
        }
        val items = choices.subList(start, minOf(start + PAGE_SIZE, choices.size)).mapIndexed { i, value ->
            val id = stableCandidateId("feelime-$generation", page, i, value.text)
            shown[id] = value
            Candidate(id, value.text)
        }
        val display = prefix + decoder.display(keys.substring(offset))
        return EngineState(
            // The WebView keys its accumulated pages by rawInput. A partial choice
            // changes the displayed preedit, but not the original inputKeys.
            composing = display, rawInput = display, inputKeys = keys,
            displayComposing = prefix + decoder.visibleText(decoder.display(keys.substring(offset))),
            candidates = items, hasPreviousPage = page > 0,
            hasNextPage = start + items.size < choices.size, commit = commit,
            inputCaret = caret, preeditCaret = prefix.length + decoder.visibleText(keys.substring(offset, caret)).length,
        )
    }

    override fun handle(request: EngineRequest, emit: (EngineEvent) -> Unit): DispatchAck {
        pending = null
        val original = keys
        val before = generation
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
                if ((cp < 128 && decoder.accepts(cp.toChar())) ||
                    (cp == 39 && decoder.separator && keys.isNotEmpty())) {
                    if (keys.length == decoder.maxCodeLength && decoder.autoSelectUnique) {
                        commit = finish(choices.firstOrNull()?.text ?: keys)
                    }
                    // A selected alias is atomic. Otherwise picking ni then
                    // typing u changes Xni to Xniu instead of starting a new syllable.
                    val separate = !command.replay && cp != 39 && caret == keys.length &&
                        decoder.endsInPick(keys.substring(offset))
                    val insertion = if (separate) "'" + cp.toChar() else cp.toChar().toString()
                    val next = keys.substring(0, caret) + insertion + keys.substring(caret)
                    if (next.length > decoder.maxCodeLength || next.startsWith("'") || "''" in next ||
                        next.getOrNull(offset) == '\'') {
                        return DispatchAck.Rejected(EngineCode.INVALID_COMMAND)
                    }
                    undoSelection = false
                    if (separate) implicitSeparator = caret
                    else if (caret <= implicitSeparator) implicitSeparator = -1
                    keys = next
                    caret += insertion.length
                    refresh()
                    if (decoder.autoSelectUnique && keys.length == decoder.maxCodeLength) {
                        choices.singleOrNull()?.let { commit = finish(it.text) }
                    }
                } else {
                    val top = choices.firstOrNull()
                    val text = if (top == null) decoder.visibleText(keys.substring(offset))
                        else top.text + decoder.visibleText(keys.substring(offset + top.consumed))
                    val symbol = if (cp < 128) punctuation(cp.toChar()) else String(Character.toChars(cp))
                    commit = finish(prefix + text + symbol)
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
                    // Erasing the only key typed after a pick also removes
                    // its automatic separator. Keep explicit apostrophes.
                    if (caret == keys.length && caret == implicitSeparator + 1 && implicitSeparator >= offset) {
                        keys = keys.dropLast(1)
                        caret--
                    }
                    if (caret <= implicitSeparator) implicitSeparator = -1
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
                commit = if (top == null) finish((prefix + decoder.visibleText(keys.substring(offset))).ifEmpty { " " })
                    else select(top)
            }
            EngineCommand.EnterRaw -> if (keys.isNotEmpty()) commit = finish(decoder.visibleText(keys)) else consumed = false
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
                val target = if (command is EngineCommand.DeleteCandidate) {
                    shown[command.candidateId] ?: return staleRevision()
                } else choices.firstOrNull()
                if (target != null && decoder.forget(keys.substring(offset, offset + target.consumed)) { it == target.text }) {
                    refresh()
                    // A fresh dictionary search can produce the same text by composition.
                    emit(event(Phase.READY, state(null).copy(learnedDeleted = true)))
                    return DispatchAck.Accepted
                } else {
                    code = EngineCode.NOT_DELETABLE
                    consumed = false
                }
            }
            else -> return DispatchAck.Rejected(EngineCode.INVALID_COMMAND)
        }
        // The coordinator queues the next command until this event. Never
        // replace a displayed page, including on a late result after timeout.
        val firstChoice = choices.firstOrNull()
        val leftContext = neuralLeftTail((decoder.wordContext?.neuralLeft.orEmpty()) + prefix)
        val eligibleForRerank = firstChoice != null &&
            firstChoice.consumed == keys.length - offset &&
            (!firstChoice.single || (leftContext.isNotEmpty() && firstChoice.text.length >= 2))
        if (ranking != null && before != generation && commit == null && eligibleForRerank) {
            val full = choices.filter { it.consumed == keys.length - offset && it.score.isFinite() }
            val expected = currentRevision()
            if (full.size > 1 && ranking.submit(leftContext, full) { index ->
                synchronized(this) {
                    if (currentRevision() == expected) {
                        if (index in 1 until full.size) {
                            val best = full[index]
                            choices = listOf(best) + choices.filterNot { it === best }
                        }
                        emit(event(Phase.READY, state(null)))
                    }
                }
            }) return DispatchAck.Accepted
        }
        val result = event(Phase.READY, state(commit), consumed, code)
        if (commit != null && original.isNotEmpty() &&
            (request.command is EngineCommand.Choose || request.command == EngineCommand.Space)) {
            decoder.wordContext?.manual = request.command is EngineCommand.Choose
            pending = result.revision to original
        }
        emit(result)
        return DispatchAck.Accepted
    }

    private companion object {
        const val PAGE_SIZE = 5
    }
}
