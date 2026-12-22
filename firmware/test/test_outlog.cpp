#include <stdio.h>
#include "outlog.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

int main() {
  OutLog l;
  CHECK(l.count(1) == 0 && l.why(1).kind == OutLog::BY_NOBODY);
  // Two TXs, one relay: each press says whose it was.
  l.asked(1, OutLog::BY_INPUT, 0xA, 1, 1000);
  CHECK(l.level(1, true, 1002) && l.count(1) == 1 && l.why(1).node == 0xA && l.why(1).in == 1 && l.ago(1, 3002) == 2000);
  CHECK(!l.level(1, true, 1004));
  CHECK(!l.level(1, false, 2002));
  l.asked(1, OutLog::BY_INPUT, 0xB, 2, 2100);   // straight after: still a new one
  CHECK(l.level(1, true, 2101) && l.count(1) == 2 && l.why(1).node == 0xB && l.why(1).in == 2);
  CHECK(l.count(2) == 0);
  // A flashing output counts once, not once a flash.
  l.asked(3, OutLog::BY_INPUT, 0xA, 3, 5000);
  uint32_t t = 5000;
  for (int i = 0; i < 20; i++) {
    l.level(3, true, t);
    l.level(3, false, t + 375);
    t += 750;
  }
  CHECK(l.count(3) == 1);
  // On by itself (a schedule, or an input heard late): it says so, and the caller fills in why.
  CHECK(l.level(3, true, t + 60000) && l.count(3) == 2 && l.why(3).kind == OutLog::BY_NOBODY);
  OutLog::By b;
  b.kind = OutLog::BY_TIME;
  l.by(3, b);
  CHECK(l.why(3).kind == OutLog::BY_TIME);
  // A press that did nothing at the time isn't blamed much later.
  l.asked(4, OutLog::BY_INPUT, 0xA, 4, 1000);
  CHECK(l.level(4, true, 9000) && l.why(4).kind == OutLog::BY_NOBODY);
  l.asked(5, OutLog::BY_APP, 0, 0, 0xFFFFFFF0u);   // millis() wraps
  CHECK(l.level(5, true, 5) && l.why(5).kind == OutLog::BY_APP);
  CHECK(!l.level(0, true, 1) && !l.level(17, true, 1) && l.count(17) == 0);
  l.clear();
  CHECK(l.count(1) == 0);
  printf(fails ? "%d FAILED\n" : "outlog ok\n", fails);
  return fails != 0;
}
