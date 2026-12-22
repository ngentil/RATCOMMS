// Passing an RX its firmware over bad air: all of it arrives, in order, at a useful speed, to an RX that knows nothing new (0.38.0).
#include <cstdio>
#include <cstdlib>
#include <deque>
#include <random>
#include "relaysend.h"
using namespace ratcomms;
#define CHECK(x) do { if (!(x)) { printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #x); exit(1); } } while (0)

struct Air { uint32_t at, off, n; bool gap; };

// Returns the ms it took, or 0 if it gave up. loss: of 1000 frames, each way. Frames take 12 ms there, 6 ms back; the RX's loop and flash add some.
static uint32_t run(uint32_t size, int loss, uint32_t deadFrom, uint32_t deadMs, uint32_t seed, bool old) {
  std::mt19937 r(seed);
  auto hit = [&](uint32_t t) { return (int)(r() % 1000) < loss || (t >= deadFrom && t < deadFrom + deadMs); };
  RelaySend s;
  std::deque<Air> there, back;
  uint32_t rx = 0, airFree = 0, sentAt = 0, sentOff = ~0u, got = 0;
  uint32_t t0 = 0xFFFFF000u;  // the clock wraps part way
  s.start(0, t0);
  for (uint32_t t = 1; t < 7200000; t++) {
    uint32_t now = t0 + t, off, n;
    if (t % 4 == 0) {
      if (old) {  // 0.47.0: one at a time, 250 ms
        if (got < size && (!sentAt || t - sentAt >= 250 || sentOff != got)) {
          off = got; n = size - got < 160 ? size - got : 160;
          sentAt = t; sentOff = off;
          airFree = (airFree > t ? airFree : t) + 12;
          if (!hit(t)) there.push_back({airFree, off, n, false});
        }
      } else if (s.due(size, now, off, n)) {
        CHECK(off + n <= size && n);
        airFree = (airFree > t ? airFree : t) + 12;
        if (!hit(t)) there.push_back({airFree, off, n, false});
      }
    }
    while (!there.empty() && there.front().at <= t) {
      Air a = there.front(); there.pop_front();
      bool gap = a.off > rx;
      if (a.off == rx) rx += a.n;
      airFree = (airFree > t ? airFree : t) + 6;
      if (!hit(t)) back.push_back({airFree + (rx % 4096 < 160 ? 45u : 2u), rx, 0, gap});
    }
    while (!back.empty() && back.front().at <= t) {
      Air a = back.front(); back.pop_front();
      s.answer(a.off, a.gap, now);
      if (a.off > got) got = a.off;
    }
    CHECK(old || s.got() <= rx);
    if ((old ? got : s.got()) == size) { CHECK(rx == size); return t; }
    if (!old && s.lost(now)) return 0;
  }
  return 0;
}

int main() {
  const uint32_t SIZE = 200001;
  uint32_t clean = run(SIZE, 0, 0, 0, 1, false);
  CHECK(clean && clean < 40000);
  for (uint32_t seed = 1; seed < 20; seed++) {
    uint32_t a = run(SIZE, 300, 0, 0, seed, false), b = run(SIZE, 300, 0, 0, seed, true);
    CHECK(a && b && a * 2 < b);                          // the air on the bench: at least twice as quick as before
    CHECK(run(SIZE, 700, 0, 0, seed, false));            // terrible air: slow, but it gets there
    CHECK(run(SIZE, 100, 5000, 30000, seed, false));     // nothing at all for 30 s: carries on
    CHECK(!run(SIZE, 100, 5000, 60000, seed, false));    // gone for a minute: says so
  }
  printf("clean %u ms, 30%% lost %u ms (was %u ms)\n", clean, run(SIZE, 300, 0, 0, 7, false), run(SIZE, 300, 0, 0, 7, true));

  RelaySend s; uint32_t off, n;
  s.start(3200, 10);                                     // carrying on part way
  CHECK(s.got() == 3200 && !s.due(3200, 20, off, n) && !s.lost(100000));  // waiting for the phone isn't the RX being gone
  CHECK(s.due(3300, 100000, off, n) && off == 3200 && n == 100);
  CHECK(!s.due(3300, 100010, off, n) && !s.lost(100010));
  s.answer(9999, false, 100020);
  CHECK(s.got() == 3200);                                // never sent that far
  CHECK(s.due(3300, 100080, off, n) && off == 3200);     // sent again soon
  s.answer(3300, false, 100090); s.answer(3300, false, 100091); s.answer(3200, false, 100092);
  CHECK(s.got() == 3300 && !s.due(3300, 100200, off, n));  // late and repeated answers send nothing
  printf("ok\n");
}
