// Signing in to a gateway's status page (0.43.0). The page is plain HTTP on the building's own network, so the password is
// never sent: the gateway gives a random number once, the browser answers with HMAC(key, number), where the key is worked
// out from the password (PBKDF2). The gateway only keeps that key. Wrong tries wait longer and longer.
// Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stddef.h>
#include <stdint.h>

namespace ratcomms {

class PageLogin {
 public:
  static constexpr int NONCES = 8, SESSIONS = 8;
  static constexpr uint32_t NONCE_MS = 120000, IDLE_MS = 30u * 60000, LIFE_MS = 12u * 3600000;
  void setKey(const uint8_t key[32]);        // signs everyone out
  void clear();
  bool hasKey() const { return has_; }
  // rnd: 16 fresh random bytes, given to the browser.
  void issue(const uint8_t rnd[16], uint32_t now);
  uint32_t waitMs(uint32_t now) const;       // after wrong tries, 0 = go ahead
  // True: signed in, and sid (16 fresh random bytes from the caller) is its session. Each number works once.
  bool login(const uint8_t nonce[16], const uint8_t mac[32], const uint8_t sid[16], uint32_t now);
  bool session(const uint8_t sid[16], uint32_t now);  // still signed in? (and keeps it open)
  void signOut(const uint8_t sid[16]);
  uint32_t fails() const { return fails_; }

 private:
  struct N { uint8_t b[16]; uint32_t at; bool used; };
  struct S { uint8_t b[16]; uint32_t start, last; bool used; };
  uint8_t key_[32] = {};
  bool has_ = false;
  N n_[NONCES] = {};
  S s_[SESSIONS] = {};
  uint32_t fails_ = 0, until_ = 0;
};

}  // namespace ratcomms
