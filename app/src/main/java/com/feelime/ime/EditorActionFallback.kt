package com.feelime.ime

/**
 * 宿主编辑器忽略 `InputConnection.performContextMenuAction` 时的兜底逻辑
 * （issue #133：如 MT 管理器等自定义编辑器对复制/剪切/粘贴返回 false）。
 *
 * 始终优先尝试宿主原生 `performContextMenuAction`，仅在宿主返回 `false`
 * 时走系统剪贴板与 `InputConnection` 兜底：
 * - `PASTE`：读取系统剪贴板首项纯文本并 `commitText`。
 * - `COPY`：后台线程读取选区文字并写入系统剪贴板（密码框禁用）。
 * - `CUT`：后台线程读取选区文字，写入系统剪贴板后提交空串替换选区（密码框禁用）。
 * - `SELECT_ALL`：无通用 IC 兜底，仅走宿主上下文菜单。
 */
internal object EditorActionFallback {
    enum class Action { SELECT_ALL, CUT, COPY, PASTE }

    interface Port {
        fun performContextMenuAction(action: Action): Boolean
        fun readClipboardText(): String?
        fun writeClipboardText(text: String)
        fun commitText(text: String)
        fun readSelectedTextAsync(onResult: (String?) -> Unit)
    }

    fun execute(
        action: Action,
        port: Port,
        isSensitiveEditor: Boolean = false,
        onEditorMutated: () -> Unit = {},
    ) {
        if (action != Action.COPY) onEditorMutated()
        if (port.performContextMenuAction(action)) return
        when (action) {
            Action.SELECT_ALL -> Unit
            Action.PASTE -> {
                val text = port.readClipboardText()
                if (!text.isNullOrEmpty()) {
                    port.commitText(text)
                }
            }
            Action.COPY -> {
                if (isSensitiveEditor) return
                port.readSelectedTextAsync { selected ->
                    if (!selected.isNullOrEmpty()) {
                        port.writeClipboardText(selected)
                    }
                }
            }
            Action.CUT -> {
                if (isSensitiveEditor) return
                port.readSelectedTextAsync { selected ->
                    if (!selected.isNullOrEmpty()) {
                        port.writeClipboardText(selected)
                        port.commitText("")
                    }
                }
            }
        }
    }
}
