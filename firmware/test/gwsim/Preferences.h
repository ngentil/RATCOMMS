#pragma once
#include <map>
#include "Arduino.h"
struct Preferences {  // kept in a file, like flash through a power cut
  std::map<std::string, std::string> m;
  void save();
  void remove(const char* k) { m.erase(k); save(); }
  void clear() { m.clear(); save(); }
  void putString(const char* k, const String& v) { m[k] = v; save(); }
  String getString(const char* k, const char* d) { return m.count(k) ? String(m[k]) : String(d); }
  void putUInt(const char* k, uint32_t v) { m[k] = std::to_string(v); save(); }
  uint32_t getUInt(const char* k, uint32_t d) { return m.count(k) ? strtoul(m[k].c_str(), nullptr, 10) : d; }
  void putUShort(const char* k, uint16_t v) { putUInt(k, v); }
  uint16_t getUShort(const char* k, uint16_t d) { return (uint16_t)getUInt(k, d); }
};
