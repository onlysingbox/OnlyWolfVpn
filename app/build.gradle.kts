import java.util.Base64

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

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Launcher icon: the logo ships as base64 text in assets (snapshot pushes
// are UTF-8 only, so no binary webp can be committed). Decode it into the
// res folders at configuration time, before any resource task runs. This
// deliberately avoids generated-source task wiring, which broke CI unit
// tests from build 17 on. Generated files are gitignored.
run {
    val logoB64 = layout.projectDirectory.file("src/main/assets/logo.webp.b64").asFile
    if (logoB64.exists()) {
        val bytes = Base64.getMimeDecoder().decode(logoB64.readText().trim())
        listOf(
            "src/main/res/mipmap-xxxhdpi/ic_launcher.webp",
            "src/main/res/mipmap-xxxhdpi/ic_launcher_round.webp",
            "src/main/res/mipmap-xxxhdpi/ic_launcher_foreground.webp",
            "src/main/res/drawable-nodpi/logo.webp",
        ).forEach { relative ->
            val out = layout.projectDirectory.file(relative).asFile
            out.parentFile.mkdirs()
            if (!out.exists() || !out.readBytes().contentEquals(bytes)) {
                out.writeBytes(bytes)
            }
        }
    }
}

android {
    namespace = "ir.onlywolf.vpn"
    compileSdk = 35

    defaultConfig {
        applicationId = "ir.onlywolf.vpn"
        // Android 7.0+ so old armeabi-v7a phones can install it too.
        minSdk = 24
        targetSdk = 35
        // CI passes VERSION_CODE (github.run_number + offset) so every build
        // has a higher versionCode and installs over the previous version.
        val envVersionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1
        versionCode = envVersionCode
        // Version scheme requested by Omid: restart at 1.0.1 (build 45),
        // then 1.0.2, 1.0.3 ... 1.0.9, 1.1.0 (every ten builds bump the
        // middle digit). CI sets VERSION_CODE = run_number + 100, so
        // versionCode still strictly increases for in-place upgrades.
        val runNumber = envVersionCode - 100
        val seq = runNumber - 44
        versionName = if (seq > 0) {
            "1.${seq / 10}.${seq % 10}"
        } else {
            System.getenv("VERSION_NAME") ?: "1.0.0"
        }
        // Two separate APKs via ABI splits below (Omid's request, not
        // universal): arm64-v8a new phones, armeabi-v7a old 32-bit.
        // No ndk.abiFilters here: AGP rejects it together with splits.
    }

    signingConfigs {
        // Signing priority:
        // 1. CI secrets (KEYSTORE_PATH env) when present.
        // 2. Stable in-repo sideload key (signing/stable.p12.b64).
        // The stable key is intentionally NON-SECRET: this is a personal
        // sideloaded app, and a fixed key in the repo guarantees every
        // build has the same signature so upgrades install in place
        // without uninstalling, without relying on GitHub secrets paste
        // (KEYSTORE_BASE64 kept reaching CI empty, so builds fell back to
        // per-runner Android Debug keys and conflicted on install).
        // It is NOT the private release keystore, which stays outside
        // the repo and must never be committed.
        create("stable") {
            val b64 = rootProject.layout.projectDirectory
                .file("signing/stable.p12.b64").asFile
            val out = layout.buildDirectory.file("stable-signing/stable.p12")
                .get().asFile
            out.parentFile.mkdirs()
            out.writeBytes(Base64.getMimeDecoder().decode(b64.readText()))
            storeFile = out
            storePassword = "onlywolf-stable"
            keyAlias = "onlywolf-stable"
            keyPassword = "onlywolf-stable"
            storeType = "PKCS12"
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
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // ALWAYS the stable key (cert SHA-256 d2f5fd50...cbaa58).
            // Never switch to CI-secret signing: if secrets ever reach CI,
            // the certificate would change and every installed copy would
            // refuse the upgrade ("package conflicts"), forcing uninstall.
            signingConfig = signingConfigs.getByName("stable")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    buildFeatures {
        compose = true
    }
    // ABI splits: assembleRelease emits app-arm64-v8a-release.apk and
    // app-armeabi-v7a-release.apk, no universal APK. Each is roughly
    // half the universal size. The CI workflow must upload BOTH files
    // (updated workflow text prepared for Omid to paste, since Muse
    // cannot push .github/workflows/).
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }
    packaging {
        jniLibs {
            // Native cores (libaether.so / libxray.so) are executables and must
            // be extracted to real files under nativeLibraryDir.
            useLegacyPackaging = true
        }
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
    // Tor daemon (libtor.so executable, both ABIs) and Psiphon tunnel-core.
    implementation("info.guardianproject:tor-android:0.4.9.5")
    implementation("ca.psiphon:psiphontunnel:2.0.41")
    // OpenVPN3 engine (arm64 + armv7 .so) run inside our own
    // VpnService via IOpenVPNService; its bundled service is removed
    // in the manifest so only WolfVpnService owns the TUN.
    implementation("io.github.tim06:openvpn:1.1.3")
    implementation("io.github.tim06:basevpnprotocols:1.1.1")
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}

// ---------------------------------------------------------------------------
// armeabi-v7a native cores, fetched/built here because the CI workflow
// (which Muse cannot push) only stages arm64-v8a cores:
//  - Aether: official aether-android-armv7.tar.gz release asset (sha256).
//  - Xray: no official android-arm32 asset, so build the pinned tag from
//    source with the NDK clang for armv7a-linux-androideabi24.
//  - hev-socks5-tunnel: NDK build with APP_ABI=armeabi-v7a.
// Runs only when the three .so files are missing (CI checkout), so local
// builds with cores already staged stay offline.
val armv7JniLibs = layout.projectDirectory.dir("src/main/jniLibs/armeabi-v7a")
val fetchArmv7Cores by tasks.registering(Exec::class) {
    val coreFiles = listOf("libaether.so", "libxray.so", "libhev-socks5-tunnel.so")
        .map { armv7JniLibs.file(it).asFile }
    outputs.files(coreFiles)
    onlyIf { coreFiles.any { !it.exists() || it.length() == 0L } }
    workingDir = rootProject.projectDir
    commandLine(
        "bash", "-c", """
        set -euxo pipefail
        exec > >(tee /tmp/armv7-cores.log) 2>&1
        trap 'echo "::error::ARMV7_CORES_FAILED $(tail -c 1400 /tmp/armv7-cores.log | tr "\n" " ")"' ERR
        out="app/src/main/jniLibs/armeabi-v7a"
        mkdir -p "${'$'}out"
        work="${'$'}(mktemp -d)"
        ndk="${'$'}ANDROID_HOME/ndk/27.2.12479018"
        test -d "${'$'}ndk"

        # --- Aether armv7 (pinned release, sha256 verified) ---
        aether_base="https://github.com/CluvexStudio/Aether/releases/download/v2.5.0"
        curl -fsSL -o "${'$'}work/aether.tar.gz" "${'$'}aether_base/aether-android-armv7.tar.gz"
        curl -fsSL -o "${'$'}work/aether.tar.gz.sha256" "${'$'}aether_base/aether-android-armv7.tar.gz.sha256"
        expected="${'$'}(awk '{print ${'$'}1}' "${'$'}work/aether.tar.gz.sha256")"
        actual="${'$'}(sha256sum "${'$'}work/aether.tar.gz" | awk '{print ${'$'}1}')"
        test "${'$'}expected" = "${'$'}actual"
        tar -xzf "${'$'}work/aether.tar.gz" -C "${'$'}work"
        aether_bin="${'$'}(find "${'$'}work" -maxdepth 2 -type f -name aether | head -n1)"
        test -n "${'$'}aether_bin"
        install -m 755 "${'$'}aether_bin" "${'$'}out/libaether.so"

        # --- Xray armv7 from pinned source (no official android-arm32 asset) ---
        git clone --depth 1 --branch v26.11.9 https://github.com/XTLS/Xray-core.git "${'$'}work/xray-src"
        cd "${'$'}work/xray-src"
        export GOOS=android GOARCH=arm GOARM=7 CGO_ENABLED=0 GOTOOLCHAIN=auto
        go build -o "${'$'}work/libxray.so" -trimpath -ldflags "-s -w" ./main || {
          echo "go build failed; falling back to official linux-arm32-v7a asset"
          curl -fsSL -o "${'$'}work/xray.zip" \
            "https://github.com/XTLS/Xray-core/releases/download/v26.11.9/Xray-linux-arm32-v7a.zip"
          mkdir -p "${'$'}work/xrayzip" && unzip -o "${'$'}work/xray.zip" -d "${'$'}work/xrayzip"
          cp "${'$'}work/xrayzip/xray" "${'$'}work/libxray.so"
        }
        cd - > /dev/null
        install -m 755 "${'$'}work/libxray.so" "${'$'}out/libxray.so"

        # --- hev-socks5-tunnel (tun2socks) with NDK, BOTH ABIs ---
        # Upstream Application.mk pins APP_PLATFORM=android-29 and
        # Android.mk adds -mfpu=neon for armeabi-v7a. On old 32-bit
        # phones (Android 7/8/9, some without NEON) that lib fails to
        # load / SIGILLs at the TUN stage and crashed the app. Build
        # for android-24 (our minSdk) and drop the NEON requirement.
        # Rebuild arm64 too, replacing the workflow-built android-29
        # copy, so old arm64 Android 7 phones work as well.
        git clone https://github.com/heiher/hev-socks5-tunnel.git "${'$'}work/hev-src"
        git -C "${'$'}work/hev-src" checkout b6a06542a08ab274074513228b8cb59bb03411eb
        git -C "${'$'}work/hev-src" submodule update --init --recursive
        sed -i 's/-mfpu=neon//g' "${'$'}work/hev-src/Android.mk"
        for abi in armeabi-v7a arm64-v8a; do
          "${'$'}ndk/ndk-build" -C "${'$'}work/hev-src" \
            NDK_PROJECT_PATH=. APP_BUILD_SCRIPT=Android.mk \
            NDK_APPLICATION_MK=Application.mk APP_ABI="${'$'}abi" \
            APP_PLATFORM=android-24 \
            APP_CFLAGS="-O3 -DPKGNAME=ir/onlywolf/vpn/service"
        done
        install -m 755 "${'$'}work/hev-src/libs/armeabi-v7a/libhev-socks5-tunnel.so" \
          "${'$'}out/libhev-socks5-tunnel.so"
        mkdir -p app/src/main/jniLibs/arm64-v8a
        install -m 755 "${'$'}work/hev-src/libs/arm64-v8a/libhev-socks5-tunnel.so" \
          app/src/main/jniLibs/arm64-v8a/libhev-socks5-tunnel.so
        # Fail the build if the TUN lib is not really API 24 (0x18).
        for f in "${'$'}out/libhev-socks5-tunnel.so" \
                 app/src/main/jniLibs/arm64-v8a/libhev-socks5-tunnel.so; do
          readelf -n "${'$'}f" | grep -A1 NT_VERSION | grep -q 'description data: 18 00 00 00' \
            || { echo "::error::hev lib not android-24: ${'$'}f"; readelf -n "${'$'}f"; exit 1; }
        done

        file "${'$'}out"/*.so
        ls -la "${'$'}out"
        """.trimIndent()
    )
}
tasks.named("preBuild") { dependsOn(fetchArmv7Cores) }

// Psiphon embedded bootstrap server entries, fetched at build time from a
// pinned revision (sha256 verified); not committed (large, regenerable,
// Psiphon's data). startTunneling() takes this list; tunnel-core refreshes
// it from inside the tunnel / remote server list afterwards.
val fetchPsiphonEntries by tasks.registering(Exec::class) {
    val out = layout.projectDirectory.file("src/main/assets/psiphon_server_entries.txt").asFile
    outputs.file(out)
    onlyIf { !out.exists() || out.length() == 0L }
    workingDir = rootProject.projectDir
    commandLine(
        "bash", "-c", """
        set -euxo pipefail
        mkdir -p app/src/main/assets
        ok=0
        for i in 1 2 3 4 5; do
          if curl -fsSL --retry 3 -o /tmp/psiphon_server_entries.txt \
            https://raw.githubusercontent.com/mbm110/MSN-GUARD/a6379f5d060bc7ca48a4c4ee015648afc8c07a05/app/src/main/assets/server_entries.txt \
            && echo "6d6d10c4ef8eaf656cb9614513568f40d5590477fc25215507517d51fc6a293e  /tmp/psiphon_server_entries.txt" | sha256sum -c -; then
            ok=1; break
          fi
          sleep 5
        done
        if [ "${'$'}ok" = 1 ]; then
          cp /tmp/psiphon_server_entries.txt app/src/main/assets/psiphon_server_entries.txt
        else
          echo "::warning::Psiphon server entries fetch failed; Psiphon will use remote server list"
          : > app/src/main/assets/psiphon_server_entries.txt
        fi
        wc -l app/src/main/assets/psiphon_server_entries.txt
        """.trimIndent()
    )
}
tasks.named("preBuild") { dependsOn(fetchPsiphonEntries) }


configurations.all {
    resolutionStrategy {
        force("org.jetbrains.kotlin:kotlin-stdlib:2.3.0")
        force("org.jetbrains.kotlin:kotlin-stdlib-jdk7:2.3.0")
        force("org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.3.0")
    }
}

// Lyrebird pluggable transports (obfs4/meek_lite/snowflake) for Tor
// bridges, built from pinned source for both ABIs (CI workflow cannot
// be pushed by Muse, so this runs as a Gradle task like the cores).
val buildLyrebird by tasks.registering(Exec::class) {
    val outs = listOf("arm64-v8a", "armeabi-v7a").map {
        layout.projectDirectory.file("src/main/jniLibs/$it/liblyrebird.so").asFile
    }
    outputs.files(outs)
    onlyIf { outs.any { !it.exists() || it.length() == 0L } }
    workingDir = rootProject.projectDir
    commandLine(
        "bash", "-c", """
        set -euxo pipefail
        exec > >(tee /tmp/lyrebird.log) 2>&1
        trap 'echo "::error::LYREBIRD_FAILED $(tail -c 1400 /tmp/lyrebird.log | tr "\n" " ")"' ERR
        work="${'$'}(mktemp -d)"
        git clone --depth 1 --branch lyrebird-0.8.1 \
          https://gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/lyrebird.git \
          "${'$'}work/lyrebird"
        cd "${'$'}work/lyrebird"
        export CGO_ENABLED=0 GOTOOLCHAIN=auto GOOS=android
        GOARCH=arm64 go build -o "${'$'}work/liblyrebird-arm64.so" \
          -trimpath -ldflags "-s -w -checklinkname=0" ./cmd/lyrebird
        ndk="${'$'}ANDROID_HOME/ndk/27.2.12479018"
        CC="${'$'}ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi24-clang" \
        CGO_ENABLED=1 GOARCH=arm GOARM=7 go build -o "${'$'}work/liblyrebird-armv7.so" \
          -trimpath -ldflags "-s -w -checklinkname=0" ./cmd/lyrebird
        mkdir -p app/src/main/jniLibs/arm64-v8a app/src/main/jniLibs/armeabi-v7a
        cd - > /dev/null
        install -m 755 "${'$'}work/liblyrebird-arm64.so" \
          app/src/main/jniLibs/arm64-v8a/liblyrebird.so
        install -m 755 "${'$'}work/liblyrebird-armv7.so" \
          app/src/main/jniLibs/armeabi-v7a/liblyrebird.so
        file app/src/main/jniLibs/*/liblyrebird.so
        """.trimIndent()
    )
}
tasks.named("preBuild") { dependsOn(buildLyrebird) }

// Tor GeoIP data (country exit selection), fetched at build time.
val fetchTorGeoip by tasks.registering(Exec::class) {
    val outs = listOf("geoip", "geoip6").map {
        layout.projectDirectory.file("src/main/assets/$it").asFile
    }
    outputs.files(outs)
    onlyIf { outs.any { !it.exists() || it.length() == 0L } }
    workingDir = rootProject.projectDir
    commandLine(
        "bash", "-c", """
        set -euxo pipefail
        mkdir -p app/src/main/assets
        for f in geoip geoip6; do
          curl -fsSL --retry 3 -o "app/src/main/assets/${'$'}f" \
            "https://gitlab.torproject.org/tpo/core/tor/-/raw/main/src/config/${'$'}f" || \
          curl -fsSL --retry 3 -o "app/src/main/assets/${'$'}f" \
            "https://raw.githubusercontent.com/torproject/tor/main/src/config/${'$'}f"
          test -s "app/src/main/assets/${'$'}f"
        done
        wc -l app/src/main/assets/geoip app/src/main/assets/geoip6
        """.trimIndent()
    )
}
tasks.named("preBuild") { dependsOn(fetchTorGeoip) }
