#!/usr/bin/env bash
# Verifies pockets on curved faces (ADR-0135, Welle L4b). Writes only below build/interop/l4b-curved-pocket/.
#   --spike     build and run the OCCT spike (scripts/interop/spike_curved_pocket.cpp), one process per case
#   --baseline  every export-*.kstep.kts of BASE_REF (default cde31ea) must export byte-identically on this tree
# Prerequisites: OpenCascade (Homebrew); --baseline additionally needs git and ./gradlew :kstep-cli:installDist.
set -euo pipefail
export PYTHONDONTWRITEBYTECODE=1
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$ROOT/build/interop/l4b-curved-pocket"; mkdir -p "$OUT"
case "${1:-}" in
  --spike)
    P="${OCCT_PREFIX:-$(brew --prefix opencascade)}"
    c++ -std=c++17 -I"$P/include/opencascade" -L"$P/lib" -Wl,-rpath,"$P/lib" "$ROOT/scripts/interop/spike_curved_pocket.cpp" \
      -o "$OUT/spike_curved_pocket" \
      -lTKernel -lTKMath -lTKBRep -lTKTopAlgo -lTKPrim -lTKBO -lTKBool -lTKGeomBase -lTKG3d -lTKGeomAlgo \
      -lTKShHealing -lTKOffset
    : > "$OUT/spike.txt"
    "$OUT/spike_curved_pocket" --case list | while read -r id; do
      "$OUT/spike_curved_pocket" --case "$id" | tee -a "$OUT/spike.txt"
    done
    ;;
  --baseline)
    BASE_REF="${BASE_REF:-cde31ea}" exec "$ROOT/scripts/interop/verify-face-ops-naming.sh" --baseline
    ;;
  *)
    echo "usage: $0 --spike | --baseline"; exit 2;;
esac
