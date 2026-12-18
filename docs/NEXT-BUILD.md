# Next build

Agreed with Nathan, not built yet. Build the whole list in one go when he says so, then clear it.

## App, no new hardware needed

1. **The whole Link test suite on an RX** (link test, walk, range, heat map, long test), same screens as on the TX, listing the TXs it's paired with. The RX sends and the
   TX answers. Test packets only: never switches an output. One test at a time per pair. Range swaps which board measures; where a board can't, run it with a plain
   disclaimer. Needs firmware on both boards.
2. **Get range without ESP-NOW.** On a LoRa-only group, give a rough guess from signal strength as a wide spread, with a warning, instead of an error.
   May need a small firmware change as well.
3. **Boards with no usable status light** (KinCony and others). Show in the app what the light would be doing.
6. **Every RX gets every press** (Ratcomms spec L17). Today the resends stop when the first RX answers. Keep going until each RX that uses the input has. Needs firmware too.

12. **Blink in the receiver's own colour**, not white, with a fast strobe nothing else uses. Needs firmware.
13. **Blue light only when Bluetooth is on.** The TX stayed blue with Bluetooth off and the phone on USB. A USB phone should leave it green. Say "Bluetooth off" only once the board confirms.
    Update the wording in `Lights` (and the `ratwireride` copy). Needs firmware.
14. **RX status light off during RX setup and Test outputs**, so the output being tested is obvious. Blink and the pairing cycle still show; faults show in the app. Comes back by itself
    when finished, unplugged or the app goes away. Needs firmware.
15. **What the light means:** no card at the top; just highlight the board's current light in the list, with the board's name.
16. **Test outputs:** don't redraw the whole page on each tap. Keep the scroll position and change only the button tapped.
22. **A Security tab** on the board's page, beside Tools and Board. Everything to do with security lives there and nowhere else:
    - From this build: pairing lock, Ghost Start / Ghost Switch, the pairing and reset switch sequences, paired phones, access cards, and whether the radio link is encrypted.
    - With the Adversarial build (not on vehicle jobs): security mode, PIN and biometrics, tamper switch, boards this one trusts (and removing a lost one), missing-board alert.
    - Show what's on and off at a glance. Setup can still offer these as a step, but opens the same pages.

## Waiting for a TX board

- **Input hardware:** a 2.2k to 4.7k pull-up to 3.3 V on every switch input (the chip's own is about 45k), a series resistor, a small filter and clamping, for long wires and noisy engine bays.
- More than 16 inputs, gauge and pulse inputs with their wiring rules, "Use as" drop-down, Find a wire, input list export, speedo calibration.
- **Starter block from the TX board's own signals** (the rest of the starter protection built on 18 Dec 2026): RPM (best, over about 500 is running),
  alternator charge signal (D+; W terminal gives RPM on many diesels) and battery voltage (backup only) need the gauge and pulse inputs.
  Vehicle CAN as a running signal too. The block itself, the 5 s override and the app's choice of signal are built, using an oil pressure
  switch or running signal on a plain input.

## A build of its own, once the design is settled

- **Two security modes, all or nothing** (agreed 18 Dec 2026; replaces "no secure boot even on shipped boards" for Adversarial mode only). Picked once per job, on the first board, and
  every board in the job gets the same:
  - **Not on Ratwire.** Vehicle jobs are always Low-threat and never show the choice, the PIN, biometrics, tamper or missing-board alert. They keep the Security tab with the pairing lock, Ghost Start,
    switch sequences and paired phones. The firmware must refuse to lock a board set up for a vehicle, and a locked board can't be set up for one. Separate keys are the one part
    vehicles do get, because pairing is the same code everywhere.
  - **Low-threat environment** (default): as today. No PIN, no chip encryption, anyone with a cable can read, reflash or reuse the board. Radio encryption stays on either way.
  - **Adversarial environment**: everything on together. PIN (required), biometrics on enrolled phones, secure boot, flash encryption, encrypted settings, chip debug (JTAG) and download mode
    closed, exports encrypted with the PIN. No picking and choosing.
  - **One way.** Adversarial can't go back to Low-threat: the chip settings are permanent. A lost PIN means wiping the board; it can be set up again, still Adversarial.
  - **Warning first**, same red page and hold button as the wireless warning (`Setup.risk`).
  - What has to be built: a signed bootloader (the Arduino build's stock one won't do), signed firmware from Actions, and **updates through the running firmware over USB and
    Bluetooth**, because `EspLoader` can't flash a locked chip. There's no such update path now. It needs two app slots: 16 MB and 8 MB boards have them, the `huge_app` board doesn't.
  - **The signing key is everything**: lose it and no locked board can ever be updated; leak it and secure boot is worthless. Never in the repo. Offline backups in two places, and burn a spare key's
    digest too, so there's a second chance.
  - Order on the chip: check the new firmware runs and can update itself first, then burn. Test power loss at every step. Needs spare boards that may be ruined. Firmware must refuse a
    half-finished lock rather than claim to be secure.
  - **Making one cracked board worthless** (agreed 18 Dec 2026, in this order):
    1. **Separate keys.** Today every board in a group holds the same group key, so one cracked board opens the whole job. Give each TX-RX pair its own key. Changes pairing, the config and the phone
       backup, so do it first and for both modes, with a way to move existing groups over.
    2. **Remove a lost board.** One tap and the rest stop trusting it. Any board that's off at the time must be told before it's relied on again: show which ones haven't heard yet.
    3. **Missing-board alert** when a board goes quiet for longer than a set time.
    4. **Tamper switch, optional.** Picked from any free input, on a TX or an RX (the one input an RX may have). Choose what it does: alert only, or wipe the keys. Wiping when unplugged needs a battery or
       supercap: without one, say so. A service mode (PIN) lets the case be opened without wiping.
    5. **The decision stays inside.** For gates and doors, the outside board passes on the card or PIN and the inside one decides. Say so in setup when an outside board is given the say.
    6. **Potting**: goes in the hardware notes and the installer guide.
    7. **Security chip** (secure element) on our own boards later, so the key isn't in the ESP32 at all.
  - Wrong PINs lock it for about ten minutes. Biometrics: the phone keeps a key behind its own check and the board checks that key, never the fingerprint.
- **Replace a dead board from any working one, with the client's PIN** (Ratcomms spec F8 to F8e), with the job sheet PDF and the job file. App and firmware, no new hardware. Security needs care, so not mixed in with the list above.
