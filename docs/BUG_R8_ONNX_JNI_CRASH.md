# Bug Report: Release-Build Native JNI Crash (`SIGABRT`) When YouTube Is Open

**Date Discovered:** 2027-01-01  
**Device:** Samsung Galaxy S25 FE (`SM_S731B`, Android 16 / API 36, `arm64-v8a`)  
**Affected Build:** Release build (`app-release.apk` with R8 minification enabled: `isMinifyEnabled = true`)  
**Status:** Diagnosed & Fixed

---

## Symptoms

- Android Guardian worked normally while YouTube was closed.
- Whenever **YouTube was open/playing** (foreground or background), opening Android Guardian caused the app to **crash and close automatically ~1 second later, every time**.
- Android displayed a system warning notification:
  > *"Clear cache for Android Guardian? Android Guardian closed because this app has a bug. Try clearing the app's cache first, and then reopen the app."*
- Clearing the app cache did **not** resolve the crash.
- Closing YouTube immediately stopped the crash; reopening YouTube reproduced it immediately.

---

## Captured Crash Log (`adb logcat -b crash`)

```text
01-01 00:37:36.534 F/androidguardian(18632): runtime.cc:777] JNI DETECTED ERROR IN APPLICATION: java_class == null
01-01 00:37:36.534 F/androidguardian(18632): runtime.cc:777]     in call to GetMethodID
01-01 00:37:36.534 F/androidguardian(18632): runtime.cc:777]     from boolean[] ai.onnxruntime.OrtSession.run(long, long, long, java.lang.String[], long[], long, java.lang.String[], long, ai.onnxruntime.OnnxValue[], long[], long)
01-01 00:37:36.534 F/libc    (18632): Fatal signal 6 (SIGABRT), code -1 (SI_QUEUE) in tid 18686 (DefaultDispatch), pid 18632 (androidguardian)
01-01 00:37:36.864 F/DEBUG   (18729): Cmdline: com.androidguardian
01-01 00:37:36.864 F/DEBUG   (18729): pid: 18632, tid: 18686, name: DefaultDispatch  >>> com.androidguardian <<<
01-01 00:37:36.864 F/DEBUG   (18729): #06 pc 00000000000087bc  .../base.apk (convertToTensorInfo+628)
01-01 00:37:36.864 F/DEBUG   (18729): #07 pc 000000000000a3bc  .../base.apk (convertOrtValueToONNXValue+436)
01-01 00:37:36.864 F/DEBUG   (18729): #08 pc 000000000000de18  .../base.apk (Java_ai_onnxruntime_OrtSession_run+836)
01-01 00:37:36.864 F/DEBUG   (18729): #11 pc 00000000002aaeb6  .../base.apk (ai.onnxruntime.OrtSession.d+786)
```

---

## Root Cause

1. `android/app/proguard-rules.pro` contained `-keep` rules for `com.sun.jna.**`, `uniffi.guardian_bridge.**`, and `com.google.mlkit.**`, **but had NO `-keep` rules for `ai.onnxruntime.**`** (ONNX Runtime Mobile).
2. In **Debug** builds (`isMinifyEnabled = false`), all `ai.onnxruntime.*` classes kept their original names, so ONNX inference worked normally.
3. In **Release** builds (`isMinifyEnabled = true`), R8 renamed/obfuscated `ai.onnxruntime.TensorInfo` (and related ONNX Runtime JNI value/info classes).
4. Whenever YouTube playback was active, `GuardianNotificationListenerService` invoked `MlKitCatGuardPipeline` → `OnnxCatGuardClassifier` → `OrtSession.run(...)`.
5. Inside native C++ JNI (`libonnxruntime4j_jni.so` → `Java_ai_onnxruntime_OrtSession_run` → `convertOrtValueToONNXValue` → `convertToTensorInfo`), JNI called `FindClass("ai/onnxruntime/TensorInfo")`, which returned `null` because R8 had renamed the class, and then passed `java_class == null` into `GetMethodID(...)`.
6. ART's CheckJNI immediately aborted the process with **`Fatal signal 6 (SIGABRT)`**. Because this occurred in native C++ code, Kotlin `runCatching { ... }` fail-safe blocks could not intercept it.

### Affected Subsystems
- **YouTube AI Guard (CatGuard):** `OnnxCatGuardClassifier` (`text_encoder.onnx`, `thumbnail_cnn.onnx`) — triggered whenever a non-cached YouTube video was playing.
- **Photo Verification Challenges:** `OnnxMobileClipPhotoVerifier` (`mobileclip2_s2_visual.onnx`) — would have hit the exact same native `SIGABRT` on first photo inference in Release builds.

---

## Fix

Added explicit R8/ProGuard keep rules for ONNX Runtime Mobile in `android/app/proguard-rules.pro`:

```proguard
# ONNX Runtime Mobile (native JNI FindClass / GetMethodID in libonnxruntime4j_jni.so)
-keep class ai.onnxruntime.** { *; }
-keepclassmembers class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
```

---

## Verification Plan

1. Rebuild signed Release APK (`.\gradlew.bat assembleRelease`).
2. Install onto physical Galaxy S25 FE (`SM_S731B`) via `adb install -r`.
3. Open YouTube and play a video, then open Android Guardian and verify:
   - App stays open without crashing.
   - `adb logcat -d -b crash` records zero new `SIGABRT` / `OrtSession` crashes.
   - CatGuard logs a normal ONNX classification verdict in `YouTube AI & Reels Limits` → *Detected Video History*.
