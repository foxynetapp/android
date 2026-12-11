#!/usr/bin/env bash
# Renders flag-icons (MIT, https://github.com/lipis/flag-icons) 4x3 SVGs to 96x72 lossless WebP assets:
# tools/gen-flags.sh <flag-icons>/flags/4x3   (needs ImageMagick with librsvg)
set -euo pipefail
src=$1
out=$(dirname "$0")/../app/src/main/assets/flags
mkdir -p "$out"
for f in "$src"/*.svg; do
  magick -background none -density 96 "$f" -resize '96x72!' -define webp:lossless=true "$out/$(basename "${f%.svg}").webp"
done
# our overrides (third_party/flag-overrides, any aspect): fit the height, centre-crop to 4:3
for f in "$(dirname "$0")"/../third_party/flag-overrides/*.svg; do
  magick -background none -density 96 "$f" -resize 'x72' -gravity center -crop 96x72+0+0 +repage -define webp:lossless=true "$out/$(basename "${f%.svg}").webp"
done
