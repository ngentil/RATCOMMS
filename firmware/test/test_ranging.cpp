// Measuring the distance: the order of steps, odd readings, silent boards.
#include <stdio.h>
#include <string.h>
#include "ranging.h"
#include "longtest.h"
#include "packet.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

// Runs until it has something to do (or a second passes).
static RangeJob::Do next(RangeJob& j, uint32_t& t, uint32_t limit = 5000) {
  for (uint32_t e = t + limit; t != e; t += 2) {
    RangeJob::Do d = j.poll(t);
    if (d != RangeJob::DO_NOTHING || !j.busy()) return d;
  }
  return RangeJob::DO_NOTHING;
}

int main() {
  // A rough guess from signal strength: wide, further for weaker signals, nothing without a reading.
  {
    uint32_t lo, hi, lo2, hi2;
    CHECK(!rssiGuess(0, 14, true, lo, hi));
    CHECK(rssiGuess(-60, 14, true, lo, hi) && lo < hi && lo >= 100);
    CHECK(rssiGuess(-110, 14, true, lo2, hi2) && lo2 > lo && hi2 > hi && hi2 > 3 * lo2);
    CHECK(rssiGuess(-60, 20, false, lo, hi) && lo >= 100 && hi < 100000);   // ESP-NOW close by: well under a kilometre
    CHECK(rssiGuess(-140, 22, true, lo, hi) && hi <= 50000000u);
    CHECK(rssiGuess(10 - 20, 14, true, lo, hi) && lo == 100 && hi == 100);    // louder than it could be at 1 m: 1 m
  }

  const uint8_t mac[6] = {1, 2, 3, 4, 5, 6};
  const uint32_t two[2] = {0xA1, 0xB2};
  {
    RangeJob j;
    uint32_t t = 0xFFFFFE00u;  // the clock wraps round during it
    CHECK(!j.busy() && j.poll(t) == RangeJob::DO_NOTHING);
    j.start(two, 2, false, 100, t);
    CHECK(next(j, t) == RangeJob::DO_ASK && j.node() == 0xA1 && j.seq() == 100);
    j.onReady(0xB2, 100, mac, 1, t);   // not who we asked
    j.onReady(0xA1, 99, mac, 1, t);    // an old answer
    CHECK(next(j, t) == RangeJob::DO_ASK);
    j.onReady(0xA1, 100, mac, 6, t);
    CHECK(next(j, t) == RangeJob::DO_FIND && j.channel() == 6 && !memcmp(j.mac(), mac, 6));
    uint32_t cm[3] = {2100, 9000, 1900};
    for (uint32_t c : cm) { CHECK(next(j, t) == RangeJob::DO_TIME); j.onReport(true, c, t); }
    CHECK(next(j, t) == RangeJob::DO_NEXT && j.node() == 0xA1);
    CHECK(j.result(0).state == RangeResult::OK && j.result(0).cm == 2100 && j.result(0).n == 3 && j.result(0).spread == 7100);
    int asks = 0;
    RangeJob::Do d;
    while ((d = next(j, t)) == RangeJob::DO_ASK) asks++;  // the second one never answers
    CHECK(asks == 8 && d == RangeJob::DO_NEXT && j.node() == 0xB2 && j.result(1).state == RangeResult::SILENT);
    next(j, t);
    CHECK(!j.busy() && j.count() == 2);
  }
  {
    // Answers but can't be timed: gives up, no made-up number. A late report is ignored.
    RangeJob j;
    uint32_t t = 10;
    j.start(two, 1, false, 5, t);
    next(j, t);
    j.onReady(0xA1, 5, mac, 1, t);
    CHECK(next(j, t) == RangeJob::DO_FIND);
    int tries = 0, ends = 0;
    for (RangeJob::Do d; (d = next(j, t)) != RangeJob::DO_NEXT && tries < 20;) {
      if (d == RangeJob::DO_TIME) { tries++; if (tries < 4) j.onReport(false, 0, t); else if (tries == 4) j.onReport(true, 5000000, t); }
      if (d == RangeJob::DO_END) ends++;
    }
    CHECK(tries == 6 && ends == 2 && j.result(0).state == RangeResult::FAILED);
    next(j, t);
    j.onReport(true, 500, t);
    CHECK(!j.busy() && j.result(0).state == RangeResult::FAILED);
    // More to follow: one good reading is enough.
    j.start(two, 1, true, 6, t);
    next(j, t);
    j.onReady(0xA1, 6, mac, 1, t);
    next(j, t);
    CHECK(next(j, t) == RangeJob::DO_TIME);
    j.onReport(true, 0, t);  // right on top of it
    CHECK(next(j, t) == RangeJob::DO_NEXT && j.result(0).state == RangeResult::OK && j.result(0).cm == 0);
  }
  {
    Message m, r;
    uint8_t b[32];
    m.type = MSG_RANGE; m.to = 0xA1B2C3D4; m.eventSeq = 513; m.value = RANGE_READY; m.channel = 11; m.age = 12; memcpy(m.mac, mac, 6);
    size_t n = encodeMessage(m, b, sizeof b);
    CHECK(n == 16 && decodeMessage(b, n, r) && r.to == m.to && r.eventSeq == 513 && r.value == RANGE_READY && r.channel == 11 && r.age == 12 && !memcmp(r.mac, mac, 6));
    CHECK(!decodeMessage(b, 15, r));
    m = Message(); m.type = MSG_HEALTH; m.temp = -7; m.heapKb = 220; m.heapMinKb = 180; m.value = 9; m.boots = 300; m.flags = HL_PHONE | HL_FAULT; m.outputs = 0x8001; m.fw = 21 * 256;
    n = encodeMessage(m, b, sizeof b);
    CHECK(n == 14 && decodeMessage(b, n, r) && r.temp == -7 && r.heapKb == 220 && r.heapMinKb == 180 && r.value == 9 && r.boots == 300 && r.flags == 3 && r.outputs == 0x8001 && r.fw == 5376);
    CHECK(!encodeMessage(m, b, 13));
    LtEvent e; e.atMs = 0x01020304; e.val = 7; e.board = LT_SELF; e.kind = LTE_INPUT; e.a = 3; e.b = 1;
    ltPackEvent(e, b);
    CHECK(b[0] == 4 && b[3] == 1 && b[4] == 255 && b[5] == 3 && b[6] == 3 && b[7] == 1 && b[8] == 7);
    LtHealth h; h.minute = 1439; h.board = 2; h.temp = 61; h.heapKb = 8000; h.heapMinKb = 7000; h.uptime = 86400;
    ltPackHealth(h, b);
    CHECK(b[0] == 0x9F && b[1] == 5 && b[2] == 2 && b[3] == 61 && b[8] == 0x80 && b[9] == 0x51 && b[10] == 1);
  }
  printf(fails ? "%d FAILED\n" : "ranging: all passed\n", fails);
  return fails != 0;
}
