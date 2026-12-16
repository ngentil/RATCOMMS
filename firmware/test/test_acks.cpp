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
  CHECK(n == 11 && decodeMessage(b, n, d));
  CHECK(d.type == MSG_ACK && d.to == 0xA1B2C3D4 && d.eventSeq == 513 && d.channel == 3 && d.value == 1 && d.outputs == 0x0105);
  CHECK(!decodeMessage(b, 10, d));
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
  CHECK(t.due(2150, seq, ch, v) && seq == 11 && ch == 2 && v == 1);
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
