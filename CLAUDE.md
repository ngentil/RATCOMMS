# Ratcomms

Nathan's Ratcomms platform: the **Ratcomms** Android app (folder `ratcomms`) and the ESP32 board firmware
(folder `firmware`). Moved here from the `ngentil/APPS` repo in Dec 2026; everything else of
Nathan's stays there. Claude writes code here and pushes to `main`; GitHub Actions builds it; the
**Ministore** app on Nathan's phone shows the release (this repo is ticked under Settings -> Choose repos).
README.md is the public face of the repo: keep it current and professional when features change.

Brands here: **Ratcomms** (umbrella/platform), **Ratwire** (vehicles), **Ratdeck** (control panels,
placeholder), **Ghostwire** (everything Wiegand: wireless reader-to-controller link, cards/PINs, tester;
say "wireless Wiegand" only as a description, never as the name), **Ratlock** (Ratwire's own NFC reader module, not designed yet), **Ratloop** (4-20 mA loop sensors, its own profile, built into the Ratcomms boards for now; idea only). Nothing else. Keystone is a separate corporate clone in its own repo: don't mention it here.
**Ratwire has its own repo, `ngentil/RATWIRE`, since 22 Dec 2026** (plan and rounds: `docs/RATWIRE-SPLIT.md`). Edit `hardware` and the vehicle spec there: the
`hardware`, `docs/Ratwire-Spec.pdf`, `build_vehicle.py` and `roadmap_vehicle.json` here are old copies, never released, removed in round 3.
Vehicle setup in the Ratcomms app and all firmware are still here.
**One code, two apps** (22 Dec 2026): the Ratwire app is built from this app's code at a pinned commit (`shared` in RATWIRE). `ratcomms/src/product` (`Product`: name, vehicles only,
share authority, backup file; `Front`: the start screen) is the only part it replaces. So: never write the app's name in shown text, use `Product.NAME`; add to both copies of `Product`/`Front`
when they grow; a new permission or component goes in RATWIRE's manifest too. After a change Ratwire needs, move its `shared` to the new commit and push there.
Groups are called groups. Board roles show as RatTX / RatRX / RatTRX, and RatGW for the internet gateway (role `GW`, built, not tested on its board yet: `firmware/src/gateway.*` and `gw*.*`, the server in `server/`, spec Appendix A section M; its web page is read-only status, never setup) (vehicle: Ratwire).
Old names (RETiC, Keystone) were removed in Dec 2026; don't bring them back.

**Web flasher** (`flasher/`, 22 Dec 2026, replaces the .deb): `main.js` (Web Serial, esptool-js) + `page.html`, `build.mjs` makes the website version (`/flash/`) and the single file
`Ratcomms-Flasher.html` (firmware inside, attached to each firmware release; `build.mjs ... Ratwire` makes the same page as `Ratwire-Flasher.html`, built in RATWIRE; works offline and while the repo is private). `test/run.mjs` runs it in Chrome against a pretend S3; it runs in firmware.yml.
Update = app slot 0 plus the slot choice at 0xE000 (same as `EspLoader.update`), settings kept; Install = erase, then the full image. A new board goes in its `BOARDS` list too.
**Website**: `docs/index.html`, published by `pages.yml` (Pages source: GitHub Actions): one hand-written page. Keep it in step with the README when features change.

## Change notes (Ministore shows them)

`ratcomms/CHANGES.txt`: what changed, in plain English, newest first. With every change to the app, add a
block at the top: one line per change Nathan would notice, no jargon or file/class names. Blank line
between blocks. Never edit, reorder or delete old unpinned blocks: `.github/changes.py` matches them against
earlier release notes to keep their version numbers. Blocks starting with `@ 2.10 · 8 Nov 2026` are
pinned to that version (the 2.x blocks come from the APPS repo). A block's **first line** is how it's matched to its version, so it must be
new text, never a line used before (like "Update the firmware on every board for this one"): put that kind of line last.

## After pushing: check the build

There is no Android SDK or ESP32 toolchain in Claude's sandbox, so Actions is the compile check:

    gh run list --repo ngentil/ratcomms --limit 2
    gh run view <id> --repo ngentil/ratcomms --log-failed

Don't tell Nathan it's ready until the runs are green. When Actions can't run, `firmware/compile-check.py` compiles every firmware file for one board with the real
ESP32-S3 toolchain (setup in its header); the app's Java can be compile-checked with javac against Robolectric's android-all jar (Maven Central). Releases: `gh api repos/ngentil/ratcomms/releases`.
Smoke test: write `.github/smoke/app.txt` (`ratcomms app.retic app.ratcomms.MainActivity` (full class: package differs from app id) + a `# timestamp` line), push,
and look for `SMOKE: RUNNING` in the Smoke test run.

## Versions and signing

- The app is version **3.<run>**, versionCode **2000 + run** (set in `.github/workflows/build.yml`). It was
  2.x / 1000+run in APPS, so it must stay higher or Android refuses the update. Don't set
  versionCode/versionName, signing or SDK levels in the app.
- Signed with the same key as all Nathan's apps, from the `KEYSTORE_BASE64` repo secret (cert SHA-1
  30:3A:05:4E:...:28:4E:D6). Never commit a key.
- Hidden leftovers that must NEVER be renamed (installed phones depend on them): `applicationId 'app.retic'`,
  keystore alias `Store.ALIAS` "retic-groups", SharedPreferences name "retic" in `Store`. Java package and
  namespace are `app.ratcomms`.
- Plain Android framework Java, minSdk 26, targetSdk 34, R8 on (keep `ratcomms/proguard-rules.pro`).

## What's what

- `ratcomms` ("Ratcomms") flashes and configures boards over USB OTG: own USB serial drivers
  (`UsbSerial`: CDC-ACM, CP210x, CH340), ESP ROM bootloader flasher (`EspLoader`, compressed writes + MD5),
  JSON console (`Node`), groups/keys in `Store` (keys sealed with an Android keystore key), setup flow in
  `SetupWizard`. `Backup`: groups + keys AES-256-GCM encrypted with a key from a 12-word BIP39 recovery phrase
  (PBKDF2-SHA256, 210k rounds) and PUT to `data/ratcomms-backup.json` in a repo with a user-pasted token (restore
  falls back to the pre-Dec-2026 `OLD_PATH`); never change that file format without a migration. Bus tools
  (`BusTools`, `Modbus`, `CanBus`: candleLight/gs_usb + slcan; all listen-only unless the user confirms).
  `LivePage` = page with a worker (`SurveyPage`, `WiegandPage`, `TerminalPage`, `RelayFinder`);
  `MainActivity.stopLive()` stops it. `Node` talks over a `Link` (USB or `BleLink`; Bluetooth commands are
  HMAC-signed with the group key against a one-time challenge, and can't change groups). Cable link: config
  `wired` {tx,rx,baud} (firmware Serial1, frames `A5 5A len frame`; `link:"none"` = cable only), picked per board
  in the wizard's link step. Ratwire vehicle profiles (`Vehicle.BRAND`): `Vehicle` catalogue of optional features ->
  inputs/outputs/map entries on one board, wizard role "Vehicle" (steps S_IN/S_OUT reused for features/pins);
  roles shown via `SetupWizard.shownRole` (stored values and JSON keys unchanged); firmware router modes flash,
  flash_hold, brake, level, delay_off, gestures short/long/multi, `req` interlocks. New boards can be set up over
  Bluetooth with no cable ("claim": `Claim` + firmware `src/claim.h`, ECDH P-256 then AES-GCM sealed, BOOT press;
  `BlePages.claim`; `Node.claiming()` lets the wizard send group/key; derivation strings "ratcomms-claim-1" /
  "ratcomms-sas" must match on both sides). `NfcPages`: box tags (mime `application/vnd.ratcomms.board`) and
  per-group access cards (`Store.cards`). The firmware is bundled at build time from the newest `ratcomms-fw-b*`
  release (build.yml step); `firmware.yml` then dispatches build.yml with `apps=ratcomms` so the app carries each
  new firmware.

- New setup flow (Dec 2026): `Setup` (screens) + `Job` (catalogue of inputs/outputs per job type, and how a setup
  becomes board config; no Android, so it's testable). TX boards have inputs only, RX boards outputs only; the RX
  says which inputs set off each output. Board records carry `setup` (side tx/rx); boards without it still open in
  the older `SetupWizard` (also "Detailed setup": card readers, two-way boards). Removed TX channels aren't reused
  (`old_ch`), and `Setup.stale` flags an RX saved before its TX changed. Needs firmware 0.16+.
  `ComboPage` ("Pairing and Ghost Start") records switch sequences from the board's `edges` command and fine-tunes
  them (presses, holds in 0.5 s, `keep`, `press_gap_ms`/`step_gap_ms`/`total_ms`); also the pairing lock
  (`pair_lock`) and Ghost Start (`ghost` {outs, ins, ms}: ins = TX inputs not sent until the `ghost` sequence is done; sequences are order-only unless `timed`, debounced 80 ms, holds ±max(0.5 s, 25%)). `SequencePdf` = hand-written one-page
  PDF of a sequence, optional AES-256 password (PDF revision 6, tested with qpdf/pypdf); shared through
  `ShareFiles` (own read-only ContentProvider, authority `app.ratcomms.share`). `Lights` = animated status-light
  guide (Troubleshooting); No web setup page any more (removed
  16 Dec 2026, firmware 0.17.0). Not built yet: passing signals on (mesh). Separate keys per pair (`Keys`, `KeySync`, firmware `keys`) and
  replacing a dead board on Low-threat jobs over USB (`SwapPage`, firmware `swap_info`/`swap_check`/`swap_in`) built 18 Dec 2026, fw 0.28.0.
- `LinkTest` (TX board page: link test, walk, range, heat map; firmware `linktest`/`linkstat`/`blink`; RX colours in board records `color`) and `StatsPage` (firmware `stats`). TX inputs carry `rate`/`off` timing that `Job.mapJson` uses for every RX.
  `LongTest` = the long test (firmware `lt`, log in LittleFS, `src/longtest.h`; `LongTest.text` builds the one-file export: never put keys or sequences in it).
  Range = Wi-Fi fine timing (firmware `range`, `src/ranging.h`), shown only through `LinkTest.metres` ("about 20 m", never finer).
  `LightPage` + `Lights` = what the light means; the board says which one it's showing (`partners` -> `me.light`).
- `BoardHome` = the connected board's page (and its Tools and Board pages). `GroupLive` = who's there, dropouts and Bluetooth
  timers from the firmware's `partners` command (`src/partners.h`); used on the board page, link test and setup's last page. Use `Node.poll` for
  anything repeated every second (kept out of the terminal). `MainActivity`: `row`/`list`/`mainButton`/`flat`/`pair` for pages,
  `failed()` for errors (links to the terminal), `saveToPhone` (Downloads/Ratcomms, no permission on Android 10+), `withGps` for anything
  using location (always ask for fine and coarse together). `PermPage` = permissions, shown once on first open.
- Back: every page calls `MainActivity.back(...)` for the fixed bar at the bottom (`backLocked` while something mustn't be cut off, `rootPage` on
  first pages). The phone's back button runs the same thing. Don't add Back buttons to pages.
- The secret-sequence feature is **Ghost Start** on vehicles and **Ghost Switch** on everything else: use `ComboPage.ghostName`.
- Specs: `docs/spec/README.md`. When something is agreed, built or tested, update its status in the roadmap JSON as well as the spec text, then rebuild the PDFs.
  They're laid out for a committee: no "Nathan", chat or dates-of-the-evening wording.
- Feature map: `docs/spec/features.json` is the one list of every feature (app, firmware, vehicles) with its status
  (tested / built / failed / planned / idea), how to test it and the app version it last changed in (`changed`).
  **Any change to a feature updates features.json (its `changed`, its words, new features added) and rebuilds
  `docs/Feature-Map.pdf` in the same push** (`python3 docs/spec/feature_map.py docs/spec/features.json docs/Feature-Map.pdf`).
  Only Nathan marks a feature tested: when he pastes test results from the app's "Share results", set those statuses
  (`tested` or `failed`, with `tested_at` = the `changed` it was tested at) and rebuild the PDF. Nothing else becomes tested.
  The app copies the file in at build time (build.yml), so a change to it releases Ratcomms. App side: `FeatureData`
  (no Android, tested by `ratcomms/pctest`) and `FeatureMap` (the page; marks in SharedPreferences "feature_marks", hidden
  in Discreet mode). `ratcomms/pctest/run.sh` runs in the build; add pure-logic classes to its `sources.txt`.
  Its `security` section is "Security, spelled out" (the app's Feature map and its own PDF page): Ratwire / Low-threat /
  Adversarial as Yes, No, Optional or Planned, with what each stops and doesn't. Check every line against the firmware and
  app code, not just the specs, and update it in the same push when a security feature changes.
- `Groups` = the group rules (no Android): contents line, missing TX/RX warnings, empty groups, numbered names.
- Start screen and board page (agreed 19 Dec 2026): `Screens` (no Android, tested in pctest) says what shows and in what order. No board: only
  "Connect a board" with "Scan OTG USB interface" and "Scan Bluetooth interface". Not running Ratcomms: Try again, Restart the board, Install Ratcomms (no groups).
  Connected board (`BoardHome`): its group link, Link test, Outputs, Board stats (Live status is its "Right now" card), Security, Tools, Board menu
  (firmware, details, copy setup, Feature map, Backup, Settings, wipe), Troubleshooting menu (What the light means), Disconnect Bluetooth, Your groups at the bottom.
  Bus adapters keep opening their own tools. Don't put groups, Backup or Settings back on the start screen.
- `GroupSet` = settings that belong to a whole group and live on every board (no Android, tested in pctest): the missing partner alert's time
  (`missing_min`, firmware 0.29.0, `src/missing.h`). The phone keeps the group's choice; each board record keeps `missing_applied`, the board page
  gives a board the group's time when it differs, and the group page lists boards still to visit. Older firmware ignores config keys it doesn't know.
- ESP-NOW long range mode (firmware 0.31.0): group `lr` in `GroupSet`, config `lr`, `{"cmd":"lr"}`. Every board listens for both modes; only sending
  changes (`esp_wifi_config_espnow_rate`). Not on vehicles or boards with fast/prio channels. In the app it's "Long range"; LoRa is always called LoRa.
- Bluetooth really on (firmware 0.32.0, 0.32.1): closing shuts the Bluetooth radio down completely (`deinit(true)`, Nathan's choice 19 Dec 2026: power draw
  and ESP-NOW), opening loads it again (`advertiseOnDisconnect(false)`). Check-ins carry `HB_AIR_KNOWN`/`HB_AIR`, `partners` says `air_known`/`air`, `src/bleair.h`
  restarts advertising when it's meant to be open but isn't, then the whole library, at most 4 tries, then gives up until it's next opened
  (`stats` `ble_fix`, `ble_stuck`). Never give the advertising its own scan response: NimBLE 1.4 then puts the name in the advertising data too and it won't start. App: `BleState` (pctest) says what a board's row shows and the answer after Keep open; `ScanGate` (pctest) keeps every
  Bluetooth look under Android's 5 starts in 30 s. Never show a board's Bluetooth as on from its timer alone when its firmware says whether it's on air.
- Start-up check (firmware 0.30.0, `src/bootpin.h`): pin 0's rise time at each power-up, in `info` as `boot0`. `StartCheck` (pctest) words it and keeps one
  reading per power-up in the board record (`boot0_log`). No pass or fail limit yet: Nathan sets one once there are readings from boards that do and don't get stuck.
  Never clear or drop a group that has access cards.
- Restart (firmware 0.33.0): Board menu "Restart a board" lists this board (`MainActivity.restartThis`, firmware `reboot`, over USB or Bluetooth) and every other board
  it can reach now (`GroupLive.restartAsk`, firmware `reboot_node` + `rebootstat`, `MSG_RESTART` answered with `MSG_ACK` channel 0; only obeyed from a board proved live this power-up,
  never in its first 10 s). Both ask "Are you sure?" (Nathan, 19 Dec 2026). Old firmware treats `reboot` with a node as a plain restart, so never add a node to `reboot`.
- Radio menu (agreed 20 Dec 2026, firmware 0.34.0): `RadioPage` (menu of boards, then one board: Bluetooth, signal, the group's channel and long range,
  LoRa shown on LoRa boards) and `Radios` (pctest). `GroupLive.card(HOME|MENU|ONE)`: the board page shows a few words about each board's Bluetooth, a tap gives Radio
  and Restart. Encryption and the pairing lock stay on Security (Nathan). Channel and long range go to every board at once (`{"cmd":"radio"}`, `MSG_RADIO`, firmware
  `src/radio.h`): asked of every partner heard, all switch 8 s later, nothing changes if none answers; a channel change needs 0.34.0 on every board (check-in flag
  `HB_RADIO`). A board left behind finds its group (`ChannelSearch`): only when it hears no partner, or the board its outputs follow is missing, so a TX that hears
  one RX never leaves its channel. Group record `channel`; after a change the app updates it and the connected board's `info.config`, so nothing sends the old one back.
  Keep open passes the pairing lock (Nathan, 20 Dec 2026, firmware 0.34.1, `bleByApp`): the lock still keeps the power-up window shut. `GroupLive.lockHolds` = lock on older firmware.
  Layout agreed 21 Dec 2026: the board page's list has nothing to tap (HOME). Radio menu (MENU) = a TX card and an RX card, each board with its own
  "Turn TX Bluetooth on" / "Turn <RX name> Bluetooth on" (time 1 min to 24 h, 30 min picked, `GroupLive.KEEP_MIN`, firmware 0.35.0) and "... off", no all-boards
  buttons. Restart lives only in the Board menu: "Restart a board" lists this board and the boards it can reach now (`BoardHome.restartPick`).
- Software-defined (agreed and built 21 Dec 2026, firmware 0.36.0, app 3.268, waiting on bench tests): **Rules** page in the Board menu (`RulesPage`,
  `Rules` in pctest; not on vehicles: Ratwire stays as it is), firmware `{"cmd":"rules"}`, map keys `for_ms`, `from`/`to`, `req` `out`, readings on
  channels 17-48 (`analog`, `MSG_VALUE`, `below`/`lo`/`hi`), `seq_in` (the fourth sequence on ComboPage, "Switch an output"), the clock (`Node.setClock`
  sends `{"cmd":"time"}` on every connect; `timekeep.h`, `MSG_TIME`, `HB2_*`), link drivers (`links.h`: timings must stay the old numbers, checked by
  `static_assert`), **Board profile** (`ProfilePage`, firmware `{"cmd":"board"}`, USB only; `boards.json` from `firmware/profiles.py`) and the presets
  as data (`ratcomms/src/main/resources/app/ratcomms/presets.json`, read by `Job`; pctest and e2e put that folder on the classpath). Changing
  presets.json must leave `firmware/test/e2e` configs identical unless the change is meant. Nothing new goes in the setup flow itself.
- Built 21 Dec 2026 (firmware 0.37.0, waiting on bench tests): UI polish items 39 to 49 (Rewire this board, "wired to", switch terms, optional
  "What is it?" `Job.In.dev`, Activate input, name hints, Link test in Tools, a simpler per-output `RulesPage` with schedules `{"sched"}` (days bit 0 =
  Monday, `Router::Sched`), `ReadingsPage` only where `Profiles.analog` lists real analog inputs (KinCony `RC_ANALOG_IN`), Board profile picker gone
  (`Profiles.shown`), `KeyUpgrade` card and walkthrough (`MainActivity.Guide` keeps it open across unplugging)); item 32 `{"cmd":"radio_off"}` (timed,
  `radiooff.h`, saved every minute) and `{"cmd":"lora"}` for the group (`MSG_RADIO` LoRa tail); item 33 `BleUpdate` (`ota_begin`/`ota_data`/`ota_end`,
  SHA-256, bootloader rollback, `verifyRollbackLater`); item 30 the Bluetooth link (`btlink.h`, `LINK_BT`, opt-in per RX, `BtLinkPage`, `{"cmd":"set","bt"}`,
  `bt_resume`, the `btint` sequence). NimBLE is built with `CONFIG_BT_NIMBLE_EXT_ADV=1`, so phone advertising is `NimBLEExtAdvertising` instance 0 (legacy).
- Item 50 (22 Dec 2026, firmware 0.38.0): `RxUpdate` updates a TX's RXs through it over ESP-NOW (`rx_ota_*` on the TX, `MSG_OTA` /
  `MSG_OTA_ACK`, `sendMessage(..., links)` mask so it never goes on LoRa). `Radios.rxUpdateWhy` says which RXs are USB only.
- 22 Dec 2026, firmware 0.40.0 and 0.41.0: Bluetooth off crash fixed (`bleStackStart` sets NimBLE's callbacks; never remove that line), `{"cmd":"crash"}` + `START_*` (`StartCheck.startedBy`), Radio menu
  buttons go by `BleState.canOn/canOff/canKeep`, `KeySync.cancelMove` (opening `KeyUpgrade` must not set `moving`), and `ChannelPage`/`ChannelPick` (pctest) + `src/chanscan.h`: it never moves the group by itself.
  Crash addresses are read with the firmware build's `symbols` artifact.
- Several TX boards on one RX (item 56, 22 Dec 2026, firmware 0.42.0): `TxSet` (pctest) + `AddTx`. An RX record's `tx` is its first TX, as always; the others are in `txs` ({node, k, sig}) and their inputs
  are written k * 100 + input number in each output's `by`. `Job.In.src`/`from` say which board, `Job.In.ch` is the key: use `TxSet.real(ch)` for board settings. A one-TX job must give exactly the same config
  as before (compare `firmware/test/e2e/configs.tsv` between commits). A TX that joined has `setup.place`. Never on vehicles.
- Last step on a vehicle RX (22 Dec 2026, firmware 0.39.0): `Setup.wire`. Vehicles don't pick a link: saved on radio with the wire ready (`afterOuts`), then both boards
  test the wire (`{"cmd":"wiretest"}`, `wirestat`, `MSG_WIRE`, asked on `LINK_WIRED` only). No wire = the red hold page at the end with a liability line (`risk`, `acceptRadio`): allowed,
  Nathan's choice. The board record keeps `setup.wire` (ok / radio); without it the board page says "One step left". Not on Ratcomms jobs. LIN and CAN must join `LINK_WIRED` or the mask.
- `docs/NEXT-BUILD.md` = changes agreed but not built. Add to it as Nathan agrees things; build it when he says so.
- Every tool on every board (Nathan, 18 Dec 2026): never hide a tool because the board can't fully do it. Give the next best thing, or say what's missing and what to do.
  Not yet true for Link test on an RX, Get range on LoRa-only groups, and boards with no status light.
- Brake priority: `Job.brake` sets `prio` on vehicle brake inputs (firmware sends it first and repeats it); brake lights hold on a lost link.
- `firmware/test/e2e/run.sh` feeds the app's real config output through the board's real config code and router on
  the PC. Run it after changing `Job`, the config format or the router (clones ArduinoJson from GitHub).

- `firmware` is not an app: the Ratcomms ESP32 firmware (PlatformIO, see its README; macros are `RC_*`, C++
  namespace `ratcomms`). Bluetooth name `RAT-<tag>-<last 6 hex of node>-<role>` (role TX/RX/TRX/RW from config
  `role`, sent by the wizard; `-SETUP` while not set up; `RC_BLE_TAG` per board), manufacturer data 0xFFFF =
  new/set-up flag + 4-byte node id. No laptop flasher any more (removed 22 Dec 2026). Built and released by `.github/workflows/firmware.yml` as `ratcomms-fw-b<run>` with images `ratcomms-<env>.bin` (no `-v`
  in the tag, so the app release cleanup ignores it). There's no ESP32 toolchain in Claude's sandbox: the Actions
  run is the compile check, but `test/` (frame crypto, claim, router, Wiegand, combos, acks) runs on the PC with
  `libmbedtls-dev`. Since 0.17.0 events are acked (`MSG_ACK`, resent until answered) and boards must answer a
  per-power-up `MSG_HELLO` before their heartbeats count (`src/acks.h`).

- Rider phones: the Ratwire app (`Rider` in RATWIRE) talks to firmware `rideHandle`. The `ride_*` commands and "ratwire-ride-1" are live protocol names: never rename or remove them.
  The old separate rider app was removed 22 Dec 2026.

- Unlock to start and `hardware/ratlock`: idea only (Ratwire spec section 8). Nathan is still fleshing it out: don't build it until he says so.
- `hardware`: draft KiCad schematics for the Ratwire RatRX output boards (`rx2` = first prototype, `rx8`), RX only. Decisions and
  faults are in `hardware/reference/moto32/NOTES.md`; keep it, the board READMEs and Ratwire spec section 6 in step. Agreed but not
  built in app or firmware: per-output current limits and fault lockout, heat protection (NTC on GPIO 3), learning, output
  health page, board presets.

## Talking to Nathan

He's usually on his phone. Keep replies short, give one step at a time, and do the git work yourself.
Confirm with him before implementing new Ratcomms features.

## Licence

AGPL-3.0-or-later (Nathan's choice, 23 Dec 2026). Check the licence of any code or library before adding it: it has to fit with that. `hardware/reference/moto32` stays MIT.
