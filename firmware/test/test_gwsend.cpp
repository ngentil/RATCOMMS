// When a gateway may send (above all the GitHub cap), the daily files, and the alarm format (item 53 round B). No board needed.
// "test_gwsend dc09" prints alarm messages for server/tests to check against a receiver.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <vector>
#include "../src/dc09.h"
#include "../src/gwsend.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)
static const uint32_t U = 1766390531;  // 22 Dec 2025, 19:02:11 in Melbourne

static void capTests() {
  SendCap c;
  CHECK(c.wait(U, 5000) == 0);  // never sent: the first event goes at once
  CHECK(c.take(U, 5000));
  CHECK(c.wait(U + 1, 6000) == 899);
  // Whoever asks, however often: an alarm, a retry, Send now. All of them come through take().
  int sent = 0;
  for (uint32_t s = 1; s <= 3600; s++) sent += c.take(U + s, 5000 + s * 1000);
  CHECK(sent == 4);  // four in an hour, never five
  // The clock put forward an hour (or back) doesn't open it.
  SendCap f;
  CHECK(f.take(U, 1000));
  CHECK(!f.take(U + 7200, 60000) && f.wait(U + 7200, 60000) == 841);
  CHECK(!f.take(U - 7200, 60000));
  CHECK(f.take(U - 7200, 901000));
  // A restart: the last send's time comes back from flash.
  SendCap r;
  r.load(U);
  CHECK(r.wait(U + 100, 3000) == 800 && !r.take(U + 100, 3000));
  CHECK(r.take(U + 900, 803000));
  // A restart with no idea of the time: 15 minutes from power-up, since nobody can tell when the last send was.
  SendCap n;
  n.load(U);
  CHECK(!n.take(0, 3000) && n.wait(0, 100000) == 800 && n.take(0, 900000));
  SendCap never;
  CHECK(!never.take(0, 1000));  // even if it has never sent
  // A last send "in the future" (a clock that was wrong) can't lock it for ever, or let it in early.
  SendCap w;
  w.load(U + 999999);
  CHECK(!w.take(U, 1000) && w.take(U, 900000));
  // GitHub says slow down.
  SendCap h;
  h.take(U, 0);
  h.hold(3600, 1000);
  CHECK(!h.take(U + 1000, 1000000) && h.wait(U + 1000, 1000000) == 2601 && h.take(U + 3700, 3700000));
  // Restarting over and over doesn't help.
  uint32_t saved = 0;
  sent = 0;
  for (int i = 0; i < 120; i++) {
    SendCap x;
    x.load(saved);
    if (x.take(U + i * 30, 4000)) {
      sent++;
      saved = x.last();
    }
  }
  CHECK(sent == 4);
}

static void dayTests() {
  CHECK(dayOf(U) == "2025-12-22" && dayOf(0) == "");
  uint32_t d = dayStart(U);
  CHECK(SiteView::isoTime(d) == "2025-12-22T00:00:00+11:00" && nextDay(d) == d + 86400);
  uint32_t ch = dayStart(1775311200);  // 5 April 2026: 25 hours long
  CHECK(SiteView::isoTime(ch).substr(0, 10) == "2026-04-05" && nextDay(ch) - ch == 25 * 3600);
  CHECK(!dailyDue(U, U - 3600) && dailyDue(U, U - 86400) && dailyDue(U, 0) && !dailyDue(0, 0));
  uint32_t two = d + 2 * 3600, four = d + 4 * 3600;
  CHECK(!dailyDue(two, d - 20 * 3600) && dailyDue(four, d - 20 * 3600) && !dailyDue(four, d + 3 * 3600 + 5));
  std::string r;
  CHECK(repoOk("nathan/site-logs", r) && r == "nathan/site-logs");
  CHECK(repoOk(" https://github.com/acme/logs.git ", r) && r == "acme/logs");
  CHECK(repoOk("https://github.com/acme/logs/tree/main/x", r) && r == "acme/logs");
  for (const char* bad : {"", "logs", "/logs", "a/", "a/b c", "https://evil.com/a/b?x", "a/..", "a/b\r\nHost: x"}) CHECK(!repoOk(bad, r));
  CHECK(slug("12 High St, \"shop\"") == "12-high-st-shop" && slug("../../x") == "x" && slug("***") == "site");

  SiteView v;
  SiteNames n;
  n.site = "S";
  SiteBoard b;
  b.node = 5;
  b.name = "TX";
  b.in[0] = "Door";
  n.boards.push_back(b);
  v.setNames(n);
  std::vector<Rec> log;
  for (int i = 0; i < 50; i++) {
    Rec x;
    x.n = i + 1;
    x.t = i < 3 ? 0 : d - 3600 * 5 + i * 1800;
    x.kind = i % 10 == 9 ? REC_HEALTH : REC_INPUT;
    x.node = 5;
    x.ch = 1;
    x.val = i & 1;
    log.push_back(x);
  }
  auto read = [&](uint32_t from, Rec* o, int cap) {
    int k = 0;
    for (auto& x : log)
      if (x.n >= from && k < cap) o[k++] = x;
    return k;
  };
  std::string txt, js, again;
  auto to = [](std::string& s) { return [&s](const std::string& p) { s += p; return true; }; };
  CHECK(dayFile(v, read, 1, d, nextDay(d), false, to(txt)) && dayFile(v, read, 1, d, nextDay(d), true, to(js)));
  CHECK(txt.substr(0, 20) == "00:00 Door off (TX)\n" && txt.find("KB") == std::string::npos);
  CHECK(js.substr(0, 3) == "[\n{" && js.substr(js.size() - 4) == "}\n]\n" && js.find("\"n\":11,") != std::string::npos && js.find("\"n\":10,") == std::string::npos);
  dayFile(v, read, 1, d, nextDay(d), true, to(again));
  CHECK(again == js);  // measured first, then sent: must be the same both times
  std::string none;
  CHECK(dayFile(v, read, 1, d + 9 * 86400, d + 10 * 86400, false, to(none)) && none == "Nothing happened.\n");
  CHECK(!dayFile(v, read, 1, d, nextDay(d), true, [](const std::string&) { return false; }));
}

static const uint8_t KEY[16] = {'A', 'A', 'A', 'A', 'A', 'A', 'A', 'A', 'A', 'A', 'A', 'A', 'A', 'A', 'A', 'A'};
static std::string msg(uint16_t seq, bool test, uint16_t code, uint16_t zone, bool on, uint32_t t) {
  uint8_t pad[16];
  for (int i = 0; i < 16; i++) pad[i] = (uint8_t)(i * 7 + seq);
  DcEvent e;
  e.test = test;
  e.code = code;
  e.zone = zone;
  e.on = on;
  return dcMessage("1234", KEY, 16, seq, e, t, pad);
}
static void dcTests() {
  CHECK(dcCrc((const uint8_t*)"123456789", 9) == 0xBB3D);
  std::string m = msg(7, false, 130, 3, true, U);
  CHECK(m[0] == '\n' && m.back() == '\r' && m.find("\"*ADM-CID\"0007R0L0#1234[") == 9);
  CHECK(m.find("1130") == std::string::npos);  // nothing readable on the way
  uint8_t pad[16] = {};
  DcEvent e;
  e.code = 130;
  CHECK(dcMessage("12", KEY, 16, 1, e, U, pad).empty() && dcMessage("1234", KEY, 5, 1, e, U, pad).empty() && dcMessage("12G4", KEY, 16, 1, e, U, pad).empty());
  e.code = 13;
  CHECK(dcMessage("1234", KEY, 16, 1, e, U, pad).empty());
  CHECK(dcReply("", "1234", KEY, 16, 7) == DC_WAIT && dcReply("\n1234", "1234", KEY, 16, 7) == DC_WAIT);
  auto wrap = [](const std::string& b) {
    char h[12];
    snprintf(h, sizeof h, "\n%04X0%03X", dcCrc((const uint8_t*)b.data(), b.size()), (unsigned)b.size());
    return h + b + "\r";
  };
  CHECK(dcReply(wrap("\"ACK\"0007R0L0#1234[]"), "1234", KEY, 16, 7) == DC_WRONG);  // an answer in the clear proves nothing
  CHECK(dcReply(wrap("\"NAK\"0000R0L0A0[]_00:00:00,01-01-2026"), "1234", KEY, 16, 7) == DC_NAK);
  CHECK(dcReply(wrap("\"DUH\"0007R0L0#1234[]"), "1234", KEY, 16, 7) == DC_REFUSED);
  CHECK(dcReply("\n00000000\"*ACK\"0007\r", "1234", KEY, 16, 7) == DC_WRONG);
  CHECK(dcNext(9999) == 1 && dcNext(1) == 2);
}

int main(int argc, char** argv) {
  setenv("TZ", "AEST-10AEDT,M10.1.0,M4.1.0/3", 1);
  tzset();
  if (argc > 2 && !strcmp(argv[1], "dc09")) {  // for server/tests: <now>
    uint32_t t = strtoul(argv[2], nullptr, 10);
    std::string s = msg(1, false, 130, 3, true, t) + msg(2, false, 130, 3, false, t) + msg(3, true, 0, 0, true, t);
    fwrite(s.data(), 1, s.size(), stdout);
    return 0;
  }
  if (argc > 2 && !strcmp(argv[1], "reply")) {  // an answer from a receiver, as hex: what do we make of it?
    std::string h = argv[2], s;
    for (size_t i = 0; i + 1 < h.size(); i += 2) s += (char)strtoul(h.substr(i, 2).c_str(), nullptr, 16);
    printf("%d\n", dcReply(s, "1234", KEY, 16, (uint16_t)atoi(argv[3])));
    return 0;
  }
  capTests();
  dayTests();
  dcTests();
  if (!fails) printf("sending tests passed\n");
  return fails ? 1 : 0;
}
