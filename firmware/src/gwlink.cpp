// Where a gateway's log goes (item 53 round B, 0.44.0): my own server (live), a private GitHub repository (at most one send every 15 minutes,
// see SendCap), and SIA DC-09 alarm messages. Each destination has its own task, so a slow one never holds up another or the boards.
// Everything here connects outwards. Built, not tested on the real board yet.
#include "gwcore.h"

#ifdef RC_ETH_CS
#include <esp_random.h>
#include <memory>
#include <vector>
#include "dc09.h"
#include "gwnet.h"
#include "gwsend.h"
#include "mbedtls/base64.h"

using namespace ratcomms;
namespace gw {

enum Kind : uint8_t { SERVER = 1, GITHUB = 2, ALARM = 3 };
struct Code {
  uint32_t node;
  uint8_t out, ch;
  uint16_t code, zone;
};
struct Dest {
  uint8_t kind = 0;  // 0 = this slot is free
  String to, secret, acct;
  uint8_t pin[32] = {};
  bool hasPin = false, daily = false, csv = false;
  std::vector<Code> codes;
  uint32_t cursor = 0, lastOk = 0;  // the newest record it has, and when it last took something
  uint32_t gen = 0;                 // goes up with each change, so its task starts again
  bool task = false, now = false;
  // how it's going
  const char* state = "trying";     // ok | trying | confirm | fault | waiting
  String msg;
  uint8_t seen[32] = {};            // the fingerprint to confirm
};
static const int MAX = 4;
static Dest dest[MAX];
static SendCap cap;                  // one for the whole gateway, however many repositories
static String logId;

static String key(const char* k, int i) { return String(k) + i; }
static const char* kindName(uint8_t k) { return k == SERVER ? "server" : k == GITHUB ? "github" : "alarm"; }

static void saveDest(int i) {
  Dest& d = dest[i];
  if (!d.kind) {
    for (const char* k : {"d", "c", "o"}) gp.remove(key(k, i).c_str());
    return;
  }
  JsonDocument j;
  j["kind"] = d.kind;
  j["to"] = d.to;
  j["secret"] = d.secret;
  if (d.acct.length()) j["acct"] = d.acct;
  if (d.hasPin) j["pin"] = hexN(d.pin, 32);
  j["daily"] = d.daily;
  j["csv"] = d.csv;
  JsonArray a = j["codes"].to<JsonArray>();
  for (const Code& c : d.codes) {
    JsonArray x = a.add<JsonArray>();
    x.add(c.node);
    x.add(c.out);
    x.add(c.ch);
    x.add(c.code);
    x.add(c.zone);
  }
  String s;
  serializeJson(j, s);
  gp.putString(key("d", i).c_str(), s);
}
static void loadDest(int i) {
  String s = gp.getString(key("d", i).c_str(), "");
  JsonDocument j;
  if (!s.length() || deserializeJson(j, s)) return;
  Dest& d = dest[i];
  d.kind = j["kind"] | 0;
  d.to = j["to"] | "";
  d.secret = j["secret"] | "";
  d.acct = j["acct"] | "";
  d.hasPin = unhexN(j["pin"] | "", d.pin, 32);
  d.daily = j["daily"] | false;
  d.csv = j["csv"] | false;
  for (JsonArrayConst x : j["codes"].as<JsonArrayConst>()) d.codes.push_back({x[0] | 0u, x[1] | (uint8_t)0, x[2] | (uint8_t)0, x[3] | (uint16_t)0, x[4] | (uint16_t)0});
  d.cursor = gp.getUInt(key("c", i).c_str(), 0);
  d.lastOk = gp.getUInt(key("o", i).c_str(), 0);
}

// ---------- what a task sees ----------
struct Job {
  int i;
  uint32_t gen;
  Dest d;  // a copy, so nothing is locked while it's on the network
  bool on() const {
    Lock l;
    return dest[i].kind && dest[i].gen == gen;
  }
  void say(const char* st, const String& m = "") const {
    Lock l;
    if (dest[i].gen != gen) return;
    dest[i].state = st;
    dest[i].msg = m;
  }
  void took(uint32_t n) {  // it has everything up to n
    Lock l;
    if (dest[i].gen != gen) return;
    d.cursor = dest[i].cursor = n;
    d.lastOk = dest[i].lastOk = utcNow();
    static uint32_t saved[MAX] = {};
    if (d.kind != SERVER || !saved[i] || (int32_t)(millis() - saved[i]) > 60000) {  // a live server says itself what it has: no need to wear the flash
      saved[i] = millis() | 1;
      gp.putUInt(key("c", i).c_str(), n);
      gp.putUInt(key("o", i).c_str(), d.lastOk);
    }
  }
  bool asked() const {  // Send now
    Lock l;
    bool n = dest[i].now;
    dest[i].now = false;
    return n;
  }
  void nap(uint32_t ms) const {
    for (uint32_t t0 = millis(); millis() - t0 < ms && on();) vTaskDelay(pdMS_TO_TICKS(200));
  }
};
// Is there something worth sending by itself, not only "all is well"? A few records at a time, so the boards are never kept waiting, and
// nothing is read twice.
struct News {
  uint32_t from = 0, at = 0, gen = 0;
  bool any = false, alarm = false;
  void look(const Job& j) {
    if (from != j.d.cursor + 1 || gen != j.gen) {
      from = at = j.d.cursor + 1;
      gen = j.gen;
      any = alarm = false;
    }
    for (int lots = 0; lots < 40; lots++) {
      Rec r[24];
      int k;
      {
        Lock l;
        k = siteLog.read(at, r, 24);
      }
      if (!k) return;
      for (int i = 0; i < k; i++) {
        any |= r[i].kind != REC_HEALTH && r[i].kind != REC_VALUE;
        alarm |= r[i].kind == REC_ALARM;
      }
      at = r[k - 1].n + 1;
    }
  }
};
static News news[MAX];

// ---------- my own server ----------
static std::string hello() {
  Lock l;
  return "{\"t\":\"hello\",\"v\":1,\"log\":\"" + std::string(logId.c_str()) + "\",\"site\":" + jsonText(view.names().site) + "}";
}
// Sends what's new. Returns the last number sent, or `from` when there was nothing; 0 = the connection went.
static uint32_t sendRecs(Tls& t, const Job& j, uint32_t from) {
  std::vector<Rec> r(25);
  std::string s = j.d.csv ? "{\"t\":\"recs\",\"csv\":\"" : "{\"t\":\"recs\",\"recs\":[";
  int n;
  {
    Lock l;
    n = siteLog.read(from + 1, r.data(), 25);
    for (int i = 0; i < n; i++) {
      if (j.d.csv) {
        std::string x = jsonText(view.recCsv(r[i]));
        s += x.substr(1, x.size() - 2);
      } else {
        s += (i ? "," : "") + view.recJson(r[i]);
      }
    }
  }
  if (!n) return from;
  s += j.d.csv ? "\"}" : "]}";
  return wsSend(t, s) ? r[n - 1].n : 0;
}
static void runServer(Job& j) {
  static uint32_t failed[MAX] = {};
  uint32_t& fails = failed[j.i];
  if (j.d.daily) {
    News& w = news[j.i];
    w.look(j);
    if (!(w.any && (w.alarm || dailyDue(utcNow(), j.d.lastOk))) && !j.asked() && j.d.lastOk) {
      j.say("ok");
      return j.nap(3000);
    }
  }
  Address a;
  parseAddress(j.d.to, a);
  std::unique_ptr<Tls> t(new Tls());
  auto bad = [&](const char* why) {
    j.say(fails > 1 ? "fault" : "trying", why);
    j.nap(retryMs(++fails) + esp_random() % 1000);
  };
  if (!t->open(a, j.d.hasPin ? j.d.pin : nullptr)) {
    if (t->notTrusted() && !j.d.hasPin) {  // it made its own certificate: nothing has been sent, and nothing is until its fingerprint is confirmed in the app
      {
        Lock l;
        if (dest[j.i].gen == j.gen) memcpy(dest[j.i].seen, t->seenPin(), 32);
      }
      j.say("confirm", "Check the server's fingerprint");
      t.reset();
      while (j.on()) j.nap(5000);
      return;
    }
    return bad(t->why());
  }
  int code;
  if (!wsOpen(*t, a, "/gw/v1", j.d.secret.c_str(), code)) {
    if (code == 401) {
      j.say("fault", "The server refused the key. It may have been cancelled: make a new one there");
      t.reset();
      return j.nap(60000);
    }
    return bad(code ? "That address answers, but it isn't a RatGW server" : "The server stopped answering");
  }
  if (!wsSend(*t, hello())) return bad("The connection was lost");
  std::string m;
  bool ready = false;
  uint32_t sent = 0, have = 0, told = 0, toldAt = 0, ping = millis(), heard = millis(), waitGot = 0;
  bool toldOnce = false, waiting = false;
  struct Gone {  // however this connection ends, nothing asked over it is left to run later
    int i;
    ~Gone() { askDropped(i); }
  } gone{j.i};
  uint32_t owners = 0;
  while (j.on() && online()) {
    int r = wsRecv(*t, m, ready ? 100 : 1000);
    if (r < 0) return bad("The connection was lost");
    uint32_t now = millis();
    if (r > 0 || t->up()) {
      if (r > 0) heard = now;
    }
    if (r > 0) {
      JsonDocument o;
      if (deserializeJson(o, m)) return bad("The server said something this gateway doesn't understand");
      String k = o["t"] | "";
      if (k == "no") {
        j.say("fault", String((const char*)(o["why"] | "The server said no")).substring(0, 160));
        t.reset();
        return j.nap(60000);
      }
      if (k == "welcome") {
        uint32_t last;
        {
          Lock l;
          last = siteLog.top();
        }
        have = sent = o["have"] | 0u;
        if (have > last) return bad("The server has a different log for this gateway");
        ready = true;
        fails = 0;
        j.took(have);
        j.say("ok");
      } else if (k == "got") {
        have = o["n"] | 0u;
        waiting = false;
        j.took(have);
      }
      // The only other thing listened to is asking for an output (gwask.cpp), which is off until it's turned on at the site. Nothing the
      // server says can change a setting.
      else if (!j.d.daily) askMessage(j.i, j.d.secret, o);
    }
    if (!ready) {
      if (now - heard > 20000) return bad("The server stopped answering");
      continue;
    }
    if (!waiting) {  // one lot at a time: the next goes when this one has arrived
      uint32_t n = sendRecs(*t, j, sent);
      if (!n && sent) return bad("The connection was lost");
      if (n > sent) {
        sent = n;
        waitGot = now;
        waiting = true;
      }
    }
    if (waiting && now - waitGot > 20000) return bad("The server stopped answering");
    if (!j.d.daily) {
      std::string s;
      while (askOutbox(j.i, s, owners))
        if (!wsSend(*t, s)) return bad("The connection was lost");
    }
    uint32_t ch;
    {
      Lock l;
      ch = view.changes() + askGen();
    }
    if (!toldOnce || (ch != told && now - toldAt > 250) || now - toldAt > 120000) {
      std::string s;
      {
        Lock l;
        s = "{\"t\":\"status\",\"status\":" + view.statusJson(now, utcNow());
        s.pop_back();
        s += ",\"control\":" + (j.d.daily ? std::string("{\"on\":false,\"outputs\":[]}") : askStatus()) + "}}";
      }
      if (!wsSend(*t, s)) return bad("The connection was lost");
      told = ch;
      toldAt = now;
      toldOnce = true;
    }
    if (now - ping > 25000) {
      ping = now;
      if (!wsSend(*t, "", 9)) return bad("The connection was lost");
    }
    if (j.d.daily && sent == have) {
      uint32_t last;
      {
        Lock l;
        last = siteLog.last();
      }
      if (have >= last) return;  // done until tomorrow, or an alarm
    }
  }
}

// ---------- GitHub ----------
#ifndef RC_GITHUB_API  // only the PC tests change this
#define RC_GITHUB_API "https://api.github.com"
#endif
static const char* GH = RC_GITHUB_API;
struct GhErr {
  String why;
  bool ok() const { return !why.length(); }
};
static GhErr ghSay(const Reply& r, const char* doing) {
  if (r.code >= 200 && r.code < 300) return {};
  if (r.code == 401) return {"GitHub refused the key: it has expired, or was deleted"};
  if (r.retryAfter || r.code == 429) return {"GitHub asked this gateway to slow down"};
  if (r.code == 403) return {"That key can't write to this repo. It needs Contents: read and write"};
  if (r.code == 404) return {"That key can't see this repo, or the name is wrong"};
  return {String("GitHub had trouble (") + r.code + ") " + doing};
}
struct Gh {
  Tls t;
  Address a;
  std::string repo, heads;
  Reply r;
  Gh(const Dest& d) {
    parseAddress(GH, a);
    repo = "/repos/" + std::string(d.to.c_str());
    heads = "Authorization: Bearer " + std::string(d.secret.c_str()) + "\r\nAccept: application/vnd.github+json\r\nX-GitHub-Api-Version: 2022-11-28\r\nContent-Type: application/json\r\n";
  }
  bool go(const char* method, const std::string& path, const Body& b = nullptr, size_t len = 0) {
    if (!t.up() && !t.open(a, nullptr)) return false;
    return request(t, a, method, repo + path, heads, b, len, r, 48 * 1024);
  }
  bool post(const char* method, const std::string& path, const std::string& body) {
    return go(method, path, [&](const std::function<bool(const std::string&)>& w) { return w(body); }, body.size());
  }
  std::string str(const char* k, const char* k2 = nullptr) {  // one short text out of an answer
    JsonDocument f, o;
    if (k2) f[k][k2] = true;
    else f[k] = true;
    if (deserializeJson(o, r.body, DeserializationOption::Filter(f))) return "";
    return k2 ? (const char*)(o[k][k2] | "") : (const char*)(o[k] | "");
  }
  // The repository is there, private, and this key can see it. Asked before every send: a repository can be made public later.
  GhErr look(std::string& branch) {
    if (!go("GET", "")) return {String("Can't reach GitHub: ") + t.why()};
    GhErr e = ghSay(r, "finding the repo");
    if (!e.ok()) return e;
    JsonDocument f, o;
    f["private"] = f["default_branch"] = f["archived"] = true;
    if (deserializeJson(o, r.body, DeserializationOption::Filter(f)) || !o["private"].is<bool>()) return {"GitHub's answer didn't make sense"};
    if (!o["private"].as<bool>()) return {"This repo is public: make it private first"};
    if (o["archived"] | false) return {"This repo is archived, so nothing can be added to it"};
    branch = (const char*)(o["default_branch"] | "main");
    return {};
  }
};
static bool plain(const std::string& s) {  // a branch name or a commit's number, before it goes in an address
  for (char c : s)
    if (!isalnum((unsigned char)c) && !strchr("-_./", c)) return false;
  return !s.empty();
}
// Save's check: private, and the key can write. Makes an unattached scrap of data, never a commit, and doesn't use up a send.
static GhErr ghCheck(const Dest& d) {
  std::unique_ptr<Gh> g(new Gh(d));
  std::string b;
  GhErr e = g->look(b);
  if (!e.ok()) return e;
  if (!g->post("POST", "/git/blobs", "{\"content\":\"RatGW check\",\"encoding\":\"utf-8\"}")) return {String("Can't reach GitHub: ") + g->t.why()};
  if (g->r.code == 409) return {};  // a brand new, empty repository: the first send starts it off
  return ghSay(g->r, "checking the key");
}
static std::string inJson(const std::string& s) {
  std::string x = jsonText(s);
  return x.substr(1, x.size() - 2);
}
// One send = one commit: today's files (and any earlier day that isn't finished), readable and JSON, brought up to date.
static GhErr ghSend(Job& j, uint32_t& upTo, uint32_t& slow) {
  std::unique_ptr<Gh> g(new Gh(j.d));
  std::string branch, head, tree;
  slow = 0;
  auto done = [&](GhErr e) {
    slow = g->r.retryAfter;
    return e;
  };
  auto lost = [&] { return GhErr{String("Can't reach GitHub: ") + g->t.why()}; };
  GhErr e = g->look(branch);
  if (!e.ok()) return done(e);
  if (!plain(branch)) return {"The repo's main branch has a name this gateway can't use"};
  if (!g->go("GET", "/git/ref/heads/" + branch)) return lost();
  if (g->r.code == 409 || g->r.code == 404) {  // empty: its first file starts the branch
    static const char README[] = "This repository keeps a site's log, sent by its gateway (RatGW). Keep it private.\n";
    unsigned char b[200];
    size_t n = 0;
    mbedtls_base64_encode(b, sizeof b, &n, (const unsigned char*)README, sizeof README - 1);
    if (!g->post("PUT", "/contents/README.md", "{\"message\":\"First log\",\"content\":\"" + std::string((char*)b, n) + "\"}")) return lost();
    if (!(e = ghSay(g->r, "starting the repo")).ok()) return done(e);
    if (!g->go("GET", "/git/ref/heads/" + branch)) return lost();
  }
  if (!(e = ghSay(g->r, "finding the branch")).ok()) return done(e);
  head = g->str("object", "sha");
  if (!plain(head) || !g->go("GET", "/git/commits/" + head)) return lost();
  if (!(e = ghSay(g->r, "reading the branch")).ok()) return done(e);
  tree = g->str("tree", "sha");

  // Which days. Four at most in one send; the rest go with the next.
  struct Day { uint32_t from, to, n; };
  std::vector<Day> days;
  std::string base;
  uint32_t last;
  {
    Lock l;
    last = upTo = siteLog.last();
    base = "logs/" + slug(view.names().site) + "/";
    Rec r[24];
    uint32_t first = 0;
    for (uint32_t n = j.d.cursor + 1; !first;) {
      int k = siteLog.read(n, r, 24);
      if (!k) break;
      for (int i = 0; i < k && !first; i++) first = r[i].t;
      n = r[k - 1].n + 1;
    }
    if (!first) return {};  // nothing with a time yet
    for (uint32_t d = dayStart(first); d <= utcNow(); d = nextDay(d)) {
      if (days.size() == 4) {
        upTo = siteLog.since(d) - 1;
        break;
      }
      uint32_t n = siteLog.since(d), end = siteLog.since(nextDay(d));
      if (end > n) days.push_back({d, nextDay(d), n});
    }
  }
  if (days.empty()) return {};
  auto read = [last](uint32_t n, Rec* r, int cap) {  // only what was there when this started, so both passes agree
    Lock l;
    int k = siteLog.read(n, r, cap);
    while (k && r[k - 1].n > last) k--;
    return k;
  };
  auto body = [&](const std::function<bool(const std::string&)>& w) {
    if (!w("{\"base_tree\":\"" + tree + "\",\"tree\":[")) return false;
    bool first = true;
    for (const Day& d : days)
      for (int json = 0; json < 2; json++) {
        if (!w(std::string(first ? "" : ",") + "{\"path\":\"" + base + dayOf(d.from) + (json ? ".json" : ".txt") + "\",\"mode\":\"100644\",\"type\":\"blob\",\"content\":\"")) return false;
        first = false;
        if (!dayFile(view, read, d.n, d.from, d.to, json, [&](const std::string& s) { return w(inJson(s)); }) || !w("\"}")) return false;
      }
    return w("]}");
  };
  size_t len = 0;
  body([&](const std::string& s) { len += s.size(); return true; });
  if (!g->go("POST", "/git/trees", body, len)) return lost();
  if (!(e = ghSay(g->r, "adding the files")).ok()) return done(e);
  std::string nt = g->str("sha");
  if (!plain(nt)) return {"GitHub's answer didn't make sense"};
  if (nt == tree) return {};  // nothing new in it
  if (!g->post("POST", "/git/commits", "{\"message\":\"Log to " + dayOf(utcNow()) + " " + SiteView::isoTime(utcNow()).substr(11, 5) + "\",\"tree\":\"" + nt + "\",\"parents\":[\"" + head + "\"]}")) return lost();
  if (!(e = ghSay(g->r, "saving the change")).ok()) return done(e);
  std::string c = g->str("sha");
  if (!plain(c) || !g->post("PATCH", "/git/refs/heads/" + branch, "{\"sha\":\"" + c + "\"}")) return lost();
  return done(ghSay(g->r, "saving the change"));
}
static void runGithub(Job& j) {
  static uint32_t checked[MAX] = {};
  if (checked[j.i] != j.gen + 1) {  // Save, or a restart: is it all right? Uses no send
    j.say("trying", "Checking");
    GhErr e = ghCheck(j.d);
    if (!e.ok()) {
      j.say("fault", e.why);
      return j.nap(60000);
    }
    checked[j.i] = j.gen + 1;
    j.say("ok", "Connected");
  }
  News& w = news[j.i];
  w.look(j);
  uint32_t utc = utcNow();
  bool asked = j.asked();
  if ((!asked && !(w.any && (!j.d.daily || w.alarm || dailyDue(utc, j.d.lastOk)))) || !clockFromNet()) {
    if (asked) {  // Send now, before the time is known: it goes when it is
      Lock l;
      if (dest[j.i].gen == j.gen) dest[j.i].now = true;
    }
    return j.nap(1000);
  }
  bool go;
  {
    Lock l;
    go = cap.take(utc, millis());
    if (go) gp.putUInt("ghcap", cap.last());  // before it starts, so a power cut can't buy another
    else if (asked && dest[j.i].gen == j.gen) dest[j.i].now = true;  // Send now, asked too early: it goes when the time comes
  }
  if (!go) return j.nap(1000);
  uint32_t upTo = 0, slow = 0;
  GhErr e = ghSend(j, upTo, slow);
  if (slow) {
    Lock l;
    cap.hold(slow, millis());
  }
  if (e.ok()) {
    if (upTo) j.took(upTo);
    j.say("ok");
  } else {
    j.say("fault", e.why);
  }
}

// ---------- alarm messages (SIA DC-09) ----------
static void runAlarm(Job& j) {
  static uint16_t seq[MAX] = {};
  static uint32_t failed[MAX] = {}, testAt[MAX] = {}, tested[MAX] = {};
  uint32_t now = utcNow();
  if (tested[j.i] != j.gen + 1) {  // set up or changed: a test message goes first
    tested[j.i] = j.gen + 1;
    testAt[j.i] = failed[j.i] = 0;
  }
  if (!now) {
    j.say("waiting", "Waiting for the time");
    return j.nap(3000);
  }
  if (!seq[j.i]) seq[j.i] = gp.getUShort(key("s", j.i).c_str(), 0);
  DcEvent e;
  uint32_t n = 0;
  {
    Rec r[24];
    for (uint32_t at = j.d.cursor + 1; !n;) {
      Lock l;  // let go between lots
      int k = siteLog.read(at, r, 24);
      if (!k) break;
      for (int i = 0; i < k && !n; i++) {
        bool out = r[i].kind == REC_OUTPUT || (r[i].kind == REC_ALARM && r[i].a == 1);
        if (r[i].kind != REC_INPUT && r[i].kind != REC_ALARM && r[i].kind != REC_OUTPUT) continue;
        for (const Code& c : j.d.codes)
          if (c.node == r[i].node && c.out == out && c.ch == r[i].ch) {
            e.code = c.code;
            e.zone = c.zone;
            e.on = r[i].val;
            n = r[i].n;
          }
      }
      at = r[k - 1].n + 1;
      if (!n) {
        if (dest[j.i].gen != j.gen) return;  // changed meanwhile: this isn't its place any more
        j.d.cursor = dest[j.i].cursor = at - 1;  // nothing for this one up to here
      }
    }
  }
  if (!n) {
    if (testAt[j.i] && now - testAt[j.i] < 86400) return j.nap(200);
    e.test = true;  // still here: once a day, and when it's set up
  }
  uint8_t pad[16], k[32];
  size_t kl = j.d.secret.length() / 2;
  esp_fill_random(pad, 16);
  if (!unhexN(j.d.secret.c_str(), k, kl)) return j.nap(60000);
  uint16_t s = seq[j.i] = dcNext(seq[j.i]);
  gp.putUShort(key("s", j.i).c_str(), s);
  std::string m = dcMessage(j.d.acct.c_str(), k, kl, s, e, now, pad), got;
  Address a;
  parseAddress(j.d.to, a);
  DcReply rep = DC_WAIT;
  Plain c;
  if (c.connect(a.host.c_str(), a.port, 8000) && c.write(m)) {
    for (uint32_t t0 = millis(); millis() - t0 < 10000 && rep == DC_WAIT;) {
      if (!c.read(got, 500)) break;
      rep = dcReply(got, j.d.acct.c_str(), k, kl, s);
    }
  }
  memset(k, 0, sizeof k);
  if (rep == DC_ACK) {
    failed[j.i] = 0;
    if (e.test) {
      testAt[j.i] = now;
      j.took(j.d.cursor);
    } else {
      j.took(n);
    }
    return j.say("ok");
  }
  j.say("fault", rep == DC_NAK ? "The receiver says this gateway's clock is out" : rep == DC_REFUSED ? "The receiver refused it: check the account number and key"
                 : rep == DC_WRONG ? "The receiver's answer wasn't right: check the key" : "The receiver isn't answering");
  j.nap(retryMs(++failed[j.i]));  // the same event again until it's answered
}

// ---------- the tasks ----------
static void taskMain(void* p) {
  int i = (int)(intptr_t)p;
  for (;;) {
    std::unique_ptr<Job> j(new Job());
    {
      Lock l;
      if (!dest[i].kind) {
        dest[i].task = false;
        break;
      }
      j->i = i;
      j->gen = dest[i].gen;
      j->d = dest[i];
    }
    if (!online()) {
      j->say("waiting", "Waiting for the network cable");
      vTaskDelay(pdMS_TO_TICKS(1000));
      continue;
    }
    if (j->d.kind == SERVER) runServer(*j);
    else if (j->d.kind == GITHUB) runGithub(*j);
    else runAlarm(*j);
    vTaskDelay(pdMS_TO_TICKS(100));
  }
  vTaskDelete(nullptr);
}
void linkBegin() {
  logId = gp.getString("logid", "");
  if (logId.length() != 16 || !siteLog.first()) {  // a new log: its numbers start again, so servers must know it's another one
    uint8_t b[8];
    esp_fill_random(b, 8);
    logId = hexN(b, 8);
    gp.putString("logid", logId);
    for (int i = 0; i < MAX; i++) gp.remove(key("c", i).c_str());
  }
  cap.load(gp.getUInt("ghcap", 0));
  for (int i = 0; i < MAX; i++) loadDest(i);
}
void linkPoll(uint32_t now) {
  static uint32_t at = 0;
  if (now - at < 500) return;
  at = now;
  for (int i = 0; i < MAX; i++)
    if (dest[i].kind && !dest[i].task) {
      dest[i].task = true;
      if (xTaskCreatePinnedToCore(taskMain, "gwlink", 11000, (void*)(intptr_t)i, 1, nullptr, 0) != pdPASS) {
        dest[i].task = false;
        dest[i].state = "fault";
        dest[i].msg = "The board is short of memory";
      }
    }
}
void linkWipe() {
  for (int i = 0; i < MAX; i++) {
    dest[i] = Dest();
    dest[i].gen = esp_random();
  }
}

static const char* codesFrom(JsonArrayConst a, std::vector<Code>& out) {
  for (JsonObjectConst x : a) {
    uint8_t id[4];
    Code c;
    if (!unhexN(x["node"] | "", id, 4)) return "a board's id is wrong";
    c.node = (uint32_t)id[0] << 24 | (uint32_t)id[1] << 16 | (uint32_t)id[2] << 8 | id[3];
    c.out = !strcmp(x["dir"] | "in", "out");
    c.ch = x["ch"] | 0;
    c.code = x["code"] | 0;
    c.zone = x["zone"] | 0;
    if (c.ch < 1 || c.ch > 16 || c.code < 100 || c.code > 999 || c.zone > 999) return "an alarm code is 3 digits, and a zone 0 to 999";
    if (out.size() >= 64) return "too many alarm codes";
    out.push_back(c);
  }
  return nullptr;
}
const char* linkCmd(JsonDocument& q, JsonDocument& r) {
  const char* what = q["do"] | "";
  Lock l;
  int i = q["id"] | -1;
  if (!strcmp(what, "add")) {
    Dest d;
    String k = q["kind"] | "";
    d.kind = k == "server" ? SERVER : k == "github" ? GITHUB : k == "alarm" ? ALARM : 0;
    d.to = q["to"] | "";
    d.secret = q["secret"] | "";
    d.to.trim();
    d.secret.trim();
    Address a;
    if (!d.kind) return "unknown kind of destination";
    if (d.kind == GITHUB) {
      std::string repo;
      if (!repoOk(d.to.c_str(), repo)) return "Repo should look like name/repo, or paste its link";
      d.to = repo.c_str();
    } else if (!parseAddress(d.kind == ALARM && d.to.indexOf("//") < 0 ? "https://" + d.to : d.to, a)) {
      return d.kind == SERVER ? "The address should look like https://192.168.1.20:8443" : "The address should look like 192.168.1.20:8444";
    }
    for (char c : d.secret)
      if (c <= ' ' || c > '~') return "that key has a space or a strange letter in it";
    if (d.kind == ALARM) {
      d.acct = q["acct"] | "";
      d.acct.toUpperCase();
      uint8_t b[32];
      size_t n = d.secret.length() / 2;
      if (!dcAccountOk(d.acct.c_str())) return "an account number is 3 to 16 digits (0 to 9, A to F)";
      if ((n != 16 && n != 24 && n != 32) || !unhexN(d.secret.c_str(), b, n)) return "the encryption key is 32, 48 or 64 digits (0 to 9, A to F)";
      if (const char* e = codesFrom(q["codes"], d.codes)) return e;
    } else if (d.secret.length() < 10 || d.secret.length() > 300) {
      return "that key doesn't look right";
    }
    i = -1;
    for (int k2 = 0; k2 < MAX; k2++) {
      if (dest[k2].kind == d.kind && dest[k2].to == d.to) i = k2;  // the same one again: a new key for it
      if (i < 0 && !dest[k2].kind) i = k2;
    }
    if (i < 0) return "that's as many destinations as a gateway has room for";
    bool same = dest[i].kind == d.kind && dest[i].to == d.to;
    d.gen = dest[i].gen + 1;
    d.task = dest[i].task;
    if (same) {
      d.cursor = dest[i].cursor;
      d.lastOk = dest[i].lastOk;
      // Not its fingerprint: added again usually means it was installed again, with a new certificate. It's confirmed in the app again.
      d.daily = dest[i].daily;
      d.csv = dest[i].csv;
    } else if (d.kind == ALARM) {
      d.cursor = siteLog.last();  // alarms from now on, not old ones
      gp.putUInt(key("c", i).c_str(), d.cursor);
    }
    if (!same) gp.remove(key("n", i).c_str());  // the last command number was another server's
    dest[i] = d;
    saveDest(i);
    r["id"] = i;
    return nullptr;
  }
  if (i < 0 || i >= MAX || !dest[i].kind) return "that destination isn't there any more";
  Dest& d = dest[i];
  if (!strcmp(what, "remove")) {
    uint32_t g = d.gen + 1;
    bool t = d.task;
    d = Dest();
    d.gen = g;
    d.task = t;
    saveDest(i);
    return nullptr;
  }
  if (!strcmp(what, "confirm")) {  // the fingerprint they were shown, sent back, so it's that one and no other
    uint8_t p[32];
    if (!unhexN(q["fp"] | "", p, 32) || memcmp(p, d.seen, 32)) return "the server's fingerprint has changed: check again";
    memcpy(d.pin, p, 32);
    d.hasPin = true;
    d.state = "trying";
    d.msg = "";
    d.gen++;
    saveDest(i);
    return nullptr;
  }
  if (!strcmp(what, "set")) {
    if (!q["codes"].isNull()) {
      std::vector<Code> c;
      if (const char* e = codesFrom(q["codes"], c)) return e;
      d.codes = c;
    }
    if (d.kind != ALARM) {
      if (!q["daily"].isNull()) d.daily = q["daily"] | false;
      if (!q["csv"].isNull() && d.kind == SERVER) d.csv = q["csv"] | false;
    }
    d.gen++;
    saveDest(i);
    return nullptr;
  }
  if (!strcmp(what, "send")) {
    d.now = true;
    return nullptr;
  }
  return "unknown command";
}
void linkJson(JsonObject r) {
  JsonArray a = r["dests"].to<JsonArray>();
  uint32_t last = siteLog.last(), utc = utcNow();
  r["utc"] = utc;
  for (int i = 0; i < MAX; i++) {
    const Dest& d = dest[i];
    if (!d.kind) continue;
    JsonObject o = a.add<JsonObject>();
    o["id"] = i;
    o["kind"] = kindName(d.kind);
    o["to"] = d.to;
    o["state"] = d.state;
    if (d.msg.length()) o["msg"] = d.msg;
    o["last"] = d.lastOk;
    o["waiting"] = last > d.cursor ? last - d.cursor : 0;
    if (d.kind != ALARM) o["daily"] = d.daily;
    if (d.kind == SERVER) o["csv"] = d.csv;
    if (d.kind == GITHUB) o["next_s"] = cap.wait(utc, millis());
    if (d.kind == ALARM) {
      o["acct"] = d.acct;
      o["codes"] = (int)d.codes.size();
    }
    if (d.kind == SERVER && d.hasPin) o["pin"] = hexN(d.pin, 32);  // so the owner's phone can check it's the same server
    if (!strcmp(d.state, "confirm")) o["fp"] = hexN(d.seen, 32);
    // The key itself is never said back.
  }
}

}  // namespace gw
#endif
