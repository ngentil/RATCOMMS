#include "sitelog.h"

namespace ratcomms {

void SiteLog::begin(LogFs* fs) {
  fs_ = fs;
  uint32_t ids[MAX_SEGS + 8];
  int n = fs_->list(ids, MAX_SEGS + 8);
  for (int i = 1; i < n; i++)  // oldest first
    for (int j = i; j > 0 && ids[j] < ids[j - 1]; j--) {
      uint32_t t = ids[j];
      ids[j] = ids[j - 1];
      ids[j - 1] = t;
    }
  nSeg_ = 0;
  bool cut = false;
  for (int i = 0; i < n; i++) {
    if (n - i > MAX_SEGS) {
      fs_->remove(ids[i]);
      continue;
    }
    uint32_t c = fs_->size(ids[i]) / sizeof(Rec);  // a power cut mid-write leaves part of a record: not counted
    if (!c) {
      fs_->remove(ids[i]);
      continue;
    }
    if (c > SEG) c = SEG;
    Rec r;
    bool whole = fs_->read(ids[i], (c - 1) * sizeof(Rec), &r, sizeof r) == sizeof r && r.n >= ids[i] + c - 1;
    seg_[nSeg_++] = {ids[i], c, whole ? r.n : ids[i] + c - 1};
    cut = !whole || fs_->size(ids[i]) % sizeof(Rec);
  }
  last_ = nSeg_ ? seg_[nSeg_ - 1].last : 0;
  next_ = nSeg_ ? last_ + 1 + SKIP : 1;
  // Carries on in the newest file, or every restart would use up one of the 60: a site with bad power lost its older log that way. Never
  // after a cut-off record.
  fresh_ = cut || !nSeg_;
  nBuf_ = 0;
}

uint32_t SiteLog::add(Rec r, uint32_t now, bool soon) {
  if (nBuf_ == BUF && !save()) {  // storage trouble: keep the newest
    for (int i = 1; i < BUF; i++) buf_[i - 1] = buf_[i];
    nBuf_--;
    lost_++;
  }
  r.n = last_ = next_++;
  if (!nBuf_) savedAt_ = now;
  buf_[nBuf_++] = r;
  soon_ |= soon;
  return r.n;
}

bool SiteLog::save() {
  soon_ = false;
  if (!nBuf_) return true;
  if (!fs_) return false;
  int at = 0;
  while (at < nBuf_) {
    bool newFile = fresh_ || !nSeg_ || seg_[nSeg_ - 1].count >= SEG;
    if (newFile) {
      if (nSeg_ == MAX_SEGS) {
        fs_->remove(seg_[0].id);
        for (int i = 1; i < nSeg_; i++) seg_[i - 1] = seg_[i];
        nSeg_--;
      }
      seg_[nSeg_] = {buf_[at].n, 0, 0};
    }
    Seg& s = seg_[newFile ? nSeg_ : nSeg_ - 1];
    int k = 1;
    while (at + k < nBuf_ && s.count + k < SEG) k++;
    if (!fs_->append(s.id, buf_ + at, k * sizeof(Rec))) {
      fresh_ = true;  // part of it may be there: the next try goes in a new file
      if (newFile) fs_->remove(s.id);
      for (int i = at; i < nBuf_; i++) buf_[i - at] = buf_[i];
      nBuf_ -= at;
      return false;
    }
    if (newFile) {
      nSeg_++;
      fresh_ = false;
    }
    s.count += k;
    s.last = buf_[at + k - 1].n;
    at += k;
  }
  nBuf_ = 0;
  return true;
}

void SiteLog::prune(uint32_t utc) {
  if (!utc || utc < KEEP_S) return;
  while (nSeg_ > 1) {  // a whole file at a time, once its newest record is too old
    Rec r;
    const Seg& s = seg_[0];
    if (fs_->read(s.id, (s.count - 1) * sizeof(Rec), &r, sizeof r) != sizeof r) return;
    if (!r.t || r.t >= utc - KEEP_S) return;
    fs_->remove(s.id);
    for (int i = 1; i < nSeg_; i++) seg_[i - 1] = seg_[i];
    nSeg_--;
  }
}

void SiteLog::poll(uint32_t now, uint32_t utc) {
  if (nBuf_ && (soon_ || nBuf_ >= BUF / 2 || now - savedAt_ >= SAVE_MS)) {
    if (!save()) savedAt_ = now;  // again in a while
  }
  if (utc && (!prunedAt_ || (int32_t)(now - prunedAt_) > 3600000)) {
    prunedAt_ = now | 1;
    prune(utc);
  }
}

uint32_t SiteLog::first() const { return nSeg_ ? seg_[0].id : nBuf_ ? buf_[0].n : 0; }

uint32_t SiteLog::count() const {
  uint32_t c = nBuf_;
  for (int i = 0; i < nSeg_; i++) c += seg_[i].count;
  return c;
}
uint32_t SiteLog::back(int k) const {
  if (k < 1) return next_;
  if (k <= nBuf_) return buf_[nBuf_ - k].n;
  k -= nBuf_;
  for (int i = nSeg_ - 1; i >= 0; i--) {
    if ((uint32_t)k <= seg_[i].count) return numberAt(seg_[i], seg_[i].count - k);
    k -= seg_[i].count;
  }
  return first();
}

uint32_t SiteLog::numberAt(const Seg& s, uint32_t off) const {
  if (s.last - s.id + 1 == s.count) return s.id + off;  // no jumps in this one
  Rec r;
  return fs_->read(s.id, off * sizeof(Rec), &r, sizeof r) == sizeof r ? r.n : s.last;
}
uint32_t SiteLog::offsetOf(const Seg& s, uint32_t n) const {
  if (n <= s.id) return 0;
  uint32_t lo = 0, hi = s.count;
  if (s.last - s.id + 1 == s.count) return n - s.id;
  while (lo < hi) {
    uint32_t mid = (lo + hi) / 2;
    if (numberAt(s, mid) < n) lo = mid + 1;
    else hi = mid;
  }
  return lo;
}

int SiteLog::read(uint32_t n, Rec* out, int cap) {
  int k = 0;
  for (int i = 0; i < nSeg_ && k < cap; i++) {
    const Seg& s = seg_[i];
    if (n > s.last) continue;
    uint32_t off = offsetOf(s, n);
    int want = (int)(s.count - off) < cap - k ? (int)(s.count - off) : cap - k;
    size_t got = fs_->read(s.id, off * sizeof(Rec), out + k, want * sizeof(Rec)) / sizeof(Rec);
    k += got;
    if (got) n = out[k - 1].n + 1;
    if ((int)got < want) n = s.last + 1;  // couldn't be read: go on with the next file
  }
  for (int i = 0; i < nBuf_ && k < cap; i++)
    if (buf_[i].n >= n) {
      out[k++] = buf_[i];
      n = buf_[i].n + 1;
    }
  return k;
}

uint32_t SiteLog::since(uint32_t utc) {
  for (int i = 0; i < nSeg_; i++) {
    Rec r;
    const Seg& s = seg_[i];
    if (fs_->read(s.id, (s.count - 1) * sizeof(Rec), &r, sizeof r) != sizeof r || (r.t && r.t < utc)) continue;
    uint32_t lo = 0, hi = s.count - 1;  // the first one at or after utc in this file
    while (lo < hi) {
      uint32_t mid = (lo + hi) / 2;
      if (fs_->read(s.id, mid * sizeof(Rec), &r, sizeof r) != sizeof r) return s.id;
      if (r.t < utc) lo = mid + 1;
      else hi = mid;
    }
    return numberAt(s, lo);
  }
  for (int i = 0; i < nBuf_; i++)
    if (buf_[i].t >= utc) return buf_[i].n;
  return next_;
}

}  // namespace ratcomms
