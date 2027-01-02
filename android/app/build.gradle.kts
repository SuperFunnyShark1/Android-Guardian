import java.io.File

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

fun resolveMatchingNdkVersion(): String {
    val envNdk = System.getenv("ANDROID_NDK_HOME")?.trim().orEmpty()
    if (envNdk.isNotEmpty()) {
        val dir = File(envNdk)
        if (dir.isDirectory) return dir.name
    }
    val sdkRoot = System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }
        ?: System.getenv("ANDROID_SDK_ROOT")?.takeIf { it.isNotBlank() }
        ?: "${System.getProperty("user.home")}\\AppData\\Local\\Android\\Sdk"
    val ndkParent = File(sdkRoot, "ndk")
    if (ndkParent.isDirectory) {
        val installed = ndkParent.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sorted()
        if (!installed.isNullOrEmpty()) return installed.last()
    }
    // TODO: Pin exact installed NDK folder name once Android SDK/NDK is installed locally.
    return "27.2.12479018"
}

val resolvedNdkVersion = resolveMatchingNdkVersion()

android {
    namespace = "com.androidguardian"
    compileSdk = 36
    ndkVersion = resolvedNdkVersion

    defaultConfig {
        applicationId = "com.androidguardian"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        // Permanent key from android/keystore.properties (see the root build.gradle.kts)
        create("guardian") {
            @Suppress("UNCHECKED_CAST")
            val signing = rootProject.extra["guardianSigning"] as Map<String, String>?
            if (signing != null) {
                storeFile = file(signing.getValue("storeFile"))
                storePassword = signing.getValue("storePassword")
                keyAlias = signing.getValue("keyAlias")
                keyPassword = signing.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Same key as debug, so either build installs over the other
            signingConfig = signingConfigs.getByName("guardian")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("guardian")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    androidResources {
        noCompress += listOf("ogg", "onnx", "webp", "bin")
    }
}

tasks.register("verifyNdkMatch") {
    group = "verification"
    description = "Prints resolved Gradle ndkVersion vs ANDROID_NDK_HOME for cargo-ndk parity."
    doLast {
        val envNdk = System.getenv("ANDROID_NDK_HOME") ?: "<unset>"
        println("Gradle ndkVersion   = $resolvedNdkVersion")
        println("ANDROID_NDK_HOME    = $envNdk")
    }
}

dependencies {
    implementation(project(":wear-contract"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.play.services.wearable)
    implementation(libs.okhttp)
    implementation(libs.mlkit.language.id)
    implementation(libs.mlkit.translate)
    implementation(libs.media3.exoplayer)
    implementation(libs.onnxruntime.android)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.health.connect)

    // UniFFI Kotlin runtime dependency (JNA AAR)
    implementation("${libs.jna.get()}@aar")

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}
