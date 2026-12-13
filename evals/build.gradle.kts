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

/**
 * Layer 4 blind audit, reviewed by Claude: a blinded A/B sheet of model text against the deterministic baseline the
 * product would otherwise show, plus a rubric and the unblinding key, from a recorded run.
 *
 *     ./gradlew :evals:exportAuditPack -Pfile=../build/bench/results.jsonl [-Psurface=coach|summary|rules-qa|pairs] [-Pn=100] [-PoutDir=build/audit] [-Pseed=…]
 *
 * `-Psurface=pairs` reads a generic pairs JSONL, which `:evals:run` writes to
 * `build/audit-input/local-llm-compose-pairs.jsonl` (LlmComposer vs TemplateComposer) when a provider
 * key is set. No default file: exporting the test fixture by accident would look like a real pack.
 */
tasks.register<JavaExec>("exportAuditPack") {
    group = "verification"
    description = "Export a blind pairwise preference + semantic-audit pack (-Pfile=..., [-Psurface=coach], [-Pn=100], [-PoutDir=build/audit])."
    mainClass.set("com.example.evals.AuditHarnessKt")
    classpath = sourceSets["main"].runtimeClasspath
    argumentProviders.add {
        val file = providers.gradleProperty("file").orNull
            ?: error("exportAuditPack needs -Pfile=<results.jsonl> (paths resolve against evals/)")
        listOf(
            "export",
            file,
            providers.gradleProperty("surface").getOrElse("coach"),
            providers.gradleProperty("n").getOrElse("100"),
            providers.gradleProperty("outDir").getOrElse("build/audit"),
            providers.gradleProperty("seed").getOrElse(""),
        )
    }
}

/**
 * Unblinds a filled-in audit sheet and checks the ship bar; fails the build unless it is PASS
 * (`-Pgate=false` to only print). `-Precord=true` appends the result to `audits/history.jsonl`
 * (`-Phistory=…` for another file), the record periodic audits are compared against.
 */
tasks.register<JavaExec>("scoreAudit") {
    group = "verification"
    description = "Unblind and score a completed Layer 4 audit (-Preview=..., -Pkey=..., [-Pgate=true], [-Precord=true])."
    mainClass.set("com.example.evals.AuditHarnessKt")
    classpath = sourceSets["main"].runtimeClasspath
    argumentProviders.add {
        val record = providers.gradleProperty("record").getOrElse("false").toBoolean()
        listOf(
            "score",
            providers.gradleProperty("review").getOrElse("build/audit/audit-review.jsonl"),
            providers.gradleProperty("key").getOrElse("build/audit/audit-key.json"),
            providers.gradleProperty("gate").getOrElse("true"),
            providers.gradleProperty("history").orNull ?: if (record) "audits/history.jsonl" else "",
        )
    }
}
