package com.feelime.ime

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * 诊断记录（用户报告：双拼下按键字母直接上屏，A/B 聊天窗口可复现）。
 *
 * 开关打开后，IME 把引擎降级链路的关键事件收进内存环形缓冲，供设置页
 * 一键导出做故障分析。采集点（全部不含文本内容）：
 *   - 编辑器切换：包名 / inputType hex / imeOptions hex / 敏感与终端标记
 *   - 引擎生命周期：startEngine 目标与降级前状态、READY、工厂失败、
 *     warmup 超时、队列溢出、降级期按键直出重放计数
 *   - 徽标清除路径：endVoiceSession / recreateBegin / clearDegrade
 *   - 语音：引擎选择、实际加载、识别模式、失败阶段、固定错误码和编辑器回执，不收语音文本或异常消息
 *   - 用户动作：selectMode
 *   - 触摸/UI 层（v3，issue #13「键盘弹出后所有按键点不了」——引擎层
 *     已被真机诊断排除，病灶在触摸链路）：insets 可触摸区状态、窗口
 *     焦点、键盘 WebView 的 touch-down 到达计数、JS 侧 rAF/timer
 *     双通道心跳与触摸到达计数。信号矩阵：心跳停=WebView 渲染死；
 *     native down 有而 JS touch=0=事件丢在 native→JS 边界；两者皆无=
 *     窗口层没收（看 insets/焦点行）。
 *   - 键盘收起取证（用户录屏：手写中键盘 13 秒收起 3 次，两次紧跟长
 *     笔画——旧采集只记 touchDown 汇总，收起瞬间的「谁干的」无从对
 *     账）：touchUp 计数、touchCancel 即时行（含屏幕三边距离——判
 *     系统手势条抢断）、二指即时行（平板防误触对账）、requestHideSelf
 *     两个调用点带 src、windowHidden 带 down/up/cancel 相对毫秒、
 *     service 生命周期（create/destroy/config 变更）、JS inkCancel。
 *
 * 默认关闭；关闭时 log() 直接返回（调用方不做判断也近乎零开销）。
 * 环形缓冲 400 条、单条截断 220 字符。事件同时镜像追加到 noBackup
 * 目录的文本文件（跨进程死亡存活——进程被杀/重启即清空环形缓冲，
 * 正是「莫名收起」最需要现场的时刻证据自毁；文件不进云备份）。
 * 心跳行落盘降频（每 12 条落 1 条 ≈ 30s），文件容量给非心跳事件让路。
 * 导出时文件尾部与内存环合并去重后再做心跳折叠（见 snapshot）。
 */
object Diagnostics {
    private const val PREFS = "feelime_diagnostics"
    private const val KEY_ENABLED = "enabled"
    /** 已扫过的最近进程退因时间戳（崩溃取证去重）。 */
    private const val KEY_LAST_EXIT_TS = "last_exit_ts"
    private const val MAX_EVENTS = 400
    private const val MAX_EVENT_CHARS = 220
    internal const val MAX_JS_EVENT_CHARS = 1024
    /** snapshot() 对心跳行保留的尾部条数（issue #13 v3）。 */
    private const val KEEP_BEATS = 10 // #12 复发取证：最近 25s 心跳（含 touch/noClick 计数）全保留

    // ---- 落盘镜像（键盘收起取证）----
    private const val MAX_FILE_LINES = 4000
    private const val FILE_TRIM_TO = 2000
    /** 导出时从文件并入的尾部行数上限（含早于内存环窗口的历史会话）。 */
    private const val EXPORT_FILE_TAIL = 900
    /** 心跳行每 N 条落 1 条：空闲期文件覆盖从 ~2.8h 拉到 ~33h。 */
    private const val BEAT_FILE_EVERY = 12

    private val lock = Any()
    private val events = ArrayDeque<String>()
    // @Volatile：#12 帧探针（choreoTick/uiSampler）每帧/每拍读取此标志，
    // 关诊断时自熄不再续订帧回调（省电，codex 终审 P1）。
    @Volatile private var recording = false
    private var startedAt = 0L
    private var seq = 0L
    private var sink: DiagSink? = null
    private var touchIncidentFile: File? = null
    private var touchIncident: List<String> = emptyList()
    private var incidentGeneration = 0L
    private val incidentWriter = Executors.newSingleThreadExecutor { r ->
        Thread(r, "feelime-touch-incident").apply { isDaemon = true }
    }
    /** tombstone 全量落盘目录（v3，refresh 时随 filesDir 定位）。 */
    private var tombstoneDir: File? = null
    private var beatCount = 0

    /** 当前引擎/编辑器状态行（导出头用），由 service 在 hello 推送时刷新。 */
    @Volatile
    var liveState: String = ""
        private set

    /** 探针自熄判读：诊断关闭后帧回调/采样循环不再续订。 */
    fun isRecording(): Boolean = recording

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    /** 进程启动时恢复记录状态（service onCreate 调用）。落盘文件随进程
     *  初始化；开启录制时写进程分节行——相对时间戳跨会话归零，分节行
     *  （含墙钟与 pid）是导出里区分会话边界的唯一标记。 */
    fun refresh(context: Context) {
        synchronized(lock) {
            if (sink == null) sink = DiagSink(File(context.noBackupFilesDir, "diag-events.log"))
            if (touchIncidentFile == null) touchIncidentFile = File(context.noBackupFilesDir, "diag-touch-incident.log")
            if (tombstoneDir == null) tombstoneDir = File(context.filesDir, "diagnostics-tombstones")
            recording = enabled(context)
            if (recording && startedAt == 0L) {
                startedAt = SystemClock.elapsedRealtime()
                logLocked("diag",
                    "--- process start ${wallClock()} pid=${android.os.Process.myPid()} app=${BuildConfig.VERSION_NAME} ---")
                // 崩溃取证（1.3.7 后手写连环死亡的采集缺口）：本进程
                // 活着的日志随进程死（DiagSink 队尾来不及写盘），但系统
                // 的 ApplicationExitInfo 不随进程死——进程启动时扫上一
                // 个死进程的退因（REASON_CRASH_NATIVE 的 description 自
                // 带 signal + native 回溯头），同步落盘进导出。
            }
            if (recording) installCrashHandlerLocked(context)
        }
        if (recording) synchronized(exitLock) { logExitReasons(context) }
    }

    private val exitLock = Any()

    /** 已见的最近一次进程退因时间戳（去重：多次 refresh 不重扫）。 */
    private var lastExitTs = 0L

    /** ApplicationExitInfo 取证（API 30+）：上一进程的死因 + 描述头。
     *  native 崩溃的 description 含 signal 与回溯片段——这是拿真实
     *  崩溃点的唯一可靠通道（自有日志在硬崩时必丢队尾）。
     *  v2（2026-10-09，#54 手写连环崩溃一次到位）：CRASH_NATIVE/
     *  CRASH_JAVA/ANR/SIGNALED 再抽 traceInputStream（系统 tombstone
     *  全文）的关键行——罪魁 .so 与帧号只在 trace 里，description 只有
     *  死因类别；status（signal 号）一并入档。 */
    private fun logExitReasons(context: Context) {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        val am = context.getSystemService(android.app.ActivityManager::class.java) ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (lastExitTs == 0L) lastExitTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
        val infos = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 6) }
            .getOrNull().orEmpty()
        for (info in infos.sortedBy { it.timestamp }) {
            if (info.timestamp <= lastExitTs) continue
            lastExitTs = info.timestamp
            logCritical("exit",
                "reason=${exitReasonName(info.reason)}(${info.reason}) " +
                    "sig=${info.status} pid=${info.pid} t=${wallClock(info.timestamp)}")
            // 描述（native 回溯/abort message）分段续行——单行 220 上限
            // 装不下回溯头，分段保留 ~1.4KB。
            val desc = (info.description?.toString() ?: "").replace(Regex("\\s+"), " ").trim()
            if (desc.isNotEmpty()) {
                desc.chunked(170).take(8).forEachIndexed { i, chunk ->
                    logCritical("exit+", "[$i] $chunk")
                }
            }
            if (info.reason in TRACE_WORTHY_REASONS) {
                val read = runCatching {
                    info.traceInputStream?.use { DiagnosticTraceArchive.read(it) }
                }
                val trace = read.getOrNull()
                if (read.isFailure) {
                    logCritical("exitTrace", "read failed ${read.exceptionOrNull()?.javaClass?.simpleName}")
                } else if (trace == null || trace.bytes.isEmpty()) {
                    logCritical("exitTrace", "trace unavailable or empty pid=${info.pid}")
                } else {
                    // Android 12+ native trace 明确为 protobuf；其他 trace 也
                    // 先保存原始字节，文本摘录不再决定是否保全证据。
                    val name = "tb-${info.pid}-${info.timestamp}.bin"
                    val saved = runCatching {
                        DiagnosticTraceArchive.save(checkNotNull(tombstoneDir), name, trace)
                        name
                    }
                    val format = if (info.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE &&
                        android.os.Build.VERSION.SDK_INT >= 31) "protobuf" else "raw"
                    logCritical("exitTrace", "format=$format bytes=${trace.bytes.size} truncated=${trace.truncated} " +
                        "saved=${saved.getOrNull()} error=${saved.exceptionOrNull()?.javaClass?.simpleName ?: "none"}")
                    if (format != "protobuf") {
                        extractTraceLines(trace.bytes.decodeToString()).forEachIndexed { i, line ->
                            logCritical("exitTrace", "[$i] $line")
                        }
                    }
                }
            }
        }
        prefs.edit().putLong(KEY_LAST_EXIT_TS, lastExitTs).commit()
    }

    private val TRACE_WORTHY_REASONS = setOf(
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE,
        android.app.ApplicationExitInfo.REASON_CRASH,
        android.app.ApplicationExitInfo.REASON_ANR,
        android.app.ApplicationExitInfo.REASON_SIGNALED,
    )
    /** tombstone 抽取（纯函数，JVM 可测）：保 signal/Abort message/
     *  pid/Cmdline 头几行 + 全部 backtrace 帧（#NN pc … 带 .so 与
     *  偏移），总预算 [maxChars]——帧表是定位罪魁 .so 的唯一来源。 */
    internal fun extractTraceLines(trace: String, maxChars: Int = 3200): List<String> {
        if (trace.isBlank()) return emptyList()
        val headerKeep = Regex("signal |Abort message|^pid:|^Cmdline:|^Process uptime|^ABI:")
        val frameKeep = Regex("""^\s*#\d+\s+pc""")
        val seenHeader = HashSet<String>()
        val picked = ArrayList<String>()
        var used = 0
        trace.lineSequence()
            .filter { it.isNotBlank() && (headerKeep.containsMatchIn(it) || frameKeep.containsMatchIn(it)) }
            .forEach { line ->
                val headerKey = headerKeep.findAll(line).firstOrNull()?.value
                if (headerKey != null && !seenHeader.add(headerKey)) {
                    // 多线程 tombstone 每线程一段头：同字段只留首份，
                    // 预算让给帧表。
                    return@forEach
                }
                if (used + line.length > maxChars) return@forEach
                picked.add(line.trim().take(MAX_EVENT_CHARS - 20))
                used += line.length
            }
        return picked
    }

    /** 进程级 Java 崩溃兜底：默认 handler 前同步落盘栈头（异步队列在
     *  崩溃时必丢队尾），再交还系统默认处理（tombstone/ANR 语义不变）。 */
    private fun installCrashHandlerLocked(context: Context) {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                logCritical("javaCrash",
                    "thread=${thread.name} ${throwable.javaClass.name}: " +
                        "${(throwable.message ?: "").take(120)}")
                throwable.stackTrace.take(14).forEach {
                    logCritical("javaCrash+", "at ${it.toString().take(150)}")
                }
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private var crashHandlerInstalled = false

    /** 只在事件锁内分配顺序与入队；磁盘等待由调用方出锁后完成。 */
    private fun criticalLocked(tag: String, detail: String): java.util.concurrent.CountDownLatch? {
        seq += 1
        val seconds = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
        var line = String.format(java.util.Locale.US, "%.3f #%d %s %s",
            seconds, seq, tag, detail).trim()
        if (line.length > MAX_EVENT_CHARS) line = line.take(MAX_EVENT_CHARS - 1) + "…"
        if (events.size >= MAX_EVENTS) events.removeFirst()
        events.addLast(line)
        return sink?.appendCritical(line)
    }

    private fun wallClock(millis: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date(millis))

    /** ApplicationExitInfo.reason 的可读名（导出里人工读）。 */
    private fun exitReasonName(reason: Int): String = when (reason) {
        android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        android.app.ApplicationExitInfo.REASON_ANR -> "ANR"
        android.app.ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        android.app.ApplicationExitInfo.REASON_CRASH -> "CRASH_JAVA"
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        android.app.ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
        else -> "OTHER"
    }

    fun setEnabled(context: Context, on: Boolean) {
        synchronized(lock) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, on).commit()
            if (!on && recording) logLocked("diag", "recording stopped")
            recording = on
            events.clear()
            seq = 0
            startedAt = if (on) SystemClock.elapsedRealtime() else 0L
            beatCount = 0
            if (on) {
                // 开关可能在进程已启动、甚至 IME 尚未创建时开启。
                // 此时也要初始化落盘、读取退出记录并安装 Java 栈采集。
                logLocked("diag", "recording started pid=${android.os.Process.myPid()}")
            }
        }
        if (on) refresh(context)
    }

    fun log(tag: String, detail: String = "") {
        // recording 判定收进锁内（codex 评审 P3）：关闭与并发 log 竞争时，
        // 锁外判定会放进一条迟到事件。
        synchronized(lock) { if (recording) logLocked(tag, detail) }
    }

    /** Split before the 220-char sink limit. Dynamic heartbeat fields must not
     * cause the bridge to silently discard the complete message. */
    internal fun jsEventParts(line: String): List<String> =
        line.take(MAX_JS_EVENT_CHARS).chunked(180)

    fun logJs(line: String) {
        synchronized(lock) {
            if (!recording) return
            if (line.length > MAX_JS_EVENT_CHARS) {
                logLocked("js", "diagClamped chars=${line.length} cap=$MAX_JS_EVENT_CHARS")
            }
            jsEventParts(line).forEachIndexed { index, part ->
                logLocked(if (index == 0) "js" else "js+", part)
            }
        }
        if (line.startsWith("touchFault ")) captureTouchIncident("js-touch-fault")
    }

    /** Keep the last incident separately so subsequent typing and opening the
     * export page cannot rotate away the causal touch sequence. */
    fun captureTouchIncident(reason: String) {
        val request = synchronized(lock) {
            if (!recording) return
            ++incidentGeneration
        }
        // 先读文件再截内存尾，避免 fsync 期间的新事件倒排到旧内存快照前面。
        val persisted = runCatching { sink?.readTail(EXPORT_FILE_TAIL).orEmpty() }.getOrDefault(emptyList())
        synchronized(lock) {
            if (!recording || request != incidentGeneration) return
            logLocked("touchIncident", "capture reason=$reason wall=${wallClock()}")
            val live = events.toList()
            val liveSet = live.toHashSet()
            touchIncident = (persisted.filterNot { it in liveSet } + live).takeLast(EXPORT_FILE_TAIL)
            val file = touchIncidentFile ?: return
            val text = touchIncident.joinToString("\n")
            // 在同一事件锁内排好保存顺序，文件工作仍由独立线程完成。
            incidentWriter.execute {
                runCatching {
                    val temp = File(file.parentFile, "${file.name}.tmp")
                    temp.writeText(text)
                    check(temp.renameTo(file)) { "incident rename failed" }
                }.onFailure { log("touchIncident", "persist failed ${it.javaClass.simpleName}") }
            }
        }
    }

    /** 关键行与普通日志按事件顺序落盘；返回前等到 fsync 完成，
     *  崩溃调用方不能把证据留在待写队列里。磁盘等待不持事件锁。 */
    fun logCritical(tag: String, detail: String) {
        val written = synchronized(lock) {
            if (recording) criticalLocked(tag, detail) else null
        }
        // 崩溃调用方必须等到 fsync 完成；普通输入日志只入队，不等磁盘。
        var interrupted = false
        while (written != null) {
            try {
                written.await()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    /** 调用方已持 [lock]。 */
    private fun logLocked(tag: String, detail: String) {
        seq += 1
        val seconds = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
        var line = String.format(java.util.Locale.US, "%.3f #%d %s %s",
            seconds, seq, tag, detail).trim()
        if (line.length > MAX_EVENT_CHARS) line = line.take(MAX_EVENT_CHARS - 1) + "…"
        if (events.size >= MAX_EVENTS) events.removeFirst()
        events.addLast(line)
        // 心跳降频落盘：内存环照单全收（实时性），文件只留抽样（容量）。
        val isBeat = detail.startsWith("heartbeat ")
        if (!isBeat || beatCount % BEAT_FILE_EVERY == 0) sink?.append(line)
        if (isBeat) beatCount += 1
    }

    /** service 刷新导出头里的实时状态（mode / degrade / 最后编辑器）。 */
    fun noteLiveState(state: String) {
        liveState = state
    }

    /** 录制至今的总事件数（含被导出折叠的心跳）——导出头与可见行数
     *  分别展示，折叠不产生计数谜团。 */
    fun totalLogged(): Long = synchronized(lock) { seq }

    /** JS 心跳行（issue #13 v3）按 2.5s 一条持续写入，直接全量导出会把
     *  环形缓冲里的其它事件冲掉。导出时折叠：首条（起始证据）+ 最近
     *  KEEP 条（收尾证据）+ 中间计数行（带被折叠的 seq 区间，导出里的
     *  编号空洞对得上号）——心跳「持续存在」由计数与最后一条的时间戳
     *  共同证明，卡死现场则是心跳行戛然而止。 */
    fun snapshot(): List<String> {
        val tail = sink?.readTail(EXPORT_FILE_TAIL).orEmpty()
        val (live, savedIncident) = synchronized(lock) { events.toList() to touchIncident }
        val liveSet = live.toHashSet()
        val persisted = tail.filterNot { it in liveSet }
        val recent = foldBeats(if (persisted.isEmpty()) live else persisted + live)
        val incident = savedIncident.ifEmpty {
            runCatching { touchIncidentFile?.readLines()?.takeLast(EXPORT_FILE_TAIL) }.getOrNull().orEmpty()
        }
        return if (incident.isEmpty()) recent else recent +
            listOf("--- last touch incident (frozen, may repeat recent events) ---") + incident +
            listOf("--- end touch incident ---")
    }

    /** 所有格式均导出原始字节，预算不足与读取失败必须显式入档。 */
    internal fun tombstoneAttachments(): List<DiagnosticTraceArchive.Attachment> {
        val dir = tombstoneDir ?: return emptyList()
        val exported = DiagnosticTraceArchive.export(dir)
        exported.omissions.forEach { log("exitTrace", it) }
        return exported.attachments
    }

    private fun foldBeats(all: List<String>): List<String> {
        val isBeat: (String) -> Boolean = { it.contains(" js heartbeat ") }
        val beats = all.count(isBeat)
        return if (beats <= KEEP_BEATS + 1) {
            all
        } else {
            val out = ArrayList<String>(all.size - beats + KEEP_BEATS + 2)
            val droppedSeqs = ArrayList<Int>()
            // 首个心跳保留，其余心跳只留最后 KEEP 条；被折叠的计中间。
            val lastKept = all.filter(isBeat).takeLast(KEEP_BEATS).toHashSet()
            var firstBeatSeen = false
            for (line in all) {
                if (!isBeat(line)) {
                    out.add(line)
                } else if (!firstBeatSeen || lastKept.contains(line)) {
                    out.add(line)
                    firstBeatSeen = true
                } else {
                    droppedSeqs.add(seqOf(line))
                }
            }
            if (droppedSeqs.isNotEmpty()) {
                out.add(
                    out.indexOfFirst(isBeat) + 1,
                    "… ${droppedSeqs.size} heartbeat lines elided (#${compactRanges(droppedSeqs)})",
                )
            }
            out
        }
    }

    private fun wallClock(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())

    /** 行文本里的序号（"#N "），解析失败给 0。 */
    private fun seqOf(line: String): Int =
        Regex("""#(\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** 序号列表 → 紧凑区间（1,2,3,7 → "1-3,7"）。 */
    private fun compactRanges(seq: List<Int>): String {
        val sorted = seq.sorted()
        val parts = mutableListOf<String>()
        var start = sorted.first()
        var prev = start
        for (n in sorted.drop(1)) {
            if (n == prev + 1) {
                prev = n
            } else {
                parts.add(if (start == prev) "$start" else "$start-$prev")
                start = n
                prev = n
            }
        }
        parts.add(if (start == prev) "$start" else "$start-$prev")
        return parts.joinToString(",")
    }

    /**
     * 落盘镜像：单线程串行追加，逐行 flush（进程被杀时最后一条已完整
     * 到内核即不丢）。普通日志最多积压 512 行，溢出丢弃且不反压输入；
     * 关键日志不丢，调用方等到 fsync。超量保留尾部 [FILE_TRIM_TO] 行。
     */
    internal class DiagSink(
        private val file: File,
        private val sync: (FileOutputStream) -> Unit = { it.fd.sync() },
    ) {
        private data class Entry(val line: String, val written: java.util.concurrent.CountDownLatch? = null)
        private val queue = java.util.concurrent.LinkedBlockingQueue<Entry>()
        private val ordinaryCount = java.util.concurrent.atomic.AtomicInteger()
        private val fileLock = java.util.concurrent.locks.ReentrantLock()
        private var lines = -1

        private val started = java.util.concurrent.atomic.AtomicBoolean()

        private fun ensureStarted() {
            if (started.compareAndSet(false, true)) {
                Thread({ drainLoop() }, "feelime-diag").apply { isDaemon = true }.start()
            }
        }

        fun append(line: String) {
            if (ordinaryCount.incrementAndGet() > 512) {
                ordinaryCount.decrementAndGet()
                return
            }
            ensureStarted()
            queue.add(Entry(line))
        }

        fun appendCritical(line: String): java.util.concurrent.CountDownLatch {
            val written = java.util.concurrent.CountDownLatch(1)
            ensureStarted()
            queue.add(Entry(line, written))
            return written
        }

        private fun drainLoop() {
            while (true) {
                val first = try { queue.take() } catch (_: InterruptedException) { return }
                val batch = ArrayList<Entry>().apply {
                    add(first)
                    queue.drainTo(this, 64)
                }
                ordinaryCount.addAndGet(-batch.count { it.written == null })
                try {
                    fileLock.lock()
                    try {
                        file.parentFile?.mkdirs()
                        if (lines < 0) lines = if (file.exists()) file.readLines().size else 0
                        FileOutputStream(file, true).use { out ->
                            out.write(batch.joinToString("\n", postfix = "\n") { it.line }.toByteArray())
                            out.flush()
                        }
                        lines += batch.size
                        if (lines > MAX_FILE_LINES) trimLocked()
                        if (batch.any { it.written != null }) {
                            FileOutputStream(file, true).use { sync(it) }
                        }
                    } finally {
                        fileLock.unlock()
                    }
                } catch (_: Throwable) {
                    // 写线程不能因异常退出再递归进入崩溃日志等待，IO 故障仍尽力取证。
                } finally {
                    batch.forEach { it.written?.countDown() }
                }
            }
        }

        private fun trimLocked() {
            // 保留行按行分隔拼回（codex 评审 P1：分隔符为空会把 2000 条
            // 拼成一条巨行——readTail 的按行截尾、心跳折叠、后续裁剪的
            // 行数口径全毁）。
            val kept = file.readLines().takeLast(FILE_TRIM_TO)
            file.writeText(kept.joinToString("\n", postfix = "\n"))
            lines = kept.size
        }

        /** 导出路径调用：读尾部 [n] 行。不做排空——尚未落盘的事件必在
         *  调用方（snapshot）并集的内存环里（logLocked 先进环再入队），
         *  等在途写落盘是白等；原先 submit 空任务排在永不返回的
         *  drainLoop 之后，导出每次干等 2s 超时且读数可能撞上裁剪重写
         *  （codex 评审 P2）。持 fileLock 与写线程互斥，读到的一定是
         *  完整文件。 */
        fun readTail(n: Int): List<String> {
            fileLock.lock()
            try {
                return file.takeIf { it.exists() }?.readLines()?.takeLast(n).orEmpty()
            } finally {
                fileLock.unlock()
            }
        }
    }
}
