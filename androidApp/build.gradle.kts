@file:Suppress("UnstableApiUsage")

import com.android.build.api.artifact.SingleArtifact
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.w3c.dom.Element
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.baselineprofile)
}

val sharedComposeAssetsDir = project(":app").layout.buildDirectory
    .dir("generated/compose/resourceGenerator/androidAssets/copyAndroidMainComposeResourcesToAndroidAssets")
    .get()
    .asFile

val goldenBenchAssetsDir = layout.buildDirectory.dir("generated/benchAssets").get().asFile

// Release CI injects the Play upload key through the CM_* variables (Codemagic's names, kept for
// .github/workflows/android-play-internal.yml). Local release builds can use
// ~/key.properties or fall back to the debug key for local installs.
val uploadKeyProperties = Properties().apply {
    val f = File(System.getProperty("user.home"), "key.properties")
    val signingVariables = mapOf(
        "storeFile" to "CM_KEYSTORE_PATH",
        "storePassword" to "CM_KEYSTORE_PASSWORD",
        "keyAlias" to "CM_KEY_ALIAS",
        "keyPassword" to "CM_KEY_PASSWORD",
    )
    if (signingVariables.values.any { providers.environmentVariable(it).isPresent }) {
        signingVariables.forEach { (property, variable) ->
            val value = providers.environmentVariable(variable).orNull
            require(!value.isNullOrBlank()) { "$variable is required for upload-key signing" }
            setProperty(property, value)
        }
    } else if (f.exists()) {
        f.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.example.myapplication.app"
    compileSdk = 37
    // 37.2, not 37: compose ui-test-junit4-android 1.13.0 declares minCompileMinorSdk=1.
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "io.github.ber4444.chess"
        minSdk = 26
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = providers.gradleProperty("versionCode").map { it.toInt() }.getOrElse(1)
        // gradle.properties holds the local default; app-release.yml passes the release tag's version.
        versionName = providers.gradleProperty("appVersionName").get()
    }

    signingConfigs {
        if (uploadKeyProperties.getProperty("storeFile") != null) {
            create("upload") {
                storeFile = File(uploadKeyProperties.getProperty("storeFile"))
                storePassword = uploadKeyProperties.getProperty("storePassword")
                keyAlias = uploadKeyProperties.getProperty("keyAlias")
                keyPassword = uploadKeyProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            // R8-integrated (optimized) resource shrinking, AGP 9's default: resources are traced
            // through the same reachability graph as code. Compose Multiplatform resources ship as
            // assets, which the shrinker never touches, so this only reaches Android `res/`.
            isShrinkResources = true
            // Either branch leaves the variant signable, which is what makes AGP register
            // `installRelease` at all — an unsigned release build type gets `uninstallRelease`
            // and no matching install task.
            signingConfig = signingConfigs.findByName("upload") ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "../app/proguard-rules.pro"
            )
            ndk.debugSymbolLevel = "NONE"
        }

        // Target variant for :macrobenchmark. A macrobenchmark against a debuggable build measures
        // the debug runtime — JIT-only, no baseline-profile AOT, extra runtime checks — which is a
        // build nobody ships; this exists so that measurement is release-shaped instead, and so
        // :macrobenchmark can drop `androidx.benchmark.suppressErrors=DEBUGGABLE`.
        create("benchmark") {
            initWith(getByName("release"))
            // Deliberately the debug key, overriding whatever initWith pulled in from release: this
            // variant is only ever installed locally for :macrobenchmark and must not be signed
            // with the upload key.
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            // Macrobenchmark attaches Perfetto to the app under test, which a non-debuggable build
            // only permits when it is profileable. Setting this injects
            // `<profileable android:shell="true"/>` at manifest merge, so the shared
            // androidApp/src/main/AndroidManifest.xml stays release-only.
            isProfileable = true
            // Startup benchmarks must measure the same R8 optimization and startup DEX layout as
            // release. Profile generation uses the plugin's separate nonMinifiedRelease variant.
            isMinifyEnabled = true
            // :macrobenchmark has no `release`; without this AGP cannot resolve its dependency on
            // this project for the benchmark variant.
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }

    sourceSets {
        getByName("main").assets.srcDir(sharedComposeAssetsDir)
        getByName("debug").assets.srcDir(goldenBenchAssetsDir)
    }
}

baselineProfile {
    // Check generated profiles into source control; normal/CI builds need no device.
    automaticGenerationDuringBuild = false
    mergeIntoMain = true
}

// `AndroidBenchRunner` reads its golden set from `golden/candidates.json` in assets. Stage it from
// the eval harness's copy rather than committing a second one: a drifting duplicate means the device
// bench and CI's `:evals:run` score different sets while both call it "the golden set". Debug only —
// these are test fixtures, not app content. The Rules Q&A questions and the finished games that
// `AndroidSummaryBench` reads are staged the same way, so no run needs a `run-as` push.
val stageGoldenBenchAssets by tasks.registering(Sync::class) {
    from(rootProject.layout.projectDirectory.file("evals/golden/candidates.json"))
    from(rootProject.layout.projectDirectory.file("tools/rules_qa_fixtures.json"))
    from(rootProject.layout.projectDirectory.file("tools/summary_fixtures.json")) {
        rename { "summary-fixtures.json" }
    }
    into(layout.buildDirectory.dir("generated/benchAssets/golden"))
}

// AGP's AndroidLintAnalysisTask / LintModelWriterTask read outputs from :app's Compose resource
// generator without declaring an implicit Gradle dependency, which fails task dependency validation
// on release builds. The name match is deliberately a case-insensitive `contains` rather than a
// `startsWith("lint")` prefix: the two task families are named differently (`lintVitalRelease`,
// `lintAnalyzeDebug` — but `generateReleaseLintModel`), and a prefix match would silently miss the
// LintModelWriterTask half. Any task with "lint" anywhere in its name gets the dependency.
tasks.configureEach {
    if ((name.startsWith("merge") && name.endsWith("Assets")) || name.contains("lint", ignoreCase = true)) {
        dependsOn(":app:copyAndroidMainComposeResourcesToAndroidAssets")
        dependsOn(stageGoldenBenchAssets)
    }
}

// LiteRT 2.4.1 (Maia-3's runtime) once put a dataSync foreground service and four install-time
// permissions into the APK, and Play then asks for a foreground-service declaration that this app
// has no use case for. app/build.gradle.kts and src/main/AndroidManifest.xml keep them out; this
// fails `assemble`/`bundle` (and `check`) if a dependency bump brings any of them back.
abstract class VerifyMergedManifestTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    @get:Input
    abstract val forbiddenPermissions: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val android = "http://schemas.android.com/apk/res/android"
        val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(mergedManifest.get().asFile)
        fun elements(tag: String) = document.getElementsByTagName(tag).let { nodes ->
            (0 until nodes.length).map { nodes.item(it) as Element }
        }
        val forbidden = forbiddenPermissions.get().toSet()
        val problems = elements("uses-permission").map { it.getAttributeNS(android, "name") }
            .filter { it in forbidden }
            .map { "uses-permission $it" } +
            elements("service").filter { it.hasAttributeNS(android, "foregroundServiceType") }
                .map { "service ${it.getAttributeNS(android, "name")} (foregroundServiceType=${it.getAttributeNS(android, "foregroundServiceType")})" }
        check(problems.isEmpty()) {
            "The merged manifest ${mergedManifest.get().asFile} declares what this app must not ship " +
                "(see docs/store/google-play-listing.md, Permissions and foreground service):\n" +
                problems.joinToString("\n") { "  $it" } +
                "\nFind the library in build/outputs/logs/manifest-merger-*-report.txt, then exclude it or " +
                "add tools:node=\"remove\" in androidApp/src/main/AndroidManifest.xml."
        }
        report.get().asFile.writeText("ok\n")
    }
}

androidComponents {
    onVariants { variant ->
        val suffix = variant.name.replaceFirstChar { it.uppercase() }
        val verify = tasks.register<VerifyMergedManifestTask>("verify${suffix}MergedManifest") {
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            forbiddenPermissions.set(
                listOf(
                    "android.permission.FOREGROUND_SERVICE",
                    "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                    "android.permission.WAKE_LOCK",
                    "android.permission.RECEIVE_BOOT_COMPLETED",
                )
            )
            report.set(layout.buildDirectory.file("intermediates/verifyMergedManifest/${variant.name}/ok.txt"))
        }
        tasks.configureEach {
            if (name == "assemble$suffix" || name == "bundle$suffix" || name == "check") dependsOn(verify)
        }
    }
}

dependencies {
    implementation(project(":app"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":macrobenchmark"))
    debugImplementation(libs.androidx.activity.compose)
    debugImplementation(libs.leakcanary.android)

    androidTestImplementation(libs.androidx.compose.ui.test.junit4.android)
    androidTestImplementation(libs.androidx.espresso.device)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.leakcanary.instrumentation)
    androidTestImplementation(libs.androidx.uiautomator)
}

configurations.all {
    resolutionStrategy {
        force("androidx.concurrent:concurrent-futures:1.3.0")
        force("androidx.concurrent:concurrent-futures-ktx:1.3.0")
        force("com.google.errorprone:error_prone_annotations:2.30.0")
        force("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        force("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    }
}
