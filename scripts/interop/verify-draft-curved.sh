#!/usr/bin/env bash
# Verifies draft of conical faces and face history through draft (ADR-0138, Welle L7). Writes only below build/interop/l7-draft-curved/.
#   --spike     build and run the OCCT spike (scripts/interop/spike_draft_curved.cpp), one process per case
#   --baseline  every export-*.kstep.kts of BASE_REF (default 9cfe870) must export byte-identically on this tree
# Prerequisites: OpenCascade (Homebrew); --baseline additionally needs git and ./gradlew :kstep-cli:installDist.
set -euo pipefail
export PYTHONDONTWRITEBYTECODE=1
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$ROOT/build/interop/l7-draft-curved"; mkdir -p "$OUT"
case "${1:-}" in
  --spike)
    P="${OCCT_PREFIX:-$(brew --prefix opencascade)}"
    c++ -std=c++17 -I"$P/include/opencascade" -L"$P/lib" -Wl,-rpath,"$P/lib" "$ROOT/scripts/interop/spike_draft_curved.cpp" \
      -o "$OUT/spike_draft_curved" \
      -lTKernel -lTKMath -lTKBRep -lTKTopAlgo -lTKPrim -lTKBO -lTKBool -lTKGeomBase -lTKG3d -lTKGeomAlgo \
      -lTKShHealing -lTKOffset
    : > "$OUT/spike.txt"
    "$OUT/spike_draft_curved" --case list | while read -r id; do
      { "$OUT/spike_draft_curved" --case "$id" || echo "$id: CRASH (exit $?)"; } | tee -a "$OUT/spike.txt"
    done
    ;;
  --baseline)
    BASE_REF="${BASE_REF:-9cfe870}" exec "$ROOT/scripts/interop/verify-face-ops-naming.sh" --baseline
    ;;
  *)
    echo "usage: $0 --spike | --baseline"; exit 2;;
esac
