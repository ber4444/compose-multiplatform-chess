# Weekly releases

[Codemagic](https://codemagic.io/app/6af6989aba82258cb4bd437a/settings) runs the two mobile workflows in
[`codemagic.yaml`](../codemagic.yaml). They use the same schedule and tester destinations as
[`kmp-videos`](https://github.com/ber4444/kmp-videos/blob/main/codemagic.yaml). The web build and the
privacy policy ship in the same slot from GitHub Actions
([`web-release.yml`](../.github/workflows/web-release.yml)); see [Web and privacy policy](#web-and-privacy-policy).

| Workflow | Destination | Branch and schedule |
| --- | --- | --- |
| `android-release` (Codemagic) | Google Play **Internal testing** | `main`, Monday at 06:00 UTC |
| `ios-release` (Codemagic) | TestFlight **Internal Testing** + external **Public** (Beta App Review) | `main`, Monday at 06:00 UTC |
| `web` job (GitHub Actions) | Fly.io app `compose-chess-web` → [compose-chess-web.fly.dev](https://compose-chess-web.fly.dev) | `main`, Monday at 06:00 UTC, or **Run workflow** |
| `privacy-policy` job (GitHub Actions) | `gh-pages` branch → [ber4444.github.io/compose-multiplatform-chess](https://ber4444.github.io/compose-multiplatform-chess/) | `main`, Monday at 06:00 UTC, and on every merge that changes the policy |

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
