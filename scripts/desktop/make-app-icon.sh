#!/usr/bin/env bash
# Regenerates kstep-desktop/packaging/kSTEP.icns from kstep-logo.svg (macOS only: iconutil). The result is committed,
# so the build itself needs none of rsvg-convert/magick/iconutil. Layout follows the macOS icon grid: a white
# rounded square of 824 x 824 px inside a 1024 x 1024 canvas, the logo centred at about 62 % of the canvas.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PKG="$HERE/../../kstep-desktop/packaging"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
for t in rsvg-convert magick iconutil; do command -v "$t" >/dev/null || { echo "::error::$t is required" >&2; exit 2; }; done
rsvg-convert -w 640 -h 640 -a "$PKG/kstep-logo.svg" -o "$WORK/logo.png"
magick -size 1024x1024 xc:none -fill white -draw "roundrectangle 100,100 923,923 185,185" "$WORK/logo.png" \
  -gravity center -geometry +0+0 -composite "$WORK/icon1024.png"
SET="$WORK/kSTEP.iconset"; mkdir "$SET"
for s in 16 32 128 256 512; do
  magick "$WORK/icon1024.png" -resize ${s}x${s} "$SET/icon_${s}x${s}.png"
  magick "$WORK/icon1024.png" -resize $((s*2))x$((s*2)) "$SET/icon_${s}x${s}@2x.png"
done
iconutil -c icns "$SET" -o "$PKG/kSTEP.icns"
echo "wrote $PKG/kSTEP.icns"
