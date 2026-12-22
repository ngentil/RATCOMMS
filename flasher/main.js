// Ratcomms web flasher: installs or updates the board firmware from Chrome or Edge over USB (Web Serial).
// The firmware comes from beside the page (fw/), or from inside it in the single-file version (window.FW).
import { ESPLoader, Transport } from 'esptool-js';
import { md5 } from 'js-md5';

// Same boards, ids and file names as ratcomms Boards.java.
const BOARDS = [
  ['esp32s3-n16r8', 'esp32s3-n16r8', 'ESP32-S3 DevKitC (N16R8)'],
  ['xiao-esp32s3', 'xiao-s3', 'Seeed XIAO ESP32S3'],
  ['heltec-wireless-stick-lite-v3', 'heltec-wsl-v3', 'Heltec Wireless Stick Lite V3'],
  ['lilygo-t3-s3', 'lilygo-t3s3', 'LilyGO T3-S3 (LoRa)'],
  ['lilygo-tconnect-pro', 'lilygo-tconnect-pro', 'LilyGO T-Connect Pro'],
  ['m5-atoms3-lite', 'm5-atoms3-lite', 'M5Stack AtomS3 Lite'],
  ['m5-atoms3r', 'm5-atoms3r', 'M5Stack AtomS3R'],
  ['kincony-a6v3', 'kincony-a6v3', 'KinCony KC868-A6 (v3)'],
  ['kincony-a8v3', 'kincony-a8v3', 'KinCony KC868-A8 (v3)'],
  ['kincony-a16v3', 'kincony-a16v3', 'KinCony KC868-A16 (v3)'],
  ['lilygo-teth-elite', 'lilygo-teth-elite', 'LilyGO T-ETH-ELite (gateway)'],
];
const SLOT_CHOICE = 0xe000, APP = 0x10000;   // which app slot starts (8 KB), and the first app slot
const $ = id => document.getElementById(id);
const sleep = ms => new Promise(r => setTimeout(r, ms));
const within = (p, ms) => Promise.race([p, sleep(ms).then(() => { throw new Error('timed out'); })]);
let port = null, busy = false;

const show = (id, on) => { $(id).hidden = !on; };
const say = (t, kind = '') => { $('say').textContent = t; $('say').className = kind; };
const log = t => { $('log').textContent += t + '\n'; };

function step(n) { for (const i of [1, 2, 3]) show('s' + i, i === n); }

/** Asks a running board what it is. Null if it isn't running Ratcomms firmware (a new board, or one that's stuck). */
async function ask(p, ms) {
  let r, w;
  try {
    await p.open({ baudRate: 115200 });
    await p.setSignals({ dataTerminalReady: false, requestToSend: false });
    w = p.writable.getWriter();
    r = p.readable.getReader();
    const dec = new TextDecoder();
    let buf = '', next = 0;
    const end = Date.now() + ms;
    let reading = r.read();
    while (Date.now() < end) {
      if (Date.now() >= next) { await w.write(new TextEncoder().encode('\n{"cmd":"info"}\n')); next = Date.now() + 900; }
      const got = await Promise.race([reading, sleep(150)]);
      if (!got) continue;
      if (got.done) break;
      reading = r.read();
      buf += dec.decode(got.value, { stream: true });
      for (let nl; (nl = buf.indexOf('\n')) >= 0;) {
        const line = buf.slice(0, nl).trim();
        buf = buf.slice(nl + 1);
        if (!line.startsWith('@{')) continue;
        try { const j = JSON.parse(line.slice(1)); if (j.board && j.fw) return j; } catch { /* half a line */ }
      }
    }
  } catch (e) { log('ask: ' + e.message); } finally {
    try { if (r) { await r.cancel(); r.releaseLock(); } } catch { /* gone */ }
    try { if (w) w.releaseLock(); } catch { /* gone */ }
    try { await p.close(); } catch { /* gone */ }
  }
  return null;
}

async function firmware(file) {
  let data;
  if (window.FW) {
    const b = Uint8Array.from(atob(window.FW[file]), c => c.charCodeAt(0));
    data = new Uint8Array(await new Response(new Blob([b]).stream().pipeThrough(new DecompressionStream('gzip'))).arrayBuffer());
  } else {
    const r = await fetch('fw/ratcomms-' + file + '.bin');
    if (!r.ok) throw new Error("Couldn't download the firmware. Check your internet connection.");
    data = new Uint8Array(await r.arrayBuffer());
  }
  // Never write something that isn't a whole, right image.
  if (md5(data) !== window.META.md5[file] || data[0] !== 0xe9 || data[APP] !== 0xe9) throw new Error('The firmware file is damaged. Reload the page and try again.');
  return data;
}

async function connect() {
  say('');
  try { port = await navigator.serial.requestPort(); } catch { return; }   // closed the list without picking
  $('connect').disabled = true;
  say('Looking at the board…');
  const j = await ask(port, 3500);
  $('connect').disabled = false;
  say('');
  const known = j && BOARDS.find(b => b[0] === j.board);
  if (known) $('board').value = known[0];
  $('board').disabled = !!known;
  const has = j ? String(j.fw).replace('ratcomms ', '') : '';
  $('found').textContent = known ? `${known[2]}, running ${has}. This page has ${window.META.version}.`
    : 'No firmware answered, so this looks like a new board. Pick which one it is.';
  $('keep').checked = !!known;
  $('fresh').checked = !known;
  show('keepRow', !!known);
  show('unsure', !known);
  words();
  step(2);
}

function words() { $('go').textContent = $('keep').checked ? 'Update' : 'Install'; show('clears', $('fresh').checked); }

async function flash() {
  if (busy) return;
  const b = BOARDS.find(x => x[0] === $('board').value), keep = $('keep').checked;
  if (!b) { say('Pick your board first.', 'bad'); return; }
  if (!keep && !confirm(`Install on the ${b[2]}?\n\nThis clears everything on it, including its setup and pairing.`)) return;
  busy = true;
  say('');
  step(3);
  $('bar').value = 0;
  show('after', false); show('failed', false); show('working', true);
  const at = (t, pc) => { $('doing').textContent = t; if (pc != null) $('bar').value = pc; };
  let t = null;
  try {
    at('Getting the firmware…', 2);
    const full = await firmware(b[1]);
    at('Connecting to the board…', 5);
    t = new Transport(port);
    const l = new ESPLoader({ transport: t, baudrate: 460800, terminal: { clean() {}, writeLine: log, write: log } });
    let chip;
    try { chip = await l.main(); }
    catch (e) { log(String(e.stack || e)); throw new Error("The board didn't answer. Hold its BOOT button, tap RESET, let go of BOOT, then try again."); }
    if (!/ESP32-S3/.test(chip)) throw new Error(`This is an ${chip}. The firmware is for the ESP32-S3.`);
    // Keeping settings: the app, then the slot choice, so the board starts what was just written even if its last
    // update came over Bluetooth and went in the other slot. Settings sit below 0xE000 and aren't touched.
    const files = keep ? [{ data: full.slice(APP), address: APP }, { data: full.slice(SLOT_CHOICE, APP), address: SLOT_CHOICE }]
      : [{ data: full, address: 0 }];
    if (!keep) at('Clearing the board. This can take a minute…', 8);
    await l.writeFlash({
      fileArray: files, flashSize: 'keep', flashMode: 'keep', flashFreq: 'keep', eraseAll: !keep, compress: true,
      calculateMD5Hash: x => md5(x),   // read back and compared after each file
      reportProgress: (i, done, all) => { if (i === 0) at('Writing the firmware…', 10 + 80 * done / all); },
    });
    at('Starting the board…', 94);
    await t.setSignals(false, true);
    await sleep(200);
    try { await t.setSignals(false, false); } catch { /* built-in USB drops off as it restarts */ }
    try { await within(t.disconnect(), 2000); } catch { /* gone */ }
    t = null;
    const j = await back();
    const ok = j && String(j.fw).includes(window.META.version);
    $('bar').value = 100;
    show('working', false); show('after', true);
    $('result').textContent = ok ? `${window.META.version} is on and running` : 'Firmware installed and checked';
    $('next').textContent = (ok ? '' : "Unplug the board and plug it back in to start it. ") + (keep ? 'Its settings are as they were.'
      : 'Now set it up in the phone app: plug it into your phone, or switch it on nearby and tap Scan Bluetooth interface.');
  } catch (e) {
    log(String(e.stack || e));
    try { if (t) await within(t.disconnect(), 2000); } catch { /* gone */ }
    show('working', false); show('failed', true);
    $('why').textContent = /lost|disconnect/i.test(e.message) ? 'The board was unplugged or the cable dropped out. Nothing is broken: plug it in and try again.' : e.message;
  }
  busy = false;
}

/** After the restart: the same port, or the board coming back as a new one (built-in USB). */
async function back() {
  for (let i = 0; i < 4; i++) {
    await sleep(1800);
    const all = await navigator.serial.getPorts();
    for (const p of [port, ...all.filter(x => x !== port)]) {
      if (p.connected === false) continue;
      const j = await ask(p, 2500);
      if (j) { port = p; return j; }
    }
  }
  return null;
}

$('ver').textContent = window.META.version;
$('board').append(...BOARDS.map(b => new Option(b[2], b[0])));
if (!('serial' in navigator)) { show('s1', false); show('nope', true); }
$('connect').onclick = connect;
$('go').onclick = flash;
$('keep').onchange = $('fresh').onchange = words;
for (const id of ['again', 'retry', 'other']) $(id).onclick = () => { say(''); step(1); };
addEventListener('beforeunload', e => { if (busy) e.preventDefault(); });
