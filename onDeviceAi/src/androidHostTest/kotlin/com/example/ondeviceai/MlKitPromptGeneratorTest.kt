package com.example.ondeviceai

import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.Assert.assertTrue

class MlKitPromptGeneratorTest {
    @Test
    fun `returning a borrowed generator leaves it usable for the next request`() = runTest {
        var closed = false
        val model = mockk<GenerativeModel>()
        every { model.close() } answers { closed = true }
        coEvery { model.checkStatus() } answers {
            check(!closed) { "model is closed" }
            FeatureStatus.AVAILABLE
        }
        mockkObject(Generation)
        try {
            every { Generation.getClient(any()) } returns model
            val generator = MlKitPromptGenerator(ModelPreference.FULL)
            assertEquals(AiAvailability.Available, generator.status())
            generator.release()
            assertEquals(AiAvailability.Available, generator.status())
        } finally {
            model.close()
            unmockkObject(Generation)
        }
    }

    @Test
    fun `temporary availability probes close their clients`() = runTest {
        val closed = mutableListOf<Boolean>()
        mockkObject(Generation)
        io.mockk.mockkStatic(android.util.Log::class)
        try {
            every { android.util.Log.d(any(), any()) } returns 0
            every { Generation.getClient(any()) } answers {
                val index = closed.size
                closed += false
                mockk<GenerativeModel> {
                    coEvery { checkStatus() } returns FeatureStatus.UNAVAILABLE
                    every { close() } answers { closed[index] = true }
                }
            }
            assertTrue(probeAvailableLocalVendors().isEmpty())
            assertEquals(listOf(true, true), closed)
        } finally {
            io.mockk.unmockkStatic(android.util.Log::class)
            unmockkObject(Generation)
        }
    }
}
