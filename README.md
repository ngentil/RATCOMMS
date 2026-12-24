<div align="center">

<img src="docs/img/rat.svg" alt="A gnarly rat" height="96"><br>
<img src="docs/img/banner.png" alt="Ratcomms: encrypted wireless switching, set up from your phone" width="100%">

**Make a switch, sensor or button in one place work a light, siren, gate or relay in another.**<br>
No hub. No cloud. No subscription.

[<img src="https://img.shields.io/badge/Download-Ratcomms.apk-D9A35B?style=for-the-badge&labelColor=121214" alt="Download Ratcomms.apk" height="44">](https://github.com/ngentil/RATCOMMS/releases/latest/download/Ratcomms.apk)<br>
<sub>Always the newest build. [Older builds](https://github.com/ngentil/RATCOMMS/releases)</sub>

[**Get started**](#get-started) · [**Supported boards**](#supported-boards) · [**Product spec**](docs/Ratcomms-Spec.pdf)

![App](https://img.shields.io/badge/app-Android%208%2B-D9A35B?labelColor=121214)
![Boards](https://img.shields.io/badge/boards-ESP32--S3-D9A35B?labelColor=121214)
![Encryption](https://img.shields.io/badge/encryption-AES--256--GCM-D9A35B?labelColor=121214)
![Status](https://img.shields.io/badge/status-in%20development-6CCB7F?labelColor=121214)

</div>

## How it works

<img src="docs/img/how.png" alt="A RatTX board reads inputs and sends an encrypted message to a RatRX board, which switches its outputs and answers back" width="100%">

The RatRX answers once its output has switched, and the RatTX keeps resending until it hears back.

## What you can do with it

| | |
|---|---|
| **Gates and doors** | Open, close and release from buttons, card readers or keypads |
| **Alarms** | Motion, door and panic inputs, sirens and lights, arm and disarm with a key switch |
| **Pumps and generators** | Start, stop and float switches, with run times and automatic shut-off |
| **Anything else** | Start from a blank board and name your own inputs and outputs |

## Why Ratcomms

- **Your phone is the only tool.** The app installs the firmware, tells you which pin to wire, and checks each switch as you go.
- **Radio or cable.** Short-range radio on every board, LoRa on boards that have it, or a wire between the two.
- **Private by design.** Messages are encrypted by default, and each pair of boards gets its own key.
- **You choose what happens when a link drops.** Each output can be set to fail safe or fail secure.
- **Rules without code.** Schedules, time limits, delays and "only while this is on", picked from a list.
- **Prove it before you leave.** Link test, walk test, range, heat map, and a test that logs for up to 24 hours.
- **Secret switch sequences.** Keep a gate or relay locked until someone presses the right switches in the right order.
- **Update from the phone.** By USB, by Bluetooth, or through one board to the others.

## Get started

You need an Android phone (8 or later), two [supported boards](#supported-boards) and a USB data cable.

1. **Install the app:** [download Ratcomms.apk](https://github.com/ngentil/RATCOMMS/releases/latest/download/Ratcomms.apk) on your phone and open it.
2. **Plug in the first board** and tap **Scan OTG USB interface**. Install the firmware when the app offers it.
3. **Set it up as the RatTX.** Pick the job, then wire and test one input at a time.
4. **Plug in the second board** and set it up as the RatRX. The app pairs the two.
5. **Back up your groups** from the Board menu, so a lost phone doesn't mean starting again.

**Flashing from a computer?** Download `Ratcomms-Flasher.html` from the newest [firmware release](https://github.com/ngentil/RATCOMMS/releases) and open it in
Chrome or Edge. It has the firmware inside, installs or updates a board over USB, and works offline on Linux, Mac and Windows.

> [!WARNING]
> Boards switch low-voltage signals only. Use a suitable relay for the load, and have a licensed electrician do any mains wiring.
> With a wireless-only link, an output can stay on or shut off if the radio drops out. Fit an isolator you can reach.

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

<details>
<summary><b>What the status light means</b></summary>

One colour, one meaning. The app's Troubleshooting page shows each one animated.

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

</details>

## Security

| | |
|---|---|
| **Between boards** | AES-256-GCM on every message, with a separate key for each RatTX and RatRX pair on new jobs |
| **Replays** | Recorded messages are refused, even after a power cut |
| **New boards over Bluetooth** | Encrypted, with a button press on the board and a matching check colour |
| **Keys on the phone** | Sealed with the phone's own Android Keystore |
| **Backups** | Encrypted on the phone and unlocked with a 12-word recovery phrase |

**What it doesn't stop:** radio jamming, or someone with a cable and access to the board. The USB port has no password yet, so
mount boards inside a locked enclosure.

## Project status

Ratcomms is in active development. The features above are built, and bench testing on real boards is under way. The
[feature map](docs/Feature-Map.pdf) lists every feature and how far it has been tested.

## Where it's heading

Ratcomms started as one switch working one relay. It's growing into a way to run a whole site. None of this is built yet:

| | |
|---|---|
| **RatGW gateway** | An optional board on a network cable that keeps the site's log and shows its status in plain words. Can send it to your own server (`server/`) or a private GitHub repo. Built, not tested on the real board yet |
| **See it from anywhere** | The log and status sent to your own server as things happen, or to a private GitHub repository |
| **Ask an AI assistant** | "Is the front gate open?", through the open MCP standard, with whichever assistant you use |
| **Control, with limits** | Only the outputs you allow, with a yes on your phone for gates, doors, locks and disarming |

It stays optional. Without a gateway or internet, the boards work exactly as they do now.

## The family

| | |
|---|---|
| **Ratcomms** | The platform: the phone app, the board firmware and the encrypted link |
| **Ghostwire** | Card readers and keypads linked to their controller with no cable |
| **Ratdeck** | Control panels for generators, pumps and sheds. *Coming later* |
| **[Ratwire](https://github.com/ngentil/RATWIRE)** | The same technology for vehicles |

## Licence

Copyright (C) 2025-2026 ngentil. [GNU AGPL, version 3](LICENSE) or later (`AGPL-3.0-or-later`).

You can use, change and sell it. If you pass it on, or run a changed version as a service, you have to share your source under the same licence.
It comes with no warranty.

Other people's work keeps its own licence: the [moto32](hardware/reference/moto32) design (MIT), the Gradle wrapper (Apache 2.0), and the libraries the builds download.

---

<div align="center">
<sub>

[Product spec](docs/Ratcomms-Spec.pdf) · [Feature map](docs/Feature-Map.pdf) · [Firmware](firmware/README.md) · [Developing](docs/DEVELOPING.md)

© Ratcomms. Licensed under the [GNU AGPL 3.0 or later](LICENSE).

</sub>
</div>
