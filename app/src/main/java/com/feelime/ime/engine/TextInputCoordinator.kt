package com.feelime.ime.engine

import java.util.concurrent.Executor

/**
 * Owns editor/session generations, validates every engine event against the
 * current EngineStamp, applies committed text to the editor and runs the
 * section 5.4 deletion cascade for unconsumed backspaces.  All public methods
 * must be called from the poster's target thread (the Android main thread in
 * production; inline in JVM tests).
 *
 * Slow engines follow the Direct-first state machine (design section 9): the
 * target engine's Start runs asynchronously against a *pending* stamp while
 * keys typed during warmup are ACCEPTED and queued (). The queue is
 * replayed into whichever engine wins — the target after READY, or the
 * no-learning Direct engine after a failure — so no keystroke is lost and no
 * word is ever split across two engines. During warmup the coordinator only
 * publishes LOADING; READY is never claimed before the target engine can
 * actually produce state.
 */
class TextInputCoordinator(
    private val editor: EditorPort,
    private val listener: (EngineEvent) -> Unit,
    private val engineFactory: (InputMode, String) -> TextEngine,
    private val asrGuard: () -> Unit = {},
    private val mainPoster: (() -> Unit) -> Unit = { it() },
    private val background: Executor? = null,
    private val modeStore: ModeStore? = null,
    private val delayPoster: ((Long, () -> Unit) -> (() -> Unit))? = null,
    /** 诊断事件出口（Diagnostics 环形缓冲）。本类保持 JVM 无 android 依赖，
     *  由 service 注入；关闭诊断时 sink 内部直接丢弃。行内绝无文本内容。 */
    val diagnosticSink: ((String) -> Unit)? = null,
    /** 自家 app 的编辑框（设置页 textarea 等，#39 反馈）：拼音系组合也
     *  镜像进编辑器。普通 app 维持「preedit 只在键盘 UI」的设计（原始
     *  字母不落编辑器）；自家 JSON 框里组合不可见=按键像失灵（T9 打字
     *  完全无回显），镜像恢复所见即所得，选词 commitText 正常替换。 */
    private val ownAppEditor: () -> Boolean = { false },
) {
    /** process-death-safe persistence of the user's selected keyboard/mode.
     *  键盘 id 与模式分开存：外挂键盘是独立身份，模式只是它绑定的引擎。 */
    interface ModeStore {
        fun save(mode: InputMode)

        fun load(): InputMode?

        fun loadKeyboardId(): String? = null

        fun saveKeyboardId(id: String) {}
    }

    private var editorGeneration = 0L
    // 联想必须在接受后续输入时失效；等回声会让暖缓存结果抢先投递。
    // 只在公开输入入口推进，内部 Reset 与队列回放沿用原输入代际。
    var userInputGeneration = 0L
        private set
    private var engineSessionGeneration = 0L
    /** 诊断用：当前 startEngine 的打点（warmup 耗时 = READY - start）。 */
    private var engineStartAt = 0L
    private var mode: InputMode = InputMode.DIRECT
    private var savedUserMode: InputMode = modeStore?.load() ?: InputMode.DIRECT
    private var savedKeyboardId: String = modeStore?.loadKeyboardId() ?: savedUserMode.wireName
    /** 当前会话请求的键盘身份（可能是 `addon:<pkg>`）。键面只认实际
     *  schema，所以这里记录的是「用户选了哪块键盘」，不是「引擎是谁」。 */
    var currentKeyboardId: String = savedKeyboardId
        private set
    /** True once the LIVE engine is the real target (not interim/fallback). */
    private var engineMatchesMode = true
    private var inPasswordField = false

    /** 诊断埋点（双拼字母直上屏故障分析）：只有开关打开时 sink 才落盘。 */
    private fun diag(message: String) {
        diagnosticSink?.invoke(message)
    }

    private fun degradeSummary(): String =
        degraded?.let { "${it.failedMode?.wireName}/${it.reason.name}/seq=${it.seq}" } ?: "none"

    private var engine: TextEngine = DirectTextEngine()
    private var stamp: EngineStamp = EngineStamp(editorGeneration, engineSessionGeneration, mode)
    private var lastAppliedRevision = 0L
    private var closed = false
    /** Whether [engine] ever got a Start. The warmup's interim Direct is
     *  created un-started — its Close would be rejected WITHOUT a callback,
     *  which the recreate chain once deadlocked on (mode-fallback §2.4). */
    private var liveEngineStarted = true

    private var pendingEngine: TextEngine? = null
    private var pendingStamp: EngineStamp? = null
    private var pendingLastRevision = 0L
    private var cancelWarmupTimeout: (() -> Unit)? = null

    private fun clearWarmupTimeout() {
        cancelWarmupTimeout?.invoke()
        cancelWarmupTimeout = null
    }

    /** Close bookkeeping for swap gating (mode-fallback §2.4): a recreate's
     *  swap must wait for EVERY close in flight when it starts — its own,
     *  a superseded recreate's, a degrade's — plus inherit engines whose
     *  close ever FAILED. A rejected re-close proves nothing (the engine may
     *  still hold the userdb dir), so those block swaps for good. */
    private class CloseState {
        var dispatched = false
    }
    private val closeStates = HashMap<TextEngine, CloseState>()
    private val closeFailed = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<TextEngine, Boolean>(),
    )
    /** (watched closes, decision) pairs — see recreateEngineSession. */
    private val swapWaits = mutableListOf<
        Pair<MutableMap<TextEngine, Boolean?>, (Boolean) -> Unit>>()

    /** Set while the live engine is a degraded Direct standing in for a failed
     *  target (mode-fallback §2). One notification per transition; `seq`
     *  advances on every degrade so a retry that fails again notifies again. */
    private var degraded: DegradeState? = null
    private var degradeSeq = 0L
    /** Identifies one recreateEngineSession operation end-to-end (mode-fallback
     *  §2.4): late callbacks from a superseded recreate must not run its swap.
     *  @Volatile: the close/swap chain re-checks it on a background thread. */
    @Volatile
    private var recreateGeneration = 0L

    private sealed interface QueuedInput {
        data class Command(val value: EngineCommand) : QueuedInput
        data class Mode(val value: InputMode, val keyboardId: String) : QueuedInput
        data class Accept(val after: () -> Unit) : QueuedInput
        data class Literal(val text: String, val countStats: Boolean, val after: () -> Unit) : QueuedInput
        data class Symbol(val open: String, val isCurrent: () -> Boolean, val canPair: () -> Boolean) : QueuedInput
    }
    private val warmupQueue = ArrayDeque<QueuedInput>()
    private var warmupReplayGeneration = 0L
    private var replaying = false
    /** Queue cap hit while a dispatched command is still in flight: degrading
     *  immediately would re-stamp the session and orphan that command's event
     *  (its commit would be dropped by the stamp check = a lost keystroke).
     *  The degrade is deferred to the next quiescent point of the replay
     *  (mode-fallback §2.5) instead. */
    private var overflowPending = false
    private var composingActive = false
    // #H 命令完成水位（design §4.1）：dispatch 分配单调序号，事件回声
    // 携带；service 推 onEngineState 时捎带给 JS 硬键屏障。跨引擎会话
    // 单调（coordinator 生命周期内），与引擎内 revision 互不替代。
    private var dispatchSeq = 0L
    @Volatile var lastEventSeq = 0L
        private set
    // #H 命令完成水位（design §4.1 六审 B2 终案）：hw 桥（hwKeyChar/
    // hwSpace/hwEnter/hwBackspace）在 JS 侧自产单调 seq 并随调用传入；
    // hwTag 把 seq 绑定到该次 dispatch 的事件闭包，事件应用点推进
    // hwDoneSeq。软键盘/自动分页无 tag——不推进水位，JS 屏障不受伪解除。
    private var pendingHwTag = 0L
    @Volatile var hwDoneSeq = 0L
    /** #H 已见过的最大 hw seq（含在途未完成的——codex 复审 P1-7：hello
     *  只带完成水位会撞「旧页在途 seq 被新页首条复用」，旧回声伪解除
     *  新页屏障；新页计数器必须从 ceiling 起步）。 */
    @Volatile var hwSeqCeiling = 0L
        private set

    /** hw 桥的命令包装：tag 在 dispatchLive 的 emit 闭包构造前捕获，
     *  随事件走到 onEngineEvent。排队路径（pendingEngine/replaying 入队）
     *  的 tag 丢失——LOADING 过渡态屏障靠 120ms 超时降级（design 边界）。 */
    fun <T> hwTag(tag: Long, block: () -> T): T {
        val prev = pendingHwTag
        if (tag > hwSeqCeiling) hwSeqCeiling = tag
        pendingHwTag = tag
        try { return block() } finally { pendingHwTag = prev }
    }
    /** The raw pinyin no longer enters the editor, so the
     * coordinator keeps the buffer here - it must be landable when a literal
     * (flick/symbol/popup pick) arrives mid-composition. */
    private var composingRaw: String = ""
    private var lastEnterConsumedComposing = false

    /**
     * A Hunspell word commit is editor text plus one trailing space. Keep a
     * small local undo transaction so the first Backspace can remove that
     * space and reopen the word in the same engine. The transaction is tied to
     * both editor/session generations and a local mutation generation; it is
     * never reconstructed by synchronously reading host text.
     */
    private data class LastWordCommit(
        val word: String,
        val editorGeneration: Long,
        val engineSessionGeneration: Long,
        val mode: InputMode,
        val mutationGeneration: Long,
        val start: Int,
        val end: Int,
        val automaticSpace: Boolean,
    )

    // No synchronous InputConnection reads. Only the host's selection echo can
    // cancel a confirmed choice, including coalesced DELs and non-BMP Han.
    private class PendingLearning(val end: Int, val text: String, val apply: () -> Unit) {
        var deletedTo = end
        var cancel: (() -> Unit)? = null
    }

    private var confirmedTail = ""
    private var contextAllowed = false
    private var wordGeneration = 0L
    private var learning: PendingLearning? = null

    private fun clearWordContext() {
        confirmedTail = ""
        wordGeneration++
        engine.beginWord("", "")
    }

    private fun finishLearning(discard: Boolean = false) {
        val pending = learning ?: return
        learning = null
        pending.cancel?.invoke()
        if (!discard) pending.apply()
    }

    private fun deferLearning(text: String, apply: () -> Unit) {
        finishLearning()
        val end = predictedSelectionEnd
        if (delayPoster == null || text.isEmpty() || end < text.length || predictedSelectionStart != end) {
            apply()
            return
        }
        val pending = PendingLearning(end, text, apply)
        learning = pending
        pending.cancel = delayPoster.invoke(1500L) {
            if (learning === pending) finishLearning()
        }
    }

    private fun sendSingleDelete() {
        learning?.let { pending ->
            val offset = pending.deletedTo - (pending.end - pending.text.length)
            if (offset > 0) pending.deletedTo -= Character.charCount(pending.text.codePointBefore(offset))
        }
        editor.sendDeleteKey()
    }

    private var editorMutationGeneration = 0L
    private var lastWordCommit: LastWordCommit? = null
    private var frenchSpacePending = false
    private var predictedSelectionStart = -1
    private var predictedSelectionEnd = -1
    private val expectedSelections = ArrayDeque<Pair<Int, Int>>()

    /** parent = 这一对是在哪一对里面补出来的（嵌套补全，2026-11-20：
     *  "" 里再打 ' 得到 "''"，删掉内层后外层仍然可联删）。链接只沿
     *  创建时的光标位置天然 LIFO，不需要独立栈。 */
    data class PairedSymbol(
        val open: String,
        val close: String,
        val center: Int,
        val editorGeneration: Long,
        val parent: PairedSymbol? = null,
    )
    private var pendingPairedSymbol: PairedSymbol? = null
    // DEL 键、宿主快捷键等操作的位置变化无法预测，等待宿主回报后再补全。
    private var pairedSelectionKnown = false
    /** 收起键盘/输入会话结束时暂存的成对归属（2026-11-21 用户报告「收起
     *  再弹出后删除不成对」）：同一编辑器再弹出即复活——坐标是文本里的
     *  绝对位置，与重开后光标停在哪无关；删除仍以宿主文本核对兜底，
     *  位置对不上不会联删。 */
    private var suspendedPair: PairedSymbol? = null
    private var suspendedIdentity: String? = null
    /** 不可预测编辑的代际：每次 onUntrackedEditorMutation 递增。自身
     *  选区回声只有在「预期的登记晚于最近一次不可预测编辑」时才能证明
     *  光标可信——旧预期在编辑后仍留在队列里，迟到回声会命中它（评审
     *  P1 反例：commit a → 滑删 → a 的回声到了，队列排空且等于预测，
     *  但真实光标已被滑删带走）。 */
    private var trustEpoch = 0L
    private var lastExpectationEpoch = 0L
    /** 对内普通 DEL 发出前的光标预测（-1=无）。DEL 不登记预期，回声
     *  进外部分支时靠它识别「这是自己删对里内容」而不是宿主移位。 */
    private var insideDeletePredicted = -1
    /** 联删状态机：phase1 = 等宿主确认光标已移到右符号之后（远程 IC 的
     *  setSelection 返回 true 只代表请求发出，不代表已执行——评审 P1：
     *  不确认就连发两次 DEL 会删到括号外的邻字）；phase2 = DEL 已发出，
     *  等删完的位置回报。marker = 本操作压入预期队列前的长度，超时或
     *  外部变更时把残留预期清回它（合并回调会让排水多等、旧位置残留
     *  误吞后续外部移位——评审 P2）。 */
    private data class PairedDelete(
        val phase: Int,
        val shiftTo: Int,
        val center: Int,
        val target: Int,
        val marker: Int,
        /** 外层补全记录：内层整对删净后恢复，回到外层归属。 */
        val parent: PairedSymbol?,
        val cancel: () -> Unit,
        val after: () -> Unit,
    )
    private var pairedDelete: PairedDelete? = null

    val currentMode: InputMode get() = mode

    /** 当前会话实际使用的 rime schema（非 rime/Direct 为 null）。键位
     *  外挂的键面只认这一个来源，避免「hello 说外挂可用、会话却回落
     *  26 键」的两套真相。 */
    var sessionSchemaId: String? = null
        private set
    /** #103 组合是否活跃（scrub 首批判定用）：private 字段非 volatile，
     *  读取线程与引擎线程的误差最多让首批锁定到另一目标——锁定后
     *  手势期内不再变，语义安全。 */
    val composingLive: Boolean get() = composingActive
    val currentStamp: EngineStamp get() = stamp
    val engineWarming: Boolean get() = pendingEngine != null
    val enterConsumedComposing: Boolean get() = lastEnterConsumedComposing

    /** Persistent degraded state for hello/event payloads (null = healthy). */
    val engineDegrade: DegradeState? get() = degraded

    /** Host selection/caret changed outside a coordinator operation. */
    fun onEditorSelectionChanged(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
    ) {
        learning?.let { pending ->
            if (oldSelStart == pending.end && oldSelEnd == pending.end && newSelStart == newSelEnd &&
                newSelStart in pending.deletedTo until pending.end &&
                !pending.text[newSelStart - (pending.end - pending.text.length)].isLowSurrogate()
            ) finishLearning(discard = true)
        }
        val actual = newSelStart to newSelEnd
        // FIFO 排水：命中最早一处，排掉它之前的全部（被跳过的中间档
        // 视为已被批量/合并回声覆盖）。lastIndexOf 会误吃后段——两次
        // 大提交的在途回声与删除登记出现重复坐标时（[256,512,256,0]，
        // codex 复审 P2），迟到的旧 256 会把 512 一起排掉，随后自身
        // 512 回声被判外部编辑、误杀删除快照。
        val own = expectedSelections.indexOf(actual)
        if (own >= 0) {
            // 不清 insideDeletePredicted：迟到的旧输入回声命中自己的预期
            // 时不能清掉更新的「对内 DEL 待确认」状态（评审 P2 反例）。
            repeat(own + 1) { expectedSelections.removeFirst() }
            // 用户实测（中→英→中后全角括号不再成对）：硬件键/滑删等
            // 不可预测的编辑把 known 置 false 后，只要宿主回报的光标
            // 与本端最新预测一致（队列已排空），位置证据即恢复——此前
            // 只有编辑器重启或外部回调能复活，宿主不回外部回调的场合
            // 补全就此失效。
            if (expectedSelections.isEmpty() && lastExpectationEpoch == trustEpoch &&
                newSelStart == predictedSelectionStart && newSelEnd == predictedSelectionEnd
            ) {
                pairedSelectionKnown = true
            }
            val pd = pairedDelete
            if (pd != null && pd.phase == 1 && newSelStart == newSelEnd && newSelStart == pd.shiftTo) {
                // 宿主确认已移到右符号之后：现在连发两次 DEL 才是安全的。
                expectCaret(pd.center)
                expectCaret(pd.target)
                pairedDelete = pd.copy(phase = 2)
                repeat(2) { editor.sendDeleteKey() }
                return
            }
            if (expectedSelections.isEmpty() && newSelStart == newSelEnd && pd?.target == newSelStart) {
                // 整对删净且位置确认：内层删除成功，恢复外层归属。
                finishPairedDelete(restoreParent = true)
            }
            return
        }
        clearWordContext()
        val wasPredicted = predictedSelectionStart
        predictedSelectionStart = newSelStart
        predictedSelectionEnd = newSelEnd
        // 宿主回报折叠光标时先判「还在不在这对里」：光标在中间及之后
        // 都算没离开（对内的普通 DEL 回声、手指点回对里都是这一类）。
        // 之前只认「对内删除的回声」（删除标记范围内），点回中间/方向键
        // 移回中间会被当外部编辑清掉归属，删回中间后不联删（2026-11-21
        // 用户报告「删除没有成对」的第二现场）。留下记录不等于敢联删：
        // 两阶段联删前宿主文本核对仍在，位置对不上退回普通退格。
        val insidePair = pendingPairedSymbol?.takeIf { pair ->
            pair.editorGeneration == editorGeneration &&
                newSelStart == newSelEnd && newSelStart >= pair.center
        }
        val deleteEcho = insidePair != null && insideDeletePredicted > newSelStart
        onExternalEditorMutation()
        pairedSelectionKnown = true
        if (insidePair != null) {
            pendingPairedSymbol = insidePair
            if (deleteEcho) {
                // 作废路径会清掉标记；确认过的删除位置补回来，并且预测
                // 只前进不回退：先到的旧 DEL 回声不能把预测推回新删除
                // 之前的位置（评审 P2 迟到回声反例）。纯移位（点按/方向
                // 键）不动标记，预测直接采用宿主位置。
                insideDeletePredicted = newSelStart
                if (wasPredicted < newSelStart) {
                    predictedSelectionStart = wasPredicted
                    predictedSelectionEnd = wasPredicted
                }
            }
        }
        // 宿主侧移位/编辑：删后现场已不存在，快照作废（删除自身的
        // 回声经 expectDeletion 登记按 own 排水，不会走到这里）。
        invalidateDeleteSnapshot()
    }

    fun clearPairedSymbol() {
        pendingPairedSymbol = null
        // 删除标记的生命周期绑在成对记录上：换会话/换代/新一对都清，
        // 旧标记不能污染新的一对（评审 P2）。
        insideDeletePredicted = -1
    }

    /** 光标是否仍停在补出的一对里面（左符号之后、折叠光标）。对内的
     *  键入/提交不破坏成对关系，成对记录保留到光标离开或编辑器换代。 */
    private fun caretInsidePairedSymbol(): Boolean {
        val pair = pendingPairedSymbol ?: return false
        if (pair.editorGeneration != editorGeneration) return false
        return predictedSelectionStart == predictedSelectionEnd &&
            predictedSelectionStart >= pair.center
    }

    /** 这次写入算不算「还在这对符号里」。插入/替换看光标位置；删空
     *  组合串（expectReplacement(0)）分两种：镜像到宿主的 span（法语/
     *  俄语/内嵌编辑框）看被删区间是否从左侧进入对里；拼音等不落宿主的
     *  组合只是本端记账，宿主文本没变，光标在对里就保留（评审 P2）。 */
    private fun editKeepsPairedSymbol(length: Int): Boolean {
        if (length > 0) return caretInsidePairedSymbol()
        val pair = pendingPairedSymbol ?: return false
        if (pair.editorGeneration != editorGeneration) return false
        if (predictedSelectionStart != predictedSelectionEnd) return false
        if (!(composingActive && mirrorsComposing()) || composingRaw.isEmpty()) {
            return predictedSelectionStart >= pair.center
        }
        return predictedSelectionEnd - composingRaw.length >= pair.center
    }

    /** 键盘视图重新显示（同编辑器再弹出）：收起期间的「位置不可信」
     *  恢复——文本与光标都还是收起前那个，宿主不会为重显示重发
     *  onStartInput/选区回调（实测：APP 侧硬件 DEL 清空后再唤起，
     *  若不在这里恢复，补全要等下一次光标移动才复活）。 */
    fun onEditorViewShown() {
        pairedSelectionKnown = true
        // 收起后重显示但没走 onStartInput（同会话）时，暂存的成对归属
        // 直接复活：宿主文本与光标都由本次显示前的状态延续。
        suspendedPair?.let { pair ->
            if (pendingPairedSymbol == null) {
                pendingPairedSymbol = pair.copy(editorGeneration = editorGeneration)
            }
        }
        suspendedPair = null
        suspendedIdentity = null
    }

    /** 键盘视图收起 / 输入会话结束：位置不可信，但与 onExternalEditorMutation
     *  不同，成对归属暂存起来而不是丢弃——同一编辑器再弹出时复活
     *  （onEditorStarted 用 EditorInfo 身份判定）。幂等：收起链会连发
     *  onFinishInput/onFinishInputView，已暂存的不被第二次（此时 pending
     *  已清空）覆盖成 null。 */
    fun onEditorViewHidden(editorIdentity: String? = null) {
        clearWordContext()
        if (suspendedPair == null && pendingPairedSymbol != null) {
            suspendedPair = pendingPairedSymbol
            suspendedIdentity = editorIdentity
        }
        clearPairedSymbol()
        pairedSelectionKnown = false
        trustEpoch += 1
        userInputGeneration++
        expectedSelections.clear()
        invalidateWordUndo()
    }

    /** 宿主光标是否可信（成对补全的门闸）。 */
    val selectionKnown: Boolean get() = pairedSelectionKnown

    /** 输入代际：宿主快照求证期间若有新的用户输入改变预测，快照作废。 */
    fun inputEpoch(): Long = userInputGeneration

    // Auto-loading candidate pages changes the visible pool but preserves the typed keys.
    private var pageRequests = 0L
    fun correctionEpoch(): Long = userInputGeneration - pageRequests

    /** 宿主快照确认光标（补全未知态的求证）：与本地预测完全一致才恢复
     *  可信；不一致继续按字面回退——commitPaired 会按位置 setSelection，
     *  用错位置比不补全更糟。 */
    fun confirmHostSelection(start: Int, end: Int, epoch: Long): Boolean {
        if (epoch != userInputGeneration) return false
        if (pairedSelectionKnown) return true
        if (start != predictedSelectionStart || end != predictedSelectionEnd) return false
        pairedSelectionKnown = true
        return true
    }

    fun onUntrackedEditorMutation() {
        clearWordContext()
        finishLearning()
        invalidateCaretTrust()
    }

    private fun invalidateCaretTrust() {
        clearPairedSymbol()
        pairedSelectionKnown = false
        trustEpoch += 1
    }

    /** A host mutation invalidates both word ownership and pending predictions. */
    fun onExternalEditorMutation() {
        onUntrackedEditorMutation()
        userInputGeneration++
        expectedSelections.clear()
        invalidateWordUndo()
    }

    /** #85 手势直连路由（面板/设置页 JS）后的现场作废：手势绕开了
     *  协调器，词撤销、选区预期、删除快照与尾部留档全部按已变更
     *  处理——与宿主路径入口的作废集对齐。 */
    fun onImeGestureRouted() {
        onUntrackedEditorMutation()
        userInputGeneration++
        expectedSelections.clear()
        deletedBeforeCursor = null
        deletedTailBeforeCursor = null
        // 与删除入口同款：手势跨过了组合区，组合记账同步清零。
        composingActive = false
        composingRaw = ""
        invalidateWordUndo()
    }

    /** 删除快照的精确作废：只挂在真实分歧点上（宿主光标/选区回调
     *  未命中、自身选区操作、输入目标切换、手势恢复写回、新编辑会
     *  话）。键盘收起（onFinishInputView→onExternalEditorMutation）
     *  不作废——同编辑器收起再唤起，删后现场仍在，恢复依然成立
     *  （codex 复审 P1 的跨框写回由 onEditorStarted 拦截）。 */
    private fun invalidateDeleteSnapshot() {
        deletedBeforeCursor = null
    }

    /** 已成功应用的自身选区操作，与异步宿主回调分开结算。 */
    fun onEditorSelectionApplied(start: Int, end: Int) {
        onExternalEditorMutation()
        // 光标被刻意移动：快照的「恢复到删前位置」语义已不成立。
        invalidateDeleteSnapshot()
        // setSelection 已成功，后续写入立即使用新坐标；回调只确认自身操作，不算新输入。
        pairedSelectionKnown = true
        predictedSelectionStart = start
        predictedSelectionEnd = end
        expectedSelections.addLast(start to end)
    }

    private fun invalidateWordUndo(keepLearning: Boolean = false) {
        if (!keepLearning) finishLearning()
        editorMutationGeneration += 1
        frenchSpacePending = false
        lastWordCommit = null
    }

    /** Switch between the host and keyboard-owned input, or receive an
     * explicit DOM caret edit. Coordinates never carry across input targets. */
    fun onInputTargetSelection(start: Int, end: Int) {
        onExternalEditorMutation()
        // 输入目标切换（宿主↔面板编辑器）：旧目标上的删除不得写进新目标。
        invalidateDeleteSnapshot()
        pairedSelectionKnown = true
        predictedSelectionStart = start
        predictedSelectionEnd = end
        // The DOM accepted any old span before reporting an explicit caret
        // change. Reset only the engine so the next key starts a new word.
        if (composingActive) {
            composingActive = false
            composingRaw = ""
            dispatch(EngineCommand.Reset)
        }
    }

    /** 拼音族（全拼/双拼/T9）：preedit 只在键盘 UI（候选条/preedit 行），
     * 宿主编辑器不落组合串；其余模式保持经典 span 语义（IN-04）。 */
    private fun isPinyinFamily(mode: InputMode): Boolean =
        mode == InputMode.PINYIN || mode == InputMode.DOUBLE_PINYIN || mode == InputMode.T9 ||
            mode == InputMode.STROKE

    // 光标预测与实际镜像必须共用规则，否则自家拼音组合的替换回调会被当成外部编辑。
    private fun mirrorsComposing(): Boolean = !isPinyinFamily(mode) || ownAppEditor()

    private fun expectReplacement(length: Int) {
        confirmedTail = ""
        // 对内的写入保留成对记录：插入看光标位置，删空组合串看被删
        // 区间（见 editKeepsPairedSymbol）；其余写入照旧作废。
        if (!editKeepsPairedSymbol(length)) clearPairedSymbol()
        if (predictedSelectionStart < 0 || predictedSelectionEnd < 0) return
        // 空串只有删除镜像 span 或非折叠选区时才需要预测；空操作会留下假回调，误吞后续外部移位。
        if (length == 0 && !(composingActive && mirrorsComposing()) &&
            predictedSelectionStart == predictedSelectionEnd) return
        val start = if (composingActive && mirrorsComposing()) predictedSelectionEnd - composingRaw.length
            else minOf(predictedSelectionStart, predictedSelectionEnd)
        val target = (start + length).coerceAtLeast(0)
        expectCaret(target)
    }

    private fun expectCaret(target: Int) {
        predictedSelectionStart = target
        predictedSelectionEnd = target
        expectedSelections.addLast(target to target)
        lastExpectationEpoch = trustEpoch
    }

    fun onEditorStarted(
        sensitive: Boolean,
        terminalLike: Boolean = false,
        initialSelectionStart: Int = 0,
        initialSelectionEnd: Int = initialSelectionStart,
        hasEditor: Boolean = true,
        editorIdentity: String? = null,
    ) {
        asrGuard()
        invalidateWordUndo()
        clearWordContext()
        contextAllowed = hasEditor && !sensitive && !terminalLike
        // 新编辑会话（含同编辑器 restart）：旧会话的删除快照禁止带进
        // 新输入框（A 框删的写回 B 框，codex 复审 P1）。同编辑器收起
        // 再唤起不触发本回调（服务侧 onStartInput 才进来），主流程
        // 上滑→下滑之间不受影响。
        invalidateDeleteSnapshot()
        expectedSelections.clear()
        // 收起再弹出的同编辑器：身份（包名/输入类型/fieldId）一致就复活
        // 成对归属——收起键盘不是编辑操作，配对坐标是文本里的绝对位置，
        // 与重开后光标停在哪无关；误判只影响记录，联删前仍有宿主文本
        // 核对兜底（位置对不上不会联删）。无编辑器的中间态（inputType=0
        // 的会话结束回调）不消费暂存。
        val resumed = suspendedPair?.takeIf {
            hasEditor && !sensitive && !terminalLike &&
                editorIdentity != null && editorIdentity == suspendedIdentity
        }
        if (hasEditor) {
            suspendedPair = null
            suspendedIdentity = null
        }
        clearPairedSymbol()
        pairedSelectionKnown = true
        predictedSelectionStart = initialSelectionStart
        predictedSelectionEnd = initialSelectionEnd
        warmupQueue.clear()
        overflowPending = false
        // A new editor session supersedes any in-flight recreate (mode-fallback
        // §2.4): its close/swap chain re-checks recreateGeneration at every
        // step, so bumping it here strands the old operation before it can
        // swap the userdb under the freshly opened session.
        recreateGeneration += 1
        abandonPending()
        if (sensitive) {
            // The production password-field entry must perform the same
            // synchronous scrub as enterPasswordField(): clear any composing
            // span before an old callback can be rendered into the new field.
            editor.setComposing("")
            editor.finishComposing()
            composingActive = false
        }
        // close the live engine before opening the new session so
        // native sessions cannot leak across editor transitions.
        closeEngineSession()
        editorGeneration += 1
        newSession()
        if (resumed != null) {
            // 重新挂到新会话（坐标是文本里的绝对位置，与 initialSel 无关）；
            // 后续联删仍由宿主文本核对兜底。
            pendingPairedSymbol = resumed.copy(editorGeneration = editorGeneration)
        }
        inPasswordField = sensitive
        diag("editorStart gen=$editorGeneration sensitive=$sensitive terminal=$terminalLike")
        if (sensitive) {
            // Password fields must stay on Direct: composition spans must
            // never render into them (see enterPasswordField).
            startEngine(InputMode.DIRECT)
        } else {
            // Terminal (TYPE_NULL) editors no longer force Direct -
            // the user picks the mode. Deletion already rides real Backspace
            // key events and cursor scrub rides arrow key events on such
            // editors, so committed text (candidates/Direct keys) reaches the
            // shell regardless of the engine. Composing-span alphabetic
            // modes (French/Russian) still do not echo on a dummy
            // InputConnection - a declared limitation, not a restriction.
            startEngine(savedUserMode, savedKeyboardId)
        }
    }

    enum class ModeSelectionResult {
        ACCEPTED,
        ALREADY_ACTIVE,
        BLOCKED_SENSITIVE_EDITOR,
    }

    /** 内置键盘的选择入口（模式名就是键盘 id）；外挂键盘走 [selectKeyboard]。 */
    fun selectMode(next: InputMode): ModeSelectionResult =
        selectKeyboard(next, next.wireName)

    /** [next] 为解析后的键盘身份（内置模式名或 `addon:<pkgId>`）。 */
    fun selectKeyboard(next: InputMode, keyboardId: String): ModeSelectionResult {
        // A same-keyboard request is harmless even when the current editor is
        // a restricted one.  The keyboard can use this result to avoid showing
        // a warning for a tap on the already-selected Direct row.
        if (next == mode && keyboardId == currentKeyboardId &&
            engineIsActive() && engineMatchesMode
        ) {
            return ModeSelectionResult.ALREADY_ACTIVE
        }
        // Only password fields restrict the mode; terminal editors accept
        // every mode (user request: terminals are not forced to
        // English Direct any more).
        if (inPasswordField) return ModeSelectionResult.BLOCKED_SENSITIVE_EDITOR
        invalidateWordUndo()

        if (pendingEngine != null || replaying) {
            enqueueQueued(QueuedInput.Mode(next, keyboardId))
            rememberSelection(next, keyboardId)
            return ModeSelectionResult.ACCEPTED
        }

        // A same-mode switch must still re-attempt the real engine when the
        // interim/fallback Direct engine is serving (pending never landed).
        acceptCurrentComposition()
        rememberSelection(next, keyboardId)
        closeEngineSession()
        abandonPending()
        newSession()
        startEngine(next, keyboardId)
        return ModeSelectionResult.ACCEPTED
    }

    private fun rememberSelection(next: InputMode, keyboardId: String) {
        savedUserMode = next
        savedKeyboardId = keyboardId
        modeStore?.save(next)
        modeStore?.saveKeyboardId(keyboardId)
    }

    /** 配置变化（物理键盘接管、基底换装、外挂被禁用）时，把「本会话应
     *  用的键盘身份」同步给重建路径；不动用户保存的选择。 */
    fun setCurrentKeyboardId(id: String) {
        savedKeyboardId = id
        currentKeyboardId = id
    }

    /**
     * userdata 导入后重建引擎会话（docs/design/userdata.md §1.2）：
     * rime/mozc 的用户目录在引擎初始化时打开，二次初始化会死锁
     * （keyboard.md §8），所以换目录必须卡在关会话与开新会话之间——
     * [swapUserdb] 就是那个卡点。
     *
     * 与 selectMode 的同步链不同，这里必须「等旧引擎 Close 真正执行完」
     * 再换目录：Close 是排进引擎线程的异步命令，不等就会和旧引擎的
     * 收尾写入赛跑。
     *
     * 串行协议（mode-fallback §2.4，修「warmup 中 recreate 死链」）：
     * 主线程一次性捕获全部身份并**先摘除 pending**（此后迟到的超时/READY
     * 回调身份检查必然失配，无法插进本链）；live 引擎按捕获的启动生命
     * 周期决定是否需要 Close——warmup 的 interim Direct 未启动，其 Close
     * 会被 STALE_STAMP **拒绝且不回调**（旧实现恰死在这里），直接续接；
     * Close 回调 ERROR → 放弃 swap（引擎可能仍握着目录），在原目录重启。
     * recreateGeneration 让被新编辑器/新 recreate 取代的旧链全部丢弃
     * （swap 一旦发生无法撤销，只能如实记日志）。须在主线程调用。
     */
    fun recreateEngineSession(swapUserdb: () -> Unit) {
        acceptCurrentComposition()
        recreateGeneration += 1
        val gen = recreateGeneration
        val live = engine
        val liveStamp = stamp
        val liveWasStarted = liveEngineStarted
        val warmupEngine = pendingEngine
        val warmupStamp = pendingStamp
        clearWarmupTimeout()
        pendingEngine = null
        pendingStamp = null
        pendingLastRevision = 0
        closed = true

        fun beginSession() = mainPoster {
            if (gen != recreateGeneration) return@mainPoster
            abandonPending()
            newSession()
            diag("recreateBegin mode=${mode.wireName}")
            // 与 endVoiceSession 同规则：降级态下重建 = 重试失败模式。
            startEngine(
                if (inPasswordField) InputMode.DIRECT else degraded?.failedMode ?: mode,
                if (inPasswordField) InputMode.DIRECT.wireName
                else degraded?.failedMode?.wireName ?: currentKeyboardId,
            )
        }

        fun swapAndBegin() {
            // Background-thread guard: a stale read at worst lets one
            // redundant swap run; beginSession re-checks on the main thread.
            if (gen != recreateGeneration) return
            runCatching { swapUserdb() }
                .onFailure { android.util.Log.w("FeelimeEngine", "userdb swap failed", it) }
            beginSession()
        }

        fun decide(allOk: Boolean) {
            if (gen != recreateGeneration) return
            if (allOk) {
                // The decision fires from settleClose on the MAIN thread;
                // the swap walks and deletes user directories — keep it off
                // the main thread (round-5 review).
                if (background != null) background.execute { swapAndBegin() }
                else swapAndBegin()
            } else {
                println("FeelimeEngine: recreate close failed; swap aborted")
                beginSession()
            }
        }

        // The swap renames the userdb directory ANY closing engine may still
        // hold open, so it waits for every close this recreate concerns AND
        // every close already in flight (a superseded recreate's, a degrade's)
        // — plus every engine whose close ever failed. A mere Rejected ack
        // never counts as a safe close (mode-fallback §2.4, round-4 review).
        val watch = LinkedHashMap<TextEngine, Boolean?>()
        if (liveWasStarted) watch[live] = null
        if (warmupEngine != null && warmupStamp != null) watch[warmupEngine] = null
        for (failedEngine in closeFailed) watch.putIfAbsent(failedEngine, false)
        for ((busyEngine, state) in closeStates) {
            if (state.dispatched) watch.putIfAbsent(busyEngine, null)
        }
        if (watch.isEmpty()) {
            decide(true)
            return
        }
        swapWaits.add(watch to { allOk -> decide(allOk) })

        if (liveWasStarted) beginClose(live, liveStamp, background)
        if (warmupEngine != null && warmupStamp != null) {
            beginClose(warmupEngine, warmupStamp, background)
        }
        scanSwapWaits()
    }

    /** Initiate a close of [engine]; later calls for the same engine join the
     *  in-flight one instead of re-dispatching. The outcome reaches swap
     *  decisions through [settleClose] updating every watch map. */
    private fun beginClose(
        engine: TextEngine,
        stamp: EngineStamp,
        executor: java.util.concurrent.Executor?,
    ) {
        if (engine in closeFailed) return
        val state = closeStates.getOrPut(engine) { CloseState() }
        if (state.dispatched) return
        state.dispatched = true
        val dispatch = Runnable {
            val ack = engine.dispatch(EngineRequest(stamp, EngineCommand.Close)) { event ->
                mainPoster {
                    // Ordinary close semantics first (generation bump,
                    // listener) — stamp checks drop events that no longer
                    // belong to the current session. The command tag keeps
                    // the ERROR arm from degrading on a failed CLOSE: the
                    // engine did not fail while serving; the bookkeeping
                    // owns that consequence (round-5 review).
                    onEngineEvent(event, EngineCommand.Close)
                    settleClose(engine, event.phase != Phase.ERROR)
                }
            }
            if (ack != DispatchAck.Accepted) {
                mainPoster { settleClose(engine, true) }
            }
        }
        if (executor != null) executor.execute(dispatch) else dispatch.run()
    }

    private fun settleClose(engine: TextEngine, ok: Boolean) {
        if (!ok) closeFailed.add(engine)
        if (closeStates.remove(engine) == null) return
        // Central watch update: a recreate watching an engine it does not
        // own (inherited in-flight close) has no waiter here — the watch map
        // is the only channel (round-4 review probe).
        swapWaits.forEach { (watch, _) -> if (engine in watch) watch[engine] = ok }
        scanSwapWaits()
    }

    /** Fire every recreate decision whose watched closes are all settled —
     *  or any of which failed (a failure aborts the swap immediately). */
    private fun scanSwapWaits() {
        if (swapWaits.isEmpty()) return
        val decided = mutableListOf<Pair<(Boolean) -> Unit, Boolean>>()
        val iterator = swapWaits.iterator()
        while (iterator.hasNext()) {
            val (watch, decide) = iterator.next()
            when {
                watch.values.any { it == false } -> {
                    iterator.remove()
                    decided.add(decide to false)
                }
                watch.values.all { it != null } -> {
                    iterator.remove()
                    decided.add(decide to true)
                }
                else -> {}
            }
        }
        decided.forEach { (decide, ok) -> decide(ok) }
    }

    /**
     * Accept and clear the composition owned by this coordinator.  Chinese
     * engines expose raw pinyin only to the keyboard UI, so it is committed
     * explicitly.  Alphabetic modes expose an editor composing span, so
     * finishing that span performs the single landing operation.
     *
     * Local state is cleared before Reset because its empty event may arrive
     * synchronously or later on the main thread; either way it must not land
     * the same text twice.  This operation is explicit so an ordinary input
     * view teardown does not turn into a global commit.
     */
    fun acceptCurrentComposition(): DispatchAck = acceptCurrentComposition { }

    /**
     * Variant used by system-IME switching.  If the target engine is still
     * warming, wait for its queued commands to replay before invoking
     * [after]; switching the system IME immediately would strand that queue.
     */
    fun acceptCurrentComposition(after: () -> Unit): DispatchAck {
        invalidateWordUndo()
        if (pendingEngine != null || replaying) {
            return enqueueQueued(QueuedInput.Accept(after))
        }
        val ack = acceptCurrentCompositionNow()
        after()
        return ack
    }

    private fun acceptCurrentCompositionNow(): DispatchAck {
        // 成对归属跟着宿主文本走，不跟引擎会话走：切输入模式时若没有
        // 待落地的组合，宿主一个字都没变，成对记录必须留着（用户实测
        // 2026-11-20：中文里打（（）→切英文打 abc→删回（）后联删丢失）。
        // 组合落地时由 expectReplacement 按落点裁决。
        if (!composingActive) return DispatchAck.Accepted

        val raw = composingRaw.replace(" ", "")
        val rawMode = isPinyinFamily(mode)
        if (rawMode && raw.isNotEmpty()) expectReplacement(raw.length)
        composingActive = false
        composingRaw = ""
        val ack = dispatchLive(EngineCommand.Reset)
        if (rawMode) {
            if (raw.isNotEmpty()) editor.commitText(raw)
        } else {
            editor.finishComposing()
        }
        return ack
    }

    fun enterPasswordField() {
        if (inPasswordField) return
        asrGuard()
        invalidateWordUndo()
        inPasswordField = true
        warmupQueue.clear()
        abandonPending()
        editor.setComposing("")
        editor.finishComposing()
        composingActive = false
        closeEngineSession()
        clearPairedSymbol()
        editorGeneration += 1
        newSession()
        startEngine(InputMode.DIRECT)
    }

    fun leavePasswordField() {
        if (!inPasswordField) return
        invalidateWordUndo()
        inPasswordField = false
        warmupQueue.clear()
        closeEngineSession()
        abandonPending()
        clearPairedSymbol()
        editorGeneration += 1
        newSession()
        startEngine(savedUserMode, savedKeyboardId)
    }

    /**
     * Begin voice mode after the current composition has landed. The
     * continuation may sit in warmupQueue while a target engine is loading;
     * callers that own a wider editor lifecycle should provide [isCurrent] so
     * a late continuation cannot close or reset a replacement editor's
     * engine.
     */
    fun beginVoiceSession(after: () -> Unit = {}) {
        beginVoiceSession(isCurrent = { true }, after = after)
    }

    fun beginVoiceSession(isCurrent: () -> Boolean, after: () -> Unit) {
        acceptCurrentComposition {
            if (!isCurrent()) return@acceptCurrentComposition
            closeEngineSession()
            abandonPending()
            newSession()
            after()
        }
    }

    fun endVoiceSession() {
        invalidateWordUndo()
        diag("endVoiceSession mode=${mode.wireName} inPasswordField=$inPasswordField")
        newSession()
        // 降级态下语音结束 = 重试失败模式（mode-fallback §2.2：与重绑同
        // 规则，重试中保留降级、落地 READY 清除）。旧实现用 mode（降级
        // 后已是 DIRECT）→ 静默续跑英文直出还清了角标，用户无感知。
        startEngine(
            if (inPasswordField) InputMode.DIRECT else degraded?.failedMode ?: mode,
            if (inPasswordField) InputMode.DIRECT.wireName
            else degraded?.failedMode?.wireName ?: currentKeyboardId,
        )
    }

    fun key(unicodeScalar: Int, hw: Boolean = false): DispatchAck {
        userInputGeneration++
        invalidateDeleteSnapshot()
        if (!isWordPunctuation(unicodeScalar) && !frenchSpacePending) invalidateWordUndo()
        return dispatch(EngineCommand.Key(unicodeScalar, 0, hw))
    }

    /**
     * Parse-variant switch: rewind the composition and retype [keys]
     * inside ONE bridge call. Every command still emits its own engine event,
     * but they are all enqueued before the WebView renders again - the JS
     * side freezes on its chosen parse until the final echo lands, so the
     * user never sees the delete-and-retype.
     */
    fun setComposition(keys: String): DispatchAck {
        userInputGeneration++
        invalidateDeleteSnapshot()
        asrGuard()
        invalidateWordUndo()
        // Reset 回声可能延后；先登记下面同步清理 span 产生的光标回调。
        expectReplacement(0)
        dispatch(EngineCommand.Reset)
        editor.setComposing("")
        editor.finishComposing()
        composingActive = false
        var ack: DispatchAck = DispatchAck.Accepted
        for (ch in keys) {
            ack = dispatch(EngineCommand.Key(ch.code, 0, replay = true))
            if (ack != DispatchAck.Accepted) break
        }
        return ack
    }

    fun commitCorrection(text: String, learn: (() -> Unit)?) {
        clearComposing()
        expectReplacement(text.length)
        editor.commitText(text)
        if (editor.takeLearningReceipt() && !inPasswordField && learn != null) deferLearning(text, learn)
    }

    /**
     * 分组键盘点选下一音节时，组合里已经出现「已选汉字」前缀（显示域
     * 的 `你gao`）：引擎不会接受把汉字塞回 setComposition 重放，先按
     * 用户看到的顺序把前缀固化到编辑器，再用剩余码重新开一段组合。
     */
    fun commitCompositionPrefix(prefix: String, keys: String): DispatchAck {
        if (prefix.isEmpty()) return setComposition(keys)
        clearComposing()
        editor.commitText(prefix)
        return setComposition(keys)
    }

    fun space(): DispatchAck {
        userInputGeneration++
        invalidateDeleteSnapshot()
        invalidateWordUndo()
        return dispatch(EngineCommand.Space)
    }

    fun backspace(): DispatchAck {
        confirmedTail = ""
        userInputGeneration++
        // 自身输入=删后现场已变，删除快照作废（codex 复审 P1：上滑
        // 后输入再退格，净效果为零也不得恢复旧快照）。
        invalidateDeleteSnapshot()
        val undo = lastWordCommit
        if (!replaying && undo != null && canReopen(undo)) return reopenLastWord(undo)
        invalidateWordUndo(keepLearning = true)
        return dispatch(EngineCommand.Backspace)
    }

    /** #34 删除键手势：非组合态跟手逐字删的批量通道。不走引擎
     *  Backspace——组合态已在键盘侧门闸排除，这里删的是已上屏文本，
     *  直接发 DEL 键事件（与 deleteOneEditorUnit 同源：终端类宿主只认
     *  键事件）。顺手作废词撤销：法/俄的「退格重开上一词」不该被滑删
     *  误触。面板编辑器经 editor 端口的改道规则自然路由到 panelDelete。 */
    fun gestureBackspace(count: Int) {
        onUntrackedEditorMutation()
        userInputGeneration++
        invalidateDeleteSnapshot()
        invalidateWordUndo()
        repeat(count) { editor.sendDeleteKey() }
    }

    /** #85 上滑删光标前全部：deleteSurrounding 码点路线优先（不发键
 *  事件，法/俄「退格重开上一词」语义天然不触发）——selectAll+DEL
 *  会连光标后内容一起清。
 *
 *  宿主策略（ohmyterm 复现 + codex 四轮评审定案）：查询窗口（256
 *  UTF-16 单位）读到的码点数即本轮删除量，循环删到 0 或 guard 24
 *  轮（约 6k ASCII；API 合约限量返回宿主单轮覆盖更少）。DEL 键连
 *  发只在宿主明示信号下触发：查询不回（null，xterm 类）连发 48、
 *  deleteSurrounding 返回 false 按 min(窗读数,48) 连发；读数形态
 *  不构成证据（合约允许限量返回，凭读数连发会误伤正常宿主）。
 *  静默无效（true 但没删）与超预算文本由 guard 有界放弃：零 DEL、
 *  不保证删净。组合态由键盘侧门闸排除（方向锁定后到达的组合回声
 *  仍有既有时序缺口，见松手入口）。 */
    fun deleteAllBeforeCursor(selectionStart: Int = 0, selectionEnd: Int = selectionStart) {
        clearPairedSymbol()
        userInputGeneration++
        invalidateWordUndo()
        // 未知选区（-1）不得默认获得快照资格：非折叠选区下恢复的
        // commitText 会替换选中段丢字，选区未知时无从排除（codex
        // 七轮 P1，桥端传原始坐标由这里统一裁决）。
        val selectionCollapsed = selectionStart >= 0 && selectionStart == selectionEnd
        // 删除跨过组合区，宿主侧 span 按合约可缩短或销毁（实现各异）
        // ——协调器不依赖宿主行为，记账就地清零，否则恢复的
        // expectReplacement 按组合语义算错目标位置。
        composingActive = false
        composingRaw = ""
        // 连发只在两种宿主明示信号下触发：查询不回（null）、API 明拒
        // （false）。读数形态不构成证据——API 合约允许宿主限量返回
        // （满窗/短窗都可能还有更多文本，codex 三轮 P1），凭读数连发
        // 会误伤合约宿主；删除不生效的宿主由 guard 有界放弃兜底。
        var window: EditorPort.TextWindow = editor.textBeforeCursorWindow(SCAN_UNITS)
            ?: run {
                // DEL 连发删除的字符内容不可知，快照作废。
                deletedBeforeCursor = null
                deletedTailBeforeCursor = null
                return keyBurst(KEY_BURST)
            }
        var rounds = 0
        var deleted = ""
        // 快照可信前提：选区折叠（非折叠时删除/恢复语义与选中段
        // 交缠，恢复的 commitText 会替换选中内容丢字，codex 复审
        // P1）+ 每轮窗口与实际删除范围可证一致（起点劈开代理对时
        // 码点删除跨过完整字素，窗口文本只有半个，不等价）。
        var snapshotTrusted = selectionCollapsed
        while (rounds < 24) {
            val count = window.codePoints
            if (count <= 0) break
            if (window.text.isNotEmpty() && Character.isLowSurrogate(window.text.first())) {
                snapshotTrusted = false
            }
            if (!editor.deleteSurrounding(window)) {
                // API 明拒后连发删的字符内容不可知，快照作废。
                deletedBeforeCursor = null
                deletedTailBeforeCursor = null
                return keyBurst(count.coerceAtMost(KEY_BURST))
            }
            deleted = window.text + deleted
            // 登记本轮删后选区：删除自身的回调不许进外部编辑分支——
            // 那会作废刚保存的快照（P2-3/P1-1 生命周期收口）。
            expectDeletion(window.text.length)
            rounds += 1
            val next = editor.textBeforeCursorWindow(SCAN_UNITS)
            if (next == null) {
                deletedBeforeCursor = null
                deletedTailBeforeCursor = null
                return
            }
            window = next
        }
        if (deleted.isEmpty()) {
            // 空窗 no-op：这次手势什么都没删，保留既有快照让下滑恢复
            // 仍指向上一次真实删除（codex 复审 P2：不得被空串覆盖）。
            return
        }
        // guard 有界放弃=部分删除：写回会插进残留文本之前，内容与
        // 光标都不对，快照作废、下滑回落宿主 Ctrl+Z（codex 复审 P2）。
        if (window.codePoints != 0 || !snapshotTrusted) {
            deletedBeforeCursor = null
            deletedTailBeforeCursor = null
            return
        }
        deletedBeforeCursor = deleted
        // 光标后尾部留档：宿主删右侧文本常无选区回调，恢复前核对
        // 尾部一致才允许写回（codex 复审 P1 同框反例）。
        deletedTailBeforeCursor = editor.textAfterCursorWindow(SCAN_UNITS)
    }

    /** 登记删除自身的选区回声：光标左移 units 个 UTF-16 单位。追加
     *  不清旧（旧预期属于在途操作，清掉会让迟到回声误判外部编辑）；
     *  回声匹配走 FIFO 排水（onEditorSelectionChanged），中间档登记
     *  自然并掉。选区未知（-1，宿主从未告知）则放弃登记——此时回
     *  声会被判外部编辑、快照作废，是可接受的保守降级。 */
    private fun expectDeletion(units: Int) {
        if (predictedSelectionStart < 0 || predictedSelectionEnd < 0) return
        val base = minOf(predictedSelectionStart, predictedSelectionEnd)
        val target = (base - units).coerceAtLeast(0)
        predictedSelectionStart = target
        predictedSelectionEnd = target
        expectedSelections.addLast(target to target)
    }

    /** #85 下滑恢复：把上滑删掉的内容原样写回——光标随 commitText
     *  落在写回文本之后，恰是删除前的位置，无选中态（宿主 Ctrl+Z 的
     *  恢复会带选中，验收 2026-11-05 裁定不用）。返回 false = 无可用
     *  快照（xterm 连发删除/删后又输入过/部分删除/未对齐窗口/非折叠
     *  选区/尾部已变），调用方回落 Ctrl+Z。校验三件：光标前为空、
     *  光标后尾部与删除完成时一致（右侧无回调的宿主编辑靠它暴露）、
     *  选区折叠（commitText 会替换选中段）。校验失败同样作废快照。 */
    fun undoDeleteBeforeCursor(selectionStart: Int = 0, selectionEnd: Int = selectionStart): Boolean {
        val snapshot = deletedBeforeCursor ?: return false
        if (snapshot.isEmpty()) return false
        // 与删除入口同款裁决：未知选区（-1）按非折叠拒绝。
        if (!(selectionStart >= 0 && selectionStart == selectionEnd)) {
            deletedBeforeCursor = null
            deletedTailBeforeCursor = null
            return false
        }
        val window = editor.textBeforeCursorWindow(SCAN_UNITS)
        if (window == null || window.codePoints != 0) {
            // 查询失效=无从校验；光标前有内容=删后有过编辑/移位。
            deletedBeforeCursor = null
            deletedTailBeforeCursor = null
            return false
        }
        val recordedTail = deletedTailBeforeCursor
        if (recordedTail != null) {
            val currentTail = editor.textAfterCursorWindow(SCAN_UNITS)
            if (currentTail == null || currentTail.text != recordedTail.text) {
                // 光标后内容已变（宿主删了右侧/追加了文本）：删后现场
                // 不存在，不得写回。
                deletedBeforeCursor = null
                deletedTailBeforeCursor = null
                return false
            }
        }
        deletedBeforeCursor = null
        deletedTailBeforeCursor = null
        userInputGeneration++
        invalidateWordUndo()
        // 每轮删除都登记过选区预测，此时预测=删后光标，+快照长度=
        // 删前光标：恢复自身的回声按 own 排水，不进外部编辑分支。
        expectReplacement(snapshot.length)
        // 恢复不是新输入（原文上屏时已计数），不进 #41 统计。
        editor.commitTextUntracked(snapshot)
        return true
    }

    /** DEL 键连发兜底：每次删光标前一个字符，位置 0 处 no-op 不会过删
     *  （终端宿主删到提示符自然停）。emoji 等增补平面字符一次 DEL 删
     *  整个字素，键数按码点计可能多补一发，位置 0 停住即无害。 */
    private fun keyBurst(count: Int) {
        onUntrackedEditorMutation()
        repeat(count) { editor.sendDeleteKey() }
    }

    /** #34 回滑恢复：把会话缓冲里最后删掉的一个字符弹回编辑器。
     *  onExternalEditorMutation 先作废选择预测与词撤销——commit 会移动
     *  光标，残留的撤销记录按代际校验必须失效。 */
    fun gestureRestore(text: String) {
        onExternalEditorMutation()
        // 写回了字符：文本已变，删除快照过期。
        invalidateDeleteSnapshot()
        expectReplacement(text.length)
        editor.commitText(text)
    }

    fun enterRaw(): DispatchAck {
        userInputGeneration++
        invalidateDeleteSnapshot()
        invalidateWordUndo()
        lastEnterConsumedComposing = false
        return dispatch(EngineCommand.EnterRaw)
    }

    fun choose(expectedRevision: Long, candidateId: String): DispatchAck {
        userInputGeneration++
        invalidateDeleteSnapshot()
        invalidateWordUndo()
        return dispatch(EngineCommand.Choose(expectedRevision, candidateId))
    }

    /** 删除当前高亮候选（librime Shift+Delete 通道）。 */
    fun deleteHighlighted(): DispatchAck {
        userInputGeneration++
        invalidateWordUndo()
        return dispatch(EngineCommand.DeleteHighlighted)
    }

    /** 删除任意候选（seek 到所在页 + Down 移高亮 + Shift+Delete）。 */
    fun deleteCandidate(candidateId: String): DispatchAck {
        userInputGeneration++
        invalidateWordUndo()
        return dispatch(EngineCommand.DeleteCandidate(candidateId))
    }

    fun pageNext(expectedRevision: Long): DispatchAck {
        userInputGeneration++
        pageRequests++
        return dispatch(EngineCommand.PageNext(expectedRevision))
    }

    /** #103 组合内光标原子移动（空格横滑，默认开，可手动关）：模式/开关
     *  白名单由调用方（FeelimeService.scrubCursor 桥）判定——这里只面
     *  对活引擎。移动不改词缓存（不 invalidateWordUndo：内容未变，
     *  重算分段由引擎内部处理）。 */
    fun movePreeditCursor(steps: Int): DispatchAck =
        dispatch(EngineCommand.MovePreeditCursor(steps))

    fun pagePrevious(expectedRevision: Long): DispatchAck {
        userInputGeneration++
        pageRequests++
        return dispatch(EngineCommand.PagePrevious(expectedRevision))
    }

    fun reset(): DispatchAck {
        userInputGeneration++
        invalidateWordUndo()
        return dispatch(EngineCommand.Reset)
    }

    /**
     * External paste (clipboard/favorites panel, design §3.7): stop any ASR
     * session, clear the engine buffer through the normal command path, scrub
     * the editor's composing span synchronously, then commit. Going through
     * Reset keeps composingActive/rawInput consistent — a bare
     * finishComposing+commit would leave the engine's old buffer alive and
     * the next keystroke would open a second preedit over the pasted text.
     */
    fun pasteExternal(text: String, countStats: Boolean = true, onComplete: (Long) -> Unit = {}): DispatchAck {
        val input = ++userInputGeneration
        invalidateDeleteSnapshot()
        // 完成回调携带接受时的代际；排队期间的新输入不能被 Reset 回声掩盖。
        val after = { onComplete(input) }
        asrGuard()
        if (pendingEngine != null || replaying) {
            return enqueueQueued(QueuedInput.Literal(text, countStats, after))
        }
        return pasteExternalNow(text, countStats, after)
    }

    /** 同字面提交共用输入队列，执行时再检查组合、目标和开关。见 design §5.2.1。 */
    fun inputSymbol(open: String, isCurrent: () -> Boolean, canPair: () -> Boolean): DispatchAck {
        userInputGeneration++
        invalidateDeleteSnapshot()
        asrGuard()
        val item = QueuedInput.Symbol(open, isCurrent, canPair)
        if (pendingEngine != null || replaying) return enqueueQueued(item)
        return inputSymbolNow(item)
    }

    private fun inputSymbolNow(item: QueuedInput.Symbol, onComplete: () -> Unit = {}): DispatchAck {
        if (!item.isCurrent()) {
            onComplete()
            return DispatchAck.Rejected(EngineCode.STALE_STAMP)
        }
        val open = item.open
        val close = PAIRED_SYMBOLS[open]
        val start = predictedSelectionStart
        val canPairNow = item.canPair()
        if (close == null || composingActive || inPasswordField || !canPairNow ||
            !pairedSelectionKnown || start < 0 || start != predictedSelectionEnd
        ) {
            // 用户报「偶尔不成对」而不可稳定复现：字面回退必须留一条
            // 可读原因（logcat 标签 FeelimePair，见 service 的 sink）。
            diag("pairSkip literal=$open close=${close != null} composing=$composingActive " +
                "pwd=$inPasswordField canPair=$canPairNow known=$pairedSelectionKnown " +
                "start=$start predEnd=$predictedSelectionEnd")
            return pasteExternalNow(open, onComplete = onComplete)
        }

        // 在这一对里面再补一对（用户实测 2026-11-20："" 里再打 ' 得到
        // "''"）：外层记录挂成 parent，内层删净后恢复，外层仍可联删。
        val parent = pendingPairedSymbol?.takeIf { caretInsidePairedSymbol() }
        invalidateWordUndo()
        when (editor.commitPaired(open, close, start)) {
            // 提交失败走字面回退，外层归属保持原样（提交什么都没发生）。
            EditorPort.PairedCommit.NOT_COMMITTED -> return pasteExternalNow(open, onComplete = onComplete)
            EditorPort.PairedCommit.AT_END -> {
                clearPairedSymbol()
                expectCaret(start + open.length + close.length)
            }
            EditorPort.PairedCommit.CENTERED -> {
                clearPairedSymbol()
                val center = start + open.length
                expectCaret(center)
                pendingPairedSymbol = PairedSymbol(open, close, center, editorGeneration, parent)
            }
        }
        onComplete()
        return DispatchAck.Accepted
    }

    private fun pasteExternalNow(text: String, countStats: Boolean = true, onComplete: () -> Unit = {}): DispatchAck {
        if (countStats) removeAutomaticSpaceBefore(text)
        invalidateWordUndo()
        // A live composition must LAND before the literal -
        // flicks/long-press popups/symbols all arrive here, and the old
        // setComposing("") wiped the preedit (x + flick-up e produced "3",
        // dropping the x). Stopped mirroring the pinyin into
        // the editor, so there is no span to finishComposing any more: the
        // raw buffer is committed EXPLICITLY instead, then the engine reset
        // cannot touch the editor (composingActive is already false when its
        // echo arrives).
        if (composingActive) {
            // librime's preedit interleaves display-only spaces at syllable
            // boundaries ("xi an") - they are not user input and must not
            // land (the Enter path has the same quirk by design).
            if (composingRaw.isNotEmpty()) {
                val raw = composingRaw.replace(" ", "")
                expectReplacement(raw.length)
                editor.commitText(raw)
            }
            composingRaw = ""
            composingActive = false
        }
        var resetApplied = false
        var committed = false
        var completed = false
        fun complete() {
            if (!completed && resetApplied && committed) {
                completed = true
                onComplete()
            }
        }
        // Reset 回声可以同步或延后到达；后继联想必须等回声和文字提交都完成。
        val ack = dispatchLive(EngineCommand.Reset) {
            resetApplied = true
            complete()
        }
        expectReplacement(text.length)
        // 粘贴通道（issue #44）不进 #41 统计；用户键出的 raw 预提交
        // 仍计数。
        if (countStats) editor.commitText(text) else editor.commitTextUntracked(text)
        frenchSpacePending = countStats && mode == InputMode.FRENCH &&
            (text == "..." || (text.length == 1 && text[0] in ",;:!?…"))
        committed = true
        complete()
        return ack
    }

    /**
     * Candidate-bar × (design: candidate compose controls): abort the current
     * composition and restore Direct/tools. Same scrub ordering as
     * [pasteExternal] — the engine buffer must go through the Reset command
     * path or the next keystroke would resurrect the old preedit.
     */
    fun clearComposing(scrubEditor: Boolean = true): DispatchAck {
        userInputGeneration++
        invalidateWordUndo()
        if (scrubEditor) expectReplacement(0)
        val ack = dispatch(EngineCommand.Reset)
        if (scrubEditor) {
            editor.setComposing("")
            editor.finishComposing()
        }
        composingActive = false
        return ack
    }

    fun close() {
        if (warmupQueue.isNotEmpty()) diag("queueDropped n=${warmupQueue.size} at=close")
        warmupQueue.clear()
        invalidateWordUndo()
        closeEngineSession()
        abandonPending()
        clearPairedSymbol()
        newSession()
    }

    private fun engineIsActive(): Boolean = !closed

    /** Single queue entrance for every user-input path (mode-fallback §2.5):
     *  the item is ALWAYS enqueued (nothing is lost); overflowing the cap
     *  settles on Direct with the overflow as the reason — during warmup the
     *  failed mode is the pending session's, during a live replay it is the
     *  mode being replayed. */
    private fun enqueueQueued(item: QueuedInput): DispatchAck {
        // #12 复发取证：排队不丢键但会延迟到上一命令事件回来；被模式
        // 重建清空的键在这里留痕（dispatchQueued/queueDropped 成对看）。
        diag("dispatchQueued cmd=${item::class.simpleName} q=${warmupQueue.size + 1}")
        warmupQueue.addLast(item)
        if (warmupQueue.size > MAX_WARMUP_QUEUE) {
            if (replaying) {
                // A command is dispatched but its event has not been applied
                // yet; degrading now would re-stamp and drop it (P1: typed
                // key lost). Degrade when the replay reaches a quiescent
                // point instead — the queue keeps every key until then.
                overflowPending = true
            } else {
                degradeToDirect(overflowFailedMode(), DegradeReason.QUEUE_OVERFLOW)
            }
        }
        return DispatchAck.Accepted
    }

    /** The mode an overflow degrade blames: the pending warmup's target, or
     *  the mode being replayed. Direct itself overflowing (event backpressure
     *  on a plain Direct session) is nobody's failure — no degrade badge. */
    private fun overflowFailedMode(): InputMode? {
        val failed = pendingStamp?.mode ?: mode
        return if (failed == InputMode.DIRECT) null else failed
    }

    /** Run the deferred overflow degrade at a replay quiescent point.
     *  Returns true when it fired: the caller must STOP — degradeToDirect
     *  started its own replay chain, and continuing the caller's loop would
     *  run two chains against one queue (round-4 review). */
    private fun takeOverflowDegrade(): Boolean {
        if (!overflowPending) return false
        overflowPending = false
        degradeToDirect(overflowFailedMode(), DegradeReason.QUEUE_OVERFLOW)
        return true
    }

    private fun dispatch(command: EngineCommand): DispatchAck {
        if (closed && command != EngineCommand.Start) {
            diag("dispatchRejected cmd=${command::class.simpleName} code=STALE_STAMP closed=true")
            return DispatchAck.Rejected(EngineCode.STALE_STAMP)
        }
        if (pendingEngine != null || replaying) {
            // #H 排队命令也占序（回放时各自 dispatch 再取新序——水位
            // 语义是「事件生成序」，回放事件到达时 JS 屏障按最新序放行）。
            return enqueueQueued(QueuedInput.Command(command))
        }
        // Live events are posted too. Keep subsequent keys and mode/session
        // changes behind the applied event, just like warmup replay.
        replaying = true
        val ack = if (command == EngineCommand.EnterRaw) {
            dispatchLiveEnter { replayWarmupQueue() }
        } else {
            dispatchLive(command) { replayWarmupQueue() }
        }
        if (ack is DispatchAck.Rejected) {
            diag("dispatchRejected cmd=${command::class.simpleName} code=${ack.code.name}")
        }
        return ack
    }

    private fun dispatchLive(
        command: EngineCommand,
        onComplete: (() -> Unit)? = null,
    ): DispatchAck {
        // Candidate prefetch can arrive just after selection with an old revision.
        // Paging does not edit the host or confirm the next word.
        when (command) {
            EngineCommand.Backspace, is EngineCommand.PageNext, is EngineCommand.PagePrevious -> Unit
            else -> finishLearning()
        }
        // 等到下一个字母才补空格，连续标点、手动空格和小数不会多出空格。
        // 在实际执行处消费，避免快速连打时前一个标点还在队列中。
        if (frenchSpacePending && command !is EngineCommand.PageNext && command !is EngineCommand.PagePrevious) {
            frenchSpacePending = false
            if (mode == InputMode.FRENCH && !composingActive && command is EngineCommand.Key &&
                Character.isLetter(command.unicodeScalar)) {
                expectReplacement(1)
                editor.commitText(" ")
            }
        }
        if (command == EngineCommand.Reset) clearWordContext()
        if (!composingActive && command is EngineCommand.Key) {
            val eligible = contextAllowed && !inPasswordField && predictedSelectionStart > 0 &&
                predictedSelectionStart == predictedSelectionEnd
            val previous = confirmedTail
            confirmedTail = ""
            val word = ++wordGeneration
            val session = stamp
            if (engine.beginWord("", "") && eligible) {
                // Never wait for the host or reorder an already visible page. Later keys
                // of this word can use the result until the editor, session or word changes.
                editor.requestWordLeft(predictedSelectionStart) { left ->
                    if (!closed && word == wordGeneration && session == stamp) {
                        if (left.endsWith(previous)) confirmedTail = previous
                        engine.beginWord(left, previous)
                    }
                }
            }
        }
        // 排队期间还没写入，必须在实际执行处作废上一对。例外：光标仍在
        // 补出的一对里面时，键入/提交只是往对里添内容，成对记录保留——
        // 用户要求「（ → 打 abc → 删掉 abc → 再删（连右括号一起删」。
        when (command) {
            is EngineCommand.Key, EngineCommand.Space, is EngineCommand.Choose,
            EngineCommand.Reset, is EngineCommand.RestoreWord, is EngineCommand.MovePreeditCursor ->
                if (!caretInsidePairedSymbol()) clearPairedSymbol()
            else -> Unit
        }
        if (command == EngineCommand.Backspace) {
            val undo = lastWordCommit
            if (undo != null && canReopen(undo)) return reopenLastWord(undo, onComplete)
        }
        if (command is EngineCommand.Key &&
            (mode == InputMode.FRENCH || mode == InputMode.RUSSIAN) &&
            isWordPunctuation(command.unicodeScalar) &&
            !(composingActive && (command.unicodeScalar == '\''.code || command.unicodeScalar == '’'.code))) {
            val ack = pasteExternalNow(String(Character.toChars(command.unicodeScalar)))
            onComplete?.invoke()
            return ack
        }
        val requestStamp = stamp
        var completed = false
        // #12 复发取证：dispatch 发出→事件在主线程执行的回压时长（含
        // 主线程排队）。超 120ms 打点；正常打字零噪音。计时用
        // System.nanoTime（JVM 单测无 SystemClock stub，codex 终审 P0）。
        val sentAt = System.nanoTime()
        // #H 命令完成水位（design §4.1 五审 B2 终案）：每条 dispatch 分配
        // 单调序号，事件回声携带（生成时快照）——JS 硬键屏障靠它判断
        // 「最后一个已发起命令的结果已送达」，与引擎内 revision 是两个
        // 字段（revision 服务 Choose/Page 的 STALE 校验）。
        val seq = ++dispatchSeq
        val hwTag = pendingHwTag
        fun complete() {
            if (completed || requestStamp != stamp) return
            completed = true
            onComplete?.invoke()
        }
        val ack = engine.dispatch(EngineRequest(stamp, command)) { event ->
            mainPoster {
                val lag = (System.nanoTime() - sentAt) / 1_000_000
                if (lag > 120) diag("dispatchLag cmd=${command::class.simpleName} ms=$lag")
                val pair = pendingPairedSymbol
                // 光标正好停在中间（联删裁决），或上一笔对内删除还没收到
                // 宿主回声（预测只减了一个 UTF-16 单位，宿主按码点/字素
                // 删除时会偏）：这两种情况都不能只信预测，问宿主当前文本
                // 和光标定夺。其余对内删除照本地预测走，成对记录由
                // deleteOneEditorUnit 保留。
                val atCenter = pair != null && predictedSelectionStart == pair.center &&
                    predictedSelectionEnd == pair.center
                val deleteUnconfirmed = insideDeletePredicted >= 0 &&
                    predictedSelectionStart == predictedSelectionEnd
                if (command == EngineCommand.Backspace && !event.consumed &&
                    event.code == EngineCode.EMPTY_COMPOSING && event.stamp == stamp &&
                    event.revision > lastAppliedRevision && !composingActive && pair != null &&
                    (atCenter || deleteUnconfirmed)
                ) {
                    editor.verifyPairedSymbol(pair.open, pair.close, pair.center) { matches ->
                        if (requestStamp != stamp) return@verifyPairedSymbol
                        // 查询期间移位或走了直达宿主的编辑入口，旧退格不再作用于新现场。
                        val result = if (pendingPairedSymbol === pair && matches != null) event
                            else event.copy(consumed = true)
                        val pairedDeleteStarted: ((Int, Int, Int, Int, PairedSymbol?) -> Unit)? =
                            if (result === event && matches == true) {
                                // 宿主核对通过 = 真实光标就在中间：预测偏了
                                // （多单位删除那个方向）也按中间执行联删。
                                predictedSelectionStart = pair.center
                                predictedSelectionEnd = pair.center
                                { shiftTo, center, target, marker, parent ->
                                    awaitPairedDelete(shiftTo, center, target, marker, parent, ::complete)
                                }
                            } else null
                        onEngineEvent(result, command, seq, hwTag, pairedDeleteStarted)
                        if (pairedDelete == null) complete()
                    }
                } else {
                    onEngineEvent(event, command, seq, hwTag)
                    complete()
                }
            }
        }
        if (ack != DispatchAck.Accepted) complete()
        return ack
    }

    /**
     * Enter's host action must be decided after preceding queued commands have
     * updated composingActive.  The callback therefore performs the decision
     * after the engine event, which also works when mainPoster is asynchronous
     * in production.
     */
    private fun dispatchLiveEnter(onComplete: (() -> Unit)? = null): DispatchAck {
        finishLearning()
        clearPairedSymbol()
        val hadComposing = composingActive
        lastEnterConsumedComposing = false
        val requestStamp = stamp
        var completed = false
        fun complete() {
            if (completed || requestStamp != stamp) return
            completed = true
            if (hadComposing) {
                lastEnterConsumedComposing = true
            } else {
                onUntrackedEditorMutation()
                editor.performEditorAction()
            }
            onComplete?.invoke()
        }
        // #H 水位快照（codex 代码评审 P2-10）：与 dispatchLive 相同的
        // 捕获时点——mainPoster 回调执行时 hwTag 的 finally 已把
        // pendingHwTag 恢复 0，回调内再读=Enter 永远丢自己的完成水位。
        val seq = ++dispatchSeq
        val hwTag = pendingHwTag
        val ack = engine.dispatch(EngineRequest(stamp, EngineCommand.EnterRaw)) { event ->
            mainPoster {
                onEngineEvent(event, EngineCommand.EnterRaw, seq, hwTag)
                complete()
            }
        }
        if (ack != DispatchAck.Accepted) {
            // A rejected Enter never reaches the editor.  Still release a
            // warmup replay continuation, but do not synthesize an action.
            if (!completed) {
                completed = true
                onComplete?.invoke()
            }
        }
        return ack
    }

    /**
     * Replay warmup commands one at a time.  Posting the next dispatch only
     * after the previous event has been applied preserves command semantics
     * (especially Backspace/Space/Enter) even when mainPoster posts to the
     * Android main looper instead of running inline.
     */
    private fun replayWarmupQueue() {
        if (takeOverflowDegrade()) return
        diag("replayQueue n=${warmupQueue.size} mode=${mode.wireName}")
        replaying = true
        val generation = ++warmupReplayGeneration
        fun next() {
            if (generation != warmupReplayGeneration) return
            val item = warmupQueue.removeFirstOrNull()
            if (item == null) {
                replaying = false
                // Drain finished: a deferred overflow degrade re-enters the
                // unified transition from a genuinely quiescent point. The
                // degrade starts its own replay chain and owns the queue.
                takeOverflowDegrade()
                return
            }
            when (item) {
                is QueuedInput.Command -> {
                    if (item.value == EngineCommand.EnterRaw) dispatchLiveEnter(::next)
                    else dispatchLive(item.value, ::next)
                }
                is QueuedInput.Literal -> {
                    pasteExternalNow(item.text, item.countStats) {
                        item.after()
                        if (generation == warmupReplayGeneration) next()
                    }
                }
                is QueuedInput.Symbol -> {
                    inputSymbolNow(item) {
                        if (generation == warmupReplayGeneration) next()
                    }
                }
                is QueuedInput.Accept -> {
                    acceptCurrentCompositionNow()
                    item.after()
                    if (generation == warmupReplayGeneration) next()
                }
                is QueuedInput.Mode -> {
                    replaying = false
                    selectKeyboard(item.value, item.keyboardId)
                    if (pendingEngine == null) replayWarmupQueue()
                }
            }
        }
        next()
    }

    /** Unified degrade transition (mode-fallback §2.1): dispose the old live
     *  AND pending engines, settle on a real Direct engine, record WHY (with a
     *  fresh seq — a retry that fails again notifies again), emit exactly one
     *  notification, then replay whatever was typed into Direct. */
    private fun degradeToDirect(failedMode: InputMode?, reason: DegradeReason) {
        val live = engine
        val liveStamp = stamp
        val liveWasStarted = liveEngineStarted
        val warmupEngine = pendingEngine
        val warmupStamp = pendingStamp
        clearWarmupTimeout()
        pendingEngine = null
        pendingStamp = null
        pendingLastRevision = 0
        // Mark the old session closed BEFORE the closes: with an inline
        // mainPoster the close's CLOSED event lands during the dispatch call,
        // and a still-false `closed` would re-enter the unexpected-death
        // branch — one failure, two degrade notifications (round-5 review).
        closed = true
        // A degrade is a forced mode switch: the unconfirmed composition
        // lands exactly once, with the mode family's own semantics — pinyin
        // commits the raw input (IN-04 回车上原串), span modes finish the
        // host span (same as an explicit mode switch, IN-08). Committing the
        // raw for span modes too double-landed the word (round-5 review).
        if (composingActive) {
            if (isPinyinFamily(mode)) {
                val raw = composingRaw.replace(" ", "")
                if (raw.isNotEmpty()) {
                    expectReplacement(raw.length)
                    editor.commitText(raw)
                }
            } else {
                editor.finishComposing()
            }
            composingActive = false
            composingRaw = ""
        }
        if (liveWasStarted) beginClose(live, liveStamp, background)
        if (warmupEngine != null && warmupStamp != null) {
            beginClose(warmupEngine, warmupStamp, background)
        }
        mode = InputMode.DIRECT
        sessionSchemaId = null
        engineSessionGeneration += 1
        stamp = EngineStamp(editorGeneration, engineSessionGeneration, mode)
        lastAppliedRevision = 0
        closed = false
        engine = DirectTextEngine()
        liveEngineStarted = true
        engineMatchesMode = false
        startDirect()
        degradeSeq += 1
        degraded = failedMode?.let { DegradeState(it, reason, degradeSeq) }
        // println (not android.util.Log): this class is JVM-unit-tested and
        // must stay android-free; System.out lands in logcat regardless.
        println(
            "FeelimeEngine: engine degraded failedMode=$failedMode reason=$reason " +
                "seq=$degradeSeq queue=${warmupQueue.size} mode=$mode",
        )
        diag("degrade failedMode=${failedMode?.wireName ?: "none"} reason=${reason.name} " +
            "seq=$degradeSeq queue=${warmupQueue.size}")
        notifyDegrade()
        replayWarmupQueue()
    }

    /** Synthetic degrade notification — the ONLY payload carrying
     *  [EngineEvent.degrade] with degradedActive=true; engines never produce
     *  these. Emitted after the transition has settled, never before. */
    private fun notifyDegrade() {
        val state = degraded ?: return
        mainPoster {
            listener(
                EngineEvent(
                    stamp,
                    1L,
                    Phase.READY,
                    EngineState("", "", emptyList(), false, false, null),
                    false,
                    EngineCode.OK,
                    degrade = state,
                    degradedActive = true,
                ),
            )
        }
    }

    private fun clearDegrade(notify: Boolean) {
        val previous = degraded ?: return
        diag("clearDegrade prev=${previous.failedMode?.wireName}/${previous.reason.name}/seq=${previous.seq}")
        degraded = null
        if (notify) {
            mainPoster {
                listener(
                    EngineEvent(
                        stamp,
                        1L,
                        Phase.READY,
                        EngineState("", "", emptyList(), false, false, null),
                        false,
                        EngineCode.OK,
                        degrade = previous,
                        degradedActive = false,
                    ),
                )
            }
        }
    }

    private fun newSession() {
        finishLearning()
        // 不动成对归属：这里换的是引擎会话，宿主编辑器与文本没变（模式
        // 切换、语音会话、用户数据重建都走这里）。换编辑器/换代的地方
        // （onEditorStarted、进出密码框、close）各自显式清。
        pairedDelete?.cancel?.invoke()
        pairedDelete = null
        warmupReplayGeneration += 1
        replaying = false
        overflowPending = false
        engineSessionGeneration += 1
        stamp = EngineStamp(editorGeneration, engineSessionGeneration, mode)
        lastAppliedRevision = 0
        closed = false
    }

    /** 这些模式同步起跑引擎、不进 Direct-first warmup（无语言数据装载）。
     * DIRECT 之外只有手写：其 Direct 引擎只承载控制键，笔迹识别走独立的
     * 手写引擎（design/handwriting.md §1）——挂进 warmup 只会让
     * 切换平白多一个 LOADING 相位。 */
    private fun servesDirectly(mode: InputMode): Boolean =
        mode == InputMode.DIRECT || mode == InputMode.HANDWRITING

    private fun startEngine(next: InputMode, keyboardId: String = next.wireName) {
        // Transition table (mode-fallback §2.2): a deliberate start clears the
        // degraded state — EXCEPT the retry of the very mode that failed,
        // which stays degraded until the real engine's READY lands (or the
        // warmup fails again, degrading anew with a fresh seq).
        diag("startEngine target=${next.wireName} degradedBefore=${degradeSummary()}")
        engineStartAt = System.nanoTime()
        if (degraded != null && next != degraded?.failedMode) {
            diag("clearDegrade reason=deliberateStart")
            clearDegrade(notify = true)
        }
        mode = next
        currentKeyboardId = keyboardId
        stamp = EngineStamp(editorGeneration, engineSessionGeneration, mode)
        lastAppliedRevision = 0
        closed = false
        val target = runCatching { engineFactory(next, keyboardId) }.getOrElse {
            // The old branch silently served a started Direct under the
            // TARGET mode's label with no event and no flag — the exact
            // invisible-degradation shape reported in the field. Route it
            // through the unified transition (mode-fallback §1).
            sessionSchemaId = null
            degradeToDirect(next, DegradeReason.ENGINE_FACTORY_FAILED)
            return
        }
        // 记录目标会话的 schema（warmup 期也以目标为准；Direct 为 null）。
        sessionSchemaId = target.schemaId()
        engineMatchesMode = servesDirectly(next) || background == null
        if (servesDirectly(next) || background == null) {
            engine = target
            liveEngineStarted = true
            val ack = target.dispatch(EngineRequest(stamp, EngineCommand.Start)) { event ->
                mainPoster { onEngineEvent(event) }
            }
            if (ack != DispatchAck.Accepted) {
                // Direct itself failed to start (test engines only); settle on
                // a fresh Direct WITHOUT recording a degrade — this is not a
                // failed Chinese mode.
                degradeToDirect(null, DegradeReason.ENGINE_INIT_FAILED)
            }
            return
        }
        // Direct-first (): an interim Direct engine stands by but is
        // NOT started and publishes nothing — READY would be a lie. Keys
        // typed during warmup are queued and replayed into the winner.
        engine = DirectTextEngine()
        liveEngineStarted = false
        val targetStamp = EngineStamp(editorGeneration, engineSessionGeneration + 1, mode)
        pendingStamp = targetStamp
        pendingLastRevision = 0
        pendingEngine = target
        clearWarmupTimeout()
        cancelWarmupTimeout = delayPoster?.invoke(15_000L) {
            if (pendingStamp == targetStamp) {
                degradeToDirect(targetStamp.mode, DegradeReason.WARMUP_TIMEOUT)
            }
        }
        mainPoster {
            listener(
                EngineEvent(
                    stamp,
                    1L,
                    Phase.LOADING,
                    EngineState("", "", emptyList(), false, false, null),
                    false,
                    EngineCode.OK,
                ),
            )
        }
        background.execute {
            // Capture immutable identity at task creation. Never read the
            // mutable current pendingStamp from a delayed background task.
            val ack = target.dispatch(EngineRequest(targetStamp, EngineCommand.Start)) { event ->
                mainPoster {
                    if (pendingEngine === target && pendingStamp == targetStamp) onEngineEvent(event)
                }
            }
            if (ack != DispatchAck.Accepted) {
                mainPoster {
                    if (pendingEngine === target && pendingStamp == targetStamp) {
                        onEngineEvent(pendingAbandoned(targetStamp))
                    }
                }
            }
        }
    }

    private fun pendingAbandoned(targetStamp: EngineStamp): EngineEvent =
        EngineEvent(
            targetStamp,
            1L,
            Phase.ERROR,
            EngineState("", "", emptyList(), false, false, null),
            false,
            EngineCode.ENGINE_INIT_FAILED,
        )

    private fun startDirect() {
        liveEngineStarted = true
        engine.dispatch(EngineRequest(stamp, EngineCommand.Start)) { event ->
            mainPoster { onEngineEvent(event) }
        }
    }

    private fun closeEngineSession() {
        // `closed` MUST be set before the dispatch: an inline mainPoster (the
        // JVM tests, and any engine that answers synchronously) delivers the
        // CLOSED event during the dispatch call itself, and a late assignment
        // would make the initiated close look like an unexpected engine death.
        closed = true
        beginClose(engine, stamp, executor = null)
    }

    private fun abandonPending() {
        val engine = pendingEngine
        val pending = pendingStamp
        clearWarmupTimeout()
        pendingEngine = null
        pendingStamp = null
        pendingLastRevision = 0
        if (engine == null || pending == null) return
        // Through the bookkeeping: a FAILED pending close must block later
        // swaps around this engine just like a failed recreate close
        // (round-5 review).
        beginClose(engine, pending, background)
    }

    fun onEngineEvent(
        event: EngineEvent,
        command: EngineCommand? = null,
        seq: Long = 0L,
        hwTag: Long = 0L,
        pairedDeleteStarted: ((Int, Int, Int, Int, PairedSymbol?) -> Unit)? = null,
    ) {
        // The stamp check is what makes late async callbacks harmless: after
        // any generation or mode change their stamp no longer matches.
        if (pendingStamp != null && event.stamp == pendingStamp) {
            onPendingEvent(event)
            return
        }
        if (event.stamp != stamp) {
            // 诊断埋点（issue #12）：快速模式切换后键入无候选的排查——
            // 迟到事件被 stamp 拦下在这里不可见。只记代际/模式/相位。
            diag("eventDropped reason=stampMismatch phase=${event.phase.name} " +
                "got=${event.stamp.engineSessionGeneration}/${event.stamp.mode.wireName} " +
                "want=${stamp.engineSessionGeneration}/${stamp.mode.wireName}")
            return
        }
        if (event.revision <= lastAppliedRevision) {
            diag("eventDropped reason=revisionRegression phase=${event.phase.name} " +
                "rev=${event.revision} applied=$lastAppliedRevision")
            return
        }
        lastAppliedRevision = event.revision
        when (event.phase) {
            Phase.CLOSED -> {
                if (!closed) {
                    // We set `closed` synchronously around every initiated
                    // Close, so an un-closed CLOSED means the engine died on
                    // its own — settle on a fresh Direct and record why
                    // (mode-fallback §2.2). The trailing re-stamp of the
                    // initiated path must NOT run: degradeToDirect already
                    // opened a new session and started an engine. Composition
                    // state stays untouched here — degradeToDirect lands the
                    // pending pinyin raw itself.
                    lastWordCommit = null
                    listener(event)
                    degradeToDirect(
                        if (mode == InputMode.DIRECT) null else mode,
                        DegradeReason.ENGINE_RUNTIME_FAILED,
                    )
                    return
                }
                closed = true
                lastWordCommit = null
                listener(event)
                engineSessionGeneration += 1
                stamp = EngineStamp(editorGeneration, engineSessionGeneration, mode)
                lastAppliedRevision = 0
            }
            Phase.ERROR -> {
                lastWordCommit = null
                listener(event)
                // A Close's ERROR is a failed teardown, not a failed engine:
                // degrading here would ALSO flip the user's mode while the
                // recreate's swap decision restarts in the original mode
                // (round-5 review) — the close bookkeeping handles it.
                val reason = if (command is EngineCommand.Close) null
                else degradeReasonFor(event.code)
                if (reason != null) {
                    // Composition landing is degradeToDirect's job (mode
                    // family semantics); finishing here TOO double-landed
                    // span-mode words (round-5 R5-3).
                    // failedMode = the mode the failing engine was serving.
                    if (pendingEngine != null) {
                        degradeToDirect(
                            pendingStamp?.mode ?: event.stamp.mode,
                            reason,
                        )
                    } else {
                        degradeToDirect(event.stamp.mode, reason)
                    }
                }
            }
            else -> {
                // 诊断埋点（issue #12）：每次应用引擎状态记数量指纹
                // （不含文本内容）。rime 收键但不产候选 / composing 置位
                // 失败在这条上现形。
                diag("stateApplied phase=${event.phase.name} " +
                    "preedit=${event.state.composing.length} " +
                    "raw=${event.state.rawInput.length} " +
                    "cand=${event.state.candidates.size} " +
                    "commit=${event.state.commit != null} rev=${event.revision}")
                event.state.commit?.let { committed ->
                    // A commit changes the host editor even when the engine
                    // event itself is asynchronous. Start a new local
                    // mutation generation before arming a possible word undo.
                    editorMutationGeneration += 1
                    lastWordCommit = null
                    val previous = confirmedTail
                    expectReplacement(committed.length)
                    // 同一事件还可能补交未消费的硬键；旧组合已被本次 commit 替换，不能再扣一次。
                    composingActive = false
                    composingRaw = ""
                    val target = engine
                    editor.commitText(committed)
                    val accepted = editor.takeLearningReceipt()
                    if (accepted && !inPasswordField && target === engine && stamp == event.stamp) {
                        target.prepareLearning(event)?.let {
                            confirmedTail = hanTail(previous + committed)
                            deferLearning(committed, it)
                        }
                    }
                    wordGeneration++
                    target.beginWord("", "")
                    editor.finishComposing()
                    armWordUndo(committed, automaticSpace = command is EngineCommand.Choose)
                }
                if (event.state.commit == null && event.state.composing.isNotEmpty()) {
                    // 组合串只在键盘 UI 显示、不落到编辑器：光标仍在成对
                    // 符号里时保留成对记录（组词提交后删除回原位仍要联删）。
                    if (!caretInsidePairedSymbol()) clearPairedSymbol()
                    lastWordCommit = null
                    // Pinyin preedit lives on the keyboard UI
                    // (candidate bar / preedit line), NOT in the editor - the
                    // raw letters must not land before a word is chosen.
                    // Alphabetical spellcheck modes (French/Russian) and the
                    // editors' own composing spans keep the classic span.
                    // Own-app editors (settings textareas) mirror the span:
                    // invisible composition there reads as a dead keyboard.
                    if (mirrorsComposing()) {
                        // 宿主编辑器只镜像显示串：引擎回显里的 X/vv 是
                        // 点选别名，写进搜索框就是「Xni Xhao」这种内部
                        // 标记；长度簿记也必须与真正写入的串同源。
                        val shown = event.state.displayComposing
                        // 退格重新组词时 reopenComposing 已经一次性写好了整词和组合区。
                        val restored = command is EngineCommand.RestoreWord && command.word == shown
                        // 候选预取也会翻页。重复写同一组合串会让设置 WebView 重新执行搜索。
                        val paging = command is EngineCommand.PageNext || command is EngineCommand.PagePrevious
                        if (!restored && !(paging && composingActive && composingRaw == shown)) {
                            expectReplacement(shown.length)
                            editor.setComposing(shown)
                        }
                    }
                }
                if (event.state.commit == null && event.state.composing.isEmpty()) {
                    // finishComposingText() accepts the old span as committed
                    // text. When an engine consumed the last composing
                    // character (for example Backspace: "n" -> ""), clear
                    // that span first so the final character is not orphaned
                    // into the editor as a literal prefix.
                    if (composingActive) {
                        if (mirrorsComposing()) expectReplacement(0)
                        editor.setComposing("")
                        editor.finishComposing()
                        // 后面的硬键补交是新插入，旧 span 的长度已在清理时扣除。
                        composingActive = false
                        composingRaw = ""
                    }
                }
                if (!event.consumed && event.code == EngineCode.EMPTY_COMPOSING) {
                    deleteOneEditorUnit(pairedDeleteStarted)
                }
                // #H 硬键原子补交（design §5.3 五审 B3 终案）：rime 未接的
                // 硬字符（空组合数字等被 express_editor DirectCommit 后
                // kRejected）在事件循环内同步追加编辑器——不走
                // pasteExternal（会先提交 composingRaw，把后续已组字的
                // 内容以 raw 提前落地）。前组合若已被 DirectCommit 提交，
                // 其 commit 在本事件已落地，追加字符天然排其后。
                if (!event.consumed && event.code == EngineCode.OK &&
                    command is EngineCommand.Key && command.hw) {
                    val text = String(Character.toChars(command.unicodeScalar))
                    expectReplacement(text.length)
                    editor.commitText(text)
                }
                composingActive = event.state.commit == null && event.state.composing.isNotEmpty()
                // 落到编辑器的字面组合必须是显示串（无点选标记）。
                composingRaw = if (composingActive) event.state.displayComposing else ""
                lastEventSeq = if (seq != 0L) seq else lastEventSeq
                // #H：本事件的 hw tag 在应用点结算——补交（上分支）已完成，
                // 状态一致，listener 推送载荷的 hwDoneSeq 即刻生效。
                if (hwTag > hwDoneSeq) hwDoneSeq = hwTag
                listener(event)
            }
        }
    }

    /** EngineCode → why-we-degraded; null for ordinary request rejections
     *  (STALE_STAMP etc.), which are not engine failures. Shared by the live
     *  and pending ERROR paths so warmup failures are attributed the same
     *  way as running ones (a data mismatch must not be logged as an init
     *  failure — the field report needs the true reason). */
    private fun degradeReasonFor(code: EngineCode): DegradeReason? = when (code) {
        EngineCode.ENGINE_INIT_FAILED -> DegradeReason.ENGINE_INIT_FAILED
        EngineCode.ENGINE_DATA_MISMATCH -> DegradeReason.ENGINE_DATA_MISMATCH
        EngineCode.ENGINE_RUNTIME_FAILED -> DegradeReason.ENGINE_RUNTIME_FAILED
        else -> null
    }

    private fun onPendingEvent(event: EngineEvent) {
        if (event.revision <= pendingLastRevision) {
            diag("eventDropped reason=pendingRevisionRegression phase=${event.phase.name} " +
                "rev=${event.revision} applied=$pendingLastRevision")
            return
        }
        when (event.phase) {
            Phase.LOADING -> {
                pendingLastRevision = event.revision
                listener(event)
            }
            Phase.READY -> {
                pendingLastRevision = event.revision
                // The target engine can now serve keys: swap over, then
                // replay whatever was typed during warmup into it ().
                diag("engineReady mode=${event.stamp.mode.wireName} " +
                    "warmupMs=${(System.nanoTime() - engineStartAt) / 1_000_000} queue=${warmupQueue.size}")
                engineMatchesMode = true
                engine = pendingEngine!!
                stamp = pendingStamp!!
                // Restore the stamp/counter invariant: pending stamps are
                // minted at sessionGeneration+1, and a later newSession()
                // must not mint a colliding generation (a voice takeover's
                // close then looks like an unexpected engine death —
                // round-4 review).
                engineSessionGeneration = stamp.engineSessionGeneration
                liveEngineStarted = true
                clearWarmupTimeout()
                pendingEngine = null
                pendingStamp = null
                lastAppliedRevision = event.revision
                composingActive = false
                replaying = true
                listener(event)
                // The retried failed mode actually landed: recovery (the
                // fallback Direct's own READY never clears the state — it IS
                // the degradation; mode-fallback §2.2).
                if (degraded?.failedMode == event.stamp.mode) clearDegrade(notify = true)
                replayWarmupQueue()
            }
            Phase.ERROR -> {
                pendingLastRevision = event.revision
                listener(event)
                // the live engine is an unstarted interim Direct —
                // settle on a real Direct engine and replay the queue.
                // Same attribution as a running engine's ERROR (P2: a data
                // mismatch during warmup used to be logged as init failure).
                degradeToDirect(
                    event.stamp.mode,
                    degradeReasonFor(event.code) ?: DegradeReason.ENGINE_INIT_FAILED,
                )
            }
            Phase.CLOSED -> Unit
        }
    }

    /** Committed text is deleted with a REAL Backspace key
     * event. deleteSurroundingText rewrote the editor's text buffer without
     * the host ever noticing (xterm.js style terminals only listen for
     * keydown/input deltas), so the terminal never deleted - and no
     * IME-side probe can detect that. KEYCODE_DEL is honoured by both
     * worlds, so the cascade no longer calls the surrounding-text path at
     * all; [EditorPort.deleteSurroundingCodePoints] remains only as a
     * primitive for future explicit needs.
     * The selectedText pre-check is GONE - it is a
     * synchronous InputConnection call, and against the in-process settings
     * WebView (design §6.2) Chromium never answers, so every backspace
     * burned the framework's 2000ms watchdog before the key went out.
     * KEYCODE_DEL deletes a selection natively (device-verified: 5 chars
     * removed, caret converged), so the branch was pure cost. */
    private fun deleteOneEditorUnit(pairedDeleteStarted: ((Int, Int, Int, Int, PairedSymbol?) -> Unit)?) {
        // 联删进行中：迟到的退格裁决（宿主核对是异步的）不再单独删字，
        // 免得落进移光标/连删的窗口多删一个。
        if (pairedDelete != null) return
        val pair = pendingPairedSymbol
        // 用户报「删除没有成对删除」（2026-11-21）：删除路径此前没有诊断，
        // 现场只能靠猜。每次退格留一行（含无成对时的状态），pair/null 也
        // 是证据：成对记录是否还在、光标在不在中间、位置是否可信。
        diag(
            "pairDel pair=${pair != null} genOk=${pair != null && pair.editorGeneration == editorGeneration} " +
                "caret=$predictedSelectionStart/$predictedSelectionEnd known=$pairedSelectionKnown " +
                "marker=$insideDeletePredicted",
        )
        if (pairedDeleteStarted != null && pair != null && pair.editorGeneration == editorGeneration &&
            predictedSelectionStart == pair.center && predictedSelectionEnd == pair.center
        ) {
            clearPairedSymbol()
            // DEL 只删左边：先把光标移到右符号之后，等宿主确认真到了
            // 再连发两次（见 PairedDelete 注释），避免删到括号外的字。
            val end = pair.center + pair.close.length
            if (editor.moveCaret(end)) {
                expectCaret(end)
                pairedDeleteStarted(end, pair.center, pair.center - pair.open.length,
                    expectedSelections.size - 1, pair.parent)
                return
            }
            onUntrackedEditorMutation()
            editor.sendDeleteKey()
            return
        }
        // 光标在一对之内（左符号之后）：删的是对里的内容，位置要靠宿主
        // 回报重算，但成对记录保留——删回中间后，再退格才连右符号一起删
        // （用户要求 2026-11-20）。对内的普通 DEL 不登记预期。
        if (pair != null && pair.editorGeneration == editorGeneration &&
            predictedSelectionStart == predictedSelectionEnd &&
            predictedSelectionStart > pair.center
        ) {
            pairedSelectionKnown = false
            trustEpoch += 1
            // 标记只升不降：连打退格时前几次 DEL 的回声会晚于后面的
            // 按键到达，范围要覆盖所有在途删除，否则旧回声落在范围外
            // 把归属清掉（评审 P2）。
            insideDeletePredicted = maxOf(insideDeletePredicted, predictedSelectionStart)
            // 连续退格快于宿主回声时，下一次退格仍要按「对内」处理：
            // 乐观减一（普通字符一个 UTF-16 单位）；真删了代理对时宿主
            // 回声走外部分支校正，联删前还有宿主文本核对兜底（评审 P2）。
            predictedSelectionStart = (predictedSelectionStart - 1).coerceAtLeast(pair.center)
            predictedSelectionEnd = predictedSelectionStart
            sendSingleDelete()
            return
        }
        invalidateCaretTrust()
        sendSingleDelete()
    }

    private fun awaitPairedDelete(
        shiftTo: Int,
        center: Int,
        target: Int,
        marker: Int,
        parent: PairedSymbol?,
        after: () -> Unit,
    ) {
        // 宿主异步执行移位与 DEL 键。等位置回报再回放排队的字符；
        // 超时降级为单次退格（不会误删邻字），并结清本操作的预期。
        // 没有延时通道（生产恒有；测试/极简壳兜底）时同样降级单删。
        if (delayPoster == null) {
            truncateExpected(marker)
            onUntrackedEditorMutation()
            editor.sendDeleteKey()
            after()
            return
        }
        val cancel = delayPoster.invoke(150) {
            val wasWaitingShift = pairedDelete?.phase == 1
            if (wasWaitingShift) onUntrackedEditorMutation()
            truncateExpected(pairedDelete?.marker ?: marker)
            finishPairedDelete()
            // 移位没被确认：光标可能仍在中间，单次 DEL 只会删掉其中一个
            // 括号字符（两个位置都安全），不连发。
            if (wasWaitingShift) editor.sendDeleteKey()
        }
        pairedDelete = PairedDelete(1, shiftTo, center, target, marker, parent, cancel, after)
    }

    /** 把预期队列截回 marker：本操作没被宿主逐个确认的位置不再参与
     *  FIFO 排水（否则后续外部移位会被旧预期误吞）。 */
    private fun truncateExpected(marker: Int) {
        while (expectedSelections.size > marker) expectedSelections.removeLast()
    }

    private fun finishPairedDelete(restoreParent: Boolean = false) {
        val deletion = pairedDelete ?: return
        pairedDelete = null
        deletion.cancel()
        if (restoreParent) {
            // 内层整对删净：回到外层补全的归属（"" → 删内层 ' → 仍可联删）。
            // 期间若已经产生新的一对，不覆盖。
            val parent = deletion.parent
            if (parent != null && parent.editorGeneration == editorGeneration &&
                pendingPairedSymbol == null
            ) {
                pendingPairedSymbol = parent
            }
        }
        deletion.after()
    }

    private fun canReopen(record: LastWordCommit): Boolean =
        pendingEngine == null &&
            record.editorGeneration == editorGeneration &&
            record.engineSessionGeneration == engineSessionGeneration &&
            record.mode == mode &&
            record.mutationGeneration == editorMutationGeneration &&
            (mode == InputMode.FRENCH || mode == InputMode.RUSSIAN)

    /** Restore the original spelling and its candidates as one engine operation. */
    private fun reopenLastWord(record: LastWordCommit, onComplete: (() -> Unit)? = null): DispatchAck {
        invalidateWordUndo()
        if (!editor.reopenComposing(record.start, record.end, record.word)) {
            onUntrackedEditorMutation()
            editor.sendDeleteKey()
            onComplete?.invoke()
            return DispatchAck.Accepted
        }
        predictedSelectionStart = record.start + record.word.length
        predictedSelectionEnd = predictedSelectionStart
        expectedSelections.addLast(predictedSelectionStart to predictedSelectionEnd)
        // 输入框已恢复原词。只为完整拼写查一次候选，避免逐字回放导致文本和候选栏闪烁。
        composingActive = true
        composingRaw = record.word
        replaying = true
        return dispatchLive(EngineCommand.RestoreWord(record.word), onComplete ?: ::replayWarmupQueue)
    }

    private fun isWordPunctuation(scalar: Int): Boolean =
        scalar <= Char.MAX_VALUE.code && scalar.toChar() in ",.;:!?…)]}’'"

    /** Only a candidate pick owns an automatic space. Never infer ownership
     * from host text or remove an explicitly typed space. */
    private fun removeAutomaticSpaceBefore(text: String) {
        val record = lastWordCommit ?: return
        if (!record.automaticSpace || !canReopen(record) || composingActive ||
            predictedSelectionStart != record.end || predictedSelectionEnd != record.end) return
        if (text != "..." && (text.length != 1 || !isWordPunctuation(text[0].code))) return
        if (!editor.reopenComposing(record.start, record.end, record.word)) return
        editor.finishComposing()
        predictedSelectionStart = record.end - 1
        predictedSelectionEnd = predictedSelectionStart
        expectedSelections.addLast(predictedSelectionStart to predictedSelectionEnd)
    }

    private fun armWordUndo(commit: String, automaticSpace: Boolean) {
        if (mode != InputMode.FRENCH && mode != InputMode.RUSSIAN) {
            lastWordCommit = null
            return
        }
        if (!commit.endsWith(" ") || commit.length == 1 || predictedSelectionEnd < commit.length) {
            lastWordCommit = null
            return
        }
        lastWordCommit = LastWordCommit(
            word = commit.dropLast(1),
            editorGeneration = editorGeneration,
            engineSessionGeneration = engineSessionGeneration,
            mode = mode,
            mutationGeneration = editorMutationGeneration,
            start = predictedSelectionEnd - commit.length,
            end = predictedSelectionEnd,
            automaticSpace = automaticSpace,
        )
    }

    companion object {
        /** 成对符号目录：右半由左半唯一确定。设置页按中/英两组展示
         *  （分组见 [PAIRED_CN_OPEN]/[PAIRED_EN_OPEN]），用户勾选集以
         *  CSV 存 preference，键盘 JS 收到两组并集后按字符门闸。 */
        val PAIRED_SYMBOLS = mapOf(
            "(" to ")", "（" to "）", "[" to "]", "［" to "］",
            "{" to "}", "｛" to "｝", "《" to "》", "【" to "】",
            "「" to "」", "『" to "』", "“" to "”", "‘" to "’",
            "\"" to "\"", "'" to "'",
        )

        /** 设置页「中文符号（全角）」组，顺序即展示顺序。 */
        val PAIRED_CN_OPEN = listOf("（", "【", "［", "｛", "《", "「", "『", "“", "‘")

        /** 设置页「英文符号（半角）」组。 */
        val PAIRED_EN_OPEN = listOf("(", "[", "{", "\"", "'")

        /** 英文组缺省勾选：撇号默认不勾——英文单词里的 don't 会被补成
         *  don''t（评审产品风险），需要时用户自行勾选。 */
        val PAIRED_EN_OPEN_DEFAULT = listOf("(", "[", "{", "\"")

        private const val MAX_WARMUP_QUEUE = 256

        /** #85 IC 文本查询窗口的 UTF-16 单位上限（同步 binder，比旧版
         *  1000 小一档防阻塞）。 */
        internal const val SCAN_UNITS = 256

        /** xterm 类宿主（文本查询不回）DEL 键兜底的连发上限。 */
        internal const val KEY_BURST = 48
    }

    /** 上滑删除的快照（下滑恢复用）；单槽，下次删除覆盖。生命周期：
     *  仅在「删除完成 → 恢复」之间无编辑会话切换、无外部编辑、无
     *  自身输入、无过期校验失败时可用（codex 复审 P1 定案）。 */
    private var deletedBeforeCursor: String? = null

    /** 删除完成时的光标后尾部（与快照成对）：恢复前核对一致，暴露
     *  无选区回调的右侧宿主编辑。这是**有界检测**：只比对光标后前
     *  256 单位，更远的变更检测不到；null=宿主删除完成时不回尾部
     *  查询，核对跳过（仅剩前窗校验）——两种降级均既定行为。 */
    private var deletedTailBeforeCursor: EditorPort.TextWindow? = null
}
