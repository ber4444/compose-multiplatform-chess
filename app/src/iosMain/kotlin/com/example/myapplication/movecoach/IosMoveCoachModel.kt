package com.example.myapplication.movecoach

import com.example.ondeviceai.AiAvailability
import com.example.ondeviceai.AiContextSnapshot
import com.example.ondeviceai.AiRouteExecutor
import com.example.ondeviceai.AiUserSetting
import com.example.ondeviceai.DefaultAiCoachOrchestrator
import com.example.ondeviceai.ThermalState
import com.example.ondeviceai.VendorRoute
import com.example.ondeviceai.VendorRouteExecutor
import com.example.ondeviceai.bench.NoOpBenchProbe
import com.example.ondeviceai.probeAvailableLocalVendors
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.NSBundle
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSProcessInfoThermalState
import platform.Foundation.thermalState
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.posix.uname
import platform.posix.utsname

/**
 * Who gets Foundation Models behind the Move Coach.
 *
 * The model passed the Layer 4 blind audit (53/2/45, no hallucinations;
 * `docs/benchmarks/on-device-ai/foundation-models-coach-prompt-2026-12.md`), but only on the
 * simulator and only on opening positions. It ships to [EVERYONE] anyway, because TestFlight has
 * no testers: the App Store is where real phones are, and their [MoveCoachTelemetry] reports are
 * how the owner finds out how it performs there. The validator still vetoes every answer it
 * cannot ground, and a veto shows the deterministic line.
 */
internal enum class MoveCoachModelRollout {
    /** Deterministic coach everywhere, as before December 2026. The kill switch. */
    OFF,

    /** Debug and TestFlight builds only; the App Store build stays deterministic. */
    PRE_RELEASE,

    /** Every build, the App Store included. */
    EVERYONE,
}

/** The one switch. Android's counterpart is `ANDROID_MOVE_COACH_ROLLOUT`, also `EVERYONE`. */
internal val MOVE_COACH_MODEL_ROLLOUT: MoveCoachModelRollout = MoveCoachModelRollout.EVERYONE

/** How this binary reached the phone. */
internal enum class IosDistribution(val slug: String) {
    DEBUG("debug"),
    TESTFLIGHT("testflight"),
    APP_STORE("app-store"),
}

/**
 * Tells TestFlight from the App Store at **run time**, because it cannot be a build flag: the
 * App Store build *is* a TestFlight build, promoted unchanged, so anything compiled in would ship
 * to the App Store too. It labels the reports, and gates the model under [MoveCoachModelRollout.PRE_RELEASE].
 *
 * TestFlight (and any non-App Store install) gets a receipt named `sandboxReceipt`. A missing or
 * unexpected receipt reads as [IosDistribution.APP_STORE], so under `PRE_RELEASE` the check fails
 * closed: the worst case is a TestFlight build without the model, never an App Store user with it.
 */
internal fun iosDistribution(isDebugBinary: Boolean, receiptName: String?): IosDistribution = when {
    isDebugBinary -> IosDistribution.DEBUG
    receiptName == SANDBOX_RECEIPT -> IosDistribution.TESTFLIGHT
    else -> IosDistribution.APP_STORE
}

internal fun shouldAttachMoveCoachModel(rollout: MoveCoachModelRollout, distribution: IosDistribution): Boolean =
    when (rollout) {
        MoveCoachModelRollout.OFF -> false
        MoveCoachModelRollout.PRE_RELEASE -> distribution != IosDistribution.APP_STORE
        MoveCoachModelRollout.EVERYONE -> true
    }

/**
 * App Store and TestFlight builds report; a debug build only when launched with
 * `CHESS_COACH_TELEMETRY=1`, so the owner's own simulator runs do not pose as a stranger's phone.
 * The App Store reports are declared: the privacy policy's connections table and the App Privacy
 * label's Diagnostics > Performance Data (not linked to the user).
 */
internal fun shouldSendCoachTelemetry(distribution: IosDistribution, debugOptIn: Boolean): Boolean =
    when (distribution) {
        IosDistribution.APP_STORE, IosDistribution.TESTFLIGHT -> true
        IosDistribution.DEBUG -> debugOptIn
    }

/**
 * `appStoreReceiptURL` is deprecated since iOS 18 in favour of StoreKit 2's
 * `AppTransaction.environment`, which is Swift-only and asynchronous. The property still returns
 * the URL, and [iosDistribution] fails closed if it ever stops doing so.
 */
@Suppress("DEPRECATION")
internal fun appStoreReceiptName(): String? = NSBundle.mainBundle.appStoreReceiptURL?.lastPathComponent

/**
 * Attaches Foundation Models to [manager] if this phone can run it right now, and reports the
 * result once through [telemetry].
 *
 * **The model is checked before anything is attached**, not left to the orchestrator: an iPhone
 * without Apple Intelligence would otherwise show a spinner on every move before falling back to
 * the line it could have shown at once. A model that is still downloading counts as unavailable
 * for this launch; the next launch checks again.
 *
 * Call it only while the coach is switched on: probing is what touches the model.
 */
internal suspend fun attachFoundationModelsCoach(
    manager: MoveCoachManager,
    telemetry: MoveCoachTelemetry?,
    executor: AiRouteExecutor = VendorRouteExecutor(),
    probe: suspend () -> List<VendorRoute> = ::probeAvailableLocalVendors,
    isForegrounded: suspend () -> Boolean = ::isAppForegrounded,
    thermalState: () -> ThermalState = ::currentThermalState,
): Boolean {
    val vendors = probe().filterIsInstance<VendorRoute.AppleFoundationModels>()
    val available = vendors.isNotEmpty() && modelReady(executor, vendors.first())
    telemetry?.reportLaunch(modelAvailable = available)
    if (!available) return false
    manager.attachCoachOrchestrator(
        DefaultAiCoachOrchestrator(
            executor = executor,
            // Read per request, never captured: a phone that was in the foreground when the
            // coach was attached is not necessarily in it when the next move is assessed, and
            // the decider must see "backgrounded" rather than the model failing.
            contextProvider = {
                AiContextSnapshot(
                    availableLocalVendors = vendors,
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

private suspend fun modelReady(executor: AiRouteExecutor, route: VendorRoute): Boolean {
    val generator = runCatching { executor.execute(route) }.getOrNull() ?: return false
    return try {
        generator.status() is AiAvailability.Available
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        false
    } finally {
        runCatching { generator.release() }
    }
}

/** `applicationState` is main-thread-only UIKit state; the orchestrator runs on a background dispatcher. */
internal suspend fun isAppForegrounded(): Boolean = withContext(Dispatchers.Main) {
    UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground
}

internal fun currentThermalState(): ThermalState = when (NSProcessInfo.processInfo.thermalState) {
    NSProcessInfoThermalState.NSProcessInfoThermalStateNominal -> ThermalState.NOMINAL
    NSProcessInfoThermalState.NSProcessInfoThermalStateFair -> ThermalState.FAIR
    NSProcessInfoThermalState.NSProcessInfoThermalStateSerious -> ThermalState.SERIOUS
    NSProcessInfoThermalState.NSProcessInfoThermalStateCritical -> ThermalState.CRITICAL
    else -> ThermalState.UNKNOWN
}

/** The non-identifying facts every report carries; see `MoveCoachTelemetryReport`. */
@OptIn(ExperimentalForeignApi::class)
internal fun iosTelemetryBuild(distribution: IosDistribution): TelemetryBuild {
    val info = NSBundle.mainBundle.infoDictionary
    val version = info?.get("CFBundleShortVersionString") as? String ?: "unknown"
    val build = info?.get("CFBundleVersion") as? String ?: "unknown"
    val os = NSProcessInfo.processInfo.operatingSystemVersion.useContents { "$majorVersion.$minorVersion" }
    // On the simulator uname says "arm64"; the simulated model is in the environment instead.
    val simulated = NSProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"] as? String
    val machine = simulated?.let { "simulator:$it" } ?: memScoped {
        val name = alloc<utsname>()
        if (uname(name.ptr) == 0) name.machine.toKString() else "unknown"
    }
    return TelemetryBuild(
        platform = "ios",
        appVersion = "$version ($build)",
        osVersion = os,
        deviceModel = machine,
        distribution = distribution.slug,
        route = FOUNDATION_MODELS_ROUTE,
    )
}

private const val SANDBOX_RECEIPT = "sandboxReceipt"
internal const val FOUNDATION_MODELS_ROUTE = "apple-foundation-models"
