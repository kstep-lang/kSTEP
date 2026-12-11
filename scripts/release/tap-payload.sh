#!/usr/bin/env bash
# Print the repository_dispatch client_payload for the Homebrew tap (ADR-0100) as JSON on stdout.
# Usage: tap-payload.sh <assets-dir> <version> <owner/repo>
# <assets-dir> must hold kstep-<version>-{macos-aarch64,linux-x86-64}-native.zip and their .sha256 files.
# Optional (ADR-0143): when kSTEP-<version>.dmg, its .sha256 and the marker kSTEP-<version>.dmg.notarised are all present and
# consistent, the payload gains a third platform "desktop-macos-aarch64". Without a valid marker (unsigned dmg, older release)
# the payload is byte-identical to the one without a dmg. Only these three fixed names are looked at; the directory is never listed.
# The checksums are recomputed here, never trusted from the .sha256 file alone. All values reach jq
# through --arg, never through string concatenation.
set -euo pipefail

fail() { echo "::error::tap-payload: $*" >&2; exit 1; }
if [ "$#" -ne 3 ]; then
  echo "::error::usage: tap-payload.sh <assets-dir> <version> <owner/repo>" >&2
  exit 2
fi
DIR="$1"
VERSION="$2"
REPO="$3"

VRE='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
[[ "$VERSION" =~ $VRE ]] || { echo "::error::tap-payload: invalid version" >&2; exit 2; }
RRE='^[A-Za-z0-9-]+/[A-Za-z0-9._-]+$'
[[ "$REPO" =~ $RRE ]] || { echo "::error::tap-payload: invalid repository" >&2; exit 2; }
[ -d "$DIR" ] || { echo "::error::tap-payload: $DIR is not a directory" >&2; exit 2; }
command -v jq >/dev/null 2>&1 || { echo "::error::tap-payload: jq not available" >&2; exit 2; }

if command -v sha256sum >/dev/null 2>&1; then SUM=(sha256sum); elif command -v shasum >/dev/null 2>&1; then SUM=(shasum -a 256); else
  echo "::error::neither sha256sum nor shasum found" >&2; exit 2
fi

for platform in macos-aarch64 linux-x86-64; do
  name="kstep-$VERSION-$platform-native.zip"
  [ -f "$DIR/$name" ] || fail "missing $name"
  [ -f "$DIR/$name.sha256" ] || fail "missing $name.sha256"
  line="$(cat "$DIR/$name.sha256")"
  [[ "$line" =~ ^([0-9a-f]{64})\ \ (.+)$ ]] || fail "$name.sha256 is not '<64 hex>  <file name>'"
  [ "${BASH_REMATCH[2]}" = "$name" ] || fail "$name.sha256 names another file"
  declared="${BASH_REMATCH[1]}"
  actual="$("${SUM[@]}" "$DIR/$name" | cut -d' ' -f1)"
  [ "$declared" = "$actual" ] || fail "$name does not match its .sha256 (declared $declared, actual $actual)"
  url="https://github.com/$REPO/releases/download/v$VERSION/$name"
  case "$platform" in
    macos-aarch64) MAC_SHA="$actual"; MAC_URL="$url" ;;
    linux-x86-64) LIN_SHA="$actual"; LIN_URL="$url" ;;
  esac
done

DMG_URL=""; DMG_SHA=""
desktop_entry() {
  local d="kSTEP-$VERSION.dmg" f line declared actual size mline
  local s="$d.sha256" m="$d.notarised"
  for f in "$d" "$s" "$m"; do
    [ ! -L "$DIR/$f" ] || fail "$f is a symbolic link"
    if [ -e "$DIR/$f" ] && [ ! -f "$DIR/$f" ]; then fail "$f is not a regular file"; fi
  done
  if [ ! -e "$DIR/$d" ]; then
    if [ -e "$DIR/$m" ]; then echo "::warning::tap-payload: $m without $d; no desktop entry" >&2; fi
    return 0
  fi
  [ -e "$DIR/$s" ] || fail "$d is present but $s is missing"
  line="$(cat "$DIR/$s")"
  [[ "$line" =~ ^([0-9a-f]{64})\ \ (.+)$ ]] || fail "$s is not '<64 hex>  <file name>'"
  [ "${BASH_REMATCH[2]}" = "$d" ] || fail "$s names another file"
  declared="${BASH_REMATCH[1]}"
  actual="$("${SUM[@]}" "$DIR/$d" | cut -d' ' -f1)"
  [ "$declared" = "$actual" ] || fail "$d does not match its .sha256 (declared $declared, actual $actual)"
  if [ ! -e "$DIR/$m" ]; then
    echo "::notice::tap-payload: $d has no notarised marker (unsigned or pre-ADR-0143); no desktop entry" >&2
    return 0
  fi
  size="$(wc -c < "$DIR/$m")"; size="${size// /}"
  if [ "$size" -gt 200 ]; then
    echo "::warning::tap-payload: $m is too large; no desktop entry" >&2
    return 0
  fi
  mline="$(cat "$DIR/$m")"
  if [[ "$mline" =~ ^([0-9a-f]{64})\ \ (.+)$ ]] && [ "${BASH_REMATCH[2]}" = "$d" ] && [ "${BASH_REMATCH[1]}" = "$actual" ]; then
    DMG_URL="https://github.com/$REPO/releases/download/v$VERSION/$d"
    DMG_SHA="$actual"
  else
    echo "::warning::tap-payload: $m marker does not match the dmg (stale or foreign); no desktop entry" >&2
  fi
}
desktop_entry

if [ -z "$DMG_SHA" ]; then
  jq -n --arg v "$VERSION" \
    --arg mu "$MAC_URL" --arg ms "$MAC_SHA" --arg lu "$LIN_URL" --arg ls "$LIN_SHA" \
    '{version:$v, platforms:{"macos-aarch64":{url:$mu,sha256:$ms},"linux-x86-64":{url:$lu,sha256:$ls}}}'
else
  jq -n --arg v "$VERSION" \
    --arg mu "$MAC_URL" --arg ms "$MAC_SHA" --arg lu "$LIN_URL" --arg ls "$LIN_SHA" \
    --arg du "$DMG_URL" --arg ds "$DMG_SHA" \
    '{version:$v, platforms:{"macos-aarch64":{url:$mu,sha256:$ms},"linux-x86-64":{url:$lu,sha256:$ls},"desktop-macos-aarch64":{url:$du,sha256:$ds}}}'
fi
