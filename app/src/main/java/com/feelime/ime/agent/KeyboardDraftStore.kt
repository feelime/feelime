package com.feelime.ime.agent

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject

/**
 * 一块可编辑的直出键盘草稿：一份 v2 布局 + 版本号 + 一级撤销快照。
 *
 * 多键盘时代草稿按 ID 落独立目录：`keyboard-agent/drafts/<draftId>/`。
 * 草稿只含键盘数据，不含 Provider 凭据；放在 noBackupFilesDir，不进
 * 用户数据备份。原子写入（tmp + rename）保证进程被杀不会留下半份布局。
 */
data class KeyboardDraft(
    val draftId: String,
    val rev: Int,
    val nameZh: String,
    val nameEn: String,
    val shortZh: String,
    val shortEn: String,
    val versionCode: Int,
    val layout: JSONObject,
    val undo: JSONObject?,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    /** blank / t9 / qwerty / pinyin26 / pinyin14 / dp26 / dp14 / copy / legacy */
    val sourceKind: String = "legacy",
    val parentDraftId: String? = null,
    /** direct / pinyin / double-pinyin：决定布局校验与安装包引擎。 */
    val inputMode: String = "direct",
    /** 复制模板时的来源包 id，仅作溯源；导出不再依赖它（分组键盘走
     *  v3 声明式包，由设备按分组现场生成 schema/prism）。 */
    val engineBase: String = "",
    /** 创建时的分组集合，仅作溯源/旧草稿兼容。 */
    val engineGroups: List<String> = emptyList(),
) {
    val packageId: String
        get() = "org.feelime.custom." + draftSha256(draftId).take(10)

    val isEngine: Boolean
        get() = inputMode == "pinyin" || inputMode == "double-pinyin" || inputMode == "t9"

    fun validateLayout(layout: JSONObject = this.layout): JSONObject = if (isEngine) {
        // 任意分组都由导出包的 v3 prism 现场生成承接；T9 仍是固定八组，
        // 由 normalize 锁定（只能换位置）。
        com.feelime.ime.engine.EngineKeyboardLayout.normalize(layout, inputMode)
    } else {
        val rows = com.feelime.ime.engine.DirectKeyboardLayout.validate(layout)
        JSONObject().put("formatVersion", 2).put("rows", rows)
    }

    /** 导出包实际使用的版本号：rev 每改一次 +1，比固定 versionCode 可靠。 */
    val exportVersion: Int
        get() = maxOf(1, rev)

    fun toJson(): JSONObject = JSONObject()
        .put("schemaVersion", 2)
        .put("draftId", draftId)
        .put("rev", rev)
        .put("name", JSONObject().put("zh", nameZh).put("en", nameEn))
        .put("short", JSONObject().put("zh", shortZh).put("en", shortEn))
        .put("versionCode", versionCode)
        .put("exportVersion", exportVersion)
        .put("inputMode", inputMode)
        .apply {
            if (engineBase.isNotEmpty()) put("engineBase", engineBase)
            if (engineGroups.isNotEmpty()) put("engineGroups", org.json.JSONArray(engineGroups))
        }
        .put("layout", layout)
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)
        .put("source", JSONObject().put("kind", sourceKind).apply {
            parentDraftId?.let { put("parentDraftId", it) }
        })
        .apply { undo?.let { put("undo", it) } }

    companion object {
        fun fromJson(obj: JSONObject): KeyboardDraft {
            val layout = obj.optJSONObject("layout")
                ?: KeyboardTemplates.layout(KeyboardTemplates.BLANK)
            val inputMode = obj.optString("inputMode").takeIf {
                it == "pinyin" || it == "double-pinyin" || it == "t9"
            } ?: "direct"
            var engineBase = obj.optString("engineBase")
            var engineGroups = obj.optJSONArray("engineGroups")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it, "").takeIf(String::isNotEmpty) }
            }.orEmpty()
            if (inputMode != "direct" && engineBase.isEmpty() && engineGroups.isEmpty()) {
                // 旧版分组草稿没有来源字段：分组键必须由配套 schema 还原，
                // 按输入模式回填随包分组包，否则旧草稿会在加载时被拒。
                val normalized = runCatching {
                    com.feelime.ime.engine.EngineKeyboardLayout.normalize(layout)
                }.getOrNull()
                val groups = normalized
                    ?.let { com.feelime.ime.engine.EngineKeyboardLayout.groups(it) }
                    .orEmpty()
                if (groups.any { it.length > 1 }) {
                    engineBase = if (inputMode == "pinyin") {
                        KeyboardTemplates.ENGINE_BASE_PINYIN14
                    } else {
                        KeyboardTemplates.ENGINE_BASE_DP14
                    }
                    engineGroups = groups
                }
            }
            return KeyboardDraft(
                draftId = obj.optString("draftId").ifEmpty { UUID.randomUUID().toString() },
                rev = obj.optInt("rev", 1).coerceAtLeast(1),
                nameZh = obj.optJSONObject("name")?.optString("zh").orEmpty().ifEmpty { "AI 键盘" },
                nameEn = obj.optJSONObject("name")?.optString("en").orEmpty().ifEmpty { "AI Keyboard" },
                shortZh = obj.optJSONObject("short")?.optString("zh").orEmpty().ifEmpty { "AI" },
                shortEn = obj.optJSONObject("short")?.optString("en").orEmpty().ifEmpty { "AI" },
                versionCode = obj.optInt("versionCode", 1).coerceAtLeast(1),
                layout = layout,
                undo = obj.optJSONObject("undo"),
                createdAt = obj.optLong("createdAt", 0L),
                updatedAt = obj.optLong("updatedAt", 0L),
                sourceKind = obj.optJSONObject("source")?.optString("kind").orEmpty()
                    .ifEmpty { "legacy" },
                parentDraftId = obj.optJSONObject("source")?.optString("parentDraftId")
                    ?.takeIf { it.isNotEmpty() },
                inputMode = inputMode,
                engineBase = engineBase,
                engineGroups = engineGroups,
            )
        }
    }
}

object KeyboardDraftStore {
    private const val ROOT = "keyboard-agent"
    private const val DRAFTS = "drafts"
    private const val DRAFT_FILE = "draft.json"
    private const val MIGRATION_MARKER = "migration-v2.done"
    private const val HISTORY = "history"
    /** 每个草稿保留的历史版本数；再往前的版本只保留当前布局。 */
    private const val MAX_HISTORY = 40
    private const val MAX_DRAFTS = 24
    const val LAST_DRAFT_PREF = "feelime_agent"
    const val LAST_DRAFT_KEY = "last_draft_id"
    // 草稿、会话与历史必须串行写；归档时不能读到另一轮的半份会话。
    internal val lock = Any()
    private val HISTORY_NAME = Regex("^rev-\\d+\\.json$")

    /** 列表只回元数据，按最近修改倒序；目录本身就是权威清单。 */
    fun list(context: Context): List<KeyboardDraft> = synchronized(lock) {
        ensureMigrated(context)
        draftsDir(context).listFiles().orEmpty()
            .filter { it.isDirectory }
            .mapNotNull { dir -> read(File(dir, DRAFT_FILE)) }
            .sortedByDescending { it.updatedAt }
    }

    fun load(context: Context, draftId: String): KeyboardDraft? = synchronized(lock) {
        ensureMigrated(context)
        if (!isSafeId(draftId)) return null
        recoverSessionRestoreIn(draftDir(context, draftId))
        read(File(draftDir(context, draftId), DRAFT_FILE))
    }

    fun create(context: Context, draft: KeyboardDraft): KeyboardDraft = synchronized(lock) {
        ensureMigrated(context)
        if (!isSafeId(draft.draftId)) {
            throw AgentException("BAD_DRAFT", "draft id is invalid")
        }
        if (list(context).size >= MAX_DRAFTS) {
            throw AgentException("DRAFT_LIMIT", "too many keyboard drafts")
        }
        val dir = draftDir(context, draft.draftId)
        if (dir.exists()) throw AgentException("DRAFT_EXISTS", "draft already exists")
        dir.mkdirs()
        writeIn(dir, draft)
    }

    /** 提交一轮候选：在同一个锁内核对请求有效性、draftId 与 rev，再写盘。
     *  审查/撤销不在两次独立加锁的 load→write 之间插队，旧回复不会覆盖
     *  撤销结果。返回 null = 请求已过期或已取消。 */
    fun commit(
        context: Context,
        draftId: String,
        baseRev: Int,
        candidate: KeyboardDraft,
        isValid: () -> Boolean,
    ): KeyboardDraft? = synchronized(lock) {
        if (!isValid()) return null
        val current = load(context, draftId) ?: return null
        if (current.draftId != draftId || current.rev != baseRev) return null
        if (candidate.rev == baseRev) return current
        // 有实际改动才更新修改时间；列表按它排序。
        writeIn(
            draftDir(context, draftId),
            candidate.copy(updatedAt = System.currentTimeMillis()),
        )
    }

    /** 撤销与提交共用同一把锁：撤销永远基于最新落盘版本。 */
    fun undo(context: Context, draftId: String, baseRev: Int): KeyboardDraft? = synchronized(lock) {
        val current = load(context, draftId) ?: return null
        if (current.rev != baseRev) return null
        val undo = current.undo ?: return null
        if (runCatching { current.validateLayout(undo) }.isFailure) return null
        writeIn(
            draftDir(context, draftId),
            current.copy(
                rev = current.rev + 1,
                layout = undo,
                undo = current.layout,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    /** 全部保留中的版本（含当前），按 rev 倒序。当前版永远在列表里，
     *  其余来自每次写盘前的自动归档。 */
    fun revisions(context: Context, draftId: String): List<KeyboardDraft> = synchronized(lock) {
        val current = load(context, draftId) ?: return emptyList()
        val history = File(draftDir(context, draftId), HISTORY)
            .listFiles { file -> file.isFile && HISTORY_NAME.matches(file.name) }
            .orEmpty()
            .mapNotNull { read(it) }
            .filter { it.rev < current.rev }
            .sortedByDescending { it.rev }
        (listOf(current) + history).distinctBy { it.rev }
    }

    /** 回退到某个已归档版本：生成一个新 rev（历史只追加不回写），布局与
     *  名称取目标版本，撤销快照保留回退前布局，用户仍可 undo 回来。 */
    data class Restored(val draft: KeyboardDraft, val session: AgentSession, val removedUserText: String)

    fun restore(
        context: Context,
        draftId: String,
        baseRev: Int,
        targetRev: Int,
    ): Restored? = synchronized(lock) {
        if (load(context, draftId) == null) return null
        restoreIn(draftDir(context, draftId), baseRev, targetRev)
    }

    internal fun restoreIn(dir: File, baseRev: Int, targetRev: Int): Restored? = synchronized(lock) {
        recoverSessionRestoreIn(dir)
        val current = read(File(dir, DRAFT_FILE)) ?: return null
        if (current.rev != baseRev || targetRev !in 1 until current.rev) return null
        val target = File(File(dir, HISTORY), "rev-$targetRev.json")
        val archived = read(target) ?: return null
        if (archived.draftId != current.draftId || archived.rev != targetRev ||
            archived.inputMode != current.inputMode
        ) return null
        val layout = runCatching { current.validateLayout(archived.layout) }.getOrNull()
            ?: return null
        val snapshot = JSONObject(target.readText()).optJSONObject("session")
        if (snapshot == null || !AgentSession.isValidJson(snapshot, current.draftId)) {
            throw AgentException("HISTORY_UNAVAILABLE", "this revision has no conversation snapshot")
        }
        val session = AgentSession.fromJson(snapshot, current.draftId)
        val before = KeyboardAgentSessionStore.loadIn(dir, current.draftId)
        val common = before.messages.zip(session.messages).takeWhile { (a, b) -> a == b }.size
        val removedUserText = before.messages.drop(common).firstOrNull { it.role == "user" }?.text.orEmpty()
        // 先保存当前分支，再写恢复日志。进程在草稿/会话两次 rename 之间退出，
        // 下次读取按新 rev 补完；草稿未提交则丢弃日志，旧状态原样保留。
        archive(dir, current)
        val next = current.copy(
            rev = current.rev + 1,
            nameZh = archived.nameZh,
            nameEn = archived.nameEn,
            shortZh = archived.shortZh,
            shortEn = archived.shortEn,
            layout = layout,
            undo = current.layout,
            updatedAt = System.currentTimeMillis(),
        )
        val pending = File(dir, "pending-restore.json")
        atomicWrite(pending, JSONObject().put("draftId", current.draftId)
            .put("baseRev", baseRev).put("rev", next.rev).put("session", session.toJson()))
        val saved = writeIn(dir, next, archivePrevious = false)
        recoverSessionRestoreIn(dir)
        Restored(saved, session, removedUserText)
    }

    internal fun recoverSessionRestoreIn(dir: File) = synchronized(lock) {
        val pending = File(dir, "pending-restore.json")
        if (!pending.isFile) return
        val obj = JSONObject(pending.readText())
        val current = read(File(dir, DRAFT_FILE)) ?: error("cannot recover a missing draft")
        check(obj.getString("draftId") == current.draftId) { "restore draft identity changed" }
        when (current.rev) {
            obj.getInt("rev") -> {
                val session = obj.getJSONObject("session")
                check(AgentSession.isValidJson(session, current.draftId)) { "invalid restore session" }
                KeyboardAgentSessionStore.writeIn(dir, AgentSession.fromJson(session, current.draftId))
            }
            obj.getInt("baseRev") -> Unit // 草稿提交未发生。
            else -> error("restore revision changed before recovery")
        }
        check(pending.delete()) { "cannot clear the completed restore" }
    }

    fun rename(
        context: Context,
        draftId: String,
        baseRev: Int,
        name: String,
        short: String = "",
    ): KeyboardDraft? = synchronized(lock) {
        val current = load(context, draftId) ?: return null
        if (current.rev != baseRev) return null
        val clean = cleanName(name)
        if (clean.isEmpty()) {
            throw AgentException("BAD_NAME", "keyboard name must not be empty")
        }
        val cleanShort = cleanShort(short).ifEmpty { shortForm(clean) }
        writeIn(
            draftDir(context, draftId),
            current.copy(
                rev = current.rev + 1,
                nameZh = clean,
                nameEn = clean,
                shortZh = cleanShort,
                shortEn = cleanShort,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    /** 快捷切换键上的缩写：最多 4 个码点，空值回落到名称缩写。 */
    fun cleanShort(raw: String): String {
        val stripped = cleanName(raw)
        if (stripped.isEmpty()) return ""
        val count = stripped.codePointCount(0, stripped.length)
        if (count <= 4) return stripped
        return stripped.substring(0, stripped.offsetByCodePoints(0, 4))
    }

    /** 名称来自用户输入：去掉控制字符与双向覆写符，按码点截到 24。
     *  导出的 manifest 会原样带上名称，不能让这些字符混进包。 */
    fun cleanName(raw: String): String {
        val stripped = raw.trim().filterNot { c ->
            Character.isISOControl(c) ||
                c.code in 0x202A..0x202E || c.code in 0x2066..0x2069
        }
        if (stripped.isEmpty()) return ""
        val count = stripped.codePointCount(0, stripped.length)
        if (count <= 24) return stripped
        return stripped.substring(0, stripped.offsetByCodePoints(0, 24))
    }

    fun shortForm(name: String): String {
        if (name.isEmpty()) return ""
        val count = name.codePointCount(0, name.length)
        val end = name.offsetByCodePoints(0, minOf(2, count))
        return name.substring(0, end).ifEmpty { "AI" }
    }

    fun delete(context: Context, draftId: String): Boolean = synchronized(lock) {
        if (!isSafeId(draftId)) return false
        val dir = draftDir(context, draftId)
        if (!dir.isDirectory) return false
        val deleted = dir.deleteRecursively()
        if (deleted) {
            val prefs = context.getSharedPreferences(LAST_DRAFT_PREF, Context.MODE_PRIVATE)
            if (prefs.getString(LAST_DRAFT_KEY, "") == draftId) {
                prefs.edit().remove(LAST_DRAFT_KEY).commit()
            }
        }
        deleted
    }

    fun markOpened(context: Context, draftId: String) {
        context.getSharedPreferences(LAST_DRAFT_PREF, Context.MODE_PRIVATE).edit()
            .putString(LAST_DRAFT_KEY, draftId).commit()
    }

    /** 会话与恢复日志和草稿放同一目录，删除草稿即一并回收。 */
    fun dirFor(context: Context, draftId: String): File? =
        if (isSafeId(draftId)) draftDir(context, draftId) else null

    // 非法 ID 绝不能拼进路径（`../` 会跳出 drafts/）；调用方拿到的
    // 是一个不会命中的占位文件，读取/清理都变成空操作。
    fun sessionFile(context: Context, draftId: String): File =
        File(dirFor(context, draftId) ?: invalidDir(context), "session.json")

    fun pendingTurnFile(context: Context, draftId: String): File =
        File(dirFor(context, draftId) ?: invalidDir(context), "pending-turn.json")

    private fun invalidDir(context: Context) = File(draftsDir(context), "_invalid")

    /** 旧版单草稿迁移：draft.json / session.json / pending-turn.json 从
     *  根目录搬进 drafts/<id>/。完成后写标记，删除已迁移草稿不会被旧
     *  文件复活。旧文件保留一版供人工恢复。 */
    private fun ensureMigrated(context: Context) {
        val root = root(context)
        val marker = File(root, MIGRATION_MARKER)
        if (marker.isFile) return
        root.mkdirs()
        draftsDir(context)
        val legacyDraft = File(root, "draft.json")
        if (legacyDraft.isFile) {
            val parsed = runCatching { JSONObject(legacyDraft.readText()) }.getOrNull()
            val draft = parsed?.let { runCatching { KeyboardDraft.fromJson(it) }.getOrNull() }
            if (draft == null) {
                // 损坏的旧草稿不要反复阻塞启动；保留字节供人工恢复。
                legacyDraft.renameTo(File(root, "draft.json.broken"))
            } else if (!isSafeId(draft.draftId)) {
                // 无法安全落位：保留原文件，不写完成标记，下次再试。
                return
            } else {
                val dir = draftDir(context, draft.draftId)
                dir.mkdirs()
                val existing = read(File(dir, DRAFT_FILE))
                val migrated = if (existing != null && existing.draftId == draft.draftId) {
                    existing
                } else {
                    val now = System.currentTimeMillis()
                    writeIn(
                        dir,
                        draft.copy(
                            createdAt = draft.createdAt.takeIf { it > 0 } ?: now,
                            updatedAt = draft.updatedAt.takeIf { it > 0 } ?: now,
                            sourceKind = draft.sourceKind.ifEmpty { "legacy" },
                        ),
                    )
                }
                if (!migrateJson(
                        File(root, "session.json"),
                        File(dir, "session.json"),
                        draft.draftId,
                        "session",
                    ) ||
                    !migrateJson(
                        File(root, "pending-turn.json"),
                        File(dir, "pending-turn.json"),
                        draft.draftId,
                        "pending",
                    )
                ) {
                    // 复制/校验中断：保留旧文件且不写标记，下次启动重试。
                    return
                }
            }
        }
        val tmp = File(root, "$MIGRATION_MARKER.tmp")
        tmp.writeText("migratedAt=" + System.currentTimeMillis())
        if (!tmp.renameTo(marker)) tmp.delete()
    }

    /** 旧会话/恢复日志复制到草稿目录：先写 .migrating 临时文件，校验
     *  draftId 后再原子改名；目标已有完整文件就不重写。源文件损坏则
     *  改名 .broken 保留字节，不让它永久阻塞迁移。 */
    private fun migrateJson(
        from: File,
        to: File,
        draftId: String,
        kind: String,
    ): Boolean {
        if (!from.isFile) return true
        if (validJsonFile(to, draftId, kind)) return true
        if (!validJsonFile(from, draftId, kind)) {
            // 隔离必须成功：改名失败时保留原字节，不能当作已处理。
            return from.renameTo(File(from.parentFile, from.name + ".broken"))
        }
        val tmp = File(to.parentFile, to.name + ".migrating")
        return runCatching {
            from.copyTo(tmp, overwrite = true)
            if (!validJsonFile(tmp, draftId, kind)) {
                tmp.delete()
                return false
            }
            if (!tmp.renameTo(to)) {
                tmp.delete()
                return false
            }
            validJsonFile(to, draftId, kind)
        }.getOrDefault(false)
    }

    private fun validJsonFile(file: File, draftId: String, kind: String): Boolean {
        if (!file.isFile) return false
        val obj = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return false
        if (obj.optString("draftId") != draftId) return false
        return when (kind) {
            // 会话缺 sessionId/messages 会被运行期当成另一份新会话，
            // 迁移时不能把这种半份文件认成「已完成」。
            "session" -> AgentSession.isValidJson(obj, draftId)
            "pending" -> obj.has("candidate") && obj.optJSONObject("candidate") != null
            else -> true
        }
    }

    private fun read(file: File): KeyboardDraft? {
        if (!file.isFile) return null
        val obj = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return null
        // 落盘数据可能来自旧版本或手改；进 UI 前必须过 v2 校验，
        // 否则预览组件会对缺字段的 layout 直接抛错。
        if (!isSafeId(obj.optString("draftId"))) return null
        val draft = runCatching { KeyboardDraft.fromJson(obj) }.getOrNull() ?: return null
        if (draft.draftId != obj.optString("draftId")) return null
        return runCatching { draft.validateLayout() }.getOrNull()
            ?.let { draft.copy(layout = it) }
    }

    internal fun writeIn(dir: File, draft: KeyboardDraft, archivePrevious: Boolean = true): KeyboardDraft {
        dir.mkdirs()
        val file = File(dir, DRAFT_FILE)
        // 覆盖前把旧版本归档：历史只增不减，回退/审计都靠它。
        if (archivePrevious && file.isFile) {
            val previous = read(file)
            if (previous != null && previous.rev != draft.rev) archive(dir, previous)
        }
        val stamped = draft.copy(
            updatedAt = draft.updatedAt.takeIf { it > 0 } ?: System.currentTimeMillis(),
            createdAt = draft.createdAt.takeIf { it > 0 } ?: System.currentTimeMillis(),
        )
        atomicWrite(file, stamped.toJson())
        return stamped
    }

    /** 布局和会话（含摘要）一起留档；归档失败就保留当前版，不能静默丢历史。 */
    private fun archive(dir: File, draft: KeyboardDraft) {
        val history = File(dir, HISTORY).apply { mkdirs() }
        val target = File(history, "rev-${draft.rev}.json")
        val session = KeyboardAgentSessionStore.loadIn(dir, draft.draftId)
        atomicWrite(target, draft.toJson().put("session", session.toJson()))
        // 归档只影响历史，数量上限按 rev 排序回收最旧的一份。
        val files = history.listFiles { file -> file.isFile && HISTORY_NAME.matches(file.name) }
            .orEmpty()
            .sortedBy { it.name.substringAfter("rev-").substringBefore('.').toIntOrNull() ?: 0 }
        if (files.size > MAX_HISTORY) {
            files.take(files.size - MAX_HISTORY).forEach { it.delete() }
        }
    }

    private fun atomicWrite(file: File, value: JSONObject) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            tmp.writeText(value.toString())
            check(tmp.renameTo(file)) { "cannot persist ${file.name}" }
        } finally { tmp.delete() }
    }

    private fun root(context: Context) = File(context.noBackupFilesDir, ROOT)

    private fun draftsDir(context: Context) = File(root(context), DRAFTS).apply { mkdirs() }

    private fun draftDir(context: Context, draftId: String) = File(draftsDir(context), draftId)

    fun isSafeId(id: String): Boolean =
        id.length in 8..64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }
}

private fun draftSha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }
