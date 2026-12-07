#!/usr/bin/env bash
# Verifies Welle G3 (ADR-0109): pocket wall/corner/floor names and edge tracking through draft and thicken. Writes only
# below build/interop/face-ops-naming/.
#   --spike     build and run the OCCT history spike (scripts/interop/spike_face_ops_history.cpp --g3-naming)
#   --spike-g5a the Welle-G5a measurements (ADR-0111): rotated and open pockets
#   --spike-g5b the Welle-G5b measurements (ADR-0112): draft of curved faces and recess, one process per case
#   --spike-h2  the Welle-H2 measurements (ADR-0122): is the draft of planar faces valid? One process per case,
#               result in spike-h2.txt (BRepCheck, BRepAlgoAPI_Check, argument analyzer, analytic volume, mesh checks)
#   --baseline  export every export-*.kstep.kts of a master worktree with that CLI and with this tree and compare the STEP
#               files (time stamp normalised): existing behaviour must be byte-identical. BASE_REF (default 3e2d7b5).
# Prerequisites: OpenCascade (Homebrew); for --baseline also installDist of kstep-cli.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$ROOT/build/interop/face-ops-naming"; mkdir -p "$OUT"
P="${OCCT_PREFIX:-$(brew --prefix opencascade)}"
case "${1:-}" in
  --spike | --spike-g5a)
    MODE=--g3-naming; [ "$1" = "--spike-g5a" ] && MODE=--g5a
    (cd "$OUT" && c++ -std=c++17 -I"$P/include/opencascade" -L"$P/lib" -Wl,-rpath,"$P/lib" \
      "$ROOT/scripts/interop/spike_face_ops_history.cpp" -o spike_face_ops_history \
      -lTKDESTEP -lTKXSBase -lTKernel -lTKMath -lTKBRep -lTKTopAlgo -lTKPrim -lTKBO -lTKGeomBase -lTKG3d -lTKGeomAlgo \
      -lTKShHealing -lTKOffset -lTKFillet && ./spike_face_ops_history $MODE | tee "spike$MODE.txt"
      if [ "$MODE" = "--g5a" ]; then
        for c in over:1e-7 over:1e-5 over:1e-4 over:1e-3 rest:1e-5 rest:1e-3; do
          ./spike_face_ops_history --g5a --g5a-case "$c" || echo "CRASH $c (exit $?)"
        done | tee spike-g5a-tiny.txt
      fi)
    ;;
  --spike-g5b)
    # Every case in its own process: several of these inputs are exactly the ones that may crash OCCT.
    (cd "$OUT" && c++ -std=c++17 -I"$P/include/opencascade" -L"$P/lib" -Wl,-rpath,"$P/lib" \
      "$ROOT/scripts/interop/spike_face_ops_history.cpp" -o spike_face_ops_history \
      -lTKDESTEP -lTKXSBase -lTKernel -lTKMath -lTKBRep -lTKTopAlgo -lTKPrim -lTKBO -lTKGeomBase -lTKG3d -lTKGeomAlgo \
      -lTKShHealing -lTKOffset -lTKFillet
      for c in dc1:5 dc1:-5 dc1:30 dc1:26.5 dc1:44 dc2:5 dc2:-5 dc3:5 dc3:-5 dc4:5 dc4:-5 dc4:44 dc4n:5 dc4n:-5 dc4w:-1 dc4w:-5 dc4two:-1 dc4two:-5 \
        dc5a:5 dc5a:-5 dc5a1:5 dc5b:5 dc5c:5 dc5d:5 dc5e:5 dc6a:5 dc6a:-5 dc6b:5 dc6c:5 dc7cone:5 dc7sphere:5 \
        dc8r:0.02 dc8r:0.001 dc8r:0.0286 dc8r:0.05 dc8end:1e-3 dc8end:1e-6 dc8end:0 dc8a:1e-3 dc10:50 dc10:197 \
        rc1:2 rc1:19 rc1:19.999 rc1:19.9999999 rc1:20 rc1:25 rc1:1e-3 rc1:1e-7 rc2a rc2b rc3 rc3big:14.999 rc3big:15 rc3big:16 \
        rc4:2 rc4:5 rc4:6 rc4:21 rc5cap rc5side rc6:3 rc6:10 rc6:17 rc6u rc11side:2 rc11side:5 rc11void:2 rc11void:5 rc7 rc8 rc10:200 rc10:400; do
        ./spike_face_ops_history --g5b --g5b-case "$c" || echo "CRASH $c (exit $?)"
      done 2>&1 | tee spike-g5b.txt)
    ;;
  --spike-h2)
    (cd "$OUT" && c++ -std=c++17 -I"$P/include/opencascade" -L"$P/lib" -Wl,-rpath,"$P/lib" \
      "$ROOT/scripts/interop/spike_face_ops_history.cpp" -o spike_face_ops_history \
      -lTKDESTEP -lTKXSBase -lTKernel -lTKMath -lTKBRep -lTKTopAlgo -lTKPrim -lTKBO -lTKGeomBase -lTKG3d -lTKGeomAlgo \
      -lTKShHealing -lTKOffset -lTKFillet -lTKMesh
      for c in $(./spike_face_ops_history --h2 --h2-case list); do
        ./spike_face_ops_history --h2 --h2-case "$c" || echo "H2 $c CRASH (exit $?)"
      done 2>&1 | tee spike-h2.txt)
    ;;
  --baseline)
    BASE_REF="${BASE_REF:-3e2d7b5}"
    WT="$OUT/baseline"
    if [ ! -x "$WT/kstep-cli/build/install/kstep-cli/bin/kstep-cli" ]; then
      [ -d "$WT" ] || git -C "$ROOT" worktree add --detach "$WT" "$BASE_REF"
      (cd "$WT" && ./gradlew -Dorg.gradle.daemon.registry.base="$OUT/daemon-reg" :kstep-cli:installDist --no-build-cache >/dev/null)
    fi
    KSTEP="$ROOT/kstep-cli/build/install/kstep-cli/bin/kstep-cli"
    BASEKSTEP="$WT/kstep-cli/build/install/kstep-cli/bin/kstep-cli"
    mkdir -p "$OUT/regress/base" "$OUT/regress/new"
    FAIL=0
    for script in "$WT"/kstep-tests/src/test/resources/export-*.kstep.kts; do
      name="$(basename "$script" .kstep.kts)"
      "$BASEKSTEP" export "$script" --out "$OUT/regress/base/$name.step" >/dev/null 2>&1 || { echo "   (skip $name: baseline export failed)"; continue; }
      "$KSTEP" export "$script" --out "$OUT/regress/new/$name.step" >/dev/null 2>&1 || { echo "FAIL regression: $name exports with the baseline but not with this tree"; FAIL=1; continue; }
      for side in base new; do
        sed -E "s/'[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.+Z-]*'/'TS'/" "$OUT/regress/$side/$name.step" > "$OUT/regress/$side/$name.norm"
      done
      if cmp -s "$OUT/regress/base/$name.norm" "$OUT/regress/new/$name.norm"; then echo "   identical: $name"; else echo "FAIL regression: $name differs from the baseline"; FAIL=1; fi
    done
    exit $FAIL
    ;;
  *)
    echo "usage: $0 --spike | --spike-g5a | --spike-g5b | --spike-h2 | --baseline" >&2
    exit 2
    ;;
esac
