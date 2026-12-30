# Android Guardian — Port Progress

Last updated: 2026-12-29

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
| Phase F — Extra Android Challenges | DONE | Added **Cloze/recall quote mode** (`ClozeChallengeHelper.kt` + JVM test + toggle in `ChallengeRunnerScreen`), **`TYPE_STEP_COUNTER` step-gate** (`StepGateManager.kt` + `ACTIVITY_RECOGNITION` + graceful fallback when sensor absent or no events within 3 s), **NFC/QR unlock stub** (`ExternalProofVerifier.kt` + `HmacStubExternalProofVerifier` + JVM test + UI hook), and **opt-in Device Admin uninstall-friction toggle** (`GuardianDeviceAdminReceiver.kt`, `device_admin_policies.xml`, kept **OFF by default** in `OnboardingScreen`). |
| Device Owner Subtask 1 — `DeviceOwnerManager` & Debug Gates | DONE | Added `DeviceOwnerManager.kt` + `DeviceOwnerPolicy` (`setUninstallBlocked`, `DISALLOW_APPS_CONTROL`, CleanBrowsing Private DNS + `DISALLOW_CONFIG_PRIVATE_DNS`, `setPackagesSuspended`, Chrome `URLBlocklist`, `DISALLOW_INSTALL_UNKNOWN_SOURCES`, `DISALLOW_SAFE_BOOT`, opt-in Production Lockdown `DISALLOW_DEBUGGING_FEATURES` / `DISALLOW_FACTORY_RESET` strictly OFF by default, clean `clearDeviceOwnerApp()` exit without `removeActiveAdmin()`), debug-only `android:testOnly="true"` (`src/debug/AndroidManifest.xml`), `BuildConfig.DEBUG` gate on `devSkipEnabled`, and `-t` flag in `scripts/sim_test.ps1`. |
| Device Owner Subtask 2 — `WRITE_SECURE_SETTINGS` Self-Heal & Settings Blocker | DONE | Declared `WRITE_SECURE_SETTINGS` (`tools:ignore="ProtectedPermissions"`), added `AccessibilitySelfHealer.kt` (`mergeEnabledAccessibilityServices`, `attemptSelfHeal`, `isRestrictedSettingsScreen`), scoped `com.android.settings` in `accessibility_service_config.xml` + `GuardianAccessibilityService.kt` to block App Info/Accessibility/Notification Access/Private DNS/Device Admin tampering, and wired self-heal in `onUnbind`, `YouTubeMediaTracker`, and `MainActivity.onResume`. |
| Device Owner Subtask 3 — `OnboardingScreen` Protection Tier UI | DONE | Replaced optional Device Admin switch with **Protection Tier** card (`Standard (Bypassable)` vs `Device Owner (Locked)`), live enforcement checklist, CleanBrowsing Adult/Family mode chips, opt-in Production Lockdown switches (OFF by default), one-tap copy ADB provisioning commands, and challenge-gated Pause & Release Device Owner actions. |
| Device Owner Task 1 — Interrupted State & Manifest Verification | DONE | Inspected `642077d`, `74f4790`, `d2542dc` and committed `DeviceOwnerAndSelfHealTest.kt` + `DeviceOwnerInstrumentedTest.kt`. Verified `verifyNdkMatch` (`29.0.14033849`), `assembleDebug`, `testDebugUnitTest`, debug merged manifest `android:testOnly="true"`, and release merged manifest omits `testOnly`. |
| Device Owner Task 2 — Live Diagnosis, Enforcement Fixes & Self-Heal | DONE | Diagnosed orphaned cold-boot state (`pkg=null`, empty `Enabled Device Admins`, `SecurityException: Admin ... does not exist`), missing `ACTION_DEVICE_OWNER_CHANGED` / boot receiver / `MainActivity.onResume` sync, discarded Private DNS rc, and `ACCESSIBILITY_ENABLED` check gap. Added `GuardianBootReceiver` (`LOCKED_BOOT_COMPLETED`/`BOOT_COMPLETED`/`USER_UNLOCKED`/`MY_PACKAGE_REPLACED`), `ACTION_DEVICE_OWNER_CHANGED`, `DeviceOwnerManager` split-brain check + Private DNS rc logging/retry callback, `OnboardingScreen` DNS status text, `AccessibilitySelfHealer` master-toggle & homepage fix. Verified live on `emulator-5554`: `rc=0 (OK (0))`, `private_dns_mode=hostname`, `private_dns_specifier=adult-filter-dns.cleanbrowsing.org`, `EnforcingAdmin` active (`no_control_apps`, `disallow_config_private_dns`, `no_install_unknown_sources`, `no_safe_boot`, `packageUninstallBlocked`), `no_debugging_features` & `no_factory_reset` OFF, `MY_PACKAGE_REPLACED` receiver fired, `WRITE_SECURE_SETTINGS` self-heal restored `enabled_accessibility_services` + `accessibility_enabled=1`, and Settings tamper guard blocked `ACCESSIBILITY_SETTINGS` & `APPLICATION_DETAILS_SETTINGS` while keeping `SettingsHomepageActivity` open. |
| Device Owner Task 3 — Uninstall Block, Full Tests, Clean Exit & `sim_test.ps1` | DONE | Verified live `adb -e uninstall com.androidguardian` blocked with `Failure [DELETE_FAILED_DEVICE_POLICY_MANAGER]` while Device Owner active. **`testDebugUnitTest`: 15/15 PASSED** (`DeviceOwnerAndSelfHealTest` 6, `ClozeChallengeHelperTest` 2, `ExternalProofVerifierTest` 1, `GuardianPolicyTest` 4, `InnerTubeParserTest` 1, `ReelsScrollTrackerTest` 1). **`connectedDebugAndroidTest`: 6/6 PASSED** (`DeviceOwnerInstrumentedTest` exercised active enforcement `rc=0`, paused enforcement, self-heal, and clean `clearDeviceOwnerApp()` exit with `released=true` and `private_dns_mode=opportunistic`; plus `GuardianBridgeInstrumentedTest` 2 + `OnnxCatGuardInstrumentedTest` 3). `scripts/sim_test.ps1`: **APK `295.51 MB` (`309,865,468 B`)**, `PAGE_SIZE=4096`, **idle PSS `110.61 MB` (`113,267 KB`, RSS `242,436 KB`)**, wake locks system-only (`AudioMix`, `installer:packages`, `*telephony-radio*`, `*launch*`), zero FATAL/ANR & zero `AndroidRuntime:E`, bloat audit PASS, `arm64-v8a` & `x86_64` ELF `LOAD` alignment `0x4000`. |
| Guided Setup Wizard & Tamper Guard Gate | DONE | Added `setupCompleted` + `isTamperGuardActive()` in `GuardianStateStore`, deferred `DISALLOW_APPS_CONTROL` in `DeviceOwnerPolicy` until setup completes, gated Settings tamper blocking and Accessibility self-heal on `isTamperGuardActive()`, added `SetupWizardVerifier` (`isPrivateDnsConfigured`, `evaluate`, `canArmTamperGuard`, `evaluateRuntime`), and redesigned `OnboardingScreen` into a 4-step guided wizard with expandable AOSP/One UI tutorials, direct `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` + App Info fallback for Battery Unrestricted, Private DNS copy/intent fallbacks, and an `Activate Tamper Guard` gate requiring 4/4 verified steps. **`testDebugUnitTest`: 17/17 PASSED** (`DeviceOwnerAndSelfHealTest` 8); **`connectedDebugAndroidTest`: 6/6 PASSED**; verified live on `emulator-5554` that Settings stays accessible during `1/4` setup mode and locks (`ACCESSIBILITY_SETTINGS` & `APPLICATION_DETAILS_SETTINGS` bounced to Launcher while `SettingsHomepageActivity` remains open) once `4/4` verified and `Activate Tamper Guard` tapped. |
| Desktop Guardian v1.0 Port (`exporting.md`) + YouTube Anti-Bypass + Dev Fast Uninstall | DONE | Synced curated v1.0 quote bank (`338` quotes, `Yahweh -> God`, zero Aristotle/women-directed quotes, `quote_explanations.json`, `338` James `.ogg` clips with 84 stale clips pruned, `20` Western WebP artworks). Updated `guardian_core` + `guardian_bridge` (`remove_domain`/`remove_url_path`/`remove_package` = 5 quotes, `YOUTUBE_PROXY_DOMAINS` 49 domains, `YOUTUBE_INFRA_DOMAINS` 11 domains, hidden baseline URL paths, `qotd_quote_json`). Added 6-layer YouTube alternative anti-bypass (`YouTubeAntiBypassDetector` curated + dynamic `queryIntentActivities` + two-tier heuristics with safe shields, `PackageChangeReceiver`, `GuardianDnsVpnService` + `DnsPacketParser` with `onRevoke()` & Private DNS detection, `NetClockGuard` anti-clock-tamper, expanded Accessibility browser/installer/MediaSession enforcement, Device Owner `setPackagesSuspended` + Chrome `URLBlocklist` proxy merge). Added **Quote of the Day** tab (**Radiant Dawn Light `#FBF7EE`**), **Pitch-Black Obsidian `#070708`** Challenge theme with Reckoning Banner & persistent artwork across all steps, `BlocklistScreen` URL-path + 5-quote removal flows, and `BuildConfig.DEBUG`-gated **Fast Uninstall (Skip All Challenges)** button (`OnboardingScreen`). **Rust `cargo test --workspace`: 53/53 PASSED** (47 unit + 6 integration); **`testDebugUnitTest`: 23/23 PASSED**; **`connectedDebugAndroidTest`: 9/9 PASSED** on `Galaxy_S25_FE_API36`; `sim_test.ps1`: **APK `290.61 MB`**, `ZERO FATAL/ANR`, `Bloat audit: PASS`, `arm64-v8a`/`x86_64` `0x4000` alignment. |

## Final Summary (Emulator Verified — Ready for Physical Galaxy S25 FE)
- **What passed & is committed on `main`:**
  - Repo hygiene (`.gitignore`), `PROGRESS.md`, and strictly read-only boundary on `Desktop Guardian`
  - Modular Rust workspace (`rust/guardian_core`, `rust/guardian_bridge`, `rust/uniffi-bindgen`) with `uniffi = "0.28"`
  - `cargo ndk` built `arm64-v8a` (`4.31 MB`, `4,514,616 B`) & `x86_64` (`4.53 MB`, `4,745,072 B`) `.so` libraries using NDK `29.0.14033849`; `llvm-readelf -lW` confirmed all `LOAD` segments aligned to `0x4000` (16 KB)
  - Fixed UniFFI `GuardianBridgeError` field collision (`message` -> `reason`), rebuilt host DLL & regenerated `guardian_bridge.kt`
  - Gradle `9.1.0` wrapper (`android/gradlew`, `android/gradlew.bat`, `android/gradle/wrapper/`) supporting Android Studio JBR 25; `verifyNdkMatch` resolved `29.0.14033849` matching `ANDROID_NDK_HOME`
  - Fixed `ReelsScrollTracker` debounce ordering (`lastScrollAtMs` updated only after duplicate check)
  - **`cargo test --workspace -q`: 48 passed, 0 failed** (42 unit + 6 integration tests)
  - **`assembleDebug` + `testDebugUnitTest`: 17/17 PASSED** (`DeviceOwnerAndSelfHealTest`, `ClozeChallengeHelperTest`, `ExternalProofVerifierTest`, `GuardianPolicyTest`, `InnerTubeParserTest`, `ReelsScrollTrackerTest`)
  - **`connectedDebugAndroidTest` on `Galaxy_S25_FE_API36` (API 36): 6/6 PASSED** (`DeviceOwnerInstrumentedTest` + `GuardianBridgeInstrumentedTest` + `OnnxCatGuardInstrumentedTest`)
  - **ONNX Runtime Mobile (`onnxruntime-android:1.20.0`)** + 7-day SQLite verdict cache (`CatGuardVerdictCache.kt`) + lazy `OnnxCatGuardClassifier.kt` (`Dispatchers.Default`, 2 intra-op / 1 inter-op threads, `unload()` on `onTrimMemory`, fail-safe ALLOW). Live emulator inference on `text_encoder.onnx` (86.80 MB) + `thumbnail_cnn.onnx` (6.06 MB) returned `block=false p=0.0470 (textLogit=-3.269, visLogit=-0.542)`.
  - **Phase F extras:** Cloze/recall mode, `TYPE_STEP_COUNTER` step-gate with graceful fallback, NFC/QR `ExternalProofVerifier` stub, and opt-in Device Admin uninstall-friction toggle (**OFF by default**).
- **Measured Emulator Metrics (`Galaxy_S25_FE_API36`, `scripts/sim_test.ps1`):**
  | Stage | APK Size | `PAGE_SIZE` | Idle PSS | Wake Locks | Logcat | Bloat Audit |
  |---|---|---|---|---|---|---|
  | Step 3 (pre-ORT) | `257.38 MB` (`269,884,013 B`) | `4096` | `110.77 MB` (`113,428 KB`) | System only (none app-held) | ZERO FATAL/ANR | PASS |
  | Step 4 (with ORT 1.20.0) | `293.78 MB` (`308,054,065 B`) | `4096` | `109.31 MB` (`111,932 KB`) | System only (none app-held) | ZERO FATAL/ANR | PASS |
  | Step 5 (final + Phase F) | `294.55 MB` (`308,859,101 B`) | `4096` | `109.58 MB` (`112,208 KB`) | System only (none app-held) | ZERO FATAL/ANR | PASS |
  | Device Owner (final) | `295.51 MB` (`309,865,468 B`) | `4096` | `110.61 MB` (`113,267 KB`) | System only (none app-held) | ZERO FATAL/ANR | PASS |
- **UI Layout Sanity (`uiautomator dump`):** Verified `Overview`, `Blocklist`, `Challenge`, `YT/Reels`, `Setup` tabs, protection status card, YouTube 40m/6h budget card, 1-video override input, blocked apps summary, Reels counter, and CleanBrowsing Private DNS helper render cleanly.
- **Physical Galaxy S25 FE Checklist (DEFERRED):**
  - Developer Options -> USB Debugging
  - Device Owner provisioning (`adb shell pm grant com.androidguardian android.permission.WRITE_SECURE_SETTINGS` + `adb shell dpm set-device-owner com.androidguardian/.service.GuardianDeviceAdminReceiver`; remove Google/Samsung accounts first if provisioning without factory reset; use release build without `android:testOnly="true"`)
  - Verify `GuardianBootReceiver` (`LOCKED_BOOT_COMPLETED` / `BOOT_COMPLETED`) re-applies Device Owner enforcement + Accessibility self-heal after physical device reboot
  - Verify One UI Settings tamper guard strings (`App info`, `Accessibility`, `Notification access`, `Private DNS`, `Device admin apps`) and live `setPackagesSuspended` + Chrome `URLBlocklist` on installed social apps
  - One UI battery sleep / "Never auto sleeping apps"
  - `arm64-v8a` live test & 16 KB page-size runtime check (also test `google_apis_playstore_ps16k/x86_64` AVD if desired)
  - Offline `SpeechRecognizer` (`EXTRA_PREFER_OFFLINE`) accuracy
  - Live Instagram Reels view IDs vs `android/app/src/main/assets/reels_selectors.json`
  - Physical `TYPE_STEP_COUNTER` hardware verification and NFC tag / QR camera reader integration for `ExternalProofVerifier`
