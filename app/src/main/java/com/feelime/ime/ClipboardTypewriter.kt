package com.feelime.ime

import java.text.BreakIterator
import java.util.Locale

/**
 * 剪贴板逐字输入控制器（issue #140）：
 * - 按用户看到的完整字素（Grapheme Cluster）分次提交，保留换行、空格与组合 Emoji；
 * - 任务严格绑定启动时的编辑框代际（[boundGeneration]）；
 * - 切框/切应用、收起键盘、手动移动光标或继续打字时立即停止剩余提交，
 *   已经上屏的文字完整留在编辑框里。
 *
 * 纯 Kotlin 实现（不依赖 Android Handler/InputConnection），可直接在 JVM 单元测试。
 */
internal class ClipboardTypewriter(
    private val schedule: (delayMs: Long, action: Runnable) -> Cancellable,
    private val currentGeneration: () -> Long,
    private val isViewShown: () -> Boolean,
    private val onPrepare: () -> Unit,
    private val commitGrapheme: (String) -> Boolean,
    private val onStateChanged: (State) -> Unit,
) {
    fun interface Cancellable {
        fun cancel()
    }

    data class State(
        val active: Boolean,
        val committed: Int,
        val total: Int,
        val reason: String = "",
    )

    var isActive: Boolean = false
        private set

    var boundGeneration: Long = -1L
        private set

    private var graphemes: List<String> = emptyList()
    private var committed: Int = 0
    private var pendingTask: Cancellable? = null
    private val expectedAdvances = ArrayDeque<Int>()

    fun start(text: String, generation: Long): Boolean {
        if (isActive) stop("replaced")
        val parts = splitGraphemes(text)
        if (parts.isEmpty()) return false
        if (!isViewShown() || currentGeneration() != generation) return false

        onPrepare()
        if (!isViewShown() || currentGeneration() != generation) return false

        graphemes = parts
        committed = 0
        boundGeneration = generation
        expectedAdvances.clear()
        isActive = true
        onStateChanged(State(active = true, committed = 0, total = parts.size))
        scheduleNext(INITIAL_DELAY_MS)
        return true
    }

    fun stop(reason: String = "stopped") {
        val wasActive = isActive
        pendingTask?.cancel()
        pendingTask = null
        isActive = false
        boundGeneration = -1L
        expectedAdvances.clear()
        if (wasActive) {
            onStateChanged(State(active = false, committed = committed, total = graphemes.size, reason = reason))
        }
    }

    /**
     * 区分自身 [commitGrapheme] 引发的光标前进与用户/宿主外部光标变化：
     * 允许单次或宿主合并后的多次预期前移；任意非预期跳转/选区变化立即停止。
     */
    fun onSelectionChanged(oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int) {
        if (!isActive) return
        if (oldStart == newStart && oldEnd == newEnd) return
        if (newStart != newEnd) {
            stop("selection_changed")
            return
        }
        val deltaFromStart = newStart - oldStart
        val deltaFromEnd = newStart - oldEnd
        var acc = 0
        var matchedCount = 0
        for (i in expectedAdvances.indices) {
            acc += expectedAdvances[i]
            if (acc == deltaFromStart || (oldStart != oldEnd && acc == deltaFromEnd)) {
                matchedCount = i + 1
                break
            }
            if (acc > maxOf(deltaFromStart, deltaFromEnd)) break
        }
        if (matchedCount > 0) {
            repeat(matchedCount) { expectedAdvances.removeFirst() }
        } else {
            stop("selection_changed")
        }
    }

    private fun scheduleNext(delayMs: Long) {
        pendingTask?.cancel()
        pendingTask = schedule(delayMs, Runnable { step() })
    }

    private fun step() {
        pendingTask = null
        if (!isActive) return
        if (!isViewShown()) {
            stop("view_hidden")
            return
        }
        if (currentGeneration() != boundGeneration) {
            stop("editor_changed")
            return
        }
        if (committed >= graphemes.size) {
            finish()
            return
        }
        val grapheme = graphemes[committed]
        expectedAdvances.addLast(grapheme.length)
        val ok = commitGrapheme(grapheme)
        if (!ok) {
            if (expectedAdvances.isNotEmpty()) expectedAdvances.removeLast()
            stop("commit_failed")
            return
        }
        committed += 1
        if (committed >= graphemes.size) {
            finish()
        } else {
            onStateChanged(State(active = true, committed = committed, total = graphemes.size))
            scheduleNext(delayForGrapheme(grapheme))
        }
    }

    private fun finish() {
        pendingTask?.cancel()
        pendingTask = null
        isActive = false
        boundGeneration = -1L
        expectedAdvances.clear()
        onStateChanged(State(active = false, committed = committed, total = graphemes.size, reason = "completed"))
    }

    companion object {
        const val INITIAL_DELAY_MS = 20L
        const val BASE_DELAY_MS = 55L
        const val PUNCT_DELAY_MS = 95L
        const val NEWLINE_DELAY_MS = 130L

        private const val PAUSE_PUNCTUATION = "，。！？；,.!?;"

        /** 将文本按用户可见的完整字符（Grapheme Cluster）拆分，统一换行符。 */
        fun splitGraphemes(text: String): List<String> {
            if (text.isEmpty()) return emptyList()
            val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
            val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
            iterator.setText(normalized)
            val result = ArrayList<String>(normalized.length)
            var start = iterator.first()
            var end = iterator.next()
            while (end != BreakIterator.DONE) {
                result.add(normalized.substring(start, end))
                start = end
                end = iterator.next()
            }
            return result
        }

        fun delayForGrapheme(grapheme: String): Long = when {
            grapheme == "\n" -> NEWLINE_DELAY_MS
            grapheme.length == 1 && grapheme[0] in PAUSE_PUNCTUATION -> PUNCT_DELAY_MS
            else -> BASE_DELAY_MS
        }
    }
}
