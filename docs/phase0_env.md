# Phase 0 · 设备基线复核（phase0_env.md）

采集时间：2026-12-18 23:57 ～ 23:59（CST，<PC> 本机 → adb 设备 `<SERIAL>`）
性质：只读，未改动设备任何配置。

## 1. 设备基本信息

| 项 | 值 |
|---|---|
| 型号 / 产品 | NX701J / P898A11 |
| 系统 | MyOS14.5.20_NX701J，Android 14（SDK 34） |
| 内核 | `5.10.226-android12-9-00047-g4968e29b7f92-ab12786767` |
| uptime | 74970 s（约 20.8 h，与 22:37 文档快照同一开机周期） |
| 电量 / 温度 | 70%，25.0 ℃ |
| 设备时间 | 2026-12-18 23:58:17 +0800 |
| adb | `adb`，`<SERIAL> device`（product:CN_P898A11 model:NX701J device:P898A11） |

## 2. root 与临时 root 基座

| 项 | 状态 |
|---|---|
| `su -c id -u` | `0`（root 在线） |
| SELinux | `Permissive` |
| `rootd4` | 运行中，pid 30225（与 12-18 22:37 快照一致） |
| `temproot-hide` | 运行中，pid 20719 |
| `/system/bin/su` | `-rwxr-xr-x 1 root root 15800 2026-12-18 03:10 /system/bin/su` |
| 管理器 | `org.temproot.manager` v2.6（versionCode 8），UID 10441，lastUpdate 2026-12-18 03:02:13 |
| 隐藏模块 | `temproot_hide` v1.0.1（versionCode 2），config: `enabled=1 hide_overlay=1 hide_selinux=1 hide_tmp=1 poll_ms=8 audit_ms=5000 full_ms=10000 skip_packages=org.temproot.manager` |
| `rootd.allow` | `10222 bin.mt.plus`、`10373 org.sharkdroid`、`10359 com.a41probe.monitor`（3 条，与文档一致） |
| 其他包 | `org.temproot.hidetest` UID 10442（测试包，versionName=null） |

daemon.log 最新行：`12-18 23:39:54.951 HIDE pid=3133 uid=10198 ns=4026535051 did=7`（隐藏模块活跃）。

## 3. 系统助手相关设置（只读）

```
assistant=
voice_interaction_service=
voice_recognition_service=null
global_assistant=null
enabled_assist=null
```

（`secure assistant`、`secure voice_interaction_service` 为空串；其余为 null）

## 4. 相关包与 UID

| 包 | UID | 备注 |
|---|---|---|
| com.zte.voiceassist.wakeup | 10219 | APK: `/system/priv-app/WakeupService/WakeupService.apk` |
| com.zte.halo.app | 10208 | APK: `/system/priv-app/HaloBaseApp_Baidu/HaloBaseApp_Baidu.apk` |
| com.zte.tts | 10233 | APK: `/system/priv-app/ZteTts/ZteTts.apk` |
| com.quicinc.voice.activation | 10307 | APK: `/system_ext/priv-app/QualcommVoiceActivation/QualcommVoiceActivation.apk` |
| org.temproot.manager | 10441 | 管理器 |
| org.temproot.hidetest | 10442 | 测试包 |

## 5. 与文档快照的差异

- 无实质差异：root 在线、Permissive、rootd4 同 pid、rootd.allow 3 条、管理器 v2.6、隐藏模块 v1.0.1 与快照一致。
- 新增采集：电量 70%、uptime 74970 s、系统时间 2026-12-18 23:58（供后续日志对时）。
- 仍未出现 486 的包名（按计划尚未写代码）。

## 6. 复现命令

```powershell
$adb = 'adb'; $dev = '<SERIAL>'
& $adb -s $dev shell 'getprop ro.product.model; getprop ro.product.device; getprop ro.build.display.id; getprop ro.build.version.release; getprop ro.build.version.sdk; uname -r; cat /proc/uptime'
& $adb -s $dev shell 'su -c "id -u; getenforce; pgrep -x rootd4; ls -l /system/bin/su"'
& $adb -s $dev shell 'cat /data/local/tmp/rootd.allow'
& $adb -s $dev shell 'dumpsys package org.temproot.manager | grep -E "versionName|versionCode|userId="'
& $adb -s $dev shell 'su -c "cat /data/adb/temproot_hide/config"'
& $adb -s $dev shell 'for k in assistant voice_interaction_service voice_recognition_service; do echo $k=$(settings get secure $k); done; echo global_assistant=$(settings get global assistant)'
& $adb -s $dev shell 'pm list packages -U | grep -E "voiceassist|halo|zte.tts|quicinc.voice|temproot"'
```