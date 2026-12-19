param(
    [string]$Jdk = $env:JAVA_HOME,
    [string]$BuildTools = $env:ANDROID_BUILD_TOOLS,
    [string]$AndroidJar = $env:ANDROID_JAR,
    [string]$Python = 'python',
    [string]$Keystore = '',
    [string]$KsPass = 'android',
    [string]$Ver = '1.0'
)
# Build guardian APK (guardian/). Must be signed with the same keystore as the 486 app
# because the guardian CONTROL permission is signature-protected.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$g = Join-Path $root 'guardian'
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
if (-not $Keystore) {
    if ($env:VOICE486_KEYSTORE) { $Keystore = $env:VOICE486_KEYSTORE }
    else { throw 'No keystore: pass -Keystore <file> (or set VOICE486_KEYSTORE). Must match the key used for the 486 app.' }
}
$bt = $BuildTools
$aj = $AndroidJar
$py = $Python
Remove-Item -Recurse -Force "$g\classes", "$g\dexout" -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$g\classes", "$g\dexout" | Out-Null
$srcs = @(Get-ChildItem "$g\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$jargs = @('-source', '8', '-target', '8', '-encoding', 'UTF-8', '-Xlint:-options', '-nowarn', '-cp', $aj, '-d', "$g\classes") + $srcs
& "$jdkBin\javac.exe" @jargs
if ($LASTEXITCODE -ne 0) { Write-Host 'javac failed'; exit 1 }
& "$jdkBin\jar.exe" cf "$g\classes.jar" -C "$g\classes" .
& "$bt\d8.bat" --min-api 31 --lib $aj --output "$g\dexout" "$g\classes.jar"
if ($LASTEXITCODE -ne 0) { Write-Host 'd8 failed'; exit 1 }
& "$bt\aapt2.exe" link -o "$g\base.apk" --manifest "$g\AndroidManifest.xml" -I $aj
if ($LASTEXITCODE -ne 0) { Write-Host 'aapt2 failed'; exit 1 }
$spec = @{ dex_dir = "$g\dexout" } | ConvertTo-Json
Set-Content -Path "$g\pack.json" -Value $spec -Encoding UTF8
& $py "$root\scripts\pack_apk.py" "$g\base.apk" "$g\withdex.apk" "$g\pack.json"
if ($LASTEXITCODE -ne 0) { Write-Host 'pack failed'; exit 1 }
& "$bt\zipalign.exe" -f 4 "$g\withdex.apk" "$g\aligned.apk"
if ($LASTEXITCODE -ne 0) { Write-Host 'zipalign failed'; exit 1 }
& "$bt\apksigner.bat" sign --ks $Keystore --ks-pass "pass:$KsPass" --out "$g\486-guard-v$Ver.apk" "$g\aligned.apk"
if ($LASTEXITCODE -ne 0) { Write-Host 'sign failed'; exit 1 }
& "$bt\apksigner.bat" verify --print-certs "$g\486-guard-v$Ver.apk" | Select-Object -First 3
Get-Item "$g\486-guard-v$Ver.apk" | ForEach-Object { "GUARD APK OK size=$($_.Length)" }