package com.feelime.ime.agent

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardAgentLoopTest {

    private fun provider() = AgentProvider(
        baseUrl = "https://api.example.com/v1",
        model = "demo",
        contextSize = 8192,
        maxOutput = 1024,
        hasKey = true,
    )

    @Test
    fun localHttpProviderKeepsItsEndpointAndCredentialOrigin() {
        assertEquals("https://example.com:8443/v1",
            AgentProviderStore.normalizeBaseUrl("example.com:8443/v1"))
        val url = AgentProviderStore.normalizeBaseUrl(" http://localhost:18080/v1/ ")
        assertEquals("http://localhost:18080/v1", url)
        assertEquals("http://localhost:18080/v1/chat/completions", AgentProviderStore.endpoint(url))
        assertEquals("http://localhost:18080", AgentProviderStore.originOf(url))
        assertEquals("http://localhost:80", AgentProviderStore.originOf("http://localhost/v1"))
        assertEquals(AgentProviderStore.originOf("http://localhost/v1"),
            AgentProviderStore.originOf("http://localhost:80/v1"))
        assertEquals("https://localhost:443", AgentProviderStore.originOf("https://localhost/v1"))
    }

    @Test
    fun providerDefaultOutputCapReachesBothRequestProtocols() {
        val configured = provider().copy(contextSize = AgentProviderStore.DEFAULT_CONTEXT_SIZE,
            maxOutput = AgentProviderStore.DEFAULT_MAX_OUTPUT)
        assertEquals(262144, configured.contextSize)
        assertEquals(128000, KeyboardAgent.buildRequestBody(configured, JSONArray(), false).getInt("max_tokens"))
        assertEquals(128000, KeyboardAgent.buildAnthropicRequestBody(configured, JSONArray(), false).getInt("max_tokens"))
    }

    private fun draft(): KeyboardDraft = KeyboardDraft(
        draftId = "draft-loop",
        rev = 3,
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

    private fun toolCall(id: String, name: String, arguments: String): JSONObject =
        JSONObject().put("role", "assistant").put("content", JSONObject.NULL).put(
            "tool_calls",
            JSONArray().put(
                JSONObject().put("id", id).put("type", "function").put(
                    "function",
                    JSONObject().put("name", name).put("arguments", arguments),
                ),
            ),
        )

    private fun textMessage(text: String): JSONObject =
        JSONObject().put("role", "assistant").put("content", text)

    @Test
    fun skillLookupAndTemplateReadsReachTheModelWithExplicitDraftType() {
        val knowledge = KeyboardAgentKnowledge { File("src/main/assets/agent-skills", it).readText() }
        var step = 0
        val seen = ArrayList<JSONArray>()
        val turn = KeyboardAgent.runTurn(provider(), "test-key", draft(), "按 ABCD 排列", AgentSession.empty(draft().draftId), null,
            knowledge = knowledge, doublePinyinScheme = "flypy", postOverride = { messages ->
                seen.add(JSONArray(messages.toString()))
                when (step++) {
                    0 -> toolCall("k1", "read_skill", """{"name":"keyboard-design"}""")
                    1 -> toolCall("k2", "get_template", """{"kind":"qwerty"}""")
                    else -> textMessage("先读取了标准资料")
                }
            })
        val initial = seen[0]
        assertTrue(initial.getJSONObject(0).getString("content").contains("direct-keyboard"))
        val current = initial.getJSONObject(initial.length()-1).getString("content")
        assertTrue(current.contains("\"inputMode\":\"direct\""))
        assertTrue(current.contains("\"doublePinyinScheme\":\"flypy\""))
        assertTrue(seen[1].toString().contains("builtin-qwerty.json"))
        assertTrue(seen[2].toString().contains("k_q"))
        assertEquals(draft().rev, turn.draft.rev)
        assertEquals(0, turn.applied)
    }

    @Test
    fun toolsUnsupportedProvidersReceiveTheSameSkillReferences() {
        val knowledge = KeyboardAgentKnowledge { File("src/main/assets/agent-skills", it).readText() }
        var calls = 0
        KeyboardAgent.runTurn(provider().copy(contextSize = 262144, maxOutput = 128000), "test-key",
            draft(), "按 ABCD 排列", AgentSession.empty(draft().draftId), null, knowledge = knowledge,
            postOverride = { messages ->
                if (calls++ == 0) throw AgentException("HTTP_400", "tools unsupported")
                val system = messages.getJSONObject(0).getString("content")
                assertTrue(system.contains("englishAltsByPosition"))
                assertTrue(system.contains("formatVersion 2"))
                textMessage("参考已收到")
            })
        assertEquals(2, calls)
    }

    @Test
    fun toolLoopAppliesOpsAndFoldsOneRevision() {
        val ops = """[{"op":"setBinding","keyId":"thanks","gesture":"up","value":{"type":"text","text":"谢啦"}}]"""
        val replies = ArrayDeque<JSONObject>()
        replies.add(toolCall("c1", "apply_ops", """{"ops":$ops}"""))
        replies.add(textMessage("已把上滑改成谢啦"))
        val seen = ArrayList<JSONArray>()
        val turn = KeyboardAgent.runTurn(
            provider(), "sk-test", draft(), "把谢谢的上滑改成谢啦",
            AgentSession.empty(draft().draftId), null,
            postOverride = { messages ->
                seen.add(JSONArray(messages.toString()))
                replies.removeFirst()
            },
        )
        assertEquals("已把上滑改成谢啦", turn.reply)
        assertEquals(1, turn.applied)
        assertEquals(4, turn.draft.rev)
        assertNotNull(turn.draft.undo)
        val key = turn.draft.layout.getJSONArray("rows").getJSONObject(0)
            .getJSONArray("keys").getJSONObject(0)
        assertEquals("谢啦", key.getJSONObject("up").getString("text"))
        assertEquals(2, seen.size)
        val toolMsg = seen[1].getJSONObject(seen[1].length() - 1)
        assertEquals("tool", toolMsg.getString("role"))
        assertEquals("c1", toolMsg.getString("tool_call_id"))
        assertTrue(JSONObject(toolMsg.getString("content")).getBoolean("ok"))
    }

    @Test
    fun unknownToolErrorGoesBackToModelWithoutChangingDraft() {
        val replies = ArrayDeque<JSONObject>()
        replies.add(toolCall("c1", "run_shell", "{}"))
        replies.add(textMessage("这个我做不到"))
        val seen = ArrayList<JSONArray>()
        val turn = KeyboardAgent.runTurn(
            provider(), "sk-test", draft(), "随便",
            AgentSession.empty(draft().draftId), null,
            postOverride = { messages ->
                seen.add(JSONArray(messages.toString()))
                replies.removeFirst()
            },
        )
        assertEquals(0, turn.applied)
        assertEquals(3, turn.draft.rev)
        assertEquals("这个我做不到", turn.reply)
        val toolMsg = seen[1].getJSONObject(seen[1].length() - 1)
        assertTrue(JSONObject(toolMsg.getString("content")).has("error"))
    }

    @Test
    fun unfinishedWriteCannotCommitEvenAfterAnUnrelatedWriteSucceeds() {
        val base = draft()
        val initialSource = base.layout.toString()
        val invalid = toolCall("bad", "apply_ops", """{"ops":[{"op":"setBinding","keyId":"thanks","gesture":"up","value":{"type":"text","text":12}}]}""")
        val unrelated = toolCall("other", "apply_ops", """{"ops":[{"op":"setBinding","keyId":"thanks","gesture":"down","value":{"type":"text","text":"谢啦"}}]}""")
        for (writes in listOf(listOf(invalid), listOf(invalid, unrelated))) {
            val replies = ArrayDeque(writes + listOf(textMessage("已完成"), textMessage("再次确认已完成")))
            val error = org.junit.Assert.assertThrows(AgentException::class.java) {
                KeyboardAgent.runTurn(provider(), "test-key", base, "改上下滑", AgentSession.empty(base.draftId), null,
                    postOverride = { replies.removeFirst() })
            }
            assertEquals("LAYOUT_UNFINISHED", error.code)
            assertEquals(initialSource, base.layout.toString())
            assertTrue(replies.isEmpty())
        }
    }

    @Test
    fun correctingFailedWriteAfterPromptCommitsExactlyOneRevision() {
        val base = draft()
        val args = """{"ops":[{"op":"setBinding","keyId":"thanks","gesture":"up","value":{"type":"text","text":"谢啦"}}]}"""
        val replies = ArrayDeque(listOf(
            toolCall("bad", "apply_ops", args.replace("\"谢啦\"", "12")),
            textMessage("已完成"),
            toolCall("fixed", "apply_ops", args),
            textMessage("已把上滑改成谢啦"),
        ))
        val turn = KeyboardAgent.runTurn(provider(), "test-key", base, "改上滑", AgentSession.empty(base.draftId), null,
            postOverride = { replies.removeFirst() })
        assertEquals(base.rev + 1, turn.draft.rev)
        assertEquals(base.layout.toString(), turn.draft.undo.toString())
        assertEquals(1, turn.applied)
        assertTrue(turn.draft.layout.toString().contains("谢啦"))
    }

    @Test
    fun exhaustedToolBudgetFinishesValidatedChangesButDoesNotClaimAnEmptyEdit() {
        val base = draft()
        val args = """{"ops":[{"op":"setBinding","keyId":"thanks","gesture":"up","value":{"type":"text","text":"谢啦"}}]}"""
        for (madeChange in listOf(true, false)) {
            var responses = 0
            val waitingWithTools = mutableListOf<Boolean>()
            val result = runCatching {
                KeyboardAgent.runTurn(provider(), "test-key", base, "改上滑", AgentSession.empty(base.draftId), null,
                    onProgress = { if (it.optString("phase") == "waiting") waitingWithTools.add(it.getBoolean("tools")) },
                    postOverride = { messages ->
                        when (val index = responses++) {
                            9 -> if (madeChange) toolCall("write", "apply_ops", args) else toolCall("read9", "get_layout", "{}")
                            10 -> {
                                assertTrue(messages.getJSONObject(messages.length() - 1).getString("content").contains("工具次数已用完"))
                                textMessage("已把上滑改成谢啦")
                            }
                            else -> toolCall("read$index", "get_layout", "{}")
                        }
                    })
            }
            if (madeChange) {
                val turn = result.getOrThrow()
                assertEquals(base.rev + 1, turn.draft.rev)
                assertEquals(11, responses)
                assertEquals(false, waitingWithTools.last())
            } else {
                assertEquals("TOOL_LOOP", (result.exceptionOrNull() as AgentException).code)
                assertEquals(10, responses)
                assertTrue(waitingWithTools.all { it })
            }
        }
    }

    @Test
    fun providerTruncationCannotCommitEarlierWritesInEitherProtocol() {
        val base = draft()
        val original = base.layout.toString()
        val write = toolCall("write", "apply_ops", """{"ops":[{"op":"setBinding","keyId":"thanks","gesture":"up","value":{"type":"text","text":"谢啦"}}]}""")
        val truncatedReplies = listOf(
            { KeyboardAgent.parseOpenAiMessage(JSONObject("""{"choices":[{"finish_reason":"length","message":{"content":"已修改"}}]}""")) },
            { KeyboardAgent.parseAnthropicMessage(JSONObject("""{"stop_reason":"max_tokens","content":[{"type":"text","text":"已修改"}]}""")) },
        )
        for (truncated in truncatedReplies) {
            var calls = 0
            val error = org.junit.Assert.assertThrows(AgentException::class.java) {
                KeyboardAgent.runTurn(provider(), "test-key", base, "修改上下滑", AgentSession.empty(base.draftId), null,
                    postOverride = { if (calls++ == 0) write else truncated() })
            }
            assertEquals("OUTPUT_TRUNCATED", error.code)
            assertEquals(original, base.layout.toString())
        }
    }

    @Test
    fun toolsUnsupportedErrorRetriesOnceWithoutToolFields() {
        val calls = ArrayList<JSONArray>()
        val turn = KeyboardAgent.runTurn(
            provider(), "sk-test", draft(), "你好",
            AgentSession.empty(draft().draftId), null,
            postOverride = { messages ->
                calls.add(JSONArray(messages.toString()))
                if (calls.size == 1) throw AgentException("HTTP_400", "bad request")
                textMessage("收到")
            },
        )
        assertEquals("收到", turn.reply)
        assertEquals(2, calls.size)
        assertTrue(!KeyboardAgent.buildRequestBody(provider(), JSONArray(), false)
            .has("tools"))
    }

    @Test
    fun fencedProtocolJsonIsStillApplied() {
        val fenced = "```json\n" + """{"protocol":1,"baseRev":3,"reply":"已改","ops":[{"op":"setBinding","keyId":"thanks","gesture":"up","value":{"type":"text","text":"谢啦"}}]}""" + "\n```"
        val turn = KeyboardAgent.runTurn(
            provider(), "sk-test", draft(), "改上滑",
            AgentSession.empty(draft().draftId), null,
            postOverride = { textMessage(fenced) },
        )
        assertEquals("已改", turn.reply)
        assertEquals(1, turn.applied)
        assertEquals(4, turn.draft.rev)
    }

    @Test
    fun repairAfterToolResultsKeepsTheCurrentRequest() {
        val calls = ArrayList<JSONArray>()
        val turn = KeyboardAgent.runTurn(
            provider(), "sk-test", draft(), "保留这句话",
            AgentSession.empty(draft().draftId), null,
            postOverride = { messages ->
                calls.add(JSONArray(messages.toString()))
                when (calls.size) {
                    1 -> {
                        val list = JSONArray()
                        for (i in 0 until 6) {
                            list.put(
                                JSONObject().put("id", "c$i").put("type", "function").put(
                                    "function",
                                    JSONObject().put("name", "get_layout")
                                        .put("arguments", "{}"),
                                ),
                            )
                        }
                        JSONObject().put("role", "assistant")
                            .put("content", JSONObject.NULL).put("tool_calls", list)
                    }
                    2 -> textMessage("{\"protocol\":1,\"ops\":[}")
                    else -> textMessage("好的")
                }
            },
        )
        assertEquals("好的", turn.reply)
        assertEquals(3, calls.size)
        assertTrue(calls[2].toString().contains("保留这句话"))
    }

    @Test
    fun replacingWithTheSameNormalizedLayoutKeepsRevisionAndUndo() {
        val base = draft()
        val normalized = com.feelime.ime.engine.DirectKeyboardLayout.validate(base.layout)
        val args = JSONObject().put(
            "layout",
            JSONObject().put("formatVersion", 2).put("rows", normalized),
        ).toString()
        val replies = ArrayDeque<JSONObject>()
        replies.add(toolCall("c1", "replace_layout", args))
        replies.add(textMessage("没变化"))
        val turn = KeyboardAgent.runTurn(
            provider(), "sk-test", base, "和现在一样",
            AgentSession.empty(base.draftId), null,
            postOverride = { replies.removeFirst() },
        )
        assertEquals(3, turn.draft.rev)
        assertEquals(0, turn.applied)
        assertEquals(null, turn.draft.undo)
    }

    @Test
    fun requestCarriesToolDefinitionsAndAllowedChoice() {
        val body = KeyboardAgent.buildRequestBody(provider(), JSONArray())
        assertEquals("auto", body.getString("tool_choice"))
        val tools = body.getJSONArray("tools")
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getJSONObject("function").getString("name") }.toSet()
        assertEquals(setOf("get_layout", "replace_layout", "apply_ops", "list_skills", "read_skill", "get_template"), names)
    }

    @Test
    fun anthropicRequestFlattensSystemToolsAndToolResults() {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "SYS"))
            .put(JSONObject().put("role", "user").put("content", "hi"))
            .put(
                JSONObject().put("role", "assistant").put("content", JSONObject.NULL)
                    .put(
                        "tool_calls",
                        JSONArray().put(
                            JSONObject().put("id", "c1").put("type", "function")
                                .put(
                                    "function",
                                    JSONObject().put("name", "get_layout")
                                        .put("arguments", "{\"x\":1}"),
                                ),
                        ),
                    ),
            )
            .put(
                JSONObject().put("role", "tool").put("tool_call_id", "c1")
                    .put("content", "ok"),
            )
            .put(JSONObject().put("role", "user").put("content", "next"))
        val body = KeyboardAgent.buildAnthropicRequestBody(
            provider().copy(protocol = AgentProviderStore.PROTOCOL_ANTHROPIC),
            messages,
        )
        assertEquals("SYS", body.getString("system"))
        assertEquals("auto", body.getJSONObject("tool_choice").getString("type"))
        assertEquals("get_layout", body.getJSONArray("tools")
            .getJSONObject(0).getString("name"))
        assertNotNull(body.getJSONArray("tools")
            .getJSONObject(0).getJSONObject("input_schema"))
        val out = body.getJSONArray("messages")
        // tool_result 与随后的 user 文本合并成一条 user，保持角色交替。
        assertEquals(3, out.length())
        assertEquals("user", out.getJSONObject(0).getString("role"))
        val assistant = out.getJSONObject(1).getJSONArray("content")
        assertEquals("tool_use", assistant.getJSONObject(0).getString("type"))
        assertEquals("c1", assistant.getJSONObject(0).getString("id"))
        val tail = out.getJSONObject(2).getJSONArray("content")
        assertEquals("tool_result", tail.getJSONObject(0).getString("type"))
        assertEquals("c1", tail.getJSONObject(0).getString("tool_use_id"))
        assertEquals("next", tail.getJSONObject(1).getString("text"))
    }

    @Test
    fun anthropicMessageNormalizesTextAndToolUse() {
        val payload = JSONObject().put(
            "content",
            JSONArray()
                .put(JSONObject().put("type", "text").put("text", "改好了"))
                .put(
                    JSONObject().put("type", "tool_use").put("id", "t1")
                        .put("name", "replace_layout")
                        .put("input", JSONObject().put("rows", JSONArray())),
                ),
        )
        val message = KeyboardAgent.parseAnthropicMessage(payload)
        assertEquals("改好了", message.getString("content"))
        val call = message.getJSONArray("tool_calls").getJSONObject(0)
        assertEquals("t1", call.getString("id"))
        assertEquals("replace_layout", call.getJSONObject("function").getString("name"))
        assertEquals(
            "{\"rows\":[]}",
            call.getJSONObject("function").getString("arguments"),
        )
    }
}
