# Next build

Agreed with Nathan, not built yet. Build the whole list in one go when he says so, then clear it.

## App, no new hardware needed

22. **Security tab, the Adversarial parts** (the tab is built, with pairing lock, Ghost Start / Ghost Switch, the switch sequences, paired phones,
    access cards and encryption). Add once the Adversarial build exists (not on vehicle jobs): security mode, PIN and biometrics, tamper switch,
    boards this one trusts (and removing a lost one), missing-board alert. Show what's on and off at a glance, like the rest of the tab.

## Firmware and app, works on today's boards

27. **Long range mode for normal wireless (ESP-NOW), on or off per group** (agreed 19 Dec 2026). Off by default. Today the firmware never sets a radio mode, so it's the
  chip's default: 802.11b/g/n, ESP-NOW at 1 Mbit. The chip's own long range mode (`WIFI_PROTOCOL_LR`, 250 or 500 kbit) hears about 4 dB weaker signals. Espressif says
  2 to 2.5 times the distance in open air; expect much less through walls, and some people measured no gain.
  - **Every board always listens for both** (b/g/n + LR), setting or not. Only sending changes. So boards can be changed one at a time and never lose each other. Check
    early that one board really hears both; if it can't, stop and ask.
  - Sending: set the ESP-NOW rate, not just the protocol, or it stays at 1 Mbit. Find the call that works with the Arduino core in `platformio.ini` and say which one was used.
  - Answers go back in the mode the group uses. Heartbeats, resends (30 ms gaps) and link timeouts must allow for messages taking 2 to 4 times longer, above all with several
    RX boards. The starter's cut-off and brake priority must not get slower: keep vehicles on normal mode unless those times still hold, and say so in the app.
  - A board on older firmware can't hear long range. Don't let the setting be turned on until every board in the group has firmware that can, and name the ones that don't.
  - Must still work with it on: signal strength, link test, long test, Bluetooth, and distance measuring (normal Wi-Fi, so it may need to switch back for a moment).
  - App: in the group's settings, "Long range (slower, same boards)". Keep it clearly apart from LoRa, which is also called long range in setup: rename one of them.
  - Link test and the long test say which mode was used, in the shared text too, so off and on can be compared in the same two spots.

28. **Missing partner alert** (agreed 19 Dec 2026). A working board says when one of its partners is gone: it never answered since this board powered up, or it went quiet
  and hasn't come back. Meant for a board that's stuck or dead after a power cut.
  - **Only after 15 minutes** (default), so boards that start late or sit on another circuit don't set it off. Changeable per group in the app, 1 minute to 2 hours, or off.
  - The board flashes a warning on its light, in a pattern nothing else uses (amber is the warning colour). It clears itself when the partner answers. Update the light guide in both apps.
  - The app names it at the top of the board's page and on the group page: "Gate RX hasn't come back since the power cut, 22 minutes", with what to try: power it off and on,
    or plug it in by USB so the app can restart it.
  - It never switches an output. Never alert for a board taken out of the group, wiped or replaced. Keep it quiet during setup, link tests and firmware updates.
  - On by default for everything except vehicles, where boards are often powered separately. There it can be turned on.
  - This is a fault warning for every job. The security alert for a missing board on Adversarial jobs (item 22) is separate and stays as designed.
29. **Start-up check** (agreed 19 Dec 2026). Warns about boards likely to power up in the chip's install mode. The likely cause is pin 0 rising too slowly (GPIO 0 read low at
  power-up, 19 Dec 2026), so once the firmware is running it times that: pull pin 0 low for a moment, let go with only the weak pull-up, and time how long it takes to read high.
  - Only a few milliseconds, once per power-up, before pin 0 is used as the BOOT button. If the button is held, skip it. Never drive the pin high: the button shorts it to ground.
  - Report the time in `info`. The app shows it under Board, Details, and warns on the board's page if it's slow: the board may not start after a power cut, and a 10k resistor
    from pin 0 to 3.3 V should fix it. Log it on every connect.
  - **The limit isn't known yet.** Don't guess one: show the number first, and set the warning level after readings from boards that do and don't get stuck. Say in the app
    that it's a hint. It can't see a slow power supply, or a board that never starts.

30. **Bluetooth as a connection type between boards** (agreed 19 Dec 2026), beside normal wireless (ESP-NOW), LoRa and cable. Uses Bluetooth 5's long range mode (Coded PHY),
  which hears weaker signals than normal wireless but is slower. All today's S3 boards have it. Picked per RX in setup's link step, like the others. A trial: normal wireless stays the default.
  - **Prove it first, as a small test build, before touching the app:** two boards passing our frames by extended advertising on Coded PHY, one sending and one always listening, both ways.
    `NimBLE-Arduino` is pinned at 1.4.3: check it can do this without breaking phone Bluetooth on every other board, or say what has to change. Note the
    delay, the share lost and the weakest signal. If it can't keep up, stop and ask.
  - **Same frames, same security:** our own encryption, separate keys, counters, answers and resends, unchanged. No Bluetooth pairing between boards. Our frames are up to
    250 bytes, so they need extended advertising. Set resends, heartbeats and timeouts for its real speed, as LoRa has its own.
  - **Phone Bluetooth is off on any board using the Bluetooth link** (agreed 19 Dec 2026), so the link gets the whole radio. No advertising to phones, no 10 minute window after
    power-up. The app reaches those boards by USB, or after the interrupt sequence (below).
    - Say so before it's picked, with a confirm: "Phones can't connect to these boards by Bluetooth any more. You'll need the USB cable, or your Interrupt Bluetooth comms sequence, to change or check them."
    - **It can be picked while set up over Bluetooth, and takes effect at a restart** (agreed 19 Dec 2026). The phone stays connected and finishes the setup: pins, names, keys,
      sequences. The last step saves the link type and says "Reboot now", with the warning above. After the restart the board is on the Bluetooth link and no phone can connect.
      The same over USB, so there's one way of doing it. Until the restart the board stays exactly as it was, and the board's page says "Restart to finish".
    - **"Interrupt Bluetooth comms" sequence** (agreed 19 Dec 2026): a switch sequence on the TX that pauses the boards' Bluetooth link and lets a phone in for 10 minutes, no cable needed.
      Recorded like the pairing sequence, on the phone or the board's switches, and optional: without one it's USB only, and the app says so.
      - The TX tells its RXs first (sealed, answered), so they pause and open to the phone too. An RX that doesn't answer stays as it is, and the app names it.
      - Only phones the boards already know get in, with the same group key proof as now. It isn't a way to add a stranger's phone.
      - While paused, switches do nothing on the RX and its outputs go to their lost-link setting. Say that when it's being set up. The missing partner alert doesn't count a pause.
      - The link comes back by itself after 10 minutes, or straight away from a "Resume link" button in the app. A power cut ends the pause too. If a phone is mid-save, finish that first.
      - The link type can be changed back during a pause.
    - **Both sides remember each other, they just don't connect.** The TX and the RX keep the phone (its keys and any paired phones). The phone keeps both boards in their group, marked
      "don't connect by Bluetooth", and never tries them by itself. Nothing has to be set up again if the link type is changed back.
    - The app then expects to lose the board: no reconnecting, no error. It says what to do next: "Now set up the other board the same way", or "Check the lights".
    - **Safety net:** until the two boards have linked this way once, phone Bluetooth opens as normal after each power-up if the partner hasn't answered within 5 minutes, so a bad
      setup can be fixed without a cable. After the first good link it stays off for good, power cuts included. Changing back is by USB, or after the interrupt sequence.
    - It ends any phone connection and pairing lock choices that no longer mean anything: hide or grey them on that board and say why. Paired phones are kept, and work again if
      the link type is changed back. A wiped board goes back to normal Bluetooth setup.
    - **Not on a vehicle with paired phones** or one that will use Ratwire Ride, which needs Bluetooth. Say why, instead of just leaving it out.
    - Nearby (Bluetooth) and the board's page say "Bluetooth link: USB or interrupt sequence only" for these boards, not "Bluetooth off".
  - A group on Bluetooth link alone doesn't need Wi-Fi, so switch it off there to give Bluetooth the whole radio. Distance measuring needs Wi-Fi: say so, and show signal strength.
  - **Not for a starter**, same rule as LoRa, until its delay and cut-off are proven. Brake lights stay off it too.
  - Offer it only when every board in the pair has firmware that can do it, and name the one that can't.
  - Link test, long test, "who's there" and the shared results say `Bluetooth link`, so it can be compared with item 27 and normal wireless in the same two spots.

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
    Bluetooth**, because `EspLoader` can't flash a locked chip. There's no such update path now. It needs two app slots: 16 MB and 8 MB boards have them, the `huge_app` board doesn't.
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
