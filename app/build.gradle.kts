plugins {
    id("com.android.application")
}

/** PNet nad GeckoView (jádro Firefoxu) s přibaleným uBlock Origin. */
val appVersionCode = 54
val appVersionName = "0.54"

the<BasePluginExtension>().archivesName.set("PNet-$appVersionName")

android {
    namespace = "cz.peki.web"
    // GeckoView 161 vyžaduje API 37.2
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "cz.peki.pnet"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        // jen 64bitové ARM – GeckoView má knihovny pro každou architekturu zvlášť
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("signing/pekiweb-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // knihovny Gecka zabalené komprimovaně (menší APK)
    packaging { jniLibs { useLegacyPackaging = true } }

    lint { checkReleaseBuilds = false }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("org.mozilla.geckoview:geckoview:161.0.20261118180411")
    // čtení QR kódů v telefonu (Apache 2.0)
    implementation("com.google.zxing:core:3.5.3")
}
