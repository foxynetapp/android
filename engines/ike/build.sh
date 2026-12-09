#!/usr/bin/env bash
# libfoxyike.so + strongSwan's libstrongswan/libcharon/libipsec for arm64-v8a and x86_64 into
# engines/ike/out (Gradle packages it when present). strongSwan 6.1.0 comes from download.strongswan.org
# and its signature is checked against strongswan-release-key.asc (fingerprint 948F 158A 4E76 A27B F3D0 7532
# DF42 C170 B34D BA77). OpenSSL comes from vcpkg (this folder's manifest), one install root per ABI.
# Env: ANDROID_NDK_HOME, VCPKG_ROOT.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
v=6.1.0
: "${ANDROID_NDK_HOME:?}" "${VCPKG_ROOT:?}"
export VCPKG_DISABLE_METRICS=1
for pair in arm64-v8a:arm64-android x86_64:x64-android; do
    "$VCPKG_ROOT/vcpkg" install --x-manifest-root="$here" --x-install-root="$here/vcpkg_${pair%%:*}" --triplet="${pair##*:}"
done
if [ ! -f "$here/src/configure" ]; then
    mkdir -p "$here/dl" "$here/src"
    curl -sSfL -o "$here/dl/strongswan-$v.tar.bz2" "https://download.strongswan.org/strongswan-$v.tar.bz2"
    curl -sSfL -o "$here/dl/strongswan-$v.tar.bz2.sig" "https://download.strongswan.org/strongswan-$v.tar.bz2.sig"
    g=$(mktemp -d)
    gpg --homedir "$g" --import "$here/strongswan-release-key.asc" 2>/dev/null
    gpg --homedir "$g" --status-fd 1 --verify "$here/dl/strongswan-$v.tar.bz2.sig" "$here/dl/strongswan-$v.tar.bz2" 2>/dev/null \
        | grep -q "VALIDSIG 948F158A4E76A27BF3D07532DF42C170B34DBA77" || { echo "strongSwan signature check failed" >&2; exit 1; }
    tar -xjf "$here/dl/strongswan-$v.tar.bz2" -C "$here/src" --strip-components=1
fi
ndk_build="$ANDROID_NDK_HOME/ndk-build"
[ -f "$ndk_build.cmd" ] && ndk_build="$ndk_build.cmd"
cd "$here"
"$ndk_build" NDK_PROJECT_PATH=. NDK_LIBS_OUT=out NDK_OUT=build/obj -j8
