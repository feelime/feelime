package com.feelime.ime.backup

import java.io.ByteArrayOutputStream
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.util.Base64
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * WebDAV 云端备份传输层（issue #43，2026-10-09）。
 *
 * WebDAV 就是 HTTP 加几个动词（PUT 写 / GET 读 / PROPFIND 列目录），
 * [HttpURLConnection] 直写、零新依赖。Basic 认证——Digest-only 的服务
 * 器 v1 不支持（UI 文案提示）。纯传输层：组包与恢复仍走 [UserdataBackup]，
 * 语义与本地导入导出完全一致。
 *
 * 用户裁定的两条硬语义（2026-10-09）：
 * 1. 备份不覆盖历史——文件名带时间戳（[backupFileName]）；
 * 2. 恢复前列出远端备份让用户挑（[list]，UI 逐条出恢复按钮）。
 *
 * 凭据存设备私有 prefs（`webdav_backup`），**不进备份包**——备份 JSON
 * 用户可手工编辑/转发，密码不能随之旅行（UserdataBackup.PREFS_FILES
 * 白名单不含它）。
 */
object WebDavBackup {
    /** 备份文件名前缀（列目录时按它过滤，忽略服务器上其它文件）。 */
    const val FILE_PREFIX = "feelime-backup-"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 30_000
    /** GET 的有界读取（与本地导入 MAX_BACKUP_BYTES 同量级，防内存炸弹）。 */
    const val MAX_GET_BYTES = 64L * 1024 * 1024

    /** 共享客户端：连接复用；重定向关闭——3xx 统一走本对象的单跳跟随
     *  （HttpURLConnection 只对 GET 自动跟随且拒收 PROPFIND——Android
     *  的实现限定标准方法集，ProtocolException 定罪于 2026-10-10 AVD
     *  实测，已整体迁 okhttp）。 */
    private val client = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /** PROPFIND 的零长请求体（Content-Length: 0，服务器端普遍要求）。 */
    private val EMPTY_BODY = ByteArray(0).toRequestBody(null)

    data class Config(val url: String, val user: String, val password: String,
                      val dir: String = DIR_NAME) {
        /** 地址规整：去空白、去尾斜杠——列表/上传的 URL 拼接统一走它。 */
        val base: String get() = url.trim().trimEnd('/')
        val valid: Boolean get() = base.startsWith("http://") || base.startsWith("https://")
        val isHttp get() = base.startsWith("http://")
    }

    /** 子目录名规整（用户可改）：去首尾斜杠、压多余斜杠；「..」/「.」
     *  段与含空白/加号的段（URL 表单编码不可靠往返，与备份文件名同
     *  规）一律整体回退默认；空串=写 base 根（普通服务器可用，坚果云
     *  之类根不可写的由 PUT 真实失败暴露）。 */
    internal fun normalizeDir(raw: String?): String {
        // null=未存过（升级用户）→ 默认子目录；空串=用户显式选择写根。
        if (raw == null) return DIR_NAME
        val segments = raw.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return ""
        val bad = segments.any { seg ->
            seg == "." || seg == ".." || seg.contains('+') ||
                seg.any { it.isWhitespace() }
        }
        return if (bad) DIR_NAME else segments.joinToString("/").take(64)
    }

    data class Entry(val name: String, val size: Long, val modified: String)

    sealed class Outcome<out T> {
        data class Ok<out T>(val value: T) : Outcome<T>()
        data class Fail(val code: String, val detail: String = "") : Outcome<Nothing>()
    }

    /** 单次 HTTP 往返的统一产物：状态码 + 消息 + 头（重定向 Location 用）
     *  + 响应体（PROPFIND 用）。 */
    private data class Response(
        val code: Int,
        val message: String,
        val body: ByteArray?,
        val headers: Map<String, String>? = null,
    )

    /** 时间戳文件名（本地时区，秒级——同秒两次备份才可能撞名，撞名即
     *  PUT 覆盖同文件，语义可接受）。 */
    fun backupFileName(now: java.time.LocalDateTime = java.time.LocalDateTime.now()): String {
        val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(now)
        return "$FILE_PREFIX$stamp.json"
    }

    /** 连接性/凭据探测：PROPFIND Depth 0。207/200 视为可达且认证通过。 */
    fun test(config: Config): Outcome<Boolean> = interpret(config, "PROPFIND", "", depth = "0") { resp ->
        when (resp.code) {
            207, 200 -> Outcome.Ok(true)
            else -> null
        }
    }

    /** 上传一份备份（PUT）。overwrite=false 时带 If-None-Match:* 让
     *  服务器仲裁重名（412→CONFLICT）——客户端名单可能过期/拉取失败，
     *  「覆盖必须经用户确认」的最终裁判在服务器端，不吃列表竞态。
     *
     *  文件一律写进固定子目录（[DIR_NAME]）：坚果云等服务器根目录对
     *  PUT 回 404（文件必须位于目录内，2026-10-10 账号实测定罪——
     *  PROPFIND 根目录正常所以「测试连接」通过、保存必失败），先
     *  MKCOL 幂等建目录再写。 */
    fun put(config: Config, name: String, bytes: ByteArray, overwrite: Boolean = false): Outcome<String> {
        ensureDir(config)
        return exchange(config, "PUT", fileUrl(config, name), body = bytes, noClobber = !overwrite)
            .let { outcome ->
                when (outcome) {
                    is Outcome.Ok -> if (outcome.value.code == 412) Outcome.Fail("CONFLICT")
                    else if (outcome.value.code in 200..299) Outcome.Ok(name)
                    else Outcome.Fail("HTTP_${outcome.value.code}", outcome.value.message)
                    is Outcome.Fail -> outcome
                }
            }
    }

    /** 备份子目录：坚果云等「根目录不可直写」服务器需要文件位于目录
     *  内；统一走固定子目录让远端结构可预测（普通服务器多一层目录，
     *  MKCOL 幂等无副作用）。ASCII 常量，不参与 URL 编码。 */
    const val DIR_NAME = "feelime-backup"

    internal fun dirUrl(config: Config): String = if (config.dir.isEmpty()) {
        config.base + "/"
    } else {
        config.base + "/" + config.dir.split('/')
            .joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8") } + "/"
    }

    /** 子目录内文件的绝对 URL（name 在拼接处编码；绝对 URL 进
     *  [exchangeOnce] 不再二次编码）。dir 为空时与根直写同路径。 */
    internal fun fileUrl(config: Config, name: String): String =
        dirUrl(config) + java.net.URLEncoder.encode(name, "UTF-8")

    /** MKCOL 幂等：201 新建 / 405 已存在 / 其它（403 根目录只读等）不
     *  阻断——PUT 自身会给出真实失败码。 */
    private fun ensureDir(config: Config) {
        exchange(config, "MKCOL", dirUrl(config))
    }

    /** 列出远端备份（PROPFIND Depth 1 + 前缀过滤，按文件名倒序=最新在前）。
     *  子目录（新布局）与 base 根（1.3.9 直写布局）合并：子目录版优先、
     *  按名去重；两层都列不到且有硬失败才报错（子目录 404=从未备份，
     *  不是错误）。 */
    fun list(config: Config): Outcome<List<Entry>> {
        val entries = LinkedHashMap<String, Entry>()
        var authDetail: String? = null
        var hardFail: Outcome.Fail? = null
        for (url in listOf(dirUrl(config), config.base)) {
            val outcome = exchange(config, "PROPFIND", url, depth = "1")
            when (outcome) {
                is Outcome.Ok -> when (outcome.value.code) {
                    207, 200 -> {
                        val files = parsePropfind(outcome.value.body?.toString(Charsets.UTF_8).orEmpty())
                        if (files == null) {
                            if (hardFail == null) hardFail = Outcome.Fail("BAD_LIST")
                            continue
                        }
                        files.filter { it.name.startsWith(FILE_PREFIX) && it.name.endsWith(".json") }
                            .forEach { entries.putIfAbsent(it.name, it) }
                    }
                    401, 403 -> authDetail = authDetail ?: outcome.value.message
                    404 -> if (url == config.base && hardFail == null) hardFail = Outcome.Fail("NOT_FOUND")
                    else -> if (hardFail == null) {
                        hardFail = Outcome.Fail("HTTP_${outcome.value.code}", outcome.value.message)
                    }
                }
                is Outcome.Fail -> if (outcome.code != "HTTP_404" && hardFail == null) {
                    hardFail = outcome
                }
            }
        }
        if (entries.isEmpty()) {
            authDetail?.let { return Outcome.Fail("AUTH", it) }
            hardFail?.let { return it }
        }
        return Outcome.Ok(entries.values.sortedByDescending { it.name })
    }

    /** 下载一份备份（有界读取，[MAX_GET_BYTES]）。先取子目录（新布局），
     *  404 回落 base 根（1.3.9 布局）——对调用方透明。 */
    fun get(config: Config, name: String): Outcome<ByteArray> {
        val outcome = exchange(config, "GET", fileUrl(config, name), maxBody = MAX_GET_BYTES)
        val final = if (outcome is Outcome.Ok && outcome.value.code == 404) {
            exchange(config, "GET", name, maxBody = MAX_GET_BYTES)
        } else outcome
        return when (final) {
            is Outcome.Fail -> final
            is Outcome.Ok -> when (final.value.code) {
                200 -> Outcome.Ok(final.value.body ?: ByteArray(0))
                401, 403 -> Outcome.Fail("AUTH", final.value.message)
                404 -> Outcome.Fail("NOT_FOUND", final.value.message)
                else -> Outcome.Fail("HTTP_${final.value.code}", final.value.message)
            }
        }
    }

    /** 把状态码翻译成失败码（test/list/get 共用口径）。 */
    private inline fun <T> interpret(
        config: Config,
        method: String,
        name: String,
        depth: String? = null,
        map: (Response) -> Outcome<T>?,
    ): Outcome<T> {
        val outcome = exchange(config, method, name, depth = depth)
        return when (outcome) {
            is Outcome.Fail -> outcome
            is Outcome.Ok -> map(outcome.value) ?: when (outcome.value.code) {
                401, 403 -> Outcome.Fail("AUTH", outcome.value.message)
                404 -> Outcome.Fail("NOT_FOUND", outcome.value.message)
                405 -> Outcome.Fail("NO_DAV", outcome.value.message)
                else -> Outcome.Fail("HTTP_${outcome.value.code}", outcome.value.message)
            }
        }
    }

    /** HTTP 往返公共壳（带单跳重定向跟随）：认证头/超时/动词/请求体；
     *  响应体流式有界读回（[maxBody] 判 Content-Length 头 + 实读双重
     *  防线，防超大响应撑爆内存——GET 下载路径的安全闸）。
     *  重定向：HttpURLConnection 只对 GET 自动跟随，PROPFIND/PUT 的
     *  301/302/307/308 要自己跟（实测：反代对无尾斜杠目录回 301，
     *  app 的地址规整恰好会去掉尾斜杠）。只跟一跳，防环。 */
    private fun exchange(
        config: Config,
        method: String,
        name: String,
        depth: String? = null,
        body: ByteArray? = null,
        maxBody: Long = 4L * 1024 * 1024,
        noClobber: Boolean = false,
    ): Outcome<Response> = exchangeOnce(config, method, name, depth, body, maxBody, noClobber).let { first ->
        val location = (first as? Outcome.Ok)?.value?.takeIf { it.code in 301..308 }
            ?.let { resp -> redirectTarget(config, name, resp) } ?: return first
        exchangeOnce(config, method, location, depth, body, maxBody, noClobber)
    }

    /** 301/302/307/308 的 Location 解析（相对路径按 base 补全）。
     *  只跟同源（scheme+host 一致）目标：重定向是服务器可控的，凭据与
     *  备份正文不能被带去第二台主机，也不能 https→http 降级明文重发。 */
    private fun redirectTarget(config: Config, name: String, resp: Response): String? {
        val location = resp.headers?.get("Location") ?: return null
        if (location.isBlank()) return null
        val resolved = when {
            location.startsWith("http://") || location.startsWith("https://") -> location
            // 根相对（/x）：按 origin（scheme://host）解析，不是拼到 base 后面。
            location.startsWith("/") ->
                Regex("^(https?://[^/]+)").find(config.base)?.groupValues?.get(1)
                    ?.let { it + location }
            // 相对当前路径的形态罕见，不跟（宁可不跟随也不错拼）。
            else -> null
        } ?: return null
        val baseOrigin = Regex("^(https?://[^/]+)").find(config.base)?.groupValues?.get(1)
            ?: return null
        val targetOrigin = Regex("^(https?://[^/]+)").find(resolved)?.groupValues?.get(1)
            ?: return null
        return if (targetOrigin.equals(baseOrigin, ignoreCase = true)) resolved else null
    }

    private fun exchangeOnce(
        config: Config,
        method: String,
        name: String,
        depth: String? = null,
        body: ByteArray? = null,
        maxBody: Long = 4L * 1024 * 1024,
        noClobber: Boolean = false,
    ): Outcome<Response> {
        return try {
            val target = when {
                name.startsWith("http://") || name.startsWith("https://") -> name
                name.isEmpty() -> config.base
                else -> config.base + "/" + java.net.URLEncoder.encode(name, "UTF-8")
            }
            val builder = Request.Builder()
                .url(target)
                .header("Authorization", basicAuth(config))
                .header("User-Agent", "feelime-backup/1")
            depth?.let { builder.header("Depth", it) }
            if (noClobber) builder.header("If-None-Match", "*")
            when {
                body != null -> builder.method(method, body.toRequestBody(null))
                method == "PROPFIND" -> builder.method(method, EMPTY_BODY)
                else -> builder.method(method, null)
            }
            client.newCall(builder.build()).execute().use { response ->
                val code = response.code
                val message = (response.message ?: "").take(80)
                val declared = response.header("Content-Length")?.toLongOrNull() ?: -1L
                if (declared > maxBody) return Outcome.Fail("TOO_LARGE", "Content-Length=$declared")
                var overflow = false
                // 读体异常不吞（runCatching→null 会把断连/超时变成「成功的
                // 空响应」：PROPFIND 得到空目录、重名检查被架空）——直接
                // 抛给外层 catch 统一按 NETWORK 失败。
                val respBody = response.body?.byteStream()?.use { input ->
                    val buffer = ByteArrayOutputStream()
                    val chunk = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(chunk)
                        if (read < 0) break
                        total += read
                        if (total > maxBody) {
                            overflow = true
                            break
                        }
                        buffer.write(chunk, 0, read)
                    }
                    buffer.toByteArray()
                }
                if (overflow) return Outcome.Fail("TOO_LARGE")
                val headerMap = HashMap<String, String>()
                listOf("Location").forEach { key ->
                    response.header(key)?.let { headerMap[key] = it }
                }
                Outcome.Ok(Response(code, message, respBody, headerMap))
            }
        } catch (failure: Throwable) {
            Outcome.Fail("NETWORK", failure.javaClass.simpleName + ": " + (failure.message ?: "").take(80))
        }
    }

    private fun basicAuth(config: Config): String =
        "Basic " + Base64.getEncoder().encodeToString(
            "${config.user}:${config.password}".toByteArray(Charsets.UTF_8))

    /** A valid empty multistatus is distinct from an unreadable directory response. */
    internal fun parsePropfind(xml: String): List<Entry>? {
        // Directory listings never need a DTD or external entities.
        if (xml.isBlank() || "<!DOCTYPE" in xml) return null
        val entries = ArrayList<Entry>()
        val handler = object : DefaultHandler() {
            var depth = 0
            var response = false
            var collection = false
            var failed = false
            var href = ""
            var size = -1L
            var modified = ""
            val text = StringBuilder()

            override fun startElement(uri: String, local: String, qName: String, attrs: Attributes) {
                depth++
                if (depth == 1 && local != "multistatus") throw SAXException("Expected multistatus")
                if (depth == 2 && local == "response") {
                    response = true
                    collection = false
                    failed = false
                    href = ""
                    size = -1
                    modified = ""
                }
                if (response && local == "collection") collection = true
                text.setLength(0)
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (response) text.append(ch, start, length)
            }

            override fun endElement(uri: String, local: String, qName: String) {
                if (response) when {
                    depth == 3 && local == "status" ->
                        failed = !text.toString().trim().substringAfter(' ').trimStart().startsWith("2")
                    depth == 3 && local == "href" -> href = text.toString().trim()
                    local == "getcontentlength" -> size = text.toString().trim().toLongOrNull() ?: size
                    local == "getlastmodified" -> modified = text.toString().trim()
                    depth == 2 -> {
                        response = false
                        if (!collection && !failed) fileName(href)?.let { entries.add(Entry(it, size, modified)) }
                    }
                }
                depth--
            }
        }
        return try {
            val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
            parser.parse(InputSource(xml.removePrefix("\uFEFF").reader()), handler)
            entries
        } catch (_: SAXException) {
            null
        }
    }

    private fun fileName(href: String): String? {
        val segment = href.substringBefore('?').substringBefore('#').substringAfterLast('/')
        val name = try {
            java.net.URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8")
        } catch (_: IllegalArgumentException) {
            return null
        }
        return name.takeIf { it.isNotEmpty() && '/' !in it }
    }
}
