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
  for (auto& s : sources_) s = Source();
  for (auto& o : outs_) o = Out();
  for (auto& b : buttons_) b = Button();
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

void Router::setOut(uint8_t ch, bool on) {
  if (ch < 1 || ch > MAX_OUTPUTS) return;
  Out& o = outs_[ch];
  o.on = on;
  o.pulsing = false;
  o.flashing = false;
  o.braking = false;
  o.offAt = 0;
  if (!on) o.level = 0;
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
  if (Source* s = source(src)) s->inputs = inputs;
  for (int i = 0; i < nMaps_; i++) {
    const MapEntry& m = maps_[i];
    if (m.src != src || m.gesture != GEST_EDGE || !levelMode(m.mode) || m.in < 1 || m.in > 16) continue;
    if (m.out < 1 || m.out > MAX_OUTPUTS) continue;
    bool active = ((inputs >> (m.in - 1)) & 1) != m.invert;
    Out& o = outs_[m.out];
    if (m.mode == MODE_FOLLOW) {
      // Several follow entries on one output (high beam switch + flash-to-pass): any of them turns it on.
      bool any = false;
      for (int k = 0; k < nMaps_; k++) {
        const MapEntry& f = maps_[k];
        if (f.out != m.out || f.mode != MODE_FOLLOW || f.gesture != GEST_EDGE || f.in < 1 || f.in > 16) continue;
        const Source* fs = source(f.src);
        if (fs && fs->heard && ((((fs->inputs >> (f.in - 1)) & 1) != 0) != f.invert)) any = true;
      }
      o.on = any;
      o.pulsing = o.flashing = false;
    } else if (m.mode == MODE_FLASH_HOLD) {
      o.on = o.flashing = active;
      o.flashHalf = m.ms ? m.ms : 375;
      o.flashUntil = 0;
      o.pulsing = false;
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
}

void Router::trigger(const MapEntry& m, uint32_t now) {
  if (m.out < 1 || m.out > MAX_OUTPUTS) return;
  Out& o = outs_[m.out];
  switch (m.mode) {
    case MODE_PULSE:
      o.on = true;
      o.pulsing = true;
      o.pulseEnd = now + m.ms;
      break;
    case MODE_FLASH:
      if (o.flashing) {
        o.flashing = false;
        o.on = false;
      } else {
        o.flashing = true;
        o.on = true;
        o.flashHalf = m.ms ? m.ms : 375;
        o.flashUntil = m.cancelMs ? now + m.cancelMs : 0;
        if (m.other >= 1 && m.other <= MAX_OUTPUTS && m.other != m.out) setOut(m.other, false);
      }
      break;
    case MODE_LEVEL:
      o.levels = m.count ? m.count : 3;
      o.level = (uint8_t)((o.level + 1) % (o.levels + 1));
      o.on = o.level > 0;
      break;
    default:  // toggle, and follow-type modes used with a gesture
      o.on = !o.on;
      o.pulsing = o.flashing = o.braking = false;
      o.offAt = 0;
      break;
  }
}

void Router::gesture(uint32_t src, uint8_t in, uint8_t g, uint8_t presses, uint32_t now) {
  for (int i = 0; i < nMaps_; i++) {
    const MapEntry& m = maps_[i];
    if (m.src != src || m.in != in || m.gesture != g) continue;
    if (g == GEST_MULTI && m.presses != presses) continue;
    trigger(m, now);
  }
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
  for (int i = 0; i < nMaps_; i++) {
    const MapEntry& m = maps_[i];
    if (m.src != src || m.in != ch || m.out < 1 || m.out > MAX_OUTPUTS) continue;
    if (m.gesture != GEST_EDGE || levelMode(m.mode)) continue;
    if (active != m.invert) trigger(m, now);
  }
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
    if (o.pulsing && timeAfter(now, o.pulseEnd)) setOut(ch, false);
    if (o.flashing && o.flashUntil && timeAfter(now, o.flashUntil)) setOut(ch, false);
    if (o.offAt && timeAfter(now, o.offAt)) setOut(ch, false);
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
      for (int i = 0; i < nMaps_; i++)
        if (maps_[i].src == s.id) setOut(maps_[i].out, false);
    }
  }
}

// Interlocks: every plain condition on this output must hold, and if there are "any" conditions,
// at least one of them. A condition on a source we haven't heard fails (safe side).
bool Router::allowed(uint8_t ch) const {
  bool hasAny = false, anyOk = false;
  for (int i = 0; i < nMaps_; i++) {
    if (maps_[i].out != ch) continue;
    for (const Cond& c : maps_[i].req) {
      if (!c.in || c.in > 16) continue;
      const Source* s = source(c.src);
      bool ok = s && s->heard && (((s->inputs >> (c.in - 1)) & 1) != 0) == c.want;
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

bool Router::output(uint8_t ch) const {
  if (ch < 1 || ch > MAX_OUTPUTS) return false;
  const Out& o = outs_[ch];
  if (!o.on || !allowed(ch)) return false;
  if (o.flashing) return (now_ / o.flashHalf) % 2 == 0;  // shared clock: hazards flash together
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

}  // namespace ratcomms
