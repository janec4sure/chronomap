plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    androidTarget()
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework { baseName = "ComposeApp"; isStatic = true }
    }
    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation(compose.components.resources)
            implementation(libs.kotlinx.coroutines.core)
        }
        androidMain.dependencies { implementation(libs.androidx.activity.compose) }
    }
}

android {
    namespace = "eu.chronomap.app"
    compileSdk = 35
    defaultConfig { applicationId = "eu.chronomap.app"; minSdk = 26; targetSdk = 35; versionCode = 12; versionName = "0.2.10" }

    // Keep debug APK signatures stable across local builds and GitHub Actions.
    // This is intentionally a public debug key, not a production release key.
    signingConfigs {
        create("stableDebug") {
            storeFile = rootProject.file("signing/chronomap-debug.keystore")
            storePassword = "chronomap-debug"
            keyAlias = "chronomap-debug"
            keyPassword = "chronomap-debug"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("stableDebug") }
    }
}

compose.resources {
    packageOfResClass = "eu.chronomap.app.generated.resources"
}
