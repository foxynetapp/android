# Contributing to Foxy for Android

Thanks for helping. Bug reports, fixes, translations and UI improvements are all welcome.

## Where does my change go?

- **Behaviour that's the same on every platform** (parsing, settings, config generation, retry logic, text) goes
  to [foxy-core](https://github.com/foxynetapp/core), not here.
- **Screen text** lives in core's Fluent catalogs (`i18n/<locale>/ui.ftl`), shared with every platform.
  Translations go there.
- **Android-specific** work goes here: Compose UI, the VPN service, engines' Android glue, the tile, the widget,
  per-app routing, packaging.

## Ground rules

- **Every user is a power user.** Every setting is reachable as a native control. No JSON editors, no "advanced"
  toggle. Options Android can't act on are hidden, not greyed out.
- **One panel.** Secondary content goes in sheets over the main screen. No navigation drawer, no tabs.
- **Glass, never nested.** Surfaces use the glass recipe in `ui/theme`. Anything on glass is flat.
- **Green is connected** (`#22C55E`). Brand orange is not for buttons.
- **Accessible**: 48 dp targets, content descriptions, accessibility actions for every gesture, both themes,
  RTL. Test with TalkBack and with Persian.
- **No telemetry, no analytics, no ads.**
- **No new dependencies** without a reason in the PR. The app ships only what it needs.

## Workflow

1. Open an issue first for anything bigger than a bug fix.
2. Fork, branch from `main`, keep the change focused.
3. Build against the matching core release (see [docs/building.md](docs/building.md)).
4. `./gradlew :app:assembleDebug :app:testDebugUnitTest` must pass. Add a unit test for new logic.
5. Try it on a device or emulator. Say in the PR what you tested (Android version, protocol, light/dark, RTL).
6. Open a pull request describing **what** and **why**, with screenshots for UI changes.

By contributing you agree your work is licensed under GPL-3.0.

## Code style

- Kotlin official style. Compose: stateless composables, state in `AppStore`.
- Comments explain *why*. The code shows *what*.
- Engine code in `engines/go` follows `gofmt`.

## Third-party code

Adding a library or a bundled asset? Add its licence to `third_party/` if it isn't fetched by a build tool, and
regenerate `app/src/main/assets/notices.txt` with `tools/gen_notices.py`.

## Reporting a security issue

Please don't open a public issue for vulnerabilities. Use GitHub's private vulnerability reporting on this
repository.

## For subscription providers

Foxy implements [USUB](https://github.com/foxynetapp/usub), an open subscription standard. Publishing USUB makes
your service import cleanly into Foxy, with account info, notices and login, and into any other client that
implements it.
