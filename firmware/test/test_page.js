// The status page's own sign-in sums, against known answers from Node's crypto. node test_page.js <script file>
const fs = require('fs'), c = require('crypto'), vm = require('vm');
const x = {}; vm.createContext(x); vm.runInContext(fs.readFileSync(process.argv[2], 'utf8'), x);
let bad = 0;
const eq = (a, b, w) => { if (a !== b) { console.log('FAIL', w, a, b); bad = 1; } };
for (const n of [0, 1, 55, 56, 63, 64, 65, 200]) {
  const m = [...c.createHash('sha256').update('x' + n).digest(), ...Array(200).fill(n)].slice(0, n);
  eq(x.hex(x.sha(m)), c.createHash('sha256').update(Buffer.from(m)).digest('hex'), 'sha ' + n);
}
const salt = '000102030405060708090a0b0c0d0e0f';
for (const p of ['correct horse', 'pässwörd', 'x'.repeat(90)])
  eq(x.hex(x.pbkdf(x.utf(p), x.unhex(salt), 4000)), c.pbkdf2Sync(p, Buffer.from(salt, 'hex'), 4000, 32, 'sha256').toString('hex'), 'pbkdf ' + p);
eq(x.hex(x.hmac(x.unhex('05'.repeat(32)), x.unhex(salt))), c.createHmac('sha256', Buffer.alloc(32, 5)).update(Buffer.from(salt, 'hex')).digest('hex'), 'hmac');
if (!bad) console.log('page sign-in tests passed');
process.exit(bad);
