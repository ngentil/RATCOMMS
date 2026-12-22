# Ratcomms firmware

Not an Android app (no `build.gradle`): ESP32 firmware for Ratcomms boards,
built by `.github/workflows/firmware.yml` and released as `ratcomms-fw-b<run>`
(full images `ratcomms-<board>.bin`, flash at 0x0).

One firmware per board family; **what a node does comes from its config**, set over
USB by the Ratcomms app. Change the role any time without reflashing.

## Boards

| Build | Board | Notes |
| --- | --- | --- |
| `esp32s3-n16r8` | ESP32-S3 DevKitC-1 clones, N16R8 module | Use the native USB port. RGB LED usually GPIO 48 (some clones 38) |
| `lilygo-t3s3` | LilyGO T3-S3 V1.2/1.3, SX1262 version | Native USB. 4 MB flash, 2 MB PSRAM. LED GPIO 37. OLED, SD slot and LoRa pins reserved |
| `lilygo-tconnect-pro` | LilyGO T-Connect Pro, SX1262 version (DIN rail, 12–24 V) | Native USB. 16 MB flash, 8 MB PSRAM. Only free I/O is the 10 A relay on GPIO 8. Screen and Ethernet share the radio's SPI bus, so their chip selects are held high and the backlight is off. CAN/RS-485/RS-232 reserved for later bus drivers |
| `m5-atoms3-lite` | M5Stack AtomS3 Lite | Native USB. No PSRAM. RGB LED G35, button G41 usable as an input |
| `m5-atoms3r` | M5Stack AtomS3R | Native USB. 8 MB octal PSRAM. Screen and its pins reserved; status LED not used yet |
| `kincony-a6v3` | KinCony KC868-A6v3 | 6 relays + 6 opto inputs on PCF8574s (I2C 12/11). RS-485/RS-232 pins reserved for later drivers |
| `kincony-a8v3` | KinCony KC868-A8v3 | PCF8575: 8 relays + 8 inputs (I2C 8/18). Ethernet and RS-485 pins reserved |
| `kincony-a16v3` | KinCony KC868-A16v3 | 4× PCF8574: 16 outputs + 16 inputs (I2C 9/10). Ethernet and RS-485 pins reserved |
| `lilygo-teth-elite` | LilyGO T-ETH-ELite (H744) | Gateway only: W5500 network port 14/21/45/47/48, card slot 9 to 12, LED 38. Built, not tested |
| `heltec-wsl-v3` | Heltec Wireless Stick Lite V3 | LoRa not used yet (ESP-NOW only). LED GPIO 35. Serial through the on-board USB-serial chip; if the board turns out to use native USB, set `ARDUINO_USB_CDC_ON_BOOT=1` |

Reserved pins per build are in `platformio.ini` and reported by `info`.

## How a group works

- Each node has up to 8 inputs and 8 outputs, each with a channel number 1-16.
- Input changes are broadcast over ESP-NOW as **events** (3 copies, deduplicated by
  event number). Every node also sends a **heartbeat** every 5 s with all its input states.
- Each node's **wiring map** says: when *node X*'s input *n* is active, do *mode* on my
  output *m*. Modes: `follow`, `pulse` (`ms` long), `toggle`; any entry can `invert`.
- Outputs start **off** (safe) at boot and return to off if their source node is silent
  for 15 s. The status LED then blinks red.

## Security (Lite transport)

- A group can be set up with `"encrypt": false` (testing / non-security jobs): frames are then
  version 2, plain payload, no tag. Encrypted and plain frames never mix.

- Every frame is encrypted and authenticated with **AES-256-GCM** using the group key.
  The header (group, sender, counter) is authenticated too. See `src/packet.h`.
- Each sender's counter only goes up; receivers reject anything not newer
  (replays). Counters are reserved in flash in blocks of 1024 so they survive reboots
  without wearing the flash; receivers save the last counter of each *event*.
- Known Lite limits: any member of a group can speak for any other (shared key);
  heartbeats can be replayed within a short window after a receiver reboots (they
  can't move outputs, only delay the "node lost" fault). The USB config port has no
  password: physical access = control, so mount nodes inside enclosures.

## Vehicle features (map modes)

Map entries can also do: `flash` (press starts/stops flashing, `ms` = half period, `cancel_ms`
auto-cancel, `other` = output to stop, e.g. the other indicator; since 0.22.1, when one press flashes
several outputs, like hazards on both sides, they all go the same way: all start, in step, unless every one
is already flashing, then all stop), `flash_hold` (flashes while the
input is on), `brake` (`count` quick flashes then solid), `level` (each press steps 0..`count`,
slow 2 s duty cycle for heaters), `delay_off` (stays on `ms` after the input goes off). `gesture`
`short` / `long` (600 ms) / `multi` with `presses` (quick presses within 350 ms) makes one button do
several jobs. `req` (up to 3: `src`, `in`, `want`, `any`) are interlocks: the output is only allowed
while every plain condition holds and, if any are marked `any`, at least one of those. Up to 16
inputs, 16 outputs and 40 map entries; the config is stored as an NVS blob (`cfgb`).

## What an output does when things go wrong (0.16)

Per output: `"fail"` `"safe"` (default: link lost = the relay lets go) or `"secure"` (stays as it was), and
`"relay"` `"no"` (default) or `"nc"` (wired to the normally closed contact: the relay pulls in to switch it
off, so a dead board or a lost fail-safe link switches it ON). `"fast": true` stops it within 0.8 s of losing
the sender; its inputs need `"fast": true` too, which repeats them every 200 ms while held (ESP-NOW and cable
only). `"fresh": true` is for starters: fast, and after a cut or a restart it stays off until the button is
let go and pressed again; it can't be fail secure, normally closed or run on. `"tail_ms"` keeps an output
running after its inputs stop; with `"flash_ms"` (half period) it keeps flashing while it runs on. Several inputs of any
kind can share an output.

Since 0.22: `"opp": <ch>` names the output that works the other way (up and down, in and out): if both are wanted
at once, neither runs. Starters (`fresh`) can add `"crank_ms"` (stops after that long cranking and needs a fresh
press) and `"run": {"src","in","want"}`, an engine running signal: while the input equals `want` the starter won't
run, and if the engine fires while cranking it drops out and needs a fresh press. If the signal's board isn't heard,
holding start for 5 s cranks anyway; `status` shows a held-back starter as `"wait": true`. On a cable link a held
starter button repeats every 50 ms and the RX cuts within 0.2 s of losing it. Any map entry can take `"off_ms"`:
the output goes off by itself after that long (a held or latched input then has to be let go and used again; a
toggle turns back on with the next press). Inputs can take `"deb"` (debounce, 5 to 2000 ms, default 30) and
`"pull": "down"` (a sensor that sends 3.3 V, on when high; not on expander pins).

Alarm: `"arm": {"src","in","exit_ms","entry_ms"}` names the arm switch (on = armed) and map entries with
`"armed": true` (always `pulse`) only fire while armed, after the entry delay. Each RX keeps its own arm
state, and stays armed if the link drops. `status` shows it as `arm`: `off`, `exit`, `on` or `entry`.

`{"cmd":"peek","pin":4,"pull":"up"}` watches a free pin while it's being wired up (`high`, `changes`). `pull` and
`deb` can be one value or a list with one per pin.
`{"cmd":"edges","from":N,"quiet":true}` lists recent input changes with times, used to record switch
combos; `quiet` keeps this board's outputs off and its combos ignored for 2.5 s.

## Cable link (UART / RS232)

Config `"wired": {"tx": 17, "rx": 18, "baud": 115200}` adds a wired link on any two free GPIOs
(Serial1), used alongside the radio, or alone with `"link": "none"`. Frames are `A5 5A <len> <frame>`,
sealed like radio frames, one copy each. Pin to pin (3.3 V, TX to RX, GND to GND) is good for 1-2 m;
a MAX3232 module at each end makes it real RS232 (about 15 m, more at low speeds). Avoid GPIO43/44 on
two-port dev boards: the USB-serial chip is also on them.

## Setting up without a cable (Bluetooth claim)

A board with no group stays on Bluetooth until it's set up. Bluetooth names are `RAT-<tag>-<last 6 hex of the node id>-<role>` (tag per board in platformio.ini; role from the config's `role`: TX / RX / TRX / RW, else worked out from its inputs/outputs), e.g. `RAT-S3-3FB7E4-TX`; a board that isn't set up yet ends in `-SETUP`; manufacturer data (company 0xFFFF) carries a flag (0 = new, 1 = set up) and the full 4-byte node id. The app
connects, sends `{"cmd":"hello","pub":"<P-256 public key>"}`, gets the board's key back, and from
then on every message is `{"s":"<hex>"}`: AES-256-GCM sealed with a key both ends work out by ECDH
(see `src/claim.h`). The board only obeys sealed commands after its **BOOT button** is pressed
(within 2 minutes of the hello); until then it answers `{"ok":false,"error":"press"}`. Boards with a
colour LED flash a check colour that the app also shows. One phone at a time; the session ends
when the phone disconnects. Once the board has a group it reopens with the flag set to 1.

Limits: on boards without a colour LED, someone actively relaying Bluetooth between your phone and
the board at the moment you press BOOT could read the group key. Set boards up where that's unlikely,
or use the USB cable.

## Status LED

| Light | Meaning |
|---|---|
| Green, double flash every 2 s | Running, all good |
| Blue, double flash | Running, and Bluetooth is on: open, or a phone connected by Bluetooth. A phone on the cable leaves it green (0.26.0) |
| White, quick flash | Sent or received a message |
| Blue, 1 s on, 1 s off | Waiting to be set up |
| Red, blue, green in turn | Pairing open (3 minutes) |
| Its own colour, quick double strobe (40 ms on, 60 off, 40 on, 260 off) | "Blink" from the app, to find this board. White if the app sent no colour |
| Check colour, flashing then solid | Bluetooth setup: flashing = press BOOT, solid = pressed |
| Red, fast flashing | A partner board has gone quiet |
| Red, solid | Something on the board failed to start (e.g. the LoRa radio) |
| Amber, double flash | Running with encryption off |
| Amber, three quick flashes every 2 s | A partner hasn't come back: never heard since power-up, or quiet, for the group's time (15 minutes unless changed). An RX that lost its TX shows fast red instead (0.29.0) |
| Off | No power, or the firmware isn't running. Also on purpose while the app sets up an RX or tests outputs (`light` below) |

Single-colour LEDs show the same rhythms: slow blink = not set up, double flash = running, triple flash = a partner hasn't come back, fast blink = problem.
Boards with a known LED (`RC_LED_PIN` in platformio.ini) use it before setup too.

## USB protocol (115200 baud)

One JSON object per line in. Replies are one line starting with `@`; log lines start with `#`.

| Command | Does |
| --- | --- |
| `{"cmd":"info"}` | Chip, flash, PSRAM, MAC, node id, board build, reserved pins, config (without key) |
| `{"cmd":"probe"}` | Reads every free pin with weak pull-down then pull-up: `open` (nothing driving it), `low`, `high`; plus `lora` (`sx1262` if found). Never touches outputs, the LED, reserved or strapping pins |
| `{"cmd":"ble_power","level":"low","node":"a1b2c3d4"}` | Bluetooth power (0.47.0): `default`, `low`, `normal` or `high`. No `level`: just asks. No `node`: this board, answers `level` and `dbm`. With one: asked by radio, `level` is what it last answered |
| `{"cmd":"status"}` | Input/output states, which mapped nodes are online. Each output (0.46.0): `n` = times switched on since power-up, `ago` = ms since the last one, `by` = `input` (with `node` and `in`), `app`, `time` or `ai` |
| `{"cmd":"config","config":{...}}` | Validate, save and apply a config |
| `{"cmd":"out","ch":1,"on":true,"ms":500}` | Test an output |
| `{"cmd":"reset"}` / `{"cmd":"reboot"}` | Wipe and restart: settings, access cards, paired rider phones, stats and the long test log go; the message counter stays / restart |
| `{"cmd":"whoami"}` | The same short summary as the power-up line below |

For about 10 seconds after power-up, or until the app sends anything, the board prints one line every half second:
`#ratcomms {"brand":"Ratcomms","role":"TX","name":"Car TX","node":"…","fw":"0.23.0","board":"…","job":"car","set_up":true,"group":"…","ins":6,"outs":0,"paired":["…"],"heard":["…"]}`.
It never holds a key, PIN or sequence. On the ESP32-S3 dev board (N16R8) it goes out on both USB ports, and the second
(USB-serial) port takes commands too while pins 43 and 44 aren't used for anything else.

Config:

```json
{
  "name": "Gate",
  "job": "gate",
  "group": "a1b2c3d4",
  "key": "<64 hex characters>",
  "channel": 1,
  "encrypt": true,
  "link": "espnow",
  "led": {"pin": 48, "type": "rgb", "active_low": false},
  "inputs":  [{"ch": 1, "pin": 4, "pull": "up", "active_low": true, "name": "Button"}],
  "outputs": [{"ch": 1, "pin": 5, "active_low": false, "name": "Relay 1"}],
  "map": [{"src": "<node id of the other board>", "in": 1, "out": 1, "mode": "pulse", "ms": 1000}]
}
```

Sending a config without `group`/`key` keeps the existing group.

## Tests

`test/` holds PC tests for the frame crypto and the wiring map (run in CI before the build).

## Expander pins

Boards with I2C expanders (KinCony) list them in `RC_EXPANDERS` (`"addr:bits,..."`). In the
config, expander pin = `100 + 16 * expander index + bit` (A16v3: relays 100-107 and 116-123,
inputs 132-139 and 148-155). PCF inputs are always weakly pulled up; outputs start high (off on
boards that switch on LOW).

## More commands (0.5)

| Command | What it does |
|---|---|
| `{"cmd":"survey","on":true,"clear":true}` | Site survey: listen to every ESP-NOW frame on the channel and note who sent it and how strongly |
| `{"cmd":"peers"}` | Everything heard: mac, Ratcomms node + group (from the cleartext header), rssi, avg, count, age |
| `{"cmd":"wiegand","since":N}` | Reader activity since sequence N: keys, cards (raw, data, parity, facility/card), match, granted |
| `{"cmd":"wgtest","d0":5,"d1":6}` / `{"cmd":"wgtest","off":true}` | Listen to a reader on two pins without saving (the tester never opens anything) |
| `{"cmd":"pulse","pin":5,"level":1,"ms":300}` | Relay finder: drive a free pin briefly, then let it go |
| `{"cmd":"pulse","hold":true,"pin":5,"level":1,"ms":1000}` / `{"cmd":"pulse_stop"}` | Hold to test (starters): the pin stays on until `pulse_stop`, or `ms` at most (2 s cap) |

Config extras: `"wiegand":{"d0":5,"d1":6,"ch":9,"ms":1000}` makes an allowed card or PIN turn input
channel 9 on for 1 s (it acts like a button press for the wiring map). `"cards":["04A1B2C3D4E5F6",…]`
(NFC UIDs from the phone; up to 200, stored separately) and `"codes":["1234",…]` (PINs ending with `#`).
Cards and codes are kept if a config leaves them out. A 26/34-bit reader's number is matched against the
first or last 3/4 UID bytes in either byte order.

## Bluetooth service mode

For 10 minutes after power-up a board that is in a group advertises as `RAT-<tag>-xxxxxx-<role>` (NimBLE, service
`6f1c0001-…`, write `…0002`, notify `…0003`, newline-terminated text). Send `{"cmd":"challenge"}`, then
`{"auth":"<hex HMAC-SHA256(group key, challenge bytes + c)>","c":"<command JSON>"}`. Each challenge works
once, for 60 s. From 0.27.0 the reply carries the next challenge (`next`). Commands that would change the group are refused: that needs the USB cable.

## Testing inputs and outputs while wiring

- `{"cmd":"peek","pin":4,"pull":"up","nc":false}` watches one pin for 3 s (ask again to keep watching):
  `high`, `changes`. `{"cmd":"peek","pins":[4,5,6],"nc":[false,false,true]}` watches several: `pins` [{pin, on,
  changes}]. `{"cmd":"peek","pin":-1}` stops. While watching, the status light is green only while a watched
  input is on (or was just tapped), otherwise off.
- `pulse` and `out` (output tests) show solid green while the output is driven.

## Acks and the power-up handshake

- **Acks.** An input change goes out once. Every board whose wiring map acts on it switches its output first,
  then answers `MSG_ACK` (to, event seq, channel, value, its outputs mask). No answer in 30 ms: the sender sends it again, 4 times 30 ms apart,
  then every 90 ms, 9 resends in all (LoRa only: every 1.5 s, 3 resends). `status` → `acks` {sent, answered, unanswered, resends}.
  Code: `src/acks.h`, tested by `test/test_acks.cpp`.
- **Handshake.** Each power-up picks a random nonce. Until a partner has answered `MSG_HELLO` with a fresh
  `MSG_HELLO_REPLY` echoing it, its heartbeats are ignored (they could be old ones played back); events were
  already safe through counters kept in flash. `status` → each peer's `live`. Skipped with encryption off.
- **Bluetooth retries.** A wrong signature makes the board wait 1 s, 2 s, 4 s… up to a minute before it listens
  again. Already-working boards carry on; there's no lockout to abuse.

## Pairing lock and Ghost Start

- `"pair_lock": true`: the setup app's Bluetooth no longer opens for 10 minutes after power-up; only the `pair`
  sequence opens it (3 minutes, status light cycles red-blue-green). Off by default. USB always works.
  From 0.34.1 Keep open from the app (`ble_keep`, `MSG_BLE_OPEN`) also opens it, past the lock, until its time runs out.
- From 0.35.0 `ble_keep` takes `"min"` 1 to 1440 (24 hours). `MSG_BLE_OPEN` carries the seconds as before (at most 3600, what older firmware
  stops at anyway) and, over an hour, the minutes after them. Check-ins carry the time left as seconds up to 60000, then 60000 + minutes - 1000
  (`bleEncode`/`bleDecode` in `packet.h`); `partners` gives plain seconds for every board.
- `"ghost": {"outs": [3, 4], "ms": 60000}`: those output channels stay off, whatever their inputs say, until the
  `ghost` sequence is done; then they work for `ms` (1 s to 1 h). Wrong sequence: nothing happens. Nothing is
  locked until a `ghost` sequence exists. `status` → `ghost` ("locked"/"open") and `ghost_left`.
  `"ins": [1, 2]` does the same for this board's inputs (Ghost Start on a TX): an input switched on while locked
  isn't sent (heartbeats show it off) until it's let go; after the sequence a fresh press goes through.
- Sequences are order only by default: a hold step counts as one press of any length. `"timed": true` on a sequence
  checks hold times, each within 0.5 s or 25% (whichever is more), ended on release (`keep` steps once held long
  enough). Every step's input is debounced: 80 ms steady to count, and a timed hold may drop out for under 150 ms.
- `{"cmd":"set","pair_lock":true,"ghost":{...},"combos":{...}}` changes only these.

### Link test, blink and stats (0.19.0)

- `{"cmd":"linktest","in":3,"on":true,"dry":true,"expect":["a1b2c3d4"]}` (on the TX, or an RX from 0.25.0): sends input 3 like the real
  switch, flagged as a test. Every receiver that listens to this TX answers (even if it doesn't use input 3) and
  blinks white; with `dry` nothing switches. Resent (like real events) until every `expect`ed receiver answered.
  Replies `{"seq":N}`. `{"cmd":"linkstat"}` lists the last 24 test sends with each answer: `ms`, `rssi` (what
  the receiver heard), `back` (what we heard its answer at), `via` (`espnow` / `lora` / `cable`).
- Events now carry an age on resends, so receivers start flashing from the original press: every receiver of one
  press flashes in step. Plain events stay 7 bytes, so older firmware still reads them.
- `{"cmd":"blink"}` flashes this board for 3 s (0.26.0: `"rgb":"RRGGBB"` strobes in that colour, here or on the far board, which gets it
  on the end of `MSG_BLINK`; older boards ignore it and flash white); `{"cmd":"blink","node":"a1b2c3d4","ms":4000}` asks another
  board in the group to, over the air.
- `{"cmd":"stats"}` (`"reset":true` restarts this power-up's counters): uptime, chip temperature, free memory,
  power-up count, the last 20 restarts with why and how long each run lasted, lifetime counters, signal from each
  partner (now and weakest). Restart history is written once per power-up and lifetime counters every 10 minutes,
  so the flash doesn't wear out.

### Check-ins, dropouts, long test, brake priority (0.20.0)

- Heartbeats carry 5 more bytes: Bluetooth seconds left (0 = closed, 65535 = no limit), flags (1 pairing lock on, 2 linked
  this power-up, 4 checking in fast) and the ms from power-up to linked. Older firmware reads the first 7 bytes as before.
- A board says `MSG_HELLO` as soon as it starts, then every second until a partner answers, and checks in once it's linked.
- `{"cmd":"partners","watch":true}`: this board and its partners (`age` ms since heard, `gone`, `ble`, `lock`, `rssi`), `drop_n`
  (dropouts this power-up) and the `last` one. `watch` asks every board to check in 4 times a second for 8 s (`MSG_WATCH`).
- A dropout is silence for 1.5 s while checking in fast, 15.5 s normally, 200 s on LoRa only, or a partner restarting (its uptime went
  backwards). `{"cmd":"drops"}`: the last 20 (`out` ms away, `reboot`, `link` ms from power-up to linked, `self` = this board was
  away, told by a partner with `MSG_DROP`). Saved to flash at most once a minute.
- `{"cmd":"ble_keep","min":60}` keeps Bluetooth open (or opens it again) here and, in encrypted groups, on every partner
  (`MSG_BLE_OPEN`). Boards with the pairing lock on ignored it until 0.34.1; from 0.34.1 Keep open from the app opens it past the lock (Nathan,
  20 Dec 2026): the ask is sealed with the group or pair key and only obeyed from a board proved live, and the lock still keeps the power-up window shut.
- `{"cmd":"blink","node":"..","ms":30000}` is now answered: `{"cmd":"blinkstat"}` → `got`, `waiting`. `"ms":1` stops it.
- `{"cmd":"lt","do":"start","s":3600,"nodes":["a1b2c3d4"],"epoch":1766000000}` starts a long link test (60-86400 s, up to 8 receivers);
  `{"cmd":"lt"}` how it's going, `"do":"stop"`, `"collected"`, and `"rows"` / `"gaps"` with `from` and `n` for the log (12-byte
  records as hex, see `src/longtest.h`). The log is in LittleFS (`/lt.*`), written every 10 minutes and after a dropout. The test
  carries on after a restart. Its messages are dry and quiet (`EV_QUIET`: no light).
- `"prio": true` on an input (the app sets it on vehicle brake switches): read first, counts as pressed after 8 ms, two more copies 5 ms
  apart, then 20 a second while held and for 1 s after it's let go. Not on LoRa only.
- Receivers no longer write flash for dry tests.

### Range, Bluetooth off, board health, light (0.21.0)

- `{"cmd":"range","nodes":["a1b2c3d4"]}` measures the distance to each board; `{"cmd":"rangestat"}` → `busy` and `range`: `state`
  (`waiting`, `ok`, `silent` = never answered, `failed` = couldn't be timed), `cm` (the middle of up to 3 readings), `n`, `spread`. `"hold":true`:
  more will follow (walk test), so one reading is enough. Uses Wi-Fi fine timing (FTM): the far board is asked (`MSG_RANGE`), turns on a
  hidden access point with a random password for a few seconds and answers timing frames, then goes back to normal. The order of steps is
  `src/ranging.h`. ESP-NOW groups only. If timing keeps failing, the signal readings are paused for the last tries.
- `{"cmd":"ble_off","node":"a1b2c3d4"}` (or `"all":true`) turns Bluetooth off until the next power-up (`MSG_BLE_OPEN` with 0 seconds). The board
  answers with a check-in saying 0 seconds left. Refused over Bluetooth for the board itself; over Bluetooth, `all` means all the others.
  `ble_keep` now takes a `node` too, and opens it again. A long test no longer holds it open once it's been turned off.
- While a long test asks everyone to check in fast, boards send `MSG_HEALTH` every 20 s and when something changes: chip temperature, memory,
  last restart, power-ups, phone connected, faults, outputs, firmware. The long test logs it: `"do":"health"` and `"do":"events"` (12-byte records,
  `src/longtest.h`), and measures the distance every 10 minutes while no input is on.
- `partners` → `me` has `light` (`ok`, `ble`, `plain`, `partner`, `radio`, `unset`, `pair`, `find`, `claim`), `light_next` (what it goes to once the phone's gone
  and Bluetooth has closed), `no_light` and `one_colour`.

The web setup page was removed in 0.17.0 (Bluetooth and USB only).

### Every RX gets every press, link tests from an RX, range guess (0.25.0)

- Resends keep going until every RX that acts on the input has answered, not just the first. The TX learns which boards act on each input
  from their answers (`src/acks.h`); a board that misses 3 whole events in a row is dropped from that input until it answers again.
- `linktest` also works on an RX: it sends test messages to its TXs and they answer. From an RX `dry` is always on, so nothing switches
  anywhere. A board refuses a `linktest` for 3 s after answering one from the same board ("the other board is running a link test"),
  so only one test runs at a time between two boards.
- `range` on a long-range-only group answers `{"ok":true,"started":false,"guess":[{"node","lo","hi","rssi","via"}]}` (or `"unheard":true`):
  a wide spread in cm guessed from the last signal strength, instead of an error. `rangestat` adds the same `lo`/`hi` to a board it
  couldn't time.

### Light colours and a quiet light (0.26.0)

- `{"cmd":"light","quiet":15}`: status light off for 15 s (60 at most), so an output under test is what you look at. The app repeats it
  every 5 s during RX setup and on the Outputs page, so the light comes back by itself once the app stops asking (page left, cable pulled, app
  closed). `"quiet":0` brings it back at once. Blink, the pairing cycle and the Bluetooth check colour still show. `partners` reports the
  light as `off` meanwhile.
- Blue only while Bluetooth is really on (open, or a phone connected by Bluetooth). Commands over the cable no longer turn it blue.

### Faster Bluetooth (0.27.0)

- A signed Bluetooth command's reply carries `"next"`: a fresh one-time challenge (hex, 16 bytes) for the next command, so the app needs one
  round trip per command instead of two. It works once, for 60 s, like any challenge; asking for one with `{"cmd":"challenge"}` replaces it.
  Older apps ignore it. Code: `src/blechal.h`, tested by `test/test_blechal.cpp`.
- A signature against a challenge that's already used, timed out or never asked for gets `"stale":true` and isn't counted as a wrong try
  (it can't be right). A wrong signature on a live challenge still makes the board wait 1 s, 2 s, 4 s... up to a minute.
- A set-up board advertises at full speed for 30 s after Bluetooth opens and for 90 s after "keep open" (0.49.0), then about four times a second (0.49.1; once a second before), and once a second during a long test. "Keep open" carries on through a restart (`blekeep`, saved every 5 minutes, not with the pairing lock on). Since 0.32.0 it stays at full speed
  while it can't hear any partner, so a board left on its own is quick to find.
  A board waiting to be set up keeps full speed. Bench, before this: Bluetooth on, 8 of 98 test messages needed a resend, 12 ms average; off, 1 of 100, 9 ms.


### Missing partner alert (0.29.0)

- A board watches every other board it works with: its key partners (listed and learned) and every board its setup reads (map, conditions,
  arm switch, running signal, sequences). One that never answered since this board powered up, or went quiet, for longer than the limit
  shows the amber triple flash and is listed in `partners` as `"missing":[{"node","ms","never"}]`. It clears itself once that board answers.
  It never switches an output. Code: `src/missing.h`, tested by `test/test_missing.cpp`.
- The limit is the config's `"missing_min"` (0 = off, 1-120 minutes). Left out: 15 minutes, or off on a vehicle (job bike, car, truck,
  trailer or vown, or role `RW`). On a long range (LoRa) link it's at least 5 minutes, as check-ins come about once a minute. A config without it keeps the board's current setting. `info` and `partners` (`me.missing_min`) say the
  time in use.
- `{"cmd":"missing"}` → `min`, `set`, `vehicle`, `watching`, `left`, `missing`. `"min":30` sets the time, `"forget":"a1b2c3d4"` stops watching a
  board taken out of the group until it's heard again (kept in flash as `mleft`), `"away":600` tells the partners this board will be quiet on
  purpose for that many seconds (the app sends it before a firmware update).
- `MSG_AWAY` (13): seconds, or 65535 = left the group. A wipe (`reset`) sends it three times first, so the partners stop watching the board.
  Older firmware ignores it.
- The light waits during a link test (a minute after it starts), the long test and RX setup (`light` quiet, then a minute). `me.missing_quiet`
  says so.

### Start-up check (0.30.0)

- Once per power-up, before pin 0 becomes the BOOT button, the board pulls pin 0 low for 200 µs, lets go with only the chip's weak
  pull-up and times how long it takes to read high (`src/bootpin.h`, tested by `test/test_bootpin.cpp`). A slow rise is the likely cause
  of boards found in install mode after a power cut.
- It never drives the pin high (BOOT shorts it to ground). If the pin is already low (BOOT held) it isn't touched. It's skipped when the
  setup uses pin 0, and on boards whose BOOT button isn't pin 0 (`RC_CLAIM_BUTTON`).
- `info` → `"boot0":{"state","us","boot"}`: `state` is `ok` (with `us`), `slow` (still low after 50 ms, `us` = 50000), `held`, `used` or
  `other`; `boot` = which power-up. No limit is set yet: the app shows the number and logs one reading per power-up.

### ESP-NOW long range mode (0.31.0)

- Every board now listens for normal (802.11b/g/n) and Espressif long range (LR) frames at once:
  `esp_wifi_set_protocol(WIFI_IF_STA, 11B | 11G | 11N | LR)`, whatever the setting. So boards can be switched one at a time and never lose each other.
- Config `"lr": true` (or `{"cmd":"lr","on":true}`) changes only how this board sends: `esp_wifi_config_espnow_rate(WIFI_IF_STA, WIFI_PHY_RATE_LORA_250K)`
  (the ESP-IDF 4.4 call in the Arduino core 2.0.x that platformio.ini uses; off = `WIFI_PHY_RATE_1M_L`). The protocol alone leaves it at 1 Mbit.
  A config without `lr` keeps the board's setting.
- Never on a vehicle, or a board with a hold-to-run output or input or a brake input: those stay at normal speed, so the starter cut-off and
  brake priority keep their times. `info`, `partners` (`me.lr`) and `{"cmd":"lr"}` say `set`, `on`, `blocked` (why not), `listen`.
- In long range mode a resend waits 90 ms instead of 30 (then three times that after the fourth), with the same nine tries (`RESEND_LR`,
  `src/acks.h`). A cable stays quick. Heartbeats carry `HB_LR` (16), so `partners` shows `"lr":true` for each board sending that way.
- `linkstat` and the long test's status say `"lr"` (the long test: the mode it started in), when the board uses ESP-NOW.
- Distance measuring is unchanged: its access point stays normal Wi-Fi, and going back from it sets both modes again.

### Bluetooth really on, and finding a board on its own (0.32.0 to 0.32.2)

- Closing (10 minutes up, `ble_off`, a long test ending) shuts the Bluetooth radio down completely (`NimBLEDevice::deinit(true)`): it costs power and
  radio time that ESP-NOW needs. Opening (`ble_keep`, `MSG_BLE_OPEN`, the pairing sequence) loads it again. That reload, with Wi-Fi and ESP-NOW running,
  is the likely reason a board opened again from the app could stay hidden (not proven on a bench), so it's watched (below). 0.32.0 kept the library
  loaded and only stopped advertising; 0.32.1 goes back to the full shutdown. A rename (role set, or a new board set up) loads Bluetooth again
  under the new name. The server never advertises on its own after a phone leaves: only while Bluetooth is open.
- "On air" = open, and advertising or a phone connected. Check-ins carry `HB_AIR_KNOWN` (32, "this firmware says") and `HB_AIR` (64, "on air").
  A check-in goes out as soon as on air changes (at most every 500 ms), so after `ble_keep` the other boards hear "on air" once it really is,
  not when the timer was set. Older firmware never sets these bits and ignores them, so old and new boards still understand each other.
- `partners` says `air_known` and `air` for `me` and for each board whose firmware sends them. `info` has `ble_air`.
- Put itself right (`src/bleair.h`, tested by `test/test_bleair.cpp`): open, no phone, and not advertising for 3 s: it starts advertising
  again; if that doesn't bring it back within another 3 s, it shuts Bluetooth down and loads it again, then twice more a minute apart, then it stops
  trying until Bluetooth is next opened (`stats` → `ble_stuck`). Each try is written in the log and counted (`stats` → `ble_fix`, this power-up).
- 0.32.0 and 0.32.1 never advertised: they put the name in a scan response of their own, so NimBLE also put it in the advertising data, which
  was then too long. 0.32.1 then restarted the library every 3 s for ever, and those quick restarts reset the board (bench, 20 Dec 2026). 0.32.2
  goes back to the name from init (a new name loads Bluetooth again) and backs off as above.
- The status light is blue only while Bluetooth is really on air. An RX that has lost its TX still flashes red, even with Bluetooth on.
- A board that can't hear any partner keeps advertising at full speed (see Faster Bluetooth).

### The whole group's radio at once, and finding the group again (0.34.0)

- `{"cmd":"radio","channel":6}` and/or `"lr":true|false`, over USB or Bluetooth: every partner heard right now is asked with `MSG_RADIO` (15:
  to 0, seq, channel, long range 0/1/2 = leave it, ms to wait), every 300 ms over ESP-NOW and the cable and every 2.5 s over LoRa, until all
  of them answer (`MSG_ACK`, channel 0) or 1.5 s before the moment. Every board switches 8 s after the first ask, this one too, and keeps it
  (config `channel`, `lr`). If partners were asked and none answered, nothing changes here. Refused while a change or a distance measurement
  is under way, and for a channel change while a partner's check-ins lack `HB_RADIO` (128): older firmware can't follow (`"old":[...]`).
  `{"cmd":"radiostat"}` says `state` (asking, switched, cancelled, none), `in_ms`, `boards` [{node, ok}], `channel`, `lr` and `finding`.
- `MSG_RADIO` is only obeyed encrypted, from a board proved live this power-up; each ask (sender + seq) only once.
- Finding the group (`src/radio.h` `ChannelSearch`, tested by `test/test_radio.cpp`): a board that has heard its group over ESP-NOW before
  (group id kept in flash, `qgrp`) and hears nobody of it for 45 s looks on its own channel and then 1 to 13, 300 ms each, saying hello
  (`MSG_HELLO`). Any frame of its group heard on a channel ends the look; a different channel is saved as its own. Nothing heard: back home, and
  the next look waits 2, 5, 10, then 15 minutes. Not during a link test, a distance measurement, a site survey, a long test or a change on its way.
  Frames carry the channel the radio was on when they arrived, so a late frame from the channel before doesn't count.
- `partners` says `me.channel`, `me.radio` and `me.finding` (looking right now), and `radio` for each board whose check-ins carry `HB_RADIO`.
### Rules, readings, the clock, link drivers and board profiles (0.36.0)

- **Rules.** Map entries take new keys, all optional; an entry using none of them works exactly as before (`router.h`, `test/test_rules.cpp`):
  `"for_ms"` (the input must stay on this long before the rule acts; not with a press gesture), `"from"`/`"to"` (minutes of the day, may wrap past
  midnight; a board with no clock yet doesn't run the rule), and `"req":[{"out":3,"want":true}]` (while output 3 of this board is on, as at the
  last tick). Older firmware would skip these keys and run the rule without them, so the app refuses a rule that needs them on older firmware.
- **Readings.** Config `"analog":[{"ch":17,"pin":4,"name":"Tank","kind":"ma","unit":"%","mv0":600,"v0":0,"mv1":3000,"v1":10000,"step":100}]`:
  an ADC1 pin (GPIO 1-10), two calibration points (millivolts at the pin to hundredths of the unit), sent as `MSG_VALUE` (16: count, then channel
  u8 + value i32 per reading) when one moves past its `step` (at most once a second over ESP-NOW and the cable) and with each check-in. Readings
  use channels 17-48, never the 16-bit input masks. A map entry on a reading: `"in":17,"below":true,"lo":2000,"hi":9000` = on at or below 20.00,
  off at or above 90.00, unchanged in between (`"below":false` the other way). A config without `"analog"` keeps the readings it had, unless
  setup gave their pin to something else. `status` → `readings` [{node, ch, v}].
- **Switch sequence as an input.** Config `"seq_in":{...a combo..., "ch":12, "ms":1000}`: done right, virtual input 12 is on for 1 s and goes out
  like a real input. Kept when a config leaves it out; `"seq_in":{"ch":0}` removes it.
- **The clock.** `{"cmd":"time","local":<seconds since 1 Jan 2020, local time>}` (the app sends it each time it connects) sets it and passes it
  to the group (`MSG_TIME` 17: to, local seconds, age). A board whose check-ins carry `HB2_KNOWN` without `HB2_TIME` (a second flags byte after
  the first, `packet.h`) is sent the time, at most every 30 s (`timekeep.h`, `test/test_timekeep.cpp`). Only taken from a board proved live this
  power-up; never moves a clock the phone set. `info`/`status` → `time` {known, from, local, minute}, `rules_wait_clock`.
- **`{"cmd":"rules","map":[...],"analog":[...],"seq_in":{...}}`** changes only those (the Rules page). Older firmware answers unknown command.
- **Link drivers** (`links.h`): normal wireless, LoRa and the cable each state their speed, largest frame, delay, power, check-in gap, timeout,
  hold-to-run cut-off and copy gaps; `sendMessage` goes through the table. The numbers are exactly the old ones (`static_assert`s in `main.cpp`).
  `info` → `links` [{name, up, kbps, max_frame, delay_ms, power, beat_ms, timeout_ms, cut_ms, value_gap_ms}].
- **Board profiles.** `{"cmd":"board","profile":{...}}` (USB only) saves which pins the board uses: `led` {pin, type, low}, `lora` {nss, sck,
  mosi, miso, rst, busy, dio1, tcxo} (`{}` = none), `i2c` {sda, scl}, `expanders`, `forbidden`, `ble_tag`, `claim_button`, `idle_high`, `pin_low`.
  Used from the next power-up, on top of the build's own settings; `"clear":true` goes back to them; `{"cmd":"board"}` shows what's in use.
  `firmware/profiles.py` makes the app's list from `platformio.ini`. Every build now includes RadioLib. `info` → `profile` (its name, "" = none)
  and `terminals` {gpio, analog, expander}: what each terminal can do.

### Radios off for a time, LoRa for the group, updates over Bluetooth and the Bluetooth link (0.37.0)

- `{"cmd":"radio_off","radio":"wifi"|"ble","secs":3600,"node":"a1b2c3d4"}`: normal wireless or Bluetooth off for 60 s to 24 h, back on with
  `secs` 0. Another board is told sealed (`MSG_RADIO_OFF`). The time left is saved every minute (`rofw`/`rofb`), so a power cut doesn't
  count. Partners show `wifi_off` / `ble_timed`; `radio_off` in `partners` and `info` says the board can do it.
- `{"cmd":"lora","freq":917.0,"sf":9,"power":14}`: new LoRa settings for every LoRa board at once, through the same ask-and-switch as the
  channel (`MSG_RADIO` with a LoRa tail). Refused, naming them (`old`), while a board on older firmware is in the group.
- `ota_begin` (size, sha256) → `ota_data` (off, b64, 2048 bytes a piece; `got` says where to carry on) → `ota_end` (checks the SHA-256 and
  the image, switches and restarts), `ota_abort`, `ota_state`. The new firmware keeps itself after 30 s running; until then the bootloader
  rolls back. `info.ota` is false on boards with one app slot.
- The Bluetooth link (`btlink.h`, `LINK_BT`): extended advertising on Coded PHY, one advert per frame, our sealed frames unchanged. Config
  `"bt": true`, or `{"cmd":"set","bt":true}`; it starts at the next power-up. Phone Bluetooth stays off on those boards, except a 5 minute
  safety window after power-up until the two boards have linked once, and a 10 minute pause from the `btint` sequence (`MSG_BTPAUSE`) or
  until `{"cmd":"bt_resume"}`.
- `{"cmd":"adc","pin":4}`: what one of the board's analog inputs measures now, in mV, for scaling a reading.
- Schedules: `{"cmd":"rules","sched":[{"out":2,"on":1080,"off":1320,"days":31}]}` (minutes of the day, days bit 0 = Monday). They need the clock.

### Updating an RX through its TX (0.38.0)

- On the TX: `{"cmd":"rx_ota_begin","node":"a1b2c3d4","size":1234567,"sha256":"<64 hex>"}` (answers `piece`, 2048, and
  `room`, how far ahead of the RX the phone may get, 6144). Wait for `{"cmd":"rx_ota_state"}` to say `sending`, start from its `got`, then
  `{"cmd":"rx_ota_data","off":0,"b64":"..."}` for each piece while it fits (`busy` when it doesn't; answers `got` and `have`),
  `{"cmd":"rx_ota_end"}`, and `rx_ota_abort`. After a failure with `again`, the same `rx_ota_begin` carries on from what the RX has. `rx_ota_state`: `state` starting, sending, checking, done or failed, with
  `error`.
- Over the air: `MSG_OTA` (begin with size and SHA-256, data in pieces of 160 bytes, end, abort) and `MSG_OTA_ACK` (status and the next
  byte the RX wants), normal wireless only, sealed like every frame. Since 0.48.0 pieces go to the RX's
  radio alone, so the chip repeats lost ones itself; up to four are on their way at once and a lost one goes again after 70 ms (`relaysend.h`).
  An RX on 0.38.0 or newer gains from it with only its TX updated. It keeps what it has for 10 minutes (one minute before 0.48.0). The RX only takes it
  from a board in its wiring map, proved live this power-up, and does what `ota_*` does: spare slot (erased as it's written), checks, rollback.
- `info.rx_ota`: the firmware can do both sides.

### A phone reaching a far board through a near one (0.49.0)

- On the near board: `{"cmd":"via","node":"a1b2c3d4","line":"<what the phone would write to that board over its own Bluetooth>"}`, then
  `{"cmd":"via_state"}`: `state` asking, waiting, done (with `text`, the far board's answer line) or failed (with `error`). `info.via` says it can.
- Over the air: `MSG_PIPE` (`pipe.h`), pieces of 160 bytes, paced and resent like firmware (`relaysend.h`), up to 16,000 bytes each way, sealed like
  every frame, normal wireless only, one command at a time.
- The far board treats the line exactly as one from its own Bluetooth: `challenge`, then `auth` + `c`, with its own one-time challenge and its own
  wait after wrong signatures. So the near board only carries: it can't make up, change or repeat a command. The same things stay USB only.
- Refused: vehicles, gateways, a board whose pairing lock is on (unless its Bluetooth is open), and `ota_*`, `rx_ota_*` and `via` themselves.

## Switch combos

`"combos"` in the config holds up to three named combos, built from the vehicle's own inputs (this board's, or a
partner board's that the wiring map already listens to):

| Name | What it does |
|---|---|
| `ghost` | Unlocks the Ghost Start outputs (see above) |
| `pair` | Opens pairing for 3 minutes: Bluetooth for the setup app, and rider phones on vehicles (`pair_left` in `status`) |
| `reset` | Clears paired phones only. Wiring and settings are untouched |

```json
"combos": {"pair": {"while": [{"in": 1, "want": true}],
                    "steps": [{"in": 2, "presses": 3}, {"in": 3, "hold_ms": 10000}]}}
```

`while` = conditions that must hold the whole time (e.g. ignition on), `steps` = done in order: `presses` (1-20)
or `hold_ms` (300-60000), and `"keep": true` = once done, that input must stay on until the end (with steps on
another board, that's two people). `src` (node id) is optional and defaults to this board. Up to 16 conditions and
16 steps each. Each step must start from its input released; up to `press_gap_ms` (default 1.5 s) between presses
and `step_gap_ms` (default 4 s) between steps, and `total_ms` (0 = none) for the whole thing, or it starts again.
No combo is set by default, and there's no built-in one. A config without `combos` keeps the board's current ones. Code: `src/combo.h`, tested by `test/test_combo.cpp`.

## Conditions on a rule

Each wiring-map entry can have up to 16 `req` conditions (was 3).

## Single-wire link (bench only)

`"wired": {"pin": 17, "baud": 9600}` uses one GPIO for both directions (open drain with a pull-up, half duplex),
plus a shared ground. Both boards hear their own frames, which are dropped as their own echo. If both talk at
once the frames are lost (events then rely on the next heartbeat). 3.3 V with no protection: fine on the bench,
not for ignition noise on a vehicle. LIN and CAN links are in the spec, not the firmware, until there are boards.

## Several TX boards on one RX (0.42.0)

- The `map` has always named the board each input is on (`src`), so the settings don't change. What changed: when one sender goes quiet, an output another online sender also works only loses that sender's part
  (`Router::elsewhere`), and on `fast` outputs each sender has its own short limit (`freshEnough`). Starters (`fresh`) still drop as soon as any of theirs is lost.
- A TX waits for and resends to up to 16 RXs on one input (`AckTracker::MAX_WAIT`) and remembers all 256 board-and-input pairs. `QuickPartners` holds 16.
- `ReplayGuard` frees a slot when a board leaves the group, and when it's full for one that isn't a partner any more. Freeing one also takes it out of `LiveSet` and changes `bootNonce`, so nothing recorded earlier can be played back.

## Which channel is quietest (0.41.0)

- `{"cmd":"chanscan"}` (`"stop":true` to end it) and `{"cmd":"chanstat"}`: `state` (none, running, done, stopped), `channel` (the group's), `percent`, and `boards`: this one first,
  each with `state` (waiting, checking, done, unheard, busy, stopped) and, once done, `busy` (0-100) and `nets` for channels 1 to 13. `src/chanscan.h`, tested in `test_chanscan.cpp`.
- Each board listens 60 ms at a time, then at least 180 ms at home, until every channel has had 180 ms: about 10 s. Anything it has to send tunes it home first (`espnowSend`), and a
  switch moving here or arriving from another board ends the check at once. Partners are asked one after another (`MSG_CHSCAN` 23, encrypted, trusted boards only; older firmware ignores it).
- Busy = share of the time something was on the air + up to 15 per network, less for weak ones and ones 1 to 4 channels away. Our own group's frames don't count.
- Refused during a survey, distance measurement, link test, long test, channel change or firmware update, and while a hold-to-run or brake input is on. Moves nobody.

## Why a board started again, and its last crash (0.40.0)

- Check-ins carry one more byte after `HB2_*`: `START_*` (power, crash, froze, restart, brownout, reset pin). Dropouts keep it as `why` in `partners` and `drops`,
  so a crash isn't called a power cut. Older firmware leaves it out. `info` has `start`, the same for the board itself.
- `{"cmd":"crash"}`: the last crash the chip saved in its `coredump` partition: `task`, `pc`, `cause`, `addr`, `calls` (addresses, newest first) and `elf` (the start of
  the firmware's ELF SHA-256). `now` = this power-up began with it. It stays until the next crash and survives a firmware update; `info` has `crash` when there is one. After a
  crash the board also says it over USB as it starts. No secrets in it, only addresses.
- To read one: take the `symbols` artifact of the firmware build with the same ELF SHA-256 (`sha256sum` of the unzipped .elf), then
  `xtensa-esp32s3-elf-addr2line -pfiaC -e ratcomms-<env>.elf <calls>`.
- Bluetooth off crash (0.37.0 to 0.39.0): NimBLE 1.4.3's `NimBLEExtAdvertising` never sets its callback pointer or delete flag, so closing Bluetooth could delete a junk
  pointer, and a phone connecting (which ends the advertising) could call it. `bleStackStart` sets them now, before anything uses the object. Keep that line for as long as this library version is used.

## Is the wire connected? (0.39.0)

`{"cmd":"wiretest","node":"<TX node>"}` asks that board over the wired link only, for 2 seconds. `{"cmd":"wirestat"}` answers `there` (it heard this board
on the wire), `back` (this board heard it on the wire) and `asking`. The far board answers on the wire and by radio (`MSG_WIRE`), so a wire broken one way
shows as that. Nothing is switched. The Ratwire app runs it as the last step of setup.

## Rider phones (the Ratwire app)

A vehicle board (a vehicle job, or the older role `RW`; since 0.38.1 that includes TX and RX boards) stays on Bluetooth while it has a paired phone or pairing is open. `{"cmd":"ride_hello","pub":...}`
starts a fresh sealed session and says `vehicle`, `role` and `job` (0.38.1; same scheme as the claim, `src/claim.h`); then `{"s":"<sealed hex>"}` carries:
`ride_pair` (only while the `pair` combo has opened pairing; gives the phone an id and a 32-byte secret; one phone per
combo, up to 5), `ride_login` (`pid`, `proof` = HMAC-SHA256(secret, "ratwire-ride-1" || session key)), and once
logged in `status`, `info`, `ride_phones`, `ride_transfer` (removes this phone and opens pairing for 3 minutes),
`ride_rules` (each map entry's timings) and `ride_tune` (`i` plus any of `ms`, `cancel_ms`, `count`, `presses`, range-checked;
applied without resetting any output, so lights don't drop while riding). Wiring itself can't be changed by a rider.
Everything else is refused. The `reset` combo clears all phones. `status` reports `phones`.

## Gateway (0.43.0, built, not tested on the real board)

Role `GW`, only on builds with a network port (`RC_ETH_CS`). No inputs or outputs, a key of its own for each TX, never the group's shared key. A TX learns
that a partner is a gateway from its check-ins (`HB3_GATEWAY`), then tells it about the boards that only talk to the TX (`MSG_SITE`), within a fraction of a second of a
change and all of it every 30 s. The gateway answers events with `MSG_GW_ACK`, a type of its own that no answer counting ever sees. In a group without a gateway
no message is different.

- `sitelog.*`: 20 bytes a record, 90 days, at most 2.4 MB of flash, oldest dropped first.
- `siteview.*`: what each board is doing, and the JSON, CSV, plain text and page made from it. Names only: board ids never leave the board.
- `pagelogin.*`, `gwpage.h`: the status page's sign-in. The password is never sent.
- `gwsend.*`: when it may send. GitHub at most once every 15 minutes, fixed (`SendCap`), kept through a power cut.
- `gwnet.*`: outgoing connections, always checked: one exact certificate, or a normal one from `roots.h` (made by `roots.py`). `gwlink.*`: a task for each destination.
- `dc09.*`: SIA DC-09 alarm messages, always AES.
- `gwctl.*`, `gwask.*`: control by AI, off by default. Everything that decides is in `gwctl`, on the gateway. A TX passes an ask on (`MSG_CTL`) only when control was
  turned on at the TX itself, and `Router::remote` on the RX keeps every rule, interlock, auto-off and lost-link setting. Never vehicles, starters, hold-to-run or alarms.
- `test/gwsim`: the real sending and control code built for a PC, driven by `server/tests` against the real server.
- `gateway.*`: the network port, time, page and the app's commands: `gw`, `gw_names`, `gw_page`, `gw_dest`, `gw_control` (and `ctl` on a TX).
