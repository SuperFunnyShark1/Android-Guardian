param(
    [switch]$GrantWriteSecure,
    [switch]$SetDeviceOwner,
    [switch]$RemoveActiveAdmin,
    [switch]$StatusOnly
)

$ErrorActionPreference = "Stop"

$PackageName = "com.androidguardian"
$AdminComponent = "$PackageName/.service.GuardianDeviceAdminReceiver"

Write-Host "==============================================" -ForegroundColor Cyan
Write-Host "  Android Guardian - ADB Provisioning Tool    " -ForegroundColor Cyan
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

# 2. Detect connected physical Android phone (ignoring emulators)
Write-Host "Looking for your physical phone over USB..." -ForegroundColor White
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
Write-Host "Connected: $($target.Model) (Serial: $($target.Serial))" -ForegroundColor Green

# 3. Verify Android Guardian is installed on the phone
$pkgCheck = (& $Adb -s $target.Serial shell pm path $PackageName 2>&1) -join "`n"
if ($LASTEXITCODE -ne 0 -or $pkgCheck -notmatch "package:") {
    Write-Host ""
    Write-Host "ERROR: $PackageName is not installed on $($target.Model)." -ForegroundColor Red
    Write-Host "Run Install_to_Phone.bat first, then run ADB_Provisioning.bat." -ForegroundColor Yellow
    exit 1
}

function Invoke-AdbRaw {
    param([string]$Serial, [string[]]$AdbArgs)
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $out = (& $Adb -s $Serial @AdbArgs 2>&1) -join "`n"
        return [PSCustomObject]@{ ExitCode = $LASTEXITCODE; Output = $out }
    } finally {
        $ErrorActionPreference = $prev
    }
}

function Get-ActiveDeviceAccounts {
    param([string]$Serial)
    $res = Invoke-AdbRaw -Serial $Serial -AdbArgs @("shell", "dumpsys", "account")
    $lines = $res.Output -split "`r?`n"

    # 1. Build account-type -> owning package map from RegisteredServicesCache
    $typeToPkg = @{}
    foreach ($line in $lines) {
        if ($line -match "AuthenticatorDescription \{type=([^}]+)\}.*ComponentInfo\{([^/]+)/") {
            $accType = $Matches[1].Trim()
            $ownerPkg = $Matches[2].Trim()
            if (-not $typeToPkg.ContainsKey($accType)) {
                $typeToPkg[$accType] = $ownerPkg
            }
        }
    }

    # 2. Parse ONLY the active "Accounts: N" block(s), ignoring history/visibility dumps
    $accounts = @()
    $seen = @{}
    $currentUserId = 0
    $readingAccountsBlock = $false

    foreach ($line in $lines) {
        if ($line -match "^User UserInfo\{(\d+):") {
            $currentUserId = [int]$Matches[1]
            $readingAccountsBlock = $false
            continue
        }
        if ($line -match "^\s+Accounts:\s+(\d+)\s*$") {
            $readingAccountsBlock = ([int]$Matches[1] -gt 0)
            continue
        }
        if ($readingAccountsBlock) {
            if ($line -match "^\s+Account \{name=([^,]+),\s*type=([^}]+)\}") {
                $name = $Matches[1].Trim()
                $type = $Matches[2].Trim()
                $key = "$currentUserId|$type|$name"
                if (-not $seen.ContainsKey($key)) {
                    $seen[$key] = $true
                    $ownerPkg = if ($typeToPkg.ContainsKey($type)) { $typeToPkg[$type] } else { "" }
                    $accounts += [PSCustomObject]@{
                        UserId  = $currentUserId
                        Name    = $name
                        Type    = $type
                        Package = $ownerPkg
                    }
                }
            } else {
                # End of active Accounts block (entered AccountId/visibility/history section)
                $readingAccountsBlock = $false
            }
        }
    }
    return $accounts
}

function Get-SecondaryUsers {
    param([string]$Serial)
    $res = Invoke-AdbRaw -Serial $Serial -AdbArgs @("shell", "pm", "list", "users")
    $extra = @()
    foreach ($line in ($res.Output -split "`r?`n")) {
        if ($line -match "UserInfo\{(\d+):([^:]+):") {
            $uid = [int]$Matches[1]
            $uname = $Matches[2].Trim()
            if ($uid -ne 0) {
                $extra += [PSCustomObject]@{ Id = $uid; Name = $uname }
            }
        }
    }
    return $extra
}

function Show-ProvisioningStatus {
    param([string]$Serial)

    $permDump = (Invoke-AdbRaw -Serial $Serial -AdbArgs @("shell", "dumpsys", "package", $PackageName)).Output
    $hasWriteSecure = $permDump -match "android\.permission\.WRITE_SECURE_SETTINGS:\s*granted=true"

    $dpmDump = (Invoke-AdbRaw -Serial $Serial -AdbArgs @("shell", "dumpsys", "device_policy")).Output
    $isDeviceOwner = $dpmDump -match "Device Owner:[\s\S]{0,400}$([regex]::Escape($PackageName))"

    Write-Host ""
    Write-Host "Current Status on $($target.Model):" -ForegroundColor Cyan
    if ($hasWriteSecure) {
        Write-Host "  WRITE_SECURE_SETTINGS (Accessibility Self-Heal): GRANTED" -ForegroundColor Green
    } else {
        Write-Host "  WRITE_SECURE_SETTINGS (Accessibility Self-Heal): Not granted" -ForegroundColor Yellow
    }
    if ($isDeviceOwner) {
        Write-Host "  Device Owner (OS-Level Lock)                   : ACTIVE" -ForegroundColor Green
    } else {
        Write-Host "  Device Owner (OS-Level Lock)                   : Not active (Standard mode)" -ForegroundColor Yellow
    }
}

function Invoke-GrantWriteSecure {
    param([string]$Serial)

    Write-Host ""
    Write-Host "Running: adb -s $Serial shell pm grant $PackageName android.permission.WRITE_SECURE_SETTINGS" -ForegroundColor DarkGray
    $res = Invoke-AdbRaw -Serial $Serial -AdbArgs @("shell", "pm", "grant", $PackageName, "android.permission.WRITE_SECURE_SETTINGS")
    if ($res.ExitCode -eq 0) {
        Write-Host "SUCCESS: WRITE_SECURE_SETTINGS granted! Accessibility Self-Heal is now enabled." -ForegroundColor Green
    } else {
        Write-Host "FAILED (exit code $($res.ExitCode)):" -ForegroundColor Red
        if (-not [string]::IsNullOrWhiteSpace($res.Output)) { Write-Host $res.Output -ForegroundColor Red }
    }
}

function Invoke-SetDeviceOwner {
    param(
        [string]$Serial,
        [switch]$SkipConfirm
    )

    while ($true) {
        # Always attempt dpm set-device-owner directly first — Android itself is the source of truth.
        Write-Host ""
        Write-Host "Trying: adb -s $Serial shell dpm set-device-owner $AdminComponent" -ForegroundColor DarkGray
        $res = Invoke-AdbRaw -Serial $Serial -AdbArgs @("shell", "dpm", "set-device-owner", $AdminComponent)

        if ($res.ExitCode -eq 0 -and $res.Output -notmatch "Error|Exception|Not allowed") {
            Write-Host "SUCCESS: Device Owner is now ACTIVE!" -ForegroundColor Green
            if (-not [string]::IsNullOrWhiteSpace($res.Output)) { Write-Host $res.Output -ForegroundColor DarkGray }
            if (-not $SkipConfirm) {
                Write-Host ""
                Write-Host "Opening 'Add account' on your phone so you can sign right back in..." -ForegroundColor Cyan
                Invoke-AdbRaw -Serial $Serial -AdbArgs @("shell", "am", "start", "-a", "android.settings.ADD_ACCOUNT_SETTINGS") | Out-Null
            }
            return
        }

        Write-Host "Android rejected Device Owner:" -ForegroundColor Yellow
        if (-not [string]::IsNullOrWhiteSpace($res.Output)) {
            $firstErrLine = ($res.Output -split "`r?`n" | Where-Object { $_ -match "IllegalStateException|SecurityException|Not allowed|Error" } | Select-Object -First 1)
            if ($firstErrLine) {
                Write-Host "  $($firstErrLine.Trim())" -ForegroundColor Red
            } else {
                Write-Host "  $($res.Output.Trim())" -ForegroundColor Red
            }
        }

        $accounts = @(Get-ActiveDeviceAccounts -Serial $Serial)
        $extraUsers = @(Get-SecondaryUsers -Serial $Serial)

        if ($accounts.Count -gt 0) {
            Write-Host ""
            Write-Host "Active accounts still registered on Android ($($accounts.Count)):" -ForegroundColor Cyan
            $idx = 1
            foreach ($acc in $accounts) {
                $pkgNote = if ($acc.Package) { " -> App: $($acc.Package)" } else { "" }
                Write-Host "  [$idx] $($acc.Name)  [$($acc.Type)]$pkgNote" -ForegroundColor White
                $idx++
            }
            Write-Host ""
            Write-Host "NOTE: Some apps (e.g. Adobe, Bigo Live) create HIDDEN sync accounts that do NOT appear" -ForegroundColor Yellow
            Write-Host "      in Settings -> Manage accounts. To remove a hidden account, either Clear Data or" -ForegroundColor Yellow
            Write-Host "      temporarily uninstall that app (you can reinstall it right after Device Owner activates)." -ForegroundColor Yellow
        }

        if ($extraUsers.Count -gt 0) {
            Write-Host ""
            Write-Host "Secondary users/profiles detected ($($extraUsers.Count)):" -ForegroundColor Cyan
            foreach ($u in $extraUsers) {
                Write-Host "  - User $($u.Id): $($u.Name) (e.g., Secure Folder / Work Profile / Dual Messenger)" -ForegroundColor White
            }
        }

        if ($SkipConfirm) {
            return
        }

        Write-Host ""
        Write-Host "Next action:" -ForegroundColor White
        Write-Host "  [ENTER] Retry Set Device Owner now" -ForegroundColor Green
        Write-Host "  [M]     Open 'Manage accounts' on your phone" -ForegroundColor Cyan
        if ($accounts.Count -gt 0) {
            Write-Host "  [1-$($accounts.Count)]   Open App Info on your phone for that specific hidden-account app" -ForegroundColor Cyan
        }
        Write-Host "  [Q]     Cancel and return to menu" -ForegroundColor Gray
        $choice = (Read-Host "Choose [ENTER / M / 1-$($accounts.Count) / Q]").Trim()

        if ($choice -match "^[Qq]") {
            Write-Host "Cancelled." -ForegroundColor DarkGray
            return
        } elseif ($choice -match "^[Mm]") {
            Write-Host "Opening 'Manage accounts' on your phone..." -ForegroundColor Green
            Invoke-AdbRaw -Serial $Serial -AdbArgs @("shell", "am", "start", "-a", "android.settings.SYNC_SETTINGS") | Out-Null
            Read-Host "Remove accounts on your phone, then press ENTER to retry" | Out-Null
        } elseif ($choice -match "^\d+$") {
            $pickIdx = [int]$choice - 1
            if ($pickIdx -ge 0 -and $pickIdx -lt $accounts.Count) {
                $picked = $accounts[$pickIdx]
                if ($picked.Package) {
                    Write-Host "Opening App Info for $($picked.Package) on your phone (Storage -> Clear data, or Uninstall)..." -ForegroundColor Green
                    Invoke-AdbRaw -Serial $Serial -AdbArgs @("shell", "am", "start", "-a", "android.settings.APPLICATION_DETAILS_SETTINGS", "-d", "package:$($picked.Package)") | Out-Null
                    Read-Host "Clear Data or Uninstall $($picked.Package) on your phone, then press ENTER to retry" | Out-Null
                } else {
                    Write-Host "No owning package detected for '$($picked.Type)' — opening Manage accounts instead..." -ForegroundColor Yellow
                    Invoke-AdbRaw -Serial $Serial -AdbArgs @("shell", "am", "start", "-a", "android.settings.SYNC_SETTINGS") | Out-Null
                    Read-Host "Press ENTER to retry" | Out-Null
                }
            } else {
                Write-Host "Invalid number '$choice'." -ForegroundColor Red
            }
        }
        # Empty ENTER loops right back and retries dpm set-device-owner
    }
}

function Invoke-RemoveActiveAdmin {
    param(
        [string]$Serial,
        [switch]$SkipConfirm
    )

    if (-not $SkipConfirm) {
        Write-Host ""
        Write-Host "NOTE: Debug Recovery Only — requires a debug build (android:testOnly=true)." -ForegroundColor Yellow
        $confirm = Read-Host "Remove active Device Admin / Device Owner via ADB? (Y/N)"
        if ($confirm -notmatch "^[Yy]") {
            Write-Host "Cancelled." -ForegroundColor DarkGray
            return
        }
    }

    Write-Host ""
    Write-Host "Running: adb -s $Serial shell dpm remove-active-admin $AdminComponent" -ForegroundColor DarkGray
    $res = Invoke-AdbRaw -Serial $Serial -AdbArgs @("shell", "dpm", "remove-active-admin", $AdminComponent)
    if ($res.ExitCode -eq 0 -and $res.Output -notmatch "Error|Exception|Not allowed") {
        Write-Host "SUCCESS: Active admin removed." -ForegroundColor Green
        if (-not [string]::IsNullOrWhiteSpace($res.Output)) { Write-Host $res.Output -ForegroundColor DarkGray }
    } else {
        Write-Host "FAILED to remove active admin:" -ForegroundColor Red
        if (-not [string]::IsNullOrWhiteSpace($res.Output)) { Write-Host $res.Output -ForegroundColor Red }
    }
}

# Non-interactive CLI mode if any switch was passed
if ($StatusOnly -or $GrantWriteSecure -or $SetDeviceOwner -or $RemoveActiveAdmin) {
    if ($GrantWriteSecure) { Invoke-GrantWriteSecure -Serial $target.Serial }
    if ($SetDeviceOwner) { Invoke-SetDeviceOwner -Serial $target.Serial -SkipConfirm }
    if ($RemoveActiveAdmin) { Invoke-RemoveActiveAdmin -Serial $target.Serial -SkipConfirm }
    Show-ProvisioningStatus -Serial $target.Serial
    exit 0
}

# Interactive Menu
while ($true) {
    Show-ProvisioningStatus -Serial $target.Serial
    Write-Host ""
    Write-Host "Choose an ADB Provisioning Command:" -ForegroundColor White
    Write-Host "  [1] Grant WRITE_SECURE_SETTINGS (Accessibility Self-Heal — Recommended)" -ForegroundColor Green
    Write-Host "  [2] Set Device Owner (Tries immediately; lists blocking/hidden apps if needed)" -ForegroundColor Cyan
    Write-Host "  [3] Run Both [1] and [2]" -ForegroundColor Cyan
    Write-Host "  [4] Debug Recovery Only: Remove Active Admin (requires testOnly debug build)" -ForegroundColor Yellow
    Write-Host "  [5] Refresh Status" -ForegroundColor Gray
    Write-Host "  [0] Exit" -ForegroundColor Gray
    Write-Host ""

    $choice = (Read-Host "Enter option [0-5]").Trim()
    switch ($choice) {
        "1" { Invoke-GrantWriteSecure -Serial $target.Serial }
        "2" { Invoke-SetDeviceOwner -Serial $target.Serial }
        "3" {
            Invoke-GrantWriteSecure -Serial $target.Serial
            Invoke-SetDeviceOwner -Serial $target.Serial
        }
        "4" { Invoke-RemoveActiveAdmin -Serial $target.Serial }
        "5" { continue }
        "0" {
            Write-Host "Done." -ForegroundColor Green
            break
        }
        default {
            Write-Host "Invalid option '$choice'. Please choose 0 through 5." -ForegroundColor Red
        }
    }

    if ($choice -eq "0") { break }
}

exit 0
