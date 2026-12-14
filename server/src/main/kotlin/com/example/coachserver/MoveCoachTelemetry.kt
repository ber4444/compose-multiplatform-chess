package com.example.coachserver

import com.example.coachapi.MoveCoachTelemetryReport
import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * Field rules for [MoveCoachTelemetryReport], checked before anything is logged or counted.
 *
 * The endpoint is unauthenticated, so every string is held to a short length and a narrow
 * character set. That keeps a forged report from writing arbitrary text (or a fake log line) into
 * the production log, and keeps the summary's maps from growing with junk keys. A report that
 * fails any rule is refused whole with a 400: the app only ever sends values that pass.
 */
object MoveCoachTelemetryRules {
    private val EVENTS = setOf(MoveCoachTelemetryReport.EVENT_LAUNCH, MoveCoachTelemetryReport.EVENT_MOVE)
    private val LAUNCH_OUTCOMES = setOf("model-available", "model-unavailable")
    private val MOVE_OUTCOMES = setOf("shown", "fallback", "failed", "cancelled")
    /** `google-play` is the Android release installed by the Play Store; the others are iOS, and `debug` both. */
    private val DISTRIBUTIONS = setOf("testflight", "debug", "app-store", "google-play")

    /** The apps that report. Each gets its own summary (`GET …?platform=`), so the set stays closed. */
    val PLATFORMS: Set<String> = setOf("ios", "android")
    private val SLUG = Regex("[a-z0-9-]{1,40}")
    private val FALLBACK_REASON = Regex("[a-z0-9:-]{1,48}")
    private val APP_VERSION = Regex("[A-Za-z0-9 .()_-]{1,32}")
    private val OS_VERSION = Regex("[0-9.]{1,16}")
    private val DEVICE_MODEL = Regex("[A-Za-z0-9,:._-]{1,48}")
    /** The app's `CoachFlowRecorder` vocabulary; a step outside it is refused, not stored. */
    private val STEPS = setOf(
        "route-start", "route-decided", "generate-start", "first-token",
        "generate-complete", "validation-rejected", "fallback",
    )
    private const val MAX_STEPS = 12
    private const val MAX_COUNT = 100_000

    /** Ten minutes: far past any coach budget, short of anything a clock bug could produce. */
    const val MAX_MS: Long = 600_000

    /** Null when [report] is acceptable, otherwise the first rule it breaks. */
    fun violation(report: MoveCoachTelemetryReport): String? = when {
        report.event !in EVENTS -> "event"
        report.platform !in PLATFORMS -> "platform"
        !APP_VERSION.matches(report.appVersion) -> "appVersion"
        !OS_VERSION.matches(report.osVersion) -> "osVersion"
        !DEVICE_MODEL.matches(report.deviceModel) -> "deviceModel"
        report.distribution !in DISTRIBUTIONS -> "distribution"
        !SLUG.matches(report.route) -> "route"
        report.event == MoveCoachTelemetryReport.EVENT_LAUNCH && report.outcome !in LAUNCH_OUTCOMES -> "outcome"
        report.event == MoveCoachTelemetryReport.EVENT_MOVE && report.outcome !in MOVE_OUTCOMES -> "outcome"
        report.fallbackReason != null && !FALLBACK_REASON.matches(report.fallbackReason!!) -> "fallbackReason"
        report.rejectedRule != null && !SLUG.matches(report.rejectedRule!!) -> "rejectedRule"
        report.steps.size > MAX_STEPS || report.steps.any { it !in STEPS } -> "steps"
        listOfNotNull(report.waitMs, report.modelFirstTokenMs, report.modelCompleteMs, report.routeMs)
            .any { it !in 0..MAX_MS } -> "ms"
        listOfNotNull(report.tokenCount, report.answerChars).any { it !in 0..MAX_COUNT } -> "count"
        else -> null
    }
}

/**
 * In-memory roll-up of [MoveCoachTelemetryReport]s since the process started, served by
 * `GET /v1/telemetry/move-coach`.
 *
 * **Not durable, on purpose**: the service has no database and scales to zero. Fly suspends the
 * machine between requests, which keeps memory, but a deploy or a stop starts the count again;
 * [MoveCoachTelemetrySummary.since] says from when. The per-report log line
 * (`move-coach-telemetry …`) is the record that outlives a restart, for as long as Fly keeps logs.
 */
class MoveCoachTelemetryStore(
    private val now: () -> Instant = Instant::now,
    private val maxSamples: Int = 1_000,
    private val maxKeysPerTally: Int = 64,
) {
    private val startedAt = now()
    private var lastReportAt: Instant? = null
    private var reports = 0L
    private val launches = Tally()
    private val outcomes = Tally()
    private val fallbackReasons = Tally()
    private val rejectedRules = Tally()
    private val flows = Tally()
    private val devices = Tally()
    private val osVersions = Tally()
    private val appVersions = Tally()
    private val distributions = Tally()
    private val platforms = Tally()
    private val shownWaitMs = Samples()
    private val shownWaitMsCold = Samples()
    private val allWaitMs = Samples()
    private val modelFirstTokenMs = Samples()
    private val routeMs = Samples()
    private val answerChars = Samples()

    @Synchronized
    fun record(report: MoveCoachTelemetryReport) {
        reports++
        lastReportAt = now()
        devices.add(report.deviceModel)
        osVersions.add(report.osVersion)
        appVersions.add(report.appVersion)
        distributions.add(report.distribution)
        platforms.add(report.platform)
        if (report.event == MoveCoachTelemetryReport.EVENT_LAUNCH) {
            launches.add(report.outcome)
            return
        }
        outcomes.add(report.outcome)
        report.fallbackReason?.let(fallbackReasons::add)
        report.waitMs?.let { wait ->
            allWaitMs.add(wait)
            if (report.outcome == "shown") {
                if (report.firstOfLaunch) shownWaitMsCold.add(wait) else shownWaitMs.add(wait)
            }
        }
        report.modelFirstTokenMs?.let(modelFirstTokenMs::add)
        report.rejectedRule?.let(rejectedRules::add)
        if (report.steps.isNotEmpty()) flows.add(report.steps.joinToString(">"))
        report.routeMs?.let(routeMs::add)
        report.answerChars?.let { answerChars.add(it.toLong()) }
    }

    @Synchronized
    fun summary(): MoveCoachTelemetrySummary = MoveCoachTelemetrySummary(
        since = startedAt.toString(),
        lastReportAt = lastReportAt?.toString(),
        reports = reports,
        launches = launches.snapshot(),
        moveOutcomes = outcomes.snapshot(),
        fallbackReasons = fallbackReasons.snapshot(),
        rejectedRules = rejectedRules.snapshot(),
        flows = flows.snapshot(),
        shownWaitMs = shownWaitMs.stats(),
        shownWaitMsFirstOfLaunch = shownWaitMsCold.stats(),
        allMovesWaitMs = allWaitMs.stats(),
        modelFirstTokenMs = modelFirstTokenMs.stats(),
        routeMs = routeMs.stats(),
        answerChars = answerChars.stats(),
        devices = devices.snapshot(),
        osVersions = osVersions.snapshot(),
        appVersions = appVersions.snapshot(),
        distributions = distributions.snapshot(),
        platforms = platforms.snapshot(),
    )

    /** Counts per key, with keys past [maxKeysPerTally] folded into [OVERFLOW_KEY]. */
    private inner class Tally {
        private val counts = linkedMapOf<String, Long>()

        fun add(key: String) {
            val bucket = if (key in counts || counts.size < maxKeysPerTally) key else OVERFLOW_KEY
            counts[bucket] = (counts[bucket] ?: 0L) + 1
        }

        fun snapshot(): Map<String, Long> = counts.entries.sortedByDescending { it.value }.associate { it.key to it.value }
    }

    /** The most recent [maxSamples] values, so the percentiles describe current builds. */
    private inner class Samples {
        private val values = ArrayDeque<Long>()

        fun add(value: Long) {
            if (values.size == maxSamples) values.removeFirst()
            values.addLast(value)
        }

        fun stats(): LatencyStats? {
            if (values.isEmpty()) return null
            val sorted = values.sorted()
            return LatencyStats(
                count = sorted.size,
                p50 = percentile(sorted, 50),
                p90 = percentile(sorted, 90),
                max = sorted.last(),
            )
        }
    }

    private companion object {
        const val OVERFLOW_KEY = "(other)"

        /** Nearest-rank percentile: an actual observed value, never an interpolation. */
        fun percentile(sorted: List<Long>, p: Int): Long {
            val rank = ((p / 100.0) * sorted.size).let { kotlin.math.ceil(it).toInt() }.coerceIn(1, sorted.size)
            return sorted[rank - 1]
        }
    }
}

/**
 * The summary over every report, plus one per platform.
 *
 * iOS and Android run different models on different hardware: Gemini Nano answers in about
 * 670 ms on a Pixel 10 Pro XL, while Foundation Models measured 0.9-1.8 s, and 5.7 s cold, on the
 * simulator. Pooled into one percentile, neither number would be readable, so
 * `GET /v1/telemetry/move-coach?platform=android` reads one platform's. Platforms are a closed set
 * ([MoveCoachTelemetryRules.PLATFORMS]), so this map cannot grow from forged reports.
 */
class MoveCoachTelemetryStores(newStore: () -> MoveCoachTelemetryStore = { MoveCoachTelemetryStore() }) {
    private val all = newStore()
    private val byPlatform = MoveCoachTelemetryRules.PLATFORMS.associateWith { newStore() }

    fun record(report: MoveCoachTelemetryReport) {
        all.record(report)
        byPlatform[report.platform]?.record(report)
    }

    /** Every platform's reports when [platform] is null; null for a platform that never reports. */
    fun summary(platform: String? = null): MoveCoachTelemetrySummary? =
        if (platform == null) all.summary() else byPlatform[platform]?.summary()
}

@Serializable
data class LatencyStats(val count: Int, val p50: Long, val p90: Long, val max: Long)

@Serializable
data class MoveCoachTelemetrySummary(
    /** When this process started counting. */
    val since: String,
    val lastReportAt: String?,
    val reports: Long,
    /** `model-available` / `model-unavailable`, one per app launch that checked. */
    val launches: Map<String, Long>,
    /** `shown` / `fallback` / `failed` / `cancelled`, one per coached move. */
    val moveOutcomes: Map<String, Long>,
    val fallbackReasons: Map<String, Long>,
    /** Which validator rule refused the model's answer, when one did. */
    val rejectedRules: Map<String, Long>,
    /** Each distinct step sequence (`route-start>route-decided>…`) and how often it ran. */
    val flows: Map<String, Long>,
    /** Wait for the model's text, excluding each launch's first (cold) request. */
    val shownWaitMs: LatencyStats?,
    /** The same, for each launch's first request only. */
    val shownWaitMsFirstOfLaunch: LatencyStats?,
    /** Every move, however it ended: what a player actually waited before the panel settled. */
    val allMovesWaitMs: LatencyStats?,
    val modelFirstTokenMs: LatencyStats?,
    val routeMs: LatencyStats?,
    /** Length of the model's answers before validation (characters, not milliseconds). */
    val answerChars: LatencyStats?,
    val devices: Map<String, Long>,
    val osVersions: Map<String, Long>,
    val appVersions: Map<String, Long>,
    val distributions: Map<String, Long>,
    /** `ios` / `android`: how many reports came from each app. */
    val platforms: Map<String, Long>,
)
