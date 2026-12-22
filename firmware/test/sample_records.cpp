// Writes every kind of record the gateway makes, as JSON, CSV and a status, for server/tests to check it takes them. sample_records <now>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
#include "../src/packet.h"
#include "../src/siteview.h"
using namespace ratcomms;
struct NoFs : LogFs {
  int list(uint32_t*, int) override { return 0; }
  uint32_t size(uint32_t) override { return 0; }
  bool append(uint32_t, const void*, size_t) override { return false; }
  size_t read(uint32_t, uint32_t, void*, size_t) override { return 0; }
  void remove(uint32_t) override {}
};
int main(int argc, char** argv) {
  uint32_t t = argc > 1 ? strtoul(argv[1], nullptr, 10) : 1766390531;
  setenv("TZ", "AEST-10AEDT,M10.1.0,M4.1.0/3", 1);
  tzset();
  NoFs fs;
  SiteLog log;
  log.begin(&fs);
  SiteView v;
  SiteNames n;
  n.site = "=Site, \"one\" \u00e9";
  SiteBoard a, b;
  a.node = 1;
  a.name = "Office, TX";
  a.in[0] = "Door \"front\"";
  a.in[1] = "Panic";
  a.alarmIn = 2;
  b.node = 2;
  b.name = "Gate";
  b.out[0] = "Motor";
  b.readings.push_back({17, "Battery", "V"});
  n.boards = {a, b};
  v.setNames(n);
  v.begin(&log);
  v.started(START_POWER, 0, t);
  v.net(true, 100, t);
  v.beat(1, 0, 10, START_POWER, 200, t);
  v.input(1, 1, true, 1, 300, t);
  v.input(1, 2, true, 3, 400, t);
  v.input(1, 2, false, 1, 500, t);
  SiteEntry e;
  e.node = 2;
  e.uptime = 50;
  e.flags = SE_HEARD | SE_BEAT | SE_OUTPUTS;
  e.outputs = 1;
  v.report(1, e, 600, t);
  v.value(2, 17, 1262, 700);
  e.flags |= SE_HEALTH;
  e.temp = -4;
  e.heapKb = 150;
  v.report(1, e, 800, t);
  e.flags &= ~SE_HEARD;
  v.report(1, e, 900, t);
  e.flags |= SE_HEARD;
  e.uptime = 1;
  e.start = START_CRASH;
  v.report(1, e, 9000, t);
  v.net(false, 9100, t);
  Rec s;
  s.kind = REC_SETUP;
  s.t = t;
  log.add(s, 9200, false);
  Rec r[64];
  int k = log.read(1, r, 64);
  printf("{\"recs\":[");
  for (int i = 0; i < k; i++) printf("%s%s", i ? "," : "", v.recJson(r[i]).c_str());
  printf("],\"csv\":[");
  for (int i = 0; i < k; i++) printf("%s%s", i ? "," : "", jsonText(v.recCsv(r[i])).c_str());
  printf("],\"status\":%s}\n", v.statusJson(9300, t).c_str());
}
