// The gateway's log, what it says about the site, and signing in to its page (item 53). No board needed.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <map>
#include <string>
#include "../src/acks.h"
#include "../src/gwpage.h"
#include "../src/packet.h"
#include "../src/pagelogin.h"
#include "../src/sitelog.h"
#include "../src/siteview.h"
#include "mbedtls/md.h"
#include "mbedtls/pkcs5.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

struct MemFs : LogFs {
  std::map<uint32_t, std::string> f;
  bool full = false;
  int tear = 0;  // write only this many bytes of the next append, then fail (a power cut or a full chip)
  int list(uint32_t* ids, int cap) override {
    int n = 0;
    for (auto it = f.rbegin(); it != f.rend() && n < cap; ++it) ids[n++] = it->first;  // not in order, on purpose
    return n;
  }
  uint32_t size(uint32_t id) override { return f.count(id) ? (uint32_t)f[id].size() : 0; }
  bool append(uint32_t id, const void* d, size_t n) override {
    if (full) return false;
    if (tear) {
      f[id].append((const char*)d, tear);
      tear = 0;
      return false;
    }
    f[id].append((const char*)d, n);
    return true;
  }
  size_t read(uint32_t id, uint32_t off, void* d, size_t n) override {
    if (!f.count(id) || off >= f[id].size()) return 0;
    size_t k = f[id].size() - off < n ? f[id].size() - off : n;
    memcpy(d, f[id].data() + off, k);
    return k;
  }
  void remove(uint32_t id) override { f.erase(id); }
};
static Rec mk(uint32_t t, uint8_t kind = REC_INPUT) {
  Rec r;
  r.t = t;
  r.kind = kind;
  r.node = 7;
  r.ch = 1;
  return r;
}
static bool has(const std::string& s, const char* x) { return s.find(x) != std::string::npos; }

static void logTests() {
  MemFs fs;
  Rec out[80];
  {
    SiteLog l;
    l.begin(&fs);
    CHECK(l.first() == 0 && l.last() == 0 && l.read(1, out, 80) == 0);
    for (int i = 0; i < 10; i++) l.add(mk(1000 + i), i, false);
    CHECK(fs.f.empty());                            // not a write for each one
    CHECK(l.read(1, out, 80) == 10 && out[9].n == 10);  // but they show already
    l.poll(4000, 2000);
    CHECK(fs.f.empty());
    l.poll(5100, 2000);
    CHECK(fs.f.size() == 1);
    l.add(mk(1010, REC_ALARM), 5200, true);
    l.poll(5201, 2000);                             // an alarm is saved at once
    CHECK(fs.f.begin()->second.size() == 11 * sizeof(Rec));
  }
  {  // power cut half way through a record: it's dropped, the rest and the numbering go on
    fs.f.begin()->second.append("abc");
    SiteLog l;
    l.begin(&fs);
    const uint32_t N = 12 + SiteLog::SKIP;          // a live server may have 12 on already: those numbers aren't used again
    CHECK(l.last() == 11 && l.top() == N - 1 && l.count() == 11);
    CHECK(l.add(mk(1020), 0, true) == N && l.last() == N && l.count() == 12);
    CHECK(l.save());
    int n = l.read(1, out, 80);
    CHECK(n == 12);
    for (int i = 0; i < n; i++) CHECK(out[i].n == (i < 11 ? (uint32_t)i + 1 : N));
    CHECK(l.read(12, out, 80) == 1 && out[0].n == N && l.read(N + 1, out, 80) == 0);
    CHECK(l.since(1010) == 11 && l.since(999) == 1 && l.since(5000) == N + 1);
    CHECK(l.back(1) == N && l.back(2) == 11 && l.back(3) == 10 && l.back(500) == 1);
    fs.tear = 30;                                   // a write that fails part way
    l.add(mk(1030), 0, true);
    l.add(mk(1031), 0, true);
    l.poll(1, 2000);
    CHECK(l.read(1, out, 80) == 14);                // nothing lost while it's still in memory
    CHECK(l.save());
    CHECK(l.read(1, out, 80) == 14 && out[13].t == 1031);
  }
  {  // power that keeps going: 500 restarts don't push the older log out
    MemFs m;
    uint32_t t = 1700000000, was = 0;
    for (int b = 0; b < 500; b++, t += 600) {
      SiteLog l;
      l.begin(&m);
      CHECK(!b || l.last() == was);
      l.add(mk(t), 0, true);
      l.add(mk(t + 1), 0, true);
      was = l.last();
      CHECK(l.save());
      l.add(mk(t + 2), 1, false);                   // not saved in time
    }
    SiteLog l;
    l.begin(&m);
    CHECK(m.f.size() == 1 && l.count() == 1000 && l.first() == 1);
    uint32_t n = 1, seen = 0, before = 0;
    for (int k; (k = l.read(n, out, 80)) > 0; n = out[k - 1].n + 1)
      for (int i = 0; i < k; i++, seen++) {
        CHECK(out[i].n > before && out[i].t == 1700000000 + seen / 2 * 600 + seen % 2);
        before = out[i].n;
      }
    CHECK(seen == 1000 && l.read(l.back(30), out, 80) == 30 && out[29].n == was);
    CHECK(l.read(l.since(1700000000 + 6000), out, 1) == 1 && out[0].t == 1700006000);
  }
  {  // storage that never works: the board carries on and says so
    MemFs bad;
    bad.full = true;
    SiteLog l;
    l.begin(&bad);
    for (int i = 0; i < 300; i++) {
      l.add(mk(i + 1), i * 1000, true);
      l.poll(i * 1000, 5000);
    }
    CHECK(l.lostRecords() == 300 - SiteLog::BUF && l.read(1, out, 80) == SiteLog::BUF && out[63].n == 300);
  }
  {  // 90 days, oldest first
    MemFs m;
    SiteLog l;
    l.begin(&m);
    uint32_t t = 1700000000, now = 0;
    for (int i = 0; i < 100000; i++, t += 120, now += 120000) {  // 139 days
      l.add(mk(t), now, false);
      l.poll(now, t);
    }
    l.save();
    CHECK(l.read(l.first(), out, 1) == 1);
    CHECK(out[0].t >= t - SiteLog::KEEP_S - SiteLog::SEG * 120 && out[0].t < t - 89u * 86400);
    size_t bytes = 0;
    for (auto& f : m.f) bytes += f.second.size();
    CHECK(bytes < 2600000);
    uint32_t s = l.since(t - 86400);
    CHECK(l.read(s, out, 1) == 1 && out[0].t >= t - 86400 && out[0].t < t - 86400 + 121);
  }
  {  // a very busy site: never more than its share, whatever the days say
    MemFs m;
    SiteLog l;
    l.begin(&m);
    for (int i = 0; i < 200000; i++) {
      l.add(mk(1700000000 + i), i, false);
      if (i % 40 == 0) l.save();
    }
    l.save();
    size_t bytes = 0;
    for (auto& f : m.f) bytes += f.second.size();
    CHECK(m.f.size() <= (size_t)SiteLog::MAX_SEGS && bytes <= (size_t)SiteLog::MAX_SEGS * SiteLog::SEG * sizeof(Rec));
    CHECK(l.last() == 200000 && l.first() > 1);
  }
}

static const uint32_t TX = 0xA1, RX = 0xB2, RX2 = 0xC3;
static SiteNames names() {
  SiteNames n;
  n.site = "12 High St, \"shop\"";
  SiteBoard t, r;
  t.node = TX;
  t.name = "Office <TX>";
  t.in[0] = "Open button";
  t.in[1] = "Panic";
  t.alarmIn = 2;
  r.node = RX;
  r.name = "Gate";
  r.via = TX;
  r.out[0] = "Gate motor";
  r.readings.push_back({17, "Battery", "V"});
  n.boards = {t, r};
  return n;
}
static void viewTests() {
  setenv("TZ", "AEST-10AEDT,M10.1.0,M4.1.0/3", 1);
  tzset();
  const uint32_t U = 1766390531;  // 22 Dec 2025, 08:02:11 UTC
  CHECK(SiteView::isoTime(U) == "2025-12-22T19:02:11+11:00" && SiteView::isoTime(0) == "");
  CHECK(SiteView::isoTime(1782000000).substr(19) == "+10:00");  // winter
  MemFs fs;
  SiteLog log;
  log.begin(&fs);
  SiteView v;
  v.begin(&log);
  v.setNames(names());
  Rec out[80];
  CHECK(has(v.headline(), "Office <TX> isn't answering"));
  v.beat(TX, 0, 100, START_POWER, 1000, U);
  SiteEntry e;
  e.node = RX;
  e.uptime = 90;
  e.flags = SE_HEARD | SE_BEAT | SE_OUTPUTS;
  uint8_t raw[SITE_ENTRY];
  siteEntryPut(e, raw);
  SiteEntry b;
  siteEntryGet(raw, b);
  CHECK(b.node == RX && b.uptime == 90 && b.flags == e.flags);
  v.report(TX, e, 1000, U);
  CHECK(v.headline() == "All good." && v.missing() == 0);
  CHECK(log.last() == 0);  // nothing happened yet
  v.input(TX, 1, true, 1, 2000, U);
  v.beat(TX, 1, 101, START_POWER, 2100, U);  // the same thing again, in a check-in: written once
  CHECK(log.read(1, out, 80) == 1 && v.recText(out[0]) == "Open button on (Office <TX>)");
  e.outputs = 1;
  v.report(TX, e, 2100, U);
  v.report(TX, e, 2200, U);  // two copies of a report
  CHECK(log.read(1, out, 80) == 2 && v.recText(out[1]) == "Gate motor switched on (Gate)");
  v.input(TX, 1, false, 0, 2500, U);
  v.input(TX, 1, true, 0, 3000, U);  // over again before its first frame landed: the press still shows
  CHECK(log.read(1, out, 80) == 5 && out[3].val == 1 && out[4].val == 0);
  v.input(TX, 2, true, 2, 4000, U);
  CHECK(log.read(6, out, 80) == 1 && out[0].kind == REC_ALARM && has(v.headline(), "Alarm: Panic at Office") && v.alarmsOn() == 1);
  v.beat(TX, 0, 104, START_POWER, 5000, U);
  CHECK(v.headline() == "All good.");
  // the RX goes quiet and comes back, then restarts
  uint32_t c = v.changes();
  e.flags &= ~SE_HEARD;
  v.report(TX, e, 6000, U);
  v.report(TX, e, 6100, U);
  CHECK(log.read(8, out, 80) == 1 && out[0].kind == REC_LOST && v.changes() == c + 1);
  CHECK(has(v.headline(), "Gate isn't answering. Check it has power"));
  e.flags |= SE_HEARD;
  e.uptime = 3;
  e.start = START_BROWNOUT;
  v.report(TX, e, 26000, U);
  CHECK(log.read(9, out, 80) == 2);
  CHECK(v.recText(out[0]) == "Gate restarted: the power dipped" && has(v.recText(out[1]), "Gate is back after 2"));
  // the TX itself goes quiet: said once
  v.poll(30000, U);
  CHECK(has(v.headline(), "Office <TX> isn't answering"));
  v.poll(31000, U);
  CHECK(log.last() == 11);
  v.beat(TX, 0, 130, START_POWER, 40000, U);
  // once an hour, not once a message
  for (int i = 0; i < 100; i++) v.health(TX, 41, 180, 41000 + i * 1000, U);
  v.value(RX, 17, 1262, 41000);
  e.flags |= SE_HEALTH;
  e.temp = -3;
  e.heapKb = 200;
  v.report(TX, e, 42000, U);
  CHECK(log.last() == 15);
  CHECK(log.read(13, out, 80) == 3 && v.recText(out[1]) == "Gate is well: -3 C, 200 KB memory free" && v.recText(out[2]) == "Battery 12.62 V (Gate)");
  // what goes outside: names and numbers in a list, never a board's id
  std::string all;
  for (int i = 1; i <= 15; i++) {
    log.read(i, out, 1);
    all += v.recJson(out[0]) + v.recCsv(out[0]);
  }
  std::string st = v.statusJson(50000, U), page = v.boardsHtml(50000);
  for (const char* id : {"000000a1", "000000b2", "a1b2", "\"node\""}) CHECK(!has(all, id) && !has(st, id) && !has(page, id));
  CHECK(has(page, "Office &lt;TX&gt;") && !has(page, "<TX>"));
  CHECK(has(st, "\"site\":\"12 High St, \\\"shop\\\"\"") && has(st, "\"name\":\"Gate motor\",\"on\":true") && has(st, "\"unit\":\"V\""));
  CHECK(has(all, "\"12 High St, \"\"shop\"\"\""));
  CHECK(csvText("=cmd|x") == "'=cmd|x" && csvText("a,b") == "\"a,b\"" && jsonText("a\nb\"") == "\"a\\u000ab\\\"\"");
  // a board nobody named yet has a number, and one that left is gone
  v.beat(RX2, 0, 5, 0, 50000, U);
  CHECK(v.boardName(RX2) == "Board 3" && v.missing() == 0);
  v.left(RX2);
  CHECK(!v.get(RX2));
}

static void loginTests() {
  PageLogin p;
  uint8_t k[32], n1[16], n2[16], mac[32], sid[16], sid2[16];
  memset(k, 5, 32);
  memset(n1, 1, 16);
  memset(n2, 2, 16);
  memset(sid, 9, 16);
  memset(sid2, 8, 16);
  auto sign = [&](const uint8_t* n) { mbedtls_md_hmac(mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), k, 32, n, 16, mac); };
  sign(n1);
  CHECK(!p.login(n1, mac, sid, 0));  // no password set: nobody gets in
  p.setKey(k);
  CHECK(!p.login(n1, mac, sid, 0) && p.fails() == 0);  // a number it never gave
  p.issue(n1, 0);
  CHECK(p.login(n1, mac, sid, 10) && p.session(sid, 20) && !p.session(sid2, 20));
  CHECK(!p.login(n1, mac, sid2, 30));  // the same answer again: refused
  p.issue(n1, 40);
  CHECK(!p.login(n1, mac, sid2, 40 + PageLogin::NONCE_MS + 1));  // too late
  uint32_t now = 1000000, waits[4];
  for (int i = 0; i < 4; i++) {  // wrong tries wait longer and longer, whichever number is used
    p.issue(n2, now);
    uint8_t bad[32] = {1};
    CHECK(!p.login(n2, bad, sid2, now));
    waits[i] = p.waitMs(now);
    sign(n2);
    p.issue(n2, now);
    CHECK(!p.login(n2, mac, sid2, now + 1));  // even the right one waits
    now += waits[i] + 2;
  }
  CHECK(waits[0] >= 1000 && waits[1] >= 2000 && waits[2] >= 4000 && waits[3] >= 8000);
  p.issue(n2, now);
  CHECK(p.login(n2, mac, sid2, now) && p.waitMs(now) == 0);
  CHECK(!p.session(sid2, now + PageLogin::IDLE_MS + 1));  // left open
  p.issue(n2, now);
  CHECK(p.login(n2, mac, sid2, now));
  p.signOut(sid2);
  CHECK(!p.session(sid2, now));
  p.issue(n2, now);
  CHECK(p.login(n2, mac, sid2, now));
  p.setKey(k);  // a new password signs everyone out
  CHECK(!p.session(sid2, now));
}

static void messageTests() {
  uint8_t b[MAX_PAYLOAD];
  Message m, d;
  // A gateway's "written down" is a type of its own: the answers list never sees it, so it can't settle a press.
  m.type = MSG_GW_ACK;
  m.to = 5;
  m.eventSeq = 77;
  m.channel = 3;
  m.value = 1;
  size_t n = encodeMessage(m, b, sizeof b);
  CHECK(n == 9 && decodeMessage(b, n, d) && d.type == MSG_GW_ACK && d.type != MSG_ACK && d.eventSeq == 77 && d.to == 5);
  AckTracker a;
  a.add(77, 3, 1, 0, 30, 9);
  if (d.type == MSG_ACK) a.onAck(d.eventSeq, d.channel, d.value, 5);  // what the firmware does with it
  CHECK(a.acked() == 0 && a.users(3) == 0);
  // Check-ins outside a group with a gateway are byte for byte what they were.
  Message h;
  h.type = MSG_HEARTBEAT;
  h.ext = true;
  h.flags2 = HB2_KNOWN;
  h.start = START_POWER;
  h.outputs = 0xFFFF;
  CHECK(encodeMessage(h, b, sizeof b) == 14);
  h.flags3 = HB3_ASKED | HB3_OUTPUTS;
  n = encodeMessage(h, b, sizeof b);
  CHECK(n == 17 && decodeMessage(b, n, d) && d.outputs == 0xFFFF && d.flags3 == h.flags3 && d.start == START_POWER);
  CHECK(decodeMessage(b, 14, d) && d.flags3 == 0);
  Message s;
  s.type = MSG_SITE;
  s.to = 9;
  s.otaN = SITE_ENTRY * SITE_PER_FRAME;
  s.otaData[s.otaN - 1] = 42;
  n = encodeMessage(s, b, sizeof b);
  CHECK(n && pairFits(n) >= 1 && decodeMessage(b, n, d) && d.otaN == s.otaN && d.otaData[s.otaN - 1] == 42);
  CHECK(!decodeMessage(b, n - 1, d));
}

int main(int argc, char**) {
  if (argc > 1) {  // for the page's own test: write its script out
    fputs(GW_JS, stdout);
    return 0;
  }
  logTests();
  viewTests();
  loginTests();
  messageTests();
  if (!fails) printf("gateway tests passed\n");
  return fails ? 1 : 0;
}
