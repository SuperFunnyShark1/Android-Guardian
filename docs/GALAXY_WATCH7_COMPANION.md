# Samsung Galaxy Watch 7 Companion (`:wear`)

The `:wear` module is a lightweight Wear OS companion app for **Android Guardian** (`minSdk 30`, `targetSdk 36`, zero Rust `.so` / audio / artwork / ONNX bloat) providing:

1. **Synchronized Wrist Vibration Alarms (`WatchAlarmVibrationService`)**
   - Fires over the Wear OS Data Layer (`/guardian/alarm/start`, `/stop`, `/snooze`) using `VibrationAttributes.USAGE_ALARM` (API 33+, falling back to `AudioAttributes.USAGE_ALARM`).
   - `DEFAULT` alarms escalate gently across ~45 seconds; `IMPORTANT` (Golden) alarms use a strong high-contrast waveform immediately.
   - Displays a minimal Pitch-Black Obsidian status screen (`"Complete challenges on phone"`) with an optional single-use **`Snooze 10m`** request (strictly enforced by the phone's `snoozeUsed` state) and **no Dismiss button**.
   - Holds a scoped `PARTIAL_WAKE_LOCK` only while vibrating and auto-stops after a 5-minute safety timeout if Bluetooth disconnects.

2. **Live Pre-Alarm Deep-Sleep Proxy (`WatchSleepMonitorService` + `LiveSleepProxyEstimator`)**
   - Armed automatically ~90 minutes before enabled Smart Wake alarms (`/guardian/sleep/arm`) and disarmed on dismiss/cancel (`/guardian/sleep/disarm`).
   - Runs as a `FOREGROUND_SERVICE_TYPE_HEALTH` service, batching `TYPE_ACCELEROMETER` and `TYPE_HEART_RATE` (`maxReportLatencyUs = 15s`) into 1-minute epochs.
   - Streams `/guardian/sleep/sample` (`DEEP_SLEEP_LIKELY` | `LIGHT_OR_REM_OR_AWAKE` | `OFF_BODY_OR_UNKNOWN`) to `PhoneWearListenerService` -> `WearCompanionStore` -> `WearCompanionSleepProvider` -> `SmartWakeCoordinator` (falling back seamlessly to Health Connect / on-schedule wake whenever missing, off-body, or >10 min stale).

---

## 1. Pairing & Signing-Key Parity (Required)

Wear OS Data Layer messaging **requires** the phone (`:app`) and watch (`:wear`) APKs to share:
- The **exact same `applicationId`**: `com.androidguardian`
- The **exact same signing certificate** (debug and release builds of both modules use the permanent key from `android/keystore.properties`; see "Signing Key" in the README)
- Distinct `versionCode` values (`:app` uses `1`, `:wear` uses `1_000_001`)
- Capability advertisement: `:wear` declares `guardian_watch_companion` in `wear/src/main/res/values/wear.xml`, which `:app` queries via `CapabilityClient` (`WearCompanionClient`).

---

## 2. Building & Sideloading to Galaxy Watch 7 (Wireless Debugging)

`:wear` is intentionally **not** auto-bundled into `:app`'s debug APK via `wearApp(...)` so phone APK size and build speed remain unaffected. Build and install directly to your Galaxy Watch 7 over Wi-Fi:

### Build the Watch APK
```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
Set-Location android
.\gradlew.bat :wear:assembleDebug
```
Output APK: `android\wear\build\outputs\apk\debug\wear-debug.apk`

### Enable Wireless Debugging on Galaxy Watch 7
1. On the watch, open **Settings → About watch → Software information** and tap **Software version** 7 times to enable **Developer options**.
2. Go to **Settings → Developer options**:
   - Turn ON **ADB debugging**.
   - Open **Wireless debugging** (ensure the watch is on the same Wi-Fi network as your PC) and turn it ON.
3. Tap **Pair new device** on the watch to see the pairing `IP:PAIR_PORT` and 6-digit pairing code.

### Pair, Connect, and Install via ADB
```powershell
# 1. Pair once (enter the 6-digit code shown on the watch)
adb pair <WATCH_IP>:<PAIR_PORT>

# 2. Connect using the main Wireless debugging IP:PORT shown on the watch
adb connect <WATCH_IP>:<CONNECT_PORT>

# 3. Verify the watch serial is listed
adb devices -l

# 4. Install the lightweight Watch companion APK
adb -s <WATCH_IP>:<CONNECT_PORT> install -r android\wear\build\outputs\apk\debug\wear-debug.apk
```

### Grant Health & Notification Permissions on the Watch
1. Open **Guardian Watch** on the watch and tap **Grant HR Permission**.
   - On **Wear OS 6 / Android 16 (API 36)** this requests `android.permission.health.READ_HEART_RATE` and `android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND`.
   - On **Wear OS 4–5 (API 30–35)** this requests `BODY_SENSORS` / `BODY_SENSORS_BACKGROUND`.
2. Tap **Sync Status** on the watch, then open **Android Guardian → Alarms → System & Model Readiness** on your phone and tap **Refresh** to confirm `Watch Companion (Installed & Reachable)` and test wrist vibration via **Test Watch Vibration**.

---

## 3. Optional Samsung Health Sensor SDK v1.4.1 Plug-In (Continuous HR/IBI + RMSSD)

By default, `:wear` compiles cleanly and uses `StandardWearSensorSource` (`SensorManager` batched `TYPE_ACCELEROMETER` + `TYPE_HEART_RATE`).

To enable the optional Samsung Health Sensor SDK v1.4.1 adapter (`SamsungHealthSensorSource`) for continuous Accelerometer + HR/IBI (RMSSD parasympathetic tone bonus):
1. Obtain `samsung-health-sensor-api.aar` (v1.4.1) from the Samsung Health Sensor SDK portal.
2. Drop the file into:
   ```text
   android/wear/libs/samsung-health-sensor-api.aar
   ```
   *(Already gitignored via `android/wear/libs/*.aar` so proprietary binaries are never committed.)*
3. On your Galaxy Watch 7, enable **Developer Mode** in **Health Sensor Service** (per Samsung Health Sensor SDK documentation: tap the version field inside Health Platform / Samsung Health settings until Developer Mode unlocks).
4. Rebuild and reinstall `:wear`:
   ```powershell
   $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
   Set-Location android
   .\gradlew.bat :wear:assembleDebug
   ```
   Gradle automatically detects the `.aar`, sets `BuildConfig.SAMSUNG_HEALTH_SENSOR_SDK_PRESENT = true`, and `WatchSensorSourceFactory` selects `SamsungHealthSensorSource` (with automatic fallback to `StandardWearSensorSource` if unavailable).

---

## 4. Optional Overnight CSV Calibration Logging

On the watch home screen, toggle **CSV Log: ON** before bed to save 1-minute feature epochs (`timestampEpochMs,state,motionVar,hrBpm,rmssdMs,hrBaselineBpm,source`) into app-private storage:

```powershell
adb -s <WATCH_IP>:<CONNECT_PORT> exec-out run-as com.androidguardian ls files/sleep_logs
adb -s <WATCH_IP>:<CONNECT_PORT> exec-out run-as com.androidguardian cat files/sleep_logs/watch_sleep_YYYYMMDD.csv > watch_sleep.csv
```

Compare `watch_sleep.csv` timestamps against morning Samsung Health `SleepSessionRecord` stages in Health Connect to tune thresholds in `SleepProxyConfig`.

---

## 5. One UI Watch Bedtime, DND & Theater Mode Checklist

Before relying on synchronized watch vibration overnight on a Galaxy Watch 7:
- **Alarms in Do Not Disturb / Bedtime Mode:** Verify **Settings → Notifications → Do not disturb → Alarms and sounds → Alarms** is **ON** on the watch so `VibrationAttributes.USAGE_ALARM` pulses are never silenced during Sleep/Bedtime Mode.
- **Theater Mode / Water Lock:** Theater Mode disables screen wake-up, though `USAGE_ALARM` vibration still fires via `WatchAlarmVibrationService`; test once with **Test Watch Vibration** on the phone while Bedtime Mode is active.
- **Battery Optimization:** In **Galaxy Wearable → Watch settings → Apps → Guardian Watch → Battery**, set background usage to **Unrestricted** so `WatchSleepMonitorService` (`FOREGROUND_SERVICE_TYPE_HEALTH`) is not killed during the 90-minute pre-alarm window.
- **Bluetooth Auto-Timeout Safety:** If your phone disconnects or loses battery overnight, `WatchAlarmVibrationService` stops automatically after 5 minutes (releasing its `PARTIAL_WAKE_LOCK`) and `WatchSleepMonitorService` auto-disarms after the alarm window ends.
