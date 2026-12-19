# Phase 0 · 只读取证报告（phase0_report.md）

- 日期：2026-12-18 23:57 ～ 2026-12-19 00:xx（CST）
- 设备：nubia NX701J（P898A11 / MyOS14.5.20 / Android 14 / 内核 5.10.226），adb 序列号 `<SERIAL>`
- 工作目录：`<REPO_ROOT>\`
- 方法：adb 只读查询 + 可恢复操作（飞行模式开关、settings 写入后还原、通过 `/dev/input/event2` 注入电源键）+ 拆包反编译（WakeupService.apk / halo.apk / services.jar）
- 证据文件：`logs\`（logcat 原文、截图、反编译文本）

> 本报告只写有证据的结论；推断会明确标「推断」。

---

## 0. 结论摘要（Phase 0 决策）

| 议题 | 结论 | 依据 |
|---|---|---|
| 飞行模式能否唤醒 | **能（离线可唤醒）**：飞行模式 + Wi-Fi 关闭期间，说唤醒词后 Halo 正常响应（用户确认「正常」），logcat 有 Halo 输出提示音 + 开麦收音记录 | §2 |
| 唤醒走原生 SVA 还是本地 KWS | **本地 KWS（sherpa-onnx，前台服务）**。原生 SVA 的唤醒结果只通过**定向广播**发给 `com.zte.halo.app`，无 root 接不住（门槛未过） | §3 |
| 电源键现状 | MyOS 私有逻辑：**长按约 0.5～1.6 秒 → 直接拉起 Halo 语音面板（无电源菜单）**；长按约 3.5 秒 → 先出 Halo、随后出现系统电源菜单；**短按正常开关屏** | §4.2、§4.3 |
| 电源键接管方式 | **不走标准 `VoiceInteractionService`**（系统代码不读它）。**在「不动原生 Halo、无 root」两条约束下，电源键无法独占**：系统发的 `event_Home_Longpressed` 是隐式广播，486 能旁听，但 Halo 的 `UICommandReceiver` 同样会收到并弹面板。可选路线见 §4.6，**需你拍板** | §4.3～§4.6 |
| 原生提示音 | **可复用**：已从 halo.apk 提取 26 个 mp3 到 `app\assets\sounds\` | §5 |
| 原生唤醒词 | 当前为 **「小星小星」**（模型文件名 `sm6_xiaoxingxiaoxing...uim`，你实测可用）。系统有 `custom_wakeup_word_open=0` 开关和 `TrainerService` 训练服务，但**换词入口是否可走通未实测**，留 Phase 4 探针 | §6 |

---

## 1. 设备基线复核（详见 `docs\phase0_env.md`）

| 项 | 值 |
|---|---|
| adb | `<SERIAL> device`（product:CN_P898A11 model:NX701J device:P898A11） |
| 系统 / 内核 | MyOS14.5.20_NX701J / Android 14（SDK 34） / `5.10.226-android12-9-00047-g4968e29b7f92-ab12786767` |
| root | 在线：`su -c id -u` = `0`；`getenforce` = `Permissive` |
| 进程 | `rootd4` pid 30225；`temproot-hide` pid 20719 |
| 管理器 | `org.temproot.manager` v2.6（versionCode 8） |
| 隐藏模块 | `temproot_hide` v1.0.1；config: `enabled=1 hide_overlay=1 hide_selinux=1 hide_tmp=1 poll_ms=8 audit_ms=5000 full_ms=10000 skip_packages=org.temproot.manager` |
| `rootd.allow` | `10222 bin.mt.plus`、`10373 org.sharkdroid`、`10359 com.a41probe.monitor` |
| 助手设置 | `secure voice_interaction_service` 空；`secure assistant` 空；`voice_recognition_service` null；`global assistant` null |
| 相关包 | `com.zte.voiceassist.wakeup`(10219) `/system/priv-app/WakeupService`；`com.zte.halo.app`(10208)；`com.zte.tts`(10233)；`com.quicinc.voice.activation`(10307) |
| 电量 / uptime | 70%；uptime 74970 s（与 12-18 22:37 快照同一开机周期） |

---

## 2. 飞行模式唤醒

**操作（可恢复）**

1. `adb logcat -c` 清空日志缓冲。
2. `adb shell cmd connectivity airplane-mode enable`；确认 `settings get global airplane_mode_on` = `1`，`cmd wifi status` 显示 `Wifi is disabled`。
3. 请你熄屏说唤醒词（「小星小星」）。**你的反馈：正常。**
4. 拉日志：`adb logcat -d -b all > logs\phase0_flightmode_logcat_all.txt`；此时再次确认 `airplane_mode_on=1`（测试全程保持飞行模式）。
5. `cmd connectivity airplane-mode disable`；确认 `airplane_mode_on=0`、`Wifi is enabled`（已恢复）。

**日志证据（`logs\phase0_flightmode_logcat_all.txt`，00:06:26 段）**

```
12-19 00:06:26.157 APM_AudioPolicyManager: startOutput() output 13, stream 2, session 1457, packageName com.zte.halo.app
12-19 00:06:26.419 APM_AudioPolicyManager: startInput input:846, session:1449, packageName:com.zte.halo.app)
12-19 00:06:26.575 APM_AudioPolicyManager: stopOutput portId 364
12-19 00:06:29.565 APM_AudioPolicyManager: stopInput portId 363
```

- 这段是 Halo 被唤起后：播放 0.4 s 提示音（stream 2 / RING 提示音）→ 开麦收音 3.1 秒 → 停止（等待用户说话）。
- 结合你的实测反馈「正常」→ **结论：飞行模式下可离线唤醒**。

**说明 / 注意**

- 这台零售版系统 `logcat` 只保留少量 tag（auditd / Telecom / APM …），没有 `ActivityTaskManager` / `WakeupService` 的调试日志（`Select-String WakeupService` = 0 条）。所以本报告用 **APM 音频记录 + dumpsys + 截图** 做主证据，不以「没抓到日志」当反面证据。
- 另外：`VOICE_ASSISTANT_HARDWARE_VOICE_WAKEUP` 在 00:00 首次读取时不存在（=0），你在这次测试期间把系统「语音唤醒」开关打开了，现在 `settings get system VOICE_ASSISTANT_HARDWARE_VOICE_WAKEUP` = `1`。保留现状。
- 相关旁证：`custom_wakeup_word_open=0`、`voice_wakeup_screen_open=0`、`voice_assistant_powerkey_control=1`。

---

## 3. 唤醒事件来源与无 root 捕获可行性

### 3.1 唤醒链路（WakeupService.apk 反编译）

来源：`logs\apk_wakeup\dex_disasm.txt`（`dexdump -d classes.dex`，727k 行）；`logs\apk_wakeup\assets_wakeup_sml_config.xml`。

```
高通 SVA 检出
  → WakeupService.onRecognition → processRecognitionEvent
  → HaloUtils.startVoiceAssistant(context)
        Intent("com.zte.halo.app.action.OLA_VOICE_KEY")
        .setPackage("com.zte.halo.app")
        .putExtra("type", "voice_wakeup")
        sendBroadcast(...)
  → WakeupScheduler.sendDelayCheck()
```

- 整个 `com.zte.voiceassist.wakeup` 里只有这一处 `sendBroadcast`（另一处是 androidx 的 LocalBroadcastManager 和 `PermissionActivity` 的本地广播，与唤醒无关）。
- **旧文档「检出后由同包 LaunchAppReceiver 拉起 Halo」需要更正**：`LaunchAppReceiver.onReceive` 只有一行 `LogUtils.d("LaunchAppReceiver","onReceive")`，没有拉起逻辑；它的 filter 是 `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`。真正拉起 Halo 的是上面的 `OLA_VOICE_KEY` 定向广播。
- Halo 侧：`UICommandReceiver`（exported=true，无权限）的 intent-filter 里有 `com.zte.halo.app.action.OLA_VOICE_KEY`。

### 3.2 权限与组件暴露面（实测 + manifest）

| 组件 | exported | 权限 | 权限 protectionLevel（dumpsys 实测） |
|---|---|---|---|
| `WakeupService` | true | `com.zte.voiceassist.wakeup.bind.wakeup` | `prot=normal` |
| `TrainerService` | true | 同上 | `prot=normal` |
| `WakeupContentProvider`（authority `com.zte.voiceassist.wakeup.provider`） | true | `com.zte.voiceassist.wakeup.permission.wakeup.file` | `prot=normal` |

- 两个权限都是 **normal 级**（不是 signature/privileged）：第三方 App 只要 `uses-permission` 声明就会被自动授予 —— 所以「外部直接 bind 服务大概率不可行」这个旧判断不成立：**bind 是可行的**；但 bind 之后能不能收到唤醒事件是另一回事（见下）。
- 设备实测：`dumpsys package com.zte.voiceassist.wakeup` 显示 `prot=normal`；`dumpsys activity services` 显示 WakeupService 正在运行（pid 4844, uid 10219），`dumpsys activity broadcasts` 里有 `com.zte.voiceassist.wakeup/10219` 与 `com.zte.halo.app/10208` 的 ReceiverList。

### 3.3 WakeupService 的 IPC 协议（Why 无 root 接不住）

`WakeupService$2.onBind` 返回 `mServerMessenger`（Messenger）。客户端把 `msg.replyTo` 设为自建 Messenger，然后发 `what` 请求码：

| 请求码 | 名称 |
|---|---|
| 4096 / 4097 | REGISTER_CLIENT_REQ / RSP |
| 4098 / 4099 | DE_REGISTER_CLIENT_REQ / RSP |
| 4100 / 4101 | ESTABLISH_SESSION / RSP |
| 4102 / 4103 | TERMINATE_SESSION / RSP |
| 4112 / 4113 | START_RECOGNITION_REQ / RSP |
| 4114 / 4115 | STOP_RECOGNITION_REQ / RSP |
| 4116 / 4117 | UNLOAD_SOUND_MODEL_REQ / RSP |
| 4118 / 4119 | RELEASE_ALL_SESSIONS_REQ / RSP |
| 4120 / 4121 | RESTART_RECOGNITION_REQ / RSP（4121 未见常量名） |
| 4355 | MSG_QUERY_SOUND_MODEL_DONE |
| 1 | MSG_DELAY_INIT |

通知类（service → client）：
- `MSG_VOICE_REQUEST_IND = 4352`：仅 `LookAheadBufferTask` 里调用 `sendResponseToAllClients`（热词录音路径），**与「检出」无关**；
- `MSG_DETECTION_IND = 4353`：**定义了但全 dex 无任何引用/发送**（`Select-String MSG_DETECTION_IND` 只有字段声明）；
- `MSG_AUDIO_SERVER_DIED_IND = 4354`：`onServiceDied` 时发。

`processRecognitionEvent` 的实际行为：`HaloUtils.startVoiceAssistant(context)` + `wakeupScheduler.sendDelayCheck()` —— **没有任何发给 client 的检出通知**。

`WakeupContentProvider.call()` 支持的方法：`hasTrainedFile` / `startWakeup` / `hasTrainedFileUdk` / `hasTrainedFilePdk` / `onWakeupWordChange`（均为训练/查询类，**没有唤醒事件订阅/查询**）。

### 3.4 结论

- **无 root 无法接住原生唤醒事件**：
  1. 唯一出口是 `setPackage("com.zte.halo.app")` 的定向广播 → 其他 App 的 receiver 收不到（显式包限制）。
  2. WakeupService 的 Messenger 是「控制面」不是「事件面」，`MSG_DETECTION_IND` 从未发送。
  3. Provider 无唤醒事件接口；没有其他公开广播。
- 因此按文档门槛：**唤醒走本地 KWS（sherpa-onnx）**。
  - 实现约束（来自文档 + 本次实测补充）：前台服务 + `FOREGROUND_SERVICE_MICROPHONE`；电池优化白名单（`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`）；`RECEIVE_BOOT_COMPLETED` 自启；`Record` 权限；熄屏常驻采样要注意功耗与机型省电策略（MyOS 可能杀后台 → 需要实测保活，Phase 1 验收 10 次 ≥9）。
- 原生 SVA 仅在「有 root」时存在理论增强空间（例如 root 下改广播接收方/转发），**不进主线、不作为无 root 可用性的依赖**。

---

## 4. 电源键现状

### 4.1 系统设置现状（只读）

```
settings get secure voice_interaction_service   → （空）
settings get secure assistant                   → （空）
settings get system voice_assistant_powerkey_control → 1
dumpsys voiceinteraction → mEnableService: true；mCurUser: 0；"Enrolled KeyphraseSoundModels: (No active implementation)"
cmd package query-services -a android.service.voice.VoiceInteractionService → No services found
cmd role get-role-holders android.app.role.ASSISTANT → （空）
```

→ 设备上**没有任何 `VoiceInteractionService` 实现**，也没设助手角色；Halo 是厂商私有入口。

### 4.2 实测结果（用 root 向 `/dev/input/event2`（pmic_pwrkey, KEY_POWER）注入按下/抬起，等效硬件按键）

| 按住时长 | 结果 | 证据 |
|---|---|---|
| 0.55 s（第一次） | **弹 Halo 半屏语音面板**（底部「请说语音指令」+ 建议词 chips，见截图），**没有电源菜单** | `mCurrentFocus=Window{...com.zte.halo.app}`；logcat `00:12:41.709 startOutput ... packageName com.zte.halo.app` + `00:12:41.947 startInput ... com.zte.halo.app`；截图 `logs\phase0_pwr_0_5s.png` |
| 1.6 s | **仍只弹 Halo 面板**，无电源菜单 | `mCurrentFocus=...com.zte.halo.app`；logcat `00:13:01.944` / `00:13:02.183` |
| 3.5 s | 先 Halo（`00:13:14.293` / `00:13:14.536`），**随后出现系统电源菜单**（`MFVActionsDialog`：关机 / 重启，底部「长按电源键 10 秒以上强制重启手机。」） | `mCurrentFocus=Window{... MFVActionsDialog}`；截图 `logs\phase0_pwr_3_5s.png` |
| 0.1 s 短按 ×2 | 正常：`mWakefulness=Awake → Dozing → Awake`，焦点回到桌面 | `dumpsys power` 输出；`logs\phase0_shortpress_wake.png` |

结论：**0.5 秒极短长按 → Halo 语音面板；电源菜单出现阈值在 1.6 s 之后、3.5 s 之前**（未精测阈值）。短按开关屏不受影响。

### 4.3 源码级机制（`services.jar` → `classes2.dex` → `com.android.server.policy.PhoneWindowManager`）

反编译文本：`logs\fw\classes2_disasm.txt`（`dexdump -d`，170 MB）。关键点：

1. 启动时：`getPackageInfo("com.zte.halo.app")` 成功 → `ZTE_POWER_TO_VOICEASSIST = 1`；`com.google.android.googlequicksearchbox` 查不到 → `ZTE_POWER_TO_VOICEASSIST_GOOGLE = 0`（`435d82`～`435e0c`）。
2. `updateSettings`：`mVoiceAssistStatus = Settings.System.getIntForUser("voice_assistant_powerkey_control", ...)`；当 `mVoiceAssistStatus == 1` 且 `ZTE_POWER_TO_VOICEASSIST == 1`（本机无 googlequicksearchbox，走 ZTE 分支）→ `mLongPressOnPowerBehavior = 4`、`mVeryLongPressOnPowerBehavior = 0`（`43a2e0`～`43a32e`；装有 Google 搜索时才是 5）。
3. `powerLongPress`（`437c8c`）里「Power - Long Press - Go To Voice Assist」分支（`437dd2` 起）：
   ```
   if (ZTE_POWER_TO_VOICEASSIST == 1 && mVoiceAssistStatus == 1
       && !isInKidszoneLauncher() && !isInPrivateZoneLauncher()) {
       Intent i = new Intent("event_Home_Longpressed");
       i.putExtra("type", "power_key");
       i.setFlags(0x21000000);
       context.sendBroadcastAsUser(i, UserHandle.CURRENT);
   } else if (ZTE_POWER_TO_VOICEASSIST_GOOGLE == 1 && ...) { ... } else { launchVoiceAssist(...); }
   ```
   - **`event_Home_Longpressed` 是隐式广播，没有 setPackage、没有权限要求** → 任何 App 都能注册接收（486 能旁听电源键）。
   - 但 Halo 的 `UICommandReceiver` 同样注册了该 action → **Halo 也会收到并弹面板**，广播是无序的，无法 abort。
4. `PowerKeyRule.onLongPress` 另有一段（`42bd84` 起）：条件满足时会 `Settings.System.putIntForUser("voice_assistant_powerkey_control", 0, ...)` 并把 `mLongPressOnPowerBehavior` 置 1；实测该设置目前仍是 `voice_assistant_powerkey_control=1`（未变），此分支的具体触发条件未逐位核对，记录备查。

### 4.4 `voice_interaction_service` 写入测试（已恢复）

```
写入： settings put secure voice_interaction_service "com.zte.halo.app/com.zte.halo.app.voiceassist.HaloVoiceInteractionService"
读回： 同值（写入可持久化）
dumpsys voiceinteraction → mEnableService: true, mCurUser: 0, "Enrolled KeyphraseSoundModels: (No active implementation)"
恢复： settings put secure voice_interaction_service ""  → settings get 为空（wc -c = 1）
```

结论：该 secure setting **可写可恢复**；但设备无任何 `VoiceInteractionService` 实现，系统也不读它决定电源键行为（见 4.3，路径里没有它）→ **写这个键不能接管**。若 Phase 4 让 486 实现 `VoiceInteractionService` 并设为助手，仍需实测它是否影响 MyOS 分支（按 §4.3 代码推断：**不会有影响**，推断）。

### 4.5 可选接管路径（**需要你拍板**）

| 路线 | 做法 | 可行性 | 约束/风险 |
|---|---|---|---|
| A. 标准 `VoiceInteractionService` / `ROLE_ASSISTANT` | 486 实现 VIS、占用 `voice_interaction_service` | **代码上不成立**（PhoneWindowManager 的电源键分支不读它） | — |
| B. 可逆禁用 Halo 的 `UICommandReceiver` 组件 + 486 监听 `event_Home_Longpressed` | `pm disable-user --user 0 com.zte.halo.app/<UICommandReceiver 全名>` 一次；486 静态 receiver 收隐式广播 `event_Home_Longpressed`（`type=power_key`）→ 拉 486 | **有希望（未实测）**：禁后该广播无 Halo 接收者；486 能收到；`pm enable` 可一键恢复；state 存在 PackageManager 的 `package-restrictions.xml`，**重启与 root 丢失后仍有效** | 算「动原生组件」（虽然可逆、不卸载）。需你确认是否允许破这条；还须验证禁用该 receiver 是否影响 Halo 其他播控命令（切回原生时 `pm enable` 恢复）及 `cmd package` 是否允许 shell 禁用 priv-app 组件 |
| C. 放弃电源键入口 | 只靠本地 KWS 唤醒 | 成立 | 牺牲「长按 0.5s 唤醒」这一已定体验 |
| D. root 旁路（evdev/改广播） | root 在线时可用 | 与「无 root 用」红线冲突；重启即失效 | 不建议作为主路线 |

**我的建议**：主路线按 §3.4 走本地 KWS；电源键用 **B**（先在你同意后做可逆禁用 UICommandReceiver 的实测探针，验证通过才纳入 Phase 4；验证失败则退 C）。**请你在 A/B/C 里拍板。**

---

## 5. 原生提示音

- 来源：`halo.apk` 的 `assets/`（清单：`logs\apk_halo\halo_audio_assets.txt`）。
- 已提取到 **`app\assets\sounds\`**（26 个 mp3，全部来自 halo.apk，可独立使用、不依赖 Halo 运行时）：

| 类别 | 文件 |
|---|---|
| 唤醒回应 | `tts_wakeup_hai.mp3`（嗨）、`tts_wakeup_nihao.mp3`（你好）、`tts_wakeup_zai.mp3`（在） |
| 确认/成功 | `tts_ok_s.mp3`、`tts_ok_l.mp3`、`tts_done_ok.mp3`、`tts_select.mp3`、`tts_confirm_reboot.mp3`、`tts_confirm_shutdown.mp3`、`tts_calendar_suceess.mp3` |
| 出错/提示 | `tts_need_network.mp3`、`tts_no_contact.mp3`、`tts_no_sim.mp3`、`tts_unsuport_search.mp3`、`tts_unsupport_foldscreen.mp3`、`tts_check_here.mp3`、`tts_settings_here.mp3`、`tts_feedback_ask.mp3`、`tts_feedback_continue.mp3`、`tts_feedback_number.mp3` |
| 其他 | `tts_calling.mp3`、`tts_close.mp3`、`tts_download_app.mp3`、`tts_unlock.mp3`、`drive_mode_enter_tts_nubia.mp3`、`tts_drivemode_quit.mp3` |

**建议**：486 唤醒反馈优先用 `tts_wakeup_zai.mp3`（「在」）或 `tts_wakeup_hai.mp3`；「好了/完成」用 `tts_ok_s.mp3` 或 `tts_done_ok.mp3`。文件偏小（6–81 KB），直接打包进 APK assets 即可。

---

## 6. 原生唤醒词与更换入口

- 唤醒模型文件（设备实测路径）：
  `/data/media/0/Android/data/com.zte.voiceassist.wakeup/files/sm6_xiaoxingxiaoxing.220527S.220527.UBM2.5_pdk6xs_pdk5.2eAI1.36_ubm2.5.uim`
  → 文件名 `xiaoxingxiaoxing` = **「小星小星」**；你的实测也确认它可唤醒。
- WakeupService 资产里另有 `sml_config.xml`（SVA 配置，引用上面这个 .uim）、`chinese_merged_language_model_v2.lat`、`default.lm`。
- 更换入口线索：
  - 系统设置 `custom_wakeup_word_open=0`（自定义唤醒词开关，当前关）。
  - `TrainerService`（exported，权限 normal）+ `WakeupContentProvider.call()` 的 `hasTrainedFileUdk` / `hasTrainedFilePdk` / `startWakeup` / `onWakeupWordChange` → 存在**自定义唤醒词（UDK）训练接口**；`WakeupScheduler` 还观察 `VOICE_ASSISTANT_HARDWARE_VOICE_WAKEUP` 设置做启停。
  - 训练界面在 Halo 设置内（未拆 Halo UI 代码路径）。
- **结论**：当前唤醒词 =「小星小星」；能否由 486 触发训练/切换成自定义词，**Phase 0 未做实证**（需要写探针 APK 调 TrainerService/Provider 的 call，属 Phase 4 工作）。若走不通，486 沿用「小星小星」即可。

---

## 7. Phase 0 期间的可恢复改动与恢复状态

| 改动 | 状态 |
|---|---|
| 飞行模式 `cmd connectivity airplane-mode enable` | 已恢复：`airplane_mode_on=0`，`Wifi is enabled` |
| `settings put secure voice_interaction_service <测试值>` | 已恢复为空串（`settings get` 为空，`wc -c`=1） |
| `/dev/input/event2` 注入电源键（0.55/1.6/3.5/0.1 s） | 无持久改动；结束状态：屏幕 Awake、桌面 |
| `adb logcat -c`（清日志缓冲） | 无持久影响 |
| 你开启系统「语音唤醒」开关（`VOICE_ASSISTANT_HARDWARE_VOICE_WAKEUP=1`） | 保留（你手动开启） |
| 未安装任何 App、未卸载/禁用任何系统组件、未改任何权限/系统文件 | — |

---

## 8. 产出文件

```
voice_486\
  docs\phase0_env.md                  # 基线复核
  docs\phase0_report.md               # 本文件
  app\assets\sounds\*.mp3             # 26 个原生提示音
  logs\phase0_flightmode_logcat_all.txt / _tail2.txt
  logs\phase0_pwr_0_5s.png / _1_6s.png / _3_5s.png / phase0_shortpress_wake.png
  logs\phase0_pwr_0_5s_logcat.txt / _1_6s_logcat.txt / _3_5s_logcat.txt
  logs\apk_wakeup\  (classes.dex、sml_config.xml、dex_disasm.txt 51MB、dex_classes.txt …)
  logs\apk_halo\    (halo_manifest_tree.txt、halo_audio_assets.txt)
  logs\fw\          (services.jar、classes2.dex、classes2_disasm.txt 170MB ← 取证用，可删)
```

---

## 9. 待你拍板

1. **电源键路线**：A（标准 VIS，已判不成立）/ **B（可逆禁用 Halo `UICommandReceiver` + 486 监听 `event_Home_Longpressed`，先做探针）** / C（放弃电源键，只保留语音唤醒）。
2. 其余无异议即按本报告 §0 决策进入 **Phase 1（486 骨架 + 本地 KWS 唤醒 + 本地 STT + DeepSeek 聊天）**。