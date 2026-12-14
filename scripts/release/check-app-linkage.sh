#!/usr/bin/env bash
# Check the native libraries of kSTEP.app built with bundled geometry (ADR-0154): self-contained references, arm64,
# signed, licensed, and no build-machine path in any Mach-O file of the bundle.
# Usage: check-app-linkage.sh <kSTEP.app>
# otool, lipo, codesign and file come from PATH so that the self-test can stub them.
# Exit: 0 ok, 1 violation, 2 usage error. Prints KEY=VALUE lines (minos=, minos_floor=).
set -euo pipefail

usage() { echo "::error::check-app-linkage: $*" >&2; exit 2; }
[ "$#" -eq 1 ] || usage "usage: check-app-linkage.sh <kSTEP.app>"
APP="$1"
[ -d "$APP" ] && [ -f "$APP/Contents/Info.plist" ] || usage "not an app bundle: $APP"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=licence-policy.sh
. "$HERE/licence-policy.sh"
APP="$(cd "$APP" && pwd -P)"
FW="$APP/Contents/Frameworks"
RES="$APP/Contents/Resources/licenses"

BAD=0
violation() { echo "::error::check-app-linkage: $*" >&2; BAD=1; }

load_commands() {
  otool -l "$1" | awk '
    $1 == "cmd" { c = $2 }
    ($1 == "name" || $1 == "path") && c ~ /(DYLIB|RPATH)$/ {
      line = $0; sub(/^[ \t]*(name|path) /, "", line); sub(/ \(offset [0-9]+\)$/, "", line); print c "\t" line
    }'
}
minos_of() {
  otool -l "$1" | awk '/LC_BUILD_VERSION/ { f = 1 } f && $1 == "minos" { print $2; exit }
    /LC_VERSION_MIN_MACOSX/ { g = 1 } g && $1 == "version" { print $2; exit }'
}
version_le() { [ "$(printf '%s\n%s\n' "$1" "$2" | sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1)" = "$2" ]; }

[ -d "$FW" ] && [ ! -L "$FW" ] || { violation "no Contents/Frameworks"; exit 1; }
TSV="$RES/native-licenses.tsv"
[ -f "$TSV" ] || { violation "no Contents/Resources/licenses/native-licenses.tsv"; exit 1; }
for f in THIRD-PARTY-NOTICES.txt SOURCE-OFFER.txt; do [ -s "$RES/$f" ] || violation "missing Contents/Resources/licenses/$f"; done

PLISTBUDDY="$(command -v PlistBuddy || echo /usr/libexec/PlistBuddy)"
FLOOR="$("$PLISTBUDDY" -c 'Print :LSMinimumSystemVersion' "$APP/Contents/Info.plist" 2>/dev/null || true)"
[ -n "$FLOOR" ] || { violation "Info.plist has no LSMinimumSystemVersion"; exit 1; }

# 1. every entry of Frameworks
MAX_MINOS=0
for lib in "$FW"/* "$FW"/.[!.]*; do
  [ -e "$lib" ] || [ -L "$lib" ] || continue
  name="${lib##*/}"
  if [ -L "$lib" ] || [ ! -f "$lib" ]; then violation "$name is not a regular file"; continue; fi
  case "$name" in *.dylib) ;; *) violation "unexpected file in Frameworks: $name"; continue ;; esac
  cmds="$(load_commands "$lib")"
  id=""
  while IFS=$'\t' read -r cmd path; do
    case "$cmd" in
      LC_ID_DYLIB) id="$path" ;;
      LC_RPATH) violation "$name has an LC_RPATH: $path" ;;
      ?*)
        case "$path" in
          /usr/lib/* | /System/Library/*) case "$path" in *..*) violation "$name has a disallowed dependency: $path" ;; esac ;;
          @loader_path/*)
            dep="${path#@loader_path/}"
            case "$dep" in */* | "") violation "$name has a disallowed dependency: $path" ;; *) [ -f "$FW/$dep" ] || violation "$name needs $path, which is not bundled" ;; esac ;;
          *) violation "$name has a disallowed dependency: $path" ;;
        esac ;;
    esac
  done <<<"$cmds"
  [ "$id" = "@loader_path/$name" ] || violation "$name has the install id '$id', expected @loader_path/$name"
  archs="$(lipo -archs "$lib" 2>/dev/null || true)"
  [ "$archs" = "arm64" ] || violation "$name is not arm64 only: ${archs:-unreadable}"
  codesign --verify --strict "$lib" >/dev/null 2>&1 || violation "$name has no valid signature"
  minos="$(minos_of "$lib")"
  if [ -z "$minos" ]; then
    violation "$name records no minimum macOS version"
  else
    version_le "$minos" "$FLOOR" || violation "$name needs macOS $minos, the app declares $FLOOR"
    version_le "$minos" "$MAX_MINOS" || MAX_MINOS="$minos"
  fi
  row="$(awk -F'\t' -v n="$name" '$1 == n { print; exit }' "$TSV")"
  if [ -z "$row" ]; then violation "$name has no licence manifest entry"; continue; fi
  IFS=$'\t' read -r _ _ spdx files <<<"$row"
  [ -n "$spdx" ] && [ -n "$files" ] || { violation "$name has an incomplete licence manifest entry"; continue; }
  if licence_denied "$spdx"; then violation "$name has a licence that must not be bundled: $spdx"; fi
  IFS=';' read -r -a list <<<"$files"
  for f in "${list[@]}"; do
    [[ "$f" =~ ^[A-Za-z0-9._-]+\.txt$ ]] && [ -s "$RES/$f" ] || violation "licence file '$f' of $name is missing"
  done
done

# 2. every Mach-O file of the bundle (runtime included): no build-machine or package-manager path in a load command
FORBIDDEN='(/opt/homebrew|/usr/local|/Cellar/|/Users/|/private/|/home/|/runner/|/tmp/|/var/)'
while IFS= read -r -d '' f; do
  case "$(file -b -- "$f" 2>/dev/null || true)" in *Mach-O*) ;; *) continue ;; esac
  while IFS=$'\t' read -r cmd path; do
    # the install id of a library outside Frameworks is never used to load anything (third-party build paths)
    if [ "$cmd" = LC_ID_DYLIB ] && [ "${f%/*}" != "$FW" ]; then continue; fi
    if [[ "$path" =~ $FORBIDDEN ]]; then violation "${f#"$APP"/} refers to a build-machine path: $path"; fi
  done < <(load_commands "$f")
done < <(find "$APP" -type f -print0)

# 3. the two bridges, only in Frameworks
N=0
while IFS= read -r -d '' b; do
  N=$((N + 1))
  [ "${b%/*}" = "$FW" ] || violation "native bridge outside Contents/Frameworks: ${b#"$APP"/}"
done < <(find "$APP" -name 'libkstep_*_bridge*' -print0)
[ "$N" -eq 2 ] || violation "expected exactly the two bridges, found $N"
for b in libkstep_occt_bridge.dylib libkstep_planegcs_bridge.dylib; do [ -f "$FW/$b" ] || violation "missing Contents/Frameworks/$b"; done

[ "$BAD" -eq 0 ] || exit 1
echo "minos=$MAX_MINOS"
echo "minos_floor=$FLOOR"
echo "check-app-linkage: OK"
