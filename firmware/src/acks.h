// Acknowledged events: a sender keeps each input event until a receiver that acts on it answers
// "done, output switched", and sends it again if no answer comes. Also remembers which boards have
// proved they're live since this board powered up (see MSG_HELLO in packet.h).
// Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>

namespace ratcomms {

class AckTracker {
 public:
  static constexpr int MAX_PENDING = 8;

  // A new event went out. intervalMs: wait this long for an answer before sending again; tries: how many
  // times to send it again at most.
  void add(uint16_t seq, uint8_t ch, uint8_t value, uint32_t now, uint32_t intervalMs, uint8_t tries);
  // An answer came for this event. Returns true if it was still waiting.
  bool onAck(uint16_t seq, uint8_t ch, uint8_t value);
  // Returns true (once per send) if an event is due to go out again; fills in what to send.
  bool due(uint32_t now, uint16_t& seq, uint8_t& ch, uint8_t& value);
  // Same, and how long ago it was first sent (so receivers can line their timing up with the first copy).
  bool due(uint32_t now, uint16_t& seq, uint8_t& ch, uint8_t& value, uint32_t& age);

  uint32_t sent() const { return sent_; }          // events that wanted an answer
  uint32_t acked() const { return acked_; }        // ...and got one
  uint32_t unanswered() const { return missed_; }  // ...and gave up after every retry
  uint32_t resends() const { return resends_; }

 private:
  struct P {
    bool used = false;
    uint16_t seq = 0;
    uint8_t ch = 0, value = 0, left = 0;
    uint32_t next = 0, interval = 0, first = 0;
  };
  P p_[MAX_PENDING];
  uint32_t sent_ = 0, acked_ = 0, missed_ = 0, resends_ = 0;
};

// Boards that answered this power-up's hello: until a board has, its heartbeats could be old ones
// recorded and played back, so they're ignored.
class LiveSet {
 public:
  static constexpr int MAX = 16;
  bool has(uint32_t id) const;
  void add(uint32_t id);
  void clear() { n_ = 0; }
  int count() const { return n_; }

 private:
  uint32_t ids_[MAX] = {};
  int n_ = 0;
};

}  // namespace ratcomms
