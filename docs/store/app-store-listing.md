# App Store Connect — source of truth

Paste-ready text for App Store Connect app 6834273668 (`io.github.ber4444.chess.ios`). First drafted
2026-11-13 against `main` at `7d3d2b19`, when the record had version 1.0 in *Prepare for
Submission* with every field below empty; those fields were filled in by hand that day. The weekly
release workflow (`.github/workflows/ios-testflight.yml` since #210, `codemagic.yaml` before it)
only uploads a build, so a change here has to be pasted into the console by hand.

**Released.** Version 1.0 of both the iOS and the macOS app is *Ready for Distribution* (checked in
App Store Connect on 2026-12-18). One public page serves both, since the Mac app is the macOS
platform of the same record: <https://apps.apple.com/us/app/ai-chess-coach-3d/id6834273668>, and
`?platform=mac` opens it on the Mac tab. The README and the privacy policy link it; TestFlight is no
longer a way to get the app.

Checked again 2026-12-13 against `63435b84`: nothing on this page needed new wording. The work
since 29 November (the Three.js web renderer, the removed Cactus route, the chat stream docs, the
move coach validators) changes nothing the iOS or Mac app sends or stores. The App Store page
was not live then; it is now, at <https://apps.apple.com/us/app/ai-chess-coach-3d/id6834273668>
(checked 2026-12-14).

Reviewed again 2026-11-29 against `30ed4521` plus the Settings → *Use AI features* switch. Re-paste
the promotional text, description, keywords and review notes. What changed
since the 13 November text, and why:

- **Game Summary is gone** — from the description and the App Review notes.
  Its button was removed from the game-over dialog on 2026-11-06 (#168), before the first draft, so
  review was being told to look for a button that does not exist.
- **Maia-3 is named, as the default opponent** (#181), with the History screen's habits (#136) and
  "what players at this level play" (#181). Content rights now list Maia-3, which is AGPL-3.0.
- **The AI features switch** is in the description and the review notes.
- **The opening explainer says when it runs** — on its own when a game ends.
- **`puzzle` left the keywords.** The app has no puzzles (habits list practice positions as text, with
  no board to solve them on), and guideline 2.3.7 asks keywords to describe the app. `maia` took its
  place.
- **Export compliance is done** — see that paragraph below.

Reviewed again 2026-12-13, when the iOS move coach started using Apple's on-device model in App
Store builds and reporting how it performs. The description, keywords and review notes stay as they
are: every claim in them is still true. One thing changes: **App Privacy** gains Diagnostics →
Performance Data (tick it in the console; no new build needed). The privacy policy says the same.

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
| App Store Version Release | Automatically release this version (the weekly release sets it: `--release-type AFTER_APPROVAL`) |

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
and in the generated `Info.plist`, so neither App Review nor the weekly upload asks.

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

And one under **Diagnostics**, since December 2026, when the iOS move coach started using Apple's
on-device model and reporting how it performs (`POST /v1/telemetry/move-coach`; the fields are
listed in `MoveCoachTelemetryReport`). Apple counts anonymous performance data as collected even
with no identifier attached:

| Data type | Linked to the user? | Used for tracking? | Purposes |
| --- | --- | --- | --- |
| Performance Data (coach timings, steps, answer length, app/iOS version, iPhone model) | No | No | Analytics |

Resulting label: **Data Not Linked to You — User Content, Diagnostics**. Do not declare Crash Data
or Other Diagnostic Data (no crash SDK; the crash reports Apple passes on are Apple's), Identifiers (none
sent), or Location (IP is used for a 60-second in-memory rate limit, which Apple does not require
declaring). The AI features switch changes no answer here. The Mac app sends no performance
reports, but shares this label with the iPhone app.

**Guideline 5.1.2(i) — third-party AI.** Apple asks apps to say clearly when personal data goes to
a third party, *including third-party AI*, and to get explicit permission first. The position is
not personal data; the Chat question can be. Today the Chat screen says replies are
"cloud-streamed" but does not name Google or Gemini, and Chat is on by default. The policy and this
listing both name Gemini, and the AI features switch is the off control. If review asks for more,
the fix is in the Chat screen: name Gemini in its intro line, and ask once before the first message
is sent. A Settings default does not count as asking.

## macOS (same record, universal purchase)

Since #204, `macos-testflight.yml` uploads a Mac build every Monday as the macOS platform of this
record. It is the desktop app, packaged for the App Sandbox
([`docs/mobile-releases.md`](../mobile-releases.md#macos-testflight-github-actions)). Version 1.0
was released alongside iOS; the App Store page above lists it ("Requires macOS 12.0 or later and a
Mac with Apple M1 chip or later").

- **Shared with iOS, nothing to add:** App Information (name, subtitle, categories, content
  rights), age rating, pricing, the privacy policy URL, and **App Privacy**. Its answers do not
  change: the Mac app sends the same two cloud requests as the iPhone, has no ML Kit, and collects
  nothing else. The privacy policy lists macOS and its sandbox container.
- **The macOS version page has its own** promotional text, description, keywords and screenshots.
  Use the iOS text with two changes, both
  because the Mac app has no on-device model: in the Rules Q&A bullet, replace the Apple
  Intelligence sentence with "The app answers straight from its bundled rulebook", and make the
  privacy bullet "Maia-3 and rules Q&A run on your Mac, with no AI model download".
- **How the Mac app differs**, for review notes: Stockfish ships inside the bundle (the sandbox
  only runs binaries there), the app opens in full screen, Share PGN is a Save dialog, and the
  move coach is rule-based, where the phones reword it with their on-device model when they have one.

## Releasing a version

Done for both platforms: [`privacy-policy.html`](privacy-policy.html) lists iOS and macOS as App
Store apps, with links, and no longer describes a beta.

Since 2026-12-18 releasing is automatic: each Monday's `app-release.yml` run submits the new iOS
and macOS version for review and releases it as soon as Apple approves it
([`docs/mobile-releases.md`](../mobile-releases.md)). New versions copy the text and screenshots on
this page from the previous version, so a change here still has to be pasted into the console by
hand, into the version that is waiting for review. A rejection stops only that week's version;
answer it in App Store Connect, or let next Monday's build replace it.

Every weekly build is still uploaded through TestFlight, which is how a build reaches App Store
Connect, to the `Internal Testing` group only. The external `Public` group was closed on
2026-12-18, when it had one tester: `ios-testflight.yml` stopped adding builds to it and its public
link was turned off. Apple keeps that tester in the group with the builds they already have, until
those expire; nobody new can join. Keep it closed, or reopen it together with a TestFlight section in the privacy
policy, which no longer describes one.

The description and review notes mention Settings → *Use AI features*. Paste them once a build
that has it has been uploaded, since review reads the notes against the build it is given.
