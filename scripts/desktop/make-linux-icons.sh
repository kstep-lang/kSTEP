#!/usr/bin/env bash
# Regenerates kstep-desktop/packaging/linux/icons/{48,128,256}.png from kstep-logo.svg (ADR-0243). The result is
# committed, so the build itself needs neither rsvg-convert nor magick. The logo sits on a white rounded square with a
# 6 % margin, so that its dark lettering stays readable on a dark dock. No time stamps or other metadata are written.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PKG="$HERE/../../kstep-desktop/packaging"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
for t in rsvg-convert magick; do command -v "$t" >/dev/null || { echo "::error::$t is required" >&2; exit 2; }; done
rsvg-convert -w 760 -h 760 -a "$PKG/kstep-logo.svg" -o "$WORK/logo.png"
# 1024 px canvas, square from 6 % to 94 %.
magick -size 1024x1024 xc:none -fill white -draw "roundrectangle 61,61 962,962 170,170" "$WORK/logo.png" \
  -gravity center -geometry +0+0 -composite "$WORK/icon1024.png"
for s in 48 128 256; do
  magick "$WORK/icon1024.png" -resize "${s}x${s}" -depth 8 -strip -define png:exclude-chunks=date,time "$PKG/linux/icons/$s.png"
  echo "wrote $PKG/linux/icons/$s.png"
done
