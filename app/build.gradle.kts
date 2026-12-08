plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mm.radio"
    compileSdk = 34

    buildFeatures {
        buildConfig = true // 顶栏版本号读 BuildConfig.VERSION_NAME
    }

    defaultConfig {
        applicationId = "com.mm.radio"
        minSdk = 26
        targetSdk = 34
        versionCode = 11
        versionName = "1.0.10"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isDebuggable = true
        }
    }

    // APK 文件名：mxradio-<版本号>.apk（2026-12-08 用户要求，今后每个版本都如此）
    applicationVariants.all {
        val ver = versionName
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl)
                .outputFileName = "mxradio-$ver.apk"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            // lifecycle-common 与 annotation 两个 jar 都带同名 Kotlin 多平台元数据文件
            excludes += "nonJvmMain/**"
            excludes += "commonMain/**"
            excludes += "META-INF/kotlin-project-structure-metadata.json"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.5")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    // Media3 (ExoPlayer)：播放 HLS (.m3u8) 与 MP3/AAC 流
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
}
