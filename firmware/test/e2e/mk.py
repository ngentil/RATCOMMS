import re
s=open('../../src/main.cpp').read()
ini=open('../../platformio.ini').read()
def cut(a,b,frm=0): i=s.index(a,frm);return s[i:s.index(b,i)]
consts=cut('static const int MAX_CARDS','#ifndef RC_BLE_TAG')+cut('static const int MAX_IN = 16;','struct RxFrame')
consts='\n'.join(l for l in consts.split('\n') if not re.search(r'Preferences|ReplayGuard|AckTracker|LiveSet|Partners|MissingWatch|webSoftAp|webPass',l))
helpers=cut('static String hex(const uint8_t* b','static String* replySink')
conf=cut('// A switch sequence as JSON','// ---------- access cards')
lvl='static uint32_t quietUntil=0;\n'+cut('static bool outLevel(','static ratcomms::OutLog outLog')
opts=cut('  router.configure(cfg.map','  for (int k = 0; k < N_COMBO; k++) comboWatch')
boards=[]
for m in re.finditer(r'\[env:(\S+)\](.*?)(?=\n\[env|\Z)',ini,re.S):
    b=re.search(r'RC_BOARD=\\"([^\\]+)',m[2]); f=re.search(r'RC_FORBIDDEN_PINS=\\"([^\\]+)',m[2]); e=re.search(r'RC_EXPANDERS=\\"([^\\]+)',m[2])
    if b: boards.append((b[1],f[1],e[1] if e else '','RC_LORA_NSS' in m[2]))
open('fw.inc','w').write(consts+helpers+'''
static std::string FORB; static std::vector<int> EXP;
static bool pinForbidden(int p){return (","+FORB+",").find(","+std::to_string(p)+",")!=std::string::npos;}
static bool isExp(int p){return p>=100;}
static bool ioExists(int p){if(p>=100){int i=(p-100)/16;return i<(int)EXP.size()&&(p-100)%16<EXP[i];}return p>=0&&p<=48&&!(p>=22&&p<=25);}
'''+conf+lvl+'static void applyRouter(){\n'+opts+'}\n')
open('boards.inc','w').write('static const struct{const char*id,*forb,*exp;}BD[]={'+','.join('{"%s","%s","%s"}'%(a,b,c) for a,b,c,d in boards)+'};\n')
