plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("io.github.takahirom.roborazzi")
}

android {
    namespace = "com.dsr.t240ble"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dsr.t240ble"
        minSdk = 26
        targetSdk = 34
        // CI sets SHADO_VERSION_CODE (100 + run number). Builds on the developer's computer
        // count up from 4 below 100, so a CI release is always newer than any of them.
        val code = System.getenv("SHADO_VERSION_CODE")?.toIntOrNull() ?: 3
        versionCode = code
        versionName = "1.0.$code"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                it.enableAssertions = false   // the Opus decoder asserts on malformed input
                System.getProperty("probe.dir")?.let { d -> it.systemProperty("probe.dir", d) }
                System.getProperty("probe.tone")?.let { d -> it.systemProperty("probe.tone", d) }
                System.getProperty("probe.decode")?.let { d -> it.systemProperty("probe.decode", d) }
            }
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("io.github.jaredmdobson:concentus:1.0.2")   // pure-Java Opus decoder

    testImplementation(composeBom)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12.2")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.20.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.20.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
