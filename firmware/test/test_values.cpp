// Host test for the 0.36.0 messages: sensor readings (MSG_VALUE), the time (MSG_TIME) and the second check-in
// flags byte, and that a check-in without it is byte for byte what older firmware sends.
// Build: g++ -std=c++17 -I../src test_values.cpp ../src/packet.cpp -lmbedcrypto -o t && ./t
#include <stdio.h>
#include <string.h>

#include "packet.h"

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
  uint8_t pt[MAX_PAYLOAD];
  // A check-in with no second flags byte is the old 12 bytes.
  Message hb;
  hb.type = MSG_HEARTBEAT;
  hb.inputs = 0x8001;
  hb.uptime = 77;
  hb.ext = true;
  hb.flags = HB_LINKED;
  CHECK(encodeMessage(hb, pt, sizeof pt) == 12);
  Message d;
  CHECK(decodeMessage(pt, 12, d) && d.flags2 == 0);
  hb.flags2 = HB2_KNOWN | HB2_TIME;
  size_t n = encodeMessage(hb, pt, sizeof pt);
  CHECK(n == 13);
  CHECK(decodeMessage(pt, n, d) && d.inputs == 0x8001 && d.flags == HB_LINKED && d.flags2 == (HB2_KNOWN | HB2_TIME) && d.start == 0);
  hb.start = START_CRASH;  // 0.40.0: why it last started
  n = encodeMessage(hb, pt, sizeof pt);
  CHECK(n == 14 && decodeMessage(pt, n, d) && d.start == START_CRASH && d.flags2 == hb.flags2);
  CHECK(encodeMessage(hb, pt, 13) == 0);

  // Readings, negative ones too.
  Message v;
  v.type = MSG_VALUE;
  v.nVal = 3;
  v.valCh[0] = 17; v.val[0] = 2000;
  v.valCh[1] = 18; v.val[1] = -1234;
  v.valCh[2] = 48; v.val[2] = 2000000000;
  n = encodeMessage(v, pt, sizeof pt);
  CHECK(n == 17);
  CHECK(decodeMessage(pt, n, d) && d.type == MSG_VALUE && d.nVal == 3);
  CHECK(d.valCh[0] == 17 && d.val[0] == 2000 && d.valCh[1] == 18 && d.val[1] == -1234 && d.valCh[2] == 48 && d.val[2] == 2000000000);
  CHECK(!decodeMessage(pt, n - 1, d));  // cut short: refused
  v.nVal = MAX_VALUES + 1;
  CHECK(encodeMessage(v, pt, sizeof pt) == 0);

  // The time.
  Message t;
  t.type = MSG_TIME;
  t.to = 0x12345678;
  t.local = 220000000;
  t.age = 40;
  n = encodeMessage(t, pt, sizeof pt);
  CHECK(n == 11);
  CHECK(decodeMessage(pt, n, d) && d.type == MSG_TIME && d.to == 0x12345678 && d.local == 220000000 && d.age == 40);
  CHECK(!decodeMessage(pt, 10, d));

  if (failures) {
    printf("%d value/time message test(s) failed\n", failures);
    return 1;
  }
  printf("value and time messages ok\n");
  return 0;
}
