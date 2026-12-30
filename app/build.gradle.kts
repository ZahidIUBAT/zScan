plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Optional custom signing setup. GitHub Actions (or a local build) can pass:
//   -PzscanKeystoreFile=... -PzscanKeystorePassword=...
//   -PzscanKeyAlias=... -PzscanKeyPassword=...
// Otherwise the bundled sideload key is used, so every CI/local release build keeps
// the same certificate and installs as an update over the previous one.
val customKeystore = providers.gradleProperty("zscanKeystoreFile").orNull
val customStorePassword = providers.gradleProperty("zscanKeystorePassword").orNull.orEmpty()
val customAlias = providers.gradleProperty("zscanKeyAlias").orNull.orEmpty()
val customKeyPassword = providers.gradleProperty("zscanKeyPassword").orNull.let {
    if (it.isNullOrBlank()) customStorePassword else it
}
val signedKeystore = if (customKeystore != null) {
    rootProject.file(customKeystore)
} else {
    rootProject.file("signing/zscan-ci-keystore.p12")
}
val signedStorePassword = if (customKeystore != null) customStorePassword else "zscanci"
val signedAlias = if (customKeystore != null) customAlias else "zscan"
val signedKeyPassword = if (customKeystore != null) customKeyPassword else "zscanci"
val hasSigningKey = signedKeystore.isFile

// One source of truth for the version: BUILD_VERSION.txt in the repository root, with
// the version name on line 1 and the version code on line 2. CI can override both with
// -PappVersionName / -PappVersionCode; a missing or malformed file is a build error.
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
        getByName("release") {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (hasSigningKey) signingConfigs.getByName("zscan") else null
        }
        getByName("debug") {
            // The debug APK keeps the debug certificate but reports its variant.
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
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.androidx.ui.tooling)
}
