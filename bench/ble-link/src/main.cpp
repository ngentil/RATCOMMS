// Ratcomms item 30 TEST BUILD: is Bluetooth 5 long range (Coded PHY) good enough to carry Ratcomms frames between
// two boards? Flash the same image on two ESP32-S3 boards. Both always listen. Press BOOT on one (or type "ping"):
// it sends a real sealed Ratcomms frame once a second by extended advertising on Coded PHY, the other answers each
// one the same way, and the first board times the round trip. Every 10 seconds it prints the results over USB:
// answered, share lost, round trip (fastest / average / slowest) and the weakest signal each way. Press BOOT on
// the other board to test the other way round.
//
// Not the Ratcomms firmware: no setup, no outputs, no phone Bluetooth, no Wi-Fi, and nothing is saved. The key is a
// fixed test key, so these frames are for the bench only. Put the normal firmware back with the app or the laptop
// flasher afterwards (bench/ble-link/README.md).
#include <Arduino.h>
#include <NimBLEDevice.h>
#include <esp_mac.h>
#include "btlink.h"
#include "packet.h"

#ifndef RC_LED_PIN
#define RC_LED_PIN 48
#endif

static const uint8_t TEST_GROUP[4] = {'B', 'T', '0', '1'};
static uint8_t testKey[32];
static uint32_t me = 0;
static uint64_t counter = 1;

// Settings, changed over USB.
static uint32_t periodMs = 1000;
static size_t padTo = ratcomms::MAX_PAYLOAD;  // biggest frame (250 bytes) unless "size" says otherwise
static int copies = 3;                        // advertising events per frame
static int powerDbm = 9;
static uint32_t timeoutMs = 3000;

static bool pinging = false;
static uint16_t seq = 0;
static uint32_t nextPing = 0, nextReport = 0, startedAt = 0;
static btlink::Stats st;
static btlink::Waiting waiting;
static btlink::Joiner joiner;   // only used from the Bluetooth host task
static uint32_t heardAdverts = 0, heardOurs = 0, badFrames = 0, sendFails = 0, pingsAnswered = 0;
static int8_t weakestPing = 0;  // as the answering board: weakest ping heard

struct Rx {
  uint16_t len;
  int8_t rssi;
  uint8_t data[btlink::Joiner::CAP];
};
static QueueHandle_t rxq;

// ---------- the radio ----------
static int onScan(struct ble_gap_event* e, void*) {
  if (e->type == BLE_GAP_EVENT_DISC_COMPLETE) return 0;  // restarted from loop()
  if (e->type != BLE_GAP_EVENT_EXT_DISC) return 0;
  const ble_gap_ext_disc_desc& d = e->ext_disc;
  if (d.props & BLE_HCI_ADV_LEGACY_MASK) return 0;  // phones and beacons: not ours
  heardAdverts++;
  const uint8_t* out;
  size_t n;
  if (!joiner.add(d.addr.val, d.sid, d.data_status, d.data, d.length_data, millis(), out, n)) return 0;
  size_t fl;
  if (!btlink::unwrapAd(out, n, fl)) return 0;
  static Rx r;  // the host task only: off its stack
  r.len = (uint16_t)n;
  r.rssi = d.rssi;
  memcpy(r.data, out, n);
  xQueueSend(rxq, &r, 0);
  return 0;
}

static int onAdv(struct ble_gap_event*, void*) { return 0; }

static bool scanning = false;
static void startScan() {
  ble_gap_ext_disc_params coded = {};
  coded.itvl = 0x50;    // 50 ms
  coded.window = 0x50;  // ...all of it: always listening
  coded.passive = 1;
  int rc = ble_gap_ext_disc(BLE_OWN_ADDR_PUBLIC, 0, 0, 0, 0, 0, nullptr, &coded, onScan, nullptr);
  scanning = rc == 0 || rc == BLE_HS_EALREADY;
  if (!scanning) Serial.printf("# couldn't start listening on Coded PHY (error %d)\n", rc);
}

static bool configureAdv() {
  ble_gap_ext_adv_params p = {};
  p.legacy_pdu = 0;
  p.connectable = 0;
  p.scannable = 0;
  p.primary_phy = BLE_HCI_LE_PHY_CODED;
  p.secondary_phy = BLE_HCI_LE_PHY_CODED;
  p.itvl_min = 32;  // 20 ms (0.625 ms units): the copies go out close together
  p.itvl_max = 32;
  p.channel_map = 0x07;
  p.own_addr_type = BLE_OWN_ADDR_PUBLIC;
  p.tx_power = 127;  // no preference: the power level set below
  p.sid = 1;
  int8_t sel = 0;
  int rc = ble_gap_ext_adv_configure(0, &p, &sel, onAdv, nullptr);
  if (rc) Serial.printf("# couldn't set up extended advertising on Coded PHY (error %d)\n", rc);
  return rc == 0;
}

static bool sendMsg(const btlink::Msg& m) {
  uint8_t pt[ratcomms::MAX_PAYLOAD];
  size_t pl = btlink::encodeMsg(m, pt, sizeof pt, padTo);
  ratcomms::Header h;
  memcpy(h.group, TEST_GROUP, 4);
  h.sender = me;
  h.counter = counter++;
  uint8_t frame[ratcomms::MAX_FRAME];
  size_t fl = ratcomms::seal(testKey, h, pt, pl, frame, sizeof frame);
  uint8_t ad[300];
  size_t al = btlink::wrapAd(frame, fl, ad, sizeof ad);
  if (!fl || !al) return false;
  ble_gap_ext_adv_stop(0);
  os_mbuf* buf = os_msys_get_pkthdr(al, 0);
  if (!buf) return false;
  if (os_mbuf_append(buf, ad, al)) {
    os_mbuf_free_chain(buf);
    return false;
  }
  int rc = ble_gap_ext_adv_set_data(0, buf);  // takes the buffer
  if (rc == 0) rc = ble_gap_ext_adv_start(0, 0, copies);
  if (rc) {
    sendFails++;
    Serial.printf("# send failed (error %d)\n", rc);
  }
  return rc == 0;
}

// ---------- the light: green = answered, red = lost, blue = answered a ping, dim = listening ----------
static uint32_t flashUntil = 0;
static uint8_t flash[3];
static void led(uint8_t r, uint8_t g, uint8_t b) { neopixelWrite(RC_LED_PIN, r, g, b); }
static void blink(uint8_t r, uint8_t g, uint8_t b) {
  flash[0] = r; flash[1] = g; flash[2] = b;
  flashUntil = millis() + 80;
}
static void lightPoll(uint32_t now) {
  if ((int32_t)(flashUntil - now) > 0) return led(flash[0], flash[1], flash[2]);
  bool hb = (now % 2000) < 60;
  led(0, 0, hb ? (pinging ? 0 : 12) : 0);
  if (pinging && hb) led(10, 10, 10);
}

// ---------- results ----------
static void report(bool final) {
  uint32_t now = millis();
  Serial.printf("\n%s after %lu s: sent %lu, answered %lu, lost %lu (%lu.%lu%%), late %lu\n", final ? "RESULT" : "So far",
                (unsigned long)((now - startedAt) / 1000), (unsigned long)st.sent, (unsigned long)st.answered, (unsigned long)st.lost,
                (unsigned long)(st.lostPermille() / 10), (unsigned long)(st.lostPermille() % 10), (unsigned long)st.late);
  if (st.answered)
    Serial.printf("  round trip: %lu / %lu / %lu ms (fastest / average / slowest), one way is about half\n",
                  (unsigned long)st.minMs, (unsigned long)st.avgMs(), (unsigned long)st.maxMs);
  Serial.printf("  weakest signal: answers heard here %d dBm, pings heard there %d dBm\n", st.weakestHere, st.weakestThere);
  Serial.printf("  frame %u bytes, %d copies, every %lu ms, %d dBm. Adverts heard %lu (ours %lu), bad frames %lu, send failures %lu\n",
                (unsigned)(padTo + ratcomms::HEADER_LEN + ratcomms::TAG_LEN), copies, (unsigned long)periodMs, powerDbm,
                (unsigned long)heardAdverts, (unsigned long)heardOurs, (unsigned long)badFrames, (unsigned long)sendFails);
}

static void startPinging(bool on) {
  if (on == pinging) return;
  pinging = on;
  if (on) {
    st = btlink::Stats();
    waiting = btlink::Waiting();
    startedAt = millis();
    nextPing = startedAt;
    nextReport = startedAt + 10000;
    Serial.println("# pinging: this board sends, the other answers. Press BOOT or type stop to finish.");
  } else {
    report(true);
  }
}

static void help() {
  Serial.println("# commands: ping | stop | stats | size <payload bytes 14-" + String(ratcomms::MAX_PAYLOAD) +
                 "> | period <ms 100-10000> | copies <1-5> | power <dBm 3-18> | timeout <ms 500-10000>");
}

static void setPower(int dbm) {
  static const struct { int dbm; esp_power_level_t lvl; } L[] = {{3, ESP_PWR_LVL_P3}, {6, ESP_PWR_LVL_P6}, {9, ESP_PWR_LVL_P9},
                                                                 {12, ESP_PWR_LVL_P12}, {15, ESP_PWR_LVL_P15}, {18, ESP_PWR_LVL_P18}};
  for (auto& x : L)
    if (dbm <= x.dbm) {
      NimBLEDevice::setPower(x.lvl);
      powerDbm = x.dbm;
      return;
    }
  NimBLEDevice::setPower(ESP_PWR_LVL_P18);
  powerDbm = 18;
}

static void command(String s) {
  s.trim();
  int sp = s.indexOf(' ');
  String c = sp < 0 ? s : s.substring(0, sp);
  long v = sp < 0 ? -1 : s.substring(sp + 1).toInt();
  if (c == "ping") startPinging(true);
  else if (c == "stop") startPinging(false);
  else if (c == "stats") report(false);
  else if (c == "size" && v >= (long)btlink::MSG_LEN && v <= (long)ratcomms::MAX_PAYLOAD) padTo = v;
  else if (c == "period" && v >= 100 && v <= 10000) periodMs = v;
  else if (c == "copies" && v >= 1 && v <= 5) copies = v;
  else if (c == "power" && v >= 3 && v <= 18) setPower(v);
  else if (c == "timeout" && v >= 500 && v <= 10000) timeoutMs = v;
  else return help();
  Serial.println("# ok");
}

// ---------- main ----------
void setup() {
  Serial.begin(115200);
  pinMode(0, INPUT_PULLUP);
  memset(testKey, 0x5A, sizeof testKey);  // a fixed test key: these frames are for the bench only
  uint8_t mac[6];
  esp_read_mac(mac, ESP_MAC_WIFI_STA);
  me = ((uint32_t)mac[2] << 24) | ((uint32_t)mac[3] << 16) | ((uint32_t)mac[4] << 8) | mac[5];
  rxq = xQueueCreate(8, sizeof(Rx));
  NimBLEDevice::init("");
  setPower(powerDbm);
  bool ok = configureAdv();
  startScan();
  delay(1500);  // give the USB port time to be opened
  Serial.printf("\n# Ratcomms Bluetooth link TEST BUILD (item 30), board %08lx. Coded PHY, extended advertising, %s\n",
                (unsigned long)me, ok && scanning ? "ready" : "NOT READY: see above");
  help();
}

void loop() {
  uint32_t now = millis();
  static String line;
  while (Serial.available()) {
    char ch = Serial.read();
    if (ch == '\n' || ch == '\r') {
      if (line.length()) command(line);
      line = "";
    } else if (line.length() < 64) {
      line += ch;
    }
  }
  static bool was = true;
  static uint32_t pressedAt = 0;
  bool up = digitalRead(0);
  if (!up && was) pressedAt = now;
  if (up && !was && now - pressedAt > 30) startPinging(!pinging);  // BOOT: start or stop
  was = up;

  if (!ble_gap_disc_active()) startScan();  // keep listening

  static Rx r;
  while (xQueueReceive(rxq, &r, 0) == pdTRUE) {
    size_t fl;
    const uint8_t* f = btlink::unwrapAd(r.data, r.len, fl);
    ratcomms::Header h;
    uint8_t pt[ratcomms::MAX_PAYLOAD];
    int n = f ? ratcomms::open(testKey, TEST_GROUP, f, fl, h, pt, sizeof pt) : -1;
    btlink::Msg m;
    if (n < 0 || !btlink::decodeMsg(pt, n, m)) {
      badFrames++;
      continue;
    }
    if (m.from == me) continue;
    heardOurs++;
    if (m.kind == btlink::KIND_PING) {
      static uint32_t lastFrom = 0;
      static uint16_t lastSeq = 0;
      if (m.from == lastFrom && m.seq == lastSeq) continue;  // another copy of a ping already answered
      lastFrom = m.from;
      lastSeq = m.seq;
      if (!weakestPing || r.rssi < weakestPing) weakestPing = r.rssi;
      btlink::Msg a;
      a.kind = btlink::KIND_PONG;
      a.seq = m.seq;
      a.from = me;
      a.sentMs = m.sentMs;
      a.heard = r.rssi;
      sendMsg(a);
      pingsAnswered++;
      blink(0, 0, 40);
      if (pingsAnswered % 10 == 1)
        Serial.printf("# answering %08lx: %lu pings so far, this one at %d dBm, weakest %d dBm\n", (unsigned long)m.from,
                      (unsigned long)pingsAnswered, r.rssi, weakestPing);
    } else if (pinging) {
      uint32_t rtt;
      if (waiting.pong(m.seq, now, rtt)) {
        st.answer(rtt, r.rssi, m.heard);
        blink(0, 40, 0);
      } else {
        st.late++;  // a copy we already counted, or one that came after we gave up
      }
    }
  }

  if (pinging) {
    if ((int32_t)(now - nextPing) >= 0) {
      nextPing += periodMs;
      if ((int32_t)(now - nextPing) > 0) nextPing = now + periodMs;  // fell behind: don't burst
      btlink::Msg p;
      p.kind = btlink::KIND_PING;
      p.seq = ++seq;
      p.from = me;
      p.sentMs = now;
      if (sendMsg(p)) {
        waiting.sent(p.seq, now);
        st.sent++;
      }
    }
    int lost = waiting.expire(now, timeoutMs);
    if (lost) {
      st.lost += lost;
      blink(40, 0, 0);
    }
    if ((int32_t)(now - nextReport) >= 0) {
      nextReport += 10000;
      report(false);
    }
  }
  lightPoll(now);
  delay(1);
}
