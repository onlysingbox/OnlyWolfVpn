plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "ir.onlywolf.vpn"
    compileSdk = 35

    defaultConfig {
        applicationId = "ir.onlywolf.vpn"
        minSdk = 26
        targetSdk = 35
        // CI passes VERSION_CODE (github.run_number + offset) so every build
        // has a higher versionCode and installs over the previous version.
        versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = System.getenv("VERSION_NAME") ?: "0.1"
        // arm64-v8a only, per project spec.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        // Stable release signing from CI secrets (env vars) so upgrades
        // install in place without uninstalling. When the env vars are
        // absent (local builds), release falls back to debug signing.
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS") ?: "onlywolf"
                keyPassword = System.getenv("KEY_PASSWORD")
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (System.getenv("KEYSTORE_PATH").isNullOrBlank()) {
                signingConfigs.getByName("debug")
            } else {
                signingConfigs.getByName("release")
            }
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
        jniLibs {
            // Native cores (libaether.so / libxray.so) are executables and must
            // be extracted to real files under nativeLibraryDir.
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(libs.androidx.activity.compose)
    // MainActivity uses androidx.core.content.ContextCompat directly; declare
    // it instead of relying on a transitive api export from activity-compose.
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
