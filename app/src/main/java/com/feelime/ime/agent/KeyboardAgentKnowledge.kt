package com.feelime.ime.agent

import org.json.JSONArray
import org.json.JSONObject

/** APK 内的标准 skill 包。目录由生成器从 SKILL.md 汇总，运行时只读清单内资源。 */
class KeyboardAgentKnowledge(private val readAsset: (String) -> String) {
    private val entries by lazy { JSONObject(readAsset("index.json")).getJSONArray("skills") }

    fun catalog(): JSONArray = JSONArray(entries.toString())

    fun discoveryPrompt(): String = "\n可用 skills（按用途读取 SKILL.md，再按其中链接读取资料）：\n" +
        (0 until entries.length()).joinToString("\n") { index ->
            val skill = entries.getJSONObject(index)
            "- ${skill.getString("name")}: ${skill.getString("description")}"
        }

    fun read(name: String, path: String = "SKILL.md"): JSONObject {
        val skill = (0 until entries.length()).map { entries.getJSONObject(it) }
            .firstOrNull { it.getString("name") == name }
            ?: throw AgentException("SKILL_NOT_FOUND", "unknown skill; use list_skills")
        val files = skill.getJSONArray("files")
        if ((0 until files.length()).none { files.getString(it) == path }) {
            throw AgentException("SKILL_RESOURCE_NOT_FOUND", "resource is not in this skill's file list")
        }
        return JSONObject().put("ok", true).put("name", name).put("path", path)
            .put("content", readAsset("$name/$path")).put("files", JSONArray(files.toString()))
    }

    /** 无 tools 的服务端也能取得同一份知识，按模式附上必要资料。 */
    fun fallbackContext(inputMode: String): String {
        val modeSkill = if (inputMode == "direct") "direct-keyboard" else "engine-keyboard"
        val resources = listOf(
            "keyboard-design" to "SKILL.md",
            "keyboard-design" to "references/builtin-qwerty.json",
            modeSkill to "SKILL.md",
            modeSkill to "references/layout.md",
        )
        val extra = listOf("gestures.md", "appearance.md", "commands.md").map { "direct-keyboard" to "references/$it" } +
            (if (inputMode == "direct") emptyList() else listOf("direct-keyboard" to "references/layout.md"))
        return (resources + extra).joinToString("\n\n") { (name, path) ->
            "$name/$path:\n${read(name, path).getString("content")}"
        }
    }
}
