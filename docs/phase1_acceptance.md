# Phase 1 验收报告 · 486 语音助手接管（nubia NX701J / MyOS14.5.20 / Android 14）

> 时间：2026-12-19 凌晨（约 00:50–01:40）。验收人：主 Agent（真机实测，全程静音、未重启、未改系统分区/AVB/SELinux/rootd/su）。
> 结论：**电源键长按 ~0.5s 唤醒、语音唤醒、静音面板、语音识别、DeepSeek 对话+工具调用、主动接管/切回原生 全部通过；进程被杀/熄屏冷启动两种唤醒亦通过。**

## 1. 最终架构（一句话）

`486 直连 /system/bin/su（rootd4 已写 allow）` → root watcher（uid 0，`runcon u:r:shell:s0`，1.0s 轮询 `dumpsys activity broadcasts` 的 eqt）→ 触发 *电源键长按* 或 *语音唤醒* 广播 → watcher 以 root 身份 `am start WakeActivity` → 面板（静音、STT sherpa-onnx 流式、DeepSeek 流式+工具调用）。

- 接管 = `pm disable --user 0 com.zte.halo.app/.receiver.UICommandReceiver`（关掉原生 Halo 的唤醒入口）+ watcher 常驻。
- 切回原生 = `pm enable` 同一组件 + kill watcher。
- WakeActivity：`launchMode=singleTask`、`showWhenLocked/turnScreenOn`，面板无 TTS、音量 0。

## 2. 为什么用 watcher 轮询而不是普通广播接收

MyOS 的 **AutoLaunch** 在 system_server 层拦截：
1. 486→guard 拉起：`SecurityException: Blocked by AutoLaunch`（guard 通道弃用）。
2. 系统广播投递到后台 486：广播记录 `event_Home_Longpressed` 同时列出 `MainWakeUpReceiver` 与 `org.voice486.app.WakeReceiver`，但带 `reason: skipped by policy at enqueue: Skipping delivery to org.voice486.app / 10453 : autolaunch policy` → **进程被杀后 WakeReceiver 永远收不到电源键广播**。
3. 实测 **uid 0（shell 域）的 `am start` 不受 AutoLaunch 限制**：进程被杀、熄屏（Dozing）时都能直接拉起 WakeActivity。
4. 语音唤醒广播 `OLA_VOICE_KEY` 带 `setPackage=com.zte.halo.app`，第三方本就收不到 → 也只有 root 轮询这一条路。

因此电源键与语音统一走 watcher（同一份 `dumpsys activity broadcasts` 一次 awk 同时取两个 eqt，约 157ms/轮，`nice -n 19`）。

## 3. 验收测试矩阵（真机）

| # | 用例 | 条件 | 结果 |
|---|------|------|------|
| 1 | 构建 + 安装 486-v0.1.apk（15,973,090 B） | — | 成功 |
| 2 | 开启接管（App 按钮 / 486_on.ps1） | root 在线 | UICommandReceiver→disabled，watcher 起 |
| 3 | 切回原生（App 按钮 / 486_off.ps1） | root 在线 | receiver→enabled，watcher 停，tk_wanted=false |
| 4 | 语音唤醒 `OLA_VOICE_KEY(type=voice_wakeup)` | 亮屏+App 进程被 `am kill` | log `voice eqt=…` → WakeActivity 到顶，面板「语音唤醒···在听…」 |
| 5 | 语音唤醒 | **熄屏 Dozing** + 进程被杀 | Dozing→Awake，WakeActivity 到顶 |
| 6 | 电源键长按 0.55s（sendevent event2 KEY_POWER=116） | 亮屏+进程被杀 | log `power eqt=…` → WakeActivity 到顶，面板「电源键···在听…」 |
| 7 | 电源键长按 0.55s | **熄屏 Dozing** + 进程被杀 | Dozing→Awake，WakeActivity 到顶 |
| 8 | 电源键长按（App 在前台，receiver 与 watcher 双触发） | 前台 | singleTask 去重：只一个面板，`intent has been delivered to currently running top-most instance` |
| 9 | DeepSeek 对话（流式） | 主界面输入 "hi" | 回复「嗨，啥事？」 |
| 10 | 工具调用 get_time | "what time is it" | 气泡「🛠 现在时间…」+ 正确答案 |
| 11 | WakeActivity 文本注入 --es q 路径（电池查询） | root am start | 正确答案 + 5 秒追问窗口「可继续追问…」 |
| 12 | STT 离线自检（test_0.wav，136ms） | 主界面「语音模型自检」 | 「对我做了介绍那么我想说的是大家如果对我的研究感兴趣呢」 |
| 13 | 静音 | 全程 | stream 3 volume=0；无 TTS；无新播放器 |
| 14 | PC 脚本 roundtrip：486_status→486_off→486_on→486_status→再测冷启动电源键 | 熄屏 | 全部通过（新 watcher pid 7852 正常唤醒） |
| 15 | AutoLaunch DB 复原 | — | 删除我们加的 2 条 white_list，恢复原样（文件 system:system 660，integrity ok） |
| 16 | onStop 补丁（HOME/熄屏立即停麦并关面板）重建安装后回归 | 熄屏 Dozing + 进程被杀 → 电源键 0.55s → Awake+面板 → HOME | 面板立即关闭（顶层回 launcher，无 WakeActivity 记录）；watcher 7852 存活；结束态 Dozing + 音量 0 |

## 4. 已知边界与限制

1. **重启后**：临时 root（rootd/su）随重启消失 → watcher 与 su 都没了；而 `pm disable` 是持久化的，Halo UICommandReceiver 会保持 disabled，此时**原生与 486 都无唤醒**直到重新获得 root。
   - 恢复路径 A：按你原来的流程重新 root（PC 端）→ 打开 486（自动自愈：wanted&&disabled&&watcher 不在 → 重新禁用+拉起 watcher）。
   - 恢复路径 B（想先要回原生）：重新 root 后点「切回原生」或在 PC 跑 `486_off.ps1`；root 不在线时无法自动恢复（PM 需要 root）。
2. **非 root 时**：486 软件照常可用（主界面聊天/工具/自检直接走 API，不依赖 root）；顶栏显示「Root 未连接…」。此时不会替换原生（接管未生效）。
3. **真实麦克风口述**：STT 引擎已用 wav 自检验证、面板的文本注入路径已验证；「对着手机说一句 → 自动发送 → 回答」的真人口述没做（你睡了、全程静音），建议白天说一句验证。
4. 电源键**长按 ~0.5s** 是实测值；按 1s 以上是否触发系统关机菜单等未验证。
5. watcher 轮询单次 ~157ms，1.0s 一轮，全进程 `nice -n 19`，常驻约 1 个 sh 进程；耗电很小但并非为零。
6. 旧代码：`GuardClient/GuardBusReceiver` 已弃用仍留在包内；manifest 还有旧 guard 权限声明（无影响）。
7. 设备 logcat 不稳定（`logcat -d` 常空），排障请用文件日志：`/data/data/org.voice486.app/files/voice486_watch.log`。

## 5. 设备端关键文件

- `/data/data/org.voice486.app/files/voice486_watch.sh`（watcher 脚本，含 voice+power 两个 eqt 检测）
- `/data/data/org.voice486.app/files/voice486_watch.pid` / `voice486_watch.log`（超 64KB 自动清空）
- `/data/data/org.voice486.app/shared_prefs/v486.xml`：`api_key`(XOR)、`mode`、`tk_wanted`、`guard_state`、会话等
- `/data/local/tmp/rootd.sock`、`rootd.allow`（含 `10453 org.voice486.app`）

## 6. PC 端工具

- `scripts\486_status.ps1`：只读体检（root/disabledComponents/watcher/tk_wanted/电源/音量）
- `scripts\486_on.ps1`：开启接管（pm disable + 改 tk_wanted=true + 起 watcher）
- `scripts\486_off.ps1`：切回原生（pm enable + 改 tk_wanted=false + 停 watcher）
- 用法：`pwsh -File scripts\486_xxx.ps1`（默认 Serial `<SERIAL>`，adb `adb`，可 `-Serial` 覆盖）