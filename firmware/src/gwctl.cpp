#include "gwctl.h"

#include <ctype.h>
#include <string.h>
#include "mbedtls/ecdsa.h"
#include "mbedtls/ecp.h"
#include "mbedtls/md.h"

namespace ratcomms {

static std::string line(const std::string& s) {  // one line, whatever is in a name
  std::string o;
  for (unsigned char c : s) o += c < 0x20 || c == 0x7F ? ' ' : (char)c;
  return o;
}
std::string ctlCanon(const CtlCmd& c) {
  return "RatGW command v1\n" + line(c.id) + "\n" + std::to_string(c.n) + "\n" + std::to_string(c.exp) + "\n" + std::to_string(c.boardNo) + "\n" + std::to_string(c.ch) + "\n" +
         (c.on ? "on" : "off") + "\n" + line(c.who) + "\n" + line(c.board) + "\n" + line(c.name) + "\n";
}
std::string yesCanon(const std::string& gw, const std::string& nonce, const std::string& board, const std::string& name, bool on, const std::string& who) {
  return "RatGW yes v1\n" + line(gw) + "\n" + line(nonce) + "\n" + line(board) + "\n" + line(name) + "\n" + (on ? "on" : "off") + "\n" + line(who) + "\n";
}
bool mustAsk(const std::string& in) {
  std::string s;
  for (unsigned char c : in) s += (char)tolower(c);
  for (const char* w : {"gate", "door", "lock", "garage", "barrier", "boom", "strike", "bolt", "shutter", "roller", "hatch", "access", "entry", "exit", "alarm", "siren", "arm"}) {
    size_t n = strlen(w);
    for (size_t i = s.find(w); i != std::string::npos; i = s.find(w, i + 1))  // "arm" but not "farm" or "warm"
      if (n > 3 || ((i == 0 || !isalpha((unsigned char)s[i - 1])) && (i + n >= s.size() || !isalpha((unsigned char)s[i + n])))) return true;
  }
  return false;
}
static bool same(const uint8_t* a, const uint8_t* b, size_t n) {
  uint8_t d = 0;
  for (size_t i = 0; i < n; i++) d |= a[i] ^ b[i];
  return !d;
}
int GwControl::find(uint32_t node, uint8_t ch) const {
  for (size_t i = 0; i < items.size(); i++)
    if (items[i].node == node && items[i].ch == ch) return (int)i;
  return -1;
}

CtlRes GwControl::take(const CtlCmd& c, const uint8_t key[32], uint32_t& last, uint32_t utc, uint32_t now, const SiteView& v, const uint8_t nonce[16], CtlItem& out) {
  if (!on) return CR_OFF;
  std::string m = ctlCanon(c);
  uint8_t want[32];
  if (mbedtls_md_hmac(mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), key, 32, (const uint8_t*)m.data(), m.size(), want) || !same(want, c.mac, 32)) return CR_UNSIGNED;
  if (!utc) return CR_NO_TIME;
  if (c.n <= last) return CR_REPEATED;
  last = c.n;  // used, whatever comes next
  if (utc > c.exp || c.exp > utc + CMD_S + 5) return CR_EXPIRED;
  // The server names a board by its place in the list: it must still be the same board and output, by name, that it thinks it is.
  int at = -1;
  for (size_t i = 0; i < items.size(); i++)
    if (v.boardNo(items[i].node) == c.boardNo && items[i].ch == c.ch) at = (int)i;
  if (at < 0 || line(v.boardName(items[at].node)) != line(c.board) || line(v.outName(items[at].node, items[at].ch)) != line(c.name)) return CR_NOT_LISTED;
  out = items[at];
  if (straightAway(out, v)) return CR_GO;
  if (owners.empty()) return CR_NO_OWNER;
  if (ask_.used && now - ask_.at < YES_MS) return CR_BUSY;
  ask_ = Ask();
  ask_.used = true;
  ask_.cmd = c;
  ask_.item = out;
  ask_.board = line(v.boardName(out.node));
  ask_.name = line(v.outName(out.node, out.ch));
  ask_.at = now;
  static const char* H = "0123456789abcdef";
  for (int i = 0; i < 16; i++) {
    ask_.nonce += H[nonce[i] >> 4];
    ask_.nonce += H[nonce[i] & 15];
  }
  return CR_ASKED;
}

static bool verify(const uint8_t pub[65], const std::string& text, const uint8_t* sig, size_t n) {
  uint8_t h[32];
  if (mbedtls_md(mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), (const uint8_t*)text.data(), text.size(), h)) return false;
  mbedtls_ecp_keypair k;
  mbedtls_ecdsa_context c;
  mbedtls_ecp_keypair_init(&k);
  mbedtls_ecdsa_init(&c);
  mbedtls_ecp_group g;
  mbedtls_ecp_point q;
  mbedtls_ecp_group_init(&g);
  mbedtls_ecp_point_init(&q);
  bool ok = !mbedtls_ecp_group_load(&g, MBEDTLS_ECP_DP_SECP256R1) && !mbedtls_ecp_point_read_binary(&g, &q, pub, 65) && !mbedtls_ecp_check_pubkey(&g, &q);
  if (ok) {  // DER by hand: two numbers, so it's the same code with either version of the library
    mbedtls_mpi r, s;
    mbedtls_mpi_init(&r);
    mbedtls_mpi_init(&s);
    size_t at = 2;
    auto num = [&](mbedtls_mpi& x) {
      if (at + 2 > n || sig[at] != 2) return false;
      size_t l = sig[at + 1];
      if (l < 1 || l > 33 || at + 2 + l > n) return false;
      if (mbedtls_mpi_read_binary(&x, sig + at + 2, l)) return false;
      at += 2 + l;
      return true;
    };
    ok = n >= 8 && n <= 72 && sig[0] == 0x30 && sig[1] == n - 2 && num(r) && num(s) && at == n && !mbedtls_ecdsa_verify(&g, h, 32, &q, &r, &s);
    mbedtls_mpi_free(&r);
    mbedtls_mpi_free(&s);
  }
  mbedtls_ecp_point_free(&q);
  mbedtls_ecp_group_free(&g);
  mbedtls_ecdsa_free(&c);
  mbedtls_ecp_keypair_free(&k);
  return ok;
}

CtlRes GwControl::answer(const std::string& id, bool yes, const uint8_t* sig, size_t n, uint32_t now, CtlItem& out, CtlCmd& cmd) {
  if (!ask_.used || id != ask_.cmd.id) return CR_NO_ANSWER;  // nothing open by that name: late, or used already
  cmd = ask_.cmd;
  out = ask_.item;
  if (now - ask_.at >= YES_MS) {
    ask_ = Ask();
    return CR_NO_ANSWER;
  }
  if (!yes) {  // anyone may stop it: no is always safe
    ask_ = Ask();
    return CR_SAID_NO;
  }
  std::string text = yesCanon(gateway, ask_.nonce, ask_.board, ask_.name, ask_.cmd.on, ask_.cmd.who);
  for (const CtlOwner& o : owners)
    if (verify(o.pub, text, sig, n)) {
      ask_ = Ask();  // once
      if (!on || find(out.node, out.ch) < 0) return CR_OFF;  // turned off, or taken off the list, while it was being asked
      return CR_GO;
    }
  return CR_FAKE_YES;
}
bool GwControl::expired(uint32_t now, CtlCmd& cmd) {
  if (!ask_.used || now - ask_.at < YES_MS) return false;
  return drop(cmd);
}
bool GwControl::drop(CtlCmd& cmd) {
  if (!ask_.used) return false;
  cmd = ask_.cmd;
  ask_ = Ask();
  return true;
}
std::string GwControl::json(const SiteView& v) const {
  std::string o = "{\"on\":" + std::string(on ? "true" : "false") + ",\"outputs\":[";
  bool first = true;
  if (on)
    for (const CtlItem& i : items) {
      if (!v.boardNo(i.node)) continue;
      o += std::string(first ? "" : ",") + "{\"board\":" + std::to_string(v.boardNo(i.node)) + ",\"output\":" + std::to_string(i.ch) + ",\"board_name\":" + jsonText(line(v.boardName(i.node))) +
           ",\"name\":" + jsonText(line(v.outName(i.node, i.ch))) + ",\"ask\":" + (straightAway(i, v) ? "false" : "true") + "}";
      first = false;
    }
  return o + "]}";
}

}  // namespace ratcomms
