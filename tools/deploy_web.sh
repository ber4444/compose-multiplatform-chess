#!/usr/bin/env bash
# Build the production wasm bundle and deploy it to Fly.io as a static site (web/fly.toml).
#
#   tools/deploy_web.sh            # build + deploy
#   tools/deploy_web.sh --no-build # deploy the dist already in app/build
#
# Needs flyctl, either logged in (`fly auth login`) or with FLY_API_TOKEN set, which is how the
# weekly .github/workflows/web-release.yml runs it. The app must exist once:
#   fly apps create compose-chess-web
set -euo pipefail

repo="$(cd "$(dirname "$0")/.." && pwd)"
dist="$repo/app/build/dist/wasmJs/productionExecutable"

if [[ "${1:-}" != "--no-build" ]]; then
  "$repo/gradlew" -p "$repo" :app:wasmJsBrowserDistribution
fi

if [[ ! -f "$dist/index.html" || ! -f "$dist/app.js" ]]; then
  echo "No production dist at $dist; run without --no-build." >&2
  exit 1
fi

# A classic <script> cannot parse the bundle (it contains import.meta), and the page then renders
# blank with no build-time error. index.html loads it with import(), and only on desktop browsers
# (phones and tablets get store links from mobile-gate.js). Refuse to ship anything else.
if ! grep -q "import('./app.js')" "$dist/index.html"; then
  echo "index.html does not load app.js with import(); the deployed page would be blank." >&2
  exit 1
fi
if grep -q '<script[^>]*src="app.js"' "$dist/index.html"; then
  echo "index.html loads app.js from a <script> tag; phones would download the whole bundle." >&2
  exit 1
fi
if [[ ! -f "$dist/mobile-gate.js" ]]; then
  echo "No mobile-gate.js in the dist; phones and tablets would get the board." >&2
  exit 1
fi

stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT
cp "$repo/web/Dockerfile" "$repo/web/Caddyfile" "$stage/"
mkdir "$stage/site"
# Source maps are not shipped: they only help with devtools open, and they embed the sources.
rsync -a --exclude '*.map' "$dist/" "$stage/site/"

flyctl deploy "$stage" --config "$repo/web/fly.toml" --dockerfile "$stage/Dockerfile" --remote-only
