# Architecture

## Design philosophy

**A thin shell.** Every decision a VPN client makes lives in [foxy-core](https://github.com/foxynetapp/core), a
pure Rust library: what a link means, which setting wins, what an engine config looks like, when to retry. The
Android app only does what needs Android: Compose UI, HTTP, sockets, `VpnService`, notifications, the tile and
the widget. If logic could run the same on any platform, it belongs in core, not here.

**Every user is a power user.** Every protocol setting is a native form field, rendered from core's form schema.
There is no "advanced mode" and no JSON editor. Options Android can't act on are left out, not greyed out.

**One panel.** The whole app is a single main screen with sheets over it. There's no navigation drawer and no
tab bar. On phones the panel fills the window. At 600 dp and wider it's a centred 400 dp column with the
background full-bleed.

**Liquid glass, never nested.** Surfaces are frosted glass over the background and the globe (Haze blur), and
whatever sits on glass is flat. On phones too slow for the blur, measured over the first frames after install,
surfaces turn solid instead (`GlassBudget`).

**Green means connected.** The connected state is bright green (`#22C55E`) with a dark icon. The brand orange
only tints the background glow. It's never used for buttons.

**Accessible and international.** Every surface has dark and light themes, 48 dp touch targets and screen-reader
labels. Gestures have accessibility-action equivalents: a swipe alone would fail WCAG 2.5.7. Layout is fully
right-to-left aware, and all text comes from core's Fluent catalogs (English and Persian today), with localised
digits and dates.

**No telemetry.** The app makes only the requests the user's configuration asks for.

## Layout of the code

```
app/src/main/kotlin/net/foxynet/foxy/
  FoxyApp.kt            owns the one FoxyCore of the process (UI and VpnService share it)
  MainActivity.kt       the single activity; deep links (usub://, foxy://receive, OAuth callback) and shared text
  Log.kt                the app log: every line the process writes (see Storage)
  app/                  state and I/O around core
    AppStore.kt         screen state, commands, the due() scheduler, latency runs
    Importer.kt         the Add flow's I/O: subscription fetches, previews, logos, geo files
    Usub.kt, Login.kt   USUB account data and the OAuth login flow (system browser + PKCE)
    Latency.kt          TCP connect / real-delay probes
    SpeedTest.kt        runs core's speed-test plan with HttpURLConnection
    Receive.kt          LAN "send to a device" receiver and sender (UDP discovery + TCP)
  engine/
    Engines.kt          JNA binding to libfoxyengines.so (Xray-core, sing-box, amneziawg-go, SSTP/L2TP PPP)
    Ike.kt              JNI binding to libfoxyike.so (strongSwan IKEv2 / L2TP-IPsec)
  vpn/
    FoxyVpnService.kt   the VpnService: runs core's session machine and the engines in-process
    FoxyTileService.kt  Quick Settings tile
    FoxyWidget.kt       1x1 home-screen widget
    Geo.kt              bundled geo files: registered with core, .srs rule sets converted on demand
  ui/                   Compose screens and sheets
    FoxyRoot.kt         the panel and the sheet stack
    MainScreen.kt       globe, server card, power button, connection details, LAN proxy card
    Sheets.kt           server list (filters, sort, swipe rows), group sheet
    AddSheet.kt         paste / scan / subscription / login / receive, with live preview
    EditorSheet.kt      server editor; Form.kt renders core's FormSchema natively
    SettingsSheet.kt    core's settings form with search; AndroidExtras.kt: per-app routing, about
    ShareSheet.kt       QR, links, files, Copy as, send to a device
    LogSheet.kt, NoticesSheet.kt, Palette.kt (command palette), SpeedCard.kt, Globe.kt, …
    theme/              colours, glass recipe, fonts, glass budget
app/src/main/assets/
  flags/                country flags (WebP, from flag-icons)
  globe.bin             the globe's dots (tools/globe-gen)
  notices.txt           third-party licences shown in the app (tools/gen_notices.py)
engines/
  go/                   libfoxyengines.so source (Go, cgo c-shared)
  ike/                  libfoxyike.so: strongSwan build + Foxy's JNI glue (jni/foxy)
  geo/                  fetch.sh: Xray-core's default geoip.dat + geosite.dat (bundled as assets/geo)
third_party/
  wireguard-go/         patched sagernet/wireguard-go (see below)
  fonts/, flag-icons/   licences of bundled assets
tools/                  check-16kb.sh, gen-flags.sh, gen_notices.py, globe-gen/
```

## How the pieces talk

```
 Compose UI ──► AppStore ──► FoxyCore (Rust, libfoxy.so via UniFFI)
                   │   ▲            │ IoSpec (fetch this, probe that)
                   │   └────────────┘ report_io(result)
                   │ ConnectTarget
                   ▼
 FoxyVpnService ──► FoxySession (core's state machine) ──► Effects
                   │                                           │
                   ▼                                           ▼
   VpnService.Builder (TUN fd)            libfoxyengines.so / libfoxyike.so
```

- **Core via UniFFI.** `libfoxy.so` and its Kotlin bindings (`uniffi.foxy`) are generated at build time from
  the core checkout. Core's types cross as JSON strings, parsed with kotlinx.serialization.
- **Core does no I/O.** When core needs the network, it returns an `IoSpec`. `AppStore` performs it with
  `HttpURLConnection` and reports the result. `core.due(now)` tells the store what's due (subscription
  refreshes, token renewals, logo fetches) and when to ask again.
- **Events are invalidations.** Core's `EventListener` says "groups changed", "servers of group N changed",
  "settings changed". The store re-reads and the UI recomposes.

## The VPN service

`FoxyVpnService` runs everything in one process with the UI, so only one process opens `foxy.db`.

1. **Start**: the UI sends `ACTION_CONNECT` with a `ConnectTarget`. Android itself starts the service for
   always-on VPN, and then it connects to the last target.
2. **Plan**: core builds a typed `ConnectPlan`. The service resolves every server host outside the tunnel
   (system DNS or DoH, per settings) and fills the plan's slots.
3. **Session**: core's `FoxySession` is fed `Start(plan)` and returns effects: start engines with generated
   configs, fetch assets, probe, emit state. The service executes them and feeds back facts (up, failed,
   network changed, probe results). Timers are core's `next_wake`. Core never reads the clock.
4. **TUN**: engines ask for the TUN through a callback (`openTun` with JSON options: addresses, routes, DNS, MTU,
   per-app rules). The service builds it with `VpnService.Builder` and hands the fd back. Engine sockets are
   excluded from the tunnel through the `protect` callback.
5. **Network changes**: the default network is tracked with `ConnectivityManager`. Engines are told the
   underlying network, and the session decides whether to restart.
6. **Stop**: engines stop, the TUN closes. With always-on, the notification has no disconnect action.

### Engines

| Library | What | Built from |
|---|---|---|
| `libfoxy.so` | foxy-core + UniFFI | the core checkout, `cargo ndk` |
| `libfoxyengines.so` | Xray-core, sing-box, amneziawg-go in one Go runtime; SSTP and L2TP PPP; the L3 bridge | `engines/go`, `go build -buildmode=c-shared` |
| `libfoxyike.so` + `libstrongswan.so`, `libcharon.so`, `libipsec.so` | IKEv2 and L2TP/IPsec (userspace IPsec over the TUN) | strongSwan 6.1.0 + OpenSSL (vcpkg), `engines/ike/build.sh` |

`libfoxyengines.so` exposes a small C ABI (`engine_start(kind, cfg)`, `engine_stop`, `engine_probe`,
`engine_measure`, …), called from Kotlin through JNA. One Go runtime hosts every engine, so sing-box and Xray can
run side by side, for example as a sing-box TUN front router with Xray behind it.

**L3 tunnels with routing rules**: Android has one VPN interface, so an L3 engine (WireGuard, AmneziaWG,
OpenVPN, IKE…) runs on a userspace netstack (the L3 bridge) exposed as a password-protected local SOCKS5 proxy.
The front router (sing-box or Xray) owns the TUN and sends each flow to the bridge, directly out, or to a reject.

**wireguard-go patch**: `third_party/wireguard-go` is sagernet/wireguard-go
`v0.0.8-0.20261126003404-5825d8004736` (MIT) with one change in `conn/bind_std.go` `openStd`: once the IPv4
socket is open, an IPv6 socket that fails with *any* error is skipped (upstream only skips `EAFNOSUPPORT`).
WireGuard then keeps working on networks where IPv6 can't bind. It's wired in by a `replace` in
`engines/go/go.mod`.

### Latency

Proxies use TCP connect or real delay: an HTTP request through a throw-away engine instance
(`engine_measure`). Android gives apps no unprivileged ICMP for proxies, so ICMP isn't offered there. IKE and
L2TP servers, which have no proxy to go through and no TCP port, use ICMP: one echo over an unprivileged ping
socket bound to the physical network.

## Storage

- `foxy.db` (core's SQLite) in the app's files directory: groups, servers, subscriptions, settings.
- The engines' asset folder: content-addressed geo files and rule sets (`<sha256>.dat`, `<sha256>.srs`). Unused
  ones are pruned.
- The app log (`logs/foxy.log` and the previous `logs/foxy.log.1`, rotated at 4 MB each) in the app's files
  directory, from process start and across sessions (a connect writes a `session start` line). It takes every
  line the process writes: Kotlin through `Log`; the engines' (Go), core's (Rust) and native stdout/stderr through
  a pipe on fds 1-2; the process's own logcat (strongSwan, the framework); latency probes at warning level
  (sing-box lines tagged with their server); a Go crash (`logs/go-crash.txt`, read back at the next start), an
  uncaught exception, and why earlier processes ended (ApplicationExitInfo). Each line:
  `<UTC stamp> <LEVEL> [<source>] <text>`. The viewer and Export logs read both files and redact every line with
  core's `redact_log`; nothing leaves the device unless the user exports it.
- Android-only preferences (per-app routing, always-on state, glass budget, geo registration) in
  `SharedPreferences`.

Nothing leaves the device except requests the user's configuration makes.

## Permissions

| Permission | Why |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | Tunnels, subscriptions, tracking the default network |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SYSTEM_EXEMPTED` | The VPN service's notification |
| `POST_NOTIFICATIONS` | The connection notification (Android 13+) |
| `CAMERA` (optional) | Scanning QR codes (CameraX + ZXing), only when the user opens the scanner |
| `QUERY_ALL_PACKAGES` | Per-app routing lists the installed apps to choose from |

## Releases and 16 KB pages

All native libraries are linked with `max-page-size=16384` and stored 16 KB-aligned. `tools/check-16kb.sh`
verifies an APK.
