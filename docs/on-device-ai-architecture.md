# On-Device AI Architecture

This document describes the architecture of the on-device AI move coach introduced in the `:onDeviceAi` module.

## Architecture Overview

The `:onDeviceAi` module sits between the game engine and the UI. The chess game logic does not know about language models; it simply exposes an interface (`OnDeviceTextGenerator`, `AiCoachOrchestrator`) that platform code implements. 

The module owns:
- **Semantic request/response models**: `MoveCoachRequest` (FEN, best move, tactical tags, evaluation) and `MoveCoachExplanation` (headline, body, confidence, metrics).
- **Routing policy**: Pure Kotlin logic that decides between on-device inference, cloud inference, or a rule-based fallback based on privacy class, latency budget, thermal state, and user settings.
- **Prompt builder**: Assembles a grounded prompt from the request's whitelisted chess fields, intentionally preventing user input from entering the system instruction.
- **Response validator**: Rejects responses that are too long, ungrounded, or contain forbidden phrases, going straight to a deterministic fallback.
- **Deterministic fallback**: Rule-based explanation built from the same tactical tags, ensuring the panel always shows useful information even when the model is unavailable.
- **Orchestrator**: Drives the flow (route → generate → validate → fallback) as a Kotlin `Flow`.

The chess app (outside of `:onDeviceAi`) owns:
- **Context extraction**: Derives tactical tags (capture, check, castle, promotion, develops, center-control, king-safety, opening) from before/after game states.
- **UI state**: A sealed `MoveCoachUiState` that drives a Compose panel.
- **Timing**: Fires the coach after Black's move; cancels stale jobs on reset or new White move.

## Prompting Strategy

The prompt is intentionally narrow and grounded. The model isn't asked to reason about chess — Stockfish already did that. It is asked to *rephrase app-supplied facts* in natural language.

**System instruction:**
```text
You are a chess coach explaining a single move to a casual player.
Say WHY the move is good in 1-2 short sentences.
Be specific: mention the piece, the square, and what it does.
Do not mention openings by name, engine depth, or ratings.

Good: "Nf3 develops the knight and controls the central e5/d4 squares."
Bad: "This is a good move that improves the position."
```

**User prompt:**
```text
Move: Knight g1→f3
Key points: develops a piece, controls the center, opening-phase move

Explain this move in 1-2 sentences:
```

The "Key points" come from deterministic tags derived from the game state: `develops`, `center-control`, `king-safety`, `capture`, `check`, `castle`, `promotion`, `material-swing`, `pawn-push`, `opening`.

## Fallback Logic

When the model is unavailable (slow device, Apple Intelligence off, validation failed), the orchestrator produces a deterministic explanation from the tags:

- "Nf3 develops a piece to an active square. It fights for the center."
- "Qh5 delivers checkmate."
- "O-O castles kingside, tucking the king to safety."

This fallback ensures the panel always shows something useful when no local model is available — on JS (the React Native compile target, which has no WebGPU/workers), on desktop (its Qwen3 coach lost to the deterministic line on the golden set and was removed, see `docs/benchmarks/on-device-ai/desktop-qwen3-coach-2026-11.md`), on the web unless `?coach=1` is set, on an iPhone without Apple Intelligence or an Android phone where AICore cannot provide Gemini Nano's FULL model, when a model download fails, or when validation rejects the model's output. Since 2026-12-13, iOS attaches Foundation Models and Android attaches Gemini Nano in every build, after each passed its blind audit (`foundation-models-coach-prompt-2026-12.md`, `gemini-nano-coach-audit-2026-12.md`); see [ai-features.md](ai-features.md#on-device-runtimes).

## Routing Policy

The routing policy models three routes: `OnDevice`, `Cloud`, and `Fallback`. The architecture uses single-layer type-enforced routing: the `Decision.RunOnDevice` decision itself carries the selected vendor route, and a route's `isCloudCapable` capability is exposed as context data so `AiRoutePolicyDecider` can check it against the policy before the route is even selected. The move coach is currently classified `LOCAL_ONLY` — it never uses the cloud.

Key routing decisions:
- **App backgrounded**: Fallback (background inference is blocked on mobile).
- **Thermal state CRITICAL**: Fallback.
- **LOCAL_ONLY + model available**: OnDevice.
- **LOCAL_ONLY + model unavailable**: Fallback.

Future request classes can opt into cloud routing by passing `allowCloud = true` and providing a non-zero cost budget.
