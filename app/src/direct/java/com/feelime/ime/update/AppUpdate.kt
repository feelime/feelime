package com.feelime.ime.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/** Only the direct flavor may hand a verified upgrade to the system installer. */
internal class AppUpdate(private val context: Context, private val report: (Int) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var transfer: okhttp3.Call? = null
    private val client by lazy {
        OkHttpClient.Builder().followSslRedirects(false).callTimeout(15, TimeUnit.MINUTES).build()
    }

    @Synchronized fun close() {
        closed = true
        transfer?.cancel()
    }

    @Synchronized fun start(url: String) {
        if (closed || transfer != null || !ReleaseRouteProbe.isDownload(url)) return
        val call = client.newCall(Request.Builder().url(url).build())
        transfer = call
        report(0)
        client.dispatcher.executorService.execute {
            val result = runCatching {
                val dir = File(context.cacheDir, "updates").apply { mkdirs() }
                val file = File(dir, url.substringAfterLast('/'))
                val expected = file.name.removePrefix("feelime-v").substringBefore('-')
                dir.listFiles()?.filter { it != file && it.lastModified() < System.currentTimeMillis() - 86400000L }
                    ?.forEach { it.delete() }
                if (!file.exists() || !valid(file, expected)) {
                    val tmp = File.createTempFile("download", ".apk", dir)
                    try {
                        call.execute().use { response ->
                            check(response.code == 200)
                            val body = checkNotNull(response.body)
                            val size = body.contentLength()
                            var total = 0L
                            var progress = 0
                            body.byteStream().use { input ->
                                tmp.outputStream().use { out ->
                                    val buffer = ByteArray(65536)
                                    while (true) {
                                        val n = input.read(buffer)
                                        if (n < 0) break
                                        total += n
                                        check(total <= 512L * 1024 * 1024 && !closed)
                                        out.write(buffer, 0, n)
                                        val percent = if (size > 0) (total * 99 / size).toInt() else 0
                                        if (percent > progress) {
                                            progress = percent
                                            report(progress)
                                        }
                                    }
                                }
                            }
                            check(size < 0 || size == total)
                        }
                        check(valid(tmp, expected) && !closed && tmp.renameTo(file))
                    } finally {
                        tmp.delete()
                    }
                }
                file
            }
            main.post {
                synchronized(this) { transfer = null }
                if (closed) return@post
                runCatching {
                    val activity = context as Activity
                    check(!activity.isFinishing && !activity.isDestroyed && activity.hasWindowFocus())
                    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", result.getOrThrow())
                    activity.startActivity(Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    report(100)
                }.onFailure { report(-1) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun valid(file: File, expected: String): Boolean {
        val pm = context.packageManager
        val current = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        val apk = pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES) ?: return false
        return acceptsUpdate(current.packageName, current.versionCode, current.signatures, expected,
            apk.packageName, apk.versionCode, apk.signatures, apk.versionName)
    }
}

internal fun <T> acceptsUpdate(
    installedPackage: String, installedCode: Int, installedSigners: Array<T>?, expected: String,
    candidatePackage: String, candidateCode: Int, candidateSigners: Array<T>?, version: String?,
): Boolean = candidatePackage == installedPackage && version == expected && candidateCode > installedCode &&
    !installedSigners.isNullOrEmpty() && installedSigners.contentEquals(candidateSigners)
