# Flux.ai pack: RatRX 2-output board (draft 6)

`RX2-for-Flux.zip` is the KiCad 7 project (4 schematic pages and the symbol library), the parts list, the schematic PDF, the layout brief and the prompts.
There is no board layout in it. Import tested: no. The ZIP opens in KiCad and gives the same connections as the originals.

1. In Flux: menu, Import, Project, then pick the ZIP. Or attach it to the Flux chat.
2. Check the import against `rx2-schematic.pdf` before doing anything else: 98 parts, and **two** output circuits (101s and 201s), which share one page in KiCad.
3. Nine parts have no footprint yet: U3, U101, U201, J101, J201, J3, J4, J6 and J7. Match them to real parts first.
4. Paste the prompts from [`flux-prompt.txt`](../flux-prompt.txt) into the Flux chat, one at a time. It's in the ZIP too. They check the import, set the copper rules,
   do the layout with the heavy copper locked first, then check the result.

Don't order from Flux until someone experienced with automotive power has reviewed the circuit and the layout.
