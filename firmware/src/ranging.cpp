#include "ranging.h"
#include <math.h>
#include <string.h>

namespace ratcomms {

static constexpr uint32_t ASK_GAP = 250, FIND_MS = 220, REPORT_MS = 2500, RETRY_GAP = 80;
static constexpr uint32_t SILLY_CM = 200000;  // 2 km: a timing glitch, not a distance

void RangeJob::start(const uint32_t* nodes, int n, bool hold, uint16_t seq, uint32_t now) {
  n_ = n > MAX ? MAX : n;
  for (int i = 0; i < n_; i++) {
    r_[i] = RangeResult();
    r_[i].node = nodes[i];
    r_[i].at = now;
  }
  hold_ = hold;
  seq_ = seq;
  cur_ = 0;
  if (n_) begin(now);
}

void RangeJob::begin(uint32_t now) {
  asks_ = got_ = tries_ = 0;
  step_ = ASK;
  next_ = now;
}

void RangeJob::finish(uint8_t state, uint32_t now) {
  RangeResult& r = r_[cur_];
  r.state = state;
  r.n = got_;
  r.at = now;
  if (state == RangeResult::OK) {  // the middle one, so a single odd reading can't throw it out
    for (int i = 1; i < got_; i++)
      for (int k = i; k > 0 && cm_[k] < cm_[k - 1]; k--) {
        uint32_t t = cm_[k];
        cm_[k] = cm_[k - 1];
        cm_[k - 1] = t;
      }
    r.cm = cm_[(got_ - 1) / 2];
    r.spread = cm_[got_ - 1] - cm_[0];
  }
  step_ = NEXT;
  done_ = false;
}

void RangeJob::again(uint32_t now) {
  if (got_ >= (hold_ ? 1 : WANT)) return finish(RangeResult::OK, now);
  if (tries_ >= TRIES) return finish(got_ ? RangeResult::OK : RangeResult::FAILED, now);
  step_ = TIME;
  next_ = now + RETRY_GAP;
}

void RangeJob::onReady(uint32_t from, uint16_t seq, const uint8_t mac[6], uint8_t channel, uint32_t now) {
  if (step_ != ASK || from != node() || seq != this->seq()) return;
  memcpy(mac_, mac, 6);
  ch_ = channel;
  step_ = FIND;
  next_ = now;
}

void RangeJob::onReport(bool ok, uint32_t cm, uint32_t now) {
  if (step_ != REPORT) return;
  if (ok && cm < SILLY_CM) cm_[got_++] = cm;
  again(now);
}

RangeJob::Do RangeJob::poll(uint32_t now) {
  if (step_ == IDLE) return DO_NOTHING;
  if (step_ == NEXT) {  // two steps, so the caller still sees which board is finished
    if (!done_) {
      done_ = true;
      return DO_NEXT;
    }
    if (++cur_ >= n_) {
      cur_ = n_ - 1;
      step_ = IDLE;
    } else {
      begin(now);
    }
    return DO_NOTHING;
  }
  if ((int32_t)(now - next_) < 0) return DO_NOTHING;
  switch (step_) {
    case ASK:
      if (asks_ >= ASKS) {
        finish(RangeResult::SILENT, now);
        return DO_NOTHING;
      }
      asks_++;
      next_ = now + ASK_GAP;
      return DO_ASK;
    case FIND:
      step_ = TIME;
      next_ = now + FIND_MS;
      return DO_FIND;
    case TIME:
      tries_++;
      step_ = REPORT;
      next_ = now + REPORT_MS;
      return DO_TIME;
    case REPORT:
      again(now);
      return DO_END;
    default: return DO_NOTHING;
  }
}

bool rssiGuess(int rssi, int txDbm, bool lora, uint32_t& loCm, uint32_t& hiCm) {
  if (rssi >= 0 || rssi < -150) return false;
  // Signal at 1 m: the power sent, less about 40 dB of free space at 1 m and losses in small antennas.
  double at1m = txDbm - (lora ? 38.0 : 44.0);
  double loss = at1m - rssi;
  if (loss < 0) loss = 0;
  // Path loss exponent: 2 in the open, about 3.5 through walls and clutter.
  double hi = 100.0 * pow(10.0, loss / 20.0), lo = 100.0 * pow(10.0, loss / 35.0);
  if (hi > 50000000.0) hi = 50000000.0;  // 500 km: past that it means nothing
  if (lo > hi) lo = hi;
  loCm = (uint32_t)lo;
  hiCm = (uint32_t)hi;
  return true;
}

}  // namespace ratcomms
