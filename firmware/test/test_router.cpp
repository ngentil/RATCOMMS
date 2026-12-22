// Host test for the wiring-map logic.
// Build: g++ -std=c++17 -I../src test_router.cpp ../src/router.cpp -o r && ./r
#include <stdio.h>

#include <initializer_list>
#include "router.h"

using namespace ratcomms;

static int failures = 0;
#define CHECK(c)                                     \
  do {                                               \
    if (!(c)) {                                      \
      printf("FAIL line %d: %s\n", __LINE__, #c);   \
      failures++;                                    \
    }                                                \
  } while (0)

int main() {
  const uint32_t GATE_BTN = 0xAAAA0001, HOUSE_BTN = 0xAAAA0002;
  MapEntry maps[] = {
      {GATE_BTN, 1, 1, MODE_PULSE, 1000, false},   // gate keypad -> relay 1, 1 s pulse
      {HOUSE_BTN, 1, 1, MODE_PULSE, 1000, false},  // house button -> same relay
      {HOUSE_BTN, 2, 2, MODE_FOLLOW, 0, false},    // house switch -> relay 2 follows
      {GATE_BTN, 2, 3, MODE_TOGGLE, 0, false},     // gate button 2 toggles relay 3
      {GATE_BTN, 3, 4, MODE_FOLLOW, 0, true},      // inverted follow
  };
  Router r;
  r.configure(maps, 5, 15000);

  // Boot: nothing heard -> all off, fault.
  CHECK(!r.output(1) && !r.output(2) && !r.output(3));
  CHECK(r.fault());

  uint32_t t = 1000;
  r.onHeartbeat(GATE_BTN, 0, t);
  r.onHeartbeat(HOUSE_BTN, 0, t);
  CHECK(!r.fault());
  CHECK(r.output(4));  // inverted follow: input 3 inactive -> output on

  // Pulse: press gate button 1.
  r.onEvent(GATE_BTN, 1, 1, true, 0x1, t);
  CHECK(r.output(1));
  r.onEvent(GATE_BTN, 1, 1, true, 0x1, t + 10);  // same event repeated: no restart
  r.tick(t + 999);
  CHECK(r.output(1));
  r.tick(t + 1001);
  CHECK(!r.output(1));
  r.onEvent(GATE_BTN, 2, 1, false, 0x0, t + 1100);  // release: no effect on pulse
  CHECK(!r.output(1));

  // Follow.
  t = 3000;
  r.onEvent(HOUSE_BTN, 1, 2, true, 0x2, t);
  CHECK(r.output(2));
  r.onHeartbeat(HOUSE_BTN, 0x0, t + 500);  // heartbeat resyncs a missed release
  CHECK(!r.output(2));

  // Toggle: press, repeat (ignored), release, press again.
  r.onEvent(GATE_BTN, 3, 2, true, 0x2, t);
  CHECK(r.output(3));
  r.onEvent(GATE_BTN, 3, 2, true, 0x2, t + 5);
  CHECK(r.output(3));
  r.onEvent(GATE_BTN, 4, 2, false, 0x0, t + 100);
  CHECK(r.output(3));
  r.onEvent(GATE_BTN, 5, 2, true, 0x2, t + 200);
  CHECK(!r.output(3));

  // Unknown sender is ignored.
  r.onEvent(0xDEADBEEF, 1, 1, true, 0xFFFF, t);
  CHECK(!r.output(1));

  // Silence: house button goes quiet, gate keeps talking.
  r.onEvent(HOUSE_BTN, 2, 2, true, 0x2, t);
  CHECK(r.output(2));
  r.onEvent(GATE_BTN, 6, 2, true, 0x2, t + 10000);  // toggles relay 3 back on
  CHECK(r.output(3));
  r.tick(t + 15001);
  CHECK(!r.output(2));  // house lost -> its output safe
  CHECK(r.fault());
  CHECK(!r.sourceOnline(HOUSE_BTN) && r.sourceOnline(GATE_BTN));
  CHECK(r.output(3));   // gate still alive -> its output untouched
  r.tick(t + 25011);
  CHECK(!r.output(3));  // now gate lost too
  r.onHeartbeat(HOUSE_BTN, 0x0, t + 26000);
  CHECK(r.sourceOnline(HOUSE_BTN));

  // Timer wrap-around near 2^32 ms.
  Router w;
  MapEntry pm[] = {{GATE_BTN, 1, 1, MODE_PULSE, 1000, false}};
  w.configure(pm, 1, 15000);
  uint32_t near = 0xFFFFFF00u;
  w.onHeartbeat(GATE_BTN, 0, near);
  w.onEvent(GATE_BTN, 9, 1, true, 1, near);
  w.tick(near + 500);  // wraps past zero
  CHECK(w.output(1));
  w.tick(near + 1001);
  CHECK(!w.output(1));
  CHECK(!w.fault());

  // ---------- vehicle features (Ratwire) ----------
  {
    const uint32_t BIKE = 0xB1CE0001;
    MapEntry vm[16];
    int n = 0;
    MapEntry e;
    e = {BIKE, 1, 1, MODE_FLASH, 375, false}; e.cancelMs = 20000; e.other = 2; vm[n++] = e;  // left
    e = {BIKE, 2, 2, MODE_FLASH, 375, false}; e.cancelMs = 20000; e.other = 1; vm[n++] = e;  // right
    e = {BIKE, 3, 1, MODE_FLASH, 375, false}; vm[n++] = e;                                    // hazard
    e = {BIKE, 3, 2, MODE_FLASH, 375, false}; vm[n++] = e;
    e = {BIKE, 4, 3, MODE_BRAKE, 60, false}; e.count = 3; vm[n++] = e;                        // brake
    e = {BIKE, 5, 4, MODE_FOLLOW, 0, false};                                                  // starter
    e.req[0].src = BIKE; e.req[0].in = 6; e.req[0].want = true;                               //  kill = run
    e.req[1].src = BIKE; e.req[1].in = 7; e.req[1].want = true; e.req[1].any = true;          //  clutch in
    e.req[2].src = BIKE; e.req[2].in = 8; e.req[2].want = true; e.req[2].any = true;          //  or neutral
    vm[n++] = e;
    e = {BIKE, 9, 5, MODE_LEVEL, 0, false}; e.gesture = GEST_SHORT; e.count = 3; vm[n++] = e; // grips
    e = {BIKE, 10, 6, MODE_TOGGLE, 0, false}; e.gesture = GEST_LONG; vm[n++] = e;
    e = {BIKE, 10, 7, MODE_TOGGLE, 0, false}; e.gesture = GEST_MULTI; e.presses = 2; vm[n++] = e;
    e = {BIKE, 10, 8, MODE_PULSE, 1000, false}; e.gesture = GEST_SHORT; vm[n++] = e;
    e = {BIKE, 11, 9, MODE_DELAY_OFF, 5000, false}; vm[n++] = e;                              // courtesy
    Router v;
    v.configure(vm, n, 15000);
    uint16_t mask = 0;
    uint16_t seq = 100;
    auto press = [&](uint8_t ch, bool on, uint32_t at) {
      if (on) mask |= 1u << (ch - 1); else mask &= ~(1u << (ch - 1));
      v.onEvent(BIKE, ++seq, ch, on, mask, at);
    };
    uint32_t T = 750000;  // a multiple of 750: flash phase starts "on"
    v.onHeartbeat(BIKE, 0, T);
    CHECK(!v.output(1) && !v.output(2));

    // Left indicator: flashes on/off at 375 ms.
    press(1, true, T); press(1, false, T + 50);
    v.tick(T + 100); CHECK(v.output(1));
    v.tick(T + 400); CHECK(!v.output(1));
    v.tick(T + 800); CHECK(v.output(1));
    // Right cancels left.
    press(2, true, T + 900); press(2, false, T + 950);
    v.tick(T + 1500); CHECK(!v.output(1)); CHECK(v.output(2));
    // Auto-cancel after 20 s.
    v.tick(T + 900 + 20001); CHECK(!v.output(2));
    v.tick(T + 900 + 20001 + 375); CHECK(!v.output(2));
    // Hazard: both flash together; press again: both stop.
    uint32_t H = T + 30000;
    press(3, true, H); press(3, false, H + 50);
    v.tick(H + 100); CHECK(v.output(1) && v.output(2));
    v.tick(H + 400); CHECK(!v.output(1) && !v.output(2));
    press(3, true, H + 1000); press(3, false, H + 1050);
    v.tick(H + 1500); CHECK(!v.output(1) && !v.output(2));

    // Brake: 3 quick flashes, then solid while held; off when released.
    uint32_t B = T + 60000;
    press(4, true, B);
    v.tick(B + 10); CHECK(v.output(3));
    v.tick(B + 70); CHECK(!v.output(3));
    v.tick(B + 130); CHECK(v.output(3));
    v.tick(B + 400); CHECK(v.output(3));
    v.tick(B + 2000); CHECK(v.output(3));
    press(4, false, B + 3000);
    v.tick(B + 3010); CHECK(!v.output(3));

    // Starter: kill switch must be run, and clutch in OR neutral.
    uint32_t S = T + 90000;
    press(5, true, S);
    CHECK(!v.output(4));                 // kill off, no clutch
    press(6, true, S + 10);
    CHECK(!v.output(4));                 // kill run, still no clutch/neutral
    press(8, true, S + 20);
    CHECK(v.output(4));                  // in neutral: allowed
    press(8, false, S + 30);
    CHECK(!v.output(4));
    press(7, true, S + 40);
    CHECK(v.output(4));                  // clutch in: allowed
    press(6, false, S + 50);
    CHECK(!v.output(4));                 // kill switch off: blocked
    press(5, false, S + 60); press(7, false, S + 60);

    // Heated grips: each short press steps 1/3, 2/3, full, off.
    uint32_t G = T + 120000;  // multiple of 2000
    press(9, true, G); press(9, false, G + 100);
    v.tick(G + 2000 + 100); CHECK(v.output(5));       // 100 ms into the cycle: on
    v.tick(G + 2000 + 1000); CHECK(!v.output(5));     // past 1/3: off
    press(9, true, G + 5000); press(9, false, G + 5100);
    press(9, true, G + 5200); press(9, false, G + 5300);
    v.tick(G + 6000 + 1990); CHECK(v.output(5));      // full: always on
    press(9, true, G + 9000); press(9, false, G + 9100);
    v.tick(G + 10000 + 100); CHECK(!v.output(5));     // off

    // One button, three jobs: short = pulse, double = toggle out 7, long = toggle out 6.
    uint32_t M = T + 150000;
    press(10, true, M); press(10, false, M + 100);
    v.tick(M + 200); CHECK(!v.output(8));             // waiting: might be a double press
    v.tick(M + 100 + 351); CHECK(v.output(8));        // it was a short press
    uint32_t D = M + 5000;
    press(10, true, D); press(10, false, D + 80);
    press(10, true, D + 200); press(10, false, D + 280);
    v.tick(D + 280 + 351); CHECK(v.output(7));        // double press
    uint32_t L = D + 5000;
    press(10, true, L);
    v.tick(L + 601); CHECK(v.output(6));              // long press fires while held
    press(10, false, L + 900);
    v.tick(L + 900 + 400); CHECK(v.output(6) && v.output(7));  // release after long: nothing else

    // Courtesy light: on with the door, stays on 5 s after it closes.
    uint32_t C = T + 200000;
    press(11, true, C); CHECK(v.output(9));
    press(11, false, C + 1000);
    v.tick(C + 5900); CHECK(v.output(9));
    v.tick(C + 6001); CHECK(!v.output(9));
    press(11, true, C + 7000); press(11, false, C + 7100);
    v.tick(C + 9000); CHECK(v.output(9));
    press(11, true, C + 9500);                         // reopened: stays on
    v.tick(C + 20000); CHECK(v.output(9));

    // Source lost: everything off.
    v.tick(C + 9500 + 15001); CHECK(!v.output(9));
  }

  {  // flash while held (car stalk / trailer)
    const uint32_t CAR = 0xCA000001;
    MapEntry fm[] = {{CAR, 1, 1, MODE_FLASH_HOLD, 375, false}};
    Router f;
    f.configure(fm, 1, 15000);
    uint32_t T = 750000;
    f.onHeartbeat(CAR, 0, T);
    f.onEvent(CAR, 1, 1, true, 1, T);
    f.tick(T + 10); CHECK(f.output(1));
    f.tick(T + 400); CHECK(!f.output(1));
    f.tick(T + 760); CHECK(f.output(1));
    f.onEvent(CAR, 2, 1, false, 0, T + 800);
    f.tick(T + 1500); CHECK(!f.output(1));
  }

  {  // two follow inputs on one output: either turns it on
    const uint32_t CAR = 0xCA000002;
    MapEntry om[] = {{CAR, 1, 1, MODE_FOLLOW, 0, false}, {CAR, 2, 1, MODE_FOLLOW, 0, false}};
    Router o;
    o.configure(om, 2, 15000);
    o.onHeartbeat(CAR, 0, 1000); CHECK(!o.output(1));
    o.onEvent(CAR, 1, 1, true, 0x1, 1100); CHECK(o.output(1));
    o.onEvent(CAR, 2, 2, true, 0x3, 1200); CHECK(o.output(1));
    o.onEvent(CAR, 3, 1, false, 0x2, 1300); CHECK(o.output(1));   // pass still held
    o.onEvent(CAR, 4, 2, false, 0x0, 1400); CHECK(!o.output(1));
  }

  // ---------- one sender, many kinds of input on one output ----------
  const uint32_t TX = 0x77000001;
  {
    MapEntry m[] = {{TX, 1, 1, MODE_TOGGLE, 0, false}, {TX, 2, 1, MODE_FOLLOW, 0, false}, {TX, 3, 1, MODE_PULSE, 1000, false}};
    Router r;
    r.configure(m, 3, 15000);
    r.onHeartbeat(TX, 0, 1000);
    r.onEvent(TX, 1, 1, true, 0x1, 1100); CHECK(r.output(1));     // toggled on
    r.onEvent(TX, 2, 1, false, 0x0, 1200); CHECK(r.output(1));
    r.onHeartbeat(TX, 0, 2000); CHECK(r.output(1));               // a heartbeat doesn't undo a toggle
    r.onEvent(TX, 3, 2, true, 0x2, 2100);
    r.onEvent(TX, 4, 2, false, 0x0, 2200); CHECK(r.output(1));    // held input let go: still toggled on
    r.onEvent(TX, 5, 3, true, 0x4, 2300); r.tick(3400); CHECK(r.output(1));  // pulse over: still toggled on
    r.onEvent(TX, 6, 1, true, 0x1, 3500); CHECK(!r.output(1));
  }
  {  // keep running after the input stops
    MapEntry m[] = {{TX, 1, 1, MODE_FOLLOW, 0, false}};
    Router r;
    r.configure(m, 1, 15000);
    OutOpt o; o.tailMs = 3000; r.setOut(1, o);
    r.onHeartbeat(TX, 0, 1000); r.tick(1000); CHECK(!r.output(1));
    r.onEvent(TX, 1, 1, true, 1, 1100); r.tick(1100); CHECK(r.output(1));
    r.onEvent(TX, 2, 1, false, 0, 2000); r.tick(2000); CHECK(r.output(1));
    r.tick(4999); CHECK(r.output(1));
    r.tick(5001); CHECK(!r.output(1));
    r.onEvent(TX, 3, 1, true, 1, 6000); r.tick(6000);
    r.tick(21001); CHECK(!r.output(1));                           // link lost: no running on
  }
  {  // what happens when the link drops
    MapEntry m[] = {{TX, 1, 1, MODE_FOLLOW, 0, false}, {TX, 1, 2, MODE_FOLLOW, 0, false}, {TX, 1, 3, MODE_FOLLOW, 0, false},
                    {TX, 2, 4, MODE_TOGGLE, 0, false}, {TX, 3, 5, MODE_FLASH, 375, false}};
    Router r;
    r.configure(m, 5, 15000);
    OutOpt hold; hold.hold = true;
    OutOpt on; on.failOn = true;
    r.setOut(2, hold); r.setOut(3, on); r.setOut(4, hold); r.setOut(5, hold);
    CHECK(!r.output(1) && !r.output(2) && r.output(3));           // never heard: 3 is wired to come on
    r.onHeartbeat(TX, 0, 1000); r.tick(1000);
    CHECK(!r.output(1) && !r.output(2) && !r.output(3));
    r.onEvent(TX, 1, 1, true, 1, 1100); r.onEvent(TX, 2, 2, true, 3, 1200); r.onEvent(TX, 3, 3, true, 7, 1300); r.tick(1400);
    CHECK(r.output(1) && r.output(2) && r.output(3) && r.output(4));
    r.tick(16301);
    CHECK(!r.output(1) && r.output(2) && r.output(3) && r.output(4));  // off / held / on / held toggle
    r.tick(750000); CHECK(r.output(5)); r.tick(750400); CHECK(!r.output(5));  // a held indicator keeps flashing
    r.onHeartbeat(TX, 0, 800000); r.tick(800000);
    CHECK(!r.output(1) && !r.output(2) && !r.output(3) && r.output(4));  // back: switches are followed again
    r.tick(816000); CHECK(!r.output(2) && r.output(3));           // was off: held off
  }
  {  // starter: cut fast when the sender goes quiet, and never restart by itself
    MapEntry m[] = {{TX, 1, 1, MODE_FOLLOW, 0, false}};
    Router r;
    r.configure(m, 1, 15000);
    OutOpt o; o.fastMs = 800; o.fresh = true; r.setOut(1, o);
    r.onHeartbeat(TX, 1, 1000); r.tick(1000); CHECK(!r.output(1));  // powered up with the button down
    r.onEvent(TX, 1, 1, false, 0, 1100); r.tick(1100);
    r.onEvent(TX, 2, 1, true, 1, 1200); r.tick(1200); CHECK(r.output(1));
    r.onHeartbeat(TX, 1, 1500); r.tick(2200); CHECK(r.output(1));   // still hearing it
    r.tick(2301); CHECK(!r.output(1));                              // 800 ms of silence
    r.onHeartbeat(TX, 1, 2400); r.tick(2400); CHECK(!r.output(1));  // back, button still down: stays off
    r.onHeartbeat(TX, 0, 2600); r.onEvent(TX, 3, 1, true, 1, 2700); r.tick(2700); CHECK(r.output(1));
    r.onEvent(TX, 4, 1, false, 0, 2800); r.tick(2800); CHECK(!r.output(1));
  }
  {  // brake light: cut fast too, but it comes straight back with the link
    MapEntry m[] = {{TX, 1, 1, MODE_FOLLOW, 0, false}};
    Router r;
    r.configure(m, 1, 15000);
    OutOpt o; o.fastMs = 800; r.setOut(1, o);
    r.onHeartbeat(TX, 1, 1000); r.tick(1000); CHECK(r.output(1));
    r.tick(1801); CHECK(!r.output(1));
    r.onHeartbeat(TX, 1, 1900); r.tick(1900); CHECK(r.output(1));
  }
  {  // alarm: input 1 motion, 2 panic (any time), 3 arm switch
    MapEntry m[2] = {{TX, 1, 1, MODE_PULSE, 1000, false}, {TX, 2, 1, MODE_FOLLOW, 0, false}};
    m[0].armed = true;
    Router r;
    r.configure(m, 2, 15000);
    OutOpt o; o.tailMs = 2000; r.setOut(1, o);
    Arm a; a.src = TX; a.in = 3; a.exitMs = 5000; a.entryMs = 4000; r.setArm(a);
    uint16_t seq = 0;
    auto ev = [&](uint8_t ch, bool on, uint16_t mask, uint32_t t) { r.onEvent(TX, ++seq, ch, on, mask, t); r.tick(t); };
    r.onHeartbeat(TX, 0, 1000); r.tick(1000);
    ev(1, true, 0x1, 1100); CHECK(!r.output(1)); ev(1, false, 0, 1200);           // disarmed: motion does nothing
    ev(2, true, 0x2, 1300); CHECK(r.output(1)); ev(2, false, 0, 1400); CHECK(r.output(1));  // panic always works
    r.tick(3500); CHECK(!r.output(1));
    ev(3, true, 0x4, 4000); CHECK(r.armState() == ARM_EXIT);
    ev(1, true, 0x5, 5000); ev(1, false, 0x4, 5100); CHECK(!r.output(1));         // walking out
    r.tick(9001); CHECK(r.armState() == ARM_ON && !r.output(1));
    ev(1, true, 0x5, 10000); ev(1, false, 0x4, 10100); CHECK(r.armState() == ARM_ENTRY && !r.output(1));
    r.onHeartbeat(TX, 0x4, 13000);
    r.tick(14001); CHECK(r.output(1) && r.armState() == ARM_ON);                  // not disarmed in time
    r.tick(15002); r.tick(16900); CHECK(r.output(1));
    r.tick(17100); CHECK(!r.output(1));                                           // 1 s + 2 s, then quiet and still armed
    r.onHeartbeat(TX, 0x5, 18000); CHECK(r.armState() == ARM_ENTRY);              // missed event: the heartbeat catches it
    r.tick(22001); CHECK(r.output(1));
    ev(3, false, 0x0, 22100); CHECK(!r.output(1) && r.armState() == ARM_OFF);     // disarmed: quiet straight away
    ev(3, true, 0x4, 23000); r.tick(28001); ev(1, true, 0x5, 28100); ev(3, false, 0x1, 29000); r.tick(40000);
    CHECK(!r.output(1));                                                          // disarmed on the way in
    ev(3, true, 0x4, 41000); r.tick(46001); r.tick(60000);
    CHECK(!r.sourceOnline(TX) && r.armState() == ARM_ON);                         // link lost: stays armed
    r.onHeartbeat(TX, 0x5, 61000); r.tick(65001); CHECK(r.output(1));             // and works when it's back
  }

  // Flashing in step across receivers: two boards get the same press, one 150 ms late (a resend that says
  // how old it is). Both must show the same light at every moment.
  {
    MapEntry fm[1] = {};
    fm[0].src = 0x77; fm[0].in = 2; fm[0].out = 1; fm[0].mode = MODE_FLASH; fm[0].ms = 333;
    Router a, b2;
    a.configure(fm, 1, 15000); b2.configure(fm, 1, 15000);
    a.onHeartbeat(0x77, 0, 1000); b2.onHeartbeat(0x77, 0, 7777);  // different clocks
    a.onEvent(0x77, 5, 2, true, 2, 2000);
    b2.onEvent(0x77, 5, 2, true, 2, 8777 + 150, 150);
    bool same = true;
    for (uint32_t t = 0; t < 3000; t += 7) {
      a.tick(2000 + t); b2.tick(8777 + t);
      same &= a.output(1) == b2.output(1);
    }
    CHECK(same);
  }

  // Several TX boards on one RX (0.42.0).
  {
    const uint32_t A = 0xA1, B = 0xB2, C = 0xC3;
    MapEntry m[6] = {};
    auto set = [&](int i, uint32_t src, uint8_t in, uint8_t out, MapMode mode, uint32_t ms = 0) { m[i].src = src; m[i].in = in; m[i].out = out; m[i].mode = mode; m[i].ms = ms; };
    set(0, A, 1, 1, MODE_FOLLOW); set(1, B, 1, 1, MODE_FOLLOW); set(2, C, 5, 1, MODE_FOLLOW);  // one siren, three buttons
    set(3, A, 2, 2, MODE_TOGGLE); set(4, B, 2, 2, MODE_TOGGLE);                                 // a light worked from both ends
    set(5, A, 1, 3, MODE_FOLLOW);                                                               // only A works this one
    Router r;
    r.configure(m, 6, 15000);
    uint32_t t = 1000; uint16_t seq = 1;
    auto beat = [&](uint32_t s, uint16_t in) { r.onHeartbeat(s, in, t); };
    beat(A, 0); beat(B, 0); beat(C, 0);
    r.onEvent(A, seq++, 1, true, 1, t); r.tick(t);
    CHECK(r.output(1) && r.output(3));
    r.onEvent(B, seq++, 1, true, 1, t); r.onEvent(A, seq++, 1, false, 0, t); r.tick(t);
    CHECK(r.output(1) && !r.output(3));                 // both pressed, one let go: still wanted
    r.onEvent(B, seq++, 1, false, 0, t); r.tick(t);
    CHECK(!r.output(1));                                // nobody wants it
    r.onEvent(C, seq++, 5, true, 0x10, t); r.tick(t);
    CHECK(r.output(1));                                 // the third board, on another input number
    r.onEvent(C, seq++, 5, false, 0, t);
    r.onEvent(A, seq++, 2, true, 2, t); r.tick(t); CHECK(r.output(2));   // on at one end...
    r.onEvent(A, seq++, 2, false, 0, t);
    r.onEvent(B, seq++, 2, true, 2, t); r.tick(t); CHECK(!r.output(2));  // ...off at the other
    r.onEvent(B, seq++, 2, false, 0, t);
    r.onEvent(A, seq++, 2, true, 2, t); r.tick(t); CHECK(r.output(2));
    // A goes quiet holding the siren; B holds it too, and A alone holds output 3.
    r.onEvent(A, seq++, 1, true, 3, t); r.onEvent(B, seq++, 1, true, 1, t); r.tick(t);
    for (int k = 0; k < 40; k++) { t += 500; beat(B, 1); beat(C, 0); r.tick(t); }
    CHECK(!r.sourceOnline(A) && r.output(1) && !r.output(3));   // only what A alone held goes off
    CHECK(r.output(2));                                         // the light stays: B can still turn it off
    r.onEvent(B, seq++, 1, false, 0, t); r.tick(t);
    CHECK(!r.output(1));
    r.onEvent(B, seq++, 2, true, 2, t); r.tick(t); CHECK(!r.output(2));
    // And B quiet too: everything off.
    beat(A, 0); r.onEvent(A, seq++, 2, true, 2, t); r.tick(t); CHECK(r.output(2));
    t += 60000; r.tick(t);
    CHECK(!r.output(1) && !r.output(2) && !r.output(3));
  }
  {  // hold-to-run from two boards: each button has its own short limit, whoever else is talking
    MapEntry m[2] = {};
    m[0].src = 0xA1; m[0].in = 1; m[0].out = 1; m[0].mode = MODE_FOLLOW;
    m[1].src = 0xB2; m[1].in = 1; m[1].out = 1; m[1].mode = MODE_FOLLOW;
    Router r;
    r.configure(m, 2, 15000);
    OutOpt o; o.fastMs = 800; r.setOut(1, o);
    r.onHeartbeat(0xB2, 0, 1000);
    r.onEvent(0xA1, 1, 1, true, 1, 1000); r.tick(1000); CHECK(r.output(1));
    uint32_t t = 1000;
    for (; t < 1700; t += 100) { r.onHeartbeat(0xB2, 0, t); r.tick(t); CHECK(r.output(1)); }
    for (; t < 2100; t += 100) { r.onHeartbeat(0xB2, 0, t); r.tick(t); }
    CHECK(!r.output(1));                                        // A quiet for 0.8 s: off, though B is still heard
    r.onHeartbeat(0xA1, 1, t); r.tick(t); CHECK(r.output(1));   // A is back, still held
    r.onHeartbeat(0xB2, 1, t); r.tick(t + 1); CHECK(r.output(1));
  }

  {  // asked for from afar (item 57): one more thing asking, never a way round the rest
    auto mk = [](uint32_t src, uint8_t in, uint8_t out, MapMode mode, uint32_t ms = 0) {
      MapEntry m = {};
      m.src = src; m.in = in; m.out = out; m.mode = mode; m.ms = ms;
      return m;
    };
    MapEntry m[8] = {mk(1, 1, 1, MODE_FOLLOW), mk(1, 2, 2, MODE_TOGGLE), mk(1, 3, 3, MODE_PULSE, 1000), mk(1, 4, 4, MODE_FOLLOW),
                     mk(1, 5, 5, MODE_FOLLOW), mk(1, 6, 6, MODE_FLASH, 400), mk(1, 7, 7, MODE_PULSE, 5000), mk(1, 8, 8, MODE_FOLLOW)};
    m[0].offMs = 60000;                                   // auto-off
    m[3].req[0].src = 1; m[3].req[0].in = 9;              // only while input 9 is on
    m[6].armed = true;                                    // a siren
    Router r;
    r.configure(m, 8, 15000);
    OutOpt st; st.fresh = true; r.setOut(5, st);          // a starter
    OutOpt a, b; a.opp = 4; b.opp = 8; r.setOut(8, a); r.setOut(4, b);   // gate open / gate close
    uint32_t t = 1000; uint16_t in = 0, seq = 0;
    auto beat = [&](uint32_t ms) { for (uint32_t e = t + ms; t < e; t += 500) { r.onHeartbeat(1, in, t); r.tick(t); } };
    auto sw = [&](int ch, bool on) { in = on ? in | 1 << (ch - 1) : in & ~(1 << (ch - 1)); r.onEvent(1, ++seq, ch, on, in, t); r.tick(t); };
    CHECK(r.remote(1, true, t) == Router::REM_STOPPED && !r.output(1));   // its TX hasn't been heard: off is where it stays
    beat(1000);
    CHECK(!r.output(1));                                  // ...and it isn't kept for later
    // A light: on, off, and the switch takes over again.
    CHECK(r.remote(1, true, t) == Router::REM_OK && r.output(1)); beat(5000); CHECK(r.output(1));
    CHECK(r.remote(1, false, t) == Router::REM_OK && !r.output(1));
    r.remote(1, true, t); sw(1, true); CHECK(r.output(1)); sw(1, false); CHECK(!r.output(1)); beat(3000); CHECK(!r.output(1));
    sw(1, true); CHECK(r.remote(1, false, t) == Router::REM_OK && !r.output(1)); beat(2000); CHECK(!r.output(1));
    sw(1, false); sw(1, true); CHECK(r.output(1)); sw(1, false);
    // Auto-off still counts.
    r.remote(1, true, t); beat(58000); CHECK(r.output(1)); beat(4000); CHECK(!r.output(1));
    // Losing the sender still switches it off, and it stays off when the sender is back.
    r.remote(1, true, t); t += 20000; r.tick(t); CHECK(!r.output(1)); beat(1000); CHECK(!r.output(1));
    // A toggle: the next press flips it from where it is.
    CHECK(r.remote(2, true, t) == Router::REM_OK && r.output(2)); CHECK(r.remote(2, true, t) == Router::REM_OK && r.output(2));
    sw(2, true); sw(2, false); CHECK(!r.output(2));
    // A gate's button: one pulse, as if pressed.
    CHECK(r.remote(3, true, t) == Router::REM_OK && r.output(3)); beat(2000); CHECK(!r.output(3));
    CHECK(r.remote(3, false, t) == Router::REM_PULSE);
    // An interlock says no, and nothing waits for it to clear.
    CHECK(r.remote(4, true, t) == Router::REM_STOPPED && !r.output(4)); sw(9, true); beat(1000); CHECK(!r.output(4));
    CHECK(r.remote(4, true, t) == Router::REM_OK && r.output(4)); sw(9, false); CHECK(!r.output(4));
    // Open and close never together.
    sw(9, true); r.remote(4, false, t); sw(8, true); CHECK(r.output(8));
    CHECK(r.remote(4, true, t) == Router::REM_STOPPED && r.output(8) && !r.output(4)); sw(8, false); beat(1000); CHECK(!r.output(4));
    // Never these.
    for (int ch : {5, 6, 7, 0, 17}) CHECK(r.remote(ch, true, t) == Router::REM_CANT && !r.output(ch));
  }

  printf(failures ? "%d FAILURES\n" : "all router tests passed\n", failures);
  return failures ? 1 : 0;
}
