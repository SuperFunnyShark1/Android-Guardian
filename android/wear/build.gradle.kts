plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val samsungSdkAar = file("libs/samsung-health-sensor-api.aar")
val samsungSdkPresent = samsungSdkAar.exists()

android {
    namespace = "com.androidguardian.wear"
    compileSdk = 36

    defaultConfig {
        // Must match :app applicationId and signing certificate for Wear OS Data Layer pairing.
        applicationId = "com.androidguardian"
        minSdk = 30
        targetSdk = 36
        // Distinct versionCode offset (phone versionCode 1 + 1_000_000)
        versionCode = 1_000_001
        versionName = "1.0.0-watch"

        buildConfigField(
            "boolean",
            "SAMSUNG_HEALTH_SENSOR_SDK_PRESENT",
            samsungSdkPresent.toString()
        )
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
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":wear-contract"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.wear.compose.foundation)
    implementation(libs.wear.compose.material)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.play.services.wearable)

    // Optional Samsung Health Sensor SDK v1.4.1 plug-in (gitignored; build succeeds when absent)
    if (samsungSdkPresent) {
        implementation(files(samsungSdkAar))
    }

    testImplementation(libs.junit)
}
