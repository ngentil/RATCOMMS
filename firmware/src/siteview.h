// What a gateway (RatGW, 0.43.0) knows about its site, and how it says it. Everything the gateway hears goes in here; out
// come the log's records (SiteLog), and the same facts as JSON, CSV or plain words. One record, one translator per format,
// so a new format is an addition. Nothing here can carry a key, a PIN or a switch sequence: they never reach it.
// Board ids stay on the gateway: outside it a board is its name and its number in the site's list.
// Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>
#include <string>
#include <vector>
#include "sitelog.h"

namespace ratcomms {

constexpr int SITE_FORMAT = 1;  // the version in every JSON and CSV line

struct SiteReading {
  uint8_t ch = 0;
  std::string name, unit;
};
// A board as the app named it.
struct SiteBoard {
  uint32_t node = 0;
  std::string name;
  std::string in[16], out[16];
  uint16_t alarmIn = 0, alarmOut = 0;  // these are alarms: saved and sent at once, and shown first
  std::vector<SiteReading> readings;
  uint32_t via = 0;                    // the TX that reports it, 0 = a TX this gateway hears itself
};
struct SiteNames {
  std::string site;
  std::string tz = "UTC0";  // POSIX, from the phone: "AEST-10AEDT,M10.1.0,M4.1.0/3"
  std::vector<SiteBoard> boards;
  int find(uint32_t node) const;
};

// One board in a TX's report to its gateway (MSG_SITE).
struct SiteEntry {
  uint32_t node = 0, uptime = 0;
  uint8_t flags = 0;  // SE_*
  uint8_t start = 0;
  uint16_t inputs = 0, outputs = 0, heapKb = 0;
  int8_t temp = 0;
};
constexpr uint8_t SE_HEARD = 1, SE_OUTPUTS = 2, SE_HEALTH = 4, SE_BEAT = 8;  // heard now; outputs known; temp and memory known; has checked in
constexpr size_t SITE_ENTRY = 17;
constexpr int SITE_PER_FRAME = 8;
void siteEntryPut(const SiteEntry& e, uint8_t out[SITE_ENTRY]);
void siteEntryGet(const uint8_t in[SITE_ENTRY], SiteEntry& e);

class SiteView {
 public:
  static constexpr int MAX = 64;
  static constexpr uint32_t GONE_MS = 20000;       // a TX that misses its check-ins this long
  static constexpr uint32_t HEALTH_MS = 3600000;
  struct Live {
    uint32_t node = 0, via = 0;
    bool ever = false, up = false, outKnown = false, health = false, inKnown = false;
    uint16_t inputs = 0, outputs = 0, heapKb = 0;
    int8_t temp = 0;
    uint32_t uptime = 0, heardAt = 0, lostAt = 0, healthAt = 0;
    std::vector<std::pair<uint8_t, int32_t>> vals;
  };

  void begin(SiteLog* log) { log_ = log; }
  void setNames(const SiteNames& n) { names_ = n; }
  std::vector<std::string> who;   // who has asked for outputs, by number in REC_CONTROL (0 = the first)
  void control(uint32_t node, uint8_t ch, bool on, uint8_t res, uint8_t whoNo, uint32_t now, uint32_t utc) { rec(REC_CONTROL, node, ch, on, res | (int32_t)whoNo << 8, now, utc, true); }
  const SiteNames& names() const { return names_; }

  // From a TX's own check-in or press. start and uptime: 0 when it didn't say.
  void beat(uint32_t node, uint16_t inputs, uint32_t uptime, uint8_t start, uint32_t now, uint32_t utc);
  void input(uint32_t node, uint8_t ch, bool on, uint16_t inputs, uint32_t now, uint32_t utc);
  void outputs(uint32_t node, uint16_t outs, uint32_t now, uint32_t utc);
  void health(uint32_t node, int temp, uint16_t heapKb, uint32_t now, uint32_t utc);
  // From a TX about a board that only talks to it.
  void report(uint32_t via, const SiteEntry& e, uint32_t now, uint32_t utc);
  void value(uint32_t node, uint8_t ch, int32_t hundredths, uint32_t now);
  void left(uint32_t node);
  void net(bool up, uint32_t now, uint32_t utc);
  void started(uint8_t why, uint32_t now, uint32_t utc);
  void poll(uint32_t now, uint32_t utc);

  int count() const { return (int)b_.size(); }
  const Live& at(int i) const { return b_[i]; }
  const Live* get(uint32_t node) const;
  // Goes up with every change worth telling at once (not with "still here").
  uint32_t changes() const { return changes_; }
  // Boards that should be there and aren't, and alarms that are on now.
  int missing() const;
  int alarmsOn() const;

  // One line for the top of a page: "All good", or what's wrong and what to do.
  std::string headline() const;
  std::string statusJson(uint32_t now, uint32_t utc) const;  // everything as it is now
  std::string boardsHtml(uint32_t now) const;

  std::string recJson(const Rec& r) const;
  std::string recCsv(const Rec& r) const;
  std::string recText(const Rec& r) const;                   // "Open button on (Gate TX)"
  static const char* csvHead();
  // "2026-12-22T19:02:11+11:00" at the site (setenv TZ is done by whoever runs this), "" = the time wasn't known
  static std::string isoTime(uint32_t utc);
  std::string boardName(uint32_t node) const;                // "Board 3" when it has no name
  int boardNo(uint32_t node) const;                          // 1 and up, 0 = this gateway itself or not known
  std::string inName(uint32_t node, uint8_t ch) const;
  std::string outName(uint32_t node, uint8_t ch) const;

 private:
  Live* live(uint32_t node);
  void rec(uint8_t kind, uint32_t node, uint8_t ch, uint8_t val, int32_t a, uint32_t now, uint32_t utc, bool soon);
  void masks(Live& b, uint16_t inputs, uint32_t now, uint32_t utc);
  void seen(Live& b, uint32_t now, uint32_t utc);
  void lost(Live& b, uint32_t now, uint32_t utc);
  std::vector<std::string> faults(uint32_t now) const;
  SiteLog* log_ = nullptr;
  SiteNames names_;
  std::vector<Live> b_;
  uint32_t changes_ = 0;
  bool netUp_ = false, netSaid_ = false;
};

// What came of asking for an output (item 57). Here because the log says it too.
enum CtlRes : uint8_t {   // written in the log with who asked: don't renumber
  CR_DONE = 0, CR_OFF_TX = 1, CR_GONE = 2, CR_CANT = 3, CR_STOPPED = 4, CR_BUSY = 5, CR_PULSE = 6,   // 0-6: as the boards say (CTL_* in packet.h)
  CR_OFF = 10, CR_UNSIGNED = 11, CR_REPEATED = 12, CR_EXPIRED = 13, CR_NOT_LISTED = 14, CR_NO_OWNER = 15, CR_SAID_NO = 16, CR_NO_ANSWER = 17, CR_FAKE_YES = 18,
  CR_NO_TIME = 19, CR_DROPPED = 20, CR_TX_SILENT = 21, CR_ASKED = 30, CR_GO = 31,
};
std::string ctlWords(uint8_t res);           // "refused: it isn't on the site's list"

std::string jsonText(const std::string& s);  // with the quotes
std::string htmlText(const std::string& s);
std::string csvText(const std::string& s);   // quoted when needed, and never a formula in a spreadsheet
std::string agoText(uint32_t secs);          // "3 seconds ago", "2 hours ago"
const char* recKind(uint8_t kind);

}  // namespace ratcomms
