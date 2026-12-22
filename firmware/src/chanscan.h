// Which Wi-Fi channel is the quietest here (0.41.0): this board listens on channels 1-13, a short burst at a time, and
// goes back to its group's channel between bursts, so the group keeps working. Then its partners do the same, one after
// another, because the far end of a job can be busy when this end isn't. Nothing here moves anybody: the app shows the
// result, and a move is the ordinary whole-group change (radio.h).
// Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>
#include "radio.h"

namespace ratcomms {

constexpr uint8_t CH_ASK = 0, CH_WORKING = 1, CH_RESULT = 2, CH_BUSY = 3, CH_STOPPED = 4, CH_STOP = 5;  // MSG_CHSCAN steps

// One board's own check.
class ChanScan {
 public:
  static constexpr uint32_t BURST_MS = 60;    // away for this long at most: far less than any lost-link time (800 ms)
  static constexpr uint32_t HOME_MS = 180;    // then at home at least this long
  static constexpr uint32_t TARGET_MS = 180;  // on each channel in all: routers call out about every 100 ms
  static constexpr uint32_t GIVE_UP_MS = 40000;
  static constexpr int MAX_NETS = 48;

  enum State : uint8_t { NONE, RUNNING, DONE, STOPPED };

  void start(uint8_t home, uint32_t now);
  // Every loop. Returns the channel to tune to now, or 0 to stay.
  uint8_t poll(uint32_t now);
  // Something has to go out (or the check is over): true if the radio must be tuned back to home first.
  bool pullHome(uint32_t now);
  // A switch, or something else that needs the radio: over, nothing kept. True if the radio must be tuned home.
  bool stop(uint32_t now);

  // From the radio, while measuring() isn't 0. channel: where the network says it is (0 = it didn't say).
  void onNetwork(const uint8_t bssid[6], uint8_t channel, int rssi);
  void onAir(uint32_t us) { if (measuring_) airUs_[measuring_ - 1] += us; }

  uint8_t measuring() const { return measuring_; }  // the channel being listened to, 0 = none
  bool away() const { return measuring_ && measuring_ != home_; }
  bool running() const { return state_ == RUNNING; }
  State state() const { return state_; }
  uint8_t percent() const;
  uint8_t busy(uint8_t ch) const;      // 0 (silent) to 100, once done
  uint8_t networks(uint8_t ch) const;  // networks on this very channel

 private:
  struct Net { uint8_t id[6]; uint8_t ch; int8_t rssi; };
  void endBurst(uint32_t now);
  volatile uint8_t measuring_ = 0;
  State state_ = NONE;
  uint8_t home_ = 1;
  uint32_t startAt_ = 0, at_ = 0;
  uint32_t heardMs_[CHANNEL_MAX] = {}, airUs_[CHANNEL_MAX] = {};
  Net net_[MAX_NETS] = {};
  int nNet_ = 0;
};

// How long a Wi-Fi frame was on the air, in microseconds. rate10 = its speed in 100 kbit/s, slow = old-style long preamble.
uint32_t frameUs(uint32_t bytes, uint32_t rate10, bool slow);

// The board the phone is connected to: its own check first, then each partner in turn, never two at once.
class ChanAsk {
 public:
  static constexpr int MAX = 16;
  static constexpr uint32_t ASK_GAP = 700, SILENT_MS = 5000, TOO_LONG_MS = 45000;
  enum Board : uint8_t { WAITING, CHECKING, DONE, UNHEARD, BUSY, STOPPED };

  void start(uint16_t seq, const uint32_t* partners, int n);
  void selfDone(bool ok, uint32_t now);                     // this board's own check is over
  bool due(uint32_t now, uint32_t& node);                   // ask this one now
  void answer(uint32_t from, uint16_t seq, uint8_t step, const uint8_t* busy, const uint8_t* nets, uint32_t now);
  uint32_t stop();                                          // the one being asked (tell it to stop), or 0

  bool running() const { return on_; }
  uint16_t seq() const { return seq_; }
  int count() const { return n_; }
  uint32_t node(int i) const { return b_[i].node; }
  Board state(int i) const { return b_[i].state; }
  uint8_t busy(int i, uint8_t ch) const { return b_[i].busy[ch - 1]; }
  uint8_t networks(int i, uint8_t ch) const { return b_[i].nets[ch - 1]; }

 private:
  struct B { uint32_t node; Board state; uint8_t busy[CHANNEL_MAX], nets[CHANNEL_MAX]; };
  void next(uint32_t now);
  B b_[MAX] = {};
  int n_ = 0, at_ = -1;
  bool on_ = false;
  uint16_t seq_ = 0;
  uint32_t from_ = 0, heardAt_ = 0, askAt_ = 0;
};

}  // namespace ratcomms
