// Wiring-map logic: turns events and heartbeats from other nodes into output states.
// No Arduino dependencies; time is passed in so it can be tested on a PC.
//
// Vehicle features (Ratwire) are built from the same map entries: flashing indicators with
// auto-cancel, brake-light flash, heater levels, courtesy-light off delays, button gestures
// (short / long / several quick presses) and interlocks (an output only allowed while other
// inputs are in a given state, e.g. starter only with the clutch in or in neutral).
#pragma once
#include <stdint.h>

namespace ratcomms {

enum MapMode : uint8_t {
  MODE_FOLLOW = 0,     // output mirrors the input
  MODE_PULSE = 1,      // input becoming active fires a timed pulse (ms)
  MODE_TOGGLE = 2,     // input becoming active flips the output
  MODE_FLASH = 3,      // input becoming active starts/stops flashing (ms = half period); auto-cancel
  MODE_BRAKE = 4,      // follows the input, but starts with `count` quick flashes (ms = half period)
  MODE_LEVEL = 5,      // each activation steps 0..count; output is a slow 2 s duty cycle (heaters)
  MODE_DELAY_OFF = 6,  // follows the input on, stays on ms after it goes off (courtesy lights)
  MODE_FLASH_HOLD = 7, // flashes while the input is on (car indicator stalk, trailer feeds)
};

enum Gesture : uint8_t {
  GEST_EDGE = 0,   // plain: the input becoming active (or its level, for follow-type modes)
  GEST_SHORT = 1,  // a short press
  GEST_LONG = 2,   // held for LONG_MS
  GEST_MULTI = 3,  // `presses` quick presses in a row
};

// A condition another input must meet for an output to be allowed on.
struct Cond {
  uint32_t src = 0;
  uint8_t in = 0;      // 0 = unused (unless out is set)
  bool want = true;    // input must be active (true) or inactive (false)
  bool any = false;    // part of an "any of these" group (else every one must hold)
  uint8_t out = 0;     // 0.36.0: "while output N of this board is on (want) / off": used instead of src/in
  bool used() const { return in || out; }
};

// Value channels (0.36.0): analogue readings (volts, 4-20 mA) sent in MSG_VALUE, never in the 16-bit input masks.
constexpr uint8_t VALUE_CH_FIRST = 17, VALUE_CH_LAST = 48;
inline bool valueCh(uint8_t ch) { return ch >= VALUE_CH_FIRST && ch <= VALUE_CH_LAST; }

struct MapEntry {
  uint32_t src;    // sending node id
  uint8_t in;      // input channel on the sending node (1-16)
  uint8_t out;     // output channel on this node (1-16)
  MapMode mode;
  uint32_t ms;     // pulse length, flash half period, off delay
  bool invert;     // treat the input as active when it is inactive
  uint8_t gesture = GEST_EDGE;
  uint8_t presses = 2;      // for GEST_MULTI
  uint32_t cancelMs = 0;    // MODE_FLASH: stop by itself after this long (0 = never)
  uint8_t count = 0;        // MODE_BRAKE flashes, MODE_LEVEL levels
  uint8_t other = 0;        // MODE_FLASH: output to stop when this one starts (other indicator)
  bool armed = false;       // only counts while the alarm is armed (see Arm); always a MODE_PULSE entry
  uint32_t offMs = 0;       // turns off by itself after this long (0 = never). Follow and flash-while-held: the
                            // input must be let go and used again; toggle: the next press turns it on again
  static constexpr int MAX_REQ = 16;  // one per input at most
  Cond req[MAX_REQ] = {};
  // Rules (0.36.0). An entry using none of these works exactly as before.
  uint32_t forMs = 0;       // the input must stay on this long before the rule acts (0 = at once)
  int16_t fromMin = -1;     // only from this minute of the day... (-1 = any time)
  int16_t toMin = -1;       // ...until this one (may wrap past midnight). No clock on the board: the rule waits
  bool below = false;       // value rule (in = 17-48): on at or below lo, off at or above hi; else on at or above hi, off at or below lo
  int32_t lo = 0, hi = 0;   // value thresholds, in hundredths of the reading's unit (2000 = 20.00 %)
  bool timed() const { return fromMin >= 0 && toMin >= 0; }
  // Needs the 0.36.0 rule code: held time, time of day or a value channel.
  bool extra() const { return forMs || timed() || valueCh(in); }
};

// A schedule (item 46): switches an output on and off at set times by itself, with no input behind it.
// on == off is never. on > off wraps past midnight: the on day is the one that counts. Needs the clock: with
// none the schedule waits (the output stays as its inputs have it).
struct Sched {
  uint8_t out = 0;          // output channel (1-16)
  int16_t onMin = -1;       // minute of the day it switches on...
  int16_t offMin = -1;      // ...and off
  uint8_t days = 0x7F;      // bit 0 = Monday ... bit 6 = Sunday
};

// What an output does apart from its map entries.
struct OutOpt {
  bool hold = false;        // every board it listens to has gone quiet: stay as it was (else off)
  bool failOn = false;      // ...or switch on (its relay lets go and is wired normally closed)
  uint32_t fastMs = 0;      // > 0: cut it after this long without hearing the sender
  bool fresh = false;       // starter: once cut (or at power-up), stay off until the button is let go and pressed again
  uint32_t tailMs = 0;      // keep running this long after its inputs stop
  uint32_t flashMs = 0;     // > 0: flashes (this half period) while a pulse or its run-on keeps it going (alarm strobe)
  uint8_t opp = 0;          // the opposite output (winch in / winch out): both wanted at once = both off
  uint32_t maxMs = 0;       // starter: stops after running this long, then needs a fresh press (0 = no limit)
  // Starter: the engine-running signal (runIn 0 = none). Running when pressed: nothing happens. Starts running while
  // cranking: it stops and needs a fresh press. Signal missing (its board silent): it only runs once held OVERRIDE_MS.
  uint32_t runSrc = 0;
  uint8_t runIn = 0;
  bool runWant = true;      // the engine is running when that input is in this state
};

// Arming: one switch (on = armed) with time to get out and time to disarm on the way in.
struct Arm {
  uint32_t src = 0;
  uint8_t in = 0;           // 0 = no arming: armed entries never fire
  uint32_t exitMs = 30000, entryMs = 30000;
};
enum ArmState : uint8_t { ARM_OFF = 0, ARM_EXIT = 1, ARM_ON = 2, ARM_ENTRY = 3 };

class Router {
 public:
  static constexpr int MAX_MAPS = 40;
  static constexpr int MAX_OUTPUTS = 16;
  static constexpr int MAX_SOURCES = 16;
  static constexpr int MAX_BUTTONS = 16;
  static constexpr uint32_t LONG_MS = 600;   // a press this long is a long press
  static constexpr uint32_t GAP_MS = 350;    // presses closer than this count as one gesture
  static constexpr uint32_t OVERRIDE_MS = 5000;  // starter with its running signal missing: hold this long to crank

  // Replaces the map. All outputs start off (their safe state) until their source is heard.
  void configure(const MapEntry* maps, int n, uint32_t timeoutMs);

  // Call after configure().
  void setOut(uint8_t ch, const OutOpt& o);
  // Changes how quickly a fast output stops without hearing its sender (a cable link can be quicker).
  void setFastMs(uint8_t ch, uint32_t ms);
  void setArm(const Arm& a);
  ArmState armState() const { return armState_; }

  void onEvent(uint32_t src, uint16_t seq, uint8_t ch, bool active, uint16_t inputs, uint32_t now);
  // The same, for an event that really happened ageMs ago (a resend): flashing starts from then, so every
  // receiver of one press flashes in step, whichever copy reached it.
  void onEvent(uint32_t src, uint16_t seq, uint8_t ch, bool active, uint16_t inputs, uint32_t now, uint32_t ageMs);
  // Some map entry here listens to this board at all (the link test is answered for any of its inputs).
  bool hasSource(uint32_t src) const;
  void onHeartbeat(uint32_t src, uint16_t inputs, uint32_t now);
  // Call often: ends pulses, flashes and delays, finishes gestures, drops silent sources.
  void tick(uint32_t now);
  // Item 30: every source counts as lost now (the Bluetooth link paused): outputs go to their lost-link setting.
  void loseAll(uint32_t now);

  bool output(uint8_t ch) const;   // desired state for output channel ch (1-16), as of the last call
  // The starter is waiting: running signal missing and not held long enough yet, or the engine is running.
  bool starterBlocked(uint8_t ch) const;
  bool fault() const;              // some mapped source is silent or never heard
  bool sourceOnline(uint32_t src) const;
  // Some map entry here acts on this input of that board (so this board should answer its events).
  bool listens(uint32_t src, uint8_t in) const;
  // Every output's state as bits (bit n-1 = output n on).
  uint16_t outputMask() const;
  // Last known input bits (bit n-1 = input n) of a source this map listens to. False if not heard yet.
  bool inputs(uint32_t src, uint16_t& mask) const;
  // Changes one entry's timings (ms, cancel, count, presses) without resetting any output.
  void retune(int i, const MapEntry& m);

  // 0.45.0: somebody asked for this output through the TX and a gateway (item 57). It's one more thing asking, never a way round the
  // rest: interlocks, the opposite output, auto-off and losing the sender all still count, and the last thing asked for wins, so
  // using a switch takes over again. Never starters, hold-to-run outputs, flashers or anything the alarm works.
  // If a rule holds it off (or on) right now nothing changes, now or later.
  enum Remote : uint8_t { REM_OK, REM_CANT, REM_STOPPED, REM_PULSE };  // pulse: it goes off by itself, so only "on" can be asked for
  Remote remote(uint8_t ch, bool on, uint32_t now);
  bool remoteCan(uint8_t ch) const;

  // 0.36.0: the board's clock as minutes since local midnight (-1 = not set: time of day rules wait).
  void setClock(int minuteOfDay) { clock_ = minuteOfDay; }
  // Item 46: the same with the day of the week (0 = Monday, -1 = not known), for schedules.
  void setClock(int minuteOfDay, int weekday) { clock_ = minuteOfDay; day_ = weekday; }
  static constexpr int MAX_SCHED = 16;
  void setSchedules(const Sched* s, int n);
  // The schedule has this output on right now (false with no clock).
  bool scheduled(uint8_t ch) const;
  int clock() const { return clock_; }
  // 0.36.0: a reading from a source's value channel (17-48), in hundredths of its unit.
  void onValue(uint32_t src, uint8_t ch, int32_t value, uint32_t now);
  bool value(uint32_t src, uint8_t ch, int32_t& v) const;
  // A rule is waiting on something it can't have yet (time of day with no clock).
  bool waitingForClock() const;  // ...schedules too

 private:
  struct Source {
    uint32_t id = 0;
    bool used = false;
    bool heard = false;
    uint32_t lastSeen = 0;
    bool hasSeq = false;
    uint16_t lastSeq = 0;
    uint16_t inputs = 0;
    bool known = false;        // inputs has been set at least once
    static constexpr int MAX_VALUES = 8;
    uint8_t valCh[MAX_VALUES] = {};   // value channels heard from it (0 = free slot)
    int32_t val[MAX_VALUES] = {};
  };
  struct Out {
    bool on = false;           // toggled, flashing, level or delayed part
    bool held = false;         // some follow / flash-while-held input is on right now
    bool heldFlash = false;    // ...and that one flashes
    bool blocked = false;      // fast outputs: wait for the input to be seen off first
    bool was = false;          // it was running at the last tick (for tailMs)
    bool tailing = false;
    uint32_t tailEnd = 0;
    bool okLast = true;        // interlocks held at the last tick with the sender online (for hold)
    bool pulsing = false;
    uint32_t pulseEnd = 0;
    bool flashing = false;
    uint32_t flashHalf = 375;
    uint32_t flashUntil = 0;   // 0 = no auto-cancel
    uint32_t flashFrom = 0;    // flashing (or flash-while-held) started then: the phase counts from it
    bool braking = false;
    uint32_t brakeStart = 0, brakeHalf = 60;
    uint8_t brakeFlashes = 0;
    uint8_t level = 0, levels = 0;
    uint32_t offAt = 0;        // MODE_DELAY_OFF / toggle auto-off: when to switch off (0 = not pending)
    bool wasRun = false;       // starter: it was running at the last tick
    uint32_t onSince = 0;      // ...since then
    bool cranking = false;     // ...and really switched on since crankAt
    uint32_t crankAt = 0;
    bool gated = false;        // ...held, but its running signal is missing and it hasn't been held long enough
    bool engine = false;       // ...the engine was running at the last tick
    bool haz = false;          // push-button hazards have it flashing: indicator presses leave it alone
    bool hazHeld = false;      // a held hazard switch has it flashing: the same
  };
  struct Button {
    uint32_t src = 0;
    uint8_t in = 0;
    bool used = false;
    bool down = false;
    bool longFired = false;
    uint32_t downAt = 0;
    uint8_t taps = 0;
    uint32_t tapDeadline = 0;
    bool wantsMulti = false;   // some entry waits for several presses: short presses must wait
  };

  MapEntry maps_[MAX_MAPS] = {};
  int nMaps_ = 0;
  bool entOn_[MAX_MAPS] = {};     // auto-off: the entry's input is on...
  bool entCut_[MAX_MAPS] = {};    // ...and its time ran out: ignored until it's let go
  uint32_t entAt_[MAX_MAPS] = {};
  int8_t flashGroup_ = -1;        // one press, several flashing outputs (hazards): 1 start all, 0 stop all
  bool hazard_[MAX_MAPS] = {};    // the entry is part of a hazard: one input flashing several outputs
  uint32_t timeout_ = 15000;
  uint32_t now_ = 0;
  uint32_t age_ = 0;         // age of the event being handled (see onEvent)
  Source sources_[MAX_SOURCES];
  Out outs_[MAX_OUTPUTS + 1];
  struct Rem {
    int8_t want = 0;         // 0 = nobody asked, 1 = on, -1 = off
    bool seen = false;       // what this board's own switches and schedules wanted then
    uint32_t offAt = 0;      // auto-off
  };
  Rem rem_[MAX_OUTPUTS + 1];
  bool wants(uint8_t ch) const { return scheduled(ch) || running(outs_[ch]); }
  bool local(uint8_t ch) const;      // what it does without anyone asking from afar
  OutOpt opts_[MAX_OUTPUTS + 1];
  Arm arm_;
  ArmState armState_ = ARM_OFF;
  uint32_t armAt_ = 0;       // exit or entry delay ends
  uint16_t armHits_ = 0;     // map entries waiting for the entry delay, by output
  uint32_t armMs_[MAX_OUTPUTS + 1] = {};
  Button buttons_[MAX_BUTTONS];
  // Rules (0.36.0), per map entry: see extra().
  bool qRaw_[MAX_MAPS] = {};      // its input (and time window) holds right now
  bool q_[MAX_MAPS] = {};         // ...and has held for forMs: the rule acts on this
  uint32_t qSince_[MAX_MAPS] = {};
  bool band_[MAX_MAPS] = {};      // value rule: on side of its thresholds (keeps its side between lo and hi)
  int clock_ = -1;
  int day_ = -1;
  Sched sched_[MAX_SCHED] = {};
  int nSched_ = 0;
  uint16_t outPrev_ = 0;          // outputs at the last tick ("while output N is on")

  Source* source(uint32_t id);
  const Source* source(uint32_t id) const;
  void addSource(uint32_t id);
  Button* button(uint32_t src, uint8_t in);
  void seen(uint32_t src, uint32_t now);
  void applyLevels(uint32_t src, uint16_t inputs, uint32_t now);
  void trigger(const MapEntry& m, uint32_t now);
  void fireAll(const int* idx, int n, uint32_t now);
  void gesture(uint32_t src, uint8_t in, uint8_t g, uint8_t presses, uint32_t now);
  void onPress(uint32_t src, uint8_t in, bool down, uint32_t now);
  bool allowed(uint8_t ch) const;
  void clearOut(uint8_t ch);
  bool running(const Out& o) const { return o.on || o.held || o.pulsing; }
  bool raw(uint8_t ch) const;        // output() before the opposite-pair interlock
  void starter(uint8_t ch, uint32_t now);
  bool lost(uint8_t ch) const;       // it has map entries and none of their senders is online
  void recalcHeld(uint8_t ch);
  bool elsewhere(uint8_t ch, uint32_t src) const;  // another board that's online also works this output
  bool freshEnough(int entry) const;               // a fast output's sender was heard within its limit
  uint32_t flashStart(uint8_t ch, uint32_t half) const;
  bool hazardOn(uint8_t ch) const { return ch >= 1 && ch <= MAX_OUTPUTS && (outs_[ch].haz || outs_[ch].hazHeld); }
  void trip(const MapEntry& m, uint32_t now);
  void updateArm(uint32_t now);
  bool inWindow(const MapEntry& m) const;
  bool entryActive(int i) const;     // the entry's input counts as on (plain: its bit; rules: q_)
  bool rawActive(int i) const;       // a rule's input or value holds, ignoring forMs
  void levelEntry(int i, bool active, uint32_t now);
  void updateRules(uint32_t now);
};


}  // namespace ratcomms
