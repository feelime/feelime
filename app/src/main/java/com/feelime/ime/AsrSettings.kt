package com.feelime.ime

import android.app.ActivityManager
import android.content.Context

/** 语音识别设置（feelime_asr prefs）： 的两个用户可调项。 */
object AsrSettings {
    const val KEY_TINY_STREAMING = "tinyasr_streaming"
    const val KEY_TINY_SOURCE = "tinyasr_source"
    const val KEY_TINY_LANGUAGE = "tinyasr_language"
    const val DEFAULT_TINY_LANGUAGE = "zh-Hans"
    const val PREFS = "feelime_asr"
    /** true = 语音结果剥掉句尾句号（默认， 行为）。 */
    const val KEY_STRIP_FINAL_PERIOD = "strip_final_period"
    const val KEY_COMPACT_SINGLE_LETTERS = "compact_single_letters"

    fun compactSingleLetters(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_COMPACT_SINGLE_LETTERS, false)
    /** true = 最终文本把汉字数字按规则转阿拉伯（数量/日期/小数，issue #78）。
     *  默认关：不动存量用户的输出感知。 */
    const val KEY_ITN = "asr_number_itn"
    /** true = 强制把所有可解析的中文数字转成阿拉伯数字（跳过智能语境保留，issue #134）。
     *  仅在 [KEY_ITN] 开启时生效，默认关。 */
    const val KEY_ITN_FORCE_ALL = "asr_number_itn_force_all"

    fun itnForceAll(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ITN_FORCE_ALL, false)
    /** 热词表，一行一个。 */
    const val KEY_HOTWORDS = "hotwords"
    const val KEY_HOTWORDS_ENABLED = "hotwords_enabled"

    fun totalMemory(context: Context): Long {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0
        return ActivityManager.MemoryInfo().also(manager::getMemoryInfo).totalMem
    }

    fun recognitionMode(context: Context): AsrRecognitionMode = AsrRecognitionMode.forMemory(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_RECOGNITION_MODE, null),
        totalMemory(context),
    )
    /** 默认常驻；开启后录音结束空闲五分钟卸载，下次使用重新加载。 */
    const val KEY_IDLE_UNLOAD = "idle_unload"
    /** true = 录音改用 VOICE_COMMUNICATION 并启用系统回声消除/降噪（issue #139），
     *  适合播放背景音/视频时进行语音输入；默认关以保持各 ROM 兼容。 */
    const val KEY_ECHO_CANCELLATION = "echo_cancellation"

    fun echoCancellation(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ECHO_CANCELLATION, false)
    /** 识别引擎（[AsrEngineKind.value]）。只有 X-ASR 缺模型时回落到标准版。 */
    const val KEY_ENGINE = "engine"
    /** 识别模式（[AsrRecognitionMode.value]）：两段式 / 只流式 / 只整句，
     *  小内存设备只加载一个模型。 */
    const val KEY_RECOGNITION_MODE = "recognition_mode"
    /** 上一次加载 X-ASR 引擎失败的原因（缺省=没有失败）。文件齐全但加载
     *  失败时引擎同样回落 default，设置页据此说明实际在跑的是哪一套。 */
    const val KEY_ENGINE_LOAD_FAILURE = "engine_load_failure"
    /** 上一次录音真正跑的引擎（[AsrEngineKind.value]）与它开始聆听的时刻
     *  （epoch 毫秒），缺省=还没录过音。引擎已在内存时切换不触发加载、
     *  没有任何可见信号，设置页靠这两项回答「刚才用的是哪一套」。 */
    const val KEY_LAST_ENGINE = "last_engine"
    const val KEY_LAST_ENGINE_AT = "last_engine_at"
}
