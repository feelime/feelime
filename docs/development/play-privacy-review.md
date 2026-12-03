# Feelime Google Play 隐私复核

## 商店文案

英文短描述（80 字符以内）

> Chinese pinyin keyboard with on-device typing and voice recognition.

英文长描述中的隐私段落

> Everyday typing, suggestions, and speech recognition run on your device. Optional AI keyboard customization sends your request, keyboard draft, conversation context, and recent preview interactions to the model provider you choose. Optional WebDAV backup uploads an export to your configured server. Feelime includes no ads, analytics, or automatic crash reporting.

中文短描述

> 支持拼音和语音输入的 Android 键盘，日常输入与语音识别在本机完成。

中文长描述中的隐私段落

> 日常打字、文字候选与语音识别在本机完成。主动使用 AI 定制键盘时，提示词、键盘草稿、会话上下文及最近的预览试按记录会发往你选择的模型服务。可选的 WebDAV 备份会上传到你配置的服务器。Feelime 不含广告、统计分析或自动崩溃上报。

公开隐私政策地址应继续使用 [Feelime 隐私政策](https://feelime.github.io/feelime/privacy.html)。

## Data Safety

以实际提交的 Play Release AAB 和同包名仍在分发的版本为准。已检查 v1.5.1（84）的 Play Release AAB，其 base manifest 允许明文通信；`playDebug` 的明文限制不能用于推断发布包行为。

| 功能 | 数据和接收方 |
| --- | --- |
| 日常打字、候选和离线语音 | 输入及语音识别均由本机处理。单独的模型下载请求不包含音频。 |
| AI 定制 | 用户主动触发，将提示词、键盘草稿、会话上下文及最多 32 条试按记录发给配置的模型服务。服务可由用户自建，第三方的保留期限由对方决定。连接测试也会使用 API Key。 |
| WebDAV | 用户主动触发，将设置、常用语、自定义键位和用户词库等发给配置的服务器。登录名和应用密码用于认证。应用生成备份并能读取它，不能直接套用 Google 对应用不接触数据的外部网盘例外。 |
| 模型、键盘更新及应用更新 | 检查分发渠道实际使用的下载源及其可见的连接数据。 |

AI 内容和备份中的用户生成内容优先核对 Play 的 “Other user-generated content” 等相关数据类型，按可选、用于应用功能评估。不要将可能持久保存的 AI 内容或备份勾为临时处理。单独评估 Google 对主动分享和显著告知后同意的例外，该例外处理的是 “Sharing”。只要 Play 版的任一此类传输仍可使用 HTTP，就不能声明「所有收集的用户数据在传输中均加密」。本机删除或卸载不会删除接收服务保存的副本。 [Google Play Data Safety 说明](https://support.google.com/googleplay/android-developer/answer/10787469) · [Google Play 用户数据政策](https://support.google.com/googleplay/android-developer/answer/10144311)
