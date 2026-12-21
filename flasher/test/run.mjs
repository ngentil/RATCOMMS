// Runs the built page in Chrome against a pretend board and checks what ended up on it.
// node test/run.mjs <out folder from build.mjs> [chrome path]
import puppeteer from 'puppeteer-core';
import fs from 'node:fs';
import path from 'node:path';
import http from 'node:http';
import assert from 'node:assert';
import { build } from 'esbuild';
import { md5 } from 'js-md5';
const out = path.resolve(process.argv[2]), chrome = process.argv[3] || '/usr/bin/google-chrome';
const lib = (await build({ stdin: { contents: "import {md5} from 'js-md5'; window.md5hex=x=>md5(x)", resolveDir: import.meta.dirname }, bundle: true, format: 'iife', write: false })).outputFiles[0].text;
const board = fs.readFileSync(path.join(import.meta.dirname, 'board.js'), 'utf8');
const one = fs.readdirSync(out).find(f => f.endsWith('-Flasher.html'));
const img = fs.readFileSync(path.join(out, 'flash/fw/ratcomms-esp32s3-n16r8.bin'));
const b = await puppeteer.launch({ executablePath: chrome, args: ['--no-sandbox', '--allow-file-access-from-files'] });
const web = http.createServer((q, r) => { const f = path.join(out, q.url); fs.existsSync(f) && fs.statSync(f).isFile() ? r.end(fs.readFileSync(f)) : (r.statusCode = 404, r.end()); }).listen(0);
const at = f => f.startsWith('flash/') ? `http://localhost:${web.address().port}/${f}` : 'file://' + path.join(out, f);
async function run(name, file, was, prep) {
  const p = await b.newPage();
  p.on('dialog', d => d.accept());
  p.on('pageerror', e => { throw e; });
  await p.evaluateOnNewDocument(`${lib};${board};makeBoard(${JSON.stringify(was)});S.board='esp32s3-n16r8';S.flash.fill(0x5a);`);
  const real = await b.newPage(); await real.goto(at(file)); assert(await real.evaluate(() => 'serial' in navigator && isSecureContext), 'Web Serial from a file'); await real.close();
  await p.goto(at(file));
  await p.click('#connect');
  await p.waitForSelector('#s2:not([hidden])', { timeout: 9000 });
  console.log(name, '|', await p.$eval('#found', e => e.textContent), '|', await p.$eval('#go', e => e.textContent));
  if (prep) await prep(p);
  await p.screenshot({ path: `/tmp/flash-${name}.png` });
  await p.click('#go');
  await p.waitForFunction(() => !document.getElementById('after').hidden || !document.getElementById('failed').hidden, { timeout: 90000 });
  if (await p.$eval('#failed', e => !e.hidden)) { console.log(await p.$eval('#why', e => e.textContent), await p.$eval('#log', e => e.textContent.slice(-1500))); process.exit(1); }
  console.log(name, '|', await p.$eval('#result', e => e.textContent), '|', await p.$eval('#next', e => e.textContent));
  const s = await p.evaluate(() => ({ bad: S.bad, erased: S.erased, writes: S.writes, a: md5hex(S.flash.slice(0, 0x9000)), nvs: md5hex(S.flash.slice(0x9000, 0xe000)), slot: md5hex(S.flash.slice(0xe000, 0x10000)), app: null }));
  s.app = await p.evaluate(n => md5hex(S.flash.slice(0x10000, n)), img.length);
  await p.close();
  assert(!s.bad, s.bad);
  assert.equal(s.app, md5(img.subarray(0x10000)), 'app');
  assert.equal(s.slot, md5(img.subarray(0xe000, 0x10000)), 'slot choice');
  return s;
}
const old = md5(new Uint8Array(0x5000).fill(0x5a));
let s = await run('update', one, '0.30.0');
assert(!s.erased); assert.equal(s.nvs, old, 'settings must not change'); assert.deepEqual(s.writes.map(x => x[0]), [0x10000, 0xe000]);
s = await run('fresh', one, null, p => p.select('#board', 'esp32s3-n16r8'));
assert(s.erased); assert.equal(s.a, md5(img.subarray(0, 0x9000))); assert.notEqual(s.nvs, old);
s = await run('website', 'flash/index.html', '0.30.0');
assert.equal(s.nvs, old);
await b.close(); web.close();
console.log('flasher tests passed');
