// Start-up check (0.30.0): times how long pin 0 (the BOOT pin) takes to rise on the chip's weak pull-up.
// The chip reads pin 0 at power-up: low means install mode, so a pin that rises too slowly can leave a board
// stuck there after a power cut. The firmware pulls the pin low for a moment, lets go with only the weak
// pull-up and times it. It never drives the pin high (the BOOT button shorts it to ground), and if the
// button is held it doesn't touch the pin at all. A hint only: it can't see a slow power supply, or a board
// that never starts. Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>

namespace ratcomms {

// What the check can do to the pin. There's deliberately no way to drive it high.
struct BootPinIo {
  bool (*read)(void* ctx);              // true = high
  void (*driveLow)(void* ctx);          // output, low
  void (*release)(void* ctx);           // input with the weak pull-up only
  uint32_t (*micros)(void* ctx);
  void (*waitUs)(void* ctx, uint32_t us);
  void* ctx;
};

enum BootPinResult : uint8_t {
  BOOTPIN_NONE = 0,   // not measured (yet)
  BOOTPIN_OK = 1,     // rose: us = how long it took
  BOOTPIN_SLOW = 2,   // still low after the timeout: us = the timeout
  BOOTPIN_HELD = 3,   // already low (BOOT held, or something holds it low): not touched
  BOOTPIN_USED = 4,   // the setup uses pin 0 for something else: not touched
  BOOTPIN_OTHER = 5,  // this board's BOOT button isn't on pin 0: not touched
};

struct BootPinReading {
  uint8_t result = BOOTPIN_NONE;
  uint32_t us = 0;
};

constexpr uint32_t BOOTPIN_LOW_US = 200;       // pulled low this long first, so it starts from empty
constexpr uint32_t BOOTPIN_TIMEOUT_US = 50000; // a pin still low after 50 ms is reported as slow

BootPinReading timeBootPin(const BootPinIo& io, uint32_t timeoutUs = BOOTPIN_TIMEOUT_US);

const char* bootPinName(uint8_t result);  // "ok", "slow", "held", "used", "other", "none"

}  // namespace ratcomms
