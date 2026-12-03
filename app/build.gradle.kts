import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.movelock.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.movelock.app"
        minSdk = 28
        targetSdk = 36
        versionCode = 5
        versionName = "1.4"
    }

    // Permanent signing key: signing/movelock-release.p12 (alias "movelock"), password in
    // signing/password.txt. Can be overridden with MOVELOCK_KEYSTORE / MOVELOCK_KEYSTORE_PASSWORD.
    val keystorePath = System.getenv("MOVELOCK_KEYSTORE")
        ?: rootProject.file("signing/movelock-release.p12").takeIf { it.exists() }?.path
    val keystorePassword = System.getenv("MOVELOCK_KEYSTORE_PASSWORD")
        ?: rootProject.file("signing/password.txt").takeIf { it.exists() }?.readText()?.trim()
    val permanent = if (!keystorePath.isNullOrBlank() && !keystorePassword.isNullOrBlank()) {
        signingConfigs.create("permanent") {
            storeFile = file(keystorePath)
            storePassword = keystorePassword
            storeType = "pkcs12"
            keyAlias = "movelock"
            keyPassword = keystorePassword
        }
    } else null

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = permanent ?: signingConfigs.getByName("debug")
        }
        debug {
            if (permanent != null) signingConfig = permanent
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-ktx:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("com.google.android.material:material:1.13.0")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
