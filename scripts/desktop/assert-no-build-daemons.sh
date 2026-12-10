#!/usr/bin/env bash
# ADR-0142 D1: no Gradle/Kotlin daemon with a known name may be alive when the signing
# keychain and the notary key are created. Not a defence against malicious build code (a detached process under another command line
# is not detected, see the ADR-0142 D1 residual risk). Fails (exit 1) and lists the processes if any is found.
set -euo pipefail

PATTERN='GradleDaemon|GradleWrapperMain|GradleWorkerMain|KotlinCompileDaemon|org\.gradle\.launcher|kotlin-compiler-embeddable'
found="$(pgrep -fl -- "$PATTERN" || true)"
if [ -n "$found" ]; then
  echo "::error::A build process is still running; refusing to create the signing keychain and the notary key." >&2
  echo "$found" >&2
  exit 1
fi
echo "No Gradle or Kotlin build process is running."
