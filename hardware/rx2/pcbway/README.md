# PCBWay quote pack: RatRX 2-output board (draft 6)

**For a layout and assembly quote only. Nothing here can be manufactured yet:** there is no board layout, so no Gerber, drill or
placement files. Nothing has been sent or ordered.

**Every file here is draft 6.** The circuit still needs a review by someone experienced with automotive power before boards are made.

| File | What it is |
|---|---|
| `RX2-for-PCBWay.zip` | **The one file to upload.** Holds the KiCad files, schematic PDF, parts list and brief |
| `RX2-layout-brief.pdf` | Board spec, layout rules, and the points for their engineer to review. Made from `../layout-brief.md` |
| `RX2-BOM-PCBWay.csv` | Parts list in PCBWay's layout (also in the zip) |
| `Message-to-PCBWay.txt` | Message to send with it |

## Before ordering boards

1. Confirm BTH500301LUAAUMA1 is in stock somewhere. Distributors quoted 39-48 weeks when out (checked 17 Dec 2026).
2. Measure the ESP32 board's two pin rows, centre to centre, and send it to whoever does the layout.
3. Get the layout done and the circuit reviewed, the surge protection above all: the SMBJ58A can let through more than the 65-70 V the chips
   are rated for. See the brief.
4. Check the finished layout (KiCad rules checks, 3D view, terminal and stud positions) before paying for boards.

Checked here: the connections exported from KiCad 7, all 98 parts matched to the parts list, and every standard footprint exists in KiCad's
library. Not done: KiCad's electrical rules check.
