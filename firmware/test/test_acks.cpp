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

  // Live set.
  LiveSet ls;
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
