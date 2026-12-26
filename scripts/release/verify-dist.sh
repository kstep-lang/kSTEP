#!/usr/bin/env bash
# Verify the kstep-cli distribution zip and smoke-test it.
# Usage: verify-dist.sh <zip> <version> [fixture] [targets-fixture]
# Needs a JDK 21 `java` on PATH / JAVA_HOME. Fixture default: hello-assembly.kstep.kts; the targets fixture (a script with
# an export { } block, ADR-0065) defaults to export-block.kstep.kts next to the fixture.
set -euo pipefail

if [ "$#" -lt 2 ] || [ "$#" -gt 4 ]; then
  echo "::error::usage: verify-dist.sh <zip> <version> [fixture] [targets-fixture]" >&2
  exit 2
fi
ZIP="$1"
VERSION="$2"
FIXTURE="${3:-kstep-tests/src/test/resources/hello-assembly.kstep.kts}"
TARGETS_FIXTURE="${4:-$(dirname "$FIXTURE")/export-block.kstep.kts}"
ROOT="kstep-cli-$VERSION"

fail() { echo "::error::verify-dist: $*" >&2; exit 1; }
[ -f "$ZIP" ] || fail "$ZIP not found"
command -v unzip >/dev/null 2>&1 || fail "unzip not available"

LIST="$(unzip -Z1 "$ZIP")"
has() { printf '%s\n' "$LIST" | grep -qxF -- "$1"; }

has "$ROOT/bin/kstep-cli" || fail "missing $ROOT/bin/kstep-cli"
has "$ROOT/bin/kstep-cli.bat" || fail "missing $ROOT/bin/kstep-cli.bat"
has "$ROOT/lib/kstep-cli-$VERSION.jar" || fail "missing $ROOT/lib/kstep-cli-$VERSION.jar"

has "$ROOT/LICENSE" || fail "missing $ROOT/LICENSE"
has "$ROOT/NOTICE" || fail "missing $ROOT/NOTICE"

DUPES="$(printf '%s\n' "$LIST" | sort | uniq -d)"
[ -z "$DUPES" ] || fail "duplicate zip entries (Gradle 9 duplicate strategy): $DUPES"

NATIVE="$(printf '%s\n' "$LIST" | grep -E '\.(so|dylib|dll)$' || true)"
[ -z "$NATIVE" ] || fail "native libraries found in zip: $NATIVE"

# The CLI zip must stay free of the AI module and an HTTP client (ADR-0056, ADR-0195). Checked before the UI guard,
# whose `kstep-desktop-` pattern would otherwise swallow the AI module. The CLI zip legitimately carries the Ktor
# SERVER jars of kstep-mcp, so only the client artifacts are rejected, not every ktor-* jar.
AI_JARS="$(printf '%s\n' "$LIST" | grep -E "/lib/(kstep-desktop-ai-|ktor-client-)" || true)"
[ -z "$AI_JARS" ] || fail "AI/LLM client jars found in CLI zip: $AI_JARS"

# ... and free of the Compose desktop/viewer modules (ADR-0051).
UI_JARS="$(printf '%s\n' "$LIST" | grep -E "/lib/(kstep-desktop-|kstep-viewer-|skiko|desktop-jvm|org\.jetbrains\.compose)" || true)"
[ -z "$UI_JARS" ] || fail "desktop/compose jars found in CLI zip: $UI_JARS"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
unzip -q "$ZIP" -d "$TMP/x"
for pat in kstep-geometry kstep-constraints kstep-sketch; do
  for jar in "$TMP/x/$ROOT/lib/$pat"-*.jar; do
    [ -f "$jar" ] || continue
    if unzip -Z1 "$jar" | grep -qE '^dev/kstep/[^/]+/native/'; then
      fail "$(basename "$jar") embeds native bridge resources (dev/kstep/*/native/)"
    fi
  done
done

# Smoke tests.
BIN="$TMP/x/$ROOT/bin/kstep-cli"
chmod +x "$BIN"
HELP="$("$BIN" --help)" || fail "kstep-cli --help exited non-zero"
printf '%s' "$HELP" | grep -q 'Usage:' || fail "--help output lacks 'Usage:'"

[ -f "$FIXTURE" ] || fail "fixture $FIXTURE not found"
OUTFILE="$TMP/smoke.step"
"$BIN" export "$FIXTURE" --out "$OUTFILE" || fail "kstep-cli export failed"
[ -f "$OUTFILE" ] || fail "export produced no file"
FIRST="$(head -n 1 "$OUTFILE" | tr -d '\r')"
[ "$FIRST" = "ISO-10303-21;" ] || fail "exported file does not start with ISO-10303-21; (got: $FIRST)"

# Import smoke test: the zip ships no native bridge, so importing the file just exported must end with the one-line
# JSON error geometry_unavailable (exit 1), never with a crash or a hang (ADR-0038).
rc=0
IMP="$("$BIN" import "$OUTFILE" --output json 2>"$TMP/import.err")" || rc=$?
[ "$rc" -eq 1 ] || fail "kstep-cli import (no native bridge) exited $rc, expected 1"
[ "$(printf '%s\n' "$IMP" | wc -l | tr -d ' ')" = "1" ] || fail "import stdout is not one JSON line"
printf '%s' "$IMP" | grep -q '"errorKind":"geometry_unavailable"' \
  || fail "import did not report geometry_unavailable (got: $IMP)"

# Convert smoke test (ADR-0060): script -> note -> script, text only (no native bridge needed), and the round trip must
# return the fixture unchanged when it ends with a line break.
FIXTURE_NAME="$(basename "$FIXTURE")"
STEM="${FIXTURE_NAME%.kstep.kts}"
mkdir -p "$TMP/okf" "$TMP/kts"
"$BIN" convert "$FIXTURE" --to okf --out "$TMP/okf" >/dev/null || fail "kstep-cli convert --to okf failed"
[ -f "$TMP/okf/$STEM.md" ] || fail "convert --to okf produced no $STEM.md"
"$BIN" convert "$TMP/okf/$STEM.md" --to kts --out "$TMP/kts" >/dev/null || fail "kstep-cli convert --to kts failed"
[ -f "$TMP/kts/$STEM.kstep.kts" ] || fail "convert --to kts produced no $STEM.kstep.kts"
if [ -z "$(tail -c 1 "$FIXTURE")" ]; then
  cmp -s "$FIXTURE" "$TMP/kts/$STEM.kstep.kts" || fail "convert round trip changed the script"
fi

# Convert JSON + folder smoke test (ADR-0061): --output json prints exactly one JSON line, and a folder converts too.
# --out is never created by the command, so the folders exist beforehand.
mkdir -p "$TMP/okf-json" "$TMP/kts-dir"
J="$("$BIN" convert "$FIXTURE" --to okf --out "$TMP/okf-json" --output json --tag smoke)" \
  || fail "kstep-cli convert --output json failed"
[ "$(printf '%s\n' "$J" | wc -l | tr -d ' ')" = "1" ] || fail "convert json is not one line"
{ printf '%s' "$J" | grep -q '"status":"success"' && printf '%s' "$J" | grep -q '"command":"convert"'; } \
  || fail "convert json did not report success (got: $J)"
"$BIN" convert "$TMP/okf" --to kts --out "$TMP/kts-dir" >/dev/null || fail "kstep-cli convert of a folder failed"
[ -f "$TMP/kts-dir/$STEM.kstep.kts" ] || fail "folder convert produced no $STEM.kstep.kts"

# Recursive folder convert (ADR-0071): sub-folders are mirrored below --out, the JSON says so and names the relative target.
mkdir -p "$TMP/tree/a/b" "$TMP/tree-out"
cp "$TMP/okf/$STEM.md" "$TMP/tree/a/b/x.md"
J="$("$BIN" convert "$TMP/tree" --to kts --out "$TMP/tree-out" --recursive --output json)" \
  || fail "kstep-cli convert --recursive failed"
[ "$(printf '%s\n' "$J" | wc -l | tr -d ' ')" = "1" ] || fail "convert --recursive json is not one line"
printf '%s' "$J" | grep -q '"recursive":true' || fail "convert --recursive json does not say recursive (got: $J)"
printf '%s' "$J" | grep -q '"target":"a/b/x.kstep.kts"' \
  || fail "convert --recursive json names no relative target (got: $J)"
[ -f "$TMP/tree-out/a/b/x.kstep.kts" ] || fail "convert --recursive did not mirror a/b/x.kstep.kts"

# Declared export targets (ADR-0065): STEP only (the zip ships no native bridge). One JSON line, the declared file is
# written, and a second run over the existing file must fail (exit 1) without --force.
[ -f "$TARGETS_FIXTURE" ] || fail "targets fixture $TARGETS_FIXTURE not found"
mkdir -p "$TMP/targets"
J="$("$BIN" export "$TARGETS_FIXTURE" --all-targets --out-dir "$TMP/targets" --output json)" \
  || fail "kstep-cli export --all-targets failed"
[ "$(printf '%s\n' "$J" | wc -l | tr -d ' ')" = "1" ] || fail "export --all-targets json is not one line"
{ printf '%s' "$J" | grep -q '"status":"success"' && printf '%s' "$J" | grep -q '"command":"export"'; } \
  || fail "export --all-targets json did not report success (got: $J)"
[ -f "$TMP/targets/export-block-smoke.step" ] || fail "declared target not written"
[ "$(head -n 1 "$TMP/targets/export-block-smoke.step" | tr -d '\r')" = "ISO-10303-21;" ] \
  || fail "declared target does not start with ISO-10303-21;"
rc=0
"$BIN" export "$TARGETS_FIXTURE" --all-targets --out-dir "$TMP/targets" >/dev/null 2>&1 || rc=$?
[ "$rc" -eq 1 ] || fail "export --all-targets over an existing file exited $rc, expected 1 (no --force)"

# Verify smoke test (ADR-0198): an open requirement needs no native bridge and must end incomplete (exit 4).
mkdir -p "$TMP/verify"
cat > "$TMP/verify/v.kstep.kts" <<'KSTEP'
stepFile(fileName = "v.step") {
    requirement("R", "t") { notMeasurable("manual") }
}
KSTEP
rc=0
"$BIN" verify "$TMP/verify/v.kstep.kts" --out "$TMP/verify/report.json" >/dev/null || rc=$?
[ "$rc" -eq 4 ] || fail "kstep-cli verify exited $rc, expected 4 (incomplete)"
[ -f "$TMP/verify/report.json" ] || fail "verify wrote no report"
grep -q '"verify-report/1"' "$TMP/verify/report.json" || fail "verify report has no schema id"
grep -q '"incomplete"' "$TMP/verify/report.json" || fail "verify report is not incomplete"

# Values file smoke test (ADR-0205): invented skeleton and values in separate folders; the value is used (no
# KSTEP-N-015), the run is incomplete (no requirement) and the number is not in the report.
mkdir -p "$TMP/skel" "$TMP/values"
cat > "$TMP/skel/demo.kstep-skeleton.json" <<'JSON'
{"schema":"rule-skeleton/0","id":"demo-skel","edition":"1","title":"invented","coverage":"invented","validFrom":"2026-01-01","jurisdictions":["DE"],"sectors":["machinery"],"tables":[{"id":"t","keys":["size"],"columns":[{"id":"d","unit":"mm"}],"rows":[["a"]]}]}
JSON
cat > "$TMP/values/demo.kstep-values.json" <<'JSON'
{"schema":"rule-values/0","skeleton":{"id":"demo-skel","edition":"1"},"source":{"document":"invented"},"tables":[{"id":"t","keys":["size"],"columns":[{"id":"d","unit":"mm"}],"cells":[{"row":["a"],"column":"d","status":"verified","value":73.125,"origin":{"place":"p","by":"a","on":"2026-01-02","method":"typed"},"verification":{"by":"b","on":"2026-01-03","method":"double-entry"}}]}]}
JSON
cat > "$TMP/skel/v.kstep.kts" <<'KSTEP'
stepFile(fileName = "v.step") {
    standards("DE", "machinery") { use("demo-skel", "1", "demo.kstep-skeleton.json") }
    standard("demo-skel", "t", "size" to "a", column = "d", unit = "mm")
}
KSTEP
rc=0
OUT="$("$BIN" verify "$TMP/skel/v.kstep.kts" --standard-values "$TMP/values/demo.kstep-values.json" \
  --out "$TMP/skel/report.json" 2>&1)" || rc=$?
[ "$rc" -eq 4 ] || fail "kstep-cli verify with a values file exited $rc, expected 4 (incomplete): $OUT"
printf '%s' "$OUT" | grep -q 'KSTEP-N-015' && fail "the value of the values file was not used"
[ -f "$TMP/skel/report.json" ] || fail "verify with a values file wrote no report"
grep -q '73\.125' "$TMP/skel/report.json" && fail "the report contains a value of the values file"
printf '%s' "$OUT" | grep -q '73\.125' && fail "the output contains a value of the values file"

# Missing value smoke test (ADR-0206): without the values file the run is incomplete with a report that names it.
rc=0
OUT="$("$BIN" verify "$TMP/skel/v.kstep.kts" --out "$TMP/skel/missing.json" 2>&1)" || rc=$?
[ "$rc" -eq 4 ] || fail "kstep-cli verify without a values file exited $rc, expected 4 (incomplete): $OUT"
[ -f "$TMP/skel/missing.json" ] || fail "verify without a values file wrote no report"
grep -q 'kstep#missingStandardValue/1' "$TMP/skel/missing.json" || fail "the report names no missing value"
grep -q '73\.125' "$TMP/skel/missing.json" && fail "the report contains a value of the values file"
printf '%s' "$OUT" | grep -q '73\.125' && fail "the output contains a value of the values file"

# Capture smoke test (ADR-0207): new, export-template, a filled CSV (CRLF), import; the value is only 'entered', so
# verify does not deliver it and the number stays out of output and report.
rm "$TMP/values/demo.kstep-values.json"
"$BIN" standards new --skeleton "$TMP/skel/demo.kstep-skeleton.json" --out "$TMP/values/demo.kstep-values.json" \
  --document invented >/dev/null || fail "kstep-cli standards new failed"
"$BIN" standards export-template --skeleton "$TMP/skel/demo.kstep-skeleton.json" --table t --separator semicolon \
  --out "$TMP/values/demo.kstep-values.csv" >/dev/null || fail "kstep-cli standards export-template failed"
printf 'size;d [mm]\r\na;73.125\r\n' > "$TMP/values/demo.kstep-values.csv"
OUT="$("$BIN" standards import "$TMP/values/demo.kstep-values.csv" --skeleton "$TMP/skel/demo.kstep-skeleton.json" \
  --values "$TMP/values/demo.kstep-values.json" --table t --separator semicolon --decimal point --place p --by a 2>&1)" \
  || fail "kstep-cli standards import failed: $OUT"
printf '%s' "$OUT" | grep -q '1 captured' || fail "standards import captured nothing: $OUT"
printf '%s' "$OUT" | grep -q '73\.125' && fail "the output of the import contains a value"
rc=0
OUT="$("$BIN" verify "$TMP/skel/v.kstep.kts" --standard-values "$TMP/values/demo.kstep-values.json" \
  --out "$TMP/skel/entered.json" 2>&1)" || rc=$?
[ "$rc" -eq 4 ] || fail "kstep-cli verify with an imported value exited $rc, expected 4 (incomplete): $OUT"
printf '%s' "$OUT" | grep -q 'KSTEP-N-015' || fail "an entered value was delivered"
grep -q 'kstep#missingStandardValue/1' "$TMP/skel/entered.json" || fail "the report names no missing value"
grep -q '73\.125' "$TMP/skel/entered.json" && fail "the report contains a value of the values file"
printf '%s' "$OUT" | grep -q '73\.125' && fail "the output contains a value of the values file"

# Check smoke test (ADR-0208): the imported value is not on the declared grid (exit 3); a skeleton without checks is
# incomplete (exit 4). Neither run changes the values file or shows a value.
cat > "$TMP/skel/check.kstep-skeleton.json" <<'JSON'
{"schema":"rule-skeleton/0","id":"demo-skel","edition":"1","title":"invented","coverage":"invented","validFrom":"2026-01-01","jurisdictions":["DE"],"sectors":["machinery"],"tables":[{"id":"t","keys":["size"],"columns":[{"id":"d","unit":"mm"}],"rows":[["a"]],"checks":[{"kind":"grid","columns":["d"],"grid":"tenth"}]}]}
JSON
cp "$TMP/values/demo.kstep-values.json" "$TMP/values/before-check.json"
rc=0
OUT="$("$BIN" standards check --skeleton "$TMP/skel/check.kstep-skeleton.json" \
  --values "$TMP/values/demo.kstep-values.json" 2>&1)" || rc=$?
[ "$rc" -eq 3 ] || fail "kstep-cli standards check exited $rc, expected 3 (finding): $OUT"
printf '%s' "$OUT" | grep -q 'KSTEP-N-021' || fail "standards check names no finding: $OUT"
printf '%s' "$OUT" | grep -q '73\.125' && fail "the output of the check contains a value"
rc=0
OUT="$("$BIN" standards check --skeleton "$TMP/skel/demo.kstep-skeleton.json" \
  --values "$TMP/values/demo.kstep-values.json" 2>&1)" || rc=$?
[ "$rc" -eq 4 ] || fail "kstep-cli standards check without checks exited $rc, expected 4 (incomplete): $OUT"
printf '%s' "$OUT" | grep -q 'not performed' || fail "standards check does not say what it did not perform: $OUT"
printf '%s' "$OUT" | grep -q '73\.125' && fail "the output of the check contains a value"
cmp -s "$TMP/values/demo.kstep-values.json" "$TMP/values/before-check.json" || fail "standards check changed the values file"

# Second entry smoke test (ADR-0209): another number is a difference (exit 3) and leaves the values file alone; the same
# number from another person makes the imported cell 'verified', and verify then delivers it without showing it.
printf 'size;d [mm]\r\na;73.152\r\n' > "$TMP/values/second-wrong.kstep-values.csv"
printf 'size;d [mm]\r\na;73.125\r\n' > "$TMP/values/second.kstep-values.csv"
cp "$TMP/values/demo.kstep-values.json" "$TMP/values/before-second.json"
second_entry() {
  "$BIN" standards verify-entry "$1" --skeleton "$TMP/skel/demo.kstep-skeleton.json" \
    --values "$TMP/values/demo.kstep-values.json" --table t --separator semicolon --decimal point --by b 2>&1
}
rc=0
OUT="$(second_entry "$TMP/values/second-wrong.kstep-values.csv")" || rc=$?
[ "$rc" -eq 3 ] || fail "kstep-cli standards verify-entry with another number exited $rc, expected 3 (difference): $OUT"
printf '%s' "$OUT" | grep -q 'KSTEP-N-022' || fail "standards verify-entry names no difference: $OUT"
cmp -s "$TMP/values/demo.kstep-values.json" "$TMP/values/before-second.json" \
  || fail "standards verify-entry changed the values file despite the difference"
printf '%s' "$OUT" | grep -qE '73\.125|73\.152' && fail "the output of the second entry contains a value"
rc=0
OUT="$(second_entry "$TMP/values/second.kstep-values.csv")" || rc=$?
[ "$rc" -eq 0 ] || fail "kstep-cli standards verify-entry exited $rc, expected 0: $OUT"
printf '%s' "$OUT" | grep -q '1 verified' || fail "standards verify-entry verified nothing: $OUT"
printf '%s' "$OUT" | grep -q '73\.125' && fail "the output of the second entry contains a value"
rc=0
OUT="$("$BIN" verify "$TMP/skel/v.kstep.kts" --standard-values "$TMP/values/demo.kstep-values.json" \
  --out "$TMP/skel/second.json" 2>&1)" || rc=$?
[ "$rc" -eq 4 ] || fail "kstep-cli verify after the second entry exited $rc, expected 4 (incomplete): $OUT"
printf '%s' "$OUT" | grep -q 'KSTEP-N-015' && fail "a value entered twice was not delivered"
grep -q 'kstep#missingStandardValue/1' "$TMP/skel/second.json" && fail "a value entered twice is reported as missing"
grep -q 'verified by double-entry' "$TMP/skel/second.json" || fail "the report does not name the double entry"
grep -q '73\.125' "$TMP/skel/second.json" && fail "the report contains a value of the values file"
printf '%s' "$OUT" | grep -q '73\.125' && fail "the output contains a value of the values file"

echo "OK: $ZIP verified (layout, no natives, --help, export, export targets, import, convert incl. json, folder and recursive, verify, values file, missing value, value capture, value check and second entry smoke tests)"
