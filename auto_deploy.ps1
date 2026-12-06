<#
.SYNOPSIS
    Builds FLAC Sentinel Pro and auto-deploys over USB or Wireless ADB to connected Android devices.
#>
[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [switch]$Release,
    [switch]$RequireDevice,
    [string]$DeviceSerial = ""
)

$ErrorActionPreference = 'Stop'
$ProjectRoot = $PSScriptRoot
$PackageName = "com.flacsentinel.pro"
$MainActivity = "$PackageName/.MainActivity"

function Resolve-AdbPath {
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }

    $localProps = Join-Path $ProjectRoot "local.properties"
    if (Test-Path $localProps) {
        $sdkLine = Get-Content $localProps | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
        if ($sdkLine) {
            $rawDir = ($sdkLine -replace '^sdk\.dir=', '').Replace('\:', ':').Replace('\\', '\')
            $candidate = Join-Path $rawDir "platform-tools\adb.exe"
            if (Test-Path $candidate) { return $candidate }
        }
    }

    foreach ($envVar in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, "$env:LOCALAPPDATA\Android\Sdk")) {
        if (-not [string]::IsNullOrWhiteSpace($envVar)) {
            $candidate = Join-Path $envVar "platform-tools\adb.exe"
            if (Test-Path $candidate) { return $candidate }
        }
    }

    throw "Could not locate adb.exe. Ensure Android SDK platform-tools is installed or adb is in PATH."
}

Push-Location $ProjectRoot
try {
    $gradleWrapper = Join-Path $ProjectRoot "gradlew.bat"
    if (-not (Test-Path $gradleWrapper)) {
        throw "gradlew.bat not found at $gradleWrapper"
    }

    if (-not $SkipBuild) {
        $task = if ($Release) { ":app:assembleRelease" } else { ":app:assembleDebug" }
        Write-Host "[auto_deploy] Building $task..." -ForegroundColor Cyan
        & $gradleWrapper $task --no-daemon --console=plain
        if ($LASTEXITCODE -ne 0) {
            throw "Gradle build failed with exit code $LASTEXITCODE"
        }
    }

    $apkPath = if ($Release) {
        Get-ChildItem -Path (Join-Path $ProjectRoot "app\build\outputs\apk\release\*.apk") |
            Where-Object { $_.Name -notlike '*unsigned*' } |
            Select-Object -First 1 -ExpandProperty FullName
    } else {
        Join-Path $ProjectRoot "app\build\outputs\apk\debug\app-debug.apk"
    }

    if (-not $apkPath -or -not (Test-Path $apkPath)) {
        throw "APK not found at expected output path: $apkPath"
    }
    Write-Host "[auto_deploy] Ready APK: $apkPath" -ForegroundColor Green

    $adb = Resolve-AdbPath
    & $adb start-server | Out-Null

    $rawDevices = & $adb devices -l
    $connectedSerials = @()
    foreach ($line in $rawDevices) {
        if ($line -match '^([^\s]+)\s+device(\s|$)') {
            $connectedSerials += $Matches[1]
        }
    }

    if (-not [string]::IsNullOrWhiteSpace($DeviceSerial)) {
        if ($DeviceSerial -notin $connectedSerials) {
            throw "Requested device '$DeviceSerial' is not in active ADB 'device' state. Active devices: $($connectedSerials -join ', ')"
        }
        $targets = @($DeviceSerial)
    } else {
        $targets = $connectedSerials
    }

    if ($targets.Count -eq 0) {
        $msg = "[auto_deploy] No active USB or Wireless ADB Android device connected. Plug in your phone or run 'adb connect <ip:port>' and re-run .\auto_deploy.ps1."
        if ($RequireDevice) {
            throw $msg
        }
        Write-Warning $msg
        return
    }

    foreach ($serial in $targets) {
        Write-Host "[auto_deploy] Installing onto device '$serial'..." -ForegroundColor Cyan
        & $adb -s $serial install -r -d $apkPath
        if ($LASTEXITCODE -ne 0) {
            throw "adb install failed on device '$serial' with exit code $LASTEXITCODE"
        }

        & $adb -s $serial shell pm grant $PackageName android.permission.POST_NOTIFICATIONS 2>$null | Out-Null

        Write-Host "[auto_deploy] Launching $MainActivity on '$serial'..." -ForegroundColor Cyan
        & $adb -s $serial shell am start -W -n $MainActivity
        if ($LASTEXITCODE -ne 0) {
            throw "adb am start failed on device '$serial' with exit code $LASTEXITCODE"
        }
        Write-Host "[auto_deploy] Deployed and launched cleanly on '$serial'." -ForegroundColor Green
    }
}
finally {
    Pop-Location
}
