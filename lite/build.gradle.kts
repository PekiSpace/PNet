plugins {
    id("com.android.application")
}

/** PNet Lite – lehký prohlížeč nad systémovým WebView (bez Gecka). */
val appVersionCode = 13
val appVersionName = "1.12"

the<BasePluginExtension>().archivesName.set("PNet-Lite-$appVersionName")

android {
    namespace = "cz.peki.lite"
    compileSdk = 36

    defaultConfig {
        applicationId = "cz.peki.pnet.lite"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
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
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }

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
    // skripty vkládané před načtením stránky (No ads X, schované prvky)
    implementation("androidx.webkit:webkit:1.12.1")
    // čtení QR kódů v telefonu (Apache 2.0)
    implementation("com.google.zxing:core:3.5.3")
}
