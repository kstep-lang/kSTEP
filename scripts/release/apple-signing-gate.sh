#!/usr/bin/env bash
# Decide whether the desktop dmg is signed (ADR-0142). Gets only PRESENCE flags, never a secret value:
#   HAS_P12 HAS_P12_PW HAS_KC_PW HAS_IDENTITY HAS_P8 HAS_KEY_ID HAS_ISSUER HAS_TEAM, each exactly "true" or "false".
# all true  -> has_sign=true
# all false -> has_sign=false (notice): an unsigned dmg is the documented fallback
# mixed     -> error naming the missing secrets, exit 1: a half configuration must never ship an unsigned dmg unnoticed
# Writes has_sign=... to $GITHUB_OUTPUT (stdout when unset). Exit codes: 0, 1 (mixed), 2 (bad flag).
set -euo pipefail

declare -a NAMES=(HAS_P12:APPLE_CERTIFICATE_P12_BASE64 HAS_P12_PW:APPLE_CERTIFICATE_PASSWORD HAS_KC_PW:KEYCHAIN_PASSWORD
  HAS_IDENTITY:APPLE_SIGN_IDENTITY HAS_P8:APPLE_API_KEY_P8_BASE64 HAS_KEY_ID:APPLE_API_KEY_ID HAS_ISSUER:APPLE_API_ISSUER_ID
  HAS_TEAM:APPLE_TEAM_ID)
SET=0
MISSING=()
for pair in "${NAMES[@]}"; do
  var="${pair%%:*}"
  secret="${pair#*:}"
  val="${!var-}"
  case "$val" in
    true) SET=$((SET + 1)) ;;
    false) MISSING+=("$secret") ;;
    *) echo "::error::apple-signing-gate: $var must be exactly true or false" >&2; exit 2 ;;
  esac
done
OUT="${GITHUB_OUTPUT:-/dev/stdout}"
if [ "$SET" -eq "${#NAMES[@]}" ]; then
  echo "has_sign=true" >> "$OUT"
elif [ "$SET" -eq 0 ]; then
  echo "::notice::Apple signing secrets not set — the desktop dmg is unsigned (ADR-0142)."
  echo "has_sign=false" >> "$OUT"
else
  echo "::error::apple-signing-gate: the Apple signing secrets are only partly set; missing: ${MISSING[*]}. Set all of them or none." >&2
  exit 1
fi
