// Control on the gateway (item 57 round B, 0.45.0): takes what a server asks for, has GwControl decide, asks the TX, and says what really
// happened. Off by default. See gwctl.h for the rules. Built, not tested on the real board yet.
#include "gwcore.h"

#ifdef RC_ETH_CS
#include <esp_random.h>
#include "gwctl.h"
#include "gwsend.h"
#include "mbedtls/md.h"
#include "packet.h"

using namespace ratcomms;
namespace gw {

static GwControl ctl;
static uint32_t gen_ = 1;             // goes up when the settings change, so the server is told
struct Doing {                        // the one being done now
  bool on = false;
  CtlItem item;
  CtlCmd cmd;
  int slot = 0;
  uint32_t tx = 0, at = 0, next = 0;
  uint16_t seq = 0;
  uint8_t tries = 0;
};
static Doing doing;
static std::vector<std::string> outbox[4];   // for each destination's own connection, only while it's up
static int askSlot = -1;                     // which server's question is open

static void save() {
  JsonDocument d;
  d["on"] = ctl.on;
  JsonArray a = d["items"].to<JsonArray>();
  for (const CtlItem& i : ctl.items) {
    JsonArray x = a.add<JsonArray>();
    x.add(i.node);
    x.add(i.ch);
    x.add(i.ask);
  }
  JsonArray o = d["owners"].to<JsonArray>();
  for (const CtlOwner& w : ctl.owners) {
    JsonObject x = o.add<JsonObject>();
    x["name"] = w.name;
    x["pub"] = hexN(w.pub, 65);
    x["token"] = hexN(w.token, 32);
  }
  String s;
  serializeJson(d, s);
  gp.putString("ctl", s);
  gen_++;
}
void askBegin(uint32_t node) {
  char b[12];
  snprintf(b, sizeof b, "%08x", (unsigned)node);
  ctl.gateway = b;
  for (int i = 0; i < 16; i++) {
    String w = gp.getString((String("w") + i).c_str(), "");
    if (!w.length()) break;
    view.who.push_back(w.c_str());
  }
  JsonDocument d;
  String s = gp.getString("ctl", "");
  if (!s.length() || deserializeJson(d, s)) return;
  ctl.on = d["on"] | false;
  for (JsonArrayConst x : d["items"].as<JsonArrayConst>()) {
    CtlItem i;
    i.node = x[0] | 0u;
    i.ch = x[1] | 0;
    i.ask = x[2] | true;
    ctl.items.push_back(i);
  }
  for (JsonObjectConst x : d["owners"].as<JsonArrayConst>()) {
    CtlOwner w;
    w.name = (const char*)(x["name"] | "");
    if (unhexN(x["pub"] | "", w.pub, 65) && unhexN(x["token"] | "", w.token, 32)) ctl.owners.push_back(w);
  }
}
void askWipe() {
  std::string id = ctl.gateway;
  ctl = GwControl();
  ctl.gateway = id;
  doing = Doing();
}

static uint8_t whoNo(const std::string& w) {
  for (size_t i = 0; i < view.who.size(); i++)
    if (view.who[i] == w) return (uint8_t)i;
  if (view.who.size() >= 16) return 255;  // "An AI": more names than the log keeps
  view.who.push_back(w);
  gp.putString((String("w") + (int)(view.who.size() - 1)).c_str(), w.c_str());
  return (uint8_t)(view.who.size() - 1);
}
// Every try goes in the log, allowed or not, with who asked. A flood of refused ones can't push everything else out.
static void note(const CtlCmd& c, const CtlItem* i, uint8_t res, uint32_t now) {
  static uint32_t minute = 0;
  static int refused = 0;
  if (now - minute > 60000) {
    minute = now;
    refused = 0;
  }
  if (res != CR_DONE && ++refused > 20) return;
  view.control(i ? i->node : 0, i ? i->ch : 0, c.on, res, whoNo(c.who), now, utcNow());
}
static void tell(int slot, const CtlCmd& c, uint8_t res) {
  if (slot < 0 || slot > 3 || outbox[slot].size() > 20) return;
  outbox[slot].push_back("{\"t\":\"result\",\"id\":" + jsonText(c.id) + ",\"ok\":" + (res == CR_DONE ? "true" : "false") + ",\"code\":" + std::to_string(res) + ",\"text\":" + jsonText(ctlWords(res)) + "}");
}
static void go(int slot, const CtlItem& i, const CtlCmd& c, uint32_t now) {
  if (doing.on) {
    note(c, &i, CR_BUSY, now);
    return tell(slot, c, CR_BUSY);
  }
  const SiteView::Live* b = view.get(i.node);
  if (!b || !b->up) {
    note(c, &i, CR_GONE, now);
    return tell(slot, c, CR_GONE);
  }
  doing = Doing();
  doing.on = true;
  doing.item = i;
  doing.cmd = c;
  doing.slot = slot;
  doing.tx = b->via ? b->via : i.node;
  doing.at = doing.next = now;
  doing.seq = (uint16_t)esp_random();
}
static std::string clean(const char* s, size_t n) {  // short and on one line, whatever the server sent
  std::string o;
  for (; *s && o.size() < n; s++) o += (unsigned char)*s < 0x20 || *s == 0x7F ? ' ' : *s;
  return o;
}
// A message from a server's connection. secret: that server's key. True if it was one of ours.
bool askMessage(int slot, const String& secret, JsonDocument& o) {
  String t = o["t"] | "";
  if (t != "cmd" && t != "yes") return false;
  Lock l;
  uint32_t now = millis();
  if (t == "yes") {
    uint8_t sig[80];
    const char* h = o["sig"] | "";
    size_t n = strlen(h) / 2;
    CtlItem i;
    CtlCmd c;
    if (n > sizeof sig || !unhexN(h, sig, n)) n = 0;
    CtlRes r = ctl.answer((const char*)(o["id"] | ""), o["yes"] | false, sig, n, now, i, c);
    if (r == CR_NO_ANSWER && c.id.empty()) return true;  // for a question that's over
    if (r == CR_GO) go(askSlot, i, c, now);
    else {
      note(c, &i, r, now);
      if (r != CR_FAKE_YES) tell(askSlot, c, r);
    }
    return true;
  }
  CtlCmd c;
  c.id = clean(o["id"] | "", 40);
  c.who = clean(o["who"] | "", 40);
  c.board = clean(o["board_name"] | "", 120);
  c.name = clean(o["name"] | "", 120);
  c.n = o["n"] | 0u;
  c.exp = o["exp"] | 0u;
  c.boardNo = o["board"] | 0;
  c.ch = o["output"] | 0;
  c.on = o["on"] | false;
  if (!unhexN(o["mac"] | "", c.mac, 32)) memset(c.mac, 0, 32);
  uint8_t key[32], nonce[16];
  mbedtls_md(mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), (const uint8_t*)secret.c_str(), secret.length(), key);
  esp_fill_random(nonce, 16);
  String nk = String("n") + slot;
  uint32_t last = gp.getUInt(nk.c_str(), 0), was = last;
  CtlItem i;
  CtlRes r = ctl.take(c, key, last, clockFromNet() ? utcNow() : 0, now, view, nonce, i);
  memset(key, 0, 32);
  if (last != was) gp.putUInt(nk.c_str(), last);  // before anything is done, so a restart can't let it be done again
  bool known = r != CR_OFF && r != CR_UNSIGNED && r != CR_NO_TIME && r != CR_REPEATED && r != CR_EXPIRED && r != CR_NOT_LISTED;
  if (r == CR_GO) {
    go(slot, i, c, now);
    return true;
  }
  note(c, known ? &i : nullptr, r, now);
  if (r == CR_ASKED) {
    askSlot = slot;
    const GwControl::Ask& a = ctl.ask();
    outbox[slot].push_back("{\"t\":\"ask\",\"id\":" + jsonText(c.id) + ",\"ask\":{\"id\":" + jsonText(c.id) + ",\"gateway\":" + jsonText(ctl.gateway) + ",\"nonce\":" + jsonText(a.nonce) + ",\"board\":" + jsonText(a.board) +
                           ",\"name\":" + jsonText(a.name) + ",\"on\":" + (c.on ? "true" : "false") + ",\"who\":" + jsonText(c.who) + ",\"site\":" + jsonText(view.names().site) + ",\"seconds\":60}}");
  } else {
    tell(slot, c, r);
  }
  return true;
}
// What that connection should send now: results, the owner's question, and (when they've changed) whose phones may ask what's waiting.
bool askOutbox(int slot, std::string& s, uint32_t& told) {
  Lock l;
  if (told != gen_) {
    told = gen_;
    s = "{\"t\":\"owners\",\"tokens\":[";
    for (size_t i = 0; ctl.on && i < ctl.owners.size(); i++) s += std::string(i ? "," : "") + "\"" + hexN(ctl.owners[i].token, 32).c_str() + "\"";
    s += "]}";
    return true;
  }
  if (outbox[slot].empty()) return false;
  s = outbox[slot].front();
  outbox[slot].erase(outbox[slot].begin());
  return true;
}
void askDropped(int slot) {  // the connection went: nothing asked over it is left to run later
  Lock l;
  outbox[slot].clear();
  CtlCmd c;
  CtlItem i;
  if (doing.on && doing.slot == slot && !doing.tries) {  // not even asked for yet. Once it has been, its answer still goes in the log
    doing.on = false;
    note(doing.cmd, &doing.item, CR_DROPPED, millis());
  }
  if (askSlot == slot) {
    i = ctl.ask().item;
    if (ctl.drop(c)) note(c, &i, CR_DROPPED, millis());
    askSlot = -1;
  }
}
uint32_t askGen() {
  Lock l;
  return gen_;
}
std::string askStatus() { return ctl.json(view); }

// ---------- the boards' side, from the main loop ----------
bool askOut(Message& m, uint32_t now) {
  if (!lock_) return false;
  Lock l;
  CtlCmd c;
  CtlItem i = ctl.ask().item;
  if (ctl.expired(now, c)) {
    note(c, &i, CR_NO_ANSWER, now);
    tell(askSlot, c, CR_NO_ANSWER);
    askSlot = -1;
  }
  if (!doing.on || (int32_t)(now - doing.next) < 0) return false;
  if (now - doing.at > 4500) {
    doing.on = false;
    note(doing.cmd, &doing.item, CR_TX_SILENT, now);
    tell(doing.slot, doing.cmd, CR_TX_SILENT);
    return false;
  }
  if (doing.tries >= 5) return false;  // asked for a second and a half; now it only listens
  doing.tries++;
  doing.next = now + 300;
  m = Message();
  m.type = MSG_CTL;
  m.to = doing.tx;
  m.eventSeq = doing.seq;
  m.flags = CTL_ASK;
  m.node = doing.item.node;
  m.channel = doing.item.ch;
  m.value = doing.cmd.on;
  return true;
}
void askOn(uint32_t from, const Message& m, uint32_t now) {
  Lock l;
  if (m.flags != CTL_ANSWER || !doing.on || from != doing.tx || m.eventSeq != doing.seq) return;
  doing.on = false;
  uint8_t r = m.value <= CTL_PULSE ? m.value : (uint8_t)CR_CANT;
  note(doing.cmd, &doing.item, r, now);
  tell(doing.slot, doing.cmd, r);
}

// ---------- the app's side: by cable or signed Bluetooth only, never from the network ----------
const char* askCmd(JsonDocument& q, JsonDocument& r) {
  Lock l;
  bool changed = false;
  if (!q["items"].isNull()) {
    std::vector<CtlItem> n;
    for (JsonObjectConst x : q["items"].as<JsonArrayConst>()) {
      uint8_t id[4];
      CtlItem i;
      if (!unhexN(x["node"] | "", id, 4)) return "a board's id is wrong";
      i.node = (uint32_t)id[0] << 24 | (uint32_t)id[1] << 16 | (uint32_t)id[2] << 8 | id[3];
      i.ch = x["ch"] | 0;
      i.ask = x["ask"] | true;
      if (i.ch < 1 || i.ch > 16 || n.size() >= (size_t)GwControl::MAX_ITEMS) return "an output number is wrong";
      n.push_back(i);
    }
    ctl.items = n;
    changed = true;
  }
  if (q["owner"].is<JsonObjectConst>()) {
    CtlOwner w;
    w.name = clean(q["owner"]["name"] | "", 40);
    if (!unhexN(q["owner"]["pub"] | "", w.pub, 65) || w.pub[0] != 4 || !unhexN(q["owner"]["token"] | "", w.token, 32)) return "the phone's key didn't arrive properly";
    for (size_t i = 0; i < ctl.owners.size(); i++)
      if (ctl.owners[i].name == w.name) ctl.owners.erase(ctl.owners.begin() + i--);
    if (ctl.owners.size() >= (size_t)GwControl::MAX_OWNERS) return "four phones is as many as a gateway takes: remove one first";
    ctl.owners.push_back(w);
    changed = true;
  }
  if (!q["owner_remove"].isNull()) {
    std::string n = (const char*)(q["owner_remove"] | "");
    for (size_t i = 0; i < ctl.owners.size(); i++)
      if (ctl.owners[i].name == n) ctl.owners.erase(ctl.owners.begin() + i--);
    changed = true;
  }
  if (!q["on"].isNull()) {
    ctl.on = q["on"] | false;
    changed = true;
    CtlCmd c;
    CtlItem i = ctl.ask().item;
    if (!ctl.on && ctl.drop(c)) {  // the owner's phone and the AI are told, not left waiting
      note(c, &i, CR_OFF, millis());
      tell(askSlot, c, CR_OFF);
      askSlot = -1;
    }
  }
  if (doing.on && (!ctl.on || ctl.find(doing.item.node, doing.item.ch) < 0)) {  // turned off, or taken off the list, part way: no more tries
    doing.on = false;
    note(doing.cmd, &doing.item, CR_OFF, millis());
    tell(doing.slot, doing.cmd, CR_OFF);
  }
  if (changed) {
    save();
    Rec x;
    x.kind = REC_SETUP;
    x.t = utcNow();
    siteLog.add(x, millis(), true);
  }
  r["on"] = ctl.on;
  JsonArray a = r["items"].to<JsonArray>();
  for (const CtlItem& i : ctl.items) {
    JsonObject x = a.add<JsonObject>();
    char id[9];
    snprintf(id, sizeof id, "%08x", (unsigned)i.node);
    x["node"] = id;
    x["ch"] = i.ch;
    x["ask"] = !ctl.straightAway(i, view);
  }
  JsonArray o = r["owners"].to<JsonArray>();
  for (const CtlOwner& w : ctl.owners) o.add(w.name);
  return nullptr;
}

}  // namespace gw
#endif
