import java.util.Base64

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Launcher icon: the logo ships as base64 text in assets (snapshot pushes
// are UTF-8 only, so no binary webp can be committed). Decode it into a
// generated res dir at build time and wire that dir into the main source
// set, so CI produces a real @mipmap/ic_launcher from the logo.
val logoB64File = layout.projectDirectory.file("src/main/assets/logo.webp.b64")
val generatedLogoResDir = layout.buildDirectory.dir("generated/logoRes")
val generateLogoRes by tasks.registering {
    inputs.file(logoB64File)
    outputs.dir(generatedLogoResDir)
    doLast {
        val bytes = Base64.getMimeDecoder()
            .decode(logoB64File.asFile.readText().trim())
        val root = generatedLogoResDir.get().asFile
        listOf(
            "mipmap-xxxhdpi/ic_launcher.webp",
            "mipmap-xxxhdpi/ic_launcher_round.webp",
            "mipmap-xxxhdpi/ic_launcher_foreground.webp",
            "drawable-nodpi/logo.webp",
        ).forEach { relative ->
            val out = root.resolve(relative)
            out.parentFile.mkdirs()
            out.writeBytes(bytes)
        }
    }
}
tasks.configureEach {
    if ((name.startsWith("merge") && name.endsWith("Resources")) ||
        (name.startsWith("process") && name.endsWith("Resources"))
    ) {
        dependsOn(generateLogoRes)
    }
}

android {
    namespace = "ir.onlywolf.vpn"
    compileSdk = 35

    sourceSets {
        getByName("main") {
            res.srcDir(generatedLogoResDir)
        }
    }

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
        // In CI this must NEVER fall back silently: every runner generates
        // a different debug key, so debug-signed releases cannot install
        // over each other ("package appears to be invalid"). Fail loudly
        // instead so a missing KEYSTORE_BASE64 secret is obvious.
        // Only guard release packaging: the workflow decodes the keystore
        // after unit tests, so KEYSTORE_PATH is legitimately unset during
        // testReleaseUnitTest even when the secrets exist.
        val packagingRelease = gradle.startParameter.taskNames.any {
            it.contains("assembleRelease") || it.contains("bundleRelease") ||
                it.contains("packageRelease")
        }
        if (packagingRelease &&
            System.getenv("GITHUB_ACTIONS") == "true" &&
            System.getenv("KEYSTORE_PATH").isNullOrBlank()
        ) {
            throw GradleException(
                "KEYSTORE_PATH is empty in CI: the KEYSTORE_BASE64 repository " +
                    "secret is missing or empty, so the release APK would be " +
                    "debug-signed with a throwaway key and could not install " +
                    "over the previous version. Add the signing secrets " +
                    "(KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, " +
                    "KEY_PASSWORD) under Settings > Secrets and variables > " +
                    "Actions and re-run."
            )
        }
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
