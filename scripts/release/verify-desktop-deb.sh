#!/usr/bin/env bash
# Verify the Debian package kstep-desktop_<version>_amd64.deb (ADR-0243).
# Usage: verify-desktop-deb.sh [--require-lintian] [--install | --window-smoke] [--fixture <kts>] <deb> <version>
#   static checks   always: control data, modes, owners, no maintainer scripts, layout, md5sums, desktop entry, lintian
#   --install       as root in a CLEAN Debian/Ubuntu container: install, Depends drift check, headless smoke with one
#                   worker render as an unprivileged user, removal
#   --window-smoke  as root in a second container: install, then Xvfb, start the window and check title and WM_CLASS
# Exit: 0 ok, 1 violation, 2 usage or tool error. There is no way to skip a check of a mode.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=deb-drift-lib.sh
. "$HERE/deb-drift-lib.sh"
# shellcheck source=desktop-deb-lib.sh
. "$HERE/desktop-deb-lib.sh"
usage_err() { echo "::error::verify-desktop-deb: $*" >&2; exit 2; }
fail() { echo "::error::verify-desktop-deb: $*" >&2; exit 1; }
USAGE="usage: verify-desktop-deb.sh [--require-lintian] [--install | --window-smoke] [--fixture <kts>] <deb> <version>"

REQ_LINTIAN=0
DO_INSTALL=0
DO_WINDOW=0
FIXTURE=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --require-lintian) REQ_LINTIAN=1; shift ;;
    --install) DO_INSTALL=1; shift ;;
    --window-smoke) DO_WINDOW=1; shift ;;
    --fixture) [ "$#" -ge 2 ] || usage_err "--fixture needs a value"; FIXTURE="$2"; shift 2 ;;
    --) shift; break ;;
    -*) usage_err "unknown option $1" ;;
    *) break ;;
  esac
done
[ "$#" -eq 2 ] || usage_err "$USAGE"
[ "$DO_INSTALL" = "0" ] || [ "$DO_WINDOW" = "0" ] \
  || usage_err "--install and --window-smoke exclude each other (they need separate containers)"
if [ "$DO_INSTALL" = "1" ] || [ "$DO_WINDOW" = "1" ]; then
  [ -n "$FIXTURE" ] || usage_err "--install and --window-smoke need --fixture <kts>"
fi
DEB="$1"
VERSION="$2"

VRE='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
[[ "$VERSION" =~ $VRE ]] || usage_err "invalid version"
[ -f "$DEB" ] || usage_err "$DEB not found"
[ "$(basename "$DEB")" = "kstep-desktop_${VERSION}_amd64.deb" ] \
  || usage_err "the file must be named kstep-desktop_${VERSION}_amd64.deb"
[ -z "$FIXTURE" ] || [ -f "$FIXTURE" ] || usage_err "fixture $FIXTURE not found"
command -v dpkg-deb >/dev/null 2>&1 || usage_err "dpkg-deb not available (run on Debian/Ubuntu)"
command -v md5sum >/dev/null 2>&1 || usage_err "md5sum not available"
DEB="$(cd "$(dirname "$DEB")" && pwd)/$(basename "$DEB")"

APPDIR=/usr/lib/kstep-desktop
SKIKO="$APPDIR/lib/app/libskiko-linux-x64.so"
BRIDGES=("$APPDIR/lib/native/linux-x86-64/libkstep_occt_bridge.so" "$APPDIR/lib/native/linux-x86-64/libkstep_planegcs_bridge.so")
JAVA=/usr/lib/jvm/java-21-openjdk-amd64/bin/java
SMOKE_USER=kstepsmoke

TMP="$(mktemp -d)"
SMOKE_DIR=""
cleanup() { rm -rf "$TMP"; [ -z "$SMOKE_DIR" ] || rm -rf "$SMOKE_DIR"; }
trap cleanup EXIT

field() { dpkg-deb -f "$DEB" "$1" 2>/dev/null || true; }
EXPECT_DEPENDS="$(grep -vE '^[[:space:]]*(#|$)' "$HERE/desktop-deb-depends.txt" | paste -sd, - | sed 's/,/, /g')"

static_checks() {
  [ "$(field Package)" = "kstep-desktop" ] || fail "Package is not kstep-desktop"
  [ "$(field Version)" = "$VERSION" ] || fail "Version is '$(field Version)', expected $VERSION"
  [ "$(field Architecture)" = "amd64" ] || fail "Architecture is not amd64"
  [ -n "$(field Maintainer)" ] || fail "Maintainer is empty"
  [ "$(field Section)" = "science" ] || fail "Section is not science"
  [ "$(field Priority)" = "optional" ] || fail "Priority is not optional"
  [ "$(field Recommends)" = "libsecret-tools" ] || fail "Recommends is not libsecret-tools"
  [ "$(field Depends)" = "$EXPECT_DEPENDS" ] \
    || fail "Depends differ from scripts/release/desktop-deb-depends.txt (got: $(field Depends))"

  local ctl contents bad syms files sos want need
  ctl="$(dpkg-deb --ctrl-tarfile "$DEB" | tar -t | sed 's#^\./##' | grep -v '^$' | LC_ALL=C sort)"
  [ "$ctl" = "$(printf 'control\nmd5sums')" ] \
    || fail "control archive must hold exactly control and md5sums (maintainer scripts are not allowed), found: $(echo "$ctl" | tr '\n' ' ')"

  contents="$(dpkg-deb -c "$DEB")"
  bad="$(awk '$2 != "root/root"' <<<"$contents")"
  [ -z "$bad" ] || fail "every entry must be owned by root/root: $bad"
  bad="$(awk '{print $6}' <<<"$contents" | grep -vE '^\./(usr/.*)?$' || true)"
  [ -z "$bad" ] || fail "entries outside /usr: $bad"
  bad="$(awk '
    $1 ~ /^d/ && $1 != "drwxr-xr-x" {print "dir " $1 " " $6}
    $1 ~ /^-/ && $1 != "-rw-r--r--" && !($1 == "-rwxr-xr-x" && $6 == "./usr/lib/kstep-desktop/bin/kstep-desktop") {print "file " $1 " " $6}
    $1 !~ /^[-dl]/ {print "type " $1 " " $6}' <<<"$contents")"
  [ -z "$bad" ] || fail "unexpected modes (no setuid/setgid, no world-writable, only the launcher is executable): $bad"
  awk '$1 == "-rwxr-xr-x" && $6 == "./usr/lib/kstep-desktop/bin/kstep-desktop" {f=1} END {exit !f}' <<<"$contents" \
    || fail "the launcher /usr/lib/kstep-desktop/bin/kstep-desktop is missing or not 0755"
  syms="$(awk '$1 ~ /^l/ {print $6 " " $7 " " $8}' <<<"$contents")"
  [ "$syms" = "./usr/bin/kstep-desktop -> ../lib/kstep-desktop/bin/kstep-desktop" ] \
    || fail "the only symlink must be /usr/bin/kstep-desktop -> ../lib/kstep-desktop/bin/kstep-desktop (found: $syms)"

  files="$(awk '$1 !~ /^d/ {print $6}' <<<"$contents")"
  sos="$(grep -E '\.so(\.|$)' <<<"$files" | LC_ALL=C sort || true)"
  want="$(printf '.%s\n' "$SKIKO" "${BRIDGES[@]}" | LC_ALL=C sort)"
  [ "$sos" = "$want" ] || fail "expected exactly the two bridge libraries and libskiko, found: $sos"
  bad="$(grep -E '(^|/)(libTK|libOCC|libocct)' <<<"$files" || true)"
  [ -z "$bad" ] || fail "OCCT libraries must not be bundled: $bad"
  bad="$(grep -E '/(runtime|jre|jdk)/|(^|/)bin/java(\.exe)?$|(^|/)libjvm\.(so|dylib)$|\.jmod$' <<<"$files" || true)"
  [ -z "$bad" ] || fail "a Java runtime must not be bundled: $bad"
  for need in ./usr/lib/kstep-desktop/app.args ./usr/lib/kstep-desktop/lib/kstep-worker/worker-classpath.txt \
    "./usr/lib/kstep-desktop/lib/kstep-worker/kstep-cli-$VERSION.jar" \
    "./usr/lib/kstep-desktop/lib/app/kstep-desktop-$VERSION.jar" ./usr/share/applications/kstep-desktop.desktop \
    ./usr/share/icons/hicolor/48x48/apps/kstep-desktop.png ./usr/share/icons/hicolor/128x128/apps/kstep-desktop.png \
    ./usr/share/icons/hicolor/256x256/apps/kstep-desktop.png ./usr/share/doc/kstep-desktop/copyright \
    ./usr/share/doc/kstep-desktop/NOTICE ./usr/share/doc/kstep-desktop/changelog.gz; do
    grep -qxF -- "$need" <<<"$files" || fail "missing $need"
  done

  mkdir "$TMP/x" "$TMP/c"
  dpkg-deb -x "$DEB" "$TMP/x"
  dpkg-deb -e "$DEB" "$TMP/c"
  (cd "$TMP/x" && md5sum -c --quiet "$TMP/c/md5sums") || fail "md5sums do not match the payload"
  local n_files n_sums
  n_files="$(find "$TMP/x" -type f | wc -l | tr -d ' ')"
  n_sums="$(grep -c . "$TMP/c/md5sums")"
  [ "$n_files" = "$n_sums" ] || fail "md5sums lists $n_sums files, the payload has $n_files"

  if command -v desktop-file-validate >/dev/null 2>&1; then
    desktop-file-validate "$TMP/x/usr/share/applications/kstep-desktop.desktop" || fail "desktop-file-validate reported errors"
  elif [ "$REQ_LINTIAN" = "1" ]; then
    usage_err "--require-lintian given but desktop-file-validate is not installed"
  else
    echo "note: desktop-file-validate not installed, the desktop entry was NOT validated" >&2
  fi
  if command -v lintian >/dev/null 2>&1; then
    local largs
    largs=(--fail-on error --tag-display-limit 0)
    [ -f "$HERE/lintian-suppressions.txt" ] && largs+=(--suppress-tags-from-file "$HERE/lintian-suppressions.txt")
    lintian "${largs[@]}" "$DEB" || fail "lintian reported errors"
  elif [ "$REQ_LINTIAN" = "1" ]; then
    usage_err "--require-lintian given but lintian is not installed"
  else
    echo "note: lintian not installed, skipped" >&2
  fi
  echo "OK: static checks of $DEB"
}

require_root_on_debian() {
  [ "$(id -u)" = "0" ] || usage_err "the installation modes must run as root (in a clean container)"
  grep -qiE '^ID(_LIKE)?=.*(debian|ubuntu)' /etc/os-release 2>/dev/null || usage_err "Debian or Ubuntu is needed"
  local t
  for t in apt-get dpkg dpkg-query timeout setpriv useradd; do
    command -v "$t" >/dev/null 2>&1 || usage_err "$t not available"
  done
}

apt_install() {
  DEBIAN_FRONTEND=noninteractive timeout 900 apt-get -o Acquire::Retries=3 -o Acquire::http::Timeout=30 \
    install -y --no-install-recommends "$@"
}

install_deb() {
  apt_install "$DEB" || fail "apt-get install failed (Depends not satisfiable?)"
  dpkg -s kstep-desktop >/dev/null || fail "dpkg -s kstep-desktop failed"
  [ "$(command -v kstep-desktop)" = "/usr/bin/kstep-desktop" ] || fail "kstep-desktop is not at /usr/bin/kstep-desktop"
  echo "OK: installed"
}

# Every NEEDED library of the bridges and of libskiko must belong to a package listed in Depends.
drift_check() {
  if ! command -v readelf >/dev/null 2>&1 || ! command -v ldd >/dev/null 2>&1; then
    usage_err "the drift check needs readelf and ldd"
  fi
  local depends b d lib path pkg cand resolved all_needed
  depends="$(field Depends)"
  all_needed=""
  for b in "${BRIDGES[@]}" "$SKIKO"; do
    d="$(readelf -d "$b" 2>/dev/null)" || usage_err "readelf failed for $b"
    grep -q NEEDED <<<"$d" || usage_err "no NEEDED entries in $b, the drift check cannot run"
    all_needed="$all_needed"$'\n'"$(sed -n 's/.*Shared library: \[\(.*\)\]/\1/p' <<<"$d")"
    resolved="$(ldd "$b" 2>&1)" || fail "ldd failed for $b"
    if grep -q 'not found' <<<"$resolved"; then
      echo "$resolved" >&2
      fail "unresolved libraries for $(basename "$b"): a runtime dependency is missing from Depends"
    fi
  done
  for lib in $(printf '%s\n' "$all_needed" | sort -u | grep .); do
    path=""
    for b in "${BRIDGES[@]}" "$SKIKO"; do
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
    depends_has_pkg "$depends" "$pkg" || fail "$lib is provided by $pkg, which is not in Depends"
    echo "drift check: $lib -> $pkg"
  done
  echo "OK: drift check"
}

# An unprivileged user with a passwd entry (Java reads user.home from there) and a work folder with the fixture.
prepare_user() {
  id "$SMOKE_USER" >/dev/null 2>&1 || useradd -m "$SMOKE_USER" || usage_err "useradd failed"
  SMOKE_UID="$(id -u "$SMOKE_USER")"
  SMOKE_GID="$(id -g "$SMOKE_USER")"
  SMOKE_HOME="$(getent passwd "$SMOKE_USER" | cut -d: -f6)"
  SMOKE_DIR="$(mktemp -d /tmp/kstep-desktop-smoke.XXXXXX)"
  cp "$FIXTURE" "$SMOKE_DIR/$(basename "$FIXTURE")"
  chown -R "$SMOKE_UID:$SMOKE_GID" "$SMOKE_DIR"
}

as_user() {
  setpriv --reuid "$SMOKE_UID" --regid "$SMOKE_GID" --clear-groups \
    env -i PATH=/usr/bin:/bin HOME="$SMOKE_HOME" LANG=C.UTF-8 "$@"
}

run_smoke() {
  prepare_user
  local log="$TMP/smoke.log" rc=0 check
  (cd "$SMOKE_DIR" && as_user timeout 180 "$JAVA" "@$APPDIR/app.args" -Djava.awt.headless=true -cp "$APPDIR/lib/app/*" \
    dev.kstep.desktop.packaging.NativeSmoke "$SMOKE_DIR" "$SMOKE_DIR/$(basename "$FIXTURE")" </dev/null) >"$log" 2>&1 || rc=$?
  cat "$log"
  [ "$rc" = "0" ] || fail "NativeSmoke failed (exit $rc)"
  for check in 'occt bridge' 'cut volume' 'STEP round trip' 'planegcs bridge' 'sketch solve' 'skiko' 'worker'; do
    grep -q "^OK $check:" "$log" || fail "NativeSmoke did not report 'OK $check'"
  done
  echo "OK: headless smoke with a worker render as $SMOKE_USER"
}

remove_and_check() {
  DEBIAN_FRONTEND=noninteractive timeout 300 apt-get remove -y kstep-desktop >/dev/null || fail "apt-get remove failed"
  local left
  for left in "$APPDIR" /usr/bin/kstep-desktop /usr/share/applications/kstep-desktop.desktop \
    /usr/share/icons/hicolor/48x48/apps/kstep-desktop.png /usr/share/icons/hicolor/128x128/apps/kstep-desktop.png \
    /usr/share/icons/hicolor/256x256/apps/kstep-desktop.png /usr/share/doc/kstep-desktop; do
    [ ! -e "$left" ] && [ ! -L "$left" ] || fail "$left remains after removal"
  done
  echo "OK: removed"
}

window_smoke() {
  install_deb
  # Only after the package: these tools would otherwise satisfy dependencies on their own.
  apt_install xvfb xauth x11-utils || fail "cannot install the X test tools"
  prepare_user
  cat >"$SMOKE_DIR/window.sh" <<'WIN'
set -euo pipefail
fixture="$1"
name="$(basename "$fixture")"
/usr/bin/kstep-desktop "$fixture" >"$fixture.log" 2>&1 </dev/null &
pid=$!
# Only the process started here is ended.
trap 'kill "$pid" 2>/dev/null || true' EXIT
line=""
tree=""
for _ in $(seq 1 60); do
  tree="$(xwininfo -root -tree 2>/dev/null || true)"
  # Two separate matches: the dash of the title is shown escaped in some locales.
  line="$(grep -F -- "$name" <<<"$tree" | grep -F -- "kSTEP Desktop" | head -n 1 || true)"
  [ -z "$line" ] || break
  kill -0 "$pid" 2>/dev/null || break
  sleep 1
done
if [ -z "$line" ]; then
  echo "no window titled with '$name' and 'kSTEP Desktop' within 60 s"
  cat "$fixture.log"
  echo "$tree"
  exit 1
fi
echo "window: $line"
window="$(awk '{print $1}' <<<"$line")"
class="$(xprop -id "$window" WM_CLASS)"
echo "$class"
want="$(sed -n 's/^StartupWMClass=//p' /usr/share/applications/kstep-desktop.desktop)"
got="$(sed -n 's/.*= ".*", "\(.*\)"$/\1/p' <<<"$class")"
if [ -z "$want" ] || [ "$got" != "$want" ]; then
  echo "WM_CLASS is '$got', StartupWMClass is '$want'"
  exit 1
fi
WIN
  chown "$SMOKE_UID:$SMOKE_GID" "$SMOKE_DIR/window.sh"
  (cd "$SMOKE_DIR" && as_user env SKIKO_RENDER_API=SOFTWARE timeout 180 xvfb-run -a \
    bash "$SMOKE_DIR/window.sh" "$SMOKE_DIR/$(basename "$FIXTURE")") || fail "the window smoke failed"
  echo "OK: window started, title and WM_CLASS as expected"
}

static_checks
[ "$DO_INSTALL" = "1" ] || [ "$DO_WINDOW" = "1" ] || exit 0
require_root_on_debian

if [ "$DO_WINDOW" = "1" ]; then
  window_smoke
  exit 0
fi

# Keep this order. xvfb and x11-utils may pull in libgl1, libx11-6 and
# libfontconfig1 and would hide a missing Depends entry. The window smoke
# therefore runs in its own container (--window-smoke), never in this one.
precondition="$(desktop_deb_clean_precondition "$HERE/desktop-deb-depends.txt")" || fail "$precondition"
install_deb
drift_check
run_smoke
remove_and_check
echo "OK: installation, drift check, headless smoke and removal verified"
