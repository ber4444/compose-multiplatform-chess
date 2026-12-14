package com.example.myapplication.movecoach

import com.example.myapplication.GameViewModel
import com.example.ondeviceai.AiAvailability
import com.example.ondeviceai.FakeTextGenerator
import com.example.ondeviceai.FakeVendorRouteExecutor
import com.example.ondeviceai.VendorRoute
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IosMoveCoachModelTest {

    @Test
    fun distributionComesFromTheReceiptAndFailsClosed() {
        assertEquals(IosDistribution.DEBUG, iosDistribution(isDebugBinary = true, receiptName = "sandboxReceipt"))
        assertEquals(IosDistribution.TESTFLIGHT, iosDistribution(isDebugBinary = false, receiptName = "sandboxReceipt"))
        assertEquals(IosDistribution.APP_STORE, iosDistribution(isDebugBinary = false, receiptName = "receipt"))
        assertEquals(IosDistribution.APP_STORE, iosDistribution(isDebugBinary = false, receiptName = null))
    }

    @Test
    fun rolloutDecidesWhoGetsTheModel() {
        IosDistribution.entries.forEach { distribution ->
            assertFalse(shouldAttachMoveCoachModel(MoveCoachModelRollout.OFF, distribution))
            assertTrue(shouldAttachMoveCoachModel(MoveCoachModelRollout.EVERYONE, distribution))
        }
        assertFalse(shouldAttachMoveCoachModel(MoveCoachModelRollout.PRE_RELEASE, IosDistribution.APP_STORE))
        assertTrue(shouldAttachMoveCoachModel(MoveCoachModelRollout.PRE_RELEASE, IosDistribution.TESTFLIGHT))
    }

    @Test
    fun theOwnersDebugRunsDoNotPoseAsAStrangersPhone() {
        assertTrue(shouldSendCoachTelemetry(IosDistribution.APP_STORE, debugOptIn = false))
        assertTrue(shouldSendCoachTelemetry(IosDistribution.TESTFLIGHT, debugOptIn = false))
        assertFalse(shouldSendCoachTelemetry(IosDistribution.DEBUG, debugOptIn = false))
        assertTrue(shouldSendCoachTelemetry(IosDistribution.DEBUG, debugOptIn = true))
    }

    @Test
    fun aPhoneWithoutAppleIntelligenceGetsNoOrchestratorAndNoSpinner() = runTest {
        val vm = GameViewModel()
        val manager = MoveCoachManager(vm)
        val generator = FakeTextGenerator(status = AiAvailability.Unavailable)

        val attached = attachFoundationModelsCoach(
            manager = manager,
            telemetry = null,
            executor = FakeVendorRouteExecutor(generator),
            probe = { listOf(VendorRoute.AppleFoundationModels()) },
            isForegrounded = { true },
        )

        assertFalse(attached)
        assertFalse(manager.hasOrchestrator)
        assertEquals(1, generator.releaseCount, "the availability check must hand its generator back")
        manager.close()
        vm.close()
    }

    @Test
    fun noRegisteredProviderMeansNoProbeOfTheModel() = runTest {
        val vm = GameViewModel()
        val manager = MoveCoachManager(vm)
        val generator = FakeTextGenerator()

        val attached = attachFoundationModelsCoach(
            manager = manager,
            telemetry = null,
            executor = FakeVendorRouteExecutor(generator),
            probe = { emptyList() },
            isForegrounded = { true },
        )

        assertFalse(attached)
        assertEquals(0, generator.releaseCount)
        manager.close()
        vm.close()
    }

    @Test
    fun anAvailableModelIsAttached() = runTest {
        val vm = GameViewModel()
        val manager = MoveCoachManager(vm)
        val generator = FakeTextGenerator(status = AiAvailability.Available)

        val attached = attachFoundationModelsCoach(
            manager = manager,
            telemetry = null,
            executor = FakeVendorRouteExecutor(generator),
            probe = { listOf(VendorRoute.AppleFoundationModels()) },
            isForegrounded = { true },
        )

        assertTrue(attached)
        assertTrue(manager.hasOrchestrator)
        assertEquals(1, generator.releaseCount)
        manager.close()
        vm.close()
    }

    @Test
    fun theBuildFactsCarryNoIdentifier() {
        val build = iosTelemetryBuild(IosDistribution.DEBUG)
        assertEquals("ios", build.platform)
        assertEquals("debug", build.distribution)
        assertTrue(build.osVersion.matches(Regex("[0-9.]+")), build.osVersion)
        // The simulator reports the model it simulates; a phone reports its hardware model.
        assertTrue(build.deviceModel.matches(Regex("[A-Za-z0-9,:._-]+")), build.deviceModel)
    }
}
