param(
    [switch]$DebugReceiver,
    [string]$OutName = '',
    [string]$Jdk = $env:JAVA_HOME,
    [string]$BuildTools = $env:ANDROID_BUILD_TOOLS,
    [string]$AndroidJar = $env:ANDROID_JAR,
    [string]$Python = 'python',
    [string]$JniDir = '',
    [string]$LibsDir = '',
    [string]$Keystore = '',
    [string]$KsPass = 'android',
    [string]$Ver = '1.0'
)
# Build 486 voice assistant APK (app/).
# External deps (not in repo):
#   libs/sherpa-onnx-classes.jar, libs/kotlin-stdlib.jar  (or pass -LibsDir)
#   jni/arm64-v8a/{libonnxruntime,libsherpa-onnx-c-api,libsherpa-onnx-cxx-api,libsherpa-onnx-jni}.so (or pass -JniDir)
#   optional STT model files in runtime app files dir (not bundled)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$a = Join-Path $root 'app'
if (-not $Jdk) { throw 'JDK not found: set JAVA_HOME or pass -Jdk <jdk dir>' }
$jdkBin = if (Test-Path -LiteralPath (Join-Path $Jdk 'javac.exe')) { $Jdk } else { Join-Path $Jdk 'bin' }
$env:JAVA_HOME = Split-Path -Parent $jdkBin
if (-not $BuildTools) {
    if ($env:ANDROID_HOME) { $BuildTools = Join-Path $env:ANDROID_HOME 'build-tools\34.0.0' }
    else { throw 'build-tools not found: set ANDROID_HOME or pass -BuildTools <build-tools\34.0.0>' }
}
if (-not $AndroidJar) {
    if ($env:ANDROID_HOME) { $AndroidJar = Join-Path $env:ANDROID_HOME 'platforms\android-34\android.jar' }
    else { throw 'android.jar not found: set ANDROID_HOME or pass -AndroidJar <platforms\android-34\android.jar>' }
}
if (-not $LibsDir) { $LibsDir = Join-Path $root 'libs' }
if (-not $JniDir) { $JniDir = Join-Path $root 'jni\arm64-v8a' }
if (-not $Keystore) {
    if ($env:VOICE486_KEYSTORE) { $Keystore = $env:VOICE486_KEYSTORE }
    else { throw 'No keystore: pass -Keystore <file> (or set VOICE486_KEYSTORE). The same key must sign guardian APK.' }
}
$sherpa = Join-Path $LibsDir 'sherpa-onnx-classes.jar'
$kotlin = Join-Path $LibsDir 'kotlin-stdlib.jar'
foreach ($f in $sherpa,$kotlin) { if (-not (Test-Path -LiteralPath $f)) { throw "missing $f (download sherpa-onnx AAR/jar and kotlin-stdlib; or pass -LibsDir)" } }
$jniFiles = 'libonnxruntime.so','libsherpa-onnx-c-api.so','libsherpa-onnx-cxx-api.so','libsherpa-onnx-jni.so'
foreach ($f in $jniFiles) { if (-not (Test-Path -LiteralPath (Join-Path $JniDir $f))) { throw "missing $f in $JniDir (pass -JniDir)" } }
$bt = $BuildTools
$aj = $AndroidJar
$py = $Python
if ($OutName) { $apkName = $OutName } elseif ($DebugReceiver) { $apkName = "486-v$Ver-debugreceiver" } else { $apkName = "486-v$Ver" }
$manifest = "$a\AndroidManifest.xml"
if ($DebugReceiver) {
    # 仅在真机零 token 调试构建时临时注入 DebugReceiver；正式包的 Manifest 不声明它
    $raw = Get-Content -LiteralPath $manifest -Raw -Encoding UTF8
    $inject = "        <receiver`r`n            android:name=`".DebugReceiver`"`r`n            android:exported=`"true`" />`r`n    </application>"
    $debugManifest = $raw -replace '</application>', $inject
    $manifest = "$a\AndroidManifest.debug.xml"
    Set-Content -LiteralPath $manifest -Value $debugManifest -Encoding UTF8
    Write-Host 'USING DEBUG MANIFEST (DebugReceiver injected)'
}
Remove-Item -Recurse -Force "$a\classes", "$a\dexout" -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$a\classes", "$a\dexout" | Out-Null
$srcs = @(Get-ChildItem "$a\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$cp = "$aj;$sherpa;$kotlin"
$jargs = @('-source', '8', '-target', '8', '-encoding', 'UTF-8', '-Xlint:-options', '-nowarn', '-cp', $cp, '-d', "$a\classes") + $srcs
& "$jdkBin\javac.exe" @jargs
if ($LASTEXITCODE -ne 0) { Write-Host 'javac failed'; exit 1 }
& "$jdkBin\jar.exe" cf "$a\classes.jar" -C "$a\classes" .
& "$bt\d8.bat" --min-api 31 --lib $aj --output "$a\dexout" "$a\classes.jar" $sherpa $kotlin
if ($LASTEXITCODE -ne 0) { Write-Host 'd8 failed'; exit 1 }
if (Test-Path "$a\res") {
    Remove-Item "$a\res.zip" -ErrorAction SilentlyContinue
    & "$bt\aapt2.exe" compile --dir "$a\res" -o "$a\res.zip"
    if ($LASTEXITCODE -ne 0) { Write-Host 'aapt2 compile failed'; exit 1 }
    & "$bt\aapt2.exe" link -o "$a\base.apk" --manifest $manifest -I $aj -R "$a\res.zip" --auto-add-overlay
} else {
    & "$bt\aapt2.exe" link -o "$a\base.apk" --manifest $manifest -I $aj
}
if ($LASTEXITCODE -ne 0) { Write-Host 'aapt2 failed'; exit 1 }
$specObj = @{
    dex_dir = "$a\dexout"
    assets  = "$a\assets"
    libs    = @{
        'lib/arm64-v8a/libonnxruntime.so'        = "$JniDir\libonnxruntime.so"
        'lib/arm64-v8a/libsherpa-onnx-c-api.so'  = "$JniDir\libsherpa-onnx-c-api.so"
        'lib/arm64-v8a/libsherpa-onnx-cxx-api.so'= "$JniDir\libsherpa-onnx-cxx-api.so"
        'lib/arm64-v8a/libsherpa-onnx-jni.so'    = "$JniDir\libsherpa-onnx-jni.so"
    }
}
$specObj | ConvertTo-Json -Depth 4 | Set-Content -Path "$a\pack.json" -Encoding UTF8
& $py "$root\scripts\pack_apk.py" "$a\base.apk" "$a\withdex.apk" "$a\pack.json"
if ($LASTEXITCODE -ne 0) { Write-Host 'pack failed'; exit 1 }
& "$bt\zipalign.exe" -f 4 "$a\withdex.apk" "$a\aligned.apk"
if ($LASTEXITCODE -ne 0) { Write-Host 'zipalign failed'; exit 1 }
$outApk = "$a\$apkName.apk"
& "$bt\apksigner.bat" sign --ks $Keystore --ks-pass "pass:$KsPass" --out $outApk "$a\aligned.apk"
if ($LASTEXITCODE -ne 0) { Write-Host 'sign failed'; exit 1 }
& "$bt\apksigner.bat" verify --print-certs $outApk | Select-Object -First 2
Get-Item $outApk | ForEach-Object { "APP APK OK path=$($_.FullName) size=$($_.Length)" }