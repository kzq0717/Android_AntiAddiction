<#
.SYNOPSIS
    TV Guardian Android TV Windows 一键源码编译脚本 (PowerShell 5.1+ / PowerShell 7+)

.EXAMPLE
    .\scripts\build-android.ps1
    .\scripts\build-android.ps1 -BuildType All -BuildAab
    .\scripts\build-android.ps1 -BuildType Debug -SkipTests
#>

[CmdletBinding()]
param(
    [ValidateSet("Debug", "Release", "All")]
    [string]$BuildType = "Release",
    [switch]$BuildAab,
    [switch]$SkipTests,
    [switch]$SkipContent
)

$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Resolve-Path (Join-Path $ScriptDir "..")
Set-Location $RepoRoot

function Write-Step([string]$Message) {
    Write-Host ""
    Write-Host "==> $Message" -ForegroundColor Cyan
}

function Require-Command([string]$Name) {
    if (-not (Get-Command $Name -ErrorAction SilentlyContinue)) {
        throw "Required command '$Name' not found on PATH."
    }
}

Write-Step "1. Checking build prerequisites"
Require-Command "python"
Require-Command "java"

$GradleCmd = $null
if (Test-Path (Join-Path $RepoRoot "gradlew.bat")) {
    $GradleCmd = Join-Path $RepoRoot "gradlew.bat"
} elseif (Get-Command "gradle" -ErrorAction SilentlyContinue) {
    $GradleCmd = "gradle"
} else {
    throw "Neither gradlew.bat nor 'gradle' found. Please install Gradle 8.11.1 (see docs/BUILD_GUIDE.md)."
}

if (-not $env:ANDROID_HOME -and -not $env:ANDROID_SDK_ROOT -and -not (Test-Path (Join-Path $RepoRoot "local.properties"))) {
    throw "ANDROID_HOME / ANDROID_SDK_ROOT is not set and local.properties is missing."
}

if (-not $SkipContent) {
    Write-Step "2. Building & verifying offline SQLite content.db"
    python content-pipeline/build_content.py
    if ($LASTEXITCODE -ne 0) { throw "build_content.py failed" }
}
python content-pipeline/verify_content.py
if ($LASTEXITCODE -ne 0) { throw "verify_content.py failed" }

Write-Step "3. Verifying Android TV Manifest & Policy rules"
python scripts/verify_tv_manifest.py app/src/main/AndroidManifest.xml
if ($LASTEXITCODE -ne 0) { throw "verify_tv_manifest.py failed" }

if (-not $SkipTests) {
    Write-Step "4. Running Kotlin unit tests & Android Lint"
    & $GradleCmd testDebugUnitTest lintDebug --stacktrace
    if ($LASTEXITCODE -ne 0) { throw "Gradle unit test / lint failed" }
}

if (($BuildType -eq "Release" -or $BuildType -eq "All") -and -not $env:TVGUARDIAN_KEYSTORE_PATH) {
    if ($env:TVGUARDIAN_USE_DEBUG_SIGNING_FOR_RELEASE -ne "true") {
        Write-Warning "TVGUARDIAN_KEYSTORE_PATH not set. Generating unsigned Release APK (set `$env:TVGUARDIAN_USE_DEBUG_SIGNING_FOR_RELEASE='true' for local TV install)."
    }
}

$Tasks = @()
if ($BuildType -eq "Debug" -or $BuildType -eq "All") {
    $Tasks += "assembleDebug"
}
if ($BuildType -eq "Release" -or $BuildType -eq "All") {
    $Tasks += "assembleRelease"
    if ($BuildAab) {
        $Tasks += "bundleRelease"
    }
}

Write-Step ("5. Running Gradle tasks: " + ($Tasks -join " "))
& $GradleCmd @Tasks --stacktrace
if ($LASTEXITCODE -ne 0) { throw "Gradle build failed" }

$DistDir = Join-Path $RepoRoot "dist"
New-Item -ItemType Directory -Force -Path $DistDir | Out-Null

Write-Step "6. Collecting artifacts & generating SHA-256 checksums"
if (($BuildType -eq "Debug" -or $BuildType -eq "All") -and (Test-Path "app/build/outputs/apk/debug/app-debug.apk")) {
    Copy-Item "app/build/outputs/apk/debug/app-debug.apk" (Join-Path $DistDir "tvguardian-android-tv-debug.apk") -Force
}

if ($BuildType -eq "Release" -or $BuildType -eq "All") {
    if (Test-Path "app/build/outputs/apk/release/app-release.apk") {
        Copy-Item "app/build/outputs/apk/release/app-release.apk" (Join-Path $DistDir "tvguardian-android-tv-release.apk") -Force
    } elseif (Test-Path "app/build/outputs/apk/release/app-release-unsigned.apk") {
        Copy-Item "app/build/outputs/apk/release/app-release-unsigned.apk" (Join-Path $DistDir "tvguardian-android-tv-release-unsigned.apk") -Force
    } else {
        throw "Release APK not found under app/build/outputs/apk/release/"
    }

    if ($BuildAab -and (Test-Path "app/build/outputs/bundle/release/app-release.aab")) {
        Copy-Item "app/build/outputs/bundle/release/app-release.aab" (Join-Path $DistDir "tvguardian-android-tv-release.aab") -Force
    }
}

$HashLines = @()
Get-ChildItem -Path $DistDir -File | Where-Object { $_.Extension -in ".apk", ".aab" } | ForEach-Object {
    $h = (Get-FileHash -Algorithm SHA256 -Path $_.FullName).Hash.ToLower()
    $HashLines += "$h  $($_.Name)"
}
$HashFile = Join-Path $DistDir "SHA256SUMS.txt"
$HashLines | Set-Content -Path $HashFile -Encoding UTF8

Write-Step "Build complete! Outputs in $DistDir"
Get-ChildItem -Path $DistDir | Format-Table Name, Length, LastWriteTime
Get-Content -Path $HashFile
