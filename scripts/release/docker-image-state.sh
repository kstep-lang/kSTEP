#!/usr/bin/env bash
# Report whether a container image tag already exists in the registry and which source revision and variant it holds.
# Usage: docker-image-state.sh <image:tag> <revision> <jvm|occt>
# Prints `state=absent`, `state=same` (tag exists, every platform carries label org.opencontainers.image.revision=<revision>
# AND dev.kstep.image.variant=<variant>) or `state=different` (anything else, a missing label included) on stdout. Exit 0
# for those three, 1 for anything else: an authentication or network error is NOT "absent" (same rule as `gh release view`
# in release.yml). Works for an index (one config per platform) and for a single manifest. The docker client is
# replaceable for tests: DOCKER=/path/to/stub.
set -euo pipefail

DOCKER="${DOCKER:-docker}"
[ "$#" -eq 3 ] || { echo "::error::usage: docker-image-state.sh <image:tag> <revision> <jvm|occt>" >&2; exit 2; }
REF="$1"; REV="$2"; VARIANT="$3"
[[ "$REV" =~ ^[0-9a-f]{40}$ ]] || { echo "::error::docker-image-state: revision must be a 40-digit commit id" >&2; exit 2; }
case "$VARIANT" in jvm|occt) ;; *) echo "::error::docker-image-state: variant must be jvm or occt" >&2; exit 2 ;; esac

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
# One [revision, variant] pair per config that has labels; a config without the label yields null.
PAIRS="$(printf '%s' "$OUT" | jq -c '[.image | .. | objects | select(has("Labels")) | [.Labels["org.opencontainers.image.revision"], .Labels["dev.kstep.image.variant"]]] | unique')" \
  || { echo "::error::docker-image-state: unreadable inspect output" >&2; exit 1; }
if [ "$PAIRS" = "[[\"$REV\",\"$VARIANT\"]]" ]; then
  echo "state=same"
else
  echo "state=different"
  echo "existing [revision,variant] pairs: $PAIRS" >&2
fi
