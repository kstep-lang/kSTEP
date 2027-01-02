#!/usr/bin/env bash
# Build the Debian package kstep-desktop_<version>_amd64.deb (ADR-0243) from the zip of
# `./gradlew :kstep-desktop:desktopDebInput`.
# Usage: build-desktop-deb.sh <zip> <version> <out-dir>
# Env:   SOURCE_DATE_EPOCH (optional, digits only; makes the package step reproducible), STRIP (test hook)
# Exit:  0 ok (prints the .deb path), 1 archive violation, 2 usage or tool error.
# The archive is validated completely BEFORE a tool of Debian is needed, so the negative checks also run on macOS.
# Nothing is executed from the archive.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=licence-policy.sh
. "$HERE/licence-policy.sh"
usage_err() { echo "::error::build-desktop-deb: $*" >&2; exit 2; }
fail() { echo "::error::build-desktop-deb: $*" >&2; exit 1; }

[ "$#" -eq 3 ] || usage_err "usage: build-desktop-deb.sh <zip> <version> <out-dir>"
ZIP="$1"
VERSION="$2"
OUT="$3"

VRE='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
[[ "$VERSION" =~ $VRE ]] || usage_err "invalid version"
[ "$(basename "$ZIP")" = "kstep-desktop-$VERSION-linux-x86-64.zip" ] \
  || usage_err "the archive must be named kstep-desktop-$VERSION-linux-x86-64.zip"
[ -f "$ZIP" ] || usage_err "$ZIP not found"
[ -d "$OUT" ] || usage_err "$OUT is not a directory"
if [ -n "${SOURCE_DATE_EPOCH:-}" ]; then
  [[ "$SOURCE_DATE_EPOCH" =~ ^[0-9]+$ ]] || usage_err "SOURCE_DATE_EPOCH must be digits only"
fi
command -v unzip >/dev/null 2>&1 || usage_err "unzip not available"

ROOT="kstep-desktop-$VERSION-linux-x86-64"
PLAT="lib/native/linux-x86-64"
SKIKO="lib/app/libskiko-linux-x64.so"
APPDIR=/usr/lib/kstep-desktop

# ---- 1. validate the archive listing before extracting anything ---------------------------------------
LIST="$(unzip -Z1 "$ZIP")" || fail "cannot read $ZIP"
[ -n "$LIST" ] || fail "empty archive"
DUPES="$(printf '%s\n' "$LIST" | LC_ALL=C sort | uniq -d)"
[ -z "$DUPES" ] || fail "duplicate entries: $DUPES"
SYMS="$(unzip -Z "$ZIP" | grep -E '^l' || true)"
[ -z "$SYMS" ] || fail "symlink entries are not allowed: $SYMS"

NAME='[A-Za-z0-9._+-]+'
ALLOWED_RE="^(bin/kstep-desktop|app\\.args|jar-licenses\\.tsv|LICENSE|NOTICE|share/applications/kstep-desktop\\.desktop|share/icons/(48|128|256)\\.png|licenses/$NAME\\.txt|lib/app/$NAME\\.jar|$SKIKO|lib/kstep-worker/$NAME\\.jar|lib/kstep-worker/worker-classpath\\.txt|$PLAT/libkstep_(occt|planegcs)_bridge\\.so)\$"
DIRS_RE="^(bin|share|share/applications|share/icons|licenses|lib|lib/app|lib/kstep-worker|lib/native|$PLAT)/\$"
while IFS= read -r e; do
  case "$e" in
    "$ROOT"/*) ;;
    *) fail "entry outside $ROOT/: $e" ;;
  esac
  case "$e" in
    /* | *..* | *\\*) fail "unsafe entry name: $e" ;;
  esac
  rel="${e#"$ROOT"/}"
  [ -n "$rel" ] || continue
  if [[ "$rel" =~ $ALLOWED_RE ]] || [[ "$rel" =~ $DIRS_RE ]]; then continue; fi
  fail "unexpected entry (not on the whitelist): $e"
done <<<"$LIST"

has() { grep -qxF -- "$ROOT/$1" <<<"$LIST"; }
for need in bin/kstep-desktop app.args jar-licenses.tsv LICENSE NOTICE share/applications/kstep-desktop.desktop \
  share/icons/48.png share/icons/128.png share/icons/256.png "$SKIKO" "lib/app/kstep-desktop-$VERSION.jar" \
  lib/kstep-worker/worker-classpath.txt "lib/kstep-worker/kstep-cli-$VERSION.jar" \
  "$PLAT/libkstep_occt_bridge.so" "$PLAT/libkstep_planegcs_bridge.so" \
  licenses/Apache-2.0.txt licenses/BSL-1.0.txt licenses/LGPL-2.1.txt licenses/MPL-2.0.txt licenses/eigen-BSD.txt; do
  has "$need" || fail "missing $ROOT/$need"
done

# ---- 2. extract and inspect the native libraries -------------------------------------------------------
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
unzip -q "$ZIP" -d "$TMP/x"
SRC="$TMP/x/$ROOT"
SOS=("$PLAT/libkstep_occt_bridge.so" "$PLAT/libkstep_planegcs_bridge.so" "$SKIKO")
for so in "${SOS[@]}"; do
  f="$SRC/$so"
  [ "$(od -An -tx1 -N4 "$f" | tr -d ' \n')" = "7f454c46" ] || fail "$so is not an ELF file"
  [ "$(od -An -tx1 -j18 -N2 "$f" | tr -d ' \n')" = "3e00" ] || fail "$so is not built for x86-64 (e_machine)"
done

# ---- 3. the worker: manifest and jars are the same set, without any part of the UI ----------------------
MANIFEST="$(tr -d '\r' <"$SRC/lib/kstep-worker/worker-classpath.txt" | grep -v '^$' || true)"
[ -n "$MANIFEST" ] || fail "the worker manifest is empty"
BAD_NAMES="$(grep -vE "^$NAME\\.jar\$" <<<"$MANIFEST" || true)"
[ -z "$BAD_NAMES" ] || fail "the worker manifest has entries that are not plain jar names: $BAD_NAMES"
DUPES="$(LC_ALL=C sort <<<"$MANIFEST" | uniq -d)"
[ -z "$DUPES" ] || fail "the worker manifest has duplicates: $DUPES"
WORKER_JARS="$(cd "$SRC/lib/kstep-worker" && for f in *.jar; do printf '%s\n' "$f"; done | LC_ALL=C sort)"
[ "$(LC_ALL=C sort <<<"$MANIFEST")" = "$WORKER_JARS" ] || fail "the worker manifest and the worker jars differ"
UI_JARS="$(grep -E '^(skiko|org\.jetbrains\.compose|desktop-jvm|kstep-desktop-|kstep-viewer-)|compose|-desktop-[0-9]' <<<"$WORKER_JARS" || true)"
[ -z "$UI_JARS" ] || fail "the worker must not contain UI jars: $UI_JARS"

# ---- 4. no jar carries a native bridge ------------------------------------------------------------------
JARS=()
while IFS= read -r j; do JARS+=("$j"); done < <(cd "$SRC" && find lib/app lib/kstep-worker -type f -name '*.jar' | LC_ALL=C sort)
for j in "${JARS[@]}"; do
  entries="$(unzip -Z1 "$SRC/$j" 2>/dev/null)" || fail "cannot read $j"
  if grep -qE '^dev/kstep/[^/]+/native/' <<<"$entries"; then
    fail "$j embeds a native bridge (build with -Pkstep.native.embedInJar=false)"
  fi
done

# ---- 5. the launcher, its options and the desktop entry match the install layout ------------------------
EXPECTED_ARGS="-Dkstep.desktop.packageKind=deb
-Dkstep.desktop.workerLibDir=$APPDIR/lib/kstep-worker
-Dskiko.library.path=$APPDIR/lib/app
-Dkstep.occt.bridge.library=$APPDIR/$PLAT/libkstep_occt_bridge.so
-Dkstep.planegcs.bridge.library=$APPDIR/$PLAT/libkstep_planegcs_bridge.so"
[ "$(cat "$SRC/app.args")" = "$EXPECTED_ARGS" ] || fail "app.args does not match the install layout"
for line in 'Exec=kstep-desktop %f' 'TryExec=kstep-desktop' 'Icon=kstep-desktop' 'Terminal=false'; do
  grep -qxF -- "$line" "$SRC/share/applications/kstep-desktop.desktop" || fail "the desktop entry lacks '$line'"
done
[ "$(head -n 1 "$SRC/bin/kstep-desktop")" = "#!/bin/sh" ] || fail "bin/kstep-desktop is not a /bin/sh script"
grep -qxF -- "APP=$APPDIR" "$SRC/bin/kstep-desktop" || fail "bin/kstep-desktop does not use $APPDIR"

# ---- 6. licences: exactly one row per jar, an acceptable licence, every named text present ---------------
ROW_RE=()
ROW_NAME=()
ROW_SPDX=()
ROW_COPY=()
ROW_URL=()
ROW_FILES=()
while IFS=$'\t' read -r re comp spdx copy url files extra; do
  case "$re" in "" | \#*) continue ;; esac
  [ -n "$files" ] && [ -z "$extra" ] || fail "jar-licenses.tsv: a row does not have six fields: $re"
  ROW_RE+=("$re")
  ROW_NAME+=("$comp")
  ROW_SPDX+=("$spdx")
  ROW_COPY+=("$copy")
  ROW_URL+=("$url")
  ROW_FILES+=("$files")
done <"$SRC/jar-licenses.tsv"
[ "${#ROW_RE[@]}" -gt 0 ] || fail "jar-licenses.tsv has no rows"

JAR_ROW=()
for j in "${JARS[@]}"; do
  base="${j##*/}"
  found=-1
  for ((i = 0; i < ${#ROW_RE[@]}; i++)); do
    re="^(${ROW_RE[$i]})\$"
    if [[ "$base" =~ $re ]]; then
      [ "$found" -lt 0 ] || fail "more than one licence row matches $base"
      found=$i
    fi
  done
  [ "$found" -ge 0 ] || fail "no licence row matches $base (add it to jar-licenses.tsv with evidence)"
  JAR_ROW+=("$found")
done
for i in $(printf '%s\n' "${JAR_ROW[@]}" | sort -un); do
  ! licence_denied "${ROW_SPDX[$i]}" || fail "licence not acceptable for ${ROW_NAME[$i]}: ${ROW_SPDX[$i]}"
  IFS=';' read -r -a texts <<<"${ROW_FILES[$i]}"
  for t in "${texts[@]}"; do
    [[ "$t" =~ ^[A-Za-z0-9._+-]+$ ]] && [ -s "$SRC/licenses/$t" ] || fail "licence text missing: $t (${ROW_NAME[$i]})"
  done
done

# ---- 7. tools needed for the build itself (Linux / the CI container) ------------------------------------
for t in dpkg-deb md5sum gzip du touch; do
  command -v "$t" >/dev/null 2>&1 || usage_err "$t not available (run on Debian/Ubuntu)"
done
STRIP_BIN="${STRIP:-strip}" # STRIP lets a cross-architecture test override the tool
command -v "$STRIP_BIN" >/dev/null 2>&1 || usage_err "$STRIP_BIN (binutils) is required"
EPOCH="${SOURCE_DATE_EPOCH:-$(date +%s)}"

# ---- 8. staging tree ------------------------------------------------------------------------------------
PKG="$TMP/root"
LIBDIR="$PKG$APPDIR"
DOC="$PKG/usr/share/doc/kstep-desktop"
mkdir -p "$LIBDIR/bin" "$LIBDIR/lib/app" "$LIBDIR/lib/kstep-worker" "$LIBDIR/$PLAT" "$PKG/usr/bin" \
  "$PKG/usr/share/applications" "$DOC/licenses" "$PKG/usr/share/lintian/overrides" "$PKG/DEBIAN"
install -m 0755 "$SRC/bin/kstep-desktop" "$LIBDIR/bin/kstep-desktop"
install -m 0644 "$SRC/app.args" "$LIBDIR/app.args"
for j in "${JARS[@]}"; do install -m 0644 "$SRC/$j" "$LIBDIR/$j"; done
install -m 0644 "$SRC/lib/kstep-worker/worker-classpath.txt" "$LIBDIR/lib/kstep-worker/worker-classpath.txt"
for so in "${SOS[@]}"; do
  install -m 0644 "$SRC/$so" "$LIBDIR/$so"
  "$STRIP_BIN" --strip-unneeded "$LIBDIR/$so" || fail "strip failed for $so"
done
ln -s ../lib/kstep-desktop/bin/kstep-desktop "$PKG/usr/bin/kstep-desktop"
install -m 0644 "$SRC/share/applications/kstep-desktop.desktop" "$PKG/usr/share/applications/kstep-desktop.desktop"
for s in 48 128 256; do
  mkdir -p "$PKG/usr/share/icons/hicolor/${s}x${s}/apps"
  install -m 0644 "$SRC/share/icons/$s.png" "$PKG/usr/share/icons/hicolor/${s}x${s}/apps/kstep-desktop.png"
done

# ---- 9. DEP-5 copyright ----------------------------------------------------------------------------------
# dep5_text <file>... : the continuation lines of a License paragraph.
dep5_text() { cat "$@" | tr -d '\r\f' | sed -e 's/[[:space:]]*$//' -e 's/^$/./' -e 's/^/ /'; }
{
  cat <<'HDR'
Format: https://www.debian.org/doc/packaging-manuals/copyright-format/1.0/
Upstream-Name: kSTEP
Upstream-Contact: Irakli Betchvaia <irakli@betchvaia.de>
Source: https://github.com/kstep-lang/kSTEP

Files: *
Copyright: 2026 Irakli Betchvaia
License: Apache-2.0

Files: usr/lib/kstep-desktop/lib/native/linux-x86-64/libkstep_planegcs_bridge.so
Copyright: 2011 Konstantinos Poulios and other FreeCAD contributors (solver core)
 2023 Miroslav Sery, Salusoft89 (WASM packaging and patches)
License: LGPL-2+
Comment: Compiled from the vendored PlaneGCS sources (Salusoft89/planegcs 1.2.0, commit
 ee9b156da9827a91a56a888a53520f63d5cffaa6) under kstep-constraints/src/main/cpp/third_party/planegcs/
 in the kSTEP source repository, which is the corresponding source. It also contains code of the Eigen
 and Boost headers; their texts are in /usr/share/doc/kstep-desktop/licenses/ (MPL-2.0.txt,
 eigen-BSD.txt, Apache-2.0.txt, BSL-1.0.txt; LGPL-2.1.txt applies to PlaneGCS under "or later").
 The library is a separate file: an ABI compatible build of it can be placed at the same path.
 OpenCascade (LGPL-2.1 with exception) is not part of this package; it is a dependency. See NOTICE.

Files: usr/lib/kstep-desktop/lib/app/libskiko-linux-x64.so
Copyright: JetBrains s.r.o. (Skiko); the Skia authors
License: Apache-2.0
Comment: This notice is not complete. libskiko statically links Skia and third-party libraries whose
 licence notices are not included yet (ADR-0243). The package must not be distributed in this state.
HDR
  for i in $(printf '%s\n' "${JAR_ROW[@]}" | sort -un); do
    echo
    label="Files:"
    for ((k = 0; k < ${#JARS[@]}; k++)); do
      [ "${JAR_ROW[$k]}" = "$i" ] || continue
      printf '%s usr/lib/kstep-desktop/%s\n' "$label" "${JARS[$k]}"
      label=""
    done
    printf 'Copyright: %s\n' "${ROW_COPY[$i]}"
    printf 'License: %s\n' "${ROW_SPDX[$i]}"
    printf 'Comment: %s, %s\n' "${ROW_NAME[$i]}" "${ROW_URL[$i]}"
  done
  cat <<'LIC'

License: LGPL-2+
 This library is free software; you can redistribute it and/or modify it under the terms of the
 GNU Library General Public License as published by the Free Software Foundation; either version 2
 of the License, or (at your option) any later version.
 .
 On Debian systems, the complete text of the GNU Library General Public License version 2 can be
 found in /usr/share/common-licenses/LGPL-2.

License: Apache-2.0
 Licensed under the Apache License, Version 2.0. On Debian systems, the complete text of the
 Apache License version 2.0 can be found in /usr/share/common-licenses/Apache-2.0.
LIC
  for spdx in $(for i in $(printf '%s\n' "${JAR_ROW[@]}" | sort -un); do echo "${ROW_SPDX[$i]}"; done | grep -vxF Apache-2.0 | LC_ALL=C sort -u); do
    texts=()
    for name in $(for i in $(printf '%s\n' "${JAR_ROW[@]}" | sort -un); do
      [ "${ROW_SPDX[$i]}" != "$spdx" ] || tr ';' '\n' <<<"${ROW_FILES[$i]}"
    done | LC_ALL=C sort -u); do
      texts+=("$SRC/licenses/$name")
    done
    printf '\nLicense: %s\n' "$spdx"
    dep5_text "${texts[@]}"
  done
} >"$DOC/copyright"
chmod 0644 "$DOC/copyright"

# ---- 10. documentation -----------------------------------------------------------------------------------
install -m 0644 "$SRC/NOTICE" "$DOC/NOTICE"
for t in "$SRC"/licenses/*.txt; do install -m 0644 "$t" "$DOC/licenses/$(basename "$t")"; done
CLDATE="$(LC_ALL=C date -u -d "@$EPOCH" '+%a, %d %b %Y %H:%M:%S +0000')"
{
  echo "kstep-desktop ($VERSION) resolute; urgency=medium"
  echo
  echo "  * Experimental local build of version $VERSION (ADR-0243). Not a published release."
  echo
  echo " -- Irakli Betchvaia <irakli@betchvaia.de>  $CLDATE"
} | gzip -9n >"$DOC/changelog.gz"
chmod 0644 "$DOC/changelog.gz"
# The OCCT bridge resolves libTK*.so.7.9 through the distribution's multiarch directory on purpose (ADR-0102).
# libskiko (upstream binary of JetBrains) links Skia and with it expat, freetype, libjpeg and zlib statically, and
# lintian reports that as an error. It cannot be rebuilt here (ADR-0243). The four lines name this one file only: the
# same tag for a bridge, or for a further library inside libskiko, still fails the check.
cat >"$PKG/usr/share/lintian/overrides/kstep-desktop" <<'OVR'
kstep-desktop: custom-library-search-path *
# Skia is statically linked into libskiko (ADR-0243).
kstep-desktop: embedded-library expat [usr/lib/kstep-desktop/lib/app/libskiko-linux-x64.so]
kstep-desktop: embedded-library freetype [usr/lib/kstep-desktop/lib/app/libskiko-linux-x64.so]
kstep-desktop: embedded-library libjpeg [usr/lib/kstep-desktop/lib/app/libskiko-linux-x64.so]
kstep-desktop: embedded-library zlib [usr/lib/kstep-desktop/lib/app/libskiko-linux-x64.so]
OVR
chmod 0644 "$PKG/usr/share/lintian/overrides/kstep-desktop"

# ---- 11. control -----------------------------------------------------------------------------------------
DEPENDS="$(grep -vE '^[[:space:]]*(#|$)' "$HERE/desktop-deb-depends.txt" | paste -sd, - | sed 's/,/, /g')"
[ -n "$DEPENDS" ] || fail "desktop-deb-depends.txt is empty"
find "$PKG" -type d -exec chmod 0755 {} +
chmod -R go-w "$PKG"
INSTALLED="$(cd "$PKG" && du -sk usr | cut -f1)"
cat >"$PKG/DEBIAN/control" <<CTL
Package: kstep-desktop
Version: $VERSION
Architecture: amd64
Maintainer: Irakli Betchvaia <irakli@betchvaia.de>
Installed-Size: $INSTALLED
Depends: $DEPENDS
Recommends: libsecret-tools
Section: science
Priority: optional
Homepage: https://kstep.dev
Description: STEP (ISO 10303) as a Kotlin DSL, desktop application
 Write kSTEP scripts and Markdown notes, preview the geometry, export and
 import STEP.
 .
 OpenCascade (OCCT 7.9) and OpenJDK 21 are not part of this package; they are
 installed from the distribution as dependencies.
 Built for Ubuntu 26.04 (amd64) only.
CTL
chmod 0644 "$PKG/DEBIAN/control"
(cd "$PKG" && find usr -type f -print0 | LC_ALL=C sort -z | xargs -0 md5sum) >"$PKG/DEBIAN/md5sums"
chmod 0644 "$PKG/DEBIAN/md5sums"

# ---- 12. normalise times and build; the package appears in <out-dir> only when it is complete -------------
find "$PKG" -exec touch -h -d "@$EPOCH" {} +
DEB_TMP="$TMP/out.deb"
SOURCE_DATE_EPOCH="$EPOCH" dpkg-deb --root-owner-group -Zxz --build "$PKG" "$DEB_TMP" >/dev/null
DEST="$OUT/kstep-desktop_${VERSION}_amd64.deb"
mv -f "$DEB_TMP" "$DEST"
echo "$DEST"
