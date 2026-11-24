package com.feelime.ime.agent

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * 把当前草稿打成可分享的 v2 键盘包（zip）。
 *
 * 条目固定、时间戳归零、JSON 字段顺序由草稿与校验器决定：同一份草稿
 * 反复导出得到相同字节。写文件前先走安装器的只验证入口，保证“能导出”
 * 与“能安装”是同一套判定。
 */
object KeyboardDraftExporter {
    data class Result(
        val zip: File,
        val fileName: String,
        val packageId: String,
        val bytesSha256: String,
        val bytes: ByteArray,
        val draftId: String = "",
    )

    fun build(context: Context, draft: KeyboardDraft): Result {
        val layout = try {
            draft.validateLayout()
        } catch (error: com.feelime.ime.engine.AddonException) {
            throw AgentException("LAYOUT_INVALID", error.message ?: "layout is invalid")
        }
        val engine = draft.isEngine
        // 分组键盘必须复制随包分组包的 schema/prism：点按只发组代表
        // 字母，单字母 schema 没有组内映射，会静默打出错误编码。
        val baseId = if (engine) draft.engineBase.takeIf { it.isNotEmpty() } else null
        val baseVariants = baseId?.let { loadBundled(context, it, draft, layout) }
        val layoutVariants = JSONObject()
        val manifestVariants = JSONArray()
        val payloads = ArrayList<Pair<String, ByteArray>>()
        if (engine && baseId != null) {
            val variants = baseVariants.orEmpty()
            if (variants.isEmpty()) {
                throw AgentException("ENGINE_BASE_MISSING", "the source keyboard package is missing")
            }
            for (variant in variants) {
                layoutVariants.put(variant.scheme, variant.schemaId)
                manifestVariants.put(
                    JSONObject()
                        .put("scheme", variant.scheme)
                        .put("schemaId", variant.schemaId)
                        .put("schema", variant.schemaPath)
                        .put("prism", variant.prismPath)
                        .put("baseTableSha256", variant.baseTableSha),
                )
                payloads += variant.schemaPath to variant.schemaBytes
                payloads += variant.prismPath to variant.prismBytes
            }
        } else if (engine) {
            // 26 键单字母布局：键位任意排列都发同一串字母，直接引用
            // 随包 schema，不复制引擎产物。
            for ((scheme, schemaId) in variantPairs(draft.inputMode)) {
                layoutVariants.put(scheme, schemaId)
                manifestVariants.put(
                    JSONObject()
                        .put("scheme", scheme)
                        .put("schemaId", schemaId)
                        .put("builtin", true),
                )
            }
        }
        val layoutObject = if (engine) {
            // v1 引擎键盘的布局文件带包身份与方案映射；草稿里只存
            // formatVersion/rows/alts，导出时补齐安装器要求的字段。
            JSONObject()
                .put("formatVersion", 1)
                .put("id", draft.packageId)
                .put("name", JSONObject().put("zh", draft.nameZh).put("en", draft.nameEn))
                .put("short", JSONObject().put("zh", draft.shortZh).put("en", draft.shortEn))
                .put("versionCode", draft.exportVersion)
                .put("versionName", "1.0.${draft.rev}")
                .put("inputMode", draft.inputMode)
                .put("rows", layout.getJSONArray("rows"))
                .put("alts", layout.optJSONObject("alts") ?: JSONObject())
                .put("variants", layoutVariants)
        } else {
            JSONObject()
                .put("formatVersion", 2)
                .put("rows", layout.getJSONArray("rows"))
        }
        val layoutBytes = layoutObject.toString().toByteArray(Charsets.UTF_8)
        val files = JSONArray().put(fileEntry("layout.json", layoutBytes))
        for ((path, bytes) in payloads) files.put(fileEntry(path, bytes))
        val manifestBytes = JSONObject()
            .put("formatVersion", if (engine) 1 else 2)
            .put("id", draft.packageId)
            .put("name", JSONObject().put("zh", draft.nameZh).put("en", draft.nameEn))
            .put("short", JSONObject().put("zh", draft.shortZh).put("en", draft.shortEn))
            // 每次成功修改 rev+1：用 rev 当 versionCode，后续导出是
            // 正常升级而不是「同版本不同内容」的覆盖确认。
            .put("versionCode", draft.exportVersion)
            .put("versionName", "1.0.${draft.rev}")
            .put("inputMode", draft.inputMode)
            .apply { if (engine) put("variants", manifestVariants) }
            .put("files", files)
            .put("requires", JSONObject().put("layoutApi", if (engine) 1 else 2))
            .toString()
            .toByteArray(Charsets.UTF_8)
        val zip = File(context.cacheDir, "kb-draft-${System.nanoTime()}.zip")
        zip.outputStream().use { output ->
            ZipOutputStream(output).use { archive ->
                writeEntry(archive, "manifest.json", manifestBytes)
                writeEntry(archive, "layout.json", layoutBytes)
                for ((path, bytes) in payloads) writeEntry(archive, path, bytes)
            }
        }
        // 与安装同款校验；失败立即删掉临时包，绝不把坏包交给用户。
        try {
            com.feelime.ime.engine.KeyboardAddonStore.validate(context, zip)
        } catch (error: Throwable) {
            zip.delete()
            val code = (error as? com.feelime.ime.engine.AddonException)?.code
                ?: "EXPORT_INVALID"
            throw AgentException(code, error.message ?: "export failed validation")
        }
        val bytes = zip.readBytes()
        val name = "feelime-keyboard-" +
            draft.shortZh.replace(Regex("[^A-Za-z0-9\\u4e00-\\u9fa5]"), "").take(12)
                .ifEmpty { "custom" } + "-v${draft.exportVersion}-r${draft.rev}.zip"
        return Result(zip, name, draft.packageId, sha256(bytes), bytes, draft.draftId)
    }

    /** 单字母/九宫格布局直接引用随包编译产物（键位排列不改变字母流）。 */
    private fun variantPairs(inputMode: String): List<Pair<String, String>> =
        when (inputMode) {
            "double-pinyin" -> listOf(
                "ziranma" to "ziranma_double_pinyin",
                "flypy" to "double_pinyin_flypy",
                "sogou" to "double_pinyin_sogou",
                "ziguang" to "double_pinyin_ziguang",
            )
            "t9" -> listOf("t9" to com.feelime.ime.engine.FuzzyPinyin.T9_STRICT_SCHEMA_ID)
            else -> listOf("pinyin" to "luna_pinyin")
        }

    private class BundledVariant(
        val scheme: String,
        val schemaId: String,
        val schemaPath: String,
        val prismPath: String,
        val baseTableSha: String,
        val schemaBytes: ByteArray,
        val prismBytes: ByteArray,
    )

    /** 从随包分组键盘包取 schema/prism，复制到本包命名空间。
     *
     * 分组 schema 的键位映射（组内字母 → 代表码）编译进了 schema/prism，
     * 只在 schema_id/prism 两处引用自身 id；复制时改名即可，音节编号与
     * 随包 table 仍然配套。分组集合由草稿校验锁定，不能借改布局绕过。
     */
    private fun loadBundled(
        context: Context,
        baseId: String,
        draft: KeyboardDraft,
        layout: JSONObject,
    ): List<BundledVariant> {
        val entries = HashMap<String, ByteArray>()
        context.assets.open("keyboard-addons/bundled/$baseId.zip").use { input ->
            java.util.zip.ZipInputStream(input).use { zin ->
                while (true) {
                    val entry = zin.nextEntry ?: break
                    if (!entry.isDirectory) entries[entry.name] = zin.readBytes()
                }
            }
        }
        val manifest = JSONObject(entries["manifest.json"]?.decodeToString() ?: return emptyList())
        val baseLayout = entries["layout.json"]?.let {
            runCatching { JSONObject(it.decodeToString()) }.getOrNull()
        }
        val baseGroups = baseLayout?.optJSONArray("rows")?.let { rows ->
            val groups = ArrayList<String>()
            for (r in 0 until rows.length()) {
                val keys = rows.getJSONObject(r).optJSONArray("keys") ?: continue
                for (k in 0 until keys.length()) groups += keys.getString(k)
            }
            groups
        }.orEmpty()
        // 导出布局必须与源包编译进 schema 的分组完全一致：组代表码是
        // 物理键实际发送的码，换了分组就只能静默打出错字。
        val draftGroups = com.feelime.ime.engine.EngineKeyboardLayout.groups(layout)
        if (baseLayout == null || baseGroups.sorted() != draftGroups.sorted() ||
            baseLayout.optString("inputMode") != draft.inputMode
        ) {
            throw AgentException(
                "ENGINE_BASE_MISMATCH",
                "key grouping does not match the source keyboard package",
            )
        }
        val variantList = manifest.optJSONArray("variants") ?: return emptyList()
        val schemes = if (draft.inputMode == "double-pinyin") {
            setOf("ziranma", "flypy", "sogou", "ziguang")
        } else {
            setOf("pinyin")
        }
        val out = ArrayList<BundledVariant>()
        for (i in 0 until variantList.length()) {
            val variant = variantList.optJSONObject(i) ?: continue
            val scheme = variant.optString("scheme")
            val oldId = variant.optString("schemaId")
            if (scheme !in schemes || oldId.isEmpty()) continue
            val schemaBytes = entries[variant.optString("schema")] ?: continue
            val prismBytes = entries[variant.optString("prism")] ?: continue
            val newId = "kb_" + sha256(draft.packageId.toByteArray()).take(10) +
                "_v" + draft.exportVersion + "_" + scheme
            val rewritten = schemaBytes.decodeToString()
                .replace("schema_id: $oldId", "schema_id: $newId")
                .replace("prism: $oldId", "prism: $newId")
                .toByteArray(Charsets.UTF_8)
            out += BundledVariant(
                scheme = scheme,
                schemaId = newId,
                schemaPath = "schemas/$scheme/$newId.schema.yaml",
                prismPath = "schemas/$scheme/$newId.prism.bin",
                baseTableSha = variant.optString("baseTableSha256"),
                schemaBytes = rewritten,
                prismBytes = prismBytes,
            )
        }
        return out
    }

    private fun fileEntry(path: String, bytes: ByteArray): JSONObject =
        JSONObject()
            .put("path", path)
            .put("bytes", bytes.size)
            .put("sha256", sha256(bytes))

    private fun writeEntry(archive: ZipOutputStream, name: String, bytes: ByteArray) {
        val entry = ZipEntry(name)
        entry.time = 0L
        entry.size = bytes.size.toLong()
        archive.putNextEntry(entry)
        archive.write(bytes)
        archive.closeEntry()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
