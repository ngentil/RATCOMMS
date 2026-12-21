// Host test for Bluetooth between boards (item 30): a real sealed frame in an advert, chained reports put back
// together, the send queue, and when a phone may connect to a board on the link.
// Build: g++ -std=c++17 -I../src test_btlink.cpp ../src/btlink.cpp ../src/packet.cpp -lmbedcrypto -o t && ./t
#include <stdio.h>
#include <string.h>

#include "btlink.h"
#include "packet.h"

using namespace btlink;

static int failures = 0;
#define CHECK(c)                                   \
  do {                                             \
    if (!(c)) {                                    \
      printf("FAIL line %d: %s\n", __LINE__, #c); \
      failures++;                                  \
    }                                              \
  } while (0)

int main() {
  // The biggest real frame (250 bytes) fits one advert, and comes back out unchanged.
  uint8_t key[32], pt[ratcomms::MAX_PAYLOAD];
  memset(key, 0x5A, 32);
  memset(pt, 0x33, sizeof pt);
  ratcomms::Header h;
  memcpy(h.group, "BT01", 4);
  h.sender = 0xA1B2C3D4;
  h.counter = 7;
  uint8_t frame[ratcomms::MAX_FRAME];
  size_t fl = ratcomms::seal(key, h, pt, sizeof pt, frame, sizeof frame);
  CHECK(fl == ratcomms::MAX_FRAME);
  uint8_t ad[300];
  size_t al = wrapAd(frame, fl, ad, sizeof ad);
  CHECK(al == fl + 6);
  size_t got = 0;
  const uint8_t* in = unwrapAd(ad, al, got);
  CHECK(in && got == fl && !memcmp(in, frame, fl));
  uint8_t plain[ratcomms::MAX_PAYLOAD];
  ratcomms::Header hh;
  int pl = ratcomms::open(key, h.group, in, got, hh, plain, sizeof plain);
  CHECK(pl == (int)sizeof pt && hh.sender == h.sender);
  CHECK(wrapAd(frame, 251, ad, sizeof ad) == 0);  // too big for one field
  // Someone else's advert, or junk: not ours.
  uint8_t other[] = {2, 0x01, 0x06, 5, 0xFF, 0x4C, 0x00, 0x02, 0x15};
  CHECK(!unwrapAd(other, sizeof other, got));
  uint8_t bad[] = {9, 0xFF};
  CHECK(!unwrapAd(bad, sizeof bad, got));

  // Chained reports: put back together per advertiser; a truncated one is thrown away.
  Joiner j;
  uint8_t a1[6] = {1, 2, 3, 4, 5, 6}, a2[6] = {9, 9, 9, 9, 9, 9};
  const uint8_t* out = nullptr;
  size_t on = 0;
  CHECK(!j.add(a1, 1, Joiner::INCOMPLETE, ad, 200, 1000, out, on));
  CHECK(!j.add(a2, 1, Joiner::INCOMPLETE, ad, 50, 1001, out, on));  // another board in between
  CHECK(j.add(a1, 1, Joiner::COMPLETE, ad + 200, al - 200, 1010, out, on) && on == al && !memcmp(out, ad, al));
  CHECK(!j.add(a2, 1, Joiner::TRUNCATED, ad + 50, 10, 1020, out, on));
  CHECK(j.add(a2, 1, Joiner::COMPLETE, ad, 30, 1030, out, on) && on == 30);  // starts again cleanly
  CHECK(!j.add(a1, 1, Joiner::INCOMPLETE, ad, 100, 2000, out, on));
  CHECK(j.add(a1, 1, Joiner::COMPLETE, ad, 20, 2500, out, on) && on == 20);  // stale half dropped after 100 ms

  // The send queue: in order; the oldest goes when it's full.
  TxQueue q;
  uint8_t f[3] = {1, 2, 3};
  for (int i = 0; i < TxQueue::MAX + 2; i++) {
    f[0] = (uint8_t)i;
    CHECK(q.push(f, 3));
  }
  CHECK(q.size() == TxQueue::MAX);
  size_t n = 0;
  const uint8_t* p = q.pop(n);
  CHECK(p && n == 3 && p[0] == 2);  // 0 and 1 were dropped
  while (q.pop(n)) {}
  CHECK(q.size() == 0 && !q.pop(n));
  CHECK(!q.push(f, 0) && !q.push(frame, TxQueue::CAP + 1));

  // Phone Bluetooth on a board on the link.
  Gate g;
  g.begin(false, 0);
  CHECK(!g.phoneAllowed(1000) && g.linkRuns(1000));
  CHECK(g.phoneAllowed(Gate::SAFETY_MS));  // never linked, nobody heard in 5 minutes: the safety net opens
  CHECK(g.heard());                        // the first link ever: saved
  CHECK(!g.phoneAllowed(Gate::SAFETY_MS + 1) && g.linkedOnce());
  CHECK(!g.heard());                       // only the first time
  g.begin(true, 0);                        // after a power cut, linked before: off for good
  CHECK(!g.phoneAllowed(Gate::SAFETY_MS * 3));
  g.pause(1000);                           // the interrupt sequence: phone in, link paused, for 10 minutes
  CHECK(g.phoneAllowed(2000) && !g.linkRuns(2000) && g.pausedLeftMs(2000) == Gate::PAUSE_MS - 1000 + 1);
  CHECK(!g.phoneAllowed(1000 + Gate::PAUSE_MS + 2) && g.linkRuns(1000 + Gate::PAUSE_MS + 2));
  g.pause(5000);
  g.resume();                              // "Resume link" in the app
  CHECK(g.linkRuns(5001) && !g.phoneAllowed(5001));
  if (failures) {
    printf("%d Bluetooth link test(s) failed\n", failures);
    return 1;
  }
  printf("all Bluetooth link tests passed\n");
  return 0;
}
