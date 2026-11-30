package com.example.ondeviceai

/**
 * Desktop runs no on-device model, so no route can be executed here.
 *
 * It used to build a LiteRT-LM generator (Qwen3-0.6B, `litertlm-jvm`) for [VendorRoute.LiteRtLm].
 * That path was removed after it lost to the deterministic coach on the golden set; see
 * `docs/benchmarks/on-device-ai/desktop-qwen3-coach-2026-11.md`. [probeAvailableLocalVendors]
 * reports nothing on this target, so the decider never hands this executor a route.
 */
actual class VendorRouteExecutor : AiRouteExecutor {
    actual override suspend fun execute(route: VendorRoute): OnDeviceTextGenerator? {
        return when (route) {
            is VendorRoute.LiteRtLm -> error("Wasm route on Desktop")
            is VendorRoute.MlKitPrompt -> error("Android route on Desktop")
            is VendorRoute.AppleFoundationModels -> error("iOS route on Desktop")
            is VendorRoute.CactusLocal -> error("Android route on Desktop")
        }
    }
}
