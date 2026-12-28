param(
    [switch]$Debug
)

$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $ScriptDir
$RustDir = Join-Path $RepoRoot "rust"
$AndroidDir = Join-Path $RepoRoot "android"
$JniLibsDir = Join-Path $AndroidDir "app\src\main\jniLibs"
$KotlinOutDir = Join-Path $AndroidDir "app\src\main\java"
$GradleFile = Join-Path $AndroidDir "app\build.gradle.kts"

# 1. Resolve Android NDK matching build.gradle.kts
$SdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$NdkPath = $env:ANDROID_NDK_HOME

if ([string]::IsNullOrWhiteSpace($NdkPath) -or -not (Test-Path $NdkPath)) {
    $NdkParent = Join-Path $SdkRoot "ndk"
    if (Test-Path $NdkParent) {
        $latest = Get-ChildItem $NdkParent -Directory | Sort-Object Name | Select-Object -Last 1
        if ($latest) {
            $NdkPath = $latest.FullName
        }
    }
}

if ([string]::IsNullOrWhiteSpace($NdkPath) -or -not (Test-Path $NdkPath)) {
    Write-Warning "Android NDK not found under '$SdkRoot\ndk\' and ANDROID_NDK_HOME is unset."
    Write-Warning "Install NDK via Android Studio SDK Manager (or sdkmanager 'ndk;27.2.12479018') and re-run."
    exit 2
}

$env:ANDROID_NDK_HOME = $NdkPath
$NdkVersion = Split-Path -Leaf $NdkPath
Write-Host "Using ANDROID_NDK_HOME=$NdkPath (version $NdkVersion)"

if (Test-Path $GradleFile) {
    $gradleContent = Get-Content -Raw $GradleFile
    if ($gradleContent -match 'ndkVersion\s*=\s*"([^"]+)"') {
        $pinned = $Matches[1]
        if ($pinned -ne $NdkVersion) {
            Write-Warning "Gradle ndkVersion ('$pinned') differs from NDK ('$NdkVersion')."
        }
    } else {
        Write-Host "Gradle resolves ndkVersion dynamically from ANDROID_NDK_HOME."
    }
}

# 2. Build guardian_bridge for arm64-v8a and x86_64 with 16 KB ELF page alignment
$profileArgs = @("--release")
$hostLibPath = Join-Path $RustDir "target\release\guardian_bridge.dll"
if ($Debug) {
    $profileArgs = @()
    $hostLibPath = Join-Path $RustDir "target\debug\guardian_bridge.dll"
}

$prevRustFlags = $env:RUSTFLAGS
$env:RUSTFLAGS = "$prevRustFlags -C link-arg=-Wl,-z,max-page-size=16384".Trim()

Push-Location $RustDir
try {
    New-Item -ItemType Directory -Force -Path $JniLibsDir | Out-Null
    Write-Host "Building guardian_bridge via cargo-ndk (arm64-v8a, x86_64)..."
    cargo ndk -t arm64-v8a -t x86_64 -o $JniLibsDir build @profileArgs -p guardian_bridge
    if ($LASTEXITCODE -ne 0) {
        throw "cargo ndk build failed with exit code $LASTEXITCODE"
    }
} finally {
    $env:RUSTFLAGS = $prevRustFlags
    Pop-Location
}

# 3. Verify 16 KB ELF page alignment if llvm-readelf is available
$readelf = Get-ChildItem -Path $NdkPath -Recurse -Filter "llvm-readelf.exe" -ErrorAction SilentlyContinue | Select-Object -First 1
if ($readelf) {
    foreach ($abi in @("arm64-v8a", "x86_64")) {
        $so = Join-Path $JniLibsDir "$abi\libguardian_bridge.so"
        if (Test-Path $so) {
            Write-Host "=== ELF LOAD alignment: $abi ==="
            & $readelf.FullName -lW $so | Select-String "LOAD" | ForEach-Object { Write-Host "  $($_.Line.Trim())" }
        }
    }
} else {
    Write-Host "llvm-readelf not found; skipping alignment check."
}

# 4. Regenerate UniFFI Kotlin bindings using workspace-scoped uniffi-bindgen
Push-Location $RustDir
try {
    if (-not (Test-Path $hostLibPath)) {
        cargo build @profileArgs -p guardian_bridge
        if ($LASTEXITCODE -ne 0) { throw "Host guardian_bridge build failed." }
    }
    cargo run -p uniffi-bindgen -- generate --library $hostLibPath --language kotlin --out-dir $KotlinOutDir
    if ($LASTEXITCODE -ne 0) {
        throw "uniffi-bindgen failed with exit code $LASTEXITCODE"
    }
} finally {
    Pop-Location
}

Write-Host "Android Rust build + UniFFI bindgen complete."
