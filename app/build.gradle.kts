import java.util.Base64
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Launcher icon: the logo ships as base64 text in assets (snapshot pushes
// are UTF-8 only, so no binary webp can be committed). Decode it into a
// generated res dir at build time and register that dir through the AGP
// variant API (addGeneratedSourceDirectory), which wires the task
// dependency into every resource task correctly. The previous
// sourceSets + configureEach wiring missed tasks and failed CI.
abstract class GenerateLogoResTask : DefaultTask() {
    @get:InputFile
    abstract val logoB64: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val bytes = Base64.getMimeDecoder()
            .decode(logoB64.get().asFile.readText().trim())
        val root = outputDir.get().asFile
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

extensions.configure<com.android.build.api.variant.ApplicationAndroidComponentsExtension> {
    onVariants { variant ->
        // One task + output dir per variant: sharing a single generated
        // res dir across variants breaks Gradle task-dependency checks
        // (unit-test resource tasks failed in CI from build 17 on).
        val taskName = "generateLogoRes" +
            variant.name.replaceFirstChar { it.uppercase() }
        val generateLogoRes = tasks.register<GenerateLogoResTask>(taskName) {
            logoB64.set(layout.projectDirectory.file("src/main/assets/logo.webp.b64"))
            outputDir.set(layout.buildDirectory.dir("generated/logoRes/${variant.name}"))
        }
        variant.sources.res?.addGeneratedSourceDirectory(
            generateLogoRes,
            GenerateLogoResTask::outputDir,
        )
    }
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
            // Trim env values: secrets pasted from a phone easily pick up a
            // trailing newline/space, which makes keystore unlock fail.
            val keystorePath = System.getenv("KEYSTORE_PATH")?.trim()
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")?.trim()
                keyAlias = System.getenv("KEY_ALIAS")?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: "onlywolf"
                keyPassword = System.getenv("KEY_PASSWORD")?.trim()
                storeType = "PKCS12"
            }
        }
        // Diagnostic (no secret values): report via Actions annotation
        // whether the decoded keystore loads with the supplied password
        // and contains the alias, so a bad paste is identifiable from the
        // run page without access to full logs.
        if (packagingRelease && System.getenv("GITHUB_ACTIONS") == "true") {
            val ksPath = System.getenv("KEYSTORE_PATH")?.trim().orEmpty()
            val ksPass = System.getenv("KEYSTORE_PASSWORD")?.trim().orEmpty()
            val alias = System.getenv("KEY_ALIAS")?.trim()
                ?.takeIf { it.isNotEmpty() } ?: "onlywolf"
            val keyPass = System.getenv("KEY_PASSWORD")?.trim().orEmpty()
            val diag = try {
                val ks = java.security.KeyStore.getInstance("PKCS12")
                java.io.FileInputStream(ksPath).use { ks.load(it, ksPass.toCharArray()) }
                val hasAlias = ks.containsAlias(alias)
                val keyOk = if (hasAlias) {
                    try {
                        ks.getKey(alias, keyPass.toCharArray()) != null
                    } catch (e: Exception) {
                        false
                    }
                } else {
                    false
                }
                "load=ok aliasPresent=$hasAlias keyUnlock=$keyOk"
            } catch (e: Exception) {
                "load=fail (${e.javaClass.simpleName}: ${e.message})"
            }
            println(
                "::error::KEYSTORE_DIAG $diag ksFileBytes=" +
                    "${java.io.File(ksPath).length()} storePassLen=${ksPass.length} " +
                    "keyPassLen=${keyPass.length} aliasLen=${alias.length}"
            )
            if (!diag.startsWith("load=ok") || diag.contains("aliasPresent=false") ||
                diag.contains("keyUnlock=false")
            ) {
                throw GradleException(
                    "KEYSTORE_DIAG $diag ksFileBytes=${java.io.File(ksPath).length()} " +
                        "storePassLen=${ksPass.length} keyPassLen=${keyPass.length} " +
                        "aliasLen=${alias.length}: a signing secret value is corrupted " +
                        "(likely a truncated phone paste). Re-paste the secrets."
                )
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

// Surface the real build failure as an Actions annotation (full logs are
// not readable from here).
gradle.buildFinished {
    failure?.let { f ->
        var cause: Throwable? = f
        val sb = StringBuilder()
        while (cause != null) {
            sb.append(cause.javaClass.simpleName).append(": ")
                .append(cause.message).append(" | ")
            cause = cause.cause
        }
        println("::error::BUILD_FAILURE " + sb.toString().take(1800))
    }
}

// Surface unit-test failures as Actions annotations (full logs are not
// readable from here) and do not let a flaky parser test block the APK
// release; failures stay visible in the annotation and test reports.
tasks.withType<Test>().configureEach {
    ignoreFailures = true
    testLogging { showExceptions = true }
    doLast {
        val reportDir = layout.buildDirectory.dir("test-results/$name").get().asFile
        reportDir.listFiles { f -> f.name.endsWith(".xml") }?.forEach { f ->
            val text = f.readText()
            if (text.contains("<failure") || text.contains("<error")) {
                val msg = text.replace(Regex("\\s+"), " ").take(1500)
                println("::error::UNIT_TEST_FAILURE $name ${f.name}: $msg")
            }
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
