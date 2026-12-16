# moto32 v1: starting point for Ratwire hardware

**Do not order or fit this board as is.** It is a reference to design from, and everything is subject to
change. Update this file as decisions are made.

- Source: https://github.com/moto32/moto32-hardware, commit `7cfc8c20639ef3d96d30b11c5dd6e0f125e50ca8`
- Licence: MIT, Copyright (c) 2025 Jakša Tomović. Keep `LICENSE` with these files and anything made from them.
- Everything else in this folder is the original, unchanged. Left out: `3D File/3D_File.step` (23 MB, get it from the source).

## Known faults in v1

Found by reading the schematic and the project's GitHub issues. Not tested on a real board.

| Fault | Why | Fix in our design |
|---|---|---|
| Outputs don't switch off at 12 V | 3.3 V ESP32 pins drive the gates of 12 V P-channel MOSFETs directly (upstream issue #5). The 100k and LED + 1.8k paths also feed 12 V back to the pins | Automotive smart high-side switches, or at least a transistor driver per gate |
| Inputs unprotected | IN1-IN8 go straight from the terminals to the ESP32 pins | Series resistor, clamp and filter on every input |
| Key switch always on | Q1's body diode conducts from VCC (upstream issue #6) | Redesign the ignition-switched supply |
| No fuse or surge protection | The README claims both; neither is in the schematic or BOM | Fuse, reverse-polarity protection and a load-dump rated TVS |

The README's parts table also disagrees with the BOM file and schematic (for example the ESP32 module). Trust the schematic.

## What Ratwire needs that this doesn't have

- An ESP32-S3 with PSRAM (this uses the N4, which has none)
- LIN for the main wired link; CAN later
- Power boards are RatRX only (outputs, no switch inputs); this replaces the earlier one-design-for-both idea
- Versions with 2, 4, 8, 12 and 16 outputs, for different jobs
- Every output self-resetting and rated 15-20 A, with an LED each
- First prototype: a carrier socketed for the ESP32-S3 DevKitC N16R8
- Wide supply input, 9-36 V (idea, not settled)

## Output design (draft)

- One output circuit, proven once, then repeated for each version. The firmware already handles up to 16 outputs.
- Candidate switch for 12 V: Infineon BTS7002-1EPP (one channel, 2.6 mOhm, 21 A nominal, works to 28 V,
  3.3 V logic input, current sense). Not bought or tested. The 21 A is a datasheet figure and depends on board cooling.
- 24 V vehicles need a different part: a 24 V system charges at about 28 V, right at that chip's limit.
- Total current needs its own limit: 16 outputs x 20 A = 320 A, too much for one feed. Set a whole-board
  rating per version, with the main fuse to match.
- Rough heat in the switches alone, all outputs at 15 A: about 0.6 W each, so about 9 W on the 16-output board
  (more when hot).

Open: 12 V only, or 24 V as well? Whole-board current for each version?

## Worth reusing

- The 8 input / 8 output layout idea
- USB-C section
- 3.3 V supply (AP63203), once protected. Its 32 V input limit is below the 36 V idea above

## Changes

- 17 Dec 2026: imported as a starting point. No design changes yet.
- 17 Dec 2026: power boards are RX only, in 2/4/8/12/16 output versions, all outputs 15-20 A.
