#!/usr/bin/env bash
# Report whether a container image tag already exists in the registry and which source revision it was built from.
# Usage: docker-image-state.sh <image:tag> <revision>
# Prints `state=absent`, `state=same` (tag exists, every platform carries label org.opencontainers.image.revision=<revision>)
# or `state=different` (tag exists with another revision) on stdout. Exit 0 for those three, 1 for anything else: an
# authentication or network error is NOT "absent" (same rule as `gh release view` in release.yml). The docker client is
# replaceable for tests: DOCKER=/path/to/stub.
set -euo pipefail

DOCKER="${DOCKER:-docker}"
[ "$#" -eq 2 ] || { echo "::error::usage: docker-image-state.sh <image:tag> <revision>" >&2; exit 2; }
REF="$1"; REV="$2"
[[ "$REV" =~ ^[0-9a-f]{40}$ ]] || { echo "::error::docker-image-state: revision must be a 40-digit commit id" >&2; exit 2; }

ERR="$(mktemp)"
trap 'rm -f "$ERR"' EXIT
rc=0
OUT="$("$DOCKER" buildx imagetools inspect "$REF" --format '{{json .}}' 2>"$ERR")" || rc=$?
if [ "$rc" -ne 0 ]; then
  if grep -qiE 'not found|manifest unknown|name unknown' "$ERR"; then
    echo "state=absent"
    exit 0
  fi
  head -c 400 "$ERR" >&2
  echo "::error::docker-image-state: cannot tell whether $REF exists (registry or auth error)" >&2
  exit 1
fi
REVS="$(printf '%s' "$OUT" | jq -c '[.image | .. | objects | select(has("Labels")) | .Labels["org.opencontainers.image.revision"]] | unique')" \
  || { echo "::error::docker-image-state: unreadable inspect output" >&2; exit 1; }
if [ "$REVS" = "[\"$REV\"]" ]; then
  echo "state=same"
else
  echo "state=different"
  echo "existing revisions: $REVS" >&2
fi
