// How a TX paces an RX's new firmware over the air (0.48.0): a few pieces on their way at once, sent again soon after one is lost, and
// slower only while the air is bad. It never needs the RX to be new: every RX since 0.38.0 takes pieces in order, answers each with the
// next byte it wants, and says "out of order" after a gap. Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>

namespace ratcomms {

class RelaySend {
 public:
  static constexpr uint32_t PIECE = 160;       // OTA_PIECE
  static constexpr uint8_t WIN_MAX = 4;        // pieces on their way at once
  static constexpr uint32_t WAIT_MIN = 70;     // no answer for this long: send it again
  static constexpr uint32_t WAIT_MAX = 400;
  static constexpr uint32_t GIVE_UP = 45000;   // under the minute after which an RX before 0.48.0 drops it

  void start(uint32_t at, uint32_t now) {
    base_ = next_ = top_ = at;
    win_ = 1;
    good_ = 0;
    wait_ = WAIT_MIN;
    movedAt_ = sentAt_ = now;
    back_ = idle_ = true;
    misses_ = 0;
  }

  uint32_t got() const { return base_; }  // the RX has everything before this
  uint8_t window() const { return win_; }
  uint8_t misses() const { return misses_; }  // waits in a row that ran out

  // The RX wants `want` next. gap: it said "out of order".
  void answer(uint32_t want, bool gap, uint32_t now) {
    if (want > top_) return;  // never sent that far: not an answer to this
    if (want > base_) {
      base_ = want;
      if (next_ < base_) next_ = base_;  // it had them all along: only the answers were lost
      movedAt_ = sentAt_ = now;
      wait_ = WAIT_MIN;
      misses_ = 0;
      back_ = false;
      if (++good_ >= win_ * 4 && win_ < WIN_MAX) {
        win_++;
        good_ = 0;
      }
    }
    // Every piece after a lost one gets "out of order", so only the first one goes back; the wait covers the rest.
    if (gap && !back_ && want == base_ && next_ > base_) goBack();
  }

  // Called often. True: send `n` bytes from `off` now. end: how far the bytes we hold go.
  bool due(uint32_t end, uint32_t now, uint32_t& off, uint32_t& n) {
    if (base_ >= end) {  // waiting for the phone, not for the RX
      idle_ = true;
      return false;
    }
    if (idle_) {
      idle_ = false;
      movedAt_ = sentAt_ = now;
    }
    if (next_ > base_ && now - sentAt_ >= wait_) {
      goBack();
      if (misses_ < 255) misses_++;
      if (misses_ > 5) wait_ = wait_ * 2 > WAIT_MAX ? WAIT_MAX : wait_ * 2;  // really gone quiet: stop filling the air
    }
    if (next_ >= end || next_ - base_ >= (uint32_t)win_ * PIECE) return false;
    off = next_;
    n = end - next_ < PIECE ? end - next_ : PIECE;
    next_ += n;
    if (next_ > top_) top_ = next_;
    sentAt_ = now;
    return true;
  }

  bool lost(uint32_t now, uint32_t after = GIVE_UP) const { return !idle_ && now - movedAt_ >= after; }

 private:
  void goBack() {
    next_ = base_;
    back_ = true;
    win_ = win_ > 1 ? win_ / 2 : 1;
    good_ = 0;
  }
  uint32_t base_ = 0, next_ = 0, top_ = 0,  // the RX's, the next to send, and the furthest ever sent
           sentAt_ = 0, movedAt_ = 0, wait_ = WAIT_MIN;
  uint8_t win_ = 1, good_ = 0, misses_ = 0;
  bool back_ = true, idle_ = true;
};

}  // namespace ratcomms
