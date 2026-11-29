#!/usr/bin/env bash
# Self-test for scripts/release/*.sh. No network, no Gradle. Prints "PASS n/n" or exits 1.
# shellcheck disable=SC2319  # "$?" after a compound [ ] && [ ] test is intended (see check())
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

TOTAL=0
PASSED=0
check() { # name, ok(0/1)
  TOTAL=$((TOTAL + 1))
  [ -z "${KSTEP_TEST_VERBOSE:-}" ] || echo "check: $1" >&2
  if [ "$2" -eq 0 ]; then PASSED=$((PASSED + 1)); else echo "FAIL: $1" >&2; fi
}
# expect_rc <name> <expected-rc> <cmd...>
expect_rc() {
  local name="$1" want="$2"; shift 2
  "$@" >"$WORK/out" 2>"$WORK/err"
  local rc=$?
  [ "$rc" -eq "$want" ]; check "$name (rc=$rc, want $want)" $?
}
contains() { grep -qF -- "$2" "$1"; }

# ---- validate-tag ------------------------------------------------------------------
V="$HERE/validate-tag.sh"
expect_rc "validate v0.1.0" 0 bash "$V" v0.1.0
contains "$WORK/out" "prerelease=true"; check "v0.1.0 prerelease=true" $?
contains "$WORK/out" "version=0.1.0"; check "v0.1.0 version" $?
expect_rc "validate v1.2.3" 0 bash "$V" v1.2.3
contains "$WORK/out" "prerelease=false"; check "v1.2.3 prerelease=false" $?
for bad in "v0.1" "0.1.0" "v01.0.0" "v0.1.0-rc1" 'v0.1.0;rm -rf /' $'v0.1.0\n' "" "v0.1.0 "; do
  expect_rc "validate rejects [$bad]" 2 bash "$V" "$bad"
done

# ---- check-version -----------------------------------------------------------------
C="$HERE/check-version.sh"
mk() { printf '%s\n' "$2" > "$WORK/$1"; }
mk ok.kts $'plugins {\n}\n\nallprojects {\n    group = "x"\n    version = "0.1.0"\n}'
expect_rc "check-version match" 0 bash "$C" 0.1.0 "$WORK/ok.kts"
expect_rc "check-version mismatch" 1 bash "$C" 0.2.0 "$WORK/ok.kts"
contains "$WORK/err" "::error::"; check "mismatch emits ::error::" $?
mk none.kts $'allprojects {\n    group = "x"\n}'
expect_rc "check-version none" 1 bash "$C" 0.1.0 "$WORK/none.kts"
mk two.kts $'allprojects {\n    version = "0.1.0"\n    version = "0.1.0"\n}'
expect_rc "check-version two" 1 bash "$C" 0.1.0 "$WORK/two.kts"
mk outside.kts $'version = "9.9.9"\nallprojects {\n    version = "0.1.0"\n}\nsubprojects {\n    version = "8.8.8"\n}'
expect_rc "check-version ignores outside allprojects" 0 bash "$C" 0.1.0 "$WORK/outside.kts"

# ---- extract-release-notes ---------------------------------------------------------
E="$HERE/extract-release-notes.sh"
cat > "$WORK/CL.adoc" <<'CL'
= Changelog

== Unreleased

=== Added

* unreleased-marker

== 0.1.10 — 2026-11-01

=== Added

* ten-marker

== 0.1.1 — 2026-10-30

=== Fixed

* one-marker

== 0.1.0 — 2026-10-19 (pre-release)

=== Added

* zero-marker
CL
expect_rc "notes 0.1.0 (last section)" 0 bash "$E" 0.1.0 "$WORK/CL.adoc" "$WORK/n010.md"
contains "$WORK/n010.md" "zero-marker"; check "0.1.0 has its content" $?
contains "$WORK/n010.md" "### Added"; check "0.1.0 headings converted" $?
! contains "$WORK/n010.md" "one-marker"; check "0.1.0 no foreign content" $?
expect_rc "notes 0.1.1" 0 bash "$E" 0.1.1 "$WORK/CL.adoc" "$WORK/n011.md"
contains "$WORK/n011.md" "one-marker"; check "0.1.1 content" $?
! contains "$WORK/n011.md" "ten-marker"; check "0.1.1 does not match 0.1.10" $?
! contains "$WORK/n011.md" "zero-marker"; check "0.1.1 stops at next section" $?
expect_rc "notes Unreleased never selected" 2 bash "$E" Unreleased "$WORK/CL.adoc" "$WORK/nu.md"
expect_rc "notes missing -> fallback" 0 bash "$E" 9.9.9 "$WORK/CL.adoc" "$WORK/n999.md"
contains "$WORK/err" "::warning::"; check "fallback warns" $?
contains "$WORK/n999.md" "See CHANGELOG.adoc"; check "fallback text" $?

# ---- checksum ----------------------------------------------------------------------
K="$HERE/checksum.sh"
printf 'abc' > "$WORK/abc.bin"
expect_rc "checksum" 0 bash "$K" "$WORK/abc.bin"
contains "$WORK/abc.bin.sha256" "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad  abc.bin"
check "checksum known hash + basename-only format" $?
if command -v shasum >/dev/null 2>&1; then
  STUB="$WORK/stub"; mkdir "$STUB"
  for t in bash dirname basename shasum perl; do
    p="$(command -v "$t" 2>/dev/null || true)"; [ -n "$p" ] && ln -s "$p" "$STUB/$t"
  done
  rm -f "$WORK/abc.bin.sha256"
  PATH="$STUB" "$(command -v bash)" "$K" "$WORK/abc.bin" >"$WORK/out" 2>"$WORK/err"; rc=$?
  [ "$rc" -eq 0 ]; check "checksum shasum fallback (rc=$rc)" $?
  contains "$WORK/abc.bin.sha256" "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
  check "shasum fallback hash" $?
fi

# ---- verify-dist (negative cases; the java smoke test is exercised by the real run) ---
if command -v zip >/dev/null 2>&1 && command -v unzip >/dev/null 2>&1; then
  D="$HERE/verify-dist.sh"
  mkdist() { # name, [extra-file-relative-to-root]
    local r="$WORK/d-$1/kstep-cli-1.0.0"
    mkdir -p "$r/bin" "$r/lib"
    : > "$r/bin/kstep-cli"; : > "$r/bin/kstep-cli.bat"; : > "$r/lib/kstep-cli-1.0.0.jar"
    : > "$r/LICENSE"; : > "$r/NOTICE"
    echo "$r"
  }
  r="$(mkdist so)"; : > "$r/lib/libfoo.so"
  (cd "$WORK/d-so" && zip -qr ../so.zip kstep-cli-1.0.0)
  expect_rc "verify-dist rejects .so" 1 bash "$D" "$WORK/so.zip" 1.0.0
  contains "$WORK/err" "native libraries"; check "reports native libraries" $?

  r="$(mkdist jar)"; mkdir -p "$WORK/jarsrc/dev/kstep/geometry/native/linux-x86-64"
  : > "$WORK/jarsrc/dev/kstep/geometry/native/linux-x86-64/x"
  (cd "$WORK/jarsrc" && zip -qr "$r/lib/kstep-geometry-1.0.0.jar" dev)
  (cd "$WORK/d-jar" && zip -qr ../jar.zip kstep-cli-1.0.0)
  expect_rc "verify-dist rejects native resources in jar" 1 bash "$D" "$WORK/jar.zip" 1.0.0
  contains "$WORK/err" "embeds native bridge"; check "reports embedded bridge" $?

  r="$(mkdist nolaunch)"; rm "$r/bin/kstep-cli"
  (cd "$WORK/d-nolaunch" && zip -qr ../nolaunch.zip kstep-cli-1.0.0)
  expect_rc "verify-dist rejects missing launcher" 1 bash "$D" "$WORK/nolaunch.zip" 1.0.0

  r="$(mkdist nolicense)"; rm "$r/LICENSE"
  (cd "$WORK/d-nolicense" && zip -qr ../nolicense.zip kstep-cli-1.0.0)
  expect_rc "verify-dist rejects a missing LICENSE" 1 bash "$D" "$WORK/nolicense.zip" 1.0.0
  contains "$WORK/err" "missing kstep-cli-1.0.0/LICENSE"; check "reports missing LICENSE" $?
  r="$(mkdist nonotice)"; rm "$r/NOTICE"
  (cd "$WORK/d-nonotice" && zip -qr ../nonotice.zip kstep-cli-1.0.0)
  expect_rc "verify-dist rejects a missing NOTICE" 1 bash "$D" "$WORK/nonotice.zip" 1.0.0

  r="$(mkdist ai)"; : > "$r/lib/prompt-executor-anthropic-client-jvm-1.3.0.jar"; : > "$r/lib/ktor-client-core-jvm-3.4.3.jar"
  (cd "$WORK/d-ai" && zip -qr ../ai.zip kstep-cli-1.0.0)
  expect_rc "verify-dist rejects AI/LLM client jars" 1 bash "$D" "$WORK/ai.zip" 1.0.0
  contains "$WORK/err" "AI/LLM client jars"; check "reports AI/LLM client jars" $?

  # the Ktor SERVER jars of kstep-mcp are legitimate in the CLI zip: they must not trip the AI guard
  r="$(mkdist ktorserver)"; : > "$r/lib/ktor-server-core-jvm-3.4.3.jar"
  (cd "$WORK/d-ktorserver" && zip -qr ../ktorserver.zip kstep-cli-1.0.0)
  bash "$D" "$WORK/ktorserver.zip" 1.0.0 >/dev/null 2>"$WORK/err2"
  ! grep -q "AI/LLM client jars" "$WORK/err2"; check "ktor-server jars do not trip the AI guard" $?

  # Full smoke test against a stub launcher (a shell script, no Java needed): export writes a STEP header, import answers
  # as given by $STUB_IMPORT ("unavailable" = the expected geometry_unavailable error, anything else = success), convert copies.
  mkstub() { # name
    local r="$WORK/d-$1/kstep-cli-1.0.0"
    mkdir -p "$r/bin" "$r/lib"
    : > "$r/bin/kstep-cli.bat"; : > "$r/lib/kstep-cli-1.0.0.jar"
    : > "$r/LICENSE"; : > "$r/NOTICE"
    cat > "$r/bin/kstep-cli" <<'STUB'
#!/usr/bin/env bash
case "$1" in
  --help) echo "Usage: kstep-cli"; exit 0 ;;
  export)
    # kstep-cli export <script> [--out f] | [--target t ... | --all-targets] [--out-dir d] [--force] [--output json]:
    # without a target choice it writes --out; with one it writes export-block-smoke.step into --out-dir (exit 1 over
    # an existing file without --force). STUB_EXPORT: nojson = text instead of JSON, notargets = fails, overwrite = never
    # refuses an existing file.
    out=""; outdir=""; targets=0; force=0; json=0
    shift
    while [ "$#" -gt 0 ]; do
      case "$1" in
        --out) out="$2"; shift 2 ;;
        --out-dir) outdir="$2"; shift 2 ;;
        --all-targets) targets=1; shift ;;
        --target) targets=1; shift 2 ;;
        --force) force=1; shift ;;
        --output) json=1; shift 2 ;;
        *) shift ;;
      esac
    done
    if [ "$targets" = "0" ]; then
      printf 'ISO-10303-21;\nEND-ISO-10303-21;\n' > "$out"; exit 0
    fi
    [ "${STUB_EXPORT:-}" = "notargets" ] && exit 1
    t="$outdir/export-block-smoke.step"
    if [ -e "$t" ] && [ "$force" = "0" ] && [ "${STUB_EXPORT:-}" != "overwrite" ]; then exit 1; fi
    printf 'ISO-10303-21;\nEND-ISO-10303-21;\n' > "$t"
    if [ "$json" = "1" ]; then
      if [ "${STUB_EXPORT:-}" = "nojson" ]; then echo "Exported 1 root(s)"; else
        echo '{"status":"success","command":"export","targets":[]}'
      fi
    fi
    exit 0 ;;
  import)
    if [ "${STUB_IMPORT:-}" = "unavailable" ]; then
      echo '{"status":"error","command":"import","errorKind":"geometry_unavailable","code":"KSTEP-S-007"}'; exit 1
    fi
    echo '{"status":"success","command":"import"}'; exit 0 ;;
  convert)
    # kstep-cli convert <file|dir> --to okf|kts [--out <dir>] [--output json] [--tag t] [--title t]: copies each file
    # under the name the real command would use. STUB_CONVERT=nojson prints text instead of JSON, nodir fails for a folder.
    in="$2"; shift 2
    to=""; out=""; json=0; rec=0
    while [ "$#" -gt 0 ]; do
      case "$1" in
        --recursive) rec=1; shift ;;
        --to) to="$2"; shift 2 ;;
        --out) out="$2"; shift 2 ;;
        --tag|--title) shift 2 ;;
        --output) json=1; shift 2 ;;
        *) shift ;;
      esac
    done
    conv() {
      name="$(basename "$1")"
      if [ "$to" = "okf" ]; then cp "$1" "$out/${name%.kstep.kts}.md"; else cp "$1" "$out/${name%.md}.kstep.kts"; fi
    }
    written=""
    if [ -d "$in" ] && [ "$rec" = "1" ]; then
      # recursive: mirror the sub-folders below --out; STUB_CONVERT=norecursive writes only the top level
      [ "${STUB_CONVERT:-}" = "norecursive" ] && { for f in "$in"/*; do [ -f "$f" ] && conv "$f"; done; rec=0; }
      if [ "$rec" = "1" ]; then
        for f in $(cd "$in" && find . -type f | sed 's|^\./||'); do
          mkdir -p "$out/$(dirname "$f")"
          name="$(basename "$f")"
          rel="$(dirname "$f")"; [ "$rel" = "." ] && rel="" || rel="$rel/"
          if [ "$to" = "okf" ]; then tn="${name%.kstep.kts}.md"; else tn="${name%.md}.kstep.kts"; fi
          cp "$in/$f" "$out/$rel$tn"
          written="$written{\"name\":\"$tn\",\"source\":\"$f\",\"target\":\"$rel$tn\"},"
        done
        written="${written%,}"
      fi
    elif [ -d "$in" ]; then
      [ "${STUB_CONVERT:-}" = "nodir" ] && exit 1
      for f in "$in"/*; do [ -f "$f" ] && conv "$f"; done
    else
      conv "$in"
    fi
    if [ "$json" = "1" ]; then
      if [ "${STUB_CONVERT:-}" = "nojson" ]; then echo "Wrote converted file"; else
        if [ "$rec" = "1" ]; then
          echo '{"status":"success","command":"convert","target":"'"$to"'","recursive":true,"written":['"$written"'],"skipped":[]}'
        else
          echo '{"status":"success","command":"convert","target":"'"$to"'","written":[],"skipped":[]}'
        fi
      fi
    fi
    exit 0 ;;
esac
exit 3
STUB
  }
  : > "$WORK/fixture.kts"; : > "$WORK/export-block.kstep.kts"
  mkstub ok; (cd "$WORK/d-ok" && zip -qr ../ok.zip kstep-cli-1.0.0)
  STUB_IMPORT=unavailable expect_rc "verify-dist accepts geometry_unavailable import" 0 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts"
  contains "$WORK/out" "OK:"; check "verify-dist prints OK" $?
  STUB_IMPORT=success expect_rc "verify-dist rejects an import that does not report geometry_unavailable" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts"
  contains "$WORK/err" "exited 0, expected 1"; check "reports unexpected import exit" $?
  STUB_IMPORT=unavailable STUB_CONVERT=nojson expect_rc "verify-dist rejects convert --output json without JSON" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts"
  contains "$WORK/err" "did not report success"; check "reports convert json without success" $?
  STUB_IMPORT=unavailable STUB_CONVERT=nodir expect_rc "verify-dist rejects a failing folder convert" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts"
  contains "$WORK/err" "convert of a folder failed"; check "reports failing folder convert" $?
  STUB_IMPORT=unavailable STUB_CONVERT=norecursive expect_rc "verify-dist rejects a convert --recursive that does not mirror" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts"
  contains "$WORK/err" "recursive"; check "reports convert --recursive that does not mirror" $?
  STUB_IMPORT=unavailable STUB_EXPORT=nojson expect_rc "verify-dist rejects export --all-targets without JSON" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts"
  contains "$WORK/err" "did not report success"; check "reports export targets json without success" $?
  STUB_IMPORT=unavailable STUB_EXPORT=notargets expect_rc "verify-dist rejects a failing export --all-targets" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts"
  contains "$WORK/err" "--all-targets failed"; check "reports failing export --all-targets" $?
  STUB_IMPORT=unavailable STUB_EXPORT=overwrite expect_rc "verify-dist rejects an export that overwrites without --force" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts"
  contains "$WORK/err" "expected 1 (no --force)"; check "reports silent overwrite" $?
  STUB_IMPORT=unavailable expect_rc "verify-dist rejects a missing targets fixture" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts" "$WORK/missing-targets.kts"
  contains "$WORK/err" "targets fixture"; check "reports missing targets fixture" $?
else
  echo "note: zip/unzip missing, skipping verify-dist negative tests" >&2
fi

# ---- verify-native-dist (negative cases + stub happy path; no Java or real bridge needed) -----
if command -v zip >/dev/null 2>&1 && command -v unzip >/dev/null 2>&1; then
  ND="$HERE/verify-native-dist.sh"
  case "$(uname -s)/$(uname -m)" in
    Linux/x86_64) NP=linux-x86-64; NE=so ;;
    Darwin/arm64) NP=macos-aarch64; NE=dylib ;;
    *) NP=""; NE="" ;;
  esac
  if [ -n "$NP" ]; then
    NR="kstep-1.0.0-$NP-native"
    mknative() { # name -> creates a complete stub archive tree and prints its root
      local r="$WORK/n-$1/$NR"
      mkdir -p "$r/bin" "$r/lib/native/$NP"
      : > "$r/lib/kstep-cli-1.0.0.jar"; : > "$r/NATIVE-README.txt"; : > "$r/LICENSE"; : > "$r/NOTICE"
      echo x > "$r/lib/native/$NP/libkstep_occt_bridge.$NE"; echo x > "$r/lib/native/$NP/libkstep_planegcs_bridge.$NE"
      cat > "$r/bin/kstep" <<'STUB'
#!/bin/sh
case "${KSTEP_OCCT_LIB_DIR:-}" in ""|/*) ;; *) echo "kstep: KSTEP_OCCT_LIB_DIR must be absolute" >&2; exit 2 ;; esac
case "$1" in
  --help) echo "Usage: kstep"; exit 0 ;;
  --version) echo "kstep 1.0.0"; echo "occt: available 7.9.3"; echo "planegcs: available abc"; exit 0 ;;
  render)
    while [ "$#" -gt 0 ]; do [ "$1" = "--out" ] && out="$2"; shift; done
    printf 'solid x\n' > "$out"; exit 0 ;;
esac
exit 3
STUB
      echo "$r"
    }
    zipnative() { mkdir -p "$WORK/nz-$1"; (cd "$WORK/n-$1" && zip -qr "$WORK/nz-$1/$NR.zip" "$NR"); echo "$WORK/nz-$1/$NR.zip"; }
    : > "$WORK/nfixture.kts"
    mknative ok >/dev/null; Z="$(zipnative ok)"
    expect_rc "verify-native accepts a complete stub archive" 0 bash "$ND" "$Z" 1.0.0 "$WORK/nfixture.kts"
    contains "$WORK/out" "OK:"; check "verify-native prints OK" $?

    r="$(mknative nolaunch)"; rm "$r/bin/kstep"; Z="$(zipnative nolaunch)"
    expect_rc "verify-native rejects missing launcher" 1 bash "$ND" "$Z" 1.0.0 "$WORK/nfixture.kts"
    r="$(mknative occt)"; : > "$r/lib/native/$NP/libTKernel.$NE"; Z="$(zipnative occt)"
    expect_rc "verify-native rejects bundled OCCT libs" 1 bash "$ND" "$Z" 1.0.0 "$WORK/nfixture.kts"
    r="$(mknative nogcs)"; rm "$r/lib/native/$NP/libkstep_planegcs_bridge.$NE"; Z="$(zipnative nogcs)"
    expect_rc "verify-native rejects a missing PlaneGCS bridge" 1 bash "$ND" "$Z" 1.0.0 "$WORK/nfixture.kts"
    r="$(mknative jar)"; mkdir -p "$WORK/njarsrc/dev/kstep/geometry/native/$NP"; : > "$WORK/njarsrc/dev/kstep/geometry/native/$NP/x"
    (cd "$WORK/njarsrc" && zip -qr "$r/lib/kstep-geometry-1.0.0.jar" dev); Z="$(zipnative jar)"
    expect_rc "verify-native rejects natives embedded in a jar" 1 bash "$ND" "$Z" 1.0.0 "$WORK/nfixture.kts"
    contains "$WORK/err" "embeds native bridge"; check "verify-native reports embedded bridge" $?
    r="$(mknative java1)"; mkdir -p "$r/jre/bin"; echo x > "$r/jre/bin/java"; Z="$(zipnative java1)"
    expect_rc "verify-native rejects a bundled jre/bin/java" 1 bash "$ND" "$Z" 1.0.0 "$WORK/nfixture.kts"
    contains "$WORK/err" "Java runtime"; check "verify-native reports the bundled Java" $?
    r="$(mknative java2)"; mkdir -p "$r/lib/server"; echo x > "$r/lib/server/libjvm.$NE"; Z="$(zipnative java2)"
    expect_rc "verify-native rejects a bundled libjvm" 1 bash "$ND" "$Z" 1.0.0 "$WORK/nfixture.kts"
    r="$(mknative dup)"; Z="$(zipnative dup)"
    python3 - "$Z" "$NR/NOTICE" <<'PY' 2>/dev/null
import sys, zipfile, warnings
warnings.simplefilter("ignore")
with zipfile.ZipFile(sys.argv[1], "a") as z:
    z.writestr(sys.argv[2], b"dup")
PY
    expect_rc "verify-native rejects duplicate entries" 1 bash "$ND" "$Z" 1.0.0 "$WORK/nfixture.kts"
  fi
  # Wrong host: an archive for the other platform must be refused with exit 2.
  case "${NP:-}" in macos-aarch64) OTHER=linux-x86-64 ;; *) OTHER=macos-aarch64 ;; esac
  mkdir -p "$WORK/nwrong"; : > "$WORK/nwrong/kstep-1.0.0-$OTHER-native.zip"
  expect_rc "verify-native refuses an archive of another platform" 2 bash "$ND" "$WORK/nwrong/kstep-1.0.0-$OTHER-native.zip" 1.0.0
  contains "$WORK/err" "wrong host"; check "verify-native reports wrong host" $?
else
  echo "note: zip/unzip missing, skipping verify-native-dist tests" >&2
fi

# ---- check-native-linkage (otool/readelf/objdump replaced by stubs) -----------------------------
if command -v zip >/dev/null 2>&1 && command -v unzip >/dev/null 2>&1; then
  CL="$HERE/check-native-linkage.sh"
  FB="$WORK/fakebin"; mkdir -p "$FB"
  for t in otool readelf objdump; do
    cat > "$FB/$t" <<'STUB'
#!/bin/sh
# Prints $FAKE_DIR/<tool>.<flag>.<occt|pgcs>; the last argument is the library path.
tool=$(basename "$0"); flag="$1"; shift
case "$flag" in -L) flag=-deps ;; -l) flag=-cmds ;; esac
for a in "$@"; do last="$a"; done
case "$last" in *planegcs*) kind=pgcs ;; *) kind=occt ;; esac
f="$FAKE_DIR/$tool$flag.$kind"
[ -f "$f" ] || f="$FAKE_DIR/$tool$flag"
cat "$f"
STUB
    chmod +x "$FB/$t"
  done
  mklink() { # platform name -> zip path with two stub bridge files
    local plat="$1" nm="$2" ext=so
    [ "$plat" = macos-aarch64 ] && ext=dylib
    local r="$WORK/cl-$nm/kstep-1.0.0-$plat-native"
    mkdir -p "$r/lib/native/$plat" "$WORK/clz-$nm"
    echo x > "$r/lib/native/$plat/libkstep_occt_bridge.$ext"; echo x > "$r/lib/native/$plat/libkstep_planegcs_bridge.$ext"
    (cd "$WORK/cl-$nm" && zip -qr "$WORK/clz-$nm/kstep-1.0.0-$plat-native.zip" "kstep-1.0.0-$plat-native")
    mkdir -p "$WORK/fake-$nm"; echo "$WORK/clz-$nm/kstep-1.0.0-$plat-native.zip"
  }
  runcl() { # name zip -> runs with stubs
    FAKE_DIR="$WORK/fake-$1" PATH="$FB:$PATH" bash "$CL" "$2" 1.0.0
  }
  clcase() { # name want-rc zip
    local name="$1" want="$2" z="$3"
    FAKE_DIR="$WORK/fake-$name" PATH="$FB:$PATH" bash "$CL" "$z" 1.0.0 >"$WORK/out" 2>"$WORK/err"
    local rc=$?
    [ "$rc" -eq "$want" ]; check "check-native-linkage $name (rc=$rc, want $want)" $?
  }
  # macOS fixtures
  OPT=/opt/homebrew/opt/opencascade/lib
  mac_L() { # file, extra-dep
    { echo "x.dylib:"; echo "	@rpath/libkstep_occt_bridge.dylib (compatibility version 0.0.0, current version 0.0.0)"
      echo "	$OPT/libTKernel.7.9.dylib (compatibility version 7.9.0, current version 7.9.0)"
      echo "	/usr/lib/libc++.1.dylib (compatibility version 1.0.0, current version 1900.0.0)"
      [ -n "${2:-}" ] && echo "	$2 (compatibility version 1.0.0, current version 1.0.0)"; } > "$1"
  }
  mac_l() { printf 'Load command 1\n          cmd LC_RPATH\n      cmdsize 48\n         path %s (offset 12)\nLoad command 2\n      cmd LC_BUILD_VERSION\n     platform 1\n        minos 14.0\n' "$1" > "$2"; }
  pg_L() { { echo "p.dylib:"; echo "	@rpath/libkstep_planegcs_bridge.dylib (compatibility version 0.0.0, current version 0.0.0)"; echo "	/usr/lib/libc++.1.dylib (compatibility version 1.0.0, current version 1900.0.0)"; } > "$1"; }
  mkmac() { # name extra-dep rpath
    local z; z="$(mklink macos-aarch64 "$1")"; local d="$WORK/fake-$1"
    mac_L "$d/otool-deps.occt" "$2"; pg_L "$d/otool-deps.pgcs"; mac_l "$3" "$d/otool-cmds.occt"; : > "$d/otool-cmds.pgcs"
    echo "$z"
  }
  Z="$(mkmac macok "" $OPT)"; clcase macok 0 "$Z"
  contains "$WORK/out" "minos=14.0"; check "linkage prints minos" $?
  Z="$(mkmac maccellar "/opt/homebrew/Cellar/opencascade/7.9.3_1/lib/libTKernel.7.9.dylib" $OPT)"; clcase maccellar 1 "$Z"
  contains "$WORK/err" "versioned path"; check "linkage names the Cellar path" $?
  Z="$(mkmac macrunner "/Users/runner/work/lib/libfoo.dylib" $OPT)"; clcase macrunner 1 "$Z"
  Z="$(mkmac macrpath "" /Users/runner/occt/lib)"; clcase macrpath 1 "$Z"
  contains "$WORK/err" "LC_RPATH"; check "linkage names the foreign LC_RPATH" $?
  Z="$(mkmac macforeign "/usr/local/lib/libfoo.dylib" $OPT)"; clcase macforeign 1 "$Z"
  Z="$(mkmac macotherocct "/opt/homebrew/opt/opencascade/lib/libTKernel.8.0.dylib" $OPT)"; clcase macotherocct 1 "$Z"
  # Linux fixtures
  lin_d() { # file, rpathline, extra needed
    { echo "Dynamic section at offset 0x1 contains 9 entries:"
      echo " 0x0000000000000001 (NEEDED)             Shared library: [libTKernel.so.7.9]"
      echo " 0x0000000000000001 (NEEDED)             Shared library: [libstdc++.so.6]"
      echo " 0x0000000000000001 (NEEDED)             Shared library: [libc.so.6]"
      [ -n "${3:-}" ] && echo " 0x0000000000000001 (NEEDED)             Shared library: [$3]"
      echo "$2"; } > "$1"
  }
  mklin() { # name rpathline needed
    local z; z="$(mklink linux-x86-64 "$1")"; local d="$WORK/fake-$1"
    lin_d "$d/readelf-d.occt" "$2" "${3:-}"
    printf 'Dynamic section:\n 0x1 (NEEDED)             Shared library: [libstdc++.so.6]\n 0x1 (NEEDED)             Shared library: [libm.so.6]\n' > "$d/readelf-d.pgcs"
    printf 'x  DF *UND*  0000  GLIBC_2.34 memcpy\nx  DF *UND*  0000  GLIBC_2.38 strlcpy\nx  DF *UND*  0000  GLIBCXX_3.4.32 foo\nx  DF *UND*  0000  GLIBCXX_3.4.9 bar\n' > "$d/objdump-T.occt"
    : > "$d/objdump-T.pgcs"
    echo "$z"
  }
  Z="$(mklin linok ' 0x000000000000000f (RPATH)              Library rpath: [/usr/lib/x86_64-linux-gnu]')"; clcase linok 0 "$Z"
  contains "$WORK/out" "glibc_floor=2.38"; check "linkage prints glibc_floor" $?
  contains "$WORK/out" "glibcxx_floor=3.4.32"; check "linkage prints glibcxx_floor" $?
  Z="$(mklin linrunpath ' 0x000000000000001d (RUNPATH)            Library runpath: [/usr/lib/x86_64-linux-gnu]')"; clcase linrunpath 1 "$Z"
  contains "$WORK/err" "RUNPATH"; check "linkage names the RUNPATH" $?
  Z="$(mklin linhome ' 0x000000000000000f (RPATH)              Library rpath: [/home/runner/occt/lib]')"; clcase linhome 1 "$Z"
  Z="$(mklin linforeign ' 0x000000000000000f (RPATH)              Library rpath: [/usr/lib/x86_64-linux-gnu]' libfoo.so.1)"; clcase linforeign 1 "$Z"
  contains "$WORK/err" "libfoo.so.1"; check "linkage names the foreign NEEDED" $?
  Z="$(mklin linnorpath '')"; clcase linnorpath 1 "$Z"
  # usage errors
  expect_rc "check-native-linkage wrong archive name" 2 bash "$CL" "$WORK/nope.zip" 1.0.0
  : > "$WORK/weird.zip"; expect_rc "check-native-linkage unknown platform name" 2 bash "$CL" "$WORK/weird.zip" 1.0.0
else
  echo "note: zip/unzip missing, skipping check-native-linkage tests" >&2
fi

# ---- tap-payload ---------------------------------------------------------------------------------
TP="$HERE/tap-payload.sh"
if command -v jq >/dev/null 2>&1 && command -v python3 >/dev/null 2>&1; then
  if command -v sha256sum >/dev/null 2>&1; then TS=(sha256sum); else TS=(shasum -a 256); fi
  mkassets() { # name -> dir with both zips + valid sums
    local d="$WORK/tp-$1"; mkdir -p "$d"
    for p in macos-aarch64 linux-x86-64; do
      printf 'zip-%s' "$p" > "$d/kstep-1.2.3-$p-native.zip"
      (cd "$d" && "${TS[@]}" "kstep-1.2.3-$p-native.zip" > "kstep-1.2.3-$p-native.zip.sha256")
    done
    echo "$d"
  }
  d="$(mkassets ok)"
  expect_rc "tap-payload good" 0 bash "$TP" "$d" 1.2.3 kstep-lang/kSTEP
  cp "$WORK/out" "$WORK/payload.json"
  python3 - "$WORK/payload.json" <<'PY'
import json, sys
p = json.load(open(sys.argv[1]))
assert p["version"] == "1.2.3"
m = p["platforms"]["macos-aarch64"]; l = p["platforms"]["linux-x86-64"]
assert m["url"] == "https://github.com/kstep-lang/kSTEP/releases/download/v1.2.3/kstep-1.2.3-macos-aarch64-native.zip"
assert l["url"].endswith("/kstep-1.2.3-linux-x86-64-native.zip")
assert len(m["sha256"]) == 64 and len(l["sha256"]) == 64 and m["sha256"] != l["sha256"]
PY
  check "tap-payload JSON structure" $?
  d="$(mkassets noplat)"; rm "$d/kstep-1.2.3-linux-x86-64-native.zip" "$d/kstep-1.2.3-linux-x86-64-native.zip.sha256"
  expect_rc "tap-payload missing platform" 1 bash "$TP" "$d" 1.2.3 kstep-lang/kSTEP
  d="$(mkassets badline)"; echo "nothex  kstep-1.2.3-macos-aarch64-native.zip" > "$d/kstep-1.2.3-macos-aarch64-native.zip.sha256"
  expect_rc "tap-payload malformed sha line" 1 bash "$TP" "$d" 1.2.3 kstep-lang/kSTEP
  d="$(mkassets tamper)"; printf 'evil' > "$d/kstep-1.2.3-linux-x86-64-native.zip"
  expect_rc "tap-payload tampered zip" 1 bash "$TP" "$d" 1.2.3 kstep-lang/kSTEP
  contains "$WORK/err" "does not match"; check "tap-payload reports the mismatch" $?
  d="$(mkassets ok2)"
  expect_rc "tap-payload injection in version" 2 bash "$TP" "$d" '1.2.3;rm -rf /' kstep-lang/kSTEP
  expect_rc "tap-payload quote in version" 2 bash "$TP" "$d" '1.2.3"' kstep-lang/kSTEP
  expect_rc "tap-payload command substitution in version" 2 bash "$TP" "$d" '$(id)' kstep-lang/kSTEP
  expect_rc "tap-payload repo with space" 2 bash "$TP" "$d" 1.2.3 'kstep-lang/kSTEP x'
  expect_rc "tap-payload repo with quote" 2 bash "$TP" "$d" 1.2.3 'a/b"c'
  expect_rc "tap-payload usage" 2 bash "$TP" "$d"
else
  echo "note: jq/python3 missing, skipping tap-payload tests" >&2
fi

# ---- check-maven-central (curl stubbed, no network) ----------------------------------
M="$HERE/check-maven-central.sh"
MC_LIST="$WORK/mc-artifacts.txt"
printf '# comment\nkstep-core\nkstep-asciidoc\n\nkstep-mcp\n' > "$MC_LIST"
mkdir -p "$WORK/mcbin"
cat > "$WORK/mcbin/curl" <<'STUB'
#!/usr/bin/env bash
# Stub: the last argument is the URL; the code comes from $MC_CODES (artifact=code lines, default 404).
url="${*: -1}"
echo "$url" >> "$MC_LOG"
art="$(basename "$(dirname "$(dirname "$url")")")"
code="$(grep "^$art=" "$MC_CODES" 2>/dev/null | head -1 | cut -d= -f2)"
printf '%s' "${code:-404}"
STUB
chmod +x "$WORK/mcbin/curl"
export MC_LOG="$WORK/mc.log" MC_CODES="$WORK/mc.codes"
mc() { PATH="$WORK/mcbin:$PATH" bash "$M" "$@"; }
: > "$MC_LOG"
printf '' > "$MC_CODES"
expect_rc "central all 404 -> absent" 0 mc 0.4.0 https://example.invalid/maven2 "$MC_LIST"
contains "$WORK/out" "state=absent"; check "central state=absent" $?
contains "$MC_LOG" "https://example.invalid/maven2/dev/kstep/kstep-asciidoc/0.4.0/kstep-asciidoc-0.4.0.pom"
check "central URL form" $?
printf 'kstep-core=200\nkstep-asciidoc=200\nkstep-mcp=200\n' > "$MC_CODES"
expect_rc "central all 200 -> published" 0 mc 0.4.0 https://example.invalid/maven2 "$MC_LIST"
contains "$WORK/out" "state=published"; check "central state=published" $?
printf 'kstep-core=200\n' > "$MC_CODES"
expect_rc "central mixed -> error" 1 mc 0.4.0 https://example.invalid/maven2 "$MC_LIST"
contains "$WORK/err" "::error::"; check "central mixed emits ::error::" $?
printf 'kstep-core=500\n' > "$MC_CODES"
expect_rc "central 500 -> error" 1 mc 0.4.0 https://example.invalid/maven2 "$MC_LIST"
printf 'kstep-mcp=000\n' > "$MC_CODES"
expect_rc "central 000 -> error" 1 mc 0.4.0 https://example.invalid/maven2 "$MC_LIST"
printf '' > "$MC_CODES"
for bad in "0.4" "v0.4.0" "0.4.0;x" ""; do
  expect_rc "central rejects version [$bad]" 2 mc "$bad" https://example.invalid/maven2 "$MC_LIST"
done
expect_rc "central rejects http base" 2 mc 0.4.0 http://example.invalid/maven2 "$MC_LIST"

# ---- verify-maven-artifacts (fixture repository built with python3) -------------------
if command -v python3 >/dev/null 2>&1 && command -v unzip >/dev/null 2>&1; then
  VM="$HERE/verify-maven-artifacts.sh"
  VM_LIST="$WORK/vm-artifacts.txt"
  printf 'kstep-core\nkstep-express\n' > "$VM_LIST"
  mkrepo() { # name; builds $WORK/repo-<name> with a good fixture
    python3 -I - "$WORK/repo-$1" <<'PY'
import hashlib, os, sys, zipfile
root = sys.argv[1]
arts = ["kstep-core", "kstep-express"]
POM = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
<groupId>dev.kstep</groupId><artifactId>%s</artifactId><version>1.0.0</version>
<name>%s</name><description>d</description><url>https://kstep.dev</url>
<licenses><license><name>Apache-2.0</name></license></licenses>
<developers><developer><id>ibetchvaia</id></developer></developers>
<scm><connection>c</connection><developerConnection>d</developerConnection>
<url>https://github.com/kstep-lang/kSTEP</url></scm>
<dependencies>%s</dependencies></project>"""
DEP = "<dependency><groupId>dev.kstep</groupId><artifactId>kstep-express</artifactId><version>1.0.0</version></dependency>"
def jar(path, names):
    with zipfile.ZipFile(path, "w") as z:
        for n in names:
            z.writestr(n, "x")
for a in arts:
    d = os.path.join(root, "dev/kstep", a, "1.0.0")
    os.makedirs(d)
    base = os.path.join(d, a + "-1.0.0")
    legal = ["META-INF/LICENSE", "META-INF/NOTICE"]
    main = legal + ["dev/kstep/x/A.class"]
    if a == "kstep-core":
        main.append("dev/kstep/generated/ap242v1/Product.class")
    jar(base + ".jar", main)
    jar(base + "-sources.jar", legal + ["dev/kstep/x/A.kt"])
    jar(base + "-javadoc.jar", legal)
    open(base + ".pom", "w").write(POM % (a, a, DEP if a == "kstep-core" else ""))
    open(base + ".module", "w").write('{"variants":[{"name":"apiElements"}]}')
    for f in os.listdir(d):
        p = os.path.join(d, f)
        data = open(p, "rb").read()
        for algo in ("md5", "sha1", "sha256", "sha512"):
            open(p + "." + algo, "w").write(hashlib.new(algo, data).hexdigest())
PY
  }
  rehash() { # file: rewrites checksums of a modified file
    python3 -I - "$1" <<'PY'
import hashlib, sys
p = sys.argv[1]
data = open(p, "rb").read()
for algo in ("md5", "sha1", "sha256", "sha512"):
    open(p + "." + algo, "w").write(hashlib.new(algo, data).hexdigest())
PY
  }
  CORE="dev/kstep/kstep-core/1.0.0/kstep-core-1.0.0"
  mkrepo good
  expect_rc "verify-maven good fixture" 0 bash "$VM" "$WORK/repo-good" 1.0.0 "$VM_LIST"
  mkrepo nosrc; rm "$WORK/repo-nosrc/$CORE-sources.jar"
  expect_rc "verify-maven missing sources jar" 1 bash "$VM" "$WORK/repo-nosrc" 1.0.0 "$VM_LIST"
  mkrepo extra; mkdir -p "$WORK/repo-extra/dev/kstep/kstep-cli"
  expect_rc "verify-maven extra module directory" 1 bash "$VM" "$WORK/repo-extra" 1.0.0 "$VM_LIST"
  mkrepo so
  python3 -I - "$WORK/repo-so/$CORE.jar" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "a") as z:
    z.writestr("dev/kstep/geometry/native/linux-x86-64/libkstep_occt_bridge.so", "x")
PY
  rehash "$WORK/repo-so/$CORE.jar"
  expect_rc "verify-maven native library in jar" 1 bash "$VM" "$WORK/repo-so" 1.0.0 "$VM_LIST"
  mkrepo sha; printf 'deadbeef' > "$WORK/repo-sha/$CORE.jar.sha1"
  expect_rc "verify-maven wrong checksum" 1 bash "$VM" "$WORK/repo-sha" 1.0.0 "$VM_LIST"
  mkrepo nolic
  sed -i.bak 's#<licenses>.*</licenses>##' "$WORK/repo-nolic/$CORE.pom"; rm "$WORK/repo-nolic/$CORE.pom.bak"
  rehash "$WORK/repo-nolic/$CORE.pom"
  expect_rc "verify-maven POM without licence" 1 bash "$VM" "$WORK/repo-nolic" 1.0.0 "$VM_LIST"
  mkrepo cli
  sed -i.bak 's#<artifactId>kstep-express</artifactId><version>1.0.0</version></dependency>#<artifactId>kstep-cli</artifactId><version>1.0.0</version></dependency>#' \
    "$WORK/repo-cli/$CORE.pom"; rm "$WORK/repo-cli/$CORE.pom.bak"
  rehash "$WORK/repo-cli/$CORE.pom"
  expect_rc "verify-maven POM depending on kstep-cli" 1 bash "$VM" "$WORK/repo-cli" 1.0.0 "$VM_LIST"
  mkrepo nogen
  python3 -I - "$WORK/repo-nogen/$CORE.jar" <<'PY'
import sys, zipfile
p = sys.argv[1]
with zipfile.ZipFile(p) as z:
    items = [(n, z.read(n)) for n in z.namelist() if "ap242v1" not in n]
with zipfile.ZipFile(p, "w") as z:
    for n, d in items:
        z.writestr(n, d)
PY
  rehash "$WORK/repo-nogen/$CORE.jar"
  expect_rc "verify-maven core jar without generated classes" 1 bash "$VM" "$WORK/repo-nogen" 1.0.0 "$VM_LIST"
  mkrepo asc; : > "$WORK/repo-asc/$CORE.jar.asc"
  expect_rc "verify-maven .asc without --signed" 1 bash "$VM" "$WORK/repo-asc" 1.0.0 "$VM_LIST"
else
  echo "note: python3/unzip missing, skipping verify-maven-artifacts tests" >&2
fi


# ---- docker-context (zips built with python3; no Java, no Docker) ---------------------------
if command -v python3 >/dev/null 2>&1 && command -v unzip >/dev/null 2>&1; then
  DC="$HERE/docker-context.sh"
  # mkzip <out.zip> <root> [flags...]: flags add or remove things (slip, abs, symlink, so, nolic, tk, bigfile, nobin)
  mkzip() {
    local out="$1" root="$2"; shift 2
    python3 -I - "$out" "$root" "$@" <<'PY'
import sys, zipfile
out, root, flags = sys.argv[1], sys.argv[2], set(sys.argv[3:])
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    def add(n, d=b"x", mode=0o100644):
        i = zipfile.ZipInfo(n); i.external_attr = mode << 16; z.writestr(i, d)
    native = root.endswith("-native")
    if "nobin" not in flags:
        add(root + ("/bin/kstep" if native else "/bin/kstep-cli"), b"#!/bin/sh\n", 0o100755)
    add(root + "/lib/a.jar")
    if "nolic" not in flags: add(root + "/LICENSE")
    add(root + "/NOTICE")
    if native:
        add(root + "/lib/native/linux-x86-64/libkstep_occt_bridge.so")
        add(root + "/lib/native/linux-x86-64/libkstep_planegcs_bridge.so")
    if "slip" in flags: add("../evil")
    if "abs" in flags: add("/etc/evil")
    if "symlink" in flags: add(root + "/lib/link", b"/etc/passwd", 0o120777)
    if "so" in flags: add(root + "/lib/libfoo.so")
    if "tk" in flags: add(root + "/lib/native/linux-x86-64/libTKernel.so.7.9")
    if "outside" in flags: add("other/file")
    if "bigfile" in flags: add(root + "/lib/big.bin", b"\0" * (700 * 1024 * 1024))
PY
  }
  mkzip "$WORK/dc-ok.zip" kstep-cli-1.0.0; cp "$WORK/dc-ok.zip" "$WORK/kstep-cli-1.0.0.zip"
  expect_rc "docker-context happy path" 0 bash "$DC" "$WORK/kstep-cli-1.0.0.zip" 1.0.0 "$WORK/dc-out"
  [ -x "$WORK/dc-out/kstep/bin/kstep-cli" ] && [ -f "$WORK/dc-out/kstep/LICENSE" ]; check "docker-context unpacks and sets the exec bit" $?
  expect_rc "docker-context rejects a non-empty outdir" 1 bash "$DC" "$WORK/kstep-cli-1.0.0.zip" 1.0.0 "$WORK/dc-out"
  expect_rc "docker-context rejects the wrong version" 1 bash "$DC" "$WORK/kstep-cli-1.0.0.zip" 1.0.1 "$WORK/dc-x1"
  expect_rc "docker-context rejects a malformed version" 1 bash "$DC" "$WORK/kstep-cli-1.0.0.zip" '1.0.0;x' "$WORK/dc-x2"
  expect_rc "docker-context usage error" 2 bash "$DC" "$WORK/kstep-cli-1.0.0.zip"
  for flag in slip abs symlink so nolic nobin outside; do
    mkdir -p "$WORK/dc-$flag"; mkzip "$WORK/dc-$flag/kstep-cli-1.0.0.zip" kstep-cli-1.0.0 "$flag"
    expect_rc "docker-context rejects [$flag]" 1 bash "$DC" "$WORK/dc-$flag/kstep-cli-1.0.0.zip" 1.0.0 "$WORK/dc-o-$flag"
    [ ! -e "$WORK/dc-o-$flag" ]; check "docker-context creates nothing for [$flag]" $?
  done
  mkdir -p "$WORK/dc-big"; mkzip "$WORK/dc-big/kstep-cli-1.0.0.zip" kstep-cli-1.0.0 bigfile
  expect_rc "docker-context rejects the size limit" 1 bash "$DC" "$WORK/dc-big/kstep-cli-1.0.0.zip" 1.0.0 "$WORK/dc-o-big"
  contains "$WORK/err" "limit"; check "reports the size limit" $?
  # native zip
  mkdir -p "$WORK/dc-n"; mkzip "$WORK/dc-n/kstep-1.0.0-linux-x86-64-native.zip" kstep-1.0.0-linux-x86-64-native
  expect_rc "docker-context with a native zip" 0 bash "$DC" "$WORK/kstep-cli-1.0.0.zip" 1.0.0 "$WORK/dc-nout" "$WORK/dc-n/kstep-1.0.0-linux-x86-64-native.zip"
  [ -x "$WORK/dc-nout/kstep-native/bin/kstep" ]; check "docker-context unpacks the native zip" $?
  [ -s "$WORK/dc-nout/kstep-doc/SOURCE-OFFER.txt" ] && grep -q 'kstep-cli:1.0.0-occt' "$WORK/dc-nout/kstep-doc/SOURCE-OFFER.txt" \
    && ! grep -q '@VERSION@' "$WORK/dc-nout/kstep-doc/SOURCE-OFFER.txt"; check "docker-context writes the source offer with the version" $?
  [ -f "$WORK/dc-nout/kstep-doc/LICENSE" ] && [ -f "$WORK/dc-nout/kstep-doc/NOTICE" ]; check "docker-context copies LICENSE and NOTICE into kstep-doc" $?
  [ ! -e "$WORK/dc-out/kstep-doc" ]; check "docker-context without a native zip creates no kstep-doc" $?
  mkdir -p "$WORK/dc-notpl"; cp "$DC" "$WORK/dc-notpl/docker-context.sh"
  expect_rc "docker-context fails without the source offer template" 1 bash "$WORK/dc-notpl/docker-context.sh" "$WORK/kstep-cli-1.0.0.zip" 1.0.0 "$WORK/dc-notpl-out" "$WORK/dc-n/kstep-1.0.0-linux-x86-64-native.zip"
  contains "$WORK/err" "source offer template"; check "docker-context reports the missing template" $?
  mkdir -p "$WORK/dc-ntk"; mkzip "$WORK/dc-ntk/kstep-1.0.0-linux-x86-64-native.zip" kstep-1.0.0-linux-x86-64-native tk
  expect_rc "docker-context rejects libTK in the native zip" 1 bash "$DC" "$WORK/kstep-cli-1.0.0.zip" 1.0.0 "$WORK/dc-ntk-out" "$WORK/dc-ntk/kstep-1.0.0-linux-x86-64-native.zip"
  contains "$WORK/err" "libTK"; check "reports libTK" $?
else
  echo "note: python3/unzip missing, skipping docker-context tests" >&2
fi

# ---- verify-docker-image (docker replaced by a stub) -----------------------------------------
VI="$HERE/verify-docker-image.sh"
mkdir -p "$WORK/vi-fixtures"; : > "$WORK/vi-fixtures/hello-assembly.kstep.kts"
cat > "$WORK/docker-stub" <<'STUB'
#!/usr/bin/env bash
# STUB_OCCT=1 switches the defaults to a healthy OCCT image. Overrides: STUB_USER, STUB_VERSION_LABEL, STUB_VERSION_OUT,
# STUB_LIBS, STUB_UID, STUB_DU_KB, STUB_ENTRY, STUB_VARIANT, STUB_LICENSES, STUB_DOCPROBE (message = probe fails),
# STUB_LDD, STUB_TKS (libTK files found under /opt/kstep), STUB_STEP_BODY.
if [ -n "${STUB_OCCT:-}" ]; then
  D_ENTRY=/opt/kstep/bin/kstep; D_VARIANT=occt
  D_LIC="Apache-2.0 AND LGPL-2.1-only WITH OCCT-exception-1.0 AND LGPL-2.0-or-later"
  D_VOUT=$'kstep 1.0.0\nocct: available 7.9.3\nplanegcs: available abc'; D_DU=800000
else
  D_ENTRY=/opt/kstep/bin/kstep-cli; D_VARIANT=jvm; D_LIC=Apache-2.0; D_VOUT="kstep 1.0.0"; D_DU=420000
fi
D_LDD=$'\tlinux-vdso.so.1 (0x00007ffd)\n\tlibTKernel.so.7.9 => /usr/lib/x86_64-linux-gnu/libTKernel.so.7.9 (0x0000)\n\tlibc.so.6 => /lib/x86_64-linux-gnu/libc.so.6 (0x0000)'
case "$1" in
  image)
    fmt="$4"
    case "$fmt" in
      *Config.User*) printf '%s\n' "${STUB_USER-10001:10001}" ;;
      *WorkingDir*) echo /work ;;
      *Entrypoint*) printf '%s\n' "${STUB_ENTRY-$D_ENTRY}" ;;
      *image.variant*) printf '%s\n' "${STUB_VARIANT-$D_VARIANT}" ;;
      *image.version*) printf '%s\n' "${STUB_VERSION_LABEL-1.0.0}" ;;
      *image.licenses*) printf '%s\n' "${STUB_LICENSES-$D_LIC}" ;;
    esac
    exit 0 ;;
  run)
    shift
    outhost=""
    while [ "$#" -gt 0 ]; do
      case "$1" in
        --entrypoint) ep="$2"; shift 2 ;;
        -v) case "$2" in *:/out) outhost="${2%:/out}" ;; esac; shift 2 ;;
        --user|--tmpfs|--platform) shift 2 ;;
        --rm|--read-only) shift ;;
        *) break ;;
      esac
    done
    shift # the image
    if [ "${ep:-}" = "id" ]; then printf '%s\n' "${STUB_UID-10001}"; exit 0; fi
    if [ "${ep:-}" = "/bin/sh" ]; then
      case "$*" in
        *"du -sxk"*) printf '%s\n' "${STUB_DU_KB-$D_DU}" ;;
        *"ldd "*) printf '%s\n' "${STUB_LDD-$D_LDD}" ;;
        *copyright*) if [ -n "${STUB_DOCPROBE:-}" ]; then echo "$STUB_DOCPROBE"; exit 1; fi ;;
        *"find /opt/kstep"*) printf '%s' "${STUB_TKS-}" ;;
        *) printf '%s' "${STUB_LIBS-}" ;;
      esac
      exit 0
    fi
    case "${1:-}" in
      --version) printf '%s\n' "${STUB_VERSION_OUT-$D_VOUT}" ;;
      export)
        out="${*##*--out }"; [ -n "$outhost" ] && printf '%s\n' "${STUB_STEP_BODY-ISO-10303-21
MANIFOLD_SOLID_BREP}" > "$outhost/$(basename "$out")" ;;
      render)
        out="${*##*--out }"; [ -n "$outhost" ] && echo solid > "$outhost/$(basename "$out")" ;;
      import)
        echo '{"errorKind":"geometry_unavailable"}'; exit 1 ;;
    esac
    exit 0 ;;
esac
exit 3
STUB
chmod +x "$WORK/docker-stub"
: > "$WORK/vi-fixtures/export-box-20x30x40.kstep.kts"
vi() { DOCKER="$WORK/docker-stub" bash "$VI" img:1 1.0.0 "$WORK/vi-fixtures" --quick; }
expect_rc "verify-docker-image happy path (quick)" 0 vi
contains "$WORK/out" "OK:"; check "verify-docker-image prints OK" $?
STUB_USER=root expect_rc "verify-docker-image rejects user root" 1 vi
STUB_USER='' expect_rc "verify-docker-image rejects an empty user" 1 vi
STUB_VERSION_LABEL=0.9.0 expect_rc "verify-docker-image rejects a wrong version label" 1 vi
STUB_VERSION_OUT="kstep 0.9.0" expect_rc "verify-docker-image rejects a wrong --version" 1 vi
STUB_UID=0 expect_rc "verify-docker-image rejects uid 0" 1 vi
STUB_DU_KB=600000 expect_rc "verify-docker-image rejects an unpacked image over the limit" 1 vi
contains "$WORK/err" "soft limit"; check "reports the size limit of the image" $?
STUB_DU_KB=abc expect_rc "verify-docker-image rejects a garbled size measurement" 1 vi
STUB_LIBS=/usr/lib/libTKernel.so expect_rc "verify-docker-image rejects libTK in the JVM image" 1 vi
contains "$WORK/err" "native libraries"; check "reports native libraries in the image" $?
STUB_VARIANT=occt expect_rc "verify-docker-image rejects an occt-labelled image without --occt" 1 vi
contains "$WORK/err" "dev.kstep.image.variant"; check "reports the variant label mismatch (jvm side)" $?
expect_rc "verify-docker-image usage error" 2 bash "$VI" img:1
# the JVM image in full mode (export under the hardened flags, import reports geometry_unavailable)
viF() { DOCKER="$WORK/docker-stub" bash "$VI" img:1 1.0.0 "$WORK/vi-fixtures"; }
STUB_STEP_BODY=ISO-10303-21 expect_rc "verify-docker-image happy path (full, jvm)" 0 viF
# the OCCT image
vio() { STUB_OCCT=1 DOCKER="$WORK/docker-stub" bash "$VI" img:1 1.0.0 "$WORK/vi-fixtures" --occt "$@"; }
expect_rc "verify-docker-image occt happy path (full)" 0 vio
expect_rc "verify-docker-image occt happy path (quick)" 0 vio --quick
STUB_VARIANT=jvm expect_rc "verify-docker-image --occt rejects variant jvm" 1 vio
contains "$WORK/err" "dev.kstep.image.variant"; check "reports the variant label mismatch (occt side)" $?
STUB_LICENSES=Apache-2.0 expect_rc "verify-docker-image --occt rejects a licence label without the LGPL" 1 vio
contains "$WORK/err" "LGPL-2.1-only WITH OCCT-exception-1.0"; check "reports the missing LGPL in the licence label" $?
STUB_DOCPROBE="missing /usr/share/doc/libocct-ocaf-7.9/copyright" expect_rc "verify-docker-image --occt rejects a missing copyright file" 1 vio
contains "$WORK/out" "libocct-ocaf-7.9/copyright"; check "shows which licence file is missing" $?
STUB_LDD=$'\tlibTKernel.so.7.9 => not found' expect_rc "verify-docker-image --occt rejects an unresolved library" 1 vio
contains "$WORK/err" "unresolved"; check "reports the unresolved library" $?
STUB_LDD=$'\tlibTKernel.so.7.9 => /opt/kstep/lib/libTKernel.so.7.9 (0x0)' expect_rc "verify-docker-image --occt rejects libTKernel outside the distribution path" 1 vio
contains "$WORK/err" "does not resolve to /usr/lib/x86_64-linux-gnu"; check "reports libTKernel from the wrong path" $?
STUB_TKS=/opt/kstep/lib/libTKernel.so.7.9 expect_rc "verify-docker-image --occt rejects bundled libTK under /opt/kstep" 1 vio
STUB_STEP_BODY=ISO-10303-21 expect_rc "verify-docker-image --occt rejects a STEP file without MANIFOLD_SOLID_BREP" 1 vio
contains "$WORK/err" "MANIFOLD_SOLID_BREP"; check "reports the missing solid" $?
STUB_DU_KB=1100000 expect_rc "verify-docker-image --occt rejects an image over the occt limit" 1 vio
contains "$WORK/err" "KSTEP_MAX_OCCT_IMAGE_MB"; check "reports the occt size limit" $?
STUB_DU_KB=1100000 KSTEP_MAX_OCCT_IMAGE_MB=2000 expect_rc "verify-docker-image --occt honours KSTEP_MAX_OCCT_IMAGE_MB" 0 vio --quick
STUB_ENTRY=/opt/kstep/bin/kstep-cli expect_rc "verify-docker-image --occt rejects the JVM entrypoint" 1 vio

# ---- Dockerfile structure and drift against the Debian dependencies (ADR-0103) ------------------------------
DF="$HERE/../../Dockerfile"
if [ -f "$DF" ]; then
  [ "$(grep -E '^FROM ' "$DF" | tail -n 1 | sed 's/.* AS //')" = "jvm" ]; check "Dockerfile: the last stage is jvm (the default target)" $?
  [ "$(grep -cE '^ARG (JRE|OCCT_BASE)_IMAGE=.*@sha256:[0-9a-f]{64}$' "$DF")" = "2" ]; check "Dockerfile: both base images are pinned by digest" $?
  grep -q 'uname -m.*x86_64' "$DF"; check "Dockerfile: the occt stage refuses non-amd64 builds" $?
  [ "$(grep -c 'dev.kstep.image.variant=' "$DF")" = "2" ]; check "Dockerfile: both stages set dev.kstep.image.variant" $?
  grep -q 'dev.kstep.image.variant="occt"' "$DF" && grep -q 'dev.kstep.image.variant="jvm"' "$DF"; check "Dockerfile: variant values occt and jvm" $?
  ! grep -vE '^[[:space:]]*#' "$DF" | grep -qE 'rm .*(/usr/share/doc|common-licenses)|dpkg\.cfg\.d|unminimize'; check "Dockerfile: licence texts of the distribution are not removed" $?
  grep -q 'LGPL-2.1-only WITH OCCT-exception-1.0' "$DF"; check "Dockerfile: occt licence label names the LGPL and the OCCT exception" $?
  grep -q 'COPY .*kstep-doc/ /usr/share/doc/kstep/' "$DF" && grep -q 'OCCT-PACKAGES.txt' "$DF"; check "Dockerfile: source offer and package list go to /usr/share/doc/kstep" $?
  DF_PKGS="$(grep -vE '^[[:space:]]*#' "$DF" | grep -oE 'libocct-[a-z-]+-7\.9' | sort -u | tr '\n' ' ')"
  DEB_PKGS="$(grep -vE '^[[:space:]]*#' "$HERE/deb-depends.txt" | grep -oE 'libocct-[a-z-]+-7\.9' | sort -u | tr '\n' ' ')"
  [ -n "$DF_PKGS" ] && [ "$DF_PKGS" = "$DEB_PKGS" ]; check "drift: the OCCT packages of the Dockerfile equal deb-depends.txt" $?
fi

# ---- docker-image-state (docker replaced by a stub) -------------------------------------------
IS="$HERE/docker-image-state.sh"
REV1="1111111111111111111111111111111111111111"
cat > "$WORK/docker-state-stub" <<'STUB'
#!/usr/bin/env bash
# STUB_MODE: same | other | mixed | mixedvar | novariant | single | notfound | denied.  STUB_VARIANT: the variant label (default jvm).
R1=1111111111111111111111111111111111111111; R2=2222222222222222222222222222222222222222
V="${STUB_VARIANT:-jvm}"
lab() { printf '{"config":{"Labels":{"org.opencontainers.image.revision":"%s","dev.kstep.image.variant":"%s"}}}' "$1" "$2"; }
case "${STUB_MODE:-same}" in
  same) printf '{"image":{"linux/amd64":%s,"linux/arm64":%s}}\n' "$(lab $R1 "$V")" "$(lab $R1 "$V")" ;;
  other) printf '{"image":{"linux/amd64":%s}}\n' "$(lab $R2 "$V")" ;;
  mixed) printf '{"image":{"linux/amd64":%s,"linux/arm64":%s}}\n' "$(lab $R1 "$V")" "$(lab $R2 "$V")" ;;
  mixedvar) printf '{"image":{"linux/amd64":%s,"linux/arm64":%s}}\n' "$(lab $R1 jvm)" "$(lab $R1 occt)" ;;
  novariant) printf '{"image":{"linux/amd64":{"config":{"Labels":{"org.opencontainers.image.revision":"%s"}}}}}\n' $R1 ;;
  single) printf '{"name":"x","image":%s}\n' "$(lab $R1 "$V")" ;;
  notfound) echo "ghcr.io/x/y:1.0.0: not found" >&2; exit 1 ;;
  denied) echo "denied: permission_denied" >&2; exit 1 ;;
esac
STUB
chmod +x "$WORK/docker-state-stub"
st() { DOCKER="$WORK/docker-state-stub" bash "$IS" ghcr.io/x/y:1.0.0 "$REV1" "${1:-jvm}"; }
STUB_MODE=same expect_rc "image-state same revision" 0 st
contains "$WORK/out" "state=same"; check "image-state reports same" $?
STUB_MODE=same STUB_VARIANT=occt expect_rc "image-state same revision, occt" 0 st occt
contains "$WORK/out" "state=same"; check "image-state reports same for occt" $?
STUB_MODE=other expect_rc "image-state other revision" 0 st
contains "$WORK/out" "state=different"; check "image-state reports different" $?
STUB_MODE=mixed expect_rc "image-state mixed revisions" 0 st
contains "$WORK/out" "state=different"; check "image-state reports mixed as different" $?
STUB_MODE=same STUB_VARIANT=jvm expect_rc "image-state wrong variant (jvm image probed as occt)" 0 st occt
contains "$WORK/out" "state=different"; check "image-state reports the wrong variant as different" $?
STUB_MODE=same STUB_VARIANT=occt expect_rc "image-state wrong variant (occt image probed as jvm)" 0 st jvm
contains "$WORK/out" "state=different"; check "image-state reports an occt image under the jvm tag as different" $?
STUB_MODE=novariant expect_rc "image-state missing variant label" 0 st
contains "$WORK/out" "state=different"; check "image-state reports a missing variant label as different" $?
STUB_MODE=mixedvar expect_rc "image-state mixed variants across platforms" 0 st
contains "$WORK/out" "state=different"; check "image-state reports mixed variants as different" $?
STUB_MODE=single STUB_VARIANT=occt expect_rc "image-state single manifest (occt)" 0 st occt
contains "$WORK/out" "state=same"; check "image-state handles a single manifest" $?
STUB_MODE=single STUB_VARIANT=occt expect_rc "image-state single manifest, wrong variant" 0 st jvm
contains "$WORK/out" "state=different"; check "image-state single manifest of the wrong variant is different" $?
STUB_MODE=notfound expect_rc "image-state absent" 0 st
contains "$WORK/out" "state=absent"; check "image-state reports absent" $?
STUB_MODE=denied expect_rc "image-state auth error is not absent" 1 st
expect_rc "image-state rejects a malformed revision" 2 bash "$IS" ghcr.io/x/y:1.0.0 abc jvm
expect_rc "image-state rejects an invalid variant" 2 bash "$IS" ghcr.io/x/y:1.0.0 "$REV1" arm
expect_rc "image-state requires the variant" 2 bash "$IS" ghcr.io/x/y:1.0.0 "$REV1"

# ---- build-deb (zips built with python3; negative cases run everywhere, the build needs dpkg-deb) ----------
if command -v python3 >/dev/null 2>&1 && command -v unzip >/dev/null 2>&1; then
  BD="$HERE/build-deb.sh"
  # mkdebzip <out.zip> <version> [flags...]: slip abs symlink extra tk runtime so3 nobridge nolauncher dup macl noelf wrongjar wrongroot
  mkdebzip() {
    local out="$1" ver="$2"; shift 2
    python3 -I -W ignore - "$out" "$ver" "$@" <<'PY'
import sys, zipfile
out, ver, flags = sys.argv[1], sys.argv[2], set(sys.argv[3:])
root = "kstep-%s-linux-x86-64-native" % ver
if "wrongroot" in flags: root = "kstep-9.9.9-linux-x86-64-native"
elf = b"\x7fELF\x02\x01\x01" + b"\0" * 11 + b"\x3e\x00" + b"\0" * 32
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    def add(n, d=b"x", mode=0o100644):
        i = zipfile.ZipInfo(n); i.external_attr = mode << 16; z.writestr(i, d)
    plat = "macos-aarch64" if "macl" in flags else "linux-x86-64"
    if "nolauncher" not in flags:
        add(root + "/bin/kstep", ('#!/bin/sh\nif [ "$PLATFORM" != "%s" ]; then exit 2; fi\n' % plat).encode(), 0o100755)
    add(root + "/lib/kstep-cli-%s.jar" % ("9.9.9" if "wrongjar" in flags else ver))
    add(root + "/NATIVE-README.txt"); add(root + "/LICENSE", b"Apache License\n\nText\n"); add(root + "/NOTICE")
    if "nobridge" not in flags:
        add(root + "/lib/native/linux-x86-64/libkstep_occt_bridge.so", b"notelf" if "noelf" in flags else elf)
        add(root + "/lib/native/linux-x86-64/libkstep_planegcs_bridge.so", elf)
    if "extra" in flags: add(root + "/evil.sh")
    if "slip" in flags: add("../escape")
    if "abs" in flags: add("/etc/evil")
    if "symlink" in flags: add(root + "/lib/link", b"/etc/passwd", 0o120777)
    if "tk" in flags: add(root + "/lib/native/linux-x86-64/libTKernel.so.7.9")
    if "runtime" in flags: add(root + "/runtime/bin/java")
    if "so3" in flags: add(root + "/lib/native/linux-x86-64/libthird.so")
    if "dup" in flags: add(root + "/NOTICE")
PY
  }
  # The stub bridges only carry an ELF header, so strip would reject them; a real strip run is covered by the CI gate job.
  export STRIP=true
  mkdir -p "$WORK/bd-ok" "$WORK/bd-out"
  BZ="$WORK/bd-ok/kstep-0.6.0-linux-x86-64-native.zip"
  mkdebzip "$BZ" 0.6.0
  expect_rc "build-deb: no arguments" 2 bash "$BD"
  expect_rc "build-deb: two arguments" 2 bash "$BD" "$BZ" 0.6.0
  expect_rc "build-deb: four arguments" 2 bash "$BD" "$BZ" 0.6.0 "$WORK/bd-out" extra
  for bad in '0.6.0;touch '"$WORK"'/pwned' '0.6.0$(touch '"$WORK"'/pwned)' $'0.6.0\n' v0.6.0 01.0.0 0.6.0-rc1 "" "0.6.0 "; do
    expect_rc "build-deb rejects version [$bad]" 2 bash "$BD" "$BZ" "$bad" "$WORK/bd-out"
  done
  [ ! -e "$WORK/pwned" ]; check "build-deb: no command injection through the version" $?
  expect_rc "build-deb: zip name does not match the version" 2 bash "$BD" "$BZ" 0.6.1 "$WORK/bd-out"
  expect_rc "build-deb: missing out-dir" 2 bash "$BD" "$BZ" 0.6.0 "$WORK/does-not-exist"
  SOURCE_DATE_EPOCH=abc expect_rc "build-deb: SOURCE_DATE_EPOCH=abc" 2 bash "$BD" "$BZ" 0.6.0 "$WORK/bd-out"
  expect_rc "build-deb: missing zip" 2 bash "$BD" "$WORK/bd-ok/kstep-0.6.1-linux-x86-64-native.zip" 0.6.1 "$WORK/bd-out"
  for flag in extra slip abs symlink tk runtime so3 nobridge nolauncher dup macl noelf wrongjar wrongroot; do
    mkdir -p "$WORK/bd-$flag" "$WORK/bd-o-$flag"
    mkdebzip "$WORK/bd-$flag/kstep-0.6.0-linux-x86-64-native.zip" 0.6.0 "$flag"
    expect_rc "build-deb rejects [$flag]" 1 bash "$BD" "$WORK/bd-$flag/kstep-0.6.0-linux-x86-64-native.zip" 0.6.0 "$WORK/bd-o-$flag"
    [ -z "$(ls -A "$WORK/bd-o-$flag")" ]; check "build-deb leaves nothing behind for [$flag]" $?
  done
else
  echo "note: python3/unzip missing, skipping build-deb tests" >&2
fi

# ---- build-deb / verify-deb happy path and negatives (need dpkg-deb, md5sum and GNU touch/date: Debian/Ubuntu) ----
VD="$HERE/verify-deb.sh"
if command -v python3 >/dev/null 2>&1 && command -v dpkg-deb >/dev/null 2>&1 && command -v md5sum >/dev/null 2>&1 \
  && date -d @0 >/dev/null 2>&1; then
  mkdir -p "$WORK/hp1" "$WORK/hp2"
  SOURCE_DATE_EPOCH=1700000000 expect_rc "build-deb happy path" 0 bash "$BD" "$BZ" 0.6.0 "$WORK/hp1"
  GOOD="$WORK/hp1/kstep_0.6.0_amd64.deb"
  [ -f "$GOOD" ]; check "build-deb wrote kstep_0.6.0_amd64.deb" $?
  expect_rc "verify-deb accepts the built package" 0 bash "$VD" "$GOOD" 0.6.0
  SOURCE_DATE_EPOCH=1700000000 bash "$BD" "$BZ" 0.6.0 "$WORK/hp2" >/dev/null 2>&1
  [ "$(sha256sum "$GOOD" | cut -d' ' -f1)" = "$(sha256sum "$WORK/hp2/kstep_0.6.0_amd64.deb" | cut -d' ' -f1)" ]
  check "build-deb is reproducible with a fixed SOURCE_DATE_EPOCH" $?
  expect_rc "checksum.sh on the .deb" 0 bash "$HERE/checksum.sh" "$GOOD"
  grep -qE '^[0-9a-f]{64}  kstep_0\.6\.0_amd64\.deb$' "$GOOD.sha256"; check "the .deb checksum has the sha256sum format" $?
  expect_rc "verify-deb rejects a wrong version argument" 2 bash "$VD" "$GOOD" 0.6.1
  cp "$GOOD" "$WORK/kstep_0.6.1_amd64.deb"
  expect_rc "verify-deb rejects a file name with another version" 2 bash "$VD" "$WORK/kstep_0.6.1_amd64.deb" 0.6.0
  # mutate <name> <shell-snippet run inside the unpacked tree>: rebuild the package and verify it fails
  mutate() {
    local name="$1" snippet="$2" t="$WORK/mut-$1"
    rm -rf "$t"; mkdir -p "$t/out"
    dpkg-deb -R "$GOOD" "$t/tree"
    ( cd "$t/tree" && eval "$snippet" )
    dpkg-deb --root-owner-group -Zxz -b "$t/tree" "$t/out/kstep_0.6.0_amd64.deb" >/dev/null 2>&1
    expect_rc "verify-deb rejects [$name]" 1 bash "$VD" "$t/out/kstep_0.6.0_amd64.deb" 0.6.0
  }
  mutate wrong-version "sed -i 's/^Version: .*/Version: 0.6.1/' DEBIAN/control"
  mutate wrong-package "sed -i 's/^Package: .*/Package: other/' DEBIAN/control"
  mutate wrong-arch "sed -i 's/^Architecture: .*/Architecture: arm64/' DEBIAN/control"
  mutate no-occt-depends "sed -i 's/libocct-ocaf-7.9 (>= 7.9.2+dfsg), //; s/, libocct-ocaf-7.9 (>= 7.9.2+dfsg)//' DEBIAN/control"
  mutate postinst "printf '#!/bin/sh\nexit 0\n' > DEBIAN/postinst && chmod 0755 DEBIAN/postinst"
  mutate mode-0777 "chmod 0777 usr/lib/kstep/lib/kstep-cli-0.6.0.jar"
  mutate setuid "chmod 4755 usr/lib/kstep/bin/kstep"
  mutate etc-file "mkdir -p etc && echo x > etc/foo"
  mutate wrong-symlink "rm usr/bin/kstep && ln -s /bin/sh usr/bin/kstep"
  mutate third-so "echo x > usr/lib/kstep/lib/native/linux-x86-64/libthird.so"
  mutate bundled-occt "echo x > usr/lib/kstep/lib/native/linux-x86-64/libTKernel.so.7.9"
  mutate no-copyright "rm usr/share/doc/kstep/copyright"
  mutate bad-md5 "echo tamper >> usr/share/doc/kstep/NOTICE"
  if [ "$(id -u)" = "0" ]; then
    t="$WORK/mut-owner"; mkdir -p "$t/out"; dpkg-deb -R "$GOOD" "$t/tree"; chown -R 1234:1234 "$t/tree/usr"
    dpkg-deb -Zxz -b "$t/tree" "$t/out/kstep_0.6.0_amd64.deb" >/dev/null 2>&1
    expect_rc "verify-deb rejects [files not owned by root]" 1 bash "$VD" "$t/out/kstep_0.6.0_amd64.deb" 0.6.0
  fi
else
  echo "SKIP: build-deb/verify-deb happy path and negatives need dpkg-deb, GNU date/touch (run in ubuntu:26.04, see docs/building.adoc)" >&2
fi
expect_rc "verify-deb: usage" 2 bash "$VD"
expect_rc "verify-deb: invalid version" 2 bash "$VD" "$WORK/none.deb" '0.6.0;x'

# ---- apt-payload ----------------------------------------------------------------------------------------------
AP="$HERE/apt-payload.sh"
if command -v jq >/dev/null 2>&1; then
  mkdir -p "$WORK/ap"
  printf 'debian-package-bytes' > "$WORK/ap/kstep_0.6.0_amd64.deb"
  bash "$HERE/checksum.sh" "$WORK/ap/kstep_0.6.0_amd64.deb" >/dev/null
  expect_rc "apt-payload happy path" 0 bash "$AP" "$WORK/ap" 0.6.0 kstep-lang/kSTEP
  [ "$(jq -r '.deb.name' "$WORK/out")" = "kstep_0.6.0_amd64.deb" ]; check "apt-payload deb.name" $?
  [ "$(jq -r '.tag' "$WORK/out")" = "v0.6.0" ]; check "apt-payload tag" $?
  [ "$(jq -r '.deb.url' "$WORK/out")" = "https://github.com/kstep-lang/kSTEP/releases/download/v0.6.0/kstep_0.6.0_amd64.deb" ]; check "apt-payload deb.url" $?
  [ "$(jq -r '.deb.sha256' "$WORK/out")" = "$(cut -d' ' -f1 "$WORK/ap/kstep_0.6.0_amd64.deb.sha256")" ]; check "apt-payload deb.sha256" $?
  cp -r "$WORK/ap" "$WORK/ap-bad"; printf 'tampered' > "$WORK/ap-bad/kstep_0.6.0_amd64.deb"
  expect_rc "apt-payload rejects a checksum mismatch" 1 bash "$AP" "$WORK/ap-bad" 0.6.0 kstep-lang/kSTEP
  cp -r "$WORK/ap" "$WORK/ap-other"; sed -i.bak 's/kstep_0.6.0_amd64.deb/other.deb/' "$WORK/ap-other/kstep_0.6.0_amd64.deb.sha256"
  expect_rc "apt-payload rejects a .sha256 that names another file" 1 bash "$AP" "$WORK/ap-other" 0.6.0 kstep-lang/kSTEP
  expect_rc "apt-payload rejects a missing .deb" 1 bash "$AP" "$WORK" 0.6.0 kstep-lang/kSTEP
  expect_rc "apt-payload rejects an invalid version" 2 bash "$AP" "$WORK/ap" '0.6.0;x' kstep-lang/kSTEP
  expect_rc "apt-payload rejects an invalid repository" 2 bash "$AP" "$WORK/ap" 0.6.0 'a/b;c'
  expect_rc "apt-payload usage" 2 bash "$AP" "$WORK/ap"
else
  echo "note: jq missing, skipping apt-payload tests" >&2
fi

# ---- release.yml invariants ------------------------------------------------------------------
# ---- Depends drift-check helpers (literal matching, ldd line parsing) ----
. "$HERE/deb-drift-lib.sh"
DEP='openjdk-21-jre-headless | java-runtime-headless (>= 21), libc6 (>= 2.39), libstdc++6, libgcc-s1, libocct-foundation-7.9t64'
depends_has_pkg "$DEP" libstdc++6; check "drift: libstdc++6 found literally in Depends" $?
depends_has_pkg "$DEP" libocct-foundation-7.9t64; check "drift: libocct-foundation-7.9t64 found (dots literal)" $?
depends_has_pkg "$DEP" java-runtime-headless; check "drift: alternative java-runtime-headless found" $?
depends_has_pkg "$DEP" libc6; check "drift: version constraint stripped (libc6)" $?
! depends_has_pkg "$DEP" libstdcxx6; check "drift: no regex wildcard match for +" $?
! depends_has_pkg "$DEP" libocct-foundation-7X9t64; check "drift: dot is not a wildcard" $?
! depends_has_pkg "$DEP" libgcc; check "drift: no substring match" $?
! depends_has_pkg "libc6, libgcc-s1" libstdc++6; check "drift: missing package is reported absent" $?
LDD_OUT=$'\tlinux-vdso.so.1 (0x00007ffd)\n\tlibstdc++.so.6 => /lib/x86_64-linux-gnu/libstdc++.so.6 (0x0000)\n\t/lib64/ld-linux-x86-64.so.2 (0x0000)\n\tlibm.so.6 => not found'
[ "$(printf '%s\n' "$LDD_OUT" | ldd_resolve libstdc++.so.6)" = "/lib/x86_64-linux-gnu/libstdc++.so.6" ]; check "drift: ldd '=>' line resolved" $?
[ "$(printf '%s\n' "$LDD_OUT" | ldd_resolve ld-linux-x86-64.so.2)" = "/lib64/ld-linux-x86-64.so.2" ]; check "drift: ldd loader line without '=>' resolved" $?
[ -z "$(printf '%s\n' "$LDD_OUT" | ldd_resolve libm.so.6)" ]; check "drift: 'not found' is not resolved" $?
[ -z "$(printf '%s\n' "$LDD_OUT" | ldd_resolve libz.so.1)" ]; check "drift: unknown library is not resolved" $?
DPKG_DIV=$'diversion by libc6 from: /lib64/ld-linux-x86-64.so.2\ndiversion by libc6 to: /lib64/ld-linux-x86-64.so.2.usr-is-merged\nlibc6:amd64: /usr/lib/x86_64-linux-gnu/ld-linux-x86-64.so.2'
[ "$(printf '%s\n' "$DPKG_DIV" | dpkg_owner_pkg)" = "libc6" ]; check "drift: dpkg -S diversion lines skipped, owner is libc6" $?
[ "$(printf '%s\n' "$DPKG_DIV" | head -n 2 | dpkg_owner_pkg)" = "" ]; check "drift: diversion-only output yields no owner" $?
[ "$(printf 'libstdc++6:amd64: /lib/x86_64-linux-gnu/libstdc++.so.6\n' | dpkg_owner_pkg)" = "libstdc++6" ]; check "drift: arch qualifier and '+' in name handled" $?
[ "$(printf 'kstep: /usr/bin/kstep\n' | dpkg_owner_pkg)" = "kstep" ]; check "drift: plain owner line" $?
[ -z "$(printf 'dpkg-query: no path found matching pattern /x\n' | dpkg_owner_pkg)" ]; check "drift: no owner -> empty" $?

WF="$HERE/../../.github/workflows/release.yml"
if [ -f "$WF" ]; then
  # ---- container push policy (ADR-0101, ADR-0103): which images may be pushed, with which tags, from which job ----
  # check_docker_push_policy <workflow>: prints the violated rules to stderr, returns 1 on any violation. Comments are
  # ignored and backslash continuations are joined first, so a rule sees a whole command.
  check_docker_push_policy() {
    local wf="$1" bad=0 j ref
    j="$(grep -vE '^[[:space:]]*#' "$wf" | awk '{ l=$0; while (l ~ /\\[ \t]*$/ && (getline n) > 0) { sub(/\\[ \t]*$/, "", l); sub(/^[ \t]+/, "", n); l = l " " n } print l }')"
    # (a) every buildx --push is the JVM image for both platforms with TAGS; the OCCT image is never rebuilt for the push
    while IFS= read -r ref; do
      [ -n "$ref" ] || continue
      if printf '%s\n' "$ref" | grep -q -- '--platform linux/amd64,linux/arm64 --target jvm .*"\${TAGS\[@\]}"'; then continue; fi
      echo "policy (a): unexpected push: $ref" >&2; bad=1
    done <<<"$(printf '%s\n' "$j" | grep -- '--push' || true)"
    # (a2) the OCCT image is pushed with `docker push` of the already verified local image, only under its two tags
    while IFS= read -r ref; do
      [ -n "$ref" ] || continue
      case "$ref" in
        'docker push "$IMAGE:$VERSION-occt"'|'docker push "$IMAGE:latest-occt"') ;;
        *) echo "policy (a2): unexpected docker push: $ref" >&2; bad=1 ;;
      esac
    done <<<"$(printf '%s\n' "$j" | sed -E 's/^[[:space:]]+//' | grep '^docker push' || true)"
    printf '%s\n' "$j" | grep -q 'docker tag kstep-ci:occt "\$IMAGE:\$VERSION-occt"' || { echo "policy (a2): the verified image is not what gets tagged" >&2; bad=1; }
    # (b) the occt target never meets arm64
    if printf '%s\n' "$j" | grep -- '--target occt' | grep -q 'arm64'; then echo "policy (b): occt with arm64" >&2; bad=1; fi
    # (c) the image references are exactly the four known tags
    local got want
    got="$(printf '%s\n' "$j" | grep -oE '\$IMAGE:[$A-Za-z0-9_{}.-]+' | sort -u | tr '\n' ' ')"
    want='$IMAGE:$VERSION $IMAGE:$VERSION-occt $IMAGE:latest $IMAGE:latest-occt '
    [ "$got" = "$want" ] || { echo "policy (c): image references are [$got], expected [$want]" >&2; bad=1; }
    # (d) imagetools create only retags latest <- version and latest-occt <- version-occt
    while IFS= read -r ref; do
      [ -n "$ref" ] || continue
      case "$ref" in
        *'imagetools create -t "$IMAGE:latest" "$IMAGE:$VERSION"') ;;
        *'imagetools create -t "$IMAGE:latest-occt" "$IMAGE:$VERSION-occt"') ;;
        *) echo "policy (d): unexpected imagetools create: $ref" >&2; bad=1 ;;
      esac
    done <<<"$(printf '%s\n' "$j" | grep 'imagetools create' || true)"
    # (e) pushing and retagging only in job docker-publish; (g) packages: write once, in that job
    local jobs
    jobs="$(grep -vE '^[[:space:]]*#' "$wf" | awk '/^  [a-z-]+:$/ {job=$1} /--push|imagetools create|docker push/ {print "push " job} /packages: write/ {print "write " job}' | sort | uniq -c | tr -s ' ' | tr '\n' ';')"
    case "$jobs" in
      *"push docker-build"*|*"push build"*|*"push publish:"*) echo "policy (e): push/retag outside docker-publish: $jobs" >&2; bad=1 ;;
    esac
    [ "$(grep -vE '^[[:space:]]*#' "$wf" | grep -c 'packages: write')" = "1" ] || { echo "policy (g): packages: write must appear exactly once" >&2; bad=1; }
    printf '%s' "$jobs" | grep -q 'write docker-publish:' || { echo "policy (g): packages: write is not in docker-publish" >&2; bad=1; }
    printf '%s' "$jobs" | grep -q 'push docker-publish:' || { echo "policy (e): no push in docker-publish" >&2; bad=1; }
    # (f) the image name is defined exactly once
    [ "$(grep -vE '^[[:space:]]*#' "$wf" | grep -c 'IMAGE: ghcr.io/kstep-lang/kstep-cli$')" = "1" ] || { echo "policy (f): IMAGE must be defined once as ghcr.io/kstep-lang/kstep-cli" >&2; bad=1; }
    return "$bad"
  }
  check_docker_push_policy "$WF" 2>"$WORK/policy.err"; check "release.yml container push policy holds (targets, platforms, tags, jobs)" $?
  # Mutation tests: every deviation of the original must be caught.
  policy_mutant() { # <name> <sed expression>
    sed -e "$2" "$WF" > "$WORK/wf-mutant.yml"
    if cmp -s "$WF" "$WORK/wf-mutant.yml"; then echo "mutation [$1] did not change the workflow" >&2; check "policy mutation [$1] applies" 1; return; fi
    ! check_docker_push_policy "$WORK/wf-mutant.yml" 2>/dev/null; check "policy catches mutation: $1" $?
  }
  policy_mutant "occt built with arm64" 's|--platform linux/amd64 --target occt --load|--platform linux/amd64,linux/arm64 --target occt --load|'
  policy_mutant "occt rebuilt for the push" 's|docker push "$IMAGE:$VERSION-occt"|docker buildx build --platform linux/amd64 --target occt --push -t "$IMAGE:$VERSION-occt" -f tools/Dockerfile ctx|'
  policy_mutant "occt pushes an unknown tag" 's|docker push "$IMAGE:latest-occt"|docker push "$IMAGE:edge"|'
  policy_mutant "unknown tag :edge" 's|docker tag kstep-ci:occt "$IMAGE:latest-occt"|docker tag kstep-ci:occt "$IMAGE:edge"|'
  policy_mutant "push in docker-build" 's|--target occt --load|--target occt --push|'
  policy_mutant "latest taken from the occt tag" 's|imagetools create -t "$IMAGE:latest" "$IMAGE:$VERSION"|imagetools create -t "$IMAGE:latest" "$IMAGE:$VERSION-occt"|'
  policy_mutant "occt tag from the jvm image" 's|-t "$IMAGE:latest-occt" "$IMAGE:$VERSION-occt"|-t "$IMAGE:latest-occt" "$IMAGE:$VERSION"|'
  policy_mutant "extra packages: write" 's|contents: read|contents: read\n      packages: write|'
  policy_mutant "jvm image pushed with the occt tags" 's|"${TAGS\[@\]}" -f|"${OTHER_TAGS[@]}" -f|'
  policy_mutant "second image name" 's|IMAGE: ghcr.io/kstep-lang/kstep-cli$|IMAGE: ghcr.io/kstep-lang/kstep-cli-x|'
  ! grep -qE 'docker/(login|build-push)-action' "$WF"; check "release.yml uses no docker login/build-push action (no token in third-party code)" $?
  [ "$(grep -vE '^ *#' "$WF" | grep -c 'contents: write')" = "1" ]; check "release.yml has exactly one contents: write" $?
  # No ${{ }} expression may appear inside a run: block (injection); expressions belong in env:.
  awk '/^ *run: *[|>]?-?$/ {inrun=1; ind=match($0,/[^ ]/); next}
       /^ *run: / {if ($0 ~ /\$\{\{/) bad=1; next}
       inrun { if ($0 ~ /^ *$/) next; cur=match($0,/[^ ]/); if (cur<=ind) inrun=0; else if ($0 ~ /\$\{\{/) bad=1 }
       END {exit bad}' "$WF"; check "release.yml has no \${{ }} expression inside a run: block" $?
  ! grep -E '^ *-? *uses: ' "$WF" | grep -vqE '@[0-9a-f]{40}( |$)'; check "every action in release.yml is pinned to a 40-character SHA" $?
  [ "$(grep -c 'secrets.APT_DISPATCH_TOKEN' "$WF")" = "2" ]; check "APT_DISPATCH_TOKEN is used exactly twice (gate and dispatch step)" $?
  awk '/^  deb:/ {f=1; next} /^  [a-z-]+:$/ {f=0} f && /contents: read/ {ok=1} END {exit !ok}' "$WF"; check "job deb has contents: read" $?
  awk '/^  deb:/ {f=1; next} /^  [a-z-]+:$/ {f=0} f && /contents: write/ {bad=1} END {exit bad}' "$WF"; check "job deb has no write permission" $?
  grep -q 'kstep_\${VERSION}_amd64' "$WF"; check "release.yml writes the package name as \${VERSION}_amd64 (not \$VERSION_amd64)" $?
  ! grep -qE 'kstep_\$VERSION_amd64|kstep_\$\{\{ *needs' "$WF"; check "release.yml has no \$VERSION_amd64 pitfall" $?
fi

echo "PASS $PASSED/$TOTAL"
[ "$PASSED" -eq "$TOTAL" ]
