# Manual APK build (no Gradle / AGP, only aapt2 + javac + d8 + apksigner).
# Usage:  powershell -ExecutionPolicy Bypass -File build.ps1
$ErrorActionPreference = 'Continue'

$root = Split-Path -Parent $MyInvocation.MyCommand.Definition
$tools = Join-Path (Split-Path -Parent $root) 'tools'
$jdk   = Join-Path $tools 'jdk17'
$sdk   = Join-Path $tools 'android-sdk'
$bt    = Join-Path $sdk 'build-tools\34.0.0'
$jar   = Join-Path $sdk 'platforms\android-34\android.jar'
$out   = Join-Path $root 'build'
$dist  = Join-Path $root 'dist'

$env:JAVA_HOME = $jdk
$env:PATH = (Join-Path $jdk 'bin') + ';' + $env:PATH

$required = @(
    $jar,
    (Join-Path $bt 'aapt2.exe'),
    (Join-Path $bt 'd8.bat'),
    (Join-Path $bt 'zipalign.exe'),
    (Join-Path $bt 'apksigner.bat'),
    (Join-Path $jdk 'bin\javac.exe')
)
foreach ($p in $required) {
    if (-not (Test-Path $p)) { throw "missing build tool: $p" }
}

if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $out, (Join-Path $out 'gen'), (Join-Path $out 'classes'),
    (Join-Path $out 'dex'), $dist | Out-Null

function Step($n) { Write-Host ""; Write-Host "=== $n ===" -ForegroundColor Cyan }

# 1) resources
Step 'aapt2 compile'
& (Join-Path $bt 'aapt2.exe') compile --dir (Join-Path $root 'res') -o (Join-Path $out 'res.zip')
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

# personal build: copy resources, then swap the footer credit before compiling
$resZips = @((Join-Path $out 'res.zip'))
if ($env:TVCAST_PERSONAL -eq '1') {
    Step 'aapt2 compile (personal)'
    $resPersonal = Join-Path $out 'res-personal'
    Copy-Item (Join-Path $root 'res') $resPersonal -Recurse -Force
    $strings = Join-Path $resPersonal 'values\strings.xml'
    $text = Get-Content $strings -Raw -Encoding UTF8
    $text = [regex]::Replace($text, '<string name="footer_credit">.*?</string>', '<string name="footer_credit">Designed by WGM</string>')
    [System.IO.File]::WriteAllText($strings, $text, (New-Object System.Text.UTF8Encoding($false)))
    & (Join-Path $bt 'aapt2.exe') compile --dir $resPersonal -o (Join-Path $out 'res-personal.zip')
    if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile (personal) failed' }
    $resZips = @((Join-Path $out 'res-personal.zip'))
    Write-Host "  + footer: Designed by WGM" -ForegroundColor Yellow
}

Step 'aapt2 link'
& (Join-Path $bt 'aapt2.exe') link -o (Join-Path $out 'base.apk') `
    -I $jar `
    --manifest (Join-Path $root 'AndroidManifest.xml') `
    --java (Join-Path $out 'gen') `
    --min-sdk-version 30 --target-sdk-version 34 `
    --version-code 1 --version-name 1.0 `
    --auto-add-overlay `
    $resZips
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

# 2) java sources
Step 'javac'
$sources = @()
$sources += (Get-ChildItem (Join-Path $root 'src') -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$sources += (Get-ChildItem (Join-Path $out 'gen') -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$libJars = @()
$media3Dir = Join-Path $tools 'media3'
if (Test-Path $media3Dir) {
    $libJars += (Get-ChildItem $media3Dir -Filter '*.jar' | ForEach-Object { $_.FullName })
$ijkJar = Join-Path $tools 'ijk\ijkplayer-java.jar'
if (Test-Path $ijkJar) { $libJars += $ijkJar }

        

}
$classpath = (@($jar) + $libJars) -join ';'

& (Join-Path $jdk 'bin\javac.exe') -encoding UTF-8 -source 11 -target 11 -nowarn -Xlint:-deprecation `
    -classpath $classpath -d (Join-Path $out 'classes') @sources
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

# 3) dex
Step 'd8'
# a uniquely named jar avoids collisions with a stale, locked classes.jar
$classJar = Join-Path $env:TEMP ('tvcast-classes-' + [guid]::NewGuid().ToString('N').Substring(0, 8) + '.jar')
& (Join-Path $jdk 'bin\jar.exe') cf $classJar -C (Join-Path $out 'classes') .
if ($LASTEXITCODE -ne 0) { throw 'jar failed' }
$dexDir = Join-Path $out 'dex'
if (Test-Path $dexDir) { Remove-Item $dexDir -Recurse -Force -ErrorAction SilentlyContinue }
New-Item -ItemType Directory -Force -Path $dexDir | Out-Null
$dexInputs = @($classJar) + $libJars
& (Join-Path $bt 'd8.bat') --release --min-api 30 --lib $jar `
    --output $dexDir @dexInputs
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }
Remove-Item $classJar -Force -ErrorAction SilentlyContinue

# 4) pack dex into the resource apk
Step 'package'
Copy-Item (Join-Path $out 'base.apk') (Join-Path $out 'unsigned.apk') -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open((Join-Path $out 'unsigned.apk'), 'Update')
$dexFiles = Get-ChildItem (Join-Path $out 'dex') -Filter '*.dex' | Sort-Object Name
foreach ($dex in $dexFiles) {
    $existing = $zip.GetEntry($dex.Name)
    if ($existing) { $existing.Delete() }
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $zip, $dex.FullName, $dex.Name,
        [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
}
# ijkplayer native libraries
$ijkDir = Join-Path $tools 'ijk\jni\armeabi-v7a'
if (Test-Path $ijkDir) {
    foreach ($so in (Get-ChildItem $ijkDir -Filter '*.so')) {
        $entryName = 'lib/armeabi-v7a/' + $so.Name
        $existing = $zip.GetEntry($entryName)
        if ($existing) { $existing.Delete() }
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $zip, $so.FullName, $entryName,
            [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
}
# embedded AirPlay native library (built from uxplay-android)
$airplaySo = Join-Path $tools 'airplay\out\libairplay-jni.so'
if (Test-Path $airplaySo) {
    $entryName = 'lib/armeabi-v7a/libairplay-jni.so'
    $existing = $zip.GetEntry($entryName)
    if ($existing) { $existing.Delete() }
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $zip, $airplaySo, $entryName,
        [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    Write-Host "  + libairplay-jni.so"
} else {
    Write-Host "  ! libairplay-jni.so missing (embedded AirPlay disabled)"
}
$zip.Dispose()

# 5) align + sign
Step 'zipalign'
& (Join-Path $bt 'zipalign.exe') -f 4 (Join-Path $out 'unsigned.apk') (Join-Path $out 'aligned.apk')
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

Step 'sign'
$ks = Join-Path $tools 'tvcast-debug.jks'
if (-not (Test-Path $ks)) {
    & (Join-Path $jdk 'bin\keytool.exe') -genkeypair -v -keystore $ks -alias tvcast `
        -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass android -keypass android `
        -dname "CN=TVCast, OU=Dev, O=TVCast, L=Local, S=Local, C=CN"
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
}
$apk = Join-Path $dist 'TVCast-receiver.apk'
& (Join-Path $bt 'apksigner.bat') sign --ks $ks --ks-key-alias tvcast `
    --ks-pass pass:android --key-pass pass:android `
    --out $apk (Join-Path $out 'aligned.apk')
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }

Step 'verify'
& (Join-Path $bt 'apksigner.bat') verify --print-certs $apk

Write-Host ""
Write-Host ("APK: {0}  ({1:N2} MB)" -f $apk, ((Get-Item $apk).Length / 1MB)) -ForegroundColor Green
