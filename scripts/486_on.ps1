# 486 接管开关（PC 侧）: 开启接管 = 禁用 Halo 入口 + 启动 root 语音/电源键监听
# 用法: pwsh -File 486_on.ps1 [-Serial <device-serial>]
param([string]$Serial = '', [string]$Adb = 'adb')
$adbArgs = @()
if ($Serial) { $adbArgs = @('-s', $Serial) }

$dev = @'
#!/system/bin/sh
runcon u:r:shell:s0 pm disable --user 0 com.zte.halo.app/.receiver.UICommandReceiver
F=/data/data/org.voice486.app/shared_prefs/v486.xml
if [ -f "$F" ]; then
  runcon u:r:shell:s0 am force-stop org.voice486.app
  sed 's|name="tk_wanted" value="false"|name="tk_wanted" value="true"|' "$F" > /data/local/tmp/v486_tmp.xml
  cat /data/local/tmp/v486_tmp.xml > "$F"
  rm -f /data/local/tmp/v486_tmp.xml
fi
SP=/data/data/org.voice486.app/files/voice486_watch.sh
LG=/data/data/org.voice486.app/files/voice486_watch.log
PF=/data/data/org.voice486.app/files/voice486_watch.pid
OLD=$(cat $PF 2>/dev/null); [ -n "$OLD" ] && kill $OLD 2>/dev/null
rm -f $PF
if [ ! -f "$SP" ]; then echo "NO_WATCHER_SCRIPT: 请先打开 486 App 点一次“开启接管”生成脚本"; exit 2; fi
runcon u:r:shell:s0 setsid sh $SP </dev/null >>$LG 2>&1 &
echo SPAWNED
'@

$tmp = Join-Path $env:TEMP '486_on_dev.sh'
[IO.File]::WriteAllText($tmp, ($dev -replace "`r`n", "`n"), (New-Object Text.UTF8Encoding($false)))
& $Adb @adbArgs push $tmp /data/local/tmp/486_on.sh | Out-Null
& $Adb @adbArgs shell "su -c 'runcon u:r:shell:s0 sh /data/local/tmp/486_on.sh'; rm -f /data/local/tmp/486_on.sh"
Start-Sleep -Seconds 2
& $Adb @adbArgs shell "su -c 'cat /data/data/org.voice486.app/files/voice486_watch.pid'; echo ''; su -c 'tail -2 /data/data/org.voice486.app/files/voice486_watch.log'"
Write-Host '已执行开启接管。若上面 tail 出现 start lv=... lp=... 即 watcher 正常。'