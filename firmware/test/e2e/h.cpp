#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>
#include <map>
#include <fstream>
#include <sstream>
#define ARDUINOJSON_ENABLE_STD_STRING 1
#include "aj/src/ArduinoJson.h"
#define RC_LORA_NSS 1
#include "router.h"
#include "combo.h"
struct String:std::string{using std::string::string;String(){}String(const std::string&s):std::string(s){}String(const char*s):std::string(s?s:""){}String(int v):std::string(std::to_string(v)){}String(char c):std::string(1,c){}
 String substring(int a,int b)const{return String(substr(a,b-a));}int indexOf(const String&x)const{auto p=find(x);return p==npos?-1:(int)p;}int toInt()const{return atoi(c_str());}
 String& operator+=(char c){push_back(c);return*this;}String& operator+=(const String&o){append(o);return*this;}};
static String operator+(const String&a,const String&b){return String(std::string(a)+std::string(b));}
static String operator+(const String&a,const char*b){return String(std::string(a)+b);}
static String operator+(const char*a,const String&b){return String(std::string(a)+std::string(b));}
static String operator+(const String&a,int b){return String(std::string(a)+std::to_string(b));}
#include "fw.inc"
#include "boards.inc"
static int bad=0;
#define CHECK(c) do{if(!(c)){printf("FAIL %s line %d: %s\n",lab.c_str(),__LINE__,#c);bad++;}}while(0)
static std::string lab;
static bool load(const std::string&board,const std::string&js){for(auto&b:BD)if(board==b.id){FORB=b.forb;EXP.clear();std::stringstream ss(b.exp);std::string x;while(getline(ss,x,','))EXP.push_back(atoi(x.substr(x.find(':')+1).c_str()));}
 JsonDocument d;if(deserializeJson(d,js)){printf("json!\n");bad++;return false;}static Config n;n=Config();String e=configFromJson(d.as<JsonObjectConst>(),n);if(e.length()){printf("REJECTED %s: %s\n",lab.c_str(),e.c_str());bad++;return false;}cfg=n;
 // what the board stores and reads back after a restart must mean the same
 JsonDocument o;configToJson(o.to<JsonObject>(),true);std::string a;serializeJson(o,a);static Config m;m=Config();e=configFromJson(o.as<JsonObjectConst>(),m);if(e.length()){printf("RELOAD %s: %s\n",lab.c_str(),e.c_str());bad++;}
 cfg=m;JsonDocument o2;configToJson(o2.to<JsonObject>(),true);std::string b;serializeJson(o2,b);if(a!=b){printf("DIFF %s\n",lab.c_str());bad++;}if(a.size()>15000)printf("BIG %s %zu\n",lab.c_str(),a.size());applyRouter();return true;}
int main(){std::ifstream f("configs.tsv");std::string line;std::map<std::string,std::string>S;int n=0;size_t big=0;
 while(getline(f,line)){auto p=line.find('\t'),q=line.find('\t',p+1);lab=line.substr(0,p)+" "+line.substr(p+1,q-p-1);std::string js=line.substr(q+1),bd=lab.substr(0,lab.find(' '));S[lab]=js;if(bd=="S")bd="esp32s3-n16r8";load(bd,js);n++;big=std::max(big,js.size());}
 printf("%d configs, biggest %zu bytes\n",n,big);
 const uint32_t TX=1;uint32_t t=1000;uint16_t mask=0,seq=0;auto&r=router;
 auto adv=[&](uint32_t ms,bool link=true){for(uint32_t e=t+ms;t<e;t+=50){if(link&&t%200<50)r.onHeartbeat(TX,mask,t);r.tick(t);}r.tick(t);};
 auto set=[&](int ch,bool on){if(on)mask|=1<<(ch-1);else mask&=~(1<<(ch-1));r.onEvent(TX,++seq,ch,on,mask,t);r.tick(t);};
 auto tap=[&](int ch){set(ch,true);adv(100);set(ch,false);adv(50);};
 auto out=[&](const char*nm){for(int i=0;i<cfg.nOut;i++)if(cfg.out[i].name==nm)return r.output(cfg.out[i].ch);printf("no output %s\n",nm);bad++;return false;};
 auto pin=[&](const char*nm){for(int i=0;i<cfg.nOut;i++)if(cfg.out[i].name==nm)return outLevel(cfg.out[i],r.output(cfg.out[i].ch));return false;};
 // channels: 1 horn 2 left 3 right 4 head 5 high 6 brake 7 reverse 8 start 9 light bar
 lab="car";load("esp32s3-n16r8",S["S car RX"]);adv(500);
 set(1,true);adv(300);CHECK(out("Horn"));set(1,false);CHECK(!out("Horn"));
 tap(9);adv(6000);CHECK(out("Light bar"));tap(9);CHECK(!out("Light bar"));
 auto blinks=[&](const char*nm){int c=0;bool l=false;for(int i=0;i<60;i++){bool o=out(nm);c+=o&&!l;l=o;adv(50);}return c;};
 tap(2);CHECK(blinks("Left indicators")>=4);CHECK(blinks("Right indicators")==0);tap(3);CHECK(blinks("Left indicators")==0);CHECK(blinks("Right indicators")>=4);adv(21000);CHECK(blinks("Right indicators")==0);
 set(4,true);set(8,true);set(6,true);adv(3000);CHECK(out("Headlight")&&out("Starter relay")&&out("Brake light"));
 adv(500,false);CHECK(out("Starter relay"));adv(350,false);CHECK(!out("Starter relay")&&out("Brake light")&&out("Headlight"));  // the brake light holds on
 adv(60000,false);CHECK(out("Headlight")&&!out("Starter relay"));
 adv(500);CHECK(!out("Starter relay")&&out("Brake light")&&out("Headlight"));set(8,false);adv(100);set(8,true);adv(300);CHECK(out("Starter relay"));set(8,false);CHECK(!out("Starter relay"));
 // 1 motion 2 door 3 window 4 panic 5 tamper 6 arm 7 garage; strobe is normally closed
 lab="alarm";mask=0;load("esp32s3-n16r8",S["S alarm RX"]);r.tick(t);CHECK(!pin("Strobe light")&&out("Strobe light"));adv(500);
 CHECK(!out("Strobe light")&&pin("Strobe light"));   // linked: relay pulled in, strobe off
 tap(1);CHECK(!out("Siren")&&out("Security light"));tap(7);CHECK(!out("Siren"));tap(4);CHECK(out("Siren"));adv(4000);CHECK(!out("Siren"));
 set(6,true);tap(2);CHECK(!out("Siren")&&out("Door chime")==false);adv(3000);CHECK(r.armState()==ratcomms::ARM_ON);
 tap(7);CHECK(!out("Siren"));adv(1500);CHECK(!out("Siren"));adv(800);CHECK(out("Siren"));adv(5000);CHECK(!out("Siren"));
 tap(2);adv(2500);CHECK(out("Siren"));set(6,false);adv(100);CHECK(!out("Siren")&&!out("Strobe light"));
 set(6,true);adv(2500);adv(16000,false);CHECK(!out("Siren")&&out("Strobe light")&&!pin("Strobe light"));
 adv(500);CHECK(r.armState()==ratcomms::ARM_ON&&!out("Strobe light"));
 printf(bad?"%d PROBLEMS\n":"all end-to-end checks passed\n",bad);return bad?1:0;}
