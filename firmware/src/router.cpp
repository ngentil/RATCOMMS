#include "router.h"

namespace ratcomms {

static bool timeAfter(uint32_t now, uint32_t t) { return (int32_t)(now - t) >= 0; }
static bool levelMode(MapMode m) {
  return m == MODE_FOLLOW || m == MODE_BRAKE || m == MODE_DELAY_OFF || m == MODE_FLASH_HOLD;
}

void Router::addSource(uint32_t id) {
  if (source(id)) return;
  for (auto& s : sources_)
    if (!s.used) {
      s.used = true;
      s.id = id;
      return;
    }
}

void Router::configure(const MapEntry* maps, int n, uint32_t timeoutMs) {
  nMaps_ = n > MAX_MAPS ? MAX_MAPS : n;
  for (int i = 0; i < nMaps_; i++) maps_[i] = maps[i];
  timeout_ = timeoutMs;
  nSched_ = 0;   // set again with setSchedules()
  for (auto& s : sources_) s = Source();
  for (auto& o : outs_) o = Out();
  for (auto& o : opts_) o = OutOpt();
  for (auto& r : rem_) r = Rem();
  arm_ = Arm();
  armState_ = ARM_OFF;
  armHits_ = 0;
  for (auto& b : buttons_) b = Button();
  for (int i = 0; i < MAX_MAPS; i++) entOn_[i] = entCut_[i] = false;
  for (int i = 0; i < MAX_MAPS; i++) q_[i] = qRaw_[i] = band_[i] = false;
  outPrev_ = 0;
  // Hazards: one input (same gesture) that flashes more than one output.
  for (int i = 0; i < nMaps_; i++) {
    hazard_[i] = false;
    const MapEntry& a = maps_[i];
    if (a.mode != MODE_FLASH && a.mode != MODE_FLASH_HOLD) continue;
    for (int j = 0; j < nMaps_; j++) {
      const MapEntry& b = maps_[j];
      if (j != i && b.src == a.src && b.in == a.in && b.gesture == a.gesture && b.presses == a.presses &&
          b.out != a.out && (b.mode == MODE_FLASH || b.mode == MODE_FLASH_HOLD))
        hazard_[i] = true;
    }
  }
  for (int i = 0; i < nMaps_; i++) {
    addSource(maps_[i].src);
    for (const Cond& c : maps_[i].req)
      if (c.in) addSource(c.src);
    if (maps_[i].gesture != GEST_EDGE) {
      Button* b = button(maps_[i].src, maps_[i].in);
      if (b && maps_[i].gesture == GEST_MULTI) b->wantsMulti = true;
    }
  }
}

Router::Source* Router::source(uint32_t id) {
  for (auto& s : sources_)
    if (s.used && s.id == id) return &s;
  return nullptr;
}

const Router::Source* Router::source(uint32_t id) const {
  for (auto& s : sources_)
    if (s.used && s.id == id) return &s;
  return nullptr;
}

Router::Button* Router::button(uint32_t src, uint8_t in) {
  for (auto& b : buttons_)
    if (b.used && b.src == src && b.in == in) return &b;
  for (auto& b : buttons_)
    if (!b.used) {
      b.used = true;
      b.src = src;
      b.in = in;
      return &b;
    }
  return nullptr;
}

void Router::setOut(uint8_t ch, const OutOpt& o) {
  if (ch < 1 || ch > MAX_OUTPUTS) return;
  opts_[ch] = o;
  if (o.fresh) outs_[ch].blocked = true;  // powered up with the button held: wait for a fresh press
  if (o.runIn) addSource(o.runSrc);
}

void Router::setFastMs(uint8_t ch, uint32_t ms) {
  if (ch >= 1 && ch <= MAX_OUTPUTS && opts_[ch].fastMs) opts_[ch].fastMs = ms;
}

void Router::setArm(const Arm& a) {
  arm_ = a;
  if (a.in) addSource(a.src);
}

void Router::clearOut(uint8_t ch) {
  if (ch < 1 || ch > MAX_OUTPUTS) return;
  Out& o = outs_[ch];
  o.on = o.held = o.heldFlash = false;
  o.pulsing = o.flashing = o.braking = false;
  o.was = o.tailing = false;
  o.offAt = 0;
  o.level = 0;
  o.wasRun = o.cranking = o.gated = false;
  o.haz = o.hazHeld = false;
  if (opts_[ch].fresh) o.blocked = true;
  rem_[ch] = Rem();
}

bool Router::lost(uint8_t ch) const {
  bool any = false;
  for (int i = 0; i < nMaps_; i++) {
    if (maps_[i].out != ch) continue;
    any = true;
    const Source* s = source(maps_[i].src);
    if (s && s->heard) return false;
  }
  return any;
}

// Several TX boards on one output (0.42.0): when one goes quiet, only what it alone was holding on goes off.
bool Router::elsewhere(uint8_t ch, uint32_t src) const {
  for (int i = 0; i < nMaps_; i++) {
    if (maps_[i].out != ch || maps_[i].src == src) continue;
    const Source* s = source(maps_[i].src);
    if (s && s->heard) return true;
  }
  return false;
}

// A fast (hold-to-run) output only counts a sender that has been heard within its short limit, each one on its own: one
// board still talking must never keep it running for another that has gone quiet.
bool Router::freshEnough(int k) const {
  uint8_t ch = maps_[k].out;
  if (ch < 1 || ch > MAX_OUTPUTS || !opts_[ch].fastMs) return true;
  const Source* s = source(maps_[k].src);
  return s && s->heard && !timeAfter(now_, s->lastSeen + opts_[ch].fastMs);
}

// Follow-type inputs share an output: it runs while any of them is on (high beam switch + flash-to-pass).
void Router::recalcHeld(uint8_t ch) {
  Out& o = outs_[ch];
  bool any = false, flash = false, haz = false;
  for (int k = 0; k < nMaps_; k++) {
    const MapEntry& f = maps_[k];
    if (f.out != ch || f.armed || f.gesture != GEST_EDGE || f.in < 1 || (f.in > 16 && !valueCh(f.in))) continue;
    if (f.mode != MODE_FOLLOW && f.mode != MODE_FLASH_HOLD) continue;
    if (entCut_[k]) continue;  // its auto-off ran out: let go first
    if (!entryActive(k) || !freshEnough(k)) continue;
    any = true;
    if (f.mode == MODE_FLASH_HOLD) {
      flash = true;
      o.flashHalf = f.ms ? f.ms : 375;
      if (hazard_[k]) haz = true;
    }
  }
  if (!any) o.blocked = false;
  bool was = o.flashing || o.heldFlash;
  o.held = any && !o.blocked;
  o.heldFlash = o.held && flash;
  bool hazWas = o.hazHeld;
  o.hazHeld = o.heldFlash && haz;
  // Held hazards switched off: an indicator pressed on before or during them goes off with them.
  if (hazWas && !o.hazHeld && !o.haz) o.on = o.flashing = false;
  if (o.heldFlash && !was) o.flashFrom = flashStart(ch, o.flashHalf);
}

// Where a new flash's phase starts: in step with anything on this board already flashing at that speed
// (hazards on top of an indicator), else from when the press really happened (in step across receivers).
uint32_t Router::flashStart(uint8_t ch, uint32_t half) const {
  for (uint8_t k = 1; k <= MAX_OUTPUTS; k++) {
    const Out& x = outs_[k];
    if (k != ch && (x.flashing || x.heldFlash) && x.flashHalf == half) return x.flashFrom;
  }
  return now_ - age_;
}

// An armed sensor went off.
void Router::trip(const MapEntry& m, uint32_t now) {
  if (m.out < 1 || m.out > MAX_OUTPUTS) return;
  if (armState_ == ARM_ENTRY || (armState_ == ARM_ON && arm_.entryMs)) {
    if (armState_ == ARM_ON) {
      armState_ = ARM_ENTRY;
      armAt_ = now + arm_.entryMs;
      armHits_ = 0;
    }
    armHits_ |= 1u << (m.out - 1);
    armMs_[m.out] = m.ms;
  } else if (armState_ == ARM_ON) {
    trigger(m, now);
  }
}

// Follows the arm switch. Nothing changes while its board is silent: an armed alarm stays armed.
void Router::updateArm(uint32_t now) {
  if (!arm_.in || arm_.in > 16) return;
  const Source* s = source(arm_.src);
  if (!s || !s->heard) return;
  bool on = (s->inputs >> (arm_.in - 1)) & 1;
  if (on && armState_ == ARM_OFF) {
    armState_ = arm_.exitMs ? ARM_EXIT : ARM_ON;
    armAt_ = now + arm_.exitMs;
  } else if (!on && armState_ != ARM_OFF) {
    armState_ = ARM_OFF;
    armHits_ = 0;
    for (int i = 0; i < nMaps_; i++)  // silence what the alarm switched on
      if (maps_[i].armed && maps_[i].out >= 1 && maps_[i].out <= MAX_OUTPUTS) {
        Out& o = outs_[maps_[i].out];
        o.pulsing = o.tailing = false;
        if (!running(o)) o.was = false;  // and don't let it run on
      }
  }
}

void Router::seen(uint32_t src, uint32_t now) {
  Source* s = source(src);
  if (!s) return;
  s->heard = true;
  s->lastSeen = now;
}

// Level-type modes (follow, brake, delay-off) take the input's current state, so a missed
// event is put right by the next heartbeat.
void Router::applyLevels(uint32_t src, uint16_t inputs, uint32_t now) {
  Source* me = source(src);
  if (!me) return;
  uint16_t before = me->known ? me->inputs : inputs;  // what was already on when we first hear it isn't news
  me->inputs = inputs;
  me->known = true;
  updateArm(now);
  for (int i = 0; i < nMaps_; i++) {
    const MapEntry& m = maps_[i];
    if (!m.armed || m.extra() || m.src != src || m.in < 1 || m.in > 16) continue;
    bool is = (((inputs >> (m.in - 1)) & 1) != 0) != m.invert, old = (((before >> (m.in - 1)) & 1) != 0) != m.invert;
    if (is && !old) trip(m, now);
  }
  for (int i = 0; i < nMaps_; i++) {
    const MapEntry& m = maps_[i];
    if (m.armed || m.extra() || m.src != src || m.gesture != GEST_EDGE || !levelMode(m.mode) || m.in < 1 || m.in > 16) continue;
    if (m.out < 1 || m.out > MAX_OUTPUTS) continue;
    levelEntry(i, ((inputs >> (m.in - 1)) & 1) != m.invert, now);
  }
  updateRules(now);
}

// What a level-type entry (follow, brake, delay-off, flash-while-held) does with its input's state.
void Router::levelEntry(int i, bool active, uint32_t now) {
  const MapEntry& m = maps_[i];
  Out& o = outs_[m.out];
  if (m.offMs) {
    if (active && !entOn_[i]) {
      entOn_[i] = true;
      entAt_[i] = now;
    } else if (!active) {
      entOn_[i] = entCut_[i] = false;
    }
  }
  if (m.mode == MODE_FOLLOW || m.mode == MODE_FLASH_HOLD) {
    recalcHeld(m.out);
  } else if (m.mode == MODE_BRAKE) {
    if (active && !o.braking) {
      o.braking = true;
      o.brakeStart = now;
      o.brakeHalf = m.ms ? m.ms : 60;
      o.brakeFlashes = m.count;
    } else if (!active) {
      o.braking = false;
    }
    o.on = active;
  } else {  // MODE_DELAY_OFF
    if (active) {
      o.on = true;
      o.offAt = 0;
    } else if (o.on && !o.offAt) {
      o.offAt = now + m.ms;
      if (!o.offAt) o.offAt = 1;
    }
  }
}

void Router::trigger(const MapEntry& m, uint32_t now) {
  if (m.out < 1 || m.out > MAX_OUTPUTS) return;
  Out& o = outs_[m.out];
  switch (m.mode) {
    case MODE_PULSE:
      if (!running(o) && !o.tailing) o.flashFrom = now_ - age_;  // a flashing pulse starts its phase here
      o.pulsing = true;
      o.pulseEnd = now + m.ms;
      break;
    case MODE_FLASH:
      // An indicator press while the hazards are on changes nothing: both sides keep flashing until the
      // hazards go off, then both go off.
      if (flashGroup_ < 0 && hazardOn(m.out)) break;
      if (flashGroup_ == 0 || (flashGroup_ < 0 && o.flashing)) {
        o.flashing = false;
        o.on = false;
        o.haz = false;
      } else {
        bool was = o.heldFlash || o.flashing;  // already going (an indicator under the hazards): keep its phase
        o.flashing = true;
        o.on = true;
        o.flashHalf = m.ms ? m.ms : 375;
        if (!was) o.flashFrom = flashStart(m.out, o.flashHalf);
        o.flashUntil = m.cancelMs ? now + m.cancelMs : 0;
        if (flashGroup_ == 1) o.haz = true;
        if (flashGroup_ < 0 && m.other >= 1 && m.other <= MAX_OUTPUTS && m.other != m.out && !hazardOn(m.other)) {
          outs_[m.other].on = outs_[m.other].flashing = false;
        }
      }
      break;
    case MODE_LEVEL:
      o.levels = m.count ? m.count : 3;
      o.level = (uint8_t)((o.level + 1) % (o.levels + 1));
      o.on = o.level > 0;
      break;
    default:  // toggle, and follow-type modes used with a gesture
      o.on = !(o.on || o.pulsing);
      o.pulsing = o.flashing = o.braking = false;
      o.offAt = o.on && m.offMs ? (now + m.offMs) | 1 : 0;  // auto-off
      break;
  }
}

// One press runs every entry it matches. Where it flashes more than one output (hazards on both
// sides), they all go the same way: all start unless every one is already flashing, then all stop.
// So hazards on top of one indicator light both sides, never just the other one.
void Router::fireAll(const int* idx, int n, uint32_t now) {
  int flashes = 0;
  bool all = true;
  for (int k = 0; k < n; k++) {
    const MapEntry& m = maps_[idx[k]];
    if (m.mode != MODE_FLASH || m.out < 1 || m.out > MAX_OUTPUTS) continue;
    flashes++;
    if (!outs_[m.out].flashing) all = false;
  }
  flashGroup_ = flashes > 1 ? (all ? 0 : 1) : -1;
  int first = -1;
  for (int k = 0; k < n; k++) {
    const MapEntry& m = maps_[idx[k]];
    trigger(m, now);
    if (flashGroup_ == 1 && m.mode == MODE_FLASH && m.out >= 1 && m.out <= MAX_OUTPUTS) {
      if (first < 0) first = m.out;
      else outs_[m.out].flashFrom = outs_[first].flashFrom;  // all sides blink together
    }
  }
  flashGroup_ = -1;
}

void Router::gesture(uint32_t src, uint8_t in, uint8_t g, uint8_t presses, uint32_t now) {
  int idx[MAX_MAPS], n = 0;
  for (int i = 0; i < nMaps_; i++) {
    const MapEntry& m = maps_[i];
    if (m.src != src || m.in != in || m.gesture != g) continue;
    if (g == GEST_MULTI && m.presses != presses) continue;
    if (m.timed() && !inWindow(m)) continue;  // outside its time of day
    idx[n++] = i;
  }
  fireAll(idx, n, now);
}

void Router::onPress(uint32_t src, uint8_t in, bool down, uint32_t now) {
  bool any = false;
  for (int i = 0; i < nMaps_; i++)
    if (maps_[i].src == src && maps_[i].in == in && maps_[i].gesture != GEST_EDGE) any = true;
  if (!any) return;
  Button* b = button(src, in);
  if (!b) return;
  if (down && !b->down) {
    b->down = true;
    b->downAt = now;
    b->longFired = false;
  } else if (!down && b->down) {
    b->down = false;
    if (b->longFired) return;
    b->taps++;
    if (!b->wantsMulti) {  // nothing waits for a second press: answer straight away
      b->taps = 0;
      gesture(src, in, GEST_SHORT, 1, now);
    } else {
      b->tapDeadline = now + GAP_MS;
    }
  }
}

void Router::onEvent(uint32_t src, uint16_t seq, uint8_t ch, bool active, uint16_t inputs, uint32_t now,
                     uint32_t ageMs) {
  age_ = ageMs;
  onEvent(src, seq, ch, active, inputs, now);
  age_ = 0;
}

bool Router::hasSource(uint32_t src) const { return source(src) != nullptr; }

void Router::onEvent(uint32_t src, uint16_t seq, uint8_t ch, bool active, uint16_t inputs,
                     uint32_t now) {
  now_ = now;
  Source* s = source(src);
  if (!s) return;  // not in our wiring map
  seen(src, now);
  bool repeat = s->hasSeq && s->lastSeq == seq;  // events are sent more than once
  s->hasSeq = true;
  s->lastSeq = seq;
  applyLevels(src, inputs, now);
  if (repeat) return;
  onPress(src, ch, active, now);
  int idx[MAX_MAPS], n = 0;
  for (int i = 0; i < nMaps_; i++) {
    const MapEntry& m = maps_[i];
    if (m.src != src || m.in != ch || m.out < 1 || m.out > MAX_OUTPUTS) continue;
    if (m.armed || m.extra() || m.gesture != GEST_EDGE || levelMode(m.mode)) continue;
    if (active != m.invert) idx[n++] = i;
  }
  fireAll(idx, n, now);
}

void Router::onHeartbeat(uint32_t src, uint16_t inputs, uint32_t now) {
  now_ = now;
  if (!source(src)) return;
  seen(src, now);
  applyLevels(src, inputs, now);
}

void Router::tick(uint32_t now) {
  now_ = now;
  for (int ch = 1; ch <= MAX_OUTPUTS; ch++) {
    Out& o = outs_[ch];
    if (o.pulsing && timeAfter(now, o.pulseEnd)) o.pulsing = false;
    if (o.flashing && o.flashUntil && timeAfter(now, o.flashUntil)) o.on = o.flashing = o.haz = false;
    if (o.offAt && timeAfter(now, o.offAt)) {
      o.on = false;
      o.offAt = 0;
    }
  }
  if ((armState_ == ARM_EXIT || armState_ == ARM_ENTRY) && timeAfter(now, armAt_)) {
    bool fire = armState_ == ARM_ENTRY;
    armState_ = ARM_ON;
    for (int ch = 1; fire && ch <= MAX_OUTPUTS; ch++)
      if (armHits_ & (1u << (ch - 1))) {
        if (!running(outs_[ch]) && !outs_[ch].tailing) outs_[ch].flashFrom = now;
        outs_[ch].pulsing = true;
        outs_[ch].pulseEnd = now + armMs_[ch];
      }
    armHits_ = 0;
  }
  for (auto& b : buttons_) {
    if (!b.used) continue;
    if (b.down && !b.longFired && timeAfter(now, b.downAt + LONG_MS)) {
      b.longFired = true;
      b.taps = 0;
      gesture(b.src, b.in, GEST_LONG, 1, now);
    }
    if (!b.down && b.taps && timeAfter(now, b.tapDeadline)) {
      uint8_t n = b.taps;
      b.taps = 0;
      gesture(b.src, b.in, n == 1 ? GEST_SHORT : GEST_MULTI, n, now);
    }
  }
  for (auto& s : sources_) {
    if (!s.used || !s.heard) continue;
    if (timeAfter(now, s.lastSeen + timeout_)) {
      s.heard = false;  // lost: every output it drives goes to its safe state (off)
      s.inputs = 0;
      for (auto& c : s.valCh) c = 0;  // and its readings are forgotten
      for (int i = 0; i < nMaps_; i++)
        if (maps_[i].src == s.id) {
          entOn_[i] = entCut_[i] = false;
          q_[i] = qRaw_[i] = band_[i] = false;
          uint8_t ch = maps_[i].out;
          if (ch >= 1 && ch <= MAX_OUTPUTS && opts_[ch].hold && lost(ch)) continue;  // stays as it was
          if (elsewhere(ch, s.id) && !opts_[ch].fresh) {  // another board works it too: only this one's part goes
            Out& o = outs_[ch];
            if (maps_[i].mode == MODE_BRAKE) o.on = o.braking = false;
            else if (maps_[i].mode == MODE_DELAY_OFF && o.on && !o.offAt) o.offAt = (now + maps_[i].ms) | 1;
            recalcHeld(ch);
            continue;
          }
          clearOut(ch);
        }
    }
  }
  updateRules(now);  // held long enough, time of day
  for (int i = 0; i < nMaps_; i++)  // auto-off on held inputs: off when the time's up, until it's let go
    if (maps_[i].offMs && entOn_[i] && !entCut_[i] && timeAfter(now, entAt_[i] + maps_[i].offMs)) {
      entCut_[i] = true;
      if (maps_[i].out >= 1 && maps_[i].out <= MAX_OUTPUTS) recalcHeld(maps_[i].out);
    }
  for (int ch = 1; ch <= MAX_OUTPUTS; ch++) {
    Out& o = outs_[ch];
    const OutOpt& p = opts_[ch];
    if (p.fastMs && running(o)) {
      bool fresh = false;
      for (int i = 0; i < nMaps_; i++) {
        const Source* s = maps_[i].out == ch ? source(maps_[i].src) : nullptr;
        if (s && s->heard && !timeAfter(now, s->lastSeen + p.fastMs)) fresh = true;
      }
      if (!fresh) clearOut(ch);
      else if (o.held) recalcHeld(ch);  // one of several senders went quiet: its button no longer counts
    }
    if (p.maxMs || p.runIn) starter(ch, now);
    if (rem_[ch].want) {  // a switch or schedule moved since, its time is up, or its sender is gone: back to normal
      bool gone = lost(ch) && !p.hold;
      if (gone || wants(ch) != rem_[ch].seen || (rem_[ch].offAt && timeAfter(now, rem_[ch].offAt))) rem_[ch] = Rem();
    }
    bool run = running(o);
    if (run) {
      o.was = true;
      o.tailing = false;
    } else if (o.was) {
      o.was = false;
      o.tailing = p.tailMs > 0;
      o.tailEnd = now + p.tailMs;
    }
    if (o.tailing && timeAfter(now, o.tailEnd)) o.tailing = false;
    if (!lost(ch)) {
      o.okLast = allowed(ch);
      if (!o.okLast) o.tailing = false;
    }
  }
  outPrev_ = outputMask();  // for "while output N is on"
}

// Interlocks: every plain condition on this output must hold, and if there are "any" conditions,
// at least one of them. A condition on a source we haven't heard fails (safe side).
bool Router::allowed(uint8_t ch) const {
  bool hasAny = false, anyOk = false;
  for (int i = 0; i < nMaps_; i++) {
    if (maps_[i].out != ch) continue;
    for (const Cond& c : maps_[i].req) {
      bool ok;
      if (c.out) {  // another output of this board, as at the last tick
        if (c.out > MAX_OUTPUTS) continue;
        ok = (((outPrev_ >> (c.out - 1)) & 1) != 0) == c.want;
      } else {
        if (!c.in || c.in > 16) continue;
        const Source* s = source(c.src);
        ok = s && s->heard && (((s->inputs >> (c.in - 1)) & 1) != 0) == c.want;
      }
      if (c.any) {
        hasAny = true;
        anyOk = anyOk || ok;
      } else if (!ok) {
        return false;
      }
    }
  }
  return !hasAny || anyOk;
}

// Starter rules: a cranking time limit, and the engine-running signal (see OutOpt).
void Router::starter(uint8_t ch, uint32_t now) {
  Out& o = outs_[ch];
  const OutOpt& p = opts_[ch];
  bool run = running(o);
  if (run && !o.wasRun) o.onSince = now;
  o.wasRun = run;
  bool missing = false;
  o.engine = false;
  if (p.runIn && p.runIn <= 16) {
    const Source* s = source(p.runSrc);
    missing = !s || !s->heard;
    o.engine = !missing && (((s->inputs >> (p.runIn - 1)) & 1) != 0) == p.runWant;
  }
  if (!run) {
    o.cranking = o.gated = false;
    return;
  }
  if (o.engine) {  // running already, or it just fired: stop, and wait for a fresh press
    clearOut(ch);
    return;
  }
  o.gated = missing && !timeAfter(now, o.onSince + OVERRIDE_MS);
  if (o.gated) return;
  if (!o.cranking) {
    o.cranking = true;
    o.crankAt = now;
  }
  if (p.maxMs && timeAfter(now, o.crankAt + p.maxMs)) clearOut(ch);  // cranked too long
}

bool Router::starterBlocked(uint8_t ch) const {
  if (ch < 1 || ch > MAX_OUTPUTS) return false;
  return outs_[ch].gated || outs_[ch].engine;
}

bool Router::output(uint8_t ch) const {
  if (!raw(ch)) return false;
  uint8_t x = opts_[ch].opp;
  if (x && x != ch && x <= MAX_OUTPUTS && !(lost(ch) && opts_[ch].failOn) && raw(x)) return false;  // both wanted: neither
  return true;
}

bool Router::raw(uint8_t ch) const {
  if (ch < 1 || ch > MAX_OUTPUTS) return false;
  const Rem& r = rem_[ch];
  if (!r.want || wants(ch) != r.seen) return local(ch);
  if (lost(ch)) return opts_[ch].failOn || !opts_[ch].hold ? local(ch) : r.want > 0;
  return r.want > 0 && allowed(ch);
}

bool Router::remoteCan(uint8_t ch) const {
  if (ch < 1 || ch > MAX_OUTPUTS) return false;
  const OutOpt& p = opts_[ch];
  if (p.fastMs || p.fresh || p.maxMs || p.runIn || p.flashMs) return false;
  for (int i = 0; i < nMaps_; i++)
    if (maps_[i].out == ch && (maps_[i].armed || (maps_[i].mode != MODE_FOLLOW && maps_[i].mode != MODE_PULSE && maps_[i].mode != MODE_TOGGLE && maps_[i].mode != MODE_DELAY_OFF)))
      return false;
  return true;
}

Router::Remote Router::remote(uint8_t ch, bool on, uint32_t now) {
  if (!remoteCan(ch)) return REM_CANT;
  now_ = now;
  if (lost(ch)) return REM_STOPPED;
  int pulse = -1, any = 0, toggles = 0;
  uint32_t offMs = 0;
  for (int i = 0; i < nMaps_; i++) {
    const MapEntry& m = maps_[i];
    if (m.out != ch) continue;
    any++;
    if (m.mode == MODE_PULSE && pulse < 0) pulse = i;
    toggles += m.mode == MODE_TOGGLE;
    uint32_t t = m.mode == MODE_DELAY_OFF ? m.ms : m.offMs;
    if (t && (!offMs || t < offMs)) offMs = t;
  }
  Out was = outs_[ch];
  Rem wasRem = rem_[ch];
  rem_[ch] = Rem();
  if (pulse >= 0) {  // a gate's button: the same pulse as pressing it
    if (!on) {
      rem_[ch] = wasRem;
      return REM_PULSE;
    }
    trigger(maps_[pulse], now);
  } else if (any && toggles == any) {  // a toggle: as if it was pressed, unless it's that way already
    Out& o = outs_[ch];
    if (scheduled(ch) && !on) rem_[ch] = {-1, wants(ch), 0};
    else if (o.on != on) {
      o.on = on;
      o.pulsing = o.flashing = o.braking = false;
      o.offAt = on && offMs ? (now + offMs) | 1 : 0;
    }
  } else {
    rem_[ch].want = on ? 1 : -1;
    rem_[ch].seen = wants(ch);
    rem_[ch].offAt = on && offMs ? (now + offMs) | 1 : 0;
  }
  if (output(ch) == on) return REM_OK;
  outs_[ch] = was;  // a rule or interlock says no: nothing is kept for later
  rem_[ch] = wasRem;
  return REM_STOPPED;
}

bool Router::local(uint8_t ch) const {
  if (scheduled(ch)) return true;   // a schedule has it on (item 46)
  const Out& o = outs_[ch];
  const OutOpt& p = opts_[ch];
  bool gone = lost(ch);
  if (gone && p.failOn) return true;
  if (!running(o) && !o.tailing) return false;
  if (o.gated) return false;
  if (gone && p.hold ? !o.okLast : !allowed(ch)) return false;
  // A flashing output kept going by a pulse (armed alarm) or its run-on flashes too.
  if (p.flashMs && !o.held && !o.flashing && (o.pulsing || (o.tailing && !running(o))))
    return ((now_ - o.flashFrom) / p.flashMs) % 2 == 0;
  if (o.pulsing || (o.held && !o.heldFlash)) return true;
  if (o.flashing || o.heldFlash) return ((now_ - o.flashFrom) / o.flashHalf) % 2 == 0;  // see flashStart
  if (o.braking && o.brakeFlashes) {
    uint32_t t = now_ - o.brakeStart;
    if (t < 2u * o.brakeFlashes * o.brakeHalf) return (t / o.brakeHalf) % 2 == 0;
  }
  if (o.levels && o.level) return (now_ % 2000) < 2000u * o.level / o.levels;
  return true;
}

bool Router::fault() const {
  for (auto& s : sources_)
    if (s.used && !s.heard) return true;
  return false;
}

bool Router::sourceOnline(uint32_t src) const {
  const Source* s = source(src);
  return s && s->heard;
}

bool Router::inputs(uint32_t src, uint16_t& mask) const {
  const Source* s = source(src);
  if (!s || !s->heard) return false;
  mask = s->inputs;
  return true;
}

void Router::retune(int i, const MapEntry& m) {
  if (i < 0 || i >= nMaps_) return;
  MapEntry& e = maps_[i];
  e.ms = m.ms;
  e.cancelMs = m.cancelMs;
  e.count = m.count;
  e.presses = m.presses;
}

bool Router::listens(uint32_t src, uint8_t in) const {
  for (int i = 0; i < nMaps_; i++)
    if (maps_[i].src == src && maps_[i].in == in) return true;
  return false;
}

uint16_t Router::outputMask() const {
  uint16_t m = 0;
  for (uint8_t ch = 1; ch <= MAX_OUTPUTS; ch++)
    if (output(ch)) m |= (uint16_t)(1u << (ch - 1));
  return m;
}

}  // namespace ratcomms

namespace ratcomms {

// ---------- rules (0.36.0) ----------

bool Router::inWindow(const MapEntry& m) const {
  if (!m.timed()) return true;
  if (clock_ < 0) return false;  // no clock yet: the rule waits (safe side)
  if (m.fromMin == m.toMin) return true;  // all day
  if (m.fromMin < m.toMin) return clock_ >= m.fromMin && clock_ < m.toMin;
  return clock_ >= m.fromMin || clock_ < m.toMin;  // past midnight
}

bool Router::rawActive(int i) const {
  const MapEntry& m = maps_[i];
  const Source* s = source(m.src);
  if (!s || !s->heard || !inWindow(m)) return false;
  if (valueCh(m.in)) return band_[i] != m.invert;
  if (m.in < 1 || m.in > 16) return false;
  return (((s->inputs >> (m.in - 1)) & 1) != 0) != m.invert;
}

bool Router::entryActive(int i) const {
  const MapEntry& m = maps_[i];
  if (m.extra()) return q_[i];
  const Source* fs = source(m.src);
  return fs && fs->heard && (((fs->inputs >> (m.in - 1)) & 1) != 0) != m.invert;
}

void Router::updateRules(uint32_t now) {
  now_ = now;
  for (int i = 0; i < nMaps_; i++) {
    const MapEntry& m = maps_[i];
    if (!m.extra() || m.armed || m.gesture != GEST_EDGE || m.out < 1 || m.out > MAX_OUTPUTS) continue;
    const Source* s = source(m.src);
    if (!s || !s->heard) continue;  // gone quiet: tick() has already put its outputs right
    bool r = rawActive(i);
    if (r && !qRaw_[i]) qSince_[i] = now;
    qRaw_[i] = r;
    bool q = r && (!m.forMs || timeAfter(now, qSince_[i] + m.forMs));
    if (q == q_[i]) continue;
    q_[i] = q;
    if (levelMode(m.mode)) {
      levelEntry(i, q, now);
    } else if (q) {  // pulse, toggle, flash, level: act as the input comes on
      int idx = i;
      fireAll(&idx, 1, now);
    }
  }
}

void Router::onValue(uint32_t src, uint8_t ch, int32_t value, uint32_t now) {
  now_ = now;
  Source* s = source(src);
  if (!s || !valueCh(ch)) return;
  seen(src, now);
  int slot = -1;
  for (int k = 0; k < Source::MAX_VALUES; k++)
    if (s->valCh[k] == ch) slot = k;
  for (int k = 0; slot < 0 && k < Source::MAX_VALUES; k++)
    if (!s->valCh[k]) slot = k;
  if (slot < 0) return;
  s->valCh[slot] = ch;
  s->val[slot] = value;
  for (int i = 0; i < nMaps_; i++) {
    const MapEntry& m = maps_[i];
    if (m.src != src || m.in != ch) continue;
    // Thresholds with a gap between them: in the gap it stays on the side it was, so it doesn't chatter.
    if (m.below) {
      if (value <= m.lo) band_[i] = true;
      else if (value >= m.hi) band_[i] = false;
    } else {
      if (value >= m.hi) band_[i] = true;
      else if (value <= m.lo) band_[i] = false;
    }
  }
  updateRules(now);
}

bool Router::value(uint32_t src, uint8_t ch, int32_t& v) const {
  const Source* s = source(src);
  if (!s || !s->heard) return false;
  for (int k = 0; k < Source::MAX_VALUES; k++)
    if (s->valCh[k] == ch) {
      v = s->val[k];
      return true;
    }
  return false;
}

bool Router::waitingForClock() const {
  if (nSched_ && (clock_ < 0 || day_ < 0)) return true;
  if (clock_ >= 0) return false;
  for (int i = 0; i < nMaps_; i++)
    if (maps_[i].timed()) return true;
  return false;
}

}  // namespace ratcomms

namespace ratcomms {

// ---------- schedules (item 46) ----------

void Router::setSchedules(const Sched* s, int n) {
  nSched_ = 0;
  for (int i = 0; i < n && nSched_ < MAX_SCHED; i++)
    if (s[i].out >= 1 && s[i].out <= MAX_OUTPUTS && s[i].onMin >= 0 && s[i].onMin < 1440 && s[i].offMin >= 0 && s[i].offMin < 1440)
      sched_[nSched_++] = s[i];
}

bool Router::scheduled(uint8_t ch) const {
  if (clock_ < 0 || day_ < 0 || day_ > 6) return false;
  int yesterday = (day_ + 6) % 7;
  for (int i = 0; i < nSched_; i++) {
    const Sched& s = sched_[i];
    if (s.out != ch || s.onMin == s.offMin) continue;
    if (s.onMin < s.offMin) {
      if ((s.days >> day_ & 1) && clock_ >= s.onMin && clock_ < s.offMin) return true;
    } else {  // past midnight: from on today, or until off on the morning after an on day
      if ((s.days >> day_ & 1) && clock_ >= s.onMin) return true;
      if ((s.days >> yesterday & 1) && clock_ < s.offMin) return true;
    }
  }
  return false;
}

}  // namespace ratcomms

namespace ratcomms {

void Router::loseAll(uint32_t now) {
  for (auto& s : sources_)
    if (s.used && s.heard) s.lastSeen = now - timeout_ - 1;
  tick(now);
}

}  // namespace ratcomms
