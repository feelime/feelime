package com.feelime.ime.agent

import android.content.Context
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** 一次 HTTP 响应的用量。部分兼容服务不返回 usage，用 missingCalls 如实记账。 */
data class AgentUsage(
    val input: Int = 0,
    val output: Int = 0,
    val reportedCalls: Int = 0,
    val missingCalls: Int = 0,
) {
    val hasData: Boolean get() = reportedCalls > 0
}

/** 一条已完成的对话消息（只存文本，工具调用不回放进历史）。
 *  assistant 消息额外记录耗时与用量；老数据缺这些字段时按 0/-1 处理。 */
data class AgentMessage(
    val role: String,
    val text: String,
    val at: Long = 0L,
    val durationMs: Long = 0L,
    val usage: AgentUsage? = null,
    val toolCount: Int = 0,
    /** 这轮对话对应的草稿版本：user=提问时的 baseRev，assistant=产出
     *  的 resultRev。回退版本时按它截断会话；旧数据为 0。 */
    val rev: Int = 0,
    val requestId: String = "",
    val failureCode: String = "",
)

data class AgentTotals(
    val input: Long = 0L,
    val output: Long = 0L,
    val reportedCalls: Int = 0,
    val missingCalls: Int = 0,
    val turns: Int = 0,
) {
    fun plus(usage: AgentUsage?): AgentTotals {
        if (usage == null) return this
        return copy(
            input = input + usage.input,
            output = output + usage.output,
            reportedCalls = reportedCalls + usage.reportedCalls,
            missingCalls = missingCalls + usage.missingCalls,
            turns = turns + if (usage.reportedCalls + usage.missingCalls > 0) 1 else 0,
        )
    }
}

/**
 * Agent 的持久会话：跨页面/进程保存最近对话与较早轮次的压缩摘要，
 * 用户下次打开设置页可以接着调整同一块键盘。一块草稿一条会话。
 */
data class AgentSession(
    val sessionId: String,
    val draftId: String,
    val summary: String,
    val messages: List<AgentMessage>,
    val compacted: Int,
    val lastTurnId: String = "",
    val totals: AgentTotals = AgentTotals(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("schemaVersion", 2)
        .put("sessionId", sessionId)
        .put("draftId", draftId)
        .put("summary", summary)
        .put("compacted", compacted)
        .put("lastTurnId", lastTurnId)
        .put(
            "totals",
            JSONObject()
                .put("input", totals.input)
                .put("output", totals.output)
                .put("reportedCalls", totals.reportedCalls)
                .put("missingCalls", totals.missingCalls)
                .put("turns", totals.turns),
        )
        .put("messages", JSONArray().apply {
            messages.forEach {
                put(JSONObject().put("role", it.role).put("text", it.text).apply {
                    if (it.rev > 0) put("rev", it.rev)
                    if (it.requestId.isNotEmpty()) put("requestId", it.requestId)
                    if (it.failureCode.isNotEmpty()) put("failureCode", it.failureCode)
                    if (it.at > 0) put("at", it.at)
                    if (it.durationMs > 0) put("durationMs", it.durationMs)
                    if (it.toolCount > 0) put("toolCount", it.toolCount)
                    it.usage?.let { usage ->
                        put(
                            "usage",
                            JSONObject()
                                .put("input", usage.input)
                                .put("output", usage.output)
                                .put("reportedCalls", usage.reportedCalls)
                                .put("missingCalls", usage.missingCalls),
                        )
                    }
                })
            }
        })

    companion object {
        fun empty(draftId: String): AgentSession = AgentSession(
            sessionId = UUID.randomUUID().toString(),
            draftId = draftId,
            summary = "",
            messages = emptyList(),
            compacted = 0,
        )

        /** 只有带身份和消息数组的会话才算完整；缺字段的半份文件不能
         *  被当成「没有历史」直接覆盖。 */
        fun isValidJson(obj: JSONObject, draftId: String): Boolean {
            if (obj.optString("draftId") != draftId) return false
            if (obj.optString("sessionId").isEmpty()) return false
            return obj.optJSONArray("messages") != null
        }

        fun fromJson(obj: JSONObject, draftId: String): AgentSession {
            if (obj.optString("draftId") != draftId) return empty(draftId)
            val list = ArrayList<AgentMessage>()
            val arr = obj.optJSONArray("messages")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val role = item.optString("role")
                    val text = item.optString("text")
                    if (role in setOf("user", "assistant") && text.isNotEmpty()) {
                        list.add(
                            AgentMessage(
                                role = role,
                                text = text.take(4000),
                                at = item.optLong("at", 0L),
                                durationMs = item.optLong("durationMs", 0L),
                                toolCount = item.optInt("toolCount", 0),
                                rev = item.optInt("rev", 0),
                                requestId = item.optString("requestId"),
                                failureCode = item.optString("failureCode"),
                                usage = item.optJSONObject("usage")?.let { usage ->
                                    AgentUsage(
                                        input = usage.optInt("input", 0),
                                        output = usage.optInt("output", 0),
                                        reportedCalls = usage.optInt("reportedCalls", 0),
                                        missingCalls = usage.optInt("missingCalls", 0),
                                    )
                                },
                            ),
                        )
                    }
                }
            }
            val totals = obj.optJSONObject("totals")
            return AgentSession(
                sessionId = obj.optString("sessionId").ifEmpty { UUID.randomUUID().toString() },
                draftId = draftId,
                summary = obj.optString("summary").take(MAX_SUMMARY_CHARS),
                messages = list,
                compacted = obj.optInt("compacted", 0).coerceAtLeast(0),
                lastTurnId = obj.optString("lastTurnId"),
                totals = AgentTotals(
                    input = totals?.optLong("input", 0L) ?: 0L,
                    output = totals?.optLong("output", 0L) ?: 0L,
                    reportedCalls = totals?.optInt("reportedCalls", 0) ?: 0,
                    missingCalls = totals?.optInt("missingCalls", 0) ?: 0,
                    turns = totals?.optInt("turns", 0) ?: 0,
                ),
            )
        }

        const val MAX_SUMMARY_CHARS = 3000
        const val MAX_MESSAGES = 60
    }
}

object KeyboardAgentSessionStore {
    private val lock = KeyboardDraftStore.lock

    fun load(context: Context, draftId: String): AgentSession = synchronized(lock) {
        // 草稿不存在（或 ID 非法）时不建会话目录：删除的草稿不能借
        // 一次读会话在磁盘上复活。
        val dir = KeyboardDraftStore.dirFor(context, draftId)
        if (dir == null || !File(dir, "draft.json").isFile) {
            return AgentSession.empty(draftId)
        }
        loadIn(dir, draftId)
    }

    internal fun loadIn(dir: File, draftId: String): AgentSession = synchronized(lock) {
        KeyboardDraftStore.recoverSessionRestoreIn(dir)
        val file = File(dir, "session.json")
        val hadFile = file.isFile
        val parsed = if (hadFile) {
            runCatching { JSONObject(file.readText()) }.getOrNull()
        } else null
        val stored = parsed
            ?.takeIf { AgentSession.isValidJson(it, draftId) }
            ?.let { runCatching { AgentSession.fromJson(it, draftId) }.getOrNull() }
        if (stored != null) stored
        else {
            var preserved = !hadFile
            if (hadFile) {
                // 损坏/错绑的会话不静默覆盖：先留一份 .broken 供恢复，
                // 再建空会话。隔离失败就不写盘，宁可本次读到旧身份，
                // 也不能把唯一副本覆盖掉。
                val broken = File(file.parentFile, "session.json.broken")
                preserved = runCatching {
                    if (!broken.exists()) file.renameTo(broken) else file.copyTo(
                        broken, overwrite = false,
                    ).isFile
                }.getOrDefault(false)
            }
            val created = AgentSession.empty(draftId)
            if (!preserved) error("cannot preserve the damaged conversation")
            writeIn(dir, created)
        }
    }

    /** 追加消息并落盘；写失败抛异常，避免 UI 以为已经持久化。
     *  总是基于磁盘上的最新会话追加，两个桥实例不会互相覆盖旧快照。 */
    fun append(
        context: Context,
        session: AgentSession,
        role: String,
        text: String,
        at: Long = System.currentTimeMillis(),
        rev: Int = 0,
        requestId: String = "",
        failureCode: String = "",
    ): AgentSession = synchronized(lock) {
        val clean = text.trim().take(4000)
        if (clean.isEmpty()) return session
        val latest = latest(context, session)
        cap(
            latest.copy(messages = latest.messages + AgentMessage(role, clean, at = at, rev = rev,
                requestId = requestId, failureCode = failureCode)),
        ).let { write(context, session.draftId, it) }
    }

    /** 一轮完整成功：user + assistant 一次写盘，避免只落一半。 */
    fun appendTurn(
        context: Context,
        session: AgentSession,
        userText: String,
        reply: String,
        usage: AgentUsage? = null,
        durationMs: Long = 0L,
        at: Long = System.currentTimeMillis(),
        turnId: String = "",
        toolCount: Int = 0,
        baseRev: Int = 0,
        resultRev: Int = 0,
    ): AgentSession = synchronized(lock) {
        val latest = latest(context, session)
        // 恢复日志与 worker 可能先后写同一轮：turnId 已落盘就不再重复入账。
        if (turnId.isNotEmpty() && latest.lastTurnId == turnId) return latest
        val messages = latest.messages +
            AgentMessage("user", userText.trim().take(4000), at = at, rev = baseRev) +
            AgentMessage(
                "assistant",
                reply.trim().take(4000),
                at = at,
                durationMs = durationMs.coerceAtLeast(0L),
                usage = usage,
                toolCount = toolCount.coerceAtLeast(0),
                rev = resultRev,
            )
        write(
            context,
            session.draftId,
            cap(
                latest.copy(
                    messages = messages,
                    lastTurnId = turnId.ifEmpty { latest.lastTurnId },
                    totals = latest.totals.plus(usage),
                ),
            ),
        )
    }

    /** 把较早消息并入摘要，直到历史回到 maxChars 以内。
     *  只有真正折叠了消息才返回新对象（用于「暂无需要整理」判定）。 */
    fun compact(
        context: Context,
        session: AgentSession,
        maxChars: Int,
    ): AgentSession = synchronized(lock) {
        val latest = latest(context, session)
        val result = AgentCompaction.compact(
            latest.summary,
            latest.messages,
            maxChars.coerceAtLeast(1200),
        )
        if (result.summary == latest.summary &&
            result.messages.size == latest.messages.size
        ) return latest
        write(
            context,
            session.draftId,
            latest.copy(
                summary = result.summary,
                messages = result.messages,
                compacted = latest.compacted + result.compacted,
            ),
        )
    }

    /** 重试只允许移除队尾的同一失败请求；相同文本的其他轮次不能误删。 */
    fun dropTrailingUser(
        context: Context,
        draftId: String,
        text: String,
        requestId: String,
    ): AgentSession = synchronized(lock) {
        val dir = KeyboardDraftStore.dirFor(context, draftId) ?: error("invalid draft id")
        dropTrailingUserIn(dir, draftId, text, requestId)
    }

    internal fun dropTrailingUserIn(dir: File, draftId: String, text: String, requestId: String): AgentSession {
        val latest = loadIn(dir, draftId)
        val last = latest.messages.lastOrNull()
        if (last == null || last.role != "user" || last.text != text.trim().take(4000) ||
            last.requestId != requestId || last.failureCode.isEmpty()
        ) throw AgentException("STALE_REV", "the failed turn is no longer the latest turn")
        val next = latest.copy(messages = latest.messages.dropLast(1))
        return writeIn(dir, next)
    }

    /** 读磁盘最新会话；draftId 不一致（草稿重置）时保留调用方的新会话。 */
    private fun latest(context: Context, session: AgentSession): AgentSession {
        val file = KeyboardDraftStore.sessionFile(context, session.draftId)
        if (!file.isFile) return session
        val parsed = runCatching { JSONObject(file.readText()) }.getOrNull()
            ?: return session
        if (parsed.optString("draftId") != session.draftId) return session
        return runCatching {
            AgentSession.fromJson(parsed, session.draftId)
        }.getOrNull() ?: session
    }

    /** 超过消息上限时先并入摘要，不能直接丢最旧的一条。 */
    private fun cap(session: AgentSession): AgentSession {
        if (session.messages.size <= AgentSession.MAX_MESSAGES) return session
        val result = AgentCompaction.compact(
            session.summary,
            session.messages,
            maxChars = 0,
            keepRecent = AgentSession.MAX_MESSAGES - 1,
        )
        return session.copy(
            summary = result.summary,
            messages = result.messages,
            compacted = session.compacted + result.compacted,
        )
    }

    private fun write(context: Context, draftId: String, session: AgentSession): AgentSession {
        val dir = KeyboardDraftStore.dirFor(context, draftId)
            ?: throw IllegalStateException("invalid draft id")
        return writeIn(dir, session)
    }

    internal fun writeIn(dir: File, session: AgentSession): AgentSession {
        // 草稿删除后不能在空目录里重建会话（列表看不见但内容复活）。
        if (!File(dir, "draft.json").isFile) {
            throw IllegalStateException("keyboard draft no longer exists")
        }
        dir.mkdirs()
        val file = File(dir, "session.json")
        val tmp = File(dir, "session.json.tmp")
        tmp.writeText(session.toJson().toString())
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IllegalStateException("cannot persist the agent session")
        }
        return session
    }
}

/** 纯函数压缩，便于 JVM 覆盖。 */
object AgentCompaction {
    data class Result(
        val summary: String,
        val messages: List<AgentMessage>,
        val compacted: Int,
    )

    fun compact(
        summary: String,
        messages: List<AgentMessage>,
        maxChars: Int,
        keepRecent: Int = 6,
    ): Result {
        var nextSummary = summary
        val remaining = messages.toMutableList()
        var dropped = 0
        while (estimate(nextSummary, remaining) > maxChars && remaining.size > keepRecent) {
            val old = remaining.removeAt(0)
            nextSummary = merge(nextSummary, old)
            dropped++
        }
        if (nextSummary.length > AgentSession.MAX_SUMMARY_CHARS) {
            nextSummary = "…" + nextSummary.takeLast(AgentSession.MAX_SUMMARY_CHARS - 1)
        }
        return Result(nextSummary, remaining, dropped)
    }

    fun estimate(summary: String, messages: List<AgentMessage>): Int =
        summary.length + messages.sumOf { it.text.length + 8 }

    private fun merge(summary: String, message: AgentMessage): String {
        val line = "${message.role}: ${message.text.take(300)}"
        return if (summary.isEmpty()) line else "$summary\n$line"
    }
}
