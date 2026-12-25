plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val releaseStoreFile = System.getenv("SHOUTER_KEYSTORE_FILE")
val releaseStorePassword = System.getenv("SHOUTER_KEYSTORE_PASSWORD")
val releaseKeyAlias = System.getenv("SHOUTER_KEY_ALIAS")
val releaseKeyPassword = System.getenv("SHOUTER_KEY_PASSWORD") ?: releaseStorePassword

android {
    namespace = "com.shouter.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.shouter.pluginhost"
        minSdk = 26
        targetSdk = 32
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        if (releaseStoreFile != null && releaseStorePassword != null && releaseKeyAlias != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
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
    implementation(project(":core"))
    implementation(project(":plugin-gpt-android"))
    implementation(project(":plugin-gpt-web"))
    implementation(project(":plugin-via-browser"))

    testImplementation("junit:junit:4.13.2")
}
