plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tinyime.android"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.booboard.android"
        minSdk = 26
        targetSdk = 34
        versionCode = 21
        versionName = "2.5.0-beta.1"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    val signFile = file("booboard-signing.p12")
    val signPass = System.getenv("BOOBOARD_KEYSTORE_PASSWORD").orEmpty()
    val signAlias = System.getenv("BOOBOARD_KEY_ALIAS")?.ifBlank { "booboard" } ?: "booboard"
    val hasFixedSign = signFile.exists() && signPass.isNotBlank()

    signingConfigs {
        if (hasFixedSign) {
            create("booboardFixed") {
                storeFile = signFile
                storeType = "PKCS12"
                storePassword = signPass
                keyAlias = signAlias
                keyPassword = signPass
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (hasFixedSign) {
                signingConfig = signingConfigs.getByName("booboardFixed")
            }
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    androidResources {
        noCompress += listOf("onnx", "gz", "gzbin", "db")
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
}
