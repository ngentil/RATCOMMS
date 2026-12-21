// A pretend ESP32-S3 on a pretend serial port, for the test: its ROM loader, the stub's answers, 16 MB of flash, and Ratcomms'
// "info" answer when it's running. Enough of the protocol to see exactly what the flasher writes and where.
window.makeBoard = (running) => {
  const S = window.S = { flash: new Uint8Array(16 << 20).fill(0xff), boots: 0, erased: false, mode: 'run', stub: false, fw: running, log: [], ended: 0 };
  let ctl, q = [], esc = false, inF = false, defl = null, dtr = false, rts = false, text = '';
  const le = (b, o) => (b[o] | b[o + 1] << 8 | b[o + 2] << 16 | b[o + 3] << 24) >>> 0;
  const push = b => { try { ctl.enqueue(new Uint8Array(b)); } catch {} };
  const slip = b => push([0xc0, ...[...b].flatMap(x => x === 0xc0 ? [0xdb, 0xdc] : x === 0xdb ? [0xdb, 0xdd] : [x]), 0xc0]);
  const reply = (op, val = 0, data = []) => { const st = S.stub ? [0, 0] : [0, 0, 0, 0], n = data.length + st.length; slip([1, op, n & 255, n >> 8, val & 255, val >> 8 & 255, val >> 16 & 255, val >>> 24, ...data, ...st]); };
  const regs = {};
  async function cmd(p) {
    const op = p[1], d = p.slice(8); S.log.push(op);
    if (op === 0x08) { for (let i = 0; i < 8; i++) reply(op, S.stub ? 0 : 0x20120707); }
    else if (op === 0x14) reply(op, 0, [0,0,0,0, 0, 0,0,0,0,0,0,0, 9,0,0,0, 0,0,0,0]);
    else if (op === 0x0a) { const a = le(d, 0); reply(op, a === 0x40001000 ? 9 : a === 0x60002058 ? (0x1840c8) : a === 0x60002000 ? 0 : regs[a] || 0); }
    else if (op === 0x09) { regs[le(d, 0)] = le(d, 4) & ~0x40000; reply(op); }
    else if (op === 0x06) { reply(op); S.stub = true; setTimeout(() => slip([0x4f, 0x48, 0x41, 0x49]), 5); }
    else if (op === 0xd0) { S.flash.fill(0xff); S.erased = true; reply(op); }
    else if (op === 0x10) { defl = { size: le(d, 0), at: le(d, 12), z: [] }; reply(op); }
    else if (op === 0x11) { const n = le(d, 0); let ck = 0xef; for (let i = 0; i < n; i++) ck ^= d[16 + i]; if (ck !== (le(p, 4) & 255)) { S.bad = 'checksum'; }
      defl.z.push(d.slice(16, 16 + n)); reply(op); }
    else if (op === 0x13) { const u = new Uint8Array(await new Response(new Blob(defl.z).stream().pipeThrough(new DecompressionStream('deflate'))).arrayBuffer());
      if (u.length !== defl.size) S.bad = 'size'; S.flash.set(u, defl.at); S.writes = [...(S.writes || []), [defl.at, u.length]];
      const h = window.md5hex(S.flash.slice(le(d, 0), le(d, 0) + le(d, 4))); reply(op, 0, h.match(/../g).map(x => parseInt(x, 16))); }
    else reply(op);
  }
  let chain = Promise.resolve();
  function bytes(b) {
    if (S.mode === 'run') { if (!S.fw) return; text += new TextDecoder().decode(b); if (text.includes('{"cmd":"info"}\n')) { text = ''; push(new TextEncoder().encode('boot noise\n@' + JSON.stringify({ ok: true, fw: 'ratcomms ' + S.fw, board: S.board }) + '\n')); } return; }
    for (const x of b) { if (x === 0xc0) { if (inF && q.length) { const p = q; q = []; inF = false; chain = chain.then(() => cmd(Uint8Array.from(p))); } else { inF = true; q = []; } } else if (inF) { if (x === 0xdb) esc = true; else if (esc) { q.push(x === 0xdc ? 0xc0 : 0xdb); esc = false; } else q.push(x); } }
  }
  const port = new EventTarget();
  Object.assign(port, { connected: true, readable: null, writable: null, getInfo: () => ({ usbVendorId: 0x303a, usbProductId: 0x1001 }),
    async open() { if (port.readable) throw new Error('already open'); port.readable = new ReadableStream({ start(c) { ctl = c; } }); port.writable = new WritableStream({ write: b => bytes(b) }); },
    async close() { if (port.readable.locked || port.writable.locked) throw new Error('locked'); port.readable = port.writable = null; },
    async setSignals(s) { const was = rts; if ('dataTerminalReady' in s) { if (s.dataTerminalReady) S.boot0 = true; dtr = s.dataTerminalReady; } if ('requestToSend' in s) rts = s.requestToSend;
      if (was && !rts) { S.boots++; S.stub = false; inF = false; q = []; if (S.boot0) { S.mode = 'loader'; S.boot0 = false; } else { S.mode = 'run'; if (S.writes) S.fw = window.META.version; } } },
    async getSignals() { return {}; } });
  Object.defineProperty(navigator, 'serial', { configurable: true, value: Object.assign(new EventTarget(), { requestPort: async () => port, getPorts: async () => [port] }) });
};
