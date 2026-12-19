// Item 30 test build: the message in a real sealed Ratcomms frame, the advert wrapper, putting chained
// reports back together, and the round-trip results.
#include <stdio.h>
#include <string.h>
#include "btlink.h"
#include "packet.h"
using namespace btlink;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

int main() {
  // A ping padded to the biggest payload, sealed as a real frame: 250 bytes, the most an advert has to carry.
  uint8_t key[32], group[4] = {'B', 'T', '0', '1'};
  memset(key, 0x5A, 32);
  Msg m;
  m.kind = KIND_PING;
  m.seq = 513;
  m.from = 0xA1B2C3D4;
  m.sentMs = 123456;
  uint8_t pt[ratcomms::MAX_PAYLOAD];
  size_t pl = encodeMsg(m, pt, sizeof pt, ratcomms::MAX_PAYLOAD);
  CHECK(pl == ratcomms::MAX_PAYLOAD);
  ratcomms::Header h;
  memcpy(h.group, group, 4);
  h.sender = m.from;
  h.counter = 7;
  uint8_t frame[ratcomms::MAX_FRAME];
  size_t fl = ratcomms::seal(key, h, pt, pl, frame, sizeof frame);
  CHECK(fl == ratcomms::MAX_FRAME);
  uint8_t ad[300];
  size_t al = wrapAd(frame, fl, ad, sizeof ad);
  CHECK(al == fl + 6 && ad[0] == 255);  // one field, exactly the most an AD field can say
  size_t got = 0;
  const uint8_t* f = unwrapAd(ad, al, got);
  CHECK(f && got == fl);
  ratcomms::Header h2;
  uint8_t pt2[ratcomms::MAX_PAYLOAD];
  int n = ratcomms::open(key, group, f, got, h2, pt2, sizeof pt2);
  Msg back;
  CHECK(n == (int)pl && decodeMsg(pt2, n, back) && back.kind == KIND_PING && back.seq == 513 && back.from == 0xA1B2C3D4 && back.sentMs == 123456);
  // Somebody else's advert (a phone, a beacon) is ignored; a smaller message too.
  uint8_t other[] = {2, 0x01, 0x06, 5, 0xFF, 0x4C, 0x00, 1, 2};
  CHECK(unwrapAd(other, sizeof other, got) == nullptr);
  CHECK(encodeMsg(m, pt, sizeof pt, 0) == MSG_LEN);
  CHECK(wrapAd(frame, 251, ad, sizeof ad) == 0);  // too big for one field

  // Chained reports: incomplete, incomplete, complete, put back in order; a truncated one is dropped.
  {
    Joiner j;
    uint8_t a1[6] = {1, 2, 3, 4, 5, 6}, a2[6] = {9, 9, 9, 9, 9, 9};
    const uint8_t* out;
    size_t ol;
    CHECK(!j.add(a1, 0, Joiner::INCOMPLETE, ad, 100, 1000, out, ol));
    CHECK(!j.add(a2, 0, Joiner::INCOMPLETE, other, 4, 1001, out, ol));  // another board's in between
    CHECK(!j.add(a1, 0, Joiner::INCOMPLETE, ad + 100, 100, 1002, out, ol));
    CHECK(j.add(a1, 0, Joiner::COMPLETE, ad + 200, al - 200, 1003, out, ol) && ol == al && !memcmp(out, ad, al));
    CHECK(!j.add(a1, 0, Joiner::INCOMPLETE, ad, 100, 2000, out, ol));
    CHECK(!j.add(a1, 0, Joiner::TRUNCATED, ad + 100, 50, 2001, out, ol));
    CHECK(j.add(a1, 0, Joiner::COMPLETE, ad, 40, 2002, out, ol) && ol == 40);  // the next one starts clean
    // a chain that stopped half way is forgotten after 100 ms
    CHECK(!j.add(a1, 0, Joiner::INCOMPLETE, ad, 100, 3000, out, ol));
    CHECK(j.add(a1, 0, Joiner::COMPLETE, ad, 30, 3200, out, ol) && ol == 30);
  }

  // Waiting for pongs: answered, lost after the timeout, late ones not counted twice.
  {
    Waiting w;
    Stats s;
    uint32_t rtt;
    w.sent(1, 0); s.sent++;
    w.sent(2, 1000); s.sent++;
    w.sent(3, 2000); s.sent++;
    CHECK(w.pong(1, 45, rtt) && rtt == 45);
    s.answer(rtt, -80, -77);
    CHECK(!w.pong(1, 60, rtt));  // a second copy of the same pong
    s.lost += w.expire(3100, 2000);
    CHECK(s.lost == 1);  // 2 went unanswered
    CHECK(!w.pong(2, 3200, rtt));  // too late
    CHECK(w.pong(3, 2090, rtt) && rtt == 90);
    s.answer(rtt, -92, -70);
    CHECK(s.answered == 2 && s.minMs == 45 && s.maxMs == 90 && s.avgMs() == 67 && s.weakestHere == -92 && s.weakestThere == -77);
    CHECK(s.lostPermille() == 333);
  }
  if (fails) { printf("%d failed\n", fails); return 1; }
  printf("bluetooth link test build ok\n");
  return 0;
}
