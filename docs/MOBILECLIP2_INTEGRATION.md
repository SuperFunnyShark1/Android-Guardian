# MobileCLIP2-S2 Photo Challenge Integration

Android Guardian includes a decoupled, lazy ONNX Runtime Mobile (`onnxruntime-android:1.23.2`) photo verifier (`OnnxMobileClipPhotoVerifier`) running the exported **MobileCLIP2-S2** (`fastvit_mci2`, `dfndr2b`, reparameterized opset 17) visual encoder.

---

## 1. Asset Bundle Layout

Placed in `android/app/src/main/assets/mobileclip2/`:

```text
android/app/src/main/assets/mobileclip2/
├── mobileclip2_s2_visual_int8_dynamic.onnx  # 115.79 MB (gitignored; MatMul+Gemm dynamic INT8)
├── challenge_config.json                    # 1.14 MB (tracked; v1.0.0 prompts/embeddings/thresholds)
└── golden_test_vectors.json                 # 37.7 KB (gitignored; optional parity self-check)
```

For `androidTest` parity verification only (never packaged into `app-debug.apk` or `app-release.apk`), the 3 golden reference JPEGs are placed in gitignored `android/app/src/androidTest/assets/mobileclip2/golden/`:
- `20261230_200806.jpg` (`coffee_machine`, EXIF Orientation `6`)
- `20261230_204510.jpg` (`painting`, EXIF Orientation `6`)
- `20261230_200432.jpg` (`toothbrush`, EXIF Orientation `3`)

`mobileclip2_s2_visual_fp32.onnx` (136.42 MB) is **not** shipped inside the app APK; it serves only as the desktop/local FP32 reference for golden test vectors and physical ARM64 A/B benchmarking.

`android/app/build.gradle.kts` sets `noCompress += listOf("ogg", "onnx", "webp")`, and `.gitignore` excludes `android/app/src/main/assets/mobileclip2/*.onnx`, `golden_test_vectors.json`, `golden/`, and `android/app/src/androidTest/assets/mobileclip2/`.

---

## 2. Shipped `challenge_config.json` Contract (`schema_version = "1.0.0"`)

`MobileClipConfig.kt` parses `assets/mobileclip2/challenge_config.json` at runtime (while remaining backward compatible with legacy v1 object schemas):

- `model_info`:
  - `recommended_onnx_file`: `"mobileclip2_s2_visual_int8_dynamic.onnx"`
  - `input_name`: `"image"`, `output_name`: `"image_features"`
  - `input_shape`: `[1, 3, 256, 256]`, `input_dtype`: `"float32"`, `layout`: `"NCHW"`, `color_order`: `"RGB"`
  - `mean`: `[0.0, 0.0, 0.0]`, `std`: `[1.0, 1.0, 1.0]` (`[0.0, 1.0]` normalized pixel range — **NOT** OpenAI CLIP stats)
  - `embed_dim`: `512`, `l2_normalize`: `true`, `logit_scale`: `55.869911`
- `preprocessing` & `tta`:
  - `apply_exif_transpose`: `true`
  - `classical_cv_filter`: `"raw"` (`applyClahe = false`)
  - `framing_mode` / `tta.mode`: `"tta_3crop_lb_center_zoom"` (`num_views = 3`, `"aggregation": "mean_then_l2_normalize"`)
  - Single-view fallbacks (`squash_256`, `letterbox_256`, `center_crop_256`, `tta_2crop_lb_center`) are also supported via config.
- `scoring`:
  - `default_embedding_mode`: `"text_only"` (`TextOnly_CalClean`, lowest external hard-negative FPR `16.0%` vs `20.6%` for hybrid)
  - `alternative_embedding_mode`: `"hybrid_prototype"` (`hybrid_alpha = 0.5`, selectable programmatically via `embeddingModeOverride`)
  - `scoring_rule`: `"margin_plus_1.0cos"`:
    $$\text{score}_c(e) = \big(\langle e, w_c \rangle - \max(\max_{j \neq c}\langle e, w_j \rangle,\; \max_s \langle e, d^{\text{shared}}_s \rangle,\; \max_i \langle e, d^{\text{item}}_{c,i} \rangle)\big) + \langle e, w_c \rangle$$
- `shared_distractors`: `{ "prompts": [...], "embeddings": [[512 floats], ...] }` (7 shared generic distractors).
- `classes`: array of 12 items (`bible`, `coffee_machine`, `cross`, `electric_kettle`, `golden_coin`, `kettlebell`, `microwave`, `painting`, `me_shirtless`, `soap_dispenser`, `static_bicycle`, `toothbrush`), each containing `text_embedding`, `image_prototype_embedding`, `hybrid_prototype_embedding`, `item_distractor_prompts` / `item_distractor_embeddings`, `linear_probe` (`recommended = false`), and `thresholds.{text_only, hybrid_prototype}.{balanced, high_recall, raw_cosine_gate}`.

---

## 3. Kotlin Runtime & Memory-Safe Loading Details

- **`ExifBitmapHelper.kt`**:
  - Decodes with `inScaled = false` and default color space (`inPreferredColorSpace = null`) so Samsung `DCI-P3 D65` JPEGs preserve exact raw RGB channels matching Pillow `ImageOps.exif_transpose`.
  - Handles all EXIF orientations (including `6` = 90° CW and `3` = 180°) via `decodeAndRotateFile` / `decodeAndRotateBytes`, plus `decodeImageProxy` which applies EXIF OR `imageInfo.rotationDegrees` (never double-rotating).
  - `AlarmRingingActivity.kt` configures `ImageCapture.Builder().setTargetRotation(...)`, decodes on `Dispatchers.IO`, and deletes `alarm_photo_capture.jpg` immediately after decoding.
- **`MobileClipImageOps.kt`**:
  - Pure-Kotlin separable anti-aliased bilinear (triangle/tent) resampler matching Pillow's `Image.Resampling.BILINEAR` filter (`filterscale = max(scale, 1.0)`). Avoids single-step `Canvas.drawBitmap` downscaling aliasing (`0.9657` min cosine vs `0.9983` with tent resampling).
  - Builds the 3 `256x256` views for `tta_3crop_lb_center_zoom`:
    1. `letterboxSquare` (aspect-preserving scale to `256`, padded with the mean RGB of the resized image)
    2. `resizeShortestAndCenterCrop` (shortest side -> `256`, center crop `256x256`)
    3. `centerZoomCrop(0.75)` (center `75%` crop -> shortest side -> `256`, center crop `256x256`)
- **`OnnxMobileClipPhotoVerifier.kt`**:
  - Stream-copies `.onnx` using a 64 KB buffer (zero 116 MB JVM `ByteArray` allocation) to Device-Protected `filesDir/mobileclip2/`, guarded by filename, asset byte size, APK `lastUpdateTime`, and SHA-256 sidecar (`.meta`), pruning any stale models and legacy `cacheDir/mobileclip2/`.
  - Passes the extracted file path directly to `OrtEnvironment.createSession(path, opts)` lazily on `Dispatchers.Default` with `setCPUArenaAllocator(false)`, `2` intra-op / `1` inter-op threads, `session.intra_op.allow_spinning = "0"`, `OptLevel.ALL_OPT`.
  - Unloads automatically on alarm dismissal/snooze/force-stop (`AlarmRingingService`), `AlarmRingingActivity.onTrimMemory` / `onDestroy`, `GuardianRepository.trimMemory`, or after 60s idle.
  - Does not modify `OnnxCatGuardClassifier`.

---

## 4. Emulator Parity, Alignment & Memory Measurements (`Galaxy_S25_FE_PlayStore`, API 36, `x86_64`)

- **ORT Version & 16 KB Alignment:** Upgraded `onnxruntime-android` from `1.20.0` (where `libonnxruntime4j_jni.so` was `0x1000`-aligned) to **`1.23.2`**. Verified `llvm-readelf -lW` `LOAD` alignment = **`0x4000` (16 KB)** on `libguardian_bridge.so`, `libonnxruntime.so`, and `libonnxruntime4j_jni.so` for both `arm64-v8a` and `x86_64`.
- **Unit Tests:** `testDebugUnitTest` **70/70 PASSED** (6/6 in `MobileClipConfigAndScoringTest`).
- **Instrumented Tests:** `connectedDebugAndroidTest` **17/17 PASSED** (including `OnnxCatGuardInstrumentedTest` `p=0.04703756` and `MobileClipPhotoVerifierInstrumentedTest`):
  - `easy_exif6` (`coffee_machine`, `20261230_200806.jpg`, EXIF `6`): `cosVsFp32 = 0.998593` (Python ORT INT8 `0.999335`, delta `-0.000742`), `score = 0.3668`, `balMatch = true`, `hrMatch = true`, **`499 ms`** (3-crop)
  - `medium_glare` (`painting`, `20261230_204510.jpg`, EXIF `6`): `cosVsFp32 = 0.998506` (Python ORT INT8 `0.999266`, delta `-0.000760`), `score = 0.6031`, `balMatch = true`, `hrMatch = true`, **`430 ms`** (3-crop)
  - `hard_dark_or_rot180` (`toothbrush`, `20261230_200432.jpg`, EXIF `3`): `cosVsFp32 = 0.998280` (Python ORT INT8 `0.999391`, delta `-0.001111`), `score = 0.3943`, `balMatch = true`, `hrMatch = true`, **`419 ms`** (3-crop)
  - `AlarmRingingActivity` photo challenge UI smoke check verified `READY` status (no `MODEL_MISSING`), `1:1` square guide box (`Rect(152, 846 - 929, 1623)`), CameraX capture, and live ONNX `Verify Photo` feedback.
- **`sim_test.ps1`:**
  - Debug APK size: **`403.49 MB` (`423,092,451 bytes`)**
  - Settled idle PSS (after Home + 12s): **`99.40 MB` (`101,781 KB`, RSS `212,352 KB`)** (`93.92 MB` / `96,178 KB` post-`TRIM_MEMORY_BACKGROUND`); immediate t=5s post-launch foreground reading was `283,377 KB` (`276.74 MB`) before Compose/JIT settle
  - Active Power Wake Locks: **`size=0`**; logcat: **ZERO FATAL/ANR**; bloat audit: **PASS**.
