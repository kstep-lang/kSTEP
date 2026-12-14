#!/usr/bin/env bash
# Copy the two native bridges and every non-system library they need into kSTEP.app/Contents/Frameworks, make all
# references @loader_path relative, add the licence material and re-seal the app ad hoc (ADR-0154). No network access.
# Usage: bundle-desktop-natives.sh <kSTEP.app> <occt-bridge> <planegcs-bridge> <licence-manifest> <licence-dir>
#                                  <source-offer-template> <version>
# KSTEP_BREW_PREFIX (default /opt/homebrew) is only used to recognise the formula of a library path.
# Exit: 0 ok, 1 violation, 2 usage error. Prints KEY=VALUE lines (minos_floor=, bundled=).
set -euo pipefail

fail() { echo "::error::bundle-desktop-natives: $*" >&2; exit 1; }
usage() { echo "::error::bundle-desktop-natives: $*" >&2; exit 2; }

[ "$#" -eq 7 ] || usage "usage: bundle-desktop-natives.sh <kSTEP.app> <occt-bridge> <planegcs-bridge> <manifest> <licence-dir> <source-offer> <version>"
APP="$1"; OCCT_BRIDGE="$2"; PGCS_BRIDGE="$3"; MANIFEST="$4"; LICDIR="$5"; OFFER="$6"; VERSION="$7"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=licence-policy.sh
. "$HERE/licence-policy.sh"

[ -d "$APP" ] && [ -f "$APP/Contents/Info.plist" ] || usage "not an app bundle: $APP"
for f in "$OCCT_BRIDGE" "$PGCS_BRIDGE" "$MANIFEST" "$OFFER"; do [ -f "$f" ] || usage "file not found: $f"; done
[ -d "$LICDIR" ] || usage "licence directory not found: $LICDIR"
case "$VERSION" in *[!0-9.]* | "") usage "invalid version" ;; esac
[ "$(uname -s)" = "Darwin" ] && [ "$(uname -m)" = "arm64" ] || usage "macOS on Apple Silicon only"

APP="$(cd "$APP" && pwd -P)"
FW="$APP/Contents/Frameworks"
[ ! -e "$FW" ] && [ ! -L "$FW" ] || fail "Contents/Frameworks already exists; run on a freshly built app image"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

realpath_of() { python3 -I -c 'import os,sys; print(os.path.realpath(sys.argv[1]))' "$1"; }
PREFIX="$(realpath_of "${KSTEP_BREW_PREFIX:-/opt/homebrew}")"

# "<load command>\t<path>" for every dylib and rpath load command.
load_commands() {
  otool -l "$1" | awk '
    $1 == "cmd" { c = $2 }
    ($1 == "name" || $1 == "path") && c ~ /(DYLIB|RPATH)$/ {
      line = $0; sub(/^[ \t]*(name|path) /, "", line); sub(/ \(offset [0-9]+\)$/, "", line); print c "\t" line
    }'
}
deps_of() { load_commands "$1" | awk -F'\t' '$1 != "LC_ID_DYLIB" && $1 != "LC_RPATH" { print $2 }' | sort -u; }
rpaths_of() { load_commands "$1" | awk -F'\t' '$1 == "LC_RPATH" { print $2 }' | sort -u; }

# resolve <referencing real file> <install name>: the file it names, using only that file's own LC_RPATHs.
resolve() {
  local from="$1" name="$2" dir rp cand
  dir="$(dirname "$from")"
  case "$name" in
    @rpath/*)
      while IFS= read -r rp; do
        case "$rp" in
          @loader_path*) rp="$dir${rp#@loader_path}" ;;
          /*) ;;
          *) continue ;;
        esac
        cand="$rp/${name#@rpath/}"
        if [ -f "$cand" ]; then realpath_of "$cand"; return 0; fi
      done < <(rpaths_of "$from") ;;
    @loader_path/*)
      cand="$dir/${name#@loader_path/}"
      if [ -f "$cand" ]; then realpath_of "$cand"; return 0; fi ;;
    /*)
      if [ -f "$name" ]; then realpath_of "$name"; return 0; fi ;;
  esac
  return 1
}

# --- 1. closure: "<name in Frameworks>\t<real source>\t<formula>\t<keg dir or ->" ----------------------------------------------
ITEMS="$TMP/items"
printf '%s\t%s\t%s\t%s\n' "$(basename "$OCCT_BRIDGE")" "$(realpath_of "$OCCT_BRIDGE")" kstep-occt-bridge - > "$ITEMS"
printf '%s\t%s\t%s\t%s\n' "$(basename "$PGCS_BRIDGE")" "$(realpath_of "$PGCS_BRIDGE")" kstep-planegcs-bridge - >> "$ITEMS"
i=1
while :; do
  line="$(sed -n "${i}p" "$ITEMS")"
  [ -n "$line" ] || break
  i=$((i + 1))
  IFS=$'\t' read -r name src _ _ <<<"$line"
  own="$(load_commands "$src" | awk -F'\t' '$1 == "LC_ID_DYLIB" { print $2; exit }')"
  deps_of "$src" > "$TMP/deps"
  while IFS= read -r dep; do
    case "$dep" in "" | /usr/lib/* | /System/*) continue ;; esac
    [ "$dep" != "$own" ] || continue
    real="$(resolve "$src" "$dep")" || fail "cannot resolve $dep referenced by $name"
    target="$(basename "$dep")"
    known="$(awk -F'\t' -v n="$target" '$1 == n { print $2; exit }' "$ITEMS")"
    if [ -n "$known" ]; then
      [ "$known" = "$real" ] || fail "name collision: $target is both $known and $real"
      continue
    fi
    case "$real" in
      "$PREFIX"/Cellar/*/*/*)
        rest="${real#"$PREFIX"/Cellar/}"; formula="${rest%%/*}"; rest="${rest#*/}"; keg="$PREFIX/Cellar/$formula/${rest%%/*}" ;;
      *) fail "$dep ($real) is not from a Homebrew keg below $PREFIX/Cellar; unknown origin and licence" ;;
    esac
    printf '%s\t%s\t%s\t%s\n' "$target" "$real" "$formula" "$keg" >> "$ITEMS"
  done < "$TMP/deps"
done
COUNT="$(wc -l < "$ITEMS" | tr -d ' ')"
{ [ "$COUNT" -ge 29 ] && [ "$COUNT" -le 37 ]; } || echo "::warning::bundle-desktop-natives: $COUNT libraries (expected about 33)" >&2

# --- 2. licence gate (nothing has been changed yet) ----------------------------------------------------------------------------
manifest_row() { awk -F'\t' -v f="$1" '$1 == f { print; exit }' "$MANIFEST"; }
awk -F'\t' '!seen[$3]++ { print $3 "\t" $4 }' "$ITEMS" > "$TMP/formulae"
BAD=0
while IFS=$'\t' read -r formula keg; do
  row="$(manifest_row "$formula")"
  if [ -z "$row" ]; then echo "::error::bundle-desktop-natives: no licence manifest entry for '$formula'" >&2; BAD=1; continue; fi
  IFS=$'\t' read -r _ _ spdx files _ <<<"$row"
  if licence_denied "$spdx"; then echo "::error::bundle-desktop-natives: '$formula' has a licence that must not be bundled: $spdx" >&2; BAD=1; continue; fi
  IFS=';' read -r -a list <<<"$files"
  for f in "${list[@]}"; do
    [[ "$f" =~ ^[A-Za-z0-9._-]+\.txt$ ]] && [ -f "$LICDIR/$f" ] || { echo "::error::bundle-desktop-natives: licence file '$f' of '$formula' is missing" >&2; BAD=1; }
  done
  [ "$keg" != "-" ] || continue
  up="$(python3 -I - "$keg/sbom.spdx.json" "$formula" <<'PY'
import json, sys
try:
    with open(sys.argv[1]) as f:
        doc = json.load(f)
    for p in doc["packages"]:
        if p.get("name") == sys.argv[2] and p.get("SPDXID", "").startswith("SPDXRef-Archive-"):
            value = p.get("licenseConcluded") or ""
            if value in ("", "NOASSERTION"):
                value = p.get("licenseDeclared") or ""
            print(value)
            break
except (OSError, ValueError, KeyError):
    pass
PY
)"
  # the manifest may add the exception that Homebrew does not record ("... WITH OCCT-exception-1.0")
  if [ -z "$up" ] || [ "$up" = "NOASSERTION" ]; then
    echo "::error::bundle-desktop-natives: cannot read the licence of '$formula' from $keg/sbom.spdx.json" >&2; BAD=1
  elif [ "$up" != "${spdx%% WITH *}" ]; then
    echo "::error::bundle-desktop-natives: licence changed upstream, review: '$formula' is '$up', manifest says '$spdx'" >&2; BAD=1
  fi
  if [ "$formula" = opencascade ]; then var=OCCT; else var="$(printf '%s' "$formula" | tr '[:lower:]' '[:upper:]')"; fi
  grep -qF "@${var}_VERSION@" "$OFFER" || { echo "::error::bundle-desktop-natives: the source offer template has no entry for '$formula'" >&2; BAD=1; }
done < "$TMP/formulae"
[ "$BAD" -eq 0 ] || exit 1

# --- 3./4. copy and rewrite ----------------------------------------------------------------------------------------------------
mkdir -p "$FW"
chmod 0755 "$FW"
CP=(cp)
: > "$TMP/probe"
if cp -X "$TMP/probe" "$TMP/probe2" 2>/dev/null; then CP=(cp -X); fi # macOS: no extended attributes
while IFS=$'\t' read -r name src _ _; do
  dst="$FW/$name"
  "${CP[@]}" "$src" "$dst"
  chmod 0644 "$dst"
  archs="$(lipo -archs "$dst")"
  if [ "$archs" != "arm64" ]; then
    case " $archs " in *" arm64 "*) ;; *) fail "$name has no arm64 slice: $archs" ;; esac
    echo "note: thinning $name ($archs) to arm64"
    lipo -thin arm64 "$dst" -output "$dst.thin"
    mv "$dst.thin" "$dst"
    chmod 0644 "$dst"
  fi
  args=(-id "@loader_path/$name")
  own="$(load_commands "$src" | awk -F'\t' '$1 == "LC_ID_DYLIB" { print $2; exit }')"
  while IFS= read -r dep; do
    case "$dep" in "" | /usr/lib/* | /System/*) continue ;; esac
    [ "$dep" != "$own" ] || continue
    args+=(-change "$dep" "@loader_path/$(basename "$dep")")
  done < <(deps_of "$src")
  while IFS= read -r rp; do
    [ -n "$rp" ] || continue
    args+=(-delete_rpath "$rp")
  done < <(rpaths_of "$src")
  install_name_tool "${args[@]}" "$dst" 2>"$TMP/int.err" || { cat "$TMP/int.err" >&2; fail "install_name_tool failed on $name"; }
done < "$ITEMS"

# --- 6. licence material --------------------------------------------------------------------------------------------------------
RES="$APP/Contents/Resources/licenses"
mkdir -p "$RES"
{
  echo "# library, component, SPDX expression, licence files (;), tab-separated (ADR-0154)"
  while IFS=$'\t' read -r name _ formula _; do
    IFS=$'\t' read -r _ component spdx files _ <<<"$(manifest_row "$formula")"
    printf '%s\t%s\t%s\t%s\n' "$name" "$component" "$spdx" "$files"
  done < "$ITEMS"
} > "$RES/native-licenses.tsv"
{
  echo "Third-party software in the native libraries of kSTEP $VERSION (kSTEP.app/Contents/Frameworks)"
  while IFS=$'\t' read -r formula _; do
    IFS=$'\t' read -r _ component spdx files note <<<"$(manifest_row "$formula")"
    printf '\n%s\n  Licence: %s\n  Texts: %s\n' "$component" "$spdx" "$files"
    [ "$note" = "-" ] || printf '  Note: %s\n' "$note"
    printf '  Libraries:'
    awk -F'\t' -v f="$formula" '$3 == f { printf " %s", $1 } END { print "" }' "$ITEMS"
    IFS=';' read -r -a list <<<"$files"
    for f in "${list[@]}"; do "${CP[@]}" "$LICDIR/$f" "$RES/$f"; chmod 0644 "$RES/$f"; done >&2
  done < "$TMP/formulae"
} > "$RES/THIRD-PARTY-NOTICES.txt"

python3 -I - "$OFFER" "$RES/SOURCE-OFFER.txt" "$VERSION" "$PREFIX" "$TMP/formulae" <<'PY' || fail "cannot fill the source offer from the Homebrew keg metadata"
import json, os, re, sys
template, out, version, prefix, formulae = sys.argv[1:6]
kegs = dict(line.rstrip("\n").split("\t") for line in open(formulae))
values = {"VERSION": version}
for formula, key in (("opencascade", "OCCT"), ("tbb", "TBB"), ("freetype", "FREETYPE"), ("libpng", "LIBPNG"),
                     ("brotli", "BROTLI"), ("eigen", "EIGEN"), ("boost", "BOOST")):
    keg = kegs.get(formula) or os.path.realpath(os.path.join(prefix, "opt", formula))
    with open(os.path.join(keg, "sbom.spdx.json")) as f:
        packages = json.load(f)["packages"]
    source = next(p for p in packages if p.get("name") == formula and p.get("SPDXID", "").startswith("SPDXRef-Archive-"))
    values[key + "_VERSION"] = source["versionInfo"]
    values[key + "_URL"] = source["downloadLocation"]
    values[key + "_SHA256"] = next(c["checksumValue"] for c in source["checksums"] if c["algorithm"] == "SHA256")
    if formula == "opencascade":
        values["OCCT_REVISION"] = os.path.basename(keg)
        with open(os.path.join(keg, "INSTALL_RECEIPT.json")) as f:
            values["OCCT_TAP_HEAD"] = json.load(f).get("source", {}).get("tap_git_head") or "not recorded"
text = open(template).read()
text = re.sub(r"@([A-Z0-9_]+)@", lambda m: str(values[m.group(1)]), text)
with open(out, "w") as f:
    f.write(text)
PY
chmod 0644 "$RES/native-licenses.tsv" "$RES/THIRD-PARTY-NOTICES.txt" "$RES/SOURCE-OFFER.txt"

# --- 7. minimum macOS version ---------------------------------------------------------------------------------------------------
minos_of() {
  otool -l "$1" | awk '/LC_BUILD_VERSION/ { f = 1 } f && $1 == "minos" { print $2; exit }
    /LC_VERSION_MIN_MACOSX/ { g = 1 } g && $1 == "version" { print $2; exit }'
}
max_version() { sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1; }
PLISTBUDDY="$(command -v PlistBuddy || echo /usr/libexec/PlistBuddy)"
PLIST="$APP/Contents/Info.plist"
OLD="$("$PLISTBUDDY" -c 'Print :LSMinimumSystemVersion' "$PLIST" 2>/dev/null || true)"
FLOOR="$( { while IFS=$'\t' read -r name _; do minos_of "$FW/$name"; done < "$ITEMS"; printf '%s\n' "$OLD"; } | grep -E '^[0-9]+(\.[0-9]+)*$' | max_version)"
[ -n "$FLOOR" ] || fail "cannot determine the minimum macOS version of the bundled libraries"
if [ -n "$OLD" ]; then
  "$PLISTBUDDY" -c "Set :LSMinimumSystemVersion $FLOOR" "$PLIST"
else
  "$PLISTBUDDY" -c "Add :LSMinimumSystemVersion string $FLOOR" "$PLIST"
fi

# --- 8. re-seal ad hoc (a Developer ID build signs everything again afterwards, sign-desktop-app.sh) ----------------------------
while IFS=$'\t' read -r name _; do
  codesign --force --sign - --timestamp=none "$FW/$name" 2>"$TMP/cs.err" || { cat "$TMP/cs.err" >&2; fail "codesign failed on $name"; }
done < "$ITEMS"
codesign --force --sign - --timestamp=none --preserve-metadata=identifier,entitlements,flags "$APP" 2>"$TMP/cs.err" \
  || { cat "$TMP/cs.err" >&2; fail "codesign failed on the app"; }
codesign --verify --deep --strict "$APP" 2>"$TMP/cs.err" || { head -10 "$TMP/cs.err" >&2; fail "codesign --verify --deep --strict failed"; }

echo "minos_floor=$FLOOR"
echo "bundled=$COUNT"
echo "bundle-desktop-natives: OK"
