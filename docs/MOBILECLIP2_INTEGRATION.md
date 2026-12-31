# MobileCLIP2-S2 Photo Challenge Plug-In Integration

Android Guardian includes a decoupled, lazy ONNX Runtime Mobile photo verifier (`OnnxMobileClipPhotoVerifier`) ready to run an exported **MobileCLIP2-S2** visual encoder with zero UI or challenge-engine code changes.

---

## 1. Drop-In Asset Folder

Place the exported files in:

```text
android/app/src/main/assets/mobileclip2/
├── mobileclip2_s2_visual.onnx
├── challenge_config.json
└── golden_test_vectors.json        # optional, for on-device parity self-check
```

Note: `android/app/build.gradle.kts` already sets `noCompress += listOf("ogg", "onnx", "webp")` so `.onnx` files can be memory-mapped cleanly, and `.gitignore` already excludes `*.onnx` so large model weights are never accidentally committed.

---

## 2. Expected `challenge_config.json` Contract

`MobileClipConfig.kt` parses `assets/mobileclip2/challenge_config.json` at runtime without hardcoding OpenAI CLIP statistics:

```json
{
  "schema_version": 1,
  "model_info": {
    "model_filename": "mobileclip2_s2_visual.onnx",
    "input_shape": [1, 3, 256, 256],
    "mean": [0.0, 0.0, 0.0],
    "std": [1.0, 1.0, 1.0],
    "output_dim": 512,
    "l2_normalize": true,
    "logit_scale": 100.0
  },
  "preprocessing": {
    "resize_mode": "center_crop",
    "pad_value": 0,
    "apply_clahe": false
  },
  "scoring": {
    "mode": "margin",
    "balanced_threshold": 0.05,
    "high_recall_threshold": 0.02,
    "min_positive_cosine": 0.18
  },
  "shared_distractors": [
    { "name": "blank_wall", "embedding": [/* 512 floats */] },
    { "name": "bedsheet_pillow", "embedding": [/* 512 floats */] }
  ],
  "classes": {
    "bible": {
      "label": "Bible",
      "blended_prototype": [/* 512 floats */],
      "distractors": [
        { "name": "notebook", "embedding": [/* 512 floats */] }
      ]
    },
    "coffee_machine": { "label": "Coffee Machine", "blended_prototype": [/* 512 floats */] },
    "cross": { "label": "Cross", "blended_prototype": [/* 512 floats */] },
    "electric_kettle": { "label": "Electric Kettle", "blended_prototype": [/* 512 floats */] },
    "golden_coin": { "label": "Golden Coin", "blended_prototype": [/* 512 floats */] },
    "kettlebell": { "label": "Kettlebell", "blended_prototype": [/* 512 floats */] },
    "microwave": { "label": "Microwave", "blended_prototype": [/* 512 floats */] },
    "painting": { "label": "Painting (Wanderer above the Sea of Fog)", "blended_prototype": [/* 512 floats */] },
    "me_shirtless": { "label": "Me (Shirtless)", "blended_prototype": [/* 512 floats */] },
    "soap_dispenser": { "label": "Soap Dispenser", "blended_prototype": [/* 512 floats */] },
    "static_bicycle": { "label": "Stationary Exercise Bike", "blended_prototype": [/* 512 floats */] },
    "toothbrush": { "label": "Toothbrush", "blended_prototype": [/* 512 floats */] }
  }
}
```

### Supported Scoring Modes (`scoring.mode`)
- `margin`: `positiveCosine - max(distractorCosines)` (uses `shared_distractors`, per-item `distractors`, and other classes' prototypes)
- `cosine`: `positiveCosine`
- `softmax`: temperature-scaled softmax probability across `[positiveCosine, *distractors]` using `logit_scale`
- `linear_probe`: logistic regression using optional per-class `linear_probe_weights` + `linear_probe_bias`

All modes also enforce `positiveCosine >= min_positive_cosine`.

---

## 3. Kotlin Wiring Summary

- `PhotoChallengeVerifier` (`alarm/challenge/photo/PhotoChallengeModels.kt`): interface decoupled from `AlarmRingingActivity`.
- `OnnxMobileClipPhotoVerifier` (`alarm/challenge/photo/OnnxMobileClipPhotoVerifier.kt`):
  - Returns `VerifierStatus.MODEL_MISSING` until both `challenge_config.json` and the `.onnx` file exist under `assets/mobileclip2/`.
  - While missing in a **release** build, `AlarmRingingActivity` substitutes a harder backup Simon Says round (`4×4`, `7` tiles, `2` rounds) so alarms cannot be silently dismissed.
  - Fixes EXIF orientation (`ExifBitmapHelper.kt`), crops/resizes to `input_shape`, converts RGB pixels to NCHW `(pixel / 255.0 - mean) / std`, and runs ORT lazily on `Dispatchers.Default` (`2` intra-op / `1` inter-op threads, CPU arena disabled, spinning off).
  - Unloads automatically on alarm dismissal, `onTrimMemory`, or after 60s idle.

---

## 4. Golden-Vector Parity Verification (`> 0.999` FP32 Cosine)

Export `assets/mobileclip2/golden_test_vectors.json`:

```json
{
  "min_cosine_similarity": 0.999,
  "samples": [
    {
      "id": "toothbrush_01",
      "item_key": "toothbrush",
      "image_asset": "mobileclip2/golden/toothbrush_01.jpg",
      "expected_embedding": [/* 512 FP32 floats from Python/PyTorch export */]
    }
  ]
}
```

Call `verifier.runGoldenVectorCheck(goldenJson) { assetPath -> decodeAssetBitmap(assetPath) }` inside an instrumented test on device/emulator:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
Set-Location android
.\gradlew.bat connectedDebugAndroidTest --console=plain
```

Verify `report.allPassed == true` and `report.minCosineSimilarity >= 0.999f`.

---

## 5. RAM & APK Size Budget Expectations

- **On-disk ONNX footprint:** MobileCLIP2-S2 visual encoder is typically **~130–145 MB (FP32)** or **~35–50 MB (INT8/FP16)**.
- **Runtime memory:** Because `OnnxMobileClipPhotoVerifier` disables ORT CPU arena pre-allocation, loads only the visual encoder on demand, and calls `unload()` immediately after dismissal, idle PSS stays unaffected (~110–120 MB) when no alarm challenge is active.
