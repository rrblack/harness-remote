import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing. Credentials live in android/local.properties (git-ignored):
// RELEASE_KEYSTORE, RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS, RELEASE_KEY_PASSWORD
// If the file or its entries are missing, release falls back to the debug key.
val keystoreProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasReleaseKey = keystoreProps.getProperty("RELEASE_KEYSTORE") != null

android {
    namespace = "dev.kyleporter.harnessremote"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.kyleporter.harnessremote"
        minSdk = 26
        targetSdk = 35
        versionCode = 267
        versionName = "1.6.212"
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("RELEASE_KEYSTORE"))
                storePassword = keystoreProps.getProperty("RELEASE_STORE_PASSWORD")
                keyAlias = keystoreProps.getProperty("RELEASE_KEY_ALIAS")
                keyPassword = keystoreProps.getProperty("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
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
        compose = true
    }

    lint {
        // AGP's NonNullableMutableLiveDataDetector crashes on ordinary call expressions
        // (IncompatibleClassChangeError at visitCallExpression; sometimes "Found class
        // KaCallableMemberCall, but interface was expected") and aborts the whole lint run.
        // Detector bug, not our code: disable this one check, everything else stays on.
        disable += "NullSafeMutableLiveData"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.01.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    // The revert arrow is Icons.AutoMirrored.Filled.Undo, which lives only in the extended set;
    // minify + shrinkResources strip every icon the app does not reference.
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // JVM unit tests (app/src/test): pure logic only, no emulator or device needed.
    // org.json is a real implementation for tests because android.jar's stub throws.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// Every release build runs the JVM unit tests first: a failing test blocks assembleRelease /
// bundleRelease, so a broken APK can never be built or released.
tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach {
    dependsOn("testReleaseUnitTest")
}
