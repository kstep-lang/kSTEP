#!/usr/bin/env bash
# Verifies persistent naming of multi-body sweeps and of the outer skin of an OUTWARD shell (ADR-0110, Welle G4).
# Writes only below build/interop/g4-naming/.
#   --spike   build and run the OCCT spike (scripts/interop/spike_g4_naming.cpp)
#   (default) export the positive example scripts, read each file with OCCT's typed reader and FreeCAD and compare
#             volume / faces with the hand-computed values; the failure script must exit non-zero with KSTEP-S-011;
#             the unnamed exports must be byte-identical to an export from master (header timestamps ignored).
# Prerequisites: installDist of kstep-cli, OpenCascade (Homebrew), FreeCAD.app (optional).
set -euo pipefail
export PYTHONDONTWRITEBYTECODE=1
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$ROOT/build/interop/g4-naming"; mkdir -p "$OUT"
P="${OCCT_PREFIX:-$(brew --prefix opencascade)}"
if [ "${1:-}" = "--spike" ]; then
  c++ -std=c++17 -I"$P/include/opencascade" -L"$P/lib" -Wl,-rpath,"$P/lib" "$ROOT/scripts/interop/spike_g4_naming.cpp" \
    -o "$OUT/spike_g4_naming" \
    -lTKernel -lTKMath -lTKBRep -lTKTopAlgo -lTKPrim -lTKBO -lTKGeomBase -lTKG3d -lTKGeomAlgo \
    -lTKShHealing -lTKOffset -lTKFillet
  "$OUT/spike_g4_naming" | tee "$OUT/spike.txt"
  exit 0
fi
c++ -std=c++17 -I"$P/include/opencascade" -L"$P/lib" -Wl,-rpath,"$P/lib" "$ROOT/scripts/interop/read_step_structure.cpp" \
  -o "$OUT/read_step_structure" -lTKDESTEP -lTKXSBase -lTKernel -lTKMath
KSTEP="$ROOT/kstep-cli/build/install/kstep-cli/bin/kstep-cli"
FC="${FREECADCMD:-/Applications/FreeCAD.app/Contents/Resources/bin/freecadcmd}"
FAIL=0
# name volume faces (hand values in the script headers)
for entry in "export-shell-outward-fillet 8893.115 15" "export-multibody-sketch-fillet 4389.699 24"; do
  set -- $entry
  "$KSTEP" export "$ROOT/kstep-tests/src/test/resources/$1.kstep.kts" --out "$OUT/$1.step" --validate
  echo "== $1 (expect volume $2, $3 faces)"
  "$OUT/read_step_structure" "$OUT/$1.step" | grep -E "status|undefined|model check"
  if [ -x "$FC" ]; then
    LINE="$("$FC" -c "import Part; s=Part.read('$OUT/$1.step'); print('FreeCAD', s.ShapeType, s.isValid(), round(s.Volume,3), len(s.Faces), s.BoundBox)" 2>&1 | grep FreeCAD)"
    echo "$LINE"
    case "$LINE" in *"True $2 $3"*) ;; *) echo "DEVIATION: $1"; FAIL=1;; esac
  fi
done
echo "== hello-shell-outward-unresolved (expect exit != 0 and KSTEP-S-011)"
if "$KSTEP" export "$ROOT/kstep-tests/src/test/resources/hello-shell-outward-unresolved.kstep.kts" --out "$OUT/unresolved.step" >"$OUT/unresolved.log" 2>&1; then
  echo "DEVIATION: the failure script exported successfully"; FAIL=1
elif grep -q "KSTEP-S-011" "$OUT/unresolved.log"; then
  grep -E "no offset copy|KSTEP-S-011" "$OUT/unresolved.log" | head -3
else
  echo "DEVIATION: no KSTEP-S-011 in the output"; cat "$OUT/unresolved.log"; FAIL=1
fi
# Byte identity of the unnamed exports against master (built in a worktree below build/).
if [ -n "${MASTER_KSTEP:-}" ] && [ -x "$MASTER_KSTEP" ]; then
  for name in export-shell-box export-shell-feature-rebuild export-shell-box-outward export-sketch-two-islands export-golden-multi-solid export-shell-inner-fillet export-sketch-generated-fillet; do
    "$KSTEP" export "$ROOT/kstep-tests/src/test/resources/$name.kstep.kts" --out "$OUT/$name.new.step" >/dev/null
    "$MASTER_KSTEP" export "$ROOT/kstep-tests/src/test/resources/$name.kstep.kts" --out "$OUT/$name.master.step" >/dev/null
    if diff <(grep -v "^FILE_NAME\|^/\* time_stamp" "$OUT/$name.new.step") <(grep -v "^FILE_NAME\|^/\* time_stamp" "$OUT/$name.master.step") >/dev/null; then
      echo "== $name identical to master"
    else
      echo "DEVIATION: $name differs from master"; FAIL=1
    fi
  done
else
  echo "(byte-identity check skipped: set MASTER_KSTEP to a kstep-cli built from master)"
fi
exit $FAIL
