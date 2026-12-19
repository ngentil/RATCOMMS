// Bluetooth really on air (0.32.0): what the check-ins say, and starting advertising again when it stopped.
#include <stdio.h>
#include "bleair.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

int main() {
  {  // closed: never on air, never "fixed", and the flags still say this firmware knows
    BleAir b;
    for (uint32_t t = 0; t < 20000; t += 100) CHECK(!b.check(false, false, false, t));
    CHECK(!b.onAir() && b.fixes() == 0);
    CHECK(b.flags() == HB_AIR_KNOWN);
  }
  {  // open and advertising: on air, nothing to put right
    BleAir b;
    CHECK(!b.check(true, false, true, 1000));
    CHECK(b.onAir() && b.flags() == (HB_AIR_KNOWN | HB_AIR));
  }
  {  // a phone connected counts as on air even though advertising stopped
    BleAir b;
    for (uint32_t t = 0; t < 20000; t += 100) CHECK(!b.check(true, true, false, t));
    CHECK(b.onAir() && b.fixes() == 0);
  }
  {  // open but not advertising: started again after the grace, then waits the grace again before the next try
    BleAir b;
    CHECK(!b.check(true, false, false, 1000));
    CHECK(!b.onAir() && b.flags() == HB_AIR_KNOWN);  // timer running, not on air: the app shows a fault
    CHECK(!b.check(true, false, false, 1000 + BleAir::GRACE - 1));
    CHECK(b.check(true, false, false, 1000 + BleAir::GRACE));
    CHECK(b.fixes() == 1 && b.run() == 1);
    CHECK(!b.check(true, false, false, 1000 + BleAir::GRACE + 100));  // not every loop
    CHECK(b.check(true, false, false, 1000 + 2 * BleAir::GRACE));
    CHECK(b.fixes() == 2 && b.run() == 2);  // second try in a row: the whole library is restarted
    CHECK(!b.check(true, false, true, 1000 + 2 * BleAir::GRACE + 50));  // came back
    CHECK(b.onAir() && b.fixes() == 2 && b.run() == 0);
  }
  {  // advertising never starts (0.32.1 on the bench): a few tries, further apart, then it stops trying
    BleAir b;
    uint32_t t = 10000;
    CHECK(!b.check(true, false, false, t));
    t += BleAir::GRACE;
    CHECK(b.check(true, false, false, t) && b.run() == 1);   // advertise again
    b.started(t);
    t += BleAir::GRACE;
    CHECK(b.check(true, false, false, t) && b.run() == 2);   // restart the library
    b.started(t);
    for (uint32_t x = t; x < t + BleAir::SLOW - 1; x += 100) CHECK(!b.check(true, false, false, x));  // no more quick restarts
    t += BleAir::SLOW;
    CHECK(b.check(true, false, false, t) && b.run() == 3);
    b.started(t);
    t += BleAir::SLOW;
    CHECK(b.check(true, false, false, t) && b.run() == 4);
    b.started(t);
    for (uint32_t x = t; x < t + 10 * BleAir::SLOW; x += 500) CHECK(!b.check(true, false, false, x));
    CHECK(b.gaveUp() && b.fixes() == BleAir::MAX_TRIES);
    CHECK(!b.onAir() && b.flags() == HB_AIR_KNOWN);           // still says it's not on air: the app shows the fault
    // Closed and opened again: it tries afresh.
    t += 10 * BleAir::SLOW;
    CHECK(!b.check(false, false, false, t));
    CHECK(!b.gaveUp() && b.run() == 0);
    CHECK(!b.check(true, false, false, t + 1));
    CHECK(b.check(true, false, false, t + 1 + BleAir::GRACE));
    // Coming on air also resets it.
    CHECK(!b.check(true, false, true, t + 2 + BleAir::GRACE));
    CHECK(b.run() == 0 && !b.gaveUp());
  }
  {  // started on purpose: a short gap while advertising restarts isn't a fault
    BleAir b;
    b.started(5000);
    CHECK(!b.check(true, false, false, 5000 + BleAir::GRACE - 1));
    CHECK(!b.check(true, false, true, 5000 + BleAir::GRACE));
    CHECK(b.fixes() == 0);
  }
  {  // closing clears the wait: opening again starts a fresh grace
    BleAir b;
    CHECK(!b.check(true, false, false, 0));
    CHECK(!b.check(false, false, false, 2500));
    CHECK(!b.check(true, false, false, 2600));
    CHECK(!b.check(true, false, false, 2600 + BleAir::GRACE - 1));
    CHECK(b.check(true, false, false, 2600 + BleAir::GRACE));
  }
  {  // check-ins: one when it goes on air, one when it goes off, not more often than TELL_GAP
    BleAir b;
    b.check(false, false, false, 100);
    CHECK(!b.tell(100));  // off, and nobody was told otherwise
    b.check(true, false, true, 200);
    CHECK(b.tell(200) && !b.tell(210));
    b.check(true, false, false, 300);  // dropped off straight away
    CHECK(!b.tell(300));               // too soon after the last one...
    CHECK(b.tell(200 + BleAir::TELL_GAP));  // ...so it waits a little
    CHECK(!b.tell(5000));
  }
  {  // millis() wrapping round doesn't break the grace
    BleAir b;
    uint32_t t = 0xFFFFFF00u;
    CHECK(!b.check(true, false, false, t));
    CHECK(!b.check(true, false, false, t + BleAir::GRACE - 1));
    CHECK(b.check(true, false, false, t + BleAir::GRACE));
  }
  if (!fails) printf("bleair ok\n");
  return fails ? 1 : 0;
}
