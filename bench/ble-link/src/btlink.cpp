#include "btlink.h"
#include <string.h>

namespace btlink {

static void put16(uint8_t* p, uint16_t v) { p[0] = v; p[1] = v >> 8; }
static void put32(uint8_t* p, uint32_t v) { for (int i = 0; i < 4; i++) p[i] = v >> (8 * i); }
static uint16_t get16(const uint8_t* p) { return p[0] | (p[1] << 8); }
static uint32_t get32(const uint8_t* p) { return p[0] | (p[1] << 8) | (p[2] << 16) | ((uint32_t)p[3] << 24); }

size_t encodeMsg(const Msg& m, uint8_t* out, size_t cap, size_t padTo) {
  size_t n = padTo < MSG_LEN ? MSG_LEN : padTo;
  if (cap < n) return 0;
  out[0] = 'B';
  out[1] = m.kind;
  put16(out + 2, m.seq);
  put32(out + 4, m.from);
  put32(out + 8, m.sentMs);
  out[12] = (uint8_t)m.heard;
  out[13] = (uint8_t)(n > 255 ? 255 : n);
  for (size_t i = MSG_LEN; i < n; i++) out[i] = (uint8_t)(i * 37 + m.seq);  // filler, so the size is real
  return n;
}

bool decodeMsg(const uint8_t* in, size_t len, Msg& m) {
  if (len < MSG_LEN || in[0] != 'B' || (in[1] != KIND_PING && in[1] != KIND_PONG)) return false;
  m.kind = in[1];
  m.seq = get16(in + 2);
  m.from = get32(in + 4);
  m.sentMs = get32(in + 8);
  m.heard = (int8_t)in[12];
  return true;
}

size_t wrapAd(const uint8_t* frame, size_t n, uint8_t* out, size_t cap) {
  size_t total = 2 + 2 + 2 + n;  // length, type, company, tag, frame
  if (n + 5 > 255 || total > cap) return 0;
  out[0] = (uint8_t)(n + 5);
  out[1] = 0xFF;  // manufacturer specific data
  put16(out + 2, COMPANY);
  out[4] = TAG0;
  out[5] = TAG1;
  memcpy(out + 6, frame, n);
  return total;
}

const uint8_t* unwrapAd(const uint8_t* ad, size_t n, size_t& frameLen) {
  size_t i = 0;
  while (i + 1 < n) {
    size_t l = ad[i];
    if (!l || i + 1 + l > n) return nullptr;
    if (ad[i + 1] == 0xFF && l >= 5 && get16(ad + i + 2) == COMPANY && ad[i + 4] == TAG0 && ad[i + 5] == TAG1) {
      frameLen = l - 5;
      return ad + i + 6;
    }
    i += 1 + l;
  }
  return nullptr;
}

bool Joiner::add(const uint8_t addr[6], uint8_t sid, uint8_t status, const uint8_t* data, size_t len, uint32_t nowMs,
                 const uint8_t*& out, size_t& outLen) {
  Slot* s = nullptr;
  for (Slot& x : s_)
    if (x.used && x.sid == sid && !memcmp(x.addr, addr, 6)) s = &x;
  if (!s) {  // a new one, or the oldest
    s = &s_[0];
    for (Slot& x : s_) {
      if (!x.used) { s = &x; break; }
      if ((int32_t)(x.at - s->at) < 0) s = &x;
    }
    s->used = true;
    memcpy(s->addr, addr, 6);
    s->sid = sid;
    s->n = 0;
  }
  if (s->n && nowMs - s->at > 100) s->n = 0;  // leftovers from an advert that never finished
  s->at = nowMs;
  if (status == TRUNCATED || s->n + len > CAP) {
    s->n = 0;
    return false;
  }
  memcpy(s->buf + s->n, data, len);
  s->n += len;
  if (status == INCOMPLETE) return false;
  out = s->buf;
  outLen = s->n;
  s->n = 0;
  return true;
}

void Stats::answer(uint32_t ms, int8_t here, int8_t there) {
  if (!answered || ms < minMs) minMs = ms;
  if (ms > maxMs) maxMs = ms;
  sumMs += ms;
  answered++;
  if (here && (!weakestHere || here < weakestHere)) weakestHere = here;
  if (there && (!weakestThere || there < weakestThere)) weakestThere = there;
}

void Waiting::sent(uint16_t seq, uint32_t nowMs) {
  W* slot = &w_[0];
  for (W& x : w_) {
    if (!x.used) { slot = &x; break; }
    if ((int32_t)(x.at - slot->at) < 0) slot = &x;
  }
  slot->used = true;
  slot->seq = seq;
  slot->at = nowMs;
}

bool Waiting::pong(uint16_t seq, uint32_t nowMs, uint32_t& rttMs) {
  for (W& x : w_)
    if (x.used && x.seq == seq) {
      x.used = false;
      rttMs = nowMs - x.at;
      return true;
    }
  return false;
}

int Waiting::expire(uint32_t nowMs, uint32_t timeoutMs) {
  int n = 0;
  for (W& x : w_)
    if (x.used && nowMs - x.at > timeoutMs) {
      x.used = false;
      n++;
    }
  return n;
}

}  // namespace btlink
