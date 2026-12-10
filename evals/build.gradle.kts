plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.kotlinSerialization)
    application
}

// The catalog's Ktor, so this harness boots :server on the same release it ships with.
val ktorVersion = libs.versions.ktor.get()

dependencies {
    implementation(project(":coachapi"))
    implementation(project(":ondeviceai"))
    implementation(project(":server"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation("io.ktor:ktor-server-test-host-jvm:$ktorVersion")
    implementation("io.ktor:ktor-client-core-jvm:$ktorVersion")
    implementation("io.ktor:ktor-client-content-negotiation-jvm:$ktorVersion")
    implementation("io.ktor:ktor-client-cio-jvm:$ktorVersion")
    implementation("io.ktor:ktor-serialization-kotlinx-json-jvm:$ktorVersion")

    testImplementation(kotlin("test-junit5"))
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    // No httpclient5 constraint any more: it was here for the same reason as :server's, and Ktor
    // 3.6.2's ktor-client-apache5 requires the patched 5.6.5 itself (see server/build.gradle.kts).
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("com.example.evals.EvalMainKt")
}

/**
 * Forward the harness's configuration variables from the *client* environment.
 *
 * A JavaExec fork inherits the long-lived Gradle daemon's environment, which was captured when the
 * daemon started — so `COACH_LLM_API_KEY=… ./gradlew :evals:run` can silently reach a run that
 * never sees the key, and the scorecard then reports the provider row as "not configured". That is
 * the same class of failure this module exists to catch: a result that names the wrong cause.
 * `providers.environmentVariable` reads the invoking shell's value, not the daemon's.
 */
tasks.named<JavaExec>("run") {
    listOf(
        "COACH_LLM_API_KEY",
        "COACH_LLM_API_URL",
        "COACH_LLM_MODEL",
        "COACH_LLM_REASONING_EFFORT",
        "COACH_LLM_INPUT_USD_PER_MILLION",
        "COACH_LLM_OUTPUT_USD_PER_MILLION",
        "COACH_LLM_MAX_USD_CENTS",
        "COACH_LLM_MAX_OUTPUT_TOKENS",
        "COACH_LLM_TIMEOUT_MS",
        "COACH_DEPLOYED_URL",
        "EVAL_DEPLOYED_INTERVAL_MS",
        "EVAL_CALIBRATION",
        "EVAL_PROVIDER_CONCURRENCY",
    ).forEach { name ->
        providers.environmentVariable(name).orNull?.let { environment(name, it) }
    }
}

tasks.test {
    useJUnitPlatform()
}

/**
 * Scores a device bench run's JSONL through the same [EvalScorer] the scorecard uses:
 *
 *     ./gradlew :evals:scoreDeviceRun -Pfile=../build/bench/results-golden-pixel10.jsonl
 *
 * Deliberately not part of `:evals:run` or CI — the input comes from a phone, so there is nothing
 * for a runner to reproduce. `DeviceRunScorerTest` covers the parsing and scoring on a fixture.
 */
tasks.register<JavaExec>("scoreDeviceRun") {
    group = "verification"
    description = "Score a device JSONL run (-Pfile=..., -Psurface=coach|summary|rules-qa)."
    mainClass.set("com.example.evals.DeviceRunScorerKt")
    classpath = sourceSets["main"].runtimeClasspath
    argumentProviders.add {
        val file = providers.gradleProperty("file").orNull ?: "../build/bench/results.jsonl"
        when (val surface = providers.gradleProperty("surface").getOrElse("coach")) {
            "coach" -> listOf(file)
            "summary" -> listOf(file, "--summary")
            "rules-qa" -> listOf(file, "--rules-qa")
            else -> error("Unknown device benchmark surface: $surface")
        }
    }
}

tasks.register<JavaExec>("exportAuditPack") {
    group = "verification"
    description = "Export a blind pairwise preference + semantic-audit pack (-Pfile=..., [-Pn=100], [-PoutDir=build/audit])."
    mainClass.set("com.example.evals.AuditHarnessKt")
    classpath = sourceSets["main"].runtimeClasspath
    argumentProviders.add {
        val file = providers.gradleProperty("file").orNull ?: "src/test/resources/device-run-fixture.jsonl"
        val n = providers.gradleProperty("n").getOrElse("100")
        val outDir = providers.gradleProperty("outDir").getOrElse("build/audit")
        listOf("export", file, n, outDir)
    }
}

tasks.register<JavaExec>("scoreAudit") {
    group = "verification"
    description = "Unblind and score a completed Layer 4 audit (-Preview=..., -Pkey=...)."
    mainClass.set("com.example.evals.AuditHarnessKt")
    classpath = sourceSets["main"].runtimeClasspath
    argumentProviders.add {
        val review = providers.gradleProperty("review").getOrElse("build/audit/audit-review.jsonl")
        val key = providers.gradleProperty("key").getOrElse("build/audit/audit-key.json")
        listOf("score", review, key)
    }
}
