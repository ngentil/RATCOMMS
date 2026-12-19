// Item 30 test build: Ratcomms frames between two boards over Bluetooth 5 long range (Coded PHY), by extended
// advertising. The parts here are plain C++ (no Arduino), so they run in the PC tests: the test message inside a
// real sealed Ratcomms frame, putting a frame back together from the radio's reports, and the results.
#pragma once
#include <stdint.h>
#include <stddef.h>

namespace btlink {

constexpr uint8_t KIND_PING = 1, KIND_PONG = 2;
constexpr uint16_t COMPANY = 0xFFFF;  // test company id, as the boards' own adverts use
constexpr uint8_t TAG0 = 'R', TAG1 = 'B';  // after the company id: a Ratcomms Bluetooth link frame

// The test message (plaintext inside the sealed frame). Padded to the size being tested.
struct Msg {
  uint8_t kind = 0;
  uint16_t seq = 0;
  uint32_t from = 0;      // the board that sent this message
  uint32_t sentMs = 0;    // ping: when it went out (the pinger's clock); pong: echoed back
  int8_t heard = 0;       // pong: signal the ping arrived with, dBm (0 = unknown)
};
constexpr size_t MSG_LEN = 14;  // before padding

size_t encodeMsg(const Msg& m, uint8_t* out, size_t cap, size_t padTo);
bool decodeMsg(const uint8_t* in, size_t len, Msg& m);

// Advertising data: one manufacturer data field holding the frame. Returns its length, 0 if it doesn't fit.
size_t wrapAd(const uint8_t* frame, size_t n, uint8_t* out, size_t cap);
// The frame inside advertising data, or nullptr if it isn't one of ours.
const uint8_t* unwrapAd(const uint8_t* ad, size_t n, size_t& frameLen);

// A long advert comes in several reports (chained): puts them back together per advertiser.
class Joiner {
 public:
  static constexpr int SLOTS = 4;
  static constexpr size_t CAP = 300;
  enum Status { COMPLETE = 0, INCOMPLETE = 1, TRUNCATED = 2 };
  // One report. Returns true when `out` holds a whole advert (outLen bytes).
  bool add(const uint8_t addr[6], uint8_t sid, uint8_t status, const uint8_t* data, size_t len, uint32_t nowMs,
           const uint8_t*& out, size_t& outLen);

 private:
  struct Slot {
    uint8_t addr[6] = {};
    uint8_t sid = 0;
    bool used = false;
    uint32_t at = 0;
    size_t n = 0;
    uint8_t buf[CAP];
  };
  Slot s_[SLOTS];
};

// Round trips, losses and the weakest signal each way.
struct Stats {
  uint32_t sent = 0, answered = 0, lost = 0, late = 0, dup = 0;
  uint32_t minMs = 0, maxMs = 0, sumMs = 0;
  int8_t weakestHere = 0, weakestThere = 0;  // pongs as heard here, pings as heard there (dBm, 0 = none yet)
  void answer(uint32_t ms, int8_t here, int8_t there);
  uint32_t avgMs() const { return answered ? sumMs / answered : 0; }
  // Share lost, in tenths of a percent.
  uint32_t lostPermille() const { return sent ? (lost * 1000u + sent / 2) / sent : 0; }
};

// Pings waiting for their pong: answered, timed out (lost), or a pong for one already given up on (late).
class Waiting {
 public:
  static constexpr int MAX = 32;
  void sent(uint16_t seq, uint32_t nowMs);
  // A pong: returns true with the round trip if it was still waiting.
  bool pong(uint16_t seq, uint32_t nowMs, uint32_t& rttMs);
  // Gives up on pings older than timeoutMs. Returns how many.
  int expire(uint32_t nowMs, uint32_t timeoutMs);

 private:
  struct W { uint16_t seq = 0; uint32_t at = 0; bool used = false; };
  W w_[MAX];
};

}  // namespace btlink
