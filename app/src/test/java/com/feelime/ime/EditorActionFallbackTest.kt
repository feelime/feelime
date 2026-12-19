package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorActionFallbackTest {
    @Test fun privatePasteUsesDirectTextOnlyForKnownNonPasswordEditors() {
        for (pkg in listOf("bin.mt.plus", "bin.mt.plus.canary", "org.ironfoxoss.ironfox", "org.ironfoxoss.ironfox.nightly")) {
            assertEquals(true, EditorActionFallback.directPrivatePaste(pkg, false))
            assertEquals(false, EditorActionFallback.directPrivatePaste(pkg, true))
        }
        assertEquals(false, EditorActionFallback.directPrivatePaste("org.ironfoxoss.ironfox.other", false))
        assertEquals(false, EditorActionFallback.directPrivatePaste(null, false))
        assertEquals(false, EditorActionFallback.prefersDirectClipboard("org.ironfoxoss.ironfox"))
    }

    private class FakePort(
        var contextMenuHandled: Boolean = false,
        var clipboard: String? = null,
        var selected: String? = null,
        var clipboardWritable: Boolean = true,
        var clipboardWriteIgnored: Boolean = false,
    ) : EditorActionFallback.Port {
        val contextMenuCalls = mutableListOf<EditorActionFallback.Action>()
        val committed = mutableListOf<String>()
        val writtenClipboard = mutableListOf<String>()
        var readSelectedCalls = 0

        override fun performContextMenuAction(action: EditorActionFallback.Action): Boolean {
            contextMenuCalls.add(action)
            return contextMenuHandled
        }

        override fun readClipboardText(): String? = clipboard

        override fun writeClipboardText(text: String): Boolean {
            if (!clipboardWritable) return false
            if (clipboardWriteIgnored) return true
            clipboard = text
            writtenClipboard.add(text)
            return true
        }

        override fun commitText(text: String) {
            committed.add(text)
        }

        override fun readSelectedTextAsync(onResult: (String?) -> Unit) {
            readSelectedCalls += 1
            onResult(selected)
        }
    }

    @Test
    fun `handled context menu action skips fallback`() {
        val port = FakePort(contextMenuHandled = true, clipboard = "clip", selected = "sel")

        EditorActionFallback.execute(EditorActionFallback.Action.PASTE, port)
        EditorActionFallback.execute(EditorActionFallback.Action.COPY, port)
        EditorActionFallback.execute(EditorActionFallback.Action.CUT, port)

        assertEquals(
            listOf(
                EditorActionFallback.Action.PASTE,
                EditorActionFallback.Action.COPY,
                EditorActionFallback.Action.CUT,
            ),
            port.contextMenuCalls,
        )
        assertEquals(emptyList<String>(), port.committed)
        assertEquals(emptyList<String>(), port.writtenClipboard)
        assertEquals(0, port.readSelectedCalls)
    }

    @Test
    fun `MT paste commits clipboard text without asking the remote editor to paste`() {
        val port = FakePort(contextMenuHandled = true, clipboard = "hello world")
        var mutated = 0

        EditorActionFallback.execute(
            action = EditorActionFallback.Action.PASTE,
            port = port,
            preferDirectClipboard = true,
            onEditorMutated = { mutated += 1 },
        )

        assertEquals(1, mutated)
        assertEquals(listOf("hello world"), port.committed)
        assertEquals(emptyList<EditorActionFallback.Action>(), port.contextMenuCalls)
    }

    @Test
    fun `paste fallback does nothing when clipboard is empty`() {
        val port = FakePort(contextMenuHandled = false, clipboard = "")

        EditorActionFallback.execute(EditorActionFallback.Action.PASTE, port, preferDirectClipboard = true)

        assertEquals(emptyList<String>(), port.committed)
        assertEquals(listOf(EditorActionFallback.Action.PASTE), port.contextMenuCalls)
    }

    @Test
    fun `copy falls back to reading selection and writing clipboard`() {
        val port = FakePort(contextMenuHandled = false, selected = "copied text")
        var mutated = 0

        EditorActionFallback.execute(
            action = EditorActionFallback.Action.COPY,
            port = port,
            preferDirectClipboard = true,
            onEditorMutated = { mutated += 1 },
        )

        assertEquals(0, mutated)
        assertEquals(1, port.readSelectedCalls)
        assertEquals(listOf("copied text"), port.writtenClipboard)
        assertEquals(emptyList<String>(), port.committed)
    }

    @Test
    fun `cut falls back to copying selection and replacing with empty text`() {
        val port = FakePort(contextMenuHandled = false, selected = "cut me")
        var mutated = 0

        EditorActionFallback.execute(
            action = EditorActionFallback.Action.CUT,
            port = port,
            preferDirectClipboard = true,
            onEditorMutated = { mutated += 1 },
        )

        assertEquals(1, mutated)
        assertEquals(1, port.readSelectedCalls)
        assertEquals(listOf("cut me"), port.writtenClipboard)
        assertEquals(listOf(""), port.committed)
    }

    @Test
    fun `copy and cut fallbacks are blocked in sensitive editors`() {
        val port = FakePort(contextMenuHandled = false, selected = "secret-password")

        EditorActionFallback.execute(
            action = EditorActionFallback.Action.COPY,
            port = port,
            isSensitiveEditor = true,
            preferDirectClipboard = true,
        )
        EditorActionFallback.execute(
            action = EditorActionFallback.Action.CUT,
            port = port,
            isSensitiveEditor = true,
            preferDirectClipboard = true,
        )

        assertEquals(0, port.readSelectedCalls)
        assertNull(port.clipboard)
        assertEquals(emptyList<String>(), port.committed)
    }

    @Test
    fun `cut fallback does not delete anything when no selection is readable`() {
        val port = FakePort(contextMenuHandled = false, selected = "")

        EditorActionFallback.execute(EditorActionFallback.Action.CUT, port, preferDirectClipboard = true)

        assertEquals(1, port.readSelectedCalls)
        assertEquals(emptyList<String>(), port.writtenClipboard)
        assertEquals(emptyList<String>(), port.committed)
    }

    @Test
    fun `failed clipboard write leaves selected text intact`() {
        val port = FakePort(selected = "keep me", clipboardWritable = false)

        EditorActionFallback.execute(EditorActionFallback.Action.CUT, port, preferDirectClipboard = true)

        assertEquals(emptyList<String>(), port.committed)
    }

    @Test
    fun `silently ignored clipboard write leaves selected text intact`() {
        val port = FakePort(clipboard = "old", selected = "keep me", clipboardWriteIgnored = true)

        EditorActionFallback.execute(EditorActionFallback.Action.CUT, port, preferDirectClipboard = true)

        assertEquals("old", port.clipboard)
        assertEquals(emptyList<String>(), port.committed)
    }
}
