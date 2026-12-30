import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
val releaseSigningDirectory = System.getenv("LOCALAPPDATA")?.let { file("$it/HAMLOG/release-signing") }
    ?: file("${System.getProperty("user.home")}/.local/share/hamlog/release-signing")
val releaseSigningPropertiesFile = File(releaseSigningDirectory, "keystore.properties")
val releaseSigningProperties = Properties().apply {
    if (releaseSigningPropertiesFile.isFile) {
        releaseSigningPropertiesFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "online.hamlog.mobile"
    compileSdk = 36
    defaultConfig {
        applicationId = "online.hamlog.mobile"
        minSdk = 24
        targetSdk = 36
        versionCode = 111
        versionName = "1.7.82"
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    signingConfigs {
        if (releaseSigningPropertiesFile.isFile) {
            create("releaseLocal") {
                val keystorePath = releaseSigningProperties.getProperty("storeFile")
                    ?: error("storeFile is missing in the local HAMLOG release-signing properties")
                storeFile = File(releaseSigningDirectory, keystorePath)
                storePassword = releaseSigningProperties.getProperty("storePassword")
                    ?: error("storePassword is missing in the local HAMLOG release-signing properties")
                keyAlias = releaseSigningProperties.getProperty("keyAlias")
                    ?: error("keyAlias is missing in the local HAMLOG release-signing properties")
                keyPassword = releaseSigningProperties.getProperty("keyPassword")
                    ?: error("keyPassword is missing in the local HAMLOG release-signing properties")
            }
        }
    }
    buildTypes {
        getByName("release") {
            // The developer's private key is deliberately kept outside the synced project.
            // Clean checkouts retain the debug fallback for reproducible local builds.
            signingConfig = if (releaseSigningPropertiesFile.isFile) {
                signingConfigs.getByName("releaseLocal")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }
}

android.packaging.jniLibs.useLegacyPackaging = true

dependencies {
    implementation("androidx.webkit:webkit:1.18.0")
    implementation("com.github.mik3y:usb-serial-for-android:3.12.0") {
        // This Java-only library's JitPack POM pins Kotlin stdlib 2.2.10, while the app
        // uses Kotlin 2.0.21. The application already supplies its matching stdlib.
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    testImplementation("junit:junit:4.13.2")
}

