// Every way a control command must be refused, and the few it isn't (item 57 round B). No board needed.
#include <stdio.h>
#include <string.h>
#include "../src/acks.h"
#include "../src/gwctl.h"
#include "../src/packet.h"
#include "mbedtls/ctr_drbg.h"
#include "mbedtls/ecdsa.h"
#include "mbedtls/entropy.h"
#include "mbedtls/md.h"
using namespace ratcomms;
static int fails = 0;
#define CHECK(x) do { if (!(x)) { printf("FAIL line %d: %s\n", __LINE__, #x); fails++; } } while (0)

struct Phone {  // the owner's: its key never leaves it
  mbedtls_ecdsa_context k;
  mbedtls_entropy_context e;
  mbedtls_ctr_drbg_context r;
  Phone() {
    mbedtls_ecdsa_init(&k);
    mbedtls_entropy_init(&e);
    mbedtls_ctr_drbg_init(&r);
    mbedtls_ctr_drbg_seed(&r, mbedtls_entropy_func, &e, nullptr, 0);
    mbedtls_ecdsa_genkey(&k, MBEDTLS_ECP_DP_SECP256R1, mbedtls_ctr_drbg_random, &r);
  }
  ~Phone() {
    mbedtls_ecdsa_free(&k);
    mbedtls_ctr_drbg_free(&r);
    mbedtls_entropy_free(&e);
  }
  CtlOwner owner() {
    CtlOwner o;
    o.name = "Owner";
    size_t n;
#if MBEDTLS_VERSION_MAJOR >= 3
    mbedtls_ecp_point_write_binary(&k.MBEDTLS_PRIVATE(grp), &k.MBEDTLS_PRIVATE(Q), MBEDTLS_ECP_PF_UNCOMPRESSED, &n, o.pub, 65);
#else
    mbedtls_ecp_point_write_binary(&k.grp, &k.Q, MBEDTLS_ECP_PF_UNCOMPRESSED, &n, o.pub, 65);
#endif
    return o;
  }
  std::string sign(const std::string& t) {
    uint8_t h[32], s[160];
    size_t n = 0;
    mbedtls_md(mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), (const uint8_t*)t.data(), t.size(), h);
#if MBEDTLS_VERSION_MAJOR >= 3
    mbedtls_ecdsa_write_signature(&k, MBEDTLS_MD_SHA256, h, 32, s, sizeof s, &n, mbedtls_ctr_drbg_random, &r);
#else
    mbedtls_ecdsa_write_signature(&k, MBEDTLS_MD_SHA256, h, 32, s, &n, mbedtls_ctr_drbg_random, &r);
#endif
    return std::string((char*)s, n);
  }
};

static const uint32_t U = 1766390531;
static uint8_t KEY[32], NONCE[16];
static CtlCmd cmd(uint32_t n, int board, int ch, const char* bn, const char* on, bool sw = true, uint32_t exp = U + 10) {
  CtlCmd c;
  c.id = "c" + std::to_string(n);
  c.who = "Claude";
  c.board = bn;
  c.name = on;
  c.n = n;
  c.exp = exp;
  c.boardNo = board;
  c.ch = ch;
  c.on = sw;
  std::string m = ctlCanon(c);
  mbedtls_md_hmac(mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), KEY, 32, (const uint8_t*)m.data(), m.size(), c.mac);
  return c;
}

int main() {
  memset(KEY, 7, 32);
  memset(NONCE, 3, 16);
  SiteView v;
  SiteNames nm;
  SiteBoard a, b;
  a.node = 0xA1;
  a.name = "Workshop";
  a.out[0] = "Lights";
  a.out[1] = "Heater";
  b.node = 0xB2;
  b.name = "Front";
  b.out[0] = "Gate motor";
  nm.boards = {a, b};
  v.setNames(nm);
  Phone owner, thief;
  GwControl g;
  g.gateway = "0000c001";
  uint32_t last = 0;
  CtlItem it;
  CtlCmd done;
  auto take = [&](const CtlCmd& c, uint32_t utc = U, uint32_t now = 1000) { return g.take(c, KEY, last, utc, now, v, NONCE, it); };
  auto yes = [&](Phone& p, bool on = true, const char* name = "Gate motor") { return p.sign(yesCanon(g.gateway, g.ask().nonce, "Front", name, on, "Claude")); };
  auto say = [&](const std::string& s, uint32_t now = 2000) { return g.answer(g.ask().cmd.id, true, (const uint8_t*)s.data(), s.size(), now, it, done); };

  // Turned off: nothing, however well signed.
  g.items = {{0xA1, 1, false}, {0xB2, 1, true}};
  g.owners = {owner.owner()};
  CHECK(take(cmd(1, 1, 1, "Workshop", "Lights")) == CR_OFF && last == 0);
  CHECK(g.json(v) == "{\"on\":false,\"outputs\":[]}");
  g.on = true;
  // A light on the list: straight away.
  CHECK(take(cmd(1, 1, 1, "Workshop", "Lights")) == CR_GO && it.node == 0xA1 && it.ch == 1);
  // Repeated, or an older one.
  CHECK(take(cmd(1, 1, 1, "Workshop", "Lights")) == CR_REPEATED);
  CHECK(take(cmd(5, 1, 1, "Workshop", "Lights")) == CR_GO);
  CHECK(take(cmd(4, 1, 1, "Workshop", "Lights")) == CR_REPEATED);
  // Not signed, signed by someone else, or changed on the way.
  CtlCmd c = cmd(6, 1, 1, "Workshop", "Lights");
  c.mac[0] ^= 1;
  CHECK(take(c) == CR_UNSIGNED && last == 5);
  for (int i = 0; i < 7; i++) {
    c = cmd(6, 1, 1, "Workshop", "Lights");
    if (i == 0) c.on = false;
    if (i == 1) c.ch = 2;
    if (i == 2) c.boardNo = 2;
    if (i == 3) c.n = 9;
    if (i == 4) c.exp += 5;
    if (i == 5) c.who = "Somebody";
    if (i == 6) c.id = "x";
    CHECK(take(c) == CR_UNSIGNED);
  }
  // Too late, too far ahead, or no idea of the time.
  CHECK(take(cmd(6, 1, 1, "Workshop", "Lights"), U + 11) == CR_EXPIRED);
  CHECK(take(cmd(7, 1, 1, "Workshop", "Lights", true, U + 3600)) == CR_EXPIRED);
  CHECK(take(cmd(8, 1, 1, "Workshop", "Lights"), 0) == CR_NO_TIME);
  // Not on the list, or no longer what the server thinks it is.
  CHECK(take(cmd(10, 1, 2, "Workshop", "Heater")) == CR_NOT_LISTED);
  CHECK(take(cmd(11, 3, 1, "Workshop", "Lights")) == CR_NOT_LISTED);
  CHECK(take(cmd(12, 1, 1, "Workshop", "Gate motor")) == CR_NOT_LISTED);
  CHECK(take(cmd(13, 1, 1, "Front", "Lights")) == CR_NOT_LISTED);
  // A gate asks the owner, even if somebody ticked "straight away" for it.
  g.items[1].ask = false;
  CHECK(take(cmd(14, 2, 1, "Front", "Gate motor")) == CR_ASKED && g.ask().used && g.ask().nonce == "03030303030303030303030303030303");
  CHECK(g.json(v).find("\"name\":\"Gate motor\",\"ask\":true") != std::string::npos && g.json(v).find("\"name\":\"Lights\",\"ask\":false") != std::string::npos);
  CHECK(take(cmd(15, 2, 1, "Front", "Gate motor")) == CR_BUSY);  // one question at a time
  // A fake yes: another phone, another action, another gateway, a changed or empty one. None of them uses up the owner's chance.
  CHECK(say(yes(thief)) == CR_FAKE_YES && say(yes(owner, false)) == CR_FAKE_YES && say(yes(owner, true, "Lights")) == CR_FAKE_YES);
  CHECK(say(owner.sign(yesCanon("0000c002", g.ask().nonce, "Front", "Gate motor", true, "Claude"))) == CR_FAKE_YES);
  CHECK(say(owner.sign(yesCanon(g.gateway, "00", "Front", "Gate motor", true, "Claude"))) == CR_FAKE_YES);
  CHECK(say(owner.sign(yesCanon(g.gateway, g.ask().nonce, "Front", "Gate motor", true, "Someone else"))) == CR_FAKE_YES);
  std::string s = yes(owner);
  for (size_t i = 0; i < s.size(); i++) {
    std::string x = s;
    x[i] ^= 0x10;
    CHECK(say(x) == CR_FAKE_YES);
  }
  for (size_t i = 0; i < s.size(); i++) CHECK(say(s.substr(0, i)) == CR_FAKE_YES);
  CHECK(say(s + "x") == CR_FAKE_YES && say(std::string(300, 'x')) == CR_FAKE_YES);
  // No yes at all, or the wrong question.
  CHECK(g.answer("c99", true, (const uint8_t*)s.data(), s.size(), 2000, it, done) == CR_NO_ANSWER);
  // The real one, once.
  CHECK(say(s) == CR_GO && it.node == 0xB2 && it.ch == 1 && done.on && done.who == "Claude");
  CHECK(g.answer("c14", true, (const uint8_t*)s.data(), s.size(), 2100, it, done) == CR_NO_ANSWER && !g.ask().used);
  // The same yes for the next question: refused, its random number is another.
  memset(NONCE, 4, 16);
  CHECK(take(cmd(20, 2, 1, "Front", "Gate motor")) == CR_ASKED && say(s) == CR_FAKE_YES);
  // The owner says no.
  CHECK(g.answer("c20", false, nullptr, 0, 2000, it, done) == CR_SAID_NO && !g.ask().used);
  // No answer in 60 seconds means no.
  CHECK(take(cmd(21, 2, 1, "Front", "Gate motor"), U, 100000) == CR_ASKED);
  s = yes(owner);
  CHECK(!g.expired(159999, done) && g.expired(160000, done) && done.id == "c21" && !g.expired(160001, done));
  CHECK(take(cmd(22, 2, 1, "Front", "Gate motor"), U, 200000) == CR_ASKED);
  s = yes(owner);
  CHECK(say(s, 260000) == CR_NO_ANSWER);
  // The connection drops: nothing is left to run later.
  CHECK(take(cmd(23, 2, 1, "Front", "Gate motor"), U, 300000) == CR_ASKED);
  s = yes(owner);
  CHECK(g.drop(done) && !g.ask().used && !g.drop(done));
  CHECK(g.answer("c23", true, (const uint8_t*)s.data(), s.size(), 300100, it, done) == CR_NO_ANSWER);
  // Turned off, or taken off the list, while it was being asked.
  CHECK(take(cmd(24, 2, 1, "Front", "Gate motor"), U, 400000) == CR_ASKED);
  s = yes(owner);
  g.on = false;
  CHECK(say(s, 400100) == CR_OFF);
  g.on = true;
  CHECK(take(cmd(25, 2, 1, "Front", "Gate motor"), U, 500000) == CR_ASKED);
  s = yes(owner);
  g.items.pop_back();
  CHECK(say(s, 500100) == CR_OFF);
  // No phone set up: nobody can say yes, so it's refused at once.
  g.items.push_back({0xB2, 1, true});
  g.owners.clear();
  CHECK(take(cmd(26, 2, 1, "Front", "Gate motor"), U, 600000) == CR_NO_OWNER);
  CHECK(take(cmd(27, 1, 1, "Workshop", "Lights"), U, 600000) == CR_GO);  // a light still doesn't need one
  // Names decide it as well as the tick.
  for (const char* w : {"Front Gate", "garage", "Door strike", "Maglock", "Arm alarm", "Roller shutter"}) CHECK(mustAsk(w));
  for (const char* w : {"Lights", "Farm lights", "Warm lamp", "Fan", "Pump"}) CHECK(!mustAsk(w));
  // Every answer has words, and a refusal never says "done".
  for (int r = 1; r < 32; r++) CHECK(!ctlWords((uint8_t)r).empty() && ctlWords((uint8_t)r).find("done") != 0);
  // On the air: an answer to a control message isn't an RX answering a press.
  Message m, d;
  m.type = MSG_CTL;
  m.to = 1;
  m.eventSeq = 9;
  m.flags = CTL_ANSWER;
  m.node = 0xB2;
  m.channel = 1;
  m.value = CTL_DONE;
  uint8_t buf[64];
  size_t n = encodeMessage(m, buf, sizeof buf);
  CHECK(n == 14 && decodeMessage(buf, n, d) && d.type == MSG_CTL && d.type != MSG_ACK && d.node == 0xB2 && d.flags == CTL_ANSWER && !decodeMessage(buf, 13, d));
  if (!fails) printf("control tests passed\n");
  return fails ? 1 : 0;
}
