#include <stdio.h>
#include <string.h>
#include <mbedtls/md.h>
#include "blechal.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

static void sign(const uint8_t* key, const uint8_t* chal, const char* cmd, uint8_t out[32]) {
  uint8_t msg[512];
  memcpy(msg, chal, 16);
  size_t n = strlen(cmd);
  memcpy(msg + 16, cmd, n);
  mbedtls_md_hmac(mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), key, 32, msg, 16 + n, out);
}

int main() {
  uint8_t key[32], other[32], r1[16], r2[16], mac[32];
  for (int i = 0; i < 32; i++) { key[i] = i; other[i] = 0xA0 + i; }
  for (int i = 0; i < 16; i++) { r1[i] = 0x10 + i; r2[i] = 0x50 + i; }
  const char* cmd = "{\"cmd\":\"info\"}";
  BleChallenge c;

  // Nothing asked for yet: stale, not a wrong try.
  sign(key, r1, cmd, mac);
  CHECK(c.check(key, 32, cmd, strlen(cmd), mac, 100) == BleChallenge::STALE);

  // Right key, live challenge: OK once, then stale (replay).
  c.issue(r1, 1000);
  CHECK(c.check(key, 32, cmd, strlen(cmd), mac, 1500) == BleChallenge::OK);
  CHECK(c.check(key, 32, cmd, strlen(cmd), mac, 1600) == BleChallenge::STALE);

  // The next challenge handed out with the reply works once too; the old signature doesn't.
  c.issue(r2, 2000);
  CHECK(c.check(key, 32, cmd, strlen(cmd), mac, 2100) == BleChallenge::WRONG);  // signed over r1
  c.issue(r2, 2200);
  sign(key, r2, cmd, mac);
  CHECK(c.check(key, 32, cmd, strlen(cmd), mac, 2300) == BleChallenge::OK);
  CHECK(c.check(key, 32, cmd, strlen(cmd), mac, 2400) == BleChallenge::STALE);

  // Wrong key, or a changed command: wrong.
  c.issue(r1, 3000);
  sign(other, r1, cmd, mac);
  CHECK(c.check(key, 32, cmd, strlen(cmd), mac, 3100) == BleChallenge::WRONG);
  c.issue(r1, 3200);
  sign(key, r1, cmd, mac);
  const char* changed = "{\"cmd\":\"reset\"}";
  CHECK(c.check(key, 32, changed, strlen(changed), mac, 3300) == BleChallenge::WRONG);

  // Asking again replaces the challenge: the first one's signature no longer works.
  c.issue(r1, 4000);
  sign(key, r1, cmd, mac);
  c.issue(r2, 4100);
  CHECK(c.check(key, 32, cmd, strlen(cmd), mac, 4200) == BleChallenge::WRONG);

  // Timed out after 60 s: stale.
  c.issue(r1, 5000);
  sign(key, r1, cmd, mac);
  CHECK(c.check(key, 32, cmd, strlen(cmd), mac, 5000 + 60001) == BleChallenge::STALE);
  // Across the millis() wrap.
  c.issue(r1, 0xFFFFFF00u);
  CHECK(c.live(0x100));
  CHECK(c.check(key, 32, cmd, strlen(cmd), mac, 0x100) == BleChallenge::OK);

  CHECK(bleWaitAfter(0) == 0 && bleWaitAfter(1) == 1000 && bleWaitAfter(3) == 4000 && bleWaitAfter(7) == 60000 && bleWaitAfter(50) == 60000);
  if (fails) { printf("%d failed\n", fails); return 1; }
  printf("blechal ok\n");
  return 0;
}
