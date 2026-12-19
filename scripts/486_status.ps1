# 486 状态体检（PC 侧，只读）
# 用法: pwsh -File 486_status.ps1 [-Serial <device-serial>]
param([string]$Serial = '', [string]$Adb = 'adb')
$adbArgs = @()
if ($Serial) { $adbArgs = @('-s', $Serial) }

$dev = @'
#!/system/bin/sh
echo "root_uid=$(runcon u:r:shell:s0 id -u 2>/dev/null)"
echo "--- halo disabledComponents ---"
runcon u:r:shell:s0 dumpsys package com.zte.halo.app | grep -A3 disabledComponents | head -5
echo "--- watcher ---"
P=$(cat /data/data/org.voice486.app/files/voice486_watch.pid 2>/dev/null)
echo "pid=$P"
if [ -n "$P" ]; then kill -0 $P 2>/dev/null && echo WATCHER_ALIVE || echo WATCHER_DEAD; fi
tail -3 /data/data/org.voice486.app/files/voice486_watch.log 2>/dev/null
echo "--- tk_wanted ---"
grep -o 'tk_wanted" value="[a-z]*' /data/data/org.voice486.app/shared_prefs/v486.xml
echo "--- power / top ---"
runcon u:r:shell:s0 dumpsys power | grep -m1 mWakefulness=
runcon u:r:shell:s0 dumpsys activity activities | grep -m1 topResumedActivity
echo "--- media volume ---"
runcon u:r:shell:s0 cmd media_session volume --stream 3 --get | tail -1
echo STATUS_DONE
'@

$tmp = Join-Path $env:TEMP '486_status_dev.sh'
[IO.File]::WriteAllText($tmp, ($dev -replace "`r`n", "`n"), (New-Object Text.UTF8Encoding($false)))
& $Adb @adbArgs push $tmp /data/local/tmp/486_status.sh | Out-Null
& $Adb @adbArgs shell "su -c 'runcon u:r:shell:s0 sh /data/local/tmp/486_status.sh'; rm -f /data/local/tmp/486_status.sh"