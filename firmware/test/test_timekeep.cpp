// Host test for the board's clock and passing the time on (0.36.0).
// Build: g++ -std=c++17 -I../src test_timekeep.cpp -o t && ./t
#include <stdio.h>

#include "timekeep.h"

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
  TimeKeep k;
  CHECK(!k.known() && k.minuteOfDay(0) == -1);
  // 6:30 PM on some day, set at millis 5000.
  uint32_t day = 2000u * 86400u, t = day + 18 * 3600 + 30 * 60;
  CHECK(k.offer(t, 5000));
  CHECK(k.known() && k.from() == TimeKeep::GROUP);
  CHECK(k.minuteOfDay(5000) == 18 * 60 + 30);
  CHECK(k.minuteOfDay(5000 + 90 * 60 * 1000) == 20 * 60);
  CHECK(k.minuteOfDay(5000 + 6 * 3600 * 1000u) == 30);   // past midnight
  CHECK(k.offer(t + 60, 6000));                           // passed on by the group: a newer one from the group moves it
  CHECK(k.minuteOfDay(6000) == 18 * 60 + 31);
  k.set(t + 60, 6000, TimeKeep::PHONE);                   // the phone's always does
  CHECK(k.from() == TimeKeep::PHONE && k.minuteOfDay(6000) == 18 * 60 + 31);
  CHECK(!k.offer(t + 9999, 7000));                        // set by the phone: a partner never moves it
  // millis() wrapping round after 49 days doesn't move the clock, as long as keep() runs.
  // Set over Bluetooth a moment after the main loop read its clock for this pass: no jump of 49.7 days (22 Dec 2026).
  TimeKeep j;
  j.set(t, 5010, TimeKeep::PHONE);
  j.keep(5000);
  CHECK(j.local(5000) == t && j.local(15010) == t + 10);
  TimeKeep w;
  w.set(t, 0xFFFF0000u, TimeKeep::PHONE);
  uint32_t now = 0xFFFF0000u;
  for (int i = 0; i < 60; i++) {  // 60 days, a day at a time
    now += 86400000u;
    w.keep(now);
  }
  CHECK(w.local(now) == t + 60u * 86400u);
  CHECK(w.minuteOfDay(now) == 18 * 60 + 30);
  w.forget();
  CHECK(!w.known());

  TimeShare s;
  CHECK(s.due(0x11, 1000));
  CHECK(!s.due(0x11, 20000));
  CHECK(s.due(0x22, 20000));
  CHECK(s.due(0x11, 31001));
  for (uint32_t n = 0; n < 40; n++) s.due(0x100 + n, 40000 + n);  // more boards than slots: the oldest make room
  CHECK(s.due(0x99, 50000));

  if (failures) {
    printf("%d clock test(s) failed\n", failures);
    return 1;
  }
  printf("clock ok\n");
  return 0;
}
