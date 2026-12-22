#include "dc09.h"

#include <stdio.h>
#include <string.h>
#include <time.h>
#include "mbedtls/aes.h"

namespace ratcomms {

uint16_t dcCrc(const uint8_t* d, size_t n) {  // CRC-16 (ARC)
  uint16_t c = 0;
  for (size_t i = 0; i < n; i++) {
    c ^= d[i];
    for (int b = 0; b < 8; b++) c = c & 1 ? c >> 1 ^ 0xA001 : c >> 1;
  }
  return c;
}
bool dcAccountOk(const std::string& a) {
  if (a.size() < 3 || a.size() > 16) return false;
  for (char c : a)
    if (!((c >= '0' && c <= '9') || (c >= 'A' && c <= 'F'))) return false;
  return true;
}
static bool aes(const uint8_t* key, size_t kl, bool enc, const std::string& in, std::string& out) {
  if (in.empty() || in.size() % 16 || (kl != 16 && kl != 24 && kl != 32)) return false;
  mbedtls_aes_context c;
  mbedtls_aes_init(&c);
  uint8_t iv[16] = {};
  out.resize(in.size());
  int r = enc ? mbedtls_aes_setkey_enc(&c, key, kl * 8) : mbedtls_aes_setkey_dec(&c, key, kl * 8);
  if (!r) r = mbedtls_aes_crypt_cbc(&c, enc ? MBEDTLS_AES_ENCRYPT : MBEDTLS_AES_DECRYPT, in.size(), iv, (const uint8_t*)in.data(), (uint8_t*)&out[0]);
  mbedtls_aes_free(&c);
  return r == 0;
}
std::string dcMessage(const std::string& acct, const uint8_t* key, size_t kl, uint16_t seq, const DcEvent& e, uint32_t utc, const uint8_t rnd[16]) {
  if (!dcAccountOk(acct) || seq > 9999 || (!e.test && (e.code < 100 || e.code > 999 || e.zone > 999))) return "";
  char b[64], stamp[32];
  time_t t = utc;
  struct tm g;
  gmtime_r(&t, &g);
  strftime(stamp, sizeof stamp, "_%H:%M:%S,%m-%d-%Y", &g);
  std::string data;
  if (!e.test) {
    snprintf(b, sizeof b, "#%s|%d%03u 00 %03u", acct.c_str(), e.on ? 1 : 3, e.code, e.zone);
    data = b;
  }
  std::string plain = "|" + data + "]" + stamp, pad, enc;
  for (size_t i = 0; (plain.size() + pad.size()) % 16; i++) pad += (char)('A' + rnd[i] % 26);  // never |, [ or ]
  if (!aes(key, kl, true, pad + plain, enc)) return "";
  std::string hex;
  for (unsigned char c : enc) {
    snprintf(b, sizeof b, "%02X", c);
    hex += b;
  }
  snprintf(b, sizeof b, "\"*%s\"%04uR0L0#%s[", e.test ? "NULL" : "ADM-CID", seq, acct.c_str());
  std::string body = b + hex;
  snprintf(b, sizeof b, "\n%04X0%03X", dcCrc((const uint8_t*)body.data(), body.size()), (unsigned)body.size());
  return b + body + "\r";
}
DcReply dcReply(const std::string& got, const std::string& acct, const uint8_t* key, size_t kl, uint16_t seq) {
  size_t a = got.find('\n'), z = got.find('\r', a == std::string::npos ? 0 : a);
  if (a == std::string::npos || z == std::string::npos) return got.size() > 1024 ? DC_WRONG : DC_WAIT;
  std::string m = got.substr(a + 1, z - a - 1);
  if (m.size() < 10) return DC_WRONG;
  std::string body = m.substr(8);
  char want[12];
  snprintf(want, sizeof want, "%04X0%03X", dcCrc((const uint8_t*)body.data(), body.size()), (unsigned)body.size());
  if (strncasecmp(want, m.c_str(), 8)) return DC_WRONG;
  if (body.compare(0, 5, "\"NAK\"") == 0) return DC_NAK;  // usually: our clock is too far out
  bool ack = body.compare(0, 6, "\"*ACK\"") == 0, duh = body.compare(0, 6, "\"*DUH\"") == 0 || body.compare(0, 5, "\"DUH\"") == 0;
  if (duh) return DC_REFUSED;
  if (!ack) return DC_WRONG;  // an answer that isn't encrypted could come from anyone
  char s[8];
  snprintf(s, sizeof s, "%04u", seq);
  if (body.compare(6, 4, s) || body.find("#" + acct + "[") == std::string::npos) return DC_WRONG;
  std::string hex = body.substr(body.find('[') + 1), raw, plain;
  if (hex.size() % 32 || hex.empty()) return DC_WRONG;
  for (size_t i = 0; i < hex.size(); i += 2) {
    unsigned v;
    if (sscanf(hex.c_str() + i, "%2x", &v) != 1) return DC_WRONG;
    raw += (char)v;
  }
  if (!aes(key, kl, false, raw, plain) || plain.find("]_") == std::string::npos) return DC_WRONG;
  return DC_ACK;
}

}  // namespace ratcomms
