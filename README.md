<div align="center">

# Ratcomms

**Encrypted wireless control for the real world: switches, sensors, lights and relays, set up from your phone.**

![Platform](https://img.shields.io/badge/app-Android%208%2B-3DDC84)
![Firmware](https://img.shields.io/badge/firmware-ESP32--S3-E7352C)
![Encryption](https://img.shields.io/badge/encryption-AES--256--GCM-0A66C2)
![Status](https://img.shields.io/badge/status-active%20development-orange)

</div>

---

Ratcomms connects small boards so that a button, switch or sensor on one board drives a light,
relay or siren on another, over radio or cable, with every message encrypted. There are no hubs, no
cloud and no subscriptions. You plug a board into your phone (or reach it over Bluetooth), choose what
it does, and it joins its group.

## The family

| | Product | What it is |
|---|---|---|
| 📡 | **Ratcomms** | The platform: the phone app, the board firmware and the encrypted group link everything runs on. |
| 🏍️ | **Ratwire** | Vehicle wiring for motorcycles, cars, utes and trailers. Every feature is optional: tick what you want and the app wires it. |
| 🎛️ | **Ratdeck** | Control panels: banks of switches and indicators for a bench, a shed or a vehicle. *Coming soon.* |
| 📱 | **Ratwire Ride** | The rider's app: pair a phone with a Ratwire vehicle using its switch combo, see its lights and switches, hand it over to a new owner. |
| 👻 | **Ghostwire** | Wireless Wiegand: card readers and keypads linked to their controller with no cable, plus cards and PINs on the board. |

## Highlights

- **Phone-first setup.** The Android app installs the firmware over USB, then a short wizard asks what
  the board does, which pins it uses and which group it joins. No laptop or IDE needed.
- **No cable needed.** New boards can also be set up over Bluetooth: one press of the board's BOOT button
  and a check colour you compare on the phone and the board.
- **Encrypted end to end.** Every frame is sealed with AES-256-GCM using the group key, with replay
  protection that survives reboots.
- **Any link.** Short-range radio (ESP-NOW), long-range LoRa on supported boards, or a wired
  UART / RS232 cable link. Use them side by side, or cable only.
- **One Radio menu.** Every board's Bluetooth, signal, channel and long range mode in one place. A new channel or
  long range setting goes to the whole group at once, and a board that was off at the time finds the group by itself.
- **Fail-safe outputs.** Outputs start off at power-up and switch off again if the board driving
  them goes quiet. Starters need the button held, stop after 10 seconds of cranking, can be blocked while the
  engine runs, and need a fresh press after any fault. Opposite outputs (up and down, in and out) never run together.
- **Acknowledged switching.** Receivers answer every input event once the output has switched, and the sender
  resends within 30 ms until one does. A vehicle's brake switch goes first and repeats while it's held. After every power-up, boards prove to each other they're live before their heartbeats
  are trusted, so recorded traffic can't be played back.
- **Secret switch sequences.** Presses, half-second holds and "keep it held" steps on the site's own switches,
  with time limits; steps on different boards can make a sequence need two people. Used to open pairing, for
  **Ghost Start** on vehicles, **Ghost Switch** on everything else (outputs such as a starter or gate stay off until the sequence is done) and to clear a
  vehicle's paired phones. Any sequence can be exported as a one-page PDF, optionally password protected.
- **Rules, in words.** Each board's rules read as "when this input does this, and these hold, then that output does that". Change a preset's
  rules or add your own: wait until an input has been on for a while, only between two times of day, only while another output is on, or on a
  sensor reading (voltage or 4-20 mA) with a lower and upper level. The phone sets the boards' clocks, and they pass the time on to each other.
- **Pairing lock (optional).** Once on, a board's Bluetooth only opens after its pairing sequence, or Keep open in another board's Radio menu. The USB cable
  always works.
- **Link testing.** Try every input from the phone, see the signal both ways, measure roughly how far apart
  boards are, map the range, or leave a test running on the board for up to 24 hours and collect one log of the link, both boards'
  health and everything that happened. Dropouts are timed, with the cause.
- **At-a-glance status.** One LED, one colour per meaning, with an animated Troubleshooting page in the app.
- **Recoverable.** Groups and keys are backed up encrypted with a 12-word recovery phrase.
- **Discreet mode.** On by default: hides the hardware's make and model from anyone looking over your shoulder.

## How it works

```
 ┌──────────── group "Workshop" (shared AES-256 key) ────────────┐
 │                                                               │
 │   RatTX                     RatTRX                  RatRX     │
 │   door switch  ──radio──▶   button + buzzer  ──▶   siren      │
 │                             ◀──cable (RS232)──▶    relay      │
 └───────────────────────────────────────────────────────────────┘
```

1. **Roles.** A board is a **RatTX** (inputs only), **RatRX** (outputs only), **RatTRX** (both) or a
   **Ratwire** vehicle board.
2. **Groups.** Boards in a group share a key. Each input change goes out as an encrypted event, and every
   board sends a heartbeat every few seconds.
3. **Wiring map.** Each board keeps its own map: *when board X's input n is on, do this to my output m*.
   Modes include follow, pulse and toggle, plus the vehicle modes below.
4. **Change it any time.** Roles, pins and maps are configuration, not firmware: change them from the
   app without reflashing.

## Ratwire: vehicle features

Choose a vehicle type (motorcycle, car / ute, trailer / caravan, truck) and tick the features you want. The app
picks the pins and builds the wiring map.

| Area | Features |
|---|---|
| **Lights** | Indicators with self-cancel, hazards, headlight on with ignition, high beam, flash-to-pass, daytime running lights, tail light, brake light (with optional attention flashes), aux / spot lights, fog lights, light bar, follow-me-home, reverse lights, reverse camera, interior light |
| **Controls** | Horn, ignition / main power relay, push-button start, start only with clutch in or in neutral, kill switch, side-stand cut-out |
| **Body** | Central locking, welcome lights on unlock, boot release, power window |
| **Comfort** | Heated grips, heated seat, USB / accessory power with ignition |
| **4WD & camping** | Camp lights, camp mode, winch, air compressor, diff lock |
| **Trailer** | Trailer lights, trailer reverse lights, breakaway alarm, interior light on the door |
| **Security** | Hidden kill switch with a secret code |
| **Truck** | Beacons, work lights, reverse alarm, air horn, exhaust brake, PTO, headboard light bar |
| **Custom** | Your own features on any vehicle type: a switch, an output and what it does, as many as the board has pins for |

Behind the scenes the firmware supports flashing, flash-while-held, brake strobe, stepped levels (for
heaters), delayed off, one-button gestures (short, long, multi-press) and interlocks (for example "start
only when the clutch is in").

## Supported boards

| Board | Notes |
|---|---|
| ESP32-S3 DevKitC (N16R8) | The everyday board. RGB status LED. Use the left USB port for the app |
| Seeed XIAO ESP32S3 | Thumbnail-sized, for tight spaces |
| Heltec Wireless Stick Lite V3 | LoRa |
| LilyGO T3-S3 | LoRa (SX1262) |
| LilyGO T-Connect Pro | LoRa (SX1262), DIN rail, 12-24 V, built-in relay |
| M5Stack AtomS3 Lite / AtomS3R | Compact, enclosed |
| KinCony KC868-A6 / A8 / A16 (v3) | Relay controllers for panels and cabinets |

## Status light

One colour, one meaning. The pattern only says how urgent. The app's Troubleshooting page shows each one animated.

| Light | Meaning |
|---|---|
| Green heartbeat | Running, all good |
| Blue, slow blink | Not set up yet |
| Blue heartbeat | Bluetooth open, or a phone connected |
| Amber heartbeat | Running with encryption off |
| Red, solid | Something on the board failed (for example the radio) |
| Red, fast blink | A partner board has gone quiet |
| White flash | Message sent or received |
| Red, blue, green cycle | Pairing open (setup only) |
| Check colour, flashing then solid | Bluetooth setup: matches the phone; flashing = press BOOT, solid = done |

## Getting started

1. **Install the app.** Each release of this repo carries the signed Ratcomms APK.
2. **Connect a board.** Plug it in with a USB data cable (and an OTG adapter if your phone needs one) and tap
   **Scan OTG USB interface**, or switch it on near your phone and tap **Scan Bluetooth interface**.
3. **Install the firmware** when the app offers it. The app carries the latest firmware for every
   supported board.
4. **Follow the wizard:** role, pins, group. Repeat for the next board in the group.
5. **Back up** your groups (a connected board's page, then **Board**, then **Backup**) so a lost phone doesn't mean re-pairing every board.

**From a Linux laptop:** each firmware release also includes `ratcomms-flasher_<version>_all.deb`.
Install it and run `ratcomms-flash` to wipe a board and load the firmware, ready for Bluetooth setup.

## Security

| | |
|---|---|
| **Link encryption** | AES-256-GCM per frame. The header (group, sender, counter) is authenticated too |
| **Replay protection** | Per-sender counters that only move forward, kept across reboots |
| **Bluetooth setup** | ECDH P-256 key agreement, sealed with AES-256-GCM, plus a physical BOOT press and a matching check colour |
| **Bluetooth changes** | Commands are signed with the group key against a one-time challenge. Bluetooth can't move a board to another group |
| **Keys on the phone** | Sealed with an Android Keystore key |
| **Backups** | AES-256-GCM, key derived from a 12-word recovery phrase (PBKDF2-SHA256, 210,000 rounds) |

Known limits: members of a group share one key, so any board in a group can speak for the others. The
USB port has no password, so physical access means control: mount boards inside enclosures.

## Repository layout

```
ratcomms/            Android app (plain framework Java, minSdk 26)
  art/board/         Generator for the board drawings shown in the app
firmware/            ESP32 firmware (PlatformIO, Arduino); profiles.py makes the app's board profiles
  src/               Firmware source: link encryption, router, Bluetooth setup, LED, buses
  test/              Host tests (frame crypto, router, Bluetooth setup, Wiegand), run on a PC
  laptop/            ratcomms-flash, the Linux flasher
docs/                Product spec PDF and its source (docs/spec)
.github/workflows/   build.yml (app), firmware.yml (firmware + .deb), smoke-test.yml
```

Full product spec (what's built, what's planned): [`docs/Ratcomms-Spec.pdf`](docs/Ratcomms-Spec.pdf). Vehicles only: [`docs/Ratwire-Spec.pdf`](docs/Ratwire-Spec.pdf). Every feature and how far it has been tested: [`docs/Feature-Map.pdf`](docs/Feature-Map.pdf) (from `docs/spec/features.json`).

Firmware details (USB protocol, commands, pin rules, per-board notes): [`firmware/README.md`](firmware/README.md).

## Building

Everything builds in GitHub Actions on every push to `main`:

- **Firmware**: `firmware.yml` builds every board, publishes `ratcomms-fw-b<run>` with full images
  (`ratcomms-<board>.bin`, flash at 0x0) and the laptop flasher, then rebuilds the app so it carries the new firmware.
- **App**: `build.yml` builds and signs the APK and publishes `ratcomms-v3.<run>`.

Firmware host tests run on any Linux machine with `libmbedtls-dev`:

```sh
cd firmware/test
g++ -std=c++17 -I../src test_packet.cpp ../src/packet.cpp -lmbedcrypto -o t && ./t
g++ -std=c++17 -I../src test_claim.cpp  ../src/claim.cpp  -lmbedcrypto -o t && ./t
g++ -std=c++17 -I../src test_router.cpp ../src/router.cpp -o t && ./t
g++ -std=c++17 -I../src test_rules.cpp ../src/router.cpp -o t && ./t
```

---

<div align="center">
<sub>Ratcomms · Ratwire · Ratdeck · Ghostwire. Private repository, all rights reserved.</sub>
</div>
