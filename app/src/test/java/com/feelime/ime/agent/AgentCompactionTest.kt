package com.feelime.ime.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCompactionTest {

    private fun messages(count: Int, size: Int = 40): List<AgentMessage> =
        (0 until count).map {
            AgentMessage(if (it % 2 == 0) "user" else "assistant", "m$it-" + "x".repeat(size))
        }

    @Test
    fun underBudgetKeepsEverything() {
        val result = AgentCompaction.compact("", messages(3), maxChars = 1000)
        assertEquals(3, result.messages.size)
        assertEquals("", result.summary)
        assertEquals(0, result.compacted)
    }

    @Test
    fun overBudgetMovesOldestIntoSummaryAndKeepsRecentTurns() {
        val original = messages(20)
        val result = AgentCompaction.compact("", original, maxChars = 600, keepRecent = 6)
        assertTrue(result.compacted > 0)
        assertEquals(6, result.messages.size)
        assertTrue(result.summary.contains("m0-"))
        assertTrue(!result.summary.contains("m19-"))
        // 落盘摘要允许暂时大于本轮预算；buildMessages 会按预算再截断。
        assertTrue(result.messages.last().text.startsWith("m19-"))
    }

    @Test
    fun summaryIsBoundedAndExtendsExistingSummary() {
        val existing = "较早的要求：做一个谢谢键。"
        val result = AgentCompaction.compact(existing, messages(30, 80), maxChars = 200)
        assertTrue(result.summary.startsWith("较早的要求"))
        assertTrue(result.summary.length <= AgentSession.MAX_SUMMARY_CHARS)
    }
}
