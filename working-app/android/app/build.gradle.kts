plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val releaseStoreFile = System.getenv("SHOUTER_KEYSTORE_FILE")
val releaseStorePassword = System.getenv("SHOUTER_KEYSTORE_PASSWORD")
val releaseKeyAlias = System.getenv("SHOUTER_KEY_ALIAS")
val shouterVersionName = System.getenv("SHOUTER_VERSION_NAME") ?: "1.1.4"
val shouterVersionCode = System.getenv("SHOUTER_VERSION_CODE")?.toIntOrNull() ?: 1000014

val releaseKeyPassword = System.getenv("SHOUTER_KEY_PASSWORD")
    ?.takeIf { it.isNotBlank() }
    ?: releaseStorePassword

android {
    namespace = "com.shouter.app"
    compileSdk = 35

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.shouter.app"
        minSdk = 26
        targetSdk = 33
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = shouterVersionCode
        versionName = shouterVersionName
    }

    signingConfigs {
        if (releaseStoreFile != null && releaseStorePassword != null && releaseKeyAlias != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                // Include the legacy JAR signature for vendor installers that
                // still expect it, while retaining modern APK Signature Scheme v2.
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        getByName("release") {
            if (releaseStoreFile != null && releaseStorePassword != null && releaseKeyAlias != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation("androidx.webkit:webkit:1.9.0")
    implementation(project(":core"))
    implementation(project(":plugin-gpt-android"))
    implementation(project(":plugin-gpt-web"))
    implementation(project(":plugin-via-browser"))

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:core:1.6.1")
}
