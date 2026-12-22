// SIA DC-09 alarm messages (item 53 round B, 0.44.0): Contact ID (ADM-CID) over TCP, always AES. Optional: only alarm events with a code go
// this way. Plain C++ and mbedTLS (no Arduino), so it runs in the PC tests.
#pragma once
#include <stddef.h>
#include <stdint.h>
#include <string>

namespace ratcomms {

struct DcEvent {
  bool test = false;     // the regular "still here" message (NULL)
  uint16_t code = 0;     // Contact ID event, e.g. 130 = burglary
  uint16_t zone = 0;     // 0 to 999
  bool on = true;        // on = new event, off = restored
};
// key: 16, 24 or 32 bytes. pad: 16 random bytes. "" when it can't be made (a bad account, code or key).
std::string dcMessage(const std::string& account, const uint8_t* key, size_t keyLen, uint16_t seq, const DcEvent& e, uint32_t utc, const uint8_t pad[16]);
enum DcReply { DC_WAIT, DC_ACK, DC_NAK, DC_REFUSED, DC_WRONG };  // wait: not all here yet
DcReply dcReply(const std::string& got, const std::string& account, const uint8_t* key, size_t keyLen, uint16_t seq);
uint16_t dcCrc(const uint8_t* d, size_t n);
bool dcAccountOk(const std::string& a);  // 3 to 16 hex digits
inline uint16_t dcNext(uint16_t s) { return s >= 9999 ? 1 : s + 1; }

}  // namespace ratcomms
