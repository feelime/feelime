package com.feelime.ime

import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.content.ClipboardManager
import android.content.Context
import com.feelime.ime.engine.EngineDataStore
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Base64
import android.util.Log
import android.webkit.JavascriptInterface
import androidx.core.content.FileProvider
import com.feelime.ime.backup.AndroidPrefs
import com.feelime.ime.backup.UserdataBackup
import com.feelime.ime.engine.SelectionStore
import com.feelime.ime.backup.WebDavBackup
import com.feelime.ime.update.GithubReleaseSource
import com.feelime.ime.update.KeyboardPackageVerifier
import com.feelime.ime.update.KeyboardSource
import com.feelime.ime.update.KeyboardPackageReader
import com.feelime.ime.update.KeyboardStore
import com.feelime.ime.update.KeyboardUpdateCenter
import com.feelime.ime.update.KeyboardUpdateDownloader
import com.feelime.ime.update.KeyboardUpdateErrorCode
import com.feelime.ime.update.HttpUrlConnectionFactory
import com.feelime.ime.update.UpdateMetainfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.concurrent.Executors

/** userdata 恢复广播：设置页发，IME 收（userdb 暂存已就位，
 * 换目录+重建引擎会话，docs/design/userdata.md §1.2）。 */
const val ACTION_USERDATA_RESTORED = "com.feelime.ime.USERDATA_RESTORED"

/** webview stores 镜像（备份数据源）的进程内写锁：设置页
 *  [SettingsBridge.saveKeyboardSelection] 与键盘页 ImeBridge.pushStores
 *  都对同一份 prefs 做「读-合并-写 rev+1」，交错会把对方刚写的键丢掉
 *  （codex 评审 P2-6）。两个写入方共持此锁串行化。 */
internal object StoreMirrorLock

/** 双拼方案切换广播：设置页发，IME 收（当前是双拼会话时按新 schema
 * 重建会话，并重推 hello 让键盘换解析表/sep 键，double-pinyin.md §2）。 */
const val ACTION_DP_SCHEME_CHANGED = "com.feelime.ime.DP_SCHEME_CHANGED"
const val ACTION_FUZZY_PINYIN_CHANGED = "com.feelime.ime.FUZZY_PINYIN_CHANGED"

/** 自定义短语变更广播：设置页发（saveCustomPhrases 已落盘+派生 txt），
 *  IME 收到后整引擎重载（stabledb 生命周期绑定引擎而非会话）。 */
const val ACTION_CUSTOM_PHRASES_CHANGED = "com.feelime.ime.CUSTOM_PHRASES_CHANGED"

/** 设置页改动键盘侧偏好（底部留白/手感参数）后通知 IME 重推 hello。 */
const val ACTION_KEYBOARD_PREFS_CHANGED = "com.feelime.ime.KEYBOARD_PREFS_CHANGED"

/** 模型集合变化（下载完成/删除）：设置页发，IME 收到重推 hello。hello 的
 *  engineDataReady 只在键盘加载时算一次，手写模型下载落地后不重推的话，
 *  长按菜单里的手写一直灰，用户得去键盘选择里取消再勾选才恢复（验收
 *  2026-09-24 实录）。 */
const val ACTION_MODELS_CHANGED = "com.feelime.ime.MODELS_CHANGED"

/** 推理加速模式或测速结果变更广播：设置页发，IME 收到后下次重建会话生效。 */
const val ACTION_INFERENCE_ACCEL_CHANGED = "com.feelime.ime.INFERENCE_ACCEL_CHANGED"

/** 外观页预览：设置页让 IME 弹出/收起真实键盘（无编辑框场景，由 IME
 *  自己 requestShowSelf，不依赖输入焦点）。 */
const val ACTION_PREVIEW_KEYBOARD = "com.feelime.ime.PREVIEW_KEYBOARD"

// 键盘侧偏好的键与合法档位（mode-fallback §3/§4）：设置页写入、IME 读取，
// 双方共用同一份定义；非法持久值一律回落默认。
const val KEYBOARD_PREFS_FILE = "feelime_keyboard"
const val PREF_BOTTOM_PAD_DP = "bottom_pad_dp"

// 留白按方向独立（横竖屏系统条高度不同，横屏高度预算也紧张）；旧单键
// 保留作迁移默认源——新键缺省时回落旧值，用户改任一方向后开始分叉。
const val PREF_BOTTOM_PAD_DP_PORTRAIT = "bottom_pad_dp_portrait"
const val PREF_BOTTOM_PAD_DP_LANDSCAPE = "bottom_pad_dp_landscape"
val BOTTOM_PAD_STEPS = intArrayOf(0, 12, 24, 36, 48)
const val PREF_FEEL_SCRUB_SPEED = "feel_scrub_speed"
const val PREF_FEEL_HOLD_MS = "feel_hold_ms"
val FEEL_HOLD_STEPS = intArrayOf(200, 300, 350, 450, 600)
const val PREF_FEEL_POPUP_SNAP = "feel_popup_snap"
/** 上下滑方向互换（issue #29-2，默认关）：开=上滑大写/下滑小字符。 */
const val PREF_FLICK_SWAP = "flick_swap"
/** 双击 Shift 锁定大写（issue #63，默认开）：300ms 内两击升级为锁定。 */
const val PREF_DOUBLE_SHIFT_LOCK = "double_shift_lock"
const val PREF_CANDIDATE_FONT = "candidate_font"
/** 键帽字号：80-150 连续百分比（issue #70），口径同候选字号——只缩放
 *  键面文字，不动行高/触摸区预算。 */
const val PREF_KEYCAP_FONT = "keycap_font"

fun readFlickSwap(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_FLICK_SWAP, false)

fun readDoubleShiftLock(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_DOUBLE_SHIFT_LOCK, true)

/** 拼音字号档位：0=标准 1=大 2=特大（issue #8）。 */
const val PREF_PREEDIT_FONT = "preedit_font"

fun readPreeditFont(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_PREEDIT_FONT, 0)
        .takeIf { it in 0..2 } ?: 0


/** 拼音加粗开关（issue #8）：默认关。 */
const val PREF_PREEDIT_BOLD = "preedit_bold"

fun readPreeditBold(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_PREEDIT_BOLD, false)

/** 单手模式（issue #15）：0=关 1=左手（键区贴左，侧边条在右） 2=右手。 */
const val PREF_ONE_HAND = "one_hand"

fun readOneHand(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_ONE_HAND, 0)
        .takeIf { it in 0..2 }
        ?: 0

/** 单手压缩比例：让位宽度占屏宽的百分比；0=默认让位（64px）。
 *  2026-09-18 用户反馈：大屏单手模式 64px 让位后键区仍太宽。 */
const val PREF_ONE_HAND_PAD = "one_hand_pad"

/** 单手侧记忆（#38 codex P2-3）：直达切换「单击=开」用哪只手。与
 *  [PREF_ONE_HAND] 分开存——那是三态模式（0=关），关掉就归 0，侧
 *  记忆要跨开关存活。设置页与键盘 tile 双写，键盘 hello 读回。 */
const val PREF_ONE_HAND_SIDE = "one_hand_side"

fun readOneHandSide(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_ONE_HAND_SIDE, 0)
        .takeIf { it in 1..2 }
        ?: 0
val ONE_HAND_PAD_CHOICES = setOf(0, 15, 25, 35)

fun readOneHandPad(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_ONE_HAND_PAD, 0)
        .takeIf { it in ONE_HAND_PAD_CHOICES }
        ?: 0

/** 侧边条内容：0=光标控制 1=空白。历史上的 2（自定义侧边图）已废除
 *  ——图片功能升级为覆盖整个键盘的「背景图片」，读到旧值按空白处理。 */
const val PREF_SIDE_CONTENT = "side_content"

fun readSideContent(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_SIDE_CONTENT, 0)
        .let { if (it == 2) 1 else it.takeIf { v -> v in 0..1 } ?: 0 }

/** 工具栏编辑布局（issue #15）：JSON {"left":[...],"right":[...]}，键盘
 *  侧已按目录校验，这里只透传。 */
const val PREF_TOOLBAR_LAYOUT = "toolbar_layout"

fun readToolbarLayout(context: Context): String =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getString(PREF_TOOLBAR_LAYOUT, "") ?: ""

/** #39-14 按键音量（0-100，默认 60 与既有 ToneGenerator 基线一致）。 */
const val PREF_KEY_SOUND_VOLUME = "key_sound_volume"

fun readKeySoundVolume(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_KEY_SOUND_VOLUME, 60)
        .coerceIn(0, 100)

/** #39-14 振动强度档：0=弱 1=中（默认）2=强。 */
const val PREF_KEY_HAPTIC_STRENGTH = "key_haptic_strength"

fun readKeyHapticStrength(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_KEY_HAPTIC_STRENGTH, 1)
        .coerceIn(0, 2)

/** #39-13 长按空格语音输入（默认开）：关=长按不触发+隐藏麦克风。
 *  #50 起由 space_hold_tap（虚拟定制键）接管，此布尔仅作读侧迁移源
 *  与旧键盘 JS（热更）的推送兼容。 */
const val PREF_VOICE_ON_SPACE = "voice_on_space"

fun readVoiceOnSpace(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_VOICE_ON_SPACE, true)

/** #50 长按空格=虚拟定制键：tap 值域 voice | none | dsl:<tap DSL 串>。
 *  dsl 前缀避免与字面文本撞保留字；长度上限 = 4 + 定制键 tapChars(128)。
 *  未设置时回退旧布尔开关（voice/none）。枚举版 space_hold_action 从未
 *  发布，不留迁移。 */
const val PREF_SPACE_HOLD_TAP = "space_hold_tap"
private const val SPACE_HOLD_TAP_MAX = 4 + 128

fun readSpaceHoldTap(context: Context): String {
    val tap = context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getString(PREF_SPACE_HOLD_TAP, null)
    if (tap == "voice" || tap == "none") return tap
    if (tap != null && tap.startsWith("dsl:") && tap.length <= SPACE_HOLD_TAP_MAX) return tap
    return if (readVoiceOnSpace(context)) "voice" else "none"
}

/** 长按空格非语音动作时的空格键面文案（#59 验收延伸）：≤8 码位，
 *  语音动作恒画 mic 不读此键。 */
const val PREF_SPACE_HOLD_TEXT = "space_hold_text"
private const val SPACE_HOLD_TEXT_CP_MAX = 8

fun readSpaceHoldText(context: Context): String {
    var value = context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getString(PREF_SPACE_HOLD_TEXT, null)?.trim() ?: ""
    // take 按 UTF-16 单元截断会把 emoji 代理对切半个——退到完整边界。
    if (value.length > SPACE_HOLD_TEXT_CP_MAX) value = value.take(SPACE_HOLD_TEXT_CP_MAX)
    while (value.isNotEmpty() && Character.isHighSurrogate(value.last())) {
        value = value.dropLast(1)
    }
    return value
}


/** 键帽不透明度（0-100，默认 100）：背景图开启时键帽可半透。 */
const val PREF_KEY_OPACITY = "key_opacity"
/** 按键气泡（issue #30-1，默认关）：按下时放大预览所按字符。 */
const val PREF_KEY_BUBBLE = "key_bubble"
const val PREF_KEY_SHADOW = "key_shadow"
const val PREF_PINYIN_LOWERCASE = "pinyin_lowercase"

const val PREF_PAIRED_SYMBOLS = "paired_symbols"
/** 成对符号勾选集（用户定稿 2026-11-20）：按中/英两组分开存 CSV
 *  （左符号字符直拼），缺省=全组勾选。读取侧按目录过滤归一，坏值
 *  不会漏进键盘。 */
const val PREF_PAIRED_SYMBOLS_CN = "paired_symbols_cn"
const val PREF_PAIRED_SYMBOLS_EN = "paired_symbols_en"

fun readPairedSymbols(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_PAIRED_SYMBOLS, false)

/** 勾选集归一：只保留目录字符（顺序随目录，去重）；缺键时用该组的
 *  默认勾选（全组或目录子集），已存空串=用户全不选。 */
private fun readPairedGroup(
    context: Context,
    key: String,
    catalog: List<String>,
    defaults: List<String>,
): String {
    val stored = context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getString(key, null) ?: return defaults.joinToString("")
    return catalog.filter { stored.contains(it) }.joinToString("")
}

fun readPairedSymbolsCn(context: Context): String = readPairedGroup(
    context, PREF_PAIRED_SYMBOLS_CN,
    com.feelime.ime.engine.TextInputCoordinator.PAIRED_CN_OPEN,
    com.feelime.ime.engine.TextInputCoordinator.PAIRED_CN_OPEN,
)

fun readPairedSymbolsEn(context: Context): String = readPairedGroup(
    context, PREF_PAIRED_SYMBOLS_EN,
    com.feelime.ime.engine.TextInputCoordinator.PAIRED_EN_OPEN,
    com.feelime.ime.engine.TextInputCoordinator.PAIRED_EN_OPEN_DEFAULT,
)

/** #89 拼音组词中防误触切换（默认关：组词中仍可切换，不改存量行为）。 */
const val PREF_CN_EN_COMPOSING_GUARD = "cn_en_composing_guard"
/** #103 空格横滑=组合内拼音光标（默认开，可手动关）：有组合时移 preedit
 *  光标方便改错字母，无组合时维持移宿主光标的存量语义；第一期限
 *  全拼/双拼（JS 侧白名单），T9/形码后续开放。 */
const val PREF_PREEDIT_SCRUB = "feelime_preedit_scrub"
/** 底行符号/数字分键（#113，默认关）：开启后 26 键底行左下的【123】拆成
 *  【符号】+【123】两键——前者进符号面板、后者直达九宫格数字键盘
 *  （存量是点=符号面板、长按=数字键盘，两段式）。 */
const val PREF_BOTTOM_SYM_SPLIT = "feelime_bottom_sym_split"
/** 语音就绪震动（公众号 NULL 留言，默认关）：语音模型加载完成、开始
 *  聆听那一刻震动提示——仅「未加载→已加载」的转换震；模型已加载的
 *  后续进入不震（JS 侧只在 loading→listening 转换时调桥）。 */
const val PREF_VOICE_READY_HAPTIC = "voice_ready_haptic"

fun readVoiceReadyHapticEnabled(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_VOICE_READY_HAPTIC, false)
/** 气泡停留时长（验收 2026-09-24：松手立即消失看不清）。0/250/400/600ms。 */
const val PREF_BUBBLE_LINGER = "bubble_linger_ms"
val BUBBLE_LINGER_STEPS = intArrayOf(0, 250, 400, 600)

fun readBubbleLinger(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_BUBBLE_LINGER, 400)
        .takeIf { it in BUBBLE_LINGER_STEPS.asList() } ?: 400
/** toast 停留时长（用户要求 2026-11-13）：300-10000ms，默认 1600。
 *  keyNote 按键气泡不走这个 pref，仍是固定 1600ms。 */
const val PREF_TOAST_MS = "toast_ms"
val TOAST_MS_RANGE = 300..10000

fun readToastMs(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_TOAST_MS, 1600)
        .let { if (it in TOAST_MS_RANGE) it else 1600 }
const val KB_HEIGHT_PORTRAIT_KEY = "keyboard_height_portrait"

fun readKeyOpacity(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_KEY_OPACITY, 100)
        .let { if (it in 0..100) it else 100 }

/** #39 横屏三项（设置三级页「横屏」）：挖孔安全区 / 高度上限% /
 *  整体不透明度%。默认=上轮定案行为（留安全区、上限 60%、不透明）。 */
const val PREF_LANDSCAPE_SAFE_AREA = "landscape_safe_area"
const val PREF_LANDSCAPE_CEIL_PCT = "landscape_ceil_pct"
const val PREF_FLOATING_OPACITY = "floating_opacity_pct"
private const val PREF_VOICE_FIRST = "voice_first"
const val PREF_VOICE_BUTTON_OPACITY = "voice_button_opacity_pct"
const val PREF_LANDSCAPE_OPACITY = "landscape_opacity_pct"
val LANDSCAPE_CEIL_RANGE = 40..100
val KEYBOARD_OPACITY_RANGE = 10..100

fun readLandscapeSafeArea(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_LANDSCAPE_SAFE_AREA, true)

fun readLandscapeCeilPct(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_LANDSCAPE_CEIL_PCT, 60)
        .let { if (it in LANDSCAPE_CEIL_RANGE) it else 60 }

/** #H 物理键盘形态档（design hardware-keyboard.md §7）：candidates
 *  （仅候选条，默认）/ full（完整键盘，即既有恒显行为）/ follow（跟随
 *  系统硬键盘判定）。非法值回默认。 */
private const val PREF_HWKB_FORM = "feelime_hwkb_form"
private val HWKB_FORMS = setOf("candidates", "full", "follow")

fun readHwkbForm(context: Context): String =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getString(PREF_HWKB_FORM, "candidates")
        ?.let { if (it in HWKB_FORMS) it else "candidates" } ?: "candidates"

/** #H 快捷切换策略（codex 双拼事故二轮定案）：follow=当前键盘↔英文
 *  （新默认，英文侧返回最近成功使用的非英文键盘 quickReturnMode）；
 *  fixed=沿用用户自定义固定配对（存量语义）。非法值回 follow。 */
private const val PREF_QUICK_SWITCH_POLICY = "feelime_quick_switch_policy"
private val QUICK_SWITCH_POLICIES = setOf("follow", "fixed")

fun readQuickSwitchPolicy(context: Context): String =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getString(PREF_QUICK_SWITCH_POLICY, "fixed")
        ?.let { if (it in QUICK_SWITCH_POLICIES) it else "fixed" } ?: "fixed"

/** #H 返回键盘记忆（follow 策略）：最近一次成功落地的非英文键盘。
 *  仅在引擎 READY 成功应用时由 service 写入（LOADING/降级/密码框强制
 *  Direct/被拒切换都不写——codex 二轮 §2.3 生命周期）。默认全拼。 */
private const val PREF_QUICK_RETURN_MODE = "feelime_quick_return_mode"
private val QUICK_RETURN_MODES = setOf(
    "pinyin", "double-pinyin", "flypy", "t9", "stroke", "handwriting",
    "french", "russian", "japanese",
)

private fun quickReturnValid(context: Context, mode: String): Boolean =
    mode in QUICK_RETURN_MODES ||
        (mode.startsWith("addon:") &&
            com.feelime.ime.engine.KeyboardAddonStore.find(
                context, mode.removePrefix("addon:"),
            ) != null)

fun readQuickReturnMode(context: Context): String =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getString(PREF_QUICK_RETURN_MODE, "pinyin")
        ?.takeIf { quickReturnValid(context, it) } ?: "pinyin"

fun writeQuickReturnMode(context: Context, mode: String): Boolean {
    if (!quickReturnValid(context, mode)) return false
    return context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .edit().putString(PREF_QUICK_RETURN_MODE, mode).commit()
}

private fun readKeyboardOpacity(context: Context, key: String): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(key, 100)
        .let { if (it in KEYBOARD_OPACITY_RANGE) it else 100 }

fun readLandscapeOpacity(context: Context) = readKeyboardOpacity(context, PREF_LANDSCAPE_OPACITY)
fun readFloatingOpacity(context: Context) = readKeyboardOpacity(context, PREF_FLOATING_OPACITY)
fun readVoiceButtonOpacity(context: Context) = readKeyboardOpacity(context, PREF_VOICE_BUTTON_OPACITY)

fun readKeyBubble(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_KEY_BUBBLE, false)

fun readVoiceFirst(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_VOICE_FIRST, false)

fun readKeyShadow(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_KEY_SHADOW, true)

fun readPinyinLowercase(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_PINYIN_LOWERCASE, false)

/** #89：默认 false——组词中切换保持 1.4.5 及之前行为，开启才拦误触。 */
fun readCnEnComposingGuard(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_CN_EN_COMPOSING_GUARD, false)

/** #103 空格横滑移拼音光标：验收通过后默认开（2026-11-13）。
 *  只有用户在设置里显式关过才会写进 pref 的 false——老用户没动过开关
 *  的一律拿到新默认，手动关过的保持关。 */
fun readPreeditScrub(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_PREEDIT_SCRUB, true)

/** 底行符号/数字分键（#113，默认关）。 */
fun readBottomSymSplit(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_BOTTOM_SYM_SPLIT, false)


/** 键盘高度（竖屏存值；pref 物理px，对外统一转 CSS px；0=默认）。 */
fun readKbHeightPortrait(context: Context): Int {
    val physical = context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(KB_HEIGHT_PORTRAIT_KEY, 0)
    if (physical <= 0) return 0
    val density = context.resources.displayMetrics.density
    return Math.round(physical / density)
}

/** 竖屏高度滑块边界（CSS px，与 FeelimeService.setKeyboardHeight 的
 *  clamp 同源：min 226（round-6 起竖屏内容下限，含手写 chrome+96；
 *  旧值 210 低于 native 钳制，滑杆 210~225 会被暗改到 226——滑杆
 *  读数与键盘实际高度对不上），max 竖屏可用高度 45%）。 */
fun readKbHeightBounds(context: Context): Pair<Int, Int> {
    val metrics = context.resources.displayMetrics
    val min = 226
    val max = ((metrics.heightPixels * 45 / 100) / metrics.density).toInt()
    return Pair(min, maxOf(min, max))
}

/** 设置页左上角 logo：用应用本身的 launcher 图标（adaptive icon 也能
 *  画出背景+前景），编码一次缓存——icon 不随状态变化。 */
private var cachedAppIconDataUri: String? = null

fun appIconDataUri(context: Context): String {
    cachedAppIconDataUri?.let { return it }
    return try {
        val drawable = context.packageManager.getApplicationIcon(context.packageName)
        val size = 96
        val bitmap = android.graphics.Bitmap.createBitmap(
            size, size, android.graphics.Bitmap.Config.ARGB_8888,
        )
        val canvas = android.graphics.Canvas(bitmap)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        val bytes = java.io.ByteArrayOutputStream().use { output ->
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, output)
            output.toByteArray()
        }
        bitmap.recycle()
        ("data:image/png;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP))
            .also { cachedAppIconDataUri = it }
    } catch (error: Exception) {
        Log.w("FeelimeBridge", "appIcon encode failed: ${error.message}")
        ""
    }
}

/** 三态主题（外观页写、键盘 hello 读回应用；键盘侧改动经 pushStores
 *  回写此 pref，保持单一事实源）。 */
const val PREF_THEME_MODE = "theme_mode"

fun readThemeMode(context: Context): String =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getString(PREF_THEME_MODE, "") ?: ""

/** #31 预置色调：键盘 accent 三件套的风格包（设置页外观卡「键盘
 *  色调」，键盘侧 html[data-preset] 应用）。classic=默认绿。 */
const val PREF_THEME_PRESET = "theme_preset"
val THEME_PRESETS = listOf("classic", "ocean", "violet", "amber", "sakura", "teal")

fun readThemePreset(context: Context): String {
    val saved = context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getString(PREF_THEME_PRESET, "") ?: ""
    return if (saved in THEME_PRESETS) saved else "classic"
}

/** #31 色相滑条（预置之上的自定义色相）：-1=未自定义（按预置/默认），
 *  0..360=键盘内联 --kb-hue，全套令牌（键帽/面板/背景/accent）由 CSS
 *  hsl 派生。设置页松手写入 + 广播，键盘 hello 读回应用。 */
const val PREF_THEME_HUE = "theme_hue"
const val PREF_THEME_SAT = "theme_sat"

fun readThemeHue(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_THEME_HUE, -1)
        .takeIf { it in -1..360 } ?: -1

/** 饱和度缩放（黑白灰滑块，用户验收二轮）：100=全彩默认，0=纯灰度。
 *  键盘 CSS 侧 --kb-sat = 值/100，乘在各表面的设计饱和度上。 */
const val PREF_ENGLISH_POS = "english_pos"

/** #29 英文词候选位置：-1=auto（无音节冲突第 1、冲突第 3），1/3/5 固定。
 *  渲染层重排（rime stabledb 权重不参与组间排序，位置只能键盘侧做）。 */
fun readEnglishPos(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_ENGLISH_POS, -1)
        .takeIf { it == -1 || it == 1 || it == 3 || it == 5 } ?: -1

const val PREF_KEY_HUE = "key_hue"
const val PREF_KEY_SAT = "key_sat"

/** 皮肤双组（用户验收四轮）：键面独立的色调/饱和度，-1=未自定义
 *  （继承背景组）。饱和度继承也曾用 100 当标记，但那样「灰背景+全彩
 *  键面」无法表达（codex P1），统一改为 -1 显式标记。 */
fun readKeyHue(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_KEY_HUE, -1)
        .takeIf { it in -1..360 } ?: -1

fun readKeySat(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_KEY_SAT, -1)
        .takeIf { it in -1..100 } ?: -1

fun readThemeSat(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_THEME_SAT, 100)
        .takeIf { it in 0..100 } ?: 100

/** #61 亮度偏移（色号编辑的主维度，中间态方案）：offset 直接加在各
 *  表面色的设计 l 上（组内同向、层次近似保持），0=无偏移。范围
 *  [-50,50]；「选不了亮色」的根因就是 l 不可控。 */
const val PREF_THEME_L = "theme_l"
const val PREF_KEY_L = "key_l"

fun readThemeL(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_THEME_L, 0)
        .takeIf { it in -50..50 } ?: 0

/** key_l 的 -1=跟随键盘组（跟随=整原色 H/S/L，三轮 codex 方案 e）。 */
fun readKeyL(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_KEY_L, 0)
        .takeIf { it == -1 || it in -50..50 } ?: 0

/** 背景图片（亮/暗各一组）：设置页压缩到 ≤720px 宽 JPEG 后经桥写入。
 *  variant 只认 light/dark；「无」= 删文件。src 记录来源供设置页回显。 */
fun isValidBgVariant(variant: String): Boolean = variant == "light" || variant == "dark"

fun bgImageFile(context: Context, variant: String): File =
    File(context.filesDir, "bg_image_$variant.jpg")

fun readBgImageSource(context: Context, variant: String): String =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getString("bg_image_${variant}_src", "") ?: ""
        ?: ""

/** 键盘侧偏好读取（非法持久值回落默认）；设置页 state 与 IME hello 共用。 */
fun readBottomPadPortraitDp(context: Context): Int =
    readBottomPadDpForKey(context, PREF_BOTTOM_PAD_DP_PORTRAIT)

fun readBottomPadLandscapeDp(context: Context): Int =
    readBottomPadDpForKey(context, PREF_BOTTOM_PAD_DP_LANDSCAPE)

/** IME hello 用：按当前显示方向取值（IME context 的 configuration 跟随方向）。 */
fun readBottomPadDp(context: Context): Int =
    if (context.resources.configuration.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    ) readBottomPadLandscapeDp(context) else readBottomPadPortraitDp(context)

private fun readBottomPadDpForKey(context: Context, key: String): Int {
    val prefs = context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
    val legacy = prefs.getInt(PREF_BOTTOM_PAD_DP, 0)
        .takeIf { it in BOTTOM_PAD_STEPS } ?: 0
    return prefs.getInt(key, Int.MIN_VALUE)
        .takeIf { it in BOTTOM_PAD_STEPS } ?: legacy
}

fun readFeelScrubSpeed(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_FEEL_SCRUB_SPEED, 3)
        .takeIf { it in 1..5 }
        ?: 3

fun readFeelHoldMs(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_FEEL_HOLD_MS, 350)
        .takeIf { it in FEEL_HOLD_STEPS }
        ?: 350

fun readFeelPopupSnap(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_FEEL_POPUP_SNAP, 1)
        .takeIf { it in 0..2 }
        ?: 1

/** 候选字号：80-150 连续百分比滑杆（issue #42）。旧档位 0/1/2
 *  读侧一次性映射（100/120/135），无数据迁移。 */
val CANDIDATE_FONT_RANGE = 80..150

fun readCandidateFont(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_CANDIDATE_FONT, 100)
        .let {
            when (it) {
                0 -> 100
                1 -> 120
                2 -> 135
                in CANDIDATE_FONT_RANGE -> it
                else -> 100
            }
        }

/** 键帽字号（issue #70）：无旧档位迁移，越界值一律回默认 100。
 *  下限 50（用户验收裁定）：50% 仍可读，且远低于角标让位线，纯缩小无碰撞。 */
val KEYCAP_FONT_RANGE = 50..150

fun readKeycapFont(context: Context): Int =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getInt(PREF_KEYCAP_FONT, 100)
        .takeIf { it in KEYCAP_FONT_RANGE } ?: 100

/** 中文联想开关（docs/design/association.md）：默认关。 */
const val PREF_ASSOCIATION = "association_on"

fun readAssociation(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_ASSOCIATION, false)

/** 联想让位态退格清联想（issue #46）：默认关——退格照旧删字符，
 *  开启后退格在联想让位态等效 ×（清联想恢复工具栏）。 */
const val PREF_BACKSPACE_ASSOC = "backspace_assoc_on"

fun readBackspaceAssoc(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_BACKSPACE_ASSOC, false)

/** 万象拼音 / 键功能引导（issue #45）：默认关——'/' 直发上屏；开启后
 *  拼音/双拼下 '/' 走按键通道进引擎，/sj /ri 等功能引导可触发。 */
const val PREF_WX_SLASH = "wx_slash_on"

fun readWxSlash(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_WX_SLASH, false)

/** 日期时间快捷候选开关（issue #22，验收反馈）：默认开——date/time/
 *  week 动态候选不是人人都用，设置里可整体关掉。 */
const val PREF_DYNAMIC_DATETIME = "dynamic_datetime_on"

fun readDynamicDateTime(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_DYNAMIC_DATETIME, true)

/** 按键反馈开关（issue #5 问题 2，借鉴 WeType「按键效果」）：
 * 声音/触感各自独立，默认都关。 */
const val PREF_KEY_SOUND = "key_sound_on"
const val PREF_KEY_HAPTIC = "key_haptic_on"

fun readKeySoundEnabled(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_KEY_SOUND, false)

/** #30-2 按键音效风格：default=系统哔声（ToneGenerator）、keypress=
 *  系统键击效果音、custom=用户文件（filesDir/key-sound/custom.*）。 */
const val PREF_KEY_SOUND_STYLE = "key_sound_style"
const val PREF_KEY_SOUND_NAME = "key_sound_custom_name"
const val KEY_SOUND_STYLE_DEFAULT = "default"
const val KEY_SOUND_STYLE_KEYPRESS = "keypress"
const val KEY_SOUND_STYLE_CUSTOM = "custom"
private const val KEY_SOUND_MAX_BYTES = 2 * 1024 * 1024

fun keySoundStyle(context: Context): String {
    val prefs = context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
    val style = prefs.getString(PREF_KEY_SOUND_STYLE, KEY_SOUND_STYLE_DEFAULT) ?: KEY_SOUND_STYLE_DEFAULT
    // custom 但文件已丢（备份恢复/清理）：回退默认，不悬空。
    if (style == KEY_SOUND_STYLE_CUSTOM && !keySoundFile(context).isFile) return KEY_SOUND_STYLE_DEFAULT
    return style
}

fun keySoundFile(context: Context): java.io.File =
    java.io.File(java.io.File(context.filesDir, "key-sound"), "custom")

fun keySoundName(context: Context): String =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getString(PREF_KEY_SOUND_NAME, "") ?: ""

fun readKeyHapticEnabled(context: Context): Boolean =
    context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        .getBoolean(PREF_KEY_HAPTIC, false)

/** The full-settings WebView bridge (design §6.2).
 *
 * Same handshake as the IME bridge (design §5.3): the activity mints a
 * per-page-load token, pushes it through onBridgeHello, and every call must
 * carry it back ([guarded]). State changes travel as ONE full-state push
 * (window.FeelimeSettings.onEvent({type:"state",...})) - the page is small
 * enough that diffing is not worth the bug surface.
 *
 * Custom keyboard rows (design §15): the settings page edits the same table the
 * IME uses. The store moved to native prefs ([CustomKeysStore]) - the IME
 * WebView mirrors it through its own bridge (FeelimeService.ImeBridge), so
 * both WebViews share one source of truth like clipboard/favorites.
 *
 * The clipboard/favorites management moved out of this page
 * (keyboard panel only), so their stores/entries live solely in
 * FeelimeService.ImeBridge now. */
class SettingsBridge(
    private val context: Context,
    private val host: Host,
) {
    interface Host {
        /** Push a JS event; implementations must marshal to the UI thread
         * and call through to WebView.evaluateJavascript. */
        fun evaluate(script: String)
        fun requestMicPermission()
        fun showImeEnableSettings()
        fun showImePicker()
        fun hideKeyboard() = Unit
        /** 页面 JS 完全就绪（ready ping）——tile 深链的锚定路由在这个
         *  时机重放一次：冷启动 WebView 加载慢时 onPageFinished 后的
         *  轮询窗口可能在 JS 就绪前耗尽（用户实测「第一次只到首页，
         *  第二次才定位」的根因）。 */
        fun onSettingsPageReady() = Unit
        /** Launch ACTION_OPEN_DOCUMENT for a verified model archive. */
        fun openModelDocument(modelId: String)
        /** Launch ACTION_OPEN_DOCUMENT for a local keyboard ZIP package. */
        fun openKeyboardDocument() = Unit
        /** Launch ACTION_OPEN_DOCUMENT for a loadable keyboard package. */
        fun openKeyboardAddonDocument() = Unit
        /** Launch ACTION_OPEN_DOCUMENT for a rime .dict.yaml lexicon import. */
        fun openDictDocument() = Unit
        /** Launch ACTION_OPEN_DOCUMENT for a custom key sound file (#30-2). */
        fun openKeySoundDocument() = Unit
        /** Launch ACTION_OPEN_DOCUMENT for the user keyboard font (#70). */
        fun openFontDocument() = Unit
        /** Launch ACTION_OPEN_DOCUMENT for a base dictionary (.dict.yaml). */
        fun openBaseDictDocument() = Unit
        /** Launch ACTION_OPEN_DOCUMENT for a shape-code table (#20). */
        fun openFlypyDocument() = Unit
        /** Launch ACTION_CREATE_DOCUMENT for the userdata backup (userdata.md §1). */
        fun createBackupDocument() = Unit
        /** Launch ACTION_CREATE_DOCUMENT for an exported AI keyboard ZIP.
         *  operationId 由 Activity 保存并在回调时带回，防止进程重建后
         *  旧选择器写入另一块键盘的导出。 */
        fun createKeyboardDraftDocument(name: String, operationId: String) = Unit
        /** Launch ACTION_OPEN_DOCUMENT for a userdata backup file. */
        fun openBackupDocument() = Unit
        fun addImeShortcut() = Unit
        fun addImeTile() = Unit
        fun onSettingsChanged()
    }

    @Volatile var pageToken: String = ""

    /** #85：本 bridge 所属设置实例的通道代际（SetupActivity 注册时打
     *  上；-1=未注册，上报全部 no-op——迟到上报不覆盖新实例）。 */
    @Volatile var channelGeneration: Int = -1

    /** The page reports whether a sub-page is open so the
     * shell's BACK callback returns home first instead of finishing
     * (design §6.2). */
    @Volatile var onSubPage: Boolean = false

    /** 当前子页的父页（页面 ‹ data-back 上报；系统 BACK 的返回目标）。 */
    @Volatile var subPageParent: String = "home"
    /** 当前子页名（"home"/"input"/"phrases"/…），BACK 逐级返回用。 */
    @Volatile var subPageName: String = "home"

    private val modelStore = ModelStore(context)
    private val customKeysStore = CustomKeysStore(context)
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "feelime-settings") }
    private val accelWorker = Executors.newSingleThreadExecutor { task -> Thread(task, "feelime-accel-probe") }
    private val backgroundImages = BackgroundImageStore.requests.session()
    private val uiPreferences = UiLanguage.preferences(context)
    private val modelDownloadGate = ModelDownloadConsentGate()

    /** 签名不符但用户可能要装的包（§3 pending/confirm 状态机，
     * 仿 modelDownloadGate；只活在本进程内存，页面刷新即弃）。
     * bytes/id/sha256= 钉扎三者一体发布、一体取走：bridge binder 线程与
     * 安装 worker 并发，拆散字段会让确认绑错包或丢钉扎。 */
    private class PendingKeyboardInstall(
        val bytes: ByteArray,
        val id: String,
        val pin: String?,
    )

    private val pendingLock = Any()
    private var pendingKeyboardInstall: PendingKeyboardInstall? = null
    private val lifecycleLock = Any()
    @Volatile private var closed = false
    private var modelDownloadNetwork: ModelDownloadNetwork? = null
    private var downloadingModel: ModelSpec? = null

    /** 一次「整套下载」（[DefaultModelSet] / [XasrModelSet]）：还没开跑的
     *  成员、总进度、贯穿整轮的会话。已下完的成员按各自的下载大小计入
     *  doneBytes，页面只看到一个进度条。流量确认只做一次；中途换网由
     *  [ModelDownloadNetwork.check] 拦下整轮（见 finishModelDownload）。 */
    private class ModelSetDownload(val id: String, val queue: ArrayDeque<ModelSpec>, val totalBytes: Long, val session: ModelDownloadNetwork) {
        var doneBytes = 0L
    }
    private var modelSetDownload: ModelSetDownload? = null

    /**
     * The settings page can stay open while another surface changes the
     * language preference.  Re-push both the shell hello (theme/language) and
     * the full state so the current page redraws immediately.
     */
    private val uiLanguageListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == UiLanguage.KEY_CHOICE && !closed) {
            host.onSettingsChanged()
            pushState()
        }
    }

    /** The engine records a XASR load failure, or which engine the last
     *  recording really ran, from the ASR worker while this page may be open
     *  elsewhere (its own input test): re-push, so the engine hint, the
     *  "last recording used" line and the hotwords field say which engine is
     *  in effect when the user navigates back within the page. */
    private val asrStateListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AsrSettings.KEY_ENGINE_LOAD_FAILURE || key == AsrSettings.KEY_LAST_ENGINE) {
            if (!closed) pushState()
        }
    }

    /** 词表被别的入口改写（备份恢复后的重派生广播）：设置页若开着，
     *  重推 state——页面的 phraseItems 是全量重发语义的镜像副本，不刷
     *  新的话下一次保存会把旧副本写回去（恢复竞态，review P1）。 */
    private val customPhrasesListener = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: android.content.Intent?) {
            if (intent?.action != ACTION_CUSTOM_PHRASES_CHANGED || closed) return
            pushState()
        }
    }

    /** 随包键盘 seed / 其他入口改了键盘列表：设置页开着时要重推
     *  state，否则安装卡/列表停在旧快照（外挂行不出现）。 */
    private val keyboardPrefsListener = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: android.content.Intent?) {
            if (intent?.action != ACTION_KEYBOARD_PREFS_CHANGED || closed) return
            pushState()
        }
    }

    init {
        uiPreferences.registerOnSharedPreferenceChangeListener(uiLanguageListener)
        asrPrefs().registerOnSharedPreferenceChangeListener(asrStateListener)
        androidx.core.content.ContextCompat.registerReceiver(
            context,
            customPhrasesListener,
            android.content.IntentFilter(ACTION_CUSTOM_PHRASES_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        androidx.core.content.ContextCompat.registerReceiver(
            context,
            keyboardPrefsListener,
            android.content.IntentFilter(ACTION_KEYBOARD_PREFS_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /** The store fires a callback per 64 KB chunk - forward only
     * whole-percent steps (and the terminal states) so the WebView gets one
     * evaluate per percent instead of hundreds per second. */
    private val lastPercent = java.util.concurrent.atomic.AtomicInteger(-1)

    /** [member] 非空 = 整套下载里正在下的那一件的名字：页面只看一个进度
     *  条，靠它点名。放在事件里带上，页面就不用拿可能是旧的状态去猜。 */
    private fun pushModelProgress(id: String, doneBytes: Long, totalBytes: Long, member: String) {
        if (closed) return
        val percent = if (totalBytes > 0) ((doneBytes * 100) / totalBytes).toInt() else 0
        if (lastPercent.getAndSet(percent) == percent) return
        pushEvent(
            JSONObject()
                .put("type", "modelProgress")
                .put("id", id)
                .put("percent", percent)
                .put("doneBytes", doneBytes)
                .put("totalBytes", totalBytes)
                .put("member", member),
        )
    }

    private val modelListener = object : ModelStore.Listener {
        override fun onProgress(modelId: String, doneBytes: Long, totalBytes: Long) =
            pushModelProgress(modelId, doneBytes, totalBytes, "")

        override fun onFinished(modelId: String, state: ModelStore.State, error: String?) {
            if (closed) return
            lastPercent.set(-1)
            if (!error.isNullOrBlank()) {
                val saved = modelStore.lastDownloadError(modelId)
                pushModelError(
                    modelId,
                    saved?.code ?: "MODEL_DOWNLOAD_FAILED",
                    saved?.detail ?: error,
                )
            }
            pushState()
            if (error.isNullOrBlank()) notifyModelsChanged()
        }

        override fun onStatus(modelId: String, status: String) {
            if (closed) return
            pushEvent(
                JSONObject()
                    .put("type", "modelImportStatus")
                    .put("id", modelId)
                    .put("status", status),
            )
        }
    }

    fun release() = synchronized(lifecycleLock) {
        if (closed) return
        backgroundImages.close()
        // 关门与占槽同一临界区：release 先到则新请求得到明确终态，
        // 请求先到则被这里取消；不会留下没人释放的在途槽。
        synchronized(agentCommitLock) {
            closed = true
            // 只取消本桥发起的请求；Activity 重建后新桥的在途请求不能被旧桥误杀。
            agentOwnedRequest?.let { owned ->
                agentCancelled[owned] = true
                agentCommitted.remove(owned)
                val current = agentInFlight.get()
                if (current == owned) agentInFlight.compareAndSet(current, null)
                agentConnection.get()?.takeIf { it.requestId == owned }?.let {
                    if (agentConnection.compareAndSet(it, null)) it.conn.disconnect()
                }
                agentOwnedRequest = null
            }
        }
        uiPreferences.unregisterOnSharedPreferenceChangeListener(uiLanguageListener)
        asrPrefs().unregisterOnSharedPreferenceChangeListener(asrStateListener)
        runCatching { context.unregisterReceiver(customPhrasesListener) }
        runCatching { context.unregisterReceiver(keyboardPrefsListener) }
        modelDownloadGate.cancelPending()
        invalidatePendingInstall()
        modelDownloadNetwork?.close()
        modelDownloadNetwork = null
        modelSetDownload = null
        modelStore.release()
        appUpdate.close()
        releaseProbes.values.forEach { it.cancel() }
        worker.shutdown()
        accelWorker.shutdown()
    }

    // ---- push -----------------------------------------------------------

    /** Passthrough for the shell (hello push lands after onPageFinished). */
    fun evaluate(script: String) {
        if (closed) return
        runCatching { host.evaluate(script) }
            .onFailure { Log.w(TAG, "settings evaluate failed", it) }
    }

    /** Full state snapshot; also the ready-time payload. */
    fun pushState() {
        // A guarded handler can still run after release() (bridge
        // callback racing onDestroy) - a rejected execute must not crash.
        runCatching { worker.execute { pushStateSync() } }
            .onFailure { Log.w(TAG, "settings state push after release", it) }
    }

    private fun pushStateSync() {
        if (closed) return
        val payload = runCatching { stateJson() }
            .onFailure { Log.w(TAG, "settings state build failed", it) }
            .getOrNull() ?: return
        // release() may race the state build.  Do not enqueue a host callback
        // after the bridge has been closed; the Activity also guards its UI
        // runnable for the remaining check-to-post race.
        if (closed) return
        runCatching { host.evaluate("window.FeelimeSettings && window.FeelimeSettings.onEvent($payload)") }
            .onFailure { Log.w(TAG, "settings state push failed", it) }
    }

    private fun pushEvent(payload: JSONObject) {
        if (closed) return
        runCatching { host.evaluate("window.FeelimeSettings && window.FeelimeSettings.onEvent($payload)") }
            .onFailure { Log.w(TAG, "settings event push failed", it) }
    }

    fun stateJson(): String {
        // 只读快照：恢复流程会在后台换 rime-user 目录，这里的读取若走
        // 带种子/迁移的 load()，可能把默认表写进刚换入的目录。
        val phraseState = com.feelime.ime.engine.CustomPhraseStore.snapshot(context)
        val prefs = context.getSharedPreferences("keyboard_update", Context.MODE_PRIVATE)
        val sourcePreferenceSet = prefs.contains(KeyboardStore.STATE_SOURCE_URL)
        val savedSource = prefs.getString(KeyboardStore.STATE_SOURCE_URL, "") ?: ""
        val sourceMode = when {
            !sourcePreferenceSet -> "default"
            savedSource.isBlank() -> "disabled"
            else -> "custom"
        }
        val source = if (sourcePreferenceSet) savedSource else DEFAULT_GITHUB_SOURCE
        val active = KeyboardUpdateCenter.activeKeyboard(context)
        val state = JSONObject()
            .put("theme", themeName())
            .put("channel", if (BuildConfig.PLAY_DISTRIBUTION) "play" else "direct")
            // Keep the distribution capability explicit for settings UI
            // actions.  The channel string remains for older pages, while
            // new pages can show the app-update entry without inferring it.
            .put("playDistribution", BuildConfig.PLAY_DISTRIBUTION)
            .put("fullModels", modelStore.hasBundledFinalModel)
            .put("inAppUpdate", !BuildConfig.PLAY_DISTRIBUTION && context.packageName == "com.feelime.ime")
            .put("modelBackend", modelStore.modelBackend().value)
            .put("modelDownloadSource", JSONObject().apply {
                val source = modelStore.modelDownloadSource(xasrSelected())
                put("mode", source.source.value)
                put("customBase", source.customBase)
                put("active", modelStore.activeDownloadSource ?: "")
            })
            .put("modelSourceSpeed", speedState())
            // Stable protocol values; the page resolves labels from these
            // codes and never infers UI language from the input mode.
            .put("uiLanguage", UiLanguage.choice(context))
            .put("uiLocale", UiLanguage.locale(context))
            .put("ime", JSONObject()
                .put("enabled", hostEnabled())
                .put("isDefault", hostIsDefaultIme()))
            .put("mic", JSONObject().put("granted", micGranted()))
            // #41 字数统计：今日/累计上屏 code point 数（关于页展示）。
            .put("inputStats", JSONObject().apply {
                val (today, total) = InputStats.snapshot(context)
                put("today", today)
                put("total", total)
            })
            .put("japaneseDictionary", japaneseDictionaryStatus())
            .put("japaneseCustomAvailable", modelStore.modelDownloadSource().source == ModelDownloadSource.CUSTOM)
            .put("japanesePartialBytes", japanesePartialBytes())
            .put("japaneseSources", JSONArray(EngineDataStore.japaneseModel(context)?.sources?.keys.orEmpty()))
            .put("feelimeOnly", BuildConfig.FEELIME_ONLY)
            .put("pinyinEngine", com.feelime.ime.engine.PinyinBackend.current(context))
            .put("inferenceAccel", com.feelime.ime.accel.InferenceAccelerator.state(context).toJson())
            .put("inferenceAccelRunning", com.feelime.ime.accel.InferenceAccelerator.isBenchmarkRunning())
            .put("contextRerank", com.feelime.ime.engine.ContextRerankStore.statusJson(context))
            .put("domainDicts", com.feelime.ime.engine.DomainDictStore.statusJson(context))
            .put("dpScheme", com.feelime.ime.engine.DoublePinyinScheme.resolve(context))
            .put("spaceHoldTap", readSpaceHoldTap(context))
            .put("spaceHoldText", readSpaceHoldText(context))
            .put("voiceOnSpace", readVoiceOnSpace(context))
            .put("keySoundVolume", readKeySoundVolume(context))
            .put("keyHapticStrength", readKeyHapticStrength(context))
            // 设备能力：无幅度马达的机型强度档按时长近似（hint 说明）。
            .put("keyHapticAmplitude", hapticAmplitudeSupported())
            .put("fuzzyPinyinMask", com.feelime.ime.engine.FuzzyPinyin.mask(context))
            .put("baseDict", com.feelime.ime.engine.BaseDictInstaller.statusJson(context))
            .put("customPhrases", JSONObject().apply {
                val state = phraseState
                put("enabled", state.enabled)
                put("englishEnabled", state.englishEnabled)
                put("items", JSONArray().apply {
                    state.items.forEach { (text, code) ->
                        put(JSONObject().put("text", text).put("code", code))
                    }
                })
                put("importedCount", state.imported.size)
                put("symbolRanks", JSONObject().apply {
                    state.symbolRanks.forEach { (text, rank) -> put(text, rank) }
                })
                // #107 全词面 rank 词面集合（声明表导入），设置页表单
                // 回显不消费，仅随 state 透传。
                put("rankAll", JSONArray().apply { state.rankAll.forEach { put(it) } })
                put("symbolFreqSort", state.symbolFreqSort)
            })
            .put("userWords", JSONArray().apply {
                phraseState.user.forEach { (text, code) ->
                    put(JSONObject().put("text", text).put("code", code))
                }
            })
            .put("associationOn", readAssociation(context))
            .put("backspaceAssocOn", readBackspaceAssoc(context))
            .put("wxSlashOn", readWxSlash(context))
            .put("dynamicDateTimeOn", readDynamicDateTime(context))
            .put("keySound", readKeySoundEnabled(context))
            .put("keySoundStyle", keySoundStyle(context))
            .put("keySoundName", keySoundName(context))
            .put("keyHaptic", readKeyHapticEnabled(context))
            .put("bottomPadPortrait", readBottomPadPortraitDp(context))
            .put("bottomPadLandscape", readBottomPadLandscapeDp(context))
            .put("scrubSpeed", readFeelScrubSpeed(context))
            .put("holdMs", readFeelHoldMs(context))
            .put("popupSnap", readFeelPopupSnap(context))
            .put("candidateFont", readCandidateFont(context))
            .put("keycapFont", readKeycapFont(context))
            // 用户键盘字体（issue #70）：digest 空串 = 未导入/丢失（键盘
            // 页回落系统字体栈）；name 只用于设置页展示。
            .put("userFont", JSONObject().apply {
                val font = KeyboardFontStore.current(context)
                put("digest", font?.digest ?: "")
                put("name", font?.name ?: "")
            })
            .put("preeditFont", readPreeditFont(context))
            .put("preeditBold", readPreeditBold(context))
            .put("oneHand", readOneHand(context))
            .put("oneHandPad", readOneHandPad(context))
            .put("oneHandSide", readOneHandSide(context))
            .put("sideContent", readSideContent(context))
            .put("bgImageLight", BackgroundImageStore.url(context, "light"))
            .put("bgImageDark", BackgroundImageStore.url(context, "dark"))
            .put("bgImageLightSource", readBgImageSource(context, "light"))
            .put("bgImageDarkSource", readBgImageSource(context, "dark"))
            .put("keyOpacity", readKeyOpacity(context))
            .put("landscapeSafeArea", if (readLandscapeSafeArea(context)) 1 else 0)
            .put("landscapeCeil", readLandscapeCeilPct(context))
            .put("hwkbForm", readHwkbForm(context))
            .put("quickSwitchPolicy", readQuickSwitchPolicy(context))
            .put("quickReturnMode", readQuickReturnMode(context))
            .put("landscapeOpacity", readLandscapeOpacity(context))
            .put("floatingOpacity", readFloatingOpacity(context))
            .put("voiceFirst", readVoiceFirst(context))
            .put("voiceButtonOpacity", readVoiceButtonOpacity(context))
            .put("keyBubble", readKeyBubble(context))
            .put("keyShadow", readKeyShadow(context))
            .put("pinyinLowercase", readPinyinLowercase(context))
            .put("pairedSymbols", readPairedSymbols(context))
            .put("pairedCn", readPairedSymbolsCn(context))
            .put("pairedEn", readPairedSymbolsEn(context))
            .put("cnEnComposingGuard", readCnEnComposingGuard(context))
            .put("preeditScrub", readPreeditScrub(context))
            .put("bottomSymSplit", readBottomSymSplit(context))
            .apply { InputExperiencePrefs.writeState(this, context) }
            .put("voiceReadyHaptic", readVoiceReadyHapticEnabled(context))
            .put("bubbleLinger", readBubbleLinger(context))
            .put("toastMs", readToastMs(context))
            // 验收 2026-09-24：state push 漏 flickSwap，设置页回显恒 false，
            // 点开开关后 pushState 一到就弹回——「开了看不出开」。
            .put("flickSwap", readFlickSwap(context))
            .put("doubleShiftLock", readDoubleShiftLock(context))
            .put("themeMode", readThemeMode(context))
            .put("themePreset", readThemePreset(context))
            .put("themeHue", readThemeHue(context))
            .put("themeSat", readThemeSat(context))
            .put("englishPos", readEnglishPos(context))
            .put("keyHue", readKeyHue(context))
            .put("keySat", readKeySat(context))
            .put("themeL", readThemeL(context))
            .put("keyL", readKeyL(context))
            .put("kbHeightPortrait", readKbHeightPortrait(context))
            .apply {
                val (min, max) = readKbHeightBounds(context)
                put("kbHeightMin", min)
                put("kbHeightMax", max)
            }
            .put("toolbarLayout", readToolbarLayout(context))
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("keyboardVersion", keyboardVersion())
            .put("diagnosticsOn", Diagnostics.enabled(context))
            .put("device", JSONObject()
                .put("manufacturer", Build.MANUFACTURER)
                .put("model", Build.MODEL)
                .put("release", Build.VERSION.RELEASE)
                .put("sdkInt", Build.VERSION.SDK_INT))
            .put("models", modelsJson())
            .put("asr", JSONObject()
                .put("stripPeriod", asrPrefs().getBoolean(AsrSettings.KEY_STRIP_FINAL_PERIOD, true))
                .put("compactSingleLetters", AsrSettings.compactSingleLetters(context))
                .put("itn", asrPrefs().getBoolean(AsrSettings.KEY_ITN, false))
                .put("itnForceAll", AsrSettings.itnForceAll(context))
                .put("idleUnload", asrPrefs().getBoolean(AsrSettings.KEY_IDLE_UNLOAD, false))
                .put("echoCancellation", AsrSettings.echoCancellation(context))
                .put("hotwords", asrPrefs().getString(AsrSettings.KEY_HOTWORDS, "") ?: "")
                .put("hotwordsEnabled", asrPrefs().getBoolean(AsrSettings.KEY_HOTWORDS_ENABLED, true))
                .put("modeSelection", asrPrefs().getString(AsrSettings.KEY_RECOGNITION_MODE, "auto") ?: "auto")
                // engine = saved choice; mode = how a recording runs (which
                // models to load). engineReady = every XASR role the mode
                // needs is present (the same lookup AsrModelSnapshot
                // .effectiveEngine() uses to decide the fallback);
                // engineLoadFailed = they are present but the engine fell
                // back to DEFAULT at load (AsrEngine records it). Together
                // they say which engine the next recording really runs.
                .put("engine", AsrEngineKind.fromValue(asrPrefs().getString(AsrSettings.KEY_ENGINE, null)).value)
                .put("tinyLanguage", tinyLanguage())
                .put("tinyStreaming", asrPrefs().getBoolean(AsrSettings.KEY_TINY_STREAMING, false))
                .put("tinySource", asrPrefs().getString(AsrSettings.KEY_TINY_SOURCE, "auto"))
                .put("tinyLanguages", JSONArray(modelStore.manifest().models.flatMap { it.languages }))
                .put("mode", currentAsrMode().value)
                .put("engineReady", AsrEngineKind.XASR.rolesFor(currentAsrMode()).all { modelStore.sourceFor(it) != null })
                .put("engineLoadFailed", asrPrefs().contains(AsrSettings.KEY_ENGINE_LOAD_FAILURE))
                // lastEngine / lastEngineAt = the engine the last recording
                // really ran and when it started listening (AsrEngine notes
                // them together; lastEngineAt 0 = no recording yet). A switch
                // between recordings reloads nothing when the chain is
                // already in memory, so this is the page's only way to say
                // which one a recording used.
                .put("lastEngine", AsrEngineKind.fromValue(asrPrefs().getString(AsrSettings.KEY_LAST_ENGINE, null)).value)
                .put("lastEngineAt", asrPrefs().getLong(AsrSettings.KEY_LAST_ENGINE_AT, 0L)))
            .put("custom", JSONObject()
                .put("enabled", customKeysStore.enabled())
                .put("summary", customKeysStore.summary(context))
                .put("json", customKeysStore.json()))
            // 键盘选择/快捷切换对（快捷设置 tile 直达设置页管理）：值是
            // 键盘 localStorage 的 JSON 字符串（["pinyin",...]），空串=未设
            // 置（键盘用默认菜单）。
            .put("keyboards", keyboardsState())
            .put("update", JSONObject()
                // Keep the absence of a preference distinct from an explicit
                // empty value: a fresh install shows the official source,
                // while clearing it disables automatic checks.
                .put("source", source)
                .put("sourceMode", sourceMode)
                .put("sourceConfigured", sourcePreferenceSet)
                .put("autoCheck", prefs.getBoolean(STATE_AUTO_CHECK_ENABLED, false))
                .put("autoCheckLastAttemptAt", prefs.getLong(STATE_AUTO_CHECK_LAST_ATTEMPT_AT, 0L))
                .put("url", prefs.getString(KeyboardStore.STATE_UPDATE_URL, "") ?: "")
                .put("state", prefs.getString(KeyboardStore.STATE_UPDATE_STATE, "BUILT_IN") ?: "BUILT_IN")
                .put("lastErrorCode", prefs.getString(KeyboardStore.STATE_LAST_ERROR_CODE, "") ?: "")
                .put("lastErrorMessage", updateErrorMessage(
                    prefs.getString(KeyboardStore.STATE_LAST_ERROR_CODE, "") ?: "",
                    "",
                ))
                .put("lastErrorDetail", prefs.getString(KeyboardStore.STATE_LAST_ERROR_MESSAGE, "") ?: "")
                // Keep the old combined field for older settings pages while
                // exposing code and message separately to new pages.
                .put("lastError", (prefs.getString(KeyboardStore.STATE_LAST_ERROR_CODE, null) ?: "") +
                    " " + (prefs.getString(KeyboardStore.STATE_LAST_ERROR_MESSAGE, null) ?: ""))
                .put("lastSuccessAt", prefs.getString(KeyboardStore.STATE_LAST_SUCCESS_AT, "") ?: "")
                .put("activeSource", if (active.source == KeyboardSource.BUILT_IN) "built_in" else "hot")
                .put("activeVersion", active.version)
                .put("activeContentHash", active.contentHash ?: "")
                .put("activeSigned", active.signed)
                .put("activeSignatureConfirmed", active.signatureConfirmed))
            .put("notices", notices())
        return JSONObject().put("type", "state").put("state", state).toString()
    }

    private fun modelsJson(): JSONArray = JSONArray().apply {
        // 标准引擎与 X-ASR 引擎各自合成一张卡片，排在第一个成员原来的位置；
        // 成员按当前识别模式裁剪（只流式/只整句不用下载整套）。
        val mode = currentAsrMode()
        val sets = listOf(
            DefaultModelSet.ID to DefaultModelSet.members(modelStore.manifest(), mode),
            XasrModelSet.ID to XasrModelSet.members(modelStore.manifest(), mode),
        )
        // Hide every managed member, including roles unused in this mode.
        // Punctuation is shared by the two sets and may appear in both cards.
        val managedIds = (DefaultModelSet.members(modelStore.manifest()) + XasrModelSet.members(modelStore.manifest())).map { it.id }.toSet()
        for ((id, members) in sets) put(setJson(id, modelSetTitle(id), members))
        val language = if (asrPrefs().getString(AsrSettings.KEY_ENGINE, null) == AsrEngineKind.TINYASR.value)
            tinyLanguage() else null
        for (model in modelStore.manifest().models) {
            if (model.languages.isNotEmpty() && language !in model.languages) continue
            if (model.id !in managedIds) put(modelJson(model, modelStore.state(model)))
        }
    }

    private fun modelJson(model: ModelSpec, state: ModelStore.State): JSONObject {
        val error = modelStore.lastDownloadError(model.id)
        return JSONObject()
            .put("id", model.id)
            .apply {
                if (model.languages.isNotEmpty()) put("links", JSONObject(
                    model.sources.mapValues { it.value + model.files.single().downloadPath }
                ))
            }
            .put("sources", JSONArray(model.sources.keys))
            .put("partialBytes", if (DefaultModelSet.needsDownload(state)) modelStore.partialBytes(model) else 0L)
            .put("title", modelTitle(model))
            .put("sizeBytes", model.totalBytes)
            .put("downloadBytes", model.totalDownloadBytes)
            .put("importable", model.importable)
            .put("errorCode", error?.code ?: "")
            .put("errorDetail", error?.detail ?: "")
            .put("state", when (state) {
                ModelStore.State.BUILT_IN -> "built_in"
                ModelStore.State.MISSING -> "missing"
                ModelStore.State.DOWNLOADING -> "downloading"
                ModelStore.State.IMPORTING -> "importing"
                ModelStore.State.INSTALLED -> "installed"
                ModelStore.State.BROKEN -> "broken"
            })
    }

    private fun setJson(id: String, title: String, members: List<ModelSpec>): JSONObject {
        val states = members.map { it to modelStore.state(it) }
        val summary = DefaultModelSet.summarize(states)
        // 整轮下载失败记在整套名下；单件导入失败记在那一件名下，卡片也要看
        // 到（errorMember 指明是哪一件，页面在文案前点名）。
        var error = modelStore.lastDownloadError(id)
        var errorMember: ModelSpec? = null
        if (error == null) {
            errorMember = members.firstOrNull { modelStore.lastDownloadError(it.id) != null }
            error = errorMember?.let { modelStore.lastDownloadError(it.id) }
        } else if (members.all {
                !DefaultModelSet.needsDownload(modelStore.state(it)) && modelStore.lastDownloadError(it.id) == null
            }
        ) {
            // 整轮下载失败后，用户靠「导入单个模型」把缺的补齐了：成员都好、
            // 也没有失败记录，整套名下的旧错误就没有意义了，顺手清掉。
            modelStore.clearDownloadError(id)
            error = null
        }
        return JSONObject()
            .put("id", id)
            .put("title", title)
            .put("sources", JSONArray(members.map { it.sources.keys }.reduceOrNull { a, b -> a intersect b }.orEmpty()))
            .put("partialBytes", states.sumOf { (member, state) ->
                if (DefaultModelSet.needsDownload(state)) modelStore.partialBytes(member) else 0L
            })
            .put("sizeBytes", summary.sizeBytes)
            .put("downloadBytes", summary.downloadBytes)
            .put("importable", members.any { it.importable })
            .put("errorCode", error?.code ?: "")
            .put("errorDetail", error?.detail ?: "")
            .put("errorMember", errorMember?.id ?: "")
            .put("state", summary.state)
            .put("ready", summary.ready)
            .put("members", JSONArray().apply {
                for ((model, state) in states) put(modelJson(model, state))
            })
    }

    private fun modelSetTitle(id: String): String = when (id) {
        DefaultModelSet.ID -> t(context,
            "标准版语音模型",
            "Standard speech models")
        XasrModelSet.ID -> t(context,
            "X-ASR 2026 语音模型",
            "X-ASR 2026 speech models")
        else -> ""
    }

    private fun modelTitle(model: ModelSpec): String = when (model.id) {
        "streaming-zipformer-bilingual-zh-en" -> t(context, "流式语音识别（中英）", "Streaming speech recognition (Chinese/English)")
        "paraformer-zh-small" -> t(context, "整句纠错识别", "Full-sentence correction")
        "x-asr-punct-streaming-zh-en" -> t(context, "X-ASR 流式识别（中英，自带标点）", "X-ASR streaming recognition (zh/en, with punctuation)")
        "x-asr-punct-offline-zh-en" -> t(context, "X-ASR 整句识别（中英，自带标点）", "X-ASR sentence recognition (zh/en, with punctuation)")
        "offline-punct-zh-en",
        "online-punct-en" -> t(context, "中英标点恢复", "Chinese-English punctuation restoration") // Keep old downloaded manifests readable during migration.
        else -> model.title
    }

    private fun notices(): String = runCatching {
        context.assets.open("third-party/THIRD_PARTY_NOTICES.txt")
            .use { stream -> stream.readBytes().decodeToString() }
    }.getOrDefault(t(context, "第三方说明文件缺失", "Third-party notices are missing"))

    private fun updateErrorMessage(code: String, detail: String): String {
        if (code.isBlank() && detail.isBlank()) return ""
        val label = when (code) {
            "INVALID_SOURCE" -> t(context, "更新源地址无效", "The update source URL is invalid")
            "NO_RELEASE" -> t(context, "尚无可用发布", "No release is currently available")
            "NO_INSTALLABLE_ASSET" -> t(context, "发布中没有可安装的键盘包", "The release has no installable keyboard package")
            "AMBIGUOUS_ASSET" -> t(context, "发布中的键盘包不唯一", "The release has ambiguous keyboard packages")
            "INVALID_ASSET_URL" -> t(context, "发布资产下载地址无效", "The release asset URL is invalid")
            "RATE_LIMITED" -> t(context, "GitHub 请求受到限流", "GitHub rate limited the request")
            "NETWORK_ERROR" -> t(context, "网络请求失败", "The network request failed")
            "BAD_RESPONSE" -> t(context, "更新源响应无效", "The update source returned an invalid response")
            "INTERNAL_ERROR" -> t(context, "更新处理失败", "The update operation failed")
            "MISSING_SOURCE_URL" -> t(context, "缺少更新源地址", "The update source URL is missing")
            "MISSING_PACKAGE_URL" -> t(context, "缺少键盘包地址", "The keyboard package URL is missing")
            else -> t(context, "键盘更新失败", "Keyboard update failed")
        }
        return label
    }

    private fun themeName(): String {
        val night = context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK
        return if (night == android.content.res.Configuration.UI_MODE_NIGHT_YES) "dark" else "light"
    }

    private fun hostEnabled(): Boolean = runCatching {
        inputMethodManager().enabledInputMethodList.any { it.packageName == context.packageName }
    }.getOrDefault(false)

    private fun hostIsDefaultIme(): Boolean = runCatching {
        val flat = android.provider.Settings.Secure.getString(
            context.contentResolver,
            android.provider.Settings.Secure.DEFAULT_INPUT_METHOD,
        )
        matchesDefaultImeComponent(
            flat,
            context.packageName,
            FeelimeService::class.java.name,
        )
    }.getOrDefault(false)

    private fun micGranted(): Boolean = runCatching {
        androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.RECORD_AUDIO,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun inputMethodManager() =
        context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager

    private fun asrPrefs() = context.getSharedPreferences(AsrSettings.PREFS, Context.MODE_PRIVATE)

    private fun currentAsrMode(): AsrRecognitionMode =
        AsrSettings.recognitionMode(context)

    private fun networkDecision(): NetworkDownloadDecision {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkDownloadDecision.NO_NETWORK
        val network = manager.activeNetwork ?: return NetworkDownloadDecision.NO_NETWORK
        val capabilities = manager.getNetworkCapabilities(network)
            ?: return NetworkDownloadDecision.NO_NETWORK
        val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        return NetworkDownloadConsent.decision(hasInternet, manager.isActiveNetworkMetered)
    }

    /** 建一次下载会话。没有网络、或建会话时网络已经变了，记错返回 null。 */
    private fun openDownloadSession(errorId: String, allowMetered: Boolean): ModelDownloadNetwork? {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = manager?.activeNetwork
        if (manager == null || network == null) {
            pushModelError(errorId, "NO_NETWORK")
            return null
        }
        val session = ModelDownloadNetwork(manager, network, allowMetered)
        try {
            session.check()
        } catch (_: ModelDownloadNetworkChanged) {
            session.close()
            pushModelError(errorId, "MODEL_NETWORK_CHANGED")
            return null
        }
        return session
    }

    /** 关会话、清「正在下载」的记录。单件下完或整套整轮结束时调用。 */
    private fun endModelDownload(session: ModelDownloadNetwork, set: ModelSetDownload?) {
        lastPercent.set(-1)
        session.close()
        if (modelDownloadNetwork === session) {
            modelDownloadNetwork = null
            downloadingModel = null
        }
        if (set != null && modelSetDownload === set) modelSetDownload = null
    }

    /** 下载一个模型。[set] 非空 = 它是整套下载里的一件：沿用整套的会话
     *  （一次流量确认管到最后一件事下完），进度按整套累计上报。 */
    private fun startModelDownload(model: ModelSpec, allowMetered: Boolean = false, set: ModelSetDownload? = null, resume: ModelDownloadNetwork? = null): Unit = synchronized(lifecycleLock) {
        if (closed) return
        if (resume == null && set == null && modelDownloadNetwork != null) {
            pushModelError(model.id, "MODEL_IMPORT_BUSY")
            return
        }
        val session = resume ?: set?.session ?: openDownloadSession(model.id, allowMetered) ?: return
        val listener = object : ModelStore.Listener {
            override fun onProgress(modelId: String, doneBytes: Long, totalBytes: Long) {
                // 整套只有一个进度条：已下完成员的字节 + 这一件的进度，事件里点名这一件。
                if (set != null) pushModelProgress(set.id, set.doneBytes + doneBytes, set.totalBytes, modelTitle(model))
                else modelListener.onProgress(modelId, doneBytes, totalBytes)
            }

            override fun onFinished(modelId: String, state: ModelStore.State, error: String?) {
                finishModelDownload(session, model, state, error, set)
            }

            override fun onSource(modelId: String, source: String) {
                pushEvent(JSONObject().put("type", "modelDownloadSource")
                    .put("id", set?.id ?: modelId).put("source", source))
                pushState()
            }
        }
        modelDownloadNetwork = session
        var accepted = false
        try {
            downloadingModel = model
            val effective = session.source?.let { model.copy(sourceOverride = it) } ?: model
            accepted = modelStore.download(effective, listener, session.transport, session::check, session.probeTransport)
            if (accepted) {
                pushState()
                // 整套：这一件一开跑就先把名字发出去（lastPercent 此刻是 -1，必发），
                // 页面不会拿上一件的进度撑到这一件的第一个字节。
                if (set != null) pushModelProgress(set.id, set.doneBytes, set.totalBytes, modelTitle(model))
            }
        } finally {
            if (!accepted) {
                endModelDownload(session, set)
                // 整套开跑时撞上别的模型正在导入（单件路径原来只是静默不动）。
                pushModelError(set?.id ?: model.id, "MODEL_IMPORT_BUSY")
            }
        }
    }

    /** 一件事下完了。单件：收尾上报。整套：这一件成功、没被取消、网络没变，
     *  就接着下队列里的下一件，会话留着；否则整轮收尾，错误记在整套名下
     *  （[DefaultModelSet.ID]），页面在整套卡片上看到。 */
    private fun finishModelDownload(
        session: ModelDownloadNetwork,
        model: ModelSpec,
        state: ModelStore.State,
        error: String?,
        set: ModelSetDownload?,
    ): Unit = synchronized(lifecycleLock) {
        val changed = runCatching { session.check() }.isFailure
        val cancelled = session.cancelledByUser
        val reportId = if (set != null) set.id else model.id
        if (session.switching && !closed && !changed && !cancelled && session === modelDownloadNetwork) {
            session.resumeAfterSwitch()
            lastPercent.set(-1)
            startModelDownload(model, set = set, resume = session)
            return
        }
        if (set != null && modelSetDownload === set && !cancelled && !changed && error == null &&
            state == ModelStore.State.INSTALLED
        ) {
            set.doneBytes += model.totalDownloadBytes
            notifyModelsChanged()
            val next = set.queue.removeFirstOrNull()
            if (next != null) {
                lastPercent.set(-1)
                startModelDownload(next, set = set)
                return
            }
        }
        endModelDownload(session, set)
        if (closed) return
        if (cancelled || (error == null && (!changed || (set == null && state == ModelStore.State.INSTALLED)))) {
            pushEvent(JSONObject().put("type", "modelDownloadEnded").put("id", reportId))
        }
        if (cancelled) {
            modelListener.onFinished(reportId, state, null)
        } else if (changed && (set != null || state != ModelStore.State.INSTALLED)) {
            // 整套中途换网：这一件哪怕下完了，剩下的也下不了，要告诉用户重新点。
            lastPercent.set(-1)
            pushModelError(reportId, "MODEL_NETWORK_CHANGED")
            pushState()
        } else {
            modelListener.onFinished(reportId, state, error)
        }
    }

    /** 整套下载开跑：按当下还缺的成员排队（已经下好的不重下）。 */
    private fun startModelSetDownload(setId: String, allowMetered: Boolean, source: String): Unit = synchronized(lifecycleLock) {
        if (closed) return
        if (modelDownloadNetwork != null) {
            pushModelError(setId, "MODEL_IMPORT_BUSY")
            return
        }
        val queue = modelSetQueue(setId)
        if (queue.isEmpty()) {
            pushState()
            return
        }
        val session = openDownloadSession(setId, allowMetered) ?: return
        session.source = source
        val set = ModelSetDownload(setId, ArrayDeque(queue), queue.sumOf { it.totalDownloadBytes }, session)
        modelSetDownload = set
        modelStore.clearDownloadError(setId)
        startModelDownload(set.queue.removeFirst(), set = set)
    }

    /** 用户点「下载」并过了流量确认之后开跑：整套 id 走整套，其余按单件。 */
    private fun startRequestedDownload(id: String, allowMetered: Boolean, source: String) {
        if (isModelSet(id)) {
            startModelSetDownload(id, allowMetered, source)
            return
        }
        val model = modelStore.manifest().models.firstOrNull { it.id == id } ?: return
        startModelDownload(model.copy(sourceOverride = source), allowMetered)
    }

    /** 流量确认卡上的名字和字节数：整套 = 还缺的成员合计。 */
    private fun downloadRequest(id: String): ModelDownloadRequest? {
        if (!isModelSet(id)) {
            return modelStore.manifest().models.firstOrNull { it.id == id }?.let { modelRequest(it) }
        }
        val pending = modelSetQueue(id)
        if (pending.isEmpty()) return null
        return ModelDownloadRequest(id, modelSetTitle(id), pending.sumOf { it.totalDownloadBytes })
    }

    private fun isModelSet(id: String): Boolean = id == DefaultModelSet.ID || id == XasrModelSet.ID

    /** 整套还要走一遍下载的成员：没装好的，加上带着失败记录的（比如单个
     *  成员导入失败后点卡片上的「重新下载」）——download 会逐文件复核、重写
     *  安装记录并清掉旧错误，和单张卡片的「重新下载」做的是同一件事。 */
    private fun modelSetQueue(setId: String): List<ModelSpec> = when (setId) {
        DefaultModelSet.ID -> DefaultModelSet.members(modelStore.manifest(), currentAsrMode())
        XasrModelSet.ID -> XasrModelSet.members(modelStore.manifest(), currentAsrMode())
        else -> emptyList()
    }.filter {
        DefaultModelSet.needsDownload(modelStore.state(it)) || modelStore.lastDownloadError(it.id) != null
    }

    private fun startModelImport(model: ModelSpec, uri: Uri) = synchronized(lifecycleLock) {
        if (closed) return
        val accepted = modelStore.importModel(model, context.contentResolver, uri, modelListener)
        if (accepted) {
            pushState()
        } else {
            pushModelError(model.id, "MODEL_IMPORT_BUSY")
        }
    }

    private fun modelRequest(model: ModelSpec): ModelDownloadRequest = ModelDownloadRequest(
        id = model.id,
        name = modelTitle(model),
        bytes = model.totalDownloadBytes,
    )

    private fun pushModelError(id: String, code: String) {
        pushModelError(id, code, "")
    }

    private fun pushModelError(id: String, code: String, detail: String) {
        val message = when (code) {
            "NO_NETWORK" -> t(context, "当前没有可用的网络连接", "No network connection is available")
            "MODEL_NETWORK_CHANGED" -> t(context, "网络已变化，下载已暂停。请重新点击下载确认流量后继续", "The network changed and the download paused. Tap Download to confirm and resume")
            "STALE_CONFIRMATION" -> t(context, "下载确认已过期，请重新点击下载", "The download confirmation expired; tap Download again")
            "MODEL_IMPORT_BUSY" -> t(context, "模型正在处理，请稍候", "The model is already being processed")
            "MODEL_IMPORT_FAILED" -> t(context, "模型导入失败，请检查归档格式和清单后重试", "Model import failed; check the archive format and manifest, then try again")
            else -> t(context, "模型下载失败，请稍后重试", "Model download failed; try again later")
        }
        if (id.isNotBlank() && code != "MODEL_IMPORT_BUSY") {
            modelStore.recordDownloadError(id, code, detail)
        }
        pushEvent(
            JSONObject()
                .put("type", "modelDownloadError")
                .put("partialBytes", when {
                    id == "mozc" -> japanesePartialBytes()
                    isModelSet(id) -> modelSetQueue(id).sumOf(modelStore::partialBytes)
                    else -> modelStore.manifest().models.find { it.id == id }?.let(modelStore::partialBytes) ?: 0L
                })
                .put("id", id)
                .put("code", code)
                .put("message", message)
                .put("detail", detail.take(240)),
        )
    }

    private fun keyboardVersion(): String = runCatching {
        context.assets.open("keyboard/VERSION").use { it.readBytes().decodeToString().trim() }
    }.getOrDefault("")

    // ---- JS entry points -------------------------------------------------

    /** Page readiness ping → pushes the first full state. */
    @JavascriptInterface
    fun ready(token: String) = guarded(token) {
        settingsOverlayOpen = false
        pushState()
        maybeAutoCheck()
        host.onSettingsPageReady()
    }

    @JavascriptInterface
    fun enableIme(token: String) = guarded(token) { host.showImeEnableSettings() }

    /** #85：设置页文字输入框焦点上报——IME 的上滑删/下滑恢复手势
     *  据此路由进设置页 JS（ImeSettingsChannel），绕开 Chromium IC
     *  的文本查询（不回、卡秒级）与 Ctrl+Z 兜底（一次只撤一个字符）。 */
    @JavascriptInterface
    fun imeInputFocused(active: Boolean, token: String) = guarded(token) {
        ImeSettingsChannel.reportFocus(channelGeneration, active)
    }

    /** #85：设置页声明手势处理器就绪——服务据此启用直连路由；
     *  旧页面缓存（无此调用）混搭新 APK 时回落宿主路径。 */
    @JavascriptInterface
    fun imeGestureSupport(token: String) = guarded(token) {
        ImeSettingsChannel.reportGestureSupport(channelGeneration)
    }

    @JavascriptInterface
    fun pickIme(token: String) = guarded(token) { host.showImePicker() }

    @JavascriptInterface
    fun requestMic(token: String) = guarded(token) { host.requestMicPermission() }

    /** Open the native application listing.  Play builds use this for APK
     * updates; keyboard ZIP updates continue through the signed bridge flow.
     * Direct builds deliberately ignore the call so a stale page cannot route
     * them to a store listing.
     */
    @JavascriptInterface
    fun openAppStore(token: String) = guarded(token) {
        if (BuildConfig.PLAY_DISTRIBUTION) openPlayListing()
    }

    @JavascriptInterface
    fun setModelBackend(value: String, token: String) = guarded(token) {
        val backend = ModelBackend.fromValue(value)
        if (backend == null) {
            pushState()
            return@guarded
        }
        modelStore.setModelBackend(backend)
        pushState()
    }

    private fun xasrSelected() =
        AsrEngineKind.fromValue(asrPrefs().getString(AsrSettings.KEY_ENGINE, null)) == AsrEngineKind.XASR

    @JavascriptInterface
    fun setModelDownloadSource(
        value: String,
        customBase: String,
        token: String,
    ) = guarded(token) {
        val source = ModelDownloadSource.fromValue(value)
        if (!modelStore.setModelDownloadSource(source, customBase, xasrSelected())) {
            pushEvent(
                JSONObject()
                    .put("type", "modelSourceError")
                    .put("code", "INVALID_MODEL_SOURCE")
                    .put("message", t(context, "自定义源需要一个可访问的 http(s) 地址", "A custom source needs a reachable http(s) base URL")),
            )
            return@guarded
        }
        synchronized(lifecycleLock) {
            // Changing a URL cannot change an in-flight HTTP response. Pause on
            // the original consented network; the next click resumes its parts.
            modelStore.cancelDownload()
            modelDownloadNetwork?.cancelByUser()
        }
        pushState()
    }

    /** 源测速（podic speed_test 语义）：并发探测所有源，结果随
     * modelSourceSpeed 状态推回；in-flight 时返回 false 由前端防重入。 */
    @JavascriptInterface
    fun testModelDownloadSpeed(token: String) = guarded(token) {
        val xasr = xasrSelected()
        val started = modelStore.speedTestSources(xasr) { results ->
            synchronized(this@SettingsBridge) {
                lastSourceSpeed = xasr to results
            }
            pushState()
        }
        if (started) {
            // 启动即推 running 态：按钮立刻显示「测速中…」并禁用。
            pushState()
        } else {
            pushEvent(
                JSONObject()
                    .put("type", "modelSourceError")
                    .put("code", "SPEED_TEST_BUSY")
                    .put("message", t(context, "测速进行中，请稍候", "A speed test is already running")),
            )
        }
    }

    /** Last speed-test result (source value -> ms, negative = failed). */
    private var lastSourceSpeed: Pair<Boolean, Map<String, Long>>? = null

    private fun speedState(): JSONObject = JSONObject().apply {
        val snapshot = synchronized(this@SettingsBridge) { lastSourceSpeed }
        put("running", modelStoreSpeedRunning())
        snapshot?.takeIf { it.first == xasrSelected() }?.second?.forEach { (source, ms) -> put(source, ms) }
    }

    private fun modelStoreSpeedRunning(): Boolean = modelStore.speedTestInFlight()

    private fun japanesePartialBytes(): Long {
        val file = EngineDataStore.japaneseModel(context)?.files?.singleOrNull() ?: return 0L
        val part = java.io.File(context.filesDir, "models/${file.path}.part")
        return part.length().takeIf { it in 1..file.bytes } ?: 0L
    }

    private fun japaneseDictionaryStatus(): String {
        if (EngineDataStore.japaneseReady(context)) return "ready"
        val model = EngineDataStore.japaneseModel(context) ?: return "error"
        if (modelStore.state(model) == ModelStore.State.DOWNLOADING) {
            return "loading" + lastPercent.get().coerceIn(0, 100)
        }
        return if (modelStore.lastDownloadError(model.id) != null) "error" else "missing"
    }

    @JavascriptInterface
    fun downloadJapanese(source: String, token: String) = guarded(token) {
        val choice = ModelDownloadSource.entries.firstOrNull { it.value == source } ?: return@guarded
        if (choice == ModelDownloadSource.CUSTOM && modelStore.modelDownloadSource().source != choice) return@guarded
        if (!EngineDataStore.japaneseReady(context)) {
            // The keyboard dialog already confirmed mobile data use.
            EngineDataStore.japaneseModel(context)?.let {
                startModelDownload(it.copy(sourceOverride = choice.value), allowMetered = true)
            }
        }
        pushState()
    }

    @JavascriptInterface
    fun japaneseStatus(token: String): String {
        if (closed || pageToken.isEmpty() || token != pageToken) return ""
        return japaneseDictionaryStatus()
    }

    /** The next editor session reads the choice without interrupting a live composition. */
    @JavascriptInterface
    fun setPinyinEngine(value: String, token: String) = guarded(token) {
        if (BuildConfig.FEELIME_ONLY) return@guarded
        com.feelime.ime.engine.BaseDictInstaller.selectBackend(
            context, value, pushEvent = { pushEvent(it) }, onFinished = { pushState() },
        )
        pushState()
    }

    /** 切换推理加速模式（auto / npu / gpu / cpu）。 */
    @JavascriptInterface
    fun setInferenceAccelMode(value: String, token: String) = guarded(token) {
        val mode = com.feelime.ime.accel.AccelMode.fromWire(value)
        com.feelime.ime.accel.InferenceAccelerator.setMode(context, mode)
        context.sendBroadcast(Intent(ACTION_INFERENCE_ACCEL_CHANGED).setPackage(context.packageName))
        pushState()
    }

    /** 在隔离 :inferenceProbe 进程依次验证 CPU / GPU / NPU 速度与数值精度。 */
    @JavascriptInterface
    fun runInferenceAccelBenchmark(token: String) = guarded(token) {
        if (com.feelime.ime.accel.InferenceAccelerator.isBenchmarkRunning()) {
            pushState()
            return@guarded
        }
        accelWorker.execute {
            if (closed) return@execute
            try {
                // Push running state immediately before the child probe starts.
                pushEvent(JSONObject().put("type", "accelBenchmarkStart"))
                com.feelime.ime.accel.InferenceAccelerator.runBenchmark(context)
                context.sendBroadcast(Intent(ACTION_INFERENCE_ACCEL_CHANGED).setPackage(context.packageName))
            } finally {
                if (!closed) {
                    pushEvent(JSONObject().put("type", "accelBenchmarkDone"))
                    pushState()
                }
            }
        }
    }

    /** 清除自动熔断记录，允许重新探测之前崩溃或异常的加速后端。 */
    @JavascriptInterface
    fun resetInferenceAccelBlacklist(token: String) = guarded(token) {
        com.feelime.ime.accel.InferenceAccelerator.resetBlacklist(context)
        context.sendBroadcast(Intent(ACTION_INFERENCE_ACCEL_CHANGED).setPackage(context.packageName))
        pushState()
    }

    /** 开关拼音语境重排模型（feelime-ml M1 v0.4.1）。 */
    @JavascriptInterface
    fun setContextRerankEnabled(enabled: Boolean, token: String) = guarded(token) {
        com.feelime.ime.engine.ContextRerankStore.setEnabled(context, enabled)
        context.sendBroadcast(
            Intent(com.feelime.ime.engine.ContextRerankStore.ACTION_CONTEXT_RERANK_CHANGED)
                .setPackage(context.packageName),
        )
        pushState()
    }

    /** 选择拼音语境重排模型的下载源（auto / modelscope / huggingface）。 */
    @JavascriptInterface
    fun setContextRerankSource(source: String, token: String) = guarded(token) {
        com.feelime.ime.engine.ContextRerankStore.setDownloadSource(context, source)
        pushState()
    }

    /** 并发实测 ModelScope 与 HuggingFace 两个语境模型源的网络延迟。 */
    @JavascriptInterface
    fun testContextRerankSources(token: String) = guarded(token) {
        if (com.feelime.ime.engine.ContextRerankStore.isSpeedTesting()) {
            pushState()
            return@guarded
        }
        accelWorker.execute {
            if (closed) return@execute
            try {
                pushEvent(JSONObject().put("type", "contextRerankSpeedStart"))
                com.feelime.ime.engine.ContextRerankStore.speedTestSources()
            } finally {
                if (!closed) {
                    pushEvent(JSONObject().put("type", "contextRerankSpeedDone"))
                    pushState()
                }
            }
        }
    }

    /** 按需下载并校验安装 M1 v0.4.1 语境重排模型（自动测速选最快源；安装后自动跑真实模型性能/兼容校验）。 */
    @JavascriptInterface
    fun downloadContextRerankModel(token: String) = guarded(token) {
        if (com.feelime.ime.engine.ContextRerankStore.isDownloading()) {
            pushState()
            return@guarded
        }
        accelWorker.execute {
            if (closed) return@execute
            try {
                pushEvent(JSONObject().put("type", "contextRerankProgress").put("progress", 0).put("source", ""))
                val ok = com.feelime.ime.engine.ContextRerankStore.downloadAndInstall(context) { pct, src ->
                    if (!closed) {
                        pushEvent(
                            JSONObject()
                                .put("type", "contextRerankProgress")
                                .put("progress", pct)
                                .put("source", src),
                        )
                    }
                }
                if (ok) {
                    context.sendBroadcast(
                        Intent(com.feelime.ime.engine.ContextRerankStore.ACTION_CONTEXT_RERANK_CHANGED)
                            .setPackage(context.packageName),
                    )
                    // Run isolated real-M1 benchmark immediately so adaptive mode selects fastest compatible backend.
                    if (!closed) pushEvent(JSONObject().put("type", "accelBenchmarkStart"))
                    com.feelime.ime.accel.InferenceAccelerator.runBenchmark(context)
                    context.sendBroadcast(Intent(ACTION_INFERENCE_ACCEL_CHANGED).setPackage(context.packageName))
                    if (!closed) pushEvent(JSONObject().put("type", "accelBenchmarkDone"))
                }
            } finally {
                if (!closed) {
                    pushEvent(JSONObject().put("type", "contextRerankDone"))
                    pushState()
                }
            }
        }
    }

    /** 删除已下载的语境重排模型并释放缓存。 */
    @JavascriptInterface
    fun uninstallContextRerankModel(token: String) = guarded(token) {
        com.feelime.ime.engine.ContextRerankStore.uninstall(context)
        context.sendBroadcast(
            Intent(com.feelime.ime.engine.ContextRerankStore.ACTION_CONTEXT_RERANK_CHANGED)
                .setPackage(context.packageName),
        )
        pushState()
    }

    /** 勾选或取消勾选领域附加词库（仅 Feelime 自研引擎即时生效，未下载时自动拉取并本地秒编）。 */
    @JavascriptInterface
    fun toggleDomainDict(id: String, enabled: Boolean, token: String) = guarded(token) {
        if (com.feelime.ime.engine.DomainDictStore.findPack(id) == null) return@guarded
        if (!enabled) {
            com.feelime.ime.engine.DomainDictStore.setEnabled(context, id, false)
            context.sendBroadcast(
                Intent(com.feelime.ime.engine.DomainDictStore.ACTION_DOMAIN_DICTS_CHANGED)
                    .setPackage(context.packageName),
            )
            pushState()
            return@guarded
        }
        if (com.feelime.ime.engine.DomainDictStore.isInstalled(context, id)) {
            com.feelime.ime.engine.DomainDictStore.setEnabled(context, id, true)
            context.sendBroadcast(
                Intent(com.feelime.ime.engine.DomainDictStore.ACTION_DOMAIN_DICTS_CHANGED)
                    .setPackage(context.packageName),
            )
            pushState()
            return@guarded
        }
        if (com.feelime.ime.engine.DomainDictStore.isBusy(id)) {
            pushState()
            return@guarded
        }
        accelWorker.execute {
            if (closed) return@execute
            try {
                pushEvent(JSONObject().put("type", "domainDictProgress").put("id", id).put("progress", 0))
                val ok = com.feelime.ime.engine.DomainDictStore.downloadAndInstall(context, id) { pct ->
                    if (!closed) {
                        pushEvent(JSONObject().put("type", "domainDictProgress").put("id", id).put("progress", pct))
                    }
                }
                if (ok) {
                    context.sendBroadcast(
                        Intent(com.feelime.ime.engine.DomainDictStore.ACTION_DOMAIN_DICTS_CHANGED)
                            .setPackage(context.packageName),
                    )
                }
            } finally {
                if (!closed) {
                    pushEvent(JSONObject().put("type", "domainDictDone").put("id", id))
                    pushState()
                }
            }
        }
    }

    /** 删除已缓存的领域附加词库文件。 */
    @JavascriptInterface
    fun deleteDomainDict(id: String, token: String) = guarded(token) {
        com.feelime.ime.engine.DomainDictStore.deletePack(context, id)
        context.sendBroadcast(
            Intent(com.feelime.ime.engine.DomainDictStore.ACTION_DOMAIN_DICTS_CHANGED)
                .setPackage(context.packageName),
        )
        pushState()
    }

    /** 双拼方案切换（docs/design/double-pinyin.md §2）：落盘偏好并广播，
     * IME 在当前双拼会话上换 schema 重建；hello 会把新方案推给键盘。 */
    @JavascriptInterface
    fun setDoublePinyinScheme(value: String, token: String) = guarded(token) {
        // 当前键盘是双拼外挂时，方案必须落在它声明的 variants 里；否则
        // 广播后会话重建会 SCHEME_UNSUPPORTED 并降级英文（用户看起来
        // 是「改个方案输入法坏了」）。拒绝并保留原方案。
        val currentId = readCurrentKeyboardId(context)
        val currentAddon = com.feelime.ime.engine.KeyboardCatalog.addonId(currentId)
            ?.let { com.feelime.ime.engine.KeyboardAddonStore.find(context, it) }
        if (currentAddon != null && currentAddon.inputMode == com.feelime.ime.engine.InputMode.DOUBLE_PINYIN &&
            value !in currentAddon.variants
        ) {
            pushEvent(
                JSONObject()
                    .put("type", "dpSchemeError")
                    .put("code", "SCHEME_UNSUPPORTED")
                    .put("message", t(
                        context,
                        "当前键盘不支持该双拼方案：${currentAddon.variants.keys.joinToString("、")}",
                        "This keyboard supports only: ${currentAddon.variants.keys.joinToString(", ")}",
                    )),
            )
            pushState()
            return@guarded
        }
        if (!com.feelime.ime.engine.DoublePinyinScheme.set(context, value)) {
            pushEvent(
                JSONObject()
                    .put("type", "dpSchemeError")
                    .put("code", "BAD_DP_SCHEME")
                    .put("message", t(context, "双拼方案选项无效", "Invalid double-pinyin scheme")),
            )
            pushState()
            return@guarded
        }
        context.sendBroadcast(
            Intent(ACTION_DP_SCHEME_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** #39-14 按键音量（0-100）/振动强度（0 弱/1 中/2 强）。 */
    @JavascriptInterface
    fun setKeySoundVolume(volume: Int, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_KEY_SOUND_VOLUME, volume.coerceIn(0, 100)).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    @JavascriptInterface
    fun setKeyHapticStrength(strength: Int, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_KEY_HAPTIC_STRENGTH, strength.coerceIn(0, 2)).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    private fun hapticAmplitudeSupported(): Boolean {
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            (context.getSystemService(android.os.VibratorManager::class.java))?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(android.os.Vibrator::class.java)
        }
        return vibrator?.hasVibrator() == true && vibrator.hasAmplitudeControl()
    }

    /** #39-13 长按空格语音开关：写 pref + 广播，键盘隐藏 mic 并停用
     *  长按触发（空格 click 行为不变）。 */
    @JavascriptInterface
    fun setVoiceOnSpace(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_VOICE_ON_SPACE, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** #50 长按空格=虚拟定制键（voice|none|dsl:<tap>）：域外/超长一律
     *  拒收（保持现值），落盘走 ACTION_KEYBOARD_PREFS_CHANGED 的既有
     *  重推链。DSL 内容校验在键盘侧 parseTapDsl（与定制键同口径）。 */
    @JavascriptInterface
    fun setSpaceHoldTap(tap: String, token: String) = guarded(token) {
        val ok = tap == "voice" || tap == "none" ||
            (tap.startsWith("dsl:") && tap.length <= SPACE_HOLD_TAP_MAX)
        if (!ok) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putString(PREF_SPACE_HOLD_TAP, tap).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 长按空格键面文案（与动作配套）：读侧同口径截断（≤8 码位、
     *  代理对不切半），落盘与广播同 setSpaceHoldTap 的重推链。 */
    @JavascriptInterface
    fun setSpaceHoldText(text: String, token: String) = guarded(token) {
        var value = text.trim()
        if (value.length > SPACE_HOLD_TEXT_CP_MAX) value = value.take(SPACE_HOLD_TEXT_CP_MAX)
        while (value.isNotEmpty() && Character.isHighSurrogate(value.last())) {
            value = value.dropLast(1)
        }
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putString(PREF_SPACE_HOLD_TEXT, value).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }


    /** 全拼模糊音分组开关（issue #2）：位掩码落盘并广播，IME 在当前全拼
     * 会话上按新掩码物化 prism 换 schema 重建。掩码由设置页按组合成。 */
    @JavascriptInterface
    fun setFuzzyPinyinMask(mask: Int, token: String) = guarded(token) {
        if (mask !in 0..com.feelime.ime.engine.FuzzyPinyin.MASK_ALL) {
            pushEvent(
                JSONObject()
                    .put("type", "fuzzyPinyinError")
                    .put("code", "BAD_FUZZY_MASK")
                    .put("message", t(context, "模糊音组合无效", "Invalid fuzzy-pinyin combination")),
            )
            pushState()
            return@guarded
        }
        com.feelime.ime.engine.FuzzyPinyin.set(context, mask)
        context.sendBroadcast(
            Intent(ACTION_FUZZY_PINYIN_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 底部留白（mode-fallback §3）：档位离散，非法值报错不落盘。写完
     *  广播让 IME 重推 hello，运行中的键盘即时采用新 pad。 */
    @JavascriptInterface
    fun setBottomPadPortrait(dp: Int, token: String) =
        setBottomPadFor(PREF_BOTTOM_PAD_DP_PORTRAIT, dp, token)

    @JavascriptInterface
    fun setBottomPadLandscape(dp: Int, token: String) =
        setBottomPadFor(PREF_BOTTOM_PAD_DP_LANDSCAPE, dp, token)

    /** #39 横屏三级页三项：安全区开关 / 高度上限% / 整体不透明度%。
     *  非法值静默拒绝；写完广播 ACTION_KEYBOARD_PREFS_CHANGED 让 IME
     *  重读（钳制上限/窗口涂层/键区 CSS 同步换装）。 */
    @JavascriptInterface
    fun setLandscapeSafeArea(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_LANDSCAPE_SAFE_AREA, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** #H 快捷切换策略（codex 双拼事故二轮定案）：follow=当前键盘↔英文
     *  （默认，英文侧返回 quickReturnMode 记忆）、fixed=固定配对（存量）。
     *  设置页与 JS 首载迁移各调一次；变更广播 + 推状态（键面目标小字
     *  跟着换）。 */
    @JavascriptInterface
    fun setQuickSwitchPolicy(policy: String, token: String) = guarded(token) {
        if (policy !in QUICK_SWITCH_POLICIES) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putString(PREF_QUICK_SWITCH_POLICY, policy).commit()
        context.sendBroadcast(
            android.content.Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** #H 返回键盘记忆写入（JS 首载迁移的一次性初始化；此后由 service
     *  的引擎成功落地点维护，JS 不再写）。 */
    @JavascriptInterface
    fun setQuickReturnMode(mode: String, token: String) = guarded(token) {
        if (!quickReturnValid(context, mode)) return@guarded
        writeQuickReturnMode(context, mode)
    }

    /** #H 物理键盘形态档（design hardware-keyboard.md §7）：candidates/
     *  full/follow，非法值拒写。变更广播走 ACTION_KEYBOARD_PREFS_CHANGED
     *  （service 侧补 updateInputViewShown + hello 重推）。 */
    @JavascriptInterface
    fun setHwkbForm(form: String, token: String) = guarded(token) {
        if (form !in HWKB_FORMS) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putString(PREF_HWKB_FORM, form).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    @JavascriptInterface
    fun setLandscapeCeil(pct: Int, token: String) = guarded(token) {
        if (pct !in LANDSCAPE_CEIL_RANGE) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_LANDSCAPE_CEIL_PCT, pct).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    @JavascriptInterface
    fun setFloatingOpacity(pct: Int, token: String) = setKeyboardOpacity(PREF_FLOATING_OPACITY, pct, token)

    @JavascriptInterface
    fun setVoiceButtonOpacity(pct: Int, token: String) = setKeyboardOpacity(PREF_VOICE_BUTTON_OPACITY, pct, token)

    @JavascriptInterface
    fun setLandscapeOpacity(pct: Int, token: String) = setKeyboardOpacity(PREF_LANDSCAPE_OPACITY, pct, token)

    private fun setKeyboardOpacity(key: String, pct: Int, token: String) = guarded(token) {
        if (pct !in KEYBOARD_OPACITY_RANGE) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(key, pct).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    private fun setBottomPadFor(key: String, dp: Int, token: String) = guarded(token) {
        if (dp !in BOTTOM_PAD_STEPS) {
            pushEvent(
                JSONObject()
                    .put("type", "bottomPadError")
                    .put("code", "BAD_BOTTOM_PAD")
                    .put("message", t(context, "底部留白选项无效", "Invalid bottom padding option")),
            )
            pushState()
            return@guarded
        }
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(key, dp).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 候选字号档位（issue #2）：0=正常 1=大 2=更大。 */
    @JavascriptInterface
    fun setCandidateFont(size: Int, token: String) = guarded(token) {
        if (size !in CANDIDATE_FONT_RANGE) {
            pushEvent(
                JSONObject()
                    .put("type", "candidateFontError")
                    .put("code", "BAD_CANDIDATE_FONT")
                    .put("message", t(context, "候选字号选项无效", "Invalid candidate font option")),
            )
            pushState()
            return@guarded
        }
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_CANDIDATE_FONT, size).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 键帽字号（issue #70）：80-150 连续百分比，口径同候选字号。 */
    @JavascriptInterface
    fun setKeycapFont(size: Int, token: String) = guarded(token) {
        if (size !in KEYCAP_FONT_RANGE) {
            pushEvent(
                JSONObject()
                    .put("type", "keycapFontError")
                    .put("code", "BAD_KEYCAP_FONT")
                    .put("message", t(context, "键帽字号选项无效", "Invalid keycap font option")),
            )
            pushState()
            return@guarded
        }
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_KEYCAP_FONT, size).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 拼音字号档位（issue #8）：0=标准 1=大 2=特大。 */
    @JavascriptInterface
    fun setPreeditFont(size: Int, token: String) = guarded(token) {
        if (size !in 0..2) {
            pushEvent(
                JSONObject()
                    .put("type", "preeditFontError")
                    .put("code", "BAD_PREEDIT_FONT")
                    .put("message", t(context, "拼音字号选项无效", "Invalid preedit font option")),
            )
            pushState()
            return@guarded
        }
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_PREEDIT_FONT, size).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 拼音加粗（issue #39-1）：设置页一直在调但桥端缺失——开关从未
     *  落盘，任何 state 回推（改其他设置触发）都把它洗回默认关，表现
     *  为「打开后自动关闭/打开无效」。 */
    @JavascriptInterface
    fun setPreeditBold(bold: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_PREEDIT_BOLD, bold).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 定制键盘只切启用位（issue #39-2）：开关此前只随「保存定制」提交，
     *  拨了不点保存=从未落盘，重进被回读洗回「开」。 */
    @JavascriptInterface
    fun setCustomEnabled(enabled: Boolean, token: String) = guarded(token) {
        customKeysStore.setEnabled(enabled)
        pushState()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
    }



    /** 单手模式：0=关 1=左手 2=右手（#38 直达切换后侧的唯一正式入口；
     *  此前设置页一直在调这个方法但桥端缺失，选择静默失效——键盘上
     *  只能靠三档循环碰运气，循环取消后缺口成回退，补齐）。 */
    @JavascriptInterface
    fun setOneHandMode(mode: Int, token: String) = guarded(token) {
        if (mode !in 0..2) {
            pushEvent(
                JSONObject()
                    .put("type", "oneHandError")
                    .put("code", "BAD_ONE_HAND_MODE")
                    .put("message", t(context, "单手模式取值无效", "Invalid one-hand mode")),
            )
            pushState()
            return@guarded
        }
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_ONE_HAND, mode)
            // 选定某侧时同步侧记忆（P2-3）：设置页选左手/右手后，键盘
            // tile 的「单击=开」必须用新选的侧，不能还是 localStorage
            // 里的旧值（键盘 WebView 没活过就永远不更新）。
            .apply { if (mode in 1..2) putInt(PREF_ONE_HAND_SIDE, mode) }
            .commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 单手压缩比例：0=默认让位 15/25/35=让位占屏宽百分比。 */
    @JavascriptInterface
    fun setOneHandPad(pct: Int, token: String) = guarded(token) {
        if (pct !in ONE_HAND_PAD_CHOICES) {
            pushEvent(
                JSONObject()
                    .put("type", "oneHandError")
                    .put("code", "BAD_ONE_HAND_PAD")
                    .put("message", t(context, "单手压缩比例无效", "Invalid one-hand pad option")),
            )
            pushState()
            return@guarded
        }
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_ONE_HAND_PAD, pct).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 侧边条内容：0=光标控制 1=空白（2=自定义图片已废除，升级为背景图片）。 */
    @JavascriptInterface
    fun setSideContent(mode: Int, token: String) = guarded(token) {
        if (mode !in 0..1) {
            pushEvent(
                JSONObject()
                    .put("type", "sideContentError")
                    .put("code", "BAD_SIDE_CONTENT")
                    .put("message", t(context, "侧边条选项无效", "Invalid side-pad option")),
            )
            pushState()
            return@guarded
        }
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_SIDE_CONTENT, mode).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 原图只经桥一次；在 worker 的解码阶段采样并拒绝超预算长图。 */
    @JavascriptInterface
    fun importBgImage(variant: String, base64: String, token: String) = guarded(token) {
        if (!isValidBgVariant(variant) || base64.length > 23_000_000) return@guarded
        enqueueBgImage(variant) { request ->
            runCatching {
                val bytes = BackgroundImageStore.decodeImport(Base64.decode(base64, Base64.NO_WRAP))
                if (request.applyIfCurrent { installBgImage(variant, bytes, "custom") }) pushState()
            }.onFailure {
                request.applyIfCurrent {
                    pushEvent(JSONObject().put("type", "bgImageError").put("code", "BAD_BG_IMAGE")
                        .put("message", t(context, "图片过大或无法读取，请先缩小图片后重试", "Image is too large or unreadable. Resize it and try again.")))
                    pushState()
                }
            }
        }
    }

    /** 背景图片（variant=light/dark）：设置页压缩到 ≤720px 宽的 JPEG
     *  base64，落盘 + 记录来源，广播让键盘重拉 hello。 */
    @JavascriptInterface
    fun setBgImage(variant: String, base64: String, token: String) = guarded(token) {
        if (!isValidBgVariant(variant)) return@guarded
        enqueueBgImage(variant) { request ->
            try {
                val bytes = Base64.decode(base64, Base64.NO_WRAP)
                if (bytes.isEmpty() || bytes.size > 16 * 1024 * 1024) throw IllegalArgumentException("invalid image size")
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                require(BackgroundImageStore.importSize(bounds.outWidth, bounds.outHeight) == (bounds.outWidth to bounds.outHeight))
                if (request.applyIfCurrent { installBgImage(variant, bytes, "custom") }) pushState()
            } catch (error: Exception) {
                request.applyIfCurrent {
                    pushEvent(
                        JSONObject()
                            .put("type", "bgImageError")
                            .put("code", "BAD_BG_IMAGE")
                            .put("message", t(context, "图片保存失败", "Failed to save the image")),
                    )
                    pushState()
                }
            }
        }
    }

    private fun enqueueBgImage(variant: String, action: (BackgroundImageRequests.Session.Request) -> Unit) = synchronized(lifecycleLock) {
        if (closed) return
        val request = backgroundImages.begin(variant) ?: return
        // 入队与 release 共用生命周期锁，避免检查后 worker 已关闭的窗口。
        worker.execute { if (!closed) action(request) }
    }

    private fun installBgImage(variant: String, bytes: ByteArray, source: String) {
        BackgroundImageStore.install(context, variant, bytes)
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE).edit()
            .putString("bg_image_${variant}_src", source).commit()
        context.sendBroadcast(Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName))
    }

    /** 色彩模式（外观页）：写 theme_mode pref + 广播，键盘 hello 读回
     *  应用到 localStorage/背景图/工具栏图形。 */
    @JavascriptInterface
    fun setThemeMode(mode: String, token: String) = guarded(token) {
        if (mode !in listOf("auto", "light", "dark")) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putString(PREF_THEME_MODE, mode).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 上下滑方向互换（issue #29-2，默认关）。 */
    @JavascriptInterface
    fun setFlickSwap(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_FLICK_SWAP, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 双击 Shift 锁定大写（issue #63，默认开）。 */
    @JavascriptInterface
    fun setDoubleShiftLock(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_DOUBLE_SHIFT_LOCK, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** #31 预置色调（白名单外拒绝）。选预置=放弃自定义色相（滑条归
     *  位到未自定义），预置本身是 CSS 侧六个固定 hue。 */
    @JavascriptInterface
    fun setThemePreset(preset: String, token: String) = guarded(token) {
        if (preset !in THEME_PRESETS) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putString(PREF_THEME_PRESET, preset)
            .putInt(PREF_THEME_HUE, -1).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** #31 色相滑条：hue=-1 恢复未自定义（回预置/默认），0..360 落盘。 */
    @JavascriptInterface
    fun setThemeHue(hue: Int, token: String) = guarded(token) {
        if (hue !in -1..360) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_THEME_HUE, hue).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 英文词候选位置（-1 auto / 1 / 3 / 5）。 */
    @JavascriptInterface
    fun setEnglishPos(pos: Int, token: String) = guarded(token) {
        if (pos !in intArrayOf(-1, 1, 3, 5)) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_ENGLISH_POS, pos).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 皮肤：键面色调（-1=继承背景组）。 */
    @JavascriptInterface
    fun setKeyHue(hue: Int, token: String) = guarded(token) {
        if (hue !in -1..360) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_KEY_HUE, hue).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 皮肤：键面饱和度（-1=继承背景组；0..100=显式浓度，100=全彩）。 */
    @JavascriptInterface
    fun setKeySat(sat: Int, token: String) = guarded(token) {
        if (sat !in -1..100) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_KEY_SAT, sat).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** #61 亮度偏移（原色亮度-50，三轮）：[-50,50] 落盘，0=无偏移。 */
    @JavascriptInterface
    fun setThemeL(offset: Int, token: String) = guarded(token) {
        if (offset !in -50..50) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_THEME_L, offset).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** #61 键面组亮度偏移：-1=跟随键盘组（整原色跟随），[-50,50] 落盘。 */
    @JavascriptInterface
    fun setKeyL(offset: Int, token: String) = guarded(token) {
        if (offset != -1 && offset !in -50..50) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_KEY_L, offset).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 饱和度滑条（黑白灰）：0..100 落盘，100=全彩默认。 */
    @JavascriptInterface
    fun setThemeSat(sat: Int, token: String) = guarded(token) {
        if (sat !in 0..100) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_THEME_SAT, sat).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 键帽不透明度（0-100）。 */
    @JavascriptInterface
    fun setKeyOpacity(pct: Int, token: String) = guarded(token) {
        if (pct !in 0..100) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_KEY_OPACITY, pct).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 空格横滑组合内拼音光标（#103，默认开，可手动关）。 */
    @JavascriptInterface
    fun setPreeditScrub(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_PREEDIT_SCRUB, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    @JavascriptInterface
    fun setInputOption(name: String, value: String, token: String) = guarded(token) {
        if (!InputExperiencePrefs.set(context, name, value)) return@guarded
        if (name == "clipboardMaxItems" || name == "clipboardBudgetMiB") {
            com.feelime.ime.panel.ClipboardStore(context).enforceLimits()
        }
        context.sendBroadcast(Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName))
        pushState()
    }

    /** 底行符号/数字分键（#113，默认关）。 */
    @JavascriptInterface
    fun setBottomSymSplit(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_BOTTOM_SYM_SPLIT, on).apply {
                if (on) putBoolean("input_numberFirst", false)
            }.commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 按键气泡开关（issue #30-1，默认关）。 */
    @JavascriptInterface
    fun setCnEnComposingGuard(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_CN_EN_COMPOSING_GUARD, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 语音就绪震动（公众号 NULL，默认关）。 */
    @JavascriptInterface
    fun setVoiceReadyHaptic(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_VOICE_READY_HAPTIC, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** #115-1（2026-11-19 定罪）：此方法曾漏 @JavascriptInterface——
     *  桥上不可见，设置页拨开关 call() 静默失败，「打开又自己关掉」
     *  实为从未写盘。同类坑 mock 测不出（录制桥假的，方法恒存在）。 */
    @JavascriptInterface
    fun setKeyBubble(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_KEY_BUBBLE, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    @JavascriptInterface
    fun setVoiceFirst(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_VOICE_FIRST, on).commit()
        context.sendBroadcast(Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName))
        pushState()
    }

    @JavascriptInterface
    fun setKeyShadow(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_KEY_SHADOW, on).commit()
        context.sendBroadcast(Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName))
        pushState()
    }

    @JavascriptInterface
    fun setPinyinLowercase(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_PINYIN_LOWERCASE, on).commit()
        context.sendBroadcast(Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName))
        pushState()
    }

    @JavascriptInterface
    fun setPairedSymbols(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_PAIRED_SYMBOLS, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 成对符号分组勾选：group=cn|en，symbols=勾选的左符号字符拼接。
     *  按目录过滤后落盘（顺序随目录，非法字符丢弃）。 */
    @JavascriptInterface
    fun setPairedSymbolGroup(group: String, symbols: String, token: String) = guarded(token) {
        val catalog = when (group) {
            "cn" -> com.feelime.ime.engine.TextInputCoordinator.PAIRED_CN_OPEN
            "en" -> com.feelime.ime.engine.TextInputCoordinator.PAIRED_EN_OPEN
            else -> return@guarded
        }
        val key = if (group == "cn") PREF_PAIRED_SYMBOLS_CN else PREF_PAIRED_SYMBOLS_EN
        val normalized = catalog.filter { symbols.contains(it) }.joinToString("")
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putString(key, normalized).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 气泡停留时长（验收 2026-09-24）：0=立即隐藏，250/400/600ms 档。 */
    @JavascriptInterface
    fun setBubbleLinger(ms: Int, token: String) = guarded(token) {
        if (ms !in BUBBLE_LINGER_STEPS.asList()) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_BUBBLE_LINGER, ms).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** toast 停留时长（300-10000ms）。越界静默夹紧回默认，不回错误：
     *  滑杆本身已限幅，越界只可能来自旧版本写入的脏值。 */
    @JavascriptInterface
    fun setToastMs(ms: Int, token: String) = guarded(token) {
        val clamped = if (ms in TOAST_MS_RANGE) ms else 1600
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putInt(PREF_TOAST_MS, clamped).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }


    /** 外观页预览：让 IME 显示/收起真实键盘（service 自己 show self）。 */
    @JavascriptInterface
    fun previewKeyboard(show: Boolean, token: String) = guarded(token) {
        if (!show) host.hideKeyboard()
        context.sendBroadcast(
            Intent(ACTION_PREVIEW_KEYBOARD)
                .setPackage(context.packageName)
                .putExtra("show", show),
        )
    }

    /** 键盘高度（竖屏，入参 CSS px；0=恢复默认）。写 pref 后广播，service
     *  侧统一重读 override（拖拽调节的 setKeyboardHeight 也落同一 pref，
     *  两条路收敛到同一真相源）。pref 的既存语义是物理 px（拖拽路径
     *  flushHeightPref 写 clamped 物理值），这里写盘必须 ×density 对齐，
     *  否则广播重读后窗口高度塌成 1/3、键位被裁（真机实录）。 */
    @JavascriptInterface
    fun setKbHeight(px: Int, token: String) = guarded(token) {
        val (min, max) = readKbHeightBounds(context)
        val density = context.resources.displayMetrics.density
        val value = when {
            px <= 0 -> 0
            else -> px.coerceIn(min, max)
        }
        val prefs = context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        if (value == 0) {
            prefs.edit().remove(KB_HEIGHT_PORTRAIT_KEY).commit()
        } else {
            prefs.edit().putInt(KB_HEIGHT_PORTRAIT_KEY, Math.round(value * density)).commit()
        }
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 「无」：删除该组背景图（回到纯色背景）。 */
    @JavascriptInterface
    fun clearBgImage(variant: String, token: String) = guarded(token) {
        if (!isValidBgVariant(variant)) return@guarded
        enqueueBgImage(variant) { request ->
            if (request.applyIfCurrent {
                bgImageFile(context, variant).delete()
                context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
                    .edit().remove("bg_image_" + variant + "_src").commit()
                context.sendBroadcast(
                    Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
                )
            }) pushState()
        }
    }

    /** 内置背景图（随包 assets，设置页直接选用）：从 assets 拷贝到该组
     *  落盘位，省一遍 base64 编解码。variant 只认 light/dark。 */
    @JavascriptInterface
    fun setBuiltinBgImage(variant: String, token: String) = guarded(token) {
        if (!isValidBgVariant(variant)) {
            pushEvent(
                JSONObject()
                    .put("type", "bgImageError")
                    .put("code", "BAD_BG_IMAGE")
                    .put("message", t(context, "图片保存失败", "Failed to save the image")),
            )
            return@guarded
        }
        enqueueBgImage(variant) { request ->
            try {
                val bytes = context.assets.open("settings/bg-$variant.jpg").use { it.readBytes() }
                if (request.applyIfCurrent { installBgImage(variant, bytes, "builtin") }) pushState()
            } catch (error: Exception) {
                request.applyIfCurrent {
                    pushEvent(
                        JSONObject()
                            .put("type", "bgImageError")
                            .put("code", "BAD_BG_IMAGE")
                            .put("message", t(context, "图片保存失败", "Failed to save the image")),
                    )
                }
            }
        }
    }




    /** 中文联想开关（docs/design/association.md §4）：落盘 + 广播重推
     *  hello；关掉时的联想清屏由 service 的 keyboardPrefsReceiver 处理。 */
    @JavascriptInterface
    fun setAssociation(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_ASSOCIATION, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 联想让位态退格清联想（issue #46）：落盘 + 广播重推 hello。 */
    @JavascriptInterface
    fun setBackspaceAssoc(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_BACKSPACE_ASSOC, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 万象 / 键功能引导（issue #45）：落盘 + 广播重推 hello。 */
    @JavascriptInterface
    fun setWxSlash(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_WX_SLASH, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 日期时间快捷候选开关：落盘 + 广播重推 hello，键盘侧
     *  dynamicCandidatesFor 直接按 hello 字段 gate。 */
    @JavascriptInterface
    fun setDynamicDateTime(on: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_DYNAMIC_DATETIME, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 自定义短语（issue #17）：itemsJson = [{text,code}] 全量保存。
     * 壳侧落盘 json + 派生/删除 custom_phrase.txt，随后广播让 IME 整
     * 引擎重载（stabledb 只在引擎生命周期加载一次）。词条校验：text
     * 非空、code 为 1..16 位字母（大小写归一），上限 200 条。 */
    @JavascriptInterface
    fun saveCustomPhrases(itemsJson: String, enabled: Boolean, token: String) = guarded(token) {
        val items = ArrayList<Pair<String, String>>()
        // #81 手动位次：表单可带 rank（1-9；缺失/0=清除该词位次）。
        val formRanks = LinkedHashMap<String, Int>()
        val parseError = try {
            val array = JSONArray(itemsJson)
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val text = item.optString("text").trim()
                val code = item.optString("code").trim().lowercase()
                if (text.isEmpty()) continue
                if (!Regex("^[a-z;]{1,16}$").matches(code)) {
                    pushEvent(
                        JSONObject()
                            .put("type", "customPhrasesError")
                            .put("code", "BAD_PHRASE_CODE")
                            .put("message", t(context, "输入码需为 1-16 位字母", "Code must be 1-16 letters")),
                    )
                    return@guarded
                }
                items.add(text to code)
                // 严格整数：optInt 会把 2.5 截成 2、1e1 当 1（review P2）。
                val rankRaw = item.optDouble("rank", 0.0)
                if (rankRaw == Math.floor(rankRaw) && !rankRaw.isInfinite()
                    && rankRaw.toInt() in 1..9) {
                    formRanks[text] = rankRaw.toInt()
                }
            }
            false
        } catch (_: Exception) {
            true
        }
        if (parseError || items.size > com.feelime.ime.engine.CustomPhraseStore.MAX_SYMBOL_ITEMS) {
            pushEvent(
                JSONObject()
                    .put("type", "customPhrasesError")
                    .put("code", "BAD_PHRASES_PAYLOAD")
                    .put("message", t(context, "词表格式错误", "Invalid phrase list")),
            )
            return@guarded
        }
        // 手管 items 全量重发不触碰导入段（imported 由导入/清空入口专管）；
        // #81 rank 按词面分桶：手管表单决定手管词的 rank，导入词原样保留。
        // 边界（review P2-4 定档）：同词面双表（手管与导入同词不同码）时
        // 表单清位清不掉导入侧的 rank、重导入会覆盖手管侧——「每词一个
        // 位置」以最后一次显式动作（导入）为准，边缘场景接受。
        val state = com.feelime.ime.engine.CustomPhraseStore.load(context)
        val importedTexts = state.imported.map { it.first }.toSet()
        val ranks = state.symbolRanks.filterKeys { it in importedTexts } + formRanks
        com.feelime.ime.engine.CustomPhraseStore.save(
            context, enabled, items, imported = state.imported, user = state.user,
            englishEnabled = state.englishEnabled,
            symbolRanks = ranks, rankAll = state.rankAll,
            symbolFreqSort = state.symbolFreqSort,
        )
        context.sendBroadcast(
            Intent(ACTION_CUSTOM_PHRASES_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** #81 总开关：未指定位置的符号词按使用词频排序（默认关）。 */
    @JavascriptInterface
    fun setSymbolFreqSort(enabled: Boolean, token: String) = guarded(token) {
        val state = com.feelime.ime.engine.CustomPhraseStore.load(context)
        if (state.symbolFreqSort == enabled) return@guarded
        com.feelime.ime.engine.CustomPhraseStore.save(
            context, state.enabled, state.items, imported = state.imported, user = state.user,
            englishEnabled = state.englishEnabled,
            symbolRanks = state.symbolRanks, rankAll = state.rankAll,
            symbolFreqSort = enabled,
        )
        context.sendBroadcast(
            Intent(ACTION_CUSTOM_PHRASES_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** #29-3 英文词直出开关：重派生 custom_phrase.txt 的 english 段并
     *  广播引擎重载。内置词表常驻（不进增删 UI），只做整体开关。 */
    @JavascriptInterface
    fun setEnglishWords(enabled: Boolean, token: String) = guarded(token) {
        val state = com.feelime.ime.engine.CustomPhraseStore.load(context)
        if (state.englishEnabled == enabled) return@guarded
        com.feelime.ime.engine.CustomPhraseStore.save(
            context, state.enabled, state.items, imported = state.imported, user = state.user,
            englishEnabled = enabled,
            symbolRanks = state.symbolRanks, rankAll = state.rankAll,
            symbolFreqSort = state.symbolFreqSort,
        )
        context.sendBroadcast(
            Intent(ACTION_CUSTOM_PHRASES_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 自造词（issue #29-5）：词库管理里手动维护的用户词表，独立于
     *  符号词（items）与导入表（imported），不受符号词开关 gating。
     *  校验：text 非空、code 1..48 位字母（真实拼音串比符号码长），
     *  上限 200 条。 */
    @JavascriptInterface
    fun saveUserWords(itemsJson: String, token: String) = guarded(token) {
        val items = ArrayList<Pair<String, String>>()
        val parseError = try {
            val array = JSONArray(itemsJson)
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val text = item.optString("text").trim()
                val code = item.optString("code").trim().lowercase()
                if (text.isEmpty()) continue
                if (code.isEmpty()) {
                    // 自动注音（#29-5 验收）：码留空=只输词。user 段只存主码
                    // （词频最高组合，UI 一词一行）；deriveTxt 落 txt 时对
                    // user 段做 autoPinyinCodes 全组合展开（多音字）再叠双
                    // 拼键序。含无法注音字符（字母/数字）回落为要求手输码。
                    val auto = com.feelime.ime.engine.CustomPhraseStore.autoPinyinCodes(context, text)
                    if (auto.isEmpty()) {
                        pushEvent(
                            JSONObject()
                                .put("type", "userWordsError")
                                .put("code", "AUTO_PINYIN_FAILED")
                                .put("message", t(context,
                                    "「" + text.take(8) + "」含无法自动注音的字符，请手动填写输入码",
                                    "\"" + text.take(8) + "\" needs a manual code (non-Han characters)")),
                        )
                        return@guarded
                    }
                    items.add(text to auto[0])
                    continue
                }
                if (!Regex("^[a-z;]{1,48}$").matches(code)) {
                    pushEvent(
                        JSONObject()
                            .put("type", "userWordsError")
                            .put("code", "BAD_PHRASE_CODE")
                            .put("message", t(context, "输入码需为 1-48 位字母", "Code must be 1-48 letters")),
                    )
                    return@guarded
                }
                items.add(text to code)
            }
            false
        } catch (_: Exception) {
            true
        }
        if (parseError || items.size > 200) {
            pushEvent(
                JSONObject()
                    .put("type", "userWordsError")
                    .put("code", "BAD_PHRASES_PAYLOAD")
                    .put("message", t(context, "词表格式错误", "Invalid phrase list")),
            )
            return@guarded
        }
        val state = com.feelime.ime.engine.CustomPhraseStore.load(context)
        com.feelime.ime.engine.CustomPhraseStore.save(
            context, state.enabled, state.items, imported = state.imported, user = items,
            englishEnabled = state.englishEnabled,
            symbolRanks = state.symbolRanks, rankAll = state.rankAll,
            symbolFreqSort = state.symbolFreqSort,
        )
        context.sendBroadcast(
            Intent(ACTION_CUSTOM_PHRASES_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 词库导入（issue #37）：SAF 选中的 rime .dict.yaml 解析后进
     *  CustomPhraseStore 的 imported 段（替换式——再导一次即换表）。
     *  与 saveCustomPhrases 同一重载链路（广播 + state 重推）。
     *  Called by SetupActivity after ACTION_OPEN_DOCUMENT returns. */
    fun importDictFromUri(uri: Uri) = synchronized(lifecycleLock) {
        if (closed) return
        worker.execute {
            val result = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                    val state = com.feelime.ime.engine.CustomPhraseStore.load(context)
                    com.feelime.ime.engine.DictYamlImporter.parse(
                        it, existing = state.items.toSet(),
                    )
                } ?: return@execute pushDictImportedEvent(0, 0, "DICT_READ_FAILED")
            }.getOrElse {
                Log.w(TAG, "dict import read failed", it)
                return@execute pushDictImportedEvent(0, 0, "DICT_READ_FAILED")
            }
            if (result.items.isEmpty()) {
                pushDictImportedEvent(0, result.skipped, "DICT_EMPTY")
                return@execute
            }
            val state = com.feelime.ime.engine.CustomPhraseStore.load(context)
            // #81 位置列：导入是替换式换表——旧导入词的 rank 随表清掉，
            // 手管词（items 表单）的 rank 保留，新表的 ranks 覆盖并入。
            // #107 rankAll 同步替换：仅声明表（columns 含 rank）导入时
            // 非空，无声明/换了普通表=清空（回到 #81 仅符号词语义）。
            val managedTexts = state.items.map { it.first }.toSet()
            val ranks = state.symbolRanks.filterKeys { it in managedTexts } + result.ranks
            val rankAll = if (result.rankDeclared) result.ranks.keys.toSet() else emptySet()
            com.feelime.ime.engine.CustomPhraseStore.save(
                context, state.enabled, state.items, imported = result.items, user = state.user,
                englishEnabled = state.englishEnabled,
                symbolRanks = ranks, rankAll = rankAll,
                symbolFreqSort = state.symbolFreqSort,
            )
            context.sendBroadcast(
                Intent(ACTION_CUSTOM_PHRASES_CHANGED).setPackage(context.packageName),
            )
            pushDictImportedEvent(
                result.items.size,
                result.skipped + result.truncated,
                if (result.truncated > 0) "DICT_TRUNCATED" else null,
            )
            pushState()
        }
    }

    /** SAF 选择器由宿主 Activity 起（Host.openDictDocument），token 走
     *  guarded 只做存活校验。 */
    @JavascriptInterface
    fun openDictDocument(token: String) = guarded(token) {
        host.openDictDocument()
    }

    /** #30-2 自定义按键音效：SAF 选择音频文件，宿主 Activity 起选择器，
     *  结果经 importKeySoundFromUri 落地。 */
    @JavascriptInterface
    fun openKeySoundDocument(token: String) = guarded(token) {
        host.openKeySoundDocument()
    }

    /** 清空导入词（手管 items 不动）。 */
    @JavascriptInterface
    fun clearImportedDict(token: String) = guarded(token) {
        val state = com.feelime.ime.engine.CustomPhraseStore.load(context)
        if (state.imported.isEmpty()) return@guarded
        com.feelime.ime.engine.CustomPhraseStore.save(
            context, state.enabled, state.items, imported = emptyList(), user = state.user,
            englishEnabled = state.englishEnabled,
            // rankAll 不透传（默认空集）：清空导入=清空声明表的词面集合。
            symbolRanks = state.symbolRanks, symbolFreqSort = state.symbolFreqSort,
        )
        context.sendBroadcast(
            Intent(ACTION_CUSTOM_PHRASES_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 基底词库换装（issue #23）：SAF 选择器由宿主起（Host.openBaseDictDocument）。
     *  编译在 BaseDictInstaller 自己的单线程上跑，事件经 [pushEvent] 直推。 */
    @JavascriptInterface
    fun openBaseDictDocument(token: String) = guarded(token) {
        host.openBaseDictDocument()
    }

    /** Called by SetupActivity after the base-dict SAF picker returns. */
    fun installBaseDict(uri: android.net.Uri, displayName: String) = synchronized(lifecycleLock) {
        if (closed) return
        if (com.feelime.ime.engine.BaseDictInstaller.isBuilding()) return
        com.feelime.ime.engine.BaseDictInstaller.installAsync(
            context, uri, displayName,
            pushEvent = { payload -> pushEvent(payload) },
            onFinished = { pushState() },
        )
        pushState()
    }

    /** #20 音形码表导入：同基底换装通道形态（SAF 由宿主起，编译在
     *  BaseDictInstaller 单线程跑，与基底导入互斥）。 */
    @JavascriptInterface
    fun openFlypyDocument(token: String) = guarded(token) {
        host.openFlypyDocument()
    }

    /** Called by SetupActivity after the flypy SAF picker returns. */
    fun installFlypy(uri: android.net.Uri, displayName: String) = synchronized(lifecycleLock) {
        if (closed) return
        if (com.feelime.ime.engine.BaseDictInstaller.isBuilding()) return
        com.feelime.ime.engine.BaseDictInstaller.installFlypyAsync(
            context, uri, displayName,
            pushEvent = { payload -> pushEvent(payload) },
            onFinished = { pushState() },
        )
        pushState()
    }

    /** #20 移除音形码表（删设备端编译产物 + 留档）。 */
    @JavascriptInterface
    fun clearFlypy(token: String) = guarded(token) {
        if (com.feelime.ime.engine.BaseDictInstaller.isBuilding()) return@guarded
        com.feelime.ime.engine.BaseDictInstaller.revertFlypyAsync(
            context,
            pushEvent = { payload -> pushEvent(payload) },
            onFinished = { pushState() },
        )
    }

    /** #7 激活已导入槽（优先复用编译结果，免 SAF）。token 恒末位（JS call()
     *  统一追加）——曾写成首位，点槽激活被 token 门闸静默拒绝。 */
    @JavascriptInterface
    fun activateBaseDictSlot(slotId: String, token: String) = guarded(token) {
        if (com.feelime.ime.engine.BaseDictInstaller.isBuilding()) return@guarded
        com.feelime.ime.engine.BaseDictInstaller.activateAsync(
            context,
            slotId,
            pushEvent = { payload -> pushEvent(payload) },
            onFinished = { pushState() },
        )
        pushState()
    }

    /** #7 删除已导入槽（激活槽先回内置）。token 恒末位（同上）。 */
    @JavascriptInterface
    fun deleteBaseDictSlot(slotId: String, token: String) = guarded(token) {
        if (com.feelime.ime.engine.BaseDictInstaller.isBuilding()) return@guarded
        com.feelime.ime.engine.BaseDictInstaller.deleteSlot(
            context,
            slotId,
            pushEvent = { payload -> pushEvent(payload) },
            onFinished = { pushState() },
        )
        pushState()
    }

    /** 恢复内置 frost 词库（保留词库槽及编译缓存）。 */
    @JavascriptInterface
    fun clearBaseDict(token: String) = guarded(token) {
        if (com.feelime.ime.engine.BaseDictInstaller.isBuilding()) return@guarded
        com.feelime.ime.engine.BaseDictInstaller.revertAsync(
            context,
            pushEvent = { payload -> pushEvent(payload) },
            onFinished = { pushState() },
        )
        pushState()
    }

    private fun pushDictImportedEvent(count: Int, skipped: Int, warnCode: String?) {
        val message = when (warnCode) {
            "DICT_READ_FAILED" -> t(context, "读取文件失败", "Failed to read the file")
            "DICT_EMPTY" -> t(context, "没有可导入的词条", "No importable entries found")
            "DICT_TRUNCATED" -> t(
                context,
                "已导入 $count 条（超出上限的部分被截断，共跳过 $skipped 行）",
                "Imported $count entries (rest truncated, $skipped lines skipped)",
            )
            else -> t(context, "已导入 $count 条", "Imported $count entries")
        }
        pushEvent(
            JSONObject()
                .put("type", "dictImported")
                .put("count", count)
                .put("skipped", skipped)
                .put("code", warnCode ?: "OK")
                .put("message", message),
        )
    }

    /** 按键反馈开关（issue #5 问题 2）：落盘生效（键盘每次按键都调
     * keyFeedback，原生按当前偏好决定发声/振动）+ 广播重推 hello——
     * 快捷设置 tile 的开/关回读靠它。 */
    @JavascriptInterface
    fun setKeySound(on: Boolean, token: String) = guarded(token) {
        applyKeyFeedbackPref(PREF_KEY_SOUND, on)
    }

    /** #30-2 音效风格：default/keypress/custom（custom 需文件已在，
     *  否则拒绝并回推 state 让页面回读）。 */
    @JavascriptInterface
    fun setKeySoundStyle(style: String, token: String) = guarded(token) {
        if (style != KEY_SOUND_STYLE_DEFAULT && style != KEY_SOUND_STYLE_KEYPRESS &&
            style != KEY_SOUND_STYLE_CUSTOM
        ) return@guarded
        if (style == KEY_SOUND_STYLE_CUSTOM && !keySoundFile(context).isFile) return@guarded
        if (style == keySoundStyle(context)) return@guarded
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putString(PREF_KEY_SOUND_STYLE, style).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 清除自定义音效文件并回退默认风格。 */
    @JavascriptInterface
    fun clearKeySoundFile(token: String) = guarded(token) {
        keySoundFile(context).delete()
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE).edit()
            .putString(PREF_KEY_SOUND_STYLE, KEY_SOUND_STYLE_DEFAULT)
            .putString(PREF_KEY_SOUND_NAME, "")
            .commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** #30-2 SAF 结果：拷贝音频到 filesDir/key-sound/custom（大小上限
     *  2MB——按键音是短音效，SoundPool 的合理域），置风格 custom，
     *  广播让 IME 侧重载播放配置。
     *  codex 评审 P1-4 收口：拷贝走 worker（主线程整段复制会卡设置页）、
     *  限量读（超 2MB+1 立即中断，云端大文件不再全量落盘）、写独立临时
     *  文件成功后原子替换——失败路径只清临时文件，旧音效原样保留。 */
    fun importKeySoundFromUri(uri: Uri) {
        if (closed) return
        runCatching {
            worker.execute {
                if (closed) return@execute
                val name = runCatching {
                    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                    }
                }.getOrNull() ?: "sound"
                val dir = java.io.File(context.filesDir, "key-sound")
                dir.mkdirs()
                val tmp = java.io.File(dir, "custom.tmp")
                // 复制与替换全程 runCatching + finally 清理（codex 二轮
                // P2-4）：替换阶段抛异常不能逃出 worker（进程级未捕获），
                // 临时文件不残留，页面收到统一的失败事件。
                var reason = "OPEN_FAILED"
                val ok = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        java.io.FileOutputStream(tmp).use { out ->
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                total += read
                                if (total > KEY_SOUND_MAX_BYTES) {
                                    reason = "TOO_LARGE_OR_BAD"
                                    return@runCatching false
                                }
                                out.write(buffer, 0, read)
                            }
                            total > 0
                        }
                    } ?: false
                }.getOrDefault(false)
                if (ok) {
                    // 保旧替换（codex 三轮 P2-4 / 四轮收口）：Android 的
                    // REPLACE_EXISTING 是先删后改名，改名失败旧音效会蒸发。
                    // 备份失败就不动旧文件（放弃替换）；回滚失败保留备份
                    // （那是唯一副本），只在替换成功或回滚成功后清备份。
                    val target = keySoundFile(context)
                    val backup = java.io.File(dir, "custom.bak")
                    val hadOld = target.isFile
                    val backupOk = !hadOld ||
                        runCatching {
                            java.nio.file.Files.copy(
                                target.toPath(), backup.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            )
                        }.isSuccess
                    var replaced = false
                    if (backupOk) {
                        replaced = runCatching {
                            java.nio.file.Files.move(
                                tmp.toPath(), target.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            )
                            true
                        }.getOrDefault(false)
                    }
                    var rolledBack = replaced
                    if (!replaced && hadOld && backupOk) {
                        rolledBack = runCatching {
                            java.nio.file.Files.move(
                                backup.toPath(), target.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            )
                            true
                        }.getOrDefault(false)
                    }
                    if (rolledBack) backup.delete()
                    if (!replaced) reason = "REPLACE_FAILED"
                    if (replaced) {
                        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE).edit()
                            .putString(PREF_KEY_SOUND_STYLE, KEY_SOUND_STYLE_CUSTOM)
                            .putString(PREF_KEY_SOUND_NAME, name)
                            .commit()
                        context.sendBroadcast(
                            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
                        )
                    }
                    if (replaced) {
                        pushState()
                        return@execute
                    }
                }
                tmp.delete()
                pushEvent(
                    JSONObject()
                        .put("type", "keySoundError")
                        .put("code", reason)
                        .put("message", t(context, "音效文件不可用（需 2MB 内的音频）", "Key sound file unusable (audio within 2MB)")),
                )
            }
        }.onFailure { Log.w(TAG, "key-sound import rejected", it) }
    }

    @JavascriptInterface
    fun setKeyHaptic(on: Boolean, token: String) = guarded(token) {
        applyKeyFeedbackPref(PREF_KEY_HAPTIC, on)
    }

    private fun applyKeyFeedbackPref(key: String, on: Boolean) {
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(key, on).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** 手感微调（mode-fallback §4）：三值一起提交，-1 表示不变。 */
    @JavascriptInterface
    fun setFeelOptions(scrubSpeed: Int, holdMs: Int, popupSnap: Int, token: String) = guarded(token) {
        val valid = (scrubSpeed == -1 || scrubSpeed in 1..5) &&
            (holdMs == -1 || holdMs in FEEL_HOLD_STEPS) &&
            (popupSnap == -1 || popupSnap in 0..2)
        if (!valid) {
            pushEvent(
                JSONObject()
                    .put("type", "feelOptionsError")
                    .put("code", "BAD_FEEL_OPTION")
                    .put("message", t(context, "手感参数无效", "Invalid feel tuning option")),
            )
            pushState()
            return@guarded
        }
        context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
            .edit().apply {
                if (scrubSpeed != -1) putInt(PREF_FEEL_SCRUB_SPEED, scrubSpeed)
                if (holdMs != -1) putInt(PREF_FEEL_HOLD_MS, holdMs)
                if (popupSnap != -1) putInt(PREF_FEEL_POPUP_SNAP, popupSnap)
            }.commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    /** Persist the UI language choice independently of the input mode. */
    @JavascriptInterface
    fun setUiLanguage(choice: String, token: String) = guarded(token) {
        if (!UiLanguage.setChoice(context, choice)) {
            pushEvent(
                JSONObject()
                    .put("type", "uiLanguageError")
                    .put("code", "BAD_UI_LANGUAGE")
                    .put("message", t(context, "界面语言选项无效", "Invalid interface language choice")),
            )
            return@guarded
        }
        // The preference listener also refreshes an already-open page (and
        // notifies the IME service); this direct push guarantees a response
        // even when Android dispatches the listener on a later main-loop turn.
        pushState()
        host.onSettingsChanged()
    }

    @JavascriptInterface
    fun setAutoUpdateCheck(enabled: Boolean, token: String) = guarded(token) {
        context.getSharedPreferences("keyboard_update", Context.MODE_PRIVATE)
            .edit().putBoolean(STATE_AUTO_CHECK_ENABLED, enabled).commit()
        pushState()
        if (enabled) maybeAutoCheck()
    }

    /** 诊断记录开关（双拼字母直上屏故障分析）：打开后 IME 采集引擎
     *  降级链路事件（不含任何文本内容），「复制诊断信息」导出。 */
    @JavascriptInterface
    fun setDiagnostics(on: Boolean, token: String) = guarded(token) {
        Diagnostics.setEnabled(context, on)
        context.sendBroadcast(Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName))
        pushState()
    }

    /** 组装诊断导出为文本文件并弹出系统分享面板（微信/邮件等均可收），
     *  返回文件名供 JS 提示。不再进剪贴板（2026-09-18 用户反馈）。 */
    @JavascriptInterface
    fun exportDiagnostics(token: String) = guarded(token) {
        Diagnostics.refresh(context)
        val tombstones = Diagnostics.tombstoneAttachments()
        val events = Diagnostics.snapshot()
        val header = listOf(
            "Feelime 诊断导出 ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date())}",
            "app=${BuildConfig.VERSION_NAME} keyboard=${keyboardVersion()} " +
                "android=${android.os.Build.VERSION.SDK_INT} device=${android.os.Build.MODEL}",
            Diagnostics.liveState,
            "events=${Diagnostics.totalLogged()} logged, ${events.size} lines exported",
            "--- events ---",
        )
        // v3：tombstone 全量 base64 内嵌（崩溃取证——native 栈在系统
        // protobuf 里，报告人只导这份 txt 就带上完整证据，host 离线解）。
        val tombstoneLines = tombstones.flatMap { attachment ->
            val b64 = android.util.Base64.encodeToString(attachment.bytes, android.util.Base64.NO_WRAP)
            listOf("--- tombstone ${attachment.name} bytes=${attachment.bytes.size} " +
                "sha256=${attachment.sha256} truncated=${attachment.truncated} base64 ---") + b64.chunked(120)
        }
        val text = (header + events + tombstoneLines).joinToString("\n")
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val file = File(File(context.cacheDir, "exports"), "feelime-diagnostics-$stamp.txt")
        file.parentFile?.mkdirs()
        file.writeText(text)
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, file.name)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                // IME service 无任务栈，分享面板必须 NEW_TASK
                context.startActivity(
                    Intent.createChooser(send, file.name)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { Log.w(TAG, "exportDiagnostics failed", it) }
        }
    }

    @JavascriptInterface
    fun downloadModel(id: String, source: String, token: String) = guarded(token) {
        // 整套 id（DefaultModelSet.ID / XasrModelSet.ID）也走这里：按还缺的
        // 成员合计确认流量。没什么可下时也推一次状态：成员都好后卡片上残留的
        // 整套错误在这时清掉。
        val request = downloadRequest(id) ?: run {
            pushEvent(JSONObject().put("type", "modelDownloadEnded").put("id", id))
            if (isModelSet(id)) pushState()
            return@guarded
        }
        val targets = if (isModelSet(id)) modelSetQueue(id) else modelStore.manifest().models.filter { it.id == id }
        if (targets.any { !supportsSource(it, source) }) {
            pushModelError(id, "INVALID_MODEL_SOURCE")
            return@guarded
        }
        val result = modelDownloadGate.request(request.copy(source = source), networkDecision())
        when (result.action) {
            ModelDownloadGateAction.START -> startRequestedDownload(id, allowMetered = false, source = source)
            ModelDownloadGateAction.ASK -> {
                val request = result.request ?: return@guarded
                pushEvent(
                    JSONObject()
                        .put("type", "modelDownloadConfirmation")
                        .put("id", request.id)
                        .put("name", request.name)
                        .put("bytes", request.bytes),
                )
            }
            ModelDownloadGateAction.NO_NETWORK -> pushModelError(id, "NO_NETWORK")
            ModelDownloadGateAction.REJECTED,
            ModelDownloadGateAction.STALE -> pushModelError(id, "STALE_CONFIRMATION")
        }
    }

    @JavascriptInterface
    fun openModelDocument(id: String, token: String) = guarded(token) {
        val model = modelStore.manifest().models.firstOrNull { it.id == id }
        when {
            // 整套没有「一包导入」：页面让用户挑单个成员导入。
            isModelSet(id) -> pushModelError(id, "MODEL_IMPORT_FAILED", IMPORT_NOT_OFFERED)
            model == null -> pushModelError(id, "MODEL_IMPORT_FAILED", "未知模型")
            !model.importable -> pushModelError(id, "MODEL_IMPORT_FAILED", IMPORT_NOT_OFFERED)
            else -> host.openModelDocument(id)
        }
    }

    /** Select a local ZIP through Android's document provider. This path never
     * constructs a URL or enters the network downloader. */
    @JavascriptInterface
    fun openKeyboardDocument(token: String) = guarded(token) {
        host.openKeyboardDocument()
    }

    // ---- loadable keyboards (独立键盘包) --------------------------------

    private class PendingAddonInstall(
        val zip: File,
        val id: String,
        val source: String,
        val kind: String = "signature",
        val oldVersion: String = "",
        val newVersion: String = "",
    )

    private var pendingAddonInstall: PendingAddonInstall? = null

    private fun pushAddonError(code: String, detail: String) {
        pushEvent(
            JSONObject()
                .put("type", "keyboardAddonError")
                .put("code", code)
                .put("message", detail),
        )
    }

    /** 选中键盘（内置 id 或 `addon:<pkgId>`）。只写偏好并广播；运行中的
     *  IME 通过配置对比重建会话，设置页自己刷新状态。 */
    @JavascriptInterface
    fun selectKeyboard(id: String, token: String) = guarded(token) {
        val descriptor = com.feelime.ime.engine.KeyboardCatalog.find(context, id)
        if (descriptor == null) {
            pushAddonError("UNKNOWN_KEYBOARD", id)
            return@guarded
        }
        if (descriptor.unavailable != null) {
            pushAddonError("KEYBOARD_UNAVAILABLE", descriptor.unavailable)
            return@guarded
        }
        if (descriptor.addon &&
            descriptor.inputMode == com.feelime.ime.engine.InputMode.DOUBLE_PINYIN
        ) {
            val addon = descriptor.addonData ?: return@guarded
            val scheme = com.feelime.ime.engine.DoublePinyinScheme.resolve(context)
            if (scheme !in addon.variants) {
                val only = com.feelime.ime.engine.KeyboardCatalog.onlyScheme(addon)
                if (only == null) {
                    pushAddonError(
                        "SCHEME_UNSUPPORTED",
                        addon.variants.keys.joinToString(","),
                    )
                    return@guarded
                }
                com.feelime.ime.engine.DoublePinyinScheme.set(context, only)
                context.sendBroadcast(
                    Intent(ACTION_DP_SCHEME_CHANGED).setPackage(context.packageName),
                )
            }
        }
        writeCurrentKeyboardId(context, id)
        // 模式与键盘 id 同源落盘：设置页换键盘可能同时换模式
        // （Direct ⇄ 14 键全拼），只写 id 会让冷启动读到旧模式。
        context.getSharedPreferences(
            com.feelime.ime.engine.DoublePinyinScheme.PREF_FILE, Context.MODE_PRIVATE,
        ).edit().putString("selected_input_mode", descriptor.inputMode.name).commit()
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    @JavascriptInterface
    fun deleteKeyboardAddon(id: String, token: String) = guarded(token) {
        val addon = com.feelime.ime.engine.KeyboardAddonStore.find(context, id)
        if (addon == null) {
            pushAddonError("NOT_INSTALLED", id)
            return@guarded
        }
        val addonKeyboardId = "addon:$id"
        if (readCurrentKeyboardId(context) == addonKeyboardId) {
            writeCurrentKeyboardId(context, addon.inputMode.wireName)
        }
        KeyboardSelectionStore.remove(context, addonKeyboardId)
        com.feelime.ime.engine.KeyboardAddonStore.delete(context, id)
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushEvent(
            JSONObject()
                .put("type", "keyboardAddonDeleted")
                .put("id", addonKeyboardId),
        )
        pushState()
    }

    @JavascriptInterface
    fun installKeyboardAddonFromUrl(url: String, token: String) = guarded(token) {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048) {
            pushAddonError("BAD_URL", "empty or too long")
            return@guarded
        }
        worker.execute {
            val tmp = File(context.cacheDir, "kb-addon-url-${System.nanoTime()}.zip")
            try {
                downloadAddon(trimmed, tmp)
                installAddonFile(tmp, "url")
            } catch (error: Throwable) {
                tmp.delete()
                val code = (error as? com.feelime.ime.engine.AddonException)?.code
                    ?: "INSTALL_FAILED"
                pushAddonError(code, error.message ?: error.javaClass.simpleName)
            }
        }
    }

    @JavascriptInterface
    fun openKeyboardAddonDocument(token: String) = guarded(token) {
        host.openKeyboardAddonDocument()
    }

    /** SetupActivity 的 SAF 回调：立即复制为私有临时文件，后续不依赖 URI。 */
    fun installKeyboardAddonFromUri(uri: Uri) {
        if (closed) return
        worker.execute {
            val tmp = File(context.cacheDir, "kb-addon-file-${System.nanoTime()}.zip")
            try {
                val stream = context.contentResolver.openInputStream(uri)
                    ?: throw com.feelime.ime.engine.AddonException(
                        "IO_ERROR", "selected document has no readable stream")
                stream.use { input ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > 32L * 1024 * 1024) {
                                throw com.feelime.ime.engine.AddonException(
                                    "TOO_LARGE", "package exceeds the size limit")
                            }
                            output.write(buffer, 0, n)
                        }
                    }
                }
                installAddonFile(tmp, "file")
            } catch (error: Throwable) {
                tmp.delete()
                val code = (error as? com.feelime.ime.engine.AddonException)?.code
                    ?: "INSTALL_FAILED"
                pushAddonError(code, error.message ?: error.javaClass.simpleName)
            }
        }
    }

    @JavascriptInterface
    fun restoreBundledKeyboards(token: String) = guarded(token) {
        worker.execute {
            val added = runCatching {
                com.feelime.ime.engine.KeyboardAddonStore.restoreBundled(context)
            }.getOrElse {
                pushAddonError("RESTORE_FAILED", it.message ?: it.javaClass.simpleName)
                return@execute
            }
            context.sendBroadcast(
                Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
            )
            pushEvent(
                JSONObject()
                    .put("type", "keyboardAddonRestored")
                    .put("count", added.size),
            )
            pushState()
        }
    }

    @JavascriptInterface
    fun confirmKeyboardAddonInstall(accept: Boolean, token: String) = guarded(token) {
        val pending = pendingAddonInstall ?: return@guarded
        pendingAddonInstall = null
        if (!accept) {
            pending.zip.delete()
            return@guarded
        }
        worker.execute {
            try {
                installAddonFile(
                    pending.zip, pending.source,
                    acceptInvalidSignature = true, allowOverwrite = true,
                )
            } catch (error: Throwable) {
                pending.zip.delete()
                val code = (error as? com.feelime.ime.engine.AddonException)?.code
                    ?: "INSTALL_FAILED"
                pushAddonError(code, error.message ?: error.javaClass.simpleName)
            }
        }
    }

    @JavascriptInterface
    fun confirmKeyboardAddonOverwrite(accept: Boolean, token: String) = guarded(token) {
        val pending = pendingAddonInstall ?: return@guarded
        if (pending.kind != "overwrite") return@guarded
        pendingAddonInstall = null
        if (!accept) {
            pending.zip.delete()
            return@guarded
        }
        worker.execute {
            installAddonFile(pending.zip, pending.source, allowOverwrite = true)
        }
    }

    private fun installAddonFile(
        zip: File,
        source: String,
        acceptInvalidSignature: Boolean = false,
        allowOverwrite: Boolean = false,
    ) {
        if (!allowOverwrite) {
            // A new user-initiated install supersedes any pending prompt;
            // the old temp file must not be confirmable later.
            pendingAddonInstall?.zip?.delete()
            pendingAddonInstall = null
        }
        try {
            val peekId = com.feelime.ime.engine.KeyboardAddonStore.peekId(zip).orEmpty()
            val previous = if (peekId.isEmpty()) null
                else com.feelime.ime.engine.KeyboardAddonStore.find(context, peekId)
            if (!allowOverwrite && previous != null) {
                pendingAddonInstall = PendingAddonInstall(
                    zip, peekId, source, "overwrite",
                    previous.versionName,
                    com.feelime.ime.engine.KeyboardAddonStore.peekVersionName(zip),
                )
                pushEvent(
                    JSONObject()
                        .put("type", "keyboardAddonOverwrite")
                        .put("id", peekId)
                        .put("name", previous.nameZh)
                        .put("oldVersion", previous.versionName)
                        .put("newVersion", pendingAddonInstall?.newVersion ?: ""),
                )
                return
            }
            val addon = com.feelime.ime.engine.KeyboardAddonStore.install(
                context, zip, source, acceptInvalidSignature,
            )
            // 用户拍板：安装即启用、不切换当前键盘。
            KeyboardSelectionStore.appendEnabled(context, "addon:${addon.id}")
            context.sendBroadcast(
                Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
            )
            pushEvent(
                JSONObject()
                    .put("type", "keyboardAddonInstalled")
                    .put("id", "addon:${addon.id}")
                    .put("name", addon.nameZh)
                    .put("versionCode", addon.versionCode)
                    .put("versionName", addon.versionName)
                    .put("signature", addon.signature),
            )
            pushState()
        } catch (error: com.feelime.ime.engine.AddonException) {
            if (error.code == "SIGNATURE_INVALID") {
                pendingAddonInstall = PendingAddonInstall(
                    zip, com.feelime.ime.engine.KeyboardAddonStore.peekId(zip).orEmpty(), source,
                )
                pushEvent(
                    JSONObject()
                        .put("type", "keyboardAddonSignature")
                        .put("id", pendingAddonInstall?.id ?: "")
                        .put("message", error.message),
                )
                return
            }
            zip.delete()
            pushAddonError(error.code, error.message ?: "install failed")
        } catch (error: Throwable) {
            zip.delete()
            pushAddonError("INSTALL_FAILED", error.message ?: error.javaClass.simpleName)
        }
        zip.delete()
    }

    private fun downloadAddon(urlText: String, target: File) {
        val uri = URI(urlText)
        if (uri.scheme?.lowercase() != "https") {
            throw com.feelime.ime.engine.AddonException("BAD_URL", "only https URLs are allowed")
        }
        val connection = (uri.toURL().openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Feelime-Keyboard-Addon/1")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw com.feelime.ime.engine.AddonException("HTTP_$code", "download failed")
            }
            if (connection.url.protocol?.lowercase() != "https") {
                throw com.feelime.ime.engine.AddonException("BAD_URL", "redirected to a non-https URL")
            }
            val total = connection.contentLengthLong
            if (total > 32L * 1024 * 1024) {
                throw com.feelime.ime.engine.AddonException("TOO_LARGE", "package exceeds the size limit")
            }
            var written = 0L
            var lastPercent = -1
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        written += n
                        if (written > 32L * 1024 * 1024) {
                            throw com.feelime.ime.engine.AddonException(
                                "TOO_LARGE", "package exceeds the size limit")
                        }
                        output.write(buffer, 0, n)
                        if (total > 0) {
                            val percent = ((written * 100) / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                pushEvent(
                                    JSONObject()
                                        .put("type", "keyboardAddonProgress")
                                        .put("percent", percent),
                                )
                            }
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    @JavascriptInterface
    fun addImeShortcut(token: String) = guarded(token) { host.addImeShortcut() }

    @JavascriptInterface
    fun addImeTile(token: String) = guarded(token) { host.addImeTile() }

    @JavascriptInterface

    /** Called by SetupActivity after the local keyboard ZIP picker returns. */
    fun installKeyboardFromUri(uri: Uri) {
        if (closed) return
        runCatching {
            worker.execute {
                if (closed) return@execute
                // 接受新导入请求即作废旧待确认包（§3）：读取/安装期间旧确认失效。
                invalidatePendingInstall()
                runCatching {
                    val read = runCatching {
                        context.contentResolver.openInputStream(uri)?.let(KeyboardPackageReader::read)
                            ?: throw java.io.IOException("selected document has no readable stream")
                    }
                    when {
                        read.isFailure -> {
                            failUpdate("IO_ERROR", read.exceptionOrNull()?.message ?: "local package")
                        }
                        read.getOrThrow() is KeyboardPackageReader.Result.TooLarge -> {
                            failUpdate("ZIP_TOO_LARGE", "${KeyboardPackageReader.MAX_BYTES} bytes")
                        }
                        else -> {
                            val bytes = (read.getOrThrow() as KeyboardPackageReader.Result.Ok).bytes
                            installWithConsent(bytes)
                        }
                    }
                    pushState()
                }.onFailure { failure ->
                    // Match the network install path: a write/activation or
                    // broadcast failure must leave a durable error and a
                    // visible state update instead of disappearing in the worker.
                    failUpdate("INTERNAL_ERROR", failure.javaClass.simpleName)
                }
            }
        }.onFailure { failure ->
            failUpdate("IO_ERROR", failure.message ?: "local package")
        }
    }

    // ---- userdata backup (docs/design/userdata.md §1) ---------------------

    @JavascriptInterface
    fun exportUserdata(token: String) = guarded(token) { host.createBackupDocument() }

    @JavascriptInterface
    fun openBackupDocument(token: String) = guarded(token) { host.openBackupDocument() }

    private fun exportUserdataSnapshot(): JSONObject {
        InputStats.flush(context)
        return UserdataBackup(AndroidPrefs(context), context.filesDir, appVersion())
            .export(SelectionStore.snapshot(context))
    }

    /** 设置页的 CreateDocument 回调：组包后写入选定位置。 */
    fun writeUserdataBackupToUri(uri: Uri) {
        if (closed) return
        runCatching {
            worker.execute {
                if (closed) return@execute
                runCatching {
                    val json = exportUserdataSnapshot()
                    context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                        output.write(json.toString().toByteArray(Charsets.UTF_8))
                        output.flush()
                    } ?: throw java.io.IOException("selected document has no writable stream")
                    pushEvent(JSONObject().put("type", "backupStatus").put("direction", "export").put("ok", true))
                }.onFailure { failure ->
                    Log.w(TAG, "userdata export failed", failure)
                    pushEvent(
                        JSONObject().put("type", "backupStatus").put("direction", "export")
                            .put("ok", false).put("code", "IO_ERROR"),
                    )
                }
            }
        }
    }

    /** 设置页的 OpenDocument 回调：校验 kind/version 后恢复。settings 立即
     * 生效；userdb 暂存并广播给 IME，由它在关会话→换目录→开新会话的
     * 中间点换入（TextInputCoordinator.recreateEngineSession）。 */
    fun restoreUserdataBackupFromUri(uri: Uri) {
        if (closed) return
        runCatching {
            worker.execute {
                if (closed) return@execute
                Diagnostics.log("backup", "restore source=local")
                var stage = "read"
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                        // 有界读取：超出上限即拒绝，不把整个文件吃进内存。
                        val buffer = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val read = input.read(chunk)
                            if (read < 0) break
                            total += read
                            if (total > MAX_BACKUP_BYTES) {
                                throw java.io.IOException("backup too large")
                            }
                            buffer.write(chunk, 0, read)
                        }
                        buffer.toByteArray()
                    } ?: throw java.io.IOException("selected document has no readable stream")
                    stage = "restore"
                    restoreUserdataBytes(bytes, local = true)
                }.onFailure { failure ->
                    Diagnostics.log("backup", "restore failed stage=$stage code=IO_ERROR type=${failure.javaClass.simpleName}")
                    Log.w(TAG, "userdata import failed", failure)
                    pushEvent(
                        JSONObject().put("type", "backupStatus").put("direction", "import")
                            .put("ok", false).put("code", "IO_ERROR"),
                    )
                }
            }
        }
    }

    /** 本地导入与 WebDAV 恢复共用的换装管线（#43）：校验 kind/version、
     *  settings 即时生效、userdb 暂存广播给 IME。调用方已在 worker。 */
    /** 恢复到本机（本地导入与 WebDAV 恢复共用）。返回真实结果——
     *  下载成功但校验失败时云端区块不能跟着报成功（发版 review P2）。 */
    private fun restoreUserdataBytes(bytes: ByteArray, local: Boolean = false): Boolean {
        // #71：统计段提交委托 InputStats——进程内缓存与覆盖写同锁换装，
        // 恢复窗口内的 persist 不再能把备份值冲回旧缓存（本地导入与
        // WebDAV 恢复都汇入本入口，一处接管两条路）。统计落盘失败时
        // 整包按失败上报（review P2：不能误报成功让重启后丢账）。
        InputStats.flush(context)
        val result = UserdataBackup(
            AndroidPrefs(context), context.filesDir,
            onStatsRestore = { json ->
                if (!InputStats.restoreFromBackup(context, json)) throw java.io.IOException("stats restore failed")
            },
        ).restore(bytes, mergeSelections = if (local) {
            { entries -> SelectionStore.restore(context, entries, merge = true) }
        } else null) { SelectionStore.restore(context, it) }
        if (result is UserdataBackup.RestoreResult.Fail) {
            Diagnostics.log("backup", "restore rejected code=${result.code}")
            pushEvent(
                JSONObject().put("type", "backupStatus").put("direction", "import")
                    .put("ok", false).put("code", result.code),
            )
            return false
        } else {
            Diagnostics.log("backup", "restore ok")
            com.feelime.ime.panel.PanelStoreSignals.fireFavoritesChanged()
            // 不带词库的备份也要广播：键盘页要刷新运行时设置；
            // 页面不在时 rev 协议保证下次握手仍会拉到恢复值。
            context.sendBroadcast(
                Intent(ACTION_USERDATA_RESTORED).setPackage(context.packageName),
            )
            pushEvent(
                JSONObject().put("type", "backupStatus").put("direction", "import")
                    .put("ok", true)
                    .put("code", "OK"),
            )
        }
        pushState()
        return true
    }

    // ---- 用户键盘字体（issue #70）：单槽位导入；二进制不进备份 ----

    /** 设置页点「导入字体」：弹 SAF 选择器，回调接 importUserFontFromUri。
     *  新选择开始即作废旧的大字体确认（#80 review P2：否则 A 待确认时
     *  选 B，确认仍能拿旧 A 排在 B 后生效）。 */
    @JavascriptInterface
    fun requestUserFontImport(token: String) = guarded(token) {
        pendingLargeFont = null
        host.openFontDocument()
    }

    /** 设置页的 OpenDocument 回调：魔数+大小+平台解析校验后原子换入。
     *  结果走 fontImportStatus 事件；成功即广播键盘 prefs 变更（重推
     *  hello 带新 digest，键盘页即时换装）。超软上限（#80）回报
     *  CONFIRM_LARGE 带字节数，设置页确认后走 confirmLargeFontImport
     *  重导（URI 记在 pendingLargeFont，被下一次选择覆盖）。 */
    private var pendingLargeFont: Pair<Uri, String?>? = null

    fun importUserFontFromUri(uri: Uri, displayName: String?) {
        importFont(uri, displayName, allowLarge = false)
    }

    /** #80 软上限确认后的重导入口（设置页 consent 对话框回调）。
     *  同步一次性取走 pending：重复点击/迟到点击不重放旧请求。 */
    @JavascriptInterface
    fun confirmLargeFontImport(token: String) = guarded(token) {
        val pending = pendingLargeFont ?: return@guarded
        pendingLargeFont = null
        importFont(pending.first, pending.second, allowLarge = true)
    }

    private fun importFont(uri: Uri, displayName: String?, allowLarge: Boolean) {
        if (closed) return
        runCatching {
            worker.execute {
                if (closed) return@execute
                when (val outcome = KeyboardFontStore.importFromUri(context, uri, displayName, allowLarge)) {
                    is KeyboardFontStore.ImportOutcome.Ok -> {
                        pendingLargeFont = null
                        context.sendBroadcast(
                            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
                        )
                        pushEvent(
                            JSONObject().put("type", "fontImportStatus")
                                .put("ok", true).put("name", outcome.font.name),
                        )
                    }
                    is KeyboardFontStore.ImportOutcome.Fail -> {
                        if (outcome.code == "CONFIRM_LARGE") {
                            pendingLargeFont = uri to displayName
                        } else {
                            pendingLargeFont = null
                        }
                        pushEvent(
                            JSONObject().put("type", "fontImportStatus")
                                .put("ok", false).put("code", outcome.code)
                                .put("bytes", outcome.bytes),
                        )
                    }
                }
                pushState()
            }
        }
    }

    @JavascriptInterface
    fun clearUserFont(token: String) = guarded(token) {
        pendingLargeFont = null
        KeyboardFontStore.clear(context)
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    // ---- WebDAV 云端备份（issue #43；凭据存 webdav_backup prefs，不进备份包） ----

    private fun webdavConfig(): WebDavBackup.Config {
        val prefs = context.getSharedPreferences("webdav_backup", Context.MODE_PRIVATE)
        return WebDavBackup.Config(
            prefs.getString("url", "") ?: "",
            prefs.getString("user", "") ?: "",
            prefs.getString("password", "") ?: "",
            // 未存过（升级用户）= 默认子目录；空串是显式选择（写根）。
            WebDavBackup.normalizeDir(prefs.getString("subdir", null)),
        )
    }

    /** 同步返回配置（设置页表单回填；密码留在设备内，不进备份包）。
     *  guarded 只回 Unit——带返回值的桥自带同款 token 门闸。 */
    @JavascriptInterface
    fun webdavGetConfig(token: String): String {
        if (closed || pageToken.isEmpty() || token != pageToken) return ""
        val config = webdavConfig()
        return JSONObject()
            .put("url", config.url)
            .put("user", config.user)
            .put("password", config.password)
            .put("subdir", config.dir)
            .toString()
    }

    @JavascriptInterface
    fun webdavSaveConfig(url: String, user: String, password: String,
                         subdir: String, token: String) = guarded(token) {
        if (url.length > 512 || user.length > 128 || password.length > 256) {
            pushWebdavStatus("save", false, "TOO_LONG")
            return@guarded
        }
        context.getSharedPreferences("webdav_backup", Context.MODE_PRIVATE).edit()
            .putString("url", url.trim())
            .putString("user", user.trim())
            .putString("password", password)
            .putString("subdir", WebDavBackup.normalizeDir(subdir))
            .commit()
        // 保存即探测：错误码（AUTH/NOT_FOUND/NO_DAV）当场反馈。
        webdavRun("test") { WebDavBackup.test(webdavConfig()) }
    }

    @JavascriptInterface
    fun webdavTest(token: String) = guarded(token) {
        webdavRun("test") { WebDavBackup.test(webdavConfig()) }
    }

    /** 云端备份：组包 → PUT 用户在备份弹窗里确认过的文件名（默认时间戳、
     *  可改）。校验与恢复侧白名单同源：前缀+后缀+无路径/空白/加号（URL
     *  表单编码下空格与 + 无法可靠往返）+长度，丢了前缀的文件将来恢复
     *  不了。overwrite 只在用户看到重名警示后二次确认才为 true；首次
     *  上传带 If-None-Match:*，服务器 412 仲裁重名（CONFLICT）。 */
    @JavascriptInterface
    fun webdavBackup(name: String, overwrite: Boolean, token: String) = guarded(token) {
        webdavRun("backup") {
            val config = webdavConfig()
            if (!config.valid) return@webdavRun WebDavBackup.Outcome.Fail("EMPTY_URL")
            if (!name.startsWith(WebDavBackup.FILE_PREFIX) || !name.endsWith(".json")
                || name.contains('/') || name.contains(Regex("[\\s+]")) || name.length > 128) {
                return@webdavRun WebDavBackup.Outcome.Fail("BAD_NAME")
            }
            val json = exportUserdataSnapshot()
            WebDavBackup.put(config, name, json.toString().toByteArray(Charsets.UTF_8), overwrite)
        }
    }

    /** 云端备份列表（恢复选择用，用户裁定：恢复前列出让用户挑）。 */
    @JavascriptInterface
    fun webdavListBackups(token: String) = guarded(token) {
        webdavRun("list") { WebDavBackup.list(webdavConfig()) }
    }

    @JavascriptInterface
    fun webdavRestore(name: String, token: String) = guarded(token) {
        // 文件名白名单：只许恢复本应用前缀的备份，URL 拼接不收路径穿越。
        if (!name.startsWith(WebDavBackup.FILE_PREFIX) || name.contains('/') || name.length > 128) {
            pushWebdavStatus("restore", false, "BAD_NAME")
            return@guarded
        }
        webdavRun("restore") {
            val outcome = WebDavBackup.get(webdavConfig(), name)
            when (outcome) {
                is WebDavBackup.Outcome.Fail -> outcome
                is WebDavBackup.Outcome.Ok -> {
                    // 恢复失败（格式/版本/字段校验）不能再报「已恢复」：
                    // 真实结果回传，云端区块与本地导入共用同一份失败事实。
                    if (restoreUserdataBytes(outcome.value)) WebDavBackup.Outcome.Ok(name)
                    else WebDavBackup.Outcome.Fail("RESTORE_FAILED")
                }
            }
        }
    }

    /** worker 上的 WebDAV 往返 + 事件回推（op/status/detail 三段式，
     *  list 单独走 webdavList 事件带条目数组）。星号投影：不同 op 的
     *  Ok 载荷类型不同（Boolean/String/List/ByteArray），分发只看 op。 */
    private fun webdavRun(op: String, block: () -> WebDavBackup.Outcome<*>) {
        runCatching {
            worker.execute {
                if (closed) return@execute
                val outcome = runCatching(block).getOrElse { failure ->
                    Log.w(TAG, "webdav $op failed", failure)
                    WebDavBackup.Outcome.Fail("INTERNAL", failure.javaClass.simpleName)
                }
                when (outcome) {
                    is WebDavBackup.Outcome.Fail ->
                        if (op == "list") {
                            pushEvent(JSONObject().put("type", "webdavList")
                                .put("ok", false).put("code", outcome.code))
                        } else {
                            pushWebdavStatus(op, false, outcome.code, outcome.detail)
                        }
                    is WebDavBackup.Outcome.Ok -> when (op) {
                        "list" -> {
                            val items = JSONArray()
                            (outcome.value as? List<*> ?: emptyList<Any>()).forEach { raw ->
                                (raw as? WebDavBackup.Entry)?.let {
                                    items.put(JSONObject()
                                        .put("name", it.name)
                                        .put("size", it.size)
                                        .put("modified", it.modified))
                                }
                            }
                            pushEvent(JSONObject().put("type", "webdavList")
                                .put("ok", true).put("items", items))
                        }
                        "backup", "restore" -> pushWebdavStatus(op, true, "", outcome.value as? String ?: "")
                        else -> pushWebdavStatus(op, true)
                    }
                }
            }
        }
    }

    private fun pushWebdavStatus(op: String, ok: Boolean, code: String = "", name: String = "") {
        val payload = JSONObject().put("type", "webdavStatus")
            .put("op", op).put("ok", ok)
        if (code.isNotEmpty()) payload.put("code", code)
        if (name.isNotEmpty()) payload.put("name", name)
        pushEvent(payload)
    }

    /** 从哪版 App 导出（信息性，恢复不依赖）。 */
    private fun appVersion(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    }.getOrDefault("")

    /** 签名不符的确认导入（设计 §3）：凭 id 只认最近一次暂存的
     * SIGNATURE_BAD 包（本地导入 / URL 下载同路）；一次确认装一份，
     * 装完/取消即弃。URL 路径的 sha256= 钉扎随包重放。 */
    @JavascriptInterface
    fun confirmKeyboardInstall(id: String, token: String) = guarded(token) {
        val pending = takePendingInstall(id)
        if (pending == null) {
            pushUpdateError("NO_PENDING_PACKAGE", "")
            return@guarded
        }
        worker.execute {
            if (closed) return@execute
            runCatching {
                val result = KeyboardUpdateCenter.store(context).install(
                    pending.bytes, fragmentPin = pending.pin, confirmBadSignature = true)
                if (result is KeyboardStore.InstallResult.Ok) {
                    KeyboardUpdateCenter.notifyUpdated(context)
                } else if (result is KeyboardStore.InstallResult.Fail) {
                    pushUpdateError(result.code.name, result.detail)
                }
                pushState()
            }.onFailure { failure ->
                failUpdate("INTERNAL_ERROR", failure.javaClass.simpleName)
            }
        }
    }

    /** 用户取消签名确认：作废待确认包，避免旧包残留到下一次操作；
     * 带着旧 id 的迟到取消不动更新的请求。 */
    @JavascriptInterface
    fun dismissKeyboardInstall(id: String, token: String) = guarded(token) {
        synchronized(pendingLock) {
            val pending = pendingKeyboardInstall
            if (id.isEmpty() || pending == null || id == pending.id) {
                pendingKeyboardInstall = null
            }
        }
    }

    /** 短摘要作为确认请求 id（绑定「这一份包」，而非「随便哪份」）。 */
    private fun pendingRequestId(bytes: ByteArray): String =
        KeyboardPackageVerifier.sha256Hex(bytes).take(16)

    @JavascriptInterface
    fun confirmModelDownload(id: String, approved: Boolean, token: String) = guarded(token) {
        val result = modelDownloadGate.confirm(id, approved)
        when (result.action) {
            ModelDownloadGateAction.START -> {
                when {
                    networkDecision() == NetworkDownloadDecision.NO_NETWORK -> pushModelError(id, "NO_NETWORK")
                    else -> startRequestedDownload(id, allowMetered = true, source = result.request!!.source)
                }
            }
            ModelDownloadGateAction.REJECTED -> Unit
            ModelDownloadGateAction.STALE,
            ModelDownloadGateAction.NO_NETWORK,
            ModelDownloadGateAction.ASK -> pushModelError(id, "STALE_CONFIRMATION")
        }
    }

    private fun supportsSource(model: ModelSpec, source: String): Boolean =
        source == "auto" || source in model.sources ||
            (source == "custom" && model.languages.isEmpty() &&
                modelStore.modelDownloadSource(model.role.startsWith("asr-xasr-")).source == ModelDownloadSource.CUSTOM)

    @JavascriptInterface
    fun switchDownloadSource(id: String, source: String, token: String) = guarded(token) {
        synchronized(lifecycleLock) {
            val session = modelDownloadNetwork ?: return@synchronized
            val model = downloadingModel ?: return@synchronized
            val set = modelSetDownload
            if ((set?.id ?: model.id) != id || session.cancelledByUser ||
                !supportsSource(model, source) || set?.queue?.any { !supportsSource(it, source) } == true
            ) return@synchronized
            modelStore.cancelDownload()
            session.switchSource(source)
        }
    }

    @JavascriptInterface
    fun cancelModelDownload(token: String) = guarded(token) {
        modelDownloadGate.cancelPending()
        synchronized(lifecycleLock) {
            modelStore.cancelDownload()
            modelDownloadNetwork?.cancelByUser()
        }
    }

    /** Called by SetupActivity after ACTION_OPEN_DOCUMENT returns. */
    fun importModelFromUri(id: String, uri: Uri) = synchronized(lifecycleLock) {
        if (closed) return
        val model = modelStore.manifest().models.firstOrNull { it.id == id }
        if (model == null) {
            pushModelError(id, "MODEL_IMPORT_FAILED", "未知模型")
            return
        }
        if (!model.importable) {
            pushModelError(id, "MODEL_IMPORT_FAILED", IMPORT_NOT_OFFERED)
            return
        }
        startModelImport(model, uri)
    }

    @JavascriptInterface
    fun deleteModel(id: String, token: String) = guarded(token) {
        // 整套卡片的「删除」= 成员一起删。
        val models = when {
            id == DefaultModelSet.ID -> DefaultModelSet.members(modelStore.manifest(), currentAsrMode())
            id == XasrModelSet.ID -> XasrModelSet.members(modelStore.manifest(), currentAsrMode())
            else -> listOfNotNull(modelStore.manifest().models.firstOrNull { it.id == id })
        }
        if (models.isEmpty()) return@guarded
        synchronized(lifecycleLock) {
            // 整套正在下的时候删除（删整套或其中一件）：整轮停下。否则队列里
            // 的成员、或刚落盘还没来得及推进的当前成员，会被重新下回来。
            val set = modelSetDownload
            if (set != null && models.any { model ->
                    set.queue.contains(model) || modelStore.state(model) == ModelStore.State.DOWNLOADING
                }
            ) {
                modelSetDownload = null
                modelStore.cancelDownload()
                modelDownloadNetwork?.cancelByUser()
            }
            for (model in models) modelStore.delete(model)
        }
        // 还没答复的流量确认作废：确认时的队列可能已经变了。
        modelDownloadGate.cancelPending()
        modelStore.clearDownloadError(id)
        pushState()
        notifyModelsChanged()
    }

    /** 见 [ACTION_MODELS_CHANGED]：IME 重推 hello 让 engineDataReady 跟上。 */
    private fun notifyModelsChanged() {
        context.sendBroadcast(
            android.content.Intent(ACTION_MODELS_CHANGED).setPackage(context.packageName),
        )
    }

    @JavascriptInterface
    fun setAsrIdleUnload(enabled: Boolean, token: String) = guarded(token) {
        asrPrefs().edit().putBoolean(AsrSettings.KEY_IDLE_UNLOAD, enabled).commit()
        pushState()
    }

    @JavascriptInterface
    fun setAsrItnForceAll(enabled: Boolean, token: String) = guarded(token) {
        asrPrefs().edit().putBoolean(AsrSettings.KEY_ITN_FORCE_ALL, enabled).commit()
        pushState()
    }

    @JavascriptInterface
    fun setAsrEchoCancellation(enabled: Boolean, token: String) = guarded(token) {
        asrPrefs().edit().putBoolean(AsrSettings.KEY_ECHO_CANCELLATION, enabled).commit()
        pushState()
    }

    private fun tinyLanguage() =
        asrPrefs().getString(AsrSettings.KEY_TINY_LANGUAGE, null) ?: AsrSettings.DEFAULT_TINY_LANGUAGE

    @JavascriptInterface
    fun setTinyStreaming(enabled: Boolean, token: String) = guarded(token) {
        asrPrefs().edit().putBoolean(AsrSettings.KEY_TINY_STREAMING, enabled).commit()
        pushState()
    }

    @JavascriptInterface
    fun setTinyAsr(language: String, source: String, token: String) = guarded(token) {
        val pack = modelStore.manifest().models.firstOrNull { language in it.languages } ?: return@guarded
        if (source != "auto" && source !in pack.sources) return@guarded
        asrPrefs().edit().putString(AsrSettings.KEY_TINY_LANGUAGE, language)
            .putString(AsrSettings.KEY_TINY_SOURCE, source).commit()
        pushState()
    }

    /** 识别引擎选择（#124）：只认已知取值，未知值按 default 落盘；
     * 模型未装时引擎侧自行回落（AsrModelSnapshot.effectiveEngine）。 */
    @JavascriptInterface
    fun setAsrEngine(value: String, token: String) = guarded(token) {
        asrPrefs().edit()
            .putString(AsrSettings.KEY_ENGINE, AsrEngineKind.fromValue(value).value)
            // A fresh choice gets a fresh attempt; a later load failure records itself again.
            .remove(AsrSettings.KEY_ENGINE_LOAD_FAILURE)
            .commit()
        pushState()
    }

    /** 识别模式选择（#124）：两段式 / 只流式 / 只整句，只认已知取值。 */
    @JavascriptInterface
    fun setAsrRecognitionMode(value: String, token: String) = guarded(token) {
        asrPrefs().edit()
            .putString(AsrSettings.KEY_RECOGNITION_MODE, if (value == "auto") "auto" else AsrRecognitionMode.fromValue(value).value)
            .remove(AsrSettings.KEY_ENGINE_LOAD_FAILURE)
            .commit()
        pushState()
    }

    @JavascriptInterface
    fun setAsrHotwordsEnabled(enabled: Boolean, token: String) = guarded(token) {
        asrPrefs().edit().putBoolean(AsrSettings.KEY_HOTWORDS_ENABLED, enabled).commit()
        pushState()
    }

    @JavascriptInterface
    fun saveAsrSettings(stripPeriod: Boolean, itn: Boolean, hotwords: String, token: String) = guarded(token) {
        // Raw lines go to the parser (original line numbers in errors, the
        // 50-line limit counts non-empty lines before dedup) and to prefs
        // verbatim: one bad line ("姚程:0", a full-width colon) rejects the
        // whole save and keeps the previous prefs.
        val lines = hotwords.lines()
        val parsed = try {
            val parsed = AsrHotwords.parseHotwordLines(lines)
            if (AsrEngineKind.fromValue(asrPrefs().getString(AsrSettings.KEY_ENGINE, null)) == AsrEngineKind.XASR) {
                val final = currentAsrMode() == AsrRecognitionMode.FINAL_ONLY
                val role = if (final) AsrEngineKind.XASR.finalRole else AsrEngineKind.XASR.streamingRole
                modelStore.sourceFor(role)?.let { AsrHotwords.encodeXasr(context, it, lines, final) }
            }
            parsed
        } catch (error: IllegalArgumentException) {
            pushEvent(
                JSONObject()
                    .put("type", "asrNote")
                    .put("message", error.message ?: "热词格式有误，未保存")
                    .put("submittedHotwords", hotwords)
            )
            return@guarded
        }
        val normalized = parsed.joinToString("\n") { line ->
            line.spelling + (line.weight?.let { w -> ":${if (w % 1.0 == 0.0) w.toInt().toString() else w}" } ?: "")
        }
        asrPrefs().edit()
            .putBoolean(AsrSettings.KEY_STRIP_FINAL_PERIOD, stripPeriod)
            .putBoolean(AsrSettings.KEY_ITN, itn)
            .putString(AsrSettings.KEY_HOTWORDS, normalized)
            .commit()
        // Success receipt with the normalized text: the JS side re-syncs the
        // textarea and clears the draft-dirty flag only if the user has not
        // edited since this save (normalization changes the text, so a plain
        // value-equality check in renderAsr can never clear it).
        pushEvent(
            JSONObject()
                .put("type", "asrNote")
                .put("message", t(context, "已保存", "Saved"))
                .put("hotwords", normalized)
                .put("submittedHotwords", hotwords)
        )
        pushState()
    }

    /** toggle 拨动即存的窄接口（#90 验收链）：只写两个布尔、不触碰热词
     *  ——复用 saveAsrSettings 会让成功回执带着旧热词（hotwords 字段），
     *  校验失败后保留的草稿被回执洗掉（codex P2），热词也随快照陈旧值
     *  回写。热词仍走 saveAsrSettings 显式保存。 */
    @JavascriptInterface
    fun setAsrToggles(stripPeriod: Boolean, itn: Boolean, token: String) = guarded(token) {
        asrPrefs().edit()
            .putBoolean(AsrSettings.KEY_STRIP_FINAL_PERIOD, stripPeriod)
            .putBoolean(AsrSettings.KEY_ITN, itn)
            .commit()
        pushState()
    }

    @JavascriptInterface
    fun setAsrCompactSingleLetters(enabled: Boolean, token: String) = guarded(token) {
        asrPrefs().edit().putBoolean(AsrSettings.KEY_COMPACT_SINGLE_LETTERS, enabled).commit()
        pushState()
    }

    /** Sub-page presence for the shell's BACK callback. */
    @JavascriptInterface
    fun reportPage(page: String, parent: String?, token: String) = guarded(token) {
        // 页名而非布尔（issue #17 三级页）：系统 BACK 按 data-back 声明的
        // 父级逐级返回（如 userwords → dict）；父级由页面 ‹ 按钮上报，
        // 壳侧不维护第二份映射（曾漂移：userwords/customkeys 落回 home）。
        // 旧页面双参协议与壳同 APK 发布，无兼容窗口。
        subPageName = page
        subPageParent = parent?.takeIf { it.isNotBlank() } ?: "home"
        onSubPage = page != "home" && page.isNotBlank()
    }

    /** 定制按键编辑态/脏态（2026-10-04 用户裁定）：BACK 键在这两个态下
     *  不直接翻页——壳侧转给页面弹确认框（放弃编辑/继续、丢弃/留下），
     *  用户选择由页面自行收口。变化点即时上报，离开页面自然回落 false。 */
    @Volatile var settingsOverlayOpen: Boolean = false

    @JavascriptInterface
    fun reportSettingsOverlay(open: Boolean, token: String) = guarded(token) {
        settingsOverlayOpen = open
    }

    @Volatile var ckEditing: Boolean = false
    @Volatile var ckDirty: Boolean = false

    @JavascriptInterface
    fun reportCkState(editing: Boolean, dirty: Boolean, token: String) = guarded(token) {
        ckEditing = editing
        ckDirty = dirty
    }

    /** The about page's one-tap version report. The clip is
     * flagged sensitive on API 33+ so the keyboard's clipboard history does
     * not absorb it; older releases just copy (flag unknown, never throws). */
    @JavascriptInterface
    fun copyText(text: String, token: String) = guarded(token) {
        // @JavascriptInterface runs on the WebView bridge thread; clipboard
        // focus checks are per-window, so marshal to the main thread like
        // the other host-visible actions.
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val clip = ClipData.newPlainText("feelime", text)
                if (Build.VERSION.SDK_INT >= 33) {
                    clip.description.extras = PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                }
                clipboardManager().setPrimaryClip(clip)
            }.onFailure { Log.w(TAG, "copyText failed", it) }
        }
    }

    private fun clipboardManager() =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    /** §15: the custom-keyboard table editor. Loose structural validation
     * here; the IME re-validates on adoption (single validator lives in
     * keyboard.js). */
    @JavascriptInterface
    fun saveCustom(json: String, enabled: Boolean, token: String) = guarded(token) {
        val parsed = runCatching { JSONObject(json) }.getOrNull()
        val rows = parsed?.optJSONArray("rows")
        if (parsed == null || parsed.optInt("version", 0) != 1 || rows == null) {
            pushEvent(
                JSONObject()
                    .put("type", "customError")
                    .put("code", "INVALID_CUSTOM_JSON")
                    .put("message", t(context, "JSON 需为 {\"version\":1,\"rows\":[[...]]}", "JSON must be {\"version\":1,\"rows\":[[...]]}")),
            )
            return@guarded
        }
        customKeysStore.save(json, enabled)
        pushState()
        // 验收 2026-09-24：不发广播键盘 hello 不重推，localStorage 镜像不
        // 刷新，符号页的「定制」tab 要等键盘进程重启才出现。
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
    }

    @JavascriptInterface
    fun getSymbolCategories(token: String): String =
        if (tokenOk(token)) customKeysStore.symbolCategories().toString() else "[]"

    @JavascriptInterface
    fun saveSymbolCategories(json: String, token: String): Boolean {
        var saved = false
        guarded(token) {
            saved = customKeysStore.saveSymbolCategories(json)
            if (saved) {
                context.sendBroadcast(Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName))
            }
        }
        return saved
    }

    /** 快捷设置入口外移（验收 2026-09-24）：键盘选择（长按菜单内容）与
     *  快捷切换对在设置页管理。真相源仍是键盘 localStorage + pushStores
     *  原生镜像（备份走原生）；设置页写同一镜像（rev+1），广播后键盘
     *  hello 的 pullStores 按 rev 落地。
     *
     *  参数顺序契约：settings.js 的 call() 把 token 追加在实参末尾，所以
     *  token 必须是最后一个形参——排在前面的可选参数（orderJson）不能放
     *  token 之后（真机验收 2026-09-26：token 排第 3 位时 order JSON 落进
     *  token 参数，guarded 静默拒绝，排序功能整个假死）。 */
    @JavascriptInterface
    fun saveKeyboardSelection(menuJson: String, pairJson: String, orderJson: String, token: String) = guarded(token) {
        fun allStrings(json: String): Boolean = try {
            val array = JSONArray(json)
            var ok = true
            for (i in 0 until array.length()) {
                if (array.opt(i) !is String) ok = false
            }
            ok
        } catch (_: Exception) {
            false
        }
        val menuOk = allStrings(menuJson)
        val pairOk = allStrings(pairJson)
        // #排序真相源（评审 P1）：feelime_mode_order 是长按菜单/快捷设置
        // 拖拽共用的全序（keyboard.orderedModeNames）；空串=本页没动顺序，
        // 不碰旧值（老版本页面/其他入口不带该参数）。
        val orderOk = orderJson.isEmpty() || allStrings(orderJson)
        if (!menuOk || !pairOk || !orderOk) {
            pushEvent(
                JSONObject()
                    .put("type", "keyboardsError")
                    .put("code", "BAD_KEYBOARD_SELECTION")
                    .put("message", t(context, "键盘选择数据格式错误", "Invalid keyboard selection data")),
            )
            return@guarded
        }
        // 与安装/删除共用同一份原生镜像（KeyboardSelectionStore 内部
        // 串行），避免设置页写与键盘握手全量重推交错丢键。
        KeyboardSelectionStore.replaceValues(
            context, menuJson, pairJson, orderJson.ifEmpty { null },
        )
        context.sendBroadcast(
            Intent(ACTION_KEYBOARD_PREFS_CHANGED).setPackage(context.packageName),
        )
        pushState()
    }

    private fun keyboardsState(): JSONObject {
        val values = KeyboardSelectionStore.values(context)
        val current = readCurrentKeyboardId(context)
        return JSONObject()
            .put("menuModes", values.optString("feelime_menu_modes", ""))
            .put("quickPair", values.optString("feelime_quick_pair", ""))
            .put("modeOrder", values.optString("feelime_mode_order", ""))
            .put("currentId", current)
            .put(
                "items",
                com.feelime.ime.engine.KeyboardCatalog.catalogJson(context, current),
            )
    }

    /** webview stores 原生镜像（与 ImeBridge.pushStores 同一存储）。 */
    private fun storesMirror(): JSONObject {
        val raw = com.feelime.ime.backup.AndroidPrefs(context)
            .all(com.feelime.ime.backup.UserdataBackup.WEBVIEW_PREFS)
            .get(com.feelime.ime.backup.UserdataBackup.WEBVIEW_KEY) as? String
        return runCatching { JSONObject(raw ?: "{}") }.getOrDefault(JSONObject())
    }

    @JavascriptInterface
    fun checkUpdate(sourceUrl: String, token: String) = guarded(token) {
        val prefs = context.getSharedPreferences("keyboard_update", Context.MODE_PRIVATE)
        val entered = sourceUrl.trim()
        // An explicit empty value is the user's opt-out. It remains distinct
        // from an absent preference, which uses the official default source.
        prefs.edit().putString(KeyboardStore.STATE_SOURCE_URL, entered).commit()
        pushState()
        startUpdateCheck(entered.ifBlank { DEFAULT_GITHUB_SOURCE })
    }

    /** Run the opt-in startup check at most once per 24 hours. The timestamp
     * is written before the request, so failures and offline devices do not
     * cause a retry storm on every settings-page launch. */
    private fun maybeAutoCheck() {
        val prefs = context.getSharedPreferences("keyboard_update", Context.MODE_PRIVATE)
        if (!prefs.getBoolean(STATE_AUTO_CHECK_ENABLED, false)) return
        val sourceConfigured = prefs.contains(KeyboardStore.STATE_SOURCE_URL)
        val savedSource = prefs.getString(KeyboardStore.STATE_SOURCE_URL, "") ?: ""
        if (sourceConfigured && savedSource.isBlank()) return
        val now = System.currentTimeMillis()
        val last = prefs.getLong(STATE_AUTO_CHECK_LAST_ATTEMPT_AT, 0L)
        if (!UpdateCheckThrottle.isDue(
                enabled = true,
                sourceConfigured = sourceConfigured,
                source = savedSource,
                nowMs = now,
                lastAttemptMs = last,
            )) return
        prefs.edit().putLong(STATE_AUTO_CHECK_LAST_ATTEMPT_AT, now).commit()
        pushState()
        startUpdateCheck(if (sourceConfigured) savedSource else DEFAULT_GITHUB_SOURCE)
    }

    private fun startUpdateCheck(sourceUrl: String) {
        // Both channels may install a signed HTML/CSS/JS keyboard package.
        // Native APK updates have no path through this bridge; Play app
        // updates remain the store's responsibility.
        val source = sourceUrl.trim().ifBlank { DEFAULT_GITHUB_SOURCE }
        val github = GithubReleaseSource(HttpUrlConnectionFactory())
        worker.execute {
            runCatching {
                setState(KeyboardStore.STATE_UPDATE_STATE, "DOWNLOADING")
                pushState()
                if (github.accepts(source)) {
                    when (val result = github.fetch(source)) {
                        is GithubReleaseSource.GithubResult.Error -> failUpdate(result.code, result.message)
                        is GithubReleaseSource.GithubResult.Release -> {
                            if (result.isMetainfo) {
                                resolveAndInstallMetainfo(result.installUrl)
                            } else {
                                installResolved(result.installUrl)
                            }
                        }
                    }
                } else {
                    resolveAndInstallMetainfo(source)
                }
            }.onFailure { failure ->
                failUpdate("INTERNAL_ERROR", failure.javaClass.simpleName)
            }
        }
    }

    /** Metainfo update flow: uncached fetch → parse → install the zip it
     * points at (signature fragment pin intact). */
    private fun resolveAndInstallMetainfo(metainfoUrl: String) {
        val downloader = KeyboardUpdateDownloader(
            HttpUrlConnectionFactory(),
            allowHttp = BuildConfig.DEBUG && !BuildConfig.PLAY_DISTRIBUTION,
        )
        when (val meta = downloader.download(URI(metainfoUrl))) {
            is KeyboardUpdateDownloader.Result.Fail -> {
                failUpdate(meta.code.name, "metainfo: ${meta.detail.take(180)}")
            }
            is KeyboardUpdateDownloader.Result.Ok -> {
                val info = UpdateMetainfo.parse(String(meta.bytes, Charsets.UTF_8))
                if (info.url.isNullOrBlank()) {
                    failUpdate("INTERNAL_ERROR", "metainfo 里没有 url 字段")
                } else {
                    installResolved(info.url.trim())
                }
            }
        }
    }

    @JavascriptInterface
    fun installZip(url: String, token: String) = guarded(token) {
        if (url.isBlank()) {
            pushUpdateError(
                "MISSING_PACKAGE_URL",
                t(context, "请先填入键盘包地址", "Enter a keyboard package URL first"),
            )
            return@guarded
        }
        worker.execute {
            runCatching {
                installResolved(url.trim())
            }.onFailure { failure ->
                failUpdate("INTERNAL_ERROR", failure.javaClass.simpleName)
            }
        }
    }

    @JavascriptInterface
    fun restoreBuiltInKeyboard(token: String) = guarded(token) {
        worker.execute {
            runCatching {
                KeyboardUpdateCenter.store(context).restoreBuiltIn()
                setState(KeyboardStore.STATE_UPDATE_STATE, "BUILT_IN")
                KeyboardUpdateCenter.notifyUpdated(context)
            }.onFailure { Log.w(TAG, "restoreBuiltIn failed", it) }
            pushState()
        }
    }

    /** 定制键盘 JSON 说明文档（#29-8）：固定官方地址。 */
    @JavascriptInterface
    fun openDocs(token: String) = guarded(token) {
        runCatching {
            context.startActivity(
                android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://feelime.github.io/custom-keyboard.html"),
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** 关于页开源仓库入口（#29-4）：只认内置两址（仓库/issues），
     *  不收任意 URL——设置页 WebView 不该能驱动任意 intent 跳转。 */
    @JavascriptInterface
    fun openGithub(page: String, token: String) = guarded(token) {
        val url = when (page) {
            "issues" -> "https://github.com/feelime/feelime/issues"
            else -> "https://github.com/feelime/feelime"
        }
        runCatching {
            context.startActivity(
                android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(url),
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    @JavascriptInterface
    fun openPrivacyPolicy(token: String) = guarded(token) {
        runCatching {
            context.startActivity(
                android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://feelime.github.io/feelime/privacy.html"),
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** 关于页「加入飞书交流群」：浏览器打开内置邀请链接（固定白名单，
     *  与 openGithub 同原则——不收 WebView 传来的任意 URL）。 */
    @JavascriptInterface
    fun openFeishuGroup(token: String) = guarded(token) {
        runCatching {
            context.startActivity(
                android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(
                        "https://applink.feishu.cn/client/chat/chatter/add_by_link?link_token=172kdc52-1e50-4037-abab-0e731ab8cbe0",
                    ),
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private val releaseProbes = listOf("thin", "full").associateWith {
        com.feelime.ime.update.ReleaseRouteProbe()
    }

    @JavascriptInterface
    fun probeRelease(kind: String, url: String, requestId: String, token: String) = guarded(token) {
        if (BuildConfig.PLAY_DISTRIBUTION || !url.endsWith("-$kind.apk")) return@guarded
        releaseProbes[kind]?.start(url) { route, speed ->
            pushEvent(JSONObject().put("type", "releaseSpeed").put("requestId", requestId)
                .put("kind", kind).put("route", route).put("speed", speed ?: 0L))
        }
    }

    private val appUpdate = com.feelime.ime.update.AppUpdate(context) { progress ->
        pushEvent(JSONObject().put("type", "appUpdate").put("progress", progress))
    }

    @JavascriptInterface
    fun openReleaseDownload(url: String, token: String) = guarded(token) {
        if (BuildConfig.PLAY_DISTRIBUTION || !com.feelime.ime.update.ReleaseRouteProbe.isDownload(url)) return@guarded
        if (context.packageName == "com.feelime.ime") {
            appUpdate.start(url)
            return@guarded
        }
        // A public release cannot update a side-by-side development package.
        runCatching {
            context.startActivity(
                android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(url),
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** §16: play builds route update actions to the store listing. */
    private fun openPlayListing() {
        val pkg = context.packageName
        val intents = listOf(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$pkg")),
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://play.google.com/store/apps/details?id=$pkg")),
        )
        for (intent in intents) {
            try {
                context.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: android.content.ActivityNotFoundException) {
                // try the next transport
            }
        }
        // AOSP builds and restricted work profiles may provide neither a Play
        // market handler nor a browser. Make the failure visible instead of
        // turning the button into a silent no-op.
        Handler(Looper.getMainLooper()).post {
            android.widget.Toast.makeText(
                context,
                t(context, "未找到可打开应用商店的应用", "No app is available to open the app store"),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    /** The keyboard install flow (metainfo-resolved or direct zip URL). */
    // ---- §3 待确认包：整体发布/取走，避免 bridge 线程与 worker 交错 ----

    private fun invalidatePendingInstall() = synchronized(pendingLock) {
        pendingKeyboardInstall = null
    }

    /** 确认/取消按 id 整体取走；旧 id 只拒绝自身，不清掉更新的请求。 */
    private fun takePendingInstall(id: String): PendingKeyboardInstall? = synchronized(pendingLock) {
        val pending = pendingKeyboardInstall ?: return null
        if (id.isEmpty() || id != pending.id) return null
        pendingKeyboardInstall = null
        pending
    }

    private fun publishPendingInstall(install: PendingKeyboardInstall) = synchronized(pendingLock) {
        if (!closed) pendingKeyboardInstall = install
    }

    /** 设置页两条导入入口（本地 SAF 导入 / URL 下载安装）共用的安装：
     * SIGNATURE_BAD 时留包待确认，设置页弹确认后凭同一 id 走
     * confirmKeyboardInstall（设计 docs/design/userdata.md §3）；其余失败
     * 直接报错。每次新的安装尝试作废上一份待确认包：确认框永远只对应
     * 最近一次 SIGNATURE_BAD。 */
    private fun installWithConsent(bytes: ByteArray, fragmentPin: String? = null) {
        invalidatePendingInstall()
        when (val result = KeyboardUpdateCenter.store(context)
            .install(bytes, fragmentPin = fragmentPin)) {
            is KeyboardStore.InstallResult.Ok ->
                KeyboardUpdateCenter.notifyUpdated(context)
            is KeyboardStore.InstallResult.Fail -> {
                if (result.code == KeyboardUpdateErrorCode.SIGNATURE_BAD) {
                    val id = pendingRequestId(bytes)
                    publishPendingInstall(PendingKeyboardInstall(bytes, id, fragmentPin))
                    pushUpdateError(
                        result.code.name, result.detail,
                        confirmable = true, confirmId = id,
                    )
                } else {
                    pushUpdateError(result.code.name, result.detail)
                }
            }
        }
    }

    private fun installResolved(resolvedUrl: String) {
        val store = KeyboardUpdateCenter.store(context)
        val prefs = context.getSharedPreferences("keyboard_update", Context.MODE_PRIVATE)
        store.state.put(KeyboardStore.STATE_UPDATE_URL, resolvedUrl)
        // 接受新安装请求即作废旧待确认包（§3）：下载期间旧确认失效。
        invalidatePendingInstall()
        val url = URI(resolvedUrl)
        val fragmentPin = url.rawFragment
            ?.takeIf { it.startsWith("sha256=") }
            ?.removePrefix("sha256=")
        prefs.edit().putString(KeyboardStore.STATE_UPDATE_STATE, "DOWNLOADING").commit()
        pushState()
        val downloader = KeyboardUpdateDownloader(
            HttpUrlConnectionFactory(),
            allowHttp = BuildConfig.DEBUG && !BuildConfig.PLAY_DISTRIBUTION,
        )
        when (val download = downloader.download(url)) {
            is KeyboardUpdateDownloader.Result.Fail -> failUpdate(download.code.name, download.detail.take(200))
            is KeyboardUpdateDownloader.Result.Ok ->
                installWithConsent(download.bytes, fragmentPin)
        }
        pushState()
    }

    private fun setState(key: String, value: String) {
        context.getSharedPreferences("keyboard_update", Context.MODE_PRIVATE)
            .edit().putString(key, value).commit()
    }

    private fun failUpdate(code: String, detail: String) {
        // 任何导入/更新失败都作废待确认包（§3）：确认框只对应最近一次
        // SIGNATURE_BAD，失败后的旧确认请求一律不再有效。
        invalidatePendingInstall()
        val prefs = context.getSharedPreferences("keyboard_update", Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KeyboardStore.STATE_LAST_ERROR_CODE, code)
            .putString(KeyboardStore.STATE_LAST_ERROR_MESSAGE, detail)
            .putString(KeyboardStore.STATE_UPDATE_STATE, "FAILED")
            .commit()
        // Worker failures use the same stable code/message protocol as
        // immediate validation failures.  Keep raw detail separate so it can
        // aid diagnosis without making the user-facing sentence language
        // dependent on whichever exception/network stack produced it.
        pushEvent(
            JSONObject()
                .put("type", "updateError")
                .put("code", code)
                .put("message", updateErrorMessage(code, ""))
                .put("detail", detail),
        )
        pushState()
    }

    private fun pushUpdateError(
        code: String,
        message: String,
        confirmable: Boolean = false,
        confirmId: String = "",
    ) {
        pushEvent(
            JSONObject()
                .put("type", "updateError")
                .put("code", code)
                .put("message", message)
                .put("confirmable", confirmable)
                .put("confirmId", confirmId),
        )
    }

    // ---- plumbing --------------------------------------------------------

    // ---- AI 键盘设计 Agent ----

    /** 本桥发起的请求号：Activity 销毁只取消自己的在途请求。 */
    private var agentOwnedRequest: String? = null

    private fun tokenOk(token: String): Boolean =
        !closed && pageToken.isNotEmpty() && token == pageToken

    @JavascriptInterface
    fun getAgentLastTab(token: String): String =
        if (tokenOk(token)) UiLanguage.preferences(context).getString("agent_last_tab", "").orEmpty() else ""

    @JavascriptInterface
    fun setAgentLastTab(tab: String, token: String) = guarded(token) {
        if (tab == "guide" || tab == "chat" || tab == "provider") {
            UiLanguage.preferences(context).edit().putString("agent_last_tab", tab).commit()
        }
    }

    @JavascriptInterface
    fun quickSetupDeepSeek(apiKey: String, token: String) = guarded(token) {
        val key = apiKey.trim()
        if (key.isEmpty() || key.length > 512 || key.contains('•') || key.any { Character.isISOControl(it.code) }) {
            pushEvent(JSONObject().put("type", "agentDeepSeekSetup").put("code", "BAD_KEY"))
            return@guarded
        }
        agentWorker.execute {
            if (closed) return@execute
            val preset = com.feelime.ime.agent.AgentProviderStore.deepSeekPreset
            val probeError = try {
                com.feelime.ime.agent.KeyboardAgent.probeProvider(preset, key)
                null
            } catch (error: com.feelime.ime.agent.AgentException) {
                error.code
            } catch (_: Exception) {
                "NETWORK"
            }
            val event = JSONObject().put("type", "agentDeepSeekSetup")
            if (probeError != null) {
                pushEvent(event.put("code", probeError))
                return@execute
            }
            try {
                val provider = com.feelime.ime.agent.AgentProviderStore.saveQuickDeepSeek(context, key)
                pushEvent(event.put("ok", true).put("id", provider.id))
            } catch (error: IllegalArgumentException) {
                pushEvent(event.put("code", error.message ?: "BAD_PROVIDER"))
            } catch (_: Exception) {
                pushEvent(event.put("code", "PROVIDER_UNSAVED"))
            }
        }
    }

    @JavascriptInterface
    fun getAgentProvider(token: String): String {
        if (!tokenOk(token)) return ""
        val active = com.feelime.ime.agent.AgentProviderStore.read(context)
        val providers = com.feelime.ime.agent.AgentProviderStore.providers(context)
        return providerJson(active).apply {
            put("providers", JSONArray().apply {
                providers.forEach { put(providerJson(it)) }
            })
        }.toString()
    }

    private fun providerJson(
        provider: com.feelime.ime.agent.AgentProvider,
    ): JSONObject = JSONObject()
        .put("id", provider.id)
        .put("name", provider.label)
        .put("baseUrl", provider.baseUrl)
        .put("endpoint", provider.endpoint)
        .put("transferDisclosureAccepted", com.feelime.ime.agent.AgentProviderStore.transferDisclosureAccepted(context, provider))
        .put("model", provider.model)
        .put("protocol", provider.protocol)
        .put("models", JSONArray().apply { provider.models.forEach { put(it) } })
        .put("contextSize", provider.contextSize)
        .put("maxOutput", provider.maxOutput)
        .put("hasKey", provider.hasKey)
        .put(
            "credentialState",
            com.feelime.ime.agent.AgentProviderStore.credentialState(
                context, provider.id, provider.baseUrl,
            ),
        )
        .put(
            "keyPreview",
            com.feelime.ime.agent.AgentProviderStore.keyPreview(
                context, provider.id, provider.baseUrl,
            ),
        )

    @JavascriptInterface
    fun saveAgentProvider(payload: String, token: String) = guarded(token) {
        try {
            val obj = JSONObject(payload)
            val models = ArrayList<String>()
            obj.optJSONArray("models")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { models.add(it) }
                }
            }
            val provider = com.feelime.ime.agent.AgentProviderStore.save(
                context,
                obj.optString("id"),
                obj.optString("name"),
                obj.optString("baseUrl"),
                obj.optString("model"),
                obj.optInt("contextSize", com.feelime.ime.agent.AgentProviderStore.DEFAULT_CONTEXT_SIZE),
                obj.optInt("maxOutput", com.feelime.ime.agent.AgentProviderStore.DEFAULT_MAX_OUTPUT),
                obj.optString("keyMode", "keep"),
                obj.optString("apiKey"),
                models,
                obj.optString("keyOrigin"),
                obj.optString("protocol", "openai"),
            )
            pushEvent(
                JSONObject().put("type", "agentProviderSaved")
                    .put("id", provider.id)
                    .put("name", provider.label)
                    .put("hasKey", provider.hasKey)
                    .put("endpoint", provider.endpoint)
                    .put("model", provider.model)
                    .put("models", JSONArray().apply { provider.models.forEach { put(it) } }),
            )
        } catch (error: IllegalArgumentException) {
            pushEvent(
                JSONObject().put("type", "agentError")
                    .put("code", error.message ?: "BAD_PROVIDER")
                    .put("message", "provider settings are invalid"),
            )
        } catch (error: IllegalStateException) {
            pushEvent(
                JSONObject().put("type", "agentError")
                    .put("code", "PROVIDER_UNSAVED")
                    .put("message", error.message ?: "provider settings were not saved"),
            )
        }
    }

    @JavascriptInterface
    fun deleteAgentProvider(id: String, token: String) = guarded(token) {
        try {
            val deleted = com.feelime.ime.agent.AgentProviderStore.delete(context, id)
            pushEvent(
                JSONObject().put("type", "agentProviderDeleted")
                    .put("id", id).put("deleted", deleted),
            )
        } catch (error: IllegalStateException) {
            pushEvent(
                JSONObject().put("type", "agentError")
                    .put("code", "PROVIDER_UNSAVED")
                    .put("message", error.message ?: "provider was not deleted"),
            )
        }
    }

    @JavascriptInterface
    fun setAgentModel(payload: String, token: String) = guarded(token) {
        try {
            val obj = JSONObject(payload)
            val provider = com.feelime.ime.agent.AgentProviderStore.setModel(
                context, obj.optString("providerId"), obj.optString("model"),
            )
            pushEvent(
                JSONObject().put("type", "agentModelChanged")
                    .put("providerId", provider.id)
                    .put("providerName", provider.label)
                    .put("model", provider.model)
                    .put("models", JSONArray().apply { provider.models.forEach { put(it) } }),
            )
        } catch (error: IllegalArgumentException) {
            pushEvent(
                JSONObject().put("type", "agentError")
                    .put("code", error.message ?: "BAD_MODEL")
                    .put("message", "model is invalid"),
            )
        }
    }

    /** 连通性测试只读表单：不保存配置，也不带键面、历史或试打记录。 */
    @JavascriptInterface
    fun testAgentProvider(payload: String, token: String) = guarded(token) {
        val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return@guarded
        val requestId = obj.optString("requestId").take(64)
        val providerId = obj.optString("id")
        val baseUrl = obj.optString("baseUrl")
        val model = obj.optString("model").trim()
        val contextSize = obj.optInt("contextSize", com.feelime.ime.agent.AgentProviderStore.DEFAULT_CONTEXT_SIZE)
        val maxOutput = obj.optInt("maxOutput", com.feelime.ime.agent.AgentProviderStore.DEFAULT_MAX_OUTPUT)
        val keyMode = obj.optString("keyMode", "keep")
        val typedKey = obj.optString("apiKey").trim()
        val provider = try {
            val normalized = com.feelime.ime.agent.AgentProviderStore.normalizeBaseUrl(baseUrl)
            if (model.isEmpty() || model.length > 128) {
                throw IllegalArgumentException("BAD_MODEL")
            }
            val protocol = obj.optString("protocol", "openai")
            if (protocol !in setOf("openai", "anthropic")) {
                throw IllegalArgumentException("BAD_PROTOCOL")
            }
            if (keyMode !in setOf("keep", "replace")) {
                throw IllegalArgumentException("BAD_KEY_MODE")
            }
            val typedOrigin = obj.optString("keyOrigin").trim()
            if (keyMode == "replace" &&
                (typedOrigin.isEmpty() ||
                    com.feelime.ime.agent.AgentProviderStore.originOf(typedOrigin) !=
                    com.feelime.ime.agent.AgentProviderStore.originOf(normalized))
            ) {
                throw IllegalArgumentException("KEY_REBIND")
            }
            if (contextSize <= 0) throw IllegalArgumentException("BAD_CONTEXT")
            if (maxOutput <= 0 || maxOutput >= contextSize) {
                throw IllegalArgumentException("BAD_MAX_OUTPUT")
            }
            com.feelime.ime.agent.AgentProvider(
                baseUrl = normalized,
                model = model,
                contextSize = contextSize,
                maxOutput = maxOutput,
                hasKey = true,
                protocol = protocol,
            )
        } catch (error: IllegalArgumentException) {
            pushEvent(
                JSONObject().put("type", "agentProviderTested")
                    .put("requestId", requestId).put("ok", false)
                    .put("code", error.message ?: "BAD_PROVIDER"),
            )
            return@guarded
        }
        if (keyMode == "replace" && typedKey.length > 512) {
            pushEvent(
                JSONObject().put("type", "agentProviderTested")
                    .put("requestId", requestId).put("ok", false).put("code", "BAD_KEY"),
            )
            return@guarded
        }
        val key = when (keyMode) {
            "replace" -> typedKey.takeIf { it.isNotEmpty() }
            else -> com.feelime.ime.agent.AgentProviderStore.apiKey(
                context, providerId, expectedOrigin = provider.baseUrl,
            )
        }
        if (key.isNullOrEmpty()) {
            val hasAny = providerId.isNotEmpty() && com.feelime.ime.agent.AgentProviderStore
                .find(context, providerId)?.hasKey == true
            pushEvent(
                JSONObject().put("type", "agentProviderTested")
                    .put("requestId", requestId).put("ok", false)
                    .put("code", if (hasAny) "KEY_REBIND" else "NO_KEY"),
            )
            return@guarded
        }
        agentWorker.execute {
            if (closed) return@execute
            try {
                val latency = com.feelime.ime.agent.KeyboardAgent.probeProvider(provider, key)
                pushEvent(
                    JSONObject().put("type", "agentProviderTested")
                        .put("requestId", requestId).put("ok", true)
                        .put("latencyMs", latency).put("model", provider.model),
                )
            } catch (error: com.feelime.ime.agent.AgentException) {
                pushEvent(
                    JSONObject().put("type", "agentProviderTested")
                        .put("requestId", requestId).put("ok", false)
                        .put("code", error.code).put("message", error.message ?: error.code),
                )
            } catch (error: Throwable) {
                pushEvent(
                    JSONObject().put("type", "agentProviderTested")
                        .put("requestId", requestId).put("ok", false)
                        .put("code", "NETWORK")
                        .put("message", error.javaClass.simpleName),
                )
            }
        }
    }

    // ---- 草稿（多键盘） ----

    @JavascriptInterface
    fun listKeyboardDrafts(token: String): String {
        if (!tokenOk(token)) return "[]"
        return runCatching {
            JSONArray().apply {
                com.feelime.ime.agent.KeyboardDraftStore.list(context).forEach {
                    put(draftSummary(it))
                }
            }.toString()
        }.getOrElse { "[]" }
    }

    @JavascriptInterface
    fun getKeyboardTemplate(kind: String, token: String): String {
        if (!tokenOk(token)) return ""
        return runCatching {
            JSONObject()
                .put("kind", kind)
                .put(
                    "layout",
                    com.feelime.ime.agent.KeyboardTemplates.layout(kind),
                )
                .toString()
        }.getOrElse { "" }
    }

    @JavascriptInterface
    fun openKeyboardDraftById(draftId: String, token: String): String {
        if (!tokenOk(token)) return ""
        // 与 worker 的「写日志→提交→写会话」同一把事务锁：恢复不会在
        // 中间插队，避免同一轮被补写两次或删掉在途日志。锁内重读草稿，
        // 不用锁外快照判断 rev（worker 可能刚提交完）。
        val draft = synchronized(agentCommitLock) {
            val current = com.feelime.ime.agent.KeyboardDraftStore.load(context, draftId)
                ?: return ""
            com.feelime.ime.agent.AgentTurnJournal.recover(context, current)
            current
        }
        val session = com.feelime.ime.agent.KeyboardAgentSessionStore.load(context, draftId)
        com.feelime.ime.agent.KeyboardDraftStore.markOpened(context, draftId)
        return JSONObject()
            .put("draft", draft.toJson().put("packageId", draft.packageId))
            .put("session", session.toJson())
            .put("installed", installedJson(draft) ?: JSONObject.NULL)
            .toString()
    }

    @JavascriptInterface
    fun createKeyboardDraft(payload: String, token: String): String {
        if (!tokenOk(token)) return ""
        return try {
            val obj = JSONObject(payload)
            val kind = obj.optString("kind", com.feelime.ime.agent.KeyboardTemplates.BLANK)
            val parentId = obj.optString("parentId")
            val source = obj.optString("source", kind)
            val copy = kind == com.feelime.ime.agent.KeyboardTemplates.COPY
            val parent = if (copy) {
                com.feelime.ime.agent.KeyboardDraftStore.load(context, parentId)
                    ?: throw com.feelime.ime.agent.AgentException(
                        "NOT_FOUND", "the source keyboard no longer exists",
                    )
            } else null
            val fallback = if (parent != null) {
                val zh = com.feelime.ime.agent.KeyboardDraftStore.cleanName(parent.nameZh)
                val en = com.feelime.ime.agent.KeyboardDraftStore.cleanName(parent.nameEn)
                (zh.ifEmpty { "AI 键盘" }) to (en.ifEmpty { "AI Keyboard" })
            } else {
                com.feelime.ime.agent.KeyboardTemplates.defaultName(kind)
            }
            val typed = com.feelime.ime.agent.KeyboardDraftStore.cleanName(
                obj.optString("name"),
            )
            val nameZh = typed.ifEmpty { fallback.first }
            val nameEn = typed.ifEmpty { fallback.second }
            val typedShort = com.feelime.ime.agent.KeyboardDraftStore.cleanShort(
                obj.optString("short"),
            )
            val shortZh = typedShort.ifEmpty {
                com.feelime.ime.agent.KeyboardDraftStore.shortForm(nameZh)
            }
            val shortEn = typedShort.ifEmpty {
                com.feelime.ime.agent.KeyboardDraftStore.shortForm(nameEn)
            }
            val now = System.currentTimeMillis()
            val layout = parent?.layout
                ?: com.feelime.ime.agent.KeyboardTemplates.layout(kind)
            val inputMode = parent?.inputMode
                ?: com.feelime.ime.agent.KeyboardTemplates.inputMode(kind)
            val engineBase = parent?.engineBase
                ?: com.feelime.ime.agent.KeyboardTemplates.engineBase(kind)
            val draft = com.feelime.ime.agent.KeyboardDraft(
                draftId = java.util.UUID.randomUUID().toString(),
                rev = 1,
                nameZh = nameZh,
                nameEn = nameEn,
                shortZh = shortZh,
                shortEn = shortEn,
                versionCode = 1,
                layout = layout,
                undo = null,
                createdAt = now,
                updatedAt = now,
                sourceKind = if (source.isNotEmpty()) source else kind,
                parentDraftId = parent?.draftId,
                inputMode = inputMode,
                engineBase = engineBase,
                engineGroups = parent?.engineGroups
                    ?: if (engineBase.isNotEmpty()) {
                        com.feelime.ime.agent.KeyboardTemplates.engineGroups(layout)
                    } else {
                        emptyList()
                    },
            )
            com.feelime.ime.agent.KeyboardDraftStore.create(context, draft)
            val session = com.feelime.ime.agent.KeyboardAgentSessionStore.load(
                context, draft.draftId,
            )
            com.feelime.ime.agent.KeyboardDraftStore.markOpened(context, draft.draftId)
            pushEvent(
                JSONObject().put("type", "keyboardDraftCreated")
                    .put("summary", draftSummary(draft)),
            )
            JSONObject()
                .put("draft", draft.toJson().put("packageId", draft.packageId))
                .put("session", session.toJson())
                .put("installed", JSONObject.NULL)
                .toString()
        } catch (error: com.feelime.ime.agent.AgentException) {
            pushEvent(
                JSONObject().put("type", "agentError")
                    .put("code", error.code).put("message", error.message ?: error.code),
            )
            ""
        } catch (error: Throwable) {
            pushEvent(
                JSONObject().put("type", "agentError")
                    .put("code", "DRAFT_FAILED")
                    .put("message", error.javaClass.simpleName),
            )
            ""
        }
    }

    @JavascriptInterface
    fun renameKeyboardDraft(payload: String, token: String): String {
        if (!tokenOk(token)) return ""
        return try {
            val obj = JSONObject(payload)
            val draft = com.feelime.ime.agent.KeyboardDraftStore.rename(
                context,
                obj.optString("draftId"),
                obj.optInt("baseRev", 0),
                obj.optString("name"),
                obj.optString("short"),
            ) ?: throw com.feelime.ime.agent.AgentException(
                "STALE_REV", "the draft changed before the rename",
            )
            pushEvent(
                JSONObject().put("type", "keyboardDraftChanged")
                    .put("draft", draft.toJson().put("packageId", draft.packageId))
                    .put("renamed", true),
            )
            draft.toJson().put("packageId", draft.packageId).toString()
        } catch (error: com.feelime.ime.agent.AgentException) {
            pushEvent(
                JSONObject().put("type", "agentError")
                    .put("code", error.code).put("message", error.message ?: error.code),
            )
            ""
        } catch (error: Throwable) {
            pushEvent(
                JSONObject().put("type", "agentError")
                    .put("code", "RENAME_FAILED")
                    .put("message", error.javaClass.simpleName),
            )
            ""
        }
    }

    @JavascriptInterface
    fun deleteKeyboardDraftById(payload: String, token: String) = guarded(token) {
        val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return@guarded
        val draftId = obj.optString("draftId")
        val draft = com.feelime.ime.agent.KeyboardDraftStore.load(context, draftId)
        val packageId = draft?.packageId
        if (com.feelime.ime.agent.KeyboardDraftStore.delete(context, draftId)) {
            pushEvent(
                JSONObject().put("type", "keyboardDraftDeleted")
                    .put("draftId", draftId)
                    .put("packageId", packageId ?: ""),
            )
        }
    }

    @JavascriptInterface
    fun undoKeyboardDraftById(payload: String, token: String) = guarded(token) {
        val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return@guarded
        val draftId = obj.optString("draftId")
        val restored = com.feelime.ime.agent.KeyboardDraftStore.undo(
            context, draftId, obj.optInt("baseRev", 0),
        )
        if (restored == null) {
            pushEvent(
                JSONObject().put("type", "keyboardAgentError")
                    .put("draftId", draftId)
                    .put("code", "NO_UNDO").put("message", "nothing to undo"),
            )
            return@guarded
        }
        pushEvent(
            JSONObject().put("type", "keyboardDraftChanged")
                .put("draft", restored.toJson().put("packageId", restored.packageId)),
        )
    }

    @JavascriptInterface
    fun listKeyboardDraftRevisions(payload: String, token: String): String {
        if (!tokenOk(token)) return "[]"
        val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return "[]"
        val draftId = obj.optString("draftId")
        return runCatching {
            val revisions = com.feelime.ime.agent.KeyboardDraftStore.revisions(context, draftId)
            val currentRev = revisions.firstOrNull()?.rev ?: 0
            JSONArray().apply {
                revisions.forEach { revision ->
                    put(
                        JSONObject()
                            .put("rev", revision.rev)
                            .put("at", revision.updatedAt)
                            .put("name", JSONObject().put("zh", revision.nameZh)
                                .put("en", revision.nameEn))
                            .put("short", JSONObject().put("zh", revision.shortZh)
                                .put("en", revision.shortEn))
                            .put("inputMode", revision.inputMode)
                            .put("current", revision.rev == currentRev),
                    )
                }
            }.toString()
        }.getOrElse { "[]" }
    }

    /** 布局和完整会话一起恢复；首条被撤掉的提问返回输入框供重新编辑。 */
    @JavascriptInterface
    fun restoreKeyboardDraftRevision(payload: String, token: String): String {
        if (!tokenOk(token)) return ""
        val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return ""
        val draftId = obj.optString("draftId")
        val baseRev = obj.optInt("baseRev", 0)
        val targetRev = obj.optInt("targetRev", 0)
        val result = try { synchronized(agentCommitLock) {
            if (agentInFlight.get() != null) {
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("draftId", draftId)
                        .put("code", "BUSY").put("message", "a request is still running"),
                )
                return ""
            }
            val current = com.feelime.ime.agent.KeyboardDraftStore.load(context, draftId)
                ?: run {
                    pushEvent(
                        JSONObject().put("type", "keyboardAgentError")
                            .put("draftId", draftId)
                            .put("code", "NOT_FOUND")
                            .put("message", "keyboard draft not found"),
                    )
                    return ""
                }
            if (current.rev != baseRev) {
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("draftId", draftId)
                        .put("code", "STALE_REV")
                        .put("message", "the draft changed before the restore"),
                )
                return ""
            }
            com.feelime.ime.agent.AgentTurnJournal.recover(context, current)
            if (com.feelime.ime.agent.KeyboardDraftStore.pendingTurnFile(context, draftId).isFile) {
                throw com.feelime.ime.agent.AgentException("SESSION_UNSAVED", "the previous turn is not saved")
            }
            // 补写半轮会推进 rev；那条日志补完后请求已过期，要报过期而不是
            // 「版本不存在」，否则页面会以为历史档丢了。
            if (com.feelime.ime.agent.KeyboardDraftStore.load(context, draftId)?.rev != baseRev) {
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("draftId", draftId)
                        .put("code", "STALE_REV")
                        .put("message", "the draft changed before the restore"),
                )
                return ""
            }
            val restored = com.feelime.ime.agent.KeyboardDraftStore.restore(
                context, draftId, baseRev, targetRev,
            ) ?: run {
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("draftId", draftId)
                        .put("code", "NO_REVISION")
                        .put("message", "the revision is no longer available"),
                )
                return ""
            }
            val session = restored.session
            val removedUserText = restored.removedUserText
            val restoredDraft = restored.draft
            JSONObject()
                .put("draft", restoredDraft.toJson().put("packageId", restoredDraft.packageId))
                .put("session", session.toJson())
                .put("removedUserText", removedUserText)
                .put("targetRev", targetRev)
                .put("installed", installedJson(restoredDraft) ?: JSONObject.NULL)
        } } catch (error: Exception) {
            pushEvent(JSONObject().put("type", "keyboardAgentError").put("draftId", draftId)
                .put("code", (error as? com.feelime.ime.agent.AgentException)?.code ?: "SESSION_UNSAVED"))
            return ""
        }
        if (result.length() > 0) {
            pushEvent(
                JSONObject().put("type", "keyboardDraftChanged")
                    .put("draft", result.getJSONObject("draft")),
            )
        }
        return result.toString()
    }

    private fun draftSummary(
        draft: com.feelime.ime.agent.KeyboardDraft,
    ): JSONObject = JSONObject()
        .put("draftId", draft.draftId)
        .put(
            "name",
            JSONObject().put("zh", draft.nameZh).put("en", draft.nameEn),
        )
        .put("rev", draft.rev)
        .put("versionCode", draft.versionCode)
        .put("exportVersion", draft.exportVersion)
        .put("createdAt", draft.createdAt)
        .put("updatedAt", draft.updatedAt)
        .put("sourceKind", draft.sourceKind)
        .put("packageId", draft.packageId)
        .put("installed", installedJson(draft) ?: JSONObject.NULL)

    private fun installedJson(
        draft: com.feelime.ime.agent.KeyboardDraft,
    ): JSONObject? = com.feelime.ime.engine.KeyboardAddonStore.find(context, draft.packageId)
        ?.let {
            JSONObject()
                .put("versionCode", it.versionCode)
                .put("versionName", it.versionName)
                .put("current", it.versionCode == draft.exportVersion)
        }

    // ---- 对话 ----

    @JavascriptInterface
    fun sendKeyboardAgentTurn(payload: String, token: String) = guarded(token) {
        val obj = runCatching { JSONObject(payload) }.getOrNull() ?: run {
            pushEvent(
                JSONObject().put("type", "agentError").put("code", "BAD_REQUEST")
                    .put("message", "request payload is invalid"),
            )
            return@guarded
        }
        val requestId = obj.optString("requestId").take(64)
        if (requestId.isEmpty()) return@guarded
        val draftId = obj.optString("draftId")
        val draft = com.feelime.ime.agent.KeyboardDraftStore.load(context, draftId) ?: run {
            pushEvent(
                JSONObject().put("type", "keyboardAgentError")
                    .put("requestId", requestId).put("draftId", draftId)
                    .put("code", "NOT_FOUND").put("message", "keyboard draft not found"),
            )
            return@guarded
        }
        val baseRev = obj.optInt("baseRev", -1)
        val session = com.feelime.ime.agent.KeyboardAgentSessionStore.load(context, draftId)
        val requestedSession = obj.optString("sessionId")
        if (baseRev != draft.rev ||
            (requestedSession.isNotEmpty() && requestedSession != session.sessionId)
        ) {
            pushEvent(
                JSONObject().put("type", "keyboardAgentError")
                    .put("requestId", requestId).put("draftId", draftId)
                    .put("code", "STALE_REV")
                    .put("message", "the draft changed before the request"),
            )
            return@guarded
        }
        // 占槽与 release 的 closed 标记共用同一临界区：要么请求被受理
        // 并由 release 取消，要么 release 先关门、这里回一个明确的终态。
        synchronized(agentCommitLock) {
            if (closed) return@guarded
            if (!agentInFlight.compareAndSet(null, requestId)) {
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("requestId", requestId).put("draftId", draftId)
                        .put("code", "BUSY")
                        .put("message", "another request is still running"),
                )
                return@guarded
            }
            agentOwnedRequest = requestId
            agentCancelled.remove(requestId)
        }
        val requestedModel = obj.optString("model").trim()
        if (requestedModel.length > 128) {
            clearAgentInFlight(requestId)
            pushEvent(
                JSONObject().put("type", "keyboardAgentError")
                    .put("requestId", requestId).put("draftId", draftId)
                    .put("code", "BAD_MODEL").put("message", "model is invalid"),
            )
            return@guarded
        }
        val userText = obj.optString("text").take(2000)
        // 重发失败轮：失败时原生把用户消息补写进了会话，这里先摘掉
        // 队尾的同一条，避免重发后同一句话出现两次（也避免历史里重复）。
        val retryOf = obj.optString("retryOf").take(128)
        val interactions = obj.optJSONArray("interactions")
        val submitted = runCatching {
            agentWorker.execute {
            try {
                if (closed) return@execute
                val providers = com.feelime.ime.agent.AgentProviderStore
                val providerBase = providers.read(context)
                val admissionError = when {
                    providerBase.endpoint.isEmpty() ||
                        providerBase.id != obj.optString("providerId") ||
                        providerBase.endpoint != obj.optString("endpoint") -> "PROVIDER_CHANGED"
                    providers.transferDisclosureAccepted(context, providerBase) -> null
                    obj.optBoolean("transferConfirmed") &&
                        providers.acceptTransferDisclosure(context, providerBase) -> null
                    else -> "TRANSFER_NOT_CONFIRMED"
                }
                if (admissionError != null) {
                    pushEvent(
                        JSONObject().put("type", "keyboardAgentError")
                            .put("requestId", requestId).put("draftId", draftId)
                            .put("code", admissionError),
                    )
                    return@execute
                }
                // 锁内重读草稿再恢复/取会话：锁外快照可能已被刚完成的
                // 一轮提交超越；旧快照恢复会误删唯一的补写日志。
                val pair = synchronized(agentCommitLock) {
                    val fresh = com.feelime.ime.agent.KeyboardDraftStore.load(
                        context, draftId,
                    ) ?: throw com.feelime.ime.agent.AgentException(
                        "NOT_FOUND", "keyboard draft not found",
                    )
                    if (fresh.rev != baseRev) {
                        throw com.feelime.ime.agent.AgentException(
                            "STALE_REV", "the draft changed before the request",
                        )
                    }
                    com.feelime.ime.agent.AgentTurnJournal.recover(context, fresh)
                    if (com.feelime.ime.agent.KeyboardDraftStore.pendingTurnFile(
                            context, draftId,
                        ).isFile
                    ) {
                        // 上一轮草稿已提交但会话没写成功；覆盖日志会丢
                        // 掉唯一的补写依据，本轮必须等它恢复。
                        throw com.feelime.ime.agent.AgentException(
                            "SESSION_UNSAVED", "the previous turn is not saved yet",
                        )
                    }
                    var loaded = com.feelime.ime.agent.KeyboardAgentSessionStore.load(
                        context, draftId,
                    )
                    if (requestedSession.isNotEmpty() &&
                        requestedSession != loaded.sessionId
                    ) {
                        throw com.feelime.ime.agent.AgentException(
                            "STALE_REV", "the session changed before the request",
                        )
                    }
                    if (retryOf.isNotEmpty()) {
                        loaded = com.feelime.ime.agent.KeyboardAgentSessionStore
                            .dropTrailingUser(context, draftId, userText, retryOf)
                    }
                    fresh to loaded
                }
                val fresh = pair.first
                val session = pair.second
                // endpoint 与 key 在同一时刻取快照；key 还带 origin 校验——
                // 请求期间重新保存配置不会把旧 key 发到新地址。
                val provider = if (requestedModel.isNotEmpty()) {
                    providerBase.withModel(requestedModel)
                } else providerBase
                val apiKey = com.feelime.ime.agent.AgentProviderStore.apiKey(
                    context, provider.id, provider.baseUrl,
                )
                val turn = com.feelime.ime.agent.KeyboardAgent.runTurn(
                    provider, apiKey, fresh, userText, session, interactions,
                    knowledge = com.feelime.ime.agent.KeyboardAgentKnowledge { path ->
                        context.assets.open("agent-skills/$path").bufferedReader().use { it.readText() }
                    },
                    doublePinyinScheme = com.feelime.ime.engine.DoublePinyinScheme.resolve(context),
                    isCancelled = {
                        closed || agentCancelled.containsKey(requestId)
                    },
                    onConnection = { conn ->
                        if (conn == null) {
                            agentConnection.get()
                                ?.takeIf { it.requestId == requestId }
                                ?.let { agentConnection.compareAndSet(it, null) }
                        } else {
                            agentConnection.set(RequestConnection(requestId, conn))
                            if (closed || agentCancelled.containsKey(requestId)) {
                                conn.disconnect()
                            }
                        }
                    },
                    onProgress = { progress ->
                        if (!closed) {
                            pushEvent(
                                JSONObject().put("type", "keyboardAgentProgress")
                                    .put("requestId", requestId)
                                    .put("draftId", draftId)
                                    .put("event", progress),
                            )
                        }
                    },
                )
                if (closed) return@execute
                if (agentCancelled.remove(requestId) != null) return@execute
                val finishedAt = System.currentTimeMillis()
                // 恢复日志、草稿提交、会话追加、清日志共用同一个事务边界：
                // 另一个桥/下一次打开不会在中间插入恢复，造成重复入账或
                // 提前删掉唯一的恢复日志。
                val outcome = synchronized(agentCommitLock) {
                    runCatching {
                        com.feelime.ime.agent.AgentTurnJournal.write(
                            context, fresh, turn.draft, userText, turn.reply,
                            requestId = requestId,
                            sessionId = session.sessionId,
                            at = finishedAt,
                            durationMs = turn.durationMs,
                            usage = turn.usage,
                            toolCount = turn.tools.length(),
                        )
                    }.onFailure {
                        throw com.feelime.ime.agent.AgentException(
                            "SESSION_UNSAVED", "cannot persist the pending turn",
                        )
                    }
                    val saved = com.feelime.ime.agent.KeyboardDraftStore.commit(
                        context,
                        draftId = draftId,
                        baseRev = baseRev,
                        candidate = turn.draft,
                        isValid = {
                            !closed && !agentCancelled.containsKey(requestId)
                        },
                    )
                    if (saved == null) {
                        com.feelime.ime.agent.AgentTurnJournal.clear(context, draftId)
                        if (agentCancelled.containsKey(requestId)) return@execute
                        runCatching {
                            com.feelime.ime.agent.KeyboardAgentSessionStore.append(
                                context, session, "user", userText, at = finishedAt,
                                rev = baseRev, requestId = requestId, failureCode = "STALE_REV",
                            )
                        }
                        pushEvent(
                            JSONObject().put("type", "keyboardAgentError")
                                .put("requestId", requestId).put("draftId", draftId)
                                .put("code", "STALE_REV")
                                .put("message", "draft changed while the request was running"),
                        )
                        return@execute
                    }
                    // 停止晚到时用来区分「已提交」和「真取消」：页面据此
                    // 决定试打记录是收回待发还是算已消费。
                    agentCommitted.add(requestId)
                    val withReply = try {
                        com.feelime.ime.agent.KeyboardAgentSessionStore.appendTurn(
                            context, session, userText, turn.reply,
                            usage = turn.usage,
                            durationMs = turn.durationMs,
                            at = finishedAt,
                            turnId = requestId,
                            toolCount = turn.tools.length(),
                            baseRev = baseRev,
                            resultRev = saved.rev,
                        ).also { com.feelime.ime.agent.AgentTurnJournal.clear(context, draftId) }
                    } catch (error: Throwable) {
                        // 草稿已提交但会话写失败：通过 sessionSaved=false
                        // 告知页面，不能假装历史已经保存。
                        session
                    }
                    saved to withReply
                }
                val saved = outcome.first
                val withReply = outcome.second
                val sessionSaved = withReply !== session
                val compacted = runCatching {
                    val budget = com.feelime.ime.agent.KeyboardAgent.historyBudget(
                        provider, saved, userText, interactions,
                    )
                    com.feelime.ime.agent.KeyboardAgentSessionStore.compact(
                        context, withReply, budget,
                    )
                }.getOrDefault(withReply)
                pushEvent(
                    JSONObject().put("type", "keyboardAgentReply")
                        .put("requestId", requestId)
                        .put("draftId", draftId)
                        .put("sessionId", compacted.sessionId)
                        .put("baseRev", baseRev)
                        .put("resultRev", saved.rev)
                        .put("model", provider.model)
                        .put("reply", turn.reply)
                        .put("applied", turn.applied)
                        .put("durationMs", turn.durationMs)
                        .put("usage", JSONObject()
                            .put("input", turn.usage.input)
                            .put("output", turn.usage.output)
                            .put("reportedCalls", turn.usage.reportedCalls)
                            .put("missingCalls", turn.usage.missingCalls))
                        .put("tools", turn.tools)
                        .put("sessionSaved", sessionSaved)
                        .put("draft", saved.toJson().put("packageId", saved.packageId))
                        .put("session", compacted.toJson())
                        .put("installed", installedJson(saved) ?: JSONObject.NULL),
                )
            } catch (error: com.feelime.ime.agent.AgentException) {
                if (agentCancelled.remove(requestId) != null) return@execute
                runCatching {
                    com.feelime.ime.agent.KeyboardAgentSessionStore.append(
                        context,
                        com.feelime.ime.agent.KeyboardAgentSessionStore.load(
                            context, draftId,
                        ),
                        "user", userText, rev = baseRev,
                        requestId = requestId, failureCode = error.code,
                    )
                }
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("requestId", requestId).put("draftId", draftId)
                        .put("code", error.code)
                        .put("message", error.message ?: error.code),
                )
            } catch (error: Throwable) {
                if (agentCancelled.remove(requestId) != null) return@execute
                runCatching {
                    com.feelime.ime.agent.KeyboardAgentSessionStore.append(
                        context, com.feelime.ime.agent.KeyboardAgentSessionStore.load(context, draftId),
                        "user", userText, rev = baseRev, requestId = requestId, failureCode = "AGENT_FAILED",
                    )
                }
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("requestId", requestId).put("draftId", draftId)
                        .put("code", "AGENT_FAILED")
                        .put("message", error.javaClass.simpleName),
                )
            } finally {
                agentCommitted.remove(requestId)
                clearAgentInFlight(requestId)
            }
            }
        }.onFailure {
            // executor 拒绝/提交前异常：占槽必须在这里收尾，否则桥会
            // 永久 BUSY（worker 的 finally 还没机会运行）。
            clearAgentInFlight(requestId)
            pushEvent(
                JSONObject().put("type", "keyboardAgentError")
                    .put("requestId", requestId).put("draftId", draftId)
                    .put("code", "AGENT_FAILED")
                    .put("message", it.javaClass.simpleName),
            )
        }
    }

    /** 按值匹配并清在途标记：AtomicReference 的 CAS 比的是对象身份，
     *  两次桥调用传进来的同值字符串不能直接当比较目标。 */
    private fun clearAgentInFlight(requestId: String) {
        val current = agentInFlight.get()
        if (current != null && current == requestId) {
            agentInFlight.compareAndSet(current, null)
        }
        if (agentOwnedRequest == requestId) agentOwnedRequest = null
    }

    @JavascriptInterface
    fun stopKeyboardAgentTurn(requestId: String, token: String) = guarded(token) {
        val id = requestId.take(64)
        val committed = synchronized(agentCommitLock) {
            val already = agentCommitted.remove(id)
            agentCancelled[id] = true
            already
        }
        clearAgentInFlight(id)
        agentConnection.get()?.takeIf { it.requestId == id }?.let {
            if (agentConnection.compareAndSet(it, null)) it.conn.disconnect()
        }
        pushEvent(
            JSONObject().put("type", "keyboardAgentStopped")
                .put("requestId", id)
                .put("committed", committed),
        )
    }

    @JavascriptInterface
    fun compactKeyboardAgentSession(payload: String, token: String) = guarded(token) {
        val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return@guarded
        val draftId = obj.optString("draftId")
        val session = com.feelime.ime.agent.KeyboardAgentSessionStore.load(context, draftId)
        val before = com.feelime.ime.agent.AgentCompaction.estimate(
            session.summary, session.messages,
        )
        val compacted = try {
            com.feelime.ime.agent.KeyboardAgentSessionStore.compact(
                context, session, maxChars = 1200,
            )
        } catch (error: Throwable) {
            pushEvent(
                JSONObject().put("type", "agentError")
                    .put("code", "COMPACT_FAILED")
                    .put("message", error.javaClass.simpleName),
            )
            return@guarded
        }
        val after = com.feelime.ime.agent.AgentCompaction.estimate(
            compacted.summary, compacted.messages,
        )
        pushEvent(
            JSONObject().put("type", "keyboardAgentCompacted")
                .put("draftId", draftId)
                .put("session", compacted.toJson())
                .put("removed", (session.messages.size - compacted.messages.size)
                    .coerceAtLeast(0))
                .put("beforeChars", before)
                .put("afterChars", after),
        )
    }

    @JavascriptInterface
    fun installKeyboardDraftById(payload: String, token: String) = guarded(token) {
        val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return@guarded
        val draftId = obj.optString("draftId")
        val expectedRev = obj.optInt("rev", -1)
        worker.execute {
            try {
                val draft = com.feelime.ime.agent.KeyboardDraftStore.load(context, draftId)
                    ?: throw com.feelime.ime.agent.AgentException(
                        "NOT_FOUND", "keyboard draft not found",
                    )
                if (expectedRev > 0 && draft.rev != expectedRev) {
                    throw com.feelime.ime.agent.AgentException(
                        "STALE_REV", "the draft changed before the install",
                    )
                }
                val result = com.feelime.ime.agent.KeyboardDraftExporter.build(context, draft)
                installAddonFile(result.zip, "agent")
            } catch (error: com.feelime.ime.agent.AgentException) {
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("draftId", draftId)
                        .put("code", error.code).put("message", error.message),
                )
            } catch (error: Throwable) {
                val code = (error as? com.feelime.ime.engine.AddonException)?.code
                    ?: "INSTALL_FAILED"
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("draftId", draftId)
                        .put("code", code).put("message", error.message ?: code),
                )
            }
        }
    }

    @JavascriptInterface
    fun exportKeyboardDraftById(payload: String, token: String) = guarded(token) {
        val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return@guarded
        val draftId = obj.optString("draftId")
        val expectedRev = obj.optInt("rev", -1)
        worker.execute {
            try {
                val draft = com.feelime.ime.agent.KeyboardDraftStore.load(context, draftId)
                    ?: throw com.feelime.ime.agent.AgentException(
                        "NOT_FOUND", "keyboard draft not found",
                    )
                if (expectedRev > 0 && draft.rev != expectedRev) {
                    throw com.feelime.ime.agent.AgentException(
                        "STALE_REV", "the draft changed before the export",
                    )
                }
                val result = com.feelime.ime.agent.KeyboardDraftExporter.build(context, draft)
                // 分享模式：不再走 SAF 建文件，而是落一份私有 cache 后
                // 由系统分享面板让用户选择保存到文件或其他应用。
                val dir = java.io.File(context.cacheDir, "exports").apply { mkdirs() }
                dir.listFiles { file ->
                    file.name.startsWith("feelime-keyboard-") && file.name.endsWith(".zip")
                }?.forEach { stale ->
                    // 只清理旧导出；正在分享的最近一份由系统立即消费。
                    if (System.currentTimeMillis() - stale.lastModified() > 10 * 60_000L) {
                        stale.delete()
                    }
                }
                val stamp = System.currentTimeMillis()
                val target = java.io.File(dir, "feelime-keyboard-$stamp-${result.fileName}")
                result.zip.inputStream().use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                result.zip.delete()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching {
                        val uri = FileProvider.getUriForFile(
                            context, "${context.packageName}.files", target,
                        )
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "application/zip"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, result.fileName)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(
                            Intent.createChooser(send, result.fileName)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }.onFailure { Log.w(TAG, "keyboard draft share failed", it) }
                }
                pushEvent(
                    JSONObject().put("type", "keyboardDraftExported")
                        .put("draftId", draftId)
                        .put("fileName", result.fileName)
                        .put("packageId", result.packageId)
                        .put("sha256", result.bytesSha256),
                )
            } catch (error: com.feelime.ime.agent.AgentException) {
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("draftId", draftId)
                        .put("code", error.code).put("message", error.message),
                )
            } catch (error: Throwable) {
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("draftId", draftId)
                        .put("code", "EXPORT_FAILED")
                        .put("message", error.message ?: "export failed"),
                )
            }
        }
    }

    /** 用户在 CreateDocument 里取消：临时包立即回收并结束导出提示。
     *  operationId 匹配才回收；迟到的旧回调用另一个导出的槽不能误删。 */
    fun discardPendingDraftExport(operationId: String = "") {
        val draftId: String
        synchronized(exportLock) {
            val ownerOp = pendingExportOperation.get() ?: loadPendingOperation(context)
            // 缺失/过期 ID 对当前槽零影响：不能先清占位再核对归属，
            // 否则迟到的旧回调能破坏正在等待的导出。
            if (ownerOp.isEmpty() || operationId.isEmpty() || operationId != ownerOp) {
                return
            }
            draftId = pendingDraftExporter.get()?.draftId
                ?: loadPendingExport(context)?.draftId.orEmpty()
            pendingDraftExporter.getAndSet(null)?.zip?.delete()
            clearPendingExport(context)
        }
        pushEvent(
            JSONObject().put("type", "keyboardDraftExportCancelled")
                .put("operationId", operationId)
                .put("draftId", draftId),
        )
    }

    /** Activity 的 CreateDocument 回调（不经页面 token，与备份导出同语义）。 */
    fun writeKeyboardDraftToUri(uri: Uri, operationId: String = "") {
        val pending: com.feelime.ime.agent.KeyboardDraftExporter.Result
        synchronized(exportLock) {
            // 进程在选择器打开期间被回收时，companion 已丢；用落盘副本
            // 收尾，但必须持有与当前槽严格相等的非空 operationId。
            val ownerOp = pendingExportOperation.get() ?: loadPendingOperation(context)
            if (ownerOp.isEmpty() || operationId.isEmpty() || operationId != ownerOp) {
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("code", "EXPORT_STALE")
                        .put("message", "this export is no longer active"),
                )
                return
            }
            pending = pendingDraftExporter.get() ?: loadPendingExport(context) ?: run {
                clearPendingExport(context)
                return
            }
            // 写入期间继续占着槽：下一次导出不能把它当孤儿清掉。
            pendingDraftExporter.set(pending)
            pendingExportOperation.set(operationId)
        }
        val submitted = runCatching {
            worker.execute {
            try {
                context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                    output.write(pending.bytes)
                } ?: throw java.io.IOException("no output stream")
                pushEvent(
                    JSONObject().put("type", "keyboardDraftExported")
                        .put("fileName", pending.fileName)
                        .put("packageId", pending.packageId)
                        .put("draftId", pending.draftId)
                        .put("sha256", pending.bytesSha256),
                )
            } catch (error: Throwable) {
                val code = (error as? com.feelime.ime.agent.AgentException)?.code
                    ?: "EXPORT_FAILED"
                pushEvent(
                    JSONObject().put("type", "keyboardAgentError")
                        .put("draftId", pending.draftId)
                        .put("code", code)
                        .put("message", error.message ?: "export failed"),
                )
            } finally {
                synchronized(exportLock) {
                    // 只清理仍属于本次 operation 的槽；同字节的新一轮
                    // 导出不能被旧回调按 sha 误删。
                    val owner = pendingExportOperation.get()
                        ?: loadPendingOperation(context)
                    if (owner == operationId) {
                        pending.zip.delete()
                        pendingDraftExporter.set(null)
                        clearPendingExport(context)
                    }
                }
            }
            }
        }.onFailure {
            synchronized(exportLock) {
                if ((pendingExportOperation.get() ?: loadPendingOperation(context)) ==
                    operationId
                ) {
                    pending.zip.delete()
                    pendingDraftExporter.set(null)
                    clearPendingExport(context)
                }
            }
        }
        submitted.getOrNull()
    }


    private fun guarded(token: String, body: () -> Unit) {
        if (closed) return
        if (pageToken.isEmpty() || token != pageToken) {
            Log.w(TAG, "settings bridge call rejected (bad token)")
            return
        }
        body()
    }

    /** 在途 HTTP 连接：取消/释放时直接断开，下一轮不必等旧请求 60s 读超时。 */
    private data class RequestConnection(
        val requestId: String,
        val conn: java.net.HttpURLConnection,
    )

    private companion object {
        /** Agent 单飞与提交裁决放进程级：Activity 重建后新旧桥不会同时
         *  写草稿/会话；worker 也常驻，旧桥销毁不杀新桥的请求。 */
        val agentInFlight = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val agentCancelled = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        val agentCommitted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val agentWorker: java.util.concurrent.ExecutorService =
            java.util.concurrent.Executors.newSingleThreadExecutor { task ->
                Thread(task, "feelime-kb-agent")
            }
        val agentConnection =
            java.util.concurrent.atomic.AtomicReference<RequestConnection?>(null)
        val agentCommitLock = Any()

        /** Activity 重建后新桥仍要能完成已经打开的 CreateDocument：
         *  待写结果放进程级静态，而不是某个 bridge 实例。 */
        val pendingDraftExporter =
            java.util.concurrent.atomic.AtomicReference<com.feelime.ime.agent.KeyboardDraftExporter.Result?>()
        val pendingExportOperation =
            java.util.concurrent.atomic.AtomicReference<String?>()
        const val EXPORT_PREFS = "feelime_agent"
        const val EXPORT_FILE = "export-pending.zip"

        private fun exportPendingFile(context: android.content.Context): java.io.File =
            java.io.File(
                java.io.File(context.noBackupFilesDir, "keyboard-agent"),
                EXPORT_FILE,
            ).apply { parentFile?.mkdirs() }

        val exportLock = Any()

        /** 原子占用唯一的导出槽，并把待写字节落到私有目录。 */
        private fun claimPendingExport(
            context: android.content.Context,
            result: com.feelime.ime.agent.KeyboardDraftExporter.Result,
            operationId: String,
        ): com.feelime.ime.agent.KeyboardDraftExporter.Result = synchronized(exportLock) {
            if (pendingDraftExporter.get() != null || pendingExportOperation.get() != null) {
                throw com.feelime.ime.agent.AgentException(
                    "EXPORT_BUSY", "another export is still pending",
                )
            }
            // 只有磁盘副本、没有内存占位 = 启动选择器前进程就退出了，
            // 不可能还有回调；清掉孤儿，别让导出槽永久占用。
            if (loadPendingExport(context) != null) {
                clearPendingExport(context)
            }
            val target = try {
                persistPendingExport(context, result, operationId)
            } catch (error: Throwable) {
                clearPendingExport(context)
                throw error
            }
            // 落盘副本就绪后，cacheDir 里的临时包可以删；后续读写
            // 都只认私有目录的副本。
            result.zip.delete()
            val pending = result.copy(zip = target)
            pendingDraftExporter.set(pending)
            pendingExportOperation.set(operationId)
            pending
        }

        /** 落盘一份待写字节 + 元数据：选择器打开期间进程被杀也能收尾。 */
        private fun persistPendingExport(
            context: android.content.Context,
            result: com.feelime.ime.agent.KeyboardDraftExporter.Result,
            operationId: String,
        ): java.io.File {
            val target = exportPendingFile(context)
            val tmp = java.io.File(target.parentFile, "$EXPORT_FILE.tmp")
            tmp.outputStream().use { it.write(result.bytes) }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw java.io.IOException("cannot persist the pending export")
            }
            val saved = context.getSharedPreferences(EXPORT_PREFS, android.content.Context.MODE_PRIVATE)
                .edit()
                .putString("export_name", result.fileName)
                .putString("export_package", result.packageId)
                .putString("export_sha256", result.bytesSha256)
                .putString("export_operation", operationId)
                .putString("export_draft", result.draftId)
                .commit()
            if (!saved) throw java.io.IOException("cannot persist the export metadata")
            return target
        }

        private fun loadPendingExport(
            context: android.content.Context,
        ): com.feelime.ime.agent.KeyboardDraftExporter.Result? {
            val file = exportPendingFile(context)
            if (!file.isFile) return null
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
            val prefs = context.getSharedPreferences(EXPORT_PREFS, android.content.Context.MODE_PRIVATE)
            val sha = prefs.getString("export_sha256", "").orEmpty()
            val actual = java.security.MessageDigest.getInstance("SHA-256")
                .digest(bytes).joinToString("") { "%02x".format(it) }
            if (sha.isEmpty() || sha != actual) {
                clearPendingExport(context)
                return null
            }
            return com.feelime.ime.agent.KeyboardDraftExporter.Result(
                zip = file,
                fileName = prefs.getString("export_name", "").orEmpty().ifEmpty { "keyboard.zip" },
                packageId = prefs.getString("export_package", "").orEmpty(),
                bytesSha256 = sha,
                bytes = bytes,
                draftId = prefs.getString("export_draft", "").orEmpty(),
            )
        }

        private fun loadPendingOperation(context: android.content.Context): String =
            context.getSharedPreferences(EXPORT_PREFS, android.content.Context.MODE_PRIVATE)
                .getString("export_operation", "").orEmpty()

        private fun clearPendingExport(context: android.content.Context) {
            exportPendingFile(context).delete()
            pendingExportOperation.set(null)
            context.getSharedPreferences(EXPORT_PREFS, android.content.Context.MODE_PRIVATE)
                .edit()
                .remove("export_name")
                .remove("export_package")
                .remove("export_sha256")
                .remove("export_operation")
                .remove("export_draft")
                .apply()
        }
        const val TAG = "FeelimeSettings"
        const val DEFAULT_GITHUB_SOURCE = "https://github.com/feelime/feelime"
        const val STATE_AUTO_CHECK_ENABLED = "update_auto_check_enabled"
        const val STATE_AUTO_CHECK_LAST_ATTEMPT_AT = "update_auto_check_last_attempt_at"

        /** 备份文件大小上限：userdb base64 后通常几百 KB，给到 64MB 防呆。 */
        const val MAX_BACKUP_BYTES = 64 * 1024 * 1024
        /** 没有官方归档可选的模型（issue #120 的整套模型）只能下载。 */
        const val IMPORT_NOT_OFFERED = "该模型只能下载安装"
    }
}

/** Android may persist a component as either `pkg/.Service` or
 * `pkg/pkg.Service`; compare both forms without relying on a particular
 * Settings provider's flattening choice. */
internal fun matchesDefaultImeComponent(
    flat: String?,
    packageName: String,
    serviceClassName: String,
): Boolean {
    val value = flat?.trim().orEmpty()
    val slash = value.indexOf('/')
    if (slash <= 0 || slash == value.lastIndex) return false
    if (value.substring(0, slash) != packageName) return false
    val classPart = value.substring(slash + 1)
    val shortName = serviceClassName.removePrefix("$packageName.")
    return classPart == serviceClassName ||
        classPart == ".$shortName" ||
        classPart == shortName
}

/** Pure daily-check policy so the preference distinction is JVM-testable. */
internal object UpdateCheckThrottle {
    const val INTERVAL_MS = 24L * 60L * 60L * 1_000L

    fun isDue(
        enabled: Boolean,
        sourceConfigured: Boolean,
        source: String,
        nowMs: Long,
        lastAttemptMs: Long,
    ): Boolean {
        if (!enabled) return false
        if (sourceConfigured && source.isBlank()) return false
        // Zero is the persisted "never attempted" sentinel.  Keep any other
        // timestamp (including synthetic negative values used by JVM tests)
        // as a real attempt so a failed request still consumes the full day
        // budget instead of being retried immediately.
        if (lastAttemptMs == 0L) return true
        val elapsed = nowMs - lastAttemptMs
        return elapsed >= INTERVAL_MS
    }
}

/** design §15: native single source of truth for the custom keyboard
 * table (the IME WebView mirrors it through its bridge). */
class CustomKeysStore internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    fun json(): String = prefs.getString(KEY_JSON, "") ?: ""

    fun symbolCategories(): JSONArray =
        parseSymbolCategories(prefs.getString(KEY_SYMBOL_CATEGORIES, "").orEmpty()) ?: JSONArray()

    fun saveSymbolCategories(json: String): Boolean {
        val categories = parseSymbolCategories(json) ?: return false
        return prefs.edit().putString(KEY_SYMBOL_CATEGORIES, categories.toString()).commit()
    }

    private fun parseSymbolCategories(json: String): JSONArray? {
        if (json.length > 393216) return null
        val source = runCatching { JSONArray(json) }.getOrNull() ?: return null
        if (source.length() > 34) return null
        val result = JSONArray()
        val usedIds = mutableSetOf<String>()
        var userCount = 0
        var hasDefault = false
        for (index in 0 until source.length()) {
            val row = source.optJSONObject(index) ?: return null
            val id = row.opt("id") as? String ?: return null
            if (!usedIds.add(id) || !SYMBOL_CATEGORY_ID.matches(id)) return null
            val cleaned = JSONObject().put("id", id)
            if (row.opt("hidden") == true) cleaned.put("hidden", true)
            if (row.opt("default") == true) {
                if (hasDefault) return null
                hasDefault = true
                cleaned.put("default", true)
            }
            if (id.startsWith("user-")) {
                if (++userCount > 20) return null
                val name = (row.opt("name") as? String)?.trim().orEmpty()
                if (name.length !in 1..18 || !readSymbolCategoryLayout(row, cleaned, 100)) return null
                cleaned.put("name", name)
                if (row.has("original")) {
                    val original = row.optJSONObject("original") ?: return null
                    val layout = JSONObject()
                    if (!readSymbolCategoryLayout(original, layout, 100)) return null
                    cleaned.put("original", layout)
                }
            } else if (id in EDITABLE_SYMBOL_CATEGORIES && row.has("values")) {
                if (!readSymbolCategoryLayout(row, cleaned, 200)) return null
            } else if (id == "quote" && row.has("variants")) {
                val variants = row.optJSONObject("variants") ?: return null
                val lengths = if (row.has("variantRowLengths")) {
                    row.optJSONObject("variantRowLengths") ?: return null
                } else null
                val layouts = JSONObject()
                val rowLengths = JSONObject()
                for (variant in listOf("zh", "en")) {
                    val values = symbolCategoryValues(variants.optJSONArray(variant), 200) ?: return null
                    layouts.put(variant, values)
                    if (lengths != null) {
                        val sizes = lengths.optJSONArray(variant) ?: return null
                        if (!validSymbolRowLengths(sizes, values.length())) return null
                        rowLengths.put(variant, sizes)
                    }
                }
                cleaned.put("variants", layouts)
                if (lengths != null) cleaned.put("variantRowLengths", rowLengths)
            }
            result.put(cleaned)
        }
        return result
    }

    private fun readSymbolCategoryLayout(source: JSONObject, layout: JSONObject, limit: Int): Boolean {
        val values = symbolCategoryValues(source.optJSONArray("values"), limit) ?: return false
        layout.put("values", values)
        if (source.has("rowLengths")) {
            val lengths = source.optJSONArray("rowLengths") ?: return false
            if (!validSymbolRowLengths(lengths, values.length())) return false
            layout.put("rowLengths", lengths)
        }
        return true
    }

    private fun validSymbolRowLengths(lengths: JSONArray, keyCount: Int): Boolean {
        if (lengths.length() !in 1..keyCount) return false
        var total = 0
        for (index in 0 until lengths.length()) {
            val length = lengths.opt(index) as? Int ?: return false
            if (length !in 1..10) return false
            total += length
        }
        return total == keyCount
    }

    private fun symbolCategoryValues(values: JSONArray?, limit: Int): JSONArray? {
        if (values == null || values.length() !in 1..limit) return null
        for (index in 0 until values.length()) {
            val value = values.opt(index) as? String ?: return null
            if (value.length !in 1..24 || value.any { it.isWhitespace() }) return null
        }
        return values
    }

    /** 未写过 pref 的存储必须视为启用（codex 评审 P1）：§15 之前版本的
     *  定制键表只存在于键盘 localStorage，首次 hello 时靠 customKeys()
     *  返回空串走上推迁移；默认若是 false 会答 "disabled"，键盘先删掉
     *  本地表、迁移永远不发生。显式关闭（setEnabled(false)）才答 disabled。 */
    fun enabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)

    fun summary(): String = summary(null)

    fun summary(context: Context?): String {
        val raw = json()
        val noCustom = if (context == null) "未定制" else t(context, "未定制", "No custom keys")
        if (raw.isEmpty()) return noCustom
        val rows = runCatching { JSONObject(raw).optJSONArray("rows") }.getOrNull() ?: return noCustom
        var count = 0
        for (row in rows.iterate()) count += row.length()
        return if (context == null) "已定制 $count 个键"
        else t(context, "已定制 $count 个键", "$count custom keys")
    }

    fun save(json: String, enabled: Boolean) {
        prefs.edit().putString(KEY_JSON, json).putBoolean(KEY_ENABLED, enabled).commit()
    }

    /** 只切开关不动 json（issue #39-2）：设置页的启用开关拨动即生效，
     *  不再要求顺手点「保存定制」。 */
    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).commit()
    }

    /** 键盘桥 customKeys() 的应答串：空串=未设置（触发键盘 localStorage
     *  表上推迁移），其余=json 本体。关闭开关（enabled=false）时 rows
     *  置空、langKeys 保留（2026-10-12 用户裁定：开关只关符号页定制，
     *  语言键盘定制不受连坐——此前答 "disabled" 会让键盘删掉整个镜像，
     *  langKeys 一起没）。pref 里的完整 json 不动，开关拨回即恢复。 */
    fun syncAnswer(): String {
        if (enabled()) return json()
        val raw = json()
        if (raw.isEmpty()) return ""
        return runCatching {
            val obj = JSONObject(raw)
            obj.put("rows", JSONArray("[[],[],[]]"))
            obj.toString()
        }.getOrDefault("")
    }

    private fun JSONArray.iterate(): Sequence<JSONArray> = sequence {
        for (index in 0 until length()) yield(optJSONArray(index) ?: JSONArray())
    }

    private companion object {
        const val PREFS = "feelime_custom_keys"
        const val KEY_JSON = "json"
        const val KEY_ENABLED = "enabled"
        const val KEY_SYMBOL_CATEGORIES = "symbol_categories"
        private val EDITABLE_SYMBOL_CATEGORIES = setOf(
            "money", "math", "special", "boxdraw", "arrows", "num", "pinyin", "hira", "kata", "greek",
        )
        val SYMBOL_CATEGORY_ID = Regex("[a-z]{2,20}|user-[a-z0-9]{1,24}")
    }
}
