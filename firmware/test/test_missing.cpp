// Missing partner alert: never heard since power-up, gone quiet, away on purpose, left the group.
#include <stdio.h>
#include "missing.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

static const uint32_t MIN = 60000;

int main() {
  const uint32_t A = 0xA1, B = 0xB2, C = 0xC3;
  MissingWatch::Miss m[4];
  {
    // Never answered since power-up: only after the limit (15 minutes).
    MissingWatch w;
    uint32_t list[] = {A, B};
    w.configure(15 * MIN, list, 2, 500);
    w.heard(A, 2000);
    CHECK(w.missing(15 * MIN, m, 4) == 0);                 // 14 min 59.5 s: not yet
    CHECK(w.missing(15 * MIN + 500, m, 4) == 1 && m[0].node == B && m[0].never && m[0].forMs == 15 * MIN);
    // A answers every few seconds: never missing.
    for (uint32_t t = 7000; t < 40 * MIN; t += 5000) w.heard(A, t);
    CHECK(w.missing(40 * MIN, m, 4) == 1 && m[0].node == B);
    // B turns up late: it clears itself.
    w.heard(B, 40 * MIN);
    CHECK(w.missing(40 * MIN + 1, m, 4) == 0 && !w.any(40 * MIN + 1));
    // B then goes quiet: missing again only after 15 minutes of silence, and says how long.
    w.heard(A, 55 * MIN - 1);
    CHECK(w.missing(55 * MIN - 1, m, 4) == 0);
    w.heard(A, 62 * MIN);
    CHECK(w.missing(62 * MIN, m, 4) == 1 && m[0].node == B && !m[0].never && m[0].forMs == 22 * MIN);
  }
  {
    // Off (0) never alerts. Changing the limit keeps what's known.
    MissingWatch w;
    uint32_t list[] = {A};
    w.configure(0, list, 1, 0);
    CHECK(w.missing(1000 * MIN, m, 4) == 0);
    w.configure(MIN, list, 1, 1000 * MIN);  // turned on later: A still counts from power-up
    CHECK(w.missing(1000 * MIN, m, 4) == 1 && m[0].never);
    w.configure(120 * MIN, list, 1, 1000 * MIN);
    CHECK(w.missing(1000 * MIN, m, 4) == 1);  // 1000 minutes is past 2 hours too
  }
  {
    // A board taken out of the setup isn't watched; a new one counts from when it was added.
    MissingWatch w;
    uint32_t two[] = {A, B};
    w.configure(MIN, two, 2, 0);
    uint32_t one[] = {A, C, C, 0};
    w.configure(MIN, one, 4, 30 * MIN);
    CHECK(!w.watching(B) && w.watching(C));
    CHECK(w.missing(30 * MIN + MIN - 1, m, 4) == 1 && m[0].node == A);  // A since power-up, C only half a minute... less
    CHECK(w.missing(31 * MIN, m, 4) == 2);
  }
  {
    // Away on purpose (a firmware update): quiet while it lasts, and the limit starts again after it.
    MissingWatch w;
    uint32_t list[] = {A};
    w.configure(MIN, list, 1, 0);
    w.heard(A, 1000);
    w.away(A, 300, 2000);  // 5 minutes
    CHECK(w.missing(2000 + 299000, m, 4) == 0);
    CHECK(w.missing(2000 + 300000 + MIN - 10, m, 4) == 0);
    CHECK(w.missing(2000 + 300000 + MIN + 10, m, 4) == 1);
    w.heard(A, 400000);
    CHECK(w.missing(400000 + 30000, m, 4) == 0);
  }
  {
    // Wiped (left the group): never missing again, until it's heard, and kept through a restart.
    MissingWatch w;
    uint32_t list[] = {A, B};
    w.configure(MIN, list, 2, 0);
    w.away(B, MissingWatch::AWAY_LEFT, 1000);
    w.forget(A);  // the app took A out
    CHECK(w.missing(100 * MIN, m, 4) == 0);
    uint32_t keep[4];
    int n = w.left(keep, 4);
    CHECK(n == 2);
    MissingWatch after;  // restart
    after.configure(MIN, list, 2, 0);
    after.setLeft(keep, n);
    CHECK(after.missing(100 * MIN, m, 4) == 0);
    after.heard(B, 100 * MIN);  // set up again and back
    CHECK(after.left(keep, 4) == 1 && keep[0] == A);
    CHECK(after.missing(100 * MIN + 2 * MIN, m, 4) == 1 && m[0].node == B);
  }
  {
    // Not watched boards (another group's) change nothing; the millis() wrap is fine.
    MissingWatch w;
    uint32_t list[] = {A};
    w.configure(MIN, list, 1, 0xFFFFFF00u);
    w.heard(B, 0xFFFFFF10u);
    w.heard(A, 0xFFFFFFF0u);
    CHECK(w.missing(0x10u, m, 4) == 0);
    CHECK(w.missing(0xFFFFFFF0u + MIN + 5, m, 4) == 1);
  }
  if (fails) { printf("%d failed\n", fails); return 1; }
  printf("missing partner alert ok\n");
  return 0;
}
