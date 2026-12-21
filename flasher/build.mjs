// Builds the flasher.  node build.mjs <folder with ratcomms-*.bin> <firmware version> <out folder> [Ratcomms or Ratwire]
//   out/flash/index.html + out/flash/fw/*.bin   for the website (GitHub Pages)
//   out/<name>-Flasher.html                     one file with the firmware inside: opens straight from a computer, no internet needed
import { build } from 'esbuild';
import { md5 } from 'js-md5';
import fs from 'node:fs';
import zlib from 'node:zlib';
import path from 'node:path';
const [fw, version, out, name = 'Ratcomms'] = process.argv.slice(2), here = import.meta.dirname;
const js = (await build({ entryPoints: [path.join(here, 'main.js')], bundle: true, minify: true, format: 'iife', platform: 'browser', target: 'chrome100', write: false })).outputFiles[0].text;
const files = fs.readdirSync(fw).filter(f => /^ratcomms-.*\.bin$/.test(f) && !f.endsWith('-app.bin'));
const want = [...fs.readFileSync(path.join(here, 'main.js'), 'utf8').matchAll(/^  \['[^']+', '([^']+)', '/gm)].map(m => m[1]);
for (const w of want) if (!files.includes(`ratcomms-${w}.bin`)) throw new Error('no firmware for ' + w);
const meta = { version, md5: {} }, inside = {};
fs.mkdirSync(path.join(out, 'flash/fw'), { recursive: true });
for (const w of want) {
  const d = fs.readFileSync(path.join(fw, `ratcomms-${w}.bin`));
  if (d[0] !== 0xe9 || d[0x10000] !== 0xe9) throw new Error(w + ' is not a full image');
  meta.md5[w] = md5(d);
  inside[w] = zlib.gzipSync(d, { level: 9 }).toString('base64');
  fs.copyFileSync(path.join(fw, `ratcomms-${w}.bin`), path.join(out, `flash/fw/ratcomms-${w}.bin`));
}
const page = fs.readFileSync(path.join(here, 'page.html'), 'utf8').replaceAll('{{NAME}}', name), safe = js.replaceAll('</script', '<\\/script');
const make = extra => page.replace('<!--META-->', () => `<script>window.META=${JSON.stringify(meta)};${extra}</script>`).replace('/*MAIN*/', () => safe);
fs.writeFileSync(path.join(out, 'flash/index.html'), make(''));
fs.writeFileSync(path.join(out, name + '-Flasher.html'), make(`window.FW=${JSON.stringify(inside)}`));
console.log(want.length + ' boards, firmware ' + version);
