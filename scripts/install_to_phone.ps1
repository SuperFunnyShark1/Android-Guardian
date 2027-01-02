param(
    [ValidateSet("", "user", "dev", "release", "debug")]
    [string]$Variant = "",
    [switch]$ForceBuild,
    [switch]$SkipAutoSetup,
    [switch]$SkipRestoreAssets,
    [switch]$NoLaunch,
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $ScriptDir
$AndroidDir = Join-Path $RepoRoot "android"
$PackageName = "com.androidguardian"
$MainActivity = "$PackageName/.MainActivity"
$AccessibilityComponent = "$PackageName/$PackageName.service.GuardianAccessibilityService"
$NotificationListenerComponent = "$PackageName/$PackageName.service.GuardianNotificationListenerService"
$CleanBrowsingHost = "adult-filter-dns.cleanbrowsing.org"

Write-Host "==============================================" -ForegroundColor Cyan
Write-Host "  Android Guardian - Build & Install to Phone " -ForegroundColor Cyan
Write-Host "==============================================" -ForegroundColor Cyan
Write-Host ""

# 0. Select Real User (Release) vs Developer (Debug) build
$resolvedMode = switch ($Variant.ToLower()) {
    "user"    { "release" }
    "release" { "release" }
    "dev"     { "debug" }
    "debug"   { "debug" }
    default   { "" }
}

while ([string]::IsNullOrWhiteSpace($resolvedMode)) {
    Write-Host "Choose which version to build & install:" -ForegroundColor White
    Write-Host "  [1] Real User Version (Release — deployment app, NO developer buttons)" -ForegroundColor Green
    Write-Host "  [2] Developer Version (Debug   — includes DEV test / skip buttons)" -ForegroundColor Yellow
    Write-Host ""
    $pick = (Read-Host "Enter choice [1 or 2]").Trim()
    switch ($pick) {
        "1" { $resolvedMode = "release" }
        "2" { $resolvedMode = "debug" }
        default { Write-Host "Please enter 1 or 2." -ForegroundColor Red; Write-Host "" }
    }
}

$IsRelease = ($resolvedMode -eq "release")
$VariantLabel = if ($IsRelease) { "Real User (Release)" } else { "Developer (Debug)" }
$GradleTask = if ($IsRelease) { "assembleRelease" } else { "assembleDebug" }
$ApkPath = if ($IsRelease) {
    Join-Path $AndroidDir "app\build\outputs\apk\release\app-release.apk"
} else {
    Join-Path $AndroidDir "app\build\outputs\apk\debug\app-debug.apk"
}

Write-Host ""
Write-Host "Selected: $VariantLabel" -ForegroundColor $(if ($IsRelease) { "Green" } else { "Yellow" })
Write-Host ""

# 1. Locate adb.exe
$SdkRoot = if ($env:ANDROID_HOME) {
    $env:ANDROID_HOME
} elseif ($env:ANDROID_SDK_ROOT) {
    $env:ANDROID_SDK_ROOT
} else {
    Join-Path $env:LOCALAPPDATA "Android\Sdk"
}
# Gradle needs this too: without local.properties it only finds the SDK through ANDROID_HOME
if (Test-Path -LiteralPath $SdkRoot) { $env:ANDROID_HOME = $SdkRoot }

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
        "C:\Program Files\Android\Android Studio\jre",
        "D:\Android\Android Studio\jbr"
    )
    # Android Studio records its real install folder here when it is not in the default location
    $studioPath = (Get-ItemProperty "HKLM:\SOFTWARE\Android Studio" -ErrorAction SilentlyContinue).Path
    if ($studioPath) { $jbrCandidates += (Join-Path $studioPath "jbr") }
    foreach ($candidate in $jbrCandidates) {
        if (Test-Path (Join-Path $candidate "bin\java.exe")) {
            $env:JAVA_HOME = $candidate
            break
        }
    }
}

if ([string]::IsNullOrWhiteSpace($env:JAVA_HOME) -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
    Write-Host "ERROR: Could not find JDK 17+ (JAVA_HOME / Android Studio JBR)." -ForegroundColor Red
    Write-Host "Install Android Studio (includes JBR) or: winget install --id Microsoft.OpenJDK.17 -e" -ForegroundColor Yellow
    exit 2
}

# 2b. Verify Android SDK / NDK 29.x presence & auto-restore missing gitignored assets
$ndkDir = Join-Path $SdkRoot "ndk"
$hasNdk29 = (Test-Path -LiteralPath $ndkDir) -and ($null -ne (Get-ChildItem -LiteralPath $ndkDir -Directory -Filter "29.*" -ErrorAction SilentlyContinue | Select-Object -First 1))
if (-not $hasNdk29) {
    Write-Host "WARNING: Android NDK 29.x not found under '$ndkDir'." -ForegroundColor Yellow
    Write-Host "Install it via Android Studio SDK Manager (SDK Tools -> NDK Side by side -> 29.x) or sdkmanager." -ForegroundColor Yellow
}

$RestoreAssetsScript = Join-Path $ScriptDir "restore_assets.ps1"
if (-not $SkipRestoreAssets -and (Test-Path -LiteralPath $RestoreAssetsScript)) {
    $assetsRoot = Join-Path $AndroidDir "app\src\main\assets"
    $missingAssets = @()
    foreach ($ra in @("models\thumbnail_cnn.onnx", "models\text_encoder.onnx", "mobileclip2\mobileclip2_s2_visual_int8_dynamic.onnx")) {
        if (-not (Test-Path -LiteralPath (Join-Path $assetsRoot $ra))) { $missingAssets += $ra }
    }
    $audioDirCheck = Join-Path $assetsRoot "audio"
    if (-not (Test-Path -LiteralPath $audioDirCheck) -or ((Get-ChildItem -LiteralPath $audioDirCheck -Filter "*.ogg" -File -ErrorAction SilentlyContinue | Measure-Object).Count -eq 0)) {
        $missingAssets += "audio\*.ogg"
    }
    if ($missingAssets.Count -gt 0) {
        if ($DryRun) {
            Write-Host "[DryRun] Missing $($missingAssets.Count) gitignored asset item(s) — would invoke scripts\restore_assets.ps1" -ForegroundColor Cyan
        } else {
            Write-Host "Missing $($missingAssets.Count) gitignored asset item(s); running scripts\restore_assets.ps1 ..." -ForegroundColor White
            & $RestoreAssetsScript
            if ($LASTEXITCODE -ne 0) {
                Write-Host "ERROR: Automatic asset restore failed (exit $LASTEXITCODE). Pass -SkipRestoreAssets to proceed without them." -ForegroundColor Red
                exit $LASTEXITCODE
            }
        }
    }
}

# 2c. Require the permanent signing keystore (never fall back to debug.keystore)
. (Join-Path $ScriptDir "keystore_common.ps1")
$KeystorePropsPath = Join-Path $AndroidDir "keystore.properties"
function Get-MissingSigningFiles {
    $storeFile = Get-KeystoreStoreFile -AndroidDir $AndroidDir
    return @(@($KeystorePropsPath, $storeFile) | Where-Object { -not (Test-Path -LiteralPath $_) })
}

$missingSigning = @(Get-MissingSigningFiles)
if ($missingSigning.Count -gt 0) {
    Write-Host "Permanent signing key is not set up. Missing: $($missingSigning -join ', ')" -ForegroundColor Yellow
    if ($SkipRestoreAssets) {
        Write-Host "ERROR: -SkipRestoreAssets was passed, so the key was not restored. Run scripts\restore_keystore.ps1 first." -ForegroundColor Red
        exit 1
    }
    if ($DryRun) {
        Write-Host "[DryRun] Would invoke scripts\restore_keystore.ps1" -ForegroundColor Cyan
    } else {
        & (Join-Path $ScriptDir "restore_keystore.ps1")
        $missingSigning = @(Get-MissingSigningFiles)
        if ($LASTEXITCODE -ne 0 -or $missingSigning.Count -gt 0) {
            Write-Host "ERROR: The signing key was not restored. Nothing was built or installed." -ForegroundColor Red
            exit 1
        }
    }
}

# 3. Detect connected physical Android phone (explicitly ignoring emulators)
Write-Host "[1/4] Looking for your physical phone over USB..." -ForegroundColor White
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
    $hasCargo = $null -ne (Get-Command cargo -ErrorAction SilentlyContinue)
    $hasCargoNdk = $null -ne (Get-Command cargo-ndk -ErrorAction SilentlyContinue)
    $hasRustup = $null -ne (Get-Command rustup -ErrorAction SilentlyContinue)
    if (-not $hasCargo -or -not $hasRustup) {
        Write-Host "  Install Rust:              winget install --id Rustlang.Rustup -e" -ForegroundColor Yellow
    } else {
        $installedTargets = (& rustup target list --installed 2>$null) -join " "
        if ($installedTargets -notmatch "aarch64-linux-android" -or $installedTargets -notmatch "x86_64-linux-android") {
            Write-Host "  Add Android Rust targets:  rustup target add aarch64-linux-android x86_64-linux-android" -ForegroundColor Yellow
        }
    }
    if (-not $hasCargoNdk) {
        Write-Host "  Install cargo-ndk:         cargo install cargo-ndk" -ForegroundColor Yellow
    }
    Write-Host "  Then build native libs:    powershell -ExecutionPolicy Bypass -File .\scripts\build_rust_android.ps1" -ForegroundColor Yellow
}

$needsBuild = $true
if (-not $ForceBuild -and (Test-Path $ApkPath)) {
    $apkTimeUtc = (Get-Item $ApkPath).LastWriteTimeUtc
    $watchPaths = @(
        (Join-Path $AndroidDir "app\src"),
        (Join-Path $AndroidDir "app\build.gradle.kts"),
        (Join-Path $AndroidDir "app\proguard-rules.pro"),
        (Join-Path $AndroidDir "build.gradle.kts"),
        (Join-Path $AndroidDir "settings.gradle.kts"),
        (Join-Path $AndroidDir "gradle\libs.versions.toml"),
        $KeystorePropsPath,
        (Get-KeystoreStoreFile -AndroidDir $AndroidDir),
        (Join-Path $AndroidDir "wear-contract\src")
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
    Write-Host "[2/4] Compiling $VariantLabel APK (.\gradlew.bat $GradleTask)..." -ForegroundColor White
    if ($DryRun) {
        Write-Host "      [DryRun] Would run: .\gradlew.bat $GradleTask" -ForegroundColor Cyan
    } else {
        Push-Location $AndroidDir
        try {
            & .\gradlew.bat $GradleTask
            if ($LASTEXITCODE -ne 0) {
                Write-Host "ERROR: Gradle build failed (exit code $LASTEXITCODE)." -ForegroundColor Red
                exit $LASTEXITCODE
            }
        } finally {
            Pop-Location
        }
    }
} else {
    Write-Host "[2/4] Latest $VariantLabel APK is already compiled (up-to-date) — skipping build." -ForegroundColor Green
}

if (-not $DryRun -and -not (Test-Path $ApkPath)) {
    Write-Host "ERROR: APK not found at $ApkPath." -ForegroundColor Red
    exit 1
}

$apkName = Split-Path -Leaf $ApkPath
$apkSizeMb = if (Test-Path $ApkPath) { "{0:N2}" -f ((Get-Item $ApkPath).Length / 1MB) } else { "?.??" }
Write-Host "      APK ready: $apkName ($apkSizeMb MB)" -ForegroundColor DarkGray

# 4b. Check the APK signature before it can reach the phone
if ($DryRun) {
    Write-Host "      [DryRun] Would check the APK signer against android\expected_cert_sha256.txt" -ForegroundColor Cyan
} else {
    $apksigner = Join-Path $SdkRoot "build-tools\36.0.0\apksigner.bat"
    if (-not (Test-Path -LiteralPath $apksigner)) {
        $apksigner = Get-ChildItem -Path (Join-Path $SdkRoot "build-tools\*\apksigner.bat") -ErrorAction SilentlyContinue |
            Sort-Object FullName | Select-Object -Last 1 -ExpandProperty FullName
    }
    if (-not $apksigner) {
        Write-Host "ERROR: apksigner.bat not found. Install Android SDK Build-Tools 36.0.0 in Android Studio. Nothing was installed." -ForegroundColor Red
        exit 2
    }
    $expectedCert = Get-ExpectedCertSha256 -AndroidDir $AndroidDir
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $certInfo = (& $apksigner verify --print-certs $ApkPath 2>$null) -join "`n"
    $certExit = $LASTEXITCODE
    $ErrorActionPreference = $prevPref

    $signerCert = if ($certInfo -match 'Signer #1 certificate SHA-256 digest:\s*([0-9a-fA-F]{64})') { $Matches[1].ToLowerInvariant() } else { "" }
    $certProblem = if ($certExit -ne 0 -or -not $signerCert) {
        "its signature could not be verified"
    } elseif ($certInfo -match 'CN=Android Debug') {
        "it is signed with a debug.keystore (CN=Android Debug)"
    } elseif ($expectedCert -and $signerCert -ne $expectedCert) {
        "it is signed with the wrong key`n  expected $expectedCert`n  found    $signerCert"
    } else { "" }
    if ($certProblem) {
        Write-Host "ERROR: $apkName was NOT installed: $certProblem" -ForegroundColor Red
        Write-Host "Check android\keystore.properties (scripts\restore_keystore.ps1 -Force restores the right key), then run again with -ForceBuild." -ForegroundColor Yellow
        exit 1
    }
    if ($expectedCert) {
        Write-Host "      Signature OK: matches android\expected_cert_sha256.txt" -ForegroundColor Green
    } else {
        Write-Host "      WARNING: android\expected_cert_sha256.txt is missing; signer is $signerCert" -ForegroundColor Yellow
    }
}

# 5. Install APK to physical phone
Write-Host "[3/4] Installing $VariantLabel to $($target.Model) ($($target.Serial))..." -ForegroundColor White
$installFlags = if ($IsRelease) { @("install", "-r", $ApkPath) } else { @("install", "-r", "-t", $ApkPath) }

if ($DryRun) {
    Write-Host "      [DryRun] Would run: adb -s $($target.Serial) $($installFlags -join ' ')" -ForegroundColor Cyan
} else {
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $installOutput = & $Adb -s $target.Serial @installFlags 2>&1 | ForEach-Object { Write-Host "      $_"; "$_" }
    $installExit = $LASTEXITCODE
    $ErrorActionPreference = $prevPref
    if ($installExit -ne 0) {
        Write-Host ""
        Write-Host "ERROR: Installation failed (exit code $installExit)." -ForegroundColor Red
        if (($installOutput -join "`n") -match "INSTALL_FAILED_UPDATE_INCOMPATIBLE") {
            Write-Host "The app on your phone was signed with a different key (for example an old debug.keystore), so it cannot be updated in place." -ForegroundColor Yellow
            Write-Host "One time only: in the app, tap 'Uninstall Android Guardian' and finish its challenge, then run this again." -ForegroundColor Yellow
            Write-Host "This erases the app's settings. If you used Device Owner, run ADB_Provisioning.bat again afterwards." -ForegroundColor Yellow
        }
        exit $installExit
    }
}

# 6. Auto-complete Setup Steps 1-4 + permissions over USB via ADB
function Invoke-AdbQuiet {
    param([string[]]$AdbArgs)
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $output = (& $Adb -s $target.Serial @AdbArgs 2>&1) -join "`n"
        return [PSCustomObject]@{
            ExitCode = $LASTEXITCODE
            Output   = $output.Trim()
        }
    } finally {
        $ErrorActionPreference = $prevPref
    }
}

if ($SkipAutoSetup) {
    Write-Host "[4/4] Skipping automatic USB setup (-SkipAutoSetup)." -ForegroundColor DarkGray
} else {
    Write-Host "[4/4] Auto-completing Setup Steps 1-4 & permissions over USB..." -ForegroundColor White
    if ($DryRun) {
        Write-Host "      [DryRun] Would enable Accessibility, Notification Access, Battery Unrestricted, Private DNS, and grant permissions." -ForegroundColor Cyan
    } else {
        # Step 1: Accessibility Service (preserve any existing services)
        $curAcc = (Invoke-AdbQuiet @("shell", "settings", "get", "secure", "enabled_accessibility_services")).Output
        $existingServices = @()
        if (-not [string]::IsNullOrWhiteSpace($curAcc) -and $curAcc -ne "null") {
            $existingServices = $curAcc -split ":" | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }
        }
        $alreadyHasAcc = $false
        foreach ($svc in $existingServices) {
            if ($svc -eq $AccessibilityComponent -or $svc -eq "$PackageName/.service.GuardianAccessibilityService") {
                $alreadyHasAcc = $true
                break
            }
        }
        $mergedAcc = if ($alreadyHasAcc) {
            $existingServices -join ":"
        } elseif ($existingServices.Count -gt 0) {
            ($existingServices + $AccessibilityComponent) -join ":"
        } else {
            $AccessibilityComponent
        }
        $r1a = Invoke-AdbQuiet @("shell", "settings", "put", "secure", "enabled_accessibility_services", $mergedAcc)
        $r1b = Invoke-AdbQuiet @("shell", "settings", "put", "secure", "accessibility_enabled", "1")
        if ($r1a.ExitCode -eq 0 -and $r1b.ExitCode -eq 0) {
            Write-Host "      [OK] Step 1: Accessibility Service enabled" -ForegroundColor Green
        } else {
            Write-Host "      [WARN] Step 1: Could not auto-enable Accessibility ($($r1a.Output))" -ForegroundColor Yellow
        }

        # Step 2: Notification Access
        $r2 = Invoke-AdbQuiet @("shell", "cmd", "notification", "allow_listener", $NotificationListenerComponent)
        if ($r2.ExitCode -eq 0) {
            Write-Host "      [OK] Step 2: Notification Access granted" -ForegroundColor Green
        } else {
            Write-Host "      [WARN] Step 2: Could not auto-grant Notification Access ($($r2.Output))" -ForegroundColor Yellow
        }

        # Step 3: Battery Unrestricted
        $r3a = Invoke-AdbQuiet @("shell", "dumpsys", "deviceidle", "whitelist", "+$PackageName")
        $r3b = Invoke-AdbQuiet @("shell", "cmd", "appops", "set", $PackageName, "RUN_ANY_IN_BACKGROUND", "allow")
        if ($r3a.ExitCode -eq 0) {
            Write-Host "      [OK] Step 3: Battery Unrestricted whitelisted" -ForegroundColor Green
        } else {
            Write-Host "      [WARN] Step 3: Could not auto-set Battery Unrestricted ($($r3a.Output))" -ForegroundColor Yellow
        }

        # Step 4: Private DNS (CleanBrowsing Adult Filter)
        $r4a = Invoke-AdbQuiet @("shell", "settings", "put", "global", "private_dns_mode", "hostname")
        $r4b = Invoke-AdbQuiet @("shell", "settings", "put", "global", "private_dns_specifier", $CleanBrowsingHost)
        if ($r4a.ExitCode -eq 0 -and $r4b.ExitCode -eq 0) {
            Write-Host "      [OK] Step 4: Private DNS set to $CleanBrowsingHost" -ForegroundColor Green
        } else {
            Write-Host "      [WARN] Step 4: Could not auto-set Private DNS ($($r4a.Output))" -ForegroundColor Yellow
        }

        # Bonus: WRITE_SECURE_SETTINGS (Accessibility Self-Heal) + runtime permissions
        $grants = @(
            "android.permission.WRITE_SECURE_SETTINGS",
            "android.permission.RECORD_AUDIO",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.CAMERA",
            "android.permission.ACTIVITY_RECOGNITION"
        )
        $grantedOk = 0
        foreach ($perm in $grants) {
            $rg = Invoke-AdbQuiet @("shell", "pm", "grant", $PackageName, $perm)
            if ($rg.ExitCode -eq 0) { $grantedOk++ }
        }
        Write-Host "      [OK] Granted $grantedOk/$($grants.Count) runtime & self-heal permissions (WRITE_SECURE_SETTINGS, Mic, Camera, Notifications, Steps)" -ForegroundColor Green
    }
}

if (-not $NoLaunch) {
    if ($DryRun) {
        Write-Host "      [DryRun] Would launch: $MainActivity" -ForegroundColor Cyan
    } else {
        Write-Host "      Launching Android Guardian on $($target.Model)..." -ForegroundColor White
        Invoke-AdbQuiet @("shell", "am", "start", "-n", $MainActivity) | Out-Null
    }
}

Write-Host ""
Write-Host "SUCCESS! Android Guardian [$VariantLabel] ($apkSizeMb MB) installed on $($target.Model)." -ForegroundColor Green
if (-not $SkipAutoSetup) {
    Write-Host ""
    Write-Host "Remaining on-phone items (ADB cannot tap these silently):" -ForegroundColor Cyan
    Write-Host "  - Open Setup tab -> tap 'Activate Tamper Guard' once you're ready" -ForegroundColor White
    Write-Host "  - Step 5 (Offline Speech): tap 'Download Offline English Model' if needed" -ForegroundColor White
    Write-Host "  - Optional: run ADB_Provisioning.bat if you also want Device Owner mode" -ForegroundColor DarkGray
}
exit 0
