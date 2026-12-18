# Next build

Agreed with Nathan, not built yet. Build the whole list in one go when he says so, then clear it.

## App, no new hardware needed

22. **Security tab, the Adversarial parts** (the tab is built, with pairing lock, Ghost Start / Ghost Switch, the switch sequences, paired phones,
    access cards and encryption). Add once the Adversarial build exists (not on vehicle jobs): security mode, PIN and biometrics, tamper switch,
    boards this one trusts (and removing a lost one), missing-board alert. Show what's on and off at a glance, like the rest of the tab.

## Speed and connection fixes (reported 19 Dec 2026)

23. **Bluetooth is slow, and slows the boards' own messages.** Causes seen in the code: `BleLink` never asks the phone for a fast connection;
  every write waits for an acknowledgement; every signed command takes two round trips (challenge, then command); and a board with Bluetooth
  open keeps advertising at full speed, sharing one radio with ESP-NOW. Bench, under 3 m: Bluetooth on, 8 of 98 needed a resend, 12 ms average;
  off, 1 of 100, 9 ms.
  App: fast connection while a page is in use and normal when idle or during a link test, writes without waiting where the board allows it, fewer repeat
  checks over Bluetooth. Firmware: send the next one-time challenge with each signed reply (still single use, old apps still work),
  full-speed advertising for the first 30 s after Bluetooth opens, then about once a second. Measure before and after: command time, resends.
24. **Old firmware isn't pointed out.** Say so at the top of the board's page with an Update button when the board is older than the app's bundled
  firmware. In Link test, name the board that's too old to run it from an RX instead of showing no answers. Don't send commands the board doesn't have.
25. **Silent board after plugging in.** After about 10 s with no answer, close and reopen the USB port once before "Board isn't answering", and log what
  was tried. Seen three times on both boards (0.21.0); a replug fixed it each time. Cause not proven.
26. **"Closed" under Bluetooth reads like the gate is closed.** Say "Bluetooth off" / "Bluetooth on".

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
- **Replace a dead board from any working one** (Ratcomms spec F8 to F8f), TX from an RX or RX from a TX, with the job sheet PDF and the job file. The new board takes over the dead one's setup and pairing.
  **Vehicle jobs get it too, behind the pairing sequence** (agreed 18 Dec 2026), never a PIN. Plug into the surviving board by USB, then do the sequence **either way**:
  - **On the vehicle's own switches**, when the TX is the one that survived.
  - **In the app**, on either board: pick it out step by step (left indicator, hold 3 s, then horn, twice). This is how a dead TX is replaced, because its switches are dead with it.
  The surviving board checks the sequence itself, never taking the app's word for it, then hands over the dead board's setup and pairing. Then plug in the new board, load it and test the outputs.
  Every RX must hold a check of the sequence too, updated whenever it changes: a salted hash of the steps, not the steps. There are few enough sequences to guess, so 5 wrong tries = 10 minutes, then
  longer, kept through a power cut. The app never saves or shows the sequence. A plain copy of a setup (no keys) stays open, as now.
  **The same on both, TX or RX, vehicle or not:** if a Low-threat job has a pairing sequence, a swap needs it, on the switches or in the app. Adversarial jobs need the PIN.
  **No sequence set:** other Low-threat jobs can be swapped by anyone with the app and a cable, as above. Vehicles can't, because that would hand over the starter: set the board up again the normal way.
  **PIN only on Adversarial jobs** (agreed 18 Dec 2026). Low-threat jobs need none: anyone with the app and a cable can do it, and gets the pairing keys too. Say so in the app when Low-threat is picked,
  most clearly on gates, doors and alarms. App and firmware, no new hardware. Security needs care, so not mixed in with the list above.
