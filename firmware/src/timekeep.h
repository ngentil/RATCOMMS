// The board's clock for time of day rules (0.36.0). No Arduino: time is passed in, so it's tested on a PC.
//
// The phone sets it whenever it connects (local time, so no time zones on the board). A board that knows the
// time passes it on, sealed like every other message, to boards of its group that check in saying they don't,
// so only one board has to know it. A board that lost power gets it back from the others without a phone.
#pragma once
#include <stdint.h>

namespace ratcomms {

class TimeKeep {
 public:
  enum From : uint8_t { NONE = 0, PHONE = 1, GROUP = 2 };

  // local: seconds since 1 Jan 2020, local time. now: the board's millis().
  void set(uint32_t local, uint32_t now, From from) {
    base_ = local;
    at_ = now;
    from_ = from;
  }
  // A partner's time is taken by a board that has none, or only one passed on by the group (so a phone setting
  // one board after a clock change reaches the others). A time the phone set itself is never moved by a partner.
  bool offer(uint32_t local, uint32_t now) {
    if (from_ == PHONE) return false;
    set(local, now, GROUP);
    return true;
  }
  void forget() { from_ = NONE; }
  bool known() const { return from_ != NONE; }
  From from() const { return from_; }
  // Call now and then (more often than every 49 days): keeps millis() wrapping round from moving the clock.
  void keep(uint32_t now) {
    uint32_t sec = since(now);
    if (sec < 86400) return;
    base_ += sec;
    at_ += sec * 1000;
  }
  uint32_t local(uint32_t now) const { return base_ + since(now); }
  // Minutes since local midnight, -1 = not known.
  int minuteOfDay(uint32_t now) const { return known() ? (int)((local(now) / 60) % 1440) : -1; }
  // Day of the week, 0 = Monday ... 6 = Sunday, -1 = not known (schedules, item 46). 1 Jan 2020 was a Wednesday.
  int weekday(uint32_t now) const { return known() ? (int)((local(now) / 86400 + 2) % 7) : -1; }

 private:
  // The clock can be set a few milliseconds after the main loop read "now" for this pass. That's 0 s ago, not 49 days (0.45.2:
  // a phone setting the time over Bluetooth could move the clock on by 49.7 days).
  uint32_t since(uint32_t now) const { return (int32_t)(now - at_) < 0 ? 0 : (now - at_) / 1000; }
  uint32_t base_ = 0, at_ = 0;
  From from_ = NONE;
};

// Who's been told the time lately, so a board that keeps checking in without it isn't sent it on every check-in.
class TimeShare {
 public:
  static constexpr int MAX = 16;
  static constexpr uint32_t GAP_MS = 30000;  // at most once every 30 s to each board
  bool due(uint32_t node, uint32_t now) {
    int free = -1, oldest = 0;
    for (int i = 0; i < MAX; i++) {
      if (node_[i] == node && used_[i]) {
        if ((int32_t)(now - at_[i]) < (int32_t)GAP_MS) return false;
        at_[i] = now;
        return true;
      }
      if (!used_[i] && free < 0) free = i;
      if (used_[i] && (int32_t)(at_[i] - at_[oldest]) < 0) oldest = i;
    }
    int k = free >= 0 ? free : oldest;
    node_[k] = node;
    at_[k] = now;
    used_[k] = true;
    return true;
  }

 private:
  uint32_t node_[MAX] = {}, at_[MAX] = {};
  bool used_[MAX] = {};
};

}  // namespace ratcomms
