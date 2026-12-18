# Google Play listing — source of truth

Paste-ready text for the Play Console (`io.github.ber4444.chess`). Keep this file in step with the
console and with the privacy policy ([`privacy-policy.html`](privacy-policy.html)); the description is what a store
visitor reads, and the Data safety answers are what Google holds the app to.

First drafted 2026-11-13 against `main` at `7d3d2b19`; reviewed again 2026-11-29 against `30ed4521`
plus the Settings → *Use AI features* switch. What changed since the 13 November text, and why:

- **Game Summary is gone from the description.** Its button was removed from the game-over dialog
  on 2026-11-06 (#168), a week before the first draft; the listing advertised a feature the app no
  longer has.
- **Maia-3 is named, as the opponent it now is by default** (#181), and the History screen's two
  additions — cross-game habits (#136) and "what players at this level play" (#181) — are listed.
- **The AI features switch is described**, in MORE COACHING and in PRIVACY: one switch turns off
  the coach, the opening explainer, chat and the rules model, and with it off the app sends nothing
  to our service and Rules Q&A stops using ML Kit.
- **The opening explainer says when it runs** — at the end of a game, on its own, not on request.
- **The permission sentence is the 13 November one.** LiteRT 2.4.1, Maia's runtime, briefly added a
  dataSync foreground service and four more permissions; #200 removed them, so that sentence is
  true again. See [Permissions and foreground service](#permissions-and-foreground-service).

## Live listing check, 2026-12-13

Compared against `main` at `63435b84` and the public Play page (listing "Updated on Dec 8, 2026"):

- **The description on Play is still the 13 November text.** It names Stockfish as the only
  opponent, advertises **Game summary** (removed in #168), and has no *Use AI features* sentence.
  The short description is the 13 November one too. Paste both from below once the production
  release has the *Use AI features* switch (see [Submitting](#submitting)).
- **The content rating shows "In-Game Purchases".** The app has no purchases, no billing library
  and nothing to unlock. Under **Policy and programs → App content → Content rating**, start a new
  questionnaire, answer **No** to the question about users purchasing digital goods, and submit.
  The rating stays 3+; only the "In-Game Purchases" notice goes away.
- **The two screenshots are portrait, from an older build** (top bar Chat / Rules / Settings /
  History, bottom bar Reset / Hint / Explain). Phones now open the game in landscape
  (`userLandscape` in the manifest), with the buttons in side rails. Replace them with landscape
  phone screenshots of the current build; a few more (the coach panel, History, Chat, Rules,
  Settings) would show the features the description lists.
- **The Data safety section matches** the answers below: Messages, App info and performance,
  Device or other IDs, nothing shared, encrypted in transit. Nothing since 29 November changes an
  answer: #243 removed only an unused Firebase BOM, which pulled in no Firebase library.

## Short description (80 chars max)

79 characters:

```
Play 3D chess against Stockfish or a human-like AI. Learn why each move worked.
```

The 13 November text, *Play 3D chess against Stockfish and learn why every move you make worked.*,
is still true (Stockfish is one Settings tap away), so keep it if you would rather not touch the
short description; it just undersells the default opponent.

## Full description (4,000 chars max)

```
Play chess on a real 3D board — and find out why each of your moves worked, or didn't.

AI Chess Coach 3D pairs an opponent that plays like a person with coaching that explains your own play, move by move. Free and open source: no account, no ads, no purchases.

THE GAME
• Play as White or Black against Maia-3, a neural network that plays like a human at the level you pick, or against Stockfish, the strongest open-source chess engine
• Four difficulty levels, from a gentle Easy to full-strength Max
• Every rule handled properly: castling, en passant, promotion, threefold repetition, the fifty-move rule and insufficient material — and an engine that offers you a draw when the position has genuinely run dry
• A hint whenever you want one
• Games save themselves: close the app mid-game and pick up exactly where you left off
• Full game history, with PGN export you can share or open in any chess program

TWO BOARDS
• A real-time 3D board you can orbit, zoom and play on directly
• A clean 2D board when you would rather just see the position
• Switch between them any time in Settings

THE COACH
After each of your moves, the coach tells you what the engine saw: whether the move was best, good, an inaccuracy or a blunder, how much it cost you, the tactics involved, and which move would have been stronger. It is computed from the engine's own analysis of the position in front of you, so it is about your game and nothing else. On phones with Gemini Nano, Google's on-device model rewords it, and the app checks the wording against the engine's analysis before showing it.

MORE COACHING
• Your habits — the History screen picks out the mistakes you keep making from game to game, such as leaving a piece hanging
• What people play — step through a saved game and see which moves players at your level choose in each position
• Opening explainer — when a game ends, the opening you actually played, identified from your moves and explained from an opening reference
• Position chat — ask questions about the position on the board and get answers grounded in that same reference
• Rules Q&A — ask a chess-rules question in plain language and get an answer cited to the rule it came from. On phones that support Gemini Nano, Google's on-device model phrases the answer; everywhere else the app answers straight from its bundled rulebook

Everything above is free. There is nothing to unlock. Would rather play without AI? One switch in Settings turns off the coach, the opening explainer, chat and the rules model.

PRIVACY
• No account, no sign-in, no ads, and no analytics or crash-reporting SDKs
• Your games, history and settings stay on your device — uninstalling removes them
• The app never shows a permission prompt. It uses the internet only for the opening explainer, position chat and the move coach's performance reports; the other permissions in the installed app come from Android's on-device AI service and the 3D board library
• The opening explainer and position chat send the chess position and your typed question to our service, which composes the answer with Google's Gemini API. Nothing that identifies you is attached
• The move coach and Rules Q&A run Gemini Nano through Google's ML Kit library, which reports diagnostics about its own operation to Google; Android may download the model first
• When the coach uses Gemini Nano, the app sends our service an anonymous performance report per move: timings and whether the model's text was used, never your game or the text
• Switch off AI features in Settings and the app sends nothing to our service and stops using ML Kit
Full policy: https://ber4444.github.io/compose-multiplatform-chess/

OPEN SOURCE
The complete source code is public at https://github.com/ber4444/compose-multiplatform-chess, so you can read exactly what the app does.

Questions, bugs and feature requests: https://github.com/ber4444/compose-multiplatform-chess/issues
```

## Data safety (App content → Data safety)

At drafting time (2026-11-13), the form said "no data collected or shared". A direct public
Data safety lookup during the Android skill audit now shows Messages, Device or other IDs,
Diagnostics and Other app performance data declared, with no third-party sharing. The old
discrepancy is resolved; cached search copies of the main listing may still show the old form.
Google's [ML Kit data disclosure](https://developers.google.com/ml-kit/android-data-disclosure)
makes the app developer responsible for declaring what the library collects. Keep the answers
below aligned with the console; the two judgment calls are marked. The AI features switch does not
change any answer: it makes every row below *more* clearly optional, which is already what the
form says.

**Gemini Nano in the move coach (2026-12) changes two things here; update the console with the
release that carries it.** ML Kit now also runs for the move coach, so *Device or other IDs* is no
longer only Rules Q&A. And the app now sends our service its own anonymous performance reports, the
same ones the iOS app sends (#256), so *Diagnostics* is collected by us as well as by ML Kit. Both
data types were already declared; their notes below changed, and no new type is added.

### Overview questions

| Question | Answer |
| --- | --- |
| Does your app collect or share any of the required user data types? | **Yes** |
| Is all of the user data collected by your app encrypted in transit? | **Yes** (HTTPS to Fly.io; ML Kit uses HTTPS) |
| Do you provide a way for users to request that their data is deleted? | **No** — *judgment call.* Nothing the app sends is retained by us, so there is nothing we could delete; ML Kit's identifiers are held by Google. If the form offers the "data is not retained / ephemeral" reason, pick it. |

### Data types to declare

**Messages → Other in-app messages** (the Position Chat text box)

| Field | Answer |
| --- | --- |
| Collected? | Yes |
| Shared? | No — Gemini processes it on our behalf as a service provider, which Play exempts from "sharing" |
| Processed ephemerally? | **No** — *judgment call.* Our server holds it in memory only, but Google logs Gemini prompts for abuse detection for a limited period, which fails Play's "no longer than needed to service the request" test. Our own logs can also keep up to 400 characters of a *rejected* model answer, which may echo the question |
| Required or optional? | Optional — only sent when the user types in Chat, and never with AI features off |
| Purposes | App functionality |

**Device or other IDs** (ML Kit: the move coach and Rules Q&A on Android)

| Field | Answer |
| --- | --- |
| Collected? | Yes |
| Shared? | No — Google states ML Kit does not transfer it to third parties |
| Processed ephemerally? | No |
| Required or optional? | Optional — only with AI features on: at launch and per move for the move coach, and when Rules Q&A is used |
| Purposes | Analytics (Google's wording: "diagnostics and usage analytics") |

**App info and performance → Diagnostics** and **Other app performance data** (ML Kit, and the
move coach's performance reports to our service)

| Field | Answer |
| --- | --- |
| Collected? | Yes |
| Shared? | No |
| Processed ephemerally? | No — our reports stay in the service's logs for 7 days |
| Required or optional? | Optional — only with AI features on |
| Purposes | Analytics |

Our report carries timings, the coach's steps, the answer's length and whether it was shown, the
app and Android versions, the phone's make and model, and `google-play` as the distribution. It has
no identifier, game, move or text, and the server refuses any field outside a narrow charset
(`MoveCoachTelemetryRules`). The IP address is used only by the rate limiter and is not stored with
it. Only the Play Store release reports. A debug build reports only when a developer starts it
with a flag, and benchmark or sideloaded builds never do.

Google's disclosure lists, for ML Kit GenAI: device make/model/OS, package name and version,
per-installation and "user, device or other" identifiers, latency, API configuration, input and
output *sizes*, feature version, event types, error codes, configured languages. The three rows
above are the Play data types those map onto. Device model and OS version are not Play data
types on their own.

### Not declared, and why

- **Chess position and moves** (FEN, SAN) — not a Play data type; they are not personal data. This
  includes the Opening Explainer's request, which goes out on its own when a game ends.
- **IP address** — used only for an in-memory, per-address rate limit over a 60-second window;
  Play does not require declaring IP handled that way.
- **Games, history, settings** — never leave the device. Android Auto Backup copies them to the
  user's own Google account; that is the OS, not the app, and is not a collection event.
- **Maia-3** — bundled in the APK and run on the device; it downloads and sends nothing. The
  LiteRT runtime it uses adds no telemetry: the only Google telemetry transport in the APK
  (`com.google.android.datatransport`) comes from ML Kit.
- **Locale** — both clients send `locale = null`, and the policy no longer mentions it.

## Submitting

Edit the default store listing and the Data safety form. Managed publishing is off (checked
2026-12-18), so a change goes to review when saved and is published when approved; keep it off, or
the weekly production release would wait in **Publishing overview** too. A description change alone
does not need a new release; the Data safety change takes effect on the listing when approved.

The description mentions Settings → *Use AI features* (#203, 29 November), which is in every
production build since. Since 2026-12-18 the weekly workflow
(`.github/workflows/android-play-internal.yml`, called by `app-release.yml` on Mondays at 06:23
UTC) releases straight to **Production**, so a description that names a new feature can be
published as soon as that week's release is live.

## Permissions and foreground service

The merged release manifest (`./gradlew :androidApp:processReleaseMainManifest`, then
`androidApp/build/outputs/logs/manifest-merger-release-report.txt`) on 2026-11-29:

| Permission | From |
| --- | --- |
| `INTERNET` | The app itself (opening explainer, position chat, move coach performance reports); SceneView and ML Kit's transport also declare it |
| `ACCESS_NETWORK_STATE` | ML Kit's diagnostics transport (`com.google.android.datatransport`) |
| `VIBRATE` | SceneView, the 3D board library |
| `com.google.android.apps.aicore.service.BIND_SERVICE` | ML Kit GenAI, to reach Android's AICore service |
| `io.github.ber4444.chess.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | androidx.core: a signature permission the app defines for its own receivers, not one it asks for |

There is **no foreground service**, so **App content → Foreground service permissions** has
nothing to declare. If Play asks for that form, look for a `foregroundServiceType` in the merged
manifest before answering it.

That holds because of two fences added after LiteRT 2.4.1, Maia-3's runtime, brought a dataSync
foreground service and four permissions into the APK:

- `app/build.gradle.kts` excludes `com.google.android.play:ai-delivery` from LiteRT. Only
  `litert-api`'s `AiPackModelProvider` uses it, to download models as Play AI packs, and Maia's
  model is bundled. It pulled in Play Asset Delivery, whose `ExtractionForegroundService` is
  `foregroundServiceType="dataSync"`, and WorkManager, which added `WAKE_LOCK` and
  `RECEIVE_BOOT_COMPLETED`.
- `litert-api`'s own manifest declares `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_DATA_SYNC`, so
  `androidApp/src/main/AndroidManifest.xml` removes both with `tools:node="remove"`.

A LiteRT upgrade can undo either one, so `androidApp/build.gradle.kts` registers
`verify<Variant>MergedManifest`, which `assemble`, `bundle` and `check` depend on. It fails the
build if any of those four permissions, or any service with a `foregroundServiceType`, comes back.
