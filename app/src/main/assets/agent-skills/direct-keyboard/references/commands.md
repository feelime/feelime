# 编辑动作和现有定制键事件

edit.name 支持 backspace、enter、shift、capsLock、undo、redo、cut、copy、paste、selectAll、clear、cursorLeft、cursorRight、lineStart、lineEnd、share、deleteBeforeCursor、undoDeleteBeforeCursor。shift/capsLock 仅限直出键盘；引擎混排键不支持。

cursorLeft/cursorRight 沿用编辑工具栏的 Ctrl+左右（按词）；横滑 cursor 是按字符跟手。deleteBeforeCursor 只删除光标前内容，undoDeleteBeforeCursor 恢复该删除；clear 是清空编辑器，不混用。

system.name 支持 symbols、numpad、imeSwitch、keyboardMenu。更多面板、快捷键、设置项和链接通过声明式 sequence 使用，复用现有定制键步骤执行器：

```json
{"type":"sequence","steps":[{"text":"hello"},{"combo":["Ctrl","C"]}]}
{"type":"sequence","steps":[{"edit":"paste"}]}
{"type":"sequence","steps":[{"panel":"clipboard"}]}
{"type":"sequence","steps":[{"openSetup":"agentContext"}]}
{"type":"sequence","steps":[{"open":"https://example.com"}]}
```

steps 1–32 项，每项只能有一个操作：
- text：1–128 字符。
- combo：0–4 个 Ctrl/Alt/Shift/Meta 修饰键，最后是一个大写 A–Z、F1–F12、Escape、Tab、Enter、Space、Backspace、Del、ArrowLeft/Right/Up/Down、Home、End、PageUp/PageDown。修饰键不能重复。
- edit：undo/redo/cut/copy/paste/selectAll/clear/cursorLeft/cursorRight/lineStart/lineEnd/share。
- panel：clipboard/favorites/kaomoji/edit/control/emoji/custom。
- openSetup：页面控件 id，1–64 个字母/数字/下划线/短横线。
- open：HTTP/HTTPS 或应用链接，最长 512 字符；不接受空白、方括号、javascript/file/content/intent/data 等内部或执行型协议。

这些都是用户按键触发时执行的声明式操作，不允许 JavaScript、任意 CSS、循环、系统命令或任意 Android keycode。键面设计工具本身不会替用户执行这些操作。

试打框能预览文字和常见编辑操作；外部链接、打开面板/设置、系统组合键的完整效果需要安装后的真实宿主验证。试打不能模拟的操作记录为 unbound，不伪造执行结果。
