plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Every build on GitHub gets a higher number, so a new APK installs over the old one.
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "io.github.lucje81.homeyauto"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.lucje81.homeyauto"
        minSdk = 26
        targetSdk = 36
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
    }

    // Two versions of the car app, installable side by side:
    //   templates: Android Auto's own controls (switches, − and +); shown in the car only when installed from Google Play.
    //   media:     a media app (folders and "tracks"); shown in the car when installed by hand, with "Unknown sources".
    flavorDimensions += "car"
    productFlavors {
        create("templates") {
            dimension = "car"
        }
        create("media") {
            dimension = "car"
            applicationIdSuffix = ".media"
        }
    }

    // One fixed key, so every build installs over the previous one. It is in the repository on purpose: this app is
    // installed by hand (not from the Play Store), see the README.
    signingConfigs {
        create("homey") {
            storeFile = file("homey-auto.keystore")
            storePassword = "homeyauto"
            keyAlias = "homeyauto"
            keyPassword = "homeyauto"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("homey")
        }
        debug {
            signingConfig = signingConfigs.getByName("homey")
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
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.testLogging {
                events("failed")
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                showStandardStreams = false
            }
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-sse:4.12.0")

    "templatesImplementation"("androidx.car.app:app:1.7.0")
    "templatesImplementation"("androidx.car.app:app-projected:1.7.0")
    "mediaImplementation"("androidx.media:media:1.7.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    "testTemplatesImplementation"("androidx.car.app:app-testing:1.7.0")
}
