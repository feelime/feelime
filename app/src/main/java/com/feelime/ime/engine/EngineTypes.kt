package com.feelime.ime.engine

/** Final engine command contract from design.md section 5.1. */
enum class InputMode(val wireName: String) {
    DIRECT("direct"),
    PINYIN("pinyin"),
    DOUBLE_PINYIN("double-pinyin"),
    T9("t9"),
    STROKE("stroke"),
    // 音形码（issue #20，首版小鹤音形）：26 键四码顶字，码表由用户
    // 导入（设备端编译独立 flypy table/prism），未导入时模式菜单隐藏。
    FLYPY("flypy"),
    JAPANESE("japanese"),
    FRENCH("french"),
    RUSSIAN("russian"),
    // 手写（design/handwriting.md §1）：模式注册只为 hello/selectMode 的
    // 模式簿记，笔迹走独立的 OchwproEngine（recognizeInk），从不进
    // Key/Backspace 命令契约；控制键（退格/空格/回车）由 Direct 承载
    // （TextInputCoordinator.servesDirectly 同步起跑，无 warmup）。
    HANDWRITING("handwriting"),
}

data class EngineStamp(
    val editorGeneration: Long,
    val engineSessionGeneration: Long,
    val mode: InputMode,
)

data class Candidate(val id: String, val text: String)

data class EngineState(
    val composing: String,
    val rawInput: String,
    val candidates: List<Candidate>,
    val hasPreviousPage: Boolean,
    val hasNextPage: Boolean,
    val commit: String? = null,
    // #103 组合内光标（空格横滑定位，默认开，可手动关）：
    // inputCaret=原始输入码域位置（"nihaoma" 的 ASCII 偏移），
    // preeditCaret=显示串 UTF-16 偏移（已确认汉字前缀等会造成两域
    // 错位，分开传）。-1=引擎/状态不支持该域，消费方不得当 0。
    // 第一期限 rime 的全拼/双拼（JS 侧 PREEDIT_SCRUB_MODES 白名单）。
    val inputCaret: Int = -1,
    val preeditCaret: Int = -1,
    /** 只读：原始键流（native context->input，含点选别名前缀、不含
     *  preedit 的显示空格）。回放完成判定按这条字节流比对。 */
    val inputKeys: String = rawInput,
    /** 显示用 preedit：已去掉 X/vv 点选前缀。键盘 UI 与宿主编辑器
     *  镜像组合时只能用这条；composing 本身保留原始串供解析。 */
    val displayComposing: String = composing,
    val learnedDeleted: Boolean = false,
)

data class EngineRequest(
    val stamp: EngineStamp,
    val command: EngineCommand,
)

sealed interface EngineCommand {
    data object Start : EngineCommand
    /** hw=true：物理键盘来源（#H design §5.3）——rime 未接的硬字符
     * （consumed=false）由 coordinator 原子补交编辑器；软键盘 hw=false
     * 路径行为零变化。 */
    data class Key @JvmOverloads constructor(
        val unicodeScalar: Int,
        val modifiers: Int,
        val hw: Boolean = false,
        /** Part of one setComposition replay, not a new keystroke after a syllable pick. */
        val replay: Boolean = false,
    ) : EngineCommand
    /** 退格撤销法语/俄语词尾空格，恢复已提交的完整拼写。 */
    data class RestoreWord(val word: String) : EngineCommand
    data object Backspace : EngineCommand
    data object Space : EngineCommand
    data object EnterRaw : EngineCommand
    /** #103 组合内光标原子批次移动（空格横滑）：native 侧
     * clamp(caret+steps,0,len) + BeginEditing + set_caret_pos；
     * 无位移（已在边界）不触发重算。仅 rime 引擎支持，其余引擎
     * 回 INVALID_COMMAND（coordinator 侧按能力白名单先挡）。 */
    data class MovePreeditCursor(val steps: Int) : EngineCommand
    data class Choose(val expectedRevision: Long, val candidateId: String) : EngineCommand
    data class PageNext(val expectedRevision: Long) : EngineCommand
    data class PagePrevious(val expectedRevision: Long) : EngineCommand

    /** 删除当前高亮候选（librime 的 Shift+Delete 删自造词
     * 通道）。高亮候选由引擎维护，命令不带参数。 */
    data object DeleteHighlighted : EngineCommand

    /** 删除任意候选——先翻到候选所在页，再按 Down 移动高亮到
     * 页内位次（librime selector 的 XK_Down=NextCandidate），最后 Shift+Delete。 */
    data class DeleteCandidate(val candidateId: String) : EngineCommand
    data object Reset : EngineCommand
    data object Close : EngineCommand
}

enum class EngineCode {
    OK, STALE_STAMP, STALE_REVISION, INVALID_COMMAND,
    PAGE_BOUNDARY, EMPTY_COMPOSING, ENGINE_INIT_FAILED,
    ENGINE_DATA_MISMATCH, ENGINE_RUNTIME_FAILED, ENGINE_CLOSED, NOT_DELETABLE,
}

enum class Phase { LOADING, READY, CLOSED, ERROR }

/** Why the coordinator settled on the Direct engine (design: mode-fallback §2).
 *  The reason rides the degrade notification and diagnostics logs — never the
 *  user's input text. */
enum class DegradeReason {
    WARMUP_TIMEOUT, QUEUE_OVERFLOW, ENGINE_FACTORY_FAILED,
    ENGINE_INIT_FAILED, ENGINE_DATA_MISMATCH, ENGINE_RUNTIME_FAILED,
}

/** Persistent degraded state: which user mode failed and why. `seq` advances
 *  on EVERY degrade transition so each failure can notify once (a retry that
 *  fails again must toast again). Cleared when a real engine for the failed
 *  mode lands, or when the user/an editor lifecycle picks a mode deliberately
 *  (transition table in mode-fallback §2.2). */
data class DegradeState(
    val failedMode: InputMode,
    val reason: DegradeReason,
    val seq: Long,
)

sealed interface DispatchAck {
    data object Accepted : DispatchAck
    data class Rejected(val code: EngineCode) : DispatchAck
}

data class EngineEvent(
    val stamp: EngineStamp,
    val revision: Long,
    val phase: Phase,
    val state: EngineState,
    val consumed: Boolean,
    val code: EngineCode,
    /** Set only on the coordinator's synthetic degrade/recover notification
     *  events; engines never produce these. */
    val degrade: DegradeState? = null,
    /** True when the degrade is (still) serving — the degrade notification
     *  and the hello restore both carry it; false only on the recovery
     *  notification. */
    val degradedActive: Boolean = false,
)

fun interface TextEngine {
    fun dispatch(request: EngineRequest, emit: (EngineEvent) -> Unit): DispatchAck

    /** 本会话使用的方案标识（外挂键盘在两个引擎下共用同一标识）。
     *  键位外挂（14 键等）的键面必须跟着「真正建起来的会话」走：
     *  安装失败/降级到 26 键时 hello 不能再单独宣布外挂可用。 */
    fun schemaId(): String? = null

    /** Update future queries only. Return false if this engine needs no editor text. */
    fun beginWord(left: String, confirmed: String): Boolean = false

    /** Called only after stamp checks and an accepted editor commit. */
    fun prepareLearning(event: EngineEvent): (() -> Unit)? = null
}
