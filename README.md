# Android Guardian

**Android Guardian** is a privacy-first, offline-capable digital self-control and accountability companion for Android (`minSdk 28`, `targetSdk 36`). All policy enforcement, quote challenges, URL/domain matching, and multimodal YouTube classification run locally on-device via a shared **Rust core (`guardian_core` + UniFFI)**, **ONNX Runtime Mobile**, **ML Kit**, and Android **Accessibility / Notification / Device Owner** guards.

---

## Quick Install & Setup (Windows `.bat` Scripts)

The fastest way to install and configure Android Guardian on your physical Android phone is via the two `.bat` launchers in the project root (connect your phone via USB with **USB Debugging** enabled in Developer Options):

### 1. `Install_to_Phone.bat` — Build, Install & Auto-Configure Setup
Double-click **`Install_to_Phone.bat`** (runs [`scripts/install_to_phone.ps1`](scripts/install_to_phone.ps1)):
- **Choose your build version**:
  1. **Real User Version (`Release`)** — Production deployment build with R8 minification and **every developer/test button removed**.
  2. **Developer Version (`Debug`)** — Includes `DEV` skip, simulation, and fast-uninstall testing buttons.
- **Auto-detects your physical USB phone** (ignoring Android emulators) and installs the APK.
- **Auto-restores missing gitignored assets** (`.onnx` models, `.ogg` quote clips) via `scripts/restore_assets.ps1` before building (pass `-SkipRestoreAssets` to skip), and warns clearly if JDK 17+, Android NDK `29.x`, Rust Android targets, or `cargo-ndk` are missing.
- **Checks the signing key:** every build is signed with one permanent key shared by all your PCs, so updates install over the existing app. If the key is missing, the script runs `scripts/restore_keystore.ps1`. It refuses to install an APK signed with any other key. See [Signing Key](#signing-key).
- **Automatically completes Setup Steps 1–4 & permissions over USB**:
  - **Step 1:** Enables the Accessibility Service (preserving any existing accessibility services)
  - **Step 2:** Grants Notification Access (`GuardianNotificationListenerService`)
  - **Step 3:** Whitelists Battery Unrestricted (`deviceidle` + `RUN_ANY_IN_BACKGROUND`)
  - **Step 4:** Sets Private DNS to CleanBrowsing Adult Filter (`adult-filter-dns.cleanbrowsing.org`)
  - **Permissions:** Grants `WRITE_SECURE_SETTINGS` (Accessibility Self-Heal), Microphone, Camera, Notifications, and Activity Recognition
- **Remaining on-phone taps** (Android/Samsung do not allow ADB to tap these silently):
  - Open the **Setup** tab → tap **Activate Tamper Guard** when ready.
  - **Step 5 (Offline Speech):** Tap **Download Offline English Model** (or open Voice Input settings) if not already installed.

### 2. `ADB_Provisioning.bat` — Optional OS-Level Protection & Self-Heal
Double-click **`ADB_Provisioning.bat`** (runs [`scripts/adb_provisioning.ps1`](scripts/adb_provisioning.ps1)) with your phone connected over USB to view live provisioning status and run:
1. **Grant `WRITE_SECURE_SETTINGS`** — Enables Accessibility Self-Heal so Guardian automatically restores its Accessibility Service if Android/One UI turns it off (safe, no account removal needed).
2. **Set Device Owner** *(Optional — maximum tamper resistance)* — Locks uninstall, OS-suspends blocked apps, locks Private DNS, blocks Safe Boot/sideloading, and enforces Chrome's `URLBlocklist`. Temporarily remove Google/Samsung accounts from phone Settings before running, then sign back in afterward.
3. **Debug Recovery Only (`remove-active-admin`)** — Removes active Device Admin/Owner on Debug (`testOnly`) builds.

---

## Key Features

- **Permanent & Custom App/Domain/URL-Path Blocking & Instagram Keyword/Profile Guard**
  - Permanently locks 14 core distraction and NSFW-hosting platforms (TikTok Global & Asia, X/Twitter, Reddit, 9GAG, Patreon, Tumblr, Bluesky, Pixiv, DeviantArt, Imgur, iFunny, VK, FetLife), blocks **Telegram** (`org.telegram.messenger`) by default while allowing challenge-gated removal, and supports custom package IDs, domains, and granular URL paths (e.g., `host.com/path`).
  - Keeps the blocked apps list collapsed behind a toggle button inside **Blocklist** until expanded, and includes a dedicated **Configure Instagram Blocking** sub-section inside **Blocklist** to block search words (with case, separator, and stretched-letter derivatives without over-blocking unrelated words) and Instagram profiles by fully closing Instagram and evicting it from Recents.
  - Removing custom blocked apps (including Telegram), domains, URL paths, or Instagram search words/profiles requires completing a **5-quote challenge**.
  - Blocks **pornography** (not mature topics in general) in the browser with a bundled index of about **630,000** known domains (`assets/adult_domains.bin`), porn-only TLDs (`.xxx`, `.porn`, …), and explicit terms in the hostname, which catches new and mirror sites no list has yet. Dating, gore, adult-shop, news and sex-education sites that the source lists also carry are removed through `scripts/adult_blocklist_exclude.txt`. This runs alongside the CleanBrowsing DNS filter, is never paused, and is not user-editable. If a blocked page comes back when the browser is reopened, it is covered by a safe page so the browser stays usable.
  - **Hide forever:** when adding a website you can hide it, so it stays blocked but never appears in the list and cannot be removed from the app.
  - Blocks web searches for viewing Instagram outside the app ("see instagram stories", "instagram story viewer", "see instagram profile") in browsers, the Google app and home-screen search bars. Searching just "instagram" or "instagram login" still works.
  - Enforces browser URL rules via Accessibility inspection, optional local DNS-only VPN sinkhole (`GuardianDnsVpnService`), and Chrome managed `URLBlocklist` under Device Owner.
- **YouTube AI Guard (CatGuard) & 40m / 6h Rolling Budget**
  - Tracks foreground and background YouTube playback via `MediaSessionManager` (`GuardianNotificationListenerService`) without wake locks.
  - Classifies each video locally in stages:
    1. In-memory LRU + 7-day SQLite verdict cache (`CatGuardVerdictCache`)
    2. ML Kit Language Identification & lazy Spanish-to-English translation
    3. Rust Tier-1 allowlist rules (`rules.toml`), channel overrides, and language allowlists (`it`)
    4. Lazy **ONNX Runtime Mobile** multimodal classification (`text_encoder.onnx` + `thumbnail_cnn.onnx`, fail-safe **ALLOW** on load/inference errors)
  - Counts only **unproductive** videos toward a **40-minute / 6-hour** rolling budget, with one **single-video override** on a **4-day cooldown**.
- **6-Layer YouTube Alternative Anti-Bypass**
  - Detects and blocks patched/alternative clients (ReVanced, Vanced, NewPipe, LibreTube, Grayjay, SmartTube, MicroG/GmsCore), dynamic YouTube `ACTION_VIEW` handlers, `49` Invidious/Piped/downloader proxy domains, extension settings tampering, and wall-clock tampering (`NetClockGuard`).
- **Fixed Instagram Reels Limit**
  - Hard-enforces **22 Reels per 6-hour rolling window** via debounced Accessibility view tracking (`assets/reels_selectors.json`).
- **Serious Serif Quote Challenges & Quote of the Day**
  - **338** curated quotes across Bible, Stoic, Dostoevsky, and Western Classic categories (`challenges.json`, `quote_explanations.json`), paired with **338** Ogg Vorbis audio readings and **20** public-domain Western WebP artworks (`artworks_manifest.json`).
  - Multi-step challenge verification: audio playback, no-paste segment typing with typo tolerance, Cloze recall practice, offline-preferred `SpeechRecognizer` verification, optional `TYPE_STEP_COUNTER` step-gate, and HMAC external NFC/QR proof hooks.
  - **Quote of the Day** tab with daily cycling, commentary toggle, audio playback, and *Carry Into Today* commitment.
- **Guided Setup Wizard & Device Owner Mode**
  - Guides through core Steps 1–4 (Accessibility, Notification Access, Unrestricted Battery, and CleanBrowsing Adult Filter Private DNS `adult-filter-dns.cleanbrowsing.org`), keeping Settings tamper blocking disarmed until Steps 1–4 are verified, plus Step 5 (in-app Offline Speech Recognition / English voice model download).
  - Supports **Device Owner** enforcement (`GuardianDeviceAdminReceiver` + `DeviceOwnerManager`) for uninstall blocking, OS app suspension, locked Private DNS, `WRITE_SECURE_SETTINGS` Accessibility self-heal (`GuardianBootReceiver`), and clean challenge-gated exit via `clearDeviceOwnerApp()`.
- **Animated Seasonal Themes, Satoshi Typography & Readability**
  - Styled with the **Satoshi** geometric sans-serif typeface (`res/font/satoshi_*.ttf`), pure white outlined screen titles (`OutlinedGuardianText`), and crisp drop-shadowed white typography over animated transparent backgrounds (while Quote passages keep serious serif typography).
  - **Auto (Seasonal)** activates **Halloween** (crimson-violet & pumpkin palette, crescent moon, gliding bats, rising embers, and spooky chime SFX) in **October**, **Christmas** (pine evergreen, Santa crimson & gold palette, falling 6-point snowflakes, twinkling string lights, and sleigh-bell SFX) in **December**, and a **Starry Night** sky (twinkling stars, shooting star, and crystalline harp SFX) in other months.
  - Compact theme selector pill on Overview & Setup lets you switch between **Auto (Seasonal)**, **Default**, **Christmas**, and **Halloween**, and toggle **Theme Sounds** on/off.
  - **Quote of the Day** (`Daily`), **Challenge**, and **Alarm Ringing / Alarm Challenge** screens stay strictly serious and unadorned — never overridden by seasonal colors, animations, particles, or sound effects.
- **Tamper-Resistant Guardian Alarm, Alarm Challenges & Morning Focus Lock**
  - Supports recurring and one-shot **Default** and **Important (Golden)** alarms with escalating `USAGE_ALARM` audio, Direct-Boot HMAC-sealed persistence (`createDeviceProtectedStorageContext()`), `AlarmManager.setAlarmClock(...)`, and a **20-minute pre-alarm lock window** (`NetClockGuard` + monotonic boot-delta defended).
  - Schedules deduplicated pre-alarm notifications at **24h, 12h, 6h, and 2h** before trigger, and includes a **single-use 10-minute snooze** (`snoozeUsed` persisted across restarts).
  - Enforces two alarm-specific challenges in Pitch-Black Obsidian (`#070708`) with a **5-minute resetting inactivity timer** (resets on every interaction; timeout restores full alarm volume & resets the active challenge step):
    1. **Flashing Grid (Simon Says)**: configurable `3×3` or `4×4` grid, `5–7` tiles, multi-round flow, fresh sequence regeneration on mistake.
    2. **Photo Verification (`MobileCLIP2-S2` plug-in)**: CameraX capture with centered square crop guide, EXIF rotation fix, front/back flip, flash, 12 pre-seeded challenge items, and a decoupled `PhotoChallengeVerifier` (`OnnxMobileClipPhotoVerifier` + `UnconfiguredMobileClipVerifier` with non-bypassable harder backup Simon Says when the ONNX model is not yet installed — see [docs/MOBILECLIP2_INTEGRATION.md](docs/MOBILECLIP2_INTEGRATION.md)).
  - Optional **Galaxy Watch 7 Wear OS Companion (`:wear`) & Smart Wake** (`WearCompanionSleepProvider` + `GalaxyWatchDetector` + Health Connect `READ_SLEEP` fallback): synchronized wrist vibration alarms (`USAGE_ALARM`, escalating `DEFAULT` / strong `IMPORTANT`, optional single-use `Snooze 10m`, no Dismiss button) and live 90-minute pre-alarm deep-sleep proxy monitoring (`LiveSleepProxyEstimator`, batched `TYPE_ACCELEROMETER` + `TYPE_HEART_RATE`, optional Samsung Health Sensor SDK v1.4.1 plug-in) feeding `SmartWakeCoordinator` with 2-minute re-checks, 2-consecutive-read exit certainty, Golden `+10 min` deferral, and `45m / 60m` safety caps (immediately waking on schedule when Watch data is unavailable, off-body, missing permission, or >10 min stale). See [docs/GALAXY_WATCH7_COMPANION.md](docs/GALAXY_WATCH7_COMPANION.md).
  - Software power-off defense (`Lock Task Mode` omitting Global Actions when Device Owner is active + scoped Accessibility `AlarmPowerMenuGuard`) plus Direct Boot auto-relaunch recovery after hardware forced reboots.
  - **Morning Focus Lock (30 min post-wakeup)**: upon alarm dismissal, blocks Instagram & YouTube (plus bypass clients, domains, and Chrome URLs, overriding YouTube's 40m/6h budget and 1-video override) across Accessibility, `MediaSession`, DNS VPN, and Device Owner `setPackagesSuspended`.
  - Declared alarm permissions: `USE_EXACT_ALARM`, `SCHEDULE_EXACT_ALARM`, `USE_FULL_SCREEN_INTENT`, `WAKE_LOCK` (held strictly while actively ringing/challenged), `VIBRATE`, `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `CAMERA`, `BLUETOOTH_CONNECT`, and Health Connect `READ_SLEEP` / `READ_HEALTH_DATA_IN_BACKGROUND`.

---

## Architecture

```mermaid
flowchart TD
    UI["Jetpack Compose UI (MainActivity + 7 Tabs + AlarmRingingActivity)"] --> VM["GuardianViewModel"]
    VM --> Repo["GuardianRepository (CE HMAC + Direct-Boot Alarm Store)"]
    Repo --> Bridge["UniFFI Kotlin Bridge (guardian_bridge)"]
    Bridge --> Core["Rust Core (guardian_core: Alarm Policy, Challenge, Budget, Rules, HMAC)"]
    Repo --> CatGuard["MlKitCatGuardPipeline (LRU + SQLite + ML Kit + Lazy ONNX Runtime)"]
    Repo --> AlarmClip["OnnxMobileClipPhotoVerifier (Lazy MobileCLIP2-S2 Adapter)"]
    AlarmSvc["AlarmScheduler / AlarmRingingService / SmartWake"] --> Repo
    Acc["GuardianAccessibilityService (App/Browser/Reels/Tamper/PowerMenu Guard)"] --> Repo
    Notif["GuardianNotificationListenerService (Adaptive MediaSession Tracker)"] --> Repo
    VPN["GuardianDnsVpnService (Local DNS-Only NXDOMAIN Sinkhole)"] --> Repo
    Admin["DeviceOwnerManager & GuardianBootReceiver (Direct-Boot Recovery)"] --> Repo
```

---

## Repository Structure

```text
.
├── android/                        # Android Gradle app (Kotlin 2.1, Jetpack Compose, AGP 8.9.1)
│   ├── app/src/                    # Phone app (:app)
│   ├── wear-contract/              # Shared Data Layer paths, JSON payloads & LiveSleepProxyEstimator
│   └── wear/                       # Lightweight Wear OS Galaxy Watch 7 companion (:wear)
│       ├── main/
│       │   ├── assets/             # rules.toml, tokenizer.json, challenges.json, manifests
│       │   │                       # (audio/*.ogg, artworks/*.webp, models/*.onnx, mobileclip2/*.onnx gitignored)
│       │   ├── java/com/androidguardian/
│       │   │   ├── alarm/          # Direct-Boot store, Simon Says, CameraX + MobileCLIP2 verifier,
│       │   │   │                   # Galaxy Watch 7 / Health Connect SmartWake, Morning Focus Lock
│       │   │   ├── challenge/      # Cloze recall, step-gate, HMAC external proof stub
│       │   │   ├── data/           # HMAC GuardianStateStore, GuardianRepository, ArtworkGalleryManager
│       │   │   ├── service/        # Accessibility, MediaSession, DNS VPN, Device Owner, Anti-Bypass
│       │   │   ├── ui/             # GuardianViewModel, 7 Compose screens, Themes & GuardianIcons
│       │   │   └── youtube/        # InnerTubeClient, MlKitCatGuardPipeline, OnnxCatGuardClassifier, SQLite cache
│       │   └── jniLibs/            # Compiled arm64-v8a & x86_64 libguardian_bridge.so (gitignored)
│       ├── test/                   # JVM unit tests
│       └── androidTest/            # On-device / emulator instrumented tests
├── rust/
│   ├── guardian_core/              # Platform-agnostic Rust rules, challenges, budget, HMAC, speech verify
│   ├── guardian_bridge/            # UniFFI 0.28 exports compiled to native Android .so + host .dll
│   └── uniffi-bindgen/             # Workspace-scoped Kotlin UniFFI binding generator
└── scripts/
    ├── build_rust_android.ps1      # Builds arm64-v8a + x86_64 .so (16 KB ELF aligned) & regenerates UniFFI KT
    ├── backup_keystore.ps1         # Encrypts & uploads the permanent signing keystore
    ├── restore_keystore.ps1        # Restores & verifies the keystore, creates keystore.properties
    ├── keystore_common.ps1         # Helpers shared by the keystore and install scripts
    ├── sync_assets.ps1             # Syncs & SHA-256 verifies Ogg audio, WebP artworks, and ONNX models
    ├── update_adult_blocklist.ps1  # Downloads the latest adult domain lists & rebuilds adult_domains.bin
    ├── adult_blocklist_exclude.txt # Domains on those lists that are not pornography
    └── sim_test.ps1                # Emulator smoke install, PSS memory, wake lock, bloat & alignment audit
```

---

## Prerequisites & Setup

- **Android Studio / SDK** (API 36 platform, NDK `29.x`, JDK 17+)
- **Rust toolchain** (`cargo`, `rustup` targets `aarch64-linux-android` & `x86_64-linux-android`) and `cargo-ndk`
- **(Optional)** Local asset pack synced into `android/app/src/main/assets/{audio,models,mobileclip2}` via `scripts/sync_assets.ps1` or restored automatically from cloud storage via `scripts/restore_assets.ps1` (large `.onnx` models, `.ogg` clips, `golden_test_vectors.json`, and compiled `.so` artifacts are gitignored; artworks are tracked in git). See [docs/MOBILECLIP2_INTEGRATION.md](docs/MOBILECLIP2_INTEGRATION.md) for `mobileclip2_s2_visual_int8_dynamic.onnx`.

### 1. Sync Large Local Assets (Optional)

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\sync_assets.ps1
# Pass -NoPack to skip automatically updating the cloud asset backup afterward
```

---

## Fresh-PC Restore & Cloud Backups (`rclone`)

Large gitignored ML models and audio clips (`android-guardian-assets.zip` + `.manifest.json`) and whole-repo git history (`android-guardian-repo.bundle` + `.repo-meta.json`) are backed up separately to `gdrive:GuardianAssets` (primary) and `onedrive:GuardianAssets` (latest-only overwrite). See [RESTORE_FROM_ZERO.md](RESTORE_FROM_ZERO.md) for the complete checklist.

1. **Install `rclone` & restore encrypted remote config (one time per PC):**
   ```powershell
   winget install --id Rclone.Rclone -e
   # Download rclone.conf.enc + restore_rclone_conf.ps1 from Google Drive / OneDrive (GuardianAssets)
   powershell -ExecutionPolicy Bypass -File .\restore_rclone_conf.ps1
   ```
2. **Get the code** (clone from GitHub, or restore from `android-guardian-repo.bundle`):
   ```powershell
   git clone https://github.com/SuperFunnyShark1/Android-Guardian.git
   # Offline / bundle alternative:
   # rclone copyto gdrive:GuardianAssets/android-guardian-repo.bundle .\android-guardian-repo.bundle
   # git clone .\android-guardian-repo.bundle Android-Guardian
   ```
3. **Restore assets & install:** Run `Install_to_Phone.bat` (auto-calls `scripts\restore_assets.ps1` when assets are missing; pass `-SkipRestoreAssets` to skip). It also calls `scripts\restore_keystore.ps1` when the signing key is missing. Then complete the remaining manual phone taps (USB Debugging, **Activate Tamper Guard**, **Step 5** offline speech model, and temporary account removal only if setting Device Owner).

**Day-to-day backup commands** (configured via gitignored `backup_config.json`, copied from `backup_config.example.json`):

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\pack_assets.ps1          # pack + upload changed assets (flags: -DryRun, -Force, -SkipUpload)
powershell -ExecutionPolicy Bypass -File .\scripts\restore_assets.ps1       # verify or restore assets (flags: -DryRun, -Force)
powershell -ExecutionPolicy Bypass -File .\scripts\backup_repo.ps1          # create & upload git bundle (flags: -DryRun, -Force, -SkipUpload)
powershell -ExecutionPolicy Bypass -File .\scripts\install_backup_hook.ps1  # optional non-fatal post-commit hook (-Uninstall to remove)
powershell -ExecutionPolicy Bypass -File .\scripts\backup_rclone_conf.ps1   # encrypt & upload rclone.conf.enc (interactive passphrase prompt)
powershell -ExecutionPolicy Bypass -File .\scripts\backup_keystore.ps1      # encrypt & upload the signing keystore (flags: -DryRun, -SkipUpload)
powershell -ExecutionPolicy Bypass -File .\scripts\restore_keystore.ps1     # restore the signing keystore (flags: -DryRun, -Force, -InputPath)
```

### Signing Key

Android only updates an installed app in place when the new APK has the same signing key, and the watch app can only talk to a phone app signed with the same key. Debug and release builds of `:app` and `:wear` therefore all use one permanent key:

| File | Purpose | In Git? |
|---|---|---|
| `%USERPROFILE%\.android\android-guardian-release.jks` | The private key. If it is lost, the app can never be updated in place again. | **Never** |
| `android\keystore.properties` | Keystore location and passwords (template: `android\keystore.properties.example`) | **Never** |
| `android\expected_cert_sha256.txt` | Public certificate fingerprint used to check every build | Yes |

- **On a new PC**, run `scripts\restore_keystore.ps1`. It asks for the backup passphrase and the keystore password, checks the fingerprint, and creates `keystore.properties`.
- **Back up** with `scripts\backup_keystore.ps1` after creating or changing the key. Keep both passwords in a password manager: the backup cannot be opened without them.
- **There is no fallback to `debug.keystore`.** Without the key, Gradle stops before building an APK. JVM unit tests still run.
- **Check an APK by hand** (the digest must match `android\expected_cert_sha256.txt`, ignoring colons and case):
  ```powershell
  & "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.0.0\apksigner.bat" verify --print-certs android\app\build\outputs\apk\release\app-release.apk
  ```
- **Phones with a build signed by an old `debug.keystore`** need one reinstall: tap **Uninstall Android Guardian** in the app, finish its challenge, then run `Install_to_Phone.bat` (and `ADB_Provisioning.bat` if you use Device Owner).
- **If you raise `versionCode`**, commit it. A PC building an older checkout would otherwise fail with `INSTALL_FAILED_VERSION_DOWNGRADE`.

### Refresh the Adult Blocklist (Every Month or Two)

The list is fixed at build time. To pick up new sites, run this, then rebuild and reinstall the app:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\update_adult_blocklist.ps1
```

### 2. Build Rust Native Libraries & UniFFI Kotlin Bindings

Builds `libguardian_bridge.so` for `arm64-v8a` and `x86_64` with `0x4000` (16 KB) ELF `LOAD` alignment and regenerates `guardian_bridge.kt`:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\build_rust_android.ps1
```

### 3. Build the Android APK

Building an APK needs the permanent [signing key](#signing-key).

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
Set-Location android
.\gradlew.bat assembleDebug
```

For a release build (R8 minification + resource shrinking, without `android:testOnly="true"`):

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
Set-Location android
.\gradlew.bat assembleRelease
```

---

## Testing & Performance Verification

```powershell
# Rust unit + Android contract integration tests
Set-Location rust
cargo test --workspace

# Android JVM unit tests
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
Set-Location ..\android
.\gradlew.bat testDebugUnitTest

# Emulator / device instrumented tests (requires running ADB target)
.\gradlew.bat connectedDebugAndroidTest

# Full APK size, idle PSS memory, wake lock, logcat, bloat & 16 KB alignment audit
Set-Location ..
powershell -ExecutionPolicy Bypass -File .\scripts\sim_test.ps1
```

---

## Device Owner Provisioning (Optional — Maximum Tamper Resistance)

To provision Device Owner on a clean device (or after temporarily removing Google/Samsung accounts; use a **release** build for permanent daily use):

```powershell
adb shell pm grant com.androidguardian android.permission.WRITE_SECURE_SETTINGS
adb shell dpm set-device-owner com.androidguardian/.service.GuardianDeviceAdminReceiver
```

Device Owner can be cleanly exited in-app via the challenge-gated **Release Device Owner** flow (`clearDeviceOwnerApp()`), which clears all managed restrictions, restores Private DNS to opportunistic, unsuspends blocked apps, and unlocks uninstall.

---

## Memory & Runtime Optimizations

- **Lightweight Custom Vector Icons**: Replaced `material-icons-extended` and unused `navigation-compose` with lazily-cached 24dp vector paths (`GuardianIcons`), cutting debug DEX / `.apk mmap` bloat by ~63 MB.
- **Lazy & Auto-Unloading ONNX Runtime**: Disabled ORT CPU arena pre-allocation and idle thread spinning, switched `tokenizer.json` loading to streaming `JsonReader`, deferred `thumbnail_cnn.onnx` until needed, and added a 90-second idle session auto-unload plus lock-safe `onTrimMemory()` release.
- **Zero-Allocation Hot Paths**: Cached parsed `QuoteBank` & compiled `RuleSet` in Rust `OnceLock`, eliminated `String` allocations in domain/URL/proxy matching, memoized browser URL & DNS decisions in Kotlin, added adaptive `1s / 10s` `MediaSession` polling, lazy `ExoPlayer` creation, `RGB_565` subsampled WebP artwork decoding on `Dispatchers.IO`, and a single shared `OkHttpClient` pool.
- **Less Background Work**: Accessibility events from unrelated apps are dropped before any state is read, media sessions are tracked by token so callbacks and artwork metadata are not re-fetched every second, YouTube budget time is saved every 5 s instead of every second (and at once on pause, stop or limit), DNS lookups in the VPN filter run in parallel, and animated backgrounds are capped at 60 redraws per second.

---

## License

MIT — see [rust/Cargo.toml](rust/Cargo.toml).

`adult_domains.bin` is derived from [OISD NSFW](https://oisd.nl) and [HaGeZi NSFW](https://github.com/hagezi/dns-blocklists), both GPL-3.0. Check those terms before distributing a build that includes it.
