// Whole-group radio changes and finding the group again (0.34.0).
#include <stdio.h>
#include "radio.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

int main() {
  {  // two partners: copies until both answer, both answered -> switch at the moment
    RadioJob j;
    uint32_t ex[] = {0xA, 0xB, 0xA, 0};
    j.start(77, 6, RADIO_LR_KEEP, ex, 4, 1000);
    CHECK(j.count() == 2 && j.state() == RadioJob::ASKING && j.leftMs(1000) == RadioJob::LEAD_MS);
    bool q, s, done;
    j.due(1000, q, s);
    CHECK(q && s);
    j.due(1100, q, s);
    CHECK(!q && !s);
    j.due(1300, q, s);
    CHECK(q && !s);
    j.acked(0xA, 76);  // wrong ask
    CHECK(j.answers() == 0);
    j.acked(0xA, 77);
    j.acked(0xC, 77);  // not asked: ignored
    CHECK(j.answers() == 1);
    j.acked(0xB, 77);
    j.due(5000, q, s);
    CHECK(!q && !s);   // everyone has it
    CHECK(!j.finish(8999, done) && !done);
    CHECK(j.finish(9000, done) && done && j.state() == RadioJob::SWITCHED);
    CHECK(!j.finish(9500, done) && !done);  // only once
  }
  {  // nobody answers: nothing changes on this board
    RadioJob j;
    uint32_t ex[] = {0xA};
    j.start(5, 3, 1, ex, 1, 0);
    bool q, s, done;
    for (uint32_t t = 0; t < RadioJob::LEAD_MS - RadioJob::LAST_ASK_MS; t += 100) j.due(t, q, s);
    j.due(RadioJob::LEAD_MS - 1000, q, s);
    CHECK(!q && !s);  // quiet at the end, so a late answer can still come back
    CHECK(!j.finish(RadioJob::LEAD_MS, done) && done && j.state() == RadioJob::CANCELLED);
  }
  {  // one of two answers: it goes ahead (the other finds the group)
    RadioJob j;
    uint32_t ex[] = {0xA, 0xB};
    j.start(9, 11, RADIO_LR_KEEP, ex, 2, 0);
    j.acked(0xB, 9);
    bool done;
    CHECK(j.finish(RadioJob::LEAD_MS, done) && j.state() == RadioJob::SWITCHED && j.answers() == 1);
  }
  {  // no partner heard at all: it still switches (they find it later)
    RadioJob j;
    j.start(1, 4, RADIO_LR_KEEP, nullptr, 0, 0);
    bool q, s, done;
    j.due(0, q, s);
    CHECK(q && s);  // still asks, someone may be there
    CHECK(j.finish(RadioJob::LEAD_MS + 5, done) && j.state() == RadioJob::SWITCHED);
  }
  {  // told: taken once, applied once, at its moment
    RadioWait w;
    uint8_t ch, lr;
    CHECK(w.take(0xA, 3, 6, 1, 7000, 100));
    CHECK(!w.take(0xA, 3, 6, 1, 6700, 400));  // a copy
    CHECK(!w.due(7099, ch, lr));
    CHECK(w.due(7100, ch, lr) && ch == 6 && lr == 1);
    CHECK(!w.due(7200, ch, lr));
    CHECK(!w.take(0xA, 3, 6, 1, 100, 7300));  // a late copy after the switch: not again
    CHECK(w.take(0xA, 4, 2, RADIO_LR_KEEP, 100, 8000));  // a new ask
    CHECK(w.due(8100, ch, lr) && ch == 2 && lr == RADIO_LR_KEEP);
  }
  {  // known partners: missing after 45 s without a word on its own channel (from power-up too)
    QuickPartners q;
    uint32_t saved[] = {0xA, 0xB, 0xA, 0};
    q.load(saved, 4);
    CHECK(q.count() == 2 && q.has(0xA) && !q.has(0));
    CHECK(!q.anyMissing(44999) && q.anyMissing(45000));  // after a power-up, never heard yet
    CHECK(!q.heard(0xA, 1000) && !q.heard(0xB, 2000));
    CHECK(!q.anyMissing(46000) && q.heardNow(46000) == 2);
    CHECK(q.anyMissing(46500) && q.heardNow(46500) == 1);
    CHECK(q.heard(0xC, 50000) && q.count() == 3);   // new partner: save the list
    CHECK(q.drop(0xA) && !q.has(0xA) && q.count() == 2 && !q.drop(0xA));
    QuickPartners f;
    for (uint32_t n = 1; n <= QuickPartners::MAX; n++) f.heard(n, n * 1000);
    CHECK(f.heard(99, 100000) && f.count() == QuickPartners::MAX && f.has(99) && !f.has(1));  // full: the oldest makes room
  }
  {  // missing a partner for 45 s: every other channel, then back home and wait longer
    ChannelSearch c;
    ChannelSearch::Step s = c.poll(1000, true, 6, false, 1);
    CHECK(!s.tune);
    s = c.poll(45999, true, 6, true, 1);
    CHECK(!s.tune && !c.searching());   // missing since 1000: not 45 s yet
    s = c.poll(46000, true, 6, true, 1);
    CHECK(s.tune == 1 && s.hello && c.searching());
    s = c.poll(46100, true, 6, true, 1);
    CHECK(!s.tune);
    uint32_t t = 46000;
    int seen = 1;
    bool order = true;
    for (;;) {
      t += ChannelSearch::DWELL_MS;
      s = c.poll(t, true, 6, true, 1);
      if (s.ended) break;
      order &= s.hello && s.tune != 6;
      seen++;
    }
    CHECK(order && seen == 12 && s.tune == 6 && !s.moved && !c.searching());
    s = c.poll(t + 60000, true, 6, true, 1);
    CHECK(!s.tune);   // next look is 2 minutes after the last one ended
    s = c.poll(t + 120000, true, 6, true, 1);
    CHECK(s.tune == 1 && c.searching() && c.looks() == 2);
  }
  {  // alone at home, one partner answers on channel 11: moves there, and starts again from the short wait
    ChannelSearch c;
    uint32_t t = 45000;
    ChannelSearch::Step s = c.poll(t, true, 1, true, 0);
    while (c.channel() != 11) { t += ChannelSearch::DWELL_MS; s = c.poll(t, true, 1, true, 0); }
    c.heard(0xA, 10);   // a late frame from the channel before: not this one
    s = c.poll(t + 60, true, 1, true, 0);
    CHECK(c.searching() && !s.ended);
    c.heard(0xA, 11);
    s = c.poll(t + 100, true, 1, true, 0);
    CHECK(!s.ended);   // listens for the whole dwell first
    s = c.poll(t + ChannelSearch::DWELL_MS, true, 1, true, 0);
    CHECK(s.ended && s.tune == 11 && s.moved == 11 && c.moves() == 1 && c.lastMove() == 11);
    CHECK(!c.poll(t + 1000, true, 11, false, 1).tune);
  }
  {  // two boards left behind together hear each other at home (1); the rest of the group answers with 2 on channel 6
    ChannelSearch c;
    c.poll(45000, true, 1, true, 1);
    uint32_t t = 45000;
    while (c.channel() != 3) { t += ChannelSearch::DWELL_MS; c.poll(t, true, 1, true, 1); }
    c.heard(0xB, 3);   // the other straggler, searching in step: one isn't more than one
    t += ChannelSearch::DWELL_MS;
    ChannelSearch::Step s = c.poll(t, true, 1, true, 1);
    CHECK(!s.ended && c.channel() == 4);
    while (c.channel() != 6) { t += ChannelSearch::DWELL_MS; c.poll(t, true, 1, true, 1); }
    c.heard(0xA, 6);
    c.heard(0xC, 6);
    c.heard(0xA, 6);   // the same board twice counts once
    s = c.poll(t + ChannelSearch::DWELL_MS, true, 1, true, 1);
    CHECK(s.moved == 6);
  }
  {  // the bigger part of the group never follows a straggler: hears 1 at home, finds 1 elsewhere: stays
    ChannelSearch c;
    uint32_t t = 45000;
    c.poll(t, true, 6, true, 1);
    while (c.channel() != 1) { t += ChannelSearch::DWELL_MS; c.poll(t, true, 6, true, 1); }
    c.heard(0xD, 1);
    ChannelSearch::Step s;
    do { t += ChannelSearch::DWELL_MS; s = c.poll(t, true, 6, true, 1); } while (!s.ended);
    CHECK(!s.moved && s.tune == 6);
  }
  {  // not allowed (a link test running) ends a look at once, back home; never starts while not allowed
    ChannelSearch c;
    CHECK(c.poll(45000, true, 1, true, 0).tune == 2);
    ChannelSearch::Step s = c.poll(45100, false, 1, true, 0);
    CHECK(s.ended && s.tune == 1 && !s.moved);
    CHECK(!c.poll(500000, false, 1, true, 0).tune);
  }
  if (fails) { printf("%d failed\n", fails); return 1; }
  printf("radio: all passed\n");
  return 0;
}
