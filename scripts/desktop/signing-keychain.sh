#!/usr/bin/env bash
# Temporary signing keychain and notary key for the CI jobs that sign the desktop dmg (ADR-0142).
# Usage: signing-keychain.sh setup | cleanup
#
# setup:   creates a keychain at $KSTEP_SIGN_KEYCHAIN, imports the Developer ID certificate, allows codesign to use it
#          without a prompt, puts the keychain on the search list (the previous list is saved) and writes the notary API key
#          to $KSTEP_NOTARY_KEY_PATH.
#          Needs: KSTEP_P12_B64, KSTEP_P12_PASSWORD, KSTEP_KEYCHAIN_PASSWORD, KSTEP_P8_B64, KSTEP_SIGN_KEYCHAIN,
#                 KSTEP_NOTARY_KEY_PATH and RUNNER_TEMP.
# cleanup: idempotent, always exits 0; removes the keychain, restores the search list, deletes every key file. Run it with
#          `if: always()`, also when setup never ran or failed half way.
# Nothing here prints a secret value or runs under `set -x`; missing variables are reported by NAME only.
set -euo pipefail
umask 077

usage() { echo "::error::signing-keychain: $*" >&2; exit 2; }
die() { echo "::error::signing-keychain: $*" >&2; exit 1; }

MODE="${1:-}"
[ "$#" -eq 1 ] || usage "usage: signing-keychain.sh setup|cleanup"
TEMP_DIR="${RUNNER_TEMP:-}"
[ -n "$TEMP_DIR" ] || usage "RUNNER_TEMP is not set"
ORIG="$TEMP_DIR/kstep-keychains.orig"
P12="$TEMP_DIR/kstep-cert.p12"

case "$MODE" in
  setup)
    for v in KSTEP_P12_B64 KSTEP_P12_PASSWORD KSTEP_KEYCHAIN_PASSWORD KSTEP_P8_B64 KSTEP_SIGN_KEYCHAIN KSTEP_NOTARY_KEY_PATH; do
      [ -n "${!v:-}" ] || usage "required variable $v is empty or unset"
    done
    KC="$KSTEP_SIGN_KEYCHAIN"
    security list-keychains -d user | tr -d '"' | sed 's/^[[:space:]]*//' > "$ORIG"
    security create-keychain -p "$KSTEP_KEYCHAIN_PASSWORD" "$KC"
    security set-keychain-settings -lut 21600 "$KC"
    security unlock-keychain -p "$KSTEP_KEYCHAIN_PASSWORD" "$KC"
    printf '%s' "$KSTEP_P12_B64" | base64 --decode > "$P12"
    security import "$P12" -k "$KC" -P "$KSTEP_P12_PASSWORD" -T /usr/bin/codesign -T /usr/bin/security >/dev/null
    rm -f "$P12"
    # Without this, codesign waits for a keychain prompt nobody can answer on a headless runner. The output is noisy: dropped.
    security set-key-partition-list -S apple-tool:,apple:,codesign: -s -k "$KSTEP_KEYCHAIN_PASSWORD" "$KC" >/dev/null 2>&1
    EXISTING=()
    while IFS= read -r line; do [ -z "$line" ] || EXISTING+=("$line"); done < "$ORIG"
    security list-keychains -d user -s "$KC" "${EXISTING[@]+"${EXISTING[@]}"}"
    mkdir -p "$(dirname -- "$KSTEP_NOTARY_KEY_PATH")"
    printf '%s' "$KSTEP_P8_B64" | base64 --decode > "$KSTEP_NOTARY_KEY_PATH"
    COUNT="$(security find-identity -v -p codesigning "$KC" | grep -c 'Developer ID Application' || true)"
    [ "$COUNT" = "1" ] || die "expected exactly one Developer ID Application identity in the keychain, found $COUNT"
    echo "signing-keychain: ready (1 identity)"
    ;;
  cleanup)
    WARN=0
    KC="${KSTEP_SIGN_KEYCHAIN:-}"
    if [ -n "$KC" ] && [ -e "$KC" ]; then
      security delete-keychain "$KC" >/dev/null 2>&1 || { echo "::warning::could not delete the signing keychain" >&2; WARN=1; }
    fi
    if [ -f "$ORIG" ]; then
      EXISTING=()
      while IFS= read -r line; do [ -z "$line" ] || EXISTING+=("$line"); done < "$ORIG"
      if [ "${#EXISTING[@]}" -gt 0 ]; then
        security list-keychains -d user -s "${EXISTING[@]}" >/dev/null 2>&1 || { echo "::warning::could not restore the keychain search list" >&2; WARN=1; }
      fi
      rm -f "$ORIG"
    fi
    rm -f "$P12"
    if [ -n "${KSTEP_NOTARY_KEY_PATH:-}" ]; then
      rm -f "$KSTEP_NOTARY_KEY_PATH"
      rmdir "$(dirname -- "$KSTEP_NOTARY_KEY_PATH")" 2>/dev/null || true
    fi
    [ "$WARN" -eq 0 ] || echo "::warning::cleanup finished with warnings" >&2
    echo "signing-keychain: cleaned up"
    ;;
  *) usage "unknown mode: $MODE" ;;
esac
