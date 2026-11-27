package com.feelime.ime.agent

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * 一轮「草稿已算出、会话还没写」的最小恢复日志。
 *
 * 草稿和会话是两个文件，进程在两次提交之间退出会留下「布局已变、
 * 对话没记录」的半轮状态。提交前写下候选草稿与回复，下次打开同一块
 * 键盘时按磁盘版本核对：草稿已落盘就补写会话，否则丢弃。
 * 恢复日志和草稿同目录，删除草稿时一并回收。
 */
object AgentTurnJournal {
    private const val FILE = "pending-turn.json"
    private val lock = Any()

    data class Pending(
        val draftId: String,
        val requestId: String,
        val sessionId: String,
        val baseRev: Int,
        val candidate: KeyboardDraft,
        val userText: String,
        val reply: String,
        val at: Long,
        val durationMs: Long,
        val usage: AgentUsage,
        val toolCount: Int,
    )

    fun write(
        context: Context,
        draft: KeyboardDraft,
        candidate: KeyboardDraft,
        userText: String,
        reply: String,
        requestId: String = "",
        sessionId: String = "",
        at: Long = System.currentTimeMillis(),
        durationMs: Long = 0L,
        usage: AgentUsage? = null,
        toolCount: Int = 0,
    ) {
        synchronized(lock) {
            val dir = KeyboardDraftStore.dirFor(context, draft.draftId) ?: return
            if (!File(dir, "draft.json").isFile) return
            // 上一轮还没恢复完就写下一轮会覆盖唯一的补写依据。
            if (File(dir, FILE).isFile) {
                throw IllegalStateException("the previous turn is still pending recovery")
            }
            dir.mkdirs()
            val tmp = File(dir, "$FILE.tmp")
            tmp.writeText(
                JSONObject()
                    .put("draftId", draft.draftId)
                    .put("requestId", requestId)
                    .put("sessionId", sessionId)
                    .put("baseRev", draft.rev)
                    .put("candidate", candidate.toJson())
                    .put("user", userText.take(4000))
                    .put("reply", reply.take(4000))
                    .put("at", at)
                    .put("durationMs", durationMs)
                    .put("toolCount", toolCount)
                    .put(
                        "usage",
                        JSONObject()
                            .put("input", usage?.input ?: 0)
                            .put("output", usage?.output ?: 0)
                            .put("reportedCalls", usage?.reportedCalls ?: 0)
                            .put("missingCalls", usage?.missingCalls ?: 0),
                    )
                    .toString(),
            )
            if (!tmp.renameTo(File(dir, FILE))) {
                tmp.delete()
                throw IllegalStateException("cannot persist the pending turn")
            }
        }
    }

    fun clear(context: Context, draftId: String) {
        synchronized(lock) {
            KeyboardDraftStore.pendingTurnFile(context, draftId).delete()
        }
    }

    /** 打开一块键盘时补完或丢弃半轮；返回是否补写了会话。 */
    fun recover(context: Context, current: KeyboardDraft): Boolean = synchronized(lock) {
        val file = KeyboardDraftStore.pendingTurnFile(context, current.draftId)
        if (!file.isFile) return false
        val pending = runCatching {
            val obj = JSONObject(file.readText())
            if (obj.optString("draftId") != current.draftId) return@synchronized false
            val usage = obj.optJSONObject("usage")
            Pending(
                draftId = obj.getString("draftId"),
                requestId = obj.optString("requestId"),
                sessionId = obj.optString("sessionId"),
                baseRev = obj.optInt("baseRev", 0),
                candidate = KeyboardDraft.fromJson(obj.getJSONObject("candidate")),
                userText = obj.optString("user"),
                reply = obj.optString("reply"),
                at = obj.optLong("at", System.currentTimeMillis()),
                durationMs = obj.optLong("durationMs", 0L),
                toolCount = obj.optInt("toolCount", 0),
                usage = AgentUsage(
                    input = usage?.optInt("input", 0) ?: 0,
                    output = usage?.optInt("output", 0) ?: 0,
                    reportedCalls = usage?.optInt("reportedCalls", 0) ?: 0,
                    missingCalls = usage?.optInt("missingCalls", 0) ?: 0,
                ),
            )
        }.getOrNull() ?: run {
            file.delete()
            return false
        }
        if (pending.candidate.draftId != current.draftId) {
            file.delete()
            return false
        }
        val committed = current.rev == pending.candidate.rev &&
            runCatching {
                com.feelime.ime.engine.DirectKeyboardLayout.validate(current.layout).toString() ==
                    com.feelime.ime.engine.DirectKeyboardLayout.validate(
                        pending.candidate.layout,
                    ).toString()
            }.getOrDefault(false)
        val noLayoutChange = pending.candidate.rev == pending.baseRev
        if (!committed && !noLayoutChange) {
            // 草稿提交没发生：本轮作废。
            file.delete()
            return false
        }
        if (pending.userText.isNotEmpty() && pending.reply.isNotEmpty()) {
            val session = KeyboardAgentSessionStore.load(context, current.draftId)
            // 会话身份换了（文件损坏后重建）就不能把旧会话的一轮塞进新会话。
            if (pending.sessionId.isNotEmpty() && pending.sessionId != session.sessionId) {
                file.delete()
                return false
            }
            val alreadySaved = pending.requestId.isNotEmpty() &&
                session.lastTurnId == pending.requestId
            val last = session.messages.lastOrNull()
            val fallbackSaved = pending.requestId.isEmpty() && last != null &&
                last.role == "assistant" && last.text == pending.reply
            if (!alreadySaved && !fallbackSaved) {
                runCatching {
                    KeyboardAgentSessionStore.appendTurn(
                        context, session, pending.userText, pending.reply,
                        usage = pending.usage,
                        durationMs = pending.durationMs,
                        at = pending.at,
                        turnId = pending.requestId,
                        toolCount = pending.toolCount,
                        baseRev = pending.baseRev,
                        resultRev = pending.candidate.rev,
                    )
                }.onFailure { return false }
            }
        }
        file.delete()
        true
    }
}
