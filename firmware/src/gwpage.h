// The gateway's status page: the parts that never change. The password is never sent (pagelogin.h); browsers don't offer their own
// crypto to a page without a web certificate, so SHA-256 is here in full. Checked against known answers in the PC tests.
#pragma once

static const char GW_JS[] = R"JS(function sha(m){var K=sha.K,H=[1779033703,3144134277,1013904242,2773480762,1359893119,2600822924,528734635,1541459225],i,j;
if(!K){K=sha.K=[];var c=2;while(K.length<64){var p=1;for(j=2;j*j<=c;j++)if(c%j==0)p=0;if(p){var r=Math.pow(c,1/3);K.push((r-Math.floor(r))*4294967296|0)}c++}}
var l=m.length,b=m.concat([128]);while(b.length%64!=56)b.push(0);b.push(0,0,0,0,l>>>21&255,l>>>13&255,l>>>5&255,l<<3&255);
for(i=0;i<b.length;i+=64){var w=[],s=H.slice();for(j=0;j<64;j++){if(j<16)w[j]=b[i+4*j]<<24|b[i+4*j+1]<<16|b[i+4*j+2]<<8|b[i+4*j+3];
else{var x=w[j-15],y=w[j-2];w[j]=(x>>>7^x<<25^(x>>>18^x<<14)^x>>>3)+w[j-7]+(y>>>17^y<<15^(y>>>19^y<<13)^y>>>10)+w[j-16]|0}
var e=s[4],a=s[0],t=s[7]+(e>>>6^e<<26^(e>>>11^e<<21)^(e>>>25^e<<7))+(e&s[5]^~e&s[6])+K[j]+w[j]|0,
u=(a>>>2^a<<30^(a>>>13^a<<19)^(a>>>22^a<<10))+(a&s[1]^a&s[2]^s[1]&s[2])|0;s=[t+u|0,a,s[1],s[2],s[3]+t|0,e,s[5],s[6]]}
for(j=0;j<8;j++)H[j]=H[j]+s[j]|0}
var o=[];for(i=0;i<8;i++)o.push(H[i]>>>24&255,H[i]>>>16&255,H[i]>>>8&255,H[i]&255);return o}
function hmac(k,m){if(k.length>64)k=sha(k);k=k.slice();while(k.length<64)k.push(0);
return sha(k.map(function(x){return x^92}).concat(sha(k.map(function(x){return x^54}).concat(m))))}
function pbkdf(p,s,n){var u=hmac(p,s.concat([0,0,0,1])),o=u.slice();for(var i=1;i<n;i++){u=hmac(p,u);for(var j=0;j<32;j++)o[j]^=u[j]}return o}
function hex(a){return a.map(function(x){return(x<16?'0':'')+x.toString(16)}).join('')}
function unhex(h){var o=[];for(var i=0;i<h.length;i+=2)o.push(parseInt(h.substr(i,2),16));return o}
function utf(s){s=unescape(encodeURIComponent(s));var o=[];for(var i=0;i<s.length;i++)o.push(s.charCodeAt(i));return o}
if(typeof document!='undefined'){var f=document.getElementById('f');
if(f)f.onsubmit=function(){var m=document.getElementById('m'),p=document.getElementById('p').value;m.textContent='Checking...';
fetch('/c',{cache:'no-store'}).then(function(r){return r.json()}).then(function(c){if(c.wait){m.textContent='Too many wrong tries. Wait '+c.wait+' seconds.';return}
setTimeout(function(){var k=pbkdf(utf(p),unhex(c.salt),c.n),a=hex(hmac(k,unhex(c.c)));
fetch('/login',{method:'POST',body:c.c+a}).then(function(r){if(r.ok)location.replace('/');else m.textContent="That's not the password."})},20)})
['catch'](function(){m.textContent="The gateway didn't answer. Try again."});return false};
var o=document.getElementById('o');if(o)o.onclick=function(){fetch('/out',{method:'POST'}).then(function(){location.replace('/')});return false};
if(document.getElementById('live'))setInterval(function(){fetch('/live',{cache:'no-store'}).then(function(r){if(r.status==403){location.replace('/');return''}return r.text()})
.then(function(t){if(t)document.getElementById('live').innerHTML=t})['catch'](function(){document.getElementById('old').textContent="This page has lost the gateway. What's below may be old."})},5000)}
)JS";
constexpr int GW_ITER = 4000;

static const char GW_CSS[] = R"CSS(:root{color-scheme:light dark}*{box-sizing:border-box}body{font:20px/1.45 system-ui,sans-serif;margin:0 auto;max-width:760px;padding:18px;background:#f4f5f3;color:#1c211d}
h1{font-size:22px;margin:0 0 14px}h2{font-size:21px;margin:0 0 4px}p{margin:0 0 8px}ul{margin:0;padding:0;list-style:none}
.top{font-size:28px;font-weight:700;line-height:1.25;padding:20px;border-radius:12px;background:#1e6b3c;color:#fff;margin:0 0 18px}.top.bad{background:#a3271c}
.b{background:#fff;border:1px solid #d5d9d3;border-radius:12px;padding:14px 16px;margin:0 0 12px}.b.bad{border:3px solid #a3271c}
.e li{padding:8px 0;border-top:1px solid #d5d9d3}.e small{display:block;color:#5a635c;font-size:16px}
input,button{font:inherit;width:100%;padding:13px;border-radius:10px;border:1px solid #8b948d;margin:0 0 12px}button{background:#1e6b3c;color:#fff;border:0;font-weight:600}
a{color:#1e6b3c}#old:not(:empty){background:#a3271c;color:#fff;padding:12px;border-radius:10px}
@media(prefers-color-scheme:dark){body{background:#151816;color:#e9ece8}.b{background:#1f2421;border-color:#3a413c}.e li{border-color:#3a413c}.e small{color:#a5ada6}a{color:#7fcf9c}input{background:#1f2421;color:inherit}}
)CSS";
