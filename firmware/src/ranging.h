// Measuring how far away partner boards are, one after another: ask each to get ready, let the radio find it,
// time the signal a few times and keep the middle reading. Only decides what to do next; main.cpp does it.
// Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>

namespace ratcomms {

struct RangeResult {
  enum State : uint8_t { WAITING = 0, OK = 1, SILENT = 2, FAILED = 3 };  // silent: never answered (off, out of range, older firmware)
  uint32_t node = 0, cm = 0, spread = 0, at = 0;   // spread: between the shortest and longest reading
  uint8_t state = WAITING, n = 0;
};

class RangeJob {
 public:
  static constexpr int MAX = 8;
  enum Do { DO_NOTHING, DO_ASK, DO_FIND, DO_TIME, DO_END, DO_NEXT };

  // hold: more will follow, so one good reading is enough and the far board stays ready.
  void start(const uint32_t* nodes, int n, bool hold, uint16_t seq, uint32_t now);
  void onReady(uint32_t from, uint16_t seq, const uint8_t mac[6], uint8_t channel, uint32_t now);
  void onReport(bool ok, uint32_t cm, uint32_t now);
  Do poll(uint32_t now);

  bool busy() const { return step_ != IDLE; }
  bool hold() const { return hold_; }
  uint32_t node() const { return r_[cur_].node; }
  uint16_t seq() const { return (uint16_t)(seq_ + cur_); }
  const uint8_t* mac() const { return mac_; }
  uint8_t channel() const { return ch_; }
  int tries() const { return tries_; }   // timing attempts on this board so far
  int count() const { return n_; }
  const RangeResult& result(int i) const { return r_[i]; }

 private:
  enum Step : uint8_t { IDLE, ASK, FIND, TIME, REPORT, NEXT };
  static constexpr int WANT = 3, ASKS = 8, TRIES = 6;
  RangeResult r_[MAX];
  uint32_t cm_[WANT] = {}, next_ = 0;
  uint8_t mac_[6] = {};
  uint16_t seq_ = 0;
  uint8_t ch_ = 0, asks_ = 0, got_ = 0, tries_ = 0;
  int n_ = 0, cur_ = 0;
  bool hold_ = false, done_ = false;
  Step step_ = IDLE;

  void begin(uint32_t now);
  void finish(uint8_t state, uint32_t now);
  void again(uint32_t now);
};

// A rough distance from signal strength alone, for when the signal can't be timed (a long-range-only
// group, or a board that won't answer the timing). Walls, hills, bodies and antennas move it a lot, so it's
// a wide spread: loCm assumes a cluttered path, hiCm open ground. txDbm: what the far board sends at;
// lora: the long-range radio (antennas usually better, so a little more from the same power).
// Returns false if there's no reading (rssi 0) or it's nonsense.
bool rssiGuess(int rssi, int txDbm, bool lora, uint32_t& loCm, uint32_t& hiCm);

}  // namespace ratcomms
