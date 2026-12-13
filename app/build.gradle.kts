@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
@file:Suppress("UnstableApiUsage")

import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.dsl.AotMode
import org.gradle.api.file.DirectoryProperty
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.compose.ExperimentalComposeLibrary
import org.jetbrains.kotlin.gradle.tasks.Kotlin2JsCompile
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKotlinMultiplatformLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
}

// LiteRT for Maia-3 on iOS: the TFLite C framework from the last stable iOS release (2.17.0, the
// CocoaPods `TensorFlowLiteC` artifact). Static, so the K/N test binary links it directly and the
// Xcode app links it next to the static ChessApp framework (iosApp/project.yml). The archive is
// 80 MB, so it is cached in the Gradle home and survives `clean`; only the xcframework is extracted.
val liteRtIosVersion = "2.17.0"
val liteRtIosUrl = "https://dl.google.com/tflite-release/ios/prod/tensorflow/lite/release/ios/release/32/" +
    "20240729-115310/TensorFlowLiteC/2.17.0/0c10b3543e01f547/TensorFlowLiteC-2.17.0.tar.gz"
val liteRtIosSha256 = "9667b476015f136e5b332ce040e12822c4ac6d5c58947882ddc809cdff0fb99e"
val liteRtIosDir = layout.buildDirectory.dir("litert-ios")
val fetchLiteRtIos by tasks.registering {
    description = "Downloads and SHA-256-checks the TensorFlowLiteC xcframework for Maia-3 on iOS."
    val cache = File(gradle.gradleUserHomeDir, "caches/litert-ios/TensorFlowLiteC-$liteRtIosVersion.tar.gz")
    inputs.property("sha256", liteRtIosSha256)
    outputs.dir(liteRtIosDir)
    doLast {
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(1 shl 20)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        if (!cache.isFile || sha256(cache) != liteRtIosSha256) {
            cache.parentFile.mkdirs()
            val partial = File(cache.path + ".part")
            URI(liteRtIosUrl).toURL().openStream().use { input -> partial.outputStream().use { output -> input.copyTo(output) } }
            check(sha256(partial) == liteRtIosSha256) { "TensorFlowLiteC $liteRtIosVersion download failed its SHA-256 check" }
            check(partial.renameTo(cache) || (cache.delete() && partial.renameTo(cache))) { "Could not move $partial into place" }
        }
        val out = liteRtIosDir.get().asFile
        out.deleteRecursively()
        copy {
            from(tarTree(resources.gzip(cache)))
            include("TensorFlowLiteC-$liteRtIosVersion/Frameworks/TensorFlowLiteC.xcframework/**")
            eachFile { path = path.substringAfter("Frameworks/") }
            includeEmptyDirs = false
            into(out)
        }
    }
}

kotlin {

    android {
        namespace = "com.example.myapplication"
        // The KMP android extension has no `compileSdkMinor`; the spec block is the only way
        // to name a minor SDK here. 37.2 is required by compose ui-test-junit4-android 1.13.0
        // (minCompileSdk=37, minCompileMinorSdk=1) in androidDeviceTest.
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 26

        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }

        withHostTestBuilder {
            sourceSetTreeName = "test"
        }.configure {
            isIncludeAndroidResources = true
        }

        withDeviceTestBuilder {}.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
            // Pinned at 36, now deliberately BELOW the app's targetSdk (37) rather than matching
            // it: an APK targeting 37 needs ACCESS_LOCAL_NETWORK to reach 10.0.2.2, so on an
            // Android 17 device espresso-device could not reach the emulator's gRPC and the
            // rotation tests in androidDeviceTest/GameScreenTest.kt timed out. This is the only
            // targetSdk in the build that is not the latest, and it governs a test APK, not
            // anything shipped. Raising it means adding ACCESS_LOCAL_NETWORK here and confirming
            // whether Android 17 also requires a runtime grant for it.
            targetSdk { version = release(36) }
            emulatorControl {
                enable = true
            }
        }



        packaging {
            resources {
                excludes += "/META-INF/{AL2.0,LGPL2.1}"
            }
        }
    }

    jvm("desktop") {
        compilerOptions {
            // Every target in the build emits JVM 21 bytecode and every JVM task runs on JDK 21
            // (gradle-daemon-jvm.properties, the scoped launchers below, and CI's setup-java).
            // 21 is the single JDK this project needs; don't introduce a second version here.
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    iosArm64 {
        val liteRtSlice = liteRtIosDir.get().dir("TensorFlowLiteC.xcframework/ios-arm64").asFile
        compilations.getByName("main").cinterops.create("tflite") {
            definitionFile.set(project.file("src/nativeInterop/cinterop/tflite.def"))
            compilerOpts("-F$liteRtSlice")
        }
        binaries.all { linkerOpts("-F$liteRtSlice", "-framework", "TensorFlowLiteC", "-lc++") }
        binaries.framework {
            baseName = "ChessApp"
            isStatic = true
            // Export :onDeviceAi into the ChessApp framework rather than linking
            // it as a separate iOS framework. Each KMP framework embeds the
            // Kotlin/Native runtime; two frameworks in the same binary triggers
            // "runtime injected twice" (KT-42254). Exporting bundles :onDeviceAi's
            // classes + runtime into ChessApp so the iOS app links exactly one
            // Kotlin framework. Swift accesses onDeviceAi symbols via
            // `import ChessApp` — no `import OnDeviceAi` needed.
            export(project(":ondeviceai"))
            // Export :chess-core so its public types (ChessEngine, GameViewModel, FenConverter, …)
            // are merged into the ChessApp framework under UNPREFIXED Objective-C names. Without
            // this, KGP qualifies cross-module types as `Chess_coreChessEngine`, breaking the Swift
            // conformances (`StockfishChessEngine: ChessEngine`) and MainViewController signatures.
            export(project(":chess-core"))
        }
    }
    iosSimulatorArm64 {
        val liteRtSlice = liteRtIosDir.get().dir("TensorFlowLiteC.xcframework/ios-arm64_x86_64-simulator").asFile
        compilations.getByName("main").cinterops.create("tflite") {
            definitionFile.set(project.file("src/nativeInterop/cinterop/tflite.def"))
            compilerOpts("-F$liteRtSlice")
        }
        binaries.all { linkerOpts("-F$liteRtSlice", "-framework", "TensorFlowLiteC", "-lc++") }
        binaries.framework {
            baseName = "ChessApp"
            isStatic = true
            export(project(":ondeviceai"))
            export(project(":chess-core"))
        }
        // KGP's default simulator device often doesn't exist on current Xcode images.
        testRuns.configureEach {
            deviceId = providers.gradleProperty("iosSimulatorDeviceId").getOrElse("iPhone 17")
        }
    }

    wasmJs {
        browser {
            commonWebpackConfig {
                // The bundle keeps a bare `import.meta` (kotlinx-io's Node shim, via Ktor), so
                // index.html loads app.js as a module script. KGP's development default,
                // eval-source-map, wraps each module in eval(), and eval'd code is always parsed
                // as a classic script, so `import.meta` throws there even inside a module.
                // Production already uses source-map; this gives the dev server the same.
                devtool = org.jetbrains.kotlin.gradle.targets.js.webpack.WebpackDevtool.SOURCE_MAP
            }
        }
        binaries.executable()
    }

    sourceSets {
        val jvmCommonMain by creating {
            dependsOn(commonMain.get())
        }
        androidMain {
            dependsOn(jvmCommonMain)
        }

        commonMain.dependencies {
            api(project(":chess-core"))
            implementation(project(":coachapi"))
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation(compose.components.resources)
            implementation(compose.components.uiToolingPreview)
            implementation(libs.compose.ui.backhandler)
            implementation(libs.kermit)
            api(project(":ondeviceai"))
            implementation(project(":saveapi"))
            implementation(libs.multiplatform.settings)
            implementation(libs.multiplatform.settings.coroutines)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.json)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }

        val wasmJsTest by getting {
            dependencies {
                @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
                implementation(compose.uiTest)
            }
        }

        androidMain.dependencies {
            implementation(compose.preview)
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.core.ktx)
            implementation(libs.androidx.lifecycle.runtime.compose)
            implementation(libs.sceneview)
            // Maia-3 on Android (explorer/LiteRtMaiaRuntime.android.kt). 5.9 MB uncompressed on arm64,
            // against ONNX Runtime's 18.2 MB; the AAR carries its own R8 rules.
            // ai-delivery is excluded: only litert-api's AiPackModelProvider uses it, to download
            // models as Play AI packs, and Maia's model is bundled. It brought Play Asset Delivery and
            // WorkManager with it, and with them a dataSync foreground service, WAKE_LOCK and
            // RECEIVE_BOOT_COMPLETED. litert-api declares the two FOREGROUND_SERVICE permissions
            // itself, so androidApp's manifest removes those (and must keep doing so).
            implementation("com.google.ai.edge.litert:litert:2.4.1") {
                exclude(group = "com.google.android.play", module = "ai-delivery")
            }
        }

        jvmCommonMain.dependencies {
            implementation(libs.ktor.client.cio)
        }

        val androidDeviceTest by getting {
            kotlin.srcDir("src/mobileUiTest/kotlin")
            dependencies {
                implementation(libs.androidx.test.ext.junit)
                implementation(libs.androidx.espresso.device)
                implementation(libs.androidx.compose.ui.test.junit4.android)
                implementation(libs.androidx.compose.ui.test.manifest)
                implementation(libs.androidx.activity.compose)
                // kotlin.test assertions (board3d UI tests). androidDeviceTest is an
                // instrumented source set and does NOT see commonTest, so the test
                // fakes are duplicated locally (see board3d/FakeChess3DRenderer.kt).
                implementation(kotlin("test"))
            }
        }

        val desktopMain by getting {
            dependsOn(jvmCommonMain)
            dependencies {
                implementation(compose.desktop.currentOs)
                // Maia-3 on desktop (explorer/OrtMaiaRuntime.kt): LiteRT has no desktop JVM runtime.
                // The jar is ~56 MB because it carries every OS's native library; the Mac App Store
                // build strips them (DropJarEntries) and ships the macOS pair in the bundle.
                implementation(libs.onnxruntime)
            }
        }

        val desktopTest by getting {
            dependencies {
                @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
                implementation(compose.desktop.uiTestJUnit4)
            }
        }

        val iosMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                // Removed materia from iosMain
                implementation(libs.ktor.client.darwin)
            }
        }
        val iosArm64Main by getting { dependsOn(iosMain) }
        val iosSimulatorArm64Main by getting { dependsOn(iosMain) }

        val iosSimulatorArm64Test by getting {
            kotlin.srcDir("src/mobileUiTest/kotlin")
            dependencies {
                @OptIn(ExperimentalComposeLibrary::class)
                implementation(compose.uiTest)
            }
        }

        wasmJsMain.dependencies {
            implementation(libs.ktor.client.js)
        }
        wasmJsMain {
            resources.srcDir(rootProject.file("threejs-renderer/src"))
        }
    }
}

val openingExplainerBaseUrl = providers.provider {
    System.getenv("CHESS_COACH_BASE_URL")?.takeIf { it.isNotBlank() } ?: run {
        val propertiesFile = rootProject.file("local.properties")
        if (propertiesFile.exists()) {
            Properties().apply { propertiesFile.inputStream().use(::load) }
                .getProperty("coach.baseUrl")?.takeIf { it.isNotBlank() }
        } else null
    } ?: "https://compose-chess-opening-coach.fly.dev"
}
val gameServiceConfig = mapOf(
    "LICHESS_MULTIPLAYER_ENABLED" to providers.environmentVariable("CHESS_ENABLE_MULTIPLAYER").map { it == "1" }.orElse(false),
    "SOLO_HISTORY_SYNC_ENABLED" to providers.environmentVariable("CHESS_ENABLE_SOLO_HISTORY_SYNC").map { it == "1" }.orElse(false),
    "SOLO_RESUME_SYNC_ENABLED" to providers.environmentVariable("CHESS_ENABLE_SOLO_RESUME_SYNC").map { it == "1" }.orElse(false),
)
val firebaseWebApiKey = providers.environmentVariable("CHESS_FIREBASE_WEB_API_KEY").orElse("")
val savesBaseUrl = providers.environmentVariable("CHESS_SAVES_BASE_URL").orElse("")
val openingExplainerConfigDir = layout.buildDirectory.dir("generated/openingExplainer/commonMain/kotlin")
val generateOpeningExplainerConfig by tasks.registering {
    inputs.property("baseUrl", openingExplainerBaseUrl)
    gameServiceConfig.forEach { (name, value) -> inputs.property(name, value) }
    inputs.property("firebaseWebApiKey", firebaseWebApiKey)
    inputs.property("savesBaseUrl", savesBaseUrl)
    outputs.dir(openingExplainerConfigDir)
    doLast {
        val packageDir = openingExplainerConfigDir.get().dir("com/example/myapplication/opening").asFile
        packageDir.mkdirs()
        val escaped = openingExplainerBaseUrl.get()
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\$", "\\\$")
            .replace("\r", "\\r")
            .replace("\n", "\\n")
        val key = firebaseWebApiKey.get()
        val savesUrl = savesBaseUrl.get()
        require(key.matches(Regex("[A-Za-z0-9_-]*"))) { "Invalid Firebase Web API key format" }
        require(savesUrl.matches(Regex("(?:https?://[A-Za-z0-9.:/-]+)?"))) { "Invalid saves base URL" }
        val features = gameServiceConfig.entries.joinToString("\n") { (name, value) ->
            "internal const val $name: Boolean = ${value.get()}"
        }
        packageDir.resolve("GameServiceBuildConfig.kt").writeText(
            "package com.example.myapplication.opening\n\n" + features +
                "\ninternal const val FIREBASE_WEB_API_KEY: String = \"$key\"\n" +
                "internal const val SOLO_SAVES_BASE_URL: String = \"$savesUrl\"\n",
        )
        packageDir.resolve("OpeningExplainerBuildConfig.kt").writeText(
            """
            package com.example.myapplication.opening

            internal const val OPENING_EXPLAINER_BASE_URL: String = "$escaped"
            """.trimIndent() + "\n",
        )
    }
}
kotlin.sourceSets.named("commonMain") {
    kotlin.srcDir(openingExplainerConfigDir)
}

tasks.configureEach {
    if (name.startsWith("compile")) {
        dependsOn(generateOpeningExplainerConfig)
    }
}

compose.resources {
    packageOfResClass = "game.app.generated.resources"
    publicResClass = true
}

val desktopFilamentNativeDir = layout.buildDirectory.dir("desktop-filament-native")
val desktopFilamentCmakeDir = desktopFilamentNativeDir.map { it.dir("cmake") }
val desktopFilamentBridgeLibName = System.mapLibraryName("desktop_filament_bridge")
val desktopFilamentPackageResources = desktopFilamentNativeDir.map { it.dir("packageResources") }
val desktopFilamentNativeLibraryPath = desktopFilamentCmakeDir.map { cmakeDir ->
    listOf(cmakeDir.asFile, cmakeDir.dir("Release").asFile)
        .joinToString(File.pathSeparator) { it.absolutePath }
}

val desktopFilamentBridgeSourceDir = layout.projectDirectory.dir("src/desktopMain/native/filament_bridge")
val desktopFilamentSdkDir = layout.projectDirectory.dir("src/desktopMain/filament/filament")

val configureDesktopFilamentBridge by tasks.registering(Exec::class) {
    inputs.dir(desktopFilamentBridgeSourceDir).withPropertyName("filamentBridgeSources")
    inputs.dir(desktopFilamentSdkDir).optional().withPropertyName("filamentSdk")
    outputs.dir(desktopFilamentCmakeDir)
    commandLine(
        "cmake",
        "-S", desktopFilamentBridgeSourceDir.asFile.absolutePath,
        "-B", desktopFilamentCmakeDir.get().asFile.absolutePath,
        "-DCMAKE_BUILD_TYPE=Release",
    )
}

val buildDesktopFilamentBridge by tasks.registering(Exec::class) {
    dependsOn(configureDesktopFilamentBridge)
    // The C++ sources must be inputs of *this* task, not only of the configure step above. Gradle
    // treats a task that declares outputs and no inputs as UP-TO-DATE whenever its outputs exist, so
    // without these an edit to filament_chess_core.cpp re-ran cmake's configure step and then
    // skipped the compile entirely — leaving a stale .dylib that desktopTest happily rendered
    // against. That silently cost a debugging session: a highlight fix looked like it did nothing
    // because the test was exercising the previous day's binary.
    inputs.dir(desktopFilamentBridgeSourceDir).withPropertyName("filamentBridgeSources")
    inputs.dir(desktopFilamentSdkDir).optional().withPropertyName("filamentSdk")
    outputs.files(
        desktopFilamentCmakeDir.map { it.file(desktopFilamentBridgeLibName) },
        desktopFilamentCmakeDir.map { it.file("Release/$desktopFilamentBridgeLibName") },
    )
    commandLine("cmake", "--build", desktopFilamentCmakeDir.get().asFile.absolutePath, "--config", "Release")
}

val desktopRuntimeClasspath = configurations.named("desktopRuntimeClasspath")

// Mac App Store / TestFlight packaging, enabled with -Pmac.appStore=true by
// .github/workflows/macos-testflight.yml (which also supplies the mac.* signing properties below).
// Off by default, so local builds and CI's packageDistributionForCurrentOS stay unsigned and
// unsandboxed.
val macAppStore = providers.gradleProperty("mac.appStore").map(String::toBoolean).getOrElse(false)
fun macProperty(name: String): String? = providers.gradleProperty("mac.$name").orNull?.takeIf { it.isNotBlank() }
fun requiredMacProperty(name: String): String =
    macProperty(name) ?: error("-Pmac.appStore=true also needs -Pmac.$name")
// What the store build strips from the bundle (below). -Pmac.appStoreContents=true does the same
// without the store build's identity and signing, so it needs no certificates: a plain `game.app`
// holding the store build's jars, for the local sandbox check that docs/mobile-releases.md
// describes.
val macAppStoreContents =
    macAppStore || providers.gradleProperty("mac.appStoreContents").map(String::toBoolean).getOrElse(false)

/**
 * Copies a jar without the entries whose paths start with one of the prefixes listed for it in
 * [Parameters.droppedEntries], which is keyed by jar file-name prefix. Other jars pass through.
 */
abstract class DropJarEntries : TransformAction<DropJarEntries.Parameters> {
    interface Parameters : TransformParameters {
        @get:Input
        val droppedEntries: MapProperty<String, List<String>>
    }

    @get:InputArtifact
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val jar: Provider<FileSystemLocation>

    override fun transform(outputs: TransformOutputs) {
        val source = jar.get().asFile
        val dropped = parameters.droppedEntries.get()
            .filterKeys { source.name.startsWith(it) }.values.flatten()
        if (dropped.isEmpty()) {
            outputs.file(jar)
            return
        }
        ZipFile(source).use { zip ->
            ZipOutputStream(outputs.file(source.name).outputStream().buffered()).use { out ->
                for (entry in zip.entries()) {
                    if (dropped.any { entry.name.startsWith(it) }) continue
                    out.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                    zip.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
        }
    }
}

// The store build strips native libraries it can never load from two jars it does need:
//  * ONNX Runtime (Maia on desktop): ai/onnxruntime/native holds the libraries for Linux x64/arm64,
//    Windows and macOS plus a 58 MB macOS dSYM, 55 MB of the jar. The app loads the macOS pair
//    from the bundle instead (syncDesktopFilamentBridgeResources below, which reads the unstripped
//    jar; Main.kt points onnxruntime.native.path at them), so none of the jar's copies is used.
//  * Skiko: the macos-arm64 runtime jar also carries the x64 library (9 MB of the jar). Compose
//    unpacks the host architecture's library next to the jars and leaves the other in the jar, and
//    the bundled JVM runtime is the host's architecture only.
val jarEntriesStripped = Attribute.of("io.github.ber4444.chess.jarEntriesStripped", Boolean::class.javaObjectType)
if (macAppStoreContents) {
    val otherMacArch = if (System.getProperty("os.arch") == "aarch64") "x64" else "arm64"
    dependencies {
        attributesSchema { attribute(jarEntriesStripped) }
        artifactTypes.getByName("jar").attributes.attribute(jarEntriesStripped, false)
        registerTransform(DropJarEntries::class) {
            from.attribute(jarEntriesStripped, false).attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "jar")
            to.attribute(jarEntriesStripped, true).attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "jar")
            parameters.droppedEntries.putAll(
                mapOf(
                    "onnxruntime-" to listOf("ai/onnxruntime/native/"),
                    "skiko-awt-runtime-macos-" to listOf("libskiko-macos-$otherMacArch.dylib"),
                )
            )
        }
    }
    desktopRuntimeClasspath.configure { attributes.attribute(jarEntriesStripped, true) }
}
// The runtime jars as published, before the stripping above.
val desktopRuntimeJarsAsPublished: Provider<FileCollection> = desktopRuntimeClasspath.map { classpath ->
    if (macAppStoreContents) {
        classpath.incoming.artifactView { attributes.attribute(jarEntriesStripped, false) }.files
    } else {
        classpath
    }
}

val syncDesktopFilamentBridgeResources by tasks.registering(Sync::class) {
    dependsOn(buildDesktopFilamentBridge)
    // Compose's appResourcesRootDir only packages files that live under a platform subdir
    // (common/<os>/<os-arch>); a file at the root is silently skipped. The bridge is built for the
    // current OS/arch (the only target packageDistributionForCurrentOS produces), so `common` lands
    // it in the runtime compose.application.resources.dir that DesktopFilamentNative searches.
    from(desktopFilamentCmakeDir) {
        include(desktopFilamentBridgeLibName)
        include("Release/$desktopFilamentBridgeLibName")
        eachFile {
            // `path` is relative to the Sync's destination, not to a child into(), so the
            // platform subdir is spelled out here.
            path = "common/$name"
        }
        includeEmptyDirs = false
    }
    // ONNX Runtime (Maia on desktop) otherwise extracts these two dylibs from its jar into
    // java.io.tmpdir and dlopens them there. In the Mac App Store sandbox every file the app writes
    // is quarantined and macOS refuses to load it ("library load disallowed by system policy"), so
    // Maia never loaded. Shipped in the bundle instead; Main.kt points onnxruntime.native.path at
    // them. The jar's dSYM folders are deliberately left out.
    from(providers.provider { desktopRuntimeJarsAsPublished.get().filter { it.name.startsWith("onnxruntime-") }.map { zipTree(it) } }) {
        include("ai/onnxruntime/native/osx-aarch64/*.dylib", "ai/onnxruntime/native/osx-x64/*.dylib")
        eachFile {
            val composeArch = if (relativePath.segments[3] == "osx-aarch64") "macos-arm64" else "macos-x64"
            relativePath = RelativePath(true, composeArch, name)
        }
        includeEmptyDirs = false
    }
    // A Stockfish to ship inside the app (`-Pmac.stockfishBinary=/path/to/stockfish`; the TestFlight
    // workflow passes the official Apple Silicon sf_18 build). The Mac App Store sandbox can only
    // execute binaries inside the bundle, and DesktopStockfishEngine looks here before any system
    // install. Unset (the default) bundles nothing.
    providers.gradleProperty("mac.stockfishBinary").orNull?.let { stockfish ->
        from(stockfish) {
            rename { "stockfish" }
            into("macos-arm64")
            filePermissions { unix("rwxr-xr-x") }
        }
    }
    into(desktopFilamentPackageResources)
}



// Forward the 3D smoke-test + benchmark toggles to the forked test JVM. Gradle's `-Dchess3d.smoke=true`
// only sets the property on the build JVM; tests run in a separate JVM, so propagate explicitly.
tasks.withType<Test>().configureEach {
    providers.systemProperty("chess3d.smoke").orNull?.let { systemProperty("chess3d.smoke", it) }
    providers.systemProperty("chess3d.bench").orNull?.let { systemProperty("chess3d.bench", it) }
    // Pinned to JDK 21 explicitly rather than inherited from the daemon, so a daemon started on a
    // different JVM can't silently change which runtime the desktop tests (and the native Filament
    // bridge they load) execute on. Same version as the daemon, so it resolves to it in practice.
    if (name == "desktopTest") {
        dependsOn(buildDesktopFilamentBridge)
        // Treat the native bridge library as a test input so editing the C++ re-runs desktopTest
        // instead of leaving it UP-TO-DATE against a stale .dylib/.so.
        inputs.files(buildDesktopFilamentBridge).withPropertyName("desktopFilamentBridge")
        javaLauncher.set(
            javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
        )
        // Rococoa uses CGLIB which requires reflection access to java.lang.ClassLoader on newer JDKs
        jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
        doFirst {
            jvmArgs("-Djava.library.path=${desktopFilamentNativeLibraryPath.get()}")
        }
    }

    // Forward `perft.*` gradle/system properties (e.g. `-Dperft.deep=true`) into the test JVM so
    // opt-in tests like PerftDeepTest can gate on System.getProperty. Without this, -D on the
    // gradle command line only sets the property on the gradle daemon, not on the forked test JVM.
    System.getProperties()
        .filterKeys { it.toString().startsWith("perft.") }
        .forEach { (k, v) -> systemProperty(k.toString(), v.toString()) }
}

// The Compose Desktop run tasks (JavaExec) use the same scoped JDK 21 launcher and the Rococoa
// --add-opens.
tasks.withType<JavaExec>().configureEach {
    if (name == "run" || name == "runDistributable" || name == "runRelease") {
        dependsOn(buildDesktopFilamentBridge)
        javaLauncher.set(
            javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
        )
        jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
        doFirst {
            jvmArgs("-Djava.library.path=${desktopFilamentNativeLibraryPath.get()}")
        }
    }
}

// Kotlin 2.3.x wasm klib incremental compilation crashes the KLIB export-name checker
// ("WasmIrFileMetadata.fromByteArray ArrayIndexOutOfBoundsException") on every incremental
// recompile of :app:compileKotlinWasmJs. The kotlin.incremental.js.klib/.wasm/.ir gradle
// properties are not honored by this KGP, so disable IC directly on the wasm klib compile task.
// `incremental` is the public toggle; `incrementalJsKlib` is the klib-specific one (internal in
// KGP, set reflectively).
//
// The old note here said "remove once on Kotlin 2.4+". That condition passed without anyone
// checking, so it is restated as what it actually is: **untested on 2.4.20**. Verifying it costs a
// clean `:app:compileKotlinWasmJs`, an edit to a wasmJsMain file, and a *second* compile — one
// build proves nothing, because the crash is in the incremental path only, which is also why no CI
// job can catch a regression here.
tasks.withType<Kotlin2JsCompile>().configureEach {
    incremental = false
    javaClass.methods
        .firstOrNull { it.name.startsWith("setIncrementalJsKlib") }
        ?.invoke(this, false)
}

tasks.configureEach {
    if (name.endsWith("ComposeResourcesToAndroidAssets")) {
        val outputDirectory = javaClass.methods
            .firstOrNull { it.name == "getOutputDirectory" && it.parameterCount == 0 }
            ?.invoke(this) as? DirectoryProperty

        if (outputDirectory != null && !outputDirectory.isPresent) {
            outputDirectory.set(
                layout.buildDirectory.dir("generated/compose/resourceGenerator/androidAssets/$name")
            )
        }
    }
}

compose.desktop {
    application {
        mainClass = "com.example.myapplication.MainKt"
        // jpackage copies this JDK into the app as its runtime, so it must be self-contained.
        // Homebrew's openjdk@21 links freetype/harfbuzz/libpng from /opt/homebrew: the packaged
        // app then dies in AWT start-up on any Mac without those formulae, and always inside the
        // Mac App Store sandbox, which blocks /opt/homebrew. Temurin bundles them. Compose's
        // createRuntimeImage does not treat the JDK path as an input, so a tree that last packaged
        // with Homebrew's JDK keeps that runtime until it is rebuilt with --rerun-tasks.
        val launcher = javaToolchains.launcherFor {
            languageVersion.set(JavaLanguageVersion.of(21))
            vendor.set(JvmVendorSpec.ADOPTIUM)
        }
        javaHome = launcher.get().metadata.installationPath.asFile.absolutePath
        jvmArgs += listOf("--add-opens=java.base/java.lang=ALL-UNNAMED")

        // AppCDS is supported by the JDK 21 runtime bundled with this app. It learns the
        // application's class layout on first shutdown, then speeds up later launches without
        // requiring a GUI training run during packaging. Native distributions are built on their
        // target OS, so keep this enabled only for macOS packages.
        if (System.getProperty("os.name").startsWith("Mac", ignoreCase = true)) {
            buildTypes.release.aot {
                mode = AotMode.AppCdsAuto
            }
        }

        nativeDistributions {
            // The App Store build's bundle (and so its Finder/menu-bar name) is the store name.
            // Compose builds CFBundleName from this, not from macOS.packageName.
            packageName = if (macAppStore) "AI Chess Coach 3D" else "game"
            packageVersion = "1.0.0"
            appResourcesRootDir.set(desktopFilamentPackageResources)
            targetFormats(TargetFormat.Deb, TargetFormat.Dmg)
            modules("jdk.httpserver")

            macOS {
                iconFile.set(project.file("macos/AppIcon.icns")) // tools/generate_macos_icon.py
                appCategory = "public.app-category.board-games"
                if (macAppStore) {
                    // Universal purchase: the macOS platform of the iOS app's App Store Connect
                    // record, which Apple requires to share the iOS bundle ID.
                    bundleID = "io.github.ber4444.chess.ios"
                    packageVersion = "1.0"
                    packageBuildVersion = requiredMacProperty("buildNumber")
                    minimumSystemVersion = "12.0" // TestFlight for Mac needs macOS 12
                    appStore = true
                    signing {
                        sign.set(true)
                        // The full "3rd Party Mac Developer Application: …" name; Compose would
                        // otherwise prefix a bare "Name (TEAMID)" itself.
                        identity.set(requiredMacProperty("signingIdentity"))
                        macProperty("keychain")?.let { keychain.set(it) }
                    }
                    // Compose's App Store guide: one Mac App Store profile for the app and one for
                    // the bundled JVM runtime (App ID com.oracle.java.<bundleID>). jpackage copies
                    // the app's profile into Contents/ under its own file name, and codesign accepts
                    // only embedded.provisionprofile there; any other name fails the final
                    // signature with "code object is not signed at all".
                    val appProfile = project.file(requiredMacProperty("provisioningProfile"))
                    require(appProfile.name == "embedded.provisionprofile") {
                        "-Pmac.provisioningProfile must point at a file named embedded.provisionprofile, not ${appProfile.name}"
                    }
                    provisioningProfile.set(appProfile)
                    runtimeProvisioningProfile.set(project.file(requiredMacProperty("runtimeProvisioningProfile")))
                    entitlementsFile.set(project.file("macos/entitlements.plist"))
                    runtimeEntitlementsFile.set(project.file("macos/runtime-entitlements.plist"))
                    infoPlist {
                        // Answers export compliance up front. Without it each upload waits in
                        // "Missing Compliance" and cannot be tested, as the first iOS build did.
                        extraKeysRawXml = """
                            <key>ITSAppUsesNonExemptEncryption</key>
                            <false/>
                        """.trimIndent()
                    }
                }
            }
        }
    }
}

tasks.configureEach {
    // prepareAppResources stages appResourcesRootDir (= the synced native bridge library) into the
    // packaged desktop app, so it must run after the bridge is synced; desktopJar/package depend on
    // the same output. Without the prepareAppResources wiring Gradle fails strict input/output
    // validation with an "implicit dependency" error.
    if (name == "desktopJar" || name == "packageDistributionForCurrentOS" || name == "prepareAppResources") {
        dependsOn(syncDesktopFilamentBridgeResources)
    }

    // Compose copies app resources into the bundle without their permissions, so a bundled
    // Stockfish (-Pmac.stockfishBinary) arrived non-executable and DesktopStockfishEngine skipped
    // it. Restored here; the App Store build re-signs it afterwards anyway
    // (tools/macos/package_app_store.sh), and a permission bit is not part of a code signature.
    if (name == "createDistributable" || name == "createReleaseDistributable") {
        val binaries = layout.buildDirectory.dir("compose/binaries")
        doLast {
            binaries.get().asFile.walkTopDown()
                .filter { it.name == "stockfish" && it.parentFile?.name == "resources" }
                .forEach { it.setExecutable(true, false) }
        }
    }

    if (name == "mergeAndroidDeviceTestAssets") {
        dependsOn("copyAndroidMainComposeResourcesToAndroidAssets")
        val srcDir = project.layout.buildDirectory.dir("generated/compose/resourceGenerator/androidAssets/copyAndroidMainComposeResourcesToAndroidAssets")
        // Track the generated compose resources as an input so the merge (and the re-copy below)
        // re-runs when they change. Without this the task stays UP-TO-DATE on an incremental build
        // after editing strings.xml, leaving a stale strings blob in the device-test assets. The
        // compiled Res.string offsets then read misaligned bytes from it -> "input is not properly
        // padded" Base64 crash in every stringResource(), failing every device test.
        inputs.dir(srcDir)
        doLast {
            val destDir = project.layout.buildDirectory.dir("intermediates/assets/androidDeviceTest/mergeAndroidDeviceTestAssets").get().asFile
            srcDir.get().asFile.copyRecursively(destDir, overwrite = true)
        }
    }
}

// The cinterop step reads the TFLite C headers, and every iOS link needs the framework.
tasks.matching { it.name.startsWith("cinteropTflite") || (it.name.startsWith("link") && it.name.contains("Ios")) }
    .configureEach { dependsOn(fetchLiteRtIos) }
