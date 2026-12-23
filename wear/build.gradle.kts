import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val signingFile = rootProject.file("keystore.properties")
val signingProperties = Properties().apply {
    if (signingFile.isFile) signingFile.inputStream().use(::load)
}
fun signingSecret(name: String): String = signingProperties.getProperty(name)
    ?: signingProperties.getProperty(name + "File")
        ?.let { rootProject.file(it).readText().trim() }
    ?: error("Missing signing property: " + name)

val syncWatchSources by tasks.registering(Sync::class) {
    from(rootProject.file("app/src/main/java")) {
        include(
            "dev/dunno/emula/OemNfcController.java",
            "dev/dunno/emula/OemOperationReport.java",
            "dev/dunno/emula/OnePlusVendorNfcController.java",
            "dev/dunno/emula/MotorolaStNfcController.java",
            "dev/dunno/emula/HonorStNfcController.java",
            "dev/dunno/emula/StPhoneNfcController.java",
            "dev/dunno/emula/StVendorSdk.java",
            "dev/dunno/emula/StHceProfile.java",
            "dev/dunno/emula/LegacyNfcController.java",
            "dev/dunno/emula/NfcFirmwareProfiles.java",
            "dev/dunno/emula/SamsungHostRouting.java",
            "dev/dunno/emula/OnePlusLegacyRecovery.java",
            "dev/dunno/emula/LegacyNfcDiagnostics.java",
            "dev/dunno/emula/RawNciCodec.java",
            "dev/dunno/emula/RawNfcDeviceCatalog.java",
            "dev/dunno/emula/NfcActivationPolicy.java",
            "dev/dunno/emula/RawOperationReport.java",
            "dev/dunno/emula/UidCodec.kt",
            "dev/dunno/emula/AppLog.kt",
            "dev/dunno/emula/Hex.kt",
            "dev/dunno/emula/SavedCard.kt",
            "dev/dunno/emula/CardCatalog.kt",
            "dev/dunno/emula/CardPalette.java",
            "dev/dunno/emula/TouchFeedback.java",
            "dev/dunno/emula/CardStore.kt",
            "dev/dunno/emula/WatchCardPacket.java",
            "dev/dunno/emula/LocalWatchLink.java",
            "dev/dunno/emula/WatchReportPacket.java",
            "dev/dunno/emula/WatchReportLink.java",
            "dev/dunno/emula/ReportLanguage.java",
        )
    }
    into(layout.buildDirectory.dir("generated/sources/watchCore"))
}

// Both apps share the launcher artwork and the list of supported languages.
val syncWatchLauncherResources by tasks.registering(Sync::class) {
    from(rootProject.file("app/src/main/res")) {
        include(
            "drawable/ic_launcher_foreground.xml",
            "drawable/ic_launcher_monochrome.xml",
            "drawable/ic_add_24.xml",
            "values/colors.xml",
            "xml/locales_config.xml",
        )
    }
    // Both apps require API 35+, so the API 33 adaptive icon is always selected.
    from(rootProject.file("app/src/main/res/mipmap-anydpi-v33")) {
        include("ic_launcher.xml")
        into("mipmap-anydpi")
    }
    into(layout.buildDirectory.dir("generated/res/watchLauncher"))
}

android {
    namespace = "dev.dunno.emula"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.dunno.emula"
        minSdk = 35
        targetSdk = 36
        versionCode = 10011
        versionName = "1.0.10-wear"
        testInstrumentationRunner = "dev.dunno.emula.WatchFlowInstrumentation"
        buildConfigField("boolean", "MOTOROLA_ST_EXPERIMENT", "false")
        buildConfigField("boolean", "MOTOROLA_ST_RAW_COMPATIBILITY", "false")
    }
    signingConfigs {
        if (signingFile.isFile) create("release") {
            storeFile = rootProject.file(signingProperties.getProperty("storeFile"))
            storePassword = signingSecret("storePassword")
            keyAlias = signingProperties.getProperty("keyAlias")
            keyPassword = signingSecret("keyPassword")
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".watchtest"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { buildConfig = true }
    // The watch picker must also work offline, without downloading a language split.
    bundle.language.enableSplit = false
    sourceSets.getByName("main").java.srcDir(
        layout.buildDirectory.dir("generated/sources/watchCore"),
    )
    sourceSets.getByName("main").res.srcDir(
        layout.buildDirectory.dir("generated/res/watchLauncher"),
    )
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin {
    jvmToolchain(17)
    sourceSets.getByName("main").kotlin.srcDir(
        layout.buildDirectory.dir("generated/sources/watchCore"),
    )
}
tasks.named("preBuild") { dependsOn(syncWatchSources, syncWatchLauncherResources) }
dependencies {
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.wear.tiles:tiles:1.6.2")
    implementation("androidx.concurrent:concurrent-futures:1.3.0")
    // Use the opt-in annotation version provided by the Tiles runtime.
    compileOnly("androidx.annotation:annotation-experimental")
    testImplementation("junit:junit:4.13.2")
}
