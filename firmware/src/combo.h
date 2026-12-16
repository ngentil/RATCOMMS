// Switch combos: a sequence of presses and holds on a site's own switches (horn, light switches, ...),
// optionally only while other inputs are in a given state (ignition on, clutch in). Used for Ghost Start
// (outputs locked until the sequence is done), to open pairing and to clear paired phones.
// Steps can be on different boards' inputs, so a sequence can be made to need two people.
// Plain C++ so it runs in PC tests.
#pragma once
#include <stdint.h>

namespace ratcomms {

struct ComboRef {
  uint32_t src = 0;   // node id of the board the input is on (this board or a partner)
  uint8_t in = 0;     // input channel 1-16
};

struct ComboCond {
  ComboRef ref;
  bool want = true;   // must stay on (true) or off (false) for the whole combo
};

struct ComboStep {
  ComboRef ref;
  uint8_t presses = 0;   // > 0: press this input this many times
  uint32_t holdMs = 0;   // else: hold it on for this long
  bool keep = false;     // once done, it must stay on until the whole sequence is finished
};

struct Combo {
  static constexpr int MAX = 16;   // per list: one per input at most
  ComboCond cond[MAX];
  int nCond = 0;
  ComboStep step[MAX];
  int nStep = 0;
  uint32_t pressGapMs = 0;  // max gap between presses of one step (0 = 1.5 s)
  uint32_t stepGapMs = 0;   // max wait for the next step to start (0 = 4 s)
  uint32_t totalMs = 0;     // the whole sequence must be done within this (0 = no limit)
  bool timed = false;       // false: order only (a hold step is one press of any length); true: holds must match
  bool used() const { return nStep > 0; }
};

// Reads an input: returns false if unknown (a partner board not heard yet), else sets `on`.
typedef bool (*ComboRead)(const ComboRef& r, bool& on);

class ComboWatch {
 public:
  static constexpr uint32_t PRESS_GAP_MS = 1500;  // max gap between presses of one step
  static constexpr uint32_t STEP_GAP_MS = 4000;   // max wait for the next step to start
  static constexpr uint32_t STEADY_MS = 80;       // a change only counts once the switch has been steady this long
  static constexpr uint32_t DROPOUT_MS = 150;     // a held switch may drop out this long without breaking the hold
  static constexpr uint32_t SLACK_MS = 500;       // timed holds: within this or 25% of the time, whichever is more

  void configure(const Combo& c);
  // Call often. Returns true once, the moment the whole combo has been done.
  bool update(uint32_t now, ComboRead read);
  int stepIndex() const { return step_; }   // for tests

 private:
  Combo c_;
  int step_ = 0;
  uint8_t count_ = 0;
  bool prev_ = false;      // last state of the current step's input
  bool prevKnown_ = false;
  uint32_t lastEdge_ = 0;  // last press (or step start) time
  uint32_t holdFrom_ = 0;
  bool armed_ = false;     // the conditions held and the first input was seen released
  bool started_ = false;   // the first step has begun (for totalMs)
  uint32_t startAt_ = 0;
  bool debKnown_ = false;  // debounce of the current step's input
  bool deb_ = false, raw_ = false;
  uint32_t rawAt_ = 0;
  void reset();
};

}  // namespace ratcomms
