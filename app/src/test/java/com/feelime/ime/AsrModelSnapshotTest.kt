package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AsrModelSnapshotTest {
    private fun manifest(version: String = "1", digest: String = "a".repeat(64)) = ModelManifest(
        AsrModelSnapshot.ROLES.map { role ->
            ModelSpec(role, role, role, version,
                listOf(ModelFileSpec("$role/model.onnx", digest, 100)), sources = emptyMap(), urls = emptyList())
        },
    )

    @Test
    fun unchangedChoiceReusesTheWholeChain() {
        val first = AsrModelSnapshot.capture(ModelBackend.AUTO, manifest()) { ModelSource.Assets }
        val next = AsrModelSnapshot.capture(ModelBackend.AUTO, manifest()) { ModelSource.Assets }
        assertEquals(first, next)
    }

    @Test
    fun backendSwitchInvalidatesEvenWhenBothResolveToTheSameDownloadedDirectory() {
        val source = ModelSource.Directory("models")
        val automatic = AsrModelSnapshot.capture(ModelBackend.AUTO, manifest()) { source }
        val remote = AsrModelSnapshot.capture(ModelBackend.REMOTE, manifest()) { source }
        assertNotEquals(automatic, remote)
    }

    @Test
    fun optionalModelDownloadedAfterFirstRecordingInvalidatesChain() {
        val before = AsrModelSnapshot.capture(ModelBackend.REMOTE, manifest()) {
            if (it == "asr-streaming") ModelSource.Directory("models") else null
        }
        val after = AsrModelSnapshot.capture(ModelBackend.REMOTE, manifest()) { ModelSource.Directory("models") }
        assertNull(before.sourceFor("asr-final"))
        assertNotEquals(before, after)
    }

    @Test
    fun samePathAndByteSizeWithNewVersionOrHashRequiresReload() {
        val source = ModelSource.Directory("models")
        val first = AsrModelSnapshot.capture(ModelBackend.REMOTE, manifest()) { source }
        val version = AsrModelSnapshot.capture(ModelBackend.REMOTE, manifest(version = "2")) { source }
        val content = AsrModelSnapshot.capture(ModelBackend.REMOTE, manifest(digest = "b".repeat(64))) { source }
        assertNotEquals(first, version)
        assertNotEquals(first, content)
    }

    @Test
    fun snapshotKeepsLoadedSourceWhenSettingsLaterChange() {
        var source: ModelSource? = ModelSource.Assets
        val first = AsrModelSnapshot.capture(ModelBackend.AUTO, manifest()) { source }
        source = ModelSource.Directory("models")
        val next = AsrModelSnapshot.capture(ModelBackend.REMOTE, manifest()) { source }
        assertEquals(ModelSource.Assets, first.sourceFor("asr-streaming"))
        assertEquals(source, next.sourceFor("asr-streaming"))
        assertNotEquals(first, next)
    }

    /** Both engines' roles present, DEFAULT-shaped manifest plus the X-ASR
     *  final role (issue #120). */
    private fun fullManifest() = ModelManifest(
        (AsrModelSnapshot.ROLES + AsrModelSnapshot.XASR_ROLES).map { role ->
            ModelSpec(role, role, role, "1",
                listOf(ModelFileSpec("$role/model.onnx", "a".repeat(64), 100)))
        },
    )

    @Test
    fun engineSwitchInvalidatesEvenWithIdenticalSources() {
        val source = ModelSource.Directory("models")
        val default = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT) { source }
        val xasr = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.XASR) { source }
        assertNotEquals(default, xasr)
        assertEquals(AsrEngineKind.XASR, xasr.effectiveEngine())
        assertEquals("asr-final", AsrEngineKind.DEFAULT.finalRole())
        assertEquals("asr-final-xasr", AsrEngineKind.XASR.finalRole())
        assertNull(AsrEngineKind.XASR.punctuationRole())
    }

    @Test
    fun defaultEngineIgnoresXasrRoleChanges() {
        // Installing or removing X-ASR while DEFAULT is selected must not
        // rebuild the warm chain.
        val before = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT) {
            if (it == "asr-final-xasr") null else ModelSource.Assets
        }
        val after = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT) { ModelSource.Assets }
        assertEquals(before, after)
    }

    @Test
    fun xasrWithoutItsFinalModelFallsBackToDefaultUntilInstalled() {
        val missing = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.XASR) {
            if (it == "asr-final-xasr") null else ModelSource.Assets
        }
        assertEquals(AsrEngineKind.DEFAULT, missing.effectiveEngine())
        val installed = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.XASR) { ModelSource.Assets }
        assertEquals(AsrEngineKind.XASR, installed.effectiveEngine())
        assertNotEquals(missing, installed)
    }

    @Test
    fun engineWireValues() {
        assertEquals(AsrEngineKind.XASR, AsrEngineKind.fromValue("xasr"))
        assertEquals(AsrEngineKind.DEFAULT, AsrEngineKind.fromValue("default"))
        assertEquals(AsrEngineKind.DEFAULT, AsrEngineKind.fromValue("nonsense"))
        assertEquals(AsrEngineKind.DEFAULT, AsrEngineKind.fromValue(null))
    }
}
