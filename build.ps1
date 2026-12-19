$ErrorActionPreference = 'Stop'

$jdkDir = (Get-ChildItem "C:\Program Files\Eclipse Adoptium" -Directory | Where-Object { $_.Name -like "jdk-17*" } | Select-Object -First 1).FullName
if (-not $jdkDir) { throw "JDK 17 not found" }

$sdkRoot = "C:\Android\Sdk"
$gradleBin = "C:\Android\gradle\gradle-8.5\bin\gradle.bat"
$apksigner = "$sdkRoot\build-tools\34.0.0\apksigner.bat"

$env:JAVA_HOME = $jdkDir
$env:ANDROID_HOME = $sdkRoot
$env:ANDROID_SDK_ROOT = $sdkRoot
$env:PATH = "$jdkDir\bin;$env:PATH"

$projDir = $PSScriptRoot
$distDir = "$projDir\dist"
New-Item -ItemType Directory -Force -Path $distDir | Out-Null

Write-Output "=== Building CineJoy TV v3.4 ==="
Push-Location $projDir
& $gradleBin assembleRelease --no-daemon
$code = $LASTEXITCODE
Pop-Location
if ($code -ne 0) { exit $code }

$builtApk = "$projDir\build\outputs\apk\release\CineJoyTV-release.apk"
if (-not (Test-Path $builtApk)) {
  $builtApk = (Get-ChildItem "$projDir\build\outputs\apk\release\*.apk" | Select-Object -First 1).FullName
}
$finalApk = "$distDir\CineJoy-TV-v3.4.apk"
Copy-Item -Force $builtApk $finalApk

Write-Output "=== Verifying APK Signature ==="
& $apksigner verify --print-certs $finalApk
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$sha256 = (Get-FileHash -Algorithm SHA256 $finalApk).Hash.ToLower()
$meta = [ordered]@{
  versionCode = 14
  versionName = "3.4"
  apkUrl = "https://github.com/marvenando/Flix_tv/releases/download/v3.4/CineJoy-TV-v3.4.apk"
  sha256 = $sha256
  changelog = "Configured GitHub Releases auto-updater (marvenando/Flix_tv)"
}
$meta | ConvertTo-Json -Depth 3 | Set-Content -Encoding UTF8 "$distDir\version.json"
Write-Output "Generated template: $distDir\version.json (sha256=$sha256)"

$sizeMB = [math]::Round((Get-Item $finalApk).Length / 1MB, 2)
Write-Output "SUCCESS! Built: $finalApk ($sizeMB MB)"
