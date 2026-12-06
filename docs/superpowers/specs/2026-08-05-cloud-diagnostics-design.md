# Cloud Diagnostics Design

> **Status: historical — this is the design as written on 2026-08-05, kept for the reasoning behind
> the `finishReason` taxonomy and the "diagnostics must never replace a successful answer" rule.**
> The feature shipped, and `CloudDiagnostics` still carries exactly the fields below, but three
> things diverged. **The corpus state is no longer read from a database:** retrieval is in-process
> BM25 over `corpus-index.bin`, so `CorpusDiagnostics` is populated without `DATABASE_URL`, and
> `:server:verifyCorpus` now checks only the legacy seeded Postgres corpus. **`rawProviderOutput` is
> opt-in**, behind `COACH_DIAGNOSTICS_RAW=1` and capped, rather than included on every attempted LLM
> call. And **the taxonomy grew**: the opening route splits `provider_empty` from `provider_error`
> (a failed attempt also leaves no candidate, so the order of those branches is load-bearing), chat
> uses `provider_failed` / `validation_rejected`, and `SpendLedger` added its own
> `budget_exhausted`, deliberately distinct from the per-request `budget_rejected`. See CLAUDE.md's
> *Chat Diagnostics* and *three spend rails* notes for the shipped behaviour.

## Goal

Make a deployed cloud sample independently auditable: each Opening Explainer response and Position Chat turn records the build, corpus, retrieval, composition outcome, timing, usage, and raw provider output that produced it. Reuse that evidence in the sample collector and eval harness without changing the player-facing UI.

## Scope

This design adds deploy evidence and observability only. It does not add insight cards, a query-shape classifier, replay-derived chess features, or a retrieval redesign.

## Public diagnostics contract

`OpeningExplainResponse` gains an optional `diagnostics` property. Position Chat emits one final `diagnostics` SSE event after its existing terminal `done` or `fallback` event. Both use the same serializable `CloudDiagnostics` model.

The model contains:

- `releaseVersion`: an environment-provided build identifier, defaulting to `"unknown"` when absent.
- `corpus`: the database seed version, row count, final source ID, and readiness state captured for the request.
- `retrievedPassageIds`: passage IDs in the order supplied to the composer.
- `composerId`: the actual producer (`llm-v1`, `template-v1`, `llm-chat-v1`, or `template-chat-v1`).
- `finishReason`: a stable terminal category: `completed`, `budget_rejected`, `provider_error`, or `validator_rejected`.
- `latencyMs`, plus provider usage fields when the provider supplies them.
- `rawProviderOutput`: the complete provider response when the LLM path was attempted; absent for deterministic composition and budget rejections.

All fields are optional or use safe defaults so older clients continue to deserialize the responses. The app does not display or persist diagnostics; its streaming parser ignores the new `diagnostics` event.

## Request lifecycle

The server reads the current seed state once alongside retrieval. Opening composition returns its text and a diagnostic outcome. Chat continues to stream visible tokens exactly as today, then emits its terminal event and a diagnostics event. A provider failure or validation rejection emits the deterministic fallback as before, but its diagnostic finish reason distinguishes the cause.

The server writes provider raw output to a structured diagnostic log for successful and rejected LLM attempts. The normal response/SSE diagnostics carries the same raw output only for authorized callers of the existing public API; this is intentional for this chat service and preserves a self-contained sample artifact.

## Deployment verification

`GET /health` becomes a JSON health report with `status`, `releaseVersion`, and the latest known corpus state. It remains a lightweight availability endpoint: unavailable database state is reported rather than causing the health route to fail.

A `:server:verifyCorpus` JavaExec task computes the manifest from the local/current-image corpus and compares it with `corpus_seed_state` in `DATABASE_URL`. It fails unless the seed version, row count, and final source ID all match. It does not load the embedding model or modify the database.

## Collector and eval use

`tools/collect_cloud_samples.sh` writes full, raw per-request artifacts containing request, visible sanitized answer, complete API/SSE wire records, and parsed diagnostics. It continues to print a readable transcript for the human usefulness review.

The deterministic eval harness consumes diagnostics through test fixtures. It adds assertions that a golden opening resolves to expected retrieval IDs/ECO, has a terminal `completed` outcome for template composition, and reports a compatible corpus state. Provider-dependent raw-output assertions remain optional and never turn an unavailable provider into a passing result.

## Error handling and compatibility

- Database seed state missing or unreadable yields a `corpus.ready = false` diagnostic; the request's existing retrieval behavior continues unchanged.
- Diagnostics serialization must never replace a successful user answer. If an optional metadata lookup fails, it records a safe `unavailable` value.
- No raw provider output is added to the app’s history, message state, or UI.
- OpenAPI and contract tests change with the health response and added optional opening field. SSE tests assert the final diagnostics event follows the existing terminal event.

## Test strategy

Test first at these seams:

1. health reports the configured release version and corpus state without a database failure;
2. a corpus verifier passes on an exact manifest and fails on each mismatched field;
3. opening diagnostics record retrieved IDs, composer, terminal reason, and raw LLM output;
4. chat diagnostics follow `done`/`fallback`, distinguish provider versus validation fallbacks, and do not alter visible assembled text;
5. the collector stores raw wire data and parsed metadata; and
6. offline eval fixtures reject a wrong diagnostic retrieval/terminal outcome.

## Constraints

- Keep the deterministic grounding gate and its mutation tests intact.
- Preserve the existing player-visible response text, fallback behavior, and SSE token flow.
- Do not add secrets to source control or require a live provider for the automated suite.
- Do not touch platform glue or client-runtime seams.
