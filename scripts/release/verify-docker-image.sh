#!/usr/bin/env bash
# Verify a locally available kSTEP container image (ADR-0101).
# Usage: verify-docker-image.sh <image-ref> <version> <fixtures-dir> [--platform linux/<arch>] [--occt] [--quick]
#   <fixtures-dir>  directory with hello-assembly.kstep.kts (and export-box-20x30x40.kstep.kts for --occt)
#   --platform      run the image for that platform (emulated runs are slow: use --quick there)
#   --occt          the image is the OCCT variant (:<version>-occt, ADR-0103): expect geometry, licence material and
#                   distribution-provided OCCT libraries instead of the absence of all native libraries
#   --quick         metadata, --version, user and library checks only; no script is compiled
# The docker client is replaceable for tests: DOCKER=/path/to/stub. The image runs without credentials.
# Exit 0 ok, 1 verification failure, 2 usage error.
set -euo pipefail

DOCKER="${DOCKER:-docker}"
MAX_JVM_MB="${KSTEP_MAX_JVM_IMAGE_MB:-500}"
MAX_OCCT_MB="${KSTEP_MAX_OCCT_IMAGE_MB:-1000}"

usage() { echo "::error::usage: verify-docker-image.sh <image-ref> <version> <fixtures-dir> [--platform P] [--occt] [--quick]" >&2; exit 2; }
[ "$#" -ge 3 ] || usage
IMAGE="$1"; VERSION="$2"; FIXTURES="$3"; shift 3
PLATFORM=""; OCCT=0; QUICK=0
while [ "$#" -gt 0 ]; do
  case "$1" in
    --platform) [ "$#" -ge 2 ] || usage; PLATFORM="$2"; shift 2 ;;
    --occt) OCCT=1; shift ;;
    --quick) QUICK=1; shift ;;
    *) usage ;;
  esac
done

fail() { echo "::error::verify-docker-image: $*" >&2; exit 1; }
RE='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
[[ "$VERSION" =~ $RE ]] || fail "invalid version [$VERSION]"

PLAT=()
[ -n "$PLATFORM" ] && PLAT=(--platform "$PLATFORM")
run() { "$DOCKER" run --rm ${PLAT[@]+"${PLAT[@]}"} "$@"; }

# ---- metadata ----------------------------------------------------------------------------------------------------
meta() { "$DOCKER" image inspect --format "$1" "$IMAGE"; }
USER_CFG="$(meta '{{.Config.User}}')" || fail "image $IMAGE not found"
[ "$USER_CFG" = "10001:10001" ] || fail "image user is [$USER_CFG], expected 10001:10001"
WORKDIR="$(meta '{{.Config.WorkingDir}}')"
[ "$WORKDIR" = "/work" ] || fail "working directory is [$WORKDIR], expected /work"
ENTRY="$(meta '{{join .Config.Entrypoint " "}}')"
if [ "$OCCT" = 1 ]; then WANT_ENTRY="/opt/kstep/bin/kstep"; else WANT_ENTRY="/opt/kstep/bin/kstep-cli"; fi
[ "$ENTRY" = "$WANT_ENTRY" ] || fail "entrypoint is [$ENTRY], expected $WANT_ENTRY"
LABEL_VERSION="$(meta '{{index .Config.Labels "org.opencontainers.image.version"}}')"
[ "$LABEL_VERSION" = "$VERSION" ] || fail "label org.opencontainers.image.version is [$LABEL_VERSION], expected $VERSION"
LABEL_LICENSE="$(meta '{{index .Config.Labels "org.opencontainers.image.licenses"}}')"
[ -n "$LABEL_LICENSE" ] || fail "label org.opencontainers.image.licenses is not set"
LABEL_VARIANT="$(meta '{{index .Config.Labels "dev.kstep.image.variant"}}')"
if [ "$OCCT" = 1 ]; then WANT_VARIANT=occt; else WANT_VARIANT=jvm; fi
[ "$LABEL_VARIANT" = "$WANT_VARIANT" ] || fail "label dev.kstep.image.variant is [$LABEL_VARIANT], expected $WANT_VARIANT"
if [ "$OCCT" = 1 ]; then
  case "$LABEL_LICENSE" in
    *"LGPL-2.1-only WITH OCCT-exception-1.0"*) ;;
    *) fail "label org.opencontainers.image.licenses lacks LGPL-2.1-only WITH OCCT-exception-1.0 (got: $LABEL_LICENSE)" ;;
  esac
fi

# ---- size --------------------------------------------------------------------------------------------------------
# `docker image inspect .Size` depends on the storage backend (compressed under the containerd snapshotter, unpacked
# under classic overlay2), so it is not used. The unpacked root filesystem is measured inside the container instead:
# the same number on every backend. Base image (about 312 MB) plus the distribution (about 96 MB) is about 410 MB.
SIZE_KB="$(run --entrypoint /bin/sh "$IMAGE" -c 'du -sxk / 2>/dev/null | cut -f1')" || fail "size measurement failed"
SIZE_KB="$(printf '%s' "$SIZE_KB" | tr -d '[:space:]')"
[[ "$SIZE_KB" =~ ^[0-9]+$ ]] || fail "size measurement returned [$SIZE_KB]"
SIZE_MB=$((SIZE_KB / 1024))
echo "image size: ${SIZE_MB} MB (unpacked root filesystem, du -sx /; independent of the Docker storage backend)"
if [ "$OCCT" = 0 ] && [ "$SIZE_MB" -gt "$MAX_JVM_MB" ]; then
  fail "unpacked image is ${SIZE_MB} MB, over the soft limit of ${MAX_JVM_MB} MB (KSTEP_MAX_JVM_IMAGE_MB)"
fi
if [ "$OCCT" = 1 ] && [ "$SIZE_MB" -gt "$MAX_OCCT_MB" ]; then
  fail "unpacked image is ${SIZE_MB} MB, over the soft limit of ${MAX_OCCT_MB} MB (KSTEP_MAX_OCCT_IMAGE_MB)"
fi

# ---- runtime basics ----------------------------------------------------------------------------------------------
VERSION_OUT="$(run "$IMAGE" --version)" || fail "--version failed"
FIRST="$(printf '%s\n' "$VERSION_OUT" | head -n 1 | tr -d '\r')"
[ "$FIRST" = "kstep $VERSION" ] || fail "--version printed [$FIRST], expected [kstep $VERSION]"

UID_OUT="$(run --entrypoint id "$IMAGE" -u | tr -d '\r')" || fail "id -u failed"
[ "$UID_OUT" != "0" ] && [ -n "$UID_OUT" ] || fail "the container runs as uid [$UID_OUT], must not be root"

if [ "$OCCT" = 0 ]; then
  LIBS="$(run --entrypoint /bin/sh "$IMAGE" -c "find / -xdev \\( -name 'libTK*' -o -name 'libkstep_*' \\) 2>/dev/null; true")" || fail "library scan failed"
  [ -z "$LIBS" ] || fail "the JVM-only image contains native libraries (OCCT must not be distributed): $LIBS"
else
  printf '%s\n' "$VERSION_OUT" | grep -q 'occt: available 7.9' || fail "--version does not report occt: available 7.9 (got: $VERSION_OUT)"
  printf '%s\n' "$VERSION_OUT" | grep -q 'planegcs: available' || fail "--version does not report planegcs: available (got: $VERSION_OUT)"
  # Licence material (LGPL, ADR-0103 D3) must be present, and the OCCT libraries must come from the distribution.
  # shellcheck disable=SC2016  # evaluated by the shell inside the container
  DOCPROBE='set -e
for p in foundation modeling-data modeling-algorithms data-exchange ocaf; do
  [ -s "/usr/share/doc/libocct-$p-7.9/copyright" ] || { echo "missing /usr/share/doc/libocct-$p-7.9/copyright"; exit 1; }
done
[ -s /usr/share/common-licenses/LGPL-2.1 ] || { echo "missing /usr/share/common-licenses/LGPL-2.1"; exit 1; }
for f in SOURCE-OFFER.txt OCCT-PACKAGES.txt LICENSE NOTICE; do
  [ -s "/usr/share/doc/kstep/$f" ] || { echo "missing /usr/share/doc/kstep/$f"; exit 1; }
done
grep -q "source=opencascade" /usr/share/doc/kstep/OCCT-PACKAGES.txt || { echo "OCCT-PACKAGES.txt does not name the source package opencascade"; exit 1; }'
  run --entrypoint /bin/sh "$IMAGE" -c "$DOCPROBE" || fail "licence material check failed (see output above)"
  BRIDGE=/opt/kstep/lib/native/linux-x86-64/libkstep_occt_bridge.so
  LDD="$(run --entrypoint /bin/sh "$IMAGE" -c "ldd $BRIDGE")" || fail "ldd of the OCCT bridge failed"
  if printf '%s\n' "$LDD" | grep -q 'not found'; then fail "the OCCT bridge has unresolved libraries: $LDD"; fi
  printf '%s\n' "$LDD" | grep -E 'libTKernel\.so' | grep -q '=> /usr/lib/x86_64-linux-gnu/' \
    || fail "libTKernel does not resolve to /usr/lib/x86_64-linux-gnu (got: $LDD)"
  TKS="$(run --entrypoint /bin/sh "$IMAGE" -c "find /opt/kstep \\( -name 'libTK*' \\) 2>/dev/null; true")" || fail "library scan failed"
  [ -z "$TKS" ] || fail "OCCT libraries are bundled under /opt/kstep (they must come from the distribution packages): $TKS"
fi

if [ "$QUICK" = 1 ]; then
  echo "OK: $IMAGE verified (quick: metadata, --version, non-root, libraries)"
  exit 0
fi

# ---- functional checks (read-only root, arbitrary uid, tmpfs for caches) -----------------------------------------
HELLO="$FIXTURES/hello-assembly.kstep.kts"
[ -f "$HELLO" ] || fail "fixture $HELLO not found"
OUTDIR="$(mktemp -d "${KSTEP_VERIFY_TMPDIR:-${TMPDIR:-/tmp}}/kstep-image.XXXXXX")"
trap 'rm -rf "$OUTDIR"' EXIT
chmod 777 "$OUTDIR"
FIXTURES_ABS="$(cd "$FIXTURES" && pwd)"
HARDEN=(--user "$(id -u):$(id -g)" --read-only --tmpfs /tmp -v "$FIXTURES_ABS:/in:ro" -v "$OUTDIR:/out")

run "${HARDEN[@]}" "$IMAGE" export /in/hello-assembly.kstep.kts --out /out/hello.step >/dev/null \
  || fail "export of hello-assembly.kstep.kts failed (read-only, uid $(id -u))"
[ -s "$OUTDIR/hello.step" ] || fail "export produced no (or an empty) file"
grep -q 'ISO-10303-21' "$OUTDIR/hello.step" || fail "exported file lacks the ISO-10303-21 header"

if [ "$OCCT" = 0 ]; then
  rc=0
  IMP="$(run "${HARDEN[@]}" "$IMAGE" import /out/hello.step --output json 2>/dev/null)" || rc=$?
  [ "$rc" -eq 1 ] || fail "import in the JVM-only image exited $rc, expected 1"
  printf '%s' "$IMP" | grep -q '"errorKind":"geometry_unavailable"' \
    || fail "import did not report geometry_unavailable (got: $IMP)"
else
  BOX="$FIXTURES/export-box-20x30x40.kstep.kts"
  [ -f "$BOX" ] || fail "fixture $BOX not found"
  run "${HARDEN[@]}" "$IMAGE" render /in/export-box-20x30x40.kstep.kts --format stl --out /out/box.stl >/dev/null \
    || fail "STL render failed in the OCCT image"
  [ -s "$OUTDIR/box.stl" ] || fail "STL render produced no (or an empty) file"
  run "${HARDEN[@]}" "$IMAGE" export /in/export-box-20x30x40.kstep.kts --out /out/box.step >/dev/null \
    || fail "STEP export of the box failed in the OCCT image"
  grep -q 'MANIFOLD_SOLID_BREP' "$OUTDIR/box.step" || fail "the exported box.step lacks MANIFOLD_SOLID_BREP (no real solid)"
fi

echo "OK: $IMAGE verified (metadata, --version, non-root, libraries, export under --read-only and an arbitrary uid)"
