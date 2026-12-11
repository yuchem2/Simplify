plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "dev.yoom.simplify"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "dev.yoom.simplify"
        minSdk = 34
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }
    // One key signs every build on every computer, so the phone takes updates from any of them and Google sign-in
    // keeps working (the Cloud project's Android OAuth client lists its SHA-1). It is kept out of the repository:
    // copy it to the same place on another computer (DEVELOPMENT.md › Android 앱 › 서명).
    val key = file(providers.gradleProperty("simplify.keystore").getOrElse("${System.getProperty("user.home")}/.android/simplify.keystore"))
    signingConfigs {
        if (key.exists()) create("simplify") {
            storeFile = key
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        signingConfigs.findByName("simplify")?.let { simplify ->
            debug { signingConfig = simplify }
            release { signingConfig = simplify }
        }
    }
    buildFeatures {
        compose = true
        // BuildConfig.DEBUG turns on the screenshot sample (PhoneSample) in debug builds only.
        buildConfig = true
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.room:room-runtime:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    // Google sign-in for Drive and Calendar (`Identity.getAuthorizationClient`).
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    // Home-screen widgets (dev.yoom.simplify.widget).
    implementation("androidx.glance:glance-appwidget:1.2.0")
}
