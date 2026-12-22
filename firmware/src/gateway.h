// The gateway role (RatGW, item 53, 0.43.0): a board with a network port that writes down what its site does, shows it on a
// read-only page, and keeps 90 days of it. It has no inputs or outputs of its own.
// Only in builds with a network port (RC_ETH_CS). Everywhere else these do nothing, and the role is refused.
#pragma once
#include <ArduinoJson.h>
#include "packet.h"
#include "siteview.h"

bool gwCan();  // this build has a network port
// localClock: local seconds since 2020 from the group's clock, 0 = not known. Used until the internet gives the time.
void gwBegin(uint32_t node, uint8_t startWhy, bool (*mount)(), uint32_t (*localClock)());
void gwPoll(uint32_t now);
void gwOnBeat(uint32_t from, const ratcomms::Message& m, uint32_t now);
void gwOnEvent(uint32_t from, const ratcomms::Message& m, uint32_t now);
void gwOnSite(uint32_t from, const ratcomms::Message& m, uint32_t now);
void gwOnHealth(uint32_t from, const ratcomms::Message& m, uint32_t now);
void gwOnValues(uint32_t from, const ratcomms::Message& m, uint32_t now);
void gwOnLeft(uint32_t node);
// The app's commands ("gw", "gw_names", "gw_page"...). Returns what's wrong, or nullptr.
const char* gwCmd(JsonDocument& q, JsonDocument& r);
void gwWipe();
// Switching an output for an AI (item 57): what to send its TX now, if anything, and the TX's answer.
bool gwCtlOut(ratcomms::Message& m, uint32_t now);
void gwOnCtl(uint32_t from, const ratcomms::Message& m, uint32_t now);
