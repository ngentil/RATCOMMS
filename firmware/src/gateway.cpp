#include "gateway.h"

#ifndef RC_ETH_CS

bool gwCan() { return false; }
void gwBegin(uint32_t, uint8_t, bool (*)(), uint32_t (*)()) {}
void gwPoll(uint32_t) {}
void gwOnBeat(uint32_t, const ratcomms::Message&, uint32_t) {}
void gwOnEvent(uint32_t, const ratcomms::Message&, uint32_t) {}
void gwOnSite(uint32_t, const ratcomms::Message&, uint32_t) {}
void gwOnHealth(uint32_t, const ratcomms::Message&, uint32_t) {}
void gwOnValues(uint32_t, const ratcomms::Message&, uint32_t) {}
void gwOnLeft(uint32_t) {}
const char* gwCmd(JsonDocument&, JsonDocument&) { return "this board has no network port"; }
void gwWipe() {}
bool gwCtlOut(ratcomms::Message&, uint32_t) { return false; }
void gwOnCtl(uint32_t, const ratcomms::Message&, uint32_t) {}

#else

#include <ESPmDNS.h>
#include <LittleFS.h>
#include <Preferences.h>
#include <driver/spi_master.h>
#include <esp_eth.h>
#include <esp_event.h>
#include <esp_http_server.h>
#include <esp_mac.h>
#include <esp_netif.h>
#include <esp_random.h>
#include <lwip/sockets.h>
#include <time.h>
#include "blechal.h"
#include "gwcore.h"
#include "gwpage.h"
#include "pagelogin.h"

using namespace ratcomms;

namespace gw {
SemaphoreHandle_t lock_;
SiteLog siteLog;
SiteView view;
Preferences gp;  // "ratgw": page on/off, its key, its name, and where the log goes
}  // namespace gw
using namespace gw;
static PageLogin login_;
static uint32_t node_ = 0;
static uint32_t (*localClock_)() = nullptr;
static volatile bool ethUp = false, haveIp = false;
static esp_netif_t* ethIf = nullptr;
static String host = "ratgw";
static uint8_t salt_[16];
static bool pageOn = false, begun = false, stored = false;
static httpd_handle_t httpd = nullptr;
static const char* NAMES_F = "/gwnames.json";

bool gwCan() { return true; }

// ---------- the log's files ----------
struct FlashLog : LogFs {
  static String path(uint32_t id) {
    char b[24];
    snprintf(b, sizeof b, "/gwlog/%08x", (unsigned)id);
    return b;
  }
  int list(uint32_t* ids, int cap) override {
    if (!LittleFS.exists("/gwlog")) LittleFS.mkdir("/gwlog");
    File d = LittleFS.open("/gwlog");
    int n = 0;
    for (File f = d.openNextFile(); f && n < cap; f = d.openNextFile()) {
      const char* s = strrchr(f.name(), '/');
      ids[n++] = strtoul(s ? s + 1 : f.name(), nullptr, 16);
    }
    return n;
  }
  uint32_t size(uint32_t id) override {
    File f = LittleFS.open(path(id), "r");
    return f ? f.size() : 0;
  }
  bool append(uint32_t id, const void* d, size_t n) override {
    // Always leaves room for the rest of the board (settings, the long test's log).
    if (LittleFS.totalBytes() - LittleFS.usedBytes() < 200000) return false;
    File f = LittleFS.open(path(id), "a", true);
    return f && f.write((const uint8_t*)d, n) == n;
  }
  size_t read(uint32_t id, uint32_t off, void* d, size_t n) override {
    File f = LittleFS.open(path(id), "r");
    if (!f || !f.seek(off)) return 0;
    return f.read((uint8_t*)d, n);
  }
  void remove(uint32_t id) override { LittleFS.remove(path(id)); }
};
static FlashLog files;

// ---------- time ----------
uint32_t gw::utcNow() {
  time_t t = time(nullptr);
  if (t > 1700000000) return (uint32_t)t;  // from the internet
  uint32_t l = localClock_ ? localClock_() : 0;  // no internet yet: the group's clock, set by a phone
  if (!l) return 0;
  time_t as = (time_t)l + TIME_EPOCH_2020;
  struct tm x;
  gmtime_r(&as, &x);  // its fields are the site's local time
  x.tm_isdst = -1;
  t = mktime(&x);
  return t > 0 ? (uint32_t)t : 0;
}
bool gw::clockFromNet() { return time(nullptr) > 1700000000; }

// ---------- the network port (W5500 on SPI) ----------
static void onEth(void*, esp_event_base_t base, int32_t id, void*) {
  if (base == ETH_EVENT && id == ETHERNET_EVENT_CONNECTED) ethUp = true;
  if (base == ETH_EVENT && (id == ETHERNET_EVENT_DISCONNECTED || id == ETHERNET_EVENT_STOP)) ethUp = haveIp = false;
  if (base == IP_EVENT && id == IP_EVENT_ETH_GOT_IP) haveIp = true;
  if (base == IP_EVENT && id == IP_EVENT_ETH_LOST_IP) haveIp = false;
}
bool gw::online() { return haveIp; }
static const char* ethFault = nullptr;
static void ethStart() {
  esp_netif_init();
  esp_event_loop_create_default();  // both are there already once the radio has started: that's fine
  esp_netif_config_t nc = ESP_NETIF_DEFAULT_ETH();
  ethIf = esp_netif_new(&nc);
  if (!ethIf) return (void)(ethFault = "couldn't start the network side");
  esp_netif_set_hostname(ethIf, host.c_str());
  esp_event_handler_register(ETH_EVENT, ESP_EVENT_ANY_ID, onEth, nullptr);
  esp_event_handler_register(IP_EVENT, IP_EVENT_ETH_GOT_IP, onEth, nullptr);
  esp_event_handler_register(IP_EVENT, IP_EVENT_ETH_LOST_IP, onEth, nullptr);
  gpio_install_isr_service(0);
  spi_bus_config_t bus = {};
  bus.mosi_io_num = RC_ETH_MOSI;
  bus.miso_io_num = RC_ETH_MISO;
  bus.sclk_io_num = RC_ETH_SCK;
  bus.quadwp_io_num = bus.quadhd_io_num = -1;
  if (spi_bus_initialize(SPI3_HOST, &bus, SPI_DMA_CH_AUTO) != ESP_OK) return (void)(ethFault = "couldn't talk to the network chip");
  spi_device_interface_config_t dev = {};
  dev.command_bits = 16;
  dev.address_bits = 8;
  dev.mode = 0;
  dev.clock_speed_hz = 20 * 1000 * 1000;
  dev.spics_io_num = RC_ETH_CS;
  dev.queue_size = 20;
  spi_device_handle_t spi = nullptr;
  if (spi_bus_add_device(SPI3_HOST, &dev, &spi) != ESP_OK) return (void)(ethFault = "couldn't talk to the network chip");
  eth_w5500_config_t wc = ETH_W5500_DEFAULT_CONFIG(spi);
  wc.int_gpio_num = RC_ETH_INT;
  eth_mac_config_t mc = ETH_MAC_DEFAULT_CONFIG();
  mc.rx_task_stack_size = 4096;
  eth_phy_config_t pc = ETH_PHY_DEFAULT_CONFIG();
  pc.reset_gpio_num = -1;
  esp_eth_mac_t* mac = esp_eth_mac_new_w5500(&wc, &mc);
  esp_eth_phy_t* phy = esp_eth_phy_new_w5500(&pc);
  esp_eth_config_t ec = ETH_DEFAULT_CONFIG(mac, phy);
  esp_eth_handle_t h = nullptr;
  if (!mac || !phy || esp_eth_driver_install(&ec, &h) != ESP_OK) return (void)(ethFault = "the network chip didn't answer");
  uint8_t a[6];
  esp_read_mac(a, ESP_MAC_ETH);  // the W5500 has no address of its own
  esp_eth_ioctl(h, ETH_CMD_S_MAC_ADDR, a);
  esp_netif_attach(ethIf, esp_eth_new_netif_glue(h));
  if (esp_eth_start(h) != ESP_OK) ethFault = "the network port didn't start";
}
static String ipText() {
  esp_netif_ip_info_t i;
  if (!haveIp || !ethIf || esp_netif_get_ip_info(ethIf, &i) != ESP_OK) return "";
  char b[20];
  snprintf(b, sizeof b, IPSTR, IP2STR(&i.ip));
  return b;
}

// ---------- the page ----------
bool gw::unhexN(const char* h, uint8_t* out, size_t n) {
  if (!h || strlen(h) != n * 2) return false;
  for (size_t i = 0; i < n; i++) {
    char b[3] = {h[2 * i], h[2 * i + 1], 0};
    if (!isxdigit((unsigned char)b[0]) || !isxdigit((unsigned char)b[1])) return false;
    out[i] = (uint8_t)strtoul(b, nullptr, 16);
  }
  return true;
}
String gw::hexN(const uint8_t* d, size_t n) {
  String s;
  char b[3];
  for (size_t i = 0; i < n; i++) {
    snprintf(b, sizeof b, "%02x", d[i]);
    s += b;
  }
  return s;
}
static void heads(httpd_req_t* r) {
  httpd_resp_set_hdr(r, "Cache-Control", "no-store");
  httpd_resp_set_hdr(r, "X-Content-Type-Options", "nosniff");
  httpd_resp_set_hdr(r, "Referrer-Policy", "no-referrer");
  httpd_resp_set_hdr(r, "Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; form-action 'none'; frame-ancestors 'none'; base-uri 'none'");
}
// Only from the building's own network: the asker must share the gateway's subnet.
static bool nearby(httpd_req_t* r) {
  struct sockaddr_in6 a;
  socklen_t n = sizeof a;
  esp_netif_ip_info_t i;
  if (getpeername(httpd_req_to_sockfd(r), (struct sockaddr*)&a, &n) || esp_netif_get_ip_info(ethIf, &i) != ESP_OK) return false;
  uint32_t ip = a.sin6_family == AF_INET6 ? a.sin6_addr.un.u32_addr[3] : ((struct sockaddr_in*)&a)->sin_addr.s_addr;
  if (a.sin6_family == AF_INET6 && a.sin6_addr.un.u32_addr[2] != htonl(0xFFFF)) return false;
  return (ip & i.netmask.addr) == (i.ip.addr & i.netmask.addr);
}
static esp_err_t no(httpd_req_t* r, const char* status, const char* what) {
  heads(r);
  httpd_resp_set_status(r, status);
  httpd_resp_set_type(r, "text/plain; charset=utf-8");
  return httpd_resp_sendstr(r, what);
}
static bool sidOf(httpd_req_t* r, uint8_t sid[16]) {
  char c[400];
  if (httpd_req_get_hdr_value_str(r, "Cookie", c, sizeof c) != ESP_OK) return false;
  const char* p = strstr(c, "gw=");
  if (!p || strlen(p) < 35) return false;
  String h = String(p + 3).substring(0, 32);
  return unhexN(h.c_str(), sid, 16);
}
static bool signedIn(httpd_req_t* r) {
  uint8_t sid[16];
  Lock l;
  return pageOn && sidOf(r, sid) && login_.session(sid, millis());
}
#define NEARBY(r) if (!nearby(r)) return no(r, "403 Forbidden", "Only from this building's own network.")

static std::string liveHtml() {
  Lock l;
  uint32_t now = millis();
  std::string top = view.headline();
  bool ok = !view.missing() && !view.alarmsOn() && view.count();
  std::string o = "<p id=\"old\"></p><div class=\"top" + std::string(ok ? "" : " bad") + "\">" + htmlText(top) + "</div>" + view.boardsHtml(now) +
                  "<div class=\"b\"><h2>What happened lately</h2><ul class=\"e\">";
  Rec r[30];
  uint32_t last = siteLog.last(), from = last > 30 ? last - 29 : 1;
  int n = siteLog.read(from, r, 30);
  for (int i = n - 1; i >= 0; i--) {
    if (r[i].kind == REC_HEALTH || r[i].kind == REC_VALUE) continue;
    std::string t = SiteView::isoTime(r[i].t);
    o += "<li>" + htmlText(view.recText(r[i])) + "<small>" + (t.empty() ? "time not known" : t.substr(0, 10) + " at " + t.substr(11, 8)) + "</small></li>";
  }
  return o + "</ul></div>";
}
static const char HEAD[] = "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><link rel=\"stylesheet\" href=\"/s.css\"><title>";
static esp_err_t getPage(httpd_req_t* r) {
  NEARBY(r);
  heads(r);
  httpd_resp_set_type(r, "text/html; charset=utf-8");
  std::string site;
  {
    Lock l;
    site = htmlText(view.names().site.empty() ? "Site" : view.names().site);
  }
  if (!signedIn(r)) {
    std::string o = std::string(HEAD) + "Sign in</title></head><body><h1>Site status</h1><form id=\"f\"><label for=\"p\">Password</label>"
                    "<input id=\"p\" type=\"password\" autocomplete=\"current-password\" autofocus><button>Open</button></form><p id=\"m\"></p>"
                    "<p><small>This page can only be looked at. Nothing can be switched or changed from it.</small></p><script src=\"/p.js\"></script></body></html>";
    return httpd_resp_send(r, o.data(), o.size());
  }
  std::string o = std::string(HEAD) + site + "</title></head><body><h1>" + site + "</h1><div id=\"live\">" + liveHtml() +
                  "</div><div class=\"b\"><h2>Save the log</h2><p><a href=\"/log.csv\">For a spreadsheet (CSV)</a></p><p><a href=\"/log.json\">For a program (JSON)</a></p></div>"
                  "<p><a href=\"#\" id=\"o\">Sign out</a></p><script src=\"/p.js\"></script></body></html>";
  return httpd_resp_send(r, o.data(), o.size());
}
static esp_err_t getLive(httpd_req_t* r) {
  NEARBY(r);
  if (!signedIn(r)) return no(r, "403 Forbidden", "Sign in first.");
  heads(r);
  httpd_resp_set_type(r, "text/html; charset=utf-8");
  std::string o = liveHtml();
  return httpd_resp_send(r, o.data(), o.size());
}
static esp_err_t getStatus(httpd_req_t* r) {
  NEARBY(r);
  if (!signedIn(r)) return no(r, "403 Forbidden", "Sign in first.");
  heads(r);
  httpd_resp_set_type(r, "application/json");
  std::string o;
  {
    Lock l;
    o = view.statusJson(millis(), utcNow());
  }
  return httpd_resp_send(r, o.data(), o.size());
}
static esp_err_t getCss(httpd_req_t* r) {
  heads(r);
  httpd_resp_set_type(r, "text/css");
  return httpd_resp_send(r, GW_CSS, sizeof GW_CSS - 1);
}
static esp_err_t getJs(httpd_req_t* r) {
  heads(r);
  httpd_resp_set_type(r, "text/javascript");
  return httpd_resp_send(r, GW_JS, sizeof GW_JS - 1);
}
static esp_err_t getChallenge(httpd_req_t* r) {
  NEARBY(r);
  uint8_t rnd[16];
  esp_fill_random(rnd, 16);
  String o;
  {
    Lock l;
    uint32_t w = login_.waitMs(millis());
    if (!w) login_.issue(rnd, millis());
    o = w ? "{\"wait\":" + String((w + 999) / 1000) + "}" : "{\"salt\":\"" + hexN(salt_, 16) + "\",\"n\":" + String(GW_ITER) + ",\"c\":\"" + hexN(rnd, 16) + "\"}";
  }
  heads(r);
  httpd_resp_set_type(r, "application/json");
  return httpd_resp_send(r, o.c_str(), o.length());
}
static esp_err_t postLogin(httpd_req_t* r) {
  NEARBY(r);
  char b[97] = {};
  int got = 0;
  if (r->content_len != 96) return no(r, "400 Bad Request", "No.");
  while (got < 96) {
    int n = httpd_req_recv(r, b + got, 96 - got);
    if (n <= 0) return ESP_FAIL;
    got += n;
  }
  uint8_t nonce[16], mac[32], sid[16];
  if (!unhexN(String(b).substring(0, 32).c_str(), nonce, 16) || !unhexN(b + 32, mac, 32)) return no(r, "400 Bad Request", "No.");
  esp_fill_random(sid, 16);
  bool ok;
  {
    Lock l;
    ok = pageOn && login_.login(nonce, mac, sid, millis());
  }
  if (!ok) return no(r, "403 Forbidden", "Wrong password.");
  String c = "gw=" + hexN(sid, 16) + "; Path=/; HttpOnly; SameSite=Strict";
  httpd_resp_set_hdr(r, "Set-Cookie", c.c_str());
  heads(r);
  return httpd_resp_sendstr(r, "ok");
}
static esp_err_t postOut(httpd_req_t* r) {
  uint8_t sid[16];
  if (sidOf(r, sid)) {
    Lock l;
    login_.signOut(sid);
  }
  heads(r);
  return httpd_resp_sendstr(r, "ok");
}
static esp_err_t getLog(httpd_req_t* r) {
  NEARBY(r);
  if (!signedIn(r)) return no(r, "403 Forbidden", "Sign in first.");
  bool csv = r->user_ctx != nullptr;
  heads(r);
  httpd_resp_set_type(r, csv ? "text/csv; charset=utf-8" : "application/json");
  httpd_resp_set_hdr(r, "Content-Disposition", csv ? "attachment; filename=site-log.csv" : "attachment; filename=site-log.json");
  std::string o = csv ? SiteView::csvHead() : "[";
  std::vector<Rec> b(32);
  uint32_t at = 1;
  bool any = false;
  for (;;) {
    int n;
    {
      Lock l;
      n = siteLog.read(at, b.data(), (int)b.size());
      for (int i = 0; i < n; i++) {
        if (csv) o += view.recCsv(b[i]);
        else o += (any ? ",\n" : "\n") + view.recJson(b[i]);
        any = true;
      }
    }
    if (n) at = b[n - 1].n + 1;
    if (!n && !csv) o += "\n]\n";
    if (o.size() && httpd_resp_send_chunk(r, o.data(), o.size()) != ESP_OK) return ESP_FAIL;
    o.clear();
    if (!n) return httpd_resp_send_chunk(r, nullptr, 0);
  }
}
static void pageStart() {
  if (httpd || !pageOn || !haveIp) return;
  httpd_config_t c = HTTPD_DEFAULT_CONFIG();
  c.stack_size = 10240;
  c.max_open_sockets = 5;
  c.lru_purge_enable = true;
  c.max_uri_handlers = 12;
  if (httpd_start(&httpd, &c) != ESP_OK) return (void)(httpd = nullptr);
  static int csv = 1;
  const httpd_uri_t U[] = {
      {"/", HTTP_GET, getPage, nullptr},       {"/live", HTTP_GET, getLive, nullptr},   {"/status.json", HTTP_GET, getStatus, nullptr},
      {"/s.css", HTTP_GET, getCss, nullptr},   {"/p.js", HTTP_GET, getJs, nullptr},     {"/c", HTTP_GET, getChallenge, nullptr},
      {"/login", HTTP_POST, postLogin, nullptr}, {"/out", HTTP_POST, postOut, nullptr}, {"/log.json", HTTP_GET, getLog, nullptr},
      {"/log.csv", HTTP_GET, getLog, &csv}};
  for (const httpd_uri_t& u : U) httpd_register_uri_handler(httpd, &u);
  if (MDNS.begin(host.c_str())) MDNS.addService("http", "tcp", 80);
}
static void pageStop() {
  if (!httpd) return;
  httpd_stop(httpd);
  httpd = nullptr;
  MDNS.end();
}

// ---------- names from the app ----------
static const char* namesFrom(JsonObjectConst o, SiteNames& n) {
  n.site = (const char*)(o["site"] | "");
  if (n.site.size() > 60) return "the site's name is too long";
  n.tz = (const char*)(o["tz"] | "UTC0");
  if (n.tz.empty() || n.tz.size() > 60) return "that time zone can't be used";
  for (char c : n.tz)
    if (!isalnum((unsigned char)c) && !strchr("<>+-,./:", c)) return "that time zone can't be used";
  JsonArrayConst bs = o["boards"];
  if (bs.size() > (size_t)SiteView::MAX) return "too many boards for one gateway";
  for (JsonObjectConst b : bs) {
    SiteBoard x;
    uint8_t id[4];
    if (!unhexN(b["node"] | "", id, 4)) return "a board's id is wrong";
    x.node = (uint32_t)id[0] << 24 | (uint32_t)id[1] << 16 | (uint32_t)id[2] << 8 | id[3];
    if (n.find(x.node) >= 0) return "a board is listed twice";
    x.name = (const char*)(b["name"] | "");
    for (int out = 0; out < 2; out++) {
      for (JsonPairConst p : b[out ? "out" : "in"].as<JsonObjectConst>()) {
        int ch = atoi(p.key().c_str());
        if (ch < 1 || ch > 16) return "an input or output number is wrong";
        (out ? x.out : x.in)[ch - 1] = (const char*)(p.value() | "");
      }
      uint16_t m = b[out ? "alarm_out" : "alarm_in"] | 0;
      (out ? x.alarmOut : x.alarmIn) = m;
    }
    for (JsonObjectConst v : b["readings"].as<JsonArrayConst>()) {
      SiteReading s;
      s.ch = v["ch"] | 0;
      s.name = (const char*)(v["name"] | "");
      s.unit = (const char*)(v["unit"] | "");
      if (x.readings.size() < 8) x.readings.push_back(s);
    }
    n.boards.push_back(x);
  }
  return nullptr;
}
static void namesLoad() {
  File f = LittleFS.open(NAMES_F, "r");
  if (!f) return;
  JsonDocument d;
  if (deserializeJson(d, f)) return;
  SiteNames n;
  if (namesFrom(d.as<JsonObjectConst>(), n)) return;
  view.setNames(n);
  setenv("TZ", n.tz.c_str(), 1);
  tzset();
}

// ---------- the board's side ----------
void gwBegin(uint32_t node, uint8_t why, bool (*mount)(), uint32_t (*localClock)()) {
  lock_ = xSemaphoreCreateRecursiveMutex();
  node_ = node;
  localClock_ = localClock;
  stored = mount();
  gp.begin("ratgw", false);
  setenv("TZ", "UTC0", 1);
  tzset();
  if (stored) {
    siteLog.begin(&files);
    namesLoad();
  }
  view.begin(&siteLog);
  host = gp.getString("host", "ratgw");
  if (gp.getBytesLength("salt") == 16) gp.getBytes("salt", salt_, 16);
  uint8_t k[32];
  if (gp.getBytesLength("k") == 32) {
    gp.getBytes("k", k, 32);
    login_.setKey(k);
    memset(k, 0, 32);
    pageOn = gp.getBool("page", false);
  }
  view.started(why, millis(), utcNow());
  ethStart();
  askBegin(node);
  linkBegin();
  begun = true;
}
void gwPoll(uint32_t now) {
  if (!begun) return;
  static uint32_t at = 0;
  static bool sntp = false;
  if (now - at < 200) return;
  at = now;
  bool up = ethUp;
  if (haveIp && !sntp) {
    sntp = true;
    String tz = view.names().tz.c_str();
    configTzTime(tz.c_str(), "pool.ntp.org", "time.google.com");
  }
  if (haveIp && pageOn && !httpd) pageStart();
  if (httpd && !pageOn) pageStop();
  Lock l;
  uint32_t utc = utcNow();
  if (now > 10000 || up) view.net(up, now, utc);
  view.poll(now, utc);
  siteLog.poll(now, utc);
  linkPoll(now);
}
void gwOnBeat(uint32_t from, const Message& m, uint32_t now) {
  if (!begun) return;
  Lock l;
  uint32_t utc = utcNow();
  view.beat(from, m.inputs, m.uptime, m.start, now, utc);
  if (m.flags3 & HB3_OUTPUTS) view.outputs(from, m.outputs, now, utc);
}
void gwOnEvent(uint32_t from, const Message& m, uint32_t now) {
  if (!begun || (m.flags & EV_DRY)) return;
  Lock l;
  view.input(from, m.channel, m.value != 0, m.inputs, now, utcNow());
}
void gwOnHealth(uint32_t from, const Message& m, uint32_t now) {
  if (!begun) return;
  Lock l;
  view.health(from, m.temp, m.heapKb, now, utcNow());
}
void gwOnValues(uint32_t from, const Message& m, uint32_t now) {
  if (!begun) return;
  Lock l;
  for (int i = 0; i < m.nVal; i++) view.value(from, m.valCh[i], m.val[i], now);
}
void gwOnSite(uint32_t from, const Message& m, uint32_t now) {
  if (!begun) return;
  Lock l;
  uint32_t utc = utcNow();
  if (m.value == SITE_BOARDS) {
    for (size_t at = 0; at + SITE_ENTRY <= m.otaN; at += SITE_ENTRY) {
      SiteEntry e;
      siteEntryGet(m.otaData + at, e);
      if (e.node != node_) view.report(from, e, now, utc);
    }
  } else if (m.value == SITE_VALUES && m.otaN >= 4) {
    uint32_t n = 0;
    for (int i = 0; i < 4; i++) n |= (uint32_t)m.otaData[i] << (8 * i);
    for (size_t at = 4; at + 5 <= m.otaN; at += 5) {
      uint32_t v = 0;
      for (int i = 0; i < 4; i++) v |= (uint32_t)m.otaData[at + 1 + i] << (8 * i);
      view.value(n, m.otaData[at], (int32_t)v, now);
    }
  }
}
void gwOnLeft(uint32_t node) {
  if (!begun) return;
  Lock l;
  view.left(node);
}
void gwWipe() {
  if (!begun) return;
  pageStop();
  Lock l;
  uint32_t ids[SiteLog::MAX_SEGS + 8];
  int n = files.list(ids, SiteLog::MAX_SEGS + 8);
  for (int i = 0; i < n; i++) files.remove(ids[i]);
  LittleFS.remove(NAMES_F);
  linkWipe();
  askWipe();
  gp.clear();
}

const char* gwCmd(JsonDocument& q, JsonDocument& r) {
  if (!begun) return "the gateway hasn't started yet: restart the board";
  const char* cmd = q["cmd"] | "";
  uint32_t now = millis();
  if (!strcmp(cmd, "gw_names")) {
    if (!stored) return "this board couldn't open its storage";
    if (q["boards"].isNull()) {  // what's saved
      File f = LittleFS.open(NAMES_F, "r");
      if (f) deserializeJson(r["names"], f);
      return nullptr;
    }
    SiteNames n;
    if (const char* e = namesFrom(q.as<JsonObjectConst>(), n)) return e;
    q.remove("cmd");
    q.remove("auth");
    File f = LittleFS.open(NAMES_F, "w");
    if (!f || !serializeJson(q, f)) return "couldn't save the names";
    f.close();
    Lock l;
    view.setNames(n);
    setenv("TZ", n.tz.c_str(), 1);
    tzset();
    Rec x;
    x.kind = REC_SETUP;
    x.t = utcNow();
    siteLog.add(x, now, true);
    return nullptr;
  }
  if (!strcmp(cmd, "gw_control")) return askCmd(q, r);
  if (!strcmp(cmd, "gw_page")) {  // the app works the key out from the password: the password itself never comes here
    Lock l;
    if (!q["host"].isNull()) {
      String h = q["host"] | "";
      if (!h.length() || h.length() > 24 || h[0] == '-') return "the address must be 1 to 24 letters, digits or dashes";
      for (char c : h)
        if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')) return "the address must be 1 to 24 letters, digits or dashes";
      if (h != host) {
        host = h;
        gp.putString("host", host);
        if (httpd) {
          MDNS.end();
          if (MDNS.begin(host.c_str())) MDNS.addService("http", "tcp", 80);
        }
      }
    }
    if (!q["k"].isNull()) {
      uint8_t k[32], s[16];
      if (!unhexN(q["k"] | "", k, 32) || !unhexN(q["salt"] | "", s, 16)) return "the password didn't arrive properly";
      memcpy(salt_, s, 16);
      gp.putBytes("salt", salt_, 16);
      gp.putBytes("k", k, 32);
      login_.setKey(k);
      memset(k, 0, 32);
    }
    if (!q["on"].isNull()) {
      bool on = q["on"] | false;
      if (on && !login_.hasKey()) return "set a password first";
      pageOn = on;
      gp.putBool("page", on);
    }
  } else if (!strcmp(cmd, "gw_dest")) {
    if (const char* e = linkCmd(q, r)) return e;
  } else if (strcmp(cmd, "gw")) {
    return "unknown command";
  }
  Lock l;
  r["cable"] = (bool)ethUp;
  r["ip"] = ipText();
  if (ethFault) r["fault"] = ethFault;
  r["clock"] = clockFromNet() ? "internet" : utcNow() ? "group" : "none";
  JsonObject p = r["page"].to<JsonObject>();
  p["on"] = pageOn;
  p["password"] = login_.hasKey();
  p["host"] = host;
  p["iter"] = GW_ITER;
  JsonObject g = r["log"].to<JsonObject>();
  g["ok"] = stored && !siteLog.lostRecords();
  uint32_t first = siteLog.first();
  g["records"] = first ? siteLog.last() - first + 1 : 0;
  Rec x;
  if (first && siteLog.read(first, &x, 1) == 1 && x.t && utcNow() > x.t) g["days"] = (utcNow() - x.t) / 86400;
  linkJson(r.as<JsonObject>());
  r["site"] = view.names().site;
  r["named"] = (int)view.names().boards.size();
  r["headline"] = view.headline();
  JsonArray a = r["boards"].to<JsonArray>();
  for (int i = 0; i < view.count(); i++) {
    const SiteView::Live& b = view.at(i);
    JsonObject o = a.add<JsonObject>();
    char id[9];
    snprintf(id, sizeof id, "%08x", (unsigned)b.node);
    o["node"] = id;
    o["name"] = view.boardName(b.node);
    o["up"] = b.up;
    o["heard_s"] = (now - b.heardAt) / 1000;
    if (!b.via) o["tx"] = true;
  }
  return nullptr;
}

bool gwCtlOut(Message& m, uint32_t now) { return begun && askOut(m, now); }
void gwOnCtl(uint32_t from, const Message& m, uint32_t now) {
  if (begun) askOn(from, m, now);
}

#endif
