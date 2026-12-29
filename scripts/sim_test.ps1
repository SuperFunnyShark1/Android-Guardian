param(
    [string]$PackageName = "com.androidguardian",
    [string]$AvdName = "Galaxy_S25_FE_API36",
    [int]$BootTimeoutSecs = 180
)

$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $ScriptDir
$SdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$Adb = Join-Path $SdkRoot "platform-tools\adb.exe"
$Emulator = Join-Path $SdkRoot "emulator\emulator.exe"
$ApkPath = Join-Path $RepoRoot "android\app\build\outputs\apk\debug\app-debug.apk"

if (-not (Test-Path $Adb)) {
    Write-Warning "adb.exe not found at $Adb. Install Android SDK platform-tools first."
    exit 2
}

# 1. Check / launch emulator detached
$devices = & $Adb devices 2>&1
if ($devices -notmatch "emulator-\d+\s+device") {
    if (-not (Test-Path $Emulator)) {
        Write-Warning "emulator.exe not found at $Emulator."
        exit 2
    }
    Write-Host "Launching AVD '$AvdName' detached..."
    Start-Process -FilePath $Emulator -ArgumentList "-avd", $AvdName, "-no-boot-anim", "-gpu", "auto"
    $deadline = (Get-Date).AddSeconds($BootTimeoutSecs)
    do {
        Start-Sleep -Seconds 3
        $booted = (& $Adb shell getprop sys.boot_completed 2>&1).Trim()
    } while ($booted -ne "1" -and (Get-Date) -lt $deadline)
    if ($booted -ne "1") {
        Write-Error "Emulator did not finish booting within $BootTimeoutSecs s."
        exit 1
    }
    & $Adb shell input keyevent 82 | Out-Null
}

# 2. Record page size & reset batterystats
$pageSize = (& $Adb shell getconf PAGE_SIZE 2>&1).Trim()
Write-Host "PAGE_SIZE=$pageSize"
& $Adb shell dumpsys batterystats --reset | Out-Null

# 3. Install & launch debug APK
if (-not (Test-Path $ApkPath)) {
    Write-Warning "Debug APK not found at $ApkPath. Run Gradle assembleDebug first."
    exit 2
}
$apkBytes = (Get-Item $ApkPath).Length
Write-Host ("APK_SIZE={0:N2} MB ({1} bytes)" -f ($apkBytes / 1MB), $apkBytes)

& $Adb install -r -t $ApkPath
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& $Adb logcat -c | Out-Null
& $Adb shell am start -n "$PackageName/.MainActivity"
Start-Sleep -Seconds 5

# 4. Check for FATAL/ANR
$crashes = & $Adb logcat -d -s AndroidRuntime:E ActivityManager:E 2>&1 | Select-String "FATAL EXCEPTION|ANR in $PackageName"
if ($crashes) {
    Write-Warning "Crash/ANR detected:"
    $crashes | ForEach-Object { Write-Host $_ }
} else {
    Write-Host "Logcat check: ZERO FATAL/ANR for $PackageName"
}

# 5. Sample idle PSS memory & wake locks
Write-Host "=== meminfo PSS ==="
& $Adb shell dumpsys meminfo $PackageName 2>&1 | Select-String "TOTAL PSS|TOTAL:" | ForEach-Object { Write-Host "  $($_.Line.Trim())" }

Write-Host "=== batterystats wake locks ==="
& $Adb shell dumpsys batterystats $PackageName 2>&1 | Select-String "Wake lock" | Select-Object -First 10 | ForEach-Object { Write-Host "  $($_.Line.Trim())" }

# 6. APK bloat audit (confirm zero Opus-MT / Steam / Moonshine assets)
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($ApkPath)
try {
    $bad = $zip.Entries | Where-Object { $_.FullName -match "opus|steam|moonshine|silero|lingua|translation/" }
    if ($bad) {
        Write-Warning "Unexpected bloated entries found in APK:"
        $bad | ForEach-Object { Write-Host "  $($_.FullName)" }
    } else {
        Write-Host "Bloat audit: PASS (no Opus-MT, Steam, Moonshine, Silero, or lingua assets)."
    }
} finally {
    $zip.Dispose()
}

# 7. Check 16 KB ELF alignment in packaged jniLibs if llvm-readelf exists
$readelf = Get-ChildItem -Path $SdkRoot -Recurse -Filter "llvm-readelf.exe" -ErrorAction SilentlyContinue | Select-Object -First 1
if ($readelf) {
    $jniLibs = Join-Path $RepoRoot "android\app\src\main\jniLibs"
    foreach ($abi in @("arm64-v8a", "x86_64")) {
        $so = Join-Path $jniLibs "$abi\libguardian_bridge.so"
        if (Test-Path $so) {
            Write-Host "=== ELF LOAD alignment ($abi) ==="
            & $readelf.FullName -lW $so | Select-String "LOAD" | ForEach-Object { Write-Host "  $($_.Line.Trim())" }
        }
    }
}
Write-Host "Simulation audit complete."
