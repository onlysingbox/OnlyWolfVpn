plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// The logo is committed as base64 text (snapshot pushes are UTF-8 only) and
// decoded here into the standard res folders: launcher icons + in-app
// drawable. The decoded .webp files are gitignored and never committed.
val decodeLogo = tasks.register("decodeLogo") {
    val b64File = layout.projectDirectory.file("src/main/assets/logo.webp.b64")
    val relPaths = listOf(
        "mipmap-xxxhdpi/ic_launcher.webp",
        "mipmap-xxxhdpi/ic_launcher_round.webp",
        "drawable-nodpi/logo.webp",
    )
    val outFiles = relPaths.map { layout.projectDirectory.file("src/main/res/$it") }
    inputs.file(b64File)
    outputs.files(outFiles)
    doLast {
        val bytes = java.util.Base64.getDecoder().decode(
            b64File.asFile.readText().filterNot { it.isWhitespace() }
        )
        outFiles.forEach { out ->
            val target = out.asFile
            target.parentFile.mkdirs()
            target.writeBytes(bytes)
        }
    }
}

// Make sure the logo resources exist before any resource merge/process task.
// (matching/configureEach is lazy: AGP creates these tasks after evaluation,
// so tasks.named("preBuild") here would fail configuration.)
tasks.matching {
    it.name.contains("Resources") || it.name == "preBuild" ||
        it.name.startsWith("compile") || it.name.contains("RFile") ||
        it.name.startsWith("package") || it.name.startsWith("merge") ||
        it.name.startsWith("process")
}.configureEach { dependsOn(decodeLogo) }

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
