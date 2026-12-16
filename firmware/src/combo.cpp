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
  debKnown_ = false;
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
  const bool timedHold = c_.timed && s.presses == 0;
  bool raw;
  if (!read(s.ref, raw)) {
    reset();
    return false;
  }
  // Debounce: the input only changes once it has been steady for 80 ms, so contact bounce, a flickering
  // wire or a bumped switch never adds a press. Letting go of a timed hold needs 150 ms (short dropouts).
  if (!debKnown_) {
    debKnown_ = true;
    deb_ = raw_ = raw;
    rawAt_ = now;
  }
  if (raw != raw_) {
    raw_ = raw;
    rawAt_ = now;
  }
  uint32_t edgeAt = now;
  if (raw_ != deb_ && now - rawAt_ >= ((timedHold && deb_ && holdFrom_) ? DROPOUT_MS : STEADY_MS)) {
    deb_ = raw_;
    edgeAt = rawAt_;  // when it really changed
  }
  const bool on = deb_;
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
    if (!(timedHold && (on || holdFrom_)) && now - lastEdge_ > limit) {
      reset();
      return false;
    }
  }
  bool done = false;
  if (on && !prev_ && !started_) {
    started_ = true;
    startAt_ = edgeAt;
  }
  if (!timedHold) {
    // Presses, or (order only) a hold of any length counted as one press.
    uint8_t need = s.presses ? s.presses : 1;
    if (on && !prev_) {
      count_++;
      lastEdge_ = now;
      if (count_ >= need) done = true;
    }
  } else {
    uint32_t slack = s.holdMs / 4 > SLACK_MS ? s.holdMs / 4 : SLACK_MS;
    uint32_t lo = s.holdMs > slack ? s.holdMs - slack : 0, hi = s.holdMs + slack;
    if (on && !prev_) holdFrom_ = edgeAt ? edgeAt : 1;
    if (s.keep) {
      // Kept held: done once it's been held long enough (it must then stay on until the end).
      if (on && holdFrom_ && now - holdFrom_ >= lo) done = true;
    } else if (!on && prev_ && holdFrom_) {
      uint32_t held = edgeAt - holdFrom_;
      if (held < lo || held > hi) {
        reset();
        return false;
      }
      done = true;
    }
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
  debKnown_ = false;
  lastEdge_ = now;
  if (step_ >= c_.nStep) {
    reset();
    return true;
  }
  // The next step must start from released, unless it's a kept input (already on, and staying on).
  return false;
}

}  // namespace ratcomms
