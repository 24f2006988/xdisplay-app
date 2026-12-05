<#
.SYNOPSIS
    Builds a complete XDisplay release into dist\: the Android APK, the Windows installer and
    SHA256SUMS.txt.
.DESCRIPTION
    Runs the tests, builds the Android native library for every supported CPU (arm64-v8a,
    armeabi-v7a, x86_64), the APK, the Windows host, and the Inno Setup installer.

    Needs: Rust (with the Android targets and cargo-ndk), the Android SDK + NDK, JDK 17 and
    Inno Setup 6. The APK is signed when a keystore is configured (see client/app/build.gradle.kts:
    XDISPLAY_KEYSTORE_PROPERTIES or client/keystore.properties); otherwise it is left unsigned.
    The Google Play bundle (.aab) is built alongside the APK.

    Windows Authenticode signing is optional: set XDISPLAY_SIGN_ARGS to the arguments for
    `signtool sign` (everything except the file name), for example
      /fd SHA256 /tr http://timestamp.digicert.com /td SHA256 /sha1 <certificate thumbprint>
    or the /dlib + /dmdf arguments of Azure Trusted Signing. The host executable is then signed
    before it is packaged and the installer after it is built. Without it both stay unsigned
    (Windows SmartScreen shows "Unknown publisher").
.PARAMETER SkipTests
    Skip the unit tests.
#>
[CmdletBinding()]
param([switch]$SkipTests)

$ErrorActionPreference = "Stop"
$root = (Resolve-Path "$PSScriptRoot\..").Path
$dist = Join-Path $root "dist"

function Step($text) { Write-Host ""; Write-Host "==> $text" -ForegroundColor Cyan }
function Run($exe, [string[]]$arguments, $dir = $root) {
    Push-Location $dir
    try {
        & $exe @arguments
        if ($LASTEXITCODE -ne 0) { throw "$exe $($arguments -join ' ') failed with exit code $LASTEXITCODE" }
    } finally { Pop-Location }
}

$version = (Select-String -Path (Join-Path $root "host\Cargo.toml") -Pattern '^version\s*=\s*"([^"]+)"').Matches[0].Groups[1].Value
Write-Host "XDisplay $version" -ForegroundColor Yellow

# Toolchain discovery
$sdk = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA "Android\Sdk")) |
    Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $sdk) { throw "Android SDK not found (set ANDROID_HOME)." }
if (-not $env:ANDROID_NDK_HOME) {
    $ndk = Get-ChildItem (Join-Path $sdk "ndk") -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
    if (-not $ndk) { throw "Android NDK not found (install it with the SDK manager or set ANDROID_NDK_HOME)." }
    $env:ANDROID_NDK_HOME = $ndk.FullName
}
$iscc = @("$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe", "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe", "$env:ProgramFiles\Inno Setup 6\ISCC.exe") |
    Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $iscc) { throw "Inno Setup 6 not found (winget install JRSoftware.InnoSetup)." }

New-Item -ItemType Directory -Force $dist | Out-Null

$signArgs = $env:XDISPLAY_SIGN_ARGS
$signtool = $null
if ($signArgs) {
    $signtool = Get-ChildItem "${env:ProgramFiles(x86)}\Windows Kits\10\bin\*\x64\signtool.exe" -ErrorAction SilentlyContinue |
        Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
    if (-not $signtool) { throw "XDISPLAY_SIGN_ARGS is set but signtool.exe was not found (install the Windows SDK)." }
} else {
    Write-Warning "XDISPLAY_SIGN_ARGS is not set: the Windows host and installer will be unsigned."
}
function Sign-File($path) {
    if (-not $signtool) { return }
    $argList = @("sign") + ($signArgs -split '\s+' | Where-Object { $_ }) + @($path)
    & $signtool @argList
    if ($LASTEXITCODE -ne 0) { throw "signtool failed for $path (exit code $LASTEXITCODE)" }
    & $signtool verify /pa $path | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "signature verification failed for $path" }
}

if (-not $SkipTests) {
    Step "Tests"
    Run cargo @("test", "--release", "--workspace")
    Run cargo @("test", "--release") (Join-Path $root "client\native")
}

Step "Android native library (arm64-v8a, armeabi-v7a, x86_64)"
Run cargo @("ndk", "-t", "arm64-v8a", "-t", "armeabi-v7a", "-t", "x86_64", "-P", "26", "-o", "..\app\src\main\jniLibs", "build", "--release") (Join-Path $root "client\native")

Step "Android APK"
Run (Join-Path $root "client\gradlew.bat") @("assembleRelease", "--console=plain") (Join-Path $root "client")
$apkDir = Join-Path $root "client\app\build\outputs\apk\release"
$apk = @("app-release.apk", "app-release-unsigned.apk") | ForEach-Object { Join-Path $apkDir $_ } | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $apk) { throw "No APK produced in $apkDir" }
if ($apk -like "*unsigned*") { Write-Warning "The APK is unsigned (no keystore configured); Android will not install it as is." }
Copy-Item $apk (Join-Path $dist "XDisplay-$version.apk") -Force

Step "Google Play bundle"
Run (Join-Path $root "client\gradlew.bat") @("bundleRelease", "--console=plain") (Join-Path $root "client")
$aab = Join-Path $root "client\app\build\outputs\bundle\release\app-release.aab"
if (-not (Test-Path $aab)) { throw "No app bundle produced at $aab" }
Copy-Item $aab (Join-Path $dist "XDisplay-$version.aab") -Force

Step "Windows host"
$defaultHostExe = Join-Path $root "target\release\xdisplay-host.exe"
$hostLocked = $false
if (Test-Path $defaultHostExe) {
    try {
        $fs = [System.IO.File]::Open($defaultHostExe, 'Open', 'ReadWrite', 'None')
        $fs.Close()
    } catch {
        $hostLocked = $true
    }
}
if ($hostLocked) {
    Write-Warning "target\release\xdisplay-host.exe is currently running; building into target\release-stage so your live display is not interrupted."
    $stageDir = Join-Path $root "target\release-stage"
    Run cargo @("build", "--release", "-p", "xdisplay-host", "--target-dir", $stageDir)
    $hostExeForInstaller = Join-Path $stageDir "release\xdisplay-host.exe"
} else {
    Run cargo @("build", "--release", "-p", "xdisplay-host")
    $hostExeForInstaller = $defaultHostExe
}

Sign-File $hostExeForInstaller

Step "Windows installer"
Run $iscc @("/Q", "/DMyAppVersion=$version", "/DHostExe=$hostExeForInstaller", (Join-Path $root "installer\xdisplay_setup.iss"))
Sign-File (Join-Path $dist "XDisplay-Setup-$version.exe")

Step "Checksums"
$files = @("XDisplay-$version.apk", "XDisplay-$version.aab", "XDisplay-Setup-$version.exe")
$lines = foreach ($f in $files) {
    $hash = (Get-FileHash (Join-Path $dist $f) -Algorithm SHA256).Hash.ToLower()
    "$hash  $f"
}
# LF line endings, so `sha256sum -c SHA256SUMS.txt` works on Linux and macOS too.
[System.IO.File]::WriteAllText((Join-Path $dist "SHA256SUMS.txt"), (($lines -join "`n") + "`n"))
$lines | ForEach-Object { Write-Host "  $_" }

Write-Host ""
Write-Host "Done. Release files are in $dist" -ForegroundColor Green
