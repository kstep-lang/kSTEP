#!/usr/bin/env bash
# Verifies persistent naming of sweep and loft edges (ADR-0129, Welle K3). Writes only below build/interop/k3-naming/.
#   --spike   build and run the OCCT spike (scripts/interop/spike_sweep_loft_naming.cpp)
#   (default) not yet automated beyond the unit/OCCT tests: run ./gradlew clean check -Pkstep.occt.require=true.
# Prerequisites: OpenCascade (Homebrew).
set -euo pipefail
export PYTHONDONTWRITEBYTECODE=1
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$ROOT/build/interop/k3-naming"; mkdir -p "$OUT"
P="${OCCT_PREFIX:-$(brew --prefix opencascade)}"
if [ "${1:-}" = "--spike" ]; then
  c++ -std=c++17 -I"$P/include/opencascade" -L"$P/lib" -Wl,-rpath,"$P/lib" "$ROOT/scripts/interop/spike_sweep_loft_naming.cpp" \
    -o "$OUT/spike_sweep_loft_naming" \
    -lTKernel -lTKMath -lTKBRep -lTKTopAlgo -lTKPrim -lTKBO -lTKBool -lTKGeomBase -lTKG3d -lTKGeomAlgo \
    -lTKShHealing -lTKOffset
  "$OUT/spike_sweep_loft_naming" | tee "$OUT/spike.txt"
  exit 0
fi
echo "The default mode has no interop export script in this wave; use: ./gradlew clean check -Pkstep.occt.require=true -Pkstep.planegcs.require=true --no-build-cache"
