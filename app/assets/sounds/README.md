# app/assets/sounds

原工程此目录下的 26 个 `tts_*.mp3` 提示音提取自厂商 `halo.apk` 的 `assets/`（如 `tts_wakeup_zai.mp3`、`tts_ok_s.mp3` 等），
属于**厂商资产，不随本仓库分发**。

- 486 当前只引用其中一个文件：`sounds/tts_wakeup_zai.mp3`（唤醒回应「在」），首次播放时会被复制到应用私有目录 `wake_chime.mp3`。
- 该文件缺失**不会导致崩溃**（`WakeKwsService.playWakeSound()` 用 `try/catch (Throwable)` 包裹，读取失败即静默跳过）。
- 如需提示音，请自行准备同名（`tts_wakeup_zai.mp3`）或任意 mp3，放入本目录后重新构建：
  `scripts/build_app.ps1` 会把 `app/assets/` 整体打进 APK。
- 其他提示音文件名仅作为历史记录出现在 `docs/` 中，可按需自行添加（例如 `tts_ok_s.mp3`、`tts_done_ok.mp3`）。