#!/usr/bin/env bash
# Verifies the remaining recess refusals (ADR-0150, Welle M10). Writes only below build/interop/m10-recess-topology/.
#   --spike     build and run the OCCT spike (scripts/interop/spike_recess_topology.cpp), one process per case
#   --baseline  every export-*.kstep.kts of BASE_REF (default 313cb24) must export byte-identically on this tree
# Prerequisites: OpenCascade (Homebrew); --baseline additionally needs git and ./gradlew :kstep-cli:installDist.
set -euo pipefail
export PYTHONDONTWRITEBYTECODE=1
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$ROOT/build/interop/m10-recess-topology"; mkdir -p "$OUT"
case "${1:-}" in
  --spike)
    P="${OCCT_PREFIX:-$(brew --prefix opencascade)}"
    c++ -std=c++17 -I"$P/include/opencascade" -L"$P/lib" -Wl,-rpath,"$P/lib" "$ROOT/scripts/interop/spike_recess_topology.cpp" \
      -o "$OUT/spike_recess_topology" \
      -lTKernel -lTKMath -lTKBRep -lTKTopAlgo -lTKPrim -lTKBO -lTKBool -lTKGeomBase -lTKG3d -lTKGeomAlgo \
      -lTKShHealing -lTKOffset -lTKFillet
    : > "$OUT/spike.txt"
    "$OUT/spike_recess_topology" --case list | while read -r id; do
      { "$OUT/spike_recess_topology" --case "$id" || echo "$id: CRASH (exit $?)"; } | tee -a "$OUT/spike.txt"
    done
    ;;
  --baseline)
    BASE_REF="${BASE_REF:-313cb24}" exec "$ROOT/scripts/interop/verify-face-ops-naming.sh" --baseline
    ;;
  *)
    echo "usage: $0 --spike | --baseline"; exit 2;;
esac
