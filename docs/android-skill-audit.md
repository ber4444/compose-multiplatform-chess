# Android skill audit

Reviewed the twelve requested Android CLI skills against the source, resolved release manifest,
R8 configuration report and the public Play Data safety page. This review covers Android;
desktop/iOS/Wasm runtime bridges were not treated as Android JNI implementations.

| Skill | Result and action |
| --- | --- |
| r8-analyzer | Release shrinking, optimized resource shrinking and the optimized default config are enabled. Measured eligibility: optimization 91.05%, shrinking 91.33%, obfuscation 91.36%. No app-owned keep rules to remove. The largest upstream constraints are SceneView's Filament keep (6,968 items, 5.90%) and kotlin.math keep (1,630 items, 1.38%). Retain the documented strict-keep compatibility exception for ML Kit reflective constructors. |
| litert-runtime | Migrated Android Maia from legacy Interpreter to CompiledModel, reusing buffers on a dedicated owner thread, warming up and closing in order. Staged model files are versioned and excluded from backup. Retain bundled CPU execution for offline/non-GMS devices; no GPU migration is implied. Captured legacy logits before migration and compared all outputs on a physical device. |
| litert-lm | No Android LiteRT-LM dependency or runtime; the existing implementation is desktop/Wasm. No Android integration to repair or add. |
| play-policy-insights | Ran the prescribed triage, five delegated worker reviews, aggregation and report generation. The direct current Data safety page declares messages, device IDs, diagnostics and performance data. Its generated “non-compliant” label is a scanner false positive: it misses shared KMP chat transmission and says the declared messages are absent from code. ChatViewModel and KtorStreamingChatClient explicitly build and POST those messages. No account/demo-login flow or restricted dangerous permissions were found. Updated the historical store-document discrepancy. |
| ml-kit-genai-prompt-api | minSdk 26 and genai-prompt beta5 satisfy prerequisites. Availability/download checks and grounded fallback exist. Fixed ownership: borrowed cached clients remain open; temporary probes explicitly close. Schema-based structured output and prefix caching are optional follow-ups for measured workloads, rather than reasons to replace grounded text generation. |
| mlkit-agent-api | No AgentRunner, AgentSession or AppFunctions integration on Android. Rules Q&A uses Prompt API plus deterministic retrieval; no autonomous tool-loop implementation to repair. |
| edge-to-edge | enableEdgeToEdge, safe-area handling and Chat/Rules imePadding exist. Added the missing adjustResize activity setting. |
| testing-setup | Existing JUnit, kotlin.test, MockK, Compose device/desktop tests, UiAutomator journeys, parity tests and CI provide the test stack. Added ML Kit lifetime regressions and captured-output Maia migration coverage. Existing constructor injection and fakes remain; adding a DI framework, Robolectric, screenshot stack or coverage tooling is not needed to fix these issues. |
| navigation-3 | App uses a saveable enum destination plus BackHandler, not Navigation 2 or 3. No Nav3 API misuse. Adopting Nav3 is an optional navigation redesign. Draft/history restoration fixes and Android restoration tests belong to the coordinated Compose audit PR. |
| android-jni-security | No app-owned Android external/native declarations or C/C++ JNI bridge. Android uses upstream LiteRT/SceneView bindings; Stockfish is a subprocess executable. Third-party native boundary internals cannot be certified by this source review. Android runtime ownership is hardened as described above. |
| android-permissions-security | Checked the merged release manifest: no dangerous runtime permission flows, weak custom permissions or app-owned exported IPC services. AndroidX's dynamic-receiver permission is signature-protected; providers are private. Dependency FGS/boot/wake permissions require reevaluation if delivery dependencies change. |
| android-intent-security | Release has no incoming nested-intent forwarding or app-owned PendingIntent flow. Debug benchmark extras are gated by FLAG_DEBUGGABLE; PGN uses a user-triggered text share chooser. Exported library components are disabled or protected by platform permissions. No confirmed intent-redirection fix required. |

The raw policy scanner must not be used as a release approval gate: its source regexes also
misclassify trace calls as race/ethnicity and non-Android stockfish JavaScript as account data.
Review semantic data flow and the installed manifest before acting on its findings. The SDK's
documented diagnostics remain relevant even though chess-rule inference itself stays on device.

Coordination: the Compose audit owns common UI drafts/history state and its CLAUDE.md section;
this change owns Android runtime/ML Kit/IME configuration. No duplicate UI edits are included.

## Verification

- The complete repository CI command from CLAUDE.md passed (370 tasks, including Android debug
  and device-test APKs, desktop tests/distribution, shared target checks and production Wasm).
- `:ondeviceai:testAndroidHostTest`: 213 tests, no failures or skips. The borrowed-client
  regression was first observed failing with `model is closed` before applying the ownership fix.
- Physical Pixel 7a: `MaiaOnDeviceTest` passed 3/3, including the pinned model hash, full legacy
  logit comparison and PyTorch reference-move/share comparison.
- `:evals:run` passed. `:server:test` had 155 tests with no failures; 11 Docker-dependent tests
  were skipped locally (PostgresPassageRepositoryTest, OpeningRetrievalGroundingTest and
  CorpusStatusTest). The CI AI workflow must run these with Docker.
- Independent code review found no blocking issues. Forcing cancellation during native
  construction and overlapping native inference/close remains an additional coverage opportunity.

The minified Android release (`:androidApp:assembleRelease`) and final standalone R8 analysis
also passed after the fixes. The R8 scores above describe that final configuration.
