#include "combo.h"

namespace ratcomms {

void ComboWatch::configure(const Combo& c) {
  c_ = c;
  reset();
}

void ComboWatch::reset() {
  step_ = 0;
  count_ = 0;
  prevKnown_ = false;
  armed_ = false;
  holdFrom_ = 0;
  started_ = false;
}

bool ComboWatch::update(uint32_t now, ComboRead read) {
  if (!c_.used()) return false;
  // Every condition must hold the whole time, or the combo starts again.
  for (int i = 0; i < c_.nCond; i++) {
    bool on;
    if (!read(c_.cond[i].ref, on) || on != c_.cond[i].want) {
      reset();
      return false;
    }
  }
  // Steps marked "keep" must stay on once done, until the end.
  for (int i = 0; i < step_; i++) {
    if (!c_.step[i].keep) continue;
    bool k;
    if (!read(c_.step[i].ref, k) || !k) {
      reset();
      return false;
    }
  }
  if (started_ && c_.totalMs && now - startAt_ > c_.totalMs) {
    reset();
    return false;
  }
  const ComboStep& s = c_.step[step_];
  bool on;
  if (!read(s.ref, on)) {
    reset();
    return false;
  }
  if (!prevKnown_) {
    // A step only starts from the input being released, so a switch already held doesn't count.
    prev_ = on;
    prevKnown_ = true;
    if (!on) armed_ = true;
    if (step_ == 0) lastEdge_ = now;
    return false;
  }
  if (!armed_) {
    if (!on) armed_ = true;
    prev_ = on;
    return false;
  }
  // Too slow: give up and start again.
  if (step_ > 0 || count_ > 0) {
    uint32_t pressGap = c_.pressGapMs ? c_.pressGapMs : PRESS_GAP_MS;
    uint32_t stepGap = c_.stepGapMs ? c_.stepGapMs : STEP_GAP_MS;
    uint32_t limit = count_ > 0 ? pressGap : stepGap;
    if (!(s.presses == 0 && on) && now - lastEdge_ > limit) {
      reset();
      return false;
    }
  }
  bool done = false;
  if (on && !prev_ && !started_) {
    started_ = true;
    startAt_ = now;
  }
  if (s.presses > 0) {
    if (on && !prev_) {
      count_++;
      lastEdge_ = now;
      if (count_ >= s.presses) done = true;
    }
  } else {
    if (on && !prev_) holdFrom_ = now;
    if (on && holdFrom_ && now - holdFrom_ >= s.holdMs) done = true;
    if (!on) holdFrom_ = 0;
  }
  prev_ = on;
  if (!done) return false;
  // Step finished: move to the next one (which must start from released).
  step_++;
  count_ = 0;
  holdFrom_ = 0;
  prevKnown_ = false;
  armed_ = false;
  lastEdge_ = now;
  if (step_ >= c_.nStep) {
    reset();
    return true;
  }
  // The next step must start from released, unless it's a kept input (already on, and staying on).
  return false;
}

}  // namespace ratcomms
