@file:Suppress("UnstableApiUsage")
@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKotlinMultiplatformLibrary)
    alias(libs.plugins.kotlinSerialization)
    `maven-publish`
}

val rulesCorpusFile = layout.projectDirectory.file("src/commonMain/resources/rulesCorpus/passages.tsv")
val generatedRulesCorpusDir = layout.buildDirectory.dir("generated/rulesCorpus/commonMain/kotlin")

val generateRulesCorpus by tasks.registering {
    inputs.file(rulesCorpusFile)
    outputs.dir(generatedRulesCorpusDir)

    doLast {
        val rows = rulesCorpusFile.asFile.readLines()
            .drop(1)
            .filter { it.isNotBlank() }
            .map { line ->
                val fields = line.split('\t', limit = 3)
                require(fields.size == 3) { "Invalid rules corpus row: $line" }
                fields
            }
        val output = generatedRulesCorpusDir.get().file(
            "com/example/ondeviceai/GeneratedRuleCorpus.kt",
        ).asFile
        output.parentFile.mkdirs()
        fun String.quoted(): String = buildString {
            append('"')
            this@quoted.forEach { character ->
                when (character) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    else -> append(character)
                }
            }
            append('"')
        }
        output.writeText(buildString {
            appendLine("package com.example.ondeviceai")
            appendLine()
            appendLine("// Generated from src/commonMain/resources/rulesCorpus/passages.tsv.")
            appendLine("internal val GeneratedRulePassages: List<RulePassage> = listOf(")
            rows.forEach { (id, title, text) ->
                appendLine(
                    "    RulePassage(id = ${id.quoted()}, title = ${title.quoted()}, text = ${text.quoted()}),",
                )
            }
            appendLine(")")
        })
    }
}


kotlin {
    android {
        namespace = "com.example.ondeviceai"
        // Was 36. Raised with :app because androidDeviceTest consumes compose
        // ui-test-junit4-android 1.13.0, which declares minCompileSdk=37 + minCompileMinorSdk=1.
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
        }

        packaging {
            resources {
                excludes += "/META-INF/{AL2.0,LGPL2.1}"
            }
        }
    }

    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    iosArm64 {
        binaries.framework { baseName = "OnDeviceAi"; isStatic = true }
    }
    iosSimulatorArm64 {
        binaries.framework { baseName = "OnDeviceAi"; isStatic = true }
        testRuns.configureEach {
            deviceId = providers.gradleProperty("iosSimulatorDeviceId").getOrElse("iPhone 17")
        }
    }

    wasmJs {
        browser()
        binaries.executable()
    }

    js(IR) {
        // nodejs() for headless testing + the importable JS library artifact the React Native port
        // consumes (mirrors :chess-core's js target). The JS actuals (defaultOnDeviceTextGeneratorFactory,
        // defaultNowMs, defaultRulesQaAnswerer) are no-op stubs mirroring the wasmJs/desktop ones —
        // there's no on-device LLM runtime on JS, so the orchestrators degrade to deterministic fallbacks.
        nodejs()
    }

    sourceSets {
        val iosMain by creating { dependsOn(commonMain.get()) }
        val iosArm64Main by getting { dependsOn(iosMain) }
        val iosSimulatorArm64Main by getting { dependsOn(iosMain) }

        commonMain.dependencies {
            api(project(":coachapi"))
            api(project(":chess-core"))
            implementation(libs.kermit)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }

        commonMain.get().kotlin.srcDir(generatedRulesCorpusDir)

        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }

        androidMain.dependencies {
            // Cactus for on-device LLM inference.
            // Replaces the earlier bundled LiteRT-LM path (too slow on Android:
            // 557 MB model, 7-9s cold start, GPU compilation, streaming SIGSEGV
            // at 0.13.1). Cactus uses its own hand-written ARM CPU kernels,
            // offers small pre-packaged models (gemma3-270m ~200 MB, qwen3-0.6
            // ~400 MB) with built-in HF download, and handles tokenization +
            // KV cache + generation internally.
            
            // Phase 2 dependencies
            implementation(project.dependencies.platform("com.google.firebase:firebase-bom:35.2.0"))
            implementation(libs.genai.prompt)
        }

        val desktopMain by getting {
            dependencies {
                // LiteRT-LM Kotlin API (Google AI Edge) for desktop on-device LLM
                // inference. Native libs are bundled in-jar for linux-x86_64,
                // linux-aarch64, darwin-aarch64, win-x86_64 (no Intel Mac — those
                // hosts fall back to UnsupportedTextGenerator). The model
                // (Qwen3-0.6B-int4 .litertlm, ~347 MB) is downloaded from HuggingFace
                // on first launch by LitertLmModelStore — NOT gemma3-270m, which is
                // the Android/Cactus model; that HF repo became license-gated (401 on
                // the weights), see LitertLmModelStore's KDoc. Gated behind
                // CHESS_ENABLE_COACH=1 at the desktop entry point. Mirrors how
                // androidMain depends on Cactus — same OnDeviceTextGenerator seam.
                //
                // Pinned at 0.14.0, the last version this path ran on. #189 moved it to 0.20.0
                // unexercised, and 0.20.0 cannot work here twice over: its classes are Java 25
                // bytecode (class file 69) that the JDK 21 launchers cannot load, and on JDK 25 its
                // chat-template step rejects Qwen3's system message on every call. See
                // docs/benchmarks/on-device-ai/desktop-qwen3-coach-2026-11.md.
                implementation("com.google.ai.edge.litertlm:litertlm-jvm:0.14.0")
            }
        }

        val androidDeviceTest by getting {
            dependencies {
                implementation(libs.androidx.test.ext.junit)
                implementation(libs.androidx.compose.ui.test.junit4.android)
                implementation(libs.androidx.compose.ui.test.manifest)
                implementation(libs.androidx.activity.compose)
                implementation(kotlin("test"))
            }
        }
        
        val androidHostTest by getting {
            dependencies {
                implementation(kotlin("test-junit"))
                implementation(libs.mockk)
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

tasks.matching { it.name.startsWith("compile") }.configureEach {
    dependsOn(generateRulesCorpus)
}
// The `*SourcesJar` / `sourcesJar` tasks (added by `maven-publish`) consume the generated rules-corpus
// source dir without declaring the dependency — Gradle's dependency-validation rejects this as an
// undeclared-output usage. Make them all explicit so publishToMavenLocal / publishAllPublications works.
// Covers: sourcesJar (umbrella), androidSourcesJar, desktopSourcesJar, and jsSourcesJar.
tasks.matching { it.name.endsWith("sourcesJar") || it.name.endsWith("SourcesJar") }.configureEach {
    dependsOn(generateRulesCorpus)
}

// ── Publish to GitHub Packages ────────────────────────────────────────────────
// `io.github.ber4444:onDeviceAi:<version>`. The on-device AI orchestration (move coach, rules Q&A,
// opening explainer, route policy) shared between the chess app and the React Native port. Depends on
// `io.github.ber4444:coachApi` via `api(project(":coachapi"))` — coachApi types leak into the public
// signatures of OpeningExplainer.kt, so both artifacts are published together under one
// `on-device-ai-v*` tag. Mirrors :chess-core's publish block.
val onDeviceAiVersion: String =
    (System.getenv("ON_DEVICE_AI_VERSION")?.takeIf { it.isNotBlank() }
        ?: project.findProperty("onDeviceAiVersion") as? String
        ?: "0.4.0").removePrefix("on-device-ai-v")

group = "io.github.ber4444"
version = onDeviceAiVersion

plugins.withId("maven-publish") {
    configure<PublishingExtension> {
        repositories {
            maven {
                name = "GitHubPackages"
                url = uri("https://maven.pkg.github.com/ber4444/compose-multiplatform-chess")
                credentials {
                    username = System.getenv("GITHUB_ACTOR") ?: findProperty("gpr.user") as? String
                    password = System.getenv("GITHUB_TOKEN") ?: findProperty("gpr.key") as? String
                }
            }
        }
        publications.withType<MavenPublication> {
            artifactId = artifactId.lowercase()
            pom {
                name.set("ondeviceai")
                description.set("On-device AI orchestration for chess (move coach, rules Q&A, opening explainer, route policy) — Kotlin Multiplatform.")
                url.set("https://github.com/ber4444/compose-multiplatform-chess")
                licenses {
                    license {
                        name.set("GNU General Public License v3.0")
                        url.set("https://www.gnu.org/licenses/gpl-3.0.txt")
                    }
                }
                scm {
                    url.set("https://github.com/ber4444/compose-multiplatform-chess")
                }
            }
        }
    }
}

