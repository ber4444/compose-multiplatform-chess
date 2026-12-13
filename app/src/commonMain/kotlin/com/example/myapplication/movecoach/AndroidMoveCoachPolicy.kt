package com.example.myapplication.movecoach

/**
 * Who gets Gemini Nano (ML Kit / AICore, the FULL model) behind the Android Move Coach.
 *
 * The model passed the Layer 4 blind audit on a Pixel 10 Pro XL from two raters, 98/0/2 and
 * 84/0/16 with no hallucinations, once `validateEngineTopChoiceClaim` was in the validator
 * (`docs/benchmarks/on-device-ai/gemini-nano-coach-audit-2026-12.md`). It ships to [EVERYONE] for
 * the reason iOS does (`MOVE_COACH_MODEL_ROLLOUT` in `IosMoveCoachModel.kt`): the Play Store is
 * where the phones are, and the reports are how the owner finds out how it does on them. The
 * validator still vetoes every answer it cannot ground, and a veto shows the deterministic line.
 *
 * These decisions take no Android types, so `commonTest` can pin them: `:app` has no Android
 * host-test source set. The Android wiring is `AndroidMoveCoachModel.kt` in `androidMain`.
 */
internal enum class AndroidMoveCoachRollout {
    /** Deterministic coach everywhere. The kill switch. */
    OFF,

    /**
     * Debug builds only. There is no `PRE_RELEASE` as on iOS: an internal-track install and a
     * production one are the same binary from the same installer, so Android cannot tell them apart.
     */
    DEBUG_ONLY,

    /** Every build, the Play Store release included. */
    EVERYONE,
}

/** The one switch for Android. */
internal val ANDROID_MOVE_COACH_ROLLOUT: AndroidMoveCoachRollout = AndroidMoveCoachRollout.EVERYONE

/** How this APK reached the phone. [slug] is what a report carries. */
internal enum class AndroidDistribution(val slug: String) {
    DEBUG("debug"),
    GOOGLE_PLAY("google-play"),

    /**
     * A release build installed some other way: over adb, as a sideloaded APK, or as the
     * `benchmark` build type that `:macrobenchmark` installs. Never reported.
     */
    OTHER("android-other"),
}

internal const val GOOGLE_PLAY_INSTALLER: String = "com.android.vending"

/** The report's `route` for the one model this audit covered. FAST is a different model, and unaudited. */
internal const val GEMINI_NANO_FULL_ROUTE: String = "mlkit-aicore-full"

internal fun androidDistribution(isDebuggable: Boolean, installerPackage: String?): AndroidDistribution = when {
    isDebuggable -> AndroidDistribution.DEBUG
    installerPackage == GOOGLE_PLAY_INSTALLER -> AndroidDistribution.GOOGLE_PLAY
    else -> AndroidDistribution.OTHER
}

internal fun shouldAttachAndroidMoveCoachModel(
    rollout: AndroidMoveCoachRollout,
    distribution: AndroidDistribution,
): Boolean = when (rollout) {
    AndroidMoveCoachRollout.OFF -> false
    AndroidMoveCoachRollout.DEBUG_ONLY -> distribution == AndroidDistribution.DEBUG
    AndroidMoveCoachRollout.EVERYONE -> true
}

/**
 * The Play Store release reports; a debug build only when launched with the `coach_telemetry`
 * extra, so the owner's own runs do not pose as a stranger's phone. Any other release, which
 * includes every benchmark run, never reports.
 */
internal fun shouldSendAndroidCoachTelemetry(distribution: AndroidDistribution, debugOptIn: Boolean): Boolean =
    when (distribution) {
        AndroidDistribution.GOOGLE_PLAY -> true
        AndroidDistribution.DEBUG -> debugOptIn
        AndroidDistribution.OTHER -> false
    }

/*
 * The server refuses a whole report if any field leaves its charset (`MoveCoachTelemetryRules`),
 * so these fit Android's free-form build strings to it rather than lose the report.
 * `Build.MODEL` is "Pixel 10 Pro XL", with spaces the server does not accept.
 */

/** `Google:Pixel_10_Pro_XL`, within `[A-Za-z0-9,:._-]{1,48}`. */
internal fun androidTelemetryDeviceModel(manufacturer: String, model: String): String {
    val raw = listOf(manufacturer, model).filter { it.isNotBlank() }.joinToString(":")
    return fitTo(raw, maxLength = 48) { it.isLetterOrDigitAscii() || it in ",:._-" }
}

/** `1.4 (58)`, within `[A-Za-z0-9 .()_-]{1,32}`. */
internal fun androidTelemetryAppVersion(versionName: String?, versionCode: Long): String {
    val name = versionName?.takeIf { it.isNotBlank() } ?: "unknown"
    return fitTo("$name ($versionCode)", maxLength = 32) { it.isLetterOrDigitAscii() || it in " .()_-" }
}

/** `Build.VERSION.RELEASE` ("17", "16.1"), else the SDK level, within `[0-9.]{1,16}`. */
internal fun androidTelemetryOsVersion(release: String, sdkInt: Int): String {
    val digits = release.filter { it.isDigit() || it == '.' }.trim('.').take(16)
    return digits.ifEmpty { sdkInt.toString() }
}

private fun fitTo(raw: String, maxLength: Int, allowed: (Char) -> Boolean): String {
    val fitted = raw.trim().map { if (allowed(it)) it else '_' }.joinToString("").take(maxLength)
    return fitted.ifEmpty { "unknown" }
}

private fun Char.isLetterOrDigitAscii(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
