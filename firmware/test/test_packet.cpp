// Host test for the Ratcomms frame format (no hardware needed).
// Build: g++ -std=c++17 -I../src test_packet.cpp ../src/packet.cpp -lmbedcrypto -o t && ./t
#include <stdio.h>
#include <string.h>

#include "packet.h"
static const uint8_t RADIO_LR_KEEP_TEST = 2;

using namespace ratcomms;

static int failures = 0;
#define CHECK(c)                                          \
  do {                                                    \
    if (!(c)) {                                           \
      printf("FAIL line %d: %s\n", __LINE__, #c);        \
      failures++;                                         \
    }                                                     \
  } while (0)

int main() {
  uint8_t key[32], other[32];
  for (int i = 0; i < 32; i++) {
    key[i] = (uint8_t)i;
    other[i] = (uint8_t)(i + 1);
  }
  uint8_t group[4] = {0xa1, 0xb2, 0xc3, 0xd4};
  Header h{};
  memcpy(h.group, group, 4);
  h.sender = 0x11223344;
  h.counter = 42;

  Message m;
  m.type = MSG_EVENT;
  m.eventSeq = 7;
  m.channel = 1;
  m.value = 1;
  m.inputs = 0x0001;
  uint8_t pt[MAX_PAYLOAD];
  size_t ptLen = encodeMessage(m, pt, sizeof pt);
  CHECK(ptLen == 7);

  uint8_t frame[MAX_FRAME];
  size_t fl = seal(key, h, pt, ptLen, frame, sizeof frame);
  CHECK(fl == HEADER_LEN + ptLen + TAG_LEN);
  CHECK(memcmp(frame + HEADER_LEN, pt, ptLen) != 0);  // payload is not in the clear

  // Round trip.
  Header got{};
  uint8_t out[MAX_PAYLOAD];
  int n = open(key, group, frame, fl, got, out, sizeof out);
  CHECK(n == (int)ptLen);
  CHECK(got.sender == h.sender && got.counter == h.counter);
  Message d;
  CHECK(decodeMessage(out, n, d));
  CHECK(d.type == MSG_EVENT && d.eventSeq == 7 && d.channel == 1 && d.value == 1 && d.inputs == 1);

  // Wrong key, wrong group, tampered body, tampered header, truncated.
  CHECK(open(other, group, frame, fl, got, out, sizeof out) < 0);
  uint8_t g2[4] = {0, 0, 0, 0};
  CHECK(open(key, g2, frame, fl, got, out, sizeof out) < 0);
  for (size_t i = 0; i < fl; i++) {
    uint8_t t[MAX_FRAME];
    memcpy(t, frame, fl);
    t[i] ^= 0x01;
    CHECK(open(key, group, t, fl, got, out, sizeof out) < 0);  // every single bit flip is caught
  }
  CHECK(open(key, group, frame, fl - 1, got, out, sizeof out) < 0);

  // Same plaintext, different counter -> different ciphertext.
  uint8_t frame2[MAX_FRAME];
  Header h2 = h;
  h2.counter = 43;
  size_t fl2 = seal(key, h2, pt, ptLen, frame2, sizeof frame2);
  CHECK(fl2 == fl && memcmp(frame + HEADER_LEN, frame2 + HEADER_LEN, ptLen) != 0);

  // Replay guard.
  ReplayGuard rg;
  CHECK(rg.accept(1, 5));
  CHECK(!rg.accept(1, 5));  // exact replay
  CHECK(!rg.accept(1, 4));  // older
  CHECK(rg.accept(1, 6));
  CHECK(rg.accept(2, 1));   // other sender is independent
  CHECK(!rg.accept(3, 0));  // counter 0 never valid
  rg.seed(4, 100);          // restored from flash after reboot
  CHECK(!rg.accept(4, 100));
  CHECK(rg.accept(4, 101));
  for (uint32_t s = 10; s < 30; s++) rg.accept(s, 1);  // fill the table
  CHECK(!rg.accept(99, 1));                            // full: refuse unknown sender
  CHECK(rg.accept(1, 7));                              // known senders still work
  CHECK(rg.full() && !rg.has(99) && rg.has(10));
  rg.drop(10);                                         // a board left: its slot goes to the next one
  CHECK(!rg.full() && !rg.has(10) && rg.accept(99, 1) && !rg.accept(99, 1) && rg.full());

  // Heartbeat round trip.
  Message hb;
  hb.type = MSG_HEARTBEAT;
  hb.inputs = 0x8001;
  hb.uptime = 123456;
  n = (int)encodeMessage(hb, pt, sizeof pt);
  CHECK(decodeMessage(pt, n, d) && d.type == MSG_HEARTBEAT && d.inputs == 0x8001 && d.uptime == 123456);
  CHECK(!decodeMessage(pt, 3, d));  // short payload rejected

  // Check-in with the Bluetooth fields and flags, including "on air" (0.32.0): every bit comes back as sent.
  hb.ext = true;
  hb.bleLeft = 3600;
  hb.linkMs = 812;
  hb.flags = HB_LOCK | HB_LR | HB_AIR_KNOWN | HB_AIR;
  n = (int)encodeMessage(hb, pt, sizeof pt);
  CHECK(decodeMessage(pt, n, d) && d.ext && d.bleLeft == 3600 && d.flags == (HB_LOCK | HB_LR | HB_AIR_KNOWN | HB_AIR));
  hb.flags = HB_LINKED;  // older firmware never sets the new bits: "doesn't say", not "off air"
  n = (int)encodeMessage(hb, pt, sizeof pt);
  CHECK(decodeMessage(pt, n, d) && !(d.flags & HB_AIR_KNOWN) && !(d.flags & HB_AIR));
  CHECK((HB_AIR_KNOWN & (HB_LOCK | HB_LINKED | HB_FAST | HB_QUICK | HB_LR)) == 0 && (HB_AIR & (HB_LOCK | HB_LINKED | HB_FAST | HB_QUICK | HB_LR | HB_AIR_KNOWN)) == 0);

  // Encryption off: plain frames round-trip, and the two kinds never cross.
  {
    uint8_t pf[MAX_FRAME], pp[64];
    Header ph, pg;
    memcpy(ph.group, group, 4);
    ph.sender = 0x01020304;
    ph.counter = 42;
    const uint8_t msg[] = {2, 1, 0, 3, 1, 0, 0};
    size_t pl = sealPlain(ph, msg, sizeof msg, pf, sizeof pf);
    CHECK(pl == HEADER_LEN + sizeof msg);
    CHECK(openPlain(group, pf, pl, pg, pp, sizeof pp) == (int)sizeof msg);
    CHECK(pg.sender == 0x01020304 && pg.counter == 42 && memcmp(pp, msg, sizeof msg) == 0);
    CHECK(open(key, group, pf, pl, pg, pp, sizeof pp) < 0);              // plain never passes as encrypted
    CHECK(openPlain(group, frame, fl, pg, pp, sizeof pp) < 0);           // encrypted never read as plain
    uint8_t g3[4] = {9, 9, 9, 9};
    CHECK(openPlain(g3, pf, pl, pg, pp, sizeof pp) < 0);                 // other group ignored
  }

  {
    // Away (0.29.0): seconds, and 0xFFFF for "left the group". An unknown type is refused, so older firmware ignores it.
    Message a;
    a.type = MSG_AWAY;
    a.age = 0xFFFF;
    uint8_t b[8];
    size_t n = encodeMessage(a, b, sizeof b);
    Message r;
    CHECK(n == 3 && decodeMessage(b, n, r) && r.type == MSG_AWAY && r.age == 0xFFFF);
    b[0] = 99;
    CHECK(!decodeMessage(b, n, r));
  }

  {
    // Restart (0.33.0): to and seq, 7 bytes. Short frames are refused.
    Message a;
    a.type = MSG_RESTART;
    a.to = 0x1b3fb7e4;
    a.eventSeq = 513;
    uint8_t b[8];
    size_t n = encodeMessage(a, b, sizeof b);
    Message r;
    CHECK(n == 7 && decodeMessage(b, n, r) && r.type == MSG_RESTART && r.to == 0x1b3fb7e4 && r.eventSeq == 513);
    CHECK(!decodeMessage(b, 6, r));
    CHECK(encodeMessage(a, b, 6) == 0);
  }

  {
    // Is the wire connected (0.39.0): to, seq, step, 8 bytes. An unknown step or a short frame is refused.
    Message a;
    a.type = MSG_WIRE;
    a.to = 0x1b3fb7e4;
    a.eventSeq = 60001;
    a.value = WIRE_HEARD;
    uint8_t b[12];
    size_t n = encodeMessage(a, b, sizeof b);
    Message r;
    CHECK(n == 8 && decodeMessage(b, n, r) && r.type == MSG_WIRE && r.to == 0x1b3fb7e4 && r.eventSeq == 60001 && r.value == WIRE_HEARD);
    CHECK(!decodeMessage(b, 7, r));
    CHECK(encodeMessage(a, b, 7) == 0);
    b[7] = 3;
    CHECK(!decodeMessage(b, 8, r));
  }

  {
    // Whole-group radio change (0.34.0): to, seq, channel, long range, ms to wait. 11 bytes.
    Message a;
    a.type = MSG_RADIO;
    a.to = 0;
    a.eventSeq = 40001;
    a.channel = 11;
    a.value = 2;
    a.age = 7650;
    uint8_t b[12];
    size_t n = encodeMessage(a, b, sizeof b);
    Message r;
    CHECK(n == 11 && decodeMessage(b, n, r) && r.type == MSG_RADIO && r.to == 0 && r.eventSeq == 40001 && r.channel == 11 &&
          r.value == 2 && r.age == 7650);
    CHECK(!decodeMessage(b, 10, r));
    CHECK(encodeMessage(a, b, 10) == 0);
  }

  {
    // Item 32: LoRa settings for the whole group ride on MSG_RADIO; older firmware reads the 11 bytes it knows.
    Message a;
    a.type = MSG_RADIO;
    a.eventSeq = 9;
    a.value = RADIO_LR_KEEP_TEST;
    a.age = 7000;
    a.loraKhz = 915200;
    a.loraSf = 10;
    a.loraDbm = 17;
    uint8_t b[20];
    size_t n = encodeMessage(a, b, sizeof b);
    Message r, o;
    CHECK(n == 17 && decodeMessage(b, n, r) && r.loraKhz == 915200 && r.loraSf == 10 && r.loraDbm == 17 && r.age == 7000);
    CHECK(decodeMessage(b, 11, o) && o.loraKhz == 0 && o.loraSf == 0 && o.eventSeq == 9);  // as older firmware sees it
    CHECK(encodeMessage(a, b, 16) == 0);
    a.loraDbm = -3;
    n = encodeMessage(a, b, sizeof b);
    CHECK(decodeMessage(b, n, r) && r.loraDbm == -3);
  }

  {
    // Item 30: pause the Bluetooth link and let a phone in (seconds), or resume (0).
    Message a;
    a.type = MSG_BTPAUSE;
    a.to = 0;
    a.eventSeq = 4242;
    a.age = 600;
    uint8_t b[10];
    size_t n = encodeMessage(a, b, sizeof b);
    Message r;
    CHECK(n == 9 && decodeMessage(b, n, r) && r.type == MSG_BTPAUSE && r.to == 0 && r.eventSeq == 4242 && r.age == 600);
    CHECK(!decodeMessage(b, 8, r));
    CHECK(encodeMessage(a, b, 8) == 0);
  }

  {
    // Item 32: a radio switched off for a time (or back on with 0 seconds).
    Message a;
    a.type = MSG_RADIO_OFF;
    a.to = 0x1b3fb7e4;
    a.eventSeq = 77;
    a.value = RADIO_WIFI;
    a.secs = 86400;
    uint8_t b[14];
    size_t n = encodeMessage(a, b, sizeof b);
    Message r;
    CHECK(n == 12 && decodeMessage(b, n, r) && r.type == MSG_RADIO_OFF && r.to == 0x1b3fb7e4 && r.eventSeq == 77 &&
          r.value == RADIO_WIFI && r.secs == 86400);
    CHECK(!decodeMessage(b, 11, r));
    CHECK(encodeMessage(a, b, 11) == 0);
  }

  {
    // Bluetooth up to 24 hours (0.35.0): minutes after the seconds; older firmware reads the 7 bytes it knows.
    Message a;
    a.type = MSG_BLE_OPEN;
    a.to = 7;
    a.age = 3600;
    a.minutes = 1440;
    uint8_t b[10];
    size_t n = encodeMessage(a, b, sizeof b);
    Message r;
    CHECK(n == 9 && decodeMessage(b, n, r) && r.age == 3600 && r.minutes == 1440 && r.to == 7);
    Message o;
    CHECK(decodeMessage(b, 7, o) && o.age == 3600 && o.minutes == 0);
    a.minutes = 0;
    CHECK(encodeMessage(a, b, sizeof b) == 7);
    // check-in time left: plain seconds up to 60000, then minutes
    CHECK(bleEncode(0) == 0 && bleEncode(3600) == 3600 && bleEncode(60000) == 60000);
    CHECK(bleDecode(bleEncode(86400)) == 86400 && bleDecode(bleEncode(61000)) >= 61000 && bleDecode(bleEncode(61000)) < 61060);
    CHECK(bleDecode(BLE_NO_LIMIT) == BLE_NO_LIMIT && bleEncode(86400) < BLE_NO_LIMIT);
  }

  {
    // Item 50: firmware passed from the TX to an RX, a piece at a time, and its answers.
    Message a;
    a.type = MSG_OTA;
    a.to = 0x1b3fb7e4;
    a.eventSeq = 901;
    a.otaStep = OTA_BEGIN;
    a.otaSize = 1500000;
    for (int i = 0; i < 32; i++) a.hash[i] = (uint8_t)(i * 7);
    uint8_t b[MAX_PAYLOAD];
    size_t n = encodeMessage(a, b, sizeof b);
    Message r;
    CHECK(n == 48 && decodeMessage(b, n, r) && r.type == MSG_OTA && r.otaStep == OTA_BEGIN && r.otaSize == 1500000 && r.hash[31] == (uint8_t)(31 * 7));
    CHECK(!decodeMessage(b, 47, r));
    a.otaStep = OTA_DATA;
    a.otaOff = 123456;
    a.otaN = OTA_PIECE;
    for (size_t i = 0; i < OTA_PIECE; i++) a.otaData[i] = (uint8_t)(i ^ 0x5a);
    n = encodeMessage(a, b, sizeof b);
    Message d;
    CHECK(n == 13 + OTA_PIECE && decodeMessage(b, n, d) && d.otaOff == 123456 && d.otaN == OTA_PIECE && d.otaData[OTA_PIECE - 1] == (uint8_t)((OTA_PIECE - 1) ^ 0x5a));
    CHECK(!decodeMessage(b, n - 1, d));               // cut short: refused
    CHECK(pairFits(n) >= 1 && n <= MAX_PAYLOAD);      // a full piece fits a separate-key frame and the shared-key one
    a.otaN = OTA_PIECE + 1;
    CHECK(encodeMessage(a, b, sizeof b) == 0);         // never more than a piece
    b[12] = OTA_PIECE + 1;
    CHECK(!decodeMessage(b, sizeof b, d));
    a.otaStep = OTA_END;
    a.otaN = 0;
    CHECK(encodeMessage(a, b, sizeof b) == 12 && decodeMessage(b, 12, d) && d.otaStep == OTA_END);
    Message k;
    k.type = MSG_OTA_ACK;
    k.to = 0x0a0b0c0d;
    k.eventSeq = 901;
    k.value = OTA_ORDER;
    k.otaOff = 4096;
    n = encodeMessage(k, b, sizeof b);
    Message ka;
    CHECK(n == 12 && decodeMessage(b, n, ka) && ka.value == OTA_ORDER && ka.otaOff == 4096 && ka.to == 0x0a0b0c0d && ka.eventSeq == 901);
  }

  {  // Bluetooth power (0.47.0)
    Message p, d;
    p.type = MSG_BLE_POWER;
    p.to = 0x0a0b0c0d;
    p.flags = PWR_SET;
    p.value = BLE_PWR_HIGH;
    uint8_t b[16];
    size_t n = encodeMessage(p, b, sizeof b);
    CHECK(n == 7 && decodeMessage(b, n, d) && d.type == MSG_BLE_POWER && d.to == p.to && d.flags == PWR_SET && d.value == BLE_PWR_HIGH);
    CHECK(!decodeMessage(b, 6, d));
    b[6] = 4;  // no such level
    CHECK(!decodeMessage(b, 7, d));
  }

  {  // carried through another board (0.49.0)
    Message p, d;
    p.type = MSG_PIPE;
    p.to = 0x0a0b0c0d;
    p.eventSeq = 513;
    p.otaStep = PIPE_ANSWER;
    p.otaSize = 4000;
    p.otaOff = 3840;
    p.otaN = OTA_PIECE;
    for (size_t i = 0; i < OTA_PIECE; i++) p.otaData[i] = (uint8_t)(i * 3);
    uint8_t b[200];
    size_t n = encodeMessage(p, b, sizeof b);
    CHECK(n == 13 + OTA_PIECE && decodeMessage(b, n, d) && d.to == p.to && d.eventSeq == 513 && d.otaSize == 4000 && d.otaOff == 3840 && d.otaN == OTA_PIECE &&
          d.otaData[159] == (uint8_t)(159 * 3));
    CHECK(!decodeMessage(b, n - 1, d));
    b[7] = 5;  // no such step
    CHECK(!decodeMessage(b, n, d));
    p.otaStep = PIPE_ASK_GOT;
    CHECK(encodeMessage(p, b, sizeof b) == 12 && decodeMessage(b, 12, d) && d.otaOff == 3840 && d.otaN == 0);
  }

  printf(failures ? "%d FAILURES\n" : "all packet tests passed\n", failures);
  return failures ? 1 : 0;
}
