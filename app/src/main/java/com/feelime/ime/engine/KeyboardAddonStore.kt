package com.feelime.ime.engine

import android.content.Context
import com.feelime.ime.readKbLayout
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/**
 * 可加载键位策略（外挂）：核心只认 [Addon] 这份数据契约，14 键的分组、
 * 代表键、模式范围与派生 schema 都由 `keyboard-addons/<id>/` 提供。
 *
 * 目录结构（APK assets 或 filesDir 同布局）：
 *   layout.json    键行、分组、模式、schema 槽位
 *   manifest.json  产物哈希与目标基底 table 哈希
 *   schemas/<schema_id>.schema.yaml / .prism.bin
 *
 * 运行时把 schema yaml 放进 rime-user、prism 放进 rime-user/build（librime
 * 的 staging 优先解析），再由 EngineFactory 按（模式 × 双拼方案）解析 schema。
 * 分组投影由 scripts/generate-grouped-schema.py 针对随包 table 预编译；
 * 自定义基底（rime-user/build/luna_pinyin.table.bin 存在）时暂不启用，避免
 * prism 音节编号与设备 table 静默错位。
 */
object KeyboardAddonStore {
    private const val ASSET_ROOT = "keyboard-addons"
    private const val DEMO_ID = "kb14"

    data class Addon(
        val id: String,
        val version: String,
        val modes: List<String>,
        val rows: JSONArray,
        val schemas: Map<String, String>,
        val dir: File,
        val manifest: JSONObject,
    )

    /** 当前键位偏好选中的外挂 id；"26" 或缺失返回 null。 */
    fun activeId(context: Context): String? =
        if (readKbLayout(context) == "14") DEMO_ID else null

    /** 可用外挂：偏好选中且基底兼容。键盘 hello 与引擎建会话都走这里。 */
    fun active(context: Context): Addon? {
        val id = activeId(context) ?: return null
        if (!baseCompatible(context)) return null
        return load(context, id)
    }

    /** 按模式与双拼方案取派生 schema；外挂未启用/不覆盖该模式时 null。 */
    fun schemaId(context: Context, mode: InputMode, dpScheme: String?): String? {
        val addon = active(context) ?: return null
        // modes 是输入模式名（pinyin/double-pinyin/direct），schema 槽位
        // 是方案名（pinyin/ziranma/...）；两层不能混用。
        if (mode.wireName !in addon.modes) return null
        val slot = when (mode) {
            InputMode.PINYIN -> "pinyin"
            InputMode.DOUBLE_PINYIN -> dpScheme ?: DoublePinyinScheme.resolve(context)
            else -> return null // 英文直出没有引擎 schema
        }
        return addon.schemas[slot]
    }

    fun helloJson(context: Context): JSONObject? {
        val addon = active(context) ?: return null
        return JSONObject()
            .put("id", addon.id)
            .put("version", addon.version)
            .put("modes", JSONArray(addon.modes))
            .put("rows", addon.rows)
    }

    /** idiomatic alias for [helloJson] used by the IME service. */
    fun hello(context: Context): JSONObject? = helloJson(context)

    fun load(context: Context, id: String): Addon? = runCatching {
        val dir = materialize(context, id)
        val layout = JSONObject(File(dir, "layout.json").readText())
        val manifest = JSONObject(File(dir, "manifest.json").readText())
        if (layout.optInt("formatVersion") != 1 || manifest.optInt("formatVersion") != 1) {
            return null
        }
        if (layout.optString("id") != id || manifest.optString("id") != id) return null
        val schemaMap = LinkedHashMap<String, String>()
        layout.optJSONObject("schemas")?.let { obj ->
            obj.keys().forEach { slot -> schemaMap[slot] = obj.getString(slot) }
        }
        if (schemaMap.isEmpty()) return null
        val modes = layout.optJSONArray("modes")?.let { arr ->
            (0 until arr.length()).map { arr.getString(it) }
        } ?: emptyList()
        Addon(
            id = id,
            version = layout.optString("version"),
            modes = modes,
            rows = layout.optJSONArray("rows") ?: return null,
            schemas = schemaMap,
            dir = dir,
            manifest = manifest,
        )
    }.getOrNull()

    /** 把外挂 schema 落到 librime 能解析的位置；重复调用幂等。 */
    fun ensureInstalled(context: Context, addon: Addon): Boolean = runCatching {
        val user = File(context.filesDir, "rime-user").apply { mkdirs() }
        val build = File(user, "build").apply { mkdirs() }
        val entries = addon.manifest.getJSONArray("schemas")
        for (i in 0 until entries.length()) {
            val entry = entries.getJSONObject(i)
            val schemaId = entry.getString("id")
            val schemaSrc = File(addon.dir, "schemas/$schemaId.schema.yaml")
            val prismSrc = File(addon.dir, "schemas/$schemaId.prism.bin")
            // librime 的 select_schema 只认 DeployedConfigResourceProvider
            // （staging=rime-user/build → prebuilt=engine-data/rime），不读
            // user 根目录。schema yaml 与 prism 必须同落 build（host 探针
            // 实测：放 user 根时 select_schema 返回成功但会话是空壳，按键
            // 全部不消费、直接字面上屏）。
            val schemaDst = File(build, "$schemaId.schema.yaml")
            val prismDst = File(build, "$schemaId.prism.bin")
            val schemaHash = entry.optString("schemaSha256")
            val prismHash = entry.optString("prismSha256")
            if (!copyVerified(schemaSrc, schemaDst, schemaHash)) return false
            if (!copyVerified(prismSrc, prismDst, prismHash)) return false
        }
        true
    }.getOrDefault(false)

    private fun copyVerified(src: File, dst: File, expectedSha: String): Boolean {
        if (!src.isFile) return false
        if (expectedSha.isNotEmpty() && sha256(src) != expectedSha) return false
        if (dst.isFile && dst.length() == src.length() &&
            (expectedSha.isEmpty() || sha256(dst) == expectedSha)
        ) {
            return true
        }
        dst.parentFile?.mkdirs()
        val tmp = File(dst.parentFile, dst.name + ".tmp")
        src.copyTo(tmp, overwrite = true)
        return tmp.renameTo(dst)
    }

    /**
     * 基底兼容：自定义基底（设备端编译产物）在 build 里有自己的 table，
     * 预编译 prism 的 syllable_id 与它不保证一致；首版直接回落 26 键。
     * 内置基底由 EngineDataStore 保证字节完整，追加 manifest 的 table 哈希
     * 只做登记，不在主线程重算 19MB 文件。
     */
    private fun baseCompatible(context: Context): Boolean {
        // 只看自定义基底：内置基底的部署/校验由 EngineDataStore 在引擎
        // 初始化时负责。这里再卡一次 .ready 会在「服务刚起、引擎数据还在
        // 后台部署」的窗口把外挂判成不可用，而引擎实例一旦按 26 键 schema
        // 建好，后续会话重建不会重新走 EngineFactory（AVD 实测）。
        return !File(context.filesDir, "rime-user/build/luna_pinyin.table.bin").isFile
    }

    private fun materialize(context: Context, id: String): File {
        val dst = File(context.filesDir, "$ASSET_ROOT/$id")
        val assetManifest = runCatching {
            context.assets.open("$ASSET_ROOT/$id/manifest.json").use {
                JSONObject(it.readBytes().decodeToString())
            }
        }.getOrNull()
        val version = assetManifest?.optString("version").orEmpty()
        val marker = File(dst, ".materialized-$version")
        dst.mkdirs()
        // 元数据很小且是策略契约（modes/rows/schemas），每次从 APK 重写，
        // 避免旧副本缺字段把整个外挂判成不可用（AVD 实测：1.0.0 副本没有
        // modes，schemaId 恒 null，引擎静默回落 26 键）。
        listOf("layout.json", "manifest.json").forEach { name ->
            context.assets.open("$ASSET_ROOT/$id/$name").use { input ->
                File(dst, name).outputStream().use { output -> input.copyTo(output) }
            }
        }
        if (version.isNotEmpty() && marker.isFile) {
            return dst
        }
        val schemaIds = assetManifest?.optJSONArray("schemas")?.let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it).getString("id") }
        } ?: emptyList()
        val schemasDir = File(dst, "schemas").apply { mkdirs() }
        for (schemaId in schemaIds) {
            for (suffix in listOf("schema.yaml", "prism.bin")) {
                val name = "$schemaId.$suffix"
                context.assets.open("$ASSET_ROOT/$id/schemas/$name").use { input ->
                    File(schemasDir, name).outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
        if (version.isNotEmpty()) marker.writeText("")
        return dst
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
