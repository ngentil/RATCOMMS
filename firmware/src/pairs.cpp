#include "pairs.h"

#include <string.h>

#include "mbedtls/md.h"
#include "mbedtls/pkcs5.h"
#include "packet.h"

namespace ratcomms {

void PairTable::reset(const uint8_t group[4]) {
  for (int i = 0; i < n_; i++) memset(p_[i].key, 0, 32);
  n_ = 0;
  memcpy(group_, group, 4);
  memset(master_, 0, 32);
  hasMaster_ = false;
}

void PairTable::setMaster(const uint8_t m[32]) {
  memcpy(master_, m, 32);
  hasMaster_ = true;
}

int PairTable::find(uint32_t node) const {
  for (int i = 0; i < n_; i++)
    if (p_[i].node == node) return i;
  return -1;
}

bool PairTable::add(uint32_t node, const uint8_t* key, uint16_t ch, bool listed) {
  if (!node) return false;
  int i = find(node);
  if (i < 0) {
    if (n_ >= MAX) return false;
    i = n_++;
    p_[i] = Peer();
    p_[i].node = node;
  }
  if (key) {
    memcpy(p_[i].key, key, 32);
    p_[i].hasKey = true;
  }
  p_[i].ch |= ch;
  p_[i].listed |= listed;
  return true;
}

bool PairTable::keyFor(uint32_t node, uint8_t out[32]) const {
  int i = find(node);
  if (i >= 0 && p_[i].hasKey) {
    memcpy(out, p_[i].key, 32);
    return true;
  }
  if (!hasMaster_ || !node) return false;
  derivePairKey(master_, group_, node, out);
  return true;
}

bool PairTable::heard(uint32_t node) {
  int i = find(node);
  if (i >= 0) {
    p_[i].heard = true;
    return false;
  }
  if (!add(node, nullptr, 0, false)) return false;
  p_[n_ - 1].heard = true;
  return true;
}

bool PairTable::allListedHeard() const {
  bool any = false;
  for (int i = 0; i < n_; i++) {
    if (!p_[i].listed) continue;
    any = true;
    if (!p_[i].heard) return false;
  }
  return any;
}

void PairTable::addCh(uint32_t node, uint16_t ch) {
  int i = find(node);
  if (i >= 0) p_[i].ch |= ch;
}

int PairTable::recipients(uint32_t* out, int cap) const {
  int k = 0;
  for (int i = 0; i < n_ && k < cap; i++) {
    uint8_t tmp[32];
    if (!keyFor(p_[i].node, tmp)) continue;
    memset(tmp, 0, 32);
    out[k++] = p_[i].node;
  }
  return k;
}

bool PairTable::replace(uint32_t node, const uint8_t key[32]) {
  int i = find(node);
  if (i < 0) return add(node, key, 0, true);
  memcpy(p_[i].key, key, 32);
  p_[i].hasKey = true;
  p_[i].heard = false;
  return true;
}

size_t seqCanon(const SeqStep* s, int n, uint8_t* out, size_t cap) {
  size_t need = 2 + (size_t)n * 6;
  if (n < 0 || n > 64 || cap < need) return 0;
  out[0] = 'Q';
  out[1] = (uint8_t)n;
  uint8_t* p = out + 2;
  for (int i = 0; i < n; i++) {
    p[0] = (uint8_t)(s[i].src >> 24);
    p[1] = (uint8_t)(s[i].src >> 16);
    p[2] = (uint8_t)(s[i].src >> 8);
    p[3] = (uint8_t)s[i].src;
    p[4] = s[i].in;
    p[5] = s[i].presses;
    p += 6;
  }
  return need;
}

bool seqHash(const uint8_t salt[16], const SeqStep* s, int n, uint8_t out[32]) {
  uint8_t c[2 + 64 * 6];
  size_t len = seqCanon(s, n, c, sizeof c);
  if (!len || n == 0) return false;
  mbedtls_md_context_t ctx;
  mbedtls_md_init(&ctx);
  int rc = mbedtls_md_setup(&ctx, mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), 1);
  if (rc == 0) rc = mbedtls_pkcs5_pbkdf2_hmac(&ctx, c, len, salt, 16, SEQ_ITER, 32, out);
  mbedtls_md_free(&ctx);
  memset(c, 0, sizeof c);
  return rc == 0;
}

bool sameHash(const uint8_t a[32], const uint8_t b[32]) {
  uint8_t d = 0;
  for (int i = 0; i < 32; i++) d |= a[i] ^ b[i];
  return d == 0;
}

uint32_t SeqLock::lockMs(uint16_t fails) {
  if (fails < FREE_TRIES) return 0;
  uint32_t ms = FIRST_MS;
  for (uint16_t i = FREE_TRIES; i < fails && ms < MAX_MS; i++) ms *= 2;
  return ms > MAX_MS ? MAX_MS : ms;
}

void SeqLock::load(uint16_t fails, uint32_t now) {
  fails_ = fails;
  uint32_t ms = lockMs(fails_);
  until_ = ms ? (now + ms) | 1 : 0;  // no clock across a power cut: wait the full time again
}

void SeqLock::result(bool ok, uint32_t now) {
  if (ok) {
    fails_ = 0;
    until_ = 0;
    return;
  }
  uint32_t ms = lockMs(fails_);
  until_ = ms ? (now + ms) | 1 : 0;
}

}  // namespace ratcomms
