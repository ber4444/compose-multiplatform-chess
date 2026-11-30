# Weekly releases

[Codemagic](https://codemagic.io/app/6af6989aba82258cb4bd437a/settings) runs the two mobile workflows in
[`codemagic.yaml`](../codemagic.yaml). They use the same schedule and tester destinations as
[`kmp-videos`](https://github.com/ber4444/kmp-videos/blob/main/codemagic.yaml). The web build and the
privacy policy ship in the same slot from GitHub Actions
([`web-release.yml`](../.github/workflows/web-release.yml)); see [Web and privacy policy](#web-and-privacy-policy).
So does the Mac App Store build ([`macos-testflight.yml`](../.github/workflows/macos-testflight.yml)); see
[macOS TestFlight](#macos-testflight-github-actions).

| Workflow | Destination | Branch and schedule |
| --- | --- | --- |
| `android-release` (Codemagic) | Google Play **Internal testing** | `main`, Monday at 06:00 UTC |
| `ios-release` (Codemagic) | TestFlight **Internal Testing** + external **Public** (Beta App Review) | `main`, Monday at 06:00 UTC |
| `web` job (GitHub Actions) | Fly.io app `compose-chess-web` → [compose-chess-web.fly.dev](https://compose-chess-web.fly.dev) | `main`, Monday at 06:23 UTC, or **Run workflow** |
| `privacy-policy` job (GitHub Actions) | `gh-pages` branch → [ber4444.github.io/compose-multiplatform-chess](https://ber4444.github.io/compose-multiplatform-chess/) | `main`, Monday at 06:23 UTC, and on every merge that changes the policy |
| `macos-testflight` (GitHub Actions) | TestFlight **Internal Testing**, macOS | `main`, Monday at 06:23 UTC, or **Run workflow** |

Android uses `io.github.ber4444.chess`; iOS uses `io.github.ber4444.chess.ios`. Store listing text and the
Data safety / App Privacy answers are kept in [`docs/store/`](store/) — update those files when the
consoles change. `ITSAppUsesNonExemptEncryption=false` is set in `iosApp/project.yml` so TestFlight
uploads need no export-compliance answer. Adding the external `Public` group to `beta_groups`
makes Codemagic submit every weekly build to Beta App Review; the group must exist in App Store
Connect under that exact name. External testers join through the public link configured for
the group in App Store Connect.

The workflows take
the highest build number reported by the store and add one. Bump the public version separately in
`androidApp/build.gradle.kts` (`versionName`) and `iosApp/project.yml` (`MARKETING_VERSION`;
regenerate with XcodeGen).

## One-time setup

1. In **Play Console**, verify the chess app and its Internal testing track. If the app has never
   had an upload, [upload its first signed AAB manually](https://docs.codemagic.io/yaml-publishing/google-play/#preparing-your-first-release).
   For that first upload, build with `./gradlew :androidApp:bundleRelease` using the real upload key
   via `~/key.properties`. Play must already accept that key before you schedule releases.
2. The Android workflow uses the existing `ics` keystore from Codemagic **Settings → Code signing
   identities → Android keystores**. The chess workflow also needs access to the existing Play
   service account JSON as `GOOGLE_PLAY_SERVICE_ACCOUNT_CREDENTIALS` in the `google_play` group.
   The kmp-videos secret is app-scoped; add the JSON to the chess app's **Environment variables**.
   Verify the service account can release to testing tracks for chess in Play Console.
3. [AI Chess Coach 3D in App Store Connect](https://appstoreconnect.apple.com/apps/6834273668/distribution/ios/version/inflight)
   has an internal TestFlight group named `Internal Testing`. Add the internal testers who should
   receive the builds. The workflow uses the existing `Apollo Videos` Apple integration; the key
   must also have access to chess. In Codemagic **Code signing identities**, make an Apple
   Distribution certificate and its matching App Store provisioning profile for the chess bundle
   ID available. If the chess app is on a different Apple team, select that team's integration in
   `codemagic.yaml` instead.
4. Once the workflow file is on `main`, use **Check for configuration files** and run each workflow
   once manually. Confirm that Play shows the new build on Internal testing and TestFlight shows
   the processed build in Internal Testing. Resolve Apple's export compliance prompt if one appears.
5. In **Scheduled builds → Add new schedule**, add one schedule for each workflow using the table
   above. [Codemagic stores schedules in the dashboard](https://docs.codemagic.io/yaml-running-builds/scheduling/).

## Web and privacy policy

[`web-release.yml`](../.github/workflows/web-release.yml) has two independent jobs. Unlike the
Codemagic workflows, its schedule is in the file, so there is nothing to add in a dashboard.

- **`web`** runs [`tools/deploy_web.sh`](../tools/deploy_web.sh), the same script used for manual
  deploys: it builds `:app:wasmJsBrowserDistribution`, refuses a dist that would render blank or
  hand phones the bundle, and runs `flyctl deploy`. The job then downloads `app.js` from the live
  site and compares it with the file it just built. `app.js` holds the content-hashed `.wasm`
  names, so a match shows the new release is being served, not just that the site is up.
- **`privacy-policy`** copies [`docs/store/privacy-policy.html`](store/privacy-policy.html) to
  `index.html` on the `gh-pages` branch, which GitHub Pages serves at the URL both store
  listings use. It commits only when the text changed, then waits until Pages serves the new
  file. **Edit the policy on `main`**: `gh-pages` has no shared history with `main`, and anything
  committed there directly is overwritten by the next run. The branch's history remains a record of
  every published version.

One-time setup: the `web` job needs a repository secret `FLY_API_TOKEN` holding a deploy token
scoped to the web app, so it cannot touch the coach server (`compose-chess-opening-coach`). Without
the secret the job fails with a message naming it. The token prints as `FlyV1 fm2_…`; the `FlyV1 `
prefix is part of it, which the command below keeps.

```bash
gh secret set FLY_API_TOKEN --repo ber4444/compose-multiplatform-chess --body "$(fly tokens create deploy --app compose-chess-web --name github-actions-web-release)"
```

Then run it once from **Actions → Weekly web release → Run workflow** to confirm the deploy.

## macOS TestFlight (GitHub Actions)

[`macos-testflight.yml`](../.github/workflows/macos-testflight.yml) builds the desktop app for the Mac
App Store every Monday at 06:23 UTC and uploads it to TestFlight as the **macOS platform of AI Chess
Coach 3D** (universal purchase, so it shares `io.github.ber4444.chess.ios`). It runs on GitHub's
free macOS runners and uses the same open-source
[`codemagic-cli-tools`](https://github.com/codemagic-ci-cd/cli-tools) as `ios-release` for
certificates, profiles and the upload, so it needs no Codemagic minutes. Builds go to the internal
`Internal Testing` group; add `Public` to `BETA_GROUP` once a Mac build has been tried, because
every external build goes to Beta App Review.

`kotlin publish testflight` (Kotlin Toolchain 0.14) cannot replace either workflow: it publishes
only an `ios/app` module of a Kotlin Toolchain (Amper) project, with automatic signing, and has no
macOS or Gradle support. Underneath it is `xcodebuild -exportArchive` with an App Store Connect API
key, which is what these workflows already do.

### One-time setup

1. In App Store Connect, **AI Chess Coach 3D → Add Platform → macOS**.
2. **Users and Access → Integrations → App Store Connect API → Team Keys → +**, access **App
   Manager**, which is enough to create the Mac certificates and profiles; the existing `Apollo Videos`
   key has the same role and Codemagic made a distribution certificate with it. Right after
   **Generate**, the new row has a **Download** link: that is the only time Apple offers the `.p8`.
   An existing key's `.p8` cannot be downloaded again, so `Apollo Videos` cannot be reused here.
3. Add the four repository secrets from a terminal in this repository:

   ```bash
   gh secret set APP_STORE_CONNECT_ISSUER_ID --body "<Issuer ID shown above the keys>"
   gh secret set APP_STORE_CONNECT_KEY_IDENTIFIER --body "<Key ID>"
   gh secret set APP_STORE_CONNECT_PRIVATE_KEY < ~/Downloads/AuthKey_<Key ID>.p8
   ssh-keygen -t rsa -b 2048 -m PEM -N "" -q -f mac_cert_key && gh secret set MAC_CERTIFICATE_PRIVATE_KEY < mac_cert_key
   ```

   `MAC_CERTIFICATE_PRIVATE_KEY` is the key the **Mac App Distribution** and **Mac Installer
   Distribution** certificates are issued for. The first run creates both; later runs find them by
   that key. Keep `mac_cert_key` in a password manager, then delete the local files. Replacing
   the secret makes the next run create new certificates.
4. Run it once without uploading, then with: `gh workflow run macos-testflight.yml -f upload=false`,
   then `gh workflow run macos-testflight.yml`. The schedule only fires from `main`.

The first run also registers the JVM runtime's App ID, `com.oracle.java.io.github.ber4444.chess.ios`.
jpackage gives the bundled runtime that ID, and TestFlight expects a Mac App Store profile for it.

### What the sandbox changes

Mac App Store builds run in the App Sandbox. Each of the following broke the app there until it
was changed:

- **Self-contained JDK.** The bundled runtime must be Temurin. Homebrew's `openjdk@21` links
  harfbuzz/freetype from `/opt/homebrew`, which the sandbox blocks, so the app died during AWT start-up.
  `app/build.gradle.kts` pins the vendor.
- **Bundled ONNX Runtime.** Maia's native libraries ship inside the bundle. ONNX Runtime normally
  extracts them to a temp dir, and files a sandboxed app writes are quarantined and refused by
  `dlopen`.
- **Bundled Stockfish.** A sandboxed app may only execute binaries inside its bundle, so the workflow
  bundles the official sf_18 Apple Silicon build. `DesktopStockfishEngine` tries it before any
  system install.
- **Helper entitlements.** Every process the app starts goes through the JVM runtime's
  `jspawnhelper`. It and Stockfish must carry exactly `app-sandbox` + `inherit`, or macOS kills them
  at launch (`app/macos/runtime-entitlements.plist`, `stockfish-entitlements.plist`). This departs
  from Compose's App Store guide, whose runtime entitlements left `jspawnhelper` unable to start.
- **Packaging script.** [`tools/macos/package_app_store.sh`](../tools/macos/package_app_store.sh)
  re-signs Stockfish, builds the `.pkg` with `productbuild` and signs it with `productsign`. Compose's
  `packagePkg` would sign Stockfish like the app, and would sign the installer with the application
  certificate. Don't switch to `productbuild --sign`: the CI keychain lets only `codesign` and
  `productsign` use its keys, and `productbuild` then waits on a permission dialog until the job
  times out. It also runs `chmod -R go+rX` on the app and fails if the expanded `.pkg` still holds
  a file without other-read. The installer makes root the owner of every file, so App Store Connect
  rejects such a file as readable only by root (ITMS-90255). The app's `embedded.provisionprofile`
  arrived as 0600.

### What the store build leaves out

The store build ships only what an Apple Silicon Mac in the sandbox can load. That brings the
installer from 250 MB to 184 MB (unsigned `productbuild` of the same bundle, Homebrew Stockfish 19):

- **ONNX Runtime's in-jar natives** (55 MB of the jar: Linux, Windows, macOS and a macOS dSYM). The
  app loads the macOS pair it bundles, never the jar's.
- **Skiko's other-architecture library** (9 MB). The `macos-arm64` runtime jar also carries the x64
  one, and the bundled JVM is arm64 only.

`app/build.gradle.kts` does this on the runtime classpath, so `./gradlew :app:run` and CI's
`packageDistributionForCurrentOS` keep every jar whole.

To check a change against the sandbox locally, build with `./gradlew :app:createDistributable
-Pmac.appStoreContents=true -Pmac.stockfishBinary=$(which stockfish)`. `mac.appStoreContents`
gives the bundle the store build's contents without its identity or signing, so it needs no
certificates. Ad-hoc sign a copy with the three entitlement files, dropping the two identifier keys
from `entitlements.plist`, which need a provisioning profile. Then launch `Contents/MacOS/game` and
watch its output. The packaged app opens in native full screen. To keep it in a window, delete the
`-Djpackage.app-version` line from the copy's `Contents/app/game.cfg` before signing. Maia loads
ONNX Runtime only when it first predicts a move, so play one move, or play as Black, before checking
that `libonnxruntime.dylib` loaded from `Contents/app/resources`.
