# Building

## Prerequisites

| Tool | Version | Used for |
|---|---|---|
| JDK | 17+ (CI uses 21) | Gradle, Android Gradle Plugin 9.5 |
| Android SDK | compileSdk 37, build-tools | the app |
| Android NDK | **30.0.16248370** (`ndkVersion` in `app/build.gradle.kts`) | Rust, Go (cgo) and strongSwan native code |
| Rust | stable, targets `aarch64-linux-android`, `x86_64-linux-android` | foxy-core (`libfoxy.so`) |
| [cargo-ndk](https://github.com/bbqsrc/cargo-ndk) | latest | cross-compiling core |
| Go | any recent; the build pins `GOTOOLCHAIN=go1.27.4` | `libfoxyengines.so` |
| vcpkg, gpg, curl, bzip2 | | optional: IKEv2 / L2TP engine |

## Source layout

The app builds [foxy-core](https://github.com/foxynetapp/core) from source. By default it expects a checkout
next to this repository:

```
foxy/
  core/       git clone https://github.com/foxynetapp/core
  android/    git clone https://github.com/foxynetapp/android
```

To put core elsewhere, set `foxy.core` (relative to this repository or absolute) in `gradle.properties`,
`~/.gradle/gradle.properties` or on the command line: `./gradlew -Pfoxy.core=/path/to/core …`.

Use the core release that matches the app. The `CORE_REF` in `.github/workflows/*.yml` is the one CI builds
against.

## local.properties

Machine-local paths (git-ignored):

```properties
sdk.dir=/path/to/Android/sdk
# optional: the Go launcher, if `go` isn't on PATH
foxy.go=/path/to/go
# optional: your own geoip.dat + geosite.dat folder, instead of Xray-core's (engines/geo/fetch.sh)
foxy.geo=/path/to/geo
```

## Build

```sh
./gradlew :app:assembleDebug          # debug APK: app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest      # JVM unit tests
./gradlew :app:assembleRelease -Pfoxy.apks   # per-ABI + universal release APKs
./gradlew :app:bundleRelease          # Play App Bundle (no -Pfoxy.apks: AGP builds no AAB with ABI splits)
```

### What Gradle does

`app/build.gradle.kts` wires three custom tasks into every variant:

| Task | Does | Output |
|---|---|---|
| `cargoNdk` | `cargo ndk -t arm64-v8a -t x86_64 --platform 26 build -p foxy-ffi --release` in the core checkout, linked with 16 KB pages | `build/rust/jniLibs/<abi>/libfoxy.so` |
| `uniffiBindgen` | runs core's `uniffi-bindgen` on the built `libfoxy.so` (library mode) | `build/generated/uniffi/` → Kotlin sources (`uniffi.foxy`) |
| `goEngines` | `go build -buildmode=c-shared -trimpath` of `engines/go` per ABI with the NDK's clang, tags `with_quic,with_gvisor,with_utls,with_wireguard,with_openvpn,with_openconnect,with_tailscale,with_naive_outbound` | `build/go/jniLibs/<abi>/libfoxyengines.so` |

All three are incremental: they rerun only when their inputs (core's sources, the Go module) change.

The default geo files are packaged when present (see [Geo files](#geo-files)). The IKEv2 / L2TP engine is
packaged when present, with a Gradle warning when missing:

- `engines/ike/out/<abi>/`: IKEv2 and L2TP/IPsec. Without it, those protocols fail to connect.

ABIs: `arm64-v8a` and `x86_64`. minSdk 26, targetSdk 36.

### IKEv2 / L2TP engine

```sh
export ANDROID_NDK_HOME=/path/to/sdk/ndk/30.0.16248370
export VCPKG_ROOT=/path/to/vcpkg
./engines/ike/build.sh
```

It installs OpenSSL with vcpkg (manifest `engines/ike/vcpkg.json`, one install root per ABI) and downloads
strongSwan 6.1.0 from download.strongswan.org. The tarball's signature is checked against
`engines/ike/strongswan-release-key.asc` (fingerprint `948F 158A 4E76 A27B F3D0 7532 DF42 C170 B34D BA77`).
Then `ndk-build` builds `libstrongswan`, `libcharon`, `libipsec` and Foxy's glue (`engines/ike/jni/foxy`) into
`engines/ike/out/`.

### Geo files

```sh
./engines/geo/fetch.sh
```

Stages Xray-core's own default `geoip.dat` and `geosite.dat` in `engines/geo/out/`. They're taken from the
Xray-core release zip that matches the engine version in `engines/go/go.mod` (v26.11.9), pinned by SHA-256.
The data comes from [XTLS/Xray-rules-dat](https://github.com/XTLS/Xray-rules-dat): GeoIP based on IPinfo Lite
(CC BY-SA 4.0), GeoSite based on v2fly/domain-list-community. Gradle bundles them as `assets/geo/`; the app
registers them with core on first start. Without them, routing rules that use `geoip:` / `geosite:` need geo
files from a provider's subscription.

To update: bump `version` and `sha256` in the script (the `SHA2-256` line of the release's
`Xray-linux-64.zip.dgst`).

## Signing

Release builds are signed with the key in `keystore.properties` (git-ignored). Copy
`keystore.properties.example` and fill it in:

```properties
storeFile=../upload.jks
storePassword=…
keyAlias=upload
keyPassword=…
```

Without it, release builds are unsigned and won't install.

## Tools

| Script | Use |
|---|---|
| `tools/check-16kb.sh <apk>` | Verifies every `.so` has 16 KB-aligned LOAD segments and is stored 16 KB-aligned (Play requirement). Needs `ANDROID_HOME`. |
| `tools/gen_notices.py` | Regenerates `assets/notices.txt` from the Rust crates, Go modules, Android libraries and bundled assets actually linked. Run after a debug build and the IKE build. `FOXY_CORE` overrides the core path. |
| `tools/gen-flags.sh <flag-icons>/flags/4x3` | Renders flag-icons SVGs to 96×72 lossless WebP (ImageMagick + librsvg). |
| `tools/globe-gen` | `cargo run --release -- app/src/main/assets/globe.bin`: the globe's dots from OpenStreetMap country borders. |

## Versioning

`foxy.version` in `gradle.properties` is `major.minor.patch`. `versionName` is that string, and `versionCode`
is `major*10000 + minor*100 + patch`. Release tags are `v<foxy.version>[-pre]` (for example `v0.1.0-beta`). The
release workflow refuses a tag that doesn't match.

## Continuous integration

`.github/workflows/ci.yml` runs on pushes to `main` and manual dispatch (with an optional core ref); pull requests
and other branches don't build. Tags run `release.yml`:

1. Check out this repository and foxy-core (`CORE_REF`) side by side.
2. Set up JDK 21, the NDK, Rust with the Android targets, cargo-ndk and Go (`.github/actions/toolchain`).
3. Fetch the default geo files.
4. `./gradlew :app:assembleDebug :app:testDebugUnitTest`, and upload the debug APK as an artifact.

PR builds skip the IKE engine.

`.github/workflows/release.yml` runs on a `v*` tag:

1. The same toolchain, plus the signing key from repository secrets.
2. Builds the IKE engine (fresh vcpkg clone) and fetches the default geo files. It fails if either is missing.
3. Checks the tag against `foxy.version`.
4. Builds the per-ABI and universal APKs and the App Bundle, and checks 16 KB alignment.
5. Publishes a GitHub release (a pre-release for tags with `-`) with the APKs, the AAB and `SHA256SUMS`, each with a
   readable label on the release page ("Foxy 1.2.0 – Android (all devices)"); the file names don't change.

Repository secrets for releases:

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | `base64 -w0 upload.jks` |
| `KEYSTORE_PASSWORD` | the keystore password |
| `KEY_ALIAS` | the key alias |
| `KEY_PASSWORD` | the key password |

The core tag in `CORE_REF` must exist on github.com/foxynetapp/core before an app tag is pushed.
