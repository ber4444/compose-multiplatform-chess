package com.example.myapplication.movecoach

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AndroidMoveCoachPolicyTest {
    @Test
    fun `the Play Store installer is what makes a release a Play release`() {
        assertEquals(AndroidDistribution.GOOGLE_PLAY, androidDistribution(isDebuggable = false, installerPackage = "com.android.vending"))
        assertEquals(AndroidDistribution.OTHER, androidDistribution(isDebuggable = false, installerPackage = null))
        assertEquals(AndroidDistribution.OTHER, androidDistribution(isDebuggable = false, installerPackage = "com.android.shell"))
        // A debug build is a debug build however it was installed.
        assertEquals(AndroidDistribution.DEBUG, androidDistribution(isDebuggable = true, installerPackage = "com.android.vending"))
    }

    @Test
    fun `the rollout switch decides who gets the model`() {
        for (distribution in AndroidDistribution.entries) {
            assertFalse(shouldAttachAndroidMoveCoachModel(AndroidMoveCoachRollout.OFF, distribution))
            assertTrue(shouldAttachAndroidMoveCoachModel(AndroidMoveCoachRollout.EVERYONE, distribution))
            assertEquals(
                distribution == AndroidDistribution.DEBUG,
                shouldAttachAndroidMoveCoachModel(AndroidMoveCoachRollout.DEBUG_ONLY, distribution),
            )
        }
    }

    @Test
    fun `only the Play release reports unless a debug run opts in`() {
        assertTrue(shouldSendAndroidCoachTelemetry(AndroidDistribution.GOOGLE_PLAY, debugOptIn = false))
        assertFalse(shouldSendAndroidCoachTelemetry(AndroidDistribution.DEBUG, debugOptIn = false))
        assertTrue(shouldSendAndroidCoachTelemetry(AndroidDistribution.DEBUG, debugOptIn = true))
        // Benchmark and sideloaded builds never report, opted in or not.
        assertFalse(shouldSendAndroidCoachTelemetry(AndroidDistribution.OTHER, debugOptIn = true))
    }

    @Test
    fun `report fields fit the server charsets`() {
        // The patterns in MoveCoachTelemetryRules and server/openapi.yaml.
        val deviceModel = Regex("[A-Za-z0-9,:._-]{1,48}")
        val appVersion = Regex("[A-Za-z0-9 .()_-]{1,32}")
        val osVersion = Regex("[0-9.]{1,16}")
        val slug = Regex("[a-z0-9-]{1,40}")

        assertEquals("Google:Pixel_10_Pro_XL", androidTelemetryDeviceModel("Google", "Pixel 10 Pro XL"))
        assertEquals("samsung:SM-S928B", androidTelemetryDeviceModel("samsung", "SM-S928B"))
        val long = androidTelemetryDeviceModel("Manufacturer With A Long Name", "Model (Ü) ".repeat(8))
        assertTrue(deviceModel.matches(long), long)
        assertEquals("unknown", androidTelemetryDeviceModel("", " "))

        assertEquals("1.4 (58)", androidTelemetryAppVersion("1.4", 58))
        assertEquals("1.4.0-rc_1 build (58)", androidTelemetryAppVersion("1.4.0-rc+1 build", 58))
        assertEquals("unknown (1)", androidTelemetryAppVersion(null, 1))
        assertTrue(appVersion.matches(androidTelemetryAppVersion("x".repeat(40), Long.MAX_VALUE)))

        assertEquals("17", androidTelemetryOsVersion("17", 37))
        assertEquals("16.1", androidTelemetryOsVersion("16.1", 36))
        assertEquals("37", androidTelemetryOsVersion("Baklava", 37))
        assertTrue(osVersion.matches(androidTelemetryOsVersion("Baklava", 37)))

        for (value in AndroidDistribution.entries.map { it.slug } + GEMINI_NANO_FULL_ROUTE + "android") {
            assertTrue(slug.matches(value), value)
        }
    }
}
