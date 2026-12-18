# RatRX 8-output board (draft 6)

**Draft: not reviewed, not built, not tested. Do not order.** There is no board layout yet, only the schematic and parts list.

| File | What it is |
|---|---|
| `rx8-schematic.pdf` | The schematic, 4 pages. Page 4 is one output; the board has eight the same |
| `rx8.kicad_sch` | Open this in KiCad 7 or newer to edit |
| `rx8-parts.csv` | Parts list |

Outputs only, 9-36 V in, 15-20 A per output, 80 A for the whole board (draft limit). It's our own circuit; the moto32
files in `../reference/moto32` were the starting point. Decisions and fault rules are in that folder's `NOTES.md`.

The [2-output board](../rx2) is being built first, to prove the output circuit cheaply.

## How it works

- **Battery in:** surge clamps, then two MOSFETs and a controller that block a reversed battery. Use a main fuse at the battery.
- **5 V supply:** runs the ESP32 board and the lights. JP1 picks "with ignition" (the normal setting, agreed) or "always on". The ignition wire only powers the
  electronics up; it isn't a switch input. It stops the board draining the battery, and gives a locked output its
  fresh try at each start.
- **Each output:** ESP32 pin -> BTH50030-1LUA switch -> blade fuse -> push-in terminal (crimp a ferrule on the wire). The load's other wire goes to chassis or battery
  negative, not to this board.
- **Current sense:** one ESP32 analogue pin per output, about 59 mV per amp. Eight fit directly, so this board needs no
  multiplexer; 12 and 16 outputs will.
- **Temperature:** a sensor (TH1) between the output switches, read on GPIO 3. Every RX board uses the same pin. GPIO 3 is also a JTAG
  select pin, but the chip ignores that unless a one-time setting is burned in, so don't burn `STRAP_JTAG_SEL`.
- **LIN and CAN:** both fitted for wired links between boards. The firmware for them isn't written yet. Close JP3 on the two boards at the
  ends of the CAN cable.

## Starting up after a power cut

The development boards sometimes power up in the chip's install mode, or don't start at all. The BOOT pin (GPIO 0) read low at power-up when
this was caught on the bench, 19 Dec 2026.

- **On the drawing:** R13 (10k) pulls GPIO 0 up to 3.3 V, and C22 (1 uF) on RST holds the chip in reset until the supply is steady.
- **Watchdog (draft 6):** U7, a TI TPS3431-Q1, resets the ESP32 if the firmware stops tapping it or never starts: after about 12 s, then every 12 s
  until it does. All outputs are off during a reset.
  - Tap: GPIO 46, a short high pulse about once a second. R15 holds it low at power-up, which the chip needs on that pin.
  - Pause: GPIO 48, pulled low by the app during a USB install. Never drive it high. It's also wired to the dev board's own light.
  - JP4 switches the watchdog off for the bench. **Today's firmware doesn't tap, so close JP4 until it does,** or the board restarts every 12 s.

## ESP32 pins

| Output | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 |
|---|---|---|---|---|---|---|---|---|
| Switch (on = high) | 11 | 12 | 13 | 14 | 15 | 16 | 17 | 21 |
| Current sense | 1 | 2 | 4 | 5 | 6 | 7 | 8 | 9 |

Board temperature 3, battery voltage 10, sense enable 42, status lights 47, LIN TX 39 / RX 40 / EN 41, CAN TX 18 / RX 38.

## Checked so far

- Every connection, by exporting the netlist and checking it against the intended circuit.
- Pinouts and key ratings of the output switch, reverse-polarity controller, 5 V converter and LIN chip against datasheet summaries.

## Still to do before ordering

1. Review by someone experienced with automotive power electronics.
2. Run KiCad's electrical rules check (not available in the tool used to make this).
   Have the watchdog reviewed with the rest, above all the reset pin: U7, R14 and C22 together with the dev board's own reset parts.
3. Draw the BTH50030-1LUA and Phoenix terminal footprints from their datasheets, plus the ESP32 socket, J3 and J4.
4. Confirm the surge protection with a 24 V truck load dump. The clamps and 440 uF of capacitors are a starting point. Nothing on the
   battery side is rated above 60-75 V.
5. Confirm the two parallel MOSFETs suit the controller. Their gate threshold (up to 3.8 V) is above its 2 V guideline,
   and they aren't automotive graded. An automotive equivalent is better for a product.
6. Settle the 80 A total, then the copper, heatsink and connectors to carry it.
7. Measure the ESP32 board's pin row spacing; clones differ.
8. Choose vibration-proof mounting. A socketed board is for testing only.
9. Pick final part numbers and check stock and price for everything marked "any to spec".

Current limits in the app will be approximate: allow roughly 10% until each output is calibrated.
