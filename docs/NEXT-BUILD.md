# Next build

Agreed with Nathan, not built yet. Build the whole list in one go when he says so, then clear it.

**This build's scope (set 21 Dec 2026): items 30, 32, 33 and 39 to 49.** Not started yet. Item 30 goes in without Nathan's bench results
from the test build, so it stays opt-in per RX with normal wireless as the default. The other items stay on the list for a later build.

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

39. **Rename "Change what this board does" to "Rewire this board"** (agreed 21 Dec 2026), on the board's page (`BoardHome`), with one plain
  line under the button:
  - TX: "Change what's plugged in and what each button does."
  - RX: "Change what this board switches on, and from which buttons."
  - "Set up this board" stays as it is for boards not set up yet. Boards set up the older way get the same name and line.
  - Nathan, 21 Dec 2026: the separate Rules page overlaps setup; first setup stays as it is for now. More changes to come with this one.

40. **Wiring screen wording** (agreed 21 Dec 2026): in `Setup.wireTo`, the small line above the big pin label reads "<name> wired to"
  instead of "<name> to" (for example "Gate button wired to" over GPIO 4). Everything else on that screen stays as it is.

41. **Input questions in proper terms** (agreed 21 Dec 2026), in `Setup.wireIn`: same logic, new words.
  - "Switch type": "Momentary (push button, springs back)" / "Latching (toggle switch, stays where you put it)".
  - "What a press does" (momentary only): "Hold to run" / "Push on, push off" / "Timed (runs for a set time)".
  - "Contacts at rest": "Normally open (NO)" / "Normally closed (NC)".
  - Shorter hints: "Usually: momentary, timed." and "Reads open now. Not touching it? Pick NO ✓" (or NC, as the pin reads).
42. **"What is it?" device field, reference only and optional** (agreed 21 Dec 2026). Under Switch type, a drop-down plus a custom entry
  naming the physical device, labelled "What is it? (optional)". Leaving it blank is fine and it never blocks Next. It changes nothing in how the input works: it's saved with the input and shown wherever the input is shown again (Rewire this board,
  board page, job sheet and job file), so it's handy when rewiring. Blank by default ("Not set"). The list, grouped:
  - Buttons and switches: push button, mushroom e-stop, key switch, toggle switch, rocker switch, rotary/selector switch, foot switch,
    pull cord switch, membrane keypad button.
  - Position and limit: micro switch, roller lever limit switch, plunger limit switch, tilt switch, door/gate contact.
  - Magnetic: reed switch, Hall effect sensor.
  - Proximity: inductive sensor, capacitive sensor, photoelectric beam (through-beam / reflective), PIR motion sensor, microwave motion sensor,
    ultrasonic sensor.
  - Level and flow: float switch, pressure switch, vacuum switch, flow switch, level probe.
  - Temperature and others: thermostat, bimetal thermal switch, humidistat, rain sensor, light sensor (LDR / photocell), vibration sensor,
    smoke/gas detector dry contact.
  - Other systems: relay contact, alarm panel output, gate controller output, PLC output, timer contact, card reader / keypad output.
  - Custom… (free text).
43. **Input test card says "Activate input"** (agreed 21 Dec 2026). The live test card in Setup.wireIn:
  - Title "Activate input" instead of "Press it and watch this light" / "Set it off and watch this light". New.
  - The input's icon in the app lights while the input is on, and the board's built-in LED lights at the same time. Already works: the
    app's peek command sends the input's look ("show") and the board answers "lit", which drives the icon; the board LED follows the same state.
  - Boards differ (RGB LED, single-colour LED, or none), and the board record already knows which (ledType rgb / plain / none). Firmware
    already handles all three: RGB shows colours, single-colour just goes on and off, none skips the LED and still answers "lit", so the
    icon works on every board. New: the grey line under the title only talks about the board's light when the board has one ("The light on
    the board comes on too." for single-colour, the current colours wording for RGB), and with no LED it says only that the icon lights.
44. **"Save the TX" screen hints** (agreed 21 Dec 2026), in `Setup.finishTx`:
  - Under "Name this job", short grey hint lines:
    - "Where it is + what it controls, like Front gate or Shed roller door"
    - "Name it so you'd know it in a list of jobs, like Back shed lights"
    - "Add the site if you have more than one, like Farm main gate or Depot roller door"
    - "Keep it short: this name shows on every board in the job"
  - The name box starts empty with the grey placeholder "e.g. Front gate" (today it's pre-filled with the job type's name, like "Gate or
    door", and the placeholder "Like Dad's ute" never shows). If left empty, it falls back to the job type's name as now.
  - The pin lines read "Open button wired to GPIO 4" instead of "Open button  →  GPIO 4" (same wording as item 40).
  - Example names stay generic: no real places.
45. **Link test moves into Tools** (agreed 21 Dec 2026): take "Link test" off the board page's main list (`Screens.board`, the
  `LINK_TEST` row handled in `BoardHome`) and put it on the Tools page (`BoardHome.tools`) next to Site survey, Relay finder and Write an NFC
  tag. Still shown only when the board is set up and in one of the phone's groups, with the same grey line as now ("Signal, range, heat map
  and long test" on a TX, "Test messages to the TX, signal and range" otherwise). The Tools row's grey line becomes "Link test, site survey,
  relay finder, NFC tag" when the link test is there.
46. **Simpler Rules page** (agreed 21 Dec 2026). The Rules page stays in the Board menu and holds four things, each per output:
  - **Time limits:** an output only works between set times, like the gate light only at night. Already works (the "only between" time
    window on a wiring-map entry, firmware 0.36.0).
  - **Schedules (new):** switch an output on and off at set times by itself, like the shed lights on at 6 pm and off at 10 pm, with days of
    the week. Needs new firmware: a time-triggered output with no input behind it (a new kind of map entry or a small schedule list in the
    config, older boards ignore it safely). Same clock rules as now: the phone sets the time, boards pass it on, and a rule waits while the
    board doesn't know the time.
  - **Wait time:** only switch after the input has been on for a set time (held for). Already works.
  - **While another output is on:** only switch while another output is on (or off). Already works.
  - **Simple layout:** a list of the board's outputs with a short line under each saying its rules ("Only 6 pm to 6 am", "On 6 pm, off
    10 pm, Mon to Fri", "After 3 s"), tap one to add or change a rule.
  - **Readings leave the Rules page** for their own menu (item 47). Setup stays exactly as it is. Boards keep settings they already have.
  - The rules logic (`Rules.java`, `RulesTest`, firmware router) stays; `RulesPage.java` is reworked to this layout.
  - Update the Feature map and spec mentions of the Rules page (features.json rules-page, build.py, roadmap, README, CHANGES).
47. **Readings menu of its own** (agreed 21 Dec 2026), a row on the board page, replacing readings on the Rules page:
  - **Only on boards with real analog inputs** (KinCony and custom carrier boards). Bare ESP32 boards don't show it, since a bare pin only
    safely reads 0 to 3.3 V. New: board profiles (`firmware/profiles.py` → `boards.json`) don't list analog inputs yet, so each profile gets
    an `analog` list (input name, pin, what it reads: voltage range or 4-20 mA); the menu shows only when that list isn't empty.
  - **List:** each reading with its live value ("Tank level: 64%", "Battery: 12.6 V"). Live values already come from the board's status.
  - **Add a reading, one step per screen:** type (voltage, 4-20 mA, or a sensor from a list), which analog input (from the profile), then
    name and unit.
  - **Scale it:** what the lowest and highest raw values mean (like 4 mA = 0%, 20 mA = 100%), with the live value shown to check. The
    firmware already scales two points (mv0/v0, mv1/v1).
  - **Levels (optional):** set points like "Low below 20%" that the Rules page can use. The firmware already has below/between levels.
  - Existing readings carry over. Saves with the same `{"cmd":"rules"}` analog list as now, so no firmware change except the profile list.
48. **Remove the Board profile picker** (agreed 21 Dec 2026). It's redundant: the board is confirmed when Ratcomms is first installed, and
  tapping any row just restarts the board. Take "Board profile" off the Board menu (`Screens.boardMenu` PROFILE row, `BoardHome`) and drop
  `ProfilePage`'s picker. Show the board type read-only where the board's Details already appear (like "ESP32-S3 DevKitC (N16R8), status light
  on pin 48"), using the profile the board reports in its info. The board profiles as data (`boards.json`, the firmware's profile) stay,
  since item 47 (Readings) and the LED handling use them. The firmware's USB-only `board` command can stay for the installer.
49. **"Move to its own keys" card, simpler, with a cancel** (agreed 21 Dec 2026), the amber card on the board page (`BoardHome`, shown
  while the job gives each board its own keys and this board hasn't moved yet). Card wording approved by Nathan, word for word:
  - Title: "Upgrade this board's security"
  - Text: "Each board keeps a digital key inside it that lets it talk to the others. Right now every board in this job has the same key, like
    one key that opens every door in the house. Upgrading gives each pair of boards its own key, so if someone steals the gate board, they
    can't use its key to control the shed. Nothing else changes. 2 boards still to upgrade." (the count as now, left out when only this
    board is left; "the gate board" and "the shed" stay as the fixed example)
  - Buttons: "Upgrade" (main, does what "Move it" does now) and "Not now" (plain). Not now hides the card for this board (remembered on the
    phone). New: the upgrade also gets a row on the board's Security tab, since today the card is the only place to do it.
  - **The walkthrough after tapping Upgrade gets the same plain style**, written in the build: every screen and message (progress, which
    boards are done or still to visit, the USB-cable line over Bluetooth, errors, finished) in everyday words with the same digital key
    picture. No jargon like "partner", "pairwise", "own keys" or "shared key": say "the boards it talks to". Covers `BoardHome`'s card and
    progress page, `KeySync` messages (move, too-old firmware, needs USB, board refused) and the still-to-upgrade list in `MainActivity`.
  - **The upgrade walkthrough stays open across boards.** Today the upgrade is one board at a time from the board page, so unplugging the USB
    cable closes it and goes back home. New: it runs as a guide (the `a.guide` / `unplugged()` hook that setup's TX-to-RX steps in `ToRx`
    already use), so unplugging one board doesn't close it or jump back to the board page. It waits on a plain screen like "Plug in the next
    board: Shed RX (2 of 3 left)", picks up the next board when it connects (and says so if a different board is plugged in), and carries on.
    It only closes when Finish is tapped, or on purpose with Back. Same check for the other walkthroughs that visit several boards (the dead
    board swap in `SwapPage`, setup's TX-to-RX steps): any that close on unplug get the same fix.
  - **Agreed walkthrough, screen by screen** (approved by Nathan 21 Dec 2026; board names and counts are examples, filled in live). It does
    every board in the job still to upgrade in one go:
    1. Card: the approved "Upgrade this board's security" text above, with Upgrade and Not now.
    2. Start: "Let's give each board its own key. You'll plug into each one by USB. 3 boards to do: Gate TX, Shed RX, House RX." with Start.
    3. Working: "Giving Gate TX its own key… Keep it plugged in."
    4. Board done: "Gate TX is done ✓. Unplug it and plug in the next board: Shed RX (2 left)."
    5. Waiting: "Waiting for Shed RX… Plug in the USB cable." Picks the board up as soon as it's plugged in.
    6. Wrong board: "That's House RX. It needs doing too, so we'll do it now." Or, if it's already done: "That's Gate TX, it's already
       done. Plug in Shed RX."
    7. Problem: "Shed RX didn't take its new key. It still works as before. Try again, or skip it for now." with Try again and Skip.
    8. All done: "All 3 boards have their own keys now. Each board only trusts the boards it talks to." with Finish.
    - If one was skipped, the end screen says: "2 of 3 boards done. House RX still uses the old shared key. You can finish it later from its
      Security tab."

## Software-defined Ratcomms: what's left

Items 34 to 38 were built in one pass on 21 Dec 2026 (firmware 0.36.0, app 3.268): the Rules page, editable presets, held-for times,
"while an output is on", a switch sequence as a button, time of day with the phone setting the clock and boards passing it on, link drivers,
sensor readings, board profiles and presets as a data file. They wait on bench tests (Feature map). What's left of them:

- **Outputs above 16.** Readings use their own channels (17 to 48), so a board can have more than 16 things to act on, but outputs and switch
  inputs are still 16 each: lifting those means new check-in and ack formats. No board has more than 16 outputs yet.
- **Readings** get their own menu (item 47).
- **Bluetooth between boards** (item 30) goes in as the fourth link driver once its bench test is done.
- **Time of day with no clock.** A rule with a time of day waits (doesn't run) until the board knows the time. Change to "runs any time" if that's wanted.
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
