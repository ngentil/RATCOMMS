# Next build

Agreed with Nathan, not built yet. Build the whole list in one go when he says so, then clear it.

## App, no new hardware needed

1. **The whole Link test suite on an RX** (link test, walk, range, heat map, long test), same screens as on the TX, listing the TXs it's paired with. The RX sends and the
   TX answers. Test packets only: never switches an output. One test at a time per pair. Range swaps which board measures; where a board can't, run it with a plain
   disclaimer. Needs firmware on both boards.
2. **Get range without ESP-NOW.** On a LoRa-only group, give a rough guess from signal strength as a wide spread, with a warning, instead of an error.
   May need a small firmware change as well.
3. **Boards with no usable status light** (KinCony and others). Show in the app what the light would be doing.
4. **Dry switch labels.** Every Ratwire switch input says "Dry switch: connects to ground, no voltage", with a warning not to connect 12 V or 24 V.
   Replaces the old "Use a 12 V input module" wording.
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
17. **Only show flash timing where something flashes.** `Setup` shows "Flashes per minute" on every timed TX input (heated grips, for one) and defaults it to 90. Show it only for
    indicators, beacons and the like (`usualRate() > 0`), or when an output it sets off is set to flash. Don't show "Flashes" in test or summaries for the rest.
    **Auto-off is its own tick box, on every input of every switch type** ("Turn off by itself after..."), and must work on outputs that don't flash. Unticked unless it's obvious:
    - Ticked to start with: indicators 20 s, heated grips and seats 30 min, interior, dome, cabin and puddle lights 10 min. Everything else starts unticked.
    - On a held or latched input the output goes off when the time's up and needs the switch let go and used again.
    - Brake lights and headlights: allowed, with a warning. Starters have their own cranking limit instead.
    - New inputs only: boards already set up keep what they have. Needs firmware.
18. **Switch behaviour faults** (every input in `Job` and `Library` run through the real config and router, 18 Dec 2026: all 229 do what their own switch type says; these are wrong):
    - Hazard switch set to toggle only flashes the right side. `Job.mapJson` gives both entries `other`, so starting one stops the other. Leave `other` off when the same input drives both.
    - Auto-off does nothing on a toggle that drives a steady output (item 17).
    - Starter relays from the library (`Starter relay`, `Generator start relay`) aren't treated as starters: no fresh press after a lost link or power-up, any switch type can run them,
      LoRa is allowed. Give them the built-in starter's rules. The library's `Start button` and `Key in crank position` should also be allowed to run the built-in starter.
    - Trailer indicators fed from the tow vehicle already flash, but the trailer inputs are toggles, so they come out wrong. Follow the feed, steady.
    - Named "switch" but set as press-on/press-off: Light switch, Interior, Camp, Awning and Shed light switch, Hazard switch. A real flip switch then works every second flip.
      Item 19 sorts this out.
    - Library Strobe light says it keeps going for 2 min but stops with the sensor (`tail_ms` is skipped on flashing outputs). Needs firmware for a flashing tail.
    - Library Brake light and Third brake light go off if the link drops while braking; the built-in one holds. Make them match.
    - Library left and right indicators don't cancel each other.
    - Oil pressure switch default is the wrong way round for the usual warning-light switch (closed = no pressure).
    - Opposite pairs (winch, tilt, slide, window, gate, crane, trim...) can both be on at once. Add an interlock: both pressed = both off.
    Add these cases to `firmware/test/e2e`.
19. **Two plain questions on every input's wiring page**, instead of hiding them in Advanced (the pulse time and pin stay there):
    - "Does it spring back, or stay put?" Sets momentary or latched, with the usual answer suggested. Toggle and pulse are offered as what a press does. Not asked for start buttons
      (always momentary) or the arm key (always latched).
    - "When nothing's happening, is it open or closed?" Sets normally open or normally closed. The app reads the pin while the switch is left alone and suggests the answer.
    Outputs keep their NO/NC choice, worded by relay terminal: C and NO = off if the RX loses power, C and NC = on.
20. **Alarm sensors default to normally closed** (door, window, motion, tamper and the like), so a cut wire counts as set off. Can be changed for each sensor. New inputs only: never change
    boards already set up.
21. **Ratwire starter protection** (agreed 18 Dec 2026). TX and RX are wired, so letting go of the button stops the starter as fast as a normal one. Vehicle jobs only.
    - Always on: stops when the button is let go, stops after about 10 s of cranking, and needs a fresh press after that or after any fault.
    - On a wired link (CAN or LIN), stop within about 0.2 s of losing the TX (today it's between 0.5 and 1 s).
    - Optional, off unless a signal is wired up: **block the starter while the engine is running.** Running when pressed: nothing happens. Fires while cranking: the starter drops out and
      needs a fresh press. Signals: RPM (best, over about 500 is running), alternator charge signal (D+; W terminal gives RPM on many diesels), oil pressure switch, vehicle CAN, battery
      voltage (backup only). RPM, charge and voltage need the TX board's gauge and pulse inputs. Build on the router's `req` interlocks.
    - Only with the block on: if the signal is missing, holding start for 5 s overrides it. Never while the signal says the engine is running. Show the fault in the app.
22. **A Security tab** on the board's page, beside Tools and Board. Everything to do with security lives there and nowhere else:
    - From this build: pairing lock, Ghost Start / Ghost Switch, the pairing and reset switch sequences, paired phones, access cards, and whether the radio link is encrypted.
    - With the Adversarial build (not on vehicle jobs): security mode, PIN and biometrics, tamper switch, boards this one trusts (and removing a lost one), missing-board alert.
    - Show what's on and off at a glance. Setup can still offer these as a step, but opens the same pages.

23. **Hold to test on starters** (agreed 18 Dec 2026). On Test outputs and the wiring page, any starter output needs the button held, so a mis-tap can't crank the engine. It stops on letting
    go, when the page closes or the phone is unplugged, and at the usual test time at the latest.
24. **Load a pulled setup onto another board** (agreed 18 Dec 2026). Same type of board and same side (TX or RX), over USB. It's a copy of the settings, never of the identity: new name,
    new group and new keys every time. Show what will be loaded first, warn if the board already has a setup, and test outputs before it goes live. A different board type: offer to
    move the pins to that board's own defaults and list what changed. Goes with item 7.
25. **Debounce and sensor type, under Advanced on each input** (agreed 18 Dec 2026, round 1):
    - Debounce: Quick 10 ms, Normal 30 ms (default, as now), Slow 200 ms, Very slow 2 s (floats). Not offered on starters, brakes or emergency stops, which keep their own. Needs firmware:
      `DEBOUNCE_MS` is fixed today.
    - Sensor type: "Switch to ground" (default, pull-up) or "Sends 3.3 V" (pull-down, on when high). Warn: never more than 3.3 V, and join the grounds. Not offered on vehicle jobs, or on
      expander pins, which only pull up. The live check (`peek`) must use the same setting.

## Waiting for a TX board

- **Input hardware:** a 2.2k to 4.7k pull-up to 3.3 V on every switch input (the chip's own is about 45k), a series resistor, a small filter and clamping, for long wires and noisy engine bays.
- More than 16 inputs, gauge and pulse inputs with their wiring rules, "Use as" drop-down, Find a wire, input list export, speedo calibration.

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
