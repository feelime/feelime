package com.feelime.ime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingEditor : EditorPort {
    override fun requestWordLeft(wordStart: Int, deliver: (String) -> Unit) {
        deliver(textBeforeCursorWindow(24)?.text.orEmpty().takeLast(24))
    }

    val operations = mutableListOf<String>()
    var selection: String? = null
    var text = ""
    var caret = 0
    private var composingStart: Int? = null
    private var composingEnd = 0

    /** 仿真宿主选中段：非组合写入替换选中范围（Android 宿主语义，
     *  #85 恢复丢字反例用）。null=折叠。 */
    var selectedRange: IntRange? = null

    private fun replace(value: String, composing: Boolean) {
        val range = if (composing) null else selectedRange
        if (range != null) {
            text = text.substring(0, range.first) + value + text.substring(range.last + 1)
            caret = range.first + value.length
            selectedRange = null
            return
        }
        val start = composingStart ?: caret
        val end = if (composingStart != null) composingEnd else caret
        text = text.substring(0, start) + value + text.substring(end)
        caret = start + value.length
        composingStart = if (composing) start else null
        composingEnd = caret
    }

    override fun reopenComposing(start: Int, end: Int, word: String): Boolean {
        if (start !in 0..text.length || end !in start..text.length) return false
        operations.add("reopenComposing:$word")
        composingStart = start
        composingEnd = end
        replace(word, true)
        return true
    }
    var codePointDeleteSucceeds = true

    /** #85 三类宿主仿真：不答文本查询（xterm）/静默无效（true 但不删）。 */
    var answersTextQueries = true
    var surroundingDeleteWorks = true

    /** 生产窗口语义：取光标前最近 limitUnits 个 UTF-16 单位。
     *  maxWindowUnits 仿真 API 合约宿主的限量返回（还有更多文本却
     *  返回少于请求量）——补读也一样被钳，模型对齐生产端口。 */
    var maxWindowUnits = 256

    override fun textBeforeCursorWindow(limitUnits: Int): EditorPort.TextWindow? {
        if (!answersTextQueries) return null
        val units = minOf(maxWindowUnits, limitUnits)
        val from = maxOf(0, caret - units)
        var window = text.substring(from, caret)
        // 镜像 IC 端口的补读：起点劈开代理对时多要一个单位；宿主限量
        // 返回时补读同样被钳（拿不到高代理项），只接受严格 +1 的补读。
        if (window.isNotEmpty() && Character.isLowSurrogate(window.first()) && from > 0) {
            val widenedUnits = minOf(maxWindowUnits, limitUnits + 1, caret)
            if (widenedUnits == units + 1) window = text.substring(from - 1, caret)
        }
        return EditorPort.TextWindow(window.codePointCount(0, window.length), window.length >= limitUnits, window)
    }

    /** 仿真「宿主不回尾部查询」（连接降级），尾部核对跳过分支用。 */
    var textAfterCursorAnswers = true

    override fun textAfterCursorWindow(limitUnits: Int): EditorPort.TextWindow? {
        if (!answersTextQueries || !textAfterCursorAnswers) return null
        val units = minOf(maxWindowUnits, limitUnits)
        val to = minOf(text.length, caret + units)
        val window = text.substring(caret, to)
        return EditorPort.TextWindow(window.codePointCount(0, window.length), window.length >= limitUnits, window)
    }

    /** 仿真宿主字符版删除是否可用（码点版拒绝时的回退通道）。 */
    var charFallbackWorks = true

    /** 镜像生产端口的窗口语义删除：码点 API 优先；窗口对齐码点边界
     *  时字符版按 UTF-16 单位删（=窗口文本长度）；劈开代理对时禁止
     *  字符版回退（单位数≠实际跨度，会留孤高代理项）。 */
    override fun deleteSurrounding(window: EditorPort.TextWindow): Boolean {
        operations.add("deleteWindow:${window.codePoints}")
        val misaligned = window.text.isNotEmpty() && Character.isLowSurrogate(window.text.first())
        if (codePointDeleteSucceeds) {
            if (surroundingDeleteWorks) deleteCodePoints(window.codePoints)
            return true
        }
        if (misaligned || !charFallbackWorks) return false
        if (surroundingDeleteWorks) {
            text = text.removeRange(caret - window.text.length, caret)
            caret -= window.text.length
            composingStart = null
        }
        return true
    }

    override fun finishComposing() {
        composingStart = null
        operations.add("finishComposing")
    }

    override fun setComposing(text: String) {
        replace(text, true)
        operations.add("setComposing:$text")
    }

    override fun commitText(text: String) {
        replace(text, false)
        operations.add("commitText:$text")
    }

    var pairedCommitSupported = true
    var pairedCaretSupported = true
    var keepClosingSymbol = true
    var deferPairedSymbolCheck: (((Boolean?) -> Unit) -> Unit)? = null

    override fun verifyPairedSymbol(open: String, close: String, center: Int, onResult: (Boolean?) -> Unit) {
        val deferred = deferPairedSymbolCheck
        if (deferred != null) {
            deferred(onResult)
        } else {
            onResult(selectedRange == null && caret == center && center >= open.length &&
                text.startsWith(open + close, center - open.length))
        }
    }

    override fun commitPaired(open: String, close: String, start: Int): EditorPort.PairedCommit {
        if (!pairedCommitSupported) return EditorPort.PairedCommit.NOT_COMMITTED
        operations.add("commitPaired:$open$close")
        replace(if (keepClosingSymbol) open + close else open, false)
        if (!pairedCaretSupported) return EditorPort.PairedCommit.AT_END
        caret = start + open.length
        return EditorPort.PairedCommit.CENTERED
    }

    /** 模拟远程 IC 契约：setSelection 返回 true 只代表请求发出，宿主
     *  可能根本没执行（评审 P1 的触发条件）。 */
    var ignoreMoveCaret = false

    override fun moveCaret(position: Int): Boolean {
        if (!pairedCaretSupported || position !in 0..text.length) return false
        if (ignoreMoveCaret) {
            operations.add("moveCaretIgnored:$position")
            return true
        }
        operations.add("moveCaret:$position")
        caret = position
        selectedRange = null
        return true
    }

    /** 与生产端口同形：untracked 通道不进统计口径，记录单列。 */
    override fun commitTextUntracked(text: String) {
        replace(text, false)
        operations.add("commitUntracked:$text")
    }

    override fun selectedText(): String? = selection

    override fun deleteSurroundingCodePoints(count: Int): Boolean {
        operations.add("deleteCodePoints:$count")
        if (codePointDeleteSucceeds && surroundingDeleteWorks) deleteCodePoints(count)
        return codePointDeleteSucceeds
    }

    private fun deleteCodePoints(count: Int) {
        var cut = caret
        var left = minOf(count, text.codePointCount(0, caret))
        while (left > 0) {
            cut = text.offsetByCodePoints(cut, -1)
            left -= 1
        }
        text = text.removeRange(cut, caret)
        caret = cut
        // 宿主建模：删除跨过组合区时按「销毁型宿主」建模（Android
        // 合约也允许缩短保留——生产代码不依赖 span 存活与否：协调器
        // 在删除入口已自行清 composingActive 记账）。
        composingStart = null
    }

    /** 宿主 DEL 按码点删（Android 多数编辑器；代理对一次删两个
     *  单位）——P2「乐观减一」反例的宿主模型。 */
    var sendDeleteKeyDeletesCodePoint = false

    override fun sendDeleteKey() {
        if (sendDeleteKeyDeletesCodePoint && caret > 0) {
            val cut = text.offsetByCodePoints(caret, -1)
            text = text.removeRange(cut, caret)
            caret = cut
        } else if (caret > 0) {
            text = text.removeRange(caret - 1, caret)
            caret -= 1
        }
        operations.add("sendDeleteKey")
    }

    override fun performEditorAction() {
        operations.add("performEditorAction")
    }
}

/** Scriptable engine used to drive the coordinator's stamp/revision logic. */
class FakeEngine : TextEngine {
    var stamp: EngineStamp? = null
    var revision = 0L
    var composing = ""
    /** 分组键盘的显示串变换（真引擎由 RimeTextEngine 剥 X/vv）。 */
    var displayComposing: (String) -> String = { it }
    val requests = mutableListOf<EngineRequest>()
    var onStart: (EngineRequest, (EngineEvent) -> Unit) -> Unit = { request, emit ->
        emit(state(request.stamp, Phase.LOADING))
        emit(state(request.stamp, Phase.READY))
    }
    /** Scriptable Close (default: CLOSED + unbind). Tests inject an ERROR to
     *  exercise swap-abort paths. */
    var onClose: ((EngineRequest, (EngineEvent) -> Unit) -> Unit)? = null

    override fun dispatch(request: EngineRequest, emit: (EngineEvent) -> Unit): DispatchAck {
        requests.add(request)
        val bound = stamp
        if (request.command is EngineCommand.Start) {
            stamp = request.stamp
            revision = 0
            composing = ""
            onStart(request, emit)
            return DispatchAck.Accepted
        }
        if (bound == null || request.stamp != bound) return DispatchAck.Rejected(EngineCode.STALE_STAMP)
        when (val command = request.command) {
            is EngineCommand.RestoreWord -> {
                composing = command.word
                emit(state(request.stamp, Phase.READY, consumed = true, composing = composing))
            }
            is EngineCommand.Key -> {
                composing += command.unicodeScalar.toChar()
                emit(state(request.stamp, Phase.READY, consumed = true, composing = composing))
            }
            is EngineCommand.Backspace -> {
                if (composing.isEmpty()) {
                    emit(state(request.stamp, Phase.READY, code = EngineCode.EMPTY_COMPOSING, consumed = false))
                } else {
                    composing = composing.dropLast(1)
                    emit(state(request.stamp, Phase.READY, consumed = true, composing = composing))
                }
            }
            is EngineCommand.Space -> {
                val commit = if (composing.isEmpty()) " " else "$composing "
                composing = ""
                emit(state(request.stamp, Phase.READY, consumed = true, commit = commit))
            }
            is EngineCommand.Choose -> {
                val commit = "$composing "
                composing = ""
                emit(state(request.stamp, Phase.READY, consumed = true, commit = commit))
            }
            is EngineCommand.PageNext -> {
                if (command.expectedRevision != revision) {
                    return DispatchAck.Rejected(EngineCode.STALE_REVISION)
                }
                emit(state(request.stamp, Phase.READY, code = EngineCode.PAGE_BOUNDARY, consumed = false))
            }
            is EngineCommand.PagePrevious -> {
                if (command.expectedRevision != revision) {
                    return DispatchAck.Rejected(EngineCode.STALE_REVISION)
                }
                emit(state(request.stamp, Phase.READY, code = EngineCode.PAGE_BOUNDARY, consumed = false))
            }
            is EngineCommand.Close -> {
                val hook = onClose
                if (hook != null) {
                    hook(request, emit)
                } else {
                    emit(EngineEvent(request.stamp, ++revision, Phase.CLOSED, emptyState(), true, EngineCode.ENGINE_CLOSED))
                    stamp = null
                }
            }
            is EngineCommand.EnterRaw -> {
                val raw = composing
                composing = ""
                emit(state(request.stamp, Phase.READY, consumed = true, commit = raw.ifEmpty { null }))
            }
            is EngineCommand.Reset -> {
                composing = ""
                emit(state(request.stamp, Phase.READY, consumed = true))
            }
            else -> Unit
        }
        return DispatchAck.Accepted
    }

    fun state(
        stamp: EngineStamp,
        phase: Phase,
        code: EngineCode = EngineCode.OK,
        consumed: Boolean = true,
        commit: String? = null,
        composing: String = "",
    ): EngineEvent {
        revision += 1
        return EngineEvent(
            stamp, revision, phase,
            EngineState(
                composing, composing, emptyList(), false, false, commit,
                displayComposing = displayComposing(composing),
            ),
            consumed, code,
        )
    }

    fun emptyState() = EngineState("", "", emptyList(), false, false, null)
}

class TextInputCoordinatorTest {
    private lateinit var editor: RecordingEditor
    private lateinit var events: MutableList<EngineEvent>
    private lateinit var fake: FakeEngine
    private var asrGuardCalls = 0

    /** 联删的 150ms 超时块：显式收集，用例靠宿主回报驱动完成；
     *  不推进就只验证回报路径（联删状态随测试结束丢弃）。 */
    private val delayedBlocks = mutableListOf<() -> Unit>()

    private fun coordinator(): TextInputCoordinator {
        editor = RecordingEditor()
        events = mutableListOf()
        fake = FakeEngine()
        return TextInputCoordinator(
            editor = editor,
            listener = { events.add(it) },
            engineFactory = { _, _ -> fake },
            asrGuard = { asrGuardCalls += 1 },
            delayPoster = { _, block ->
                delayedBlocks.add(block)
                val cancel: () -> Unit = { delayedBlocks.remove(block); Unit }
                cancel
            },
        )
    }

    @Test
    fun learningRequiresAcceptedDeliveryAndRejectsOldEvents() {
        val target = RecordingEditor()
        var accepted = false
        val port = object : EditorPort by target {
            override fun takeLearningReceipt() = accepted.also { accepted = false }
        }
        val learned = mutableListOf<String?>()
        val engine = object : TextEngine by FakeEngine() {
            override fun prepareLearning(event: EngineEvent): () -> Unit = { learned.add(event.state.commit) }
        }
        val delivered = mutableListOf<EngineEvent>()
        val c = TextInputCoordinator(port, { delivered.add(it) }, { _, _ -> engine })
        c.onEditorStarted(false)
        c.selectMode(InputMode.PINYIN)
        c.key('a'.code)
        c.space()
        assertTrue(learned.isEmpty())
        c.key('b'.code)
        accepted = true
        c.space()
        assertEquals(listOf("b "), learned)
        val old = delivered.last { it.state.commit != null }
        accepted = true
        c.onEngineEvent(old)
        c.onEditorStarted(true)
        c.onEngineEvent(old)
        assertEquals(listOf("b "), learned)
    }

    @Test
    fun learningWaitsForConfirmedDeleteAndIgnoresStaleTimers() {
        val history = SelectionHistory(emptyMap<String, Long>(), { _, _, _ -> }, { 123L })
        val base = object : CodeDecoder {
            override fun open() {}
            override fun close() {}
            override fun query(keys: String) = listOf(PinyinChoice(keys.length, "天𠀀", 1.0, true))
        }
        val host = RecordingEditor().apply { sendDeleteKeyDeletesCodePoint = true }
        val port = object : EditorPort by host {
            override fun takeLearningReceipt() = true
        }
        val timers = mutableListOf<() -> Unit>()
        val c = TextInputCoordinator(port, {}, { _, _ ->
            FeelimeTextEngine(LearnedDecoder(base, "py") { history })
        }, delayPoster = { ms, run ->
            if (ms == 1500L) timers.add(run)
            val cancel: () -> Unit = {}
            cancel
        })
        c.onEditorStarted(false)
        c.selectMode(InputMode.PINYIN)
        fun commit() {
            val start = host.caret
            c.key('a'.code)
            c.space()
            assertEquals(start + 3, host.caret)
            c.onEditorSelectionChanged(start, start, host.caret, host.caret)
        }
        fun score() = history.snapshot()["py|a|天𠀀"]?.and(0xffffffffL) ?: 0L
        commit()
        val correctionEpoch = c.correctionEpoch()
        c.pageNext(0)
        c.pagePrevious(0)
        assertEquals(correctionEpoch, c.correctionEpoch())
        c.backspace()
        assertTrue(c.correctionEpoch() > correctionEpoch)
        c.onEditorSelectionChanged(3, 3, 1, 1)
        commit()
        timers.first()()
        assertEquals(0L, score())
        timers.last()()
        assertEquals(1024L, score())
        commit()
        c.backspace()
        c.backspace()
        c.onEditorSelectionChanged(7, 7, 4, 4)
        timers.last()()
        assertEquals(1024L, score())
        commit()
        c.backspace()
        // A host that never acknowledges DEL cannot cancel learning.
        timers.last()()
        assertEquals(2048L, score())
        c.onEditorSelectionChanged(7, 7, 5, 5)
        commit()
        c.onEditorStarted(true)
        assertEquals(3072L, score())
        timers.last()()
        assertEquals(3072L, score())
    }

    @Test
    fun delayedChoiceCannotOverwriteARestoreOrDeletion() {
        val history = SelectionHistory(emptyMap<String, Long>(), { _, _, _ -> }, { 123L })
        val old = checkNotNull(history.prepare("py|a", "啊"))
        history.replace(mapOf("py|a|啊" to (123L shl 32 or 2048L)))
        old()
        assertEquals(2048L, history.snapshot().values.single() and 0xffffffffL)
        val later = checkNotNull(history.prepare("py|a", "啊"))
        history.remove("py|a", "啊")
        later()
        assertTrue(history.snapshot().isEmpty())
    }

    private fun revisions() = events.map { it.revision }

    @Test
    fun pairedSymbolsCenterAndDeleteBothWithoutTouchingNeighboringText() {
        for ((open, close) in TextInputCoordinator.PAIRED_SYMBOLS) {
            val c = coordinator()
            // 表情占两个 UTF-16 单位，绝对选区不能误按码点计数。
            editor.text = "😀尾"
            editor.caret = 2
            c.onEditorStarted(false, initialSelectionStart = 2)
            editor.operations.clear()
            c.inputSymbol(open, isCurrent = { true }, canPair = { true })
            assertEquals("😀$open${close}尾", editor.text)
            assertEquals(3, editor.caret)
            c.onEditorSelectionChanged(2, 2, 3, 3)
            c.backspace()
            // 远程 IC 的 setSelection 返回 true 只代表请求发出：宿主确认
            // 光标落到右符号之后才允许连发两次 DEL（评审 P1）。
            c.onEditorSelectionChanged(3, 3, 4, 4)
            assertEquals("😀尾 [dbg text=${editor.text} caret=${editor.caret} ops=${editor.operations}]",
                "😀尾", editor.text)
            assertEquals(2, editor.caret)
            assertEquals(listOf("commitPaired:$open$close", "moveCaret:4", "sendDeleteKey", "sendDeleteKey"),
                editor.operations)
        }
    }

    @Test
    fun pairOwnershipSurvivesTypingInsideUntilTheCaretLeaves() {
        // 用户要求（2026-11-20）：（ 补成（），打 abc 变（abc），删掉 abc
        // 回到（），再退格要连右括号一起删。
        for (literal in listOf(true, false)) {
            editor = RecordingEditor()
            val delays = mutableListOf<() -> Unit>()
            val c = TextInputCoordinator(editor, {}, { _, _ -> DirectTextEngine() },
                delayPoster = { _, block ->
                    delays.add(block)
                    val cancel: () -> Unit = { delays.remove(block); Unit }
                    cancel
                })
            c.onEditorStarted(false)
            c.inputSymbol("（", isCurrent = { true }, canPair = { true })
            c.onEditorSelectionChanged(0, 0, 1, 1)
            var caret = 1
            for (ch in listOf('a', 'b', 'c')) {
                if (literal) c.pasteExternal(ch.toString()) else c.key(ch.code)
                caret += 1
                c.onEditorSelectionChanged(caret - 1, caret - 1, caret, caret)
            }
            assertEquals("（abc）", editor.text)
            repeat(3) {
                c.backspace()
                caret -= 1
                c.onEditorSelectionChanged(caret + 1, caret + 1, caret, caret)
            }
            assertEquals("（）", editor.text)
            assertEquals(1, editor.caret)
            val delBefore = editor.operations.count { it == "sendDeleteKey" }
            c.backspace()
            // 光标回到中间：联删（宿主确认移位后连发两次 DEL）。
            assertEquals(listOf("moveCaret:2"), editor.operations.filter { it.startsWith("moveCaret") })
            c.onEditorSelectionChanged(1, 1, 2, 2)
            assertEquals("", editor.text)
            assertEquals(0, editor.caret)
            assertEquals(2, editor.operations.count { it == "sendDeleteKey" } - delBefore)
        }
    }

    @Test
    fun rapidBackspacesInsidePairDoNotBypassJointDelete() {
        // codex 评审 P2：(a b c|) 连删三次时宿主回声还没到，第二次退格
        // 的预测位置仍是旧的——对内分支必须自行推进，否则退到中间后
        // 按普通单删绕过联删，留下 "|)"。
        val c = coordinator()
        c.onEditorStarted(false)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.pasteExternal("abc")
        assertEquals("(abc)", editor.text)
        // 三次退格之间完全不投递宿主回声。
        repeat(3) { c.backspace() }
        // 回声随后按序补齐：DEL1 的回报晚于 DEL2/3 的按键，落在最近
        // 一次删除标记之外——范围必须覆盖在途删除，不能清掉归属。
        c.onEditorSelectionChanged(4, 4, 3, 3)
        c.onEditorSelectionChanged(3, 3, 2, 2)
        c.onEditorSelectionChanged(2, 2, 1, 1)
        assertEquals("()", editor.text)
        assertEquals(1, editor.caret)
        val delBefore = editor.operations.count { it == "sendDeleteKey" }
        c.backspace()
        assertEquals(listOf("moveCaret:2"), editor.operations.filter { it.startsWith("moveCaret") })
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
        assertEquals(0, editor.caret)
        assertEquals(2, editor.operations.count { it == "sendDeleteKey" } - delBefore)
    }

    @Test
    fun lateTypingEchoDoesNotDropThePendingInsideDelete() {
        // codex 评审 P2：键入 a、紧跟退格，宿主先回 a 的迟到回声再回
        // DEL 回声——旧实现会在这里清掉「对内删除」标记，DEL 回声就
        // 成了外部编辑，成对归属丢失。
        val c = coordinator()
        c.onEditorStarted(false)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.key('a'.code)
        c.backspace()
        c.onEditorSelectionChanged(1, 1, 2, 2)
        c.onEditorSelectionChanged(2, 2, 1, 1)
        assertEquals("()", editor.text)
        val delBefore = editor.operations.count { it == "sendDeleteKey" }
        c.backspace()
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
        assertEquals(0, editor.caret)
        assertEquals(2, editor.operations.count { it == "sendDeleteKey" } - delBefore)
    }

    @Test
    fun emptyingFrenchCompositionInsidePairKeepsOwnership() {
        // codex 评审 P2：法语/俄语的组合串是编辑器 span，退格删空走
        // expectReplacement(0)——删的是对里的内容，不算离开这一对。
        val c = coordinator()
        c.onEditorStarted(false)
        c.selectMode(InputMode.FRENCH)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.key('q'.code)
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("(q)", editor.text)
        c.backspace()
        assertEquals("()", editor.text)
        assertEquals(1, editor.caret)
        val delBefore = editor.operations.count { it == "sendDeleteKey" }
        c.backspace()
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
        assertEquals(0, editor.caret)
        assertEquals(2, editor.operations.count { it == "sendDeleteKey" } - delBefore)
    }

    @Test
    fun insideDeleteMarkerDoesNotLeakIntoTheNextPair() {
        // codex 评审 P2：对内删除标记的生命周期绑在成对记录上，换会话
        // 后不能拿旧标记保住新的一对。2026-11-21：新一对的归属来自新
        // 记录本身，「多余回声」不再清记录——但联删仍必须走宿主核对
        // （两阶段：先移光标、确认后才连发 DEL）。
        val c = coordinator()
        c.onEditorStarted(false)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.pasteExternal("abc")
        c.backspace()
        assertEquals("(ab)", editor.text)
        // 新编辑会话（新输入框）：成对记录与标记一起清零。
        editor.text = ""
        editor.caret = 0
        c.onEditorStarted(false)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        assertEquals("()", editor.text)
        // 多余回声不清记录，但也不跳过核对：退格先移光标等宿主确认。
        c.onEditorSelectionChanged(1, 1, 1, 1)
        c.backspace()
        assertEquals("()", editor.text)
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
    }

    @Test
    fun codePointHostDeletesStillReachJointDelete() {
        // codex 复审 P2：乐观减一只按一个 UTF-16 单位算；宿主按码点删
        // emoji 时预测偏高，下一次退格会跳过中间判定直接删左括号。有
        // 未确认删除时改用宿主文本核对裁决。
        val c = coordinator()
        c.onEditorStarted(false)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        editor.sendDeleteKeyDeletesCodePoint = true
        c.pasteExternal("😀")
        assertEquals("(😀)", editor.text)
        c.backspace()
        assertEquals("()", editor.text)
        assertEquals(1, editor.caret)
        val delBefore = editor.operations.count { it == "sendDeleteKey" }
        c.backspace()
        assertEquals(listOf("moveCaret:2"), editor.operations.filter { it.startsWith("moveCaret") })
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
        assertEquals(0, editor.caret)
        assertEquals(2, editor.operations.count { it == "sendDeleteKey" } - delBefore)
    }

    @Test
    fun staleDeleteEchoDoesNotRegressThePrediction() {
        // codex 复审 P2：三连删后只有第一笔的旧回声先到，不能把预测从
        // 中间推回 3，否则下一次退格按普通单删删掉左括号。
        val c = coordinator()
        c.onEditorStarted(false)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.pasteExternal("abc")
        repeat(3) { c.backspace() }
        assertEquals("()", editor.text)
        c.onEditorSelectionChanged(4, 4, 3, 3)
        val delBefore = editor.operations.count { it == "sendDeleteKey" }
        c.backspace()
        assertEquals(listOf("moveCaret:2"), editor.operations.filter { it.startsWith("moveCaret") })
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
        assertEquals(2, editor.operations.count { it == "sendDeleteKey" } - delBefore)
    }

    @Test
    fun hostCaretMovesAfterTheDeleteBatchKeepOwnershipUntilVerified() {
        // 2026-11-21 语义调整（用户报告删除不成对）：宿主回报的纯选区
        // 变化（点按/方向键）不再清成对记录——之前只认删除回声，点一下
        // 再删回中间就丢了归属。联删安全性改由两阶段宿主文本核对兜底：
        // 文本/光标对不上就退回普通退格（见 hostIgnoresTheCaretMove 与
        // keepClosingSymbol 用例）。
        val c = coordinator()
        c.onEditorStarted(false)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.pasteExternal("abc")
        for (p in 4 downTo 2) {
            c.backspace()
            c.onEditorSelectionChanged(p, p, p - 1, p - 1)
        }
        assertEquals("()", editor.text)
        editor.caret = 2
        c.onEditorSelectionChanged(1, 1, 2, 2)   // 移到右符号之后
        editor.caret = 1
        c.onEditorSelectionChanged(2, 2, 1, 1)   // 点回中间
        c.backspace()
        // 核对通过 → 两阶段联删（先移光标，宿主确认后连发两次 DEL）。
        assertEquals(listOf("moveCaret:2"), editor.operations.filter { it.startsWith("moveCaret") })
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
    }

    @Test
    fun cancellingPinyinCompositionKeepsPairOwnership() {
        // codex 复审 P2：拼音组合只在键盘 UI，取消/重写组合对宿主是
        // 空操作，不该把成对归属作废。
        val cancel = coordinator()
        cancel.onEditorStarted(false)
        cancel.selectMode(InputMode.PINYIN)
        cancel.inputSymbol("(", isCurrent = { true }, canPair = { true })
        cancel.onEditorSelectionChanged(0, 0, 1, 1)
        cancel.key('a'.code)
        cancel.clearComposing(true)
        assertEquals("()", editor.text)
        cancel.backspace()
        cancel.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)

        val rewrite = coordinator()
        rewrite.onEditorStarted(false)
        rewrite.selectMode(InputMode.PINYIN)
        rewrite.inputSymbol("(", isCurrent = { true }, canPair = { true })
        rewrite.onEditorSelectionChanged(0, 0, 1, 1)
        rewrite.key('a'.code)
        rewrite.setComposition("b")
        rewrite.backspace()
        assertEquals("()", editor.text)
        rewrite.backspace()
        rewrite.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
    }

    @Test
    fun modeSwitchDoesNotDropPairOwnership() {
        // 用户实测（2026-11-20）：中文里打 （ → （），切英文打 abc 变成
        // （abc），删回 （）后最后一个退格要把右括号一起删。切模式只换
        // 引擎，宿主文本没变，成对归属不能丢。
        val c = coordinator()
        c.onEditorStarted(false)
        c.selectMode(InputMode.PINYIN)
        c.inputSymbol("（", isCurrent = { true }, canPair = { true })
        assertEquals("（）", editor.text)
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.selectMode(InputMode.DIRECT)
        assertEquals("（）", editor.text)
        c.pasteExternal("abc")
        assertEquals("（abc）", editor.text)
        repeat(3) { c.backspace() }
        assertEquals("（）", editor.text)
        assertEquals(1, editor.caret)
        val delBefore = editor.operations.count { it == "sendDeleteKey" }
        c.backspace()
        assertEquals(listOf("moveCaret:2"), editor.operations.filter { it.startsWith("moveCaret") })
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
        assertEquals(0, editor.caret)
        assertEquals(2, editor.operations.count { it == "sendDeleteKey" } - delBefore)
    }

    @Test
    fun nestedPairsDeleteInnerThenOuter() {
        // 用户实测（2026-11-20）："" 里再打 ' 得到 "''"，删掉内层后两个
        // 引号还在；再退格要连外层一起删。中文 （“”） 同理。
        val quote = coordinator()
        quote.onEditorStarted(false)
        quote.inputSymbol("\"", isCurrent = { true }, canPair = { true })
        assertEquals("\"\"", editor.text)
        quote.onEditorSelectionChanged(0, 0, 1, 1)
        quote.inputSymbol("'", isCurrent = { true }, canPair = { true })
        assertEquals("\"''\"", editor.text)
        quote.onEditorSelectionChanged(1, 1, 2, 2)
        quote.backspace()
        quote.onEditorSelectionChanged(2, 2, 3, 3)
        assertEquals("\"\"", editor.text)
        assertEquals(1, editor.caret)
        quote.onEditorSelectionChanged(3, 3, 1, 1)
        // 内层删净后外层归属恢复：再退格整对删除。
        val delBefore = editor.operations.count { it == "sendDeleteKey" }
        quote.backspace()
        quote.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
        assertEquals(0, editor.caret)
        assertEquals(2, editor.operations.count { it == "sendDeleteKey" } - delBefore)

        // 同形嵌套：连续打两个 " 得到 """"，两次联删删净。
        val same = coordinator()
        same.onEditorStarted(false)
        same.inputSymbol("\"", isCurrent = { true }, canPair = { true })
        same.onEditorSelectionChanged(0, 0, 1, 1)
        same.inputSymbol("\"", isCurrent = { true }, canPair = { true })
        assertEquals("\"\"\"\"", editor.text)
        same.onEditorSelectionChanged(1, 1, 2, 2)
        same.backspace()
        same.onEditorSelectionChanged(2, 2, 3, 3)
        assertEquals("\"\"", editor.text)
        same.onEditorSelectionChanged(3, 3, 1, 1)
        same.backspace()
        same.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)

        // 中文全角：（）里再打 “” 。
        val cn = coordinator()
        cn.onEditorStarted(false)
        cn.inputSymbol("（", isCurrent = { true }, canPair = { true })
        cn.onEditorSelectionChanged(0, 0, 1, 1)
        cn.inputSymbol("“", isCurrent = { true }, canPair = { true })
        assertEquals("（“”）", editor.text)
        cn.onEditorSelectionChanged(1, 1, 2, 2)
        cn.backspace()
        cn.onEditorSelectionChanged(2, 2, 3, 3)
        assertEquals("（）", editor.text)
        cn.onEditorSelectionChanged(3, 3, 1, 1)
        cn.backspace()
        cn.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
    }

    @Test
    fun caretMoveBeforeThePairDiscardsPairOwnership() {
        // 边界（2026-11-21 语义调整后）：光标移到左符号之前才算离开
        // 这一对，记录作废；移回中间也不再联删。
        val c = coordinator()
        c.onEditorStarted(false)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.onEditorSelectionChanged(1, 1, 0, 0)
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.backspace()
        assertEquals(")", editor.text)
        assertEquals(1, editor.operations.count { it == "sendDeleteKey" })
    }

    @Test
    fun swipeDeleteUsesSingleDeleteAndClearsPairOwnership() {
        val c = coordinator()
        editor.text = "a"
        editor.caret = 1
        c.onEditorStarted(false, initialSelectionStart = 1)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.gestureBackspace(1)
        assertEquals("a)", editor.text)
        c.backspace()
        assertEquals(")", editor.text)
        assertEquals(2, editor.operations.count { it == "sendDeleteKey" })
    }

    @Test
    fun pairedSymbolFallsBackWithSelectionSensitiveEditorOrDisabledRoute() {
        val selection = coordinator()
        editor.text = "abc"
        editor.selectedRange = 1..1
        selection.onEditorStarted(false, initialSelectionStart = 1, initialSelectionEnd = 2)
        selection.inputSymbol("[", isCurrent = { true }, canPair = { true })
        assertEquals("a[c", editor.text)

        val unknown = coordinator()
        unknown.onEditorStarted(false, initialSelectionStart = -1)
        unknown.inputSymbol("[", isCurrent = { true }, canPair = { true })
        assertEquals("[", editor.text)

        val sensitive = coordinator()
        sensitive.onEditorStarted(true)
        sensitive.inputSymbol("[", isCurrent = { true }, canPair = { true })
        assertEquals("[", editor.text)

        // 开关关闭或服务排除了当前输入目标时，走相同的字面路径。
        val disabled = coordinator()
        disabled.onEditorStarted(false)
        disabled.inputSymbol("[", isCurrent = { true }, canPair = { false })
        assertEquals("[", editor.text)
    }

    @Test
    fun pairedSymbolFallsBackDuringCompositionAndConsumedBackspaceDoesNotDeleteEditorText() {
        val c = coordinator()
        c.onEditorStarted(false)
        c.selectMode(InputMode.PINYIN)
        c.key('n'.code)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        assertEquals("n(", editor.text)
        c.inputSymbol("[", isCurrent = { true }, canPair = { true })
        c.key('n'.code)
        c.backspace()
        assertEquals("n([]", editor.text)
        assertFalse(editor.operations.contains("sendDeleteKey"))
    }

    @Test
    fun pairedSymbolCatalogCoversBothGroupsAndQuotes() {
        val opens = TextInputCoordinator.PAIRED_CN_OPEN + TextInputCoordinator.PAIRED_EN_OPEN
        assertEquals(opens.size, opens.toSet().size)
        assertEquals(opens.toSet(), TextInputCoordinator.PAIRED_SYMBOLS.keys)
        assertEquals("”", TextInputCoordinator.PAIRED_SYMBOLS["“"])
        assertEquals("’", TextInputCoordinator.PAIRED_SYMBOLS["‘"])
        assertEquals("\"", TextInputCoordinator.PAIRED_SYMBOLS["\""])
        assertEquals("'", TextInputCoordinator.PAIRED_SYMBOLS["'"])
        assertEquals("］", TextInputCoordinator.PAIRED_SYMBOLS["［"])
        assertEquals("｝", TextInputCoordinator.PAIRED_SYMBOLS["｛"])
    }

    @Test
    fun quotesPairWithTheirClosingHalf() {
        editor = RecordingEditor()
        val c = TextInputCoordinator(editor, {}, { _, _ -> DirectTextEngine() })
        c.onEditorStarted(false)
        c.inputSymbol("“", isCurrent = { true }, canPair = { true })
        assertEquals("“”", editor.text)
        c.inputSymbol("\"", isCurrent = { true }, canPair = { true })
        assertEquals("“\"\"”", editor.text)
    }

    @Test
    fun ownSelectionEchoRestoresTrustAfterUntrackedMutation() {
        editor = RecordingEditor()
        val c = TextInputCoordinator(editor, {}, { _, _ -> DirectTextEngine() })
        c.onEditorStarted(false)
        // 硬件键/滑删等不可预测编辑：位置不可信。
        c.onUntrackedEditorMutation()
        c.inputSymbol("（", isCurrent = { true }, canPair = { true })
        assertEquals("（", editor.text)
        c.onEditorSelectionChanged(0, 0, 1, 1)
        // 自身提交回声与预测一致：位置证据恢复，下一对正常补全。
        editor.operations.clear()
        c.key('a'.code)
        c.onEditorSelectionChanged(1, 1, 2, 2)
        c.inputSymbol("（", isCurrent = { true }, canPair = { true })
        assertEquals("（a（）", editor.text)
        assertTrue(editor.operations.contains("commitPaired:（）"))
    }

    @Test
    fun lateEchoFromBeforeAnUntrackedEditDoesNotRestoreTrust() {
        editor = RecordingEditor()
        val c = TextInputCoordinator(editor, {}, { _, _ -> DirectTextEngine() })
        c.onEditorStarted(false)
        c.key('a'.code)
        // 滑删把 a 删掉、光标回 0：位置不再可信。
        c.gestureBackspace(1)
        assertEquals("", editor.text)
        // 'a' 提交的迟到回声到了：坐标命中旧预期，但它是不可预测编辑
        // 之前登记的证据——不能拿来恢复可信（codex 评审 P1 反例）。
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        assertFalse("stale echo must not unlock pairing: ${editor.operations}",
            editor.operations.contains("commitPaired:()"))
        assertEquals("(", editor.text)
    }

    @Test
    fun chinesePairingSurvivesEnglishRoundTrip() {
        editor = RecordingEditor()
        val c = TextInputCoordinator(editor, {}, { _, _ -> DirectTextEngine() })
        c.onEditorStarted(false)
        c.selectMode(InputMode.PINYIN)
        c.inputSymbol("（", isCurrent = { true }, canPair = { true })
        assertEquals("（）", editor.text)
        c.onEditorSelectionChanged(0, 0, 1, 1)
        // 切英文：Direct 引擎即时提交半角 (
        c.selectMode(InputMode.DIRECT)
        c.key('('.code)
        assertTrue(
            "afterEnglish text=${editor.text} caret=${editor.caret} ops=${editor.operations}",
            editor.text == "（(）",
        )
        c.onEditorSelectionChanged(1, 1, 2, 2)
        // 切回中文再输全角括号：仍应成对
        c.selectMode(InputMode.PINYIN)
        editor.operations.clear()
        c.inputSymbol("（", isCurrent = { true }, canPair = { true })
        assertTrue("operations=${editor.operations}", editor.operations.contains("commitPaired:（）"))
    }

    @Test
    fun pairedSymbolHandlesRejectedCommitAndPositioningWithoutDuplicateText() {
        val unsupported = coordinator()
        unsupported.onEditorStarted(false)
        editor.pairedCommitSupported = false
        unsupported.inputSymbol("[", isCurrent = { true }, canPair = { true })
        assertEquals("[", editor.text)

        val misplaced = coordinator()
        misplaced.onEditorStarted(false)
        editor.pairedCaretSupported = false
        misplaced.inputSymbol("[", isCurrent = { true }, canPair = { true })
        assertEquals("[]", editor.text)
        assertEquals(2, editor.caret)
        misplaced.backspace()
        assertEquals("[", editor.text)

        val failedMove = coordinator()
        failedMove.onEditorStarted(false)
        failedMove.inputSymbol("[", isCurrent = { true }, canPair = { true })
        editor.pairedCaretSupported = false
        failedMove.backspace()
        assertEquals("]", editor.text)
        assertEquals(1, editor.operations.count { it == "sendDeleteKey" })
    }

    @Test
    fun pairsReplayInOrderAndBackspaceCanRunBeforeHostReportsSelection() {
        for (erase in listOf(false, true)) {
            val host = RecordingEditor()
            val posted = ArrayDeque<() -> Unit>()
            val worker = ManualExecutor()
            val delays = mutableListOf<() -> Unit>()
            val c = TextInputCoordinator(host, {}, { _, _ -> DirectTextEngine() },
                mainPoster = { posted.addLast(it) }, background = worker,
                delayPoster = { _, block ->
                    delays.add(block)
                    val cancel: () -> Unit = { delays.remove(block); Unit }
                    cancel
                })
            c.onEditorStarted(false)
            drain(posted)
            c.selectMode(InputMode.PINYIN)
            c.inputSymbol("(", isCurrent = { true }, canPair = { true })
            if (erase) c.backspace() else c.key('a'.code)
            assertEquals("", host.text)
            worker.runAll()
            drain(posted)   // verify 回调落到主线程：moveCaret + 进入等回报
            if (erase) {
                // 宿主确认移位后再连发两次 DEL（两阶段联删）。
                c.onEditorSelectionChanged(1, 1, 2, 2)
            }
            drain(posted)
            assertEquals(if (erase) "" else "(a)", host.text)
            assertEquals(if (erase) 0 else 2, host.caret)
        }
    }

    @Test
    fun pairedSymbolRechecksRouteAfterQueueAndDropsStaleTarget() {
        val host = RecordingEditor()
        val posted = ArrayDeque<() -> Unit>()
        val c = TextInputCoordinator(host, {}, { _, _ -> DirectTextEngine() }, mainPoster = { posted.addLast(it) })
        c.onEditorStarted(false)
        drain(posted)
        c.key('x'.code)
        var current = true
        var enabled = true
        c.inputSymbol("(", isCurrent = { current }, canPair = { true })
        c.inputSymbol("[", isCurrent = { true }, canPair = { enabled })
        c.key('y'.code)
        current = false
        enabled = false
        drain(posted)
        assertEquals("x[y", host.text)
    }

    @Test
    fun filteredClosingSymbolDoesNotDeleteNeighboringText() {
        val c = coordinator()
        editor.text = "ab"
        editor.caret = 1
        editor.keepClosingSymbol = false
        c.onEditorStarted(false, initialSelectionStart = 1)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        assertEquals("a(b", editor.text)
        c.backspace()
        assertEquals("ab", editor.text)
        assertEquals(1, editor.operations.count { it == "sendDeleteKey" })
    }

    @Test
    fun pairCheckOrdersLaterInputAndIgnoresAnExternalCaretChange() {
        for (moveCaret in listOf(false, true)) {
            val host = RecordingEditor()
            var finish: ((Boolean?) -> Unit)? = null
            host.deferPairedSymbolCheck = { finish = it }
            val delays = mutableListOf<() -> Unit>()
            val c = TextInputCoordinator(host, {}, { _, _ -> DirectTextEngine() },
                delayPoster = { _, block ->
                    delays.add(block)
                    val cancel: () -> Unit = { delays.remove(block); Unit }
                    cancel
                })
            c.onEditorStarted(false)
            c.inputSymbol("(", isCurrent = { true }, canPair = { true })
            c.onEditorSelectionChanged(0, 0, 1, 1)
            c.backspace()
            c.key('x'.code)
            assertEquals("()", host.text)
            if (moveCaret) {
                host.caret = 0
                c.onEditorSelectionChanged(1, 1, 0, 0)
            }
            requireNotNull(finish)(true)
            if (!moveCaret) {
                c.onEditorSelectionChanged(1, 1, 2, 2)  // 宿主确认移位
                c.onEditorSelectionChanged(2, 2, 0, 0)  // 删完的位置回报
            }
            assertEquals(if (moveCaret) "x()" else "x", host.text)
        }
    }

    @Test
    fun pairDeleteWaitsForHostCaretBeforeReplayingQueuedInput() {
        val host = RecordingEditor()
        val delays = mutableListOf<() -> Unit>()
        val c = TextInputCoordinator(host, {}, { _, _ -> DirectTextEngine() },
            delayPoster = { _, block -> delays.add(block); { delays.remove(block); Unit } })
        c.onEditorStarted(false)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.backspace()
        c.key('x'.code)
        // 两阶段联删：宿主确认移位前只移了光标，括号还在。
        assertEquals("()", host.text)
        assertEquals(1, delays.size)
        c.onEditorSelectionChanged(1, 1, 2, 2)   // 宿主确认移位
        assertEquals("", host.text)
        c.onEditorSelectionChanged(2, 2, 0, 0)   // 删完的位置回报
        assertEquals("x", host.text)
        assertTrue(delays.isEmpty())
    }

    @Test
    fun pairDeleteAbortsWhenHostIgnoresTheCaretMove() {
        val host = RecordingEditor()
        val delays = mutableListOf<() -> Unit>()
        host.text = "ab"
        host.caret = 1
        host.ignoreMoveCaret = true
        val c = TextInputCoordinator(host, {}, { _, _ -> DirectTextEngine() },
            delayPoster = { _, block ->
                delays.add(block)
                val cancel: () -> Unit = { delays.remove(block); Unit }
                cancel
            })
        c.onEditorStarted(false, initialSelectionStart = 1)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        assertEquals("a()b", host.text)
        c.onEditorSelectionChanged(1, 1, 2, 2)
        c.backspace()
        // 宿主没执行移位、也没回报：超时只能降级为单次退格。
        delays.toList().forEach { it() }
        delays.clear()
        assertEquals("a)b", host.text)
        assertEquals(1, host.operations.count { it == "sendDeleteKey" })
    }

    @Test
    fun pairDeleteTimeoutLeavesNoStaleSelectionExpectations() {
        val host = RecordingEditor()
        val delays = mutableListOf<() -> Unit>()
        val c = TextInputCoordinator(host, {}, { _, _ -> DirectTextEngine() },
            delayPoster = { _, block ->
                delays.add(block)
                val cancel: () -> Unit = { delays.remove(block); Unit }
                cancel
            })
        c.onEditorStarted(false)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.backspace()
        // 全部超时（宿主一位置回报都没给）。
        delays.toList().forEach { it() }
        delays.clear()
        // 预期队列必须结清：宿主随后报告的外部移位按外部处理（不失信、
        // 不被 own 分支吞掉），随后补全用新位置。
        host.caret = 0
        c.onEditorSelectionChanged(1, 1, 0, 0)
        c.inputSymbol("[", isCurrent = { true }, canPair = { true })
        // 超时降级删掉了一个括号，剩 "("；新补全插在外部移到的位置 0。
        assertEquals("[](", host.text)
        assertEquals(1, host.caret)
    }

    @Test
    fun untrackedDeleteWaitsForCaretFeedbackBeforePairingAgain() {
        val c = coordinator()
        editor.text = "ab"
        editor.caret = 2
        c.onEditorStarted(false, initialSelectionStart = 2)
        c.backspace()
        c.inputSymbol("[", isCurrent = { true }, canPair = { true })
        assertEquals("a[", editor.text)
        c.onEditorSelectionChanged(2, 2, 2, 2)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        assertEquals("a[()", editor.text)
        assertEquals(3, editor.caret)
    }

    @Test
    fun startEmitsLoadingThenReadyWithStrictRevisions() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        assertEquals(listOf(Phase.LOADING, Phase.READY), events.map { it.phase })
        assertEquals(listOf(1L, 2L), revisions())
        assertTrue(revisions().zipWithNext().all { (a, b) -> b > a })
    }

    @Test
    fun stampMismatchedEventsAreDropped() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        val stale = fake.state(
            EngineStamp(0, 0, InputMode.DIRECT),
            Phase.READY,
        )
        val before = events.size
        c.onEngineEvent(stale)
        assertEquals(before, events.size)
    }

    @Test
    fun outOfOrderRevisionsAreDropped() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        val currentStamp = fake.stamp ?: error("no stamp")
        val before = events.size
        c.onEngineEvent(
            EngineEvent(currentStamp, 1, Phase.READY, events.last().state, true, EngineCode.OK),
        )
        assertEquals(before, events.size)
    }

    @Test
    fun initFailureFallsBackToDirectInNewGeneration() {
        val c = coordinator()
        fake.onStart = { request, emit ->
            emit(EngineEvent(request.stamp, 1, Phase.ERROR, emptyFailureState(), false, EngineCode.ENGINE_INIT_FAILED))
        }
        c.onEditorStarted(sensitive = false)
        // The ERROR is surfaced, then a fresh DIRECT session starts.
        assertEquals(EngineCode.ENGINE_INIT_FAILED, events[0].code)
        assertEquals(Phase.LOADING, events[1].phase)
        assertEquals(InputMode.DIRECT, events[1].stamp.mode)
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
        assertEquals("x", events.last().state.commit)
        assertTrue(editor.operations.contains("commitText:x"))
    }

    private fun emptyFailureState() = EngineState("", "", emptyList(), false, false, null)

    @Test
    fun closeBumpsGenerationAndDropsLateEvents() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        val sessionStamp = fake.stamp ?: error("no stamp")
        c.close()
        assertEquals(EngineCode.ENGINE_CLOSED, events.last().code)
        val before = events.size
        c.onEngineEvent(
            EngineEvent(sessionStamp, 99, Phase.READY, emptyFailureState(), true, EngineCode.OK),
        )
        assertEquals(before, events.size)
    }

    @Test
    fun emptyBackspaceTriggersEditorDeletionCascade() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.backspace()
        assertEquals(EngineCode.EMPTY_COMPOSING, events.last().code)
        assertFalse(events.last().consumed)
        // Committed text deletes via a real Backspace key event -
        // deleteSurroundingText never reached xterm.js-style hosts.
        assertEquals("sendDeleteKey", editor.operations.last())
    }

    // ---- #85 宿主策略（2026-11-05 ohmyterm 复现 + codex 两轮评审边界） ----

    @Test
    fun deleteBeforeCursorNormalHostDeletesExactly() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "abcde"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("de", editor.text)
        assertTrue(editor.operations.none { it == "sendDeleteKey" })
    }

    @Test
    fun deleteBeforeCursorTwoFullBlocksNoFalseBurst() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "x".repeat(128) + "de"; editor.caret = 128
        c.deleteAllBeforeCursor()
        assertEquals("de", editor.text)
        assertTrue(editor.operations.none { it == "sendDeleteKey" })
    }

    @Test
    fun deleteBeforeCursorCapBoundaryNeverBursts() {
        // codex P1-1：575/576/577 与超长文本——封顶读数循环不构成无效
        // 证据，正常宿主零 DEL、光标后文本不动。
        for (n in intArrayOf(575, 576, 577, 1000, 5000)) {
            val c = coordinator()
            c.onEditorStarted(sensitive = false)
            editor.text = "x".repeat(n) + "de"; editor.caret = n
            c.deleteAllBeforeCursor()
            assertEquals("n=$n text", "de", editor.text)
            assertEquals("n=$n del-keys", 0, editor.operations.count { it == "sendDeleteKey" })
        }
    }

    @Test
    fun deleteBeforeCursorMixedEmojiWindowUnits() {
        // codex P1-2：200 ASCII + 128 emoji（各 2 单位）。首窗 256 单位
        // 全是 emoji（码点数 128），删完后窗口变 200 ASCII——计数增长
        // 不是异常，继续删净。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "x".repeat(200) + "\uD83D\uDE00".repeat(128) + "de"
        editor.caret = 200 + 256
        c.deleteAllBeforeCursor()
        assertEquals("de", editor.text)
        assertTrue(editor.operations.none { it == "sendDeleteKey" })
    }

    @Test
    fun deleteBeforeCursorXtermHostFallsBackToKeyBurst() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.answersTextQueries = false
        editor.text = "abcde"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("de", editor.text)
        assertEquals(TextInputCoordinator.KEY_BURST, editor.operations.count { it == "sendDeleteKey" })
    }

    @Test
    fun deleteBeforeCursorSilentNoOpGivesUpWithoutBurst() {
        // codex 三轮 P1 定案：读数形态不构成连发证据（API 合约允许
        // 限量返回），静默无效宿主由 guard 有界放弃，零 DEL 不误伤
        // ——保证范围是「不误伤正常宿主」，不是「删净」。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.surroundingDeleteWorks = false
        editor.text = "abcde"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals(0, editor.operations.count { it == "sendDeleteKey" })
        assertEquals("abcde", editor.text)
    }

    @Test
    fun deleteBeforeCursorContractLimitedWindowStillDeletesAll() {
        // API 合约宿主：查询最多回 128 单位（还有更多文本），删除正常
        // ——576 字符分 5 轮删净，零 DEL（codex 三轮 P1 的反例回归）。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.maxWindowUnits = 128
        editor.text = "x".repeat(576) + "de"; editor.caret = 576
        c.deleteAllBeforeCursor()
        assertEquals("de", editor.text)
        assertEquals(0, editor.operations.count { it == "sendDeleteKey" })
    }

    @Test
    fun deleteBeforeCursorSilentNoOpCappedGivesUpWithoutBurst() {
        // 封顶读数下静默无效无确凿证据：有界放弃，不误伤正常长文本的
        // 判据（连发只认「未截断窗口不变」）。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.surroundingDeleteWorks = false
        editor.text = "x".repeat(1000) + "de"; editor.caret = 1000
        c.deleteAllBeforeCursor()
        assertEquals(0, editor.operations.count { it == "sendDeleteKey" })
        assertEquals("x".repeat(1000) + "de", editor.text)
    }

    @Test
    fun undoAfterDeleteRestoresTextAndCursorPosition() {
        // 用户裁定 2026-11-05：上滑删「123」→下滑恢复「12345」光标回 3，
        // 无选中态（commitText 恢复而非宿主 Ctrl+Z）。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "12345"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("45", editor.text)
        assertEquals(0, editor.caret)
        val restored = c.undoDeleteBeforeCursor()
        assertTrue(restored)
        assertEquals("12345", editor.text)
        assertEquals(3, editor.caret)
        // 恢复走 untracked 通道：只见 commitUntracked，tracked 无记录
        assertTrue(editor.operations.contains("commitUntracked:123"))
        assertFalse(editor.operations.contains("commitText:123"))
    }

    @Test
    fun undoWithoutSnapshotReturnsFalse() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        assertFalse(c.undoDeleteBeforeCursor())
    }

    @Test
    fun undoAfterInterveningInputReturnsFalse() {
        // 删后又有输入：光标前非空 → 校验不过，回落由调用方处理。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "12345"; editor.caret = 3
        c.deleteAllBeforeCursor()
        editor.text = "x45"; editor.caret = 1
        assertFalse(c.undoDeleteBeforeCursor())
    }

    @Test
    fun undoAfterXtermBurstDeleteHasNoSnapshot() {
        // null 查询宿主连发删除：内容不可知，快照为空，恢复回落 Ctrl+Z。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.answersTextQueries = false
        editor.text = "12345"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertFalse(c.undoDeleteBeforeCursor())
    }

    @Test
    fun undoSnapshotInvalidatedOnEditorRestart() {
        // codex 复审 P1：A 框删「123」后切 B 框（onStartInput→新会话），
        // 下滑不得把 A 的内容写进 B——快照随会话作废，回落 Ctrl+Z。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "12345"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("45", editor.text)
        c.onEditorStarted(sensitive = false)
        editor.text = "other"; editor.caret = 0
        assertFalse(c.undoDeleteBeforeCursor())
        assertEquals("other", editor.text)
        assertTrue(editor.operations.none { it.startsWith("commitUntracked:") })
    }

    @Test
    fun undoSnapshotInvalidatedOnHostSelectionChange() {
        // codex 复审 P1 同框反例：删后宿主侧又动了光标/文本（光标前
        // 恰为空、内容校验拦不住）——选区回调未命中须作废快照。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "123"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("", editor.text)
        assertEquals(0, editor.caret)
        // 宿主在删后又写入了内容（如粘贴）：选区回调未命中预期——
        // 真实分歧证据，快照作废。
        editor.text = "zz"; editor.caret = 2
        c.onEditorSelectionChanged(0, 0, 2, 2)
        assertFalse(c.undoDeleteBeforeCursor())
        assertTrue(editor.operations.none { it.startsWith("commitUntracked:") })
    }

    @Test
    fun keyboardHideAloneKeepsSnapshot() {
        // 服务侧 onFinishInputView 直接调 onExternalEditorMutation（收
        // 起键盘作废词撤销/联想）。同编辑器收起再唤起删后现场仍在，
        // 快照不随之作废——下滑在唤起后依然原生恢复。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "12345"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("45", editor.text)
        c.onExternalEditorMutation()
        assertTrue(c.undoDeleteBeforeCursor())
        assertEquals("12345", editor.text)
        assertEquals(3, editor.caret)
    }

    @Test
    fun deleteOwnSelectionEchoKeepsSnapshotValid() {
        // codex 复审 P2-3：删除自身的选区回声须按 own 排水——否则进
        // 外部编辑分支作废快照，主流程上滑→下滑在真机上必回落 Ctrl+Z。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "12345"; editor.caret = 3
        // 真实时序：先让协调器知道光标在 3（宿主回调），再删除。
        c.onEditorSelectionChanged(-1, -1, 3, 3)
        c.deleteAllBeforeCursor()
        // 删除完成后的宿主回声 (0,0)：登记过预期 → own，不作废快照。
        c.onEditorSelectionChanged(3, 3, 0, 0)
        assertTrue(c.undoDeleteBeforeCursor())
        assertEquals("12345", editor.text)
        assertEquals(3, editor.caret)
    }

    @Test
    fun undoEmojiSplitWindowRestoresExactText() {
        // codex 复审 P1：😀+255x 共 257 单位，首窗 256 从低代理项起——
        // 补读修复后快照与实际删除一致，恢复不写回孤代理项。
        // maxWindowUnits=512：宿主有补读余量，修复可得逞。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.maxWindowUnits = 512
        val original = "😀" + "x".repeat(255)
        editor.text = original + "45"; editor.caret = original.length
        c.deleteAllBeforeCursor()
        assertEquals("45", editor.text)
        assertTrue(c.undoDeleteBeforeCursor())
        assertEquals(original + "45", editor.text)
        assertEquals(original.length, editor.caret)
        // 快照必须是完整代理对（写回孤低代理项即破坏文本相等断言）。
        assertFalse(Character.isLowSurrogate(editor.text.first()))
    }

    @Test
    fun cappedHostEmojiWindowDeletesButPoisonsSnapshot() {
        // codex 复审 P1：宿主限量 256 时补读同样被钳，拿不到高代理项
        // ——码点删除仍跨过完整 emoji（文本正确变 45），但快照与实际
        // 删除不可证一致，作废，下滑回落 Ctrl+Z（孤代理项不写回）。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.maxWindowUnits = 256
        val original = "😀" + "x".repeat(255)
        editor.text = original + "45"; editor.caret = original.length
        c.deleteAllBeforeCursor()
        assertEquals("45", editor.text)
        assertFalse(c.undoDeleteBeforeCursor())
        assertTrue(editor.operations.none { it.startsWith("commitUntracked:") })
    }

    @Test
    fun charFallbackDeletesExactWindowAndRestores() {
        // codex 复审 P1：码点 API 拒绝的宿主走字符版——对齐窗口按
        // UTF-16 单位删=窗口文本长度，emoji 不劈半（旧实现按码点数
        // 当单位数删会留下孤高代理项 D83D）。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.codePointDeleteSucceeds = false
        editor.text = "😀x45"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("45", editor.text)
        assertTrue(c.undoDeleteBeforeCursor())
        assertEquals("😀x45", editor.text)
        assertEquals(3, editor.caret)
    }

    @Test
    fun misalignedWindowApiRejectBurstsWithoutCharFallback() {
        // 窗口劈开代理对 + 码点 API 拒绝：字符版会删出孤高代理项，
        // 端口必须拒绝 → DEL 键连发兜底（键事件按字素删不劈半），
        // 快照作废。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.maxWindowUnits = 256
        editor.codePointDeleteSucceeds = false
        editor.text = "😀" + "x".repeat(255) + "45"; editor.caret = 257
        c.deleteAllBeforeCursor()
        assertEquals(TextInputCoordinator.KEY_BURST, editor.operations.count { it == "sendDeleteKey" })
        assertFalse(c.undoDeleteBeforeCursor())
    }

    @Test
    fun secondEmptyDeleteKeepsSnapshotForUndo() {
        // codex 复审 P2：上滑删净后再上滑是 no-op，不得用空串覆盖既有
        // 快照——下滑仍恢复上一次真实删除。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "12345"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("45", editor.text)
        c.deleteAllBeforeCursor()
        assertTrue(c.undoDeleteBeforeCursor())
        assertEquals("12345", editor.text)
        assertEquals(3, editor.caret)
    }

    @Test
    fun guardCapPartialDeleteHasNoSnapshot() {
        // codex 复审 P2：6145 字符超 24 轮预算（6144）残留 1——部分删除
        // 无法原样恢复（写回会插进残留文本之前），快照作废回落 Ctrl+Z。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "x".repeat(6145) + "de"; editor.caret = 6145
        c.deleteAllBeforeCursor()
        assertEquals("x".repeat(1) + "de", editor.text)
        assertFalse(c.undoDeleteBeforeCursor())
        assertTrue(editor.operations.none { it.startsWith("commitUntracked:") })
    }

    @Test
    fun undoValidationFailureConsumesStaleSnapshot() {
        // codex 复审：校验失败（光标前有内容）也要作废快照，过期状态
        // 不留到下一次——宿主清回删后现场后下滑仍不得恢复旧内容。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "12345"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("45", editor.text)
        editor.text = "a45"; editor.caret = 1
        assertFalse(c.undoDeleteBeforeCursor())
        // 宿主把光标前清空（回到删后现场形态）：快照已被上一次校验
        // 失败消耗，不得恢复。
        editor.text = "45"; editor.caret = 0
        assertFalse(c.undoDeleteBeforeCursor())
    }

    @Test
    fun undoTailChangeBlocksRestore() {
        // codex 复审 P1 同框反例：删前 123|45 → 删后 |45 → 宿主删右
        // 侧 4（选区/组合坐标不变，updateSelection 可不回调）——光标
        // 前仍为空，靠尾部留档比对暴露，不得写回。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "12345"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("45", editor.text)
        assertEquals(0, editor.caret)
        editor.text = "5"; editor.caret = 0  // 宿主删右侧 4，无任何回调
        assertFalse(c.undoDeleteBeforeCursor())
        assertTrue(editor.operations.none { it.startsWith("commitUntracked:") })
    }

    @Test
    fun tailCheckBeyondWindowIsBounded() {
        // codex 七轮 P2（文档化边界）：尾部核对只看前 256 单位——第
        // 257 单位以远的宿主变更检测不到，恢复照常发生。这是有界检
        // 测的既定降级，不是缺陷修复项。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "123" + "y".repeat(300); editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("y".repeat(300), editor.text)
        // 宿主改了第 300 个 y（256 窗口之外），无回调
        editor.text = "y".repeat(299) + "z"; editor.caret = 0
        assertTrue(c.undoDeleteBeforeCursor())  // 有界检测：放行（边界内不变）
        assertEquals("123" + "y".repeat(299) + "z", editor.text)
    }

    @Test
    fun tailQueryUnavailableSkipsCheck() {
        // codex 七轮 P2（文档化边界）：删除完成时宿主不回尾部查询
        // （null）→ 核对跳过，仅剩前窗校验。行为固定，防止将来被
        // 「静默收紧或放宽」。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.textAfterCursorAnswers = false  // 删除完成时就拿不到尾部
        editor.text = "12345"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("45", editor.text)
        // 尾部无留档（null）→ 恢复前无从核对，右侧被删也只剩前窗校验
        editor.text = "5"; editor.caret = 0
        assertTrue(c.undoDeleteBeforeCursor())  // 有界检测：跳过核对
        assertEquals("1235", editor.text)
    }

    @Test
    fun ownInputBetweenDeleteAndUndoInvalidates() {
        // codex 复审 P1：上滑后按过键（哪怕随后退格删净、净效果为零）
        // ——自身输入入口即作废快照，不得恢复旧内容。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "12345"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("45", editor.text)
        c.key('x'.code)
        editor.text = "45"; editor.caret = 0  // x 又被退格删净，回到删后形态
        assertFalse(c.undoDeleteBeforeCursor())
    }

    @Test
    fun nonCollapsedSelectionBlocksSnapshotAndRestore() {
        // codex 复审 P1：非折叠选区下 deleteSurrounding 保留选中段，
        // 恢复的 commitText 会替换选中内容丢字——删除禁存快照、恢复
        // 直接拒绝。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "12345"; editor.caret = 3
        c.deleteAllBeforeCursor(selectionStart = 1, selectionEnd = 3)
        assertEquals("45", editor.text)  // 删除本身照常
        assertFalse(c.undoDeleteBeforeCursor())  // 无快照
        // 反向：删除时折叠、恢复时非折叠——同样拒绝（快照随之作废）。
        editor.text = "12345"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertFalse(c.undoDeleteBeforeCursor(selectionStart = 1, selectionEnd = 3))
        assertFalse(c.undoDeleteBeforeCursor())  // 已被上一次作废
    }

    @Test
    fun unknownSelectionGetsNoSnapshotEligibility() {
        // codex 七轮 P1：桥端坐标 (-1,-1)（宿主未上报）时实际选区可能
        // 是 123[45]67——未知不得默认折叠，否则恢复替换选中段丢字。
        // 删除照常、快照禁存；恢复两端都拒绝。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "1234567"; editor.caret = 3
        c.deleteAllBeforeCursor(selectionStart = -1, selectionEnd = -1)
        assertEquals("4567", editor.text)
        assertFalse(c.undoDeleteBeforeCursor(selectionStart = -1, selectionEnd = -1))
        assertFalse(c.undoDeleteBeforeCursor())  // 已作废，折叠坐标也救不回
        assertTrue(editor.operations.none { it.startsWith("commitUntracked:") })
    }

    @Test
    fun undoWithUnknownSelectionRejectsValidSnapshot() {
        // codex 八轮 P2：快照由折叠删除正常产生、恢复时桥端坐标未知
        // ——恢复入口的未知裁决必须拒绝、清槽、零写入。fake 建模宿主
        // 选中段替换：若裁决被改回「未知按折叠放行」，commitText 会把
        // 快照写进选中段（45 被 123 替换、丢字），文本断言随之失败。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.text = "1234567"; editor.caret = 3
        c.deleteAllBeforeCursor()  // 折叠：有效快照 "123"
        assertEquals("4567", editor.text)
        editor.selectedRange = 0..1  // 现场变为选中段（桥端坐标未知）
        assertFalse(c.undoDeleteBeforeCursor(selectionStart = -1, selectionEnd = -1))
        // 清槽：折叠坐标随后到达也不得再写
        assertFalse(c.undoDeleteBeforeCursor())
        assertTrue(editor.operations.none { it.startsWith("commitUntracked:") })
        assertEquals("4567", editor.text)  // 选中段未被替换（丢字反例锁定）
    }

    @Test
    fun duplicateCoordinateLateEchoKeepsSnapshotViaFifoDrain() {
        // codex 复审 P2：两次输入的在途回声与删除登记出现重复坐标
        // （队尾视角 [1..300, 44, 0]）。旧 lastIndexOf 排水会误排中段
        // 登记（详见下方判别序列注释）；FIFO（indexOf）排水命中最早
        // 一处，自身回声全部 own。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        repeat(300) { c.key('x'.code) }
        assertEquals(300, editor.caret)
        c.deleteAllBeforeCursor()  // 两轮：256 + 44，登记 [44, 0]
        assertEquals("", editor.text)
        // 判别序列（旧 lastIndexOf 实现在此失败）：
        // 44（迟到的打字回声，与删除轮登记重复）→ 旧实现排到第二个
        // 44、连中间档全吃；300（更迟的打字回声）→ 旧实现已无预期
        // 可匹配、判外部编辑作废快照。FIFO 命中最早一处，两声都 own。
        c.onEditorSelectionChanged(-1, -1, 44, 44)
        c.onEditorSelectionChanged(-1, -1, 300, 300)
        // 删除自身的两声回声（轮 1 落点 44 与最终 0）。旧实现首声 44
        // 排到第二个 44、中间档全吃、只剩 [0]；随后 300 无预期可匹配。
        c.onEditorSelectionChanged(-1, -1, 44, 44)
        c.onEditorSelectionChanged(-1, -1, 0, 0)
        assertTrue(c.undoDeleteBeforeCursor())
        assertEquals("x".repeat(300), editor.text)
        assertEquals(300, editor.caret)
    }

    @Test
    fun deleteBeforeCursorRejectedApiBurstsExactCount() {
        // 码点 API 与字符版回退都被拒（charFallbackWorks=false）——
        // 按 min(窗读数,48) 连发。字符版可用的宿主走精确删除（见
        // charFallbackDeletesExactWindowAndRestores），不再连发。
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        editor.codePointDeleteSucceeds = false
        editor.charFallbackWorks = false
        editor.text = "abcde"; editor.caret = 3
        c.deleteAllBeforeCursor()
        assertEquals("de", editor.text)
        assertEquals(3, editor.operations.count { it == "sendDeleteKey" })
    }

    @Test
    fun consumedBackspaceClearsLastComposingCharacterBeforeFinishing() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.key('n'.code)
        val before = editor.operations.size

        c.backspace()

        val operations = editor.operations.drop(before)
        assertTrue(operations.contains("setComposing:"))
        assertTrue(operations.contains("finishComposing"))
        assertFalse(operations.any { it == "commitText:n" })
    }

    @Test
    fun selectionDeletionGoesThroughTheKeyChannel() {
        // The selectedText pre-check is gone (its sync IC
        // call burned a 2000ms watchdog per key against the in-process
        // settings WebView). KEYCODE_DEL natively removes a selection, so a
        // selection present must NOT divert the cascade into commitText.
        val c = coordinator()
        editor.selection = "selected text"
        c.onEditorStarted(sensitive = false)
        c.backspace()
        assertFalse(editor.operations.contains("commitText:"))
        assertFalse(editor.operations.contains("deleteCodePoints:1"))
        assertEquals("sendDeleteKey", editor.operations.last())
    }

    @Test
    fun committedDeleteNeverTouchesSurroundingText() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.backspace()
        assertFalse(editor.operations.contains("deleteCodePoints:1"))
        assertEquals("sendDeleteKey", editor.operations.last())
    }

    @Test
    fun passwordFieldScrubsToNoLearningDirect() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.key('a'.code)
        val beforeOps = editor.operations.size
        c.enterPasswordField()
        assertTrue(asrGuardCalls >= 1)
        assertTrue(editor.operations.drop(beforeOps).contains("setComposing:"))
        assertTrue(editor.operations.drop(beforeOps).contains("finishComposing"))
        assertEquals(InputMode.DIRECT, events.last().stamp.mode)
        // Typing still works and never leaves the direct engine.
        c.key('p'.code)
        assertEquals("p", events.last().state.composing)
    }

    @Test
    fun leavingPasswordRestoresSavedModeInNewGeneration() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.JAPANESE)
        val japaneseStamp = events.last().stamp
        c.enterPasswordField()
        c.leavePasswordField()
        assertEquals(InputMode.JAPANESE, events.last().stamp.mode)
        assertFalse(events.last().stamp.engineSessionGeneration <= japaneseStamp.engineSessionGeneration)
    }

    @Test
    fun modeSwitchCommitsComposingFirstAndDropsOldCallbacks() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.key('a'.code)
        val oldStamp = fake.stamp
        c.selectMode(InputMode.JAPANESE)
        assertTrue(editor.operations.contains("finishComposing"))
        val before = events.size
        c.onEngineEvent(
            EngineEvent(oldStamp!!, 42, Phase.READY, emptyFailureState(), true, EngineCode.OK),
        )
        assertEquals(before, events.size)
    }

    @Test
    fun editorRestartBumpsGenerationsAndGuardsAsr() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        val firstStamp = events.last().stamp
        c.onEditorStarted(sensitive = false)
        val secondStamp = events.last().stamp
        assertTrue(secondStamp.editorGeneration > firstStamp.editorGeneration)
        assertTrue(secondStamp.engineSessionGeneration > firstStamp.engineSessionGeneration)
        assertTrue(asrGuardCalls >= 2)
    }

    @Test
    fun sensitiveEditorStartsDirectWithoutTouchingSavedMode() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        val beforeSensitive = editor.operations.size
        c.onEditorStarted(sensitive = true)
        assertEquals(InputMode.DIRECT, events.last().stamp.mode)
        val scrub = editor.operations.drop(beforeSensitive)
        assertTrue(scrub.contains("setComposing:"))
        assertTrue(scrub.contains("finishComposing"))
        c.onEditorStarted(sensitive = false)
        assertEquals(InputMode.PINYIN, events.last().stamp.mode)
    }

    @Test
    fun voiceSessionUsesItsOwnGeneration() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.key('a'.code)
        val textStamp = fake.stamp
        c.beginVoiceSession()
        assertTrue(editor.operations.contains("finishComposing"))
        val before = events.size
        c.onEngineEvent(
            EngineEvent(textStamp!!, 77, Phase.READY, emptyFailureState(), true, EngineCode.OK),
        )
        assertEquals(before, events.size)
        c.endVoiceSession()
        assertEquals(Phase.READY, events.last().phase)
        assertTrue(c.key('b'.code) == DispatchAck.Accepted)
    }

    @Test
    fun slowEngineStartsOnPendingStampAndReplaysQueuedKeys() {
        events = mutableListOf()
        val queue = mutableListOf<Runnable>()
        val executor = java.util.concurrent.Executor { queue.add(it) }
        val slow = FakeEngine()
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.JAPANESE) slow else DirectTextEngine()
            },
            asrGuard = {},
            background = executor,
        )
        c.onEditorStarted(sensitive = false)
        val liveStamp = c.currentStamp
        c.selectMode(InputMode.JAPANESE)
        // the key is accepted and queued during warmup — the interim
        // engine does NOT commit it as literal text.
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
        assertFalse(editor.operations.any { it.startsWith("commitText") })
        assertEquals(InputMode.JAPANESE, c.currentStamp.mode)
        assertTrue(c.currentStamp.engineSessionGeneration > liveStamp.engineSessionGeneration)
        queue.forEach { it.run() }
        assertTrue(c.key('a'.code) == DispatchAck.Accepted)
        // After the upgrade the key went to the slow engine's stamp.
        assertEquals(slow.stamp, events.last().stamp)
    }

    @Test
    fun pendingEngineFailureFallsBackToDirectTyping() {
        events = mutableListOf()
        val queue = mutableListOf<Runnable>()
        val executor = java.util.concurrent.Executor { queue.add(it) }
        val slow = FakeEngine()
        slow.onStart = { request, emit ->
            emit(EngineEvent(request.stamp, 1, Phase.ERROR, emptyFailureState(), false, EngineCode.ENGINE_INIT_FAILED))
        }
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.JAPANESE) slow else DirectTextEngine()
            },
            background = executor,
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.JAPANESE)
        // Drain until empty: the failure path schedules a background Close on
        // the same executor, so a single forEach would throw CME.
        while (queue.isNotEmpty()) queue.removeAt(0).run()
        assertTrue(events.any { it.code == EngineCode.ENGINE_INIT_FAILED })
        assertTrue(c.key('z'.code) == DispatchAck.Accepted)
        assertEquals("z", events.last().state.commit)
    }

    @Test
    fun latePendingEventsAfterRestartAreDropped() {
        events = mutableListOf()
        val queue = mutableListOf<Runnable>()
        val executor = java.util.concurrent.Executor { queue.add(it) }
        val slow = FakeEngine()
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.JAPANESE) slow else DirectTextEngine()
            },
            background = executor,
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.JAPANESE)
        queue.forEach { it.run() }
        val pendingStamp = slow.stamp!!
        c.onEditorStarted(sensitive = false)
        val before = events.size
        c.onEngineEvent(
            EngineEvent(pendingStamp, 5, Phase.READY, emptyFailureState(), true, EngineCode.OK),
        )
        assertEquals(before, events.size)
    }

    private class ManualExecutor : java.util.concurrent.Executor {
        val tasks = mutableListOf<Runnable>()

        override fun execute(command: Runnable) {
            tasks.add(command)
        }

        fun runAll() {
            val pending = tasks.toList()
            tasks.clear()
            pending.forEach { it.run() }
        }
    }

    private fun mapModeStore(store: MutableMap<String, InputMode>) =
        object : TextInputCoordinator.ModeStore {
            override fun save(mode: InputMode) {
                store["mode"] = mode
            }

            override fun load(): InputMode? = store["mode"]
        }

    @Test
    fun g2B04ModeSurvivesCoordinatorRecreation() {
        val store = mutableMapOf<String, InputMode>()
        val c1 = TextInputCoordinator(
            editor = RecordingEditor(),
            listener = { },
            engineFactory = { _, _ -> FakeEngine() },
            modeStore = mapModeStore(store),
        )
        c1.onEditorStarted(sensitive = false)
        c1.selectMode(InputMode.PINYIN)
        assertEquals(InputMode.PINYIN, store["mode"])

        // Process death: a brand-new coordinator must restore PINYIN.
        val fake2 = FakeEngine()
        val c2 = TextInputCoordinator(
            editor = RecordingEditor(),
            listener = { },
            engineFactory = { _, _ -> fake2 },
            modeStore = mapModeStore(store),
        )
        c2.onEditorStarted(sensitive = false)
        assertEquals(InputMode.PINYIN, fake2.stamp?.mode)
    }

    @Test
    fun g2B04PasswordFieldDoesNotOverwriteSavedMode() {
        val store = mutableMapOf<String, InputMode>()
        val c = TextInputCoordinator(
            editor = RecordingEditor(),
            listener = { },
            engineFactory = { _, _ -> FakeEngine() },
            modeStore = mapModeStore(store),
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.FRENCH)
        c.enterPasswordField()
        assertEquals(InputMode.DIRECT, c.currentMode)
        assertEquals(InputMode.FRENCH, store["mode"])
        // Mode selection inside a password field is refused outright.
        assertEquals(
            TextInputCoordinator.ModeSelectionResult.BLOCKED_SENSITIVE_EDITOR,
            c.selectMode(InputMode.RUSSIAN),
        )
        assertEquals(InputMode.DIRECT, c.currentMode)
        assertEquals(InputMode.FRENCH, store["mode"])
    }

    @Test
    fun terminalEditorKeepsSavedModeAndAcceptsSwitches() {
        val store = mutableMapOf<String, InputMode>()
        val c = TextInputCoordinator(
            editor = RecordingEditor(),
            listener = { },
            engineFactory = { _, _ -> FakeEngine() },
            modeStore = mapModeStore(store),
        )
        c.onEditorStarted(sensitive = false)
        assertEquals(TextInputCoordinator.ModeSelectionResult.ACCEPTED, c.selectMode(InputMode.PINYIN))
        assertEquals(InputMode.PINYIN, store["mode"])

        // Terminal (TYPE_NULL) editors no longer force Direct - they
        // open with the user's saved mode and accept every switch request.
        c.onEditorStarted(sensitive = false, terminalLike = true)
        assertEquals(InputMode.PINYIN, c.currentMode)
        assertEquals(
            TextInputCoordinator.ModeSelectionResult.ACCEPTED,
            c.selectMode(InputMode.FRENCH),
        )
        assertEquals(InputMode.FRENCH, c.currentMode)
        assertEquals(InputMode.FRENCH, store["mode"])

        // A subsequent real text editor keeps the saved mode; its switch
        // requests are accepted as usual.
        c.onEditorStarted(sensitive = false, terminalLike = false)
        assertEquals(InputMode.FRENCH, c.currentMode)
        assertEquals(
            TextInputCoordinator.ModeSelectionResult.ACCEPTED,
            c.selectMode(InputMode.PINYIN),
        )
        assertEquals(InputMode.PINYIN, c.currentMode)
    }

    @Test
    fun g2B05WarmupQueuesKeysAndNeverReportsReadyEarly() {
        editor = RecordingEditor()
        events = mutableListOf()
        val slow = FakeEngine()
        val executor = ManualExecutor()
        val c = TextInputCoordinator(
            editor = editor,
            listener = { events.add(it) },
            engineFactory = { mode, _ -> if (mode == InputMode.PINYIN) slow else DirectTextEngine() },
            background = executor,
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        // Keys typed during warmup are accepted...
        assertEquals(DispatchAck.Accepted, c.key('n'.code))
        assertEquals(DispatchAck.Accepted, c.key('i'.code))
        // ...but no READY was claimed for the pinyin session and NOTHING hit
        // the editor yet.
        assertTrue(events.none { it.phase == Phase.READY && it.stamp.mode == InputMode.PINYIN })
        assertEquals(Phase.LOADING, events.last().phase)
        assertTrue(editor.operations.none { it.startsWith("commitText") || it.startsWith("setComposing") })
        // The pending engine is untouched until the background start runs.
        assertEquals(0, slow.requests.size)

        executor.runAll()
        // READY arrived and the queued keys replayed as composing — never as
        // committed latin text, so no word is split across engines. 
        // the pinyin preedit surfaces on the keyboard UI (echo state), not in
        // the editor (#8).
        assertTrue(events.any { it.phase == Phase.READY })
        assertEquals("ni", events.last().state.composing)
        assertFalse(editor.operations.contains("setComposing:ni"))
        assertFalse(editor.operations.contains("commitText:n"))
        assertFalse(editor.operations.contains("commitText:ni"))
    }

    @Test
    fun pagingCandidatesDoesNotRewriteSettingsSearch() {
        val host = RecordingEditor()
        val decoder = object : CodeDecoder {
            override fun open() {}
            override fun close() {}
            override fun query(keys: String) = (1..20).map {
                PinyinChoice(keys.length, "词$it", -it.toDouble(), true)
            }
        }
        lateinit var last: EngineEvent
        val c = TextInputCoordinator(
            editor = host, listener = { last = it },
            engineFactory = { _, _ -> FeelimeTextEngine(decoder) },
            ownAppEditor = { true },
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        c.key('n'.code)
        val first = last.state.candidates
        c.pageNext(last.revision)
        assertTrue(last.state.candidates != first)
        c.pagePrevious(last.revision)
        assertEquals(first, last.state.candidates)
        c.key('i'.code)
        assertEquals(listOf("setComposing:n", "setComposing:ni"),
            host.operations.filter { it.startsWith("setComposing:") })
    }

    @Test
    fun ownAppEditorMirrorsPinyinComposing() {
        // #39 反馈：设置页 JSON textarea 里拼音/T9 组合零回显=按键像
        // 失灵。ownAppEditor 谓词放开镜像（与法/俄同路径），普通 app
        // 的「preedit 只在键盘 UI」设计保持不变（上一个测试覆盖）。
        editor = RecordingEditor()
        events = mutableListOf()
        fake = FakeEngine()
        val c = TextInputCoordinator(
            editor = editor,
            listener = { events.add(it) },
            engineFactory = { _, _ -> fake },
            ownAppEditor = { true },
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        c.key('n'.code)
        c.key('i'.code)
        assertTrue(editor.operations.contains("setComposing:ni"))
        assertTrue(editor.operations.none { it.startsWith("commitText") })
    }

    @Test
    fun ownAppEditorMirrorsTheDisplayCompositionWithoutPickMarkers() {
        // v3 分组键盘回显 Xni：X 是引擎消歧别名，自研编辑框（设置页
        // 搜索框）只能看到「ni」。原生随状态下发 displayComposing，
        // coordinator 的组合镜像与长度簿记都用这条。
        editor = RecordingEditor()
        events = mutableListOf()
        fake = FakeEngine().apply {
            displayComposing = { text -> text.removePrefix("X") }
        }
        val c = TextInputCoordinator(
            editor = editor,
            listener = { events.add(it) },
            engineFactory = { _, _ -> fake },
            ownAppEditor = { true },
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        c.key('X'.code)
        c.key('n'.code)
        c.key('i'.code)
        assertTrue(editor.operations.contains("setComposing:ni"))
        assertTrue(editor.operations.none { it == "setComposing:Xni" })
    }

    @Test
    fun g2B05WarmupFailureReplaysQueueIntoDirectFallback() {
        editor = RecordingEditor()
        events = mutableListOf()
        val slow = FakeEngine().apply {
            onStart = { request, emit ->
                emit(
                    EngineEvent(
                        request.stamp, 1, Phase.ERROR, emptyFailureState(),
                        false, EngineCode.ENGINE_INIT_FAILED,
                    ),
                )
            }
        }
        val executor = ManualExecutor()
        val c = TextInputCoordinator(
            editor = editor,
            listener = { events.add(it) },
            engineFactory = { mode, _ -> if (mode == InputMode.PINYIN) slow else DirectTextEngine() },
            background = executor,
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        c.key('n'.code)
        executor.runAll()
        // Fallback Direct committed the queued key literally and the
        // keyboard is still fully usable.
        assertTrue(editor.operations.contains("commitText:n"))
        assertEquals(DispatchAck.Accepted, c.key('o'.code))
        assertTrue(editor.operations.contains("commitText:o"))
    }

    @Test
    fun modeSwitchDuringWarmupReplaysEveryQueuedCommandBeforeLanding() {
        editor = RecordingEditor()
        events = mutableListOf()
        val slow = FakeEngine()
        val executor = ManualExecutor()
        val c = TextInputCoordinator(
            editor = editor,
            listener = { events.add(it) },
            engineFactory = { mode, _ -> if (mode == InputMode.PINYIN) slow else DirectTextEngine() },
            background = executor,
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)

        // Keep every command type in the warmup sequence.  The final key
        // leaves an active pinyin raw buffer so the deferred mode switch also
        // exercises the shared landing path.
        c.key('n'.code)
        c.key('i'.code)
        c.backspace()
        c.space()
        c.key('h'.code)
        c.enterRaw()
        c.key('x'.code)
        c.selectMode(InputMode.DIRECT)

        // The requested switch is deferred; no accepted command disappears
        // while the pinyin engine is still warming up.
        assertEquals(InputMode.PINYIN, c.currentMode)
        assertTrue(editor.operations.none { it.startsWith("commitText") })
        executor.runAll()

        assertEquals(InputMode.DIRECT, c.currentMode)
        assertTrue(editor.operations.contains("commitText:n "))
        assertTrue(editor.operations.contains("commitText:h"))
        assertTrue(editor.operations.contains("commitText:x"))
        assertEquals(1, editor.operations.count { it == "commitText:x" })
        // Enter consumed the queued composition instead of firing a host
        // action before the preceding queued keys had been applied.
        assertFalse(editor.operations.contains("performEditorAction"))
    }

    @Test
    fun explicitCompositionAcceptanceWaitsForWarmupBeforeCompletion() {
        editor = RecordingEditor()
        events = mutableListOf()
        val executor = ManualExecutor()
        val c = TextInputCoordinator(
            editor = editor,
            listener = { events.add(it) },
            engineFactory = { mode, _ -> if (mode == InputMode.PINYIN) FakeEngine() else DirectTextEngine() },
            background = executor,
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        c.key('n'.code)

        var completed = false
        c.acceptCurrentComposition { completed = true }
        assertFalse(completed)
        executor.runAll()

        assertTrue(completed)
        assertEquals(1, editor.operations.count { it == "commitText:n" })
    }

    @Test
    fun delayedPendingStartCannotAdoptANewerModesStamp() {
        editor = RecordingEditor()
        events = mutableListOf()
        val japanese = FakeEngine()
        val pinyin = FakeEngine()
        val executor = ManualExecutor()
        val c = TextInputCoordinator(
            editor = editor,
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                when (mode) {
                    InputMode.JAPANESE -> japanese
                    InputMode.PINYIN -> pinyin
                    else -> DirectTextEngine()
                }
            },
            background = executor,
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.JAPANESE)
        c.selectMode(InputMode.PINYIN)
        // The second switch is deferred until the first target can replay its
        // already accepted queue; that replay schedules the next warmup task.
        while (executor.tasks.isNotEmpty()) executor.runAll()

        assertEquals(InputMode.PINYIN, c.currentMode)
        assertEquals(InputMode.JAPANESE, japanese.requests.first().stamp.mode)
        assertEquals(InputMode.PINYIN, pinyin.requests.first().stamp.mode)
        assertTrue(events.any { it.phase == Phase.READY && it.stamp.mode == InputMode.JAPANESE })
        assertTrue(events.any { it.phase == Phase.READY && it.stamp.mode == InputMode.PINYIN })
    }

    @Test
    fun passwordTransitionBeforePendingStartDropsOldReady() {
        editor = RecordingEditor()
        events = mutableListOf()
        val slow = FakeEngine()
        val executor = ManualExecutor()
        val c = TextInputCoordinator(
            editor = editor,
            listener = { events.add(it) },
            engineFactory = { mode, _ -> if (mode == InputMode.JAPANESE) slow else DirectTextEngine() },
            background = executor,
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.JAPANESE)
        c.onEditorStarted(sensitive = true)
        executor.runAll()

        assertEquals(InputMode.DIRECT, c.currentMode)
        assertTrue(events.none { it.phase == Phase.READY && it.stamp.mode == InputMode.JAPANESE })
    }

    @Test
    fun warmupQueuedEnterWaitsAndSuppressesHostActionAfterComposingReplay() {
        editor = RecordingEditor()
        events = mutableListOf()
        val slow = FakeEngine()
        val executor = ManualExecutor()
        val c = TextInputCoordinator(
            editor = editor,
            listener = { events.add(it) },
            engineFactory = { mode, _ -> if (mode == InputMode.PINYIN) slow else DirectTextEngine() },
            background = executor,
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        c.key('n'.code)
        c.key('i'.code)
        c.enterRaw()
        assertFalse(editor.operations.contains("performEditorAction"))

        executor.runAll()
        assertTrue(editor.operations.contains("commitText:ni"))
        assertFalse(editor.operations.contains("performEditorAction"))
    }

    @Test
    fun warmupQueuedEmptyEnterRunsHostActionOnlyAfterReplay() {
        editor = RecordingEditor()
        events = mutableListOf()
        val executor = ManualExecutor()
        val c = TextInputCoordinator(
            editor = editor,
            listener = { events.add(it) },
            engineFactory = { _, _ -> FakeEngine() },
            background = executor,
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        c.enterRaw()
        assertFalse(editor.operations.contains("performEditorAction"))
        executor.runAll()
        assertTrue(editor.operations.contains("performEditorAction"))
    }

    @Test
    fun newKeysDuringPostedWarmupReplayKeepTheirOrder() {
        val host = RecordingEditor()
        val engine = FakeEngine()
        val executor = ManualExecutor()
        val posted = ArrayDeque<() -> Unit>()
        val c = TextInputCoordinator(host, {}, { mode, _ -> if (mode == InputMode.FRENCH) engine else DirectTextEngine() },
            mainPoster = { posted.addLast(it) }, background = executor)
        fun drain() { while (posted.isNotEmpty()) posted.removeFirst()() }
        c.onEditorStarted(false)
        drain()
        c.selectMode(InputMode.FRENCH)
        c.key('a'.code)
        c.key('b'.code)
        executor.runAll()
        while (c.engineWarming) posted.removeFirst()()
        c.key('c'.code)
        drain()
        assertEquals("abc", host.text)
    }

    @Test
    fun postedReopenReplacesOldSpanBeforeLaterKeys() {
        val host = RecordingEditor()
        val posted = ArrayDeque<() -> Unit>()
        val c = TextInputCoordinator(host, {}, { _, _ -> FakeEngine() }, mainPoster = { posted.addLast(it) })
        fun drain() { while (posted.isNotEmpty()) posted.removeFirst()() }
        c.onEditorStarted(false)
        drain()
        c.selectMode(InputMode.FRENCH)
        drain()
        c.key('b'.code)
        c.key('o'.code)
        c.space()
        drain()
        assertEquals("bo ", host.text)
        c.onEditorSelectionChanged(0, 0, 3, 3)
        c.backspace()
        c.key('n'.code)
        drain()
        assertEquals("bon", host.text)
        c.space()
        drain()
        assertEquals("bon ", host.text)
    }

    @Test
    fun modeSwitchDuringPostedReplayFollowsEarlierAcceptedKeys() {
        val host = RecordingEditor()
        val executor = ManualExecutor()
        val posted = ArrayDeque<() -> Unit>()
        val c = TextInputCoordinator(host, {}, { mode, _ -> if (mode == InputMode.FRENCH) FakeEngine() else DirectTextEngine() },
            mainPoster = { posted.addLast(it) }, background = executor)
        fun drain() { while (posted.isNotEmpty()) posted.removeFirst()() }
        c.onEditorStarted(false)
        drain()
        c.selectMode(InputMode.FRENCH)
        c.key('a'.code)
        c.key('b'.code)
        executor.runAll()
        while (c.engineWarming) posted.removeFirst()()
        c.selectMode(InputMode.DIRECT)
        c.key('c'.code)
        drain()
        assertEquals("abc", host.text)
        assertEquals(InputMode.DIRECT, c.currentMode)
    }

    @Test
    fun livePostedKeysLandBeforeModeSwitchAcceptAndEnter() {
        for (action in listOf("mode", "accept", "enter", "paste")) {
            val host = RecordingEditor()
            val posted = ArrayDeque<() -> Unit>()
            val c = TextInputCoordinator(host, {}, { _, _ -> FakeEngine() }, mainPoster = { posted.addLast(it) })
            fun drain() { while (posted.isNotEmpty()) posted.removeFirst()() }
            c.onEditorStarted(false)
            drain()
            c.selectMode(InputMode.FRENCH)
            drain()
            c.key('a'.code)
            c.key('b'.code)
            when (action) {
                "mode" -> c.selectMode(InputMode.RUSSIAN)
                "accept" -> c.acceptCurrentComposition()
                "paste" -> c.pasteExternal("!")
                else -> c.enterRaw()
            }
            drain()
            assertEquals(action, if (action == "paste") "ab!" else "ab", host.text)
            assertFalse(host.operations.contains("performEditorAction"))
        }
    }

    @Test
    fun voiceStartWaitsForWarmupKeysAndTheirLanding() {
        val host = RecordingEditor()
        val executor = ManualExecutor()
        val posted = ArrayDeque<() -> Unit>()
        val c = TextInputCoordinator(host, {}, { _, _ -> FakeEngine() },
            mainPoster = { posted.addLast(it) }, background = executor)
        fun drain() { while (posted.isNotEmpty()) posted.removeFirst()() }
        c.onEditorStarted(false)
        drain()
        c.selectMode(InputMode.FRENCH)
        c.key('a'.code)
        c.key('b'.code)
        var started = false
        c.beginVoiceSession { assertEquals("ab", host.text); started = true }
        assertFalse(started)
        executor.runAll()
        drain()
        assertTrue(started)
        assertEquals("ab", host.text)
    }

    @Test
    fun invalidatedVoiceStartLeavesWarmedEngineAvailable() {
        val host = RecordingEditor()
        val executor = ManualExecutor()
        val french = FakeEngine()
        val c = TextInputCoordinator(host, {}, { mode, _ ->
            if (mode == InputMode.FRENCH) french else DirectTextEngine()
        }, background = executor)
        c.onEditorStarted(false)
        c.selectMode(InputMode.FRENCH)
        var inputViewCurrent = true
        var started = false
        c.beginVoiceSession(isCurrent = { inputViewCurrent }) { started = true }

        // Hiding the input view changes the service lifecycle without a new
        // coordinator editor. Its queued callback still reaches the guard.
        inputViewCurrent = false
        executor.runAll()

        assertFalse(started)
        c.key('x'.code)
        assertTrue(french.requests.any { it.command == EngineCommand.Key('x'.code, 0) })
        assertFalse(french.requests.any { it.command is EngineCommand.Close })
    }

    @Test
    fun delayedVoiceStartIsDroppedWhenEditorChangesAndNewEngineStaysClean() {
        val host = RecordingEditor()
        val executor = ManualExecutor()
        val oldEngine = FakeEngine()
        val newEngine = FakeEngine()
        var frenchStarts = 0
        val c = TextInputCoordinator(
            editor = host,
            listener = {},
            engineFactory = { mode, _ ->
                if (mode == InputMode.FRENCH) {
                    if (frenchStarts++ == 0) oldEngine else newEngine
                } else {
                    DirectTextEngine()
                }
            },
            background = executor,
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.FRENCH)
        c.key('a'.code)
        val oldEditorGeneration = c.currentStamp.editorGeneration
        var started = false
        c.beginVoiceSession(
            isCurrent = { c.currentStamp.editorGeneration == oldEditorGeneration },
        ) { started = true }

        // onEditorStarted clears the warmup queue. The old voice continuation
        // must not survive that transition and reset the replacement engine.
        c.onEditorStarted(sensitive = false)
        executor.runAll()

        assertFalse(started)
        c.key('x'.code)
        assertTrue(newEngine.requests.any { request ->
            request.command is EngineCommand.Key &&
                (request.command as EngineCommand.Key).unicodeScalar == 'x'.code
        })
        assertFalse(oldEngine.requests.any { it.command is EngineCommand.Reset })
        assertFalse(newEngine.requests.any { it.command is EngineCommand.Reset })
    }

    @Test
    fun postedPanelFieldSwitchesAndSaveKeepEachFieldsAcceptedText() {
        val first = RecordingEditor()
        val second = RecordingEditor()
        var target = first
        val port = object : EditorPort by first {
            override fun setComposing(text: String) = target.setComposing(text)
            override fun commitText(text: String) = target.commitText(text)
            override fun finishComposing() = target.finishComposing()
        }
        val posted = ArrayDeque<() -> Unit>()
        val c = TextInputCoordinator(port, {}, { _, _ -> FakeEngine() }, mainPoster = { posted.addLast(it) })
        fun drain() { while (posted.isNotEmpty()) posted.removeFirst()() }
        c.onEditorStarted(false)
        drain()
        c.selectMode(InputMode.FRENCH)
        drain()
        c.key('a'.code)
        c.acceptCurrentComposition { target = second; c.onInputTargetSelection(0, 0) }
        c.key('b'.code)
        c.acceptCurrentComposition { target = first; c.onInputTargetSelection(1, 1) }
        c.key('c'.code)
        var saved = false
        c.acceptCurrentComposition {
            assertEquals("ac", first.text)
            assertEquals("b", second.text)
            saved = true
        }
        drain()
        assertTrue(saved)
    }

    @Test
    fun liveEngineErrorReleasesQueuedInputIntoDirectFallback() {
        val host = RecordingEditor()
        val posted = ArrayDeque<() -> Unit>()
        val fake = FakeEngine()
        val failing = TextEngine { request, emit ->
            if (request.command == EngineCommand.Key('a'.code, 0)) {
                emit(fake.state(request.stamp, Phase.ERROR, code = EngineCode.ENGINE_RUNTIME_FAILED))
                DispatchAck.Accepted
            } else fake.dispatch(request, emit)
        }
        val c = TextInputCoordinator(host, {}, { mode, _ -> if (mode == InputMode.FRENCH) failing else DirectTextEngine() },
            mainPoster = { posted.addLast(it) })
        fun drain() { while (posted.isNotEmpty()) posted.removeFirst()() }
        c.onEditorStarted(false)
        drain()
        c.selectMode(InputMode.FRENCH)
        drain()
        c.key('a'.code)
        c.key('b'.code)
        drain()
        assertEquals(InputMode.DIRECT, c.currentMode)
        assertEquals("b", host.text)
        c.key('c'.code)
        drain()
        assertEquals("bc", host.text)
    }

    @Test
    fun queuedCandidateThenBackspaceReopensBeforeNextLetter() {
        val host = RecordingEditor()
        val posted = ArrayDeque<() -> Unit>()
        val c = TextInputCoordinator(host, {}, { _, _ -> FakeEngine() }, mainPoster = { posted.addLast(it) })
        fun drain() { while (posted.isNotEmpty()) posted.removeFirst()() }
        c.onEditorStarted(false)
        drain()
        c.selectMode(InputMode.FRENCH)
        drain()
        "bo".forEach { c.key(it.code) }
        c.choose(0, "first")
        c.backspace()
        c.key('n'.code)
        drain()
        assertEquals("bon", host.text)
        c.backspace()
        drain()
        assertEquals("bo", host.text)
    }

    @Test
    fun candidateAutomaticSpaceJoinsFrenchPunctuation() {
        for ((punctuation, expected) in listOf(
            "," to "bonjour,", "." to "bonjour.", "!" to "bonjour!",
            ";" to "bonjour;", ":" to "bonjour:", "?" to "bonjour?",
        )) {
            val host = RecordingEditor()
            val posted = ArrayDeque<() -> Unit>()
            val c = TextInputCoordinator(host, {}, { _, _ -> FakeEngine() }, mainPoster = { posted.addLast(it) })
            fun drain() { while (posted.isNotEmpty()) posted.removeFirst()() }
            c.onEditorStarted(false)
            drain()
            c.selectMode(InputMode.FRENCH)
            drain()
            "bonjour".forEach { c.key(it.code) }
            c.choose(0, "first")
            c.key(punctuation.single().code)
            drain()
            assertEquals(expected, host.text)
        }
    }

    @Test
    fun frenchSpacingFollowsQueuedKeysAndKeepsTheNextWordEditable() {
        val host = RecordingEditor()
        val posted = ArrayDeque<() -> Unit>()
        val c = TextInputCoordinator(host, {}, { _, _ -> FakeEngine() }, mainPoster = { posted.addLast(it) })
        c.onEditorStarted(false)
        c.selectMode(InputMode.FRENCH)
        "bonjour".forEach { c.key(it.code) }
        c.choose(0, "first")
        c.pasteExternal("?")
        c.key('!'.code)
        c.key('é'.code)
        c.key('t'.code)
        while (posted.isNotEmpty()) posted.removeFirst()()
        assertEquals("bonjour?! ét", host.text)
        assertFalse(host.operations.contains("reopenComposing:bonjour"))
        c.backspace()
        while (posted.isNotEmpty()) posted.removeFirst()()
        assertEquals("bonjour?! é", host.text)
    }

    @Test
    fun frenchSpacingOnlyAppliesToAnImmediatelyFollowingLetter() {
        fun check(expected: String, action: TextInputCoordinator.() -> Unit) {
            val c = coordinator()
            c.onEditorStarted(false)
            c.selectMode(InputMode.FRENCH)
            c.action()
            assertEquals(expected, editor.text)
        }
        check("a, b") { key('a'.code); key(','.code); key('b'.code) }
        check("a, b") { key('a'.code); pasteExternal(","); space(); key('b'.code) }
        check("3,14") { pasteExternal("3"); key(','.code); pasteExternal("1"); pasteExternal("4") }
        check("a.b") { key('a'.code); key('.'.code); key('b'.code) }
        check(",b") { pasteExternal(","); onExternalEditorMutation(); key('b'.code) }
        check(",b") { pasteExternal(",", countStats = false); key('b'.code) }
    }

    @Test
    fun symbolPanelCommaRemovesOnlyCandidateAutomaticSpace() {
        val c = coordinator()
        c.onEditorStarted(false)
        c.selectMode(InputMode.FRENCH)
        "bonjour".forEach { c.key(it.code) }
        c.choose(0, "first")
        c.pasteExternal(",")
        assertEquals("bonjour,", editor.text)
    }

    @Test
    fun manuallyTypedSpaceIsNeverRemovedBeforePunctuation() {
        val c = coordinator()
        c.onEditorStarted(false)
        c.selectMode(InputMode.FRENCH)
        "bonjour".forEach { c.key(it.code) }
        c.space()
        c.pasteExternal(",")
        assertEquals("bonjour ,", editor.text)
    }

    @Test
    fun apostropheAfterPickedFrenchWordProducesExactElision() {
        val c = coordinator()
        c.onEditorStarted(false)
        c.selectMode(InputMode.FRENCH)
        c.key('l'.code)
        c.choose(0, "first")
        c.key('’'.code)
        "été".forEach { c.key(it.code) }
        c.enterRaw()
        assertEquals("l’été", editor.text)
    }

    @Test
    fun apostrophesInsideActiveFrenchCompositionReachHunspellAsOneWord() {
        for (apostrophe in listOf('\'', '’')) {
            val host = RecordingEditor()
            val events = mutableListOf<EngineEvent>()
            val fake = FakeEngine()
            val c = TextInputCoordinator(
                editor = host,
                listener = { events.add(it) },
                engineFactory = { _, _ -> fake },
            )
            c.onEditorStarted(false)
            c.selectMode(InputMode.FRENCH)
            c.key('l'.code)

            val requestsBeforeApostrophe = fake.requests.size
            val operationsBeforeApostrophe = host.operations.size
            c.key(apostrophe.code)
            assertEquals(
                EngineCommand.Key(apostrophe.code, 0),
                fake.requests.drop(requestsBeforeApostrophe).single().command,
            )
            assertFalse(host.operations.drop(operationsBeforeApostrophe).any {
                it.startsWith("commitText:") || it.startsWith("commitUntracked:") })

            "homme".forEach { c.key(it.code) }
            val word = "l${apostrophe}homme"
            assertEquals(word, events.last().state.rawInput)
            assertEquals(word, events.last().state.composing)
            assertTrue(host.operations.contains("setComposing:$word"))

            c.enterRaw()
            assertEquals(word, host.text)
            assertEquals(1, host.operations.count { it == "commitText:$word" })
        }
    }

    @Test
    fun postedEnterFromPreviousEditorDoesNotRunNewEditorAction() {
        val host = RecordingEditor()
        val posted = ArrayDeque<() -> Unit>()
        val c = TextInputCoordinator(host, {}, { _, _ -> DirectTextEngine() }, mainPoster = { posted.addLast(it) })
        c.onEditorStarted(false)
        while (posted.isNotEmpty()) posted.removeFirst()()
        c.enterRaw()
        c.onEditorStarted(false)
        while (posted.isNotEmpty()) posted.removeFirst()()
        assertFalse(host.operations.contains("performEditorAction"))
    }

    @Test
    fun stalledWarmupTimeoutReplaysAcceptedKeysToDirect() {
        val host = RecordingEditor()
        val delays = mutableListOf<() -> Unit>()
        val c = TextInputCoordinator(host, {}, { _, _ -> FakeEngine() }, background = ManualExecutor(),
            delayPoster = { _, block -> delays.add(block); { delays.remove(block); Unit } })
        c.onEditorStarted(false)
        c.selectMode(InputMode.FRENCH)
        c.key('a'.code)
        delays.single()()
        assertEquals("a", host.text)
        assertEquals(InputMode.DIRECT, c.currentMode)
    }

    @Test
    fun warmupTimeoutCancelledOnReadyReplacementAndClose() {
        val scheduled = mutableListOf<() -> Unit>()
        val executor = ManualExecutor()
        val c = TextInputCoordinator(RecordingEditor(), {}, { _, _ -> FakeEngine() }, background = executor,
            delayPoster = { _, block -> scheduled.add(block); { scheduled.remove(block); Unit } })
        c.onEditorStarted(false)
        c.selectMode(InputMode.FRENCH)
        val obsolete = scheduled.single()
        c.selectMode(InputMode.RUSSIAN)
        assertEquals(1, scheduled.size)
        obsolete()
        assertEquals(InputMode.RUSSIAN, c.currentMode)
        executor.runAll()
        assertTrue(scheduled.isEmpty())
        c.selectMode(InputMode.FRENCH)
        assertEquals(1, scheduled.size)
        c.close()
        assertTrue(scheduled.isEmpty())
    }

    @Test
    fun g2B06EditorTransitionsCloseEveryEngineSession() {
        val created = mutableListOf<FakeEngine>()
        editor = RecordingEditor()
        events = mutableListOf()
        val c = TextInputCoordinator(
            editor = editor,
            listener = { events.add(it) },
            engineFactory = { _, _ -> FakeEngine().also { created.add(it) } },
        )
        repeat(100) { index ->
            c.onEditorStarted(sensitive = index % 2 == 0)
        }
        assertEquals(100, created.size)
        // Every session except the live one was explicitly closed (create/close
        // balance); no native session leaks across editor transitions.
        assertTrue(created.dropLast(1).all { it.stamp == null })
        org.junit.Assert.assertNotNull(created.last().stamp)
    }

    @Test
    fun g2B07EnterConsumesComposingFlag() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        c.key('n'.code)
        c.key('i'.code)
        c.enterRaw()
        // Enter committed the raw composing text: the host editor action
        // must be suppressed.
        assertTrue(c.enterConsumedComposing)
        assertTrue(editor.operations.contains("commitText:ni"))

        // In direct mode with an empty session, Enter falls through to the
        // editor action.
        val c2 = coordinator()
        c2.onEditorStarted(sensitive = false)
        c2.enterRaw()
        assertFalse(c2.enterConsumedComposing)
    }

    @Test
    fun selectModeLandsPinyinRawBeforeSwitchingAway() {
        // Switching away from PINYIN/DOUBLE_PINYIN commits the
        // raw buffer instead of dropping it (design §5.2 - the old
        // finishComposing was a no-op: the letters vanished with the
        // session close).
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        c.key('n'.code)
        c.key('i'.code)
        c.selectMode(InputMode.DIRECT)
        assertTrue(editor.operations.contains("commitText:ni"))
    }

    @Test
    fun selectModeLandsFrenchSpanOnceWithoutDoubleWrite() {
        // Review P1-2: French composes through an editor span; the switch
        // must land it exactly ONCE (finishComposing path, no raw commit
        // appending a second copy - "bonbon" regression guard).
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.FRENCH)
        c.key('b'.code)
        c.key('o'.code)
        c.selectMode(InputMode.DIRECT)
        // No raw-buffer commit for span modes at all - the span lands via
        // the finishComposing path and a second copy never appears.
        assertFalse(editor.operations.contains("commitText:bo"))
        assertFalse(editor.operations.contains("commitText:bobo"))
    }

    @Test
    fun acceptCurrentCompositionCommitsChineseRawExactlyOnceAndResetsEngine() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        c.key('n'.code)
        c.key('i'.code)

        assertEquals(DispatchAck.Accepted, c.acceptCurrentComposition())
        assertEquals(1, editor.operations.count { it == "commitText:ni" })
        assertEquals(1, fake.requests.count { it.command == EngineCommand.Reset })

        // A lifecycle callback or repeated explicit switch must not land the
        // raw buffer a second time after the coordinator reset.
        c.acceptCurrentComposition()
        assertEquals(1, editor.operations.count { it == "commitText:ni" })
        assertEquals(1, fake.requests.count { it.command == EngineCommand.Reset })
    }

    @Test
    fun acceptCurrentCompositionFinishesFrenchSpanExactlyOnce() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.FRENCH)
        c.key('b'.code)
        c.key('o'.code)

        val before = editor.operations.count { it == "finishComposing" }
        c.acceptCurrentComposition()

        assertEquals(before + 1, editor.operations.count { it == "finishComposing" })
        assertEquals(1, fake.requests.count { it.command == EngineCommand.Reset })
        c.acceptCurrentComposition()
        assertEquals(before + 1, editor.operations.count { it == "finishComposing" })
    }

    @Test
    fun frenchWordSpaceThenBackspaceReopensTheWordInTheEngine() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.FRENCH)
        c.key('b'.code)
        c.key('o'.code)
        c.space()

        assertEquals(1, editor.operations.count { it == "commitText:bo " })
        val before = editor.operations.size
        c.backspace()

        val reopened = editor.operations.drop(before)
        assertEquals(0, reopened.count { it == "sendDeleteKey" })
        assertTrue(reopened.contains("reopenComposing:bo"))
        assertEquals("bo", editor.text)
        c.key('n'.code)
        assertEquals("bon", editor.text)
        assertEquals(1, editor.operations.count { it == "commitText:bo " })
        assertTrue(fake.requests.any { it.command == EngineCommand.RestoreWord("bo") })
    }

    @Test
    fun frenchBackspaceRestoresOnlyTheCompleteWordAndOneCandidateState() {
        for (word in listOf("bonjour", "été", "aujourd’hui", "c'était")) {
            val c = coordinator()
            c.onEditorStarted(false)
            c.selectMode(InputMode.FRENCH)
            word.forEach { c.key(it.code) }
            c.space()
            assertEquals("$word ", editor.text)
            val before = events.size
            val operations = editor.operations.size
            val requests = fake.requests.size
            c.backspace()
            assertEquals(listOf(word), events.drop(before).map { it.state.composing })
            assertEquals(listOf("reopenComposing:$word"), editor.operations.drop(operations))
            assertEquals(listOf(EngineCommand.RestoreWord(word)), fake.requests.drop(requests).map { it.command })
            c.backspace()
            assertEquals(word.dropLast(1), editor.text)
            c.key('x'.code)
            assertEquals(word.dropLast(1) + "x", editor.text)
        }
    }

    @Test
    fun russianWordSpaceThenBackspaceUsesTheSameUndoTransaction() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.RUSSIAN)
        c.key('я'.code)
        c.space()
        val before = editor.operations.size

        c.backspace()

        val reopened = editor.operations.drop(before)
        assertEquals(0, reopened.count { it == "sendDeleteKey" })
        assertTrue(reopened.contains("reopenComposing:я"))
    }

    @Test
    fun newCharacterInvalidatesWordUndoBeforeBackspace() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.FRENCH)
        c.key('b'.code)
        c.space()
        val before = editor.operations.size

        c.key('x'.code)
        c.backspace()

        val after = editor.operations.drop(before)
        assertFalse(after.contains("sendDeleteKey"))
        assertFalse(after.contains("setComposing:b"))
    }

    @Test
    fun hostSelectionChangeInvalidatesWordUndo() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.FRENCH)
        c.key('b'.code)
        c.space()
        val before = editor.operations.size

        c.onEditorSelectionChanged(0, 0, 0, 0)
        c.backspace()

        val after = editor.operations.drop(before)
        assertEquals(listOf("sendDeleteKey"), after)
    }

    @Test
    fun ownCommitSelectionCallbackDoesNotInvalidateWordUndo() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.FRENCH)
        c.key('b'.code)
        c.space()
        val before = editor.operations.size

        // Simulate InputMethodService.onUpdateSelection for the commit that
        // inserted "b ": the coordinator must distinguish it from a host
        // cursor move arriving after the commit.
        c.onEditorSelectionChanged(1, 1, 2, 2)
        c.backspace()

        val reopened = editor.operations.drop(before)
        assertEquals(0, reopened.count { it == "sendDeleteKey" })
        assertTrue(reopened.contains("reopenComposing:b"))
    }

    private fun assertStalePagingKeepsWordUndo(
        page: (TextInputCoordinator, Long) -> DispatchAck,
    ) {
        for (commitKind in listOf("choose", "space")) {
            val c = coordinator()
            c.onEditorStarted(sensitive = false)
            c.selectMode(InputMode.FRENCH)
            c.key('b'.code)
            c.key('o'.code)
            val oldPageRevision = fake.revision

            val commitAck = if (commitKind == "choose") {
                c.choose(oldPageRevision, "first")
            } else {
                c.space()
            }
            assertEquals(DispatchAck.Accepted, commitAck)

            // The page request was built from the pre-commit page. The engine
            // rejects it, while browsing must leave the just-committed word
            // undo transaction untouched.
            assertEquals(
                DispatchAck.Rejected(EngineCode.STALE_REVISION),
                page(c, oldPageRevision),
            )
            val before = editor.operations.size
            c.backspace()
            val reopened = editor.operations.drop(before)
            assertEquals(commitKind, 0, reopened.count { it == "sendDeleteKey" })
            assertTrue(commitKind, reopened.any { it == "reopenComposing:bo" })
        }
    }

    @Test
    fun staleNextPageDoesNotInvalidateChooseOrSpaceWordUndo() {
        assertStalePagingKeepsWordUndo { c, revision -> c.pageNext(revision) }
    }

    @Test
    fun stalePreviousPageDoesNotInvalidateChooseOrSpaceWordUndo() {
        assertStalePagingKeepsWordUndo { c, revision -> c.pagePrevious(revision) }
    }

    @Test
    fun pasteExternalStopsVoiceClearsEngineAndCommits() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        c.key('n'.code)
        // The pinyin preedit never reaches the editor.
        assertEquals(0, editor.operations.count { it.startsWith("setComposing") })
        val ack = c.pasteExternal("粘贴内容")
        assertEquals(DispatchAck.Accepted, ack)
        // onEditorStarted already guards once; the paste guards again.
        assertEquals(2, asrGuardCalls)
        // Engine buffer was reset through the normal command path…
        assertTrue(fake.requests.any { it.command == EngineCommand.Reset })
        // …the live composition LANDED before the paste. The preedit has no
        // editor span since #8, so the coordinator commits its raw buffer
        // explicitly - the old setComposing("") wipe dropped it (the
        // flick-drops-composition bug).
        assertTrue(editor.operations.contains("commitText:n"))
        assertTrue(
            editor.operations.indexOf("commitText:n") <
                editor.operations.indexOf("commitText:粘贴内容"),
        )
        // …and the pasted text committed once.
        assertEquals(1, editor.operations.count { it == "commitText:粘贴内容" })
        // The async Reset event finds no active composing span afterwards.
        c.key('a'.code)
        val last = events.last()
        assertEquals("a", last.state.composing)
    }

    @Test
    fun clearComposingResetsEngineAndRestoresDirect() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.key('n'.code)
        c.key('i'.code)
        assertTrue(editor.operations.any { it.startsWith("setComposing") })
        val ack = c.clearComposing()
        assertEquals(DispatchAck.Accepted, ack)
        // Engine buffer cleared through the Reset command path…
        assertTrue(fake.requests.any { it.command == EngineCommand.Reset })
        // …and the composing span scrubbed exactly like pasteExternal.
        assertTrue(editor.operations.count { it == "setComposing:" } >= 1)
        // Nothing is committed: the next keystroke starts fresh.
        val before = editor.operations.size
        c.key('a'.code)
        assertTrue(editor.operations.size > before)
        assertEquals("a", events.last().state.composing)
    }

    @Test
    fun clearComposingDuringVoiceKeepsEditorSpan() {
        // Review P2: while a voice session owns the editor span (ASR
        // partial), × must reset only the engine pinyin buffer - scrubbing
        // would wipe the partial text the recognizer is streaming in.
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.key('n'.code)
        c.key('i'.code)
        val before = editor.operations.count { it.startsWith("setComposing") }
        val ack = c.clearComposing(scrubEditor = false)
        assertEquals(DispatchAck.Accepted, ack)
        assertTrue(fake.requests.any { it.command == EngineCommand.Reset })
        // The direct scrub is skipped; the engine Reset still flows back as a
        // state event, whose empty-composing sync clears the dead span once
        // (by design - it is what erases a stale pinyin preedit everywhere).
        val after = editor.operations.count { it.startsWith("setComposing") }
        assertEquals(before + 1, after)
        assertEquals(0, editor.operations.count { it.startsWith("commitText") })
    }

    @Test
    fun clearComposingWithoutCompositionIsHarmless() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        val ack = c.clearComposing()
        assertEquals(DispatchAck.Accepted, ack)
        assertTrue(fake.requests.any { it.command == EngineCommand.Reset })
        assertEquals(0, editor.operations.count { it.startsWith("commitText") })
    }

    @Test
    fun pasteExternalAfterComposingDoesNotStackPreedit() {
        val c = coordinator()
        c.onEditorStarted(sensitive = false)
        c.key('n'.code)
        c.pasteExternal("已粘贴")
        // Next keystroke must open a fresh preedit over the committed text,
        // not a second composing span layered after the engine's stale buffer.
        c.key('h'.code)
        assertEquals("h", events.last().state.composing)
        val editorOps = editor.operations.filter {
            it.startsWith("setComposing") || it.startsWith("commitText") || it.startsWith("commitUntracked")
        }
        assertEquals("setComposing:n", editorOps.first())
        assertEquals("setComposing:h", editorOps.last())
        assertTrue(editorOps.contains("commitText:已粘贴"))
        // Exactly one fresh preedit after the paste (no stacked second span).
        assertEquals("setComposing:h", editorOps.last())
    }

    // ---- 统一降级（mode-fallback §2）：状态、通知、恢复、重试 ----

    @Test
    fun warmupTimeoutDegradesWithReasonAndReplaysQueueIntoDirect() {
        var fireTimeout: (() -> Unit)? = null
        val slow = FakeEngine()
        slow.onStart = { _, _ -> }
        events = mutableListOf()
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.PINYIN) slow else DirectTextEngine()
            },
            asrGuard = {},
            background = java.util.concurrent.Executor { },
            delayPoster = { _, block -> fireTimeout = block; {} },
        )
        c.selectMode(InputMode.PINYIN)
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
        assertFalse(editor.operations.any { it.startsWith("commitText") })
        assertNull(c.engineDegrade)
        // 超时触发：统一降级，seq=1、reason=WARMUP_TIMEOUT、单次通知事件。
        fireTimeout?.invoke()
        val notice = events.last { it.degrade != null }
        assertTrue(notice.degradedActive)
        assertEquals(DegradeReason.WARMUP_TIMEOUT, notice.degrade?.reason)
        assertEquals(InputMode.PINYIN, notice.degrade?.failedMode)
        assertEquals(InputMode.DIRECT, c.currentMode)
        assertEquals(1L, c.engineDegrade?.seq)
        // warmup 期间排队的键重放进 Direct = 字面 commit。
        assertTrue(editor.operations.contains("commitText:x"))
        // 降级 Direct 自己的 READY 不清除 degraded 状态。
        assertEquals(InputMode.PINYIN, c.engineDegrade?.failedMode)
    }

    @Test
    fun retriedModeReadyClearsDegradeAndEmitsRecovery() {
        var throwForPinyin = true
        events = mutableListOf()
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.PINYIN && throwForPinyin) throw IllegalStateException("boom")
                FakeEngine()
            },
            asrGuard = {},
            // pending warmup 的 Start 在 background 里派发，必须同步执行
            // 才能让 READY 在本次 selectMode 内落地。
            background = java.util.concurrent.Executor { it.run() },
        )
        c.selectMode(InputMode.PINYIN)
        assertEquals(DegradeReason.ENGINE_FACTORY_FAILED, c.engineDegrade?.reason)
        // 重试：工厂恢复 → warmup → 引擎 READY 落地 → 清除 + 恢复通知。
        throwForPinyin = false
        c.selectMode(InputMode.PINYIN)
        assertNull(c.engineDegrade)
        val recovered = events.last { it.degrade != null && !it.degradedActive }
        assertEquals(InputMode.PINYIN, recovered.degrade?.failedMode)
        assertEquals(InputMode.PINYIN, c.currentMode)
    }

    @Test
    fun factoryThrowDegradesThroughTheUnifiedTransition() {
        events = mutableListOf()
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.PINYIN) throw IllegalStateException("boom")
                DirectTextEngine()
            },
            asrGuard = {},
        )
        c.selectMode(InputMode.PINYIN)
        // 旧实现：静默用 Direct 服务且保留目标模式标签。新链：显式降级。
        val notice = events.last { it.degrade != null }
        assertTrue(notice.degradedActive)
        assertEquals(DegradeReason.ENGINE_FACTORY_FAILED, notice.degrade?.reason)
        assertEquals(InputMode.PINYIN, c.engineDegrade?.failedMode)
        assertEquals(InputMode.DIRECT, c.currentMode)
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
        assertTrue(editor.operations.contains("commitText:x"))
    }

    @Test
    fun queueOverflowDegradesWithOverflowReasonAndKeepsEveryKey() {
        val slow = FakeEngine()
        slow.onStart = { _, _ -> }
        events = mutableListOf()
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.PINYIN) slow else DirectTextEngine()
            },
            asrGuard = {},
            background = java.util.concurrent.Executor { },
        )
        c.selectMode(InputMode.PINYIN)
        repeat(257) { c.key('a'.code) }
        val notice = events.last { it.degrade != null }
        assertEquals(DegradeReason.QUEUE_OVERFLOW, notice.degrade?.reason)
        assertEquals(InputMode.PINYIN, notice.degrade?.failedMode)
        // 无键丢失：全部 257 个都重放进了 Direct。
        assertEquals(257, editor.operations.count { it == "commitText:a" })
    }

    @Test
    fun recreateDuringWarmupStillSwapsAndRestartsEngine() {
        var swapRan = false
        events = mutableListOf()
        val slow = FakeEngine()
        slow.onStart = { _, _ -> }
        val executor = java.util.concurrent.Executor { it.run() }
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.PINYIN) slow else DirectTextEngine()
            },
            asrGuard = {},
            background = executor,
        )
        c.selectMode(InputMode.PINYIN) // warmup 挂起，interim Direct 未启动
        c.recreateEngineSession { swapRan = true }
        assertTrue(swapRan)
        // 旧实现死链：swap 永不执行、closed=true、后续键全被拒。
        // 新链：swap 执行、引擎按原模式重启、键入照常排队。
        assertTrue(c.engineWarming)
        assertEquals(InputMode.PINYIN, c.currentMode)
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
    }

    @Test
    fun passwordEntryClearsDegradeAndLeavingRetriesSavedMode() {
        events = mutableListOf()
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.PINYIN) throw IllegalStateException("boom")
                DirectTextEngine()
            },
            asrGuard = {},
        )
        c.selectMode(InputMode.PINYIN)
        assertEquals(InputMode.PINYIN, c.engineDegrade?.failedMode)
        // 密码栏进入是主动 Direct：清除降级，不残留「点模式键重试」。
        c.enterPasswordField()
        assertNull(c.engineDegrade)
        assertEquals(InputMode.DIRECT, c.currentMode)
        // 离开密码栏回到 savedUserMode(PINYIN)：工厂仍抛 → 再次降级（新 seq）。
        c.leavePasswordField()
        assertEquals(InputMode.PINYIN, c.engineDegrade?.failedMode)
        assertEquals(2L, c.engineDegrade?.seq)
    }

    // ---- codex round-4 评审吸收（重建竞态 / 在途键丢失 / 运行时死亡）----

    /** 生产形态的测试世界：mainPoster 排队（事件与回调异步落地），
     *  background 内联执行（引擎 Start/Close 立即派发）。 */
    private fun queuedWorld(
        slow: FakeEngine,
        mainQueue: ArrayDeque<() -> Unit>,
    ): TextInputCoordinator {
        events = mutableListOf()
        return TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.PINYIN) slow else DirectTextEngine()
            },
            asrGuard = {},
            background = java.util.concurrent.Executor { task -> task.run() },
            mainPoster = { block -> mainQueue.add(block) },
        )
    }

    private fun drain(queue: ArrayDeque<() -> Unit>) {
        while (queue.isNotEmpty()) queue.removeFirst()()
    }

    @Test
    fun doubleRecreateStillSwapsAndRestartsEngine() {
        val slow = FakeEngine()
        slow.onStart = { _, _ -> }
        val queue = ArrayDeque<() -> Unit>()
        val c = queuedWorld(slow, queue)
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        drain(queue) // warmup READY 落地 → 拼音 live
        assertEquals(InputMode.PINYIN, c.currentMode)
        var swapRan = false
        c.recreateEngineSession { swapRan = true } // #1：Close 已派发、结果在途
        c.recreateEngineSession { swapRan = true } // #2：必须继承 #1 未完成的关闭
        drain(queue)
        assertTrue(swapRan)
        drain(queue) // beginSession → startEngine 的 LOADING 事件
        // 旧实现：#2 的 Close 拒绝后无回调，swap 永不执行且整链死锁。
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
        assertEquals(InputMode.PINYIN, c.currentMode)
        drain(queue)
    }

    @Test
    fun newEditorStartInvalidatesAnInFlightRecreate() {
        val slow = FakeEngine()
        slow.onStart = { _, _ -> }
        val queue = ArrayDeque<() -> Unit>()
        val c = queuedWorld(slow, queue)
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        drain(queue)
        var swapRan = false
        c.recreateEngineSession { swapRan = true } // Close 回调在途
        // 焦点跳到新编辑器：在途 recreate 必须整链作废，不得在新会话下换目录。
        c.onEditorStarted(sensitive = false)
        drain(queue)
        assertFalse(swapRan)
        // 协调器保持健康：新会话引擎照常服务键入。
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
        drain(queue)
    }

    @Test
    fun pendingCloseErrorAbortsSwapButRestartsEngine() {
        val slow = FakeEngine()
        slow.onStart = { _, _ -> }
        val queue = ArrayDeque<() -> Unit>()
        val c = queuedWorld(slow, queue)
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN) // warmup 挂起：live 是未启动的 interim Direct
        drain(queue)
        // warmup 引擎的 Close 失败：引擎可能仍握着 userdb 目录 → 放弃 swap。
        slow.onClose = { request, emit ->
            emit(
                EngineEvent(
                    request.stamp, 9L, Phase.ERROR,
                    EngineState("", "", emptyList(), false, false, null),
                    false, EngineCode.ENGINE_RUNTIME_FAILED,
                ),
            )
        }
        var swapRan = false
        c.recreateEngineSession { swapRan = true }
        drain(queue)
        assertFalse(swapRan)
        // 引擎仍按原模式重启（不换目录），键入照常。
        drain(queue)
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
        assertEquals(InputMode.PINYIN, c.currentMode)
        drain(queue)
    }

    @Test
    fun failedCloseBlocksLaterSwapsForThatEngine() {
        val slow = FakeEngine()
        slow.onStart = { _, _ -> }
        val queue = ArrayDeque<() -> Unit>()
        val c = queuedWorld(slow, queue)
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        drain(queue)
        // 第一次 recreate：Close 失败 → 放弃 swap（round-4 R4-2）。
        slow.onClose = { request, emit ->
            emit(
                EngineEvent(
                    request.stamp, 9L, Phase.ERROR,
                    EngineState("", "", emptyList(), false, false, null),
                    false, EngineCode.ENGINE_RUNTIME_FAILED,
                ),
            )
        }
        var swapRan = false
        c.recreateEngineSession { swapRan = true }
        drain(queue)
        assertFalse(swapRan)
        // 第二次 recreate：Close 被已关闭（但关闭失败过的）引擎拒绝。
        // 「拒绝」不等于「安全关闭」——同一引擎不得再换目录。
        slow.onClose = null
        var swapRan2 = false
        c.recreateEngineSession { swapRan2 = true }
        drain(queue)
        drain(queue)
        assertFalse(swapRan2)
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
        drain(queue)
    }

    @Test
    fun overflowDuringReplayKeepsTheInFlightKey() {
        val queue = ArrayDeque<() -> Unit>()
        events = mutableListOf()
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { _, _ -> DirectTextEngine() },
            asrGuard = {},
            background = java.util.concurrent.Executor { },
            mainPoster = { block -> queue.add(block) },
        )
        c.onEditorStarted(sensitive = false)
        // 'x' 已派发、其提交事件还在 main 队列里；随后 257 键打满队列上限。
        c.key('x'.code)
        repeat(257) { c.key('a'.code) }
        drain(queue)
        // codex 探针：旧实现溢出即降级 → 换 stamp → 'x' 的提交事件被 stamp
        // 检查丢弃（丢键）。修复后降级推迟到在途事件落地之后。
        assertEquals(1, editor.operations.count { it == "commitText:x" })
        assertEquals(257, editor.operations.count { it == "commitText:a" })
    }

    @Test
    fun unexpectedEngineCloseDegradesWithRuntimeReason() {
        val dying = FakeEngine()
        events = mutableListOf()
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.PINYIN) dying else DirectTextEngine()
            },
            asrGuard = {},
            background = java.util.concurrent.Executor { task -> task.run() },
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN) // 内联 poster：warmup READY 同步落地
        assertEquals(InputMode.PINYIN, c.currentMode)
        // 组合中的键：preedit 只在协调器/键盘 UI，未提交。
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
        assertTrue(editor.operations.none { it.startsWith("commitText") })
        // 引擎自灭（进程内崩溃/abort）：一条没人请求的 CLOSED。revision
        // 接续在途组合事件（=3），否则被 revision 门提前丢弃，测不到
        // closed 提前赋值的同步重入路径（round-6 R6-2）。降级是强制切模式：
        // 未确认组合按原串落盘（IN-04），不随引擎消失。
        c.onEngineEvent(
            EngineEvent(
                dying.stamp!!, 4L, Phase.CLOSED,
                EngineState("", "", emptyList(), false, false, null),
                true, EngineCode.ENGINE_RUNTIME_FAILED,
            ),
        )
        assertEquals(DegradeReason.ENGINE_RUNTIME_FAILED, c.engineDegrade?.reason)
        assertEquals(InputMode.PINYIN, c.engineDegrade?.failedMode)
        assertEquals(InputMode.DIRECT, c.currentMode)
        assertTrue(editor.operations.contains("commitText:x"))
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
        assertEquals(2, editor.operations.count { it == "commitText:x" })
        // 内联 mainPoster + 内联 background：降级自身发起的 Close 同步回
        // CLOSED，不得被当成「意外死亡」再次降级（round-5 R5-4）。
        assertEquals(
            1,
            events.count { it.degrade != null && it.degradedActive },
        )
        assertEquals(1L, c.engineDegrade?.seq)
    }

    @Test
    fun liveCloseErrorRestartsInTheUserModeWithoutDegrading() {
        val slow = FakeEngine() // 默认 onStart：READY 落地，拼音引擎真正 live
        val queue = ArrayDeque<() -> Unit>()
        val c = queuedWorld(slow, queue)
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        drain(queue)
        assertEquals(InputMode.PINYIN, c.currentMode)
        assertFalse(c.engineWarming)
        // live 引擎的 Close 失败：swap 放弃，但引擎必须按用户模式（拼音）
        // 原地重启——ERROR 事件是「关闭失败」，不是「引擎运行失败」，
        // 不得触发降级把模式掀成 Direct（round-5 R5-2）。
        slow.onClose = { request, emit ->
            emit(
                EngineEvent(
                    request.stamp, 9L, Phase.ERROR,
                    EngineState("", "", emptyList(), false, false, null),
                    false, EngineCode.ENGINE_RUNTIME_FAILED,
                ),
            )
        }
        var swapRan = false
        c.recreateEngineSession { swapRan = true }
        drain(queue)
        drain(queue)
        assertFalse(swapRan)
        assertNull(c.engineDegrade)
        assertEquals(InputMode.PINYIN, c.currentMode)
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
        drain(queue)
    }

    @Test
    fun runtimeErrorDegradeLandsSpanCompositionExactlyOnce() {
        val fr = FakeEngine()
        events = mutableListOf()
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.FRENCH) fr else DirectTextEngine()
            },
            asrGuard = {},
            background = java.util.concurrent.Executor { task -> task.run() },
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.FRENCH)
        assertTrue(c.key('x'.code) == DispatchAck.Accepted)
        // 法语是编辑器 span 模式：组合文本已在宿主 span 里。
        assertTrue(c.currentStamp != null)
        // 引擎运行时失败 → 降级。span 经 finishComposing 落地一次；
        // 不得再 commitText(raw) 把同一个词第二次写进编辑器（round-5 R5-3）。
        c.onEngineEvent(
            EngineEvent(
                c.currentStamp, 50L, Phase.ERROR,
                EngineState("", "x", emptyList(), true, false, null),
                false, EngineCode.ENGINE_RUNTIME_FAILED,
            ),
        )
        assertEquals(DegradeReason.ENGINE_RUNTIME_FAILED, c.engineDegrade?.reason)
        assertEquals(InputMode.DIRECT, c.currentMode)
        assertEquals(0, editor.operations.count { it.startsWith("commitText") })
        assertEquals(1, editor.operations.count { it == "finishComposing" })
    }

    // 诊断链路（双拼字母直上屏故障分析）：sink 收到降级链关键事件，
    // 包括「隐式恢复清徽标」的证据（endVoiceSession → startEngine
    // target=direct 而 degradedBefore 仍是双拼降级）。
    @Test
    fun diagnosticsSinkCapturesTheDegradeChain() {
        val lines = mutableListOf<String>()
        events = mutableListOf()
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.PINYIN) throw IllegalStateException("boom")
                DirectTextEngine()
            },
            asrGuard = {},
            diagnosticSink = { lines.add(it) },
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        assertTrue("editorStart logged", lines.any { it.startsWith("editorStart ") })
        assertTrue("startEngine with clean degrade state", lines.any { it == "startEngine target=pinyin degradedBefore=none" })
        assertTrue("degrade event", lines.any { it.contains("degrade failedMode=pinyin reason=ENGINE_FACTORY_FAILED") })
        assertTrue("replayQueue logged", lines.any { it.startsWith("replayQueue") })
        // 降级后 endVoiceSession：重试失败模式（旧实现是 target=direct
        // 的静默恢复并清角标，1.0.12 修复）。
        val before = lines.size
        c.endVoiceSession()
        assertTrue(
            "endVoiceSession logged",
            lines.drop(before).any { it == "endVoiceSession mode=direct inPasswordField=false" },
        )
        assertTrue(
            "voice end retries the failed mode over a degraded state",
            lines.any { it == "startEngine target=pinyin degradedBefore=pinyin/ENGINE_FACTORY_FAILED/seq=1" },
        )
        assertEquals(DegradeReason.ENGINE_FACTORY_FAILED, c.engineDegrade?.reason)
    }

    // 1.0.12 自愈：降级态下语音结束/会话重建 = 重试失败模式，重试中
    // 保留降级角标，真引擎 READY 落地后清除并发恢复通知。
    @Test
    fun degradedVoiceEndRetriesTheFailedModeInsteadOfSilentDirect() {
        var throwForPinyin = true
        events = mutableListOf()
        val c = TextInputCoordinator(
            editor = RecordingEditor().also { editor = it },
            listener = { events.add(it) },
            engineFactory = { mode, _ ->
                if (mode == InputMode.PINYIN && throwForPinyin) throw IllegalStateException("boom")
                FakeEngine()
            },
            asrGuard = {},
            // pending warmup 的 Start 在 background 里派发，同步执行让
            // READY 在本次调用内落地。
            background = java.util.concurrent.Executor { it.run() },
        )
        c.onEditorStarted(sensitive = false)
        c.selectMode(InputMode.PINYIN)
        assertEquals(DegradeReason.ENGINE_FACTORY_FAILED, c.engineDegrade?.reason)
        throwForPinyin = false
        c.endVoiceSession()
        // 重试失败模式而不是续跑 Direct；同步引擎下 READY 当场落地 →
        // 清除 + 恢复通知（自愈）。重试中保留角标的中间态由
        // diagnosticsSinkCapturesTheDegradeChain 的诊断行断言覆盖。
        assertEquals(InputMode.PINYIN, c.currentMode)
        assertNull(c.engineDegrade)
        val recovered = events.last { it.degrade != null && !it.degradedActive }
        assertEquals(InputMode.PINYIN, recovered.degrade?.failedMode)
    }

    // 用户 2026-11-21 报告：收起键盘再弹出后，删回中间不再联删；以及
    // 清空/删除后输入（不成对（pairSkip known=false）。下面四条覆盖
    // 两条修复链路：成对归属跨收起复活、宿主快照求证恢复位置可信。

    @Test
    fun pairResumesAcrossKeyboardHideWhenIdentityAndCaretMatch() {
        val c = coordinator()
        c.onEditorStarted(false, editorIdentity = "pkg/1/7")
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        assertEquals("()", editor.text)
        // 收起：ColorOS 会先回一条「无编辑器」的会话开始，再回真编辑器。
        c.onEditorViewHidden("pkg/1/7")
        c.onEditorStarted(false, hasEditor = false)
        c.onEditorStarted(false, initialSelectionStart = 1, editorIdentity = "pkg/1/7")
        c.backspace()
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
        assertEquals(0, editor.caret)
    }

    @Test
    fun pairDoesNotResumeForADifferentEditor() {
        val c = coordinator()
        c.onEditorStarted(false, editorIdentity = "pkg/1/7")
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.onEditorViewHidden("pkg/1/7")
        // 换了输入框（身份不同）：不复活，退格照常只删一个字符。
        c.onEditorStarted(false, initialSelectionStart = 1, editorIdentity = "pkg/9/3")
        c.backspace()
        assertEquals(")", editor.text)
    }

    @Test
    fun pairResumesWhenTheCaretMovedInsideTheSameEditor() {
        // 收起期间点了别处（光标从中间挪到末尾）：文本没变，配对坐标
        // 仍然有效——重开后删回中间照样联删（用户 2026-11-21 场景）。
        val c = coordinator()
        c.onEditorStarted(false, editorIdentity = "pkg/1/7")
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.onEditorViewHidden("pkg/1/7")
        c.onEditorStarted(false, initialSelectionStart = 2, editorIdentity = "pkg/1/7")
        editor.caret = 2
        // 光标在右符号之后：删掉右符号，不算对内删除，但归属保留。
        c.backspace()
        assertEquals("(", editor.text)
        c.onEditorSelectionChanged(2, 2, 1, 1)
        // 回到中间：下一次退格联删。
        c.backspace()
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
    }

    @Test
    fun viewShownWithoutANewSessionResumesThePair() {
        val c = coordinator()
        c.onEditorStarted(false, editorIdentity = "pkg/1/7")
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.onEditorViewHidden("pkg/1/7")
        // 同会话重显示（宿主不发 onStartInput 的场合）。
        c.onEditorViewShown()
        c.backspace()
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
    }

    @Test
    fun hostCaretMoveInsideThePairKeepsJointDelete() {
        // 2026-11-21 第二现场：（）里打两个字符后，手指点回对里（宿主
        // 只回选区、不回文本改动），再一路退格——归属必须还在，删回
        // 中间仍联删。旧实现把任何非预期回声都当外部编辑，点一下就把
        // 记录清掉，最后只剩单删。
        val c = coordinator()
        c.onEditorStarted(false)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        c.pasteExternal("ab")
        assertEquals("(ab)", editor.text)
        // 手指点进对里再点回末尾：宿主只回选区、不回文本改动。
        editor.caret = 2
        c.onEditorSelectionChanged(3, 3, 2, 2)
        editor.caret = 3
        c.onEditorSelectionChanged(2, 2, 3, 3)
        // 删掉对里的两个字符，回到中间。
        c.backspace()
        c.onEditorSelectionChanged(3, 3, 2, 2)
        c.backspace()
        c.onEditorSelectionChanged(2, 2, 1, 1)
        assertEquals("()", editor.text)
        // 回到中间：联删。
        val delBefore = editor.operations.count { it == "sendDeleteKey" }
        c.backspace()
        c.onEditorSelectionChanged(1, 1, 2, 2)
        assertEquals("", editor.text)
        assertEquals(0, editor.caret)
        assertEquals(2, editor.operations.count { it == "sendDeleteKey" } - delBefore)
    }

    @Test
    fun hostSnapshotConfirmationRestoresPairingAfterUnknownSelection() {
        val c = coordinator()
        c.onEditorStarted(false)
        c.inputSymbol("(", isCurrent = { true }, canPair = { true })
        c.onEditorSelectionChanged(0, 0, 1, 1)
        assertEquals("()", editor.text)
        // 未知态（自己删过字/清空后宿主不回选区回调）。
        c.onUntrackedEditorMutation()
        assertFalse(c.selectionKnown)
        val epoch = c.inputEpoch()
        // 代际不符（期间有新的用户输入）或位置不符都拒绝恢复。
        assertFalse(c.confirmHostSelection(1, 1, epoch + 1))
        assertFalse(c.confirmHostSelection(0, 0, epoch))
        assertFalse(c.selectionKnown)
        assertTrue(c.confirmHostSelection(1, 1, epoch))
        assertTrue(c.selectionKnown)

        // 未求证前仍按字面回退（不拿错位置 setSelection）。
        val d = coordinator()
        d.onEditorStarted(false)
        d.onUntrackedEditorMutation()
        d.inputSymbol("(", isCurrent = { true }, canPair = { true })
        assertEquals("(", editor.text)
        // 求证通过后同一入口恢复补全。
        val e = coordinator()
        e.onEditorStarted(false)
        e.onUntrackedEditorMutation()
        assertTrue(e.confirmHostSelection(0, 0, e.inputEpoch()))
        e.inputSymbol("(", isCurrent = { true }, canPair = { true })
        assertEquals("()", editor.text)
    }
}
