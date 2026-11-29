#!/usr/bin/env bash
# Build the Debian package kstep_<version>_amd64.deb (ADR-0102) from the verified linux-x86-64 native archive.
# Usage: build-deb.sh <native-zip> <version> <out-dir>
# Env:   SOURCE_DATE_EPOCH (optional, digits only; makes the build reproducible)
# Exit:  0 ok (prints the .deb path), 1 archive violation, 2 usage or tool error.
# The archive is validated (names, whitelist, no symlinks, no duplicates) BEFORE anything is extracted,
# so the negative checks run without dpkg-deb (also on macOS). Nothing is executed from the archive.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
usage_err() { echo "::error::build-deb: $*" >&2; exit 2; }
fail() { echo "::error::build-deb: $*" >&2; exit 1; }

[ "$#" -eq 3 ] || usage_err "usage: build-deb.sh <native-zip> <version> <out-dir>"
ZIP="$1"
VERSION="$2"
OUT="$3"

VRE='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
[[ "$VERSION" =~ $VRE ]] || usage_err "invalid version"
[ "$(basename "$ZIP")" = "kstep-$VERSION-linux-x86-64-native.zip" ] \
  || usage_err "the archive must be named kstep-$VERSION-linux-x86-64-native.zip"
[ -f "$ZIP" ] || usage_err "$ZIP not found"
[ -d "$OUT" ] || usage_err "$OUT is not a directory"
if [ -n "${SOURCE_DATE_EPOCH:-}" ]; then
  [[ "$SOURCE_DATE_EPOCH" =~ ^[0-9]+$ ]] || usage_err "SOURCE_DATE_EPOCH must be digits only"
fi
command -v unzip >/dev/null 2>&1 || usage_err "unzip not available"

ROOT="kstep-$VERSION-linux-x86-64-native"
PLAT="lib/native/linux-x86-64"

# ---- 1. validate the archive listing before extracting anything ---------------------------------------
LIST="$(unzip -Z1 "$ZIP")" || fail "cannot read $ZIP"
[ -n "$LIST" ] || fail "empty archive"
DUPES="$(printf '%s\n' "$LIST" | sort | uniq -d)"
[ -z "$DUPES" ] || fail "duplicate entries: $DUPES"
SYMS="$(unzip -Z "$ZIP" | grep -E '^l' || true)"
[ -z "$SYMS" ] || fail "symlink entries are not allowed: $SYMS"

ALLOWED_RE="^($PLAT/libkstep_(occt|planegcs)_bridge\\.so|lib/[A-Za-z0-9._+-]+\\.jar|bin/kstep|NATIVE-README\\.txt|LICENSE|NOTICE)\$"
DIRS_RE="^(bin|lib|lib/native|$PLAT)/\$"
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
done <<< "$LIST"

has() { printf '%s\n' "$LIST" | grep -qxF -- "$ROOT/$1"; }
for need in "bin/kstep" "lib/kstep-cli-$VERSION.jar" "$PLAT/libkstep_occt_bridge.so" "$PLAT/libkstep_planegcs_bridge.so" \
  "NATIVE-README.txt" "LICENSE" "NOTICE"; do
  has "$need" || fail "missing $ROOT/$need"
done

# ---- 2. extract and inspect --------------------------------------------------------------------------
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
unzip -q "$ZIP" -d "$TMP/x"
SRC="$TMP/x/$ROOT"
grep -qF '!= "linux-x86-64"' "$SRC/bin/kstep" || fail "bin/kstep was not generated for linux-x86-64"
for so in libkstep_occt_bridge.so libkstep_planegcs_bridge.so; do
  f="$SRC/$PLAT/$so"
  [ "$(od -An -tx1 -N4 "$f" | tr -d ' \n')" = "7f454c46" ] || fail "$so is not an ELF file"
  [ "$(od -An -tx1 -j18 -N2 "$f" | tr -d ' \n')" = "3e00" ] || fail "$so is not built for x86-64 (e_machine)"
done

# ---- 3. tools needed for the build itself (Linux / the CI container) -----------------------------------
for t in dpkg-deb md5sum gzip du touch; do
  command -v "$t" >/dev/null 2>&1 || usage_err "$t not available (run on Debian/Ubuntu)"
done
if command -v sha256sum >/dev/null 2>&1; then :; elif command -v shasum >/dev/null 2>&1; then :; else
  usage_err "neither sha256sum nor shasum found"
fi
EPOCH="${SOURCE_DATE_EPOCH:-$(date +%s)}"

# ---- 4. staging tree -----------------------------------------------------------------------------------
PKG="$TMP/root"
LIBDIR="$PKG/usr/lib/kstep"
DOC="$PKG/usr/share/doc/kstep"
mkdir -p "$LIBDIR/bin" "$LIBDIR/lib/native/linux-x86-64" "$PKG/usr/bin" "$DOC" "$PKG/DEBIAN"
install -m 0755 "$SRC/bin/kstep" "$LIBDIR/bin/kstep"
for j in "$SRC"/lib/*.jar; do install -m 0644 "$j" "$LIBDIR/lib/$(basename "$j")"; done
for so in libkstep_occt_bridge.so libkstep_planegcs_bridge.so; do
  install -m 0644 "$SRC/$PLAT/$so" "$LIBDIR/$PLAT/$so"
  # lintian: unstripped-binary-or-object. Strip real ELF files only (the unit-test stubs are not ELF).
  if [ "$(head -c4 "$LIBDIR/$PLAT/$so" | od -An -tx1 | tr -d ' \n')" = "7f454c46" ]; then
    STRIP_BIN="${STRIP:-strip}"   # STRIP lets a cross-architecture test override the tool
    command -v "$STRIP_BIN" >/dev/null 2>&1 || { echo "error: $STRIP_BIN (binutils) is required" >&2; exit 1; }
    "$STRIP_BIN" --strip-unneeded "$LIBDIR/$PLAT/$so"
  fi
done
mkdir -p "$PKG/usr/share/lintian/overrides"
# The OCCT bridge resolves libTK*.so.7.9 through the distribution's multiarch directory on purpose (ADR-0102).
cat > "$PKG/usr/share/lintian/overrides/kstep" <<'OVR'
kstep: custom-library-search-path *
OVR
chmod 0644 "$PKG/usr/share/lintian/overrides/kstep"
ln -s ../lib/kstep/bin/kstep "$PKG/usr/bin/kstep"
install -m 0644 "$SRC/NOTICE" "$DOC/NOTICE"

{
  cat <<'HDR'
Format: https://www.debian.org/doc/packaging-manuals/copyright-format/1.0/
Upstream-Name: kSTEP
Upstream-Contact: Irakli Betchvaia <irakli@betchvaia.de>
Source: https://github.com/kstep-lang/kSTEP

Files: *
Copyright: 2026 Irakli Betchvaia
License: Apache-2.0

Files: usr/lib/kstep/lib/native/linux-x86-64/libkstep_planegcs_bridge.so
Copyright: 2011 Konstantinos Poulios and other FreeCAD contributors (solver core)
 2023 Miroslav Sery, Salusoft89 (WASM packaging and patches)
License: LGPL-2+
Comment: Compiled from the vendored PlaneGCS sources (Salusoft89/planegcs 1.2.0, commit
 ee9b156da9827a91a56a888a53520f63d5cffaa6) under kstep-constraints/src/main/cpp/third_party/planegcs/
 in the kSTEP source repository, which is the corresponding source. See NOTICE.
 OpenCascade (LGPL-2.1 with exception) is not part of this package; it is a dependency.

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
HDR
} > "$DOC/copyright"
chmod 0644 "$DOC/copyright"

CLDATE="$(LC_ALL=C date -u -d "@$EPOCH" '+%a, %d %b %Y %H:%M:%S +0000')"
{
  echo "kstep ($VERSION) resolute; urgency=medium"
  echo
  echo "  * Release $VERSION. See https://github.com/kstep-lang/kSTEP/releases/tag/v$VERSION"
  echo
  echo " -- Irakli Betchvaia <irakli@betchvaia.de>  $CLDATE"
} | gzip -9n > "$DOC/changelog.gz"
chmod 0644 "$DOC/changelog.gz"

# ---- 5. control ----------------------------------------------------------------------------------------
DEPENDS="$(grep -vE '^[[:space:]]*(#|$)' "$HERE/deb-depends.txt" | paste -sd, - | sed 's/,/, /g')"
[ -n "$DEPENDS" ] || fail "deb-depends.txt is empty"
find "$PKG" -type d -exec chmod 0755 {} +
chmod -R go-w "$PKG"
INSTALLED="$(cd "$PKG" && du -sk usr | cut -f1)"
cat > "$PKG/DEBIAN/control" <<CTL
Package: kstep
Version: $VERSION
Architecture: amd64
Maintainer: Irakli Betchvaia <irakli@betchvaia.de>
Installed-Size: $INSTALLED
Depends: $DEPENDS
Section: science
Priority: optional
Homepage: https://kstep.dev
Description: STEP (ISO 10303) as a Kotlin DSL, command line tool
 kSTEP models STEP data (AP242 product structure, geometry, sketches and
 constraints) as a typed Kotlin DSL and exports it.
 .
 OpenCascade (OCCT 7.9) and the Java runtime (JDK 21 or newer) are not part
 of this package; they are installed from the distribution as dependencies.
 Built for Ubuntu 26.04 (amd64) only.
CTL
chmod 0644 "$PKG/DEBIAN/control"
(cd "$PKG" && find usr -type f -print0 | LC_ALL=C sort -z | xargs -0 md5sum) > "$PKG/DEBIAN/md5sums"
chmod 0644 "$PKG/DEBIAN/md5sums"

# ---- 6. normalise times and build ----------------------------------------------------------------------
find "$PKG" -exec touch -h -d "@$EPOCH" {} +
DEB_TMP="$TMP/out.deb"
SOURCE_DATE_EPOCH="$EPOCH" dpkg-deb --root-owner-group -Zxz --build "$PKG" "$DEB_TMP" >/dev/null
DEST="$OUT/kstep_${VERSION}_amd64.deb"
mv -f "$DEB_TMP" "$DEST"
echo "$DEST"
