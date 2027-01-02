<#
.SYNOPSIS
    Restores the permanent signing keystore from android-guardian-release.jks.enc and creates
    android\keystore.properties if it is missing.

.DESCRIPTION
    Downloads the encrypted file from the rclone remotes in backup_config.json (or uses -InputPath), decrypts
    it, opens it with keytool and compares its certificate with android\expected_cert_sha256.txt before putting
    it in place. An existing keystore is never deleted: -Force renames it first.
    Passwords are only typed interactively. They are never echoed or accepted as CLI arguments.
#>
param(
    [string]$InputPath = "",
    [switch]$Force,
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $ScriptDir
$AndroidDir = Join-Path $RepoRoot "android"
$PropsPath = Join-Path $AndroidDir "keystore.properties"

# Dot-sourcing defines the helpers without running that script (its parameters are re-bound to the same values)
. (Join-Path $ScriptDir "keystore_common.ps1")
. (Join-Path $ScriptDir "restore_rclone_conf.ps1") -InputPath $InputPath -Force:$Force

function Stop-WithError {
    param([string]$Message)
    Write-Host "ERROR: $Message" -ForegroundColor Red
    exit 1
}

$EncName = "$KeystoreFileName.enc"
$destPath = Get-KeystoreStoreFile -AndroidDir $AndroidDir
$alias = Get-KeystoreProperty -PropertiesPath $PropsPath -Name "keyAlias"
if (-not $alias) { $alias = $KeystoreDefaultAlias }
$expected = Get-ExpectedCertSha256 -AndroidDir $AndroidDir

$needKeystore = $Force -or -not (Test-Path -LiteralPath $destPath)
$needProps = -not (Test-Path -LiteralPath $PropsPath)

Write-Host "=== restore_keystore ==="
Write-Host "  Keystore:   $destPath $(if ($needKeystore) { '(to restore)' } else { '(present)' })"
Write-Host "  Properties: $PropsPath $(if ($needProps) { '(to create)' } else { '(present)' })"

if (-not $needKeystore -and -not $needProps) {
    Write-Host "Keystore and keystore.properties are already present. Nothing to do (-Force restores the keystore again)."
    exit 0
}

$cfgPath = Join-Path $RepoRoot "backup_config.json"
if (-not (Test-Path -LiteralPath $cfgPath)) { $cfgPath = Join-Path $RepoRoot "backup_config.example.json" }
$cfg = Get-Content -Raw -LiteralPath $cfgPath | ConvertFrom-Json
$remotes = @($cfg.remotes | ForEach-Object { ([string]$_).TrimEnd("/") })
$stagingDir = [Environment]::ExpandEnvironmentVariables(([string]$cfg.stagingDir).Replace('$HOME', $HOME))

if ($DryRun) {
    if ($needKeystore) { Write-Host "[DryRun] Would restore $EncName from: $(if ($InputPath) { $InputPath } else { $remotes -join ' | ' })" }
    if ($needProps) { Write-Host "[DryRun] Would offer to create $PropsPath" }
    exit 0
}

$keytool = Find-KeytoolExe
if (-not $keytool) { Stop-WithError "keytool.exe not found. Install Android Studio or set JAVA_HOME." }

$tmpEnc = Join-Path $env:TEMP ("guardian-keystore-" + [Guid]::NewGuid().ToString("N") + ".enc")
$tmpKeystore = "$destPath.restore.tmp"
try {
    $candidate = $destPath
    if ($needKeystore) {
        # 1. Find the encrypted file: -InputPath, then the remotes in order, then the local staging copy
        $encPath = $null
        if ($InputPath) {
            if (-not (Test-Path -LiteralPath $InputPath)) { Stop-WithError "File not found: $InputPath" }
            $encPath = $InputPath
        } else {
            $rclone = Find-RcloneExe
            if ($rclone) {
                $ErrorActionPreference = "Continue"
                foreach ($remoteRoot in $remotes) {
                    Write-Host "Downloading $remoteRoot/$EncName ..."
                    & $rclone copyto "$remoteRoot/$EncName" $tmpEnc --retries 2
                    if ($LASTEXITCODE -eq 0 -and (Test-Path -LiteralPath $tmpEnc)) { $encPath = $tmpEnc; break }
                    Write-Host "  Not available from $remoteRoot." -ForegroundColor Yellow
                }
                $ErrorActionPreference = "Stop"
            } else {
                Write-Host "rclone not found (install: winget install --id Rclone.Rclone -e, then run restore_rclone_conf.ps1)." -ForegroundColor Yellow
            }
            $localEnc = Join-Path $stagingDir $EncName
            if (-not $encPath -and (Test-Path -LiteralPath $localEnc)) {
                Write-Host "Using the local copy: $localEnc" -ForegroundColor Yellow
                $encPath = $localEnc
            }
            if (-not $encPath) { Stop-WithError "$EncName was not found on any remote. Run backup_keystore.ps1 on the PC that has the keystore." }
        }

        # 2. Decrypt
        $blob = [System.IO.File]::ReadAllBytes($encPath)
        $plain = $null
        for ($try = 1; $try -le 3 -and $null -eq $plain; $try++) {
            $passBytes = ConvertTo-Utf8BytesFromSecureString -SecStr (Read-Host -Prompt "Enter decryption passphrase for $EncName" -AsSecureString)
            try {
                $plain = Unprotect-BytesWithPassphrase -EncryptedBlob $blob -PassBytes $passBytes
            } catch {
                Write-Host $_.Exception.Message -ForegroundColor Red
            } finally {
                [Array]::Clear($passBytes, 0, $passBytes.Length)
            }
        }
        if ($null -eq $plain) { Stop-WithError "Could not decrypt $EncName. Nothing was changed." }
        try {
            if ($plain.Length -eq 0) { Stop-WithError "The decrypted keystore is empty. Nothing was changed." }
            New-Item -ItemType Directory -Force -Path (Split-Path -Parent $destPath) | Out-Null
            [System.IO.File]::WriteAllBytes($tmpKeystore, $plain)
        } finally {
            [Array]::Clear($plain, 0, $plain.Length)
        }
        $candidate = $tmpKeystore
    }

    # 3. Open it with keytool and check that it is the right key
    $password = ""
    $actual = ""
    for ($try = 1; $try -le 3 -and -not $actual; $try++) {
        $password = [Net.NetworkCredential]::new("", (Read-Host -Prompt "Enter the keystore password (alias '$alias')" -AsSecureString)).Password
        $actual = Get-KeystoreCertSha256 -KeytoolExe $keytool -KeystorePath $candidate -Alias $alias -Password $password
        if (-not $actual) { Write-Host "keytool could not open the keystore with that password." -ForegroundColor Red }
    }
    if (-not $actual) { Stop-WithError "Keystore could not be verified. Nothing was changed." }
    if ($expected -and $actual -ne $expected) {
        Stop-WithError "This is not the Android Guardian signing key.`n  expected $expected`n  found    $actual`nNothing was changed."
    }
    Write-Host "Certificate SHA-256: $actual $(if ($expected) { '(matches expected_cert_sha256.txt)' } else { '(no expected_cert_sha256.txt to compare with)' })" -ForegroundColor Green

    if ($needKeystore) {
        if (Test-Path -LiteralPath $destPath) {
            $old = "$destPath.replaced-$(Get-Date -Format yyyyMMddHHmmss)"
            Move-Item -LiteralPath $destPath -Destination $old
            Write-Host "Previous keystore kept as: $old"
        }
        Move-Item -LiteralPath $tmpKeystore -Destination $destPath
        Write-Host "Restored: $destPath" -ForegroundColor Green
    }

    # 4. Create keystore.properties from the password that was just verified
    if ($needProps) {
        $answer = Read-Host -Prompt "Create android\keystore.properties with this password (stored in plain text on this PC, ignored by Git)? [Y/n]"
        if ($answer -match '^\s*n') {
            Write-Host "Skipped. Copy android\keystore.properties.example to android\keystore.properties and fill it in." -ForegroundColor Yellow
        } elseif ($password -notmatch '^[\x21-\x7E]([\x20-\x7E]*[\x21-\x7E])?$') {
            Stop-WithError "The password has characters that need special escaping. Create keystore.properties by hand from keystore.properties.example."
        } else {
            $escaped = $password.Replace('\', '\\')
            [System.IO.File]::WriteAllLines($PropsPath, [string[]]@("storeFile=$KeystorePortablePath", "storePassword=$escaped", "keyAlias=$alias", "keyPassword=$escaped"))
            Write-Host "Created: $PropsPath" -ForegroundColor Green
        }
    }
} finally {
    foreach ($tmp in @($tmpEnc, $tmpKeystore)) {
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force }
    }
}
exit 0
