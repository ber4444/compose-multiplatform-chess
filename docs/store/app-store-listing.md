# App Store Connect — source of truth

Paste-ready text for App Store Connect app 6834273668 (`io.github.ber4444.chess.ios`). First drafted
2026-11-13 against `main` at `7d3d2b19`, when the record had version 1.0 in *Prepare for
Submission* with every field below empty; those fields were filled in by hand that day. The weekly
release workflow (`.github/workflows/ios-testflight.yml` since #210, `codemagic.yaml` before it)
only uploads a build, so a change here has to be pasted into the console by hand.

Checked again 2026-12-13 against `63435b84`: nothing on this page needed new wording. The work
since 29 November (the Three.js web renderer, the removed Cactus route, the chat stream docs, the
move coach validators) changes nothing the iOS or Mac app sends or stores. The App Store page
itself is not live yet; the app is in TestFlight only.

Reviewed again 2026-11-29 against `30ed4521` plus the Settings → *Use AI features* switch. Re-paste
the promotional text, description, keywords, review notes and TestFlight description. What changed
since the 13 November text, and why:

- **Game Summary is gone** — from the description, the App Review notes and the TestFlight text.
  Its button was removed from the game-over dialog on 2026-11-06 (#168), before the first draft, so
  review was being told to look for a button that does not exist.
- **Maia-3 is named, as the default opponent** (#181), with the History screen's habits (#136) and
  "what players at this level play" (#181). Content rights now list Maia-3, which is AGPL-3.0.
- **The AI features switch** is in the description, the review notes and the TestFlight text.
- **The opening explainer says when it runs** — on its own when a game ends.
- **`puzzle` left the keywords.** The app has no puzzles (habits list practice positions as text, with
  no board to solve them on), and guideline 2.3.7 asks keywords to describe the app. `maia` took its
  place.
- **Export compliance is done** — see that paragraph below.

Differences from the [Play listing](google-play-listing.md), all because the iOS build is a
different app: there is no ML Kit, Rules Q&A uses Apple's on-device model where Apple Intelligence
is available, and the hint/coach/engine/Maia are otherwise identical.

## App Information

| Field | Value |
| --- | --- |
| Name (30) | `AI Chess Coach 3D` (unchanged) |
| Subtitle (30) | `Play Stockfish. Learn why.` (unchanged; Stockfish is still one tap away in Settings) |
| Primary category | Games → Board |
| Secondary category | Education |
| Content rights | *Yes, it contains third-party content and I have the rights.* The opening reference is Lichess's CC0 `chess-openings`, the rules corpus is adapted from Wikibooks (CC BY-SA), Stockfish is GPL, and the Maia-3 model (University of Toronto CSSLab) is AGPL-3.0; all are attributed in Settings → Open-source licences. |
| License agreement | Apple's standard EULA (already set) |
| Pricing and Availability | Free, all territories |

## Age rating questionnaire

Answer **None / No** to every item. The two that look tempting are not:

- *Messaging and Chat* — Apple means user-to-user communication. Position Chat talks to our
  service, never to another person.
- *User-Generated Content* — nothing a user types is shown to any other user.
- *Unrestricted Web Access* — the app opens no web view.

Expected result: 4+ everywhere.

## Version 1.0 page

**Promotional text** (170) — can be changed without a new build:

```
Free and open source. Play a human-like AI or Stockfish on a 3D board, with a plain-language explanation of every move you make, from the engine's own analysis.
```

**Description** (4,000):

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
• Rules Q&A — ask a chess-rules question in plain language and get an answer cited to the rule it came from. With Apple Intelligence on, the on-device model phrases the answer; otherwise the app answers straight from its bundled rulebook

Everything above is free. There is nothing to unlock. Would rather play without AI? One switch in Settings turns off the coach, the opening explainer, chat and the rules model.

PRIVACY
• No account, no sign-in, no ads, and no analytics or crash-reporting SDKs
• Your games, history and settings stay on your device — deleting the app removes them
• The app asks for no permissions and never shows a permission prompt
• The opening explainer and position chat send the chess position and your typed question to our service, which composes the answer with Google's Gemini API. Nothing that identifies you is attached
• Maia-3 and rules Q&A run on your iPhone, using only the model on the device, never Apple's Private Cloud Compute
• Switch off AI features in Settings and the app sends nothing to our service
Full policy: https://ber4444.github.io/compose-multiplatform-chess/

OPEN SOURCE
The complete source code is public at https://github.com/ber4444/compose-multiplatform-chess, so you can read exactly what the app does.

Questions, bugs and feature requests: https://github.com/ber4444/compose-multiplatform-chess/issues
```

**Keywords** (100, comma-separated, no spaces after commas, don't repeat words from the name):

```
stockfish,maia,board,trainer,openings,rules,engine,learn,analysis,blunder,tactics,study
```

| Field | Value |
| --- | --- |
| Support URL | `https://github.com/ber4444/compose-multiplatform-chess/issues` |
| Marketing URL | `https://github.com/ber4444/compose-multiplatform-chess` |
| Copyright | `2026 Gabor Berenyi` |
| Version | `1.0` (must equal `MARKETING_VERSION` in `iosApp/project.yml`) |
| Game Center | off |
| App Store Version Release | Manually release this version |

**App Review Information**

| Field | Value |
| --- | --- |
| Sign-in required | **No** — the app has no accounts |
| Contact | your name, phone and email |
| Notes | see below |

```
No sign-in, purchases or accounts. Stockfish and the Maia-3 opponent are bundled; the game works fully offline.

Two features use our own server (https://compose-chess-opening-coach.fly.dev): the Opening Explainer, which runs by itself when a game ends and appears in the game-over dialog, and the Chat screen. Both send only the board position and the typed question. If the server is unreachable they show a deterministic offline message instead of an error.

Settings > Use AI features turns every AI feature off at once: the move coach, the Opening Explainer, Chat and the model-written Rules answers. With it off, nothing is sent to our server and Rules answers come from the bundled rulebook.

The model-phrased Rules Q&A needs iOS 26 with Apple Intelligence enabled; on other devices it answers from its bundled rulebook. The Move Coach panel under the board needs no model and works on every device.

Source code: https://github.com/ber4444/compose-multiplatform-chess (GPL-3.0).
```

**Export compliance.** The app uses only HTTPS through the system's TLS, which is exempt.
`ITSAppUsesNonExemptEncryption: false` is in the `info.properties` block of `iosApp/project.yml`
and in the generated `Info.plist`, so neither App Review nor the weekly TestFlight upload asks.

## Lichess play and cloud saves (#170)

PR #170 adds two optional features, each behind a build switch that is off by default:
**Lichess play** (`CHESS_ENABLE_MULTIPLAYER`) and **cloud saves** with an email and password
account (`CHESS_ENABLE_SOLO_HISTORY_SYNC`, `CHESS_ENABLE_SOLO_RESUME_SYNC`). The privacy policy
covers both in its sections 04 and 05. Change App Store Connect only when a build that has a
switch on goes to review or to the `Public` TestFlight group; until then the answers above stay
true.

### App Privacy

Answers become:

| Data type | Linked to the user? | Used for tracking? | Purposes |
| --- | --- | --- | --- |
| Contact Info → **Email Address** (the cloud account, held by Firebase Authentication) | **Yes** | No | App Functionality |
| Identifiers → **User ID** (the Firebase account ID the saves are stored under) | **Yes** | No | App Functionality |
| User Content → **Gameplay Content** (cloud saves, and the position the AI features send) | **Yes** | No | App Functionality |
| User Content → **Other User Content** (the Chat question) | No | No | App Functionality |

Gameplay Content moves from *Not Linked* to *Linked*: App Store Connect takes one answer per data
type, and the cloud copy of a game is stored under the account. Resulting label: **Data Linked to
You** — Contact Info, Identifiers, User Content; **Data Not Linked to You** — User Content.

**Lichess is not declared** — *judgment call.* Apple counts data that you or your third-party
partners can access. The app talks to Lichess directly, with the user's own Lichess account, and
nothing reaches us; Lichess is not a partner or an SDK. If review asks, declare Identifiers → User
ID and Gameplay Content as linked, for App Functionality.

### Guidelines review will check

- **5.1.1(v), account deletion** — met. *Delete cloud account* is in the app, asks for the
  password, and deletes the saved games, the game in progress and the Firebase account.
- **4.8, Sign in with Apple** — not needed. The cloud account is the app's own email and password
  account, and Lichess sign-in is a client signing in to the user's account on one specific
  service, both of which 4.8 exempts.
- **1.2, user-generated content** — online play shows only the opponent's Lichess username and
  their moves. Lichess runs its own reporting and blocking. If review asks for a way to report or
  block from the app, a link to the opponent's Lichess profile is the smallest answer.

### Age rating

Keep **None / No**: Lichess play exchanges chess moves only, with no chat, messages or images, and
the sign-in opens Lichess's own page in Apple's sign-in sheet, not a web view the user can browse.
*Judgment call:* if you would rather disclose playing strangers, answer *Yes* to user-generated
content; the rating stays 4+.

### App Review Information

Set **Sign-in required** to **Yes** and give a test cloud account (email and password, email
already verified) and a test Lichess account. Add to the notes:

```
Lichess play and cloud saves are optional; everything else works without signing in. Lichess play (the Play Online button) signs in on lichess.org through Apple's sign-in sheet and uses the Lichess account given above; the app never sees its password. During a Lichess game the coach, hints, chat and opening explorer are off. Cloud saves use the email and password account given above, held by Google Firebase; Settings > Solo cloud saves has Delete cloud account, which removes the account and its saved games.
```

Replace the first line of the existing notes, "No sign-in, purchases or accounts.", with "No
purchases." The same test accounts go in **TestFlight → Test Information**, where Sign-in required
also becomes Yes.

### Mac app

The sandboxed Mac app cannot sign in to Lichess yet. On the desktop, #170 listens on 127.0.0.1
for Lichess to send the sign-in back, and `app/macos/entitlements.plist` on `main` has only
`com.apple.security.network.client`; the sandbox needs `com.apple.security.network.server` for
that listener. Add it before a Mac build ships with Lichess on, and then change the policy's
sentence that the sandbox "limits it to outgoing network connections".

### Privacy manifest

`iosApp/iosApp/PrivacyInfo.xcprivacy` declares only the UserDefaults reason and no collected data
types. Apple builds its privacy report from this file, so once a switch is on, add
`NSPrivacyCollectedDataTypes` entries matching the App Privacy table above (email address, user
ID, gameplay content, all linked, none for tracking, App Functionality).

### Description

Paste this in place of the description below once the build has **both** features on (3,355
characters). If only one is on, leave out the other's section and its privacy bullet.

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
• Rules Q&A — ask a chess-rules question and get an answer cited to the rule it came from. With Apple Intelligence on, the on-device model phrases the answer

Everything above is free. One switch in Settings turns off the coach, the opening explainer, chat and the rules model.

PRIVACY
• No ads, and no analytics or crash-reporting SDKs
• Your games, history and settings stay on your device unless you turn on cloud saves
• The app asks for no permissions and never shows a permission prompt
• The opening explainer and position chat send the chess position and your typed question to our service, which composes the answer with Google's Gemini API. Nothing that identifies you is attached
• Lichess play goes straight to Lichess, and the app never sees your Lichess password. Cloud accounts are run by Google Firebase
• Maia-3 and rules Q&A run on your iPhone, using only the model on the device, never Apple's Private Cloud Compute
• Switch off AI features in Settings and the app sends nothing to our service
Full policy: https://ber4444.github.io/compose-multiplatform-chess/

OPEN SOURCE
The complete source code is public at https://github.com/ber4444/compose-multiplatform-chess.

Questions and bugs: https://github.com/ber4444/compose-multiplatform-chess/issues
```

## App Privacy

| Field | Value |
| --- | --- |
| Privacy Policy URL | `https://ber4444.github.io/compose-multiplatform-chess/` |
| User Privacy Choices URL | leave empty |

**Data collection questionnaire.** The iOS and Mac apps include no ML Kit, so the only thing that
leaves the device is what the two cloud features send. Apple's four-part test for *optional* disclosure
(not used for tracking, app-functionality only, infrequent and optional, typed by the user with no
name attached) is arguably met, but the privacy policy already discloses it, so declare it and
keep the two documents saying the same thing:

| Question | Answer |
| --- | --- |
| Do you or your third-party partners collect data from this app? | **Yes** |

Data types, both under **User Content**:

| Data type | Linked to the user? | Used for tracking? | Purposes |
| --- | --- | --- | --- |
| Other User Content (the Chat question) | No | No | App Functionality |
| Gameplay Content (board position and moves sent with each request, including the Opening Explainer's at the end of a game) | No | No | App Functionality |

Resulting label: **Data Not Linked to You — User Content**. Do not declare Diagnostics (no crash
SDK; TestFlight's crash reports are Apple's), Identifiers (none sent), or Location (IP is used for
a 60-second in-memory rate limit, which Apple does not require declaring). The AI features switch
changes no answer here.

**Guideline 5.1.2(i) — third-party AI.** Apple asks apps to say clearly when personal data goes to
a third party, *including third-party AI*, and to get explicit permission first. The position is
not personal data; the Chat question can be. Today the Chat screen says replies are
"cloud-streamed" but does not name Google or Gemini, and Chat is on by default. The policy and this
listing both name Gemini, and the AI features switch is the off control. If review asks for more,
the fix is in the Chat screen: name Gemini in its intro line, and ask once before the first message
is sent. A Settings default does not count as asking.

## TestFlight → Test Information

| Field | Value |
| --- | --- |
| Beta App Description | see below |
| Feedback Email | your email |
| Marketing URL | `https://github.com/ber4444/compose-multiplatform-chess` |
| Privacy Policy URL | `https://ber4444.github.io/compose-multiplatform-chess/` |
| Beta App Review contact | your name, phone, email |
| Sign-in required | No |
| Review Notes | same text as the App Review notes above |

```
Weekly test build of AI Chess Coach 3D, built automatically from the main branch every Monday.

Please try: a full game against the default Maia-3 opponent and one against Stockfish (Settings > Opponent), on the 3D board (orbit, zoom, tap or click to move); the coach panel after your own moves; Hint; the game-over dialog (Save game, Share PGN, the Opening Explainer); History, with its habits and "what players at this level play"; the Chat and Rules screens; and in Settings, the 2D board and Use AI features switched off.

What to report: wrong or missing pieces on the 3D board, a tap that moves the wrong piece, a coach line that contradicts the board, an AI feature still showing with AI features off, any crash, and anything that hangs with no message. Use TestFlight's Send Feedback with a screenshot where you can.

Only the board position and your typed question ever leave the device: for the Opening Explainer when a game ends, and on the Chat screen. Settings > Use AI features turns both off. Privacy policy: https://ber4444.github.io/compose-multiplatform-chess/
```

The TestFlight group `Internal Testing` exists and the workflow targets it by name; add testers
there. Internal groups need no Beta App Review, so the first weekly build is visible to them as
soon as it finishes processing. The external group `Public` (`BETA_GROUPS` in
`ios-testflight.yml`) goes through Beta App Review.

## macOS (same record, universal purchase)

Since #204, `macos-testflight.yml` uploads a Mac build every Monday as the macOS platform of this
record, to the `Internal Testing` group only. It is the desktop app, packaged for the App Sandbox
([`docs/mobile-releases.md`](../mobile-releases.md#macos-testflight-github-actions)).

The README, the web page and the app's own link now say the public TestFlight link offers the Mac
app too (#216, #218). That holds only while Mac builds are also in the `Public` group: the workflow
does not add them there, so either add each Mac build to `Public` in App Store Connect or set
`BETA_GROUP` in `macos-testflight.yml` to include it (each external build goes through Beta App
Review).

- **Shared with iOS, nothing to add:** App Information (name, subtitle, categories, content
  rights), age rating, pricing, the privacy policy URL, and **App Privacy**. Its answers do not
  change: the Mac app sends the same two cloud requests as the iPhone, has no ML Kit, and collects
  nothing else. The privacy policy lists macOS and its sandbox container.
- **TestFlight test information is shared too**, which is why the text above says "tap or click".
- **The macOS version page has its own** promotional text, description, keywords and screenshots,
  needed only when a Mac version is submitted for review. Use the iOS text with two changes, both
  because the Mac app has no on-device model: in the Rules Q&A bullet, replace the Apple
  Intelligence sentence with "The app answers straight from its bundled rulebook", and make the
  privacy bullet "Maia-3 and rules Q&A run on your Mac, with no AI model download".
- **How the Mac app differs**, for review notes: Stockfish ships inside the bundle (the sandbox
  only runs binaries there), the app opens in full screen, Share PGN is a Save dialog, and the
  move coach is rule-based, as on the phones.

## When the app goes to the App Store

Two places still say TestFlight: the privacy policy's platform lines ("iOS, via TestFlight beta",
and "macOS, via TestFlight beta" for the Mac) and its §08 beta section. Update [`privacy-policy.html`](privacy-policy.html) the same day the version is released,
and submit the App Store version by hand rather than from `ios-testflight.yml` — a weekly build
should keep landing in TestFlight, not in review.

The description and review notes mention Settings → *Use AI features*. Paste them once a build
that has it has been uploaded, since review reads the notes against the build it is given.
