#!/usr/bin/env bash
# Verify the Debian package kstep_<version>_amd64.deb (ADR-0102): control data, file modes and owners,
# no maintainer scripts, md5sums, lintian, and (--install, as root on Debian/Ubuntu) a real installation,
# smoke test, Depends drift check and clean removal.
# Usage: verify-deb.sh [--require-lintian] [--install [--fixture <kts>]] <deb> <version>
# Exit:  0 ok, 1 violation, 2 usage/tool error, 3 (--install) OCCT/PlaneGCS not available
#        (KSTEP_VERIFY_ALLOW_NO_OCCT=1 turns the OCCT part into a loud SKIP, as in verify-native-dist.sh).
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=deb-drift-lib.sh
. "$HERE/deb-drift-lib.sh"
usage_err() { echo "::error::verify-deb: $*" >&2; exit 2; }
fail() { echo "::error::verify-deb: $*" >&2; exit 1; }

REQ_LINTIAN=0
DO_INSTALL=0
FIXTURE=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --require-lintian) REQ_LINTIAN=1; shift ;;
    --install) DO_INSTALL=1; shift ;;
    --fixture) [ "$#" -ge 2 ] || usage_err "--fixture needs a value"; FIXTURE="$2"; shift 2 ;;
    --) shift; break ;;
    -*) usage_err "unknown option $1" ;;
    *) break ;;
  esac
done
[ "$#" -eq 2 ] || usage_err "usage: verify-deb.sh [--require-lintian] [--install [--fixture <kts>]] <deb> <version>"
DEB="$1"
VERSION="$2"

VRE='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
[[ "$VERSION" =~ $VRE ]] || usage_err "invalid version"
[ -f "$DEB" ] || usage_err "$DEB not found"
[ "$(basename "$DEB")" = "kstep_${VERSION}_amd64.deb" ] || usage_err "the file must be named kstep_${VERSION}_amd64.deb"
command -v dpkg-deb >/dev/null 2>&1 || usage_err "dpkg-deb not available (run on Debian/Ubuntu)"
command -v md5sum >/dev/null 2>&1 || usage_err "md5sum not available"
DEB="$(cd "$(dirname "$DEB")" && pwd)/$(basename "$DEB")"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# ---- control data ---------------------------------------------------------------------------------------
field() { dpkg-deb -f "$DEB" "$1" 2>/dev/null || true; }
[ "$(field Package)" = "kstep" ] || fail "Package is not kstep"
[ "$(field Version)" = "$VERSION" ] || fail "Version is '$(field Version)', expected $VERSION"
[ "$(field Architecture)" = "amd64" ] || fail "Architecture is not amd64"
[ -n "$(field Maintainer)" ] || fail "Maintainer is empty"
EXPECT_DEPENDS="$(grep -vE '^[[:space:]]*(#|$)' "$HERE/deb-depends.txt" | paste -sd, - | sed 's/,/, /g')"
[ "$(field Depends)" = "$EXPECT_DEPENDS" ] || fail "Depends differ from scripts/release/deb-depends.txt (got: $(field Depends))"

CTL="$(dpkg-deb --ctrl-tarfile "$DEB" | tar -t | sed 's#^\./##' | grep -v '^$' | LC_ALL=C sort)"
[ "$CTL" = "$(printf 'control\nmd5sums')" ] || fail "control archive must hold exactly control and md5sums (maintainer scripts are not allowed), found: $(echo "$CTL" | tr '\n' ' ')"

# ---- payload listing ------------------------------------------------------------------------------------
CONTENTS="$(dpkg-deb -c "$DEB")"
BAD_OWNER="$(printf '%s\n' "$CONTENTS" | awk '$2 != "root/root"')"
[ -z "$BAD_OWNER" ] || fail "every entry must be owned by root/root: $BAD_OWNER"
BAD_PATH="$(printf '%s\n' "$CONTENTS" | awk '{print $6}' | grep -vE '^\./(usr/.*)?$' || true)"
[ -z "$BAD_PATH" ] || fail "entries outside /usr: $BAD_PATH"
BAD_MODE="$(printf '%s\n' "$CONTENTS" | awk '
  $1 ~ /^d/ && $1 != "drwxr-xr-x" {print "dir " $1 " " $6}
  $1 ~ /^-/ && $1 != "-rw-r--r--" && !($1 == "-rwxr-xr-x" && $6 == "./usr/lib/kstep/bin/kstep") {print "file " $1 " " $6}
  $1 !~ /^[-dl]/ {print "type " $1 " " $6}')"
[ -z "$BAD_MODE" ] || fail "unexpected modes (no setuid/setgid, no world-writable, only the launcher is executable): $BAD_MODE"
printf '%s\n' "$CONTENTS" | awk '$1 == "-rwxr-xr-x" && $6 == "./usr/lib/kstep/bin/kstep" {f=1} END {exit !f}' \
  || fail "the launcher /usr/lib/kstep/bin/kstep is missing or not 0755"
SYMS="$(printf '%s\n' "$CONTENTS" | awk '$1 ~ /^l/ {print $6 " " $7 " " $8}')"
[ "$SYMS" = "./usr/bin/kstep -> ../lib/kstep/bin/kstep" ] || fail "the only symlink must be /usr/bin/kstep -> ../lib/kstep/bin/kstep (found: $SYMS)"
FILES="$(printf '%s\n' "$CONTENTS" | awk '$1 !~ /^d/ {print $6}')"
SOS="$(printf '%s\n' "$FILES" | grep -E '\.so(\.|$)' || true)"
WANT_SOS="$(printf './usr/lib/kstep/lib/native/linux-x86-64/libkstep_occt_bridge.so\n./usr/lib/kstep/lib/native/linux-x86-64/libkstep_planegcs_bridge.so')"
[ "$SOS" = "$WANT_SOS" ] || fail "expected exactly the two bridge libraries, found: $SOS"
OCCT_BUNDLED="$(printf '%s\n' "$FILES" | grep -E '(^|/)(libTK|libOCC|libocct)' || true)"
[ -z "$OCCT_BUNDLED" ] || fail "OCCT libraries must not be bundled: $OCCT_BUNDLED"
JAVA_BUNDLED="$(printf '%s\n' "$FILES" | grep -E '/(runtime|jre|jdk)/|(^|/)bin/java(\.exe)?$|(^|/)libjvm\.(so|dylib)$|\.jmod$' || true)"
[ -z "$JAVA_BUNDLED" ] || fail "a Java runtime must not be bundled: $JAVA_BUNDLED"
for need in ./usr/share/doc/kstep/copyright ./usr/share/doc/kstep/NOTICE ./usr/share/doc/kstep/changelog.gz \
  "./usr/lib/kstep/lib/kstep-cli-$VERSION.jar"; do
  printf '%s\n' "$FILES" | grep -qxF -- "$need" || fail "missing $need"
done

# ---- md5sums --------------------------------------------------------------------------------------------
if [ "${KSTEP_VERIFY_NO_EXTRACT:-0}" = "1" ]; then
  # tar cannot extract under qemu-user amd64 emulation on Apple Silicon (ENOSYS), while dpkg installs fine.
  echo "SKIP: md5sums check NOT run (KSTEP_VERIFY_NO_EXTRACT=1, emulation workaround; the CI run never sets it)"
else
  mkdir "$TMP/x" "$TMP/c"
  dpkg-deb -x "$DEB" "$TMP/x"
  dpkg-deb -e "$DEB" "$TMP/c"
  (cd "$TMP/x" && md5sum -c --quiet "$TMP/c/md5sums") || fail "md5sums do not match the payload"
  N_FILES="$(find "$TMP/x" -type f | wc -l | tr -d ' ')"
  N_SUMS="$(grep -c . "$TMP/c/md5sums")"
  [ "$N_FILES" = "$N_SUMS" ] || fail "md5sums lists $N_SUMS files, the payload has $N_FILES"
fi

# ---- lintian --------------------------------------------------------------------------------------------
if [ "${KSTEP_VERIFY_NO_EXTRACT:-0}" = "1" ]; then
  echo "SKIP: lintian NOT run (KSTEP_VERIFY_NO_EXTRACT=1: it extracts with tar, which fails under qemu emulation)"
elif command -v lintian >/dev/null 2>&1; then
  LARGS=(--fail-on error --tag-display-limit 0)
  [ -f "$HERE/lintian-suppressions.txt" ] && LARGS+=(--suppress-tags-from-file "$HERE/lintian-suppressions.txt")
  lintian "${LARGS[@]}" "$DEB" || fail "lintian reported errors"
elif [ "$REQ_LINTIAN" = "1" ]; then
  usage_err "--require-lintian given but lintian is not installed"
else
  echo "note: lintian not installed, skipped" >&2
fi
echo "OK: $DEB (control data, modes, owners, no maintainer scripts, md5sums)"

[ "$DO_INSTALL" = "1" ] || exit 0

# ---- installation test ------------------------------------------------------------------------------------
[ "$(id -u)" = "0" ] || usage_err "--install must run as root (in a clean container)"
grep -qiE '^ID(_LIKE)?=.*(debian|ubuntu)' /etc/os-release 2>/dev/null || usage_err "--install needs Debian or Ubuntu"
for t in apt-get dpkg timeout; do command -v "$t" >/dev/null 2>&1 || usage_err "$t not available"; done
[ -z "$FIXTURE" ] || [ -f "$FIXTURE" ] || usage_err "fixture $FIXTURE not found"

export DEBIAN_FRONTEND=noninteractive
timeout 1500 apt-get -o Acquire::Retries=3 install -y --no-install-recommends "$DEB" || fail "apt-get install failed (Depends not satisfiable?)"
dpkg -s kstep >/dev/null || fail "dpkg -s kstep failed"
[ "$(command -v kstep)" = "/usr/bin/kstep" ] || fail "kstep is not at /usr/bin/kstep"
java -version 2>&1 | head -n 3 || true

VER_OUT="$(env -u JAVA_HOME kstep --version 2>"$TMP/ver.err")" || { cat "$TMP/ver.err" >&2; fail "kstep --version failed"; }
[ "$(printf '%s\n' "$VER_OUT" | head -n 1)" = "kstep $VERSION" ] || fail "--version first line is not 'kstep $VERSION'"
printf '%s\n' "$VER_OUT"

# Depends drift check: every NEEDED library of the bridges must belong to a package listed in Depends,
# and no library may be unresolved.
BRIDGES=(/usr/lib/kstep/lib/native/linux-x86-64/libkstep_occt_bridge.so /usr/lib/kstep/lib/native/linux-x86-64/libkstep_planegcs_bridge.so)
DEPENDS="$(field Depends)"
DRIFT_DONE=0
if command -v readelf >/dev/null 2>&1 && command -v ldd >/dev/null 2>&1; then
  ALL_NEEDED=""
  parse_ok=1
  for b in "${BRIDGES[@]}"; do
    if ! d="$(readelf -d "$b" 2>/dev/null)" || ! printf '%s\n' "$d" | grep -q NEEDED; then parse_ok=0; break; fi
    ALL_NEEDED="$ALL_NEEDED"$'\n'"$(printf '%s\n' "$d" | sed -n 's/.*Shared library: \[\(.*\)\]/\1/p')"
  done
  if [ "$parse_ok" = "1" ]; then
    for b in "${BRIDGES[@]}"; do
      if ldd "$b" 2>&1 | grep -q 'not found'; then
        ldd "$b" >&2
        fail "unresolved libraries for $(basename "$b"): a runtime dependency is missing from Depends"
      fi
    done
    for lib in $(printf '%s\n' "$ALL_NEEDED" | sort -u | grep .); do
      path=""
      for b in "${BRIDGES[@]}"; do
        path="$(ldd "$b" 2>/dev/null | ldd_resolve "$lib")"
        [ -n "$path" ] && break
      done
      [ -n "$path" ] || fail "cannot resolve $lib with ldd"
      pkg=""
      for cand in "$path" "$(realpath "$path")" "/usr$path" "${path#/usr}"; do
        pkg="$(dpkg -S "$cand" 2>/dev/null | dpkg_owner_pkg)" || true
        [ -n "$pkg" ] && break
      done
      [ -n "$pkg" ] || fail "no package owns $path ($lib)"
      depends_has_pkg "$DEPENDS" "$pkg" \
        || fail "$lib is provided by $pkg, which is not in Depends"
      echo "drift check: $lib -> $pkg"
    done
    DRIFT_DONE=1
    if command -v dpkg-shlibdeps >/dev/null 2>&1; then
      echo "dpkg-shlibdeps (informative):" >&2
      (cd "$TMP" && mkdir -p debian && printf 'Source: kstep\n\nPackage: kstep\n' > debian/control \
        && dpkg-shlibdeps -O "${BRIDGES[@]}" 2>&1 | head -n 20) >&2 || true
    fi
  fi
fi
if [ "$DRIFT_DONE" = "0" ]; then
  if [ "${KSTEP_VERIFY_ALLOW_NO_OCCT:-0}" = "1" ]; then
    echo "SKIP: Depends drift check NOT run (readelf/ldd missing or the bridges are stubs; KSTEP_VERIFY_ALLOW_NO_OCCT=1)"
  else
    usage_err "the Depends drift check could not run (need readelf and ldd, real bridges)"
  fi
fi

# Native smoke test.
if printf '%s\n' "$VER_OUT" | grep -q '^occt: available' && printf '%s\n' "$VER_OUT" | grep -q '^planegcs: available'; then
  if [ -n "$FIXTURE" ]; then
    kstep render "$FIXTURE" --format stl --out "$TMP/box.stl" >/dev/null 2>&1 || fail "kstep render --format stl failed"
    [ -s "$TMP/box.stl" ] || fail "render produced no/empty STL"
  fi
elif [ "${KSTEP_VERIFY_ALLOW_NO_OCCT:-0}" = "1" ]; then
  echo "SKIP: native geometry smoke test NOT run (OCCT/PlaneGCS not loadable; KSTEP_VERIFY_ALLOW_NO_OCCT=1)"
else
  echo "::error::verify-deb: occt/planegcs not available after installation: $(printf '%s\n' "$VER_OUT" | grep -E '^(occt|planegcs):' | tr '\n' ' ')" >&2
  exit 3
fi

apt-get remove -y kstep >/dev/null || fail "apt-get remove failed"
[ ! -e /usr/lib/kstep ] && [ ! -e /usr/bin/kstep ] && [ ! -L /usr/bin/kstep ] || fail "files remain after removal"
echo "OK: install and removal verified (the checks listed as SKIP above did not run)"
