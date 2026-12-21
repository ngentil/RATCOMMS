// Link drivers (0.36.0): what each way of reaching the other boards can do, in one place.
//
// Normal wireless (ESP-NOW), LoRa and the cable each state their speed, largest frame, delay and power use, and
// the timings that come from them: how often a board checks in, when a quiet partner counts as gone, how fast a
// hold-to-run output stops without its sender, and the gaps between copies. main.cpp sends through the table
// instead of fixed branches, so Bluetooth can go in as a fourth driver.
//
// Nothing anyone can see changes: these are exactly the numbers the firmware has always used (main.cpp checks
// them against the old constants when it's built), and frames, keys and security are untouched.
#pragma once
#include <stdint.h>

namespace ratcomms {

enum LinkId : uint8_t { LINK_ESPNOW = 0, LINK_LORA = 1, LINK_WIRED = 2, LINK_COUNT = 3 };

struct LinkCaps {
  const char* name;       // as in the config's "link" and "wired" (espnow, lora, wired)
  uint32_t kbps;          // roughly how fast
  uint16_t maxFrame;      // the largest frame it carries
  uint16_t delayMs;       // roughly how long one frame takes to arrive
  uint8_t power;          // 0 low, 1 medium, 2 high (radio on air)
  uint32_t beatMs;        // how often a board checks in over it
  uint32_t timeoutMs;     // a partner heard only over it is gone after this long
  uint32_t cutMs;         // a hold-to-run output stops within this of losing its sender (0 = too slow for one)
  uint32_t heldBeatMs;    // while a hold-to-run input is held, it's repeated this often
  uint16_t frameGapMs;    // between the frames of one message (separate keys: one per partner group)
  uint16_t copyGapMs;     // between copies of a message
  uint16_t copyJitterMs;  // plus up to this much at random (shared air: don't talk over each other)
  uint16_t valueGapMs;    // sensor readings: at most once this often between check-ins (0 = only with check-ins)
};

constexpr LinkCaps LINK_CAPS[LINK_COUNT] = {
    // name     kbps  frame delay pwr  beat    timeout  cut  held  fgap cgap jit  value
    {"espnow", 1000, 250, 5, 1, 5000, 15000, 800, 200, 3, 15, 0, 1000},
    {"lora", 2, 250, 300, 2, 60000, 200000, 0, 0, 20, 40, 80, 0},
    {"wired", 115, 250, 2, 0, 5000, 15000, 200, 50, 0, 0, 0, 1000},
};

// The fastest link up decides how quickly things can be noticed; LoRa alone is slow.
inline uint32_t groupTimeoutMs(bool loraOnly) { return LINK_CAPS[loraOnly ? LINK_LORA : LINK_ESPNOW].timeoutMs; }

}  // namespace ratcomms
