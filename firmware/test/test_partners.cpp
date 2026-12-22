// Dropouts and the long test's log.
#include <stdio.h>
#include "longtest.h"
#include "partners.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

static Message beat(uint32_t up, uint8_t flags, uint16_t link = 900) {
  Message m;
  m.type = MSG_HEARTBEAT; m.uptime = up; m.ext = true; m.flags = flags; m.linkMs = link; m.bleLeft = 300;
  return m;
}

int main() {
  const uint32_t A = 0xA1, B = 0xB2;
  Drop d;
  {
    Partners p;
    CHECK(!p.onBeat(A, beat(100, HB_LINKED), true, 1000, d));  // first time heard isn't a dropout
    CHECK(p.count() == 1 && p.at(0).bleLeft == 300);
    for (uint32_t t = 6000; t <= 31000; t += 5000) CHECK(!p.onBeat(A, beat(100 + t / 1000, HB_LINKED), true, t, d));
    // Two check-ins missed in a row: normal on a weak link, not a dropout.
    CHECK(!p.gone(p.at(0), 45000));
    CHECK(!p.onBeat(A, beat(146, HB_LINKED), true, 46000, d));
    // Signal lost for 40 s, never lost power.
    CHECK(p.gone(p.at(0), 62000));
    p.onOther(A, true, 70000);  // another message doesn't hide the gap
    CHECK(p.gone(p.at(0), 70000));
    CHECK(p.onBeat(A, beat(186, HB_LINKED), true, 86000, d) && d.node == A && d.outMs == 40000 && d.flags == 0 && d.linkMs == 0);
    CHECK(!p.onBeat(A, beat(191, HB_LINKED), true, 91000, d));
    // Lost power for 10 s: seen even though that's shorter than the usual limit.
    CHECK(!p.onBeat(A, beat(1, 0), true, 101000, d));  // up, but can't hear us yet: not back
    CHECK(p.onBeat(A, beat(1, HB_LINKED, 1600), true, 101500, d) && d.flags == DROP_REBOOT && d.outMs == 10500 && d.linkMs == 1600);
  }
  {
    // Checking in fast: gone after 1.5 s, and slowing down again isn't a dropout.
    Partners p;
    p.onBeat(A, beat(10, HB_LINKED | HB_FAST), true, 0, d);
    CHECK(!p.gone(p.at(0), 1500) && p.gone(p.at(0), 1501));
    CHECK(p.onBeat(A, beat(12, HB_LINKED | HB_FAST), true, 2500, d) && d.outMs == 2500 && d.flags == 0);
    p.onBeat(A, beat(13, HB_LINKED), true, 2750, d);
    CHECK(!p.gone(p.at(0), 7750));
    // Off for longer than it had been up: its clock is past where it was, still a power cut.
    CHECK(p.onBeat(A, beat(15, HB_LINKED, 700), true, 100000, d) && d.flags == DROP_REBOOT);
    // Only heard over long range: a minute between check-ins is normal.
    p.onBeat(B, beat(5, HB_LINKED), false, 100000, d);
    CHECK(!p.onBeat(B, beat(70, HB_LINKED), false, 165000, d));
    // Older firmware: no flags, still tracked.
    Message o; o.type = MSG_HEARTBEAT; o.uptime = 9;
    CHECK(!p.onBeat(0xC3, o, true, 165000, d) && p.count() == 3 && !p.at(2).ext);
  }
  {
    // Full table: the one silent longest makes room. Clock wrap-around is fine.
    Partners p;
    uint32_t t = 0xFFFFF000u;
    for (uint32_t i = 1; i <= 17; i++) p.onBeat(i, beat(50, HB_LINKED), true, t + i * 400, d);
    CHECK(p.count() == Partners::MAX);
    bool one = false, last = false;
    for (int i = 0; i < p.count(); i++) { one |= p.at(i).node == 1; last |= p.at(i).node == 17; }
    CHECK(!one && last);
  }
  {
    LtRow r, q;
    r.minute = 1439; r.rx = 7; r.got = 58; r.lost = 2; r.resent = 5; r.avgMs = 9; r.maxMs = 412; r.rssi = -86; r.back = -71; r.phone = true;
    uint8_t b[LT_ROW];
    ltPack(r, b);
    ltUnpack(b, q);
    CHECK(q.minute == 1439 && q.rx == 7 && q.got == 58 && q.lost == 2 && q.resent == 5 && q.avgMs == 9 && q.maxMs == 412 &&
          q.rssi == -86 && q.back == -71 && q.phone);
    LtMinute m;
    LtSum s;
    for (int i = 0; i < 57; i++) m.answer(8, false, -60, -62);
    m.answer(158, true, -64, 0);
    m.miss();
    LtRow c = m.close(3, 0, false, s);
    CHECK(c.got == 58 && c.lost == 1 && c.resent == 1 && c.avgMs == (57 * 8 + 158) / 58 && c.maxMs == 158 && c.rssi == -60 && c.back == -62);
    CHECK(m.empty() && s.worstLost == 1 && s.worstMin == 3);
    m.answer(8, false, 0, 0);
    c = m.close(4, 0, false, s);
    CHECK(c.rssi == 0 && s.worstMin == 3);
    m.close(5, 0, false, s);  // nothing sent: no divide by zero
  }
  {  // a board on its own: nobody heard yet, then heard, then gone
    Partners p;
    Drop d;
    CHECK(!p.anyUp(1000));
    p.onBeat(7, beat(50, HB_LINKED), true, 1000, d);
    CHECK(p.anyUp(1000 + Partners::GONE) && !p.anyUp(1001 + Partners::GONE));
    p.onBeat(8, beat(50, HB_LINKED), true, 20000, d);
    CHECK(p.anyUp(20500));  // one of the two is enough
  }
  {  // the "on air" flags are kept as sent, and an older board's check-in leaves them unset
    Partners p;
    Drop d;
    p.onBeat(7, beat(50, HB_LINKED | HB_AIR_KNOWN | HB_AIR), true, 1000, d);
    p.onBeat(8, beat(50, HB_LINKED), true, 1000, d);
    CHECK((p.at(0).flags & HB_AIR_KNOWN) && (p.at(0).flags & HB_AIR));
    CHECK(!(p.at(1).flags & HB_AIR_KNOWN));
    p.onBeat(7, beat(51, HB_LINKED | HB_AIR_KNOWN), true, 2000, d);  // went off air
    CHECK((p.at(0).flags & HB_AIR_KNOWN) && !(p.at(0).flags & HB_AIR));
  }
  {  // why it started again is kept with the dropout (0.40.0); older firmware leaves it 0
    Partners p;
    Drop d;
    p.onBeat(7, beat(500, HB_LINKED), true, 1000, d);
    Message m = beat(2, HB_LINKED);
    m.start = START_CRASH;
    CHECK(p.onBeat(7, m, true, 21000, d) && (d.flags & DROP_REBOOT) && d.why == START_CRASH);
    p.onBeat(8, beat(500, HB_LINKED), true, 1000, d);
    CHECK(p.onBeat(8, beat(2, HB_LINKED), true, 21000, d) && d.why == 0);
    m.uptime = 40;  // only the signal was lost: no reason
    CHECK(p.onBeat(7, m, true, 59000, d) && !(d.flags & DROP_REBOOT) && d.why == 0);
  }
  if (!fails) printf("partners ok\n");
  return fails ? 1 : 0;
}
