# Foxy: one VPN app for every server you have

![Foxy for Android, connected to a server in Frankfurt, next to the server list](docs/images/android-hero.png)

Got a link, a QR code or a subscription from your VPN provider? Add it to Foxy, check the preview and tap connect.
Foxy is a free, open-source VPN client for Android that speaks 23 protocols, so you don't need a different app for
each kind of server.

**[Download the latest APK](https://github.com/foxynetapp/android/releases/latest)** · Android 8.0 or newer ·
[Which file do I need?](#install)

> Foxy is an app, not a VPN service. It doesn't include or sell servers: you bring a server or a subscription from
> any provider, or your own.

## Why Foxy

- **One app instead of five.** VLESS with REALITY, Hysteria2, WireGuard, AmneziaWG, OpenVPN and IKEv2 servers live in
  the same list.
- **You see everything on one screen.** Connection, speed, ping, IP and DNS, with a globe that shows where you exit.
- **It tells you what you're adding.** Foxy shows a preview first and imports nothing until you confirm.
- **Private by default.** No ads, no accounts, no telemetry. The code is open under GPL-3.0.

## Add a server in seconds

![Three steps: choose how to add, check the preview, connect](docs/images/android-add.png)

Paste a link, scan a QR code, open a config file, add a subscription URL, sign in to your provider, or receive a server
from another device on the same Wi-Fi with an 8-digit code. Subscriptions refresh by themselves and show how much data
and time you have left.

## 23 protocols

![All 23 protocols next to Foxy's protocol picker](docs/images/android-protocols.png)

| Kind | Protocols |
|---|---|
| Proxy | VLESS (REALITY, XHTTP…), VMess, Trojan, Shadowsocks, Hysteria, Hysteria2, TUIC, AnyTLS, Snell, NaiveProxy, SOCKS, HTTP, SSH, MASQUE (WARP) |
| VPN | WireGuard, AmneziaWG, OpenVPN, OpenConnect, Tailscale, Tailcat, IKEv2, L2TP/IPsec, SSTP |

PPTP configs import and share but don't connect, because Android doesn't give apps raw GRE sockets.

## Made for everyday use and for tinkering

![Foxy in the dark theme, the light theme and Persian](docs/images/android-themes.png)

- **Per-app routing:** choose which apps use the VPN and which don't.
- **Routing rules:** send a domain, IP range, country or app through the proxy, directly, or block it.
- **DNS your way:** plain, DoH or DoT, plus an IPv6 policy.
- **Latency and speed tests:** find the fastest server, then sort and filter the list.
- **Android built in:** always-on VPN, a Quick Settings tile, a home-screen widget and a LAN proxy for your other
  devices.
- **Share servers:** QR codes, links and files, "Copy as" Clash, sing-box or Xray, or send to another device.
- **Every option in a native form.** No JSON editor and no hidden "advanced" mode.
- **English and Persian,** with a full right-to-left layout, dark and light themes and screen-reader labels.

## Questions

**Is Foxy free?** Yes. The app is free and open source. Your VPN provider may charge for its servers.

**Does Foxy come with servers?** No. You add your own server or a subscription from any provider.

**Which links and files can I import?** Share links, Base64 link lists, Xray JSON, SIP008, `.conf`, `.ovpn` and
[USUB](https://github.com/foxynetapp/usub) subscriptions.

**Can I use VLESS REALITY and WireGuard in the same app?** Yes. Both kinds of server sit in one list, and you switch
between them with a tap.

**Is there a version for my computer?** Yes, for [Windows and Linux](https://github.com/foxynetapp/desktop).

**Something doesn't connect. What do I do?** Pull up "Have a problem?" on the main screen and export the logs. Keys,
passwords and server addresses are redacted. Then [open an issue](https://github.com/foxynetapp/android/issues).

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

## For developers

Foxy is a thin native shell (Kotlin, Jetpack Compose) around [foxy-core](https://github.com/foxynetapp/core), a pure
Rust core that owns the data model, parsing, settings, config generation and the connection state machine. The engines
(Xray-core, sing-box, amneziawg-go, strongSwan) run in-process inside Android's `VpnService`.

### Build from source

```sh
mkdir foxy && cd foxy
git clone https://github.com/foxynetapp/core
git clone https://github.com/foxynetapp/android
cd android
./gradlew :app:assembleDebug
```

You need JDK 21, the Android SDK with NDK 30.0.16248370, Rust with the Android targets and `cargo-ndk`, and Go.
See [docs/building.md](docs/building.md).

### Documentation

| | |
|---|---|
| [docs/architecture.md](docs/architecture.md) | Design philosophy, how the app is put together, the VPN service and the engines |
| [docs/building.md](docs/building.md) | Toolchain, the build pipeline, native engines, signing, CI and releases |
| [CONTRIBUTING.md](CONTRIBUTING.md) | How to contribute |

### USUB for providers

Foxy speaks [USUB](https://github.com/foxynetapp/usub), an open subscription standard with typed per-protocol
configs, account info, signing, login and provider notices. If you run a VPN service, publishing USUB makes your
subscriptions import cleanly into Foxy and any other client that implements it.

## Licence

GPL-3.0. See [LICENSE](LICENSE). Third-party components and their licences are listed in the app under
Settings → About → Third-party notices, and in `app/src/main/assets/notices.txt`.
