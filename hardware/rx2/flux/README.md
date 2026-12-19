# Flux.ai pack: RatRX 2-output board (draft 6)

`RX2-for-Flux.zip` is the KiCad 7 project (4 schematic pages and the symbol library), the parts list, the schematic PDF and the layout brief.
There is no board layout in it. Import tested: no. The ZIP opens in KiCad and gives the same connections as the originals.

1. In Flux: menu, Import, Project, then pick the ZIP. Or attach it to the Flux chat.
2. Check the import against `rx2-schematic.pdf` before doing anything else: 98 parts, and **two** output circuits (101s and 201s), which share one page in KiCad.
3. Nine parts have no footprint yet: U3, U101, U201, J101, J201, J3, J4, J6 and J7. Match them to real parts first.
4. Paste this into the Flux chat:

> Read layout-brief.md and rx2-parts.csv in this project and follow them. First compare the import with rx2-schematic.pdf and list anything missing or
> different: there should be 98 parts and two output circuits. Then list every part without a footprint. Don't place, route or change the circuit until I say so.
> The battery and output paths carry up to 40 A and 20 A, so plan those as copper pours with me, never with auto-layout.

Don't order from Flux until someone experienced with automotive power has reviewed the circuit and the layout.
