package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** design §12.3: the manifest/record parsing is pure Kotlin (PanelCodec
 * precedent) so the JVM suite pins the exact shapes the downloader, the
 * settings UI, and the engines depend on. */
class ModelManifestTest {

    private val manifestJson = """
        {
          "version": 1,
          "models": [
            {
              "id": "streaming-zipformer-bilingual-zh-en",
              "title": "流式语音识别（中英）",
              "role": "asr-streaming",
              "version": "2023-02-20",
              "files": [
                {"path": "asr-model/encoder.int8.onnx", "downloadPath": "encoder-epoch-99-avg-1.int8.onnx.gz",
                 "gunzip": true, "downloadSha256": "${"c".repeat(64)}", "downloadBytes": 456789,
                 "sha256": "${"a".repeat(64)}", "bytes": 123456},
                {"path": "asr-model/tokens.txt", "sha256": "${"b".repeat(64)}", "bytes": 789}
              ],
              "sources": {
                "gitee": "https://gitee.example/distribution/releases/download/asr-streaming-zh-en/",
                "github": "https://github.example/distribution/releases/download/asr-streaming-zh-en/",
                "ghproxy": "https://proxy.example/https://github.example/distribution/releases/download/asr-streaming-zh-en/"
              },
              "urls": [
                "https://lan-mirror.example/f/asr-model/"
              ]
            },
            {"id": "broken", "files": [], "sources": {}}
          ]
        }
    """.trimIndent()

    @Test
    fun parsesRepoShapedManifest() {
        val manifest = ModelManifest.parse(manifestJson)
        assertEquals(1, manifest.models.size)
        val model = manifest.models.single()
        assertEquals("streaming-zipformer-bilingual-zh-en", model.id)
        assertEquals("流式语音识别（中英）", model.title)
        assertEquals("asr-streaming", model.role)
        assertEquals("asr-model", model.dir)
        assertEquals(2, model.files.size)
        assertEquals(123456L + 789L, model.totalBytes)
        // gzip 存放的文件按 wire 侧（压缩后）字节数计入下载量。
        assertEquals(456789L + 789L, model.totalDownloadBytes)
        assertEquals(listOf("encoder.int8.onnx", "tokens.txt"), model.files.map { it.path.substringAfter('/') })
        assertEquals("encoder-epoch-99-avg-1.int8.onnx.gz", model.files.first().downloadPath)
        val encoder = model.files.single { it.path == "asr-model/encoder.int8.onnx" }
        assertTrue(encoder.gunzip)
        assertEquals("c".repeat(64), encoder.wireSha256)
        assertEquals(456789L, encoder.downloadBytes)
        assertEquals(3, model.sources.size)
        assertEquals(
            "https://gitee.example/distribution/releases/download/asr-streaming-zh-en/",
            model.sources["gitee"],
        )
        assertEquals(1, model.urls.size)
        assertTrue(model.verified)
        assertEquals(model, manifest.byRole("asr-streaming"))
        assertNull(manifest.byRole("asr-final"))
    }

    @Test
    fun placeholderDigestsReadUnverified() {
        // The repo manifest ships "SEE-DEV-MODELS" until the build fills real
        // digests - downloadSync must refuse these.
        val json = """{"models":[{"id":"m","role":"r","files":[{"path":"d/f","sha256":"SEE-DEV-MODELS","bytes":0}],"sources":{"gitee":"https://x/"}}]}"""
        val model = ModelManifest.parse(json).models.single()
        assertFalse(model.verified)
    }

    @Test
    fun gunzipWithoutStaticWireDigestDropsTheModel() {
        // gzip 存放必须带 downloadSha256/downloadBytes（distribution 附件
        // 口径）；缺失 = 清单坏档，整个条目按不可用处理，不做裸下。
        val json = """
            {"models":[{"id":"m","role":"r","files":[
              {"path":"asr-model/encoder.int8.onnx","sha256":"${"a".repeat(64)}","bytes":10,
               "downloadPath":"encoder.gz","gunzip":true}
            ],"sources":{"gitee":"https://example.test/"}}]}
        """.trimIndent()

        assertEquals(0, ModelManifest.parse(json).models.size)
    }

    @Test
    fun downloadPartsDefaultToOneAndNeedWireBytes() {
        fun json(bytes: Int, fileBody: String) = """
            {"models":[{"id":"m","role":"r","files":[
              {"path":"cyime/encoder.int8.onnx", "sha256": "${"a".repeat(64)}", "bytes": $bytes, $fileBody}
            ],"sources":{"gitee":"https://example.test/"}}]}
        """.trimIndent()
        val wire = """ "downloadSha256": "${"c".repeat(64)}", "downloadBytes": 20 """
        fun single(bytes: Int = 10, body: String) =
            ModelManifest.parse(json(bytes, body)).models.single().files.single()
        assertEquals(1, single(body = "$wire, \"gunzip\": true").downloadParts)
        val split = single(body = "$wire, \"gunzip\": true, \"downloadParts\": 2")
        assertEquals(2, split.downloadParts)
        assertEquals(20L, split.downloadBytes)
        // 普通（非 gzip）分卷文件按自身字节数等分。
        val plainSplit = single(body = " \"downloadPath\": \"encoder.onnx\", \"downloadParts\": 2 ")
        assertEquals(2, plainSplit.downloadParts)
        assertEquals(10L, plainSplit.downloadBytes)
        // 连自身字节数都没有的分卷 = 坏档，整个条目不可用。
        assertEquals(0, ModelManifest.parse(json(0, " \"downloadPath\": \"e\", \"downloadParts\": 2 ")).models.size)
    }

    /** distribution 频道形状（gitee 默认源 + gunzip 外层静态指纹）：仓库
     * manifest 与 feelime/distribution 的发布产物必须一一对应——encoder 换
     * 版时本测试会失败，提醒先重发布频道再改清单。 */
    @Test
    fun repoManifestPinsDistributionChannelShape() {
        val repo = java.io.File("../models/manifest.json")
        if (!repo.isFile) return // 非 app/ 工作目录的运行环境跳过
        val manifest = ModelManifest.parse(repo.readText())
        val streaming = manifest.byRole("asr-streaming") ?: return
        assertEquals("2023-02-20", streaming.version)
        val encoder = streaming.files.single { it.gunzip }
        assertEquals("asr-model/encoder.int8.onnx", encoder.path)
        assertEquals("encoder-epoch-99-avg-1.int8.onnx.gz", encoder.downloadPath)
        // 已发布 .gz 附件的外层指纹（feelime/distribution 两端同值）。
        assertEquals(91524142L, encoder.downloadBytes)
        assertEquals(
            "7f5acf8cc2f8073d1887f8bf6cceaa3b41effe3e180ad3d7bf8fae832af441be",
            encoder.downloadSha256,
        )
        // The old engine is download-only, so its installed digest must also be pinned.
        assertEquals("f559f422d970323e0c266aaa3c56cf6d1a3a4bc0c0822124727686c1e43e9447", encoder.sha256)
        assertEquals(105276499L, encoder.bytes)
        for (source in listOf("gitee", "github", "ghproxy")) {
            val base = streaming.sources[source] ?: throw AssertionError("missing source $source")
            assertTrue(base.endsWith("/"))
        }
        assertEquals(
            "https://gitee.com/feelime/distribution/releases/download/asr-streaming-zh-en/",
            streaming.sources["gitee"],
        )
        assertEquals(
            MODEL_DISTRIBUTION_ROOTS["gitee"]!! + "asr-streaming-zh-en/",
            streaming.sources["gitee"],
        )
        // 手写条目同样迁移到 distribution（原 gitee.com/feelime/models）。
        val handwriting = manifest.byRole("handwriting-rec") ?: return
        assertEquals(
            "https://gitee.com/feelime/distribution/releases/download/handwriting/",
            handwriting.sources["gitee"],
        )
        assertEquals("model.onnx", handwriting.files.single().downloadPath)
        assertEquals(6613389L, handwriting.files.single().bytes)
        assertEquals(
            "04bf65859482f2e9f4836fb872c5a881940a8f6f81bd0994542187617793e932",
            handwriting.files.single().sha256,
        )
    }

    /** X-ASR 两件（#124）支持下载或本地导入，仓库清单里的指纹就是
     * 发布口径：内外两层都钉死，换模型文件必须先重发布频道
     * （asr-xasr-streaming / asr-xasr-final，两个 encoder 的 .gz 各对半分卷）
     * 再同步改这里。模型文件的 sha256 与 X-ASR 上游（Gilgamesh-J/X-ASR，
     * Apache-2.0）导出的文件一致。 */
    @Test
    fun repoManifestPinsXasrChannels() {
        val repo = java.io.File("../models/manifest.json")
        if (!repo.isFile) return // 非 app/ 工作目录的运行环境跳过
        val manifest = ModelManifest.parse(repo.readText())

        val streaming = manifest.byRole(AsrEngineKind.XASR.streamingRole) ?: throw AssertionError("missing asr-xasr-streaming")
        assertEquals("x-asr-punct-streaming-zh-en", streaming.id)
        assertEquals("xasr-punct-streaming", streaming.dir)
        assertTrue(streaming.verified)
        assertTrue(streaming.importable)
        // 落盘路径 = AsrEngine.xasrStreamingConfig 读的路径。
        assertEquals(
            listOf(
                "xasr-punct-streaming/encoder.int8.onnx", "xasr-punct-streaming/decoder.onnx", "xasr-punct-streaming/joiner.int8.onnx",
                "xasr-punct-streaming/tokens.txt", "xasr-punct-streaming/bpe.model",
            ),
            streaming.files.map { it.path },
        )
        // 频道里的文件名互不重复，且非压缩文件按同名平铺。
        assertEquals(streaming.files.size, streaming.files.map { it.downloadPath }.distinct().size)
        assertTrue(streaming.files.filterNot { it.gunzip }.all { it.downloadPath == it.path.substringAfter('/') })
        val streamEncoder = streaming.files.single { it.path == "xasr-punct-streaming/encoder.int8.onnx" }
        assertEquals("encoder.int8.onnx.gz", streamEncoder.downloadPath)
        assertEquals(2, streamEncoder.downloadParts)
        assertEquals(116523947L, streamEncoder.downloadBytes)
        assertEquals(
            "9d2eca200f7ede330b81b31d48ccdc427c35d0cfaf3b57641ac5a43381f337a9",
            streamEncoder.downloadSha256,
        )
        assertEquals(155276576L, streamEncoder.bytes)
        assertEquals(
            "017e3cf23097302dbc57ebd72cf4a209cf55c367920669e2d9ce9c0381a96ddd",
            streamEncoder.sha256,
        )
        assertEquals(169345153L, streaming.totalBytes)
        assertEquals(130592524L, streaming.totalDownloadBytes)
        for (source in listOf("gitee", "github", "ghproxy")) {
            val base = streaming.sources[source] ?: throw AssertionError("missing source $source")
            assertTrue(base.endsWith("/"))
        }
        assertEquals(MODEL_DISTRIBUTION_ROOTS["gitee"]!! + "asr-xasr-punct-streaming/", streaming.sources["gitee"])

        val final = manifest.byRole(AsrEngineKind.XASR.finalRole) ?: throw AssertionError("missing asr-xasr-final")
        assertEquals("x-asr-punct-offline-zh-en", final.id)
        assertEquals("xasr-punct-final", final.dir)
        assertTrue(final.verified)
        assertTrue(final.importable)
        assertEquals(
            listOf(
                "xasr-punct-final/encoder-epoch-99-avg-1.int8.onnx", "xasr-punct-final/decoder-epoch-99-avg-1.onnx",
                "xasr-punct-final/joiner-epoch-99-avg-1.int8.onnx", "xasr-punct-final/tokens.txt", "xasr-punct-final/bpe.model",
            ),
            final.files.map { it.path },
        )
        val finalEncoder = final.files.single { it.path == "xasr-punct-final/encoder-epoch-99-avg-1.int8.onnx" }
        assertEquals("encoder-epoch-99-avg-1.int8.onnx.gz", finalEncoder.downloadPath)
        assertEquals(2, finalEncoder.downloadParts)
        assertEquals(119948744L, finalEncoder.downloadBytes)
        assertEquals(
            "916c56d308b94a263b95bde99fdb0cdcddb7ec3cef12a87ffa5d4c2a84c41693",
            finalEncoder.downloadSha256,
        )
        assertEquals(161015713L, finalEncoder.bytes)
        assertEquals(
            "7f6aa62056efd8af9da13e0faa81cd3f284d2fb2e3b63de56fd2dfd3450910dc",
            finalEncoder.sha256,
        )
        assertEquals(175084290L, final.totalBytes)
        assertEquals(134017321L, final.totalDownloadBytes)
        assertEquals(MODEL_DISTRIBUTION_ROOTS["gitee"]!! + "asr-xasr-punct-final/", final.sources["gitee"])

        val base = "https://modelscope.cn/models/feelime/X-ASR/resolve/176aaec480ab325ab087576c0e163c09ecafd9e5/"
        assertEquals(base + "asr-xasr-punct-streaming/", streaming.sources["modelscope"])
        assertEquals(base + "asr-xasr-punct-final/", final.sources["modelscope"])
        assertEquals(setOf(streaming, final), manifest.models.filter { "modelscope" in it.sources }.toSet())

        // 分卷按 ceil(wire/2) 等分，两卷都压在 Gitee 单附件 100MB 以下。
        for (encoder in listOf(streamEncoder, finalEncoder)) {
            assertTrue((encoder.downloadBytes + 1) / 2 < 100_000_000L)
        }
        // 仓库里没有其他模型占着旧的一期 role。
        assertNull(manifest.byRole("asr-final-xasr"))
    }

    @Test
    fun importableDefaultsToTrueAndOnlyAnExplicitFalseCloses() {
        fun model(extra: String) = ModelManifest.parse("""
            {"models":[{"id":"m","role":"r","files":[
              {"path":"d/model.onnx","sha256":"${"a".repeat(64)}","bytes":10}
            ]$extra}]}
        """.trimIndent()).models.single()
        assertTrue(model("").importable)
        assertTrue(model(""", "importable": true""").importable)
        assertFalse(model(""", "importable": false""").importable)
    }

    @Test
    fun modelDownloadSourceWireValuesAndLegacyMigration() {
        assertEquals(ModelDownloadSource.MODELSCOPE, ModelDownloadSource.fromValue("modelscope"))
        assertEquals(ModelDownloadSource.GITEE, ModelDownloadSource.fromValue("gitee"))
        assertEquals(ModelDownloadSource.GITEE, ModelDownloadSource.fromValue("GITEE"))
        assertEquals(ModelDownloadSource.GITHUB, ModelDownloadSource.fromValue("github"))
        assertEquals(ModelDownloadSource.GHPROXY, ModelDownloadSource.fromValue("ghproxy"))
        assertEquals(ModelDownloadSource.CUSTOM, ModelDownloadSource.fromValue("custom"))
        // Unset and legacy source defaults use automatic discovery.
        assertEquals(ModelDownloadSource.AUTO, ModelDownloadSource.fromValue(null))
        assertEquals(ModelDownloadSource.AUTO, ModelDownloadSource.fromValue("nonsense"))
        assertEquals(ModelDownloadSource.AUTO, ModelDownloadSource.fromValue("hf_mirror"))
        assertEquals(ModelDownloadSource.AUTO, ModelDownloadSource.fromValue("official"))
    }

    @Test
    fun modelBackendUsesStableWireValuesAndChannelDefaults() {
        assertEquals(ModelBackend.AUTO, ModelBackend.fromValue("AUTO"))
        assertEquals(ModelBackend.REMOTE, ModelBackend.fromValue("remote"))
        assertNull(ModelBackend.fromValue("unexpected"))
        assertEquals(ModelBackend.AUTO, ModelBackend.defaultFor(playDistribution = true))
        assertEquals(ModelBackend.REMOTE, ModelBackend.defaultFor(playDistribution = false))
        assertEquals(ModelBackend.AUTO, ModelBackend.defaultFor(
            playDistribution = false, bundledStreamingModel = true,
        ))
    }

    @Test
    fun structuralSurprisesYieldEmptyManifest() {
        assertEquals(0, ModelManifest.parse("not json at all").models.size)
        assertEquals(0, ModelManifest.parse("{}").models.size)
        assertEquals(0, ModelManifest.parse("""{"models":[{"id":"x"}]}""").models.size)
        assertEquals(0, ModelManifest.parse("""{"models":[{"id":"x","files":[{"path":"p"}]}]}""").models.size)
    }

    @Test
    fun jsonParserHandlesEscapesAndUnicode() {
        val json = """{"a":"line\nbreak 中 \"quoted\" \\ back","n":-42,"t":true,"f":false,"z":null,"list":[1,{"k":"v"}]}"""
        val root = ModelManifest.parse(json)
        assertEquals(0, root.models.size) // shape mismatch is tolerated, parse must not throw
        val parsed = JsonParser(json).parseDocument() as Map<*, *>
        assertEquals("line\nbreak 中 \"quoted\" \\ back", parsed["a"])
        assertEquals(-42L, parsed["n"])
        assertEquals(true, parsed["t"])
        assertEquals(false, parsed["f"])
        assertEquals(null, parsed["z"])
    }

    @Test
    fun installRecordRoundTrip() {
        val record = ModelStore.InstallRecord(
            id = "streaming-zipformer-bilingual-zh-en",
            version = "2023-02-20",
            files = mapOf(
                "encoder.int8.onnx" to ModelStore.InstallEntry("a".repeat(64), 123456),
                "tokens.txt" to ModelStore.InstallEntry("b".repeat(64), 789),
            ),
        )
        val parsed = ModelStore.InstallRecord.parse(record.toJson())
        assertEquals(record, parsed)
        assertNull(ModelStore.InstallRecord.parse("garbage"))
        assertNull(ModelStore.InstallRecord.parse("{}"))
    }

    @Test
    fun legacyOnlinePunctuationInstallCannotSatisfyOfflineManifest() {
        val offline = ModelSpec(
            id = "offline-punct-zh-en",
            title = "中英标点恢复",
            role = "punctuation",
            version = "2024-04-12-int8",
            files = listOf(
                ModelFileSpec(
                    path = "punctuation/model.int8.onnx",
                    sha256 = "a".repeat(64),
                    bytes = 42,
                ),
            ),
            urls = emptyList(),
        )
        val legacy = ModelStore.InstallRecord(
            id = "online-punct-en",
            version = "2024-08-06",
            files = mapOf(
                "model.int8.onnx" to ModelStore.InstallEntry("b".repeat(64), 41),
                "bpe.vocab" to ModelStore.InstallEntry("c".repeat(64), 7),
            ),
        )

        assertFalse(legacy.matches(offline))
    }
}
