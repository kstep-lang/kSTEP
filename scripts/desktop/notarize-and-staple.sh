#!/usr/bin/env bash
# Notarise a dmg with Apple's notary service and staple the ticket (ADR-0142).
# Usage: notarize-and-staple.sh <file.dmg>
# Credentials, either:
#   CI:    KSTEP_NOTARY_KEY_PATH + KSTEP_NOTARY_KEY_ID + KSTEP_NOTARY_ISSUER_ID (all three, an App Store Connect API key)
#   local: KSTEP_NOTARY_PROFILE, the name of a `notarytool store-credentials` keychain profile (no default, no fallback)
# Key id and issuer are never printed. Exit codes: 0 ok, 1 rejected/failed, 2 wrong usage.
set -euo pipefail

die() { echo "::error::notarize-and-staple: $*" >&2; exit 1; }
usage() { echo "::error::notarize-and-staple: $*" >&2; exit 2; }

[ "$#" -eq 1 ] || usage "usage: notarize-and-staple.sh <file.dmg>"
DMG="$1"
case "$DMG" in *.dmg) ;; *) usage "only a .dmg can be notarised and stapled here" ;; esac
[ -f "$DMG" ] || usage "file not found: $DMG"

KP="${KSTEP_NOTARY_KEY_PATH:-}"
KI="${KSTEP_NOTARY_KEY_ID:-}"
KS="${KSTEP_NOTARY_ISSUER_ID:-}"
PROFILE="${KSTEP_NOTARY_PROFILE:-}"
CRED=()
if [ -n "$KP$KI$KS" ]; then
  [ -n "$KP" ] && [ -n "$KI" ] && [ -n "$KS" ] || usage "KSTEP_NOTARY_KEY_PATH, _KEY_ID and _ISSUER_ID must be set together"
  [ -f "$KP" ] || usage "the notary key file does not exist"
  CRED=(--key "$KP" --key-id "$KI" --issuer "$KS")
elif [ -n "$PROFILE" ]; then
  CRED=(--keychain-profile "$PROFILE")
else
  usage "no notary credentials: set the three KSTEP_NOTARY_KEY_* variables (CI) or KSTEP_NOTARY_PROFILE (local)"
fi

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
echo "notarize-and-staple: submitting $(basename -- "$DMG") (this can take several minutes)"
set +e
xcrun notarytool submit "$DMG" "${CRED[@]}" --wait --timeout 45m --output-format json >"$TMP/result.json" 2>"$TMP/err"
RC=$?
set -e
[ -s "$TMP/result.json" ] || { head -5 "$TMP/err" >&2; die "notarytool returned nothing (exit $RC)"; }
read_field() { python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1])).get(sys.argv[2],""))' "$TMP/result.json" "$1"; }
ID="$(read_field id)"
STATUS="$(read_field status)"
echo "notarize-and-staple: submission $ID finished with status: $STATUS"
if [ "$STATUS" != "Accepted" ]; then
  [[ "$ID" =~ ^[0-9a-fA-F-]{36}$ ]] && xcrun notarytool log "$ID" "${CRED[@]}" 2>&1 | head -80 || true
  die "notarisation was not accepted"
fi
xcrun stapler staple "$DMG" >/dev/null || die "stapling failed"
xcrun stapler validate "$DMG" >/dev/null || die "the stapled ticket does not validate"
echo "notarize-and-staple: stapled and validated"
