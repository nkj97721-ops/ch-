plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.nkj97721.pagegate.d202612151218"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.nkj97721.pagegate.d202612151218"
        minSdk = 29
        targetSdk = 35
        versionCode = 202612151218
        versionName = "2026.12.15.1218"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
