plugins {
    id("com.android.application")
}

/** Verze aplikace: číslo sestavení a název, který se objeví i v názvu APK. */
val appVersionCode = 10
val appVersionName = "0.8.1"

// APK vznikne jako PekiWeb-<verze>-<typ>.apk
the<BasePluginExtension>().archivesName.set("PekiWeb-$appVersionName")

android {
    namespace = "cz.peki.web"
    compileSdk = 36

    defaultConfig {
        applicationId = "cz.peki.web"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
    }

    // Jeden sdílený ladicí klíč pro CoGo i GitHub, aby šly verze instalovat přes sebe.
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
    // skripty na začátku dokumentu (document-start) a GM_xmlhttpRequest přes aplikaci
    implementation("androidx.webkit:webkit:1.18.0")
    // Credential Manager – WebView přes něj obsluhuje bezpečnostní klíče a passkey (bez knihoven Google Play)
    implementation("androidx.credentials:credentials:1.5.0")
}
