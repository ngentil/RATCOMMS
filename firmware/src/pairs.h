// Separate keys (0.28.0): each pair of boards that talk shares its own key, so a key read off one board
// opens nothing for another. Also the pairing sequence check used to replace a dead board: boards keep
// only a salted hash of it, and wrong tries make the board wait longer and longer.
// Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stddef.h>
#include <stdint.h>

namespace ratcomms {

class PairTable {
 public:
  static constexpr int MAX = 16;
  struct Peer {
    uint32_t node = 0;
    uint8_t key[32] = {};
    bool hasKey = false;   // false: worked out from this board's master
    bool listed = false;   // the app listed it (else learned: it proved it holds a key from our master)
    bool heard = false;    // it has spoken with its own key since this table was set
    uint16_t ch = 0;       // our inputs it acts on (bit n = channel n+1), for "every RX gets every press"
  };

  void reset(const uint8_t group[4]);
  void setMaster(const uint8_t m[32]);
  bool hasMaster() const { return hasMaster_; }
  // Adds or updates a partner. key = nullptr: worked out from the master.
  bool add(uint32_t node, const uint8_t* key, uint16_t ch, bool listed);
  // The key shared with this board: its own entry, else worked out from the master. False if none.
  bool keyFor(uint32_t node, uint8_t out[32]) const;
  // A frame from `node` opened with a shared key. Returns true if the board wasn't in the table before
  // (it proved it holds a key from our master, so it's learned as a partner).
  bool heard(uint32_t node);
  // Every partner the app listed has spoken with its own key: the old shared group key can go.
  bool allListedHeard() const;
  void addCh(uint32_t node, uint16_t ch);
  // Every partner, for one sealed copy each.
  int recipients(uint32_t* out, int cap) const;
  // Replace a dead board: a fresh key for this partner (the dead board's own copy stops working).
  bool replace(uint32_t node, const uint8_t key[32]);
  int count() const { return n_; }
  const Peer& at(int i) const { return p_[i]; }
  int find(uint32_t node) const;

 private:
  Peer p_[MAX];
  int n_ = 0;
  uint8_t group_[4] = {};
  uint8_t master_[32] = {};
  bool hasMaster_ = false;
};

// --- Pairing sequence check (replace a dead board) ---
struct SeqStep {
  uint32_t src = 0;     // board the input is on
  uint8_t in = 0;       // input channel
  uint8_t presses = 0;  // 0 = a hold
};
// What's checked: the inputs in order and how many presses each (0 = held). Timings and conditions
// aren't part of it, so it can be picked out step by step in the app.
size_t seqCanon(const SeqStep* s, int n, uint8_t* out, size_t cap);
// Salted hash of the steps (PBKDF2-HMAC-SHA256). This is all an RX keeps.
constexpr int SEQ_ITER = 1000;
bool seqHash(const uint8_t salt[16], const SeqStep* s, int n, uint8_t out[32]);
// Constant-time compare.
bool sameHash(const uint8_t a[32], const uint8_t b[32]);

// Wrong tries: 5 wrong = 10 minutes, then twice as long each time (up to a day). The count is saved
// before each check and survives a power cut; after one the board waits the full time again.
class SeqLock {
 public:
  static constexpr uint16_t FREE_TRIES = 5;
  static constexpr uint32_t FIRST_MS = 10u * 60 * 1000;
  static constexpr uint32_t MAX_MS = 24u * 60 * 60 * 1000;
  static uint32_t lockMs(uint16_t fails);
  void load(uint16_t fails, uint32_t now);  // at power-up, from flash
  bool locked(uint32_t now) const { return until_ && (int32_t)(until_ - now) > 0; }
  uint32_t waitLeft(uint32_t now) const { return locked(now) ? until_ - now : 0; }
  // A try is about to be checked: count it first (save fails() to flash before checking).
  void tried() { if (fails_ < 0xFFFF) fails_++; }
  void result(bool ok, uint32_t now);
  uint16_t fails() const { return fails_; }
  int triesLeft() const { return fails_ >= FREE_TRIES ? 1 : FREE_TRIES - fails_; }

 private:
  uint16_t fails_ = 0;
  uint32_t until_ = 0;
};

// Whether an RX takes a TX's pairing sequence state heard over the radio (1 = none, 2 = a hash, as MSG_SEQ).
// Never from "has a sequence" back to "none": a board that took over a TX before its sequence was recorded
// again mustn't make the next swap easier. Setting the RX up again or a wipe forgets it.
inline bool seqTake(bool known, uint8_t had, uint8_t got) { return !(known && had == 2 && got == 1); }

// Sequences are recorded board by board, so the job has one if either side of the pair does. Which one a swap is
// checked against: tx = we're the dead board's TX, own = we have a sequence, heard = what the dead board told us
// (0 = nothing, 1 = none, 2 = a hash). The TX's counts first. 0 = unknown (an RX that never heard): no swap.
struct SeqPick {
  uint8_t state;
  bool own;  // check against ours, not the one we heard
};
inline SeqPick seqPick(bool tx, bool own, uint8_t heard) {
  if (tx) return own ? SeqPick{2, true} : SeqPick{(uint8_t)(heard == 2 ? 2 : 1), false};
  if (heard == 2) return {2, false};
  return own ? SeqPick{2, true} : SeqPick{heard, false};
}

}  // namespace ratcomms
