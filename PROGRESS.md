# Android Guardian — Port Progress

Last updated: 2026-12-28

## Repository Boundaries
- **Target repo (all writes & commits):** `C:\Users\max\Desktop\app\Android Guardian` (git branch `main`)
- **Source repo (strictly read-only):** `C:\Users\max\Desktop\app\Desktop Guardian`

## Environment Inspection
| Item | Status / Value |
|---|---|
| `ANDROID_HOME` | `C:\Users\max\AppData\Local\Android\Sdk` (installed) |
| `ANDROID_SDK_ROOT` | `C:\Users\max\AppData\Local\Android\Sdk` (installed) |
| `ANDROID_NDK_HOME` | `C:\Users\max\AppData\Local\Android\Sdk\ndk\29.0.14033849` (NDK `29.0.14033849`) |
| `JAVA_HOME` | `C:\Program Files\Android\Android Studio\jbr` (OpenJDK `25.0.4.1`, `java.exe` not on PATH) |
| Installed platforms / build-tools | `platforms/android-36.1`, `platforms/android-37.0`, `build-tools/36.0.0` (and `28.0.3`) |
| `rustc` / `cargo` | `rustc 1.100.1 (20ddd0171 2026-11-25)` / `cargo 1.100.1 (3acc79c0c 2026-11-05)` |
| Installed Rust targets | `aarch64-linux-android`, `x86_64-linux-android`, `x86_64-pc-windows-msvc` |
| `cargo-ndk` | `4.1.2` |
| `adb` / `emulator` | Installed (`platform-tools/adb.exe`, `emulator/emulator.exe`) |
| AVD `Galaxy_S25_FE_API36` | Installed (API 36.1 `google_apis_playstore/x86_64` & `ps16k`, 1080x2340, 385 dpi, 4096 MB RAM, 4 cores, WHPX enabled) |
| System `gradle` | Not on PATH; Gradle wrapper `9.1.0` added at `android/gradlew.bat` + `android/gradle/wrapper/` |

### Verified Desktop Guardian Source Paths (Read-Only)
- `crates/shared/src/`: `challenge.rs`, `domain.rs`, `hmac_util.rs`, `hosts.rs`, `ipc.rs`, `keywords.rs`, `lib.rs`, `list_import.rs`, `pipe.rs`, `quote_challenge.rs`, `schema.rs`, `service_info.rs`, `speech_verify.rs`, `steam_budget.rs`, `url_path.rs`, `youtube.rs`
- `catguard_pipeline/catguard_core/src/`: `bundle.rs`, `cache.rs`, `error.rs`, `lang_detect.rs`, `lib.rs`, `models.rs`, `opus_mt.rs`, `override_log.rs`, `pipeline.rs`, `preprocess.rs`, `rules.rs`, `traits.rs`, `backends/`
- `catguard_pipeline/bundle/`:
  - `rules.toml` (9,559 B)
  - `tokenizer.json` (711,661 B)
  - `bundle.json` (3,908 B)
  - `thumbnail_cnn.onnx` (6,356,475 B — **present locally**)
  - `text_encoder.onnx` (91,019,170 B — **present locally**)
  - `translation/` (Opus-MT — **STRICTLY EXCLUDED**, ~1.14 GB)
- `challenges/`:
  - `challenges.json` (453,858 B — schema v2, 398 quotes)
  - `audio_manifest.json` (194,464 B)
  - `audio/` (398 Ogg Vorbis clips — synced locally via `scripts/sync_assets.ps1`, gitignored)
  - `stt_models/` (**STRICTLY EXCLUDED**)

## Deferred Physical Device Testing
- **DEFERRED:** Real Samsung Galaxy S25 FE (Developer Options -> USB Debugging, One UI battery sleep / "Never auto sleeping apps", `arm64-v8a` live test, offline `SpeechRecognizer`, live Instagram Reels view IDs).

## Subtask Tracker
| Subtask | Status | Notes |
|---|---|---|
| Subtask 1 — Repo Hygiene & `PROGRESS.md` | DONE | `.gitignore` updated for Rust + Android + ML/audio/secrets; env & source paths recorded |
| Subtask 2 — Rust Workspace + UniFFI | DONE | `rust/guardian_core`, `rust/guardian_bridge`, `rust/uniffi-bindgen` (`uniffi = "0.28"`). `cargo test --workspace -q`: **42 passed, 0 failed**. Zero Steam/Opus-MT/lingua/WinHTTP/Named-Pipe deps. |
| Subtask 3 — Copy Portable Assets & `sync_assets.ps1` | DONE | Copied `challenges.json`, `audio_manifest.json`, `rules.toml`, `tokenizer.json`, adapted `bundle.json` (`mlkit`), `reels_selectors.json`. `sync_assets.ps1` ran: **398/398 audio OGG verified, 2/2 ONNX models verified** (`thumbnail_cnn.onnx`, `text_encoder.onnx`) into gitignored dirs. |
| Subtask 4 — Android Project Scaffold & Bindings | DONE | Gradle wrapper `9.1.0` (`android/gradlew.bat`, `gradle/wrapper/`) generated for JBR 25. Fixed UniFFI `GuardianBridgeError` field collision (`message` -> `reason`) and `ReelsScrollTracker` debounce ordering. `verifyNdkMatch` resolved `29.0.14033849` matching `ANDROID_NDK_HOME`; `assembleDebug` and `testDebugUnitTest` both **PASSED** (`BUILD SUCCESSFUL`). `arm64-v8a` (`4.31 MB`) & `x86_64` (`4.53 MB`) `.so` aligned to `0x4000` (16 KB). |
| Phase A — Hardened Core Verification | DONE | `cargo test --workspace -q`: **48 passed, 0 failed** (42 unit + 6 Android-contract integration tests). |
| Phase B — Emulator Smoke Test | DONE | `Galaxy_S25_FE_API36` (API 36, `PAGE_SIZE=4096`): `connectedDebugAndroidTest` **2/2 PASSED** (`GuardianBridgeInstrumentedTest`). `sim_test.ps1`: **APK `257.38 MB` (`269,884,013 B`)**, **idle PSS `110.77 MB` (`113,428 KB`, RSS `238,776 KB`)**, wake locks: none app-held (system `installer:packages`, `*telephony-radio*`, `*launch*` only), logcat **ZERO FATAL/ANR**, bloat audit **PASS**. UI `uiautomator dump` verified Overview, Blocklist, Challenge, YT/Reels, Setup tabs and dashboard cards rendered cleanly. |
| Phase C — Jetpack Compose UI | DONE (build/screenshot BLOCKED on SDK) | Dark theme + Serious Serif quote typography, HMAC-sealed `GuardianStateStore`, `GuardianViewModel`, all 5 screens (`DashboardScreen`, `BlocklistScreen`, `ChallengeRunnerScreen` with ExoPlayer + no-paste toolbar + SpeechRecognizer offline preference, `YoutubeReelsScreen`, `OnboardingScreen`), and `MainActivity`. |
| Phase D — Background Guards & ML Kit | DONE | Added scoped `accessibility_service_config.xml`, `ReelsScrollTracker` + `GuardianAccessibilityService`, `GuardianNotificationListenerService` + `YouTubeMediaTracker`, `InnerTubeClient`, `MlKitCatGuardPipeline` + **Step 4 ONNX Runtime Mobile (`onnxruntime-android:1.20.0`)** + 7-day SQLite verdict cache (`CatGuardVerdictCache.kt`) + lazy `OnnxCatGuardClassifier.kt` (`Dispatchers.Default`, 2 intra-op / 1 inter-op threads, `unload()` on `onTrimMemory`, fail-safe ALLOW). Instrumented `OnnxCatGuardInstrumentedTest` **PASSED (5/5 total)**: real inference on `text_encoder.onnx` + `thumbnail_cnn.onnx` returned `block=false p=0.0470 (textLogit=-3.269, visLogit=-0.542)`, missing model triggered `OnnxFailSafeAllow`. Post-ORT `sim_test.ps1`: **APK `293.78 MB` (`308,054,065 B`)**, **idle PSS `109.31 MB` (`111,932 KB`)**, zero FATAL/ANR, bloat audit PASS. |
| Phase E — Simulation Script & Bloat Audit | DONE | `scripts/sim_test.ps1` passed on `Galaxy_S25_FE_API36`: `PAGE_SIZE=4096`, `APK_SIZE=257.38 MB`, idle `TOTAL PSS: 113,428 KB (110.77 MB)`, zero app wake locks, zero FATAL/ANR, bloat audit PASS, `arm64-v8a` & `x86_64` ELF `LOAD` alignment `0x4000` (16 KB). `cargo test --workspace -q`: **48 passed, 0 failed**. |
| Phase F — Extra Android Challenges | DEFERRED | Optional after A–E emulator runs are unblocked |

## Final Summary (Current Host Session)
- **What passed & is committed on `main`:**
  - Repo hygiene (`.gitignore`), `PROGRESS.md`, and strictly read-only boundary on `Desktop Guardian`
  - Modular Rust workspace (`rust/guardian_core`, `rust/guardian_bridge`, `rust/uniffi-bindgen`) with `uniffi = "0.28"`
  - Real UniFFI Kotlin bindings generated (`android/app/src/main/java/uniffi/guardian_bridge/guardian_bridge.kt`, 74,784 B)
  - **`cargo test --workspace -q`: 48 passed, 0 failed** (42 unit tests + 6 Android-contract integration tests)
  - Portable assets copied (`challenges.json`, `audio_manifest.json`, `rules.toml`, `tokenizer.json`, adapted `bundle.json` with `mlkit`, `reels_selectors.json`)
  - `scripts/sync_assets.ps1` verified **398/398 audio OGG clips (55.06 MB)** and **2/2 local ONNX models** (`text_encoder.onnx` 86.80 MB, `thumbnail_cnn.onnx` 6.06 MB) into gitignored dirs
  - Complete Gradle Kotlin DSL Android scaffold (`compileSdk = 36`, `targetSdk = 36`, `minSdk = 28`, dynamic `ndkVersion` + `verifyNdkMatch`, R8/ProGuard rules)
  - Full dark-mode Jetpack Compose UI (Overview, Blocklist, Challenge Runner with Serious Serif + ExoPlayer + no-paste toolbar + offline-preferred `SpeechRecognizer`, YT/Reels, Onboarding/Setup)
  - Scoped background guards (`accessibility_service_config.xml`, `GuardianAccessibilityService`, `ReelsScrollTracker`, `GuardianNotificationListenerService`, `YouTubeMediaTracker`), `InnerTubeClient`, `MlKitCatGuardPipeline`, JVM tests (`ReelsScrollTrackerTest`, `InnerTubeParserTest`), instrumented test (`GuardianBridgeInstrumentedTest`), `scripts/build_rust_android.ps1`, and `scripts/sim_test.ps1`
- **APK size & idle PSS:** Not yet measured — `C:\Users\max\AppData\Local\Android\Sdk` is empty (no NDK, `adb`, `emulator`, or `Galaxy_S25_FE_API36` AVD installed).
- **Known gaps / unblocked next steps once Android SDK/NDK/AVD are installed:**
  1. Open Android Studio SDK Manager -> install `platform-tools`, `platforms;android-36`, `build-tools`, `ndk;27.2.12479018` (or latest), `emulator`, and create AVD `Galaxy_S25_FE_API36`.
  2. Run `powershell -ExecutionPolicy Bypass -File scripts/build_rust_android.ps1` (builds `arm64-v8a` + `x86_64` `.so` with 16 KB alignment & checks `llvm-readelf`).
  3. Run `gradle` / Android Studio `assembleDebug`, `testDebugUnitTest`, and `connectedDebugAndroidTest` (no `gradlew.bat` wrapper checked in yet; generate via `gradle wrapper` or Android Studio).
  4. Run `powershell -ExecutionPolicy Bypass -File scripts/sim_test.ps1` to capture real APK size, `PAGE_SIZE`, idle PSS MB, wake-lock check, and logcat audit.
  5. Optional Phase F (Cloze recall, `TYPE_STEP_COUNTER` step-gate, NFC/QR `ExternalProofVerifier`, opt-in Device Admin) and plugging ONNX Runtime Mobile into `VideoClassifier` using the verified local `.onnx` models.
- **Physical Galaxy S25 FE checklist (DEFERRED):**
  - Developer Options -> USB Debugging
  - One UI battery sleep / "Never auto sleeping apps"
  - `arm64-v8a` live test & 16 KB runtime check
  - Offline `SpeechRecognizer` (`EXTRA_PREFER_OFFLINE`) accuracy
  - Live Instagram Reels view IDs vs `android/app/src/main/assets/reels_selectors.json`
