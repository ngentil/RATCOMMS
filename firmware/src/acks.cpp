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
}

bool AckTracker::onAck(uint16_t seq, uint8_t ch, uint8_t value) {
  for (int i = 0; i < MAX_PENDING; i++) {
    P& e = p_[i];
    if (e.used && e.seq == seq && e.ch == ch && e.value == value) {
      e.used = false;
      acked_++;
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

}  // namespace ratcomms
