# PCBWay quote pack: RatRX 2-output board (draft 4)

> **URGENT: don't send this to PCBWay yet.** Agreed 18 Dec 2026: CAN only, LIN comes off. The schematic, parts list and brief here still
> have LIN on them. The to-do list is at the top of `hardware/reference/moto32/NOTES.md`.

**For a layout and assembly quote only. Nothing here can be manufactured yet:** there is no board layout, so no Gerber, drill or
placement files. Nothing has been sent or ordered.

| File | What it is |
|---|---|
| `RX2-layout-brief.pdf` | Board spec, layout rules, and the points for their engineer to review |
| `RX2-BOM-PCBWay.csv` | Parts list in PCBWay's layout. Send with `../rx2-schematic.pdf` and the KiCad files |
| `Message-to-PCBWay.txt` | Message to send with it |

## Before ordering boards

1. Confirm BTH500301LUAAUMA1 is in stock somewhere. Distributors quoted 39-48 weeks when out (checked 17 Dec 2026).
2. Measure the ESP32 board's two pin rows, centre to centre, and send it to whoever does the layout.
3. Get the layout done and the circuit reviewed, the surge protection above all: the SMBJ58A can let through more than the 65-70 V the chips
   are rated for. See the brief.
4. Check the finished layout (KiCad rules checks, 3D view, terminal and stud positions) before paying for boards.

Checked here: the connections exported from KiCad 7, all 89 parts matched to the parts list, and every standard footprint exists in KiCad's
library. Not done: KiCad's electrical rules check.
