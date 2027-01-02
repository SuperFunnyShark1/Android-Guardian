<#
.SYNOPSIS
    Encrypts the permanent signing keystore into android-guardian-release.jks.enc and uploads it to the
    rclone remotes in backup_config.json.

.DESCRIPTION
    Uses the same encryption code and file format as backup_rclone_conf.ps1 (AES-256-CBC + HMAC-SHA256,
    PBKDF2-SHA256, 210,000 iterations). Never accepts a passphrase as a CLI argument, never echoes it, and
    never writes an unencrypted copy of the keystore.
#>
param(
    [string]$SourcePath = "",
    [string]$OutputPath = "",
    [switch]$SkipUpload,
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $ScriptDir

# Dot-sourcing defines the helpers without running those scripts. It also re-binds their parameters in this
# scope, so the values given to this script are passed through unchanged.
. (Join-Path $ScriptDir "keystore_common.ps1")
. (Join-Path $ScriptDir "restore_rclone_conf.ps1")
. (Join-Path $ScriptDir "backup_rclone_conf.ps1") -SourcePath $SourcePath -OutputPath $OutputPath -SkipUpload:$SkipUpload -DryRun:$DryRun

$EncName = "$KeystoreFileName.enc"

$cfgPath = Join-Path $RepoRoot "backup_config.json"
if (-not (Test-Path -LiteralPath $cfgPath)) { $cfgPath = Join-Path $RepoRoot "backup_config.example.json" }
$cfg = Get-Content -Raw -LiteralPath $cfgPath | ConvertFrom-Json
$remotes = @($cfg.remotes | ForEach-Object { ([string]$_).TrimEnd("/") })
$stagingDir = [Environment]::ExpandEnvironmentVariables(([string]$cfg.stagingDir).Replace('$HOME', $HOME))

$srcPath = if ($SourcePath) { $SourcePath } else { Get-KeystoreStoreFile -AndroidDir (Join-Path $RepoRoot "android") }
$outPath = if ($OutputPath) { $OutputPath } else { Join-Path $stagingDir $EncName }

if (-not (Test-Path -LiteralPath $srcPath) -or (Get-Item -LiteralPath $srcPath).Length -eq 0) {
    Write-Host "ERROR: Signing keystore not found or empty: $srcPath" -ForegroundColor Red
    exit 1
}

if ($DryRun) {
    Write-Host "[DryRun] Would encrypt '$srcPath' -> '$outPath' (AES-256-CBC + HMAC-SHA256, PBKDF2-SHA256 x$KdfIterations)"
    if (-not $SkipUpload) { Write-Host "[DryRun] Would upload $EncName to: $($remotes -join ', ')" }
    exit 0
}

$rclone = Find-RcloneExe
if (-not $SkipUpload -and -not $rclone) {
    Write-Host "ERROR: rclone not found. Install it (winget install --id Rclone.Rclone -e) or pass -SkipUpload." -ForegroundColor Red
    exit 1
}

$sec1 = Read-Host -Prompt "Enter encryption passphrase for $EncName" -AsSecureString
$sec2 = Read-Host -Prompt "Confirm encryption passphrase" -AsSecureString

$pass1 = $null
$pass2 = $null
$plainBytes = $null
$checkBytes = $null
try {
    $pass1 = ConvertTo-Utf8BytesFromSecureString -SecStr $sec1
    $pass2 = ConvertTo-Utf8BytesFromSecureString -SecStr $sec2
    if ($pass1.Length -lt 8) { throw "Passphrase must be at least 8 bytes long." }
    if (-not (Test-ConstantTimeBytesEqual -Left $pass1 -Right $pass2)) { throw "Passphrases do not match." }

    $plainBytes = [System.IO.File]::ReadAllBytes($srcPath)
    $encBytes = Protect-BytesWithPassphrase -PlainBytes $plainBytes -PassBytes $pass1 -Iterations $KdfIterations

    # A backup that cannot be opened is worse than none, so decrypt it in memory before it replaces the old one
    $checkBytes = Unprotect-BytesWithPassphrase -EncryptedBlob $encBytes -PassBytes $pass1
    if (-not (Test-ConstantTimeBytesEqual -Left $plainBytes -Right $checkBytes)) { throw "Encrypted copy failed its self-check." }

    $outParent = Split-Path -Parent $outPath
    if ($outParent -and -not (Test-Path -LiteralPath $outParent)) { New-Item -ItemType Directory -Force -Path $outParent | Out-Null }
    [System.IO.File]::WriteAllBytes("$outPath.tmp", $encBytes)
    Move-Item -LiteralPath "$outPath.tmp" -Destination $outPath -Force
    Write-Host "Encrypted keystore written and self-checked: $outPath ($($encBytes.Length) B)"
} finally {
    foreach ($buf in @($pass1, $pass2, $plainBytes, $checkBytes)) {
        if ($null -ne $buf) { [Array]::Clear($buf, 0, $buf.Length) }
    }
}

if ($SkipUpload) {
    Write-Host "Upload skipped (-SkipUpload)."
    exit 0
}

$failed = @()
# rclone writes notices to stderr, which must not stop the script before every remote was tried
$ErrorActionPreference = "Continue"
foreach ($remoteRoot in $remotes) {
    Write-Host "Uploading $EncName -> $remoteRoot/$EncName ..."
    & $rclone copyto $outPath "$remoteRoot/$EncName" --retries 3
    if ($LASTEXITCODE -ne 0) { $failed += $remoteRoot }
}
if ($failed.Count -gt 0) {
    Write-Host "ERROR: Upload failed for: $($failed -join ', '). The encrypted copy is at $outPath." -ForegroundColor Red
    exit 1
}
Write-Host "Encrypted keystore backup uploaded to: $($remotes -join ', ')" -ForegroundColor Green
Write-Host "Keep this passphrase AND the keystore password in your password manager: a restore needs both." -ForegroundColor Yellow
exit 0
