# Next build

Agreed with Nathan, not built yet. Build the whole list in one go when he says so, then clear it.

Items 30, 32, 33 and 39 to 49 were built in one pass on 21 Dec 2026 (firmware 0.37.0), and item 50 on 22 Dec 2026 (firmware 0.38.0):
see "What's left of the 21 Dec builds" below.

Built on 22 Dec 2026, waiting on bench tests: firmware 0.40.0 (Bluetooth off crash, crash reports, Radio menu buttons, cancelling a security upgrade) and
0.41.0 (Find quietest channel), 0.46.0 (Outputs, live), 0.47.0 (item 51, Bluetooth power), 0.48.0 (both N16R8 boards were updated to it over Bluetooth at about -95 dBm, 4 to 4.5 minutes each, and the app reconnected by itself after the restart; quicker RX updates through the TX still to try, and 0.49.0, Connect through this board, too: on 0.47.0 the bench got 0.8 KB a second over USB and 0.2 over Bluetooth), 0.43.0 to 0.45.0 (the gateway, see "Waiting for the gateway board") and 0.42.0 (item 56, several TX boards on one RX: needs a bench test with three boards). The Bluetooth crash counts as fixed only once it has been tried on real boards.

**Bench, 22 Dec 2026, on 0.45.3**: a phone stayed connected to the TX for 27 minutes, 12 of them at 15 m with 343 link tests, with no crash (0.45.1 lasted 10 s to 3.5 minutes).
Good so far, not proven. Find quietest channel works. A second TX (a Heltec) added to the job switched the RX, 6 presses out of 6. The ESP32-S3 N16R8 boards sometimes read BOOT low at power-up and sit in the
installer until they're powered again: 10k from pin 0 to 3.3 V, and 10k with 1 uF on EN, go in every board design, and on those boards before they run a gate.

**Open: a second Bluetooth crash** (Nathan's log, 22 Dec 2026, TX on 0.41.0). With a phone connected the TX restarts after 5 to 20 seconds, four times out of four. The report puts it inside
Espressif's own Bluetooth library (`r_lld_con_frm_isr`, a connection's timing interrupt), reading its shared memory after that memory's map was cleared. It isn't the 0.40.0 crash, which is
fixed. Espressif lists a fix for a crash like it when Wi-Fi and Bluetooth run together (ESP-IDF 5.1.5); our toolkit is built on 4.4.7, so it doesn't have that. 0.45.1 hangs up before closing
Bluetooth, reads the chip's temperature only with no phone on, and adds "last doing" to the report. **0.45.1 didn't stop it** (crashed 10 s after a phone connected, at the same address, last doing "bt partners"). In the
0.41.0 crash at `r_sch_arb_insert` a register held junk one instruction after it was loaded, so something is spoiling registers during the Bluetooth interrupt. 0.45.2 copies the idea of
Espressif's fix (their interrupt moved to level 3): ours is wrapped to hold off levels 2 and 3. It also adds registers and the list of switched-on interrupts to the report. If it still
happens: read those, and try the same with long range mode off. If it's the library, the fix is moving to a newer toolkit (Arduino core 3.x), a build of its own that every board has to be tested on.

## App, no new hardware needed

22. **Security tab, the Adversarial parts** (the tab is built, with pairing lock, Ghost Start / Ghost Switch, the switch sequences, paired phones,
    access cards and encryption). Add once the Adversarial build exists (not on vehicle jobs): security mode, PIN and biometrics, tamper switch,
    boards this one trusts (and removing a lost one), missing-board alert. Show what's on and off at a glance, like the rest of the tab.

## Firmware and app, works on today's boards

52. **Ratwire in its own repository, and out of the Ratcomms app** (agreed 22 Dec 2026). A build of its own, in three rounds: `docs/RATWIRE-SPLIT.md`.
    Rounds 1 and 2 are built; round 3 (vehicles out of the Ratcomms app) waits for bench checks.

58. **Warn when an input stays open or closed** (agreed 23 Dec 2026). Any input, not just a gate: pick open or closed, pick how long, and it warns.
    A gate left open, a shed door, a pump float. Builds on the held-for times already in the Rules page (firmware 0.36.0), so the new part is the warning.
    - **On site, no new hardware:** the board's light, a line at the top of the board's page like the missing partner alert, and an output if one is picked (buzzer, beacon).
    - **Phone alerts away from the site** need the gateway and a hosted server (see "Waiting for the gateway board"): a second step.
    - Still to agree: does it clear itself when the input goes back, does it remind again while it stays that way, and can it be muted. Not on vehicle jobs unless asked for.

59. **The board's clock corrects itself** (agreed 23 Dec 2026). Each time a phone sets the clock, the board compares its own time with the phone's, works out how fast or
    slow its crystal runs, and corrects for it from then on. Every connect improves it. No new hardware. Lives in `firmware/src/timekeep.h` (tested on a PC).
    - The phone sends local time, so a daylight saving or time zone change must not count as drift: ignore jumps far beyond what a crystal can do.
    - Only learn from a stretch the board was powered for the whole time, and long enough to measure (the clock is in whole seconds, so a day or more, not minutes).
    - Learn only from a phone (or the gateway's internet time, item 60), never from a time another board passed on. Save the correction, so it lasts through a power cut (the time itself doesn't).
    - Second step: heat. The crystal drifts with temperature, so log it with the chip's own sensor (it reads warmer than the air) and see if it's worth correcting for.
    - Show it in Board stats: how far off the clock was at the last connect, and the correction in use.

60. **The gateway gives the boards the time** (agreed 23 Dec 2026). The gateway already gets internet time, but only uses it for its own log. It should pass it to its TX, and
    the TX to its RXs, so after a blackout (every board off at once) the clocks come back with no phone. Sites with no gateway keep using the phone, as now.
    - Send local time, from the time zone already set on the gateway, and only once it has real internet time: never pass on a time it got from the group.
    - Today a board whose clock was set by a phone ignores every other board's time (`TimeKeep::offer`). Internet time needs its own source that may correct it, and daylight
      saving must reach the boards on the day. A board mustn't be able to pose as the gateway: only the group's own gateway counts.
    - Item 59 can learn from this time too, which gives it a steady source without a phone visit.
    - Can be written and PC tested now with the pretend gateway; proving it needs the real gateway board. Not on vehicles.

61. **LoRat as a link, experimental** (agreed 23 Dec 2026). LoRat beside ESP-NOW, LoRa and Bluetooth in setup, on the N16R8 board only, with the whole LoRat protocol and the tools that make sense over it (Link test, Range test, ping, signal,
    status, time, roll call, dummy messages). It takes the whole radio, so picking it says the board has to restart, and the board starts up in LoRat and nothing else. One firmware, with LoRat inside it. Everything goes over USB while it's on. Outputs only switch once "Let LoRat switch
    outputs" is turned on, and never on vehicle jobs. The whole job, in one release: `docs/RATCOMMS-BUILD.md` in ngentil/LoRat.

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
- **Updating RXs through the TX (item 50, firmware 0.38.0)** is built: the TX and every RX need 0.38.0 once, by USB or Bluetooth,
  before it works. It goes one piece of 160 bytes at a time, each answered, so it's the slow but sure way; to prove on the bench: how long
  a full RX takes, and what happens at the edge of range.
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
  - App: straight after connecting to the chip's installer, hold GPIO 48 low (register writes) so the watchdog can't cut an install in half. For esptool on a laptop, say to close JP4.

## Waiting for the gateway board

Built on 22 Dec 2026 and checked by the PC tests, **not tested on the real board**: the RatGW gateway (item 53, firmware 0.43.0 and 0.44.0), the server and the pretend gateway
(`server/`), asking by AI, and control by AI (item 57, firmware 0.45.0). How each part works: `firmware/README.md`, `server/README.md`, spec Appendix A, section M.

When the LilyGO T-ETH-ELite (H744) arrives, in this order:
  1. It starts every time, 20 power-ups in a row (45 and 46 are boot pins), on USB and on network cable power (OTG switch off).
  2. Install, Add a gateway from a TX, and it hears the TX. The TX and its RXs work exactly as before, with it on and with it unplugged.
  3. The network cable: connected, unplugged, plugged back in. The time comes from the internet.
  4. The status page from a phone: address by name and by number, the password, a wrong password.
  5. The log through a power cut, then a night of it.
  6. My own server, then GitHub, then both at once. Watch free memory with two secure connections open.
  7. Control, on a bench light only, then a relay with nothing on it. A real gate only after an independent look at it.

Still to agree or do:
  - Which host and web address the server gets when it leaves the laptop. Until then, nothing is opened to the internet.
  - Control's starting values (Claude's picks): the TX passes it on, a yes lasts 60 seconds for one action, a command 10 seconds, the last thing asked for wins, never on vehicles.
  - Disarming an alarm by AI was left out: the arm key is a switch at the site, and going round it would need a second way to disarm. Notifications to the owner's phone need hosting.
  - The memory card slot isn't used. Test logs aren't sent on yet.

54. **Ethernet between boards** (agreed 22 Dec 2026; spec section 4). After item 53, which brings the Ethernet side. Needs two boards with Ethernet.
  - A network cable as another link driver (`links.h`) from TX to RX, straight or through a network switch: same sealed frames, keys and answers. Not on vehicles.
  - The W5500 doesn't sort out crossed wires: board to board needs a crossover cable, through a switch any cable works. The app says so when there's no link.
  - Add it to the link test and to the link choice, only on boards with an Ethernet port.

## Waiting for an ESP32-S3-WROOM-1U-H4 to test on

55. **Production module for Ratwire** (agreed 22 Dec 2026; RATWIRE `hardware/reference/moto32/NOTES.md`). Must pass before any boards with it are ordered.
  - Firmware: a build for 4 MB with no PSRAM and its own storage layout: two app slots of 0x1C0000 from 0x10000, and 0x70000 for logs, so wireless updates and undo keep working.
  - App: a board type for it, and `Radios.rxUpdateWhy` must stop treating every 4 MB board as one slot.
  - Test: an update over Bluetooth and through a TX, undo after a bad one, a 24 hour test with free memory watched, then heat in the potting.

Not for building yet, in the spec as a future upgrade: the smart watchdog (a small programmable chip beside or instead of the TPS3431).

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
