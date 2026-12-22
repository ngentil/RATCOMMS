// Ratcomms on-air frame: authenticated encryption with AES-256-GCM.
//
// Frame layout (all integers fixed-width):
//   0  'R' 'T'            magic
//   2  version (1)
//   3  group id           4 bytes
//   7  sender node id     4 bytes, big-endian
//  11  counter            8 bytes, little-endian, strictly increasing per sender
//  19  ciphertext         payload length
//  ..  GCM tag            16 bytes
// Version 2 is the same header followed by the plain payload (no encryption, no tag), used
// only when a group is set up with encryption off (testing / non-security jobs).
// Version 3 (separate keys, 0.28.0) is the same header followed by one sealed copy per receiver:
//   to (4, big-endian) | length (1) | ciphertext | GCM tag (16)
// each sealed with the key that sender and that receiver share, the header and `to` as additional data.
// One frame and one counter for every receiver, so they all get each press; a key read off one board
// opens only its own copy.
// The 19-byte header is authenticated (GCM additional data). The 12-byte nonce is
// sender id (4) + counter (8), so it never repeats while sender ids are unique in a
// group and counters only go up (they are reserved in flash in blocks, see main.cpp).
//
// This file has no Arduino dependencies so it can be tested on a PC (see test/).
#pragma once
#include <stddef.h>
#include <stdint.h>

namespace ratcomms {

constexpr uint8_t MAGIC0 = 'R';
constexpr uint8_t MAGIC1 = 'T';
constexpr uint8_t VERSION = 1;        // encrypted
constexpr uint8_t VERSION_PLAIN = 2;  // encryption off
constexpr uint8_t VERSION_PAIR = 3;   // separate keys: one sealed copy per receiver
constexpr size_t HEADER_LEN = 19;
constexpr size_t TAG_LEN = 16;
constexpr size_t MAX_FRAME = 250;  // classic ESP-NOW payload limit
constexpr size_t MAX_PAYLOAD = MAX_FRAME - HEADER_LEN - TAG_LEN;

struct Header {
  uint8_t group[4];
  uint32_t sender;
  uint64_t counter;
};

// Encrypts and authenticates `pt` into `out`. Returns the frame length, or 0 on error.
size_t seal(const uint8_t key[32], const Header& h, const uint8_t* pt, size_t ptLen,
            uint8_t* out, size_t outCap);

// Encryption off: header + plain payload. Returns the frame length, or 0 on error.
size_t sealPlain(const Header& h, const uint8_t* pt, size_t ptLen, uint8_t* out, size_t outCap);

// Reads a plain (version 2) frame of our group. Returns the payload length or -1.
int openPlain(const uint8_t group[4], const uint8_t* frame, size_t len, Header& h, uint8_t* pt,
              size_t ptCap);

// Reads the header without decrypting. Returns false if the frame is not a Ratcomms frame.
bool peekHeader(const uint8_t* frame, size_t len, Header& h);

// Verifies and decrypts. Returns the plaintext length, or -1 if the frame is malformed,
// from another group, or fails authentication (wrong key or tampered).
int open(const uint8_t key[32], const uint8_t group[4], const uint8_t* frame, size_t len,
         Header& h, uint8_t* pt, size_t ptCap);

// --- Separate keys (version 3) ---
constexpr size_t SECTION_OVERHEAD = 4 + 1 + TAG_LEN;
// How many receivers fit in one frame for this payload length (at least 1 while the payload fits at all).
int pairFits(size_t ptLen);
// Seals one copy of `pt` for each of the n receivers, with keys[i] for to[i]. Returns the frame length,
// or 0 if it doesn't fit or on error.
size_t sealPair(const Header& h, const uint32_t* to, const uint8_t (*keys)[32], int n, const uint8_t* pt,
                size_t ptLen, uint8_t* out, size_t outCap);
// Finds the key this board shares with `sender`. False if it shares none.
typedef bool (*PairKeyFn)(uint32_t sender, uint8_t key[32], void* ctx);
// Opens the copy sealed for `me`. Returns the plaintext length, or -1 (not ours, no copy for us,
// no key for that sender, or it fails authentication).
int openPair(const uint8_t group[4], uint32_t me, PairKeyFn keyFor, void* ctx, const uint8_t* frame,
             size_t len, Header& h, uint8_t* pt, size_t ptCap);
// The key two boards share: HMAC-SHA256(master, "ratcomms pair v1" | group | node, big-endian).
// The board with the master works out the key for any partner; the partner is given only its own.
void derivePairKey(const uint8_t master[32], const uint8_t group[4], uint32_t node, uint8_t out[32]);

// Strictly-increasing counter check per sender. Rejects replays and old frames.
class ReplayGuard {
 public:
  static constexpr int MAX_SENDERS = 16;
  // Returns true and records `counter` if it is newer than anything seen from `sender`.
  bool accept(uint32_t sender, uint64_t counter);
  // Seeds the last-seen counter (e.g. restored from flash after a reboot).
  void seed(uint32_t sender, uint64_t counter);
  uint64_t last(uint32_t sender) const;
  // Frees a sender's slot: only for a board that left the group, or one that isn't a partner when a real partner needs the
  // room. It must be dropped from LiveSet too, so an old recording of it proves nothing (0.42.0).
  void drop(uint32_t sender);
  bool full() const;
  bool has(uint32_t sender) const { return find(sender) >= 0; }
  int count() const { return MAX_SENDERS; }
  uint32_t at(int i) const { return entries_[i].used ? entries_[i].sender : 0; }

 private:
  struct Entry {
    uint32_t sender;
    uint64_t counter;
    bool used;
  };
  Entry entries_[MAX_SENDERS] = {};
  int find(uint32_t sender) const;
};

// --- Payloads (the plaintext inside a frame) ---
enum MsgType : uint8_t {
  MSG_HEARTBEAT = 1,  // inputs mask (u16 LE), uptime seconds (u32 LE)
                      // [+ Bluetooth seconds left (u16 LE), HB_* flags (u8), power-up to linked ms (u16 LE)]
                      // [+ HB2_* flags (u8)] [+ why it last started (u8, START_*) (0.40.0)]
                      // [+ HB3_* flags (u8), outputs (u16 LE)] (0.43.0): only in a group with a gateway
  MSG_EVENT = 2,      // event seq (u16 LE), channel (u8), value (u8), inputs mask (u16 LE)
                      // [+ flags (u8), age ms (u16 LE): how long ago it really happened, on resends]
  MSG_ACK = 3,        // to (u32 LE), event seq (u16 LE), channel (u8), value (u8), outputs mask (u16 LE)
                      // [+ signal heard from the sender (i8 dBm, 0 = unknown), link it came in on (u8)]
  MSG_HELLO = 4,      // nonce (u32 LE): "I just powered up, prove you're live"
  MSG_HELLO_REPLY = 5,// to (u32 LE), nonce (u32 LE): echoed in a fresh frame
  MSG_BLINK = 6,      // to (u32 LE), ms (u16 LE): "flash your light so I can find you"
                      // [+ seq (u16 LE): answer with MSG_ACK, channel 0, 0 = no answer] [+ r, g, b: strobe in this colour (0.26.0)]
  MSG_BLE_OPEN = 7,   // to (u32 LE, 0 = everyone), seconds (u16 LE): keep (or open) Bluetooth for this long, 0 = turn it off
                      // [+ minutes (u16 LE): for longer than an hour, up to 24 hours (0.35.0); older firmware uses the seconds]
  MSG_DROP = 8,       // to (u32 LE), out ms (u32 LE), linked ms (u16 LE), seq (u16 LE): "you were away this long"
  MSG_WATCH = 9,      // seconds (u16 LE): check in 4 times a second for this long
  MSG_RANGE = 10,     // to (u32 LE), seq (u16 LE), step (u8, RANGE_*), channel (u8), seconds (u8), MAC (6): measuring the distance
  MSG_HEALTH = 11,    // temperature (i8), free and lowest memory KB (u16 LE each), last restart (u8), power-ups (u16 LE),
                      // HL_* flags (u8), outputs (u16 LE), firmware (u16 LE: minor * 256 + patch): sent during a long test, for its log
  MSG_SEQ = 12,       // to (u32 LE), state (u8, SEQ_*), salt (16), hash (32): the TX tells one RX its pairing sequence's
                      // salted hash, so the RX can check a board swap itself. Only ever sent in a pair-key (version 3) frame.
  MSG_AWAY = 13,      // seconds (u16 LE): "I'll be quiet this long on purpose" (a firmware update), 0xFFFF = left the group
                      // (wiped). Partners leave it out of the missing partner alert (0.29.0). Older firmware ignores it.
  MSG_RESTART = 14,   // to (u32 LE), seq (u16 LE): "restart yourself" from the app, through another board of the group (0.33.0).
                      // Answered with MSG_ACK, channel 0. Only obeyed from a board proved live this power-up, under a
                      // group or pair key. Older firmware ignores it.
  MSG_RADIO = 15,     // to (u32 LE, 0 = everyone), seq (u16 LE), channel (u8, 0 = leave it), long range (u8: 0 off, 1 on,
                      // 2 leave it), in ms (u16 LE): "switch to this in so many ms", the whole group together (0.34.0).
                      // Answered with MSG_ACK, channel 0. Only obeyed from a board proved live this power-up, encrypted.
  MSG_VALUE = 16,     // count (u8), then per reading: value channel (u8, 17-48), value (i32 LE, hundredths of its unit) (0.36.0).
                      // Sent when a reading moves past its step and with each check-in. Older firmware ignores it.
  MSG_TIME = 17,      // to (u32 LE, 0 = everyone), local time (u32 LE: seconds since 1 Jan 2020, local), age (u16 LE, ms it waited)
                      // (0.36.0): "here's the time". Set by the phone on one board; that board passes it on, sealed like
                      // everything else, to boards of its group that say they have no time. Older firmware ignores it.
  MSG_RADIO_OFF = 18, // to (u32 LE), seq (u16 LE), radio (u8: RADIO_WIFI, RADIO_BLE), seconds (u32 LE, 0 = back on now)
                      // (item 32): "turn this radio off for so long". Answered with MSG_ACK, channel 0, and a check-in saying
                      // so. Only obeyed from a board proved live this power-up, encrypted. Older firmware ignores it.
  MSG_BTPAUSE = 19,   // to (u32 LE, 0 = everyone), seq (u16 LE), seconds (u16 LE, 0 = resume) (item 30): "Interrupt Bluetooth comms":
                      // pause the Bluetooth link and let a phone in for so long. Answered with MSG_ACK, channel 0.
                      // Only obeyed from a board proved live this power-up, encrypted. Older firmware ignores it.
  MSG_OTA = 20,       // to (u32 LE), session (u16 LE), step (u8, OTA_*), offset (u32 LE), then: OTA_BEGIN size (u32 LE) and
                      // SHA-256 (32); OTA_DATA length (u8) and that many bytes, at most OTA_PIECE (item 50): the TX passes an RX
                      // its new firmware over ESP-NOW. Only obeyed from a board this RX listens to, proved live, encrypted.
  MSG_OTA_ACK = 21,   // to (u32 LE), session (u16 LE), status (u8, OTA_OK...), got (u32 LE: the next byte it wants) (item 50)
  MSG_WIRE = 22,      // to (u32 LE), seq (u16 LE), step (u8, WIRE_*) (0.39.0): is the wire between two boards connected? The ask goes on
                      // the wire only. A board that hears it there answers on the wire, and by radio too, so each direction
                      // is told apart. Switches nothing. Older firmware ignores it.
  MSG_CHSCAN = 23,    // to (u32 LE), seq (u16 LE), step (u8, CH_* in chanscan.h) (0.41.0): "listen on every channel and tell me how busy they
                      // are". CH_RESULT adds 13 bytes of how busy (0-100) and 13 of how many networks. Moves nobody. Only obeyed from
                      // a board proved live this power-up, encrypted. Older firmware ignores it.
  MSG_GW_ACK = 24,    // to (u32 LE), event seq (u16 LE), channel (u8), value (u8) (0.43.0): the gateway has written that event down. A type of
                      // its own, so it can never count as an RX answering. Older firmware ignores it.
  MSG_SITE = 25,      // to (u32 LE), step (u8, SITE_*), length (u8), then that many bytes (0.43.0): a TX tells its gateway about the boards that
                      // only talk to the TX. SITE_BOARDS: 17 bytes a board (siteview.h). SITE_VALUES: board (u32 LE), then readings
                      // (channel u8, value i32 LE). Only ever sent to a gateway. Older firmware ignores it.
};
// MSG_CTL (26, 0.45.0): to (u32 LE), seq (u16 LE), step (u8, CTL_ASK or CTL_ANSWER), board (u32 LE), output (u8), value (u8: on or off; in
// an answer a CTL_* result). A gateway asks its TX, and the TX asks the RX with their own key, so an RX still only obeys its TX. Off on
// the TX until it's turned on there, for that gateway. Never on vehicles. Older firmware ignores it.
constexpr uint8_t MSG_CTL = 26;
// MSG_BLE_POWER (27, 0.47.0): to (u32 LE), step (u8, PWR_*), value (u8, BLE_PWR_*). A board's Bluetooth power, asked for or set from another
// board of its group, proved live and encrypted; it answers with what it's at. Older firmware ignores it.
constexpr uint8_t MSG_BLE_POWER = 27;
// MSG_PIPE (28, 0.49.0): to (u32 LE), session (u16 LE), step (u8, PIPE_*), size (u16 LE), offset (u16 LE), then for PIPE_ASK and PIPE_ANSWER
// length (u8) and that many bytes. A phone's signed command to a far board and its answer, carried by the board the phone is on (pipe.h).
// In the two "got" steps offset is the next byte wanted, and size 1 means a piece is missing. PIPE_NO: refused, offset = PIPE_NO_*.
// Older firmware ignores it.
constexpr uint8_t MSG_PIPE = 28;
constexpr uint8_t PIPE_ASK = 0, PIPE_ANSWER = 1, PIPE_ASK_GOT = 2, PIPE_ANSWER_GOT = 3, PIPE_NO = 4;
constexpr uint8_t PIPE_NO_BUSY = 1, PIPE_NO_LOCK = 2, PIPE_NO_KIND = 3;
constexpr uint8_t PWR_ASK = 0, PWR_SET = 1, PWR_ANSWER = 2;
constexpr uint8_t BLE_PWR_DEFAULT = 0, BLE_PWR_LOW = 1, BLE_PWR_NORMAL = 2, BLE_PWR_HIGH = 3;
constexpr uint8_t CTL_ASK = 0, CTL_ANSWER = 1;
constexpr uint8_t CTL_DONE = 0, CTL_OFF = 1, CTL_GONE = 2, CTL_CANT = 3, CTL_STOPPED = 4, CTL_BUSY = 5, CTL_PULSE = 6;
constexpr uint8_t SITE_BOARDS = 0, SITE_VALUES = 1;
constexpr uint8_t WIRE_ASK = 0, WIRE_BACK = 1, WIRE_HEARD = 2;  // ask on the wire, answer on the wire, answer by radio
// Item 50: firmware passed from the TX to an RX.
constexpr uint8_t OTA_BEGIN = 1, OTA_DATA = 2, OTA_END = 3, OTA_ABORT = 4;
constexpr uint8_t OTA_OK = 0, OTA_ORDER = 1, OTA_NO_SLOT = 2, OTA_TOO_BIG = 3, OTA_WRITE = 4, OTA_BAD = 5, OTA_IDLE = 6, OTA_BUSY = 7;
constexpr size_t OTA_PIECE = 160;  // bytes of firmware a frame: fits one separate-key section and the shared-key copy
// MSG_RADIO (item 32): after the 11 bytes, optionally LoRa settings for the whole group: frequency (u32 LE, kHz,
// 0 = leave it), spreading factor (u8, 0 = leave it), power (i8 dBm, 0 = leave it). Older firmware stops reading before.
constexpr uint8_t RADIO_WIFI = 1, RADIO_BLE = 2;
constexpr uint32_t RADIO_OFF_MIN_S = 60, RADIO_OFF_MAX_S = 86400;

// Second check-in flags byte (0.36.0): one byte after the first ones. Older firmware stops reading before it.
constexpr uint8_t HB2_KNOWN = 1;   // this byte is here and means something
constexpr uint8_t HB2_TIME = 2;    // this board knows the time of day
constexpr uint8_t HB2_VALUES = 4;  // it sends sensor readings (MSG_VALUE)
constexpr uint8_t HB2_WIFI_OFF = 8;    // its normal wireless is switched off for a time (item 32): heard by LoRa or cable, or the last word before
constexpr uint8_t HB2_BLE_TIMED = 16;  // its Bluetooth is switched off for a time (item 32)
constexpr uint8_t HB2_RADIO_OFF = 32;  // it takes MSG_RADIO_OFF and LoRa settings in MSG_RADIO (item 32)
constexpr uint8_t HB2_BTLINK = 64;     // it can use the Bluetooth link between boards (item 30)
constexpr uint8_t HB2_ON_BTLINK = 128; // ...and is using it now

// Third check-in flags byte (0.43.0), only sent in a group with a gateway, so every other group's check-ins are as they were.
constexpr uint8_t HB3_GATEWAY = 1;  // I'm a gateway: I switch nothing, tell me about the boards I can't hear
constexpr uint8_t HB3_ASKED = 2;    // my group has a gateway: check in when an output changes, and say how you are once an hour
constexpr uint8_t HB3_OUTPUTS = 4;  // my outputs follow

// Why a board last started (0.40.0): one byte after HB2_*, so a crash isn't mistaken for a power cut. 0 = not said (older firmware).
constexpr uint8_t START_UNKNOWN = 0, START_POWER = 1, START_CRASH = 2, START_FROZE = 3, START_ASKED = 4, START_BROWNOUT = 5, START_PIN = 6;
inline const char* startName(uint8_t w) {
  switch (w) {
    case START_POWER: return "power";
    case START_CRASH: return "crash";
    case START_FROZE: return "froze";
    case START_ASKED: return "restart";
    case START_BROWNOUT: return "brownout";
    case START_PIN: return "reset pin";
    default: return "unknown";
  }
}
constexpr int MAX_VALUES = 8;      // readings in one MSG_VALUE
constexpr uint32_t TIME_EPOCH_2020 = 1577836800UL;  // 1 Jan 2020 00:00 UTC in Unix seconds

// Pairing sequence state in MSG_SEQ.
constexpr uint8_t SEQ_NONE = 1;  // this job has no pairing sequence
constexpr uint8_t SEQ_HASH = 2;  // salt and hash follow

// Measuring the distance (Wi-Fi fine timing): the far board answers timing frames only while it's asked to.
constexpr uint8_t RANGE_ASK = 0;    // get ready, and stay ready for this many seconds
constexpr uint8_t RANGE_READY = 1;  // ready: time me at this address, on this channel
constexpr uint8_t RANGE_DONE = 2;   // finished, stop

// Health flags.
constexpr uint8_t HL_PHONE = 1;  // a phone is connected over Bluetooth
constexpr uint8_t HL_FAULT = 2;  // a partner went quiet
constexpr uint8_t HL_RADIO = 4;  // a radio failed


// Event flags.
constexpr uint8_t EV_TEST = 1;  // from the app's link test: always answered, the receiver's light blinks white
constexpr uint8_t EV_DRY = 2;   // ...and outputs stay off (answered, nothing switched)
constexpr uint8_t EV_QUIET = 4; // ...and no blink either (long test)

// Check-in flags.
constexpr uint8_t HB_LOCK = 1;    // pairing lock on: Bluetooth only opens with the pairing sequence
constexpr uint8_t HB_LINKED = 2;  // this power-up it has heard a partner it trusts
constexpr uint8_t HB_FAST = 4;    // checking in 4 times a second for now
constexpr uint8_t HB_QUICK = 8;   // a hold-to-run input is held and repeated every 50 ms over a cable: cut quickly without it
constexpr uint8_t HB_LR = 16;     // sending ESP-NOW in long range mode (0.31.0); every board on 0.31.0 hears both modes
constexpr uint8_t HB_AIR_KNOWN = 32;  // this firmware says whether its Bluetooth is really on air (0.32.0); older firmware never sets it
constexpr uint8_t HB_AIR = 64;    // ...and it is: advertising, or a phone is connected. Without HB_AIR_KNOWN it means nothing
constexpr uint8_t HB_RADIO = 128; // it takes MSG_RADIO and finds its group on another channel by itself (0.34.0)
constexpr uint16_t BLE_NO_LIMIT = 0xFFFF;
// Bluetooth time left in a check-in (u16): seconds up to 60000, above that 60000 + minutes - 1000, so up to 24 hours
// fits (0.35.0). Older firmware reads the big values as about 16 to 17 hours, which is only what its app shows.
constexpr uint32_t BLE_MAX_SEC = 86400;
inline uint16_t bleEncode(uint32_t sec) {
  if (sec <= 60000) return (uint16_t)sec;
  uint32_t v = 60000 + (sec + 59) / 60 - 1000;
  return (uint16_t)(v > 65000 ? 65000 : v);
}
inline uint32_t bleDecode(uint16_t v) {
  if (v == BLE_NO_LIMIT || v <= 60000) return v;
  return (uint32_t)(v - 60000 + 1000) * 60;
}

// Which link a frame came in on.
enum Via : uint8_t { VIA_ESPNOW = 0, VIA_LORA = 1, VIA_WIRED = 2, VIA_BTLINK = 3 };

struct Message {
  uint8_t type = 0;
  uint16_t inputs = 0;     // bit n = input channel n+1 is active
  uint32_t uptime = 0;     // heartbeat only
  uint16_t bleLeft = 0;    // heartbeat: Bluetooth seconds left
  uint16_t linkMs = 0;     // heartbeat and drop: power-up to linked
  bool ext = false;        // heartbeat: it carried the fields above and the HB_* flags
  uint32_t outMs = 0;      // drop: how long the board was away
  uint16_t eventSeq = 0;   // event, ack, blink, drop
  uint8_t channel = 0;     // event only
  uint8_t value = 0;       // event and ack
  uint32_t to = 0;         // ack and hello reply: the node it answers
  uint32_t nonce = 0;      // hello and hello reply
  uint16_t outputs = 0;    // ack: this board's outputs after acting (bit n = output n+1 on)
  uint8_t flags = 0;       // event: EV_*, heartbeat: HB_*
  uint16_t age = 0;        // event: ms since it really happened (resends), blink: ms, watch, ble open and away: seconds
  int8_t rssi = 0;         // ack: signal the receiver heard the event with (dBm, 0 = unknown)
  uint8_t via = 0;         // ack: link the event came in on (Via)
  uint8_t mac[6] = {};     // range: where to time it. Value = step, age = seconds, channel = Wi-Fi channel
  int8_t temp = 0;         // health: chip temperature, C
  uint16_t heapKb = 0, heapMinKb = 0, boots = 0, fw = 0;  // health
  uint16_t minutes = 0;    // ble open: for this many minutes (0 = the seconds in age)
  bool hasRgb = false;     // blink: rgb is the colour to strobe in (the RX's colour in the app)
  uint8_t rgb[3] = {};
  uint8_t salt[16] = {};   // seq: value = SEQ_* state
  uint8_t hash[32] = {};
  uint8_t flags2 = 0;      // heartbeat: HB2_* (0.36.0); 0 when an older board left it out
  uint8_t chBusy[13] = {}, chNets[13] = {};  // channel check result: channels 1 to 13 (value = CH_* step)
  uint8_t start = 0;       // heartbeat: START_* (0.40.0); 0 when an older board left it out
  uint32_t node = 0;       // ctl: the board whose output it is (step is in flags)
  uint8_t flags3 = 0;      // heartbeat: HB3_* (0.43.0). site: SITE_* is in value, the bytes in otaData
  uint8_t nVal = 0;        // value: readings below
  uint8_t valCh[MAX_VALUES] = {};
  int32_t val[MAX_VALUES] = {};
  uint32_t local = 0;      // time: local seconds since 1 Jan 2020 (age = ms it waited before going out)
  uint32_t loraKhz = 0;    // radio: LoRa frequency for the group (0 = leave it) (item 32)
  uint8_t loraSf = 0;      // ...spreading factor (0 = leave it)
  int8_t loraDbm = 0;      // ...power (0 = leave it)
  uint32_t secs = 0;       // radio off: for this long (0 = back on now); value = RADIO_WIFI or RADIO_BLE
  uint8_t otaStep = 0;     // ota: OTA_*; ota ack: value = status. eventSeq = session
  uint32_t otaOff = 0;     // ota: offset of these bytes; ota ack: the next byte it wants
  uint32_t otaSize = 0;    // ota begin: the firmware's size (hash = its SHA-256)
  uint8_t otaN = 0;        // ota data: bytes in otaData
  uint8_t otaData[OTA_PIECE] = {};
};

size_t encodeMessage(const Message& m, uint8_t* out, size_t cap);
bool decodeMessage(const uint8_t* in, size_t len, Message& m);

}  // namespace ratcomms
