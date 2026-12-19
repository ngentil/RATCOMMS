# RatRX 2-output board: layout brief

**Draft 6, 19 December 2026.** Not reviewed, built or tested. There is no PCB layout yet, so nothing here can go to production.

## What it is

A 12 V and 24 V vehicle output board. Two switched outputs, controlled by an ESP32-S3 development board that plugs into sockets. First prototype, for bench and vehicle testing at 12 V.

| Item | Value |
|---|---|
| Supply | 9 to 36 V from a vehicle battery, fused at the battery (40 A maximum) |
| Outputs | 2, each 15 A continuous and 20 A maximum, with a blade fuse |
| Whole board | 40 A maximum |
| Surroundings | Design for 65 C. Open bench board, natural airflow, no fan |
| Parts per board | 92 parts fitted, 15 of them through-hole. See the parts list |

## Board specification

| Item | Starting point (please confirm or improve) |
|---|---|
| Size | 100 x 100 mm or smaller if the heat allows |
| Layers | 4, with a solid ground plane directly under the parts side |
| Copper | 2 oz outer, 1 oz inner. Quote 3 oz outer as an option |
| Material | FR-4, Tg 170, 1.6 mm. Quote 2.0 mm as an option |
| Finish | ENIG, lead-free. Green mask, white silkscreen |
| Via filling | Thermal vias under U101, U201, Q1 and U2. Filled and capped if needed for reliable soldering |
| Test | 100% electrical test. X-ray U101, U201, Q1 and U2 on assembled boards |
| Quantity | 5 boards, 2 assembled |

## Layout rules

- **Battery path** (J1, Q1, VMAIN, U101 and U201): wide copper pours on both outer layers, stitched with vias, for 40 A continuous with less than 20 C rise. As a guide, IPC-2221 gives about 16 mm of 2 oz outer copper for 40 A. Pour and lock these before any automatic routing, and check the narrowest point afterwards.
- **Each output path** (switch, fuse, terminal): about 6 mm of 2 oz copper for 20 A by the same rule, wider where there is room.
- **Heat:** each switch can make about 2.8 W at 20 A when hot. Large copper around the tabs, thermal vias to the other side, and space to add a heatsink.
- **TH1** sits between U101 and U201 on the same copper area.
- **Surge parts** D1, D2 and C1 go right beside J1, with a short wide path to ground.
- **U1** sits close to Q1. Sense its ANODE and CATHODE pins directly at the Q1 pads.
- **U2 supply:** follow the LMR36510 datasheet layout. C5 and C6 at the chip, small switching loop, feedback away from L1.
- **Current sense** (SENSE1, SENSE2): keep away from L1 and the output copper. D101, C101, D201 and C201 near the ESP32 socket.
- **CAN:** route CANH and CANL as a pair. U6, D7 and JP3 close to the connector.
- **Watchdog and start-up (new in draft 6):** C23 and C24 right at U7, with C23's track to the CWD pin as short as possible. U7's exposed pad to ground. C22 and R14 close to the RST socket pin, R13 close to the IO0 pin. Keep CHIP_RST, BOOT_IO0, WDT_TAP and WDT_PAUSE away from L1 and the output copper: noise on them can restart the board.
- **Antenna:** no copper, parts or ground under or near the ESP32 board's antenna, which should hang over or face the board edge.

## Where things go

- J1 battery stud (M8) in one corner. J2 and J5 ground studs (M6) at opposite ends; they also mount the board.
- J101 and J201 output terminals along one edge, each with its fuse, status light and label beside it. One Phoenix 1719192 block serves both outputs.
- J3, J4, J6 and J7 are one 4-way, 3.5 mm Phoenix SPT push-in block: IGN, LIN, CAN H, CAN L.
- JP4 (watchdog off) easy to reach with the ESP32 board fitted.
- Label every terminal, jumper position and the polarity on the silkscreen. Include the board name and "DRAFT 6 PROTOTYPE".

## Footprints to draw from the datasheets

U101 and U201 (Infineon PG-HSOF-8), J101/J201 (Phoenix 1719192), the 4-way Phoenix SPT 3.5 mm block, and the two 1x22 sockets for U3. The socket row spacing must be measured on the real ESP32 board: it differs between makers, so please do not assume it. All other footprints are standard KiCad parts.

## Please review these points

| Point | Why |
|---|---|
| Surge protection (D1, D2) | SMBJ58A breaks down at about 64 to 71 V and can clamp as high as 93.6 V at full rated current. U1 is rated 65 V and U101/U201 70 V absolute maximum. Is there enough margin with C3 and C4 here? If not, what do you suggest for 9 to 36 V? |
| Q1 gate drive | IPT012N08N5 can need up to 3.8 V at the gate, above the threshold LM74700 is best suited to, and it is not an automotive part. Is there a better automotive choice in the same package? |
| BTH50030-1LUA stock | Distributors have quoted 39 to 48 weeks when it is out of stock. Confirm 4 or more are available before committing to a layout around it. |
| Reset circuit | U7, R14 and C22 share the reset pin with the ESP32 board's own resistor, capacitor and button. Please check the reset level and timing with all of them fitted. |
| SS34 and BAT54 cases | Both are sold in several cases. The footprints need SMA for D4 and SOD-123 for D3. |
| Electrical rules check | Not run. The connections were exported from KiCad and all 98 parts matched to the parts list. Please run the full check. |

## Not included yet

Gerber, drill and placement files: they come from the layout. Firmware for CAN, LIN and the watchdog isn't written either. **Leave JP4 closed until the firmware can tap the watchdog**, or the board restarts about every 12 seconds.
