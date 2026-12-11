import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.iaw16m.diag"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.iaw16m.diag"
        minSdk = 26
        targetSdk = 35
        versionCode = 25
        versionName = "0.10.0"
    }
    // Signing details live in keystore.properties, which is git-ignored. Without that file the
    // build falls back to the standard Android debug key.
    val keystoreProps = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
        Properties().apply { f.inputStream().use { load(it) } }
    }
    signingConfigs {
        if (keystoreProps != null) create("own") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        val signing = signingConfigs.findByName("own") ?: signingConfigs.getByName("debug")
        debug { signingConfig = signing }
        release {
            isMinifyEnabled = false
            signingConfig = signing
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    lint { checkReleaseBuilds = false; abortOnError = false }
    testOptions { unitTests { isIncludeAndroidResources = true } }
}

// Robolectric normally downloads its copy of Android by itself. Where that is not possible, point
// ROBOLECTRIC_DEPS at a folder holding the android-all-instrumented jar and it runs offline.
tasks.withType<Test>().configureEach {
    // lets the screenshot test read pixels back from the simulated screen
    systemProperty("robolectric.pixelCopyRenderMode", "hardware")
    System.getenv("ROBOLECTRIC_DEPS")?.let {
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", it)
    }
}

dependencies {
    implementation(project(":core"))
    implementation("com.github.mik3y:usb-serial-for-android:3.9.0")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")

    // The app is run on a simulated Android in the unit tests, so start-up crashes show up on the bench.
    testImplementation(testFixtures(project(":core")))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
