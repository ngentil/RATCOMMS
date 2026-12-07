#include "wiegand.h"

#include <string.h>

namespace wg {

static int ones(uint64_t v) {
  int n = 0;
  while (v) { n += v & 1; v >>= 1; }
  return n;
}

bool decode(uint64_t raw, uint8_t bits, Read& r) {
  r = Read();
  if (bits < 4 || bits > 64) return false;
  r.bits = bits;
  r.raw = raw;
  if (bits == 4 || bits == 8) {
    uint8_t v = raw & 0x0F;
    if (bits == 8 && (((raw >> 4) & 0x0F) ^ 0x0F) != v) return false;  // high nibble = complement
    r.isKey = true;
    r.parityOk = true;
    r.key = v <= 9 ? (char)('0' + v) : v == 10 ? '*' : v == 11 ? '#' : '?';
    return true;
  }
  if (bits == 26 || bits == 34) {
    int half = (bits - 2) / 2;                          // 12 or 16 data bits per parity half
    uint64_t data = (raw >> 1) & ((1ULL << (bits - 2)) - 1);
    uint64_t hi = data >> half, lo = data & ((1ULL << half) - 1);
    bool pe = (raw >> (bits - 1)) & 1, po = raw & 1;
    r.parityOk = ((ones(hi) + pe) % 2 == 0) && ((ones(lo) + po) % 2 == 1);
    r.data = data;
    r.dataBits = bits - 2;
    if (bits == 26) { r.facility = (data >> 16) & 0xFF; r.card = data & 0xFFFF; }
    else { r.facility = (data >> 16) & 0xFFFF; r.card = data & 0xFFFF; }
    return true;
  }
  r.data = raw;
  r.dataBits = bits;
  r.parityOk = true;  // unknown format: nothing to check
  return true;
}

static uint64_t bytesBE(const uint8_t* b, int n) {
  uint64_t v = 0;
  for (int i = 0; i < n; i++) v = (v << 8) | b[i];
  return v;
}
static uint64_t bytesLE(const uint8_t* b, int n) {
  uint64_t v = 0;
  for (int i = n - 1; i >= 0; i--) v = (v << 8) | b[i];
  return v;
}

bool matches(const Read& r, const Card& c) {
  if (r.isKey || c.len == 0 || !r.parityOk) return false;
  int k = r.dataBits / 8;
  if (k < 3 || r.dataBits % 8 != 0 || k > 8) {
    // odd sizes: compare the low bits against the whole UID
    uint64_t mask = r.dataBits >= 64 ? ~0ULL : ((1ULL << r.dataBits) - 1);
    return (bytesBE(c.uid, c.len > 8 ? 8 : c.len) & mask) == (r.data & mask);
  }
  if (k > c.len) return false;
  const uint8_t* first = c.uid;
  const uint8_t* last = c.uid + (c.len - k);
  return r.data == bytesBE(first, k) || r.data == bytesLE(first, k) || r.data == bytesBE(last, k) ||
         r.data == bytesLE(last, k);
}

bool Pin::key(char k, uint32_t now, char* out, size_t outCap) {
  if (n && now - lastMs > 10000) n = 0;  // forgotten half-typed code
  lastMs = now;
  if (k == '*') { n = 0; return false; }
  if (k == '#') {
    if (!n) return false;
    size_t m = n < outCap - 1 ? n : outCap - 1;
    memcpy(out, buf, m);
    out[m] = 0;
    n = 0;
    return true;
  }
  if (k >= '0' && k <= '9' && n < sizeof buf - 1) buf[n++] = k;
  return false;
}

}  // namespace wg
