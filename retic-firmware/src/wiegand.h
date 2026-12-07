// Wiegand decoding and card / PIN matching (no Arduino code, so it is tested on the PC).
#pragma once
#include <stddef.h>
#include <stdint.h>

namespace wg {

struct Read {
  uint8_t bits = 0;      // how many bits arrived
  uint64_t raw = 0;      // all bits, first bit = most significant
  bool isKey = false;    // a keypad key (4 or 8 bit burst)
  char key = 0;          // '0'-'9', '*', '#'
  bool parityOk = false; // only meaningful for 26 / 34 bit
  uint64_t data = 0;     // card number bits without parity (26 → 24 bits, 34 → 32 bits, else raw)
  uint8_t dataBits = 0;
  uint32_t facility = 0, card = 0;  // 26-bit split (8 + 16) / 34-bit split (16 + 16)
};

// Decodes a finished burst. Returns false for noise (fewer than 4 bits or more than 64).
bool decode(uint64_t raw, uint8_t bits, Read& r);

// A card known from its NFC UID (up to 10 bytes, as read by a phone).
struct Card {
  uint8_t uid[10];
  uint8_t len;
};

// True if what a Wiegand reader sent is this card. Readers send part of the UID: the first or
// last 3 / 4 bytes, in either byte order; the full UID for 56-bit (7 byte) readers.
bool matches(const Read& r, const Card& c);

// PIN entry from keypad keys: '*' clears, '#' finishes. Returns true when a code is complete
// (copied to `out`, up to outCap-1 digits, nul-terminated).
struct Pin {
  char buf[16];
  uint8_t n = 0;
  uint32_t lastMs = 0;
  bool key(char k, uint32_t now, char* out, size_t outCap);
};

}  // namespace wg
