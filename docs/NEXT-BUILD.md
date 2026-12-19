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

31. **Bluetooth: find a board that's on its own, and confirm it's really on** (20 Dec 2026). Reported: Bluetooth was turned on for the RX from the TX (over USB), the TX was then switched
  off, and the phone never found the RX. No error, nothing. Cause not proven on the bench: the list below is what reading the code turned up.
  - **Started, on the branch `bluetooth-find`** (not merged, no change notes, features.json or PDF yet). Review it, finish it, then delete the branch:
    - App, `BlePages`: the 15 s timer from an earlier look cut the next one short, the page said "Looking…" for ever after it had stopped, and a scan Android refused said nothing. It
      now looks for 30 s, says how it went and what to check, waits when Android would ignore a new scan (5 starts in 30 s), and says so if Location is off on Android 11 and older.
    - App, `BleLink`: 25 s to connect instead of 10, since a board talking to its partners shows itself only about once a second.
    - Firmware 0.31.1: a board that can't hear any partner stays at full-speed advertising (`Partners::anyUp`), with a test.
  - **Confirmation from the far board.** After "Keep open for 1 hour" the app waits for each board's own check-in and says, by name: "RX: Bluetooth is on for 1 hour", or after about 20 s
    "No answer from RX, so its Bluetooth may still be off". Never just "Asked". "Keep Bluetooth open for 1 hour" lists every board, boards with the pairing lock on included (they stay shut).
    - It must mean Bluetooth is really broadcasting, not only that the timer was set. Today the check-in is sent before Bluetooth starts and only carries the time left. Send one once it has
      started, with two new check-in flags: "this firmware says whether it's on air", and "on air" (advertising, or a phone connected). `partners` passes it on for each board and for `me`.
    - A board with older firmware: say its timer is set but it can't confirm until it's updated. Old and new firmware must keep understanding each other's check-ins.
    - The board's row shows "Bluetooth on for" only while it's on air. Timer running but not on air shows as a fault, not as on.
  - **Put itself right.** Bluetooth meant to be open, no phone connected and not advertising for a few seconds: start it again, count it, and write it in the log and Board stats.
  - **Check closing and reopening.** Opening after it has closed (10 minutes up, or turned off) restarts the whole Bluetooth library (`deinit(true)` then `init`, NimBLE-Arduino 1.4.3). Look for
    faults there first, on the RX side above all, as that's the path in the report. Also check advertising while the board listens to both ESP-NOW modes with its signal readings running.
  - Bench test to write for it: both boards on more than 10 minutes so Bluetooth has closed, TX on USB, turn the RX's on from the app, see the confirmation, TX off, find and connect to the RX.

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
