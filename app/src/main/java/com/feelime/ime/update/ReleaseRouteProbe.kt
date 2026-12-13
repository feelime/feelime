package com.feelime.ime.update

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** The renderer supplies a release asset, never an arbitrary probe host. */
internal class ReleaseRouteProbe(private val client: OkHttpClient = defaultClient) {
    companion object {
        const val SAMPLE = 128 * 1024
        val routes = mapOf(
            "direct" to "",
            "ghproxy" to "https://gh-proxy.com/",
            "proxyNet" to "https://ghproxy.net/",
            "fast" to "https://ghfast.top/",
        )
        private val asset = Regex("""https://github\.com/feelime/feelime/releases/download/(v[0-9]+\.[0-9]+\.[0-9]+)/feelime-\1-(thin|full)\.apk""")
        private val defaultClient by lazy {
            OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS)
                .followSslRedirects(false).build()
        }
        fun isAsset(url: String) = asset.matches(url)
        fun isDownload(url: String) = routes.values.any { url.startsWith(it) && isAsset(url.removePrefix(it)) }
    }

    private val calls = mutableListOf<Call>()

    @Synchronized
    fun cancel() {
        calls.forEach { it.cancel() }
        calls.clear()
    }

    /** Each successful result measures the same APK prefix including connection time.
     * Report failures too, so a caller can finish when no mirror supports ranges. */
    @Synchronized
    fun start(url: String, result: (String, Long?) -> Unit) {
        cancel()
        if (!isAsset(url)) return
        for ((route, prefix) in routes) {
            val request = Request.Builder().url(prefix + url)
                .header("Range", "bytes=0-${SAMPLE - 1}").header("Accept-Encoding", "identity").build()
            val call = client.newCall(request)
            calls += call
            val start = System.nanoTime()
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!call.isCanceled()) result(route, null)
                }
                override fun onResponse(call: Call, response: Response) {
                    val rate = runCatching {
                        response.use {
                            if (it.code != 206 || it.header("Content-Range")?.startsWith("bytes 0-${SAMPLE - 1}/") != true) return@use null
                            val source = it.body?.source() ?: return@use null
                            if (source.readInt() != 0x504b0304) return@use null
                            source.skip((SAMPLE - 4).toLong())
                            val nanos = maxOf(1, System.nanoTime() - start)
                            SAMPLE * 1_000_000_000L / nanos
                        }
                    }.getOrNull()
                    if (!call.isCanceled()) result(route, rate)
                }
            })
        }
    }
}
