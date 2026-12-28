#!/usr/bin/env bash
# Geometric validation properties (ADR-0223) against OCCT: OCCT must read in a kSTEP file the values kSTEP wrote, and
# kSTEP must pass the values OCCT's own writer wrote. Writes only below build/interop/validation-properties/.
# Prerequisites: installDist of kstep-cli, OpenCascade (Homebrew).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$ROOT/build/interop/validation-properties"; mkdir -p "$OUT"
P="${OCCT_PREFIX:-$(brew --prefix opencascade)}"
c++ -std=c++17 -I"$P/include/opencascade" -L"$P/lib" -Wl,-rpath,"$P/lib" "$ROOT/scripts/interop/dump_xcaf_tree.cpp" \
  -o "$OUT/dump_xcaf_tree" -lTKDESTEP -lTKXCAF -lTKLCAF -lTKCAF -lTKCDF -lTKXSBase -lTKBRep -lTKTopAlgo -lTKPrim \
  -lTKG3d -lTKGeomBase -lTKMath -lTKernel -lTKService 2>/dev/null
KSTEP="$ROOT/kstep-cli/build/install/kstep-cli/bin/kstep-cli"
RES="$ROOT/kstep-tests/src/test/resources"
for name in export-plate-with-hole export-placed-assembly; do
  echo "== kSTEP writes $name, OCCT reads"
  "$KSTEP" export "$RES/$name.kstep.kts" --validation-properties --out "$OUT/$name.step" >/dev/null 2>&1
  "$KSTEP" import "$OUT/$name.step" 2>/dev/null | grep -E "Validation properties"
  "$OUT/dump_xcaf_tree" props "$OUT/$name.step" 2>/dev/null | grep -E "volume=|area=|centroid=|SUMMARY"
done
echo "== OCCT writes, kSTEP reads"
"$OUT/dump_xcaf_tree" props-write "$OUT/occt.step" >/dev/null 2>&1
"$KSTEP" import "$OUT/occt.step" 2>/dev/null | grep -E "Validation properties|^Parts"
