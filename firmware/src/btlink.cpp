#include "btlink.h"
#include <string.h>

namespace btlink {

static void put16(uint8_t* p, uint16_t v) { p[0] = v; p[1] = v >> 8; }
static uint16_t get16(const uint8_t* p) { return p[0] | (p[1] << 8); }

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

bool TxQueue::push(const uint8_t* frame, size_t n) {
  if (!n || n > CAP) return false;
  if (n_ == MAX) {  // full: the oldest goes
    head_ = (head_ + 1) % MAX;
    n_--;
  }
  int k = (head_ + n_) % MAX;
  memcpy(buf_[k], frame, n);
  len_[k] = n;
  n_++;
  return true;
}

const uint8_t* TxQueue::pop(size_t& n) {
  if (!n_) return nullptr;
  int k = head_;
  head_ = (head_ + 1) % MAX;
  n_--;
  n = len_[k];
  return buf_[k];
}

}  // namespace btlink
