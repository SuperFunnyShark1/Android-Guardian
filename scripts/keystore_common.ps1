<#
.SYNOPSIS
    Shared helpers for the permanent signing keystore. Dot-source only; it runs nothing by itself.

.DESCRIPTION
    Used by backup_keystore.ps1, restore_keystore.ps1 and install_to_phone.ps1.
    Only the storeFile and keyAlias lines of keystore.properties are ever read here, never the passwords.
#>

$KeystoreFileName = "android-guardian-release.jks"
$KeystoreDefaultAlias = "android-guardian"
$KeystorePortablePath = "~/.android/$KeystoreFileName"

function Get-KeystoreProperty {
    param([string]$PropertiesPath, [ValidateSet("storeFile", "keyAlias")][string]$Name)
    if (-not (Test-Path -LiteralPath $PropertiesPath)) { return "" }
    $match = Select-String -LiteralPath $PropertiesPath -Pattern "^\s*$Name\s*[=:]\s*(.*)$" | Select-Object -Last 1
    if (-not $match) { return "" }
    # Undo Java properties escaping (\\ -> \ and \: -> :)
    return ($match.Matches[0].Groups[1].Value.Trim() -replace '\\(.)', '$1')
}

# Same rules as android/build.gradle.kts: "~" and %USERPROFILE% are the user folder, relative paths start at android/
function Resolve-KeystorePath {
    param([string]$RawPath, [string]$AndroidDir)
    $p = [Environment]::ExpandEnvironmentVariables($RawPath)
    if ($p -eq "~" -or $p -match '^~[\\/]') { $p = $env:USERPROFILE + $p.Substring(1) }
    $p = $p.Replace('/', '\')
    if (-not [IO.Path]::IsPathRooted($p)) { $p = Join-Path $AndroidDir $p }
    return [IO.Path]::GetFullPath($p)
}

function Get-KeystoreStoreFile {
    param([string]$AndroidDir)
    $raw = Get-KeystoreProperty -PropertiesPath (Join-Path $AndroidDir "keystore.properties") -Name "storeFile"
    if ([string]::IsNullOrWhiteSpace($raw)) { $raw = $KeystorePortablePath }
    return (Resolve-KeystorePath -RawPath $raw -AndroidDir $AndroidDir)
}

# Lowercase hex without colons, so keytool and apksigner output can be compared
function ConvertTo-NormalizedFingerprint {
    param([string]$Text)
    return ($Text -replace '[:\s]', '').ToLowerInvariant()
}

# Returns "" when the file does not exist; throws when it exists but holds no valid fingerprint
function Get-ExpectedCertSha256 {
    param([string]$AndroidDir)
    $path = Join-Path $AndroidDir "expected_cert_sha256.txt"
    if (-not (Test-Path -LiteralPath $path)) { return "" }
    foreach ($line in (Get-Content -LiteralPath $path)) {
        $fp = ConvertTo-NormalizedFingerprint $line
        if ($fp -match '^[0-9a-f]{64}$') { return $fp }
    }
    throw "No SHA-256 fingerprint found in '$path'."
}

function Find-KeytoolExe {
    $roots = @($env:JAVA_HOME, "C:\Program Files\Android\Android Studio\jbr", "D:\Android\Android Studio\jbr")
    $studioKey = Get-ItemProperty "HKLM:\SOFTWARE\Android Studio" -ErrorAction SilentlyContinue
    if ($studioKey -and $studioKey.PSObject.Properties["Path"]) { $roots += (Join-Path $studioKey.Path "jbr") }
    foreach ($root in $roots) {
        if ([string]::IsNullOrWhiteSpace($root)) { continue }
        $cand = Join-Path $root "bin\keytool.exe"
        if (Test-Path -LiteralPath $cand) { return $cand }
    }
    $cmd = Get-Command keytool -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return $null
}

# Returns the normalized certificate fingerprint, or "" if the password is wrong or the file is unreadable.
# The password goes through an environment variable so it never appears on a command line.
function Get-KeystoreCertSha256 {
    param([string]$KeytoolExe, [string]$KeystorePath, [string]$Alias, [string]$Password)
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $env:AG_KS_PASS = $Password
    try {
        $out = & $KeytoolExe -list -v -keystore $KeystorePath -alias $Alias -storepass:env AG_KS_PASS 2>$null
        if ($LASTEXITCODE -ne 0) { return "" }
        $m = $out | Select-String -Pattern 'SHA256:\s*([0-9A-Fa-f:]+)' | Select-Object -First 1
        if (-not $m) { return "" }
        return (ConvertTo-NormalizedFingerprint $m.Matches[0].Groups[1].Value)
    } finally {
        Remove-Item Env:AG_KS_PASS -ErrorAction SilentlyContinue
        $ErrorActionPreference = $prevPref
    }
}
