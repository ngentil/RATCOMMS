#include "blechal.h"
#include <string.h>
#include <mbedtls/md.h>

namespace ratcomms {

void BleChallenge::issue(const uint8_t rnd[16], uint32_t now) {
  memcpy(c_, rnd, 16);
  at_ = now;
  live_ = true;
}

BleChallenge::Result BleChallenge::check(const uint8_t* key, size_t keyLen, const char* cmd, size_t cmdLen,
                                         const uint8_t mac[32], uint32_t now) {
  bool was = live(now);
  live_ = false;  // one command per challenge, whatever happens
  if (!was) return STALE;
  uint8_t want[32];
  const mbedtls_md_info_t* md = mbedtls_md_info_from_type(MBEDTLS_MD_SHA256);
  mbedtls_md_context_t ctx;
  mbedtls_md_init(&ctx);
  bool ok = mbedtls_md_setup(&ctx, md, 1) == 0 && mbedtls_md_hmac_starts(&ctx, key, keyLen) == 0 &&
            mbedtls_md_hmac_update(&ctx, c_, 16) == 0 && mbedtls_md_hmac_update(&ctx, (const uint8_t*)cmd, cmdLen) == 0 &&
            mbedtls_md_hmac_finish(&ctx, want) == 0;
  mbedtls_md_free(&ctx);
  if (!ok) return WRONG;
  uint8_t diff = 0;
  for (int i = 0; i < 32; i++) diff |= want[i] ^ mac[i];
  return diff == 0 ? OK : WRONG;
}

uint32_t bleWaitAfter(uint32_t fails) {
  if (!fails) return 0;
  return fails >= 7 ? 60000 : 1000u << (fails - 1);
}

}  // namespace ratcomms
