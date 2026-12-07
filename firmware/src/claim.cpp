#include "claim.h"

#include <string.h>

#include "mbedtls/bignum.h"
#include "mbedtls/ecdh.h"
#include "mbedtls/ecp.h"
#include "mbedtls/gcm.h"
#include "mbedtls/sha256.h"
#include "mbedtls/version.h"

namespace claim {

static const size_t TAG = 16, NONCE = 12;

// mbedtls 2.x has the *_ret SHA-256 calls; 3.x renamed them back.
namespace {
struct Sha {
  mbedtls_sha256_context c;
  Sha() {
    mbedtls_sha256_init(&c);
#if defined(MBEDTLS_VERSION_MAJOR) && MBEDTLS_VERSION_MAJOR >= 3
    mbedtls_sha256_starts(&c, 0);
#else
    mbedtls_sha256_starts_ret(&c, 0);
#endif
  }
  ~Sha() { mbedtls_sha256_free(&c); }
  void add(const void* p, size_t n) {
#if defined(MBEDTLS_VERSION_MAJOR) && MBEDTLS_VERSION_MAJOR >= 3
    mbedtls_sha256_update(&c, (const unsigned char*)p, n);
#else
    mbedtls_sha256_update_ret(&c, (const unsigned char*)p, n);
#endif
  }
  void done(uint8_t out[32]) {
#if defined(MBEDTLS_VERSION_MAJOR) && MBEDTLS_VERSION_MAJOR >= 3
    mbedtls_sha256_finish(&c, out);
#else
    mbedtls_sha256_finish_ret(&c, out);
#endif
  }
};
}  // namespace

bool makeKeys(Rng rng, void* rngCtx, uint8_t priv[32], uint8_t ourPub[PUB_LEN]) {
  mbedtls_ecp_group g;
  mbedtls_mpi d;
  mbedtls_ecp_point q;
  mbedtls_ecp_group_init(&g);
  mbedtls_mpi_init(&d);
  mbedtls_ecp_point_init(&q);
  size_t olen = 0;
  bool ok = mbedtls_ecp_group_load(&g, MBEDTLS_ECP_DP_SECP256R1) == 0 &&
            mbedtls_ecdh_gen_public(&g, &d, &q, rng, rngCtx) == 0 &&
            mbedtls_mpi_write_binary(&d, priv, 32) == 0 &&
            mbedtls_ecp_point_write_binary(&g, &q, MBEDTLS_ECP_PF_UNCOMPRESSED, &olen, ourPub, PUB_LEN) == 0 &&
            olen == PUB_LEN;
  mbedtls_ecp_point_free(&q);
  mbedtls_mpi_free(&d);
  mbedtls_ecp_group_free(&g);
  return ok;
}

bool derive(Session& s, bool phoneSide, const uint8_t priv[32], const uint8_t phonePub[PUB_LEN],
            const uint8_t boardPub[PUB_LEN], Rng rng, void* rngCtx) {
  s = Session();
  const uint8_t* peer = phoneSide ? boardPub : phonePub;
  mbedtls_ecp_group g;
  mbedtls_mpi d, z;
  mbedtls_ecp_point q;
  mbedtls_ecp_group_init(&g);
  mbedtls_mpi_init(&d);
  mbedtls_mpi_init(&z);
  mbedtls_ecp_point_init(&q);
  uint8_t zb[32];
  bool ok = mbedtls_ecp_group_load(&g, MBEDTLS_ECP_DP_SECP256R1) == 0 &&
            mbedtls_mpi_read_binary(&d, priv, 32) == 0 &&
            mbedtls_ecp_point_read_binary(&g, &q, peer, PUB_LEN) == 0 &&
            mbedtls_ecp_check_pubkey(&g, &q) == 0 &&  // rejects points not on the curve
            mbedtls_ecdh_compute_shared(&g, &z, &q, &d, rng, rngCtx) == 0 &&
            mbedtls_mpi_write_binary(&z, zb, 32) == 0;
  mbedtls_ecp_point_free(&q);
  mbedtls_mpi_free(&z);
  mbedtls_mpi_free(&d);
  mbedtls_ecp_group_free(&g);
  if (!ok) return false;
  Sha h;
  h.add("ratcomms-claim-1", 16);
  h.add(zb, 32);
  h.add(phonePub, PUB_LEN);
  h.add(boardPub, PUB_LEN);
  h.done(s.key);
  memset(zb, 0, sizeof zb);
  s.phoneSide = phoneSide;
  s.live = true;
  return true;
}

int colour(const Session& s) {
  uint8_t h[32];
  Sha sha;
  sha.add("ratcomms-sas", 12);
  sha.add(s.key, 32);
  sha.done(h);
  return h[0] % 6;
}

static void nonceFor(char dir, uint32_t ctr, uint8_t n[NONCE]) {
  memset(n, 0, NONCE);
  n[0] = (uint8_t)dir;
  n[8] = (uint8_t)(ctr >> 24);
  n[9] = (uint8_t)(ctr >> 16);
  n[10] = (uint8_t)(ctr >> 8);
  n[11] = (uint8_t)ctr;
}

bool seal(Session& s, const std::string& plain, std::vector<uint8_t>& out) {
  if (!s.live || s.txCtr == 0xFFFFFFFFu) return false;
  uint8_t n[NONCE];
  nonceFor(s.phoneSide ? 'P' : 'B', ++s.txCtr, n);
  out.assign(NONCE + plain.size() + TAG, 0);
  memcpy(out.data(), n, NONCE);
  mbedtls_gcm_context c;
  mbedtls_gcm_init(&c);
  int rc = mbedtls_gcm_setkey(&c, MBEDTLS_CIPHER_ID_AES, s.key, 256);
  if (rc == 0)
    rc = mbedtls_gcm_crypt_and_tag(&c, MBEDTLS_GCM_ENCRYPT, plain.size(), n, NONCE, nullptr, 0,
                                   (const unsigned char*)plain.data(), out.data() + NONCE, TAG,
                                   out.data() + NONCE + plain.size());
  mbedtls_gcm_free(&c);
  return rc == 0;
}

bool open(Session& s, const uint8_t* in, size_t len, std::string& plain) {
  if (!s.live || len < NONCE + TAG) return false;
  char want = s.phoneSide ? 'B' : 'P';
  if (in[0] != (uint8_t)want) return false;
  for (int i = 1; i < 8; i++)
    if (in[i]) return false;
  uint32_t ctr = ((uint32_t)in[8] << 24) | ((uint32_t)in[9] << 16) | ((uint32_t)in[10] << 8) | in[11];
  if (ctr <= s.rxCtr) return false;  // replayed or out of order
  size_t ctLen = len - NONCE - TAG;
  std::vector<uint8_t> pt(ctLen + 1);
  mbedtls_gcm_context c;
  mbedtls_gcm_init(&c);
  int rc = mbedtls_gcm_setkey(&c, MBEDTLS_CIPHER_ID_AES, s.key, 256);
  if (rc == 0)
    rc = mbedtls_gcm_auth_decrypt(&c, ctLen, in, NONCE, nullptr, 0, in + NONCE + ctLen, TAG,
                                  in + NONCE, pt.data());
  mbedtls_gcm_free(&c);
  if (rc != 0) return false;
  s.rxCtr = ctr;
  plain.assign((const char*)pt.data(), ctLen);
  return true;
}

}  // namespace claim
