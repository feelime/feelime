package com.feelime.ime

import android.content.Context
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Serves the currently active keyboard (built-in or hot-update version) from
 * the synthetic HTTPS origin. Source selection lives in KeyboardStore.
 */
class KeyboardAssetStore(private val root: File) {

    fun response(path: String): WebResourceResponse {
        // ?v=<version> 只做缓存失效（真机实录：no-store 响应头仍被
        // ColorOS WebView 的 HTTP cache 钉死旧 JS，rm built-in + 进程
        // 重启都救不回，升级 APK 后键盘停留旧版）——URL 带版本，缓存
        // key 天然随版本换。
        val relative = path.removePrefix("/keyboard/").substringBefore('?').ifBlank { "index.html" }
        if (relative.split('/').any { it == ".." || it.isBlank() }) return missing()
        if (relative !in SERVED_FILES) return missing()
        val file = File(root, relative)
        if (!file.isFile || !file.canonicalPath.startsWith(root.canonicalPath + File.separator)) return missing()
        val headers = mutableMapOf("Cache-Control" to "no-store")
        if (relative == "index.html") {
            // script-src 放行 'unsafe-inline'（#90）：index.html 的旧 WebView 探针
            // （__feelimeES flag + document.write legacy fallback）是内联脚本，
            // 'self' 单独会把它拒掉（API 28 实录：探针不执行，键盘只剩静态骨架）。
            // 本 origin 整域被拦截、connect-src 'none' 断网，页面内容只有 APK
            // 内置/热更校验资产，无任何用户可控注入面——inline 放行零实际损失。
            headers["Content-Security-Policy"] =
                "default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'self'; img-src 'self' data:; " +
                    // font-src（issue #70）：用户字体经 /keyboard/fonts/<digest>/ 同源路由。
                    "font-src 'self'; connect-src 'none'; object-src 'none'; frame-src 'none'; base-uri 'none'"
            // 注入当前版本号：index.html 自身 no-store 不被缓存，它引用
            // 的 js/css 的 URL 随 VERSION 变化。
            val version = File(root, "VERSION").takeIf { it.isFile }
                ?.readText()?.trim().takeUnless { it.isNullOrEmpty() } ?: "0"
            val html = file.readText().replace("__KB_VERSION__", version)
            return WebResourceResponse(
                mimeType(relative),
                "UTF-8",
                200,
                "OK",
                headers,
                html.byteInputStream(),
            )
        }
        return WebResourceResponse(
            mimeType(relative),
            "UTF-8",
            200,
            "OK",
            headers,
            file.inputStream(),
        )
    }

    companion object {
        // keyboard.legacy.js（#90 旧 WebView 兼容带）随探针 document.write 请求，
        // 不在白名单会 404——探针跑通了也只剩静态骨架。
        private val SERVED_FILES = setOf("index.html", "keyboard.css", "keyboard.js", "keyboard.legacy.js", "VERSION")

        /** v2 直出键面组件始终来自 APK，而不是当前（可能热更的）键盘
         *  目录——设置页预览和 IME 必须加载同一份字节。只放行精确
         *  两个路径，热更包无法覆盖。 */
        private val SHARED_FILES = setOf(
            "/addon-face/direct-layout-v2.js",
            "/addon-face/direct-layout-v2.css",
        )

        fun sharedResponse(context: Context, path: String): WebResourceResponse? {
            if (path !in SHARED_FILES) return null
            val name = path.removePrefix("/")
            val bytes = runCatching {
                context.assets.open(name).use { it.readBytes() }
            }.getOrNull() ?: return missing()
            return WebResourceResponse(
                if (name.endsWith(".css")) "text/css" else "application/javascript",
                "UTF-8",
                200,
                "OK",
                mapOf("Cache-Control" to "no-store"),
                ByteArrayInputStream(bytes),
            )
        }

        private fun missing() = WebResourceResponse(
            "text/plain",
            "UTF-8",
            404,
            "Not Found",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream("Not found".toByteArray()),
        )

        private fun mimeType(path: String) = when (path.substringAfterLast('.', "")) {
            "html" -> "text/html"
            "css" -> "text/css"
            "js" -> "application/javascript"
            else -> "application/octet-stream"
        }
    }
}
