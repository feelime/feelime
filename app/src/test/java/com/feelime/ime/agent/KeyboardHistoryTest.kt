package com.feelime.ime.agent

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 直接读写正式存储代码，覆盖历史分支、摘要和中断；不预设桥返回值。 */
class KeyboardHistoryTest {
    @get:Rule val temp = TemporaryFolder()
    private val id = "history-test"

    private fun draft(rev: Int) = KeyboardDraft(
        id, rev, "键盘 $rev", "Keyboard $rev", "键", "K", 1,
        KeyboardTemplates.layout(KeyboardTemplates.BLANK), null,
    )

    private fun session(vararg turns: Int, summary: String = "") = AgentSession.empty(id).copy(
        sessionId = "session-test", summary = summary, compacted = if (summary.isEmpty()) 0 else 6,
        messages = turns.flatMap { rev -> listOf(
            AgentMessage("user", "修改 $rev", rev = rev - 1),
            AgentMessage("assistant", "完成 $rev", rev = rev),
        ) },
        totals = AgentTotals(input = turns.size * 100L, turns = turns.size),
    )

    private fun save(dir: File, rev: Int, session: AgentSession) {
        KeyboardDraftStore.writeIn(dir, draft(rev))
        KeyboardAgentSessionStore.writeIn(dir, session)
    }

    @Test fun canReturnToBothBranchesWithTheirOriginalConversation() {
        val dir = temp.newFolder()
        save(dir, 1, session())
        save(dir, 2, session(2))
        save(dir, 3, session(2, 3))
        val a = KeyboardDraftStore.restoreIn(dir, 3, 2)!!
        assertEquals(4, a.draft.rev)
        assertEquals("修改 3", a.removedUserText)
        assertEquals(session(2).toJson().toString(), a.session.toJson().toString())
        val b = KeyboardDraftStore.restoreIn(dir, 4, 3)!!
        assertEquals("键盘 3", b.draft.nameZh)
        assertEquals(listOf("修改 2", "完成 2", "修改 3", "完成 3"), b.session.messages.map { it.text })
        assertEquals(2, KeyboardAgentSessionStore.loadIn(dir, id).totals.turns)
    }

    @Test fun restoreReplacesCompactedSummaryAndTotalsAsWellAsMessages() {
        val dir = temp.newFolder()
        val old = session(2, summary = "只保留最早要求")
        save(dir, 2, old)
        save(dir, 3, session(3, summary = "后续要求：删除所有按键"))
        val restored = KeyboardDraftStore.restoreIn(dir, 3, 2)!!
        val loaded = KeyboardAgentSessionStore.loadIn(dir, id)
        assertEquals(old.toJson().toString(), loaded.toJson().toString())
        assertFalse(loaded.summary.contains("删除所有按键"))
        assertEquals(restored.session, loaded)
    }

    @Test fun sessionRestoreResumesAfterDraftWasCommittedBeforeProcessExit() {
        val dir = temp.newFolder()
        save(dir, 3, session(2, 3))
        val expected = session(2)
        File(dir, "pending-restore.json").writeText(JSONObject()
            .put("draftId", id).put("baseRev", 3).put("rev", 4)
            .put("session", expected.toJson()).toString())
        // 模拟草稿 rename 已完成、会话还没写时退出。
        KeyboardDraftStore.writeIn(dir, draft(4), archivePrevious = false)
        assertEquals(expected, KeyboardAgentSessionStore.loadIn(dir, id))
        assertFalse(File(dir, "pending-restore.json").exists())
        assertEquals(expected, KeyboardAgentSessionStore.loadIn(dir, id))
    }

    @Test fun interruptedRestoreBeforeDraftCommitLeavesCurrentConversationIntact() {
        val dir = temp.newFolder()
        val current = session(2, 3)
        save(dir, 3, current)
        File(dir, "pending-restore.json").writeText(JSONObject()
            .put("draftId", id).put("baseRev", 3).put("rev", 4)
            .put("session", session(2).toJson()).toString())
        assertEquals(current, KeyboardAgentSessionStore.loadIn(dir, id))
        assertFalse(File(dir, "pending-restore.json").exists())
    }

    @Test fun legacyHistoryWithoutConversationCannotSilentlyChangeTheDraft() {
        val dir = temp.newFolder()
        save(dir, 3, session(2, 3))
        File(dir, "history").mkdirs()
        File(dir, "history/rev-2.json").writeText(draft(2).toJson().toString())
        val before = File(dir, "draft.json").readText()
        val error = assertThrows(AgentException::class.java) { KeyboardDraftStore.restoreIn(dir, 3, 2) }
        assertEquals("HISTORY_UNAVAILABLE", error.code)
        assertEquals(before, File(dir, "draft.json").readText())
        assertNull(KeyboardDraftStore.restoreIn(dir, 2, 1)) // 过期请求也不能覆盖。
    }

    @Test fun failedArchiveDoesNotOverwriteCurrentDraft() {
        val dir = temp.newFolder()
        save(dir, 2, session(2))
        File(dir, "history").writeText("blocked")
        val before = File(dir, "draft.json").readText()
        assertThrows(Exception::class.java) { KeyboardDraftStore.writeIn(dir, draft(3)) }
        assertEquals(before, File(dir, "draft.json").readText())
    }

    @Test fun pendingTurnsMatchEngineLayoutsAndRejectStaleNoOpTurns() {
        for (kind in listOf(KeyboardTemplates.BLANK, KeyboardTemplates.PINYIN14, KeyboardTemplates.DP14, KeyboardTemplates.T9)) {
            val candidate = draft(3).copy(layout = KeyboardTemplates.layout(kind), inputMode = KeyboardTemplates.inputMode(kind))
            assertTrue(kind, AgentTurnJournal.matchesCommittedDraft(candidate, candidate))
            assertFalse(kind, AgentTurnJournal.matchesCommittedDraft(candidate.copy(rev = 4), candidate))
        }
    }

    @Test fun retryUsesPersistedRequestIdentityRatherThanMatchingText() {
        val dir = temp.newFolder()
        val failed = session().copy(messages = listOf(AgentMessage(
            "user", "同一句话", rev = 2, requestId = "request-a", failureCode = "NETWORK",
        )))
        save(dir, 2, failed)
        assertEquals("NETWORK", KeyboardAgentSessionStore.loadIn(dir, id).messages.last().failureCode)
        assertThrows(AgentException::class.java) {
            KeyboardAgentSessionStore.dropTrailingUserIn(dir, id, "同一句话", "request-b")
        }
        assertEquals(failed, KeyboardAgentSessionStore.loadIn(dir, id))
        assertTrue(KeyboardAgentSessionStore.dropTrailingUserIn(dir, id, "同一句话", "request-a").messages.isEmpty())
    }
}
