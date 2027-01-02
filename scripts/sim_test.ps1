param(
    [string]$PackageName = "com.androidguardian",
    [string]$AvdName = "Galaxy_S25_FE_PlayStore",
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
if (-not ($devices -match "emulator-\d+\s+device")) {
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
Write-Host "=== active power wake locks ==="
& $Adb shell dumpsys power 2>&1 | Select-String "Wake Locks:" | Select-Object -First 5 | ForEach-Object { Write-Host "  $($_.Line.Trim())" }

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

# 7. Check 16 KB ELF alignment in packaged APK native libs if llvm-readelf exists
$readelf = Get-ChildItem -Path $SdkRoot -Recurse -Filter "llvm-readelf.exe" -ErrorAction SilentlyContinue | Select-Object -First 1
if ($readelf) {
    $tmpSoDir = Join-Path $env:TEMP ("ag_so_check_" + [guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Force -Path $tmpSoDir | Out-Null
    $apkZip = [System.IO.Compression.ZipFile]::OpenRead($ApkPath)
    $arm64AlignFail = $false
    try {
        $targetLibs = @("libguardian_bridge.so", "libonnxruntime.so", "libonnxruntime4j_jni.so")
        foreach ($abi in @("arm64-v8a", "x86_64")) {
            foreach ($libName in $targetLibs) {
                $entryPath = "lib/$abi/$libName"
                $entry = $apkZip.GetEntry($entryPath)
                if ($null -eq $entry) {
                    Write-Warning "Missing $entryPath in APK"
                    if ($abi -eq "arm64-v8a") { $arm64AlignFail = $true }
                    continue
                }
                $destSo = Join-Path $tmpSoDir "$abi-$libName"
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $destSo, $true)
                $loads = & $readelf.FullName -lW $destSo | Select-String "LOAD"
                $aligns = @($loads | ForEach-Object { ($_.Line.Trim() -split "\s+")[-1] } | Select-Object -Unique)
                Write-Host "=== ELF LOAD alignment ($abi/$libName): $($aligns -join ', ') ==="
                if ($abi -eq "arm64-v8a") {
                    foreach ($a in $aligns) {
                        if ($a -notmatch "^0x(4000|10000|20000)$") {
                            Write-Warning "16 KB alignment failure on ${entryPath}: Align=$a"
                            $arm64AlignFail = $true
                        }
                    }
                }
            }
        }
    } finally {
        $apkZip.Dispose()
        Remove-Item -Recurse -Force $tmpSoDir -ErrorAction SilentlyContinue
    }
    if ($arm64AlignFail) {
        Write-Error "One or more arm64-v8a native libraries failed 16 KB ELF alignment."
        exit 1
    }
}
Write-Host "Simulation audit complete."
