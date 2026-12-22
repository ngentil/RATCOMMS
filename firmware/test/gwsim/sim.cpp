// The gateway's real log and sending code, running on a PC: server/tests drives it against the real server and a pretend GitHub.
// One line in, one line out (JSON). sim <flash folder>
//   {"cmd":"gw_dest",...} or {"cmd":"gw_control",...} as the app sends it   tx <CTL_* or -1>   status   press <ch> <0|1>   alarm <0|1>   skip <seconds>   cable <0|1>
#include <signal.h>
#include <stdio.h>
#include <sys/random.h>
#include <sys/stat.h>
#include <time.h>
#include <atomic>
#include <chrono>
#include <fstream>
#include <iostream>
#include <thread>
#include "esp_random.h"
#include "gwcore.h"
#include "packet.h"
using namespace ratcomms;
static std::string dir;
static std::atomic<uint32_t> skipped{0};
static std::atomic<bool> cable{true};
static std::atomic<int> tx{0}, asked{0};  // how the TX answers (CTL_*, -1 = silent), and how often it was asked
static uint16_t outs = 0;
static auto t0 = std::chrono::steady_clock::now();
uint32_t millis() { return (uint32_t)std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count() + skipped * 1000; }
void vTaskDelay(uint32_t ms) { std::this_thread::sleep_for(std::chrono::milliseconds(ms > 50 ? 50 : ms)); }
int xTaskCreatePinnedToCore(void (*f)(void*), const char*, int, void* p, int, void*, int) {
  std::thread(f, p).detach();
  return pdPASS;
}
uint32_t esp_random() { uint32_t v; esp_fill_random(&v, 4); return v; }
void esp_fill_random(void* d, size_t n) { if (getrandom(d, n, 0) < 0) abort(); }
void Preferences::save() {
  std::ofstream f(dir + "/prefs");
  for (auto& x : m) f << x.first << '\t' << x.second << '\n';
}
namespace gw {
SemaphoreHandle_t lock_ = new std::recursive_mutex();
SiteLog siteLog;
SiteView view;
Preferences gp;
uint32_t utcNow() { return (uint32_t)time(nullptr) + skipped; }
bool clockFromNet() { return true; }
bool online() { return cable; }
bool unhexN(const char* h, uint8_t* out, size_t n) {
  if (!h || strlen(h) != n * 2) return false;
  for (size_t i = 0; i < n; i++) {
    unsigned v;
    if (sscanf(h + 2 * i, "%2x", &v) != 1) return false;
    out[i] = (uint8_t)v;
  }
  return true;
}
String hexN(const uint8_t* d, size_t n) {
  String s;
  char b[3];
  for (size_t i = 0; i < n; i++) {
    snprintf(b, 3, "%02x", d[i]);
    s += b;
  }
  return s;
}
}  // namespace gw
struct Files : LogFs {
  std::string p(uint32_t id) { return dir + "/log" + std::to_string(id); }
  int list(uint32_t* ids, int cap) override {
    std::ifstream f(dir + "/logs");
    int n = 0;
    uint32_t v;
    while (n < cap && f >> v)
      if (size(v)) ids[n++] = v;
    return n;
  }
  uint32_t size(uint32_t id) override { struct stat s; return stat(p(id).c_str(), &s) ? 0 : (uint32_t)s.st_size; }
  bool append(uint32_t id, const void* d, size_t n) override {
    if (!size(id)) std::ofstream(dir + "/logs", std::ios::app) << id << '\n';
    std::ofstream f(p(id), std::ios::app | std::ios::binary);
    return (bool)f.write((const char*)d, n);
  }
  size_t read(uint32_t id, uint32_t off, void* d, size_t n) override {
    std::ifstream f(p(id), std::ios::binary);
    f.seekg(off);
    f.read((char*)d, n);
    return f.gcount();
  }
  void remove(uint32_t id) override { ::remove(p(id).c_str()); }
};
int main(int, char** a) {
  signal(SIGPIPE, SIG_IGN);
  dir = a[1];
  setenv("TZ", "AEST-10AEDT,M10.1.0,M4.1.0/3", 1);
  tzset();
  std::string l;
  {
    std::ifstream f(dir + "/prefs");
    while (getline(f, l)) gw::gp.m[l.substr(0, l.find('\t'))] = l.substr(l.find('\t') + 1);
  }
  static Files files;
  gw::siteLog.begin(&files);
  SiteNames n;
  n.site = "Test \"site\"";
  SiteBoard b;
  b.node = 0xA1;
  b.name = "Office TX";
  b.in[0] = "Door";
  b.in[1] = "Panic";
  b.alarmIn = 2;
  n.boards.push_back(b);
  SiteBoard x;
  x.node = 0xB2;
  x.name = "Front RX";
  x.via = 0xA1;
  x.out[0] = "Gate motor";
  x.out[1] = "Lights";
  n.boards.push_back(x);
  gw::view.setNames(n);
  gw::view.begin(&gw::siteLog);
  gw::view.started(START_POWER, millis(), gw::utcNow());
  gw::view.beat(0xA1, 0, 10, START_POWER, millis(), gw::utcNow());
  gw::askBegin(0xC001);
  gw::linkBegin();
  std::thread([] {
    for (uint32_t up = 10;; up++) {
      {
        gw::Lock k;
        uint32_t now = millis(), utc = gw::utcNow();
        const SiteView::Live* v = gw::view.get(0xA1);
        gw::view.beat(0xA1, v->inputs, up, START_POWER, now, utc);
        // The TX and its RX: they do as they're asked, or whatever "tx" says.
        SiteEntry e;
        e.node = 0xB2;
        e.uptime = up;
        e.flags = SE_HEARD | SE_BEAT | SE_OUTPUTS;
        e.outputs = outs;
        gw::view.report(0xA1, e, now, utc);
        Message m;
        if (gw::askOut(m, now)) {
          asked++;
          if (tx >= 0) {
            Message a;
            a.type = MSG_CTL;
            a.flags = CTL_ANSWER;
            a.eventSeq = m.eventSeq;
            a.node = m.node;
            a.value = (uint8_t)tx;
            if (tx == CTL_DONE) outs = m.value ? outs | 1 << (m.channel - 1) : outs & ~(1 << (m.channel - 1));
            gw::askOn(m.to, a, now);
          }
        }
        gw::siteLog.poll(now, utc);
        gw::linkPoll(now);
      }
      vTaskDelay(50);
    }
  }).detach();
  uint16_t mask = 0;
  while (getline(std::cin, l)) {
    JsonDocument r;
    int ch = 0, on = 0;
    unsigned s;
    if (l[0] == '{') {
      JsonDocument q;
      deserializeJson(q, l);
      const char* e = strcmp(q["cmd"] | "", "gw_control") ? gw::linkCmd(q, r) : gw::askCmd(q, r);
      if (e) r["error"] = e;
    } else if (sscanf(l.c_str(), "press %d %d", &ch, &on) == 2) {
      mask = on ? mask | 1 << (ch - 1) : mask & ~(1 << (ch - 1));
      gw::Lock k;
      gw::view.input(0xA1, (uint8_t)ch, on, mask, millis(), gw::utcNow());
    } else if (sscanf(l.c_str(), "skip %u", &s) == 1) {
      skipped += s;
    } else if (sscanf(l.c_str(), "tx %d", &on) == 1) {
      tx = on;
    } else if (sscanf(l.c_str(), "cable %d", &on) == 1) {
      cable = on;
    }
    gw::Lock k;
    gw::linkJson(r.as<JsonObject>().isNull() ? r.to<JsonObject>() : r.as<JsonObject>());
    r["last"] = gw::siteLog.last();
    r["outs"] = outs;
    r["asked"] = (int)asked;
    std::string o;
    serializeJson(r, o);
    std::cout << o << std::endl;
  }
  _exit(0);
}
