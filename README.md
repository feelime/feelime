# Feelime 输入法

> **Feelime** is an open-source, offline-first Android keyboard with modern
> visuals and built-in voice input. Everyday typing, suggestions and speech
> recognition stay on your device.
>
> **Open** · completely open source and free; the keyboard UI is plain
> HTML/CSS/JS that you can customize without repacking the APK.
> **Modern** · a clean, modern interface plus streaming bilingual
> speech recognition.
> **Private** · everyday typing and voice recognition run on device. Optional
> AI customization and WebDAV backups send data to services you choose. See the
> [privacy policy](https://feelime.github.io/feelime/privacy.html).
>
> English details: [README.en.md](README.en.md)

Feelime 是一个 Android 离线输入法：键盘区域由本地 HTML/CSS/JavaScript
渲染，通过受控 JS Bridge 调用 Android `InputConnection`；语音识别默认使用
自带标点的 X-ASR 2026 整句模型。默认在停顿或松手后出字。需要实时预览时，
可选择「流式＋整句」并下载流式模型。全部计算发生在设备本地。

## 特性

- **完全离线**：语音识别（sherpa-onnx 或 TinyASR）与中文引擎（Rime 或 Feelime）都在本机
  运行，音频与文本不出设备；WebView 关闭网络与文件访问，CSP 禁外链
- **现代界面**：统一的色彩体系与交互语言，自动适配亮/暗主题（详见
  [docs/design/appearance.md](docs/design/appearance.md)）
- **语音输入**：中英混合整句识别，支持实时预览和本地标点恢复，长按空格
  即说即上。可在「语音识别 → 模型」选择 [TinyASR](docs/design/keyboard.md#123-模型管理)，按需下载约 29–38 MiB 的语言包。也可开启[语音优先模式](docs/product/voice-first.md)，只显示可拖动、可贴边的悬浮话筒和键盘按钮。
- **中文**：全拼和 T9 九宫格（支持模糊音）、双拼（自然码/小鹤/搜狗/紫光）、
  笔画五键（通配与分词造句）、简体、连续造词、独立用户词库、统一候选池
  （候选条与展开区共用全量候选，拖动自动加载）、中文联想、单手模式
- **中文引擎**：默认使用 Rime，可在设置的「中文引擎」中切换到 Feelime。
  下次进入输入框时生效。两个引擎共用导入的拼音词库，学习记录相互独立。
- **多语言**：英语、法语、俄语、日语罗马字，离线词典候选（日语词库首次使用前按需下载）
- **键盘界面可定制**：键盘就是 `app/src/main/assets/keyboard/` 下的
  HTML/CSS/JS——改几个颜色或整层重排，都无需重新打包 APK（debug 构建
  支持免签名热更包与本地推送，见下文「键盘热更新」）
- **符号键定制**：定制键位表支持文本 / 特殊键 / 组合键（如 Vim 宏）混排
- **控制键层**：Ctrl/Alt/Win/Fn 粘滞键与组合键，可驱动终端与远程桌面

## 构建与安装

Linux/macOS 需要 Android SDK 和 Python 3，设置 `ANDROID_HOME` 指向 SDK。
Gradle 默认调用 `python3` 离线生成拼音索引。若系统只有 `python`（如 Windows），
可加 `-PfeelimePython=python`，或把 `feelimePython` 设为解释器的完整路径。

```bash
./scripts/setup-assets.sh     # 首次：下载 sherpa-onnx AAR 与模型（SHA-256 校验）
ANDROID_HOME=… ./gradlew :app:assembleDirectDebug
adb install -r app/build/outputs/apk/direct/debug/app-direct-debug.apk
```

词典引擎数据（中文/西文/日语，约 52MB）随仓库分发，构建时
`checkEngineArtifacts` 逐文件核对 SHA-256；再生成用 pinned 管线，见
[AGENTS.md「词典引擎数据」](AGENTS.md)。

日语用户请在设置的键盘列表中点击日语旁的「下载」，确认从当前模型下载源（支持自动测速、Gitee、GitHub、GHProxy 和自定义源）下载约 18 MiB 的词库，再勾选日语键盘。下载完成后可离线使用。旧版本已部署的同版词库可继续使用。

完整包内置语音模型；`-PfeelimeModels=thin` 可构建不含模型的精简包
（首次使用语音前在设置页下载）。启用方式：授予麦克风权限、在系统输入法
设置里启用 Feelime，然后切换输入法选择 Feelime。

## 键盘热更新

键盘源文件在 `app/src/main/assets/keyboard/`。这就是自定义键盘外观的
入口：改 HTML/CSS/JS 后无需重打 APK——

```bash
./scripts/push-keyboard.sh --local  # 打包本仓键盘并推到设备，秒级生效
```

脚本写入应用私有目录并广播更新，运行中的 Feelime 免重启重载页面。
设置页可随时「恢复 APK 内置键盘」；键盘包安装走签名/能力校验与原子
激活（详见 [docs/design/keyboard.md §8](docs/design/keyboard.md)）。

## 文档

| 文档 | 内容 |
| --- | --- |
| [AGENTS.md](AGENTS.md) | 工程约定、常用命令、验证门禁（AI 协作手册） |
| [docs/design/keyboard.md](docs/design/keyboard.md) | 产品与交互语义权威文档（代码注释的 §N 出处） |
| [Rime 与 Feelime 中文引擎对比](docs/design/chinese-engines.md) | 架构、功能兼容、真机延迟、候选命中、资源与迁移 |
| [libfeelime](libfeelime/README.md) | 独立拼音解码库的构建、C 接口和词库格式 |
| [docs/design/appearance.md](docs/design/appearance.md) | 外观方案与新增元素检查单 |
| [docs/product/requirements.md](docs/product/requirements.md) | 需求清单与已知边界 |
| [docs/testing/verification.md](docs/testing/verification.md) | 验证方法与门禁 |

## 开发与验证

本地三层门禁（无需设备，秒级）：

```bash
node scripts/verify/css_lint.js
node scripts/verify/mock_bridge_tests.js
ANDROID_HOME=… ./gradlew testDebugUnitTest
```

设备门禁（`FEELIME_ADB_SERIAL` 等环境变量注入）：

```bash
bash scripts/verify/run-all.sh
```

完整的验证方法、套件清单与平台怪癖见
[docs/testing/verification.md](docs/testing/verification.md)。

## 大文件与隐私

sherpa-onnx AAR、ONNX 模型与语音测试音频不提交 Git；
`scripts/setup-assets.sh` 从官方 release 下载并校验 SHA-256：

```text
X-ASR 2026 sentence recognition (int8, native punctuation), optional streaming preview
Silero VAD v5.1.2
```

音频不会写入磁盘（内存最多暂存约 24 秒 PCM），所有音频和文本都留在
设备上；剪贴板历史不采集密码框、不进云备份。

## 许可证

[GPL-3.0](LICENSE)（1.0.19 及之前的历史版本以 MIT 发布）。内置中文词库
来自 [rime-frost（白霜拼音）](https://github.com/gaboolic/rime-frost)
（GPL-3.0，裁剪组合，见 [third_party/](third_party/)）；语音能力来自
[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)，中文输入支持
[librime](https://github.com/rime/librime) 和[自研引擎](spikes/pinyin/DESIGN.md)；第三方组件的完整清单见
[third_party/](third_party/) 与 [NOTICE](NOTICE)。
