package com.feelime.ime

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.provider.Settings
import android.content.pm.PackageManager
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import com.feelime.ime.engine.DirectTextEngine
import com.feelime.ime.engine.InputConnectionEditorPort
import com.feelime.ime.engine.InputMode
import com.feelime.ime.engine.TextInputCoordinator
import com.feelime.ime.update.BridgeContract
import com.feelime.ime.update.KeyboardUpdateCenter
import java.security.SecureRandom
import java.util.ArrayDeque
import org.json.JSONArray
import org.json.JSONObject

class FeelimeService : InputMethodService(), AsrEngine.Listener, InkEngineListener {
    private val main = Handler(Looper.getMainLooper())
    private val background = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** getExtractedText is a synchronous editor RPC. Keep it off the IME
     * main thread; one scrub call handles its whole bounded delta. */
    private val cursorQueryExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private lateinit var engine: AsrEngine
    /** 语音就绪震动（公众号 NULL）已消费过的真加载时间戳：与
     *  AsrEngine.lastHardLoadAtMs 比对，每次真加载至多震一次。 */
    private val lastVoiceReadyHapticLoadMs = java.util.concurrent.atomic.AtomicLong(0L)
    /** 手写识别（design/handwriting.md）：独立于 EngineCoordinator，见 §5.1。 */
    private var handwritingEngine: InkEngine? = null
    private lateinit var editorPort: InputConnectionEditorPort
    private lateinit var coordinator: TextInputCoordinator
    private lateinit var clipboardStore: com.feelime.ime.panel.ClipboardStore
    private lateinit var favoritesStore: com.feelime.ime.panel.FavoritesStore
    private val favoritesListener: () -> Unit = { main.post { pushFavorites() } }
    private var associationGeneration = 0L
    private var associationContextGeneration = 0L
    private var cancelAssociation: (() -> Unit)? = null
    private var keyboardView: WebView? = null
    private val rendererRecovery = RendererRecoveryPolicy()
    /** 按键音（issue #5 问题 2）合成器：实例化开销高，懒加载复用，
     *  onDestroy 释放。 */
    private var keyTone: ToneGenerator? = null
    /** keyTone 构造时的音量档（#39-14：变了要重建实例）。 */
    private var keyToneVolume: Int = -1

    // #30-2 自定义按键音效：SoundPool 预载状态（keySoundStamp=文件
    //  mtime，文件被换时重载；load 是异步的，keySoundLoaded 由回调置位）。
    private var keySoundPool: android.media.SoundPool? = null
    private var keySoundId: Int = 0
    private var keySoundStamp: Long = 0
    private var keySoundLoaded: Boolean = false
    /** Host of [keyboardView]; re-measured when keyboard-side prefs change
     *  while the keyboard is already visible (bottom pad, mode-fallback §3). */
    private var inputViewHost: FixedHeightInputView? = null
    /** Bumped by keyboard-pref changes; the next show re-measures (a
     *  requestLayout issued while the input view is hidden has no effect —
     *  the height stale-read until this epoch check fires on show). */
    private var keyboardPrefsEpoch = 0
    private var appliedKeyboardPrefsEpoch = 0
    /** 最近一次 hello 下发的键盘 id（用于会话异步换代后补推键面）。 */
    private var lastHelloKeyboardId: String? = null

    /** 上次已应用的键盘配置（有效键盘 id / 外挂包版本 / 双拼方案）。
     *  比较基准是「上次看到的偏好」，不是会话实际 schema：拿 schema 比
     *  期望值会让无关偏好广播反复重建会话（进行中的拼音被提交成原串）。 */
    private var appliedKeyboardId: String = ""
    private var appliedAddonVersion: Int = -1
    private var appliedAddonContent: String = ""
    private var appliedDpScheme: String = ""

    /** 物理键盘接管或自定义基底时，外挂键盘让位到同模式的内置键盘；
     *  选择偏好本身保留，拔掉/换回内置后自动恢复。 */
    private fun effectiveKeyboardId(): String {
        val id = readCurrentKeyboardId(this)
        if (com.feelime.ime.engine.KeyboardCatalog.addonId(id) == null) return id
        val descriptor = com.feelime.ime.engine.KeyboardCatalog.find(this, id)
            // 包被删除/备份恢复缺包：用已存模式的内置键盘，别让会话
            // 拿着不存在的 addon id 反复 NOT_INSTALLED 后掉进英文。
            ?: return runCatching {
                com.feelime.ime.engine.InputMode.valueOf(
                    getSharedPreferences(
                        com.feelime.ime.engine.DoublePinyinScheme.PREF_FILE, MODE_PRIVATE,
                    ).getString("selected_input_mode", null) ?: "",
                ).wireName
            }.getOrDefault(com.feelime.ime.engine.InputMode.DIRECT.wireName)
        if (descriptor.unavailable != null) return descriptor.inputMode.wireName
        return id
    }

    private fun addonVersionOf(id: String): Int {
        val addonId = com.feelime.ime.engine.KeyboardCatalog.addonId(id) ?: return -1
        return com.feelime.ime.engine.KeyboardAddonStore.find(this, addonId)?.versionCode ?: -1
    }

    private fun addonContentOf(id: String): String {
        val addonId = com.feelime.ime.engine.KeyboardCatalog.addonId(id) ?: return ""
        val addon = com.feelime.ime.engine.KeyboardAddonStore.find(this, addonId) ?: return ""
        return addon.contentSha.ifEmpty { "${addon.versionCode}" }
    }

    /** 清掉已落盘的错类型字符串偏好（坏备份导入/旧版本）。运行时读取
     *  都已容错，但坏值继续存在会污染导出，让同一份备份再导入被拒。 */
    private fun scrubTypedPrefs() {
        val engine = getSharedPreferences(
            com.feelime.ime.engine.DoublePinyinScheme.PREF_FILE, MODE_PRIVATE)
        val kb = getSharedPreferences(KEYBOARD_PREFS_FILE, MODE_PRIVATE)
        listOf(
            engine to listOf("dp_scheme", "selected_input_mode"),
        ).forEach { (prefs, keys) ->
            val bad = keys.filter { key ->
                prefs.contains(key) &&
                    runCatching { prefs.getString(key, null) }.isFailure
            }
            if (bad.isNotEmpty()) {
                val editor = prefs.edit()
                bad.forEach { editor.remove(it) }
                editor.apply()
            }
        }
        // 旧 26/14 开关已退役：按用户决定直接忽略（不迁移、不保留行为），
        // 旧备份恢复带来的值也在启动时清掉，避免死键继续污染导出。
        kb.edit().remove("kb_layout").remove("dp_layout").apply()
    }

    /** 把当前偏好记为「已应用」。任何自己直接重建会话的入口（双拼方案
     *  广播、基底换装、短语重载）都必须调一次：否则下一次无关广播会
     *  把这次已完成的切换当成新的变化，再重建一遍（组合中的原串会被
     *  提交）。 */
    private fun noteAppliedConfig() {
        appliedKeyboardId = effectiveKeyboardId()
        appliedAddonVersion = addonVersionOf(appliedKeyboardId)
        appliedAddonContent = addonContentOf(appliedKeyboardId)
        appliedDpScheme = com.feelime.ime.engine.DoublePinyinScheme.resolve(this)
    }

    /** 重读生效键位配置；返回当前模式是否需要按新配置重建会话。
     *  双拼方案只影响双拼会话：只恢复 dp_scheme 时，全拼会话不重建
     *  （重建会把预热中的原串当成用户确认提交）。 */
    private fun refreshSessionConfig(): Boolean {
        val id = effectiveKeyboardId()
        val version = addonVersionOf(id)
        val content = addonContentOf(id)
        val dp = com.feelime.ime.engine.DoublePinyinScheme.resolve(this)
        val mode = coordinator.currentMode
        val dpMatters = mode == com.feelime.ime.engine.InputMode.DOUBLE_PINYIN
        // contentSha 覆盖「同 versionCode 重装但内容变了」：只比版本号
        // 会留下新键面配旧引擎的会话。
        val changed = id != appliedKeyboardId ||
            version != appliedAddonVersion ||
            content != appliedAddonContent ||
            (dpMatters && dp != appliedDpScheme)
        appliedKeyboardId = id
        appliedAddonVersion = version
        appliedAddonContent = content
        appliedDpScheme = dp
        return changed
    }

    /** 按已生效的键盘配置重建会话（键面与 schema 同源）。 */
    private fun rebuildSessionForConfig() {
        val mode = coordinator.currentMode
        if (mode != com.feelime.ime.engine.InputMode.PINYIN &&
            mode != com.feelime.ime.engine.InputMode.DOUBLE_PINYIN
        ) {
            return
        }
        coordinator.setCurrentKeyboardId(effectiveKeyboardId())
        coordinator.recreateEngineSession { }
    }
    private var assetStore: KeyboardAssetStore? = null
    private var state = VoiceState.IDLE
    private var acceptAsrResults = false
    private var composing = false
    private var level = 0f
    private var currentPartial = ""
    /** One composing span owns the complete voice session. Keeping endpoint
     * segments here makes cancellation able to remove the whole recording. */
    private data class VoiceSession(
        val editorGeneration: Long,
        /** Null means the host reported a non-empty selection but did not
         * expose its text. In that case voice text stays buffered until the
         * user normally stops, so cancellation cannot erase unknown text. */
        val originalSelection: String?,
        val streamToEditor: Boolean,
        var finalizedText: String = "",
        var text: String = "",
        var composingApplied: Boolean = false,
        var cancelled: Boolean = false,
    )
    private var voiceSession: VoiceSession? = null
    private var voiceStartPending = false
    private var voiceCancelRequested = false
    private var voiceStartEditorGeneration = -1L
    private var voiceRequestId = 0L
    private var voiceStartRequestId = 0L
    private var inputConnectionGeneration = 0L
    private var allowPersonalization = false

    private fun allowsPersonalization(info: EditorInfo?) =
        com.feelime.ime.engine.InputSensitivity.allowsPersonalization(info?.inputType, info?.imeOptions)

    private val clipboardTypewriter: ClipboardTypewriter by lazy {
        ClipboardTypewriter(
            schedule = { delayMs, action ->
                main.postDelayed(action, delayMs)
                ClipboardTypewriter.Cancellable { main.removeCallbacks(action) }
            },
            currentGeneration = { inputConnectionGeneration },
            isViewShown = { isInputViewShown && !panelInputActive },
            onPrepare = {
                coordinator.pasteExternal("", countStats = false)
                currentInputConnection?.finishComposingText()
            },
            commitGrapheme = { grapheme ->
                val ic = currentInputConnection ?: return@ClipboardTypewriter false
                ic.commitText(grapheme, 1)
            },
            onStateChanged = { state -> pushTypewriterState(state) },
        )
    }

    private fun pushTypewriterState(state: ClipboardTypewriter.State) {
        if (!pageReady) return
        val payload = JSONObject()
            .put("active", state.active)
            .put("committed", state.committed)
            .put("total", state.total)
            .put("reason", state.reason)
        evaluate("window.Feelime && window.Feelime.onTypewriteState && window.Feelime.onTypewriteState($payload)")
    }

    private fun stopTypewriterForUserAction() {
        if (clipboardTypewriter.isActive) clipboardTypewriter.stop("user_input")
    }
    // ---- #H 硬件键盘状态（design hardware-keyboard.md §2-§5）----
    /** 输入会话身份（onStartInput/onFinishInput 递增——独立于
     *  inputConnectionGeneration，后者在 onFinishInputView 也递增且被
     *  退格手势/语音等既有使用方依赖，不能改语义）。hw 桥终检用。 */
    @Volatile private var hwInputGeneration = 0L
    /** 按压归属表：deviceId:keyCode:downTime → 首次 DOWN 的决策类别
     *  （null=放行；'char'/'space'/'enter'/'backspace'=认领转发；
     *  'toggle'=快捷键；'consumed'=纯消费（快捷键 repeat/缓存））。
     *  repeat 与 UP 延续首次类别——Ctrl 松开后 Space 继续按住不吐字、
     *  ready 翻转不中途换语义（codex 代码评审 P1-2）。 */
    private val hwKeyOwnership = HashMap<String, String?>()
    /** 按设备 pressed 键集合（Shift 单按检测：武装时集合必须为空）。 */
    private val hwPressedKeys = HashMap<Int, MutableSet<Int>>()
    /** Shift 单按武装（deviceId+downTime 绑定，600ms 窗）。 */
    private var hwShiftArmed: Triple<Int, Long, Long>? = null
    /** 切换在途（design §3）：quickPairToggle 发出后置位，state listener
     *  看到 mode 变化（相对 toggle 前的 modeAtArm）即完成并重路由缓存；
     *  strictReady 拒绝等无 mode 事件路径靠 200ms 超时收尾。 */
    private var hwPendingSwitch: HwPendingSwitch? = null
    private var hwSwitchEpoch = 0L
    private val hwMain = android.os.Handler(android.os.Looper.getMainLooper())

    private class HwPendingSwitch(
        val epoch: Long,
        val modeAtArm: String,
        val armedAt: Long,
        val cached: MutableList<Pair<String, Int>> = ArrayList(), // kind to ('char' codepoint / 控制键 0 / 'toggle' 0)
    )
    private var cursorQueryGeneration = 0L
    private val pendingCursorDeltas = ArrayDeque<Int>()
    private var cursorQueryActive = false
    private var cursorQueryRequest = 0L
    private val cursorSnapshotSupport = CursorSnapshotSupport()
    private val expectedCursorSelections = ArrayDeque<Pair<Int, Int>>()
    // ===== #34 删除键手势会话（跟手删的字符恢复缓冲）=====
    // 键盘 JS 读不到编辑器文本，恢复内容只能 native 记账：begin 时后台
    // 读一次光标前文本（+选区探测）作基线，其后每删一个单位从基线尾部
    // 按 code point 弹出入栈，restoreOne 弹栈顶 commitText 回去。读编辑
    // 器文本必须离开主线程——进程内 WebView 宿主对同步读不应答，会烧
    // 框架 2s watchdog（deleteOneEditorUnit 注释记录的既有教训），故复用
    // cursorQueryExecutor。
    //
    // 线程模型（codex 评审 P1-1/P1-2 收口）：桥线程（回执需要同步校验，
    // 与 guardedStore 同款）与主线程（executor 结果 main.post 回来结算）
    // 都会触碰这些字段，全部经 backspaceGestureLock 串行。基线未结算前
    // 到达的删除【延迟执行】（queued），结算时先按真实快照补账再冲账
    // 执行——快照是删除前的文本，账实一致；有选区/读取失败则整会话禁
    // 恢复（DEL 对选区整段删，按 code point 的账对不上）。会话绑定
    // inputConnectionGeneration，编辑器切换即作废（延迟删除丢弃，不进
    // 新输入框）。
    private val backspaceGestureLock = Any()
    private var backspaceGestureSession = 0
    private var backspaceGestureEditorGeneration = 0L
    /** null=基线未结算；""=读到文本头/读取失败/存在选区（恢复通道空转）。 */
    private var backspaceGestureBaseline: String? = null
    /** 基线结算前到达的删除意图数（结算时补账）。 */
    private var backspaceGesturePending = 0
    /** 基线结算前延迟执行的 DEL 数（结算/会话结束冲账执行；作废时丢弃）。 */
    private var backspaceGestureQueued = 0
    private val backspaceGestureStack = ArrayDeque<String>()

    /** 会话开始：翻代清账 + 后台读基线（文本与选区一批读）。 */
    private fun beginBackspaceGestureSession() {
        var session = 0
        synchronized(backspaceGestureLock) {
            backspaceGestureSession += 1
            backspaceGestureEditorGeneration = inputConnectionGeneration
            backspaceGestureBaseline = null
            backspaceGesturePending = 0
            backspaceGestureQueued = 0
            backspaceGestureStack.clear()
            // 会话号锁内取（codex 三轮 P1）：锁外读会在生命周期作废与
            // 下一个 begin 之间拿到错配编号，迟到快照骗过 settle 校验。
            session = backspaceGestureSession
        }
        // 基线读不回来（进程内 WebView 宿主对同步读不应答、慢宿主）时
        // 延迟删除不能一直被扣着——超时兜底按「无账」结算并冲账，删除
        // 语义永远先于记账语义（真机复测：无兜底时首删可整笔丢失）。
        main.postDelayed({
            settleBackspaceGestureBaseline(session, null, null, timedOut = true)
        }, SETTLE_BASELINE_TIMEOUT_MS)
        val connection = currentInputConnection ?: return
        cursorQueryExecutor.execute {
            val snapshot = runCatching {
                // 选区探测与文本读取同批：有选区即禁恢复（P1-2），避免
                // 「DEL 删整段、账本记一个码点」的错位。
                Pair(
                    connection.getSelectedText(0),
                    connection.getTextBeforeCursor(BACKSPACE_GESTURE_BASELINE_CHARS, 0)?.toString(),
                )
            }.getOrNull()
            main.post { settleBackspaceGestureBaseline(session, snapshot?.first, snapshot?.second) }
        }
    }

    /** 基线结算：先按快照补记延迟期的删除（此刻它们尚未执行，快照即
     *  删除前文本，弹出的正是即将被删的字符），再冲账执行延迟删除。
     *  timedOut=true 是超时兜底：只冲账、不立账（无快照可依），真实
     *  快照迟到时账目会因 pending 未消化而不一致——所以超时即整会话
     *  关账（pending 一并作废，恢复通道空转，删除照常）。 */
    private fun settleBackspaceGestureBaseline(
        session: Int,
        selection: CharSequence?,
        before: String?,
        timedOut: Boolean = false,
    ) {
        var flush = 0
        var generation = 0L
        synchronized(backspaceGestureLock) {
            // 会话已翻篇（下一个手势/已结束/已真实结算）：迟到方作废。
            if (backspaceGestureSession != session || backspaceGestureBaseline != null) return
            val noAccount = timedOut || selection != null || before == null
            backspaceGestureBaseline = if (noAccount) "" else before
            while (backspaceGesturePending > 0 && !noAccount) {
                val unit = popBackspaceGestureUnitLocked() ?: break
                backspaceGestureStack.addLast(unit)
                backspaceGesturePending -= 1
            }
            backspaceGesturePending = 0
            flush = backspaceGestureQueued
            backspaceGestureQueued = 0
            generation = backspaceGestureEditorGeneration
        }
        val gen = generation
        if (flush > 0) onMain {
            if (gen == inputConnectionGeneration) coordinator.gestureBackspace(flush)
        }
    }

    /** 从基线尾部弹一个删除单位。单位=grapheme cluster（国旗/肤色/ZWJ
     *  组合/代理对整组，见 [BackGestureLedger]）——与宿主退格的整组删除
     *  同口径，否则恢复错字（codex 终审 P1，真机国旗实录）。
     *  基线未结算或已弹空返回 null。调用方须持 backspaceGestureLock。 */
    private fun popBackspaceGestureUnitLocked(): String? {
        val base = backspaceGestureBaseline ?: return null
        val (rest, unit) = BackGestureLedger.splitTailUnit(base) ?: return null
        backspaceGestureBaseline = rest
        return unit
    }

    /** 会话结束/作废：恢复缓冲清空（spec：恢复只在会话内有效，不做跨
     *  手势撤销栈——那是下滑 Ctrl+Z 的事）。executeQueued=false（编辑器
     *  切换）时未执行的延迟删除一并丢弃——旧编辑器的删除不能进新框。 */
    private fun endBackspaceGestureSession(executeQueued: Boolean = true) {
        var flush = 0
        var generation = 0L
        synchronized(backspaceGestureLock) {
            backspaceGestureSession += 1
            if (executeQueued) flush = backspaceGestureQueued
            backspaceGestureBaseline = null
            backspaceGesturePending = 0
            backspaceGestureQueued = 0
            backspaceGestureStack.clear()
            generation = backspaceGestureEditorGeneration
        }
        val gen = generation
        if (flush > 0) onMain {
            if (gen == inputConnectionGeneration) coordinator.gestureBackspace(flush)
        }
    }

    /** 桥线程上发现代际不符时的作废路径：调用方已持
     *  backspaceGestureLock，这里只清状态（延迟删除丢弃，不再发 DEL）。 */
    private fun endBackspaceGestureSessionLockedDrop() {
        backspaceGestureSession += 1
        backspaceGestureBaseline = null
        backspaceGesturePending = 0
        backspaceGestureQueued = 0
        backspaceGestureStack.clear()
    }
 // Set while a keyboard-panel input (phrase add/edit) has
    // focus. The system InputConnection always belongs to the host app
    // editor - a WebView input inside the IME's own view never re-routes
    // it - so editor writes must be redirected back into the panel input.
    @Volatile private var panelInputActive = false
    private var panelComposeSupported = false
    /** #93 分享选区查询在途标记（仅主线程读写）：慢宿主下合并连点，
     *  防止排队查询拖垮共享 executor 上的光标/退格查询（codex 复审
     *  P2-2）。 */
    private var shareQueryActive = false
    /** #85：键盘页带 onImeGesture* 直连处理器（版本 ≥3.73.79）。 */
    private var panelGestureSupported = false
    private var clipboardPreviewSupported = false
    private var panelInputRequested = false
    private var panelRouteGeneration = 0L
    private var panelSession = 0
    private var pendingPanelSelection: Triple<Int, Int, Int>? = null
    private var hostSelectionStart = -1
    /** #94 选区变化序号（主线程单调递增）：选区 A→B→A 回到同坐标也
     *  能被察觉——异步选区查询的回包要坐标+序号都与锚点一致才接受
     *  结果（codex 复审 P1：首尾坐标相等挡不住 ABA）。 */
    private var hostSelectionSeq = 0L
    private var editorActionGeneration = 0L
    private var hostSelectionEnd = -1

    // Bridge handshake state (design section 5.3). A fresh random token is
    // minted per page load; every call must carry the live token.
    // @Volatile：#34 手势桥（backspaceN/backspaceRestoreOne）在桥线程
    // 同步校验 token（回执协议），与主线程的写入跨线程可见（codex 二轮
    // 真机复测：非 volatile 首调用可能读到 stale false，整条手势静默拒绝）。
    @Volatile private var pageToken = ""
    @Volatile private var pageReady = false
    // #H 硬件键盘：当前 JS 页是否声明硬键协议（reportHwKeys 上报）。
    // 旧热更页/热更回退无上报——onKeyDown 决策表的 hwJsReady 恒 false，
    // 全部文本键放行 = 无硬键功能、软键盘不受影响。
    @Volatile private var jsHwKeys = false

    /** #H 面板高度态（design §7，codex 评审 P1-9）：JS 侧面板/控制层/
     *  语音遮罩开关时上报——candidates=候选条预算、ctrl=控制行预算、
     *  full=完整键盘高度（面板需要）。只在 hwCandidatesFormActive 分支
     *  参与高度，其余形态自然忽略。 */
    @Volatile private var hwPanelHeightState = "candidates"

    /** #92 形态变化检测：hwCandidatesFormActive() 的上次快照（null=尚
     *  未初始化，首条状态推不触发重排）。 */
    @Volatile private var hwCandidatesFormLast: Boolean? = null

    /** #H 状态快照缓存（design §5.4，codex 评审 P1-8）：keyboardReady
     *  重推最后一次引擎状态——新页（热更重载）接管时池/组合非空，
     *  JS 首个有效 state 驱动能力上报。 */
    @Volatile private var lastStatePayloadJson: String? = null
    private var rejectedCalls = 0L
    private var servedRevision = ""
    private val callTimes = ArrayDeque<Long>()
 // Runtime keyboard height (PHYSICAL px; 0 = the 272dp
    // default). The user drags the keyboard's top edge in quick settings;
    // the value persists per orientation in feelime_keyboard prefs.
    private var keyboardHeightOverride = 0
 // A: drag-time setKeyboardHeight calls coalesce into one pref
    // commit (see setKeyboardHeight).
    private var pendingHeightWrite = 0
 // Review P3-4: the slot is decided when the value is DRAGGED,
    // not when the debounce fires - a mid-drag rotation must not file the
    // old orientation's height under the new one.
    private var pendingHeightLandscape = false
 // A popup moved into the float band above the keyboard; the
    // band is transparent and NOT touchable until this flips (see
    // onComputeInsets).
    private var overlayOpen = false
    // #55 悬浮键盘：画布模式（IME 窗口铺满可用区、零占位 REGION 触摸）。
    // floatingRect 是 JS 上报的卡片矩形（css px，WebView 口径）。
    // Treat restarting the same editor as a refresh, not a new voice-first entry.
    private var voiceViewId = 0L
    // 语音优先时两种形态共用一张画布，切换只改变宿主占位和触摸区。
    private var supportsToolNumbers = false
    private var supportsVoiceCanvas = false
    private var voiceCanvas = false
    private var lastDockHeight = -1
    private var presentedViewId = -1L
    private var floatingActive = false
    private var floatingRect: android.graphics.RectF? = null
    // Last notified bottom safe area; never used as the current measurement.
    private var lastSafeBottom = -1
    // #39：最近一次已采纳的挖孔侧安全区（onBottomInsetChanged 比较键之一）。
    private var lastSafeSides = 0 to 0
    // Last bottom inset observed while the keyboard view was actually laid
    // out; the hidden-state fallback reports this instead of guessing.
    private var lastShownSafeBottom = 0
    // JS notified once per settled height value (see FixedHeightInputView).
    private var lastMeasuredHeight = -1
    /** Legacy path only (non-oplus, or insets unavailable): resolved once
     * per process - navigation_bar_height capped at 32dp, -1 = not
     * resolved yet (see effectiveBottomInset). The oplus gesture floor
     * lives in oplusInsetFloor(). */
    private var navInsetFallback = -1
    private var insetWatcherInstalled = false
    // Set while an inset change is pending its settle re-read.
    private var insetSettleTask: Runnable? = null
        // 【设置落盘纪律（issue #12 系）】用户显式提交语义的 prefs 写入
        //  一律同步 commit()：IME 进程在收起键盘后会被激进省电系统冻结/
        //  杀（MIUI 实测），apply() 的后台写盘队列整批丢失——用户已看到
        //  「已保存」提示、实际没写上盘（键盘高度回旧值的根因）。prefs
        //  文件小、写入粒度是用户操作，主线程同步写几 ms 无感。例外：
        //  高频/可丢的内部缓存才允许 apply()。

    private val flushHeightPref = Runnable { flushHeightPrefCommit(notify = false) }

    /** 落盘并返回 commit 结果（主线程调用）。[notify]=保存按钮的显式提
     * 交路径：结果回执 JS（onHeightSaved），「已保存」提示从此只在确认
     *  写上盘后出现（codex 终审 P2——此前无条件提示，commit 失败也显示
     *  成功）。 */
    private fun flushHeightPrefCommit(notify: Boolean): Boolean {
        val px = pendingHeightWrite
        if (px <= 0) return true
        pendingHeightWrite = 0
        val ok = getSharedPreferences("feelime_keyboard", MODE_PRIVATE).edit()
            .putInt(
                if (pendingHeightLandscape) {
                    "keyboard_height_landscape"
                } else {
                    "keyboard_height_portrait"
                },
                px,
            )
            .commit()
        if (notify) {
            evaluate("window.Feelime && window.Feelime.onHeightSaved && window.Feelime.onHeightSaved($ok)")
        }
        return ok
    }
    private val updateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action == KeyboardUpdateCenter.ACTION_KEYBOARD_UPDATED) reloadKeyboardFiles()
        }
    }

    /** 设置页导入 userdata 备份的收尾（docs/design/userdata.md §1.2）。 */
    private val userdataReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action != ACTION_USERDATA_RESTORED) return
            applyRestoredUserdata()
        }
    }

    /** 模型集合变化（下载完成/删除，[ACTION_MODELS_CHANGED]）：重推 hello
     *  让 engineDataReady 重算——手写是 strictReady，模型落地后不重推的话
     *  长按菜单的手写一直灰，用户得去键盘选择里取消再勾选才恢复（验收
     *  2026-09-24 实录）。手写引擎 lazy 加载模型，无需会话重建。 */
    private val modelsChangedReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action != ACTION_MODELS_CHANGED) return
            onMain { pushBridgeHello() }
        }
    }

    /** 设置页切换双拼方案（docs/design/double-pinyin.md §2）：当前就是双拼
     * 会话时立即按新 schema 重建；顺带重推 hello，键盘的解析表与 sep 键
     * 跟着切换。方案落盘在先，非双拼会话下次建会话自然取到。 */
    private val dpSchemeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action != ACTION_DP_SCHEME_CHANGED) return
            onMain {
                val next =
                    com.feelime.ime.engine.DoublePinyinScheme.resolve(this@FeelimeService)
                if (coordinator.currentMode == com.feelime.ime.engine.InputMode.DOUBLE_PINYIN) {
                    coordinator.recreateEngineSession { }
                }
                // 只确认真正处理过的那一项：整份 noteAppliedConfig 会把
                // 同批落盘的布局变化也记成已应用，布局 receiver 随后就
                // 漏重建。
                appliedDpScheme = next
                pushBridgeHello()
            }
        }
    }

    /** 设置页切换全拼模糊音（issue #2）：当前就是全拼会话时立即按新
     *  schema 重建；顺带重推 hello。非全拼会话下次建会话自然取到。 */
    private val fuzzyPinyinReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action != ACTION_FUZZY_PINYIN_CHANGED) return
            // #35 延迟编译：custom 基底下切到未编译的模糊音组合时补编该
            // 变体（builtin 基底用 shared 预编译全量恒不缺）。期间输入按
            // 严格全拼降级，编完的换装广播重建会话用上新 prism。
            runCatching {
                com.feelime.ime.engine.BaseDictInstaller.ensureFuzzyVariantIfNeeded(applicationContext)
            }
            onMain {
                if (coordinator.currentMode == com.feelime.ime.engine.InputMode.PINYIN) {
                    coordinator.recreateEngineSession { }
                }
                // 模糊音不改变布局/外挂/双拼基线，也不是键面映射来源；
                // 不碰 applied*（同批的布局变化留给布局广播处理）。
                pushBridgeHello()
            }
        }
    }

    /** 设置页保存自定义短语（issue #17）：txt 已落盘，stabledb 只在引擎
     *  生命周期加载一次（session 重建不重读），先整引擎 finalize+init
     *  再重建会话。引擎未起（如刚装完直接进设置页）时只留会话重建。
     *  P1-4：基底词库编译中时跳过——finalize 会 join 编译线程（ANR），
     *  编译完成的换装广播会带着新短语一起重载。 */
    private val customPhrasesReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action != ACTION_CUSTOM_PHRASES_CHANGED) return
            if (com.feelime.ime.engine.BaseDictInstaller.isBuilding()) {
                android.util.Log.w("FeelimeBridge", "customPhrases during base-dict build, skip reload")
                return
            }
            onMain {
                runCatching {
                    com.feelime.ime.engine.RimeTextEngine.reloadGlobal(applicationContext)
                }
                // 短语重载不改变键码解释，队列里的字母仍然有效。
                coordinator.recreateEngineSession { }
                pushBridgeHello()
            }
        }
    }

    /** 基底词库换装/恢复（issue #23）：maintenance 产物已落 rime-user/build
     *  （或已删除），整引擎重载让 librime 按新目录状态重新解析词典。
     *  P1-4：编译进行中（isBuilding）时严禁 reloadGlobal——finalize 内部
     *  join 编译线程，主线程会冻到编译结束（ANR）。安装器保证换装广播
     *  在 building 清零后才发，这里再拦一道兜底。 */
    private val inferenceAccelReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            val action = intent?.action ?: return
            if (action == ACTION_INFERENCE_ACCEL_CHANGED ||
                action == com.feelime.ime.engine.ContextRerankStore.ACTION_CONTEXT_RERANK_CHANGED
            ) {
                com.feelime.ime.engine.ContextPinyinRanking.invalidate()
            } else if (action == com.feelime.ime.engine.DomainDictStore.ACTION_DOMAIN_DICTS_CHANGED) {
                onMain {
                    coordinator.recreateEngineSession { }
                }
            }
        }
    }

    private val baseDictReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action != com.feelime.ime.engine.BaseDictInstaller.ACTION_BASE_DICT_CHANGED) return
            if (com.feelime.ime.engine.BaseDictInstaller.isBuilding()) {
                android.util.Log.w("FeelimeBridge", "baseDictChanged during build, skip reload")
                return
            }
            onMain {
                if (!intent.getBooleanExtra(com.feelime.ime.engine.BaseDictInstaller.EXTRA_SOURCE_ONLY, false)) {
                    runCatching { com.feelime.ime.engine.RimeTextEngine.reloadGlobal(applicationContext) }
                }
                coordinator.setCurrentKeyboardId(effectiveKeyboardId())
                coordinator.recreateEngineSession { }
                noteAppliedConfig()
                pushBridgeHello()
            }
        }
    }

    /** 设置页改动键盘侧偏好（底部留白/手感参数，mode-fallback §3/§4）：
     *  值已由设置页落盘，这里重推 hello（运行中的键盘即时采用），并让
     *  FixedHeightInputView 按新留白重新测量——否则键盘可见时 JS 立刻把
     *  现有总高扣掉 pad，键行先缩、总高却没变。 */
    private val keyboardPrefsReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action == ACTION_PREVIEW_KEYBOARD) {
                // 外观页预览：设置页请求弹出/收起真实键盘。IME 自己 show
                // self 不依赖编辑焦点（requestShowSelf，API 28+）。
                val show = intent.getBooleanExtra("show", false)
                android.util.Log.i("FeelimeBridge", "previewKeyboard show=$show")
                onMain {
                    if (show && android.os.Build.VERSION.SDK_INT >= 28) {
                        val shown = requestShowSelf(0)
                        android.util.Log.i("FeelimeBridge", "requestShowSelf -> $shown")
                    } else {
                        Diagnostics.log("ui", "hideRequest src=preview")
                        requestHideSelf(0)
                    }
                }
                return
            }
            if (intent?.action != ACTION_KEYBOARD_PREFS_CHANGED) return
            onMain {
                if (!readPairedSymbols(this@FeelimeService)) coordinator.clearPairedSymbol()
                // 键盘高度也走这份 pref 文件（设置页滑块直接写 pref）：
                // override 是内存态，广播时统一重读，否则写完不生效——
                // 内存 override 只有旋转/启动才重读。
                keyboardHeightOverride = storedKeyboardHeight()
                (keyboardView?.parent as? View)?.requestLayout()
                // #39 横屏透明度改窗口涂层，pref 变更即重涂。
                applyChromeColor()
                // 设置页只写 current_keyboard_id：选中另一块键盘（甚至
                // 换模式，如 Direct → 14 键全拼）时，必须走统一的
                // selectKeyboard 入口切模式+建会话；只调
                // rebuildSessionForConfig 会拿旧 currentMode 建引擎，模式
                // 不符再降级 Direct。
                val targetId = effectiveKeyboardId()
                val target = com.feelime.ime.engine.KeyboardCatalog.find(this@FeelimeService, targetId)
                if (target != null &&
                    (coordinator.currentKeyboardId != targetId ||
                        coordinator.currentMode != target.inputMode)
                ) {
                    coordinator.selectKeyboard(target.inputMode, targetId)
                    noteAppliedConfig()
                } else if (refreshSessionConfig()) {
                    // 键盘配置（外挂包版本/双拼方案）变更：键面随 hello
                    // 重绘，引擎必须同步换成对应 schema——只换键面会出
                    // 现「按代表码、引擎还认 26 键」的假候选。物理键盘
                    // 插拔也走这里（外挂接管期间自动让位给内置键盘）。
                    rebuildSessionForConfig()
                }
                // #H 形态档位变更（design §7 六审 P1-6）：重推 hello 之外
                // 必须重评估 input view 显示（follow↔candidates/full 的
                // onEvaluateInputViewShown 结果反转，仅推 hello 不触发
                // 框架重评估）。
                updateInputViewShown()
                pushBridgeHello()
                pushEditorInfo()
                if (readAssociation(this@FeelimeService)) {
                    com.feelime.ime.engine.AssociationStore.prewarm(this@FeelimeService)
                } else {
                    clearAssociation()
                }
                keyboardPrefsEpoch += 1
                inputViewHost?.requestLayout()
            }
        }
    }

    private var permissionEditor: String? = null
    private var resumeVoiceUntil = 0L
    private var modelDialog: android.app.AlertDialog? = null

    // The grant broadcast can arrive before the transparent Activity gives focus back.
    private fun resumeAfterPermission() {
        val expected = permissionEditor ?: return
        if (android.os.SystemClock.uptimeMillis() >= resumeVoiceUntil) {
            permissionEditor = null
            return
        }
        val info = currentInputEditorInfo
        if (info != null && info.inputType != 0 && editorIdentity(info) != expected) {
            permissionEditor = null
            return
        }
        if (editorIdentity(info) == expected && currentInputConnection != null) {
            if (isInputViewShown && keyboardView?.isShown == true) {
                permissionEditor = null
                startVoice()
                return
            }
            if (android.os.Build.VERSION.SDK_INT >= 28) requestShowSelf(0)
            else requestShowSelfCompat()
        }
        main.postDelayed(resumePermission, 150)
    }

    private val resumePermission = Runnable { resumeAfterPermission() }

    @Suppress("DEPRECATION")
    private fun requestShowSelfCompat() {
        val token = window?.window?.attributes?.token ?: return
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            .showSoftInputFromInputMethod(token, 0)
    }

    /** 语音权限透明 Activity 的回执（docs/design/userdata.md §2）。 */
    private val voicePermissionReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            when (intent?.action) {
                VoicePermissionActivity.ACTION_VOICE_PERMISSION_GRANTED -> onMain {
                    if (permissionEditor != null) {
                        resumeVoiceUntil = android.os.SystemClock.uptimeMillis() + 3000
                        main.removeCallbacks(resumePermission)
                        main.postDelayed(resumePermission, 180)
                    }
                }
                VoicePermissionActivity.ACTION_VOICE_PERMISSION_DENIED -> onMain {
                    permissionEditor = null
                    if (state == VoiceState.ERROR) {
                        pushState(
                            message = t(
                                this@FeelimeService,
                                "未授予麦克风权限，可在系统设置或 Feelime 设置中开启",
                                "Microphone permission denied; enable it in system or Feelime settings",
                            ),
                            messageCode = "MIC_PERMISSION_REQUIRED",
                        )
                    }
                }
            }
        }
    }

    /** 换目录必须卡在关会话与开新会话之间（二次 rime 初始化死锁，
     * keyboard.md §8）：recreateEngineSession 的回调就是那个卡点。
     * 之后让常驻键盘页重拉 custom keys（hello 通道），并把恢复的
     * localStorage 级设置当场推下去（页面不在也没关系——rev 协议保证
     * 下次握手仍会拉到恢复值）。 */
    private fun applyRestoredUserdata() = onMain {
        val appPrefs = com.feelime.ime.backup.AndroidPrefs(applicationContext)
        val backup = com.feelime.ime.backup.UserdataBackup(appPrefs, applicationContext.filesDir)
        val recreatedForUserdb = backup.hasPendingUserdb()
        if (recreatedForUserdb) {
            coordinator.recreateEngineSession {
                backup.applyPendingUserdb()
                com.feelime.ime.engine.BaseDictInstaller.afterUserdataReady(applicationContext)
                // 换入完成后基底可用性可能翻转（自定义 → 内置）：把新的
                // 键盘配置记为已应用，避免下一次无关广播把这次恢复当成
                // 新变化再重建一次。
                onMain { noteAppliedConfig() }
                // 恢复的 rime-user 已换入：custom_phrase.txt 按恢复后的
                // json 幂等重派生（老备份可能只有 txt 无 json，或两者
                // 错代），并广播让引擎重载 + 设置页重读 state——否则设置
                // 页还持着恢复前的词表副本，下一次全量保存会把它写回去。
                runCatching {
                    val state = com.feelime.ime.engine.CustomPhraseStore.load(applicationContext)
                    com.feelime.ime.engine.CustomPhraseStore.save(
                        applicationContext, state.enabled, state.items,
                        imported = state.imported, user = state.user,
                        englishEnabled = state.englishEnabled,
                        // #81 review P1：恢复重派生透传位次与开关，否则
                        // 刚恢复的配置被这次 save 清掉。#107 rankAll 同理。
                        symbolRanks = state.symbolRanks, rankAll = state.rankAll,
                        symbolFreqSort = state.symbolFreqSort,
                    )
                }
                sendBroadcast(
                    android.content.Intent(ACTION_CUSTOM_PHRASES_CHANGED)
                        .setPackage(packageName),
                )
            }
        }
        if (!recreatedForUserdb) com.feelime.ime.engine.BaseDictInstaller.afterUserdataReady(applicationContext)
        val mirror = appPrefs.all(com.feelime.ime.backup.UserdataBackup.WEBVIEW_PREFS)
            .get(com.feelime.ime.backup.UserdataBackup.WEBVIEW_KEY) as? String
        val values = runCatching { mirror?.let(::JSONObject)?.optJSONObject("values") }
            .getOrNull()
        if (values != null && values.length() > 0) {
            evaluate(
                "window.Feelime && window.Feelime.onStoresRestored && " +
                    "window.Feelime.onStoresRestored($values)",
            )
        }
        // 恢复的当前键盘/双拼方案必须同步换会话：否则旧会话继续认旧
        // schema、hello 已让页面画新键面。带 userdb 的恢复也在这里推一次
        // hello——换目录的回调可能因再换代而不执行。
        val configChanged = refreshSessionConfig()
        if (configChanged && !recreatedForUserdb) rebuildSessionForConfig()
        pushBridgeHello()
    }

    /** UI language is shared with SetupActivity. Keep an already visible
     * keyboard in sync when settings changes in another window. */
    private val uiLanguageListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == UiLanguage.KEY_CHOICE) {
                onMain {
                    pushBridgeHello()
                    pushState()
                }
            }
        }

    /** Language data readiness for the HTML mode menu. */
    private fun engineDataReady(mode: String): Boolean {
        // 手写（design/handwriting.md §3）不在 engine-data：就绪 = 模型
        // 文件已落地（assets 或 ModelStore 下载完成），缺失当不可用。
        if (mode == com.feelime.ime.engine.InputMode.HANDWRITING.wireName) {
            return handwritingEngine?.isModelAvailable() == true
        }
        val inputMode = InputModeBridge.fromWire(mode) ?: com.feelime.ime.engine.InputMode.DIRECT
        return com.feelime.ime.engine.EngineDataStore.isModeReady(applicationContext, inputMode)
    }

    private fun newToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    // #27 手势条跟主题色：键盘页推来的当前底色（null=尚未推送）。
    private var chromeColor: Int? = null

    /** #27：把 chromeColor 同步涂到 IME 窗口的导航栏与窗口背景。
     * CSS 侧已铺同一色（#softKeyboard 的 --bg 含 --safe-bottom 带），
     * 这里补齐 WebView 之外的露出路径。窗口背景只涂**底部手势条带**
     * （评审 P1：整窗 ColorDrawable 会把键盘上方至多 200dp 的透明
     * 悬浮候选带（float band，设计上透出 app）变成实色条）——带之上
     * 保持透明，条带高度跟 navBottomInset() 动态取。 */
    private fun applyChromeColor() {
        getWindow()?.window?.let { w ->
            var color = chromeColor ?: Color.TRANSPARENT
            // #39 横屏整体透明度：<100% 时窗口涂层一并透明——涂层（导航
            // 栏色/底部条）画在半透键盘下面会挡住要透视的宿主内容。
            if (floatingActive || voiceCanvas || landscapeOpacityPct() < 100) color = Color.TRANSPARENT
            w.navigationBarColor = color
            w.setBackgroundDrawable(object : android.graphics.drawable.Drawable() {
                private val paint = android.graphics.Paint()
                override fun draw(canvas: android.graphics.Canvas) {
                    if (color == Color.TRANSPARENT) return
                    // #57b（小米平板 A14 横屏底部镂空，codex 定位）：补色
                    // 带要盖的是「窗口里没被 WebView 盖住」的底边——旧代码
                    // 用 navBottomInset()（=WebView 已覆盖导航区的 overlap）
                    // 当补色高度：Decor 给内容根留 bottomMargin 时 WebView
                    // 底边高于窗口底，overlap=0 → 补 0px → 那段窗口背景
                    // （导航栏已置透明）镂空透出宿主。两个几何量分开取：
                    // overlap 管 CSS 避让语义，hole 管「窗口底 - WebView
                    // 底」的真正缺口，取大者保证都不露底。
                    var hole = 0
                    if (android.os.Build.VERSION.SDK_INT >= 30 && isInputViewShown) {
                        val view = keyboardView
                        if (view != null && view.isLaidOut && view.height > 0) {
                            val location = IntArray(2)
                            view.getLocationOnScreen(location)
                            val metrics = getSystemService(
                                android.view.WindowManager::class.java,
                            ).currentWindowMetrics
                            hole = (metrics.bounds.bottom -
                                (location[1] + view.height)).coerceAtLeast(0)
                        }
                    }
                    val strip = maxOf(navBottomInset(), hole)
                    if (strip <= 0) return
                    paint.color = color
                    canvas.drawRect(
                        0f, (bounds.height() - strip).toFloat(),
                        bounds.width().toFloat(), bounds.height().toFloat(), paint,
                    )
                }
                override fun setAlpha(alpha: Int) {}
                override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
                @Deprecated("Deprecated in Java")
                override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
            })
        }
    }

    /** #39 横屏隐藏系统导航条（用户 puff-browser 同款实证）：小白条/
     *  导航条画在 IME 窗口之上压末行，靠 insetsController.hide 藏掉
     *  （BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE，上滑 transient 恢复），
     *  键盘铺满屏幕底。竖屏恢复 show。ROM 偷恢复/吞首次 hide（puff
     *  实录：焦点变化后恢复）→ onWindowShown 重放 + 600ms 后查仍
     *  可见再补一刀。 */
    /** #39/#57：IME 窗口铺进挖孔区。ALWAYS 语义最强（SHORT_EDGES 在
     *  部分 ROM 的 IME 窗口上被忽略——XYNEXT 的 MIUI 14/Android 13
     *  实录：v1.3.6 起 SHORT_EDGES 在 ColorOS/Android 15+ 生效，小米
     *  13 上横屏仍整条黑边）。但 ALWAYS 是 API 30+ 的布局语义，28/29
     *  上该值落入「非 SHORT_EDGES」分支照样裁剪——老平台保持 1.3.8
     *  的 SHORT_EDGES 行为（发版 review：ALWAYS 全量铺开是回归）。
     *  onWindowShown 重放：部分 ROM 重挂 IME 窗口时会重置 attributes，
     *  一次性设置活不过窗口重建。 */
    private fun assertCutoutMode() {
        val w = window?.window ?: return
        if (Build.VERSION.SDK_INT < 28) return
        // #57 v3（MIUI 14/A13 复发）：v1.3.9 只换了 cutout 模式，但 IME
        // 的 Decor 从未关掉默认 fitSystemWindows 避让（#52 修 SetupActivity
        // 时的同款根因，edge-to-edge 一直没落到 IME 窗口）——A13 的
        // WindowLayout 先按 insets 收缩内容、cutout 模式只解除「禁画」，
        // 不撤销收缩。Decor 关闭自动避让后，键盘自己用已下发的 insets
        // CSS 变量避让挖孔（keyboard.css 键区 padding，背景仍铺满）。
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, false)
        val mode = if (Build.VERSION.SDK_INT >= 30)
            android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        else
            android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (w.attributes.layoutInDisplayCutoutMode == mode) return
        w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = mode }
    }

    private fun applyLandscapeNavBars() {
        val w = window?.window ?: return
        val ctrl = androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
        // WindowInsetsCompat.Type 常量任何 API 可读（低版本走 Compat 的
        // systemUiVisibility 实现）；framework 的 WindowInsets.Type 是
        // API 30 类，onCreate 路径裸调在 API 26-29 直接 NoClassDefFound
        // 崩 service（#89 Android 9/10 键盘不能显示的根因）。
        val navBars = androidx.core.view.WindowInsetsCompat.Type.navigationBars()
        if (resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ) {
            ctrl.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(navBars)
        } else {
            ctrl.show(navBars)
        }
    }

    /** puff 同款的补刀：ROM 吞掉首次 hide 时，600ms 后仍可见就再来一次。 */
    private val navRetryHide = Runnable {
        val w = window?.window ?: return@Runnable
        if (resources.configuration.orientation !=
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ) return@Runnable
        val insets = w.decorView.rootWindowInsets ?: return@Runnable
        if (android.os.Build.VERSION.SDK_INT >= 30 &&
            insets.isVisible(android.view.WindowInsets.Type.navigationBars())
        ) {
            applyLandscapeNavBars()
        }
    }

    /** 桥侧颜色解析：#RGB/#RRGGBB/#AARRGGBB、rgb()/rgba()、transparent。
     * 无法解析返回 null（调用方丢弃，保持旧值）。 */
    override fun onCreate() {
        super.onCreate()
        // 手势导航条区域：窗口是 bottom-anchored 到屏幕的（高度含
        // navBottomInset），系统默认的 navigationBarColor 黑色对比保护层
        // 会把最底 24dp 涂黑——背景图开启后键盘要一路铺到屏幕底，必须
        // 透明并关掉对比强制，否则图和屏幕底之间隔着一条黑带（真机截图
        // 定罪）。#27：初始按透明（键盘页就绪后 setChromeColor 推主题色
        // 覆盖导航栏+窗口背景，背景图模式维持透明）。
        // SoftInputWindow is a Dialog: the Window hangs off .window.
        getWindow()?.window?.let { w ->
            w.navigationBarColor = Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
            // #39（XYNEXT）：横屏挖孔区铺满（#57 小米复发加固 v2）。
            assertCutoutMode()
            // #39：横屏藏导航条（onWindowShown 会重放，这里只是尽早）。
            applyLandscapeNavBars()
        }
        Diagnostics.refresh(this)
        // 收起取证：refresh 的进程分节行只在进程首建时写一次，service
        // 同进程内销毁重建（IMS 回收输入法实例）也要留痕——与 destroy
        // 行配对，区分「service 重建」与「进程重启」两档中断。
        Diagnostics.log("svc", "create pid=${android.os.Process.myPid()}")
        // P1-5：上次基底词库编译若被进程中断（installing 标记残留），
        // 在任何引擎初始化之前回滚到内置——半截产物不能进运行时。
        com.feelime.ime.engine.BaseDictInstaller.sweepPending(this)
        UiLanguage.preferences(this)
            .registerOnSharedPreferenceChangeListener(uiLanguageListener)
        engine = AsrEngine(applicationContext, this)
        // 手写（design/handwriting.md §5.1）：独立引擎，onCreate 建实例、
        // 模型在首次识别时后台懒加载。
        // 手写引擎统一为 ochwpro（issue #84：Melnyk-Net 2026-11-04 退役）。
        handwritingEngine = OchwproEngine(applicationContext, this)
        editorPort = InputConnectionEditorPort(this)
        clipboardStore = com.feelime.ime.panel.ClipboardStore(applicationContext)
        favoritesStore = com.feelime.ime.panel.FavoritesStore(applicationContext)
        // A capture that actually persisted (listener copy or focus
        // re-capture) pushes immediately: an open clipboard panel
        // hot-refreshes instead of waiting for the next getClipboard.
        clipboardStore.onChanged = { main.post { pushClipboardNotice(isInputViewShown, refreshPanel = true) } }
        // Panel-side freshness: mutations made in SetupActivity must reach an
        // open favorites tab on the keyboard . Removals through the
        // panel push themselves; this listener covers the Setup->panel
        // direction. Panel ids the panel no longer has are inert.
        com.feelime.ime.panel.PanelStoreSignals.favorites.add(favoritesListener)
        clipboardStore.start()
        registerReceiver(
            updateReceiver,
            android.content.IntentFilter(KeyboardUpdateCenter.ACTION_KEYBOARD_UPDATED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registerReceiver(
            userdataReceiver,
            android.content.IntentFilter(ACTION_USERDATA_RESTORED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registerReceiver(
            dpSchemeReceiver,
            android.content.IntentFilter(ACTION_DP_SCHEME_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registerReceiver(
            modelsChangedReceiver,
            android.content.IntentFilter(ACTION_MODELS_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registerReceiver(
            fuzzyPinyinReceiver,
            android.content.IntentFilter(ACTION_FUZZY_PINYIN_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registerReceiver(
            customPhrasesReceiver,
            android.content.IntentFilter(ACTION_CUSTOM_PHRASES_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registerReceiver(
            baseDictReceiver,
            android.content.IntentFilter(com.feelime.ime.engine.BaseDictInstaller.ACTION_BASE_DICT_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registerReceiver(
            inferenceAccelReceiver,
            android.content.IntentFilter(ACTION_INFERENCE_ACCEL_CHANGED).apply {
                addAction(com.feelime.ime.engine.ContextRerankStore.ACTION_CONTEXT_RERANK_CHANGED)
                addAction(com.feelime.ime.engine.DomainDictStore.ACTION_DOMAIN_DICTS_CHANGED)
            },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registerReceiver(
            keyboardPrefsReceiver,
            android.content.IntentFilter(ACTION_KEYBOARD_PREFS_CHANGED).apply {
                addAction(ACTION_PREVIEW_KEYBOARD)
            },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registerReceiver(
            voicePermissionReceiver,
            android.content.IntentFilter(VoicePermissionActivity.ACTION_VOICE_PERMISSION_GRANTED).apply {
                addAction(VoicePermissionActivity.ACTION_VOICE_PERMISSION_DENIED)
            },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // 设置页可能在我没运行时导入了带词库的备份（暂存目录已就位）：
        // 引擎建立前把暂存换入正式目录。走主线程避免与恢复广播并发换目录。
        onMain {
            runCatching {
                com.feelime.ime.backup.UserdataBackup(
                    com.feelime.ime.backup.AndroidPrefs(applicationContext),
                    applicationContext.filesDir,
                ).applyPendingUserdb()
                com.feelime.ime.engine.BaseDictInstaller.afterUserdataReady(applicationContext)
            }
        }
        // 基线必须在 sweepPending/换入暂存之后取：恢复目录会改变基底
        // 可用性（自定义 table 被换回内置），先取会让首个引擎选对了
        // schema、下一次普通广播又白重建一次。
        scrubTypedPrefs()
        noteAppliedConfig()
        // 自定义短语种子（issue #17）：首装/升级后 json 与 custom_phrase.txt
        // 必须在引擎 init 前就位（stabledb 只在引擎生命周期加载一次）。
        runCatching { com.feelime.ime.engine.CustomPhraseStore.load(applicationContext) }
        com.feelime.ime.engine.EngineDataStore.ensureAsync(applicationContext) {
            main.post { pushBridgeHello() }
            com.feelime.ime.engine.CustomPhraseStore.prepareReadings(applicationContext)
        }
        armUiProbes()
        coordinator = TextInputCoordinator(
            editor = object : com.feelime.ime.engine.EditorPort by editorPort {
                private var learningReceipt = false

                override fun commitText(text: String) {
                    learningReceipt = false
                    if (panelInputActive) {
                        panelCommit(text)
                        return
                    }
                    val info = currentInputEditorInfo
                    val generation = inputConnectionGeneration
                    learningReceipt = editorPort.commitEngineText(text) && generation == inputConnectionGeneration &&
                        allowPersonalization && info === currentInputEditorInfo && allowsPersonalization(info)
                }

                override fun requestWordLeft(wordStart: Int, deliver: (String) -> Unit) {
                    val info = currentInputEditorInfo
                    if (panelInputActive || !allowPersonalization || !allowsPersonalization(info)) return
                    val connection = currentInputConnection ?: return
                    val generation = inputConnectionGeneration
                    val session = hwInputGeneration
                    cursorQueryExecutor.execute {
                        if (session != hwInputGeneration) return@execute
                        val left = runCatching {
                            if (info?.packageName != packageName) {
                                connection.getTextBeforeCursor(24, 0)?.toString()?.takeLast(24)
                            } else if (android.os.Build.VERSION.SDK_INT >= 31) {
                                connection.getSurroundingText(48, 0, 0)?.let {
                                    com.feelime.ime.engine.leftOfWord(it.text, it.offset, it.selectionStart, wordStart)
                                }
                            } else {
                                val request = android.view.inputmethod.ExtractedTextRequest().apply { hintMaxChars = 48 }
                                connection.getExtractedText(request, 0)?.let {
                                    com.feelime.ime.engine.leftOfWord(it.text, it.startOffset, it.selectionStart, wordStart)
                                }
                            }
                        }.getOrNull() ?: return@execute
                        main.post {
                            if (generation == inputConnectionGeneration && session == hwInputGeneration &&
                                info === currentInputEditorInfo && allowPersonalization &&
                                allowsPersonalization(info) && !panelInputActive
                            ) deliver(left)
                        }
                    }
                }

                override fun takeLearningReceipt() = learningReceipt.also { learningReceipt = false }

                override fun verifyPairedSymbol(
                    open: String,
                    close: String,
                    center: Int,
                    onResult: (Boolean?) -> Unit,
                ) = verifyHostPairedSymbol(open, close, center, onResult)

                override fun removeWordSpace(start: Int, end: Int, word: String): Boolean {
                    if (!panelInputActive) return editorPort.removeWordSpace(start, end, word)
                    // 面板必须在 DOM 内核对原词及光标，不能删宿主的字符。
                    if (!reopenComposing(start, end, word)) return false
                    finishComposing()
                    return true
                }

                override fun reopenComposing(start: Int, end: Int, word: String): Boolean {
                    if (!panelInputActive) return editorPort.reopenComposing(start, end, word)
                    if (!panelComposeSupported) return false
                    val payload = JSONObject().put("start", start).put("end", end)
                        .put("word", word).put("session", panelSession)
                    evaluate("window.Feelime && window.Feelime.onPanelReopen && window.Feelime.onPanelReopen($payload)")
                    return true
                }

                override fun selectedText(): String? =
                    if (panelInputActive) null else editorPort.selectedText()

                override fun sendDeleteKey() {
                    if (panelInputActive) panelDelete() else editorPort.sendDeleteKey()
                }

                // Latin-composing modes (FR/RU/JA) would write their in-flight
                // spelling into the host editor while the panel input is the
                // intended target; hold the span back (the final commit still
                // redirects through commitText above).
                override fun setComposing(text: String) {
                    if (!panelInputActive) editorPort.setComposing(text)
                    else if (panelComposeSupported) {
                        val payload = JSONObject().put("text", text).put("session", panelSession)
                        evaluate("window.Feelime && window.Feelime.onPanelComposing && window.Feelime.onPanelComposing($payload)")
                    }
                }

                override fun finishComposing() {
                    if (!panelInputActive) editorPort.finishComposing()
                    else if (panelComposeSupported) {
                        val payload = JSONObject().put("session", panelSession)
                        evaluate("window.Feelime && window.Feelime.onPanelFinishComposing && window.Feelime.onPanelFinishComposing($payload)")
                    }
                }
            },
            listener = { event ->
                correctionInput = event.state.inputKeys
                associationGeneration += 1
                // 会话切换是异步的（关旧引擎→建新引擎）：重建刚发起时
                // 推的 hello 仍看到旧 sessionSchemaId。会话真正换到（或
                // 退出）外挂 schema 后补推一次，键面跟上，不再停在 26。
                val sessionAddon = com.feelime.ime.engine.KeyboardCatalog
                    .addonForSession(
                        this@FeelimeService,
                        coordinator.currentKeyboardId,
                        coordinator.sessionSchemaId,
                    )
                // v2 没有 schema，按当前选中的直出包识别实际键面；否则
                // 这里永远算成 "direct"，每次引擎事件都会重复推 hello
                // （codex review P2）。
                val directAddon = com.feelime.ime.engine.KeyboardCatalog
                    .addonId(coordinator.currentKeyboardId)
                    ?.let { com.feelime.ime.engine.KeyboardAddonStore.find(this@FeelimeService, it) }
                    ?.takeIf { addon ->
                        addon.formatVersion ==
                            com.feelime.ime.engine.DirectKeyboardLayout.FORMAT_VERSION &&
                            addon.inputMode == coordinator.currentMode
                    }
                // 预热期不下发外挂键面；READY 后再补推（lastHelloKeyboardId
                // 记的是实际下发过的键面，否则这里会被当成已推过）。
                val keyboardNow = if (coordinator.engineWarming) {
                    coordinator.currentMode.wireName
                } else {
                    directAddon?.let { "addon:${it.id}" }
                        ?: sessionAddon?.let { "addon:${it.id}" }
                        ?: coordinator.currentMode.wireName
                }
                if (keyboardNow != lastHelloKeyboardId) {
                    lastHelloKeyboardId = keyboardNow
                    pushBridgeHello()
                }
                val payload = JSONObject()
                    .put("phase", event.phase.name)
                    .put("revision", event.revision)
                    .put("consumed", event.consumed)
                    // #H 命令完成水位（design §4.1 六审 B2）：hw 桥带
                    // JS 自产 seq，coordinator 的事件应用点推进 hwDoneSeq
                    // （tag 随事件闭包走，非推送时读最新已发出值）。JS
                    // 硬键屏障比较它与自己的等待目标。
                    .put("hwDoneSeq", coordinator.hwDoneSeq)
                    .put("code", event.code.name)
                    .put("mode", event.stamp.mode.wireName)
                    .put("composing", event.state.composing)
                    .put("rawInput", event.state.rawInput)
                    // 显示串（无 X/vv 点选标记）与原始键流分开下发：
                    // 键盘渲染用 displayComposing，回放完成判定用 inputKeys。
                    .put("displayComposing", event.state.displayComposing)
                    .put("inputKeys", event.state.inputKeys)
                    .put("commit", event.state.commit ?: "")
                    .put(
                        "candidates",
                        JSONArray(event.state.candidates.map { candidate ->
                            JSONObject().put("id", candidate.id).put("text", candidate.text)
                        }),
                    )
                    .put("hasPreviousPage", event.state.hasPreviousPage)
                    .put("hasNextPage", event.state.hasNextPage)
                    .put("learnedDeleted", event.state.learnedDeleted)
                    // #103 光标双域（-1=不支持，JS 不渲染插入符）：
                    // inputCaret=原始输入码位置（候选池身份参与键），
                    // preeditCaret=显示串 UTF-16 偏移（插入符落点）。
                    .put("inputCaret", event.state.inputCaret)
                    .put("preeditCaret", event.state.preeditCaret)
                if (!event.state.hasPreviousPage &&
                    (event.stamp.mode == InputMode.PINYIN || event.stamp.mode == InputMode.DOUBLE_PINYIN)
                ) {
                    event.state.candidates.firstOrNull()?.let {
                        payload.put("firstReadings", com.feelime.ime.engine.CustomPhraseStore.candidateReadings(it.text))
                    }
                }
                event.degrade?.let {
                    payload
                        .put("degraded", true)
                        .put("degradedActive", event.degradedActive)
                        .put("failedMode", it.failedMode.wireName)
                        .put("degradeReason", it.reason.name)
                        .put("degradeSeq", it.seq)
                }
                if (event.degrade != null && event.degradedActive) {
                    android.util.Log.w(
                        "FeelimeEngine",
                        "engine degraded: failedMode=${event.degrade.failedMode.wireName} " +
                            "reason=${event.degrade.reason} seq=${event.degrade.seq}",
                    )
                }
                // #H 返回键盘记忆（codex 二轮 §2.3）：非英文键盘引擎 READY
                //  成功落地才写——LOADING/降级/密码框强制 Direct 都不污染。
                // v2 直出键盘也是 DIRECT 模式：身份必须按包记，否则
                // 「当前键盘↔英文」策略会把它当成英文侧。
                val activeAddon = com.feelime.ime.engine.KeyboardCatalog
                    .addonForSession(
                        this@FeelimeService,
                        coordinator.currentKeyboardId,
                        coordinator.sessionSchemaId,
                    )
                    ?: com.feelime.ime.engine.KeyboardCatalog
                        .addonId(coordinator.currentKeyboardId)
                        ?.let { com.feelime.ime.engine.KeyboardAddonStore.find(this@FeelimeService, it) }
                        ?.takeIf { addon ->
                            addon.formatVersion ==
                                com.feelime.ime.engine.DirectKeyboardLayout.FORMAT_VERSION &&
                                addon.inputMode == coordinator.currentMode
                        }
                if (event.phase == com.feelime.ime.engine.Phase.READY &&
                    (event.stamp.mode != com.feelime.ime.engine.InputMode.DIRECT ||
                        activeAddon != null) &&
                    event.degrade == null
                ) {
                    // 记住键盘身份而不只是模式：外挂会话要能从英文切回
                    // 同一块外挂键盘（只记 wireName 会回到内置 26 键）。
                    val returnId = activeAddon?.let { "addon:${it.id}" }
                        ?: event.stamp.mode.wireName
                    if (returnId != com.feelime.ime.readQuickReturnMode(this@FeelimeService)) {
                        com.feelime.ime.writeQuickReturnMode(this@FeelimeService, returnId)
                    }
                }
                // #H 切换在途的完成检测（design §3）：state 载荷的 mode
                // 相对武装时的 modeAtArm 已变 = 目标模式已实际应用且本条
                // 推送即将送达 JS（双条件）。epoch 校验防迟到结果清新门闩。
                hwPendingSwitch?.let { ps ->
                    if (event.stamp.mode.wireName != ps.modeAtArm) {
                        hwMain.post { hwSettleSwitch(ps.epoch, timedOut = false) }
                    }
                }
                // 诊断埋点（issue #12）：keyboardView 为 null 时 composing/
                // 候选推送被静默跳过 = 「引擎有产出但 UI 看不到」的直接形态。
                if (keyboardView == null) {
                    Diagnostics.log(
                        "engine",
                        "statePushSkipped reason=noWebView " +
                            "preedit=${event.state.composing.length} " +
                            "cand=${event.state.candidates.size}",
                    )
                }
                // #12 复发取证：推送实值与目标实例。composing 是引擎侧
                // 布尔（对照 JS 心跳 comp= ——同为 false 则 payload 组装
                // 有鬼；native true 而 JS false 则推送与心跳落在不同
                // WebView 实例，view id 对账 hello/pageLoad 可见分叉）。
                Diagnostics.log("engine",
                    "pushState rev=${event.revision} composing=${event.state.composing} view=${System.identityHashCode(keyboardView)}")
                lastStatePayloadJson = payload.toString()
                evaluate("window.Feelime && window.Feelime.onEngineState && window.Feelime.onEngineState($lastStatePayloadJson)")
                // #92 hwkb 形态重测量缺口：窗口高度按「hwkb 候选条形态
                //  × 面板状态」两个维度算，但重测量通知只有面板状态桥
                // （hwPanelHeight，candidates/ctrl/full 两端去重）。模式
                // 切换改变形态时（手写/T9/笔画↔全拼/双拼），前后面板
                // 状态同名（都是 candidates）→ 桥被去重跳过 → native 不
                // 重测，窗口保持旧高度（键区已藏、面板收不回）。状态
                // 推送点是所有模式变化（菜单/快捷切换/降级/密码框
                // Direct）的汇聚口，在此按「有效形态变化」补一次重测量
                // ——布尔不变不触发，无逐帧重排。JS 侧 onEngineState 的
                // 重评估兜不住桥去重，native 自查才与高度职责同层。
                val hwFormNow = hwCandidatesFormActive()
                if (hwFormNow != hwCandidatesFormLast) {
                    hwCandidatesFormLast = hwFormNow
                    hwMain.post { (keyboardView?.parent as? View)?.requestLayout() }
                }
                // #92b→#104：DIRECT 整窗收起块已删（1.4.7 用户反馈：候选
                // /工具条一并消失）——DIRECT 现并入候选条档（见
                // hwCandidatesFormActive），窗口恒显、只换高度，不再有
                // hideSelf/showSelf 往返。
                // 中文联想（docs/design/association.md §3）：只在 commit 事件
                // 上计算并推送，键盘保留现有联想直到组合开始。
                val committed = event.state.commit
                if (!committed.isNullOrEmpty() && correctionsAllowed()) {
                    correctionContext.commit(committed, event.stamp.mode == InputMode.DIRECT)
                }
                if (committed != null && readAssociation(this@FeelimeService) &&
                    (
                        event.stamp.mode == com.feelime.ime.engine.InputMode.PINYIN ||
                            event.stamp.mode == com.feelime.ime.engine.InputMode.DOUBLE_PINYIN ||
                            event.stamp.mode == com.feelime.ime.engine.InputMode.T9 ||
                            // 笔画（issue #18）：上屏的也是汉字文本，联想表
                            // 按文本后继查询，与输入模式无关。
                            event.stamp.mode == com.feelime.ime.engine.InputMode.STROKE
                        )
                ) {
                    requestAssociation(committed)
                }
            },
            engineFactory = { mode, keyboardId ->
                // 诊断埋点（issue #12）：会话生命周期起点，与 startEngine/
                // engineReady 对账（快速切换后 schema 绑定错位的排查）。
                Diagnostics.log("engine", "factory mode=${mode.wireName} kb=$keyboardId")
                EngineFactory.create(applicationContext, mode, keyboardId, allowPersonalization)
            },
            asrGuard = { stopVoice(discardResults = true) },
            mainPoster = { block -> main.post(block) },
            background = background,
            modeStore = sharedPreferencesModeStore(),
            delayPoster = { delay, block ->
                val task = Runnable { block() }
                main.postDelayed(task, delay)
                val cancel: () -> Unit = { main.removeCallbacks(task) }
                cancel
            },
            diagnosticSink = { line ->
                Diagnostics.log("engine", line)
                // 成对补全「偶尔不成对」现场：不要求开诊断录制，logcat
                // 里按 FeelimePair 标签直接看（2026-11-20 用户反馈）。
                if (line.startsWith("pairSkip")) android.util.Log.i("FeelimePair", line)
            },
            // 自家 app 的可编辑框（设置页 textarea）：拼音系组合镜像进
            // 编辑器（#39 反馈「JSON 框打字像卡死」的根因——组合只画在
            // 键盘 UI，编辑器零回显）。终端型（TYPE_NULL）不镜像。
            ownAppEditor = {
                val info = currentInputEditorInfo
                info != null && info.packageName == packageName &&
                    info.inputType and android.text.InputType.TYPE_MASK_CLASS !=
                    android.text.InputType.TYPE_NULL
            },
        )
        // 随包 demo：未安装且用户没删过的键盘包走同一安装器，装上即启用
        // （不切换当前键盘）。删除过的包由 tombstone 挡住，不会复活。
        background.execute {
            val added = runCatching {
                com.feelime.ime.engine.KeyboardAddonStore.ensureBundled(applicationContext)
            }.getOrDefault(emptyList())
            if (added.isNotEmpty()) {
                main.post {
                    sendBroadcast(
                        Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(packageName),
                    )
                    pushBridgeHello()
                }
            }
        }
    }

    /** survives process death via SharedPreferences. */
    private fun sharedPreferencesModeStore(): TextInputCoordinator.ModeStore {
        val prefs = getSharedPreferences("feelime_engine", MODE_PRIVATE)
        return object : TextInputCoordinator.ModeStore {
            override fun save(mode: com.feelime.ime.engine.InputMode) {
                prefs.edit().putString("selected_input_mode", mode.name).commit()
            }

            override fun load(): com.feelime.ime.engine.InputMode? {
                // 错类型（坏备份/旧版本）时 getString 会抛异常；协调器
                // 构造时就读这个值，必须整段容错，否则 IME 起不来。
                // 键盘 id 是更具体的真相：外挂不可用/包缺失时
                // effectiveKeyboardId 已回落到同模式内置 id，模式取它
                // 才能保证冷启动的引擎与键面一致（旧 selected_input_mode
                // 可能还是切换前的模式）。
                val id = effectiveKeyboardId()
                com.feelime.ime.engine.KeyboardCatalog.find(this@FeelimeService, id)
                    ?.let { return it.inputMode }
                val name = runCatching {
                    prefs.getString("selected_input_mode", null)
                }.getOrNull() ?: return null
                return runCatching { com.feelime.ime.engine.InputMode.valueOf(name) }.getOrNull()
            }

            override fun loadKeyboardId(): String? = effectiveKeyboardId()

            override fun saveKeyboardId(id: String) {
                writeCurrentKeyboardId(this@FeelimeService, id)
            }
        }
    }

    override fun onCreateInputView(): View {
        clearInline()
        pageToken = newToken()
        pageReady = false
        // #55 页面换代（冷启/热更重载）：新 JS 实例的悬浮态是内存态
        // false——native 侧必须同步复位，否则新页按停靠渲染而窗口仍
        // 整屏测量（codex review P1：巨大停靠键盘）。
        floatingActive = false
        floatingRect = null
        supportsToolNumbers = false
        supportsVoiceCanvas = false
        voiceCanvas = false
        presentedViewId = -1L
        // #H：页面换代（冷启动/热更重载）——硬键能力声明复位，新页
        // 重新握手+上报后才接管（design §6）；面板高度态一并回落
        // （design §7：换页由 hello 重推触发 JS 重算）。
        jsHwKeys = false
        hwPanelHeightState = "candidates"
        // #92：页面换代后形态快照一并失效——新页首条状态推重新对账
        // （null 只触发一次重排，幂等）。
        hwCandidatesFormLast = null
        val active = KeyboardUpdateCenter.activeKeyboard(this)
        servedRevision = active.revision
        assetStore = KeyboardAssetStore(active.dir)
        keyboardHeightOverride = storedKeyboardHeight()
        val keyboardHeight = dp(272)
 // The WebView is transparent - the float band above the
        // keyboard shows the app through it, and the keyboard area paints
        // its own themed background in CSS.
        val view = DiagWebView(this).apply {
            // 冷启动先等首个编辑器和高度到齐，避免画出 HTML 默认键盘。
            alpha = 0f
            setBackgroundColor(Color.TRANSPARENT)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                allowFileAccessFromFileURLs = false
                allowUniversalAccessFromFileURLs = false
                blockNetworkLoads = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                mediaPlaybackRequiresUserGesture = true
            }
            removeJavascriptInterface("searchBoxJavaBridge_")
            removeJavascriptInterface("accessibility")
            removeJavascriptInterface("accessibilityTraversal")
            addJavascriptInterface(ImeBridge(), BRIDGE_NAME)
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse? {
                    val url = request.url
                    val requestPath = url.path.orEmpty()
                    if (url.scheme != "https" || url.host != LOCAL_HOST ||
                        (!requestPath.startsWith("/keyboard/") &&
                            !requestPath.startsWith("/addon-face/"))
                    ) return blocked()
                    // v2 共用键面只认 APK 内的精确路径，热更键盘目录
                    // 不能影响它。
                    if (requestPath.startsWith("/addon-face/")) {
                        return KeyboardAssetStore.sharedResponse(this@FeelimeService, requestPath)
                            ?: blocked()
                    }
                    // 用户字体（issue #70）：/keyboard/fonts/<digest>/face.css
                    // 与字体二进制。digest 不匹配当前导入（未导入/换过/丢失）
                    // 一律 404——WebView 对 @font-face 404 的行为就是逐字回退
                    // 字体栈，键盘功能不受影响。
                    val path = requestPath
                    if (path.startsWith(BackgroundImageStore.PREFIX)) {
                        return BackgroundImageStore.response(this@FeelimeService, path) ?: blocked()
                    }
                    if (path.startsWith("/keyboard/fonts/")) {
                        return KeyboardFontStore.response(this@FeelimeService, path) ?: blocked()
                    }
                    return assetStore?.response(path) ?: blocked()
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url
                    return !(url.scheme == "https" && url.host == LOCAL_HOST &&
                        url.path.orEmpty().startsWith("/keyboard/"))
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (view === keyboardView) pushBridgeHello()
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean =
                    recoverKeyboardRenderer(view, detail)
            }
            WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
            // 首帧几何注入（query）：--band/--safe-bottom 的 CSS 初值。
            // 不注入时 JS 首帧的 --band=0，#softKeyboard 画满整个 IME 窗口
            // （含 200dp 弹层带），hello 到达后才缩回——真机首载闪一下
            // 「更高的键盘」（ace 录屏定罪，frame1-7 比稳态高 ~180px+）。
            // hello 仍按权威值覆盖；query 只救首帧。
            Diagnostics.log("bridge", "pageLoad at=create view=${System.identityHashCode(this)}")
            loadUrl("$KEYBOARD_URL?band=${floatBandPx()}&sb=${navBottomInset()}")
        }
        keyboardView = view
        // v3 埋点（issue #13）：窗口焦点变化在 DiagWebView.onWindowFocusChanged
        // 记录（View 必经链；ViewTreeObserver 版 attach 前注册不触发）。
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            onBottomInsetChanged()
        }
        installBottomInsetWatcher()
        val host = FixedHeightInputView(keyboardHeight).apply {
            setBackgroundColor(Color.TRANSPARENT)
            minimumHeight = keyboardHeight
            addView(
                view,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        inputViewHost = host
        return host
    }

    /**
     * 渲染进程崩溃或被系统回收：旧 WebView 已不可用，销毁后重建输入视图。
     * 不处理（返回 false）时系统会结束整个应用进程。新页面沿用冷启动的
     * token/hello/ready 握手；引擎会话在原生侧，不受影响。
     */
    private fun recoverKeyboardRenderer(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        val current = view === keyboardView
        val recover = !current || rendererRecovery.tryAcquire(android.os.SystemClock.elapsedRealtime())
        Diagnostics.log("bridge", "rendererGone crash=${detail.didCrash()} current=$current recover=$recover")
        if (!recover) return false
        if (current) {
            keyboardView = null
            inputViewHost = null
            pageReady = false
            // 停止键随旧页面消失，不能让麦克风继续录；已识别的文本照常落屏。
            stopVoice()
            endBackspaceGestureSession(executeQueued = false)
            stopTypewriterForUserAction()
            // 面板里的未完成拼音不能随重建带到宿主编辑器。
            if (panelInputActive) coordinator.onInputTargetSelection(hostSelectionStart, hostSelectionEnd)
            pendingPanelSelection = null
            panelInputActive = false
            panelInputRequested = false
            panelRouteGeneration += 1
        }
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
        if (current) setInputView(onCreateInputView())
        return true
    }

    /** #H 显示策略三档（design §7）：candidates/full 保持恒显（现行为，
     *  回归风险最小——初版恒显覆写疑似防 AVD/厂商硬键盘误报）；follow
     *  走 super（系统「硬键盘时显示屏幕键盘」开关生效）。
     *  #92b→#104 演进：DIRECT 曾整体收窗（#92b），用户反馈过狠——英文
     *  直出时工具条/候选条档仍应可见（En 指示可点回中文）。现 DIRECT
     *  由 hwCandidatesFormActive 并入候选条档（窗口恒显、高度=档位），
     *  本评估不再特判 DIRECT，#92b 的 pageReady 闸（防冷启动拦掉
     *  onCreateInputView → 握手死环）随之退役。 */
    override fun onEvaluateInputViewShown(): Boolean =
        when (com.feelime.ime.readHwkbForm(this)) {
            "follow" -> super.onEvaluateInputViewShown()
            else -> true
        }

    override fun onEvaluateFullscreenMode(): Boolean = false

    // v3 埋点（issue #13）：IME 窗口 attach/detach 到屏幕的时刻——
    // 「窗口在屏但按键无响应」现场需要它与 inputViewShown 的相对时序。
    private var showGeneration = 0

    // visibilityRepair 累计修复数与最近原因（codex 终审 P2）：诊断关闭时
    // Diagnostics.log 丢弃、lastCallbackWinVis 又被补派发覆盖，无此计数
    // 就分不清「从未异常」和「异常已被修复」。经 noteLiveState 进导出头。
    private var visibilityRepairs = 0

    override fun onWindowShown() {
        super.onWindowShown()
        Diagnostics.log("ui", "windowShown")
        armUiProbes()
        // #39 横屏导航条隐藏重放（ROM 焦点变化后会偷恢复）+ 双档补刀
        // （600ms/2500ms——ColorOS 实测在弹出后 1-3s 才把导航条恢复回来，
        // 单档 600ms 检查时还藏着，真机 t0 截图 pill 复实录）。
        applyLandscapeNavBars()
        // #57：重挂窗口的 ROM 会重置 cutout attributes，shown 时补一刀。
        assertCutoutMode()
        window?.window?.decorView?.let { decor ->
            decor.removeCallbacks(navRetryHide)
            decor.postDelayed(navRetryHide, 600)
            decor.postDelayed(navRetryHide, 2500)
        }
        // issue #12 根因修复（codex 联合评审定稿）：IMS hideWindow() 会直接
        // dispatchWindowVisibilityChanged(GONE)（只进回调、不改 getter）；
        // 快速重弹时 ViewRoot 未必派发配对的 VISIBLE——Chromium M133 按回调
        // 参数维护 mIsWindowVisible，缺了 VISIBLE 就断 BeginFrame：JS/引擎
        // 全活但 rAF 停、画面冻结（七期日志：弹出后 callback 悬垂 GONE、
        // getter 一直 VISIBLE、raf 持续 0）。修复：显示后 300ms（观察窗口，
        // 给正常派发留时间）若「getter 已 VISIBLE 而最后回调仍非 VISIBLE」，
        // 用公开 API dispatchWindowVisibilityChanged(VISIBLE) 补上缺口——
        // 不 detach/reattach（避免触摸/绘制资源副作用），仅在状态真正
        // 脱节时动一次。会话约束：实例+generation 双比对，hide 即失效。
        val gen = ++showGeneration
        val expected = keyboardView ?: return
        main.postDelayed({
            val cur = keyboardView
            if (cur !== expected || gen != showGeneration) return@postDelayed
            if (!cur.isAttachedToWindow || !cur.isShown) return@postDelayed
            val diag = cur as? DiagWebView ?: return@postDelayed
            if (cur.windowVisibility == android.view.View.VISIBLE &&
                diag.lastCallbackWinVis != android.view.View.VISIBLE) {
                visibilityRepairs += 1
                Diagnostics.log("ui",
                    "visibilityRepair n=$visibilityRepairs callback=${diag.lastCallbackWinVis} getter=${cur.windowVisibility}")
                cur.dispatchWindowVisibilityChanged(android.view.View.VISIBLE)
            }
        }, 300)
    }

    override fun onWindowHidden() {
        clearInline()
        super.onWindowHidden()
        InputStats.flush(applicationContext)
        // 键盘收起取证（录屏 13s 收起 3 次）：hide 不是孤立事件，归因看
        // 它前面紧贴着什么——收起前 <1s 有 touchCancel = 系统手势条
        // 抢断触摸流（返回/主页手势）；只有 touchUp = 正常收笔后收起
        // （换挡/按键逻辑嫌疑）；两者都老远 = 应用侧/系统直接 hide
        // （焦点丢失、hideSoftInputFromWindow）。三类路径在此一行对账。
        Diagnostics.log("ui", "windowHidden sinceDownMs=${diagSince(diagLastDownAt)} " +
            "sinceUpMs=${diagSince(diagLastUpAt)} sinceCancelMs=${diagSince(diagLastCancelAt)}")
        showGeneration += 1 // 在途 repair 任务随之失效（快速 show/hide 归属不乱）
    }

    /** 收起取证：距上次触摸事件的毫秒数（-1=从未，事件在 DiagWebView 记）。 */
    private var diagLastDownAt = 0L
    private var diagLastUpAt = 0L
    private var diagLastCancelAt = 0L
    private fun diagSince(at: Long): Long =
        if (at == 0L) -1 else android.os.SystemClock.elapsedRealtime() - at

    /**
     * The input view is keyboard + float band (transparent strip
     * ABOVE the keyboard where popups live). The app must still only make
     * room for the KEYBOARD: content insets stop at the band's bottom edge,
     * and the band passes touches through to the app unless a popup opened
     * there (setOverlayOpen).
     */
    override fun onComputeInsets(outInsets: android.inputmethodservice.InputMethodService.Insets) {
        super.onComputeInsets(outInsets)
        if (floatingActive) {
            // #55 悬浮：零占位（insets=decor 高 → 宿主可用区不受限，
            // 不能设 0——那表达整窗从顶占用），触摸只保留卡片∪把手
            // （REGION 模式，窗口坐标系：css×density + WebView 窗口偏移，
            // codex review P1：MATCH_PARENT 不保证与窗口原点重合）。
            val decorH = window?.window?.decorView?.height ?: 0
            outInsets.contentTopInsets = decorH
            outInsets.visibleTopInsets = decorH
            outInsets.touchableInsets =
                android.inputmethodservice.InputMethodService.Insets.TOUCHABLE_INSETS_REGION
            val rect = floatingRect
            if (rect != null && decorH > 0) {
                val density = resources.displayMetrics.density
                val origin = IntArray(2)
                keyboardView?.getLocationInWindow(origin)
                // touchableRegion 是 final 字段（API 30 实测赋值=
                // IllegalAccessError 崩 service）——只能改其内容。
                outInsets.touchableRegion.set(
                    (origin[0] + rect.left * density).toInt(),
                    (origin[1] + rect.top * density).toInt(),
                    (origin[0] + rect.right * density).toInt(),
                    (origin[1] + rect.bottom * density).toInt(),
                )
            }
            return
        }
        val band = floatBandPx()
        // 整屏画布下键盘仍贴底，只把真正的键区让给宿主。弹层最多占用原来的带宽。
        val extra = if (voiceCanvas) {
            ((keyboardView?.height ?: 0) - contentHeightPx(dp(272)) - band).coerceAtLeast(0)
        } else 0
        if (band <= 0 && extra == 0) return
        outInsets.contentTopInsets = extra + band
        outInsets.visibleTopInsets = extra + when {
            overlayOpen -> 0
            inlineStrip != null -> (band - inlineHeight).coerceAtLeast(0)
            else -> band
        }
        outInsets.touchableInsets =
            android.inputmethodservice.InputMethodService.Insets.TOUCHABLE_INSETS_VISIBLE
        // v3 埋点（issue #13）：可触摸区状态进诊断——TOUCHABLE_INSETS_
        // VISIBLE 下按键可点的前提是按键区落在 [visibleTopInsets, 窗口底]
        // 内，卡死现场与触摸到达行对账。真机首验此回调比预期低频且时机
        // 不明（0 条产出），改为调用即记 + 同值 10s 去重，顺带探明频率。
        val line = "insets band=${band}px overlay=$overlayOpen " +
            "content=${outInsets.contentTopInsets} visible=${outInsets.visibleTopInsets} " +
            "touchable=VISIBLE"
        val now = android.os.SystemClock.elapsedRealtime()
        if (line != lastDiagInsetsLine || now - lastDiagInsetsAt >= 10_000L) {
            lastDiagInsetsLine = line
            lastDiagInsetsAt = now
            Diagnostics.log("ui", line)
        }
    }

    /** 诊断用：上一次记录的 insets 行与时刻（同值 10s 去重）。 */
    private var lastDiagInsetsLine: String = ""
    private var lastDiagInsetsAt = 0L

    /** Popup band height - capped at 40% of the current screen
     * height so landscape keyboards keep most of the short edge for keys.
     * Landscape caps at 30% of the REAL screen (measured off
     * heightPixels the band starved the keyboard: chrome + 4x32css row floor
     * + safe-bottom no longer fit under it and the last row slid beneath the
     * gesture strip); 30% still keeps the mode menu in its floating branch
     * (>=120css). */
    private fun floatBandPx(): Int {
        val metrics = resources.displayMetrics
        val landscape =
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val budget = if (landscape) realHeightPixels() * 30 else metrics.heightPixels * 40
        // #39 上限 100% 时（codex 评审 P2）：内容+安全区+留白已占满真屏，
        // 带再叠上去会把窗口顶出屏外（首行键被裁、弹层全灭）。带按屏幕
        // 余量收缩，地板 0——用户把高度拉满的代价是弹层带变窄，而不是
        // 布局爆掉。竖屏 45% 上限恒有余量，此收紧永远不触发。余量同样
        // 扣系统预留 dp(32)（见 landscapeCeilPx：ColorOS 的窗口硬钳）。
        val room = (realHeightPixels() - dp(32) - contentHeightPx(dp(272))).coerceAtLeast(0)
        return minOf(dp(200), budget / 100, room)
    }

    /** onMeasure 与 floatBandPx 共用的内容高度（键区+安全区+底部留白，
     *  不含弹层带）：用户高度（或默认）按方向上限钳制后叠加安全区/留白，
     *  整体再以真屏高封顶——100% 上限 + 留白/安全区时键区宁可少几像素，
     *  不能把窗口量得比屏幕还高。 */
    private fun contentHeightPx(desiredHeightPx: Int): Int {
        val screenH = resources.displayMetrics.heightPixels
        val landscape =
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val base = when {
            // #H 硬键盘候选条形态（codex 复审 P1-9 收口）：形态分支
            // 先于 keyboardHeightOverride——后者在启动/旋转即加载用户
            // 保存高度（非仅高度卡预览），「override>0 才走形态」会让
            // 调过高度的用户永远得不到候选条形态（键区又被 CSS 藏掉
            // =整窗空白）。形态内部：面板开=完整高度（有保存值用保存
            // 值；高度卡拖动时 override 每帧回推，预览照常生效）；
            // 控制层=band+行槽位（CSS 槽位：竖 3+43+3+顶底≈band+54、
            // 横 band+52——固定 +12 在大字号/横屏都不够，复审实测差额）。
            hwCandidatesFormActive() -> when (hwPanelHeightState) {
                "full" -> if (keyboardHeightOverride > 0) keyboardHeightOverride else desiredHeightPx
                "ctrl" -> hwBandPx() + dp(
                    if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) 52 else 54,
                )
                else -> hwCandidatesHeightPx()
            }
            keyboardHeightOverride > 0 -> keyboardHeightOverride
            else -> desiredHeightPx
        }
        val height = when {
            landscape && screenH > 0 ->
                minOf(base, landscapeCeilPx()) + safeBottomSnapshot() + bottomPadPx()
            // round-8: 竖屏同样按真屏 45%（screenH 是 app-space，会把
            // 上限压到 340css——与 setKeyboardHeight 的钳制口径不一致，
            // 调高了也会在这里被量回去）。见 setKeyboardHeight 注释。
            screenH > 0 -> minOf(base, (realHeightPixels() * 45) / 100) + safeBottomSnapshot() + bottomPadPx()
            else -> base + safeBottomSnapshot() + bottomPadPx()
        }
        // 统一扣系统预留 dp(32)（见 landscapeCeilPx 注释：ColorOS 窗口硬
        // 钳，超限=顶部被裁末行沉底）；竖屏 45% 上限恒不触及。
        return minOf(height, realHeightPixels() - dp(32))
    }

    /** #39：横屏高度上限（真屏 × 设置百分比，默认 60%、上限 100%）。
     *  三处钳制（setKeyboardHeight / hello ceil / onMeasure）共用本函数，
     *  漏一处=滑杆调高又被量回去。
     *  100% 也要给系统留 dp(32)：ColorOS 横屏把 IME 窗口硬钳到「屏高-
     *  32dp」（ace 实测 frame=[0,96][2412,1080]@density3.0），请求超限
     *  窗口不缩反被【顶部裁掉】——WebView 对裁剪无感知，布局仍按请求
     *  高度排，末行沉入屏底（Chrome 横屏实录）。各 ROM 统一扣 32dp：
     *  无此钳制的设备 100% 少 32dp（视觉无差），有的设备保住末行。 */
    private fun landscapeCeilPx(): Int =
        minOf(
            realHeightPixels() * com.feelime.ime.readLandscapeCeilPct(this) / 100,
            realHeightPixels() - dp(32),
        )

    /** #39：横屏挖孔侧安全区（css px；竖屏或无挖孔=0）。窗口 SHORT_EDGES
     *  铺进挖孔区后，键盘页用这组值给键区让位（背景仍铺满）。
     *  左右取挖孔最大侧【对称】下发（用户拍板）：只让挖孔侧会让键区
     *  整体偏一侧，非对称留白难看；对称后左右翻转旋转值也不变。 */
    private fun safeSideInsetsCss(): Pair<Int, Int> {
        val landscape =
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (!landscape) return 0 to 0
        // minSdk=26：getDisplayCutout() 是 API 28 加入的，安全调用 ?. 只挡
        // null 不挡缺方法——26/27 上横屏推 hello 就 NoSuchMethodError 杀进程
        // （codex 评审 P1）。挖孔概念本身 28 才有，低版本恒无侧安全区。
        if (Build.VERSION.SDK_INT < 28) return 0 to 0
        val cutout = window?.window?.decorView?.rootWindowInsets?.displayCutout ?: return 0 to 0
        val density = resources.displayMetrics.density
        val side = (maxOf(cutout.safeInsetLeft, cutout.safeInsetRight) / density).toInt()
        return side to side
    }

    /** #39：横屏整体不透明度（%）。<100 时窗口涂层（导航栏/窗口背景）
     *  也要透明，否则涂层挡在半透键盘下面白搭。 */
    private fun landscapeOpacityPct(): Int {
        if (resources.configuration.orientation !=
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ) return 100
        return com.feelime.ime.readLandscapeOpacity(this)
    }

    // The system owns each suggestion's contents and click target. Only attach
    // native views to the current editor, never transfer them into the WebView.
    private var inlineStrip: android.widget.HorizontalScrollView? = null
    private var inlineEpoch = 0
    private val inlineHeight get() = dp(44)

    private fun clearInline() {
        inlineEpoch++
        inlineStrip?.let { (it.parent as? ViewGroup)?.removeView(it) }
        inlineStrip = null
    }

    private fun allowInline() = !floatingActive && !voiceCanvas && !overlayOpen &&
        !hwCandidatesFormActive() && floatBandPx() >= inlineHeight

    @androidx.annotation.RequiresApi(30)
    override fun onCreateInlineSuggestionsRequest(uiExtras: android.os.Bundle): android.view.inputmethod.InlineSuggestionsRequest? {
        if (!allowInline()) return null
        val style = androidx.autofill.inline.UiVersions.newStylesBuilder()
            .addStyle(androidx.autofill.inline.v1.InlineSuggestionUi.newStyleBuilder().build()).build()
        val spec = android.widget.inline.InlinePresentationSpec.Builder(
            android.util.Size(dp(48), inlineHeight),
            android.util.Size(dp(280), inlineHeight),
        ).setStyle(style).build()
        return android.view.inputmethod.InlineSuggestionsRequest.Builder(listOf(spec))
            .setMaxSuggestionCount(5).build()
    }

    @androidx.annotation.RequiresApi(30)
    override fun onInlineSuggestionsResponse(response: android.view.inputmethod.InlineSuggestionsResponse): Boolean {
        clearInline()
        val host = inputViewHost ?: return false
        if (response.inlineSuggestions.isEmpty() || !allowInline() || !isInputViewShown) return false
        val epoch = inlineEpoch
        val row = android.widget.LinearLayout(this)
        val strip = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        val width = minOf(dp(280), resources.displayMetrics.widthPixels)
        val size = android.util.Size(width, inlineHeight)
        response.inlineSuggestions.take(5).forEachIndexed { index, suggestion ->
            runCatching {
                suggestion.inflate(this, size, mainExecutor) { child ->
                    if (epoch != inlineEpoch || child == null || !isInputViewShown ||
                        host !== inputViewHost || !allowInline()) return@inflate
                    if (inlineStrip == null) {
                        inlineStrip = strip
                        host.addView(strip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, inlineHeight)
                            .apply { topMargin = floatBandPx() - inlineHeight })
                    }
                    child.tag = index
                    var position = row.childCount
                    while (position > 0 && (row.getChildAt(position - 1).tag as Int) > index) position--
                    row.addView(child, position)
                }
            }
        }
        return true
    }

    override fun onFinishInput() {
        hwClearKeyState()
        correctionSerial++
        correctionOffer = null
        correctionUndo = null
        correctionInput = ""
        correctionContext.reset()
        allowPersonalization = false
        clearInline()
        super.onFinishInput()
        clipboardStore.viewVisible = false
        clipboardStore.sensitiveEditor = false
        // 同编辑器收起再弹出不丢成对归属（2026-11-21）：暂存而非丢弃，
        // 由下一次 onStartInput 的编辑器身份判定是否复活。
        coordinator.onEditorViewHidden(editorIdentity(currentInputEditorInfo))
        // #H（design §5.1，codex 评审 P1-1）：输入会话结束即作废在途 hw
        // 请求——无新 onStartInput 也拦住迟到桥调用（gen 终检对照当前值）。
        hwInputGeneration += 1
    }

    override fun onUnbindInput() {
        allowPersonalization = false
        clearInline()
        super.onUnbindInput()
        coordinator.onUntrackedEditorMutation()
        hwInputGeneration += 1
    }

    /** 编辑器身份（收起/重开是否同一个输入框）：包名 + 输入类型 + fieldId。 */
    private fun editorIdentity(info: EditorInfo?): String? =
        info?.let { "${it.packageName}/${it.inputType}/${it.fieldId}" }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        correctionContext.reset()
        correctionSerial++
        correctionOffer = null
        correctionUndo = null
        clearInline()
        super.onStartInput(attribute, restarting)
        allowPersonalization = allowsPersonalization(attribute)
        if (!restarting) voiceViewId++
        inputConnectionGeneration += 1
        if (clipboardTypewriter.isActive) clipboardTypewriter.stop("editor_changed")
        // #H：输入会话换代——归属表/武装/切换门闩清空，在途 hw 桥调用
        // 由 coordinator 的 stamp 机制天然拦截（跨会话 STALE）。
        hwInputGeneration += 1
        hwClearKeyState()
        hwPendingSwitch = null
        // #34：连接已换（含同编辑器重启），手势会话作废——旧基线/延迟
        // 删除不得进新连接（codex 评审 P1-1 的代际收口）。
        endBackspaceGestureSession(executeQueued = false)
        // #48 定制宏的 300ms 台阶键不能落进新编辑器（codex 评审 P1）：
        // 编辑器换代即作废在途宏链（与 #34 同款代际语义）。restarting=
        // true 是同编辑器重启，不打断在途宏；旧键盘 JS 无该钩子则跳过。
        if (!restarting) {
            evaluate("window.Feelime && window.Feelime.cancelCustomChain && window.Feelime.cancelCustomChain()")
        }
        // #H 会话换代通知（codex 复审 P1-1 残余）：JS 侧 hwGen 只能靠
        // 下一次 hwKey/hello 才知道换代——间隔期内 A 编辑器的两步标点
        // 续步仍按旧 gen 比较成功，把标点补进 B。换代即通知：JS 清空
        // hw 队列、作废 hw 来源续步、对齐 gen。旧壳无该导出自动跳过。
        evaluate("window.Feelime && window.Feelime.hwSessionReset && window.Feelime.hwSessionReset($hwInputGeneration)")
        invalidatePendingVoiceStartOnEditorChange()
        cursorQueryGeneration += 1
        pendingCursorDeltas.clear()
        cursorQueryActive = false
        expectedCursorSelections.clear()
        cursorSnapshotSupport.reset()
        android.util.Log.d("FeelimePanel", "onStartInput type=${attribute?.inputType} restarting=$restarting")
        stopVoice(discardResults = true)
        // Clipboard collection follows editor sensitivity (design §3.6):
        // arm on a normal editor, keep off for password fields. Re-capture the
        // current clip so copies made while hidden are not lost .
        // [attribute] is the editor identity for THIS callback. Reading
        // currentInputEditorInfo here can still return the previous field
        // while Android is handing us a new one, which would incorrectly
        // carry a password/Direct restriction into a normal text editor.
        val sensitive = isSensitiveEditor(attribute)
        clipboardStore.sensitiveEditor = sensitive
        if (clipboardStore.viewVisible) clipboardStore.captureCurrent()
        // TYPE_NULL (terminal) editors: force the Direct engine there - see
 // TextInputCoordinator.onEditorStarted .
        val terminalLike = isTerminalLikeEditor(attribute)
        hostSelectionStart = attribute?.initialSelStart ?: -1
        hostSelectionEnd = attribute?.initialSelEnd ?: -1
        panelInputActive = false
        panelInputRequested = false
        panelRouteGeneration += 1
        // attribute 为空/inputType=0 = 无编辑器的会话结束回调（ColorOS 收起
        // 键盘时会走一条），不算换框——成对归属的暂存留到真编辑器回来。
        coordinator.onEditorStarted(
            sensitive, terminalLike, hostSelectionStart, hostSelectionEnd,
            hasEditor = attribute != null && attribute.inputType != 0,
            editorIdentity = editorIdentity(attribute),
        )
        // 编辑器切换，上一字段末尾的联想词失效（association.md §3）。
        clearAssociation()
        main.post { pushEditorInfo() }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        val prevSelStart = hostSelectionStart
        val prevSelEnd = hostSelectionEnd
        super.onUpdateSelection(
            oldSelStart,
            oldSelEnd,
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd,
        )
        if (clipboardTypewriter.isActive && !panelInputActive) {
            clipboardTypewriter.onSelectionChanged(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
        }
        val ownSelection = expectedCursorSelections.lastIndexOf(newSelStart to newSelEnd)
        if (ownSelection >= 0) {
            // setSelection() is asynchronous. If an older own callback lands
            // after a newer request was already issued, keep the newest
            // expected position as the text-before/text-after baseline.
            val baseline = cursorSelectionBaseline(
                newSelStart to newSelEnd,
                expectedCursorSelections.toList(),
            )
            repeat(ownSelection + 1) { expectedCursorSelections.removeFirst() }
            hostSelectionStart = baseline.first
            hostSelectionEnd = baseline.second
        } else if (oldSelStart != newSelStart || oldSelEnd != newSelEnd) {
            expectedCursorSelections.clear()
            cursorQueryGeneration += 1
            pendingCursorDeltas.clear()
            hostSelectionStart = newSelStart
            hostSelectionEnd = newSelEnd
        } else if (expectedCursorSelections.isEmpty()) {
            // A host may report its initial selection without a movement.
            hostSelectionStart = newSelStart
            hostSelectionEnd = newSelEnd
        }
        // This callback is asynchronous and does not query editor text. It
        // invalidates the coordinator's last-word transaction whenever the
        // host moves/selects the caret outside our own bridge action.
        if (::coordinator.isInitialized && !panelInputActive) {
            coordinator.onEditorSelectionChanged(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
        }
        // #94：只在跟踪值真的变化时递增（hostSelectionSeq 见声明处注释）。
        if (hostSelectionStart != prevSelStart || hostSelectionEnd != prevSelEnd) {
            hostSelectionSeq += 1
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        modelDialog?.dismiss()
        clearInline()
        voiceViewId++
        Diagnostics.log("ui", "inputViewHidden finishing=$finishingInput")
        inputConnectionGeneration += 1
        if (clipboardTypewriter.isActive) clipboardTypewriter.stop("view_hidden")
        // #H：视图隐藏作废按压归属与 Shift 武装（design §5.2——组合与
        // 输入会话不在此结束，hwPendingSwitch 保留给重新显示后续跑）。
        // （#104 后 DIRECT 不再自动收窗，这里只剩真隐藏路径——用户收起
        // /切走/降级——按压归属照清。）
        hwClearKeyState()
        // 键盘已收起：在途手势会话一并作废（延迟删除丢弃）。
        endBackspaceGestureSession(executeQueued = false)
        invalidatePendingVoiceStartOnEditorChange()
        cursorQueryGeneration += 1
        pendingCursorDeltas.clear()
        cursorQueryActive = false
        expectedCursorSelections.clear()
        cursorSnapshotSupport.reset()
        // 收起键盘不是编辑：成对归属暂存（见 onEditorViewHidden），
        // 同编辑器重开时按身份 + 光标位置复活。
        if (::coordinator.isInitialized) {
            coordinator.onEditorViewHidden(editorIdentity(currentInputEditorInfo))
        }
        stopVoice(discardResults = true)
        // Hiding the view does not end a password editor's input session.
        clipboardStore.viewVisible = false
        composing = false
        // The system may hide the IME without delivering touchend/cancel to
        // the WebView. Clear its gesture-owned visual/timer state while the
        // page is still alive; the JS hook is optional for older keyboard
        // assets and the next show path still resets home as before.
        // Toolbar edit is modal: hiding the keyboard cancels it (snapshot
        // rollback, nothing saved). Same-editor re-shows skip onStartInput
        // /resetToHome, so this hide path is the only reliable hook.
        // 联想词同理（association.md §3）：它是「上屏词的后继」，键盘收起
        // 后上下文已断——不清的话同编辑器再弹出时联想词和工具栏让位态
        // 原样残留（device 复现 2026-09-20）。onStartInputView 再兜一次，
        // 覆盖此处 evaluate 因 WebView 正在 detach 而丢失的场合。
        // 一段 evaluate 走完收起链（两段之间 WebView detach 会丢后半段，
        // 残留浮层就是这一类）：cancelTouches 清手势/长按弹层/工具栏计时
        // → resetToHome 收模式菜单/高度卡/快捷设置等全部独占层；旧热更
        // 资产没有 resetToHome 时回退 cancelToolbarEdit（codex 方案 §3）。
        evaluate("window.Feelime && window.Feelime.cancelTouches && window.Feelime.cancelTouches();" +
            "window.Feelime && (window.Feelime.resetToHome ? window.Feelime.resetToHome() :" +
            " (window.Feelime.cancelToolbarEdit && window.Feelime.cancelToolbarEdit()))")
        clearAssociation()
        super.onFinishInputView(finishingInput)
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        // A reshow may carry stricter options. Only onStartInput can grant access.
        if (allowPersonalization && !allowsPersonalization(editorInfo)) {
            allowPersonalization = false
            coordinator.onEditorStarted(
                isSensitiveEditor(editorInfo), isTerminalLikeEditor(editorInfo), hostSelectionStart, hostSelectionEnd,
                hasEditor = editorInfo != null && editorInfo.inputType != 0,
                editorIdentity = editorIdentity(editorInfo),
            )
        }
        // v3 埋点（issue #13）：「调出键盘」的 UI 侧时刻（engine 侧的
        // editorStart 在 onStartInput，两件事不总同拍）。
        Diagnostics.log("ui", "inputViewShown restarting=$restarting type=${editorInfo?.inputType}")
        // 收起时（onFinishInputView）已清过一次联想；restarting 弹出时若那
        // 次 evaluate 没到达（WebView detach 竞态），这里是可靠兜底——
        // onStartInputView 对同编辑器再弹出必然触发。
        clearAssociation()
        // 成对符号补全：同编辑器重显示恢复「光标位置可信」（收起时
        // onFinishInputView 会清，宿主不会为重显示补发选区回调）。
        if (::coordinator.isInitialized) coordinator.onEditorViewShown()
        onBottomInsetChanged()
        // A pref change while the keyboard was hidden cannot re-measure
        // (its requestLayout landed on a non-visible view) — re-measure once
        // on the next show so the pad/height read fresh prefs (mode-fallback
        // §3).
        if (appliedKeyboardPrefsEpoch != keyboardPrefsEpoch) {
            appliedKeyboardPrefsEpoch = keyboardPrefsEpoch
            inputViewHost?.requestLayout()
            // Belt and suspenders: a measure that lands while the window is
            // still coming up can be pre-empted; re-run once visible.
            inputViewHost?.post { inputViewHost?.requestLayout() }
        }
        // Hiding the IME can detach the input view; on re-attach the JS
        // ResizeObserver takes the current size as its baseline and never
        // fires, so prefs changed while hidden would keep a stale row
        // budget. Re-derive from live geometry on every show.
        inputViewHost?.post {
            notifyKeyboardHeight()
        }
        // Showing the same editor after hiding may skip onStartInput.
        // Restore collection disabled by onFinishInputView and capture copies
        // made while hidden, except for sensitive editors.
        clipboardStore.viewVisible = true
        clipboardStore.sensitiveEditor = isSensitiveEditor(editorInfo ?: currentInputEditorInfo)
        clipboardStore.captureCurrent()
        // A fresh show always lands on the main view - a
        // keyboard hidden from the symbol layer must not come back there.
        if (!restarting) {
            installBottomInsetWatcher()
            evaluate("window.Feelime && window.Feelime.resetToHome && window.Feelime.resetToHome()")
        }
        pushEditorInfo()
        pushClipboardNotice(suggest = true)
    }

    override fun onDestroy() {
        hwClearKeyState()
        correctionSerial++
        main.removeCallbacks(releaseCorrection)
        releaseCorrection.run()
        correctionWorker.shutdown()
        main.removeCallbacks(resumePermission)
        modelDialog?.dismiss()
        clearInline()
        associationContextGeneration += 1
        associationGeneration += 1
        cancelAssociation?.invoke()
        cancelAssociation = null
        com.feelime.ime.panel.PanelStoreSignals.favorites.remove(favoritesListener)
        // 收起取证：service 销毁落一行——导出里「onDestroy 之后又见
        // process start」= 进程被系统回收/重启（环形缓冲清空的元凶）。
        Diagnostics.log("svc", "destroy")
        acceptAsrResults = false
        // #41 二轮：击键是内存累加、搭便车落盘，服务销毁时刷一次。
        InputStats.flush(applicationContext)
        inputConnectionGeneration += 1
        if (clipboardTypewriter.isActive) clipboardTypewriter.stop("destroyed")
        endBackspaceGestureSession(executeQueued = false)
        cursorQueryGeneration += 1
        pendingCursorDeltas.clear()
        cursorQueryActive = false
        cursorSnapshotSupport.reset()
        runCatching { keyTone?.release() }
        keyTone = null
        // #30-2：自定义音效的 SoundPool 同生命周期释放。
        runCatching { keySoundPool?.release() }
        keySoundPool = null
        clipboardStore.stop()
        unregisterReceiver(updateReceiver)
        unregisterReceiver(userdataReceiver)
        unregisterReceiver(dpSchemeReceiver)
        unregisterReceiver(fuzzyPinyinReceiver)
        unregisterReceiver(customPhrasesReceiver)
        unregisterReceiver(baseDictReceiver)
        unregisterReceiver(inferenceAccelReceiver)
        unregisterReceiver(keyboardPrefsReceiver)
        unregisterReceiver(voicePermissionReceiver)
        UiLanguage.preferences(this)
            .unregisterOnSharedPreferenceChangeListener(uiLanguageListener)
        // close any live engine session before tearing down.
        runCatching { coordinator.close() }
        engine.release()
        handwritingEngine?.release()
        handwritingEngine = null
        background.shutdown()
        cursorQueryExecutor.shutdownNow()
        android.view.Choreographer.getInstance().removeFrameCallback(choreoTick)
        main.removeCallbacks(uiSampler)
        keyboardView?.apply {
            removeJavascriptInterface(BRIDGE_NAME)
            destroy()
        }
        keyboardView = null
        inputViewHost = null
        super.onDestroy()
    }

    /**
     * Hot-update reload (design §8.3): re-resolve the active keyboard and, if
     * the revision changed, reload the synthetic origin so the next page load
     * serves the new files with a fresh page token. Never force-stops.
     */
    private fun reloadKeyboardFiles() = onMain {
        val active = KeyboardUpdateCenter.activeKeyboard(this)
        if (active.revision == servedRevision) return@onMain
        servedRevision = active.revision
        assetStore = KeyboardAssetStore(active.dir)
        pageToken = newToken()
        pageReady = false
        // #H：页面换代（冷启动/热更重载）——硬键能力声明复位，新页
        // 重新握手+上报后才接管（design §6）；面板高度态一并回落
        // （design §7：换页由 hello 重推触发 JS 重算）。
        jsHwKeys = false
        hwPanelHeightState = "candidates"
        // #92：页面换代后形态快照一并失效——新页首条状态推重新对账
        // （null 只触发一次重排，幂等）。
        hwCandidatesFormLast = null
        Diagnostics.log("bridge", "pageLoad at=reload view=${System.identityHashCode(keyboardView)}")
        keyboardView?.loadUrl("$KEYBOARD_URL?band=${floatBandPx()}&sb=${navBottomInset()}")
    }

    private fun startVoice() = onMain {
        if (state != VoiceState.IDLE && state != VoiceState.ERROR) return@onMain
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionEditor = editorIdentity(currentInputEditorInfo)
            // 首用直弹系统权限窗（docs/design/userdata.md §2）：Service 不能
            // requestPermissions，用透明 Activity 代发；授权后广播回来重试，
            // 拒绝则落到原有的去设置页手动路径。
            state = VoiceState.ERROR
            pushState(
                message = t(
                    this,
                    "等待麦克风权限…",
                    "Waiting for microphone permission…",
                ),
                messageCode = "MIC_PERMISSION_REQUESTED",
            )
            runCatching {
                startActivity(
                    Intent(this, VoicePermissionActivity::class.java)
                        .addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                // 空 taskAffinity 的透明壳叠在当前界面上，
                                // 不带任务切换动画（userdata.md §2）。
                                Intent.FLAG_ACTIVITY_NO_ANIMATION,
                        ),
                )
            }.onFailure { failure ->
                permissionEditor = null
                android.util.Log.w("FeelimeService", "voice permission activity launch dropped", failure)
                pushState(
                    message = t(
                        this,
                        "请先打开 Feelime 设置并授予麦克风权限",
                        "Open Feelime settings and grant microphone permission first",
                    ),
                    messageCode = "MIC_PERMISSION_REQUIRED",
                )
            }
            return@onMain
        }
        if (currentInputConnection == null) {
            state = VoiceState.ERROR
            pushState(
                message = t(this, "当前应用没有可输入的文本框", "The current app has no editable text field"),
                messageCode = "NO_EDITOR",
            )
            return@onMain
        }
        if (isSensitiveEditor()) {
            state = VoiceState.ERROR
            pushState(
                message = t(this, "密码输入框已停用语音识别", "Voice input is disabled in password fields"),
                messageCode = "SENSITIVE_EDITOR",
            )
            return@onMain
        }
        val requestId = ++voiceRequestId
        voiceStartRequestId = requestId
        val editorGeneration = inputConnectionGeneration
        voiceStartEditorGeneration = editorGeneration
        voiceStartPending = true
        voiceSession = null
        voiceCancelRequested = false
        acceptAsrResults = true
        currentPartial = ""
        // 例行的 loading 态推送只发生在引擎未热时（真加载要给用户看
        // 「正在加载」）；已热时跳过——例行等待只有 ~100ms，推 loading
        // 只会让浮层「闪一下」还看不清内容（用户实测反馈）。冷启动
        // 的 loading 仍由 ensureRecognizer 的 onLoading 推。
        state = VoiceState.LOADING
        if (!engine.isWarm()) pushState()
        coordinator.beginVoiceSession(
            isCurrent = { inputConnectionGeneration == editorGeneration },
        ) {
            onMain {
                // beginVoiceSession may wait for an engine warm-up. A stop,
                // editor switch, or a newer request must invalidate this
                // callback before it can start the old recording.
                if (!voiceStartPending || voiceStartRequestId != requestId) return@onMain
                if (requestId != voiceRequestId ||
                    !acceptAsrResults || state != VoiceState.LOADING
                ) {
                    finishPendingVoiceStart(requestId)
                    return@onMain
                }
                // 三态：已知空（start==end>=0）/ 已知非空 / 未知（-1——
                // 宿主 EditorInfo 没给有效坐标）。采样点必须在热身排队
                // 结束后（codex 复审 P1：排队期间回放按键/提交组合会改
                // 变选区，提前采样会把新选区当空选区流式替换丢原文）。
                // 有选区才查——rollback 还原选区文本要用；未知不查也
                // 不流式（codex P1：未知态无法证明选区为空，流式替换会
                // 在取消时删掉取不回来的原文，走缓冲模式）。
                val selectionKnownNonEmpty =
                    hostSelectionStart >= 0 && hostSelectionEnd >= 0 &&
                        hostSelectionEnd != hostSelectionStart
                val selectionKnownEmpty =
                    hostSelectionStart >= 0 && hostSelectionEnd >= 0 &&
                        hostSelectionStart == hostSelectionEnd
                if (!selectionKnownNonEmpty) {
                    voiceStartPending = false
                    voiceSession = VoiceSession(
                        editorGeneration = inputConnectionGeneration,
                        originalSelection = "",
                        streamToEditor = selectionKnownEmpty,
                    )
                    engine.start()
                    return@onMain
                }
                // #94：选区 IPC 必须离开主线程（工程约定，#93 同进程互
                // 等定罪的同款存量）——本应用设置页与 IME 同进程时主
                // 线程直查互等卡满 2s 超时，跨进程慢宿主同样卡。查询期
                // 间 voiceStartPending 保持 true：stop/cancel/换届的既有
                // 作废路径原样生效，回包终检后照旧走配对的
                // finishPendingVoiceStart 收尾（beginVoiceSession 已发生，
                // endVoiceSession 不会落空——codex 复审 P2）。
                fun startWithSelection(selected: String?) {
                    voiceStartPending = false
                    // 三态用此刻的最新坐标重导：selected 只在「查询期间
                    // 坐标+序号都没动」时可信（ABA 防护，漂移即弃）。
                    val stillNonEmpty =
                        hostSelectionStart >= 0 && hostSelectionEnd >= 0 &&
                            hostSelectionEnd != hostSelectionStart
                    val knownEmpty =
                        hostSelectionStart >= 0 && hostSelectionEnd >= 0 &&
                            hostSelectionStart == hostSelectionEnd
                    voiceSession = VoiceSession(
                        editorGeneration = inputConnectionGeneration,
                        originalSelection = if (selected != null) selected
                        else if (stillNonEmpty) null
                        else "",
                        // A null selected-text result plus a known non-empty
                        // selection cannot be safely replaced by a composing span.
                        streamToEditor = selected != null || knownEmpty,
                    )
                    engine.start()
                }

                fun querySelectionThenStart(attempt: Int) {
                    val connection = currentInputConnection
                    val hwGeneration = hwInputGeneration
                    val selStart = hostSelectionStart
                    val selEnd = hostSelectionEnd
                    val selSeq = hostSelectionSeq
                    cursorQueryExecutor.execute {
                        val selected = runCatching {
                            connection?.getSelectedText(0)?.toString()
                        }.getOrNull()
                        onMain {
                            // 迟到作废终检先行（codex 复审 P2：已取消/换届/
                            // 销毁的请求不得再追加查询——销毁后 executor 已
                            // shutdownNow，重查会 RejectedExecutionException
                            // 落到主线程）。finishPendingVoiceStart 内含
                            // editor 守卫，配对收尾。
                            if (!voiceStartPending || voiceStartRequestId != requestId) return@onMain
                            if (requestId != voiceRequestId ||
                                !acceptAsrResults || state != VoiceState.LOADING
                            ) {
                                finishPendingVoiceStart(requestId)
                                return@onMain
                            }
                            if (inputConnectionGeneration != editorGeneration ||
                                hwInputGeneration != hwGeneration
                            ) {
                                finishPendingVoiceStart(requestId)
                                return@onMain
                            }
                            // 查询期间选区漂移（坐标或序号）：结果对应的可
                            // 能是旧选区，作废重查一次（新坐标+新序号为
                            // 锚）；再不稳则弃用查询结果——非空选区走缓冲
                            // 模式（不流式不丢原文），最新坐标已知空时仍
                            // 可流式（无原文可丢）。序号防 A→B→A 同坐标
                            // 假阴性。
                            if (hostSelectionSeq != selSeq ||
                                hostSelectionStart != selStart || hostSelectionEnd != selEnd
                            ) {
                                if (attempt < 1) {
                                    querySelectionThenStart(attempt + 1)
                                } else {
                                    startWithSelection(null)
                                }
                                return@onMain
                            }
                            startWithSelection(selected)
                        }
                    }
                }
                querySelectionThenStart(0)
            }
        }
    }

    private fun stopVoice(discardResults: Boolean = false) = onMain {
        if (discardResults) {
            cancelVoiceOnMain()
            return@onMain
        }
        if (voiceStartPending) {
            // No AsrEngine callback will complete a request that has not
            // reached engine.start yet. Invalidate its after callback and let
            // that callback finish the coordinator transition when it lands.
            voiceCancelRequested = true
            voiceRequestId += 1
            state = VoiceState.STOPPING
            pushState()
            return@onMain
        }
        if (state == VoiceState.LISTENING || state == VoiceState.LOADING) {
            state = VoiceState.STOPPING
            pushState()
            engine.stop()
        }
    }

    /**
     * An editor transition clears the coordinator's warmup queue. If that
     * queue contained the continuation that would start voice recording, no
     * ASR callback can settle the service's pending marker afterwards. Clear
     * the marker here; the lifecycle handler owns the coordinator reset for
     * the new editor, so ending the old voice session would touch the new one.
     */
    private fun invalidatePendingVoiceStartOnEditorChange() {
        if (!voiceStartPending) return
        voiceStartPending = false
        voiceRequestId += 1
        voiceStartRequestId = 0L
        voiceStartEditorGeneration = -1L
        voiceCancelRequested = false
        acceptAsrResults = false
        voiceSession = null
        composing = false
        currentPartial = ""
        level = 0f
        state = VoiceState.IDLE
        pushState(partial = "")
    }

    /** Cancel the whole recording, including endpoint segments already seen. */
    private fun cancelVoice() = onMain { cancelVoiceOnMain() }

    private fun cancelVoiceOnMain() {
        if (state == VoiceState.IDLE || state == VoiceState.ERROR) return
        voiceCancelRequested = true
        voiceRequestId += 1
        voiceSession?.let { session ->
            session.cancelled = true
            // Clear the editor span synchronously. The recognizer's worker
            // still has to release the recorder, but cancellation must be
            // visible immediately and must not wait for that cleanup.
            if (session.editorGeneration == inputConnectionGeneration) {
                rollbackVoiceSession(session)
            }
        }
        acceptAsrResults = false
        currentPartial = ""
        level = 0f
        if (state == VoiceState.LOADING || state == VoiceState.LISTENING ||
            state == VoiceState.STOPPING
        ) {
            state = VoiceState.STOPPING
            pushState(partial = "")
        }
        if (voiceStartPending) return
        // A normal stop may already have put the service in STOPPING; cancel
        // still has to switch the engine from drain to discard semantics.
        engine.cancel()
    }

    private fun finishPendingVoiceStart(requestId: Long) {
        if (!voiceStartPending || voiceStartRequestId != requestId) return
        voiceStartPending = false
        acceptAsrResults = false
        currentPartial = ""
        level = 0f
        state = VoiceState.IDLE
        if (voiceStartEditorGeneration == inputConnectionGeneration) {
            coordinator.endVoiceSession()
        }
        voiceCancelRequested = false
        pushState(partial = "")
    }

    private fun verifyHostPairedSymbol(
        open: String,
        close: String,
        center: Int,
        onResult: (Boolean?) -> Unit,
    ) {
        val connection = currentInputConnection ?: return onResult(null)
        val input = inputConnectionGeneration
        val session = hwInputGeneration
        val route = panelRouteGeneration
        var finished = false
        fun finish(matches: Boolean) {
            if (finished) return
            finished = true
            val current = connection === currentInputConnection && input == inputConnectionGeneration &&
                session == hwInputGeneration && route == panelRouteGeneration && !panelInputActive
            onResult(if (current) matches else null)
        }
        // 宿主可能因 maxlength 或格式过滤丢掉右符号，单靠坐标会连旁边的字一起删。
        // 只在可能联删时查，慢宿主超时走普通退格，避免挡住后续输入。
        val timeout = Runnable { finish(false) }
        main.postDelayed(timeout, 150)
        cursorQueryExecutor.execute {
            val around = if (Build.VERSION.SDK_INT >= 31) runCatching {
                connection.getSurroundingText(open.length, close.length, 0)
            }.getOrNull() else null
            val snapshot = if (around != null && around.offset >= 0) {
                CursorSnapshot(around.text.toString(), around.selectionStart, around.selectionEnd, around.offset)
            } else {
                runCatching {
                    connection.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
                }.getOrNull()?.let { extracted ->
                    val text = extracted.text?.toString()
                    // Android 契约：partialStartOffset == -1 即完整文本；
                    // Chromium 完整快照会显式给 partialEndOffset = 长度，
                    // 拿它判增量会把合法快照拒掉（评审 P1）。
                    if (text == null || extracted.partialStartOffset >= 0) null
                    else CursorSnapshot(text, extracted.selectionStart, extracted.selectionEnd, extracted.startOffset)
                }
            }
            val matches = snapshot?.let {
                val caret = it.selectionStart
                val start = caret - open.length
                it.startOffset >= 0 && caret == it.selectionEnd && it.startOffset + caret == center &&
                    start >= 0 && it.text.startsWith(open + close, start)
            } ?: false
            main.post {
                main.removeCallbacks(timeout)
                finish(matches)
            }
        }
    }

    /** 宿主光标快照（成对补全的未知态求证，2026-11-21）：与
     *  verifyHostPairedSymbol 同一条 worker + 150ms 超时通道；返回绝对
     *  光标（startOffset 已换算），失败/超时回 (-1,-1)。只在
     *  pairedSelectionKnown=false 时调用（自己删过字、清空输入框等
     *  宿主不回选区回调的场合），所以绝不在热路径上。 */
    private fun probeHostSelection(onResult: (Int, Int) -> Unit) {
        val connection = currentInputConnection ?: return onResult(-1, -1)
        val request = inputConnectionGeneration
        var finished = false
        fun finish(start: Int, end: Int) {
            if (finished) return
            finished = true
            onResult(start, end)
        }
        val timeout = Runnable { finish(-1, -1) }
        main.postDelayed(timeout, 150)
        cursorQueryExecutor.execute {
            val around = if (Build.VERSION.SDK_INT >= 31) runCatching {
                connection.getSurroundingText(0, 0, 0)
            }.getOrNull() else null
            var sel: Triple<Int, Int, Int>? = null
            if (around != null && around.offset >= 0) {
                sel = Triple(around.selectionStart, around.selectionEnd, around.offset)
            } else {
                runCatching {
                    connection.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
                }.getOrNull()?.let { extracted ->
                    // partialStartOffset == -1 才是完整文本（Chromium 会把
                    // partialEndOffset 填成长度，不能用它判增量——评审 P1）。
                    if (extracted.partialStartOffset < 0) {
                        sel = Triple(extracted.selectionStart, extracted.selectionEnd,
                            extracted.startOffset)
                    }
                }
            }
            main.post {
                main.removeCallbacks(timeout)
                val s = sel
                if (s == null || connection !== currentInputConnection ||
                    request != inputConnectionGeneration
                ) {
                    finish(-1, -1)
                } else {
                    finish(s.third + s.first, s.third + s.second)
                }
            }
        }
    }

    private fun sendKey(code: Int) = onMain {
        val connection = currentInputConnection ?: return@onMain
        coordinator.onUntrackedEditorMutation()
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    /**
     * Move the caret inside a normal editor without blocking the IME main
     * thread. getExtractedText is a synchronous InputConnection RPC and some
     * in-process WebViews take the framework's two-second timeout. Query one
     * snapshot on a worker, then calculate the whole bounded delta by Unicode
     * code point before applying setSelection on the main thread.
     *
     * TYPE_NULL editors deliberately retain physical arrow events: terminals
     * own their cursor semantics and do not expose a reliable selection model.
     * A normal editor without full snapshots is reconstructed from its text
     * around the known host selection before falling back to native arrows.
     */
    // #103 scrub 手势目标锁定表（gestureId → 是否锁定组合内光标）：
    // accessOrder LRU，8 条上限兜底 JS 漏发 scrubCursorEnd 的泄漏。
    private val scrubTargets = object : LinkedHashMap<String, Boolean>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>) = size > 8
    }

    /** 首批判定并锁定：开关开（2026-11-13 起默认开）+ 模式白名单（第一期全拼/双拼）+
     *  当前有组合 → 锁 preedit；否则锁宿主。手势期内不重判（组合态
     *  漂移/回声滞后不改变目标）。 */
    private fun scrubCursorLockedToPreedit(gestureId: String): Boolean =
        synchronized(scrubTargets) {
            scrubTargets.getOrPut(gestureId) {
                com.feelime.ime.readPreeditScrub(this) &&
                    coordinator.currentMode in PREEDIT_SCRUB_MODES &&
                    coordinator.composingLive
            }
        }

    private fun endScrubGesture(gestureId: String) {
        synchronized(scrubTargets) { scrubTargets.remove(gestureId) }
    }

    private fun moveCursorWithinEditor(delta: Int) = onMain {
        val connection = currentInputConnection ?: return@onMain
        val info = currentInputEditorInfo
        if (isKeyEventCursorEditor(info)) {
            val code = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            repeat(kotlin.math.abs(delta)) {
                connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            }
            coordinator.onExternalEditorMutation()
            return@onMain
        }

        // Invalidate the word-undo transaction before the potentially slow
        // query. A host selection/caret change must never resurrect a word.
        coordinator.onExternalEditorMutation()
        // Some WebView InputConnections do not expose either full snapshot
        // API. A failed probe cools down before native arrows are used, so a
        // transient null does not permanently disable later setSelection.
        if (cursorSnapshotSupport.strategy(
                connection,
                android.os.SystemClock.elapsedRealtime(),
            ) == CursorSnapshotSupport.Strategy.NATIVE_ARROWS
        ) {
            sendNativeCursorArrows(connection, listOf(delta))
            return@onMain
        }
        // Scrub frames can enqueue several bounded bridge calls before the
        // first editor RPC returns. Preserve their net movement and issue one
        // snapshot at a time; replacing an in-flight request would silently
        // lose earlier steps.
        // Keep direction changes ordered: cancelling opposite deltas loses
        // movement when the first segment reaches an editor boundary.
        val previous = pendingCursorDeltas.lastOrNull()
        if (previous != null && (previous < 0) == (delta < 0) &&
            kotlin.math.abs(previous + delta) <= MAX_CURSOR_DELTA) {
            pendingCursorDeltas.removeLast()
            pendingCursorDeltas.addLast(previous + delta)
        } else pendingCursorDeltas.addLast(delta)
        startCursorQueryIfNeeded()
    }

    private fun startCursorQueryIfNeeded() {
        if (cursorQueryActive || pendingCursorDeltas.isEmpty()) return
        val connection = currentInputConnection ?: run {
            pendingCursorDeltas.clear()
            return
        }
        val probeStrategy = cursorSnapshotSupport.strategy(
            connection,
            android.os.SystemClock.elapsedRealtime(),
        )
        if (probeStrategy == CursorSnapshotSupport.Strategy.NATIVE_ARROWS) {
            val deltas = ArrayList<Int>(pendingCursorDeltas.size)
            while (pendingCursorDeltas.isNotEmpty()) {
                deltas.add(pendingCursorDeltas.removeFirst())
            }
            sendNativeCursorArrows(connection, deltas)
            return
        }
        val delta = pendingCursorDeltas.removeFirst()
        cursorQueryActive = true
        val editorGeneration = inputConnectionGeneration
        val queryGeneration = cursorQueryGeneration
        // These callbacks are the only absolute selection offsets available
        // when a host implements neither full snapshot API. Capture them on
        // the main thread before the worker starts querying text around the
        // cursor.
        val selectionStart = hostSelectionStart
        val selectionEnd = hostSelectionEnd
        val request = ++cursorQueryRequest
        cursorQueryExecutor.execute {
            val snapshot = if (probeStrategy == CursorSnapshotSupport.Strategy.FULL_SNAPSHOT) {
                runCatching {
                    connection.getExtractedText(android.view.inputmethod.ExtractedTextRequest().apply {
                        hintMaxChars = 0
                    }, 0)
                }.getOrNull()?.let { extracted ->
                    if (extracted.partialStartOffset >= 0 || extracted.partialEndOffset >= 0) {
                        null
                    } else {
                        val text = extracted.text?.toString() ?: return@let null
                        CursorSnapshot(text, extracted.selectionStart, extracted.selectionEnd, extracted.startOffset)
                    }
                }
            } else null
            val surroundingSnapshot = if (
                snapshot == null && probeStrategy == CursorSnapshotSupport.Strategy.FULL_SNAPSHOT &&
                    android.os.Build.VERSION.SDK_INT >= 31
            ) {
                runCatching { connection.getSurroundingText(2048, 2048, 0) }
                    .getOrNull()?.let { surrounding ->
                        if (surrounding.offset < 0) null else CursorSnapshot(
                            surrounding.text.toString(), surrounding.selectionStart,
                            surrounding.selectionEnd, surrounding.offset,
                        )
                    }
            } else null
            val textSnapshot = if (snapshot == null && surroundingSnapshot == null) {
                val before = runCatching {
                    connection.getTextBeforeCursor(MAX_CURSOR_CONTEXT_CHARS, 0)?.toString()
                }.getOrNull()
                val after = if (before != null) {
                    runCatching {
                        connection.getTextAfterCursor(MAX_CURSOR_CONTEXT_CHARS, 0)?.toString()
                    }.getOrNull()
                } else null
                val selectedText = if (
                    before != null && after != null && selectionStart >= 0 && selectionEnd >= 0 &&
                    selectionStart != selectionEnd
                ) {
                    runCatching { connection.getSelectedText(0)?.toString() }.getOrNull()
                } else null
                if (before != null && after != null) {
                    cursorSnapshotAroundSelection(
                        before,
                        after,
                        selectionStart,
                        selectionEnd,
                        selectedText,
                        MAX_CURSOR_CONTEXT_CHARS,
                    )
                } else null
            } else null
            val usableSnapshot = snapshot ?: surroundingSnapshot ?: textSnapshot
            val usedTextFallback = textSnapshot != null
            main.post {
                // A previous editor's completion never owns the current
                // request and must not clear its active flag or queued work.
                if (request != cursorQueryRequest || editorGeneration != inputConnectionGeneration) return@post
                cursorQueryActive = false
                if (connection === currentInputConnection) {
                    when {
                        usedTextFallback -> cursorSnapshotSupport.markTextFallback(connection)
                        usableSnapshot == null -> {
                            // Null can be a timeout or an invalidated
                            // connection, so keep native arrows only until a
                            // later probe is allowed. Do this before the
                            // generation check: a stale selection callback
                            // must not make every following frame repeat the
                            // slow pair of snapshot calls.
                            cursorSnapshotSupport.markUnsupported(
                                connection,
                                android.os.SystemClock.elapsedRealtime(),
                            )
                        }
                        probeStrategy != CursorSnapshotSupport.Strategy.FULL_SNAPSHOT ->
                            cursorSnapshotSupport.markSupported(connection)
                    }
                }
                if (queryGeneration != cursorQueryGeneration) {
                    // A host selection change invalidates both this snapshot
                    // and its delta. The lifecycle may also have replaced the
                    // InputConnection, so this check must precede the
                    // identity-recovery path below; otherwise an obsolete
                    // delta would be requeued after onUpdateSelection had
                    // deliberately cleared pending movement.
                    startCursorQueryIfNeeded()
                    return@post
                }
                if (connection !== currentInputConnection) {
                    // Some InputConnection implementations replace their
                    // proxy before the lifecycle callback that advances the
                    // generation. The query's delta has not reached the
                    // editor yet, so return it to the front of the queue and
                    // retry against the live connection. Leaving the active
                    // flag set here would strand every later scrub request.
                    pendingCursorDeltas.addFirst(delta)
                    startCursorQueryIfNeeded()
                    return@post
                }
                // A drag can enqueue more deltas while the snapshot RPC is in
                // flight. Drain that burst against the same immutable text
                // snapshot; querying once per queued segment made a slow
                // editor turn continuous scrubbing into visible lag. The
                // sequence helper still clamps each segment independently,
                // preserving Unicode boundaries and native selection collapse
                // at either end of the text.
                val deltas = ArrayList<Int>(pendingCursorDeltas.size + 1)
                deltas.add(delta)
                while (pendingCursorDeltas.isNotEmpty()) {
                    deltas.add(pendingCursorDeltas.removeFirst())
                }
                // xterm.js-style WebView terminals present a hidden
                // helper textarea to the IME. Its snapshot reads empty and its
                // caret never represents the visible terminal cursor, so a
                // snapshot-driven setSelection is a silent no-op there: the
                // terminal only follows real key events. An empty snapshot can
                // never honour a non-zero delta either, so route that movement
                // through the arrow-key channel, like the TYPE_NULL path.
                val usable = usableSnapshot?.takeIf { it.text.isNotEmpty() }
                var applied = false
                if (usable != null) {
                    val target = CursorMovement.targetSequence(usable, deltas)
                    if (target != null) {
                        val same = usable.selectionStart + usable.startOffset == target &&
                            usable.selectionEnd + usable.startOffset == target
                        if (!same) {
                            if (connection.setSelection(target, target)) {
                                expectedCursorSelections.addLast(target to target)
                                // The host callback is asynchronous; subsequent
                                // text-before/text-after queries must use the
                                // position we just requested immediately.
                                hostSelectionStart = target
                                hostSelectionEnd = target
                                coordinator.onEditorSelectionApplied(target, target)
                                applied = true
                            }
                        } else {
                            applied = true
                        }
                    }
                }
                if (!applied) {
                    // Editors without extracted text still support their
                    // native arrow protocol (including custom web editors).
                    sendNativeCursorArrows(connection, deltas)
                }
                startCursorQueryIfNeeded()
            }
        }
    }

    private fun sendNativeCursorArrows(
        connection: InputConnection,
        deltas: Iterable<Int>,
    ) {
        val flags = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
        deltas.forEach { movement ->
            val code = if (movement < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            repeat(kotlin.math.abs(movement)) {
                val downAt = android.os.SystemClock.uptimeMillis()
                connection.sendKeyEvent(
                    KeyEvent(
                        downAt,
                        downAt,
                        KeyEvent.ACTION_DOWN,
                        code,
                        0,
                        0,
                        android.view.KeyCharacterMap.VIRTUAL_KEYBOARD,
                        0,
                        flags,
                    ),
                )
                connection.sendKeyEvent(
                    KeyEvent(
                        downAt,
                        android.os.SystemClock.uptimeMillis(),
                        KeyEvent.ACTION_UP,
                        code,
                        0,
                        0,
                        android.view.KeyCharacterMap.VIRTUAL_KEYBOARD,
                        0,
                        flags,
                    ),
                )
            }
        }
    }

    private fun enter() = onMain {
        // The coordinator owns the action decision because a warmup-queued
        // Enter can only be classified after preceding queued keys replay.
        coordinator.enterRaw()
    }

    private fun switchIme() = onMain {
        // The engine's pinyin raw buffer is rendered only in the keyboard UI;
        // accept it before the system hands the editor to another IME.  The
        // coordinator also resets its engine session, so returning to this
        // IME cannot replay the same composition a second time.
        // 验收 2026-09-24：工具栏切换键不再「有下家就直接静默切过去」——
        // 静默切换用户感知是按键失灵（键盘突然没了）。恒弹系统输入法
        // 选择器，与设置页 pickIme 的 showImePicker 对齐；选择权留给用户。
        coordinator.acceptCurrentComposition {
            getSystemService(InputMethodManager::class.java).showInputMethodPicker()
        }
    }

    private fun openSetup(page: String = "") = onMain {
        startActivity(
            Intent(this, SetupActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(SetupActivity.SETUP_LAUNCH_EXTRA, android.os.SystemClock.elapsedRealtimeNanos())
                // 快捷设置 tile 直达设置页对应设置行（验收 2026-09-24
                // 二改）：quickPairA=快捷切换对、menuModesRow=长按菜单、
                // customTitle=定制键盘卡（设置页 focusSetting 负责翻页
                // + 锚定 + 呼吸提醒）。
                .putExtra(SetupActivity.SETUP_PAGE_EXTRA, page),
        )
        // route 诊断链 2/3：startActivity 发出（page 空 = 只开首页）。
        Diagnostics.log("route", "openSetup startActivity page=$page")
    }

    /** System dark/light for the keyboard's auto theme (WebView prefers-
     *  color-scheme is unreliable across OEM WebView builds). */
    private fun systemTheme(): String {
        val night = resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK
        return if (night == android.content.res.Configuration.UI_MODE_NIGHT_YES) "dark" else "light"
    }

    // ---- #103 空格横滑组合光标：模式白名单（第一期）----
    // T9（数字转拼音的显示映射）与 stroke（笔画汉字显示）的显示域坐
    // 标换算未做，先不放开；FLYPY 音形码同批后续评估。
    private val PREEDIT_SCRUB_MODES = setOf(
        com.feelime.ime.engine.InputMode.PINYIN,
        com.feelime.ime.engine.InputMode.DOUBLE_PINYIN,
    )

    // ---- #H 硬件键盘决策表（design §2，六轮评审定稿）----
    /** 接硬字符的模式（design §2）：T9/笔画是触摸形态（字母无意义）、
     *  手写走识别器、DIRECT=IME 不碰文本。LOADING 的 pendingEngine 期间
     *  currentMode 已是目标引擎模式——排队不拆词。 */
    private val hwCharModes = setOf(
        com.feelime.ime.engine.InputMode.PINYIN,
        com.feelime.ime.engine.InputMode.DOUBLE_PINYIN,
        com.feelime.ime.engine.InputMode.FLYPY,
        com.feelime.ime.engine.InputMode.FRENCH,
        com.feelime.ime.engine.InputMode.RUSSIAN,
        com.feelime.ime.engine.InputMode.JAPANESE,
    )
    /** 只接控制键（DEL/SPACE/ENTER）的模式：+T9/笔画（组合中回车=按 id
     *  选词的特例在 JS enterAction；DIRECT/手写完全旁路）。 */
    private val hwCtrlModes = hwCharModes + setOf(
        com.feelime.ime.engine.InputMode.T9,
        com.feelime.ime.engine.InputMode.STROKE,
    )

    private fun hwJsReady(): Boolean = pageReady && jsHwKeys

    /** 硬键盘「展开」（design §5）：hardKeyboardHidden==NO 且 keyboard
     *  != NOKEYS（「无键盘」与「键盘未隐藏」的配置组合区分）。 */
    private fun hwKeyboardAttached(): Boolean {
        val c = resources.configuration
        return c.hardKeyboardHidden == android.content.res.Configuration.HARDKEYBOARDHIDDEN_NO &&
            c.keyboard != android.content.res.Configuration.KEYBOARD_NOKEYS
    }

    /** hwkb 候选条形态激活（design §5）：native 侧近似（JS 的 body class
     *  是渲染真相，本判定供窗口高度；mode 双方同源于 state 推送，误差
     *  窗口=一帧高度抖动，模式切换时 onEngineState 重评估兜住）。
     *  #104（1.4.7 反馈）：DIRECT 并入候选条档——英文直出时窗口不再
     *  整体收起（#92b 的做法把工具条/候选条一并藏掉），改为保留候选
     *  条档（工具条+En 指示可见，仅无键区）。档位为 full 的用户切英文
     *  仍显示完整键盘（其主动选择），follow 走系统判定，均不受影响。
     *  降级 DIRECT 例外：降级提示/重试入口在完整键盘上，必须保住载体
     *  （JS 侧 applyHwForm 同判据——this.degrade.active）。 */
    private fun hwCandidatesFormActive(): Boolean =
        hwKeyboardAttached() &&
            com.feelime.ime.readHwkbForm(this) == "candidates" &&
            (
                coordinator.currentMode in hwCharModes ||
                    (
                        coordinator.currentMode == com.feelime.ime.engine.InputMode.DIRECT &&
                            coordinator.engineDegrade == null
                    )
            )

    /** 候选条形态高度（design §5）：preedit band + candidateBar(40px)
     *  + 安全区/底部留白，与用户保存的完整键盘高度分离（不进持久化，
     *  互不污染）。CSS 值按 density 换算（band 18/22/25 取 22 中值——
     *  形态高度只需一行候选的空间，band 残差一帧内）。 */
    private fun hwCandidatesHeightPx(): Int = hwBandPx() + dp(40)

    /** #H 预编辑 band（CSS --preedit-band 三档 18/22/25 取中值 22，
     *  横屏 18——形态预算只需一行候选空间，band 残差一帧内）。 */
    private fun hwBandPx(): Int =
        dp(
            if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) 18 else 22,
        )

    private fun hwCharMode(): Boolean = coordinator.currentMode in hwCharModes
    private fun hwCtrlMode(): Boolean = coordinator.currentMode in hwCtrlModes

    private fun hwKeyCombo(event: KeyEvent): Boolean =
        event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK or KeyEvent.META_META_MASK) != 0

    /** 精确 Ctrl+空格：CTRL 任一位（聚合掩码），无 ALT/META/SHIFT。 */
    private fun hwIsCtrlSpace(event: KeyEvent): Boolean =
        event.keyCode == KeyEvent.KEYCODE_SPACE &&
            event.metaState and KeyEvent.META_CTRL_MASK != 0 &&
            event.metaState and (KeyEvent.META_ALT_MASK or KeyEvent.META_META_MASK) == 0 &&
            !event.isShiftPressed

    /** 可打印：unicodeChar 非零、非控制字符、无 dead-key 标志；SPACE/
     *  ENTER/TAB 有字符值但由控制键行显式处理，不在此判。 */
    private fun hwIsPrintable(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_SPACE ||
            event.keyCode == KeyEvent.KEYCODE_ENTER ||
            event.keyCode == KeyEvent.KEYCODE_TAB ||
            event.keyCode == KeyEvent.KEYCODE_DEL
        ) return false
        val uc = event.unicodeChar
        if (uc == 0 || uc < 0x20 || uc == 0x7F) return false
        // dead key：getUnicodeChar 返回 accent|0x80000000（KeyCharacterMap
        // 未公开 FLAG 常量，只有 MASK=0x7FFFFFFF）——符号位判断等价。
        if (uc < 0) return false
        return true
    }

    private fun hwOwnershipKey(event: KeyEvent): String =
        "${event.deviceId}:${event.keyCode}:${event.downTime}"

    /** 缓存上限（design §3）：超限丢最旧+诊断。 */
    private fun hwCache(kind: String, value: Int) {
        val ps = hwPendingSwitch ?: return
        if (ps.cached.size >= 8) {
            ps.cached.removeAt(0)
            Diagnostics.log("hwkey", "cacheOverflow dropped=oldest size=8")
        }
        ps.cached.add(kind to value)
    }

    /** 切换完成（state listener 驱动或超时）：epoch 校验后清门闩并重路由
     *  缓存键（design §3 六审收窄——统一 evaluate 入口，实际执行模式
     *  可能已变，不承诺按 toggle 前模式）。 */
    private fun hwSettleSwitch(epoch: Long, timedOut: Boolean) {
        val ps = hwPendingSwitch ?: return
        if (ps.epoch != epoch) return // 迟到结果不得清除新一轮门闩
        hwPendingSwitch = null
        if (timedOut) Diagnostics.log("hwkey", "switchTimeout epoch=$epoch cached=${ps.cached.size}")
        // 缓存里的 toggle 重触发（行 1 语义）；文本/控制键按当前 mode
        // 重路由（决策表此刻的 hwJsReady/mode 判定）。
        for (index in ps.cached.indices) {
            val (kind, value) = ps.cached[index]
            if (kind == "toggle") {
                // codex 评审 P1-5：toggle 开启新切换后，余下队列不得按旧
                // mode 立即执行——转入新一轮 pending 缓存，由新门闩的
                // settle/超时再交付（缓存保序；连续 toggle 不折叠）。
                val rest = ps.cached.subList(index + 1, ps.cached.size).toList()
                if (hwJsReady()) {
                    hwFireQuickPairToggle()
                    hwPendingSwitch?.let { next ->
                        next.cached.addAll(rest)
                        while (next.cached.size > 8) {
                            next.cached.removeAt(0)
                            Diagnostics.log("hwkey", "cacheOverflow dropped=oldest size=8")
                        }
                    }
                } else {
                    Diagnostics.log("hwkey", "cachedDropped afterToggle notReady count=${rest.size}")
                }
                return
            }
            if (!hwJsReady()) continue
            when {
                // codex 评审 P1-4：DIRECT 目标的缓存字符走 evaluate hwKey
                // → JS hwChar → DirectTextEngine（design §3 统一交付入口，
                // 不做 native 第二执行端）；DIRECT 下的控制键同理由 JS
                // action 落地（空格=直发、退格=删键），不再丢弃已认领键。
                kind == "char" && (hwCharMode() ||
                    coordinator.currentMode == com.feelime.ime.engine.InputMode.DIRECT) -> hwEvaluateChar(value)
                kind == "space" && (hwCtrlMode() ||
                    coordinator.currentMode == com.feelime.ime.engine.InputMode.DIRECT) -> hwEvaluateKey("space")
                kind == "enter" && (hwCtrlMode() ||
                    coordinator.currentMode == com.feelime.ime.engine.InputMode.DIRECT) -> hwEvaluateKey("enter")
                kind == "backspace" && (hwCtrlMode() ||
                    coordinator.currentMode == com.feelime.ime.engine.InputMode.DIRECT) -> hwEvaluateKey("backspace")
                else -> Diagnostics.log("hwkey", "cachedDropped kind=$kind (mode=${coordinator.currentMode})")
            }
        }
    }

    /** hw 注入统一入口（codex 评审 P1-1）：携带输入会话 gen——JS 侧
     *  队列/桥调用全程携带，native 桥执行处终检（design §5.1）。 */
    private fun hwEvaluateKey(kind: String) {
        evaluate("window.Feelime && window.Feelime.hwKey && window.Feelime.hwKey('$kind', 0, $hwInputGeneration)")
    }

    private fun hwEvaluateChar(cp: Int) {
        evaluate("window.Feelime && window.Feelime.hwKey && window.Feelime.hwKey('char', $cp, $hwInputGeneration)")
    }

    private fun hwFireQuickPairToggle() {
        if (!hwJsReady()) { Diagnostics.log("hwkey", "toggleSkip notReady"); return }
        val epoch = ++hwSwitchEpoch
        val ps = HwPendingSwitch(epoch, coordinator.currentMode.wireName, android.os.SystemClock.elapsedRealtime())
        hwPendingSwitch = ps
        evaluate("window.Feelime && window.Feelime.quickPairToggle && window.Feelime.quickPairToggle()")
        hwMain.postDelayed({ hwSettleSwitch(epoch, timedOut = true) }, 200)
    }

    /** 按既有类别执行认领动作（首次 DOWN 与 repeat 共用）。null=首次
     *  已决定放行——repeat 延续放行（codex 复审 P1-2 残余：放行记录与
     *  未记录必须区分，否则 repeat 重新走决策表，ready/mode 变化会
     *  把放行按压中途改判成认领）。 */
    private fun hwDispatchOwned(kind: String?, keyCode: Int, event: KeyEvent): Boolean {
        when (kind) {
            null -> return passHardwareKeyDown(keyCode, event)
            "consumed", "toggle" -> return true // 快捷键 repeat 只消费
            "char" -> {
                hwEvaluateChar(event.unicodeChar)
                return true
            }
            "space", "enter", "backspace" -> {
                hwEvaluateKey(kind)
                return true
            }
            else -> return true
        }
    }

    private var toolDevice: Int? = null
    private var toolCount = 0
    private var toolEpoch = 0L
    private var voiceDevice: Int? = null
    private var heldVoiceRequest: Long? = null
    private val voiceHold = Runnable {
        if (voiceDevice != null && !isSensitiveEditor() && currentInputConnection != null &&
            (state == VoiceState.IDLE || state == VoiceState.ERROR)) {
            startVoice()
            // A permission grant after key-up must not start a hands-free session.
            permissionEditor = null
            if (voiceStartPending || state == VoiceState.LOADING || state == VoiceState.LISTENING) {
                heldVoiceRequest = voiceRequestId
            }
        }
    }

    private fun hideToolNumbers() {
        if (toolDevice != null) evaluate("window.Feelime && Feelime.hwTools && Feelime.hwTools('hide')")
        toolDevice = null
        toolEpoch++
    }

    private fun finishVoiceChord(cancel: Boolean) {
        main.removeCallbacks(voiceHold)
        voiceDevice = null
        val held = heldVoiceRequest
        heldVoiceRequest = null
        if (held != null) {
            if (held == voiceRequestId) stopVoice(discardResults = cancel)
        } else if (!cancel && !isSensitiveEditor()) {
            if (state == VoiceState.LISTENING || state == VoiceState.LOADING || voiceStartPending) stopVoice()
            else startVoice()
        }
    }

    private fun hwShortcut(event: KeyEvent): Boolean {
        val code = event.keyCode
        val device = event.deviceId
        val keys = hwPressedKeys[device] ?: return false
        val ctrl = KeyEvent.KEYCODE_CTRL_LEFT in keys || KeyEvent.KEYCODE_CTRL_RIGHT in keys
        if (voiceDevice == device) finishVoiceChord(cancel = true)
        if (toolDevice == device) {
            if (ctrl && event.isCtrlPressed && !event.isAltPressed && !event.isShiftPressed &&
                !event.isMetaPressed && code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 &&
                (if (code == KeyEvent.KEYCODE_0) 10 else code - KeyEvent.KEYCODE_0) <= toolCount) {
                toolDevice = null
                evaluate("window.Feelime && Feelime.hwTools && Feelime.hwTools(" +
                    (code - KeyEvent.KEYCODE_0) + ")")
                return true
            }
            hideToolNumbers()
        }
        if (!ctrl || event.isShiftPressed || event.isMetaPressed || isSensitiveEditor() ||
            currentInputConnection == null || event.repeatCount != 0) return false
        if (keys.size == 2 && KeyEvent.KEYCODE_ALT_LEFT in keys && voiceDevice == null &&
            InputExperiencePrefs.enabled(this, "hwVoice")) {
            voiceDevice = device
            main.postDelayed(voiceHold, 300)
        } else if (keys.size == 1 && supportsToolNumbers && hwJsReady() && isInputViewShown &&
            InputExperiencePrefs.enabled(this, "hwTools")) {
            toolDevice = device
            val epoch = ++toolEpoch
            toolCount = 0
            keyboardView?.evaluateJavascript("window.Feelime && Feelime.hwTools && Feelime.hwTools('show')") {
                if (epoch == toolEpoch) toolCount = it?.toIntOrNull() ?: 0
            }
        }
        // Modifier down/up pairs always reach the host, including Ctrl+Alt+letter.
        return false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // #H 验收打点：决策表入口的全貌（每键一条，正常输入零风险——
        // 只在 diag 开启时落盘，Diagnostics.log 自带开关）。
        Diagnostics.log("hwkey",
            "down code=$keyCode meta=${event.metaState} rep=${event.repeatCount} " +
                "hwJsReady=$pageReady/${jsHwKeys} mode=${coordinator.currentMode.wireName}")
        // Shift 单按检测维护 pressed 集合（武装在 DOWN，触发在 UP）。
        hwPressedKeys.getOrPut(event.deviceId) { HashSet() }.let { set ->
            if (event.repeatCount == 0) set.add(keyCode)
            if (keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
                if (event.repeatCount == 0 && set.size == 1 &&
                    hwShiftArmed == null && !hwKeyCombo(event)) {
                    hwShiftArmed = Triple(event.deviceId, event.downTime, android.os.SystemClock.elapsedRealtime())
                }
            } else if (hwShiftArmed != null) {
                hwShiftArmed = null
            }
        }
        val ownershipKey = hwOwnershipKey(event)
        // 归属延续（codex P1-2）：同次按压的 repeat 按首次类别执行——
        // meta/ready/mode 中途变化不换语义。containsKey 区分「未记录」
        // 与「已决定放行」（null 值）——放行记录同样延续放行。
        if (hwKeyOwnership.containsKey(ownershipKey)) {
            return hwDispatchOwned(hwKeyOwnership[ownershipKey], keyCode, event)
        }
        if (hwShortcut(event)) {
            hwKeyOwnership[ownershipKey] = "consumed"
            return true
        }
        val pending = hwPendingSwitch != null
        // 行 1：精确 Ctrl+空格（未 ready 也吞键——R3 统一行为；repeat 已被
        // 归属表的 'toggle'/'consumed' 类别消化，不会重复触发）。
        if (hwIsCtrlSpace(event) && event.repeatCount == 0) {
            hwKeyOwnership[ownershipKey] = "consumed" // repeat 只消费
            if (hwJsReady()) {
                if (pending) hwCache("toggle", 0) else hwFireQuickPairToggle()
            } else {
                Diagnostics.log("hwkey", "toggleSkip notReady")
            }
            return true
        }
        // 行 2（codex P1-3：其余修饰组合先于 pending 缓存旁路——切换在途
        // 时 Ctrl+Backspace/Ctrl+Enter 等宿主快捷键不被吞）。
        if (hwKeyCombo(event)) {
            hwKeyOwnership[ownershipKey] = null
            return passHardwareKeyDown(keyCode, event)
        }
        // 行 3：切换在途——仅文本/控制键缓存（方向键/F/TAB/系统键落原表）。
        val textOrCtrl = keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_SPACE ||
            keyCode == KeyEvent.KEYCODE_ENTER || hwIsPrintable(event)
        if (pending && textOrCtrl) {
            hwKeyOwnership[ownershipKey] = "consumed"
            hwCache(
                when {
                    keyCode == KeyEvent.KEYCODE_DEL -> "backspace"
                    keyCode == KeyEvent.KEYCODE_SPACE -> "space"
                    keyCode == KeyEvent.KEYCODE_ENTER -> "enter"
                    else -> "char"
                },
                if (hwIsPrintable(event)) event.unicodeChar else 0,
            )
            return true
        }
        // 行 4：控制键（SHIFT 允许——Shift+空格仍属文本键）。
        if ((keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_SPACE ||
                keyCode == KeyEvent.KEYCODE_ENTER) && hwCtrlMode() && hwJsReady()
        ) {
            val kind = when (keyCode) {
                KeyEvent.KEYCODE_DEL -> "backspace"
                KeyEvent.KEYCODE_SPACE -> "space"
                else -> "enter"
            }
            hwKeyOwnership[ownershipKey] = kind
            hwEvaluateKey(kind)
            return true
        }
        // 行 5：可打印字符（LOADING 排队不拆词）。
        if (hwIsPrintable(event) && hwCharMode() && hwJsReady()) {
            hwKeyOwnership[ownershipKey] = "char"
            hwEvaluateChar(event.unicodeChar)
            return true
        }
        // 行 6：其余（放行记录 null，repeat 同放行）。
        hwKeyOwnership[ownershipKey] = null
        return passHardwareKeyDown(keyCode, event)
    }

    private fun passHardwareKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!KeyEvent.isModifierKey(keyCode)) coordinator.onUntrackedEditorMutation()
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val set = hwPressedKeys[event.deviceId]
        if (set?.remove(keyCode) == true) {
            if (toolDevice == event.deviceId) hideToolNumbers()
            if (voiceDevice == event.deviceId) finishVoiceChord(event.isCanceled)
        }
        // Shift 单按触发：武装命中（同设备+同 downTime+600ms 窗+集合空+
        // 非 CANCEL——取消事件解除武装不触发，codex P2-13）。
        val armed = hwShiftArmed
        if ((keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) && armed != null) {
            hwShiftArmed = null
            val inWindow = android.os.SystemClock.elapsedRealtime() - armed.third < 600
            if (!event.isCanceled && armed.first == event.deviceId && armed.second == event.downTime &&
                (set?.isEmpty() == true) && inWindow && hwJsReady()
            ) {
                if (hwPendingSwitch != null) hwCache("toggle", 0) else hwFireQuickPairToggle()
                // Shift UP 本身不消费（codex P2-13：宿主收完整 DOWN/UP 对；
                // 切换动作已由 native 侧 evaluate 执行，无需消费 UP）。仍要
                // 清归属表（null 表项按 downTime 键积累=泄漏，复审 P2-13）。
                hwKeyOwnership.remove(hwOwnershipKey(event))
                return super.onKeyUp(keyCode, event)
            }
        }
        if (event.isCanceled) {
            // 取消 UP 清归属（design §5.2）；已认领的按压仍消费 UP——
            // 取消只禁止动作，不把归属改放行（codex 复审 P2-13 残余：
            // 宿主只收 UP 没有 DOWN 违背整次按压归属）。
            val owned = hwKeyOwnership.remove(hwOwnershipKey(event))
            return if (owned != null) true else super.onKeyUp(keyCode, event)
        }
        // 归属表：DOWN 已认领的按压，UP 同归属消费。
        val owned = hwKeyOwnership.remove(hwOwnershipKey(event))
        return if (owned != null) true else super.onKeyUp(keyCode, event)
    }

    /** #H 生命周期清理（design §5.2）：输入会话边界/销毁清全部硬键状态。
     *  不提交组合——隐藏视图/切走 IME 的组合保留策略与现状一致。
     *  （#92b 的 clearArm=false 例外随 DIRECT 自动收窗机制一并移除。） */
    private fun hwClearKeyState() {
        hideToolNumbers()
        if (voiceDevice != null) finishVoiceChord(cancel = true)
        hwKeyOwnership.clear()
        hwPressedKeys.clear()
        hwShiftArmed = null
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // 收起取证：旋转/分屏/折叠态变化会走窗口重建路径，先留痕再重建。
        Diagnostics.log("ui", "configChange ori=${newConfig.orientation} " +
            "screenLayout=${newConfig.screenLayout and android.content.res.Configuration.SCREENLAYOUT_SIZE_MASK}")
        main.post {
 // Each orientation keeps its own height.
            keyboardHeightOverride = storedKeyboardHeight()
            (keyboardView?.parent as? View)?.requestLayout()
            // #39 旋转切换导航条隐藏/恢复。#57：旋转走窗口重建路径，
            // 铺满策略（decorFits/cutout）一并重放——重建后的新 Window
            // 不带旧设置（codex #57 定位：重放时机缺旋转一环）。
            applyLandscapeNavBars()
            assertCutoutMode()
            // 物理键盘插拔走 configuration 变化：外挂会话让位/恢复 26 键，
            // 键面与 schema 必须同步重建。
            if (refreshSessionConfig()) rebuildSessionForConfig()
            pushBridgeHello()
            pushState()
        }
    }

    private fun pushBridgeHello() {
        installBottomInsetWatcher()
        // 联想开着就趁 hello 预热 bigram 表（后台线程，不占输入链路）
        if (readAssociation(this)) {
            com.feelime.ime.engine.AssociationStore.prewarm(this)
        }
        val landscape =
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        // 键面数据只认会话实际 schema：外挂会话真正建起来、且与当前选中
        // 的键盘/方案一致时才下发 rows；安装失败、降级、物理键盘让位时
        // 键面回落 26，和引擎同一个真相。
        val sessionAddon = com.feelime.ime.engine.KeyboardCatalog.addonForSession(
            this,
            coordinator.currentKeyboardId,
            coordinator.sessionSchemaId,
        )
        // v2 直出包没有 schema/引擎产物，身份本身就是会话依据；Direct
        // 会话同步起跑（不 warmup），只需核对当前选中与模式。
        val directAddon = com.feelime.ime.engine.KeyboardCatalog
            .addonId(coordinator.currentKeyboardId)
            ?.let { com.feelime.ime.engine.KeyboardAddonStore.find(this, it) }
            ?.takeIf { addon ->
                addon.formatVersion == com.feelime.ime.engine.DirectKeyboardLayout.FORMAT_VERSION &&
                    coordinator.currentKeyboardId == "addon:${addon.id}" &&
                    addon.inputMode == coordinator.currentMode
            }
        val faceAddon = directAddon ?: sessionAddon?.takeIf { addon ->
            // 会话还在异步预热时不下发外挂键面：键面必须等引擎真的
            // 建在该 schema 上（LOADING 阶段键面先行的假候选回归）。
            !coordinator.engineWarming &&
                coordinator.currentKeyboardId == "addon:${addon.id}" &&
                addon.inputMode == coordinator.currentMode &&
                com.feelime.ime.engine.KeyboardAddonStore.ownsSchema(
                    addon, coordinator.sessionSchemaId)
        }
        val keyboardPayload = faceAddon?.let { addon ->
            JSONObject()
                .put("id", "addon:${addon.id}")
                .put("name", JSONObject().put("zh", addon.nameZh).put("en", addon.nameEn))
                .put("short", JSONObject().put("zh", addon.shortZh).put("en", addon.shortEn))
                .put("rows", addon.rows)
                .put("alts", org.json.JSONObject(addon.alts as Map<*, *>))
                .put("keyOptions", addon.keyOptions)
                .put("inputMode", addon.inputMode.wireName)
                .put("schemes", JSONArray(addon.variants.keys.toList()))
                .put("formatVersion", addon.formatVersion)
                // 点选固化的拼写前缀：v3 用大写 X（不在任何分组代表码里），
                // 有自编译变体的 v1 包沿用 vv。v1 builtin（26 键重排，
                // 引用原 schema）没有别名，明确不下发——键面/展开列据此
                // 关闭点选通道，不能把 vv 打进普通全拼。
                .apply {
                    com.feelime.ime.engine.DeclarativeKeyboard.pickPrefix(addon, coordinator.sessionSchemaId)
                        ?.let { put("pickPrefix", it) }
                }
        } ?: JSONObject.NULL
        val keyboardCatalogNow = com.feelime.ime.engine.KeyboardCatalog
            .catalogJson(this, coordinator.currentKeyboardId)
        lastHelloKeyboardId =
            faceAddon?.let { "addon:${it.id}" } ?: coordinator.currentMode.wireName
        val payload = JSONObject()
            .put("nativeApiVersion", NATIVE_API_VERSION)
            .put("capabilities", JSONArray(CAPABILITIES.toList()))
            .put("touchDiagnostics", Diagnostics.isRecording())
            .put("theme", systemTheme())
            .put("uiLanguage", UiLanguage.choice(this))
            .put("uiLocale", UiLanguage.locale(this))
            // 全拼模糊掩码：v3 分组 prism 按模糊 base 投影，键盘左列的
            // 音节索引必须按同一套派生展开（静态严格表会漏边）。
            .put("fuzzyMask", com.feelime.ime.engine.FuzzyPinyin.mask(this))
            .put("orientation", if (landscape) "landscape" else "portrait")
            // Content stays above the system navigation/gesture area in
            // either orientation; the native view carries the extra space.
            .put("safeBottom", (safeBottomSnapshot() / resources.displayMetrics.density).toInt())
 // The transparent popup band above the keyboard.
            .put("floatBand", (floatBandPx() / resources.displayMetrics.density).toInt())
            .put("heightDefault", (minOf(dp(272), if (landscape) landscapeCeilPx()
                else (realHeightPixels() * 45) / 100) /
                resources.displayMetrics.density).toInt())
            // 高度真相源（round-6）：native pref 是唯一事实，hello 下发
            // 当前方向的已存高度（css px）——JS 的 localStorage 镜像在
            // force-stop 丢写后会与 pref 分裂（真机实录），读取一律以
            // native 为准，localStorage 仅作旧包兜底。
            .put(
                "storedKbHeight",
                (storedKeyboardHeight() / resources.displayMetrics.density).toInt(),
            )
            // The height-card drag range must follow the REAL screen
            // ceiling (same formula as setKeyboardHeight's clamp). The WebView's
            // own innerHeight rides the keyboard (band + keys), so deriving the
            // range there pinned the thumb at an end on open (landscape: below
            // min).
            .put(
                "heightFloor",
                // round-6: portrait floor 对齐手写内容下限（chrome+96≈226），
                // 拼音/手写能调到的最小值一致，切换不跳高度。
                if (landscape) 170 else 226,
            )
            .put(
                "heightCeil",
                (
                    (
                        if (landscape) landscapeCeilPx()
                        else (realHeightPixels() * 45) / 100
                    ) / resources.displayMetrics.density
                ).toInt(),
            )
            .put("pageGenerationToken", pageToken)
            // #H 硬键盘展开状态与形态档位（design §5/§7）。
            .put("hardwareKeyboard", hwKeyboardAttached())
            .put("hwkbForm", com.feelime.ime.readHwkbForm(this))
            .put("quickSwitchPolicy", com.feelime.ime.readQuickSwitchPolicy(this))
            .put("quickReturnMode", com.feelime.ime.readQuickReturnMode(this))
            // #H 会话代数（P1-1）：JS 队列/桥调用携带的 gen 基准——
            // 重载/换页后 JS 以此初始化，旧 gen 的在途请求一律终检丢弃。
            .put("hwGen", hwInputGeneration)
            // #H 水位起点（P1-7 复审收口）：取 native 已见过的最大 hw
            // seq（含在途未完成的）——只给完成水位会撞「旧页 seq=101
            // 在途、新页首条又分到 101」的复用，旧回声伪解除新页屏障。
            .put("hwSeqBase", coordinator.hwSeqCeiling)
            .put("mode", coordinator.currentMode.wireName)
            // #81 符号词手动位次（词面→1-9）与词频排序总开关：真相源
            // CustomPhraseStore json，rank 不进引擎 txt（引擎侧 quality
            // 悬崖，位置只能渲染层控制），随 hello 下发键盘页。
            .apply {
                // hello 必须无写副作用（可能落在备份换目录的窗口里）。
                val phraseState = com.feelime.ime.engine.CustomPhraseStore.snapshot(this@FeelimeService)
                put("symbolRanks", org.json.JSONObject().apply {
                    phraseState.symbolRanks.forEach { (text, rank) -> put(text, rank) }
                })
                // #107 声明表（columns 含 rank）的全词面 rank 词面集合。
                put("rankAll", org.json.JSONArray().apply {
                    phraseState.rankAll.forEach { put(it) }
                })
                put("symbolFreqSort", phraseState.symbolFreqSort)
            }
            .put("dpScheme", com.feelime.ime.engine.DoublePinyinScheme.resolve(this))
            // Degraded-engine state survives WebView rebuilds via hello
            // (mode-fallback §2.1); hello NEVER fires the toast itself.
            .put("degraded", coordinator.engineDegrade != null)
            .put("failedMode", coordinator.engineDegrade?.failedMode?.wireName ?: "")
            .put("degradeReason", coordinator.engineDegrade?.reason?.name ?: "")
            .put("degradeSeq", coordinator.engineDegrade?.seq ?: 0L)
            .put("warming", coordinator.engineWarming)
            // Keyboard-side preference values (mode-fallback §3/§4). dp == CSS
            // px inside this WebView; numbers pass through as-is.
            .put("bottomPad", bottomPadDp())
            .put("scrubSpeed", feelScrubSpeed())
            .put("flickSwap", readFlickSwap(this))
            .put("doubleShiftLock", readDoubleShiftLock(this))
            .put("holdMs", feelHoldMs())
            .put("popupSnap", feelPopupSnap())
            .put("candidateFont", candidateFont())
            .put("keycapFont", keycapFont())
            // 用户字体（issue #70）：digest 为空 = 未导入/文件丢失（键盘页
            // 回落系统字体栈）。二进制经 /keyboard/fonts/<digest>/ 路由按需
            // 加载，不进 hello（payload 体积与 CSP 两侧都不允许）。
            .put("userFontDigest", KeyboardFontStore.current(this)?.digest ?: "")
            .put("preeditFont", preeditFont())
            .put("preeditBold", readPreeditBold(this))
            .put("oneHand", readOneHand(this))
            .put("oneHandPad", readOneHandPad(this))
            .put("oneHandSide", readOneHandSide(this))
            .put("sideContent", readSideContent(this))
            .put("bgImageLight", BackgroundImageStore.url(this, "light"))
            .put("bgImageDark", BackgroundImageStore.url(this, "dark"))
            .put("bgImageLightSource", readBgImageSource(this, "light"))
            .put("bgImageDarkSource", readBgImageSource(this, "dark"))
            .put("keyOpacity", readKeyOpacity(this))
            .put("keyBubble", readKeyBubble(this))
            .put("keyShadow", readKeyShadow(this))
            .put("pinyinLowercase", readPinyinLowercase(this))
            .put("pairedSymbols", readPairedSymbols(this))
            .put("pairedCn", readPairedSymbolsCn(this))
            .put("pairedEn", readPairedSymbolsEn(this))
            .put("cnEnComposingGuard", readCnEnComposingGuard(this))
            .put("preeditScrub", com.feelime.ime.readPreeditScrub(this))
            .put("bottomSymSplit", com.feelime.ime.readBottomSymSplit(this))
            .apply { InputExperiencePrefs.writeState(this, this@FeelimeService) }
            .put("symbolCategories", CustomKeysStore(this).symbolCategories())
            .put("bubbleLinger", readBubbleLinger(this))
            .put("toastMs", readToastMs(this))
            // #39 横屏三级页三项 + 挖孔安全区实测值（css px，竖屏恒 0）。
            // safeSide 只有横屏需要（SHORT_EDGES 铺进挖孔区后键区让位用），
            // 与安全区开关分开下发：开关管要不要让，insets 管让多少。
            .put("landscapeSafeArea", com.feelime.ime.readLandscapeSafeArea(this))
            .put("landscapeCeil", com.feelime.ime.readLandscapeCeilPct(this))
            .put("landscapeOpacity", com.feelime.ime.readLandscapeOpacity(this))
            .put("floatingOpacity", readFloatingOpacity(this))
            .put("voiceButtonOpacity", readVoiceButtonOpacity(this))
            .apply {
                val sides = safeSideInsetsCss()
                put("safeSideL", sides.first)
                put("safeSideR", sides.second)
            }
            .put("themeMode", readThemeMode(this))
            .put("themePreset", readThemePreset(this))
            .put("themeHue", readThemeHue(this))
            .put("themeSat", readThemeSat(this))
            .put("englishPos", readEnglishPos(this))
            .put("keyHue", readKeyHue(this))
            .put("keySat", readKeySat(this))
            .put("themeL", readThemeL(this))
            .put("keyL", readKeyL(this))
            .put("toolbarLayout", readToolbarLayout(this))
            // 键盘身份与目录：菜单/快捷对/键面都按 id 对齐。`keyboard`
            // 只在外挂会话真正生效时携带 rows，否则为 null（26 键面）。
            .put("keyboardId", coordinator.currentKeyboardId)
            .put("keyboards", keyboardCatalogNow)
            .put("keyboard", keyboardPayload)
            .put("spaceHoldTap", readSpaceHoldTap(this))
            .put("voiceOnSpace", readVoiceOnSpace(this))
            .put("associationOn", readAssociation(this))
            .put("backspaceAssocOn", readBackspaceAssoc(this))
            .put("wxSlashOn", readWxSlash(this))
            .put("dynamicDateTimeOn", readDynamicDateTime(this))
            // 按键反馈开关（issue #5 问题 2）也进 hello：快捷设置方块的
            // 开/关状态要跟原生偏好走（设置页改动同样经这里回读）。
            .put("keySound", readKeySoundEnabled(this))
            .put("keyHaptic", readKeyHapticEnabled(this))
            // 语音就绪震动（公众号 NULL，默认关）：JS 在 loading→listening
            // 转换时回敲本桥。
            .put("voiceReadyHaptic", readVoiceReadyHapticEnabled(this))
            .put(
                "engineDataReady",
                JSONObject().apply {
                    // #20 flypy 是 strictReady：未导入码表时 hello 仍带
                    // 字段（false），菜单不出入口；导入完成的换装广播会
                    // 重推 hello 使其变可用。
                    listOf("pinyin", "double-pinyin", "t9", "stroke", "flypy", "handwriting", "japanese", "french", "russian").forEach { mode ->
                        put(mode, engineDataReady(mode))
                    }
                },
            )
        Diagnostics.noteLiveState(
            "mode=${coordinator.currentMode.wireName} " +
                "degraded=${coordinator.engineDegrade != null} warming=${coordinator.engineWarming} " +
                "visRepairs=$visibilityRepairs " +
                "pkg=${currentInputEditorInfo?.packageName}",
        )
        Diagnostics.log("bridge", "helloPushed view=${System.identityHashCode(keyboardView)}")
        evaluate("window.Feelime && window.Feelime.onBridgeHello && window.Feelime.onBridgeHello($payload)")
    }

    private fun pushEditorInfo() {
        if (!pageReady) return // keyboardReady 会补发，避免在画布能力确认前先排一次版。
        val info = currentInputEditorInfo
        val keyboardForm = !hwCandidatesFormActive()
        val fieldClass = (info?.inputType ?: 0) and InputType.TYPE_MASK_CLASS
        val numeric = keyboardForm && (fieldClass == InputType.TYPE_CLASS_NUMBER || fieldClass == InputType.TYPE_CLASS_PHONE) &&
            InputExperiencePrefs.enabled(this, "autoNumpad")
        val voicePreferred = info != null && keyboardForm && !numeric && readVoiceFirst(this)
        val canvas = supportsVoiceCanvas && voicePreferred && !isSensitiveEditor(info)
        val view = keyboardView ?: return
        val fresh = presentedViewId != voiceViewId
        if (fresh || canvas != voiceCanvas) {
            if (fresh && (canvas || voiceCanvas)) view.alpha = 0f
            presentedViewId = voiceViewId
            if (canvas) clearInline()
            voiceCanvas = canvas
            if (canvas && fresh) {
                floatingActive = true
                floatingRect = null
                applyChromeColor()
            }
            inputViewHost?.requestLayout()
        }
        val payload = JSONObject()
            .put("inputType", info?.inputType ?: 0)
            .put("imeOptions", info?.imeOptions ?: 0)
            .put("packageName", info?.packageName ?: "")
            .put("voiceFirst", voicePreferred)
            .put("autoNumpad", numeric)
            .put("dockHeight", dockHeightCss())
            .put("voiceViewId", voiceViewId)
            .put("correctionGeneration", hwInputGeneration)
            .put("sensitive", isSensitiveEditor(info))
            .put("terminalLike", isTerminalLikeEditor(info))
        Diagnostics.log(
            "editor",
            "pkg=${info?.packageName} inputType=0x${Integer.toHexString(info?.inputType ?: 0)} " +
                "imeOptions=0x${Integer.toHexString(info?.imeOptions ?: 0)}",
        )
        val script = "window.Feelime && window.Feelime.onEditorInfo($payload)"
        if (view.alpha == 1f) {
            evaluate(script)
            return
        }
        // evaluateJavascript 返回时可能仍在显示上一帧。等合成器确认新内容可画。
        val id = voiceViewId
        view.evaluateJavascript(script) {
            view.postVisualStateCallback(id, object : android.webkit.WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (view === keyboardView && requestId == voiceViewId) view.alpha = 1f
                }
            })
        }
    }

    private fun pushClipboardNotice(suggest: Boolean, refreshPanel: Boolean = false) {
        if (!pageReady) return
        if (!clipboardPreviewSupported) {
            pushClipboard(suggest)
            return
        }
        val sensitive = isSensitiveEditor()
        val item = if (suggest && !sensitive && InputExperiencePrefs.enabled(this, "clipboardSuggestion"))
            clipboardStore.takeSuggestion() else null
        val payload = JSONObject()
        if (sensitive) {
            payload.put("items", JSONArray()).put("privateClip", clipboardStore.hasPrivateClip(true)).put("canUndo", false).put("suggestion", JSONObject.NULL)
        } else {
            if (refreshPanel) payload.put("refreshPanel", true)
            if (item == null && (refreshPanel || clipboardStore.hasPrivateClip())) payload.put("suggestion", JSONObject.NULL)
            if (item != null) {
                val count = item.text.codePointCount(0, item.text.length)
                if (count <= InputExperiencePrefs.PASTE_CODE_POINTS) {
                    val end = item.text.offsetByCodePoints(0, minOf(60, count))
                    payload.put("suggestion", JSONObject().put("id", item.id).put("preview", item.text.substring(0, end)))
                } else {
                    payload.put("suggestion", JSONObject.NULL)
                }
            }
        }
        if (payload.length() > 0)
            evaluate("window.Feelime && window.Feelime.onClipboard && window.Feelime.onClipboard($payload)")
    }

    private fun pushClipboard(suggest: Boolean = false) {
        // Password fields get an empty list: password managers' copied content
        // must not be renderable on screen while a sensitive editor is focused.
        val sensitive = isSensitiveEditor()
        val items = if (sensitive) emptyList() else clipboardStore.items()
        val payload = JSONObject().put(
            "items",
            JSONArray().apply {
                items.forEach { item ->
                    put(JSONObject().put("id", item.id).put("time", item.time).put("text", item.text))
                }
            },
        )
        payload.put("privateClip", clipboardStore.hasPrivateClip(sensitive))
        payload.put("canUndo", !sensitive && clipboardStore.canUndo())
        if (suggest && pageReady) {
            val item = if (!sensitive && InputExperiencePrefs.enabled(this, "clipboardSuggestion")) clipboardStore.takeSuggestion() else null
            if (item != null) payload.put("suggestion",
                JSONObject().put("id", item.id).put("time", item.time).put("text", item.text))
        }
        evaluate("window.Feelime && window.Feelime.onClipboard && window.Feelime.onClipboard($payload)")
    }

    private fun pushFavorites() {
        val payload = JSONObject().put(
            "items",
            JSONArray().apply {
                favoritesStore.items().forEach { item ->
                    put(JSONObject().put("id", item.id).put("time", item.time)
                        .put("private", item.privateHint != null).put("hint", item.privateHint)
                        .put("text", if (item.privateHint == null) item.text else "").put("code", item.code).put("rank", item.rank))
                }
            },
        )
        evaluate("window.Feelime && window.Feelime.onFavorites && window.Feelime.onFavorites($payload)")
    }

    private fun pushState(
        message: String? = null,
        partial: String? = null,
        messageCode: String? = null,
    ) {
        when (messageCode) {
            "MIC_PERMISSION_REQUESTED", "MIC_PERMISSION_REQUIRED", "NO_EDITOR", "SENSITIVE_EDITOR" ->
                Diagnostics.log("asr", "stage=START code=$messageCode")
        }
        val payload = JSONObject()
            .put("state", state.wireName)
            .put("uiLanguage", UiLanguage.choice(this))
            .put("uiLocale", UiLanguage.locale(this))
            .put("messageCode", messageCode ?: "")
            .put("message", message ?: "")
            .put("partial", partial ?: currentPartial)
            .put("level", level.toDouble())
        evaluate("window.Feelime && window.Feelime.onNativeState($payload)")
    }

    private fun evaluate(script: String) = onMain {
        keyboardView?.evaluateJavascript(script, null)
    }

    /** #85 手势路由：面板输入（键盘页）与设置页输入框（同进程
     *  WebView，ImeSettingsChannel）直连页面 JS。这两处的文字都在
     *  自家 WebView 里，宿主 IC 路径两头不对——Chromium IC 的文本
     *  查询不回（先卡秒级再退化为 DEL 连发 48 条 evaluate），恢复
     *  回落 Ctrl+Z 键事件在浏览器里一次只撤一个字符。返回 false =
     *  普通宿主，走协调器。 */
    private fun keyboardVersionAtLeast(version: String, major: Int, minor: Int, patch: Int): Boolean {
        // 严格解析：段数必须恰为 3 且全为整数——mapNotNull 会吞掉非法
        // 段造成 3.x.73.79 之类被误收（codex 复审 P2）。
        val raw = version.split('.')
        if (raw.size != 3) return false
        val parts = raw.map { it.toIntOrNull() ?: return false }
        return (parts[0] > major) || (parts[0] == major && parts[1] > minor) ||
            (parts[0] == major && parts[1] == minor && parts[2] >= patch)
    }

    private fun routeImeGesture(handler: String): Boolean {
        if (panelInputActive) {
            // 能力协商：未声明 ime-gesture-v1 的旧键盘（热更残留混搭）
            // 没有处理器，路由只会吞手势——回落宿主路径保持旧行为。
            if (!panelGestureSupported) return false
            val payload = JSONObject().put("session", panelSession)
            evaluate("window.Feelime && window.Feelime.onImeGesture$handler && window.Feelime.onImeGesture$handler($payload)")
            return true
        }
        val settingsEvaluate = ImeSettingsChannel.evaluate ?: return false
        if (!ImeSettingsChannel.inputFocused || !ImeSettingsChannel.gestureCapable) return false
        settingsEvaluate("window.Feelime && window.Feelime.onImeGesture$handler && window.Feelime.onImeGesture$handler()")
        return true
    }

    /** 推送/清空联想词（docs/design/association.md §3）。 */
    private fun requestAssociation(committed: String) {
        val request = ++associationGeneration
        val input = coordinator.userInputGeneration
        val editor = inputConnectionGeneration
        val panel = panelRouteGeneration
        cancelAssociation?.invoke()
        cancelAssociation = com.feelime.ime.engine.AssociationStore.nextAsync(applicationContext, committed) { words ->
            main.post {
                if (request == associationGeneration && input == coordinator.userInputGeneration &&
                    editor == inputConnectionGeneration &&
                    panel == panelRouteGeneration && readAssociation(applicationContext) &&
                    !panelInputActive && keyboardView != null
                ) pushAssoc(words)
            }
        }
    }

    private fun pushAssoc(words: List<String>) {
        val payload = JSONObject().put("words", JSONArray(words))
        evaluate("window.Feelime && window.Feelime.onAssoc && window.Feelime.onAssoc($payload)")
    }

    private fun clearAssociation() {
        associationContextGeneration += 1
        associationGeneration += 1
        cancelAssociation?.invoke()
        cancelAssociation = null
        pushAssoc(emptyList())
    }

    /** Redirect editor writes into the focused panel input . */
    private fun panelCommit(text: String) {
        val payload = JSONObject().put("text", text).put("session", panelSession)
        evaluate("window.Feelime && window.Feelime.onPanelCommit && window.Feelime.onPanelCommit($payload)")
    }

    private fun panelDelete(count: Int = 1) {
        val payload = JSONObject().put("count", count).put("session", panelSession)
        evaluate("window.Feelime && window.Feelime.onPanelDelete && window.Feelime.onPanelDelete($payload)")
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    // #12 取证七期：原生帧时钟计数（Choreographer 每帧+1），2.5s 打一次
    // delta——JS raf=0 而 nativeFrames>0 = 原生还在产帧、Chromium 帧源被
    // 断（IsClientVisible 假阴性实锤）；两边都 0 = 窗口整体不可见（正常
    // 隐藏）。几何快照捎带在同一节拍里。
    // codex 终审 P1 收口：探针只在诊断开启时续订——doFrame/run 见
    // isRecording=false 即自熄（隐藏 IME 不再被每帧唤醒）；每次键盘
    // 弹出重臂一次（诊断中途开启后下一次弹出即恢复采样）。
    private var choreoFrames = 0L
    private var choreoLast = 0L
    private val choreoTick = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(timeNanos: Long) {
            choreoFrames += 1
            if (Diagnostics.isRecording()) {
                android.view.Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }
    private val uiSampler = object : Runnable {
        override fun run() {
            if (!Diagnostics.isRecording()) return
            val delta = choreoFrames - choreoLast
            choreoLast = choreoFrames
            val web = keyboardView
            val geom = if (web != null) {
                val w = IntArray(2); web.getLocationOnScreen(w)
                " web=[${w[0]},${w[1]},${w[0] + web.width},${w[1] + web.height}]"
            } else " web=null"
            Diagnostics.log("ui", "nativeFrames=$delta$geom")
            main.postDelayed(this, 2500)
        }
    }

    /** 诊断开启时（重）臂帧探针；关闭态调用无副作用（循环自行熄灭）。 */
    private fun armUiProbes() {
        if (!Diagnostics.isRecording()) return
        android.view.Choreographer.getInstance().removeFrameCallback(choreoTick)
        android.view.Choreographer.getInstance().postFrameCallback(choreoTick)
        main.removeCallbacks(uiSampler)
        main.post(uiSampler)
    }

    private fun renderVoiceText(session: VoiceSession) {
        if (!session.streamToEditor) {
            // Unknown non-empty selections are deliberately buffered. The
            // normal stop commits into the still-live selection; cancellation
            // performs no editor write at all.
            composing = false
            return
        }
        val connection = currentInputConnection ?: return
        if (session.text.isEmpty()) {
            // Do not touch a pre-existing selection before the recognizer has
            // produced its first non-empty text. Once this session owns a
            // span, an empty update is allowed to clear that span while
            // retaining the ownership needed for cancellation rollback.
            if (!session.composingApplied) {
                composing = false
                return
            }
            coordinator.onUntrackedEditorMutation()
            connection.setComposingText("", 1)
            composing = false
            return
        }
        coordinator.onUntrackedEditorMutation()
        connection.setComposingText(session.text, 1)
        if (session.text.isNotEmpty()) session.composingApplied = true
        composing = session.text.isNotEmpty()
    }

    private fun commitVoiceSession(session: VoiceSession) {
        if (session.text.isBlank()) {
            Diagnostics.log("asr", "stage=EDITOR code=EMPTY_RESULT")
            // A recognizer may retract a partial without producing a final.
            // If that partial had replaced a selection, restore it before
            // ending the otherwise empty session.
            if (session.streamToEditor && session.composingApplied) {
                rollbackVoiceSession(session)
            }
            return
        }
        val connection = currentInputConnection
        if (connection == null) {
            Diagnostics.log("asr", "stage=EDITOR code=NO_CONNECTION")
            return
        }
        val accepted = if (session.streamToEditor && session.composingApplied) {
            connection.finishComposingText()
        } else {
            // Buffered sessions retain the original selection until normal
            // stop, so this single commit replaces it atomically.
            coordinator.onUntrackedEditorMutation()
            connection.commitText(session.text, 1)
        }
        Diagnostics.log("asr", if (accepted) "stage=EDITOR code=ACCEPTED" else "stage=EDITOR code=REJECTED")
        // #41 字数统计：语音正常落定（流式 finish 或缓冲 commit）计
        // session.text；rollback 分支在上面提前 return，天然不计。
        InputStats.record(this, session.text)
    }

    private fun rollbackVoiceSession(session: VoiceSession) {
        if (!session.streamToEditor || !session.composingApplied) return
        val connection = currentInputConnection ?: return
        coordinator.onUntrackedEditorMutation()
        connection.setComposingText("", 1)
        connection.finishComposingText()
        // setComposingText replaced the selection. Put the exact selected
        // text back only after the temporary span has been cleared.
        session.originalSelection?.takeIf { it.isNotEmpty() }?.let {
            connection.commitText(it, 1)
        }
        session.composingApplied = false
        composing = false
    }

    override fun onLoading() = onMain {
        if (!acceptAsrResults) return@onMain
        state = VoiceState.LOADING
        pushState()
    }

    override fun onListening() = onMain {
        if (!acceptAsrResults) return@onMain
        state = VoiceState.LISTENING
        pushState()
    }

    override fun onPartial(text: String) = onMain {
        val session = voiceSession ?: return@onMain
        if (!acceptAsrResults || session.cancelled ||
            session.editorGeneration != inputConnectionGeneration
        ) return@onMain
        if (currentPartial == text && session.text == session.finalizedText + text) return@onMain
        session.text = session.finalizedText + text
        currentPartial = text
        renderVoiceText(session)
        pushState(partial = text)
    }

    override fun onFinal(text: String) = onMain {
        val session = voiceSession ?: return@onMain
        if (!acceptAsrResults || session.cancelled ||
            session.editorGeneration != inputConnectionGeneration || text.isBlank()
        ) return@onMain
        session.finalizedText += text
        session.text = session.finalizedText
        renderVoiceText(session)
        currentPartial = ""
        pushState(partial = "")
    }

    override fun onLevel(level: Float) = onMain {
        this.level = level
        if (acceptAsrResults && state == VoiceState.LISTENING) {
            evaluate("window.Feelime && window.Feelime.onVoiceLevel && window.Feelime.onVoiceLevel(${level.toDouble()})")
        }
    }

    override fun onStopped() = onMain {
        val session = voiceSession
        val cancelled = voiceCancelRequested || session?.cancelled == true || !acceptAsrResults
        if (session != null && session.editorGeneration == inputConnectionGeneration) {
            if (cancelled) rollbackVoiceSession(session) else commitVoiceSession(session)
        }
        composing = false
        acceptAsrResults = false
        currentPartial = ""
        level = 0f
        voiceSession = null
        voiceStartPending = false
        voiceCancelRequested = false
        state = VoiceState.IDLE
        if (session == null || session.editorGeneration == inputConnectionGeneration) {
            coordinator.endVoiceSession()
        }
        pushState()
    }

    private fun showMissingModel() {
        val token = keyboardView?.windowToken ?: return
        modelDialog?.dismiss()
        val dialog = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(t(this, "请先下载语音模型", "Download speech models"))
            .setMessage(t(this,
                "请在「语音识别」中选择识别模式并下载对应模型。\n\n旧机型或内存较小的设备建议选「仅整句」。\n\n较新或内存充足的设备可以试试「流式＋整句」，边说边出字，结束后再整句校正。",
                "Choose a recognition mode and download its models in Speech recognition.\n\nFor older devices or limited memory, choose Sentence only.\n\nFor newer devices or more memory, try Streaming + sentence for live text and final corrections."))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(t(this, "去下载", "Open settings")) { _, _ -> openSetup("asrMode") }
            .create()
        dialog.window?.apply {
            attributes = attributes.apply { this.token = token }
            setType(android.view.WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        }
        dialog.setOnDismissListener { if (modelDialog === dialog) modelDialog = null }
        try {
            dialog.show()
            modelDialog = dialog
        } catch (_: android.view.WindowManager.BadTokenException) {
            // The editor closed before WindowManager attached the dialog.
        }
    }

    override fun onError(message: String, missingModel: Boolean) = onMain {
        val session = voiceSession
        val cancelled = voiceCancelRequested || session?.cancelled == true || !acceptAsrResults
        if (session != null && session.editorGeneration == inputConnectionGeneration) {
            if (cancelled) rollbackVoiceSession(session) else commitVoiceSession(session)
        }
        composing = false
        acceptAsrResults = false
        currentPartial = ""
        level = 0f
        voiceSession = null
        voiceStartPending = false
        voiceCancelRequested = false
        state = VoiceState.ERROR
        if (session == null || session.editorGeneration == inputConnectionGeneration) {
            coordinator.endVoiceSession()
        }
        if (missingModel) {
            state = VoiceState.IDLE
            pushState()
            if (!cancelled && isInputViewShown) showMissingModel()
            return@onMain
        }
        val english = when {
            message.contains("热词词表校验失败") -> "Hotword vocabulary is damaged. Reinstall the app."
            message.contains("模型与热词词表不匹配") -> "Speech model and hotword vocabulary do not match. Download the speech model again."
            message.contains("无法准备语音热词词表") -> "Could not prepare the speech hotword vocabulary."
            message.contains("热词含不支持的分隔符") -> "A hotword contains an unsupported separator. Enter words only."
            message.contains("热词含语音模型不支持的字符") -> "A hotword contains characters unsupported by the speech model."
            message.contains("行热词为空或过长") -> "A hotword is empty or too long."
            message.startsWith("热词最多") -> "Enter at most 50 hotwords."
            else -> message
        }
        pushState(message = t(this, message, english), messageCode = "ASR_ERROR")
    }

    /** 手写识别回调（design/handwriting.md §3）：后台线程 → 主线程推送。
     *  reqId 单调，JS 侧与最新请求不符时丢弃。 */
    override fun onInkResult(reqId: Int, candidates: List<InkCandidate>, error: String?, pageToken: String) {
        // 在调用线程完成校验和 JSON 构造；不能让异步主线程抛出未捕获异常。
        val payload = runCatching { HandwritingInk.resultPayload(reqId, candidates, error) }.getOrElse {
            Diagnostics.log("inkDispatch", "req=$reqId invalid result ${it.javaClass.simpleName}")
            HandwritingInk.resultPayload(reqId, emptyList(), "failed")
        }
        if (InputExperiencePrefs.enabled(this, "inkPinyin")) {
            val list = payload.optJSONArray("candidates")
            for (i in 0 until (list?.length() ?: 0)) {
                val item = list?.optJSONObject(i) ?: continue
                val readings = com.feelime.ime.engine.CustomPhraseStore.autoPinyinCodes(this, item.optString("text"))
                item.put("pinyin", readings.joinToString("/"))
            }
        }
        onMain {
            if (pageToken != this.pageToken || handwritingEngine == null) return@onMain
            evaluate("window.Feelime && window.Feelime.onInkCandidates && window.Feelime.onInkCandidates($payload)")
        }
    }

    private val correctionWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val correctionDictionary by lazy { com.feelime.ime.engine.AdjacentDictionary(applicationContext) }
    @Volatile private var correctionSerial = 0L
    private var correctionInput = ""
    private val correctionContext = com.feelime.ime.engine.CorrectionContext()
    private data class Offer(
        val id: Int, val serial: Long, val epoch: Long, val editor: Long, val generation: Long,
        val raw: String, val mode: InputMode, val result: com.feelime.ime.engine.Correction,
        val history: com.feelime.ime.engine.SelectionHistory?, val end: Int = -1,
    )
    private var correctionOffer: Offer? = null
    private var correctionUndo: Offer? = null
    private val releaseCorrection = Runnable { correctionWorker.execute { correctionDictionary.close() } }

    private fun correctionsAllowed(): Boolean {
        val info = currentInputEditorInfo ?: return false
        return !panelInputActive && state == VoiceState.IDLE && isInputViewShown &&
            InputExperiencePrefs.enabled(this, "adjacentCorrection") &&
            com.feelime.ime.engine.InputSensitivity.allowsPersonalization(info.inputType, info.imeOptions) &&
            info.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            info.inputType and InputType.TYPE_MASK_VARIATION !in setOf(InputType.TYPE_TEXT_VARIATION_URI,
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS) &&
            !isKeyEventCursorEditor(info)
    }

    private fun currentOffer(item: Offer): Boolean =
        item.serial == correctionSerial && item.epoch == coordinator.correctionEpoch() &&
            item.editor == inputConnectionGeneration && item.generation == hwInputGeneration &&
            item.mode == coordinator.currentMode && correctionsAllowed() &&
            (if (item.mode == InputMode.DIRECT) !coordinator.composingLive
             else coordinator.composingLive && correctionInput == item.raw)

    private fun showCorrection(item: Offer) {
        if (!currentOffer(item)) return
        correctionOffer = item
        val result = item.result
        val json = JSONObject().put("id", item.id).put("text", result.text).put("code", result.code)
            .put("first", result.first).put("learned", result.historyKey?.let {
                item.history?.strength(it, result.text)?.let { count -> count > 0 }
            } == true)
        evaluate("window.Feelime && window.Feelime.onCorrection && window.Feelime.onCorrection($json)")
    }

    private fun checkEnglishWord(item: Offer) {
        if (!currentOffer(item)) return
        val connection = currentInputConnection ?: return
        val end = hostSelectionEnd
        if (end < item.raw.length || hostSelectionStart != end) return
        cursorQueryExecutor.execute {
            val ok = runCatching {
                val before = connection.getTextBeforeCursor(item.raw.length + 1, 0)?.toString() ?: return@runCatching false
                val after = connection.getTextAfterCursor(1, 0)?.toString() ?: return@runCatching false
                before.endsWith(item.raw) && (before == item.raw || before.first().isWhitespace() ||
                    before.first() in "([“\"") && after.firstOrNull()?.isLetterOrDigit() != true
            }.getOrDefault(false)
            if (ok) main.post {
                if (hostSelectionStart == end && hostSelectionEnd == end && connection === currentInputConnection)
                    showCorrection(item.copy(end = end))
            }
        }
    }

    private fun replaceEnglish(item: Offer, undo: Boolean): Boolean {
        if (!currentOffer(item) || item.end != hostSelectionStart || item.end != hostSelectionEnd) return false
        val connection = currentInputConnection ?: return false
        val start = item.end - item.raw.length
        if (start < 0 || !connection.beginBatchEdit()) return false
        try {
            if (!connection.setSelection(start, item.end)) return false
            if (!connection.commitText(if (undo) item.raw else item.result.text, 1)) {
                connection.setSelection(item.end, item.end)
                return false
            }
            coordinator.onUntrackedEditorMutation()
            correctionContext.englishReplacement(if (undo) item.raw else item.result.text)
            correctionUndo = if (undo) null else item
            return true
        } finally {
            connection.endBatchEdit()
        }
    }

    inner class ImeBridge {
        @JavascriptInterface
        fun requestCorrection(id: Int, raw: String, neighbors: String, head: String, token: String) =
            guarded(token, limited = true) {
                val mode = coordinator.currentMode
                if (mode !in setOf(InputMode.DIRECT, InputMode.PINYIN, InputMode.DOUBLE_PINYIN) ||
                    !correctionsAllowed() || neighbors.length > 96 || head.length > 64 ||
                    !raw.matches(Regex("[a-zA-Z]{3,32}")) ||
                    (mode != InputMode.DIRECT && (raw != correctionInput || !coordinator.composingLive))) return@guarded
                val taps = runCatching {
                    val list = JSONArray(neighbors)
                    require(list.length() in 1..3)
                    List(list.length()) { i ->
                        val tuple = list.getJSONArray(i)
                        com.feelime.ime.engine.Neighbor(tuple.getInt(0), tuple.getString(1).single(), tuple.getInt(2))
                    }
                }.getOrNull() ?: return@guarded
                val prior = correctionContext.weights()
                val serial = ++correctionSerial
                val epoch = coordinator.correctionEpoch()
                val editor = inputConnectionGeneration
                val generation = hwInputGeneration
                correctionOffer = null
                main.removeCallbacks(releaseCorrection)
                main.postDelayed(releaseCorrection, 60_000L)
                correctionWorker.execute {
                    if (serial != correctionSerial) return@execute
                    val result = runCatching { correctionDictionary.suggest(mode, raw, taps, head, prior) }
                        .getOrNull() ?: return@execute
                    val history = result.historyKey?.let { com.feelime.ime.engine.SelectionStore.open(applicationContext) }
                    val item = Offer(id, serial, epoch, editor, generation, raw, mode, result, history)
                    main.post {
                        if (mode == InputMode.DIRECT) checkEnglishWord(item) else showCorrection(item)
                    }
                }
            }

        @JavascriptInterface
        fun selectCorrection(id: Int, remove: Boolean, token: String) = guarded(token, limited = false) {
            val item = correctionOffer ?: return@guarded
            if (item.id != id || !currentOffer(item)) return@guarded
            correctionOffer = null
            val result = item.result
            val key = result.historyKey
            if (remove) {
                if (key != null) item.history?.remove(key, result.text)
            } else if (item.mode == InputMode.DIRECT) {
                replaceEnglish(item, false)
            } else {
                correctionContext.commit(result.text, false)
                coordinator.commitCorrection(result.text, key?.let { item.history?.prepare(it, result.text) })
            }
        }


        /** JS 侧诊断上报（issue #13 v3）：键盘页的 rAF/timer 双通道心跳
         *  与触摸到达计数。诊断未开启时 Diagnostics.log 自行丢弃，JS 侧
         *  无条件低频上报（2.5s 一条）。token 校验挡掉旧页面/预览 iframe。 */
        @JavascriptInterface
        fun diagEvent(line: String, token: String) {
            if (token != pageToken) return
            Diagnostics.logJs(line)
        }

        @JavascriptInterface
        fun keyboardReady(keyboardVersion: String, minNativeApi: Int, requiredCapabilities: String, token: String) {
            onMain {
                if (token != pageToken) {
                    rejectedCalls += 1
                    return@onMain
                }
                if (keyboardVersion.length > 64 || requiredCapabilities.length > MAX_JSON_CHARS) {
                    rejectedCalls += 1
                    return@onMain
                }
                val required = runCatching {
                    JSONArray(requiredCapabilities).let { array ->
                        (0 until array.length()).map(array::getString)
                    }
                }.getOrDefault(emptyList())
                val compatible = minNativeApi in 1..NATIVE_API_VERSION &&
                    required.all(CAPABILITIES::contains)
                if (compatible) {
                    val firstReady = !pageReady
                    pageReady = true
                    panelComposeSupported = "panel-compose-v1" in required
                    // #85 手势直连按键盘版本判定（≥3.73.79 才有
                    // onImeGesture* 处理器）：不进 REQUIRED——进能力表
                    // 会让新键盘在旧 APK 上整桥拒握手（height-ack 前车
                    // 之鉴）；旧键盘混搭新 APK 走版本门闸回落宿主路径。
                    panelGestureSupported = keyboardVersionAtLeast(keyboardVersion, 3, 73, 79)
                    clipboardPreviewSupported = keyboardVersionAtLeast(keyboardVersion, 3, 74, 5)
                    supportsToolNumbers = keyboardVersionAtLeast(keyboardVersion, 3, 76, 35)
                    supportsVoiceCanvas = keyboardVersionAtLeast(keyboardVersion, 3, 76, 20)
                    // Review P2-1: a fresh page never has a band popup open,
                    // but a hot-update reload can arrive while the OLD page
                    // left overlayOpen=true - the new page would then never
                    // emit setOverlayOpen(false) and the band area would eat
                    // host touches until some popup toggled. Only reset for
                    // a fresh page: same-page inset updates must preserve
                    // the touch region of an already-open card.
                    if (firstReady && overlayOpen) {
                        overlayOpen = false
                        (keyboardView?.parent as? View)?.requestLayout()
                    }
                    // §8.3: cleanup runs only after a successful ready handshake.
                    background.execute {
                        runCatching { KeyboardUpdateCenter.store(this@FeelimeService).onHandshakeComplete() }
                    }
                    pushEditorInfo()
                    if (firstReady && isInputViewShown) pushClipboardNotice(suggest = true)
                    // #H（design §5.4，codex 评审 P1-8）：重推缓存的最后
                    // 一次引擎状态——无副作用的快照，不重放 commit；JS
                    // 收到后驱动 reportHwKeys（首个有效 state 后才接管）。
                    lastStatePayloadJson?.let { cached ->
                        evaluate("window.Feelime && window.Feelime.onEngineState && window.Feelime.onEngineState($cached)")
                    }
                } else {
                    keyboardView?.alpha = 1f
                    rejectedCalls += 1
                }
            }
        }

        @JavascriptInterface
        fun key(char: String, token: String) = guarded(token, limited = false) {
            stopTypewriterForUserAction()
            if (char.length > MAX_JSON_CHARS || char.codePointCount(0, char.length) != 1) {
                rejectedCalls += 1
                return@guarded
            }
            // 目录内的左符号走 key 通道=键盘侧成对门闸没放行（组合中或
            // 开关状态不同步）。留痕，方便对现场（2026-11-20）。
            if (char in TextInputCoordinator.PAIRED_SYMBOLS && readPairedSymbols(this@FeelimeService)) {
                Diagnostics.log("pair", "symbolViaKey char=$char")
                android.util.Log.i("FeelimePair", "symbolViaKey char=$char")
            }
            InputStats.recordKeystroke(applicationContext)
            coordinator.key(char.codePointAt(0))
        }

        /** #H 硬件键盘字符通道（design §5.3）：与 key() 同构但 Key 命令
         *  带 hw 来源标记——rime 未接的硬字符（consumed=false）由
         *  coordinator 原子补交编辑器。seq=JS 自产的命令完成水位号
         *  （design §4.1 六审 B2：JS 分配、随桥传入、事件回声带
         *  hwDoneSeq 返还——两端同一计数域）。
         *  guarded 是 onMain 异步，桥无法同步回执——绑定靠 coordinator
         *  的 hwTag 机制（pendingHwTag 捕获进事件闭包）。 */
        @JavascriptInterface
        fun hwKeyChar(char: String, seq: Long, gen: Long, token: String) = guarded(token, limited = false) {
            if (char.length > MAX_JSON_CHARS || char.codePointCount(0, char.length) != 1) {
                rejectedCalls += 1
                return@guarded
            }
            // #H 会话终检（design §5.1，codex 评审 P1-1）：gen 失配=跨
            // 编辑器的迟到请求，丢弃（coordinator stamp 挡不住未 dispatch
            // 的在途桥调用——后者会拿到新 stamp）。
            if (gen != hwInputGeneration) {
                Diagnostics.log("hwkey", "staleGen bridge=hwKeyChar gen=$gen")
                return@guarded
            }
            InputStats.recordKeystroke(applicationContext)
            // 硬键接管与配置回调赛跑：会话仍是外挂 schema（分组代表码
            // prism）时，物理键的 26 键原码会被当成代表码吞错词。这一枚
            // 按字面落地，配置变化随后把会话换回 26。
            if (com.feelime.ime.engine.KeyboardCatalog.addonForSession(
                    applicationContext,
                    coordinator.currentKeyboardId,
                    coordinator.sessionSchemaId,
                ) != null
            ) {
                Diagnostics.log("hwkey", "charOnAddonSession literal")
                coordinator.pasteExternal(char)
                return@guarded
            }
            coordinator.hwTag(seq) { coordinator.key(char.codePointAt(0), hw = true) }
        }

        /** #H 硬键盘控制键通道（design §4.2）：与 space()/enter()/
         *  backspace() 同构（软硬 action 同一 JS 函数，仅桥通道分野），
         *  各带 seq 水位号。 */
        @JavascriptInterface
        fun hwSpace(seq: Long, gen: Long, token: String) = guarded(token, limited = false) {
            if (gen != hwInputGeneration) {
                Diagnostics.log("hwkey", "staleGen bridge=hwSpace gen=$gen")
                return@guarded
            }
            InputStats.recordKeystroke(applicationContext)
            coordinator.hwTag(seq) { coordinator.space() }
        }

        @JavascriptInterface
        fun hwEnter(seq: Long, gen: Long, token: String) = guarded(token, limited = false) {
            if (gen != hwInputGeneration) {
                Diagnostics.log("hwkey", "staleGen bridge=hwEnter gen=$gen")
                return@guarded
            }
            InputStats.recordKeystroke(applicationContext)
            coordinator.hwTag(seq) { coordinator.enterRaw() }
        }

        @JavascriptInterface
        fun hwBackspace(seq: Long, gen: Long, token: String) = guarded(token, limited = true) {
            if (gen != hwInputGeneration) {
                Diagnostics.log("hwkey", "staleGen bridge=hwBackspace gen=$gen")
                return@guarded
            }
            InputStats.recordKeystroke(applicationContext)
            coordinator.hwTag(seq) { coordinator.backspace() }
        }

        /** #H 面板高度态（design §7，codex 评审 P1-9）：候选条形态下
         *  面板/控制层/语音遮罩开关时 JS 上报——candidates/ctrl/full。
         *  旧壳无此桥（存在性检查跳过），高度维持候选条预算。 */
        @JavascriptInterface
        fun hwPanelHeight(state: String, token: String) = guarded(token, limited = false) {
            if (state != "candidates" && state != "ctrl" && state != "full") {
                rejectedCalls += 1
                return@guarded
            }
            if (state == hwPanelHeightState) return@guarded
            hwPanelHeightState = state
            Diagnostics.log("hwkey", "panelHeight state=$state")
            // 候选条↔完整高度切换=窗口重测量（onMeasure 读 contentHeightPx）。
            (keyboardView?.parent as? View)?.requestLayout()
        }

        /** #H 硬键字面提交（codex 复审 P1-1 残余）：两步标点第二步的
         *  全角补发走带 gen 终检的专用通道——普通 commitText 无会话
         *  身份，JS 侧检查与主线程执行之间跨编辑器会漏（复查在原生
         *  执行处才作数）。软键盘路径不受影响（仍走 commitText）。 */
        @JavascriptInterface
        fun hwCommit(text: String, gen: Long, token: String) = guarded(token, limited = false) {
            if (text.isEmpty() || text.length > MAX_JSON_CHARS) {
                rejectedCalls += 1
                return@guarded
            }
            if (gen != hwInputGeneration) {
                Diagnostics.log("hwkey", "staleGen bridge=hwCommit gen=$gen")
                return@guarded
            }
            // 与 JS 桥 commitText 同执行体（pasteExternal；#41 计数点在
            // port，这里不另记——双计）。
            coordinator.pasteExternal(text)
        }

        /** #H 能力上报（design §6）：新 JS 页握手+状态到达后调用；旧壳
         *  无此桥（JS 存在性检查跳过），旧页从不上报——native 永不接管。
         *  注意 write/pull 型桥走 guardedStore（settings 同款），这里是
         *  无返回的信号上报。 */
        @JavascriptInterface
        fun reportHwKeys(version: Int, token: String) = guarded(token, limited = false) {
            jsHwKeys = version >= 1
            Diagnostics.log("hwkey", "reportHwKeys v=$version")
        }

        /** 单手模式侧边条的光标键（issue #15）：直接发 DPAD 键事件，
         *  跟物理方向键同一通道（终端的 cursor 语义天然兼容）。 */
        @JavascriptInterface
        fun editorCursor(dir: String, token: String) = guarded(token, limited = false) {
            stopTypewriterForUserAction()
            val code = when (dir) {
                "left" -> KeyEvent.KEYCODE_DPAD_LEFT
                "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
                "up" -> KeyEvent.KEYCODE_DPAD_UP
                "down" -> KeyEvent.KEYCODE_DPAD_DOWN
                else -> {
                    rejectedCalls += 1
                    return@guarded
                }
            }
            sendKey(code)
        }

        /** 编辑面板和工具栏共用，MT 管理器的纯文本操作直接走输入连接（#133）。 */
        @JavascriptInterface
        fun editorAction(action: String, token: String) = guarded(token, limited = false) {
            val mapped = when (action) {
                "selectAll" -> EditorActionFallback.Action.SELECT_ALL
                "cut" -> EditorActionFallback.Action.CUT
                "copy" -> EditorActionFallback.Action.COPY
                "paste" -> EditorActionFallback.Action.PASTE
                else -> {
                    rejectedCalls += 1
                    return@guarded
                }
            }
            onMain {
                val connection = currentInputConnection ?: return@onMain
                val generation = inputConnectionGeneration
                val hwGeneration = hwInputGeneration
                val actionGeneration = ++editorActionGeneration
                val selectionSeq = hostSelectionSeq
                val inputGeneration = coordinator.userInputGeneration
                fun isCurrent(): Boolean =
                    generation == inputConnectionGeneration && hwGeneration == hwInputGeneration &&
                        actionGeneration == editorActionGeneration && connection === currentInputConnection &&
                        isInputViewShown && !panelInputActive && !isSensitiveEditor() &&
                        selectionSeq == hostSelectionSeq && inputGeneration == coordinator.userInputGeneration
                EditorActionFallback.execute(
                    action = mapped,
                    isSensitiveEditor = isSensitiveEditor(),
                    preferDirectClipboard = EditorActionFallback.prefersDirectClipboard(currentInputEditorInfo?.packageName),
                    onEditorMutated = { coordinator.onUntrackedEditorMutation() },
                    port = object : EditorActionFallback.Port {
                        override fun performContextMenuAction(action: EditorActionFallback.Action): Boolean {
                            val id = when (action) {
                                EditorActionFallback.Action.SELECT_ALL -> android.R.id.selectAll
                                EditorActionFallback.Action.CUT -> android.R.id.cut
                                EditorActionFallback.Action.COPY -> android.R.id.copy
                                EditorActionFallback.Action.PASTE -> android.R.id.paste
                            }
                            return runCatching { connection.performContextMenuAction(id) }
                                .getOrDefault(false)
                        }

                        override fun readClipboardText(): String? {
                            val cm = applicationContext.getSystemService(Context.CLIPBOARD_SERVICE)
                                as? android.content.ClipboardManager ?: return null
                            val clip = runCatching { cm.primaryClip }.getOrNull() ?: return null
                            if (clip.itemCount <= 0) return null
                            return clip.getItemAt(0).text?.toString()
                                ?.takeIf { isValidCommitPayload(it, InputExperiencePrefs.PASTE_CODE_POINTS) }
                        }

                        override fun writeClipboardText(text: String): Boolean {
                            val cm = applicationContext.getSystemService(Context.CLIPBOARD_SERVICE)
                                as? android.content.ClipboardManager ?: return false
                            if (!isCurrent() || !isValidCommitPayload(text, InputExperiencePrefs.PASTE_CODE_POINTS)) return false
                            return runCatching {
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("Feelime", text))
                            }.isSuccess
                        }

                        override fun commitText(text: String) {
                            if (!isCurrent()) return
                            if (text.isEmpty()) {
                                coordinator.onExternalEditorMutation()
                                runCatching { connection.commitText("", 1) }
                            } else {
                                coordinator.pasteExternal(text, countStats = false)
                            }
                        }

                        override fun readSelectedTextAsync(onResult: (String?) -> Unit) {
                            cursorQueryExecutor.execute {
                                val selected = readSelectedText(connection)
                                onMain { if (isCurrent()) onResult(selected) }
                            }
                        }
                    },
                )
            }
        }

        /** #34 上滑全选删（独立通道）：先作废词撤销再全选再发一个 DEL。
         *  复用普通 backspace 会踩法/俄「退格重开上一词」的语言编辑语义
         *  （codex 评审 P1-3）；KEYCODE_DEL 对选区是整段删（既有事实）。
         *  gestureBackspace 自带 invalidateWordUndo + 直发键事件。 */
        @JavascriptInterface
        fun clearEditorText(token: String) = guarded(token, limited = false) {
            onMain {
                currentInputConnection?.performContextMenuAction(android.R.id.selectAll)
                coordinator.gestureBackspace(1)
            }
        }

        /** #93 分享选中文字（定制键 [edit:share] 与工具栏 share 工具共
         *  用）：读当前选区 → 系统 ACTION_SEND 面板（text/plain 是分享
         *  生态最低公约数，微信/翻译/备忘录等全支持）。键盘可见时 IME
         *  有可见窗口，属后台启动豁免场景（Gboard 同款路径）。
         *  - 密码类编辑框显式拒绝（codex 评审 P1-2）：AOSP 的
         *    BaseInputConnection 对密码 TextView 同样返回明文选区，
         *    不能指望 getSelectedText 拒答。
         *  - 无选区/读不到：toast 提示先选中，反馈走键盘页 showToast
         *    （与 JS 侧同一 UI，双语）。
         *  - IC 查询必须离开主线程（ace 实测定罪，#93 复盘）：查询经
         *    RemoteInputConnection 派发到宿主 App 主线程执行——设置页
         *    WebView 与 IME 同进程同主线程时形成互等，getSelectedText/
         *    getExtractedText 各等满 2s 超时返回 null（logcat
         *    RemoteInputConnection 警告实录），真选区也被报成空。
         *    AVD 的 IMM 行为不同测不出此面。与光标/退格手势路径同款走
         *    cursorQueryExecutor：主线程空出来才能执行派发，病态外宿
         *    主也只剩后台慢、不再冻结键盘（codex 评审 P2-1 一并根治）。
         *  - 在途合并（codex 复审 P2-2）：单线程 executor 与光标/退格
         *    查询共享，慢宿主一次最坏 ~4s，连点会排队拖累它们——在途
         *    时直接忽略后续点击，终态回主线程释放标记。
         *  - EXTRA_TEXT 钳 100k 字符（binder 事务 ~1MB 上限的稳妥值，
         *    防长文 TransactionTooLargeException 整发失败）。 */
        @JavascriptInterface
        fun shareSelectedText(token: String) = guarded(token, limited = false) {
            onMain {
                fun toast(zh: String, en: String) {
                    val msg = com.feelime.ime.t(applicationContext, zh, en)
                        .replace("\\", "\\\\").replace("'", "\\'")
                        .replace("\n", "\\n")
                    evaluate(
                        "window.Feelime && window.Feelime.showToast && " +
                            "window.Feelime.showToast('$msg')",
                    )
                }
                if (isSensitiveEditor()) {
                    toast("此输入框不支持分享", "Sharing is unavailable in this field")
                    return@onMain
                }
                val connection = currentInputConnection ?: run {
                    toast("请先选中要分享的文字", "Select some text to share first")
                    return@onMain
                }
                if (shareQueryActive) return@onMain
                shareQueryActive = true
                val generation = inputConnectionGeneration
                // onFinishInput/onUnbindInput 只换届 hwInputGeneration
                // （inputConnectionGeneration 不动），解绑窗口内在途结果
                // 必须一并作废（codex 复审 P2-1）。
                val hwGeneration = hwInputGeneration
                cursorQueryExecutor.execute {
                    val selected = readSelectedText(connection)
                    onMain {
                        shareQueryActive = false
                        // 查询期间编辑器已换届/解绑：旧选区不属于当前
                        // 输入框，静默放弃——提示语与新现场对不上。
                        if (inputConnectionGeneration != generation ||
                            hwInputGeneration != hwGeneration
                        ) return@onMain
                        if (selected.isNullOrEmpty()) {
                            toast("请先选中要分享的文字", "Select some text to share first")
                        } else {
                            shareTextInternal(selected, ::toast)
                        }
                    }
                }
            }
        }

        /** #93 面板输入框的分享（codex 评审 P1-1）：键盘内嵌输入框（常用
         *  语编辑卡等）激活时，编辑改道在桥层而非 Android InputConnection
         *  层——currentInputConnection 仍指向宿主编辑框，直接读会分享错
         *  对象。JS 侧在面板态自行取面板字段选区走本桥。空文本拒绝（与
         *  宿主路径同一口径）。 */
        @JavascriptInterface
        fun shareText(text: String, token: String) = guarded(token, limited = false) {
            if (text.isEmpty() || text.length > MAX_JSON_CHARS) {
                rejectedCalls += 1
                return@guarded
            }
            onMain {
                fun toast(zh: String, en: String) {
                    val msg = com.feelime.ime.t(applicationContext, zh, en)
                        .replace("\\", "\\\\").replace("'", "\\'")
                        .replace("\n", "\\n")
                    evaluate(
                        "window.Feelime && window.Feelime.showToast && " +
                            "window.Feelime.showToast('$msg')",
                    )
                }
                shareTextInternal(text, ::toast)
            }
        }

        /** #93 读选区：部分宿主对 getSelectedText 返回 null（同进程宿主
         *  两者都会被互等超时成 null，见 shareSelectedText 注释），因此
         *  空结果再用 getExtractedText 的选区切片兜底（预编辑回显依赖
         *  它，WebView 宿主支持普遍）。折叠选区/两者都拿不到返回 null，
         *  由调用方提示。必须在主线程外调用（调用方传入主线程捕获的
         *  connection，规避同进程互等死锁）。 */
        private fun readSelectedText(ic: android.view.inputmethod.InputConnection): String? {
            runCatching { ic.getSelectedText(0) }.getOrNull()?.let {
                if (it.isNotEmpty()) return it.toString()
            }
            return runCatching {
                val ext = ic.getExtractedText(
                    android.view.inputmethod.ExtractedTextRequest(), 0,
                ) ?: return@runCatching null
                val text = ext.text ?: return@runCatching null
                val s = minOf(ext.selectionStart, ext.selectionEnd).coerceIn(0, text.length)
                val e = maxOf(ext.selectionStart, ext.selectionEnd).coerceIn(0, text.length)
                if (s == e) null else text.substring(s, e)
            }.getOrNull()
        }

        /** shareSelectedText/shareText 的公共执行体：钳长 + ACTION_SEND。 */
        private fun shareTextInternal(rawText: String, toast: (String, String) -> Unit) {
            val text = if (rawText.length > 100_000) rawText.substring(0, 100_000) else rawText
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_TEXT, text)
            }
            val chooser = android.content.Intent.createChooser(
                send,
                com.feelime.ime.t(applicationContext, "分享文字", "Share text"),
            ).apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
            val started = runCatching { startActivity(chooser) }.isSuccess
            if (!started) toast("无法打开分享面板", "Could not open the share panel")
        }

        /** #85 上滑删光标前全部：走 coordinator/editor port（码点删不发
         *  键事件，词撤销作废、终端宿主降级语义集中在
         *  TextInputCoordinator.deleteAllBeforeCursor）。选区裁决传原始
         *  坐标：非折叠或未知（-1）都禁用快照——恢复的 commitText 会
         *  替换选中段丢字，未知时无从排除（codex 七轮 P1）。 */
        @JavascriptInterface
        fun deleteBeforeCursor(token: String) = guarded(token, limited = false) {
            stopTypewriterForUserAction()
            onMain {
                if (routeImeGesture("DeleteAll")) {
                    // 与宿主路径入口同款作废：手势绕过了协调器，词撤销/
                    // 预期/删除快照不能留着旧现场。
                    coordinator.onImeGestureRouted()
                } else {
                    coordinator.deleteAllBeforeCursor(hostSelectionStart, hostSelectionEnd)
                }
            }
        }

        @JavascriptInterface
        fun undoDeleteBeforeCursor(token: String) = guarded(token, limited = false) {
            // 无快照（xterm 连发删/删后又输入/部分删除/尾部已变/选区
            // 非折叠或未知）回落宿主自己的 undo。
            onMain {
                if (routeImeGesture("Restore")) {
                    coordinator.onImeGestureRouted()
                } else if (!coordinator.undoDeleteBeforeCursor(hostSelectionStart, hostSelectionEnd)) {
                    coordinator.onUntrackedEditorMutation()
                    editorPort.sendCtrlZ()
                }
            }
        }

        @JavascriptInterface
        fun inputSymbol(text: String, token: String) {
            val generation = hwInputGeneration
            guarded(token, limited = false) {
                if (generation != hwInputGeneration) return@guarded
                if (text !in TextInputCoordinator.PAIRED_SYMBOLS) {
                    rejectedCalls += 1
                    return@guarded
                }
                val connection = currentInputConnection
                val route = panelRouteGeneration
                val isCurrent = {
                    generation == hwInputGeneration && connection === currentInputConnection &&
                        route == panelRouteGeneration && token == pageToken
                }
                val canPair = {
                    // 执行时复核分组勾选（评审 P2）：符号可能是入队后
                    // 才被取消勾选的，或不认识 pairedSet 的旧 JS 调进来
                    // 的——一律按当前中/英两组的并集裁决。
                    val master = readPairedSymbols(this@FeelimeService)
                    val inGroup = text in (readPairedSymbolsCn(this@FeelimeService) +
                        readPairedSymbolsEn(this@FeelimeService))
                    val keyCursor = isKeyEventCursorEditor(currentInputEditorInfo)
                    val sensitive = isSensitiveEditor()
                    val ok = connection != null && master && inGroup && !panelInputActive &&
                        !sensitive && !keyCursor && !cursorQueryActive && voiceSession == null
                    if (!ok) {
                        val reason = "canPair=false text=$text conn=${connection != null} " +
                            "master=$master group=$inGroup panel=$panelInputActive " +
                            "sensitive=$sensitive keyCursor=$keyCursor " +
                            "query=$cursorQueryActive voice=${voiceSession != null}"
                        Diagnostics.log("pair", reason)
                        android.util.Log.i("FeelimePair", reason)
                    }
                    ok
                }
                fun dispatch() {
                    coordinator.inputSymbol(text, isCurrent = isCurrent, canPair = canPair)
                }
                // 光标位置未知（自己删过字/清空输入框后宿主不回选区回调，
                // 用户 2026-11-21 报告「输入（ 不成对」）：先向宿主求证
                // 一次光标，与本地预测一致才恢复可信再补全；超时/不一致
                // 照旧字面回退（inputSymbolNow 自己打 pairSkip 日志）。
                // 只在这条未知分支付出一次主机 RPC。
                if (coordinator.selectionKnown || !isCurrent()) {
                    dispatch()
                    return@guarded
                }
                val epoch = coordinator.inputEpoch()
                probeHostSelection { start, end ->
                    if (start >= 0 && isCurrent()) {
                        coordinator.confirmHostSelection(start, end, epoch)
                    }
                    dispatch()
                }
            }
        }

        @JavascriptInterface
        fun setComposition(keys: String, token: String) = guarded(token, limited = false) {
            // Variant parses are short key sequences ('xc'an').  Unicode
            // letters and combining marks are accepted for accent variants;
            // punctuation and whitespace remain rejected by the contract
            // validator.  T9 额外放行 2-9（音节条点选后的「已选音节+剩余
            // 数字」混合重写，t9.md §3）。
            val allowDigits = coordinator.currentMode ==
                com.feelime.ime.engine.InputMode.T9
            if (!BridgeContract.isValidComposition(keys, allowDigits)) {
                rejectedCalls += 1
                return@guarded
            }
            coordinator.setComposition(keys)
        }

        /** 分组键盘：先把显示域里已选的汉字前缀固化到编辑器，再用剩余
         *  码开新组合（详见 coordinator.commitCompositionPrefix）。 */
        @JavascriptInterface
        fun commitCompositionPrefix(prefix: String, keys: String, token: String) =
            guarded(token, limited = false) {
                if (!isValidCommitPayload(prefix) ||
                    !BridgeContract.isValidComposition(keys)
                ) {
                    rejectedCalls += 1
                    return@guarded
                }
                coordinator.commitCompositionPrefix(prefix, keys)
            }

        /** 按键声音/触感（issue #5 问题 2；issue #15 真机返工；#30-2 三风格）：
         *  直接走 Vibrator/ToneGenerator 自播通道。原先 View 层的
         *  performHapticFeedback(FLAG_IGNORE_GLOBAL_SETTING) 在 Android 14+
         *  （ColorOS 实测）不再被尊重——系统「触摸振动」总开关一关整条
         *  通道静默；View.playSoundEffect 同样受「触摸提示音」开关拦截。
         *  自播通道摆脱这两个总开关，音量仍跟系统。注意：#30-2 的系统
         *  键击音走 AudioManager.playSoundEffect 直调，真机实测（验收
         *  2026-09-26）不受「触摸提示音」开关影响，仅音量/静音兜底。 */
        @JavascriptInterface
        fun keyFeedback(token: String) = guarded(token, limited = false) {
            if (readKeyHapticEnabled(this@FeelimeService)) {
                if (InputExperiencePrefs.enabled(this@FeelimeService, "systemKeyHaptic")) {
                    keyboardView?.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                } else playKeyHaptic()
            }
            if (readKeySoundEnabled(this@FeelimeService)) playKeySound()
        }

        /** 语音就绪震动（公众号 NULL）：模型加载完成转聆听那一刻的提示震，
         *  独立于按键震动开关；震感曲线复用 playKeyHaptic（跟用户的强度档）。
         *  只对「新一次真加载」震——startVoice 每次都例行走 loading 态
         *  （等 mic/引擎 warm-up），模型已在内存的再次进入不震（用户
         *  实测「再次进入仍震」）；空闲卸载后的重载算新加载，会震。 */
        @JavascriptInterface
        fun voiceReadyHaptic(token: String) = guarded(token, limited = false) {
            if (!readVoiceReadyHapticEnabled(this@FeelimeService)) return@guarded
            val loaded = engine.lastHardLoadAtMs
            if (loaded > 0L && loaded != lastVoiceReadyHapticLoadMs.get()) {
                lastVoiceReadyHapticLoadMs.set(loaded)
                playKeyHaptic()
            }
        }

        private fun cursorFeedback(steps: Int) {
            if (!InputExperiencePrefs.enabled(this@FeelimeService, "cursorFeedback")) return
            val generation = inputConnectionGeneration
            repeat(kotlin.math.abs(steps).coerceAtMost(8)) { index ->
                main.postDelayed({
                    if (generation == inputConnectionGeneration && isInputViewShown) {
                        if (readKeyHapticEnabled(this@FeelimeService)) playKeyHaptic()
                        if (readKeySoundEnabled(this@FeelimeService)) playKeySound()
                    }
                }, index * 20L)
            }
        }

        private fun playKeyHaptic() {
            runCatching {
                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (getSystemService(VibratorManager::class.java))?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    (getSystemService(VIBRATOR_SERVICE) as? Vibrator)
                }
                if (vibrator == null || !vibrator.hasVibrator()) return
                // 波形 one-shot 而非 createPredefined(EFFECT_CLICK)：预定义
                // 效果在 MIUI 上静默无效（真机实录 2026-09-27，验收反馈
                // 「震动无效」）——MIUI 对 VibrationEffect 预定义语义的支持
                // 参差，裸波形全 ROM 可用。丢掉新马达的 click 曲线精细度，
                // 换确定性。强度与时长独立；无幅度控制的马达只应用时长。
                if (vibrator.hasAmplitudeControl()) {
                    val amplitude = (InputExperiencePrefs.number(this@FeelimeService, "hapticAmplitude") * 255 / 100).coerceIn(1, 255)
                    vibrator.vibrate(VibrationEffect.createWaveform(
                        longArrayOf(0, InputExperiencePrefs.number(this@FeelimeService, "hapticDuration").toLong()), intArrayOf(0, amplitude), -1))
                } else {
                    val ms = InputExperiencePrefs.number(this@FeelimeService, "hapticDuration").toLong()
                    vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, ms), -1))
                }
            }
        }

        private fun playKeySound() {
            // #30-2 音效风格：custom=用户文件（SoundPool 预载）、keypress=
            // 系统键击效果音、default=原来的 ToneGenerator 哔声。
            when (keySoundStyle(this@FeelimeService)) {
                KEY_SOUND_STYLE_CUSTOM -> playCustomKeySound()
                KEY_SOUND_STYLE_KEYPRESS -> runCatching {
                    (getSystemService(AUDIO_SERVICE) as? AudioManager)?.playSoundEffect(
                        AudioManager.FX_KEYPRESS_STANDARD,
                        readKeySoundVolume(this@FeelimeService) / 100f,
                    )
                }
                else -> playDefaultKeyTone()
            }
        }

        private fun playDefaultKeyTone() {
            // STREAM_MUSIC 而非 STREAM_SYSTEM（验收 2026-09-26 ace 实录）：
            // ColorOS 对 STREAM_SYSTEM 的实际输出静音——ToneGenerator 链路
            // 完整（AudioTrack 1984 帧送达 AudioFlinger）但写硬件时被
            // muted，用户三档「完全没声」；系统流音量 dumpsys 显示 16/16，
            // 那是音量值不是 ROM 的输出开关。媒体流（160/160）不受该
            // 策略影响，另一台 ColorOS 旧版有声也说明 ROM 间策略不一。
            // #39-14：ToneGenerator 只在构造时收音量——按 pref 建，音量
            // 变了（设置页写入）丢弃旧实例重建。
            val volume = readKeySoundVolume(this@FeelimeService)
            if (keyTone != null && keyToneVolume != volume) {
                runCatching { keyTone?.release() }
                keyTone = null
            }
            val tone = keyTone ?: runCatching {
                ToneGenerator(AudioManager.STREAM_MUSIC, volume)
            }.getOrNull()?.also { keyTone = it; keyToneVolume = volume } ?: return
            runCatching { tone.startTone(ToneGenerator.TONE_PROP_BEEP, 40) }
        }

        /** #30-2 自定义音效：SoundPool 预载一次（文件变化按 mtime 重载，
         *  加载失败回退默认哔声），按键时 play。 */
        private fun playCustomKeySound() {
            val file = keySoundFile(this@FeelimeService)
            if (!file.isFile) { playDefaultKeyTone(); return }
            val stamp = file.lastModified()
            val pool = keySoundPool
            if (pool == null || keySoundStamp != stamp) {
                pool?.release()
                val fresh = runCatching {
                    android.media.SoundPool.Builder()
                        .setMaxStreams(1)
                        .setAudioAttributes(
                            android.media.AudioAttributes.Builder()
                                // 输入法按键声绝不抢焦点/压媒体音量（评审：
                                // USAGE_ASSISTANCE_SONIFICATION 系统按 UI 提示
                                // 音处理，USAGE_MEDIA 会 duck 正在放的音乐）。
                                .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build(),
                        ).build()
                }.getOrNull()
                if (fresh == null) { playDefaultKeyTone(); return }
                val id = runCatching { fresh.load(file.path, 1) }.getOrDefault(0)
                if (id == 0) { fresh.release(); playDefaultKeyTone(); return }
                keySoundPool = fresh
                keySoundId = id
                keySoundStamp = stamp
                keySoundLoaded = false
                fresh.setOnLoadCompleteListener { _, _, status -> keySoundLoaded = status == 0 }
                // 首按可能还没 load 完：等一拍的兜底就是默认音，下一按生效。
            }
            val pool2 = keySoundPool ?: run { playDefaultKeyTone(); return }
            if (!keySoundLoaded) { playDefaultKeyTone(); return }
            val vol = readKeySoundVolume(this@FeelimeService) / 100f
            runCatching { pool2.play(keySoundId, vol, vol, 1, 0, 1f) }
                .onFailure { playDefaultKeyTone() }
        }

        /** 快捷设置方块面板的偏好写通道：与设置页写同一批偏好
         *  （feelime_keyboard / feelime_engine / feelime_ui），落盘后广播
         *  对应 action——keyboardPrefsReceiver 重推 hello 让方块回读新
         *  状态，双拼方案广播让引擎按新 schema 重建。白名单外的键与
         *  非法值一律拒绝，不落半个值。 */
        @JavascriptInterface
        fun setQuickPref(key: String, value: String, token: String) = guarded(token, limited = false) {
            // 布尔参数只认 "1"/"0"：其他值一律拒绝，不落盘不广播。
            fun boolArg(): Boolean? = when (value) {
                "1" -> true
                "0" -> false
                else -> null
            }
            val keyboardPrefs = getSharedPreferences(KEYBOARD_PREFS_FILE, MODE_PRIVATE)
            val action = when (key) {
                "association" -> {
                    val on = boolArg() ?: return@guarded
                    keyboardPrefs.edit().putBoolean(PREF_ASSOCIATION, on).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "keySound" -> {
                    val on = boolArg() ?: return@guarded
                    keyboardPrefs.edit().putBoolean(PREF_KEY_SOUND, on).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "keyHaptic" -> {
                    val on = boolArg() ?: return@guarded
                    keyboardPrefs.edit().putBoolean(PREF_KEY_HAPTIC, on).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "candidateFont" -> {
                    // #42 滑杆区间（80-150），与 SettingsBridge 同源钳制。
                    val size = value.toIntOrNull()
                    if (size == null || size !in CANDIDATE_FONT_RANGE) return@guarded
                    keyboardPrefs.edit().putInt(PREF_CANDIDATE_FONT, size).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "keycapFont" -> {
                    // #70 键帽字号（80-150），口径同候选字号。
                    val size = value.toIntOrNull()
                    if (size == null || size !in KEYCAP_FONT_RANGE) return@guarded
                    keyboardPrefs.edit().putInt(PREF_KEYCAP_FONT, size).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "preeditFont" -> {
                    val size = value.toIntOrNull()
                    if (size == null || size !in 0..2) return@guarded
                    keyboardPrefs.edit().putInt(PREF_PREEDIT_FONT, size).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "preeditBold" -> {
                    val on = boolArg() ?: return@guarded
                    keyboardPrefs.edit().putBoolean(PREF_PREEDIT_BOLD, on).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "keyOpacity" -> {
                    val pct = value.toIntOrNull()
                    if (pct == null || pct !in 0..100) return@guarded
                    keyboardPrefs.edit().putInt(PREF_KEY_OPACITY, pct).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "keyBubble" -> {
                    keyboardPrefs.edit().putBoolean(PREF_KEY_BUBBLE, value == "1" || value == "true").commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "cnEnComposingGuard" -> {
                    // #89 键盘页内嵌快捷设置同源（setQuickPref 布尔只认 1/0）
                    keyboardPrefs.edit().putBoolean(PREF_CN_EN_COMPOSING_GUARD, value == "1" || value == "true").commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "preeditScrub" -> {
                    // #103（默认开，可手动关）：空格横滑组合内拼音光标
                    keyboardPrefs.edit().putBoolean(PREF_PREEDIT_SCRUB, value == "1" || value == "true").commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "themeMode" -> {
                    // 外观页的三态主题（设置 app 写、键盘 hello 读回应用）；
                    // 键盘侧 pushStores 会把 tile/工具的改动同步回这里。
                    if (value !in listOf("auto", "light", "dark")) return@guarded
                    keyboardPrefs.edit().putString(PREF_THEME_MODE, value).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "oneHand" -> {
                    val mode = value.toIntOrNull()
                    if (mode == null || mode !in 0..2) return@guarded
                    keyboardPrefs.edit().putInt(PREF_ONE_HAND, mode)
                        .apply { if (mode in 1..2) putInt(PREF_ONE_HAND_SIDE, mode) }
                        .commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                // 键盘 tile 上推的侧记忆（P2-3）：applyOneHand 激活某侧时
                // 同步 native，设置页与备份都能看到最新侧。
                "oneHandSide" -> {
                    val side = value.toIntOrNull()
                    if (side == null || side !in 1..2) return@guarded
                    keyboardPrefs.edit().putInt(PREF_ONE_HAND_SIDE, side).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "sideContent" -> {
                    val mode = value.toIntOrNull()
                    if (mode == null || mode !in 0..2) return@guarded
                    keyboardPrefs.edit().putInt(PREF_SIDE_CONTENT, mode).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "toolbarLayout" -> {
                    // 键盘侧已按目录/上限校验（applyToolbarLayoutValue），
                    // 这里只验证是可解析的布局对象再落盘。
                    val parsed = runCatching { JSONObject(value) }.getOrNull() ?: return@guarded
                    val left = parsed.optJSONArray("left") ?: return@guarded
                    val right = parsed.optJSONArray("right") ?: return@guarded
                    if (left.length() > 4 || right.length() > 4) return@guarded
                    keyboardPrefs.edit().putString(PREF_TOOLBAR_LAYOUT, value).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "voiceOnSpace" -> {
                    // #39-13 长按空格语音开关（键盘侧暂无入口，预留 tile 用）。
                    keyboardPrefs.edit().putBoolean(PREF_VOICE_ON_SPACE, value == "1").commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "spaceHoldTap" -> {
                    // #50 长按空格=虚拟定制键（voice|none|dsl:<tap>）：
                    // 域外/超长拒收（与 SettingsBridge.setSpaceHoldTap 同口径）。
                    val ok = value == "voice" || value == "none" ||
                        (value.startsWith("dsl:") && value.length <= 4 + 128)
                    if (!ok) return@guarded
                    keyboardPrefs.edit().putString(PREF_SPACE_HOLD_TAP, value).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "bottomPad" -> {
                    val pad = value.toIntOrNull()
                    if (pad == null || pad !in BOTTOM_PAD_STEPS) return@guarded
                    val landscape = resources.configuration.orientation ==
                        android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    keyboardPrefs.edit().putInt(
                        if (landscape) PREF_BOTTOM_PAD_DP_LANDSCAPE else PREF_BOTTOM_PAD_DP_PORTRAIT,
                        pad,
                    ).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "holdMs" -> {
                    val hold = value.toIntOrNull()
                    if (hold == null || hold !in FEEL_HOLD_STEPS) return@guarded
                    keyboardPrefs.edit().putInt(PREF_FEEL_HOLD_MS, hold).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "flickSwap" -> {
                    keyboardPrefs.edit().putBoolean(PREF_FLICK_SWAP, value == "1" || value == "true").commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "popupSnap" -> {
                    val snap = value.toIntOrNull()
                    if (snap == null || snap !in 0..2) return@guarded
                    keyboardPrefs.edit().putInt(PREF_FEEL_POPUP_SNAP, snap).commit()
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "uiLocale" -> {
                    if (!UiLanguage.setChoice(applicationContext, value)) return@guarded
                    ACTION_KEYBOARD_PREFS_CHANGED
                }
                "dpScheme" -> {
                    if (!com.feelime.ime.engine.DoublePinyinScheme.set(applicationContext, value)) {
                        return@guarded
                    }
                    ACTION_DP_SCHEME_CHANGED
                }
                else -> return@guarded
            }
            sendBroadcast(Intent(action).setPackage(packageName))
        }

        @JavascriptInterface
        fun space(token: String) = guarded(token, limited = false) { InputStats.recordKeystroke(applicationContext); coordinator.space() }

        @JavascriptInterface
        fun backspace(token: String) = guarded(token, limited = true) {
            InputStats.recordKeystroke(applicationContext)
            val undo = correctionUndo
            correctionUndo = null
            if (undo == null || !replaceEnglish(undo, true)) {
                correctionContext.reset()
                coordinator.backspace()
            }
        }

        // ===== #34 删除键手势四件套（issue #34 v1）=====
        // 门闸取 limited=false：四个桥都由手指位移节律约束（一个手势
        // 至多几十次、随松手终止），与同形态的 moveCursor/commitText
        // 一致；取 limited=true 反而会让快速甩动的删除步被 25/s 滑窗
        // 静默丢弃（guarded 的拒绝无回执，手指跨过 10 键只删 6 字）。

        /** 手势会话开始：后台读一次光标前文本作恢复缓冲的记账基线。
         *  面板编辑器（IC 改道）与敏感编辑器跳过读——恢复通道空转，
         *  删除照常；密码不入 IME 内存缓冲（评审 F-4）。
         *  与 backspaceN 同为桥线程同步执行（codex 二轮 P1-1）：begin 走
         *  guarded→onMain 的话，紧随的首笔删除可在 begin 落地前运行，
         *  撞上陈旧代际被整笔丢弃。四个桥全同步，桥线程内天然串行。 */
        @JavascriptInterface
        fun backspaceGestureBegin(token: String) {
            if (token != pageToken || !pageReady) {
                rejectedCalls += 1
                return
            }
            if (panelInputActive || isSensitiveEditor()) return
            beginBackspaceGestureSession()
        }

        /** 跟手逐字删的批量桥：一次位移事件跨过的单位数合一次调用。
         *  只发 DEL 键事件不过引擎（组合态已在键盘侧排除）。同步 token
         *  校验（guarded 的校验在 onMain 里、拿不到回执，这里与
         *  guardedStore 同款）：基线未结算时删除延迟到结算后执行，账实
         *  一致（外层线程模型注释）。编辑器已换（代际不符）整会话作废
         *  并丢弃延迟删除。 */
        @JavascriptInterface
        fun backspaceN(count: Int, token: String) {
            if (token != pageToken || !pageReady ||
                count !in 1..MAX_BACKSPACE_GESTURE_UNITS
            ) {
                rejectedCalls += 1
                return
            }
            var execute = 0
            var generation = 0L
            InputStats.recordKeystroke(applicationContext, count)
            synchronized(backspaceGestureLock) {
                if (backspaceGestureEditorGeneration != inputConnectionGeneration) {
                    endBackspaceGestureSessionLockedDrop()
                    return
                }
                repeat(count) {
                    if (backspaceGestureBaseline == null) {
                        backspaceGesturePending += 1
                    } else {
                        val unit = popBackspaceGestureUnitLocked()
                        if (unit != null) backspaceGestureStack.addLast(unit)
                    }
                }
                if (backspaceGestureBaseline == null) backspaceGestureQueued += count
                else execute = count
                // 打会话自己的代际（codex 三轮 P1）：现读 inputConnection-
                // Generation 会在「桥线程持锁 → 主线程递增代际等锁」的
                // 交错里把旧删除标成新代际，执行复核照单全收误伤新框。
                generation = backspaceGestureEditorGeneration
            }
            val gen = generation
            if (execute > 0) onMain {
                // 执行前复核代际（codex 二轮 P1-2）：入队与执行之间编辑器
                // 可能已切换，旧编辑器的删除不得进新输入框。
                if (gen == inputConnectionGeneration) coordinator.gestureBackspace(execute)
            }
        }

        /** 回滑恢复：弹出本会话最近删掉的一个字符发回编辑器。返回
         *  false=无账可弹/基线未结算/编辑器已换——键盘侧据回执不推进
         *  delNet（codex 评审 P1-1：静默丢弃会让净删除的位置函数漂移）。
         *  旧壳无返回值（undefined），键盘按成功处理（热更兼容）。 */
        @JavascriptInterface
        fun backspaceRestoreOne(token: String): Boolean {
            if (token != pageToken || !pageReady) {
                rejectedCalls += 1
                return false
            }
            var unit: String? = null
            var generation = 0L
            synchronized(backspaceGestureLock) {
                if (backspaceGestureEditorGeneration != inputConnectionGeneration) {
                    endBackspaceGestureSessionLockedDrop()
                    return false
                }
                if (backspaceGestureStack.isEmpty()) return false
                unit = backspaceGestureStack.removeLast()
                // 回填记账镜像：再左滑删它时还有账可弹。
                backspaceGestureBaseline = (backspaceGestureBaseline ?: "") + unit
                generation = backspaceGestureEditorGeneration
            }
            val text = unit ?: return false
            val gen = generation
            onMain { if (gen == inputConnectionGeneration) coordinator.gestureRestore(text) }
            return true
        }

        /** 手势会话结束：恢复缓冲清空（spec：恢复只在会话内有效，不做
         *  跨手势撤销栈——那是下滑 Ctrl+Z 的事）。延迟删除冲账执行。
         *  同步执行（与 begin/N/restore 同线程串行，防止 end 经 onMain
         *  排到下一个 begin 之后翻错会话）。 */
        @JavascriptInterface
        fun backspaceGestureEnd(token: String) {
            if (token != pageToken || !pageReady) {
                rejectedCalls += 1
                return
            }
            endBackspaceGestureSession()
        }

        @JavascriptInterface
        fun enter(token: String) = guarded(token, limited = false) { InputStats.recordKeystroke(applicationContext); enter() }

        @JavascriptInterface
        fun moveCursor(delta: Int, token: String) = guarded(token, limited = false) {
            if (delta == 0 || delta < -MAX_CURSOR_DELTA || delta > MAX_CURSOR_DELTA) {
                rejectedCalls += 1
                return@guarded
            }
            cursorFeedback(delta)
            moveCursorWithinEditor(delta)
        }

        // #103 空格横滑统一入口（默认开，可手动关）：组合中=组合内拼音
        // 光标（首批判定后按 gestureId 锁定到手势结束——组合中途结束/
        // 状态回声滞后时，后续批次不得转投宿主光标）；非组合=宿主光标
        // （存量 moveCursor 语义）。模式白名单第一期全拼/双拼（T9/形码
        // 的显示坐标映射后续开放）。scrubCursorEnd 释放锁定；漏发由
        // LRU 上限兜底（手势串行，8 条绰绰有余）。
        @JavascriptInterface
        fun scrubCursor(gestureId: String, steps: Int, token: String) = guarded(token, limited = false) {
            if (steps == 0 || steps < -MAX_CURSOR_DELTA || steps > MAX_CURSOR_DELTA) {
                rejectedCalls += 1
                return@guarded
            }
            cursorFeedback(steps)
            if (::coordinator.isInitialized && scrubCursorLockedToPreedit(gestureId)) {
                coordinator.movePreeditCursor(steps)
            } else {
                moveCursorWithinEditor(steps)
            }
        }

        @JavascriptInterface
        fun scrubCursorEnd(gestureId: String, token: String) = guarded(token, limited = false) {
            endScrubGesture(gestureId)
        }

        /**
         * Control-layer combos (Ctrl+C, Alt+., Ctrl+Shift+V, ...)
         * reach the HOST editor as raw key events - terminals and editors own
         * those bindings, and the IME has no business interpreting them. The
         * keycode and meta state are whitelisted: anything outside the
         * control layer's palette is dropped like other bridge abuse.
         */
        @JavascriptInterface
        fun keyEvent(keyCode: Int, metaState: Int, token: String) = guarded(token, limited = true) {
            val connection = validKeyEvent(keyCode, metaState) ?: return@guarded
            coordinator.onUntrackedEditorMutation()
 // Name the physical LEFT key beside the generic bit
            // (a real left-ctrl press reports both) - RDP hosts resolve a
            // generic-only bit to no side key and drop the combo.
            val wire = withLeftMetaBits(metaState)
            val stamp = android.os.SystemClock.uptimeMillis()
            connection.sendKeyEvent(KeyEvent(stamp, stamp, KeyEvent.ACTION_DOWN, keyCode, 0, wire))
            connection.sendKeyEvent(KeyEvent(stamp, stamp, KeyEvent.ACTION_UP, keyCode, 0, wire))
            // Device-suite observability (same pattern as the engine tag).
            android.util.Log.i("FeelimeBridge", "keyEvent code=$keyCode meta=$metaState wire=$wire")
        }

        /**
         * The PHYSICAL combo form for RDP hosts that treat the
         * Windows key differently from ctrl/alt/shift: the armed modifier's
         * LEFT key is pressed and released around the combo key (meta down,
         * key down/up, meta up), which is what a real hand does. Verified
         * against the user's test host: single-event META+D never reached
         * the remote Win handler; the discrete sequence does.
         */
        @JavascriptInterface
        fun keyEventPhysical(keyCode: Int, metaState: Int, token: String) =
            guarded(token, limited = true) {
                val connection = validKeyEvent(keyCode, metaState) ?: return@guarded
                coordinator.onUntrackedEditorMutation()
                val wire = withLeftMetaBits(metaState)
                val stamp = android.os.SystemClock.uptimeMillis()
 // (RDP round 4): four events sharing ONE timestamp
                // arrive coalesced/reordered at the client - the remote saw
                // Win down+up pair off (toggling Start) with the letter
                // trailing as a stray key. Real hardware advances eventTime;
                // step it per event so the DOWN/UP order survives.
                var eventTime = stamp
                fun emit(action: Int, code: Int, meta: Int) {
                    eventTime += 12
                    connection.sendKeyEvent(KeyEvent(stamp, eventTime, action, code, 0, meta))
                }
                fun mod(modBit: Int, leftCode: Int, ownBit: Int, down: Boolean) {
                    if (metaState and modBit != 0) {
 // (RDP round 3): the client swallows events
                        // whose meta state carries a filtered bit (META, and
                        // generically anything it special-cases) - a physical
                        // keyboard carries NO meta state on its scancodes, the
                        // host derives modifier state from the DOWN/UP order
                        // itself. Emit the modifier bare.
                        emit(if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, leftCode, 0)
                    }
                }
                mod(KeyEvent.META_SHIFT_ON, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_SHIFT_ON, down = true)
                mod(KeyEvent.META_CTRL_ON, KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.META_CTRL_ON, down = true)
                mod(KeyEvent.META_ALT_ON, KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.META_ALT_ON, down = true)
                mod(KeyEvent.META_META_ON, KeyEvent.KEYCODE_META_LEFT, KeyEvent.META_META_ON, down = true)
 // (RDP round 2): the Windows App client DROPS a
                // key event whose meta state carries META bits (dedicated Win
                // handling) - Win+D reached the host as a bare Win tap and
                // toggled the Start menu instead of showing the desktop. The
                // discrete MetaLeft DOWN/UP above already forwards, so the
                // combo key itself rides with the non-META bits only and the
                // host combines it with the held Win key.
                val keyWire = wire and (KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON).inv()
                emit(KeyEvent.ACTION_DOWN, keyCode, keyWire)
                emit(KeyEvent.ACTION_UP, keyCode, keyWire)
                mod(KeyEvent.META_META_ON, KeyEvent.KEYCODE_META_LEFT, KeyEvent.META_META_ON, down = false)
                mod(KeyEvent.META_ALT_ON, KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.META_ALT_ON, down = false)
                mod(KeyEvent.META_CTRL_ON, KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.META_CTRL_ON, down = false)
                mod(KeyEvent.META_SHIFT_ON, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_SHIFT_ON, down = false)
                android.util.Log.i(
                    "FeelimeBridge",
                    "keyEvent code=$keyCode meta=$metaState wire=$wire form=physical",
                )
            }

        /** Shared keyEvent validation: the keycode whitelist (A..Z + the
         * control palette) and the meta-bit mask. Null = rejected. */
        private fun validKeyEvent(keyCode: Int, metaState: Int): android.view.inputmethod.InputConnection? {
 // RDP hosts (Windows App) resolve a generic meta bit
            // to no physical side key and drop the combo - the wire state
            // must name the LEFT variant beside the generic bit (a physical
            // left-ctrl press reports both), so both are accepted here.
            val allowedMeta = KeyEvent.META_SHIFT_ON or KeyEvent.META_ALT_ON or
                KeyEvent.META_CTRL_ON or KeyEvent.META_META_ON or
                KeyEvent.META_SHIFT_LEFT_ON or KeyEvent.META_ALT_LEFT_ON or
                KeyEvent.META_CTRL_LEFT_ON or KeyEvent.META_META_LEFT_ON
            val codeAllowed = keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z ||
                keyCode in KEY_EVENT_CODES
            if (!codeAllowed || metaState and allowedMeta.inv() != 0) {
                rejectedCalls += 1
                return null
            }
            return currentInputConnection
        }

        /** Generic meta bits name their LEFT variant too (the
         * wire form a physical left-key press reports). */
        private fun withLeftMetaBits(metaState: Int): Int {
            var wire = metaState
            if (metaState and KeyEvent.META_SHIFT_ON != 0) wire = wire or KeyEvent.META_SHIFT_LEFT_ON
            if (metaState and KeyEvent.META_ALT_ON != 0) wire = wire or KeyEvent.META_ALT_LEFT_ON
            if (metaState and KeyEvent.META_CTRL_ON != 0) wire = wire or KeyEvent.META_CTRL_LEFT_ON
            if (metaState and KeyEvent.META_META_ON != 0) wire = wire or KeyEvent.META_META_LEFT_ON
            return wire
        }

        private fun leftMetaBit(keyCode: Int): Int = when (keyCode) {
            KeyEvent.KEYCODE_SHIFT_LEFT -> KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
            KeyEvent.KEYCODE_CTRL_LEFT -> KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            KeyEvent.KEYCODE_ALT_LEFT -> KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
            KeyEvent.KEYCODE_META_LEFT -> KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
            else -> 0
        }

        @JavascriptInterface
        fun chooseCandidate(revision: Long, candidateId: String, token: String) = guarded(token, limited = false) {
            if (candidateId.length > MAX_CANDIDATE_ID_CHARS ||
                !candidateId.all { it in '0'..'9' || it in 'a'..'f' || it == ':' }
            ) {
                rejectedCalls += 1
                return@guarded
            }
            coordinator.choose(revision, candidateId)
        }

        /** #H 硬键盘选词通道（choosePoolCandidate 的 hw 分支）：同构
         *  chooseCandidate，带 seq 水位号（design §4.1）。 */
        @JavascriptInterface
        fun hwChoose(seq: Long, gen: Long, revision: Long, candidateId: String, token: String) = guarded(token, limited = false) {
            if (candidateId.length > MAX_CANDIDATE_ID_CHARS ||
                !candidateId.all { it in '0'..'9' || it in 'a'..'f' || it == ':' }
            ) {
                rejectedCalls += 1
                return@guarded
            }
            if (gen != hwInputGeneration) {
                Diagnostics.log("hwkey", "staleGen bridge=hwChoose gen=$gen")
                return@guarded
            }
            coordinator.hwTag(seq) { coordinator.choose(revision, candidateId) }
        }

        @JavascriptInterface
        fun pageNext(revision: Long, token: String) = guarded(token, limited = false) { coordinator.pageNext(revision) }

        @JavascriptInterface
        fun pagePrevious(revision: Long, token: String) = guarded(token, limited = false) { coordinator.pagePrevious(revision) }

        @JavascriptInterface
        fun selectMode(mode: String, token: String) = guarded(token, limited = false) {
            if (mode.length > 32) {
                rejectedCalls += 1
                return@guarded
            }
            val next = InputModeBridge.fromWire(mode)
            val ready = next?.let { engineDataReady(mode) } == true
            android.util.Log.i("FeelimeEngine", "bridge selectMode wire=$mode parsed=$next ready=$ready")
            Diagnostics.log("selectMode", "mode=${next?.wireName ?: "invalid"} ready=$ready")
            if (next == null || !ready) {
                rejectedCalls += 1
                if (next != null && !ready) {
                    // #95：旧版本的大词库门跳编过 T9（门已随编码域过滤移除，
                    // 见 BaseDictFiles 注释），残留 t9Skipped 状态与「准备中」
                    // 混同一句「请稍后再试」会误导用户干等——重新导入即恢复。
                    if (next == com.feelime.ime.engine.InputMode.T9 &&
                        com.feelime.ime.engine.BaseDictInstaller.isT9Skipped(this@FeelimeService)
                    ) {
                        pushState(
                            message = t(
                                this@FeelimeService,
                                "此词库由旧版本导入时跳过了九宫格编译；在设置的词库页重新导入该词库即可恢复",
                                "This dictionary was imported by an older version that skipped 9-key compilation. Re-import it on the Lexicon page in Settings to restore the 9-key mode",
                            ),
                            messageCode = "BASE_T9_SKIPPED",
                        )
                    } else {
                        pushState(
                            message = t(
                                this@FeelimeService,
                                "该输入法正在准备语言数据，请稍后再试",
                                "Language data is still being prepared. Try again shortly",
                            ),
                            messageCode = "ENGINE_DATA_PREPARING",
                        )
                    }
                }
                return@guarded
            }
            when (coordinator.selectMode(next)) {
                TextInputCoordinator.ModeSelectionResult.BLOCKED_SENSITIVE_EDITOR -> {
                    pushState(
                        message = t(
                            this@FeelimeService,
                            "密码输入框只能使用英文键盘",
                            "Password fields only support English Direct",
                        ),
                        messageCode = "SENSITIVE_EDITOR_DIRECT_ONLY",
                    )
                }
                else -> Unit
            }
            pushBridgeHello()
        }

        /** 键盘页选中的键盘（内置 id 或 `addon:<pkgId>`）。外挂按包内
         *  方案解析 schema；会话真正建起来之前键面不会提前换。 */
        @JavascriptInterface
        fun selectKeyboard(id: String, token: String) = guarded(token, limited = false) {
            if (id.length > 200) {
                rejectedCalls += 1
                return@guarded
            }
            val descriptor = com.feelime.ime.engine.KeyboardCatalog
                .find(this@FeelimeService, id)
            if (descriptor == null || descriptor.unavailable != null) {
                pushState(
                    message = t(
                        this@FeelimeService,
                        "该键盘当前不可用（物理键盘接管或自定义词库不兼容）",
                        "This keyboard is unavailable (hardware keyboard or custom dictionary)",
                    ),
                    messageCode = "KEYBOARD_UNAVAILABLE",
                )
                return@guarded
            }
            if (!descriptor.addon && !engineDataReady(descriptor.inputMode.wireName)) {
                pushState(
                    message = t(
                        this@FeelimeService,
                        "该输入法正在准备语言数据，请稍后再试",
                        "Language data is still being prepared. Try again shortly",
                    ),
                    messageCode = "ENGINE_DATA_PREPARING",
                )
                return@guarded
            }
            var scheme = com.feelime.ime.engine.DoublePinyinScheme.resolve(this@FeelimeService)
            if (descriptor.addon &&
                descriptor.inputMode == com.feelime.ime.engine.InputMode.DOUBLE_PINYIN
            ) {
                val addon = descriptor.addonData ?: return@guarded
                if (scheme !in addon.variants) {
                    val only = com.feelime.ime.engine.KeyboardCatalog.onlyScheme(addon)
                    if (only == null) {
                        pushState(
                            message = t(
                                this@FeelimeService,
                                "该键盘仅支持：${addon.variants.keys.joinToString("、")}",
                                "This keyboard supports: ${addon.variants.keys.joinToString(", ")}",
                            ),
                            messageCode = "SCHEME_UNSUPPORTED",
                        )
                        return@guarded
                    }
                    com.feelime.ime.engine.DoublePinyinScheme.set(this@FeelimeService, only)
                    scheme = only
                }
            }
            val resolved = runCatching {
                com.feelime.ime.engine.KeyboardCatalog
                    .resolve(this@FeelimeService, id, scheme)
            }.getOrElse { error ->
                pushState(
                    message = error.message ?: "Keyboard unavailable",
                    messageCode = "KEYBOARD_UNAVAILABLE",
                )
                return@guarded
            }
            // 持久化由协调器在真正接受选择后负责：密码框拒绝时不能
            // 先把偏好改走（codex review P2）。
            when (coordinator.selectKeyboard(resolved.mode, resolved.id)) {
                TextInputCoordinator.ModeSelectionResult.BLOCKED_SENSITIVE_EDITOR ->
                    pushState(
                        message = t(
                            this@FeelimeService,
                            "密码输入框只能使用英文键盘",
                            "Password fields only support English Direct",
                        ),
                        messageCode = "SENSITIVE_EDITOR_DIRECT_ONLY",
                    )
                else -> Unit
            }
            noteAppliedConfig()
            pushBridgeHello()
        }

        @JavascriptInterface
        fun startVoice(token: String) = guarded(token, limited = false) { startVoice() }

        /** 手写识别（design/handwriting.md §3）：payload JSON
         * {"w":..,"h":..,"strokes":[[[x,y],..],..]}。方法在 JavaBridge
         * 线程被调，guarded 转主线程后交引擎（引擎内部再转后台线程推理，
         * 立即返回；结果只经 onInkResult 回调）。 */
        @JavascriptInterface
        fun recognizeInk(reqId: Int, payload: String, token: String) =
            guarded(token, limited = false) {
                if (reqId < 0 || payload.length > HandwritingInk.MAX_PAYLOAD_CHARS) {
                    rejectedCalls += 1
                    Diagnostics.log("inkReject", "req=$reqId chars=${payload.length} reason=budget-or-id")
                    if (reqId >= 0) onInkResult(reqId, emptyList(), "failed", token)
                    return@guarded
                }
                handwritingEngine?.recognizeInk(reqId, payload, token)
            }

        @JavascriptInterface
        fun stopVoice(token: String) = guarded(token, limited = false) { stopVoice() }

        @JavascriptInterface
        fun cancelVoice(token: String) = guarded(token, limited = false) { cancelVoice() }

        @JavascriptInterface
        fun switchInputMethod(token: String) = guarded(token, limited = false) { switchIme() }

        /**
         * The height the user dragged (CSS px from the WebView,
         * where 1px == 1dp). Clamped: never below a usable keyboard, never
         * above 45% of the portrait height / half of the landscape height
         * (F key), and persisted per orientation.
         */
        @JavascriptInterface
        fun setKeyboardHeight(heightCssPx: Int, token: String) =
            guarded(token, limited = false) { setKeyboardHeightInternal(heightCssPx, immediate = false) }

        /** #55 悬浮键盘开关（spike）：切画布模式并强制重测窗口。 */
        @JavascriptInterface
        fun setFloating(on: Boolean, token: String) {
            guarded(token, limited = false) {
                if (floatingActive != on) {
                    if (on) clearInline()
                    floatingActive = on
                    if (!on) floatingRect = null
                    onMain {
                        if (!on) updateVoiceGestureExclusion(null)
                        applyChromeColor()
                        inputViewHost?.requestLayout()
                        keyboardView?.requestApplyInsets()
                    }
                }
            }
        }

        /** Only the docked voice controls need the back gesture reserved. */
        private fun updateVoiceGestureExclusion(rect: android.graphics.RectF?) {
            if (android.os.Build.VERSION.SDK_INT < 29) return
            val view = keyboardView ?: return
            if (rect == null) {
                if (view.systemGestureExclusionRects.isNotEmpty()) view.systemGestureExclusionRects = emptyList()
                return
            }
            val px = android.graphics.RectF(rect)
            val scale = resources.displayMetrics.density
            val bounds = android.graphics.Rect()
            px.set(px.left * scale, px.top * scale, px.right * scale, px.bottom * scale)
            px.roundOut(bounds)
            view.systemGestureExclusionRects = listOf(bounds)
        }

        @JavascriptInterface
        fun setVoiceCardRect(left: Float, top: Float, width: Float, height: Float, edge: Boolean, token: String) =
            guarded(token, limited = false) {
                val rect = android.graphics.RectF(left, top, left + width, top + height)
                floatingRect = rect
                onMain {
                    updateVoiceGestureExclusion(if (edge) rect else null)
                    keyboardView?.requestApplyInsets()
                }
            }

        /** #55 悬浮卡片矩形上报（css px）：驱动 touchableRegion。 */
        @JavascriptInterface
        fun setFloatingRect(left: Float, top: Float, width: Float, height: Float, token: String) =
            setVoiceCardRect(left, top, width, height, false, token)

        /** 高度卡「保存」按钮的显式提交：立即落盘。debounce 的 300ms
         *  窗口内收起键盘，IME 进程会被冻结/杀，pending 的 flush 永不
         *  执行——pref 丢、弹出（re-create）读回旧高度，用户看到的正是
         *  「提示已保存，收起再弹出高度回旧值」。 */
        @JavascriptInterface
        fun setKeyboardHeightNow(heightCssPx: Int, token: String) =
            guarded(token, limited = false) { setKeyboardHeightInternal(heightCssPx, immediate = true) }

        private fun setKeyboardHeightInternal(heightCssPx: Int, immediate: Boolean) {
            val landscape =
                resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            if (heightCssPx == 0) {
                // Reset this orientation; do not let a queued drag save put
                // the old value back after the user restores the default.
                if (pendingHeightLandscape == landscape) {
                    main.removeCallbacks(flushHeightPref)
                    pendingHeightWrite = 0
                }
                val resetOk = getSharedPreferences("feelime_keyboard", MODE_PRIVATE).edit()
                    .remove(if (landscape) "keyboard_height_landscape" else "keyboard_height_portrait")
                    .commit()
                if (immediate) {
                    evaluate("window.Feelime && window.Feelime.onHeightSaved && window.Feelime.onHeightSaved($resetOk)")
                }
                keyboardHeightOverride = 0
                (keyboardView?.parent as? View)?.requestLayout()
                pushBridgeHello()
                return
            }
            val metrics = resources.displayMetrics
            val physical = (heightCssPx * metrics.density).toInt()
 // C: the old landscape budget (screen/3) sat BELOW the
            // 170dp floor, so coerceIn(min, min) pinned every drag to the
            // same value - the gesture read as dead. Half the screen lifts
            // the ceiling back above the floor.
            // round-6: 与 hello heightFloor 同源（226），见上方注释。
            val min = dp(if (landscape) 170 else 226)
 // the landscape ceiling is a fraction of the REAL
            // screen (app-space heightPixels drops the system bars and landed
            // BELOW the keyboard's content minimum - bottom row clipped).
            // round-8: 竖屏 45% 同理必须用真屏——IME 上下文的 heightPixels
            // 是 app-space（≈2267，比真屏少状态栏），45% 只有 340css：设置
            // 页滑杆按真屏给到 361，这里会把回推值钳回 340 并 debounce 写
            // 回 pref，滑杆 360/键盘 340 的「调节不生效」就是这么来的
            // （真机实录：361 落盘 1083 被回写 1020 覆盖）。
            val max = if (landscape) landscapeCeilPx() else (realHeightPixels() * 45) / 100
            val clamped = physical.coerceIn(min, maxOf(min, max))
            if (clamped != keyboardHeightOverride) {
                keyboardHeightOverride = clamped
                (keyboardView?.parent as? View)?.requestLayout()
            }
            // A: the drag flushes one call per frame - commit the
            // pref on a debounce so the flash never rides a disk write.
            pendingHeightWrite = clamped
            pendingHeightLandscape = landscape
            main.removeCallbacks(flushHeightPref)
            if (immediate) flushHeightPrefCommit(notify = true)
            else main.postDelayed(flushHeightPref, HEIGHT_PREF_DEBOUNCE_MS)
            android.util.Log.i("FeelimeBridge", "setKeyboardHeight css=$heightCssPx px=$clamped orientation=${if (landscape) "landscape" else "portrait"}")
        }

        /** #27 手势条区域跟主题色：键盘页把当前主题底色（或背景图模式
         * 的 transparent）推过来，native 把 IME 窗口的 navigationBarColor
         * 与窗口背景都涂成该色。真机定罪口径（MIUI）：WebView 铺不满
         * 手势条时露黑的是系统导航栏涂层或窗口背景，三层（CSS/nav/
         * window）同色后无论 OEM 哪层胜出都不再穿帮。 */
        @JavascriptInterface
        fun setChromeColor(color: String, token: String) = guarded(token, limited = false) {
            val parsed = parseChromeColor(color)
            if (parsed == null) return@guarded
            chromeColor = parsed
            applyChromeColor()
        }

        /** A popup moved into the float band above the keyboard -
         * the band must become touchable until it closes (onComputeInsets
         * reads overlayOpen). The requestLayout ride makes the IME recompute
         * its insets on the next traversal. */
        @JavascriptInterface
        fun setOverlayOpen(open: Boolean, token: String) = guarded(token, limited = false) {
            onMain {
                if (overlayOpen == open) return@onMain
                if (open) clearInline()
                overlayOpen = open
                (keyboardView?.parent as? View)?.requestLayout()
                android.util.Log.i("FeelimeBridge", "setOverlayOpen open=$open")
            }
        }

        @JavascriptInterface
        fun hideKeyboard(token: String) = guarded(token, limited = false) { onMain {
            Diagnostics.log("ui", "hideRequest src=jsKey")
            requestHideSelf(0)
        } }

        @JavascriptInterface
        fun openSetup(token: String) = onMain { openSetup() }
        // 2026-09-25 定罪（diag_trace.log 实录）：openSetupPage 走 guarded
        // 时被 token 世代失配拦过——用户点 tile 的瞬间键盘 WebView 可能
        // 处于 hello 前后窗口（onCreateInputView/reloadKeyboardFiles 换
        // token 后旧页面还握着旧 token）。导航到自家设置页是用户明确
        // 点击意图、无数据面风险，不该被 token 门闸拦：openSetup/
        // openSetupPage 改为无条件执行。数据类桥调用仍走 guarded。
        @JavascriptInterface
        fun openSetupPage(page: String, token: String) = onMain {
            // route 诊断链 1/3（Diagnostics，开关控制，仅锚 id 无用户
            // 数据）：tile→桥入口。
            Diagnostics.log("route", "openSetupPage page=$page")
            // 必须显式限定外类：裸调 openSetup(page) 会解析到本类桥方法
            // openSetup(token)——单 String 参数同形，page 被当 token 吃掉，
            // SETUP_PAGE_EXTRA 落空 → 设置页只开首页不定位（用户实测
            // 「跳了但没到对应设置项」，diag_trace issued page= 空定罪）。
            this@FeelimeService.openSetup(page)
        }

        /** 定制键盘 JSON 的说明文档（#29-8）：固定官方地址，不收任意
         *  URL——WebView 侧不该能驱动任意 intent 跳转。 */
        @JavascriptInterface
        fun openDocs(token: String) = guarded(token, limited = false) {
            runCatching {
                startActivity(
                    android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://feelime.github.io/custom-keyboard.html"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }

        /** 定制按键 [open:URI]（§15）：点按打开外部应用/网页。只收
         *  http(s) 或应用自定义 scheme 的 data URI——intent:// 能夹带
         *  组件信息走私任意跳转，与 openDocs「不收任意 URL」同一安全
         *  姿态，桥侧再校验一次（表单侧 parseTapDsl 已挡过）。键盘
         *  正显示时进程有可见窗口，startActivity 不受 BAL 限制。 */
        @JavascriptInterface
        fun openLink(uri: String, token: String) = guarded(token, limited = false) {
            val clean = uri.trim()
            val scheme = clean.substringBefore(':', "").lowercase()
            val schemeOk = !clean.contains('[') && !clean.contains(']') &&
                (scheme == "http" || scheme == "https" ||
                    (scheme.isNotEmpty() && scheme.matches(Regex("[a-z][a-z0-9+.\\-]*")) &&
                        scheme !in OPEN_LINK_BLOCKED_SCHEMES))
            if (!schemeOk) {
                Diagnostics.log("route", "openLink rejected scheme=$scheme")
                return@guarded
            }
            val launched = runCatching {
                startActivity(
                    android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(clean))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            if (launched.isFailure) {
                // 未安装目标应用 / 没有 Activity 认领该 scheme。
                Diagnostics.log("route", "openLink no handler")
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(
                        applicationContext, com.feelime.ime.R.string.open_link_failed,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            } else {
                Diagnostics.log("route", "openLink startActivity ok")
            }
        }

        /** design §15: the custom-keyboard table's native mirror (the
         * settings page edits the same store). Synchronous prefs read on the
         * bridge thread; empty string = unset, "disabled" = the settings
         * switch turned the custom layer off (the keyboard must
         * be able to tell that apart from unset, or the switch is a no-op). */
        @JavascriptInterface
        fun customKeys(token: String): String {
            if (token != pageToken) return ""
            return com.feelime.ime.CustomKeysStore(applicationContext).syncAnswer()
        }

        /** #41 二轮：输入统计浮层数据（同步返回 JSON，token 门闸同款）。 */
        @JavascriptInterface
        fun inputStats(token: String): String {
            if (token != pageToken) return ""
            return InputStats.snapshotJson(applicationContext)
        }

        @JavascriptInterface
        fun setCustomKeys(json: String, token: String) = guarded(token, limited = false) {
            if (json.isNotEmpty() && json.length <= MAX_JSON_CHARS) {
                com.feelime.ime.CustomKeysStore(applicationContext).save(json, enabled = true)
            }
        }

        /** 键盘页把 localStorage 里设置级的键镜像上来（备份数据源，
         * docs/design/userdata.md §1.4）：握手后与这些键变化时各调一次。
         * 只收录白名单键，最近符号/emoji 等使用痕迹不进备份。
         * 返回递增的 rev——键盘页存下它，握手时与原生比对决定
         * 谁更新（设置页导入会让 rev 跳号，键盘页据此拉取恢复值）。
         *
         * codex 评审 P2-6 收口：旧实现用上传键【整表替换】镜像——键盘
         * 上传 5 个键就会把设置页刚写的键（如 feelime_mode_order）抹掉。
         * 现改为合并进既有镜像；载荷内嵌 __rev（键盘侧最后见到的 rev）
         * 做 CAS：不匹配说明镜像已被别人推进，返回 "-1" 让键盘先拉取
         * 再重推。旧键盘不带 __rev（<0）不比较，维持旧语义。 */
        @JavascriptInterface
        fun pushStores(json: String, token: String): String = guardedStore(token) {
            if (json.isEmpty() || json.length > MAX_JSON_CHARS) return@guardedStore ""
            runCatching {
                val parsed = JSONObject(json)
                val baseRev = parsed.optInt("__rev", -1)
                synchronized(com.feelime.ime.StoreMirrorLock) {
                    val mirror = readStoresMirror()
                    val mirrorRev = mirror.optInt("rev", 0)
                    if (baseRev >= 0 && mirrorRev != baseRev) return@runCatching "-1"
                    // 合并而非替换：未上传的键保留镜像现值。
                    val merged = mirror.optJSONObject("values") ?: JSONObject()
                    for (key in com.feelime.ime.backup.UserdataBackup.WEBVIEW_STORE_KEYS) {
                        val value = parsed.opt(key) ?: continue
                        merged.put(key, value)
                    }
                    val nextRev = mirrorRev + 1
                    val payload = JSONObject().put("rev", nextRev).put("values", merged)
                    com.feelime.ime.backup.AndroidPrefs(applicationContext)
                        .put(
                            com.feelime.ime.backup.UserdataBackup.WEBVIEW_PREFS,
                            com.feelime.ime.backup.UserdataBackup.WEBVIEW_KEY,
                            payload.toString(),
                        )
                    nextRev.toString()
                }
            }.getOrDefault("")
        }

        /** 键盘页握手时拉取镜像（rev + 白名单值）。rev 大于本地已见的值，
         * 说明设置页恢复过备份，键盘页先落地恢复值再继续。 */
        @JavascriptInterface
        fun getStores(token: String): String = guardedStore(token) {
            readStoresMirror().toString()
        }

        private fun readStoresMirror(): JSONObject {
            val raw = com.feelime.ime.backup.AndroidPrefs(applicationContext)
                .all(com.feelime.ime.backup.UserdataBackup.WEBVIEW_PREFS)
                .get(com.feelime.ime.backup.UserdataBackup.WEBVIEW_KEY) as? String
            return runCatching { JSONObject(raw ?: "{}") }.getOrDefault(JSONObject())
        }

        /** stores 通道的守卫：与 guarded 相同的 token 校验，但不限流、
         * 可携带返回值。 */
        private fun guardedStore(token: String, action: () -> String): String {
            if (token != pageToken || !pageReady) return ""
            return action()
        }

        /** The panel add/edit inputs report focus here so editor
         * writes can be redirected into them (see panelInputActive). */
        @JavascriptInterface
        fun panelInput(active: Boolean, token: String) = guarded(token, limited = false) {
            panelInputRequested = active
            pendingPanelSelection = null
            val generation = ++panelRouteGeneration
            coordinator.acceptCurrentComposition {
                if (generation == panelRouteGeneration) {
                    panelInputActive = active
                    if (active) coordinator.onInputTargetSelection(-1, -1)
                    else coordinator.onInputTargetSelection(hostSelectionStart, hostSelectionEnd)
                }
            }
        }

        /** 中文联想点击（docs/design/association.md §3）：写入编辑器，
         * 然后以该词为前词给出连续联想。 */
        @JavascriptInterface
        fun commitAssoc(text: String, token: String) = guarded(token, limited = false) {
            if (text.isEmpty() || text.length > 32) return@guarded
            onMain {
                if (panelInputActive) return@onMain
                val context = ++associationContextGeneration
                val editor = inputConnectionGeneration
                val panel = panelRouteGeneration
                coordinator.pasteExternal(text) { input ->
                    // 自己的 Reset 也会推进结果代际；先等它落地，再创建后继请求。
                    // 等待期间收起/切编辑器/切面板的点击，不能在新上下文里重启联想。
                    if (input == coordinator.userInputGeneration && context == associationContextGeneration &&
                        editor == inputConnectionGeneration &&
                        panel == panelRouteGeneration && !panelInputActive && readAssociation(applicationContext)
                    ) requestAssociation(text)
                }
            }
        }

        @JavascriptInterface
        fun panelSelection(start: Int, end: Int, session: Int, token: String) = guarded(token, limited = false) {
            if (!panelComposeSupported || !panelInputRequested || start < 0 || end < 0 || session < 0) {
                rejectedCalls += 1
                return@guarded
            }
            pendingPanelSelection = Triple(start, end, session)
            val generation = panelRouteGeneration
            // Capture every field transition in the same input queue. A
            // mutable latest selection would send keys typed in B into C
            // when A's event is still waiting on the main looper.
            coordinator.acceptCurrentComposition {
                if (generation == panelRouteGeneration && panelInputActive) {
                    panelSession = session
                    coordinator.onInputTargetSelection(start, end)
                }
            }
        }

        @JavascriptInterface
        fun panelFlush(session: Int, token: String) = guarded(token, limited = false) {
            if (!panelComposeSupported || !panelInputRequested ||
                session != (pendingPanelSelection?.third ?: panelSession)) {
                rejectedCalls += 1
                return@guarded
            }
            val generation = panelRouteGeneration
            coordinator.acceptCurrentComposition {
                if (generation == panelRouteGeneration && panelInputActive && session == panelSession) {
                    val payload = JSONObject().put("session", session)
                    evaluate("window.Feelime && window.Feelime.onPanelFlushed && window.Feelime.onPanelFlushed($payload)")
                }
            }
        }

        /** Phrase CRUD happens IN the favorites panel (the bridge
         * calls below); the old native-manager deep link is gone.
         * [rank] is the 1-based candidate slot for exact code
         * matches (default 1 = pool head, as before rank slots existed). */
        @JavascriptInterface
        fun savePrivatePhrase(id: String, text: String, code: String, rank: Int, hint: String, token: String) =
            guarded(token, limited = false) {
                if (id.length > 64 || text.isBlank() || text.length > 200 || code.length > 12 ||
                    rank !in 1..99 || hint.length > 24) {
                    rejectedCalls += 1
                    return@guarded
                }
                if (id.isEmpty()) favoritesStore.add(text, code, rank, hint.trim())
                else favoritesStore.update(id, text, code, rank, hint.trim())
            }

        @JavascriptInterface
        fun privatePhraseForEdit(id: String, token: String): String = guardedStore(token) {
            favoritesStore.items().firstOrNull { it.id == id && it.privateHint != null }?.text.orEmpty()
        }

        @JavascriptInterface
        fun commitPrivatePhrase(id: String, token: String) = guarded(token, limited = false) {
            if (!isInputViewShown || panelInputActive) return@guarded
            val item = favoritesStore.items().firstOrNull { it.id == id && it.privateHint != null } ?: return@guarded
            if (!isValidCommitPayload(item.text, InputExperiencePrefs.PASTE_CODE_POINTS)) return@guarded
            stopTypewriterForUserAction()
            coordinator.pasteExternal(item.text, countStats = false)
        }

        @JavascriptInterface
        fun favoritesAdd(text: String, code: String, rank: Int, token: String) = guarded(token, limited = false) {
            if (text.isEmpty() || text.length > MAX_JSON_CHARS || code.length > 12 ||
                rank < 1 || rank > 99
            ) {
                rejectedCalls += 1
                return@guarded
            }
            favoritesStore.add(text, code.trim(), rank)
        }

        @JavascriptInterface
        fun favoritesUpdate(id: String, text: String, code: String, rank: Int, token: String) = guarded(token, limited = false) {
            if (id.isEmpty() || id.length > 64 || text.isEmpty() ||
                text.length > MAX_JSON_CHARS || code.length > 12 ||
                rank < 1 || rank > 99
            ) {
                rejectedCalls += 1
                return@guarded
            }
            favoritesStore.update(id, text, code.trim(), rank)
        }

        @JavascriptInterface
        fun favoritesRemove(id: String, token: String) = guarded(token, limited = false) {
            if (id.isEmpty() || id.length > 64) {
                rejectedCalls += 1
                return@guarded
            }
            favoritesStore.remove(id)
        }

        @JavascriptInterface
        fun favoritesMove(id: String, to: Int, token: String) = guarded(token, limited = false) {
            if (id.isEmpty() || id.length > 64 || to < 0 || to > 200) {
                rejectedCalls += 1
                return@guarded
            }
            favoritesStore.move(id, to)
        }

        @JavascriptInterface
        fun reloadKeyboard(token: String) = guarded(token, limited = false) {
            onMain { reloadKeyboardFiles() }
        }

        @JavascriptInterface
        fun requestState() {
            onMain {
                pushBridgeHello()
                pushState()
                pushEditorInfo()
            }
        }

        /** Shared payload validation for the two literal-commit bridges:
         * non-empty, within [MAX_COMMIT_CODE_POINTS], no NUL and no
         * unpaired surrogates. */
        private fun isValidCommitPayload(text: String, limit: Int = MAX_COMMIT_CODE_POINTS): Boolean =
            text.isNotEmpty() &&
                text.codePointCount(0, text.length) <= limit &&
                runCatching {
                    var index = 0
                    while (index < text.length) {
                        val codePoint = text.codePointAt(index)
                        // Reject NUL and unpaired surrogates (not valid text).
                        if (codePoint == 0) return@runCatching false
                        if (Character.isHighSurrogate(text[index]) &&
                            (index + 1 >= text.length || !Character.isLowSurrogate(text[index + 1]))
                        ) {
                            return@runCatching false
                        }
                        if (Character.isLowSurrogate(text[index])) return@runCatching false
                        index += Character.charCount(codePoint)
                    }
                    true
                }.getOrDefault(false)

        /** Panel paste (clipboard/favorites): multi-code-point external commit. */
        @JavascriptInterface
        fun commitText(text: String, token: String) = guarded(token, limited = false) {
            if (!isValidCommitPayload(text)) {
                rejectedCalls += 1
                return@guarded
            }
            // 目录内左符号经字面通道进来=键盘侧成对门闸没放行（组合中、
            // 开关/分组状态不同步）。与 key 通道同理留痕（2026-11-20）。
            if (text.length == 1 && text in TextInputCoordinator.PAIRED_SYMBOLS &&
                readPairedSymbols(this@FeelimeService)
            ) {
                Diagnostics.log("pair", "symbolViaCommitText char=$text")
                android.util.Log.i("FeelimePair", "symbolViaCommitText char=$text")
            }
            // #41 字数统计：JS 直发文本走 pasteExternal→editor.commitText，
            // 计数点在 InputConnectionEditorPort（此处再加会双计）。
            coordinator.pasteExternal(text)
        }

        /** Panel paste that is NOT typing (issue #44): clipboard/favorites
         * entries land through the same channel but must not feed #41
         * stats. Uses its own larger paste limit; scalar validation matches [commitText]. */
        @JavascriptInterface
        fun pasteText(text: String, token: String) = guarded(token, limited = false) {
            if (!isValidCommitPayload(text, InputExperiencePrefs.PASTE_CODE_POINTS)) {
                rejectedCalls += 1
                return@guarded
            }
            stopTypewriterForUserAction()
            coordinator.pasteExternal(text, countStats = false)
        }

        /** Clipboard char-by-char input (issue #140): commits grapheme-by-grapheme
         *  into the editor bound at start; stops on editor switch, view hide,
         *  manual cursor move, user typing, or explicit stop button. */
        @JavascriptInterface
        fun typewriteText(text: String, token: String) = guarded(token, limited = false) {
            if (!isValidCommitPayload(text, InputExperiencePrefs.PASTE_CODE_POINTS)) {
                rejectedCalls += 1
                return@guarded
            }
            if (!isInputViewShown || panelInputActive || isSensitiveEditor()) return@guarded
            clipboardTypewriter.start(text, inputConnectionGeneration)
        }

        @JavascriptInterface
        fun stopTypewrite(token: String) = guarded(token, limited = false) {
            clipboardTypewriter.stop("user_stop")
        }

        /** Candidate-bar ×: abort composition, restore the toolbar.
         * During a voice session the editor span belongs to the ASR partial,
         * so only the engine pinyin buffer is reset . */
        @JavascriptInterface
        fun clearComposing(token: String) = guarded(token, limited = false) {
            onMain {
                coordinator.clearComposing(scrubEditor = state == VoiceState.IDLE)
            }
        }

        /** Delete the highlighted candidate from the engine's
         * user lexicon (librime Shift+Delete channel). Old keyboards never
         * call this; older APKs simply lack the method and the keyboard
         * feature-detects it. */
        @JavascriptInterface
        fun deleteHighlightedCandidate(token: String) = guarded(token, limited = false) {
            onMain { coordinator.deleteHighlighted() }
        }

        /** Delete ANY candidate by pool id (seek + move highlight
         * + Shift+Delete). Same id alphabet as chooseCandidate. */
        @JavascriptInterface
        fun deleteCandidate(revision: Long, candidateId: String, token: String) =
            guarded(token, limited = false) {
                if (candidateId.length > MAX_CANDIDATE_ID_CHARS ||
                    !candidateId.all { it in '0'..'9' || it in 'a'..'f' || it == ':' }
                ) {
                    rejectedCalls += 1
                    return@guarded
                }
                onMain { coordinator.deleteCandidate(candidateId) }
            }

        @JavascriptInterface
        fun getClipboard(token: String) = guarded(token, limited = false) {
            onMain { pushClipboard() }
        }

        @JavascriptInterface
        fun dismissPrivateClip(viewId: String, token: String) = guarded(token, limited = true) {
            if (viewId != voiceViewId.toString() || !isInputViewShown || panelInputActive) return@guarded
            clipboardStore.dismissPrivateClip(isSensitiveEditor())
            pushClipboard()
        }

        @JavascriptInterface
        fun pastePrivateClip(viewId: String, token: String) = guarded(token, limited = true) {
            if (viewId != voiceViewId.toString() || !isInputViewShown ||
                panelInputActive || !clipboardStore.hasPrivateClip(isSensitiveEditor())) return@guarded
            // Do not retry a menu command: delivery does not imply insertion.
            // Keep private text out of JS, the engine, history and statistics.
            val connection = currentInputConnection ?: return@guarded
            stopTypewriterForUserAction()
            coordinator.onUntrackedEditorMutation()
            val direct = EditorActionFallback.directPrivatePaste(currentInputEditorInfo?.packageName, isSensitiveEditor())
            val text = if (direct) clipboardStore.privateTextForPaste() else null
            runCatching {
                if (text != null && isValidCommitPayload(text, InputExperiencePrefs.PASTE_CODE_POINTS)) {
                    connection.commitText(text, 1)
                } else {
                    connection.performContextMenuAction(android.R.id.paste)
                }
            }
        }

        @JavascriptInterface
        fun pasteClipboardItem(id: String, token: String) = guarded(token, limited = true) {
            if (!isPanelId(id)) {
                rejectedCalls += 1
                return@guarded
            }
            if (!isInputViewShown || isSensitiveEditor()) return@guarded
            val text = clipboardStore.itemById(id)?.text ?: return@guarded
            if (!isValidCommitPayload(text, InputExperiencePrefs.PASTE_CODE_POINTS) || panelInputActive) return@guarded
            // 顶栏只有裁剪过的预览，必须用原文判断验证码，保留前导零。
            if (text.length in 1..6 && text.all { it in '0'..'9' }) {
                clipboardTypewriter.start(text, inputConnectionGeneration)
            } else {
                stopTypewriterForUserAction()
                coordinator.pasteExternal(text, countStats = false)
            }
        }

        @JavascriptInterface
        fun removeClipboard(id: String, token: String) = guarded(token, limited = true) {
            if (!isPanelId(id)) {
                rejectedCalls += 1
                return@guarded
            }
            // Push only after the mutation lands, or the panel re-renders the
            // pre-removal list . The store serializes its mutations onto the
            // main thread itself (same thread as the capture paths).
            clipboardStore.remove(id)
            main.post { pushClipboard() }
        }

        @JavascriptInterface
        fun removeClipboardItems(ids: String, token: String) = guarded(token, limited = true) {
            if (!isInputViewShown || isSensitiveEditor() || ids.length > 2000 * 17) return@guarded
            val selected = ids.split(',')
            if (selected.size > 2000 || !selected.all { isPanelId(it) }) {
                rejectedCalls += 1
                return@guarded
            }
            clipboardStore.removeNow(selected.toSet())
            pushClipboard()
        }

        @JavascriptInterface
        fun updateClipboard(id: String, text: String, requestId: Int, token: String) = guarded(token, limited = true) {
            if (!isPanelId(id) || requestId <= 0) {
                rejectedCalls += 1
                return@guarded
            }
            onMain {
                val success = text.length <= 16 * 1024 * 1024 && !isSensitiveEditor() && clipboardStore.updateNow(id, text)
                pushClipboard()
                val result = JSONObject().put("requestId", requestId).put("success", success)
                evaluate("window.Feelime && window.Feelime.onClipboardEdited && window.Feelime.onClipboardEdited($result)")
            }
        }

        @JavascriptInterface
        fun undoClipboardDelete(token: String) = guarded(token, limited = true) {
            onMain {
                if (!isSensitiveEditor()) {
                    if (!clipboardStore.undoRemoveNow() && clipboardStore.canUndo()) {
                        val msg = com.feelime.ime.t(applicationContext, "剪贴板容量不足，无法恢复", "Clipboard capacity is too small to restore this item")
                        evaluate("window.Feelime && window.Feelime.showToast && window.Feelime.showToast(${JSONObject.quote(msg)})")
                    }
                }
                pushClipboard()
            }
        }

        @JavascriptInterface
        fun clearClipboard(token: String) = guarded(token, limited = true) {
            clipboardStore.clear()
            main.post {
                if (InputExperiencePrefs.enabled(this@FeelimeService, "clipboardClearHaptic") && readKeyHapticEnabled(this@FeelimeService)) playKeyHaptic()
                pushClipboard()
            }
        }

        @JavascriptInterface
        fun getFavorites(token: String) = guarded(token, limited = false) {
            onMain { pushFavorites() }
        }

        @JavascriptInterface
        fun removeFavorite(id: String, token: String) = guarded(token, limited = true) {
            if (!isPanelId(id)) {
                rejectedCalls += 1
                return@guarded
            }
            background.execute {
                favoritesStore.remove(id)
                main.post { pushFavorites() }
            }
        }

        /** Panel ids are hex timestamps (PanelStore idCounter format). */
        private fun isPanelId(id: String): Boolean =
            id.isNotEmpty() && id.length <= 16 && id.all { it in '0'..'9' || it in 'a'..'f' }

        /** Token gate plus the 25/s sliding-window throttle for repeatable keys. */
        private fun guarded(token: String, limited: Boolean, action: () -> Unit) {
            onMain {
                if (token != pageToken || !pageReady) {
                    rejectedCalls += 1
                    return@onMain
                }
                if (limited && !throttleAllows()) {
                    rejectedCalls += 1
                    // #12 复发取证：节流拒绝此前完全静默（只计数），现场
                    // 无法排除；限频 1s 一条留痕。
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastThrottleDiag > 1000) {
                        lastThrottleDiag = now
                        Diagnostics.log("bridge", "rejected kind=throttle")
                    }
                    return@onMain
                }
                action()
            }
        }

        private fun throttleAllows(): Boolean {
            val now = android.os.SystemClock.elapsedRealtime()
            while (callTimes.isNotEmpty() && now - callTimes.first() > 1000) callTimes.removeFirst()
            if (callTimes.size >= CALLS_PER_SECOND) return false
            callTimes.addLast(now)
            return true
        }
    }

    private fun isSensitiveEditor(info: EditorInfo? = currentInputEditorInfo): Boolean =
        com.feelime.ime.engine.InputSensitivity.isSensitive(info?.inputType)

    private fun isTerminalLikeEditor(info: EditorInfo?): Boolean =
        info != null && info.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL

    /**
     * Editors whose VISIBLE text surface is not the
     * InputConnection buffer at all. xterm.js-style web terminal shells
     * (Tauri-based WebView hosts) mirror committed text into a hidden helper
     * textarea: snapshots read "abc" and setSelection callbacks report the
     * caret moving, while the terminal cursor never follows - only real
     * key events reach it (device-logged 2026-09-07; Found the
     * same lie for deletion). Whole-app terminal shells are listed here so
     * cursor scrub rides the arrow-key channel; mixed hosts (browsers)
     * must NOT be listed - their ordinary text fields need the snapshot
     * path. Native terminals keep the TYPE_NULL detection above.
     */
    private fun isKeyEventCursorEditor(info: EditorInfo?): Boolean {
        if (isTerminalLikeEditor(info)) return true
        return info?.packageName in KEY_EVENT_CURSOR_PACKAGES
    }

    private fun blocked() = WebResourceResponse(
        "text/plain",
        "UTF-8",
        403,
        "Blocked",
        emptyMap(),
        java.io.ByteArrayInputStream(ByteArray(0)),
    )

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    /** Real display height (physical px, rotation-aware). The APP-space
     * heightPixels excludes the system bars, so a cap derived from it sits
     * below the keyboard's own content minimum once Grew the
     * landscape toolbar - the bottom key row clipped on every landscape
     * device (AVD 1080x2400: cap 508px vs content 522px).
     * caps must be fractions of the REAL screen. */
    private fun realHeightPixels(): Int {
        return if (android.os.Build.VERSION.SDK_INT >= 30) {
            val wm = getSystemService(android.view.WindowManager::class.java)
            wm?.maximumWindowMetrics?.bounds?.height() ?: resources.displayMetrics.heightPixels
        } else {
            val real = android.util.DisplayMetrics()
            // Context.getDisplay 在 <30 是 greylist test-api（codex P2：
            // 官方清单当前放行，但属非 SDK 依赖，ROM 收紧即崩）——低版本
            // 走公开的 WindowManager.defaultDisplay。
            @Suppress("DEPRECATION")
            getSystemService(android.view.WindowManager::class.java)?.defaultDisplay?.getRealMetrics(real)
            if (real.heightPixels > 0) real.heightPixels else resources.displayMetrics.heightPixels
        }
    }

    /** Persisted keyboard height for the CURRENT orientation (physical px,
     * 0 when unset). . */
    private fun storedKeyboardHeight(): Int {
        val prefs = getSharedPreferences("feelime_keyboard", MODE_PRIVATE)
        val landscape =
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        return prefs.getInt(if (landscape) "keyboard_height_landscape" else "keyboard_height_portrait", 0)
    }

    // ===== Keyboard-side prefs (mode-fallback §3/§4). Values live in the
    // feelime_keyboard prefs file; the settings app writes them through
    // SettingsBridge and broadcasts ACTION_KEYBOARD_PREFS_CHANGED. Invalid
    // persisted values fall back to the defaults (the backup whitelist
    // validates on restore too). =====

    private fun keyboardPrefs() = getSharedPreferences(KEYBOARD_PREFS_FILE, MODE_PRIVATE)

    /** Bottom blank strip below the key rows, in dp (== CSS px in this
     *  WebView). Default 0 keeps the rows flush with the screen bottom. */
    private fun bottomPadDp(): Int = readBottomPadDp(this)

    private fun bottomPadPx(): Int =
        (bottomPadDp() * resources.displayMetrics.density).toInt()

    fun feelScrubSpeed(): Int = readFeelScrubSpeed(this)

    fun feelHoldMs(): Int = readFeelHoldMs(this)

    fun feelPopupSnap(): Int = readFeelPopupSnap(this)

    /** 候选字号档位（issue #2）：0=正常 1=大 2=更大。 */
    private fun candidateFont(): Int = readCandidateFont(this)

    private fun keycapFont(): Int = readKeycapFont(this)

    /** 拼音字号档位（issue #8）：0=标准 1=大 2=特大。 */
    private fun preeditFont(): Int = readPreeditFont(this)

    /** Current system area overlapped by the keyboard. WindowMetrics avoids
     * decor insets already consumed by InputMethodService; layout callbacks
     * recheck overlap after the window has moved or changed orientation. */
    @Suppress("DEPRECATION")
    /** 测量/推送路径的安全区快照：动画中不读实时位置（真机实录
     *  2026-09-27 ace：调高时 ColorOS 的 inset 动画期间 getLocationOnScreen
     *  返回瞬时值 → overlap=0 → onMeasure 把安全区扣掉、窗口瞬间矮
     *  24px（用户看到「下沉压把手」），动画后采纳链修正再浮回。安全区
     *  尺寸本质是系统属性，不是 view 瞬时位置的函数：measure/hello 一律
     *  用已采纳快照，实时读数只留给 onBottomInsetChanged 的 settle 采
     *  样（动画结束后它读到稳定值，与快照一致即无事发生）。 */
    private fun safeBottomSnapshot(): Int =
        if (lastSafeBottom >= 0) lastSafeBottom else navBottomInset()

    private fun navBottomInset(): Int {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val metrics = getSystemService(android.view.WindowManager::class.java).currentWindowMetrics
            // Gesture-start regions can be larger than the visible system
            // bar. Reserve drawing/tap occlusion, not that entire region.
            val types = android.view.WindowInsets.Type.navigationBars() or
                android.view.WindowInsets.Type.tappableElement()
            // oplus gesture nav: the collapse/switch handles sit higher than
            // the reported nav reserve (ace: reserve 16px, handles ~24dp).
            val floor = oplusInsetFloor()
            // IME 自己绘制的导航栏可能比 WindowMetrics 报告的系统手势条更高。
            // 和框架 NavigationBarController 使用同一个 decor inset，避免底行被其遮挡；
            // decor 已消费/尚未到达时仍保留 WindowMetrics 的有效读数。
            val decorBottom = window?.window?.decorView?.rootWindowInsets
                ?.getInsets(types)?.bottom ?: 0
            val reserved = maxOf(metrics.windowInsets.getInsets(types).bottom, decorBottom, floor)
            if (reserved == 0) return 0
            // #39 横屏底部【恢复】safe area（用户 2026-10-07 复核拍板）：
            // 导航条可见性跟随宿主 app，第三方 app 里 IME 的 hide 藏不掉
            // 小白条——末行贴底会被小白条遮挡、底部手势区还会吞按键
            // 触摸。保留预留让小白条浮在背景带上（applyLandscapeNavBars
            // 的 hide 仍保留：自家 app 场景能藏则更干净，藏不掉也无害）。
            if (reserved > 0) {
                // Decor insets may already be consumed by InputMethodService.
                // Reserve only the part our actual WebView overlaps; windows
                // already placed above the system area need no second padding.
                // Read only while the keyboard is actually shown: mid-animation
                // the view's on-screen position is transient and every read is
                // garbage (device gate: a show/hide flip briefly reported the
                // full reserve and hello budgeted 11px the view never grows).
                val view = keyboardView
                if (isInputViewShown && view != null && view.isLaidOut && view.height > 0) {
                    val location = IntArray(2)
                    view.getLocationOnScreen(location)
                    val bottom = location[1] + view.height
                    val overlap = (bottom - (metrics.bounds.bottom - reserved)).coerceIn(0, reserved)
                    lastShownSafeBottom = overlap
                    return overlap
                }
                // Hidden or not yet laid out: the overlap cannot be measured
                // now, and the old full-reserve guess here reported an inset
                // the shown-state measure never grows the view by - hello
                // then budgets safe rows the view doesn't have (device gate:
                // a pad flip moved --safe-bottom 0→11px and shrank rows
                // 46→43). Report the last value observed while visible; on a
                // cold process (or before the first show) that history is 0,
                // and pushing 0 makes the keyboard's first frames draw rows
                // over the gesture handles until the settle pass corrects it
                // (真机实录：弹出先下沉压把手、300ms 后上移). The view is
                // bottom-anchored, so once laid out the measured overlap
                // equals the full reserve anyway - falling back to the
                // system-reported reserve costs nothing and removes the dip.
                return if (lastShownSafeBottom > 0) {
                    lastShownSafeBottom.coerceIn(0, reserved)
                } else {
                    reserved
                }
            }
        }
        val insets = window?.window?.decorView?.rootWindowInsets
        val reported = if (android.os.Build.VERSION.SDK_INT >= 29 && insets != null) {
            maxOf(insets.systemWindowInsetBottom, insets.tappableElementInsets.bottom)
        } else insets?.systemWindowInsetBottom ?: 0
        return effectiveBottomInset(reported)
    }

    /** API≤29 fallback (navBottomInset reads WindowMetrics on 30+ and
     * applies oplusInsetFloor() there): apply the oplus gesture floor,
     * otherwise the legacy behaviour - keep a reported inset, and when
     * the system reports none, estimate from navigation_bar_height
     * (landscape only, capped at 32dp). */
    private fun effectiveBottomInset(reported: Int): Int {
        val floor = oplusInsetFloor()
        if (floor > 0) return maxOf(reported, floor)
        if (reported > 0) return reported
        if (resources.configuration.orientation !=
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ) return 0
        if (navInsetFallback < 0) {
            val id = resources.getIdentifier("navigation_bar_height", "dimen", "android")
            val raw = if (id > 0) resources.getDimensionPixelSize(id) else 0
            navInsetFallback = minOf(raw, (32 * resources.displayMetrics.density).toInt())
        }
        return navInsetFallback
    }

    /** 24dp floor on oplus gesture nav - the collapse-keyboard /
     * IME-switcher handles draw above the reported nav reserve (ace:
     * reserve 16px, handles ~24dp, issue #5). Resolved once per process;
     * 0 = not an oplus gesture device. */
    private var oplusFloorResolved = -1
    private fun oplusInsetFloor(): Int {
        if (oplusFloorResolved < 0) {
            val hit = isOplusRom && android.os.Build.VERSION.SDK_INT >= 29 &&
                isGestureNavigation()
            oplusFloorResolved = if (hit) {
                (24 * resources.displayMetrics.density).toInt()
            } else 0
            if (BuildConfig.DEBUG) {
                android.util.Log.d(
                    "FeelimeService",
                    "oplus inset floor=$oplusFloorResolved " +
                        "(oplus=$isOplusRom gesture=${isGestureNavigation()})",
                )
            }
        }
        return oplusFloorResolved
    }

    /** oplus 代码库探测（ColorOS 与 OxygenOS/realme UI 同源，营销名不参与判定）。
     * 只用公共 Build 字段：这三家品牌共享一套 SystemUI，会把收起键盘/切换
     * 输入法把手画在输入法窗口之上（issue #5）。早期用 SystemProperties
     * 反射取 ro.build.version.oplusrom，无法证明各 ROM 放行 app 反射，
     * 换成零风险的公开信号。 */
    private val isOplusRom: Boolean =
        android.os.Build.BRAND.lowercase() in setOf("oppo", "oneplus", "realme")

    /** Settings.Secure.navigation_mode: 2 = 手势导航（API 29+）。 */
    private fun isGestureNavigation(): Boolean = try {
        Settings.Secure.getString(contentResolver, "navigation_mode") == "2"
    } catch (error: Exception) {
        false
    }

    /** Watch the decor view's insets so a navigation-bar inset
     * that lands after the first hello still reaches the keyboard (re-push
     * hello on change). */
    private fun installBottomInsetWatcher() {
        if (insetWatcherInstalled) return
        val decor = window?.window?.decorView ?: return
        insetWatcherInstalled = true
        decor.setOnApplyWindowInsetsListener { view, insets ->
            // #39 ColorOS 偷恢复补刀：SystemUI 在键盘弹出后 1-3s 把导航
            // 条显示回来（真机实录），insets 重派发是能感知到的最早时刻
            // ——横屏且导航条可见即刻再藏。hide 后 visible 变 false 不再
            // 触发本分支，无循环。
            if (android.os.Build.VERSION.SDK_INT >= 30 &&
                resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
                insets.isVisible(android.view.WindowInsets.Type.navigationBars())
            ) {
                applyLandscapeNavBars()
            }
            view.post { onBottomInsetChanged() }
            view.onApplyWindowInsets(insets)
        }
        decor.requestApplyInsets()
    }

    private fun onBottomInsetChanged() {
        // #39：挖孔侧 inset 也进比较键——横屏首帧 insets 未到/左右翻转
        // 挖孔换边时 bottom 可能不变，只比 bottom 会直接 return，safeSideL/R
        // 停在旧值（codex 评审 P2）。
        if (navBottomInset() == lastSafeBottom && safeSideInsetsCss() == lastSafeSides) return
        // 变化后 300ms 采【实测值】采纳（debounce：持续变化只重置计时）。
        // 原实现的「标志位+递归」是空转死循环：延迟任务先清标志再递归，
        // 递归永远走等待分支，lastSafeBottom 永不更新——真机全靠 300ms
        // 窗口内撞上第二次回调才偶然修好（codex 定罪过的遗留缺陷，冷启动
        // MIUI 只派一次 insets 时稳定炸：进程被杀重建后 lastShownSafeBottom
        // 归零、首帧量高不含手势区、确认链空转=安全区带永久丢失，真机
        // 2026-09-26 实录）。采纳动作不变：重排 + hello 重推权威 safeBottom。
        insetSettleTask?.let { keyboardView?.removeCallbacks(it) }
        val task = Runnable {
            insetSettleTask = null
            val settled = navBottomInset()
            val sides = safeSideInsetsCss()
            if (settled == lastSafeBottom && sides == lastSafeSides) return@Runnable
            lastSafeBottom = settled
            lastSafeSides = sides
            (keyboardView?.parent as? View)?.requestLayout()
            pushBridgeHello()
        }
        insetSettleTask = task
        keyboardView?.postDelayed(task, 300)
    }

    // ---- v3 触摸诊断（issue #13「键盘弹出后所有按键点不了」） ----------
    // 分层：本类记 native 侧触摸到达（窗口把事件投递给了键盘 WebView）；
    // JS 侧心跳与触摸计数经 ImeBridge.diagEvent 上报。窗口没收下事件时
    // 这里不会有行——正是与 insets/焦点行对账的判据。1s 聚合防刷屏。
    private var diagTouchCount = 0
    private var diagTouchFlushAt = 0L

    private fun noteTouchDown() {
        diagTouchCount += 1
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - diagTouchFlushAt >= 1000L) {
            Diagnostics.log("ui", "touchDown webview n=$diagTouchCount")
            diagTouchCount = 0
            diagTouchFlushAt = now
        }
    }

    // 收起取证：收笔也走 1s 聚合（与 down 对称——stroke 只在 up 后才
    // 进识别，收起夹在 up 与识别之间的场合要靠这对计数钉死时序）。
    private var diagTouchUpCount = 0
    private var diagTouchUpFlushAt = 0L

    private fun noteTouchUp() {
        diagTouchUpCount += 1
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - diagTouchUpFlushAt >= 1000L) {
            Diagnostics.log("ui", "touchUp webview n=$diagTouchUpCount")
            diagTouchUpCount = 0
            diagTouchUpFlushAt = now
        }
    }

    /** 收起取证的核心一行：ACTION_CANCEL 不聚合、带屏幕坐标即时落
     *  诊断——事件被系统抢走（返回/主页手势条、来电、窗口失焦）时
     *  WebView 收到的就是 CANCEL 而非 UP。三边距离进入手势条范围
     *  （左/右 ~20dp、底部 ~16dp 起）即可定罪导航手势抢断。rawX/Y
     *  本就是屏幕坐标（真机 1080x2412 一类直接对得上）。 */
    private fun noteTouchCancel(event: android.view.MotionEvent) {
        val w = resources.displayMetrics.widthPixels
        val h = realHeightPixels()
        Diagnostics.log("ui",
            "touchCancel webview rawX=${event.rawX.toInt()} rawY=${event.rawY.toInt()} " +
                "edgeL=${event.rawX.toInt()} edgeR=${(w - event.rawX).toInt()} edgeB=${(h - event.rawY).toInt()}")
    }

    private inner class DiagWebView(context: android.content.Context) : WebView(context) {
        private var touchTraceSeq = 0L
        private var touchTraceMoveAt = 0L
        // 每个 dispatchTouchEvent 递增（不设录制门控）：allUp 治理的
        // stale 检查用。touchTraceSeq 只在诊断录制时递增，做不了产品级
        // 防线的依据——普通用户（不开诊断）的浮层残留同样要治理。
        private var touchEventEpoch = 0L
        // 最新触摸序列的 downTime（DOWN/POINTER_DOWN 更新）：allUp 治理
        // 的序列归属检查用。系统在第二指按下时会合成「旧序列 CANCEL+
        // DOWN+UP」终结流（PLK110 实录 s=8563~8565）——旧序列的 UP 到
        // 达时新指可能已按下且静止，200ms 窗口内若无更多事件，仅凭
        // epoch 检查会放行并误清新指的合法按压；UP 的 downTime 落后于
        // 最新序列即作废。
        private var touchNewestDownTime = 0L

        private fun traceTouchInput(event: android.view.MotionEvent): Long {
            if (!Diagnostics.isRecording()) return 0L
            val seq = ++touchTraceSeq
            val moving = event.actionMasked == android.view.MotionEvent.ACTION_MOVE
            if (moving && event.eventTime - touchTraceMoveAt < 100L) return 0L
            if (moving) touchTraceMoveAt = event.eventTime
            val points = (0 until event.pointerCount).take(6).joinToString(",") { i ->
                "${event.getPointerId(i)}:${event.getX(i).toInt()}:${event.getY(i).toInt()}"
            }
            val line = "in s=$seq a=${event.actionMasked} i=${event.actionIndex} " +
                "t=${event.eventTime} down=${event.downTime} pc=${event.pointerCount} " +
                "pts=$points hist=${event.historySize}"
            line.chunked(180).forEachIndexed { i, part ->
                Diagnostics.log(if (i == 0) "touchN" else "touchN+", part)
            }
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                val runtime = if (android.os.Build.VERSION.SDK_INT >= 26)
                    WebView.getCurrentWebViewPackage()?.versionName else "unknown"
                Diagnostics.log("touchN", "runtime webview=$runtime " +
                    "density=${resources.displayMetrics.density} moveSampleMs=100")
            }
            return seq
        }

        // #12 取证七期（codex 诊断矩阵）：M133 BrowserViewRenderer::
        // IsClientVisible 要求「未 pause + attached + window visible」，
        // 否则断 BeginFrame 帧时钟（JS rAF 停摆的机制路径）。这里把
        // 三条件的真实值随生命周期打出来，与 Choreographer 原生帧对照。
        private var lastVisDiag = 0L
        private fun visDiag(at: String) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastVisDiag < 500) return
            lastVisDiag = now
            Diagnostics.log("ui",
                "webView $at attached=$isAttachedToWindow winVis=$windowVisibility shown=$isShown")
        }
        override fun onAttachedToWindow() {
            super.onAttachedToWindow(); lastVisDiag = 0; visDiag("attach")
        }
        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow(); lastVisDiag = 0; visDiag("detach")
        }
        var lastCallbackWinVis = -1
        override fun onWindowVisibilityChanged(visibility: Int) {
            lastCallbackWinVis = visibility
            super.onWindowVisibilityChanged(visibility); lastVisDiag = 0
            visDiag("callbackWinVis=$visibility getterWinVis=$windowVisibility")
        }
        override fun onVisibilityChanged(changedView: android.view.View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            visDiag("vis=${if (visibility == android.view.View.VISIBLE) "V" else "G"}")
        }
        override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
            touchEventEpoch++
            val traceSeq = traceTouchInput(event)
            // 收起取证：down/up 聚合计数 + cancel 即时带坐标（见各 note
            //  的注释）。多指也即时落行——平板（PJC110 一类）手写手掌
            //  误触第二指是收起的另一候选路径，聚合计数看不到指头数。
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    touchNewestDownTime = event.downTime
                    diagLastDownAt = android.os.SystemClock.elapsedRealtime()
                    noteTouchDown()
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_POINTER_UP -> {
                    diagLastUpAt = android.os.SystemClock.elapsedRealtime()
                    noteTouchUp()
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    diagLastCancelAt = android.os.SystemClock.elapsedRealtime()
                    noteTouchCancel(event)
                }
                android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                    touchNewestDownTime = event.downTime
                    if (event.pointerCount == 2) {
                        // rawX/rawY 只报 pointer 0：借 view 原点偏移换算成屏幕坐标
                        val offX = event.rawX - event.x
                        val offY = event.rawY - event.y
                        Diagnostics.log("ui",
                            "touchMulti pc=2 rawX=${(event.getX(1) + offX).toInt()} " +
                                "rawY=${(event.getY(1) + offY).toInt()}")
                    }
                }
            }
            val handled = super.dispatchTouchEvent(event)
            if (traceSeq != 0L && event.actionMasked != android.view.MotionEvent.ACTION_MOVE) {
                Diagnostics.log("touchN", "out s=$traceSeq handled=$handled")
            }
            if (event.actionMasked == android.view.MotionEvent.ACTION_UP ||
                    event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                // allUp 治理（产品级，不设录制门控）+ 诊断（录制时）：
                // ACTION_UP 是系统确认的「最后一指抬起」，此后 JS 侧任何
                // 存活按压/浮层都是失联残影——双手交替输入时 pointerup
                // 会在 native→JS 边界整颗丢失（PLK110/Android 16 真机
                // 录像：幽灵手指占着 ledger，长按计时器照跑弹浮层，同键
                // 后续 tap 的共享计时器保留逻辑还给残影续命；WebView 的
                // touches 快照里幽灵仍是「活触点」，JS 内部对账全被骗过
                // ——只有 native 视角能看穿）。200ms 后查 JS 状态，有残留
                // 就注入键盘收起链同款的全量清理。误伤三重防线（codex
                // review P1×2）：① epoch 检查——up 之后又来任何触摸事件
                // （快打连击 <200ms 常见）本轮作废；② downTime 序列归属
                // ——系统对被接管的旧序列会合成 CANCEL+DOWN+UP 终结流，
                // 旧序列的 UP 不授权清理新指（其 downTime 落后即作废）；
                // ③ 注入脚本带 JS 触摸代际自检——evaluateJavascript 异步
                // 落地窗口里的新按下会让代际变化，清理在 renderer 执行
                // 时放弃。绝不清正在进行的按压。
                val epoch = touchEventEpoch
                val downTime = event.downTime
                val stale = { epoch != touchEventEpoch || downTime < touchNewestDownTime }
                postDelayed({
                    if (stale()) return@postDelayed
                    val recording = traceSeq != 0L && Diagnostics.isRecording()
                    if (recording) Diagnostics.log("touchN", "allUp audit-request s=$traceSeq")
                    var replied = false
                    if (recording) postDelayed({
                        if (!replied && !stale() && Diagnostics.isRecording()) {
                            Diagnostics.captureTouchIncident("native-all-up-no-js-reply")
                        }
                    }, 1500L)
                    evaluateJavascript("window.Feelime && window.Feelime.touchState && " +
                        "JSON.stringify(window.Feelime.touchState())") { raw ->
                        replied = true
                        if (stale()) return@evaluateJavascript
                        val state = runCatching {
                            val text = org.json.JSONTokener(raw).nextValue() as? String
                            if (text == null) null else JSONObject(text)
                        }.getOrNull()
                        val residue = state != null && (state.optBoolean("popup") ||
                                state.optBoolean("dom") || state.optInt("press") > 0 ||
                                (state.optJSONArray("ids")?.length() ?: 0) > 0)
                        if (recording) {
                            Diagnostics.log("touchN", "allUp audit-result s=$traceSeq state=${state ?: "unavailable"}")
                            if (residue) Diagnostics.captureTouchIncident("native-all-up-residue")
                        }
                        // JS 代际来自查询结果：注入落地时新按下已让代际
                        // 前进的话，cancelTouchesEpochGuard 自行放弃。
                        val jsEpoch = state?.optLong("epoch") ?: -1L
                        if (residue && !stale()) {
                            if (recording) Diagnostics.log("touchN", "allUp audit-remediate s=$traceSeq")
                            evaluateJavascript("window.Feelime && window.Feelime.cancelTouchesEpochGuard && " +
                                "window.Feelime.cancelTouchesEpochGuard($jsEpoch)", null)
                        }
                    }
                }, 200L)
            }
            return handled
        }
        // 窗口焦点通道两轮真机验证均不触发（ViewTreeObserver 与 View
        // override 都试过）：IME 窗口（TYPE_INPUT_METHOD）语义上不拿
        // 焦点，focus 派发不可靠——定罪矩阵靠 show/hide+insets+touchDown
        // +心跳四件闭环，不再埋 focus。
    }

    private inner class FixedHeightInputView(private val desiredHeight: Int) : FrameLayout(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // The height must come from STABLE quantities only. Deriving it
            // from the incoming measure spec bakes in the transient height
            // ColorOS reports while the IME window is still animating in
            // (~120px spec -> 40px view) and nothing re-measures once the
            // window settles at its real 360px - the keyboard stayed a 40px
            // sliver, reproducible on every landscape show. The window wraps
            // this view, so it settles at exactly the height measured here;
            // the display metrics do not fluctuate mid-animation.
            // 口径统一在 contentHeightPx：用户高度（或默认）按方向上限钳制
            // （横屏=设置百分比、竖屏=真屏 45%，与 setKeyboardHeight 同源），
            // 叠加手势条安全区与底部留白（pad 在钳制之外，mode-fallback §3），
            // 整体以真屏高封顶——100% 上限 + 留白时键区少几像素，不能把
            // 窗口量得比屏幕还高。
            val height = contentHeightPx(desiredHeight)
 // The view carries the transparent popup band on
            // top; onComputeInsets keeps the app sized to the keyboard
            // alone (contentTopInsets = band).
            // #55 悬浮：画布铺满真屏可用区（卡片在画布内浮动，REGION
            // 触摸限定卡片矩形——宿主零占位）。
            val total = if (voiceCanvas) {
                // IME 窗口从状态栏下沿开始，真屏高度会让底行多沉一个状态栏。
                // 不用动画中的 measureSpec，直接读窗口的稳定边界。
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val metrics = getSystemService(android.view.WindowManager::class.java).currentWindowMetrics
                    metrics.bounds.height() - metrics.windowInsets.getInsets(android.view.WindowInsets.Type.statusBars()).top
                } else {
                    @Suppress("DEPRECATION")
                    realHeightPixels() - (rootWindowInsets?.systemWindowInsetTop ?: 0)
                }
            } else if (floatingActive) {
                realHeightPixels()
            } else {
                height + floatBandPx()
            }
            // Height settled at a new value: tell the JS once more AFTER the
            // layout. Hello's deferred re-derives land at arbitrary offsets
            // from this measure and can bake a mid-flight row budget that
            // nothing later corrects (device gate: rows stuck at 37/55 after
            // a bottom-pad flip). The post-measure notify is authoritative:
            // it reads the final geometry by construction.
            val dock = if (voiceCanvas) height else 0
            if (total != lastMeasuredHeight || dock != lastDockHeight) {
                lastDockHeight = dock
                lastMeasuredHeight = total
                post { notifyKeyboardHeight() }
            }
            super.onMeasure(
                widthMeasureSpec,
                View.MeasureSpec.makeMeasureSpec(total, View.MeasureSpec.EXACTLY),
            )
        }
    }

    private fun dockHeightCss(): Float =
        if (voiceCanvas) contentHeightPx(dp(272)) / resources.displayMetrics.density else 0f

    private fun notifyKeyboardHeight() {
        evaluate("window.Feelime && window.Feelime.applyHeightNow && window.Feelime.applyHeightNow(${dockHeightCss()})")
    }

    private enum class VoiceState(val wireName: String) {
        IDLE("idle"),
        LOADING("loading"),
        LISTENING("listening"),
        STOPPING("stopping"),
        ERROR("error"),
    }

    private companion object {
        const val LOCAL_HOST = "feelime.local"
        const val KEYBOARD_URL = "https://$LOCAL_HOST/keyboard/index.html"
        const val BRIDGE_NAME = "FeelimeNative"
        /** [open:URI] 拒收的 scheme：能夹带组件/extras 走私跳转
         *  （intent / android-app）、把标记塞给浏览器渲染（data /
         *  javascript / blob）、或指向本机内容（file / content / about）。
         *  允许面：http/https + 应用自定义 scheme。 */
        val OPEN_LINK_BLOCKED_SCHEMES =
            setOf("intent", "javascript", "file", "content", "about", "data", "android-app", "blob")
 // The control layer's palette - Esc/Tab/Home/End, the
        // four arrows, PgUp/PgDn, forward delete (Del) and '.' (Alt+.) / F4.
 // F1..F12 (Fn sticky layer + custom keys) and the physical
        // Backspace/Enter/Space join the palette (custom-key DSL).
        val KEY_EVENT_CODES = intArrayOf(
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_TAB,
            KeyEvent.KEYCODE_MOVE_HOME,
            KeyEvent.KEYCODE_MOVE_END,
            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_FORWARD_DEL,
            KeyEvent.KEYCODE_PERIOD,
            KeyEvent.KEYCODE_F4,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_DEL,
            KeyEvent.KEYCODE_F1,
            KeyEvent.KEYCODE_F2,
            KeyEvent.KEYCODE_F3,
            KeyEvent.KEYCODE_F5,
            KeyEvent.KEYCODE_F6,
            KeyEvent.KEYCODE_F7,
            KeyEvent.KEYCODE_F8,
            KeyEvent.KEYCODE_F9,
            KeyEvent.KEYCODE_F10,
            KeyEvent.KEYCODE_F11,
            KeyEvent.KEYCODE_F12,
 // A second tap on an armed sticky modifier fires the
            // BARE left key (Win alone opens the Start menu, Alt alone the
            // menu bar) instead of silently disarming.
            KeyEvent.KEYCODE_CTRL_LEFT,
            KeyEvent.KEYCODE_ALT_LEFT,
            KeyEvent.KEYCODE_META_LEFT,
        )
        val NATIVE_API_VERSION get() = BridgeContract.NATIVE_API_VERSION
        val CAPABILITIES get() = BridgeContract.CAPABILITIES
        const val MAX_JSON_CHARS = 4096
        const val MAX_CANDIDATE_ID_CHARS = 96
        const val MAX_COMMIT_CODE_POINTS = 2000
        const val MAX_CURSOR_DELTA = 256
        const val MAX_CURSOR_CONTEXT_CHARS = 2048
        const val MAX_PENDING_CURSOR_DELTA = 16_384L
        // #34 删除键手势：单次 backspaceN 的单位上限（一次位移事件至多
        // 跨过几个步长，16 已远超）与恢复缓冲的基线读取长度（字符数，
        // 超长会话删到基线尽头后恢复通道自然空转）。
        const val MAX_BACKSPACE_GESTURE_UNITS = 16
        const val BACKSPACE_GESTURE_BASELINE_CHARS = 256

        /** 基线读取超时兜底：超时即无账结算并冲账延迟删除——删除不能
         *  被慢/悬挂的宿主读扣为人质（进程内 WebView 宿主对同步读可能
         *  不应答，真机复测实录）。 */
        const val SETTLE_BASELINE_TIMEOUT_MS = 120L
        const val CALLS_PER_SECOND = 25
        @Volatile private var lastThrottleDiag = 0L
        const val HEIGHT_PREF_DEBOUNCE_MS = 300L

        /**
         * Whole-app terminal shells (see [isKeyEventCursorEditor]): their
         * only editable surface is a web/native terminal, so every cursor
         * movement rides key events. Termux is listed for completeness -
         * its TYPE_NULL inputType already matches.
         */
        val KEY_EVENT_CURSOR_PACKAGES = setOf(
            "com.termux",
            "com.ohmyterm.mobile",
        )
    }
}

/** #27 setChromeColor 的颜色解析：纯 Kotlin（无 android.graphics 依赖，
 *  JVM 单测可直接钉住——ChromeColorParseTest）。接受 #RGB/#RRGGBB/
 *  #AARRGGBB、rgb()/rgba()（getComputedStyle 的产出形态）、transparent；
 *  垃圾值返回 null，调用方保持旧值。返回 ARGB Int（transparent=0）。 */
internal fun parseChromeColor(raw: String): Int? {
    val s = raw.trim()
    if (s.equals("transparent", ignoreCase = true)) return 0
    if (s.startsWith("#")) {
        val hex = s.substring(1)
        val v = hex.toLongOrNull(16) ?: return null
        fun chan(x: Long, shift: Int) = ((x shr shift) and 0xF).toInt() * 17
        return when (hex.length) {
            3 -> (0xFF shl 24) or (chan(v, 8) shl 16) or (chan(v, 4) shl 8) or chan(v, 0)
            6 -> (0xFF shl 24) or v.toInt()
            8 -> v.toInt()
            else -> null
        }
    }
    // 函数名大小写容错（RGB()/RGBA()）：computedStyle 正常输出小写，但
    // 壁纸色/主题色可能来自任意来源，解析契约不该卡壳（codex 评审 C）。
    // alpha 前导分隔用懒惰 \D*?——贪婪 \D+ 会把 ".5" 的点吃掉（. 非数字）
    // 只剩 "5"，alpha 恒 1。
    val m = Regex("rgba?\\(\\s*(\\d+)\\D+(\\d+)\\D+(\\d+)(?:\\D*?([\\d.]+))?",
        RegexOption.IGNORE_CASE).find(s) ?: return null
    val (r, g, b) = m.destructured
    val a = m.groupValues.getOrNull(4)?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
    fun chan(x: String): Int? = x.toIntOrNull()?.coerceIn(0, 255)
    val rr = chan(r) ?: return null
    val gg = chan(g) ?: return null
    val bb = chan(b) ?: return null
    return (((a * 255).toInt().coerceIn(0, 255)) shl 24) or (rr shl 16) or (gg shl 8) or bb
}
