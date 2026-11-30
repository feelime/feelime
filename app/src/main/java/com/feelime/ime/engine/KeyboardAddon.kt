package com.feelime.ime.engine

import android.content.Context
import android.util.Base64
import java.io.File
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject

/**
 * 可加载键盘包：一个 zip 只装一块键盘（14 键全拼、14 键双拼各是独立包）。
 *
 * 包内结构：
 *   v1 manifest.json   包身份、输入模式、每个方案的 schema/prism 与哈希
 *   v2 manifest.json   直出动作布局（只有 layout.json）
 *   v3 manifest.json   声明式分组（只有 layout.json；schema/prism 由
 *                      DeclarativeKeyboard 在设备端按当前词库生成）
 *   layout.json        键行/分组（键面由它渲染）
 *   manifest.sig       可选，Ed25519 签名（只提醒，不强制）
 *
 * 安装后的包落在 filesDir/keyboard-addons/packages/<id>/<versionCode>/，
 * registry.json 记录已装版本与归属；schema 落 rime-user/build（librime 的
 * staging 解析链），文件名按「包 id 哈希 + 版本 + 方案」命名，互不覆盖。
 */
data class KeyboardVariant(
    val scheme: String,
    val schemaId: String,
    val schemaFile: String,
    val prismFile: String,
    val schemaSha256: String,
    val prismSha256: String,
    /** 生成该 prism 时配套的 luna_pinyin.table.bin 哈希；应用升级换表后
     *  旧 prism 的音节编号会错配，必须据此判不可用。 */
    val baseTableSha: String = "",
    /** true = 直接引用随包编译好的 schema/prism，包里不带引擎产物。
     *  AI 生成的拼音/双拼键盘只改键面，不需要在设备端再编译词库。 */
    val builtin: Boolean = false,
    /** v3 声明式包的 base schema（luna_pinyin / double_pinyin_*）：
     *  schema/prism 由设备按当前 table 生成，包里只有分组。 */
    val baseSchema: String = "",
)

data class InstalledKeyboard(
    val id: String,
    val versionCode: Int,
    val versionName: String,
    val nameZh: String,
    val nameEn: String,
    val shortZh: String,
    val shortEn: String,
    val inputMode: InputMode,
    val variants: LinkedHashMap<String, KeyboardVariant>,
    val rows: JSONArray,
    /** 1 = 引擎分组键盘（schema/prism），2 = 直出布局（无引擎产物）。 */
    val formatVersion: Int = 1,
    /** 分组键上滑/长按的字面候选（raw key = 代表字母）。 */
    val alts: Map<String, String> = emptyMap(),
    val keyOptions: JSONObject = JSONObject(),
    val dir: File,
    val source: String,
    val signature: String,
    val installedAt: Long,
    /** manifest 的内容哈希：同 versionCode 重装改内容时，会话配置比较
     *  要能看见变化（否则新键面配旧引擎）。 */
    val contentSha: String = "",
)

class AddonException(val code: String, message: String) : Exception(message)

object KeyboardAddonStore {
    private const val ROOT = "keyboard-addons"
    private const val REGISTRY = "registry.json"
    private const val ROOT_ASSET = "keyboard-addons/bundled"
    private const val MAX_PACKAGE_BYTES = 32L * 1024 * 1024
    private const val MAX_EXPANDED_BYTES = 64L * 1024 * 1024
    private const val MAX_ENTRY_BYTES = 32L * 1024 * 1024
    private const val MAX_ENTRIES = 128
    private const val MAX_MANIFEST_BYTES = 512L * 1024
    /** v2 直出包：布局只有文字与动作，规格上远小于 v1 的引擎产物。 */
    private const val MAX_V2_PACKAGE_BYTES = 128L * 1024
    private const val MAX_V2_LAYOUT_BYTES = 64L * 1024
    const val DELETED_PREF = "deleted_addon_ids"
    /** AI 键面草稿引用的随包引擎方案；与 DoublePinyinScheme 的资产名一致。 */
    private val BUILTIN_SCHEMAS = mapOf(
        "pinyin" to "luna_pinyin",
        "ziranma" to "ziranma_double_pinyin",
        "flypy" to "double_pinyin_flypy",
        "sogou" to "double_pinyin_sogou",
        "ziguang" to "double_pinyin_ziguang",
    )
    private val lock = Any()

    @Volatile
    private var cache: List<InstalledKeyboard>? = null

    fun installed(context: Context): List<InstalledKeyboard> {
        cache?.let { return it }
        return synchronized(lock) {
            cache ?: readRegistry(context).also { cache = it }
        }
    }

    fun find(context: Context, id: String): InstalledKeyboard? =
        installed(context).firstOrNull { it.id == id }

    /** 签名警告要先把包 id 显示给用户；此时还没进入安装事务。 */
    fun peekId(zip: File): String? = peekManifest(zip)?.optString("id")
        ?.takeIf { it.isNotEmpty() }

    /** Same bounded manifest read, for the overwrite confirmation copy. */
    fun peekVersionName(zip: File): String = peekManifest(zip)
        ?.optString("versionName").orEmpty()

    private fun peekManifest(zip: File): JSONObject? = runCatching {
        ZipFile(zip).use { zf ->
            val entry = zf.getEntry("manifest.json") ?: return null
            if (entry.size > MAX_MANIFEST_BYTES) return null
            JSONObject(zf.getInputStream(entry).use {
                readBounded(it, MAX_MANIFEST_BYTES.toLong(), "manifest.json").decodeToString()
            })
        }
    }.getOrNull()

    fun deletedIds(context: Context): Set<String> =
        context.getSharedPreferences("feelime_keyboard", Context.MODE_PRIVATE)
            .getString(DELETED_PREF, null)
            ?.let { raw -> runCatching { JSONArray(raw) }.getOrNull() }
            ?.let { arr -> (0 until arr.length()).mapNotNull { arr.optString(it, "") }.filter { it.isNotEmpty() } }
            ?.toSet()
            ?: emptySet()

    private fun markDeleted(context: Context, id: String) {
        val prefs = context.getSharedPreferences("feelime_keyboard", Context.MODE_PRIVATE)
        val ids = deletedIds(context) + id
        prefs.edit().putString(DELETED_PREF, JSONArray(ids.toList()).toString()).commit()
    }

    /** 随包 demo：未安装且未被用户删除过的包，走同一安装器。返回本次装上的 id。 */
    @Synchronized
    fun ensureBundled(context: Context): List<String> {
        val packages = bundledIndex(context) ?: return emptyList()
        val done = mutableListOf<String>()
        val deleted = deletedIds(context)
        for (i in 0 until packages.length()) {
            val entry = packages.optJSONObject(i) ?: continue
            val id = entry.optString("id")
            val version = entry.optInt("versionCode", 0)
            if (id.isEmpty() || version < 1 || id in deleted) continue
            val installedVersion = find(context, id)?.versionCode ?: 0
            if (installedVersion >= version) continue
            if (installBundledEntry(context, entry)) done += id
        }
        return done
    }

    private fun bundledIndex(context: Context): JSONArray? = runCatching {
        context.assets.open("$ROOT_ASSET/index.json").use {
            JSONObject(it.readBytes().decodeToString())
        }
    }.getOrNull()?.optJSONArray("packages")

    /** Install one bundled entry. Returns true on success. Only the first
     *  install enables the menu entry: an automatic version upgrade must not
     *  resurrect a keyboard the user turned off. */
    private fun installBundledEntry(context: Context, entry: JSONObject): Boolean {
        val id = entry.optString("id")
        val version = entry.optInt("versionCode", 0)
        val zipName = entry.optString("zip")
        val expected = entry.optString("sha256")
        if (id.isEmpty() || version < 1 || zipName.isEmpty() || expected.isEmpty()) return false
        val firstInstall = find(context, id) == null
        val tmp = File(context.cacheDir, "kb-addon-$id.zip")
        return runCatching {
            context.assets.open("$ROOT_ASSET/$zipName").use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            if (sha256(tmp) != expected) {
                throw AddonException("SHA_MISMATCH", "bundled $id failed its index hash")
            }
            install(context, tmp, source = "bundled")
            if (firstInstall) {
                com.feelime.ime.KeyboardSelectionStore.appendEnabled(context, "addon:$id")
            }
            true
        }.onFailure {
            com.feelime.ime.Diagnostics.log("addon", "bundled install failed id=$id ${it.message}")
        }.getOrDefault(false).also { tmp.delete() }
    }

    /**
     * 安装/更新一个 zip。校验、解压、schema 部署、registry 提交是同一事务：
     * 任一步失败都不动已安装版本。
     */
    /** 用户删除过随包键盘后想装回来：逐包安装成功后只清该包的
     *  tombstone（部分失败不留假成功），安装即启用、不切换。 */
    @Synchronized
    fun restoreBundled(context: Context): List<String> {
        val packages = bundledIndex(context) ?: return emptyList()
        val done = mutableListOf<String>()
        val deleted = deletedIds(context)
        for (i in 0 until packages.length()) {
            val entry = packages.optJSONObject(i) ?: continue
            val id = entry.optString("id")
            if (id.isEmpty() || id !in deleted) continue
            if (!installBundledEntry(context, entry)) continue
            val remaining = deletedIds(context) - id
            context.getSharedPreferences("feelime_keyboard", Context.MODE_PRIVATE)
                .edit()
                .putString(DELETED_PREF, JSONArray(remaining.toList()).toString())
                .commit()
            done += id
        }
        // Non-deleted packages that are simply missing still seed normally.
        done += ensureBundled(context).filter { it !in done }
        return done
    }

    @Synchronized
    fun install(
        context: Context,
        zip: File,
        source: String,
        acceptInvalidSignature: Boolean = false,
    ): InstalledKeyboard {
        if (!zip.isFile || zip.length() <= 0) {
            throw AddonException("MISSING", "package file is missing")
        }
        if (zip.length() > MAX_PACKAGE_BYTES) {
            throw AddonException("TOO_LARGE", "package exceeds the size limit")
        }
        // v2 包更小：先按 manifest 格式在安装入口就拒绝超大文件，
        // 不必等解压后才失败。
        if (peekManifest(zip)?.optInt("formatVersion", 1) == DirectKeyboardLayout.FORMAT_VERSION &&
            zip.length() > MAX_V2_PACKAGE_BYTES
        ) {
            throw AddonException("TOO_LARGE", "direct layout package exceeds 128 KiB")
        }
        val root = File(context.filesDir, ROOT).apply { mkdirs() }
        val staging = File(root, ".staging-" + System.nanoTime())
        var installedDir: File? = null
        try {
            val verified = verify(context, zip, staging)
            // schema 文件名按包+版本命名；仍显式拒绝跨包撞名（恶意包可
            // 伪造 schemaId 覆盖别的包部署的文件，删除时再连锁破坏）。
            // builtin 方案是随包共享产物，不参与包间归属冲突。
            val claimed = deployedSchemaIds(verified)
            val clash = installed(context).firstOrNull { other ->
                other.id != verified.id && deployedSchemaIds(other).any { it in claimed }
            }
            if (clash != null) {
                throw AddonException(
                    "SCHEMA_CONFLICT", "schema id is already owned by ${clash.id}")
            }
            if (verified.signature == "invalid" && !acceptInvalidSignature) {
                throw AddonException("SIGNATURE_INVALID", "package signature does not verify")
            }
            val previous = find(context, verified.id)
            val pkgDir = File(root, "packages/${safeId(verified.id)}/${verified.versionCode}")
            pkgDir.parentFile?.mkdirs()
            // 同版本重装：旧目录先改名备份，新版本部署+registry 提交全部
            // 成功后才删；失败恢复旧目录，registry 与磁盘不脱节。
            val backup = File(root, ".backup-" + System.nanoTime())
            val hadOld = pkgDir.exists() && pkgDir.renameTo(backup)
            try {
                if (!staging.renameTo(pkgDir)) {
                    staging.copyRecursively(pkgDir, overwrite = true)
                    staging.deleteRecursively()
                }
                installedDir = pkgDir
                val installed = verified.copy(dir = pkgDir, source = source)
                deploy(context, installed)
                commitRegistry(context, installed)
            } catch (error: Throwable) {
                pkgDir.deleteRecursively()
                if (hadOld) backup.renameTo(pkgDir)
                // 新包可能已覆盖同版本 schema 部署文件；恢复旧包时把
                // 部署也写回旧内容，避免 registry 与 build 目录脱节。
                if (previous == null && verified.formatVersion ==
                    DeclarativeKeyboard.FORMAT_VERSION
                ) {
                    DeclarativeKeyboard.delete(context, verified)
                }
                previous?.let { runCatching { deploy(context, it) } }
                throw error
            }
            backup.deleteRecursively()
            // 旧版本部署的 schema/prism 不再被新 registry 引用，回收；
            // 否则升级多次后 build 目录无限积累旧文件。
            previous?.variants?.values
                ?.filter { !it.builtin }
                ?.map { it.schemaId }
                ?.filter { oldId -> verified.variants.values.none { it.schemaId == oldId } }
                ?.forEach { oldId ->
                    File(context.filesDir, "rime-user/build/$oldId.schema.yaml").delete()
                    File(context.filesDir, "rime-user/build/$oldId.prism.bin").delete()
                }
            // v3 的产物名带版本号：换代成功后回收旧版本生成物；同版本
            // 重装沿用同名文件，deploy 已覆盖，不能再删。
            previous?.takeIf {
                it.formatVersion == DeclarativeKeyboard.FORMAT_VERSION &&
                    it.versionCode != verified.versionCode
            }?.let { DeclarativeKeyboard.delete(context, it) }
            // 旧版本目录（不同 versionCode）不再被 registry 引用，回收。
            pkgDir.parentFile?.listFiles()?.forEach {
                if (it != pkgDir && it.isDirectory) it.deleteRecursively()
            }
            cache = null
            // 新键盘的字面码副本（自造词/英文词按布局投影）要立刻存在，
            // 否则首次选用会话打不出这些词，得等下次重启/改词才补。
            CustomPhraseStore.refresh(context)
            return verified.copy(dir = pkgDir, source = source)
        } catch (error: Throwable) {
            staging.deleteRecursively()
            throw error
        }
    }

    @Synchronized
    fun delete(context: Context, id: String): Boolean {
        val addon = find(context, id) ?: return false
        val root = File(context.filesDir, ROOT)
        val entries = readRegistry(context).filterNot { it.id == id }
        writeRegistry(context, entries)
        // 只删本包自己声明的部署文件（schema id 已按包+版本命名）。
        val build = File(context.filesDir, "rime-user/build")
        if (addon.formatVersion == DeclarativeKeyboard.FORMAT_VERSION) {
            DeclarativeKeyboard.delete(context, addon)
        } else {
            for (variant in addon.variants.values) {
                if (variant.builtin) continue
                File(build, "${variant.schemaId}.schema.yaml").delete()
                File(build, "${variant.schemaId}.prism.bin").delete()
            }
        }
        File(root, "packages/${safeId(id)}").deleteRecursively()
        markDeleted(context, id)
        cache = null
        // 回收该键盘布局的字面码副本（其余键盘的表不动）。
        CustomPhraseStore.refresh(context)
        return true
    }

    /** schema/prism 落到 librime 的 staging（rime-user/build）；幂等。
     *  v3 返回本次现场生成是否成功（引擎数据未就绪时 false，调用方
     *  应拒绝切换而不是建一个没有 prism 的会话）。 */
    fun ensureDeployed(
        context: Context,
        addon: InstalledKeyboard,
        scheme: String? = null,
    ): Boolean = synchronized(this) {
        runCatching {
            if (addon.formatVersion == DeclarativeKeyboard.FORMAT_VERSION) {
                // 只生成当前会话要用的方案；其他方案等用户切到时再算。
                DeclarativeKeyboard.ensure(
                    context, addon, scheme?.let { setOf(it) },
                )
            } else {
                deploy(context, addon)
                true
            }
        }.getOrDefault(false)
    }

    fun schemaFor(addon: InstalledKeyboard, scheme: String?): KeyboardVariant? =
        when (addon.inputMode) {
            InputMode.PINYIN -> addon.variants["pinyin"]
            InputMode.DOUBLE_PINYIN -> scheme?.let { addon.variants[it] }
            InputMode.T9 -> addon.variants["t9"]
            else -> null
        }

    /** 该 variant 在实际会话里使用的 schema id（v3 由包+版本+方案推导）。 */
    fun sessionSchemaId(addon: InstalledKeyboard, variant: KeyboardVariant): String =
        if (addon.formatVersion == DeclarativeKeyboard.FORMAT_VERSION) {
            DeclarativeKeyboard.schemaId(addon, variant.scheme)
        } else {
            variant.schemaId
        }

    fun ownsSchema(addon: InstalledKeyboard, schemaId: String?): Boolean =
        DeclarativeKeyboard.ownsSchema(addon, schemaId)

    /** 该包会占用的部署名（v3 现场生成的也按包+版本+方案推导）。 */
    private fun deployedSchemaIds(addon: InstalledKeyboard): List<String> =
        if (addon.formatVersion == DeclarativeKeyboard.FORMAT_VERSION) {
            addon.variants.keys.map { DeclarativeKeyboard.schemaId(addon, it) }
        } else {
            addon.variants.values.filter { !it.builtin }.map { it.schemaId }
                .filter { it.isNotEmpty() }
        }

    private fun deploy(context: Context, addon: InstalledKeyboard) {
        // v3 安装时不动引擎产物：用户真正选用这块键盘时才生成 prism，
        // 装而不用（含随包 demo 的自动安装）不占启动时间。
        if (addon.formatVersion == DeclarativeKeyboard.FORMAT_VERSION) return
        val build = File(context.filesDir, "rime-user/build").apply { mkdirs() }
        for (variant in addon.variants.values) {
            if (variant.builtin) continue
            copyVerified(
                File(addon.dir, variant.schemaFile),
                File(build, "${variant.schemaId}.schema.yaml"),
                variant.schemaSha256,
            )
            copyVerified(
                File(addon.dir, variant.prismFile),
                File(build, "${variant.schemaId}.prism.bin"),
                variant.prismSha256,
            )
        }
    }

    private fun copyVerified(src: File, dst: File, expectedSha: String) {
        if (!src.isFile || sha256(src) != expectedSha) {
            throw AddonException("CORRUPT", "payload ${src.name} does not match its hash")
        }
        if (dst.isFile && dst.length() == src.length() && sha256(dst) == expectedSha) return
        val tmp = File(dst.parentFile, dst.name + ".tmp")
        src.copyTo(tmp, overwrite = true)
        if (sha256(tmp) != expectedSha || !tmp.renameTo(dst)) {
            tmp.delete()
            throw AddonException("DEPLOY_FAILED", "cannot deploy ${dst.name}")
        }
    }

    // ---- registry ----

    private fun registryFile(context: Context) = File(context.filesDir, "$ROOT/$REGISTRY")

    private fun readRegistry(context: Context): List<InstalledKeyboard> {
        val file = registryFile(context)
        if (!file.isFile) return emptyList()
        val root = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return emptyList()
        val packages = root.optJSONArray("packages") ?: return emptyList()
        val result = mutableListOf<InstalledKeyboard>()
        for (i in 0 until packages.length()) {
            val item = packages.optJSONObject(i) ?: continue
            val id = item.optString("id")
            val version = item.optInt("versionCode", 0)
            val relDir = item.optString("dir")
            val dir = File(context.filesDir, "$ROOT/$relDir")
            if (id.isEmpty() || version < 1 || !dir.isDirectory) continue
            val mode = com.feelime.ime.InputModeBridge.fromWire(item.optString("inputMode")) ?: continue
            val formatVersion = item.optInt("formatVersion", 1)
            if (formatVersion !in setOf(1, 2, DeclarativeKeyboard.FORMAT_VERSION)) continue
            val variantsJson = item.optJSONObject("variants") ?: JSONObject()
            val variants = LinkedHashMap<String, KeyboardVariant>()
            variantsJson.keys().forEach { scheme ->
                val v = variantsJson.optJSONObject(scheme) ?: return@forEach
                variants[scheme] = KeyboardVariant(
                    scheme = scheme,
                    schemaId = v.optString("schemaId"),
                    schemaFile = v.optString("schema"),
                    prismFile = v.optString("prism"),
                    schemaSha256 = v.optString("schemaSha256"),
                    prismSha256 = v.optString("prismSha256"),
                    baseTableSha = v.optString("baseTableSha"),
                    builtin = v.optBoolean("builtin", false),
                    baseSchema = v.optString("baseSchema"),
                )
            }
            val rows = item.optJSONArray("rows") ?: continue
            result += InstalledKeyboard(
                id = id,
                versionCode = version,
                versionName = item.optString("versionName"),
                nameZh = item.optJSONObject("name")?.optString("zh").orEmpty(),
                nameEn = item.optJSONObject("name")?.optString("en").orEmpty(),
                shortZh = item.optJSONObject("short")?.optString("zh").orEmpty(),
                shortEn = item.optJSONObject("short")?.optString("en").orEmpty(),
                inputMode = mode,
                variants = variants,
                rows = rows,
                formatVersion = formatVersion,
                alts = item.optJSONObject("alts")?.let { obj ->
                    obj.keys().asSequence().associateWith { obj.optString(it) }
                        .filterValues { it.isNotEmpty() }
                } ?: emptyMap(),
                keyOptions = item.optJSONObject("keyOptions") ?: JSONObject(),
                dir = dir,
                source = item.optString("source"),
                signature = item.optString("signature", "none"),
                installedAt = item.optLong("installedAt"),
                contentSha = item.optString("contentSha"),
            )
        }
        return result
    }

    private fun commitRegistry(context: Context, addon: InstalledKeyboard) {
        val entries = readRegistry(context).filterNot { it.id == addon.id } + addon
        writeRegistry(context, entries)
    }

    private fun writeRegistry(context: Context, entries: List<InstalledKeyboard>) {
        val root = File(context.filesDir, ROOT).apply { mkdirs() }
        val packages = JSONArray()
        for (addon in entries.sortedBy { it.id }) {
            val variants = JSONObject()
            for ((scheme, v) in addon.variants) {
                variants.put(
                    scheme,
                    JSONObject()
                        .put("schemaId", v.schemaId)
                        .put("schema", v.schemaFile)
                        .put("prism", v.prismFile)
                        .put("schemaSha256", v.schemaSha256)
                        .put("prismSha256", v.prismSha256)
                        .put("baseTableSha", v.baseTableSha)
                        .apply { if (v.baseSchema.isNotEmpty()) put("baseSchema", v.baseSchema) }
                        .apply { if (v.builtin) put("builtin", true) },
                )
            }
            packages.put(
                JSONObject()
                    .put("id", addon.id)
                    .put("versionCode", addon.versionCode)
                    .put("versionName", addon.versionName)
                    .put("name", JSONObject().put("zh", addon.nameZh).put("en", addon.nameEn))
                    .put("short", JSONObject().put("zh", addon.shortZh).put("en", addon.shortEn))
                    .put("inputMode", addon.inputMode.wireName)
                    .put("formatVersion", addon.formatVersion)
                    .put("variants", variants)
                    .put("rows", addon.rows)
                    .put("alts", JSONObject(addon.alts as Map<*, *>))
                    .put("keyOptions", addon.keyOptions)
                    .put("dir", "packages/${safeId(addon.id)}/${addon.versionCode}")
                    .put("source", addon.source)
                    .put("signature", addon.signature)
                    .put("installedAt", addon.installedAt)
                    .put("contentSha", addon.contentSha),
            )
        }
        val tmp = File(root, "$REGISTRY.tmp")
        tmp.writeText(JSONObject().put("formatVersion", 1).put("packages", packages).toString(2))
        if (!tmp.renameTo(registryFile(context))) {
            tmp.delete()
            throw AddonException("REGISTRY_FAILED", "cannot commit the keyboard registry")
        }
    }

    private fun safeId(id: String): String = sha256(id.toByteArray()).take(16)

    // ---- verification ----

    /** 只验证不提交：Agent 导出前先跑一遍与安装器完全相同的判定。 */
    fun validate(context: Context, zip: File): InstalledKeyboard {
        val staging = File(context.cacheDir, ".kb-validate-" + System.nanoTime())
        return try {
            verify(context, zip, staging)
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun verify(context: Context, zip: File, staging: File): InstalledKeyboard {
        ZipFile(zip).use { zf ->
            val entries = zf.entries().toList()
            if (entries.isEmpty() || entries.size > MAX_ENTRIES) {
                throw AddonException("BAD_ARCHIVE", "unexpected entry count")
            }
            var expanded = 0L
            val byName = HashMap<String, java.util.zip.ZipEntry>()
            for (entry in entries) {
                val name = entry.name
                if (entry.isDirectory) throw AddonException("BAD_ARCHIVE", "directory entry $name")
                validatePath(name)
                if (byName.put(name, entry) != null) {
                    throw AddonException("BAD_ARCHIVE", "duplicate entry $name")
                }
                expanded += entry.size.coerceAtLeast(0)
                if (entry.size > MAX_ENTRY_BYTES || expanded > MAX_EXPANDED_BYTES) {
                    throw AddonException("TOO_LARGE", "expanded package is too large")
                }
            }
            val manifestEntry = byName["manifest.json"]
                ?: throw AddonException("BAD_ARCHIVE", "manifest.json is missing")
            if (manifestEntry.size > MAX_MANIFEST_BYTES) {
                throw AddonException("TOO_LARGE", "manifest.json is too large")
            }
            // entry.size 来自 zip 头，可被伪造（实际解压远超声明）：
            // manifest 必须按实际流量限量读取。
            val manifestBytes = zf.getInputStream(manifestEntry).use {
                readBounded(it, MAX_MANIFEST_BYTES.toLong(), "manifest.json")
            }
            val manifest = runCatching { StrictJson.parseObject(manifestBytes) }
                .getOrElse { throw AddonException("BAD_MANIFEST", "manifest.json is invalid") }
            val formatVersion = validateManifest(manifest)
            if (formatVersion == DirectKeyboardLayout.FORMAT_VERSION) {
                if (zip.length() > MAX_V2_PACKAGE_BYTES) {
                    throw AddonException("TOO_LARGE", "direct layout package exceeds 128 KiB")
                }
                val layoutEntry = byName["layout.json"]
                    ?: throw AddonException("BAD_ARCHIVE", "layout.json is missing")
                if (layoutEntry.size > MAX_V2_LAYOUT_BYTES) {
                    throw AddonException("TOO_LARGE", "layout.json exceeds 64 KiB")
                }
            }

            val id = manifest.getString("id")
            val inputMode = com.feelime.ime.InputModeBridge.fromWire(manifest.getString("inputMode"))
                ?: throw AddonException("BAD_MANIFEST", "unsupported inputMode")
            val versionCode = manifest.getInt("versionCode")
            val files = manifest.getJSONArray("files")
            val expected = LinkedHashMap<String, JSONObject>()
            for (i in 0 until files.length()) {
                val item = files.getJSONObject(i)
                val path = item.getString("path")
                validatePath(path)
                if (expected.put(path, item) != null) {
                    throw AddonException("BAD_MANIFEST", "duplicate payload $path")
                }
                if (path == "manifest.json" || path == "manifest.sig") {
                    throw AddonException("BAD_MANIFEST", "manifest files must not list themselves")
                }
            }
            val variants = LinkedHashMap<String, KeyboardVariant>()
            if (formatVersion == DeclarativeKeyboard.FORMAT_VERSION) {
                if (expected.keys != setOf("layout.json")) {
                    throw AddonException(
                        "BAD_ARCHIVE", "declarative keyboard must carry only layout.json")
                }
                val variantList = manifest.getJSONArray("variants")
                if (variantList.length() == 0) throw AddonException("BAD_MANIFEST", "no variants")
                val allowed = when (inputMode) {
                    InputMode.PINYIN -> setOf("pinyin")
                    InputMode.DOUBLE_PINYIN -> setOf("ziranma", "flypy", "sogou", "ziguang")
                    else -> throw AddonException("BAD_MANIFEST", "unsupported keyboard mode")
                }
                for (i in 0 until variantList.length()) {
                    val item = variantList.getJSONObject(i)
                    val scheme = item.getString("scheme")
                    if (scheme !in allowed || variants.containsKey(scheme)) {
                        throw AddonException("BAD_MANIFEST", "unsupported scheme $scheme")
                    }
                    val base = item.getString("base")
                    if (base != DeclarativeKeyboard.baseFor(inputMode, scheme)) {
                        throw AddonException("BAD_MANIFEST", "base schema does not match $scheme")
                    }
                    variants[scheme] = KeyboardVariant(
                        scheme = scheme,
                        schemaId = "",
                        schemaFile = "",
                        prismFile = "",
                        schemaSha256 = "",
                        prismSha256 = "",
                        baseSchema = base,
                    )
                }
                if (inputMode == InputMode.PINYIN && variants.keys != setOf("pinyin")) {
                    throw AddonException("BAD_MANIFEST", "pinyin package must declare the pinyin variant")
                }
            } else if (formatVersion == 1) {
                val variantList = manifest.getJSONArray("variants")
                if (variantList.length() == 0) throw AddonException("BAD_MANIFEST", "no variants")
                val tableSha = assetTableSha(context)
                val seenSchemaIds = HashSet<String>()
                for (i in 0 until variantList.length()) {
                    val item = variantList.getJSONObject(i)
                    val scheme = item.getString("scheme")
                    if (variants.containsKey(scheme)) {
                        throw AddonException("BAD_MANIFEST", "duplicate scheme $scheme")
                    }
                    val schemaId = item.getString("schemaId")
                    if (item.optBoolean("builtin", false)) {
                        // 只允许引用随包方案；键面布局随包，引擎产物不重复发行。
                        val allowed = when (inputMode) {
                            InputMode.PINYIN -> mapOf("pinyin" to "luna_pinyin")
                            InputMode.DOUBLE_PINYIN -> BUILTIN_SCHEMAS - "pinyin"
                            InputMode.T9 -> mapOf(
                                "t9" to com.feelime.ime.engine.FuzzyPinyin.T9_STRICT_SCHEMA_ID,
                            )
                            else -> emptyMap()
                        }
                        if (allowed[scheme] != schemaId) {
                            throw AddonException(
                                "BAD_MANIFEST", "builtin variant $scheme/$schemaId is not supported")
                        }
                        variants[scheme] = KeyboardVariant(
                            scheme = scheme,
                            schemaId = schemaId,
                            schemaFile = "",
                            prismFile = "",
                            schemaSha256 = "",
                            prismSha256 = "",
                            baseTableSha = "",
                            builtin = true,
                        )
                        continue
                    }
                    // schema 文件名同时是部署/删除的作用域：必须由包 id、
                    // 版本与方案推导，否则外部包可声明 luna_pinyin 或带
                    // 路径的 id 覆盖别人的部署文件。
                    val expectedSchemaId = "kb_" + sha256(id.toByteArray()).take(10) +
                        "_v" + versionCode + "_" + scheme
                    if (schemaId != expectedSchemaId) {
                        throw AddonException(
                            "BAD_MANIFEST", "schemaId must be $expectedSchemaId")
                    }
                    if (!seenSchemaIds.add(schemaId)) {
                        throw AddonException("BAD_MANIFEST", "duplicate schemaId $schemaId")
                    }
                    val schemaPath = item.getString("schema")
                    val prismPath = item.getString("prism")
                    for (path in listOf(schemaPath, prismPath)) {
                        if (!expected.containsKey(path)) {
                            throw AddonException("BAD_MANIFEST", "variant payload $path is not declared")
                        }
                    }
                    if (item.optString("baseTableSha256") != tableSha) {
                        throw AddonException("TABLE_MISMATCH", "package targets a different dictionary table")
                    }
                    variants[scheme] = KeyboardVariant(
                        scheme = scheme,
                        schemaId = item.getString("schemaId"),
                        schemaFile = schemaPath,
                        prismFile = prismPath,
                        schemaSha256 = expected.getValue(schemaPath).getString("sha256"),
                        prismSha256 = expected.getValue(prismPath).getString("sha256"),
                        baseTableSha = tableSha,
                    )
                }
                if (inputMode == InputMode.PINYIN && variants.keys != setOf("pinyin")) {
                    throw AddonException("BAD_MANIFEST", "pinyin package must declare the pinyin variant")
                }
                if (inputMode == InputMode.T9 && variants.keys != setOf("t9")) {
                    throw AddonException("BAD_MANIFEST", "T9 package must declare only the t9 variant")
                }
                if (inputMode !in setOf(InputMode.PINYIN, InputMode.DOUBLE_PINYIN, InputMode.T9)) {
                    throw AddonException("BAD_MANIFEST", "unsupported keyboard mode")
                }
                if (inputMode == InputMode.DOUBLE_PINYIN) {
                    val allowed = setOf("ziranma", "flypy", "sogou", "ziguang")
                    if (variants.keys.any { it !in allowed }) {
                        throw AddonException("BAD_MANIFEST", "unknown scheme")
                    }
                }
            } else {
                // v2 直出包：没有引擎产物，只允许 layout.json 一个载荷。
                if (inputMode != InputMode.DIRECT) {
                    throw AddonException("BAD_MANIFEST", "direct layout must use the direct mode")
                }
                if (expected.keys != setOf("layout.json")) {
                    throw AddonException("BAD_MANIFEST", "direct layout carries an unexpected payload")
                }
            }

            val allowedNames = expected.keys + "manifest.json"
            val sigEntry = byName["manifest.sig"]
            if (sigEntry != null) {
                if (sigEntry.size > 8192) throw AddonException("BAD_ARCHIVE", "signature is too large")
            }
            for (name in byName.keys) {
                if (name !in allowedNames && name != "manifest.sig") {
                    throw AddonException("BAD_ARCHIVE", "undeclared entry $name")
                }
            }

            staging.deleteRecursively()
            staging.mkdirs()
            var expandedActual = manifestBytes.size.toLong()
            for ((path, item) in expected) {
                val entry = byName[path]
                    ?: throw AddonException("MISSING_PAYLOAD", "payload $path is missing")
                if (entry.size != item.getLong("bytes")) {
                    throw AddonException("SIZE_MISMATCH", "payload $path has the wrong size")
                }
                val target = File(staging, path)
                target.parentFile?.mkdirs()
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                zf.getInputStream(entry).use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > MAX_ENTRY_BYTES) {
                                throw AddonException("TOO_LARGE", "payload $path is too large")
                            }
                            digest.update(buffer, 0, n)
                            output.write(buffer, 0, n)
                        }
                    }
                }
                expandedActual += total
                if (expandedActual > MAX_EXPANDED_BYTES) {
                    throw AddonException("TOO_LARGE", "expanded package is too large")
                }
                // zip 头里的 size 可被伪造：实际解压字节必须等于声明。
                if (total != item.getLong("bytes")) {
                    throw AddonException("SIZE_MISMATCH", "payload $path has the wrong size")
                }
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (actual != item.getString("sha256")) {
                    throw AddonException("SHA_MISMATCH", "payload $path does not match its hash")
                }
            }

            val layoutFile = File(staging, "layout.json")
            if (formatVersion == DirectKeyboardLayout.FORMAT_VERSION &&
                layoutFile.length() > MAX_V2_LAYOUT_BYTES
            ) {
                throw AddonException("TOO_LARGE", "layout.json exceeds 64 KiB")
            }
            val layout = runCatching {
                StrictJson.parseObject(layoutFile.readText())
            }.getOrElse { throw AddonException("BAD_LAYOUT", "layout.json is invalid") }
            val rows: JSONArray
            val alts: Map<String, String>
            if (formatVersion == 2) {
                rows = DirectKeyboardLayout.validate(layout)
                alts = emptyMap()
            } else {
                validateLayout(
                    layout, manifest, inputMode, variants,
                    declarative = formatVersion == DeclarativeKeyboard.FORMAT_VERSION,
                )
                rows = layout.getJSONArray("rows")
                alts = layout.optJSONObject("alts")?.let { obj ->
                    obj.keys().asSequence().associateWith { obj.optString(it) }
                        .filterValues { it.isNotEmpty() }
                } ?: emptyMap()
                for (variant in variants.values) {
                    // v3 没有随包 schema 文件（schemaFile 为空），生成物
                    // 在安装/启用时才落位，这里不做文本核对。
                    if (variant.builtin || variant.schemaFile.isEmpty()) continue
                    val schemaPath = File(staging, variant.schemaFile)
                    val schemaText = schemaPath.readText()
                    if (!schemaText.contains("schema_id: ${variant.schemaId}")) {
                        throw AddonException("BAD_SCHEMA", "schema id does not match the manifest")
                    }
                    if (!schemaText.contains("prism: ${variant.schemaId}")) {
                        throw AddonException("BAD_SCHEMA", "prism reference does not match the manifest")
                    }
                }
            }

            val signature = verifySignature(manifest, manifestBytes, sigEntry, zf)
            return InstalledKeyboard(
                id = id,
                versionCode = versionCode,
                versionName = manifest.optString("versionName"),
                nameZh = manifest.getJSONObject("name").optString("zh"),
                nameEn = manifest.getJSONObject("name").optString("en"),
                shortZh = manifest.optJSONObject("short")?.optString("zh").orEmpty(),
                shortEn = manifest.optJSONObject("short")?.optString("en").orEmpty(),
                inputMode = inputMode,
                variants = variants,
                rows = rows,
                alts = alts,
                keyOptions = layout.optJSONObject("keyOptions") ?: JSONObject(),
                formatVersion = formatVersion,
                dir = staging,
                source = "",
                signature = signature,
                installedAt = System.currentTimeMillis(),
                contentSha = sha256(manifestBytes),
            )
        }
    }

    private fun validateManifest(manifest: JSONObject): Int {
        val formatVersion = manifest.opt("formatVersion") as? Int
            ?: throw AddonException("BAD_MANIFEST", "formatVersion must be an integer")
        if (formatVersion !in setOf(1, 2, DeclarativeKeyboard.FORMAT_VERSION)) {
            throw AddonException("BAD_MANIFEST", "unsupported formatVersion")
        }
        val id = manifest.opt("id") as? String
            ?: throw AddonException("BAD_MANIFEST", "package id must be a string")
        if (id.isEmpty() || id.length > 128 || id.count { it == '.' } < 2 ||
            id.split('.').any { it.isEmpty() || it == ".." }
        ) {
            throw AddonException("BAD_MANIFEST", "unsafe package id")
        }
        val mode = manifest.opt("inputMode") as? String
            ?: throw AddonException("BAD_MANIFEST", "inputMode must be a string")
        if (formatVersion == 1 && mode !in setOf("pinyin", "double-pinyin", "t9")) {
            throw AddonException("BAD_MANIFEST", "unsupported inputMode")
        }
        if (formatVersion == 2 && mode != "direct") {
            throw AddonException("BAD_MANIFEST", "unsupported inputMode")
        }
        if (formatVersion == DeclarativeKeyboard.FORMAT_VERSION &&
            mode !in setOf("pinyin", "double-pinyin")
        ) {
            throw AddonException("BAD_MANIFEST", "unsupported inputMode")
        }
        val versionCode = manifest.opt("versionCode")
        if (versionCode !is Int || versionCode < 1) {
            throw AddonException("BAD_MANIFEST", "versionCode must be a positive integer")
        }
        val name = manifest.optJSONObject("name")
            ?: throw AddonException("BAD_MANIFEST", "package name is missing")
        requireString(name, "zh", "package name")
        name.opt("en")?.let { if (it !is String) {
            throw AddonException("BAD_MANIFEST", "package name.en must be a string")
        } }
        if (formatVersion == 2) {
            val short = manifest.opt("short") as? JSONObject
                ?: throw AddonException("BAD_MANIFEST", "package short name is missing")
            requireString(short, "zh", "package short name")
            short.opt("en")?.let { if (it !is String) {
                throw AddonException("BAD_MANIFEST", "package short name.en must be a string")
            } }
            if (manifest.has("variants")) {
                throw AddonException("BAD_MANIFEST", "direct layout must not declare variants")
            }
            // v2 是封闭清单：字段集合固定，避免未来字段被旧版本误读
            // 成另一种语义。
            val allowed = setOf(
                "formatVersion", "id", "name", "short", "versionCode",
                "versionName", "inputMode", "files", "requires", "publisher",
                "updateUrl",
            )
            val keys = manifest.keys()
            while (keys.hasNext()) {
                val field = keys.next()
                if (field !in allowed) {
                    throw AddonException("BAD_MANIFEST", "unknown manifest field $field")
                }
            }
        }
        val requires = manifest.opt("requires")?.let {
            it as? JSONObject
                ?: throw AddonException("BAD_MANIFEST", "requires must be an object")
        }
        if (requires != null) {
            val allowedRequires = setOf("layoutApi", "engineDataAbi")
            val requireKeys = requires.keys()
            while (requireKeys.hasNext()) {
                val field = requireKeys.next()
                if (field !in allowedRequires) {
                    throw AddonException("BAD_MANIFEST", "unknown requires field $field")
                }
            }
            val layoutApi = requires.opt("layoutApi")?.let {
                it as? Int ?: throw AddonException(
                    "BAD_MANIFEST", "requires.layoutApi must be an integer")
            } ?: 0
            if (layoutApi > formatVersion) {
                throw AddonException("UNSUPPORTED", "package requires a newer app")
            }
            val abi = requires.opt("engineDataAbi")?.let {
                it as? Int ?: throw AddonException(
                    "BAD_MANIFEST", "requires.engineDataAbi must be an integer")
            } ?: 0
            if (abi > 1) {
                throw AddonException("UNSUPPORTED", "package requires a newer app")
            }
        }
        return formatVersion
    }

    private fun requireString(obj: JSONObject, field: String, where: String) {
        val value = obj.opt(field)
        if (value !is String || value.isEmpty()) {
            throw AddonException("BAD_MANIFEST", "$where.$field must be a non-empty string")
        }
    }

    private fun validateLayout(
        layout: JSONObject,
        manifest: JSONObject,
        inputMode: InputMode,
        variants: Map<String, KeyboardVariant>,
        declarative: Boolean = false,
    ) {
        if (layout.optString("id") != manifest.optString("id")) {
            throw AddonException("BAD_LAYOUT", "layout id does not match the manifest")
        }
        if (layout.optString("inputMode") != inputMode.wireName) {
            throw AddonException("BAD_LAYOUT", "layout inputMode does not match the manifest")
        }
        // v3 的 schema id 由包+版本+方案推导，布局里不写映射。
        if (!declarative) {
            val map = layout.optJSONObject("variants") ?: JSONObject()
            for ((scheme, variant) in variants) {
                if (map.optString(scheme) != variant.schemaId) {
                    throw AddonException("BAD_LAYOUT", "layout variant $scheme does not match")
                }
            }
        }
        val rows = layout.optJSONArray("rows") ?: throw AddonException("BAD_LAYOUT", "rows missing")
        if (rows.length() == 0 || rows.length() > 4) {
            throw AddonException("BAD_LAYOUT", "unexpected row count")
        }
        val seen = HashSet<Char>()
        val keyIds = HashSet<String>()
        val t9 = inputMode == InputMode.T9
        val maxGroup = if (t9) 4 else 3
        val groups = ArrayList<String>()
        for (r in 0 until rows.length()) {
            val row = rows.getJSONObject(r)
            val keys = row.optJSONArray("keys") ?: throw AddonException("BAD_LAYOUT", "keys missing")
            if (keys.length() == 0 || keys.length() > 12) {
                throw AddonException("BAD_LAYOUT", "unexpected key count")
            }
            for (k in 0 until keys.length()) {
                val raw = keys.opt(k)
                if (raw is JSONObject) {
                    // 引擎布局里混排的直出键：不参与字母覆盖，只校验动作。
                    if (t9) {
                        throw AddonException("BAD_LAYOUT", "T9 layouts only accept letter groups")
                    }
                    DirectKeyboardLayout.validateKey(
                        raw,
                        keyIds,
                        "row $r key $k",
                        allowShift = false,
                    )
                    continue
                }
                if (raw !is String || raw.isEmpty() || raw.length > maxGroup) {
                    throw AddonException("BAD_LAYOUT", "unexpected key group")
                }
                val group = raw
                groups += group
                for (c in group) {
                    if (c !in 'a'..'z' || !seen.add(c)) {
                        throw AddonException("BAD_LAYOUT", "letters must be covered exactly once")
                    }
                }
            }
        }
        if (layout.has("keyOptions")) {
            KeyAppearance.options(layout.get("keyOptions"), groups.map { it[0] }.toSet(), "keyOptions")
        }
        if (t9) {
            if (groups.sorted() != EngineKeyboardLayout.T9_GROUPS.sorted()) {
                throw AddonException(
                    "BAD_LAYOUT",
                    "T9 layout must use the eight digit groups",
                )
            }
        } else if (seen.size != 26) {
            throw AddonException("BAD_LAYOUT", "layout must cover a-z")
        }
        layout.optJSONObject("alts")?.let { alts ->
            for (key in alts.keys()) {
                val value = alts.optString(key)
                if (key.length != 1 || key[0] !in 'a'..'z' ||
                    value.isEmpty() || value.length > 8
                ) {
                    throw AddonException("BAD_LAYOUT", "invalid key alt $key")
                }
            }
        }
    }

    private fun verifySignature(
        manifest: JSONObject,
        manifestBytes: ByteArray,
        sigEntry: java.util.zip.ZipEntry?,
        zf: ZipFile,
    ): String {
        if (sigEntry == null) return "none"
        // 有签名却没有公钥 = 不完整签名：要按异常提醒用户，不能当成
        // 「未签名」静默放行。
        val publisher = manifest.optJSONObject("publisher") ?: return "invalid"
        val publicKey = publisher.optString("publicKey")
        if (publicKey.isEmpty()) return "invalid"
        return runCatching {
            val sigBytes = zf.getInputStream(sigEntry).use {
                readBounded(it, 8192, "manifest.sig")
            }
            val key = KeyFactory.getInstance("Ed25519")
                .generatePublic(X509EncodedKeySpec(Base64.decode(publicKey, Base64.DEFAULT)))
            val verifier = Signature.getInstance("Ed25519")
            verifier.initVerify(key)
            verifier.update(manifestBytes)
            if (verifier.verify(Base64.decode(sigBytes, Base64.DEFAULT))) "valid" else "invalid"
        }.getOrElse { "invalid" }
    }

    /** 按实际字节数限量读取（不信 zip 头里的 size 字段）。 */
    private fun readBounded(input: java.io.InputStream, limit: Long, name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > limit) {
                throw AddonException("TOO_LARGE", "$name is too large")
            }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun validatePath(path: String) {
        if (path.isEmpty() || path.length > 200 || path.startsWith("/") ||
            path.contains('\\') || path.contains('\u0000')
        ) {
            throw AddonException("BAD_ARCHIVE", "unsafe path $path")
        }
        val parts = path.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) {
            throw AddonException("BAD_ARCHIVE", "unsafe path $path")
        }
    }

    private fun assetTableSha(context: Context): String = runCatching {
        cachedTableSha ?: context.assets.open("engine-data/rime/luna_pinyin.table.bin")
            .use { input ->
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }.also { cachedTableSha = it }
    }.getOrElse { "" }

    @Volatile
    private var cachedTableSha: String? = null

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
