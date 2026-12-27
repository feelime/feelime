package com.feelime.ime.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.os.SystemClock
import com.feelime.ime.nativeengine.NativeSmoke
import java.io.File
import java.io.PushbackInputStream
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import org.json.JSONObject

/**
 * 两个引擎共用来源相同的槽。Feelime 只编译 FPY，切回 Rime 时再
 * 还原该槽的缓存或通过 librime maintenance 编译 table/prism。
 *
 * 布局（详见 [BaseDictFiles]）：
 * - `files/rime-user/`（librime 的 user_data_dir）——编译期暂放 umbrella/
 *   31 变体 schema/default.yaml + `rime-dict-source/` 用户源；
 * - maintenance 产物落 `files/rime-user/build/`（traits 的显式 staging_dir
 *   ——librime 对它不做 build/ 追加，见 bridge 注释），运行时按
 *   staging > shared 顺序解析，天然覆盖内置 frost；
 * - 编译完成后 user 根的 yaml 源全部删除，用户源挪去 `files/rime-user-dict/`
 *   留档（该目录与 user/build 都不进 userdata 备份）；
 * - 换装经 [ACTION_BASE_DICT_CHANGED] 广播走既有 reloadGlobal + 会话重建链。
 *
 * 并发与生命周期（codex review P1-3/4/5 的边界）：
 * - maintenance 期间 librime 服务整体 disabled（上游语义）——中文输入
 *   暂不可用，UI 明示；不尝试在编译期间保持输入。
 * - 编译期间任何 reloadGlobal（finalize 内部会 join 编译线程）都会阻塞
 *   调用线程数分钟——FeelimeService 的广播 receiver 以 [isBuilding] 拦截，
 *   编译完成事件本身的重载统一补齐。
 * - 事务标记 `installing`：进程中断后由 [sweepPending] 在引擎初始化前
 *   全量回滚到内置词库，杜绝半截产物进入运行时。
 */
object BaseDictInstaller {
    const val ACTION_BASE_DICT_CHANGED = "com.feelime.ime.BASE_DICT_CHANGED"
    const val PREF_FILE = "feelime_base_dict"
    private const val KEY_MODE = "mode" // builtin | custom
    private const val KEY_NAME = "name"
    private const val KEY_INSTALLED_AT = "installed_at"
    private const val KEY_SOURCE_SHA = "source_sha"
    private const val KEY_PENDING_BASE = "pending_rime_base"
    private const val KEY_COMPILE_KEY = "compile_key"
    private const val KEY_CACHE_DIRTY = "cache_dirty"
    private const val KEY_INSTALLING = "installing"
    // #37：码表域检测结果（-1=未检测）。切得开拼音音节的码列占比低于
    // 阈值 → 形码/音形码表特征，全拼方案（拼音 prism）下大量码无法命中。
    private const val KEY_NON_PINYIN_RATIO = "non_pinyin_ratio"
    private const val NON_PINYIN_THRESHOLD = 0.5f
    private const val NON_PINYIN_SAMPLE = 4000

    /** #35 带调码表检测：抽样码列带声调字符的占比超阈值 → 疑似完整版
     *  （如万象 Base，码列 ā bà 形态），完整版打不出（键面无调）——
     *  持续提示改用去调 Lite 版。Lite（去调后 a ba）与英文表占比≈0。 */
    private const val KEY_TONED = "toned"
    /** 基底词条数（#35 T9 内存门的 flypy 联动用，兼诊断）。 */
    private const val KEY_TAB_LINES = "tab_lines"
    /** T9 因词条量/内存被跳过（E：设置页持续提示直到换库/换小库）。 */
    private const val KEY_T9_SKIPPED = "t9_skipped"
    /** 主表构建的内存估算系数（实测万象 2.7M 词条峰值 1.2GB ≈ 450B/条）。 */
    private const val BASE_BUILD_BYTES_PER_ENTRY = 600L
    private const val TONE_RATIO_THRESHOLD = 0.02

    // ---- 导入进度模型（librime maintenance 无逐 schema 回调，进度取两
    // 个真实信号拼装：COPYING 段按源流字节数（精确）；COMPILING 段按
    // staging 产物落盘计数（librime 逐 schema 串行编译、编完即落盘）。
    // 段权重 COPY 15 / COMPILE 80 / ACTIVATE 5、compile 段内主 table
    // 占 70%（ace 209 万词条实测：table 收集+落盘 ~50s / 编译段总 ~75s）。
    // percent 单调不减；ETA 由 UI 用 elapsed/percent 外推（比例外推天然
    // 自校准：慢机已耗时长 → ETA 自动变长，不引入设备速率常量）。 ----
    private const val PROGRESS_WEIGHT_COPY = 0.15
    private const val PROGRESS_WEIGHT_COMPILE = 0.80

    /** compile 段内单个产物的原始权重（音形等无主 table 的清单会被
     *  [compileProgress] 归一化，不依赖 luna_pinyin 在场）。 */
    fun productWeight(product: String, expected: List<String>): Double {
        if (product == "luna_pinyin.table.bin") return 0.70
        if (product == "luna_pinyin.prism.bin") return 0.08
        val rest = expected.count {
            it != "luna_pinyin.table.bin" && it != "luna_pinyin.prism.bin"
        }.coerceAtLeast(1)
        return 0.22 / rest
    }

    /** COMPILING 进度 JSON（detail = 未完成产物里权重最大的 schema；
     *  done 为空时不给 detail——0/N 时不知道 librime 在编哪项，
     *  「正在编 X」是猜。权重归一化后全完成显式 95（codex P2：浮点
     *  截断会得到 94；音形两件清单旧公式只到 50%）。 */
    fun compileProgress(done: Set<String>, expected: List<String>): JSONObject {
        val weights = expected.associateWith { productWeight(it, expected) }
        val sum = weights.values.sum()
        val acc = weights.filterKeys { it in done }.values.sum()
        val complete = done.size >= expected.size
        val percent = if (complete) 95 else
            (100 * (PROGRESS_WEIGHT_COPY + PROGRESS_WEIGHT_COMPILE * acc / sum)).toInt()
        val pending = expected.filter { it !in done }
            .maxByOrNull { productWeight(it, expected) }
        return JSONObject()
            .put("percent", percent.coerceIn(0, 95))
            .put("done", done.size)
            .put("total", expected.size)
            .putOpt("detail", if (done.isEmpty() || pending == null) JSONObject.NULL
                else pending.removeSuffix(".prism.bin").removeSuffix(".table.bin"))
    }

    /** COPYING 进度 JSON（源流字节比；size<=0 时只报已读量无 percent）。 */
    fun copyProgress(read: Long, size: Long, name: String?): JSONObject {
        val frac = if (size > 0) (read.toDouble() / size).coerceIn(0.0, 1.0) else 0.0
        return JSONObject()
            .putOpt("percent", if (size > 0)
                (100 * PROGRESS_WEIGHT_COPY * frac).toInt() else JSONObject.NULL)
            .put("done", read)
            .put("total", if (size > 0) size else 0)
            .putOpt("detail", name ?: JSONObject.NULL)
    }


    // ---- #20 音形码表导入（小鹤音形）：独立于基底词库的第二换装通道 ----
    // 事务标记共用 KEY_INSTALLING（编译期间进程中断由 sweepPending 回滚），
    // kind 区分回滚目标（基底全量 vs 仅音形产物）。
    private const val KEY_INSTALLING_KIND = "installing_kind"
    private const val KIND_BASE = "base"
    private const val KIND_FLYPY = "flypy"
    /** 写入事务的进程 pid（codex P1-2）：编译期间重开设置页时
     *  sweepPending 不能把 worker 正在跑的事务当进程中断回滚——
     *  「同 pid + isBuilding」= 本进程在编，跳过；否则才是冷启动
     *  残留（别的 pid 写的，或本 pid 但 worker 已收尾）。 */
    private const val KEY_INSTALLING_PID = "installing_pid"
    private const val KEY_FLYPY_MODE = "flypy_mode"    // custom | -
    private const val KEY_FLYPY_NAME = "flypy_name"
    private const val KEY_FLYPY_SHA = "flypy_sha"
    private const val KEY_FLYPY_RIME_SHA = "flypy_rime_sha"
    const val EXTRA_SOURCE_ONLY = "source_only"
    private const val KEY_FLYPY_AT = "flypy_installed_at"
    /** 音形码表量级 ~1MB（码+词 6 万条），20MB 上限足够宽。 */
    private const val FLYPY_MAX_SOURCE_BYTES = 20L * 1024 * 1024

    // ---- 多槽（#7）：导入过的基底词库各存一槽，可列表选择/删除/再次
    // 激活，不必重新走 SAF。槽目录 files/rime-user-dict/slots/<sha12>/，
    // 源文件 + meta.json（name/sha/entries/installedAt）。flypy 留档独立
    // 子目录——旧版 base/flypy 共用 rime-user-dict 根，任一通道清留档
    // 都会把对方的存档一起删掉（用户实录「引入形码表后基底词库被
    // 重置」的存储层根因）。
    private const val SLOT_META = "meta.json"
    private const val SLOTS_DIR = "slots"
    private const val FLYPY_ARCHIVE_DIR = "flypy"
    private fun slotsRoot(context: Context): File =
        File(context.filesDir, "rime-user-dict/$SLOTS_DIR")
    fun slotDir(context: Context, slotId: String): File =
        File(slotsRoot(context), slotId)
    /** 激活中的基底源目录（builtin 或槽丢失 = null）。 */
    fun activeSourceDir(context: Context): File? {
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val sha = prefs.getString(KEY_SOURCE_SHA, null) ?: return null
        val dir = slotDir(context, sha.take(12))
        return if (dir.isDirectory) dir else null
    }

    /** 模糊音补编的双职标记（codex 二轮 P1-1/P2-4/P2-6）：忙时排队
     *  补偿的 pending mask；编译前置的事务位（进程中断后 sweepPending
     *  据此删半成品 prism——librime 原地写入，被杀时文件可能存在但不
     *  完整，「isFile 即有效」不成立）。 */
    private const val KEY_FUZZY_PENDING_MASK = "fuzzy_pending_mask"
    private const val KEY_FUZZY_COMPILING_MASK = "fuzzy_compiling_mask"

    /** #20 编译产物（staging）。compiled schema yaml 是 DictCompiler 输出，
     *  运行时 schema 组件要读，回滚时与 bin 一起删；reverse.bin 是
     *  table_translator 的反查表（AVD 实测会产出，一并清理）。 */
    private val FLYPY_PRODUCTS = listOf(
        BaseDictFiles.FLYPY_TABLE, "flypy.prism.bin", "flypy.reverse.bin",
        "${BaseDictFiles.FLYPY_SCHEMA}.schema.yaml",
    )

    /** #37 门闸（codex P2-4）：阈值约定严格小于——恰好 0.5 的拼音系
     *  码表不算形码（`in 0f..THRESHOLD` 是闭区间，会误报）。 */
    fun nonPinyinHint(mode: String, built: Boolean, ratio: Float): Double? =
        if (mode == "custom" && built && ratio >= 0f && ratio < NON_PINYIN_THRESHOLD) ratio.toDouble() else null

    /** #35 门闸：只在 custom 已编译生效时提示。 */
    fun tonedHint(mode: String, built: Boolean, toned: Boolean): Boolean =
        mode == "custom" && built && toned

    private const val MAX_SOURCE_BYTES = 150L * 1024 * 1024
    /** 提醒阈值（#35 万象实测修正）：2.7M 词条的全套 36 个 prism 在
     *  慢机上要 1 小时量级。超时不再判负回滚——只是把进度文案切到
     *  DRAINING 并记日志，join 等编译自然结束后按产物完整性定成败
     *  （慢设备 drain 完、产物齐 = 成功；真缺产物才回滚）。 */
    private const val MAINTENANCE_TIMEOUT_MS = 45 * 60 * 1000L
    private const val PROGRESS_EVERY_MS = 2000L

    /** 编译期校验的产物清单（staging= user/build 下；缺任一即失败回滚）。
     *  #35 延迟编译：随编译清单推导（luna 产 table+prism，其余 schema 只
     *  产 prism；模糊音变体只在进入本次清单时校验）。 */
    private fun requiredProducts(schemas: List<String>): List<String> =
        schemas.flatMap { schema ->
            if (schema == "luna_pinyin") {
                listOf("luna_pinyin.table.bin", "luna_pinyin.prism.bin")
            } else if (schema == BaseDictFiles.FLYPY_SCHEMA) {
                listOf(BaseDictFiles.FLYPY_TABLE, "flypy.prism.bin")
            } else {
                listOf("$schema.prism.bin")
            }
        }

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "feelime-base-dict") }
    private val building = AtomicBoolean(false)

    /** 忙时排队的登记/消费共用锁（codex 三轮 P2-3）：CAS 失败到写 pending
     *  之间若被切走，收尾消费可能读到旧值 0 提前结束——丢唤醒。同锁后
     *  消费方必然看到登记方刚写的值。 */
    private val pendingLock = Any()

    // 可重订阅的状态快照（codex review P2-8）：编译期间设置页关闭重开，
    // 新页面从 state 恢复提示行，不依赖旧 bridge 的事件回调。
    @Volatile private var operationKind: String? = null
    @Volatile private var stageSnapshot: String? = null
    @Volatile private var stageStartedAt: Long = 0L
    /** 导入进度快照（{percent?,done,total,detail?}，与 stage 同生命周期；
     *  进度模型见 companion PROGRESS_ 注释）。status()/statusJson 合并
     *  下发，事件推到设置页。 */
    @Volatile private var progressSnapshot: JSONObject? = null

    /** ANALYZING 心跳的生命周期（codex P1 修）：flag 停止 + join 收割，
     *  与 stageSnapshot 解耦——收尾清空与心跳 status() 写回的交错会把
     *  阶段复活成永久心跳。stop 在 installAsync 收尾与进 COMPILING
     *  两处，done/error 事件保证在心跳退出之后。 */
    private val analyzingFlag = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var analyzingThread: Thread? = null

    private fun startProgressHeartbeat(pushEvent: (JSONObject) -> Unit) {
        progressSnapshot = null
        analyzingFlag.set(true)
        analyzingThread = Thread {
            while (analyzingFlag.get()) {
                try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
                if (!analyzingFlag.get()) break
                runCatching {
                    pushEvent(JSONObject().put("type", "dictBaseProgress")
                        .put("stage", stageSnapshot ?: return@Thread)
                        .putOpt("operation", operationKind)
                        .putOpt("progress", progressSnapshot ?: JSONObject.NULL)
                        .put("elapsedMs", SystemClock.elapsedRealtime() - stageStartedAt))
                }
            }
        }.also { it.isDaemon = true; it.start() }
    }

    private fun stopAnalyzingHeartbeat() {
        analyzingFlag.set(false)
        analyzingThread?.let { t -> runCatching { t.interrupt(); t.join(2500) } }
        analyzingThread = null
    }

    /** 编译期的切换目标（#7 用户裁定：文案要反馈实际生效的词库）：
     *  槽 id / "builtin"（revert），null = 非切换类编译（SAF 导入）。
     *  state 随 building 下发 targetSlot——页面重开也能标出
     *  「当前生效 X，正在切换到 Y」。 */
    @Volatile private var pendingSlotId: String? = null

    /** @param pushEvent 主线程安全的 WebView 事件推送（SettingsBridge 提供）。 */
    fun installAsync(
        context: Context,
        uri: Uri,
        displayName: String,
        pushEvent: (JSONObject) -> Unit,
        onFinished: () -> Unit,
    ) {
        check(building.compareAndSet(false, true)) { "install already running" }
        val app = context.applicationContext
        operationKind = KIND_BASE
        stageSnapshot = "COPYING"
        progressSnapshot = null
        stageStartedAt = SystemClock.elapsedRealtime()
        worker.execute {
            // 编译保活（ace 实录：灭屏数分钟 ColorOS 静默清进程）。收尾的
            // stop 在补偿排队之后——排进来的补编任务会自己再 start。
            CompileGuardService.start(app)
            val native = PinyinBackend.current(app) == "feelime"
            val result = runCatching {
                if (native) installNative(app, uri, displayName, pushEvent)
                else installBlockingInternal(app, SourceInput.Uri(uri), displayName, pushEvent)
            }.getOrElse {
                android.util.Log.w("FeelimeBaseDict", "base operation failed", it)
                if (!native) rollback(app)
                InstallResult("BASE_DICT_INTERNAL", changed = !native)
            }
            // building 先清（换装广播的前置——receiver 的 P1-4 守卫正拦着
            // 编译期的 reloadGlobal）。此后本 lambda 不再触碰 building：
            // 收尾补偿排入的下一个补编任务由它自己的 CAS 持有，上一个
            // 任务的 finally 若再清零会让补编全程裸奔（codex 三轮 P1-1）。
            stageSnapshot = null
            progressSnapshot = null
            // 心跳先于完成事件退出（codex P1）：join 后不再有迟到事件
            // 把已收起的 building 行复活。
            stopAnalyzingHeartbeat()
            operationKind = null
            building.set(false)
            val code = result.code
            try {
                if (result.changed) {
                    app.sendBroadcast(Intent(ACTION_BASE_DICT_CHANGED).setPackage(app.packageName)
                        .putExtra(EXTRA_SOURCE_ONLY, native))
                }
                pushEvent(
                    JSONObject()
                        .put("type", if (code == null) "dictBaseDone" else "dictBaseError")
                        .put("code", code ?: "OK")
                        .put("message", if (code == null) swappedMessage(app)
                            else messageFor(app, code)),
                )
                onFinished()
            } finally {
                CompileGuardService.stop(app)
            }
            // 补偿放 building/FGS 语义收尾之后（P2-6）：走了排队路径的由
            // compensatePendingFuzzy 处理；没走成排队的（基底导入期 mode
            // 尚未提交、receiver 早退，切到的组合不在安装清单）由这次
            // 无条件补判兜住——prism 已在就 no-op。
            compensatePendingFuzzy(app)
            if (result.code == null) ensureFuzzyVariantIfNeeded(app)
        }
    }

    fun isBuilding(): Boolean = building.get()

    /** #95：T9 是否因大词库跳编而不可用（与设置页 t9Skipped 提示同口径：
     *  自定义基底 + 跳过标记 + staging 无 t9 prism）。供键盘 selectMode
     *  拒绝时区分「永久停用（换词库才能恢复）」与「准备中」。 */
    fun isT9Skipped(context: Context): Boolean {
        if (PinyinBackend.current(context) == "feelime") return false
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val built = File(context.filesDir, "rime-user/build/luna_pinyin.table.bin").isFile
        return prefs.getString(KEY_MODE, "builtin") == "custom" && built &&
            prefs.getBoolean(KEY_T9_SKIPPED, false) &&
            !File(context.filesDir, "rime-user/build/luna_pinyin_t9.prism.bin").isFile
    }

    /** 忙时排队的补编补偿（P2-6）：任务收尾（building 已清零）统一触发。
     *  目标变体若本次安装清单已编出（prism 在），ifNeeded 自行 no-op。 */
    private fun compensatePendingFuzzy(app: Context) {
        synchronized(pendingLock) {
            val pending = app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                .getInt(KEY_FUZZY_PENDING_MASK, 0)
            if (pending != 0) {
                app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit()
                    .remove(KEY_FUZZY_PENDING_MASK).apply()
                ensureFuzzyVariantIfNeeded(app)
            }
        }
    }

    /** Serialize an engine change with imports. A new source only needs
     *  Rime products if the user actually switches back to Rime. */
    fun selectBackend(context: Context, value: String, pushEvent: (JSONObject) -> Unit, onFinished: () -> Unit) {
        if (!building.compareAndSet(false, true)) return
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val active = activeSourceDir(app)
        if (value == "feelime" && active != null && PinyinBackend.current(app) != "feelime") {
            runActivation(app, active.name, pushEvent, onFinished, returning = false, switchingToFeelime = true)
            return
        }
        val returning = value == "rime" && (PinyinBackend.current(app) == "feelime" || restoringRime(app))
        if (returning && (needsBaseIndex(app) || missingFuzzyMask(app) != null)) {
            runActivation(app, prefs.getString(KEY_SOURCE_SHA, null).orEmpty().take(12), pushEvent, onFinished, true)
            return
        }
        if (returning && needsShapeIndex(app)) {
            runFlypy(app, null, prefs.getString(KEY_FLYPY_NAME, null).orEmpty(), pushEvent, onFinished)
            return
        }
        try {
            PinyinBackend.set(app, value)
            markRecovery(app, false)
        } finally {
            building.set(false)
        }
        if (returning) resumeRimeMaintenance(app)
    }

    private fun missingFuzzyMask(app: Context): Int? {
        val mask = FuzzyPinyin.mask(app)
        if (BaseDictFiles.fuzzyVariant(mask) == null || activeSourceDir(app) == null) return null
        return mask.takeUnless { fuzzyVariantsIntact(app, it) }
    }

    private fun needsBaseIndex(app: Context): Boolean {
        val prefs = app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_PENDING_BASE, false) ||
            (activeSourceDir(app) != null && !File(app.filesDir, "rime-user/build/luna_pinyin.table.bin").isFile)
    }

    private fun needsShapeIndex(app: Context) =
        app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).getString(KEY_FLYPY_MODE, null) == "custom" &&
            shapeTable(app).isFile && !isFlypyInstalled(app)

    // Recovery is operational state, never a backed-up user preference.
    private const val RECOVER_RIME = "recover_rime"
    fun restoringRime(app: Context): Boolean {
        if (!app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).getBoolean(RECOVER_RIME, false)) return false
        // A new import, reverting to stock or disabling fuzzy spelling can
        // remove the last outstanding dependency without a recovery callback.
        return isBuilding() || needsBaseIndex(app) || missingFuzzyMask(app) != null || needsShapeIndex(app)
    }

    private fun markRecovery(app: Context, pending: Boolean) {
        app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit().putBoolean(RECOVER_RIME, pending).apply()
    }

    private fun recoveryEvent(app: Context, event: JSONObject) {
        if (event.optString("type").endsWith("Error")) {
            android.os.Handler(app.mainLooper).post {
                android.widget.Toast.makeText(app, event.optString("message"), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    fun rimeAvailable(app: Context, mode: InputMode): Boolean {
        if (isBuilding() || restoringRime(app)) return false
        if (mode != InputMode.STROKE && mode != InputMode.FLYPY &&
            (needsBaseIndex(app) || missingFuzzyMask(app) != null)) return false
        return EngineDataStore.isModeReady(app, mode, forRime = true)
    }

    // Settings can be restored without going through selectBackend. The Rime
    // user directory swap excludes build/, while the local shape source survives.
    fun afterUserdataReady(context: Context) {
        val app = context.applicationContext
        if (PinyinBackend.current(app) != "rime") {
            markRecovery(app, false)
            return
        }
        if (needsBaseIndex(app) || missingFuzzyMask(app) != null) {
            // Wait for the current import to finish before changing a restored preference.
            if (!building.compareAndSet(false, true)) {
                worker.execute { afterUserdataReady(app) }
                return
            }
            val slot = activeSourceDir(app)?.name.orEmpty()
            markRecovery(app, true)
            runActivation(app, slot, { recoveryEvent(app, it) }, {}, true)
            return
        }
        if (needsShapeIndex(app) && building.compareAndSet(false, true)) {
            val name = app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).getString(KEY_FLYPY_NAME, null)
            markRecovery(app, true)
            runFlypy(app, null, name.orEmpty(), { recoveryEvent(app, it) }, {})
        } else if (!isBuilding()) {
            markRecovery(app, false)
            resumeRimeMaintenance(app)
        }
    }

    // A user can change fuzzy settings while using Feelime, with no Rime
    // compilation. Recheck at the transition even when the IME stays alive.
    private fun resumeRimeMaintenance(app: Context) {
        worker.execute {
            ensureT9Initials(app)
            ensureFuzzyVariantIfNeeded(app)
        }
    }

    fun installFlypyAsync(
        context: Context,
        uri: Uri,
        displayName: String,
        pushEvent: (JSONObject) -> Unit,
        onFinished: () -> Unit,
    ) {
        if (!building.compareAndSet(false, true)) return
        runFlypy(context.applicationContext, uri, displayName, pushEvent, onFinished)
    }

    // A null URI means compiling the already published source for Rime.
    private fun runFlypy(
        app: Context, uri: Uri?, displayName: String,
        pushEvent: (JSONObject) -> Unit, onFinished: () -> Unit,
    ) {
        operationKind = KIND_FLYPY
        stageSnapshot = "COPYING"
        progressSnapshot = null
        stageStartedAt = SystemClock.elapsedRealtime()
        val fromFeelime = PinyinBackend.current(app) == "feelime"
        val sourceOnly = uri != null && fromFeelime
        worker.execute {
            if (!sourceOnly) CompileGuardService.start(app)
            val result = runCatching { installFlypyBlocking(app, uri, displayName, sourceOnly, pushEvent) }
                .getOrElse {
                    android.util.Log.w("FeelimeBaseDict", "shape install failed", it)
                    val publishing = app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                        .getBoolean(KEY_INSTALLING, false)
                    if (publishing && !sourceOnly) rollbackFlypy(app)
                    InstallResult("BASE_DICT_INTERNAL", changed = publishing)
                }
            if (uri == null && result.code == null) {
                if (fromFeelime) PinyinBackend.set(app, "rime")
                markRecovery(app, false)
            }
            if (result.code != null) pruneShapeSources(app)
            stageSnapshot = null
            progressSnapshot = null
            operationKind = null
            building.set(false)
            try {
                if (result.changed) {
                    app.sendBroadcast(Intent(ACTION_BASE_DICT_CHANGED).setPackage(app.packageName)
                        .putExtra(EXTRA_SOURCE_ONLY, sourceOnly))
                }
                pushEvent(
                    JSONObject()
                        .put("type", if (result.code == null) "flypyDone" else "flypyError")
                        .put("code", result.code ?: "FLYPY_OK")
                        .put("message", messageFor(app, result.code ?: "FLYPY_OK")),
                )
                onFinished()
            } finally {
                if (!sourceOnly) CompileGuardService.stop(app)
            }
            compensatePendingFuzzy(app)
            if (uri == null && result.code == null) resumeRimeMaintenance(app)
        }
    }

    /** #20 移除音形码表（删产物 + 留档，模式菜单随之隐藏）。 */
    fun revertFlypyAsync(context: Context, pushEvent: (JSONObject) -> Unit, onFinished: () -> Unit) {
        check(building.compareAndSet(false, true)) { "install already running" }
        operationKind = KIND_FLYPY
        val app = context.applicationContext
        worker.execute {
            val code = runCatching { revertFlypy(app); null as String? }
                .getOrElse { "BASE_DICT_REVERT_FAILED" }
            operationKind = null
            building.set(false)
            if (code == null) {
                app.sendBroadcast(Intent(ACTION_BASE_DICT_CHANGED).setPackage(app.packageName))
            }
            pushEvent(JSONObject().put("type", "flypyDone")
                .put("code", code ?: "FLYPY_REVERTED")
                .put("message", messageFor(app, code ?: "FLYPY_REVERTED")))
            onFinished()
        }
    }

    /** Rebuild an imported base once when its T9 spelling rules predate 1.5.0. */
    fun ensureT9Initials(context: Context) {
        if (PinyinBackend.current(context) == "feelime") return
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_MODE, "builtin") != "custom" || building.get()) return
        val schema = File(context.filesDir, "rime-user/build/luna_pinyin_t9.schema.yaml")
        if (!schema.isFile || runCatching { schema.readText().contains("derive/^([a-z]).+$/\$1/") }.getOrDefault(false)) return
        val sha = prefs.getString(KEY_SOURCE_SHA, null) ?: return
        migrateLegacyArchive(context)
        if (!slotDir(context, sha.take(12)).isDirectory) return
        android.util.Log.i("FeelimeBaseDict", "upgrade imported T9 initials")
        runCatching { activateAsync(context, sha.take(12), { }, { }) }
            .onFailure { android.util.Log.w("FeelimeBaseDict", "T9 upgrade deferred", it) }
    }

    /** #35 延迟编译的补编入口：模糊音组合切换且目标变体 prism 缺失时，
     *  从留档源恢复编译现场，单独编这一个变体（真机 ~1.5min）。期间
     *  输入按严格全拼降级（fuzzySchemaId 找不到变体回落 null，现状
     *  语义），编完发换装广播让 IME 会话重建用上新变体。
     *  前置条件由调用方判（基底 custom；prism 确实缺失）。 */
    /** receiver 入口：按需判定（基底 custom 且目标变体 prism 缺失）再触发。
     *  忙时（导入/另一补编在跑）记 pending mask 由导入收尾补偿（codex
     *  二轮 P2-6：忙时直接丢弃会让目标变体一直缺失）。 */
    fun ensureFuzzyVariantIfNeeded(context: Context) {
        if (PinyinBackend.current(context) == "feelime") return
        val mask = FuzzyPinyin.mask(context)
        val variant = BaseDictFiles.fuzzyVariant(mask) ?: return
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_MODE, "builtin") != "custom") return
        // codex #73 审：只查全拼会让「已有全拼变体、缺 T9 变体」的升级
        // 用户永远停在严格 T9——两族都完整才算齐（T9 不适用时只看全拼）。
        if (fuzzyVariantsIntact(context, mask)) return
        android.util.Log.i("FeelimeBaseDict", "fuzzy variant $variant missing -> compile")
        ensureFuzzyVariantAsync(context, mask)
    }

    /** 两族模糊变体（全拼 + T9）都已完整 = 入口放行条件。T9 适用性
     *  与 [compileFuzzyVariant] 同门：staging 有严格 T9 prism（导入时
     *  内存门的裁决）且部署模板在场。 */
    private fun fuzzyVariantsIntact(context: Context, mask: Int): Boolean {
        if (!fuzzyVariantIntact(context, mask)) return false
        val staging = File(context.filesDir, "rime-user/build")
        val t9Applies = File(staging, "luna_pinyin_t9.prism.bin").isFile &&
            t9Template(context) != null
        if (!t9Applies) return true
        return fuzzyVariantIntact(context, mask, FuzzyPinyin.T9_SCHEMA_ID)
    }

    /** 变体产物可用 = prism 存在且无编译事务位残留（codex 三轮 P1-2：
     *  librime 原地写，中断的半截 prism 文件也在——只看 isFile 会把
     *  残骸当可用变体喂给运行时）。fuzzySchemaId 与入口共用本判定。 */
    fun fuzzyVariantIntact(context: Context, mask: Int,
        schemaId: String = FuzzyPinyin.SCHEMA_ID): Boolean {
        val variant = BaseDictFiles.fuzzyVariantOf(schemaId, mask) ?: return false
        if (!File(context.filesDir, "rime-user/build/$variant.prism.bin").isFile) return false
        return context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .getInt(KEY_FUZZY_COMPILING_MASK, 0) == 0
    }

    fun ensureFuzzyVariantAsync(context: Context, mask: Int) {
        if (mask !in BaseDictFiles.MASK_MIN..BaseDictFiles.MASK_MAX) return
        val app = context.applicationContext
        // codex 二轮 P1-1：补编与导入共用 building——期间 customPhrases 等
        // receiver 的 isBuilding 守卫必须同样拦住主线程 reloadGlobal（否则
        // finalize join 编译线程 = ANR）。抢不到即排队，由当前任务的收尾
        // （installBlocking 提交段 / 本函数结尾）统一补偿。
        synchronized(pendingLock) {
            if (!building.compareAndSet(false, true)) {
                context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit()
                    .putInt(KEY_FUZZY_PENDING_MASK, mask).apply()
                android.util.Log.i("FeelimeBaseDict", "busy -> fuzzy m$mask queued")
                return
            }
        }
        operationKind = "fuzzy"
        stageSnapshot = "COMPILING"
        stageStartedAt = SystemClock.elapsedRealtime()
        worker.execute {
            CompileGuardService.start(app)
            val code = runCatching { compileFuzzyVariant(app, mask) }
                .getOrElse { "BASE_DICT_INTERNAL" as String? }
            operationKind = null
            stageSnapshot = null
            progressSnapshot = null
            building.set(false)
            try {
                if (code != null) {
                    android.util.Log.w("FeelimeBaseDict", "fuzzy variant m$mask compile: $code")
                } else {
                    android.util.Log.i("FeelimeBaseDict", "fuzzy variant m$mask compiled")
                }
                // 失败也发（codex 二轮 P2-5）：reloadGlobal 已使旧会话失效，
                // 失败收尾同样要重建会话（回严格全拼），否则输入不恢复。
                app.sendBroadcast(Intent(ACTION_BASE_DICT_CHANGED).setPackage(app.packageName))
            } finally {
                CompileGuardService.stop(app)
            }
            // 补偿排队中的补编（串行 worker 上不存在重入）；放 building
            // 清零之后，下一个任务的 CAS 不被本任务的 finally 覆盖
            // （codex 三轮 P1-1）。
            compensatePendingFuzzy(app)
        }
    }

    /** 编一个模糊音变体；null=成功。事务位（KEY_FUZZY_COMPILING_MASK）
     *  先于 prism 落盘写、成功后清——中断残留由 sweepPending 删半成品。
     *  现场（源/umbrella/default/变体 schema）在 finally 统一清理（codex
     *  二轮 P2-5：失败出口不能残留半截现场影响下次补编）。 */
    private fun compileFuzzyVariant(context: Context, mask: Int): String? {
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_MODE, "builtin") != "custom") return "NOT_CUSTOM_BASE"
        val variant = BaseDictFiles.fuzzyVariant(mask) ?: return "BAD_MASK"
        val user = File(context.filesDir, "rime-user")
        val staging = File(user, "build")
        val prism = File(staging, "$variant.prism.bin")
        if (fuzzyVariantsIntact(context, mask)) {
            return null // 两族齐备且非中断残留，无需补编
        }

        val archive = activeSourceDir(context) ?: return "NO_ARCHIVE"
        val template = engineTemplate(context) ?: return "ENGINE_NOT_READY"
        // issue #73：T9 模糊变体同场补编。门 = staging 有 T9 prism（#95
        // 内存门移除后导入恒编出；仅旧版本跳编的存量基底无此产物）+ T9
        // 模板在场（旧资产混搭时缺失则跳过）。T9 变体编译失败不阻塞
        // 全拼（编译后按产物存在性分别判定）。
        val t9Variant = BaseDictFiles.t9FuzzyVariant(mask)
            ?.takeIf { File(staging, "luna_pinyin_t9.prism.bin").isFile }
            ?.takeIf { t9Template(context) != null }
        val schemas = listOfNotNull(variant, t9Variant)
        val defaultYaml = runCatching {
            BaseDictFiles.defaultYaml(
                context.assets.open(BaseDictFiles.ASSETS_DEFAULT).bufferedReader().readText(),
                schemas,
            )
        }.getOrNull() ?: return "NO_TEMPLATE"
        val sha = prefs.getString(KEY_SOURCE_SHA, "user") ?: "user"
        // 事务位：此后进程中断 → sweepPending 删该 prism（librime 原地
        // 写入，「文件存在」不等于完整）。
        prefs.edit().putInt(KEY_FUZZY_COMPILING_MASK, mask).apply()
        var result: String? = "STAGE_FAILED"
        try {
            runCatching {
                val sourceDir = File(user, BaseDictFiles.SOURCE_DIR).apply {
                    deleteRecursively(); mkdirs()
                }
                archive.listFiles()?.filter { it.isFile && it.name.endsWith(".dict.yaml") }?.forEach {
                    it.copyTo(File(sourceDir, it.name), overwrite = true)
                }
                File(user, BaseDictFiles.UMBRELLA_FILE).writeText(
                    BaseDictFiles.umbrellaYaml(
                        sha.take(12), stagedTableNames(sourceDir), stagedLineHint(prefs),
                    ),
                )
                val schemaText = BaseDictFiles.variantSchema(template, mask)
                File(user, "$variant.schema.yaml").writeText(schemaText)
                File(staging, "$variant.schema.yaml").writeText(schemaText)
                if (t9Variant != null) {
                    val t9Text = BaseDictFiles.t9VariantSchema(t9Template(context)!!, mask)
                    File(user, "$t9Variant.schema.yaml").writeText(t9Text)
                    File(staging, "$t9Variant.schema.yaml").writeText(t9Text)
                }
                File(user, BaseDictFiles.DEFAULT_FILE).writeText(defaultYaml)
                File(staging, BaseDictFiles.DEFAULT_FILE).writeText(defaultYaml)
            }.getOrElse { return finallyCleanup(user, staging, prefs, "STAGE_FAILED") }

            // 冷启动竞态（取证实录：service onCreate 的补偿补编跑在首次
            // 会话之前，引擎未 init——reloadGlobal 对未初始化引擎是 no-op，
            // start_maintenance 里 !g_initialized 直接 return 0，补编必败。
            // installBlocking 一直有 ensureGlobalInit，这里补齐同款前置）。
            runCatching { RimeTextEngine.ensureGlobalInit(context) }
                .getOrElse { return finallyCleanup(user, staging, prefs, "ENGINE_NOT_READY") }
            runCatching { RimeTextEngine.reloadGlobal(context, forMaintenance = true) }
                .getOrElse { return finallyCleanup(user, staging, prefs, "RELOAD_FAILED") }
            // 冷启动竞态（实测实录）：reloadGlobal 后初始部署线程可能
            // 还在跑，startMaintenance 直接 false——join 等它收尾再试一次。
            if (!NativeSmoke.rimeStartMaintenance(false)) {
                NativeSmoke.rimeJoinMaintenance()
                if (!NativeSmoke.rimeStartMaintenance(false)) {
                    return finallyCleanup(user, staging, prefs, "MAINTENANCE_FAILED")
                }
            }
            pollMaintenance({ })
            NativeSmoke.rimeJoinMaintenance()
            if (t9Variant != null && !File(staging, "$t9Variant.prism.bin").isFile) {
                android.util.Log.w("FeelimeBaseDict", "t9 fuzzy variant m$mask missing after compile")
            }
            result = if (prism.isFile) null else "PRISM_MISSING"
            return result
        } finally {
            finallyCleanup(user, staging, prefs, result ?: "")
        }
    }

    /** 补编收尾清场：编译源（user 根）+ default 双落位 + 事务位；成功时
     *  变体 compiled schema 与 prism 留 staging（运行时要读）。返回 code
     *  透传（finally 里 return 的 Kotlin 惯用法：正常路径先算好 result）。 */
    private fun finallyCleanup(
        user: File,
        staging: File,
        prefs: android.content.SharedPreferences,
        code: String,
    ): String {
        File(user, BaseDictFiles.SOURCE_DIR).deleteRecursively()
        File(user, BaseDictFiles.UMBRELLA_FILE).delete()
        File(user, BaseDictFiles.DEFAULT_FILE).delete()
        File(staging, BaseDictFiles.DEFAULT_FILE).delete()
        // 变体 schema 源（maintenance 的源解析用）也清——实测漏删会在
        // user 根累积 luna_pinyin_fuzzy_m*.schema.yaml。
        (BaseDictFiles.MASK_MIN..BaseDictFiles.MASK_MAX).forEach { mask ->
            File(user, "${FuzzyPinyin.SCHEMA_ID}_m$mask.schema.yaml").delete()
            File(user, "${FuzzyPinyin.T9_SCHEMA_ID}_m$mask.schema.yaml").delete()
        }
        // 成功/确认无产物（PRISM_MISSING = prism 根本没写出）清事务位；
        // 中途失败保留事务位——半成品/无产物都视为不可用，下次补编
        // 重走（开头 isFile && compiling==0 判定拦截误用）。
        if (code == "" || code == "PRISM_MISSING") {
            val edit = prefs.edit().remove(KEY_FUZZY_COMPILING_MASK)
            if (code == "") edit.putBoolean(KEY_CACHE_DIRTY, true)
            edit.apply()
        }
        return code
    }

    /** 留档目录里的表文件名（补编现场恢复用）。顺序同样过
     *  [orderImportTables]——模糊音补编会就地重写全量伞表，走回字典序
     *  等于把主安装路径修好的 41448/8105 先后又改回去。 */
    private fun stagedTableNames(sourceDir: File): List<String> =
        orderImportTables(
            sourceDir.listFiles()?.filter { it.isFile && it.name.endsWith(".dict.yaml") }
                .orEmpty(),
        ).map { it.name }

    /** umbrella 的行数注释位（补编路径拿不到精确值，留诊断提示）。 */
    private fun stagedLineHint(@Suppress("UNUSED_PARAMETER") prefs: android.content.SharedPreferences): Int = 0

    private fun shapeDir(context: Context) = File(context.filesDir, "rime-flypy-source")

    private fun shapeName(sha: String?): String =
        if (sha != null && sha.matches(Regex("[0-9a-f]{64}"))) "$sha.yaml" else BaseDictFiles.FLYPY_DICT

    private fun pruneShapeSources(context: Context) {
        val active = shapeTable(context)
        shapeDir(context).listFiles()?.filter { it != active && it.isFile }?.forEach { it.delete() }
    }

    fun shapeTable(context: Context): File {
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val sha = prefs.getString(KEY_FLYPY_SHA, null)
        val name = if (prefs.contains(KEY_FLYPY_RIME_SHA)) shapeName(sha) else BaseDictFiles.FLYPY_DICT
        return File(shapeDir(context), name)
    }

    /** Only Rime products matching the selected source may enter maintenance or a session. */
    fun isFlypyInstalled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val sha = prefs.getString(KEY_FLYPY_SHA, null)
        return prefs.getString(KEY_FLYPY_MODE, null) == "custom" &&
            prefs.getString(KEY_FLYPY_RIME_SHA, sha) == sha &&
            File(context.filesDir, "rime-user/build/${BaseDictFiles.FLYPY_TABLE}").isFile &&
            File(context.filesDir, "rime-user/build/flypy.prism.bin").isFile
    }

    fun revertAsync(context: Context, pushEvent: (JSONObject) -> Unit, onFinished: () -> Unit) {
        check(building.compareAndSet(false, true)) { "install already running" }
        operationKind = KIND_BASE
        val app = context.applicationContext
        pendingSlotId = "builtin"
        stageSnapshot = "ACTIVATING"
        progressSnapshot = JSONObject().put("percent", 95)
            .put("done", 0).put("total", 0)
        stageStartedAt = SystemClock.elapsedRealtime()
        worker.execute {
            val code = runCatching {
                saveActiveCache(app)
                revert(app)
                null as String?
            }
                .getOrElse { "BASE_DICT_REVERT_FAILED" }
            pendingSlotId = null
            stageSnapshot = null
            progressSnapshot = null
            operationKind = null
            building.set(false)
            if (code == null) {
                app.sendBroadcast(Intent(ACTION_BASE_DICT_CHANGED).setPackage(app.packageName))
            }
            pushEvent(JSONObject().put("type", "dictBaseDone")
                .put("code", code ?: "REVERTED")
                .put("message", messageFor(app, code ?: "REVERTED")))
            onFinished()
        }
    }

    /** 旧版留档懒迁移（#7）：多槽前的导入把源散放在 rime-user-dict 根，
     *  状态在 pref——首次读到时收进 slots/<sha12>/meta.json，之后走正常
     *  槽管理。幂等：槽已存在或无源即 no-op。拷贝整体在 runCatching 内：
     *  迁移跑在 statusJson→state 推送链上，一次 IO 异常若抛出去会把整次
     *  state 推送吞掉（页面不刷新）——失败即 return，下次 state 再迁。 */
    private fun migrateLegacyArchive(context: Context) {
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val sha = prefs.getString(KEY_SOURCE_SHA, null) ?: return
        val slotId = sha.take(12)
        val slot = slotDir(context, slotId)
        if (File(slot, SLOT_META).isFile) return
        val root = File(context.filesDir, "rime-user-dict")
        val files = root.listFiles()?.filter { it.isFile && it.name.endsWith(".dict.yaml") }.orEmpty()
        if (files.isEmpty()) return
        runCatching {
            val staging = java.nio.file.Files.createTempDirectory(root.toPath(), "migrate-").toFile()
            try {
                files.forEach { it.copyTo(File(staging, it.name)) }
                val metadata = JSONObject()
                    .put("sha", sha)
                    .put("name", prefs.getString(KEY_NAME, null) ?: slotId)
                    .put("entries", prefs.getInt(KEY_TAB_LINES, 0))
                    .put("installedAt", prefs.getLong(KEY_INSTALLED_AT, 0L))
                CompiledBase.publish(staging, slot, metadata.toString())
            } finally {
                staging.deleteRecursively()
            }
        }.onFailure { return }
        files.forEach { it.delete() }
        android.util.Log.i("FeelimeBaseDict", "legacy archive migrated to slot $slotId")
    }

    /** #7 槽列表（meta.json 扫描；损坏槽跳过）。 */
    fun slotsJson(context: Context): org.json.JSONArray {
        migrateLegacyArchive(context)
        val arr = org.json.JSONArray()
        slotsRoot(context).listFiles()?.sortedBy { it.name }?.forEach { dir ->
            if (!dir.isDirectory) return@forEach
            val meta = runCatching {
                JSONObject(File(dir, SLOT_META).readText())
            }.getOrNull() ?: return@forEach
            arr.put(JSONObject()
                .put("id", dir.name)
                .putOpt("name", meta.optString("name", dir.name))
                .put("entries", meta.optInt("entries", 0))
                .putOpt("installedAt", meta.optLong("installedAt", 0L)))
        }
        return arr
    }

    /** 激活槽优先复用编译快照；旧槽或配置变化时从留档源编译。 */
    fun activateAsync(
        context: Context,
        slotId: String,
        pushEvent: (JSONObject) -> Unit,
        onFinished: () -> Unit,
    ) {
        check(building.compareAndSet(false, true)) { "install already running" }
        val app = context.applicationContext
        runActivation(app, slotId, pushEvent, onFinished, false)
    }

    private fun runActivation(
        app: Context, slotId: String, pushEvent: (JSONObject) -> Unit,
        onFinished: () -> Unit, returning: Boolean, switchingToFeelime: Boolean = false,
    ) {
        pendingSlotId = slotId
        operationKind = KIND_BASE
        stageSnapshot = "ACTIVATING"
        progressSnapshot = JSONObject().put("percent", 95)
            .put("done", 0).put("total", 0)
        stageStartedAt = SystemClock.elapsedRealtime()
        worker.execute {
            CompileGuardService.start(app)
            val native = switchingToFeelime || (!returning && PinyinBackend.current(app) == "feelime")
            var result = runCatching {
                sweepPending(app)
                if (switchingToFeelime) {
                    progressSnapshot = null
                    pushEvent(status("COMPILING"))
                    // Switching engines must not invalidate a working Rime cache.
                    val slot = slotDir(app, slotId)
                    check(activeSourceDir(app) == slot)
                    val usable = CompiledBase.prepareSwitch(slot) { PinyinBackend.prepareBase(app, slot) }
                    if (!usable) android.os.Handler(app.mainLooper).post {
                        android.widget.Toast.makeText(app, com.feelime.ime.t(app,
                            "当前词库没有可用的拼音词条，Feelime 将使用内置词库。原词库已保留。",
                            "No usable pinyin entries. Feelime will use the built-in dictionary. Your original is preserved."),
                            android.widget.Toast.LENGTH_LONG).show()
                    }
                    PinyinBackend.set(app, "feelime")
                    markRecovery(app, false)
                    return@runCatching InstallResult(null, false)
                }
                if (native) activateNative(app, slotId)
                else {
                    if (returning && !needsBaseIndex(app)) return@runCatching InstallResult(null, true)
                    if (returning && (!slotId.matches(Regex("[0-9a-f]{12}")) || !slotDir(app, slotId).isDirectory)) {
                        // The source was removed outside the installer. The old build
                        // may belong to a different slot and cannot be reused.
                        revert(app)
                        return@runCatching InstallResult(null, true)
                    }
                    if (returning) {
                        app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit()
                            .putBoolean(KEY_PENDING_BASE, true).remove(KEY_COMPILE_KEY).commit()
                    }
                    saveActiveCache(app)
                    activateCached(app, slotId)
                        ?: installBlockingInternal(app, SourceInput.Slot(slotId), null, pushEvent)
                }
            }.getOrElse {
                android.util.Log.w("FeelimeBaseDict", "base operation failed", it)
                if (!native) rollback(app)
                InstallResult("BASE_DICT_INTERNAL", changed = !native)
            }
            stopAnalyzingHeartbeat()
            // Cached products may predate a fuzzy setting changed in Feelime.
            // No Rime session may start while maintenance disables its service.
            if (returning && result.code == null) {
                val mask = missingFuzzyMask(app)
                if (mask != null) {
                    operationKind = "fuzzy"
                    progressSnapshot = null
                    runCatching { pushEvent(status("COMPILING")) }
                    runCatching {
                        check(compileFuzzyVariant(app, mask) == null && fuzzyVariantsIntact(app, mask))
                    }.onFailure {
                        android.util.Log.w("FeelimeBaseDict", "cannot prepare fuzzy m$mask", it)
                        result = InstallResult("BASE_DICT_INCOMPLETE", false)
                    }
                }
            }
            if (returning && result.code == null) {
                if (needsShapeIndex(app)) {
                    val name = app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).getString(KEY_FLYPY_NAME, null)
                    pendingSlotId = null
                    CompileGuardService.stop(app)
                    runFlypy(app, null, name.orEmpty(), pushEvent, onFinished)
                    return@execute
                }
                if (PinyinBackend.current(app) != "rime") PinyinBackend.set(app, "rime")
                markRecovery(app, false)
            }
            stageSnapshot = null
            progressSnapshot = null
            operationKind = null
            pendingSlotId = null
            building.set(false)
            val code = result.code
            try {
                if (result.changed) {
                    app.sendBroadcast(Intent(ACTION_BASE_DICT_CHANGED).setPackage(app.packageName)
                        .putExtra(EXTRA_SOURCE_ONLY, native))
                }
                pushEvent(
                    JSONObject()
                        .put("type", if (code == null) "dictBaseDone" else "dictBaseError")
                        .put("code", code ?: "OK")
                        .put("message", if (code == null) swappedMessage(app)
                            else messageFor(app, code)),
                )
                onFinished()
            } finally {
                CompileGuardService.stop(app)
            }
            compensatePendingFuzzy(app)
            if (result.code == null) {
                if (returning) resumeRimeMaintenance(app) else ensureFuzzyVariantIfNeeded(app)
            }
        }
    }

    // 更新编译算法时递增版本；引擎数据、编译模板和 native 二进制变化自动失效。
    @Volatile private var cachedCompileKey: String? = null
    private fun cacheKey(context: Context): String {
        cachedCompileKey?.let { return it }
        val digest = MessageDigest.getInstance("SHA-256")
        // v2：import_tables 改按「有权重的表在前」排序（修 41448 顶掉
        // 8105 词频）。不递增的话老槽的 compile_key 仍命中，activateCached
        // 直接还原那份错序的旧快照——已装过词库的用户（正是受影响人群）
        // 永远拿不到修复。**凡是改变编译产物语义的改动都要在这里 +1。**
        digest.update("base-cache-v2".toByteArray())
        listOf("engine-data/MANIFEST.json", BaseDictFiles.ASSETS_DEFAULT,
            BaseDictFiles.ASSETS_SYMBOLS).forEach { asset ->
            context.assets.open(asset).use { digest.update(it.readBytes()) }
        }
        val native = File(context.applicationInfo.nativeLibraryDir, "libfeelime_smoke.so")
        // extractNativeLibs=false 的 APK 从 zip 直接装载 native。
        if (native.isFile) digest.update(BaseDictCache.sha(native).toByteArray())
        else java.util.zip.ZipFile(context.applicationInfo.sourceDir).use { apk ->
            apk.entries().asSequence().filter { it.name.endsWith("/libfeelime_smoke.so") }
                .sortedBy { it.name }.forEach { entry ->
                    apk.getInputStream(entry).use { input ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            digest.update(buffer, 0, n)
                        }
                    }
                }
        }
        return joinHex(digest.digest()).also { cachedCompileKey = it }
    }

    private val CACHE_STATE_KEYS = listOf(KEY_NAME, KEY_SOURCE_SHA, KEY_INSTALLED_AT,
        KEY_NON_PINYIN_RATIO, KEY_TONED, KEY_TAB_LINES, KEY_T9_SKIPPED)

    private fun saveActiveCache(context: Context) {
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_MODE, "builtin") != "custom" ||
            prefs.getBoolean(KEY_INSTALLING, false) ||
            prefs.getInt(KEY_FUZZY_COMPILING_MASK, 0) != 0) return
        val dir = activeSourceDir(context) ?: return
        val key = prefs.getString(KEY_COMPILE_KEY, null) ?: return
        if (key != cacheKey(context)) return
        val cache = File(dir, "compiled")
        if (!prefs.getBoolean(KEY_CACHE_DIRTY, true) &&
            File(cache, "cache.properties").isFile) return
        // 缓存写失败不影响当前可用词库，下次选择仍可从源编译。
        runCatching {
            BaseDictCache.save(cache, File(context.filesDir, "rime-user/build"),
                cacheKey(context), CACHE_STATE_KEYS.associateWith { prefs.all[it].toString() })
            prefs.edit().putBoolean(KEY_CACHE_DIRTY, false).apply()
        }.onFailure { android.util.Log.w("FeelimeBaseDict", "cache save: ${it.message}") }
    }

    private fun activateCached(context: Context, slotId: String): InstallResult? {
        val cache = File(slotDir(context, slotId), "compiled")
        if (!cache.isDirectory) return null
        EngineDataStore.ensureSync(context)
        val key = cacheKey(context)
        if (BaseDictCache.read(cache, key) == null) return null
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        RimeTextEngine.ensureGlobalInit(context)
        prefs.edit().putBoolean(KEY_INSTALLING, true)
            .putString(KEY_INSTALLING_KIND, KIND_BASE)
            .putInt(KEY_INSTALLING_PID, android.os.Process.myPid()).commit()
        val state = BaseDictCache.restore(cache, File(context.filesDir, "rime-user/build"), key)
            ?: error("cache changed during activation")
        fun value(k: String) = state.getProperty("state.$k")
        prefs.edit().remove(KEY_PENDING_BASE).putString(KEY_MODE, "custom").putString(KEY_COMPILE_KEY, key)
            .putBoolean(KEY_CACHE_DIRTY, false)
            .putString(KEY_NAME, value(KEY_NAME)).putString(KEY_SOURCE_SHA, value(KEY_SOURCE_SHA))
            .putLong(KEY_INSTALLED_AT, value(KEY_INSTALLED_AT).toLong())
            .putFloat(KEY_NON_PINYIN_RATIO, value(KEY_NON_PINYIN_RATIO).toFloat())
            .putBoolean(KEY_TONED, value(KEY_TONED).toBoolean())
            .putInt(KEY_TAB_LINES, value(KEY_TAB_LINES).toInt())
            .putBoolean(KEY_T9_SKIPPED, value(KEY_T9_SKIPPED).toBoolean())
            .remove(KEY_FUZZY_COMPILING_MASK).remove(KEY_FUZZY_PENDING_MASK)
            .putBoolean(KEY_INSTALLING, false).commit()
        return InstallResult(null, changed = true)
    }

    /** #7 删除槽（快操作，桥线程直跑）。激活槽被删 → 先回内置（广播
     *  由调用方 revertAsync 链发出）。返回 false = 槽不存在。 */
    fun deleteSlot(
        context: Context,
        slotId: String,
        pushEvent: (JSONObject) -> Unit,
        onFinished: () -> Unit,
    ) {
        val dir = slotDir(context, slotId)
        if (!dir.isDirectory) {
            pushEvent(JSONObject().put("type", "dictBaseError")
                .put("code", "BASE_DICT_SLOT_NOT_FOUND"))
            onFinished()
            return
        }
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val active = prefs.getString(KEY_SOURCE_SHA, "")?.take(12) == slotId
        if (!active) {
            dir.deleteRecursively()
            pushEvent(JSONObject().put("type", "dictBaseDone")
                .put("code", "SLOT_DELETED")
                .put("message", messageFor(context, "SLOT_DELETED")))
            onFinished()
            return
        }
        // 激活槽：回内置，收尾再删槽。
        revertAsync(context.applicationContext, pushEvent) {
            dir.deleteRecursively()
            onFinished()
        }
    }

    /** 设置页 state 的 baseDict 段（含编译中快照，供页面重开恢复提示）。 */
    fun statusJson(context: Context): JSONObject {
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val mode = prefs.getString(KEY_MODE, "builtin") ?: "builtin"
        val native = PinyinBackend.current(context) == "feelime"
        val built = if (native) activeSourceDir(context) != null
            else !prefs.getBoolean(KEY_PENDING_BASE, false) &&
                File(context.filesDir, "rime-user/build/luna_pinyin.table.bin").isFile
        val ratio = prefs.getFloat(KEY_NON_PINYIN_RATIO, -1f)
        val json = JSONObject()
            .put("mode", if (mode == "custom" && built) "custom" else "builtin")
            .put("building", isBuilding())
            .putOpt("operation", operationKind)
            .putOpt("name", prefs.getString(KEY_NAME, null) ?: JSONObject.NULL)
            .putOpt("installedAt", prefs.getLong(KEY_INSTALLED_AT, 0L))
            // #37：形码/音形特征（可切码占比低于阈值）持续提示，直到换回
            // 内置或导入拼音系码表。
            .putOpt("nonPinyin", nonPinyinHint(mode, built, ratio) ?: JSONObject.NULL)
            // #35：带调码表（疑似完整版）持续提示，直到换 Lite/内置。
            .put("toned", tonedHint(mode, built, prefs.getBoolean(KEY_TONED, false)))
            // T9 跳过提示（E）：词条量/内存门跳编九宫格，直到换库消失。
            .put("t9Skipped", !native && mode == "custom" && built &&
                prefs.getBoolean(KEY_T9_SKIPPED, false) &&
                !File(context.filesDir, "rime-user/build/luna_pinyin_t9.prism.bin").isFile)
        val stage = stageSnapshot
        if (isBuilding() && stage != null) {
            json.put("stage", stage)
                .put("elapsedMs", SystemClock.elapsedRealtime() - stageStartedAt)
                .putOpt("progress", progressSnapshot ?: JSONObject.NULL)
        }
        // 切换目标随 building 下发：页面重开时「当前生效 X，正在切换到
        // Y」仍可恢复（null = SAF 导入等无槽目标）。
        if (isBuilding()) json.putOpt("targetSlot", pendingSlotId ?: JSONObject.NULL)
        // #20：音形码表独立状态段。
        // #7 多槽：已导入槽列表 + 当前激活槽 id（builtin = 空）。
        json.put("slots", slotsJson(context))
        json.putOpt("activeSlot", if (json.optString("mode") == "custom") {
            (prefs.getString(KEY_SOURCE_SHA, null) ?: JSONObject.NULL).let {
                if (it is String && it.length >= 12) it.take(12) else JSONObject.NULL
            }
        } else JSONObject.NULL)
        val flypyBuilt = if (PinyinBackend.current(context) == "feelime") shapeTable(context).isFile
            else isFlypyInstalled(context)
        json.put("flypy", JSONObject()
            .put("installed", prefs.getString(KEY_FLYPY_MODE, null) == "custom" && flypyBuilt)
            .putOpt("name", prefs.getString(KEY_FLYPY_NAME, null) ?: JSONObject.NULL)
            .putOpt("installedAt", prefs.getLong(KEY_FLYPY_AT, 0L)))
        return json
    }

    /** 引擎初始化前的事务恢复（FeelimeService/SetupActivity onCreate 调）：
     *  上次编译被进程中断（installing 标记残留）→ 全量回滚，运行时只能
     *  见到完整的旧库或新库（codex review P1-5；真机第 5 轮 G 段证明
     *  两条入口都要挂——只挂 service 时 force-stop 后开设置页看到
     *  误导性的「自定义」态）。幂等：无标记即 no-op。 */
    fun sweepPending(context: Context) {
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        if (isBuilding() && (prefs.getInt(KEY_INSTALLING_PID, -1) == android.os.Process.myPid() ||
                operationKind == "fuzzy")) return
        // 补编中断的事务位（codex 三轮 P1-2）：不占 KEY_INSTALLING，单独
        // 清扫——半截 prism 删掉，让下次 ensure 判定缺失并重编。
        val staleCompiling = prefs.getInt(KEY_FUZZY_COMPILING_MASK, 0)
        if (staleCompiling != 0) {
            val variant = BaseDictFiles.fuzzyVariant(staleCompiling)
            android.util.Log.w("FeelimeBaseDict", "sweeping interrupted fuzzy m$staleCompiling")
            runCatching {
                if (variant != null) {
                    File(context.filesDir, "rime-user/build/$variant.prism.bin").delete()
                }
                BaseDictFiles.t9FuzzyVariant(staleCompiling)?.let {
                    File(context.filesDir, "rime-user/build/$it.prism.bin").delete()
                }
                // 编译现场的 user 根残留（源/umbrella/default/变体 schema）
                // 一并清——finallyCleanup 没机会跑。
                val user = File(context.filesDir, "rime-user")
                File(user, BaseDictFiles.SOURCE_DIR).deleteRecursively()
                File(user, BaseDictFiles.UMBRELLA_FILE).delete()
                File(user, BaseDictFiles.DEFAULT_FILE).delete()
                File(File(user, "build"), BaseDictFiles.DEFAULT_FILE).delete()
                (BaseDictFiles.MASK_MIN..BaseDictFiles.MASK_MAX).forEach { m ->
                    File(user, "${FuzzyPinyin.SCHEMA_ID}_m$m.schema.yaml").delete()
                    File(user, "${FuzzyPinyin.T9_SCHEMA_ID}_m$m.schema.yaml").delete()
                }
            }
            prefs.edit().remove(KEY_FUZZY_COMPILING_MASK).apply()
        }
        if (!prefs.getBoolean(KEY_INSTALLING, false)) return
        // codex P1-2：本进程 worker 正在编译（编译期间重开设置页）时，
        // installing 标记是「活的」不是残留——此刻回滚会删掉正在写的
        // 编译现场。冷启动残留的 pid 必然不同（或同 pid 但进程重启过、
        // worker 不在跑——building=false 时仍走回滚，覆盖同 pid 重启的
        // 理论窗口）。
        if (prefs.getInt(KEY_INSTALLING_PID, -1) == android.os.Process.myPid() &&
            isBuilding()
        ) return
        val kind = prefs.getString(KEY_INSTALLING_KIND, KIND_BASE) ?: KIND_BASE
        android.util.Log.w("FeelimeBaseDict", "sweeping interrupted $kind install")
        // #20：按 kind 分派回滚目标——音形导入中断只回滚音形现场，
        // 不动已换装的基底词库（反之亦然）。
        runCatching {
            if (kind == KIND_FLYPY) rollbackFlypy(context) else rollback(context)
        }.onFailure { android.util.Log.w("FeelimeBaseDict", "sweep: ${it.message}") }
        // 回滚后若 IME 服务活着（SetupActivity 入口时可能），发广播让其
        // 立即重载回内置；service 启动早期 receiver 未注册，广播无人收
        // 也无害（后续 init 自然落到 shared）。
        context.sendBroadcast(Intent(ACTION_BASE_DICT_CHANGED).setPackage(context.packageName))
    }

    // ---- blocking core (worker thread) ------------------------------------

    /** code=null 即成功；changed 表示磁盘词库态有变（含失败回滚），调用方
     *  据此在 building 清零后补换装广播。 */
    private class InstallResult(val code: String?, val changed: Boolean)

    // Keep the source and verified FPY together. No Rime staging files or
    // transaction flags are changed until the user actually requests Rime.
    private fun installNative(
        app: Context, uri: Uri, name: String, pushEvent: (JSONObject) -> Unit,
    ): InstallResult {
        sweepPending(app)
        val temp = File(app.filesDir, "feelime-base-staging")
        temp.deleteRecursively()
        check(temp.mkdir())
        try {
            pushEvent(status("COPYING"))
            val outcome = stageSource(app, uri, temp, pushEvent)
            val staged = outcome.staged ?: return InstallResult(outcome.errorCode ?: "BASE_DICT_READ_FAILED", false)
            pushEvent(status("ANALYZING"))
            startProgressHeartbeat(pushEvent)
            val stats = analyzeSource(staged.rawFiles)
            if (stats.tabLines == 0) return InstallResult("BASE_DICT_EMPTY", false)
            val syllables = syllableSet(app)
            val ratio = if (syllables.isEmpty()) -1f else pinyinRatioOverFiles(stats, syllables)
            pushEvent(status("COMPILING"))
            runCatching {
                val table = app.assets.open("engine-data/rime/luna_pinyin.prism.txt").use { it.readBytes() }
                CompiledBase.stage(temp, table)
            }.onFailure { return InstallResult("BASE_DICT_INCOMPLETE", false) }
            val dir = slotDir(app, staged.sha.take(12))
            val time = runCatching { JSONObject(File(dir, SLOT_META).readText()).getLong("installedAt") }
                .getOrDefault(System.currentTimeMillis())
            val meta = JSONObject().put("name", name).put("sha", staged.sha).put("installedAt", time)
                .put("entries", stats.tabLines).put("ratio", ratio).put("toned", stats.toneRatio > TONE_RATIO_THRESHOLD)
            CompiledBase.publish(temp, dir, meta.toString())
            return selectNativeSlot(app, meta)
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun activateNative(app: Context, slotId: String): InstallResult {
        val dir = slotDir(app, slotId)
        val meta = JSONObject(File(dir, SLOT_META).readText())
        check(meta.getString("sha").take(12) == slotId)
        runCatching { PinyinBackend.prepareBase(app, dir) }
            .onFailure { return InstallResult("BASE_DICT_INCOMPLETE", false) }
        if (!meta.has("ratio")) {
            val stats = analyzeSource(dir.listFiles().orEmpty().filter { it.name.endsWith(".dict.yaml") })
            val syllables = syllableSet(app)
            meta.put("ratio", if (syllables.isEmpty()) -1f else pinyinRatioOverFiles(stats, syllables))
                .put("toned", stats.toneRatio > TONE_RATIO_THRESHOLD)
        }
        return selectNativeSlot(app, meta)
    }

    private fun selectNativeSlot(app: Context, meta: JSONObject): InstallResult {
        saveActiveCache(app)
        app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_MODE, "custom").putString(KEY_SOURCE_SHA, meta.getString("sha"))
            .putString(KEY_NAME, meta.getString("name")).putLong(KEY_INSTALLED_AT, meta.getLong("installedAt"))
            .putInt(KEY_TAB_LINES, meta.getInt("entries")).putBoolean(KEY_TONED, meta.getBoolean("toned"))
            .putFloat(KEY_NON_PINYIN_RATIO, meta.getDouble("ratio").toFloat())
            .putBoolean(KEY_PENDING_BASE, true).remove(KEY_COMPILE_KEY).remove(KEY_CACHE_DIRTY)
            .remove(KEY_FUZZY_PENDING_MASK).remove(KEY_T9_SKIPPED).commit()
        return InstallResult(null, true)
    }

    /** #7 从已导入槽重新激活：源来自本地槽目录（免 SAF），编译/提交
     *  与新导入同链。 */
    private fun installBlockingInternal(
        context: Context,
        source: SourceInput,
        displayNameOverride: String?,
        pushEvent: (JSONObject) -> Unit,
    ): InstallResult {
        // P2-7: maintenance 走同一个 librime 实例——编译入口自己保证
        // 引擎已 init（进程重启后直接进设置页的场景）。init 前先扫一遍
        // 中断残留（正常入口是 FeelimeService.onCreate，这里兜「只开过
        // 设置页、IME 服务从未创建」的路径）。
        sweepPending(context)
        // 装新 APK 后直接进设置页（IME service 未起）时部署从未跑过
        // （ensureAsync 只挂在 service onCreate）——先同步部署再 init。
        EngineDataStore.ensureSync(context)
        runCatching { RimeTextEngine.ensureGlobalInit(context) }
            .onFailure { return InstallResult("BASE_DICT_ENGINE_NOT_READY", changed = false) }

        saveActiveCache(context)

        // 事务开始（P1-5）：从此刻起任何中断都会被 sweepPending 回滚。
        context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_INSTALLING, true)
            .putString(KEY_INSTALLING_KIND, KIND_BASE)
            .putInt(KEY_INSTALLING_PID, android.os.Process.myPid())
            .apply()

        pushEvent(status("COPYING"))
        val user = File(context.filesDir, "rime-user").apply { mkdirs() }
        val sourceDir = File(user, BaseDictFiles.SOURCE_DIR).apply {
            deleteRecursively(); mkdirs()
        }
        // #35：单文件或 zip 多表（万象 Lite 包）统一解包到 sourceDir。
        // 失败/超限时半截文件不残留（P2-9）：整目录清掉再报错。
        // #7：槽激活时源直接从槽目录平移（displayName 取 meta）。
        var displayName = displayNameOverride
        val outcome: StageOutcome
        if (source is SourceInput.Slot) {
            val slotDir = slotDir(context, source.slotId)
            val meta = runCatching {
                JSONObject(File(slotDir, SLOT_META).readText())
            }.getOrNull()
            slotDir.listFiles()?.filter { it.isFile && it.name.endsWith(".dict.yaml") }?.forEach {
                it.copyTo(File(sourceDir, it.name), overwrite = true)
            }
            if (displayName == null) displayName = meta?.optString("name") ?: source.slotId
            val files = sourceDir.listFiles()?.filter { it.isFile }.orEmpty()
            // meta 缺 sha 键时 optString 返回 ""（非 null），elvis 不触发
            // ——会把 KEY_SOURCE_SHA 写成空串、activeSlot 变 NULL（评审
            // P3）。blank 守卫后回落槽 id（目录名即 sha12）。
            val sha = meta?.optString("sha")?.takeIf { it.isNotBlank() } ?: source.slotId
            outcome = StageOutcome(Staged(sha, files))
        } else {
            outcome = stageSource(context, (source as SourceInput.Uri).uri, sourceDir, pushEvent)
        }
        val staged = outcome.staged
        if (staged == null) {
            sourceDir.deleteRecursively()
            clearInstalling(context)
            return InstallResult(outcome.errorCode ?: "BASE_DICT_READ_FAILED", changed = false)
        }
        // #95 进度：读满 → 抽样/staging 写/引擎 reload 之间有 ~17s 无事件
        // 空窗（ace 实测 209 万词条：analyze 11s + staging 写 6s），文案
        // 会卡在「读取 14%」——ANALYZING 心跳 2s 一推保住「在动」的感
        // 知。codex P1：循环条件不得依赖 stageSnapshot、心跳体不得调
        // status()（内部写回 stage，与收尾清空竞态会把阶段写回、心跳
        // 永生）——改独立 flag + 纯 JSON 构造；先睡后推+双检压掉迟到
        // 事件，stopAnalyzingHeartbeat 在收尾/进 COMPILING 两处 join。
        stageSnapshot = "ANALYZING"
        startProgressHeartbeat(pushEvent)
        val stats = analyzeSource(staged.files)
        if (staged.files.isEmpty() || stats.tabLines <= 0) {
            sourceDir.deleteRecursively()
            clearInstalling(context)
            return InstallResult("BASE_DICT_EMPTY", changed = false)
        }
        val sha = staged.sha
        val toned = stats.toneRatio > TONE_RATIO_THRESHOLD
        // #37 码表域检测：编译照常（导入域只承诺 yaml 可解析可编译），
        // 抽样提示「较多编码不是拼音音节组合」（启发式，非兼容性判定，
        // codex R1 实测换装重编 prism 后形码串也可命中）。多表包按行数
        // 加权（每表分摊采样额度）。音节表加载失败/检测异常 → 不落盘
        // 不提示，绝不阻断导入。
        val syllables = syllableSet(context)
        val nonPinyinRatio: Float? =
            if (syllables.isEmpty()) null
            else runCatching { pinyinRatioOverFiles(stats, syllables) }.getOrNull()
        android.util.Log.i("FeelimeBaseDict",
            "code-domain probe: segmentable=${nonPinyinRatio ?: "n/a"} " +
                "toneRatio=${"%.4f".format(stats.toneRatio)} tables=${staged.files.size}")

        // 内存预检（整体 review F）：主表构建峰值实测 ~450B/词条（万象
        // 2.7M→1.2GB），按 600B/词条留余量估总峰值（table+主 prism 同场）。
        // 可用内存兜不住直接报错——跑下去也是中途被系统杀（ace 实录：
        // Athena SIGKILL 后全量回滚，用户白等十分钟）。
        val availBytes = availMemory(context)
        val estBytes = stats.tabLines * BASE_BUILD_BYTES_PER_ENTRY
        if (availBytes in 1 until estBytes) {
            android.util.Log.w("FeelimeBaseDict",
                "memory preflight: avail=${availBytes / 1_000_000}MB " +
                    "est=${estBytes / 1_000_000}MB entries=${stats.tabLines}")
            sourceDir.deleteRecursively()
            clearInstalling(context)
            return InstallResult("BASE_DICT_MEMORY_LOW", changed = false)
        }

        // 编译现场：umbrella + 31 变体 schema + default.yaml，双落位
        // （librime resolver 语义，真机首验 2 秒空转定罪）：
        // - user 根 = 源形态：source resolver（user→shared）从这里读
        //   schema 源、umbrella 词典源；
        // - staging（user/build）= deployed 形态：WorkspaceUpdate 读
        //   default.yaml 的 schema_list、SchemaUpdate 读 compiled schema
        //   都走 deployed resolver（staging→prebuilt），user 根的 yaml
        //   它们看不见——不落 staging 就是「schema list not defined」
        //   整体失败 / 变体「not requiring a dictionary」静默跳过，零产物。
        // staging 的变体副本随后被 DictCompiler 的 compiled schema 输出
        // 覆盖；luna/双拼/T9 的 compiled schema 由 prebuilt（shared）兜底。
        val template = engineTemplate(context) ?: run {
            rollback(context); return InstallResult("BASE_DICT_ENGINE_NOT_READY", changed = true)
        }
        // 完整 default.yaml / symbols.yaml 模板（frost 原版，assets/rime-compile）：
        // schema 编译链 include default:menu/key_binder/… 与 symbols:punctuator。
        // #35 延迟编译：核心 6 项 + 当前模糊音 1 变体（见 baseCompileSchemas）；
        // #20 联动：音形码表已导入时 flypy 同场在列。
        val flypyInstalled = isFlypyInstalled(context)
        // #95：T9 词条门移除（prism 输入是去重音节表，与词条数无关；
        // 当年爆炸是英文编码混进 syllabary 被保护级联展开——schema 侧
        // erase 过滤已根治，host 实测 192 万词条 T9 段增量≈0）。
        val compileSchemas = BaseDictFiles.baseCompileSchemas(
            FuzzyPinyin.mask(context), flypyInstalled,
        )

        // #35 双拼/T9 纯拼音子伞表（「ing欧」定罪）：按表采样切分比例，
        // 拼音码表照旧进全量伞表（全拼英文混输特性保留），字母码表
        // （en/abbrev 类）只进全量伞。全部表都是拼音码时不分表（单文件
        // #23 导入零变化）；切不出来（全字母）也退回全量（行为同旧）。
        // #98 无码表（columns 无 code，靠 encoder 注音）没有自身编码
        // 样本可判——跟随「存在拼音供码表」进子伞（encoder 跨表学习，
        // 没有拼音供码表时无码词必然整体 Encode failure，进子伞无意义，
        // codex P2-3：也不能让形码字表+无码词表的组合误判拼音域）。
        val dpTables: List<String> = if (syllables.isEmpty() || nonPinyinRatio == null) {
            emptyList()
        } else {
            val codedEligible = staged.files.filter { f ->
                dictCodeColumn(f) != -1
            }.filter { f ->
                val lines = stats.perFile.firstOrNull { it.first == f }?.second ?: 0
                lines <= 0 || runCatching {
                    pinyinCodeRatio(f, syllables, NON_PINYIN_SAMPLE / 4, lines) >= 0.5f
                }.getOrDefault(true)
            }.map { it.name }
            val codeless = staged.files.filter { dictCodeColumn(it) == -1 }.map { it.name }
            val eligible =
                if (codedEligible.isEmpty()) emptyList()
                else codedEligible + codeless
            eligible.also {
                if (it.size == staged.files.size || it.isEmpty()) {
                    android.util.Log.i("FeelimeBaseDict",
                        "dp umbrella: no split (${it.size}/${staged.files.size} pinyin tables)")
                }
            }
        }
        val splitDp = dpTables.isNotEmpty() && dpTables.size < staged.files.size
        val assets = context.assets
        val defaultYaml = runCatching {
            BaseDictFiles.defaultYaml(
                assets.open(BaseDictFiles.ASSETS_DEFAULT).bufferedReader().readText(),
                compileSchemas,
            )
        }.getOrNull() ?: run {
            rollback(context); return InstallResult("BASE_DICT_INTERNAL", changed = true)
        }
        val symbolsYaml = runCatching {
            assets.open(BaseDictFiles.ASSETS_SYMBOLS).bufferedReader().readText()
        }.getOrNull() ?: run {
            rollback(context); return InstallResult("BASE_DICT_INTERNAL", changed = true)
        }
        runCatching {
            val staging = File(user, "build").apply { mkdirs() }
            File(user, BaseDictFiles.UMBRELLA_FILE).writeText(
                BaseDictFiles.umbrellaYaml(sha.take(12), staged.files.map { it.name }, stats.tabLines),
            )
            if (splitDp) {
                // 子伞表（user 根源形态）+ 双拼/T9 schema 的 dictionary 改写
                //（shared 原版引用 luna_pinyin；user/staging 双落位影随）。
                File(user, BaseDictFiles.DP_UMBRELLA_FILE).writeText(
                    BaseDictFiles.umbrellaYaml(sha.take(12), dpTables, stats.tabLines,
                        BaseDictFiles.DP_DICTIONARY),
                )
                BaseDictFiles.KEYMAPPED_SCHEMAS.forEach { schema ->
                    val src = EngineDataStore.readyFile(context, "rime/$schema.schema.yaml")
                    if (src != null) {
                        val rewritten = BaseDictFiles.rewriteDictionary(
                            src.readText(), BaseDictFiles.DP_DICTIONARY,
                        )
                        File(user, "$schema.schema.yaml").writeText(rewritten)
                        File(staging, "$schema.schema.yaml").writeText(rewritten)
                    }
                }
            }
            (BaseDictFiles.MASK_MIN..BaseDictFiles.MASK_MAX).forEach { mask ->
                val variant = BaseDictFiles.variantSchema(template, mask)
                File(user, "${FuzzyPinyin.SCHEMA_ID}_m$mask.schema.yaml").writeText(variant)
                File(staging, "${FuzzyPinyin.SCHEMA_ID}_m$mask.schema.yaml").writeText(variant)
            }
            // issue #73：T9 变体 schema 同批双落位（codex 实锤：只写全拼
            // 时 compileSchemas 里的 T9 变体在 staging 无源，requiredProducts
            // 校验缺产物 → 首次导入整体回滚）。#95：T9 词条门移除后
            // 恒随清单在场（模板缺失时仍跳过）。
            run {
                t9Template(context)?.let { t9Tpl ->
                    (BaseDictFiles.MASK_MIN..BaseDictFiles.MASK_MAX).forEach { mask ->
                        val variant = BaseDictFiles.t9FuzzyVariant(mask) ?: return@forEach
                        val text = BaseDictFiles.t9VariantSchema(t9Tpl, mask)
                        File(user, "$variant.schema.yaml").writeText(text)
                        File(staging, "$variant.schema.yaml").writeText(text)
                    }
                }
            }
            // default 双落位：user 根 = ConfigBuilder 的源（include 解析），
            // staging = SchemaListUpdate 的 deployed 直读。
            File(user, BaseDictFiles.DEFAULT_FILE).writeText(defaultYaml)
            File(staging, BaseDictFiles.DEFAULT_FILE).writeText(defaultYaml)
            // symbols 只需 user 根（编译链的源解析）。
            File(user, BaseDictFiles.SYMBOLS_FILE).writeText(symbolsYaml)
            // codex 二轮 P1-B：清掉不在本次清单里的旧变体 prism——上一
            // 基底编的 prism 配本次新 table 会出错位候选（同名文件 ≠
            // 同源产物）。当前组合的变体在清单内（full_check=true 重编），
            // 其余删掉后由 ensureFuzzyVariantIfNeeded 按需补编。
            // T9 同理：本次跳过（词条超限）时清上一基底的 t9 prism，
            // isModeReady 据此把 T9 模式判为不可用。
            staging.listFiles()?.forEach { f ->
                val stem = f.name.removeSuffix(".prism.bin")
                val managed = stem.startsWith("${FuzzyPinyin.SCHEMA_ID}_m") ||
                    stem.startsWith("${FuzzyPinyin.T9_SCHEMA_ID}_m") ||
                    stem == "luna_pinyin_t9"
                if (f.name.endsWith(".prism.bin") && managed &&
                    stem !in compileSchemas
                ) f.delete()
            }
            if (!splitDp) {
                // 上一基底分过表而本次不分（词库全拼音）：子伞产物与 schema
                // 影随副本全部失效——prism 引用的字典已不存在。
                staging.listFiles()?.forEach { f ->
                    if (f.name == BaseDictFiles.DP_TABLE ||
                        f.name.removeSuffix(".prism.bin") in BaseDictFiles.KEYMAPPED_SCHEMAS
                    ) f.delete()
                }
            }
        }.onFailure {
            rollback(context); return InstallResult("BASE_DICT_INTERNAL", changed = true)
        }

        // maintenance 前整引擎重载（finalize+init，真机第二轮钉死）：
        // librime 的 config 组件按资源 id 缓存弱引用 ConfigData
        // （config_component.cc GetConfigData），运行中的引擎持有
        // "default" 与各 schema 的旧配置引用（当时 build/ 为空），
        // 不重载的话 WorkspaceUpdate 读 schema_list 命中缓存零 IO、
        // SchemaUpdate 的 compiled schema 同理——读回的全是旧世界，
        // 编译要么整体失败要么拿旧配置编出错位 prism。重载后组件表
        // 重建、缓存清空，部署器以 staging 现场真读盘。代价与
        // maintenance 语义一致：编译期间中文输入暂不可用。
        runCatching { RimeTextEngine.reloadGlobal(context, forMaintenance = true) }
            .onFailure {
                rollback(context)
                return InstallResult("BASE_DICT_ENGINE_NOT_READY", changed = true)
            }

        // maintenance：full_check=true（staging 里已有同名产物时也要重编）。
        // 期间 librime 服务 disabled——中文输入暂不可用（上游语义）。
        if (!NativeSmoke.rimeStartMaintenance(true)) {
            NativeSmoke.rimeJoinMaintenance()
            if (!NativeSmoke.rimeStartMaintenance(true)) {
                rollback(context)
                return InstallResult("BASE_DICT_MAINTENANCE_START_FAILED", changed = true)
            }
        }
        // 产物基线在 maintenance 启动前取（codex P2：启动后到 poll 首轮
        // 间隔内落盘的产物会永久漏计）；心跳停 + 首推带总口径 elapsedMs
        //（防「已用时 0 秒」闪回）。
        val compileStartWall = System.currentTimeMillis()
        stopAnalyzingHeartbeat()
        pushEvent(status("COMPILING").put(
            "elapsedMs", SystemClock.elapsedRealtime() - stageStartedAt))
        // 产物清单提前算（校验与进度观察共用一份口径）。
        val build = File(user, "build")
        val required = requiredProducts(compileSchemas) +
            listOfNotNull(BaseDictFiles.DP_TABLE.takeIf { splitDp })
        val timeout = pollMaintenance(pushEvent, stagingDir = build,
            expected = required, baselineWall = compileStartWall)
        // join 必须等到部署线程真正收尾才能动产物（线程还在写文件时
        // 回滚会撕裂）。超时不自动判负（#35 万象实测：2.7M 词条慢机
        // 超 45min 也该等它编完），成败由产物完整性判定。
        NativeSmoke.rimeJoinMaintenance()

        // 产物校验（按本次编译清单推导；#35 延迟编译后只验进过清单的）。
        val missing = required.filterNot { File(build, it).isFile }
        if (missing.isNotEmpty()) {
            android.util.Log.w("FeelimeBaseDict", "missing products: $missing")
            rollback(context)
            return InstallResult(
                if (timeout) "BASE_DICT_TIMEOUT" else "BASE_DICT_INCOMPLETE",
                changed = true,
            )
        }

        // 清理编译期源 + 留档用户源 + 提交状态。换装广播由 installAsync 在
        // building 清零后统一发。
        cleanupCompileSources(user, keepSource = true, context = context,
            slot = Triple(sha, displayName ?: "", stats.tabLines))
        context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_INSTALLING, false)
            // P1-B 收尾：残留的补编事务位/排队位一并作废（半成品要么
            // 被重编要么已删）。
            .remove(KEY_FUZZY_COMPILING_MASK).remove(KEY_FUZZY_PENDING_MASK)
            .putString(KEY_MODE, "custom")
            .putString(KEY_NAME, displayName)
            .putString(KEY_SOURCE_SHA, sha)
            .remove(KEY_PENDING_BASE).putString(KEY_COMPILE_KEY, cacheKey(context))
            .putBoolean(KEY_CACHE_DIRTY, true)
            .putLong(KEY_INSTALLED_AT, System.currentTimeMillis())
            .putFloat(KEY_NON_PINYIN_RATIO, nonPinyinRatio ?: -1f)
            .putBoolean(KEY_TONED, toned)
            .putInt(KEY_TAB_LINES, stats.tabLines)
            .putBoolean(KEY_T9_SKIPPED, false)
            .apply()
        saveActiveCache(context)
        return InstallResult(null, changed = true)
    }

    /** Normalize once. Only Rime needs a compiled table and prism. */
    private fun installFlypyBlocking(
        context: Context,
        uri: Uri?,
        displayName: String,
        sourceOnly: Boolean,
        pushEvent: (JSONObject) -> Unit,
    ): InstallResult {
        sweepPending(context)
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        pushEvent(status("COPYING"))
        val sha: String
        val source: File
        if (uri == null) {
            sha = prefs.getString(KEY_FLYPY_SHA, null) ?: return InstallResult("BASE_DICT_READ_FAILED", false)
            source = shapeTable(context)
            if (!source.isFile) return InstallResult("BASE_DICT_READ_FAILED", false)
        } else {
            val parsed = stageFlypySource(context, uri) ?: return InstallResult("BASE_DICT_READ_FAILED", false)
            if (parsed.entries.isEmpty()) return InstallResult("BASE_DICT_EMPTY", false)
            sha = parsed.sha
            val dir = shapeDir(context).apply { mkdirs() }
            source = File(dir, shapeName(sha))
            val temp = File(dir, "source.tmp")
            try {
                temp.writeText(BaseDictFiles.flypyDictYaml(parsed.entries, sha.take(12)))
                check(temp.renameTo(source))
            } finally {
                temp.delete()
            }
        }
        if (sourceOnly) return publishShape(context, source, sha, displayName, false)
        EngineDataStore.ensureSync(context)
        pushEvent(status("COMPILING"))
        val workspace = ShapeCompiler.workspace(context)
        return try {
            ShapeCompiler.compile(context, source)
            val output = File(workspace, "build")
            if (FLYPY_PRODUCTS.any { File(output, it).length() == 0L }) {
                InstallResult("BASE_DICT_INCOMPLETE", false)
            } else {
                activateShape(context, source, sha, displayName, output)
            }
        } finally {
            workspace.deleteRecursively()
        }
    }

    private fun activateShape(
        context: Context, source: File, sha: String, displayName: String, output: File,
    ): InstallResult {
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        // Save the last usable Rime index before marking a transaction.
        // A killed worker can restore this same snapshot more than once.
        val backup = shapeBackup(context)
        check(backup.deleteRecursively() && backup.mkdirs())
        if (isFlypyInstalled(context)) {
            for (name in FLYPY_PRODUCTS) {
                val product = File(context.filesDir, "rime-user/build/$name")
                if (product.isFile) product.copyTo(File(backup, name))
            }
        }
        check(prefs.edit()
            .putBoolean(KEY_INSTALLING, true)
            .putString(KEY_INSTALLING_KIND, KIND_FLYPY)
            .putInt(KEY_INSTALLING_PID, android.os.Process.myPid())
            .commit())

        val live = File(context.filesDir, "rime-user/build").apply { mkdirs() }
        for (name in FLYPY_PRODUCTS) {
            check(File(output, name).renameTo(File(live, name)))
        }
        return publishShape(context, source, sha, displayName, true)
    }

    private fun publishShape(context: Context, source: File, sha: String, name: String, compiled: Boolean): InstallResult {
        // Publish the source and its matching compiler state in one preferences commit.
        // A crash before the commit leaves the old immutable file selected.
        val dir = shapeDir(context)
        val target = File(dir, shapeName(sha))
        if (source != target) {
            val temp = File(dir, "source.tmp")
            source.copyTo(temp, overwrite = true)
            check(temp.renameTo(target))
        }
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        check(prefs.edit()
            .putBoolean(KEY_INSTALLING, false)
            .putString(KEY_FLYPY_MODE, "custom")
            .putString(KEY_FLYPY_NAME, name)
            .putString(KEY_FLYPY_SHA, sha)
            .putString(KEY_FLYPY_RIME_SHA, if (compiled) sha else "")
            .putLong(KEY_FLYPY_AT, System.currentTimeMillis())
            .commit())
        pruneShapeSources(context)
        shapeBackup(context).deleteRecursively()
        return InstallResult(null, changed = true)
    }

    /** SAF 读全量（带容量上限）；超限/失败返回 null。字节流攒齐后一次
     *  解码——分块 String 解码会在多字节字符边界撕裂出 U+FFFD。 */
    private fun readAllCapped(context: Context, uri: Uri, maxBytes: Long): ByteArray? {
        val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            ?: return null
        return runCatching {
            input.use { stream ->
                val buffer = ByteArray(1 shl 16)
                val out = java.io.ByteArrayOutputStream()
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (out.size() + read > maxBytes) return@use null
                    out.write(buffer, 0, read)
                }
                if (out.size() == 0) null else out.toByteArray()
            }
        }.getOrNull()
    }

    /** #20 读源：单文件（rime .dict.yaml 或 词<TAB>码 纯文本）或 zip
     *  整包（rime-flypy 形态：伞 + flypy/ 分表）——分表词条归并进单一
     *  码表，纯伞表跳过，坏码行由 [BaseDictFiles.normalizeFlypyLines]
     *  剔除（分号快符表随之滤掉——音形 alphabet 只有 a-z）。sha 对源
     *  字节计算（zip 即 zip 本身）。null = 读取失败/超限。 */
    private class FlypySource(val sha: String, val entries: List<String>, val dropped: Int)

    private fun stageFlypySource(context: Context, uri: Uri): FlypySource? {
        val bytes = readAllCapped(context, uri, FLYPY_MAX_SOURCE_BYTES) ?: return null
        val sha = joinHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        if (bytes.size < 4 ||
            bytes[0] != 'P'.code.toByte() || bytes[1] != 'K'.code.toByte() ||
            (bytes[2] != 0x03.toByte() && bytes[2] != 0x05.toByte() && bytes[2] != 0x07.toByte())
        ) {
            val (entries, dropped) = BaseDictFiles.normalizeFlypyLines(String(bytes, Charsets.UTF_8))
            return FlypySource(sha, entries, dropped)
        }
        // codex P1-1：解压总量必须与压缩字节同预算——64KB zip 可裹 33MB
        // 词条，readBytes() 一口气进内存就是 OOM。逐条目块读计费，超限
        // 整体拒绝；跳过的条目也计费（nextEntry 的自动 drain 不免费）。
        val buffer = ByteArray(1 shl 16)
        return runCatching {
            val entries = ArrayList<String>()
            var dropped = 0
            var total = 0L
            java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    var keep = false
                    if (!entry.isDirectory && "__MACOSX" !in entry.name) {
                        val base = BaseDictFiles.zipEntryName(entry.name)
                        if (base != null && base.endsWith(".dict.yaml")) keep = true
                    }
                    val out = java.io.ByteArrayOutputStream()
                    while (true) {
                        val read = zip.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > FLYPY_MAX_SOURCE_BYTES) return@runCatching null
                        if (keep) out.write(buffer, 0, read)
                    }
                    if (!keep) continue
                    val content = out.toString("UTF-8")
                    if (BaseDictFiles.isPureUmbrella(content)) continue
                    val (part, d) = BaseDictFiles.normalizeFlypyLines(content)
                    entries.addAll(part)
                    dropped += d
                }
            }
            FlypySource(sha, entries, dropped)
        }.getOrNull()
    }

    private fun shapeBackup(context: Context) = File(context.filesDir, "flypy-previous")

    private fun rollbackFlypy(context: Context) {
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_INSTALLING, false) || prefs.getString(KEY_INSTALLING_KIND, null) != KIND_FLYPY) return
        runCatching {
            clearShapeProducts(context)
            val backup = shapeBackup(context)
            val build = File(context.filesDir, "rime-user/build").apply { mkdirs() }
            for (name in FLYPY_PRODUCTS) {
                val old = File(backup, name)
                if (old.isFile) old.copyTo(File(build, name), overwrite = true)
            }
            check(prefs.edit().remove(KEY_INSTALLING).remove(KEY_INSTALLING_KIND).commit())
            backup.deleteRecursively()
            pruneShapeSources(context)
        }.onFailure { android.util.Log.w("FeelimeBaseDict", "flypy rollback: ${it.message}") }
    }

    /** 轮询 maintenance 状态直到收尾；超时不中断轮询（P2-10：超时后仍等
     *  部署线程自然结束，期间进度事件继续），返回是否已超时。 */
    private fun pollMaintenance(
        pushEvent: (JSONObject) -> Unit,
        timeoutMs: Long = MAINTENANCE_TIMEOUT_MS,
        stagingDir: File? = null,
        expected: List<String> = emptyList(),
        baselineWall: Long = System.currentTimeMillis(),
    ): Boolean {
        val started = SystemClock.elapsedRealtime()
        var lastPush = 0L
        var timedOut = false
        while (NativeSmoke.rimeIsMaintenanceMode()) {
            val now = SystemClock.elapsedRealtime()
            val elapsed = now - started
            if (!timedOut && elapsed > timeoutMs) {
                timedOut = true
                android.util.Log.w("FeelimeBaseDict", "maintenance timed out, draining")
            }
            // 产物步进（librime 无逐 schema 回调）：只认 mtime ≥ 基线的
            // 产物——staging 常有上次导入的同名旧产物，按存在性计数开局
            // 就是 8/8（ace 实录）。信号语义是「产物文件出现/更新」
            // （librime 写文件含预分配阶段，出现≠收尾完成），用作步进
            // 观察足够，ETA 资格见 UI 侧 done 门槛。
            if (stagingDir != null && expected.isNotEmpty()) {
                progressSnapshot = runCatching {
                    compileProgress(
                        expected.filter {
                            val f = File(stagingDir, it)
                            f.isFile && f.lastModified() >= baselineWall
                        }.toSet(), expected)
                }.getOrNull() ?: progressSnapshot
            }
            if (now - lastPush > PROGRESS_EVERY_MS) {
                lastPush = now
                // elapsedMs 统一总口径（stageStartedAt = 导入起点，
                // codex P2：poll 起点口径会在段切换时把秒数归零、与页面
                // 重开快照跳变）；timeout 判定仍用 poll 自己的 elapsed。
                pushEvent(status(if (timedOut) "DRAINING" else "COMPILING")
                    .put("elapsedMs", SystemClock.elapsedRealtime() - stageStartedAt))
            }
            Thread.sleep(500)
        }
        return timedOut
    }

    /** #37：抽样码列统计「能完全切成拼音音节序列」的占比（0..1）。
     *  与 CustomPhraseStore 的切分口径一致（音节集 = 拼式表的键）；
     *  参数化纯函数便于单测。非小写字母码（符号形码）必然切不开，
     *  直接计入不可切。全文件按步长均匀采样（codex R1 P2：只取前缀
     *  时，「头部全拼+尾部形码」的表会整体漏检）；注释/分隔行跳过。
     *  注意这只是启发式提示信号：换装会按导入码表重编 prism（本机
     *  librime 实测 naxy/kkfj 可命中），不构成「无法输入」的判定。 */
    /** dict.yaml 头部的码列索引（rime 语义：`columns:` 声明各列角色，
     *  无声明默认 [text, code, weight]——码在第二列；多行与 inline 两种
     *  list 形态 librime 都支持，config_data.cc 走完整 YAML 解析）。返回
     *  -1 = 声明了 columns 但不含 code（如雾凇 tencent 表 `columns:
     *  [text, weight]`，词条靠 librime 编译期用同库有码词条的 encoder
     *  自动注音——host 实测 98 万词全部编入，见 #98）。列表内注释/空行
     *  跳过（中断在注释处的声明不算读完——codex P2：半截列表误判无码
     *  会把形码表当拼音表）。 */
    internal fun dictCodeColumn(file: File): Int = DictColumns.read(file).indexOf("code")

    internal fun pinyinCodeRatio(
        file: File,
        syllables: Set<String>,
        sampleLimit: Int,
        totalLines: Int = 0,
    ): Double {
        // 无码列表（#98）：词条由同库 encoder 注音（不需要 essay，Pass2
        // 从同库单字有码词条学习），注音产物就是拼音码——按拼音表处理，
        // 进双拼/T9 子伞；旧逻辑把权重列当码判（"100" 非字母）→ ratio=0
        // 把整张表排除出子伞（双拼/T9 丢 98 万词）。
        val codeColumn = dictCodeColumn(file)
        if (codeColumn == -1 || sampleLimit <= 0) return 1.0
        // 步长让样本均匀铺满全表；词表小于样本上限时逐行全采。
        val step = if (totalLines > sampleLimit) (totalLines + sampleLimit - 1) / sampleLimit else 1
        var seen = 0
        var sampled = 0
        var segmentable = 0
        forEachRow(file) { line ->
            if (sampled >= sampleLimit) return segmentable.toDouble() / sampled
            withCode(line, codeColumn) { start, end ->
                if (seen++ % step != 0) return@withCode
                sampled++
                if (line.substring(start, end).split(' ').all { seg ->
                        seg.isNotEmpty() && seg.all { it in 'a'..'z' } &&
                            fullySegmentable(seg, syllables)
                    }
                ) segmentable++
            }
        }
        return if (sampled == 0) 1.0 else segmentable.toDouble() / sampled
    }

    /** 码串能否完整切成音节序列（可达性 DP，等价回溯切分器「存在切分」）。 */
    private fun fullySegmentable(code: String, syllables: Set<String>): Boolean {
        val ok = BooleanArray(code.length + 1)
        ok[0] = true
        for (i in code.indices) {
            if (!ok[i]) continue
            for (len in 1..minOf(6, code.length - i)) {
                if (ok[i + len]) continue
                if (code.substring(i, i + len) in syllables) ok[i + len] = true
            }
        }
        return ok[code.length]
    }

    /** 合法拼音音节集合：APK 拼式表（音节→各方案键序）的键空间。
     *  加载失败返回空集（调用方跳过检测，不误报）。 */
    private fun availMemory(context: Context): Long = runCatching {
        val mi = android.app.ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager)
            .getMemoryInfo(mi)
        mi.availMem
    }.getOrDefault(0L)

    private fun syllableSet(context: Context): Set<String> {
        val out = HashSet<String>()
        runCatching {
            context.assets.open("custom-phrase-codes.json").bufferedReader().use { r ->
                val codes = JSONObject(r.readText())
                val keys = codes.keys()
                while (keys.hasNext()) out.add(keys.next())
            }
        }
        return out
    }

    /** SAF 流解包到 [sourceDir]（#35 起支持 zip 多表包）：
     *  - 普通 `.dict.yaml` 单文件直写 [BaseDictFiles.SOURCE_FILE]；
     *  - zip（PK 头）解包全部 `*.dict.yaml` 拍平落盘——纯伞表剔除
     *    （引用由我们的 umbrella 接管）、子表自带 import_tables 引用
     *    重写为 `rime-dict-source/<名>`。
     *  返回 (sha256, 落盘文件表)；sha 对最终落盘集合（名+内容，按名排序）
     *  计算，zip 后处理改写会体现在指纹里。null = 读取失败/超 150MB。
     *  空 zip（无可解析表）返回非 null 空文件表，由调用方按 EMPTY 报。 */

    /** import_tables 的书写顺序。rime 的规则是「重复 (词, 码) 靠前的表
     *  先到先得」（EntryCollector::CreateEntry 对单字码重复直接丢弃后到
     *  的），所以顺序决定谁的词频生效——不能用 listFiles() 的文件系统
     *  顺序。判据：**带显式权重的表必须排在不带的前面**，不带词频信息
     *  的表没有资格压过带的。反例（真机实测）：雾凇 41448 大字表 46055
     *  行零权重，排到了 8105 字表（8765 行全带权重）前面，所有常用字的
     *  词频被空权重顶成 log(DBL_EPSILON)≈-708，单字候选与造句全被生僻
     *  字反超——`niuiuabima` 造句出「…是啥蓖麻」而不是「你是傻逼吗」。
     *  同组内按文件名排序，与文件系统顺序解耦（确定性）。 */
    internal fun orderImportTables(files: List<File>): List<File> =
        if (files.size <= 1) files
        else files.sortedWith(
            compareByDescending<File> { hasExplicitWeight(it) }.thenBy { it.name },
        )

    /** 表里是否存在带显式权重的词条行（默认权重列=第三列）。扫到首个命中
     *  即返回；无权重的表要扫全表（雾凇 tencent 98 万行，装库时跑一次，
     *  几十毫秒量级）。注释/分隔行跳过；读失败按无权重处理——排序退化成
     *  纯文件名序，不引入新行为。声明了 `columns: [text, weight]` 的无码
     *  表本就靠编译期 encoder 注音（Pass2，恒在有码表之后入库），其在
     *  import_tables 里的位置不影响重复裁决，按无权重归组无害。 */
    internal fun hasExplicitWeight(file: File): Boolean = runCatching {
        file.bufferedReader(Charsets.UTF_8).useLines { seq ->
            for (raw in seq) {
                if (!raw.contains('\t')) continue
                val line = raw.trimStart()
                if (line.startsWith('#') || line == "---" || line == "...") continue
                val cols = raw.split('\t')
                if (cols.size >= 3 && cols[2].trim().isNotEmpty()) return@useLines true
            }
            false
        }
    }.getOrDefault(false)

    /** 落盘文件表。顺序在此钉死（见 [orderImportTables]）：伞表的
     *  import_tables 与双拼/T9 子伞都直接透传 [files]，在下游各写一遍
     *  容易漏。sha 由调用方按「名+内容、按名排序」算好传入，不受这里
     *  重排影响。 */
    private class Staged(val sha: String, val rawFiles: List<File>) {
        // Only Rime resolves duplicate readings by source order. FPY keeps the maximum weight.
        val files by lazy { BaseDictInstaller.orderImportTables(rawFiles) }
    }

    /** #7 安装源：SAF Uri（新导入）或已导入槽（再次激活）。 */
    private sealed class SourceInput {
        class Uri(val uri: android.net.Uri) : SourceInput()
        class Slot(val slotId: String) : SourceInput()
    }

    private class StageOutcome(val staged: Staged?, val errorCode: String? = null)

    private fun stageSource(
        context: Context,
        uri: Uri,
        sourceDir: File,
        pushEvent: (JSONObject) -> Unit,
    ): StageOutcome {
        val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            ?: return StageOutcome(null)
        // 源总长（SAF DocumentsProvider 的 SIZE 列；查不到则进度只报已读
        // 量、无百分比）。COPYING 阶段没有轮询循环，读循环每 ~1MB 直接
        // 推一次进度事件（模型下载同款频率量级）。
        val sourceBytes = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE),
                null, null, null)?.use { c -> if (c.moveToFirst()) c.getLong(0) else -1L }
        }.getOrNull() ?: -1L
        var lastPushed = -1L
        fun pushCopy(read: Long, name: String?) {
            if (lastPushed >= 0 && read - lastPushed < (1 shl 20)) return
            lastPushed = read
            progressSnapshot = copyProgress(read, sourceBytes, name)
            pushEvent(status("COPYING"))
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 16)
        input.use { stream ->
            // 读头 4 字节判 zip（PK\x03\x04 本地头 / PK\x05\x06 空档 /
            // PK\x07\x08 分卷）；不足 4 字节按坏文件处理。
            val head = ByteArray(4)
            var got = 0
            while (got < 4) {
                val read = stream.read(head, got, 4 - got)
                if (read < 0) break
                got += read
            }
            if (got < 4) return StageOutcome(null)
            val isZip = head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() &&
                (head[2] == 0x03.toByte() || head[2] == 0x05.toByte() || head[2] == 0x07.toByte())

            if (!isZip) {
                var total = 0L
                var overLimit = false
                val target = File(sourceDir, BaseDictFiles.SOURCE_FILE)
                target.outputStream().use { out ->
                    out.write(head, 0, got)
                    digest.update(head, 0, got)
                    total += got
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_SOURCE_BYTES) {
                            overLimit = true
                            break
                        }
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                        pushCopy(total, BaseDictFiles.SOURCE_FILE)
                    }
                }
                if (overLimit || total == 0L) return StageOutcome(null)
                // 用户实测必败路径（2026-10-05 反馈）：按旧文案选了 rime-ice
                // 的单个 .dict.yaml——主文件是纯伞表（import_tables 引用、
                // 零词条行），子词典不在手上，走到编译必 BASE_DICT_EMPTY。
                // zip 分支有伞表处理，单文件分支没有；前置识别给出可行动
                // 的指引（改选 zip 整包），报错不再说「没有词条」。
                if (isPureUmbrellaFile(target)) {
                    return StageOutcome(null, "BASE_DICT_UMBRELLA")
                }
                return StageOutcome(Staged(joinHex(digest.digest()), listOf(target)))
            }

            // zip 路径：拍平落盘（落盘名 = entry basename，安全名校验在
            // [BaseDictFiles.zipEntryName]）。解压总量共享 150MB 上限
            // （zip 炸弹防线）——跳过的条目也按块 drain 计费（codex P2-3：
            // 直接 continue 时 nextEntry 的自动 drain 不计费，高压缩率
            // 垃圾文件可绕开预算长期占用 worker）。撞名不静默丢弃
            // （codex P2-4：a/x.dict.yaml 与 b/x.dict.yaml 只留首个会造成
            // 「成功却缺词」）——整包拒绝并报错。
            val entries = LinkedHashMap<String, String>() // 落盘名 -> 原始引用（entry 路径去 .dict.yaml）
            var total = 0L
            var overLimit = false
            var duplicate: Pair<String, String>? = null
            // 进度口径：zip.read 计的是解压后字节，与源 zip 大小不可比
            // （209 万词条 zip 解压比 ~3x，会 49MB/16MB 恒钳满格）。计数
            // 流套在 ZipInputStream 底层记压缩流字节——与 SIZE 同口径。
            var compressedRead = 0L
            val counting = object : java.io.FilterInputStream(stream) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = super.read(b, off, len)
                    if (n > 0) compressedRead += n
                    return n
                }
                override fun read(): Int {
                    val n = super.read()
                    if (n >= 0) compressedRead += 1
                    return n
                }
            }
            val zipped = runCatching {
                ZipInputStream(PushbackInputStream(counting, 4).apply { unread(head, 0, got) })
                    .use { zip ->
                        while (!overLimit && duplicate == null) {
                            val entry = zip.nextEntry ?: break
                            var keep = false
                            var conflict: Pair<String, String>? = null
                            var base: String? = null
                            if (!entry.isDirectory && "__MACOSX" !in entry.name) {
                                val safe = BaseDictFiles.zipEntryName(entry.name)
                                if (safe != null && safe.endsWith(".dict.yaml")) {
                                    if (safe in entries) {
                                        conflict = entries[safe]!! to entry.name
                                    } else {
                                        keep = true
                                        base = safe
                                    }
                                }
                            }
                            val target = base?.let { File(sourceDir, it) }
                            target?.outputStream().use { out ->
                                while (true) {
                                    val read = zip.read(buffer)
                                    if (read < 0) break
                                    total += read
                                    if (total > MAX_SOURCE_BYTES) {
                                        overLimit = true
                                        break
                                    }
                                    out?.write(buffer, 0, read)
                                    pushCopy(compressedRead, base)
                                }
                            }
                            val name = base
                            when {
                                conflict != null -> duplicate = conflict
                                keep && name != null && !overLimit ->
                                    entries[name] = entry.name.removeSuffix(".dict.yaml")
                            }
                        }
                    }
            }
            if (zipped.isFailure || overLimit) return StageOutcome(null)
            if (duplicate != null) {
                android.util.Log.w("FeelimeBaseDict",
                    "duplicate table names: ${duplicate!!.first} vs ${duplicate!!.second}")
                return StageOutcome(null, "BASE_DICT_DUPLICATE")
            }

            // 纯伞表剔除 + 子表引用重写；sha 覆盖最终形态。
            val refMap = HashMap<String, String>()
            entries.forEach { (flat, orig) ->
                refMap[orig] = "${BaseDictFiles.SOURCE_DIR}/${flat.removeSuffix(".dict.yaml")}"
            }
            val kept = ArrayList<File>(entries.size)
            for (flat in entries.keys.sorted()) {
                val f = File(sourceDir, flat)
                if (isPureUmbrellaFile(f)) {
                    f.delete()
                    continue
                }
                rewriteTableRefs(f, refMap)
                kept.add(f)
                digest.update(flat.toByteArray(Charsets.UTF_8))
                f.inputStream().use { ins ->
                    while (true) {
                        val read = ins.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                    }
                }
            }
            return StageOutcome(Staged(joinHex(digest.digest()), kept))
        }
    }

    /** 纯伞表判定（#35）：头区（首个 `...` 前）带顶格 import_tables 且
     *  全文零词条行——拍平后其相对引用（dicts/…）全部失效，跳过。头区
     *  读取封顶 64KB（异常膨胀按无伞处理，全文扫词条兜底）。 */
    private fun isPureUmbrellaFile(f: File): Boolean {
        val header = StringBuilder()
        runCatching {
            f.bufferedReader(Charsets.UTF_8).useLines { seq ->
                for (line in seq) {
                    if (line.trimEnd() == "...") break
                    header.appendLine(line)
                    if (header.length > (1 shl 16)) break
                }
            }
        }.getOrNull() ?: return false
        if (!BaseDictFiles.hasImportTables(header.toString())) return false
        return runCatching {
            f.bufferedReader(Charsets.UTF_8).useLines { seq ->
                seq.none { !it.startsWith("#") && it.contains('\t') }
            }
        }.getOrDefault(false)
    }

    /** Only a header with import_tables can require a flattened path.
     * Leave all other files byte-identical, including BOM and CRLF. */
    internal fun rewriteTableRefs(f: File, refMap: Map<String, String>) {
        val imports = f.bufferedReader().useLines { lines ->
            var header = false
            lines.takeWhile {
                if (it.removePrefix("\uFEFF").trimEnd() == "---") header = true
                it.trimEnd() != "..." && (header || it.startsWith("#") || '\t' !in it)
            }.any { it.trimStart().startsWith("import_tables:") }
        }
        if (!imports) return
        val rewriter = BaseDictFiles.ImportRefRewriter(refMap)
        val tmp = File(f.parentFile, f.name + ".rewrite.tmp")
        var changed = false
        runCatching {
            f.bufferedReader(Charsets.UTF_8).useLines { seq ->
                tmp.outputStream().bufferedWriter(Charsets.UTF_8).use { w ->
                    for (line in seq) {
                        val out = rewriter.apply(line)
                        if (out != line) changed = true
                        w.write(out)
                        w.write("\n")
                    }
                }
            }
        }.getOrNull() ?: run { tmp.delete(); return }
        if (changed) {
            check(tmp.renameTo(f))
        } else {
            tmp.delete()
        }
    }

    /** The first tab starts a headerless table. Inside a YAML header,
     * metadata containing tabs is not a dictionary entry. */
    private inline fun forEachRow(file: File, visit: (String) -> Unit) {
        file.bufferedReader().useLines { lines ->
            var header = false
            var body = false
            for (raw in lines) {
                val line = if (body) raw else raw.removePrefix("\uFEFF")
                if (line.isEmpty() || line[0] == '#') continue
                if (!body) {
                    when (line.trimEnd()) {
                        "---" -> { header = true; continue }
                        "..." -> { body = true; continue }
                    }
                    if (header || '\t' !in line) continue
                    body = true
                }
                if ('\t' in line) visit(line)
            }
        }
    }

    // Do not construct a list of fields or substrings on every row of a large table.
    private inline fun withCode(line: String, column: Int, visit: (Int, Int) -> Unit) {
        if (column < 0) return
        var start = 0
        repeat(column) {
            start = line.indexOf('\t', start) + 1
            if (start == 0) return
        }
        var end = line.indexOf('\t', start).let { if (it < 0) line.length else it }
        while (start < end && line[start].isWhitespace()) start++
        while (start < end && line[end - 1].isWhitespace()) end--
        if (start < end) visit(start, end)
    }

    internal class SourceStats(val tabLines: Int, val toneRatio: Double, val perFile: List<Pair<File, Int>>)

    internal fun analyzeSource(files: List<File>): SourceStats {
        val perFile = ArrayList<Pair<File, Int>>(files.size)
        var tabLines = 0
        var coded = 0
        var toned = 0
        for (file in files) {
            val column = dictCodeColumn(file)
            var lines = 0
            forEachRow(file) { line ->
                lines++
                withCode(line, column) { start, end ->
                    coded++
                    if (BaseDictFiles.codeHasTone(line, start, end)) toned++
                }
            }
            perFile.add(file to lines)
            tabLines += lines
        }
        return SourceStats(tabLines, if (coded == 0) 0.0 else toned.toDouble() / coded, perFile)
    }

    /** #37 多表加权：每表按行数分摊采样额度（总量 [NON_PINYIN_SAMPLE]），
     *  结果按行数加权平均。 */
    private fun pinyinRatioOverFiles(stats: SourceStats, syllables: Set<String>): Float {
        // 无码表（#98 columns 无 code）没有自身编码样本，对「拼音域」
        // 无信息——不计入分子也不占分母（codex P2-3：计入会把形码组合
        // 的非拼音提示掩盖掉）。
        val coded = stats.perFile.filter { it.second > 0 && dictCodeColumn(it.first) != -1 }
        val codedLines = coded.sumOf { it.second }
        if (codedLines == 0) return 1f
        var weighted = 0.0
        for ((f, lines) in coded) {
            val limit = maxOf(1, NON_PINYIN_SAMPLE * lines / stats.tabLines)
            weighted += pinyinCodeRatio(f, syllables, limit, lines) * lines
        }
        return (weighted / codedLines).toFloat()
    }

    private fun joinHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun engineTemplate(context: Context): String? {
        val shared = EngineDataStore.readyFile(
            context, "rime/${FuzzyPinyin.SCHEMA_ID}.schema.yaml",
        ) ?: return null
        return runCatching { shared.readText() }.getOrNull()
    }

    /** T9 模糊部署模板（issue #73；旧资产混搭时可能缺失，调用方需容错）。 */
    private fun t9Template(context: Context): String? {
        val shared = EngineDataStore.readyFile(
            context, "rime/${FuzzyPinyin.T9_SCHEMA_ID}.schema.yaml",
        ) ?: return null
        return runCatching { shared.readText() }.getOrNull()
    }

    private fun cleanupCompileSources(
        user: File,
        keepSource: Boolean,
        context: Context? = null,
        slot: Triple<String, String, Int>? = null,
        flypy: Boolean = false,
    ) {
        File(user, BaseDictFiles.DEFAULT_FILE).delete()
        File(user, BaseDictFiles.SYMBOLS_FILE).delete()
        File(user, BaseDictFiles.UMBRELLA_FILE).delete()
        // 双拼/T9 schema 的 dictionary 改写副本与子伞源（编译期影子，
        // 运行时读 staging 的 compiled schema）。
        File(user, BaseDictFiles.DP_UMBRELLA_FILE).delete()
        BaseDictFiles.KEYMAPPED_SCHEMAS.forEach {
            File(user, "$it.schema.yaml").delete()
        }
        (BaseDictFiles.MASK_MIN..BaseDictFiles.MASK_MAX).forEach { mask ->
            File(user, "${FuzzyPinyin.SCHEMA_ID}_m$mask.schema.yaml").delete()
            File(user, "${FuzzyPinyin.T9_SCHEMA_ID}_m$mask.schema.yaml").delete()
        }
        // staging 的编译期 default.yaml 一并删（运行时不需要 schema_list）；
        // staging 的变体 schema yaml 不删——那是 DictCompiler 输出的
        // compiled schema，与 prism 产物配套、运行时 schema 组件要读。
        File(File(user, "build"), BaseDictFiles.DEFAULT_FILE).delete()
        val sourceDir = File(user, BaseDictFiles.SOURCE_DIR)
        if (keepSource && slot != null && context != null) {
            // 多槽留档（#7）：base 写 slots/<sha12>（带 meta.json，不清
            // 其他槽）；flypy 写独立子目录。
            val (sha, name, entries) = slot
            val dir = if (flypy) {
                File(context.filesDir, "rime-user-dict/$FLYPY_ARCHIVE_DIR")
            } else {
                slotDir(context, sha.take(12))
            }
            // 槽再激活不刷新「导入时间」（评审 P3-10）：同 sha 槽重建前先
            // 留住原 meta 的 installedAt——列表展示的是导入时刻而非激活
            // 时刻。
            val prevInstalledAt = runCatching {
                JSONObject(File(dir, SLOT_META).readText()).optLong("installedAt", 0L)
            }.getOrNull() ?: 0L
            if (flypy) {
                dir.deleteRecursively()
                dir.mkdirs()
                sourceDir.listFiles()?.forEach { it.copyTo(File(dir, it.name), overwrite = true) }
            } else {
                val metadata = JSONObject()
                    .put("sha", sha)
                    .put("name", name)
                    .put("entries", entries)
                    .put("installedAt", if (prevInstalledAt > 0) prevInstalledAt else System.currentTimeMillis())
                CompiledBase.publish(sourceDir, dir, metadata.toString())
            }
        }
        sourceDir.deleteRecursively()
    }

    /** 失败/恢复/清扫共用的基底回滚：回内置 frost（含事务标记清理）。
     *  #20：音形码表已导入时保留 flypy 产物与状态（精确删基底产物、
     *  prefs 只清基底键），否则照旧整目录回滚。 */
    private fun revert(context: Context, preservePending: Boolean = false) {
        val user = File(context.filesDir, "rime-user")
        val keepFlypy = isFlypyInstalled(context)
        if (user.isDirectory) {
            val build = File(user, "build")
            if (build.isDirectory) {
                if (keepFlypy) {
                    build.listFiles()?.forEach { f ->
                        if (f.name !in FLYPY_PRODUCTS) f.deleteRecursively()
                    }
                } else if (!build.deleteRecursively()) {
                    android.util.Log.w("FeelimeBaseDict", "build dir not fully deleted")
                }
            }
            cleanupCompileSources(user, keepSource = false)
        }
        // #7 多槽：回内置不再清留档——槽是「已导入词库」的存档，切回
        // 默认后仍可从槽再次激活。只清旧版散落根目录的文件（升级兼容）。
        val archiveRoot = File(context.filesDir, "rime-user-dict")
        archiveRoot.listFiles()?.forEach {
            if (it.name != SLOTS_DIR && it.name != FLYPY_ARCHIVE_DIR) it.deleteRecursively()
        }
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit()
        if (preservePending && context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_PENDING_BASE, false)) {
            prefs.remove(KEY_INSTALLING).remove(KEY_INSTALLING_KIND).commit()
            return
        }
        prefs.remove(KEY_PENDING_BASE)
        if (keepFlypy || shapeTable(context).isFile) {
            prefs.remove(KEY_MODE).remove(KEY_NAME).remove(KEY_INSTALLED_AT)
                .remove(KEY_SOURCE_SHA).remove(KEY_COMPILE_KEY).remove(KEY_CACHE_DIRTY).remove(KEY_NON_PINYIN_RATIO).remove(KEY_TONED)
                .remove(KEY_TAB_LINES).remove(KEY_T9_SKIPPED)
                .remove(KEY_FUZZY_COMPILING_MASK).remove(KEY_FUZZY_PENDING_MASK)
        } else {
            prefs.clear()
        }
        prefs.remove(KEY_INSTALLING).remove(KEY_INSTALLING_KIND).apply()
    }

    /** #20 音形码表回滚：删 flypy 产物/现场/留档 + 状态键（基底词库
     *  不动）。 */
    private fun clearShapeProducts(context: Context) {
        val user = File(context.filesDir, "rime-user")
        if (user.isDirectory) {
            val build = File(user, "build")
            FLYPY_PRODUCTS.forEach { File(build, it).delete() }
            // 编译现场残留（导入中断时 sweep 到这里）。
            File(user, BaseDictFiles.FLYPY_DICT).delete()
            File(user, BaseDictFiles.DEFAULT_FILE).delete()
            File(user, BaseDictFiles.SYMBOLS_FILE).delete()
            File(build, BaseDictFiles.DEFAULT_FILE).delete()
        }
    }

    private fun revertFlypy(context: Context) {
        clearShapeProducts(context)
        shapeBackup(context).deleteRecursively()
        ShapeCompiler.workspace(context).deleteRecursively()
        shapeDir(context).deleteRecursively()
        context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit()
            .remove(KEY_FLYPY_MODE).remove(KEY_FLYPY_NAME).remove(KEY_FLYPY_SHA)
            .remove(KEY_FLYPY_AT).remove(KEY_FLYPY_RIME_SHA)
            .remove(KEY_INSTALLING).remove(KEY_INSTALLING_KIND)
            .apply()
    }

    private fun rollback(context: Context) {
        runCatching { revert(context, preservePending = true) }
            .onFailure { android.util.Log.w("FeelimeBaseDict", "rollback: ${it.message}") }
        // 换装广播不在这里发：此刻 building 仍为 true，receiver 的守卫会
        // 吞掉它（见 installAsync 的时序说明）。
    }

    private fun clearInstalling(context: Context) {
        context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_INSTALLING, false).apply()
    }

    private fun status(stage: String): JSONObject {
        stageSnapshot = stage
        return JSONObject().put("type", "dictBaseProgress").put("stage", stage)
            .putOpt("operation", operationKind)
            .putOpt("progress", progressSnapshot ?: JSONObject.NULL)
    }

    /** 成功文案带实际生效词库（用户裁定：文案要反馈实际生效的词库）：
     *  push 时 prefs 已落新库，按 mode/name 组装；异常兜底回笼统文案。 */
    private fun swappedMessage(context: Context): String {
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val name = prefs.getString(KEY_NAME, null)
        return if (prefs.getString(KEY_MODE, "builtin") == "custom" && !name.isNullOrBlank()) {
            com.feelime.ime.t(context, "已切换到 $name", "Switched to: $name")
        } else {
            messageFor(context, null)
        }
    }

    private fun messageFor(context: Context, code: String?): String {
        val key = code ?: "OK"
        val zh = mapOf(
            "OK" to "基底词库换装完成",
            "REVERTED" to "已恢复内置词库",
            "SLOT_DELETED" to "已删除该词库槽",
            "BASE_DICT_SLOT_NOT_FOUND" to "该词库槽不存在（可能已被删除），稍后刷新列表再试",
            "BASE_DICT_READ_FAILED" to "读取文件失败或超过 150MB 上限",
            "BASE_DICT_EMPTY" to "文件里没有词条（需要「词<TAB>码」行）",
            "BASE_DICT_UMBRELLA" to "这个文件是「伞表」主文件：只有对子词典的 import_tables 引用、没有词条行，单独导入编译不出词库。请改选包含全部子词典的 zip 整包（雾凇选 rime-ice 整包 zip，万象选去声调 Lite 版 zip）",
            "BASE_DICT_MEMORY_LOW" to "本机可用内存不足以编译此词库（大词库编译需要约几 GB 空闲内存），请关闭其他应用后重试或换用更小的词库",
            "BASE_DICT_DUPLICATE" to "包内有同名词表（不同目录下的同名 .dict.yaml），无法确定用哪个，请整理后重试",
            "BASE_DICT_ENGINE_NOT_READY" to "引擎数据还没准备好，稍后再试",
            "BASE_DICT_MAINTENANCE_START_FAILED" to "编译线程启动失败",
            "BASE_DICT_TIMEOUT" to "编译超时（45 分钟）且产物不完整，已回滚",
            "BASE_DICT_INCOMPLETE" to "编译产物不完整，已回滚",
            "BASE_DICT_INTERNAL" to "导入过程出错，已回滚",
            "BASE_DICT_REVERT_FAILED" to "恢复内置失败，请重试或重启应用",
            "FLYPY_OK" to "音形码表导入完成",
            "FLYPY_REVERTED" to "已移除音形码表",
        )
        val en = mapOf(
            "OK" to "Base dictionary swapped",
            "REVERTED" to "Built-in dictionary restored",
            "SLOT_DELETED" to "Dictionary slot deleted",
            "BASE_DICT_SLOT_NOT_FOUND" to "That slot no longer exists (it may have been deleted); the list refreshes shortly",
            "BASE_DICT_READ_FAILED" to "Read failed or file exceeds the 150MB cap",
            "BASE_DICT_EMPTY" to "No entries found (needs word<TAB>code lines)",
            "BASE_DICT_UMBRELLA" to "This file is an umbrella table: only import_tables references to sub-dictionaries, no entries — it cannot compile alone. Pick the full zip bundle instead (rime-ice: the whole zip; wanxiang: the tone-free Lite zip)",
            "BASE_DICT_DUPLICATE" to "Duplicate table names in the package (same .dict.yaml basename in different folders); reorganize and retry",
            "BASE_DICT_ENGINE_NOT_READY" to "Engine data not ready yet, try later",
            "BASE_DICT_MAINTENANCE_START_FAILED" to "Failed to start the compile thread",
            "BASE_DICT_TIMEOUT" to "Compile timed out (45 min) with incomplete output, rolled back",
            "BASE_DICT_INCOMPLETE" to "Incomplete build output, rolled back",
            "BASE_DICT_INTERNAL" to "Import failed, rolled back",
            "BASE_DICT_REVERT_FAILED" to "Restore failed, retry or restart the app",
            "FLYPY_OK" to "Shape-code table imported",
            "FLYPY_REVERTED" to "Shape-code table removed",
        )
        return com.feelime.ime.t(context, zh[key] ?: key, en[key] ?: key)
    }
}
