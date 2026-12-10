#!/usr/bin/env bash
# Verify the release dmg of the kSTEP desktop (ADR-0142).
# Usage: verify-desktop-dmg.sh <kSTEP-X.Y.Z.dmg> <X.Y.Z> (--signed <TEAMID> | --unsigned)
# Checks the name, the .sha256 next to it, the volume content (exactly kSTEP.app and the Applications link), the app itself
# (scripts/desktop/verify-desktop-app.sh from the same checkout as this script) and, when signed, the dmg signature, the
# stapled ticket and Gatekeeper. Exit codes: 0 ok, 1 a check failed, 2 wrong usage.
set -euo pipefail

usage() { echo "::error::verify-desktop-dmg: $*" >&2; exit 2; }
fail() { echo "::error::verify-desktop-dmg: $*" >&2; exit 1; }

[ "$#" -ge 3 ] || usage "usage: verify-desktop-dmg.sh <dmg> <version> (--signed <TEAMID> | --unsigned)"
DMG="$1"; VERSION="$2"; MODE="$3"; TEAM=""
[[ "$VERSION" =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]] || usage "invalid version"
case "$MODE" in
  --unsigned) [ "$#" -eq 3 ] || usage "--unsigned takes no argument" ;;
  --signed) [ "$#" -eq 4 ] || usage "--signed needs a team id"; TEAM="$4"; [[ "$TEAM" =~ ^[A-Z0-9]{10}$ ]] || usage "invalid team id" ;;
  *) usage "unknown mode: $MODE" ;;
esac
[ "$(basename -- "$DMG")" = "kSTEP-$VERSION.dmg" ] || usage "the file must be named kSTEP-$VERSION.dmg"
[ -f "$DMG" ] || usage "file not found: $DMG"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VERIFY_APP="$HERE/../desktop/verify-desktop-app.sh"
[ -f "$VERIFY_APP" ] || usage "verify-desktop-app.sh not found next to the release scripts"

DIR="$(cd -- "$(dirname -- "$DMG")" && pwd -P)"
if command -v shasum >/dev/null 2>&1; then SUMCMD=(shasum -a 256 -c); else SUMCMD=(sha256sum -c); fi
( cd -- "$DIR" && "${SUMCMD[@]}" "kSTEP-$VERSION.dmg.sha256" >/dev/null 2>&1 ) || fail "the .sha256 next to the dmg is missing or does not match"

MNT="$(mktemp -d)"
ATTACHED=0
cleanup() {
  if [ "$ATTACHED" -eq 1 ]; then hdiutil detach -force "$MNT" >/dev/null 2>&1 || true; fi
  rm -rf "$MNT"
}
trap cleanup EXIT
hdiutil attach -readonly -nobrowse -noautoopen -mountpoint "$MNT" "$DIR/kSTEP-$VERSION.dmg" >/dev/null || fail "cannot attach the dmg"
ATTACHED=1

# macOS may add .fseventsd and .Trashes to a mounted HFS+ volume; any other entry is a finding.
shopt -s dotglob nullglob
NAMES=()
for entry in "$MNT"/*; do
  n="${entry##*/}"
  case "$n" in .fseventsd|.Trashes) ;; *) NAMES+=("$n") ;; esac
done
shopt -u dotglob nullglob
LIST="$(printf '%s\n' "${NAMES[@]+"${NAMES[@]}"}" | LC_ALL=C sort | tr '\n' ' ')"
case "$LIST" in
  "Applications kSTEP.app ") ;;
  *) fail "unexpected volume content: $LIST" ;;
esac
[ -L "$MNT/Applications" ] && [ "$(readlink "$MNT/Applications")" = "/Applications" ] || fail "Applications is not a link to /Applications"
[ -d "$MNT/kSTEP.app" ] && [ ! -L "$MNT/kSTEP.app" ] || fail "kSTEP.app is not a real directory"

if [ -n "$TEAM" ]; then
  bash "$VERIFY_APP" --signed-no-notary "$TEAM" "$MNT/kSTEP.app" || fail "verify-desktop-app failed on the signed app"
  codesign --verify --strict "$DIR/kSTEP-$VERSION.dmg" 2>/dev/null || fail "the dmg itself is not signed"
  xcrun stapler validate "$DIR/kSTEP-$VERSION.dmg" >/dev/null 2>&1 || fail "no valid stapled notarisation ticket on the dmg"
  SP="$(spctl -a -t open --context context:primary-signature -v "$DIR/kSTEP-$VERSION.dmg" 2>&1 || true)"
  grep -q 'accepted' <<<"$SP" || fail "Gatekeeper rejects the dmg: $SP"
  grep -q 'source=Notarized Developer ID' <<<"$SP" || fail "the dmg is not notarised (spctl: $SP)"
else
  bash "$VERIFY_APP" --unsigned "$MNT/kSTEP.app" || fail "verify-desktop-app failed on the unsigned app"
fi
echo "verify-desktop-dmg: OK (${TEAM:+signed + notarised, }$(basename -- "$DMG"))"
