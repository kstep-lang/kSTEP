#!/usr/bin/env bash
# Sign the kSTEP desktop app image from the inside out (ADR-0142).
# Usage: sign-desktop-app.sh <kSTEP.app> <entitlements.plist>
# Environment:
#   KSTEP_SIGN_IDENTITY   empty: unsigned build (notice, exit 0, codesign is never called);
#                         "-": ad-hoc Hardened Runtime (local test mode, no timestamp);
#                         anything else: a Developer ID Application identity (secure timestamp).
#   KSTEP_SIGN_KEYCHAIN   optional keychain file handed to codesign (--keychain).
#   KSTEP_SIGN_TEAM_ID    optional: with a Developer ID identity, every signature must carry this team.
# Exit codes: 0 ok, 1 signing/verification failed, 2 wrong usage.
#
# What it does, in order:
#  1. Mach-O files inside jars (Skiko, JNA, jansi): non-arm64 ones are removed (the app is arm64-only, ADR-0026; old thin
#     builds would also fail notarisation), arm64 ones are signed and written back. A SIGNED jar that would have to change
#     is a hard error (its signature would break).
#  2. Every loose Mach-O in the bundle is found by content (not by extension) and signed, deepest first. Executables get
#     the entitlements, libraries do not. The dylibs of Contents/Frameworks (bundled natives, ADR-0154) are loose Mach-O
#     files of this step: signed without entitlements, no Library Validation exception.
#  3. Contents/runtime is signed as a nested bundle, then the app itself (never with --deep).
#  4. The result is verified (codesign --verify --deep --strict, Hardened Runtime flag, team, JIT entitlement).
# No secret is read or printed here: the identity is a name, the keychain is a path.
set -euo pipefail

die() { echo "::error::sign-desktop-app: $*" >&2; exit 1; }
usage() { echo "::error::sign-desktop-app: $*" >&2; exit 2; }

[ "$#" -eq 2 ] || usage "usage: sign-desktop-app.sh <kSTEP.app> <entitlements.plist>"
APP_IN="$1"
ENT_IN="$2"
[ -d "$APP_IN" ] && [ ! -L "$APP_IN" ] || usage "not a directory (or a symlink): $APP_IN"
case "$APP_IN" in *.app|*.app/) ;; *) usage "not a .app bundle: $APP_IN" ;; esac
[ -f "$ENT_IN" ] || usage "entitlements file not found: $ENT_IN"
APP="$(cd -- "$APP_IN" && pwd -P)"
ENT="$(cd -- "$(dirname -- "$ENT_IN")" && pwd -P)/$(basename -- "$ENT_IN")"

IDENT="${KSTEP_SIGN_IDENTITY:-}"
if [ -z "$IDENT" ]; then
  echo "::notice::KSTEP_SIGN_IDENTITY is empty: unsigned build, nothing signed (ADR-0142)."
  exit 0
fi
KEYCHAIN="${KSTEP_SIGN_KEYCHAIN:-}"
TEAM="${KSTEP_SIGN_TEAM_ID:-}"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

if [ "$IDENT" = "-" ]; then
  # Ad-hoc signatures carry no team id, so Library Validation would reject every dylib of the Hardened-Runtime java. For
  # this LOCAL test mode only, the entitlements get disable-library-validation; a Developer ID build never does (ADR-0142).
  python3 -I - "$ENT" "$TMP/entitlements-adhoc.plist" <<'PY' || usage "cannot read the entitlements as a plist"
import plistlib, sys
with open(sys.argv[1], "rb") as f:
    d = plistlib.load(f)
d["com.apple.security.cs.disable-library-validation"] = True
with open(sys.argv[2], "wb") as f:
    plistlib.dump(d, f)
PY
  ENT="$TMP/entitlements-adhoc.plist"
  echo "::notice::ad-hoc test mode: disable-library-validation added to the entitlements (never for Developer ID)."
fi

is_macho() { # <file>
  case "$(file -b -- "$1" 2>/dev/null || true)" in *Mach-O*) return 0 ;; *) return 1 ;; esac
}
is_macho_executable() { # <file>
  case "$(file -b -- "$1" 2>/dev/null || true)" in *Mach-O*executable*) return 0 ;; *) return 1 ;; esac
}
has_arm64() { # <file>: does the Mach-O carry an arm64 slice?
  local archs
  archs="$(lipo -archs "$1" 2>/dev/null)" || die "lipo could not read the architectures of an embedded Mach-O"
  case " $archs " in *" arm64 "*) return 0 ;; *) return 1 ;; esac
}

sign_one() { # <path> [entitlements]
  local path="$1" ent="${2:-}" args
  args=(--force --sign "$IDENT" --options runtime)
  if [ "$IDENT" = "-" ]; then args+=(--timestamp=none); else args+=(--timestamp); fi
  [ -z "$KEYCHAIN" ] || args+=(--keychain "$KEYCHAIN")
  [ -z "$ent" ] || args+=(--entitlements "$ent")
  codesign "${args[@]}" "$path" >/dev/null 2>"$TMP/codesign.err" \
    || { head -5 "$TMP/codesign.err" >&2; die "codesign failed on ${path#"$APP"/}"; }
}

# --- 0. symlinks must stay inside the bundle ---------------------------------------------------------------------------
while IFS= read -r -d '' link; do
  python3 -I - "$APP" "$link" <<'PY' || die "symlink leaves the bundle: ${link#"$APP"/}"
import os, sys
app, link = sys.argv[1], sys.argv[2]
real = os.path.realpath(link)
sys.exit(0 if real == app or real.startswith(app + os.sep) else 1)
PY
done < <(find "$APP" -type l -print0)

# --- 1. Mach-O inside jars -----------------------------------------------------------------------------------------------
JAR_SIGNED=0
JAR_REMOVED=0
NAME_RE='^[A-Za-z0-9_][A-Za-z0-9._/+-]*$'

process_jar() { # <jar>
  local jar="$1" entries entry work n=0 sign_list=() remove_list=() i
  entries="$(unzip -Z1 -- "$jar" 2>/dev/null)" || die "cannot list $(basename -- "$jar")"
  work="$(mktemp -d "$TMP/jar.XXXXXX")"
  while IFS= read -r entry; do
    [ -n "$entry" ] || continue
    case "$entry" in */) continue ;; esac
    local base="${entry##*/}" cand=0
    case "$entry" in
      *.dylib|*.jnilib|*.so) cand=1 ;;
      */darwin*/*|darwin*/*|*/Mac/*|Mac/*) case "$base" in *.*) ;; *) cand=1 ;; esac ;;
    esac
    [ "$cand" -eq 1 ] || continue
    if ! [[ "$entry" =~ $NAME_RE ]] || [[ "$entry" == *..* ]] || [[ "$entry" == /* ]]; then
      die "suspicious entry name in $(basename -- "$jar"): refusing to extract"
    fi
    mkdir -p -- "$work/x/$(dirname -- "$entry")"
    unzip -p -- "$jar" "$entry" > "$work/x/$entry" 2>/dev/null || die "cannot extract $entry from $(basename -- "$jar")"
    is_macho "$work/x/$entry" || continue
    if has_arm64 "$work/x/$entry"; then sign_list+=("$entry"); else remove_list+=("$entry"); fi
  done <<<"$entries"
  [ "${#sign_list[@]}" -gt 0 ] || [ "${#remove_list[@]}" -gt 0 ] || return 0
  if grep -qE '^META-INF/[^/]+\.(SF|RSA|EC|DSA)$' <<<"$entries"; then
    die "$(basename -- "$jar") is a signed jar with embedded Mach-O files: changing it would break its signature"
  fi
  for i in "${remove_list[@]+"${remove_list[@]}"}"; do
    zip -q -d "$jar" "$i" >/dev/null || die "could not remove $i from $(basename -- "$jar")"
    JAR_REMOVED=$((JAR_REMOVED + 1))
  done
  for i in "${sign_list[@]+"${sign_list[@]}"}"; do
    sign_one "$work/x/$i"
    ( cd -- "$work/x" && zip -q "$jar" "$i" ) || die "could not write $i back into $(basename -- "$jar")"
    # Round trip: what is in the jar now must verify.
    mkdir -p -- "$work/v/$(dirname -- "$i")"
    unzip -p -- "$jar" "$i" > "$work/v/$i"
    codesign --verify --strict "$work/v/$i" >/dev/null 2>&1 || die "re-extracted $i does not verify"
    JAR_SIGNED=$((JAR_SIGNED + 1))
    n=$((n + 1))
  done
}

while IFS= read -r -d '' jar; do
  process_jar "$jar"
done < <(find "$APP/Contents/app" "$APP/Contents/kstep-worker" -type f -name '*.jar' -print0 2>/dev/null)

# --- 2. loose Mach-O, deepest first ----------------------------------------------------------------------------------------
LOOSE=()
while IFS= read -r -d '' f; do
  is_macho "$f" && LOOSE+=("$f")
done < <(find "$APP" -type f -print0)

depth_of() { local s="${1//[!\/]/}"; echo "${#s}"; }
MAXD=0
for f in "${LOOSE[@]+"${LOOSE[@]}"}"; do
  d="$(depth_of "$f")"
  [ "$d" -le "$MAXD" ] || MAXD="$d"
done
SIGNED_LOOSE=0
d="$MAXD"
while [ "$d" -ge 0 ]; do
  for f in "${LOOSE[@]+"${LOOSE[@]}"}"; do
    [ "$(depth_of "$f")" -eq "$d" ] || continue
    if is_macho_executable "$f"; then sign_one "$f" "$ENT"; else sign_one "$f"; fi
    SIGNED_LOOSE=$((SIGNED_LOOSE + 1))
  done
  d=$((d - 1))
done

# --- 3. nested runtime bundle, then the app ------------------------------------------------------------------------------------
if [ -d "$APP/Contents/runtime" ]; then sign_one "$APP/Contents/runtime"; fi
sign_one "$APP" "$ENT"

# --- 4. verification -----------------------------------------------------------------------------------------------------------
codesign --verify --deep --strict --verbose=2 "$APP" 2>"$TMP/verify.err" || { head -10 "$TMP/verify.err" >&2; die "codesign --verify --deep --strict failed"; }
check_flags() { # <path>
  local info
  info="$(codesign -dv "$1" 2>&1)" || die "codesign -dv failed on ${1#"$APP"/}"
  grep -qE '^CodeDirectory .*flags=0x[0-9a-f]+\(([a-z,]*,)?runtime(,[a-z,]*)?\)' <<<"$info" \
    || die "no Hardened Runtime flag on ${1#"$APP"/}"
  if [ "$IDENT" != "-" ] && [ -n "$TEAM" ]; then
    grep -qxF "TeamIdentifier=$TEAM" <<<"$info" || die "wrong team on ${1#"$APP"/}"
  fi
}
for f in "${LOOSE[@]+"${LOOSE[@]}"}"; do check_flags "$f"; done
check_flags "$APP"
check_flags "$APP/Contents/runtime"
for e in "$APP/Contents/MacOS/kSTEP" "$APP/Contents/runtime/Contents/Home/bin/java"; do
  [ -f "$e" ] || continue
  ents="$(codesign -d --entitlements :- "$e" 2>/dev/null || true)"
  grep -q 'allow-jit' <<<"$ents" || die "no allow-jit entitlement on ${e#"$APP"/}"
done

echo "sign-desktop-app: OK (jar entries signed: $JAR_SIGNED, non-arm64 jar entries removed: $JAR_REMOVED, loose Mach-O signed: $SIGNED_LOOSE)"
