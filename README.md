# Free Games Claimer for Android

An Android port of [vogler/free-games-claimer](https://github.com/vogler/free-games-claimer):
claim the currently free games on **Epic Games Store**, **Prime Gaming** and **GOG**
from your phone, without a desktop, Node.js, Playwright or a headless browser.

The original project drives Firefox with Playwright. Android has no usable
Playwright runtime, so this port replaces it with a **visible WebView + an injected
JavaScript engine**. Every store page stays on screen: sign-in, one-time codes,
captchas, parental PINs and account linking remain doable by hand, while the
boring parts (finding games, clicking checkout, detecting the result) are automated.

> Unofficial, community port. Not affiliated with Epic Games, Amazon or GOG.
> Licensed AGPL-3.0, same as upstream.

---

## Features

- One-tap claim runs for Epic Games, Prime Gaming and GOG.
- Per-store sign-in state, last-run summary and a local claim history.
- Epic: reads the store's own promotions feed, then claims each current freebie
  one after another (one checkout per title, like upstream).
- Prime: scrolls the claims grid, claims every eligible card, confirms dialogs and
  collects codes; falls back to opening detail pages.
- GOG: probes the giveaway endpoint, so it works without relying on the responsive
  header layout.
- Local notifications and an optional daily reminder.
- Desktop-site toggle, clear sign-ins, reset history, JSON export.
- No analytics, no accounts, no server: cookies and history stay on the device.

## Install

Download `FreeGamesClaimer.apk` from the
[latest release](https://github.com/Gilanoix31/free-games-claimer-android/releases/latest)
and open it on the phone (allow "install unknown apps" for your browser or file
manager when prompted). Or over USB:

```bash
adb install -r FreeGamesClaimer.apk
```

Requires Android 7.0 (API 24) or newer. The APK is signed with a self-signed key,
so Play Protect may ask you to confirm the install.

### Build it yourself

```bash
bash ./build.sh                # produces FreeGamesClaimer.apk (signed, self-signed key)
bash ./test.sh                 # JavaScript engine tests
```

Build requirements (all on-device, no Gradle): `aapt`, `javac` (Java 8 target),
`d8`, `zipalign`, `apksigner`, `keytool`, Python 3 for the icon generator, and
`android.jar` from API 35. The SDK jar is not committed; place it at
`tools/android-35/android.jar` or point `ANDROID_JAR` at it:

```bash
ANDROID_JAR=/path/to/android.jar bash ./build.sh
```

## Tests

```bash
bash ./test.sh
```

This syntax-checks `assets/automation.js` and runs 38 behavioural assertions
against a small DOM stub in `test/` (a hand-written subset of the DOM, not a full
browser): sign-in detection, the Epic EULA/accept and iframe-hop paths, Prime
card claiming and code capture, GOG's claim-endpoint outcomes, the unknown-phase
guard, and the bridge token on every call. It catches JavaScript regressions
without a device; it cannot validate the live store markup.

## Usage

1. Open the app and tap **Claim** on a store card.
2. The store page opens in the embedded browser. Sign in normally when asked
   (password manager, OTP and 2FA all work).
3. Tap **Continue** in the banner once you are signed in. The automation resumes
   by itself after the redirect in most cases.
4. Watch the activity log at the bottom. A result dialog summarises what happened.
5. Repeat for the other stores. Sessions are remembered.

The claim run keeps the screen on. `Stop` cancels it; cookies and history survive.

### What each run does

| Store | Flow |
| --- | --- |
| **Epic** | Checks the `egs-navigation` login state, fetches `freeGamesPromotions`, then claims each free title one at a time: `store.epicgames.com/purchase?offers=1-…` for the current game, accept the EULA, click **Place Order** / **I Accept**, wait for “Thanks for your order!”, and move to the next. If the order UI lives in a cross-origin `#webPurchaseContainer` iframe, that frame's URL is loaded as the top-level page instead. |
| **Prime** | Detects the Amazon session, opens the games filter, scrolls the lazy grid, clicks **Claim** on every unclaimed card, confirms the Luna dialog, waits for the card to become *Collected*, and records codes. Cards that are links are opened as detail pages and handled there. |
| **GOG** | Probes `GET /giveaway/claim` with the WebView session, which is authoritative regardless of the responsive header: `401` means “sign in”, an empty body means “claimed”, an `already claimed` message means “owned”. The `#giveaway` banner is only used to read the title. |

## Architecture

```
AndroidManifest.xml          app id com.antigem.fgc, minSdk 24, targetSdk 35
assets/automation.js         in-page engine (the Playwright replacement)
src/com/antigem/fgc/
  MainActivity.java          UI, run state machine, WebView host, JS bridge
  Store.java                 store metadata + trusted-host allowlist
  EpicApi.java               free-games feed + checkout URL builder
  AppDb.java                 local JSON database (accounts, claims, history)
  Settings.java              persisted options
  Notify.java                notifications
  ReminderScheduler.java     daily alarm
  ReminderReceiver.java      reminder delivery
  BootReceiver.java          re-arms the alarm after reboot
  Ui.java                    small programmatic UI toolkit
tools/make_icon.py           launcher + status-bar icons (pure Python)
build.sh                     aapt/javac/d8/zipalign/apksigner pipeline
test/                        mini-DOM stub + behavioural tests (bash ./test.sh)
```

### Why a state machine

A WebView destroys the JavaScript context on every navigation. The native side
therefore owns the run state (`Store`, `phase`, `payload`, `currentUrl`) and the
page script is re-injected after each load:

1. `onPageFinished` → inject `window.__FGC_TOKEN` + `automation.js`.
2. Call `FGC.begin(store, phase, payload)`.
3. The script performs DOM actions, reports progress, and finally calls
   `FGCBridge.done(...)` or asks Java to load another URL.
4. Java records the result, updates the database and shows the summary.

The last `payload` is retained in Java and reused after navigations, so a page
reload mid-checkout does not lose the game list.

### Bridge hardening

`addJavascriptInterface` exposes the bridge to every frame, including third-party
iframes. Each page load generates a random token, injects it into the main frame,
and every bridge call must present it. Calls from cross-origin frames do not know
the token and are ignored. Navigation requests are additionally restricted to a
per-store host allowlist.

## Limitations

- **Visibility is required.** Android may freeze or kill a background WebView, so
  claims run in the foreground. The daily reminder only notifies you; it does not
  claim in the background.
- **Captchas and 2FA are manual.** hCaptcha (Epic checkout), Amazon OTP and GOG
  login challenges are shown on screen for you to solve. The checkout continues
  automatically after a captcha is solved.
- **Region matters.** Epic's feed is queried with your device country; titles that
  are unavailable there are reported as such.
- **Prime account linking / codes.** Offers that require linking a game account or
  copying a code are reported as *needs attention*, with the code captured when
  visible.
- **Site changes break selectors.** The DOM heuristics follow the current store
  markup. If a store redesigns its claim UI, update `assets/automation.js`; the
  Java side rarely needs changes.
- **No automated tests on a device** are included. The JavaScript engine has a
  Node test suite against a DOM stub (`bash ./test.sh`); end-to-end behaviour depends
  on the live stores.
- **Not ported:** Unreal Engine asset claiming and AliExpress. `steam-games.js`
  in the original repo only prints library statistics and claims nothing.

## Privacy and security

- Cookies live in the Android WebView cookie store; the app never reads or uploads
  them.
- Credentials are typed directly into the stores' own pages. The app has no
  password field of its own and stores no passwords.
- Claim history is a JSON file in the app's private storage
  (`files/fgc.json`) and can be exported to the clipboard.
- Cleartext HTTP is disabled; only HTTPS store hosts are automated.

## License

This port is distributed under the **GNU Affero General Public License v3.0**
(`LICENSE`), matching upstream `free-games-claimer` 1.4.0 (`AGPL-3.0-only`).

Upstream: <https://github.com/vogler/free-games-claimer>

Changes relative to upstream: the Playwright/Node automation for Epic, Prime
Gaming and GOG was re-implemented as an Android WebView application (Java host +
injected JavaScript), with a local JSON database, notifications, a reminder alarm
and a programmatic UI. Store flows, selectors and URL strategies are derived from
the upstream scripts `epic-games.js`, `prime-gaming.js` and `gog.js`.
