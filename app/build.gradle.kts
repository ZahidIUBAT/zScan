plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Optional signing setup. GitHub Actions (or a local build) can pass:
//   -PzscanKeystoreFile=path/to/keystore.p12
//   -PzscanKeystorePassword=... -PzscanKeyAlias=... -PzscanKeyPassword=...
// When no keystore is supplied the release build uses the bundled sideload key
// (signing/zscan-ci-keystore.p12), so consecutive builds keep the same signature
// and install as updates. The bundled key is public — anyone can sign with it —
// so set the ZSCAN_KEYSTORE_* repository secrets for a private release key.
val customKeystore = providers.gradleProperty("zscanKeystoreFile").orNull
val customStorePassword = providers.gradleProperty("zscanKeystorePassword").orNull.orEmpty()
val customAlias = providers.gradleProperty("zscanKeyAlias").orNull.orEmpty()
val customKeyPassword = providers.gradleProperty("zscanKeyPassword").orNull.let {
    if (it.isNullOrBlank()) customStorePassword else it
}

// Fall back to the bundled sideload key so every local/CI release build is signed
// with the same certificate and installs as an update over the previous one.
val signedKeystore = if (customKeystore != null) {
    rootProject.file(customKeystore)
} else {
    rootProject.file("signing/zscan-ci-keystore.p12")
}
val signedStorePassword = if (customKeystore != null) customStorePassword else "zscanci"
val signedAlias = if (customKeystore != null) customAlias else "zscan"
val signedKeyPassword = if (customKeystore != null) customKeyPassword else "zscanci"
val hasSigningKey = signedKeystore.exists()

// One source of truth for the version: BUILD_VERSION.txt in the project root, holding
// the version name on line 1 and the version code on line 2. CI and local builds may still
// override both with -PappVersionName / -PappVersionCode, but a build that forgets to pass
// them must not silently fall back to 1.0.0 / code 1 — an APK that cannot install over any
// earlier release ("App not installed", no explanation) and that reports the wrong version
// in every crash report. A missing or malformed file is now a build error instead.
val versionFile = rootProject.file("BUILD_VERSION.txt")
val versionLines = if (versionFile.isFile) {
    versionFile.readLines().map { it.trim().removePrefix("\uFEFF") }.filter { it.isNotEmpty() }
} else {
    emptyList()
}
val fileVersionName = versionLines.getOrNull(0).orEmpty()
val fileVersionCode = versionLines.getOrNull(1).orEmpty()
require(fileVersionName.isNotEmpty() && (fileVersionCode.toIntOrNull() ?: 0) > 0) {
    "BUILD_VERSION.txt must hold the version name on line 1 and the version code (> 0) on line 2; " +
        "found name='$fileVersionName' code='$fileVersionCode' in ${versionFile.absolutePath}"
}

android {
    namespace = "com.zahid.scan"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.zahid.scan"
        minSdk = 26
        targetSdk = 34
        versionCode = providers.gradleProperty("appVersionCode").orElse(fileVersionCode).get().toInt()
        versionName = providers.gradleProperty("appVersionName").orElse(fileVersionName).get()
        ndk {
            // Redmi Note 13 Pro 5G is arm64; keep the APK small.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        if (hasSigningKey) {
            create("zscan") {
                storeFile = signedKeystore
                storePassword = signedStorePassword
                keyAlias = signedAlias
                keyPassword = signedKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (hasSigningKey) signingConfigs.getByName("zscan") else null
        }
        getByName("debug") {
            versionNameSuffix = "-debug"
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
    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.opencv)
    // Offline OCR (Tesseract 5, OpenMP variant for multi-core phones).
    // Via JitPack — see settings.gradle.kts. Language data ships in assets.
    implementation("cz.adaptech.tesseract4android:tesseract4android-openmp:4.9.0")
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.androidx.ui.tooling)
    // Plain JUnit for the JVM unit tests — nothing there touches Android, so no
    // Robolectric and no emulator are needed.
    testImplementation("junit:junit:4.13.2")
}
