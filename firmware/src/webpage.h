// The board's web setup page (served from flash). Plain and fast: no libraries, one request per action.
// Talks to POST /api with the same JSON commands as the USB port. See main.cpp "web setup page".
#pragma once
#include <pgmspace.h>

static const char WEB_PAGE[] PROGMEM = R"HTML(<!DOCTYPE html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Board setup</title><style>
*{box-sizing:border-box}body{font:15px system-ui,sans-serif;margin:0;background:#f2f3f6;color:#1d2330;padding-bottom:70px}
header{background:#1d2330;color:#fff;padding:12px 14px}header b{font-size:18px}header div{opacity:.7;font-size:13px}
nav{display:flex;background:#fff;border-bottom:1px solid #ddd;position:sticky;top:0;z-index:2}
nav a{flex:1;text-align:center;padding:11px 0;color:#5b6475;text-decoration:none;font-weight:600}nav a.on{color:#1d2330;border-bottom:3px solid #c2410c}
section{background:#fff;margin:10px;padding:10px 12px;border-radius:10px}h2{font-size:15px;margin:2px 0 8px}
.row{display:flex;justify-content:space-between;align-items:center;padding:6px 0;border-bottom:1px solid #eee;gap:8px}
.on{color:#15803d;font-weight:700}.bad{color:#b91c1c;font-weight:700}small,.hint{color:#5b6475;font-size:13px}
button{font:inherit;padding:9px 12px;margin:4px 4px 0 0;border:0;border-radius:8px;background:#1d2330;color:#fff}
button.sec{background:#e5e7eb;color:#1d2330}button.warn{background:#b91c1c}button.big{width:100%;padding:14px;font-size:16px;margin:5px 0;text-align:left}
button.big.lit{background:#15803d}
input,select{font:inherit;padding:7px;border:1px solid #ccd;border-radius:6px;background:#fff;width:100%}
input[type=checkbox]{width:auto}label{display:block;font-size:13px;color:#5b6475;margin-top:6px}
.g2{display:grid;grid-template-columns:1fr 1fr;gap:0 8px}.g3{display:grid;grid-template-columns:2fr 1fr 1fr;gap:0 8px}
.card{border:1px solid #e3e5ea;border-radius:8px;padding:8px;margin:8px 0}.card .t{font-weight:600;display:flex;justify-content:space-between}
.x{background:none;color:#b91c1c;padding:0 4px;margin:0}textarea{width:100%;height:280px;font:12px monospace}
#bar{position:fixed;bottom:0;left:0;right:0;background:#fff;border-top:1px solid #ddd;padding:8px 10px;display:none;gap:8px}
#bar button{flex:1;margin:0}#msg{position:fixed;top:8px;left:8px;right:8px;padding:10px;border-radius:8px;display:none;z-index:9}
.ok{background:#dcfce7}.err{background:#fee2e2}.hide{display:none}
</style></head><body>
<header><b id="name">Board</b><div id="sub">Loading...</div></header>
<nav><a href="#" data-t="use" class="on">Use</a><a href="#" data-t="feat">Features</a><a href="#" data-t="wire">Wiring</a><a href="#" data-t="board">Board</a></nav>
<div id="msg"></div>

<div id="t-use">
<section><h2>Controls</h2><div class="hint">Tap to switch on for a moment. Turn on Hold to keep it on until you tap again.</div>
<label><input type="checkbox" id="hold"> Hold</label><div id="ctl"></div></section>
<section><h2>Switches and sensors</h2><div id="ins"></div></section>
<section><h2>Other boards</h2><div id="peers"></div></section>
</div>

<div id="t-feat" class="hide">
<section><h2>What each output does</h2><div class="hint">Every rule says: when this input does this, the output does that. Times are in seconds.</div>
<div id="rules"></div><button class="sec" onclick="addRule()">+ Add a rule</button></section>
</div>

<div id="t-wire" class="hide">
<section><h2>Outputs</h2><div class="hint">Lights, relays, horns: whatever this board switches.</div><div id="outs"></div>
<button class="sec" onclick="addRow('outputs')">+ Add an output</button></section>
<section><h2>Inputs</h2><div class="hint">Switches and sensors wired to this board.</div><div id="inl"></div>
<button class="sec" onclick="addRow('inputs')">+ Add an input</button></section>
<section id="wgs" class="hide"><h2>Card reader (Ghostwire)</h2><div class="g2">
<label>D0 pin<input type="number" data-k="wiegand.d0"></label><label>D1 pin<input type="number" data-k="wiegand.d1"></label>
<label>Acts as input number<input type="number" data-k="wiegand.ch"></label><label>Open for (s)<input type="number" step="0.1" data-k="wiegand.ms" data-s="1"></label></div>
<div class="hint" id="wgn"></div></section>
<section><h2>Free pins</h2><div class="hint">Checks which pins have nothing driving them. Doesn't switch anything.</div>
<button class="sec" onclick="probe()">Check pins</button><div id="pins"></div></section>
</div>

<div id="t-board" class="hide">
<section><h2>Board</h2><label>Name<input data-k="name"></label>
<div class="g2"><label>Radio<select data-k="link"><option value="espnow">Short range</option><option value="lora">Long range (LoRa)</option>
<option value="both">Both</option><option value="none">Cable only</option></select></label>
<label>Channel<input type="number" min="1" max="13" data-k="channel"></label></div>
<div id="lora" class="g3 hide"><label>LoRa MHz<input type="number" step="0.1" data-k="lora.freq"></label>
<label>Power dBm<input type="number" data-k="lora.power"></label><label>SF<input type="number" data-k="lora.sf"></label></div>
<div class="g3"><label>Cable TX pin<input type="number" data-k="wired.tx"></label><label>RX pin<input type="number" data-k="wired.rx"></label>
<label>Speed<input type="number" data-k="wired.baud"></label></div>
<div class="hint">Every board in the group must use the same radio and channel. Leave cable pins empty for no cable.</div></section>
<section><h2>Status</h2><div id="stat"></div></section>
<section><h2>Switch combos</h2><div class="hint">Done on the vehicle's own switches. "While" holds the whole time; steps go in order
(1.5 s between presses, 4 s between steps). Leave a row on &mdash; to skip it.</div><div id="combos"></div></section>
<section><h2>Web setup page</h2><label><input type="checkbox" data-b="web"> Allowed on this board (turning it off closes this page after Save)</label></section>
<section><h2>Advanced</h2><button class="sec" onclick="raw()">Edit as text</button>
<div id="rawb" class="hide"><textarea id="rawt" spellcheck="false"></textarea><button onclick="rawSave()">Use this text</button></div></section>
<section><h2>Restart and reset</h2>
<button class="sec" onclick="cmd({cmd:'reboot'},'Restarting...')">Restart</button>
<button class="sec" onclick="cmd({cmd:'webclose'},'Hotspot closing')">Close the hotspot</button>
<button class="warn" onclick="leave()">Leave group (factory reset)</button>
<p class="hint">Joining a group needs the Ratcomms app. The hotspot closes by itself after 10 minutes.</p></section>
</div>

<div id="bar"><button class="sec" onclick="load()">Undo changes</button><button onclick="save()">Save</button></div>
<script>
var C={},I={},dirty=false,node='',held={};
var $=function(i){return document.getElementById(i)};
function esc(s){return String(s==null?'':s).replace(/[&<>"]/g,function(c){return{'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]})}
function msg(t,ok){var m=$('msg');m.textContent=t;m.className=ok?'ok':'err';m.style.display='block';clearTimeout(msg.t);msg.t=setTimeout(function(){m.style.display='none'},ok?2500:6000)}
function api(c){return fetch('/api',{method:'POST',body:JSON.stringify(c)}).then(function(r){return r.json()})}
function cmd(c,t){api(c).then(function(r){msg(r.ok?t:r.error,r.ok)}).catch(function(){msg(t,true)})}
function touch(){dirty=true;$('bar').style.display='flex'}
document.querySelectorAll('nav a').forEach(function(a){a.onclick=function(e){e.preventDefault();
document.querySelectorAll('nav a').forEach(function(b){b.className=b==a?'on':''});
['use','feat','wire','board'].forEach(function(t){$('t-'+t).className=t==a.dataset.t?'':'hide'})}});
function get(k){var o=C;k=k.split('.');for(var i=0;i<k.length;i++){if(o==null)return'';o=o[k[i]]}return o==null?'':o}
function put(k,v){k=k.split('.');var o=C;for(var i=0;i<k.length-1;i++){if(!o[k[i]])o[k[i]]={};o=o[k[i]]}o[k[k.length-1]]=v}
function bindFields(){document.querySelectorAll('[data-k]').forEach(function(f){var k=f.dataset.k,v=get(k);
if(f.dataset.s&&v!=='')v=v/1000;f.value=v;f.oninput=function(){var x=f.value;
if(f.type=='number')x=x===''?'':Number(x);if(f.dataset.s&&x!=='')x=Math.round(x*1000);
if(k.indexOf('wired.')==0&&x===''){delete C.wired}else put(k,x);touch();if(k=='link')showLora()}})}
var CT={web:'Open the web setup page',pair:'Open phone pairing (3 min)',reset:'Clear paired phones'};
function drawCombos(){var h='';C.combos=C.combos||{};['web','pair','reset'].forEach(function(k){var c=C.combos[k]||{while:[],steps:[]};
var w=c.while||[],st=c.steps||[],nw=Math.max(slotC[k+'w']||3,w.length),ns=Math.max(slotC[k+'s']||3,st.length);
h+='<div class="card"><div class="t"><span>'+CT[k]+'</span></div><b style="font-size:13px">While</b><div class="g2">';
for(var j=0;j<nw;j++){var q=w[j],cur=q?(q.src||node)+':'+q.in:'';
h+='<label>Input<select onchange="setCw(\''+k+'\','+j+',\'ref\',this.value)">'+opts(refOpts(cur),cur)+'</select></label>'
+'<label>Is<select onchange="setCw(\''+k+'\','+j+',\'want\',this.value==\'1\')">'+opts({'1':'on','0':'off'},q&&q.want===false?'0':'1')+'</select></label>'}
h+='</div>';if(nw<maxRows())h+='<button class="sec" onclick="moreC(\''+k+'\',\'while\')">+ Add a condition</button>';
h+='<b style="font-size:13px;display:block;margin-top:6px">Steps</b><div class="g3">';
for(j=0;j<ns;j++){var s=st[j],cs=s?(s.src||node)+':'+s.in:'',hold=s&&!s.presses;
h+='<label>Input<select onchange="setCs(\''+k+'\','+j+',\'ref\',this.value)">'+opts(refOpts(cs),cs)+'</select></label>'
+'<label>Do<select onchange="setCs(\''+k+'\','+j+',\'kind\',this.value)">'+opts({p:'press',h:'hold (s)'},hold?'h':'p')+'</select></label>'
+'<label>Times / s<input type="number" min="1" value="'+(s?(hold?s.hold_ms/1000:s.presses):1)+'" oninput="setCs(\''+k+'\','+j+',\'num\',+this.value)"></label>'}
h+='</div>';if(ns<maxRows())h+='<button class="sec" onclick="moreC(\''+k+'\',\'steps\')">+ Add a step</button>';h+='</div>'});
$('combos').innerHTML=h;var wb=document.querySelector('[data-b=web]');wb.checked=!!C.web;wb.onchange=function(){C.web=wb.checked;touch()}}
function cget(k){C.combos=C.combos||{};var c=C.combos[k]=C.combos[k]||{while:[],steps:[]};c.while=c.while||[];c.steps=c.steps||[];return c}
function cclean(k){var c=C.combos[k];c.while=c.while.filter(function(x){return x&&x.in});c.steps=c.steps.filter(function(x){return x&&x.in});
if(!c.steps.length&&!c.while.length)delete C.combos[k]}
function setCw(k,j,f,v){var c=cget(k);while(c.while.length<=j)c.while.push(null);if(f=='ref'){if(!v)c.while[j]=null;else{var p=v.split(':');
c.while[j]=c.while[j]||{want:true};c.while[j].src=p[0];c.while[j].in=+p[1]}}else if(c.while[j])c.while[j].want=v;cclean(k);touch();drawCombos()}
function setCs(k,j,f,v){var c=cget(k);while(c.steps.length<=j)c.steps.push(null);var s=c.steps[j];
if(f=='ref'){if(!v)c.steps[j]=null;else{var p=v.split(':');s=c.steps[j]=s||{presses:1};s.src=p[0];s.in=+p[1]}}
else if(s){if(f=='kind'){if(v=='h'){s.hold_ms=(s.presses||1)*1000;delete s.presses}else{s.presses=Math.max(1,Math.round((s.hold_ms||1000)/1000));delete s.hold_ms}}
else if(s.presses)s.presses=v;else s.hold_ms=v*1000}cclean(k);touch();if(f!='num')drawCombos()}
function moreC(k,f){var key=k+(f=='while'?'w':'s'),c=(C.combos||{})[k]||{},n=Math.max(slotC[key]||3,(c[f]||[]).length);if(n>=maxRows())return;slotC[key]=n+1;drawCombos()}
function showLora(){var l=C.link=='lora'||C.link=='both';$('lora').className=l?'g3':'g3 hide';
if(l&&!C.lora)C.lora={freq:917,power:14,sf:9}}
function inName(src,ch){if(src==node){var x=(C.inputs||[]).filter(function(i){return i.ch==ch})[0];if(x)return x.name||('Input '+ch)}
if(C.wiegand&&src==node&&C.wiegand.ch==ch)return 'Card reader';return 'Board '+src+' input '+ch}
function outName(ch){var x=(C.outputs||[]).filter(function(o){return o.ch==ch})[0];return x?(x.name||('Output '+ch)):('Output '+ch)}
function load(){return api({cmd:'info'}).then(function(i){I=i;node=i.node;C=i.config||{};delete C.group;delete C.codes_count;
dirty=false;$('bar').style.display='none';
$('name').textContent=C.name||('Board '+node);$('sub').textContent='node '+node+' · '+i.fw;
drawCtl();drawRules();drawRows();bindFields();showLora();drawCombos();
$('wgs').className=C.wiegand?'':'hide';$('wgn').textContent=C.wiegand?(i.cards+' cards and '+(i.config.codes_count||0)+' PINs stored. Add cards with the app.'):''})
.catch(function(){msg('Lost the board. Still joined to its Wi-Fi?')})}
function drawCtl(){var h='';(C.outputs||[]).forEach(function(o){h+='<button class="big" id="c'+o.ch+'" onclick="press('+o.ch+')">'+esc(o.name||('Output '+o.ch))+'</button>'});
$('ctl').innerHTML=h||'<small>No outputs set up.</small>'}
function press(ch){if($('hold').checked){held[ch]=!held[ch];api({cmd:'out',ch:ch,on:held[ch],ms:held[ch]?600000:1})}
else api({cmd:'out',ch:ch,on:true,ms:1000}).then(function(r){if(!r.ok)msg(r.error)})}
var MODES={follow:'on while input is on',pulse:'on for a set time',toggle:'on / off each press',flash:'flashes (tap on/off)',
flash_hold:'flashes while held',brake:'quick flashes, then on',level:'steps through levels',delay_off:'stays on a while after'};
var GEST={'':'Turned on (or held)',short:'Short press',long:'Long press',multi:'Several quick presses'};
function opts(o,v){var h='';for(var k in o)h+='<option value="'+esc(k)+'"'+(k==v?' selected':'')+'>'+esc(o[k])+'</option>';return h}
function inOpts(m){var o={},cur=m.src+':'+m.in;(C.inputs||[]).forEach(function(i){o[node+':'+i.ch]=i.name||('Input '+i.ch)});
if(C.wiegand)o[node+':'+C.wiegand.ch]='Card reader';if(!(cur in o))o[cur]=inName(m.src,m.in);return opts(o,cur)}
function outOpts(v,none){var o={};if(none)o['0']='(none)';(C.outputs||[]).forEach(function(x){o[x.ch]=x.name||('Output '+x.ch)});return opts(o,String(v))}
function drawRules(){var h='';(C.map||[]).forEach(function(m,i){var md=m.mode||'follow';
h+='<div class="card"><div class="t"><span>'+esc(outName(m.out))+' '+esc(MODES[md]||md)+'</span><button class="x" onclick="delRule('+i+')">✕</button></div>';
h+='<div class="g2"><label>When<select onchange="setIn('+i+',this.value)">'+inOpts(m)+'</select></label>';
h+='<label>Is<select onchange="setR('+i+',\'gesture\',this.value)">'+opts(GEST,m.gesture||'')+'</select></label>';
h+='<label>Output<select onchange="setR('+i+',\'out\',+this.value)">'+outOpts(m.out)+'</select></label>';
h+='<label>Does<select onchange="setR('+i+',\'mode\',this.value)">'+opts(MODES,md)+'</select></label>';
if(m.gesture=='multi')h+='<label>Presses<input type="number" min="2" max="9" value="'+(m.presses||2)+'" oninput="setR('+i+',\'presses\',+this.value)"></label>';
var t={pulse:'On for (s)',flash:'Flash speed (s)',flash_hold:'Flash speed (s)',brake:'Flash speed (s)',delay_off:'Stays on for (s)'}[md];
if(t)h+='<label>'+t+'<input type="number" step="0.05" value="'+(m.ms/1000)+'" oninput="setR('+i+',\'ms\',Math.round(this.value*1000))"></label>';
if(md=='flash')h+='<label>Stops by itself after (s, 0 = never)<input type="number" value="'+((m.cancel_ms||0)/1000)+'" oninput="setR('+i+',\'cancel_ms\',Math.round(this.value*1000))"></label>'
+'<label>Also stops<select onchange="setR('+i+',\'other\',+this.value)">'+outOpts(m.other||0,1)+'</select></label>';
if(md=='brake'||md=='level')h+='<label>'+(md=='brake'?'Flashes':'Levels')+'<input type="number" min="1" max="20" value="'+(m.count||0)+'" oninput="setR('+i+',\'count\',+this.value)"></label>';
h+='<label><input type="checkbox"'+(m.invert?' checked':'')+' onchange="setR('+i+',\'invert\',this.checked)"> Works the other way round</label></div>';
h+=reqEditor(m,i);
h+='</div>'});$('rules').innerHTML=h||'<small>No rules yet.</small>'}
function refOpts(cur){var o={'':'\u2014'};(C.inputs||[]).forEach(function(x){o[node+':'+x.ch]=x.name||('Input '+x.ch)});
if(C.wiegand)o[node+':'+C.wiegand.ch]='Card reader';if(cur&&!(cur in o))o[cur]=inName(cur.split(':')[0],+cur.split(':')[1]);return o}
function maxRows(){return Math.max(1,(C.inputs||[]).length+(C.wiegand?1:0))}
function reqEditor(m,i){var rq=m.req||[],n=Math.max(slotQ[i]||3,rq.length),anyOn=rq.some(function(q){return q.any});
var h='<div class="card" style="background:#f7f8fa"><b style="font-size:13px">Only when</b><div class="g2">';
for(var j=0;j<n;j++){var q=rq[j],cur=q?q.src+':'+q.in:'';
h+='<label>Input<select onchange="setQ('+i+','+j+',\'ref\',this.value)">'+opts(refOpts(cur),cur)+'</select></label>'
+'<label>Is<select onchange="setQ('+i+','+j+',\'want\',this.value==\'1\')">'+opts({'1':'on','0':'off'},q&&!q.want?'0':'1')+'</select></label>'}
h+='</div>';if(n<maxRows())h+='<button class="sec" onclick="moreQ('+i+')">+ Add a condition</button>';
h+='<label>Needs<select onchange="anyQ('+i+',this.value==\'1\')">'+opts({'0':'all of these','1':'any of these'},anyOn?'1':'0')+'</select></label></div>';return h}
var slotQ={},slotC={};
function setQ(i,j,k,v){var m=C.map[i],rq=m.req=m.req||[];var anyOn=rq.some(function(q){return q.any});
while(rq.length<=j)rq.push(null);if(k=='ref'){if(!v){rq[j]=null}else{var p=v.split(':');rq[j]=rq[j]||{want:true};rq[j].src=p[0];rq[j].in=+p[1];if(anyOn)rq[j].any=true}}
else if(rq[j])rq[j].want=v;m.req=rq.filter(function(q){return q});if(!m.req.length)delete m.req;touch();drawRules()}
function moreQ(i){var n=Math.max(slotQ[i]||3,(C.map[i].req||[]).length);if(n>=maxRows())return;slotQ[i]=n+1;drawRules()}
function anyQ(i,on){(C.map[i].req||[]).forEach(function(q){if(on)q.any=true;else delete q.any});touch()}
function setR(i,k,v){C.map[i][k]=v;if(k=='gesture'&&!v)delete C.map[i].gesture;touch();if(k=='mode'||k=='gesture'||k=='out')drawRules()}
function setIn(i,v){v=v.split(':');C.map[i].src=v[0];C.map[i].in=+v[1];touch()}
function delRule(i){if(!confirm('Delete this rule?'))return;C.map.splice(i,1);touch();drawRules()}
function addRule(){var i=(C.inputs||[])[0],o=(C.outputs||[])[0];if(!i||!o)return msg('Add an input and an output first (Wiring tab)');
(C.map=C.map||[]).push({src:node,in:i.ch,out:o.ch,mode:'follow',ms:1000,invert:false});touch();drawRules()}
function drawRows(){['outputs','inputs'].forEach(function(t){var h='';(C[t]||[]).forEach(function(x,i){
h+='<div class="card"><div class="t"><span>'+esc(x.name||((t=='inputs'?'Input ':'Output ')+x.ch))+'</span><button class="x" onclick="delRow(\''+t+'\','+i+')">✕</button></div>'
+'<div class="g3"><label>Name<input value="'+esc(x.name)+'" oninput="setRow(\''+t+'\','+i+',\'name\',this.value)"></label>'
+'<label>Pin<input type="number" value="'+x.pin+'" oninput="setRow(\''+t+'\','+i+',\'pin\',+this.value)"></label>';
if(t=='inputs')h+='<label>Pull<select onchange="setRow(\'inputs\','+i+',\'pull\',this.value)">'+opts({up:'Up',down:'Down',none:'None'},x.pull)+'</select></label>';
else h+='<label>&nbsp;</label>';
h+='</div><label><input type="checkbox"'+(x.active_low?' checked':'')+' onchange="setRow(\''+t+'\','+i+',\'active_low\',this.checked)"> '
+(t=='inputs'?'On when the pin is pulled low (switch to ground)':'Switches on with a low pin (most relay boards)')+'</label></div>'});
$(t=='inputs'?'inl':'outs').innerHTML=h||'<small>None.</small>'})}
function setRow(t,i,k,v){C[t][i][k]=v;touch();if(k=='name'){drawCtl();drawRules()}}
function delRow(t,i){var ch=C[t][i].ch,used=(C.map||[]).some(function(m){return t=='outputs'?m.out==ch:(m.src==node&&m.in==ch)});
if(!confirm(used?'Rules use this one too. Delete it and its rules?':'Delete it?'))return;C[t].splice(i,1);
if(used)C.map=C.map.filter(function(m){return t=='outputs'?m.out!=ch:!(m.src==node&&m.in==ch)});touch();drawRows();drawCtl();drawRules()}
function addRow(t){var a=C[t]=C[t]||[],ch=1;while(a.some(function(x){return x.ch==ch}))ch++;if(ch>16)return msg('That is the most this board can have');
a.push(t=='inputs'?{ch:ch,pin:0,active_low:true,pull:'up',name:''}:{ch:ch,pin:0,active_low:false,name:''});touch();drawRows();drawCtl()}
var PS={open:'free, nothing connected',low:'pulled low (switch closed?)',high:'pulled high',odd:'something odd'};
function probe(){$('pins').innerHTML='<small>Checking...</small>';api({cmd:'probe'}).then(function(p){var h='';
(p.pins||[]).forEach(function(x){h+='<div class="row"><span>Pin '+x.pin+'</span><span>'+esc(PS[x.state]||x.state)+'</span></div>'});
if(p.lora)h+='<div class="row"><span>Long-range radio</span><span class="on">found</span></div>';
$('pins').innerHTML=h||'<small>No free pins found.</small>'})}
function raw(){$('rawb').className='';$('rawt').value=JSON.stringify(C,null,1)}
function rawSave(){try{C=JSON.parse($('rawt').value)}catch(e){return msg('That text is not valid: '+e.message)}touch();drawCtl();drawRules();drawRows();bindFields();drawCombos();msg('Now tap Save',true)}
function save(){var c=JSON.parse(JSON.stringify(C));delete c.group;delete c.key;delete c.clear_group;
if((c.link!=I.config.link||c.channel!=I.config.channel)&&!confirm('Changing the radio or channel can cut this board off from its group, and the hotspot may drop. Carry on?'))return;
api({cmd:'config',config:c}).then(function(r){if(r.ok){msg('Saved',true);load()}else msg(r.error)}).catch(function(){msg('Saved. The board may have changed channel: rejoin its Wi-Fi.',true)})}
function leave(){if(confirm('Leave the group and wipe all settings? The board will need setting up again with the app.'))cmd({cmd:'reset'},'Wiped. Restarting...')}
function status(){api({cmd:'status'}).then(function(s){var h='';
(s.inputs||[]).forEach(function(x){h+='<div class="row"><span>'+esc(inName(node,x.ch))+'</span><span class="'+(x.active?'on':'')+'">'+(x.active?'ON':'off')+'</span></div>'});
$('ins').innerHTML=h||'<small>None.</small>';
(s.outputs||[]).forEach(function(x){var b=$('c'+x.ch);if(b)b.className='big'+(x.on?' lit':'')});
h='';(s.peers||[]).forEach(function(x){h+='<div class="row"><span>'+(x.node==node?'This board':'Board '+x.node)+'</span><span class="'+(x.online?'on':'bad')+'">'+(x.online?'online':'quiet')+'</span></div>'});
$('peers').innerHTML=h||'<small>This board listens to no other boards.</small>';
h='<div class="row"><span>Running for</span><span>'+Math.floor(s.uptime/60)+' min</span></div>';
if(s.fault)h+='<div class="row"><span>Fault</span><span class="bad">a partner board has gone quiet</span></div>';
if(s.lora)h+='<div class="row"><span>LoRa</span><span>sent '+s.lora.tx+', heard '+s.lora.rx+(s.lora.rssi!=null?', '+Math.round(s.lora.rssi)+' dBm':'')+'</span></div>';
if(s.wired)h+='<div class="row"><span>Cable</span><span>sent '+s.wired.tx+', heard '+s.wired.rx+', bad '+s.wired.bad+'</span></div>';
if(s.web_left!=null)h+='<div class="row"><span>Hotspot closes in</span><span>'+Math.ceil(s.web_left/60)+' min</span></div>';
$('stat').innerHTML=h}).catch(function(){})}
window.onbeforeunload=function(){return dirty?'Unsaved changes':undefined};
load().then(status);setInterval(status,1500);
</script></body></html>)HTML";
