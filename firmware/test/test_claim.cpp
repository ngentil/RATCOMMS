// Host test for the Bluetooth claim handshake (no hardware needed).
// Build: g++ -std=c++17 -I../src test_claim.cpp ../src/claim.cpp -lmbedcrypto -o t && ./t
// With "vector" as argument it prints a fixed handshake for the app's Java test to check against.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "claim.h"

static int failures = 0;
#define CHECK(c)                                   \
  do {                                             \
    if (!(c)) {                                    \
      printf("FAIL line %d: %s\n", __LINE__, #c); \
      failures++;                                  \
    }                                              \
  } while (0)

static int rng(void*, unsigned char* out, size_t len) {
  for (size_t i = 0; i < len; i++) out[i] = (unsigned char)(rand() & 0xFF);
  return 0;
}

static void hexOut(const char* label, const uint8_t* p, size_t n) {
  printf("%s=", label);
  for (size_t i = 0; i < n; i++) printf("%02x", p[i]);
  printf("\n");
}

int main(int argc, char** argv) {
  srand(1234);
  uint8_t pp[32], bp[32], phonePub[claim::PUB_LEN], boardPub[claim::PUB_LEN];
  CHECK(claim::makeKeys(rng, nullptr, pp, phonePub));
  CHECK(claim::makeKeys(rng, nullptr, bp, boardPub));
  CHECK(phonePub[0] == 0x04);

  claim::Session phone, board;
  CHECK(claim::derive(phone, true, pp, phonePub, boardPub, rng, nullptr));
  CHECK(claim::derive(board, false, bp, phonePub, boardPub, rng, nullptr));
  CHECK(memcmp(phone.key, board.key, 32) == 0);
  CHECK(claim::colour(phone) == claim::colour(board));
  CHECK(claim::colour(phone) >= 0 && claim::colour(phone) < 6);

  // phone -> board
  std::vector<uint8_t> m1, m2;
  std::string got;
  CHECK(claim::seal(phone, "{\"cmd\":\"info\"}", m1));
  CHECK(claim::open(board, m1.data(), m1.size(), got));
  CHECK(got == "{\"cmd\":\"info\"}");
  // replay is refused
  CHECK(!claim::open(board, m1.data(), m1.size(), got));
  // board -> phone
  CHECK(claim::seal(board, "{\"ok\":true}", m2));
  CHECK(claim::open(phone, m2.data(), m2.size(), got));
  CHECK(got == "{\"ok\":true}");
  // the phone can't open its own message (wrong direction)
  std::vector<uint8_t> m3;
  CHECK(claim::seal(phone, "x", m3));
  claim::Session phone2 = phone;
  CHECK(!claim::open(phone2, m3.data(), m3.size(), got));
  // tampering is caught
  m3[13] ^= 1;
  CHECK(!claim::open(board, m3.data(), m3.size(), got));
  // a wrong key fails
  claim::Session other = board;
  other.key[0] ^= 1;
  std::vector<uint8_t> m4;
  CHECK(claim::seal(phone, "y", m4));
  CHECK(!claim::open(other, m4.data(), m4.size(), got));
  // a bad public key is refused
  uint8_t bad[claim::PUB_LEN];
  memcpy(bad, boardPub, sizeof bad);
  bad[40] ^= 1;
  claim::Session x;
  CHECK(!claim::derive(x, true, pp, phonePub, bad, rng, nullptr));
  // a session that never completed can't seal
  claim::Session dead;
  std::vector<uint8_t> m5;
  CHECK(!claim::seal(dead, "z", m5));

  if (argc > 1 && strcmp(argv[1], "vector") == 0) {
    claim::Session b2;
    claim::derive(b2, false, bp, phonePub, boardPub, rng, nullptr);
    hexOut("phonePriv", pp, 32);
    hexOut("phonePub", phonePub, claim::PUB_LEN);
    hexOut("boardPub", boardPub, claim::PUB_LEN);
    hexOut("key", b2.key, 32);
    printf("colour=%d\n", claim::colour(b2));
    std::vector<uint8_t> v;
    claim::seal(b2, "{\"ok\":true}", v);
    hexOut("boardMsg1", v.data(), v.size());
  }

  if (failures) {
    printf("%d failure(s)\n", failures);
    return 1;
  }
  printf("claim: all good\n");
  return 0;
}
