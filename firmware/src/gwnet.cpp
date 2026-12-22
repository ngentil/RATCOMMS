#include "gwnet.h"

#ifdef RC_ETH_CS
#include <errno.h>
#include <esp_random.h>
#include <lwip/netdb.h>
#include <lwip/sockets.h>
#include <time.h>
#include "gwcore.h"
#include "mbedtls/base64.h"
#include "mbedtls/md.h"
#ifdef RC_ROOTS_H  // only the PC tests change this
#include RC_ROOTS_H
#else
#include "roots.h"
#endif

namespace gw {

bool parseAddress(const String& in, Address& a) {
  String s = in;
  s.trim();
  if (s.startsWith("http://")) return false;
  if (s.startsWith("https://")) s = s.substring(8);
  int e = s.indexOf('/');
  if (e >= 0) s = s.substring(0, e);
  int c = s.lastIndexOf(':');
  long port = 443;
  if (c >= 0) {
    for (int i = c + 1; i < (int)s.length(); i++)
      if (!isdigit((unsigned char)s[i])) return false;
    port = s.substring(c + 1).toInt();
    s = s.substring(0, c);
  }
  if (!s.length() || s.length() > 120 || port < 1 || port > 65535) return false;
  for (char x : s)
    if (!isalnum((unsigned char)x) && x != '.' && x != '-') return false;
  a.host = s;
  a.port = (uint16_t)port;
  return true;
}

static int sendCb(void* c, const unsigned char* d, size_t n) {
  int r = ::send(*(int*)c, d, n, 0);
  if (r >= 0) return r;
  return errno == EAGAIN || errno == EWOULDBLOCK ? MBEDTLS_ERR_SSL_WANT_WRITE : -1;
}
static int recvCb(void* c, unsigned char* d, size_t n) {
  int r = ::recv(*(int*)c, d, n, 0);
  if (r >= 0) return r;
  return errno == EAGAIN || errno == EWOULDBLOCK ? MBEDTLS_ERR_SSL_WANT_READ : -1;
}
static bool waitFd(int fd, bool wr, uint32_t ms) {
  fd_set s;
  FD_ZERO(&s);
  FD_SET(fd, &s);
  struct timeval t = {(long)(ms / 1000), (long)(ms % 1000) * 1000};
  return select(fd + 1, wr ? nullptr : &s, wr ? &s : nullptr, nullptr, &t) > 0;
}

Tls::Tls() {}
void Tls::close() {
  if (fd_ >= 0) {
    if (used_) mbedtls_ssl_close_notify(&ssl_);
    ::close(fd_);
  }
  fd_ = -1;
  back_ = -1;
  if (used_) {
    mbedtls_ssl_free(&ssl_);
    mbedtls_ssl_config_free(&cfg_);
    mbedtls_ctr_drbg_free(&rng_);
    mbedtls_entropy_free(&ent_);
    mbedtls_x509_crt_free(&roots_);
    used_ = false;
  }
}
static int cmpTime(const mbedtls_x509_time& t, const struct tm& n) {
  int a[] = {t.year, t.mon, t.day, t.hour, t.min, t.sec}, b[] = {n.tm_year + 1900, n.tm_mon + 1, n.tm_mday, n.tm_hour, n.tm_min, n.tm_sec};
  for (int i = 0; i < 6; i++)
    if (a[i] != b[i]) return a[i] < b[i] ? -1 : 1;
  return 0;
}
bool Tls::open(const Address& a, const uint8_t* pin, uint32_t timeoutMs) {
  close();
  why_ = "";
  notTrusted_ = false;
  memset(seen_, 0, 32);
  struct addrinfo hint = {}, *ai = nullptr;
  hint.ai_family = AF_INET;
  hint.ai_socktype = SOCK_STREAM;
  if (getaddrinfo(a.host.c_str(), String(a.port).c_str(), &hint, &ai) || !ai) return fail("that address wasn't found");
  fd_ = ::socket(ai->ai_family, SOCK_STREAM, 0);
  if (fd_ < 0) {
    freeaddrinfo(ai);
    return fail("the board is out of connections");
  }
  fcntl(fd_, F_SETFL, fcntl(fd_, F_GETFL, 0) | O_NONBLOCK);
  int rc = ::connect(fd_, ai->ai_addr, ai->ai_addrlen), err = 0;
  freeaddrinfo(ai);
  socklen_t el = sizeof err;
  if (rc && errno != EINPROGRESS) return fail("nothing answers at that address");
  if (rc && (!waitFd(fd_, true, timeoutMs) || getsockopt(fd_, SOL_SOCKET, SO_ERROR, &err, &el) || err)) return fail("nothing answers at that address");
  int one = 1;
  setsockopt(fd_, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);

  mbedtls_ssl_init(&ssl_);
  mbedtls_ssl_config_init(&cfg_);
  mbedtls_ctr_drbg_init(&rng_);
  mbedtls_entropy_init(&ent_);
  mbedtls_x509_crt_init(&roots_);
  used_ = true;
  if (mbedtls_ctr_drbg_seed(&rng_, mbedtls_entropy_func, &ent_, (const unsigned char*)"ratgw", 5) ||
      mbedtls_ssl_config_defaults(&cfg_, MBEDTLS_SSL_IS_CLIENT, MBEDTLS_SSL_TRANSPORT_STREAM, MBEDTLS_SSL_PRESET_DEFAULT))
    return fail("the board couldn't start a secure connection");
  mbedtls_ssl_conf_min_version(&cfg_, MBEDTLS_SSL_MAJOR_VERSION_3, MBEDTLS_SSL_MINOR_VERSION_3);
  mbedtls_ssl_conf_max_version(&cfg_, MBEDTLS_SSL_MAJOR_VERSION_3, MBEDTLS_SSL_MINOR_VERSION_3);  // the board's library stops there
  mbedtls_ssl_conf_rng(&cfg_, mbedtls_ctr_drbg_random, &rng_);
  for (auto& r : ROOTS) mbedtls_x509_crt_parse_der_nocopy(&roots_, r.d, r.n);
  mbedtls_ssl_conf_ca_chain(&cfg_, &roots_, nullptr);
  // The library finishes the handshake either way so we can see the certificate; the check below decides, before anything is sent.
  mbedtls_ssl_conf_authmode(&cfg_, MBEDTLS_SSL_VERIFY_OPTIONAL);
  if (mbedtls_ssl_setup(&ssl_, &cfg_) || mbedtls_ssl_set_hostname(&ssl_, a.host.c_str())) return fail("the board is short of memory");
  mbedtls_ssl_set_bio(&ssl_, &fd_, sendCb, recvCb, nullptr);
  uint32_t t0 = millis();
  while ((rc = mbedtls_ssl_handshake(&ssl_)) != 0) {
    if (rc != MBEDTLS_ERR_SSL_WANT_READ && rc != MBEDTLS_ERR_SSL_WANT_WRITE) return fail("the secure connection didn't start. Is that the right address?");
    if (millis() - t0 > timeoutMs) return fail("the server is too slow to answer");
    waitFd(fd_, rc == MBEDTLS_ERR_SSL_WANT_WRITE, 500);
  }
  const mbedtls_x509_crt* c = mbedtls_ssl_get_peer_cert(&ssl_);
  if (!c || mbedtls_md(mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), c->raw.p, c->raw.len, seen_)) return fail("the server showed no certificate");
  if (pin) {
    uint8_t d = 0;
    for (int i = 0; i < 32; i++) d |= pin[i] ^ seen_[i];
    if (d) return fail("that isn't the server you set up: its fingerprint has changed");
    return true;
  }
  notTrusted_ = mbedtls_ssl_get_verify_result(&ssl_) != 0;
  if (notTrusted_) return fail("the server's certificate isn't one for that address");
  if (!clockFromNet()) return fail("waiting for the time from the internet");  // its dates can't be checked without it
  time_t now = utcNow();
  struct tm g;
  gmtime_r(&now, &g);
  bool dated = cmpTime(c->valid_from, g) <= 0 && cmpTime(c->valid_to, g) >= 0;
  if (!dated) return fail("the server's certificate has expired");
  return true;
}
bool Tls::write(const void* d, size_t n) {
  const uint8_t* p = (const uint8_t*)d;
  uint32_t t0 = millis();
  while (n) {
    if (fd_ < 0) return false;
    int r = mbedtls_ssl_write(&ssl_, p, n);
    if (r > 0) {
      p += r;
      n -= r;
      t0 = millis();
    } else if (r == MBEDTLS_ERR_SSL_WANT_READ || r == MBEDTLS_ERR_SSL_WANT_WRITE) {
      if (millis() - t0 > 15000) return fail("the server stopped answering");
      waitFd(fd_, r == MBEDTLS_ERR_SSL_WANT_WRITE, 200);
    } else {
      return fail("the connection was lost");
    }
  }
  return true;
}
int Tls::read(void* d, size_t n, uint32_t waitMs) {
  uint32_t t0 = millis();
  if (back_ >= 0 && n) {
    *(uint8_t*)d = (uint8_t)back_;
    back_ = -1;
    return 1;
  }
  while (fd_ >= 0) {
    int r = mbedtls_ssl_read(&ssl_, (unsigned char*)d, n);
    if (r > 0) return r;
    if (r != MBEDTLS_ERR_SSL_WANT_READ && r != MBEDTLS_ERR_SSL_WANT_WRITE) {
      fail("the connection was lost");
      return -1;
    }
    uint32_t gone = millis() - t0;
    if (gone >= waitMs) return 0;
    waitFd(fd_, false, waitMs - gone > 200 ? 200 : waitMs - gone);
  }
  return -1;
}
bool Tls::line(std::string& l, size_t cap, uint32_t waitMs) {
  l.clear();
  char c;
  while (l.size() < cap) {
    if (read(&c, 1, waitMs) != 1) return false;
    if (c == '\n') {
      if (!l.empty() && l.back() == '\r') l.pop_back();
      return true;
    }
    l += c;
  }
  return false;
}

static bool takeBody(Tls& t, size_t n, std::string& out, size_t cap) {
  char b[512];
  while (n) {
    int r = t.read(b, n < sizeof b ? n : sizeof b, 15000);
    if (r <= 0) return false;
    if (out.size() < cap) out.append(b, out.size() + r > cap ? cap - out.size() : r);
    n -= r;
  }
  return true;
}
bool request(Tls& t, const Address& a, const char* method, const std::string& path, const std::string& headers, const Body& body, size_t len, Reply& r, size_t cap) {
  r = Reply();
  std::string h = std::string(method) + " " + path + " HTTP/1.1\r\nHost: " + a.host.c_str() + (a.port == 443 ? "" : ":" + std::to_string(a.port)) +
                  "\r\nUser-Agent: RatGW\r\n" + headers;
  if (body) h += "Content-Length: " + std::to_string(len) + "\r\n";
  if (!t.write(h + "\r\n")) return false;
  if (body) {
    size_t sent = 0;
    if (!body([&](const std::string& s) { sent += s.size(); return sent <= len && t.write(s); }) || sent != len) {
      t.close();  // never leave half a request on a connection that's used again
      return false;
    }
  }
  std::string l;
  if (!t.line(l, 512, 30000) || l.size() < 12) return false;
  r.code = atoi(l.c_str() + 9);
  long n = -1;
  bool chunked = false, last = false;
  uint32_t reset = 0;
  bool none = false;
  for (int i = 0; i < 80 && t.line(l, 4096, 15000); i++) {
    if (l.empty()) break;
    size_t c = l.find(':');
    if (c == std::string::npos) continue;
    std::string k = l.substr(0, c), v = l.substr(l.find_first_not_of(' ', c + 1) == std::string::npos ? l.size() : l.find_first_not_of(' ', c + 1));
    if (!strcasecmp(k.c_str(), "content-length")) n = atol(v.c_str());
    if (!strcasecmp(k.c_str(), "transfer-encoding")) chunked = v.find("chunked") != std::string::npos;
    if (!strcasecmp(k.c_str(), "connection")) last = !strcasecmp(v.c_str(), "close");
    if (!strcasecmp(k.c_str(), "retry-after")) r.retryAfter = atol(v.c_str());
    if (!strcasecmp(k.c_str(), "x-ratelimit-remaining")) none = v == "0";
    if (!strcasecmp(k.c_str(), "x-ratelimit-reset")) reset = strtoul(v.c_str(), nullptr, 10);
  }
  uint32_t now = utcNow();
  if (!r.retryAfter && none && reset > now && (r.code == 403 || r.code == 429)) r.retryAfter = reset - now;
  bool ok = true;
  if (r.code == 204 || r.code == 304 || !strcmp(method, "HEAD")) ;
  else if (chunked) {
    for (;;) {
      if (!t.line(l, 64, 15000)) { ok = false; break; }
      size_t k = strtoul(l.c_str(), nullptr, 16);
      if (k && !takeBody(t, k, r.body, cap)) { ok = false; break; }
      if (!t.line(l, 64, 15000)) { ok = false; break; }
      if (!k) break;
    }
  } else if (n >= 0) ok = takeBody(t, n, r.body, cap);
  else last = true;
  if (last || !ok) t.close();
  return ok && r.code >= 100;
}

Plain::~Plain() {
  if (fd_ >= 0) ::close(fd_);
}
bool Plain::connect(const char* host, uint16_t port, uint32_t timeoutMs) {
  struct addrinfo hint = {}, *ai = nullptr;
  hint.ai_family = AF_INET;
  hint.ai_socktype = SOCK_STREAM;
  if (getaddrinfo(host, String(port).c_str(), &hint, &ai) || !ai) return false;
  fd_ = ::socket(ai->ai_family, SOCK_STREAM, 0);
  if (fd_ >= 0) fcntl(fd_, F_SETFL, fcntl(fd_, F_GETFL, 0) | O_NONBLOCK);
  int rc = fd_ < 0 ? -1 : ::connect(fd_, ai->ai_addr, ai->ai_addrlen), err = 0;
  bool going = rc && errno == EINPROGRESS;
  freeaddrinfo(ai);
  socklen_t el = sizeof err;
  if (fd_ < 0 || (rc && !going)) return false;
  return !rc || (waitFd(fd_, true, timeoutMs) && !getsockopt(fd_, SOL_SOCKET, SO_ERROR, &err, &el) && !err);
}
bool Plain::write(const std::string& s) {
  size_t at = 0;
  while (at < s.size()) {
    int r = ::send(fd_, s.data() + at, s.size() - at, 0);
    if (r > 0) at += r;
    else if (errno != EAGAIN || !waitFd(fd_, true, 5000)) return false;
  }
  return true;
}
bool Plain::read(std::string& add, uint32_t waitMs) {
  if (!waitFd(fd_, false, waitMs)) return true;
  char b[256];
  int r = ::recv(fd_, b, sizeof b, 0);
  if (r > 0) add.append(b, r);
  return r > 0 || (r < 0 && errno == EAGAIN);
}

bool wsOpen(Tls& t, const Address& a, const char* path, const std::string& bearer, int& code) {
  uint8_t rnd[16], sha[20];
  char key[32], want[40];
  size_t n;
  code = 0;
  esp_fill_random(rnd, 16);
  mbedtls_base64_encode((unsigned char*)key, sizeof key, &n, rnd, 16);
  key[n] = 0;
  std::string s = std::string(key) + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
  mbedtls_md(mbedtls_md_info_from_type(MBEDTLS_MD_SHA1), (const unsigned char*)s.data(), s.size(), sha);
  mbedtls_base64_encode((unsigned char*)want, sizeof want, &n, sha, 20);
  want[n] = 0;
  if (!t.write(std::string("GET ") + path + " HTTP/1.1\r\nHost: " + a.host.c_str() + ":" + std::to_string(a.port) + "\r\nAuthorization: Bearer " + bearer +
               "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: " + key + "\r\n\r\n"))
    return false;
  std::string l;
  if (!t.line(l, 512, 15000) || l.size() < 12) return false;
  code = atoi(l.c_str() + 9);
  bool ok = false;
  for (int i = 0; i < 60; i++) {
    if (!t.line(l, 2048, 15000)) return false;
    if (l.empty()) break;
    if (!strncasecmp(l.c_str(), "sec-websocket-accept:", 21)) ok = l.find(want) != std::string::npos;
  }
  return code == 101 && ok;
}
bool wsSend(Tls& t, const std::string& s, uint8_t op) {
  std::string f;
  uint8_t mask[4];
  esp_fill_random(mask, 4);
  f += (char)(0x80 | op);
  if (s.size() < 126) f += (char)(0x80 | s.size());
  else if (s.size() < 65536) {
    f += (char)(0x80 | 126);
    f += (char)(s.size() >> 8);
    f += (char)s.size();
  } else {
    return false;
  }
  f.append((const char*)mask, 4);
  size_t at = f.size();
  f += s;
  for (size_t i = 0; i < s.size(); i++) f[at + i] ^= mask[i & 3];
  return t.write(f);
}
static bool all(Tls& t, uint8_t* d, size_t n) {
  size_t got = 0;
  while (got < n) {
    int r = t.read(d + got, n - got, 10000);
    if (r <= 0) return false;
    got += r;
  }
  return true;
}
int wsRecv(Tls& t, std::string& s, uint32_t waitMs) {
  uint8_t h[2], x[2];
  int r = t.read(h, 1, waitMs);
  if (r <= 0) return r;
  if (!all(t, h + 1, 1)) return -1;
  size_t n = h[1] & 127;
  // The server's messages are small and whole: anything else isn't our server.
  if (h[0] & 0x70 || !(h[0] & 0x80) || h[1] & 0x80 || n == 127) return -1;
  if (n == 126) {
    if (!all(t, x, 2)) return -1;
    n = (size_t)x[0] << 8 | x[1];
  }
  if (n > 8192) return -1;
  s.assign(n, 0);
  if (n && !all(t, (uint8_t*)&s[0], n)) return -1;
  uint8_t op = h[0] & 15;
  if (op == 9) return wsSend(t, s, 10) ? 0 : -1;
  if (op == 10) return 0;
  return op == 1 ? 1 : -1;
}

}  // namespace gw
#endif
