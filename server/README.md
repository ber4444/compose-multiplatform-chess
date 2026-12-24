# Coach server

`:server` is the Ktor service behind the app's two cloud AI features, the Opening Explainer and
Position Chat ([ai-features.md](../docs/ai-features.md)). It runs on Fly.io as
`compose-chess-opening-coach`:

**https://compose-chess-opening-coach.fly.dev**

The app sends it public chess data only: a FEN, at most 20 SAN plies, an ECO code, and for chat a
bounded conversation history. Nothing identifies a user.

## Endpoints

| Endpoint | What it does |
|---|---|
| `GET /health` | Returns `ok` with the release version and the baked corpus's `ready` flag and `rowCount` |
| `POST /v1/openings/explain` | Identifies the opening from the moves and composes a 2–3 sentence explanation |
| `POST /v1/positions/chat/stream` | Answers a chat turn as server-sent events |
| `POST /v1/telemetry/move-coach` | Takes one anonymous performance report from the iOS or Android move coach |
| `GET /v1/telemetry/move-coach` | Totals and latency percentiles over those reports since the process started |

[`openapi.yaml`](openapi.yaml) is the hand-written contract for every endpoint, and a
swagger-request-validator test in `:server:test` (`OpenApiContractTest`) checks real responses
against it. For the chat stream it posts a turn to the in-process server and checks every `data:`
payload against the `ChatStreamEvent` schema, for a template, an LLM, a fallback and an error
stream. The spec is written by hand because a spec generated from the routing tree can't catch the
server drifting from it.

### Chat stream

The request is a `PositionChatRequest`: the FEN, at most 20 SAN plies, at most 12 turns of history
and a message of at most 500 characters. The response is a stream of `data: <json>` records, each a
`ChatStreamEvent`:

| `type` | Meaning |
|---|---|
| `token` | Append `text` to the reply in progress |
| `done` | The turn is complete and validated. `composerId` names the producer (`llm-chat-v1` or `template-chat-v1`) |
| `fallback` | Validation failed: replace the streamed tokens with the deterministic `text` |
| `diagnostics` | Sent once, right before the terminal event, with the same `CloudDiagnostics` the explain endpoint returns |
| `error` | The stream failed before producing any validated text |

`StreamingChatComposer` runs `LlmChatComposer` (the provider), then `PositionChatValidator`, then
writes the SSE. The provider is called with `stream: true`, and the parser accepts both streamed
`choices[].delta.content` lines and one-shot `choices[].message.content` completions. The validator
applies the explainer's grounding rules to the accumulated text when the stream ends, and a veto
sends a `fallback` event. `TemplateChatComposer` is the zero-cost deterministic fallback.

With `gemini-3.8-flash` at `low` reasoning (deployed 2026-11-28), the first visible text arrives
after 1.8–2.7 s (n=8). The provider reasons first and then emits the whole answer in 2–4 token
events within a few milliseconds, so it reads as a fast whole answer rather than a typed one.

The route writes SSE by hand over `respondBytesWriter`, because Ktor 3.5's `sse { }` builder is
GET-only and chat has to POST a body. A hand-rolled `: keep-alive` comment line goes out while the
composer is still thinking, and `responseWriteTimeoutSeconds = 60` on the Netty connector stays above
both the heartbeat interval and a thinking model's time to first token.

## Monitoring the on-device move coach

Since December 2026 the iOS app's move coach asks Apple's on-device model to reword its line, in App
Store and TestFlight builds alike, and the Android app's asks Gemini Nano, in the Play Store build.
Each request sends one report here. A report holds the
request's **shape**, not its content: the outcome (`shown`, `fallback`, `failed`, `cancelled`), the
fallback reason and validator rule as fixed slugs, the steps in order, timings, token count and
answer length, plus app version, OS version and phone model. There is no identifier, position,
move or text, and the caller's IP is used only by the rate limiter (60 a minute, separate from
chat's). `MoveCoachTelemetryRules` refuses any field outside its length and character set, so a
forged report cannot write free text into the log. Each launch also sends one `launch` report
saying whether the phone had a usable model, which is how you find out that a first user arrived at
all.

Two places to look:

```bash
curl -s https://compose-chess-opening-coach.fly.dev/v1/telemetry/move-coach | jq
curl -s 'https://compose-chess-opening-coach.fly.dev/v1/telemetry/move-coach?platform=android' | jq
fly logs -a compose-chess-opening-coach | grep move-coach-telemetry
```

**Read one platform at a time** (`?platform=ios` or `?platform=android`). The two run different
models on different hardware, and pooled latencies describe neither; the unfiltered summary's
`platforms` says how many reports each sent.

The summary is in memory: Fly suspends the machine between requests, which keeps it, but a deploy
or a stop resets it (`since` says when it started). Each report is also one
`move-coach-telemetry {json}` log line, which Fly's log search keeps for 7 days. Read
`shownWaitMs` for the wait a player sees when the model's text is used (each launch's cold first
request is in `shownWaitMsFirstOfLaunch`), `moveOutcomes` and `rejectedRules` for how often the
validator vetoes the model and why, and `launches` for how many phones had a usable model (Apple Intelligence, or Gemini Nano's FULL
model).

## How an answer is made

- **Retrieval.** An exact longest-SAN-prefix match identifies the opening. A pre-tokenized BM25
  index ranks further references: book passages first, up to two slots kept for relevant concept
  passages, then ECO-scoped and global matches. Once moves are on the board, every book passage
  returned is a line the game played. At most four passages come back, and a query word with no
  match doesn't pull in an unrelated reference. There is no database, embedding model or remote
  embedding API at request time.
- **Composition.** `TemplateComposer` (the default: deterministic, no model cost) stitches the
  passages into grounded sentences. `LlmComposer` calls an OpenAI-compatible provider only when
  `COACH_LLM_API_KEY` is set. It validates the output with the on-device coach's grounding rules
  (forbidden phrases, length, a citation and shared words with the passage) and falls back to the
  template when validation fails. Unvalidated prose is never returned.
- **Corpus.** [`corpus/`](corpus/) holds five CC0 ECO TSVs from `lichess-org/chess-openings` and
  [curated concept notes](corpus/concepts.md). `./gradlew :server:buildCorpusIndex` packages them
  into a version-2 `corpus-index.bin` (3,807 rows, about 1.6 MiB), which the Docker build runs
  without downloading a model. The server refuses to boot if the file is missing, truncated or in
  the old format, so rebuild the image whenever the code or the corpus changes.
- **Checks.** `InMemoryRetrievalGroundingTest` covers the eight known opening probes without
  Docker, and `LexicalRetrievalTest` covers concept questions with and without move history. The
  `book-retrieval` route in `:evals:run` checks the production repository against 100 golden
  openings. The old Postgres/pgvector implementation remains for reference and seeding only; its
  Docker-backed tests still check exact book precedence against production.
- **Comparison tools.** `:server:compareRetrieval` runs the former MiniLM ranking and BM25 on the same
  corpus and probes. It needs `COACH_EMBEDDING_MODEL` and `COACH_EMBEDDING_VOCAB` pointing at the
  pinned model (revision `5641a7880f40ebf4035d05e60c5f9b7a9c272c84`). ONNX lives only in the optional
  `retrievalTools` source set, and `:server:verifyModelFreeRuntime`, which `installDist` and CI both
  run, rejects it on the deployed classpath. See
  [2026-11-28-minilm-bm25.md](../docs/benchmarks/server-retrieval/2026-11-28-minilm-bm25.md).

## Configuration

Everything is read from environment variables, and no secret is committed. Both routes share every
variable, and one `SpendLedger` covers them both, because one provider bill does.

| Variable | Default | Purpose |
|---|---|---|
| `COACH_CORPUS_INDEX` | `corpus-index.bin` | The baked corpus and opening keys |
| `PORT` | 8080 | HTTP port |
| `COACH_LLM_API_KEY` | unset | Turns on the provider composers, together with the two prices below |
| `COACH_LLM_API_URL` | `https://api.openai.com/v1/chat/completions` | OpenAI-compatible chat completions endpoint. Set it with the model: both must come from the same provider |
| `COACH_LLM_MODEL` | `gpt-4.1-mini` | Model name |
| `COACH_LLM_REASONING_EFFORT` | unset | Optional reasoning effort, such as `low` for Gemini 3.8 Flash; omitted when unset |
| `COACH_LLM_INPUT_USD_PER_MILLION`, `COACH_LLM_OUTPUT_USD_PER_MILLION` | unset | Token prices, needed to enforce the per-call ceiling |
| `COACH_LLM_MAX_USD_CENTS` | 1.5 | Per-call ceiling on expected cost, checked before the request. Over it, the template answers |
| `COACH_LLM_MAX_USD_CENTS_PER_DAY` | 250 | Ceiling on the sum of both routes over a rolling 24 h. Past it, every request gets the template with `finishReason = budget_exhausted`. `0` turns the provider off |
| `COACH_LLM_MAX_OUTPUT_TOKENS` | 2048 | The explainer's output-token budget |
| `COACH_LLM_CHAT_MAX_OUTPUT_TOKENS` | 2048 | Chat's output-token budget, large enough for a thinking model to reason before it answers. Raising it without raising `COACH_LLM_MAX_USD_CENTS` pushes every turn onto the template |
| `COACH_LLM_TIMEOUT_MS` | 20000 | Provider call timeout, so a slower model can be evaluated without a rebuild |
| `COACH_ALLOWED_ORIGINS` | unset | Comma-separated CORS hostnames; the server adds the schemes |
| `COACH_DIAGNOSTICS_RAW` | unset | `1` adds the raw provider output, truncated, to chat diagnostics |
| `COACH_CORPUS_DIR` | `corpus` | Build and tooling only: where the corpus TSVs and concept notes live |

**`COACH_LLM_MAX_USD_CENTS` caps expected cost.** `ProviderCostBudget.admits()` prices a request
before calling out, counting the prompt plus `expectedOutputTokens`, which is 1400. That figure is
measured: gemini-3.6-flash billed p50 1344, p90 2011 and at most 2044 output tokens per call over 100
opening calls, because a thinking model's deliberation is billed as output and runs to about 13 times
the reply. A call costs about `(prompt_chars / 3 × input_price + 1400 × output_price) / 1e6 × 100`
cents: about 0.25¢ at gpt-4.1-mini prices and 1.15¢ at gemini-3.6-flash prices, which the 1.5¢
default admits. The provider is still sent `max_tokens`, and a configuration whose worst case exceeds
`ProviderCostBudget.WORST_CASE_MULTIPLE` times the cap is refused. Recalibrate `expectedOutputTokens`
from the `billed output tokens` figure that `./gradlew :evals:run` writes into the scorecard.

On Fly.io the server reads Fly Proxy's `Fly-Client-IP` header for its in-process rate limiter;
elsewhere it uses the peer address.

## Spend rails

The endpoint is unauthenticated and open. Attestation could cover at most three of the four clients:
Play Integrity on Android, App Attest on iOS, reCAPTCHA or Turnstile on the web. The desktop JVM
build has no attestation primitive and carries the base URL in its jar, and none of them covers
`curl`. So three rails bound the spend instead:

| Rail | Bounds | Set by |
|---|---|---|
| `ProviderCostBudget` | One request | `COACH_LLM_MAX_USD_CENTS` (1.5¢) |
| `FixedWindowRateLimiter` | One caller | 30 requests per minute per client IP |
| `SpendLedger` | The total | `COACH_LLM_MAX_USD_CENTS_PER_DAY` (250¢) |

The first two alone allow about $27 an hour from a single IP, with no cap across IPs; the ledger is
what bounds the bill. It reserves each call's expected cost and settles it against reported usage.
Past the cap, both routes serve their templates and log `opening-provider-skipped ledger` or
`chat-provider-skipped ledger` (the first refusal and every hundredth). The ledger is in-process and
resets on restart, which suits a machine that scales to zero. It is not authentication: it turns an
unbounded bill into a bounded one, and a determined abuser still gets the day's budget.

## App-side wiring

`:app` injects the clients (`KtorOpeningExplainerClient`, `KtorStreamingChatClient`). Gradle's
`generateOpeningExplainerConfig` task bakes the base URL into `OPENING_EXPLAINER_BASE_URL`, taking
the first of:

1. the `CHESS_COACH_BASE_URL` environment variable;
2. `coach.baseUrl` in `local.properties`;
3. `https://compose-chess-opening-coach.fly.dev`.

When the server is unreachable or answers with an error, `DefaultOpeningExplainer` shows a
deterministic fallback as a normal product state, and both features offer Retry. The web build
turns both features off whatever the URL is (see [ai-features.md](../docs/ai-features.md)).

## Deploying

The two-stage [`Dockerfile`](Dockerfile) runs `./gradlew :server:installDist`, bakes the corpus
index, and copies both into an `eclipse-temurin:21-jre-jammy` runtime. [`fly.toml`](fly.toml) sets the
app, region `sjc`, a `shared-cpu-1x` machine with 512 MB, and the `GET /health` check; its
`dockerfile` path is relative to `server/`. Deploys are a manual step. The usual way is
**Actions → Deploy the coach server → Run workflow**
([`server-deploy.yml`](../.github/workflows/server-deploy.yml)): it runs the same `fly deploy`,
checks that `/health` reports the new build with a ready corpus, runs
`tools/verify_opening_retrieval.sh`, and records the deploy in the repository's **Deployments**
list (`server` environment). It needs a repository secret `FLY_SERVER_API_TOKEN` holding a deploy
token for this app; the workflow's header has the command. From a terminal:

```bash
fly launch --no-deploy --config server/fly.toml   # first time only: create the app
fly deploy . --config server/fly.toml             # from the repository root, so the build finds gradlew; not listed under Deployments
curl https://compose-chess-opening-coach.fly.dev/health   # corpus.ready true, rowCount 3807
tools/verify_opening_retrieval.sh                 # eight real openings; expect "wrong ECO retrieved: 0/8"
tools/collect_cloud_samples.sh https://compose-chess-opening-coach.fly.dev   # sample answers for review
```

To turn on the provider composers, set the key, the endpoint, the model, both prices and both
ceilings as Fly secrets (`fly secrets set --app compose-chess-opening-coach …`). Set the daily
ceiling explicitly: it is the one limit an attacker can't widen by changing IP.

## Running costs

The service is stateless and scales to zero (`min_machines_running = 0`,
`auto_stop_machines = "suspend"`), and it bills only for the seconds it is awake. Both clients treat
a slow cold start as a handled fallback. Set `min_machines_running = 1` again when wake latency
starts to matter; that is a latency decision, not a cost one.

In August 2026, at zero users, the service cost about $10.12 a month: two always-on machines, extra
RAM, a 10 GB Postgres volume and snapshots. Three changes brought it to roughly zero:

| Change | Before | After |
|---|---|---|
| Corpus in the image | App and Postgres machines, a 10 GB volume, snapshots | One stateless machine (saved about $3.97 a month) |
| Scale to zero | `min_machines_running = 1` | `0`, suspended between requests |
| Right-sized RAM | 1 GB, no JVM flags | 512 MB with `MaxRAMPercentage=45` (saved about $1.90 a month) |

The database went away because it never did database work: every `INSERT` was on the seed path, and
the corpus is derived from TSVs that are in git. The BM25 build (release v42) measured 167 MiB RSS
over a 100-request run, so a smaller machine is possible, but `MaxRAMPercentage` and the VM size have
to move together, and one run is not a sizing study.

## Commands

```bash
./gradlew :server:test                     # Testcontainers Postgres tests skip without Docker
./gradlew :server:buildCorpusIndex         # bake corpus-index.bin (the Docker build runs this)
./gradlew :server:verifyModelFreeRuntime   # fail if ONNX reached the runtime classpath
./gradlew :server:seed                     # seed the reference Postgres (needs DATABASE_URL and the embedding model)
```
