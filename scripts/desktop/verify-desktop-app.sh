#!/usr/bin/env bash
# Verify the macOS app image of the kSTEP desktop and smoke-test its worker (ADR-0082, ADR-0142).
# Usage: verify-desktop-app.sh [MODE] [--natives] [--] <kSTEP.app> [fixture]
# --natives (ADR-0154): the app bundles the OCCT and PlaneGCS bridges in Contents/Frameworks. Without it the app must be
# JVM-only, as before (the default also holds for rebuilds of older tags with newer tooling).
# MODE (default: none, the lenient check of the unsigned jpackage image, as before):
#   --unsigned                  the signature must be ad hoc
#   --adhoc-hardened            local test of sign-desktop-app.sh with KSTEP_SIGN_IDENTITY=-: Hardened Runtime everywhere
#   --signed-no-notary <TEAM>   Developer ID signature of team <TEAM>, Hardened Runtime everywhere, no Gatekeeper check
#   --signed <TEAM>             as above, plus Gatekeeper must accept the app as "Notarized Developer ID"
# Checks the bundle layout, that the app carries no native bridge (or, with --natives, exactly the bundled ones, checked by
# scripts/release/check-app-linkage.sh and smoke-desktop-natives.sh) and no Compose in the worker, the code signature, and runs
# one worker with the BUNDLED java and the packaged class path (under Hardened Runtime this proves the JIT entitlements).
set -euo pipefail

MODE=none
TEAM=""
NATIVES=0
while [ "$#" -gt 0 ]; do
  case "$1" in
    --natives) NATIVES=1; shift ;;
    --unsigned) MODE=unsigned; shift ;;
    --adhoc-hardened) MODE=adhoc-hardened; shift ;;
    --signed|--signed-no-notary)
      [ "$#" -ge 2 ] || { echo "::error::$1 needs a team id" >&2; exit 2; }
      MODE="${1#--}"; TEAM="$2"
      [[ "$TEAM" =~ ^[A-Z0-9]{10}$ ]] || { echo "::error::invalid team id" >&2; exit 2; }
      shift 2 ;;
    --) shift; break ;;
    -*) echo "::error::unknown option: $1" >&2; exit 2 ;;
    *) break ;;
  esac
done
if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
  echo "::error::usage: verify-desktop-app.sh [MODE] [--natives] [--] <kSTEP.app> [fixture]" >&2
  exit 2
fi
APP="$1"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FIXTURE="${2:-$HERE/../../kstep-tests/src/test/resources/hello-assembly.kstep.kts}"

fail() { echo "::error::verify-desktop-app: $*" >&2; exit 1; }
[ -d "$APP" ] || fail "$APP not found"
APP="$(cd "$APP" && pwd)"
JAVA="$APP/Contents/runtime/Contents/Home/bin/java"
CFG="$APP/Contents/app/kSTEP.cfg"
WORKER="$APP/Contents/kstep-worker"
MANIFEST="$WORKER/worker-classpath.txt"

# 1. The bundled runtime has a java launcher (jlink must not run with --strip-native-commands).
[ -x "$JAVA" ] || fail "the bundled runtime has no executable bin/java"
"$JAVA" -version 2>&1 | head -1 | grep -q '"21' || fail "the bundled java is not 21: $("$JAVA" -version 2>&1 | head -1)"
echo "bundled java: $("$JAVA" -version 2>&1 | head -1)"
# The app icon is the kSTEP logo, not the jpackage default (the Java cup): Info.plist names an icon file that exists.
ICON_NAME="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIconFile' "$APP/Contents/Info.plist" 2>/dev/null || true)"
[ -n "$ICON_NAME" ] || fail "Info.plist has no CFBundleIconFile"
[ -s "$APP/Contents/Resources/${ICON_NAME%.icns}.icns" ] || fail "the app icon $ICON_NAME is missing in Contents/Resources"
cmp -s "$APP/Contents/Resources/${ICON_NAME%.icns}.icns" "$HERE/../../kstep-desktop/packaging/kSTEP.icns" || echo "note: the bundled icon differs from kstep-desktop/packaging/kSTEP.icns"
# The built-in MCP server (ADR-0095) uses com.sun.net.httpserver: the runtime must carry jdk.httpserver.
"$JAVA" --list-modules 2>/dev/null | grep -q '^jdk.httpserver' || fail "the bundled runtime has no jdk.httpserver module (ADR-0095)"

# 2. The launcher passes the worker folder.
[ -f "$CFG" ] || fail "missing $CFG"
grep -qF -- '-Dkstep.desktop.workerLibDir=$APPDIR/../kstep-worker' "$CFG" || fail "kSTEP.cfg does not carry workerLibDir"

# 2b. Skiko loads from Contents/app (ADR-0142): the dylib is there and the launcher points at it.
[ -f "$APP/Contents/app/libskiko-macos-arm64.dylib" ] || fail "missing Contents/app/libskiko-macos-arm64.dylib"
grep -qF -- '-Dskiko.library.path=$APPDIR' "$CFG" || fail "kSTEP.cfg does not carry skiko.library.path"

# 3. The worker folder: manifest entries exist as regular files; no UI jars in the worker.
[ -f "$MANIFEST" ] || fail "missing $MANIFEST"
COUNT=0
while IFS= read -r name; do
  [ -n "$name" ] || continue
  case "$name" in */*|*..*) fail "invalid manifest entry: $name" ;; esac
  [ -f "$WORKER/$name" ] && [ ! -L "$WORKER/$name" ] || fail "manifest entry missing or not a regular file: $name"
  COUNT=$((COUNT + 1))
done < "$MANIFEST"
[ "$COUNT" -gt 0 ] || fail "empty worker manifest"
UI_JARS="$(ls "$WORKER" | grep -E '^(skiko|org\.jetbrains\.compose|desktop-jvm|kstep-desktop-|kstep-viewer-)' || true)"
[ -z "$UI_JARS" ] || fail "UI jars in the worker folder: $UI_JARS"
ls "$WORKER" | grep -q '^kstep-cli-' || fail "the worker folder has no kstep-cli jar"
echo "worker jars: $COUNT"

# 4. Native bridges. Default: none anywhere in the bundle (the JVM-only line, -Pkstep.native.exclude=true). With --natives:
# both bridges in Contents/Frameworks and nowhere else. In both cases no bridge inside a jar.
if [ "$NATIVES" -eq 1 ]; then
  for b in libkstep_occt_bridge.dylib libkstep_planegcs_bridge.dylib; do
    [ -f "$APP/Contents/Frameworks/$b" ] || fail "missing Contents/Frameworks/$b"
  done
  FILES="$(find "$APP" \( -name 'libkstep_*bridge*' -o -name 'libkstep_*.dylib' \) ! -path "$APP/Contents/Frameworks/*" | head -5)"
  [ -z "$FILES" ] || fail "native bridge files outside Contents/Frameworks: $FILES"
  grep -qF -- '-Dkstep.native.bundle.dir=$APPDIR/../Frameworks' "$CFG" || fail "kSTEP.cfg does not carry kstep.native.bundle.dir"
else
  FILES="$(find "$APP" -name 'libkstep_*bridge*' -o -name 'libkstep_*.dylib' | head -5)"
  [ -z "$FILES" ] || fail "native bridge files in the bundle: $FILES"
  if grep -qF -- '-Dkstep.native.bundle.dir' "$CFG"; then fail "kSTEP.cfg names a native bundle directory"; fi
fi
while IFS= read -r jar; do
  if unzip -Z1 "$jar" 2>/dev/null | grep -qE '^dev/kstep/[^/]+/native/'; then
    fail "native bridge inside $(basename "$jar") (build with -Pkstep.native.exclude=true or -Pkstep.native.embedInJar=false)"
  fi
done < <(find "$APP/Contents/app" "$WORKER" -name '*.jar')

# 5. The code signature. Plain jpackage image: ad hoc and it must verify. Signed modes (ADR-0142): see below.
codesign -dv "$APP" 2>&1 | sed 's/^/codesign: /' || true
codesign --verify --deep --strict "$APP" 2>&1 || fail "codesign --verify --deep --strict failed"
if [ "$MODE" = unsigned ]; then
  grep -q '^Signature=adhoc' <<<"$(codesign -dv "$APP" 2>&1)" || fail "expected an ad hoc signature"
fi
if [ "$MODE" = adhoc-hardened ] || [ "$MODE" = signed ] || [ "$MODE" = signed-no-notary ]; then
  is_macho() { case "$(file -b -- "$1" 2>/dev/null || true)" in *Mach-O*) return 0 ;; *) return 1 ;; esac; }
  check_signed() { # <path> <label>
    local info
    info="$(codesign -dvv "$1" 2>&1)" || fail "no signature on $2"
    grep -qE '^CodeDirectory .*flags=0x[0-9a-f]+\(([a-z,]*,)?runtime(,[a-z,]*)?\)' <<<"$info" || fail "no Hardened Runtime flag on $2"
    if [ "$MODE" != adhoc-hardened ]; then
      grep -qxF "TeamIdentifier=$TEAM" <<<"$info" || fail "wrong or missing team on $2"
      grep -q '^Authority=Developer ID Application' <<<"$info" || fail "not a Developer ID signature on $2"
    fi
  }
  N=0
  while IFS= read -r -d '' f; do
    if is_macho "$f"; then check_signed "$f" "${f#"$APP"/}"; N=$((N + 1)); fi
  done < <(find "$APP" -type f -print0)
  echo "signed Mach-O files: $N"
  # Mach-O files inside jars: arm64 only, and each must verify (Apple inspects archives during notarisation).
  JTMP="$(mktemp -d)"
  while IFS= read -r jar; do
    while IFS= read -r entry; do
      case "$entry" in */|*..*|/*) continue ;; esac
      [[ "$entry" =~ ^[A-Za-z0-9_][A-Za-z0-9._/+-]*$ ]] || continue
      case "$entry" in
        *.dylib|*.jnilib) ;;
        */Mac/*|*/darwin*/*) case "${entry##*/}" in *.*) continue ;; esac ;;
        *) continue ;;
      esac
      mkdir -p "$JTMP/x"; unzip -p "$jar" "$entry" > "$JTMP/x/m" 2>/dev/null || fail "cannot read $entry in $(basename "$jar")"
      is_macho "$JTMP/x/m" || continue
      case " $(lipo -archs "$JTMP/x/m") " in *" arm64 "*) ;; *) fail "non-arm64 Mach-O $entry in $(basename "$jar")" ;; esac
      codesign --verify --strict "$JTMP/x/m" 2>/dev/null || fail "unsigned Mach-O $entry in $(basename "$jar")"
    done < <(unzip -Z1 "$jar" 2>/dev/null)
  done < <(find "$APP/Contents/app" "$WORKER" -name '*.jar')
  rm -rf "$JTMP"
  for e in "$APP/Contents/MacOS/kSTEP" "$JAVA"; do
    ENTS="$(codesign -d --entitlements :- "$e" 2>/dev/null || true)"
    grep -q 'allow-jit' <<<"$ENTS" || fail "no allow-jit entitlement on ${e#"$APP"/}"
  done
fi
if [ "$MODE" = signed ]; then
  SP="$(spctl -a -vvv -t exec "$APP" 2>&1 || true)"
  sed 's/^/spctl: /' <<<"$SP"
  grep -q 'accepted' <<<"$SP" || fail "Gatekeeper does not accept the app"
  grep -q 'source=Notarized Developer ID' <<<"$SP" || fail "the app is not notarised (spctl source)"
fi

# 5b. Bundled natives (ADR-0154): self-contained and licensed, and the geometry works from the app alone.
if [ "$NATIVES" -eq 1 ]; then
  bash "$HERE/../release/check-app-linkage.sh" "$APP" || fail "check-app-linkage failed"
  bash "$HERE/../release/smoke-desktop-natives.sh" "$APP" || fail "smoke-desktop-natives failed"
fi

# 6. Smoke: one worker with the bundled java and the packaged class path. The JVM-only line must answer honestly
# (occtAvailable=false), not crash with a missing class or a compiler error. With --natives the worker gets the bundle
# directory as the desktop forwards it, and a box script must yield a GLB with geometry.
CP="$(sed "s#^#$WORKER/#" "$MANIFEST" | paste -sd: -)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
WORKER_OPTS=(-Djava.awt.headless=true)
if [ "$NATIVES" -eq 1 ]; then
  WORKER_OPTS+=("-Dkstep.native.bundle.dir=$APP/Contents/Frameworks")
  FIXTURE="$TMP/box.kstep.kts"
  cat > "$FIXTURE" <<'KTS'
val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
val prodCtx =
    productContext {
        name = "engineering"
        frameOfReference = appCtx
        disciplineType = "mechanical"
    }.getOrThrow()
val defCtx =
    productDefinitionContext {
        name = "engineering"
        frameOfReference = appCtx
        lifeCycleStage = "design"
    }.getOrThrow()
val part =
    product("BOX-001") {
        name = "Box"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("BOX-001-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("BOX-001-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()
val box = OcctKernel.makeBox(20.0, 30.0, 40.0)

stepFile(fileName = "box.step") {
    root(definition)
    shape(definition, box)
}
KTS
fi
set +e
OUT="$("$JAVA" "${WORKER_OPTS[@]}" -cp "$CP" dev.kstep.cli.DesktopRenderWorker "$FIXTURE" --format glb --out "$TMP/out.glb" --output json 2>"$TMP/err")"
CODE=$?
set -e
echo "worker exit: $CODE"
echo "$OUT" | tail -1
[ "$CODE" -eq 0 ] || [ "$CODE" -eq 1 ] || fail "worker exited with $CODE: $(head -3 "$TMP/err")"
echo "$OUT" | tail -1 | grep -q '"status":"success"' || fail "the worker did not report success"
grep -qE 'ClassNotFound|NoClassDefFound|Could not find or load' "$TMP/err" && fail "worker error: $(head -3 "$TMP/err")" || true
if [ "$NATIVES" -eq 1 ]; then
  [ -s "$TMP/out.glb" ] || fail "the worker produced no GLB with the bundled natives"
  echo "worker GLB with the bundled natives: $(wc -c < "$TMP/out.glb" | tr -d ' ') bytes"
fi
echo "verify-desktop-app: OK"
