#include "packet.h"

#include <string.h>

#include "mbedtls/gcm.h"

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
    return 12;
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
  if (m.type == MSG_BLE_OPEN) {
    if (cap < 7) return 0;
    out[0] = m.type;
    put32(out + 1, m.to);
    put16(out + 5, m.age);
    return 7;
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
  if (m.type == MSG_WATCH) {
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
  if (m.type == MSG_BLE_OPEN && len >= 7) {
    m.to = get32(in + 1);
    m.age = get16(in + 5);
    return true;
  }
  if (m.type == MSG_DROP && len >= 13) {
    m.to = get32(in + 1);
    m.outMs = get32(in + 5);
    m.linkMs = get16(in + 9);
    m.eventSeq = get16(in + 11);
    return true;
  }
  if (m.type == MSG_WATCH && len >= 3) {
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
