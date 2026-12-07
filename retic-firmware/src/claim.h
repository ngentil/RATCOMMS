// First-time setup over Bluetooth ("claiming" a board that has no group yet).
//
// The phone and board agree a session key with ECDH on P-256 (fresh keys each time), then every
// message both ways is AES-256-GCM sealed with it, so the group key sent during setup can't be
// overheard. The board only obeys sealed commands after someone presses its BOOT button
// (physical presence), and boards with a colour LED show a check colour the phone also shows,
// so a relay in the middle (which gets a different key) shows up as a different colour.
//
//   key    = SHA-256("keystone-claim-1" || Z || phonePub || boardPub)   (Z = ECDH x-coordinate)
//   colour = SHA-256("keystone-sas" || key)[0] % 6   (red, green, blue, yellow, cyan, magenta)
//   nonce  = 'P' (phone to board) or 'B' (board to phone), 7 zero bytes, counter (big-endian u32)
//   sealed = nonce (12) || ciphertext || tag (16)
// Counters start at 1 and must go up; anything else is dropped.
#pragma once

#include <stddef.h>
#include <stdint.h>

#include <string>
#include <vector>

namespace claim {

static const size_t PUB_LEN = 65;  // uncompressed P-256 point: 04 || X || Y

typedef int (*Rng)(void* ctx, unsigned char* out, size_t len);

struct Session {
  uint8_t key[32];
  uint32_t rxCtr = 0;  // last counter accepted from the other side
  uint32_t txCtr = 0;  // last counter sent
  bool phoneSide = false;
  bool live = false;
};

// Makes a fresh key pair, writes our public key to `ourPub`. Keeps the private key in `priv`.
bool makeKeys(Rng rng, void* rngCtx, uint8_t priv[32], uint8_t ourPub[PUB_LEN]);

// Finishes the handshake. phoneSide: which end we are (decides nonce directions).
bool derive(Session& s, bool phoneSide, const uint8_t priv[32], const uint8_t phonePub[PUB_LEN],
            const uint8_t boardPub[PUB_LEN], Rng rng, void* rngCtx);

int colour(const Session& s);  // 0-5

// Seals `plain` into `out`. False if the session isn't live.
bool seal(Session& s, const std::string& plain, std::vector<uint8_t>& out);

// Opens a sealed message from the other side into `plain`. False if forged, replayed or out of order.
bool open(Session& s, const uint8_t* in, size_t len, std::string& plain);

}  // namespace claim
