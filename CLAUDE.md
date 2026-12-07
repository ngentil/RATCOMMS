# Ratcomms

Nathan's Ratcomms platform: the **Ratcomms** Android app (folder `retic`) and the ESP32 board firmware
(folder `retic-firmware`). Moved here from the `ngentil/APPS` repo in Dec 2026; everything else of
Nathan's stays there. Claude writes code here and pushes to `main`; GitHub Actions builds it; the
**Ministore** app on Nathan's phone shows the release (this repo is ticked under Settings -> Choose repos).

Brand: Ratcomms is the umbrella. Keystone = security side, Ratwire = vehicles, Ratdeck = control
panels (placeholder), Ratdash = car dashboards (later). Groups are called groups. Board roles show as
RatTX / RatRX / RatTRX (vehicle: Ratwire). Rat Bench Labs = the design-house name, kept for later.

## Change notes (Ministore shows them)

`retic/CHANGES.txt`: what changed, in plain English, newest first. With every change to the app, add a
block at the top: one line per change Nathan would notice, no jargon or file/class names. Blank line
between blocks. Never edit, reorder or delete old blocks: `.github/changes.py` matches them against
earlier release notes to keep their version numbers. Blocks starting with `@ 2.10 · 8 Nov 2026` are
pinned to that version (the 2.x blocks come from the APPS repo).

## After pushing: check the build

There is no Android SDK or ESP32 toolchain in Claude's sandbox, so Actions is the compile check:

    gh run list --repo ngentil/ratcomms --limit 2
    gh run view <id> --repo ngentil/ratcomms --log-failed

Don't tell Nathan it's ready until the runs are green. Releases: `gh api repos/ngentil/ratcomms/releases`.
Smoke test: write `.github/smoke/app.txt` (`retic app.retic .MainActivity` + a `# timestamp` line), push,
and look for `SMOKE: RUNNING` in the Smoke test run.

## Versions and signing

- The app is version **3.<run>**, versionCode **2000 + run** (set in `.github/workflows/build.yml`). It was
  2.x / 1000+run in APPS, so it must stay higher or Android refuses the update. Don't set
  versionCode/versionName, signing or SDK levels in the app.
- Signed with the same key as all Nathan's apps, from the `KEYSTORE_BASE64` repo secret (cert SHA-1
  30:3A:05:4E:...:28:4E:D6). Never commit a key, never change the app id `app.retic`.
- Plain Android framework Java, minSdk 26, targetSdk 34, R8 on (keep `retic/proguard-rules.pro`).

## What's what

- `retic` ("Ratcomms", formerly "Keystone" / "RETiC Setup": the app and platform are now called Ratcomms everywhere
  people see it (Keystone = its security side, Ratwire = vehicles); folders, app id, release tags, file names, NFC mime,
  backup file fields and frame magic keep `retic`/old names) flashes and configures Keystone boards over USB OTG: own USB serial drivers
  (`UsbSerial`: CDC-ACM, CP210x, CH340), ESP ROM bootloader flasher (`EspLoader`, compressed writes + MD5),
  JSON console (`Node`), groups/keys in `Store` (keys sealed with an Android keystore key), setup flow in
  `SetupWizard`. `Backup`: groups + keys AES-256-GCM encrypted with a key from a 12-word BIP39 recovery phrase
  (PBKDF2-SHA256, 210k rounds) and PUT to `data/retic-backup.json` in a repo with a user-pasted token; never change
  that file format without a migration. Bus tools (`BusTools`, `Modbus`, `CanBus`: candleLight/gs_usb + slcan; all
  listen-only unless the user confirms). `LivePage` = page with a worker (`SurveyPage`, `WiegandPage`, `TerminalPage`,
  `RelayFinder`); `MainActivity.stopLive()` stops it. `Node` talks over a `Link` (USB or `BleLink`; Bluetooth commands are
  HMAC-signed with the group key against a one-time challenge, and can't change groups). Cable link: config `wired` {tx,rx,baud} (firmware Serial1, frames `A5 5A len frame`; `link:"none"` = cable only), picked per board in the wizard's link step. Vehicle profiles (brand `Vehicle.BRAND`, now "Ratwire"; Ratcomms = umbrella brand, Keystone = security, Ratdeck = control panels, Ratdash = car dashboards later; roles as RatTX / RatRX / RatTRX via `SetupWizard.shownRole`, stored values and JSON keys unchanged; `Store.ALIAS` "retic-groups" must never change): `Vehicle` catalogue of optional features -> inputs/outputs/map entries on one board, wizard role "Vehicle" (steps S_IN/S_OUT reused for features/pins); firmware router modes flash, flash_hold, brake, level, delay_off, gestures short/long/multi, `req` interlocks. New boards can be set up over Bluetooth with no cable ("claim": `Claim` + firmware `src/claim.h`, ECDH P-256 then AES-GCM sealed, BOOT press; `BlePages.claim`; `Node.claiming()` lets the wizard send group/key). `NfcPages`: box tags (mime
  `application/vnd.retic.board`) and per-group access cards (`Store.cards`). The firmware is
  bundled at build time from the newest `retic-fw-b*` release (build.yml step); `retic-firmware.yml` then
  dispatches build.yml with `apps=retic` so the app carries each new firmware.

- `retic-firmware` is not an app: the Ratcomms ESP32 firmware (formerly Keystone Lite / RETiC Lite; Bluetooth name `RAT-<tag>-<last 6 hex of node>-<role>` (role TX/RX/TRX/RW from config `role`, sent by the wizard; `-SETUP` while not set up; RETIC_BLE_TAG per board), manufacturer data 0xFFFF = new/set-up flag + 4-byte node id; the app still accepts older `Ratcomms-`/`Keystone-` names) (PlatformIO, see its README). Each firmware release also has `ratcomms-flasher_*.deb` (`retic-firmware/laptop/ratcomms-flash`, uses esptool; `keystone-flash` kept as a link) so Nathan can flash boards from his Linux laptop. Built and
  released by `.github/workflows/retic-firmware.yml` as `retic-fw-b<run>` (no `-v` in the tag, so the app
  release cleanup ignores it). There's no ESP32 toolchain in Claude's sandbox: the Actions run is the compile
  check, but `test/` (frame crypto + wiring map) runs on the PC with `libmbedtls-dev`.

## Talking to Nathan

He's usually on his phone. Keep replies short, give one step at a time, and do the git work yourself.
Confirm with him before implementing new Ratcomms features.
