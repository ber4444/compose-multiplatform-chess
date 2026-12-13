package com.example.myapplication.movecoach

import android.content.Context
import android.os.Build
import android.os.PowerManager
import com.example.ondeviceai.AiAvailability
import com.example.ondeviceai.AiContextSnapshot
import com.example.ondeviceai.AiRouteExecutor
import com.example.ondeviceai.AiUserSetting
import com.example.ondeviceai.DefaultAiCoachOrchestrator
import com.example.ondeviceai.ModelPreference
import com.example.ondeviceai.ThermalState
import com.example.ondeviceai.VendorRoute
import com.example.ondeviceai.VendorRouteExecutor
import com.example.ondeviceai.bench.NoOpBenchProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** The one route the audit covered: Gemini Nano's FULL model. FAST is a different, unaudited model. */
private val GEMINI_NANO_FULL = VendorRoute.MlKitPrompt(ModelPreference.FULL)

/**
 * Attaches Gemini Nano to [manager] if this phone can run it, and reports the result once through
 * [telemetry].
 *
 * **The model is checked before anything is attached**, not left to the orchestrator, as on iOS:
 * a phone without it would otherwise show a spinner on every move before falling back to the line
 * it could have shown at once. Two things differ from iOS.
 *
 *  - **This can download the model.** A phone that supports Nano but has not fetched it reports
 *    DOWNLOADABLE; `warmup()` then asks AICore to download it and waits until AICore finishes, which
 *    can take minutes. The download is Android's own, and the privacy policy says the coach can
 *    prompt it. Callers run this only while *Use AI features* and the coach are both on, and
 *    cancel it if either goes off.
 *  - **Only FULL is checked**, not the shared `probeAvailableLocalVendors()`, which tries FAST
 *    first and would fetch both models. FAST still reports `Feature 645` on the audited phone.
 *
 * [isForegrounded] is read per request: AICore refuses to generate in the background
 * (`[ErrorCode 30] Background usage is blocked`), and the decider must see "backgrounded" and fall
 * back, rather than reach the model and get an error it can only report as a generation failure.
 */
internal suspend fun attachGeminiNanoCoach(
    manager: MoveCoachManager,
    telemetry: MoveCoachTelemetry?,
    isForegrounded: () -> Boolean,
    thermalState: () -> ThermalState,
    executor: AiRouteExecutor = VendorRouteExecutor(),
): Boolean {
    val available = withContext(Dispatchers.IO) { prepareModel(executor, GEMINI_NANO_FULL) }
    telemetry?.reportLaunch(modelAvailable = available)
    if (!available) return false
    manager.attachCoachOrchestrator(
        DefaultAiCoachOrchestrator(
            executor = executor,
            contextProvider = {
                AiContextSnapshot(
                    availableLocalVendors = listOf(GEMINI_NANO_FULL),
                    isAppForegrounded = isForegrounded(),
                    userSetting = AiUserSetting.OFFLINE_ONLY,
                    thermalState = thermalState(),
                )
            },
            benchProbe = telemetry?.flowRecorder ?: NoOpBenchProbe,
        ),
        runReporter = telemetry,
    )
    return true
}

private suspend fun prepareModel(executor: AiRouteExecutor, route: VendorRoute): Boolean {
    val generator = try {
        executor.execute(route)
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        null
    } ?: return false
    return try {
        var status = generator.status()
        if (status is AiAvailability.Downloadable || status is AiAvailability.Downloading) {
            generator.warmup()
            status = generator.status()
        }
        status is AiAvailability.Available
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        false
    } finally {
        // Returns the executor's cached generator; it does not close it.
        withContext(NonCancellable) { runCatching { generator.release() } }
    }
}

internal fun androidThermalState(context: Context): ThermalState {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return ThermalState.UNKNOWN
    val power = context.getSystemService(PowerManager::class.java) ?: return ThermalState.UNKNOWN
    return when (power.currentThermalStatus) {
        PowerManager.THERMAL_STATUS_NONE -> ThermalState.NOMINAL
        PowerManager.THERMAL_STATUS_LIGHT, PowerManager.THERMAL_STATUS_MODERATE -> ThermalState.FAIR
        PowerManager.THERMAL_STATUS_SEVERE -> ThermalState.SERIOUS
        PowerManager.THERMAL_STATUS_CRITICAL,
        PowerManager.THERMAL_STATUS_EMERGENCY,
        PowerManager.THERMAL_STATUS_SHUTDOWN,
        -> ThermalState.CRITICAL
        else -> ThermalState.UNKNOWN
    }
}

/** Null when the installer is unknown, which [androidDistribution] treats as "not the Play Store". */
internal fun installerPackageName(context: Context): String? = runCatching {
    val pm = context.packageManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        pm.getInstallSourceInfo(context.packageName).installingPackageName
    } else {
        @Suppress("DEPRECATION")
        pm.getInstallerPackageName(context.packageName)
    }
}.getOrNull()

/** The non-identifying facts every report carries; see `MoveCoachTelemetryReport`. */
internal fun androidTelemetryBuild(context: Context, distribution: AndroidDistribution): TelemetryBuild {
    val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
    val versionCode = when {
        info == null -> 0L
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> info.longVersionCode
        else -> @Suppress("DEPRECATION") info.versionCode.toLong()
    }
    return TelemetryBuild(
        platform = "android",
        appVersion = androidTelemetryAppVersion(info?.versionName, versionCode),
        osVersion = androidTelemetryOsVersion(Build.VERSION.RELEASE ?: "", Build.VERSION.SDK_INT),
        deviceModel = androidTelemetryDeviceModel(Build.MANUFACTURER ?: "", Build.MODEL ?: ""),
        distribution = distribution.slug,
        route = GEMINI_NANO_FULL_ROUTE,
    )
}
