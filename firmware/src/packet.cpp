#include "packet.h"

#include <string.h>

#include "mbedtls/gcm.h"
#include "mbedtls/md.h"

namespace ratcomms {

static void writeHeader(const Header& h, uint8_t* p, uint8_t version = VERSION) {
  p[0] = MAGIC0;
  p[1] = MAGIC1;
  p[2] = version;
  memcpy(p + 3, h.group, 4);
  p[7] = (uint8_t)(h.sender >> 24);
  p[8] = (uint8_t)(h.sender >> 16);
  p[9] = (uint8_t)(h.sender >> 8);
  p[10] = (uint8_t)(h.sender);
  for (int i = 0; i < 8; i++) p[11 + i] = (uint8_t)(h.counter >> (8 * i));
}

static void makeNonce(const uint8_t* header, uint8_t nonce[12]) {
  memcpy(nonce, header + 7, 12);  // sender (4) + counter (8)
}

bool peekHeader(const uint8_t* f, size_t len, Header& h) {
  if (len < HEADER_LEN || f[0] != MAGIC0 || f[1] != MAGIC1) return false;
  if (f[2] == VERSION) {
    if (len < HEADER_LEN + TAG_LEN) return false;
  } else if (f[2] == VERSION_PAIR) {
    if (len < HEADER_LEN + SECTION_OVERHEAD) return false;
  } else if (f[2] != VERSION_PLAIN) {
    return false;
  }
  memcpy(h.group, f + 3, 4);
  h.sender = ((uint32_t)f[7] << 24) | ((uint32_t)f[8] << 16) | ((uint32_t)f[9] << 8) | f[10];
  h.counter = 0;
  for (int i = 0; i < 8; i++) h.counter |= (uint64_t)f[11 + i] << (8 * i);
  return true;
}

size_t seal(const uint8_t key[32], const Header& h, const uint8_t* pt, size_t ptLen,
            uint8_t* out, size_t outCap) {
  if (ptLen > MAX_PAYLOAD) return 0;
  size_t total = HEADER_LEN + ptLen + TAG_LEN;
  if (outCap < total) return 0;
  writeHeader(h, out);
  uint8_t nonce[12];
  makeNonce(out, nonce);
  mbedtls_gcm_context ctx;
  mbedtls_gcm_init(&ctx);
  int rc = mbedtls_gcm_setkey(&ctx, MBEDTLS_CIPHER_ID_AES, key, 256);
  if (rc == 0) {
    rc = mbedtls_gcm_crypt_and_tag(&ctx, MBEDTLS_GCM_ENCRYPT, ptLen, nonce, sizeof nonce, out,
                                   HEADER_LEN, pt, out + HEADER_LEN, TAG_LEN,
                                   out + HEADER_LEN + ptLen);
  }
  mbedtls_gcm_free(&ctx);
  return rc == 0 ? total : 0;
}

size_t sealPlain(const Header& h, const uint8_t* pt, size_t ptLen, uint8_t* out, size_t outCap) {
  if (ptLen > MAX_PAYLOAD) return 0;
  size_t total = HEADER_LEN + ptLen;
  if (outCap < total) return 0;
  writeHeader(h, out, VERSION_PLAIN);
  memcpy(out + HEADER_LEN, pt, ptLen);
  return total;
}

int openPlain(const uint8_t group[4], const uint8_t* f, size_t len, Header& h, uint8_t* pt,
              size_t ptCap) {
  if (!peekHeader(f, len, h) || f[2] != VERSION_PLAIN) return -1;
  if (memcmp(h.group, group, 4) != 0) return -1;
  size_t n = len - HEADER_LEN;
  if (n > ptCap) return -1;
  memcpy(pt, f + HEADER_LEN, n);
  return (int)n;
}

int open(const uint8_t key[32], const uint8_t group[4], const uint8_t* f, size_t len, Header& h,
         uint8_t* pt, size_t ptCap) {
  if (!peekHeader(f, len, h) || f[2] != VERSION) return -1;
  if (memcmp(h.group, group, 4) != 0) return -1;
  size_t ctLen = len - HEADER_LEN - TAG_LEN;
  if (ctLen > ptCap) return -1;
  uint8_t nonce[12];
  makeNonce(f, nonce);
  mbedtls_gcm_context ctx;
  mbedtls_gcm_init(&ctx);
  int rc = mbedtls_gcm_setkey(&ctx, MBEDTLS_CIPHER_ID_AES, key, 256);
  if (rc == 0) {
    rc = mbedtls_gcm_auth_decrypt(&ctx, ctLen, nonce, sizeof nonce, f, HEADER_LEN,
                                  f + HEADER_LEN + ctLen, TAG_LEN, f + HEADER_LEN, pt);
  }
  mbedtls_gcm_free(&ctx);
  return rc == 0 ? (int)ctLen : -1;
}

int pairFits(size_t ptLen) {
  if (ptLen > MAX_PAYLOAD || ptLen > 255) return 0;
  return (int)((MAX_FRAME - HEADER_LEN) / (SECTION_OVERHEAD + ptLen));
}

static int gcm(bool enc, const uint8_t key[32], const uint8_t nonce[12], const uint8_t* aad, size_t aadLen,
               const uint8_t* in, size_t n, uint8_t* out, uint8_t* tag) {
  mbedtls_gcm_context ctx;
  mbedtls_gcm_init(&ctx);
  int rc = mbedtls_gcm_setkey(&ctx, MBEDTLS_CIPHER_ID_AES, key, 256);
  if (rc == 0) {
    rc = enc ? mbedtls_gcm_crypt_and_tag(&ctx, MBEDTLS_GCM_ENCRYPT, n, nonce, 12, aad, aadLen, in, out, TAG_LEN, tag)
             : mbedtls_gcm_auth_decrypt(&ctx, n, nonce, 12, aad, aadLen, tag, TAG_LEN, in, out);
  }
  mbedtls_gcm_free(&ctx);
  return rc;
}

size_t sealPair(const Header& h, const uint32_t* to, const uint8_t (*keys)[32], int n, const uint8_t* pt,
                size_t ptLen, uint8_t* out, size_t outCap) {
  if (n <= 0 || n > pairFits(ptLen)) return 0;
  size_t total = HEADER_LEN + (size_t)n * (SECTION_OVERHEAD + ptLen);
  if (outCap < total) return 0;
  writeHeader(h, out, VERSION_PAIR);
  uint8_t nonce[12];
  makeNonce(out, nonce);
  uint8_t aad[HEADER_LEN + 4];
  memcpy(aad, out, HEADER_LEN);
  uint8_t* p = out + HEADER_LEN;
  for (int i = 0; i < n; i++) {
    p[0] = (uint8_t)(to[i] >> 24);
    p[1] = (uint8_t)(to[i] >> 16);
    p[2] = (uint8_t)(to[i] >> 8);
    p[3] = (uint8_t)to[i];
    p[4] = (uint8_t)ptLen;
    memcpy(aad + HEADER_LEN, p, 4);
    if (gcm(true, keys[i], nonce, aad, sizeof aad, pt, ptLen, p + 5, p + 5 + ptLen) != 0) return 0;
    p += SECTION_OVERHEAD + ptLen;
  }
  return total;
}

int openPair(const uint8_t group[4], uint32_t me, PairKeyFn keyFor, void* ctx, const uint8_t* f, size_t len,
             Header& h, uint8_t* pt, size_t ptCap) {
  if (!peekHeader(f, len, h) || f[2] != VERSION_PAIR) return -1;
  if (memcmp(h.group, group, 4) != 0) return -1;
  size_t at = HEADER_LEN;
  while (at + SECTION_OVERHEAD <= len) {
    const uint8_t* p = f + at;
    uint32_t to = ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) | ((uint32_t)p[2] << 8) | p[3];
    size_t n = p[4];
    if (at + SECTION_OVERHEAD + n > len) return -1;
    if (to == me) {
      if (n > ptCap) return -1;
      uint8_t key[32];
      if (!keyFor || !keyFor(h.sender, key, ctx)) return -1;
      uint8_t nonce[12];
      makeNonce(f, nonce);
      uint8_t aad[HEADER_LEN + 4];
      memcpy(aad, f, HEADER_LEN);
      memcpy(aad + HEADER_LEN, p, 4);
      int rc = gcm(false, key, nonce, aad, sizeof aad, p + 5, n, pt, (uint8_t*)(p + 5 + n));
      memset(key, 0, sizeof key);
      return rc == 0 ? (int)n : -1;
    }
    at += SECTION_OVERHEAD + n;
  }
  return -1;
}

void derivePairKey(const uint8_t master[32], const uint8_t group[4], uint32_t node, uint8_t out[32]) {
  static const char LABEL[] = "ratcomms pair v1";
  uint8_t msg[sizeof LABEL - 1 + 8];
  memcpy(msg, LABEL, sizeof LABEL - 1);
  memcpy(msg + sizeof LABEL - 1, group, 4);
  uint8_t* q = msg + sizeof LABEL - 1 + 4;
  q[0] = (uint8_t)(node >> 24);
  q[1] = (uint8_t)(node >> 16);
  q[2] = (uint8_t)(node >> 8);
  q[3] = (uint8_t)node;
  mbedtls_md_hmac(mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), master, 32, msg, sizeof msg, out);
}

int ReplayGuard::find(uint32_t sender) const {
  for (int i = 0; i < MAX_SENDERS; i++)
    if (entries_[i].used && entries_[i].sender == sender) return i;
  return -1;
}

uint64_t ReplayGuard::last(uint32_t sender) const {
  int i = find(sender);
  return i < 0 ? 0 : entries_[i].counter;
}

void ReplayGuard::seed(uint32_t sender, uint64_t counter) {
  int i = find(sender);
  if (i < 0) {
    for (i = 0; i < MAX_SENDERS && entries_[i].used; i++) {
    }
    if (i == MAX_SENDERS) return;  // full: unknown senders start from 0
    entries_[i].used = true;
    entries_[i].sender = sender;
    entries_[i].counter = counter;
  } else if (counter > entries_[i].counter) {
    entries_[i].counter = counter;
  }
}

bool ReplayGuard::accept(uint32_t sender, uint64_t counter) {
  int i = find(sender);
  if (i >= 0) {
    if (counter <= entries_[i].counter) return false;
    entries_[i].counter = counter;
    return true;
  }
  if (counter == 0) return false;
  for (i = 0; i < MAX_SENDERS && entries_[i].used; i++) {
  }
  if (i == MAX_SENDERS) return false;  // too many senders: refuse rather than forget one
  entries_[i] = {sender, counter, true};
  return true;
}

void ReplayGuard::drop(uint32_t sender) {
  int i = find(sender);
  if (i >= 0) entries_[i] = Entry();
}

bool ReplayGuard::full() const {
  for (const Entry& e : entries_)
    if (!e.used) return false;
  return true;
}

static void put16(uint8_t* p, uint16_t v) {
  p[0] = (uint8_t)v;
  p[1] = (uint8_t)(v >> 8);
}
static uint16_t get16(const uint8_t* p) { return (uint16_t)(p[0] | (p[1] << 8)); }
static void put32(uint8_t* p, uint32_t v) {
  for (int i = 0; i < 4; i++) p[i] = (uint8_t)(v >> (8 * i));
}
static uint32_t get32(const uint8_t* p) {
  return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

size_t encodeMessage(const Message& m, uint8_t* out, size_t cap) {
  if (m.type == MSG_HEARTBEAT) {
    if (cap < 7) return 0;
    out[0] = m.type;
    put16(out + 1, m.inputs);
    for (int i = 0; i < 4; i++) out[3 + i] = (uint8_t)(m.uptime >> (8 * i));
    if (!m.ext) return 7;
    if (cap < 12) return 0;
    put16(out + 7, m.bleLeft);
    out[9] = m.flags;
    put16(out + 10, m.linkMs);
    if (!m.flags2) return 12;
    if (cap < 13) return 0;
    out[12] = m.flags2;
    if (!m.start && !m.flags3) return 13;
    if (cap < 14) return 0;
    out[13] = m.start;
    if (!m.flags3) return 14;
    if (cap < 17) return 0;
    out[14] = m.flags3;
    put16(out + 15, m.outputs);
    return 17;
  }
  if (m.type == MSG_VALUE) {
    if (m.nVal > MAX_VALUES || cap < 2u + 5u * m.nVal) return 0;
    out[0] = m.type;
    out[1] = m.nVal;
    for (int i = 0; i < m.nVal; i++) {
      out[2 + 5 * i] = m.valCh[i];
      put32(out + 3 + 5 * i, (uint32_t)m.val[i]);
    }
    return 2 + 5 * m.nVal;
  }
  if (m.type == MSG_TIME) {
    if (cap < 11) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put32(out + 5, m.local);
    put16(out + 9, m.age);
    return 11;
  }
  if (m.type == MSG_EVENT) {
    if (cap < 7) return 0;
    out[0] = m.type;
    put16(out + 1, m.eventSeq);
    out[3] = m.channel;
    out[4] = m.value;
    put16(out + 5, m.inputs);
    if (!m.flags && !m.age) return 7;  // same as older firmware sends
    if (cap < 10) return 0;
    out[7] = m.flags;
    put16(out + 8, m.age);
    return 10;
  }
  if (m.type == MSG_BLINK) {
    if (cap < 7) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.age);
    if (!m.eventSeq && !m.hasRgb) return 7;
    if (cap < 9) return 0;
    put16(out + 7, m.eventSeq);
    if (!m.hasRgb) return 9;
    if (cap < 12) return 0;
    memcpy(out + 9, m.rgb, 3);
    return 12;
  }
  if (m.type == MSG_RESTART) {
    if (cap < 7) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    return 7;
  }
  if (m.type == MSG_RADIO) {
    if (cap < 11) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    out[7] = m.channel;
    out[8] = m.value;
    put16(out + 9, m.age);
    if (!m.loraKhz && !m.loraSf && !m.loraDbm) return 11;  // same as before item 32
    if (cap < 17) return 0;
    put32(out + 11, m.loraKhz);
    out[15] = m.loraSf;
    out[16] = (uint8_t)m.loraDbm;
    return 17;
  }
  if (m.type == MSG_OTA) {
    size_t n = m.otaStep == OTA_BEGIN ? 12 + 4 + 32 : m.otaStep == OTA_DATA ? 12 + 1 + (size_t)m.otaN : 12;
    if (m.otaN > OTA_PIECE || cap < n) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    out[7] = m.otaStep;
    put32(out + 8, m.otaOff);
    if (m.otaStep == OTA_BEGIN) {
      put32(out + 12, m.otaSize);
      memcpy(out + 16, m.hash, 32);
    } else if (m.otaStep == OTA_DATA) {
      out[12] = m.otaN;
      memcpy(out + 13, m.otaData, m.otaN);
    }
    return n;
  }
  if (m.type == MSG_PIPE) {
    bool data = m.otaStep == PIPE_ASK || m.otaStep == PIPE_ANSWER;
    size_t n = data ? 13 + (size_t)m.otaN : 12;
    if (m.otaN > OTA_PIECE || m.otaSize > 65535 || m.otaOff > 65535 || cap < n) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    out[7] = m.otaStep;
    put16(out + 8, (uint16_t)m.otaSize);
    put16(out + 10, (uint16_t)m.otaOff);
    if (data) {
      out[12] = m.otaN;
      memcpy(out + 13, m.otaData, m.otaN);
    }
    return n;
  }
  if (m.type == MSG_CHSCAN) {  // value 2 = CH_RESULT
    if (cap < (m.value == 2 ? 34u : 8u)) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    out[7] = m.value;
    if (m.value != 2) return 8;
    memcpy(out + 8, m.chBusy, 13);
    memcpy(out + 21, m.chNets, 13);
    return 34;
  }
  if (m.type == MSG_WIRE) {
    if (cap < 8) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    out[7] = m.value;
    return 8;
  }
  if (m.type == MSG_GW_ACK) {
    if (cap < 9) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    out[7] = m.channel;
    out[8] = m.value;
    return 9;
  }
  if (m.type == MSG_BLE_POWER) {
    if (cap < 7) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    out[5] = m.flags;
    out[6] = m.value;
    return 7;
  }
  if (m.type == MSG_CTL) {
    if (cap < 14) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    out[7] = m.flags;
    put32(out + 8, m.node);
    out[12] = m.channel;
    out[13] = m.value;
    return 14;
  }
  if (m.type == MSG_SITE) {
    if (m.otaN > OTA_PIECE || cap < 7u + m.otaN) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    out[5] = m.value;
    out[6] = m.otaN;
    memcpy(out + 7, m.otaData, m.otaN);
    return 7u + m.otaN;
  }
  if (m.type == MSG_OTA_ACK) {
    if (cap < 12) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    out[7] = m.value;
    put32(out + 8, m.otaOff);
    return 12;
  }
  if (m.type == MSG_BTPAUSE) {
    if (cap < 9) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    put16(out + 7, m.age);
    return 9;
  }
  if (m.type == MSG_RADIO_OFF) {
    if (cap < 12) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    out[7] = m.value;
    put32(out + 8, m.secs);
    return 12;
  }
  if (m.type == MSG_BLE_OPEN) {
    if (cap < 7) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.age);
    if (!m.minutes) return 7;
    if (cap < 9) return 0;
    put16(out + 7, m.minutes);
    return 9;
  }
  if (m.type == MSG_DROP) {
    if (cap < 13) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put32(out + 5, m.outMs);
    put16(out + 9, m.linkMs);
    put16(out + 11, m.eventSeq);
    return 13;
  }
  if (m.type == MSG_WATCH || m.type == MSG_AWAY) {
    if (cap < 3) return 0;
    out[0] = m.type;
    put16(out + 1, m.age);
    return 3;
  }
  if (m.type == MSG_RANGE) {
    if (cap < 16) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    out[7] = m.value;
    out[8] = m.channel;
    out[9] = (uint8_t)(m.age > 255 ? 255 : m.age);
    for (int i = 0; i < 6; i++) out[10 + i] = m.mac[i];
    return 16;
  }
  if (m.type == MSG_SEQ) {
    if (cap < 54) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    out[5] = m.value;
    memcpy(out + 6, m.salt, 16);
    memcpy(out + 22, m.hash, 32);
    return 54;
  }
  if (m.type == MSG_HEALTH) {
    if (cap < 14) return 0;
    out[0] = m.type;
    out[1] = (uint8_t)m.temp;
    put16(out + 2, m.heapKb);
    put16(out + 4, m.heapMinKb);
    out[6] = m.value;
    put16(out + 7, m.boots);
    out[9] = m.flags;
    put16(out + 10, m.outputs);
    put16(out + 12, m.fw);
    return 14;
  }
  if (m.type == MSG_ACK) {
    if (cap < 13) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.eventSeq);
    out[7] = m.channel;
    out[8] = m.value;
    put16(out + 9, m.outputs);
    out[11] = (uint8_t)m.rssi;
    out[12] = m.via;
    return 13;
  }
  if (m.type == MSG_HELLO) {
    if (cap < 5) return 0;
    out[0] = m.type;
    put32(out + 1, m.nonce);
    return 5;
  }
  if (m.type == MSG_HELLO_REPLY) {
    if (cap < 9) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put32(out + 5, m.nonce);
    return 9;
  }
  return 0;
}

bool decodeMessage(const uint8_t* in, size_t len, Message& m) {
  if (len < 1) return false;
  m = Message();
  m.type = in[0];
  if (m.type == MSG_HEARTBEAT && len >= 7) {
    m.inputs = get16(in + 1);
    for (int i = 0; i < 4; i++) m.uptime |= (uint32_t)in[3 + i] << (8 * i);
    if (len >= 12) {
      m.ext = true;
      m.bleLeft = get16(in + 7);
      m.flags = in[9];
      m.linkMs = get16(in + 10);
    }
    if (len >= 13) m.flags2 = in[12];
    if (len >= 14) m.start = in[13];
    if (len >= 17) {
      m.flags3 = in[14];
      m.outputs = get16(in + 15);
    }
    return true;
  }
  if (m.type == MSG_VALUE && len >= 2) {
    m.nVal = in[1];
    if (m.nVal > MAX_VALUES || len < 2u + 5u * m.nVal) return false;
    for (int i = 0; i < m.nVal; i++) {
      m.valCh[i] = in[2 + 5 * i];
      m.val[i] = (int32_t)get32(in + 3 + 5 * i);
    }
    return true;
  }
  if (m.type == MSG_TIME && len >= 11) {
    m.to = get32(in + 1);
    m.local = get32(in + 5);
    m.age = get16(in + 9);
    return true;
  }
  if (m.type == MSG_EVENT && len >= 7) {
    m.eventSeq = get16(in + 1);
    m.channel = in[3];
    m.value = in[4];
    m.inputs = get16(in + 5);
    if (len >= 10) {
      m.flags = in[7];
      m.age = get16(in + 8);
    }
    return true;
  }
  if (m.type == MSG_BLINK && len >= 7) {
    m.to = get32(in + 1);
    m.age = get16(in + 5);
    if (len >= 9) m.eventSeq = get16(in + 7);
    if (len >= 12) { m.hasRgb = true; memcpy(m.rgb, in + 9, 3); }
    return true;
  }
  if (m.type == MSG_RESTART && len >= 7) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    return true;
  }
  if (m.type == MSG_RADIO && len >= 11) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    m.channel = in[7];
    m.value = in[8];
    m.age = get16(in + 9);
    if (len >= 17) {
      m.loraKhz = get32(in + 11);
      m.loraSf = in[15];
      m.loraDbm = (int8_t)in[16];
    }
    return true;
  }
  if (m.type == MSG_OTA && len >= 12) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    m.otaStep = in[7];
    m.otaOff = get32(in + 8);
    if (m.otaStep == OTA_BEGIN) {
      if (len < 48) return false;
      m.otaSize = get32(in + 12);
      memcpy(m.hash, in + 16, 32);
    } else if (m.otaStep == OTA_DATA) {
      if (len < 13 || in[12] > OTA_PIECE || len < 13u + in[12]) return false;
      m.otaN = in[12];
      memcpy(m.otaData, in + 13, m.otaN);
    }
    return true;
  }
  if (m.type == MSG_PIPE && len >= 12) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    m.otaStep = in[7];
    m.otaSize = get16(in + 8);
    m.otaOff = get16(in + 10);
    if (m.otaStep > PIPE_NO) return false;
    if (m.otaStep == PIPE_ASK || m.otaStep == PIPE_ANSWER) {
      if (len < 13 || in[12] > OTA_PIECE || len < 13u + in[12]) return false;
      m.otaN = in[12];
      memcpy(m.otaData, in + 13, m.otaN);
    }
    return true;
  }
  if (m.type == MSG_CHSCAN && len >= 8) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    m.value = in[7];
    if (m.value > 5) return false;
    if (m.value != 2) return true;
    if (len < 34) return false;
    memcpy(m.chBusy, in + 8, 13);
    memcpy(m.chNets, in + 21, 13);
    return true;
  }
  if (m.type == MSG_WIRE && len >= 8) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    m.value = in[7];
    return m.value <= WIRE_HEARD;
  }
  if (m.type == MSG_GW_ACK && len >= 9) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    m.channel = in[7];
    m.value = in[8];
    return true;
  }
  if (m.type == MSG_BLE_POWER && len >= 7) {
    m.to = get32(in + 1);
    m.flags = in[5];
    m.value = in[6];
    return m.flags <= PWR_ANSWER && m.value <= BLE_PWR_HIGH;
  }
  if (m.type == MSG_CTL && len >= 14) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    m.flags = in[7];
    m.node = get32(in + 8);
    m.channel = in[12];
    m.value = in[13];
    return m.flags <= CTL_ANSWER;
  }
  if (m.type == MSG_SITE && len >= 7) {
    if (in[6] > OTA_PIECE || len < 7u + in[6]) return false;
    m.to = get32(in + 1);
    m.value = in[5];
    m.otaN = in[6];
    memcpy(m.otaData, in + 7, m.otaN);
    return true;
  }
  if (m.type == MSG_OTA_ACK && len >= 12) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    m.value = in[7];
    m.otaOff = get32(in + 8);
    return true;
  }
  if (m.type == MSG_BTPAUSE && len >= 9) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    m.age = get16(in + 7);
    return true;
  }
  if (m.type == MSG_RADIO_OFF && len >= 12) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    m.value = in[7];
    m.secs = get32(in + 8);
    return true;
  }
  if (m.type == MSG_BLE_OPEN && len >= 7) {
    m.to = get32(in + 1);
    m.age = get16(in + 5);
    if (len >= 9) m.minutes = get16(in + 7);
    return true;
  }
  if (m.type == MSG_DROP && len >= 13) {
    m.to = get32(in + 1);
    m.outMs = get32(in + 5);
    m.linkMs = get16(in + 9);
    m.eventSeq = get16(in + 11);
    return true;
  }
  if ((m.type == MSG_WATCH || m.type == MSG_AWAY) && len >= 3) {
    m.age = get16(in + 1);
    return true;
  }
  if (m.type == MSG_RANGE && len >= 16) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    m.value = in[7];
    m.channel = in[8];
    m.age = in[9];
    for (int i = 0; i < 6; i++) m.mac[i] = in[10 + i];
    return true;
  }
  if (m.type == MSG_SEQ && len >= 54) {
    m.to = get32(in + 1);
    m.value = in[5];
    memcpy(m.salt, in + 6, 16);
    memcpy(m.hash, in + 22, 32);
    return true;
  }
  if (m.type == MSG_HEALTH && len >= 14) {
    m.temp = (int8_t)in[1];
    m.heapKb = get16(in + 2);
    m.heapMinKb = get16(in + 4);
    m.value = in[6];
    m.boots = get16(in + 7);
    m.flags = in[9];
    m.outputs = get16(in + 10);
    m.fw = get16(in + 12);
    return true;
  }
  if (m.type == MSG_ACK && len >= 11) {
    m.to = get32(in + 1);
    m.eventSeq = get16(in + 5);
    m.channel = in[7];
    m.value = in[8];
    m.outputs = get16(in + 9);
    if (len >= 13) {
      m.rssi = (int8_t)in[11];
      m.via = in[12];
    }
    return true;
  }
  if (m.type == MSG_HELLO && len >= 5) {
    m.nonce = get32(in + 1);
    return true;
  }
  if (m.type == MSG_HELLO_REPLY && len >= 9) {
    m.to = get32(in + 1);
    m.nonce = get32(in + 5);
    return true;
  }
  return false;
}

}  // namespace ratcomms
