package com.feelime.ime

/**
 * MT Manager's editors ignore clipboard menu commands. Android only tells an
 * IME whether the command was delivered, so select the plain-text path before
 * sending anything to those editors.
 */
internal object EditorActionFallback {
    fun prefersDirectClipboard(packageName: String?): Boolean =
        packageName == "bin.mt.plus" || packageName == "bin.mt.plus.canary"

    // #142 Only the explicit private paste action needs this workaround in
    // IronFox. Never redirect its regular copy/cut or password-field actions.
    fun directPrivatePaste(packageName: String?, sensitiveEditor: Boolean): Boolean =
        !sensitiveEditor && (prefersDirectClipboard(packageName) ||
            packageName == "org.ironfoxoss.ironfox" || packageName == "org.ironfoxoss.ironfox.nightly")

    enum class Action { SELECT_ALL, CUT, COPY, PASTE }

    interface Port {
        fun performContextMenuAction(action: Action): Boolean
        fun readClipboardText(): String?
        fun writeClipboardText(text: String): Boolean
        fun commitText(text: String)
        fun readSelectedTextAsync(onResult: (String?) -> Unit)
    }

    fun execute(
        action: Action,
        port: Port,
        isSensitiveEditor: Boolean = false,
        preferDirectClipboard: Boolean = false,
        onEditorMutated: () -> Unit = {},
    ) {
        if (action != Action.COPY) onEditorMutated()
        if (!preferDirectClipboard || isSensitiveEditor || action == Action.SELECT_ALL) {
            port.performContextMenuAction(action)
            return
        }
        when (action) {
            Action.SELECT_ALL -> Unit
            Action.PASTE -> {
                val text = port.readClipboardText()
                if (text.isNullOrEmpty()) port.performContextMenuAction(action)
                else port.commitText(text)
            }
            Action.COPY, Action.CUT -> port.readSelectedTextAsync { selected ->
                if (selected.isNullOrEmpty() || !port.writeClipboardText(selected)) return@readSelectedTextAsync
                // Android can deny a clipboard write without throwing. Only
                // replace the selection when the clipboard contains its text.
                if (action == Action.CUT && port.readClipboardText() == selected) port.commitText("")
            }
        }
    }
}
