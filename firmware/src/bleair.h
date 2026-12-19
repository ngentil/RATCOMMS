// Is this board's Bluetooth really on air (advertising, or a phone connected) while it's meant to be open, and
// put it right when it isn't (0.32.0). A board that says "Bluetooth on" must be one a phone can find: the timer
// alone isn't proof. Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>
#include "packet.h"

namespace ratcomms {

class BleAir {
 public:
  static constexpr uint32_t GRACE = 3000;  // meant to be open but not advertising this long: start advertising again
  static constexpr uint32_t TELL_GAP = 500;  // check-ins about a change, at most this often

  // Every loop. open = Bluetooth is meant to be open; linked = a phone is connected; advertising = the Bluetooth
  // library says it is. True when advertising should be started again now (counted in fixes()).
  bool check(bool open, bool linked, bool advertising, uint32_t now);
  // Advertising was (re)started on purpose: give it the full grace before judging it.
  void started(uint32_t now) { since_ = now; waiting_ = true; }

  bool onAir() const { return onAir_; }
  // Tries in a row that didn't bring it back: from the second, restart the whole Bluetooth library, not just advertising.
  uint32_t run() const { return run_; }
  uint32_t fixes() const { return fixes_; }
  // For a check-in: "this firmware says", and whether it's on air.
  uint8_t flags() const { return HB_AIR_KNOWN | (onAir_ ? HB_AIR : 0); }
  // True once each time on air changes, so the other boards hear it straight away (not more than every TELL_GAP).
  bool tell(uint32_t now);

 private:
  bool onAir_ = false, told_ = false, waiting_ = false, toldOnce_ = false;
  uint32_t since_ = 0, toldAt_ = 0, fixes_ = 0, run_ = 0;
};

inline bool BleAir::check(bool open, bool linked, bool advertising, uint32_t now) {
  onAir_ = open && (linked || advertising);
  if (!open || onAir_) {
    waiting_ = false;
    if (onAir_) run_ = 0;
    return false;
  }
  if (!waiting_) {
    waiting_ = true;
    since_ = now;
    return false;
  }
  if (now - since_ < GRACE) return false;
  since_ = now;  // and give the restart its own grace
  fixes_++;
  run_++;
  return true;
}

inline bool BleAir::tell(uint32_t now) {
  if (onAir_ == told_) return false;
  if (toldOnce_ && now - toldAt_ < TELL_GAP) return false;
  told_ = onAir_;
  toldAt_ = now;
  toldOnce_ = true;
  return true;
}

}  // namespace ratcomms
