# Next build

Agreed with Nathan, not built yet. Build the whole list in one go when he says so, then clear it.

Items 30, 32, 33 and 39 to 49 were built in one pass on 21 Dec 2026 (firmware 0.37.0), and item 50 on 22 Dec 2026 (firmware 0.38.0):
see "What's left of the 21 Dec builds" below.

Built on 22 Dec 2026, waiting on bench tests: firmware 0.40.0 (Bluetooth off crash, crash reports, Radio menu buttons, cancelling a security upgrade) and
0.41.0 (Find quietest channel). The Bluetooth crash counts as fixed only once it has been tried on real boards.

## App, no new hardware needed

22. **Security tab, the Adversarial parts** (the tab is built, with pairing lock, Ghost Start / Ghost Switch, the switch sequences, paired phones,
    access cards and encryption). Add once the Adversarial build exists (not on vehicle jobs): security mode, PIN and biometrics, tamper switch,
    boards this one trusts (and removing a lost one), missing-board alert. Show what's on and off at a glance, like the rest of the tab.

## Firmware and app, works on today's boards

51. **Bluetooth power setting** (agreed 22 Dec 2026), in the Radio menu, on each board's page beside its Bluetooth. Choices:
  - **Default** (picked to start with): the chip's own setting, exactly as boards run today (Ratcomms sets no power now).
  - **Low**, **Normal** and **High**: less range and a little less power draw, the middle, or the most range. Exact dBm for each
    (the ESP32-S3 goes from about -24 to +20 dBm) chosen in the build and shown in small print.
  - Covers the board's Bluetooth to phones and the Bluetooth link between boards (item 30). Saved on the board, kept through a power cut.
  - Works on the board you're connected to and on the boards it reaches, like the other Radio menu buttons. Older firmware: say it needs updating.

52. **Ratwire in its own repository, and out of the Ratcomms app** (agreed 22 Dec 2026). A build of its own, in three rounds: `docs/RATWIRE-SPLIT.md`.
    Rounds 1 and 2 are built; round 3 (vehicles out of the Ratcomms app) waits for bench checks.

56. **Add another TX to a group** (agreed 22 Dec 2026). Build before the gateway (item 53): it works on today's boards, so it can be tried straight away. Not on vehicle jobs.
  - **The aim:** several TX boards working the same RX, e.g. a button at the front door and one at the back, both sounding one siren.
  - **Setting up a TX:** when the phone already knows a job of that type, ask "New job, or add it to one you've got?", then which. Its inputs are picked as normal. Afterwards the TX-to-RX guide
    says which RX boards to visit. "Add another TX" also goes beside "Add another RX" on the last page and on the group page.
  - **Setting up an RX:** the inputs of every TX in the group, under each TX's name; tick what sets off each output, from any mix of them. An RX already in use keeps every rule it has.
  - **Firmware:** the rules already name the board each input is on (`src`), so nothing new is expected there except the limits below. Each TX-RX pair has its own key, as now.
  - **App parts that assume one TX today:** `Setup.txNode`, `Job.mapJson`/`armJson`/`outputsJson`, the board record's `tx` and `sig`, `Setup.stale`, `KeySync.give`, `Groups` warnings, the dead-board swap,
    link test and copy setup. Records already on phones must keep opening unchanged, and a job with one TX must give exactly the same board config as now (`firmware/test/e2e`).
  - **To get right:** one TX going quiet only drops the outputs it alone was holding on; two inputs on one output means either turns it on, and it goes off when neither wants it; toggle from both
    ends works; one arm switch per alarm. Starters and hold-to-run outputs keep to one TX.
  - **Limits, checked and said in the app before they're reached:** a board works with up to 16 others (a gateway counts as one); an RX takes 40 links between inputs and outputs. A TX only waits for
    and resends to 8 RXs on one input (`AckTracker::MAX_WAIT`), and remembers 32 board-and-input pairs (`MAX_USERS`): raise both to match 16 RXs if memory allows, and test it. The replay table
    (`ReplayGuard`) refuses a 17th sender and never frees a slot, so make room when a board leaves the group.
  - PC tests: two and three TXs on one RX, one lost, both pressed, old records, the limits. Then a bench test with three boards.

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

53. **RatGW, first version** (agreed 22 Dec 2026; spec Appendix A, section M). For the LilyGO T-ETH-ELite (ESP32-S3, H744). It can be built before the board
    arrives; everything on Ethernet and pins is then "built, not tested" until it does. **In two rounds, one after the other in the same go** (both wanted now, 22 Dec 2026):
  - **Round A, first, pushed and green before round B starts:** the gateway role, adding one in the app, the board profile, Ethernet, the site log, the local status page, and the log to download from that page as JSON or CSV.
    Works with no server at all: with none set, nothing is sent off the site and the internet is used only to get the time.
  - **Round B:** sending, SIA DC-09, the server, and the same page from anywhere. There's no hosting yet, so the server must run on a Linux laptop on the same network with one command, and
    move to a rented server later with no code change.
    - `server/` in this repository: small, few dependencies, one data file, a README a beginner can follow. It takes the logs, status and alarm events, shows them in plain words, and
      has a DC-09 receiver beside it. A login for the person, and a separate token for each gateway, which can be cancelled. No password, token or key in the repository: made on first start.
    - Always encrypted, on the laptop too. With no web address it makes its own certificate and shows its fingerprint; the app stores that fingerprint on the gateway, which refuses any
      other server. With a web address, a normal certificate (Let's Encrypt). Never a "skip the check" option.
    - **A pretend gateway** (`server/pretend-gateway`): sends made-up boards, events, an alarm and a dropout using the same record format, so the endpoint can be tried before the real
      board arrives. The firmware's JSON, CSV and DC-09 output is checked against the server in the PC tests.
    - Treat everything received as untrusted: size limits, names shown as text only, a gateway can only write to its own site.
  - **Log** (starting values, easy to change): every input change, alarm, fault, dropout and restart, plus each board's health once an hour. Not every message. Kept 90 days on the gateway,
    oldest dropped first, and never so full that the board stops working. In round B each destination is set to **Live** (starting value) or **Daily** (3 am site time); alarms always go at once.
    Kept 90 days on the server.
  - **Live sending** (agreed 22 Dec 2026), to your own server only: as quick as it can be, within a couple of seconds, over a connection that stays open, still outgoing only. Events that happen
    together go together. Everything is numbered, so nothing is lost or shown twice after a dropout, and it catches up in order with the real times.
  - **GitHub as a destination** (agreed 22 Dec 2026), beside or instead of the server:
    - **At most one send every 15 minutes from each gateway, fixed in the firmware** (agreed 22 Dec 2026). Not a setting, not shown as one, and
      nothing gets round it: not alarms, retries, Send now or a restart (the last send's time is kept through a power cut). After 15 quiet minutes the first event goes at once; whatever
      follows waits and goes together. The Gateway page says when the next one is due, and Send now says "Next send at 3:15" instead of failing.
    - Save's check mustn't use up a send or leave a commit behind, so setting up is still instant.
    - GitHub allows about 500 changes an hour for the whole account. Four an hour each at most leaves room for about a hundred busy sites. Obey its "slow down" answers anyway.
    - Files: one readable file a day ("07:02 Front door opened") and one JSON file a day, by site, brought up to date with each send.
    - Token: a fine-grained one for that one repository, contents only. It can read and delete there as well as write, so **one private repository per client**. The app refuses a
      public repository, keeps the token off every screen and export after it's saved, and says plainly when it has expired or been refused.
    - GitHub's certificate is checked properly. Not for alarms someone must act on: the app says so. An example Action that sends a phone notification goes in the README as an extra.
  - **App, adding one:** "Add a gateway" in the Board menu, when connected to a TX that's set up. A gateway can't come first: it joins a TX that already exists, so it isn't
    a choice in new board setup. Then the same steps as "Add another RX": unplug the TX and power it separately, plug in the gateway, install, pair with that TX.
    No outputs step. Afterwards ask whether it should hear another TX in the group.
  - Connected to an RX, or to a TX with no group yet: the row stays and says what to do ("Connect to the TX first", "Set up your TX first").
  - **App, its own page:** the gateway's board page has "Gateway" next to Link test: whether the network cable is connected, the status page on or off with its
    address and password. Round B adds "Where the log goes": Add a destination, then Your server or GitHub. **As simple as possible** (agreed 22 Dec 2026):
    - **GitHub: two boxes, Repo and Key, and Save.** Repo takes `name/repo` or a pasted link. Nothing else to choose.
    - **Your server: two boxes, Address and Key, and Save.** The app shows the server's fingerprint once to confirm if it made its own certificate.
    - Save checks it straight away and says "Connected" or what's wrong in plain words ("That key can't write to this repo", "This repo is public: make it private first").
    - A small "How do I get a key?" under the box opens a short step-by-step with a button to the right GitHub page. Client repositories may be in a GitHub organization: cover picking it
      as the key's owner, and approving the key there.
    - Live and JSON to start with. Format, Live or Daily and the alarm format sit under Advanced, closed. Each destination shows when it last sent, what's waiting, any fault in plain words, and Send now. The group page lists it as a gateway, never as an RX, and "no RX paired" still shows if it's the only partner.
  - **Firmware:** gateway role (`ACK-GW`: logged by the TX, never counts as an RX answering, and resends to RXs don't wait for it), its own key for each TX, Ethernet, the
    site log kept through a power cut and a lost connection, the time from the internet. Outgoing connections only; no command from the server is obeyed (item 57 adds control later).
  - **Board profile** `lilygo-teth-elite`, pins from LilyGO's `utilities.h`: W5500 MISO 47, MOSI 21, SCLK 48, CS 45, INT 14, no reset pin; card slot MISO 9, MOSI 11, SCLK 10,
    CS 12; LED 38. Octal PSRAM, so 33 to 37 are taken. Pins 45 and 46 are boot pins: check it starts every time. OTG switch off when powered over the network cable.
  - **Formats** (agreed 22 Dec 2026; JSON and CSV as downloads in round A, sending in round B): everything the gateway hears (input changes, readings, boards alive or missing, faults, board health, test logs) in whichever format is
    picked for each server, several servers allowed. One internal record, one translator per format, so a new one is an addition and nothing else changes:
    - **JSON** and **CSV** over HTTPS: everything, alarm events included, so JSON alone is enough for a custom server. Versioned, with the site, board and input names, and times with their time zone. Never keys, PINs or switch sequences.
    - (Round B) **SIA DC-09**, optional and off unless picked, carrying Contact ID (`ADM-CID`) over TCP, AES on: alarm events only, sent as they happen, repeated until the receiver answers, plus its regular test message. The app
      asks for the account number, and an alarm code and zone for each input that should report; the rest aren't sent this way. Say so on the page.
    - Test DC-09 against a free receiver (Home Assistant's SIA integration, or SIA's open-source library) before anything real.
  - **Status page on the gateway** (agreed 22 Dec 2026): over Ethernet, for a client to open and read out. One line at the top (all good, or what's wrong and what to do), then each board by
    its name with when it was last heard, then recent events. Plain words, big text, works on a phone. Never show ids, codes, keys, pins or the group's settings.
    - Read-only by design: no command handler behind it at all. Password per gateway set in the app, a wait after wrong tries, local network only, off by default. The app's Gateway
      page turns it on and shows its address (a name like `ratgw.local` as well as the number, because routers change numbers).
    - To work out: a page on a local address can't have a normal web certificate, so the browser may say "Not secure". Accepted for round A. Don't send the password readable: use a challenge login.
    - Not the old web setup page (removed 16 Dec 2026): nothing can be set up from it.
  - (Round B) **The same page from the server**, for Nathan: the gateway sends a small status every few minutes and at once when something changes. Nothing connects in to the site. Always say how
    old it is, and make a gateway that has gone quiet the loudest thing on the page.
  - (Round B) **Server:** a simple self-hosted page that takes the log and shows it. Must be encrypted (HTTPS) with a login for each site. A DC-09 receiver beside it for the alarm events.
  - To agree before it leaves the laptop: which host and web address. Don't open the laptop to the internet.

54. **Ethernet between boards** (agreed 22 Dec 2026; spec section 4). After item 53, which brings the Ethernet side. Needs two boards with Ethernet.
  - A network cable as another link driver (`links.h`) from TX to RX, straight or through a network switch: same sealed frames, keys and answers. Not on vehicles.
  - The W5500 doesn't sort out crossed wires: board to board needs a crossover cable, through a switch any cable works. The app says so when there's no link.
  - Add it to the link test and to the link choice, only on boards with an Ethernet port.

57. **Asking and controlling a site by AI (MCP)** (agreed 22 Dec 2026; spec Appendix A, M4 and M15). Built after item 53, in the same Duet job, in two rounds, the first pushed and green before the second starts. "Built, not tested" until the gateway board arrives, and only tried on a bench light until item 53 is proved on the real board:
  - **How it connects:** the MCP server is part of `server/`, never on a board. An AI (Claude, or whatever the client uses) talks to the server; the server talks to the RatGW down the
    connection the RatGW already opened; the RatGW talks to the boards. Nothing connects in to the site. On the laptop, an AI running on that laptop can use it; an AI in the cloud needs the hosted server. Not through GitHub: too slow.
  - Tried first against the pretend gateway, which must follow the same rules.
  - **Round A, asking only:** what's on, what's open, boards alive or missing, faults, recent events. Always says how old the information is. Works with item 53's gateway firmware as it is.
  - **Round B, control:** the RatGW starts obeying a few commands from the server. This replaces item 53's "no command from the server is obeyed", only where it's turned on.
    - Off by default, turned on for each gateway in the app, on site.
    - **The RatGW keeps its own list** of which outputs may be controlled, set in the app and never from the server. Anything not on it is refused at the gateway, so a hacked server can't add to it.
    - Each output on the list is **Straight away** (lights) or **Ask the owner** (gates, doors, locks, disarming). New ones start as Ask the owner.
    - Ask the owner: the owner says yes on their phone for that one action, and it runs out after a short time. The RatGW checks the phone's own signature, so neither the server nor the AI can fake a yes.
    - Commands are signed, numbered and short-lived: an old or repeated one is refused, and nothing waits in a queue to run after a dropout.
    - Say it worked only when the RX confirms the output switched. Every try, allowed or refused, goes in the site log with who asked.
    - A separate login for each AI, limited to its own site, asking only or control, and easy to cancel. No setup, keys, pairing, switch sequences or firmware through MCP.
    - Names and log text are data, never instructions to the AI. The checks above must hold even if the AI is fooled.
    - The status page on the gateway stays read-only.
  - Starting values for round B (Claude's picks, 22 Dec 2026, not yet confirmed by Nathan; keep each easy to change):
    - The RatGW asks the TX, and the TX sends it on with its own keys and answers, so an RX still only obeys its TX. Off on the TX until control is turned on for that gateway.
    - The owner's phone is enrolled in the app, on site, connected to the gateway by USB or Bluetooth. Its key stays in the phone and needs the fingerprint or screen lock.
    - With no hosting, the request shows in the Ratcomms app while it's open and can reach the server. Notifications come with hosting. No answer means no.
    - A yes covers one action and runs out after 60 seconds. A command runs out after 10 seconds.
    - The last thing asked for wins, a switch or the AI. Rules, interlocks, auto-off, fail behaviour and Ghost Switch still apply, and MCP can't get round them.
    - Never on vehicle jobs.
  - Cameras (a snapshot to look at before acting): idea only. They'd come from the camera system, not the ESP32 boards.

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
