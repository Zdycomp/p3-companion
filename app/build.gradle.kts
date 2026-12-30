plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.zdycomp.p3companion"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.zdycomp.p3companion"
        minSdk = 30
        targetSdk = 35
        versionCode = 31
        versionName = "4.8.1"
    }

    buildTypes {
        // The published APK is this build: not debuggable, so a USB cable can't read the saved keys. Same signing key.
        debug {
            isDebuggable = false
        }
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
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // No libraries: the app uses only Android's own framework.
    testImplementation("junit:junit:4.13.2")
}
