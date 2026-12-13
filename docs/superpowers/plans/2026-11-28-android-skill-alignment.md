# Android skill alignment implementation plan

**Goal:** Address confirmed findings from the twelve-skill Android review.

**Architecture:** Keep platform runtimes separate and preserve the common chess API. Android's ML Kit cache owns its clients; temporary probes explicitly close theirs. Maia retains its bundled, pinned CPU runtime for offline operation, with a dedicated thread owning CompiledModel and its reusable buffers.

**Scope:** User requested the audit and then instructed “Address findings when done.” Implement directly in the existing worktree; no publication or library migrations unrelated to findings.

- [x] Reproduce the cached ML Kit client being closed after a borrowed request with an Android host regression test. Make borrowed release non-destructive and explicitly close probe clients.
- [x] Capture legacy Maia logits on the connected device before changing inference. Migrate the Android helper to CompiledModel, preserve CPU execution and two threads, warm up and clean up on its owning thread. Compare all logits against the captured fixture and retain PyTorch parity tests.
- [x] Add adjustResize to the launcher activity. Coordinate chat/rules drafts and selected history ID with the parallel Compose audit; transfer the Android restoration regressions there to avoid duplicate UI edits.
- [x] Update stale store-audit documentation and record the twelve skill outcomes. Do not install unused LiteRT-LM/Agent APIs, force Navigation 3 adoption, change third-party JNI or remove the documented R8 compatibility exception.
- [x] Run focused regressions, Android builds/device tests, AI gates and the repository CI build command. Review the final diff and report external prerequisites or failures accurately.

Review focus: repeated Rules Q&A requests, probe cleanup, inference close during cancellation, model input ordering and numerical parity, IME visibility, restored/deleted saved-game selection, and false positives in the automated policy report.

Execution evidence: ML Kit borrowed-client regression failed with `Error(message=model is closed)` before the fix. Both the fix and the AI host suite passed (213 tests). Captured legacy outputs on a Pixel 7a before migration; all three migrated Maia device tests passed. UI restoration is owned by the coordinated Compose PR. Independent review found no actionable correctness issues. The full cross-platform CI command, minified Android release, final R8 analysis and AI eval gate passed; 11 Docker-dependent server tests skipped locally. Forced native cancellation/interleaved-close testing remains a non-blocking coverage improvement.
