package com.feelime.ime.engine

import android.content.Context
import android.content.res.Configuration
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * 键盘目录：内置键盘（26 键全拼、双拼、英文…）与已安装的外挂键盘统一成
 * 一份描述。用户选择、菜单、快捷对、键面与引擎会话都按 [KeyboardDescriptor.id]
 * 对齐；`addon:` 前缀的 id 是外挂包，其余 id 与 [InputMode.wireName] 同名，
 * 存量偏好无需迁移。
 */
data class KeyboardDescriptor(
    val id: String,
    val addon: Boolean,
    val nameZh: String,
    val nameEn: String,
    val shortZh: String,
    val shortEn: String,
    val inputMode: InputMode,
    val schemes: List<String>,
    val addonData: InstalledKeyboard? = null,
    /** 非空表示当前配置下不可用（键面/菜单显示原因，不允许选中）。 */
    val unavailable: String? = null,
)

data class ResolvedKeyboard(
    val id: String,
    val mode: InputMode,
    val addon: InstalledKeyboard?,
    val scheme: String?,
    val schemaId: String?,
    val rows: JSONArray?,
) {
    val addonId: String? get() = addon?.id
}

object KeyboardCatalog {
    private const val ADDON_PREFIX = "addon:"
    private const val TABLE = "rime-user/build/luna_pinyin.table.bin"
    private var shippedTableSha: String? = null

    private val builtinNames: Map<InputMode, Triple<Pair<String, String>, Pair<String, String>, List<String>>> =
        mapOf(
            // 显示名沿用模式菜单的既有口径（用户/设备套件都按这些
            // 文本找项）；外挂键盘用自己的包名区分，例如「14 键全拼」。
            InputMode.DIRECT to Triple(
                "英文 Direct" to "English Direct", "En" to "En", emptyList()),
            InputMode.PINYIN to Triple(
                "全拼 Pinyin" to "Pinyin", "拼" to "PY", listOf("pinyin")),
            InputMode.DOUBLE_PINYIN to Triple(
                "双拼" to "Double Pinyin", "双" to "DP",
                listOf("ziranma", "flypy", "sogou", "ziguang")),
            InputMode.T9 to Triple("九宫格 T9" to "Nine-key T9", "九" to "T9", emptyList()),
            InputMode.STROKE to Triple("笔画 Stroke" to "Stroke", "笔" to "笔", emptyList()),
            InputMode.FLYPY to Triple("音形 Shape" to "Shape", "形" to "Shape", emptyList()),
            InputMode.JAPANESE to Triple("日本語 Romaji" to "Japanese Romaji", "日" to "JP", emptyList()),
            InputMode.FRENCH to Triple("Français" to "Français", "FR" to "FR", emptyList()),
            InputMode.RUSSIAN to Triple("Русский" to "Русский", "РУ" to "РУ", emptyList()),
            InputMode.HANDWRITING to Triple("手写 Handwriting" to "Handwriting", "手" to "HW", emptyList()),
        )

    fun isAddonId(id: String?): Boolean = id?.startsWith(ADDON_PREFIX) == true

    fun addonId(id: String): String? =
        if (id.startsWith(ADDON_PREFIX)) id.removePrefix(ADDON_PREFIX) else null

    fun builtins(): List<KeyboardDescriptor> = InputMode.entries.map { mode ->
        val (name, short, schemes) = builtinNames[mode]!!
        KeyboardDescriptor(
            id = mode.wireName,
            addon = false,
            nameZh = name.first,
            nameEn = name.second,
            shortZh = short.first,
            shortEn = short.second,
            inputMode = mode,
            schemes = schemes,
        )
    }

    fun describe(context: Context, addon: InstalledKeyboard): KeyboardDescriptor {
        val reason = unavailableReason(context, addon)
        return KeyboardDescriptor(
            id = ADDON_PREFIX + addon.id,
            addon = true,
            nameZh = addon.nameZh,
            nameEn = addon.nameEn,
            shortZh = addon.shortZh,
            shortEn = addon.shortEn,
            inputMode = addon.inputMode,
            schemes = addon.variants.keys.toList(),
            addonData = addon,
            unavailable = reason,
        )
    }

    fun all(context: Context): List<KeyboardDescriptor> =
        builtins() + KeyboardAddonStore.installed(context).map { describe(context, it) }

    fun find(context: Context, id: String): KeyboardDescriptor? {
        val addonId = addonId(id)
        if (addonId != null) {
            val addon = KeyboardAddonStore.find(context, addonId) ?: return null
            return describe(context, addon)
        }
        return builtins().firstOrNull { it.id == id }
    }

    /**
     * 把键盘 id 解析成一次会话所需的全部信息。外挂缺方案、缺文件、自定义
     * 基底或物理键盘接管时抛 [AddonException]，由上层保留当前键盘并提示，
     * 不允许键面与引擎各自回落成不同状态。
     */
    fun resolve(context: Context, id: String, dpScheme: String?): ResolvedKeyboard {
        val addonId = addonId(id) ?: return ResolvedKeyboard(
            id = id,
            mode = InputMode.entries.firstOrNull { it.wireName == id }
                ?: throw AddonException("UNKNOWN_KEYBOARD", "unknown keyboard $id"),
            addon = null,
            scheme = if (id == InputMode.DOUBLE_PINYIN.wireName) dpScheme else null,
            schemaId = null,
            rows = null,
        )
        val addon = KeyboardAddonStore.find(context, addonId)
            ?: throw AddonException("NOT_INSTALLED", "keyboard package is not installed")
        unavailableReason(context, addon)?.let {
            throw AddonException("UNAVAILABLE", it)
        }
        if (addon.formatVersion == DirectKeyboardLayout.FORMAT_VERSION) {
            if (addon.inputMode != InputMode.DIRECT) {
                throw AddonException("UNSUPPORTED_MODE", "direct layout must use the direct mode")
            }
            return ResolvedKeyboard(
                id = ADDON_PREFIX + addon.id,
                mode = addon.inputMode,
                addon = addon,
                scheme = null,
                schemaId = null,
                rows = addon.rows,
            )
        }
        val scheme = when (addon.inputMode) {
            InputMode.PINYIN -> "pinyin"
            InputMode.DOUBLE_PINYIN -> dpScheme
                ?: throw AddonException("SCHEME_REQUIRED", "double pinyin scheme is missing")
            InputMode.T9 -> "t9"
            else -> throw AddonException("UNSUPPORTED_MODE", "keyboard mode is not supported")
        }
        val variant = KeyboardAddonStore.schemaFor(addon, scheme)
            ?: throw AddonException("SCHEME_UNSUPPORTED", "this keyboard does not support $scheme")
        if (!PinyinBackend.useFeelime(context) && !KeyboardAddonStore.ensureDeployed(context, addon, scheme)) {
            throw AddonException("DEPLOY_FAILED", "keyboard resources could not be prepared")
        }
        return ResolvedKeyboard(
            id = ADDON_PREFIX + addon.id,
            mode = addon.inputMode,
            addon = addon,
            scheme = scheme,
            schemaId = KeyboardAddonStore.sessionSchemaId(addon, variant),
            rows = addon.rows,
        )
    }

    /** 首选方案：单方案包直接用；多方案且当前不支持时返回 null（让用户选）。 */
    fun onlyScheme(addon: InstalledKeyboard): String? =
        if (addon.variants.size == 1) addon.variants.keys.first() else null

    fun schemaFor(addon: InstalledKeyboard, scheme: String?): KeyboardVariant? =
        KeyboardAddonStore.schemaFor(addon, scheme)

    /** 会话实际键面：必须同时匹配「当前选中的键盘」与会话 schema。
     *  AI 拼音/双拼键盘引用随包 schema，只按 schema 查会把内置键盘
     *  误判成外挂，也会在多块外挂共用同一 schema 时挑错包。 */
    fun addonForSession(
        context: Context,
        keyboardId: String?,
        schemaId: String?,
    ): InstalledKeyboard? {
        val id = addonId(keyboardId ?: return null) ?: return null
        val addon = KeyboardAddonStore.find(context, id) ?: return null
        val schema = schemaId ?: return null
        return addon.takeIf { KeyboardAddonStore.ownsSchema(it, schema) }
    }

    internal fun canDeployRime(context: Context, addon: InstalledKeyboard) =
        unavailableReason(context, addon, forRime = true) == null

    private fun unavailableReason(context: Context, addon: InstalledKeyboard, forRime: Boolean = false): String? {
        // v2 直出包不依赖 librime 产物，自定义基底/换表/物理键盘都
        // 不影响键面本身；Direct 会话也不进 warmup。
        if (addon.formatVersion == DirectKeyboardLayout.FORMAT_VERSION) {
            return null
        }
        if (addon.inputMode !in
            setOf(InputMode.PINYIN, InputMode.DOUBLE_PINYIN, InputMode.T9)
        ) {
            return "mode"
        }
        // T9 的 schema/prism 同样是随包引擎产物；缺失时内置 T9 都不可用，
        // 外挂也不能硬切到一个建的会话。
        if (addon.inputMode == InputMode.T9 &&
            !EngineDataStore.isModeReady(context, InputMode.T9)
        ) {
            return "engine-data"
        }
        val config = context.resources.configuration
        if (config.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO &&
            config.keyboard != Configuration.KEYBOARD_NOKEYS
        ) {
            return "hardware"
        }
        // 引用随包方案的键面不携带 prism，换表/自定义基底都不会产生
        // 音节编号错配，交给引擎自身处理即可。
        if (addon.variants.values.all { it.builtin }) return null
        // Projected layouts are derived from text mappings in the independent
        // decoder. They do not depend on Rime table syllable ordinals.
        if (!forRime && PinyinBackend.useFeelime(context) &&
            addon.formatVersion == DeclarativeKeyboard.FORMAT_VERSION) return null
        if (File(context.filesDir, TABLE).isFile) return "custom-base"
        // v3 的 prism 由当前部署的引擎数据现场生成：数据未就绪时无法
        // 建会话，菜单要明确显示原因。
        if (addon.formatVersion == DeclarativeKeyboard.FORMAT_VERSION &&
            !EngineDataStore.isModeReady(context, addon.inputMode)
        ) {
            return "engine-data"
        }
        // 应用升级可能换了随包 table：旧 prism 的音节编号会静默错配，
        // 必须在选用前拒绝（重装该包即可）。
        val shipped = shippedTableSha(context)
        if (shipped.isNotEmpty() &&
            addon.variants.values.any { it.baseTableSha.isNotEmpty() && it.baseTableSha != shipped }
        ) {
            return "table"
        }
        return null
    }

    private fun shippedTableSha(context: Context): String {
        shippedTableSha?.let { return it }
        val digest = runCatching {
            val sha = java.security.MessageDigest.getInstance("SHA-256")
            context.assets.open("engine-data/rime/luna_pinyin.table.bin").use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    sha.update(buffer, 0, n)
                }
            }
            sha.digest().joinToString("") { "%02x".format(it) }
        }.getOrDefault("")
        shippedTableSha = digest
        return digest
    }

    /** hello/state 用的目录 JSON（不含 rows，rows 只在当前键面下发）。 */
    fun catalogJson(context: Context, currentId: String?): JSONArray {
        val array = JSONArray()
        for (descriptor in all(context)) {
            array.put(
                JSONObject()
                    .put("id", descriptor.id)
                    .put("addon", descriptor.addon)
                    .put("name", JSONObject().put("zh", descriptor.nameZh).put("en", descriptor.nameEn))
                    .put("short", JSONObject().put("zh", descriptor.shortZh).put("en", descriptor.shortEn))
                    .put("mode", descriptor.inputMode.wireName)
                    .put("schemes", JSONArray(descriptor.schemes))
                    .put("current", descriptor.id == currentId)
                    .put("unavailable", descriptor.unavailable ?: "")
                    .apply {
                        descriptor.addonData?.let { addon ->
                            put("versionCode", addon.versionCode)
                            put("versionName", addon.versionName)
                            put("formatVersion", addon.formatVersion)
                            put("source", addon.source)
                            put("signature", addon.signature)
                        }
                    },
            )
        }
        return array
    }
}
