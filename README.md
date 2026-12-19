<div align="center">
  <img src="assets/banner.png" alt="486-voice-assistant" width="100%">
</div>

<h1 align="center">486 语音助手</h1>

<p align="center"><b>本地唤醒 · 本地识别 · 自己的模型 · 自己的手机。</b></p>

<p align="center">
适用于努比亚 Z40 Pro（NX701J）：把 Android 原生语音助手 Halo 换成 486——一个本地优先的语音助手与手机端 Agent。<br>
不卸载系统组件，不依赖云端唤醒；权限分档，每一步可见；Root 改动可一键还原。
</p>

<p align="center">
  <img src="https://img.shields.io/badge/RELEASE-v1.0-16a34a?style=for-the-badge&labelColor=1f2937" alt="release">
  <img src="https://img.shields.io/badge/LICENSE-MIT-2563eb?style=for-the-badge&labelColor=1f2937" alt="license">
  <img src="https://img.shields.io/badge/WAKE-Local%20KWS-7c3aed?style=for-the-badge&labelColor=1f2937" alt="wake">
  <img src="https://img.shields.io/badge/STT-Offline%20sherpa--onnx-0d9488?style=for-the-badge&labelColor=1f2937" alt="stt">
</p>

<p align="center">
  <img src="https://img.shields.io/badge/MODEL-OpenAI%20Compatible-0ea5e9?style=for-the-badge&labelColor=1f2937" alt="model">
  <img src="https://img.shields.io/badge/TOOLS-3%20tiers%20%C2%B7%20audited-f59e0b?style=for-the-badge&labelColor=1f2937" alt="tools">
  <img src="https://img.shields.io/badge/TAKEOVER-Reversible-10b981?style=for-the-badge&labelColor=1f2937" alt="takeover">
  <img src="https://img.shields.io/badge/PLATFORM-Android%2014%20%7C%20arm64-e11d48?style=for-the-badge&labelColor=1f2937" alt="platform">
</p>

<p align="center">
  <a href="#为什么写这个">为什么写这个</a> ·
  <a href="#功能">功能</a> ·
  <a href="#截图">截图</a> ·
  <a href="#目录">目录</a> ·
  <a href="#构建">构建</a> ·
  <a href="#已知限制">已知限制</a> ·
  <a href="#许可">许可</a>
</p>

---

486 最初是给我自己的努比亚 Z40 Pro（NX701J，MyOS 14.5.20 / Android 14 / 内核 5.10.226）写的：唤醒和语音识别放在手机本地，理解与工具调用接自己的 OpenAI 兼容 API（默认 DeepSeek）。仓库里也包含对系统自带语音助手 Halo 的只读取证。

## 为什么写这个

系统自带的「智慧语音」（Halo，唤醒词「小星小星」）能离线唤醒，但用下来主要问题在模型和报错上：

- **界面上的模型选项和它实际调用的名字对不上。** 设置页里只有「基础」「增强」两个选项，聊天页能切「星云」和「R1」，界面上从头到尾看不到「文心一言」这四个字。但核查时发现，它背后调用的模型端点名是 `WenxinYiyanBaseTextModel`（基础）/ `WenxinYiyanTextModel`（增强），`ZteAigc.apk` 里还有 `AigcNebulaLargeModel`、`DeepSeekTextModel` 等。增强语音的资费表是「2 星辰 / 1600 字」，账号里还剩 980 星辰。
- **报错几乎没有可用信息。** 切到「星云」提问，界面只回 `[出错了]`，没有原因也没有后续提示。切到「R1」则会直接显示火山方舟的原始错误 `InvalidEndpoint.ClosedEndpoint`（HTTP 400，推理接入点已关闭或暂时不可用）。排查了一圈，不是网络、账号、计费或本地进程的问题，是服务端接入点下线了。
- **语音识别依赖云端。** 飞行模式下说唤醒词，Halo 仍会弹面板、播放提示音并开麦，但识别请求走 `halo-v3.ztems.com`，离线时无法转成文字。实测问一次天气，`com.zte.halo.app` 上行约 2.0 MB、下行 349 KB。
- **也没有留给第三方接管的入口。** 唤醒后只发一条 `setPackage("com.zte.halo.app")` 的定向广播 `OLA_VOICE_KEY`；系统里没有 `VoiceInteractionService` 实现；长按电源键 0.5 秒弹出的 Halo 面板，来自 `PhoneWindowManager` 发出的一条无权限隐式广播 `event_Home_Longpressed`，Halo 的 `UICommandReceiver` 同样会收到。

取证过程和原始结论在 `docs/phase0_report.md`、`docs/phase0_env.md` 和 `docs/halo-forensics/halo-native-assistant-forensics.md`。所有结论都来自 adb 只读查询、反编译或真机实测，没有修改系统分区。

## 功能

- **聊天 / 工作两种模式。** 聊天模式面向日常对话，有独立的长期记忆、会话管理和上下文压缩，权限固定为基础档。工作模式是手机端 Agent，工具分为基础、敏感、Root 三档，每一步都有可见的 `› 步骤` 说明；支持无障碍屏幕操作、通用 HTTP、公共存储读写、系统设置面板；敏感操作可人工确认，也可交给第二模型只读审核（审核失败即不执行）；Root 修改按模块记录，可单独或一键恢复。
- **本地唤醒和本地 STT。** 唤醒词「小星小星」，用 sherpa-onnx 的 KWS 前台服务，息屏可用；语音识别用 sherpa-onnx 流式模型，断网也能出字。不使用 TTS，只显示文字，唤醒提示音可选（音频文件需自备）。
- **可逆接管电源键（可选，需要临时 root 在线）。** 不卸载 `com.zte.halo.app` 和 `com.zte.voiceassist.wakeup`，只禁用 Halo 的 `UICommandReceiver` 组件，让 `event_Home_Longpressed` 只有 486 接收。`scripts/486_on.ps1` 开启，`486_off.ps1` 恢复原状。禁用状态重启后保留；重启丢失 root 时语音唤醒、聊天和非 Root 工具仍可用。
- **语音交互。** 唤醒后先出现底部半窗浮卡，不打断前台应用，可展开为全屏；支持打断和追问。工作模式长时间运行时显示进度球与强制终止球（按住 0.5 秒终止）。
- **多模态与模型。** 支持图片、视频（本地抽帧后发送）；DeepSeek 官方 `deepseek-flash` 支持服务端联网搜索；可添加任意 OpenAI 兼容服务商。
- **守护组件 `486-guard`。** 负责开启接管、切回原生、状态查询和停止。`CONTROL` 权限是 `signature` 级，必须与主应用用同一把 keystore 签名。

更完整的使用说明在 `docs/usage.md`。文档中的 `v0.2`–`v0.7.1` 是开发期内部迭代号，公开版本统一为 v1.0。

## 截图

努比亚 Z40 Pro（NX701J）实机 adb 截图，状态栏已裁掉。

<p align="center">
  <img src="assets/screenshots/01-chat.png" alt="聊天模式" width="31%">
  &nbsp;
  <img src="assets/screenshots/02-wake.png" alt="半窗语音唤醒" width="31%">
  &nbsp;
  <img src="assets/screenshots/03-work-root.png" alt="工作模式 Root 档" width="31%">
</p>
<p align="center">
  <img src="assets/screenshots/04-settings.png" alt="设置" width="31%">
  &nbsp;
  <img src="assets/screenshots/05-sessions.png" alt="会话管理" width="31%">
</p>
<p align="center"><sub>聊天模式 · 半窗唤醒 · 工作模式 Root 档 · 设置 · 会话管理</sub></p>

## 目录

```
486-voice-assistant/
├─ app/                主应用源码：22 个 Java 文件，不依赖 Gradle
├─ guardian/           守护组件源码：3 个 Java 文件
├─ scripts/            build_app.ps1 / build_guard.ps1 / pack_apk.py
│                      486_on.ps1 / 486_off.ps1 / 486_status.ps1
├─ assets/             顶部横幅与实机截图
├─ docs/               Phase 0 取证、各阶段验收与代码审查、使用说明
│  ├─ design/          5 份设计与交接文档
│  └─ halo-forensics/  Halo 取证总览
└─ README.md / LICENSE / DISCLAIMER.md
```

## 构建

环境：JDK 17、Android SDK build-tools 34.0.0 与 android-34、Python 3、PowerShell 7。

仓库不包含以下依赖，需要自备：

| 依赖 | 位置 | 说明 |
|---|---|---|
| `sherpa-onnx-classes.jar`、`kotlin-stdlib.jar` | `-LibsDir`（默认 `libs/`） | 取自 sherpa-onnx Android 包和 Kotlin 发行包 |
| `libonnxruntime.so`、`libsherpa-onnx-c-api.so`、`libsherpa-onnx-cxx-api.so`、`libsherpa-onnx-jni.so` | `-JniDir`（默认 `jni/arm64-v8a/`） | 从 sherpa-onnx 的 arm64-v8a 包解出 |
| 流式 zipformer 模型（encoder/decoder/joiner 的 int8 onnx 与 `tokens.txt`） | 运行期放到应用私有目录 `files/stt/` | 从 sherpa-onnx 模型库获取 |
| 签名 keystore | `-Keystore` 或 `VOICE486_KEYSTORE` | 主应用与 guardian 必须同一把 |

```powershell
# 主应用 → app/486-v1.0.apk
pwsh -File scripts/build_app.ps1 -Jdk '<JDK17>' -LibsDir '<libs>' -JniDir '<arm64-v8a>' `
  -Keystore '<your.keystore>' -KsPass 'android' -Ver '1.0'

# 守护组件 → guardian/486-guard-v1.0.apk
pwsh -File scripts/build_guard.ps1 -Jdk '<JDK17>' `
  -Keystore '<your.keystore>' -KsPass 'android' -Ver '1.0'
```

脚本还支持 `-BuildTools`、`-AndroidJar`、`-Python` 参数（或设置 `ANDROID_HOME`）。`build_app.ps1 -DebugReceiver` 会生成带测试 Receiver 的调试包，正式包不包含它。

## 已知限制

- 只在努比亚 Z40 Pro（NX701J）上验证过；电源键相关逻辑是 MyOS 私有的，其他机型不保证。
- 电源键接管需要临时 root 在线，root 由另一个仓库的提权工具提供；不 root 时 486 仍可聊天、语音唤醒和使用基础工具，只是不替换原生 Halo。
- 接管只禁用了一个系统组件，没有修改系统分区。但工作模式的无障碍和 Root 档可以执行真实操作，请只在自己的设备上使用，并先阅读 `DISCLAIMER.md`。
- 仓库不包含厂商 APK、原生提示音，也不包含第三方 jar、`.so`、ONNX 模型、keystore 或 API Key。

## 许可

代码采用 MIT License。与 ZTE / nubia 无关；文中提到的 Halo、文心一言、DeepSeek、sherpa-onnx 等名称归各自所有者。

配套的临时 root 套件和 root 管理器另行发布。