plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.hwang.grandeurheveobd"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.hwang.grandeurheveobd"
        minSdk = 23
        targetSdk = 34
        versionCode = 13
        versionName = "1.4.7"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
}
