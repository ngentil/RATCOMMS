// Bluetooth one-time challenges: every Bluetooth command from the setup app is signed with
// HMAC-SHA256(key, challenge || command). A challenge works once, for 60 s. Since 0.27.0 the board hands out
// the next challenge with each signed reply, so the app needs one round trip per command instead of two.
// That one is single use too: asking for a challenge, or using one, always replaces it.
// Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stddef.h>
#include <stdint.h>

namespace ratcomms {

class BleChallenge {
 public:
  static constexpr uint32_t LIFE_MS = 60000;
  enum Result { OK, STALE, WRONG };

  // A fresh challenge (replaces any other). rnd fills it.
  void issue(const uint8_t rnd[16], uint32_t now);
  const uint8_t* bytes() const { return c_; }
  bool live(uint32_t now) const { return live_ && now - at_ < LIFE_MS; }
  // Checks mac = HMAC-SHA256(key, challenge || cmd) and ends the challenge either way.
  // STALE: no live challenge (used, timed out or never asked for): it can't be right, so it isn't a wrong try.
  // WRONG: a live challenge with the wrong signature (wrong key, or a changed command).
  Result check(const uint8_t* key, size_t keyLen, const char* cmd, size_t cmdLen, const uint8_t mac[32], uint32_t now);
  void end() { live_ = false; }

 private:
  uint8_t c_[16] = {0};
  uint32_t at_ = 0;
  bool live_ = false;
};

// Waits after wrong signatures: 1 s, 2 s, 4 s... up to a minute. Reset by a good one.
uint32_t bleWaitAfter(uint32_t fails);

}  // namespace ratcomms
