package com.feelime.ime.agent

import com.feelime.ime.engine.StrictJson
import org.json.JSONArray
import org.json.JSONObject

/**
 * Agent 可调用的确定性工具：读取布局、整份替换、按 op 修改。
 *
 * 工具只改「候选草稿」，不落盘；最终 rev/undo 由一轮会话结束时统一
 * 结算，保证一次用户要求只占一级撤销。所有布局都走安装器同款校验，
 * 工具参数额外拒绝未知字段。
 */
object KeyboardAgentTools {
    data class Outcome(
        val draft: KeyboardDraft,
        val applied: Int,
        val result: String,
    )

    val SPEC: JSONArray = JSONArray()
        .put(
            JSONObject().put("type", "function").put(
                "function",
                JSONObject()
                    .put("name", "get_layout")
                    .put("description", "读取当前键盘布局（layout + rev）。")
                    .put(
                        "parameters",
                        JSONObject().put("type", "object")
                            .put("properties", JSONObject())
                            .put("additionalProperties", false),
                    ),
            ),
        )
        .put(
            JSONObject().put("type", "function").put(
                "function",
                JSONObject()
                    .put("name", "replace_layout")
                    .put("description", "整份替换键盘布局；layout 必须符合当前键盘类型（直出或拼音/双拼）的格式。")
                    .put(
                        "parameters",
                        JSONObject().put("type", "object")
                            .put(
                                "properties",
                                JSONObject().put(
                                    "layout",
                                    JSONObject().put("type", "object")
                                        .put("description", "完整布局对象"),
                                ),
                            )
                            .put("required", JSONArray().put("layout"))
                            .put("additionalProperties", false),
                    ),
            ),
        )
        .put(
            JSONObject().put("type", "function").put(
                "function",
                JSONObject()
                    .put("name", "apply_ops")
                    .put("description", "按 op 修改布局：直出用 replaceRows/replaceKey/setBinding/setKeyOptions；引擎用 replaceRows/setAlts/setKeyOptions。样式和手势见 direct-keyboard skill。")
                    .put(
                        "parameters",
                        JSONObject().put("type", "object")
                            .put(
                                "properties",
                                JSONObject().put(
                                    "ops",
                                    JSONObject().put("type", "array")
                                        .put(
                                            "items",
                                            JSONObject().put("type", "object"),
                                        )
                                        .put("maxItems", 32),
                                ),
                            )
                            .put("required", JSONArray().put("ops"))
                            .put("additionalProperties", false),
                    ),
            ),
        )

    init {
        fun tool(name: String, description: String, properties: JSONObject = JSONObject(), required: JSONArray = JSONArray()) =
            JSONObject().put("type", "function").put("function", JSONObject()
                .put("name", name).put("description", description)
                .put("parameters", JSONObject().put("type", "object").put("properties", properties)
                    .put("required", required).put("additionalProperties", false)))
        SPEC.put(tool("list_skills", "列出可用知识 skills 及资源文件；只读，不修改草稿。"))
        SPEC.put(tool("read_skill", "读取 skill 的 SKILL.md 或其 references；路径相对该 skill，只读。",
            JSONObject().put("name", JSONObject().put("type", "string").put("description", "skill 名称"))
                .put("path", JSONObject().put("type", "string").put("description", "默认 SKILL.md；其他路径见目录，例如 references/builtin-qwerty.json")),
            JSONArray().put("name")))
        SPEC.put(tool("get_template", "读取真实起始模板及输入模式，不替换当前草稿；标准内置角标另读 keyboard-design 的 builtin-qwerty.json。",
            JSONObject().put("kind", JSONObject().put("type", "string").put("enum", JSONArray(KeyboardTemplates.kinds.toList()))),
            JSONArray().put("kind")))
    }

    fun execute(draft: KeyboardDraft, name: String, arguments: String, knowledge: KeyboardAgentKnowledge? = null): Outcome {
        val args = parseArguments(arguments)
        fun knowledge() = knowledge ?: throw AgentException("KNOWLEDGE_UNAVAILABLE", "skill assets are unavailable")
        return when (name) {
            "list_skills" -> {
                requireFields(args, emptySet())
                Outcome(draft, 0, JSONObject().put("ok", true).put("skills", knowledge().catalog()).toString())
            }
            "read_skill" -> {
                requireFields(args, setOf("name", "path"))
                val skill = args.opt("name") as? String
                    ?: throw AgentException("TOOL_BAD_ARGS", "name must be a string")
                val path = if (args.has("path")) args.opt("path") as? String
                    ?: throw AgentException("TOOL_BAD_ARGS", "path must be a string") else "SKILL.md"
                Outcome(draft, 0, knowledge().read(skill, path).toString())
            }
            "get_template" -> {
                requireFields(args, setOf("kind"))
                val kind = args.optString("kind")
                if (kind !in KeyboardTemplates.kinds) throw AgentException("BAD_TEMPLATE", "unknown template")
                Outcome(draft, 0, JSONObject().put("ok", true).put("kind", kind)
                    .put("inputMode", KeyboardTemplates.inputMode(kind))
                    .put("layout", KeyboardTemplates.layout(kind)).toString())
            }
            "get_layout" -> {
                requireFields(args, emptySet())
                Outcome(
                    draft,
                    0,
                    JSONObject()
                        .put("ok", true)
                        .put("rev", draft.rev)
                        .put("inputMode", draft.inputMode)
                        .put("sourceKind", draft.sourceKind)
                        .put("layout", draft.layout)
                        .toString(),
                )
            }
            "replace_layout" -> {
                requireFields(args, setOf("layout"))
                val layout = args.opt("layout") as? JSONObject
                    ?: throw AgentException("TOOL_BAD_ARGS", "layout must be an object")
                val normalized = try {
                    draft.validateLayout(layout)
                } catch (error: com.feelime.ime.engine.AddonException) {
                    throw AgentException(
                        "LAYOUT_INVALID", error.message ?: "layout is invalid",
                    )
                }
                Outcome(
                    draft.copy(layout = normalized),
                    1,
                    JSONObject().put("ok", true).put("applied", 1).toString(),
                )
            }
            "apply_ops" -> {
                requireFields(args, setOf("ops"))
                val ops = args.opt("ops") as? JSONArray
                    ?: throw AgentException("TOOL_BAD_ARGS", "ops must be an array")
                if (ops.length() > 32) {
                    throw AgentException("TOOL_BAD_ARGS", "too many ops")
                }
                val next = if (draft.isEngine) {
                    KeyboardAgent.applyEngineOps(draft, ops)
                } else {
                    KeyboardAgent.applyOps(draft, ops)
                }
                Outcome(
                    draft.copy(layout = next.layout),
                    ops.length(),
                    JSONObject()
                        .put("ok", true)
                        .put("applied", ops.length())
                        .toString(),
                )
            }
            else -> throw AgentException("TOOL_UNKNOWN", "unknown tool")
        }
    }

    private fun parseArguments(raw: String): JSONObject {
        val text = raw.trim()
        if (text.isEmpty()) return JSONObject()
        return try {
            StrictJson.parseObject(text)
        } catch (error: Throwable) {
            throw AgentException("TOOL_BAD_ARGS", "tool arguments must be a JSON object")
        }
    }

    private fun requireFields(args: JSONObject, allowed: Set<String>) {
        val keys = args.keys()
        while (keys.hasNext()) {
            val field = keys.next()
            if (field !in allowed) {
                throw AgentException("TOOL_BAD_ARGS", "unknown tool argument $field")
            }
        }
    }
}
