#!/usr/bin/env bash
# Print the repository_dispatch client_payload for the APT repository (ADR-0102) as JSON on stdout.
# Usage: apt-payload.sh <assets-dir> <version> <owner/repo>
# <assets-dir> must hold kstep_<version>_amd64.deb and its .sha256. The checksum is recomputed here, never
# trusted from the .sha256 file alone. All values reach jq through --arg.
set -euo pipefail

fail() { echo "::error::apt-payload: $*" >&2; exit 1; }
if [ "$#" -ne 3 ]; then
  echo "::error::usage: apt-payload.sh <assets-dir> <version> <owner/repo>" >&2
  exit 2
fi
DIR="$1"
VERSION="$2"
REPO="$3"

VRE='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
[[ "$VERSION" =~ $VRE ]] || { echo "::error::apt-payload: invalid version" >&2; exit 2; }
RRE='^[A-Za-z0-9-]+/[A-Za-z0-9._-]+$'
[[ "$REPO" =~ $RRE ]] || { echo "::error::apt-payload: invalid repository" >&2; exit 2; }
[ -d "$DIR" ] || { echo "::error::apt-payload: $DIR is not a directory" >&2; exit 2; }
command -v jq >/dev/null 2>&1 || { echo "::error::apt-payload: jq not available" >&2; exit 2; }

if command -v sha256sum >/dev/null 2>&1; then SUM=(sha256sum); elif command -v shasum >/dev/null 2>&1; then SUM=(shasum -a 256); else
  echo "::error::neither sha256sum nor shasum found" >&2; exit 2
fi

name="kstep_${VERSION}_amd64.deb"
[ -f "$DIR/$name" ] || fail "missing $name"
[ -f "$DIR/$name.sha256" ] || fail "missing $name.sha256"
line="$(cat "$DIR/$name.sha256")"
[[ "$line" =~ ^([0-9a-f]{64})\ \ (.+)$ ]] || fail "$name.sha256 is not '<64 hex>  <file name>'"
[ "${BASH_REMATCH[2]}" = "$name" ] || fail "$name.sha256 names another file"
declared="${BASH_REMATCH[1]}"
actual="$("${SUM[@]}" "$DIR/$name" | cut -d' ' -f1)"
[ "$declared" = "$actual" ] || fail "$name does not match its .sha256 (declared $declared, actual $actual)"
url="https://github.com/$REPO/releases/download/v$VERSION/$name"

jq -n --arg v "$VERSION" --arg n "$name" --arg u "$url" --arg s "$actual" \
  '{version:$v, tag:("v"+$v), deb:{name:$n,url:$u,sha256:$s}}'
