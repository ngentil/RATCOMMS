// What last switched each output on, when, and how many times since power-up (0.46.0): for the app's Outputs page.
// Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>

namespace ratcomms {

class OutLog {
 public:
  static constexpr int MAX = 16;
  static constexpr uint32_t RECENT_MS = 3000;  // an event this fresh is why it switched
  static constexpr uint32_t REST_MS = 2500;    // off this long: the next time on is a new one, not the next flash
  enum Kind : uint8_t { BY_NOBODY, BY_INPUT, BY_APP, BY_TIME, BY_AI };
  struct By {
    Kind kind = BY_NOBODY;
    uint32_t node = 0;  // BY_INPUT: whose switch, and which one
    uint8_t in = 0;
  };

  void clear() { for (Out& o : o_) o = Out(); }

  // Something asked for this output just now. Only when it asks for "on" (a press, not letting go).
  void asked(uint8_t ch, Kind k, uint32_t node, uint8_t in, uint32_t now) {
    if (ch < 1 || ch > MAX) return;
    Out& o = o_[ch];
    o.ask.kind = k;
    o.ask.node = node;
    o.ask.in = in;
    o.askAt = now;
    o.fresh = true;
  }
  // The output's real state, every loop. True when it has just come on as something new (not another flash): then tell by() why,
  // unless why(ch) already knows.
  bool level(uint8_t ch, bool on, uint32_t now) {
    if (ch < 1 || ch > MAX) return false;
    Out& o = o_[ch];
    if (on == o.on) return false;
    o.on = on;
    if (!on) {
      o.offAt = now;
      return false;
    }
    bool isNew = !o.count || o.fresh || now - o.offAt >= REST_MS;
    if (!isNew) return false;
    o.count++;
    o.at = now;
    o.by = o.fresh && now - o.askAt < RECENT_MS ? o.ask : By();
    o.fresh = false;
    return true;
  }
  void by(uint8_t ch, const By& b) { if (ch >= 1 && ch <= MAX) o_[ch].by = b; }

  uint32_t count(uint8_t ch) const { return ch >= 1 && ch <= MAX ? o_[ch].count : 0; }
  uint32_t ago(uint8_t ch, uint32_t now) const { return ch >= 1 && ch <= MAX ? now - o_[ch].at : 0; }
  By why(uint8_t ch) const { return ch >= 1 && ch <= MAX ? o_[ch].by : By(); }

 private:
  struct Out {
    bool on = false, fresh = false;
    uint32_t count = 0, at = 0, offAt = 0, askAt = 0;
    By ask, by;
  };
  Out o_[MAX + 1];
};

}  // namespace ratcomms
