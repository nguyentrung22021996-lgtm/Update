plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ntaudio.updater"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ntaudio.updater"
        minSdk = 28
        targetSdk = 34
        versionCode = 10
        versionName = "1.5.0"

        resourceConfigurations += listOf("vi", "en")
    }

    signingConfigs {
        create("release") {
            val ksFile = file("ntaudio_release.keystore")
            if (ksFile.exists()) {
                storeFile = ksFile
                storePassword = System.getenv("NTAUDIO_STORE_PASS") ?: "ntaudio2026"
                keyAlias = System.getenv("NTAUDIO_KEY_ALIAS") ?: "ntaudio_updater"
                keyPassword = System.getenv("NTAUDIO_KEY_PASS") ?: "ntaudio2026"
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            val releaseSigning = signingConfigs.getByName("release")
            if (releaseSigning.storeFile != null) {
                signingConfig = releaseSigning
            }
            isMinifyEnabled = true
            isShrinkResources = true
            vcsInfo.include = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/*.version",
                "META-INF/*.kotlin_module",
                "META-INF/androidx.*",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/com/android/build/gradle/**",
                "DebugProbesKt.bin",
                "kotlin/**",
                "kotlin-tooling-metadata.json"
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

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
