package com.feelime.ime.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Test

class KeyboardAgentOpsTest {

    private fun draft(): KeyboardDraft = KeyboardDraft(
        draftId = "draft-test",
        rev = 7,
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
                    JSONArray()
                        .put(
                            JSONObject().put("id", "thanks").put("label", "谢谢")
                                .put("tap", JSONObject().put("type", "text").put("text", "谢谢"))
                                .put("down", JSONObject().put("type", "text").put("text", "谢")),
                        )
                        .put(
                            JSONObject().put("id", "ok").put("label", "好的")
                                .put("tap", JSONObject().put("type", "text").put("text", "好的")),
                        ),
                ),
            ),
        ),
        undo = null,
    )

    private fun engineDraft(): KeyboardDraft = KeyboardDraft(
        draftId = "draft-engine",
        rev = 3,
        nameZh = "全拼",
        nameEn = "Pinyin",
        shortZh = "拼",
        shortEn = "PY",
        versionCode = 1,
        inputMode = "pinyin",
        layout = JSONObject().put("formatVersion", 1).put(
            "rows",
            JSONArray()
                .put(JSONObject().put("keys", JSONArray("qwertyuiop".map { it.toString() })))
                .put(
                    JSONObject().put("keys", JSONArray("asdfghjkl".map { it.toString() }))
                        .put("indent", true),
                )
                .put(
                    JSONObject().put("keys", JSONArray("zxcvbnm".map { it.toString() }))
                        .put("shift", true).put("backspace", true),
                ),
        ).put("alts", JSONObject().put("q", "0")),
        undo = null,
    )

    @Test
    fun engineSetAltsKeepsRowsAndBumpsOneRevision() {
        val next = KeyboardAgent.applyEngineOps(
            engineDraft(),
            JSONArray().put(
                JSONObject().put("op", "setAlts")
                    .put("value", JSONObject().put("q", "1").put("a", "5")),
            ),
        )
        assertEquals(4, next.rev)
        assertEquals("1", next.layout.getJSONObject("alts").getString("q"))
        assertEquals(3, next.layout.getJSONArray("rows").length())
        assertNotNull(next.undo)
        assertEquals("0", next.undo!!.getJSONObject("alts").getString("q"))
    }

    private fun groupedEngineDraft(): KeyboardDraft {
        val groups = listOf(
            "qw", "er", "ty", "ui", "op",
            "as", "df", "gh", "jk", "l",
            "zx", "cv", "bn", "m",
        )
        val rows = JSONArray()
            .put(JSONObject().put("keys", JSONArray(groups.take(5))))
            .put(JSONObject().put("keys", JSONArray(groups.subList(5, 10)))
                .put("indent", true))
            .put(JSONObject().put("keys", JSONArray(groups.drop(10)))
                .put("shift", true).put("backspace", true))
        return KeyboardDraft(
            draftId = "draft-grouped",
            rev = 1,
            nameZh = "14 键全拼",
            nameEn = "14-key Pinyin",
            shortZh = "14拼",
            shortEn = "14P",
            versionCode = 1,
            inputMode = "pinyin",
            engineBase = KeyboardTemplates.ENGINE_BASE_PINYIN14,
            engineGroups = groups,
            layout = JSONObject().put("formatVersion", 1).put("rows", rows)
                .put("alts", JSONObject().put("q", "0")),
            undo = null,
        )
    }

    @Test
    fun engineOpsAllowChangingTheGrouping() {
        val split = JSONArray()
            .put(JSONObject().put("keys", JSONArray(listOf("q", "w", "er", "ty", "ui", "op"))))
            .put(JSONObject().put("keys", JSONArray(listOf("as", "df", "gh", "jk", "l"))))
            .put(JSONObject().put("keys", JSONArray(listOf("zx", "cv", "bn", "m"))))
        val updated = KeyboardAgent.applyEngineOps(
            groupedEngineDraft(),
            JSONArray().put(JSONObject().put("op", "replaceRows").put("value", split)),
        )
        assertEquals(2, updated.rev)
        assertEquals(
            26,
            com.feelime.ime.engine.EngineKeyboardLayout.groups(updated.layout)
                .sumOf { it.length },
        )
    }

    @Test
    fun engineReplaceRowsRejectsALetterGap() {
        val badRows = JSONArray()
            .put(JSONObject().put("keys", JSONArray("qwertyuiop".map { it.toString() })))
            .put(JSONObject().put("keys", JSONArray("asdfghjkl".map { it.toString() })))
        val error = assertThrows(AgentException::class.java) {
            KeyboardAgent.applyEngineOps(
                engineDraft(),
                JSONArray().put(
                    JSONObject().put("op", "replaceRows").put("value", badRows),
                ),
            )
        }
        assertEquals("LAYOUT_INVALID", error.code)
    }

    private fun key(draft: KeyboardDraft, id: String): JSONObject {
        val keys = draft.layout.getJSONArray("rows").getJSONObject(0).getJSONArray("keys")
        for (i in 0 until keys.length()) {
            val key = keys.getJSONObject(i)
            if (key.getString("id") == id) return key
        }
        throw AssertionError("missing key $id")
    }

    @Test
    fun setBindingRewritesOneGestureAndKeepsUndo() {
        val ops = JSONArray().put(
            JSONObject().put("op", "setBinding").put("keyId", "thanks")
                .put("gesture", "down")
                .put("value", JSONObject().put("type", "edit").put("name", "enter")),
        )
        val next = KeyboardAgent.applyOps(draft(), ops)
        assertEquals(8, next.rev)
        assertEquals("enter", key(next, "thanks").getJSONObject("down").getString("name"))
        assertEquals("谢谢", key(next, "thanks").getJSONObject("tap").getString("text"))
        assertNotNull(next.undo)
    }

    @Test
    fun setBindingNullRemovesOptionalGestureButNotTap() {
        val remove = JSONArray().put(
            JSONObject().put("op", "setBinding").put("keyId", "thanks")
                .put("gesture", "down").put("value", JSONObject.NULL),
        )
        val next = KeyboardAgent.applyOps(draft(), remove)
        assertEquals(false, key(next, "thanks").has("down"))

        val removeTap = JSONArray().put(
            JSONObject().put("op", "setBinding").put("keyId", "thanks")
                .put("gesture", "tap").put("value", JSONObject.NULL),
        )
        val error = assertThrows(AgentException::class.java) {
            KeyboardAgent.applyOps(draft(), removeTap)
        }
        assertEquals("OPS_INVALID", error.code)
    }

    @Test
    fun replaceKeyAndRowsAreValidated() {
        val replace = JSONArray().put(
            JSONObject().put("op", "replaceKey").put("keyId", "ok")
                .put(
                    "key",
                    JSONObject().put("id", "ok").put("label", "收到")
                        .put("tap", JSONObject().put("type", "text").put("text", "收到")),
                ),
        )
        val next = KeyboardAgent.applyOps(draft(), replace)
        assertEquals("收到", key(next, "ok").getString("label"))

        val rows = JSONArray().put(
            JSONObject().put("id", "r1").put(
                "keys",
                JSONArray().put(
                    JSONObject().put("id", "hi").put("label", "嗨")
                        .put("tap", JSONObject().put("type", "text").put("text", "嗨")),
                ),
            ),
        )
        val replaced = KeyboardAgent.applyOps(
            draft(), JSONArray().put(JSONObject().put("op", "replaceRows").put("value", rows)),
        )
        assertEquals("嗨", key(replaced, "hi").getString("label"))
    }

    @Test
    fun missingValueAndUnknownFieldsAreRejected() {
        val missing = JSONArray().put(
            JSONObject().put("op", "setBinding").put("keyId", "thanks").put("gesture", "up"),
        )
        val error = assertThrows(AgentException::class.java) {
            KeyboardAgent.applyOps(draft(), missing)
        }
        assertEquals("OPS_INVALID", error.code)

        val extra = JSONArray().put(
            JSONObject().put("op", "setBinding").put("keyId", "thanks").put("gesture", "up")
                .put("value", JSONObject().put("type", "none"))
                .put("script", "x"),
        )
        val unknown = assertThrows(AgentException::class.java) {
            KeyboardAgent.applyOps(draft(), extra)
        }
        assertEquals("OPS_INVALID", unknown.code)
    }

    @Test
    fun emptyOpsNeitherBumpRevisionNorConsumeUndo() {
        val base = draft()
        val next = KeyboardAgent.applyOps(base, JSONArray())
        assertEquals(base.rev, next.rev)
        assertEquals(base.undo, next.undo)
    }

    @Test
    fun unknownKeyAndInvalidFinalLayoutAreRejected() {
        val unknown = JSONArray().put(
            JSONObject().put("op", "setBinding").put("keyId", "missing")
                .put("gesture", "up").put("value", JSONObject().put("type", "none")),
        )
        val error = assertThrows(AgentException::class.java) {
            KeyboardAgent.applyOps(draft(), unknown)
        }
        assertEquals("UNKNOWN_KEY", error.code)

        val badKey = JSONObject().put("id", "bad").put("label", "X")
            .put("tap", JSONObject().put("type", "script").put("text", "x"))
        val invalid = JSONArray().put(
            JSONObject().put("op", "replaceKey").put("keyId", "ok").put("key", badKey),
        )
        val layoutError = assertThrows(AgentException::class.java) {
            KeyboardAgent.applyOps(draft(), invalid)
        }
        assertEquals("LAYOUT_INVALID", layoutError.code)
    }
}
