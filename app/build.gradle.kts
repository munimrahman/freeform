plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Every CI run gets a higher version code, so a new APK installs over the old one.
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.munim.freeform"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.munim.freeform"
        minSdk = 30
        targetSdk = 35
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // A fixed key, so every build can be installed as an update without uninstalling.
    signingConfigs {
        create("fixed") {
            storeFile = file("freeform.keystore")
            storePassword = "freeform"
            keyAlias = "freeform"
            keyPassword = "freeform"
        }
    }

    buildTypes {
        release {
            // No shrinking: the Shizuku user service is loaded by class name.
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
        debug {
            signingConfig = signingConfigs.getByName("fixed")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
