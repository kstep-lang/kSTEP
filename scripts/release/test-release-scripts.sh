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

  # both patterns on their own, so that neither hides a broken other one
  r="$(mkdist ai)"; : > "$r/lib/kstep-desktop-ai-1.0.0.jar"
  (cd "$WORK/d-ai" && zip -qr ../ai.zip kstep-cli-1.0.0)
  expect_rc "verify-dist rejects the AI module jar" 1 bash "$D" "$WORK/ai.zip" 1.0.0
  contains "$WORK/err" "AI/LLM client jars"; check "reports the AI module jar" $?

  r="$(mkdist ktorclient)"; : > "$r/lib/ktor-client-core-jvm-3.4.3.jar"
  (cd "$WORK/d-ktorclient" && zip -qr ../ktorclient.zip kstep-cli-1.0.0)
  expect_rc "verify-dist rejects a Ktor client jar" 1 bash "$D" "$WORK/ktorclient.zip" 1.0.0
  contains "$WORK/err" "AI/LLM client jars"; check "reports the Ktor client jar" $?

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
  standards)
    # kstep-cli standards new|export-template|import|verify-entry|check: writes the --out file, import reports one
    # captured value. STUB_STANDARDS=nocapture reports none. check finds something for check.kstep-skeleton.json (exit 3)
    # and is incomplete otherwise (exit 4); STUB_STANDARDS=nofinding exits 0. verify-entry finds a difference for
    # second-wrong.* (exit 3) and verifies one cell otherwise; STUB_STANDARDS=noverify verifies none.
    sub="$2"; out=""; skeleton=""; shift 2
    csv=""; if [ "$sub" = "verify-entry" ]; then csv="$1"; shift; fi
    while [ "$#" -gt 0 ]; do
      case "$1" in
        --out) out="$2"; shift 2 ;;
        --skeleton) skeleton="$2"; shift 2 ;;
        *) shift ;;
      esac
    done
    if [ "$sub" = "check" ]; then
      [ "${STUB_STANDARDS:-}" = "nofinding" ] && exit 0
      case "$skeleton" in
        */check.kstep-skeleton.json) echo "KSTEP-N-021 table t, row 1, column d"; exit 3 ;;
      esac
      echo "not performed (not declared)"
      exit 4
    fi
    if [ "$sub" = "verify-entry" ]; then
      case "$csv" in */second-wrong.*) echo "KSTEP-N-022 table t, row 1, column d"; exit 3 ;; esac
      if [ "${STUB_STANDARDS:-}" = "noverify" ]; then echo "0 verified"; else echo "1 verified"; fi
      exit 0
    fi
    [ -n "$out" ] && : > "$out"
    if [ "$sub" = "import" ]; then
      if [ "${STUB_STANDARDS:-}" = "nocapture" ]; then echo "0 captured"; else echo "1 captured"; fi
    fi
    exit 0 ;;
  verify)
    # kstep-cli verify <script> [--out f]: writes an incomplete report and exits 4. STUB_VERIFY=passes exits 0,
    # noreport writes no file. missing.json and entered.json name the missing value (ADR-0206), the latter with its
    # code on the output; STUB_VERIFY=nomissing leaves the name out. second.json names the double entry (ADR-0209).
    out=""; shift 2
    while [ "$#" -gt 0 ]; do
      case "$1" in
        --out) out="$2"; shift 2 ;;
        *) shift ;;
      esac
    done
    if [ "${STUB_VERIFY:-}" != "noreport" ] && [ -n "$out" ]; then
      rule=""
      case "$out" in
        */missing.json|*/entered.json)
          [ "${STUB_VERIFY:-}" != "nomissing" ] && rule=', "rule": "kstep#missingStandardValue/1"' ;;
        */second.json) rule=', "reason": "value withheld, verified by double-entry"' ;;
      esac
      printf '{"schema": "verify-report/1", "verdict": "incomplete"%s}\n' "$rule" > "$out"
      case "$out" in */entered.json) echo "KSTEP-N-015" ;; esac
    fi
    [ "${STUB_VERIFY:-}" = "passes" ] && exit 0
    exit 4 ;;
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
  STUB_IMPORT=unavailable STUB_VERIFY=passes expect_rc "verify-dist rejects a verify that passes an open requirement" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts"
  contains "$WORK/err" "expected 4 (incomplete)"; check "reports the verify exit code" $?
  STUB_IMPORT=unavailable STUB_VERIFY=nomissing expect_rc "verify-dist rejects a report that names no missing value" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts" "$WORK/export-block.kstep.kts"
  contains "$WORK/err" "names no missing value"; check "reports the missing name in the report" $?
  STUB_IMPORT=unavailable STUB_STANDARDS=nocapture expect_rc "verify-dist rejects an import that captures nothing" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts" "$WORK/export-block.kstep.kts"
  contains "$WORK/err" "captured nothing"; check "reports the empty import" $?
  STUB_IMPORT=unavailable STUB_STANDARDS=nofinding expect_rc "verify-dist rejects a check without the finding" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts" "$WORK/export-block.kstep.kts"
  contains "$WORK/err" "expected 3 (finding)"; check "reports the check exit code" $?
  STUB_IMPORT=unavailable STUB_STANDARDS=noverify expect_rc "verify-dist rejects a second entry that verifies nothing" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts" "$WORK/export-block.kstep.kts"
  contains "$WORK/err" "verified nothing"; check "reports the empty second entry" $?
  STUB_IMPORT=unavailable STUB_VERIFY=noreport expect_rc "verify-dist rejects a verify without a report" 1 \
    bash "$D" "$WORK/ok.zip" 1.0.0 "$WORK/fixture.kts"
  contains "$WORK/err" "verify wrote no report"; check "reports the missing verify report" $?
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
  Z="$(mkmac macotherocct "/opt/homebrew/opt/opencascade/lib/libTKernel.8.1.dylib" $OPT)"; clcase macotherocct 1 "$Z"
  Z="$(mkmac macocct8 "/opt/homebrew/opt/opencascade/lib/libTKMath.8.0.dylib" $OPT)"; clcase macocct8 0 "$Z"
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
  # ---- optional notarised desktop dmg entry (ADR-0143) ----
  tsum() { "${TS[@]}" | cut -d' ' -f1; }
  mh="$(printf 'zip-macos-aarch64' | tsum)"; lh="$(printf 'zip-linux-x86-64' | tsum)"
  # The exact bytes the payload had before ADR-0143 (jq -n default layout), written out as a literal so no git history is needed.
  want_plain() {
    printf '{\n  "version": "1.2.3",\n  "platforms": {\n    "macos-aarch64": {\n      "url": "https://github.com/kstep-lang/kSTEP/releases/download/v1.2.3/kstep-1.2.3-macos-aarch64-native.zip",\n      "sha256": "%s"\n    },\n    "linux-x86-64": {\n      "url": "https://github.com/kstep-lang/kSTEP/releases/download/v1.2.3/kstep-1.2.3-linux-x86-64-native.zip",\n      "sha256": "%s"\n    }\n  }\n}\n' "$mh" "$lh"
  }
  want_plain > "$WORK/want-plain.json"
  mkdmg() { # <dir> <version> [signed]: dmg + .sha256 (+ marker identical to the .sha256)
    local d="$1" v="$2"
    printf 'dmg-bytes' > "$d/kSTEP-$v.dmg"
    (cd "$d" && "${TS[@]}" "kSTEP-$v.dmg" > "kSTEP-$v.dmg.sha256")
    if [ "${3:-}" = signed ]; then cp "$d/kSTEP-$v.dmg.sha256" "$d/kSTEP-$v.dmg.notarised"; fi
  }
  same_plain() { # <name> <dir>: rc 0 and byte-identical to the pre-ADR-0143 payload
    expect_rc "$1 (rc 0)" 0 bash "$TP" "$2" 1.2.3 kstep-lang/kSTEP
    cmp -s "$WORK/out" "$WORK/want-plain.json"; check "$1: payload byte-identical to the old form" $?
  }
  d="$(mkassets plain)"; same_plain "tap-payload without a dmg" "$d"
  [ ! -s "$WORK/err" ]; check "tap-payload without a dmg prints nothing on stderr" $?
  d="$(mkassets dmgok)"; mkdmg "$d" 1.2.3 signed
  expect_rc "tap-payload with a notarised dmg" 0 bash "$TP" "$d" 1.2.3 kstep-lang/kSTEP
  cp "$WORK/out" "$WORK/payload-dmg.json"
  dmgh="$(printf 'dmg-bytes' | tsum)"
  python3 -I - "$WORK/payload-dmg.json" "$dmgh" "$mh" "$lh" <<'PY'
import json, sys
p = json.load(open(sys.argv[1])); dh, mh, lh = sys.argv[2:5]
pl = p["platforms"]
assert list(pl) == ["macos-aarch64", "linux-x86-64", "desktop-macos-aarch64"], list(pl)
assert pl["desktop-macos-aarch64"] == {"url": "https://github.com/kstep-lang/kSTEP/releases/download/v1.2.3/kSTEP-1.2.3.dmg", "sha256": dh}
assert pl["macos-aarch64"]["sha256"] == mh and pl["linux-x86-64"]["sha256"] == lh
assert p["version"] == "1.2.3" and len(pl) == 3
PY
  check "tap-payload desktop entry structure (3 platforms, native entries unchanged)" $?
  d="$(mkassets unsigned)"; mkdmg "$d" 1.2.3
  same_plain "tap-payload with an unsigned dmg (no marker)" "$d"
  contains "$WORK/err" "no notarised marker"; check "tap-payload unsigned dmg: stderr names the missing marker" $?
  d="$(mkassets dmgtamper)"; mkdmg "$d" 1.2.3 signed; printf 'evil' > "$d/kSTEP-1.2.3.dmg"
  expect_rc "tap-payload dmg that does not match its .sha256" 1 bash "$TP" "$d" 1.2.3 kstep-lang/kSTEP
  contains "$WORK/err" "does not match"; check "tap-payload dmg mismatch is reported" $?
  d="$(mkassets stale)"; mkdmg "$d" 1.2.3; printf '%s  kSTEP-1.2.3.dmg\n' "$(printf 'other-bytes' | tsum)" > "$d/kSTEP-1.2.3.dmg.notarised"
  same_plain "tap-payload stale marker (hash of other bytes)" "$d"
  contains "$WORK/err" "::warning::"; check "tap-payload stale marker warns" $?
  d="$(mkassets onlymarker)"; mkdmg "$d" 1.2.3 signed; rm "$d/kSTEP-1.2.3.dmg" "$d/kSTEP-1.2.3.dmg.sha256"
  same_plain "tap-payload marker without a dmg" "$d"
  contains "$WORK/err" "::warning::"; check "tap-payload marker without a dmg warns" $?
  d="$(mkassets nosha)"; mkdmg "$d" 1.2.3 signed; rm "$d/kSTEP-1.2.3.dmg.sha256"
  expect_rc "tap-payload dmg without its .sha256" 1 bash "$TP" "$d" 1.2.3 kstep-lang/kSTEP
  d="$(mkassets shaname)"; mkdmg "$d" 1.2.3 signed; printf '%s  kSTEP-1.2.4.dmg\n' "$dmgh" > "$d/kSTEP-1.2.3.dmg.sha256"
  expect_rc "tap-payload .sha256 naming another version" 1 bash "$TP" "$d" 1.2.3 kstep-lang/kSTEP
  d="$(mkassets markname)"; mkdmg "$d" 1.2.3; printf '%s  other.dmg\n' "$dmgh" > "$d/kSTEP-1.2.3.dmg.notarised"
  same_plain "tap-payload marker naming another file" "$d"
  d="$(mkassets wrongver)"; mkdmg "$d" 1.2.4 signed; mkdmg "$d" 9.9.9 signed
  printf 'x' > "$d/xkSTEP-1.2.3.dmg"; printf 'x' > "$d/kSTEP-1.2.3.dmgx"
  same_plain "tap-payload dmgs of other versions or spelling are ignored" "$d"
  [ ! -s "$WORK/err" ]; check "tap-payload ignores unrelated dmgs silently" $?
  d="$(mkassets hostile)"; ( cd "$d" || exit 1
    for n in 'kSTEP-1.2.3.dmg;rm -rf x' $'kSTEP-1.2.3.dmg\n' 'kSTEP-$(id).dmg' '"q.dmg'; do
      printf 'dmg-bytes' > "$n"; "${TS[@]}" "$n" > "$n.sha256" 2>/dev/null; cp "$n.sha256" "$n.notarised"
    done )
  same_plain "tap-payload hostile file names in the directory" "$d"
  [ ! -e "$d/x" ]; check "tap-payload hostile names cause no side effects" $?
  d="$(mkassets symdmg)"; mkdmg "$d" 1.2.3 signed; mv "$d/kSTEP-1.2.3.dmg" "$d/real.bin"; ln -s real.bin "$d/kSTEP-1.2.3.dmg"
  expect_rc "tap-payload dmg as a symlink" 1 bash "$TP" "$d" 1.2.3 kstep-lang/kSTEP
  d="$(mkassets symmark)"; mkdmg "$d" 1.2.3 signed; mv "$d/kSTEP-1.2.3.dmg.notarised" "$d/real.bin"; ln -s real.bin "$d/kSTEP-1.2.3.dmg.notarised"
  expect_rc "tap-payload marker as a symlink" 1 bash "$TP" "$d" 1.2.3 kstep-lang/kSTEP
  d="$(mkassets symsha)"; mkdmg "$d" 1.2.3 signed; mv "$d/kSTEP-1.2.3.dmg.sha256" "$d/real.bin"; ln -s real.bin "$d/kSTEP-1.2.3.dmg.sha256"
  expect_rc "tap-payload .sha256 as a symlink" 1 bash "$TP" "$d" 1.2.3 kstep-lang/kSTEP
  d="$(mkassets bigmark)"; mkdmg "$d" 1.2.3 signed; { cat "$d/kSTEP-1.2.3.dmg.notarised"; head -c 400 /dev/zero | tr '\0' ' '; echo; } > "$d/m.tmp"; mv "$d/m.tmp" "$d/kSTEP-1.2.3.dmg.notarised"
  same_plain "tap-payload oversized marker" "$d"
  d="$(mkassets mark2)"; mkdmg "$d" 1.2.3 signed; printf 'second line\n' >> "$d/kSTEP-1.2.3.dmg.notarised"
  same_plain "tap-payload marker with a second line" "$d"
  d="$(mkassets markcr)"; mkdmg "$d" 1.2.3 signed; printf '%s  kSTEP-1.2.3.dmg\r\n' "$dmgh" > "$d/kSTEP-1.2.3.dmg.notarised"
  same_plain "tap-payload marker with CRLF" "$d"
  d="$(mkassets markdir)"; mkdmg "$d" 1.2.3 signed; rm "$d/kSTEP-1.2.3.dmg.notarised"; mkdir "$d/kSTEP-1.2.3.dmg.notarised"
  expect_rc "tap-payload marker that is a directory" 1 bash "$TP" "$d" 1.2.3 kstep-lang/kSTEP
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

# ---- Debian package of kSTEP Desktop (ADR-0243): build-desktop-deb / verify-desktop-deb ------------------------
REPO="$HERE/../.."
DBD="$HERE/build-desktop-deb.sh"
DVD="$HERE/verify-desktop-deb.sh"
DV=0.6.0
DZ="kstep-desktop-$DV-linux-x86-64.zip"
# mkdesktopzip <out.zip> <version> [flag]: the input archive of the package, with the repository's own packaging files.
mkdesktopzip() {
  local out="$1" ver="$2"; shift 2
  python3 -I -W ignore - "$REPO" "$out" "$ver" "$@" <<'PY'
import io, os, sys, zipfile
repo, out, ver, flags = sys.argv[1], sys.argv[2], sys.argv[3], set(sys.argv[4:])
root = "kstep-desktop-%s-linux-x86-64" % ver
if "wrongroot" in flags: root = "kstep-desktop-9.9.9-linux-x86-64"
linux = os.path.join(repo, "kstep-desktop/packaging/linux")
mac = os.path.join(repo, "kstep-desktop/packaging/macos/licenses")
def text(path):
    with open(path, "rb") as f: return f.read()
def jar(entry="dev/kstep/x/A.class"):
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w") as z: z.writestr(entry, b"x")
    return b.getvalue()
elf = b"\x7fELF\x02\x01\x01" + b"\0" * 11 + b"\x3e\x00" + b"\0" * 32
arm = b"\x7fELF\x02\x01\x01" + b"\0" * 11 + b"\xb7\x00" + b"\0" * 32
files = {}
files["bin/kstep-desktop"] = text(os.path.join(linux, "kstep-desktop"))
for n in ("app.args", "jar-licenses.tsv"): files[n] = text(os.path.join(linux, n))
files["share/applications/kstep-desktop.desktop"] = text(os.path.join(linux, "kstep-desktop.desktop"))
for s in (48, 128, 256): files["share/icons/%d.png" % s] = text(os.path.join(linux, "icons/%d.png" % s))
for n in os.listdir(os.path.join(linux, "licenses")): files["licenses/" + n] = text(os.path.join(linux, "licenses", n))
for n in ("Apache-2.0", "BSL-1.0", "LGPL-2.1", "MPL-2.0", "eigen-BSD"):
    files["licenses/%s.txt" % n] = text(os.path.join(mac, n + ".txt"))
files["LICENSE"] = b"license\n"
files["NOTICE"] = b"notice\n"
cli = "kstep-cli-%s.jar" % ver
app = ["kstep-desktop-%s.jar" % ver, cli, "ui-desktop-1.11.1.jar", "skiko-awt-runtime-linux-x64-0.144.6.jar"]
worker = [cli, "kotlin-stdlib-2.4.10.jar", "slf4j-api-2.0.18.jar", "icu4j-72.1.jar", "kotlin-sdk-core-jvm-0.14.0.jar",
          "antlr4-runtime-4.13.2.jar"]
if "workerui" in flags: worker.append("ui-desktop-1.11.1.jar")
for n in app: files["lib/app/" + n] = jar()
for n in worker: files["lib/kstep-worker/" + n] = jar()
manifest = list(worker)
if "manifestextra" in flags: manifest.append("missing-1.0.jar")
if "manifestmissing" in flags: manifest.remove("slf4j-api-2.0.18.jar")
files["lib/kstep-worker/worker-classpath.txt"] = ("\n".join(manifest) + "\n").encode()
files["lib/app/libskiko-linux-x64.so"] = elf
for b in ("occt", "planegcs"): files["lib/native/linux-x86-64/libkstep_%s_bridge.so" % b] = elf
if "extra" in flags: files["lib/app/extra.sh"] = b"x"
if "slip" in flags: files["../evil"] = b"x"
if "occt" in flags: files["lib/native/linux-x86-64/libTKernel.so.7.9"] = elf
if "jre" in flags: files["lib/runtime/bin/java"] = b"x"
if "nobridge" in flags: del files["lib/native/linux-x86-64/libkstep_occt_bridge.so"]
if "noskiko" in flags: del files["lib/app/libskiko-linux-x64.so"]
if "macskiko" in flags:
    del files["lib/app/libskiko-linux-x64.so"]
    files["lib/app/libskiko-macos-arm64.dylib"] = b"x"
if "noelf" in flags: files["lib/native/linux-x86-64/libkstep_occt_bridge.so"] = b"stub\n"
if "noelfskiko" in flags: files["lib/app/libskiko-linux-x64.so"] = b"stub\n"
if "armelf" in flags: files["lib/native/linux-x86-64/libkstep_planegcs_bridge.so"] = arm
if "nomanifest" in flags: del files["lib/kstep-worker/worker-classpath.txt"]
if "embedded" in flags: files["lib/app/" + cli] = jar("dev/kstep/geometry/native/linux-x86-64/libx.so")
if "brokenjar" in flags: files["lib/app/ui-desktop-1.11.1.jar"] = b"not a zip\n"
if "nolicencerow" in flags: files["lib/app/unknown-1.0.jar"] = jar()
tsv = files["jar-licenses.tsv"]
if "twolicencerows" in flags:
    files["jar-licenses.tsv"] = tsv + b"ui-desktop-.*\tx\tMIT\tc\tu\tslf4j-MIT.txt\n"
if "deniedlicence" in flags:
    files["jar-licenses.tsv"] = tsv.replace(b"Apache-2.0\t2026 Irakli", b"GPL-2.0-only\t2026 Irakli")
    assert files["jar-licenses.tsv"] != tsv
if "missinglicencetext" in flags: del files["licenses/mcp-kotlin-sdk-MIT.txt"]
if "badargs" in flags: files["app.args"] = files["app.args"].replace(b"/usr/lib/kstep-desktop/lib/app", b"/tmp/app")
if "badexec" in flags:
    k = "share/applications/kstep-desktop.desktop"
    files[k] = files[k].replace(b"Exec=kstep-desktop %f", b"Exec=sh -c evil")
def add(z, name, data, mode=0o100644):
    i = zipfile.ZipInfo(name)
    i.create_system = 3
    i.external_attr = mode << 16
    z.writestr(i, data)
with zipfile.ZipFile(out, "w") as z:
    for n, d in files.items():
        add(z, root + "/" + n, d, 0o100755 if n == "bin/kstep-desktop" else 0o100644)
    if "abs" in flags: add(z, "/etc/passwd", b"x")
    if "symlink" in flags: add(z, root + "/lib/app/link.jar", b"/etc/passwd", 0o120777)
    if "dup" in flags: add(z, root + "/NOTICE", b"again\n")
PY
}
if command -v python3 >/dev/null 2>&1 && command -v unzip >/dev/null 2>&1; then
  mkdir -p "$WORK/dd-ok" "$WORK/dd-out"
  mkdesktopzip "$WORK/dd-ok/$DZ" "$DV"
  DGOOD="$WORK/dd-ok/$DZ"
  expect_rc "build-desktop-deb: no arguments" 2 bash "$DBD"
  expect_rc "build-desktop-deb: two arguments" 2 bash "$DBD" "$DGOOD" "$DV"
  expect_rc "build-desktop-deb: four arguments" 2 bash "$DBD" "$DGOOD" "$DV" "$WORK/dd-out" extra
  for bad in "v0.6.0" "0.6" "0.6.0;touch $WORK/dd-pwned" '$(touch '"$WORK"'/dd-pwned)' "" "0.6.0 " "../0.6.0"; do
    expect_rc "build-desktop-deb rejects version [$bad]" 2 bash "$DBD" "$DGOOD" "$bad" "$WORK/dd-out"
  done
  [ ! -e "$WORK/dd-pwned" ]; check "build-desktop-deb: no command injection through the version" $?
  expect_rc "build-desktop-deb: zip name does not match the version" 2 bash "$DBD" "$DGOOD" 0.6.1 "$WORK/dd-out"
  expect_rc "build-desktop-deb: missing out-dir" 2 bash "$DBD" "$DGOOD" "$DV" "$WORK/does-not-exist"
  SOURCE_DATE_EPOCH=abc expect_rc "build-desktop-deb: SOURCE_DATE_EPOCH=abc" 2 bash "$DBD" "$DGOOD" "$DV" "$WORK/dd-out"
  # Every negative case must fail for its own reason, so the message is checked too.
  for case in "extra|not on the whitelist" "slip|unsafe entry name" "abs|entry outside" "symlink|symlink entries" \
    "dup|duplicate entries" "wrongroot|entry outside" "nobridge|missing" "noskiko|missing" "macskiko|not on the whitelist" \
    "noelf|is not an ELF" "noelfskiko|libskiko-linux-x64.so is not an ELF" "armelf|not built for x86-64" \
    "occt|not on the whitelist" "jre|not on the whitelist" "nomanifest|missing" "manifestextra|worker jars differ" \
    "manifestmissing|worker jars differ" "workerui|must not contain UI jars" "embedded|embeds a native bridge" \
    "brokenjar|cannot read" "nolicencerow|no licence row" "twolicencerows|more than one licence row" \
    "deniedlicence|licence not acceptable" "missinglicencetext|licence text missing" "badargs|app.args does not match" \
    "badexec|desktop entry lacks"; do
    flag="${case%%|*}"; want="${case#*|}"
    mkdir -p "$WORK/dd-$flag" "$WORK/dd-o-$flag"
    mkdesktopzip "$WORK/dd-$flag/$DZ" "$DV" "$flag"
    expect_rc "build-desktop-deb rejects [$flag]" 1 bash "$DBD" "$WORK/dd-$flag/$DZ" "$DV" "$WORK/dd-o-$flag"
    contains "$WORK/err" "$want"; check "build-desktop-deb [$flag] says '$want'" $?
    [ -z "$(ls -A "$WORK/dd-o-$flag")" ]; check "build-desktop-deb leaves nothing behind for [$flag]" $?
  done
  if ! command -v dpkg-deb >/dev/null 2>&1; then
    # Proves that the negative cases above do not all fail for the same reason: a valid archive gets to the tool check.
    expect_rc "build-desktop-deb: a valid archive passes the archive checks" 2 bash "$DBD" "$DGOOD" "$DV" "$WORK/dd-out"
    contains "$WORK/err" "dpkg-deb not available"; check "build-desktop-deb stops at the tool check only" $?
  fi
else
  echo "note: python3/unzip missing, skipping build-desktop-deb tests" >&2
fi

# verify-desktop-deb: the command line is checked before any tool is needed.
: >"$WORK/kstep-desktop_0.6.0_amd64.deb"
expect_rc "verify-desktop-deb: no argument" 2 bash "$DVD"
expect_rc "verify-desktop-deb: invalid version" 2 bash "$DVD" "$WORK/kstep-desktop_0.6.0_amd64.deb" '0.6.0;x'
expect_rc "verify-desktop-deb: both modes" 2 bash "$DVD" --install --window-smoke --fixture "$WORK/none" "$WORK/kstep-desktop_0.6.0_amd64.deb" 0.6.0
contains "$WORK/err" "exclude each other"; check "verify-desktop-deb names the mode conflict" $?
expect_rc "verify-desktop-deb: --install without --fixture" 2 bash "$DVD" --install "$WORK/kstep-desktop_0.6.0_amd64.deb" 0.6.0
contains "$WORK/err" "need --fixture"; check "verify-desktop-deb asks for the fixture" $?
expect_rc "verify-desktop-deb: --window-smoke without --fixture" 2 bash "$DVD" --window-smoke "$WORK/kstep-desktop_0.6.0_amd64.deb" 0.6.0
expect_rc "verify-desktop-deb: unknown option" 2 bash "$DVD" --skip-lintian "$WORK/kstep-desktop_0.6.0_amd64.deb" 0.6.0
contains "$WORK/err" "unknown option"; check "verify-desktop-deb names the unknown option" $?

# The lintian override for the libraries inside libskiko (ADR-0243): present, and for that one file only.
OVERRIDES="$(sed -n "/lintian\/overrides\/kstep-desktop\" <<'OVR'\$/,/^OVR\$/p" "$DBD" | grep '^kstep-desktop: embedded-library' || true)"
WANT_OVERRIDES="$(printf 'kstep-desktop: embedded-library %s [usr/lib/kstep-desktop/lib/app/libskiko-linux-x64.so]\n' \
  expat freetype libjpeg zlib)"
[ "$OVERRIDES" = "$WANT_OVERRIDES" ]; check "embedded-library is overridden for libskiko only" $?
! grep -qE 'embedded-library' "$HERE/lintian-suppressions.txt" 2>/dev/null
check "embedded-library is not suppressed for the whole package" $?

# The launcher with a stub java.
LAUNCHER="$REPO/kstep-desktop/packaging/linux/kstep-desktop"
mkdir -p "$WORK/jh/bin" "$WORK/jh-other/bin"
printf '#!/bin/sh\nfor a in "$@"; do printf "[%%s]\\n" "$a"; done\n' >"$WORK/jh/bin/java"
printf '#!/bin/sh\necho WRONG\n' >"$WORK/jh-other/bin/java"
chmod +x "$WORK/jh/bin/java" "$WORK/jh-other/bin/java"
expect_rc "launcher starts the configured java" 0 env KSTEP_DESKTOP_JAVA_HOME="$WORK/jh" JAVA_HOME="$WORK/jh-other" sh "$LAUNCHER" "a b" "@x" ""
WANT_ARGS="$(printf '[%s]\n' '@/usr/lib/kstep-desktop/app.args' -cp '/usr/lib/kstep-desktop/lib/app/*' dev.kstep.desktop.MainKt 'a b' '@x' '')"
[ "$(cat "$WORK/out")" = "$WANT_ARGS" ]; check "launcher passes spaces, @x and an empty argument unchanged" $?
env -u KSTEP_DESKTOP_JAVA_HOME JAVA_HOME="$WORK/jh-other" sh "$LAUNCHER" >"$WORK/out" 2>&1
! contains "$WORK/out" "WRONG"; check "launcher ignores JAVA_HOME" $?
expect_rc "launcher without Java" 1 env KSTEP_DESKTOP_JAVA_HOME="$WORK/no-java" sh "$LAUNCHER"
contains "$WORK/err" "Java 21 not found"; check "launcher names the missing Java" $?
[ -x "$LAUNCHER" ]; check "the launcher is executable in the repository" $?

# The clean-machine precondition with a stub dpkg-query.
mkdir -p "$WORK/dq"
cat >"$WORK/dq/dpkg-query" <<'DQ'
#!/usr/bin/env bash
for a in "$@"; do last="$a"; done
case " ${STUB_INSTALLED:-} " in *" $last "*) printf 'installed'; exit 0 ;; esac
exit 1
DQ
chmod +x "$WORK/dq/dpkg-query"
precondition() { # installed packages
  STUB_INSTALLED="$1" PATH="$WORK/dq:$PATH" bash -c '. "$1"; desktop_deb_clean_precondition "$2"' _ \
    "$HERE/desktop-deb-lib.sh" "$HERE/desktop-deb-depends.txt"
}
expect_rc "precondition: only the C libraries installed" 0 precondition "libc6 libstdc++6 libgcc-s1"
for p in libgl1 libfontconfig1 libx11-6 openjdk-21-jre bubblewrap libocct-ocaf-7.9 xvfb xauth x11-utils; do
  expect_rc "precondition refuses an installed $p" 1 precondition "libc6 $p"
  contains "$WORK/out" "$p is already installed"; check "precondition names $p" $?
done

# Depends: the desktop needs everything the command line package needs, and exactly Java 21.
deps_of() { sed -e 's/#.*//' -e 's/[[:space:]]*$//' "$1" | grep . ; }
while IFS= read -r dep; do
  case "$dep" in openjdk-* | java*) continue ;; esac
  grep -qxF -- "$dep" <<<"$(deps_of "$HERE/desktop-deb-depends.txt")"; check "desktop Depends contain [$dep]" $?
done <<<"$(deps_of "$HERE/deb-depends.txt")"
[ "$(grep -E 'jre|jdk|java' <<<"$(deps_of "$HERE/desktop-deb-depends.txt")")" = "openjdk-21-jre" ]
check "the only Java dependency of the desktop is openjdk-21-jre" $?

# The rules of the CI job desktop-deb (ADR-0243): nothing of the package leaves the job.
desktop_job() { awk '/^  desktop-deb:$/ {f=1; print; next} /^  [a-z-]+:$/ {f=0} f' "$1" | grep -vE '^[[:space:]]*#' ; }
desktop_ci_rules() { # ci.yml
  local job
  job="$(desktop_job "$1")"
  [ -n "$job" ] || return 1
  ! grep -q 'upload-artifact' <<<"$job" || return 1
  ! grep -q 'continue-on-error' <<<"$job" || return 1
  ! grep -qE 'actions/cache(/save)?@' <<<"$job" || return 1
  ! grep -qE 'contents:[[:space:]]*write' <<<"$job" || return 1
  awk '/docker run/ {n++} n {seg[n] = seg[n] "\n" $0}
       END { for (i = 1; i <= n; i++) { a = index(seg[i], "--install ") > 0; b = index(seg[i], "--window-smoke") > 0
               if (a && b) exit 1
               if (a) ia = 1
               if (b) wb = 1 }
             exit !(ia && wb) }' <<<"$job"
}
CIY="$REPO/.github/workflows/ci.yml"
desktop_ci_rules "$CIY"; check "ci.yml: the desktop-deb job follows its rules" $?
ci_mutant() { # name, awk program
  awk "$2" "$CIY" >"$WORK/ci-mutant.yml"
  ! cmp -s "$CIY" "$WORK/ci-mutant.yml"; check "ci mutant [$1] differs" $?
  ! desktop_ci_rules "$WORK/ci-mutant.yml"; check "ci rules reject [$1]" $?
}
ci_mutant "job renamed" '{sub(/^  desktop-deb:$/, "  desktop-pkg:")} {print}'
ci_mutant "artifact upload" '{print} /^  desktop-deb:$/ {print "    uses: actions/upload-artifact@x"}'
ci_mutant "continue-on-error" '{print} /^  desktop-deb:$/ {print "    continue-on-error: true"}'
ci_mutant "cache write" '{sub(/actions\/cache\/restore@/, "actions/cache@")} {print}'
ci_mutant "write permission" '{print} /^  desktop-deb:$/ {print "    permissions: { contents: write }"}'
ci_mutant "both modes in one container" '{sub(/--window-smoke/, "--install --window-smoke")} {print}'
! grep -q 'kstep-desktop_' "$REPO/.github/workflows/release.yml" "$HERE/apt-payload.sh"
check "release.yml and apt-payload.sh do not publish the desktop package" $?

# With dpkg-deb: the package itself.
if command -v python3 >/dev/null 2>&1 && command -v dpkg-deb >/dev/null 2>&1 && command -v md5sum >/dev/null 2>&1 \
  && : >"$WORK/touchprobe" && touch -h -d @0 "$WORK/touchprobe" 2>/dev/null; then
  mkdir -p "$WORK/dh1" "$WORK/dh2"
  SOURCE_DATE_EPOCH=1700000000 STRIP=true expect_rc "build-desktop-deb happy path" 0 bash "$DBD" "$DGOOD" "$DV" "$WORK/dh1"
  DDEB="$WORK/dh1/kstep-desktop_${DV}_amd64.deb"
  [ -f "$DDEB" ]; check "build-desktop-deb wrote the package" $?
  expect_rc "verify-desktop-deb accepts the built package" 0 bash "$DVD" "$DDEB" "$DV"
  SOURCE_DATE_EPOCH=1700000000 STRIP=true expect_rc "build-desktop-deb again" 0 bash "$DBD" "$DGOOD" "$DV" "$WORK/dh2"
  cmp -s "$DDEB" "$WORK/dh2/kstep-desktop_${DV}_amd64.deb"; check "build-desktop-deb is reproducible with a fixed SOURCE_DATE_EPOCH" $?
  # desktop_mutate <name> <shell commands run in the unpacked package>
  desktop_mutate() {
    local name="$1" t="$WORK/dmut-$1"
    mkdir -p "$t/out"
    dpkg-deb -R "$DDEB" "$t/tree"
    (cd "$t/tree" && eval "$2")
    dpkg-deb --root-owner-group -Zxz -b "$t/tree" "$t/out/kstep-desktop_${DV}_amd64.deb" >/dev/null 2>&1
    expect_rc "verify-desktop-deb rejects [$name]" 1 bash "$DVD" "$t/out/kstep-desktop_${DV}_amd64.deb" "$DV"
  }
  L=usr/lib/kstep-desktop
  desktop_mutate wrong-version "sed -i 's/^Version: .*/Version: 9.9.9/' DEBIAN/control"
  desktop_mutate wrong-arch "sed -i 's/^Architecture: .*/Architecture: arm64/' DEBIAN/control"
  desktop_mutate no-occt-depends "sed -i 's/libocct-ocaf-7.9 ([^)]*), //' DEBIAN/control"
  desktop_mutate no-bwrap-depends "sed -i 's/bubblewrap, //' DEBIAN/control"
  desktop_mutate postinst "printf '#!/bin/sh\nexit 0\n' > DEBIAN/postinst && chmod 0755 DEBIAN/postinst"
  desktop_mutate mode-0777 "chmod 0777 $L/app.args"
  desktop_mutate setuid "chmod 4755 $L/bin/kstep-desktop"
  desktop_mutate etc-file "mkdir etc && echo x > etc/kstep-desktop.conf"
  desktop_mutate wrong-symlink "ln -sfn /usr/bin/true usr/bin/kstep-desktop"
  desktop_mutate second-symlink "ln -s kstep-desktop usr/bin/kstep-desktop2"
  desktop_mutate fourth-so "echo x > $L/lib/app/libextra.so"
  desktop_mutate bundled-occt "echo x > $L/lib/native/libTKernel.so.7.9"
  desktop_mutate bundled-jre "mkdir -p $L/runtime/bin && echo x > $L/runtime/bin/java"
  desktop_mutate no-copyright "rm usr/share/doc/kstep-desktop/copyright"
  desktop_mutate bad-md5 "echo x >> $L/app.args"
  if command -v desktop-file-validate >/dev/null 2>&1; then
    # The checksums are renewed, so that only the validator can object.
    desktop_mutate broken-desktop "echo 'Type=Nonsense' >> usr/share/applications/kstep-desktop.desktop && find usr -type f -print0 | LC_ALL=C sort -z | xargs -0 md5sum > DEBIAN/md5sums"
  else
    echo "SKIP: broken-desktop mutation needs desktop-file-validate" >&2
  fi
else
  echo "SKIP: build-desktop-deb/verify-desktop-deb happy path and mutations need dpkg-deb, GNU touch (Debian/Ubuntu)" >&2
fi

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

# ---- desktop signing scripts (ADR-0142): run with stubs for codesign/file/lipo/hdiutil/xcrun/security, also on Linux ----
if command -v python3 >/dev/null 2>&1 && command -v zip >/dev/null 2>&1 && command -v unzip >/dev/null 2>&1; then
  DS="$WORK/ds"; SB="$DS/bin"; mkdir -p "$SB"
  CALLS="$DS/codesign-all.log"; SLOG="$DS/sign.log"; HLOG="$DS/hdiutil.log"; XLOG="$DS/xcrun.log"; SECLOG="$DS/security.log"
  # codesign: log every call; a --sign call appends SIGNED to the file (so the tests can see what was signed and written back).
  cat > "$SB/codesign" <<'STUB'
#!/usr/bin/env bash
{ for a in "$@"; do printf '%q ' "$a"; done; echo; } >> "$STUB_CALLS"
case "$*" in
  *"--sign"*)
    { for a in "$@"; do printf '%q ' "$a"; done; echo; } >> "$STUB_SLOG"
    last="${*: -1}"; [ -f "$last" ] && printf 'SIGNED' >> "$last"
    exit "${STUB_CODESIGN_RC:-0}" ;;
  *"--verify"*) exit 0 ;;
  *"--entitlements"*) echo "<key>com.apple.security.cs.allow-jit</key>"; exit 0 ;;
  *"-dv"*) echo "CodeDirectory v=20500 size=1 flags=0x10000(runtime) hashes=1+1 location=embedded" >&2
           echo "TeamIdentifier=${STUB_TEAM:-ABCDE12345}" >&2; exit 0 ;;
esac
exit 0
STUB
  cat > "$SB/file" <<'STUB'
#!/usr/bin/env bash
f="${*: -1}"
case "$(head -c 10 "$f" 2>/dev/null)" in
  MACHO-EXE*) echo "Mach-O 64-bit executable arm64" ;;
  MACHO-LIB*) echo "Mach-O 64-bit dynamically linked shared library arm64" ;;
  MACHO-X86*) echo "Mach-O 64-bit dynamically linked shared library x86_64" ;;
  *) echo "data" ;;
esac
STUB
  cat > "$SB/lipo" <<'STUB'
#!/usr/bin/env bash
case "$(head -c 10 "${*: -1}" 2>/dev/null)" in MACHO-X86*) echo x86_64 ;; MACHO-FAT*) echo "x86_64 arm64" ;; *) echo arm64 ;; esac
STUB
  cat > "$SB/ditto" <<'STUB'
#!/usr/bin/env bash
cp -R "$1" "$2"
STUB
  cat > "$SB/hdiutil" <<'STUB'
#!/usr/bin/env bash
{ for a in "$@"; do printf '%q ' "$a"; done; echo; } >> "$STUB_HLOG"
case "$1" in
  create)
    n=$(grep -c '^create ' "$STUB_HLOG" || true)
    if [ "$n" -le "${STUB_HDI_FAILS:-0}" ]; then exit 1; fi
    printf 'DMG' > "${*: -1}" ;;
  attach)
    prev=""; mp=""; for a in "$@"; do [ "$prev" = "-mountpoint" ] && mp="$a"; prev="$a"; done
    cp -R "$STUB_MOUNT_SRC"/. "$mp"/ ;;
esac
exit 0
STUB
  cat > "$SB/xcrun" <<'STUB'
#!/usr/bin/env bash
{ for a in "$@"; do printf '%q ' "$a"; done; echo; } >> "$STUB_XLOG"
case "$1 $2" in
  "notarytool submit") echo "{\"id\":\"11111111-2222-3333-4444-555555555555\",\"status\":\"${STUB_NOTARY_STATUS:-Accepted}\"}" ;;
  "notarytool log") echo "LOG-OUTPUT" ;;
  "stapler validate") exit "${STUB_STAPLER_RC:-0}" ;;
esac
exit 0
STUB
  cat > "$SB/security" <<'STUB'
#!/usr/bin/env bash
{ for a in "$@"; do printf '%q ' "$a"; done; echo; } >> "$STUB_SECLOG"
case "$1" in
  list-keychains) if [ "${*: -1}" = "user" ]; then echo '    "/Users/x/Library/Keychains/login.keychain-db"'; fi ;;
  create-keychain) : > "${*: -1}" ;;
  delete-keychain) rm -f "${*: -1}" ;;
  import) [ -f "$2" ] && echo "p12-present-at-import" >> "$STUB_SECLOG" ;;
  find-identity) echo '  1) 47DC8CC9EBA6075498E087397000B42E8D875B0F "Developer ID Application: Test (ABCDE12345)"'; echo "     1 valid identities found" ;;
esac
exit 0
STUB
  cat > "$SB/spctl" <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "${STUB_SPCTL-x.dmg: accepted
source=Notarized Developer ID}"
exit "${STUB_SPCTL_RC:-0}"
STUB
  chmod +x "$SB"/*
  stub_env() { env PATH="$SB:$PATH" STUB_CALLS="$CALLS" STUB_SLOG="$SLOG" STUB_HLOG="$HLOG" STUB_XLOG="$XLOG" STUB_SECLOG="$SECLOG" "$@"; }
  resetlogs() { : > "$CALLS"; : > "$SLOG"; : > "$HLOG"; : > "$XLOG"; : > "$SECLOG"; }
  cat > "$DS/ent.plist" <<'PL'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict><key>com.apple.security.cs.allow-jit</key><true/></dict></plist>
PL
  # mkjar <jar> <entry=content>...: a jar with the given entries ("MACHO-LIB", "MACHO-X86" or plain text as content)
  mkjar() {
    python3 -I - "$@" <<'PY'
import sys, zipfile
jar = sys.argv[1]
with zipfile.ZipFile(jar, "w") as z:
    for spec in sys.argv[2:]:
        name, _, content = spec.partition("=")
        z.writestr(zipfile.ZipInfo(name), content)
PY
  }
  mkapp() { # <dir>: creates <dir>/kSTEP.app with Mach-O stubs
    local a="$1/kSTEP.app"
    mkdir -p "$a/Contents/MacOS" "$a/Contents/app" "$a/Contents/runtime/Contents/Home/bin" "$a/Contents/runtime/Contents/Home/lib" "$a/Contents/runtime/Contents/MacOS"
    printf 'MACHO-EXE' > "$a/Contents/MacOS/kSTEP"
    printf 'MACHO-EXE' > "$a/Contents/runtime/Contents/Home/bin/java"
    printf 'MACHO-EXE' > "$a/Contents/runtime/Contents/Home/lib/jspawnhelper"
    printf 'MACHO-LIB' > "$a/Contents/runtime/Contents/Home/lib/libjvm.dylib"
    printf 'MACHO-LIB' > "$a/Contents/runtime/Contents/MacOS/libjli.dylib"
    printf 'MACHO-LIB' > "$a/Contents/app/libskiko-macos-arm64.dylib"
    printf 'plain' > "$a/Contents/app/kSTEP.cfg"
  }
  SG="$HERE/../desktop/sign-desktop-app.sh"
  DEVID='Developer ID Application: Test (ABCDE12345)'

  # -- sign-desktop-app: gate and usage
  rm -rf "${DS:?}/a"; mkapp "$DS/a"; APP="$DS/a/kSTEP.app"; resetlogs
  expect_rc "sign: empty identity is a no-op" 0 stub_env KSTEP_SIGN_IDENTITY= bash "$SG" "$APP" "$DS/ent.plist"
  contains "$WORK/out" "unsigned build"; check "sign: empty identity prints the notice" $?
  [ ! -s "$CALLS" ]; check "sign: empty identity never calls codesign" $?
  expect_rc "sign: missing entitlements" 2 stub_env KSTEP_SIGN_IDENTITY="$DEVID" bash "$SG" "$APP" "$DS/nope.plist"
  expect_rc "sign: not a .app" 2 stub_env KSTEP_SIGN_IDENTITY="$DEVID" bash "$SG" "$DS" "$DS/ent.plist"
  ln -sfn "$APP" "$DS/link.app"
  expect_rc "sign: a symlinked .app" 2 stub_env KSTEP_SIGN_IDENTITY="$DEVID" bash "$SG" "$DS/link.app" "$DS/ent.plist"
  expect_rc "sign: usage" 2 stub_env KSTEP_SIGN_IDENTITY="$DEVID" bash "$SG"

  # -- order, entitlements, timestamp
  resetlogs
  expect_rc "sign: Developer ID run" 0 stub_env KSTEP_SIGN_IDENTITY="$DEVID" KSTEP_SIGN_KEYCHAIN="$DS/kc.keychain-db" KSTEP_SIGN_TEAM_ID=ABCDE12345 bash "$SG" "$APP" "$DS/ent.plist"
  n_jli="$(grep -n 'MacOS/libjli.dylib ' "$SLOG" | head -1 | cut -d: -f1)"
  n_rt="$(grep -nE '/Contents/runtime $' "$SLOG" | head -1 | cut -d: -f1)"
  n_app="$(grep -nE 'a/kSTEP.app $' "$SLOG" | head -1 | cut -d: -f1)"
  { [ -n "$n_jli" ] && [ -n "$n_rt" ] && [ -n "$n_app" ] && [ "$n_jli" -lt "$n_rt" ] && [ "$n_rt" -lt "$n_app" ]; }
  check "sign: inside out (libjli < runtime bundle < app)" $?
  grep 'lib/libjvm.dylib ' "$SLOG" | grep -vq -- '--entitlements'; check "sign: a library gets no entitlements" $?
  grep 'bin/java ' "$SLOG" | grep -q -- '--entitlements'; check "sign: java gets the entitlements" $?
  grep 'lib/jspawnhelper ' "$SLOG" | grep -q -- '--entitlements'; check "sign: jspawnhelper gets the entitlements" $?
  grep 'MacOS/kSTEP ' "$SLOG" | grep -q -- '--entitlements'; check "sign: the launcher gets the entitlements" $?
  grep -q -- '--options runtime' "$SLOG"; check "sign: Hardened Runtime on" $?
  ! grep -q -- '--timestamp=none' "$SLOG" && grep -q -- '--timestamp ' "$SLOG"; check "sign: Developer ID uses a secure timestamp" $?
  grep -q -- '--keychain' "$SLOG"; check "sign: keychain handed to codesign" $?
  ! grep -q -- '--deep' "$SLOG"; check "sign: never --deep" $?
  ! grep -q 'disable-library-validation' "$SLOG"; check "sign: Developer ID never disables library validation" $?
  resetlogs; rm -rf "${DS:?}/a"; mkapp "$DS/a"
  expect_rc "sign: ad-hoc test mode" 0 stub_env KSTEP_SIGN_IDENTITY=- bash "$SG" "$APP" "$DS/ent.plist"
  grep -q -- '--timestamp=none' "$SLOG"; check "sign: ad hoc uses --timestamp=none" $?
  expect_rc "sign: a wrong team is caught" 1 stub_env KSTEP_SIGN_IDENTITY="$DEVID" KSTEP_SIGN_TEAM_ID=ABCDE12345 STUB_TEAM=ZZZZZZZZZZ bash "$SG" "$APP" "$DS/ent.plist"
  rm -rf "${DS:?}/a"; mkapp "$DS/a"
  expect_rc "sign: codesign failure is fatal" 1 stub_env KSTEP_SIGN_IDENTITY="$DEVID" STUB_CODESIGN_RC=1 bash "$SG" "$APP" "$DS/ent.plist"

  # -- hostile paths and names
  H="$DS/h/we ird \"q\" \$(touch pwned-sign) 'x' é"; rm -rf "${DS:?}/h"; mkapp "$H"
  printf 'MACHO-LIB' > "$H/kSTEP.app/Contents/lib"$'\n'"x.dylib"
  resetlogs
  expect_rc "sign: hostile paths and a newline in a file name" 0 stub_env KSTEP_SIGN_IDENTITY="$DEVID" bash "$SG" "$H/kSTEP.app" "$DS/ent.plist"
  [ ! -e "$DS/pwned-sign" ] && [ ! -e ./pwned-sign ] && [ ! -e "$H/pwned-sign" ]; check "sign: no command injection through paths" $?
  want="$(printf '%q' "$(cd "$H/kSTEP.app" && pwd -P)/Contents/lib"$'\n'"x.dylib") "
  grep -qF -- "$want" "$SLOG"; check "sign: the file with a newline in its name was signed as one argument" $?

  # -- jars
  rm -rf "${DS:?}/a"; mkapp "$DS/a"
  mkjar "$APP/Contents/app/native.jar" "com/sun/jna/darwin-aarch64/libjnidispatch.jnilib=MACHO-LIB" \
    "com/sun/jna/darwin-x86-64/libjnidispatch.jnilib=MACHO-X86" "org/x/Foo.class=plain" "META-INF/MANIFEST.MF=m" \
    "org/fusesource/jansi/internal/native/Linux/x86/libjansi.so=ELF"
  before="$(unzip -Z1 "$APP/Contents/app/native.jar" | LC_ALL=C sort)"
  resetlogs
  expect_rc "sign: jar with Mach-O entries" 0 stub_env KSTEP_SIGN_IDENTITY="$DEVID" bash "$SG" "$APP" "$DS/ent.plist"
  after="$(unzip -Z1 "$APP/Contents/app/native.jar" | LC_ALL=C sort)"
  [ "$(diff <(printf '%s\n' "$before") <(printf '%s\n' "$after"))" = $'3d2\n< com/sun/jna/darwin-x86-64/libjnidispatch.jnilib' ]; check "sign: only the x86_64 Mach-O entry was removed" $?
  [ "$(unzip -p "$APP/Contents/app/native.jar" com/sun/jna/darwin-aarch64/libjnidispatch.jnilib)" = "MACHO-LIBSIGNED" ]; check "sign: the arm64 entry was signed and written back" $?
  [ "$(unzip -p "$APP/Contents/app/native.jar" org/x/Foo.class)" = "plain" ] && [ "$(unzip -p "$APP/Contents/app/native.jar" org/fusesource/jansi/internal/native/Linux/x86/libjansi.so)" = "ELF" ]
  check "sign: other entries (classes, ELF libraries) are untouched" $?
  contains "$WORK/out" "jar entries signed: 1, non-arm64 jar entries removed: 1"; check "sign: the summary counts jar entries" $?
  rm -rf "${DS:?}/a"; mkapp "$DS/a"
  mkjar "$APP/Contents/app/signed.jar" "lib/libx.jnilib=MACHO-LIB" "META-INF/FOO.SF=sig"
  expect_rc "sign: a signed jar with Mach-O is a hard error" 1 stub_env KSTEP_SIGN_IDENTITY="$DEVID" bash "$SG" "$APP" "$DS/ent.plist"
  [ "$(unzip -p "$APP/Contents/app/signed.jar" lib/libx.jnilib)" = "MACHO-LIB" ]; check "sign: the signed jar was not modified" $?
  for evil in "../evil.dylib" "/abs.dylib" "a/../../evil.dylib"; do
    rm -rf "${DS:?}/a"; mkapp "$DS/a"; mkjar "$APP/Contents/app/slip.jar" "$evil=MACHO-LIB"
    expect_rc "sign: zip-slip entry [$evil]" 1 stub_env KSTEP_SIGN_IDENTITY="$DEVID" bash "$SG" "$APP" "$DS/ent.plist"
    [ -z "$(find "$WORK" -name 'evil.dylib' -o -name 'abs.dylib' 2>/dev/null)" ]; check "sign: zip-slip [$evil] wrote nothing" $?
  done
  rm -rf "${DS:?}/a"; mkapp "$DS/a"; ln -s /etc "$APP/Contents/Resources-out"
  expect_rc "sign: a symlink out of the bundle" 1 stub_env KSTEP_SIGN_IDENTITY="$DEVID" bash "$SG" "$APP" "$DS/ent.plist"
  rm -rf "${DS:?}/a"; mkapp "$DS/a"; ln -s Home/lib/libjvm.dylib "$APP/Contents/runtime/Contents/inner-link"
  expect_rc "sign: a symlink inside the bundle is fine" 0 stub_env KSTEP_SIGN_IDENTITY="$DEVID" bash "$SG" "$APP" "$DS/ent.plist"

  # -- make-desktop-dmg
  MD="$HERE/../desktop/make-desktop-dmg.sh"
  rm -rf "${DS:?}/a" "${DS:?}/o"; mkapp "$DS/a"; mkdir "$DS/o"; APP="$DS/a/kSTEP.app"
  for bad in evil.dmg 'kSTEP-0.8.0.dmg;rm' kSTEP-0.8.0.dmgx kSTEP-0.8.dmg 'kSTEP-0.8.0-probe-XYZ.dmg'; do
    expect_rc "make-dmg rejects the name [$bad]" 2 stub_env bash "$MD" "$APP" "$DS/o/$bad"
  done
  expect_rc "make-dmg: missing output directory" 2 stub_env bash "$MD" "$APP" "$DS/nodir/kSTEP-0.8.0.dmg"
  expect_rc "make-dmg: usage" 2 stub_env bash "$MD" "$APP"
  resetlogs
  expect_rc "make-dmg: two failures, then success" 0 stub_env STUB_HDI_FAILS=2 KSTEP_DMG_RETRY_SLEEP=0 bash "$MD" "$APP" "$DS/o/kSTEP-0.8.0.dmg"
  [ "$(grep -c '^create ' "$HLOG")" = "3" ] && [ -f "$DS/o/kSTEP-0.8.0.dmg" ]; check "make-dmg: three hdiutil calls, dmg exists" $?
  resetlogs; rm -f "${DS:?}/o/kSTEP-0.8.0.dmg"
  expect_rc "make-dmg: three failures" 1 stub_env STUB_HDI_FAILS=3 KSTEP_DMG_RETRY_SLEEP=0 bash "$MD" "$APP" "$DS/o/kSTEP-0.8.0.dmg"
  resetlogs
  expect_rc "make-dmg: ad hoc leaves the dmg unsigned" 0 stub_env KSTEP_SIGN_IDENTITY=- bash "$MD" "$APP" "$DS/o/kSTEP-0.8.0-probe-abcdef0.dmg"
  [ ! -s "$SLOG" ]; check "make-dmg: no signature call for identity '-'" $?
  expect_rc "make-dmg: Developer ID signs the dmg" 0 stub_env KSTEP_SIGN_IDENTITY="$DEVID" bash "$MD" "$APP" "$DS/o/kSTEP-0.8.0.dmg"
  grep -q 'kSTEP-0.8.0.dmg ' "$SLOG"; check "make-dmg: the dmg itself was signed" $?

  # -- notarize-and-staple
  NS="$HERE/../desktop/notarize-and-staple.sh"
  printf 'k' > "$DS/AuthKey.p8"; printf 'DMG' > "$DS/n.dmg"; printf 'x' > "$DS/n.zip"
  KEYV="KEYIDSECRET1234"; ISSV="ISSUERSECRET5678"
  expect_rc "notarize: only a dmg" 2 stub_env bash "$NS" "$DS/n.zip"
  expect_rc "notarize: usage" 2 stub_env bash "$NS"
  expect_rc "notarize: a partial key set" 2 stub_env KSTEP_NOTARY_KEY_PATH="$DS/AuthKey.p8" bash "$NS" "$DS/n.dmg"
  expect_rc "notarize: key without issuer" 2 stub_env KSTEP_NOTARY_KEY_PATH="$DS/AuthKey.p8" KSTEP_NOTARY_KEY_ID="$KEYV" bash "$NS" "$DS/n.dmg"
  expect_rc "notarize: no credentials at all (no silent fallback)" 2 stub_env bash "$NS" "$DS/n.dmg"
  resetlogs
  expect_rc "notarize: accepted" 0 stub_env KSTEP_NOTARY_KEY_PATH="$DS/AuthKey.p8" KSTEP_NOTARY_KEY_ID="$KEYV" KSTEP_NOTARY_ISSUER_ID="$ISSV" bash "$NS" "$DS/n.dmg"
  grep -q 'stapler staple' "$XLOG" && grep -q 'stapler validate' "$XLOG"; check "notarize: staple and validate were called" $?
  ! grep -q "$KEYV\|$ISSV" "$WORK/out" "$WORK/err"; check "notarize: key id and issuer are never printed" $?
  resetlogs
  expect_rc "notarize: invalid" 1 stub_env STUB_NOTARY_STATUS=Invalid KSTEP_NOTARY_KEY_PATH="$DS/AuthKey.p8" KSTEP_NOTARY_KEY_ID="$KEYV" KSTEP_NOTARY_ISSUER_ID="$ISSV" bash "$NS" "$DS/n.dmg"
  grep -q 'notarytool log' "$XLOG"; check "notarize: the log is fetched on rejection" $?
  ! grep -q 'stapler' "$XLOG"; check "notarize: nothing is stapled after a rejection" $?
  ! grep -q "$KEYV\|$ISSV" "$WORK/out" "$WORK/err"; check "notarize: no secrets in the failure output either" $?
  resetlogs
  expect_rc "notarize: local keychain profile" 0 stub_env KSTEP_NOTARY_PROFILE=myprofile bash "$NS" "$DS/n.dmg"
  grep -q -- '--keychain-profile myprofile' "$XLOG"; check "notarize: the profile is used" $?

  # -- signing-keychain
  SK="$HERE/../desktop/signing-keychain.sh"
  RT="$DS/rt"; rm -rf "${DS:?}/rt"; mkdir -p "$RT"
  P12B="UDEyLVNFQ1JFVC1CQVNFNjQ="; P12P="p12pw-SECRET-9"; KCP="kcpw-SECRET-8"; P8B="UDgtU0VDUkVULUJBU0U2NA=="
  skenv() { stub_env RUNNER_TEMP="$RT" KSTEP_SIGN_KEYCHAIN="$RT/kstep-signing.keychain-db" KSTEP_NOTARY_KEY_PATH="$RT/kstep-notary/AuthKey.p8" "$@"; }
  expect_rc "keychain: cleanup without a previous setup" 0 skenv bash "$SK" cleanup
  expect_rc "keychain: usage" 2 skenv bash "$SK"
  expect_rc "keychain: unknown mode" 2 skenv bash "$SK" frobnicate
  expect_rc "keychain: setup with an empty variable" 2 skenv KSTEP_P12_B64="$P12B" KSTEP_P12_PASSWORD= KSTEP_KEYCHAIN_PASSWORD="$KCP" KSTEP_P8_B64="$P8B" bash "$SK" setup
  contains "$WORK/err" "KSTEP_P12_PASSWORD"; check "keychain: the missing variable is named" $?
  ! grep -q "$P12B\|$KCP\|$P8B" "$WORK/err" "$WORK/out"; check "keychain: no secret value in the error output" $?
  resetlogs
  expect_rc "keychain: setup" 0 skenv KSTEP_P12_B64="$P12B" KSTEP_P12_PASSWORD="$P12P" KSTEP_KEYCHAIN_PASSWORD="$KCP" KSTEP_P8_B64="$P8B" bash "$SK" setup
  ! grep -q "$P12B\|$P12P\|$KCP\|$P8B" "$WORK/out" "$WORK/err"; check "keychain: setup prints no secret" $?
  grep -q 'p12-present-at-import' "$SECLOG" && [ ! -e "$RT/kstep-cert.p12" ]; check "keychain: the p12 was imported and is gone right after" $?
  [ "$(cat "$RT/kstep-notary/AuthKey.p8")" = "P8-SECRET-BASE64" ]; check "keychain: the notary key is written under a fixed name" $?
  [ -f "$RT/kstep-signing.keychain-db" ]; check "keychain: the keychain exists after setup" $?
  grep -q 'list-keychains -d user -s ' "$SECLOG"; check "keychain: the search list is extended" $?
  expect_rc "keychain: cleanup after setup" 0 skenv bash "$SK" cleanup
  [ ! -e "$RT/kstep-signing.keychain-db" ] && [ ! -e "$RT/kstep-notary/AuthKey.p8" ] && [ ! -e "$RT/kstep-cert.p12" ] && [ ! -e "$RT/kstep-keychains.orig" ]
  check "keychain: nothing is left after cleanup" $?
  grep -q 'delete-keychain' "$SECLOG"; check "keychain: the keychain was deleted" $?
  [ "$(grep -c 'list-keychains -d user -s ' "$SECLOG")" = "2" ]; check "keychain: the search list was restored" $?
  expect_rc "keychain: cleanup twice" 0 skenv bash "$SK" cleanup

  # -- apple-signing-gate
  AG="$HERE/apple-signing-gate.sh"
  gate() { # <8 flags, T or F each; anything longer replaces the first value>
    local f="$1" i=0 names=(HAS_P12 HAS_P12_PW HAS_KC_PW HAS_IDENTITY HAS_P8 HAS_KEY_ID HAS_ISSUER HAS_TEAM) args=() v
    for n in "${names[@]}"; do
      case "${f:$i:1}" in T) v=true ;; F) v=false ;; esac
      args+=("$n=$v"); i=$((i + 1))
    done
    env -u GITHUB_OUTPUT "${args[@]}" bash "$AG"
  }
  gate TTTTTTTT >"$WORK/out" 2>"$WORK/err"; rc=$?; [ "$rc" -eq 0 ] && contains "$WORK/out" "has_sign=true"; check "gate: all set -> has_sign=true" $?
  gate FFFFFFFF >"$WORK/out" 2>"$WORK/err"; rc=$?; [ "$rc" -eq 0 ] && contains "$WORK/out" "has_sign=false" && contains "$WORK/out" "::notice::"; check "gate: none set -> has_sign=false + notice" $?
  gate TTTTTTTF >"$WORK/out" 2>"$WORK/err"; rc=$?; [ "$rc" -eq 1 ] && contains "$WORK/err" "APPLE_TEAM_ID" && ! contains "$WORK/out" "has_sign=true"; check "gate: mixed -> error naming the missing secret" $?
  gate FTFFFFFF >"$WORK/out" 2>"$WORK/err"; rc=$?; [ "$rc" -eq 1 ] && contains "$WORK/err" "APPLE_CERTIFICATE_P12_BASE64"; check "gate: one set, others missing -> error" $?
  for bad in yes '' 'true
' '$(id)' TRUE 1; do
    env -u GITHUB_OUTPUT HAS_P12="$bad" HAS_P12_PW=true HAS_KC_PW=true HAS_IDENTITY=true HAS_P8=true HAS_KEY_ID=true HAS_ISSUER=true HAS_TEAM=true bash "$AG" >"$WORK/out" 2>"$WORK/err"
    [ "$?" -eq 2 ]; check "gate: flag value [$bad] is rejected" $?
  done
  GITHUB_OUTPUT="$DS/gho" HAS_P12=true HAS_P12_PW=true HAS_KC_PW=true HAS_IDENTITY=true HAS_P8=true HAS_KEY_ID=true HAS_ISSUER=true HAS_TEAM=true bash "$AG" >/dev/null 2>&1
  [ "$(cat "$DS/gho")" = "has_sign=true" ]; check "gate: writes to GITHUB_OUTPUT" $?

  # -- verify-desktop-app argument handling, verify-desktop-dmg
  VA="$HERE/../desktop/verify-desktop-app.sh"
  expect_rc "verify-app: no arguments" 2 bash "$VA"
  expect_rc "verify-app: --signed without a team" 2 bash "$VA" --signed
  expect_rc "verify-app: an invalid team id" 2 bash "$VA" --signed 'abc;rm' "$DS/a/kSTEP.app"
  expect_rc "verify-app: an unknown option" 2 bash "$VA" --frobnicate "$DS/a/kSTEP.app"
  VD2="$HERE/verify-desktop-dmg.sh"
  if command -v shasum >/dev/null 2>&1 || command -v sha256sum >/dev/null 2>&1; then
    rm -rf "${DS:?}/vd" "${DS:?}/mnt"; mkdir -p "$DS/vd" "$DS/mnt/kSTEP.app"; ln -s /Applications "$DS/mnt/Applications"
    printf 'DMG' > "$DS/vd/kSTEP-0.8.0.dmg"; bash "$HERE/checksum.sh" "$DS/vd/kSTEP-0.8.0.dmg" >/dev/null
    expect_rc "verify-dmg: usage" 2 bash "$VD2" "$DS/vd/kSTEP-0.8.0.dmg"
    expect_rc "verify-dmg: wrong version" 2 bash "$VD2" "$DS/vd/kSTEP-0.8.0.dmg" 0.8.1 --unsigned
    expect_rc "verify-dmg: invalid version" 2 bash "$VD2" "$DS/vd/kSTEP-0.8.0.dmg" '0.8.0;x' --unsigned
    expect_rc "verify-dmg: --signed needs a team" 2 bash "$VD2" "$DS/vd/kSTEP-0.8.0.dmg" 0.8.0 --signed
    printf 'tampered' > "$DS/vd/kSTEP-0.8.0.dmg"
    resetlogs
    expect_rc "verify-dmg: a wrong checksum" 1 stub_env STUB_MOUNT_SRC="$DS/mnt" bash "$VD2" "$DS/vd/kSTEP-0.8.0.dmg" 0.8.0 --unsigned
    printf 'DMG' > "$DS/vd/kSTEP-0.8.0.dmg"
    mkdir "$DS/mnt/extra"
    expect_rc "verify-dmg: an extra entry on the volume" 1 stub_env STUB_MOUNT_SRC="$DS/mnt" bash "$VD2" "$DS/vd/kSTEP-0.8.0.dmg" 0.8.0 --unsigned
    contains "$WORK/err" "unexpected volume content"; check "verify-dmg: reports the unexpected content" $?
    grep -q '^detach ' "$HLOG"; check "verify-dmg: detaches also after a failure" $?
    rmdir "$DS/mnt/extra"
    expect_rc "verify-dmg: a clean volume reaches the app verification" 1 stub_env STUB_MOUNT_SRC="$DS/mnt" bash "$VD2" "$DS/vd/kSTEP-0.8.0.dmg" 0.8.0 --unsigned
    contains "$WORK/err" "verify-desktop-app failed on the unsigned app"; check "verify-dmg: the volume checks passed (app check reached)" $?

    # -- the notarised marker (ADR-0143). The signed path runs a copy of the script next to a stub verify-desktop-app.sh,
    # because the real one needs a real signed app; the script under test is byte-identical to the production one.
    SV="$DS/sv"; rm -rf "${SV:?}"; mkdir -p "$SV/release" "$SV/desktop"
    cp "$VD2" "$SV/release/verify-desktop-dmg.sh"
    printf '#!/usr/bin/env bash\nexit "${STUB_APP_RC:-0}"\n' > "$SV/desktop/verify-desktop-app.sh"
    VDS="$SV/release/verify-desktop-dmg.sh"; MK="$DS/vd/kSTEP-0.8.0.dmg.notarised"
    dmghash="$(cut -d' ' -f1 "$DS/vd/kSTEP-0.8.0.dmg.sha256")"
    rm -f "$MK"; printf '%s  kSTEP-0.8.0.dmg\n' "$dmghash" > "$MK"; resetlogs
    expect_rc "verify-dmg: --unsigned refuses a marker next to the dmg" 1 stub_env STUB_MOUNT_SRC="$DS/mnt" bash "$VD2" "$DS/vd/kSTEP-0.8.0.dmg" 0.8.0 --unsigned
    contains "$WORK/err" "notarised marker exists"; check "verify-dmg: --unsigned names the marker" $?
    [ ! -s "$HLOG" ]; check "verify-dmg: --unsigned stops before the dmg is attached" $?
    rm -f "$MK"; ln -s /etc/hosts "$MK"
    expect_rc "verify-dmg: --unsigned refuses a marker symlink" 1 stub_env STUB_MOUNT_SRC="$DS/mnt" bash "$VD2" "$DS/vd/kSTEP-0.8.0.dmg" 0.8.0 --unsigned
    rm -f "$MK"
    expect_rc "verify-dmg: --signed happy path" 0 stub_env STUB_MOUNT_SRC="$DS/mnt" bash "$VDS" "$DS/vd/kSTEP-0.8.0.dmg" 0.8.0 --signed ABCDE12345
    cmp -s "$MK" "$DS/vd/kSTEP-0.8.0.dmg.sha256"; check "verify-dmg: the marker is byte-identical to the .sha256" $?
    [ "$(wc -l < "$MK" | tr -d ' ')" = "1" ] && [ -z "$(ls "$DS/vd" | grep 'tmp')" ]; check "verify-dmg: one marker line, no temp file left" $?
    contains "$WORK/out" "kSTEP-0.8.0.dmg.notarised"; check "verify-dmg: the OK message names the marker" $?
    # every failing check leaves no marker, also not an old one
    for fcase in "stapler:STUB_STAPLER_RC=1" "spctl-not-notarized:STUB_SPCTL=x.dmg: accepted
source=Developer ID" "spctl-rejected:STUB_SPCTL=x.dmg: rejected" "app:STUB_APP_RC=1"; do
      printf '%s  kSTEP-0.8.0.dmg\n' "$dmghash" > "$MK"
      expect_rc "verify-dmg: --signed with a failing check [${fcase%%:*}]" 1 stub_env STUB_MOUNT_SRC="$DS/mnt" "${fcase#*:}" bash "$VDS" "$DS/vd/kSTEP-0.8.0.dmg" 0.8.0 --signed ABCDE12345
      [ ! -e "$MK" ] && [ ! -L "$MK" ]; check "verify-dmg: no marker after a failing check [${fcase%%:*}]" $?
    done
    printf 'tampered' > "$DS/vd/kSTEP-0.8.0.dmg"
    expect_rc "verify-dmg: --signed with a wrong .sha256" 1 stub_env STUB_MOUNT_SRC="$DS/mnt" bash "$VDS" "$DS/vd/kSTEP-0.8.0.dmg" 0.8.0 --signed ABCDE12345
    [ ! -e "$MK" ]; check "verify-dmg: no marker after a checksum mismatch" $?
    printf 'DMG' > "$DS/vd/kSTEP-0.8.0.dmg"
  fi
else
  echo "note: python3/zip/unzip missing, skipping the desktop signing script tests" >&2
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
  # ---- desktop dmg (ADR-0142): secrets, rights, cleanup, release gating; with mutation tests ----
  PROBE="$HERE/../../.github/workflows/desktop-signing-probe.yml"
  # check_desktop_policy <release.yml> <probe.yml>: prints violations to stderr, returns 1 on any
  check_desktop_policy() {
    local wf="$1" probe="$2" bad=0 c
    # Comment-free copies: grep -q at the end of a pipe races with pipefail, so no pipes below.
    local nw="$WORK/dp-wf.txt" np="$WORK/dp-probe.txt" nf
    grep -vE '^[[:space:]]*#' "$wf" > "$nw"; grep -vE '^[[:space:]]*#' "$probe" > "$np"
    # (a) secrets of the Apple set only in job desktop-dmg
    c="$(awk '/^  [a-z-]+:$/ {job=$1} /secrets\.(APPLE_|KEYCHAIN_PASSWORD)/ && job != "desktop-dmg:" {n++} END {print n+0}' "$nw")"
    [ "$c" = "0" ] || { echo "desktop policy (a): Apple secrets outside desktop-dmg ($c)" >&2; bad=1; }
    awk '/^  [a-z-]+:$/ {job=$1} /secrets\.APPLE_/ && job == "desktop-dmg:" {n++} END {exit !(n > 0)}' "$nw" \
      || { echo "desktop policy (a): desktop-dmg uses no Apple secret" >&2; bad=1; }
    # (b) job desktop-dmg: contents: read, no write
    awk '/^  desktop-dmg:/ {f=1; next} /^  [a-z-]+:$/ {f=0} f && /contents: read/ {ok=1} f && /contents: write|packages: write/ {w=1} END {exit !(ok && !w)}' "$wf" \
      || { echo "desktop policy (b): desktop-dmg must have contents: read and no write" >&2; bad=1; }
    [ "$(grep -c 'contents: write' "$nw")" = "1" ] || { echo "desktop policy (b): exactly one contents: write" >&2; bad=1; }
    # (c) the cleanup step runs always, in both workflows
    for f in "$wf" "$probe"; do
      awk '/- name: Remove the signing keychain/ {f=1; next} f && /^      - name:/ {f=0} f && /if: always\(\)/ {ok=1} END {exit !ok}' "$f" \
        || { echo "desktop policy (c): the cleanup step lacks if: always() in $(basename "$f")" >&2; bad=1; }
      nf="$WORK/dp-f.txt"; grep -vE '^[[:space:]]*#' "$f" > "$nf"
      grep -q 'signing-keychain.sh cleanup' "$nf" || { echo "desktop policy (c): no cleanup call in $(basename "$f")" >&2; bad=1; }
      grep -qE 'set -x|set -o xtrace|--debug|ACTIONS_STEP_DEBUG' "$nf" && { echo "desktop policy (d): tracing in $(basename "$f")" >&2; bad=1; }
    done
    # (j) no Gradle run while the signing keychain or the notary key exists: build before setup, test after cleanup
    for f in "$wf" "$probe"; do
      local nb ns nc nt
      nb="$(grep -n 'gradlew clean :kstep-desktop:createDistributable' "$f" | head -1 | cut -d: -f1)"
      ns="$(grep -n 'signing-keychain.sh setup' "$f" | head -1 | cut -d: -f1)"
      nc="$(grep -n 'signing-keychain.sh cleanup' "$f" | head -1 | cut -d: -f1)"
      { [ -n "$nb" ] && [ -n "$ns" ] && [ "$nb" -lt "$ns" ]; } || { echo "desktop policy (j): the Gradle build is not before the keychain setup in $(basename "$f")" >&2; bad=1; }
      for nt in $(grep -n 'gradlew' "$f" | cut -d: -f1); do
        { [ "$nt" -lt "$ns" ] || { [ -n "$nc" ] && [ "$nt" -gt "$nc" ]; }; } || { echo "desktop policy (j): a Gradle call runs between setup and cleanup in $(basename "$f")" >&2; bad=1; }
      done
    done
    # (k) the build must leave no daemon or detached process behind: --no-daemon, in-process Kotlin compile, and a guard before setup
    for f in "$wf" "$probe"; do
      local nb ns ng
      nb="$(grep -n 'gradlew clean :kstep-desktop:createDistributable' "$f" | head -1 | cut -d: -f1)"
      ns="$(grep -n 'signing-keychain.sh setup' "$f" | head -1 | cut -d: -f1)"
      ng="$(grep -n 'assert-no-build-daemons.sh' "$f" | head -1 | cut -d: -f1)"
      [ -n "$nb" ] && sed -n "${nb},$((nb+1))p" "$f" | grep -q -- '--no-daemon' || { echo "desktop policy (k): the desktop build lacks --no-daemon in $(basename "$f")" >&2; bad=1; }
      [ -n "$nb" ] && sed -n "${nb},$((nb+1))p" "$f" | grep -q -- 'kotlin.compiler.execution.strategy=in-process' || { echo "desktop policy (k): the desktop build lacks the in-process Kotlin compiler in $(basename "$f")" >&2; bad=1; }
      { [ -n "$nb" ] && [ -n "$ng" ] && [ -n "$ns" ] && [ "$nb" -lt "$ng" ] && [ "$ng" -lt "$ns" ]; } || { echo "desktop policy (k): no build-process guard between the build and the keychain setup in $(basename "$f")" >&2; bad=1; }
    done
    # (k2) the guard must be called with the same path prefix as the other desktop scripts of the same file (the probe has no tools/ checkout)
    for f in "$wf" "$probe"; do
      local gl sl gp sp
      gl="$(grep -vE '^[[:space:]]*#' "$f" | grep 'assert-no-build-daemons.sh' | head -1)"
      sl="$(grep -vE '^[[:space:]]*#' "$f" | grep 'signing-keychain.sh setup' | head -1)"
      gp="$(printf '%s' "$gl" | grep -oE '[A-Za-z0-9_./-]*assert-no-build-daemons\.sh' | head -1)"
      sp="$(printf '%s' "$sl" | grep -oE '[A-Za-z0-9_./-]*signing-keychain\.sh' | head -1)"
      [ -n "$gp" ] && [ -n "$sp" ] && [ "${gp%assert-no-build-daemons.sh}" = "${sp%signing-keychain.sh}" ] || { echo "desktop policy (k): the guard path '$gp' does not share the prefix of '$sp' in $(basename "$f")" >&2; bad=1; }
    done
    # (e) the release gates on the desktop job and carries the dmg through the allow list
    # (q) ADR-0154: the build with bundled natives keeps the daemon rules; both dmg verifications hand --natives on
    nb="$(grep -n 'gradlew clean :kstep-desktop:createNativeDistributable' "$nw" | head -1 | cut -d: -f1)"
    { [ -n "$nb" ] && sed -n "${nb}p" "$nw" | grep -q -- '--no-daemon' && sed -n "${nb}p" "$nw" | grep -q 'strategy=in-process'; } \
      || { echo "desktop policy (q): the native build lacks --no-daemon or the in-process compiler" >&2; bad=1; }
    [ "$(grep -c 'verify-desktop-dmg\.sh.*EXTRA\[@\]' "$nw")" = "2" ] || { echo "desktop policy (q): --natives is not handed to both dmg verifications" >&2; bad=1; }
    grep -q 'needs: \[build, native, docker-build, deb, desktop-dmg, attest\]' "$wf" || { echo "desktop policy (e): publish does not need desktop-dmg" >&2; bad=1; }
    [ "$(awk '/^  [a-z-]+:$/ {job=$1} job == "publish:"' "$nw" | grep -o 'needs.desktop-dmg.result' | wc -l)" -ge 2 ] || { echo "desktop policy (e): publish does not check the desktop result" >&2; bad=1; }
    grep -qF 'kSTEP-$VERSION\\.dmg(\\.sha256|\\.notarised)?' "$wf" || { echo "desktop policy (e): the allow list lacks the dmg" >&2; bad=1; }
    grep -q 'apple-signing-gate.sh' "$nw" && grep -q 'apple-signing-gate.sh' "$np" || { echo "desktop policy (f): the gate script is not used" >&2; bad=1; }
    # (g) the probe cannot release or write
    grep -qE 'contents: write|gh release|softprops|packages: write|gh api' "$np" && { echo "desktop policy (g): the probe can write or release" >&2; bad=1; }
    grep -qE '^  (push|pull_request|pull_request_target|schedule|workflow_run):' "$np" && { echo "desktop policy (g): unexpected probe trigger" >&2; bad=1; }
    grep -qE '^  (pull_request|pull_request_target):' "$nw" && { echo "desktop policy (g): release.yml has a pull_request trigger" >&2; bad=1; }
    # (h) the artifacts hold only the dmg and its checksum, never a key
    grep -qE 'path:.*(p12|p8|keychain|notary)' "$nw" "$np" && { echo "desktop policy (h): a key path is uploaded" >&2; bad=1; }
    # (l) ADR-0143: the marker name appears in no command of job desktop-dmg; only verify-desktop-dmg.sh --signed writes it
    awk '/^  [a-z-]+:$/ {job=$1} job == "desktop-dmg:" && /\.notarised/ {n++} END {exit n > 0}' "$nw" \
      || { echo "desktop policy (l): the marker name appears in job desktop-dmg" >&2; bad=1; }
    # (m) --signed runs only in the then-branch of the HAS_SIGN test, --unsigned only in its else-branch
    awk '/^  [a-z-]+:$/ {job=$1}
         job == "desktop-dmg:" {
           if ($0 ~ /HAS_SIGN" = "true" \]; then/) st = 1
           else if (st == 1 && $0 ~ /^ *else$/) st = 2
           else if (st >= 1 && $0 ~ /^ *fi$/) st = 0
           if ($0 ~ /verify-desktop-dmg\.sh.* --signed/) { sg++; if (st != 1) badc++ }
           if ($0 ~ /verify-desktop-dmg\.sh.* --unsigned/) { un++; if (st != 2) badc++ }
         }
         END {exit !(sg == 1 && un == 1 && !badc)}' "$nw" \
      || { echo "desktop policy (m): verify-desktop-dmg.sh --signed/--unsigned are not in the matching branches of the HAS_SIGN test" >&2; bad=1; }
    # (n) publish compares the marker with the signing state and with the dmg checksum
    awk '/^  [a-z-]+:$/ {job=$1} job == "publish:" && /DMG_SIGNED: \$\{\{ needs\.desktop-dmg\.outputs\.signed \}\}/ {e++} job == "publish:" && /cmp -s "\$MK" "kSTEP-\$VERSION\.dmg\.sha256"/ {c++} job == "publish:" && /DMG_SIGNED" = "true"/ {t++} END {exit !(e >= 2 && c == 1 && t >= 1)}' "$nw" \
      || { echo "desktop policy (n): publish does not cross-check the marker (DMG_SIGNED in both steps, cmp -s of marker and .sha256)" >&2; bad=1; }
    # (o) the tap job does not depend on the desktop job
    awk '/^  [a-z-]+:$/ {job=$1} job == "homebrew-tap:" && /desktop-dmg/ {d++} job == "homebrew-tap:" && /^    needs: \[build, publish\]$/ {n++} END {exit !(d == 0 && n == 1)}' "$nw" \
      || { echo "desktop policy (o): homebrew-tap must need exactly [build, publish] and never mention desktop-dmg" >&2; bad=1; }
    # (p) the tap job downloads the dmg by exact names, never with a wildcard
    awk '/^  [a-z-]+:$/ {job=$1} job == "homebrew-tap:" && /-p "\$D" -p "\$D\.sha256" -p "\$D\.notarised"/ {e++} job == "homebrew-tap:" && /kSTEP-[*?]|kSTEP\*/ {w++} END {exit !(e == 1 && w == 0)}' "$nw" \
      || { echo "desktop policy (p): the tap job must download the dmg, its .sha256 and the marker by exact names" >&2; bad=1; }
    # (i) the Apple secrets arrive only through env:, never inline in a run block (covered by the no-expression check too)
    return "$bad"
  }
  [ -f "$PROBE" ]; check "the desktop signing probe workflow exists" $?
  check_desktop_policy "$WF" "$PROBE" 2>"$WORK/dpolicy.err"; check "desktop dmg policy holds (secrets, rights, cleanup, gating, probe)" $?
  # mutate <src> <dst> <anchor> <old> <new>: replace the first <old> after <anchor> (python: no sed escaping)
  mutate_wf() {
    python3 -I - "$@" <<'PY'
import sys
src, dst, anchor, old, new = sys.argv[1:6]
s = open(src).read()
i = s.index(anchor)
j = s.index(old, i)
open(dst, "w").write(s[:j] + new + s[j + len(old):])
PY
  }
  desk_mutant() { # <name> <which: release|probe> <anchor> <old> <new>
    local src="$WF" other="$PROBE" out="$WORK/dm.yml"
    if [ "$2" = probe ]; then src="$PROBE"; fi
    mutate_wf "$src" "$out" "$3" "$4" "$5" || { check "desktop mutation [$1] applies" 1; return; }
    if [ "$2" = probe ]; then ! check_desktop_policy "$WF" "$out" 2>/dev/null; else ! check_desktop_policy "$out" "$other" 2>/dev/null; fi
    check "desktop policy catches mutation: $1" $?
  }
  desk_mutant "cleanup without if: always()" release "Remove the signing keychain and the notary key" "if: always()" "if: success()"
  desk_mutant "probe cleanup without if: always()" probe "Remove the signing keychain and the notary key" "if: always()" "if: success()"
  desk_mutant "desktop-dmg gets contents: write" release "  desktop-dmg:" "contents: read" "contents: write"
  desk_mutant "an Apple secret in the publish job" release "  publish:" "    runs-on: ubuntu-latest" $'    runs-on: ubuntu-latest\n    env:\n      LEAK: ${{ secrets.APPLE_TEAM_ID }}'
  desk_mutant "the allow list loses the dmg" release "NRE=" '|kSTEP-$VERSION\\.dmg(\\.sha256|\\.notarised)?' ""
  desk_mutant "the allow list loses the marker" release "NRE=" '|\\.notarised' ""
  desk_mutant "the marker is touched in the unsigned branch" release "Verify the dmg" "STATE='UNSIGNED (Apple secrets not set)'" $'STATE=\'UNSIGNED (Apple secrets not set)\'\n            touch "dmg-out/kSTEP-$VERSION.dmg.notarised"'
  desk_mutant "the marker is written by a workflow step" release "Checksum" 'run: bash tools/scripts/release/checksum.sh "dmg-out/kSTEP-$VERSION.dmg"' $'run: |\n          bash tools/scripts/release/checksum.sh "dmg-out/kSTEP-$VERSION.dmg"\n          cp "dmg-out/kSTEP-$VERSION.dmg.sha256" "dmg-out/kSTEP-$VERSION.dmg.notarised"'
  desk_mutant "--signed runs outside the HAS_SIGN branch" release "Verify the dmg" 'if [ "$HAS_SIGN" = "true" ]; then' 'if [ "$HAS_SIGN" = "false" ]; then'
  desk_mutant "publish no longer compares the marker" release "  publish:" 'cmp -s "$MK" "kSTEP-$VERSION.dmg.sha256" ||' 'true ||'
  desk_mutant "publish verify step loses DMG_SIGNED" release "Re-validate tag and verify checksum" 'DMG_SIGNED: ${{ needs.desktop-dmg.outputs.signed }}' 'DMG_UNUSED: x'
  desk_mutant "the tap job needs desktop-dmg" release "  homebrew-tap:" "needs: [build, publish]" "needs: [build, publish, desktop-dmg]"
  desk_mutant "the tap downloads the dmg with a wildcard" release "Download the notarised desktop dmg" '-p "$D" -p "$D.sha256" -p "$D.notarised"' "-p 'kSTEP-*'"
  desk_mutant "publish no longer needs desktop-dmg" release "  publish:" "needs: [build, native, docker-build, deb, desktop-dmg, attest]" "needs: [build, native, docker-build, deb, attest]"
  desk_mutant "publish ignores the desktop result" release "  publish:" "needs.desktop-dmg.result" "needs.deb.result"
  desk_mutant "the desktop build keeps the Gradle daemon (release)" release "Build the app image (JVM-only" "--no-daemon " ""
  desk_mutant "the native desktop build keeps the Gradle daemon" release "Build the app image with bundled" "--no-daemon " ""
  desk_mutant "an unsigned native dmg is verified without --natives" release "STATE='signed + notarised'" '--unsigned ${EXTRA[@]+"${EXTRA[@]}"}' "--unsigned"
  desk_mutant "the desktop build keeps the Gradle daemon (probe)" probe "Build the app image" "--no-daemon " ""
  desk_mutant "the Kotlin compile daemon is allowed (release)" release "Build the app image (JVM-only" "-Pkotlin.compiler.execution.strategy=in-process " ""
  desk_mutant "no build-process guard (release)" release "No build process survives the build" "assert-no-build-daemons.sh" "true"
  desk_mutant "the guard path is wrong (probe)" probe "No build process survives the build" "bash scripts/desktop/assert-no-build-daemons.sh" "bash tools/scripts/desktop/assert-no-build-daemons.sh"
  desk_mutant "the guard path is wrong (release)" release "No build process survives the build" "bash tools/scripts/desktop/assert-no-build-daemons.sh" "bash scripts/desktop/assert-no-build-daemons.sh"
  desk_mutant "no build-process guard (probe)" probe "No build process survives the build" "assert-no-build-daemons.sh" "true"
  desk_mutant "a Gradle call between setup and cleanup (release)" release "Sign the app image" "run: |" $'run: |\n          ./gradlew help'
  desk_mutant "a Gradle call between setup and cleanup (probe)" probe "Sign the app image" "run: |" $'run: |\n          ./gradlew help'
  desk_mutant "xtrace in the keychain step" release "Set up the signing keychain and the notary key" "run: bash tools/scripts/desktop/signing-keychain.sh setup" $'run: |\n          set -x\n          bash tools/scripts/desktop/signing-keychain.sh setup'
  desk_mutant "the gate script is not used (release)" release "Decide whether the dmg is signed" "apple-signing-gate.sh" "something-else.sh"
  desk_mutant "probe can release" probe "Upload the probe dmg" "retention-days: 3" $'retention-days: 3\n      - run: gh release upload x y'
  desk_mutant "probe gets contents: write" probe "jobs:" "contents: read" "contents: write"
  desk_mutant "probe gets a push trigger" probe "on:" "  workflow_dispatch:" $'  push:\n  workflow_dispatch:'
  desk_mutant "release.yml gets a pull_request trigger" release $'\non:\n' "  push:" $'  pull_request:\n  push:'
  desk_mutant "a key file is uploaded" probe "Upload the probe dmg" "path: dmg-out/" 'path: ${{ runner.temp }}/kstep-notary/AuthKey.p8'
  # The probe obeys the same hygiene as release.yml.
  awk '/^ *run: *[|>]?-?$/ {inrun=1; ind=match($0,/[^ ]/); next}
       /^ *run: / {if ($0 ~ /\$\{\{/) bad=1; next}
       inrun { if ($0 ~ /^ *$/) next; cur=match($0,/[^ ]/); if (cur<=ind) inrun=0; else if ($0 ~ /\$\{\{/) bad=1 }
       END {exit bad}' "$PROBE"; check "the probe has no \${{ }} expression inside a run: block" $?
  ! grep -E '^ *-? *uses: ' "$PROBE" | grep -vqE '@[0-9a-f]{40}( |$)'; check "every action in the probe is pinned to a 40-character SHA" $?
  grep -q 'has_desktop' "$WF" && grep -q "grep -q 'skiko.library.path' src/kstep-desktop/build.gradle.kts" "$WF" && ! grep -q 'grep -q .register<DmgTask>' "$WF"; check "release.yml detects desktop support in the tagged source (old tags skip the job)" $?
fi

# ---- bundled natives (ADR-0154): bundle-desktop-natives.sh and check-app-linkage.sh with stub Mach-O tools, also on Linux ----
# A fake Mach-O file is a text file: "MACHO-LIB", then lines "ID|DEP|RPATH <path>", "MINOS <v>", "ARCH <archs>", "SIGNED".
if command -v python3 >/dev/null 2>&1; then
  NB="$WORK/nb"; NS="$NB/bin"; mkdir -p "$NS"
  cat > "$NS/uname" <<'STUB'
#!/usr/bin/env bash
case "$1" in -s) echo Darwin ;; -m) echo arm64 ;; *) echo Darwin ;; esac
STUB
  cat > "$NS/otool" <<'STUB'
#!/usr/bin/env bash
awk '$1=="ID" {print "      cmd LC_ID_DYLIB"; print "     name " $2 " (offset 24)"}
     $1=="DEP" {print "      cmd LC_LOAD_DYLIB"; print "     name " $2 " (offset 24)"}
     $1=="RPATH" {print "      cmd LC_RPATH"; print "     path " $2 " (offset 12)"}
     $1=="MINOS" {print "      cmd LC_BUILD_VERSION"; print "    minos " $2}' "${*: -1}"
STUB
  cat > "$NS/install_name_tool" <<'STUB'
#!/usr/bin/env bash
f="${*: -1}"
while [ "$#" -gt 1 ]; do
  case "$1" in
    -id) awk -v n="$2" '$1=="ID" {$2=n} {print}' "$f" > "$f.new"; shift 2 ;;
    -change) awk -v o="$2" -v n="$3" '$1=="DEP" && $2==o {$2=n} {print}' "$f" > "$f.new"; shift 3 ;;
    -delete_rpath) awk -v o="$2" '!($1=="RPATH" && $2==o)' "$f" > "$f.new"; shift 2 ;;
    *) exit 1 ;;
  esac
  mv "$f.new" "$f"
done
STUB
  cat > "$NS/lipo" <<'STUB'
#!/usr/bin/env bash
if [ "$1" = "-thin" ]; then awk '$1=="ARCH" {$2="arm64"; NF=2} {print}' "$3" > "$5"; exit 0; fi
a="$(sed -n 's/^ARCH //p' "${*: -1}")"; echo "${a:-arm64}"
STUB
  cat > "$NS/codesign" <<'STUB'
#!/usr/bin/env bash
last="${*: -1}"
case "$*" in
  *--verify*) [ -d "$last" ] || grep -q '^SIGNED' "$last" ;;
  *--sign*) [ -d "$last" ] || echo SIGNED >> "$last" ;;
esac
STUB
  cat > "$NS/file" <<'STUB'
#!/usr/bin/env bash
case "$(head -c 9 "${*: -1}" 2>/dev/null)" in MACHO-LIB) echo "Mach-O 64-bit dynamically linked shared library arm64" ;; *) echo data ;; esac
STUB
  cat > "$NS/PlistBuddy" <<'STUB'
#!/usr/bin/env bash
cmd="$2"; f="$3"
case "$cmd" in
  Print*) sed -n 's/^LSMinimumSystemVersion=//p' "$f" | grep . ;;
  Set*) echo "LSMinimumSystemVersion=${cmd##* }" > "$f" ;;
  Add*) echo "LSMinimumSystemVersion=${cmd##* }" >> "$f" ;;
esac
STUB
  chmod +x "$NS"/*
  nbenv() { env PATH="$NS:$PATH" KSTEP_BREW_PREFIX="$NB/brew" "$@"; }

  keg() { # <formula> <version> <licence>
    local d="$NB/brew/Cellar/$1/$2"
    mkdir -p "$d/lib" "$NB/brew/opt"
    ln -sfn "../Cellar/$1/$2" "$NB/brew/opt/$1"
    printf '{"packages":[{"name":"%s","SPDXID":"SPDXRef-Archive-%s-src","versionInfo":"%s","licenseConcluded":"%s","downloadLocation":"https://example.invalid/%s.tar.gz","checksums":[{"algorithm":"SHA256","checksumValue":"abc123-%s"}]}]}\n' \
      "$1" "$1" "$2" "$3" "$1" "$1" > "$d/sbom.spdx.json"
    printf '{"source":{"tap_git_head":"feedc0de"}}\n' > "$d/INSTALL_RECEIPT.json"
  }
  macho() { # <file> <line>...
    local f="$1"; shift
    { echo MACHO-LIB; printf '%s\n' "$@"; } > "$f"
  }
  nb_reset() {
    rm -rf "$NB/brew" "$NB/build" "$NB/kSTEP.app"
    mkdir -p "$NB/build" "$NB/kSTEP.app/Contents/MacOS"
    echo "LSMinimumSystemVersion=11.0" > "$NB/kSTEP.app/Contents/Info.plist"
    keg opencascade 7.9.3_1 LGPL-2.1-only; keg tbb 2023.2.0 Apache-2.0; keg freetype 2.15.0 FTL
    keg libpng 1.6.59 libpng-2.0; keg brotli 1.2.1 MIT; keg eigen 5.0.1 MPL-2.0; keg boost 1.92.0 BSL-1.0
    local O="$NB/brew/Cellar/opencascade/7.9.3_1/lib"
    macho "$NB/build/libkstep_occt_bridge.dylib" "ID @rpath/libkstep_occt_bridge.dylib" "DEP @rpath/libTKMath.7.9.dylib" "DEP /usr/lib/libc++.1.dylib" "RPATH $NB/brew/opt/opencascade/lib" "MINOS 14.0"
    macho "$NB/build/libkstep_planegcs_bridge.dylib" "ID @rpath/libkstep_planegcs_bridge.dylib" "DEP /usr/lib/libSystem.B.dylib" "MINOS 14.0"
    macho "$O/libTKMath.7.9.3.dylib" "ID @rpath/libTKMath.7.9.dylib" "DEP @rpath/libTKernel.7.9.dylib" "DEP $NB/brew/opt/tbb/lib/libtbb.12.dylib" "RPATH @loader_path/../lib" "MINOS 15.0"
    ln -s libTKMath.7.9.3.dylib "$O/libTKMath.7.9.dylib"
    macho "$O/libTKernel.7.9.3.dylib" "ID @rpath/libTKernel.7.9.dylib" "MINOS 15.0" "ARCH x86_64 arm64"
    ln -s libTKernel.7.9.3.dylib "$O/libTKernel.7.9.dylib"
    macho "$NB/brew/Cellar/tbb/2023.2.0/lib/libtbb.12.dylib" "ID $NB/brew/opt/tbb/lib/libtbb.12.dylib" "MINOS 14.0"
    cp "$HERE/../../kstep-desktop/packaging/macos/native-licenses.tsv" "$NB/manifest.tsv"
  }
  BN="$HERE/bundle-desktop-natives.sh"; LA="$HERE/check-app-linkage.sh"
  bundle() { nbenv bash "$BN" "$NB/kSTEP.app" "$NB/build/libkstep_occt_bridge.dylib" "$NB/build/libkstep_planegcs_bridge.dylib" \
    "$NB/manifest.tsv" "$HERE/../../kstep-desktop/packaging/macos/licenses" "$HERE/desktop-source-offer.txt" 0.9.1; }
  FWN="$NB/kSTEP.app/Contents/Frameworks"; RESN="$NB/kSTEP.app/Contents/Resources/licenses"

  nb_reset
  expect_rc "bundle: success" 0 bundle
  contains "$WORK/out" "minos_floor=15.0"; check "bundle: floor is the highest minos" $?
  contains "$WORK/out" "bundled=5"; check "bundle: closure has the five libraries" $?
  [ -f "$FWN/libTKMath.7.9.dylib" ] && [ ! -L "$FWN/libTKMath.7.9.dylib" ]; check "bundle: copied under the install name, as a real file" $?
  grep -qx 'DEP @loader_path/libTKernel.7.9.dylib' "$FWN/libTKMath.7.9.dylib" && grep -qx 'DEP @loader_path/libtbb.12.dylib' "$FWN/libTKMath.7.9.dylib" && ! grep -q '^RPATH' "$FWN"/*; check "bundle: references rewritten, no rpath left" $?
  grep -qx 'ARCH arm64' "$FWN/libTKernel.7.9.dylib"; check "bundle: fat library thinned" $?
  contains "$RESN/SOURCE-OFFER.txt" "abc123-opencascade" && contains "$RESN/SOURCE-OFFER.txt" "feedc0de" && ! grep -q '@[A-Z0-9_]*@' "$RESN/SOURCE-OFFER.txt"; check "bundle: source offer filled from the keg metadata" $?
  [ -s "$RESN/THIRD-PARTY-NOTICES.txt" ] && [ -s "$RESN/LGPL-2.1.txt" ] && [ -s "$RESN/OCCT_LGPL_EXCEPTION.txt" ]; check "bundle: licence material present" $?
  expect_rc "linkage: the bundled app passes" 0 nbenv bash "$LA" "$NB/kSTEP.app"
  expect_rc "bundle: a second run is refused" 1 bundle
  contains "$WORK/err" "already exists"; check "bundle: says why" $?

  nb_reset; grep -v '^tbb' "$NB/manifest.tsv" > "$NB/m2"; mv "$NB/m2" "$NB/manifest.tsv"
  expect_rc "bundle: formula without a manifest row" 1 bundle
  contains "$WORK/err" "no licence manifest entry for 'tbb'" && [ ! -e "$FWN" ]; check "bundle: nothing changed after the licence gate" $?
  nb_reset; keg tbb 2023.2.0 GPL-2.0-only
  awk -F'\t' -v OFS='\t' '$1=="tbb" {$3="GPL-2.0-only"} {print}' "$NB/manifest.tsv" > "$NB/m2"; mv "$NB/m2" "$NB/manifest.tsv"
  grep -q 'GPL-2.0-only' "$NB/manifest.tsv"; check "bundle: GPL mutation applied" $?
  expect_rc "bundle: GPL-only library" 1 bundle
  contains "$WORK/err" "must not be bundled"; check "bundle: GPL-only reported" $?
  nb_reset; keg tbb 2023.2.0 MIT
  expect_rc "bundle: keg licence differs from the manifest" 1 bundle
  contains "$WORK/err" "licence changed upstream"; check "bundle: licence change reported" $?
  nb_reset; mkdir -p "$NB/brew/Cellar/tbb/2023.2.0/other"
  macho "$NB/brew/Cellar/tbb/2023.2.0/other/libTKernel.7.9.dylib" "ID x" "MINOS 14.0"
  echo "DEP $NB/brew/Cellar/tbb/2023.2.0/other/libTKernel.7.9.dylib" >> "$NB/brew/Cellar/tbb/2023.2.0/lib/libtbb.12.dylib"
  expect_rc "bundle: two different files with one name" 1 bundle
  contains "$WORK/err" "name collision"; check "bundle: collision reported" $?
  nb_reset; echo "DEP @rpath/libnowhere.dylib" >> "$NB/build/libkstep_occt_bridge.dylib"
  expect_rc "bundle: unresolvable @rpath reference" 1 bundle
  nb_reset; macho "$NB/libfree.dylib" "ID x" "MINOS 14.0"; echo "DEP $NB/libfree.dylib" >> "$NB/build/libkstep_occt_bridge.dylib"
  expect_rc "bundle: library outside the Cellar" 1 bundle
  expect_rc "bundle: missing arguments" 2 nbenv bash "$BN" "$NB/kSTEP.app"

  linkage_case() { # <name> <commands that break the bundled app>
    nb_reset; bundle >/dev/null 2>&1; eval "$2"
    expect_rc "linkage: $1" 1 nbenv bash "$LA" "$NB/kSTEP.app"
  }
  linkage_case "Homebrew reference" 'echo "DEP /opt/homebrew/opt/x/lib/libx.dylib" >> "$FWN/libtbb.12.dylib"'
  linkage_case "@rpath dependency" 'echo "DEP @rpath/libTKernel.7.9.dylib" >> "$FWN/libtbb.12.dylib"'
  linkage_case "LC_RPATH left" 'echo "RPATH @loader_path" >> "$FWN/libtbb.12.dylib"'
  linkage_case "dependency not bundled" 'rm "$FWN/libTKernel.7.9.dylib"'
  linkage_case "bridge outside Frameworks" 'cp "$FWN/libkstep_occt_bridge.dylib" "$NB/kSTEP.app/Contents/MacOS/"'
  linkage_case "missing manifest entry" 'grep -v "^libtbb" "$RESN/native-licenses.tsv" > "$NB/t"; cp "$NB/t" "$RESN/native-licenses.tsv"'
  linkage_case "GPL-only entry" 'sed "s/Apache-2.0/GPL-3.0-only/" "$RESN/native-licenses.tsv" > "$NB/t"; cp "$NB/t" "$RESN/native-licenses.tsv"'
  linkage_case "licence text missing" 'rm "$RESN/LGPL-2.1.txt"'
  linkage_case "unsigned library" 'grep -v "^SIGNED" "$FWN/libtbb.12.dylib" > "$NB/t"; cp "$NB/t" "$FWN/libtbb.12.dylib"'
  linkage_case "minos above the Info.plist" 'echo "LSMinimumSystemVersion=14.0" > "$NB/kSTEP.app/Contents/Info.plist"'
  linkage_case "x86_64 slice" 'echo "ARCH x86_64" >> "$FWN/libtbb.12.dylib"'
  linkage_case "build path in a runtime binary" 'macho "$NB/kSTEP.app/Contents/MacOS/tool" "DEP /Users/someone/libx.dylib"'
  linkage_case "symlink in Frameworks" 'ln -s libtbb.12.dylib "$FWN/libalias.dylib"'
  expect_rc "linkage: missing argument" 2 nbenv bash "$LA"
  for ok in MIT "Apache-2.0 AND LGPL-2.0-or-later" "FTL OR GPL-2.0-or-later" "GPL-2.0-only WITH Classpath-exception-2.0"; do
    ! bash -c '. "$1"; licence_denied "$2"' _ "$HERE/licence-policy.sh" "$ok"; check "licence policy allows $ok" $?
  done
  for bad in GPL-2.0-only "MIT AND GPL-3.0-or-later" AGPL-3.0-only "MIT OR AGPL-3.0-only" SSPL-1.0 "(GPL-2.0-only OR GPL-3.0-only)"; do
    bash -c '. "$1"; licence_denied "$2"' _ "$HERE/licence-policy.sh" "$bad"; check "licence policy denies $bad" $?
  done

  # -- verify-desktop-dmg --natives is a trailing option of both modes
  expect_rc "verify-dmg --natives: still needs a mode" 2 bash "$HERE/verify-desktop-dmg.sh" x.dmg 1.0.0 --natives
  expect_rc "verify-dmg --natives: unknown file is a usage error" 2 bash "$HERE/verify-desktop-dmg.sh" "$NB/kSTEP-1.0.0.dmg" 1.0.0 --unsigned --natives
  contains "$WORK/err" "file not found"; check "verify-dmg --natives: the option was accepted" $?
  expect_rc "verify-dmg --natives with --signed: team still parsed" 2 bash "$HERE/verify-desktop-dmg.sh" "$NB/kSTEP-1.0.0.dmg" 1.0.0 --signed ABCDE12345 --natives
  contains "$WORK/err" "file not found"; check "verify-dmg --natives --signed: accepted" $?
fi

# ---- check-ci-green (release gate, ADR-0184) -----------------------------------------
G="$HERE/check-ci-green.sh"
if command -v jq >/dev/null 2>&1; then
  ev() { printf '%s' "$1" | bash "$G" --evaluate >"$WORK/out" 2>"$WORK/err"; }
  ev '[{"status":"completed","conclusion":"success","created_at":"2026-12-01T10:00:00Z"}]'; check "gate: one successful run passes" $?
  ev '[]'; [ $? -eq 1 ]; check "gate: no run fails" $?
  contains "$WORK/out" "no ci.yml run"; check "gate: no run says so" $?
  ev '[{"status":"in_progress","conclusion":null,"created_at":"2026-12-01T10:00:00Z"}]'; [ $? -eq 1 ]; check "gate: running fails" $?
  contains "$WORK/out" "still queued or in progress"; check "gate: running says so" $?
  ev '[{"status":"completed","conclusion":"failure","created_at":"2026-12-01T10:00:00Z"}]'; [ $? -eq 1 ]; check "gate: failure fails" $?
  ev '[{"status":"completed","conclusion":"cancelled","created_at":"2026-12-01T10:00:00Z"}]'; [ $? -eq 1 ]; check "gate: cancelled fails" $?
  ev '[{"status":"completed","conclusion":"failure","created_at":"2026-12-01T10:00:00Z"},{"status":"completed","conclusion":"success","created_at":"2026-12-01T11:00:00Z"}]'; check "gate: newer success after an older failure passes" $?
  ev '[{"status":"completed","conclusion":"success","created_at":"2026-12-01T10:00:00Z"},{"status":"completed","conclusion":"failure","created_at":"2026-12-01T11:00:00Z"}]'; [ $? -eq 1 ]; check "gate: newer failure after an older success fails" $?
  ev '[{"status":"completed","conclusion":"success","created_at":"2026-12-01T10:00:00Z"},{"status":"queued","conclusion":null,"created_at":"2026-12-01T11:00:00Z"}]'; [ $? -eq 1 ]; check "gate: a queued run next to a success fails" $?
  ev '[{"status":"completed","conclusion":null,"created_at":"2026-12-01T10:00:00Z"}]'; [ $? -eq 1 ]; check "gate: completed without conclusion fails" $?

  # fetch mode with a fake gh on PATH
  FAKE="$WORK/fakebin"; mkdir -p "$FAKE"
  SHA="0123456789abcdef0123456789abcdef01234567"
  fakegh() { printf '#!/usr/bin/env bash\n%s\n' "$1" > "$FAKE/gh"; chmod +x "$FAKE/gh"; }
  fakegh 'echo "[{\"status\":\"completed\",\"conclusion\":\"success\",\"created_at\":\"2026-12-01T10:00:00Z\"}]"'
  expect_rc "gate fetch: green" 0 env PATH="$FAKE:$PATH" GH_TOKEN=x REPO=a/b COMMIT="$SHA" bash "$G"
  fakegh 'echo "[{\"status\":\"completed\",\"conclusion\":\"failure\",\"created_at\":\"2026-12-01T10:00:00Z\"}]"'
  expect_rc "gate fetch: red fails" 1 env PATH="$FAKE:$PATH" GH_TOKEN=x REPO=a/b COMMIT="$SHA" bash "$G"
  contains "$WORK/err" "::error::"; check "gate fetch: red emits ::error::" $?
  expect_rc "gate fetch: red in a dry run is only a warning" 0 env PATH="$FAKE:$PATH" GH_TOKEN=x REPO=a/b COMMIT="$SHA" DRY_RUN=true bash "$G"
  contains "$WORK/out" "::warning::"; check "gate fetch: dry run emits ::warning::" $?
  fakegh 'echo "boom" >&2; exit 1'
  expect_rc "gate fetch: an API failure fails closed" 1 env PATH="$FAKE:$PATH" GH_TOKEN=x REPO=a/b COMMIT="$SHA" bash "$G"
  expect_rc "gate fetch: an API failure also fails in a dry run" 1 env PATH="$FAKE:$PATH" GH_TOKEN=x REPO=a/b COMMIT="$SHA" DRY_RUN=true bash "$G"
  fakegh 'echo "[]"'
  expect_rc "gate fetch: no run fails" 1 env PATH="$FAKE:$PATH" GH_TOKEN=x REPO=a/b COMMIT="$SHA" bash "$G"
  expect_rc "gate fetch: rejects a short commit" 2 env PATH="$FAKE:$PATH" GH_TOKEN=x REPO=a/b COMMIT=abc bash "$G"
  expect_rc "gate fetch: rejects a hostile repo name" 2 env PATH="$FAKE:$PATH" GH_TOKEN=x REPO='a/b;rm' COMMIT="$SHA" bash "$G"
else
  echo "SKIP: jq not installed, check-ci-green.sh not tested" >&2
fi

echo "PASS $PASSED/$TOTAL"
[ "$PASSED" -eq "$TOTAL" ]
