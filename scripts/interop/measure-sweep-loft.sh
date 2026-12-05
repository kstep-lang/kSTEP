#!/usr/bin/env bash
# Builds and runs the ADR-0108 sweep/loft measurement spike. Output goes only to build/interop/sweep-loft/.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
out="$root/build/interop/sweep-loft"
mkdir -p "$out"
if [ "$(uname -s)" = "Darwin" ]; then
    prefix="${KSTEP_OCCT_PREFIX:-/opt/homebrew/opt/opencascade}"
    cxx=clang++
    inc="$prefix/include/opencascade"
    lib="$prefix/lib"
else
    cxx=g++
    inc=/usr/include/opencascade
    lib=/usr/lib/x86_64-linux-gnu
fi
"$cxx" -std=c++17 -O2 "-I$inc" "$root/scripts/interop/spike_sweep_loft_mesh.cpp" "-L$lib" \
    -lTKernel -lTKMath -lTKG3d -lTKGeomBase -lTKBRep -lTKGeomAlgo -lTKTopAlgo -lTKBool -lTKBO -lTKOffset -lTKMesh \
    -o "$out/spike"
"$out/spike" | tee "$out/measurements.txt"
