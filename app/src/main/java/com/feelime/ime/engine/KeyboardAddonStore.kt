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
        // 物理键盘发的是 26 键原码（hwKeyChar），14 键 prism 收不到——
        // 接管期间键面与会话一起回到 26 键，拔掉后恢复。
        if (hardwareKeyboard(context)) return null
        if (!baseCompatible(context)) return null
        return load(context, id)
    }

    private fun hardwareKeyboard(context: Context): Boolean {
        val config = context.resources.configuration
        return config.hardKeyboardHidden ==
            android.content.res.Configuration.HARDKEYBOARDHIDDEN_NO &&
            config.keyboard != android.content.res.Configuration.KEYBOARD_NOKEYS
    }

    /** 模式 → schema 槽位；外挂不覆盖该模式时 null。modes 是输入模式名
     *  （pinyin/double-pinyin），槽位是方案名（pinyin/ziranma/...）。 */
    private fun slotFor(mode: InputMode, dpScheme: String?): String? = when (mode) {
        InputMode.PINYIN -> "pinyin"
        InputMode.DOUBLE_PINYIN -> dpScheme
        else -> null // 英文直出没有引擎 schema
    }

    /** 按模式与双拼方案取派生 schema；外挂未启用/不覆盖该模式时 null。 */
    fun schemaId(context: Context, mode: InputMode, dpScheme: String?): String? {
        val addon = active(context) ?: return null
        if (mode.wireName !in addon.modes) return null
        return addon.schemas[slotFor(mode, dpScheme ?: DoublePinyinScheme.resolve(context))]
    }

    /** 按会话实际使用的 schema 反查外挂（hello 与硬件键让位用）。 */
    fun forSchema(context: Context, sessionSchema: String?): Addon? {
        val schema = sessionSchema ?: return null
        return active(context)?.takeIf { schema in it.schemas.values }
    }

    /** 进程内记住的外挂 schema id 集合：硬件键桥每键一次判定，不能再
     *  走文件加载。会话用到的外挂 schema 必然先经过 [load]（EngineFactory
     *  与会话切换），因此这里不会漏。 */
    @Volatile
    private var schemaIds: Set<String> = emptySet()

    fun isAddonSchema(sessionSchema: String?): Boolean =
        sessionSchema != null && sessionSchema in schemaIds

    /** 键面数据：只有会话真的建在该外挂的 schema 上才下发。会话回落
     *  26 键（安装失败/降级/硬键盘）时这里同时返回 null——键面与引擎
     *  只能有一个真相，不再各自读一遍文件系统。 */
    fun helloForSession(
        context: Context,
        mode: InputMode,
        dpScheme: String?,
        sessionSchema: String?,
    ): JSONObject? {
        val addon = forSchema(context, sessionSchema) ?: return null
        if (mode.wireName !in addon.modes) return null
        val want = addon.schemas[slotFor(mode, dpScheme ?: DoublePinyinScheme.resolve(context))]
        if (want == null || want != sessionSchema) return null
        return JSONObject()
            .put("id", addon.id)
            .put("version", addon.version)
            .put("modes", JSONArray(addon.modes))
            .put("rows", addon.rows)
    }

    /** 进程内缓存：hello、每次引擎事件、每枚硬键都要判定外挂归属，
     *  不能每次都读盘解析 JSON。APK 升级/换策略走新进程；filesDir 外部
     *  替换在下次进程生效。 */
    @Volatile
    private var memo: Addon? = null

    fun load(context: Context, id: String): Addon? {
        memo?.takeIf { it.id == id }?.let { return it }
        val addon = runCatching {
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
        }.getOrNull() ?: return null
        schemaIds = schemaIds + addon.schemas.values
        memo = addon
        return addon
    }

    /** 把外挂 schema 落到 librime 能解析的位置；重复调用幂等。
     *  串行化：hello（主线程）与引擎创建（后台）可能并发进来，共用
     *  `<name>.tmp` 临时文件，不加锁会互相踩。 */
    @Synchronized
    fun ensureInstalled(context: Context, addon: Addon): Boolean = runCatching {
        val user = File(context.filesDir, "rime-user").apply { mkdirs() }
        val build = File(user, "build").apply { mkdirs() }
        val entries = addon.manifest.optJSONArray("schemas") ?: return false
        // manifest 的 slot→id 必须与 layout 完全一致：空表或缺槽会让
        // 安装循环零次通过，建出指向不存在文件的空壳会话。
        if (entries.length() == 0) return false
        val declared = LinkedHashMap<String, String>()
        for (i in 0 until entries.length()) {
            val entry = entries.getJSONObject(i)
            declared[entry.getString("slot")] = entry.getString("id")
        }
        // 重复 slot 会在 map 里被静默覆盖，长度先对一遍。
        if (declared.size != entries.length() || declared != addon.schemas) return false
        // 设备端替换的外挂必须声明与随包相同的基底 table 哈希：prism 的
        // 音节编号绑死这份 table，外部自洽哈希不能让错位产物过关。
        val assetTableSha = JSONObject(
            context.assets.open("$ASSET_ROOT/${addon.id}/manifest.json")
                .use { it.readBytes().decodeToString() },
        ).optString("tableSha256")
        if (assetTableSha.isEmpty() ||
            addon.manifest.optString("tableSha256") != assetTableSha
        ) {
            return false
        }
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
            // 没有哈希就不叫「可校验产物」：外部策略也必须带 SHA。
            if (schemaHash.isEmpty() || prismHash.isEmpty()) return false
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
        // rename 前复核写入字节：半截/零字节 tmp 不能替换正式文件。
        if (!tmp.isFile || tmp.length() != src.length()) {
            tmp.delete()
            return false
        }
        if (expectedSha.isNotEmpty() && sha256(tmp) != expectedSha) {
            tmp.delete()
            return false
        }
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
        dst.mkdirs()
        val layoutBytes = context.assets.open("$ASSET_ROOT/$id/layout.json").use { it.readBytes() }
        val manifestBytes = context.assets.open("$ASSET_ROOT/$id/manifest.json").use { it.readBytes() }
        // seed 标记按「APK 里的元数据字节哈希」命名：同一版 assets 已经种过
        // 就尊重 filesDir 现状（外部替换的 layout/manifest 不会被每次加载
        // 覆盖——这是「可加载策略」的落点）；APK 升级后 seed 哈希变化才重种。
        val seed = File(dst, ".seed-" + sha256(layoutBytes + manifestBytes))
        val assetManifest = JSONObject(manifestBytes.decodeToString())
        val schemaIds = assetManifest.optJSONArray("schemas")?.let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it).getString("id") }
        } ?: emptyList()
        // 缺件自愈：标记只说明「种过」，物化目录被清掉/写坏一个 prism 时
        // 不能拿标记当免检——布局/清单/每个产物都要在且非空，缺哪个补哪个。
        val intact = seed.isFile &&
            listOf("layout.json", "manifest.json").all { File(dst, it).length() > 0 } &&
            schemaIds.all { id ->
                File(dst, "schemas/$id.schema.yaml").length() > 0 &&
                    File(dst, "schemas/$id.prism.bin").length() > 0
            }
        if (intact) return dst
        // 重种前清掉旧版本标记：A→B→A 时残留的 .seed-A 不能给 B 版内容
        // 背书（APK 回退后 filesDir 里可能还是上一版的文件）。
        dst.listFiles { f -> f.isFile && f.name.startsWith(".seed-") }
            ?.forEach { it.delete() }
        File(dst, "layout.json").writeBytes(layoutBytes)
        File(dst, "manifest.json").writeBytes(manifestBytes)
        val schemasDir = File(dst, "schemas").apply { mkdirs() }
        for (schemaId in schemaIds) {
            for (suffix in listOf("schema.yaml", "prism.bin")) {
                val name = "$schemaId.$suffix"
                context.assets.open("$ASSET_ROOT/$id/schemas/$name").use { input ->
                    File(schemasDir, name).outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
        seed.writeText("")
        return dst
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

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
