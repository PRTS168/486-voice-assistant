# 原生语音助手 Halo 逆向取证（"真相"版）

本文件是对 nubia NX701J（MyOS 14.5.20 / Android 14 / 内核 5.10.226）自带语音助手 **Halo** 的只读取证总结，
用于回答「原生语音助手到底是怎么被唤起的、无 root 能不能接住、486 为什么要这样设计」。
完整过程、原始证据索引与逐条命令见 `docs/phase0_report.md`、`docs/phase0_env.md` 与 `docs/design/语音助手_目标3_详细交接文档_20261218.md`。

> 方法：adb 只读查询 + 可恢复操作（飞行模式、settings 写入后还原、root 下向 `/dev/input/event2` 注入电源键）+
> 拆包反编译（`WakeupService.apk`、`halo.apk`、`services.jar`）。只写有证据的结论，推断另行标注。

## 0. 一句话结论

| 问题 | 真相 |
|---|---|
| 离线能唤醒吗？ | **能**。飞行模式 + Wi-Fi 关闭时，唤醒词仍触发 Halo 面板（APM 音频记录显示播放 0.4 s 提示音后开麦 3.1 s）。 |
| 唤醒是谁做的？ | 高通 SVA 低功耗唤醒，由系统私有应用 `com.zte.voiceassist.wakeup`（`/system/priv-app/WakeupService`）承载；唤醒词模型是 **「小星小星」**。 |
| 唤醒事件发到哪？ | 只发一条**定向广播** `com.zte.halo.app.action.OLA_VOICE_KEY`（`setPackage("com.zte.halo.app")`，`type=voice_wakeup`）。**普通 App 无 root 收不到。** |
| 语音识别在哪？ | **云端**（`https://halo-v3.ztems.com/zte/asr-stream/api/v1/ask`，无鉴权返回 `{"message":"鉴权信息为空","status":3020}`），不是本地 STT。 |
| 系统助手入口？ | 设备**没有任何 `VoiceInteractionService` 实现**，`assistant` 角色为空；Halo 是厂商私有入口。 |
| 电源键怎么工作？ | MyOS 私有逻辑：`voice_assistant_powerkey_control=1` 时，长按约 **0.5–1.6 s 直接弹 Halo 语音面板**（不走系统电源菜单）；约 3.5 s 时先 Halo 后系统电源菜单；短按正常开关屏。 |
| 电源键能被第三方独占吗？ | 无 root 且不动 Halo 时**不能**：系统发的是隐式广播 `event_Home_Longpressed`（`type=power_key`），486 能旁听，但 Halo 的 `UICommandReceiver` 也会收到并弹面板，无序广播无法 abort。 |
| 486 的取舍 | 唤醒走**本地 KWS（sherpa-onnx 前台服务）**；电源键走「**可逆禁用 Halo 的 `UICommandReceiver` + 486 监听 `event_Home_Longpressed`**」（`scripts/486_on.ps1` / `486_off.ps1` 一键切换）；原生提示音可复用但属厂商资产不随仓库分发。 |

## 1. 设备上的相关包与组件

| 包 | 角色 / 关键组件 |
|---|---|
| `com.zte.voiceassist.wakeup`（uid 10219，`/system/priv-app/WakeupService`） | 唤醒服务。`WakeupService`、`TrainerService`、`WakeupContentProvider`（authority `com.zte.voiceassist.wakeup.provider`）均 `exported=true`，保护权限 `com.zte.voiceassist.wakeup.bind.wakeup` 与 `...permission.wakeup.file` 实测均为 `prot=normal`（第三方声明即可获得）。另有 `LaunchAppReceiver`（只打日志，不拉起 Halo）。 |
| `com.zte.halo.app`（uid 10208） | 原生语音助手 UI/对话。入口组件 `com.zte.halo.app/.receiver.UICommandReceiver`（`exported=true`、无权限），intent-filter 含 `OLA_VOICE_KEY` 与 `event_Home_Longpressed`；语音面板窗口由它弹出。 |
| `com.zte.tts`（uid 10233） | 系统 TTS（486 已决定完全不用 TTS）。 |
| `com.quicinc.voice.activation`（uid 10307） | 高通语音激活框架（SVA），与唤醒相关。 |

## 2. 唤醒链路（为什么无 root 接不住）

反编译 `WakeupService.apk`（`com.zte.voiceassist.wakeup`）得到的唯一出口：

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

- 整个包里只有这一处 `sendBroadcast`（其余是 androidx LocalBroadcastManager 与 `PermissionActivity` 的本地广播，与唤醒无关）。
- **旧认知更正**：「检出后由同包 `LaunchAppReceiver` 拉起 Halo」不成立——`LaunchAppReceiver.onReceive` 只有一行日志，filter 是 `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`；真正拉起 Halo 的是上面的定向广播。
- `WakeupService$2.onBind` 返回一个 `Messenger`（`mServerMessenger`），请求码涵盖 `REGISTER_CLIENT`(4096) / `ESTABLISH_SESSION`(4100) / `START_RECOGNITION`(4112) / `STOP_RECOGNITION`(4114) / `RELOAD` 等（4096–4121 成对、4355 `MSG_QUERY_SOUND_MODEL_DONE`、1 `MSG_DELAY_INIT`）。通知类只有：
  - `MSG_VOICE_REQUEST_IND = 4352`：仅热词录音路径调用，与「检出」无关；
  - `MSG_DETECTION_IND = 4353`：**定义了但全 dex 无任何引用/发送**；
  - `MSG_AUDIO_SERVER_DIED_IND = 4354`：服务死亡通知。
  → Messenger 是**控制面**，不是事件面。
- `WakeupContentProvider.call()` 支持 `hasTrainedFile` / `startWakeup` / `hasTrainedFileUdk` / `hasTrainedFilePdk` / `onWakeupWordChange`，全是训练/查询类，**没有唤醒事件订阅接口**。
- 结论：**无 root 无法接住原生唤醒事件**（定向广播限制 + 控制面 Messenger + Provider 无事件）。因此 486 用本地 KWS（sherpa-onnx，前台服务 + 麦克风前台服务类型 + 电池优化白名单 + 开机自启 + 录音权限）自建唤醒，不依赖 Halo。

## 3. 电源键真相

### 3.1 实测（root 向 `/dev/input/event2`（pmic_pwrkey, KEY_POWER）注入按下/抬起）

| 按住时长 | 结果 |
|---|---|
| 0.55 s | 弹出 **Halo 半屏语音面板**（底部「请说语音指令」+ 建议词），**没有电源菜单**；`mCurrentFocus=...com.zte.halo.app`，APM 记录 `startOutput/startInput packageName com.zte.halo.app` |
| 1.6 s | 仍只弹 Halo 面板，无电源菜单 |
| 3.5 s | 先 Halo，随后出现系统电源菜单（`MFVActionsDialog`：关机 / 重启） |
| 0.1 s 短按 ×2 | 正常开关屏（`mWakefulness: Awake → Dozing → Awake`） |

即：**0.5 s 左右的长按就会拉起 Halo**；电源菜单阈值在 1.6 s 之后、3.5 s 之前（未精测）。

### 3.2 源码级（`services.jar` → `classes2.dex` → `com.android.server.policy.PhoneWindowManager`）

1. 启动时 `getPackageInfo("com.zte.halo.app")` 成功 → `ZTE_POWER_TO_VOICEASSIST = 1`（设备无 googlequicksearchbox → Google 分支为 0）。
2. `updateSettings`：`mVoiceAssistStatus = Settings.System.getIntForUser("voice_assistant_powerkey_control", ...)`；
   当 `mVoiceAssistStatus == 1 && ZTE_POWER_TO_VOICEASSIST == 1` → `mLongPressOnPowerBehavior = 4`、`mVeryLongPressOnPowerBehavior = 0`。
3. `powerLongPress` 的「Long Press → Voice Assist」分支（本机走 ZTE 分支）：
   ```
   if (ZTE_POWER_TO_VOICEASSIST == 1 && mVoiceAssistStatus == 1
       && !isInKidszoneLauncher() && !isInPrivateZoneLauncher()) {
       Intent i = new Intent("event_Home_Longpressed");
       i.putExtra("type", "power_key");
       i.setFlags(0x21000000);
       context.sendBroadcastAsUser(i, UserHandle.CURRENT);
   } ...
   ```
   - 该广播**没有 setPackage、没有权限要求** → 任何 App 都能收到（486 因此能旁听电源键）。
   - 但 Halo 的 `UICommandReceiver` 也注册了该 action → Halo 同样会弹面板；**广播是无序的，无法 abort**。
4. 设备上 `settings get secure voice_interaction_service` 与 `assistant` 均为空；`cmd package query-services -a android.service.voice.VoiceInteractionService` → `No services found`。
   写入 `voice_interaction_service` 可持久化，但系统电源键分支**不读它**，所以标准的 `VoiceInteractionService` / `ROLE_ASSISTANT` 接管路线不成立（代码级判断）。

### 3.3 486 的电源键路线

- 486 不卸载 `com.zte.halo.app` / `com.zte.voiceassist.wakeup`。
- 「开启接管」时执行（`scripts/486_on.ps1`）：
  `pm disable --user 0 com.zte.halo.app/.receiver.UICommandReceiver` → Halo 不再收到 `event_Home_Longpressed` / `OLA_VOICE_KEY`；
  486 自己的监听（本地 KWS + 电源键 watcher）接手；同时把 App 偏好 `tk_wanted` 置 `true`。
- 「切回原生」时执行（`scripts/486_off.ps1`）：`pm enable --user 0 ...UICommandReceiver`，停掉 watcher，`tk_wanted=false`。
- 组件禁用状态存在 PackageManager 的 `package-restrictions.xml`，**重启与 root 丢失后仍保持**——所以 486 在无 root 时依然能保持接管；需要 root 的只是 watcher 启动等步骤，非 root 时 486 仍可正常运行、只是不替换原生 Halo。

## 4. 离线与云端

- 飞行模式 + Wi-Fi 关闭下唤醒词仍有效（本地 SVA 模型检出）；Halo 面板能弹出并播放提示音、开麦。
- 原生**语音识别在云端**：`https://halo-v3.ztems.com/zte/asr-stream/api/v1/ask` 为流式接口，需鉴权；本地没有可复用的离线 STT 模型。
- 486 因此采用本地 sherpa-onnx 流式 STT（模型文件由用户放到 App 私有目录 `stt/`，不随仓库分发），完全不需要 TTS（不出声，纯文字 + 可选提示音）。

## 5. 原生提示音与唤醒词

- `halo.apk` 的 `assets/` 内含 26 个预录提示音（`tts_wakeup_hai.mp3`、`tts_wakeup_nihao.mp3`、`tts_wakeup_zai.mp3`、`tts_ok_s.mp3`、`tts_done_ok.mp3`、`tts_need_network.mp3` 等），可独立播放、不依赖 Halo 运行时；**属厂商资产，本仓库不包含**（见 `app/assets/sounds/README.md`）。
- 原生唤醒词：模型文件 `/data/media/0/Android/data/com.zte.voiceassist.wakeup/files/sm6_xiaoxingxiaoxing.220527S.220527.UBM2.5_pdk6xs_pdk5.2eAI1.36_ubm2.5.uim` → **「小星小星」**。
- 换词线索：系统设置 `custom_wakeup_word_open=0`；`TrainerService` + `WakeupContentProvider` 有 UDK/PDK 训练接口（`hasTrainedFileUdk`、`onWakeupWordChange` 等），**能否由第三方触发训练/换词未实证**，列为后续工作；486 默认沿用「小星小星」或自带 KWS 词。
- 其他相关系统开关：`VOICE_ASSISTANT_HARDWARE_VOICE_WAKEUP=1`（语音唤醒总开关）、`voice_wakeup_screen_open=0`、`voice_assistant_powerkey_control=1`。

## 6. 取证边界

- 未逐位核对 `PowerKeyRule.onLongPress` 中把 `voice_assistant_powerkey_control` 置 0 的分支触发条件（实测未触发）。
- `TrainerService` / Provider 的 UDK 换词未做实机探针。
- 零售版 `logcat` 只保留少量 tag（auditd / Telecom / APM …），本报告以 APM 音频记录 + dumpsys + 截图 + 反编译为主证据。
- 本文件不包含任何设备序列号、个人路径或厂商二进制；原始报告 `docs/phase0_report.md` 已同步脱敏。