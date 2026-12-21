// Host test for radios switched off for a time (item 32).
// Build: g++ -std=c++17 -I../src test_radiooff.cpp -o t && ./t
#include <stdio.h>

#include "radiooff.h"

using namespace ratcomms;

static int failures = 0;
#define CHECK(c)                                   \
  do {                                             \
    if (!(c)) {                                    \
      printf("FAIL line %d: %s\n", __LINE__, #c); \
      failures++;                                  \
    }                                              \
  } while (0)

int main() {
  RadioOff r;
  r.load(0, 0, 1000);
  CHECK(!r.off(RadioOff::WIFI) && !r.off(RadioOff::BLE));
  CHECK(!r.tick(2000));                                // nothing off: nothing to save
  CHECK(!r.set(RadioOff::WIFI, 59, 2000));             // too short
  CHECK(!r.set(RadioOff::WIFI, 86401, 2000));          // too long
  CHECK(!r.off(RadioOff::WIFI));
  CHECK(r.set(RadioOff::WIFI, 120, 2000));
  CHECK(r.off(RadioOff::WIFI) && r.left(RadioOff::WIFI) == 120);
  CHECK(r.tick(2001));                                 // saved straight away
  CHECK(!r.tick(30000));                               // not again until a minute has passed
  CHECK(r.left(RadioOff::WIFI) == 92);
  CHECK(r.tick(62001));                                // the minute's save
  CHECK(r.left(RadioOff::WIFI) == 60);
  CHECK(r.tick(122001) && !r.off(RadioOff::WIFI));     // ran out: back on, saved
  // A power cut: the time it was off doesn't count, it carries on from what was saved.
  RadioOff p;
  p.load(3600, 600, 500);
  CHECK(p.off(RadioOff::WIFI) && p.off(RadioOff::BLE));
  p.tick(60500);
  CHECK(p.left(RadioOff::WIFI) == 3540 && p.left(RadioOff::BLE) == 540);
  // Back on from the app at any time.
  CHECK(p.set(RadioOff::BLE, 0, 61000) && !p.off(RadioOff::BLE));
  CHECK(p.tick(61001));
  // A saved value past 24 hours is cut to 24 hours.
  RadioOff q;
  q.load(999999, 0, 0);
  CHECK(q.left(RadioOff::WIFI) == RadioOff::MAX_S);
  // millis() wrapping round.
  RadioOff w;
  w.load(0, 0, 0xFFFFF000u);
  CHECK(w.set(RadioOff::WIFI, 60, 0xFFFFF000u));
  w.tick(0x00001000u + 0xFFFFF000u - 0xFFFFF000u + 8192u);
  CHECK(w.left(RadioOff::WIFI) < 60);
  if (failures) {
    printf("%d radio off test(s) failed\n", failures);
    return 1;
  }
  printf("all radio off tests passed\n");
  return 0;
}
