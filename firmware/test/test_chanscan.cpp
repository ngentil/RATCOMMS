#include <stdio.h>
#include <string.h>
#include "chanscan.h"
#include "packet.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

struct Sim {
  ChanScan s;
  uint8_t tuned, home;
  uint32_t now = 1000, awaySince = 0, longestAway = 0, shortestHome = 99999, homeSince = 0;
  Sim(uint8_t h) : tuned(h), home(h) { s.start(h, now); homeSince = now; }
  void tune(uint8_t c) {
    if (c != home && tuned == home) { awaySince = now; if (now - homeSince < shortestHome) shortestHome = now - homeSince; }
    if (c == home && tuned != home) { homeSince = now; if (now - awaySince > longestAway) longestAway = now - awaySince; }
    tuned = c;
  }
  void step() { uint8_t c = s.poll(now); if (c) tune(c); }
};
static const uint8_t A[6] = {1}, B[6] = {2}, C[6] = {3};

int main() {
  {  // started by a command a few ms after the main loop read its clock: it must not give up at once (bench, 22 Dec 2026)
    ChanScan s;
    s.start(6, 1010);
    s.poll(1000);
    CHECK(s.running());
    s.poll(1010 + ChanScan::HOME_MS);
    CHECK(s.running() && s.measuring());
    const uint32_t p[1] = {7};
    ChanAsk a;
    uint32_t to = 0;
    a.start(1, p, 1);
    a.selfDone(true, 1010);
    a.due(1000, to);
    CHECK(a.running() && a.state(0) == ChanAsk::CHECKING);
  }
  {  // a whole check: every channel heard, never away for long, and home again at the end
    Sim m(6);
    int seen[14] = {};
    while (m.s.running() && m.now < 60000) {
      m.now += 2;
      m.step();
      uint8_t on = m.s.measuring();
      if (on) {
        CHECK(on == m.tuned);
        seen[on]++;
        if (on >= 1 && on <= 5) m.s.onNetwork(A, 3, -45);          // a strong router on 3, heard on its neighbours too
        if (on == 11 && m.now % 100 < 2) m.s.onNetwork(B, 0, -88);  // a weak one that doesn't say its channel
        if (on == 8) m.s.onAir(1000);                               // half the air taken on 8
      }
    }
    CHECK(m.s.state() == ChanScan::DONE && m.s.percent() == 100 && m.tuned == 6);
    CHECK(m.longestAway <= ChanScan::BURST_MS + 2 && m.shortestHome >= ChanScan::HOME_MS);
    for (int c = 1; c <= 13; c++) CHECK(seen[c] > 0);
    CHECK(m.now < 15000);
    CHECK(m.s.networks(3) == 1 && m.s.networks(1) == 0 && m.s.networks(4) == 0);  // counted where it is, once
    CHECK(m.s.busy(3) == 15 && m.s.busy(2) == 11 && m.s.busy(5) == 7 && m.s.busy(7) == 1 && m.s.busy(13) <= 1);
    CHECK(m.s.busy(8) >= 45 && m.s.busy(8) <= 52);
    CHECK(m.s.networks(11) <= 1 && m.s.busy(11) <= 2);
  }
  {  // a switch in the middle: straight home, over
    Sim m(1);
    while (!m.s.away()) { m.now += 2; m.step(); }
    CHECK(m.s.stop(m.now) && !m.s.away() && m.s.state() == ChanScan::STOPPED);
    CHECK(m.s.poll(m.now + 500) == 0 && !m.s.stop(m.now));
    m.s.onNetwork(A, 1, -40);
    CHECK(m.s.networks(1) == 0);  // nothing counted when it isn't listening
  }
  {  // a message has to go out: home first, then the check carries on and still finishes
    Sim m(1);
    int pulls = 0;
    while (m.s.running() && m.now < 90000) {
      m.now += 2;
      m.step();
      if (m.s.away() && m.now % 500 < 2) { CHECK(m.s.pullHome(m.now)); m.tune(1); pulls++; CHECK(!m.s.away()); }
    }
    CHECK(pulls > 0 && m.s.state() == ChanScan::DONE);
    CHECK(!m.s.pullHome(m.now));
  }
  {  // pulled home every time: gives up instead of running for ever
    Sim m(1);
    while (m.s.running() && m.now < 90000) { m.now += 2; m.step(); if (m.s.away()) { m.s.pullHome(m.now); m.tune(1); } }
    CHECK(m.s.state() == ChanScan::STOPPED && m.now < 45000);
  }
  {  // more networks than it can hold: the strong ones stay
    ChanScan s;
    s.start(1, 0);
    s.poll(ChanScan::HOME_MS);
    CHECK(s.measuring() == 1);
    for (int i = 0; i < ChanScan::MAX_NETS; i++) { uint8_t id[6] = {9, (uint8_t)i}; s.onNetwork(id, 1, -90); }
    s.onNetwork(C, 1, -40);
    CHECK(s.networks(1) == ChanScan::MAX_NETS && s.busy(1) <= 100);
  }
  CHECK(frameUs(125, 10, true) == 1192 && frameUs(1500, 540, false) == 28 + 222 && frameUs(10, 0, true) == 272);
  {  // the partners, one at a time; one never answers, one is busy, a late answer from another ask is ignored
    ChanAsk q;
    uint32_t p[3] = {7, 8, 9}, node = 0;
    uint8_t busy[13], nets[13];
    for (int i = 0; i < 13; i++) { busy[i] = i * 5; nets[i] = i; }
    q.start(42, p, 3);
    CHECK(q.running() && !q.due(1000, node));  // its own check first
    q.selfDone(true, 10000);
    CHECK(q.due(10000, node) && node == 7 && q.state(0) == ChanAsk::CHECKING && q.state(1) == ChanAsk::WAITING);
    CHECK(!q.due(10100, node) && q.due(10700, node) && node == 7);
    q.answer(8, 42, CH_RESULT, busy, nets, 10800);   // not its turn
    q.answer(7, 41, CH_RESULT, busy, nets, 10800);   // an old one
    CHECK(q.state(0) == ChanAsk::CHECKING && q.state(1) == ChanAsk::WAITING);
    for (uint32_t t = 11000; t < 21000; t += 700) { q.due(t, node); q.answer(7, 42, CH_WORKING, nullptr, nullptr, t); }
    CHECK(q.state(0) == ChanAsk::CHECKING);          // still working: no time-out
    q.answer(7, 42, CH_RESULT, busy, nets, 21000);
    CHECK(q.state(0) == ChanAsk::DONE && q.busy(0, 3) == 10 && q.networks(0, 13) == 12);
    for (uint32_t t = 21000; t <= 26100; t += 100) q.due(t, node);
    CHECK(q.state(1) == ChanAsk::UNHEARD && q.state(2) == ChanAsk::CHECKING && node == 9);
    q.answer(9, 42, CH_BUSY, nullptr, nullptr, 26200);
    CHECK(q.state(2) == ChanAsk::BUSY && !q.running() && !q.due(30000, node));
    q.start(43, p, 2);
    q.selfDone(false, 1000);                          // a switch stopped its own check: nobody else is asked
    CHECK(!q.running() && q.state(0) == ChanAsk::WAITING);
    q.start(44, p, 2);
    q.selfDone(true, 1000);
    CHECK(q.stop() == 7 && !q.running() && q.state(0) == ChanAsk::STOPPED && q.stop() == 0);
    q.start(45, p, 0);
    q.selfDone(true, 1000);                           // on its own: done
    CHECK(!q.running());
  }
  {  // the message
    Message m, d;
    uint8_t b[200];
    m.type = MSG_CHSCAN; m.to = 0x11223344; m.eventSeq = 9; m.value = CH_ASK;
    size_t n = encodeMessage(m, b, sizeof b);
    CHECK(n == 8 && decodeMessage(b, n, d) && d.to == m.to && d.eventSeq == 9 && d.value == CH_ASK);
    m.value = CH_RESULT;
    for (int i = 0; i < 13; i++) { m.chBusy[i] = i + 1; m.chNets[i] = 20 + i; }
    n = encodeMessage(m, b, sizeof b);
    CHECK(n == 34 && decodeMessage(b, n, d) && !memcmp(d.chBusy, m.chBusy, 13) && !memcmp(d.chNets, m.chNets, 13));
    CHECK(!decodeMessage(b, 33, d));
    b[7] = 6;
    CHECK(!decodeMessage(b, n, d));
  }
  if (!fails) printf("channel check: all passed\n");
  return fails ? 1 : 0;
}
