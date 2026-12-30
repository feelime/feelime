package com.feelime.ime.engine

import android.content.Context
import com.feelime.ime.nativeengine.NativeSmoke
import java.io.File
import org.json.JSONObject

/**
 * Rime adapter for Chinese full pinyin and the natural-code double-pinyin
 * schema. Process-global librime state is serialized on [gate] so session
 * commands on the main thread never overlap a background Start.
 */
class RimeTextEngine(
    context: Context,
    private val schemaId: String,
    /** 分组键盘的点选别名前缀（v3=X、v1=vv、内置=null）。引擎回显的
     *  preedit 会带回这个前缀；它只服务于引擎消歧，任何对外文本（宿主
     *  编辑器镜像、回车提交、键盘显示）都必须先剥掉。 */
    private val pickPrefix: String? = null,
    private val readOnly: Boolean = false,
) : NativeTextEngine() {
    private val appContext = context.applicationContext
    private var session = 0L
    private var activeSchema = schemaId
    // Only confirmed user selections contribute to neighbor ranking. Keep the same
    // scheme keys, decay and cancellation rules as the built-in decoder.
    private var correctionHistory: SelectionHistory? = null
    private var correctionScheme: String? = null
    private var learningRevision = -1L
    private var learningCode = ""

    override fun prepareLearning(event: EngineEvent): (() -> Unit)? {
        if (event.revision != learningRevision) return null
        val text = event.state.commit ?: return null
        return correctionHistory?.prepare(learningCode, text)
    }

    private fun emitSelection(before: EngineState, result: EngineEvent, emit: (EngineEvent) -> Unit) {
        if (result.state.commit != null && correctionScheme != null &&
            com.feelime.ime.InputExperiencePrefs.enabled(appContext, "adjacentCorrection")) {
            learningRevision = result.revision
            learningCode = "$correctionScheme|${before.inputKeys}"
        }
        emit(result)
    }
    /** 本 session 所属引擎代数：reloadGlobal 换代后旧 handle 悬垂，
     *  closeNative 不得再拿它调 librime（地址可能被新 session 复用）。 */
    private var sessionEpoch = 0L
    // #72 只读候选通道：应用侧视图页。native 的 selector/页号不再被
    // 候选浏览移动（那是 nihlk 第 5 帧丢锚的根因——PAGE_DOWN 拖走高亮，
    // stable-seg hint 取到深页候选的残缺 spans）。任何键/编辑/选删/
    // Reset 后回到第 0 页重新读取。
    private var viewPage = 0
    private var lastState = EngineState("", "", emptyList(), false, false, null)
    // #103 v2 应用层编辑光标（raw 域）：-1=非中置态（引擎与正常输入无
    // 异），0..rawLen=中置位置（引擎 caret 恒在尾部——分段/候选按整串
    // 翻译；插入/退格经 rimeProcessAt 瞬间落位、执行完回尾）。
    private var displayCaret = -1
    private var rawLen = 0

    override fun schemaId(): String = schemaId

    override fun startNative() {
        // librime setup is process-global and must run exactly once: a second
        // rimeInitialize() in the same process deadlocks. Sessions per schema
        // are cheap; the user root is shared and rime namespaces per schema.
        android.util.Log.i("FeelimeEngine", "rime startNative schema=$schemaId")
        if (!readOnly && pickPrefix == null) {
            correctionScheme = when (schemaId) {
                FuzzyPinyin.STRICT_SCHEMA_ID, FuzzyPinyin.SCHEMA_ID -> "pinyin"
                DoublePinyinScheme.schemaId(appContext) -> schemaId
                else -> null
            }
            if (correctionScheme != null) correctionHistory = SelectionStore.open(appContext)
        }
        ensureGlobalInit(appContext)
        synchronized(gate) {
            android.util.Log.i("FeelimeEngine", "rime createSession $schemaId")
            sessionEpoch = engineEpoch
            activeSchema = if (readOnly) {
                ReadOnlyRimeSchema.install(File(appContext.filesDir, "rime-user/build"), schemaId) {
                    EngineDataStore.readyFile(appContext, "rime/$schemaId.schema.yaml")
                }
            } else schemaId
            session = NativeSmoke.rimeCreateSession(activeSchema)
            if (session == 0L) {
                // 诊断埋点（issue #12）：createSession 失败走异常前先落诊断。
                com.feelime.ime.Diagnostics.log(
                    "engine",
                    "rime sessionCreateFailed schema=$schemaId",
                )
                throw EngineFailure(EngineCode.ENGINE_INIT_FAILED)
            }
            android.util.Log.i("FeelimeEngine", "rime session ok $session")
        }
    }

    override fun handle(request: EngineRequest, emit: (EngineEvent) -> Unit): DispatchAck {
        if (readOnly && (request.command is EngineCommand.DeleteCandidate ||
            request.command is EngineCommand.DeleteHighlighted)) return DispatchAck.Rejected(EngineCode.NOT_DELETABLE)
        when (val command = request.command) {
            is EngineCommand.RestoreWord -> return DispatchAck.Rejected(EngineCode.INVALID_COMMAND)
            is EngineCommand.Key -> synchronized(gate) {
                // #12 复发取证：每键 librime 耗时曲线（主线程同步调用，
                // 慢=主线程阻塞=键盘无响应）。超 60ms 才打，正常零噪音。
                val t0 = android.os.SystemClock.elapsedRealtime()
                if (session == 0L) {
                    // 诊断埋点（issue #12）：死会话收键 = 收键无候选/
                    // composing 空的直接形态。rimeProcessKey(0,…) 不报错，
                    // 靠这条现形。
                    com.feelime.ime.Diagnostics.log(
                        "engine",
                        "rimeKeyOnDeadSession schema=$schemaId cmd=Key",
                    )
                }
                // consumed 透传（硬件键盘 #H）：librime 的 process_key 返回值
                // 之前被丢弃、stateEvent 恒报 consumed=true——调用方无从
                // 判断「引擎没接这个键」（空组合下的部分符号等）。透传真值，
                // JS/Native 侧可据「未处理且无状态变化」做防御分流。
                // #103 v2 中置插入：瞬间落位（BeginEditing+set(caret)）
                // → process → 回尾；displayCaret 随插入点右移一位。
                if (displayCaret in 0 until rawLen) {
                    val r = NativeSmoke.rimeProcessAt(
                        session, displayCaret, command.unicodeScalar, command.modifiers)
                    if (r >= 0) {
                        val consumed = (r shr 24) and 1
                        if (consumed == 1) displayCaret += 1
                        viewPage = 0
                        emit(stateEvent(consumed = true))
                    } else {
                        viewPage = 0
                        emit(stateEvent(consumed = false))
                    }
                } else {
                    val handled = NativeSmoke.rimeProcessKey(session, command.unicodeScalar, command.modifiers)
                    viewPage = 0
                    emit(stateEvent(consumed = handled))
                }
                val ms = android.os.SystemClock.elapsedRealtime() - t0
                if (ms > 60) com.feelime.ime.Diagnostics.log(
                    "engine", "rimeSlow op=Key ms=$ms raw=${lastState.composing.replace(" ", "").length}")
            }
            is EngineCommand.Space -> synchronized(gate) {
                val originalInput = lastState
                NativeSmoke.rimeProcessKey(session, SPACE, 0)
                val committed = commitHarvest()
                viewPage = 0
                val state = parseState()
                lastState = state
                if (committed == null && state.composing.isEmpty()) {
                    // Empty composition: librime has no binding for space at
                    // all (user report - nothing landed in Chinese
                    // modes). Emit an explicit space commit so a blank still
                    // types; with a live composition the harvest above is the
                    // regular "space confirms the top candidate" path.
                    emit(event(Phase.READY, state.copy(commit = " ")))
                } else {
                    emitSelection(originalInput, event(Phase.READY, if (committed != null) state.copy(commit = committed) else state), emit)
                }
            }
            is EngineCommand.MovePreeditCursor -> synchronized(gate) {
                // #103 v2：光标是应用层状态——引擎不动（caret 恒尾=整串
                // 分段/候选），本命令只推进 displayCaret（clamp 到 raw
                // 长度）并重推状态（preedit/候选不变，caret 双域随
                // displayCaret 换算）。滑到尾=非中置（displayCaret>=rawLen
                // 归 -1，与正常输入态完全一致）。
                // viewPage 归零：编辑视图操作与键入同款语义（Key 分支恒
                // 归 0）。不归零时 JS 候选预取（pageNext）在光标移动后把
                // viewPage 推到深页，候选栏显示成整串候选的第 N 页。
                viewPage = 0
                val base = if (displayCaret >= 0) displayCaret else rawLen
                val target = (base + command.steps).coerceIn(0, rawLen)
                displayCaret = if (target >= rawLen) -1 else target
                lastState = parseState()
                emit(event(Phase.READY, lastState))
            }
            is EngineCommand.EnterRaw -> synchronized(gate) {
                viewPage = 0
                // 提交前先记下组合串：回车吃掉的原始输入+标记就是
                // harvested 的内容，提交后 state 已空、无从比对。
                val before = lastState
                NativeSmoke.rimeProcessKey(session, ENTER, 0)
                val harvested = commitHarvest()
                val state = parseState()
                if (harvested == null) {
                    if (state.composing.isNotEmpty()) {
                        // The pruned data ships no Return key binding: clear the
                        // composition and commit the raw preedit ourselves so
                        // "Enter commits the raw string" still holds.
                        NativeSmoke.rimeProcessKey(session, ESCAPE, 0)
                        lastState = parseState()
                        emit(
                            event(
                                Phase.READY,
                                lastState.copy(commit = state.displayComposing),
                            ),
                        )
                        return@synchronized
                    }
                }
                // 回车可能提交「原始组合串」也可能提交高亮候选。只有前者
                // 需要剥点选标记；候选文本（如英文 Xbox）原样落屏。
                val committed = harvested?.let { text ->
                    val rawCommit = text == before.inputKeys ||
                        text.replace(" ", "") == before.composing.replace(" ", "")
                    if (rawCommit) displayText(text) else text
                }
                lastState = state
                emit(event(Phase.READY, if (committed != null) state.copy(commit = committed) else state))
            }
            is EngineCommand.Backspace -> synchronized(gate) {
                val t0 = android.os.SystemClock.elapsedRealtime()
                val hadComposing = lastState.composing.isNotEmpty()
                // #103 v2 中置删除：瞬间落位（BeginEditing+set(caret)）
                // → BACKSPACE → 回尾，一次只删光标左侧一个输入码；串首
                // （displayCaret==0）无码可删=引擎空操作（不穿透宿主）。
                // 非中置走原尾部路径——两条互斥，不得叠加（双删 bug）。
                if (displayCaret in 0 until rawLen) {
                    NativeSmoke.rimeProcessAt(session, displayCaret, BACKSPACE, 0)
                    if (displayCaret > 0) displayCaret -= 1
                } else {
                    NativeSmoke.rimeProcessKey(session, BACKSPACE, 0)
                }
                val committed = commitHarvest()
                viewPage = 0
                val state = parseState()
                lastState = state
                if (!hadComposing && state.composing.isEmpty() && committed == null) {
                    // Nothing in the engine to delete: fall through to the
                    // editor deletion cascade (design section 5.4).
                    emit(event(Phase.READY, state, consumed = false, code = EngineCode.EMPTY_COMPOSING))
                } else {
                    emit(event(Phase.READY, if (committed != null) state.copy(commit = committed) else state))
                }
                val ms = android.os.SystemClock.elapsedRealtime() - t0
                if (ms > 60) com.feelime.ime.Diagnostics.log(
                    "engine", "rimeSlow op=Backspace ms=$ms raw=${lastState.composing.replace(" ", "").length}")
            }
            is EngineCommand.Choose -> synchronized(gate) {
                val originalInput = lastState
                // No hard expectedRevision gate here. The strip keeps
                // ids from every page of the CURRENT composition and may be
                // auto-fetching the next page when the user taps; a page flip
                // in flight bumps the revision and used to reject a perfectly
                // valid tap. The id's lifecycle is already composition-bound:
                // shownCandidates is cleared whenever the preedit changes, so
                // a stale id from another composition misses the map anyway.
                val target = shownCandidates[command.candidateId]
                    ?: return staleRevision()
                // 上游 delete/select 对无效下标防御不完整：先只读回验该
                // 候选仍在原绝对下标上（菜单一经变动即拒绝，防错选）。
                if (!candidateStillAt(command.candidateId)) {
                    lastState = parseState()
                    emit(event(Phase.READY, lastState))
                    return staleRevision()
                }
                if (!NativeSmoke.rimeSelectCandidateAbsolute(session, target)) {
                    lastState = parseState()
                    emit(event(Phase.READY, lastState))
                    return staleRevision()
                }
                viewPage = 0
                // Continuous word-building: confirming
                // part of the input keeps the rest composing (preedit "你hk"),
                // so the user picks the next syllable's candidate. Only flush
                // Enter when the composition is fully consumed - sending it
                // mid-composition commits the confirmed part together with
                // the remaining raw letters in one go.
                var committed = commitHarvest()
                var state = parseState()
                if (committed == null && state.composing.isEmpty()) {
                    // Engines without auto-commit on the final selection need
                    // the explicit confirm key.
                    NativeSmoke.rimeProcessKey(session, ENTER, 0)
                    committed = commitHarvest()
                    state = parseState()
                }
                // parseState() already refreshed `page` from librime (the
                // authoritative source); overriding it here desyncs the next
                // paging boundary check.
                lastState = state
                emitSelection(originalInput, event(Phase.READY, if (committed != null) state.copy(commit = committed) else state), emit)
            }
            is EngineCommand.PageNext -> {
                // a stale paging request must never move the page.
                if (command.expectedRevision != currentRevision()) return staleRevision()
                pageCommand(1, emit)
            }
            is EngineCommand.PagePrevious -> {
                if (command.expectedRevision != currentRevision()) return staleRevision()
                pageCommand(-1, emit)
            }
            is EngineCommand.DeleteHighlighted -> synchronized(gate) {
                // Librime 删自造词走桌面同款通道 —— Shift+Delete
                // 在 express_editor 的 ShiftAsControl fallback 下命中
                // Editor::DeleteCandidate（editor.cc 绑定 Ctrl+Delete）。删除
                // 只作用于 userdb 里的自造词；固定词库词与不可删候选是引擎内
                // 静默 no-op，进程键的返回值只表示"键被消费"，删没删成由 JS
                // 对比删前后候选池判定。
                // 只读通道下 selector 高亮恒在第 0 位（浏览不再挪动它），
                // 「当前高亮」即池首——按绝对下标 0 直接删，不再 seek。
                NativeSmoke.rimeDeleteCandidateAbsolute(session, 0)
                val committed = commitHarvest()
                viewPage = 0
                val state = parseState()
                lastState = state
                emit(event(Phase.READY, if (committed != null) state.copy(commit = committed) else state))
            }
            is EngineCommand.DeleteCandidate -> synchronized(gate) {
                // Delete ANY candidate. Same Shift+Delete channel
                // as DeleteHighlighted, but the highlight must land on the
                // target first: seek to the candidate's page (the Choose
                // loop; highlight sits on the page head after a page flip),
                // then tap Down (librime selector: XK_Down = NextCandidate,
                // selector.cc:36) index times, then delete.
                val target = shownCandidates[command.candidateId]
                    ?: return staleRevision()
                if (!candidateStillAt(command.candidateId)) {
                    lastState = parseState()
                    emit(event(Phase.READY, lastState))
                    return staleRevision()
                }
                shownTexts[command.candidateId]?.let { word ->
                    correctionHistory?.remove("$correctionScheme|${lastState.inputKeys}", word)
                }
                NativeSmoke.rimeDeleteCandidateAbsolute(session, target)
                val committed = commitHarvest()
                viewPage = 0
                val state = parseState()
                lastState = state
                emit(event(Phase.READY, if (committed != null) state.copy(commit = committed) else state))
            }
            is EngineCommand.Reset -> synchronized(gate) {
                NativeSmoke.rimeDestroySession(session)
                session = NativeSmoke.rimeCreateSession(activeSchema)
                if (session == 0L) {
                    // 与 Start 同口径：建句柄失败必须走 ERROR → degrade，
                    // 否则 stateEvent 会对着死句柄发 READY，键面长期停在
                    // 「外挂 schema 已就绪」而实际没有任何会话。
                    com.feelime.ime.Diagnostics.log(
                        "engine",
                        "rime resetSessionFailed schema=$schemaId",
                    )
                    throw EngineFailure(EngineCode.ENGINE_INIT_FAILED)
                }
                viewPage = 0
                emit(stateEvent())
            }
            EngineCommand.Close -> close(emit)
            EngineCommand.Start -> return DispatchAck.Rejected(EngineCode.STALE_STAMP)
        }
        return DispatchAck.Accepted
    }

    private fun pageCommand(direction: Int, emit: (EngineEvent) -> Unit) = synchronized(gate) {
        // #72 只读翻页：直接读目标视图页，不发 PAGE_DOWN/PAGE_UP——
        // 键控翻页会挪 selector 高亮（候选预加载每帧翻页 = 高亮被拖到
        // 深页 = stable-seg hint 取到残缺 spans = nihlk 第 5 帧病态）。
        val target = viewPage + direction
        if (target < 0) {
            emit(event(Phase.READY, lastState, consumed = false, code = EngineCode.PAGE_BOUNDARY))
            return@synchronized
        }
        val json = JSONObject(NativeSmoke.rimeContextAtPage(session, target, displayCaret))
        if (json.optInt("code", -1) != 0) {
            // 越界/空页：保留当前视图页，如实上报边界。
            emit(event(Phase.READY, lastState, consumed = false, code = EngineCode.PAGE_BOUNDARY))
            return@synchronized
        }
        viewPage = target
        val next = parseState(json)
        lastState = next
        emit(event(Phase.READY, lastState))
        Unit
    }

    /**
     * Every candidate the UI has shown for the current composition,
     * id -> absolute index (candidate_list 平铺序号) + id -> text（选/删前
     * 只读回验用）。Cleared whenever the preedit changes so a stale id can
     * never address the wrong composition; the expectedRevision guard on
     * Choose covers the rest.
     */
    private val shownCandidates = HashMap<String, Int>()
    private val shownTexts = HashMap<String, String>()
    private var lastPageSize = 5
    private var shownPreedit: String? = null

    /** 选/删前回验：该 id 的候选文本仍在其记录的绝对下标上。 */
    private fun candidateStillAt(candidateId: String): Boolean {
        val absolute = shownCandidates[candidateId] ?: return false
        val text = shownTexts[candidateId] ?: return false
        if (lastPageSize <= 0) return false
        val json = JSONObject(NativeSmoke.rimeContextAtPage(session, absolute / lastPageSize, displayCaret))
        if (json.optInt("code", -1) != 0) return false
        val lines = json.optString("candidates").split("\n")
        val slot = absolute % lastPageSize
        return slot < lines.size && lines[slot] == text
    }

    private fun stateEvent(consumed: Boolean = true): EngineEvent {
        val committed = commitHarvest()
        val state = parseState()
        lastState = state
        return event(Phase.READY, if (committed != null) state.copy(commit = committed) else state, consumed = consumed)
    }

    private fun commitHarvest(): String? {
        val committed = NativeSmoke.rimeCommit(session)
        return committed.takeIf { it.isNotEmpty() }
    }

    /** 去掉点选别名前缀：X 只出现在别名段首（后接小写字母/ü）；
     *  v1 的 vv 只在段首（空格/撇号后）成立。宿主组合镜像、回车提交
     *  与键盘显示共用这一口径，用户永远看不到内部标记。 */
    private fun displayText(text: String): String {
        val prefix = pickPrefix ?: return text
        if (prefix.isEmpty() || !text.contains(prefix)) return text
        if (prefix.length == 1) {
            val marker = prefix[0]
            val out = StringBuilder(text.length)
            for (i in text.indices) {
                val ch = text[i]
                val next = text.getOrNull(i + 1)
                if (ch == marker &&
                    (next != null && (next in 'a'..'z' || next == 'ü'))
                ) continue
                out.append(ch)
            }
            return out.toString()
        }
        val out = StringBuilder(text.length)
        var atStart = true
        var i = 0
        while (i < text.length) {
            if (atStart && text.startsWith(prefix, i) &&
                i + prefix.length < text.length &&
                text[i + prefix.length] in 'a'..'z'
            ) {
                i += prefix.length
                atStart = false
                continue
            }
            val ch = text[i]
            out.append(ch)
            atStart = ch == ' ' || ch == '\'' || ch == '’'
            i += 1
        }
        return out.toString()
    }

    private fun parseState(page: JSONObject? = null): EngineState {
        // 只读通道：按应用视图页读取（键后恒为第 0 页，翻页只动 viewPage）。
        var json = page ?: JSONObject(NativeSmoke.rimeContextAtPage(session, viewPage, displayCaret))
        if (json.optInt("code", -1) != 0) {
            // 越界视图页（新组合重置了菜单）：回读第 0 页自愈。分页失败
            // 绝不能被解释成组合结束（codex 四轮 P1）。
            viewPage = 0
            json = JSONObject(NativeSmoke.rimeContextAtPage(session, 0, displayCaret))
            if (json.optInt("code", -1) != 0) {
                return EngineState("", "", emptyList(), false, false, null)
            }
        }
        val viewPageNo = json.optInt("pageNo", viewPage).coerceAtLeast(0)
        val pageSize = json.optInt("pageSize", 0)
        if (pageSize > 0) lastPageSize = pageSize
        val isLastPage = json.optInt("isLastPage", 1) != 0
        val preedit = json.optString("preedit")
        val inputKeys = json.optString("inputKeys", "")
        rawLen = inputKeys.length
        // 组合结束：中置态作废（下一次组合从正常尾部输入态开始）。
        if (preedit.isEmpty()) displayCaret = -1
        if (preedit != shownPreedit) {
            shownCandidates.clear()
            shownTexts.clear()
            shownPreedit = preedit
        }
        val candidates = json.optString("candidates").lineSequence()
            .mapIndexed { index, value ->
                // null 文本占位（bridge 保留下标对齐）在 Kotlin 侧跳过渲染，
                // 但绝对下标仍按行号推进——寻址不漂移。
                val absolute = viewPageNo * lastPageSize + index
                val id = stableCandidateId(engineName, viewPageNo, index, value)
                if (value.isNotEmpty()) {
                    shownCandidates[id] = absolute
                    shownTexts[id] = value
                }
                Candidate(id, value)
            }
            .filter { it.text.isNotEmpty() }
            .toList()
        return EngineState(
            composing = preedit,
            rawInput = preedit,
            candidates = candidates,
            hasPreviousPage = viewPage > 0,
            hasNextPage = candidates.isNotEmpty() && !isLastPage,
            // #103 v2 双域：非中置态恒 -1（JS 不渲染插入符）；中置时
            // inputCaret=displayCaret、preeditCaret=native GetPreedit
            // 换算的 UTF-16 显示位置（分段/候选=整串语义）。
            // preeditCaret 直传 displayCaret（raw 域）：JS 的插入符渲染
            // 挂在 lastRawInput（raw 域文本）上，同域对齐。native
            // GetPreedit 的显示域换算（分段边界投影）不再使用——中置在
            // 分段中间（如 nihao 的 4）时光标会兜底到串尾，renderPreeditCaret
            // 的 c>=text.length 守卫直接不渲染（AVD 定罪）。
            inputCaret = if (displayCaret in 0 until rawLen) displayCaret else -1,
            preeditCaret = if (displayCaret in 0 until rawLen) displayCaret else -1,
            inputKeys = inputKeys,
            displayComposing = displayText(preedit),
        )
    }

    override fun closeNative() {
        synchronized(gate) {
            if (session != 0L && sessionEpoch == engineEpoch) {
                NativeSmoke.rimeDestroySession(session)
            }
            session = 0
        }
    }

    private val engineName get() = "rime"

    companion object {
        private const val SPACE = 0x20
        private const val ENTER = 0xff0d
        private const val BACKSPACE = 0xff08
        private const val ESCAPE = 0xff1b
        private val gate = Any()
        @Volatile private var globallyInitialized = false
        /** 引擎代数：reloadGlobal 递增，标记所有现存 session handle 失效。 */
        @Volatile private var engineEpoch = 0L

        fun ensureGlobalInit(context: Context) = synchronized(gate) {
            if (globallyInitialized) return
            android.util.Log.i("FeelimeEngine", "rime global init: verifyGroup")
            val dataRoot = EngineDataStore.verifyGroup(context, "rime")
                ?: throw EngineFailure(
                    if (EngineDataStore.mismatched()) EngineCode.ENGINE_DATA_MISMATCH
                    else EngineCode.ENGINE_INIT_FAILED,
                )
            val user = File(context.filesDir, "rime-user").apply { mkdirs() }
            // staging = <user>/build：librime 对显式 staging_dir 不追加
            // build/（直接用），maintenance 产物与运行时的 staging 优先解析
            // 共用这一个目录（issue #23 设备端编译的落点契约）。
            val staging = File(user, "build").apply { mkdirs() }
            android.util.Log.i("FeelimeEngine", "rime global init: rimeInitialize shared=${dataRoot} user=${user.path} staging=${staging.path}")
            val startedAt = android.os.SystemClock.elapsedRealtime()
            if (!NativeSmoke.rimeInitialize(File(dataRoot, "rime").path, user.path, staging.path)) {
                throw EngineFailure(EngineCode.ENGINE_INIT_FAILED)
            }
            android.util.Log.i("FeelimeEngine", "rime global init done in ${android.os.SystemClock.elapsedRealtime() - startedAt}ms")
            globallyInitialized = true
        }

        /** custom_phrase 词表变更后整引擎重载。stabledb（custom_phrase
         * 通道）只在引擎生命周期加载一次：session 级重建不重读文件
         * （AVD 实测切 schema 仍出旧词），必须 finalize+init 才重开词
         * 表。调用后引擎实例持有的旧 session handle 全部悬垂——
         * librime 按句柄查表查不到只返回失败，配合调用方紧随其后的
         * recreateEngineSession 重建即恢复。仅在设置页改词时调用
         * （无活动组合的时机）。 */
        fun reloadGlobal(context: Context, forMaintenance: Boolean = false) = synchronized(gate) {
            if (!globallyInitialized) return
            android.util.Log.i("FeelimeEngine", "rime reload: finalize")
            NativeSmoke.rimeFinalize()
            globallyInitialized = false
            engineEpoch += 1
            // Reopening a dormant engine after a source removal wastes work.
            // The maintenance worker explicitly requests initialization.
            if (forMaintenance || PinyinBackend.current(context) == "rime") {
                ensureGlobalInit(context)
            }
        }
    }
}
