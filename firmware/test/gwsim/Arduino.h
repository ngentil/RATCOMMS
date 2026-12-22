// Just enough Arduino and FreeRTOS to run the gateway's real sending code (gwnet.cpp, gwlink.cpp) on a PC. See sim.cpp.
#pragma once
#include <ctype.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <mutex>
#include <string>
struct String : std::string {
  using std::string::string;
  String() {}
  String(const std::string& s) : std::string(s) {}
  String(const char* s) : std::string(s ? s : "") {}
  String(int v) : std::string(std::to_string(v)) {}
  String(unsigned v) : std::string(std::to_string(v)) {}
  String(uint16_t v) : std::string(std::to_string(v)) {}
  void trim() {
    while (!empty() && isspace((unsigned char)back())) pop_back();
    while (!empty() && isspace((unsigned char)front())) erase(0, 1);
  }
  void toUpperCase() { for (char& c : *this) c = (char)toupper((unsigned char)c); }
  bool startsWith(const char* p) const { return compare(0, strlen(p), p) == 0; }
  String substring(size_t a) const { return a >= size() ? String() : String(substr(a)); }
  String substring(size_t a, size_t b) const { return a >= size() ? String() : String(substr(a, b - a)); }
  int indexOf(const char* p) const { auto i = find(p); return i == npos ? -1 : (int)i; }
  int indexOf(char p) const { auto i = find(p); return i == npos ? -1 : (int)i; }
  int lastIndexOf(char p) const { auto i = rfind(p); return i == npos ? -1 : (int)i; }
  size_t write(uint8_t c) { push_back((char)c); return 1; }  // for serializeJson
  size_t write(const uint8_t* d, size_t n) { append((const char*)d, n); return n; }
  long toInt() const { return atol(c_str()); }
};
inline String operator+(const String& a, const String& b) { return String(std::string(a) + std::string(b)); }
inline String operator+(const String& a, const char* b) { return String(std::string(a) + b); }
inline String operator+(const char* a, const String& b) { return String(std::string(a) + std::string(b)); }
inline String operator+(const String& a, int b) { return String(std::string(a) + std::to_string(b)); }
uint32_t millis();
typedef std::recursive_mutex* SemaphoreHandle_t;
#define portMAX_DELAY 0
#define pdMS_TO_TICKS(x) (x)
#define pdPASS 1
inline void xSemaphoreTakeRecursive(SemaphoreHandle_t m, int) { m->lock(); }
inline void xSemaphoreGiveRecursive(SemaphoreHandle_t m) { m->unlock(); }
void vTaskDelay(uint32_t ms);
inline void vTaskDelete(void*) {}
int xTaskCreatePinnedToCore(void (*f)(void*), const char*, int, void* p, int, void*, int);
