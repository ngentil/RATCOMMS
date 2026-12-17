# Ratlock: NFC reader for Ratwire

**Status: idea agreed 18 Dec 2026, nothing designed yet.** No schematic, parts list or firmware. The unlock
feature it's for is in the Ratwire spec, section 8.

> **Changed 18 Dec 2026: CAN instead of LIN**, like every Ratwire board. That makes it four wires (power, ground, CAN H, CAN L) and needs a chip
> with CAN, which the CH32V003 doesn't have. The LIN parts below are out of date until this is reworked.

## Agreed

- Its own small sealed (potted) module, as tiny as possible. Not an off-the-shelf access-control reader.
- Inside: NFC reader chip with its antenna on the board, small microcontroller, LIN transceiver.
- Three wires to the TX: power, ground, LIN.
- Sold with a sealed 3-pin plug, or bare wires to solder.
- Reads secure NFC cards (MIFARE DESFire EV2/EV3 type), never just a card's ID number, which can be copied.
- A phone as the NFC key is an option, as secure as it can be made.
- Paired with the TX like any other board.

## Suggested, not agreed

- Regulator and protection for 9-36 V with vehicle spikes, like the output boards. A status LED.
- **Let the TX do the secret part.** Ratlock only passes messages between the card and the TX, so no card keys are
  stored in the module on the outside of the bike, and cutting the wire to fake a "card OK" gets a thief nowhere.
  It also means a simpler, cheaper chip could do.

## To work out

- **Reader chip.** PN532 is easy to prototype with; check it's still a sensible choice for a new product before designing around it.
- **Microcontroller.** CH32V003 is the cheap candidate, but only has 16 KB flash and 2 KB RAM. Probably fine for passing
  messages, probably too tight to do the card security itself. Alternatives: STM32G0, ESP32-C3.
- **LIN transceiver.** TJA1021 is the candidate. Check it, and everything else on the supply, against 24 V vehicles.
- **Speed.** LIN is slow (about 20 kbit/s). Check a full secure card tap still feels instant.
- **Metal.** A tank, frame or headlight bucket behind the antenna kills the range. Needs a ferrite sheet or a plastic mount, and testing after potting.
- **The TX side.** No TX board has been designed yet. It needs a LIN port with power for this.
- **Shape and size.** A round puck is the starting idea.

## Cheapest first step

Before any board is drawn: a PN532 module wired straight to the S3 dev board, and one DESFire card. That proves the
card security and the unlock steps with no LIN and no custom board.
