#!/usr/bin/env bash
# Build the release dmg around a (signed) kSTEP.app with hdiutil (ADR-0142).
# Usage: make-desktop-dmg.sh <kSTEP.app> <out.dmg>
# <out.dmg> must be named kSTEP-X.Y.Z.dmg (or kSTEP-X.Y.Z-probe-<sha>.dmg for the probe workflow).
# Environment: KSTEP_SIGN_IDENTITY (empty or "-": the dmg itself stays unsigned), KSTEP_SIGN_KEYCHAIN (optional).
# Why hdiutil and not `jpackage --type dmg --app-image`: jpackage may re-sign or touch a pre-signed image; hdiutil copies the
# bytes as they are. Exit codes: 0 ok, 1 failed, 2 wrong usage.
set -euo pipefail

die() { echo "::error::make-desktop-dmg: $*" >&2; exit 1; }
usage() { echo "::error::make-desktop-dmg: $*" >&2; exit 2; }

[ "$#" -eq 2 ] || usage "usage: make-desktop-dmg.sh <kSTEP.app> <out.dmg>"
APP_IN="$1"
OUT="$2"
[ -d "$APP_IN" ] && [ ! -L "$APP_IN" ] || usage "not a directory (or a symlink): $APP_IN"
case "$APP_IN" in *.app|*.app/) ;; *) usage "not a .app bundle: $APP_IN" ;; esac
NAME="$(basename -- "$OUT")"
[[ "$NAME" =~ ^kSTEP-[0-9]+\.[0-9]+\.[0-9]+(-probe-[0-9a-f]{7,40})?\.dmg$ ]] || usage "the output must be named kSTEP-X.Y.Z.dmg"
APP="$(cd -- "$APP_IN" && pwd -P)"
OUT_DIR="$(cd -- "$(dirname -- "$OUT")" && pwd -P)" || usage "output directory does not exist"
OUT="$OUT_DIR/$NAME"
[ ! -e "$OUT" ] || rm -f -- "$OUT"

STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
ditto "$APP" "$STAGE/kSTEP.app"
ln -s /Applications "$STAGE/Applications"

ok=0
for attempt in 1 2 3; do
  if hdiutil create -volname kSTEP -srcfolder "$STAGE" -ov -format UDZO -fs HFS+ "$OUT" >/dev/null; then ok=1; break; fi
  echo "::warning::hdiutil create failed (attempt $attempt of 3)" >&2
  rm -f -- "$OUT"
  [ "$attempt" -eq 3 ] || sleep "${KSTEP_DMG_RETRY_SLEEP:-10}"
done
[ "$ok" -eq 1 ] || die "hdiutil create failed three times"

IDENT="${KSTEP_SIGN_IDENTITY:-}"
if [ -n "$IDENT" ] && [ "$IDENT" != "-" ]; then
  args=(--force --sign "$IDENT" --timestamp)
  [ -z "${KSTEP_SIGN_KEYCHAIN:-}" ] || args+=(--keychain "$KSTEP_SIGN_KEYCHAIN")
  codesign "${args[@]}" "$OUT" >/dev/null 2>"$STAGE/err" || { head -5 "$STAGE/err" >&2; die "codesign of the dmg failed"; }
fi
echo "make-desktop-dmg: wrote $NAME"
