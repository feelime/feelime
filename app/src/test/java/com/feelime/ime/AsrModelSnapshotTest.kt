package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AsrModelSnapshotTest {
    private fun manifest(version: String = "1", digest: String = "a".repeat(64)) = ModelManifest(
        AsrEngineKind.ROLES.map { role ->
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

    /** Both engines' roles present: the DEFAULT roles plus the CyIME set
     *  (issue #120). */
    private fun fullManifest() = ModelManifest(
        (AsrEngineKind.ROLES + AsrEngineKind.CYIME_ROLE).map { role ->
            ModelSpec(role, role, role, "1",
                listOf(ModelFileSpec("$role/model.onnx", "a".repeat(64), 100)))
        },
    )

    @Test
    fun engineSwitchInvalidatesEvenWithIdenticalSources() {
        val source = ModelSource.Directory("models")
        val default = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT) { source }
        val cyime = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.CYIME) { source }
        assertNotEquals(default, cyime)
        assertEquals(AsrEngineKind.CYIME, cyime.effectiveEngine())
    }

    @Test
    fun defaultEngineIgnoresCyimeRoleChanges() {
        // Installing or removing the CyIME set while DEFAULT is selected must
        // not rebuild the warm chain.
        val before = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT) {
            if (it == AsrEngineKind.CYIME_ROLE) null else ModelSource.Assets
        }
        val after = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT) { ModelSource.Assets }
        assertEquals(before, after)
        assertNull(after.sourceFor(AsrEngineKind.CYIME_ROLE))
    }

    @Test
    fun cyimeWithoutItsModelFallsBackToDefaultUntilInstalled() {
        val missing = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.CYIME) {
            if (it == AsrEngineKind.CYIME_ROLE) null else ModelSource.Assets
        }
        assertEquals(AsrEngineKind.DEFAULT, missing.effectiveEngine())
        val installed = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.CYIME) { ModelSource.Assets }
        assertEquals(AsrEngineKind.CYIME, installed.effectiveEngine())
        assertNotEquals(missing, installed)
    }

    @Test
    fun cyimeSnapshotKeepsTheDefaultRolesForItsFallback() {
        // The fallback runs on the snapshot already taken at start(); the
        // DEFAULT roles must be part of it, and their change reload the chain.
        val cyime = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.CYIME) { ModelSource.Assets }
        assertEquals(ModelSource.Assets, cyime.sourceFor("asr-streaming"))
        assertEquals(ModelSource.Assets, cyime.sourceFor("asr-final"))
        assertEquals(ModelSource.Assets, cyime.sourceFor("punctuation"))
        assertEquals(ModelSource.Assets, cyime.sourceFor(AsrEngineKind.CYIME_ROLE))
        val withoutFinal = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.CYIME) {
            if (it == "asr-final") null else ModelSource.Assets
        }
        assertNotEquals(cyime, withoutFinal)
        // Deleting the set between two recordings switches the effective engine.
        assertEquals(AsrEngineKind.DEFAULT, withoutFinal.let {
            AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.CYIME) { role ->
                if (role == AsrEngineKind.CYIME_ROLE) null else ModelSource.Assets
            }
        }.effectiveEngine())
    }

    @Test
    fun aCyimeSetThatFailedToLoadIsNotCachedUnderItsOwnSelection() {
        // Files present, load failed, DEFAULT running: the next recording must
        // retry the set (the user may have switched away and back, or
        // re-downloaded it) instead of finding the DEFAULT chain "warm".
        val selected = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.CYIME) { ModelSource.Assets }
        val asDefault = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.DEFAULT) { ModelSource.Assets }
        assertEquals(asDefault, selected.cachedAs(AsrEngineKind.DEFAULT))
        assertNotEquals(selected, selected.cachedAs(AsrEngineKind.DEFAULT))
        assertNull(selected.cachedAs(AsrEngineKind.DEFAULT).sourceFor(AsrEngineKind.CYIME_ROLE))
        // Loaded as asked, or missing and already running the fallback: cached
        // as selected, so the fallback starts at once until the set appears.
        assertEquals(selected, selected.cachedAs(AsrEngineKind.CYIME))
        val missing = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.CYIME) {
            if (it == AsrEngineKind.CYIME_ROLE) null else ModelSource.Assets
        }
        assertEquals(missing, missing.cachedAs(AsrEngineKind.DEFAULT))
    }

    @Test
    fun theFallbackCacheDescribesTheSourcesTheChainWasLoadedFrom() {
        // A default model installed while the fallback chain was loading is
        // not in that chain: the cache must not claim it (that would keep the
        // chain "warm" without the model once the user switches to DEFAULT).
        var finalModel: ModelSource? = null
        val selected = AsrModelSnapshot.capture(ModelBackend.AUTO, fullManifest(), AsrEngineKind.CYIME) {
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
        assertEquals(AsrEngineKind.CYIME, AsrEngineKind.fromValue("cyime"))
        assertEquals(AsrEngineKind.DEFAULT, AsrEngineKind.fromValue("default"))
        assertEquals(AsrEngineKind.DEFAULT, AsrEngineKind.fromValue("nonsense"))
        assertEquals(AsrEngineKind.DEFAULT, AsrEngineKind.fromValue(null))
    }
}
