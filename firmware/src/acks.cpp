#include "acks.h"

namespace ratcomms {

void AckTracker::add(uint16_t seq, uint8_t ch, uint8_t value, uint32_t now, uint32_t intervalMs, uint8_t tries) {
  sent_++;
  // A newer event on the same input replaces the old one: only the latest state matters.
  int slot = -1;
  for (int i = 0; i < MAX_PENDING; i++) {
    if (p_[i].used && p_[i].ch == ch) {
      slot = i;
      missed_++;  // superseded before anyone answered
      break;
    }
  }
  if (slot < 0) {
    for (int i = 0; i < MAX_PENDING; i++) {
      if (!p_[i].used) {
        slot = i;
        break;
      }
    }
  }
  if (slot < 0) {  // full: drop the one that has waited longest
    slot = 0;
    for (int i = 1; i < MAX_PENDING; i++)
      if ((int32_t)(p_[i].next - p_[slot].next) < 0) slot = i;
    missed_++;
  }
  P& e = p_[slot];
  e.used = true;
  e.seq = seq;
  e.ch = ch;
  e.value = value;
  e.left = tries;
  e.interval = intervalMs;
  e.n = 1;
  e.next = now + resendGap(intervalMs, 1);
  e.first = now;
  e.nWait = 0;
  for (int i = 0; i < nU_ && e.nWait < MAX_WAIT; i++)
    if (u_[i].ch == ch) e.wait[e.nWait++] = u_[i].id;
}

void AckTracker::learn(uint32_t from, uint8_t ch) {
  for (int i = 0; i < nU_; i++)
    if (u_[i].id == from && u_[i].ch == ch) {
      u_[i].misses = 0;
      return;
    }
  if (nU_ == MAX_USERS) {  // full: forget the oldest
    for (int i = 1; i < MAX_USERS; i++) u_[i - 1] = u_[i];
    nU_--;
  }
  u_[nU_].id = from;
  u_[nU_].ch = ch;
  u_[nU_].misses = 0;
  nU_++;
}

void AckTracker::done(P& e) {
  e.used = false;
  acked_++;
}

int AckTracker::users(uint8_t ch) const {
  int n = 0;
  for (int i = 0; i < nU_; i++)
    if (u_[i].ch == ch) n++;
  return n;
}

void AckTracker::forget(uint32_t from) {
  int k = 0;
  for (int i = 0; i < nU_; i++)
    if (u_[i].id != from) u_[k++] = u_[i];
  nU_ = k;
  for (int i = 0; i < MAX_PENDING; i++) {
    P& e = p_[i];
    if (!e.used) continue;
    int w = 0;
    for (int j = 0; j < e.nWait; j++)
      if (e.wait[j] != from) e.wait[w++] = e.wait[j];
    e.nWait = w;
  }
}

bool AckTracker::onAck(uint16_t seq, uint8_t ch, uint8_t value, uint32_t from) {
  learn(from, ch);
  for (int i = 0; i < MAX_PENDING; i++) {
    P& e = p_[i];
    if (!e.used || e.seq != seq || e.ch != ch || e.value != value) continue;
    if (e.nWait == 0) {  // nobody known yet: the first answer settles it
      done(e);
      return true;
    }
    bool was = false;
    int w = 0;
    for (int j = 0; j < e.nWait; j++)
      if (e.wait[j] == from) was = true;
      else e.wait[w++] = e.wait[j];
    e.nWait = w;
    if (!was) return false;  // already answered, or not one it was waiting for (now it is, for the next press)
    if (e.nWait == 0) done(e);
    return true;
  }
  return false;
}

bool AckTracker::onAck(uint16_t seq, uint8_t ch, uint8_t value) {
  for (int i = 0; i < MAX_PENDING; i++) {
    P& e = p_[i];
    if (e.used && e.seq == seq && e.ch == ch && e.value == value) {
      done(e);
      return true;
    }
  }
  return false;
}

bool AckTracker::due(uint32_t now, uint16_t& seq, uint8_t& ch, uint8_t& value) {
  uint32_t age;
  return due(now, seq, ch, value, age);
}

bool AckTracker::due(uint32_t now, uint16_t& seq, uint8_t& ch, uint8_t& value, uint32_t& age) {
  bool slowToo;
  return due(now, seq, ch, value, age, slowToo);
}

bool AckTracker::due(uint32_t now, uint16_t& seq, uint8_t& ch, uint8_t& value, uint32_t& age, bool& slowToo) {
  for (int i = 0; i < MAX_PENDING; i++) {
    P& e = p_[i];
    if (!e.used || (int32_t)(now - e.next) < 0) continue;
    if (e.left == 0) {
      e.used = false;
      missed_++;
      // Boards that never answered: after a few whole events like that, they don't act on this input any more.
      for (int j = 0; j < e.nWait; j++)
        for (int k = 0; k < nU_; k++)
          if (u_[k].id == e.wait[j] && u_[k].ch == e.ch && ++u_[k].misses >= FORGET_AFTER) {
            for (int m = k + 1; m < nU_; m++) u_[m - 1] = u_[m];
            nU_--;
            break;
          }
      continue;
    }
    e.left--;
    slowToo = resendSlowToo(e.interval, e.n);
    e.n++;
    e.next = now + resendGap(e.interval, e.n);
    seq = e.seq;
    ch = e.ch;
    value = e.value;
    age = now - e.first;
    resends_++;
    return true;
  }
  return false;
}

bool LiveSet::has(uint32_t id) const {
  for (int i = 0; i < n_; i++)
    if (ids_[i] == id) return true;
  return false;
}

void LiveSet::add(uint32_t id) {
  if (has(id)) return;
  if (n_ < MAX) {
    ids_[n_++] = id;
    return;
  }
  for (int i = 1; i < MAX; i++) ids_[i - 1] = ids_[i];  // full: forget the oldest
  ids_[MAX - 1] = id;
}

void LiveSet::drop(uint32_t id) {
  int k = 0;
  for (int i = 0; i < n_; i++)
    if (ids_[i] != id) ids_[k++] = ids_[i];
  n_ = k;
}

}  // namespace ratcomms
