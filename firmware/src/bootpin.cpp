#include "bootpin.h"

namespace ratcomms {

BootPinReading timeBootPin(const BootPinIo& io, uint32_t timeoutUs) {
  BootPinReading r;
  io.release(io.ctx);
  io.waitUs(io.ctx, 20);
  if (!io.read(io.ctx)) {  // the button is held (or the pin is held low): leave it alone
    r.result = BOOTPIN_HELD;
    return r;
  }
  io.driveLow(io.ctx);
  io.waitUs(io.ctx, BOOTPIN_LOW_US);
  uint32_t t0 = io.micros(io.ctx);
  io.release(io.ctx);
  for (;;) {
    uint32_t dt = io.micros(io.ctx) - t0;
    if (io.read(io.ctx)) {
      r.result = BOOTPIN_OK;
      r.us = dt;
      return r;
    }
    if (dt >= timeoutUs) {
      r.result = BOOTPIN_SLOW;
      r.us = timeoutUs;
      return r;
    }
  }
}

const char* bootPinName(uint8_t result) {
  switch (result) {
    case BOOTPIN_OK: return "ok";
    case BOOTPIN_SLOW: return "slow";
    case BOOTPIN_HELD: return "held";
    case BOOTPIN_USED: return "used";
    case BOOTPIN_OTHER: return "other";
    default: return "none";
  }
}

}  // namespace ratcomms
