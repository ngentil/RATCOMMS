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
#include "links.h"
#include "timekeep.h"
#include "radiooff.h"
#include "btlink.h"
typedef void* QueueHandle_t;
static uint32_t millis(){return 0;}
#define RC_BLE_TAG "S3"
#define RC_FORBIDDEN_PINS ""
#define RC_CLAIM_BUTTON 0
#define RC_ANALOG_IN ""
#include "combo.h"
#include "pairs.h"
struct String:std::string{using std::string::string;String(){}String(const std::string&s):std::string(s){}String(const char*s):std::string(s?s:""){}String(int v):std::string(std::to_string(v)){}String(char c):std::string(1,c){}
 String substring(int a,int b)const{return String(substr(a,b-a));}int indexOf(const String&x)const{auto p=find(x);return p==npos?-1:(int)p;}int toInt()const{return atoi(c_str());}
 String& operator+=(char c){push_back(c);return*this;}String& operator+=(const String&o){append(o);return*this;}};
static String operator+(const String&a,const String&b){return String(std::string(a)+std::string(b));}
static String operator+(const String&a,const char*b){return String(std::string(a)+b);}
static String operator+(const char*a,const String&b){return String(std::string(a)+std::string(b));}
static String operator+(const String&a,int b){return String(std::string(a)+std::to_string(b));}
static bool gwCan(){return true;}
#include "fw.inc"
static bool phonesPaired(){return false;}
static bool bpAnalog(int){return false;}
#include "boards.inc"
static int bad=0;
#define CHECK(c) do{if(!(c)){printf("FAIL %s line %d: %s\n",lab.c_str(),__LINE__,#c);bad++;}}while(0)
static std::string lab;
static bool load(const std::string&board,const std::string&js){bp.loraNss=1;  // the board side checks a LoRa board has its radio pins
 for(auto&b:BD)if(board==b.id){FORB=b.forb;EXP.clear();std::stringstream ss(b.exp);std::string x;while(getline(ss,x,','))EXP.push_back(atoi(x.substr(x.find(':')+1).c_str()));}
 JsonDocument d;if(deserializeJson(d,js)){printf("json!\n");bad++;return false;}static Config n;n=Config();String e=configFromJson(d.as<JsonObjectConst>(),n);if(e.length()){printf("REJECTED %s: %s\n",lab.c_str(),e.c_str());bad++;return false;}cfg=n;
 // what the board stores and reads back after a restart must mean the same
 JsonDocument o;configToJson(o.to<JsonObject>(),true);std::string a;serializeJson(o,a);static Config m;m=Config();e=configFromJson(o.as<JsonObjectConst>(),m);if(e.length()){printf("RELOAD %s: %s\n",lab.c_str(),e.c_str());bad++;}
 cfg=m;JsonDocument o2;configToJson(o2.to<JsonObject>(),true);std::string b;serializeJson(o2,b);if(a!=b){printf("DIFF %s\n",lab.c_str());bad++;}if(a.size()>15000)printf("BIG %s %zu\n",lab.c_str(),a.size());applyRouter();return true;}
int main(){std::ifstream f("configs.tsv");std::string line;std::map<std::string,std::string>S;int n=0;size_t big=0;
 while(getline(f,line)){auto p=line.find('\t'),q=line.find('\t',p+1);lab=line.substr(0,p)+" "+line.substr(p+1,q-p-1);std::string js=line.substr(q+1),bd=lab.substr(0,lab.find(' '));S[lab]=js;if(bd=="S")bd="esp32s3-n16r8";load(bd,js);n++;big=std::max(big,js.size());}
 {  // a gateway (item 53) has no inputs or outputs and never takes the group's shared key
  static Config n;auto no=[&](const char*js){JsonDocument d;deserializeJson(d,js);n=Config();return configFromJson(d.as<JsonObjectConst>(),n).length()>0;};
  lab="gateway";CHECK(no("{\"role\":\"GW\",\"group\":\"cc490176\",\"key\":\"00\"}"));CHECK(no("{\"role\":\"GW\",\"outputs\":[{\"ch\":1,\"pin\":4}]}"));}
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
 // trailer: 1 tail 2 left feed 3 right feed 4 brake 5 reverse 6 door. The feeds already flash: follow them, steady.
 lab="trailer";mask=0;load("esp32s3-n16r8",S["S trailer RX"]);adv(500);
 set(2,true);adv(200);CHECK(out("Left indicators"));adv(1000);CHECK(out("Left indicators")&&!out("Right indicators"));set(2,false);adv(50);CHECK(!out("Left indicators"));
 // library: 1 hazard (toggle) 2 left 3 right 4 start 5 brake 6 motion 7 winch in 8 winch out 9 grips (2 s) 10 interior (2 s) 11 oil pressure
 lab="library";mask=0;load("esp32s3-n16r8",S["S lib RX"]);set(11,true);adv(500);   // engine stopped: no oil pressure
 tap(1);CHECK(blinks("Left indicators")>=4);CHECK(blinks("Right indicators")>=4);tap(1);CHECK(blinks("Left indicators")==0&&blinks("Right indicators")==0);
 // hazard pressed while one indicator is already going: both sides on together, in step, then both off together
 auto together=[&](){int c=0;bool l=false;for(int i=0;i<60;i++){bool a=out("Left indicators"),b=out("Right indicators");if(a!=b)return -1;c+=a&&!l;l=a;adv(50);}return c;};
 tap(2);CHECK(blinks("Left indicators")>=4);tap(1);CHECK(together()>=4);adv(21000);CHECK(together()>=4);tap(1);CHECK(blinks("Left indicators")==0&&blinks("Right indicators")==0);
 tap(3);CHECK(blinks("Right indicators")>=4);tap(1);CHECK(together()>=4);tap(1);CHECK(blinks("Left indicators")==0&&blinks("Right indicators")==0);
 tap(2);adv(900);tap(1);CHECK(together()>=4);tap(1);CHECK(blinks("Left indicators")==0&&blinks("Right indicators")==0);   // mid-blink
 tap(1);adv(1300);tap(1);CHECK(blinks("Left indicators")==0&&blinks("Right indicators")==0);   // from both off and back
 tap(2);CHECK(blinks("Left indicators")>=4);tap(3);CHECK(blinks("Left indicators")==0);CHECK(blinks("Right indicators")>=4);adv(21000);CHECK(blinks("Right indicators")==0);
 // indicator presses while the hazards are on change nothing: both keep flashing until the hazards go off, then both go off
 tap(1);CHECK(together()>=4);tap(2);CHECK(together()>=4);tap(3);CHECK(together()>=4);tap(2);tap(2);CHECK(together()>=4);tap(3);adv(400);tap(2);CHECK(together()>=4);
 adv(21000);CHECK(together()>=4);tap(1);CHECK(blinks("Left indicators")==0&&blinks("Right indicators")==0);
 tap(2);CHECK(blinks("Left indicators")>=4);tap(1);tap(2);CHECK(together()>=4);tap(3);CHECK(together()>=4);tap(1);CHECK(blinks("Left indicators")==0&&blinks("Right indicators")==0);
 tap(3);CHECK(blinks("Right indicators")>=4&&blinks("Left indicators")==0);tap(3);CHECK(blinks("Right indicators")==0);   // indicators work as before once they're off
 set(4,true);adv(300);CHECK(out("Starter relay"));adv(8500);CHECK(out("Starter relay"));adv(1500);CHECK(!out("Starter relay"));   // cranked 10 s: stops
 adv(2000);CHECK(!out("Starter relay"));set(4,false);adv(100);set(4,true);adv(300);CHECK(out("Starter relay"));   // fresh press
 set(11,false);adv(100);CHECK(!out("Starter relay")&&r.starterBlocked(3));   // it fired: drop out
 set(4,false);adv(100);set(4,true);adv(300);CHECK(!out("Starter relay"));set(4,false);   // running: nothing happens
 set(11,true);adv(100);set(4,true);adv(300);CHECK(out("Starter relay"));adv(1000,false);CHECK(!out("Starter relay"));adv(500);CHECK(!out("Starter relay"));
 set(4,false);adv(100);set(4,true);adv(300);CHECK(out("Starter relay"));set(4,false);adv(50);CHECK(!out("Starter relay"));
 set(5,true);adv(300);CHECK(out("Brake light"));adv(1500,false);CHECK(out("Brake light"));adv(500);set(5,false);adv(100);CHECK(!out("Brake light"));   // holds like the built-in one
 set(6,true);adv(300);CHECK(blinks("Strobe light")>=4);set(6,false);CHECK(blinks("Strobe light")>=4);adv(2500);CHECK(!out("Strobe light"));   // keeps flashing as it runs on
 set(7,true);adv(100);CHECK(out("Winch in"));set(8,true);adv(100);CHECK(!out("Winch in")&&!out("Winch out"));set(7,false);adv(100);CHECK(out("Winch out"));set(8,false);adv(100);CHECK(!out("Winch out"));
 tap(9);CHECK(out("Heated grips"));adv(2500);CHECK(!out("Heated grips"));tap(9);CHECK(out("Heated grips"));tap(9);CHECK(!out("Heated grips"));
 set(10,true);adv(300);CHECK(out("Interior light"));adv(2500);CHECK(!out("Interior light"));adv(1000);CHECK(!out("Interior light"));
 set(10,false);adv(100);set(10,true);adv(200);CHECK(out("Interior light"));set(10,false);adv(100);CHECK(!out("Interior light"));
 // held hazard switch: the same rule
 lab="held hazards";mask=0;load("esp32s3-n16r8",S["S libheld RX"]);set(11,true);adv(500);
 set(1,true);adv(100);CHECK(together()>=4);tap(2);CHECK(together()>=4);tap(3);CHECK(together()>=4);set(1,false);adv(100);CHECK(blinks("Left indicators")==0&&blinks("Right indicators")==0);
 tap(2);CHECK(blinks("Left indicators")>=4);set(1,true);adv(100);CHECK(together()>=4);tap(3);CHECK(together()>=4);set(1,false);adv(100);CHECK(blinks("Left indicators")==0&&blinks("Right indicators")==0);
 tap(2);CHECK(blinks("Left indicators")>=4&&blinks("Right indicators")==0);tap(2);CHECK(blinks("Left indicators")==0);
 // separate keys: an RX setup with its own pair key and Bluetooth key, the old group key kept while moving
 {lab="keys";std::string base=S["S car RX"];JsonDocument d;deserializeJson(d,base);
  std::string M(64,'1'),K(64,'2'),B(64,'3');
  JsonObject k=d["keys"].to<JsonObject>();k["ble"]=B;k["old"]=true;JsonObject p=k["peers"].to<JsonArray>().add<JsonObject>();p["node"]="0000aa01";p["key"]=K;p["ch"]=3;
  std::string js;serializeJson(d,js);CHECK(load("esp32s3-n16r8",js));CHECK(cfg.hasOld&&cfg.hasBle&&!cfg.hasMaster&&cfg.nPeers==1&&cfg.peers[0].hasKey&&cfg.peers[0].ch==3);
  // a reply never shows the secrets, and that reply sent back (same group) keeps them
  JsonDocument o;configToJson(o.to<JsonObject>(),false);std::string shown;serializeJson(o,shown);
  CHECK(shown.find(K)==std::string::npos&&shown.find(B)==std::string::npos&&shown.find("\"key\":\"")==std::string::npos);
  static Config again;again=cfg;String e=configFromJson(o.as<JsonObjectConst>(),again);CHECK(!e.length());CHECK(again.nPeers==1&&memcmp(again.peers[0].key,cfg.peers[0].key,32)==0&&again.hasOld);
  // ...but can't move a board to another group
  o["group"]="0badbeef";again=cfg;e=configFromJson(o.as<JsonObjectConst>(),again);CHECK(e.length()>0);
  // moved: old false drops the group key, and sending the setup again with the group key doesn't bring it back
  k["old"]=false;js.clear();serializeJson(d,js);CHECK(load("esp32s3-n16r8",js));CHECK(!cfg.hasOld);
  JsonDocument plain;deserializeJson(plain,base);again=cfg;e=configFromJson(plain.as<JsonObjectConst>(),again);CHECK(!e.length()&&!again.hasOld&&again.nPeers==1);
  // a TX: master and its receivers with keys worked out from it
  JsonDocument t;deserializeJson(t,S["S car TX"]);JsonObject tk=t["keys"].to<JsonObject>();tk["master"]=M;tk["ble"]=B;JsonArray tp=tk["peers"].to<JsonArray>();
  tp.add<JsonObject>()["node"]="0000bb01";tp.add<JsonObject>()["node"]="0000bb02";js.clear();serializeJson(t,js);CHECK(load("esp32s3-n16r8",js));
  CHECK(cfg.hasMaster&&cfg.nPeers==2&&!cfg.peers[0].hasKey&&!cfg.hasOld);
  // a partner without its own key needs a master
  tk.remove("master");js.clear();serializeJson(t,js);static Config z;z=Config();JsonDocument t2;deserializeJson(t2,js);CHECK(configFromJson(t2.as<JsonObjectConst>(),z).length()>0);
  // taking over a dead board's place
  t["keys"]["master"]=M;t["as"]="0000aa01";js.clear();serializeJson(t,js);CHECK(load("esp32s3-n16r8",js));CHECK(cfg.asNode==0xaa01);}
 // missing partner alert (0.29.0): the group's time goes in and comes back out; an older app's setup leaves it as it was
 {lab="missing";JsonDocument d;deserializeJson(d,S["S car RX"]);CHECK(load("esp32s3-n16r8",S["S car RX"]));CHECK(cfg.missingMin==-1);
  d["missing_min"]=30;std::string js;serializeJson(d,js);CHECK(load("esp32s3-n16r8",js));CHECK(cfg.missingMin==30);
  JsonDocument o;configToJson(o.to<JsonObject>(),false);CHECK((o["missing_min"]|-5)==30);
  static Config again;again=cfg;JsonDocument old;deserializeJson(old,S["S car RX"]);CHECK(!configFromJson(old.as<JsonObjectConst>(),again).length()&&again.missingMin==30);
  d["missing_min"]=121;js.clear();serializeJson(d,js);again=cfg;JsonDocument bad2;deserializeJson(bad2,js);CHECK(configFromJson(bad2.as<JsonObjectConst>(),again).length()>0);}
 // long range mode (0.31.0): set by the group, kept when an older app saves the setup again, never on its own
 {lab="lr";JsonDocument d;deserializeJson(d,S["S car RX"]);CHECK(load("esp32s3-n16r8",S["S car RX"]));CHECK(!cfg.lr);
  d["lr"]=true;std::string js;serializeJson(d,js);CHECK(load("esp32s3-n16r8",js));CHECK(cfg.lr);
  JsonDocument o;configToJson(o.to<JsonObject>(),false);CHECK(o["lr"]|false);
  static Config again;again=cfg;JsonDocument old;deserializeJson(old,S["S car RX"]);CHECK(!configFromJson(old.as<JsonObjectConst>(),again).length()&&again.lr);
  d["lr"]=false;js.clear();serializeJson(d,js);CHECK(load("esp32s3-n16r8",js));CHECK(!cfg.lr);}
 printf(bad?"%d PROBLEMS\n":"all end-to-end checks passed\n",bad);return bad?1:0;}
