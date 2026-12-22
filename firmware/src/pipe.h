// A phone's command to a far board, carried by the board it's connected to (0.49.0). "Connect through this board": phone to near board by
// Bluetooth, near board to far board over normal wireless. The near board is only the postman: the phone signs each command for the far
// board, with a one-time challenge from it, so nothing in between can make one up, change one or send one again.
// This is the carrying: a text goes over in pieces (relaysend.h), each answered with the next byte wanted, and the answer comes back the
// same way. Plain C++ (no Arduino), so it runs in the PC tests.
#pragma once
#include <stdint.h>
#include <string>
#include "packet.h"
#include "relaysend.h"

namespace ratcomms {

constexpr size_t PIPE_MAX = 16000;           // the longest text, either way
constexpr uint32_t PIPE_QUIET_MS = 8000;     // nothing heard for this long: the other end is gone
constexpr uint32_t PIPE_THINK_MS = 15000;    // the far board has the command, and hasn't started answering

// Sends one text.
class PipeOut {
 public:
  bool start(uint32_t to, uint16_t ses, uint8_t step, const std::string& text, uint32_t now) {
    if (text.empty() || text.size() > PIPE_MAX) return on_ = false;
    to_ = to;
    ses_ = ses;
    step_ = step;
    text_ = text;
    air_.start(0, now);
    return on_ = true;
  }
  void stop() {
    on_ = false;
    std::string().swap(text_);
  }
  bool on() const { return on_; }
  bool lost(uint32_t now) const { return on_ && air_.lost(now, PIPE_QUIET_MS); }
  uint8_t misses() const { return air_.misses(); }
  // The next piece to send now, or false.
  bool due(Message& m, uint32_t now) {
    uint32_t off, n;
    if (!on_ || !air_.due((uint32_t)text_.size(), now, off, n)) return false;
    m.type = MSG_PIPE;
    m.to = to_;
    m.eventSeq = ses_;
    m.otaStep = step_;
    m.otaSize = (uint32_t)text_.size();
    m.otaOff = off;
    m.otaN = (uint8_t)n;
    for (uint32_t i = 0; i < n; i++) m.otaData[i] = (uint8_t)text_[off + i];
    return true;
  }
  // The other end says what it wants next. True when it has everything.
  bool answer(const Message& m, uint32_t now) {
    if (!on_ || m.eventSeq != ses_ || m.otaOff > text_.size()) return false;
    air_.answer(m.otaOff, m.otaSize != 0, now);
    if (air_.got() < text_.size()) return false;
    stop();
    return true;
  }

 private:
  bool on_ = false;
  uint32_t to_ = 0;
  uint16_t ses_ = 0;
  uint8_t step_ = 0;
  std::string text_;
  RelaySend air_;
};

// Takes one text.
class PipeIn {
 public:
  enum Got { NOTHING, MORE, ALL };
  // The near board expects an answer from one board, in one session.
  void expect(uint32_t from, uint16_t ses) {
    clear();
    from_ = from;
    ses_ = ses;
    known_ = true;
  }
  void clear() {
    known_ = done_ = false;
    total_ = 0;
    std::string().swap(text_);
  }
  bool knows(uint32_t from, uint16_t ses) const { return known_ && from_ == from && ses_ == ses; }
  bool done() const { return done_; }
  uint32_t from() const { return from_; }
  uint16_t ses() const { return ses_; }
  // A piece. back: what to tell the sender (unless NOTHING). again: it had that already, so our answer was lost. ALL comes once.
  Got take(uint32_t from, const Message& m, Message& back, bool& again) {
    again = false;
    if (!knows(from, m.eventSeq) || !m.otaN || !m.otaSize || m.otaSize > PIPE_MAX || m.otaOff + m.otaN > m.otaSize) return NOTHING;
    if (!total_) total_ = m.otaSize;
    if (m.otaSize != total_) return NOTHING;
    bool gap = false, all = false;
    if (done_ || m.otaOff < text_.size()) again = true;
    else if (m.otaOff > text_.size()) gap = true;
    else {
      text_.append((const char*)m.otaData, m.otaN);
      all = done_ = text_.size() == total_;
    }
    back.type = MSG_PIPE;
    back.to = from;
    back.eventSeq = m.eventSeq;
    back.otaStep = m.otaStep == PIPE_ASK ? PIPE_ASK_GOT : PIPE_ANSWER_GOT;
    back.otaOff = done_ ? total_ : (uint32_t)text_.size();
    back.otaSize = gap ? 1 : 0;
    back.otaN = 0;
    return all ? ALL : MORE;
  }
  std::string& text() { return text_; }

 private:
  bool known_ = false, done_ = false;
  uint32_t from_ = 0, total_ = 0;
  uint16_t ses_ = 0;
  std::string text_;
};

}  // namespace ratcomms
