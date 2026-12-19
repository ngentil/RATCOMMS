// Missing partner alert (0.29.0): a working board says when one of its partners is gone, either never heard
// since this board powered up, or quiet for longer than the group's limit (15 minutes unless changed). Meant for a
// board that's stuck or dead after a power cut. It only warns: it never switches an output.
// Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>

namespace ratcomms {

class MissingWatch {
 public:
  static constexpr int MAX = 16;
  static constexpr uint16_t AWAY_LEFT = 0xFFFF;  // MSG_AWAY seconds: left the group for good (wiped)

  struct Miss {
    uint32_t node = 0;
    uint32_t forMs = 0;   // how long it has been missing (since power-up, or since last heard)
    bool never = false;   // never heard since this board powered up
  };

  // The partners to watch, and the limit (0 = off). Boards still listed keep what's known about them;
  // new ones count from `now`.
  void configure(uint32_t limitMs, const uint32_t* nodes, int n, uint32_t now);
  // A trusted message from this board: it's there. Undoes "left".
  void heard(uint32_t node, uint32_t now);
  // It said it would be away this long (a firmware update), or (AWAY_LEFT) that it left the group.
  void away(uint32_t node, uint16_t sec, uint32_t now);
  // The app took it out: same as "left" until it's heard again.
  void forget(uint32_t node) { away(node, AWAY_LEFT, 0); }

  // Missing right now (up to max). Returns how many.
  int missing(uint32_t now, Miss* out, int max) const;
  bool any(uint32_t now) const { Miss m; return missing(now, &m, 1) > 0; }

  uint32_t limit() const { return limit_; }
  bool watching(uint32_t node) const { return find(node) >= 0; }
  // Boards that left (kept in flash by the caller, so a restart doesn't bring the warning back).
  int left(uint32_t* out, int max) const;
  void setLeft(const uint32_t* nodes, int n);

 private:
  struct P {
    uint32_t node = 0;
    uint32_t since = 0;      // counts from here: power-up or the moment it was added
    uint32_t lastAt = 0;
    uint32_t hushUntil = 0;  // away on purpose until then (0 = not)
    bool heard = false, left = false;
  };
  P p_[MAX];
  int n_ = 0;
  uint32_t limit_ = 0;
  int find(uint32_t node) const;
};

}  // namespace ratcomms
