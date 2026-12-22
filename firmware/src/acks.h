// Acknowledged events: a sender keeps each input event until every receiver that acts on it answers
// "done, output switched", and sends it again if no answer comes. Which receivers act on an input is
// learned from their answers, so a second RX gets every press too, not only the first one to answer. Also remembers which boards have
// proved they're live since this board powered up (see MSG_HELLO in packet.h).
// Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>

namespace ratcomms {

// How long to wait for an answer before send number n+1 (n = 1 after the first send). Quick links (about
// 10 ms there and back) start fast, then ease off so a busy channel gets a rest; 9 resends cover about 0.6 s.
constexpr uint32_t RESEND_QUICK = 30;
constexpr uint8_t RESEND_QUICK_TRIES = 9;
constexpr uint32_t RESEND_SLOW = 1500;
constexpr uint8_t RESEND_SLOW_TRIES = 3;
// ESP-NOW in long range mode (0.31.0) takes 2 to 4 times longer each way: wait 90 ms, so a slower answer isn't resent for nothing.
constexpr uint32_t RESEND_LR = 90;
inline uint32_t resendGap(uint32_t base, int n) { return base < RESEND_SLOW && n > 4 ? base * 3 : base; }
// With LoRa as well as a quick link, a resend only goes out on LoRa now and then.
inline bool resendSlowToo(uint32_t base, int n) { return base >= RESEND_SLOW || n == 5 || n == 9; }

class AckTracker {
 public:
  static constexpr int MAX_PENDING = 8;

  // A new event went out. intervalMs: wait this long for an answer before sending again; tries: how many
  // times to send it again at most.
  void add(uint16_t seq, uint8_t ch, uint8_t value, uint32_t now, uint32_t intervalMs, uint8_t tries);
  // An answer came for this event. Returns true if it was still waiting. Without a sender, the first
  // answer settles it (as before receivers were told apart).
  bool onAck(uint16_t seq, uint8_t ch, uint8_t value);
  // An answer from this board. The event is done once every board known to act on that input has
  // answered; a board that answers is remembered as acting on it. Returns true if it was still waiting
  // for this board.
  bool onAck(uint16_t seq, uint8_t ch, uint8_t value, uint32_t from);
  // Boards known to act on this input (learned from their answers).
  int users(uint8_t ch) const;
  // A board left the group or was wiped: stop waiting for it.
  void forget(uint32_t from);
  // At power-up: this board acts on that input (remembered in flash), so the first press after a restart
  // waits for every receiver, not only the first to answer.
  void seed(uint32_t from, uint8_t ch) { learn(from, ch); }
  // Returns true (once per send) if an event is due to go out again; fills in what to send.
  bool due(uint32_t now, uint16_t& seq, uint8_t& ch, uint8_t& value);
  // Same, and how long ago it was first sent (so receivers can line their timing up with the first copy).
  bool due(uint32_t now, uint16_t& seq, uint8_t& ch, uint8_t& value, uint32_t& age);
  // Same, and whether this resend should also go out on the slow radio (see resendSlowToo).
  bool due(uint32_t now, uint16_t& seq, uint8_t& ch, uint8_t& value, uint32_t& age, bool& slowToo);

  uint32_t sent() const { return sent_; }          // events that wanted an answer
  uint32_t acked() const { return acked_; }        // ...and got one
  uint32_t unanswered() const { return missed_; }  // ...and gave up after every retry
  uint32_t resends() const { return resends_; }

 private:
  static constexpr int MAX_WAIT = 16;    // receivers one event waits for: as many as a board works with (0.42.0; 8 before)
  static constexpr int MAX_USERS = 256;  // (board, input) pairs remembered: 16 boards on all 16 inputs, 2 KB (0.42.0; 32 before)
  static constexpr uint8_t FORGET_AFTER = 3;  // whole events a board ignored before it's taken off that input
  struct P {
    bool used = false;
    uint16_t seq = 0;
    uint8_t ch = 0, value = 0, left = 0, n = 0, nWait = 0;
    uint32_t next = 0, interval = 0, first = 0;
    uint32_t wait[MAX_WAIT] = {};  // still to answer
  };
  struct U {
    uint32_t id = 0;
    uint8_t ch = 0, misses = 0;
  };
  void learn(uint32_t from, uint8_t ch);
  void done(P& e);
  P p_[MAX_PENDING];
  U u_[MAX_USERS];
  int nU_ = 0;
  uint32_t sent_ = 0, acked_ = 0, missed_ = 0, resends_ = 0;
};

// Boards that answered this power-up's hello: until a board has, its heartbeats could be old ones
// recorded and played back, so they're ignored.
class LiveSet {
 public:
  static constexpr int MAX = 16;
  bool has(uint32_t id) const;
  void add(uint32_t id);
  void drop(uint32_t id);  // it left the group: it must prove itself again
  void clear() { n_ = 0; }
  int count() const { return n_; }

 private:
  uint32_t ids_[MAX] = {};
  int n_ = 0;
};

}  // namespace ratcomms
