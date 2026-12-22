// When a gateway may send, and what goes in each daily file (item 53 round B, 0.44.0). Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>
#include <functional>
#include <string>
#include "sitelog.h"
#include "siteview.h"

namespace ratcomms {

// GitHub: at most one send every 15 minutes, whatever happens. Not a setting. The time is written down before a send starts, so a
// failed one, a retry, "Send now", an alarm or a restart never gets another in early.
class SendCap {
 public:
  static constexpr uint32_t GAP_S = 15 * 60;
  void load(uint32_t lastUtc) { last_ = lastUtc; }          // at power-up, from flash
  // Seconds until a send is allowed, 0 = now. utc 0 = the time isn't known: then it waits 15 minutes from power-up, since nobody
  // can tell when the last one was.
  uint32_t wait(uint32_t utc, uint32_t nowMs);
  // A send starts. False: too early, don't. True: save last() to flash first, then send.
  bool take(uint32_t utc, uint32_t nowMs);
  // GitHub said to slow down: not before this.
  void hold(uint32_t seconds, uint32_t nowMs);
  uint32_t last() const { return last_; }

 private:
  uint32_t last_ = 0, takenMs_ = 0, holdMs_ = 0, holdFor_ = 0;
  bool taken_ = false;
};

// Daily: once a day at 3 am at the site. lastDone: when the last one finished (UTC, 0 = never).
bool dailyDue(uint32_t utc, uint32_t lastDone);
constexpr int DAILY_HOUR = 3;

// Waits between tries when a server doesn't answer: 1, 2, 4 ... 60 s.
inline uint32_t retryMs(uint32_t fails) { return fails == 0 ? 0 : fails > 6 ? 60000 : 1000u << (fails - 1); }

// ---------- GitHub's daily files ----------
std::string slug(const std::string& site);                  // "12 High St" -> "12-high-st"
std::string dayOf(uint32_t utc);                            // "2026-12-22" at the site, "" = not known
uint32_t dayStart(uint32_t utc);                            // UTC of that day's midnight at the site
uint32_t nextDay(uint32_t dayStartUtc);                     // the next midnight there (23 to 25 hours on)
bool repoOk(const std::string& in, std::string& repo);      // "name/repo", or a pasted github.com link
// One day of the log, piece by piece: readable ("07:02 Open button on (Gate TX)") or one JSON record a line.
typedef std::function<bool(const std::string&)> Emit;
bool dayFile(const SiteView& v, const std::function<int(uint32_t, Rec*, int)>& read, uint32_t firstN, uint32_t from, uint32_t to, bool json, const Emit& out);

}  // namespace ratcomms
