param(
    [string]$SourceRepo = "",
    [switch]$NoPack
)

$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $ScriptDir

if ([string]::IsNullOrWhiteSpace($SourceRepo)) {
    $candidates = @(
        (Join-Path (Split-Path -Parent $RepoRoot) "Desktop Guardian"),
        (Join-Path (Split-Path -Parent $RepoRoot) "Desktop-Guardian")
    )
    foreach ($c in $candidates) {
        if (Test-Path $c) {
            $SourceRepo = $c
            break
        }
    }
}

if ([string]::IsNullOrWhiteSpace($SourceRepo) -or -not (Test-Path $SourceRepo)) {
    Write-Error "Desktop Guardian source repo not found. Pass -SourceRepo <path>."
    exit 1
}

$AssetsDir = Join-Path $RepoRoot "android\app\src\main\assets"
$AudioDst = Join-Path $AssetsDir "audio"
$ModelsDst = Join-Path $AssetsDir "models"
New-Item -ItemType Directory -Force -Path $AudioDst | Out-Null
New-Item -ItemType Directory -Force -Path $ModelsDst | Out-Null

Write-Host "Source repo (READ-ONLY): $SourceRepo"

# 1. Sync Ogg Vorbis quote audio pack + verify SHA-256 against audio_manifest.json
$AudioSrc = Join-Path $SourceRepo "challenges\audio"
$AudioManifestPath = Join-Path $AssetsDir "audio_manifest.json"
$audioOk = 0
$audioFail = 0
$audioMissing = 0

if ((Test-Path $AudioSrc) -and (Test-Path $AudioManifestPath)) {
    $manifest = Get-Content -Raw $AudioManifestPath | ConvertFrom-Json
    $clips = $manifest.clips
    if ($null -eq $clips) { $clips = @() }

    $expectedAudioFiles = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::OrdinalIgnoreCase)

    foreach ($prop in $clips.PSObject.Properties) {
        $clip = $prop.Value
        $relFile = if ($clip.file) { $clip.file } else { "$($prop.Name).ogg" }
        $fileName = Split-Path -Leaf $relFile
        [void]$expectedAudioFiles.Add($fileName)
        $srcFile = Join-Path $AudioSrc $fileName
        $dstFile = Join-Path $AudioDst $fileName
        if (-not (Test-Path $srcFile)) {
            $audioMissing++
            continue
        }
        if (-not (Test-Path $dstFile) -or ((Get-Item $dstFile).Length -ne (Get-Item $srcFile).Length)) {
            Copy-Item $srcFile $dstFile -Force
        }
        $expectedSha = if ($clip.sha256) { $clip.sha256.ToLowerInvariant() } else { "" }
        if ($expectedSha) {
            $actualSha = (Get-FileHash -Algorithm SHA256 $dstFile).Hash.ToLowerInvariant()
            if ($actualSha -eq $expectedSha) {
                $audioOk++
            } else {
                Write-Warning "Audio SHA-256 mismatch: $fileName"
                $audioFail++
            }
        } else {
            $audioOk++
        }
    }

    # Prune stale audio files not in the manifest
    $prunedAudio = 0
    Get-ChildItem -Path $AudioDst -File -ErrorAction SilentlyContinue | ForEach-Object {
        if (-not $expectedAudioFiles.Contains($_.Name)) {
            Remove-Item $_.FullName -Force
            $prunedAudio++
        }
    }
    Write-Host "Audio sync: $audioOk verified, $audioFail failed, $audioMissing missing, $prunedAudio pruned."
} else {
    Write-Warning "Audio source or manifest missing ($AudioSrc)."
}

# 1b. Sync curated Western public-domain artworks + verify SHA-256 against artworks_manifest.json
$ArtworksDst = Join-Path $AssetsDir "artworks"
New-Item -ItemType Directory -Force -Path $ArtworksDst | Out-Null
$ArtworksSrc = Join-Path $SourceRepo "challenges\artworks"
$ArtworksManifestPath = Join-Path $AssetsDir "artworks_manifest.json"
$artOk = 0
$artFail = 0
$artMissing = 0

if ((Test-Path $ArtworksSrc) -and (Test-Path $ArtworksManifestPath)) {
    $artManifest = Get-Content -Raw $ArtworksManifestPath | ConvertFrom-Json
    $artworks = $artManifest.artworks
    if ($null -eq $artworks) { $artworks = @() }

    $expectedArtFiles = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::OrdinalIgnoreCase)

    foreach ($art in $artworks) {
        $fileName = Split-Path -Leaf $art.file
        [void]$expectedArtFiles.Add($fileName)
        $srcFile = Join-Path $ArtworksSrc $fileName
        $dstFile = Join-Path $ArtworksDst $fileName
        if (-not (Test-Path $srcFile)) {
            $artMissing++
            continue
        }
        if (-not (Test-Path $dstFile) -or ((Get-Item $dstFile).Length -ne (Get-Item $srcFile).Length)) {
            Copy-Item $srcFile $dstFile -Force
        }
        $expectedSha = if ($art.sha256) { $art.sha256.ToLowerInvariant() } else { "" }
        if ($expectedSha) {
            $actualSha = (Get-FileHash -Algorithm SHA256 $dstFile).Hash.ToLowerInvariant()
            if ($actualSha -eq $expectedSha) {
                $artOk++
            } else {
                Write-Warning "Artwork SHA-256 mismatch: $fileName"
                $artFail++
            }
        } else {
            $artOk++
        }
    }

    # Prune stale artwork files not in the manifest
    $prunedArt = 0
    Get-ChildItem -Path $ArtworksDst -File -ErrorAction SilentlyContinue | ForEach-Object {
        if (-not $expectedArtFiles.Contains($_.Name)) {
            Remove-Item $_.FullName -Force
            $prunedArt++
        }
    }
    Write-Host "Artworks sync: $artOk verified, $artFail failed, $artMissing missing, $prunedArt pruned."
} else {
    Write-Warning "Artworks source or manifest missing ($ArtworksSrc)."
}

# 2. Sync optional local ONNX models + verify SHA-256 against bundle.json
$BundleJsonPath = Join-Path $AssetsDir "bundle.json"
$BundleSrcDir = Join-Path $SourceRepo "catguard_pipeline\bundle"
$modelOk = 0
$modelFail = 0
$modelMissing = 0

if ((Test-Path $BundleSrcDir) -and (Test-Path $BundleJsonPath)) {
    $bundle = Get-Content -Raw $BundleJsonPath | ConvertFrom-Json
    foreach ($name in @("thumbnail_cnn.onnx", "text_encoder.onnx")) {
        $srcModel = Join-Path $BundleSrcDir $name
        $dstModel = Join-Path $ModelsDst $name
        if (-not (Test-Path $srcModel)) {
            Write-Host "ONNX not present locally: $name"
            $modelMissing++
            continue
        }
        if (-not (Test-Path $dstModel) -or ((Get-Item $dstModel).Length -ne (Get-Item $srcModel).Length)) {
            Copy-Item $srcModel $dstModel -Force
        }
        $expected = $bundle.files.$name
        if ($expected) {
            $actual = (Get-FileHash -Algorithm SHA256 $dstModel).Hash.ToLowerInvariant()
            if ($actual -eq $expected.ToLowerInvariant()) {
                Write-Host "ONNX verified: $name ($((Get-Item $dstModel).Length) bytes)"
                $modelOk++
            } else {
                Write-Warning "ONNX SHA-256 mismatch: $name"
                $modelFail++
            }
        } else {
            $modelOk++
        }
    }
    Write-Host "ONNX sync: $modelOk verified, $modelFail failed, $modelMissing missing."
} else {
    Write-Warning "Bundle source or bundle.json missing."
}

if ($audioFail -gt 0 -or $artFail -gt 0 -or $modelFail -gt 0) {
    Write-Error "Asset verification failed."
    exit 1
}
Write-Host "Asset sync complete."

if (-not $NoPack) {
    $PackScript = Join-Path $ScriptDir "pack_assets.ps1"
    if (Test-Path -LiteralPath $PackScript) {
        Write-Host "Updating cloud asset backup via pack_assets.ps1 (pass -NoPack to skip)..."
        try {
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $PackScript
            if ($LASTEXITCODE -ne 0) {
                Write-Warning "pack_assets.ps1 exited with code $LASTEXITCODE (non-fatal; local sync succeeded)."
            }
        } catch {
            Write-Warning "pack_assets.ps1 failed (non-fatal): $($_.Exception.Message)"
        }
    }
}
