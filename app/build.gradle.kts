plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "online.hamlog.mobile"
    compileSdk = 36
    defaultConfig {
        applicationId = "online.hamlog.mobile"
        minSdk = 24
        targetSdk = 36
        versionCode = 77
        versionName = "1.7.48"
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildTypes {
        getByName("release") {
            // Local test release is non-debuggable; use a production signing key before distribution.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

android.packaging.jniLibs.useLegacyPackaging = true

dependencies {
    implementation("androidx.webkit:webkit:1.18.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    testImplementation("junit:junit:4.13.2")
}

