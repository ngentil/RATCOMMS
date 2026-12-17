#include "longtest.h"

namespace ratcomms {

static void p16(uint8_t* p, uint16_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }
static uint16_t g16(const uint8_t* p) { return (uint16_t)(p[0] | (p[1] << 8)); }
static void p32(uint8_t* p, uint32_t v) { for (int i = 0; i < 4; i++) p[i] = (uint8_t)(v >> (8 * i)); }

void ltPack(const LtRow& r, uint8_t o[LT_ROW]) {
  p16(o, r.minute);
  o[2] = (uint8_t)((r.rx & 0x0F) | (r.phone ? 0x80 : 0));
  o[3] = r.got;
  o[4] = r.lost;
  o[5] = r.resent;
  p16(o + 6, r.avgMs);
  p16(o + 8, r.maxMs);
  o[10] = (uint8_t)r.rssi;
  o[11] = (uint8_t)r.back;
}

void ltUnpack(const uint8_t i[LT_ROW], LtRow& r) {
  r.minute = g16(i);
  r.rx = i[2] & 0x0F;
  r.phone = (i[2] & 0x80) != 0;
  r.got = i[3];
  r.lost = i[4];
  r.resent = i[5];
  r.avgMs = g16(i + 6);
  r.maxMs = g16(i + 8);
  r.rssi = (int8_t)i[10];
  r.back = (int8_t)i[11];
}

void ltPackGap(const LtGap& g, uint8_t o[LT_GAP]) {
  p32(o, g.startMs);
  p32(o + 4, g.lenMs);
  p16(o + 8, g.linkMs);
  o[10] = g.rx;
  o[11] = g.flags;
}

void ltPackHealth(const LtHealth& h, uint8_t o[LT_HEALTH]) {
  p16(o, h.minute);
  o[2] = h.board;
  o[3] = (uint8_t)h.temp;
  p16(o + 4, h.heapKb);
  p16(o + 6, h.heapMinKb);
  p32(o + 8, h.uptime);
}

void ltPackEvent(const LtEvent& e, uint8_t o[LT_EVENT]) {
  p32(o, e.atMs);
  o[4] = e.board;
  o[5] = e.kind;
  o[6] = e.a;
  o[7] = e.b;
  p32(o + 8, e.val);
}

void LtMinute::answer(uint16_t ms, bool again, int8_t rssiDbm, int8_t backDbm) {
  if (got < 255) got++;
  if (again && resent < 255) resent++;
  sumMs += ms;
  if (ms > maxMs) maxMs = ms;
  if (rssiDbm && nRssi < 255) { rssi += rssiDbm; nRssi++; }
  if (backDbm && nBack < 255) { back += backDbm; nBack++; }
}

LtRow LtMinute::close(uint16_t minute, uint8_t rx, bool phone, LtSum& s) {
  LtRow r;
  r.minute = minute;
  r.rx = rx;
  r.phone = phone;
  r.got = got;
  r.lost = lost;
  r.resent = resent;
  r.avgMs = got ? (uint16_t)(sumMs / got) : 0;
  r.maxMs = maxMs;
  r.rssi = nRssi ? (int8_t)(rssi / nRssi) : 0;
  r.back = nBack ? (int8_t)(back / nBack) : 0;
  if (lost > s.worstLost || (lost == s.worstLost && resent > s.worstResent)) {
    s.worstLost = lost;
    s.worstResent = resent;
    s.worstMin = minute;
  }
  *this = LtMinute();
  return r;
}

}  // namespace ratcomms
