#!/usr/bin/env bash
# Play's 16 KB page-size check for an APK: every .so has LOAD segments aligned to >= 16 KB,
# and the zip stores them 16 KB aligned (zipalign -P 16). Usage: tools/check-16kb.sh <apk>
set -euo pipefail
apk=$1
sdk=${ANDROID_HOME:?set ANDROID_HOME}
ndk=${NDK_VERSION:-30.0.16248370}
readelf=$(ls "$sdk"/ndk/$ndk/toolchains/llvm/prebuilt/*/bin/llvm-readelf* | head -1)
zipalign=$(ls "$sdk"/build-tools/*/zipalign* | tail -1)
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
unzip -q -o "$apk" -d "$tmp" >/dev/null
fail=0
for so in "$tmp"/lib/*/*.so; do
  min=$("$readelf" -lW "$so" | awk '$1=="LOAD"{print $NF}' | sort -u | head -1)
  if (( min < 0x4000 )); then echo "FAIL $so align $min"; fail=1; else echo "ok   ${so#$tmp/} align $min"; fi
done
"$zipalign" -c -P 16 -v 4 "$apk" | tail -1
exit $fail
