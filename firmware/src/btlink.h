// Bluetooth between boards (item 30): Ratcomms frames carried by Bluetooth 5 long range (Coded PHY) extended adverts,
// beside normal wireless, LoRa and the cable. Same sealed frames, keys, counters, answers and resends as every other
// link: no Bluetooth pairing between boards. Proved first by the bench/ble-link test build.
//
// Plain C++ (no Arduino), tested on the PC: the advert wrapper, putting a long advert back together from the radio's
// chained reports, the queue of frames waiting for the radio, and when a board on the link lets a phone connect.
#pragma once
#include <stdint.h>
#include <stddef.h>

namespace btlink {

constexpr uint16_t COMPANY = 0xFFFF;       // as the boards' own adverts use
constexpr uint8_t TAG0 = 'R', TAG1 = 'B';  // after the company id: a Ratcomms Bluetooth link frame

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

// Frames waiting for the radio: one advert goes out at a time, so sends made close together queue here instead of
// cutting each other off. When full the oldest is dropped (the resends put that right, as on every link).
class TxQueue {
 public:
  static constexpr int MAX = 8;
  static constexpr size_t CAP = 260;
  bool push(const uint8_t* frame, size_t n);
  // The next frame, or nullptr. Taken off the queue.
  const uint8_t* pop(size_t& n);
  int size() const { return n_; }
  void clear() { head_ = n_ = 0; }

 private:
  uint8_t buf_[MAX][CAP];
  size_t len_[MAX] = {};
  int head_ = 0, n_ = 0;
};

// When a board on the Bluetooth link lets a phone in (agreed 19 Dec 2026). The link gets the whole radio, so phone
// Bluetooth is off, except:
// - Safety net: until the two boards have linked this way once, phone Bluetooth opens as normal after each power-up
//   if no partner has answered within SAFETY_MS, so a bad setup can be fixed without a cable. After the first good
//   link (kept in flash) it stays off for good, power cuts included.
// - Interrupt Bluetooth comms: the TX's sequence (or the TX telling its RX boards) pauses the link and lets a phone in
//   for PAUSE_MS. It ends by itself, from "Resume link" in the app, or with a power cut.
class Gate {
 public:
  static constexpr uint32_t SAFETY_MS = 5 * 60 * 1000;
  static constexpr uint32_t PAUSE_MS = 10 * 60 * 1000;
  void begin(bool linkedOnce, uint32_t now) {
    linkedOnce_ = linkedOnce;
    bootAt_ = now;
    pausedUntil_ = 0;
    heard_ = false;
  }
  // A partner answered over the Bluetooth link. True the first time ever: save it.
  bool heard() {
    heard_ = true;
    if (linkedOnce_) return false;
    linkedOnce_ = true;
    return true;
  }
  void pause(uint32_t now, uint32_t ms = PAUSE_MS) { pausedUntil_ = (now + ms) | 1; }
  void resume() { pausedUntil_ = 0; }
  bool paused(uint32_t now) const { return pausedUntil_ && (int32_t)(pausedUntil_ - now) > 0; }
  uint32_t pausedLeftMs(uint32_t now) const { return paused(now) ? pausedUntil_ - now : 0; }
  // The safety net is open: never linked yet, nobody heard this power-up, and 5 minutes have passed.
  bool safetyOpen(uint32_t now) const { return !linkedOnce_ && !heard_ && now - bootAt_ >= SAFETY_MS; }
  // A phone may connect now (the link is paused, or the safety net is open).
  bool phoneAllowed(uint32_t now) const { return paused(now) || safetyOpen(now); }
  // The link runs now (not paused).
  bool linkRuns(uint32_t now) const { return !paused(now); }
  bool linkedOnce() const { return linkedOnce_; }

 private:
  bool linkedOnce_ = false, heard_ = false;
  uint32_t bootAt_ = 0, pausedUntil_ = 0;
};

}  // namespace btlink
