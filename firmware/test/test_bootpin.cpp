// Start-up check: timing pin 0's rise, never driving it high, leaving it alone when the button is held.
#include <stdio.h>
#include <string.h>
#include "bootpin.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

// A pin that rises a set time after it's let go (RC charging), unless something holds it low.
struct Pin {
  uint32_t t = 0;           // simulated microseconds
  uint32_t riseUs = 100;    // let go -> reads high
  bool held = false;        // the BOOT button is pressed
  bool driven = false;      // we're driving it low
  uint32_t releasedAt = 0;
  bool everLetGo = false;
  int lows = 0;
};
static bool rd(void* c) {
  Pin& p = *(Pin*)c;
  p.t += 1;  // a read takes a microsecond
  if (p.held || p.driven) return false;
  return !p.everLetGo || p.t - p.releasedAt >= p.riseUs;
}
static void low(void* c) { Pin& p = *(Pin*)c; p.driven = true; p.lows++; }
static void rel(void* c) {
  Pin& p = *(Pin*)c;
  if (p.driven) { p.releasedAt = p.t; p.everLetGo = true; }
  p.driven = false;
}
static uint32_t us(void* c) { return ((Pin*)c)->t; }
static void wait(void* c, uint32_t n) { ((Pin*)c)->t += n; }
static BootPinIo io(Pin& p) { return BootPinIo{rd, low, rel, us, wait, &p}; }

int main() {
  {
    Pin p;
    p.riseUs = 120;
    BootPinReading r = timeBootPin(io(p));
    CHECK(r.result == BOOTPIN_OK && r.us >= 119 && r.us <= 125);
    CHECK(p.lows == 1 && !p.driven);  // pulled low once, and let go at the end
  }
  {
    // Slow: a big capacitor, or a weak pull-up only
    Pin p;
    p.riseUs = 8000;
    BootPinReading r = timeBootPin(io(p));
    CHECK(r.result == BOOTPIN_OK && r.us >= 7990 && r.us <= 8010);
  }
  {
    // Never rises in time: reported as slow, at the timeout, and the pin is let go.
    Pin p;
    p.riseUs = 1000000;
    BootPinReading r = timeBootPin(io(p));
    CHECK(r.result == BOOTPIN_SLOW && r.us == BOOTPIN_TIMEOUT_US && !p.driven);
    CHECK(p.t < 2 * BOOTPIN_TIMEOUT_US);
  }
  {
    // BOOT held: the pin is never driven at all.
    Pin p;
    p.held = true;
    BootPinReading r = timeBootPin(io(p));
    CHECK(r.result == BOOTPIN_HELD && r.us == 0 && p.lows == 0);
  }
  {
    // The micros() counter wrapping mid-check doesn't matter.
    Pin p;
    p.t = 0xFFFFFF00u;
    p.riseUs = 500;
    BootPinReading r = timeBootPin(io(p));
    CHECK(r.result == BOOTPIN_OK && r.us >= 499 && r.us <= 505);
  }
  CHECK(!strcmp(bootPinName(BOOTPIN_SLOW), "slow") && !strcmp(bootPinName(99), "none"));
  if (fails) { printf("%d failed\n", fails); return 1; }
  printf("start-up check ok\n");
  return 0;
}
