// Commands carried through another board: whole and unchanged both ways over bad air, once only, and it says so when the far board is gone.
#include <cstdio>
#include <cstdlib>
#include <deque>
#include <random>
#include "pipe.h"
using namespace ratcomms;
#define CHECK(x) do { if (!(x)) { printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #x); exit(1); } } while (0)

struct Air { uint32_t at; Message m; };

// ms until the answer is back, 0 = gave up. runs: how many times the far board did the command.
static uint32_t trip(const std::string& ask, const std::string& ans, int loss, bool dead, uint32_t seed, int& runs) {
  std::mt19937 r(seed);
  auto ok = [&] { return !dead && (int)(r() % 1000) >= loss; };
  PipeOut askOut, ansOut;
  PipeIn askIn, ansIn;
  std::deque<Air> toFar, toNear;
  uint32_t t0 = 0xFFFFF800u;
  runs = 0;
  CHECK(askOut.start(2, 77, PIPE_ASK, ask, t0));
  ansIn.expect(2, 77);
  askIn.expect(1, 77);
  auto put = [&](std::deque<Air>& q, const Message& m, uint32_t t) {
    uint8_t b[250];
    size_t n = encodeMessage(m, b, sizeof b);
    Air a{t + 12, {}};
    CHECK(n && n <= 13 + OTA_PIECE && decodeMessage(b, n, a.m));
    if (ok()) q.push_back(a);
  };
  for (uint32_t t = 1; t < 120000; t++) {
    uint32_t now = t0 + t;
    if (t % 4 == 0) {
      Message a, b;
      if (askOut.due(a, now)) put(toFar, a, t);
      if (ansOut.due(b, now)) put(toNear, b, t);
    }
    while (!toFar.empty() && toFar.front().at <= t) {
      Message m = toFar.front().m, back; toFar.pop_front();
      bool again;
      if (m.otaStep == PIPE_ANSWER_GOT) { ansOut.answer(m, now); continue; }
      PipeIn::Got g = askIn.take(1, m, back, again);
      if (g != PipeIn::NOTHING) put(toNear, back, t);
      if (g == PipeIn::ALL) { runs++; CHECK(askIn.text() == ask); CHECK(ansOut.start(1, 77, PIPE_ANSWER, ans, now)); }
    }
    while (!toNear.empty() && toNear.front().at <= t) {
      Message m = toNear.front().m, back; toNear.pop_front();
      bool again;
      if (m.otaStep == PIPE_ASK_GOT) { askOut.answer(m, now); continue; }
      PipeIn::Got g = ansIn.take(2, m, back, again);
      if (g != PipeIn::NOTHING) put(toFar, back, t);
      if (g == PipeIn::ALL) { CHECK(ansIn.text() == ans); return t; }
    }
    if (askOut.lost(now)) return 0;
  }
  return 0;
}

int main() {
  std::string ask = "{\"cmd\":\"info\"}", ans, big;
  for (int i = 0; i < 4000; i++) ans += (char)(i * 7);
  for (size_t i = 0; i < PIPE_MAX; i++) big += (char)(i * 13);
  int runs;
  uint32_t clean = trip(ask, ans, 0, false, 1, runs);
  CHECK(clean && clean < 1500 && runs == 1);
  for (uint32_t s = 1; s < 30; s++) {
    CHECK(trip(ask, ans, 300, false, s, runs) && runs == 1);
    CHECK(trip(big, big, 100, false, s, runs) && runs == 1);
    CHECK(!trip(ask, ans, 0, true, s, runs) && runs == 0);
  }
  printf("clean %u ms, 30%% lost %u ms\n", clean, trip(ask, ans, 300, false, 5, runs));

  PipeOut o;
  CHECK(!o.start(2, 1, PIPE_ASK, "", 0) && !o.start(2, 1, PIPE_ASK, big + "x", 0) && !o.on());
  PipeIn in;
  Message m, back;
  bool again;
  m.otaStep = PIPE_ASK; m.eventSeq = 9; m.otaSize = 5; m.otaOff = 0; m.otaN = 5;
  CHECK(in.take(1, m, back, again) == PipeIn::NOTHING);                        // nobody expected
  in.expect(1, 9);
  CHECK(in.take(3, m, back, again) == PipeIn::NOTHING);                        // another board
  m.eventSeq = 8; CHECK(in.take(1, m, back, again) == PipeIn::NOTHING); m.eventSeq = 9;
  m.otaOff = 1; CHECK(in.take(1, m, back, again) == PipeIn::NOTHING); m.otaOff = 0;   // past its own end
  CHECK(in.take(1, m, back, again) == PipeIn::ALL && back.otaOff == 5 && !again);
  CHECK(in.take(1, m, back, again) == PipeIn::MORE && again && back.otaOff == 5);     // the same again never runs twice
  printf("ok\n");
}
