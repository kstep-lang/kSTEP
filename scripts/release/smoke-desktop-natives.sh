#!/usr/bin/env bash
# Headless geometry smoke test of kSTEP.app with bundled natives (ADR-0154): the bundled runtime, the jars and the
# Frameworks directory of the app, an empty environment (no PATH to Homebrew, no DYLD_*), and lsof as the proof that
# every library mapped by the JVM comes from the app or from the system.
# Usage: smoke-desktop-natives.sh <kSTEP.app> [--replacement-test]
# --replacement-test: on a copy of the app, replace a bundled library, re-sign as documented and run the smoke test.
# Only on GitHub Actions (CI=true and GITHUB_ACTIONS=true) the Homebrew kegs are hidden while the test runs; on any
# other machine nothing outside a temp directory is changed.
# Exit: 0 ok, 1 failure, 2 usage error.
set -euo pipefail

usage() { echo "::error::smoke-desktop-natives: $*" >&2; exit 2; }
fail() { echo "::error::smoke-desktop-natives: $*" >&2; exit 1; }
[ "$#" -ge 1 ] && [ "$#" -le 2 ] || usage "usage: smoke-desktop-natives.sh <kSTEP.app> [--replacement-test]"
APP="$1"
REPLACE=0
if [ "$#" -eq 2 ]; then [ "$2" = "--replacement-test" ] || usage "unknown option: $2"; REPLACE=1; fi
[ -d "$APP/Contents/Frameworks" ] || usage "not an app with bundled natives: $APP"
APP="$(cd "$APP" && pwd -P)"
LIMIT="${KSTEP_SMOKE_TIMEOUT_SECONDS:-120}"

TMP="$(cd "$(mktemp -d)" && pwd -P)"
HIDDEN=()
JVM=""
cleanup() {
  [ -z "$JVM" ] || kill -9 "$JVM" 2>/dev/null || true
  for d in "${HIDDEN[@]+"${HIDDEN[@]}"}"; do mv "$d.kstep-hidden" "$d" || echo "::error::smoke-desktop-natives: could not restore $d" >&2; done
  rm -rf "$TMP"
}
trap cleanup EXIT

if [ "$REPLACE" -eq 1 ]; then
  ditto "$APP" "$TMP/kSTEP.app"
  APP="$TMP/kSTEP.app"
  lib="$(ls "$APP"/Contents/Frameworks/libTKernel.*.dylib 2>/dev/null | head -n 1)"
  [ -f "$lib" ] || fail "no libTKernel.*.dylib to replace"
  cp "$lib" "$lib.new"
  mv "$lib.new" "$lib"
  # exactly the documented steps (docs/building.adoc, "Replacing a bundled library")
  xattr -cr "$APP"
  codesign --force --deep --sign - "$APP" 2>"$TMP/resign.err" || { cat "$TMP/resign.err" >&2; fail "re-signing failed"; }
  echo "replacement test: $(basename "$lib") replaced, app re-signed ad hoc"
fi

if [ "${CI:-}" = "true" ] && [ "${GITHUB_ACTIONS:-}" = "true" ]; then
  CELLAR="$(brew --prefix)/Cellar"
  for f in opencascade tbb freetype libpng brotli; do
    d="$CELLAR/$f"
    [ -d "$d" ] || continue
    mv "$d" "$d.kstep-hidden"
    HIDDEN+=("$d")
  done
  echo "Homebrew kegs hidden for the smoke test: ${#HIDDEN[@]}"
fi

OPTION="$(grep -o -- '-Dkstep\.native\.bundle\.dir=.*' "$APP/Contents/app/kSTEP.cfg" | head -1)" || fail "kSTEP.cfg does not set kstep.native.bundle.dir"
OPTION="${OPTION//\$APPDIR/$APP/Contents/app}"

mkdir "$TMP/home" "$TMP/work"
mkfifo "$TMP/stdin"
(
  cd "$TMP/work"
  exec env -i PATH=/usr/bin:/bin HOME="$TMP/home" "$APP/Contents/runtime/Contents/Home/bin/java" \
    -Djava.awt.headless=true "$OPTION" -cp "$APP/Contents/app/*" dev.kstep.desktop.packaging.NativeSmoke "$TMP/work"
) < "$TMP/stdin" > "$TMP/out" 2> "$TMP/err" &
JVM=$!
exec 3> "$TMP/stdin"

report() { sed 's/^/smoke: /' "$TMP/out"; sed 's/^/smoke(stderr): /' "$TMP/err" | tail -30; }
waited=0
until grep -q '^READY ' "$TMP/out" 2>/dev/null; do
  kill -0 "$JVM" 2>/dev/null || { report; fail "the JVM ended before the checks were done"; }
  [ "$waited" -lt $((LIMIT * 2)) ] || { report; fail "timeout after ${LIMIT}s"; }
  sleep 0.5
  waited=$((waited + 1))
done

# Load path proof: every mapped library is from the app or from the system.
lsof -p "$JVM" -Fn 2>/dev/null | sed -n 's/^n//p' | grep -E '\.(dylib|jnilib)$' | sort -u > "$TMP/mapped" || true
FOREIGN=""
while IFS= read -r p; do
  case "$p" in
    "$APP"/Contents/* | /usr/lib/* | /System/*) ;;
    *) FOREIGN="$FOREIGN $p" ;;
  esac
done < "$TMP/mapped"
[ -z "$FOREIGN" ] || fail "libraries loaded from outside the app:$FOREIGN"
TKERNEL="$(basename "$(ls "$APP"/Contents/Frameworks/libTKernel.*.dylib 2>/dev/null | head -n 1)")"
[ "$TKERNEL" != "." ] && [ -n "$TKERNEL" ] || fail "no libTKernel.*.dylib in the app"
for lib in libkstep_occt_bridge.dylib libkstep_planegcs_bridge.dylib "$TKERNEL"; do
  grep -qxF "$APP/Contents/Frameworks/$lib" "$TMP/mapped" || fail "$lib is not mapped from the app (lsof)"
done
echo "mapped from the app: $(grep -c "^$APP/Contents/Frameworks/" "$TMP/mapped") libraries of Contents/Frameworks"

exec 3>&-
waited=0
while kill -0 "$JVM" 2>/dev/null; do
  [ "$waited" -lt 60 ] || fail "the JVM did not end after stdin was closed"
  sleep 0.5
  waited=$((waited + 1))
done
CODE=0
wait "$JVM" || CODE=$?
JVM=""
report
[ "$CODE" -eq 0 ] || fail "the smoke test exited with $CODE"
if grep -qE 'CSF_|Resource Manager' "$TMP/err"; then fail "OCCT reports a missing resource (see stderr above)"; fi
echo "smoke-desktop-natives: OK"
