// What the gateway's own parts share (gateway.cpp, gwlink.cpp). Only in builds with a network port.
#pragma once
#ifdef RC_ETH_CS
#include <Arduino.h>
#include <ArduinoJson.h>
#include <Preferences.h>
#include <functional>
#include "sitelog.h"
#include "siteview.h"

namespace gw {
extern SemaphoreHandle_t lock_;  // the log, the view and the destinations: shared by the main loop, the page and the senders
struct Lock {
  Lock() { xSemaphoreTakeRecursive(lock_, portMAX_DELAY); }
  ~Lock() { xSemaphoreGiveRecursive(lock_); }
};
extern ratcomms::SiteLog siteLog;
extern ratcomms::SiteView view;
extern Preferences gp;
uint32_t utcNow();
bool clockFromNet();
bool online();  // the cable's in and it has an address
bool unhexN(const char* h, uint8_t* out, size_t n);
String hexN(const uint8_t* d, size_t n);

// gwlink.cpp: where the log goes
void linkBegin();
void linkPoll(uint32_t now);
const char* linkCmd(JsonDocument& q, JsonDocument& r);  // "gw_dest"
void linkJson(JsonObject r);
void linkWipe();
}  // namespace gw
#endif
