// PC test for switch combos: g++ -std=c++17 -I../src test_combo.cpp ../src/combo.cpp -o t && ./t
#include <stdio.h>
#include "combo.h"
using namespace ratcomms;

static bool in[17];
static bool known = true;
static bool rd(const ComboRef& r, bool& on) { if (!known) return false; on = in[r.in]; return true; }
static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL line %d: %s\n", __LINE__, #c); fails++; } } while (0)

static uint32_t t = 0;
static bool run(ComboWatch& w, int ms) {  // advance time in 10 ms ticks, true if the combo fired
  bool fired = false;
  for (int i = 0; i < ms / 10; i++) { t += 10; fired |= w.update(t, rd); }
  return fired;
}
static bool press(ComboWatch& w, int ch, int downMs = 100, int upMs = 150) {
  in[ch] = true; bool f = run(w, downMs); in[ch] = false; f |= run(w, upMs); return f;
}

int main() {
  const int IGN = 1, HORN = 2, START = 3;
  Combo c;
  c.cond[0].ref.in = IGN; c.cond[0].want = true; c.nCond = 1;
  c.step[0].ref.in = HORN; c.step[0].presses = 3;
  c.step[1].ref.in = START; c.step[1].holdMs = 2000;
  c.nStep = 2;
  c.timed = true;  // these first tests check hold times
  ComboWatch w;
  w.configure(c);

  // 1. Done properly: ignition on, horn x3, hold start 2 s.
  in[IGN] = true; run(w, 50);
  CHECK(!press(w, HORN)); CHECK(!press(w, HORN)); CHECK(!press(w, HORN));
  CHECK(w.stepIndex() == 1);
  in[START] = true; CHECK(!run(w, 2100)); in[START] = false; CHECK(run(w, 200));

  // 2. Ignition off: nothing happens.
  in[IGN] = false; run(w, 50);
  press(w, HORN); press(w, HORN); press(w, HORN);
  in[START] = true; CHECK(!run(w, 2500)); in[START] = false; run(w, 50);

  // 3. Too few presses then a long pause: starts again.
  in[IGN] = true; run(w, 50);
  press(w, HORN); press(w, HORN); run(w, 2000);
  CHECK(w.stepIndex() == 0);
  in[START] = true; CHECK(!run(w, 2500)); in[START] = false; run(w, 50);

  // 4. Hold too short: no.
  press(w, HORN); press(w, HORN); press(w, HORN);
  in[START] = true; CHECK(!run(w, 1000)); in[START] = false; CHECK(!run(w, 200));

  // 5. Start already held before its step: must be released first.
  w.configure(c); run(w, 50);
  in[START] = true;
  press(w, HORN); press(w, HORN); press(w, HORN);
  CHECK(!run(w, 3000));  // held through: doesn't count
  in[START] = false; run(w, 100);
  in[START] = true; CHECK(!run(w, 2100)); in[START] = false; CHECK(run(w, 200));

  // 6. Unknown input (partner board not heard): resets, never fires.
  known = false; press(w, HORN); known = true;
  CHECK(w.stepIndex() == 0);

  // 7. Empty combo never fires.
  Combo none; ComboWatch w2; w2.configure(none);
  in[HORN] = true; CHECK(!w2.update(t, rd)); in[HORN] = false;

  // 8. Two people: hold the brake 1 s and keep it held while the horn goes twice.
  {
    const int BRAKE = 4;
    Combo g;
    g.step[0].ref.in = BRAKE; g.step[0].holdMs = 1000; g.step[0].keep = true;
    g.step[1].ref.in = HORN; g.step[1].presses = 2;
    g.nStep = 2;
    ComboWatch gw; gw.configure(g); run(gw, 50);
    in[BRAKE] = true; CHECK(!run(gw, 1100));
    CHECK(!press(gw, HORN)); CHECK(press(gw, HORN));
    in[BRAKE] = false; run(gw, 100);
    // Let go of the brake half way: starts again.
    in[BRAKE] = true; run(gw, 1100);
    press(gw, HORN); in[BRAKE] = false; run(gw, 50);
    CHECK(gw.stepIndex() == 0);
    CHECK(!press(gw, HORN));
  }
  // 9. Custom gaps and a whole-sequence time limit.
  {
    Combo g;
    g.step[0].ref.in = HORN; g.step[0].presses = 2;
    g.step[1].ref.in = START; g.step[1].presses = 1;
    g.nStep = 2; g.pressGapMs = 3000; g.stepGapMs = 500; g.totalMs = 2000;
    ComboWatch gw; gw.configure(g); in[IGN] = false; run(gw, 50);
    // Presses 2.5 s apart are fine here (default would give up after 1.5 s)... but blow the 2 s total.
    press(gw, HORN); run(gw, 2400); press(gw, HORN); CHECK(!press(gw, START));
    // Quick enough: fires.
    run(gw, 600);
    press(gw, HORN); press(gw, HORN); CHECK(press(gw, START));
    // Too slow between steps (step gap 0.5 s): no.
    press(gw, HORN); press(gw, HORN); run(gw, 700); CHECK(!press(gw, START));
  }

  // 10. Order only (the default): a hold of any length counts as one press.
  {
    Combo g;
    g.step[0].ref.in = HORN; g.step[0].presses = 2;
    g.step[1].ref.in = START; g.step[1].holdMs = 3000;
    g.nStep = 2;
    ComboWatch gw; gw.configure(g); in[IGN] = false; run(gw, 50);
    press(gw, HORN); press(gw, HORN); CHECK(press(gw, START, 300));
    press(gw, HORN); press(gw, HORN); CHECK(press(gw, START, 6000));
  }
  // 11. Debounce: taps shorter than 80 ms (bounce, a flickering wire) never count.
  {
    Combo g;
    g.step[0].ref.in = HORN; g.step[0].presses = 3;
    g.nStep = 1;
    ComboWatch gw; gw.configure(g); run(gw, 50);
    CHECK(!press(gw, HORN, 30, 30)); CHECK(!press(gw, HORN, 30, 30)); CHECK(!press(gw, HORN, 30, 300));
    CHECK(gw.stepIndex() == 0);
    // A real press that bounces on the way down and up still counts once.
    for (int k = 0; k < 3; k++) {
      bool f = false;
      in[HORN] = true; f |= run(gw, 10); in[HORN] = false; f |= run(gw, 10); in[HORN] = true; f |= run(gw, 120);
      in[HORN] = false; f |= run(gw, 10); in[HORN] = true; f |= run(gw, 10); in[HORN] = false; f |= run(gw, 150);
      CHECK(f == (k == 2));
    }
  }
  // 12. Timed holds get slack: 2 s recorded counts from 1.5 to 2.5 s; a short dropout doesn't break it.
  {
    Combo g;
    g.step[0].ref.in = START; g.step[0].holdMs = 2000;
    g.nStep = 1; g.timed = true;
    ComboWatch gw; gw.configure(g); run(gw, 50);
    CHECK(press(gw, START, 1600, 250));
    CHECK(press(gw, START, 2400, 250));
    CHECK(!press(gw, START, 1300, 250));
    CHECK(!press(gw, START, 2800, 250));
    in[START] = true; run(gw, 1000); in[START] = false; run(gw, 100); in[START] = true; run(gw, 900);
    in[START] = false; CHECK(run(gw, 250));
    // 10 s recorded: 25% = 2.5 s either way.
    g.step[0].holdMs = 10000; gw.configure(g); run(gw, 50);
    CHECK(press(gw, START, 8000, 250));
    CHECK(press(gw, START, 12300, 250));
    CHECK(!press(gw, START, 7000, 250));
  }

  printf(fails ? "%d FAILED\n" : "combo tests passed\n", fails);
  return fails ? 1 : 0;
}
