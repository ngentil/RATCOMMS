// Host test for the 0.36.0 rule parts of the wiring map: held for a time, time of day, sensor values
// with thresholds, and "while output N is on".
// Build: g++ -std=c++17 -I../src test_rules.cpp ../src/router.cpp -o t && ./t
#include <stdio.h>

#include "router.h"

using namespace ratcomms;

static int failures = 0;
#define CHECK(c)                                   \
  do {                                             \
    if (!(c)) {                                    \
      printf("FAIL line %d: %s\n", __LINE__, #c); \
      failures++;                                  \
    }                                              \
  } while (0)

static const uint32_t TX = 0xAAAA0001, SENSOR = 0xAAAA0002;

static void heldFor() {
  MapEntry m[2] = {{TX, 1, 1, MODE_FOLLOW, 0, false}, {TX, 2, 2, MODE_PULSE, 1000, false}};
  m[0].forMs = 2000;
  m[1].forMs = 1000;
  Router r;
  r.configure(m, 2, 15000);
  uint32_t t = 1000;
  r.onHeartbeat(TX, 0, t);
  r.onEvent(TX, 1, 1, true, 0x1, t);
  r.tick(t + 1999);
  CHECK(!r.output(1));        // not held long enough yet
  r.tick(t + 2001);
  CHECK(r.output(1));         // held 2 s: on
  r.onEvent(TX, 2, 1, false, 0x0, t + 3000);
  CHECK(!r.output(1));        // let go: off at once
  // A pulse that needs a 1 s hold: let go early, nothing.
  t = 10000;
  r.onEvent(TX, 3, 2, true, 0x2, t);
  r.tick(t + 500);
  r.onEvent(TX, 4, 2, false, 0x0, t + 600);
  r.tick(t + 1200);
  CHECK(!r.output(2));
  // Held long enough: one pulse, from then.
  t = 20000;
  r.onEvent(TX, 5, 2, true, 0x2, t);
  r.tick(t + 1001);
  CHECK(r.output(2));
  r.tick(t + 1900);
  CHECK(r.output(2));
  r.tick(t + 2002);
  CHECK(!r.output(2));        // the pulse ran its 1 s
  CHECK(!r.waitingForClock());
}

static void timeOfDay() {
  MapEntry m[2] = {{TX, 1, 1, MODE_FOLLOW, 0, false}, {TX, 1, 2, MODE_FOLLOW, 0, false}};
  m[0].fromMin = 18 * 60;  // 6 PM to 11 PM
  m[0].toMin = 23 * 60;
  m[1].fromMin = 22 * 60;  // 10 PM to 6 AM, past midnight
  m[1].toMin = 6 * 60;
  Router r;
  r.configure(m, 2, 15000);
  uint32_t t = 1000;
  r.onHeartbeat(TX, 0x1, t);
  r.tick(t + 10);
  CHECK(!r.output(1) && !r.output(2));  // no clock yet: time of day rules wait
  CHECK(r.waitingForClock());
  r.setClock(19 * 60);
  r.tick(t + 20);
  CHECK(r.output(1) && !r.output(2));
  r.setClock(22 * 60 + 30);
  r.tick(t + 30);
  CHECK(r.output(1) && r.output(2));
  r.setClock(23 * 60);
  r.tick(t + 40);
  CHECK(!r.output(1) && r.output(2));
  r.setClock(3 * 60);
  r.tick(t + 50);
  CHECK(!r.output(1) && r.output(2));
  r.setClock(6 * 60);
  r.tick(t + 60);
  CHECK(!r.output(1) && !r.output(2));
  CHECK(!r.waitingForClock());
}

static void values() {
  // Pump: on at or below 20 %, off at or above 90 %, as it was in between.
  MapEntry m[1] = {{SENSOR, 17, 1, MODE_FOLLOW, 0, false}};
  m[0].below = true;
  m[0].lo = 2000;
  m[0].hi = 9000;
  Router r;
  r.configure(m, 1, 15000);
  uint32_t t = 1000;
  r.onHeartbeat(SENSOR, 0, t);
  r.onValue(SENSOR, 17, 5000, t);
  CHECK(!r.output(1));
  r.onValue(SENSOR, 17, 1500, t + 100);
  CHECK(r.output(1));
  r.onValue(SENSOR, 17, 5000, t + 200);
  CHECK(r.output(1));          // in the gap: stays on
  r.onValue(SENSOR, 17, 9500, t + 300);
  CHECK(!r.output(1));
  r.onValue(SENSOR, 17, 5000, t + 400);
  CHECK(!r.output(1));         // in the gap: stays off
  int32_t v = 0;
  CHECK(r.value(SENSOR, 17, v) && v == 5000);
  r.onValue(SENSOR, 17, 100, t + 500);
  CHECK(r.output(1));
  r.tick(t + 500 + 15001);     // the sensor's board goes quiet: off, reading forgotten
  CHECK(!r.output(1));
  CHECK(!r.value(SENSOR, 17, v));
  // Above: a fan on at or above 30.00, off at or below 25.00.
  MapEntry f[1] = {{SENSOR, 18, 2, MODE_FOLLOW, 0, false}};
  f[0].lo = 2500;
  f[0].hi = 3000;
  r.configure(f, 1, 15000);
  r.onValue(SENSOR, 18, 3100, t);
  CHECK(r.output(2));
  r.onValue(SENSOR, 18, 2700, t + 10);
  CHECK(r.output(2));
  r.onValue(SENSOR, 18, 2400, t + 20);
  CHECK(!r.output(2));
  r.onValue(SENSOR, 17, 100, t + 30);  // a channel no rule uses: ignored
  CHECK(!r.output(2));
}

static void whileOutput() {
  // Output 2 follows input 1, but only while output 1 is on.
  MapEntry m[2] = {{TX, 2, 1, MODE_FOLLOW, 0, false}, {TX, 1, 2, MODE_FOLLOW, 0, false}};
  m[1].req[0].out = 1;
  m[1].req[0].want = true;
  Router r;
  r.configure(m, 2, 15000);
  uint32_t t = 1000;
  r.onHeartbeat(TX, 0x1, t);
  r.tick(t + 1);
  CHECK(!r.output(1) && !r.output(2));
  r.onHeartbeat(TX, 0x3, t + 2);
  r.tick(t + 3);
  r.tick(t + 4);
  CHECK(r.output(1) && r.output(2));
  r.onHeartbeat(TX, 0x1, t + 5);
  r.tick(t + 6);
  r.tick(t + 7);
  CHECK(!r.output(1) && !r.output(2));
}

static void plainUnchanged() {
  // A plain entry ignores the clock completely.
  MapEntry m[1] = {{TX, 1, 1, MODE_TOGGLE, 0, false}};
  Router r;
  r.configure(m, 1, 15000);
  r.onHeartbeat(TX, 0, 1000);
  r.onEvent(TX, 1, 1, true, 0x1, 1001);
  CHECK(r.output(1));
  r.setClock(-1);
  r.tick(1002);
  CHECK(r.output(1));
  CHECK(!m[0].extra());
}

static void schedules() {
  // Item 46: an output on and off at set times by itself, no input behind it.
  Router r;
  r.configure(nullptr, 0, 15000);
  Sched s[3];
  s[0].out = 1; s[0].onMin = 18 * 60; s[0].offMin = 22 * 60; s[0].days = 0x1F;   // 6 pm to 10 pm, Monday to Friday
  s[1].out = 2; s[1].onMin = 22 * 60; s[1].offMin = 6 * 60; s[1].days = 0x01;    // 10 pm Monday until 6 am Tuesday
  s[2].out = 3; s[2].onMin = 600; s[2].offMin = 600;                             // on == off: never
  r.setSchedules(s, 3);
  r.tick(1000);
  CHECK(!r.output(1) && r.waitingForClock());   // no clock: waits
  r.setClock(19 * 60, 0);                       // Monday 7 pm
  r.tick(1001);
  CHECK(r.output(1) && !r.waitingForClock());
  r.setClock(22 * 60, 0);
  CHECK(!r.output(1));                          // off at 10 pm
  r.setClock(19 * 60, 5);                       // Saturday: not a day it runs
  CHECK(!r.output(1));
  r.setClock(23 * 60, 0);                       // Monday 11 pm: past midnight one is on
  CHECK(r.output(2));
  r.setClock(5 * 60, 1);                        // Tuesday 5 am: still on from Monday
  CHECK(r.output(2));
  r.setClock(6 * 60, 1);
  CHECK(!r.output(2));
  r.setClock(23 * 60, 1);                       // Tuesday 11 pm: Tuesday isn't one of its days
  CHECK(!r.output(2));
  r.setClock(5 * 60, 0);                        // Monday 5 am: Sunday isn't one of its days
  CHECK(!r.output(2));
  r.setClock(600, 0);
  CHECK(!r.output(3));
  CHECK(r.outputMask() == 0);
  r.setClock(-1, -1);
  CHECK(!r.output(1) && !r.output(2));          // clock lost: waits again
  // A new map drops the schedules until they're set again.
  r.setClock(19 * 60, 0);
  r.configure(nullptr, 0, 15000);
  CHECK(!r.output(1));
}

int main() {
  heldFor();
  schedules();
  timeOfDay();
  values();
  whileOutput();
  plainUnchanged();
  if (failures) {
    printf("%d rule test(s) failed\n", failures);
    return 1;
  }
  printf("all rule tests passed\n");
  return 0;
}
