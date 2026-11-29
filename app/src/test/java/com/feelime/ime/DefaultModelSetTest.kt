package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 标准引擎的三件在设置页合成一张卡片：成员来自仓库清单的三个 role，卡片
 *  状态和「还需下载多少」由成员状态汇总（DefaultModelSet.summarize）。 */
class DefaultModelSetTest {

    private fun spec(role: String, bytes: Long, downloadBytes: Long = bytes) = ModelSpec(
        id = role, title = role, role = role, version = "1",
        files = listOf(ModelFileSpec("$role/model.onnx", "a".repeat(64), bytes, downloadBytesOverride = downloadBytes)),
    )

    private val streaming = spec("asr-streaming", 300)
    private val final = spec("asr-final", 200, downloadBytes = 150)
    private val punct = spec("punctuation", 100)

    @Test
    fun membersAreTheRepoManifestDefaultRolesInRoleOrder() {
        val repo = java.io.File("../models/manifest.json")
        // 非 app/ 工作目录的运行环境：明确记为跳过，不假装通过。
        assumeTrue("repo manifest not found from this working directory", repo.isFile)
        val members = DefaultModelSet.members(ModelManifest.parse(repo.readText()))
        assertEquals(AsrEngineKind.DEFAULT_ROLES, members.map { it.role })
        assertEquals(
            listOf("streaming-zipformer-bilingual-zh-en", "paraformer-zh-small", "offline-punct-zh-en"),
            members.map { it.id },
        )
        // 仓库清单的摘要值是占位（本地 dev-models.sh 回填），这里只看 role 与顺序。
        assertTrue(members.all { it.importable })
    }

    @Test
    fun membersSkipRolesTheManifestDoesNotHave() {
        val manifest = ModelManifest(listOf(streaming, spec("asr-xasr-streaming", 400)))
        assertEquals(listOf(streaming), DefaultModelSet.members(manifest))
        assertEquals(emptyList<ModelSpec>(), DefaultModelSet.members(ModelManifest(emptyList())))
    }

    @Test
    fun membersAreTrimmedByRecognitionMode() {
        val manifest = ModelManifest(listOf(streaming, final, punct))
        assertEquals(listOf(streaming, final, punct),
            DefaultModelSet.members(manifest, AsrRecognitionMode.TWO_PASS))
        assertEquals(listOf(streaming),
            DefaultModelSet.members(manifest, AsrRecognitionMode.STREAMING_ONLY))
        assertEquals(listOf(final, punct),
            DefaultModelSet.members(manifest, AsrRecognitionMode.FINAL_ONLY))
    }

    @Test
    fun xasrSetMembersAreTheXasrRoles() {
        val streaming = spec("asr-xasr-streaming", 300)
        val final = spec("asr-xasr-final", 200)
        val manifest = ModelManifest(listOf(streaming, final, this.streaming, this.final, this.punct))
        assertEquals(listOf("asr-xasr-streaming", "asr-xasr-final", "punctuation"),
            XasrModelSet.members(manifest, AsrRecognitionMode.TWO_PASS).map { it.role })
        assertEquals(listOf("asr-xasr-streaming"),
            XasrModelSet.members(manifest, AsrRecognitionMode.STREAMING_ONLY).map { it.role })
        assertEquals(listOf("asr-xasr-final", "punctuation"),
            XasrModelSet.members(manifest, AsrRecognitionMode.FINAL_ONLY).map { it.role })
    }

    @Test
    fun cardStateSummarizesTheMembers() {
        fun card(vararg states: ModelStore.State) =
            DefaultModelSet.summarize(listOf(streaming, final, punct).zip(states)).state
        assertEquals("built_in", card(ModelStore.State.BUILT_IN, ModelStore.State.BUILT_IN, ModelStore.State.BUILT_IN))
        assertEquals("installed", card(ModelStore.State.BUILT_IN, ModelStore.State.INSTALLED, ModelStore.State.INSTALLED))
        assertEquals("partial", card(ModelStore.State.INSTALLED, ModelStore.State.MISSING, ModelStore.State.MISSING))
        assertEquals("missing", card(ModelStore.State.MISSING, ModelStore.State.MISSING, ModelStore.State.MISSING))
        assertEquals("broken", card(ModelStore.State.INSTALLED, ModelStore.State.BROKEN, ModelStore.State.INSTALLED))
        // 下过的文件坏了要说清楚，哪怕一件都没就绪（动作同样是重新下载）。
        assertEquals("broken", card(ModelStore.State.BROKEN, ModelStore.State.MISSING, ModelStore.State.MISSING))
        assertEquals("broken", card(ModelStore.State.BROKEN, ModelStore.State.BROKEN, ModelStore.State.BROKEN))
        assertEquals("downloading", card(ModelStore.State.DOWNLOADING, ModelStore.State.MISSING, ModelStore.State.INSTALLED))
        assertEquals("importing", card(ModelStore.State.MISSING, ModelStore.State.IMPORTING, ModelStore.State.MISSING))
        assertEquals("missing", DefaultModelSet.summarize(emptyList()).state)
    }

    @Test
    fun downloadBytesCountOnlyTheMembersThatStillNeedOne() {
        val summary = DefaultModelSet.summarize(
            listOf(streaming to ModelStore.State.INSTALLED, final to ModelStore.State.BROKEN, punct to ModelStore.State.MISSING),
        )
        // 有文件异常的成员时卡片说「异常」（点重新下载会把异常的和缺的一起补）。
        assertEquals("broken", summary.state)
        assertEquals(1, summary.ready)
        assertEquals(3, summary.total)
        assertEquals(600L, summary.sizeBytes)
        // 整句纠错的压缩体积 150 + 标点 100；已装好的流式不计。
        assertEquals(250L, summary.downloadBytes)
        assertEquals(0L, DefaultModelSet.summarize(listOf(streaming to ModelStore.State.BUILT_IN)).downloadBytes)
    }

    @Test
    fun bundledAndInstalledMembersNeedNoDownload() {
        assertFalse(DefaultModelSet.needsDownload(ModelStore.State.BUILT_IN))
        assertFalse(DefaultModelSet.needsDownload(ModelStore.State.INSTALLED))
        for (state in listOf(
            ModelStore.State.MISSING,
            ModelStore.State.BROKEN,
            ModelStore.State.DOWNLOADING,
            ModelStore.State.IMPORTING,
        )) {
            assertTrue(state.name, DefaultModelSet.needsDownload(state))
        }
    }
}
