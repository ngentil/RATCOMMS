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
- LIN and CAN for wired links. CAN added 17 Dec 2026 as an option between RatTX and RatRX
- Power boards are RatRX only (outputs, no switch inputs); this replaces the earlier one-design-for-both idea
- Versions with 2, 4, 8, 12 and 16 outputs, for different jobs
- Every output self-resetting and rated 15-20 A, with an LED each
- First prototype: the 2-output version, as a carrier socketed for the ESP32-S3 DevKitC N16R8
- Supply input 9-36 V (decided)

## Output design (draft)

- One output circuit, proven once, then repeated for each version. The firmware already handles up to 16 outputs.
- Supply: 9-36 V, so one design covers 12 V and 24 V vehicles.
- Candidate switch: Infineon BTH50030-1LUA, one per output. 12-54 V nominal, 6-60 V extended, 70 V absolute max,
  22.5 A minimum nominal at 85 C on a 4-layer board, 3.3 V logic input, current sense. Not bought or tested.
  (BTS7002-1EPP was dropped: it stops at 28 V.)
- It latches off after a fault, so resetting it is up to the firmware (see Fault handling).
- It trips at 55 A or more, which protects the chip, not thin wiring. Needs a per-output current limit in firmware
  from the sense pin, with wiring and fuses sized to suit.
- PWM is limited to 100 Hz: on/off and flashing are fine, smooth LED dimming may not be.
- Reverse polarity isn't covered by the datasheet summary we read: protect the whole board.
- Current sense: 8 outputs fit directly on the ESP32-S3. 12 and 16 outputs need an analogue multiplexer.
- The 3.3 V supply must survive 24 V vehicle surges, so use a converter rated about 65 V or more, plus a surge clamp.
- Total current needs its own limit: 16 outputs x 20 A = 320 A, too much for one feed. Set a whole-board
  rating per version, with the main fuse to match.
- Rough heat in the switches alone, chips hot (up to 7 mOhm): about 1.6 W each at 15 A and 2.8 W at 20 A. All 16 at
  20 A is about 45 W, so the big versions need a real heatsink or a lower total.

Open: whole-board current for each version?

## First test: 2 outputs

Changed from 8 outputs to keep costs down. Draft schematic and parts list: [`hardware/rx2`](../../rx2).
The 8-output draft is kept in [`hardware/rx8`](../../rx8) for later.

- Real loads on a 12 V vehicle. 24 V testing comes later; the board is still designed for 9-36 V.
- Fuse every output for the first run, so a wiring mistake blows a fuse and not a chip.

## Later: the finished, potted version

- Solder an ESP32-S3-WROOM-1U N16R8 module straight onto the board instead of socketing a dev board. The 1U has an antenna
  connector, so the antenna can sit outside the epoxy.
- The board then needs its own USB port, 3.3 V supply, and a boot button or test pads.
- Epoxy traps heat: use a heat-conducting compound, with the output switches on a metal base or heatsink.
- Keep fuses, USB and connectors outside the epoxy.

## Connections and look (agreed)

- Look: like the moto32 (`PCB_TOP.png`). Compact, output terminals down one edge, light and label beside each, switches in a row next to
  them, ground studs top and bottom, battery positive in a corner. Its circuit isn't being copied.
- Outputs: Phoenix Contact push-in, SPT 5/ 2-H-7,5-ZB (1719192), 41 A, up to 6 mm2 with a ferrule. The moto32's KF239 is too small.
- Battery positive: one M8 stud, fused at the battery. Ground: two M6 studs, which also mount the board.
- Loads earth to the chassis, so the board's own ground carries little current. It doesn't need cable as heavy as the positive.
- Reverse battery: stays blocked (nothing turns on, nothing is damaged). A works-either-way bridge was considered and dropped.

## CAN (agreed, firmware not written yet)

- For sending data between RatTX and RatRX. Two wires twisted together, CAN H to CAN H and CAN L to CAN L. The boards share ground through
  the chassis; for a trailer or an isolated mount, run a ground wire as well.
- TJA1051T/3 transceiver and SZNUP3105L surge protector, both suited to 24 V vehicles. CAN TX = GPIO 18, CAN RX = GPIO 38.
- JP3 switches in the 120 ohm termination: closed on the two boards at the ends of the cable, open on any in between.
- GPIO 38 drives the on-board light on some genuine DevKitC v1.1 boards. Harmless, the light may just flicker.
- Both ends need a CAN chip, so the RatTX board needs one too. Dev boards can use a 3.3 V CAN module on the bench.

## Fault handling (agreed, not built yet)

1. Each output has its own current limit, set in the app. The firmware reads the chip's current sense and switches the
   output off above that limit. The chip's own trip (55 A or more) is fixed and only a backstop.
2. After a fault, the firmware resets the output and tries again a few times.
3. If it keeps faulting, that output is locked off and the app shows "Output faulty". The other outputs keep working.
4. Each time the vehicle starts, a locked output gets one fresh try. If it faults again, it locks again.

5. Each output has one RGB status LED on the board, in place of separate "on" and fault LEDs. It turns red when the
   output goes over the limit set in the app, and stays red while the output is locked off.
6. The starter output is the exception: it never retries by itself. A fault switches it off and locks it straight away,
   and it only runs again when start is pressed again. Power-up never turns it on by itself either.

Suggested colours, following the one-colour-one-meaning rule (can change in firmware at any time):

| LED | Meaning |
|---|---|
| Off | Output off, no fault |
| Green | Output on, all good |
| Amber | Warning: close to its limit |
| Red, flashing | Over the limit, retrying |
| Red, solid | Locked off: output faulty |

Use addressable RGB LEDs, chained so the whole row needs one ESP32 pin. The LEDs show what the firmware reports, so
they are not proof that a terminal is dead: always check with a meter.

To settle: how many retries and how far apart, and how long a starting surge (bulbs, motors) is allowed above the limit.

## Heat protection and learning (agreed, not built yet)

Every RX board has a temperature sensor (TH1, 10k NTC) between the output switches, always on GPIO 3. The full plan (stages, learning,
app page) is in the Ratwire spec, section 6: `docs/Ratwire-Spec.pdf`.

- The sensor shows the board's temperature now; each output's current shows the heat that's coming.
- Warn first, then switch off auxiliary functions one at a time to reduce power draw and heat soak, and show it in the app. Essential outputs (headlight, ignition, brake lights, indicators, engine
  needs) are never switched off for heat by the firmware; only the chip's own cut-out can do that.
- Learning can only make it act earlier, never later.
- The ESP32-S3 N16R8 is rated to 65 C surroundings (85 C with PSRAM ECC on), less than the output switches. It matters most for the
  potted version. The WS2812B lights need checking too.

## Worth reusing

- The 8 input / 8 output layout idea
- USB-C section
- Not the 3.3 V supply: its AP63203 stops at 32 V, below our 36 V

## LIN or CAN (agreed 18 Dec 2026)

- **Both stay on the boards**, as in draft 4. The builder picks per vehicle: CAN for noisy setups, long runs or fast updates, LIN where one data wire is simpler.
- Ratlock uses LIN, so it only needs three wires.

## RatTX board (agreed 18 Dec 2026, not designed yet)

- As tiny as possible, aiming for about matchbox size: it only reads switches and sends messages, so no high-current parts.
- Potted, with the wires coming straight out to splice into the loom. Needs good strain relief where they leave the potting.
- **Bluetooth antenna (18 Dec 2026): a tiny whip sticking out of the potting**, at the opposite end from the wires so it isn't taped into the loom. About 31 mm of exposed wire (quarter wave at 2.4 GHz), insulated, with strain
  relief where it leaves. Epoxy over an antenna detunes it, so the whip itself stays outside. Only a few metres of range needed.
  - The module with an antenna connector has no pad for a bare wire, so use a ready-made whip on a very short lead, plugged in before potting.
  - It must stand clear of metal and not be taped into the loom. Inside a metal headlight it won't get out well: use a longer lead there.
  - The module's radio approval only covers certain antennas. Pick one its maker lists, or of the same type with no more gain, or it may need testing again.
  - Tune the length on a potted sample: the epoxy and the small board both shift it.
- **Wire colours (18 Dec 2026): every wire its own colour**, table in the Ratwire spec, section 7. Solid = power (red), ground (black) and links;
  striped = inputs, similar jobs sharing a main colour. (All-black inputs were considered and dropped the same day.)
  - To check before settling: thin automotive wire in all 20 striped combinations, at a sane price for small runs.
- The app shows the wire's right when that switch is pressed. Simple enough for someone with no wiring knowledge.
- One input for a wheel speed sensor (fast pulses, so not filtered like a switch), and a power feed for it. See the Ratwire spec, section 9.
- Number of wires doesn't matter, since they're a spliced tail and not terminals. So one TX has every input, dash ones included: about 28 wires
  for a motorcycle. Unused ones are capped off.
- The CAN port does one job per bike: on a newer bike it only listens to the bike's own CAN (never sends) and the boards talk over LIN; on an
  older bike it's free for the boards. No second CAN chip.

Motorcycle TX inputs, 20 in all (18 Dec 2026):

| No. | Input | Can be |
|---|---|---|
| 1-12 | Left indicator, right indicator, horn, headlight, high beam, brake (front and rear on one wire), start, heated grips, clutch, neutral, side stand, oil pressure | Switch |
| 13-14 | Wheel speed, engine revs (a coil wire spikes to hundreds of volts: needs its own protection) | Fast pulses |
| 15-17 | Gear position, engine temperature, fuel level | Voltage or plain switch, chosen in the app |
| 18-19 | Spare | Voltage or plain switch, chosen in the app |
| 20 | Spare | Plain switch |

- Inputs 15-19 need one circuit that suits both: a pull-up works for switches to ground and for resistance senders (temperature, fuel), but it must be
  weak enough not to skew a gear sensor that puts out its own voltage. Put them on ADC1 pins.
- Other wires, about 8: 12 V, ground, LIN, CAN H, CAN L, Ratlock power and ground (it shares LIN), wheel sensor power. About 28 in total.
- **Every switch input is a dry contact (18 Dec 2026): no voltage, it just connects the wire to ground.** To be marked on every switch input in the app, and on
  the product label and wiring guide. Many factory switches (often brake, horn and lights) feed 12 V: the 12 V side comes off and goes to ground instead.
  Oil pressure and neutral switches usually go to ground already. The inputs must still survive voltage by mistake (up to 36 V, below), because someone will do it.
- Gauge and pulse inputs have their own wiring rules too (table in the Ratwire spec, section 7). Design to: gauges 0-36 V, revs from a tacho wire or
  coil low-voltage side. Confirm the limits in the app and on the label once the circuits are drawn.
- **One input design for 12 V and 24 V (agreed 18 Dec 2026, replaces 0-16 V): 9-36 V supply, and all 20 inputs protected to 36 V continuous** plus
  vehicle spikes, so bikes, cars and trucks share the same circuit and parts. Trucks still get their own board later (more inputs, J1939, terminals).
  - Spikes go well above 36 V (a 24 V truck load dump especially): size the clamps and series resistors for that, not for 36 V.
  - A 12 V battery can dip below 9 V while the starter turns. The TX must not restart then, or the start signal drops out: needs a supply
    that runs lower than 9 V or enough stored charge to ride through.
- **Two gauge ranges (18 Dec 2026):** 15 (gear) and 18 (spare) read 0-5 V in fine detail; 16 (temperature), 17 (fuel) and 19 (spare) read 0-36 V. The
  split is a proposal. All five can still be plain switches, and all still survive 36 V: the fine ones just read as full. Sensors that are only a
  resistance to ground read better on the fine range, so check whether temperature and fuel should have it too.
- **Find a wire:** touch a loose input wire to ground and the app says which one it is. Needs a pull-up on all 20 inputs, including the gauge ones
  (theirs switches on for this) and the two pulse ones (check the coil protection on revs still lets it work). The sensor power wire must survive
  being shorted to ground, because someone will touch it by mistake.
- **The 0-36 V gauge inputs:** two-resistor divider to the ADC, high resistance so it doesn't load the bike's own gauge, plus a series resistor and
  clamp for spikes. Expect useful detail of roughly 50-100 mV, coarser than a 12 V only design,
  which is why two inputs have the 0-5 V range. To work out:
  - The pull-up for switches and resistance senders has to switch off for voltage signals, and must not feed back when 12 V or 24 V is on the wire.
  - Fuel senders are often only 10-180 ohm, so a weak pull-up gives a tiny reading. Needs its own measuring range.
  - Some older gauges are fed pulsing voltage: average it in firmware.
- **The same input design goes on our own Ratcomms building boards too (decided 18 Dec 2026)**, for switch and voltage inputs. 4-20 mA loop sensors
  don't go on these inputs. **Ratloop goes on the Ratcomms board for now (18 Dec 2026)**, not a board of its own, on two of the inputs (agreed).
  - **The Ratcomms board is set up in software (18 Dec 2026):** the hardware for every input type is on the board and the app picks what each terminal does.
    Every input: switch or voltage. Two: loop as well, with the sense resistor switched in by the chip. It must default to off (not loop) at power-up,
    so a 24 V signal never meets the resistor by accident.
  - Pin count is the limit: the S3 only has 10 analogue pins that work with the radio on, so more voltage inputs than that need an extra reader chip. Compare with a
    ready-made software-configurable I/O chip (e.g. AD74413R, 4 channels: voltage, current in or out, switch), which would also do the loop output. Check price.
  - **Separate TX and RX boards, always (18 Dec 2026)**, same as Ratwire: outputs are the costly part. A combined board only for a special job. The loop
    output therefore lives on the RX.
  - To work out: 24 V straight onto a loop terminal would cook the sense resistor, so it needs current limiting. Many loop sensors want about 24 V, so
    a board fed 12 V needs a step-up or a separate supply. Decide whether the chip's own reader is accurate enough or it needs a better one.
  - The current output on the RX costs more than the input: leave the space on the board and only fit the parts when a job needs it.
- Pin count on the S3 N16R8: 27 safe to use, less 7 for LIN, CAN, status light and battery voltage, leaves 20.
- **Watchdog on RatTX too (agreed 19 Dec 2026):** same chip, pull-up and reset delay as RatRX, in the first drawing, not added later. It taps on GPIO 46, which isn't one of
  the 27, but pauses on GPIO 48, which is. To keep 20 inputs, move the status light to GPIO 3 (safe unless `STRAP_JTAG_SEL` is burned, as on RatRX).
- **App and firmware, for a later build:** lift the 16-input limit (it's in the messages between boards), add voltage inputs, and a "Use as" choice on
  15-19 (its gauge, or a plain switch).

- Gear can also be worked out from revs against speed, and battery voltage is measured on the board, so neither has to have a wire.
- The bike's own kill switch and side stand cut-out stay wired as they are. The TX may read them, but stopping the engine never depends on it.

## Starting up every time (agreed 19 Dec 2026)

For every board of ours: Ratwire RatTX and RatRX, and the Ratcomms boards.

- **Seen on the bench:** development boards powering up in the chip's install mode (GPIO 0 read low), and now and then not starting at all. Firmware
  can't fix it, because none is running. The likely cause is the chip's weak pull-up on GPIO 0 losing the race at power-up. Not proven.
- **R and C:** 10k from GPIO 0 to 3.3 V, 1 uF from the reset pin to ground. Drawn on rx2 and rx8 in draft 5. On a soldered-in module the reset pin also
  needs its own 10k pull-up, which the development board already has.
- **Watchdog chip:** TI TPS3431-Q1 (TPS3431SQDRBRQ1), rated for vehicles, -40 to 125 C. Drawn on rx2 and rx8 in draft 6. Resets the ESP32 when the firmware
  stops tapping or never starts. Nothing built or tested.
  - **Time:** 150 nF gives about 11.7 s (9 to 14 s with tolerances). The datasheet's formula is 77.4 x nF + 55 ms. It keeps trying: not spelled out in the
    datasheet, but a user on TI's forum measured the repeat. Check it on the first board.
  - **Tap on GPIO 46:** a boot pin that must be low at power-up, so it has a pull-down. **Pause on GPIO 48:** pulled up, so the watchdog is on unless something
    holds it low. The app can do that through the chip's installer, and any reset lets go of it, so it can't be left off by mistake.
  - **470 ohm to the reset pin** keeps the current from C22 to about 7 mA. The chip's limit is 10 mA.
  - **On both ends, always:** the same part and pins go on RatTX (pin plan in its notes above) and on the Ratcomms TX and RX boards.
  - To check: cranking dips. The chip runs down to 1.8 V, but the 5 V and 3.3 V supplies decide whether the ESP32 rides through.
- **Test on the first boards:** 100 power cuts, then freeze the firmware on purpose, then a USB install with the watchdog on.

## Changes

- 17 Dec 2026: imported as a starting point. No design changes yet.
- 17 Dec 2026: power boards are RX only, in 2/4/8/12/16 output versions, all outputs 15-20 A.
- 17 Dec 2026: supply is 9-36 V. Candidate switch changed to BTH50030-1LUA.
- 17 Dec 2026: first prototype is the 8-output board, tested on real 12 V loads. Fault handling agreed.
- 17 Dec 2026: added a red fault LED per output.
- 17 Dec 2026: starter output locks on the first fault, no automatic retry.
- 17 Dec 2026: the fault LED is now one RGB status LED per output.
- 17 Dec 2026: draft 1 of the 8-output schematic and parts list, in `hardware/rx8`.
- 17 Dec 2026: the board powers up from an ignition wire (agreed). A jumper allows always on.
- 17 Dec 2026: first prototype changed to 2 outputs, in `hardware/rx2`. Plan for the potted version added.
- 17 Dec 2026: temperature sensor added to both boards (draft 2), with the heat protection and learning plan in the spec.
- 17 Dec 2026: heat only switches off auxiliary functions, never essential ones.
- 17 Dec 2026: draft 3. Phoenix push-in output terminals, M8 positive and two M6 ground studs, moto32-style layout.
- 17 Dec 2026: draft 4. CAN bus added to both boards, next to LIN.
- 17 Dec 2026: quote pack for the 2-output board in `hardware/rx2/pcbway`. Found: the SMBJ58A can clamp above the 65-70 V chip ratings (to review), and BTH50030-1LUA has a 39-48 week lead time when out of stock.
- 18 Dec 2026: dropping LIN was considered and decided against. Both LIN and CAN stay, so draft 4 is unchanged. RatTX and Ratlock notes added.
- 19 Dec 2026: draft 5. BOOT pull-up and reset delay added to both boards, so they start after every power cut. Watchdog chip agreed, not drawn yet.
- 19 Dec 2026: draft 6. Watchdog chip (TPS3431-Q1) drawn on both boards.
