#include "chanscan.h"
#include <string.h>

namespace ratcomms {

void ChanScan::start(uint8_t home, uint32_t now) {
  measuring_ = 0;
  home_ = home < 1 || home > CHANNEL_MAX ? 1 : home;
  memset(heardMs_, 0, sizeof heardMs_);
  memset(airUs_, 0, sizeof airUs_);
  nNet_ = 0;
  startAt_ = at_ = now;
  state_ = RUNNING;
}

void ChanScan::endBurst(uint32_t now) {
  if (!measuring_) return;
  heardMs_[measuring_ - 1] += now - at_;
  measuring_ = 0;
  at_ = now;
}

uint8_t ChanScan::poll(uint32_t now) {
  if (state_ != RUNNING) return 0;
  if (measuring_) {
    if ((int32_t)(now - at_) < (int32_t)BURST_MS) return 0;
    bool wasAway = away();
    endBurst(now);
    return wasAway ? home_ : 0;
  }
  if ((int32_t)(now - startAt_) > (int32_t)GIVE_UP_MS) {  // pulled home too often to finish
    state_ = STOPPED;
    return 0;
  }
  if ((int32_t)(now - at_) < (int32_t)HOME_MS) return 0;
  // The channel heard least so far, so the rounds spread out over time.
  int best = -1;
  for (int i = 0; i < CHANNEL_MAX; i++)
    if (heardMs_[i] < TARGET_MS && (best < 0 || heardMs_[i] < heardMs_[best])) best = i;
  if (best < 0) {
    state_ = DONE;
    return 0;
  }
  measuring_ = best + 1;
  at_ = now;
  return measuring_ == home_ ? 0 : measuring_;
}

bool ChanScan::pullHome(uint32_t now) {
  if (!away()) return false;
  endBurst(now);
  return true;
}

bool ChanScan::stop(uint32_t now) {
  if (state_ != RUNNING) return false;
  bool wasAway = away();
  measuring_ = 0;
  at_ = now;
  state_ = STOPPED;
  return wasAway;
}

void ChanScan::onNetwork(const uint8_t bssid[6], uint8_t channel, int rssi) {
  uint8_t on = measuring_;
  if (!on) return;
  if (channel < 1 || channel > CHANNEL_MAX) channel = on;
  int8_t r = rssi < -127 ? -127 : rssi > 0 ? 0 : (int8_t)rssi;
  int weakest = 0;
  for (int i = 0; i < nNet_; i++) {
    if (!memcmp(net_[i].id, bssid, 6)) {
      if (r > net_[i].rssi) net_[i].rssi = r;
      net_[i].ch = channel;
      return;
    }
    if (net_[i].rssi < net_[weakest].rssi) weakest = i;
  }
  int i = nNet_;
  if (i == MAX_NETS) {  // full: a stronger one takes the weakest one's place
    if (net_[weakest].rssi >= r) return;
    i = weakest;
  } else {
    nNet_++;
  }
  memcpy(net_[i].id, bssid, 6);
  net_[i].ch = channel;
  net_[i].rssi = r;
}

uint8_t ChanScan::percent() const {
  if (state_ == DONE) return 100;
  uint32_t t = 0;
  for (uint32_t h : heardMs_) t += h < TARGET_MS ? h : TARGET_MS;
  uint32_t p = t * 100 / (TARGET_MS * CHANNEL_MAX);
  return p > 99 ? 99 : (uint8_t)p;
}

uint8_t ChanScan::networks(uint8_t ch) const {
  int k = 0;
  for (int i = 0; i < nNet_; i++) k += net_[i].ch == ch;
  return (uint8_t)k;
}

// The share of the time something was on the air, plus something for every network that could start talking: more for a
// strong one, less for one on a neighbouring channel (they overlap up to 4 channels away). A strong idle network on the
// same channel counts 15, about the same as 15% of the air in use.
uint8_t ChanScan::busy(uint8_t ch) const {
  static const uint8_t OVERLAP[5] = {100, 75, 50, 25, 10};
  if (ch < 1 || ch > CHANNEL_MAX) return 100;
  uint32_t ms = heardMs_[ch - 1], air = ms ? airUs_[ch - 1] / (ms * 10) : 0;
  if (air > 100) air = 100;
  uint32_t nets = 0;  // in 1/10000 of a full one
  for (int i = 0; i < nNet_; i++) {
    int d = net_[i].ch > ch ? net_[i].ch - ch : ch - net_[i].ch;
    if (d > 4) continue;
    int s = (net_[i].rssi + 95) * 100 / 45;  // -95 dBm = nothing, -50 dBm and stronger = all of it
    s = s < 5 ? 5 : s > 100 ? 100 : s;
    nets += (uint32_t)s * OVERLAP[d];
  }
  uint32_t t = air + nets * 15 / 10000;
  return t > 100 ? 100 : (uint8_t)t;
}

uint32_t frameUs(uint32_t bytes, uint32_t rate10, bool slow) {
  if (!rate10) rate10 = 10;
  return (slow ? 192 : 28) + bytes * 80 / rate10;
}

void ChanAsk::start(uint16_t seq, const uint32_t* partners, int n) {
  n_ = n > MAX ? MAX : n;
  for (int i = 0; i < n_; i++) {
    b_[i] = B();
    b_[i].node = partners[i];
  }
  seq_ = seq;
  at_ = -1;
  on_ = true;
}

void ChanAsk::next(uint32_t now) {
  at_++;
  from_ = heardAt_ = askAt_ = now;
  if (at_ >= n_) on_ = false;
  else b_[at_].state = CHECKING;
}

void ChanAsk::selfDone(bool ok, uint32_t now) {
  if (!on_ || at_ >= 0) return;
  if (ok) next(now);
  else on_ = false;
}

bool ChanAsk::due(uint32_t now, uint32_t& node) {
  if (!on_ || at_ < 0) return false;
  if ((int32_t)(now - heardAt_) > (int32_t)SILENT_MS || (int32_t)(now - from_) > (int32_t)TOO_LONG_MS) {
    b_[at_].state = UNHEARD;
    next(now);
    if (!on_) return false;
  }
  if ((int32_t)(now - askAt_) < 0) return false;
  askAt_ = now + ASK_GAP;
  node = b_[at_].node;
  return true;
}

void ChanAsk::answer(uint32_t from, uint16_t seq, uint8_t step, const uint8_t* busy, const uint8_t* nets, uint32_t now) {
  if (!on_ || at_ < 0 || seq != seq_ || from != b_[at_].node) return;
  heardAt_ = now;
  if (step == CH_RESULT) {
    memcpy(b_[at_].busy, busy, CHANNEL_MAX);
    memcpy(b_[at_].nets, nets, CHANNEL_MAX);
    b_[at_].state = DONE;
  } else if (step == CH_BUSY) {
    b_[at_].state = BUSY;
  } else if (step == CH_STOPPED) {
    b_[at_].state = STOPPED;
  } else {
    return;
  }
  next(now);
}

uint32_t ChanAsk::stop() {
  uint32_t t = on_ && at_ >= 0 ? b_[at_].node : 0;
  if (t) b_[at_].state = STOPPED;
  on_ = false;
  return t;
}

}  // namespace ratcomms
