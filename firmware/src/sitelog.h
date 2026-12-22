// The site's log on a gateway (RatGW, 0.43.0): small fixed records, kept 90 days in the board's flash and through a power cut.
// Oldest goes first, and it never takes more than its share of the storage. Plain C++ (no Arduino): the files are behind
// LogFs, so it runs in the PC tests.
#pragma once
#include <stddef.h>
#include <stdint.h>

namespace ratcomms {

enum RecKind : uint8_t {
  REC_INPUT = 1,    // node, ch, val = on
  REC_OUTPUT = 2,   // node, ch, val = on
  REC_LOST = 3,     // node: not heard any more
  REC_BACK = 4,     // node, a = seconds away
  REC_RESTART = 5,  // node, val = START_*
  REC_VALUE = 6,    // node, ch = value channel, a = hundredths of its unit
  REC_HEALTH = 7,   // node, val = temperature + 100, a = free memory KB
  REC_START = 8,    // this gateway started: val = START_*
  REC_NET = 9,      // the network cable: val = up
  REC_ALARM = 10,   // node, ch, val = on, a = 0 an input, 1 an output
  REC_CONTROL = 11, // somebody asked for an output: node, ch, val = what they asked for, a = result (CtlRes) + who * 256 (item 57)
  REC_SETUP = 12,   // the installer changed this gateway's settings
};

struct Rec {
  uint32_t n = 0;     // counts up for ever, so nothing is lost or shown twice
  uint32_t t = 0;     // UTC seconds since 1970, 0 = the clock wasn't set yet
  uint32_t node = 0;
  int32_t a = 0;
  uint8_t kind = 0, ch = 0, val = 0, spare = 0;
};
static_assert(sizeof(Rec) == 20, "saved in flash as it is");

// Files named by a number. All of it may fail (full, worn out): the log then loses records, never the board.
struct LogFs {
  virtual ~LogFs() {}
  virtual int list(uint32_t* ids, int cap) = 0;  // any order
  virtual uint32_t size(uint32_t id) = 0;
  virtual bool append(uint32_t id, const void* d, size_t n) = 0;
  virtual size_t read(uint32_t id, uint32_t off, void* d, size_t n) = 0;
  virtual void remove(uint32_t id) = 0;
};

class SiteLog {
 public:
  static constexpr uint32_t SEG = 2048;           // records a file: 40 KB
  static constexpr int MAX_SEGS = 60;             // 2.4 MB, over 120,000 records
  static constexpr uint32_t KEEP_S = 90u * 86400;
  static constexpr int BUF = 64;                  // waiting to be saved
  static constexpr uint32_t SAVE_MS = 5000;

  void begin(LogFs* fs);
  uint32_t add(Rec r, uint32_t now, bool soon);   // soon: save at the next poll (alarms, faults). Returns its number
  void poll(uint32_t now, uint32_t utc);          // saves what's waiting, drops what's too old
  bool save();
  uint32_t first() const;                         // the oldest one kept, 0 = none
  uint32_t last() const { return last_; }         // the newest
  // The highest number that may ever have been given out. A live server gets records the moment they happen, up to 5 s before they're saved,
  // so after a power cut it can have some this board has lost. Numbers carry on past them: never the same number for two things.
  uint32_t top() const { return next_ - 1; }
  static constexpr uint32_t SKIP = 256;           // more than can ever be waiting to be saved
  uint32_t back(int k) const;                     // the number of the k-th newest, or of the oldest
  // Up to cap records from number n on, saved or not. Returns how many; numbers can jump where something was dropped.
  int read(uint32_t n, Rec* out, int cap);
  // The number of the first record at or after this time (records without a time count as older).
  uint32_t since(uint32_t utc);
  uint32_t count() const;                         // how many are kept
  uint32_t lostRecords() const { return lost_; }  // couldn't be saved

 private:
  // id = its first record's number. Numbers in it only go up, with a jump after each restart.
  struct Seg { uint32_t id, count, last; };
  uint32_t numberAt(const Seg& s, uint32_t off) const;
  uint32_t offsetOf(const Seg& s, uint32_t n) const;  // of the first record numbered n or more
  void prune(uint32_t utc);
  LogFs* fs_ = nullptr;
  Seg seg_[MAX_SEGS + 1] = {};
  int nSeg_ = 0;
  Rec buf_[BUF];
  int nBuf_ = 0;
  uint32_t next_ = 1, last_ = 0, savedAt_ = 0, prunedAt_ = 0, lost_ = 0;
  bool soon_ = false, fresh_ = true;              // fresh: start a new file with the next save
};

}  // namespace ratcomms
