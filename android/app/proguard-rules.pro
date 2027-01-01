# UniFFI / JNA keep rules
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { *; }
-keep class uniffi.guardian_bridge.** { *; }
-keepclassmembers class uniffi.guardian_bridge.** { *; }
-dontwarn com.sun.jna.**

# ML Kit keep rules
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**

# ONNX Runtime Mobile (native JNI FindClass / GetMethodID in libonnxruntime4j_jni.so)
# Required for YouTube CatGuard (OnnxCatGuardClassifier) & Photo Verification (OnnxMobileClipPhotoVerifier)
-keep class ai.onnxruntime.** { *; }
-keepclassmembers class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# OkHttp
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
