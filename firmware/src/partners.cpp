#include "partners.h"

namespace ratcomms {

int Partners::find(uint32_t node) const {
  for (int i = 0; i < n_; i++)
    if (p_[i].node == node) return i;
  return -1;
}

void Partners::onOther(uint32_t node, bool quick, uint32_t now) {
  int i = find(node);
  if (i < 0 || gone(p_[i], now)) return;
  p_[i].lastAt = now;
  if (quick) p_[i].quick = true;
}

bool Partners::onBeat(uint32_t node, const Message& m, bool quick, uint32_t now, Drop& d) {
  // A board that has just powered up isn't back until it can hear us too.
  if (m.ext && !(m.flags & HB_LINKED)) return false;
  int i = find(node);
  bool fresh = i < 0;
  if (fresh) {
    if (n_ < MAX) {
      i = n_++;
    } else {  // full: forget the one silent longest
      i = 0;
      for (int k = 1; k < MAX; k++)
        if ((int32_t)(p_[k].lastAt - p_[i].lastAt) < 0) i = k;
    }
    p_[i] = Partner();
    p_[i].node = node;
  }
  Partner& p = p_[i];
  // Its clock went backwards, or it has been up for less time than we've missed it.
  bool reboot = !fresh && (m.uptime < p.uptime || (gone(p, now) && now - p.lastAt > m.uptime * 1000u + 2000u));
  bool away = !fresh && (reboot || gone(p, now));
  if (away) {
    d = Drop();
    d.node = node;
    d.outMs = now - p.lastAt;
    if (reboot) {
      d.flags = DROP_REBOOT;
      d.linkMs = m.linkMs;
      d.why = m.start;
    }
    p.quick = false;  // learn again which links reach it
  }
  p.lastAt = p.beatAt = now;
  p.uptime = m.uptime;
  p.ext = m.ext;
  p.bleLeft = m.bleLeft;
  p.flags = m.flags;
  p.flags2 = m.flags2;
  if (quick) p.quick = true;
  return away;
}

}  // namespace ratcomms
