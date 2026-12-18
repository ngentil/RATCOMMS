// Host test for separate keys (each TX-RX pair has its own key) and the pairing sequence check used to
// replace a dead board. No hardware needed.
// Build: g++ -std=c++17 -I../src test_pairs.cpp ../src/pairs.cpp ../src/packet.cpp ../src/acks.cpp -lmbedcrypto -o t && ./t
#include <stdio.h>
#include <string.h>

#include "acks.h"
#include "packet.h"
#include "pairs.h"

using namespace ratcomms;

static int failures = 0;
#define CHECK(c)                                          \
  do {                                                    \
    if (!(c)) {                                           \
      printf("FAIL line %d: %s\n", __LINE__, #c);        \
      failures++;                                         \
    }                                                     \
  } while (0)

static const uint8_t GROUP[4] = {0xa1, 0xb2, 0xc3, 0xd4};
static const uint32_t TX = 0x0000aa01, RX1 = 0x0000bb01, RX2 = 0x0000bb02, RX3 = 0x0000bb03;

static bool tableKey(uint32_t sender, uint8_t key[32], void* ctx) {
  return static_cast<PairTable*>(ctx)->keyFor(sender, key);
}

// A board in the test: its pair table, as main.cpp sets it up from its config.
struct Board {
  uint32_t id;
  PairTable t;
  ReplayGuard replay;
  uint64_t ctr = 0;
};

// What the TX does in sendMessage: one frame (or more) with a sealed section per partner.
static int sendAll(Board& from, const Message& m, uint8_t frames[][MAX_FRAME], size_t* lens) {
  uint8_t pt[MAX_PAYLOAD];
  size_t ptLen = encodeMessage(m, pt, sizeof pt);
  uint32_t to[PairTable::MAX];
  int nTo = from.t.recipients(to, PairTable::MAX);
  int per = pairFits(ptLen), nf = 0;
  for (int at = 0; at < nTo; at += per) {
    int n = nTo - at < per ? nTo - at : per;
    uint8_t keys[PairTable::MAX][32];
    for (int j = 0; j < n; j++) from.t.keyFor(to[at + j], keys[j]);
    Header h;
    memcpy(h.group, GROUP, 4);
    h.sender = from.id;
    h.counter = ++from.ctr;
    lens[nf] = sealPair(h, to + at, keys, n, pt, ptLen, frames[nf], MAX_FRAME);
    nf++;
  }
  return nf;
}

// What handleFrame does: open our section, check the counter, decode. -1 = dropped.
static int receive(Board& b, const uint8_t* f, size_t len, Message& m, uint32_t* sender = nullptr) {
  Header h;
  uint8_t pt[MAX_PAYLOAD];
  int n = openPair(GROUP, b.id, tableKey, &b.t, f, len, h, pt, sizeof pt);
  if (n < 0) return -1;
  b.t.heard(h.sender);
  if (!b.replay.accept(h.sender, h.counter)) return -1;
  if (!decodeMessage(pt, n, m)) return -1;
  if (sender) *sender = h.sender;
  return n;
}

static void setUp(Board& tx, Board& r1, Board& r2, const uint8_t master[32]) {
  tx.id = TX;
  tx.t.reset(GROUP);
  tx.t.setMaster(master);
  tx.t.add(RX1, nullptr, 1, true);
  tx.t.add(RX2, nullptr, 1, true);
  // Each RX gets only its own pair key (what the app sends it), never the master.
  uint8_t k[32];
  r1.id = RX1;
  r1.t.reset(GROUP);
  derivePairKey(master, GROUP, RX1, k);
  r1.t.add(TX, k, 0, true);
  r2.id = RX2;
  r2.t.reset(GROUP);
  derivePairKey(master, GROUP, RX2, k);
  r2.t.add(TX, k, 0, true);
}

static Message press(uint16_t seq, uint8_t ch, bool on) {
  Message m;
  m.type = MSG_EVENT;
  m.eventSeq = seq;
  m.channel = ch;
  m.value = on;
  m.inputs = on ? (uint16_t)(1u << (ch - 1)) : 0;
  return m;
}

int main() {
  // --- Which pairing sequence a swap is checked against: the job has one if either side does ---
  CHECK(seqPick(true, true, 0).state == 2 && seqPick(true, true, 2).own);      // the TX's own counts first
  CHECK(seqPick(true, false, 2).state == 2 && !seqPick(true, false, 2).own);   // only the dead RX had one
  CHECK(seqPick(true, false, 0).state == 1);                                   // none anywhere
  CHECK(seqPick(false, true, 1).state == 2 && seqPick(false, true, 1).own);    // the TX said none, this RX has one
  CHECK(seqPick(false, true, 2).state == 2 && !seqPick(false, true, 2).own);   // the dead TX's counts first
  CHECK(seqPick(false, false, 1).state == 1);
  CHECK(seqPick(false, false, 0).state == 0);                                  // never heard: no swap

  uint8_t master[32];
  for (int i = 0; i < 32; i++) master[i] = (uint8_t)(i * 7 + 3);

  // --- Pair keys are worked out the same on both ends, and differ per RX and per group ---
  {
    uint8_t a[32], b[32], c[32];
    derivePairKey(master, GROUP, RX1, a);
    derivePairKey(master, GROUP, RX1, b);
    CHECK(memcmp(a, b, 32) == 0);
    derivePairKey(master, GROUP, RX2, c);
    CHECK(memcmp(a, c, 32) != 0);
    uint8_t g2[4] = {0xa1, 0xb2, 0xc3, 0xd5};
    derivePairKey(master, g2, RX1, c);
    CHECK(memcmp(a, c, 32) != 0);
    // Known answer, so the app (Keys.java) works it out byte for byte the same.
    uint8_t m0[32] = {};
    uint8_t g0[4] = {1, 2, 3, 4};
    derivePairKey(m0, g0, 0x0a0b0c0d, a);
    printf("derive vector: ");
    for (int i = 0; i < 32; i++) printf("%02x", a[i]);
    printf("\n");
  }

  // --- Two RX boards both get every press, each from its own section ---
  {
    Board tx, r1, r2;
    setUp(tx, r1, r2, master);
    uint8_t fr[4][MAX_FRAME];
    size_t ln[4];
    int nf = sendAll(tx, press(1, 1, true), fr, ln);
    CHECK(nf == 1);  // a small event fits both sections in one frame
    Message m;
    bool got1 = false, got2 = false;
    for (int i = 0; i < nf; i++) {
      got1 |= receive(r1, fr[i], ln[i], m) >= 0 && m.type == MSG_EVENT && m.channel == 1;
      got2 |= receive(r2, fr[i], ln[i], m) >= 0 && m.type == MSG_EVENT && m.channel == 1;
    }
    CHECK(got1 && got2);
    // Replays: the same frame again is dropped by both.
    CHECK(receive(r1, fr[0], ln[0], m) < 0);
    CHECK(receive(r2, fr[0], ln[0], m) < 0);
    // The TX hears each RX's answer under that RX's own key.
    Board* rs[2] = {&r1, &r2};
    for (Board* r : rs) {
      Message a;
      a.type = MSG_ACK;
      a.to = TX;
      a.eventSeq = 1;
      a.channel = 1;
      a.value = 1;
      uint8_t af[2][MAX_FRAME];
      size_t al[2];
      CHECK(sendAll(*r, a, af, al) == 1);
      Message back;
      uint32_t s = 0;
      CHECK(receive(tx, af[0], al[0], back, &s) >= 0 && back.type == MSG_ACK && s == r->id);
    }
  }

  // --- A key read off one RX opens nothing for another RX and can't fake a message to it ---
  {
    Board tx, r1, r2;
    setUp(tx, r1, r2, master);
    uint8_t fr[4][MAX_FRAME];
    size_t ln[4];
    sendAll(tx, press(2, 1, true), fr, ln);
    // The attacker cracked RX1 and has its pair key. It pretends to be RX2.
    uint8_t stolen[32];
    CHECK(r1.t.keyFor(TX, stolen));
    PairTable fake;
    fake.reset(GROUP);
    fake.add(TX, stolen, 0, true);
    Header h;
    uint8_t pt[MAX_PAYLOAD];
    CHECK(openPair(GROUP, RX2, tableKey, &fake, fr[0], ln[0], h, pt, sizeof pt) < 0);  // RX2's section stays shut
    // Fake a press "from the TX" for RX2 with the stolen key: RX2 drops it.
    Header fh;
    memcpy(fh.group, GROUP, 4);
    fh.sender = TX;
    fh.counter = 999;
    uint8_t ptx[MAX_PAYLOAD];
    size_t pl = encodeMessage(press(3, 1, true), ptx, sizeof ptx);
    uint32_t to = RX2;
    uint8_t ks[1][32];
    memcpy(ks[0], stolen, 32);
    uint8_t forged[MAX_FRAME];
    size_t fl = sealPair(fh, &to, ks, 1, ptx, pl, forged, sizeof forged);
    Message m;
    CHECK(fl > 0 && receive(r2, forged, fl, m) < 0);
    // ...or "from RX1" to the TX: still fine (that is RX1's own key), but never as anyone else.
    fh.sender = RX2;
    to = TX;
    fl = sealPair(fh, &to, ks, 1, ptx, pl, forged, sizeof forged);
    CHECK(receive(tx, forged, fl, m) < 0);
    // A wrong key opens nothing.
    uint8_t wrong[32];
    memcpy(wrong, stolen, 32);
    wrong[5] ^= 1;
    PairTable w;
    w.reset(GROUP);
    w.add(TX, wrong, 0, true);
    CHECK(openPair(GROUP, RX1, tableKey, &w, fr[0], ln[0], h, pt, sizeof pt) < 0);
    // The old group frame format can't be opened as a pair frame, and the reverse.
    CHECK(open(stolen, GROUP, fr[0], ln[0], h, pt, sizeof pt) < 0);
  }

  // --- Many receivers: split over several frames, every one still gets it ---
  {
    Board tx;
    tx.id = TX;
    tx.t.reset(GROUP);
    tx.t.setMaster(master);
    for (uint32_t i = 0; i < 16; i++) tx.t.add(0x0000c000 + i, nullptr, 1, true);
    uint8_t fr[16][MAX_FRAME];
    size_t ln[16];
    int nf = sendAll(tx, press(4, 1, true), fr, ln);
    CHECK(nf >= 1 && nf <= 16);
    for (uint32_t i = 0; i < 16; i++) {
      Board r;
      r.id = 0x0000c000 + i;
      r.t.reset(GROUP);
      uint8_t k[32];
      derivePairKey(master, GROUP, r.id, k);
      r.t.add(TX, k, 0, true);
      bool got = false;
      Message m;
      for (int f = 0; f < nf; f++) got |= receive(r, fr[f], ln[f], m) >= 0;
      CHECK(got);
    }
  }

  // --- TX restart: the first press waits for every RX that acts on it, not just the first to answer ---
  {
    // Before the restart the TX learned both RXs act on input 1 (kept in flash as the pair table's ch).
    PairTable t;
    t.reset(GROUP);
    t.setMaster(master);
    t.add(RX1, nullptr, 1, true);
    t.add(RX2, nullptr, 1, true);
    AckTracker acks;  // fresh after the restart
    for (int i = 0; i < t.count(); i++)
      for (int c = 0; c < 16; c++)
        if ((t.at(i).ch >> c) & 1) acks.seed(t.at(i).node, (uint8_t)(c + 1));
    CHECK(acks.users(1) == 2);
    acks.add(1, 1, 1, 0, RESEND_QUICK, RESEND_QUICK_TRIES);
    acks.onAck(1, 1, 1, RX1);
    uint16_t s;
    uint8_t ch, v;
    CHECK(acks.due(RESEND_QUICK + 1, s, ch, v));  // RX2 hasn't answered: sent again
    acks.onAck(1, 1, 1, RX2);
    CHECK(!acks.due(10000, s, ch, v));
    // And the sealed copy of that first press reaches both RXs (they're in the table from flash).
    uint32_t to[4];
    CHECK(t.recipients(to, 4) == 2);
    // The TX's counter carries on above where it was: an RX keeps its last counter through a wipe too.
    ReplayGuard g;
    g.seed(TX, 500);
    CHECK(!g.accept(TX, 500));
    CHECK(g.accept(TX, 501));
  }

  // --- Moving an old group: the old key goes only once every listed partner has used its own key ---
  {
    PairTable t;
    t.reset(GROUP);
    t.setMaster(master);
    t.add(RX1, nullptr, 0, true);
    t.add(RX2, nullptr, 0, true);
    CHECK(!t.allListedHeard());
    CHECK(!t.heard(RX1));  // listed: not new
    CHECK(!t.allListedHeard());  // RX2 hasn't moved yet: keep the old key
    t.heard(RX2);
    CHECK(t.allListedHeard());
    // A board we never listed that proves it holds a key from our master is learned.
    CHECK(t.heard(RX3));
    CHECK(t.find(RX3) >= 0 && !t.at(t.find(RX3)).listed);
    // No listed partners at all (nothing moved yet): never "all heard".
    PairTable e;
    e.reset(GROUP);
    CHECK(!e.allListedHeard());
  }

  // --- Pairing sequence: only a salted hash is kept; wrong tries wait longer and longer ---
  {
    SeqStep st[3] = {{TX, 1, 2}, {TX, 3, 0}, {TX, 2, 1}};
    uint8_t salt[16], salt2[16];
    for (int i = 0; i < 16; i++) {
      salt[i] = (uint8_t)i;
      salt2[i] = (uint8_t)(i + 9);
    }
    uint8_t h1[32], h2[32], h3[32];
    CHECK(seqHash(salt, st, 3, h1));
    CHECK(seqHash(salt, st, 3, h2));
    CHECK(sameHash(h1, h2));
    CHECK(seqHash(salt2, st, 3, h3));
    CHECK(!sameHash(h1, h3));  // salted: the same sequence looks different on every board
    SeqStep bad[3] = {{TX, 1, 2}, {TX, 3, 0}, {TX, 2, 2}};
    CHECK(seqHash(salt, bad, 3, h3) && !sameHash(h1, h3));
    SeqStep order[3] = {{TX, 3, 0}, {TX, 1, 2}, {TX, 2, 1}};
    CHECK(seqHash(salt, order, 3, h3) && !sameHash(h1, h3));
    CHECK(!seqHash(salt, st, 0, h3));  // no steps: no hash
    // The hash isn't the steps: none of the step bytes show up in it as they are.
    uint8_t canon[64];
    size_t cl = seqCanon(st, 3, canon, sizeof canon);
    CHECK(cl == 20 && memcmp(canon + 2, h1, 6) != 0);

    SeqLock lock;
    lock.load(0, 0);
    uint32_t now = 1000;
    for (int i = 0; i < 4; i++) {
      CHECK(!lock.locked(now));
      lock.tried();
      lock.result(false, now);
    }
    CHECK(!lock.locked(now));
    CHECK(lock.triesLeft() == 1);
    lock.tried();
    lock.result(false, now);  // fifth wrong try
    CHECK(lock.locked(now));
    CHECK(lock.waitLeft(now) >= SeqLock::FIRST_MS && lock.waitLeft(now) <= SeqLock::FIRST_MS + 1);
    CHECK(lock.locked(now + SeqLock::FIRST_MS - 1000));
    now += SeqLock::FIRST_MS + 1;
    CHECK(!lock.locked(now));
    lock.tried();
    lock.result(false, now);  // sixth: twice as long
    CHECK(lock.locked(now + SeqLock::FIRST_MS + 1000));
    CHECK(SeqLock::lockMs(6) == 2 * SeqLock::FIRST_MS);
    CHECK(SeqLock::lockMs(100) == SeqLock::MAX_MS);
    // Power cut mid-wait: the count comes back from flash and the full wait starts again.
    SeqLock after;
    after.load(lock.fails(), 50);
    CHECK(after.locked(50) && after.waitLeft(50) >= 2 * SeqLock::FIRST_MS - 1);
    // A power cut between counting a try and checking it: still counted (saved before the check).
    SeqLock mid;
    mid.load(4, 0);
    mid.tried();  // saved as 5 here
    SeqLock cut;
    cut.load(mid.fails(), 0);
    CHECK(cut.locked(0));
    // A right sequence clears the count.
    SeqLock ok;
    ok.load(3, 0);
    ok.tried();
    ok.result(true, 0);
    CHECK(ok.fails() == 0 && !ok.locked(0));
  }

  // --- Replace a dead board: the old one coming back is ignored, the new one is heard ---
  {
    Board tx, r1, r2;
    setUp(tx, r1, r2, master);
    // RX1 dies. Its old pair key is K(master, RX1); the TX gives the new RX1 a fresh key in its place.
    uint8_t oldKey[32], fresh[32];
    CHECK(tx.t.keyFor(RX1, oldKey));
    for (int i = 0; i < 32; i++) fresh[i] = (uint8_t)(0xC0 ^ i);
    CHECK(tx.t.replace(RX1, fresh));
    Board nu;  // the new board, set up as RX1 with the fresh key
    nu.id = RX1;
    nu.t.reset(GROUP);
    nu.t.add(TX, fresh, 0, true);
    uint8_t fr[4][MAX_FRAME];
    size_t ln[4];
    int nf = sendAll(tx, press(5, 1, true), fr, ln);
    Message m;
    bool newGot = false, oldGot = false;
    for (int i = 0; i < nf; i++) {
      newGot |= receive(nu, fr[i], ln[i], m) >= 0;
      oldGot |= receive(r1, fr[i], ln[i], m) >= 0;  // the old RX1 back from the dead
    }
    CHECK(newGot && !oldGot);  // the old board can't open the TX's presses any more, so it switches nothing
    // The old board's answers and check-ins are dropped by the TX.
    Message a;
    a.type = MSG_HEARTBEAT;
    uint8_t af[2][MAX_FRAME];
    size_t al[2];
    sendAll(r1, a, af, al);
    CHECK(receive(tx, af[0], al[0], m) < 0);
    // RX2 is untouched.
    sendAll(tx, press(6, 1, true), fr, ln);
    CHECK(receive(r2, fr[0], ln[0], m) >= 0);

    // Dead TX, visit each RX: each surviving RX takes a fresh key for the TX's id, and the new TX's
    // counter starts above the last one the RX heard from the dead one.
    uint8_t f1[32], f2[32];
    for (int i = 0; i < 32; i++) {
      f1[i] = (uint8_t)(0x10 + i);
      f2[i] = (uint8_t)(0x40 + i);
    }
    uint64_t floor1 = r2.replay.last(TX) + 1;
    r2.t.replace(TX, f1);
    Board ntx;
    ntx.id = TX;  // takes the dead TX's place
    ntx.t.reset(GROUP);
    ntx.t.add(RX2, f1, 1, true);
    ntx.ctr = floor1;  // ctr_from
    nf = sendAll(ntx, press(1, 1, true), fr, ln);
    CHECK(receive(r2, fr[0], ln[0], m) >= 0);
    // Without the floor, the new TX's first presses would be taken for replays.
    Board low = ntx;
    low.ctr = 0;
    sendAll(low, press(2, 1, true), fr, ln);
    CHECK(receive(r2, fr[0], ln[0], m) < 0);
    // The old TX coming back: its frames to RX2 use the old pair key, so they're dropped.
    tx.ctr = 1000000;
    sendAll(tx, press(7, 1, true), fr, ln);
    CHECK(receive(r2, fr[0], ln[0], m) < 0);
    (void)f2;
  }

  // --- The sequence hash message round-trips ---
  {
    Message q;
    q.type = MSG_SEQ;
    q.to = RX1;
    q.value = SEQ_HASH;
    for (int i = 0; i < 16; i++) q.salt[i] = (uint8_t)i;
    for (int i = 0; i < 32; i++) q.hash[i] = (uint8_t)(255 - i);
    uint8_t buf[MAX_PAYLOAD];
    size_t n = encodeMessage(q, buf, sizeof buf);
    CHECK(n == 54);
    Message b;
    CHECK(decodeMessage(buf, n, b) && b.type == MSG_SEQ && b.to == RX1 && b.value == SEQ_HASH &&
          memcmp(b.salt, q.salt, 16) == 0 && memcmp(b.hash, q.hash, 32) == 0);
    CHECK(!decodeMessage(buf, 53, b));
  }

  // A TX that took over without its sequence recorded yet can't lower what the RX asks for.
  CHECK(seqTake(false, 0, SEQ_NONE) && seqTake(false, 0, SEQ_HASH));
  CHECK(seqTake(true, SEQ_NONE, SEQ_HASH) && seqTake(true, SEQ_HASH, SEQ_HASH));
  CHECK(!seqTake(true, SEQ_HASH, SEQ_NONE));

  if (failures) {
    printf("%d check(s) failed\n", failures);
    return 1;
  }
  printf("pairs: all good\n");
  return 0;
}
