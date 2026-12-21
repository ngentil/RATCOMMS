// Radios switched off for a time from the app (item 32): normal wireless (Wi-Fi, which carries ESP-NOW) or Bluetooth,
// for 60 seconds to 24 hours, then back on by themselves. No Arduino: time is passed in, so it's tested on a PC.
//
// The boards have no clock they can trust across a power cut, so the time left is what counts: it runs down only
// while the board is powered, is saved every minute (and when it's set), and carries on after a power-up from
// what was saved. Turning a radio back on is always allowed.
#pragma once
#include <stdint.h>

namespace ratcomms {

class RadioOff {
 public:
  static constexpr uint32_t MIN_S = 60, MAX_S = 86400;
  static constexpr uint32_t SAVE_EVERY_MS = 60000;
  enum Radio : uint8_t { WIFI = 0, BLE = 1 };

  // At power-up: what was saved (0 = on).
  void load(uint32_t wifiLeftS, uint32_t bleLeftS, uint32_t now) {
    left_[WIFI] = clamp(wifiLeftS);
    left_[BLE] = clamp(bleLeftS);
    at_ = savedAt_ = now;
  }
  // Off for secs (MIN_S to MAX_S), or back on with 0. False if secs is out of range (nothing changes).
  bool set(Radio r, uint32_t secs, uint32_t now) {
    run(now);
    if (secs && (secs < MIN_S || secs > MAX_S)) return false;
    left_[r] = secs;
    dirty_ = true;
    return true;
  }
  bool off(Radio r) const { return left_[r] > 0; }
  uint32_t left(Radio r) const { return left_[r]; }
  // Call often. Counts the time down; true when something should be saved now (every minute while a radio is off,
  // and right after a change or once a time runs out).
  bool tick(uint32_t now) {
    bool was[2] = {off(WIFI), off(BLE)};
    run(now);
    if (was[WIFI] != off(WIFI) || was[BLE] != off(BLE)) dirty_ = true;
    if (dirty_ || ((off(WIFI) || off(BLE)) && now - savedAt_ >= SAVE_EVERY_MS)) {
      dirty_ = false;
      savedAt_ = now;
      return true;
    }
    return false;
  }

 private:
  static uint32_t clamp(uint32_t s) { return s > MAX_S ? MAX_S : s; }
  void run(uint32_t now) {
    uint32_t sec = (now - at_) / 1000;
    if (!sec) return;
    at_ += sec * 1000;
    for (uint32_t& l : left_) l = l > sec ? l - sec : 0;
  }
  uint32_t left_[2] = {0, 0};
  uint32_t at_ = 0, savedAt_ = 0;
  bool dirty_ = false;
};

}  // namespace ratcomms
