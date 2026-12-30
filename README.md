# Android Guardian

**Android Guardian** is a privacy-first, offline-capable digital self-control and accountability companion for Android (`minSdk 28`, `targetSdk 36`). All policy enforcement, quote challenges, URL/domain matching, and multimodal YouTube classification run locally on-device via a shared **Rust core (`guardian_core` + UniFFI)**, **ONNX Runtime Mobile**, **ML Kit**, and Android **Accessibility / Notification / Device Owner** guards.

---

## Key Features

- **Permanent & Custom App/Domain/URL-Path Blocking & Instagram Keyword/Profile Guard**
  - Permanently locks 14 core distraction and NSFW-hosting platforms (TikTok Global & Asia, X/Twitter, Reddit, 9GAG, Patreon, Tumblr, Bluesky, Pixiv, DeviantArt, Imgur, iFunny, VK, FetLife), blocks **Telegram** (`org.telegram.messenger`) by default while allowing challenge-gated removal, and supports custom package IDs, domains, and granular URL paths (e.g., `host.com/path`).
  - Keeps the blocked apps list collapsed behind a toggle button inside **Blocklist** until expanded, and includes a dedicated **Configure Instagram Blocking** sub-section inside **Blocklist** to block search words (with case, separator, and stretched-letter derivatives without over-blocking unrelated words) and Instagram profiles by fully closing Instagram and evicting it from Recents.
  - Removing custom blocked apps (including Telegram), domains, URL paths, or Instagram search words/profiles requires completing a **5-quote challenge**.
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
  - Hard-enforces **40 Reels per 6-hour rolling window** via debounced Accessibility view tracking (`assets/reels_selectors.json`).
- **Serious Serif Quote Challenges & Quote of the Day**
  - **338** curated quotes across Bible, Stoic, Dostoevsky, and Western Classic categories (`challenges.json`, `quote_explanations.json`), paired with **338** Ogg Vorbis audio readings and **20** public-domain Western WebP artworks (`artworks_manifest.json`).
  - Multi-step challenge verification: audio playback, no-paste segment typing with typo tolerance, Cloze recall practice, offline-preferred `SpeechRecognizer` verification, optional `TYPE_STEP_COUNTER` step-gate, and HMAC external NFC/QR proof hooks.
  - **Quote of the Day** tab with daily cycling, commentary toggle, audio playback, and *Carry Into Today* commitment.
- **Guided 4-Step Setup Wizard & Device Owner Mode**
  - Guides through Accessibility, Notification Access, Unrestricted Battery, and CleanBrowsing Adult Filter Private DNS (`adult-filter-dns.cleanbrowsing.org`), keeping Settings tamper blocking disarmed until all 4 steps are verified.
  - Supports **Device Owner** enforcement (`GuardianDeviceAdminReceiver` + `DeviceOwnerManager`) for uninstall blocking, OS app suspension, locked Private DNS, `WRITE_SECURE_SETTINGS` Accessibility self-heal (`GuardianBootReceiver`), and clean challenge-gated exit via `clearDeviceOwnerApp()`.
- **Animated Seasonal Themes, Satoshi Typography & Readability**
  - Styled with the **Satoshi** geometric sans-serif typeface (`res/font/satoshi_*.ttf`), pure white outlined screen titles (`OutlinedGuardianText`), and crisp drop-shadowed white typography over animated transparent backgrounds (while Quote passages keep serious serif typography).
  - **Auto (Seasonal)** activates **Halloween** (crimson-violet & pumpkin palette, crescent moon, gliding bats, rising embers, and spooky chime SFX) in **October**, **Christmas** (pine evergreen, Santa crimson & gold palette, falling 6-point snowflakes, twinkling string lights, and sleigh-bell SFX) in **December**, and a **Starry Night** sky (twinkling stars, shooting star, and crystalline harp SFX) in other months.
  - Compact theme selector pill on Overview & Setup lets you switch between **Auto (Seasonal)**, **Default**, **Christmas**, and **Halloween**, and toggle **Theme Sounds** on/off.
  - **Quote of the Day** (`Daily`) and **Challenge** tabs stay strictly serious and unadorned — never overridden by seasonal colors, animations, particles, or sound effects.

---

## Architecture

```mermaid
flowchart TD
    UI["Jetpack Compose UI (MainActivity + 6 Screens)"] --> VM["GuardianViewModel"]
    VM --> Repo["GuardianRepository (HMAC State + Policy Sync)"]
    Repo --> Bridge["UniFFI Kotlin Bridge (guardian_bridge)"]
    Bridge --> Core["Rust Core (guardian_core: Challenge, YouTube Budget, Rules, HMAC)"]
    Repo --> CatGuard["MlKitCatGuardPipeline (LRU + SQLite + ML Kit + Lazy ONNX Runtime)"]
    Acc["GuardianAccessibilityService (App/Browser/Reels/Tamper Guard)"] --> Repo
    Notif["GuardianNotificationListenerService (Adaptive MediaSession Tracker)"] --> Repo
    VPN["GuardianDnsVpnService (Local DNS-Only NXDOMAIN Sinkhole)"] --> Repo
    Admin["DeviceOwnerManager & GuardianBootReceiver"] --> Repo
```

---

## Repository Structure

```text
.
├── android/                        # Android Gradle app (Kotlin 2.1, Jetpack Compose, AGP 8.7.3)
│   └── app/src/
│       ├── main/
│       │   ├── assets/             # rules.toml, tokenizer.json, challenges.json, manifests
│       │   │                       # (audio/*.ogg, artworks/*.webp, models/*.onnx synced locally)
│       │   ├── java/com/androidguardian/
│       │   │   ├── challenge/      # Cloze recall, step-gate, HMAC external proof stub
│       │   │   ├── data/           # HMAC GuardianStateStore, GuardianRepository, ArtworkGalleryManager
│       │   │   ├── service/        # Accessibility, MediaSession, DNS VPN, Device Owner, Anti-Bypass
│       │   │   ├── ui/             # GuardianViewModel, 6 Compose screens, Themes & GuardianIcons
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
    ├── sync_assets.ps1             # Syncs & SHA-256 verifies Ogg audio, WebP artworks, and ONNX models
    └── sim_test.ps1                # Emulator smoke install, PSS memory, wake lock, bloat & alignment audit
```

---

## Prerequisites & Setup

- **Android Studio / SDK** (API 36 platform, NDK `29.x`, JDK 17+)
- **Rust toolchain** (`cargo`, `rustup` targets `aarch64-linux-android` & `x86_64-linux-android`) and `cargo-ndk`
- **(Optional)** Local asset pack synced into `android/app/src/main/assets/{audio,artworks,models}` via `scripts/sync_assets.ps1` (large `.onnx` models, `.ogg` clips, and compiled `.so` artifacts are gitignored)

### 1. Sync Large Local Assets (Optional)

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\sync_assets.ps1
```

### 2. Build Rust Native Libraries & UniFFI Kotlin Bindings

Builds `libguardian_bridge.so` for `arm64-v8a` and `x86_64` with `0x4000` (16 KB) ELF `LOAD` alignment and regenerates `guardian_bridge.kt`:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\build_rust_android.ps1
```

### 3. Build the Android APK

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

---

## License

MIT — see [rust/Cargo.toml](rust/Cargo.toml).
