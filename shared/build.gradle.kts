plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKmpLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
}

// The permanent test-vector check (docs/VAULT_FORMAT.md §12) reads testvectors/
// at the repository root. VAULT_REGENERATE_VECTORS=1 makes the generator rewrite
// those files instead of comparing against them; it is an input so that setting
// it reruns the test rather than reusing a cached result.
val testVectorsDir = rootProject.layout.projectDirectory.dir("testvectors")
tasks.withType<Test>().configureEach {
    // Separate processes, so tests share no memory; their files are in their own temp folders. Regenerating
  // the vectors writes into testvectors/, so that stays at one.
  maxParallelForks = if (providers.environmentVariable("VAULT_REGENERATE_VECTORS").isPresent) 1
      else (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
  systemProperty("vault.testvectors", testVectorsDir.asFile.absolutePath)
    // BackupOnlyRandomTest: that many new seeds instead of its fixed ones (docs/DESIGN_CLOUD_1.md, part I).
    providers.gradleProperty("vault.longRandom").orNull?.let { systemProperty("vault.longRandom", it) }
    inputs.files(fileTree(testVectorsDir)).withPropertyName("testvectors")
    // BrandResourcesTest (P8.2) reads the launcher icon and launch colours from the app module.
    inputs.files(fileTree(rootProject.layout.projectDirectory.dir("androidApp/src/main/res"))).withPropertyName("brandResources")
    // DisguiseResourcesTest (P15.4) reads the app's source manifest.
    inputs.files(rootProject.layout.projectDirectory.file("androidApp/src/main/AndroidManifest.xml")).withPropertyName("appManifest")
    // P34: the scanner's corner model and its licences are checked by ScanCornerModelFileTest.
    inputs.files(fileTree(rootProject.layout.projectDirectory.dir("androidApp/src/main/assets"))).withPropertyName("appAssets")
    // The *SourceTests read these as text: Swift, and Kotlin that the JVM doesn't compile. Without them a change to such a file
    // alone was answered with the last run's results.
    for (path in listOf("iosApp", "shared/src", "androidApp/src", "docs/licenses", "tools")) {
        inputs.files(fileTree(rootProject.layout.projectDirectory.dir(path)) { exclude("**/build/**", "**/xcuserdata/**", "**/node_modules/**") })
            .withPropertyName("readAsText-" + path.replace('/', '-')).withPathSensitivity(PathSensitivity.RELATIVE)
    }
    inputs.files(rootProject.layout.projectDirectory.files("codemagic.yaml", "gradle/libs.versions.toml", "androidApp/build.gradle.kts", "shared/build.gradle.kts"))
        .withPropertyName("readAsText-files").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("regenerateVectors", providers.environmentVariable("VAULT_REGENERATE_VECTORS").orElse(""))
}

// The same vectors for the iPhone tests (P33.3). simctl hands the simulator only variables with this
// prefix, and takes the prefix off.
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    inputs.files(fileTree(testVectorsDir)).withPropertyName("testvectors")
    environment("SIMCTL_CHILD_VAULT_TESTVECTORS", testVectorsDir.asFile.absolutePath)
    environment("VAULT_TESTVECTORS", testVectorsDir.asFile.absolutePath)
}

// Compose Multiplatform's resource-copy task for the Android device-test
// variant has no output directory under AGP's multiplatform library plugin and
// fails validation. This project uses no Compose resources, so it is switched
// off rather than given a directory it would never fill.
tasks.matching { it.name == "copyAndroidDeviceTestComposeResourcesToAndroidAssets" }.configureEach {
    enabled = false
}

kotlin {
    // Android is the only target that SHIPS (CLAUDE.md). iosArm64 and
    // iosSimulatorArm64 can be added later without moving code out of commonMain.
    android {
        namespace = "com.cairnlabs.core.shared"
        compileSdk = libs.versions.compileSdk.get().toInt()
        minSdk = libs.versions.minSdk.get().toInt()

        // P8.6: one resource, the FileProvider paths file for the phone camera's
        // temp folder (src/androidMain/res/xml). Kept here, with the provider in
        // src/androidMain/AndroidManifest.xml, so the device-test APK has the
        // same provider as the app. Off by default for multiplatform libraries.
        androidResources {
            enable = true
        }

        // On-device tests (P4.1). sourceSetTreeName "test" makes androidDeviceTest
        // depend on commonTest, so the whole common suite also runs against the
        // Android libsodium build, not only the desktop one. Run with
        // ./gradlew :shared:connectedAndroidDeviceTest on a running emulator or
        // phone; not part of `check`, which must work with no device.
        withDeviceTestBuilder {
            sourceSetTreeName = "test"
        }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }

    // Test-only target; nothing is published or shipped from it. libsodium bundles
    // a real native build for the desktop JVM (Windows DLL, Linux .so), so
    // commonTest exercises actual libsodium in seconds with no device or emulator.
    // The Android host-test compilation cannot: it would have to load an Android
    // .so on a desktop JVM. docs/DECISIONS.md records the options weighed and the
    // gap this leaves — the Android native build is not covered by these tests.
    jvm()

    // P33.3: the iPhone targets. Called by hand because jvmSharedMain's own dependsOn below would
    // otherwise switch the default source-set tree (iosMain, iosTest) off.
    applyDefaultHierarchyTemplate()
    val onMac = org.gradle.internal.os.OperatingSystem.current().isMacOsX
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        // The bindings' hash state is a C type on iPhone, so shared code that holds one needs this; no such marker exists on the JVM.
        target.compilerOptions.optIn.add("kotlinx.cinterop.ExperimentalForeignApi")
        // crypto_pwhash with a byte password (see the .def). Needs Apple's headers, so only a Mac can build it.
        if (onMac) {
            target.compilations.getByName("main").cinterops.create("vaultPwhash") {
                definitionFile.set(project.file("src/nativeInterop/cinterop/vaultPwhash.def"))
            }
        }
        // P33.0b: the framework the Xcode app links (iosApp/project.yml), named as iosApp/Cairn/KeysBridge.swift
        // imports it. Static: Compose needs it at P33.6 and nothing has to be embedded. Only a Mac can link it; on
        // this PC the link tasks are skipped and the Kotlin still compiles.
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
            // The optimised framework only: one step of the optimiser (it drops repeated "is this file set up?" checks) needs
            // about 6.5 GB for this app and the Mac has 8 in all (build of d6678296 ran out). Debug builds never run it, so
            // leaving it out changes no behaviour.
            if (buildType == org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.RELEASE) {
                linkTaskProvider.configure {
                    toolOptions.freeCompilerArgs.add("-Xdisable-phases=RemoveRedundantCallsToStaticInitializersPhase")
                }
            }
        }
    }
    sourceSets {
        getByName("iosMain") {
            kotlin.srcDir(if (onMac) "src/iosPwhash/kotlin" else "src/iosPwhashStub/kotlin")
            // The iPhone app's own rules in plain Kotlin (P33.5). jvmTest compiles them too, so `check` tests them on
            // any PC. Android never compiles this folder.
            kotlin.srcDir("src/iosLogic/kotlin")
        }
        getByName("iosTest") { kotlin.srcDir("src/iosLogicTest/kotlin") }

        // P11.4: the debug build's pretend Play is plain Kotlin; its JVM tests compile it here with the real
        // PlayPurchases. Test sources only: nothing from it reaches the shared library.
        getByName("jvmTest") {
            kotlin.srcDir(rootProject.layout.projectDirectory.dir("androidApp/src/debug/kotlin/app/fl/fakeplay"))
            kotlin.srcDir("src/iosLogic/kotlin")
            kotlin.srcDir("src/iosLogicTest/kotlin")
        }

        // Material 3 Expressive's components are marked experimental (P8.3).
        all {
            languageSettings.optIn("androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
            languageSettings.optIn("androidx.compose.material3.ExperimentalMaterial3Api")
        }

        // Android and the test-only JVM target share one source set for the
        // things that need JNA directly. The only such thing is the byte[]
        // crypto_pwhash in VaultCrypto: the 0.9.5 bindings expose the password
        // as a java.lang.String, which cannot be wiped and so cannot hold key
        // material (docs/VAULT_FORMAT.md §14). The default hierarchy has no
        // common parent for android + jvm, so it is created here.
        val jvmSharedMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                // compileOnly, deliberately. JNA is already in the graph via the
                // libsodium bindings and already packaged in the APK, and it
                // publishes two variants: an .aar (with the Android natives) and
                // a .jar. Declaring it as `implementation` put BOTH on the
                // Android runtime classpath and AGP failed the build with
                // hundreds of duplicate com.sun.jna classes. We need it only to
                // compile against; the bindings bring the right variant at
                // runtime on each target. Nothing new ships either way.
                compileOnly(libs.jna)
            }
        }
        androidMain.get().dependsOn(jvmSharedMain)
        jvmMain.get().dependsOn(jvmSharedMain)

        commonMain.dependencies {
            // The compose.* accessors are used deliberately rather than hard-coded
            // coordinates: the Compose Multiplatform plugin resolves the matching
            // member versions. material3 is the exception (P8.3): pinned in the
            // catalog to the alpha with Material 3 Expressive. See docs/DECISIONS.md.
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(libs.compose.material3)
            implementation(compose.ui)

            // Pinned exactly: the library is labelled experimental (CLAUDE.md).
            implementation(libs.libsodium.bindings)

            // The manifest's wire format (docs/VAULT_FORMAT.md §6.2), approved in P2.3.
            implementation(libs.kotlinx.serialization.protobuf)

            // The Drive REST API's JSON (P10.8), approved 2026-11-18. Same version as the protobuf module.
            implementation(libs.kotlinx.serialization.json)
        }
        androidMain.dependencies {
            // The video player (P6.4). Its two permissions are stripped in androidApp.
            implementation(libs.androidx.media3.exoplayer)
            // The private camera (P7.1). No camera-view: its preview surface cannot be made secure.
            implementation(libs.androidx.camera.core)
            implementation(libs.androidx.camera.camera2)
            implementation(libs.androidx.camera.lifecycle)
            implementation(libs.androidx.camera.video)
            // P8.11: the phone maker's modes, where the phone offers them.
            implementation(libs.androidx.camera.extensions)
            // P10.7: the background backup job. Its permissions are allowed in androidApp.
            implementation(libs.androidx.work.runtime)
            // P10.8: Google sign-in for Drive backup (AuthorizationClient). Sign-in, token and revoke
            // traffic is Play services' own, in another process; the app opens no connection for it.
            implementation(libs.play.services.auth)
            // P11.1a: Google Play Billing for the Pro purchase (Phase 11), over IPC to the Play Store app.
            // Its usage logger posts to Google over HTTP from our process through datatransport's CCT
            // backend; rule 3's second exception (Owner 2026-12-02) allows that for billing alone, and
            // :androidApp:verifyNoTelemetry fails if anything else brings datatransport.
            implementation(libs.billing)
            // P34: ONNX Runtime runs the scanner's page-corner model (assets/scan/corners.onnx, vendored, MIT)
            // on the CPU. Android only: the PC tests use a fake model and the pure-Kotlin fallback (Q4).
            implementation(libs.onnxruntime.android)
            // §26.10.1: AVIF photo copies (docs/licenses/avif-coder-NOTICE.md).
            implementation(libs.avif.coder)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        getByName("androidDeviceTest") {
            // The committed test vectors, readable from the device as Java resources.
            resources.srcDir(testVectorsDir)
            // tools/show.sh (ScreenShowDeviceTest): the app's fonts, read as resources; the test APK only.
            resources.srcDir(rootProject.layout.projectDirectory.dir("androidApp/src/main/assets/fonts"))
            dependencies {
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.ext.junit)
                // ScreenShowDeviceTest's activity; the app already ships it.
                implementation(libs.androidx.activity.compose)
            }
        }
    }
}
