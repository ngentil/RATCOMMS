# Next build

Agreed with Nathan, not built yet. Build the whole list in one go when he says so, then clear it.

Items 30, 32, 33 and 39 to 49 were built in one pass on 21 Dec 2026 (firmware 0.37.0): see "What's left of the 21 Dec builds" below.

## App, no new hardware needed

22. **Security tab, the Adversarial parts** (the tab is built, with pairing lock, Ghost Start / Ghost Switch, the switch sequences, paired phones,
    access cards and encryption). Add once the Adversarial build exists (not on vehicle jobs): security mode, PIN and biometrics, tamper switch,
    boards this one trusts (and removing a lost one), missing-board alert. Show what's on and off at a glance, like the rest of the tab.

## Firmware and app, works on today's boards

50. **Update RX firmware through the TX over ESP-NOW** (agreed 22 Dec 2026). On the TX's Update firmware page, an "Update RX boards" option:
  pick one RX or all RXs in the job (all = one after the other). Works with the phone on the TX by USB or by Bluetooth.
  - The phone sends the right firmware for each RX's board type to the TX, which passes it to the RX over ESP-NOW in pieces.
  - Same safety as the Bluetooth update (`ota_*`, firmware 0.37.0): the RX writes to its spare slot, checks the whole image (SHA-256) before
    switching, goes back to the old firmware if the new one doesn't start, and keeps running the old firmware if anything drops. Commands
    signed like every other command.
  - Not over LoRa (too slow). An RX with one app slot (the `huge_app` board) says "USB only".
  - Progress for each RX and an overall "2 of 3 done", in the same plain style as the security upgrade walkthrough (item 49), staying open
    until Finish.

## What's left of the 21 Dec builds

Items 34 to 38 (firmware 0.36.0, app 3.268: the Rules page, editable presets, held-for times, "while an output is on", a switch sequence as a
button, the clock, link drivers, sensor readings, board profiles, presets as data) and items 30, 32, 33 and 39 to 49 (firmware 0.37.0: UI
polish, the simpler Rules page with schedules, the Readings page, Board profile picker gone, the security upgrade card and walkthrough,
radios off for a time, LoRa for the group, updates over Bluetooth, the Bluetooth link as a trial) wait on bench tests (Feature map). What's left:

- **Outputs above 16.** Readings use their own channels (17 to 48), so a board can have more than 16 things to act on, but outputs and switch
  inputs are still 16 each: lifting those means new check-in and ack formats. No board has more than 16 outputs yet.
- **The Bluetooth link (item 30)** went in without bench results from the test build, so it's opt-in per RX. Still to prove: delay, share
  lost and weakest signal at real distances, then decide whether it may carry a starter or brake lights. The TX turns it on from its Radio
  menu (Bluetooth link) after an RX picks it; TX setup has no link step of its own. Distance measuring on a Bluetooth-only pair isn't there
  (it needs Wi-Fi): signal strength only.
- **Phone Bluetooth now uses extended advertising** on every board (NimBLE built with `CONFIG_BT_NIMBLE_EXT_ADV=1`, legacy adverts so phones
  see it as before). Check first on the bench that phones still find, connect and reconnect to every board type.
- **Readings on bare boards:** only KinCony boards list analog inputs (A6/A16 pins 4 to 7, A8 pins 6 and 7, named Analog 1 to n). Carrier
  boards get theirs when they're built.
- **Time of day with no clock.** A rule or schedule with a time of day waits (doesn't run) until the board knows the time. Change to "runs any
  time" if that's wanted.
- Later idea: an ESP32 time server (NTP) on site that the boards set their clocks from.
- **Ratwire stays as it is:** no Rules page on vehicle jobs. If the Rules page proves easier to use, Ratwire may move to it later.

## Waiting for a TX board

- **Input hardware:** a 2.2k to 4.7k pull-up to 3.3 V on every switch input (the chip's own is about 45k), a series resistor, a small filter and clamping, for long wires and noisy engine bays.
- More than 16 inputs, gauge and pulse inputs with their wiring rules, "Use as" drop-down, Find a wire, input list export, speedo calibration.
- **Starter block from the TX board's own signals** (the rest of the starter protection built on 18 Dec 2026): RPM (best, over about 500 is running),
  alternator charge signal (D+; W terminal gives RPM on many diesels) and battery voltage (backup only) need the gauge and pulse inputs.
  Vehicle CAN as a running signal too. The block itself, the 5 s override and the app's choice of signal are built, using an oil pressure
  switch or running signal on a plain input.

- **Watchdog on our own boards** (TPS3431-Q1, drawn on rx2 and rx8; `hardware/reference/moto32/NOTES.md`). Must be ready before the first boards are used without JP4:
  - Firmware: a short high pulse on GPIO 46 about once a second from the main loop, only while the important parts are healthy, starting first thing in `setup()`. Leave GPIO 48 alone.
    Anything that can block for more than about 8 s must keep tapping, above all the first `LittleFS.begin(true)`, which formats. Needs its own board type, as the dev
    boards use GPIO 48 for their light.
  - App: straight after connecting to the chip's installer, hold GPIO 48 low (register writes) so the watchdog can't cut an install in half. The laptop flasher too, or say to close JP4.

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
    Bluetooth**, because `EspLoader` can't flash a locked chip. The update path itself is built (firmware 0.37.0, `ota_begin` and friends); it still needs signing. It needs two app slots: 16 MB and 8 MB boards have them, the `huge_app` board doesn't.
  - **The signing key is everything**: lose it and no locked board can ever be updated; leak it and secure boot is worthless. Never in the repo. Offline backups in two places, and burn a spare key's
    digest too, so there's a second chance.
  - Order on the chip: check the new firmware runs and can update itself first, then burn. Test power loss at every step. Needs spare boards that may be ruined. Firmware must refuse a
    half-finished lock rather than claim to be secure.
  - **Making one cracked board worthless** (agreed 18 Dec 2026, in this order; separate keys for each TX-RX pair were built 18 Dec 2026, firmware 0.28.0):
    1. **Remove a lost board.** One tap and the rest stop trusting it. Any board that's off at the time must be told before it's relied on again: show which ones haven't heard yet.
    2. **Missing-board alert** when a board goes quiet for longer than a set time.
    3. **Tamper switch, optional.** Picked from any free input, on a TX or an RX (the one input an RX may have). Choose what it does: alert only, or wipe the keys. Wiping when unplugged needs a battery or
       supercap: without one, say so. A service mode (PIN) lets the case be opened without wiping.
    4. **The decision stays inside.** For gates and doors, the outside board passes on the card or PIN and the inside one decides. Say so in setup when an outside board is given the say.
    5. **Potting**: goes in the hardware notes and the installer guide.
    6. **Security chip** (secure element) on our own boards later, so the key isn't in the ESP32 at all.
  - Wrong PINs lock it for about ten minutes. Biometrics: the phone keeps a key behind its own check and the board checks that key, never the fingerprint.
- **Replace a dead board, what's left** (the Low-threat swap was built 18 Dec 2026, firmware 0.28.0: USB only, visit each board the dead one worked with,
  the board checks the pairing sequence, 5 wrong tries = 10 minutes then longer, vehicles without a sequence refused, the new board takes over under the dead one's id):
  - The **job sheet PDF** and the **job file**, so a swap works from paper when the phone that set the job up is gone.
  - **Adversarial jobs**: the PIN in place of the sequence, once the Adversarial build exists.
  - **Over Bluetooth** as well as the cable, if wanted.
  - A TX that takes over a dead TX gets no switch sequences (the app never keeps them): they're recorded again on its Security tab. Until then the RX boards
    keep asking for the old pairing sequence. Decide whether the app should walk through that straight after the swap.
