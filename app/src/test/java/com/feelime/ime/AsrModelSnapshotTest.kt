package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AsrModelSnapshotTest {
    private fun manifest(version: String = "1", digest: String = "a".repeat(64)) = ModelManifest(
        AsrEngineKind.DEFAULT_ROLES.map { role ->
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

    @Test fun automaticModeUsesPhysicalMemoryAndPreservesManualChoices() {
        val gib = 1024L * 1024 * 1024
        assertEquals(AsrRecognitionMode.FINAL_ONLY, AsrRecognitionMode.forMemory(null, 0))
        assertEquals(AsrRecognitionMode.FINAL_ONLY, AsrRecognitionMode.forMemory(null, 8 * gib))
        assertEquals(AsrRecognitionMode.FINAL_ONLY, AsrRecognitionMode.forMemory("auto", 10 * gib - 1))
        assertEquals(AsrRecognitionMode.TWO_PASS, AsrRecognitionMode.forMemory("auto", 10 * gib))
        assertEquals(AsrRecognitionMode.TWO_PASS, AsrRecognitionMode.forMemory(null, 12 * gib))
        assertEquals(AsrRecognitionMode.FINAL_ONLY, AsrRecognitionMode.forMemory("final_only", 8 * gib))
        assertEquals(AsrRecognitionMode.STREAMING_ONLY, AsrRecognitionMode.forMemory("streaming_only", 16 * gib))
    }

    private val xasrRoles = listOf("asr-xasr-streaming", "asr-xasr-final")

    @Test fun nativePunctuationNeverRequiresTheStandalonePunctuationModel() {
        for (mode in AsrRecognitionMode.entries) {
            val snapshot = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.XASR, mode) {
                if (it == "punctuation") null else ModelSource.Assets
            }
            assertEquals(AsrEngineKind.XASR, snapshot.effectiveEngine())
        }
    }

    /** Both engines' roles present: the DEFAULT roles plus the XASR set
     *  (issue #124). */
    private fun fullManifest() = ModelManifest(
        (AsrEngineKind.DEFAULT_ROLES + xasrRoles).map { role ->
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
    }

    @Test
    fun defaultEngineIgnoresXasrRoleChanges() {
        // Installing or removing the XASR set while DEFAULT is selected must
        // not rebuild the warm chain.
        val before = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT) {
            if (it in xasrRoles) null else ModelSource.Assets
        }
        val after = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT) { ModelSource.Assets }
        assertEquals(before, after)
        assertNull(after.sourceFor(AsrEngineKind.XASR.finalRole))
    }

    @Test
    fun xasrWithoutOneModelFallsBackToDefaultUntilInstalled() {
        val missing = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.XASR) {
            if (it == AsrEngineKind.XASR.finalRole) null else ModelSource.Assets
        }
        assertEquals(AsrEngineKind.DEFAULT, missing.effectiveEngine())
        val installed = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.XASR) { ModelSource.Assets }
        assertEquals(AsrEngineKind.XASR, installed.effectiveEngine())
        assertNotEquals(missing, installed)
    }

    @Test
    fun xasrSnapshotKeepsTheDefaultRolesForItsFallback() {
        // The fallback runs on the snapshot already taken at start(); the
        // DEFAULT roles must be part of it, and their change reload the chain.
        val xasr = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.XASR) { ModelSource.Assets }
        assertEquals(ModelSource.Assets, xasr.sourceFor("asr-streaming"))
        assertEquals(ModelSource.Assets, xasr.sourceFor("asr-final"))
        assertEquals(ModelSource.Assets, xasr.sourceFor("punctuation"))
        assertEquals(ModelSource.Assets, xasr.sourceFor(AsrEngineKind.XASR.streamingRole))
        val withoutFinal = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.XASR) {
            if (it == "asr-final") null else ModelSource.Assets
        }
        assertNotEquals(xasr, withoutFinal)
        // Deleting a XASR role between two recordings switches the effective engine.
        assertEquals(AsrEngineKind.DEFAULT, withoutFinal.let {
            AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.XASR) { role ->
                if (role == AsrEngineKind.XASR.finalRole) null else ModelSource.Assets
            }
        }.effectiveEngine())
    }

    @Test
    fun aXasrSetThatFailedToLoadIsNotCachedUnderItsOwnSelection() {
        // Files present, load failed, DEFAULT running: the next recording must
        // retry the set (the user may have switched away and back, or
        // re-downloaded it) instead of finding the DEFAULT chain "warm".
        val selected = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.XASR) { ModelSource.Assets }
        val asDefault = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT) { ModelSource.Assets }
        assertEquals(asDefault, selected.cachedAs(AsrEngineKind.DEFAULT))
        assertNotEquals(selected, selected.cachedAs(AsrEngineKind.DEFAULT))
        assertNull(selected.cachedAs(AsrEngineKind.DEFAULT).sourceFor(AsrEngineKind.XASR.streamingRole))
        // Loaded as asked, or missing and already running the fallback: cached
        // as selected, so the fallback starts at once until the set appears.
        assertEquals(selected, selected.cachedAs(AsrEngineKind.XASR))
        val missing = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.XASR) {
            if (it == AsrEngineKind.XASR.finalRole) null else ModelSource.Assets
        }
        assertEquals(missing, missing.cachedAs(AsrEngineKind.DEFAULT))
    }

    @Test
    fun theFallbackCacheDescribesTheSourcesTheChainWasLoadedFrom() {
        // A default model installed while the fallback chain was loading is
        // not in that chain: the cache must not claim it (that would keep the
        // chain "warm" without the model once the user switches to DEFAULT).
        var finalModel: ModelSource? = null
        val selected = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.XASR) {
            if (it == "asr-final") finalModel else ModelSource.Assets
        }
        finalModel = ModelSource.Directory("models")
        val later = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT) {
            if (it == "asr-final") finalModel else ModelSource.Assets
        }
        assertNull(selected.cachedAs(AsrEngineKind.DEFAULT).sourceFor("asr-final"))
        assertNotEquals(later, selected.cachedAs(AsrEngineKind.DEFAULT))
        // It is exactly what DEFAULT selected would have captured back then.
        assertEquals(
            AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT) {
                if (it == "asr-final") null else ModelSource.Assets
            },
            selected.cachedAs(AsrEngineKind.DEFAULT),
        )
    }

    @Test
    fun engineWireValues() {
        assertEquals(AsrEngineKind.XASR, AsrEngineKind.fromValue("xasr"))
        assertEquals(AsrEngineKind.XASR, AsrEngineKind.fromValue("cyime")) // issue #120's old value, migrated.
        assertEquals(AsrEngineKind.DEFAULT, AsrEngineKind.fromValue("default"))
        assertEquals(AsrEngineKind.DEFAULT, AsrEngineKind.fromValue("nonsense"))
        assertEquals(AsrEngineKind.XASR, AsrEngineKind.fromValue(null))
    }

    @Test
    fun modeWireValuesAndRoles() {
        assertEquals(AsrRecognitionMode.TWO_PASS, AsrRecognitionMode.fromValue("two_pass"))
        assertEquals(AsrRecognitionMode.STREAMING_ONLY, AsrRecognitionMode.fromValue("streaming_only"))
        assertEquals(AsrRecognitionMode.FINAL_ONLY, AsrRecognitionMode.fromValue("final_only"))
        assertEquals(AsrRecognitionMode.TWO_PASS, AsrRecognitionMode.fromValue(null))
        assertEquals(AsrRecognitionMode.TWO_PASS, AsrRecognitionMode.fromValue("nonsense"))

        assertEquals(listOf("asr-streaming", "asr-final", "punctuation"),
            AsrEngineKind.DEFAULT.rolesFor(AsrRecognitionMode.TWO_PASS))
        assertEquals(listOf("asr-streaming"),
            AsrEngineKind.DEFAULT.rolesFor(AsrRecognitionMode.STREAMING_ONLY))
        assertEquals(listOf("asr-final", "punctuation"),
            AsrEngineKind.DEFAULT.rolesFor(AsrRecognitionMode.FINAL_ONLY))

        assertEquals(listOf("asr-xasr-streaming", "asr-xasr-final"),
            AsrEngineKind.XASR.rolesFor(AsrRecognitionMode.TWO_PASS))
        assertEquals(listOf("asr-xasr-streaming"),
            AsrEngineKind.XASR.rolesFor(AsrRecognitionMode.STREAMING_ONLY))
        assertEquals(listOf("asr-xasr-final"),
            AsrEngineKind.XASR.rolesFor(AsrRecognitionMode.FINAL_ONLY))
    }

    @Test
    fun modeChangeInvalidatesTheChain() {
        val source = ModelSource.Directory("models")
        val twoPass = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT, AsrRecognitionMode.TWO_PASS) { source }
        val streamingOnly = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT, AsrRecognitionMode.STREAMING_ONLY) { source }
        assertNotEquals(twoPass, streamingOnly)
        assertNull(streamingOnly.sourceFor("asr-final"))
        assertNull(streamingOnly.sourceFor("punctuation"))
    }
    @Test fun finalOnlyChainStaysWarmWithoutStreamingRecognizer() {
        org.junit.Assert.assertTrue(AsrRecognitionMode.FINAL_ONLY.isReady(false, true))
        org.junit.Assert.assertFalse(AsrRecognitionMode.FINAL_ONLY.isReady(true, false))
        org.junit.Assert.assertTrue(AsrRecognitionMode.TWO_PASS.isReady(true, false))
        org.junit.Assert.assertFalse(AsrRecognitionMode.STREAMING_ONLY.isReady(false, true))
    }

}
