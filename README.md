# Foxy for Android

**Foxy** is an open-source, provider-neutral, multi-protocol VPN client. One app, one screen, 23 protocols: from
VLESS/REALITY and Hysteria2 to WireGuard, AmneziaWG, OpenVPN and IKEv2.

The app is a thin native shell (Kotlin, Jetpack Compose) around [foxy-core](https://github.com/foxynetapp/core),
a pure Rust core that owns the data model, parsing, settings, config generation and the connection state
machine. The engines (Xray-core, sing-box, amneziawg-go, strongSwan) run in-process inside Android's
`VpnService`.

> Status: **1.1.0**.

## Features

- **Protocols**: VLESS (REALITY, XHTTP…), VMess, Trojan, Shadowsocks, Hysteria, Hysteria2, TUIC, AnyTLS, Snell,
  NaiveProxy, SOCKS, HTTP, SSH, WireGuard, AmneziaWG, OpenVPN, OpenConnect, MASQUE (WARP), Tailscale,
  Tailcat, IKEv2, L2TP/IPsec and SSTP. PPTP configs import and share but don't connect, because Android doesn't
  give apps raw GRE sockets.
- **Add anything**: paste or share text to Foxy, scan a QR code, add a subscription URL, sign in to a provider
  (USUB login), or receive a server from another device on the same Wi-Fi with an 8-digit code.
- **Subscriptions**: share-link lists, Base64, Xray JSON, SIP008 and [USUB](https://github.com/foxynetapp/usub),
  with auto-refresh, usage and expiry, provider notices and logos.
- **Every setting, natively**: each protocol has a full native editor. No JSON editors, no hidden "advanced"
  mode.
- **Routing**: domain / IP / geo / app rules, custom DNS (plain, DoH, DoT), IPv6 policy, per-app routing
  (include or exclude apps).
- **Latency and speed test**: TCP or real-delay latency per server, sorting and filtering, and a built-in speed
  test.
- **Share**: QR codes (multi-part when large), share links, native files, Foxy links, "Copy as" Clash / sing-box
  / Xray, or send to another device.
- **Android integration**: always-on VPN, Quick Settings tile, home-screen widget, LAN proxy so other devices
  can use the tunnel, notification controls.
- **Dark and light themes**, right-to-left layout (Persian included), large touch targets, screen-reader labels.
- **No telemetry, no ads, no accounts.**

## Install

Download the APK for your device from [Releases](https://github.com/foxynetapp/android/releases):

| Shown as | File | For |
|---|---|---|
| Android (most phones, arm64) | `foxy-v<version>-arm64-v8a.apk` | Almost every phone and tablet from the last decade |
| Android (x86_64: emulators, Chromebooks) | `foxy-v<version>-x86_64.apk` | Emulators, Chromebooks, x86 tablets |
| Android (all devices) | `foxy-v<version>-universal.apk` | Either (bigger) |

Requirements: Android 8.0 (API 26) or newer. Open the APK and allow installs from your browser or file manager
when Android asks. Each release lists SHA-256 checksums in `SHA256SUMS`.

## Use

1. **Add a server.** Tap **+** and choose how: paste a link or config, scan a QR code, add a subscription URL,
   sign in to your provider, or receive from another device. Foxy shows a preview first. Nothing is imported
   until you confirm.
2. **Pick a server.** Tap the server card to open the list. Test latency for the whole group, or swipe a row
   left to test one server and right to share it. The pencil button opens a server's editor.
3. **Connect.** Tap the power button. The first time, Android asks you to allow Foxy's VPN connection. Green
   means connected.
4. **Tune it.** Settings covers DNS, routing rules, IPv6, per-app routing, the LAN proxy, latency method, theme
   and language.

Tips:

- **Always-on VPN**: Android Settings → Network → VPN → Foxy → Always-on. Foxy reconnects to the last server.
- **Quick Settings tile** and **widget**: add them from the tile editor or the home-screen widget picker.
- **Logs**: pull up "Have a problem?" on the main screen → View logs / Export logs. Every line the app writes,
  across sessions; credentials, keys and server hosts are redacted in the viewer and the export.

## Build from source

```sh
mkdir foxy && cd foxy
git clone https://github.com/foxynetapp/core
git clone https://github.com/foxynetapp/android
cd android
./gradlew :app:assembleDebug
```

You need JDK 21, the Android SDK with NDK 30.0.16248370, Rust with the Android targets and `cargo-ndk`, and Go.
See [docs/building.md](docs/building.md).

## Documentation

| | |
|---|---|
| [docs/architecture.md](docs/architecture.md) | Design philosophy, how the app is put together, the VPN service and the engines |
| [docs/building.md](docs/building.md) | Toolchain, the build pipeline, native engines, signing, CI and releases |
| [CONTRIBUTING.md](CONTRIBUTING.md) | How to contribute |

## For developers and providers: USUB

Foxy speaks [USUB](https://github.com/foxynetapp/usub), an open subscription standard with typed per-protocol
configs, account info, signing, login and provider notices. If you run a VPN service, publishing USUB makes your
subscriptions import cleanly into Foxy and any other client that implements it.

## Licence

GPL-3.0. See [LICENSE](LICENSE). Third-party components and their licences are listed in the app under
Settings → About → Third-party notices, and in `app/src/main/assets/notices.txt`.
