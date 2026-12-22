#include "siteview.h"

#include <stdio.h>
#include <string.h>
#include <time.h>
#include "packet.h"

namespace ratcomms {

// ---------- text ----------
std::string jsonText(const std::string& s) {
  std::string o = "\"";
  for (unsigned char c : s) {
    if (c == '"' || c == '\\') {
      o += '\\';
      o += (char)c;
    } else if (c < 0x20 || c == 0x7F) {
      char b[8];
      snprintf(b, sizeof b, "\\u%04x", c);
      o += b;
    } else {
      o += (char)c;
    }
  }
  return o + "\"";
}
std::string htmlText(const std::string& s) {
  std::string o;
  for (char c : s) {
    if (c == '<') o += "&lt;";
    else if (c == '>') o += "&gt;";
    else if (c == '&') o += "&amp;";
    else if (c == '"') o += "&quot;";
    else if (c == '\'') o += "&#39;";
    else o += c;
  }
  return o;
}
std::string csvText(const std::string& in) {
  std::string s = in;
  if (!s.empty() && strchr("=+-@\t\r", s[0])) s = "'" + s;
  if (s.find_first_of(",\"\r\n") == std::string::npos) return s;
  std::string o = "\"";
  for (char c : s) {
    if (c == '"') o += '"';
    o += c;
  }
  return o + "\"";
}
static std::string many(uint32_t n, const char* one) { return std::to_string(n) + " " + one + (n == 1 ? "" : "s"); }
static std::string longText(uint32_t s) {
  if (s < 60) return many(s, "second");
  if (s < 3600) return many(s / 60, "minute");
  if (s < 172800) return many(s / 3600, "hour");
  return many(s / 86400, "day");
}
std::string agoText(uint32_t s) { return s < 2 ? "just now" : longText(s) + " ago"; }
static std::string hundredths(int32_t v) {
  char b[24];
  int64_t a = v < 0 ? -(int64_t)v : v;
  snprintf(b, sizeof b, "%s%lld.%02lld", v < 0 ? "-" : "", (long long)(a / 100), (long long)(a % 100));
  return b;
}
const char* recKind(uint8_t k) {
  switch (k) {
    case REC_INPUT: return "input";
    case REC_OUTPUT: return "output";
    case REC_LOST: return "lost";
    case REC_BACK: return "back";
    case REC_RESTART: return "restart";
    case REC_VALUE: return "reading";
    case REC_HEALTH: return "health";
    case REC_START: return "gateway_start";
    case REC_NET: return "network";
    case REC_ALARM: return "alarm";
    case REC_CONTROL: return "control";
    case REC_SETUP: return "setup";
    default: return "other";
  }
}

std::string ctlWords(uint8_t r) {
  switch (r) {
    case CR_DONE: return "done";
    case CR_OFF_TX: return "refused: control isn't turned on at the TX";
    case CR_GONE: return "no answer from the board, so it may or may not have switched";
    case CR_CANT: return "refused: that output can't be controlled this way";
    case CR_STOPPED: return "not done: a rule or interlock at the site holds it as it is";
    case CR_BUSY: return "refused: another request is still being dealt with";
    case CR_PULSE: return "refused: it switches itself off, so it can only be asked to go on";
    case CR_OFF: return "refused: control is turned off at the site";
    case CR_UNSIGNED: return "refused: it wasn't signed by the server";
    case CR_REPEATED: return "refused: an old request, sent again";
    case CR_EXPIRED: return "refused: it came too late";
    case CR_NOT_LISTED: return "refused: it isn't on the site's list";
    case CR_NO_OWNER: return "refused: it needs the owner's yes, and no phone is set up for that";
    case CR_SAID_NO: return "refused: the owner said no";
    case CR_NO_ANSWER: return "refused: the owner didn't answer in time";
    case CR_FAKE_YES: return "refused: that yes wasn't from the owner's phone";
    case CR_NO_TIME: return "refused: the gateway doesn't know the time yet";
    case CR_DROPPED: return "refused: the connection dropped";
    case CR_TX_SILENT: return "no answer from the TX, so it may or may not have switched";
    case CR_ASKED: return "waiting for the owner";
    default: return "refused";
  }
}
// ---------- a TX's report ----------
static void p16(uint8_t* o, uint16_t v) { o[0] = (uint8_t)v; o[1] = (uint8_t)(v >> 8); }
static void p32(uint8_t* o, uint32_t v) { p16(o, (uint16_t)v); p16(o + 2, (uint16_t)(v >> 16)); }
static uint16_t g16(const uint8_t* i) { return (uint16_t)(i[0] | i[1] << 8); }
static uint32_t g32(const uint8_t* i) { return g16(i) | (uint32_t)g16(i + 2) << 16; }
void siteEntryPut(const SiteEntry& e, uint8_t o[SITE_ENTRY]) {
  p32(o, e.node);
  o[4] = e.flags;
  o[5] = e.start;
  p16(o + 6, e.inputs);
  p16(o + 8, e.outputs);
  p32(o + 10, e.uptime);
  o[14] = (uint8_t)e.temp;
  p16(o + 15, e.heapKb);
}
void siteEntryGet(const uint8_t i[SITE_ENTRY], SiteEntry& e) {
  e.node = g32(i);
  e.flags = i[4];
  e.start = i[5];
  e.inputs = g16(i + 6);
  e.outputs = g16(i + 8);
  e.uptime = g32(i + 10);
  e.temp = (int8_t)i[14];
  e.heapKb = g16(i + 15);
}

// ---------- names ----------
int SiteNames::find(uint32_t node) const {
  for (size_t i = 0; i < boards.size(); i++)
    if (boards[i].node == node) return (int)i;
  return -1;
}
int SiteView::boardNo(uint32_t node) const {
  int i = names_.find(node);
  if (i >= 0) return i + 1;
  int n = (int)names_.boards.size();
  for (const Live& b : b_)
    if (names_.find(b.node) < 0) {
      n++;
      if (b.node == node) return n;
    }
  return 0;
}
std::string SiteView::boardName(uint32_t node) const {
  if (!node) return "Gateway";
  int i = names_.find(node);
  if (i >= 0 && !names_.boards[i].name.empty()) return names_.boards[i].name;
  int n = boardNo(node);
  return n ? "Board " + std::to_string(n) : "A board no longer here";
}
std::string SiteView::inName(uint32_t node, uint8_t ch) const {
  int i = names_.find(node);
  if (i >= 0 && ch >= 1 && ch <= 16 && !names_.boards[i].in[ch - 1].empty()) return names_.boards[i].in[ch - 1];
  return "Input " + std::to_string(ch);
}
std::string SiteView::outName(uint32_t node, uint8_t ch) const {
  int i = names_.find(node);
  if (i >= 0 && ch >= 1 && ch <= 16 && !names_.boards[i].out[ch - 1].empty()) return names_.boards[i].out[ch - 1];
  return "Output " + std::to_string(ch);
}

// ---------- what's heard ----------
const SiteView::Live* SiteView::get(uint32_t node) const {
  for (const Live& b : b_)
    if (b.node == node) return &b;
  return nullptr;
}
SiteView::Live* SiteView::live(uint32_t node) {
  if (Live* b = const_cast<Live*>(get(node))) return b;
  if (!node || (int)b_.size() >= MAX) return nullptr;
  Live n;
  n.node = node;
  b_.push_back(n);
  return &b_.back();
}
void SiteView::rec(uint8_t kind, uint32_t node, uint8_t ch, uint8_t val, int32_t a, uint32_t now, uint32_t utc, bool soon) {
  changes_ += kind != REC_HEALTH && kind != REC_VALUE;
  if (!log_) return;
  Rec r;
  r.kind = kind;
  r.node = node;
  r.ch = ch;
  r.val = val;
  r.a = a;
  r.t = utc;
  log_->add(r, now, soon);
}
void SiteView::seen(Live& b, uint32_t now, uint32_t utc) {
  if (b.ever && !b.up) rec(REC_BACK, b.node, 0, 0, (int32_t)((now - b.lostAt) / 1000), now, utc, true);
  b.ever = b.up = true;
  b.heardAt = now;
}
void SiteView::lost(Live& b, uint32_t now, uint32_t utc) {
  if (!b.up) return;
  b.up = false;
  b.lostAt = b.heardAt;
  rec(REC_LOST, b.node, 0, 0, 0, now, utc, true);
}
static uint16_t alarmMask(const SiteNames& n, uint32_t node, bool out) {
  int i = n.find(node);
  return i < 0 ? 0 : out ? n.boards[i].alarmOut : n.boards[i].alarmIn;
}
void SiteView::masks(Live& b, uint16_t inputs, uint32_t now, uint32_t utc) {
  uint16_t moved = b.inKnown ? b.inputs ^ inputs : inputs;  // first heard: what's on now is news, what's off isn't
  uint16_t al = alarmMask(names_, b.node, false);
  b.inputs = inputs;
  b.inKnown = true;
  for (int c = 0; c < 16; c++) {
    if (!(moved >> c & 1)) continue;
    bool a = al >> c & 1;
    rec(a ? REC_ALARM : REC_INPUT, b.node, (uint8_t)(c + 1), inputs >> c & 1, 0, now, utc, a);
  }
}
void SiteView::beat(uint32_t node, uint16_t inputs, uint32_t uptime, uint8_t start, uint32_t now, uint32_t utc) {
  Live* b = live(node);
  if (!b) return;
  b->via = 0;
  if (b->ever && uptime + 5 < b->uptime) rec(REC_RESTART, node, 0, start, 0, now, utc, true);
  b->uptime = uptime;
  seen(*b, now, utc);
  masks(*b, inputs, now, utc);
}
void SiteView::input(uint32_t node, uint8_t ch, bool on, uint16_t inputs, uint32_t now, uint32_t utc) {
  Live* b = live(node);
  if (!b || ch < 1 || ch > 16) return;
  seen(*b, now, utc);
  uint16_t bit = 1u << (ch - 1);
  // A quick press can be over by the time its first frame lands: the mask then says "off" already. Log the press itself too.
  if (b->inKnown && on && !(inputs & bit) && !(b->inputs & bit)) masks(*b, b->inputs | bit, now, utc);
  masks(*b, inputs, now, utc);
}
void SiteView::outputs(uint32_t node, uint16_t outs, uint32_t now, uint32_t utc) {
  Live* b = live(node);
  if (!b) return;
  uint16_t moved = b->outKnown ? b->outputs ^ outs : outs, al = alarmMask(names_, node, true);
  b->outputs = outs;
  b->outKnown = true;
  for (int c = 0; c < 16; c++) {
    if (!(moved >> c & 1)) continue;
    bool a = al >> c & 1;
    rec(a ? REC_ALARM : REC_OUTPUT, node, (uint8_t)(c + 1), outs >> c & 1, a ? 1 : 0, now, utc, a);
  }
}
void SiteView::health(uint32_t node, int temp, uint16_t heapKb, uint32_t now, uint32_t utc) {
  Live* b = live(node);
  if (!b) return;
  b->temp = (int8_t)temp;
  b->heapKb = heapKb;
  b->health = true;
  if (b->healthAt && (int32_t)(now - b->healthAt) < (int32_t)HEALTH_MS) return;
  b->healthAt = now | 1;
  rec(REC_HEALTH, node, 0, (uint8_t)(temp + 100), heapKb, now, utc, false);
  for (auto& v : b->vals) rec(REC_VALUE, node, v.first, 0, v.second, now, utc, false);
}
void SiteView::report(uint32_t via, const SiteEntry& e, uint32_t now, uint32_t utc) {
  Live* b = live(e.node);
  if (!b) return;
  if (!b->via && b->ever && b->up) return;  // we hear it ourselves: that's better
  b->via = via;
  if (!(e.flags & SE_HEARD)) {
    if (!b->ever) {  // never heard since the gateway started, and its TX can't hear it either
      b->ever = b->up = true;
      b->heardAt = now;
    }
    lost(*b, now, utc);
    return;
  }
  if (b->ever && (e.flags & SE_BEAT) && e.uptime + 5 < b->uptime) rec(REC_RESTART, e.node, 0, e.start, 0, now, utc, true);
  if (e.flags & SE_BEAT) b->uptime = e.uptime;
  seen(*b, now, utc);
  if (e.flags & SE_BEAT) masks(*b, e.inputs, now, utc);
  if (e.flags & SE_OUTPUTS) outputs(e.node, e.outputs, now, utc);
  if (e.flags & SE_HEALTH) health(e.node, e.temp, e.heapKb, now, utc);
}
void SiteView::value(uint32_t node, uint8_t ch, int32_t v, uint32_t) {
  Live* b = live(node);
  if (!b) return;
  for (auto& x : b->vals)
    if (x.first == ch) {
      x.second = v;
      return;
    }
  if (b->vals.size() < 8) b->vals.push_back({ch, v});
}
void SiteView::left(uint32_t node) {
  for (size_t i = 0; i < b_.size(); i++)
    if (b_[i].node == node) {
      b_.erase(b_.begin() + i);
      changes_++;
      return;
    }
}
void SiteView::net(bool up, uint32_t now, uint32_t utc) {
  if (netSaid_ && up == netUp_) return;
  netUp_ = up;
  if (netSaid_ || up) rec(REC_NET, 0, 0, up, 0, now, utc, true);
  netSaid_ = true;
}
void SiteView::started(uint8_t why, uint32_t now, uint32_t utc) { rec(REC_START, 0, 0, why, 0, now, utc, true); }
void SiteView::poll(uint32_t now, uint32_t utc) {
  for (Live& b : b_) {
    if (!b.up) continue;
    if (!b.via && now - b.heardAt > GONE_MS) lost(b, now, utc);
    // Its TX has gone quiet: nothing is known about it any more. The TX's own dropout says why.
    if (b.via && now - b.heardAt > 90000) lost(b, now, utc);
  }
}

// ---------- what it says ----------
int SiteView::missing() const {
  int n = 0;
  for (const Live& b : b_) n += b.ever && !b.up;
  for (const SiteBoard& s : names_.boards) n += !get(s.node);
  return n;
}
int SiteView::alarmsOn() const {
  int n = 0;
  for (const Live& b : b_) {
    n += __builtin_popcount(b.inputs & alarmMask(names_, b.node, false));
    n += __builtin_popcount(b.outputs & alarmMask(names_, b.node, true));
  }
  return n;
}
std::string SiteView::headline() const {
  for (const Live& b : b_) {
    uint16_t a = b.inputs & alarmMask(names_, b.node, false), o = b.outputs & alarmMask(names_, b.node, true);
    for (int c = 0; c < 16; c++) {
      if (a >> c & 1) return "Alarm: " + inName(b.node, (uint8_t)(c + 1)) + " at " + boardName(b.node) + ".";
      if (o >> c & 1) return "Alarm: " + outName(b.node, (uint8_t)(c + 1)) + " at " + boardName(b.node) + ".";
    }
  }
  int n = missing();
  if (n) {
    std::string who;
    for (const Live& b : b_)
      if (b.ever && !b.up && who.empty()) who = boardName(b.node);
    for (const SiteBoard& s : names_.boards)
      if (!get(s.node) && who.empty()) who = boardName(s.node);
    return who + " isn't answering" + (n > 1 ? ", and " + std::to_string(n - 1) + " more" : "") + ". Check it has power, then its antenna.";
  }
  if (b_.empty()) return "Nothing heard yet. Check the TX is on.";
  return "All good.";
}
std::string SiteView::isoTime(uint32_t utc) {
  if (!utc) return "";
  time_t t = utc;
  struct tm l;
  localtime_r(&t, &l);
  char b[40], z[8];
  strftime(b, sizeof b, "%Y-%m-%dT%H:%M:%S", &l);
  strftime(z, sizeof z, "%z", &l);
  std::string s = std::string(b) + z;
  if (strlen(z) == 5) s.insert(s.size() - 2, ":");
  return s;
}

static const char* startWords(uint8_t w) {
  switch (w) {
    case START_POWER: return "the power came on";
    case START_CRASH: return "it crashed";
    case START_FROZE: return "it had frozen";
    case START_ASKED: return "it was asked to";
    case START_BROWNOUT: return "the power dipped";
    case START_PIN: return "its reset button was pressed";
    default: return "";
  }
}
std::string SiteView::recText(const Rec& r) const {
  std::string at = " (" + boardName(r.node) + ")", why = startWords(r.val);
  switch (r.kind) {
    case REC_INPUT: return inName(r.node, r.ch) + (r.val ? " on" : " off") + at;
    case REC_OUTPUT: return outName(r.node, r.ch) + (r.val ? " switched on" : " switched off") + at;
    case REC_ALARM: return (r.val ? "ALARM: " : "Alarm over: ") + (r.a == 1 ? outName(r.node, r.ch) : inName(r.node, r.ch)) + at;
    case REC_LOST: return boardName(r.node) + " stopped answering";
    case REC_BACK: return boardName(r.node) + " is back after " + longText(r.a < 0 ? 0 : r.a);
    case REC_RESTART: return boardName(r.node) + " restarted" + (why.empty() ? "" : ": " + why);
    case REC_START: return "The gateway started" + (why.empty() ? "" : ": " + why);
    case REC_NET: return r.val ? "Network cable connected" : "Network cable disconnected";
    case REC_HEALTH: return boardName(r.node) + " is well: " + std::to_string((int)r.val - 100) + " C, " + std::to_string(r.a) + " KB memory free";
    case REC_SETUP: return "The gateway's settings were changed";
    case REC_VALUE: {
      std::string name = "Reading " + std::to_string(r.ch), unit;
      int i = names_.find(r.node);
      if (i >= 0)
        for (const SiteReading& x : names_.boards[i].readings)
          if (x.ch == r.ch) {
            if (!x.name.empty()) name = x.name;
            unit = x.unit;
          }
      return name + " " + hundredths(r.a) + (unit.empty() ? "" : " " + unit) + at;
    }
    case REC_CONTROL: {
      size_t w = (r.a >> 8) & 255;
      std::string asker = w < who.size() && !who[w].empty() ? who[w] : "An AI";
      return asker + " asked for " + (r.node ? outName(r.node, r.ch) + (r.val ? " on" : " off") + at : std::string("an output")) + ": " + ctlWords((uint8_t)(r.a & 255));
    }
    default: return "Something happened" + at;
  }
}
static std::string recName(const SiteView& v, const Rec& r) {
  if (r.kind == REC_INPUT || (r.kind == REC_ALARM && r.a != 1)) return v.inName(r.node, r.ch);
  if (r.kind == REC_OUTPUT || (r.kind == REC_CONTROL && r.node) || r.kind == REC_ALARM) return v.outName(r.node, r.ch);
  return "";
}
std::string SiteView::recJson(const Rec& r) const {
  std::string o = "{\"v\":" + std::to_string(SITE_FORMAT) + ",\"n\":" + std::to_string(r.n) + ",\"time\":";
  o += r.t ? jsonText(isoTime(r.t)) : "null";
  o += ",\"utc\":" + std::to_string(r.t) + ",\"site\":" + jsonText(names_.site) + ",\"kind\":\"" + recKind(r.kind) + "\",\"board\":" +
       jsonText(boardName(r.node)) + ",\"board_no\":" + std::to_string(boardNo(r.node));
  std::string name = recName(*this, r);
  if (!name.empty()) o += ",\"name\":" + jsonText(name) + ",\"on\":" + (r.val ? "true" : "false");
  if (r.kind == REC_BACK) o += ",\"away_s\":" + std::to_string(r.a);
  if (r.kind == REC_HEALTH) o += ",\"temp_c\":" + std::to_string((int)r.val - 100) + ",\"memory_kb\":" + std::to_string(r.a);
  if (r.kind == REC_VALUE) o += ",\"value\":" + hundredths(r.a);
  return o + ",\"text\":" + jsonText(recText(r)) + "}";
}
const char* SiteView::csvHead() { return "version,number,time,site,kind,board,name,value,text\r\n"; }
std::string SiteView::recCsv(const Rec& r) const {
  std::string name = recName(*this, r), val;
  if (!name.empty()) val = r.val ? "on" : "off";
  if (r.kind == REC_BACK) val = std::to_string(r.a);
  if (r.kind == REC_VALUE) val = hundredths(r.a);
  if (r.kind == REC_HEALTH) val = std::to_string((int)r.val - 100);
  return std::to_string(SITE_FORMAT) + "," + std::to_string(r.n) + "," + isoTime(r.t) + "," + csvText(names_.site) + "," + recKind(r.kind) +
         "," + csvText(boardName(r.node)) + "," + csvText(name) + "," + val + "," + csvText(recText(r)) + "\r\n";
}
std::vector<std::string> SiteView::faults(uint32_t now) const {
  std::vector<std::string> f;
  for (const Live& b : b_)
    if (b.ever && !b.up) f.push_back(boardName(b.node) + " last answered " + agoText((now - b.heardAt) / 1000));
  for (const SiteBoard& s : names_.boards)
    if (!get(s.node)) f.push_back(boardName(s.node) + " hasn't been heard since the gateway started");
  return f;
}
std::string SiteView::statusJson(uint32_t now, uint32_t utc) const {
  std::string o = "{\"v\":" + std::to_string(SITE_FORMAT) + ",\"site\":" + jsonText(names_.site) + ",\"time\":" +
                  (utc ? jsonText(isoTime(utc)) : "null") + ",\"utc\":" + std::to_string(utc) + ",\"headline\":" + jsonText(headline()) +
                  ",\"ok\":" + (missing() || alarmsOn() || b_.empty() ? "false" : "true") + ",\"boards\":[";
  bool first = true;
  auto put = [&](uint32_t node, const Live* b) {
    int i = names_.find(node);
    if (!first) o += ",";
    first = false;
    o += "{\"no\":" + std::to_string(boardNo(node)) + ",\"name\":" + jsonText(boardName(node)) + ",\"alive\":" +
         (b && b->up ? "true" : "false") + ",\"heard_s\":" + (b && b->ever ? std::to_string((now - b->heardAt) / 1000) : "null");
    for (int out = 0; out < 2; out++) {
      o += out ? ",\"outputs\":[" : ",\"inputs\":[";
      bool f2 = true;
      for (int c = 0; c < 16; c++) {
        bool known = b && (out ? b->outKnown : b->inKnown), on = known && ((out ? b->outputs : b->inputs) >> c & 1);
        bool named = i >= 0 && !(out ? names_.boards[i].out[c] : names_.boards[i].in[c]).empty();
        if (!named && !on) continue;
        if (!f2) o += ",";
        f2 = false;
        o += "{\"no\":" + std::to_string(c + 1) + ",\"name\":" + jsonText(out ? outName(node, (uint8_t)(c + 1)) : inName(node, (uint8_t)(c + 1))) +
             ",\"on\":" + (known ? on ? "true" : "false" : "null");
        if (alarmMask(names_, node, out) >> c & 1) o += ",\"alarm\":true";
        o += "}";
      }
      o += "]";
    }
    o += ",\"readings\":[";
    if (b)
      for (size_t k = 0; k < b->vals.size(); k++) {
        std::string name = "Reading " + std::to_string(b->vals[k].first), unit;
        if (i >= 0)
          for (const SiteReading& x : names_.boards[i].readings)
            if (x.ch == b->vals[k].first) {
              if (!x.name.empty()) name = x.name;
              unit = x.unit;
            }
        o += std::string(k ? "," : "") + "{\"name\":" + jsonText(name) + ",\"value\":" + hundredths(b->vals[k].second) + ",\"unit\":" + jsonText(unit) + "}";
      }
    o += "]";
    if (b && b->health) o += ",\"temp_c\":" + std::to_string(b->temp) + ",\"memory_kb\":" + std::to_string(b->heapKb);
    o += "}";
  };
  for (const SiteBoard& s : names_.boards) put(s.node, get(s.node));
  for (const Live& b : b_)
    if (names_.find(b.node) < 0) put(b.node, &b);
  o += "],\"faults\":[";
  std::vector<std::string> f = faults(now);
  for (size_t i = 0; i < f.size(); i++) o += (i ? "," : "") + jsonText(f[i]);
  return o + "]}";
}
std::string SiteView::boardsHtml(uint32_t now) const {
  std::string o;
  auto put = [&](uint32_t node, const Live* b) {
    int i = names_.find(node);
    bool up = b && b->up;
    o += "<div class=\"b" + std::string(up ? "" : " bad") + "\"><h2>" + htmlText(boardName(node)) + "</h2><p>" +
         (b && b->ever ? (up ? "Working. Heard " : "Not answering. Last heard ") + agoText((now - b->heardAt) / 1000) : std::string("Not heard yet")) + "</p><ul>";
    for (int out = 0; out < 2; out++)
      for (int c = 0; c < 16; c++) {
        if (!b || !(out ? b->outKnown : b->inKnown)) continue;
        bool on = (out ? b->outputs : b->inputs) >> c & 1;
        bool named = i >= 0 && !(out ? names_.boards[i].out[c] : names_.boards[i].in[c]).empty();
        if (!named && !on) continue;
        o += "<li>" + htmlText(out ? outName(node, (uint8_t)(c + 1)) : inName(node, (uint8_t)(c + 1))) + ": <b>" + (on ? "on" : "off") + "</b>" +
             (up ? "" : " when last heard") + "</li>";
      }
    o += "</ul></div>";
  };
  for (const SiteBoard& s : names_.boards) put(s.node, get(s.node));
  for (const Live& b : b_)
    if (names_.find(b.node) < 0) put(b.node, &b);
  return o;
}

}  // namespace ratcomms
