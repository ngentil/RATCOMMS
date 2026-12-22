// Ratcomms firmware: one firmware for every board; the role comes from config.
//
// A node has inputs (buttons, contacts) and outputs (relays, LEDs). Inputs broadcast
// encrypted events to the group over ESP-NOW; each node's wiring map says which other
// node's input drives which of its own outputs. Configured over USB by the Ratcomms
// app with one-line JSON commands (see README.md).
#include <Arduino.h>
#include <string>
#include <vector>
#include <ArduinoJson.h>
#include <LittleFS.h>
#include <Preferences.h>
#include <SPI.h>
#include <RadioLib.h>  // every build (0.36.0): a board profile can give any board LoRa pins
#include <Wire.h>
#include <WiFi.h>
#include <esp_mac.h>
#include <esp_now.h>
#include <esp_wifi.h>
#include <esp_random.h>
#include <esp_ota_ops.h>
#include <esp_core_dump.h>
#include <mbedtls/base64.h>
#include <mbedtls/sha256.h>
#include <driver/gpio.h>
#include <mbedtls/md.h>
#include <NimBLEDevice.h>
#include "combo.h"
#include "acks.h"
#include "gateway.h"
#include "blechal.h"
#include "bleair.h"
#include "bootpin.h"
#include "chanscan.h"
#include "pairs.h"
#include "claim.h"
#include "links.h"
#include "longtest.h"
#include "missing.h"
#include "packet.h"
#include "partners.h"
#include "ranging.h"
#include "radio.h"
#include "router.h"
#include "outlog.h"
#include "relaysend.h"
#include "pipe.h"
#include "timekeep.h"
#include "radiooff.h"
#include "btlink.h"
#include "wiegand.h"

// The loop task's stack (8 KB by default) is tight with JSON configs and setup sessions: give it room.
SET_LOOP_TASK_STACK_SIZE(16 * 1024);

#ifndef RC_BOARD
#define RC_BOARD "generic-esp32s3"
#endif
#ifndef RC_ANALOG_IN
#define RC_ANALOG_IN ""
#endif
#ifndef RC_FORBIDDEN_PINS
#define RC_FORBIDDEN_PINS ""
#endif

static const char* FW_VERSION = "0.49.1";
static const int MAX_CARDS = 200, MAX_CODES = 20;
static const uint32_t BLE_WINDOW_MS = 10 * 60 * 1000;  // Bluetooth service mode after power-up
static const uint32_t CLAIM_PRESS_MS = 2 * 60 * 1000;  // time to press BOOT after a phone says hello
#ifndef RC_BLE_TAG
#define RC_BLE_TAG "S3"  // board tag in the Bluetooth name (RAT-<tag>-xxxxxx-<role>)
#endif
#ifndef RC_CLAIM_BUTTON
#define RC_CLAIM_BUTTON 0  // the BOOT button on almost every ESP32-S3 board
#endif
static const int MAX_IN = 16;
static const int MAX_OUT = 16;
static const uint32_t HEARTBEAT_MS = 5000;
static const uint32_t TIMEOUT_MS = 15000;
static const uint32_t LORA_HEARTBEAT_MS = 60000;   // LoRa is slow and shared: report once a minute
static const uint32_t LORA_TIMEOUT_MS = 200000;    // a LoRa source is "gone" after ~3 missed heartbeats
static const uint32_t FAST_BEAT_MS = 200;    // while a "fast" input is held, tell everyone this often
static const uint32_t FAST_CUT_MS = 800;     // a "fast" output stops after this long without hearing that
static const uint32_t CABLE_BEAT_MS = 50;    // ...but over a cable a held hold-to-run input repeats this often...
static const uint32_t CABLE_CUT_MS = 200;    // ...so a starter on a cable stops within this of losing its TX
static const uint32_t CRANK_MAX_MS = 10000;  // vehicle starter: longest crank before it needs a fresh press
static const uint32_t PRIO_BEAT_MS = 50;     // a priority input (brake) repeats this often while held...
static const uint32_t PRIO_TAIL_MS = 1000;   // ...and for this long after it's let go
static const uint32_t PRIO_PRESS_MS = 8;     // ...and counts as pressed after this, not the usual debounce
static const uint32_t WATCH_BEAT_MS = 250;   // checking in fast: the app is watching, or a long test is running
static const uint32_t DEBOUNCE_MS = 30;      // per input: "deb" (10 ms to 2 s)
static const uint64_t COUNTER_BLOCK = 1024;  // counters reserved in flash per write
// Link drivers (0.36.0): the timings now come from links.h. They must stay exactly these numbers.
static_assert(ratcomms::LINK_CAPS[ratcomms::LINK_ESPNOW].beatMs == HEARTBEAT_MS, "check-in gap changed");
static_assert(ratcomms::LINK_CAPS[ratcomms::LINK_WIRED].beatMs == HEARTBEAT_MS, "check-in gap changed");
static_assert(ratcomms::LINK_CAPS[ratcomms::LINK_ESPNOW].timeoutMs == TIMEOUT_MS, "timeout changed");
static_assert(ratcomms::LINK_CAPS[ratcomms::LINK_WIRED].timeoutMs == TIMEOUT_MS, "timeout changed");
static_assert(ratcomms::LINK_CAPS[ratcomms::LINK_LORA].beatMs == LORA_HEARTBEAT_MS, "LoRa check-in gap changed");
static_assert(ratcomms::LINK_CAPS[ratcomms::LINK_LORA].timeoutMs == LORA_TIMEOUT_MS, "LoRa timeout changed");
static_assert(ratcomms::LINK_CAPS[ratcomms::LINK_ESPNOW].cutMs == FAST_CUT_MS, "starter cut-off changed");
static_assert(ratcomms::LINK_CAPS[ratcomms::LINK_WIRED].cutMs == CABLE_CUT_MS, "cable starter cut-off changed");
static_assert(ratcomms::LINK_CAPS[ratcomms::LINK_ESPNOW].heldBeatMs == FAST_BEAT_MS, "held input repeat changed");
static_assert(ratcomms::LINK_CAPS[ratcomms::LINK_WIRED].heldBeatMs == CABLE_BEAT_MS, "cable held input repeat changed");
static_assert(PRIO_BEAT_MS == 50 && PRIO_TAIL_MS == 1000 && PRIO_PRESS_MS == 8, "brake timings changed");

// Sensor readings (0.36.0): voltage or 4-20 mA on an analogue pin, scaled to real units and sent in MSG_VALUE.
struct AnalogCfg {
  uint8_t ch = 0;           // value channel, 17-48
  uint8_t pin = 0;          // an ADC1 pin (GPIO 1-10 on the ESP32-S3)
  String name;
  String kind = "volt";     // volt | ma: only words for the app; the scaling below does the work
  String unit = "V";        // what the value is in, for the app (V, mA, %, bar...)
  // Two calibration points: millivolts at the pin -> value in hundredths of its unit.
  int32_t mv0 = 0, v0 = 0, mv1 = 3300, v1 = 330;
  int32_t step = 100;       // send again when it moves this much (hundredths)
};
static const int MAX_ANALOG = 8;

struct InputCfg {
  uint8_t ch, pin;
  bool activeLow;
  uint8_t pull;  // 0 none, 1 up, 2 down
  String name;
  bool fast = false;  // hold-to-run: repeat it quickly while held, so a lost link is noticed at once
  bool prio = false;  // brake: sent before anything else, and repeated even faster while held
  uint16_t deb = DEBOUNCE_MS;  // switch bounce: changes shorter than this are ignored
};
struct OutputCfg {
  uint8_t ch, pin;
  bool activeLow;
  String name;
  bool failSecure = false;  // link lost: relay stays as it was (else it lets go)
  bool relayNc = false;     // wired to the relay's normally closed contact: on = relay let go
  bool fast = false;        // stop within a second of losing the sender
  bool fresh = false;       // starter: after that, or a restart, it needs a fresh press
  uint32_t tailMs = 0;      // keep running this long after its inputs stop
  uint32_t flashMs = 0;     // flashes (half period) while a pulse or its run-on keeps it going
  uint8_t opp = 0;          // the opposite output: both wanted at once = both off
  uint32_t maxMs = 0;       // starter: longest crank
  uint32_t runSrc = 0;      // starter: engine running signal (runIn 0 = none)
  uint8_t runIn = 0;
  bool runWant = true;
};

// A partner this board shares its own key with (separate keys, 0.28.0).
struct PeerCfg {
  uint32_t node = 0;
  uint8_t key[32] = {};
  bool hasKey = false;  // false: worked out from this board's master
  uint16_t ch = 0;      // our inputs it acts on
};

struct Config {
  String name;
  String role;  // TX / RX / TRX / RW: shown at the end of the Bluetooth name
  String job;   // the app's job type (car, gate, pump...): only said back, never acted on
  bool hasGroup = false;
  uint8_t group[4] = {};
  uint8_t key[32] = {};
  bool hasOld = false;       // key is the old shared group key: only until every partner has its own key
  bool hasMaster = false;    // master: works out the key for any partner the app sets up later
  uint8_t master[32] = {};
  bool hasBle = false;       // this board's own Bluetooth key (else the old group key)
  uint8_t ble[32] = {};
  PeerCfg peers[ratcomms::PairTable::MAX];
  int nPeers = 0;
  uint32_t asNode = 0;       // took over a dead board's identity (0 = its own)
  int ledPin = -1;
  String ledType = "none";  // none | plain | rgb
  bool ledActiveLow = false;
  uint8_t channel = 1;  // Wi-Fi channel used by ESP-NOW
  bool encrypt = true;  // false = plain frames (testing / non-security jobs only)
  String link = "espnow";    // radio: espnow | lora | both | none (wired only)
  int wiredTx = -1, wiredRx = -1;  // wired link (UART, 3.3 V; RS232 through a MAX3232): -1 = off
  bool wiredOne = false;           // single-wire link: tx == rx, one pin, half duplex (bench use)
  uint32_t wiredBaud = 115200;
  float loraFreq = 917.0;    // MHz
  int8_t loraPower = 14;     // dBm
  uint8_t loraSf = 9;        // spreading factor 7-12
  InputCfg in[MAX_IN];
  int nIn = 0;
  OutputCfg out[MAX_OUT];
  int nOut = 0;
  ratcomms::MapEntry map[ratcomms::Router::MAX_MAPS];
  int nMap = 0;
  // Wiegand reader input: an allowed card or PIN turns virtual input channel wgCh on for wgMs.
  int wgD0 = -1, wgD1 = -1;
  uint8_t wgCh = 0;
  uint32_t wgMs = 1000;
  String codes[MAX_CODES];
  int nCodes = 0;
  bool pairLock = false;     // pairing lock: Bluetooth only opens after the pairing sequence (else 10 min after power-up)
  uint8_t ghostOut[16] = {};  // Ghost Start: these output channels stay off until the ghost sequence is done
  int nGhost = 0;
  uint32_t ghostMs = 60000;   // how long the sequence unlocks them for
  uint8_t ghostIn[16] = {};   // Ghost Start on a TX: these inputs aren't sent until the ghost sequence is done
  int nGhostIn = 0;
  ratcomms::Arm arm;         // alarm: the arm switch and its delays (in = 0: none)
  ratcomms::Combo combo[4];  // switch sequences: 0 = Ghost Start, 1 = open pairing, 2 = clear phones, 3 = Interrupt Bluetooth comms (item 30)
  int16_t missingMin = -1;   // missing partner alert after this many minutes, 0 = off, -1 = the default (15; off on vehicles)
  bool lr = false;           // send ESP-NOW in the chip's long range mode (0.31.0). Every board hears both modes either way
  AnalogCfg an[MAX_ANALOG];  // sensor readings (0.36.0)
  int nAn = 0;
  // A switch sequence that switches outputs like any input (0.36.0): when it's done, virtual input seqCh is on
  // for seqMs and goes out like a real input. Kept as it is when a config leaves "seq_in" out.
  ratcomms::Combo seqIn;
  uint8_t seqCh = 0;
  uint32_t seqMs = 1000;
  // Bluetooth between boards (item 30): this board also sends and listens on the Bluetooth link. Phone Bluetooth is off
  // on it (USB, the safety net or the Interrupt Bluetooth comms sequence). Takes effect at the next power-up.
  bool bt = false;
  // Schedules (item 46): outputs on and off at set times by themselves. Kept as they are when a config leaves "sched" out.
  ratcomms::Sched sched[ratcomms::Router::MAX_SCHED];
  int nSched = 0;
};
static const int N_COMBO = 4;
static bool phonesPaired();  // a vehicle with paired rider phones (Ratwire Ride)
static const char* COMBO_NAMES[N_COMBO] = {"ghost", "pair", "reset", "btint"};

// What the board itself is (0.36.0): pins, light, LoRa and expanders. Starts from the build's own settings; a
// board profile saved on the board (picked on the app's firmware install page) goes on top. No profile: as before.
struct BoardProfile {
  String name;  // the profile's name, "" = none saved
  int ledPin = -1;
  String ledType = "none";
  bool ledLow = false;
  int loraNss = -1, loraSck = -1, loraMosi = -1, loraMiso = -1, loraRst = -1, loraBusy = -1, loraDio1 = -1;
  float loraTcxo = 0;
  int i2cSda = -1, i2cScl = -1;
  String expanders;  // "addr:bits,..."
  String forbidden = RC_FORBIDDEN_PINS;
  String bleTag = RC_BLE_TAG;
  int claimButton = RC_CLAIM_BUTTON;
  String idleHigh, pinLow;  // pins to park at power-up (other chips' selects, a backlight)
  // Item 47: the board's real analog inputs, "pin:name,..." (KinCony and carrier boards). Readings may use these
  // pins even where they're reserved for switches. Empty on bare boards, whose pins only safely read 0 to 3.3 V.
  String analogIn = RC_ANALOG_IN;
};
static BoardProfile bp;
static bool bpAnalog(int pin);

static Config cfg;
static Config blankConfig;           // an empty config to reset from (static: built in place, not on the stack)
static ratcomms::Combo blankCombo;
static ratcomms::ComboWatch comboWatch[4];
static uint32_t pairUntil = 0;  // phone pairing open until (0 = closed)
static Preferences prefs;
static ratcomms::Router router;
static ratcomms::TimeKeep timeKeep;    // the board's clock for time of day rules (0.36.0)
static ratcomms::TimeShare timeShare;  // who's been passed the time lately
static ratcomms::RadioOff radioOff;    // normal wireless or Bluetooth switched off for a time from the app (item 32)
static bool wifiDownNow = false;       // ...and normal wireless really is down right now
// LoRa settings for the whole group (item 32), riding on the whole-group change: what this board asked for, and
// what it was told to switch to (0 = leave it).
struct LoraSet {
  uint32_t khz = 0;
  uint8_t sf = 0;
  int8_t dbm = 0;
  bool any() const { return khz || sf || dbm; }
};
static LoraSet jobLora, waitLora;
// Bluetooth between boards (item 30): see the section further down.
static bool btAtBoot = false;           // "bt" as it was at power-up: what this power-up uses
static uint32_t pauseAfter = 0;         // the sequence was done: pause here once the RX boards have had time to answer
static const char* pauseWhy = "";
static void btFlush();
static int btAdvSetup();
static bool btReady = false;            // advertising instance set up and listening
static volatile bool btTxBusy = false;  // an advert is on air
static uint32_t btTxAt = 0;
static btlink::TxQueue btQ;
static btlink::Joiner btJoin;           // the Bluetooth host task only
static btlink::Gate btGate;
static uint32_t btTx = 0, btRx = 0, btBad = 0, btFails = 0;
struct BtRx {
  uint16_t len;
  int8_t rssi;
  uint8_t data[btlink::Joiner::CAP];
};
static QueueHandle_t btRxq = nullptr;
// Interrupt Bluetooth comms: who was asked and who answered (the app names a board that didn't).
static uint16_t btPauseSeq = 0;
static uint32_t btPauseAsked[ratcomms::Partners::MAX], btPauseAt = 0;
static bool btPauseGot[ratcomms::Partners::MAX];
static int btPauseN = 0;


static int32_t anVal[MAX_ANALOG] = {};   // latest reading of each, hundredths of its unit
static int32_t anSent[MAX_ANALOG] = {};  // ...and what the group was last told
static int32_t anMv[MAX_ANALOG] = {};    // ...and what the pin measured, mV (the app's Readings menu scales from it)
static bool anHave[MAX_ANALOG] = {};
static uint32_t anReadAt = 0, anSentAt = 0;
static ratcomms::ReplayGuard replay;
static ratcomms::AckTracker acks;   // our input events still waiting for "done" from a receiver
static ratcomms::LiveSet live;      // boards that answered this power-up's hello
static ratcomms::Partners partners; // when each board was last heard, and its dropouts
static ratcomms::MissingWatch missingWatch;  // partners that never came back (missing partner alert, 0.29.0)
static uint32_t missQuietUntil = 0;  // a link test or setup is under way: the missing partner light waits
static uint32_t linkMs = 0;         // power-up to the first partner we can trust (0 = none yet)
static uint32_t watchUntil = 0;     // checking in 4 times a second until (0 = normal)
static uint32_t bleUntil = BLE_WINDOW_MS;  // Bluetooth service mode open until (0 = closed)
static bool bleByApp = false;  // bleUntil was set by Keep open from the app: it opens past the pairing lock (0.34.1, Nathan 20 Dec 2026)
static bool bleShut = false;        // turned off from the app: stays off until the next power-up, or it's opened again
static uint32_t bootNonce = 0;      // random each power-up: an old recorded answer can't match it
static uint32_t helloAt = 0;
static uint32_t bleFails = 0, bleWaitUntil = 0;  // wrong Bluetooth signatures: wait longer each time
static uint32_t nodeId = 0;
static uint32_t macNode = 0;        // this board's own id (nodeId differs only after it took over a dead board's)
static ratcomms::PairTable pairs;   // separate keys: the partners this board shares its own key with
static ratcomms::SeqLock seqLock;   // replacing a dead board: wrong pairing sequence tries
static uint32_t swapUntil = 0;      // the pairing sequence was checked: a dead board can be replaced until then
static uint32_t pairDoneAt = 0;     // the pairing sequence was last done on this board's own switches
static uint8_t seqSalt[16];         // this board's salt for its own pairing sequence hash
static uint8_t seqMine[32];         // hash of this board's own pairing sequence (TX), when it has one
static bool seqHave = false;
static uint64_t txCounter = 0, txReserved = 0;
static uint16_t eventSeq = 0;
static bool inState[MAX_IN] = {};
static bool inRaw[MAX_IN] = {};
static bool inAllowed[MAX_IN] = {};  // Ghost Start: false = this press began while the input was locked, so it isn't sent
static uint32_t inChanged[MAX_IN] = {};
static uint32_t testUntil[ratcomms::Router::MAX_OUTPUTS + 1] = {};
static bool testOn[ratcomms::Router::MAX_OUTPUTS + 1] = {};
static int holdPinNo = -1;  // hold to test: this pin is the app's, not the router's (see holdPin)
static uint32_t lastHeartbeat = 0, activityUntil = 0;
static uint32_t phoneUntil = 0;   // a phone sent a command recently (LED: blue double blink)
static bool radioFault = false;   // a radio this board is set up to use failed to start (LED: red slow)
static bool espnowReady = false;
static uint32_t ghostUntil = 0;  // Ghost Start outputs unlocked until (0 = locked)

struct RxFrame {
  uint8_t len;
  uint8_t via;  // ratcomms::Via: the link it came in on
  uint8_t ch = 0;  // normal wireless: the channel the radio was on when it came in
  uint8_t mac[6] = {};  // normal wireless: whose radio it came from
  uint8_t data[ratcomms::MAX_FRAME];
};
static volatile uint8_t radioChan = 1;  // the channel the radio is on right now (its own, or another while finding its group)
static ratcomms::RadioJob radioJob;     // this board is moving the whole group (0.34.0)
static ratcomms::RadioWait radioWait;   // another board told this one to move, at a set moment
static ratcomms::ChannelSearch chanSearch;  // hears nobody of its group: looks on the other channels
static uint32_t testBlinkUntil = 0;  // a link test message arrived: quick white blink
static uint32_t findBlinkUntil = 0;  // "blink so I can find you" from the app: a fast strobe in the RX's own colour
static uint8_t findRgb[3] = {45, 45, 45};  // that colour (white when the app didn't say)
static uint32_t lightQuietUntil = 0;  // the app is setting up or testing this board's outputs: status light off until then

// "RRGGBB" from the app, toned down to the light's usual brightness. False (and white) if it isn't one.
static bool parseRgb(const char* s, uint8_t out[3]) {
  out[0] = out[1] = out[2] = 45;
  if (!s || strlen(s) != 6) return false;
  uint8_t v[3];
  for (int i = 0; i < 3; i++) {
    int x = 0;
    for (int k = 0; k < 2; k++) {
      char c = s[2 * i + k];
      int d = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
      if (d < 0) return false;
      x = x * 16 + d;
    }
    v[i] = (uint8_t)x;
  }
  for (int i = 0; i < 3; i++) out[i] = (uint8_t)(v[i] * 45 / 255);
  return true;
}
static uint16_t testMask = 0;        // inputs the link test switched on for real (outputs not kept off)
static uint32_t testMaskUntil = 0;   // ...cleared by itself after this, in case the phone goes away

// ---------- board stats (what the app's Board stats card shows) ----------
// Saved so the flash never wears out: once per power-up (restart history), and every 10 minutes (lifetime
// counters). Live uptime survives a crash restart in memory that keeps its contents (but not a power cut).
static const uint32_t RTC_MAGIC = 0x52435354;
RTC_NOINIT_ATTR static uint32_t rtcMagic, rtcUptime;
// What the board was doing just before it stopped (0.45.1), kept through a crash but not a power cut, so a crash report says more than an address.
struct Crumb {
  uint32_t magic, now, at, phoneAt;
  char what[24];
};
RTC_NOINIT_ATTR static Crumb crumb;
static const uint32_t CRUMB_MAGIC = 0x43524D42;
static void doing(const char* what) {
  crumb.at = millis();
  strlcpy(crumb.what, what, sizeof crumb.what);
}
struct Life {
  uint32_t boots = 0, lifeSec = 0, sent = 0, recv = 0, resent = 0, lost = 0, cfgSaves = 0, cfgAt = 0, bleConns = 0;
  float tmax = -100;
  uint32_t lastRunSec = 0;  // this run's length at the last save (used after a power cut)
};
struct Restart { uint8_t why; uint32_t runSec; };
static Life life, lifeBase;      // lifeBase: as loaded at power-up; life = base + this run
static Restart restarts[20];
static int nRestarts = 0;
static uint32_t statSent = 0, statRecv = 0, statBle = 0;  // this power-up
static uint32_t resetSent = 0, resetRecv = 0, resetAcks[4] = {};  // "reset counters" marks
static float tempNow = 0, tempMaxRun = -100;
static void sniffOn();
static void saveLife();
static uint32_t lifeNow();
static QueueHandle_t rxQueue;

// ---------- helpers ----------
static String hex(const uint8_t* b, size_t n) {
  static const char* d = "0123456789abcdef";
  String s;
  for (size_t i = 0; i < n; i++) {
    s += d[b[i] >> 4];
    s += d[b[i] & 15];
  }
  return s;
}
static bool unhex(const char* s, uint8_t* out, size_t n) {
  if (!s || strlen(s) != n * 2) return false;
  for (size_t i = 0; i < n; i++) {
    char buf[3] = {s[2 * i], s[2 * i + 1], 0};
    char* end;
    long v = strtol(buf, &end, 16);
    if (*end) return false;
    out[i] = (uint8_t)v;
  }
  return true;
}
static String idHex(uint32_t id) {
  uint8_t b[4] = {(uint8_t)(id >> 24), (uint8_t)(id >> 16), (uint8_t)(id >> 8), (uint8_t)id};
  return hex(b, 4);
}
static String* replySink = nullptr;  // set while answering a Bluetooth command
static Stream* usbPort = &Serial;    // the USB port the command being answered came in on
static void bleNextInto(JsonDocument& doc);
static void bootPinJson(JsonDocument& d);
static void reply(JsonDocument& doc) {
  bleNextInto(doc);
  if (replySink) {
    // serializeJson into a String replaces its contents, so build the line separately.
    String body;
    serializeJson(doc, body);
    *replySink += '@';
    *replySink += body;
    *replySink += '\n';
    return;
  }
  usbPort->print('@');
  serializeJson(doc, *usbPort);
  usbPort->println();
}
static void replyError(const String& msg) {
  JsonDocument d;
  d["ok"] = false;
  d["error"] = msg;
  reply(d);
}
static void logLine(const String& s) {
  Serial.print("# ");
  Serial.println(s);
}
static bool pinForbidden(int pin) {
  String list = String(",") + bp.forbidden + ",";
  return list.indexOf(String(",") + pin + ",") >= 0;
}

// ---------- pins: GPIO 0-48, or I2C expander pins 100+ ----------
// Expander pin = 100 + 16 * expander index + bit. Expanders (PCF8574 = 8 bits, PCF8575 = 16) are
// listed per board in RC_EXPANDERS as "addr:bits,...". PCF pins are quasi-bidirectional: an
// input bit is written 1 (weak pull-up) and read back; an output bit is driven low or let high.
struct Expander {
  uint8_t addr, bits;
  bool ok;
  uint16_t shadow, in;
};
static Expander expd[8];
static int nExp = 0;
static uint32_t expReadAt = 0;

static void expWrite(Expander& e) {
  Wire.beginTransmission(e.addr);
  Wire.write((uint8_t)(e.shadow & 0xFF));
  if (e.bits == 16) Wire.write((uint8_t)(e.shadow >> 8));
  e.ok = Wire.endTransmission() == 0;
}

static void expRead(Expander& e) {
  uint8_t n = e.bits / 8;
  if (Wire.requestFrom((int)e.addr, (int)n) != n) { e.ok = false; return; }
  uint16_t v = Wire.read();
  if (n == 2) v |= (uint16_t)Wire.read() << 8;
  e.in = v;
  e.ok = true;
}

static void ioBegin() {
  if (!bp.expanders.length() || bp.i2cSda < 0 || bp.i2cScl < 0) return;
  Wire.begin(bp.i2cSda, bp.i2cScl, 400000);
  String list = bp.expanders + ",";
  int from = 0;
  while (nExp < 8) {
    int c = list.indexOf(',', from);
    if (c < 0) break;
    String item = list.substring(from, c);
    from = c + 1;
    int colon = item.indexOf(':');
    if (colon < 0) continue;
    Expander& e = expd[nExp++];
    e.addr = (uint8_t)strtol(item.substring(0, colon).c_str(), nullptr, 0);
    e.bits = item.substring(colon + 1).toInt() == 16 ? 16 : 8;
    e.shadow = 0xFFFF;  // all high = inputs ready, outputs off on boards that switch on LOW
    e.in = 0xFFFF;
    expWrite(e);
    if (e.ok) expRead(e);
  }
}

static bool isExp(int pin) { return pin >= 100; }
static bool expPin(int pin, Expander*& e, int& bit) {
  int i = (pin - 100) / 16;
  bit = (pin - 100) % 16;
  if (pin < 100 || i >= nExp || bit >= expd[i].bits) return false;
  e = &expd[i];
  return true;
}

static bool ioExists(int pin) {
  if (isExp(pin)) {
    Expander* e;
    int b;
    return expPin(pin, e, b);
  }
  return pin >= 0 && pin <= 48 && !(pin >= 22 && pin <= 25);
}

static void ioOutput(int pin, bool high) {
  if (!isExp(pin)) {
    digitalWrite(pin, high ? HIGH : LOW);
    return;
  }
  Expander* e;
  int b;
  if (!expPin(pin, e, b)) return;
  uint16_t s = high ? (e->shadow | (1u << b)) : (e->shadow & ~(1u << b));
  if (s != e->shadow) {
    e->shadow = s;
    expWrite(*e);
  }
}

static void ioModeOut(int pin, bool high) {
  if (!isExp(pin)) pinMode(pin, OUTPUT);
  ioOutput(pin, high);
}

static void ioModeIn(int pin, int pull) {
  if (!isExp(pin)) {
    pinMode(pin, pull == 1 ? INPUT_PULLUP : pull == 2 ? INPUT_PULLDOWN : INPUT);
    return;
  }
  ioOutput(pin, true);  // a PCF input is a bit left high
}

static bool ioRead(int pin) {
  if (!isExp(pin)) return digitalRead(pin) == HIGH;
  Expander* e;
  int b;
  if (!expPin(pin, e, b)) return true;
  return (e->in >> b) & 1;
}

static bool ioOutLevel(int pin) {
  if (!isExp(pin)) return digitalRead(pin) == HIGH;
  Expander* e;
  int b;
  if (!expPin(pin, e, b)) return true;
  return (e->shadow >> b) & 1;
}

// Refreshes expander inputs every 5 ms.
static void ioPoll(uint32_t now) {
  if (nExp == 0 || now - expReadAt < 5) return;
  expReadAt = now;
  for (int i = 0; i < nExp; i++) expRead(expd[i]);
}

// ---------- counters (replay protection survives reboots) ----------
static void loadCounter() {
  uint64_t stored = prefs.getULong64("ctr", 0);
  txCounter = stored;  // everything below the stored mark may have been used
  txReserved = stored + COUNTER_BLOCK;
  prefs.putULong64("ctr", txReserved);
}
static uint64_t nextCounter() {
  if (++txCounter >= txReserved) {
    txReserved = txCounter + COUNTER_BLOCK;
    prefs.putULong64("ctr", txReserved);
  }
  return txCounter;
}

// ---------- config ----------
// A switch sequence as JSON (the combos and seq_in).
static void comboToJson(const ratcomms::Combo& c, JsonObject x) {
  JsonArray wl = x["while"].to<JsonArray>();
  for (int i = 0; i < c.nCond; i++) {
    JsonObject r = wl.add<JsonObject>();
    r["src"] = idHex(c.cond[i].ref.src);
    r["in"] = c.cond[i].ref.in;
    r["want"] = c.cond[i].want;
  }
  JsonArray st = x["steps"].to<JsonArray>();
  for (int i = 0; i < c.nStep; i++) {
    JsonObject r = st.add<JsonObject>();
    r["src"] = idHex(c.step[i].ref.src);
    r["in"] = c.step[i].ref.in;
    if (c.step[i].presses) r["presses"] = c.step[i].presses;
    else r["hold_ms"] = c.step[i].holdMs;
    if (c.step[i].keep) r["keep"] = true;
  }
  if (c.pressGapMs) x["press_gap_ms"] = c.pressGapMs;
  if (c.stepGapMs) x["step_gap_ms"] = c.stepGapMs;
  if (c.totalMs) x["total_ms"] = c.totalMs;
  if (c.timed) x["timed"] = true;
}

static void configToJson(JsonObject o, bool withKey) {
  o["name"] = cfg.name;
  if (cfg.role.length()) o["role"] = cfg.role;
  if (cfg.job.length()) o["job"] = cfg.job;
  if (cfg.hasGroup) {
    o["group"] = hex(cfg.group, 4);
    if (withKey && cfg.hasOld) o["key"] = hex(cfg.key, 32);
    if (cfg.hasMaster || cfg.nPeers || cfg.hasBle) {  // separate keys: the secrets only when stored, never in a reply
      JsonObject k = o["keys"].to<JsonObject>();
      if (withKey) {
        if (cfg.hasMaster) k["master"] = hex(cfg.master, 32);
        if (cfg.hasBle) k["ble"] = hex(cfg.ble, 32);
      } else {
        k["master"] = cfg.hasMaster;
        k["ble"] = cfg.hasBle;
      }
      k["old"] = cfg.hasOld;
      JsonArray pa = k["peers"].to<JsonArray>();
      for (int i = 0; i < cfg.nPeers; i++) {
        JsonObject x = pa.add<JsonObject>();
        x["node"] = idHex(cfg.peers[i].node);
        if (cfg.peers[i].hasKey) {
          if (withKey) x["key"] = hex(cfg.peers[i].key, 32);
          else x["key"] = true;  // there is one, not shown
        }
        if (cfg.peers[i].ch) x["ch"] = cfg.peers[i].ch;
      }
    }
    if (cfg.asNode) o["as"] = idHex(cfg.asNode);
  }
  JsonObject led = o["led"].to<JsonObject>();
  led["pin"] = cfg.ledPin;
  led["type"] = cfg.ledType;
  led["active_low"] = cfg.ledActiveLow;
  o["channel"] = cfg.channel;
  o["encrypt"] = cfg.encrypt;
  o["link"] = cfg.link;
  if (cfg.bt) o["bt"] = true;
  if (cfg.wiredTx >= 0) {
    JsonObject w = o["wired"].to<JsonObject>();
    if (cfg.wiredOne) {
      w["pin"] = cfg.wiredTx;
    } else {
      w["tx"] = cfg.wiredTx;
      w["rx"] = cfg.wiredRx;
    }
    w["baud"] = cfg.wiredBaud;
  }
  if (cfg.link == "lora" || cfg.link == "both") {
    JsonObject l = o["lora"].to<JsonObject>();
    l["freq"] = cfg.loraFreq;
    l["power"] = cfg.loraPower;
    l["sf"] = cfg.loraSf;
  }
  JsonArray ins = o["inputs"].to<JsonArray>();
  for (int i = 0; i < cfg.nIn; i++) {
    JsonObject x = ins.add<JsonObject>();
    x["ch"] = cfg.in[i].ch;
    x["pin"] = cfg.in[i].pin;
    x["active_low"] = cfg.in[i].activeLow;
    x["pull"] = cfg.in[i].pull == 1 ? "up" : cfg.in[i].pull == 2 ? "down" : "none";
    x["name"] = cfg.in[i].name;
    if (cfg.in[i].fast) x["fast"] = true;
    if (cfg.in[i].prio) x["prio"] = true;
    if (cfg.in[i].deb != DEBOUNCE_MS) x["deb"] = cfg.in[i].deb;
  }
  JsonArray outs = o["outputs"].to<JsonArray>();
  for (int i = 0; i < cfg.nOut; i++) {
    JsonObject x = outs.add<JsonObject>();
    x["ch"] = cfg.out[i].ch;
    x["pin"] = cfg.out[i].pin;
    x["active_low"] = cfg.out[i].activeLow;
    x["name"] = cfg.out[i].name;
    if (cfg.out[i].failSecure) x["fail"] = "secure";
    if (cfg.out[i].relayNc) x["relay"] = "nc";
    if (cfg.out[i].fast) x["fast"] = true;
    if (cfg.out[i].fresh) x["fresh"] = true;
    if (cfg.out[i].tailMs) x["tail_ms"] = cfg.out[i].tailMs;
    if (cfg.out[i].flashMs) x["flash_ms"] = cfg.out[i].flashMs;
    if (cfg.out[i].opp) x["opp"] = cfg.out[i].opp;
    if (cfg.out[i].maxMs) x["crank_ms"] = cfg.out[i].maxMs;
    if (cfg.out[i].runIn) {
      JsonObject r = x["run"].to<JsonObject>();
      r["src"] = idHex(cfg.out[i].runSrc);
      r["in"] = cfg.out[i].runIn;
      r["want"] = cfg.out[i].runWant;
    }
  }
  JsonArray map = o["map"].to<JsonArray>();
  static const char* modes[] = {"follow", "pulse", "toggle", "flash", "brake", "level", "delay_off", "flash_hold"};
  static const char* gestures[] = {"", "short", "long", "multi"};
  for (int i = 0; i < cfg.nMap; i++) {
    const ratcomms::MapEntry& m = cfg.map[i];
    JsonObject x = map.add<JsonObject>();
    x["src"] = idHex(m.src);
    x["in"] = m.in;
    x["out"] = m.out;
    x["mode"] = modes[m.mode];
    x["ms"] = m.ms;
    x["invert"] = m.invert;
    if (m.gesture) {
      x["gesture"] = gestures[m.gesture];
      if (m.gesture == ratcomms::GEST_MULTI) x["presses"] = m.presses;
    }
    if (m.cancelMs) x["cancel_ms"] = m.cancelMs;
    if (m.count) x["count"] = m.count;
    if (m.other) x["other"] = m.other;
    if (m.armed) x["armed"] = true;
    if (m.offMs) x["off_ms"] = m.offMs;
    if (m.forMs) x["for_ms"] = m.forMs;  // rules (0.36.0)
    if (m.timed()) {
      x["from"] = m.fromMin;
      x["to"] = m.toMin;
    }
    if (ratcomms::valueCh(m.in)) {
      x["below"] = m.below;
      x["lo"] = m.lo;
      x["hi"] = m.hi;
    }
    bool anyReq = false;
    for (const ratcomms::Cond& c : m.req) anyReq = anyReq || c.used();
    if (anyReq) {
      JsonArray rq = x["req"].to<JsonArray>();
      for (const ratcomms::Cond& c : m.req) {
        if (!c.used()) continue;
        JsonObject r = rq.add<JsonObject>();
        if (c.out) {  // while another output of this board is on or off (0.36.0)
          r["out"] = c.out;
          r["want"] = c.want;
          if (c.any) r["any"] = true;
          continue;
        }
        r["src"] = idHex(c.src);
        r["in"] = c.in;
        r["want"] = c.want;
        if (c.any) r["any"] = true;
      }
    }
  }
  if (cfg.arm.in) {
    JsonObject a = o["arm"].to<JsonObject>();
    a["src"] = idHex(cfg.arm.src);
    a["in"] = cfg.arm.in;
    a["exit_ms"] = cfg.arm.exitMs;
    a["entry_ms"] = cfg.arm.entryMs;
  }
  o["pair_lock"] = cfg.pairLock;
  if (cfg.missingMin >= 0) o["missing_min"] = cfg.missingMin;
  if (cfg.lr) o["lr"] = true;
  if (cfg.nGhost || cfg.nGhostIn) {
    JsonObject g = o["ghost"].to<JsonObject>();
    JsonArray go = g["outs"].to<JsonArray>();
    for (int i = 0; i < cfg.nGhost; i++) go.add(cfg.ghostOut[i]);
    JsonArray gi = g["ins"].to<JsonArray>();
    for (int i = 0; i < cfg.nGhostIn; i++) gi.add(cfg.ghostIn[i]);
    g["ms"] = cfg.ghostMs;
  }
  JsonObject cb = o["combos"].to<JsonObject>();
  for (int k = 0; k < N_COMBO; k++) {
    const ratcomms::Combo& c = cfg.combo[k];
    if (!c.used()) continue;
    JsonObject x = cb[COMBO_NAMES[k]].to<JsonObject>();
    comboToJson(c, x);
  }
  if (cfg.nAn) {  // sensor readings (0.36.0)
    JsonArray an = o["analog"].to<JsonArray>();
    for (int i = 0; i < cfg.nAn; i++) {
      const AnalogCfg& a = cfg.an[i];
      JsonObject x = an.add<JsonObject>();
      x["ch"] = a.ch;
      x["pin"] = a.pin;
      x["name"] = a.name;
      x["kind"] = a.kind;
      x["unit"] = a.unit;
      x["mv0"] = a.mv0;
      x["v0"] = a.v0;
      x["mv1"] = a.mv1;
      x["v1"] = a.v1;
      x["step"] = a.step;
    }
  }
  if (cfg.nSched) {  // schedules (item 46)
    JsonArray sa = o["sched"].to<JsonArray>();
    for (int i = 0; i < cfg.nSched; i++) {
      JsonObject x = sa.add<JsonObject>();
      x["out"] = cfg.sched[i].out;
      x["on"] = cfg.sched[i].onMin;
      x["off"] = cfg.sched[i].offMin;
      x["days"] = cfg.sched[i].days;
    }
  }
  if (cfg.seqCh && cfg.seqIn.used()) {  // a switch sequence as an input (0.36.0)
    JsonObject x = o["seq_in"].to<JsonObject>();
    comboToJson(cfg.seqIn, x);
    x["ch"] = cfg.seqCh;
    x["ms"] = cfg.seqMs;
  }
  if (cfg.wgD0 >= 0) {
    JsonObject w = o["wiegand"].to<JsonObject>();
    w["d0"] = cfg.wgD0;
    w["d1"] = cfg.wgD1;
    w["ch"] = cfg.wgCh;
    w["ms"] = cfg.wgMs;
  }
  if (withKey) {  // PINs are secrets too: only kept in flash, never sent back
    JsonArray codes = o["codes"].to<JsonArray>();
    for (int i = 0; i < cfg.nCodes; i++) codes.add(cfg.codes[i]);
  } else {
    o["codes_count"] = cfg.nCodes;
  }
}

// A switch sequence from JSON (the combos and seq_in). "" or what's wrong.
static String comboFromJson(JsonObjectConst x, ratcomms::Combo& cb, const String& what) {
  auto ref = [&](JsonObjectConst r, ratcomms::ComboRef& out) -> String {
    const char* sh = r["src"] | "";
    if (*sh) {
      uint8_t b[4];
      if (!unhex(sh, b, 4)) return "src must be an 8 hex character node id";
      out.src = ((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3];
    } else {
      out.src = nodeId;  // this board
    }
    out.in = r["in"] | 0;
    if (out.in < 1 || out.in > 16) return "in must be 1-16";
    return "";
  };
  for (JsonObjectConst r : x["while"].as<JsonArrayConst>()) {
    if (cb.nCond >= ratcomms::Combo::MAX) return what + "at most 16 conditions";
    ratcomms::ComboCond& cc = cb.cond[cb.nCond++];
    String e = ref(r, cc.ref);
    if (e.length()) return what + e;
    cc.want = r["want"] | true;
  }
  for (JsonObjectConst r : x["steps"].as<JsonArrayConst>()) {
    if (cb.nStep >= ratcomms::Combo::MAX) return what + "at most 16 steps";
    ratcomms::ComboStep& cs = cb.step[cb.nStep++];
    String e = ref(r, cs.ref);
    if (e.length()) return what + e;
    int pr = r["presses"] | 0;
    uint32_t hold = r["hold_ms"] | 0;
    if (pr < 0 || pr > 20) return what + "presses must be 1-20";
    if (!pr && (hold < 300 || hold > 60000)) return what + "each step needs presses (1-20) or hold_ms (300-60000)";
    cs.presses = (uint8_t)pr;
    cs.holdMs = pr ? 0 : hold;
    cs.keep = r["keep"] | false;
  }
  cb.pressGapMs = x["press_gap_ms"] | 0;
  cb.stepGapMs = x["step_gap_ms"] | 0;
  cb.totalMs = x["total_ms"] | 0;
  cb.timed = x["timed"] | false;
  if (cb.pressGapMs > 60000 || cb.stepGapMs > 60000 || cb.totalMs > 600000) return what + "time limits too long";
  if (cb.nCond && !cb.nStep) return what + "needs at least one step";
  return "";
}

// Parses and validates; on success replaces `c`. Returns "" or an error message.
static void copyKeys(const Config& from, Config& to) {
  to.hasMaster = from.hasMaster;
  memcpy(to.master, from.master, 32);
  to.hasBle = from.hasBle;
  memcpy(to.ble, from.ble, 32);
  to.nPeers = from.nPeers;
  for (int i = 0; i < from.nPeers; i++) to.peers[i] = from.peers[i];
}

// Keys as a reply shows them (true where a secret was left out): they can't be set from that.
static bool keysHidden(JsonVariantConst ks) {
  if (ks["master"].is<bool>() || ks["ble"].is<bool>()) return true;
  for (JsonVariantConst x : ks["peers"].as<JsonArrayConst>())
    if (x["key"].is<bool>()) return true;
  return false;
}

// {"master":hex,"ble":hex,"old":bool,"peers":[{"node":"a1b2c3d4","key":hex,"ch":mask}]}
// A partner without "key" uses a key worked out from the master (a TX's own receivers).
static String keysFromJson(JsonVariantConst ks, Config& n) {
  const char* m = ks["master"] | (const char*)nullptr;
  if (m) {
    if (!unhex(m, n.master, 32)) return "keys master must be 64 hex characters";
    n.hasMaster = true;
  }
  const char* b = ks["ble"] | (const char*)nullptr;
  if (b) {
    if (!unhex(b, n.ble, 32)) return "keys ble must be 64 hex characters";
    n.hasBle = true;
  }
  JsonArrayConst pa = ks["peers"];
  for (JsonObjectConst x : pa) {
    if (n.nPeers >= ratcomms::PairTable::MAX) return "too many partners (16 at most)";
    PeerCfg& p = n.peers[n.nPeers];
    uint8_t id[4];
    if (!unhex(x["node"] | "", id, 4)) return "keys peer node must be an 8 hex character node id";
    p = PeerCfg();
    p.node = ((uint32_t)id[0] << 24) | ((uint32_t)id[1] << 16) | ((uint32_t)id[2] << 8) | id[3];
    if (!x["key"].isNull()) {
      if (!unhex(x["key"] | "", p.key, 32)) return "keys peer key must be 64 hex characters";
      p.hasKey = true;
    } else if (!n.hasMaster) {
      return "a partner without its own key needs a master key";
    }
    p.ch = x["ch"] | 0;
    for (int i = 0; i < n.nPeers; i++)
      if (n.peers[i].node == p.node) return "a partner is listed twice";
    n.nPeers++;
  }
  return "";
}

static String configFromJson(JsonObjectConst o, Config& c) {
  static Config n;  // big (maps, cards): keep it off the loop task's stack
  n = blankConfig;  // never from a Config() temporary: that one lands on the stack
  n.name = (const char*)(o["name"] | "");
  n.role = (const char*)(o["role"] | "");
  if (n.role.length() > 4) return "role must be at most 4 characters";
  for (size_t i = 0; i < n.role.length(); i++)
    if (!isalnum((unsigned char)n.role[i])) return "role must be letters and digits";
  if (n.role == "GW") {
    if (!gwCan()) return "this board has no network port, so it can't be a gateway";
    if (o["key"].is<const char*>()) return "a gateway never gets the group's shared key";
    if (o["inputs"].size() || o["outputs"].size()) return "a gateway has no inputs or outputs";
  }
  n.job = (const char*)(o["job"] | "");
  if (n.job.length() > 16) return "job must be at most 16 characters";
  for (size_t i = 0; i < n.job.length(); i++)
    if (!isalnum((unsigned char)n.job[i])) return "job must be letters and digits";
  const char* g = o["group"] | (const char*)nullptr;
  const char* k = o["key"] | (const char*)nullptr;
  if (g || k) {
    if (!unhex(g, n.group, 4)) return "group must be 8 hex characters";
    n.hasGroup = true;
    bool same = c.hasGroup && memcmp(n.group, c.group, 4) == 0;
    JsonVariantConst ks = o["keys"];
    bool ksHidden = ks.is<JsonObjectConst>() && keysHidden(ks);
    if (ksHidden && !same) return "this setup's keys were left out: it can't move to another group";
    if (ks.is<JsonObjectConst>() && !ksHidden) {
      String e = keysFromJson(ks, n);
      if (e.length()) return e;
    } else if (same) {
      copyKeys(c, n);  // a setup saved again keeps its own keys
    }
    bool pairs = n.hasMaster || n.nPeers > 0;
    // The old shared key stays only while partners still need it. Once a board has its own keys, a setup
    // sent again with the group key doesn't bring it back.
    bool wantOld = !pairs || (ks.is<JsonObjectConst>() && !ksHidden ? (ks["old"] | false) : (same && c.hasOld));
    if (wantOld) {
      if (k) {
        if (!unhex(k, n.key, 32)) return "key must be 64 hex characters";
      } else if (same && c.hasOld) {
        memcpy(n.key, c.key, 32);
      } else {
        return "key must be 64 hex characters";
      }
      n.hasOld = true;
    }
    if (!o["as"].isNull()) {
      uint8_t a[4];
      if (!unhex(o["as"] | "", a, 4)) return "as must be an 8 hex character node id";
      n.asNode = ((uint32_t)a[0] << 24) | ((uint32_t)a[1] << 16) | ((uint32_t)a[2] << 8) | a[3];
    } else if (same) {
      n.asNode = c.asNode;  // keeps the identity it took over
    }
  } else if (c.hasGroup && !(o["clear_group"] | false)) {
    memcpy(n.group, c.group, 4);  // keep the existing group unless told otherwise
    memcpy(n.key, c.key, 32);
    n.hasOld = c.hasOld;
    copyKeys(c, n);
    n.asNode = c.asNode;
    n.hasGroup = true;
  }
  n.ledPin = o["led"]["pin"] | -1;
  n.ledType = (const char*)(o["led"]["type"] | "none");
  n.ledActiveLow = o["led"]["active_low"] | false;
  n.channel = o["channel"] | 1;
  n.encrypt = o["encrypt"] | true;
  n.link = (const char*)(o["link"] | "espnow");
  if (n.link != "espnow" && n.link != "lora" && n.link != "both" && n.link != "none")
    return "link must be espnow, lora, both or none";
  n.wiredTx = o["wired"]["tx"] | -1;
  n.wiredRx = o["wired"]["rx"] | -1;
  if (!o["wired"]["pin"].isNull()) {  // single-wire link
    if (n.wiredTx >= 0) return "the wired link takes either one pin or a TX and an RX pin, not both";
    n.wiredTx = n.wiredRx = o["wired"]["pin"] | -1;
    n.wiredOne = n.wiredTx >= 0;
  }
  n.wiredBaud = o["wired"]["baud"] | 115200;
  if ((n.wiredTx < 0) != (n.wiredRx < 0)) return "the wired link needs both a TX and an RX pin";
  if (n.wiredTx >= 0 && (n.wiredTx >= 100 || n.wiredRx >= 100)) return "the wired link needs real GPIO pins, not expander pins";
  if (n.wiredBaud < 1200 || n.wiredBaud > 921600) return "wired speed must be 1200-921600";
  n.bt = o["bt"] | false;
  if (n.link == "none" && n.wiredTx < 0 && !n.bt) return "with no radio, set up the wired link";
  if (n.link == "lora" || n.link == "both") {
    if (bp.loraNss < 0) return "this module has no long-range radio";
    n.loraFreq = o["lora"]["freq"] | 917.0f;
    n.loraPower = o["lora"]["power"] | 14;
    n.loraSf = o["lora"]["sf"] | 9;
    if (n.loraFreq < 150 || n.loraFreq > 960) return "LoRa frequency must be 150-960 MHz";
    if (n.loraPower < -9 || n.loraPower > 22) return "LoRa power must be -9 to 22 dBm";
    if (n.loraSf < 7 || n.loraSf > 12) return "LoRa spreading factor must be 7-12";
  }
  if (n.channel < 1 || n.channel > 13) return "channel must be 1-13";
  static bool used[228];
  memset(used, 0, sizeof used);
  // A real analog input of the board (item 47): reserved for switches, free for a reading.
  auto takeAnalog = [&](int pin) -> String {
    if (used[pin]) return String("pin ") + pin + " is used twice";
    used[pin] = true;
    return "";
  };
  auto takePin = [&](int pin) -> String {
    if (pin < 0 || pin >= 228 || !ioExists(pin)) return String("pin ") + pin + " does not exist";
    if (!isExp(pin) && pinForbidden(pin)) return String("pin ") + pin + " is reserved on this board";
    if (used[pin]) return String("pin ") + pin + " is used twice";
    used[pin] = true;
    return "";
  };
  if (n.ledPin >= 0) {
    String e = takePin(n.ledPin);
    if (e.length()) return e;
  }
  if (n.wiredTx >= 0) {
    String e = takePin(n.wiredTx);
    if (!e.length() && !n.wiredOne) e = takePin(n.wiredRx);
    if (e.length()) return "wired link: " + e;
  }
  for (JsonObjectConst x : o["inputs"].as<JsonArrayConst>()) {
    if (n.nIn >= MAX_IN) return "too many inputs";
    InputCfg& in = n.in[n.nIn++];
    in.ch = x["ch"] | 0;
    in.pin = x["pin"] | 255;
    in.activeLow = x["active_low"] | true;
    String pull = (const char*)(x["pull"] | "up");
    in.pull = pull == "up" ? 1 : pull == "down" ? 2 : 0;
    in.name = (const char*)(x["name"] | "");
    in.fast = x["fast"] | false;
    in.prio = x["prio"] | false;
    in.deb = x["deb"] | (int)DEBOUNCE_MS;
    if (in.deb < 5 || in.deb > 2000) return "deb must be 5-2000 ms";
    if (in.pull == 2 && isExp(in.pin)) return "expander pins only pull up";
    if (in.ch < 1 || in.ch > 16) return "input ch must be 1-16";
    String e = takePin(in.pin);
    if (e.length()) return e;
  }
  for (JsonObjectConst x : o["outputs"].as<JsonArrayConst>()) {
    if (n.nOut >= MAX_OUT) return "too many outputs";
    OutputCfg& out = n.out[n.nOut++];
    out.ch = x["ch"] | 0;
    out.pin = x["pin"] | 255;
    out.activeLow = x["active_low"] | false;
    out.name = (const char*)(x["name"] | "");
    String fail = (const char*)(x["fail"] | "safe"), relay = (const char*)(x["relay"] | "no");
    if (fail != "safe" && fail != "secure") return "fail must be safe or secure";
    if (relay != "no" && relay != "nc") return "relay must be no or nc";
    out.failSecure = fail == "secure";
    out.relayNc = relay == "nc";
    out.fresh = x["fresh"] | false;
    out.fast = out.fresh || (x["fast"] | false);
    out.tailMs = x["tail_ms"] | 0;
    if (out.tailMs > 3600000) return "tail_ms must be at most 3600000";
    // A starter or winch must never hold on, run on, or run when the board is dead.
    if (out.fast && (out.failSecure || out.relayNc || out.tailMs)) return "a fast-stop output must be fail safe, normally open, with no run-on";
    out.flashMs = x["flash_ms"] | 0;
    if (out.flashMs && (out.flashMs < 20 || out.flashMs > 5000)) return "flash_ms must be 20-5000";
    out.opp = x["opp"] | 0;
    if (out.opp > 16) return "opp must be 0-16";
    out.maxMs = x["crank_ms"] | 0;
    if (out.maxMs && (out.maxMs < 1000 || out.maxMs > 60000)) return "crank_ms must be 1000-60000";
    if (!x["run"].isNull()) {
      uint8_t rs[4];
      if (!unhex(x["run"]["src"] | "", rs, 4)) return "run src must be an 8 hex character node id";
      out.runSrc = ((uint32_t)rs[0] << 24) | ((uint32_t)rs[1] << 16) | ((uint32_t)rs[2] << 8) | rs[3];
      out.runIn = x["run"]["in"] | 0;
      out.runWant = x["run"]["want"] | true;
      if (out.runIn < 1 || out.runIn > 16) return "run in must be 1-16";
    }
    if ((out.maxMs || out.runIn) && !out.fresh) return "crank_ms and run are for starters (fresh) only";
    if (out.ch < 1 || out.ch > 16) return "output ch must be 1-16";
    String e = takePin(out.pin);
    if (e.length()) return e;
  }
  if (!o["wiegand"].isNull()) {
    JsonObjectConst w = o["wiegand"];
    n.wgD0 = w["d0"] | -1;
    n.wgD1 = w["d1"] | -1;
    n.wgCh = w["ch"] | 0;
    n.wgMs = w["ms"] | 1000;
    if (n.wgD0 >= 100 || n.wgD1 >= 100) return "Wiegand needs real GPIO pins, not expander pins";
    String e = takePin(n.wgD0);
    if (e.length()) return e;
    e = takePin(n.wgD1);
    if (e.length()) return e;
    if (n.wgCh < 1 || n.wgCh > 16) return "wiegand ch must be 1-16";
    for (int i = 0; i < n.nIn; i++)
      if (n.in[i].ch == n.wgCh) return "wiegand ch is already used by an input";
    if (n.wgMs < 100 || n.wgMs > 600000) return "wiegand ms must be 100-600000";
  }
  if (!o["codes"].isNull()) {
    for (JsonVariantConst x : o["codes"].as<JsonArrayConst>()) {
      if (n.nCodes >= MAX_CODES) return "too many PIN codes";
      String code = (const char*)(x | "");
      if (code.length() < 4 || code.length() > 12) return "PIN codes must be 4-12 digits";
      for (size_t i = 0; i < code.length(); i++)
        if (code[i] < '0' || code[i] > '9') return "PIN codes are digits only";
      n.codes[n.nCodes++] = code;
    }
  } else {
    for (int i = 0; i < c.nCodes; i++) n.codes[i] = c.codes[i];  // keep existing PINs
    n.nCodes = c.nCodes;
  }
  // Sensor readings (0.36.0): an ADC1 pin each (GPIO 1-10 on the ESP32-S3: ADC2 can't be read while the radio's on).
  n.nAn = 0;
  if (o["analog"].isNull()) {  // kept as they are when a config leaves them out (setup saving the board again)
    for (int i = 0; i < c.nAn; i++)
      if (!(bpAnalog(c.an[i].pin) ? takeAnalog(c.an[i].pin) : takePin(c.an[i].pin)).length())
        n.an[n.nAn++] = c.an[i];  // setup gave its pin to something else: dropped
  }
  for (JsonObjectConst x : o["analog"].as<JsonArrayConst>()) {
    if (n.nAn >= MAX_ANALOG) return "at most 8 readings";
    AnalogCfg& a = n.an[n.nAn++];
    int ch = x["ch"] | 0, pin = x["pin"] | -1;
    if (!ratcomms::valueCh((uint8_t)ch) || ch > 255) return "a reading's ch must be 17-48";
    for (int i = 0; i < n.nAn - 1; i++)
      if (n.an[i].ch == ch) return "two readings on ch " + String(ch);
    if (pin < 1 || pin > 10) return "a reading needs an analogue pin, GPIO 1-10";
    String e = bpAnalog(pin) ? takeAnalog(pin) : takePin(pin);
    if (e.length()) return e;
    a.ch = (uint8_t)ch;
    a.pin = (uint8_t)pin;
    a.name = (const char*)(x["name"] | "");
    a.kind = (const char*)(x["kind"] | "volt");
    a.unit = (const char*)(x["unit"] | "V");
    if (a.name.length() > 24 || a.unit.length() > 8) return "a reading's name (24) or unit (8) is too long";
    a.mv0 = x["mv0"] | 0;
    a.v0 = x["v0"] | 0;
    a.mv1 = x["mv1"] | 3300;
    a.v1 = x["v1"] | 330;
    a.step = x["step"] | 100;
    if (a.mv0 == a.mv1) return "a reading's two calibration points must differ";
    if (a.step < 1) return "a reading's step must be at least 1";
  }
  for (JsonObjectConst x : o["map"].as<JsonArrayConst>()) {
    if (n.nMap >= ratcomms::Router::MAX_MAPS) return "too many map entries";
    ratcomms::MapEntry& m = n.map[n.nMap++];
    uint8_t src[4];
    if (!unhex(x["src"] | "", src, 4)) return "map src must be an 8 hex character node id";
    m.src = ((uint32_t)src[0] << 24) | ((uint32_t)src[1] << 16) | ((uint32_t)src[2] << 8) | src[3];
    m.in = x["in"] | 0;
    m.out = x["out"] | 0;
    String mode = (const char*)(x["mode"] | "follow");
    m.mode = mode == "pulse" ? ratcomms::MODE_PULSE : mode == "toggle" ? ratcomms::MODE_TOGGLE
           : mode == "flash" ? ratcomms::MODE_FLASH : mode == "brake" ? ratcomms::MODE_BRAKE
           : mode == "level" ? ratcomms::MODE_LEVEL : mode == "delay_off" ? ratcomms::MODE_DELAY_OFF
           : mode == "flash_hold" ? ratcomms::MODE_FLASH_HOLD : ratcomms::MODE_FOLLOW;
    if (mode != "follow" && m.mode == ratcomms::MODE_FOLLOW) return "unknown map mode: " + mode;
    m.ms = x["ms"] | 1000;
    m.invert = x["invert"] | false;
    String g = (const char*)(x["gesture"] | "");
    m.gesture = g == "short" ? ratcomms::GEST_SHORT : g == "long" ? ratcomms::GEST_LONG : g == "multi" ? ratcomms::GEST_MULTI : ratcomms::GEST_EDGE;
    if (g.length() && m.gesture == ratcomms::GEST_EDGE) return "unknown gesture: " + g;
    m.presses = x["presses"] | 2;
    m.cancelMs = x["cancel_ms"] | 0;
    m.count = x["count"] | 0;
    m.other = x["other"] | 0;
    m.armed = x["armed"] | false;
    if (m.armed && m.mode != ratcomms::MODE_PULSE) return "an armed rule must be a pulse";
    m.offMs = x["off_ms"] | 0;
    if (m.offMs > 86400000UL) return "off_ms must be at most 86400000";
    // Rules (0.36.0): held for a time, time of day, sensor readings.
    m.forMs = x["for_ms"] | 0;
    if (m.forMs > 86400000UL) return "for_ms must be at most 86400000";
    int fromMin = x["from"] | -1, toMin = x["to"] | -1;
    if ((fromMin < 0) != (toMin < 0) || fromMin > 1439 || toMin > 1439) return "from and to must both be minutes of the day, 0-1439";
    m.fromMin = (int16_t)fromMin;
    m.toMin = (int16_t)toMin;
    m.below = x["below"] | false;
    m.lo = x["lo"] | 0;
    m.hi = x["hi"] | 0;
    for (auto& c : m.req) c = ratcomms::Cond();
    int nr = 0;
    for (JsonObjectConst r : x["req"].as<JsonArrayConst>()) {
      if (nr >= ratcomms::MapEntry::MAX_REQ) return "at most 16 conditions per map entry";
      ratcomms::Cond& c = m.req[nr++];
      int ro = r["out"] | 0;
      if (ro) {  // while another output of this board is on or off (0.36.0)
        if (ro < 1 || ro > 16) return "condition out must be 1-16";
        c.out = (uint8_t)ro;
        c.want = r["want"] | true;
        c.any = r["any"] | false;
        continue;
      }
      uint8_t rs[4];
      if (!unhex(r["src"] | "", rs, 4)) return "condition src must be an 8 hex character node id";
      c.src = ((uint32_t)rs[0] << 24) | ((uint32_t)rs[1] << 16) | ((uint32_t)rs[2] << 8) | rs[3];
      c.in = r["in"] | 0;
      c.want = r["want"] | true;
      c.any = r["any"] | false;
      if (c.in < 1 || c.in > 16) return "condition in must be 1-16";
    }
    bool reading = ratcomms::valueCh(m.in);
    if (m.in < 1 || (m.in > 16 && !reading) || m.out < 1 || m.out > 16) return "map in must be 1-16 (or a reading, 17-48), out 1-16";
    if (reading && m.lo > m.hi) return "lo must be at most hi";
    if (reading && m.gesture) return "a reading can't have a press gesture";
    if (m.armed && m.extra()) return "an armed rule can't wait, have a time of day or use a reading";
    if (m.forMs && m.gesture) return "for_ms doesn't go with a press gesture: use a long press";
    if (m.presses < 2 || m.presses > 9) return "presses must be 2-9";
    if ((m.mode == ratcomms::MODE_FLASH || m.mode == ratcomms::MODE_BRAKE || m.mode == ratcomms::MODE_FLASH_HOLD) && m.ms && m.ms < 20) return "flash timing must be at least 20 ms";
    if (m.other > 16) return "other must be 0-16";
  }
  if (!o["arm"].isNull()) {
    uint8_t as[4];
    if (!unhex(o["arm"]["src"] | "", as, 4)) return "arm src must be an 8 hex character node id";
    n.arm.src = ((uint32_t)as[0] << 24) | ((uint32_t)as[1] << 16) | ((uint32_t)as[2] << 8) | as[3];
    n.arm.in = o["arm"]["in"] | 0;
    n.arm.exitMs = o["arm"]["exit_ms"] | 30000;
    n.arm.entryMs = o["arm"]["entry_ms"] | 30000;
    if (n.arm.in < 1 || n.arm.in > 16) return "arm in must be 1-16";
    if (n.arm.exitMs > 600000 || n.arm.entryMs > 600000) return "arm delays must be at most 600000 ms";
  }
  // Pairing lock, Ghost Start and switch sequences: kept as they are if the config leaves them out.
  n.pairLock = o["pair_lock"].isNull() ? c.pairLock : (o["pair_lock"] | false);
  n.lr = o["lr"].isNull() ? c.lr : (o["lr"] | false);  // long range mode: kept if the config leaves it out
  // Missing partner alert: kept as it is if the config leaves it out (an older app saving again).
  if (o["missing_min"].isNull()) {
    n.missingMin = c.missingMin;
  } else {
    int mm = o["missing_min"] | -1;
    if (mm < -1 || mm > 120) return "missing_min must be 0 (off) to 120 minutes";
    n.missingMin = (int16_t)mm;
  }
  if (o["ghost"].isNull()) {
    memcpy(n.ghostOut, c.ghostOut, sizeof n.ghostOut);
    n.nGhost = c.nGhost;
    memcpy(n.ghostIn, c.ghostIn, sizeof n.ghostIn);
    n.nGhostIn = c.nGhostIn;
    n.ghostMs = c.ghostMs;
  } else {
    n.nGhost = 0;
    for (JsonVariantConst v : o["ghost"]["outs"].as<JsonArrayConst>()) {
      int ch = v | 0;
      if (ch < 1 || ch > 16) return "ghost outs must be output channels 1-16";
      if (n.nGhost >= 16) return "ghost: at most 16 outputs";
      n.ghostOut[n.nGhost++] = (uint8_t)ch;
    }
    n.nGhostIn = 0;
    for (JsonVariantConst v : o["ghost"]["ins"].as<JsonArrayConst>()) {
      int ch = v | 0;
      if (ch < 1 || ch > 16) return "ghost ins must be input channels 1-16";
      if (n.nGhostIn >= 16) return "ghost: at most 16 inputs";
      n.ghostIn[n.nGhostIn++] = (uint8_t)ch;
    }
    n.ghostMs = o["ghost"]["ms"] | 60000;
    if (n.ghostMs < 1000 || n.ghostMs > 3600000) return "ghost ms must be 1000-3600000";
  }
  JsonObjectConst cbs = o["combos"].as<JsonObjectConst>();
  for (int k = 0; k < N_COMBO; k++) {
    if (o["combos"].isNull()) {
      n.combo[k] = c.combo[k];
      continue;
    }
    n.combo[k] = blankCombo;
    JsonObjectConst x = cbs[COMBO_NAMES[k]].as<JsonObjectConst>();
    if (x.isNull()) continue;
    String what = String(COMBO_NAMES[k]) + " combo: ";
    String e = comboFromJson(x, n.combo[k], what);
    if (e.length()) return e;
  }
  // A switch sequence that switches outputs like any input (0.36.0). Kept as it is if the config leaves it out.
  if (o["seq_in"].isNull()) {
    n.seqIn = c.seqIn;
    n.seqCh = c.seqCh;
    n.seqMs = c.seqMs;
  } else {
    JsonObjectConst x = o["seq_in"].as<JsonObjectConst>();
    n.seqIn = blankCombo;
    n.seqCh = x["ch"] | 0;
    n.seqMs = x["ms"] | 1000;
    if (n.seqCh) {
      String e = comboFromJson(x, n.seqIn, "seq_in: ");
      if (e.length()) return e;
      if (!n.seqIn.nStep) return "seq_in: needs at least one step";
      if (n.seqCh > 16) return "seq_in ch must be an input channel 1-16";
      if (n.seqMs < 200 || n.seqMs > 3600000) return "seq_in ms must be 200-3600000";
      for (int i = 0; i < n.nIn; i++)
        if (n.in[i].ch == n.seqCh) return "seq_in ch is already used by an input";
      if (n.wgCh == n.seqCh) return "seq_in ch is already used by the card reader";
    }
  }
  // Bluetooth between boards (item 30): not for a starter, hold-to-run outputs or brake lights until its delay and
  // cut-off are proven (same rule as LoRa), and not on a vehicle with paired rider phones (they need Bluetooth).
  if (n.bt) {
    bool btOnly = n.link == "none" && n.wiredTx < 0;
    for (int i = 0; btOnly && i < n.nOut; i++)
      if (n.out[i].fast || n.out[i].fresh) return "a starter or hold-to-run output can't use the Bluetooth link alone";
    for (int i = 0; btOnly && i < n.nIn; i++)
      if (n.in[i].prio || n.in[i].fast) return "brake lights and hold-to-run inputs can't use the Bluetooth link alone";
    if (phonesPaired()) return "this vehicle has paired rider phones, which need Bluetooth: it can't use the Bluetooth link";
  }
  // Schedules (item 46). Kept as they are if the config leaves them out; one for an output that's gone is dropped.
  n.nSched = 0;
  auto hasOut = [&](int ch) { for (int i = 0; i < n.nOut; i++) if (n.out[i].ch == ch) return true; return false; };
  if (o["sched"].isNull()) {
    for (int i = 0; i < c.nSched; i++)
      if (hasOut(c.sched[i].out)) n.sched[n.nSched++] = c.sched[i];
  } else {
    for (JsonObjectConst x : o["sched"].as<JsonArrayConst>()) {
      if (n.nSched >= ratcomms::Router::MAX_SCHED) return "at most 16 schedules";
      ratcomms::Sched& t = n.sched[n.nSched++];
      int out = x["out"] | 0, on = x["on"] | -1, off = x["off"] | -1, days = x["days"] | 127;
      if (!hasOut(out)) return "a schedule needs an output of this board";
      if (on < 0 || on >= 1440 || off < 0 || off >= 1440) return "a schedule's on and off are minutes of the day, 0-1439";
      if (on == off) return "a schedule's on and off times must differ";
      if (days < 1 || days > 127) return "a schedule needs at least one day";
      t.out = (uint8_t)out;
      t.onMin = (int16_t)on;
      t.offMin = (int16_t)off;
      t.days = (uint8_t)days;
    }
  }
  c = n;
  return "";
}

// ---------- access cards (kept apart from the config: there can be many) ----------
static wg::Card cards[MAX_CARDS];
static int nCards = 0;
static wg::Card pendingCards[MAX_CARDS];
static int nPending = -1;  // -1 = the last config didn't send a card list

static String parseCards(JsonVariantConst arr) {
  nPending = -1;
  if (arr.isNull()) return "";
  int n = 0;
  for (JsonVariantConst x : arr.as<JsonArrayConst>()) {
    if (n >= MAX_CARDS) return "too many cards (max 200)";
    const char* h = x | "";
    size_t len = strlen(h);
    if (len < 6 || len > 20 || len % 2) return "card ids are 3-10 bytes of hex";
    pendingCards[n].len = len / 2;
    if (!unhex(h, pendingCards[n].uid, len / 2)) return "card ids are hex";
    n++;
  }
  nPending = n;
  return "";
}

static void loadCards() {
  nCards = prefs.getBytesLength("cards") / sizeof(wg::Card);
  if (nCards > MAX_CARDS) nCards = 0;
  if (nCards) prefs.getBytes("cards", cards, nCards * sizeof(wg::Card));
}

static void commitCards() {
  if (nPending < 0) return;
  memcpy(cards, pendingCards, nPending * sizeof(wg::Card));
  nCards = nPending;
  if (nCards) prefs.putBytes("cards", cards, nCards * sizeof(wg::Card));
  else prefs.remove("cards");
  nPending = -1;
}

static void saveConfig() {
  JsonDocument d;
  configToJson(d.to<JsonObject>(), true);
  String s;
  serializeJson(d, s);
  // Stored as bytes: a string entry tops out at 4000 bytes, and vehicle setups can be bigger.
  if (prefs.putBytes("cfgb", s.c_str(), s.length()) == s.length()) prefs.remove("cfg");
  else prefs.putString("cfg", s);
  life.cfgSaves++;
  lifeBase.cfgSaves++;
  life.cfgAt = lifeBase.cfgAt = lifeNow();
  saveLife();
}

static void loadConfig() {
  String s;
  size_t nb = prefs.getBytesLength("cfgb");
  if (nb) {
    std::vector<char> b(nb + 1, 0);
    prefs.getBytes("cfgb", b.data(), nb);
    s = String(b.data());
  } else {
    s = prefs.getString("cfg", "");  // older firmware stored it as a string
  }
  if (!s.length()) return;
  JsonDocument d;
  if (deserializeJson(d, s)) return;
  String err = configFromJson(d.as<JsonObjectConst>(), cfg);
  if (err.length()) logLine("stored config rejected: " + err);
}

static uint32_t wgUntil = 0;  // access granted until (0 = not)
static bool wgActive() { return wgUntil && (int32_t)(wgUntil - millis()) > 0; }
static uint32_t seqUntil = 0;  // the input switch sequence was done: its virtual input is on until then (0.36.0)
static bool seqActive() { return seqUntil && (int32_t)(seqUntil - millis()) > 0; }
static ratcomms::ComboWatch seqWatch;

// What the inputs really are (switch sequences and recording use this).
static uint16_t inputMaskRaw() {
  uint16_t m = 0;
  for (int i = 0; i < cfg.nIn; i++)
    if (inState[i]) m |= 1u << (cfg.in[i].ch - 1);
  if (cfg.wgCh && wgActive()) m |= 1u << (cfg.wgCh - 1);
  if (cfg.seqCh && seqActive()) m |= 1u << (cfg.seqCh - 1);
  return m;
}

// What's sent: an input switched on while Ghost Start had it locked stays off until it's let go.
static uint16_t inputMask() {
  uint16_t m = testMask;  // the app's link test, when it switches outputs for real
  for (int i = 0; i < cfg.nIn; i++)
    if (inState[i] && inAllowed[i]) m |= 1u << (cfg.in[i].ch - 1);
  if (cfg.wgCh && wgActive()) m |= 1u << (cfg.wgCh - 1);
  if (cfg.seqCh && seqActive()) m |= 1u << (cfg.seqCh - 1);
  return m;
}

static uint32_t quietUntil = 0;  // outputs stay off and combos are ignored until then (0 = normal)
static bool quiet() { return quietUntil && (int32_t)(quietUntil - millis()) > 0; }

// Ghost Start: a locked output stays off (whatever its inputs say) until the ghost sequence is done.
static bool ghostLocked(uint8_t ch) {
  if (!cfg.combo[0].used()) return false;  // no sequence recorded: nothing is locked
  if (ghostUntil && (int32_t)(millis() - ghostUntil) < 0) return false;
  for (int i = 0; i < cfg.nGhost; i++)
    if (cfg.ghostOut[i] == ch) return true;
  return false;
}

// Ghost Start on a TX: a locked input isn't sent until the ghost sequence is done.
static bool ghostInLocked(uint8_t ch) {
  if (!cfg.combo[0].used()) return false;
  if (ghostUntil && (int32_t)(millis() - ghostUntil) < 0) return false;
  for (int i = 0; i < cfg.nGhostIn; i++)
    if (cfg.ghostIn[i] == ch) return true;
  return false;
}

// Senders repeating a held hold-to-run input every 50 ms over a cable (HB_QUICK): a starter fed only by those stops
// within CABLE_CUT_MS of losing them, instead of FAST_CUT_MS. Older senders don't say so, and keep the slower cut.
static const int QUICK_MAX = 8;
static uint32_t quickId[QUICK_MAX], quickAt[QUICK_MAX];
static void noteQuick(uint32_t src, bool quick, uint32_t now) {
  int k = -1;
  for (int i = 0; i < QUICK_MAX; i++) if (quickAt[i] && quickId[i] == src) k = i;
  if (!quick) {
    if (k >= 0) quickAt[k] = 0;
    return;
  }
  for (int i = 0; i < QUICK_MAX && k < 0; i++) if (!quickAt[i]) k = i;
  if (k < 0) return;
  quickId[k] = src;
  quickAt[k] = now | 1;
}
static bool quickNow(uint32_t src, uint32_t now) {
  for (int i = 0; i < QUICK_MAX; i++)
    if (quickAt[i] && quickId[i] == src && now - quickAt[i] < 1000) return true;
  return false;
}
static void quickCut(uint32_t now) {
  for (int i = 0; i < cfg.nOut; i++) {
    if (!cfg.out[i].fresh) continue;
    bool all = cfg.wiredTx >= 0, any = false;
    for (int k = 0; k < cfg.nMap && all; k++)
      if (cfg.map[k].out == cfg.out[i].ch) {
        any = true;
        all = quickNow(cfg.map[k].src, now);
      }
    router.setFastMs(cfg.out[i].ch, (all && any ? ratcomms::LINK_CAPS[ratcomms::LINK_WIRED] : ratcomms::LINK_CAPS[ratcomms::LINK_ESPNOW]).cutMs);
  }
}

// Pin level that puts an output on or off. Normally closed: the relay pulls in to switch it OFF.
static bool outLevel(const OutputCfg& o, bool on) { return (on != o.relayNc) != o.activeLow; }

static ratcomms::OutLog outLog;   // what switched each output on last, for the app's Outputs page
// A switch changed: note it for every output it works, if this is the way round that turns them on.
static void outAsked(uint32_t src, uint8_t in, bool active, uint32_t now) {
  for (int i = 0; i < cfg.nMap; i++)
    if (cfg.map[i].src == src && cfg.map[i].in == in && active != cfg.map[i].invert) outLog.asked(cfg.map[i].out, ratcomms::OutLog::BY_INPUT, src, in, now);
}
// It came on with nobody asking just now: an input heard late or acting after a delay, or its schedule.
static void outWhy(uint8_t ch) {
  ratcomms::OutLog::By b;
  for (int i = 0; i < cfg.nMap && !b.kind; i++) {
    const ratcomms::MapEntry& m = cfg.map[i];
    uint16_t mask;
    if (m.out != ch || m.in < 1 || m.in > 16 || !router.inputs(m.src, mask) || ((mask >> (m.in - 1)) & 1) == m.invert) continue;
    b.kind = ratcomms::OutLog::BY_INPUT;
    b.node = m.src;
    b.in = m.in;
  }
  if (!b.kind && router.scheduled(ch)) b.kind = ratcomms::OutLog::BY_TIME;
  outLog.by(ch, b);
}
static void writeOutputs() {
  uint32_t now = millis();
  for (int i = 0; i < cfg.nOut; i++) {
    uint8_t ch = cfg.out[i].ch;
    if (cfg.out[i].pin == holdPinNo) continue;
    bool on = router.output(ch) && !quiet() && !ghostLocked(ch);
    if (testUntil[ch] && (int32_t)(now - testUntil[ch]) < 0) on = testOn[ch];
    else testUntil[ch] = 0;
    if (outLog.level(ch, on, now) && !outLog.why(ch).kind) outWhy(ch);
    ioOutput(cfg.out[i].pin, outLevel(cfg.out[i], on));
  }
}

static int ledPinNow();
static String ledTypeNow();

// ---------- separate keys ----------
// Partners learned since the app last listed them, and which of our inputs each acts on: kept in flash so
// the first press after a restart waits for every receiver.
struct PlRec {
  uint32_t node;
  uint16_t ch;
  uint8_t learned;
  uint8_t pad;
};
static void savePl() {
  PlRec r[ratcomms::PairTable::MAX];
  int n = 0;
  for (int i = 0; i < pairs.count(); i++) {
    const ratcomms::PairTable::Peer& p = pairs.at(i);
    if (!p.ch && p.listed) continue;
    r[n++] = {p.node, p.ch, (uint8_t)(p.listed ? 0 : 1), 0};
  }
  if (n) prefs.putBytes("pl", r, n * sizeof(PlRec));
  else prefs.remove("pl");
}

static void seqOwnHash() {
  seqHave = false;
  const ratcomms::Combo& c = cfg.combo[1];
  if (!c.used()) return;
  if (prefs.getBytes("sqsalt", seqSalt, 16) != 16) {
    esp_fill_random(seqSalt, 16);
    prefs.putBytes("sqsalt", seqSalt, 16);
  }
  ratcomms::SeqStep st[ratcomms::Combo::MAX];
  for (int i = 0; i < c.nStep; i++) {
    st[i].src = c.step[i].ref.src;
    st[i].in = c.step[i].ref.in;
    st[i].presses = c.step[i].presses;
  }
  seqHave = ratcomms::seqHash(seqSalt, st, c.nStep, seqMine);
}

static void applyKeys() {
  nodeId = cfg.asNode ? cfg.asNode : macNode;
  pairs.reset(cfg.group);
  if (cfg.hasMaster) pairs.setMaster(cfg.master);
  for (int i = 0; i < cfg.nPeers; i++)
    pairs.add(cfg.peers[i].node, cfg.peers[i].hasKey ? cfg.peers[i].key : nullptr, cfg.peers[i].ch, true);
  size_t nb = prefs.getBytesLength("pl");
  if (nb && nb % sizeof(PlRec) == 0 && nb <= sizeof(PlRec) * ratcomms::PairTable::MAX) {
    PlRec r[ratcomms::PairTable::MAX];
    prefs.getBytes("pl", r, nb);
    for (size_t i = 0; i < nb / sizeof(PlRec); i++) {
      if (pairs.find(r[i].node) >= 0) pairs.addCh(r[i].node, r[i].ch);
      else if (r[i].learned) pairs.add(r[i].node, nullptr, r[i].ch, false);  // keyless without a master: acks only
    }
  }
  for (int i = 0; i < pairs.count(); i++) {
    const ratcomms::PairTable::Peer& p = pairs.at(i);
    for (int c = 0; c < 16; c++)
      if ((p.ch >> c) & 1) acks.seed(p.node, c + 1);
    String key = "rc" + idHex(p.node);
    replay.seed(p.node, prefs.getULong64(key.c_str(), 0));
  }
  seqOwnHash();
}

// ---------- missing partner alert (0.29.0) ----------
// Vehicles: boards are often powered separately, so the alert is off unless the app turns it on.
static bool vehicleJob() {
  if (cfg.role == "RW") return true;
  for (const char* v : {"bike", "car", "truck", "trailer", "vown"})
    if (cfg.job == v) return true;
  return false;
}
static int missingMinutes() { return cfg.missingMin >= 0 ? cfg.missingMin : vehicleJob() ? 0 : 15; }

// Every other board this one works with: its listed and learned partners, and each board its setup reads.
static int missingNodes(uint32_t* out, int max) {
  int n = 0;
  auto add = [&](uint32_t id) {
    if (!id || id == nodeId || id == macNode || n >= max) return;
    for (int i = 0; i < n; i++)
      if (out[i] == id) return;
    out[n++] = id;
  };
  for (int i = 0; i < pairs.count(); i++) add(pairs.at(i).node);
  for (int i = 0; i < cfg.nMap; i++) {
    add(cfg.map[i].src);
    for (const ratcomms::Cond& c : cfg.map[i].req)
      if (c.in) add(c.src);
  }
  if (cfg.arm.in) add(cfg.arm.src);
  for (int i = 0; i < cfg.nOut; i++)
    if (cfg.out[i].runIn) add(cfg.out[i].runSrc);
  for (const ratcomms::Combo& cb : cfg.combo) {
    for (int i = 0; i < cb.nCond; i++) add(cb.cond[i].ref.src);
    for (int i = 0; i < cb.nStep; i++) add(cb.step[i].ref.src);
  }
  return n;
}

static uint32_t missLeftSaved[ratcomms::MissingWatch::MAX];  // the "left" boards in flash
static int nMissLeftSaved = -1;  // (-1 = not read yet)
static void applyMissing(uint32_t now) {
  uint32_t ids[ratcomms::MissingWatch::MAX];
  int n = cfg.hasGroup ? missingNodes(ids, ratcomms::MissingWatch::MAX) : 0;
  uint32_t limit = missingMinutes() * 60000u;
  // Long range checks in once a minute or so: anything shorter than 5 minutes would warn about boards that are fine.
  if (limit && (cfg.link == "lora" || cfg.link == "both") && limit < 300000u) limit = 300000u;
  missingWatch.configure(limit, ids, n, now);
  uint32_t left[ratcomms::MissingWatch::MAX];
  size_t nb = prefs.getBytesLength("mleft");
  if (nb && nb % 4 == 0 && nb <= sizeof left) {
    prefs.getBytes("mleft", left, nb);
    missingWatch.setLeft(left, nb / 4);
  }
  nMissLeftSaved = missingWatch.left(missLeftSaved, ratcomms::MissingWatch::MAX);
}

// Boards that left the group stay left through a restart, until they're heard again.
static void saveMissingLeft() {
  uint32_t left[ratcomms::MissingWatch::MAX];
  int n = missingWatch.left(left, ratcomms::MissingWatch::MAX);
  if (n == nMissLeftSaved && !memcmp(left, missLeftSaved, n * 4)) return;
  nMissLeftSaved = n;
  memcpy(missLeftSaved, left, n * 4);
  if (n) prefs.putBytes("mleft", left, n * 4);
  else prefs.remove("mleft");
}

// Separate keys in use: the old shared group key is no longer the only one.
static bool usesPairs() { return cfg.encrypt && (cfg.hasMaster || cfg.nPeers > 0); }

static bool pairKeyCb(uint32_t sender, uint8_t key[32], void*) { return pairs.keyFor(sender, key); }

static void applyConfig() {
  // Outputs first, straight to their safe (off) state.
  for (int i = 0; i < cfg.nOut; i++) {
    ioModeOut(cfg.out[i].pin, outLevel(cfg.out[i], false));
  }
  for (int i = 0; i < cfg.nIn; i++) ioModeIn(cfg.in[i].pin, cfg.in[i].pull);
  delay(6);
  expReadAt = 0;
  ioPoll(millis() + 10);
  for (int i = 0; i < cfg.nIn; i++) {
    bool level = ioRead(cfg.in[i].pin);
    inRaw[i] = inState[i] = level != cfg.in[i].activeLow;
    inAllowed[i] = !ghostInLocked(cfg.in[i].ch);  // already on at power-up: must be let go and pressed again
    inChanged[i] = millis();
  }
  if (ledPinNow() >= 0 && ledTypeNow() == "plain") pinMode(ledPinNow(), OUTPUT);
  outLog.clear();
  router.configure(cfg.map, cfg.nMap, ratcomms::groupTimeoutMs(cfg.link == "lora", cfg.bt && cfg.link == "none" && cfg.wiredTx < 0));
  for (int i = 0; i < cfg.nOut; i++) {
    const OutputCfg& c = cfg.out[i];
    ratcomms::OutOpt p;
    p.hold = c.failSecure;
    p.failOn = c.relayNc && !c.failSecure;  // the relay lets go, which closes the contact
    p.fastMs = c.fast ? ratcomms::LINK_CAPS[ratcomms::LINK_ESPNOW].cutMs : 0;
    p.fresh = c.fresh;
    p.tailMs = c.tailMs;
    p.flashMs = c.flashMs;
    p.opp = c.opp;
    p.maxMs = c.maxMs;
    p.runSrc = c.runSrc;
    p.runIn = c.runIn;
    p.runWant = c.runWant;
    router.setOut(c.ch, p);
  }
  if (cfg.arm.in) router.setArm(cfg.arm);
  router.setSchedules(cfg.sched, cfg.nSched);
  router.setClock(timeKeep.minuteOfDay(millis()), timeKeep.weekday(millis()));
  for (int k = 0; k < N_COMBO; k++) comboWatch[k].configure(cfg.combo[k]);
  seqWatch.configure(cfg.seqIn);
  seqUntil = 0;
  // Restore last-seen counters so old frames can't be replayed after a reboot.
  for (int i = 0; i < cfg.nMap; i++) {
    String key = "rc" + idHex(cfg.map[i].src);
    replay.seed(cfg.map[i].src, prefs.getULong64(key.c_str(), 0));
  }
  applyKeys();
  applyMissing(millis());
}

// ---------- radio ----------
#if ESP_ARDUINO_VERSION_MAJOR >= 3
static void onRecv(const esp_now_recv_info_t* info, const uint8_t* data, int len) {
  const uint8_t* mac = info ? info->src_addr : nullptr;
#else
static void onRecv(const uint8_t* mac, const uint8_t* data, int len) {
#endif
  if (len <= 0 || len > (int)ratcomms::MAX_FRAME) return;
  RxFrame f;
  f.len = (uint8_t)len;
  f.via = ratcomms::VIA_ESPNOW;
  f.ch = radioChan;
  if (mac) memcpy(f.mac, mac, 6);
  memcpy(f.data, data, len);
  xQueueSend(rxQueue, &f, 0);
}

static bool sniffing = false;
static bool rangeApOn = false;   // answering timing frames right now

// ---------- ESP-NOW long range mode (0.31.0) ----------
// Every board hears normal (802.11b/g/n, 1 Mbit) and long range (Espressif LR) frames at once, whatever the setting, so boards
// can be changed one at a time and never lose each other. Only sending changes. Not on a board that runs a starter, a
// hold-to-run output or a brake: their cut-off times were worked out for normal speed.
static const char* lrBlocked() {
  if (vehicleJob()) return "vehicle";
  for (int i = 0; i < cfg.nOut; i++)
    if (cfg.out[i].fast) return "hold-to-run output";
  for (int i = 0; i < cfg.nIn; i++)
    if (cfg.in[i].fast || cfg.in[i].prio) return cfg.in[i].prio ? "brake input" : "hold-to-run input";
  return nullptr;
}
static bool useEspNow();
static bool lrSending() { return cfg.lr && !lrBlocked() && useEspNow(); }
static bool lrListening = false;
static void listenBoth() {
  lrListening = esp_wifi_set_protocol(WIFI_IF_STA, WIFI_PROTOCOL_11B | WIFI_PROTOCOL_11G | WIFI_PROTOCOL_11N | WIFI_PROTOCOL_LR) == ESP_OK;
  if (!lrListening) logLine("Long range mode: couldn't listen for it");
}
// The rate ESP-NOW sends at: esp_wifi_config_espnow_rate (ESP-IDF 4.4, Arduino core 2.0.x). The protocol alone isn't enough.
static bool lrRateOk = true;
static void applyRate() {
  if (!espnowReady) return;
  bool lr = lrSending();
  lrRateOk = esp_wifi_config_espnow_rate(WIFI_IF_STA, lr ? WIFI_PHY_RATE_LORA_250K : WIFI_PHY_RATE_1M_L) == ESP_OK;
  if (!lrRateOk) logLine("Long range mode: couldn't set the sending rate");
}
static uint32_t quickResend();

static void wifiDown() {
  if (espnowReady) esp_now_deinit();
  espnowReady = false;
  esp_wifi_stop();
  wifiDownNow = true;
  logLine("Normal wireless off for " + String(radioOff.left(ratcomms::RadioOff::WIFI)) + " s (from the app)");
}

static void startRadio() {
  if (radioOff.off(ratcomms::RadioOff::WIFI)) {  // switched off for a time from the app (item 32)
    wifiDown();
    return;
  }
  if (btAtBoot && cfg.hasGroup && cfg.link == "none") {  // item 30: on the Bluetooth link alone it gets the whole radio
    if (!wifiDownNow) {
      if (espnowReady) esp_now_deinit();
      espnowReady = false;
      esp_wifi_stop();
      wifiDownNow = true;
      logLine("Normal wireless off: this board uses the Bluetooth link");
    }
    return;
  }
  if (wifiDownNow) {
    esp_wifi_start();
    wifiDownNow = false;
    logLine("Normal wireless back on");
  }
  sniffing = false;  // restarting the radio switches the signal readings off: sniffOn() puts them back
  WiFi.persistent(false);  // nothing here belongs in flash (measuring the distance sets up an access point for a moment)
  WiFi.mode(WIFI_STA);
  rangeApOn = false;
  WiFi.disconnect();
  esp_wifi_set_promiscuous(true);
  esp_wifi_set_channel(cfg.channel, WIFI_SECOND_CHAN_NONE);
  radioChan = cfg.channel;
  esp_wifi_set_promiscuous(false);
  if (esp_now_init() != ESP_OK) {
    logLine("ESP-NOW init failed");
    return;
  }
  esp_now_register_recv_cb(onRecv);
  listenBoth();
  esp_now_peer_info_t peer = {};
  memset(peer.peer_addr, 0xFF, 6);
  peer.channel = 0;  // current channel
  peer.ifidx = WIFI_IF_STA;
  peer.encrypt = false;  // our own AES-GCM layer does the encryption
  esp_now_add_peer(&peer);
  espnowReady = true;
  applyRate();
  sniffOn();  // always listening for signal strength (link test, stats)
}

// ---------- LoRa (SX1262 on Heltec / LilyGO long-range modules) ----------
static bool useEspNow() { return cfg.link == "espnow" || cfg.link == "both"; }
static bool useLora() { return cfg.link == "lora" || cfg.link == "both"; }

// ---------- wired link (UART: board to board, or RS232 through MAX3232 modules) ----------
// Each frame on the wire: A5 5A <len> <frame>. Frames are sealed like radio frames, so a bad
// byte just fails the check and the reader resyncs on the next A5 5A.
static bool wiredUp = false;
static uint32_t wiredTxN = 0, wiredRxN = 0, wiredBad = 0;
static void startWired() {
  if (wiredUp) Serial1.end();
  wiredUp = false;
  if (cfg.wiredTx < 0 || !cfg.hasGroup) return;
  Serial1.setRxBufferSize(1024);
  Serial1.begin(cfg.wiredBaud, SERIAL_8N1, cfg.wiredRx, cfg.wiredTx);
  wiredUp = true;
  if (cfg.wiredOne) {
    // One wire for both directions: open drain with a pull-up, so either board can pull it low.
    // Each board hears its own frames too; they're dropped as our own echo.
    gpio_set_direction((gpio_num_t)cfg.wiredTx, GPIO_MODE_INPUT_OUTPUT_OD);
    gpio_pullup_en((gpio_num_t)cfg.wiredTx);
    logLine("Single-wire link on pin " + String(cfg.wiredTx) + " at " + String(cfg.wiredBaud) + " (bench use)");
    return;
  }
  logLine("Wired link on TX " + String(cfg.wiredTx) + " / RX " + String(cfg.wiredRx) + " at " + String(cfg.wiredBaud));
}
static void wiredSend(const uint8_t* frame, size_t n) {
  if (!wiredUp || n > ratcomms::MAX_FRAME) return;
  uint8_t head[3] = {0xA5, 0x5A, (uint8_t)n};
  Serial1.write(head, 3);
  Serial1.write(frame, n);
  wiredTxN++;
}
static void noteHeard(const uint8_t mac[6], int rssi, const uint8_t* body, int len, uint8_t via, float snr);
static void handleFrame(const RxFrame& f);
static void sniffOn();
static int8_t partnerRssi(uint32_t node, uint8_t via);
static void testAcked(uint32_t from, const ratcomms::Message& m, uint8_t via, uint32_t now);
static void blinkAcked(uint32_t from, const ratcomms::Message& m);
static void quickHeard(uint32_t node, uint8_t ch, uint32_t now);
static void quickLeft(uint32_t node);
static void cmdRadio(JsonDocument& q);
static void cmdRadioStat();
static void cmdRadioOff(JsonDocument& q);
static void cmdBlePower(JsonDocument& q);
static void blePowerOnMsg(uint32_t from, const ratcomms::Message& m);
static void cmdLora(JsonDocument& q);
static void cmdOta(const String& cmd, JsonDocument& q);
static bool otaBusy();
static void otaPoll(uint32_t now);
static void rxOtaOnMsg(uint32_t from, const ratcomms::Message& m, const uint8_t mac[6], uint32_t now);  // item 50: the RX side
static void relayAck(uint32_t from, const ratcomms::Message& m, const uint8_t mac[6], uint32_t now);    // item 50: the TX side
static void relayPoll(uint32_t now);
static void pipeOnMsg(uint32_t from, const ratcomms::Message& m, const uint8_t mac[6], uint32_t now);  // 0.49.0
static void pipePoll(uint32_t now);
static void cmdThrough(const String& cmd, JsonDocument& q);
static bool piped = false;  // running a phone's command that another board carried here (0.49.0)
static void cmdRxOta(const String& cmd, JsonDocument& q);
static void radioOffPoll(uint32_t now);
static void radioOffJson(JsonObject o);
static void applyRadioOff(uint8_t radio, uint32_t secs, const char* why);
static uint8_t btlinkFlags();
static void btPauseGroup(uint32_t now, const char* why);
static void btHeard(uint32_t now);
static void btPausedAck(uint32_t from, const ratcomms::Message& m);
static void btPoll(uint32_t now);
static void btJson(JsonObject o, uint32_t now);
static void cmdBtResume();
static bool btLinkActive();

static void restartAcked(uint32_t from, const ratcomms::Message& m);
static uint32_t restartAt = 0;  // asked to restart: this board restarts then (0 = not asked)
static void onDrop(const ratcomms::Drop& d, uint32_t now);
static void onDropTold(uint32_t from, const ratcomms::Message& m, uint32_t now);
static void keepBleOpen(uint32_t sec, uint32_t now);
static void sendBeat(uint32_t now, bool slowToo);
static void shutBle(uint32_t now);
static void onRangeMsg(uint32_t from, const ratcomms::Message& m, uint32_t now);
static void sendTime(uint32_t to, uint32_t now);
static void cmdTime(JsonDocument& q);
static void timeJson(JsonObject o, uint32_t now);
static uint32_t testHeardFrom = 0, testHeardAt = 0;  // the last link test from another board that we answered
static void ltOnHealth(uint32_t from, const ratcomms::Message& m, uint32_t now);
static SPIClass loraSpi(FSPI);
static SX1262* lora = nullptr;
static volatile bool loraIrq = false;
static bool loraUp = false;
static uint32_t loraTx = 0, loraRx = 0, loraBad = 0;
static float loraLastRssi = 0, loraLastSnr = 0;
static void IRAM_ATTR onLoraIrq() { loraIrq = true; }

static void startLora() {
  loraUp = false;
  radioFault = false;
  if (!useLora() || !cfg.hasGroup || bp.loraNss < 0) return;
  loraSpi.begin(bp.loraSck, bp.loraMiso, bp.loraMosi, bp.loraNss);
  if (!lora) lora = new SX1262(new Module(bp.loraNss, bp.loraDio1, bp.loraRst, bp.loraBusy, loraSpi));
  // 125 kHz, coding rate 4/5, private sync word, 16-symbol preamble, TCXO on DIO3
  int st = lora->begin(cfg.loraFreq, 125.0, cfg.loraSf, 5, 0x12, cfg.loraPower, 16, bp.loraTcxo, false);
  if (st != RADIOLIB_ERR_NONE) {
    logLine("LoRa start failed: " + String(st));
    radioFault = true;
    return;
  }
  lora->setDio2AsRfSwitch(true);
  lora->setCRC(true);
  lora->setDio1Action(onLoraIrq);
  loraIrq = false;
  lora->startReceive();
  loraUp = true;
  logLine("LoRa on " + String(cfg.loraFreq, 3) + " MHz, SF" + String(cfg.loraSf) + ", " + String(cfg.loraPower) + " dBm");
}

static void loraSend(const uint8_t* frame, size_t n) {
  if (!loraUp) return;
  lora->transmit((uint8_t*)frame, n);   // blocking: tens to hundreds of ms
  loraTx++;
  loraIrq = false;                      // that interrupt was "sent", not "received"
  lora->startReceive();
}

static void loraPoll() {
  if (!loraUp || !loraIrq) return;
  loraIrq = false;
  RxFrame f;
  size_t len = lora->getPacketLength();
  int st = (len > 0 && len <= ratcomms::MAX_FRAME) ? lora->readData(f.data, len) : -1;
  if (st == RADIOLIB_ERR_NONE) {
    f.len = (uint8_t)len;
    f.via = ratcomms::VIA_LORA;
    loraRx++;
    loraLastRssi = lora->getRSSI();
    loraLastSnr = lora->getSNR();
    if (len > 11 && f.data[0] == 'R' && f.data[1] == 'T') {
      uint8_t pseudo[6] = {'L', 'R', f.data[7], f.data[8], f.data[9], f.data[10]};  // LoRa has no MAC: use the node id
      noteHeard(pseudo, (int)loraLastRssi, f.data, len, 1, loraLastSnr);
    }
    handleFrame(f);
  } else {
    loraBad++;
  }
  lora->startReceive();
}

static void wireOnMsg(uint32_t from, const ratcomms::Message& m, uint8_t via);  // is the wire connected (0.39.0)
static void chanOnMsg(uint32_t from, const ratcomms::Message& m, uint32_t now);  // which channel is quietest (0.41.0)
static void chanSwitch(uint32_t now);
static bool chanBusy();
static bool relayRunning();
static bool otaAny();
static void chanPoll(uint32_t now);
static void cmdChanScan(JsonDocument& q);
static void cmdChanStat();

// A message meant for one board only: with separate keys, only that board gets a sealed copy.
static uint32_t directedTo(const ratcomms::Message& m) {
  switch (m.type) {
    case ratcomms::MSG_ACK:
    case ratcomms::MSG_HELLO_REPLY:
    case ratcomms::MSG_BLINK:
    case ratcomms::MSG_DROP:
    case ratcomms::MSG_RANGE:
    case ratcomms::MSG_BLE_OPEN:
    case ratcomms::MSG_SEQ:
    case ratcomms::MSG_RESTART:
    case ratcomms::MSG_RADIO:  // to 0 = every partner
    case ratcomms::MSG_TIME:   // to 0 = every partner (0.36.0)
    case ratcomms::MSG_RADIO_OFF:  // item 32
    case ratcomms::MSG_BTPAUSE:    // item 30, to 0 = every partner
    case ratcomms::MSG_OTA:        // item 50
    case ratcomms::MSG_OTA_ACK:
    case ratcomms::MSG_WIRE:       // 0.39.0
    case ratcomms::MSG_CHSCAN:     // 0.41.0
    case ratcomms::MSG_GW_ACK:     // 0.43.0
    case ratcomms::MSG_SITE:
    case ratcomms::MSG_CTL:        // 0.45.0
    case ratcomms::MSG_BLE_POWER:  // 0.47.0
    case ratcomms::MSG_PIPE:       // 0.49.0
      return m.to;
    default:
      return 0;
  }
}

// ---------- link drivers (0.36.0, links.h) ----------
// Each link: whether it's up, and how a frame goes out on it. Its speed, frame size and timings are in LINK_CAPS.
// Bluetooth between boards (next build list item 30) goes in here as the fourth.
struct LinkDriver {
  ratcomms::LinkId id;
  bool (*up)();
  void (*send)(const uint8_t* frame, size_t n);
};
static bool espnowUp() { return useEspNow() && espnowReady; }
static bool loraLinkUp() { return useLora(); }  // loraSend itself checks the radio started
static bool wiredLinkUp() { return wiredUp; }
static void chanHome();
static const uint8_t* oneRadio = nullptr;  // set while sending to one radio only (firmware pieces, 0.48.0)
static void espnowSend(const uint8_t* frame, size_t n) {
  chanHome();  // listening on another channel (0.41.0): back to the group's first, or nobody hears this
  static const uint8_t bcast[6] = {0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF};
  // Firmware pieces go straight to the one radio they're for (0.48.0): the chip sends a frame again by itself, within milliseconds, until
  // that radio says it has it. A frame for everybody goes out once and is gone. The frame itself is the same, sealed as ever.
  if (oneRadio) {
    bool known = esp_now_is_peer_exist(oneRadio);
    if (!known) {
      esp_now_peer_info_t peer = {};
      memcpy(peer.peer_addr, oneRadio, 6);
      peer.ifidx = WIFI_IF_STA;
      known = esp_now_add_peer(&peer) == ESP_OK;
    }
    if (known && esp_now_send(oneRadio, frame, n) == ESP_OK) return;
  }
  esp_now_send(bcast, frame, n);
}
// In this order: every message has always gone out on normal wireless first, then LoRa, then the cable.
static bool btUp();
static void btSend(const uint8_t* frame, size_t n);
static const LinkDriver LINKS[ratcomms::LINK_COUNT] = {
    {ratcomms::LINK_ESPNOW, espnowUp, espnowSend},
    {ratcomms::LINK_LORA, loraLinkUp, loraSend},
    {ratcomms::LINK_WIRED, wiredLinkUp, wiredSend},
    {ratcomms::LINK_BT, btUp, btSend},  // Bluetooth between boards (item 30), last: every older message order stays
};

// copies: normal wireless copies, loraCopies: LoRa copies. A cable doesn't drop frames: always one copy.
// links: a mask of the links it may go on (bit = LinkId); firmware passed to an RX goes on normal wireless only (item 50).
static void sendMessage(const ratcomms::Message& m, int copies, int loraCopies = 0, uint8_t links = 0xFF) {
  if (!cfg.hasGroup) return;
  int want[ratcomms::LINK_COUNT] = {copies, loraCopies, 1, copies};  // the Bluetooth link copies like normal wireless
  int total = 0;
  for (const LinkDriver& d : LINKS) {
    if (!d.up() || !(links >> d.id & 1)) want[d.id] = 0;
    total += want[d.id];
  }
  if (!total) return;
  uint8_t pt[ratcomms::MAX_PAYLOAD];
  size_t ptLen = ratcomms::encodeMessage(m, pt, sizeof pt);
  // Separate keys: one sealed copy per partner (only the one it's for, when it's for one board).
  uint32_t to[ratcomms::PairTable::MAX];
  int nTo = 0;
  bool pairMode = usesPairs();
  if (pairMode) {
    uint32_t dest = directedTo(m);
    if (dest) {
      uint8_t k[32];
      if (pairs.keyFor(dest, k)) to[nTo++] = dest;
      memset(k, 0, 32);
    } else {
      nTo = pairs.recipients(to, ratcomms::PairTable::MAX);
    }
  }
  bool old = !cfg.encrypt || !pairMode || cfg.hasOld;  // the old shared key, while partners still need it
  if (!old && !nTo) return;
  statSent++;
  int per = ratcomms::pairFits(ptLen);
  for (const LinkDriver& d : LINKS) {
    const ratcomms::LinkCaps& cap = ratcomms::LINK_CAPS[d.id];
    for (int c = 0; c < want[d.id]; c++) {
      // Every copy is a fresh frame (fresh counter); the event seq dedupes.
      static uint8_t frames[1 + (ratcomms::PairTable::MAX + 1) / 2][ratcomms::MAX_FRAME];  // off the stack
      size_t lens[1 + (ratcomms::PairTable::MAX + 1) / 2];
      int nf = 0;
      ratcomms::Header h;
      memcpy(h.group, cfg.group, 4);
      h.sender = nodeId;
      for (int at = 0; per > 0 && at < nTo && nf < (int)(sizeof lens / sizeof lens[0]); at += per) {
        int n = nTo - at < per ? nTo - at : per;
        uint8_t keys[ratcomms::PairTable::MAX][32];
        bool ok = true;
        for (int j = 0; j < n; j++) ok &= pairs.keyFor(to[at + j], keys[j]);
        h.counter = nextCounter();
        lens[nf] = ok ? ratcomms::sealPair(h, to + at, keys, n, pt, ptLen, frames[nf], ratcomms::MAX_FRAME) : 0;
        memset(keys, 0, sizeof keys);
        if (lens[nf]) nf++;
      }
      // The old shared-key copy goes last, so a moved board hears its own copy first and counts it.
      if (old && nf < (int)(sizeof lens / sizeof lens[0])) {
        h.counter = nextCounter();
        lens[nf] = cfg.encrypt ? ratcomms::seal(cfg.key, h, pt, ptLen, frames[nf], ratcomms::MAX_FRAME)
                               : ratcomms::sealPlain(h, pt, ptLen, frames[nf], ratcomms::MAX_FRAME);
        if (lens[nf]) nf++;
      }
      for (int f = 0; f < nf; f++) {
        if (lens[f] > cap.maxFrame) continue;  // never more than the link carries (every link takes MAX_FRAME today)
        d.send(frames[f], lens[f]);
        if (f + 1 < nf && cap.frameGapMs) delay(cap.frameGapMs);
      }
      if (c + 1 < want[d.id] && (cap.copyGapMs || cap.copyJitterMs))
        delay(cap.copyGapMs + (cap.copyJitterMs ? esp_random() % cap.copyJitterMs : 0));  // don't collide with the other copy
    }
  }
}

// Ask the other boards to prove they're live since this power-up (fresh frame echoing our random nonce).
static void askHello(uint32_t now) {
  bool quick = (useEspNow() && espnowReady) || wiredUp;
  uint32_t gap = quick ? 1000 : 10000;  // LoRa is slow and shared
  if (helloAt && now - helloAt < gap) return;
  helloAt = now | 1;
  ratcomms::Message m;
  m.type = ratcomms::MSG_HELLO;
  m.nonce = bootNonce;
  sendMessage(m, 1, 1);
}

// Recent input changes, ours and the other boards', with the time they happened: the app reads them
// to write down a switch combo. {"cmd":"edges","from":N,"quiet":true}
struct Edge {
  uint32_t src, at;
  uint8_t in;
  bool on;
};
static const int MAX_EDGES = 64;
static Edge edges[MAX_EDGES];
static uint32_t edgeN = 0;      // total so far; the ring holds the last MAX_EDGES

static void noteEdge(uint32_t src, uint8_t in, bool on) {
  Edge& e = edges[edgeN++ % MAX_EDGES];
  e.src = src;
  e.at = millis();
  e.in = in;
  e.on = on;
}
static void noteMask(uint32_t src, bool known, uint16_t before, uint16_t after) {
  if (!known) return;
  for (int i = 0; i < 16; i++)
    if (((before ^ after) >> i) & 1) noteEdge(src, i + 1, (after >> i) & 1);
}

static void cmdEdges(JsonDocument& q) {
  uint32_t from = q["from"] | 0u;
  if (q["quiet"] | false) quietUntil = (millis() + 2500) | 1;
  else quietUntil = 0;
  if (from > edgeN) from = edgeN;
  if (edgeN - from > (uint32_t)MAX_EDGES) from = edgeN - MAX_EDGES;
  JsonDocument d;
  d["ok"] = true;
  d["next"] = edgeN;
  d["now"] = millis();
  JsonArray a = d["edges"].to<JsonArray>();
  for (uint32_t i = from; i < edgeN; i++) {
    const Edge& e = edges[i % MAX_EDGES];
    JsonObject x = a.add<JsonObject>();
    x["src"] = idHex(e.src);
    x["in"] = e.in;
    x["on"] = e.on;
    x["t"] = e.at;
  }
  JsonObject m = d["now_on"].to<JsonObject>();  // input bits of every board we can hear, and ours
  m[idHex(nodeId)] = inputMaskRaw();
  for (int i = 0; i < cfg.nMap; i++) {
    uint16_t v;
    if (router.inputs(cfg.map[i].src, v)) m[idHex(cfg.map[i].src)] = v;
  }
  reply(d);
}

// A partner spoke with the key we share. Once every partner the app listed has, the old shared group key
// goes: nothing can open or fake a frame for this board with it any more.
static void pairHeard(uint32_t node) {
  if (pairs.heard(node)) savePl();
  if (!cfg.hasOld || !pairs.allListedHeard()) return;
  cfg.hasOld = false;
  memset(cfg.key, 0, 32);
  saveConfig();
  logLine("Every partner now uses its own key: the old shared group key is gone");
}

// This board acts on that input of ours: remembered, so the first press after a restart waits for it too.
static void pairCh(uint32_t node, uint8_t ch) {
  uint16_t bit = 1u << (ch - 1);
  int i = pairs.find(node);
  if (i >= 0 && (pairs.at(i).ch & bit)) return;
  if (i >= 0) pairs.addCh(node, bit);
  else if (!pairs.add(node, nullptr, bit, false)) return;
  savePl();
}

// Pairing sequence hashes the TXs told us (salted, never the sequence itself), for replacing a dead board.
struct SqRec {
  uint32_t src;
  uint8_t state;
  uint8_t salt[16];
  uint8_t hash[32];
  uint8_t pad[3];
};
static const int MAX_SQ = ratcomms::PairTable::MAX;  // a TX may hear one from each of its receivers
static int sqLoad(SqRec* r) {
  size_t nb = prefs.getBytesLength("sqh");
  if (!nb || nb % sizeof(SqRec) || nb > sizeof(SqRec) * MAX_SQ) return 0;
  prefs.getBytes("sqh", r, nb);
  return (int)(nb / sizeof(SqRec));
}
static void seqStore(uint32_t src, const ratcomms::Message& m) {
  if (m.value != ratcomms::SEQ_NONE && m.value != ratcomms::SEQ_HASH) return;
  SqRec r[MAX_SQ];
  int n = sqLoad(r), at = -1;
  for (int i = 0; i < n; i++)
    if (r[i].src == src) at = i;
  if (!ratcomms::seqTake(at >= 0, at >= 0 ? r[at].state : 0, m.value)) return;
  SqRec x = {};
  x.src = src;
  x.state = m.value;
  if (m.value == ratcomms::SEQ_HASH) {
    memcpy(x.salt, m.salt, 16);
    memcpy(x.hash, m.hash, 32);
  }
  if (at >= 0 && memcmp(&r[at], &x, sizeof x) == 0) return;  // same as before: don't wear the flash
  if (at < 0) {
    if (n >= MAX_SQ) {  // full: drop the oldest
      memmove(r, r + 1, sizeof(SqRec) * (MAX_SQ - 1));
      n--;
    }
    at = n++;
  }
  r[at] = x;
  prefs.putBytes("sqh", r, n * sizeof(SqRec));
}
// Tell one partner (or every one, to = 0) this board's pairing sequence hash, under the key we share. An RX speaks
// up only when it has one: whether the job has none is the TX's to say.
static void seqTell(uint32_t to) {
  if (!usesPairs() || (cfg.nIn == 0 && !seqHave)) return;
  ratcomms::Message q;
  q.type = ratcomms::MSG_SEQ;
  q.value = seqHave ? ratcomms::SEQ_HASH : ratcomms::SEQ_NONE;
  if (seqHave) {
    memcpy(q.salt, seqSalt, 16);
    memcpy(q.hash, seqMine, 32);
  }
  if (to) {
    q.to = to;
    sendMessage(q, 1, 1);
    return;
  }
  for (int i = 0; i < pairs.count(); i++) {
    q.to = pairs.at(i).node;
    sendMessage(q, 1, 1);
  }
}

// The replay table is full and a board it doesn't know has proved it holds our key: forget one that isn't a partner any
// more (not in the wiring, not on the app's list, not heard lately). A partner is never forgotten.
// Forgets a sender's message counter safely: it has to prove itself live again, against a new random number, so nothing recorded
// from it earlier this power-up can be played back. Boards already proved live aren't affected.
static void dropSender(uint32_t id) {
  replay.drop(id);
  live.drop(id);
  bootNonce = esp_random() | 1;
}
static void makeRoom() {
  uint32_t now = millis();
  for (int i = 0; i < replay.count(); i++) {
    uint32_t id = replay.at(i);
    bool keep = pairs.find(id) >= 0;
    for (int k = 0; k < cfg.nMap; k++) keep |= cfg.map[k].src == id;
    for (int k = 0; k < partners.count(); k++) keep |= partners.at(k).node == id && !partners.gone(partners.at(k), now);
    if (keep) continue;
    dropSender(id);
    return;
  }
}

// ---------- telling a gateway (0.43.0) ----------
// A gateway (RatGW) only shares keys with TXs, so a TX tells it about the boards that only talk to the TX: heard or not, what's on, and once
// an hour how they are. Nothing here runs, and no message is any different, in a group without a gateway.
static const int MAX_GW = 4;
static uint32_t gwNodes[MAX_GW];
static int nGw = 0;
static bool groupGw = false;      // a TX we listen to says the group has a gateway
struct FarBoard {
  ratcomms::SiteEntry e;
  bool told = false;
};
static FarBoard far_[ratcomms::PairTable::MAX];
static int nFar = 0;
static bool farDirty = false;

static bool isGateway() { return cfg.role == "GW"; }
static bool gwPartner(uint32_t node) {
  for (int i = 0; i < nGw; i++)
    if (gwNodes[i] == node) return true;
  return false;
}
static bool gwAround() { return !isGateway() && (nGw > 0 || groupGw); }
static void gwLoad() {
  size_t nb = prefs.isKey("gwn") ? prefs.getBytesLength("gwn") : 0;
  if (!nb || nb % 4 || nb > sizeof gwNodes) return;
  prefs.getBytes("gwn", gwNodes, nb);
  nGw = (int)(nb / 4);
}
static void gwSave() {
  if (nGw) prefs.putBytes("gwn", gwNodes, nGw * 4);
  else if (prefs.isKey("gwn")) prefs.remove("gwn");
}
// A partner says it's a gateway, under the key only the two of us share.
static void gwLearn(uint32_t node) {
  if (gwPartner(node) || nGw >= MAX_GW) return;
  gwNodes[nGw++] = node;
  gwSave();
  farDirty = true;
  logLine("Board " + idHex(node) + " is a gateway: telling it what this board hears");
}
static FarBoard* farGet(uint32_t node) {
  for (int i = 0; i < nFar; i++)
    if (far_[i].e.node == node) return &far_[i];
  if (nFar >= (int)(sizeof far_ / sizeof far_[0])) return nullptr;
  far_[nFar] = FarBoard();
  far_[nFar].e.node = node;
  return &far_[nFar++];
}
static void ctlSet(uint32_t gw, bool on);
static void gwForget(uint32_t node) {
  ctlSet(node, false);
  for (int i = 0; i < nGw; i++)
    if (gwNodes[i] == node) {
      for (int k = i + 1; k < nGw; k++) gwNodes[k - 1] = gwNodes[k];
      nGw--;
      gwSave();
      break;
    }
  for (int i = 0; i < nFar; i++)
    if (far_[i].e.node == node) {
      for (int k = i + 1; k < nFar; k++) far_[k - 1] = far_[k];
      nFar--;
      break;
    }
}
static void farBeat(uint32_t node, const ratcomms::Message& m) {
  if (!nGw || gwPartner(node)) return;
  FarBoard* b = farGet(node);
  if (!b) return;
  ratcomms::SiteEntry was = b->e;
  b->e.flags |= ratcomms::SE_BEAT;
  b->e.inputs = m.inputs;
  b->e.uptime = m.uptime;
  b->e.start = m.start;
  if (m.flags3 & ratcomms::HB3_OUTPUTS) {
    b->e.flags |= ratcomms::SE_OUTPUTS;
    b->e.outputs = m.outputs;
  }
  farDirty |= was.inputs != b->e.inputs || was.outputs != b->e.outputs || was.uptime > b->e.uptime + 5 || was.flags != b->e.flags;
}
static void farOutputs(uint32_t node, uint16_t outs) {
  if (!nGw || gwPartner(node)) return;
  FarBoard* b = farGet(node);
  if (!b) return;
  farDirty |= b->e.outputs != outs || !(b->e.flags & ratcomms::SE_OUTPUTS);
  b->e.outputs = outs;
  b->e.flags |= ratcomms::SE_OUTPUTS;
}
static void farHealth(uint32_t node, const ratcomms::Message& m) {
  if (!nGw || gwPartner(node)) return;
  FarBoard* b = farGet(node);
  if (!b) return;
  b->e.temp = m.temp;
  b->e.heapKb = m.heapKb;
  b->e.flags |= ratcomms::SE_HEALTH;
}
static void farValues(uint32_t node, const ratcomms::Message& m) {
  static uint32_t at = 0;
  uint32_t now = millis();
  if (!nGw || gwPartner(node) || !m.nVal || now - at < 1000) return;
  at = now;
  ratcomms::Message s;
  s.type = ratcomms::MSG_SITE;
  s.value = ratcomms::SITE_VALUES;
  for (int i = 0; i < 4; i++) s.otaData[i] = (uint8_t)(node >> (8 * i));
  s.otaN = 4;
  for (int i = 0; i < m.nVal; i++) {
    s.otaData[s.otaN] = m.valCh[i];
    for (int k = 0; k < 4; k++) s.otaData[s.otaN + 1 + k] = (uint8_t)((uint32_t)m.val[i] >> (8 * k));
    s.otaN += 5;
  }
  for (int g = 0; g < nGw; g++) {
    s.to = gwNodes[g];
    sendMessage(s, 1, 0);
  }
}
// Something changed: told within a fraction of a second, twice in case one is lost. Everything again every 30 s.
static void farPoll(uint32_t now) {
  static uint32_t sentAt = 0;
  if (!nGw || !cfg.hasGroup || isGateway()) return;
  for (int i = 0; i < partners.count(); i++) {
    const ratcomms::Partner& p = partners.at(i);
    if (gwPartner(p.node)) continue;
    FarBoard* b = farGet(p.node);
    if (!b) continue;
    uint8_t f = b->e.flags;
    if (partners.gone(p, now)) b->e.flags &= ~ratcomms::SE_HEARD;
    else b->e.flags |= ratcomms::SE_HEARD;
    farDirty |= f != b->e.flags;
  }
  if (sentAt && (int32_t)(now - sentAt) < (farDirty ? 150 : 30000)) return;
  bool copies = farDirty;
  farDirty = false;
  sentAt = now | 1;
  for (int at = 0; at < nFar; at += ratcomms::SITE_PER_FRAME) {
    ratcomms::Message s;
    s.type = ratcomms::MSG_SITE;
    s.value = ratcomms::SITE_BOARDS;
    for (int i = at; i < nFar && i < at + ratcomms::SITE_PER_FRAME; i++) {
      ratcomms::siteEntryPut(far_[i].e, s.otaData + s.otaN);
      s.otaN += ratcomms::SITE_ENTRY;
    }
    for (int g = 0; g < nGw; g++) {
      s.to = gwNodes[g];
      sendMessage(s, copies ? 2 : 1, 0);
    }
  }
}

// ---------- switching an output for a gateway (0.45.0, item 57) ----------
// Gateway -> TX -> RX, and the answer back the same way. The TX only passes it on when control was turned on at the TX itself, for that
// gateway, by cable or signed Bluetooth: nothing on the network can turn it on. One at a time, nothing waits for later.
static uint32_t ctlGw[MAX_GW];   // gateways that may ask
static int nCtl = 0;
static bool isVehicle();
struct CtlAsk {
  bool on = false;
  uint32_t gw = 0, node = 0, at = 0, next = 0;
  uint16_t gwSeq = 0, seq = 0;
  uint8_t ch = 0, value = 0, tries = 0;
};
static CtlAsk ctlAsk;
struct CtlDone {  // the last answer, for a copy of the same ask
  uint32_t from = 0, at = 0;
  uint16_t seq = 0;
  uint8_t result = 0;
  bool used = false;
};
static CtlDone ctlDone;
static void ctlLoad() {
  size_t nb = prefs.isKey("gwc") ? prefs.getBytesLength("gwc") : 0;
  if (!nb || nb % 4 || nb > sizeof ctlGw) return;
  prefs.getBytes("gwc", ctlGw, nb);
  nCtl = (int)(nb / 4);
}
static bool ctlAllowed(uint32_t gw) {
  for (int i = 0; i < nCtl; i++)
    if (ctlGw[i] == gw) return cfg.encrypt && !isVehicle() && gwPartner(gw);
  return false;
}
static void ctlSet(uint32_t gw, bool on) {
  int k = 0;
  for (int i = 0; i < nCtl; i++)
    if (ctlGw[i] != gw) ctlGw[k++] = ctlGw[i];
  nCtl = k;
  if (on && nCtl < MAX_GW) ctlGw[nCtl++] = gw;
  if (nCtl) prefs.putBytes("gwc", ctlGw, nCtl * 4);
  else if (prefs.isKey("gwc")) prefs.remove("gwc");
}
static void ctlSay(uint32_t to, uint16_t seq, uint32_t node, uint8_t ch, uint8_t result) {
  ratcomms::Message a;
  a.type = ratcomms::MSG_CTL;
  a.to = to;
  a.eventSeq = seq;
  a.flags = ratcomms::CTL_ANSWER;
  a.node = node;
  a.channel = ch;
  a.value = result;
  sendMessage(a, 2, 0);
}
static void ctlFinish(uint32_t to, uint16_t seq, uint32_t node, uint8_t ch, uint8_t result, uint32_t now) {
  ctlDone = {to, now, seq, result, true};
  ctlSay(to, seq, node, ch, result);
}
// This board's own output.
static uint8_t ctlHere(uint8_t ch, bool on, uint32_t now) {
  bool ours = false;
  for (int i = 0; i < cfg.nOut; i++) ours |= cfg.out[i].ch == ch;
  if (!ours || isVehicle()) return ratcomms::CTL_CANT;
  if (ghostLocked(ch) || quiet()) return ratcomms::CTL_STOPPED;  // locked by its switch sequence
  ratcomms::Router::Remote r = router.remote(ch, on, now);
  if (on && r == ratcomms::Router::REM_OK) outLog.asked(ch, ratcomms::OutLog::BY_AI, 0, 0, now);
  router.tick(now);
  writeOutputs();
  return r == ratcomms::Router::REM_OK ? ratcomms::CTL_DONE : r == ratcomms::Router::REM_CANT ? ratcomms::CTL_CANT
         : r == ratcomms::Router::REM_PULSE ? ratcomms::CTL_PULSE : ratcomms::CTL_STOPPED;
}
static void ctlOnMsg(uint32_t from, const ratcomms::Message& m, uint32_t now) {
  if (m.flags == ratcomms::CTL_ANSWER) {
    if (ctlAsk.on && from == ctlAsk.node && m.eventSeq == ctlAsk.seq) {
      ctlAsk.on = false;
      ctlFinish(ctlAsk.gw, ctlAsk.gwSeq, ctlAsk.node, ctlAsk.ch, m.value, now);
    }
    return;
  }
  if (ctlDone.used && ctlDone.from == from && ctlDone.seq == m.eventSeq && now - ctlDone.at < 30000)  // the same ask again: the same answer, nothing done twice
    return ctlSay(from, m.eventSeq, m.node, m.channel, ctlDone.result);
  if (gwPartner(from)) {
    if (!ctlAllowed(from)) return ctlFinish(from, m.eventSeq, m.node, m.channel, ratcomms::CTL_OFF, now);
    if (ctlAsk.on) {
      if (ctlAsk.gw != from || ctlAsk.gwSeq != m.eventSeq) ctlSay(from, m.eventSeq, m.node, m.channel, ratcomms::CTL_BUSY);
      return;
    }
    if (m.node == nodeId) return ctlFinish(from, m.eventSeq, m.node, m.channel, ctlHere(m.channel, m.value, now), now);
    bool here = false;
    for (int i = 0; i < partners.count(); i++) here |= partners.at(i).node == m.node && !partners.gone(partners.at(i), now);
    if (!here || gwPartner(m.node)) return ctlFinish(from, m.eventSeq, m.node, m.channel, ratcomms::CTL_GONE, now);
    ctlAsk = CtlAsk();
    ctlAsk.on = true;
    ctlAsk.gw = from;
    ctlAsk.gwSeq = m.eventSeq;
    ctlAsk.node = m.node;
    ctlAsk.ch = m.channel;
    ctlAsk.value = m.value ? 1 : 0;
    ctlAsk.seq = (uint16_t)esp_random();
    ctlAsk.at = ctlAsk.next = now;
    return;
  }
  // From another board: only one this board listens to (its TX).
  bool mine = false;
  for (int i = 0; i < cfg.nMap; i++) mine |= cfg.map[i].src == from;
  if (!mine || m.node != nodeId) return;
  ctlFinish(from, m.eventSeq, m.node, m.channel, ctlHere(m.channel, m.value, now), now);
}
static void ctlPoll(uint32_t now) {
  if (!ctlAsk.on || (int32_t)(now - ctlAsk.next) < 0) return;
  if (ctlAsk.tries >= 8 || now - ctlAsk.at > 2500) {  // two and a half seconds in all: after that it's too old to run
    ctlAsk.on = false;
    return ctlFinish(ctlAsk.gw, ctlAsk.gwSeq, ctlAsk.node, ctlAsk.ch, ratcomms::CTL_GONE, now);
  }
  ctlAsk.tries++;
  ctlAsk.next = now + 250;
  ratcomms::Message m;
  m.type = ratcomms::MSG_CTL;
  m.to = m.node = ctlAsk.node;
  m.eventSeq = ctlAsk.seq;
  m.flags = ratcomms::CTL_ASK;
  m.channel = ctlAsk.ch;
  m.value = ctlAsk.value;
  sendMessage(m, 1, 0);
}

static void handleFrame(const RxFrame& f) {
  if (!cfg.hasGroup) return;
  ratcomms::Header h;
  uint8_t pt[ratcomms::MAX_PAYLOAD];
  int n = -1;
  bool viaPair = false;
  if (!cfg.encrypt) {
    n = ratcomms::openPlain(cfg.group, f.data, f.len, h, pt, sizeof pt);
  } else if (f.len > 2 && f.data[2] == ratcomms::VERSION_PAIR) {
    // Separate keys: only our own section, with the key we share with the sender.
    if (usesPairs()) n = ratcomms::openPair(cfg.group, nodeId, pairKeyCb, nullptr, f.data, f.len, h, pt, sizeof pt);
    viaPair = n >= 0;
  } else if (cfg.hasOld) {
    n = ratcomms::open(cfg.key, cfg.group, f.data, f.len, h, pt, sizeof pt);
    // A board that has spoken with its own key never needs the old one again: a copy under the old key
    // could be faked by anyone holding it.
    if (n >= 0 && usesPairs()) {
      int at = pairs.find(h.sender);
      if (at >= 0 && pairs.at(at).heard) n = -1;
    }
  }
  if (n < 0 || h.sender == nodeId) return;  // not ours, forged, or our own echo
  if (viaPair) pairHeard(h.sender);
  if (replay.full() && !replay.has(h.sender)) makeRoom();
  if (!replay.accept(h.sender, h.counter)) return;
  ratcomms::Message m;
  if (!ratcomms::decodeMessage(pt, n, m)) return;
  uint32_t now = millis();
  statRecv++;
  if (f.via == ratcomms::VIA_ESPNOW) quickHeard(h.sender, f.ch, now);  // a partner on this channel (finding the group, 0.34.0)
  if (m.type == ratcomms::MSG_SEQ) {  // only from a partner, only under our shared key; from a receiver only "I have one"
    if (viaPair && m.to == nodeId && (router.hasSource(h.sender) || m.value == ratcomms::SEQ_HASH)) seqStore(h.sender, m);
    return;
  }
  if (m.type == ratcomms::MSG_BLINK) {  // the app wants to find this board
    if (m.to != nodeId) return;
    findBlinkUntil = (now + (m.age ? m.age : 3000)) | 1;
    if (m.hasRgb) for (int i = 0; i < 3; i++) findRgb[i] = (uint8_t)(m.rgb[i] * 45 / 255);
    else findRgb[0] = findRgb[1] = findRgb[2] = 45;
    if (m.eventSeq) {  // it wants to know we got it
      ratcomms::Message a;
      a.type = ratcomms::MSG_ACK;
      a.to = h.sender;
      a.eventSeq = m.eventSeq;
      a.rssi = partnerRssi(h.sender, f.via);
      a.via = f.via;
      sendMessage(a, 1, 1);
    }
    return;
  }
  if (m.type == ratcomms::MSG_HELLO) {  // a board just powered up: prove we're live with a fresh frame
    ratcomms::Message r;
    r.type = ratcomms::MSG_HELLO_REPLY;
    r.to = h.sender;
    r.nonce = m.nonce;
    sendMessage(r, 1, 1);
    if (viaPair) seqTell(h.sender);
    return;
  }
  if (m.type == ratcomms::MSG_HELLO_REPLY) {
    if (m.to == nodeId && m.nonce == bootNonce && !live.has(h.sender)) {
      live.add(h.sender);
      missingWatch.heard(h.sender, now);
      if (viaPair) seqTell(h.sender);
      logLine("Board " + idHex(h.sender) + " answered this power-up's handshake");
      if (!linkMs) {
        linkMs = now | 1;
        sendBeat(now, true);  // tell them we're back straight away
      }
    }
    return;
  }
  bool trusted = !cfg.encrypt || live.has(h.sender);
  if (!trusted) askHello(now);
  if (trusted) missingWatch.heard(h.sender, now);
  if (m.type == ratcomms::MSG_AWAY) {  // a firmware update coming, or wiped: not missing
    if (trusted) {
      missingWatch.away(h.sender, m.age, now);
      if (m.age == ratcomms::MissingWatch::AWAY_LEFT) {
        logLine("Board " + idHex(h.sender) + " left the group (wiped)");
        quickLeft(h.sender);  // not looked for on other channels any more
        acks.forget(h.sender);
        gwForget(h.sender);
        gwOnLeft(h.sender);
        dropSender(h.sender);  // its slot is free for another board (0.42.0)
      }
    }
    return;
  }
  if (trusted && !linkMs) linkMs = now | 1;
  if (trusted && f.via == ratcomms::VIA_BTLINK) btHeard(now);  // item 30: the safety net is done after the first good link
  bool quickLink = f.via != ratcomms::VIA_LORA;
  if (trusted && m.type != ratcomms::MSG_HEARTBEAT) partners.onOther(h.sender, quickLink, now);
  if (m.type == ratcomms::MSG_ACK) {
    if (m.to == nodeId && trusted) {
      if (m.channel) farOutputs(h.sender, m.outputs);
      bool waited = acks.onAck(m.eventSeq, m.channel, m.value, h.sender);  // every RX that acts on it, not just the first
      if (waited && m.channel >= 1 && m.channel <= 16) pairCh(h.sender, m.channel);  // remembered through a restart
      testAcked(h.sender, m, f.via, now);
      blinkAcked(h.sender, m);
      restartAcked(h.sender, m);
      if (m.channel == 0) radioJob.acked(h.sender, m.eventSeq);
      if (m.channel == 0) btPausedAck(h.sender, m);
    }
    return;
  }
  if (m.type == ratcomms::MSG_OTA) {
    // Item 50: new firmware from the TX. Only for us, only encrypted, only over normal wireless, only from a board proved
    // live this power-up that this board listens to (its TX), so another board of the group can't update it.
    if (m.to != nodeId || !cfg.encrypt || !trusted || f.via != ratcomms::VIA_ESPNOW) return;
    bool mine = false;
    for (int i = 0; i < cfg.nMap; i++) mine |= cfg.map[i].src == h.sender;
    if (!mine) return;
    rxOtaOnMsg(h.sender, m, f.mac, now);
    return;
  }
  if (m.type == ratcomms::MSG_WIRE) {
    if (m.to == nodeId && trusted) wireOnMsg(h.sender, m, f.via);
    return;
  }
  if (m.type == ratcomms::MSG_CHSCAN) {
    if (m.to == nodeId && trusted && cfg.encrypt) chanOnMsg(h.sender, m, now);
    return;
  }
  if (m.type == ratcomms::MSG_GW_ACK) return;  // written down by the gateway: nobody's answer, nothing waits for it
  if (m.type == ratcomms::MSG_CTL) {  // only under the key the two boards share, from a board proved live this power-up
    if (m.to != nodeId || !trusted || !cfg.encrypt || !viaPair) return;
    if (isGateway()) gwOnCtl(h.sender, m, now);
    else ctlOnMsg(h.sender, m, now);
    return;
  }
  if (m.type == ratcomms::MSG_SITE) {
    if (m.to == nodeId && trusted && cfg.encrypt && isGateway()) gwOnSite(h.sender, m, now);
    return;
  }
  if (m.type == ratcomms::MSG_OTA_ACK) {
    if (m.to == nodeId && trusted && f.via == ratcomms::VIA_ESPNOW) relayAck(h.sender, m, f.mac, now);
    return;
  }
  if (m.type == ratcomms::MSG_BTPAUSE) {
    // Item 30: Interrupt Bluetooth comms from the TX. Only for us or everyone, only encrypted, only from a board proved
    // live this power-up. Answered, then the link pauses here too and a phone can connect for so long.
    if ((m.to && m.to != nodeId) || !cfg.encrypt || !trusted || !btLinkActive()) return;
    ratcomms::Message a;
    a.type = ratcomms::MSG_ACK;
    a.to = h.sender;
    a.eventSeq = m.eventSeq;
    a.via = f.via;
    sendMessage(a, 2, 0);
    if (!m.age) btGate.resume();
    else if (!pauseAfter) {
      pauseAfter = (now + 500) | 1;  // after the answer has gone out
      pauseWhy = "the TX's Interrupt Bluetooth comms";
    }
    return;
  }
  if (m.type == ratcomms::MSG_RESTART) {
    // Only for us, only encrypted, only from a board proved live this power-up. Not in the first 10 s after
    // power-up: resends of the same ask (when our answer was lost) must not restart it twice.
    if (m.to != nodeId || !cfg.encrypt || !trusted || now < 10000 || restartAt) return;
    String key = "rc" + idHex(h.sender);
    prefs.putULong64(key.c_str(), h.counter);  // this frame can't be played back after the restart
    ratcomms::Message a;
    a.type = ratcomms::MSG_ACK;
    a.to = h.sender;
    a.eventSeq = m.eventSeq;
    a.rssi = partnerRssi(h.sender, f.via);
    a.via = f.via;
    sendMessage(a, 2, 1);
    logLine("Board " + idHex(h.sender) + " asked this board to restart");
    restartAt = (now + 400) | 1;  // time for the answer to go out
    return;
  }
  if (m.type == ratcomms::MSG_RADIO) {
    // The whole group moves at a set moment (0.34.0). Only for us or everyone, only encrypted, only from a board
    // proved live this power-up. Every copy is answered, so the board asking knows who has it.
    if ((m.to && m.to != nodeId) || !cfg.encrypt || !trusted) return;
    if (m.channel > ratcomms::CHANNEL_MAX || m.value > ratcomms::RADIO_LR_KEEP || m.age > 30000) return;
    ratcomms::Message a;
    a.type = ratcomms::MSG_ACK;
    a.to = h.sender;
    a.eventSeq = m.eventSeq;
    a.rssi = partnerRssi(h.sender, f.via);
    a.via = f.via;
    sendMessage(a, 1, f.via == ratcomms::VIA_LORA ? 1 : 0);
    if (radioJob.state() == ratcomms::RadioJob::ASKING) return;  // this board is moving the group itself
    bool loraOk = (!m.loraKhz || (m.loraKhz >= 137000 && m.loraKhz <= 1020000)) && (!m.loraSf || (m.loraSf >= 7 && m.loraSf <= 12)) &&
                  (!m.loraDbm || (m.loraDbm >= -9 && m.loraDbm <= 22));
    if (!loraOk) return;
    if (radioWait.take(h.sender, m.eventSeq, m.channel, m.value, m.age, now)) {
      waitLora.khz = m.loraKhz;
      waitLora.sf = m.loraSf;
      waitLora.dbm = m.loraDbm;
      logLine("Board " + idHex(h.sender) + " moves the group" + (m.channel ? " to channel " + String(m.channel) : String("")) +
              (m.value == ratcomms::RADIO_LR_KEEP ? "" : m.value ? ", long range on" : ", long range off") +
              (m.loraKhz || m.loraSf || m.loraDbm ? ", new LoRa settings" : "") + " in " + String(m.age / 1000) + " s");
    }
    return;
  }
  if (m.type == ratcomms::MSG_RADIO_OFF) {
    // Item 32: a radio off for a time. Only for us, only encrypted, only from a board proved live this power-up.
    if (m.to != nodeId || !cfg.encrypt || !trusted) return;
    if (m.value != ratcomms::RADIO_WIFI && m.value != ratcomms::RADIO_BLE) return;
    if (m.secs && (m.secs < ratcomms::RADIO_OFF_MIN_S || m.secs > ratcomms::RADIO_OFF_MAX_S)) return;
    ratcomms::Message a;
    a.type = ratcomms::MSG_ACK;
    a.to = h.sender;
    a.eventSeq = m.eventSeq;
    a.via = f.via;
    sendMessage(a, 1, f.via == ratcomms::VIA_LORA ? 1 : 0);
    applyRadioOff(m.value, m.secs, ("board " + idHex(h.sender)).c_str());
    return;
  }
  if (m.type == ratcomms::MSG_PIPE) {  // carried for a phone: signed for the board it's for, so who carried it doesn't matter
    if (m.to == nodeId && trusted && cfg.encrypt && f.via == ratcomms::VIA_ESPNOW) pipeOnMsg(h.sender, m, f.mac, now);
    return;
  }
  if (m.type == ratcomms::MSG_BLE_POWER) {
    if (m.to == nodeId && cfg.encrypt && trusted) blePowerOnMsg(h.sender, m);
    return;
  }
  if (m.type == ratcomms::MSG_BLE_OPEN) {
    // Only from our own boards, proved live this power-up, and never past a pairing lock.
    if ((m.to && m.to != nodeId) || !cfg.encrypt || !trusted) return;
    uint32_t sec = m.minutes ? m.minutes * 60u : m.age;  // minutes: longer than an hour (0.35.0)
    if (!sec) shutBle(now);
    else keepBleOpen(sec, now);  // past the pairing lock too (0.34.1)
    return;
  }
  if (m.type == ratcomms::MSG_RANGE) {
    if (m.to == nodeId && trusted) onRangeMsg(h.sender, m, now);
    return;
  }
  if (m.type == ratcomms::MSG_HEALTH) {
    if (trusted) {
      farHealth(h.sender, m);
      if (isGateway()) gwOnHealth(h.sender, m, now);
      ltOnHealth(h.sender, m, now);
    }
    return;
  }
  if (m.type == ratcomms::MSG_WATCH) {
    if (trusted) {
      uint32_t until = (now + (m.age > 60 ? 60 : m.age) * 1000u) | 1;
      if (!watchUntil || (int32_t)(until - watchUntil) > 0) watchUntil = until;
    }
    return;
  }
  if (m.type == ratcomms::MSG_DROP) {
    if (m.to == nodeId && trusted) onDropTold(h.sender, m, now);
    return;
  }
  if (m.type == ratcomms::MSG_VALUE) {  // sensor readings (0.36.0): like check-ins, only from a board proved live
    if (!trusted) return;
    for (int i = 0; i < m.nVal; i++) router.onValue(h.sender, m.valCh[i], m.val[i], now);
    farValues(h.sender, m);
    if (isGateway()) gwOnValues(h.sender, m, now);
    return;
  }
  if (m.type == ratcomms::MSG_TIME) {  // the time, passed on by a board of the group (0.36.0)
    if ((m.to && m.to != nodeId) || !trusted) return;
    if (timeKeep.offer(m.local, now)) {
      router.setClock(timeKeep.minuteOfDay(now), timeKeep.weekday(now));
      logLine("Time from board " + idHex(h.sender));
    }
    return;
  }
  // Until this board has answered our hello, its heartbeats could be old ones played back: ignore them.
  // Events are safe already (their counters are kept in flash).
  if (m.type == ratcomms::MSG_HEARTBEAT) {
    if (!trusted) return;
    ratcomms::Drop gap;
    if (partners.onBeat(h.sender, m, quickLink, now, gap)) onDrop(gap, now);
  }
  uint16_t was = 0;
  bool known = router.inputs(h.sender, was);
  if (m.type == ratcomms::MSG_HEARTBEAT || m.type == ratcomms::MSG_EVENT) noteMask(h.sender, known, was, m.inputs);
  if (m.type == ratcomms::MSG_HEARTBEAT) {
    noteQuick(h.sender, m.ext && (m.flags & ratcomms::HB_QUICK), now);
    router.onHeartbeat(h.sender, m.inputs, now);
    if (isGateway()) {
      gwOnBeat(h.sender, m, now);
    } else {
      if ((m.flags3 & ratcomms::HB3_GATEWAY) && viaPair) gwLearn(h.sender);
      if (router.hasSource(h.sender)) groupGw = m.flags3 & ratcomms::HB3_ASKED;
      farBeat(h.sender, m);
    }
    // It says it has no time (0.36.0 and newer say so): pass ours on, at most every 30 s.
    if ((m.flags2 & ratcomms::HB2_KNOWN) && !(m.flags2 & ratcomms::HB2_TIME) && timeKeep.known() && timeShare.due(h.sender, now))
      sendTime(h.sender, now);
  } else if (m.type == ratcomms::MSG_EVENT) {
    bool test = m.flags & ratcomms::EV_TEST, dry = m.flags & ratcomms::EV_DRY, hush = m.flags & ratcomms::EV_QUIET;
    if (test && !hush) testBlinkUntil = now + 150;  // someone at this board can see the test messages arrive
    if (!dry) chanSwitch(now);  // a real switch at another board: stop listening elsewhere, this group comes first
    if (!dry) outAsked(h.sender, m.channel, m.value != 0, now);
    if (!dry) router.onEvent(h.sender, m.eventSeq, m.channel, m.value != 0, m.inputs, now, m.age);
    if (isGateway() && !test) {
      gwOnEvent(h.sender, m, now);
      ratcomms::Message a;
      a.type = ratcomms::MSG_GW_ACK;
      a.to = h.sender;
      a.eventSeq = m.eventSeq;
      a.channel = m.channel;
      a.value = m.value;
      sendMessage(a, 1, 0);
    }
    // We act on it (or it's a link test from a board we listen to): switch first, then say so. A TX answers
    // an RX's dry link test too, so the test can be run from either end; a dry test switches nothing.
    bool answerTest = test && (router.hasSource(h.sender) || (dry && cfg.nIn > 0));
    if (answerTest) {
      testHeardFrom = h.sender;
      testHeardAt = now | 1;
    }
    if (test ? answerTest : router.listens(h.sender, m.channel)) {
      if (!dry) {
        router.tick(now);
        writeOutputs();
      }
      ratcomms::Message a;
      a.type = ratcomms::MSG_ACK;
      a.to = h.sender;
      a.eventSeq = m.eventSeq;
      a.channel = m.channel;
      a.value = m.value;
      a.outputs = router.outputMask();
      a.rssi = partnerRssi(h.sender, f.via);
      a.via = f.via;
      sendMessage(a, 1, 1);
    }
    if (!dry) {  // a dry test switches nothing, so replaying one can't either: don't wear the flash
      String key = "rc" + idHex(h.sender);
      prefs.putULong64(key.c_str(), h.counter);  // events are rare: persist so replays stay dead
    }
    if (!hush) activityUntil = now + 80;
  }
}

static void wiredPoll() {
  if (!wiredUp) return;
  static uint8_t buf[ratcomms::MAX_FRAME];
  static int state = 0, len = 0, got = 0;
  int budget = 512;
  while (Serial1.available() && budget--) {
    uint8_t b = Serial1.read();
    if (state == 0) state = b == 0xA5 ? 1 : 0;
    else if (state == 1) state = b == 0x5A ? 2 : (b == 0xA5 ? 1 : 0);
    else if (state == 2) {
      if (b == 0 || b > ratcomms::MAX_FRAME) { wiredBad++; state = b == 0xA5 ? 1 : 0; continue; }
      len = b;
      got = 0;
      state = 3;
    } else {
      buf[got++] = b;
      if (got == len) {
        RxFrame f;
        f.len = (uint8_t)len;
        f.via = ratcomms::VIA_WIRED;
        memcpy(f.data, buf, len);
        wiredRxN++;
        handleFrame(f);
        state = 0;
      }
    }
  }
}

// ---------- status LED ----------
// Before setup the board's usual LED (RC_LED_PIN/TYPE in platformio.ini) is used, so a blank
// board can still blink blue and show the Bluetooth check colour.
static int ledPinNow() {
  if (cfg.ledPin < 0 && !cfg.hasGroup && bp.ledPin >= 0) return bp.ledPin;
  return cfg.ledPin;
}
static String ledTypeNow() {
  if (cfg.ledPin < 0 && !cfg.hasGroup && bp.ledPin >= 0) return bp.ledType;
  return cfg.ledType;
}
static void setLed(uint8_t r, uint8_t g, uint8_t b) {
  int pin = ledPinNow();
  if (pin < 0) return;
  String type = ledTypeNow();
  if (type == "rgb") {
#if ESP_ARDUINO_VERSION_MAJOR >= 3
    rgbLedWrite(pin, r, g, b);
#else
    neopixelWrite(pin, r, g, b);
#endif
  } else if (type == "plain") {
    bool on = r || g || b;
    bool low = cfg.ledPin < 0 ? bp.ledLow : cfg.ledActiveLow;
    digitalWrite(pin, on != low ? HIGH : LOW);
  }
}

static int claimLedColour();  // -1, or the Bluetooth check colour while a phone is setting this board up
static bool claimLedSolid();

// Status LED patterns (README "Status LED"). Boards with a single-colour LED show the same rhythms:
// slow blink = not set up, double flash = running, fast blink = problem.
static bool bleLinked();   // a phone is connected over Bluetooth
static bool bleOpenNow();  // Bluetooth service mode open on a set-up board
static bool bleOnAirNow();  // ...and really advertising, or a phone connected
static bool bleWindow(uint32_t now);  // the setup app may connect over Bluetooth right now
static bool bleWanted();
static uint32_t bleLeft(uint32_t now);

static bool doubleFlash(uint32_t now, uint32_t period, uint32_t len) {
  uint32_t t = now % period;
  return t < len || (t >= 2 * len && t < 3 * len);
}

// One colour, one meaning: green = healthy, blue = phone or Bluetooth, amber = warning, red = fault,
// white = traffic. The pattern only says how urgent. Setup only: red-blue-green cycle = pairing open, and
// the Bluetooth check colour (random, matches the phone).
static bool peekLed(uint32_t now);  // testing inputs: the light shows only the input under test

enum Light { LIGHT_OK, LIGHT_UNSET, LIGHT_RADIO, LIGHT_PARTNER, LIGHT_BLE, LIGHT_PLAIN, LIGHT_MISSING };
static bool ltHolds(uint32_t now);
// The missing partner alert shows on the light, except while a link test or setup is under way.
static bool missingShown(uint32_t now) {
  if (missQuietUntil && (int32_t)(missQuietUntil - now) > 0) return false;
  if (ltHolds(now)) return false;  // the long test is timing dropouts on purpose
  return missingWatch.any(now);
}
// The state the light shows. Without `phone`: what it goes to once the phone's gone and Bluetooth has closed.
static Light lightNow(uint32_t now, bool phone) {
  if (!cfg.hasGroup) return LIGHT_UNSET;
  if (radioFault) return LIGHT_RADIO;
  if (router.fault()) return LIGHT_PARTNER;  // an RX that lost its TX: fast red says more than the missing alert
  if (!(phone && bleLinked()) && missingShown(now)) return LIGHT_MISSING;
  // Blue means a phone can find it: open and really on air. (A vehicle keeps it on for its rider: not shown.)
  bool open = bleOpenNow() && bleOnAirNow() && (bleWindow(now) || pairUntil);
  if (phone && (bleLinked() || open)) return LIGHT_BLE;  // blue only while Bluetooth is really on: a phone on USB leaves it green
  return cfg.encrypt ? LIGHT_OK : LIGHT_PLAIN;
}

static void updateLed() {
  uint32_t now = millis();
  if (peekLed(now)) return;
  if (holdPinNo >= 0) return;  // hold to test: holdPoll draws the light
  if (findBlinkUntil && (int32_t)(findBlinkUntil - now) > 0) {  // "here I am": a fast double strobe, in the RX's colour
    uint32_t t = now % 400;
    bool on = t < 40 || (t >= 100 && t < 140);
    return setLed(on ? findRgb[0] : 0, on ? findRgb[1] : 0, on ? findRgb[2] : 0);
  }
  // Setting up or testing its outputs: light off, so the output is what you look at. Pairing and the check colour still show.
  if (lightQuietUntil && (int32_t)(lightQuietUntil - now) > 0 && claimLedColour() < 0 && !pairUntil) return setLed(0, 0, 0);
  if ((int32_t)(testBlinkUntil - now) > 0) return setLed(50, 50, 50);  // a link test message arrived
  for (int ch = 1; ch <= ratcomms::Router::MAX_OUTPUTS; ch++)  // testing an output from the app: green while it's on
    if (testUntil[ch] && (int32_t)(now - testUntil[ch]) < 0 && testOn[ch]) return setLed(0, 45, 0);
  int cc = claimLedColour();
  if (cc >= 0) {  // Bluetooth setup: check colour, flashing until BOOT is pressed, then solid
    static const uint8_t C[6][3] = {{40, 0, 0}, {0, 40, 0}, {0, 0, 40}, {40, 30, 0}, {0, 35, 35}, {35, 0, 35}};
    bool on = claimLedSolid() || (now / 400) % 2;
    return setLed(on ? C[cc][0] : 0, on ? C[cc][1] : 0, on ? C[cc][2] : 0);
  }
  if (pairUntil) {  // pairing open: red, blue, green, 400 ms each
    int k = (now / 400) % 3;
    return setLed(k == 0 ? 40 : 0, k == 2 ? 35 : 0, k == 1 ? 40 : 0);
  }
  if ((int32_t)(activityUntil - now) > 0) return setLed(40, 40, 40);  // white flash: message
  bool hb = doubleFlash(now, 2000, 120), fast = (now / 150) % 2;
  switch (lightNow(now, true)) {
    case LIGHT_UNSET: return setLed(0, 0, (now / 1000) % 2 ? 30 : 0);  // blue slow blink: not set up
    case LIGHT_RADIO: return setLed(40, 0, 0);                         // solid red: something on the board failed
    case LIGHT_PARTNER: return setLed(fast ? 40 : 0, 0, 0);            // fast red: a partner went quiet
    case LIGHT_BLE: return setLed(0, 0, hb ? 30 : 0);                  // blue heartbeat: Bluetooth open or phone connected
    case LIGHT_PLAIN: return setLed(hb ? 40 : 0, hb ? 20 : 0, 0);      // amber heartbeat: no encryption
    case LIGHT_MISSING: {                                              // amber triple flash: a partner hasn't come back
      uint32_t t = now % 2000;
      bool on = t < 120 || (t >= 240 && t < 360) || (t >= 480 && t < 600);
      return setLed(on ? 40 : 0, on ? 20 : 0, 0);
    }
    default: return setLed(0, hb ? 35 : 0, 0);                         // green heartbeat: all good
  }
}

// What the light is saying, for the app's "What the light means" page. The quick white flashes don't count.
static const char* lightName(uint32_t now) {
  if (findBlinkUntil && (int32_t)(findBlinkUntil - now) > 0) return "find";
  if (claimLedColour() >= 0) return "claim";
  if (pairUntil) return "pair";
  if (lightQuietUntil && (int32_t)(lightQuietUntil - now) > 0) return "off";  // off on purpose: setup or Test outputs
  static const char* N[] = {"ok", "unset", "radio", "partner", "ble", "plain", "missing"};
  return N[lightNow(now, true)];
}

// ---------- Wiegand reader ----------
static volatile uint64_t wgBits = 0;
static volatile uint8_t wgCount = 0;
static volatile uint32_t wgLast = 0;
static int wgPin0 = -1, wgPin1 = -1;  // pins currently listening (config or tester)
static wg::Pin wgPin;

struct WgLog {
  uint32_t seq;
  wg::Read r;
  int card;      // matching card index or -1
  bool granted;
  char code[16]; // finished PIN (digits), if any
};
static WgLog wgLog[12];
static uint32_t wgSeq = 0;

static void IRAM_ATTR wgIsr0() {
  if (wgCount < 64) { wgBits <<= 1; wgCount++; }
  wgLast = micros();
}
static void IRAM_ATTR wgIsr1() {
  if (wgCount < 64) { wgBits = (wgBits << 1) | 1; wgCount++; }
  wgLast = micros();
}

static void wgListen(int d0, int d1) {
  if (wgPin0 >= 0) detachInterrupt(digitalPinToInterrupt(wgPin0));
  if (wgPin1 >= 0) detachInterrupt(digitalPinToInterrupt(wgPin1));
  wgPin0 = d0;
  wgPin1 = d1;
  wgCount = 0;
  wgBits = 0;
  if (d0 < 0 || d1 < 0) return;
  pinMode(d0, INPUT_PULLUP);
  pinMode(d1, INPUT_PULLUP);
  attachInterrupt(digitalPinToInterrupt(d0), wgIsr0, FALLING);
  attachInterrupt(digitalPinToInterrupt(d1), wgIsr1, FALLING);
}

static void sendInputEvent(uint8_t ch, bool on, uint32_t now);

static void wgGrant(uint32_t now) {
  if (!cfg.wgCh) return;
  wgUntil = (now + cfg.wgMs) | 1;
}

static void wgPoll(uint32_t now) {
  if (wgCount && micros() - wgLast > 25000) {
    noInterrupts();
    uint64_t raw = wgBits;
    uint8_t n = wgCount;
    wgBits = 0;
    wgCount = 0;
    interrupts();
    WgLog& L = wgLog[wgSeq % 12];
    memset(&L, 0, sizeof L);
    L.card = -1;
    if (wg::decode(raw, n, L.r)) {
      if (L.r.isKey) {
        char code[16];
        if (wgPin.key(L.r.key, now, code, sizeof code)) {
          strncpy(L.code, code, sizeof L.code - 1);
          for (int i = 0; i < cfg.nCodes; i++)
            if (cfg.codes[i] == code) L.granted = true;
        }
      } else {
        for (int i = 0; i < nCards && L.card < 0; i++)
          if (wg::matches(L.r, cards[i])) L.card = i;
        L.granted = L.card >= 0;
      }
      if (L.granted && wgPin0 == cfg.wgD0) wgGrant(now);  // the tester only shows, never opens
      L.seq = ++wgSeq;
      activityUntil = now + 80;
    }
  }
  // the virtual "access granted" input
  static bool was = false;
  bool on = cfg.wgCh && wgActive();
  if (on != was) {
    was = on;
    sendInputEvent(cfg.wgCh, on, now);
  }
  if (!on) wgUntil = 0;
}

static void cmdWiegand(JsonDocument& in) {
  uint32_t since = in["since"] | 0;
  JsonDocument d;
  d["ok"] = true;
  d["seq"] = wgSeq;
  d["d0"] = wgPin0;
  d["d1"] = wgPin1;
  d["cards"] = nCards;
  JsonArray reads = d["reads"].to<JsonArray>();
  for (uint32_t s = since + 1; s <= wgSeq; s++) {
    if (wgSeq - s >= 12) continue;
    const WgLog& L = wgLog[s % 12];
    JsonObject x = reads.add<JsonObject>();
    x["seq"] = L.seq;
    x["bits"] = L.r.bits;
    if (L.r.isKey) {
      x["key"] = String(L.r.key);
      if (L.code[0]) x["code_ok"] = L.granted;
    } else {
      char h[20];
      snprintf(h, sizeof h, "%llX", (unsigned long long)L.r.raw);
      x["raw"] = h;
      snprintf(h, sizeof h, "%llX", (unsigned long long)L.r.data);
      x["data"] = h;
      x["parity_ok"] = L.r.parityOk;
      if (L.r.bits == 26 || L.r.bits == 34) {
        x["facility"] = L.r.facility;
        x["card"] = L.r.card;
      }
      x["match"] = L.card;
      if (L.card >= 0) x["uid"] = hex(cards[L.card].uid, cards[L.card].len);
    }
    x["granted"] = L.granted;
  }
  reply(d);
}

// ---------- site survey: who can this board hear, and how strongly ----------
struct Heard {
  uint8_t mac[6];
  uint32_t node;
  uint8_t group[4];
  bool ours;
  int8_t rssi, worst;
  float avg;
  uint32_t count, last;
  uint8_t via;   // 0 short-range radio, 1 LoRa, 3 the Bluetooth link
  float snr;
};
static Heard heard[24];
static int nHeard = 0;
static bool surveying = false;
static portMUX_TYPE heardMux = portMUX_INITIALIZER_UNLOCKED;

// Every ESP-NOW frame is a Wi-Fi "vendor action" frame: catch them all with their signal strength.
// Records a frame we heard (from the sniffer or from LoRa): who, how strongly, which group.
static void noteHeard(const uint8_t mac[6], int rssi, const uint8_t* body, int len, uint8_t via, float snr) {
  bool ours = len > 11 && body[0] == 'R' && body[1] == 'T';
  uint32_t now = millis();
  portENTER_CRITICAL(&heardMux);
  int i = 0;
  while (i < nHeard && memcmp(heard[i].mac, mac, 6) != 0) i++;
  if (i == nHeard) {
    if (nHeard == 24) {  // forget the stalest
      i = 0;
      for (int k = 1; k < 24; k++) if (heard[k].last < heard[i].last) i = k;
    } else {
      nHeard++;
    }
    memset(&heard[i], 0, sizeof(Heard));
    memcpy(heard[i].mac, mac, 6);
    heard[i].avg = rssi;
    heard[i].worst = rssi;
  }
  Heard& h = heard[i];
  h.rssi = rssi;
  if (rssi < h.worst) h.worst = rssi;
  h.avg = h.avg * 0.8f + rssi * 0.2f;
  h.count++;
  h.last = now;
  h.via = via;
  h.snr = snr;
  if (ours) {
    h.ours = true;
    memcpy(h.group, body + 3, 4);
    h.node = ((uint32_t)body[7] << 24) | ((uint32_t)body[8] << 16) | ((uint32_t)body[9] << 8) | body[10];
  }
  portEXIT_CRITICAL(&heardMux);
}

// ---------- which channel is quietest (0.41.0, chanscan.h) ----------
static ratcomms::ChanScan chanScan;
static portMUX_TYPE chanMux = portMUX_INITIALIZER_UNLOCKED;

// A frame heard while this board listens to a channel: who is there, and how long it took. In the Wi-Fi task.
static void chanSniff(const wifi_promiscuous_pkt_t* p, wifi_promiscuous_pkt_type_t type) {
  const uint8_t* f = p->payload;
  int len = p->rx_ctrl.sig_len;
  if (type != WIFI_PKT_MGMT && type != WIFI_PKT_DATA) return;
  if (p->rx_ctrl.channel != chanScan.measuring()) return;  // from just before it was tuned
  // Our own group's messages don't count: they move with the group.
  if (len >= 50 && f[0] == 0xD0 && f[24] == 0x7F && f[25] == 0x18 && f[26] == 0xFE && f[27] == 0x34 && f[39] == 'R' && f[40] == 'T' &&
      !memcmp(f + 42, cfg.group, 4)) return;
  static const uint16_t OLD[16] = {10, 20, 55, 110, 10, 20, 55, 110, 480, 240, 120, 60, 540, 360, 180, 90};  // 100 kbit/s
  uint32_t rate = p->rx_ctrl.sig_mode ? (uint32_t)((p->rx_ctrl.mcs % 8) < 3 ? (p->rx_ctrl.mcs % 8 + 1) * 65 : (p->rx_ctrl.mcs % 8) < 5 ? (p->rx_ctrl.mcs % 8 - 1) * 130 : 520 + (p->rx_ctrl.mcs % 8 - 5) * 65)
                                      : OLD[p->rx_ctrl.rate & 15];
  uint32_t us = ratcomms::frameUs(len, rate, !p->rx_ctrl.sig_mode && (p->rx_ctrl.rate & 15) < 8);
  uint8_t ch = 0;
  bool beacon = type == WIFI_PKT_MGMT && (f[0] == 0x80 || f[0] == 0x50) && len > 40;
  if (beacon) {  // the network says which channel it's on (it's heard on the neighbouring ones too)
    for (int i = 36; i + 2 < len - 4 && i < 200; i += 2 + f[i + 1])
      if (f[i] == 3 && f[i + 1] == 1) {
        ch = f[i + 2];
        break;
      }
  }
  portENTER_CRITICAL(&chanMux);
  chanScan.onAir(us);
  if (beacon) chanScan.onNetwork(f + 16, ch, p->rx_ctrl.rssi);
  portEXIT_CRITICAL(&chanMux);
}

// Every ESP-NOW frame is a Wi-Fi "vendor action" frame: catch them all with their signal strength.
static void onSniff(void* buf, wifi_promiscuous_pkt_type_t type) {
  const wifi_promiscuous_pkt_t* p = (const wifi_promiscuous_pkt_t*)buf;
  if (chanScan.measuring()) chanSniff(p, type);
  if (type != WIFI_PKT_MGMT) return;
  const uint8_t* f = p->payload;
  int len = p->rx_ctrl.sig_len;
  if (len < 40 || f[0] != 0xD0 || f[24] != 0x7F || f[25] != 0x18 || f[26] != 0xFE || f[27] != 0x34) return;
  noteHeard(f + 10, p->rx_ctrl.rssi, f + 39, len - 39, 0, 0);  // body starts after Espressif's vendor element header
}

static void sniffOn() {
  if (sniffing) return;
  wifi_promiscuous_filter_t flt;
  flt.filter_mask = WIFI_PROMIS_FILTER_MASK_MGMT;
  esp_wifi_set_promiscuous_filter(&flt);
  esp_wifi_set_promiscuous_rx_cb(onSniff);
  sniffing = esp_wifi_set_promiscuous(true) == ESP_OK;
}

// The sniffer stays on (signal strength for the link test and stats); the survey only changes what's shown.
static void setSurvey(bool on) {
  surveying = on;
  if (on) sniffOn();
}

// Signal last heard from one of our boards over that link (dBm), 0 if unknown (or the cable).
static int8_t partnerRssi(uint32_t node, uint8_t via) {
  if (via == ratcomms::VIA_WIRED) return 0;
  int8_t r = 0;
  portENTER_CRITICAL(&heardMux);
  for (int i = 0; i < nHeard; i++)
    if (heard[i].ours && heard[i].node == node && heard[i].via == (via == ratcomms::VIA_LORA ? 1 : via == ratcomms::VIA_BTLINK ? 3 : 0)) r = heard[i].rssi;
  portEXIT_CRITICAL(&heardMux);
  return r;
}

static void cmdPeers() {
  JsonDocument d;
  d["ok"] = true;
  d["survey"] = surveying;
  d["channel"] = cfg.channel;
  uint32_t now = millis();
  JsonArray a = d["heard"].to<JsonArray>();
  portENTER_CRITICAL(&heardMux);
  Heard copy[24];
  int n = nHeard;
  memcpy(copy, heard, sizeof copy);
  portEXIT_CRITICAL(&heardMux);
  for (int i = 0; i < n; i++) {
    JsonObject x = a.add<JsonObject>();
    x["mac"] = hex(copy[i].mac, 6);
    if (copy[i].ours) {
      x["node"] = idHex(copy[i].node);
      x["group"] = hex(copy[i].group, 4);
    }
    x["rssi"] = copy[i].rssi;
    x["avg"] = (int)lroundf(copy[i].avg);
    x["count"] = copy[i].count;
    x["via"] = copy[i].via == 3 ? "bt" : copy[i].via ? "lora" : "short";  // 3: the Bluetooth link (item 30)
    if (copy[i].via == 1) x["snr"] = copy[i].snr;
    x["age"] = (now - copy[i].last) / 1000.0;
  }
  reply(d);
}

// ---------- link test: inputs sent from the app, every receiver's answer timed ----------
struct TestAck { uint32_t node; uint16_t ms; int8_t rssi, back; uint8_t via; };
struct TestRec {
  bool used;
  uint16_t seq;
  uint8_t ch, on, dry, left, nExp, nAck, resends;
  uint32_t sent, next, interval;
  uint8_t flags;       // extra event flags (EV_QUIET for the long test)
  uint32_t expect[8];
  TestAck ack[8];
};
static TestRec tests[24];
static int testNext = 0;

static bool testDone(const TestRec& t) {
  if (!t.nExp) return t.nAck > 0;
  for (int i = 0; i < t.nExp; i++) {
    bool got = false;
    for (int k = 0; k < t.nAck; k++) got |= t.ack[k].node == t.expect[i];
    if (!got) return false;
  }
  return true;
}

static void testSend(const TestRec& t, uint32_t now, bool slowToo = true) {
  ratcomms::Message m;
  m.type = ratcomms::MSG_EVENT;
  m.eventSeq = t.seq;
  m.channel = t.ch;
  m.value = t.on;
  m.inputs = inputMask();
  m.flags = ratcomms::EV_TEST | (t.dry ? ratcomms::EV_DRY : 0) | t.flags;
  uint32_t age = now - t.sent;
  m.age = age > 65535 ? 65535 : (uint16_t)age;
  sendMessage(m, 1, slowToo ? 1 : 0);
  if (!(t.flags & ratcomms::EV_QUIET)) activityUntil = millis() + 80;
}

static TestRec ltRec;  // the long test's message in flight

static void testAcked(uint32_t from, const ratcomms::Message& m, uint8_t via, uint32_t now) {
  for (int i = 0; i < 25; i++) {
    TestRec& t = i < 24 ? tests[i] : ltRec;
    if (!t.used || t.seq != m.eventSeq || t.ch != m.channel) continue;
    for (int k = 0; k < t.nAck; k++)
      if (t.ack[k].node == from) return;  // answered a resend too: the first answer counts
    if (t.nAck >= 8) return;
    TestAck& a = t.ack[t.nAck++];
    a.node = from;
    uint32_t ms = now - t.sent;
    a.ms = ms > 65535 ? 65535 : (uint16_t)ms;
    a.rssi = m.rssi;
    a.back = partnerRssi(from, via);
    a.via = via;
    return;
  }
}

// Resends until every expected receiver answered, like real events.
static void testResend(TestRec& t, uint32_t now) {
  if (!t.used || !t.left || (int32_t)(now - t.next) < 0) return;
  if (testDone(t)) { t.left = 0; return; }
  t.left--;
  t.resends++;
  t.next = now + ratcomms::resendGap(t.interval, t.resends + 1);
  testSend(t, now, ratcomms::resendSlowToo(t.interval, t.resends));
}

static void testPoll(uint32_t now) {
  if (testMask && (int32_t)(now - testMaskUntil) > 0) testMask = 0;
  for (TestRec& t : tests) testResend(t, now);
}

static bool quickLinkUp() { return (useEspNow() && espnowReady) || wiredUp; }
// A cable stays quick; ESP-NOW in long range mode answers more slowly.
static uint32_t quickResend() { return lrSending() && !wiredUp ? ratcomms::RESEND_LR : ratcomms::RESEND_QUICK; }
static void testTiming(TestRec& t, uint32_t now) {
  t.interval = quickLinkUp() ? quickResend() : ratcomms::RESEND_SLOW;
  t.left = quickLinkUp() ? ratcomms::RESEND_QUICK_TRIES : ratcomms::RESEND_SLOW_TRIES;
  t.sent = now;
  t.next = now + t.interval;
}

// ---------- "blink so I can find you", with an answer ----------
struct BlinkRec { uint32_t node = 0, next = 0; uint16_t seq = 0, ms = 0; uint8_t left = 0; bool got = false, hasRgb = false; uint8_t rgb[3] = {}; };
static BlinkRec blinkRec;

static void blinkSend() {
  ratcomms::Message m;
  m.type = ratcomms::MSG_BLINK;
  m.to = blinkRec.node;
  m.age = blinkRec.ms;
  m.eventSeq = blinkRec.seq;
  m.hasRgb = blinkRec.hasRgb;
  memcpy(m.rgb, blinkRec.rgb, 3);
  sendMessage(m, 1, 1);
}
static void blinkAcked(uint32_t from, const ratcomms::Message& m) {
  if (m.channel == 0 && blinkRec.node == from && blinkRec.seq == m.eventSeq) { blinkRec.got = true; blinkRec.left = 0; }
}
static void blinkPoll(uint32_t now) {
  if (!blinkRec.left || (int32_t)(now - blinkRec.next) < 0) return;
  blinkRec.left--;
  blinkRec.next = now + (quickLinkUp() ? 80 : 1500);
  if (blinkRec.left) blinkSend();
}

// ---------- "restart yourself", sent to another board, with an answer (0.33.0) ----------
// The app asks through the board it's connected to ({"cmd":"reboot_node"}). Sent sealed like every other message,
// so only boards of the group (with separate keys: its partners) can send it, and the far board only obeys a
// board that has answered its own hello this power-up. Resent until answered, like blink.
static BlinkRec restartRec;  // same fields: node, seq, left, next, got

static void restartSend() {
  ratcomms::Message m;
  m.type = ratcomms::MSG_RESTART;
  m.to = restartRec.node;
  m.eventSeq = restartRec.seq;
  sendMessage(m, 1, 1);
}
static void restartAcked(uint32_t from, const ratcomms::Message& m) {
  if (m.channel == 0 && restartRec.node == from && restartRec.seq == m.eventSeq) { restartRec.got = true; restartRec.left = 0; }
}
static void restartPoll(uint32_t now) {
  if (restartAt && (int32_t)(now - restartAt) >= 0) ESP.restart();
  if (!restartRec.left || (int32_t)(now - restartRec.next) < 0) return;
  restartRec.left--;
  restartRec.next = now + (quickLinkUp() ? 80 : 1500);
  if (restartRec.left) restartSend();
}

// ---------- is the wire between two boards connected? (0.39.0) ----------
// {"cmd":"wiretest","node":"a1b2c3d4"} asks that board over the wire for 2 seconds; {"cmd":"wirestat"} says what came back:
// there = it heard us on the wire, back = we heard it on the wire. Works for whatever the wired link is (LINK_WIRED).
struct WireRec {
  uint32_t node = 0, next = 0;
  uint16_t seq = 0;
  uint8_t left = 0;
  bool there = false, back = false;
};
static WireRec wireRec;
static constexpr uint8_t WIRE_MASK = 1 << ratcomms::LINK_WIRED;

static void wireSend(uint32_t to, uint16_t seq, uint8_t step, uint8_t links) {
  ratcomms::Message m;
  m.type = ratcomms::MSG_WIRE;
  m.to = to;
  m.eventSeq = seq;
  m.value = step;
  sendMessage(m, 1, 0, links);
}
static void wireOnMsg(uint32_t from, const ratcomms::Message& m, uint8_t via) {
  if (m.value == ratcomms::WIRE_ASK) {
    if (via != ratcomms::VIA_WIRED) return;
    wireSend(from, m.eventSeq, ratcomms::WIRE_BACK, WIRE_MASK);
    wireSend(from, m.eventSeq, ratcomms::WIRE_HEARD, (uint8_t)~WIRE_MASK);
    return;
  }
  if (from != wireRec.node || m.eventSeq != wireRec.seq) return;
  wireRec.there = true;
  if (via == ratcomms::VIA_WIRED) wireRec.back = true;
}
static void wirePoll(uint32_t now) {
  if (!wireRec.left || (int32_t)(now - wireRec.next) < 0) return;
  wireRec.left--;
  wireRec.next = now + 200;
  if (wireRec.left) wireSend(wireRec.node, wireRec.seq, ratcomms::WIRE_ASK, WIRE_MASK);
}
static void cmdWireTest(JsonDocument& d) {
  uint8_t b[4];
  if (!unhex(d["node"] | "", b, 4)) return replyError("node must be 8 hex characters");
  if (!cfg.hasGroup) return replyError("this board isn't in a group yet");
  if (!wiredUp) return replyError("this board has no wired link set up");
  wireRec = WireRec();
  wireRec.node = ((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3];
  wireRec.seq = ++eventSeq ? eventSeq : ++eventSeq;
  wireRec.left = 10;
  wireRec.next = millis() + 200;
  wireSend(wireRec.node, wireRec.seq, ratcomms::WIRE_ASK, WIRE_MASK);
  JsonDocument r;
  r["ok"] = true;
  reply(r);
}
static void cmdWireStat() {
  JsonDocument r;
  r["ok"] = true;
  r["wired"] = wiredUp;
  r["node"] = idHex(wireRec.node);
  r["asking"] = wireRec.left > 0;
  r["there"] = wireRec.there;
  r["back"] = wireRec.back;
  reply(r);
}

// {"cmd":"linktest","in":3,"on":true,"dry":true,"expect":["a1b2c3d4"]}
static void cmdLinkTest(JsonDocument& d) {
  if (!cfg.hasGroup) return replyError("this board isn't in a group yet");
  int ch = d["in"] | 0;
  if (ch < 1 || ch > 16) return replyError("in must be 1-16");
  uint32_t now = millis();
  missQuietUntil = (now + 60000) | 1;  // the missing partner light waits for the test
  // One test at a time between two boards: if the other end is running one, wait for it.
  if (testHeardAt && (int32_t)(now - testHeardAt) < 3000) {
    for (JsonVariant v : d["expect"].as<JsonArray>()) {
      uint8_t b[4];
      const char* x = v | "";
      uint32_t id = unhex(x, b, 4) ? ((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3] : 0;
      if (id && id == testHeardFrom) return replyError("the other board is running a link test. Wait for it to finish");
    }
  }
  TestRec& t = tests[testNext];
  testNext = (testNext + 1) % 24;
  memset(&t, 0, sizeof t);
  t.used = true;
  t.seq = ++eventSeq;
  t.ch = (uint8_t)ch;
  t.on = (d["on"] | true) ? 1 : 0;
  t.dry = (d["dry"] | true) ? 1 : 0;
  if (!cfg.nIn) t.dry = 1;  // from an RX: test messages only, never an output switched anywhere
  for (JsonVariant v : d["expect"].as<JsonArray>()) {
    uint8_t b[4];
    const char* x = v | "";
    if (t.nExp < 8 && unhex(x, b, 4)) t.expect[t.nExp++] = ((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3];
  }
  testTiming(t, now);
  if (!t.dry) {  // outputs switch for real: the input is on until the app says off (or 30 s go by)
    if (t.on) testMask |= 1u << (ch - 1);
    else testMask &= ~(1u << (ch - 1));
    testMaskUntil = now + 30000;
  }
  testSend(t, now);
  JsonDocument r;
  r["ok"] = true;
  r["seq"] = t.seq;
  reply(r);
}

static const char* viaName(uint8_t v) {
  return v == ratcomms::VIA_LORA ? "lora" : v == ratcomms::VIA_WIRED ? "cable" : v == ratcomms::VIA_BTLINK ? "bt" : "espnow";
}

// {"cmd":"linkstat"}: the recent link test sends and who answered.
static void cmdLinkStat() {
  JsonDocument d;
  d["ok"] = true;
  if (useEspNow()) d["lr"] = lrSending();  // ESP-NOW long range mode (0.31.0)
  uint32_t now = millis();
  JsonArray a = d["tests"].to<JsonArray>();
  for (int k = 0; k < 24; k++) {
    const TestRec& t = tests[(testNext + k) % 24];  // oldest first
    if (!t.used) continue;
    JsonObject x = a.add<JsonObject>();
    x["seq"] = t.seq;
    x["in"] = t.ch;
    x["on"] = t.on != 0;
    x["dry"] = t.dry != 0;
    x["age"] = now - t.sent;
    x["resends"] = t.resends;
    x["waiting"] = t.left > 0 && !testDone(t);
    JsonArray ak = x["acks"].to<JsonArray>();
    for (int i = 0; i < t.nAck; i++) {
      JsonObject y = ak.add<JsonObject>();
      y["node"] = idHex(t.ack[i].node);
      y["ms"] = t.ack[i].ms;
      if (t.ack[i].rssi) y["rssi"] = t.ack[i].rssi;  // what the receiver heard us at
      if (t.ack[i].back) y["back"] = t.ack[i].back;  // what we heard its answer at
      y["via"] = viaName(t.ack[i].via);
    }
  }
  reply(d);
}

// ---------- dropouts: how long a board was away, and how long it took to link up again ----------
static ratcomms::Drop drops[20];       // newest last; kept in flash
static int nDrops = 0;
static uint32_t dropTotal = 0;         // this power-up: the app can see a new one arrived
static bool dropsDirty = false;
static uint32_t dropsSavedAt = 0;
struct DropTell { uint32_t to = 0, outMs = 0, next = 0; uint16_t linkMs = 0, seq = 0; uint8_t left = 0; };
static DropTell dropTell[4];           // boards to tell how long they were away (they couldn't time it themselves)
static uint32_t watchSentAt = 0;       // last asked everyone to check in fast
static bool dropTold = false;          // a partner has told us about this power-up's gap

static void ltOnDrop(const ratcomms::Drop& d, uint32_t now);
static void ltOnRestartTimed(uint32_t outMs);
static bool bleLinked();
static uint32_t bleLeft(uint32_t now);
static void shutBle(uint32_t now);
static bool bleOnAirNow();
static uint32_t bleFixes();
static bool bleStuck();
static ratcomms::Message bleKeepMsg;   // "keep Bluetooth open", sent a few times: nobody answers it
static uint8_t bleKeepLeft = 0;
static uint32_t bleKeepNext = 0;

// Why this power-up began, as the check-ins say it (0.40.0).
static uint8_t startWhy() {
  switch (esp_reset_reason()) {
    case ESP_RST_POWERON: return ratcomms::START_POWER;
    case ESP_RST_PANIC: return ratcomms::START_CRASH;
    case ESP_RST_INT_WDT: case ESP_RST_TASK_WDT: case ESP_RST_WDT: return ratcomms::START_FROZE;
    case ESP_RST_SW: case ESP_RST_DEEPSLEEP: return ratcomms::START_ASKED;
    case ESP_RST_BROWNOUT: return ratcomms::START_BROWNOUT;
    case ESP_RST_EXT: return ratcomms::START_PIN;
    default: return ratcomms::START_UNKNOWN;
  }
}

// ---------- crash report (0.40.0) ----------
// When the firmware crashes, the chip saves a report in its own flash partition ("coredump"). The crash text sent over
// USB is mostly lost (the port drops with the board), so this reads the saved one back: which task, where, and the calls
// that led there. Only addresses, nothing secret. It stays until the next crash, and survives a firmware update.
// Turn it into lines of code with the build's "symbols" artifact (match "elf").
static esp_core_dump_summary_t* crashSum = nullptr;
static void crashLoad() {
  static bool looked = false;
  if (looked) return;
  looked = true;
  if (!esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_DATA_COREDUMP, nullptr)) return;
  if (esp_core_dump_image_check() != ESP_OK) return;
  crashSum = (esp_core_dump_summary_t*)calloc(1, sizeof *crashSum);
  if (crashSum && esp_core_dump_get_summary(crashSum) != ESP_OK) {
    free(crashSum);
    crashSum = nullptr;
  }
}
static String hex32(uint32_t v) {
  char b[12];
  snprintf(b, sizeof b, "0x%08lx", (unsigned long)v);
  return b;
}
static String crashElf() {
  String s;
  for (size_t i = 0; i < sizeof crashSum->app_elf_sha256 && isxdigit(crashSum->app_elf_sha256[i]); i++) s += (char)crashSum->app_elf_sha256[i];
  return s;
}
static String crashCalls() {
  String s;
  for (uint32_t i = 0; i < crashSum->exc_bt_info.depth && i < 16; i++) s += (i ? " " : "") + hex32(crashSum->exc_bt_info.bt[i]);
  return s;
}
static String crashTask() {
  char t[sizeof crashSum->exc_task + 1] = {};
  memcpy(t, crashSum->exc_task, sizeof crashSum->exc_task);
  return t;
}
// At power-up, before anything overwrites it: "cmd chanscan 1840 ms before, up 52 s, phone on for 31 s".
static void crumbLoad() {
  if (crumb.magic == CRUMB_MAGIC && (startWhy() == ratcomms::START_CRASH || startWhy() == ratcomms::START_FROZE)) {
    crumb.what[sizeof crumb.what - 1] = 0;
    for (char* c = crumb.what; *c; c++)
      if (!isalnum((unsigned char)*c) && *c != ' ' && *c != '_') *c = '?';
    String s = String(crumb.what) + " " + String(crumb.now - crumb.at) + " ms before, up " + String(crumb.now / 1000) + " s" +
               (crumb.phoneAt ? ", phone on for " + String((crumb.now - crumb.phoneAt) / 1000) + " s" : String(", no phone on"));
    prefs.putString("crd", s);
  }
  crumb = Crumb();
  crumb.magic = CRUMB_MAGIC;
  doing("starting");
}
static uint32_t btInts = 0;  // interrupts switched on on Bluetooth's core when a phone connected
// {"cmd":"crash"}: the last crash this board saved, if any. "now": this power-up began with it.
static void cmdCrash() {
  crashLoad();
  JsonDocument r;
  r["ok"] = true;
  r["saved"] = crashSum != nullptr;
  r["ints"] = hex32(btInts);
  r["now"] = startWhy() == ratcomms::START_CRASH || startWhy() == ratcomms::START_FROZE;
  if (crashSum) {
    r["task"] = crashTask();
    r["pc"] = hex32(crashSum->exc_pc);
    r["cause"] = crashSum->ex_info.exc_cause;
    r["addr"] = hex32(crashSum->ex_info.exc_vaddr);
    r["calls"] = crashCalls();
    if (crashSum->exc_bt_info.corrupted) r["cut"] = true;
    r["elf"] = crashElf();
    String regs;
    for (int i = 0; i < 16; i++) regs += (i ? " " : "") + String(crashSum->ex_info.exc_a[i], HEX);
    r["regs"] = regs;
    if (prefs.isKey("crd")) r["doing"] = prefs.getString("crd");
  }
  reply(r);
}
// Said at every start after a crash, so it's in the app's log without asking.
static void crashSay() {
  uint8_t w = startWhy();
  if (w != ratcomms::START_CRASH && w != ratcomms::START_FROZE) return;
  crashLoad();
  if (!crashSum) return logLine(String("This board ") + (w == ratcomms::START_CRASH ? "crashed" : "froze") + " and restarted (no report saved)");
  logLine(String("This board ") + (w == ratcomms::START_CRASH ? "crashed" : "froze") + " and restarted: task " + crashTask() + ", at " + hex32(crashSum->exc_pc) +
          ", cause " + String(crashSum->ex_info.exc_cause) + ", firmware " + crashElf() + ", calls " + crashCalls());
}

static void loadDrops() {
  size_t n = prefs.getBytesLength("drops");
  if (!n || n % sizeof(ratcomms::Drop) || n > sizeof drops) return;
  prefs.getBytes("drops", drops, n);
  nDrops = n / sizeof(ratcomms::Drop);
}

static void addDrop(const ratcomms::Drop& d) {
  if (nDrops == 20) memmove(drops, drops + 1, 19 * sizeof drops[0]);
  else nDrops++;
  drops[nDrops - 1] = d;
  drops[nDrops - 1].atS = lifeNow();
  dropTotal++;
  dropsDirty = true;
}

static void onDrop(const ratcomms::Drop& d, uint32_t now) {
  addDrop(d);
  logLine("Board " + idHex(d.node) + " is back after " + String(d.outMs / 1000.0f, 1) + " s" +
          (d.flags & ratcomms::DROP_REBOOT ? (d.why ? " (it started again: " + String(ratcomms::startName(d.why)) + ")" : String(" (it lost power or restarted)")) : String(" (signal lost)")));
  ltOnDrop(d, now);
  watchSentAt = 0;  // ask it to check in fast again, if we were
  if (!(d.flags & ratcomms::DROP_REBOOT)) return;
  for (DropTell& t : dropTell) {
    if (t.left && t.to != d.node) continue;
    t.to = d.node;
    t.outMs = d.outMs;
    t.linkMs = d.linkMs;
    t.seq = (uint16_t)esp_random();
    t.left = 3;
    t.next = now + 50;
    break;
  }
}

static void onDropTold(uint32_t from, const ratcomms::Message& m, uint32_t now) {
  if (dropTold) return;  // sent more than once, and by every partner: the first counts
  dropTold = true;
  ratcomms::Drop d;
  d.node = nodeId;
  d.outMs = m.outMs;
  d.linkMs = m.linkMs;
  d.flags = ratcomms::DROP_REBOOT | ratcomms::DROP_SELF;
  d.why = startWhy();
  addDrop(d);
  ltOnRestartTimed(m.outMs);
}

static void dropsPoll(uint32_t now) {
  for (DropTell& t : dropTell) {
    if (!t.left || (int32_t)(now - t.next) < 0) continue;
    t.left--;
    t.next = now + 400;
    ratcomms::Message m;
    m.type = ratcomms::MSG_DROP;
    m.to = t.to;
    m.outMs = t.outMs;
    m.linkMs = t.linkMs;
    m.eventSeq = t.seq;
    sendMessage(m, 1, t.left == 1 ? 1 : 0);
  }
  if (bleKeepLeft && (int32_t)(now - bleKeepNext) >= 0) {
    bleKeepLeft--;
    bleKeepNext = now + (quickLinkUp() ? 250 : 2500);
    sendMessage(bleKeepMsg, 1, bleKeepLeft == 3 || bleKeepLeft == 1 ? 1 : 0);
  }
  if (dropsDirty && (!dropsSavedAt || now - dropsSavedAt > 60000)) {  // a flapping link mustn't wear the flash
    dropsDirty = false;
    dropsSavedAt = now | 1;
    prefs.putBytes("drops", drops, nDrops * sizeof drops[0]);
  }
}

static void dropJson(JsonObject x, const ratcomms::Drop& d) {
  x["node"] = idHex(d.node);
  x["out"] = d.outMs;
  if (d.linkMs) x["link"] = d.linkMs;
  x["reboot"] = (d.flags & ratcomms::DROP_REBOOT) != 0;
  if (d.flags & ratcomms::DROP_SELF) x["self"] = true;
  if ((d.flags & ratcomms::DROP_REBOOT) && d.why && d.why <= ratcomms::START_PIN) x["why"] = ratcomms::startName(d.why);  // 0.40.0
  x["ago"] = lifeNow() - d.atS;  // seconds of running time since
}

// {"cmd":"drops"}: the last 20, newest last.
static void cmdDrops() {
  JsonDocument d;
  d["ok"] = true;
  JsonArray a = d["drops"].to<JsonArray>();
  for (int i = 0; i < nDrops; i++) dropJson(a.add<JsonObject>(), drops[i]);
  reply(d);
}

// Everyone checks in 4 times a second for a while, so dropouts are timed to about a quarter second.
static void askWatch(uint32_t now, uint16_t sec) {
  uint32_t until = (now + sec * 1000u) | 1;
  if (!watchUntil || (int32_t)(until - watchUntil) > 0) watchUntil = until;
  if ((watchSentAt && now - watchSentAt < sec * 200u) || !quickLinkUp()) return;
  watchSentAt = now | 1;
  ratcomms::Message m;
  m.type = ratcomms::MSG_WATCH;
  m.age = sec;
  sendMessage(m, 1, 0);
}

// ESP-NOW long range mode (0.31.0): "lr":{"set","on","blocked","listen"}.
static void lrJson(JsonObject o) {
  JsonObject l = o["lr"].to<JsonObject>();
  l["set"] = cfg.lr;
  l["on"] = lrSending();
  const char* b = lrBlocked();
  if (b) l["blocked"] = b;
  l["listen"] = lrListening;
  if (!lrRateOk) l["rate_failed"] = true;
}

// Missing partners: "missing":[{"node","ms","never"}] (0.29.0). Older apps ignore it.
static void missingJson(JsonDocument& d, uint32_t now) {
  ratcomms::MissingWatch::Miss ms[ratcomms::MissingWatch::MAX];
  int n = missingWatch.missing(now, ms, ratcomms::MissingWatch::MAX);
  JsonArray a = d["missing"].to<JsonArray>();
  for (int i = 0; i < n; i++) {
    JsonObject x = a.add<JsonObject>();
    x["node"] = idHex(ms[i].node);
    x["ms"] = ms[i].forMs;
    x["never"] = ms[i].never;
  }
}

// {"cmd":"partners","watch":true}: this board and its partners: alive or not, Bluetooth time left, signal.
static void cmdPartners(JsonDocument& q) {
  uint32_t now = millis();
  if (q["watch"] | false) askWatch(now, 8);
  JsonDocument d;
  d["ok"] = true;
  JsonObject me = d["me"].to<JsonObject>();
  me["node"] = idHex(nodeId);
  me["up"] = now / 1000;
  me["ble"] = bleLeft(now);  // seconds, up to a day (0.35.0); 65535 = no limit
  me["air_known"] = true;  // 0.32.0: "air" says whether its Bluetooth is really advertising (or a phone is on it)
  me["air"] = bleOnAirNow();
  me["lock"] = cfg.pairLock;
  me["light"] = lightName(now);
  if (lightNow(now, true) == LIGHT_BLE) {
    Light nx = lightNow(now, false);
    me["light_next"] = nx == LIGHT_PLAIN ? "plain" : nx == LIGHT_MISSING ? "missing" : "ok";
  }
  me["missing_min"] = missingMinutes();
  lrJson(me);
  me["channel"] = cfg.channel;
  me["radio"] = true;  // takes whole-group radio changes and finds its group on another channel (0.34.0)
  radioOffJson(me["radio_off"].to<JsonObject>());
  btJson(me, now);
  if (chanSearch.searching()) me["finding"] = true;
  if (missQuietUntil && (int32_t)(missQuietUntil - now) > 0) me["missing_quiet"] = true;
  if (ledPinNow() < 0 || ledTypeNow() == "none") me["no_light"] = true;
  else if (ledTypeNow() == "plain") me["one_colour"] = true;
  d["encrypt"] = cfg.encrypt;
  JsonArray a = d["partners"].to<JsonArray>();
  for (int i = 0; i < partners.count(); i++) {
    const ratcomms::Partner& p = partners.at(i);
    JsonObject x = a.add<JsonObject>();
    x["node"] = idHex(p.node);
    x["age"] = now - p.lastAt;
    x["gone"] = partners.gone(p, now);
    x["up"] = p.uptime + (now - p.beatAt) / 1000;
    if (p.ext) {
      uint32_t since = (now - p.beatAt) / 1000;
      uint32_t left = ratcomms::bleDecode(p.bleLeft);
      x["ble"] = p.bleLeft == ratcomms::BLE_NO_LIMIT ? (uint32_t)p.bleLeft : left > since ? left - since : 0;
      x["lock"] = (p.flags & ratcomms::HB_LOCK) != 0;
      if (p.flags & ratcomms::HB_LR) x["lr"] = true;  // it sends in long range mode
      if (p.flags & ratcomms::HB_RADIO) x["radio"] = true;  // it follows whole-group radio changes (0.34.0)
      if (p.flags2 & ratcomms::HB2_RADIO_OFF) x["radio_off"] = true;  // takes radios off for a time and LoRa settings (item 32)
      if (p.flags2 & ratcomms::HB2_WIFI_OFF) x["wifi_off"] = true;    // its normal wireless is off for a time
      if (p.flags2 & ratcomms::HB2_BLE_TIMED) x["ble_timed"] = true;  // its Bluetooth is off for a time
      if (p.flags2 & ratcomms::HB2_BTLINK) x["btlink"] = true;        // it can use the Bluetooth link (item 30)
      if (p.flags2 & ratcomms::HB2_ON_BTLINK) x["on_btlink"] = true;
      if (p.flags & ratcomms::HB_AIR_KNOWN) {  // its firmware says whether it's really on air (0.32.0)
        x["air_known"] = true;
        x["air"] = (p.flags & ratcomms::HB_AIR) != 0;
      }
    }
    int8_t r = partnerRssi(p.node, p.quick ? ratcomms::VIA_ESPNOW : ratcomms::VIA_LORA);
    if (r) x["rssi"] = r;
  }
  d["drop_n"] = dropTotal;
  if (nDrops && dropTotal) dropJson(d["last"].to<JsonObject>(), drops[nDrops - 1]);
  missingJson(d, now);
  reply(d);
}

static bool nodeArg(const char* x, uint32_t& out) {
  uint8_t b[4];
  if (!unhex(x, b, 4)) return false;
  out = ((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3];
  return true;
}

// Tells the others (0 = all of them) to keep Bluetooth open for `sec`, or to turn it off (0).
static void tellBle(uint32_t to, uint32_t sec) {
  ratcomms::Message m;
  m.type = ratcomms::MSG_BLE_OPEN;
  m.to = to;
  m.age = (uint16_t)(sec > 3600 ? 3600 : sec);  // older firmware stops at an hour anyway
  if (sec > 3600) m.minutes = (uint16_t)((sec + 59) / 60);
  bleKeepMsg = m;
  bleKeepLeft = sec ? 4 : 6;
  bleKeepNext = millis();
}

// {"cmd":"ble_keep","min":60}: keep Bluetooth open on this board and every partner (opens it again if it closed).
// 1 minute to 24 hours (0.35.0; 1-60 before).
// With "node" only that board.
static void cmdBleKeep(JsonDocument& q) {
  int min = q["min"] | 60;
  if (min < 1 || min > 1440) return replyError("min must be 1-1440");
  uint32_t to = 0;
  const char* nd = q["node"] | "";
  if (*nd && !nodeArg(nd, to)) return replyError("node must be 8 hex characters");
  bool group = cfg.hasGroup && cfg.encrypt;
  if (to && to != nodeId && !group) return replyError("This group isn't encrypted, so the other boards can't be told");
  JsonDocument r;
  r["ok"] = true;
  r["here"] = true;  // Keep open from the app opens past the pairing lock (0.34.1)
  r["group"] = group;
  if (group && to != nodeId) tellBle(to, (uint32_t)min * 60);
  if (!to || to == nodeId) keepBleOpen(min * 60, millis());
  reply(r);
}

// {"cmd":"ble_off","node":"a1b2c3d4"}: turn Bluetooth off on one board until its next power-up; "all":true = every
// board (over Bluetooth: every other board, so the phone doesn't cut itself off).
static void cmdBleOff(JsonDocument& q) {
  uint32_t to = 0;
  bool all = q["all"] | false, viaBle = replySink != nullptr;
  if (!all && !nodeArg(q["node"] | "", to)) return replyError("which board?");
  if (to == nodeId && !all && viaBle) return replyError("Can't turn off Bluetooth while you're connected with it. Connect by USB to turn it off");
  if (to != nodeId && !(cfg.hasGroup && cfg.encrypt)) {
    if (!all || viaBle) return replyError("This group isn't encrypted, so the other boards can't be told");
  } else if (to != nodeId) {
    tellBle(all ? 0 : to, 0);
  }
  if (!viaBle && (all || to == nodeId)) shutBle(millis());
  JsonDocument r;
  r["ok"] = true;
  reply(r);
}

// ---------- long link test: runs on the board itself, so the phone can leave ----------
struct LtHead {
  uint32_t magic = 0x3254474C;
  uint32_t id = 0, durS = 0, gapMs = 1000, epoch = 0;
  uint32_t nodes[ratcomms::LT_MAX_RX] = {};
  ratcomms::LtSum sum[ratcomms::LT_MAX_RX];
  uint32_t rows = 0, gaps = 0;         // saved in the log files
  uint32_t health = 0, events = 0;
  uint16_t fw[ratcomms::LT_MAX_RX] = {};   // each receiver's firmware, once it has said
  uint32_t doneS = 0;                  // how far it got (final, once ended)
  uint16_t restarts = 0;
  uint8_t state = 0, nRx = 0, ch = 1, collected = 0;
};
enum { LT_NONE = 0, LT_RUNNING = 1, LT_DONE = 2, LT_STOPPED = 3 };
static const char *LT_HEAD_F = "/lt.hdr", *LT_ROWS_F = "/lt.bin", *LT_GAPS_F = "/lt.gap", *LT_HEALTH_F = "/lt.hlt", *LT_EVENTS_F = "/lt.evt";
static LtHead lt;
static bool ltFs = false;
static uint32_t ltBase = 0, ltFrom = 0;      // elapsed ms so far, and since when (millis)
static uint32_t ltEndedAt = 0;               // this power-up
static uint32_t ltMin = 0, ltLastSend = 0, ltFlushAt = 0;
static ratcomms::LtMinute ltNow[ratcomms::LT_MAX_RX];
static std::vector<uint8_t> ltRows, ltGaps, ltHealth, ltEvents;  // not saved yet
static bool ltPhone = false;
static bool ltRestarted = false;             // carried on after a restart: that gap isn't written down yet
static uint32_t ltRestartLen = 0;

static bool ltMount() {
  if (!ltFs) ltFs = LittleFS.begin(true);
  return ltFs;
}
static uint32_t ltElapsed(uint32_t now) { return lt.state == LT_RUNNING ? ltBase + (now - ltFrom) : lt.doneS * 1000u; }
// Bluetooth stays open while it runs, and after that until the log's collected (a day at most).
static bool ltHolds(uint32_t now) {
  if (lt.state == LT_RUNNING) return true;
  return lt.state != LT_NONE && !lt.collected && ltEndedAt && (int32_t)(now - ltEndedAt) < 86400000;
}

static void ltAppend(const char* f, std::vector<uint8_t>& v, uint32_t& count, size_t each) {
  if (v.empty()) return;
  File o = LittleFS.open(f, "a");
  if (o) {
    size_t n = o.write(v.data(), v.size());
    o.close();
    count += n / each;
  }
  v.clear();
}
static void ltSaveHead() {
  File o = LittleFS.open(LT_HEAD_F, "w");
  if (!o) return;
  o.write((const uint8_t*)&lt, sizeof lt);
  o.close();
}
static void ltFlush(uint32_t now) {
  ltFlushAt = now;
  ltAppend(LT_ROWS_F, ltRows, lt.rows, ratcomms::LT_ROW);
  ltAppend(LT_GAPS_F, ltGaps, lt.gaps, ratcomms::LT_GAP);
  ltAppend(LT_HEALTH_F, ltHealth, lt.health, ratcomms::LT_HEALTH);
  ltAppend(LT_EVENTS_F, ltEvents, lt.events, ratcomms::LT_EVENT);
  lt.doneS = ltElapsed(now) / 1000;
  ltSaveHead();
}
static void ltGap(uint32_t start, uint32_t len, uint16_t link, uint8_t rx, uint8_t flags) {
  if (lt.gaps + ltGaps.size() / ratcomms::LT_GAP >= 2000) return;  // a link that keeps flapping: the minute rows still tell the story
  ratcomms::LtGap g;
  g.startMs = start;
  g.lenMs = len;
  g.linkMs = link;
  g.rx = rx;
  g.flags = flags;
  uint8_t b[ratcomms::LT_GAP];
  ratcomms::ltPackGap(g, b);
  ltGaps.insert(ltGaps.end(), b, b + sizeof b);
}
// ---- the log's board health and events ----
struct LtPeer {           // what we last knew about a receiver
  bool heard = false, bleKnown = false, ble = false, phone = false, fault = false, radio = false;
  int8_t temp = 0;
  uint16_t heapKb = 0, heapMinKb = 0, boots = 0, outs = 0;
  uint32_t at = 0, missAt = 0, missed = 0;
};
static LtPeer ltPeer[ratcomms::LT_MAX_RX];
static struct { bool known = false, ble = false, phone = false, fault = false; uint16_t outs = 0; } ltMe;
static uint32_t ltRangeAt = 0;      // next distance reading
static uint32_t ltUnanswered = 0;

static void ltEvent(uint8_t board, uint8_t kind, uint8_t a, uint8_t b, uint32_t val, uint32_t at) {
  if (lt.state != LT_RUNNING || lt.events + ltEvents.size() / ratcomms::LT_EVENT >= 6000) return;
  ratcomms::LtEvent e;
  e.atMs = at;
  e.board = board;
  e.kind = kind;
  e.a = a;
  e.b = b;
  e.val = val;
  uint8_t o[ratcomms::LT_EVENT];
  ratcomms::ltPackEvent(e, o);
  ltEvents.insert(ltEvents.end(), o, o + sizeof o);
}
static uint32_t ltAt() { return ltElapsed(millis()); }

static void ltOnHealth(uint32_t from, const ratcomms::Message& m, uint32_t now) {
  if (lt.state != LT_RUNNING) return;
  for (int i = 0; i < lt.nRx; i++) {
    if (lt.nodes[i] != from) continue;
    LtPeer& p = ltPeer[i];
    bool phone = m.flags & ratcomms::HL_PHONE, fault = m.flags & ratcomms::HL_FAULT, radio = m.flags & ratcomms::HL_RADIO;
    if (p.heard && p.boots != m.boots) ltEvent(i, ratcomms::LTE_RESTART, m.value, 0, 0, ltAt());
    if (p.phone != phone) ltEvent(i, ratcomms::LTE_PHONE, phone, 0, 0, ltAt());
    if (p.fault != fault) ltEvent(i, ratcomms::LTE_FAULT, fault, 0, 0, ltAt());
    if (radio && !p.radio) ltEvent(i, ratcomms::LTE_RADIO, 1, 0, 0, ltAt());
    if (p.heard ? p.outs != m.outputs : m.outputs != 0) ltEvent(i, ratcomms::LTE_OUTPUTS, 0, 0, m.outputs, ltAt());
    p.heard = true;
    p.phone = phone;
    p.fault = fault;
    p.radio = radio;
    p.outs = m.outputs;
    p.boots = m.boots;
    p.temp = m.temp;
    p.heapKb = m.heapKb;
    p.heapMinKb = m.heapMinKb;
    p.at = now | 1;
    lt.fw[i] = m.fw;
  }
}

static void ltHealthRow(uint8_t board, int8_t temp, uint16_t heap, uint16_t low, uint32_t up) {
  ratcomms::LtHealth h;
  h.minute = (uint16_t)ltMin;
  h.board = board;
  h.temp = temp;
  h.heapKb = heap;
  h.heapMinKb = low;
  h.uptime = up;
  uint8_t o[ratcomms::LT_HEALTH];
  ratcomms::ltPackHealth(h, o);
  ltHealth.insert(ltHealth.end(), o, o + sizeof o);
}
static uint16_t kb(uint32_t b) { return b / 1024 > 65535 ? 65535 : (uint16_t)(b / 1024); }

static void ltHealthMinute(uint32_t now) {
  ltHealthRow(ratcomms::LT_SELF, (int8_t)lroundf(tempNow), kb(ESP.getFreeHeap()), kb(ESP.getMinFreeHeap()), now / 1000);
  for (int i = 0; i < lt.nRx; i++) {
    const LtPeer& p = ltPeer[i];
    if (!p.at || now - p.at > 70000) continue;  // off, out of range, or older firmware: nothing to write down
    uint32_t up = 0;
    for (int k = 0; k < partners.count(); k++)
      if (partners.at(k).node == lt.nodes[i]) up = partners.at(k).uptime + (now - partners.at(k).beatAt) / 1000;
    ltHealthRow((uint8_t)i, p.temp, p.heapKb, p.heapMinKb, up);
  }
}

// Changes on this board and in the receivers' check-ins.
static void ltWatchEvents(uint32_t now) {
  uint32_t at = ltElapsed(now);
  bool ble = bleLeft(now) != 0, phone = bleLinked(), fault = router.fault();
  uint16_t outs = router.outputMask();
  if (!ltMe.known || ltMe.ble != ble) ltEvent(ratcomms::LT_SELF, ratcomms::LTE_BLE, ble, 0, 0, at);
  if (ltMe.phone != phone) ltEvent(ratcomms::LT_SELF, ratcomms::LTE_PHONE, phone, 0, 0, at);
  if (ltMe.fault != fault) ltEvent(ratcomms::LT_SELF, ratcomms::LTE_FAULT, fault, 0, 0, at);
  if (cfg.nOut && (ltMe.known ? ltMe.outs != outs : outs != 0)) ltEvent(ratcomms::LT_SELF, ratcomms::LTE_OUTPUTS, 0, 0, outs, at);
  ltMe.known = true;
  ltMe.ble = ble;
  ltMe.phone = phone;
  ltMe.fault = fault;
  ltMe.outs = outs;
  for (int k = 0; k < partners.count(); k++) {
    const ratcomms::Partner& q = partners.at(k);
    if (!q.ext || partners.gone(q, now)) continue;
    for (int i = 0; i < lt.nRx; i++) {
      if (lt.nodes[i] != q.node) continue;
      bool open = q.bleLeft != 0;
      if (!ltPeer[i].bleKnown || ltPeer[i].ble != open) ltEvent((uint8_t)i, ratcomms::LTE_BLE, open, 0, 0, at);
      ltPeer[i].bleKnown = true;
      ltPeer[i].ble = open;
    }
  }
}

// A run of unanswered test messages is one event: when it began, and how many.
static void ltMissDone(int i) {
  LtPeer& p = ltPeer[i];
  if (p.missed) ltEvent((uint8_t)i, ratcomms::LTE_MISSED, 0, 0, p.missed, p.missAt);
  p.missed = 0;
}

// A real switch was pressed or let go on this board.
static void ltOnInput(uint8_t ch, bool on) { ltEvent(ratcomms::LT_SELF, ratcomms::LTE_INPUT, ch, on, 0, ltAt()); }

static void ltForget() {
  for (auto& p : ltPeer) p = LtPeer();
  ltMe.known = ltMe.ble = ltMe.phone = ltMe.fault = false;
  ltMe.outs = 0;
  ltUnanswered = acks.unanswered();
}

static void ltOnDrop(const ratcomms::Drop& d, uint32_t now) {
  if (lt.state != LT_RUNNING) return;
  for (int i = 0; i < lt.nRx; i++) {
    if (lt.nodes[i] != d.node) continue;
    uint32_t el = ltElapsed(now);
    ltGap(el > d.outMs ? el - d.outMs : 0, d.outMs, d.linkMs, i, d.flags);
  }
}
static void ltCloseMinute() {
  for (int i = 0; i < lt.nRx; i++) {
    if (ltNow[i].empty()) continue;
    uint8_t b[ratcomms::LT_ROW];
    ratcomms::ltPack(ltNow[i].close((uint16_t)ltMin, i, ltPhone, lt.sum[i]), b);
    ltRows.insert(ltRows.end(), b, b + sizeof b);
  }
  ltHealthMinute(millis());
  ltPhone = false;
}
// The partner that timed our restart says how long we were off: the test's clock moves on by that much.
static void ltWriteRestart() {
  if (!ltRestarted) return;
  ltRestarted = false;
  ltGap(ltBase, ltRestartLen, linkMs > 65535 ? 65535 : (uint16_t)linkMs, ratcomms::LT_SELF, ratcomms::DROP_REBOOT | ratcomms::DROP_SELF);
  ltBase += ltRestartLen;
  ltMin = ltElapsed(millis()) / 60000;
}
static void ltOnRestartTimed(uint32_t outMs) {
  if (!ltRestarted) return;
  ltRestartLen = outMs;
  ltWriteRestart();
}
static void ltEnd(uint8_t state, uint32_t now) {
  if (lt.state != LT_RUNNING) return;
  ltWriteRestart();
  for (int i = 0; i < lt.nRx; i++) ltMissDone(i);
  ltCloseMinute();
  uint32_t el = ltElapsed(now) / 1000;
  lt.doneS = el > lt.durS ? lt.durS : el;
  lt.state = state;
  ltEndedAt = now | 1;
  ltRec.used = false;
  ltFlush(now);
  prefs.remove("ltm");
  logLine("Long link test finished");
}

// Called at power-up: carry on with a test that was running, or keep its log to collect.
static void ltResume() {
  bool was = prefs.isKey("ltm");
  if (!was && !prefs.isKey("lts")) return;  // none was ever run: don't touch the file system
  if (!ltMount()) return;
  File f = LittleFS.open(LT_HEAD_F, "r");
  if (!f) return;
  LtHead h;
  bool ok = f.read((uint8_t*)&h, sizeof h) == sizeof h && h.magic == LtHead().magic && h.nRx <= ratcomms::LT_MAX_RX;
  f.close();
  if (!ok) return;
  lt = h;
  if (lt.state != LT_RUNNING) return;
  if (!was || !cfg.hasGroup) {
    lt.state = LT_STOPPED;
    ltSaveHead();
    return;
  }
  uint32_t saved = lt.doneS, minute = prefs.getUInt("ltm", 0) * 60;
  ltBase = (minute > saved ? minute : saved) * 1000u;
  ltFrom = ltFlushAt = millis();
  ltMin = ltBase / 60000;
  lt.restarts++;
  ltRestarted = true;
  ltRestartLen = 0;
  ltForget();
  ltRangeAt = (millis() + 60000) | 1;
  ltEvent(ratcomms::LT_SELF, ratcomms::LTE_RESTART, (uint8_t)esp_reset_reason(), 0, 0, ltBase);
  logLine("Long link test: carrying on after a restart");
}

static void ltAccount() {
  ltRec.used = false;
  for (int i = 0; i < lt.nRx; i++) {
    const TestAck* a = nullptr;
    for (int k = 0; k < ltRec.nAck; k++)
      if (ltRec.ack[k].node == lt.nodes[i]) a = &ltRec.ack[k];
    ratcomms::LtSum& s = lt.sum[i];
    s.sent++;
    if (!a) {
      s.lost++;
      ltNow[i].miss();
      if (!ltPeer[i].missed++) ltPeer[i].missAt = ltElapsed(ltRec.sent);
      continue;
    }
    ltMissDone(i);
    bool again = ltRec.resends && a->ms >= ltRec.interval;
    s.got++;
    s.sumMs += a->ms;
    if (again) s.resent++;
    if (a->ms < s.minMs) s.minMs = a->ms;
    if (a->ms > s.maxMs) s.maxMs = a->ms;
    ltNow[i].answer(a->ms, again, a->rssi, a->back);
  }
}

static void ltRange(uint32_t now);
static void ltPoll(uint32_t now) {
  if (lt.state != LT_RUNNING) return;
  askWatch(now, 15);
  if (ltRestarted && now > 20000) ltWriteRestart();  // nobody timed it: note the restart anyway
  if (bleLinked()) ltPhone = true;
  ltWatchEvents(now);
  for (uint32_t u = acks.unanswered(); ltUnanswered < u; ltUnanswered++) ltEvent(ratcomms::LT_SELF, ratcomms::LTE_NOANSWER, 0, 0, 0, ltElapsed(now));
  ltRange(now);
  testResend(ltRec, now);
  if (ltRec.used && (testDone(ltRec) || (!ltRec.left && (int32_t)(now - ltRec.next) >= 0))) ltAccount();
  uint32_t el = ltElapsed(now);
  if (el / 60000 != ltMin) {
    ltCloseMinute();
    ltMin = el / 60000;
    prefs.putUInt("ltm", ltMin);
    if (now - ltFlushAt >= 595000) ltFlush(now);  // every 10 minutes
  }
  if (ltEvents.size() > 6000) ltFlush(now);
  if (!ltGaps.empty() && now - ltFlushAt >= 60000) ltFlush(now);  // a dropout: worth saving sooner
  if (el >= lt.durS * 1000u) {
    if (!ltRec.used) ltEnd(LT_DONE, now);
    return;
  }
  if (!ltRec.used && now - ltLastSend >= lt.gapMs) {
    ltLastSend = now;
    memset(&ltRec, 0, sizeof ltRec);
    ltRec.used = true;
    ltRec.seq = ++eventSeq;
    ltRec.ch = lt.ch;
    ltRec.on = ltRec.dry = 1;
    ltRec.flags = ratcomms::EV_QUIET;
    ltRec.nExp = lt.nRx;
    memcpy(ltRec.expect, lt.nodes, sizeof ltRec.expect);
    testTiming(ltRec, now);
    testSend(ltRec, now);
  }
}

static void ltStatus() {
  uint32_t now = millis();
  static const char* st[] = {"none", "running", "done", "stopped"};
  JsonDocument d;
  d["ok"] = true;
  d["state"] = st[lt.state & 3];
  if (lt.state) {
    if (useEspNow()) d["lr"] = prefs.getBool("ltlr", false);  // ESP-NOW long range mode when it started (0.31.0)
    d["id"] = lt.id;
    d["s"] = lt.durS;
    d["el"] = ltElapsed(now) / 1000;
    d["epoch"] = lt.epoch;
    d["gap"] = lt.gapMs;
    d["rows"] = lt.rows + ltRows.size() / ratcomms::LT_ROW;
    d["gaps"] = lt.gaps + ltGaps.size() / ratcomms::LT_GAP;
    d["health"] = lt.health + ltHealth.size() / ratcomms::LT_HEALTH;
    d["events"] = lt.events + ltEvents.size() / ratcomms::LT_EVENT;
    d["restarts"] = lt.restarts;
    d["collected"] = lt.collected != 0;
    if (bleShut) d["ble_off"] = true;  // turned off from the app: not held open for this
    JsonArray a = d["rx"].to<JsonArray>();
    for (int i = 0; i < lt.nRx; i++) {
      const ratcomms::LtSum& s = lt.sum[i];
      JsonObject x = a.add<JsonObject>();
      x["node"] = idHex(lt.nodes[i]);
      if (lt.fw[i]) x["fw"] = "0." + String(lt.fw[i] >> 8) + "." + String(lt.fw[i] & 255);
      x["sent"] = s.sent;
      x["got"] = s.got;
      x["lost"] = s.lost;
      x["resent"] = s.resent;
      if (s.got) {
        x["min"] = s.minMs;
        x["avg"] = s.sumMs / s.got;
        x["max"] = s.maxMs;
      }
      if (s.worstLost || s.worstResent) {
        x["wm"] = s.worstMin;
        x["wl"] = s.worstLost;
        x["wr"] = s.worstResent;
      }
    }
  }
  reply(d);
}

// Part of a log file plus what isn't saved yet, as hex.
static void ltPage(const char* f, const std::vector<uint8_t>& tail, uint32_t saved, size_t each, uint32_t from, uint32_t n) {
  std::vector<uint8_t> out;
  uint32_t total = saved + tail.size() / each;
  if (n > 100) n = 100;
  if (from > total) from = total;
  if (from + n > total) n = total - from;
  if (n && from < saved && ltMount()) {
    uint32_t k = from + n > saved ? saved - from : n;
    out.resize(k * each);
    File i = LittleFS.open(f, "r");
    if (!i || !i.seek(from * each) || i.read(out.data(), out.size()) != out.size()) {
      if (i) i.close();
      return replyError("couldn't read the log");
    }
    i.close();
  }
  for (uint32_t i = from + out.size() / each; i < from + n; i++)
    out.insert(out.end(), tail.begin() + (i - saved) * each, tail.begin() + (i - saved + 1) * each);
  JsonDocument d;
  d["ok"] = true;
  d["from"] = from;
  d["n"] = n;
  d["total"] = total;
  d["data"] = hex(out.data(), out.size());
  reply(d);
}

// {"cmd":"lt"} how it's going; {"cmd":"lt","do":"start","s":3600,"nodes":[..],"epoch":1766000000}; "stop"; "collected";
// {"cmd":"lt","do":"rows","from":0,"n":50} "gaps", "health" and "events": the log, see longtest.h.
static void cmdLongTest(JsonDocument& q) {
  String what = (const char*)(q["do"] | "");
  uint32_t now = millis();
  if (what == "rows") return ltPage(LT_ROWS_F, ltRows, lt.rows, ratcomms::LT_ROW, q["from"] | 0u, q["n"] | 50u);
  if (what == "gaps") return ltPage(LT_GAPS_F, ltGaps, lt.gaps, ratcomms::LT_GAP, q["from"] | 0u, q["n"] | 50u);
  if (what == "health") return ltPage(LT_HEALTH_F, ltHealth, lt.health, ratcomms::LT_HEALTH, q["from"] | 0u, q["n"] | 50u);
  if (what == "events") return ltPage(LT_EVENTS_F, ltEvents, lt.events, ratcomms::LT_EVENT, q["from"] | 0u, q["n"] | 50u);
  if (what == "stop") {
    ltEnd(LT_STOPPED, now);
    return ltStatus();
  }
  if (what == "collected") {
    if (lt.state != LT_NONE && lt.state != LT_RUNNING) {
      lt.collected = 1;
      ltSaveHead();
    }
    return ltStatus();
  }
  if (what != "start") return ltStatus();
  if (!cfg.hasGroup) return replyError("this board isn't in a group yet");
  if (lt.state == LT_RUNNING) return replyError("a long test is already running: stop it first");
  uint32_t s = q["s"] | 0u;
  if (s < 60 || s > 86400) return replyError("s must be 60-86400");
  LtHead h;
  for (JsonVariant v : q["nodes"].as<JsonArray>()) {
    uint8_t b[4];
    const char* x = v | "";
    if (h.nRx < ratcomms::LT_MAX_RX && unhex(x, b, 4))
      h.nodes[h.nRx++] = ((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3];
  }
  if (!h.nRx) return replyError("pick at least one receiver");
  if (!ltMount()) return replyError("this board couldn't open its storage for the log");
  LittleFS.remove(LT_ROWS_F);
  LittleFS.remove(LT_GAPS_F);
  LittleFS.remove(LT_HEALTH_F);
  LittleFS.remove(LT_EVENTS_F);
  h.id = esp_random() & 0x7FFFFFFF;
  h.durS = s;
  h.gapMs = quickLinkUp() ? 1000 : 10000;  // long range only: slow, and shared with everyone else
  h.epoch = q["epoch"] | 0u;
  h.ch = cfg.nIn ? cfg.in[0].ch : 1;
  h.state = LT_RUNNING;
  lt = h;
  now = millis();
  ltBase = 0;
  ltFrom = ltFlushAt = now;
  ltMin = 0;
  ltLastSend = now - h.gapMs;
  ltEndedAt = 0;
  ltRows.clear();
  ltGaps.clear();
  ltHealth.clear();
  ltEvents.clear();
  ltForget();
  ltRangeAt = (now + 5000) | 1;
  ltRestarted = false;
  ltRec.used = false;
  for (auto& m : ltNow) m = ratcomms::LtMinute();
  ltSaveHead();
  prefs.putUInt("ltm", 0);
  prefs.putBool("lts", true);
  prefs.putBool("ltlr", lrSending());  // which ESP-NOW mode the test ran in (0.31.0), for its report
  logLine("Long link test started: " + String(s / 60) + " minutes");
  ltStatus();
}

// ---------- distance to a partner, by timing the radio signal (Wi-Fi fine timing measurement) ----------
// The far board has to act as an access point to answer timing frames, so it's asked first, does it for a few
// seconds (hidden, random password, nobody can join) and goes back to normal. Messages carry on throughout.
static uint32_t rangeApUntil = 0;
static uint8_t rangeMac[6];

static void rangeApStop() {
  rangeApUntil = 0;
  if (!rangeApOn) return;
  rangeApOn = false;
  esp_wifi_set_mode(WIFI_MODE_STA);
  esp_wifi_set_channel(cfg.channel, WIFI_SECOND_CHAN_NONE);
  listenBoth();  // in case the mode change put the protocols back
  applyRate();
}

static bool rangeApStart() {
  if (rangeApOn) return true;
  if (!espnowReady || esp_wifi_set_mode(WIFI_MODE_APSTA) != ESP_OK) return false;
  wifi_config_t c;
  memset(&c, 0, sizeof c);
  uint8_t pw[16];
  esp_fill_random(pw, sizeof pw);
  String p = hex(pw, sizeof pw);
  memcpy(c.ap.ssid, "rc", 2);
  c.ap.ssid_len = 2;
  memcpy(c.ap.password, p.c_str(), p.length());
  c.ap.channel = cfg.channel;
  c.ap.authmode = WIFI_AUTH_WPA2_PSK;
  c.ap.ssid_hidden = 1;
  c.ap.max_connection = 1;
  c.ap.beacon_interval = 100;
  c.ap.ftm_responder = true;
  rangeApOn = true;
  if (esp_wifi_set_config(WIFI_IF_AP, &c) != ESP_OK || esp_wifi_get_mac(WIFI_IF_AP, rangeMac) != ESP_OK) {
    rangeApStop();
    return false;
  }
  esp_wifi_set_channel(cfg.channel, WIFI_SECOND_CHAN_NONE);
  return true;
}

static ratcomms::RangeJob rangeJob;
static volatile uint8_t rangeGot = 0;      // a report came in: 1 = a distance, 2 = it didn't work
static volatile uint32_t rangeCm = 0;

static void onRangeReport(arduino_event_id_t, arduino_event_info_t info) {
  wifi_event_ftm_report_t& r = info.wifi_ftm_report;
  if (r.ftm_report_data) free(r.ftm_report_data);
  rangeCm = r.dist_est;
  rangeGot = r.status == FTM_STATUS_SUCCESS ? 1 : 2;
}

static void rangeSend(uint32_t to, uint16_t seq, uint8_t step, uint8_t sec) {
  ratcomms::Message m;
  m.type = ratcomms::MSG_RANGE;
  m.to = to;
  m.eventSeq = seq;
  m.value = step;
  m.channel = cfg.channel;
  m.age = sec;
  if (step == ratcomms::RANGE_READY) memcpy(m.mac, rangeMac, 6);
  sendMessage(m, 1, 0);
}

static void onRangeMsg(uint32_t from, const ratcomms::Message& m, uint32_t now) {
  if (m.value == ratcomms::RANGE_ASK) {
    if (!rangeApStart()) return;
    rangeApUntil = (now + (m.age > 30 ? 30 : m.age < 2 ? 2 : m.age) * 1000u) | 1;
    rangeSend(from, m.eventSeq, ratcomms::RANGE_READY, 0);
  } else if (m.value == ratcomms::RANGE_DONE) {
    if (rangeApOn) rangeApUntil = (now + 50) | 1;
  } else if (m.value == ratcomms::RANGE_READY) {
    rangeJob.onReady(from, m.eventSeq, m.mac, m.channel, now);
  }
}

static bool rangeStart(const uint32_t* nodes, int n, bool hold) {
  if (!espnowReady || rangeJob.busy() || !n) return false;
  static bool hooked = false;
  if (!hooked) {
    hooked = true;
    WiFi.onEvent(onRangeReport, ARDUINO_EVENT_WIFI_FTM_REPORT);
  }
  rangeJob.start(nodes, n, hold, (uint16_t)esp_random(), millis());
  return true;
}

static void rangePoll(uint32_t now) {
  if (rangeApOn && rangeApUntil && (int32_t)(now - rangeApUntil) >= 0) rangeApStop();
  if (rangeGot) {
    uint8_t g = rangeGot;
    uint32_t cm = rangeCm;
    rangeGot = 0;
    rangeJob.onReport(g == 1, cm, now);
  }
  switch (rangeJob.poll(now)) {
    case ratcomms::RangeJob::DO_ASK:
      rangeSend(rangeJob.node(), rangeJob.seq(), ratcomms::RANGE_ASK, rangeJob.hold() ? 12 : 6);
      break;
    case ratcomms::RangeJob::DO_FIND: {  // the radio has to have seen the other board before it will time it
      wifi_scan_config_t sc;
      memset(&sc, 0, sizeof sc);
      sc.bssid = (uint8_t*)rangeJob.mac();
      sc.channel = rangeJob.channel();
      sc.show_hidden = true;
      sc.scan_type = WIFI_SCAN_TYPE_ACTIVE;
      sc.scan_time.active.min = 110;
      sc.scan_time.active.max = 130;
      esp_wifi_scan_start(&sc, false);
      break;
    }
    case ratcomms::RangeJob::DO_TIME: {
      WiFi.scanDelete();
      esp_wifi_set_channel(cfg.channel, WIFI_SECOND_CHAN_NONE);
      if (rangeJob.tries() == 3 && sniffing) {  // not working: try without the signal readings running
        esp_wifi_set_promiscuous(false);
        sniffing = false;
      }
      wifi_ftm_initiator_cfg_t f;
      memset(&f, 0, sizeof f);
      memcpy(f.resp_mac, rangeJob.mac(), 6);
      f.channel = rangeJob.channel();
      f.frm_count = 16;
      f.burst_period = 2;
      if (esp_wifi_ftm_initiate_session(&f) != ESP_OK) rangeJob.onReport(false, 0, now);
      break;
    }
    case ratcomms::RangeJob::DO_END:
      esp_wifi_ftm_end_session();
      break;
    case ratcomms::RangeJob::DO_NEXT:  // finished with this one
      if (!rangeJob.hold()) rangeSend(rangeJob.node(), rangeJob.seq(), ratcomms::RANGE_DONE, 0);
      sniffOn();
      break;
    default: break;
  }
}

// Adds "lo" and "hi" (cm) and "rssi": a rough distance from the board's signal, or "unheard".
static void rangeGuess(JsonObject x, uint32_t node, bool lora) {
  int8_t rssi = partnerRssi(node, lora ? ratcomms::VIA_LORA : ratcomms::VIA_ESPNOW);
  if (!rssi && !lora) {
    rssi = partnerRssi(node, ratcomms::VIA_LORA);
    lora = rssi != 0;
  }
  uint32_t lo, hi;
  if (!ratcomms::rssiGuess(rssi, lora ? cfg.loraPower : 20, lora, lo, hi)) {
    x["unheard"] = true;
    return;
  }
  x["lo"] = lo;
  x["hi"] = hi;
  x["rssi"] = rssi;
  x["via"] = lora ? "lora" : "espnow";
}

// {"cmd":"range","nodes":["a1b2c3d4"]}: measure how far away these boards are. "hold": more readings will follow.
// On a long-range-only group: {"ok":true,"guess":[{"node","lo","hi","rssi"} or {"node","unheard":true}]}, a rough guess.
static void cmdRange(JsonDocument& q) {
  if (!cfg.hasGroup) return replyError("this board isn't in a group yet");
  uint32_t nodes[ratcomms::RangeJob::MAX];
  int n = 0;
  for (JsonVariant v : q["nodes"].as<JsonArray>())
    if (n < ratcomms::RangeJob::MAX && nodeArg(v | "", nodes[n])) n++;
  if (!n) return replyError("pick at least one receiver");
  if (!useEspNow() || !espnowReady) {
    // Long range only: the signal can't be timed, so give a rough guess from how strong it is.
    JsonDocument r;
    r["ok"] = true;
    r["started"] = false;
    JsonArray a = r["guess"].to<JsonArray>();
    for (int i = 0; i < n; i++) {
      JsonObject x = a.add<JsonObject>();
      x["node"] = idHex(nodes[i]);
      rangeGuess(x, nodes[i], true);
    }
    reply(r);
    return;
  }
  bool started = rangeStart(nodes, n, q["hold"] | false);
  JsonDocument r;
  r["ok"] = true;
  r["started"] = started;  // false: the last one is still going
  reply(r);
}

// {"cmd":"rangestat"}: the latest reading for each board.
static void cmdRangeStat() {
  static const char* st[] = {"waiting", "ok", "silent", "failed"};
  JsonDocument d;
  d["ok"] = true;
  d["busy"] = rangeJob.busy();
  uint32_t now = millis();
  JsonArray a = d["range"].to<JsonArray>();
  for (int i = 0; i < rangeJob.count(); i++) {
    const ratcomms::RangeResult& r = rangeJob.result(i);
    JsonObject x = a.add<JsonObject>();
    x["node"] = idHex(r.node);
    x["state"] = st[r.state & 3];
    if (r.state == ratcomms::RangeResult::OK) {
      x["cm"] = r.cm;
      x["n"] = r.n;
      x["spread"] = r.spread;
    } else if (r.state != ratcomms::RangeResult::WAITING) {
      rangeGuess(x, r.node, false);  // couldn't time it: a rough guess from signal strength instead
    }
    x["age"] = now - r.at;
  }
  reply(d);
}

// During a long test: the distance every 10 minutes, while nobody's using a switch.
static void ltRange(uint32_t now) {
  static bool mine = false;
  if (mine && !rangeJob.busy()) {
    mine = false;
    for (int i = 0; i < rangeJob.count(); i++) {
      const ratcomms::RangeResult& r = rangeJob.result(i);
      if (r.state != ratcomms::RangeResult::OK) continue;
      for (int k = 0; k < lt.nRx; k++)
        if (lt.nodes[k] == r.node) ltEvent((uint8_t)k, ratcomms::LTE_RANGE, r.n, 0, r.cm, ltElapsed(now));
    }
  }
  if (!useEspNow() || !ltRangeAt || (int32_t)(now - ltRangeAt) < 0 || rangeJob.busy()) return;
  if (inputMaskRaw()) return;  // something's held on: leave the radio alone
  ltRangeAt = (now + 600000) | 1;
  mine = rangeStart(lt.nodes, lt.nRx, false);
}

// While a partner runs a long test (it asks everyone to check in fast), tell it how this board is doing:
// every 20 s, and straight away when something changes.
static void fillHealth(ratcomms::Message& m) {
  m.type = ratcomms::MSG_HEALTH;
  m.temp = (int8_t)lroundf(tempNow);
  m.heapKb = kb(ESP.getFreeHeap());
  m.heapMinKb = kb(ESP.getMinFreeHeap());
  m.value = (uint8_t)esp_reset_reason();
  m.boots = (uint16_t)life.boots;
  m.outputs = router.outputMask();
  int maj = 0, mi = 0, pa = 0;
  sscanf(FW_VERSION, "%d.%d.%d", &maj, &mi, &pa);
  m.fw = (uint16_t)(mi * 256 + pa);
}
static void sendBeat(uint32_t now, bool slowToo);
// In a group with a gateway (0.43.0): check in when an output changes, at most once a second, and say how this board is every hour.
static void gwAroundPoll(uint32_t now) {
  static uint16_t lastOuts = 0;
  static uint32_t beatAt = 0, healthAt = 0;
  if (!cfg.hasGroup || !gwAround()) return;
  uint16_t outs = router.outputMask();
  if (outs != lastOuts && now - beatAt >= 1000) {
    lastOuts = outs;
    beatAt = now;
    sendBeat(now, false);
  }
  if (now > 60000 && (!healthAt || (int32_t)(now - healthAt) >= 3600000)) {
    healthAt = now | 1;
    ratcomms::Message m;
    fillHealth(m);
    sendMessage(m, 1, 0);
  }
}

static void healthPoll(uint32_t now) {
  static uint32_t sentAt = 0;
  static uint8_t lastFlags = 0;
  static uint16_t lastOuts = 0;
  if (!cfg.hasGroup || !watchUntil || lt.state == LT_RUNNING) return;
  uint8_t f = (bleLinked() ? ratcomms::HL_PHONE : 0) | (router.fault() ? ratcomms::HL_FAULT : 0) | (radioFault ? ratcomms::HL_RADIO : 0);
  uint16_t outs = router.outputMask();
  bool changed = f != lastFlags || outs != lastOuts;
  if (sentAt && now - sentAt < (changed ? 1000u : 20000u)) return;
  sentAt = now | 1;
  lastFlags = f;
  lastOuts = outs;
  ratcomms::Message m;
  fillHealth(m);
  m.flags = f;
  sendMessage(m, 1, 0);
}

// ---------- board stats ----------
static const char* restartName(uint8_t r) {
  switch (r) {
    case ESP_RST_POWERON: return "power";
    case ESP_RST_EXT: return "reset pin";
    case ESP_RST_SW: return "restart";
    case ESP_RST_PANIC: return "crash";
    case ESP_RST_INT_WDT: case ESP_RST_TASK_WDT: case ESP_RST_WDT: return "froze";
    case ESP_RST_DEEPSLEEP: return "sleep";
    case ESP_RST_BROWNOUT: return "brownout";
    default: return "unknown";
  }
}

static void saveLife() {
  prefs.putBytes("life", &life, sizeof life);
}

// Once per power-up: count it, and note why the last run ended and how long it ran.
static void loadStats() {
  if (prefs.getBytesLength("life") == sizeof(Life)) prefs.getBytes("life", &life, sizeof life);
  size_t rn = prefs.getBytesLength("rst");
  if (rn && rn % sizeof(Restart) == 0 && rn <= sizeof restarts) {
    prefs.getBytes("rst", restarts, rn);
    nRestarts = rn / sizeof(Restart);
  }
  uint32_t lastRun = life.lastRunSec;
  if (rtcMagic == RTC_MAGIC && rtcUptime >= lastRun) {  // a restart without a power cut: the exact time is known
    life.lifeSec += rtcUptime - lastRun;
    lastRun = rtcUptime;
  }
  life.boots++;
  life.lastRunSec = 0;
  if (nRestarts == 20) memmove(restarts, restarts + 1, 19 * sizeof(Restart));
  else nRestarts++;
  restarts[nRestarts - 1].why = (uint8_t)esp_reset_reason();
  restarts[nRestarts - 1].runSec = lastRun;
  prefs.putBytes("rst", restarts, nRestarts * sizeof(Restart));
  saveLife();
  lifeBase = life;
  rtcMagic = RTC_MAGIC;
  rtcUptime = 0;
}

static void statsPoll(uint32_t now) {
  static uint32_t lastSec = 0, lastTemp = 0, lastSave = 0;
  if (now - lastSec >= 1000) {
    lastSec = now;
    rtcUptime = now / 1000;
  }
  if (!lastTemp || now - lastTemp >= 5000) {
    lastTemp = now;
    bool hearing = false;  // signal readings stopped for any reason: start them again
    if (sniffing && esp_wifi_get_promiscuous(&hearing) == ESP_OK && !hearing) {
      sniffing = false;
      sniffOn();
    }
    // Not while a phone is on (0.45.1): it shares the chip's analog control lines with the radio, and a TX crashed inside the Bluetooth
    // library with a phone connected on 22 Dec 2026. Not proven to be the cause: one thing less going on while that's found.
    float t = bleLinked() ? -100 : temperatureRead();
    if (t > -40 && t < 150) {
      tempNow = t;
      if (t > tempMaxRun) tempMaxRun = t;
    }
  }
  if (now - lastSave >= 600000) {  // every 10 minutes
    lastSave = now;
    uint32_t run = now / 1000;
    life.lifeSec = lifeBase.lifeSec + run;
    life.lastRunSec = run;
    life.sent = lifeBase.sent + statSent;
    life.recv = lifeBase.recv + statRecv;
    life.resent = lifeBase.resent + acks.resends();
    life.lost = lifeBase.lost + acks.unanswered();
    life.bleConns = lifeBase.bleConns + statBle;
    if (tempMaxRun > life.tmax) life.tmax = tempMaxRun;
    saveLife();
  }
}

static uint32_t lifeNow() { return lifeBase.lifeSec + millis() / 1000; }

// {"cmd":"stats"} or {"cmd":"stats","reset":true} (starts this power-up's counters again).
static void cmdStats(JsonDocument& q) {
  uint32_t now = millis();
  if (q["reset"] | false) {
    resetSent = statSent;
    resetRecv = statRecv;
    resetAcks[0] = acks.sent();
    resetAcks[1] = acks.acked();
    resetAcks[2] = acks.resends();
    resetAcks[3] = acks.unanswered();
    portENTER_CRITICAL(&heardMux);
    for (int i = 0; i < nHeard; i++) heard[i].worst = heard[i].rssi;
    portEXIT_CRITICAL(&heardMux);
  }
  JsonDocument d;
  d["ok"] = true;
  d["fw"] = FW_VERSION;
  d["board"] = RC_BOARD;
  d["node"] = idHex(nodeId);
  d["uptime"] = now / 1000;
  d["temp"] = tempNow;
  d["temp_max_run"] = tempMaxRun;
  d["temp_max"] = tempMaxRun > life.tmax ? tempMaxRun : life.tmax;
  d["heap"] = ESP.getFreeHeap();
  d["heap_min"] = ESP.getMinFreeHeap();
  d["boots"] = life.boots;
  d["life_s"] = lifeNow();
  d["cfg_saves"] = life.cfgSaves;
  if (life.cfgSaves) d["cfg_age_s"] = lifeNow() - life.cfgAt;
  d["ble"] = statBle;
  d["ble_life"] = lifeBase.bleConns + statBle;
  d["ble_fix"] = bleFixes();  // Bluetooth meant to be open but not advertising: started again (0.32.0)
  if (bleStuck()) d["ble_stuck"] = true;  // ...and it gave up trying until Bluetooth is next opened (0.32.2)
  JsonArray rs = d["restarts"].to<JsonArray>();  // newest last
  for (int i = 0; i < nRestarts; i++) {
    JsonObject x = rs.add<JsonObject>();
    x["why"] = restartName(restarts[i].why);
    x["run_s"] = restarts[i].runSec;
  }
  JsonObject c = d["counts"].to<JsonObject>();  // since power-up (or the last reset)
  c["sent"] = statSent - resetSent;
  c["recv"] = statRecv - resetRecv;
  c["events"] = acks.sent() - resetAcks[0];
  c["answered"] = acks.acked() - resetAcks[1];
  c["resent"] = acks.resends() - resetAcks[2];
  c["lost"] = acks.unanswered() - resetAcks[3];
  JsonObject l = d["life"].to<JsonObject>();
  l["sent"] = lifeBase.sent + statSent;
  l["recv"] = lifeBase.recv + statRecv;
  l["resent"] = lifeBase.resent + acks.resends();
  l["lost"] = lifeBase.lost + acks.unanswered();
  d["link"] = cfg.link;
  if (wiredUp) d["cable"] = true;
  JsonArray ps = d["partners"].to<JsonArray>();
  portENTER_CRITICAL(&heardMux);
  Heard copy[24];
  int n = nHeard;
  memcpy(copy, heard, sizeof copy);
  portEXIT_CRITICAL(&heardMux);
  for (int i = 0; i < n; i++) {
    if (!copy[i].ours || memcmp(copy[i].group, cfg.group, 4) != 0 || copy[i].node == nodeId) continue;
    JsonObject x = ps.add<JsonObject>();
    x["node"] = idHex(copy[i].node);
    x["rssi"] = copy[i].rssi;
    x["worst"] = copy[i].worst;
    x["age"] = (now - copy[i].last) / 1000.0;
    x["via"] = copy[i].via == 3 ? "bt" : copy[i].via ? "lora" : "espnow";  // 3: the Bluetooth link (item 30)
    if (copy[i].via == 1) x["snr"] = copy[i].snr;
    x["online"] = router.sourceOnline(copy[i].node);
  }
  reply(d);
}

// ---------- self-test: prove this board's encryption works with its group key ----------
// Seals a test message with the real group key, opens it again, checks a tampered copy and a
// wrong group are rejected, and checks the replay guard refuses repeats. Nothing is sent.
static void cmdSelftest() {
  if (!cfg.hasGroup) return replyError("not in a group yet");
  JsonDocument d;
  d["ok"] = true;
  d["encrypt"] = cfg.encrypt;
  d["group"] = hex(cfg.group, 4);
  const char* msg = "ratcomms self-test";
  uint8_t frame[ratcomms::MAX_FRAME], pt[64];
  ratcomms::Header h, got;
  memcpy(h.group, cfg.group, 4);
  h.sender = nodeId;
  h.counter = 1;
  uint8_t tk[32];  // the old group key while it's kept, else a throwaway one (the frame code is the same)
  if (cfg.hasOld) memcpy(tk, cfg.key, 32);
  else esp_fill_random(tk, 32);
  size_t n = cfg.encrypt ? ratcomms::seal(tk, h, (const uint8_t*)msg, strlen(msg), frame, sizeof frame)
                         : ratcomms::sealPlain(h, (const uint8_t*)msg, strlen(msg), frame, sizeof frame);
  int m = n == 0 ? -1
          : cfg.encrypt ? ratcomms::open(tk, cfg.group, frame, n, got, pt, sizeof pt)
                        : ratcomms::openPlain(cfg.group, frame, n, got, pt, sizeof pt);
  d["roundtrip"] = m == (int)strlen(msg) && memcmp(pt, msg, m) == 0 && got.counter == 1;
  if (cfg.encrypt) {
    frame[n - 20] ^= 0x01;  // flip one bit of the ciphertext
    d["tamper"] = ratcomms::open(tk, cfg.group, frame, n, got, pt, sizeof pt) < 0;
    frame[n - 20] ^= 0x01;
    uint8_t other[4] = {(uint8_t)(cfg.group[0] ^ 0xFF), cfg.group[1], cfg.group[2], cfg.group[3]};
    d["other_group"] = ratcomms::open(tk, other, frame, n, got, pt, sizeof pt) < 0;
    uint8_t wrong[32];
    memcpy(wrong, tk, 32);
    wrong[0] ^= 0x80;
    d["wrong_key"] = ratcomms::open(wrong, cfg.group, frame, n, got, pt, sizeof pt) < 0;
  }
  memset(tk, 0, 32);
  if (usesPairs()) {  // separate keys: our section opens, another board's doesn't, a wrong key doesn't
    uint32_t to[2] = {nodeId, nodeId ^ 0x5A5A5A5A};
    uint8_t ks[2][32];
    esp_fill_random(ks[0], 32);
    esp_fill_random(ks[1], 32);
    size_t pn = ratcomms::sealPair(h, to, ks, 2, (const uint8_t*)msg, strlen(msg), frame, sizeof frame);
    struct K { static bool mine(uint32_t, uint8_t k[32], void* c) { memcpy(k, c, 32); return true; } };
    int pm = pn ? ratcomms::openPair(cfg.group, nodeId, K::mine, ks[0], frame, pn, got, pt, sizeof pt) : -1;
    bool ok = pm == (int)strlen(msg) && memcmp(pt, msg, pm) == 0;
    ok &= ratcomms::openPair(cfg.group, nodeId, K::mine, ks[1], frame, pn, got, pt, sizeof pt) < 0;
    ok &= ratcomms::openPair(cfg.group, nodeId ^ 0x0F0F0F0F, K::mine, ks[0], frame, pn, got, pt, sizeof pt) < 0;
    memset(ks, 0, sizeof ks);
    d["pair_keys"] = ok;
  }
  ratcomms::ReplayGuard g;
  bool first = g.accept(0x12345678, 5);
  bool again = g.accept(0x12345678, 5);
  bool older = g.accept(0x12345678, 4);
  d["replay"] = first && !again && !older;
  d["cards"] = nCards;
  reply(d);
}

// ---------- live input check while the installer wires switches ----------
// {"cmd":"peek","pin":4,"pull":"up","nc":false}: one pin. {"cmd":"peek","pins":[4,5,6],"pull":"up","nc":[false,...]}:
// several at once ("press anything and the app says which"). The board keeps watching for a while, so a quick tap
// between two questions still counts. While it watches, the status light is green only while a watched input is on.
static const int PEEK_MAX = 16;
static int peekPins[PEEK_MAX];
static bool peekNc[PEEK_MAX], peekHighs[PEEK_MAX], peekDown[PEEK_MAX];
static uint16_t peekDeb[PEEK_MAX];
static uint32_t peekEdges[PEEK_MAX], peekCounts[PEEK_MAX];
static int peekN = 0;
static uint32_t peekUntil = 0;
static uint32_t peekFlashUntil = 0;  // a quick tap still shows on the light for a moment
// How the light acts each input out while testing ("show"): type mom/lat = on while it's on, tog = each press
// flips it, pul = on for ms after a press; rate = flashes per minute (0 = solid); colour 0 green, 1 blue, 2 amber,
// 3 yellow, 4 red, 5 white. Replies say "lit" (acted out as on right now) so the app's light matches.
static uint8_t peekType[PEEK_MAX], peekCol[PEEK_MAX];
static uint16_t peekRate[PEEK_MAX];
static uint32_t peekMs[PEEK_MAX], peekPulseEnd[PEEK_MAX];
static bool peekToggled[PEEK_MAX];
enum { PT_MOM = 0, PT_LAT = 1, PT_TOG = 2, PT_PUL = 3 };

// The status light acting out an input or output under test: colour and flash rate like the real thing.
static void showLook(uint8_t col, uint16_t rate, uint32_t now) {
  bool lit = true;
  if (rate) {
    uint32_t period = 60000UL / rate;
    lit = (now % period) < period / 2;
  }
  if (!lit) return setLed(0, 0, 0);
  switch (col) {  // like the real lamp or the dash light
    case 1: return setLed(0, 0, 50);    // blue: high beam
    case 2: return setLed(50, 16, 0);   // amber: hazards, beacons, warnings
    case 3: return setLed(40, 36, 0);   // yellow: headlights, fog lights
    case 4: return setLed(50, 0, 0);    // red: brake and tail lights
    case 5: return setLed(32, 32, 32);  // white: reverse, work and interior lights
    default: return setLed(0, 45, 0);   // green: indicators and everything else
  }
}

static void peekStop() {
  if (peekN == 0) return;
  int n = peekN;
  peekN = 0;
  for (int k = 0; k < n; k++) {
    int p = peekPins[k];
    bool mine = false;
    for (int i = 0; i < cfg.nIn && !mine; i++)
      if (cfg.in[i].pin == p) {
        ioModeIn(p, cfg.in[i].pull);  // it belongs to an input: put it back
        mine = true;
      }
    if (!mine && !isExp(p)) pinMode(p, INPUT);
  }
}

// Pull-up (switch to ground): pressed = low when normally open. Pull-down (sends 3.3 V): pressed = high.
static bool peekActive(int k) { return peekHighs[k] == (peekDown[k] ? !peekNc[k] : peekNc[k]); }

static bool peekOn(int k, uint32_t now) {
  switch (peekType[k]) {
    case PT_TOG: return peekToggled[k];
    case PT_PUL: return peekPulseEnd[k] && (int32_t)(now - peekPulseEnd[k]) < 0;
    default: return peekActive(k);
  }
}

// The status light while testing: acts out the first watched input that's on (or was just tapped), else off.
static bool peekLed(uint32_t now) {
  if (peekN == 0) return false;
  for (int k = 0; k < peekN; k++)
    if (peekOn(k, now)) {
      showLook(peekCol[k], peekRate[k], now);
      return true;
    }
  if ((int32_t)(peekFlashUntil - now) > 0) setLed(0, 45, 0);  // a quick tap on a momentary input
  else setLed(0, 0, 0);
  return true;
}

static void peekPoll(uint32_t now) {
  if (peekN == 0) return;
  if ((int32_t)(now - peekUntil) > 0) return peekStop();
  for (int k = 0; k < peekN; k++) {
    bool h = ioRead(peekPins[k]);
    if (h != peekHighs[k] && now - peekEdges[k] >= peekDeb[k]) {
      peekHighs[k] = h;
      peekEdges[k] = now;
      peekCounts[k]++;
      if (peekActive(k)) {  // just switched on
        if (peekType[k] == PT_TOG) peekToggled[k] = !peekToggled[k];
        if (peekType[k] == PT_PUL) peekPulseEnd[k] = (now + peekMs[k]) | 1;
        if (peekType[k] <= PT_LAT) peekFlashUntil = now + 350;
      }
    }
  }
}

static String peekCheck(int pin) {
  if (!ioExists(pin)) return "no such pin";
  if (!isExp(pin) && pinForbidden(pin)) return "that pin is reserved";
  if (pin == ledPinNow() || pin == wgPin0 || pin == wgPin1) return "that pin is in use";
  if (wiredUp && (pin == cfg.wiredTx || pin == cfg.wiredRx)) return "that pin is the cable link";
  for (int i = 0; i < cfg.nOut; i++)
    if (cfg.out[i].pin == pin) return "that pin is an output";
  return "";
}

static void cmdPeek(JsonDocument& q) {
  // "pull" and "deb" are one value for every pin, or a list with one per pin, like "nc".
  auto pullOf = [&](int k) {
    String p = q["pull"].is<JsonArrayConst>() ? (const char*)(q["pull"][k] | "up") : (const char*)(q["pull"] | "up");
    return p == "up" ? 1 : p == "down" ? 2 : 0;
  };
  auto debOf = [&](int k) {
    uint32_t v = q["deb"].is<JsonArrayConst>() ? (uint32_t)(q["deb"][k] | (int)DEBOUNCE_MS) : (uint32_t)(q["deb"] | (int)DEBOUNCE_MS);
    return (uint16_t)(v < 5 ? 5 : v > 2000 ? 2000 : v);
  };
  int want[PEEK_MAX];
  bool nc[PEEK_MAX];
  JsonVariantConst show[PEEK_MAX];
  int n = 0;
  bool many = q["pins"].is<JsonArrayConst>();
  if (many) {
    JsonArrayConst a = q["pins"].as<JsonArrayConst>();
    JsonArrayConst b = q["nc"].as<JsonArrayConst>();
    for (size_t i = 0; i < a.size() && n < PEEK_MAX; i++) {
      want[n] = a[i] | -1;
      nc[n] = b.isNull() ? false : (b[i] | false);
      show[n] = q["show"][i];
      n++;
    }
  } else if ((q["pin"] | -1) >= 0) {
    want[0] = q["pin"] | -1;
    nc[0] = q["nc"] | false;
    show[0] = q["show"];
    n = 1;
  }
  if (n == 0) {
    peekStop();
    JsonDocument d;
    d["ok"] = true;
    return reply(d);
  }
  bool same = n == peekN;
  for (int k = 0; k < n && same; k++) same = want[k] == peekPins[k] && (pullOf(k) == 2) == peekDown[k];
  if (!same) {
    for (int k = 0; k < n; k++) {
      String e = peekCheck(want[k]);
      if (e.length()) return replyError(e + " (pin " + String(want[k]) + ")");
    }
    peekStop();
    for (int k = 0; k < n; k++) ioModeIn(want[k], pullOf(k));
    delay(6);
    ioPoll(millis() + 10);
    for (int k = 0; k < n; k++) {
      peekPins[k] = want[k];
      peekHighs[k] = ioRead(want[k]);
      peekCounts[k] = 0;
      peekEdges[k] = 0;
      peekToggled[k] = false;
      peekPulseEnd[k] = 0;
    }
    peekN = n;
  }
  for (int k = 0; k < n; k++) {
    peekNc[k] = nc[k];
    peekDown[k] = pullOf(k) == 2;
    peekDeb[k] = debOf(k);
    String t = (const char*)(show[k]["type"] | "mom");
    peekType[k] = t == "lat" ? PT_LAT : t == "tog" ? PT_TOG : t == "pul" ? PT_PUL : PT_MOM;
    peekMs[k] = show[k]["ms"] | 1000;
    peekRate[k] = show[k]["rate"] | 0;
    if (peekRate[k] > 600) peekRate[k] = 600;
    peekCol[k] = show[k]["col"] | 0;
  }
  peekUntil = millis() + 3000;
  JsonDocument d;
  d["ok"] = true;
  uint32_t now = millis();
  if (!many) {
    d["pin"] = peekPins[0];
    d["high"] = peekHighs[0];
    d["changes"] = peekCounts[0];
    d["lit"] = peekOn(0, now);
  } else {
    JsonArray a = d["pins"].to<JsonArray>();
    for (int k = 0; k < peekN; k++) {
      JsonObject x = a.add<JsonObject>();
      x["pin"] = peekPins[k];
      x["on"] = peekActive(k);
      x["changes"] = peekCounts[k];
      x["lit"] = peekOn(k, now);
    }
  }
  reply(d);
}

// ---------- relay finder: drive one free pin briefly ----------
static String pulsePin(int pin, bool level, uint32_t ms, uint8_t col = 0, uint16_t rate = 0) {
  if (!ioExists(pin)) return "no such pin";
  if (!isExp(pin) && (pinForbidden(pin) || pin == 0 || pin == 3 || pin == 45 || pin == 46 || pin == 43 || pin == 44))
    return "that pin is reserved";
  if (pin == cfg.ledPin || pin == wgPin0 || pin == wgPin1) return "that pin is in use";
  for (int i = 0; i < cfg.nIn; i++) if (cfg.in[i].pin == pin) return "that pin is an input";
  bool isOut = false;
  for (int i = 0; i < cfg.nOut; i++) if (cfg.out[i].pin == pin) isOut = true;
  if (ms > 2000) ms = 2000;
  ioModeOut(pin, level);
  // Testing an output: the light acts it out (green, blue for high beam, amber; flashing for indicators).
  if (rate > 600) rate = 600;
  for (uint32_t t0 = millis(); millis() - t0 < ms;) {
    showLook(col, rate, millis());
    delay(15);
  }
  if (isOut) {
    writeOutputs();  // back to what the router wants
  } else if (isExp(pin)) {
    ioOutput(pin, true);  // PCF pins rest high
  } else {
    pinMode(pin, INPUT);
  }
  return "";
}

// Hold to test (starters): the pin stays on while the app's button is held, and never longer than ms.
static uint32_t holdUntil = 0;
static uint8_t holdCol = 0;
static uint16_t holdRate = 0;

static void holdEnd() {
  if (holdPinNo < 0) return;
  int pin = holdPinNo;
  holdPinNo = -1;
  bool isOut = false;
  for (int i = 0; i < cfg.nOut; i++) if (cfg.out[i].pin == pin) isOut = true;
  if (isOut) writeOutputs();
  else if (isExp(pin)) ioOutput(pin, true);
  else pinMode(pin, INPUT);
  setLed(0, 0, 0);
}

static String holdPin(int pin, bool level, uint32_t ms, uint8_t col, uint16_t rate) {
  if (!ioExists(pin)) return "no such pin";
  if (!isExp(pin) && (pinForbidden(pin) || pin == 0 || pin == 3 || pin == 45 || pin == 46 || pin == 43 || pin == 44))
    return "that pin is reserved";
  if (pin == cfg.ledPin || pin == wgPin0 || pin == wgPin1) return "that pin is in use";
  for (int i = 0; i < cfg.nIn; i++) if (cfg.in[i].pin == pin) return "that pin is an input";
  if (holdPinNo >= 0 && holdPinNo != pin) holdEnd();
  if (ms > 2000) ms = 2000;
  holdPinNo = pin;
  holdUntil = (millis() + ms) | 1;
  holdCol = col;
  holdRate = rate > 600 ? 600 : rate;
  ioModeOut(pin, level);
  return "";
}

static void holdPoll(uint32_t now) {
  if (holdPinNo < 0) return;
  if ((int32_t)(now - holdUntil) >= 0) return holdEnd();
  showLook(holdCol, holdRate, now);
}

// ---------- Bluetooth service mode ----------
// For ten minutes after power-up a configured board accepts commands over Bluetooth, but only
// from a phone that proves it holds the group key: each command carries an HMAC-SHA256 of a
// one-time challenge plus the command. Group changes still need the USB cable.
//
// A board with no group yet stays on Bluetooth (flag 0 in its manufacturer data) so a phone can set it up
// without a cable ("claiming", see claim.h): the phone says hello with its ECDH key, the board
// answers with its own, and from then on every message is sealed with the shared session key.
// The board obeys sealed commands only after its BOOT button is pressed within 2 minutes. One
// phone at a time; the session ends when it disconnects.
static const char* BLE_SVC = "6f1c0001-5d2a-4d7e-9a0e-8a3c2b7e0b01";
static const char* BLE_RX = "6f1c0002-5d2a-4d7e-9a0e-8a3c2b7e0b01";
static const char* BLE_TX = "6f1c0003-5d2a-4d7e-9a0e-8a3c2b7e0b01";
static NimBLECharacteristic* bleTx = nullptr;
static bool bleOn = false, bleConnected = false;
static const uint8_t PHONE_ADV = 0, BTLINK_ADV = 1;  // extended advertising instances (item 30)
static bool btLinkActive();
static void btLinkStackUp();
static void btLinkStackDown();
static bool btPwChanged = false;  // the Bluetooth link sends at a new power from its next frame
static bool claimMode = false;  // Bluetooth opened because the board has no group
static uint16_t bleConn = 0, bleMtu = 23;
static SemaphoreHandle_t bleLock = nullptr;
static std::string bleIn;     // bytes received, up to a newline
static String bleCmd;         // one complete command waiting for loop()
static volatile bool bleCmdReady = false;
static volatile bool bleDropped = false;  // disconnect seen; loop() clears the claim session
static ratcomms::BleChallenge bleChal;  // one-time challenge for signed commands (blechal.h)
static bool bleAddNext = false;  // put the next challenge in the reply being written
static uint32_t bleOpenedAt = 0;  // Bluetooth opened then: full-speed advertising for 30 s
static uint32_t bleSeekUntil = 0;  // asked to be open from the app: easy to find until then, for a phone that's far away (0.49.0)

// Called by reply(): the first reply to a signed Bluetooth command carries the next one-time challenge ("next").
// Older apps ignore it and ask for one as before; asking replaces it, so there's never more than one live.
static ratcomms::BleChallenge pipeChal;  // a carried phone has its own challenge, and its own wait after wrong tries: neither gets in the other's way
static uint32_t pipeFails = 0, pipeWaitUntil = 0;

static void bleNextInto(JsonDocument& doc) {
  if (!bleAddNext || (!bleConnected && !piped)) return;
  bleAddNext = false;
  ratcomms::BleChallenge& bleChal = piped ? pipeChal : ::bleChal;
  uint8_t rnd[16];
  esp_fill_random(rnd, sizeof rnd);
  bleChal.issue(rnd, millis());
  doc["next"] = hex(bleChal.bytes(), 16);
}

static claim::Session claimSess;
static bool claimPressed = false;
static uint32_t claimAt = 0;
static int claimCol = -1;

static int claimLedColour() { return claimSess.live ? claimCol : -1; }
static bool bleLinked() { return bleConnected; }
static bool bleOpenNow() { return bleOn && !claimMode; }
static bool claimLedSolid() { return claimPressed; }

static int bleRng(void*, unsigned char* out, size_t len) {
  esp_fill_random(out, len);
  return 0;
}

static void claimEnd() {
  memset(&claimSess, 0, sizeof claimSess);
  claimSess.live = false;
  claimPressed = false;
  claimCol = -1;
}

static bool bleStack = false;   // library loaded now
// ---------- Bluetooth power (item 51, 0.47.0) ----------
// Default is the chip's own setting: with it, nothing here is called and Bluetooth runs exactly as it always has. The others are for phones and for
// the Bluetooth link between boards alike. The chip goes to about +20 dBm; High stops short of that.
static uint8_t blePw = ratcomms::BLE_PWR_DEFAULT;
static int8_t blePwOwn = 9;       // the chip's own setting, read before anything changes it
static bool blePwOwnRead = false, blePwSet = false;
static const char* const PW_NAMES[] = {"default", "low", "normal", "high"};
static int8_t blePowerDbm() {
  static const int8_t DBM[] = {0, 0, 9, 18};
  return blePw == ratcomms::BLE_PWR_DEFAULT ? blePwOwn : DBM[blePw];
}
static int8_t advPower() { return blePw == ratcomms::BLE_PWR_DEFAULT && !blePwSet ? 127 : blePowerDbm(); }  // 127: no preference, as before
static void blePowerApply() {
  if (!bleStack) return;
  if (!blePwOwnRead) {
    esp_power_level_t l = esp_ble_tx_power_get(ESP_BLE_PWR_TYPE_DEFAULT);
    if (l <= ESP_PWR_LVL_P21) blePwOwn = (int8_t)((int)l * 3 - 24);
    blePwOwnRead = true;
  }
  if (blePw == ratcomms::BLE_PWR_DEFAULT && !blePwSet) return;
  blePwSet = true;
  esp_power_level_t l = (esp_power_level_t)((blePowerDbm() + 24) / 3);
  for (esp_ble_power_type_t t : {ESP_BLE_PWR_TYPE_DEFAULT, ESP_BLE_PWR_TYPE_ADV, ESP_BLE_PWR_TYPE_SCAN}) esp_ble_tx_power_set(t, l);
  if (bleConnected && bleConn <= 8) esp_ble_tx_power_set((esp_ble_power_type_t)(ESP_BLE_PWR_TYPE_CONN_HDL0 + bleConn), l);
}

class BleServerCb : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer* s, ble_gap_conn_desc* desc) override {
    bleConnected = true;
    if (blePwSet && desc->conn_handle <= 8)
      esp_ble_tx_power_set((esp_ble_power_type_t)(ESP_BLE_PWR_TYPE_CONN_HDL0 + desc->conn_handle), (esp_power_level_t)((blePowerDbm() + 24) / 3));
    crumb.phoneAt = millis() | 1;
    __asm__ volatile("rsr.intenable %0" : "=r"(btInts));
    statBle++;
    bleConn = desc->conn_handle;
    bleMtu = 23;
    if (claimMode) NimBLEDevice::getAdvertising()->stop(PHONE_ADV);  // one phone at a time while setting up
  }
  void onDisconnect(NimBLEServer* s) override {
    bleConnected = false;
    crumb.phoneAt = 0;
    bleChal.end();
    bleDropped = true;
    if (bleOn) NimBLEDevice::getAdvertising()->start(PHONE_ADV);  // closed: stays quiet
  }
  void onMTUChange(uint16_t mtu, ble_gap_conn_desc* desc) override { bleMtu = mtu; }
};

class BleRxCb : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c) override {
    std::string v = c->getValue();
    xSemaphoreTake(bleLock, portMAX_DELAY);
    for (char ch : v) {
      if (ch == '\n') {
        if (!bleCmdReady) {
          bleCmd = String(bleIn.c_str());
          bleCmdReady = true;
        }
        bleIn.clear();
      } else if (bleIn.size() < 24576) {  // sealed setup commands are hex, so twice as long
        bleIn += ch;
      }
    }
    xSemaphoreGive(bleLock);
  }
};

// Name: RAT-<board tag>-<last 6 hex of the node id>-<role>, e.g. RAT-S3-3FB7E4-TX; -SETUP while
// not set up. The full node id and whether the board is new ride in manufacturer data
// (company 0xFFFF): flag, id (4 bytes).
static String bleNameNow() {
  String tail = idHex(nodeId).substring(2);
  tail.toUpperCase();
  String role = cfg.role;
  if (!role.length()) role = cfg.nIn && cfg.nOut ? "TRX" : cfg.nIn ? "TX" : cfg.nOut ? "RX" : "";
  role.toUpperCase();
  String n = String("RAT-") + bp.bleTag + "-" + tail;
  if (!cfg.hasGroup) n += "-SETUP";
  else if (role.length()) n += "-" + role;
  return n;
}
static String bleName;  // the name we're advertising

static uint8_t bleSlow = 0;  // how rarely it advertises: 0 = many times a second, 1 = about 4 times (partners about), 2 = about once (a link test)
// Advertising about once a second (instead of many times) shares the radio with ESP-NOW: during a long test, and on a
// set-up board from 30 s after Bluetooth opened. A board waiting to be set up keeps advertising at full speed, and so
// does one that can't hear a partner: there's nothing to share the radio with, and a phone has to find it quickly.
static uint8_t bleSlowWanted(uint32_t now) {
  if (bleSeekUntil && (int32_t)(bleSeekUntil - now) <= 0) bleSeekUntil = 0;
  if (ltHolds(now)) return 2;
  return !bleSeekUntil && !claimMode && now - bleOpenedAt > 30000 && partners.anyUp(now) ? 1 : 0;
}
// Closing shuts the Bluetooth radio down completely (deinit): it costs power and radio time that ESP-NOW needs.
// Opening loads it again. That reload, with Wi-Fi and ESP-NOW running, is the path where a board opened again from
// the app could stay hidden, so BleAir watches it: not advertising for 3 s starts advertising again, and a second
// try in a row restarts the whole library. 0.32.0 kept the library loaded instead; 0.32.1 shuts it down again.
static ratcomms::BleAir bleAir; // really on air while open? puts it right when not

static bool bleAdvertising() { return bleStack && bleOn && NimBLEDevice::getAdvertising()->isActive(PHONE_ADV); }
// Really on air: open, and advertising or a phone connected. What the check-ins and the app are told.
static bool bleOnAirNow() { return bleOn && (bleConnected || bleAdvertising()); }
static uint32_t bleFixes() { return bleAir.fixes(); }
static bool bleStuck() { return bleAir.gaveUp(); }

// What it advertises (name, new or set up) and how often. Starts advertising.
// Since item 30 the firmware is built with extended advertising, so phones get old-style (legacy) adverts through the
// extended advertising class, instance PHONE_ADV: the same name, service and manufacturer data as before, which phones
// see exactly as they did. Instance BTLINK_ADV carries the Bluetooth link's frames on boards that use it.
static void bleAdvertise() {
  NimBLEExtAdvertising* adv = NimBLEDevice::getAdvertising();
  adv->stop(PHONE_ADV);
  std::string mfg;
  mfg += (char)0xFF;
  mfg += (char)0xFF;
  mfg += (char)(claimMode ? 0 : 1);  // 0 = new board waiting for setup, 1 = set up
  mfg += (char)(nodeId >> 24);
  mfg += (char)(nodeId >> 16);
  mfg += (char)(nodeId >> 8);
  mfg += (char)nodeId;
  NimBLEExtAdvertisement a(BLE_HCI_LE_PHY_1M, BLE_HCI_LE_PHY_1M), r(BLE_HCI_LE_PHY_1M, BLE_HCI_LE_PHY_1M);
  a.setLegacyAdvertising(true);
  if (advPower() != 127) a.setTxPower(advPower());
  a.setConnectable(true);
  a.setScannable(true);
  a.setFlags(BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP);
  a.setCompleteServices(NimBLEUUID(BLE_SVC));
  a.setManufacturerData(mfg);
  // Units of 0.625 ms: 30-60 ms, or 250-300 ms with partners about. That was about once a second until 0.49.1, and a phone far away hears
  // only some of them, so a whole look could miss a board. Four a second is still well under 1% of the radio's time.
  static const uint16_t EVERY[3][2] = {{48, 96}, {400, 480}, {1400, 1760}};
  a.setMinInterval(EVERY[bleSlow][0]);
  a.setMaxInterval(EVERY[bleSlow][1]);
  r.setLegacyAdvertising(true);
  r.setConnectable(true);
  r.setScannable(true);
  r.setName(bleName.length() ? bleName.c_str() : bleNameNow().c_str());  // the name goes in the scan response, as before
  adv->setInstanceData(PHONE_ADV, a);
  adv->setScanResponseData(PHONE_ADV, r);
  adv->start(PHONE_ADV);
  bleAir.started(millis());
}

// ---------- nothing cuts in on the Bluetooth interrupt (0.45.2) ----------
// Espressif's fix from ESP-IDF 5.1.5 ("Prevented BLE interrupt from being preempted"): there it runs at level 3. Our toolkit (4.4.7) runs it at
// level 1, on the two CPU interrupts kept for Bluetooth (5 and 8 on core 0), so its handler is wrapped here to hold off levels 2 and 3 while it runs.
// The linker sends the library's own call through here (-Wl,--wrap in platformio.ini).
struct BtIsr {
  xt_handler fn;
  void* arg;
};
static DRAM_ATTR BtIsr btIsr[2];
static void IRAM_ATTR btIsrRun(void* p) {
  const BtIsr* i = (const BtIsr*)p;
  uint32_t old = XTOS_SET_INTLEVEL(XCHAL_EXCM_LEVEL);
  i->fn(i->arg);
  XTOS_RESTORE_JUST_INTLEVEL(old);
}
extern "C" xt_handler __real_xt_set_interrupt_handler(int n, xt_handler f, void* arg);
extern "C" xt_handler __wrap_xt_set_interrupt_handler(int n, xt_handler f, void* arg) {
  if ((n != 5 && n != 8) || xPortGetCoreID() != 0 || !f) return __real_xt_set_interrupt_handler(n, f, arg);
  BtIsr& i = btIsr[n == 8];
  i.fn = f;
  i.arg = arg;
  return __real_xt_set_interrupt_handler(n, btIsrRun, &i);
}

static void bleStackStart() {
  if (bleStack) return;
  if (!bleLock) bleLock = xSemaphoreCreateMutex();
  NimBLEDevice::init(bleNameNow().c_str());
  NimBLEDevice::setMTU(247);
  // Must come before anything uses the advertising object: NimBLE 1.4.3's NimBLEExtAdvertising never sets its callback pointer
  // or its "delete the callbacks" flag, so both are whatever was in that memory. Closing Bluetooth (deinit) then deletes that
  // junk pointer, and a phone connecting calls it. Whether it crashed depended on what the memory held that power-up: turning
  // Bluetooth off crashed a TX on 22 Dec 2026 (0.37.0 to 0.39.0). This sets both: the library's own callbacks, never deleted.
  NimBLEDevice::getAdvertising()->setCallbacks(nullptr, false);
  NimBLEServer* srv = NimBLEDevice::createServer();
  srv->setCallbacks(new BleServerCb());
  // Never advertises again by itself after a phone leaves (with extended advertising the library doesn't): BleServerCb decides.
  NimBLEService* svc = srv->createService(BLE_SVC);
  NimBLECharacteristic* rx = svc->createCharacteristic(BLE_RX, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  rx->setCallbacks(new BleRxCb());
  bleTx = svc->createCharacteristic(BLE_TX, NIMBLE_PROPERTY::NOTIFY);
  svc->start();
  bleStack = true;
  blePwSet = false;  // a fresh start: the chip is at its own setting
  blePowerApply();
  btLinkStackUp();  // the Bluetooth link (item 30) runs on the same stack
}

static void bleStart() {
  if (bleOn) return;
  bleStackStart();
  claimMode = !cfg.hasGroup;
  bleName = bleNameNow();
  bleOpenedAt = millis();
  bleSlow = bleSlowWanted(bleOpenedAt);
  bleOn = true;
  bleAdvertise();
  logLine(claimMode ? "Not set up: waiting on Bluetooth as " + bleName + " (press BOOT when the app asks)"
                    : "Bluetooth service mode open as " + bleName);
}

// Name or setup state changed while open: load Bluetooth again under the new name (the name is set at init).
// 0.32.0 and 0.32.1 put the name in their own scan response instead: then the library also put it in the advertising
// data, which was too long, so advertising never started (bench, 20 Dec 2026).
static void bleStop();
static void bleRename() {
  bleStop();
  bleStart();
}

static void bleStop() {
  if (!bleOn) return;
  bleOn = false;
  claimEnd();
  NimBLEDevice::getAdvertising()->stop(PHONE_ADV);
  if (btLinkActive()) {  // item 30: the link keeps the stack; only the phone's side closes
    NimBLEServer* srv = NimBLEDevice::getServer();
    if (srv && bleConnected) srv->disconnect(bleConn);
    bleConnected = false;
    logLine("Bluetooth service mode closed (the Bluetooth link carries on)");
    return;
  }
  btLinkStackDown();
  // Hang up properly first (0.45.1): shutting the radio down under a live connection leaves the chip's Bluetooth timer working from memory
  // that's already gone, which is how the crash of 22 Dec 2026 looks. Another board's "Bluetooth off" or a timer can get here with a phone on.
  if (bleConnected) {
    NimBLEServer* srv = NimBLEDevice::getServer();
    if (srv) srv->disconnect(bleConn);
    for (int i = 0; i < 30 && bleConnected; i++) delay(10);
    delay(30);
  }
  doing("bt close");
  NimBLEDevice::deinit(true);  // the radio off completely: no power or radio time while closed
  bleStack = false;
  bleTx = nullptr;
  bleConnected = false;
  logLine("Bluetooth service mode closed (radio off)");
}

static void bleSend(const String& text) {
  if (!bleTx || !bleConnected) return;
  size_t chunk = bleMtu > 23 ? bleMtu - 3 : 20;
  if (chunk > 240) chunk = 240;
  for (size_t o = 0; o < text.length(); o += chunk) {
    String part = text.substring(o, o + chunk);
    bleTx->setValue((const uint8_t*)part.c_str(), part.length());
    bleTx->notify();
    delay(8);
  }
}

static void handleCommand(const String& line);
// Where the command being run came from: separate keys and board swaps are USB only (a new board being set
// up after BOOT may get its keys too).
enum CmdVia : uint8_t { VIA_USB = 0, VIA_BLE_SERVICE = 1, VIA_CLAIM = 2 };
static CmdVia cmdVia = VIA_USB;

// Claim mode: {"cmd":"hello","pub":"04..."} or {"s":"<sealed hex>"}.
static void claimHandle(JsonDocument& d) {
  if (String((const char*)(d["cmd"] | "")) == "hello") {
    if (cfg.hasGroup) return replyError("this board is already set up: use its group");
    const char* ph = d["pub"] | "";
    uint8_t phonePub[claim::PUB_LEN], boardPub[claim::PUB_LEN], priv[32];
    claimEnd();
    if (!unhex(ph, phonePub, claim::PUB_LEN)) return replyError("bad key");
    bool ok = claim::makeKeys(bleRng, nullptr, priv, boardPub) &&
              claim::derive(claimSess, false, priv, phonePub, boardPub, bleRng, nullptr);
    memset(priv, 0, sizeof priv);
    if (!ok) {
      claimEnd();
      return replyError("bad key");
    }
    claimAt = millis();
    claimCol = claim::colour(claimSess);
    pinMode(bp.claimButton, INPUT_PULLUP);
    JsonDocument r;
    r["ok"] = true;
    r["pub"] = hex(boardPub, claim::PUB_LEN);
    r["node"] = idHex(nodeId);
    r["board"] = RC_BOARD;
    r["fw"] = String("ratcomms ") + FW_VERSION;
    r["rgb"] = ledPinNow() >= 0 && ledTypeNow() == "rgb";
    logLine("Phone says hello: press BOOT within 2 minutes to let it set this board up");
    return reply(r);
  }
  const char* sh = d["s"] | "";
  size_t n = strlen(sh) / 2;
  std::vector<uint8_t> in(n);
  std::string plain;
  if (!claimSess.live || n == 0 || !unhex(sh, in.data(), n) || !claim::open(claimSess, in.data(), n, plain))
    return replyError("not allowed: say hello first");
  if (!claimPressed) {
    JsonDocument r;
    r["ok"] = false;
    r["error"] = "press";
    r["wait"] = (CLAIM_PRESS_MS - (millis() - claimAt)) / 1000;
    return reply(r);
  }
  // Run the command, then seal its one-line answer.
  String* outer = replySink;
  String inner;
  replySink = &inner;
  cmdVia = VIA_CLAIM;
  handleCommand(String(plain.c_str()));
  cmdVia = VIA_USB;
  replySink = outer;
  int at = inner.indexOf('@'), nl = inner.indexOf('\n', at);
  String body = at >= 0 ? inner.substring(at + 1, nl < 0 ? inner.length() : nl) : String("{\"ok\":false,\"error\":\"no answer\"}");
  std::vector<uint8_t> sealed;
  if (!claim::seal(claimSess, std::string(body.c_str()), sealed)) return replyError("secure session ended");
  JsonDocument r;
  r["s"] = hex(sealed.data(), sealed.size());
  reply(r);
}


// ---------- rider phones (Ratwire Ride) ----------
// A rider's phone pairs only while the board's "pair" switch combo has opened pairing (3 minutes). Each
// connection starts with a fresh ECDH session (same scheme as claim.h), so everything is sealed both ways.
// Pairing gives the phone its own 32-byte secret; later it logs in with
//   proof = HMAC-SHA256(secret, "ratwire-ride-1" || session key)
// which ties the proof to this session (a relay in the middle has a different key). Riders can only read
// status, list phones and hand the vehicle over ("transfer": removes their phone and opens pairing).
struct RidePhone {
  uint8_t id[4];
  uint8_t secret[32];
  char name[24];
};
static const int MAX_PHONES = 5;
static RidePhone phones[MAX_PHONES];
static int nPhones = 0;
static bool phonesPaired() { return nPhones > 0; }
static claim::Session rideSess;
static int rideWho = -1;  // logged-in phone, -1 = none

static void loadPhones() {
  size_t n = prefs.getBytesLength("phones") / sizeof(RidePhone);
  nPhones = n > (size_t)MAX_PHONES ? MAX_PHONES : (int)n;
  if (nPhones) prefs.getBytes("phones", phones, nPhones * sizeof(RidePhone));
}
static void savePhones() {
  if (nPhones) prefs.putBytes("phones", phones, nPhones * sizeof(RidePhone));
  else prefs.remove("phones");
}
static void rideEnd() {
  memset(&rideSess, 0, sizeof rideSess);
  rideSess.live = false;
  rideWho = -1;
}
// Vehicle boards stay on Bluetooth while a phone is paired or pairing is open.
static bool rideWanted() { return cfg.hasGroup && vehicleJob() && ((nPhones > 0 && !bleShut) || pairUntil); }
// Bluetooth for the setup app: the first 10 minutes after power-up, unless the pairing lock is on; then
// only while the pairing sequence has opened pairing, or Keep open from the app (sealed with the group or pair key,
// from a board proved live, or over the cable or a signed Bluetooth command) has opened it. The USB cable always works.
static bool bleWindow(uint32_t now) {
  if (bleShut) return false;
  if (bleUntil && (int32_t)(bleUntil - now) > 0 && (!cfg.pairLock || bleByApp)) return true;
  return !cfg.pairLock && ltHolds(now);
}
// Seconds left for the app to show: 0 = closed, BLE_NO_LIMIT = open until something else closes it.
static uint32_t bleLeft(uint32_t now) {
  if (!cfg.hasGroup || bleConnected || bleWanted() || (!bleShut && !cfg.pairLock && ltHolds(now))) return ratcomms::BLE_NO_LIMIT;
  if (!bleWindow(now)) return 0;
  uint32_t s = (bleUntil - now + 999) / 1000;
  if (s > ratcomms::BLE_MAX_SEC) s = ratcomms::BLE_MAX_SEC;
  return s == ratcomms::BLE_NO_LIMIT ? s - 1 : s;  // 65535 means no limit
}
// Keeps it open for at least this long from now, opening it again if it had closed.
// "Keep open" lasts through a restart, like a firmware update's (0.49.1): it used to go back to 10 minutes. Saved every 5 minutes. Not with
// the pairing lock on: there a power cut still shuts it.
static bool bleKeepSaved = false;
static uint32_t bleKeepSaveAt = 0;
static void bleKeepSave(uint32_t now) {
  uint32_t left = bleByApp && bleUntil && !cfg.pairLock && (int32_t)(bleUntil - now) > 0 ? (bleUntil - now) / 1000 : 0;
  bleKeepSaveAt = now;
  if (left) prefs.putUInt("blekeep", left);
  else if (bleKeepSaved) prefs.remove("blekeep");
  bleKeepSaved = left != 0;
}
static void bleKeepLoad(uint32_t now) {
  uint32_t left = prefs.getUInt("blekeep", 0);
  if (!left) return;
  bleKeepSaved = true;
  if (left > ratcomms::BLE_MAX_SEC) left = ratcomms::BLE_MAX_SEC;
  if (!cfg.hasGroup || cfg.pairLock || left * 1000u <= BLE_WINDOW_MS) return;  // the usual window at power-up covers it
  bleUntil = (now + left * 1000u) | 1;
  bleByApp = true;
}
static void bleKeepPoll(uint32_t now) {
  bool on = bleByApp && bleUntil;
  if (on ? now - bleKeepSaveAt > 300000 : bleKeepSaved && now > 5000) bleKeepSave(now);
}

static void keepBleOpen(uint32_t sec, uint32_t now) {
  bleSeekUntil = (now + 90000) | 1;
  uint32_t until = (now + (sec > ratcomms::BLE_MAX_SEC ? ratcomms::BLE_MAX_SEC : sec) * 1000u) | 1;  // up to a day (0.35.0)
  if (!bleShut && bleUntil && (int32_t)(bleUntil - until) > 0) {
    bleByApp = true;  // already open long enough, but the pairing lock may have kept it shut
    return;
  }
  bleShut = false;
  bleUntil = until;
  bleByApp = true;
  bleKeepSave(now);
  // So the other boards' timers are right straight away. If it's closed, blePoll opens it and the check-in goes out
  // once it's really advertising (BleAir::tell): the app waits for that, not for the timer.
  if (bleOnAirNow()) sendBeat(now, false);
}
// Turned off from the app: closed now, and it stays closed until the next power-up, until it's opened again
// from the app, or until someone does the pairing sequence. Says so straight away: that check-in is the answer.
static void shutBle(uint32_t now) {
  static uint32_t saidAt = 0;
  bool fresh = !bleShut || bleOn;
  bleShut = true;
  bleUntil = 0;
  bleByApp = false;
  if (bleOn && !claimMode && !bleWanted()) bleStop();
  if (fresh || now - saidAt > 200) {  // asked again: our answer may have been missed
    saidAt = now;
    sendBeat(now, true);
  }
}
static bool bleWanted() { return rideWanted() || (cfg.hasGroup && pairUntil) || otaBusy(); }  // an update over Bluetooth keeps it open

static void rideHandle(JsonDocument& d) {
  if (String((const char*)(d["cmd"] | "")) == "ride_hello") {
    const char* ph = d["pub"] | "";
    uint8_t phonePub[claim::PUB_LEN], boardPub[claim::PUB_LEN], priv[32];
    rideEnd();
    if (!unhex(ph, phonePub, claim::PUB_LEN)) return replyError("bad key");
    bool ok = claim::makeKeys(bleRng, nullptr, priv, boardPub) &&
              claim::derive(rideSess, false, priv, phonePub, boardPub, bleRng, nullptr);
    memset(priv, 0, sizeof priv);
    if (!ok) {
      rideEnd();
      return replyError("bad key");
    }
    JsonDocument r;
    r["ok"] = true;
    r["pub"] = hex(boardPub, claim::PUB_LEN);
    r["node"] = idHex(nodeId);
    r["name"] = cfg.name;
    r["vehicle"] = vehicleJob();  // 0.38.1: the app won't pair a phone with a gate by mistake
    r["role"] = cfg.role;
    if (cfg.job.length()) r["job"] = cfg.job;
    r["pairing"] = pairUntil ? (pairUntil - millis()) / 1000 : 0;
    return reply(r);
  }
  const char* sh = d["s"] | "";
  size_t n = strlen(sh) / 2;
  std::vector<uint8_t> in(n);
  std::string plain;
  if (!rideSess.live || n == 0 || !unhex(sh, in.data(), n) || !claim::open(rideSess, in.data(), n, plain))
    return replyError("not allowed: say ride_hello first");
  JsonDocument c, r;
  String body;
  if (deserializeJson(c, plain)) {
    body = "{\"ok\":false,\"error\":\"bad json\"}";
  } else {
    String cmd = (const char*)(c["cmd"] | "");
    if (cmd == "ride_pair") {
      if (!pairUntil) r["error"] = "pairing isn't open: do the pairing combo on the vehicle first";
      else if (nPhones >= MAX_PHONES) r["error"] = "5 phones are paired already: clear them with the reset combo";
      else {
        RidePhone& p = phones[nPhones];
        esp_fill_random(p.id, 4);
        esp_fill_random(p.secret, 32);
        memset(p.name, 0, sizeof p.name);
        strncpy(p.name, c["name"] | "Phone", sizeof p.name - 1);
        rideWho = nPhones++;
        savePhones();
        pairUntil = 0;  // one phone per combo
        r["ok"] = true;
        r["pid"] = hex(p.id, 4);
        r["secret"] = hex(p.secret, 32);
        logLine(String("Rider phone paired: ") + p.name);
      }
    } else if (cmd == "ride_login") {
      uint8_t id[4], got[32], want[32];
      int who = -1;
      if (unhex(c["pid"] | "", id, 4))
        for (int i = 0; i < nPhones; i++) if (!memcmp(phones[i].id, id, 4)) who = i;
      bool ok = who >= 0 && unhex(c["proof"] | "", got, 32);
      if (ok) {
        uint8_t msg[14 + 32];
        memcpy(msg, "ratwire-ride-1", 14);
        memcpy(msg + 14, rideSess.key, 32);
        mbedtls_md_hmac(mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), phones[who].secret, 32, msg, sizeof msg, want);
        uint8_t diff = 0;
        for (int i = 0; i < 32; i++) diff |= want[i] ^ got[i];
        ok = diff == 0;
      }
      if (!ok) r["error"] = "this phone isn't paired with this vehicle";
      else {
        rideWho = who;
        r["ok"] = true;
        r["name"] = phones[who].name;
      }
    } else if (rideWho < 0) {
      r["error"] = "log in first";
    } else if (cmd == "ride_transfer") {
      for (int i = rideWho; i < nPhones - 1; i++) phones[i] = phones[i + 1];
      nPhones--;
      savePhones();
      pairUntil = (millis() + 180000) | 1;
      r["ok"] = true;
      r["pairing"] = 180;
      logLine("Rider phone handed over: pairing open for 3 minutes for the new owner");
    } else if (cmd == "ride_rules") {
      // What a rider may tune: the timing of each rule. Wiring stays with the installer.
      static const char* modes[] = {"follow", "pulse", "toggle", "flash", "brake", "level", "delay_off", "flash_hold"};
      r["ok"] = true;
      JsonArray a = r["rules"].to<JsonArray>();
      for (int i = 0; i < cfg.nMap; i++) {
        const ratcomms::MapEntry& m = cfg.map[i];
        JsonObject x = a.add<JsonObject>();
        x["i"] = i;
        x["src"] = idHex(m.src);
        x["in"] = m.in;
        x["out"] = m.out;
        x["mode"] = modes[m.mode];
        x["ms"] = m.ms;
        if (m.cancelMs) x["cancel_ms"] = m.cancelMs;
        if (m.count) x["count"] = m.count;
        if (m.gesture == ratcomms::GEST_MULTI) x["presses"] = m.presses;
      }
    } else if (cmd == "ride_tune") {
      int i = c["i"] | -1;
      if (i < 0 || i >= cfg.nMap) {
        r["error"] = "no such rule";
      } else {
        ratcomms::MapEntry m = cfg.map[i];
        String bad;
        bool flashy = m.mode == ratcomms::MODE_FLASH || m.mode == ratcomms::MODE_FLASH_HOLD || m.mode == ratcomms::MODE_BRAKE;
        if (!c["ms"].isNull()) {
          uint32_t v = c["ms"] | 0;
          if (flashy ? (v < 40 || v > 1500) : (v < 100 || v > 600000)) bad = "that time is out of range";
          else m.ms = v;
        }
        if (!c["cancel_ms"].isNull()) {
          uint32_t v = c["cancel_ms"] | 0;
          if (m.mode != ratcomms::MODE_FLASH || v > 300000) bad = "self-cancel only fits flashing rules (0-300 s)";
          else m.cancelMs = v;
        }
        if (!c["count"].isNull()) {
          int v = c["count"] | 0;
          if ((m.mode != ratcomms::MODE_BRAKE && m.mode != ratcomms::MODE_LEVEL) || v < 1 || v > 10) bad = "count is 1-10, for brake flashes or levels";
          else m.count = (uint8_t)v;
        }
        if (!c["presses"].isNull()) {
          int v = c["presses"] | 0;
          if (m.gesture != ratcomms::GEST_MULTI || v < 2 || v > 9) bad = "presses is 2-9, for several-press rules";
          else m.presses = (uint8_t)v;
        }
        if (bad.length()) {
          r["error"] = bad;
        } else {
          cfg.map[i] = m;
          saveConfig();
          router.retune(i, m);  // no reset: lights stay as they are while riding
          r["ok"] = true;
          logLine("Rider changed a timing");
        }
      }
    } else if (cmd == "ride_phones") {
      r["ok"] = true;
      JsonArray a = r["phones"].to<JsonArray>();
      for (int i = 0; i < nPhones; i++) a.add(phones[i].name);
      r["me"] = phones[rideWho].name;
    } else if (cmd == "status" || cmd == "info") {
      String* outer = replySink;
      String inner;
      replySink = &inner;
      handleCommand(plain.c_str());
      replySink = outer;
      int at = inner.indexOf('@'), nl = inner.indexOf('\n', at);
      body = at >= 0 ? inner.substring(at + 1, nl < 0 ? inner.length() : nl) : String("{\"ok\":false,\"error\":\"no answer\"}");
    } else {
      r["error"] = "not allowed from the rider app";
    }
    if (!body.length()) {
      if (r["ok"].isNull()) r["ok"] = false;
      serializeJson(r, body);
    }
  }
  std::vector<uint8_t> sealed;
  if (!claim::seal(rideSess, std::string(body.c_str()), sealed)) return replyError("secure session ended");
  JsonDocument o;
  o["s"] = hex(sealed.data(), sealed.size());
  reply(o);
  if (!c["cmd"].isNull() && String((const char*)(c["cmd"] | "")) == "ride_transfer") rideEnd();
}

static bool pipeNever(const char* cmd) {  // firmware has its own way over the air, and one board in between is enough
  return !strncmp(cmd, "ota_", 4) || !strncmp(cmd, "rx_ota_", 7) || !strncmp(cmd, "via", 3);
}

// One line from a phone, on Bluetooth here or carried by another board (piped): the same signature check and the same limits.
static void phoneLine(const String& line, String& out) {
  ratcomms::BleChallenge& bleChal = piped ? pipeChal : ::bleChal;
  uint32_t &bleFails = piped ? pipeFails : ::bleFails, &bleWaitUntil = piped ? pipeWaitUntil : ::bleWaitUntil;
  JsonDocument d;
  replySink = &out;
  if (deserializeJson(d, line)) {
    replyError("bad json");
  } else if (claimMode && !piped) {
    claimHandle(d);
  } else if (!cfg.hasGroup) {
    replyError("not set up");
  } else if (!piped && (String((const char*)(d["cmd"] | "")) == "ride_hello" || (rideSess.live && !d["s"].isNull()))) {
    rideHandle(d);
  } else if ((int32_t)(bleWaitUntil - millis()) > 0) {
    // Wrong signatures: each one makes the board wait longer before it listens again (1 s, 2 s, 4 s...
    // up to a minute). Boards already working carry on as normal; there's no lockout to abuse.
    replyError("too many wrong tries: wait " + String((bleWaitUntil - millis()) / 1000 + 1) + " s");
  } else if (String((const char*)(d["cmd"] | "")) == "challenge") {
    uint8_t rnd[16];
    esp_fill_random(rnd, sizeof rnd);
    bleChal.issue(rnd, millis());
    JsonDocument r;
    r["ok"] = true;
    r["challenge"] = hex(bleChal.bytes(), 16);
    r["ble_key"] = cfg.hasBle;  // sign with this board's own Bluetooth key, not the group key
    r["node"] = idHex(nodeId);
    r["group"] = hex(cfg.group, 4);
    reply(r);
  } else {
    String c = (const char*)(d["c"] | "");
    const char* mac = d["auth"] | "";
    uint8_t got[32];
    ratcomms::BleChallenge::Result res = ratcomms::BleChallenge::WRONG;
    // Separate keys: Bluetooth commands are signed with this board's own Bluetooth key, so a key read off
    // another board can't sign them. Before a group moves, the old group key.
    const uint8_t* signKey = cfg.hasBle ? cfg.ble : cfg.hasOld ? cfg.key : nullptr;
    if (signKey && unhex(mac, got, 32)) res = bleChal.check(signKey, 32, c.c_str(), c.length(), got, millis());
    else bleChal.end();
    if (res == ratcomms::BleChallenge::OK) {
      int q = c.indexOf("\"cmd\":\"");
      String name = q >= 0 ? c.substring(q + 7, c.indexOf('"', q + 7)) : String("?");
      doing(("bt " + name).c_str());
      bleFails = 0;
    } else if (res == ratcomms::BleChallenge::WRONG) {
      bleFails++;
      bleWaitUntil = millis() + ratcomms::bleWaitAfter(bleFails);
    }
    if (res == ratcomms::BleChallenge::STALE) {
      // Used, timed out or never asked for: it can't be right, so it isn't counted as a wrong try. The app asks for a new one.
      JsonDocument r;
      r["ok"] = false;
      r["error"] = "not allowed: that challenge has been used or ran out. Ask for a new one";
      r["stale"] = true;
      reply(r);
    } else if (res != ratcomms::BleChallenge::OK) {
      replyError("not allowed: ask for a new challenge and sign it with the group key");
    } else {
      JsonDocument inner;
      bleAddNext = true;  // the next challenge rides on this reply: one round trip for the next command
      if (deserializeJson(inner, c)) replyError("bad json");
      else if (!inner["config"]["key"].isNull() || !inner["config"]["group"].isNull() || (inner["config"]["clear_group"] | false))
        replyError("change groups over the USB cable");
      else if (!inner["config"]["keys"].isNull() || !inner["config"]["as"].isNull())
        replyError("change keys over the USB cable");
      else if (piped && pipeNever(inner["cmd"] | ""))
        replyError("not through another board. For firmware, connect to its TX and use Update RX boards");
      else {
        cmdVia = VIA_BLE_SERVICE;
        handleCommand(c);
        cmdVia = VIA_USB;
      }
      bleAddNext = false;
    }
  }
  replySink = nullptr;
}

static void bleHandle(const String& line) {
  String out;
  phoneLine(line, out);
  bleSend(out);
}

static void blePoll(uint32_t now) {
  if (bleDropped) {
    bleDropped = false;
    if (claimSess.live) logLine("Phone left: setup session closed");
    claimEnd();
    rideEnd();
  }
  // Waiting for the BOOT press after a hello.
  if (claimSess.live && !claimPressed) {
    if (now - claimAt > CLAIM_PRESS_MS) {
      logLine("BOOT wasn't pressed in time: setup session closed");
      claimEnd();
    } else if (digitalRead(bp.claimButton) == LOW) {
      claimPressed = true;
      logLine("BOOT pressed: the phone can set this board up now");
    }
  }
  static uint32_t lastNameCheck = 0;
  if (bleOn && !claimMode && !bleConnected && now - lastNameCheck > 1000) {
    lastNameCheck = now;
    if (bleNameNow() != bleName) bleRename();  // role changed: advertise under the new name
  }
  if (bleOn && claimMode && cfg.hasGroup && !bleConnected) {
    // Set up (over Bluetooth or the cable): carry on as a normal board, or close if its window is over.
    claimEnd();
    if (bleWindow(now) || bleWanted()) bleRename();
    else bleStop();
  }
  // Item 30: on the Bluetooth link, phones only get in while it's paused or the safety net is open.
  bool linkShuts = btLinkActive() && !btGate.phoneAllowed(now) && !otaBusy();
  if (bleOn && !claimMode && !bleConnected && linkShuts) bleStop();
  if (bleOn && !claimMode && !bleConnected && !bleWindow(now) && !bleWanted()) bleStop();
  if (bleUntil && (int32_t)(now - bleUntil) >= 0) {
    bleUntil = 0;
    bleByApp = false;
  }
  if (!bleOn && !linkShuts && (bleWanted() || (cfg.hasGroup && bleWindow(now)) || (btLinkActive() && btGate.phoneAllowed(now))))
    bleStart();  // pairing just opened, a vehicle with a paired phone, kept open from the app, or the link let a phone in
  now = millis();  // opening it above started its own timers
  if (bleOn && !bleConnected && bleSlow != bleSlowWanted(now)) {  // advertise less, so it hardly touches the radio
    bleSlow = bleSlowWanted(now);
    bleAdvertise();
  }
  // Meant to be open, no phone, and not advertising for a few seconds: start advertising again, and say so.
  bool gaveUp = bleAir.gaveUp();
  if (bleAir.check(bleOn, bleConnected, bleAdvertising(), now)) {
    bool full = bleAir.run() >= 2;  // advertising again didn't bring it back: restart the whole library
    logLine(String("Bluetooth was meant to be open but wasn't advertising: ") + (full ? "restarted Bluetooth" : "started advertising again") +
            " (" + String(bleAir.fixes()) + " this power-up)");
    if (full) {
      bleStop();
      bleStart();
    } else {
      bleAdvertise();
    }
  }
  if (bleAir.gaveUp() && !gaveUp)
    logLine("Bluetooth won't start broadcasting: stopped trying until it's next opened. Switch the board off and on");
  if (bleAir.tell(now)) sendBeat(now, false);  // on air or off it: the other boards (and the app) hear it now
  if (bleCmdReady) {
    xSemaphoreTake(bleLock, portMAX_DELAY);
    String line = bleCmd;
    bleCmdReady = false;
    xSemaphoreGive(bleLock);
    bleHandle(line);
  }
}

// ---------- Bluetooth between boards (item 30) ----------
// Frames go out as Coded PHY extended adverts on instance BTLINK_ADV (one at a time, from a queue) and are heard by
// extended scanning on Coded PHY, always on while the link runs. Same sealed frames as every link. The board uses
// it from the power-up after "bt" was saved (so a phone setting it up stays connected until "Reboot now"), and phone
// Bluetooth is off on it then: USB, the safety net (never linked yet and nobody heard for 5 minutes) or the Interrupt
// Bluetooth comms sequence let a phone in. Proved on the bench by bench/ble-link first; not for starters or brakes.
static bool btLinkActive() { return btAtBoot && cfg.hasGroup; }
static bool btUp() { return btLinkActive() && btReady && btGate.linkRuns(millis()); }
static uint8_t btlinkFlags() { return ratcomms::HB2_BTLINK | (btLinkActive() ? ratcomms::HB2_ON_BTLINK : 0); }

static int btOnAdv(struct ble_gap_event* e, void*) {
  if (e->type == BLE_GAP_EVENT_ADV_COMPLETE) btTxBusy = false;
  return 0;
}

static int btOnScan(struct ble_gap_event* e, void*) {
  if (e->type != BLE_GAP_EVENT_EXT_DISC) return 0;  // DISC_COMPLETE: listening again from btPoll
  const ble_gap_ext_disc_desc& d = e->ext_disc;
  if (d.props & BLE_HCI_ADV_LEGACY_MASK) return 0;  // phones and beacons: not ours
  const uint8_t* out;
  size_t n;
  if (!btJoin.add(d.addr.val, d.sid, d.data_status, d.data, d.length_data, millis(), out, n)) return 0;
  size_t fl;
  if (!btlink::unwrapAd(out, n, fl)) return 0;
  static BtRx r;  // the host task only: off its stack
  r.len = (uint16_t)n;
  r.rssi = d.rssi;
  memcpy(r.data, out, n);
  if (btRxq) xQueueSend(btRxq, &r, 0);
  return 0;
}

static void btListen() {
  if (ble_gap_disc_active()) return;
  ble_gap_ext_disc_params coded = {};
  coded.itvl = 0x50;    // 50 ms
  coded.window = 0x50;  // ...all of it: always listening
  coded.passive = 1;
  int rc = ble_gap_ext_disc(BLE_OWN_ADDR_PUBLIC, 0, 0, 0, 0, 0, nullptr, &coded, btOnScan, nullptr);
  if (rc && rc != BLE_HS_EALREADY) btFails++;
}

static int btAdvSetup() {
  ble_gap_ext_adv_params p = {};
  p.legacy_pdu = 0;
  p.connectable = 0;
  p.scannable = 0;
  p.primary_phy = BLE_HCI_LE_PHY_CODED;
  p.secondary_phy = BLE_HCI_LE_PHY_CODED;
  p.itvl_min = 32;  // 20 ms
  p.itvl_max = 32;
  p.channel_map = 0x07;
  p.own_addr_type = BLE_OWN_ADDR_PUBLIC;
  p.tx_power = advPower();  // 127 = no preference
  p.sid = BTLINK_ADV;
  int8_t sel = 0;
  return ble_gap_ext_adv_configure(BTLINK_ADV, &p, &sel, btOnAdv, nullptr);
}
// The stack is up (bleStackStart): set up the link's advertising instance and start listening.
static void btLinkStackUp() {
  if (!btLinkActive() || btReady) return;
  if (!btRxq) btRxq = xQueueCreate(8, sizeof(BtRx));
  int rc = btAdvSetup();
  if (rc) {
    logLine("Bluetooth link: couldn't set up Coded PHY advertising (error " + String(rc) + ")");
    radioFault = true;
    return;
  }
  btReady = true;
  btTxBusy = false;
  btListen();
  logLine("Bluetooth link on (Coded PHY)");
}
static void btLinkStackDown() {
  btReady = false;
  btTxBusy = false;
  btQ.clear();
}

static void btSend(const uint8_t* frame, size_t n) {
  if (!btUp()) return;
  btQ.push(frame, n);
  btFlush();
}

// The next frame on air once the last one has gone.
static void btFlush() {
  uint32_t now = millis();
  if (btTxBusy && now - btTxAt < 200) return;  // still on air (200 ms: the completion was missed)
  size_t n;
  const uint8_t* f = btQ.pop(n);
  if (!f) return;
  uint8_t ad[300];
  size_t al = btlink::wrapAd(f, n, ad, sizeof ad);
  if (!al) return;
  ble_gap_ext_adv_stop(BTLINK_ADV);
  if (btPwChanged) {
    btPwChanged = false;
    if (btAdvSetup()) btFails++;
  }
  os_mbuf* buf = os_msys_get_pkthdr(al, 0);
  if (!buf) return;
  if (os_mbuf_append(buf, ad, al)) {
    os_mbuf_free_chain(buf);
    return;
  }
  int rc = ble_gap_ext_adv_set_data(BTLINK_ADV, buf);  // takes the buffer
  if (rc == 0) rc = ble_gap_ext_adv_start(BTLINK_ADV, 0, 1);  // one advertising event per frame: copies are separate frames
  if (rc) {
    btFails++;
    return;
  }
  btTxBusy = true;
  btTxAt = now;
  btTx++;
}

static void btHeard(uint32_t now) {
  if (btGate.heard()) {
    prefs.putBool("btl1", true);  // linked once: phone Bluetooth stays off for good now (safety net done)
    logLine("Bluetooth link: first good link with a partner");
  }
}

// Interrupt Bluetooth comms (the TX's sequence): tell the RX boards (sealed, answered), then pause the link here and let a
// phone in for 10 minutes. While paused, outputs go to their lost-link setting and switches do nothing.
static void btPauseHere(uint32_t now, uint32_t ms, const char* why) {
  btGate.pause(now, ms);
  router.loseAll(now);
  for (int i = 0; i < partners.count(); i++) missingWatch.away(partners.at(i).node, (uint16_t)(ms / 1000), now);  // not missing: paused
  keepBleOpen(ms / 1000, now);
  logLine(String("Bluetooth link paused for ") + String(ms / 60000) + " minutes, phones can connect (" + why + ")");
}

static void btPauseGroup(uint32_t now, const char* why) {
  if (!btLinkActive()) return;
  btPauseSeq = (uint16_t)(esp_random() | 1);
  btPauseN = 0;
  btPauseAt = now;
  for (int i = 0; i < partners.count() && btPauseN < ratcomms::Partners::MAX; i++) {
    if (partners.gone(partners.at(i), now)) continue;
    btPauseAsked[btPauseN] = partners.at(i).node;
    btPauseGot[btPauseN++] = false;
  }
  ratcomms::Message m;
  m.type = ratcomms::MSG_BTPAUSE;
  m.to = 0;
  m.eventSeq = btPauseSeq;
  m.age = (uint16_t)(btlink::Gate::PAUSE_MS / 1000);
  sendMessage(m, 3, 1);
  // The answers come over the link: give them 3 s before this board stops listening.
  btGate.pause(now + 3000, btlink::Gate::PAUSE_MS);
  pauseAfter = (now + 3000) | 1;
  pauseWhy = why;
}

static void btPausedAck(uint32_t from, const ratcomms::Message& m) {
  for (int i = 0; i < btPauseN; i++)
    if (btPauseAsked[i] == from && m.eventSeq == btPauseSeq) btPauseGot[i] = true;
}

static void btJson(JsonObject o, uint32_t now) {
  JsonObject b = o["btlink"].to<JsonObject>();
  b["can"] = true;
  b["on"] = btLinkActive();
  b["set"] = cfg.bt;
  if (cfg.bt != btAtBoot) b["restart"] = true;  // saved, takes effect at the next power-up
  b["ready"] = btReady;
  b["linked_once"] = btGate.linkedOnce();
  b["phone"] = btGate.phoneAllowed(now);
  if (btGate.paused(now)) b["paused_ms"] = btGate.pausedLeftMs(now);
  if (btGate.safetyOpen(now)) b["safety"] = true;
  b["tx"] = btTx;
  b["rx"] = btRx;
  b["bad"] = btBad;
  b["fails"] = btFails;
  if (btPauseN && now - btPauseAt < btlink::Gate::PAUSE_MS) {
    JsonArray a = b["asked"].to<JsonArray>(), g = b["answered"].to<JsonArray>();
    for (int i = 0; i < btPauseN; i++) (btPauseGot[i] ? g : a).add(idHex(btPauseAsked[i]));
  }
}

static void btPoll(uint32_t now) {
  if (pauseAfter && (int32_t)(now - pauseAfter) >= 0) {
    pauseAfter = 0;
    btPauseHere(now, btlink::Gate::PAUSE_MS, pauseWhy);
  }
  if (!btLinkActive()) return;
  // A phone in the middle of saving when the pause ends: a minute more, so it can finish.
  static bool wasPaused = false;
  bool p = btGate.paused(now);
  if (wasPaused && !p && bleConnected) {
    btGate.pause(now, 60000);
    p = true;
  }
  if (wasPaused && !p) logLine("Bluetooth link back on");
  wasPaused = p;
  if (!bleStack) bleStackStart();  // the link needs the stack even with phone Bluetooth off
  if (!btReady) return;
  if (p) {
    if (ble_gap_disc_active()) ble_gap_disc_cancel();  // paused: the radio is the phone's
    btQ.clear();
    return;
  }
  btListen();
  btFlush();
  static BtRx r;
  while (btRxq && xQueueReceive(btRxq, &r, 0) == pdTRUE) {
    size_t fl;
    const uint8_t* fr = btlink::unwrapAd(r.data, r.len, fl);
    if (!fr || fl > ratcomms::MAX_FRAME) {
      btBad++;
      continue;
    }
    btRx++;
    RxFrame f;
    memcpy(f.data, fr, fl);
    f.len = (uint8_t)fl;
    f.via = ratcomms::VIA_BTLINK;
    if (fl > 11 && fr[0] == 'R' && fr[1] == 'T') {
      uint8_t pseudo[6] = {'B', 'T', fr[7], fr[8], fr[9], fr[10]};  // adverts' addresses aren't the node id: use it
      noteHeard(pseudo, r.rssi, fr, fl, 3, 0);
    }
    handleFrame(f);
  }
}

// {"cmd":"bt_resume"}: "Resume link" in the app: the Bluetooth link on this board carries on now (the phone is cut off).
static void cmdBtResume() {
  btGate.resume();
  JsonDocument r;
  r["ok"] = true;
  reply(r);
  logLine("Bluetooth link resumed from the app");
}

// ---------- board profile (0.36.0): what this board is, as data ----------
// The build's own settings first (platformio.ini), so a board with no saved profile works exactly as before.
static void bpDefaults() {
  bp = BoardProfile();
#ifdef RC_LED_PIN
  bp.ledPin = RC_LED_PIN;
  bp.ledType = RC_LED_TYPE;
#ifdef RC_LED_LOW
  bp.ledLow = true;
#endif
#endif
#ifdef RC_LORA_NSS
  bp.loraNss = RC_LORA_NSS;
  bp.loraSck = RC_LORA_SCK;
  bp.loraMosi = RC_LORA_MOSI;
  bp.loraMiso = RC_LORA_MISO;
  bp.loraRst = RC_LORA_RST;
  bp.loraBusy = RC_LORA_BUSY;
  bp.loraDio1 = RC_LORA_DIO1;
  bp.loraTcxo = RC_LORA_TCXO;
#endif
#ifdef RC_EXPANDERS
  bp.i2cSda = RC_I2C_SDA;
  bp.i2cScl = RC_I2C_SCL;
  bp.expanders = RC_EXPANDERS;
#endif
#ifdef RC_SPI_IDLE_HIGH
  bp.idleHigh = RC_SPI_IDLE_HIGH;
#endif
#ifdef RC_PIN_LOW
  bp.pinLow = RC_PIN_LOW;
#endif
}

static bool bpPin(int p) { return p >= 0 && p <= 48 && !(p >= 22 && p <= 25); }

// One of the board's real analog inputs (item 47).
static bool bpAnalog(int pin) {
  String list = String(",") + bp.analogIn + ",";
  for (int i = 0, k = 0; (k = list.indexOf(',', i + 1)) > 0; i = k) {
    String part = list.substring(i + 1, k);
    if (part.length() && part.toInt() == pin) return true;
  }
  return false;
}

// A profile on top of the build's settings. Only what it names changes. "" or what's wrong.
static String bpFromJson(JsonObjectConst o, BoardProfile& b) {
  b.name = (const char*)(o["name"] | "");
  if (!b.name.length() || b.name.length() > 40) return "a profile needs a name (up to 40 characters)";
  if (!o["led"].isNull()) {
    b.ledPin = o["led"]["pin"] | -1;
    b.ledType = (const char*)(o["led"]["type"] | "none");
    b.ledLow = o["led"]["low"] | false;
    if (b.ledType != "none" && b.ledType != "plain" && b.ledType != "rgb") return "led type must be none, plain or rgb";
    if (b.ledPin >= 0 && !bpPin(b.ledPin)) return "led pin must be a GPIO 0-48";
  }
  if (!o["lora"].isNull()) {
    JsonObjectConst l = o["lora"];
    if (l["nss"].isNull()) {
      b.loraNss = -1;  // this board has none
    } else {
      b.loraNss = l["nss"] | -1;
      b.loraSck = l["sck"] | -1;
      b.loraMosi = l["mosi"] | -1;
      b.loraMiso = l["miso"] | -1;
      b.loraRst = l["rst"] | -1;
      b.loraBusy = l["busy"] | -1;
      b.loraDio1 = l["dio1"] | -1;
      b.loraTcxo = l["tcxo"] | 0.0f;
      int ps[] = {b.loraNss, b.loraSck, b.loraMosi, b.loraMiso, b.loraRst, b.loraBusy, b.loraDio1};
      for (int p : ps)
        if (!bpPin(p)) return "LoRa needs all seven pins: nss, sck, mosi, miso, rst, busy, dio1";
      if (b.loraTcxo < 0 || b.loraTcxo > 3.3f) return "LoRa tcxo must be 0-3.3 V";
    }
  }
  if (!o["i2c"].isNull()) {
    b.i2cSda = o["i2c"]["sda"] | -1;
    b.i2cScl = o["i2c"]["scl"] | -1;
    if (!bpPin(b.i2cSda) || !bpPin(b.i2cScl)) return "I2C needs sda and scl pins";
  }
  if (!o["expanders"].isNull()) b.expanders = (const char*)(o["expanders"] | "");
  if (b.expanders.length() && (b.i2cSda < 0 || b.i2cScl < 0)) return "expanders need I2C pins";
  if (!o["forbidden"].isNull()) b.forbidden = (const char*)(o["forbidden"] | "");
  if (!o["ble_tag"].isNull()) {
    b.bleTag = (const char*)(o["ble_tag"] | "S3");
    if (!b.bleTag.length() || b.bleTag.length() > 8) return "ble_tag must be 1-8 characters";
  }
  if (!o["claim_button"].isNull()) {
    b.claimButton = o["claim_button"] | 0;
    if (!bpPin(b.claimButton)) return "claim_button must be a GPIO 0-48";
  }
  if (!o["idle_high"].isNull()) b.idleHigh = (const char*)(o["idle_high"] | "");
  if (!o["pin_low"].isNull()) b.pinLow = (const char*)(o["pin_low"] | "");
  if (!o["analog_in"].isNull()) b.analogIn = (const char*)(o["analog_in"] | "");
  return "";
}

static void bpToJson(JsonObject o) {
  o["name"] = bp.name;
  JsonObject l = o["led"].to<JsonObject>();
  l["pin"] = bp.ledPin;
  l["type"] = bp.ledType;
  l["low"] = bp.ledLow;
  if (bp.loraNss >= 0) {
    JsonObject r = o["lora"].to<JsonObject>();
    r["nss"] = bp.loraNss;
    r["sck"] = bp.loraSck;
    r["mosi"] = bp.loraMosi;
    r["miso"] = bp.loraMiso;
    r["rst"] = bp.loraRst;
    r["busy"] = bp.loraBusy;
    r["dio1"] = bp.loraDio1;
    r["tcxo"] = bp.loraTcxo;
  }
  if (bp.i2cSda >= 0) {
    JsonObject i = o["i2c"].to<JsonObject>();
    i["sda"] = bp.i2cSda;
    i["scl"] = bp.i2cScl;
  }
  o["expanders"] = bp.expanders;
  o["forbidden"] = bp.forbidden;
  o["ble_tag"] = bp.bleTag;
  o["claim_button"] = bp.claimButton;
  o["idle_high"] = bp.idleHigh;
  o["pin_low"] = bp.pinLow;
  o["analog_in"] = bp.analogIn;
}

// At power-up, before any pin is used: the saved profile, if there is one. A bad one is skipped, not half used.
static void bpLoad() {
  bpDefaults();
  String s = prefs.getString("board", "");
  if (!s.length()) return;
  JsonDocument d;
  if (deserializeJson(d, s)) return;
  BoardProfile b = bp;
  String err = bpFromJson(d.as<JsonObjectConst>(), b);
  if (err.length()) {
    logLine("board profile skipped: " + err);
    return;
  }
  bp = b;
}

// {"cmd":"board"}: the profile in use. {"cmd":"board","profile":{...}}: save one (used from the next power-up).
// {"cmd":"board","clear":true}: back to the build's own settings. USB only (see handleCommand).
static void cmdBoard(JsonDocument& q) {
  if (q["clear"] | false) {
    prefs.remove("board");
    JsonDocument d;
    d["ok"] = true;
    d["restart"] = true;
    reply(d);
    return;
  }
  if (!q["profile"].isNull()) {
    BoardProfile b;
    // On top of the build's own settings, not the profile in use now.
    BoardProfile keep = bp;
    bpDefaults();
    b = bp;
    bp = keep;
    String err = bpFromJson(q["profile"].as<JsonObjectConst>(), b);
    if (err.length()) return replyError(err);
    String s;
    serializeJson(q["profile"], s);
    if (s.length() > 3000) return replyError("profile too big");
    prefs.putString("board", s);
    JsonDocument d;
    d["ok"] = true;
    d["restart"] = true;  // pins are set up at power-up
    reply(d);
    return;
  }
  JsonDocument d;
  d["ok"] = true;
  d["build"] = RC_BOARD;
  bpToJson(d["profile"].to<JsonObject>());
  reply(d);
}

// ---------- hardware probe ----------
static String loraChip;  // "sx1262" if a LoRa radio answered at boot

static void detectLora() {
  if (bp.loraNss < 0) return;
  // SX1262: reset, wait for BUSY low, read the LoRa sync word register (0x0740).
  pinMode(bp.loraNss, OUTPUT);
  digitalWrite(bp.loraNss, HIGH);
  pinMode(bp.loraRst, OUTPUT);
  pinMode(bp.loraBusy, INPUT);
  digitalWrite(bp.loraRst, LOW);
  delay(2);
  digitalWrite(bp.loraRst, HIGH);
  uint32_t t = millis();
  while (digitalRead(bp.loraBusy) == HIGH && millis() - t < 100) delay(1);
  SPIClass spi(FSPI);
  spi.begin(bp.loraSck, bp.loraMiso, bp.loraMosi, bp.loraNss);
  spi.beginTransaction(SPISettings(2000000, MSBFIRST, SPI_MODE0));
  digitalWrite(bp.loraNss, LOW);
  spi.transfer(0x1D);  // ReadRegister
  spi.transfer(0x07);
  spi.transfer(0x40);
  spi.transfer(0x00);  // status
  uint8_t v = spi.transfer(0x00);
  digitalWrite(bp.loraNss, HIGH);
  spi.endTransaction();
  spi.end();
  if (v == 0x14 || v == 0x34) loraChip = "sx1262";
  logLine(String("LoRa probe: ") + (loraChip.length() ? loraChip : String("none")) + " (0x" + String(v, HEX) + ")");
}

static bool pinExists(int p) { return p >= 0 && p <= 48 && !(p >= 22 && p <= 25); }

// Pins the probe must never touch: reserved, strapping, console UART, LED and outputs in use.
static bool probeSkip(int p) {
  if (!pinExists(p) || pinForbidden(p)) return true;
  if (p == 0 || p == 3 || p == 45 || p == 46 || p == 43 || p == 44) return true;
  if (p == cfg.ledPin || p == ledPinNow() || p == bp.claimButton || p == wgPin0 || p == wgPin1) return true;
  for (int i = 0; i < cfg.nOut; i++)
    if (cfg.out[i].pin == p) return true;
  return false;
}

// Reads every free pin with the weak pull-down, then the weak pull-up (~45k, can't switch
// a relay): follows both = nothing driving it; stuck low/high = something wired to it.
static void cmdProbe() {
  JsonDocument d;
  d["ok"] = true;
  d["lora"] = loraChip;
  JsonArray pins = d["pins"].to<JsonArray>();
  for (int p = 0; p <= 48; p++) {
    if (probeSkip(p)) continue;
    pinMode(p, INPUT_PULLDOWN);
    delayMicroseconds(300);
    int dn = digitalRead(p);
    pinMode(p, INPUT_PULLUP);
    delayMicroseconds(300);
    int up = digitalRead(p);
    pinMode(p, INPUT);
    JsonObject x = pins.add<JsonObject>();
    x["pin"] = p;
    x["state"] = (!dn && up) ? "open" : (!dn && !up) ? "low" : (dn && up) ? "high" : "odd";
  }
  // put configured inputs back the way they were
  for (int i = 0; i < cfg.nIn; i++) ioModeIn(cfg.in[i].pin, cfg.in[i].pull);
  // Expander pins: read only (their inputs are always pulled up; low = something switched on).
  JsonArray ex = d["expanders"].to<JsonArray>();
  for (int i = 0; i < nExp; i++) {
    expRead(expd[i]);
    JsonObject e = ex.add<JsonObject>();
    e["addr"] = expd[i].addr;
    e["bits"] = expd[i].bits;
    e["ok"] = expd[i].ok;
    if (!expd[i].ok) continue;
    for (int b = 0; b < expd[i].bits; b++) {
      int pin = 100 + 16 * i + b;
      bool isOut = false;
      for (int k = 0; k < cfg.nOut; k++) if (cfg.out[k].pin == pin) isOut = true;
      if (isOut) continue;
      JsonObject x = pins.add<JsonObject>();
      x["pin"] = pin;
      x["state"] = ((expd[i].in >> b) & 1) ? "open" : "low";
    }
  }
  reply(d);
}

// ---------- USB hello: what this board is, said at power-up so the app knows straight away ----------
// "#ratcomms {...}" about every half second until the app sends anything, for 10 s at most. "whoami" asks
// for the same at any time. Never keys, PINs or switch sequences.
#if defined(RC_UART0_HELLO) && ARDUINO_USB_CDC_ON_BOOT
static bool uart0Up = false;  // the dev board's second port (USB-serial chip on UART0) says hello too
#endif
static bool usbHelloDone = false;
static uint32_t usbHelloNext = 0;
#if defined(RC_UART0_HELLO) && ARDUINO_USB_CDC_ON_BOOT
// The second port's pins (43 TX, 44 RX) are only used for it while nothing in the setup uses them.
static bool uart0Fits() {
  auto used = [](int p) { return p == 43 || p == 44; };
  bool busy = used(cfg.ledPin) || used(cfg.wiredTx) || used(cfg.wiredRx) || used(cfg.wgD0) || used(cfg.wgD1);
  for (int i = 0; i < cfg.nIn; i++) busy |= used(cfg.in[i].pin);
  for (int i = 0; i < cfg.nOut; i++) busy |= used(cfg.out[i].pin);
  return !busy;
}
#endif

static void helloJson(JsonObject d) {
  bool vehicle = cfg.role == "RW" || cfg.job == "bike" || cfg.job == "car" || cfg.job == "truck" ||
                 cfg.job == "trailer" || cfg.job == "vown";
  d["brand"] = vehicle ? "Ratwire" : "Ratcomms";
  d["role"] = cfg.role;
  d["name"] = cfg.name;
  d["node"] = idHex(nodeId);
  d["fw"] = FW_VERSION;
  d["board"] = RC_BOARD;
  if (cfg.job.length()) d["job"] = cfg.job;
  d["set_up"] = cfg.hasGroup;
  if (cfg.hasGroup) d["group"] = hex(cfg.group, 4);
  d["ins"] = cfg.nIn;
  d["outs"] = cfg.nOut;
  JsonArray p = d["paired"].to<JsonArray>();  // the boards it takes its inputs from
  for (int i = 0; i < cfg.nMap; i++) {
    bool dup = cfg.map[i].src == nodeId;
    for (int j = 0; j < i; j++) dup |= cfg.map[j].src == cfg.map[i].src;
    if (!dup) p.add(idHex(cfg.map[i].src));
  }
  JsonArray h = d["heard"].to<JsonArray>();   // the boards it has heard since power-up
  for (int i = 0; i < partners.count(); i++) h.add(idHex(partners.at(i).node));
}

static void helloLine(Stream& p) {
  JsonDocument d;
  helloJson(d.to<JsonObject>());
  String s;
  serializeJson(d, s);
  if (p.availableForWrite() < (int)s.length() + 12) return;  // nobody reading: never hold the loop up
  p.print("#ratcomms ");
  p.println(s);
}

static void helloPoll(uint32_t now) {
  if (usbHelloDone) return;
  if (now > 10000) {
    usbHelloDone = true;
    return;
  }
  if ((int32_t)(now - usbHelloNext) < 0) return;
  usbHelloNext = now + 500;
  helloLine(Serial);
#if defined(RC_UART0_HELLO) && ARDUINO_USB_CDC_ON_BOOT
  if (uart0Up) helloLine(Serial0);
#endif
}

// ---------- USB commands ----------
static void cmdInfo() {
  JsonDocument d;
  d["ok"] = true;
  d["fw"] = String("ratcomms ") + FW_VERSION;
  d["board"] = RC_BOARD;
  d["chip"] = ESP.getChipModel();
  d["rev"] = ESP.getChipRevision();
  d["flash"] = ESP.getFlashChipSize();
  d["psram"] = ESP.getPsramSize();
  uint8_t mac[6];
  esp_read_mac(mac, ESP_MAC_WIFI_STA);
  d["mac"] = hex(mac, 6);
  d["node"] = idHex(nodeId);
  d["has_key"] = cfg.hasGroup;
  d["lora"] = loraChip;
  d["ble"] = bleOn;
  d["ble_air"] = bleOnAirNow();
  d["cards"] = nCards;
  d["forbidden_pins"] = bp.forbidden;
  d["pair_lock"] = cfg.pairLock;
  d["missing_min"] = missingMinutes();  // missing partner alert (0.29.0): minutes, 0 = off
  bootPinJson(d);  // start-up check (0.30.0)
  d["start"] = ratcomms::startName(startWhy());  // why this power-up began (0.40.0)
  crashLoad();
  if (crashSum) d["crash"] = crashElf() + "@" + hex32(crashSum->exc_pc);  // a saved crash report: {"cmd":"crash"} has the rest
  lrJson(d.as<JsonObject>());  // long range mode (0.31.0)
  configToJson(d["config"].to<JsonObject>(), false);  // never send the key back
  // 0.36.0: the board profile in use ("" = the build's own settings), the clock, what each link can do and what
  // each terminal can do, so the app only offers what this board and its links can carry.
  d["profile"] = bp.name;
  d["radio_off"] = true;  // radios off for a time and LoRa settings for the group (item 32)
  d["ota"] = esp_ota_get_next_update_partition(nullptr) != nullptr;  // can update over Bluetooth: has a second app slot (item 33)
  d["via"] = !isGateway() && !vehicleJob();  // a phone can go through this board to another (0.49.0)
  d["rx_ota"] = true;  // passes new firmware to its RXs over normal wireless, and takes it from its TX (item 50)
  radioOffJson(d["radio_off_left"].to<JsonObject>());
  btJson(d.as<JsonObject>(), millis());  // Bluetooth between boards (item 30)
  timeJson(d["time"].to<JsonObject>(), millis());
  d["rules_wait_clock"] = router.waitingForClock();
  JsonArray lk = d["links"].to<JsonArray>();
  for (const LinkDriver& ld : LINKS) {
    const ratcomms::LinkCaps& c = ratcomms::LINK_CAPS[ld.id];
    bool set = ld.id == ratcomms::LINK_ESPNOW ? useEspNow() : ld.id == ratcomms::LINK_LORA ? useLora() : ld.id == ratcomms::LINK_BT ? cfg.bt : cfg.wiredTx >= 0;
    if (!set) continue;
    JsonObject x = lk.add<JsonObject>();
    x["name"] = c.name;
    x["up"] = ld.up();
    x["kbps"] = c.kbps;
    x["max_frame"] = c.maxFrame;
    x["delay_ms"] = c.delayMs;
    x["power"] = c.power;
    x["beat_ms"] = c.beatMs;
    x["timeout_ms"] = c.timeoutMs;
    x["cut_ms"] = c.cutMs;
    x["value_gap_ms"] = c.valueGapMs;
  }
  JsonObject tm = d["terminals"].to<JsonObject>();
  JsonArray tg = tm["gpio"].to<JsonArray>(), ta = tm["analog"].to<JsonArray>(), te = tm["expander"].to<JsonArray>();
  for (int p = 0; p <= 48; p++) {
    if (!ioExists(p) || pinForbidden(p)) continue;
    tg.add(p);
    if (p >= 1 && p <= 10) ta.add(p);  // ADC1: readable with the radio on
  }
  // Item 47: the board's real analog inputs, by name. The app's Readings menu shows only where there are some.
  JsonArray ai = d["analog_in"].to<JsonArray>();
  {
    String list = bp.analogIn + ",";
    int n = 0;
    for (int i = 0, k; (k = list.indexOf(',', i)) >= 0; i = k + 1) {
      String part = list.substring(i, k);
      if (!part.length()) continue;
      int colon = part.indexOf(':');
      int pin = (colon < 0 ? part : part.substring(0, colon)).toInt();
      if (pin < 1 || pin > 10) continue;
      JsonObject x = ai.add<JsonObject>();
      x["pin"] = pin;
      x["name"] = colon < 0 ? String("Analog ") + (++n) : part.substring(colon + 1);
    }
  }
  for (int i = 0; i < nExp; i++)
    for (int b = 0; b < expd[i].bits; b++) te.add(100 + 16 * i + b);
  // Separate keys: which partners have spoken with their own key, and whether the old group key is still
  // kept. Never a key or a sequence.
  d["mac_node"] = idHex(macNode);
  JsonObject k = d["keys"].to<JsonObject>();
  k["separate"] = usesPairs();
  k["old_key"] = cfg.hasOld;
  k["ble_key"] = cfg.hasBle;
  JsonArray pa = k["partners"].to<JsonArray>();
  for (int i = 0; i < pairs.count(); i++) {
    JsonObject x = pa.add<JsonObject>();
    x["node"] = idHex(pairs.at(i).node);
    x["listed"] = pairs.at(i).listed;
    x["heard"] = pairs.at(i).heard;
  }
  if (cfg.nIn > 0) k["seq"] = seqHave ? "set" : "none";
  SqRec sq[MAX_SQ];
  int nsq = sqLoad(sq);
  JsonArray sf = k["seq_from"].to<JsonArray>();
  for (int i = 0; i < nsq; i++) {
    JsonObject x = sf.add<JsonObject>();
    x["node"] = idHex(sq[i].src);
    x["seq"] = sq[i].state == ratcomms::SEQ_HASH ? "set" : "none";
  }
  memset(sq, 0, sizeof sq);
  reply(d);
}

static void cmdStatus() {
  JsonDocument d;
  d["ok"] = true;
  d["uptime"] = millis() / 1000;
  d["fault"] = router.fault();
  if ((cfg.nGhost || cfg.nGhostIn) && cfg.combo[0].used()) {
    bool open = ghostUntil && (int32_t)(millis() - ghostUntil) < 0;
    d["ghost"] = open ? "open" : "locked";
    if (open) d["ghost_left"] = (ghostUntil - millis()) / 1000;
  }
  if (pairUntil) d["pair_left"] = (pairUntil - millis()) / 1000;
  d["phones"] = nPhones;
  JsonArray ins = d["inputs"].to<JsonArray>();
  for (int i = 0; i < cfg.nIn; i++) {
    JsonObject x = ins.add<JsonObject>();
    x["ch"] = cfg.in[i].ch;
    x["active"] = inState[i];
  }
  JsonArray outs = d["outputs"].to<JsonArray>();
  for (int i = 0; i < cfg.nOut; i++) {
    JsonObject x = outs.add<JsonObject>();
    x["ch"] = cfg.out[i].ch;
    x["on"] = ioOutLevel(cfg.out[i].pin) == outLevel(cfg.out[i], true);
    uint32_t n = outLog.count(cfg.out[i].ch);  // 0.46.0: times switched on since power-up, how long ago, and by what
    if (n) {
      x["n"] = n;
      x["ago"] = outLog.ago(cfg.out[i].ch, millis());
      ratcomms::OutLog::By b = outLog.why(cfg.out[i].ch);
      if (b.kind == ratcomms::OutLog::BY_INPUT) {
        x["by"] = "input";
        x["node"] = idHex(b.node);
        x["in"] = b.in;
      } else if (b.kind) {
        x["by"] = b.kind == ratcomms::OutLog::BY_APP ? "app" : b.kind == ratcomms::OutLog::BY_AI ? "ai" : "time";
      }
    }
    if (router.starterBlocked(cfg.out[i].ch)) x["wait"] = true;  // starter held back: engine running, or its signal missing
  }
  if (cfg.arm.in) {
    static const char* st[] = {"off", "exit", "on", "entry"};
    d["arm"] = st[router.armState()];
  }
  // 0.36.0: this board's own readings and the ones its rules use, and the clock.
  JsonArray rd = d["readings"].to<JsonArray>();
  for (int i = 0; i < cfg.nAn; i++) {
    if (!anHave[i]) continue;
    JsonObject x = rd.add<JsonObject>();
    x["node"] = idHex(nodeId);
    x["ch"] = cfg.an[i].ch;
    x["v"] = anVal[i];
    x["mv"] = anMv[i];
  }
  for (int i = 0; i < cfg.nMap; i++) {
    int32_t v;
    const ratcomms::MapEntry& m = cfg.map[i];
    if (!ratcomms::valueCh(m.in) || m.src == nodeId || !router.value(m.src, m.in, v)) continue;
    JsonObject x = rd.add<JsonObject>();
    x["node"] = idHex(m.src);
    x["ch"] = m.in;
    x["v"] = v;
  }
  timeJson(d["time"].to<JsonObject>(), millis());
  JsonArray peers = d["peers"].to<JsonArray>();
  for (int i = 0; i < cfg.nMap; i++) {
    bool dup = false;
    for (int j = 0; j < i; j++) dup |= cfg.map[j].src == cfg.map[i].src;
    if (dup) continue;
    JsonObject x = peers.add<JsonObject>();
    x["node"] = idHex(cfg.map[i].src);
    x["online"] = router.sourceOnline(cfg.map[i].src);
    x["live"] = !cfg.encrypt || live.has(cfg.map[i].src);  // answered this power-up's handshake
  }
  JsonObject ak = d["acks"].to<JsonObject>();  // our input events and the receivers' "done" answers
  ak["sent"] = acks.sent();
  ak["answered"] = acks.acked();
  ak["unanswered"] = acks.unanswered();
  ak["resends"] = acks.resends();
  if (wiredUp) {
    JsonObject w = d["wired"].to<JsonObject>();
    w["tx"] = wiredTxN;
    w["rx"] = wiredRxN;
    w["bad"] = wiredBad;
  }
  if (loraUp) {
    JsonObject l = d["lora"].to<JsonObject>();
    l["freq"] = cfg.loraFreq;
    l["sf"] = cfg.loraSf;
    l["power"] = cfg.loraPower;
    l["tx"] = loraTx;
    l["rx"] = loraRx;
    l["bad"] = loraBad;
    if (loraRx) {
      l["rssi"] = loraLastRssi;
      l["snr"] = loraLastSnr;
    }
  }
  reply(d);
}

// ---------- separate keys and replacing a dead board (USB only) ----------
static bool nodeVar(JsonVariantConst v, uint32_t& out) {
  uint8_t b[4];
  if (!unhex(v | "", b, 4)) return false;
  out = ((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3];
  return out != 0;
}

static bool isVehicle() {
  return cfg.role == "RW" || cfg.job == "bike" || cfg.job == "car" || cfg.job == "truck" || cfg.job == "trailer" ||
         cfg.job == "vown";
}

// The pairing sequence a swap of `dead` is checked against: our own or the salted hash the dead board told us (seqPick). 0 = unknown, SEQ_NONE, SEQ_HASH (salt and hash filled in).
static uint8_t seqFor(uint32_t dead, uint8_t salt[16], uint8_t hash[32]) {
  SqRec r[MAX_SQ];
  int n = sqLoad(r), at = -1;
  for (int i = 0; i < n; i++)
    if (r[i].src == dead) at = i;
  bool tx = cfg.nIn > 0 && !router.hasSource(dead);  // we're its TX
  ratcomms::SeqPick p = ratcomms::seqPick(tx, seqHave, at >= 0 ? r[at].state : 0);
  if (p.state == ratcomms::SEQ_HASH) {
    memcpy(salt, p.own ? seqSalt : r[at].salt, 16);
    memcpy(hash, p.own ? seqMine : r[at].hash, 32);
  }
  memset(r, 0, sizeof r);
  return p.state;
}

static uint32_t swapDead = 0;  // the board the checked sequence was for

// {"cmd":"keys","keys":{...},"as":"a1b2c3d4","ctr_from":"123"}: this board's own keys (never shown back).
// "as": this board takes over a dead board's place (its node id). "ctr_from": its messages start above
// this number, so the boards that heard the dead one don't take the new one's for replays.
static void cmdKeys(JsonDocument& d) {
  if (cmdVia == VIA_BLE_SERVICE) return replyError("change keys over the USB cable");
  if (!cfg.hasGroup) return replyError("set this board up first");
  JsonDocument full;
  JsonObject o = full.to<JsonObject>();
  configToJson(o, true);
  if (!d["keys"].isNull()) o["keys"] = d["keys"];
  if (!d["as"].isNull()) o["as"] = d["as"];
  static Config next;
  next = cfg;
  String err = configFromJson(o, next);
  if (err.length()) return replyError(err);
  const char* cf = d["ctr_from"] | "";
  if (*cf) {
    uint64_t v = strtoull(cf, nullptr, 10);
    if (v > txCounter) {
      txCounter = v;
      txReserved = v + COUNTER_BLOCK;
      prefs.putULong64("ctr", txReserved);
    }
  }
  bool moved = next.asNode != cfg.asNode;
  cfg = next;
  saveConfig();
  if (moved) {
    prefs.remove("pl");
    prefs.remove("sqh");
  }
  applyConfig();
  seqTell(0);
  logLine(String("Keys set: ") + (usesPairs() ? "separate keys" : "group key") + (cfg.hasOld ? ", old group key kept for now" : ""));
  JsonDocument r;
  r["ok"] = true;
  r["node"] = idHex(nodeId);
  r["separate"] = usesPairs();
  r["old_key"] = cfg.hasOld;
  reply(r);
}

static void swapState(JsonObject r, uint32_t dead) {
  uint32_t now = millis();
  r["locked_s"] = seqLock.waitLeft(now) / 1000;
  r["tries_left"] = seqLock.triesLeft();
  r["open_s"] = swapUntil && swapDead == dead && (int32_t)(swapUntil - now) > 0 ? (swapUntil - now) / 1000 : 0;
}

// {"cmd":"swap_info","dead":"a1b2c3d4"}: can a dead partner be replaced from this board, and what's needed.
static void cmdSwapInfo(JsonDocument& d) {
  if (cmdVia != VIA_USB) return replyError("replace a board over the USB cable");
  JsonDocument r;
  r["ok"] = true;
  r["node"] = idHex(nodeId);
  r["vehicle"] = isVehicle();
  r["separate"] = usesPairs();
  r["old_key"] = cfg.hasOld;
  JsonArray pa = r["partners"].to<JsonArray>();
  for (int i = 0; i < pairs.count(); i++) {
    JsonObject x = pa.add<JsonObject>();
    x["node"] = idHex(pairs.at(i).node);
    x["heard"] = pairs.at(i).heard;
  }
  uint32_t dead;
  if (nodeVar(d["dead"], dead)) {
    uint8_t salt[16], hash[32];
    uint8_t st = seqFor(dead, salt, hash);
    memset(hash, 0, 32);
    r["seq"] = st == ratcomms::SEQ_HASH ? "set" : st == ratcomms::SEQ_NONE ? "none" : "unknown";
    r["own_switches"] = cfg.nIn > 0 && seqHave && st == ratcomms::SEQ_HASH && !router.hasSource(dead);
    r["partner"] = pairs.find(dead) >= 0;
    swapState(r.as<JsonObject>(), dead);
  }
  reply(r);
}

// {"cmd":"swap_check","dead":"a1b2c3d4","steps":[{"src":"a1b2c3d4","in":1,"presses":2}]} or
// {"cmd":"swap_check","dead":"...","switches":true} (done on this board's own switches in the last 3 minutes).
// The board checks the sequence against its own salted hash; the app never sees the answer key.
static void cmdSwapCheck(JsonDocument& d) {
  if (cmdVia != VIA_USB) return replyError("replace a board over the USB cable");
  uint32_t dead;
  if (!nodeVar(d["dead"], dead)) return replyError("dead must be the dead board's 8 hex character id");
  uint32_t now = millis();
  JsonDocument r;
  if (seqLock.locked(now)) {
    r["ok"] = false;
    r["error"] = "too many wrong tries: wait";
    swapState(r.as<JsonObject>(), dead);
    return reply(r);
  }
  uint8_t salt[16], hash[32];
  uint8_t st = seqFor(dead, salt, hash);
  if (st != ratcomms::SEQ_HASH) {
    memset(hash, 0, 32);
    return replyError(st == ratcomms::SEQ_NONE ? "this job has no pairing sequence" : "this board doesn't know the pairing sequence");
  }
  bool ok = false;
  if (d["switches"] | false) {
    // Done on our own switches: the board watched it itself, so it's no guess and isn't counted.
    ok = cfg.nIn > 0 && !router.hasSource(dead) && pairDoneAt && (int32_t)(now - pairDoneAt) < 180000;
    memset(hash, 0, 32);
    if (!ok) return replyError("do the pairing sequence on this board's switches first");
  } else {
    JsonArrayConst a = d["steps"];
    ratcomms::SeqStep stp[ratcomms::Combo::MAX];
    int n = 0;
    for (JsonObjectConst x : a) {
      if (n >= ratcomms::Combo::MAX) break;
      if (!nodeVar(x["src"], stp[n].src)) {
        memset(hash, 0, 32);
        return replyError("each step needs src, the board the input is on");
      }
      stp[n].in = x["in"] | 0;
      stp[n].presses = x["presses"] | 0;
      n++;
    }
    if (!n) {
      memset(hash, 0, 32);
      return replyError("no steps");
    }
    seqLock.tried();
    prefs.putUShort("sqf", seqLock.fails());  // counted before it's checked: a power cut can't undo it
    uint8_t got[32];
    ok = ratcomms::seqHash(salt, stp, n, got) && ratcomms::sameHash(got, hash);
    memset(got, 0, 32);
    memset(stp, 0, sizeof stp);
    seqLock.result(ok, now);
    prefs.putUShort("sqf", seqLock.fails());
    logLine(ok ? "Pairing sequence right: a dead board can be replaced for 3 minutes" : "Pairing sequence wrong");
  }
  memset(hash, 0, 32);
  if (ok) {
    swapUntil = (now + 180000) | 1;
    swapDead = dead;
    pairDoneAt = 0;
  }
  r["ok"] = ok;
  if (!ok) r["error"] = "wrong sequence";
  swapState(r.as<JsonObject>(), dead);
  reply(r);
}

// {"cmd":"swap_in","dead":"a1b2c3d4","key":hex}: the dead partner's place goes to a new board with this
// fresh key. The dead board's own copy of the old key stops working here. Answers the number the new
// board's messages must start above.
static void cmdSwapIn(JsonDocument& d) {
  if (cmdVia != VIA_USB) return replyError("replace a board over the USB cable");
  uint32_t dead;
  if (!nodeVar(d["dead"], dead)) return replyError("dead must be the dead board's 8 hex character id");
  if (!usesPairs() || cfg.hasOld) return replyError("move this job to separate keys first");
  if (pairs.find(dead) < 0) return replyError("that board isn't one of this board's partners");
  uint8_t salt[16], hash[32];
  uint8_t st = seqFor(dead, salt, hash);
  memset(hash, 0, 32);
  uint32_t now = millis();
  if (st == ratcomms::SEQ_HASH) {
    bool open = swapUntil && swapDead == dead && (int32_t)(swapUntil - now) > 0;
    if (!open) return replyError("enter the pairing sequence first");
  } else if (st == ratcomms::SEQ_NONE) {
    if (isVehicle()) return replyError("a vehicle without a pairing sequence can't swap a board: set it up again");
  } else {
    return replyError("this board hasn't heard the pairing sequence state from that board: set the job up again");
  }
  uint8_t k[32];
  if (!unhex(d["key"] | "", k, 32)) return replyError("key must be 64 hex characters");
  int at = -1;
  for (int i = 0; i < cfg.nPeers; i++)
    if (cfg.peers[i].node == dead) at = i;
  if (at < 0) {
    if (cfg.nPeers >= ratcomms::PairTable::MAX) {
      memset(k, 0, 32);
      return replyError("too many partners (16 at most)");
    }
    at = cfg.nPeers++;
    cfg.peers[at] = PeerCfg();
    cfg.peers[at].node = dead;
    cfg.peers[at].ch = pairs.at(pairs.find(dead)).ch;
  }
  memcpy(cfg.peers[at].key, k, 32);
  cfg.peers[at].hasKey = true;
  pairs.replace(dead, k);
  memset(k, 0, 32);
  saveConfig();
  swapUntil = 0;
  swapDead = 0;
  uint64_t floor = replay.last(dead);
  String rk = "rc" + idHex(dead);
  uint64_t ev = prefs.getULong64(rk.c_str(), 0);
  if (ev > floor) floor = ev;
  floor += 1;
  logLine("Board " + idHex(dead) + " replaced: its old key no longer works here");
  JsonDocument r;
  r["ok"] = true;
  r["node"] = idHex(nodeId);
  r["floor"] = String((unsigned long long)floor);
  r["ch"] = pairs.at(pairs.find(dead)).ch;  // our inputs the dead board acted on (we're its TX)
  reply(r);
}

// {"cmd":"missing"}: the missing partner alert. "min":15 sets the time (0 = off, 1-120), "forget":"a1b2c3d4" stops
// watching a board taken out of the group (until it's heard again), "away":300 tells the partners this board will be
// quiet on purpose for that many seconds (a firmware update is coming).
static void cmdMissing(JsonDocument& q) {
  uint32_t now = millis();
  if (!q["min"].isNull()) {
    int m = q["min"] | -2;
    if (m < 0 || m > 120) return replyError("min must be 0 (off) to 120");
    cfg.missingMin = (int16_t)m;
    saveConfig();
    applyMissing(now);
  }
  const char* f = q["forget"] | "";
  if (*f) {
    uint32_t id;
    if (!nodeArg(f, id)) return replyError("forget must be an 8 hex character node id");
    missingWatch.forget(id);
    saveMissingLeft();
  }
  if (!q["away"].isNull()) {
    int sec = q["away"] | 0;
    if (sec < 1 || sec > 3600) return replyError("away must be 1-3600 seconds");
    if (cfg.hasGroup && cfg.encrypt) {
      ratcomms::Message m;
      m.type = ratcomms::MSG_AWAY;
      m.age = (uint16_t)sec;
      sendMessage(m, 2, 1);
    }
  }
  JsonDocument d;
  d["ok"] = true;
  d["min"] = missingMinutes();
  d["set"] = cfg.missingMin >= 0;
  d["vehicle"] = vehicleJob();
  uint32_t ids[ratcomms::MissingWatch::MAX];
  int n = cfg.hasGroup ? missingNodes(ids, ratcomms::MissingWatch::MAX) : 0;
  JsonArray w = d["watching"].to<JsonArray>();
  for (int i = 0; i < n; i++) w.add(idHex(ids[i]));
  int nl = missingWatch.left(ids, ratcomms::MissingWatch::MAX);
  JsonArray l = d["left"].to<JsonArray>();
  for (int i = 0; i < nl; i++) l.add(idHex(ids[i]));
  missingJson(d, now);
  reply(d);
}

static void handleCommand(const String& line) {
  phoneUntil = millis() + 4000;
  usbHelloDone = true;  // the app has answered
  JsonDocument d;
  if (deserializeJson(d, line)) return replyError("bad json");
  String cmd = (const char*)(d["cmd"] | "");
  if (cmd == "info") return cmdInfo();
  if (cmd == "whoami") {
    JsonDocument r;
    r["ok"] = true;
    helloJson(r.to<JsonObject>());
    return reply(r);
  }
  if (cmd == "status") return cmdStatus();
  if (cmd == "probe") {
    peekStop();
    return cmdProbe();
  }
  if (cmd == "peek") return cmdPeek(d);
  if (cmd == "edges") return cmdEdges(d);
  if (cmd == "wiegand") return cmdWiegand(d);
  if (cmd == "peers") return cmdPeers();
  if (cmd == "linktest") return cmdLinkTest(d);
  if (cmd == "wiretest") return cmdWireTest(d);  // 0.39.0
  if (cmd == "wirestat") return cmdWireStat();
  if (cmd == "chanscan") return cmdChanScan(d);  // 0.41.0
  if (cmd == "chanstat") return cmdChanStat();
  if (cmd == "linkstat") return cmdLinkStat();
  if (cmd == "stats") return cmdStats(d);
  if (cmd == "partners") return cmdPartners(d);
  if (cmd == "drops") return cmdDrops();
  if (cmd == "crash") return cmdCrash();  // 0.40.0
  if (cmd == "ble_keep") return cmdBleKeep(d);
  if (cmd == "ble_off") return cmdBleOff(d);
  if (cmd == "ble_power") return cmdBlePower(d);  // 0.47.0
  if (cmd == "range") return cmdRange(d);
  if (cmd == "rangestat") return cmdRangeStat();
  if (cmd == "lt") return cmdLongTest(d);
  if (cmd == "light") {  // {"cmd":"light","quiet":15}: status light off for 15 s (the app repeats it); 0 = back now
    uint32_t s = d["quiet"] | 0;
    if (s > 60) s = 60;
    lightQuietUntil = s ? (millis() + s * 1000) | 1 : 0;
    if (s) missQuietUntil = (millis() + 60000) | 1;  // being set up: the missing partner light waits a minute after
    JsonDocument r;
    r["ok"] = true;
    return reply(r);
  }
  if (cmd == "blinkstat") {  // did the board we asked to blink answer?
    JsonDocument r;
    r["ok"] = true;
    r["node"] = idHex(blinkRec.node);
    r["got"] = blinkRec.got;
    r["waiting"] = blinkRec.left > 0;
    return reply(r);
  }
  if (cmd == "blink") {  // {"cmd":"blink"} this board, or {"cmd":"blink","node":"a1b2c3d4"} another one over the air; ms 1 = stop
    const char* nd = d["node"] | "";
    uint32_t ms = d["ms"] | 3000;
    if (ms > 60000) ms = 60000;
    if (ms < 1) ms = 1;
    uint8_t b[4];
    uint8_t rgb[3];
    bool coloured = parseRgb(d["rgb"] | "", rgb);  // {"rgb":"RRGGBB"}: strobe in this colour (the RX's in the app)
    if (!*nd || (unhex(nd, b, 4) && (((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3]) == nodeId)) {
      findBlinkUntil = (millis() + ms) | 1;
      memcpy(findRgb, rgb, 3);
    } else if (unhex(nd, b, 4)) {
      blinkRec = BlinkRec();
      blinkRec.node = ((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3];
      blinkRec.ms = (uint16_t)ms;
      blinkRec.seq = ++eventSeq ? eventSeq : ++eventSeq;  // 0 means "no answer wanted"
      blinkRec.left = quickLinkUp() ? 15 : 4;
      blinkRec.next = millis() + (quickLinkUp() ? 80 : 1500);
      blinkRec.hasRgb = coloured;
      if (coloured) for (int i = 0; i < 3; i++) blinkRec.rgb[i] = (uint8_t)(rgb[i] * 255 / 45);
      blinkSend();
    } else {
      return replyError("node must be 8 hex characters");
    }
    JsonDocument r;
    r["ok"] = true;
    return reply(r);
  }
  if (cmd == "selftest") return cmdSelftest();
  if (cmd == "survey") {
    setSurvey(d["on"] | true);
    if (d["clear"] | false) {
      portENTER_CRITICAL(&heardMux);
      nHeard = 0;
      portEXIT_CRITICAL(&heardMux);
    }
    return cmdPeers();
  }
  if (cmd == "wgtest") {  // listen to a reader on these pins without saving anything
    if (d["off"] | false) {
      wgListen(cfg.wgD0, cfg.wgD1);
    } else {
      int d0 = d["d0"] | -1, d1 = d["d1"] | -1;
      if (d0 < 0 || d1 < 0 || d0 == d1 || d0 >= 100 || d1 >= 100 || !ioExists(d0) || !ioExists(d1) ||
          pinForbidden(d0) || pinForbidden(d1))
        return replyError("pick two free GPIO pins");
      for (int i = 0; i < cfg.nIn; i++)
        if (cfg.in[i].pin == d0 || cfg.in[i].pin == d1) return replyError("that pin is an input");
      for (int i = 0; i < cfg.nOut; i++)
        if (cfg.out[i].pin == d0 || cfg.out[i].pin == d1) return replyError("that pin is an output");
      wgListen(d0, d1);
    }
    JsonDocument r;
    r["ok"] = true;
    r["seq"] = wgSeq;
    return reply(r);
  }
  if (cmd == "pulse" && (d["hold"] | false)) {  // hold to test: runs until pulse_stop, or ms (at most 2 s)
    String err = holdPin(d["pin"] | -1, (d["level"] | 1) != 0, d["ms"] | 1000, d["col"] | 0, d["rate"] | 0);
    if (err.length()) return replyError(err);
    JsonDocument r;
    r["ok"] = true;
    return reply(r);
  }
  if (cmd == "pulse_stop") {
    holdEnd();
    JsonDocument r;
    r["ok"] = true;
    return reply(r);
  }
  if (cmd == "pulse") {  // relay finder: {"cmd":"pulse","pin":5,"level":1,"ms":300}
    String err = pulsePin(d["pin"] | -1, (d["level"] | 1) != 0, d["ms"] | 300, d["col"] | 0, d["rate"] | 0);
    if (err.length()) return replyError(err);
    JsonDocument r;
    r["ok"] = true;
    return reply(r);
  }
  if (cmd == "keys") return cmdKeys(d);
  if (cmd == "missing") return cmdMissing(d);
  if (cmd == "lr") {  // {"cmd":"lr","on":true}: ESP-NOW long range mode for this board's sending. {"cmd":"lr"} says how it is
    if (!d["on"].isNull()) {
      cfg.lr = d["on"] | false;
      saveConfig();
      applyRate();
    }
    JsonDocument r;
    r["ok"] = true;
    lrJson(r.as<JsonObject>());
    return reply(r);
  }
  if (cmd == "radio") return cmdRadio(d);
  if (cmd == "lora") return cmdLora(d);           // LoRa settings for the whole group (item 32)
  if (cmd == "radio_off") return cmdRadioOff(d);  // a radio off for a time (item 32)
  if (cmd.startsWith("ota_")) return cmdOta(cmd, d);
  if (cmd == "via" || cmd == "via_state") return cmdThrough(cmd, d);  // 0.49.0: a command for another board
  if (cmd.startsWith("rx_ota_")) return cmdRxOta(cmd, d);  // item 50: update an RX through this board
  if (cmd == "bt_resume") return cmdBtResume();  // "Resume link" (item 30)
  if (cmd == "adc") {  // {"cmd":"adc","pin":4}: what an analogue pin measures now, mV (item 47: scaling a reading)
    int pin = d["pin"] | -1;
    if (pin < 1 || pin > 10) return replyError("an analogue pin is GPIO 1-10");
    bool mine = bpAnalog(pin);  // one of the board's real analog inputs, or a pin a reading already uses
    for (int i = 0; i < cfg.nAn; i++) mine |= cfg.an[i].pin == pin;
    if (!mine) return replyError("that isn't one of this board's analog inputs");
    int32_t mv = 0;
    for (int k = 0; k < 8; k++) mv += analogReadMilliVolts(pin);
    JsonDocument r;
    r["ok"] = true;
    r["mv"] = mv / 8;
    return reply(r);
  }  // firmware update through the running firmware (item 33)
  if (cmd == "ctl") {  // {"cmd":"ctl"}: gateways this TX knows; {"cmd":"ctl","node":"..","on":true}: may that one ask it to switch outputs?
    if (isGateway()) return replyError("connect to the TX for this");
    if (!d["node"].isNull()) {
      uint8_t b[4];
      if (!unhex(d["node"] | "", b, 4)) return replyError("node must be 8 hex characters");
      uint32_t gw = ((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3];
      bool on = d["on"] | false;
      if (on && isVehicle()) return replyError("never on a vehicle");
      if (on && !cfg.encrypt) return replyError("this group isn't encrypted");
      if (on && !gwPartner(gw)) return replyError("that board isn't a gateway this TX has heard");
      if (cfg.role == "RX") return replyError("connect to the TX for this");
      ctlSet(gw, on);
      logLine(String(on ? "Gateway " : "Gateway ") + idHex(gw) + (on ? " may ask for outputs" : " may not ask for outputs any more"));
    }
    JsonDocument r;
    r["ok"] = true;
    JsonArray a = r["gateways"].to<JsonArray>();
    for (int i = 0; i < nGw; i++) {
      JsonObject x = a.add<JsonObject>();
      x["node"] = idHex(gwNodes[i]);
      x["control"] = ctlAllowed(gwNodes[i]);
    }
    return reply(r);
  }
  if (cmd == "gw" || cmd.startsWith("gw_")) {  // the gateway's own page (0.43.0)
    if (!isGateway()) return replyError("this board isn't a gateway");
    JsonDocument r;
    const char* e = gwCmd(d, r);
    if (e) return replyError(e);
    r["ok"] = true;
    return reply(r);
  }
  if (cmd == "time") return cmdTime(d);  // the phone sets the clock (0.36.0)
  if (cmd == "board") {  // board profile (0.36.0): USB only, it changes which pins the board uses
    if (cmdVia != VIA_USB) return replyError("change the board profile over the USB cable");
    return cmdBoard(d);
  }
  if (cmd == "rules") {  // the Rules page (0.36.0): only the rules, readings and the input sequence change
    JsonDocument full;
    JsonObject o = full.to<JsonObject>();
    configToJson(o, true);
    if (!d["map"].isNull()) o["map"] = d["map"];
    if (!d["analog"].isNull()) o["analog"] = d["analog"];
    if (!d["seq_in"].isNull()) o["seq_in"] = d["seq_in"];
    if (!d["arm"].isNull()) o["arm"] = d["arm"];
    if (!d["sched"].isNull()) o["sched"] = d["sched"];
    static Config next;
    next = cfg;
    String err = configFromJson(o, next);
    if (err.length()) return replyError(err);
    cfg = next;
    saveConfig();
    applyConfig();
    JsonDocument r;
    r["ok"] = true;
    r["rules"] = cfg.nMap;
    return reply(r);
  }
  if (cmd == "radiostat") return cmdRadioStat();
  if (cmd == "swap_info") return cmdSwapInfo(d);
  if (cmd == "swap_check") return cmdSwapCheck(d);
  if (cmd == "swap_in") return cmdSwapIn(d);
  if (cmd == "config") {
    peekStop();
    static Config next;  // off the stack
    next = cfg;
    String err = configFromJson(d["config"].as<JsonObjectConst>(), next);
    if (!err.length()) err = parseCards(d["config"]["cards"]);
    if (err.length()) return replyError(err);
    bool channelChanged = next.channel != cfg.channel;
    if (memcmp(next.group, cfg.group, 4) != 0 || next.hasGroup != cfg.hasGroup) {  // different partners now
      partners.clear();
      prefs.remove("pl");
      prefs.remove("sqh");
      prefs.remove("mleft");
      if (lt.state == LT_RUNNING) ltEnd(LT_STOPPED, millis());
    }
    cfg = next;
    saveConfig();
    commitCards();
#if defined(RC_UART0_HELLO) && ARDUINO_USB_CDC_ON_BOOT
    if (uart0Up && !uart0Fits()) {  // the setup now uses its pins
      Serial0.end();
      uart0Up = false;
    }
#endif
    applyConfig();
    wgListen(cfg.wgD0, cfg.wgD1);
    startLora();
    startWired();
    applyRate();  // long range mode on or off, and a board that now runs a starter goes back to normal
    if (channelChanged) {
      esp_now_deinit();
      espnowReady = false;
      startRadio();
    }
    JsonDocument r;
    r["ok"] = true;
    r["node"] = idHex(nodeId);
    return reply(r);
  }
  if (cmd == "set") {  // change only the pairing lock, Ghost Start, sequences and/or the Bluetooth link: {"cmd":"set","pair_lock":true,"ghost":{...},"combos":{...},"bt":true}
    JsonDocument full;
    JsonObject o = full.to<JsonObject>();
    configToJson(o, true);
    if (!d["pair_lock"].isNull()) o["pair_lock"] = d["pair_lock"].as<bool>();
    if (!d["ghost"].isNull()) o["ghost"] = d["ghost"];
    if (!d["combos"].isNull()) o["combos"] = d["combos"];
    if (!d["bt"].isNull()) o["bt"] = d["bt"].as<bool>();  // the Bluetooth link on or off, from the next power-up (item 30)
    static Config next;
    next = cfg;
    String err = configFromJson(o, next);
    if (err.length()) return replyError(err);
    cfg = next;
    saveConfig();
    applyConfig();
    if (!d["combos"].isNull()) seqTell(0);  // the RXs keep the pairing sequence's hash up to date
    JsonDocument r;
    r["ok"] = true;
    r["pair_lock"] = cfg.pairLock;
    return reply(r);
  }
  if (cmd == "out") {  // test an output from the app: {"cmd":"out","ch":1,"on":true,"ms":500}
    int ch = d["ch"] | 0;
    bool found = false;
    for (int i = 0; i < cfg.nOut; i++) found |= cfg.out[i].ch == ch;
    if (!found) return replyError("no such output");
    testOn[ch] = d["on"] | true;
    uint32_t ms = d["ms"] | 500;
    testUntil[ch] = (millis() + ms) | 1;
    if (testOn[ch]) outLog.asked(ch, ratcomms::OutLog::BY_APP, 0, 0, millis());
    JsonDocument r;
    r["ok"] = true;
    return reply(r);
  }
  if (cmd == "reset") {
    // Wipe: settings, access cards, paired rider phones, stats and the long test log. The message
    // counter (ctr) stays, so nothing sent before the wipe can ever be played back to this board.
    // Partners, sequence hashes and the swap tries count stay out of it only where noted: "sqf" (wrong
    // sequence tries) stays, so a wipe doesn't reset the wait.
    if (cfg.hasGroup && cfg.encrypt) {  // tell the partners it left, so none of them warns that it's missing
      ratcomms::Message m;
      m.type = ratcomms::MSG_AWAY;
      m.age = ratcomms::MissingWatch::AWAY_LEFT;
      sendMessage(m, 3, 1);
    }
    static const char* WIPE[] = {"cfg", "cfgb", "cards", "phones", "life", "drops", "rst", "ltm", "lts", "pl", "sqh", "sqsalt", "mleft", "gwn", "gwc", "crd", "blepw", "blekeep"};
    for (const char* k : WIPE) prefs.remove(k);
    if (ltMount())
      for (const char* f : {LT_HEAD_F, LT_ROWS_F, LT_GAPS_F, LT_HEALTH_F, LT_EVENTS_F}) LittleFS.remove(f);
    gwWipe();
    rtcMagic = 0;  // stats start again from nothing, not from this run's uptime
    JsonDocument r;
    r["ok"] = true;
    reply(r);
    if (piped) {  // the answer still has to go back through the other board
      restartAt = (millis() + 2500) | 1;
      return;
    }
    delay(100);
    ESP.restart();
  }
  if (cmd == "reboot_node") {  // {"cmd":"reboot_node","node":"a1b2c3d4"}: ask another board to restart (0.33.0)
    const char* nd = d["node"] | "";
    uint8_t b[4];
    if (!unhex(nd, b, 4)) return replyError("node must be 8 hex characters");
    uint32_t to = ((uint32_t)b[0] << 24) | ((uint32_t)b[1] << 16) | ((uint32_t)b[2] << 8) | b[3];
    if (to == nodeId) return replyError("that's this board: use reboot");
    if (!cfg.hasGroup) return replyError("this board isn't in a group yet");
    if (!cfg.encrypt) return replyError("This group isn't encrypted, so the other boards can't be told");
    if (usesPairs() && !cfg.hasOld) {  // separate keys: only a board it shares a key with can be told
      uint8_t k[32];
      bool can = pairs.keyFor(to, k);
      memset(k, 0, sizeof k);
      if (!can) return replyError("This board doesn't talk to that one directly. Connect to a board it's paired with, like its TX, and restart it from there");
    }
    restartRec = BlinkRec();
    restartRec.node = to;
    restartRec.seq = ++eventSeq ? eventSeq : ++eventSeq;  // 0 is never used
    restartRec.left = quickLinkUp() ? 15 : 4;
    restartRec.next = millis() + (quickLinkUp() ? 80 : 1500);
    restartSend();
    JsonDocument r;
    r["ok"] = true;
    return reply(r);
  }
  if (cmd == "rebootstat") {  // did the board we asked to restart answer?
    JsonDocument r;
    r["ok"] = true;
    r["node"] = idHex(restartRec.node);
    r["got"] = restartRec.got;
    r["waiting"] = restartRec.left > 0;
    return reply(r);
  }
  if (cmd == "reboot") {
    JsonDocument r;
    r["ok"] = true;
    reply(r);
    if (piped) {  // the answer still has to go back through the other board
      restartAt = (millis() + 2500) | 1;
      return;
    }
    delay(100);
    ESP.restart();
  }
  replyError("unknown command");
}

static bool comboRead(const ratcomms::ComboRef& r, bool& on) {
  uint16_t m;
  if (r.src == nodeId) m = inputMaskRaw();
  else if (!router.inputs(r.src, m)) return false;
  on = (m >> (r.in - 1)) & 1;
  return true;
}

static void clearPhones() {
  nPhones = 0;
  savePhones();
  rideEnd();
  pairUntil = 0;
  logLine("Reset combo: paired phones cleared");
}

// Switch sequences on the site's own inputs. No BOOT button: it's sealed away on installed boards.
static void comboPoll(uint32_t now) {
  if (!cfg.hasGroup || claimMode || quiet()) return;
  for (int k = 0; k < N_COMBO; k++) {
    if (!comboWatch[k].update(now, comboRead)) continue;
    if (k == 3) {
      btPauseGroup(now, "the Interrupt Bluetooth comms sequence");  // item 30
    } else if (k == 0) {
      ghostUntil = (now + cfg.ghostMs) | 1;  // no light, no sound: a wrong sequence just does nothing
    } else if (k == 1) {
      pairUntil = (now + 180000) | 1;
      pairDoneAt = now | 1;  // also lets the app replace a dead board from this one for 3 minutes
      logLine("Pairing sequence: pairing open for 3 minutes");
    } else if (k == 2) {
      clearPhones();
    }
  }
  // A switch sequence that switches outputs (0.36.0): its virtual input goes out like a real one.
  if (cfg.seqCh && seqWatch.update(now, comboRead)) {
    seqUntil = (now + cfg.seqMs) | 1;
    logLine("Switch sequence done: input " + String(cfg.seqCh) + " on");
  }
  static bool seqWas = false;
  bool seqOn = cfg.seqCh && seqActive();
  if (seqOn != seqWas) {
    seqWas = seqOn;
    sendInputEvent(cfg.seqCh, seqOn, now);
  }
  if (!seqOn) seqUntil = 0;
  if (pairUntil && (int32_t)(now - pairUntil) > 0) {
    pairUntil = 0;
    logLine("Pairing closed");
  }
  if (ghostUntil && (int32_t)(now - ghostUntil) > 0) ghostUntil = 0;
}

static void pollPort(Stream& port, String& line) {
  while (port.available()) {
    char c = (char)port.read();
    if (c == '\n' || c == '\r') {
      line.trim();
      if (line.startsWith("{")) {
        usbPort = &port;
        handleCommand(line);
        usbPort = &Serial;
      }
      line = "";
    } else if (line.length() < 16384) {  // vehicle setups make long config lines
      line += c;
    }
  }
}

static void pollSerial() {
  static String line;
  pollPort(Serial, line);
#if defined(RC_UART0_HELLO) && ARDUINO_USB_CDC_ON_BOOT
  static String line0;
  if (uart0Up) pollPort(Serial0, line0);
#endif
}

#if defined(RC_UART0_HELLO) && ARDUINO_USB_CDC_ON_BOOT
static void startUart0() {
  if (!uart0Fits()) return;
  Serial0.begin(115200);
  uart0Up = true;
}
#endif

// ---------- the whole group's radio settings at once, and finding the group again (0.34.0, radio.h) ----------
static ratcomms::QuickPartners pals;  // partners heard over normal wireless on this board's own channel (kept in flash)
static uint8_t quickGroup[4];          // ...for this group
static bool quickRead = false;
static uint32_t movedAt = 0;           // switched channel or long range with the whole group (0 = not this power-up)
static uint32_t searchHoldUntil = 0;   // an input just changed here: stay home so its resends reach the others

static void quickSave() {
  uint32_t n[ratcomms::QuickPartners::MAX];
  for (int i = 0; i < pals.count(); i++) n[i] = pals.node(i);
  memcpy(quickGroup, cfg.group, 4);
  prefs.putBytes("qgrp", quickGroup, 4);
  if (pals.count()) prefs.putBytes("qnodes", n, pals.count() * 4);
  else prefs.remove("qnodes");
}

// The list belongs to one group: a board set up for another group starts again.
static bool quickReady() {
  if (!cfg.hasGroup) return false;
  if (!quickRead) {
    quickRead = true;
    uint32_t n[ratcomms::QuickPartners::MAX];
    size_t nb = prefs.getBytesLength("qnodes");
    if (prefs.getBytes("qgrp", quickGroup, 4) == 4 && !memcmp(quickGroup, cfg.group, 4) && nb && nb % 4 == 0 && nb <= sizeof n) {
      prefs.getBytes("qnodes", n, nb);
      pals.load(n, nb / 4);
    }
  }
  if (memcmp(quickGroup, cfg.group, 4)) {
    pals.clear();
    memcpy(quickGroup, cfg.group, 4);
  }
  return true;
}

static void quickHeard(uint32_t node, uint8_t ch, uint32_t now) {
  if (!quickReady()) return;
  if (chanSearch.searching()) {
    if (pals.has(node)) chanSearch.heard(node, ch);
    return;
  }
  if (ch != cfg.channel) return;  // a frame from before a switch
  if (pals.heard(node, now)) quickSave();
}

static void quickLeft(uint32_t node) {
  if (quickReady() && pals.drop(node)) quickSave();
}

static void tuneRadio(uint8_t ch) {
  if (!espnowReady || ch < 1 || ch > ratcomms::CHANNEL_MAX) return;
  esp_wifi_set_channel(ch, WIFI_SECOND_CHAN_NONE);
  radioChan = ch;
}

// Switch this board's own settings, and keep them.
static void applyRadio(uint8_t ch, uint8_t lr, const char* why) {
  String s;
  if (ch && ch != cfg.channel) {
    cfg.channel = ch;
    tuneRadio(ch);
    movedAt = millis() | 1;
    s += " channel " + String(ch);
  }
  if (lr != ratcomms::RADIO_LR_KEEP && (lr == 1) != cfg.lr) {
    cfg.lr = lr == 1;
    applyRate();
    s += cfg.lr ? " long range on" : " long range off";
  }
  if (!s.length()) return;
  saveConfig();
  logLine(String("Radio:") + s + " (" + why + ")");
}

// Nothing else needs the radio right now, and this board knows partners it has heard over normal wireless. Not for
// 10 minutes after the whole group moved: the boards that moved on purpose wait for the ones left behind to find them.
static bool searchAllowed(uint32_t now) {
  if (!useEspNow() || !espnowReady || !quickReady() || !pals.count()) return false;
  if (movedAt && now - movedAt < 600000) return false;
  if (surveying || rangeJob.busy() || rangeApOn || lt.state == LT_RUNNING) return false;
  if (radioJob.state() == ratcomms::RadioJob::ASKING || radioWait.pending()) return false;
  if (chanBusy()) return false;  // the quietest-channel check (0.41.0)
  if (testHeardAt && now - testHeardAt < 30000) return false;
  if (searchHoldUntil && (int32_t)(searchHoldUntil - now) > 0) return false;
  return true;
}

// Only look when there's nothing to lose by leaving: it hears none of its partners, or the board its outputs follow
// is missing. A TX that still hears one RX never leaves its channel, so a press always reaches that RX.
static bool searchWanted(uint32_t now) {
  if (!pals.count()) return false;
  if (!pals.heardNow(now)) return true;
  for (int i = 0; i < pals.count(); i++)
    if (pals.missing(i, now) && router.hasSource(pals.node(i))) return true;
  return false;
}


static void applyLora(const LoraSet& l, const char* why) {
  if (!l.any()) return;
  String s;
  if (l.khz && fabsf(cfg.loraFreq - l.khz / 1000.0f) > 0.0005f) {
    cfg.loraFreq = l.khz / 1000.0f;
    s += " " + String(cfg.loraFreq, 3) + " MHz";
  }
  if (l.sf && l.sf != cfg.loraSf) {
    cfg.loraSf = l.sf;
    s += " SF" + String(l.sf);
  }
  if (l.dbm && l.dbm != cfg.loraPower) {
    cfg.loraPower = l.dbm;
    s += " " + String(l.dbm) + " dBm";
  }
  if (!s.length()) return;
  saveConfig();
  startLora();
  logLine(String("LoRa:") + s + " (" + why + ")");
}

static void radioPoll(uint32_t now) {
  bool quick, slow, done;
  radioJob.due(now, quick, slow);
  if (quick || slow) {
    ratcomms::Message m;
    m.type = ratcomms::MSG_RADIO;
    m.to = 0;
    m.eventSeq = radioJob.seq();
    m.channel = radioJob.channel();
    m.value = radioJob.lr();
    m.age = (uint16_t)radioJob.leftMs(now);
    m.loraKhz = jobLora.khz;
    m.loraSf = jobLora.sf;
    m.loraDbm = jobLora.dbm;
    sendMessage(m, quick ? 1 : 0, slow ? 1 : 0);
  }
  if (radioJob.finish(now, done)) {
    applyRadio(radioJob.channel(), radioJob.lr(), "the whole group, from the app");
    applyLora(jobLora, "the whole group, from the app");
    jobLora = LoraSet();
  } else if (done) {
    logLine("Radio: no other board answered, so nothing changed");
    jobLora = LoraSet();
  }
  uint8_t ch, lr;
  if (radioWait.due(now, ch, lr)) {
    applyRadio(ch, lr, "the whole group moved");
    applyLora(waitLora, "the whole group moved");
    waitLora = LoraSet();
  }

  bool ok = searchAllowed(now);
  ratcomms::ChannelSearch::Step st = chanSearch.poll(now, ok, cfg.channel, ok && searchWanted(now), pals.heardNow(now));
  if (st.tune) tuneRadio(st.tune);
  if (st.hello) {  // anyone of the group on this channel answers with a fresh frame
    ratcomms::Message m;
    m.type = ratcomms::MSG_HELLO;
    m.nonce = bootNonce;
    sendMessage(m, 1, 0);
  }
  if (st.moved) {
    cfg.channel = st.moved;
    saveConfig();
    logLine("Found its partners on channel " + String(st.moved) + ", so moved there");
  } else if (st.ended && chanSearch.looks() <= 3) {
    logLine("Looked for a missing partner on the other channels: still on channel " + String(cfg.channel));
  }
}

// ---------- which channel is quietest (0.41.0) ----------
static ratcomms::ChanAsk chanAsk;
static uint32_t chanFor = 0;       // checking for this board (0 = for the phone connected here)
static uint16_t chanForSeq = 0;
static bool chanStopped = false;   // the phone's check was cut short by a switch or something else that needs the radio

static void chanFilter(bool all) {  // while checking, everyone's traffic counts, not only the frames we time signals with
  wifi_promiscuous_filter_t flt;
  flt.filter_mask = all ? WIFI_PROMIS_FILTER_MASK_MGMT | WIFI_PROMIS_FILTER_MASK_DATA : WIFI_PROMIS_FILTER_MASK_MGMT;
  esp_wifi_set_promiscuous_filter(&flt);
}
static void chanHome() {
  portENTER_CRITICAL(&chanMux);
  bool go = chanScan.pullHome(millis());
  portEXIT_CRITICAL(&chanMux);
  if (go) tuneRadio(cfg.channel);
}
static bool chanBusy() { return chanScan.running() || chanAsk.running(); }

// Why it can't check now, or null. Something held on (a starter, a brake) is never risked.
static const char* chanWhyNot(uint32_t now) {
  if (!useEspNow() || !espnowReady) return "this board doesn't use normal wireless, or it's off";
  if (surveying) return "the site survey is running";
  if (rangeJob.busy() || rangeApOn) return "it's measuring the distance";
  if (lt.state == LT_RUNNING) return "a link test is running";
  if (testHeardAt && now - testHeardAt < 5000) return "a link test is running";
  if (radioJob.state() == ratcomms::RadioJob::ASKING || radioWait.pending() || chanSearch.searching()) return "a channel change is on its way";
  if (otaAny() || relayRunning()) return "a firmware update is running";
  for (int i = 0; i < cfg.nIn; i++)
    if ((cfg.in[i].fast || cfg.in[i].prio) && inState[i]) return "a switch is being held";
  return nullptr;
}
static void chanStart(uint32_t now) {
  sniffOn();
  chanFilter(true);
  portENTER_CRITICAL(&chanMux);
  chanScan.start(cfg.channel, now);
  portEXIT_CRITICAL(&chanMux);
}
static void chanCut(uint32_t now) {
  if (!chanScan.running()) return;
  portENTER_CRITICAL(&chanMux);
  bool go = chanScan.stop(now);
  portEXIT_CRITICAL(&chanMux);
  if (go) tuneRadio(cfg.channel);
  chanFilter(false);
}
static void chanSay(uint32_t to, uint16_t seq, uint8_t step) {
  ratcomms::Message m;
  m.type = ratcomms::MSG_CHSCAN;
  m.to = to;
  m.eventSeq = seq;
  m.value = step;
  if (step == ratcomms::CH_RESULT)
    for (uint8_t c = 1; c <= ratcomms::CHANNEL_MAX; c++) {
      m.chBusy[c - 1] = chanScan.busy(c);
      m.chNets[c - 1] = chanScan.networks(c);
    }
  sendMessage(m, 1, 0);
}
// A switch was pressed here, or arrived from another board: this board's check is over at once.
static void chanSwitch(uint32_t now) {
  if (!chanScan.running()) return;
  if (!chanFor) chanStopped = true;
  chanCut(now);
}

static void chanOnMsg(uint32_t from, const ratcomms::Message& m, uint32_t now) {
  if (m.value == ratcomms::CH_ASK) {
    if (from == chanFor && m.eventSeq == chanForSeq && chanScan.state() != ratcomms::ChanScan::NONE) {  // asked again: how it's going
      return chanSay(from, m.eventSeq, chanScan.running() ? ratcomms::CH_WORKING
                     : chanScan.state() == ratcomms::ChanScan::DONE ? ratcomms::CH_RESULT : ratcomms::CH_STOPPED);
    }
    if (chanBusy() || chanWhyNot(now)) return chanSay(from, m.eventSeq, ratcomms::CH_BUSY);
    chanFor = from;
    chanForSeq = m.eventSeq;
    chanStart(now);
    return chanSay(from, m.eventSeq, ratcomms::CH_WORKING);
  }
  if (m.value == ratcomms::CH_STOP) {
    if (from == chanFor && m.eventSeq == chanForSeq) chanCut(now);
    return;
  }
  chanAsk.answer(from, m.eventSeq, m.value, m.chBusy, m.chNets, now);
}

static void chanPoll(uint32_t now) {
  if (chanScan.running()) {
    if (chanWhyNot(now)) {
      if (!chanFor) chanStopped = true;
      chanCut(now);
    } else {
      portENTER_CRITICAL(&chanMux);
      uint8_t ch = chanScan.poll(now);
      portEXIT_CRITICAL(&chanMux);
      if (ch) tuneRadio(ch);
      if (!chanScan.running()) chanFilter(false);
    }
  }
  if (!chanFor && chanAsk.running() && !chanScan.running()) chanAsk.selfDone(chanScan.state() == ratcomms::ChanScan::DONE, now);  // only counts once
  uint32_t to;
  if (chanAsk.due(now, to)) chanSay(to, chanAsk.seq(), ratcomms::CH_ASK);
}

// {"cmd":"chanscan"}: listen on channels 1-13 here, then ask each partner heard right now to do the same, one at a time. Moves nobody.
// {"cmd":"chanscan","stop":true}: enough.
static void cmdChanScan(JsonDocument& q) {
  uint32_t now = millis();
  JsonDocument r;
  r["ok"] = true;
  if (q["stop"] | false) {
    if (!chanFor) chanCut(now);
    uint32_t t = chanAsk.stop();
    if (t) chanSay(t, chanAsk.seq(), ratcomms::CH_STOP);
    chanStopped = true;
    return reply(r);
  }
  if (!cfg.hasGroup) return replyError("this board isn't in a group yet");
  if (chanBusy()) return replyError("it's already checking the channels");
  const char* no = chanWhyNot(now);
  if (no) return replyError(no);
  uint32_t ps[ratcomms::ChanAsk::MAX];
  int n = 0;
  if (cfg.encrypt)
    for (int i = 0; i < partners.count() && n < ratcomms::ChanAsk::MAX; i++)
      if (!partners.gone(partners.at(i), now) && partners.at(i).quick) ps[n++] = partners.at(i).node;
  uint16_t seq = (uint16_t)esp_random();
  chanFor = 0;
  chanStopped = false;
  chanAsk.start(seq ? seq : 1, ps, n);
  chanStart(now);
  r["boards"] = n + 1;
  reply(r);
}

// {"cmd":"chanstat"}: "state": none, running, done or stopped; "channel": the group's now; per board how busy (0-100) and how many
// networks each channel has, 1 to 13. This board comes first.
static void cmdChanStat() {
  JsonDocument r;
  r["ok"] = true;
  bool mine = !chanFor && chanScan.state() != ratcomms::ChanScan::NONE;
  r["state"] = !mine ? "none" : chanBusy() ? "running" : chanStopped || chanScan.state() != ratcomms::ChanScan::DONE ? "stopped" : "done";
  r["channel"] = cfg.channel;
  if (mine) {
    static const char* const S[] = {"waiting", "checking", "done", "unheard", "busy", "stopped"};
    r["percent"] = chanScan.percent();
    JsonArray bs = r["boards"].to<JsonArray>();
    JsonObject me = bs.add<JsonObject>();
    me["node"] = idHex(nodeId);
    me["state"] = chanScan.running() ? "checking" : chanScan.state() == ratcomms::ChanScan::DONE ? "done" : "stopped";
    if (chanScan.state() == ratcomms::ChanScan::DONE) {
      JsonArray b = me["busy"].to<JsonArray>(), n = me["nets"].to<JsonArray>();
      for (uint8_t c = 1; c <= ratcomms::CHANNEL_MAX; c++) {
        b.add(chanScan.busy(c));
        n.add(chanScan.networks(c));
      }
    }
    for (int i = 0; i < chanAsk.count(); i++) {
      JsonObject x = bs.add<JsonObject>();
      x["node"] = idHex(chanAsk.node(i));
      x["state"] = S[chanAsk.state(i)];
      if (chanAsk.state(i) != ratcomms::ChanAsk::DONE) continue;
      JsonArray b = x["busy"].to<JsonArray>(), n = x["nets"].to<JsonArray>();
      for (uint8_t c = 1; c <= ratcomms::CHANNEL_MAX; c++) {
        b.add(chanAsk.busy(i, c));
        n.add(chanAsk.networks(i, c));
      }
    }
  }
  reply(r);
}

// {"cmd":"radio","channel":6,"lr":true}: the whole group switches together in a few seconds (0.34.0). Every partner
// heard right now is asked; a board that misses it finds the group by itself. Over USB or Bluetooth.
static void cmdRadio(JsonDocument& q) {
  if (!cfg.hasGroup) return replyError("this board isn't in a group yet");
  if (!useEspNow()) return replyError("this board doesn't use normal wireless");
  int ch = q["channel"] | 0;
  if (ch < 0 || ch > ratcomms::CHANNEL_MAX) return replyError("channel must be 1-13");
  uint8_t lr = q["lr"].isNull() ? ratcomms::RADIO_LR_KEEP : ((q["lr"] | false) ? 1 : 0);
  if (ch == cfg.channel) ch = 0;
  if (lr != ratcomms::RADIO_LR_KEEP && (lr == 1) == cfg.lr) lr = ratcomms::RADIO_LR_KEEP;
  if (radioJob.state() == ratcomms::RadioJob::ASKING || radioWait.pending()) return replyError("a change is already on its way: wait a few seconds");
  if (rangeJob.busy()) return replyError("it's measuring the distance: wait for that to finish");
  if (chanBusy()) return replyError("it's checking the channels: wait for that to finish");
  JsonDocument r;
  r["ok"] = true;
  if (!ch && lr == ratcomms::RADIO_LR_KEEP) {
    r["nothing"] = true;
    return reply(r);
  }
  uint32_t now = millis(), ex[ratcomms::RadioJob::MAX];
  int n = 0;
  JsonDocument olds;
  JsonArray old = olds.to<JsonArray>();
  for (int i = 0; i < partners.count(); i++) {
    const ratcomms::Partner& p = partners.at(i);
    if (partners.gone(p, now)) continue;
    // Older firmware never hears about a new channel and can't look for one: it would be left behind.
    if (ch && (!p.ext || !(p.flags & ratcomms::HB_RADIO))) old.add(idHex(p.node));
    else if (n < ratcomms::RadioJob::MAX) ex[n++] = p.node;
  }
  if (old.size()) {
    JsonDocument e;
    e["ok"] = false;
    e["error"] = "older firmware on another board: it can't follow a channel change";
    e["old"] = old;
    return reply(e);
  }
  if (n && !cfg.encrypt) return replyError("This group isn't encrypted, so the other boards can't be told");
  uint16_t seq = (uint16_t)esp_random();
  radioJob.start(seq ? seq : 1, (uint8_t)ch, lr, ex, n, now);
  r["in_ms"] = radioJob.leftMs(now);
  JsonArray a = r["asked"].to<JsonArray>();
  for (int i = 0; i < radioJob.count(); i++) a.add(idHex(radioJob.node(i)));
  if (ch) r["channel"] = ch;
  if (lr != ratcomms::RADIO_LR_KEEP) r["lr"] = lr == 1;
  logLine(String("Radio: asking the group to move") + (ch ? " to channel " + String(ch) : String("")) +
          (lr == ratcomms::RADIO_LR_KEEP ? "" : lr ? ", long range on" : ", long range off"));
  reply(r);
}

// {"cmd":"lora","freq":915.2,"sf":10,"power":17}: LoRa settings for the whole group at once (item 32). Leave any out to
// keep it. Every partner heard right now is asked, by every link, and all switch together, the same way as a channel
// change. A partner on older firmware would be left behind on the old settings, so it's refused then, naming it.
static void cmdLora(JsonDocument& q) {
  if (!cfg.hasGroup) return replyError("this board isn't in a group yet");
  if (!useLora()) return replyError("this board doesn't use LoRa");
  if (!cfg.encrypt) return replyError("This group isn't encrypted, so the other boards can't be told");
  LoraSet l;
  if (!q["freq"].isNull()) {
    float f = q["freq"] | 0.0f;
    if (f < 137.0f || f > 1020.0f) return replyError("LoRa frequency must be 137-1020 MHz");
    l.khz = (uint32_t)lroundf(f * 1000.0f);
    if (fabsf(cfg.loraFreq - f) < 0.0005f) l.khz = 0;
  }
  if (!q["sf"].isNull()) {
    int sf = q["sf"] | 0;
    if (sf < 7 || sf > 12) return replyError("LoRa spreading factor must be 7-12");
    if (sf != cfg.loraSf) l.sf = (uint8_t)sf;
  }
  if (!q["power"].isNull()) {
    int p = q["power"] | 0;
    if (p < -9 || p > 22 || p == 0) return replyError("LoRa power must be -9 to 22 dBm (not 0)");
    if (p != cfg.loraPower) l.dbm = (int8_t)p;
  }
  if (radioJob.state() == ratcomms::RadioJob::ASKING || radioWait.pending()) return replyError("a change is already on its way: wait a few seconds");
  JsonDocument r;
  r["ok"] = true;
  if (!l.any()) {
    r["nothing"] = true;
    return reply(r);
  }
  uint32_t now = millis(), ex[ratcomms::RadioJob::MAX];
  int n = 0;
  JsonDocument olds;
  JsonArray old = olds.to<JsonArray>();
  for (int i = 0; i < partners.count(); i++) {
    const ratcomms::Partner& p = partners.at(i);
    if (partners.gone(p, now)) continue;
    if (!(p.flags2 & ratcomms::HB2_RADIO_OFF)) old.add(idHex(p.node));
    else if (n < ratcomms::RadioJob::MAX) ex[n++] = p.node;
  }
  if (old.size()) {
    JsonDocument e;
    e["ok"] = false;
    e["error"] = "older firmware on another board: it can't follow a LoRa change";
    e["old"] = old;
    return reply(e);
  }
  uint16_t seq = (uint16_t)esp_random();
  jobLora = l;
  radioJob.start(seq ? seq : 1, 0, ratcomms::RADIO_LR_KEEP, ex, n, now);
  r["in_ms"] = radioJob.leftMs(now);
  JsonArray a = r["asked"].to<JsonArray>();
  for (int i = 0; i < radioJob.count(); i++) a.add(idHex(radioJob.node(i)));
  logLine("LoRa: asking the group to change its settings");
  reply(r);
}

// Item 32: normal wireless or Bluetooth off for a time (secs, 60 s to 24 h), or back on (0), on this board.
static void applyRadioOff(uint8_t radio, uint32_t secs, const char* why) {
  uint32_t now = millis();
  ratcomms::RadioOff::Radio r = radio == ratcomms::RADIO_BLE ? ratcomms::RadioOff::BLE : ratcomms::RadioOff::WIFI;
  if (!radioOff.set(r, secs, now)) return;
  logLine(String(r == ratcomms::RadioOff::BLE ? "Bluetooth" : "Normal wireless") + (secs ? " off for " + String(secs) + " s" : String(" back on")) + " (" + why + ")");
  radioOffPoll(now);
}

static void radioOffJson(JsonObject x) {
  x["wifi"] = radioOff.left(ratcomms::RadioOff::WIFI);  // seconds left, 0 = on
  x["ble"] = radioOff.left(ratcomms::RadioOff::BLE);
}

// Counts the time down, saves it every minute, and switches the radios to match.
static void radioOffPoll(uint32_t now) {
  if (radioOff.tick(now)) {
    prefs.putUInt("rofw", radioOff.left(ratcomms::RadioOff::WIFI));
    prefs.putUInt("rofb", radioOff.left(ratcomms::RadioOff::BLE));
  }
  bool wOff = radioOff.off(ratcomms::RadioOff::WIFI);
  if (wOff && !wifiDownNow) {
    sendBeat(now, true);  // the last word over normal wireless: partners see it's off on purpose
    delay(30);
    wifiDown();
  } else if (!wOff && wifiDownNow) {
    startRadio();
    if (cfg.hasGroup) sendBeat(now, false);
  }
  static bool bWas = false;
  bool bOff = radioOff.off(ratcomms::RadioOff::BLE);
  if (bOff && !bWas) {
    bleShut = true;
    bleUntil = 0;
    if (bleOn && !claimMode) bleStop();
    sendBeat(now, true);
  } else if (!bOff && bWas) {
    bleShut = false;  // back to normal: open as the pairing lock and settings say
    if (!cfg.hasGroup || !cfg.pairLock) bleUntil = (now + BLE_WINDOW_MS) | 1;
    sendBeat(now, true);
  }
  bWas = bOff;
}

// {"cmd":"radio_off","radio":"wifi"|"ble","secs":3600,"node":"a1b2c3d4"}: switch one board's normal wireless or Bluetooth
// off for a time (60 s to 24 h), or back on with secs 0 (item 32). No node (or this board's own): this board. Another
// board is told sealed, and answers with a check-in saying so.
// Bluetooth power, here and on other boards (item 51).
struct PwHeard {
  uint32_t node = 0, at = 0;
  uint8_t level = 0;
};
static PwHeard pwHeard[ratcomms::PairTable::MAX];  // what other boards last answered
static void blePowerPick(uint8_t level, const String& why) {
  if (level == blePw) return;
  blePw = level;
  prefs.putUChar("blepw", level);
  blePwSet = true;  // from now on the chip is told, going back to its own setting too
  blePowerApply();
  if (bleOn && !bleConnected) bleAdvertise();
  btPwChanged = true;
  logLine("Bluetooth power: " + String(PW_NAMES[level]) + " (" + String(blePowerDbm()) + " dBm), " + why);
}
static void blePowerSay(uint32_t to, uint8_t step, uint8_t level) {
  ratcomms::Message m;
  m.type = ratcomms::MSG_BLE_POWER;
  m.to = to;
  m.flags = step;
  m.value = level;
  sendMessage(m, step == ratcomms::PWR_SET ? 3 : 1, 1);
}
static void blePowerOnMsg(uint32_t from, const ratcomms::Message& m) {
  if (m.flags == ratcomms::PWR_ANSWER) {
    int k = 0;
    for (int i = 0; i < (int)(sizeof pwHeard / sizeof *pwHeard); i++) {
      if (pwHeard[i].node == from) { k = i; break; }
      if (pwHeard[i].at < pwHeard[k].at) k = i;
    }
    pwHeard[k] = {from, (uint32_t)(millis() | 1), m.value};
    return;
  }
  if (m.flags == ratcomms::PWR_SET) blePowerPick(m.value, "from board " + idHex(from));
  blePowerSay(from, ratcomms::PWR_ANSWER, blePw);
}
// {"cmd":"ble_power"}: what it's at. "level": default, low, normal or high to set it. "node": another board: asked, and what it last answered.
static void cmdBlePower(JsonDocument& q) {
  int level = -1;
  if (!q["level"].isNull()) {
    for (int i = 0; i < 4; i++)
      if (!strcmp(q["level"] | "", PW_NAMES[i])) level = i;
    if (level < 0) return replyError("level is default, low, normal or high");
  }
  uint32_t to = nodeId;
  if (!q["node"].isNull() && !nodeArg(q["node"] | "", to)) return replyError("which board?");
  JsonDocument r;
  r["ok"] = true;
  if (to == nodeId) {
    if (level >= 0) blePowerPick((uint8_t)level, "from the app");
    r["level"] = PW_NAMES[blePw];
    r["dbm"] = blePowerDbm();
    return reply(r);
  }
  if (!cfg.hasGroup || !cfg.encrypt) return replyError("This group isn't encrypted, so the other boards can't be told");
  if (level >= 0)
    for (PwHeard& p : pwHeard)
      if (p.node == to) p = PwHeard();  // only its next answer counts
  blePowerSay(to, level >= 0 ? ratcomms::PWR_SET : ratcomms::PWR_ASK, level >= 0 ? (uint8_t)level : 0);
  r["asked"] = idHex(to);
  for (const PwHeard& p : pwHeard)
    if (p.node == to && p.at) {
      r["level"] = PW_NAMES[p.level];
      r["age"] = millis() - p.at;
    }
  reply(r);
}
static void cmdRadioOff(JsonDocument& q) {
  String what = (const char*)(q["radio"] | "");
  uint8_t radio = what == "wifi" ? ratcomms::RADIO_WIFI : what == "ble" ? ratcomms::RADIO_BLE : 0;
  if (!radio) return replyError("which radio? wifi or ble");
  uint32_t secs = q["secs"] | 0;
  if (secs && (secs < ratcomms::RADIO_OFF_MIN_S || secs > ratcomms::RADIO_OFF_MAX_S)) return replyError("off for 60 seconds to 24 hours");
  uint32_t to = nodeId;
  if (!q["node"].isNull() && !nodeArg(q["node"] | "", to)) return replyError("which board?");
  bool viaBle = replySink != nullptr;
  JsonDocument r;
  r["ok"] = true;
  if (to == nodeId) {
    if (radio == ratcomms::RADIO_BLE && secs && viaBle) return replyError("Can't turn off Bluetooth while you're connected with it. Connect by USB to turn it off");
    applyRadioOff(radio, secs, "from the app");
    radioOffJson(r["radio_off"].to<JsonObject>());
    return reply(r);
  }
  if (!cfg.hasGroup || !cfg.encrypt) return replyError("This group isn't encrypted, so the other boards can't be told");
  ratcomms::Message m;
  m.type = ratcomms::MSG_RADIO_OFF;
  m.to = to;
  m.eventSeq = (uint16_t)(esp_random() | 1);
  m.value = radio;
  m.secs = secs;
  sendMessage(m, 3, 1);
  r["asked"] = idHex(to);
  reply(r);
}

// ---------- firmware update through the running firmware (item 33) ----------
// Over Bluetooth (commands sealed like every Bluetooth command) or USB: the new firmware goes into the second app slot
// in pieces, is checked (its SHA-256 and the image itself) before the board switches to it, and the board goes back
// to the old firmware by itself if the new one doesn't start: the bootloader rolls back an image that never says
// it's fine, and this firmware only says so once it has run for OTA_OK_MS. Boards on the huge_app layout have one
// app slot and can't do this: "ota" is false in their info.
static const uint32_t OTA_IDLE_MS = 60000;  // nothing for this long: the update is dropped
static const uint32_t OTA_TX_IDLE_MS = 600000;  // ...but one from its TX waits this long, so it can carry on where it was (0.48.0)
static const uint32_t OTA_OK_MS = 30000;    // a new firmware that has run this long is kept
static esp_ota_handle_t otaH = 0;
static const esp_partition_t* otaPart = nullptr;
static uint32_t otaSize = 0, otaGot = 0, otaAt = 0;
static uint8_t otaWant[32];
static mbedtls_sha256_context otaSha;
static bool otaOn = false;
static uint32_t otaFrom = 0;      // item 50: the TX sending it (0 = the phone)
static uint16_t otaSession = 0;
static uint8_t otaMac[6] = {};      // the radio its pieces come from
static uint32_t otaDoneFrom = 0;  // the last one checked and switched to, so a resent "end" is answered the same
static uint16_t otaDoneSession = 0;

static bool otaAny() { return otaOn; }
static bool otaBusy() { return otaOn && !otaFrom; }  // the phone is updating it over Bluetooth: keep Bluetooth open

static void otaAbort(const char* why) {
  if (!otaOn) return;
  esp_ota_abort(otaH);
  mbedtls_sha256_free(&otaSha);
  otaOn = false;
  logLine(String("Firmware update dropped: ") + why);
}

// The new firmware keeps itself once it has run a while (the bootloader takes the old one back otherwise).
extern "C" bool verifyRollbackLater() { return true; }

static void otaPoll(uint32_t now) {
  static bool marked = false;
  if (!marked && now > OTA_OK_MS) {
    marked = true;
    esp_ota_img_states_t st;
    const esp_partition_t* run = esp_ota_get_running_partition();
    if (run && esp_ota_get_state_partition(run, &st) == ESP_OK && st == ESP_OTA_IMG_PENDING_VERIFY) {
      esp_ota_mark_app_valid_cancel_rollback();
      logLine("New firmware runs: kept");
    } else {
      esp_ota_mark_app_valid_cancel_rollback();  // nothing pending: harmless
    }
  }
  if (otaOn && now - otaAt > (otaFrom ? OTA_TX_IDLE_MS : OTA_IDLE_MS)) otaAbort(otaFrom ? "nothing came for 10 minutes" : "nothing came for a minute");
}

// {"cmd":"ota_begin","size":1234567,"sha256":"<64 hex>"}, then {"cmd":"ota_data","off":0,"b64":"..."} in order, then
// {"cmd":"ota_end"} (the board checks it and restarts into it) or {"cmd":"ota_abort"}. {"cmd":"ota_state"}: how far.
static void cmdOta(const String& cmd, JsonDocument& q) {
  uint32_t now = millis();
  JsonDocument r;
  r["ok"] = true;
  if (cmd == "ota_state") {
    r["on"] = otaOn;
    r["got"] = otaGot;
    r["size"] = otaSize;
    return reply(r);
  }
  if (cmd == "ota_abort") {
    otaAbort("stopped from the app");
    return reply(r);
  }
  if (cmd == "ota_begin") {
    otaAbort("a new one started");
    const esp_partition_t* part = esp_ota_get_next_update_partition(nullptr);
    if (!part) return replyError("this board has one app slot: update it by USB");
    uint32_t size = q["size"] | 0;
    if (size < 1024 || size > part->size) return replyError("the firmware doesn't fit this board's app slot");
    if (!unhex(q["sha256"] | "", otaWant, 32)) return replyError("sha256 must be 64 hex characters");
    // The slot is erased as it's written, not all at once up front, so the board doesn't stall for seconds (item 50).
    if (esp_ota_begin(part, OTA_WITH_SEQUENTIAL_WRITES, &otaH) != ESP_OK) return replyError("couldn't start the update");
    mbedtls_sha256_init(&otaSha);
    mbedtls_sha256_starts(&otaSha, 0);
    otaPart = part;
    otaSize = size;
    otaGot = 0;
    otaAt = now;
    otaOn = true;
    otaFrom = 0;
    logLine("Firmware update started: " + String(size) + " bytes");
    r["chunk"] = 2048;
    return reply(r);
  }
  if (!otaOn) return replyError("no update running: start again");
  if (otaFrom) return replyError("its TX is updating it right now");
  if (cmd == "ota_data") {
    uint32_t off = q["off"] | 0xFFFFFFFFu;
    if (off != otaGot) {  // a piece lost or sent twice: say where to carry on from
      r["ok"] = false;
      r["error"] = "out of order";
      r["got"] = otaGot;
      return reply(r);
    }
    const char* b64 = q["b64"] | "";
    static uint8_t buf[4096];
    size_t n = 0;
    if (mbedtls_base64_decode(buf, sizeof buf, &n, (const uint8_t*)b64, strlen(b64)) != 0 || !n) return replyError("bad piece");
    if (otaGot + n > otaSize) return replyError("more than the size it said");
    if (esp_ota_write(otaH, buf, n) != ESP_OK) {
      otaAbort("couldn't write it");
      return replyError("couldn't write the update");
    }
    mbedtls_sha256_update(&otaSha, buf, n);
    otaGot += n;
    otaAt = now;
    r["got"] = otaGot;
    return reply(r);
  }
  if (cmd == "ota_end") {
    if (otaGot != otaSize) return replyError("not all of it has arrived yet");
    uint8_t got[32];
    mbedtls_sha256_finish(&otaSha, got);
    mbedtls_sha256_free(&otaSha);
    otaOn = false;
    if (memcmp(got, otaWant, 32) != 0) {
      esp_ota_abort(otaH);
      logLine("Firmware update failed its check");
      return replyError("the firmware that arrived doesn't match: nothing changed");
    }
    if (esp_ota_end(otaH) != ESP_OK) return replyError("the new firmware isn't a valid image: nothing changed");
    if (esp_ota_set_boot_partition(otaPart) != ESP_OK) return replyError("couldn't switch to the new firmware: nothing changed");
    if (cfg.hasGroup && cfg.encrypt) {  // quiet on purpose for a moment: not a missing partner
      ratcomms::Message m;
      m.type = ratcomms::MSG_AWAY;
      m.age = 120;
      sendMessage(m, 2, 1);
    }
    logLine("Firmware update checked: restarting into it");
    r["restart"] = true;
    reply(r);
    restartAt = (now + 1500) | 1;
    return;
  }
  replyError("unknown update command");
}

// ---------- an RX's firmware through its TX, over normal wireless (item 50) ----------
// The phone hands the TX the RX's firmware in pieces of up to 2 KB ({"cmd":"rx_ota_*"}); the TX passes each on in frames of
// OTA_PIECE bytes (MSG_OTA), sealed like every other frame, one at a time, each answered (MSG_OTA_ACK) with the next byte
// the RX wants. Normal wireless only: never LoRa, which is far too slow. The RX does what the Bluetooth update does: its
// spare slot, the SHA-256 and the image checked before it switches, and the bootloader going back if the new one fails.
static const uint8_t LINK_MASK_ESPNOW = 1 << ratcomms::LINK_ESPNOW;

static void otaReply(uint32_t to, uint16_t ses, uint8_t st, uint32_t got, bool everyone = false) {
  ratcomms::Message a;
  a.type = ratcomms::MSG_OTA_ACK;
  a.to = to;
  a.eventSeq = ses;
  a.value = st;
  a.otaOff = got;
  if (!everyone) oneRadio = otaMac;
  sendMessage(a, 1, 0, LINK_MASK_ESPNOW);
  oneRadio = nullptr;
}

static void rxOtaOnMsg(uint32_t from, const ratcomms::Message& m, const uint8_t mac[6], uint32_t now) {
  memcpy(otaMac, mac, 6);
  uint16_t ses = m.eventSeq;
  bool ours = otaOn && otaFrom == from && otaSession == ses;
  if (m.otaStep == ratcomms::OTA_BEGIN) {
    if (ours && otaSize == m.otaSize && !memcmp(otaWant, m.hash, 32)) {  // our answer was lost, or it's carrying on after a break
      otaAt = now;
      return otaReply(from, ses, ratcomms::OTA_OK, otaGot, true);
    }
    if (otaOn && !otaFrom) return otaReply(from, ses, ratcomms::OTA_BUSY, 0);  // a phone is updating it
    otaAbort("its TX started a new one");
    const esp_partition_t* part = esp_ota_get_next_update_partition(nullptr);
    if (!part) return otaReply(from, ses, ratcomms::OTA_NO_SLOT, 0);
    if (m.otaSize < 1024 || m.otaSize > part->size) return otaReply(from, ses, ratcomms::OTA_TOO_BIG, 0);
    if (esp_ota_begin(part, OTA_WITH_SEQUENTIAL_WRITES, &otaH) != ESP_OK) return otaReply(from, ses, ratcomms::OTA_WRITE, 0);
    mbedtls_sha256_init(&otaSha);
    mbedtls_sha256_starts(&otaSha, 0);
    memcpy(otaWant, m.hash, 32);
    otaPart = part;
    otaSize = m.otaSize;
    otaGot = 0;
    otaAt = millis();  // erasing the slot took a while
    otaOn = true;
    otaFrom = from;
    otaSession = ses;
    logLine("Firmware update from board " + idHex(from) + " started: " + String(otaSize) + " bytes");
    return otaReply(from, ses, ratcomms::OTA_OK, 0);
  }
  if (m.otaStep == ratcomms::OTA_END && !ours && otaDoneFrom == from && otaDoneSession == ses)
    return otaReply(from, ses, ratcomms::OTA_OK, otaSize);  // checked already, restarting: the answer was lost
  if (!ours) return otaReply(from, ses, ratcomms::OTA_IDLE, 0);
  if (m.otaStep == ratcomms::OTA_ABORT) {
    otaAbort("stopped by its TX");
    return otaReply(from, ses, ratcomms::OTA_OK, 0);
  }
  if (m.otaStep == ratcomms::OTA_DATA) {
    otaAt = now;  // the TX is still at it, even when this piece is no use
    if (m.otaOff < otaGot) return otaReply(from, ses, ratcomms::OTA_OK, otaGot, true);  // it has that: our answer was lost, so tell everyone
    if (m.otaOff != otaGot) return otaReply(from, ses, ratcomms::OTA_ORDER, otaGot);
    if (otaGot + m.otaN > otaSize) return otaReply(from, ses, ratcomms::OTA_TOO_BIG, otaGot);
    if (esp_ota_write(otaH, m.otaData, m.otaN) != ESP_OK) {
      otaAbort("couldn't write it");
      return otaReply(from, ses, ratcomms::OTA_WRITE, 0);
    }
    mbedtls_sha256_update(&otaSha, m.otaData, m.otaN);
    otaGot += m.otaN;
    otaAt = now;
    return otaReply(from, ses, ratcomms::OTA_OK, otaGot);
  }
  if (m.otaStep == ratcomms::OTA_END) {
    if (otaGot != otaSize) return otaReply(from, ses, ratcomms::OTA_ORDER, otaGot);
    uint8_t got[32];
    mbedtls_sha256_finish(&otaSha, got);
    mbedtls_sha256_free(&otaSha);
    otaOn = false;
    if (memcmp(got, otaWant, 32) != 0) {
      esp_ota_abort(otaH);
      logLine("Firmware update from board " + idHex(from) + " failed its check");
      return otaReply(from, ses, ratcomms::OTA_BAD, 0);
    }
    if (esp_ota_end(otaH) != ESP_OK || esp_ota_set_boot_partition(otaPart) != ESP_OK) return otaReply(from, ses, ratcomms::OTA_BAD, 0);
    otaDoneFrom = from;
    otaDoneSession = ses;
    ratcomms::Message aw;  // quiet on purpose for a moment: not a missing partner
    aw.type = ratcomms::MSG_AWAY;
    aw.age = 120;
    sendMessage(aw, 2, 1);
    otaReply(from, ses, ratcomms::OTA_OK, otaSize);
    otaReply(from, ses, ratcomms::OTA_OK, otaSize);  // twice: it restarts straight after
    logLine("Firmware update from board " + idHex(from) + " checked: restarting into it");
    restartAt = (now + 1500) | 1;
  }
}

// The TX side: one RX at a time. How the pieces are paced and sent again is relaysend.h (0.48.0).
enum RelayState : uint8_t { R_IDLE, R_BEGIN, R_SEND, R_END, R_DONE, R_FAIL };
static struct {
  RelayState state = R_IDLE;
  uint32_t node = 0, size = 0;
  uint16_t ses = 0;
  uint8_t sha[32];
  uint8_t mac[6];                         // the RX's radio, from its first answer
  bool macKnown = false;
  uint8_t buf[6144];                      // the phone's pieces, up to three: the next is here before the last has gone
  uint32_t bufOff = 0;
  uint16_t bufLen = 0;
  uint32_t sentAt = 0, phoneAt = 0;
  uint8_t tries = 0;
  bool again = false;                     // it failed, but asking again carries on where it was
  String err;
} relay;
static ratcomms::RelaySend relayAir;
static const uint32_t RELAY_IDLE_MS = 600000;  // the phone went away for this long: forget it

static void relaySend(uint8_t step, uint32_t off, uint8_t n) {
  ratcomms::Message m;
  m.type = ratcomms::MSG_OTA;
  m.to = relay.node;
  m.eventSeq = relay.ses;
  m.otaStep = step;
  m.otaOff = off;
  if (step == ratcomms::OTA_BEGIN) {
    m.otaSize = relay.size;
    memcpy(m.hash, relay.sha, 32);
  } else if (step == ratcomms::OTA_DATA) {
    m.otaN = n;
    memcpy(m.otaData, relay.buf + (off - relay.bufOff), n);
  }
  // To that radio alone, so the chip sends lost ones again itself. If that isn't getting through, every other try goes to everyone.
  if (relay.macKnown && step == ratcomms::OTA_DATA && (relayAir.misses() < 2 || relayAir.misses() % 2 == 0)) oneRadio = relay.mac;
  sendMessage(m, 1, 0, LINK_MASK_ESPNOW);
  oneRadio = nullptr;
}

static void relayForgetMac() {
  if (relay.macKnown) esp_now_del_peer(relay.mac);
  relay.macKnown = false;
}

// again: nothing is wrong with the update itself, so the RX isn't told to drop it and rx_ota_begin carries on where it was.
static void relayFail(const String& why, bool again = false) {
  if (!again && relay.state != R_DONE && relay.state != R_FAIL && relay.state != R_IDLE) relaySend(ratcomms::OTA_ABORT, 0, 0);
  relayForgetMac();
  relay.state = R_FAIL;
  relay.again = again;
  relay.err = why;
  logLine("Updating board " + idHex(relay.node) + " stopped: " + why);
}

static String otaWords(uint8_t st) {
  switch (st) {
    case ratcomms::OTA_NO_SLOT: return "this RX has one firmware slot: update it by USB";
    case ratcomms::OTA_TOO_BIG: return "the firmware doesn't fit this RX";
    case ratcomms::OTA_WRITE: return "the RX couldn't write the update";
    case ratcomms::OTA_BAD: return "the firmware that arrived doesn't match, so nothing changed on the RX";
    case ratcomms::OTA_IDLE: return "the RX dropped the update";
    case ratcomms::OTA_BUSY: return "a phone is updating that RX right now";
    default: return "the RX said no";
  }
}

static void relayAck(uint32_t from, const ratcomms::Message& m, const uint8_t mac[6], uint32_t now) {
  if (from != relay.node || m.eventSeq != relay.ses) return;
  if (relay.state == R_IDLE || relay.state == R_DONE || relay.state == R_FAIL) return;
  bool gap = m.value == ratcomms::OTA_ORDER;
  if (gap && relay.state == R_END) return relayFail("not all of it reached the RX", true);
  if (!gap && m.value != ratcomms::OTA_OK) return relayFail(otaWords(m.value), m.value == ratcomms::OTA_IDLE);
  if (relay.state == R_BEGIN) {
    if (gap || m.otaOff > relay.size) return;
    memcpy(relay.mac, mac, 6);
    relay.macKnown = true;
    relay.state = R_SEND;
    if (m.otaOff || !relay.bufLen) {  // carrying on: the phone goes from here
      relay.bufOff = m.otaOff;
      relay.bufLen = 0;
    }
    if (m.otaOff) logLine("Board " + idHex(relay.node) + " still has the first " + String(m.otaOff) + " bytes: carrying on from there");
    relayAir.start(m.otaOff, now);
  } else if (relay.state == R_SEND) {
    relayAir.answer(m.otaOff, gap, now);
  } else if (relay.state == R_END) {
    relay.state = R_DONE;
    relayForgetMac();
    logLine("Board " + idHex(relay.node) + " checked its new firmware and is restarting into it");
  }
}

static bool relayRunning() { return relay.state == R_BEGIN || relay.state == R_SEND || relay.state == R_END; }
static void relayPoll(uint32_t now) {
  if (relayRunning() && now - relay.phoneAt > RELAY_IDLE_MS) return relayFail("the phone went away");
  if (relay.state == R_BEGIN || relay.state == R_END) {
    uint32_t gap = relay.state == R_BEGIN ? 1000 : 3000;  // checking the image takes the RX a moment
    if (relay.sentAt && now - relay.sentAt < gap) return;
    if (++relay.tries > (relay.state == R_BEGIN ? 24 : 8))
      return relayFail(relay.state == R_BEGIN ? "the RX didn't answer: is it on, in range, on normal wireless and on firmware 0.38.0 or newer?"
                                              : "the RX didn't say whether it took it", true);
    relay.sentAt = now | 1;
    relaySend(relay.state == R_BEGIN ? ratcomms::OTA_BEGIN : ratcomms::OTA_END, 0, 0);
    return;
  }
  if (relay.state != R_SEND) return;
  if (relayAir.lost(now)) return relayFail("the RX stopped answering", true);
  uint32_t off, n;
  if (relayAir.due(relay.bufOff + relay.bufLen, now, off, n)) relaySend(ratcomms::OTA_DATA, off, (uint8_t)n);
}

// {"cmd":"rx_ota_begin","node":"a1b2c3d4","size":1234567,"sha256":"<64 hex>"}, then {"cmd":"rx_ota_data","off":0,"b64":"..."}
// (up to 2 KB, the next once rx_ota_state's "got" has reached its end), {"cmd":"rx_ota_end"}, {"cmd":"rx_ota_abort"}.
static void cmdRxOta(const String& cmd, JsonDocument& q) {
  relay.phoneAt = millis();
  JsonDocument r;
  r["ok"] = true;
  static const char* NAMES[] = {"idle", "starting", "sending", "checking", "done", "failed"};
  if (cmd == "rx_ota_state") {
    r["state"] = NAMES[relay.state];
    if (relay.state != R_IDLE) {
      r["node"] = idHex(relay.node);
      r["got"] = relayAir.got();
      r["size"] = relay.size;
      r["have"] = relay.bufOff + relay.bufLen;
    }
    if (relay.state == R_FAIL) {
      r["error"] = relay.err;
      r["again"] = relay.again;
    }
    return reply(r);
  }
  if (cmd == "rx_ota_abort") {
    if (relayRunning()) relayFail("stopped from the app");
    else if (relay.state == R_FAIL && relay.again) relaySend(ratcomms::OTA_ABORT, 0, 0);  // it was waiting for us to carry on
    relay.state = R_IDLE;
    return reply(r);
  }
  if (cmd == "rx_ota_begin") {
    if (!cfg.hasGroup || !cfg.encrypt) return replyError("only in an encrypted group");
    if (!useEspNow() || !espnowReady) return replyError("this board isn't on normal wireless, so it can't pass firmware on");
    uint32_t to = 0;
    if (!nodeArg(q["node"] | "", to) || to == nodeId) return replyError("which RX?");
    uint32_t size = q["size"] | 0;
    if (size < 1024 || size > 8u * 1024 * 1024) return replyError("that isn't a firmware size");
    uint8_t sha[32];
    if (!unhex(q["sha256"] | "", sha, 32)) return replyError("sha256 must be 64 hex characters");
    // The same firmware for the same board, not finished: the same session again, and the RX says how much of it it still has (0.48.0).
    bool same = relay.node == to && relay.size == size && !memcmp(relay.sha, sha, 32) && (relayRunning() || (relay.state == R_FAIL && relay.again));
    if (!same && relayRunning()) relayFail("a new one started");
    relayForgetMac();
    memcpy(relay.sha, sha, 32);
    if (!same) relay.ses = (uint16_t)(esp_random() | 1);
    relay.again = false;
    relay.state = R_BEGIN;
    relay.node = to;
    relay.size = size;
    relay.bufOff = 0;
    relay.bufLen = 0;
    relay.sentAt = 0;
    relay.tries = 0;
    relay.err = "";
    relayAir.start(0, relay.phoneAt);
    logLine("Passing new firmware to board " + idHex(to) + ": " + String(size) + " bytes");
    r["piece"] = 2048;
    r["room"] = (int)sizeof relay.buf;  // how far ahead of the RX the phone may get
    return reply(r);
  }
  if (relay.state == R_IDLE) return replyError("no update running: start again");
  if (relay.state == R_FAIL) return replyError(relay.err);
  if (cmd == "rx_ota_data") {
    uint32_t off = q["off"] | 0xFFFFFFFFu, next = relay.bufOff + relay.bufLen;
    if (off < next && off >= relay.bufOff) {  // the same piece again: already have it
      r["got"] = relayAir.got();
      r["have"] = next;
      return reply(r);
    }
    if (off != next) {
      r["ok"] = false;
      r["error"] = "out of order";
      r["at"] = next;
      return reply(r);
    }
    uint32_t drop = relayAir.got() > relay.bufOff ? relayAir.got() - relay.bufOff : 0;  // the RX has these: make room
    if (drop > relay.bufLen) drop = relay.bufLen;
    if (drop) {
      memmove(relay.buf, relay.buf + drop, relay.bufLen - drop);
      relay.bufOff += drop;
      relay.bufLen -= (uint16_t)drop;
    }
    if (relay.bufLen + 2048u > sizeof relay.buf) {  // full until the RX has more of it
      r["ok"] = false;
      r["busy"] = true;
      r["got"] = relayAir.got();
      return reply(r);
    }
    const char* b64 = q["b64"] | "";
    size_t n = 0;
    if (mbedtls_base64_decode(relay.buf + relay.bufLen, sizeof relay.buf - relay.bufLen, &n, (const uint8_t*)b64, strlen(b64)) != 0 || !n) return replyError("bad piece");
    if (off + n > relay.size) return replyError("more than the size it said");
    relay.bufLen += (uint16_t)n;
    r["got"] = relayAir.got();
    r["have"] = off + n;
    return reply(r);
  }
  if (cmd == "rx_ota_end") {
    if (relay.state != R_SEND || relayAir.got() != relay.size) {
      r["ok"] = false;
      r["error"] = "not all of it has reached the RX yet";
      r["got"] = relayAir.got();
      return reply(r);
    }
    relay.state = R_END;
    relay.sentAt = 0;
    relay.tries = 0;
    return reply(r);
  }
  replyError("unknown update command");
}

// ---------- a phone's commands to another board, carried through this one (0.49.0, pipe.h) ----------
// On the near board: {"cmd":"via","node":"a1b2c3d4","line":"<what the phone would have written to that board over Bluetooth>"}, then
// {"cmd":"via_state"} until "state" is "done" (with "text", the far board's answer) or "failed" (with "error"). The line is signed by the
// phone for the far board, which checks it exactly as if the phone were on its own Bluetooth. Normal wireless only, never vehicles or gateways.
enum ViaState : uint8_t { V_IDLE, V_ASKING, V_WAITING, V_DONE, V_FAIL };
static struct {
  ViaState state = V_IDLE;
  uint32_t node = 0, at = 0;
  ratcomms::PipeOut ask;
  ratcomms::PipeIn answer;
  uint8_t mac[6];
  bool macKnown = false;
  String err;
} nearEnd;
static struct {
  ratcomms::PipeIn ask;
  ratcomms::PipeOut answer;
  uint8_t mac[6];
  uint32_t at = 0;      // last heard from the board carrying it
  bool ready = false;   // a whole command is waiting to be run
} farEnd;

static void pipeSend(const ratcomms::Message& m, const uint8_t* mac) {
  oneRadio = mac;  // to that radio alone where we know it, so the chip sends lost frames again itself (0.48.0)
  sendMessage(m, 1, 0, LINK_MASK_ESPNOW);
  oneRadio = nullptr;
}

static void viaFail(const String& why) {
  nearEnd.ask.stop();
  nearEnd.answer.clear();
  nearEnd.state = V_FAIL;
  nearEnd.err = why;
}

static void pipeNo(uint32_t to, uint16_t ses, uint8_t why) {
  ratcomms::Message n;
  n.type = ratcomms::MSG_PIPE;
  n.to = to;
  n.eventSeq = ses;
  n.otaStep = ratcomms::PIPE_NO;
  n.otaOff = why;
  sendMessage(n, 1, 0, LINK_MASK_ESPNOW);
}

static void pipeOnMsg(uint32_t from, const ratcomms::Message& m, const uint8_t mac[6], uint32_t now) {
  ratcomms::Message back;
  bool again = false;
  if (m.otaStep == ratcomms::PIPE_ASK) {  // we're the far board
    if (isGateway() || vehicleJob()) return pipeNo(from, m.eventSeq, ratcomms::PIPE_NO_KIND);
    if (cfg.pairLock && !bleWindow(now)) return pipeNo(from, m.eventSeq, ratcomms::PIPE_NO_LOCK);  // as shut to this as it is to a phone's Bluetooth
    if (!farEnd.ask.knows(from, m.eventSeq)) {
      if (farEnd.ask.from() && farEnd.ask.from() != from && now - farEnd.at < 5000 && (farEnd.ready || farEnd.answer.on() || !farEnd.ask.done()))
        return pipeNo(from, m.eventSeq, ratcomms::PIPE_NO_BUSY);
      farEnd.ask.expect(from, m.eventSeq);
      farEnd.answer.stop();
      farEnd.ready = false;
    }
    farEnd.at = now;
    memcpy(farEnd.mac, mac, 6);
    ratcomms::PipeIn::Got g = farEnd.ask.take(from, m, back, again);
    if (g == ratcomms::PipeIn::NOTHING) return;
    pipeSend(back, again ? nullptr : farEnd.mac);
    if (g == ratcomms::PipeIn::ALL) farEnd.ready = true;  // run from the loop, not in the middle of taking a frame
    return;
  }
  if (m.otaStep == ratcomms::PIPE_ANSWER_GOT) {
    if (farEnd.ask.knows(from, m.eventSeq)) {
      farEnd.at = now;
      farEnd.answer.answer(m, now);
    }
    return;
  }
  // The rest is for the near board, about the command it's carrying.
  if (from != nearEnd.node || !nearEnd.answer.knows(from, m.eventSeq)) return;
  if (m.otaStep == ratcomms::PIPE_NO) {
    if (nearEnd.state != V_ASKING) return;
    return viaFail(m.otaOff == ratcomms::PIPE_NO_BUSY ? "another phone is using that board through another one: try again in a few seconds"
                   : m.otaOff == ratcomms::PIPE_NO_LOCK ? "that board's pairing lock is on: turn its Bluetooth on from the Radio menu first"
                                                        : "vehicles and gateways can't be reached through another board");
  }
  if (nearEnd.state == V_IDLE || nearEnd.state == V_FAIL) return;
  memcpy(nearEnd.mac, mac, 6);
  nearEnd.macKnown = true;
  if (m.otaStep == ratcomms::PIPE_ASK_GOT) {
    if (nearEnd.ask.answer(m, now) && nearEnd.state == V_ASKING) {
      nearEnd.state = V_WAITING;
      nearEnd.at = now;
    }
    return;
  }
  ratcomms::PipeIn::Got g = nearEnd.answer.take(from, m, back, again);
  if (g == ratcomms::PipeIn::NOTHING) return;
  nearEnd.ask.stop();  // it's answering, so it has the command
  if (nearEnd.state == V_ASKING) nearEnd.state = V_WAITING;
  nearEnd.at = now;
  pipeSend(back, again ? nullptr : nearEnd.mac);
  if (g == ratcomms::PipeIn::ALL) nearEnd.state = V_DONE;
}

static void pipePoll(uint32_t now) {
  ratcomms::Message m;
  if (nearEnd.state == V_ASKING) {
    if (nearEnd.ask.lost(now)) viaFail("that board didn't answer. Is it on, in range of this one, and on firmware 0.49.0 or newer?");
    else if (nearEnd.ask.due(m, now)) pipeSend(m, nearEnd.macKnown && nearEnd.ask.misses() % 3 < 2 ? nearEnd.mac : nullptr);
  } else if (nearEnd.state == V_WAITING && now - nearEnd.at > ratcomms::PIPE_THINK_MS) {
    viaFail("that board took the command, but its answer didn't come back");
  }
  if (farEnd.ready) {
    farEnd.ready = false;
    String line(farEnd.ask.text().c_str()), out;
    line.trim();
    piped = true;
    phoneLine(line, out);
    piped = false;
    std::string text(out.c_str(), out.length());
    if (text.size() > ratcomms::PIPE_MAX) text = "@{\"ok\":false,\"error\":\"that answer is too long to send through another board\"}\n";
    farEnd.answer.start(farEnd.ask.from(), farEnd.ask.ses(), ratcomms::PIPE_ANSWER, text, now = millis());
    farEnd.at = now;
  }
  if (farEnd.answer.lost(now)) farEnd.answer.stop();
  ratcomms::Message a;
  if (farEnd.answer.due(a, now)) pipeSend(a, farEnd.answer.misses() % 3 < 2 ? farEnd.mac : nullptr);
}

static void cmdThrough(const String& cmd, JsonDocument& q) {
  JsonDocument r;
  r["ok"] = true;
  if (cmd == "via_state") {
    static const char* NAMES[] = {"idle", "asking", "waiting", "done", "failed"};
    r["state"] = NAMES[nearEnd.state];
    if (nearEnd.state == V_FAIL) r["error"] = nearEnd.err;
    if (nearEnd.state == V_DONE) r["text"] = nearEnd.answer.text();
    return reply(r);
  }
  if (!cfg.hasGroup || !cfg.encrypt) return replyError("only in an encrypted group");
  if (isGateway() || vehicleJob()) return replyError("not on a vehicle or a gateway");
  if (!useEspNow() || !espnowReady) return replyError("this board isn't on normal wireless, so it can't reach the other one");
  if (relayRunning()) return replyError("this board is passing new firmware on: wait for that to finish");
  uint32_t to = 0;
  if (!nodeArg(q["node"] | "", to) || to == nodeId) return replyError("which board?");
  const char* line = q["line"] | "";
  uint32_t now = millis();
  uint16_t ses = (uint16_t)(esp_random() | 1);
  if (nearEnd.node != to) nearEnd.macKnown = false;
  if (!nearEnd.ask.start(to, ses, ratcomms::PIPE_ASK, std::string(line), now)) return replyError("nothing to send, or it's too long to go through another board");
  nearEnd.node = to;
  nearEnd.answer.expect(to, ses);
  nearEnd.state = V_ASKING;
  nearEnd.at = now;
  nearEnd.err = "";
  reply(r);
}

// {"cmd":"radiostat"}: how the change is going (who has answered), and finding the group.
static void cmdRadioStat() {
  uint32_t now = millis();
  JsonDocument r;
  r["ok"] = true;
  ratcomms::RadioJob::State st = radioJob.state();
  r["state"] = st == ratcomms::RadioJob::ASKING ? "asking" : st == ratcomms::RadioJob::SWITCHED ? "switched"
             : st == ratcomms::RadioJob::CANCELLED ? "cancelled" : "none";
  if (st != ratcomms::RadioJob::NONE) {
    r["in_ms"] = radioJob.leftMs(now);
    JsonArray a = r["boards"].to<JsonArray>();
    for (int i = 0; i < radioJob.count(); i++) {
      JsonObject x = a.add<JsonObject>();
      x["node"] = idHex(radioJob.node(i));
      x["ok"] = radioJob.answered(i);
    }
  }
  r["channel"] = cfg.channel;
  r["lr"] = cfg.lr;
  JsonObject s = r["finding"].to<JsonObject>();
  s["on"] = chanSearch.searching();
  if (chanSearch.searching()) s["at"] = chanSearch.channel();
  s["looks"] = chanSearch.looks();
  s["moves"] = chanSearch.moves();
  if (chanSearch.lastMove()) s["last"] = chanSearch.lastMove();
  reply(r);
}

// "Still here": our inputs, how long we've been up, and how long Bluetooth stays open.
// ---------- sensor readings and the board's clock (0.36.0) ----------

static int32_t anScale(const AnalogCfg& a, int32_t mv) {
  int64_t v = (int64_t)(mv - a.mv0) * (int64_t)(a.v1 - a.v0) / (int64_t)(a.mv1 - a.mv0) + a.v0;
  if (v > 2000000000LL) v = 2000000000LL;
  if (v < -2000000000LL) v = -2000000000LL;
  return (int32_t)v;
}

// Every reading this board takes, in one message.
static void sendValues(uint32_t now, bool slowToo) {
  if (!cfg.nAn || !cfg.hasGroup) return;
  ratcomms::Message m;
  m.type = ratcomms::MSG_VALUE;
  for (int i = 0; i < cfg.nAn && m.nVal < ratcomms::MAX_VALUES; i++) {
    if (!anHave[i]) continue;
    m.valCh[m.nVal] = cfg.an[i].ch;
    m.val[m.nVal++] = anVal[i];
    anSent[i] = anVal[i];
  }
  if (!m.nVal) return;
  anSentAt = now | 1;
  sendMessage(m, 1, slowToo ? 1 : 0);
}

// Read each analogue pin a few times a second. Sent again when one moves past its step, at most once a second
// over the quick links (LoRa only hears them with its own check-ins: it's too slow and shared for more).
static void anPoll(uint32_t now) {
  if (!cfg.nAn || now - anReadAt < 200) return;
  anReadAt = now;
  bool moved = false;
  for (int i = 0; i < cfg.nAn; i++) {
    const AnalogCfg& a = cfg.an[i];
    int32_t mv = 0;
    for (int k = 0; k < 4; k++) mv += analogReadMilliVolts(a.pin);
    int32_t v = anScale(a, mv / 4);
    anMv[i] = mv / 4;
    if (!anHave[i] || abs(v - anSent[i]) >= a.step) moved = true;
    anVal[i] = v;
    anHave[i] = true;
    router.onValue(nodeId, a.ch, v, now);  // this board's own rules
  }
  uint16_t gap = ratcomms::LINK_CAPS[ratcomms::LINK_ESPNOW].valueGapMs;
  if (moved && quickLinkUp() && (!anSentAt || now - anSentAt >= gap)) sendValues(now, false);
}

static void sendTime(uint32_t to, uint32_t now) {
  if (!timeKeep.known() || !cfg.hasGroup) return;
  ratcomms::Message t;
  t.type = ratcomms::MSG_TIME;
  t.to = to;
  t.local = timeKeep.local(now);
  sendMessage(t, 1, 1);
}

static void timeJson(JsonObject o, uint32_t now) {
  o["known"] = timeKeep.known();
  if (!timeKeep.known()) return;
  o["from"] = timeKeep.from() == ratcomms::TimeKeep::PHONE ? "phone" : "group";
  o["local"] = timeKeep.local(now);
  o["minute"] = timeKeep.minuteOfDay(now);
}

// {"cmd":"time","local":<seconds since 1 Jan 2020, local time>}: the phone sets the clock (it does so whenever it
// connects). It's passed on to the rest of the group straight away, so a clock change reaches every board.
// {"cmd":"time"}: what the board's clock says.
static void cmdTime(JsonDocument& q) {
  uint32_t now = millis();
  if (!q["local"].isNull()) {
    uint32_t local = q["local"] | 0u;
    if (local < 100000000UL) return replyError("local must be seconds since 1 Jan 2020");
    timeKeep.set(local, now, ratcomms::TimeKeep::PHONE);
    router.setClock(timeKeep.minuteOfDay(now), timeKeep.weekday(now));
    sendTime(0, now);
  }
  JsonDocument d;
  d["ok"] = true;
  timeJson(d["time"].to<JsonObject>(), now);
  d["rules_wait_clock"] = router.waitingForClock();
  reply(d);
}

static void sendBeat(uint32_t now, bool slowToo) {
  lastHeartbeat = now;
  ratcomms::Message m;
  m.type = ratcomms::MSG_HEARTBEAT;
  m.inputs = inputMask();
  m.uptime = now / 1000;
  m.ext = true;
  uint32_t bl = bleLeft(now);
  m.bleLeft = bl == ratcomms::BLE_NO_LIMIT ? ratcomms::BLE_NO_LIMIT : ratcomms::bleEncode(bl);
  // "Fast" is dropped a little before we really slow down, so nobody mistakes slowing down for a dropout.
  bool fast = watchUntil && quickLinkUp() && (int32_t)(watchUntil - now) > 2000;
  bool held = false;
  for (int i = 0; i < cfg.nIn; i++) held |= cfg.in[i].fast && inState[i];
  m.flags = (cfg.pairLock ? ratcomms::HB_LOCK : 0) | (linkMs ? ratcomms::HB_LINKED : 0) | (fast ? ratcomms::HB_FAST : 0) |
            (held && wiredUp ? ratcomms::HB_QUICK : 0) | (lrSending() ? ratcomms::HB_LR : 0) |
            ratcomms::HB_AIR_KNOWN | (bleOnAirNow() ? ratcomms::HB_AIR : 0) | ratcomms::HB_RADIO;
  m.linkMs = linkMs > 65535 ? 65535 : (uint16_t)linkMs;
  m.start = startWhy();
  m.flags2 = ratcomms::HB2_KNOWN | (timeKeep.known() ? ratcomms::HB2_TIME : 0) | (cfg.nAn ? ratcomms::HB2_VALUES : 0) |
             ratcomms::HB2_RADIO_OFF | (radioOff.off(ratcomms::RadioOff::WIFI) ? ratcomms::HB2_WIFI_OFF : 0) |
             (radioOff.off(ratcomms::RadioOff::BLE) ? ratcomms::HB2_BLE_TIMED : 0) | btlinkFlags();
  if (isGateway()) m.flags3 = ratcomms::HB3_GATEWAY;
  else if (gwAround()) {
    m.flags3 = ratcomms::HB3_ASKED | (cfg.nOut ? ratcomms::HB3_OUTPUTS : 0);
    m.outputs = router.outputMask();
  }
  sendMessage(m, 1, slowToo ? 1 : 0);
  // Readings go with the check-ins too, but not with every quick repeat of a held input.
  if (cfg.nAn && (slowToo || !anSentAt || now - anSentAt >= 1000)) sendValues(now, slowToo);
}

static void sendInputEvent(uint8_t ch, bool on, uint32_t now) {
  ratcomms::Message m;
  m.type = ratcomms::MSG_EVENT;
  m.eventSeq = ++eventSeq;
  m.channel = ch;
  m.value = on;
  m.inputs = inputMask();
  noteEdge(nodeId, ch, on);
  ltOnInput(ch, on);
  searchHoldUntil = (now + 5000) | 1;  // looking for a missing partner stops at once, so the resends go out on its own channel
  sendMessage(m, 1, 1);  // receivers answer "done": sent again below until one does
  bool quick = quickLinkUp();
  acks.add(m.eventSeq, ch, on, now, quick ? quickResend() : ratcomms::RESEND_SLOW,
           quick ? ratcomms::RESEND_QUICK_TRIES : ratcomms::RESEND_SLOW_TRIES);
  outAsked(nodeId, m.channel, m.value != 0, now);
  router.onEvent(nodeId, m.eventSeq, m.channel, m.value != 0, m.inputs, now);  // own outputs too
  activityUntil = millis() + 80;
}

// ---------- start-up check (0.30.0): how long pin 0 takes to rise ----------
static ratcomms::BootPinReading bootPin;
#if RC_CLAIM_BUTTON == 0
static bool bpRead(void*) { return gpio_get_level(GPIO_NUM_0) != 0; }
static void bpLow(void*) {
  gpio_set_level(GPIO_NUM_0, 0);  // the level first, so the pin can't go high for a moment when it becomes an output
  gpio_set_direction(GPIO_NUM_0, GPIO_MODE_OUTPUT);
}
static void bpRelease(void*) {
  gpio_set_pull_mode(GPIO_NUM_0, GPIO_PULLUP_ONLY);  // the chip's weak pull-up, as at power-up
  gpio_set_direction(GPIO_NUM_0, GPIO_MODE_INPUT);
}
static uint32_t bpMicros(void*) { return micros(); }
static void bpWait(void*, uint32_t us) { delayMicroseconds(us); }
#endif

// Once per power-up, before pin 0 becomes the BOOT button. Only on boards whose BOOT button is pin 0, and never
// when the setup uses pin 0 for something.
static void bootPinCheck() {
#if RC_CLAIM_BUTTON != 0
  bootPin.result = ratcomms::BOOTPIN_OTHER;
  return;
#else
  bool used = cfg.ledPin == 0 || cfg.wiredTx == 0 || cfg.wiredRx == 0 || cfg.wgD0 == 0 || cfg.wgD1 == 0;
  for (int i = 0; i < cfg.nIn; i++) used |= cfg.in[i].pin == 0;
  for (int i = 0; i < cfg.nOut; i++) used |= cfg.out[i].pin == 0;
  if (used) {
    bootPin.result = ratcomms::BOOTPIN_USED;
    return;
  }
  ratcomms::BootPinIo io{bpRead, bpLow, bpRelease, bpMicros, bpWait, nullptr};
  bootPin = ratcomms::timeBootPin(io);
  pinMode(0, INPUT_PULLUP);  // back as the BOOT button
  if (bootPin.result == ratcomms::BOOTPIN_OK)
    logLine("Start-up check: pin 0 rose in " + String(bootPin.us) + " us");
  else
    logLine(String("Start-up check: ") + ratcomms::bootPinName(bootPin.result));
#endif
}

static void bootPinJson(JsonDocument& d) {
  JsonObject b = d["boot0"].to<JsonObject>();
  b["state"] = ratcomms::bootPinName(bootPin.result);
  if (bootPin.result == ratcomms::BOOTPIN_OK || bootPin.result == ratcomms::BOOTPIN_SLOW) b["us"] = bootPin.us;
  b["boot"] = life.boots;  // which power-up it was measured on, so the app logs each one once
}

// ---------- main ----------
// Board pins that must be parked before anything else runs: chip selects of other devices on a
// shared SPI bus (high = not selected) and things to switch off (e.g. a screen backlight).
static void parkPins(const char* list, int level) {
  String l = String(list) + ",";
  int start = 0;
  for (int i = 0; i < (int)l.length(); i++) {
    if (l[i] != ',') continue;
    String n = l.substring(start, i);
    n.trim();
    start = i + 1;
    if (!n.length()) continue;
    int pin = n.toInt();
    pinMode(pin, OUTPUT);
    digitalWrite(pin, level);
  }
}

void setup() {
#ifdef RC_SPI_IDLE_HIGH
  parkPins(RC_SPI_IDLE_HIGH, HIGH);
#endif
#ifdef RC_PIN_LOW
  parkPins(RC_PIN_LOW, LOW);
#endif
  // Default is 256 bytes, and over native USB anything past that is thrown away: a settings line is
  // longer, so its end (and the newline) got lost. Must come before begin().
  Serial.setRxBufferSize(4096);
  Serial.begin(115200);
  rxQueue = xQueueCreate(16, sizeof(RxFrame));
  prefs.begin("ratcomms", false);
  crumbLoad();
  blePw = prefs.getUChar("blepw", 0);
  if (blePw > ratcomms::BLE_PWR_HIGH) blePw = 0;
  bpLoad();  // board profile (0.36.0): before any pin is touched
  if (bp.name.length()) {
    parkPins(bp.idleHigh.c_str(), HIGH);
    parkPins(bp.pinLow.c_str(), LOW);
  }
  uint8_t mac[6];
  esp_read_mac(mac, ESP_MAC_WIFI_STA);
  macNode = nodeId = ((uint32_t)mac[2] << 24) | ((uint32_t)mac[3] << 16) | ((uint32_t)mac[4] << 8) | mac[5];
  seqLock.load(prefs.getUShort("sqf", 0), millis());
  bootNonce = esp_random() | 1;
  eventSeq = (uint16_t)esp_random();  // don't restart at the numbers the last power-up used
  detectLora();
  ioBegin();
  loadCounter();
  loadConfig();
  bootPinCheck();  // before the outputs, the LED or the BOOT button use any pins
  loadStats();
  loadCards();
  loadPhones();
  loadDrops();
  gwLoad();
  ctlLoad();
  applyConfig();
  bleKeepLoad(millis());
  radioOff.load(prefs.getUInt("rofw", 0), prefs.getUInt("rofb", 0), millis());  // item 32: carries on after a power cut
  btAtBoot = cfg.bt;  // item 30: the Bluetooth link runs from the power-up after it was saved
  btGate.begin(prefs.getBool("btl1", false), millis());
  if (radioOff.off(ratcomms::RadioOff::BLE)) bleShut = true;
#if defined(RC_UART0_HELLO) && ARDUINO_USB_CDC_ON_BOOT
  startUart0();
#endif
  wgListen(cfg.wgD0, cfg.wgD1);
  startRadio();
  startLora();
  startWired();
  if (isGateway()) gwBegin(nodeId, startWhy(), ltMount, [] { return timeKeep.known() ? timeKeep.local(millis()) : 0u; });
  ltResume();        // a long test was running when the power went: carry on
  if (cfg.hasGroup) {  // link up again straight away instead of waiting for the next check-in
    askHello(millis());
    sendBeat(millis(), false);
  }
  if (btLinkActive()) bleStackStart();  // item 30: the link needs the stack; phone Bluetooth stays off
  else if ((!cfg.hasGroup || !cfg.pairLock) && !radioOff.off(ratcomms::RadioOff::BLE)) bleStart();  // pairing lock: Bluetooth waits for the pairing sequence
  logLine(String("Ratcomms ") + FW_VERSION + " node " + idHex(nodeId) + " on " + RC_BOARD);
  crashSay();
}

void loop() {
  // Read again before every step below: a command, a message or a phone can start a timer with millis() part way through a pass. Compared with
  // the time from the top of the loop that's "a few ms in the future", which wraps to 49 days, so the timer ran out at once. It stopped the
  // channel check as it started and moved the clock on by 49 days (22 Dec 2026).
  uint32_t now = millis();
  crumb.now = now;
  pollSerial();
  helloPoll(now = millis());
  ioPoll(now = millis());
  peekPoll(now = millis());

  RxFrame f;
  while (xQueueReceive(rxQueue, &f, 0) == pdTRUE) handleFrame(f);
  now = millis();

  // Priority inputs (the brake) are read and sent before all the others.
  static uint32_t prioNext = 0, prioUntil = 0;
  static uint8_t prioBurst = 0;
  bool prioHeld = false;
  for (int pass = 0; pass < 2; pass++)
  for (int i = 0; i < cfg.nIn; i++) {
    if (cfg.in[i].prio != (pass == 0)) continue;
    bool level = ioRead(cfg.in[i].pin) != cfg.in[i].activeLow;
    if (level != inRaw[i]) {
      chanSwitch(now);  // a switch moved: the channel check stops and the radio is home before this is sent
      inRaw[i] = level;
      inChanged[i] = now;
    }
    uint32_t settle = cfg.in[i].prio && inRaw[i] ? PRIO_PRESS_MS : cfg.in[i].deb;
    if (inRaw[i] != inState[i] && now - inChanged[i] >= settle) {
      inState[i] = inRaw[i];
      if (cfg.in[i].prio) {  // two more copies right behind this one
        prioBurst = 2;
        prioNext = now + 5;
        prioUntil = (now + PRIO_TAIL_MS) | 1;
      }
      if (inState[i]) inAllowed[i] = !ghostInLocked(cfg.in[i].ch);
      if (inAllowed[i]) sendInputEvent(cfg.in[i].ch, inState[i], now);
      else noteEdge(nodeId, cfg.in[i].ch, inState[i]);  // locked: not sent, but a sequence can still be recorded
    }
    if (cfg.in[i].prio && inState[i]) prioHeld = true;
  }
  if (prioUntil && (int32_t)(now - prioUntil) >= 0) prioUntil = 0;
  // The copies carry the input's state, not another event, so a missed one is put right by the next.
  if (cfg.hasGroup && quickLinkUp() && (prioHeld || prioBurst || prioUntil) && (int32_t)(now - prioNext) >= 0) {
    if (prioBurst) prioBurst--;
    prioNext = now + (prioBurst ? 5 : PRIO_BEAT_MS);
    sendBeat(now, false);
  }
  {
    uint16_t seq;
    uint8_t ch, val;
    uint32_t age;
    bool slowToo = true;
    if (cfg.hasGroup && acks.due(now, seq, ch, val, age, slowToo)) {  // nobody said "done" yet: send it again
      ratcomms::Message m;
      m.type = ratcomms::MSG_EVENT;
      m.eventSeq = seq;
      m.channel = ch;
      m.value = val;
      m.age = age > 65535 ? 65535 : (uint16_t)age;  // so receivers flash in step with the first copy
      m.inputs = inputMask();
      sendMessage(m, 1, slowToo ? 1 : 0);
    }
  }
  wgPoll(now = millis());
  radioOffPoll(now = millis());
  otaPoll(now = millis());
  relayPoll(now = millis());
  pipePoll(now = millis());
  bleKeepPoll(now = millis());
  btPoll(now = millis());
  blePoll(now = millis());
  comboPoll(now = millis());
  testPoll(now = millis());
  blinkPoll(now = millis());
  restartPoll(now = millis());
  wirePoll(now = millis());
  radioPoll(now = millis());
  chanPoll(now = millis());
  ltPoll(now = millis());
  rangePoll(now = millis());
  healthPoll(now = millis());
  farPoll(now = millis());
  gwAroundPoll(now = millis());
  gwPoll(now = millis());
  ctlPoll(now = millis());
  if (isGateway()) {
    ratcomms::Message cm;
    if (gwCtlOut(cm, now)) sendMessage(cm, 1, 0);
  }
  dropsPoll(now = millis());
  statsPoll(now = millis());
  now = millis();
  static uint32_t missSaveAt = 0;
  if (now - missSaveAt > 1000) {
    missSaveAt = now;
    saveMissingLeft();  // a board that left and came back is watched again after a restart too
  }

  static uint32_t lastLoraBeat = 0, loraJitter = 0;
  bool loraBeat = useLora() && now - lastLoraBeat >= ratcomms::LINK_CAPS[ratcomms::LINK_LORA].beatMs + loraJitter;
  if (cfg.hasGroup && !linkMs && now < 20000) askHello(now);  // just powered up: keep asking until someone answers
  if (watchUntil && (int32_t)(now - watchUntil) >= 0) watchUntil = 0;
  if (now - lastHeartbeat >= (watchUntil && quickLinkUp() ? WATCH_BEAT_MS : ratcomms::LINK_CAPS[ratcomms::LINK_ESPNOW].beatMs) || loraBeat) {
    if (loraBeat) {
      lastLoraBeat = now;
      loraJitter = esp_random() % 10000;   // spread modules out so they don't talk over each other
    }
    sendBeat(now, loraBeat);
  }
  // A hold-to-run input is on (starter, horn): repeat it often over the quick links, so every board
  // can tell within a second if this one goes quiet. Long range is too slow for this.
  static uint32_t lastFast = 0;
  if (now - lastFast >= (wiredUp ? ratcomms::LINK_CAPS[ratcomms::LINK_WIRED] : ratcomms::LINK_CAPS[ratcomms::LINK_ESPNOW]).heldBeatMs) {
    bool held = false;
    for (int i = 0; i < cfg.nIn; i++) held |= cfg.in[i].fast && inState[i];
    if (held) {
      lastFast = now;
      sendBeat(now, false);
    }
  }
  quickCut(now = millis());
  holdPoll(now = millis());
  anPoll(now = millis());
  timeKeep.keep(now = millis());
  router.setClock(timeKeep.minuteOfDay(now), timeKeep.weekday(now));
  loraPoll();
  wiredPoll();
  router.onHeartbeat(nodeId, inputMask(), now);  // a node never loses itself

  router.tick(millis());
  writeOutputs();
  updateLed();
  delay(2);
}
