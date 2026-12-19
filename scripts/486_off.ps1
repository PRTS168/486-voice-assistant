# 486 接管开关（PC 侧）: 切回原生 = 恢复 Halo 入口 + 停掉 watcher + 清 tk_wanted
# 用法: pwsh -File 486_off.ps1 [-Serial <device-serial>]
param([string]$Serial = '', [string]$Adb = 'adb')
$adbArgs = @()
if ($Serial) { $adbArgs = @('-s', $Serial) }

$dev = @'
#!/system/bin/sh
runcon u:r:shell:s0 pm enable --user 0 com.zte.halo.app/.receiver.UICommandReceiver
P=$(cat /data/data/org.voice486.app/files/voice486_watch.pid 2>/dev/null)
[ -n "$P" ] && kill $P 2>/dev/null
rm -f /data/data/org.voice486.app/files/voice486_watch.pid
F=/data/data/org.voice486.app/shared_prefs/v486.xml
if [ -f "$F" ]; then
  runcon u:r:shell:s0 am force-stop org.voice486.app
  sed 's|name="tk_wanted" value="true"|name="tk_wanted" value="false"|' "$F" > /data/local/tmp/v486_tmp.xml
  cat /data/local/tmp/v486_tmp.xml > "$F"
  rm -f /data/local/tmp/v486_tmp.xml
fi
echo "--- disabledComponents ---"
runcon u:r:shell:s0 dumpsys package com.zte.halo.app | grep -A3 disabledComponents | head -5
echo "--- tk_wanted ---"
grep -o 'tk_wanted" value="[a-z]*' "$F"
echo OFF_DONE
'@

$tmp = Join-Path $env:TEMP '486_off_dev.sh'
[IO.File]::WriteAllText($tmp, ($dev -replace "`r`n", "`n"), (New-Object Text.UTF8Encoding($false)))
& $Adb @adbArgs push $tmp /data/local/tmp/486_off.sh | Out-Null
& $Adb @adbArgs shell "su -c 'runcon u:r:shell:s0 sh /data/local/tmp/486_off.sh'; rm -f /data/local/tmp/486_off.sh"