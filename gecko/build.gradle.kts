import javax.inject.Inject

plugins {
    id("com.android.application")
}

/** Pokusná verze PBrowseru nad GeckoView (jádro Firefoxu) s přibaleným uBlock Origin. */
val appVersionCode = 1
val appVersionName = "0.1"

the<BasePluginExtension>().archivesName.set("PBrowserGecko-$appVersionName")

android {
    namespace = "cz.peki.web.gecko"
    // GeckoView 161 vyžaduje API 37.2
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "cz.peki.web.gecko"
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
}

/** Rozbalí podepsané .xpi uBlock Origin do assets/ubo, odkud ho GeckoView načte jako vestavěné rozšíření. */
abstract class UnpackXpi : DefaultTask() {
    @get:InputFile abstract val xpi: RegularFileProperty
    @get:OutputDirectory abstract val outDir: DirectoryProperty
    @get:Inject abstract val fs: FileSystemOperations
    @get:Inject abstract val archives: ArchiveOperations

    @TaskAction
    fun run() {
        val src = archives.zipTree(xpi)
        fs.sync {
            from(src) { exclude("META-INF/**") }
            into(outDir.dir("ubo"))
        }
    }
}

val unpackUbo = tasks.register<UnpackXpi>("unpackUbo") {
    xpi.set(file("ubo/ublock_origin-1.77.0.xpi"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(unpackUbo, UnpackXpi::outDir)
    }
}
