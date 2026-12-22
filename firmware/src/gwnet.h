// The gateway's outgoing connections (0.44.0): TLS 1.2 to one address, always checked, never "skip the check". Two ways, and no third:
// - pin: the server's own certificate must be exactly the one whose fingerprint the app saved, or
// - none: a normal certificate for that name, from an authority in roots.h, in date.
// On top: one HTTP request at a time, and a WebSocket. Only in builds with a network port.
#pragma once
#ifdef RC_ETH_CS
#include <Arduino.h>
#include <functional>
#include <string>
#include "mbedtls/ctr_drbg.h"
#include "mbedtls/entropy.h"
#include "mbedtls/ssl.h"
#include "mbedtls/x509_crt.h"

namespace gw {
struct Address {
  String host;
  uint16_t port = 443;
};
bool parseAddress(const String& s, Address& a);  // https:// only

class Tls {
 public:
  Tls();
  ~Tls() { close(); }
  Tls(const Tls&) = delete;
  // pin: 32 bytes or nullptr. False: why() says what's wrong, in plain words. seenPin() is the certificate it showed.
  bool open(const Address& a, const uint8_t* pin, uint32_t timeoutMs = 12000);
  void close();
  bool up() const { return fd_ >= 0; }
  bool write(const void* d, size_t n);
  bool write(const std::string& s) { return write(s.data(), s.size()); }
  int read(void* d, size_t n, uint32_t waitMs);  // bytes, 0 = nothing yet, -1 = gone
  bool line(std::string& l, size_t cap, uint32_t waitMs);
  const char* why() const { return why_; }
  const uint8_t* seenPin() const { return seen_; }
  bool notTrusted() const { return notTrusted_; }  // it answered, but its certificate isn't a normal one for that name

 private:
  bool fail(const char* w) { why_ = w; close(); return false; }
  int fd_ = -1;
  const char* why_ = "";
  uint8_t seen_[32] = {};
  bool notTrusted_ = false, used_ = false;
  int back_ = -1;
  mbedtls_ssl_context ssl_;
  mbedtls_ssl_config cfg_;
  mbedtls_ctr_drbg_context rng_;
  mbedtls_entropy_context ent_;
  mbedtls_x509_crt roots_;
};

struct Reply {
  int code = 0;
  std::string body;
  uint32_t retryAfter = 0;  // seconds: from Retry-After or GitHub's limits
};
typedef std::function<bool(const std::function<bool(const std::string&)>&)> Body;  // writes itself through what it's given
// One request on an open connection. len: the body's exact length. cap: the most of the answer to keep (the rest is read and dropped).
bool request(Tls& t, const Address& a, const char* method, const std::string& path, const std::string& headers, const Body& body, size_t len, Reply& r, size_t cap = 16384);

// A plain connection, only for DC-09, whose messages are each encrypted themselves.
class Plain {
 public:
  ~Plain();
  bool connect(const char* host, uint16_t port, uint32_t timeoutMs);
  bool write(const std::string& s);
  bool read(std::string& add, uint32_t waitMs);  // false = gone

 private:
  int fd_ = -1;
};

// The live connection.
bool wsOpen(Tls& t, const Address& a, const char* path, const std::string& bearer, int& code);
bool wsSend(Tls& t, const std::string& s, uint8_t op = 1);
int wsRecv(Tls& t, std::string& s, uint32_t waitMs);  // 1 = a message, 0 = nothing (or a ping, answered), -1 = gone
}  // namespace gw
#endif
