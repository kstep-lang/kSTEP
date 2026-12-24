#!/usr/bin/env bash
# Release gate (ADR-0184): refuse to release a commit whose ci.yml run on master is not green.
#
# Usage:
#   check-ci-green.sh              fetch the ci.yml push runs for $COMMIT on master via `gh api`, evaluate
#   check-ci-green.sh --evaluate   evaluate a JSON array of workflow runs read from stdin (used by the self-test)
#
# Environment (fetch mode): GH_TOKEN, REPO (owner/name), COMMIT (40 hex), DRY_RUN (true|false, default false).
#
# Verdict rules, evaluated on the runs of the exact commit:
#   - no run at all                          -> not green (CI never ran, or its run expired)
#   - any run not yet completed              -> not green (CI still running: tag again after it is green)
#   - the newest run is not `success`        -> not green (failure, cancelled, ...; cancel-in-progress in
#                                               ci.yml can cancel the run of a commit that a later push superseded:
#                                               re-run it with `gh run rerun`)
# An API failure is never a pass (fail closed). With DRY_RUN=true a "not green" verdict is only a warning,
# because a dry run publishes nothing; an API failure still fails.
set -euo pipefail

evaluate() {
  # stdin: JSON array of workflow runs. Prints a one-line reason; exit 0 = green, 1 = not green.
  local runs count open newest status conclusion
  runs="$(cat)"
  count="$(jq 'length' <<<"$runs")"
  if [ "$count" -eq 0 ]; then
    echo "no ci.yml run found for this commit on master (CI never ran for it, or the run is older than the retention period)"
    return 1
  fi
  open="$(jq '[.[] | select(.status != "completed")] | length' <<<"$runs")"
  if [ "$open" -gt 0 ]; then
    echo "$open ci.yml run(s) for this commit are still queued or in progress; release only after CI is green"
    return 1
  fi
  newest="$(jq 'sort_by(.created_at) | last' <<<"$runs")"
  status="$(jq -r '.status' <<<"$newest")"
  conclusion="$(jq -r '.conclusion // "none"' <<<"$newest")"
  if [ "$status" = "completed" ] && [ "$conclusion" = "success" ]; then
    echo "the newest ci.yml run for this commit succeeded"
    return 0
  fi
  echo "the newest ci.yml run for this commit concluded '$conclusion' (not success); fix CI or re-run it with gh run rerun"
  return 1
}

if [ "${1:-}" = "--evaluate" ]; then
  reason=0
  msg="$(evaluate)" || reason=$?
  echo "$msg"
  exit "$reason"
fi

: "${GH_TOKEN:?GH_TOKEN is required}"
REPO="${REPO:?REPO is required}"
COMMIT="${COMMIT:?COMMIT is required}"
DRY_RUN="${DRY_RUN:-false}"
if ! [[ "$REPO" =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ ]]; then
  echo "::error::Invalid repository name." >&2
  exit 2
fi
if ! [[ "$COMMIT" =~ ^[0-9a-f]{40}$ ]]; then
  echo "::error::Invalid commit id (expected 40 hex characters)." >&2
  exit 2
fi

if ! runs="$(gh api "repos/$REPO/actions/workflows/ci.yml/runs?head_sha=$COMMIT&branch=master&event=push&per_page=20" --jq '.workflow_runs')"; then
  echo "::error::Could not query the ci.yml runs for $COMMIT (API failure); refusing to release without proof that CI is green." >&2
  exit 1
fi

verdict=0
msg="$(evaluate <<<"$runs")" || verdict=$?
if [ "$verdict" -eq 0 ]; then
  echo "CI gate passed: $msg"
  exit 0
fi
if [ "$DRY_RUN" = "true" ]; then
  echo "::warning::CI gate (dry run, not enforced): $msg"
  exit 0
fi
echo "::error::CI gate failed: $msg" >&2
exit 1
