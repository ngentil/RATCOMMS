#include "missing.h"

namespace ratcomms {

int MissingWatch::find(uint32_t node) const {
  for (int i = 0; i < n_; i++)
    if (p_[i].node == node) return i;
  return -1;
}

void MissingWatch::configure(uint32_t limitMs, const uint32_t* nodes, int n, uint32_t now) {
  P next[MAX];
  int m = 0;
  for (int i = 0; i < n && m < MAX; i++) {
    if (!nodes[i]) continue;
    bool dup = false;
    for (int k = 0; k < m; k++) dup |= next[k].node == nodes[i];
    if (dup) continue;
    int at = find(nodes[i]);
    if (at >= 0) {
      next[m] = p_[at];
    } else {
      next[m] = P();
      next[m].node = nodes[i];
      next[m].since = now;
    }
    m++;
  }
  for (int i = 0; i < m; i++) p_[i] = next[i];
  n_ = m;
  limit_ = limitMs;
}

void MissingWatch::heard(uint32_t node, uint32_t now) {
  int i = find(node);
  if (i < 0) return;
  p_[i].heard = true;
  p_[i].left = false;
  p_[i].lastAt = now;
  p_[i].hushUntil = 0;
}

void MissingWatch::away(uint32_t node, uint16_t sec, uint32_t now) {
  int i = find(node);
  if (i < 0) return;
  if (sec == AWAY_LEFT) {
    p_[i].left = true;
    return;
  }
  p_[i].hushUntil = (now + sec * 1000u) | 1;
}

int MissingWatch::missing(uint32_t now, Miss* out, int max) const {
  if (!limit_) return 0;
  int k = 0;
  for (int i = 0; i < n_ && k < max; i++) {
    const P& p = p_[i];
    if (p.left) continue;
    if (p.hushUntil && (int32_t)(now - p.hushUntil) < 0) continue;  // away on purpose
    uint32_t from = p.heard ? p.lastAt : p.since;
    // A hush that ended counts as the last time it was heard: the limit starts again from there.
    if (p.hushUntil && (int32_t)(p.hushUntil - from) > 0) from = p.hushUntil;
    uint32_t gap = now - from;
    if (gap < limit_) continue;
    out[k].node = p.node;
    out[k].forMs = p.heard ? now - p.lastAt : now - p.since;
    out[k].never = !p.heard;
    k++;
  }
  return k;
}

int MissingWatch::left(uint32_t* out, int max) const {
  int k = 0;
  for (int i = 0; i < n_ && k < max; i++)
    if (p_[i].left) out[k++] = p_[i].node;
  return k;
}

void MissingWatch::setLeft(const uint32_t* nodes, int n) {
  for (int j = 0; j < n; j++) {
    int i = find(nodes[j]);
    if (i >= 0) p_[i].left = true;
  }
}

}  // namespace ratcomms
