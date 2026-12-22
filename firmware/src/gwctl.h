// Whether a gateway does what an AI asked for (item 57, 0.45.0). Everything that decides is here, on the gateway itself, so a hacked server,
// or an AI that's been fooled, changes nothing:
//  - off until the installer turns it on, on site
//  - only outputs on the gateway's own list, which the server can't change
//  - a command is signed with the server's key, numbered, and 10 seconds old at most; an old or repeated one is refused
//  - gates, doors and locks need the owner's yes for that one action: a signature from the owner's phone, over this gateway's own random
//    number, checked here. It lasts 60 seconds and works once
//  - nothing waits: when the connection drops, so does anything not finished
// Plain C++ and mbedTLS (no Arduino), so every refusal is in the PC tests.
#pragma once
#include <stdint.h>
#include <string>
#include <vector>
#include "siteview.h"

namespace ratcomms {

struct CtlItem {
  uint32_t node = 0;
  uint8_t ch = 0;
  bool ask = true;                            // Ask the owner (else Straight away)
};
struct CtlOwner {
  std::string name;
  uint8_t pub[65] = {};                       // the phone's public key (P-256, uncompressed)
  uint8_t token[32] = {};                     // SHA-256 of what the phone shows the server to fetch its questions. Can't say yes to anything
};
struct CtlCmd {
  std::string id, who, board, name;           // names as the server has them: they must still be what the gateway calls them
  uint32_t n = 0, exp = 0;                    // number, and when it runs out (UTC)
  int boardNo = 0, ch = 0;
  bool on = false;
  uint8_t mac[32] = {};
};
std::string ctlCanon(const CtlCmd& c);        // what the server signs
std::string yesCanon(const std::string& gateway, const std::string& nonce, const std::string& board, const std::string& name, bool on, const std::string& who);  // what the phone signs
bool mustAsk(const std::string& name);        // gates, doors, locks...: never straight away, whatever was ticked

class GwControl {
 public:
  static constexpr uint32_t CMD_S = 10, YES_MS = 60000;
  static constexpr int MAX_ITEMS = 64, MAX_OWNERS = 4;
  bool on = false;
  std::vector<CtlItem> items;
  std::vector<CtlOwner> owners;
  std::string gateway;                        // this gateway's id, in what the phone signs

  // A command. key: SHA-256 of the server's key. last: the newest number seen from that server; save it before acting. nonce: 16 fresh random bytes.
  // CR_GO: do it now (out says what). CR_ASKED: ask() is the question for the owner. Else why not.
  CtlRes take(const CtlCmd& c, const uint8_t key[32], uint32_t& last, uint32_t utc, uint32_t now, const SiteView& v, const uint8_t nonce[16], CtlItem& out);
  struct Ask {
    bool used = false;
    CtlCmd cmd;
    CtlItem item;
    std::string nonce, board, name;
    uint32_t at = 0;
  };
  const Ask& ask() const { return ask_; }
  // The owner's answer. sig: DER, over yesCanon(). CR_GO, or why not. Used up either way, except a fake yes, which leaves the real owner's chance open.
  CtlRes answer(const std::string& id, bool yes, const uint8_t* sig, size_t sigLen, uint32_t now, CtlItem& out, CtlCmd& cmd);
  bool expired(uint32_t now, CtlCmd& cmd);    // the question ran out: true once
  bool drop(CtlCmd& cmd);                     // the connection went: true if a question was open
  int find(uint32_t node, uint8_t ch) const;
  bool straightAway(const CtlItem& i, const SiteView& v) const { return !i.ask && !mustAsk(v.outName(i.node, i.ch)) && !mustAsk(v.boardName(i.node)); }
  std::string json(const SiteView& v) const;  // for the status: what may be asked for. No keys, no ids

 private:
  Ask ask_;
};

}  // namespace ratcomms
