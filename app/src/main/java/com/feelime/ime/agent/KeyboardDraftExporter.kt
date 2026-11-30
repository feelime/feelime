package com.feelime.ime.agent

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * 把当前草稿打成可分享的键盘包（zip）。
 *
 * 直出键盘是 v2（动作布局）；分组拼音/双拼导出 v3 声明式包（只有
 * layout，schema/prism 由设备按当前词库生成）；26 键单字母与 T9 仍
 * 引用随包产物（v1）。条目固定、时间戳归零、JSON 字段顺序由草稿与
 * 校验器决定：同一份草稿反复导出得到相同字节。写文件前先走安装器的
 * 只验证入口，保证“能导出”与“能安装”是同一套判定。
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
        val groups = com.feelime.ime.engine.EngineKeyboardLayout.groups(layout)
        // 分组拼音/双拼导出 v3 声明式包：包里只有布局，schema/prism 由
        // 设备按当前词库现场生成，任意分组都能装。T9 与 26 键单字母
        // 布局继续引用随包产物（键位排列不改变字母流）。
        val declarative = engine && draft.inputMode != "t9" && groups.any { it.length > 1 }
        val layoutVariants = JSONObject()
        val manifestVariants = JSONArray()
        if (declarative) {
            for ((scheme, _) in variantPairs(draft.inputMode)) {
                val base = com.feelime.ime.engine.DeclarativeKeyboard
                    .baseFor(com.feelime.ime.InputModeBridge.fromWire(draft.inputMode)!!, scheme)
                    ?: throw AgentException("ENGINE_BASE_MISSING", "no base schema for $scheme")
                manifestVariants.put(JSONObject().put("scheme", scheme).put("base", base))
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
        val layoutObject = if (declarative) {
            JSONObject()
                .put("formatVersion", 3)
                .put("id", draft.packageId)
                .put("name", JSONObject().put("zh", draft.nameZh).put("en", draft.nameEn))
                .put("short", JSONObject().put("zh", draft.shortZh).put("en", draft.shortEn))
                .put("versionCode", draft.exportVersion)
                .put("versionName", "1.0.${draft.rev}")
                .put("inputMode", draft.inputMode)
                .put("rows", layout.getJSONArray("rows"))
                .put("alts", layout.optJSONObject("alts") ?: JSONObject())
        } else if (engine) {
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
        if (engine && layout.has("keyOptions")) layoutObject.put("keyOptions", layout.getJSONObject("keyOptions"))
        val layoutBytes = layoutObject.toString().toByteArray(Charsets.UTF_8)
        val files = JSONArray().put(fileEntry("layout.json", layoutBytes))
        val formatVersion = if (declarative) 3 else if (engine) 1 else 2
        val manifestBytes = JSONObject()
            .put("formatVersion", formatVersion)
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
            .put("requires", JSONObject().put("layoutApi", formatVersion))
            .toString()
            .toByteArray(Charsets.UTF_8)
        val zip = File(context.cacheDir, "kb-draft-${System.nanoTime()}.zip")
        zip.outputStream().use { output ->
            ZipOutputStream(output).use { archive ->
                writeEntry(archive, "manifest.json", manifestBytes)
                writeEntry(archive, "layout.json", layoutBytes)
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
