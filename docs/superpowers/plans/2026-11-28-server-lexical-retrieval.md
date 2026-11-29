# Server lexical retrieval implementation plan

**Goal:** Remove MiniLM and ONNX Runtime from the deployed server while preserving exact opening identification and useful chat references.

**Architecture:** Keep longest SAN-prefix lookup first. Rank remaining passages with a pre-tokenized BM25 index, retaining ECO scoping and deterministic source-id ties. Share one immutable retrieval runtime between both routes. Ship text and structured keys in a versioned corpus file; keep ONNX only in optional retrieval comparison and historical Postgres seed tools.

**Approaches considered:** Book lookup alone cannot retrieve concept passages for chat. Hosted embeddings would trade local memory for another network dependency. Book lookup plus local BM25 removes the model dependency while retaining question-sensitive retrieval; this is the implementation choice under the user's request to make and evaluate that replacement.

## Constraints

- Preserve endpoint wire contracts, exact book precedence, resolved ECO propagation, citations and provider safeguards.
- Do not touch client platform glue. Preserve existing Postgres reference tools and their vector API separately from production retrieval.
- Leave Fly memory sizing unchanged until measured after deployment; deploy only after the authorized follow-up evaluation and validation gates.
- Existing unrelated untracked files remain untouched.

## Tasks

- [x] Add lexical retrieval regression cases: concept questions, no history, wrong ECO hint, deterministic ties, empty query, limits, duplicate prevention and corpus round trips.
- [x] Implement precomputed BM25 statistics and book-first retrieval, then route both services through a text-query seam.
- [x] Version the corpus format without vectors; move ONNX and embedding seed code to an optional source set; simplify Docker stages.
- [x] Compare real MiniLM and BM25 on fixed opening and concept probes, recording source ids and recall at four. Document limitations rather than claiming universal semantic parity.
- [x] Run server tests, corpus checks, AI evals and the required cross-target build checks. Review the diff and update runtime documentation.

## Review focus

- A question about a concept must still find the concept when an opening has already been identified.
- Incorrect ECO hints must never override a longer exact book prefix.
- Blank and unknown words must not produce arbitrary cross-opening citations.
- Corpus format v1 must fail with an actionable rebuild message.
- ONNX must be absent from runtimeClasspath and installDist, even though comparison tools can still use it.

## Verification outcome

- `:server:test`: 149 passed, 11 skipped because Docker is unavailable (Postgres reference suites).
- `:evals:test`: 41 passed. `:evals:run`: zero grounding violations, including 100 production opening lookups.
- `:server:verifyModelFreeRuntime`, `:server:buildCorpusIndex` and `:server:installDist`: passed.
- Required cross-target command from repository guidance: passed (350 tasks, 340 already up to date).
- Installed-distribution smoke: health, 12 opening responses and SSE chat passed without embedding model configuration.
- Optional historical `:server:verifyCorpus` could not run because `DATABASE_URL` is unset; production does not use it.
- Read-only independent review found no actionable blockers. An ECO-only request with no moves and no text now returns no references; shipping clients supply move history.
- Fixed-probe comparison is in `docs/benchmarks/server-retrieval/2026-11-28-minilm-bm25.md`. No deployment or Fly memory resize was performed.

## Authorized follow-up: Gemini evaluation, ML Kit, deployment and PR

- [x] Rebase the task commit onto current origin/main without including the earlier CI branch commit.
- [x] Confirm ML Kit Prompt beta5 and transitive Schema alpha2, already merged in main by #189.
- [x] Add optional reasoning-effort configuration to both provider clients and prove forwarding/omission with HTTP integration tests (red then green).
- [x] Evaluate 100 identical golden cases on Gemini 3.6 (effective current 3.5 alias) and Gemini 3.8 with low reasoning; use the existing credential in memory only and record quality/fallback/usage results.
- [x] Finish full cross-target validation on current main and independent incremental review.
- [ ] Deploy the verified server from a clean committed source archive, then smoke-test production health, openings, chat and runtime dependency/model configuration.
- [ ] Push the dedicated branch and open a PR containing implementation, evaluation, deployment evidence and validation limitations.

The user explicitly authorized evaluation, dependency upgrades, deployment and PR creation in that order. No additional approval is needed for those steps. The latest main already contains the requested ML Kit bumps, so retain and verify them instead of adding redundant pins or downgrading.

Follow-up evidence: Gemini 3.8-low accepted 98/100 provider outputs versus 95/100 for 3.6 default,
with zero versus one independent concept-coverage violations. The candidate's eight real opening
calls and four streaming concept chats all completed on the provider path. A captured-request
regression also found the old client omitted `stream=true` because it was a defaulted serialized
field; the explicit-field fix failed its new assertion before passing the full server/eval suites.
The rebased full cross-target command passed in 5m32s (362 tasks). Deployment image preparation
uses a clean committed archive and excludes unrelated untracked files.
