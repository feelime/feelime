package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest

/** Mirror failover must survive every failure path - connect
 * errors, HTTP error codes, 416, mid-stream truncation - not just the two
 * exception-free ones. The fetcher runs against a fake transport. */
class ModelStoreDownloadTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val listener = object : ModelStore.Listener {
        override fun onProgress(modelId: String, doneBytes: Long, totalBytes: Long) = Unit
        override fun onFinished(modelId: String, state: ModelStore.State, error: String?) = Unit
    }

    private fun spec(vararg urls: String) = ModelSpec(
        id = "m", title = "m", role = "asr-streaming", version = "1",
        files = listOf(ModelFileSpec("dir/file.bin", sha256(PAYLOAD), PAYLOAD.size.toLong())),
        urls = urls.toList(),
    )

    private fun fetcher(factory: ModelConnectionFactory, allowHttp: Boolean = true) =
        ModelFileFetcher(factory, allowHttp, isCancelled = { false })

    private fun dest() = File(tmp.root, "file.bin")

    @Test fun `automatic speed probe reads bounded real payload and closes transport`() {
        var readBytes = 0
        var disconnected = false
        var requested = ""
        val factory = object : ModelConnectionFactory {
            override fun open(url: URI, rangeFrom: Long): ModelConnection {
                requested = url.toString()
                return object : ModelConnection {
                    override val responseCode = 200
                    override fun body() = object : InputStream() {
                        override fun read(): Int { readBytes++; return 1 }
                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                            readBytes += length
                            return length
                        }
                    }
                    override fun disconnect() { disconnected = true }
                }
            }
        }
        val file = spec().files.first().copy(downloadPath = "encoder.gz", downloadParts = 2)
        assertTrue(ModelSourceSpeedTester(factory, true).probeDownload("https://mirror/models/", file)!! > 0)
        assertEquals("https://mirror/models/encoder.gz.part01", requested)
        assertEquals(256 * 1024, readBytes)
        assertTrue(disconnected)
    }

    @Test fun `automatic speed probe rejects failed and empty responses`() {
        val file = spec().files.first()
        for (response in listOf(FakeResponse(404), FakeResponse(200))) {
            assertNull(ModelSourceSpeedTester(FakeFactory(mutableListOf(response)), true)
                .probeDownload("https://mirror/models/", file))
        }
    }

    /** Open throws / returns a scripted code+bytes per call, per mirror. */
    private class FakeFactory(val scripts: MutableList<FakeResponse>) : ModelConnectionFactory {
        val opened = mutableListOf<Pair<String, Long>>() // url to rangeFrom
        override fun open(url: URI, rangeFrom: Long): ModelConnection {
            opened.add(url.toString() to rangeFrom)
            val response = scripts.removeFirstOrNull()
                ?: throw IOException("no script for $url")
            return response.connection(rangeFrom)
        }
    }

    private class FakeResponse(
        private val code: Int,
        private val bytes: ByteArray = ByteArray(0),
        private val boom: Boolean = false,
        private val truncateTo: Int = -1,
    ) {
        fun connection(rangeFrom: Long): ModelConnection {
            if (boom) throw IOException("connection failed")
            return object : ModelConnection {
                override val responseCode get() = code
                override fun body(): InputStream {
                    // Resume-aware: a Range request gets the tail of the
                    // payload so 206 reads like a real server.
                    val slice = if (rangeFrom > 0) {
                        bytes.copyOfRange(rangeFrom.toInt(), bytes.size)
                    } else {
                        bytes
                    }
                    val data = if (truncateTo >= 0) slice.copyOf(truncateTo) else slice
                    return ByteArrayInputStream(data)
                }
                override fun disconnect() = Unit
            }
        }
    }

    @Test
    fun `first mirror unreachable falls through to the second`() {
        val factory = FakeFactory(mutableListOf(
            FakeResponse(code = 0, boom = true),
            FakeResponse(200, PAYLOAD),
        ))
        val file = dest()
        fetcher(factory).fetch(spec("https://a/", "https://b/"),
            spec("https://a/", "https://b/").files[0], file, listener, 0)
        assertEquals(sha256(file), sha256(PAYLOAD))
        assertFalse(File(tmp.root, "file.bin.part").exists())
    }

    @Test
    fun `http error code falls through to the next mirror`() {
        val factory = FakeFactory(mutableListOf(
            FakeResponse(500),
            FakeResponse(200, PAYLOAD),
        ))
        fetcher(factory).fetch(spec("https://a/", "https://b/"),
            spec("https://a/", "https://b/").files[0], dest(), listener, 0)
        assertEquals(sha256(dest()), sha256(PAYLOAD))
    }

    @Test
    fun `complete but corrupt mirror falls through and restarts from zero`() {
        val corrupt = PAYLOAD.copyOf().also { it[0] = (it[0].toInt() xor 0x7f).toByte() }
        val factory = FakeFactory(mutableListOf(
            FakeResponse(200, corrupt),
            FakeResponse(200, PAYLOAD),
        ))
        fetcher(factory).fetch(spec("https://bad/", "https://good/"),
            spec("https://bad/", "https://good/").files[0], dest(), listener, 0)
        assertEquals(
            listOf(
                "https://bad/dir/file.bin" to 0L,
                "https://good/dir/file.bin" to 0L,
            ),
            factory.opened,
        )
        assertEquals(sha256(dest()), sha256(PAYLOAD))
    }

    @Test
    fun `range not satisfiable restarts clean on the next mirror`() {
        // A stale partial of unknown origin: the first mirror is asked to
        // resume from its length, answers 416, and the next mirror starts
        // from byte zero.
        File(tmp.root, "file.bin.part").writeBytes("stale-part".toByteArray())
        val factory = FakeFactory(mutableListOf(
            FakeResponse(416),
            FakeResponse(200, PAYLOAD),
        ))
        fetcher(factory).fetch(spec("https://a/", "https://b/"),
            spec("https://a/", "https://b/").files[0], dest(), listener, 0)
        assertEquals(listOf("https://a/dir/file.bin" to 10L, "https://b/dir/file.bin" to 0L), factory.opened)
        assertEquals(sha256(dest()), sha256(PAYLOAD))
    }

    @Test
    fun `complete but corrupt leftover is dropped before the first mirror`() {
        // Same length as the wire file, wrong bytes. The first (and here
        // only) mirror must still be asked from byte zero instead of the
        // attempt being spent on a segment that is already "complete".
        val corrupt = PAYLOAD.copyOf().also { it[5] = (it[5].toInt() xor 0x55).toByte() }
        File(tmp.root, "file.bin.part").writeBytes(corrupt)
        val factory = FakeFactory(mutableListOf(FakeResponse(200, PAYLOAD)))
        fetcher(factory).fetch(spec("https://only/"),
            spec("https://only/").files[0], dest(), listener, 0)
        assertEquals(listOf("https://only/dir/file.bin" to 0L), factory.opened)
        assertEquals(sha256(dest()), sha256(PAYLOAD))
    }

    @Test
    fun `truncated stream resumes from the part length on the next mirror`() {
        val factory = FakeFactory(mutableListOf(
            // First mirror dies mid-stream: half the payload on disk.
            FakeResponse(200, PAYLOAD, truncateTo = PAYLOAD.size / 2),
            // Second mirror is asked for the remainder (Range = part length).
            FakeResponse(206, PAYLOAD),
        ))
        fetcher(factory).fetch(spec("https://a/", "https://b/"),
            spec("https://a/", "https://b/").files[0], dest(), listener, 0)
        val (_, range) = factory.opened[1]
        assertEquals(PAYLOAD.size / 2.toLong(), range)
        assertEquals(sha256(dest()), sha256(PAYLOAD))
    }

    @Test
    fun `exhausted mirrors rethrow the last error`() {
        val factory = FakeFactory(mutableListOf(
            FakeResponse(code = 0, boom = true),
            FakeResponse(503),
        ))
        val error = runCatching {
            fetcher(factory).fetch(spec("https://a/", "https://b/"),
                spec("https://a/", "https://b/").files[0], dest(), listener, 0)
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertTrue(error!!.message!!.contains("503"))
    }

    @Test
    fun `plain http mirrors are skipped when not allowed`() {
        val factory = FakeFactory(mutableListOf(
            FakeResponse(200, PAYLOAD),
        ))
        fetcher(factory, allowHttp = false).fetch(spec("http://insecure/", "https://b/"),
            spec("http://insecure/", "https://b/").files[0], dest(), listener, 0)
        // The http prefix never even opened a connection.
        assertEquals(listOf("https://b/dir/file.bin" to 0L), factory.opened)
    }

    @Test
    fun `download path can differ from the local engine path`() {
        val model = spec("https://mirror/").copy(
            files = listOf(
                ModelFileSpec(
                    path = "asr-model/encoder.int8.onnx",
                    sha256 = sha256(PAYLOAD),
                    bytes = PAYLOAD.size.toLong(),
                    downloadPath = "encoder-epoch-99-avg-1.int8.onnx",
                ),
            ),
        )
        val factory = FakeFactory(mutableListOf(FakeResponse(200, PAYLOAD)))
        fetcher(factory).fetch(model, model.files.single(), dest(), listener, 0)
        assertEquals(
            "https://mirror/encoder-epoch-99-avg-1.int8.onnx" to 0L,
            factory.opened.single(),
        )
    }

    private fun sha256(file: File): String = sha256(file.readBytes())

    @Test
    fun `network not approved opens no mirror`() {
        val factory = FakeFactory(mutableListOf(FakeResponse(200, PAYLOAD)))
        val model = spec("https://a/", "https://b/")
        val error = runCatching {
            ModelFileFetcher(factory, false, { false },
                checkNetwork = { throw ModelDownloadNetworkChanged() })
                .fetch(model, model.files.single(), dest(), listener, 0)
        }.exceptionOrNull()
        assertTrue(error is ModelDownloadNetworkChanged)
        assertTrue(factory.opened.isEmpty())
        assertFalse(dest().exists())
    }

    @Test
    fun `network switch stops stream without mirror fallback and approved retry resumes`() {
        var approved = true
        val factory = FakeFactory(mutableListOf(FakeResponse(200, PAYLOAD)))
        val model = spec("https://a/", "https://b/")
        val progress = object : ModelStore.Listener {
            override fun onProgress(modelId: String, doneBytes: Long, totalBytes: Long) {
                approved = false
            }
            override fun onFinished(modelId: String, state: ModelStore.State, error: String?) = Unit
        }
        val error = runCatching {
            ModelFileFetcher(factory, false, { false }, checkNetwork = {
                if (!approved) throw ModelDownloadNetworkChanged()
            }).fetch(model, model.files.single(), dest(), progress, 0)
        }.exceptionOrNull()
        assertTrue(error is ModelDownloadNetworkChanged)
        assertEquals(1, factory.opened.size)
        assertFalse(dest().exists())
        val partialBytes = File(tmp.root, "file.bin.part").length()
        assertTrue(partialBytes in 1 until PAYLOAD.size.toLong())

        val resumed = FakeFactory(mutableListOf(FakeResponse(206, PAYLOAD)))
        fetcher(resumed).fetch(model, model.files.single(), dest(), listener, 0)
        assertEquals(partialBytes, resumed.opened.single().second)
        assertEquals(sha256(PAYLOAD), sha256(dest()))
    }

    private fun gzipFileSpec(): ModelFileSpec {
        val gz = ByteArrayOutputStream().use { buffer ->
            java.util.zip.GZIPOutputStream(buffer).use { it.write(PAYLOAD) }
            buffer.toByteArray()
        }
        return ModelFileSpec(
            path = "asr-model/encoder.int8.onnx",
            sha256 = sha256(PAYLOAD),
            bytes = PAYLOAD.size.toLong(),
            downloadPath = "encoder-epoch-99-avg-1.int8.onnx.gz",
            gunzip = true,
            downloadSha256 = sha256(gz),
            downloadBytesOverride = gz.size.toLong(),
        )
    }

    @Test
    fun `gzip-backed file verifies wire digest and gunzips to raw content`() {
        val spec = gzipFileSpec()
        val gz = ByteArrayOutputStream().use { buffer ->
            java.util.zip.GZIPOutputStream(buffer).use { it.write(PAYLOAD) }
            buffer.toByteArray()
        }
        val model = spec("https://a/").copy(files = listOf(spec))
        fetcher(FakeFactory(mutableListOf(FakeResponse(200, gz))))
            .fetch(model, spec, dest(), listener, 0)
        assertEquals(sha256(PAYLOAD), sha256(dest()))
        assertFalse(File(tmp.root, "file.bin.part").exists())
    }

    @Test
    fun `corrupt gzip wire digest restarts from zero on the next mirror`() {
        val spec = gzipFileSpec()
        val goodGz = ByteArrayOutputStream().use { buffer ->
            java.util.zip.GZIPOutputStream(buffer).use { it.write(PAYLOAD) }
            buffer.toByteArray()
        }
        val corruptGz = goodGz.copyOf().also { it[2] = (it[2].toInt() xor 0x5a).toByte() }
        val model = spec("https://bad/", "https://good/").copy(files = listOf(spec))
        val factory = FakeFactory(mutableListOf(
            FakeResponse(200, corruptGz),
            FakeResponse(200, goodGz),
        ))
        fetcher(factory).fetch(model, spec, dest(), listener, 0)
        assertEquals(
            listOf(
                "https://bad/${spec.downloadPath}" to 0L,
                "https://good/${spec.downloadPath}" to 0L,
            ),
            factory.opened,
        )
        assertEquals(sha256(PAYLOAD), sha256(dest()))
    }

    @Test
    fun `speed tester measures elapsed ms and maps failures to null`() {
        class ScriptFactory(val code: Int, val boom: Boolean = false) : ModelConnectionFactory {
            override fun open(url: URI, rangeFrom: Long): ModelConnection {
                if (boom) throw IOException("connect failed")
                return object : ModelConnection {
                    override val responseCode get() = code
                    override fun body(): InputStream = ByteArrayInputStream("{}".toByteArray())
                    override fun disconnect() = Unit
                }
            }
        }
        val tester = ModelSourceSpeedTester(ScriptFactory(200), allowHttp = false)
        assertTrue(tester.probe("https://fast/", MODEL_SPEED_PROBE_FILE)!! >= 0)
        assertNull(ModelSourceSpeedTester(ScriptFactory(503), allowHttp = false)
            .probe("https://slow/", MODEL_SPEED_PROBE_FILE))
        assertNull(tester.probe("http://lan/", MODEL_SPEED_PROBE_FILE))
        assertNull(ModelSourceSpeedTester(ScriptFactory(200, boom = true), allowHttp = false)
            .probe("https://boom/", MODEL_SPEED_PROBE_FILE))
        // custom 源允许回退探测 base 本身（metainfo 404 时目录列表 200）。
        val custom = ModelSourceSpeedTester(ScriptFactory(200), allowHttp = true)
        assertTrue(custom.probeSource("http://lan/models/", isCustom = true) != null)
        assertNull(ModelSourceSpeedTester(ScriptFactory(404), allowHttp = false)
            .probeSource("https://metainfo404/", isCustom = false))
    }

    @Test
    fun `complete wire part left by a cancelled gunzip is installed without network`() {
        val spec = gzipFileSpec()
        val gz = ByteArrayOutputStream().use { buffer ->
            java.util.zip.GZIPOutputStream(buffer).use { it.write(PAYLOAD) }
            buffer.toByteArray()
        }
        val model = spec("https://a/").copy(files = listOf(spec))
        File(tmp.root, "file.bin.part").writeBytes(gz)
        // 工厂没有任何脚本：任何网络请求都会抛 no script，经复用路径不该触网。
        fetcher(FakeFactory(mutableListOf()))
            .fetch(model, spec, dest(), listener, 0)
        assertEquals(sha256(PAYLOAD), sha256(dest()))
        assertFalse(File(tmp.root, "file.bin.part").exists())
    }

    private fun gzipBytes(): ByteArray = ByteArrayOutputStream().use { buffer ->
        java.util.zip.GZIPOutputStream(buffer).use { it.write(PAYLOAD) }
        buffer.toByteArray()
    }

    /** 两段等分的分卷 gzip 文件（Gitee 100MB 附件上限口径）。 */
    private fun splitFileSpec(gz: ByteArray) = ModelFileSpec(
        path = "asr-model/encoder.int8.onnx",
        sha256 = sha256(PAYLOAD),
        bytes = PAYLOAD.size.toLong(),
        downloadPath = "encoder.int8.onnx.gz",
        gunzip = true,
        downloadSha256 = sha256(gz),
        downloadBytesOverride = gz.size.toLong(),
        downloadParts = 2,
    )

    @Test
    fun `split file fetches each segment on its own and assembles across mirrors`() {
        val gz = gzipBytes()
        val each = (gz.size + 1) / 2
        val file = splitFileSpec(gz)
        val model = spec("https://a/", "https://b/").copy(files = listOf(file))
        val factory = FakeFactory(mutableListOf(
            FakeResponse(200, gz.copyOfRange(0, each)),
            FakeResponse(code = 0, boom = true), // a: part02 unreachable
            // b: part01 is already complete and not reopened; part02 from here.
            FakeResponse(200, gz.copyOfRange(each, gz.size)),
        ))
        val progress = mutableListOf<Long>()
        val recording = object : ModelStore.Listener {
            override fun onProgress(modelId: String, doneBytes: Long, totalBytes: Long) {
                assertEquals(gz.size.toLong(), totalBytes)
                progress += doneBytes
            }
            override fun onFinished(modelId: String, state: ModelStore.State, error: String?) = Unit
        }
        fetcher(factory).fetch(model, file, dest(), recording, 0)
        assertEquals(
            listOf(
                "https://a/encoder.int8.onnx.gz.part01" to 0L,
                "https://a/encoder.int8.onnx.gz.part02" to 0L,
                "https://b/encoder.int8.onnx.gz.part02" to 0L,
            ),
            factory.opened,
        )
        assertEquals(sha256(PAYLOAD), sha256(dest()))
        // Progress counts the second segment on top of the first, never
        // restarting from zero when the mirror changes.
        assertEquals(gz.size.toLong(), progress.last())
        assertEquals(progress.sorted(), progress)
        assertFalse(File(tmp.root, "file.bin.part").exists())
        assertFalse(File(tmp.root, "file.bin.part1").exists())
        assertFalse(File(tmp.root, "file.bin.part2").exists())
    }

    @Test
    fun `split file resumes a truncated segment from its length on the next mirror`() {
        val gz = gzipBytes()
        val each = (gz.size + 1) / 2
        val file = splitFileSpec(gz)
        val model = spec("https://a/", "https://b/").copy(files = listOf(file))
        val factory = FakeFactory(mutableListOf(
            FakeResponse(200, gz.copyOfRange(0, each)),
            FakeResponse(200, gz.copyOfRange(each, gz.size), truncateTo = 10),
            FakeResponse(206, gz.copyOfRange(each, gz.size)),
        ))
        fetcher(factory).fetch(model, file, dest(), listener, 0)
        assertEquals("https://b/encoder.int8.onnx.gz.part02" to 10L, factory.opened.last())
        assertEquals(sha256(PAYLOAD), sha256(dest()))
    }

    @Test
    fun `split file with a corrupt segment restarts every segment from zero`() {
        val gz = gzipBytes()
        val each = (gz.size + 1) / 2
        val corrupt = gz.copyOfRange(each, gz.size).also { it[0] = (it[0].toInt() xor 0x7f).toByte() }
        val file = splitFileSpec(gz)
        val model = spec("https://bad/", "https://good/").copy(files = listOf(file))
        val factory = FakeFactory(mutableListOf(
            FakeResponse(200, gz.copyOfRange(0, each)),
            FakeResponse(200, corrupt),
            FakeResponse(200, gz.copyOfRange(0, each)),
            FakeResponse(200, gz.copyOfRange(each, gz.size)),
        ))
        fetcher(factory).fetch(model, file, dest(), listener, 0)
        assertEquals(
            listOf(
                "https://bad/encoder.int8.onnx.gz.part01" to 0L,
                "https://bad/encoder.int8.onnx.gz.part02" to 0L,
                "https://good/encoder.int8.onnx.gz.part01" to 0L,
                "https://good/encoder.int8.onnx.gz.part02" to 0L,
            ),
            factory.opened,
        )
        assertEquals(sha256(PAYLOAD), sha256(dest()))
    }

    @Test
    fun `split file stops the mirror at the first failed segment and keeps progress monotonic`() {
        val gz = gzipBytes()
        val each = (gz.size + 1) / 2
        val file = splitFileSpec(gz)
        val model = spec("https://a/", "https://b/").copy(files = listOf(file))
        val factory = FakeFactory(mutableListOf(
            // a: part01 dies after 2 bytes; part02 is NOT asked on this mirror.
            FakeResponse(200, gz.copyOfRange(0, each), truncateTo = 2),
            // b: part01 resumes from 2, then part02 from zero.
            FakeResponse(206, gz.copyOfRange(0, each)),
            FakeResponse(200, gz.copyOfRange(each, gz.size)),
        ))
        val progress = mutableListOf<Long>()
        val recording = object : ModelStore.Listener {
            override fun onProgress(modelId: String, doneBytes: Long, totalBytes: Long) { progress += doneBytes }
            override fun onFinished(modelId: String, state: ModelStore.State, error: String?) = Unit
        }
        fetcher(factory).fetch(model, file, dest(), recording, 0)
        assertEquals(
            listOf(
                "https://a/encoder.int8.onnx.gz.part01" to 0L,
                "https://b/encoder.int8.onnx.gz.part01" to 2L,
                "https://b/encoder.int8.onnx.gz.part02" to 0L,
            ),
            factory.opened,
        )
        assertEquals(progress.sorted(), progress)
        assertEquals(gz.size.toLong(), progress.last())
        assertEquals(sha256(PAYLOAD), sha256(dest()))
    }

    @Test
    fun `overlong segment body is cut and never reports past the total`() {
        val gz = gzipBytes()
        val each = (gz.size + 1) / 2
        val file = splitFileSpec(gz)
        val model = spec("https://a/").copy(files = listOf(file))
        val padded = gz.copyOfRange(each, gz.size) + ByteArray(4096) { 7 }
        val factory = FakeFactory(mutableListOf(
            FakeResponse(200, gz.copyOfRange(0, each)),
            FakeResponse(200, padded),
        ))
        val progress = mutableListOf<Long>()
        val recording = object : ModelStore.Listener {
            override fun onProgress(modelId: String, doneBytes: Long, totalBytes: Long) { progress += doneBytes }
            override fun onFinished(modelId: String, state: ModelStore.State, error: String?) = Unit
        }
        fetcher(factory).fetch(model, file, dest(), recording, 0)
        assertTrue(progress.all { it <= gz.size })
        assertEquals(gz.size.toLong(), progress.last())
        assertEquals(sha256(PAYLOAD), sha256(dest()))
    }

    @Test
    fun `complete but corrupt split leftover is reassembled from zero on the first mirror`() {
        val gz = gzipBytes()
        val each = (gz.size + 1) / 2
        val file = splitFileSpec(gz)
        val model = spec("https://only/").copy(files = listOf(file))
        File(tmp.root, "file.bin.part1").writeBytes(gz.copyOfRange(0, each))
        File(tmp.root, "file.bin.part2").writeBytes(gz.copyOfRange(each, gz.size).also { it[0] = (it[0].toInt() xor 0x7f).toByte() })
        val factory = FakeFactory(mutableListOf(
            FakeResponse(200, gz.copyOfRange(0, each)),
            FakeResponse(200, gz.copyOfRange(each, gz.size)),
        ))
        fetcher(factory).fetch(model, file, dest(), listener, 0)
        assertEquals(
            listOf("https://only/encoder.int8.onnx.gz.part01" to 0L, "https://only/encoder.int8.onnx.gz.part02" to 0L),
            factory.opened,
        )
        assertEquals(sha256(PAYLOAD), sha256(dest()))
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    companion object {
        val PAYLOAD = ByteArray(200_000) { (it % 251).toByte() }
    }
}
