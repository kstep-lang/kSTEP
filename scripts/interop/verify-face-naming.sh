#!/usr/bin/env bash
# Verifies persistent naming of faces (ADR-0134, Welle L4a). Writes only below build/interop/l4a-face-naming/.
#   --spike     build and run the OCCT spike (scripts/interop/spike_face_naming.cpp)
#   --baseline  every export-*.kstep.kts of BASE_REF (default 794e12c) must export byte-identically on this tree
# Prerequisites: OpenCascade (Homebrew); --baseline additionally needs git and ./gradlew :kstep-cli:installDist.
set -euo pipefail
export PYTHONDONTWRITEBYTECODE=1
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$ROOT/build/interop/l4a-face-naming"; mkdir -p "$OUT"
case "${1:-}" in
  --spike)
    P="${OCCT_PREFIX:-$(brew --prefix opencascade)}"
    c++ -std=c++17 -I"$P/include/opencascade" -L"$P/lib" -Wl,-rpath,"$P/lib" "$ROOT/scripts/interop/spike_face_naming.cpp" \
      -o "$OUT/spike_face_naming" \
      -lTKernel -lTKMath -lTKBRep -lTKTopAlgo -lTKPrim -lTKBO -lTKBool -lTKGeomBase -lTKG3d -lTKGeomAlgo \
      -lTKShHealing -lTKOffset -lTKFillet
    "$OUT/spike_face_naming" | tee "$OUT/spike.txt"
    ;;
  --baseline)
    BASE_REF="${BASE_REF:-794e12c}" exec "$ROOT/scripts/interop/verify-face-ops-naming.sh" --baseline
    ;;
  *)
    echo "usage: $0 --spike | --baseline"; exit 2;;
esac
