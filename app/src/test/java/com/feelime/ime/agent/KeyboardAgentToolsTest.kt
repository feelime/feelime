package com.feelime.ime.agent

import java.io.File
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

    private fun knowledge() = KeyboardAgentKnowledge { path ->
        File("src/main/assets/agent-skills", path).readText()
    }

    @Test
    fun skillsExposeRealBuiltinFactsWithoutChangingTheDraft() {
        val base = draft()
        val catalog = KeyboardAgentTools.execute(base, "list_skills", "{}", knowledge())
        assertEquals(3, JSONObject(catalog.result).getJSONArray("skills").length())
        val result = KeyboardAgentTools.execute(base, "read_skill",
            """{"name":"keyboard-design","path":"references/builtin-qwerty.json"}""", knowledge())
        val facts = JSONObject(JSONObject(result.result).getString("content"))
        assertEquals("1234567890", facts.getJSONArray("englishAltsByPosition").getJSONArray(0)
            .let { values -> (0 until values.length()).joinToString("") { values.getString(it) } })
        assertEquals("-", facts.getJSONObject("englishAltsByLetter").getString("a"))
        assertEquals(base, result.draft)
        assertEquals(0, result.applied)
        val template = JSONObject(KeyboardAgentTools.execute(base, "get_template",
            """{"kind":"pinyin14"}""").result)
        assertEquals("pinyin", template.getString("inputMode"))
        assertTrue(template.getJSONObject("layout").getJSONArray("rows").length() > 0)
    }

    @Test
    fun skillResourcesAreLimitedToThePublishedManifest() {
        val error = assertThrows(AgentException::class.java) {
            knowledge().read("keyboard-design", "../../provider.key")
        }
        assertEquals("SKILL_RESOURCE_NOT_FOUND", error.code)
        assertThrows(AgentException::class.java) { knowledge().read("missing") }
    }

    @Test
    fun alphabetExampleIsInstallableAndBindsItsDisplayedAlts() {
        val example = JSONObject(knowledge().read("keyboard-design", "references/alphabet-direct.json").getString("content"))
        val rows = com.feelime.ime.engine.DirectKeyboardLayout.validate(example)
        val letters = ArrayList<JSONObject>()
        for (r in 0 until rows.length()) {
            val keys = rows.getJSONObject(r).getJSONArray("keys")
            for (k in 0 until keys.length()) {
                val key = keys.getJSONObject(k)
                if (key.getString("id").matches(Regex("k_[a-z]"))) letters.add(key)
            }
        }
        assertEquals("abcdefghijklmnopqrstuvwxyz", letters.joinToString("") { it.getJSONObject("tap").getString("text") })
        assertEquals("1234567890", letters.take(10).joinToString("") { it.getString("altText") })
        letters.forEach { assertEquals(it.getString("altText"), it.getJSONObject("up").getString("text")) }
    }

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
