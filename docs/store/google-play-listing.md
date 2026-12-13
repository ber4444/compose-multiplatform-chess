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

## Lichess play and cloud saves (#170)

PR #170 adds two optional features, each behind a build switch that is off by default:
**Lichess play** (`CHESS_ENABLE_MULTIPLAYER`) and **cloud saves** with an email and password
account (`CHESS_ENABLE_SOLO_HISTORY_SYNC`, `CHESS_ENABLE_SOLO_RESUME_SYNC`). The privacy policy
describes both in its sections 04 and 05 already, with the words "where your version of the app
offers it". Nothing below goes into the console until a **production** build has a switch on.
Then make these changes, in this order, because Play checks the Data safety form and the
account-deletion link before it accepts a release that lets people create accounts.

### 1. Data safety

Overview questions change to:

| Question | Answer |
| --- | --- |
| Does your app collect or share any of the required user data types? | **Yes** |
| Is all of the user data collected by your app encrypted in transit? | **Yes** (HTTPS to Fly.io, Firebase, Lichess and ML Kit) |
| Do you provide a way for users to request that their data is deleted? | **Yes** — *Delete cloud account* in the app deletes the saved games, the game in progress and the Firebase account |
| Which of the following methods of account creation does your app support? | **Username and password** (the email address is the user name). Lichess sign-in is OAuth to the user's own Lichess account, not an account in this app |
| Delete account URL | `https://ber4444.github.io/compose-multiplatform-chess/#cloud` — see the note below |

Add these data types. Each is **collected**, **not shared** (Google runs Firebase and Firestore
as our processor), **not processed ephemerally**, and **optional**:

| Data type | What it is | Purposes |
| --- | --- | --- |
| Personal info → **Email address** | The cloud account's sign-in, held by Firebase Authentication | App functionality, Account management |
| Personal info → **User IDs** | The Firebase account ID the saves are stored under | App functionality, Account management |
| App activity → **Other user-generated content** | Saved games (PGN, result, player names, the engine's assessment of each move) and the game in progress, in Firestore | App functionality |

The existing Messages, Device or other IDs and App info and performance rows stay as they are.

**Lichess is not declared** — *judgment call.* The app talks to Lichess directly from the
device, at the user's request, with their own Lichess account; nothing reaches us and Lichess is
not an SDK or a service provider of ours. Play exempts data "transferred to a third party based on
a specific user-initiated action, where the user reasonably expects the data to be shared". If
review disagrees, add **User IDs** (the Lichess username) and **Other user-generated content** (the
moves) as *shared*, for App functionality.

**The delete account URL must work without the app.** Play wants a web page where someone who has
uninstalled the app can delete the account or ask for it to be deleted. The policy's section 05
points to *Delete cloud account*, and adds that the web version offers it too — that sentence is
only true if the web build (`web-release.yml`) is built with the cloud-save switches on. If it is
not, Play needs another way to ask, and the policy's only contact today is the public GitHub
issue tracker, where nobody should post their email. Either turn cloud saves on for the web build,
or add a private contact address to the policy's sections 05 and 14 before submitting.

### 2. Content rating

Start a new questionnaire (the same visit can also fix "In-Game Purchases", see above). Lichess
play lets people play strangers, but the only thing exchanged is chess moves, and the app shows
nothing but the opponent's username: answer **No** to users interacting or exchanging content
through text, voice, images or audio, and **No** to sharing location. The rating should stay 3+.
*Judgment call:* if you would rather disclose online play, answer Yes to user interaction; the
listing then shows "Users Interact".

### 3. App access

**Policy and programs → App content → App access**: choose *All or some functionality is
restricted*, and give review a test cloud account (email and password, with the email already
verified) and a test Lichess account, with the steps to reach each sign-in screen: **Play Online** on the game screen for Lichess, and **Settings → Solo cloud saves** for the cloud account. Without them
review cannot see either feature.

### 4. Description

Paste this in place of the full description below once the build has **both** features on
(3,372 characters). If only one is on, leave out the other's section and its privacy bullet. The
short description does not change.

```
Play chess on a real 3D board — and find out why each of your moves worked, or didn't.

AI Chess Coach 3D pairs an opponent that plays like a person with coaching that explains your own play, move by move. Free and open source: no ads, no purchases, and no account needed to play.

THE GAME
• Play as White or Black against Maia-3, a neural network that plays like a human at the level you pick, or against Stockfish, the strongest open-source chess engine
• Four difficulty levels, from a gentle Easy to full-strength Max
• Every rule handled properly, including en passant, threefold repetition and the fifty-move rule
• A hint whenever you want one
• Games save themselves: close the app mid-game and pick up where you left off
• Full game history, with PGN export you can share or open in any chess program
• A real-time 3D board you can orbit, zoom and play on, or a clean 2D board

PLAY ONLINE
• Sign in with your Lichess account and play casual games against other people on the 3D board
• Keep an offline copy of your Lichess games in your history
• While signed in, see which moves Lichess players near your rating choose
• Fair play: the coach, hints, chat and the opening explorer are off during a Lichess game

CLOUD SAVES
• Optional account with an email and password keeps your history and the game in progress in the cloud, so you can pick them up on another device
• Delete the account and everything in it from inside the app

THE COACH
After each of your moves, the coach tells you what the engine saw: whether the move was best, good, an inaccuracy or a blunder, how much it cost you, the tactics involved, and which move would have been stronger.

MORE COACHING
• Your habits — the History screen picks out the mistakes you keep making from game to game
• What people play — see which moves players at your level choose in each position
• Opening explainer — when a game ends, the opening you played, explained from an opening reference
• Position chat — ask questions about the position on the board
• Rules Q&A — ask a chess-rules question and get an answer cited to the rule it came from. On phones that support Gemini Nano, Google's on-device model phrases the answer

Everything above is free. One switch in Settings turns off the coach, the opening explainer, chat and the rules model.

PRIVACY
• No ads, and no analytics or crash-reporting SDKs
• Your games, history and settings stay on your device unless you turn on cloud saves
• The app never shows a permission prompt
• The opening explainer and position chat send the chess position and your typed question to our service, which composes the answer with Google's Gemini API. Nothing that identifies you is attached
• Lichess play goes straight to Lichess, and the app never sees your Lichess password. Cloud accounts are run by Google Firebase
• Rules Q&A on Android uses Google's ML Kit library, which reports diagnostics about its own operation to Google
• Switch off AI features in Settings and the app sends nothing to our service, and Rules Q&A stops using ML Kit
Full policy: https://ber4444.github.io/compose-multiplatform-chess/

OPEN SOURCE
The complete source code is public at https://github.com/ber4444/compose-multiplatform-chess.

Questions and bugs: https://github.com/ber4444/compose-multiplatform-chess/issues
```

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
After each of your moves, the coach tells you what the engine saw: whether the move was best, good, an inaccuracy or a blunder, how much it cost you, the tactics involved, and which move would have been stronger. It is computed from the engine's own analysis of the position in front of you, so it is about your game and nothing else.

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
• The app never shows a permission prompt. It uses the internet only for the opening explainer and position chat; the other permissions in the installed app come from Android's on-device AI service and the 3D board library
• The opening explainer and position chat send the chess position and your typed question to our service, which composes the answer with Google's Gemini API. Nothing that identifies you is attached
• Rules Q&A on Android uses Google's ML Kit library, which reports diagnostics about its own operation to Google
• Switch off AI features in Settings and the app sends nothing to our service, and Rules Q&A stops using ML Kit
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

**Device or other IDs** (ML Kit, Rules Q&A on Android)

| Field | Answer |
| --- | --- |
| Collected? | Yes |
| Shared? | No — Google states ML Kit does not transfer it to third parties |
| Processed ephemerally? | No |
| Required or optional? | Optional — only when Rules Q&A is used with AI features on |
| Purposes | Analytics (Google's wording: "diagnostics and usage analytics") |

**App info and performance → Diagnostics** and **Other app performance data** (ML Kit)

| Field | Answer |
| --- | --- |
| Collected? | Yes |
| Shared? | No |
| Processed ephemerally? | No |
| Required or optional? | Optional |
| Purposes | Analytics |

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
  With #170's cloud saves switched on they can be uploaded; see
  [Lichess play and cloud saves](#lichess-play-and-cloud-saves-170) for the rows that adds.
- **Maia-3** — bundled in the APK and run on the device; it downloads and sends nothing. The
  LiteRT runtime it uses adds no telemetry: the only Google telemetry transport in the APK
  (`com.google.android.datatransport`) comes from ML Kit.
- **Locale** — both clients send `locale = null`, and the policy no longer mentions it.

## Submitting

Edit the default store listing and the Data safety form, then publish them from
**Publishing overview** (managed publishing holds changes there). A description change alone does
not need a new release; the Data safety change takes effect on the listing when approved.

The description mentions Settings → *Use AI features* (#203, 29 November). The weekly workflow
(`.github/workflows/android-play-internal.yml`, Mondays 06:23 UTC) uploads to the **Internal
testing** track only, so the switch reaches the public listing when a build that has it is
promoted to production. Publish the description after that, not before.

## Permissions and foreground service

The merged release manifest (`./gradlew :androidApp:processReleaseMainManifest`, then
`androidApp/build/outputs/logs/manifest-merger-release-report.txt`) on 2026-11-29:

| Permission | From |
| --- | --- |
| `INTERNET` | The app itself (opening explainer, position chat); SceneView and ML Kit's transport also declare it |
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
