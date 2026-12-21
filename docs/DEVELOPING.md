# Developing Ratcomms

## Repository layout

```
ratcomms/            Android app (plain framework Java, minSdk 26). Ratwire is built from the same code
  src/product/       Which product it is: the one part Ratwire replaces with its own
  art/board/         Generator for the board drawings shown in the app
firmware/            ESP32 firmware (PlatformIO, Arduino); profiles.py makes the app's board profiles
  src/               Firmware source: link encryption, router, Bluetooth setup, LED, buses
  test/              Host tests (frame crypto, router, Bluetooth setup, Wiegand), run on a PC
flasher/             Web flasher (Chrome, over USB): page, build and test
ratwireride/         Old rider app, replaced by the Ratwire app (ngentil/RATWIRE)
hardware/            Old copy of the Ratwire boards: now in ngentil/RATWIRE
bench/               Bench test builds
docs/                Product spec PDFs and their source (docs/spec)
.github/workflows/   build.yml (app), firmware.yml (firmware and flasher), pages.yml (website), smoke-test.yml
```

Firmware details (USB protocol, commands, pin rules, per-board notes): [`firmware/README.md`](../firmware/README.md).

## Building

Everything builds in GitHub Actions on every push to `main`:

- **Firmware**: `firmware.yml` builds every board, publishes `ratcomms-fw-b<run>` with full images
  (`ratcomms-<board>.bin`, flash at 0x0), then rebuilds the app so it carries the new firmware.
- **App**: `build.yml` builds and signs the APK and publishes `ratcomms-v3.<run>`.

Firmware host tests run on any Linux machine with `libmbedtls-dev`:

```sh
cd firmware/test
g++ -std=c++17 -I../src test_packet.cpp ../src/packet.cpp -lmbedcrypto -o t && ./t
g++ -std=c++17 -I../src test_claim.cpp  ../src/claim.cpp  -lmbedcrypto -o t && ./t
g++ -std=c++17 -I../src test_router.cpp ../src/router.cpp -o t && ./t
g++ -std=c++17 -I../src test_rules.cpp ../src/router.cpp -o t && ./t
```
