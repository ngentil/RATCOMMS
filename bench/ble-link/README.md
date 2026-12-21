# Bluetooth link test build (item 30)

**A test, not the Ratcomms firmware.** It answers one question before anything is built into the app or the
firmware: can two boards pass Ratcomms frames to each other over Bluetooth 5 long range (Coded PHY) fast and
reliably enough? It doesn't touch the app, and it's never part of a normal firmware release.

## What it does

The same image goes on two ESP32-S3 DevKitC (N16R8) boards. Both always listen on Coded PHY. Press **BOOT** on
one board (or type `ping`): once a second it sends a real sealed Ratcomms frame (250 bytes, the biggest there is)
by extended advertising on Coded PHY, 3 copies, and the other board answers each one the same way. The first
board times the round trip. Every 10 seconds, and when you press BOOT again, it prints over USB:

- sent, answered, lost (and the share lost), and answers that came too late
- round trip: fastest / average / slowest (one way is about half)
- the weakest signal each way: answers heard on this board, pings heard on the other

Press BOOT on the other board to test the other way round. The light: green flash = answered, red flash = lost,
blue flash = this board answered a ping, white/blue blip every 2 s = pinging / listening.

USB commands (115200 baud): `ping`, `stop`, `stats`, `size <14-215>` (message bytes inside the frame; 215 makes
a 250-byte frame), `period <100-10000 ms>`, `copies <1-5>`, `power <3-18 dBm>`, `timeout <500-10000 ms>`.

No setup, outputs, phone Bluetooth or Wi-Fi run in this build. It uses a fixed test key, so its frames are for the
bench only. The board's Ratcomms settings aren't erased (flashing writes the program only), but the board does
nothing else until the normal firmware is back.

## Flash it (laptop with esptool)

1. Download `ratcomms-bletest-esp32s3-n16r8.bin` from the newest `ratcomms-bletest-b…` release on GitHub.
2. Plug the board in, then: `esptool.py --chip esp32s3 write_flash 0x0 ratcomms-bletest-esp32s3-n16r8.bin`
   (if it doesn't connect, hold BOOT, tap RESET, let go of BOOT, and run it again).
3. Do the same on the second board.
4. Watch one board's results: `python3 -m serial.tools.miniterm /dev/ttyACM0 115200` (or `screen /dev/ttyACM0 115200`).

## Put the normal firmware back

- **Laptop:** `esptool.py --chip esp32s3 write_flash 0x10000 ratcomms-esp32s3-n16r8-app.bin` from the newest firmware release (keeps the board's settings).
- **Phone:** plug the board into the Ratcomms app. It won't answer as a Ratcomms board, so install the firmware from
  that page. Installing clears the board, so set it up again afterwards.

## What it found out before the bench (19 Dec 2026)

- NimBLE-Arduino 1.4.3 (the version the firmware is pinned to) can do this, but only when it's built with
  `CONFIG_BT_NIMBLE_EXT_ADV=1`. That switch removes the old advertising class the firmware uses for phones
  (`NimBLEAdvertising`), so the normal firmware doesn't compile with it as it is. To use the Bluetooth link for real,
  the firmware's phone advertising has to move to `NimBLEExtAdvertising` sending old-style (legacy) adverts, which
  phones see exactly as now, on every board. This test build only needs the new kind, so it doesn't have that problem.
- A 250-byte frame needs more than one advertising packet on Coded PHY (the radio chains them), and Coded PHY runs at
  125 kbit/s, so each copy is on the air for roughly 20 ms. Expect round trips of tens of milliseconds or more.
  The test says how much more, and how many are lost.

Code: `src/btlink.h` (frame in an advert, chained reports put back together, results; tested on the PC by
`test/test_btlink.cpp`) and `src/main.cpp` (the radio). Built by `.github/workflows/ble-link-test.yml`.
