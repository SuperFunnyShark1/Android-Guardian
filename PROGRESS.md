# Android Guardian — Port Progress

Last updated: 2026-12-28

## Repository Boundaries
- **Target repo (all writes & commits):** `C:\Users\max\Desktop\app\Android Guardian` (git branch `main`)
- **Source repo (strictly read-only):** `C:\Users\max\Desktop\app\Desktop Guardian`

## Environment Inspection
| Item | Status / Value |
|---|---|
| `ANDROID_HOME` | `C:\Users\max\AppData\Local\Android\Sdk` (directory exists, **EMPTY — 0 items**) |
| `ANDROID_SDK_ROOT` | `C:\Users\max\AppData\Local\Android\Sdk` (same empty directory) |
| `ANDROID_NDK_HOME` | Unset; no `<Sdk>\ndk\` folder installed |
| `JAVA_HOME` | `C:\Program Files\Android\Android Studio\jbr` (OpenJDK `25.0.4.1`, `java.exe` not on PATH) |
| `rustc` / `cargo` | `rustc 1.100.1 (20ddd0171 2026-11-25)` / `cargo 1.100.1 (3acc79c0c 2026-11-05)` |
| Installed Rust targets | `aarch64-linux-android`, `x86_64-linux-android`, `x86_64-pc-windows-msvc` |
| `cargo-ndk` | `4.1.2` |
| `adb` / `emulator` | **NOT INSTALLED** (empty Android SDK) |
| AVD `Galaxy_S25_FE_API36` | **NOT INSTALLED** (no `.android\avd\` directory) |
| `emulator -accel-check` | **BLOCKED** (emulator binary missing) |
| System `gradle` | Not on PATH; Gradle wrapper properties will be checked/added in Subtask 4 |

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
| Subtask 4 — Android Project Scaffold & Bindings | DONE (Gradle/NDK build BLOCKED) | Created Gradle Kotlin DSL project (`compileSdk = 36`, `targetSdk = 36`, `minSdk = 28`), `libs.versions.toml`, dynamic `ndkVersion` + `verifyNdkMatch`, `proguard-rules.pro`, `scripts/build_rust_android.ps1`, and generated real UniFFI Kotlin bindings (`guardian_bridge.kt`, 74,784 B). `cargo ndk` & `gradlew assembleDebug` are **BLOCKED** until Android SDK/NDK is installed. |
| Phase A — Hardened Core Verification | DONE | `cargo test --workspace -q`: **48 passed, 0 failed** (42 unit + 6 Android-contract integration tests). |
| Phase B — Emulator Smoke Test | BLOCKED | Added `GuardianBridgeInstrumentedTest.kt` ready for `Galaxy_S25_FE_API36`; execution blocked because `C:\Users\max\AppData\Local\Android\Sdk` is empty (`adb`/`emulator`/NDK/API 36 image not installed). |
| Phase C — Jetpack Compose UI | DONE (build/screenshot BLOCKED on SDK) | Dark theme + Serious Serif quote typography, HMAC-sealed `GuardianStateStore`, `GuardianViewModel`, all 5 screens (`DashboardScreen`, `BlocklistScreen`, `ChallengeRunnerScreen` with ExoPlayer + no-paste toolbar + SpeechRecognizer offline preference, `YoutubeReelsScreen`, `OnboardingScreen`), and `MainActivity`. |
| Phase D — Background Guards & ML Kit | DONE (Gradle test BLOCKED on SDK) | Added scoped `accessibility_service_config.xml`, `ReelsScrollTracker` + `GuardianAccessibilityService`, `GuardianNotificationListenerService` + `YouTubeMediaTracker`, `InnerTubeClient`, `MlKitCatGuardPipeline`, plus JVM tests `ReelsScrollTrackerTest` & `InnerTubeParserTest`. |
| Phase E — Simulation Script & Bloat Audit | IN_PROGRESS | Next atomic step |
| Phase F — Extra Android Challenges | PENDING | Optional after A–E |

## Next Atomic Step
Create `rust/` workspace (`guardian_core`, `guardian_bridge`, `uniffi-bindgen`) with mutually compatible `uniffi = "0.28"` and port all clean platform-agnostic modules from `Desktop Guardian`.
