plugins {
    id("com.android.application")
}

android {
    namespace = "com.james.ytbrowser"
    compileSdk {
        // GeckoView 162 requires API 37.2 (a minor SDK release)
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.james.ytbrowser"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key for now so release builds can be installed for testing.
            // Swap for a proper release key before sharing the app.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // One APK per CPU type instead of one huge APK carrying GeckoView for all of them.
    // arm64-v8a = phones, armeabi-v7a = 32-bit TVs (e.g. the Sony BRAVIA), x86_64 = emulators (GeckoView has no 32-bit x86 build).
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    // Compress GeckoView's native libraries inside the APK (much smaller download/install file;
    // Android unpacks them once at install time).
    packaging {
        jniLibs { useLegacyPackaging = true }
    }

    androidResources {
        // The default pattern drops asset folders starting with '_', which removes uBlock Origin's
        // _locales folder and stops the extension loading. Same list minus that rule.
        ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:.*:!CVS:!thumbs.db:!picasa.ini:!*~"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Mozilla's browser engine - the only Android engine that can run uBlock Origin as a real extension
    implementation("org.mozilla.geckoview:geckoview:162.0.20261214154921")
}




