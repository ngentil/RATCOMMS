// g++ -std=gnu++17 -Isrc test/test_wiegand.cpp src/wiegand.cpp -o /tmp/tw && /tmp/tw
#include <stdio.h>
#include <string.h>

#include "wiegand.h"

static int failures = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); failures++; } } while (0)

static uint64_t w26(uint32_t fc, uint32_t cn) {
  uint32_t data = ((fc & 0xFF) << 16) | (cn & 0xFFFF);
  int hi = __builtin_popcount(data >> 12), lo = __builtin_popcount(data & 0xFFF);
  uint64_t pe = hi % 2, po = (lo + 1) % 2;
  return (pe << 25) | ((uint64_t)data << 1) | po;
}

int main() {
  using namespace wg;
  Read r;
  CHECK(decode(w26(123, 45678), 26, r));
  CHECK(r.parityOk && r.facility == 123 && r.card == 45678 && r.dataBits == 24);
  CHECK(decode(w26(123, 45678) ^ 2, 26, r) && !r.parityOk);  // one bit flipped

  // 4-bit and 8-bit keys
  CHECK(decode(5, 4, r) && r.isKey && r.key == '5');
  CHECK(decode(0xF0 | 0x0 ? 0xF0 : 0, 8, r) && r.isKey && r.key == '0');
  CHECK(decode(0x4B, 8, r) && r.isKey && r.key == '#');  // 0100 1011
  CHECK(!decode(0x4C, 8, r));                             // bad complement

  // UID 04:A1:B2:C3 read by a 26-bit reader as the first 3 bytes, and in reverse order
  Card c;
  const uint8_t uid[] = {0x04, 0xA1, 0xB2, 0xC3, 0xD4, 0xE5, 0xF6};
  memcpy(c.uid, uid, 7);
  c.len = 7;
  decode(w26(0x04, 0xA1B2), 26, r);
  CHECK(matches(r, c));
  decode(w26(0xB2, 0xA104), 26, r);
  CHECK(matches(r, c));
  decode(w26(0xD4, 0xE5F6), 26, r);   // last 3 bytes
  CHECK(matches(r, c));
  decode(w26(0x11, 0x2233), 26, r);
  CHECK(!matches(r, c));

  // 34-bit: first 4 bytes little-endian
  uint32_t d32 = 0xC3B2A104;
  int hi = __builtin_popcount(d32 >> 16), lo = __builtin_popcount(d32 & 0xFFFF);
  uint64_t raw34 = ((uint64_t)(hi % 2) << 33) | ((uint64_t)d32 << 1) | ((lo + 1) % 2);
  CHECK(decode(raw34, 34, r) && r.parityOk && matches(r, c));

  // PIN entry
  Pin p;
  char out[16];
  CHECK(!p.key('1', 0, out, sizeof out));
  p.key('2', 10, out, sizeof out); p.key('3', 20, out, sizeof out); p.key('4', 30, out, sizeof out);
  CHECK(p.key('#', 40, out, sizeof out) && strcmp(out, "1234") == 0);
  p.key('9', 50, out, sizeof out);
  CHECK(p.key('#', 20000, out, sizeof out) == false);    // timed out, then '#' with nothing typed

  printf(failures ? "%d wiegand tests FAILED\n" : "all wiegand tests passed\n", failures);
  return failures ? 1 : 0;
}
