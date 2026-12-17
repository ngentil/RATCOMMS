// Long link test: one test message a second for minutes to a day, logged on the board one line per minute
// per receiver. Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stddef.h>
#include <stdint.h>

namespace ratcomms {

constexpr int LT_MAX_RX = 8;
constexpr size_t LT_ROW = 12;    // bytes per row in the log
constexpr size_t LT_GAP = 12;    // bytes per dropout in the log

// One minute of one receiver.
struct LtRow {
  uint16_t minute = 0;
  uint8_t rx = 0;
  uint8_t got = 0, lost = 0, resent = 0;
  uint16_t avgMs = 0, maxMs = 0;
  int8_t rssi = 0, back = 0;     // what it heard us at, what we heard it at (dBm, 0 = unknown)
  bool phone = false;            // a phone was on Bluetooth during this minute
};
void ltPack(const LtRow& r, uint8_t out[LT_ROW]);
void ltUnpack(const uint8_t in[LT_ROW], LtRow& r);

// A dropout (rx < LT_MAX_RX) or this board restarting (rx = LT_SELF).
constexpr uint8_t LT_SELF = 0xFF;
struct LtGap {
  uint32_t startMs = 0, lenMs = 0;   // from the start of the test
  uint16_t linkMs = 0;
  uint8_t rx = 0, flags = 0;         // flags as in Drop
};
void ltPackGap(const LtGap& g, uint8_t out[LT_GAP]);

// Running totals for one receiver.
struct LtSum {
  uint32_t sent = 0, got = 0, lost = 0, resent = 0;
  uint32_t sumMs = 0;
  uint16_t minMs = 0xFFFF, maxMs = 0;
  uint16_t worstMin = 0;
  uint8_t worstLost = 0, worstResent = 0;   // the worst minute so far
};

// Collects one minute for one receiver.
struct LtMinute {
  uint8_t got = 0, lost = 0, resent = 0;
  uint32_t sumMs = 0;
  uint16_t maxMs = 0;
  int32_t rssi = 0, back = 0;
  uint8_t nRssi = 0, nBack = 0;

  void answer(uint16_t ms, bool again, int8_t rssiDbm, int8_t backDbm);
  void miss() { if (lost < 255) lost++; }
  bool empty() const { return !got && !lost; }
  // Closes the minute: fills in the row, adds it to the totals, and starts again.
  LtRow close(uint16_t minute, uint8_t rx, bool phone, LtSum& sum);
};

}  // namespace ratcomms
