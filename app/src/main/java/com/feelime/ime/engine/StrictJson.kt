package com.feelime.ime.engine

import org.json.JSONObject
import org.json.JSONTokener

/**
 * 封闭 JSON 的入口：先按结构扫一遍，拒绝重复字段与尾随内容，再交给
 * org.json 解析。
 *
 * org.json 的 JSONObject 遇到重复键会静默覆盖，Android 实现还会把数字/
 * 布尔值 `optString` 成文本；安装器与 AI Agent 的回包都不能接受这种
 * 「解析成功但语义漂移」。
 */
object StrictJson {
    fun parseObject(text: String): JSONObject {
        val t = JSONTokener(text)
        try {
            scanValue(t)
            if (t.nextClean() != '\u0000') fail("trailing content")
        } catch (error: AddonException) {
            throw error
        } catch (error: Throwable) {
            fail("invalid JSON")
        }
        val value = runCatching { JSONObject(text) }.getOrElse { fail("invalid JSON") }
        return value
    }

    fun parseObject(bytes: ByteArray): JSONObject =
        parseObject(String(bytes, Charsets.UTF_8))

    private fun fail(reason: String): Nothing =
        throw AddonException("BAD_JSON", reason)

    private fun scanValue(t: JSONTokener) {
        when (t.nextClean()) {
            '{' -> {
                val seen = HashSet<String>()
                if (t.nextClean() == '}') return
                t.back()
                while (true) {
                    val key = t.nextValue()
                    if (key !is String) fail("object key is not a string")
                    if (!seen.add(key)) fail("duplicate field $key")
                    if (t.nextClean() != ':') fail("missing colon")
                    scanValue(t)
                    when (t.nextClean()) {
                        ',' -> continue
                        '}' -> return
                        else -> fail("bad object")
                    }
                }
            }
            '[' -> {
                if (t.nextClean() == ']') return
                t.back()
                while (true) {
                    scanValue(t)
                    when (t.nextClean()) {
                        ',' -> continue
                        ']' -> return
                        else -> fail("bad array")
                    }
                }
            }
            else -> {
                t.back()
                t.nextValue()
            }
        }
    }
}
