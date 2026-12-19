# RatRX 2-output board (draft 6): the first prototype

**Draft: not reviewed, not built, not tested. Do not order.** There is no board layout yet, only the schematic and parts list.

Made first to keep costs down. It uses exactly the same output circuit as the [8-output board](../rx8), so proving it here
proves it for the bigger versions.

| File | What it is |
|---|---|
| `rx2-schematic.pdf` | The schematic, 4 pages. Page 4 is one output; the board has two the same |
| `rx2.kicad_sch` | Open this in KiCad 7 or newer to edit |
| `rx2-parts.csv` | Parts list |
| `layout-brief.md` | Board spec and layout rules, for PCBWay or Flux |
| [`flux/`](flux) | Pack to import into Flux.ai |
| [`pcbway/`](pcbway) | Pack for a layout and assembly quote (not for production) |

9-36 V in, 15-20 A per output, 40 A for the whole board (draft limit).

## Different from the 8-output board

- 2 outputs, and a 40 A main fuse at most instead of 80 A.
- One reverse-polarity MOSFET instead of two in parallel. So this board does **not** prove the parallel pair, the 80 A supply or
  the heat of eight outputs running together.

## Starting up after a power cut

Same as the 8-output board: R13 pulls the BOOT pin up and C22 holds the chip in reset until the supply is steady. U7 is the
watchdog (draft 6): tap on GPIO 46, pause on GPIO 48. Close JP4 until the firmware can tap it. Details in the 8-output README.

## ESP32 pins

Same as the first two outputs of the 8-output board: switches 11 and 12, current sense 1 and 2. Board temperature 3, battery voltage 10, sense enable 42,
status lights 47, LIN TX 39 / RX 40 / EN 41, CAN TX 18 / RX 38.

How it works and what's still to do before ordering: see the [8-output README](../rx8/README.md). The same list applies here.
