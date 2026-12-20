// Radio settings for the whole group at once, and finding the group again (0.34.0). See radio.h.
#include "radio.h"

namespace ratcomms {

constexpr uint32_t ChannelSearch::WAIT_MS[ChannelSearch::STEPS];

void RadioJob::start(uint16_t seq, uint8_t channel, uint8_t lr, const uint32_t* expect, int n, uint32_t now) {
  state_ = ASKING;
  seq_ = seq;
  channel_ = channel;
  lr_ = lr;
  at_ = now + LEAD_MS;
  quickAt_ = slowAt_ = now;
  n_ = 0;
  for (int i = 0; i < n && n_ < MAX; i++) {
    bool dup = false;
    for (int j = 0; j < n_; j++) dup |= node_[j] == expect[i];
    if (dup || !expect[i]) continue;
    node_[n_] = expect[i];
    got_[n_] = false;
    n_++;
  }
}

int RadioJob::answers() const {
  int k = 0;
  for (int i = 0; i < n_; i++) k += got_[i];
  return k;
}

void RadioJob::due(uint32_t now, bool& quick, bool& slow) {
  quick = slow = false;
  if (state_ != ASKING || (int32_t)(at_ - now) < (int32_t)LAST_ASK_MS) return;
  if (n_ > 0 && answers() == n_) return;  // everyone has it
  if ((int32_t)(now - quickAt_) >= 0) {
    quick = true;
    quickAt_ = now + QUICK_GAP;
  }
  if ((int32_t)(now - slowAt_) >= 0) {
    slow = true;
    slowAt_ = now + SLOW_GAP;
  }
}

void RadioJob::acked(uint32_t from, uint16_t seq) {
  if (state_ != ASKING || seq != seq_) return;
  for (int i = 0; i < n_; i++)
    if (node_[i] == from) got_[i] = true;
}

bool RadioJob::finish(uint32_t now, bool& done) {
  done = false;
  if (state_ != ASKING || (int32_t)(now - at_) < 0) return false;
  done = true;
  // Nobody answered: switching alone would cut this board off from all of them, so nothing changes.
  // (A partner that did get it moves anyway and finds its way back with ChannelSearch.)
  if (n_ > 0 && answers() == 0) {
    state_ = CANCELLED;
    return false;
  }
  state_ = SWITCHED;
  return true;
}

bool RadioWait::take(uint32_t from, uint16_t seq, uint8_t channel, uint8_t lr, uint32_t inMs, uint32_t now) {
  if ((pending_ || any_) && from == from_ && seq == seq_) return false;
  pending_ = true;
  from_ = from;
  seq_ = seq;
  channel_ = channel;
  lr_ = lr;
  at_ = now + inMs;
  return true;
}

bool RadioWait::due(uint32_t now, uint8_t& channel, uint8_t& lr) {
  if (!pending_ || (int32_t)(now - at_) < 0) return false;
  pending_ = false;
  any_ = true;
  channel = channel_;
  lr = lr_;
  return true;
}

int QuickPartners::find(uint32_t node) const {
  for (int i = 0; i < n_; i++)
    if (node_[i] == node) return i;
  return -1;
}

bool QuickPartners::heard(uint32_t node, uint32_t now) {
  int i = find(node);
  if (i >= 0) {
    at_[i] = now;
    seen_[i] = true;
    return false;
  }
  if (n_ < MAX) {
    i = n_++;
  } else {  // full: the one heard longest ago (or never this power-up) makes room
    i = 0;
    for (int j = 1; j < n_; j++)
      if (!seen_[j] || (seen_[i] && now - at_[j] > now - at_[i])) i = j;
  }
  node_[i] = node;
  at_[i] = now;
  seen_[i] = true;
  return true;
}

bool QuickPartners::drop(uint32_t node) {
  int i = find(node);
  if (i < 0) return false;
  for (int j = i; j + 1 < n_; j++) {
    node_[j] = node_[j + 1];
    at_[j] = at_[j + 1];
    seen_[j] = seen_[j + 1];
  }
  n_--;
  return true;
}

bool QuickPartners::anyMissing(uint32_t now) const {
  for (int i = 0; i < n_; i++)
    if (quiet(i, now)) return true;
  return false;
}

int QuickPartners::heardNow(uint32_t now) const {
  int k = 0;
  for (int i = 0; i < n_; i++) k += !quiet(i, now);
  return k;
}

void QuickPartners::load(const uint32_t* nodes, int n) {
  n_ = 0;
  for (int i = 0; i < n && n_ < MAX; i++) {
    if (!nodes[i] || find(nodes[i]) >= 0) continue;
    node_[n_] = nodes[i];
    seen_[n_] = false;
    at_[n_] = 0;
    n_++;
  }
}

void ChannelSearch::heard(uint32_t node, uint8_t ch) {
  if (!on_ || !ch || ch != order_[at_]) return;
  for (int i = 0; i < nHeard_; i++)
    if (heard_[i] == node) return;
  if (nHeard_ < MAX_HEARD) heard_[nHeard_++] = node;
}

ChannelSearch::Step ChannelSearch::end(uint32_t now, uint8_t moved) {
  Step s;
  on_ = false;
  quietSince_ = now;
  s.ended = true;
  s.tune = moved ? moved : home_;
  if (moved) {
    s.moved = moved;
    moves_++;
    lastMove_ = moved;
    step_ = 0;
  } else if (step_ < STEPS - 1) {
    step_++;
  }
  return s;
}

ChannelSearch::Step ChannelSearch::poll(uint32_t now, bool allowed, uint8_t home, bool missing, int atHome) {
  Step s;
  if (!on_) {
    if (!missing) {  // everyone it knows is here: nothing to look for
      quietSince_ = now;
      step_ = 0;
      return s;
    }
    if (!allowed) return s;
    uint32_t wait = WAIT_MS[step_ < STEPS ? step_ : STEPS - 1];
    if (now - quietSince_ < wait) return s;
    if (home < 1 || home > CHANNEL_MAX) home = 1;
    home_ = home;
    atHome_ = atHome;
    n_ = 0;
    for (uint8_t c = 1; c <= CHANNEL_MAX; c++)
      if (c != home) order_[n_++] = c;
    at_ = 0;
    nHeard_ = 0;
    on_ = true;
    looks_++;
    until_ = now + DWELL_MS;
    s.tune = order_[0];
    s.hello = true;
    return s;
  }
  if (!allowed) return end(now, 0);  // something else needs the radio: back home, try again later
  if ((int32_t)(now - until_) < 0) return s;
  if (nHeard_ > atHome_) return end(now, order_[at_]);  // more of its partners here than at home
  if (++at_ >= n_) return end(now, 0);  // nowhere better: back home, and wait longer before the next look
  nHeard_ = 0;
  until_ = now + DWELL_MS;
  s.tune = order_[at_];
  s.hello = true;
  return s;
}

}  // namespace ratcomms
