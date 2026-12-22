// Keeps track of the other boards in the group: when each was last heard, how long its Bluetooth stays
// open, and every dropout (how long it was away, whether it lost power, how long it took to link up again).
// Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>
#include "packet.h"

namespace ratcomms {

struct Drop {
  uint32_t node = 0;      // the board that was away
  uint32_t atS = 0;       // when it came back, in this board's lifetime seconds
  uint32_t outMs = 0;     // last heard to heard again
  uint16_t linkMs = 0;    // after a power cut: power-up to linked, 0 = unknown
  uint8_t flags = 0;      // DROP_*
  uint8_t why = 0;        // after a restart: why it started (START_*, 0 = it didn't say). Sits in what was padding: saved size unchanged
};
static_assert(sizeof(Drop) == 16, "saved in flash as it is");
constexpr uint8_t DROP_REBOOT = 1;  // it lost power or restarted (else only the signal was lost)
constexpr uint8_t DROP_SELF = 2;    // it was this board, timed by a partner

struct Partner {
  uint32_t node = 0;
  uint32_t lastAt = 0;
  uint32_t uptime = 0;    // seconds, from its last check-in
  uint16_t bleLeft = 0;   // seconds its Bluetooth stays open, as of beatAt (BLE_NO_LIMIT = no time limit)
  uint32_t beatAt = 0;
  uint8_t flags = 0;      // HB_*
  uint8_t flags2 = 0;     // HB2_* (0.36.0; 0 from older firmware)
  bool ext = false;       // its firmware sends the Bluetooth time and flags
  bool quick = false;     // heard over a quick link (ESP-NOW or cable), not only long range
};

class Partners {
 public:
  static constexpr int MAX = 16;
  static constexpr uint32_t GONE_FAST = 1500, GONE = 15500, GONE_SLOW = 200000;

  // A check-in arrived (already authenticated). True if the board had been away: fills in `d`.
  bool onBeat(uint32_t node, const Message& m, bool quick, uint32_t now, Drop& d);
  // Any other message: proof of life, but only a check-in ends a dropout.
  void onOther(uint32_t node, bool quick, uint32_t now);
  // Silent for longer than it should be.
  bool gone(const Partner& p, uint32_t now) const { return now - p.lastAt > limit(p); }

  // At least one board is being heard right now.
  bool anyUp(uint32_t now) const {
    for (int i = 0; i < n_; i++) if (!gone(p_[i], now)) return true;
    return false;
  }

  int count() const { return n_; }
  const Partner& at(int i) const { return p_[i]; }
  void clear() { n_ = 0; }

 private:
  Partner p_[MAX];
  int n_ = 0;
  static uint32_t limit(const Partner& p) { return !p.quick ? GONE_SLOW : (p.flags & HB_FAST) ? GONE_FAST : GONE; }
  int find(uint32_t node) const;
};

}  // namespace ratcomms
