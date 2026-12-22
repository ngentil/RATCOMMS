#include <stdio.h>
#include "acks.h"
#include "packet.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

int main() {
  // Message round trips.
  uint8_t b[32];
  Message m, d;
  m.type = MSG_ACK; m.to = 0xA1B2C3D4; m.eventSeq = 513; m.channel = 3; m.value = 1; m.outputs = 0x0105;
  size_t n = encodeMessage(m, b, sizeof b);
  CHECK(n == 13 && decodeMessage(b, n, d));
  CHECK(d.type == MSG_ACK && d.to == 0xA1B2C3D4 && d.eventSeq == 513 && d.channel == 3 && d.value == 1 && d.outputs == 0x0105);
  CHECK(!decodeMessage(b, 10, d));
  CHECK(decodeMessage(b, 11, d) && d.rssi == 0);  // older firmware's ack: no signal or link
  m.rssi = -71; m.via = VIA_LORA;
  n = encodeMessage(m, b, sizeof b);
  CHECK(decodeMessage(b, n, d) && d.rssi == -71 && d.via == VIA_LORA);
  // Events: plain ones stay 7 bytes (older firmware reads them); test flags and age add 3.
  m = Message(); m.type = MSG_EVENT; m.eventSeq = 9; m.channel = 2; m.value = 1; m.inputs = 2;
  n = encodeMessage(m, b, sizeof b);
  CHECK(n == 7 && decodeMessage(b, n, d) && d.flags == 0 && d.age == 0);
  m.flags = EV_TEST | EV_DRY; m.age = 1500;
  n = encodeMessage(m, b, sizeof b);
  CHECK(n == 10 && decodeMessage(b, n, d) && d.flags == (EV_TEST | EV_DRY) && d.age == 1500 && d.channel == 2);
  CHECK(decodeMessage(b, 7, d) && d.flags == 0);  // read by older firmware: a normal event
  m = Message(); m.type = MSG_BLINK; m.to = 0x01020304; m.age = 3000;
  n = encodeMessage(m, b, sizeof b);
  CHECK(n == 7 && decodeMessage(b, n, d) && d.type == MSG_BLINK && d.to == 0x01020304 && d.age == 3000);
  m = Message(); m.type = MSG_HELLO; m.nonce = 0xDEADBEEF;
  n = encodeMessage(m, b, sizeof b);
  CHECK(n == 5 && decodeMessage(b, n, d) && d.type == MSG_HELLO && d.nonce == 0xDEADBEEF);
  m = Message(); m.type = MSG_HELLO_REPLY; m.to = 7; m.nonce = 99;
  n = encodeMessage(m, b, sizeof b);
  CHECK(n == 9 && decodeMessage(b, n, d) && d.type == MSG_HELLO_REPLY && d.to == 7 && d.nonce == 99);

  // Blink with an answer wanted, Bluetooth open, dropout told, check in fast.
  m = Message(); m.type = MSG_BLINK; m.to = 5; m.age = 30000; m.eventSeq = 77;
  n = encodeMessage(m, b, sizeof b);
  CHECK(n == 9 && decodeMessage(b, n, d) && d.age == 30000 && d.eventSeq == 77);
  CHECK(decodeMessage(b, 7, d) && d.eventSeq == 0);  // older firmware still blinks
  // Blink in the RX's own colour, with or without an answer wanted. Older firmware reads it as a plain blink.
  m = Message(); m.type = MSG_BLINK; m.to = 5; m.age = 30000; m.eventSeq = 78; m.hasRgb = true; m.rgb[0] = 200; m.rgb[1] = 10; m.rgb[2] = 99;
  n = encodeMessage(m, b, sizeof b);
  CHECK(n == 12 && decodeMessage(b, n, d) && d.eventSeq == 78 && d.hasRgb && d.rgb[0] == 200 && d.rgb[1] == 10 && d.rgb[2] == 99);
  CHECK(decodeMessage(b, 9, d) && d.eventSeq == 78 && !d.hasRgb);
  m.eventSeq = 0;
  n = encodeMessage(m, b, sizeof b);
  CHECK(n == 12 && decodeMessage(b, n, d) && d.eventSeq == 0 && d.hasRgb && d.rgb[2] == 99);
  m = Message(); m.type = MSG_BLE_OPEN; m.age = 3600;
  n = encodeMessage(m, b, sizeof b);
  CHECK(n == 7 && decodeMessage(b, n, d) && d.type == MSG_BLE_OPEN && d.to == 0 && d.age == 3600);
  m = Message(); m.type = MSG_DROP; m.to = 9; m.outMs = 123456; m.linkMs = 1600; m.eventSeq = 3;
  n = encodeMessage(m, b, sizeof b);
  CHECK(n == 13 && decodeMessage(b, n, d) && d.to == 9 && d.outMs == 123456 && d.linkMs == 1600 && d.eventSeq == 3);
  m = Message(); m.type = MSG_WATCH; m.age = 15;
  n = encodeMessage(m, b, sizeof b);
  CHECK(n == 3 && decodeMessage(b, n, d) && d.type == MSG_WATCH && d.age == 15);
  // Check-ins: the first 7 bytes are what older firmware reads.
  m = Message(); m.type = MSG_HEARTBEAT; m.inputs = 0x8001; m.uptime = 70000; m.ext = true; m.bleLeft = 522;
  m.flags = HB_LINKED | HB_FAST; m.linkMs = 900;
  n = encodeMessage(m, b, sizeof b);
  CHECK(n == 12 && decodeMessage(b, n, d) && d.ext && d.inputs == 0x8001 && d.uptime == 70000 && d.bleLeft == 522 &&
        d.flags == (HB_LINKED | HB_FAST) && d.linkMs == 900);
  CHECK(decodeMessage(b, 7, d) && !d.ext && d.inputs == 0x8001 && d.uptime == 70000);

  // Quick links: four close together, then spaced out, then given up after about two thirds of a second.
  {
    AckTracker q;
    uint16_t s; uint8_t c, val; uint32_t age; bool slow;
    q.add(5, 1, 1, 0, RESEND_QUICK, RESEND_QUICK_TRIES);
    uint32_t want[] = {30, 60, 90, 120, 210, 300, 390, 480, 570};
    int k = 0, slowN = 0;
    for (uint32_t now = 0; now < 2000; now++)
      if (q.due(now, s, c, val, age, slow)) {
        CHECK(k < 9 && now == want[k < 9 ? k : 0] && age == now);
        k++;
        slowN += slow;
      }
    CHECK(k == 9 && slowN == 2 && q.unanswered() == 1);
  }

  // ESP-NOW long range mode (0.31.0): the same nine tries, three times as far apart, and LoRa only now and then.
  {
    AckTracker q;
    uint16_t s; uint8_t c, val; uint32_t age; bool slow;
    q.add(6, 1, 1, 0, RESEND_LR, RESEND_QUICK_TRIES);
    uint32_t want[] = {90, 180, 270, 360, 630, 900, 1170, 1440, 1710};
    int k = 0, slowN = 0;
    for (uint32_t now = 0; now < 4000; now++)
      if (q.due(now, s, c, val, age, slow)) {
        CHECK(k < 9 && now == want[k < 9 ? k : 0]);
        k++;
        slowN += slow;
      }
    CHECK(k == 9 && slowN == 2);
    CHECK(resendSlowToo(RESEND_SLOW, 1) && !resendSlowToo(RESEND_LR, 1));
  }

  // Answered at once: never sent again.
  AckTracker t;
  uint16_t seq; uint8_t ch, v;
  t.add(10, 1, 1, 1000, 150, 3);
  CHECK(!t.due(1100, seq, ch, v));
  CHECK(t.onAck(10, 1, 1));
  CHECK(!t.onAck(10, 1, 1));  // already done
  CHECK(!t.due(5000, seq, ch, v));
  CHECK(t.acked() == 1 && t.unanswered() == 0);

  // No answer: three more sends, then given up.
  t.add(11, 2, 1, 2000, 150, 3);
  CHECK(!t.due(2149, seq, ch, v));
  { uint32_t age = 0; CHECK(t.due(2150, seq, ch, v, age) && seq == 11 && ch == 2 && v == 1 && age == 150); }
  CHECK(!t.due(2160, seq, ch, v));
  CHECK(t.due(2300, seq, ch, v));
  CHECK(t.due(2450, seq, ch, v));
  CHECK(!t.due(2600, seq, ch, v));  // fourth time: gives up
  CHECK(t.unanswered() == 1 && t.resends() == 3);

  // A wrong answer (other value) doesn't count; a newer event on the same input replaces the old one.
  t.add(12, 4, 1, 3000, 150, 3);
  CHECK(!t.onAck(12, 4, 0));
  t.add(13, 4, 0, 3050, 150, 3);
  CHECK(!t.onAck(12, 4, 1));
  CHECK(t.onAck(13, 4, 0));

  // Two RXs on the same input (item 6): once both are known, the press is sent again until both have answered.
  {
    AckTracker r;
    uint16_t s; uint8_t c, val;
    const uint32_t A = 0xA, B = 0xB;
    r.add(1, 5, 1, 0, 30, 9);
    CHECK(r.onAck(1, 5, 1, A));           // nobody known yet: the first answer settles it, A is learned
    CHECK(!r.due(1000, s, c, val));
    CHECK(!r.onAck(1, 5, 1, B));           // B was late: learned for next time
    CHECK(r.users(5) == 2 && r.users(6) == 0);
    r.add(2, 5, 0, 2000, 30, 9);
    CHECK(r.onAck(2, 5, 0, A));            // A answered, B hasn't: still waiting
    CHECK(r.due(2030, s, c, val) && s == 2);
    CHECK(!r.onAck(2, 5, 0, A));           // A again changes nothing
    CHECK(r.due(2060, s, c, val));
    CHECK(r.onAck(2, 5, 0, B));            // now both
    CHECK(!r.due(3000, s, c, val));
    CHECK(r.acked() == 2 && r.unanswered() == 0);
    // B stops answering input 5 (moved to another job): after three whole events it's no longer waited for.
    for (uint16_t k = 0; k < 3; k++) {
      uint32_t t0 = 10000 + k * 2000;
      r.add(10 + k, 5, k & 1, t0, 30, 9);
      CHECK(r.onAck(10 + k, 5, k & 1, A));
      int sends = 0;
      for (uint32_t now = t0; now < t0 + 1500; now++) sends += r.due(now, s, c, val);
      CHECK(sends == 9);
    }
    CHECK(r.users(5) == 1);
    r.add(20, 5, 1, 20000, 30, 9);
    CHECK(r.onAck(20, 5, 1, A));
    CHECK(!r.due(21000, s, c, val));
    // An RX that's gone from the group isn't waited for.
    CHECK(!r.onAck(20, 5, 1, B) && r.users(5) == 2);
    r.add(21, 5, 0, 22000, 30, 9);
    r.forget(B);
    CHECK(r.onAck(21, 5, 0, A) && !r.due(23000, s, c, val) && r.users(5) == 1);
  }

  // Live set.
  {  // one button working 16 RX boards (0.42.0): done only once every one has answered; boards on other inputs aren't waited for
    AckTracker t;
    for (uint32_t b = 1; b <= 16; b++) for (uint8_t ch = 1; ch <= 16; ch++) t.seed(b, ch);   // the most it can ever be
    CHECK(t.users(1) == 16 && t.users(16) == 16);
    t.add(500, 3, 1, 1000, RESEND_QUICK, RESEND_QUICK_TRIES);
    uint16_t seq; uint8_t ch, val;
    for (uint32_t b = 1; b <= 15; b++) CHECK(t.onAck(500, 3, 1, b));
    CHECK(t.acked() == 0 && t.due(1100, seq, ch, val) && seq == 500);   // one quiet: sent again
    CHECK(!t.onAck(500, 3, 1, 99));        // not one it waits for
    CHECK(t.onAck(500, 3, 1, 16) && t.acked() == 1);
    CHECK(!t.due(5000, seq, ch, val));
    AckTracker u;
    for (uint32_t b = 1; b <= 10; b++) u.seed(b, 1);
    u.seed(11, 2);
    u.add(1, 1, 1, 0, RESEND_QUICK, RESEND_QUICK_TRIES);
    for (uint32_t b = 1; b <= 10; b++) u.onAck(1, 1, 1, b);
    CHECK(u.acked() == 1);                 // board 11 only uses input 2: not waited for
    u.forget(10);
    CHECK(u.users(1) == 9);
  }
  LiveSet ls;
  ls.add(1); ls.add(2); ls.add(3); ls.drop(2);
  CHECK(ls.has(1) && !ls.has(2) && ls.has(3) && ls.count() == 2);
  ls.clear();
  CHECK(!ls.has(5));
  ls.add(5); ls.add(5);
  CHECK(ls.has(5) && ls.count() == 1);
  for (uint32_t i = 100; i < 120; i++) ls.add(i);
  CHECK(ls.count() == LiveSet::MAX && ls.has(119) && !ls.has(5));
  ls.clear();
  CHECK(!ls.has(119));

  printf(fails ? "acks: %d failures\n" : "acks: all passed\n", fails);
  return fails ? 1 : 0;
}
