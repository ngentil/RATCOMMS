#include "pagelogin.h"

#include <string.h>
#include "blechal.h"
#include "mbedtls/md.h"

namespace ratcomms {

static bool same(const uint8_t* a, const uint8_t* b, size_t n) {
  uint8_t d = 0;
  for (size_t i = 0; i < n; i++) d |= a[i] ^ b[i];
  return d == 0;
}
void PageLogin::setKey(const uint8_t key[32]) {
  clear();
  memcpy(key_, key, 32);
  has_ = true;
}
void PageLogin::clear() {
  memset(key_, 0, 32);
  memset(n_, 0, sizeof n_);
  memset(s_, 0, sizeof s_);
  has_ = false;
  fails_ = until_ = 0;
}
void PageLogin::issue(const uint8_t rnd[16], uint32_t now) {
  int at = 0;
  for (int i = 0; i < NONCES; i++) {
    if (!n_[i].used || now - n_[i].at > NONCE_MS) { at = i; break; }
    if ((int32_t)(n_[i].at - n_[at].at) < 0) at = i;
  }
  memcpy(n_[at].b, rnd, 16);
  n_[at].at = now;
  n_[at].used = true;
}
uint32_t PageLogin::waitMs(uint32_t now) const { return until_ && (int32_t)(until_ - now) > 0 ? until_ - now : 0; }
bool PageLogin::login(const uint8_t nonce[16], const uint8_t mac[32], const uint8_t sid[16], uint32_t now) {
  if (!has_ || waitMs(now)) return false;
  bool live = false;
  for (N& x : n_)
    if (x.used && now - x.at <= NONCE_MS && same(x.b, nonce, 16)) {
      live = true;
      x.used = false;
    }
  if (!live) return false;  // too old or never ours: can't be right, so it isn't a wrong try
  uint8_t want[32];
  if (mbedtls_md_hmac(mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), key_, 32, nonce, 16, want)) return false;
  if (!same(want, mac, 32)) {
    fails_++;
    until_ = (now + bleWaitAfter(fails_)) | 1;
    return false;
  }
  fails_ = until_ = 0;
  int at = 0;
  for (int i = 0; i < SESSIONS; i++) {
    if (!s_[i].used) { at = i; break; }
    if ((int32_t)(s_[i].last - s_[at].last) < 0) at = i;
  }
  memcpy(s_[at].b, sid, 16);
  s_[at].start = s_[at].last = now;
  s_[at].used = true;
  return true;
}
bool PageLogin::session(const uint8_t sid[16], uint32_t now) {
  for (S& x : s_) {
    if (!x.used) continue;
    if (now - x.last > IDLE_MS || now - x.start > LIFE_MS) {
      x.used = false;
      continue;
    }
    if (same(x.b, sid, 16)) {
      x.last = now;
      return true;
    }
  }
  return false;
}
void PageLogin::signOut(const uint8_t sid[16]) {
  for (S& x : s_)
    if (x.used && same(x.b, sid, 16)) x.used = false;
}

}  // namespace ratcomms
