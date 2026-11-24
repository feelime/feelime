package com.feelime.ime.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardAgentToolsTest {

    private fun draft(): KeyboardDraft = KeyboardDraft(
        draftId = "draft-tool",
        rev = 5,
        nameZh = "测试",
        nameEn = "Test",
        shortZh = "测",
        shortEn = "T",
        versionCode = 1,
        layout = JSONObject().put("formatVersion", 2).put(
            "rows",
            JSONArray().put(
                JSONObject().put("id", "r1").put(
                    "keys",
                    JSONArray().put(
                        JSONObject().put("id", "thanks").put("label", "谢谢")
                            .put("tap", JSONObject().put("type", "text").put("text", "谢谢")),
                    ),
                ),
            ),
        ),
        undo = null,
    )

    @Test
    fun getLayoutReturnsCurrentRevision() {
        val outcome = KeyboardAgentTools.execute(draft(), "get_layout", "{}")
        assertEquals(0, outcome.applied)
        val result = JSONObject(outcome.result)
        assertEquals(5, result.getInt("rev"))
        assertEquals("thanks", result.getJSONObject("layout").getJSONArray("rows")
            .getJSONObject(0).getJSONArray("keys").getJSONObject(0).getString("id"))
    }

    @Test
    fun applyOpsChangesOnlyTheWorkingLayout() {
        val ops = JSONArray().put(
            JSONObject().put("op", "setBinding").put("keyId", "thanks")
                .put("gesture", "up")
                .put("value", JSONObject().put("type", "text").put("text", "谢啦")),
        )
        val outcome = KeyboardAgentTools.execute(
            draft(),
            "apply_ops",
            JSONObject().put("ops", ops).toString(),
        )
        assertEquals(1, outcome.applied)
        assertEquals(5, outcome.draft.rev)
        val key = outcome.draft.layout.getJSONArray("rows").getJSONObject(0)
            .getJSONArray("keys").getJSONObject(0)
        assertEquals("谢啦", key.getJSONObject("up").getString("text"))
    }

    @Test
    fun replaceLayoutValidatesAndUnknownArgumentsAreRejected() {
        val layout = JSONObject().put("formatVersion", 2).put(
            "rows", JSONArray().put(
                JSONObject().put("id", "r1").put(
                    "keys", JSONArray().put(
                        JSONObject().put("id", "hi").put("label", "嗨")
                            .put("tap", JSONObject().put("type", "text").put("text", "嗨")),
                    ),
                ),
            ),
        )
        val outcome = KeyboardAgentTools.execute(
            draft(), "replace_layout", JSONObject().put("layout", layout).toString(),
        )
        assertEquals(1, outcome.applied)
        assertEquals("hi", outcome.draft.layout.getJSONArray("rows").getJSONObject(0)
            .getJSONArray("keys").getJSONObject(0).getString("id"))

        val error = assertThrows(AgentException::class.java) {
            KeyboardAgentTools.execute(draft(), "get_layout", """{"extra":1}""")
        }
        assertEquals("TOOL_BAD_ARGS", error.code)

        val invalid = assertThrows(AgentException::class.java) {
            KeyboardAgentTools.execute(
                draft(), "replace_layout",
                """{"layout":{"formatVersion":2,"rows":[]}}""",
            )
        }
        assertEquals("LAYOUT_INVALID", invalid.code)
    }
}
