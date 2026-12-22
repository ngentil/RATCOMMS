// Radio settings for the whole group at once (0.34.0): moving every board to a new normal wireless (ESP-NOW) channel,
// or long range mode on or off, together, and a board that missed the move finding its group again by itself.
// Plain C++ (no Arduino), so it runs in the PC tests.
//
// The board the phone is connected to asks every partner it hears (MSG_RADIO, sealed like every other message):
// "switch to this in N ms". Each one answers (MSG_ACK, channel 0) and switches at that moment, and so does the
// board that asked, as long as at least one partner answered (or none was there to ask). A board that was off,
// out of range or missed every copy is left on the old channel: it hears nobody, so after a while it looks
// through the channels (ChannelSearch), saying hello on each, and moves to the one where its own group answers.
#pragma once
#include <stdint.h>

namespace ratcomms {

constexpr uint8_t CHANNEL_MAX = 13;     // Wi-Fi channels 1-13 (Australia, Europe; the US stops at 11, see the app)
constexpr uint8_t RADIO_LR_KEEP = 2;    // MSG_RADIO value: leave long range mode as it is (0 = off, 1 = on)

// The board that asks: who has answered, when to send the next copy, and what to do when the moment comes.
class RadioJob {
 public:
  static constexpr int MAX = 16;
  static constexpr uint32_t LEAD_MS = 8000;      // every board switches this long after the first ask
  static constexpr uint32_t LAST_ASK_MS = 1500;  // no copies in the last 1.5 s: an answer must still have time to come back
  static constexpr uint32_t QUICK_GAP = 300;     // a copy over normal wireless or the cable this often
  static constexpr uint32_t SLOW_GAP = 2500;     // and over LoRa this often (it's slow and shared)

  enum State : uint8_t { NONE, ASKING, SWITCHED, CANCELLED };

  void start(uint16_t seq, uint8_t channel, uint8_t lr, const uint32_t* expect, int n, uint32_t now);
  // Copies due now: quick (normal wireless, cable) and/or slow (LoRa). Stops once everyone has answered.
  void due(uint32_t now, bool& quick, bool& slow);
  void acked(uint32_t from, uint16_t seq);
  // At the moment of the switch: true if this board switches too. Afterwards the state says which way it went.
  bool finish(uint32_t now, bool& done);
  uint32_t leftMs(uint32_t now) const { return state_ == ASKING && (int32_t)(at_ - now) > 0 ? at_ - now : 0; }

  State state() const { return state_; }
  uint16_t seq() const { return seq_; }
  uint8_t channel() const { return channel_; }
  uint8_t lr() const { return lr_; }
  int count() const { return n_; }
  uint32_t node(int i) const { return node_[i]; }
  bool answered(int i) const { return got_[i]; }
  int answers() const;

 private:
  State state_ = NONE;
  uint16_t seq_ = 0;
  uint8_t channel_ = 0, lr_ = RADIO_LR_KEEP;
  uint32_t at_ = 0, quickAt_ = 0, slowAt_ = 0;
  uint32_t node_[MAX] = {};
  bool got_[MAX] = {};
  int n_ = 0;
};

// A board that was told: the change waiting for its moment. The same ask (sender + seq) is only taken once,
// however many copies arrive.
class RadioWait {
 public:
  // False if it's a copy of one already taken (still answer it).
  bool take(uint32_t from, uint16_t seq, uint8_t channel, uint8_t lr, uint32_t inMs, uint32_t now);
  // True once, at the moment: channel (0 = leave it) and lr (RADIO_LR_KEEP = leave it) to switch to.
  bool due(uint32_t now, uint8_t& channel, uint8_t& lr);
  bool pending() const { return pending_; }

 private:
  bool pending_ = false;
  uint32_t from_ = 0, at_ = 0;
  uint16_t seq_ = 0;
  bool any_ = false;
  uint8_t channel_ = 0, lr_ = RADIO_LR_KEEP;
};

// The partners this board has heard over normal wireless on its own channel (kept in flash, for its group), and when.
// A partner it knows but hasn't heard for QUIET_MS is missing: maybe it's the one that moved, maybe it's off.
class QuickPartners {
 public:
  static constexpr int MAX = 16;  // as many as a board works with (0.42.0; 8 before)
  static constexpr uint32_t QUIET_MS = 45000;

  // Heard on its own channel. True when the list changed (a new partner): save it.
  bool heard(uint32_t node, uint32_t now);
  // It left the group (wiped): not looked for any more. True when the list changed.
  bool drop(uint32_t node);
  bool has(uint32_t node) const { return find(node) >= 0; }
  bool anyMissing(uint32_t now) const;
  bool missing(int i, uint32_t now) const { return quiet(i, now); }
  int heardNow(uint32_t now) const;  // how many it hears right now
  int count() const { return n_; }
  uint32_t node(int i) const { return node_[i]; }
  void load(const uint32_t* nodes, int n);
  void clear() { n_ = 0; }

 private:
  int find(uint32_t node) const;
  bool quiet(int i, uint32_t now) const { return seen_[i] ? now - at_[i] > QUIET_MS : now >= QUIET_MS; }
  uint32_t node_[MAX] = {}, at_[MAX] = {};
  bool seen_[MAX] = {};
  int n_ = 0;
};

// A board missing partners it knows looks for them on the other channels (main.cpp decides when: it hears none of them,
// or the board its outputs follow is one of the missing, so it has nothing to lose by looking): it may have been off or out of range when the
// group moved, or the partner was. One channel at a time, saying hello on each and listening. It moves only where it
// hears more of its partners than it hears at home, so two boards left behind together still go to the rest of the
// group, and the bigger part of a split group never follows a straggler. The first look comes after QUIET_MS, then
// further apart, so a board whose partner is simply switched off doesn't keep leaving its channel.
class ChannelSearch {
 public:
  static constexpr uint32_t DWELL_MS = 300;  // on each channel: a hello, then listening for the answers
  static constexpr int STEPS = 5;
  static constexpr uint32_t WAIT_MS[STEPS] = {45000, 120000, 300000, 600000, 900000};
  static constexpr int MAX_HEARD = QuickPartners::MAX;

  struct Step {
    uint8_t tune = 0;   // listen on this channel now (0 = stay where it is)
    bool hello = false; // say hello there
    bool ended = false; // the look is over: back home, or moved
    uint8_t moved = 0;  // ...and its partners are on this other channel: save it
  };

  // Every loop. allowed: nothing else needs the radio (no link test, range or survey). home: its own channel.
  // missing: a partner it knows hasn't been heard for a while. home: how many partners it hears at home right now.
  Step poll(uint32_t now, bool allowed, uint8_t home, bool missing, int atHome);
  // A partner it knows (QuickPartners) was heard on channel ch.
  void heard(uint32_t node, uint8_t ch);

  bool searching() const { return on_; }
  uint8_t channel() const { return on_ ? order_[at_] : 0; }
  uint32_t looks() const { return looks_; }
  uint32_t moves() const { return moves_; }
  uint8_t lastMove() const { return lastMove_; }

 private:
  Step end(uint32_t now, uint8_t moved);
  bool on_ = false;
  uint8_t order_[CHANNEL_MAX] = {}, n_ = 0, at_ = 0, home_ = 1;
  uint32_t heard_[MAX_HEARD] = {};
  int nHeard_ = 0, atHome_ = 0;
  uint32_t quietSince_ = 0, until_ = 0, looks_ = 0, moves_ = 0;
  int step_ = 0;
  uint8_t lastMove_ = 0;
};

}  // namespace ratcomms
