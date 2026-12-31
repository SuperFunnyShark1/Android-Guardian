param(
    [switch]$ForceBuild,
    [switch]$NoLaunch,
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $ScriptDir
$AndroidDir = Join-Path $RepoRoot "android"
$ApkPath = Join-Path $AndroidDir "app\build\outputs\apk\debug\app-debug.apk"
$PackageName = "com.androidguardian"
$MainActivity = "$PackageName/.MainActivity"

Write-Host "==============================================" -ForegroundColor Cyan
Write-Host "  Android Guardian - Build & Install to Phone " -ForegroundColor Cyan
Write-Host "==============================================" -ForegroundColor Cyan
Write-Host ""

# 1. Locate adb.exe
$SdkRoot = if ($env:ANDROID_HOME) {
    $env:ANDROID_HOME
} elseif ($env:ANDROID_SDK_ROOT) {
    $env:ANDROID_SDK_ROOT
} else {
    Join-Path $env:LOCALAPPDATA "Android\Sdk"
}

$Adb = Join-Path $SdkRoot "platform-tools\adb.exe"
if (-not (Test-Path $Adb)) {
    $adbCmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($adbCmd) {
        $Adb = $adbCmd.Source
    } else {
        Write-Host "ERROR: adb.exe not found at '$Adb' or on PATH." -ForegroundColor Red
        Write-Host "Install Android SDK Platform-Tools in Android Studio first." -ForegroundColor Yellow
        exit 2
    }
}

# 2. Ensure JAVA_HOME is set for Gradle
if ([string]::IsNullOrWhiteSpace($env:JAVA_HOME) -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
    $jbrCandidates = @(
        "C:\Program Files\Android\Android Studio\jbr",
        "C:\Program Files\Android\Android Studio\jre"
    )
    foreach ($candidate in $jbrCandidates) {
        if (Test-Path (Join-Path $candidate "bin\java.exe")) {
            $env:JAVA_HOME = $candidate
            break
        }
    }
}

if ([string]::IsNullOrWhiteSpace($env:JAVA_HOME) -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
    Write-Host "ERROR: Could not find Java (JAVA_HOME / Android Studio JBR)." -ForegroundColor Red
    exit 2
}

# 3. Detect connected physical Android phone (explicitly ignoring emulators)
Write-Host "[1/3] Looking for your physical phone over USB..." -ForegroundColor White
$rawDevices = & $Adb devices -l 2>&1
$physicalReady = @()
$physicalUnauthorized = @()
$physicalOffline = @()

foreach ($line in $rawDevices) {
    $trimmed = $line.ToString().Trim()
    if ([string]::IsNullOrWhiteSpace($trimmed) -or
        $trimmed -like "List of devices*" -or
        $trimmed -like "*daemon*") {
        continue
    }

    $parts = $trimmed -split "\s+"
    if ($parts.Count -lt 2) { continue }

    $serial = $parts[0]
    $state = $parts[1]

    # Ignore Android Studio emulators
    if ($serial -like "emulator-*") { continue }

    $model = ""
    if ($trimmed -match "model:(\S+)") {
        $model = $Matches[1]
    }
    $entry = [PSCustomObject]@{
        Serial = $serial
        State  = $state
        Model  = if ($model) { $model } else { "Android Phone" }
    }

    switch ($state) {
        "device"       { $physicalReady += $entry }
        "unauthorized" { $physicalUnauthorized += $entry }
        "offline"      { $physicalOffline += $entry }
    }
}

if ($physicalReady.Count -eq 0) {
    if ($physicalUnauthorized.Count -gt 0) {
        $u = $physicalUnauthorized[0]
        Write-Host "Phone detected ($($u.Serial)), but USB Debugging is UNAUTHORIZED." -ForegroundColor Yellow
        Write-Host "Unlock your phone and tap 'Allow' on the 'Allow USB debugging?' prompt, then run this again." -ForegroundColor Yellow
        exit 1
    }
    if ($physicalOffline.Count -gt 0) {
        $o = $physicalOffline[0]
        Write-Host "Phone detected ($($o.Serial)), but it is OFFLINE." -ForegroundColor Yellow
        Write-Host "Unplug and reconnect the USB cable, then run this again." -ForegroundColor Yellow
        exit 1
    }
    Write-Host "No physical Android phone detected over USB." -ForegroundColor Red
    Write-Host "Make sure your phone is plugged in via USB and USB Debugging is enabled in Developer Options." -ForegroundColor Yellow
    exit 1
}

$target = $physicalReady[0]
if ($physicalReady.Count -gt 1) {
    Write-Host "Multiple physical devices found; selecting the first one:" -ForegroundColor Yellow
    foreach ($d in $physicalReady) {
        Write-Host "  - $($d.Model) ($($d.Serial))"
    }
}
Write-Host "      Found: $($target.Model) (Serial: $($target.Serial))" -ForegroundColor Green

# 4. Check if APK needs compilation
$arm64RustLib = Join-Path $AndroidDir "app\src\main\jniLibs\arm64-v8a\libguardian_bridge.so"
if (-not (Test-Path $arm64RustLib)) {
    Write-Host "WARNING: Native Rust library missing ($arm64RustLib)." -ForegroundColor Yellow
    Write-Host "Run scripts\build_rust_android.ps1 first if the build fails." -ForegroundColor Yellow
}

$needsBuild = $true
if (-not $ForceBuild -and (Test-Path $ApkPath)) {
    $apkTimeUtc = (Get-Item $ApkPath).LastWriteTimeUtc
    $watchPaths = @(
        (Join-Path $AndroidDir "app\src"),
        (Join-Path $AndroidDir "app\build.gradle.kts"),
        (Join-Path $AndroidDir "build.gradle.kts"),
        (Join-Path $AndroidDir "settings.gradle.kts"),
        (Join-Path $AndroidDir "gradle\libs.versions.toml")
    )
    $newerFile = $null
    foreach ($wp in $watchPaths) {
        if (-not (Test-Path $wp)) { continue }
        $item = Get-Item $wp
        if ($item.PSIsContainer) {
            $newerFile = Get-ChildItem -Path $wp -Recurse -File |
                Where-Object { $_.LastWriteTimeUtc -gt $apkTimeUtc } |
                Select-Object -First 1
        } elseif ($item.LastWriteTimeUtc -gt $apkTimeUtc) {
            $newerFile = $item
        }
        if ($null -ne $newerFile) { break }
    }
    if ($null -eq $newerFile) {
        $needsBuild = $false
    } else {
        Write-Host "      Detected newer file: $($newerFile.Name)" -ForegroundColor DarkGray
    }
}

if ($needsBuild) {
    Write-Host "[2/3] Compiling latest Android Guardian APK..." -ForegroundColor White
    if ($DryRun) {
        Write-Host "      [DryRun] Would run: .\gradlew.bat assembleDebug" -ForegroundColor Cyan
    } else {
        Push-Location $AndroidDir
        try {
            & .\gradlew.bat assembleDebug
            if ($LASTEXITCODE -ne 0) {
                Write-Host "ERROR: Gradle build failed (exit code $LASTEXITCODE)." -ForegroundColor Red
                exit $LASTEXITCODE
            }
        } finally {
            Pop-Location
        }
    }
} else {
    Write-Host "[2/3] Latest APK is already compiled (up-to-date) — skipping build." -ForegroundColor Green
}

if (-not (Test-Path $ApkPath)) {
    Write-Host "ERROR: APK not found at $ApkPath." -ForegroundColor Red
    exit 1
}

$apkSizeMb = "{0:N2}" -f ((Get-Item $ApkPath).Length / 1MB)
Write-Host "      APK ready: app-debug.apk ($apkSizeMb MB)" -ForegroundColor DarkGray

# 5. Install APK to physical phone & launch
Write-Host "[3/3] Installing to $($target.Model) ($($target.Serial))..." -ForegroundColor White
if ($DryRun) {
    Write-Host "      [DryRun] Would run: adb -s $($target.Serial) install -r -t `"$ApkPath`"" -ForegroundColor Cyan
    if (-not $NoLaunch) {
        Write-Host "      [DryRun] Would launch: $MainActivity" -ForegroundColor Cyan
    }
    Write-Host ""
    Write-Host "DryRun completed cleanly." -ForegroundColor Green
    exit 0
}

& $Adb -s $target.Serial install -r -t $ApkPath
if ($LASTEXITCODE -ne 0) {
    Write-Host ""
    Write-Host "ERROR: Installation failed (exit code $LASTEXITCODE)." -ForegroundColor Red
    Write-Host "If your phone already has a differently signed build installed, uninstall it first and run this again." -ForegroundColor Yellow
    exit $LASTEXITCODE
}

if (-not $NoLaunch) {
    Write-Host "      Launching Android Guardian on $($target.Model)..." -ForegroundColor White
    & $Adb -s $target.Serial shell am start -n $MainActivity | Out-Null
}

Write-Host ""
Write-Host "SUCCESS! Android Guardian ($apkSizeMb MB) installed on $($target.Model)." -ForegroundColor Green
exit 0
