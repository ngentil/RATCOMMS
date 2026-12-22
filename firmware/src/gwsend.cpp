#include "gwsend.h"

#include <time.h>

namespace ratcomms {

uint32_t SendCap::wait(uint32_t utc, uint32_t nowMs) {
  uint32_t w = 0;
  auto more = [&](uint32_t s) { if (s > w) w = s; };
  if (holdFor_) {
    uint32_t gone = (nowMs - holdMs_) / 1000;
    if (gone < holdFor_) more(holdFor_ - gone);
    else holdFor_ = 0;
  }
  if (taken_) {  // this power-up's own clock can't be put forward or back
    uint32_t gone = (nowMs - takenMs_) / 1000;
    if (gone < GAP_S) more(GAP_S - gone);
  } else if (last_ || !utc) {
    if (utc && utc >= last_) {
      if (utc - last_ < GAP_S) more(GAP_S - (utc - last_));
    } else if (nowMs / 1000 < GAP_S) {  // no time yet, or a last send in the future: count from power-up
      more(GAP_S - nowMs / 1000);
    }
  }
  return w;
}
bool SendCap::take(uint32_t utc, uint32_t nowMs) {
  if (wait(utc, nowMs)) return false;
  taken_ = true;
  takenMs_ = nowMs;
  last_ = utc ? utc : last_ ? last_ : 1;
  return true;
}
void SendCap::hold(uint32_t s, uint32_t nowMs) {
  holdMs_ = nowMs;
  holdFor_ = s > 86400 ? 86400 : s;
}

uint32_t dayStart(uint32_t utc) {
  time_t t = utc;
  struct tm l;
  localtime_r(&t, &l);
  l.tm_hour = l.tm_min = l.tm_sec = 0;
  l.tm_isdst = -1;
  return (uint32_t)mktime(&l);
}
uint32_t nextDay(uint32_t d) { return dayStart(d + 26 * 3600 + 1800) ; }
bool dailyDue(uint32_t utc, uint32_t last) {
  if (!utc) return false;
  time_t t = utc;
  struct tm l;
  localtime_r(&t, &l);
  l.tm_hour = DAILY_HOUR;
  l.tm_min = l.tm_sec = 0;
  l.tm_isdst = -1;
  uint32_t at = (uint32_t)mktime(&l);
  if (at > utc) at = dayStart(dayStart(utc) - 7200) + DAILY_HOUR * 3600;  // yesterday's
  return last < at;
}
std::string dayOf(uint32_t utc) { return utc ? SiteView::isoTime(utc).substr(0, 10) : ""; }
std::string slug(const std::string& s) {
  std::string o;
  for (unsigned char c : s) {
    if (c >= 'A' && c <= 'Z') c += 32;
    if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) o += (char)c;
    else if (!o.empty() && o.back() != '-') o += '-';
    if (o.size() >= 40) break;
  }
  while (!o.empty() && o.back() == '-') o.pop_back();
  return o.empty() ? "site" : o;
}
bool repoOk(const std::string& in, std::string& repo) {
  std::string s = in;
  auto cut = [&](const char* p) { std::string x = p; if (s.compare(0, x.size(), x) == 0) s = s.substr(x.size()); };
  while (!s.empty() && s[0] == ' ') s.erase(0, 1);
  while (!s.empty() && (s.back() == ' ' || s.back() == '/')) s.pop_back();
  cut("https://");
  cut("http://");
  cut("www.");
  cut("github.com/");
  cut("git@github.com:");
  if (s.size() > 4 && s.compare(s.size() - 4, 4, ".git") == 0) s.resize(s.size() - 4);
  size_t a = s.find('/');
  if (a == std::string::npos || a == 0) return false;
  size_t b = s.find('/', a + 1);
  if (b != std::string::npos) s.resize(b);  // a link to a file or page inside it
  if (s.size() <= a + 1 || s.size() > 140) return false;
  std::string name = s.substr(a + 1);
  if (name == "." || name == "..") return false;
  for (char c : s)
    if (!isalnum((unsigned char)c) && c != '-' && c != '_' && c != '.' && c != '/') return false;
  for (size_t i = 0; i < a; i++)
    if (!isalnum((unsigned char)s[i]) && s[i] != '-') return false;  // an owner's name has no dots, so "evil.com/x" isn't one
  repo = s;
  return true;
}

bool dayFile(const SiteView& v, const std::function<int(uint32_t, Rec*, int)>& read, uint32_t n, uint32_t from, uint32_t to, bool json, const Emit& out) {
  Rec r[16];
  bool any = false;
  for (;;) {
    int k = read(n, r, 16);
    if (!k) break;
    std::string o;
    bool over = false;
    for (int i = 0; i < k && !over; i++) {
      if (r[i].t && r[i].t >= to) over = true;
      if (over || r[i].t < from) continue;  // records from before the clock was set have no day: the server and the downloads have them
      if (json) {
        o += (any ? ",\n" : "[\n") + v.recJson(r[i]);
      } else {
        if (r[i].kind == REC_HEALTH || r[i].kind == REC_VALUE) continue;
        o += SiteView::isoTime(r[i].t).substr(11, 5) + " " + v.recText(r[i]) + "\n";
      }
      any = true;
    }
    if (!o.empty() && !out(o)) return false;
    if (over) break;
    n = r[k - 1].n + 1;
  }
  if (json) return out(any ? "\n]\n" : "[]\n");
  return any || out("Nothing happened.\n");
}

}  // namespace ratcomms
