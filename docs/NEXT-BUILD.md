# Next build

Agreed with Nathan, not built yet. Build the whole list in one go when he says so, then clear it.

## App, no new hardware needed

1. **The whole Link test suite on an RX** (link test, walk, range, heat map, long test), same screens as on the TX, listing the TXs it's paired with. The RX sends and the
   TX answers. Test packets only: never switches an output. One test at a time per pair. Range swaps which board measures; where a board can't, run it with a plain
   disclaimer. Needs firmware on both boards.
2. **Get range without ESP-NOW.** On a LoRa-only group, give a rough guess from signal strength as a wide spread, with a warning, instead of an error.
   May need a small firmware change as well.
3. **Boards with no usable status light** (KinCony and others). Show in the app what the light would be doing.
5. **From TX to RX, as a guided wizard.** Replaces "Unplug it and plug in an RX board" on the "TX is done" page. One step on screen at a time, big and plain,
   moving on by itself where the app can tell it's been done:
   1. "Unplug the TX." Moves on when the board is unplugged.
   2. "Plug the TX into its own power." With a Next button. If the phone can see the TX over Bluetooth, show "TX is on" and move on.
   3. "Plug in the RX." Moves on when a board is plugged in. If it's new, install the firmware first, then carry on.
   4. Straight into this job's RX setup at "Where is this RX going?", without asking what's being set up again.

   If the TX gets plugged back in by mistake at step 3, say so. Never say "into your phone", just "plug in".
   After each RX: "Add another RX" (back to step 3, starting with "Unplug the RX") or "Finish". Saving existing RX boards again after a TX change works the same way, naming
   each one in turn. If the TX was set up over Bluetooth, skip step 1 and say to leave it powered. There's always a way to skip or leave: the RX can
   still be set up with the TX off, it just can't be tested.

   Also agreed 18 Dec 2026:
   - Unplugging the TX must not close the screen: stay and wait for the RX.
   - Make it obvious the TX links to the next board: a strip at the top of every step (TX name, line, RX name), "This RX will link to <TX>", and a live "Linked" check at the end.
   - RX setup first offers **Match the TX** (one output per input, already linked, on the RX's own default pins), **Match, then change a few**, or **Start from scratch**.
     List any inputs skipped because they have no output of their own. If the RX has too few outputs, ask which go on this one.
   - A second RX shows every TX input: unused ones ticked, used ones unticked with where they already go, so one input can drive both boards.
6. **Every RX gets every press** (Ratcomms spec L17). Today the resends stop when the first RX answers. Keep going until each RX that uses the input has. Needs firmware too.

7. **Boards say what they are over USB at power-up.** A short line with brand, role, name, node, firmware, job, outputs and what it's paired to. Repeat about every half second until
   the app answers, stop after about 10 s, and answer whenever asked. The app then reads the full setup. Any phone can read it; the job PIN is optional and only needed if one is
   set. Never send keys, PINs or sequences. Try it on both USB ports of the S3 dev board. Needs firmware.
   **Pull the setup off any board over USB**, TX or RX, on any phone with the app: view it, save it to the phone, or export it. No lock in
   Low-threat mode. The PIN, biometrics and encryption all belong to Adversarial mode (its own build, below). Keys and secret sequences are never in a pulled setup.
8. **Don't call a set-up board new.** The app gives up after about 2.5 s (300 ms, then `info(3)` at 700 ms) and shows "New board". Show "Checking board..." and keep trying
   for longer, then "Board isn't answering" with Try again first and Install second.
9. **No replugging after an install.** On built-in USB the board probably drops off and comes back while `flash` is still using the old connection (check this). Show "Starting your
   board...", reopen the port when it returns, go straight to the board's page. Ask for a replug only after about 15 s, and don't offer Install again.
10. **Changing the job type moves the board to a different group, and says so first.** It already makes a new group and key (`Setup.setType` clears `group`) but never tells the user.
    Before saving: "This will go in a different group. <TX> will stop working with <RX names>", with Go ahead or Cancel. Cancel leaves everything as it was.
    **Groups show what's missing:** a TX with no RX still gets its own group, marked "No RX paired", with a way to add one. An RX left behind the same way says "No TX paired".
11. **Wipe and forget.** One button clears the board and takes just that board out of the phone's groups. The `reset` command leaves paired rider phones, stats and the long test log
    behind: clear those too, but keep the message counter (`ctr`). Needs firmware.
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
24. **Load a pulled setup onto another board** (agreed 18 Dec 2026). Same type of board and same side (TX or RX), over USB. It's a copy of the settings, never of the identity: new name,
    new group and new keys every time. Show what will be loaded first, warn if the board already has a setup, and test outputs before it goes live. A different board type: offer to
    move the pins to that board's own defaults and list what changed. Goes with item 7.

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
