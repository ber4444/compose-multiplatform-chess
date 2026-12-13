package com.example.ondeviceai

/**
 * Android's AI runtime seam: ML Kit only.
 *
 * Cactus was removed after every model in its catalog was benchmarked on real hardware and all of
 * them lost to the deterministic text, on latency, on truth, or both:
 * `gemma3-270m` echoed its own prompt, `qwen3-0.6` needed 20-36 s because every `qwen3-*` is a
 * reasoning model and `/no_think` is inert through Cactus, `gemma3-1b` spent 5-20 s on generic
 * waffle, and `lfm2-700m` was fluent and false ("Nh3 … immediately controls the center" about a
 * knight on the rim). On Game Summary — the surface with **no response validator at all** —
 * `gemma3-1b` invented a bishop sacrifice on move 1 and once answered in German, and all three runs
 * were accepted. See `docs/benchmarks/on-device-ai/android-model-latency-2026-08.md`.
 *
 * **ML Kit reaches a real model.** FAST and FULL are different base models and so different AICore
 * features: a Pixel 10 Pro XL reports FULL as available (`nano-v4-full` in December 2026) and FAST
 * as `FEATURE_NOT_FOUND: Feature 645`. Emulators report `Unavailable` and fall through to
 * deterministic text.
 *
 * **Move Coach: yes, FULL only, since 2026-12-13.** On the 2026-12 facts and prompt it passed the
 * blind audit from two raters (98/0/2 and 84/0/16, no hallucinations), at about 670 ms complete,
 * once `MoveCoachResponseValidator` rejected one claim the first round disputed
 * (`docs/benchmarks/on-device-ai/gemini-nano-coach-audit-2026-12.md`). `:app` attaches it in
 * `attachGeminiNanoCoach`, behind its rollout switch and the user's AI switches. **Game Summary**
 * has had no app UI since #168; its 2026-08 measurement is in
 * `docs/benchmarks/on-device-ai/game-summary-2026-08.md`.
 */
actual class VendorRouteExecutor : AiRouteExecutor {
    actual override suspend fun execute(route: VendorRoute): OnDeviceTextGenerator? {
        return when (route) {
            // Cached per preference: a fresh instance per execute() would pay ML Kit's model setup
            // on every request. FAST and FULL are different models, hence the key.
            is VendorRoute.MlKitPrompt -> cachedMlKit.getOrPut(route.preference) {
                MlKitPromptGenerator(route.preference)
            }
            is VendorRoute.AppleFoundationModels -> error("iOS route on Android")
            is VendorRoute.LiteRtLm -> error("Desktop/Wasm route on Android")
        }
    }
}

/**
 * Process-wide. Deliberately never cleared — `release()` borrows and returns a generator, it does
 * not destroy one.
 */
private val cachedMlKit = java.util.concurrent.ConcurrentHashMap<ModelPreference, MlKitPromptGenerator>()
