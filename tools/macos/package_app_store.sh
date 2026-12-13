#!/usr/bin/env bash
# Turn the signed Mac App Store app image from
#   ./gradlew :app:createDistributable -Pmac.appStore=true …
# into an installer package for App Store Connect.
#
#   tools/macos/package_app_store.sh <output.pkg>
#
# Environment:
#   MAC_SIGNING_IDENTITY    full "3rd Party Mac Developer Application: …" certificate name
#   MAC_INSTALLER_IDENTITY  full "3rd Party Mac Developer Installer: …" certificate name
#   MAC_KEYCHAIN            keychain holding both (optional; default search list otherwise)
#
# Two things Compose's packaging cannot do for this app, which is why this is a script and not
# :app:packagePkg:
#  * jpackage signs every executable in the bundle with the app's entitlements. The bundled
#    Stockfish is a helper the sandboxed app launches, and Apple requires such a helper to carry
#    exactly app-sandbox + inherit (app/macos/stockfish-entitlements.plist); signed like the app it
#    is killed at launch. So it is re-signed here, and the app re-sealed over it.
#  * Compose hands jpackage the *application* identity, and for the installer jpackage then uses that
#    name as-is because it already starts with "3rd Party Mac", so the .pkg would be signed with the
#    wrong certificate. productsign is given the installer identity explicitly.
set -euo pipefail

out="${1:?usage: $0 <output.pkg>}"
: "${MAC_SIGNING_IDENTITY:?}" "${MAC_INSTALLER_IDENTITY:?}"
root="$(cd "$(dirname "$0")/../.." && pwd)"
app="$root/app/build/compose/binaries/main/app/AI Chess Coach 3D.app"
[[ -d "$app" ]] || { echo "No app image at $app; run :app:createDistributable -Pmac.appStore=true first." >&2; exit 1; }

keychain=()
[[ -n "${MAC_KEYCHAIN:-}" ]] && keychain=(--keychain "$MAC_KEYCHAIN")

sign() { # <entitlements> <path>
  codesign --force --options runtime --sign "$MAC_SIGNING_IDENTITY" ${keychain[@]+"${keychain[@]}"} --entitlements "$1" "$2"
}

stockfish="$app/Contents/app/resources/stockfish"
if [[ -f "$stockfish" ]]; then
  sign "$root/app/macos/stockfish-entitlements.plist" "$stockfish"
else
  echo "warning: no bundled Stockfish; the app will play Maia only (no Hint, no move grading)" >&2
fi
sign "$root/app/macos/entitlements.plist" "$app"

# App Store Connect rejects a package that installs a file only root can read (ITMS-90255). The
# installer makes root the owner of everything in the payload, so any file or directory without
# other-read is closed to the user who runs the app. The app's embedded.provisionprofile arrives
# 0600 (the downloaded profile's mode, which jpackage keeps). List what is affected, then open it up.
# A file's mode is not part of its code signature; the verify below runs after the change.
unreadable="$(find "$app" ! -perm -o=r -exec ls -ld {} +)"
if [[ -n "$unreadable" ]]; then
  echo "Without other-read before chmod go+rX:"
  sed 's/^/  /' <<<"$unreadable"
fi
chmod -R go+rX "$app"

codesign --verify --strict --deep --verbose=2 "$app"
# The helpers must hold exactly sandbox + inherit; anything else is killed when the app starts it.
for helper in "$stockfish" "$app/Contents/runtime/Contents/Home/lib/jspawnhelper"; do
  [[ -f "$helper" ]] || continue
  entitlements="$(codesign -d --entitlements - --xml "$helper" 2>/dev/null || true)"
  [[ "$entitlements" == *com.apple.security.inherit* ]] \
    || { echo "error: $helper is not signed with com.apple.security.inherit" >&2; exit 1; }
done

mkdir -p "$(dirname "$out")"
# Build unsigned, then sign with productsign. `productbuild --sign` needs the installer key too, and
# a CI keychain filled by codemagic-cli-tools lets only codesign and productsign use its keys without
# asking: productbuild got a keychain access dialog that nobody could answer, and the job hung until
# it timed out.
unsigned="$(mktemp -d)/unsigned.pkg"
productbuild --component "$app" /Applications "$unsigned"
productsign --sign "$MAC_INSTALLER_IDENTITY" ${keychain[@]+"${keychain[@]}"} "$unsigned" "$out"
rm -rf "$(dirname "$unsigned")"
pkgutil --check-signature "$out"

# The ITMS-90255 check again, on what the installer will lay down. pkgutil keeps the archive's
# modes whatever the umask, so this reads the package, not this machine.
expanded="$(mktemp -d)"
pkgutil --expand-full "$out" "$expanded/pkg"
unreadable="$(find "$expanded"/pkg/*.pkg/Payload -mindepth 1 ! -perm -o=r -exec ls -ld {} +)"
rm -rf "$expanded"
if [[ -n "$unreadable" ]]; then
  echo "error: the package installs files only root can read; App Store Connect rejects it (ITMS-90255):" >&2
  sed 's/^/  /' <<<"$unreadable" >&2
  exit 1
fi
echo "Wrote $out"
