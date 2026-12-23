plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.xili.xingrui.installer"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.xili.xingrui.installer"
        minSdk = 28
        // 锁定 API 28 与星瑞 Flyme Auto Android 9 系统分区行为一致，直读外置 USB 挂载点零沙盒阻碍
        targetSdk = 28
        versionCode = 131
        versionName = "0.3.1"
    }

    signingConfigs {
        create("release") {
            storeFile = file(
                providers.environmentVariable("ANDROID_KEYSTORE_PATH")
                    .getOrElse("missing-release-keystore.jks"),
            )
            storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").getOrElse("")
            keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").getOrElse("")
            keyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").getOrElse("")
        }
    }

    buildTypes {
        debug {
            if (providers.environmentVariable("ANDROID_KEYSTORE_PATH").isPresent) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (providers.environmentVariable("ANDROID_KEYSTORE_PATH").isPresent) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    lint {
        // 专供星瑞 Flyme Auto Android 9 (API 28) /system/app 系统分区使用，不上架 Google Play
        disable += "ExpiredTargetSdkVersion"
    }
}

dependencies {
    testImplementation(libs.junit)
}
