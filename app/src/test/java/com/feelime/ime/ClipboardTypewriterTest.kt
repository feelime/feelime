package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardTypewriterTest {

    private class FakeScheduler {
        private data class Entry(val runAt: Long, val action: Runnable, var cancelled: Boolean = false)
        private val queue = mutableListOf<Entry>()
        var now: Long = 0L

        fun schedule(delayMs: Long, action: Runnable): ClipboardTypewriter.Cancellable {
            val entry = Entry(now + delayMs, action)
            queue.add(entry)
            return ClipboardTypewriter.Cancellable { entry.cancelled = true }
        }

        fun runNext(): Boolean {
            val next = queue.filter { !it.cancelled }.minByOrNull { it.runAt } ?: return false
            queue.remove(next)
            now = next.runAt
            next.action.run()
            return true
        }

        fun runAll() {
            while (runNext()) { /* drain */ }
        }
    }

    @Test
    fun splitGraphemesPreservesNewlinesSpacesAndCompositeEmojis() {
        val parts = ClipboardTypewriter.splitGraphemes("你好 \r\n👨‍👩‍👧‍👦🇨🇳👍🏽")
        assertEquals(listOf("你", "好", " ", "\n", "👨‍👩‍👧‍👦", "🇨🇳", "👍🏽"), parts)
    }

    @Test
    fun typesAllGraphemesInOrderAfterPreparingComposing() {
        val scheduler = FakeScheduler()
        var prepared = 0
        val committed = mutableListOf<String>()
        val states = mutableListOf<ClipboardTypewriter.State>()
        val tw = ClipboardTypewriter(
            schedule = scheduler::schedule,
            currentGeneration = { 10L },
            isViewShown = { true },
            onPrepare = { prepared += 1 },
            commitGrapheme = { g -> committed.add(g); true },
            onStateChanged = { states.add(it) },
        )

        assertTrue(tw.start("甲乙\n👍🏽", 10L))
        assertEquals(1, prepared)
        assertTrue(tw.isActive)
        scheduler.runAll()

        assertFalse(tw.isActive)
        assertEquals(listOf("甲", "乙", "\n", "👍🏽"), committed)
        assertEquals("completed", states.last().reason)
        assertEquals(4, states.last().committed)
        assertEquals(4, states.last().total)
    }

    @Test
    fun stopsCleanlyOnUserStopLeavingCommittedText() {
        val scheduler = FakeScheduler()
        val committed = mutableListOf<String>()
        val states = mutableListOf<ClipboardTypewriter.State>()
        val tw = ClipboardTypewriter(
            schedule = scheduler::schedule,
            currentGeneration = { 1L },
            isViewShown = { true },
            onPrepare = {},
            commitGrapheme = { g -> committed.add(g); true },
            onStateChanged = { states.add(it) },
        )

        tw.start("一二三四五", 1L)
        scheduler.runNext()
        scheduler.runNext()
        tw.stop("user_stop")
        scheduler.runAll()

        assertFalse(tw.isActive)
        assertEquals(listOf("一", "二"), committed)
        assertEquals("user_stop", states.last().reason)
    }

    @Test
    fun stopsImmediatelyWhenEditorGenerationChanges() {
        val scheduler = FakeScheduler()
        var generation = 5L
        val committed = mutableListOf<String>()
        val states = mutableListOf<ClipboardTypewriter.State>()
        val tw = ClipboardTypewriter(
            schedule = scheduler::schedule,
            currentGeneration = { generation },
            isViewShown = { true },
            onPrepare = {},
            commitGrapheme = { g -> committed.add(g); true },
            onStateChanged = { states.add(it) },
        )

        tw.start("ABCDE", 5L)
        scheduler.runNext()
        assertEquals(listOf("A"), committed)

        generation = 6L
        scheduler.runAll()

        assertFalse(tw.isActive)
        assertEquals(listOf("A"), committed)
        assertEquals("editor_changed", states.last().reason)
    }

    @Test
    fun stopsImmediatelyWhenKeyboardViewHides() {
        val scheduler = FakeScheduler()
        var shown = true
        val committed = mutableListOf<String>()
        val states = mutableListOf<ClipboardTypewriter.State>()
        val tw = ClipboardTypewriter(
            schedule = scheduler::schedule,
            currentGeneration = { 2L },
            isViewShown = { shown },
            onPrepare = {},
            commitGrapheme = { g -> committed.add(g); true },
            onStateChanged = { states.add(it) },
        )

        tw.start("测试文本", 2L)
        scheduler.runNext()
        shown = false
        scheduler.runAll()

        assertFalse(tw.isActive)
        assertEquals(listOf("测"), committed)
        assertEquals("view_hidden", states.last().reason)
    }

    @Test
    fun ignoresOwnSelectionAdvancesButStopsOnManualCursorMove() {
        val scheduler = FakeScheduler()
        var cursor = 0
        val committed = mutableListOf<String>()
        val states = mutableListOf<ClipboardTypewriter.State>()
        lateinit var tw: ClipboardTypewriter
        tw = ClipboardTypewriter(
            schedule = scheduler::schedule,
            currentGeneration = { 3L },
            isViewShown = { true },
            onPrepare = {},
            commitGrapheme = { g ->
                committed.add(g)
                val old = cursor
                cursor += g.length
                tw.onSelectionChanged(old, old, cursor, cursor)
                true
            },
            onStateChanged = { states.add(it) },
        )

        tw.start("👍🏽后面还有字", 3L)
        scheduler.runNext() // 👍🏽 (UTF-16 len 4)
        scheduler.runNext() // 后 (len 1)
        assertTrue(tw.isActive)
        assertEquals(listOf("👍🏽", "后"), committed)

        // Manual cursor jump backwards cancels remaining typing
        tw.onSelectionChanged(cursor, cursor, 0, 0)
        scheduler.runAll()

        assertFalse(tw.isActive)
        assertEquals(listOf("👍🏽", "后"), committed)
        assertEquals("selection_changed", states.last().reason)
    }
}
