# Next build

Agreed with Nathan, not built yet. Build the whole list in one go when he says so, then clear it.

## App, no new hardware needed

22. **Security tab, the Adversarial parts** (the tab is built, with pairing lock, Ghost Start / Ghost Switch, the switch sequences, paired phones,
    access cards and encryption). Add once the Adversarial build exists (not on vehicle jobs): security mode, PIN and biometrics, tamper switch,
    boards this one trusts (and removing a lost one), missing-board alert. Show what's on and off at a glance, like the rest of the tab.

## Firmware and app, works on today's boards

30. **Bluetooth as a connection type between boards** (agreed 19 Dec 2026), beside normal wireless (ESP-NOW), LoRa and cable. Uses Bluetooth 5's long range mode (Coded PHY),
  which hears weaker signals than normal wireless but is slower. All today's S3 boards have it. Picked per RX in setup's link step, like the others. A trial: normal wireless stays the default.
  - **Test build made 19 Dec 2026** (`bench/ble-link`, release `ratcomms-bletest-b…`, not in the normal firmware): waiting for Nathan's bench results
    (round trip, share lost, weakest signal each way). Found so far: NimBLE-Arduino 1.4.3 can do it with `CONFIG_BT_NIMBLE_EXT_ADV=1`, but that removes
    `NimBLEAdvertising`, so the firmware's phone advertising must move to `NimBLEExtAdvertising` (legacy adverts, which phones see as now) before the
    link goes into the firmware. A 250-byte frame is chained over more than one packet on Coded PHY (125 kbit/s), about 20 ms on the air per copy.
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

32. **Radios menu: what's left** (agreed 20 Dec 2026). The Radio menu itself is built (app 3.256, firmware 0.34.0): each board's Bluetooth, signal, the group's
  channel and long range for every board at once, LoRa settings shown, and a board left behind finding its group. Still to build:
  - Turn **Wi-Fi** (normal wireless, ESP-NOW) off or on, on the board that's plugged in or on any board it talks to. Off means the radio really shut down
    (Wi-Fi stopped), for power draw. Turning it back on is always allowed. A board with Wi-Fi off can only be reached by LoRa, cable, Bluetooth or USB until its
    time is up: say that before it's turned off, and say which board can still reach it. Shown as off only once that board says so. Older firmware: say it needs updating.
  - Off for a time picked in the app, from 60 seconds to 24 hours (Wi-Fi, and Bluetooth instead of "until the next power-up"), back on by itself, through a power cut
    too if it's still within the time. The boards have no clock, so the time left is saved every minute and the time it was unpowered doesn't count.
  - Changing LoRa settings (frequency, spreading factor, power) for the whole group at once. Today they're only shown, set at setup.

33. **Firmware updates over Bluetooth** (agreed 20 Dec 2026). On the existing **Update firmware** page, beside USB, not in a menu of its own.
  - Through the running firmware into the second app slot, check the image before switching, and go back to the old firmware if the new one doesn't start.
    Commands signed like every Bluetooth command.
  - 16 MB and 8 MB boards have two app slots. The board on the `huge_app` layout doesn't: say so on its page and keep USB.
  - The same path the Adversarial build needs (see "Updates through the running firmware" below), so build it once for both.
  - A full update takes a few minutes: show progress and keep the board's Bluetooth open until it's done.

## Software-defined Ratcomms (agreed 21 Dec 2026)

All five moves are agreed. Two rules for every one of them:
- **Today's setup flow stays as it is.** The new parts sit beside it, not in it: the same screens, the same questions, the same order.
  Anyone who never opens a new page sees no change.
- **Nothing that works now may break.** Boards and groups already set up keep working, older firmware keeps working beside newer
  firmware, and the PC tests (including `firmware/test/e2e`) pass unchanged before anything ships.

34. **IF/THEN rules and presets.** The wiring map already is "when this input does this, and these interlocks hold, do that to my output".
  - "What does the RX switch on?" stays as it is and still writes the rules. A separate **Rules** page in the Board menu shows a board's rules as
    "When [input] [is on, pressed, held, pressed 3 times] and [conditions], then [output] [on, pulse, toggle, flash] for [time]", and lets them be changed or added.
  - Presets (gate, alarm, pump, vehicle) become ready-made rules. "What are you setting up?" and "What's it going in?" keep the same choices.
  - Firmware: add "for at least N seconds", "while output X is on", and let a switch sequence switch an output like any input.
  - Older firmware skips config keys it doesn't know, so the app must refuse a rule that needs newer firmware and name the board to update.
  - Time of day conditions ("from 6 PM to 11 PM"), using the clock the phone sets (see Decided below).
  - Simple on purpose: a cap on rules per board (40 map entries today), no nesting, no variables, no scripting.
35. **Link drivers.** Normal wireless, LoRa and cable move out of `main.cpp` behind one interface (send, listen, describe), each saying its speed,
  largest frame, delay and power use. Resends, check-ins and timeouts come from the link, not fixed numbers.
  - **Nothing anyone can see changes:** frames, keys and security stay exactly the same, and starter cut-off and brake timings keep their exact
    numbers (`FAST_CUT_MS`, `CABLE_CUT_MS`, `PRIO_*`). Bench test normal wireless and LoRa before release.
  - The app reads what each link can do from the board and only offers what that link can carry.
  - Item 30 (Bluetooth link) then goes in as the fourth driver.
36. **Sensor values, not just on and off.** Voltage and 4-20 mA readings with thresholds, like "pump on below 20%, off above 90%".
  - Firmware: read each analogue terminal, scale it to real units, send a **new** value message type (older boards ignore it) when it moves past a
    set step and with each check-in, and threshold conditions with a gap between on and off so outputs don't chatter.
  - Lift the 16-input and 16-output limit in the same change, without changing today's messages: boards on older firmware stay at 16.
  - App: voltage and 4-20 mA become more things to add on "What's wired to the TX?", only on boards that can read them, with a calibration
    step, live readings and thresholds on the Rules page. Testable now on an S3 analogue pin with a resistor divider.
37. **Boards described as data.** Pins, light, LoRa and expanders come from a board profile saved on the board, picked on the firmware install page,
  with today's build flags as the fallback, so a board with no profile works exactly as now. The setup steps stay the same. Fewer firmware builds;
  boards with different flash sizes still need their own. The app reads back what each terminal can do.
38. **Presets as a data file.** The job catalogue moves from `Job.java` into a JSON file, the way `features.json` works, so a new job type needs no code.
  The same config must come out: check with `firmware/test/e2e` that every preset gives identical board settings before and after. Best after 34.

**Decided 21 Dec 2026:**
- **One pass (Nathan, 21 Dec 2026):** build 34 to 38 together, time of day rules and time sharing included. Item 30 (Bluetooth link) is not part of it.
- **Presets are editable:** picking one fills in its rules, and any of them can be changed afterwards on the Rules page.
- **Time of day rules:** the phone sets each board's clock whenever it connects. Boards with no time set yet skip time of day conditions and the
  Rules page says so. **Only one board has to know the time** (Nathan, 21 Dec 2026): a board that has it passes it to any board in its group
  that doesn't, sealed with the usual keys like every other message, so a board that lost power gets it back without a phone. A power cut
  across the whole site still needs a phone to connect once (or the time server below).
  Later idea, not part of this build: an ESP32 time server (NTP) on site that the boards set their clocks from.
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
