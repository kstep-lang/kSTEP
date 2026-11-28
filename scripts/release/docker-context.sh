#!/usr/bin/env bash
# Build the Docker build context for the kSTEP container image (ADR-0101) from the release zip(s).
# Usage: docker-context.sh <kstep-cli-VERSION.zip> <version> <outdir> [<kstep-VERSION-linux-x86-64-native.zip>]
# The context is NOT the repository: outdir/kstep/ holds the unpacked JVM-only distribution and, if a native zip is
# given, outdir/kstep-native/ the unpacked native archive (target occt) and outdir/kstep-doc/ the licence material
# for /usr/share/doc/kstep (source offer from occt-source-offer.txt, LICENSE and NOTICE; ADR-0103). The zips are validated first
# (layout, zip slip, symlinks, size, native libraries, licence files); nothing is executed.
# Exit 0 ok, 1 validation failure, 2 usage error.
set -euo pipefail

usage() { echo "::error::usage: docker-context.sh <kstep-cli-VERSION.zip> <version> <outdir> [<native-zip>]" >&2; exit 2; }
[ "$#" -ge 3 ] && [ "$#" -le 4 ] || usage
ZIP="$1"
VERSION="$2"
OUT="$3"
NZIP="${4:-}"

fail() { echo "::error::docker-context: $*" >&2; exit 1; }
RE='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
[[ "$VERSION" =~ $RE ]] || fail "invalid version [$VERSION]"
command -v unzip >/dev/null 2>&1 || fail "unzip not available"
MAX_BYTES=$((600 * 1024 * 1024))

# check_zip <zip> <expected-file-name> <expected-root> <native-allowed 0|1>
check_zip() {
  local zip="$1" name="$2" root="$3" native="$4"
  [ -f "$zip" ] || fail "$zip not found"
  [ "$(basename "$zip")" = "$name" ] || fail "unexpected file name $(basename "$zip"), expected $name"
  local list entry
  list="$(unzip -Z1 "$zip")" || fail "$zip is not a readable zip"
  while IFS= read -r entry; do
    case "$entry" in
      "$root"/*) ;;
      *) fail "entry outside $root/: $entry" ;;
    esac
    case "$entry" in
      /*|*..*|*\\*) fail "unsafe path in zip: $entry" ;;
    esac
  done <<<"$list"
  if unzip -Z "$zip" | grep -qE '^l'; then fail "$zip contains symbolic links"; fi
  local total
  total="$(unzip -Zt "$zip" | awk '{print $3}')"
  [[ "$total" =~ ^[0-9]+$ ]] || fail "cannot read the unpacked size of $zip"
  [ "$total" -le "$MAX_BYTES" ] || fail "$zip unpacks to $total bytes (limit $MAX_BYTES)"
  printf '%s\n' "$list" | grep -qxF "$root/LICENSE" || fail "$zip lacks $root/LICENSE"
  printf '%s\n' "$list" | grep -qxF "$root/NOTICE" || fail "$zip lacks $root/NOTICE"
  local libs
  libs="$(printf '%s\n' "$list" | grep -E '\.(so|dylib|dll)(\.|$)' || true)"
  if [ "$native" = 0 ]; then
    [ -z "$libs" ] || fail "native libraries in the JVM-only zip: $libs"
  else
    local bad
    bad="$(printf '%s\n' "$libs" | grep -vE "^$root/lib/native/linux-x86-64/lib(kstep_occt_bridge|kstep_planegcs_bridge)\.so$" | grep -v '^$' || true)"
    [ -z "$bad" ] || fail "unexpected native libraries in the native zip (no libTK*, only the two bridges): $bad"
    printf '%s\n' "$list" | grep -qxF "$root/bin/kstep" || fail "$zip lacks $root/bin/kstep"
  fi
}

ROOT="kstep-cli-$VERSION"
check_zip "$ZIP" "kstep-cli-$VERSION.zip" "$ROOT" 0
printf '%s\n' "$(unzip -Z1 "$ZIP")" | grep -qxF "$ROOT/bin/kstep-cli" || fail "$ZIP lacks $ROOT/bin/kstep-cli"

NROOT="kstep-$VERSION-linux-x86-64-native"
if [ -n "$NZIP" ]; then
  check_zip "$NZIP" "kstep-$VERSION-linux-x86-64-native.zip" "$NROOT" 1
fi

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OFFER="$HERE/occt-source-offer.txt"
if [ -n "$NZIP" ] && [ ! -f "$OFFER" ]; then fail "source offer template $OFFER not found"; fi

if [ -e "$OUT" ] && [ -n "$(ls -A "$OUT" 2>/dev/null)" ]; then fail "outdir $OUT exists and is not empty"; fi
mkdir -p "$OUT"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
unzip -q "$ZIP" -d "$TMP/jvm"
mv "$TMP/jvm/$ROOT" "$OUT/kstep"
chmod 755 "$OUT/kstep/bin/kstep-cli"
if [ -n "$NZIP" ]; then
  unzip -q "$NZIP" -d "$TMP/native"
  mv "$TMP/native/$NROOT" "$OUT/kstep-native"
  chmod 755 "$OUT/kstep-native/bin/kstep"
  mkdir "$OUT/kstep-doc"
  sed "s/@VERSION@/$VERSION/g" "$OFFER" > "$OUT/kstep-doc/SOURCE-OFFER.txt"
  cp "$OUT/kstep-native/LICENSE" "$OUT/kstep-native/NOTICE" "$OUT/kstep-doc/"
fi
echo "OK: docker context in $OUT (kstep/${NZIP:+, kstep-native/, kstep-doc/})"
