package com.feelime.ime.update

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class ReleaseRouteProbeTest {
    private val apk = "https://github.com/feelime/feelime/releases/download/v1.6.0/feelime-v1.6.0-full.apk"

    @Test fun onlyMatchingTaggedAssetsAreAllowed() {
        assertTrue(ReleaseRouteProbe.isAsset(apk))
        assertTrue(ReleaseRouteProbe.isDownload("https://ghproxy.net/" + apk.replace("full", "thin")))
        for (bad in listOf(apk + "?x", apk + "/../x", apk.replace("v1.6.0-full", "v1.7.0-full"),
            "https://example.com/$apk", apk.replace("github.com", "github.com.example.com"))) {
            assertFalse(ReleaseRouteProbe.isDownload(bad))
        }
    }

    @Test fun requiresWholeRangeAndZipSignature() {
        val size = ReleaseRouteProbe.SAMPLE
        val bytes = ByteArray(size)
        byteArrayOf(80,75,3,4).copyInto(bytes)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            check(r.header("Range") == "bytes=0-${size - 1}")
            val data = when (r.url.host) {
                "gh-proxy.com" -> bytes.copyOf(42)
                "ghproxy.net" -> ByteArray(size)
                else -> bytes
            }
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1)
                .header("Content-Range","bytes 0-${size - 1}/9999999")
                .code(if (r.url.host == "ghfast.top") 200 else 206)
                .message("test").body(data.toResponseBody()).build()
        }.build()
        val latch = CountDownLatch(4)
        val results = ConcurrentHashMap<String, Boolean>()
        ReleaseRouteProbe(client).start(apk) { id, rate ->
            results[id] = rate != null && rate > 0
            latch.countDown()
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        assertEquals(mapOf("direct" to true, "ghproxy" to false, "proxyNet" to false, "fast" to false), results)
    }
}
