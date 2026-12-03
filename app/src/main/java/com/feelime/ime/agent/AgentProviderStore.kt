package com.feelime.ime.agent

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Agent 的 OpenAI 兼容 Provider 配置。
 *
 * - baseUrl/model/contextSize/maxOutput 是可备份的普通偏好（不含秘密）；
 * - API key 用 Android Keystore 的不可导出 AES 密钥加密后存
 *   noBackupFilesDir——既不进备份，也不进设置页的 state 快照。
 */
data class AgentProvider(
    /** 稳定身份：预设服务商用 preset id（如 openai），自定义用生成 id。 */
    val id: String = "",
    /** 展示名；预设默认等于 id，自定义必须手填。 */
    val name: String = "",
    val baseUrl: String,
    val model: String,
    val contextSize: Int,
    val maxOutput: Int,
    val hasKey: Boolean,
    /** 已保存的候选模型；对话页的模型下拉从这里取。 */
    val models: List<String> = emptyList(),
    /** openai = /chat/completions；anthropic = /v1/messages。 */
    val protocol: String = AgentProviderStore.PROTOCOL_OPENAI,
) {
    val endpoint: String get() = AgentProviderStore.endpoint(protocol, baseUrl)

    val label: String get() = name.ifEmpty { id }

    fun withModel(value: String): AgentProvider = copy(model = value)
}

object AgentProviderStore {
    const val DEFAULT_CONTEXT_SIZE = 262144
    const val DEFAULT_MAX_OUTPUT = 128000
    const val PROTOCOL_OPENAI = "openai"
    const val PROTOCOL_ANTHROPIC = "anthropic"
    private const val PREFS = "feelime_agent"
    private const val PREF_URL = "base_url"
    private const val PREF_PROTOCOL = "protocol"
    private const val PREF_MODEL = "model"
    private const val PREF_MODELS = "models_json"
    private const val PREF_CONTEXT = "context_size"
    private const val PREF_MAX_OUTPUT = "max_output"
    private const val PREF_PROVIDERS = "providers_json"
    private const val PREF_ACTIVE = "active_provider_id"
    // Deliberately excluded from backups. Consent applies to this provider and exact endpoint.
    private const val TRANSFER_DISCLOSURE_PREFIX = "transfer_disclosure_v1_"
    private const val MAX_MODELS = 24
    private const val MAX_PROVIDERS = 24
    private const val MAX_NAME = 64
    private const val ALIAS = "feelime_kb_agent"
    private const val KEY_FILE = "provider.key"
    private val ID = Regex("^[A-Za-z0-9_-]{1,64}$")
    private const val MAX_KEY_BYTES = 512
    private val saveLock = Any()
    private const val BLOB_ORIGIN = 0xFF
    private const val MAX_ORIGIN_BYTES = 255

    internal val deepSeekPreset = AgentProvider(
        name = "deepseek",
        baseUrl = "https://api.deepseek.com",
        model = "deepseek-flash",
        contextSize = DEFAULT_CONTEXT_SIZE,
        maxOutput = DEFAULT_MAX_OUTPUT,
        hasKey = true,
        models = listOf("deepseek-flash", "deepseek-v4-pro"),
    )

    internal fun saveQuickDeepSeek(context: Context, apiKey: String): AgentProvider = synchronized(saveLock) {
        val preset = deepSeekPreset
        val active = read(context)
        val existing = (listOf(active) + providers(context))
            .firstOrNull {
                it.id.isNotEmpty() && it.protocol == preset.protocol &&
                    (it.endpoint == preset.endpoint || it.baseUrl == preset.baseUrl + "/v1")
            }
        save(
            context = context,
            providerId = existing?.id.orEmpty(),
            name = existing?.label ?: preset.name,
            baseUrl = preset.baseUrl,
            model = preset.model,
            contextSize = existing?.contextSize ?: preset.contextSize,
            maxOutput = existing?.maxOutput ?: preset.maxOutput,
            keyMode = "replace",
            apiKey = apiKey,
            models = (preset.models + existing?.models.orEmpty()).distinct().take(MAX_MODELS),
            keyOrigin = preset.baseUrl,
            protocol = preset.protocol,
        )
    }

    private data class Stored(
        val id: String,
        val name: String,
        val baseUrl: String,
        val model: String,
        val contextSize: Int,
        val maxOutput: Int,
        val models: List<String>,
        val protocol: String,
    )

    fun read(context: Context): AgentProvider = synchronized(saveLock) {
        val stored = configsLocked(context)
        val active = activeIdLocked(context)
        val chosen = stored.firstOrNull { it.id == active } ?: stored.firstOrNull()
            ?: return AgentProvider(
                baseUrl = "", model = "", contextSize = DEFAULT_CONTEXT_SIZE, maxOutput = DEFAULT_MAX_OUTPUT,
                hasKey = false,
            )
        toProvider(context, chosen)
    }

    fun transferDisclosureAccepted(context: Context, provider: AgentProvider): Boolean {
        if (provider.id.isEmpty() || provider.endpoint.isEmpty()) return false
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(TRANSFER_DISCLOSURE_PREFIX + provider.id, null) == provider.endpoint
    }

    fun acceptTransferDisclosure(context: Context, provider: AgentProvider): Boolean {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(TRANSFER_DISCLOSURE_PREFIX + provider.id, provider.endpoint).commit()
    }

    /** 所有已配置的 Provider；模型下拉与 Provider 选择器共用。 */
    fun providers(context: Context): List<AgentProvider> = synchronized(saveLock) {
        configsLocked(context).map { toProvider(context, it) }
    }

    fun find(context: Context, id: String): AgentProvider? = synchronized(saveLock) {
        configsLocked(context).firstOrNull { it.id == id }?.let { toProvider(context, it) }
    }

    private fun toProvider(context: Context, stored: Stored): AgentProvider {
        val models = ArrayList(stored.models)
        if (stored.model.isNotEmpty() && stored.model !in models) models.add(0, stored.model)
        return AgentProvider(
            id = stored.id,
            name = stored.name,
            baseUrl = stored.baseUrl,
            model = stored.model,
            contextSize = stored.contextSize,
            maxOutput = stored.maxOutput,
            hasKey = keyFile(context, stored.id).isFile,
            models = models,
            protocol = stored.protocol,
        )
    }

    private fun configsLocked(context: Context): List<Stored> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(PREF_PROVIDERS)) {
            migrateLegacyLocked(context, prefs)
        }
        val raw = prefs.getString(PREF_PROVIDERS, "") ?: return emptyList()
        val arr = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Stored>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            if (!ID.matches(id)) continue
            val protocol = obj.optString("protocol", PROTOCOL_OPENAI)
                .takeIf { it == PROTOCOL_ANTHROPIC } ?: PROTOCOL_OPENAI
            val models = runCatching {
                val list = obj.optJSONArray("models")
                val values = ArrayList<String>()
                if (list != null) {
                    for (m in 0 until list.length()) {
                        val value = list.optString(m).trim()
                        if (value.isNotEmpty() && value.length <= 128 &&
                            values.size < MAX_MODELS
                        ) {
                            values.add(value)
                        }
                    }
                }
                values
            }.getOrDefault(ArrayList())
            out.add(
                Stored(
                    id = id,
                    name = obj.optString("name").take(MAX_NAME).ifEmpty { id },
                    baseUrl = obj.optString("baseUrl"),
                    model = obj.optString("model"),
                    contextSize = obj.optInt("contextSize", DEFAULT_CONTEXT_SIZE),
                    maxOutput = obj.optInt("maxOutput", DEFAULT_MAX_OUTPUT),
                    models = models,
                    protocol = protocol,
                ),
            )
        }
        return out
    }

    private fun activeIdLocked(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(PREF_ACTIVE, "").orEmpty()

    /** 旧版单 Provider 配置迁移成列表第一项；key 文件同步改名。 */
    private fun migrateLegacyLocked(context: Context, prefs: android.content.SharedPreferences) {
        val url = prefs.getString(PREF_URL, "").orEmpty()
        val legacyKey = keyFile(context, "default")
        val oldKey = File(keyFile(context, "").parentFile, KEY_FILE)
        val hasLegacy = url.isNotEmpty() || oldKey.isFile
        val entries = org.json.JSONArray()
        var active = ""
        if (hasLegacy) {
            if (oldKey.isFile && !legacyKey.isFile) oldKey.renameTo(legacyKey)
            val model = prefs.getString(PREF_MODEL, "").orEmpty()
            val models = runCatching {
                val arr = org.json.JSONArray(prefs.getString(PREF_MODELS, "") ?: "")
                (0 until arr.length()).mapNotNull {
                    arr.optString(it).trim().takeIf { v -> v.isNotEmpty() }
                }.take(MAX_MODELS)
            }.getOrDefault(emptyList())
            val protocol = prefs.getString(PREF_PROTOCOL, PROTOCOL_OPENAI)
                .orEmpty().takeIf { it == PROTOCOL_ANTHROPIC } ?: PROTOCOL_OPENAI
            entries.put(
                JSONObject()
                    .put("id", "default")
                    .put("name", "default")
                    .put("baseUrl", url)
                    .put("model", model)
                    .put("models", org.json.JSONArray().apply { models.forEach { put(it) } })
                    .put("contextSize", prefs.getInt(PREF_CONTEXT, DEFAULT_CONTEXT_SIZE))
                    .put("maxOutput", prefs.getInt(PREF_MAX_OUTPUT, DEFAULT_MAX_OUTPUT))
                    .put("protocol", protocol),
            )
            active = "default"
        }
        prefs.edit()
            .putString(PREF_PROVIDERS, entries.toString())
            .putString(PREF_ACTIVE, active)
            .commit()
    }

    /** 配置与凭据一起发布：先纯校验，再把新 key 写到临时文件，配置
     *  提交成功后才切换 key 文件。校验失败时不会先删/换旧 key。 */
    fun save(
        context: Context,
        providerId: String,
        name: String,
        baseUrl: String,
        model: String,
        contextSize: Int,
        maxOutput: Int,
        keyMode: String,
        apiKey: String,
        models: List<String> = emptyList(),
        keyOrigin: String = "",
        protocol: String = PROTOCOL_OPENAI,
    ): AgentProvider = synchronized(saveLock) {
        // 1) 纯校验，任何异常发生前不碰磁盘。
        val normalized = normalizeBaseUrl(baseUrl)
        val cleanName = name.trim()
        if (cleanName.isEmpty() || cleanName.length > MAX_NAME ||
            cleanName.any { Character.isISOControl(it.code) }
        ) {
            throw IllegalArgumentException("BAD_NAME")
        }
        val known = configsLocked(context)
        val id = providerId.trim().ifEmpty { "p" + java.util.UUID.randomUUID().toString().take(8) }
        if (!ID.matches(id)) throw IllegalArgumentException("BAD_PROVIDER_ID")
        if (known.none { it.id == id } && known.size >= MAX_PROVIDERS) {
            throw IllegalArgumentException("PROVIDER_LIMIT")
        }
        val cleanModel = model.trim()
        if (cleanModel.isEmpty() || cleanModel.length > 128) {
            throw IllegalArgumentException("BAD_MODEL")
        }
        // 实际上下文由用户按模型填写，只校验「正数、输出小于总预算」，
        // 不设 64k/8k 之类的经验上限。
        if (contextSize <= 0) throw IllegalArgumentException("BAD_CONTEXT")
        if (maxOutput <= 0 || maxOutput >= contextSize) {
            throw IllegalArgumentException("BAD_MAX_OUTPUT")
        }
        val cleanModels = (listOf(cleanModel) + models.map { it.trim() })
            .filter { it.isNotEmpty() }
            .distinct()
        if (cleanModels.size > MAX_MODELS || cleanModels.any { it.length > 128 }) {
            throw IllegalArgumentException("BAD_MODEL")
        }
        if (keyMode !in setOf("keep", "replace", "clear")) {
            throw IllegalArgumentException("BAD_KEY_MODE")
        }
        if (protocol !in setOf(PROTOCOL_OPENAI, PROTOCOL_ANTHROPIC)) {
            throw IllegalArgumentException("BAD_PROTOCOL")
        }
        val origin = originOf(normalized)
        val previous = known.firstOrNull { it.id == id }?.let { toProvider(context, it) }
        // 换目的地址时必须重新绑定凭据：旧 key 不能静默发给新服务。
        // 旧配置没有地址却已有 key（历史遗留）也不允许 keep 认领。
        if (keyMode == "keep" && previous != null && previous.hasKey &&
            (previous.baseUrl.isEmpty() || originOf(previous.baseUrl) != origin)
        ) {
            throw IllegalArgumentException("KEY_REBIND")
        }
        if (keyMode == "replace") {
            val key = apiKey.trim()
            if (key.isEmpty() || key.length > MAX_KEY_BYTES || key.contains("•")) {
                // 掩码不是凭据：防止页面把预填的掩码当新 key 写回去。
                throw IllegalArgumentException("BAD_KEY")
            }
            // 页面在哪个 origin 下输入的 key，就只能保存在那个 origin：
            // 地址被脚本改成别的服务时，原生侧也要拒绝，不能只靠页面拦截。
            // 空 origin 同样拒绝：没有地址的 pending key 不允许先存下来，
            // 等以后换 Provider 时跟着走。
            val typedOrigin = keyOrigin.trim()
            if (typedOrigin.isEmpty() || originOf(typedOrigin) != origin) {
                throw IllegalArgumentException("KEY_REBIND")
            }
        }

        // 2) 新 key 先落临时文件；keep 的旧无绑定密文顺便迁移成绑定格式。
        val staged = when (keyMode) {
            "replace" -> stageKey(context, id, apiKey.trim(), origin)
            "keep" -> if (previous != null && previous.hasKey) {
                AgentProviderStore.apiKey(
                    context, id, expectedOrigin = origin, allowUnbound = true,
                )?.let { stageKey(context, id, it, origin) }
            } else null
            else -> null
        }

        // 3) 配置提交成功后才切换/删除活动 key。
        val entry = Stored(
            id = id,
            name = cleanName,
            baseUrl = normalized,
            model = cleanModel,
            contextSize = contextSize,
            maxOutput = maxOutput,
            models = cleanModels,
            protocol = protocol,
        )
        val saved = try {
            writeConfigsLocked(context, known.filterNot { it.id == id } + entry, id)
        } catch (error: Throwable) {
            staged?.delete()
            throw error
        }
        if (!saved) {
            staged?.delete()
            throw IllegalStateException("cannot save the provider settings")
        }
        when (keyMode) {
            "replace", "keep" -> if (staged != null && !staged.renameTo(keyFile(context, id))) {
                staged.delete()
                throw IllegalStateException("cannot store the provider key")
            }
            "clear" -> {
                val file = keyFile(context, id)
                if (!file.delete() && file.exists()) {
                    throw IllegalStateException("cannot delete the provider key")
                }
            }
        }
        toProvider(context, entry)
    }

    /** 按当前列表整体重写；调用方已持有 saveLock。 */
    private fun writeConfigsLocked(
        context: Context,
        entries: List<Stored>,
        active: String,
    ): Boolean {
        val array = JSONArray()
        for (entry in entries) {
            array.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("name", entry.name)
                    .put("baseUrl", entry.baseUrl)
                    .put("model", entry.model)
                    .put("models", JSONArray().apply { entry.models.forEach { put(it) } })
                    .put("contextSize", entry.contextSize)
                    .put("maxOutput", entry.maxOutput)
                    .put("protocol", entry.protocol),
            )
        }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(PREF_PROVIDERS, array.toString())
            .putString(PREF_ACTIVE, active)
            .commit()
    }

    /** 删除一个 Provider；删除当前项时切到剩余第一个。 */
    fun delete(context: Context, providerId: String): Boolean = synchronized(saveLock) {
        if (!ID.matches(providerId)) return false
        val known = configsLocked(context)
        if (known.none { it.id == providerId }) return false
        val remaining = known.filterNot { it.id == providerId }
        val active = activeIdLocked(context)
        val nextActive = if (active == providerId) {
            remaining.firstOrNull()?.id.orEmpty()
        } else active
        if (!writeConfigsLocked(context, remaining, nextActive)) {
            throw IllegalStateException("cannot delete the provider")
        }
        val file = keyFile(context, providerId)
        if (file.isFile && !file.delete()) {
            throw IllegalStateException("cannot delete the provider key")
        }
        true
    }

    /** 请求时按目标 origin 取密钥：密文里带 origin，地址与凭据不是同一次
     *  保存写出的（进程在两次写之间退出）就当作没有 key，绝不把 A 的
     *  钥匙发给 B。 */
    fun apiKey(
        context: Context,
        providerId: String,
        expectedOrigin: String? = null,
        allowUnbound: Boolean = false,
    ): String? {
        val id = providerId.ifEmpty { synchronized(saveLock) { activeIdLocked(context) } }
        val file = keyFile(context, id)
        if (!file.isFile) return null
        return runCatching {
            val blob = file.readBytes()
            if (blob.isEmpty()) return null
            var ivStart = 1
            var bodyStart: Int
            val version = blob[0].toInt() and 0xFF
            val ivLen: Int
            var origin: String? = null
            if (version == BLOB_ORIGIN) {
                if (blob.size < 5) return null
                ivLen = blob[1].toInt() and 0xFF
                if (ivLen !in 1..32 || blob.size <= 2 + ivLen) return null
                val originLen = blob[2 + ivLen].toInt() and 0xFF
                if (originLen !in 1..MAX_ORIGIN_BYTES ||
                    blob.size <= 3 + ivLen + originLen
                ) return null
                origin = String(
                    blob, 3 + ivLen, originLen, Charsets.UTF_8,
                )
                ivStart = 2
                bodyStart = 3 + ivLen + originLen
            } else {
                // 旧格式：[ivLen][iv][cipher]，没有 origin，只能同源迁移。
                if (!allowUnbound) return null
                ivLen = version
                if (ivLen !in 1..32) return null
                bodyStart = 1 + ivLen
                if (blob.size <= bodyStart) return null
            }
            val expected = expectedOrigin?.let { originOf(it) }
            if (expected != null && origin != null && origin != expected) {
                return null
            }
            val iv = blob.copyOfRange(ivStart, ivStart + ivLen)
            val body = blob.copyOfRange(bodyStart, blob.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            if (origin != null) cipher.updateAAD(origin.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(body), Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /** 对话页切模型：可同时切换 Provider；只改默认值，不动地址与密钥。 */
    fun setModel(
        context: Context,
        providerId: String,
        model: String,
    ): AgentProvider = synchronized(saveLock) {
        val clean = model.trim()
        if (clean.isEmpty() || clean.length > 128) {
            throw IllegalArgumentException("BAD_MODEL")
        }
        val known = configsLocked(context)
        val id = providerId.ifEmpty { activeIdLocked(context) }
        val index = known.indexOfFirst { it.id == id }
        if (index < 0) throw IllegalArgumentException("NO_PROVIDER")
        val current = known[index]
        val models = (listOf(clean) + current.models).distinct().take(MAX_MODELS)
        val updated = current.copy(model = clean, models = models)
        val next = known.toMutableList().also { it[index] = updated }
        if (!writeConfigsLocked(context, next, id)) {
            throw IllegalStateException("cannot save the model")
        }
        toProvider(context, updated)
    }

    /** 展示用掩码：只露首尾两位，帮助用户认出是哪把 key。 */
    fun keyPreview(context: Context, providerId: String, baseUrl: String): String {
        val key = apiKey(context, providerId, expectedOrigin = baseUrl) ?: return ""
        if (key.length < 8) return "•".repeat(8)
        return key.take(4) + "••••••" + key.takeLast(4)
    }

    /** 凭据是否可用于当前地址：文件存在不代表能解密，也不代表同源。 */
    fun credentialState(context: Context, providerId: String, baseUrl: String): String {
        if (!keyFile(context, providerId).isFile) return "missing"
        if (baseUrl.trim().isEmpty()) return "missing"
        val key = apiKey(context, providerId, expectedOrigin = baseUrl)
        return if (key.isNullOrEmpty()) "rebindRequired" else "usable"
    }

    fun endpoint(
        protocol: String = PROTOCOL_OPENAI,
        baseUrl: String,
    ): String {
        val base = baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return ""
        return if (protocol == PROTOCOL_ANTHROPIC) {
            when {
                base.endsWith("/messages") -> base
                base.endsWith("/v1") -> "$base/messages"
                else -> "$base/v1/messages"
            }
        } else {
            if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        }
    }

    /** 兼容旧调用：只给 baseUrl 时按 OpenAI 端点。 */
    fun endpoint(baseUrl: String): String = endpoint(PROTOCOL_OPENAI, baseUrl)

    /** 出站地址接受 HTTP/HTTPS 根路径：拒绝凭据、query、fragment。 */
    fun normalizeBaseUrl(raw: String): String {
        val input = raw.trim().trimEnd('/')
        if (input.isEmpty() || input.startsWith('/')) throw IllegalArgumentException("BAD_URL")
        val text = if ("://" in input) input else "https://$input"
        if (text.length > 512) throw IllegalArgumentException("BAD_URL")
        val uri = runCatching { URI(text) }.getOrNull()
            ?: throw IllegalArgumentException("BAD_URL")
        if (uri.scheme?.lowercase() !in setOf("http", "https")) throw IllegalArgumentException("BAD_URL")
        if (uri.host.isNullOrEmpty()) throw IllegalArgumentException("BAD_URL")
        if (uri.port == 0 || uri.port > 65535) throw IllegalArgumentException("BAD_URL")
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) {
            throw IllegalArgumentException("BAD_URL")
        }
        return text
    }

    fun originOf(url: String): String = runCatching {
        val uri = URI(url)
        val port = when {
            uri.port == -1 -> if (uri.scheme.equals("http", ignoreCase = true)) 80 else 443
            uri.port in 1..65535 -> uri.port
            else -> return@runCatching ""
        }
        (uri.scheme ?: "").lowercase() + "://" + uri.host.orEmpty().lowercase() + ":" + port
    }.getOrDefault("")

    /** 每个 Provider 一把 key；id 为空时返回旧单 Provider 文件名（迁移用）。 */
    private fun keyFile(context: Context, providerId: String) =
        File(
            File(context.noBackupFilesDir, "keyboard-agent"),
            if (providerId.isEmpty()) KEY_FILE else "provider-$providerId.key",
        ).apply {
            parentFile?.mkdirs()
        }

    /** 加密并写入唯一临时文件；调用方在配置提交后 rename 成活动 key。 */
    private fun stageKey(
        context: Context,
        providerId: String,
        key: String,
        origin: String,
    ): File {
        val originBytes = origin.toByteArray(Charsets.UTF_8)
        if (originBytes.size !in 1..MAX_ORIGIN_BYTES) {
            throw IllegalArgumentException("BAD_URL")
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        // origin 也纳入 GCM 认证：单独改明文头会导致解密失败。
        cipher.updateAAD(originBytes)
        val body = cipher.doFinal(key.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        if (iv.size !in 1..32) throw IllegalStateException("unexpected IV")
        val file = keyFile(context, providerId)
        val tmp = File(file.parentFile, "${file.name}.${System.nanoTime()}.tmp")
        tmp.outputStream().use { out ->
            out.write(BLOB_ORIGIN)
            out.write(iv.size)
            out.write(iv)
            out.write(originBytes.size)
            out.write(originBytes)
            out.write(body)
        }
        return tmp
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}
