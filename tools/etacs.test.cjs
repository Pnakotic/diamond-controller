'use strict';
const {compare, decodeCustom, compareDecoded} = require('./etacs.js');

// Synthetic bytes. Never copy a configuration backup into the repository.
const zero = '00'.repeat(25);
function report(hex) {
  return [
    'Diamond Controller 0.8.1',
    'Two matching reads. No changes made.',
    'Experimental · 620 → 504',
    'ETACS profile matched · 8637A644',
    'Diagnostic version · 19',
    'Software part · 8637A644-B',
    'Custom data · 25 bytes',
    hex,
    'Mirror setting · undecoded',
    'Diagnostic log',
    '21B2  504 · 61B2 · 25 bytes',
    '21B2  504 · 61B2 · matched'
  ].join('\n');
}
function check(condition, name) {
  if (!condition) throw new Error(name);
}
const a = report(zero);
const b = report('81' + '00'.repeat(23) + 'af');
check(compare(a, a.replace(/\n/g, '\r\n')).length === 0, 'Identical payloads');
const diff = compare(a, b);
check(diff.length === 2, 'Only changes');
check(diff[0].offset === 0 && diff[0].bits.join() === '0,7', 'First byte');
check(diff[1].offset === 24 && diff[1].after === 'AF', 'Last byte');
check(compare(b, report('80' + '00'.repeat(24)))[0].xor === '01', 'XOR mask');

// Decode 40 Custom fields & check Auto fold mirror at byte 3 high nibble (0xF0)
const keylessHex = '00000030' + '00'.repeat(21);
const decoded = decodeCustom(keylessHex);
check(decoded.length === 40, 'Expected 40 Custom fields');
const mirror = decoded.find(f => f.name === 'Auto fold mirror');
check(mirror && mirror.byte === 3 && mirror.mask === 0xF0 && mirror.code === 3 && mirror.label === 'OPN/CLS Keyless',
  'Mirror decode failed');
const mirrorDiff = compareDecoded(report(keylessHex), a);
check(mirrorDiff.length === 1 && mirrorDiff[0].name === 'Auto fold mirror'
  && mirrorDiff[0].beforeLabel === 'OPN/CLS Keyless' && mirrorDiff[0].afterLabel === 'Not Auto',
  'Decoded mirror diff failed');

// Support full v1.1 Variant+Custom reports, other catalog parts (e.g. 8637A645), and post-write reports
const fullV11 = [
  'Diamond Controller 1.1.0',
  'Variant and Custom reads verified. No changes made.',
  'Experimental · 620 → 504',
  'ETACS profile matched · 8637A645',
  'Diagnostic version · 21',
  'Software part · 8637A645-A',
  'Variant data · 50 bytes (CRC 1234)',
  '86'.repeat(50),
  'Variant trailer · AABBCCDD',
  'Custom data · 25 bytes (CRC 5678)',
  keylessHex,
].join('\n');
check(decodeCustom(fullV11).find(f => f.name === 'Auto fold mirror').label === 'OPN/CLS Keyless',
  'Full v1.1 multi-part report decode failed');

const postWrite = [
  'Diamond Controller 1.1.0',
  'Custom coding written and verified by read-back.',
  'Experimental · 620 → 504',
  'ETACS profile matched · 8637A645',
  'Diagnostic version · 21',
  'Software part · 8637A645-A',
  'Custom data · 25 bytes (CRC 0000)',
  zero,
].join('\n');
const postDiff = compareDecoded(fullV11, postWrite);
check(postDiff.length === 1 && postDiff[0].name === 'Auto fold mirror', 'Post-write report compare failed');

for (const bad of [
  '', a + '\n' + b, a.replace('Two matching reads.', 'Mismatch.'),
  a.replace('620', '621'), a.replace('504', '505'),
  a.replace('A644', 'A322'), a.replace('version · 19', 'version · XX'), a.replace('8637A644-B', 'BAD-SW'),
  a.replace('25 bytes', '24 bytes'), report(zero.slice(2)), report(zero + '00'),
  report('61B2' + zero), report('GG' + zero.slice(2)), a + '\n' + zero
]) {
  let rejected = false;
  try { compare(a, bad); } catch (e) { rejected = e instanceof Error; }
  check(rejected, 'Invalid report accepted: ' + bad.slice(0, 40));
}

// Regression #27: tools/compare.html reports the actual parsed payload length (8/25/32/64 bytes), not hardcoded 25
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const Etacs = require('./etacs.js');
const html = fs.readFileSync(path.join(__dirname, 'compare.html'), 'utf8');
const scripts = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)];
check(scripts.length === 1, 'Expected inline script in compare.html');
const elements = {};
for (const id of ['before', 'after', 'result', 'decode', 'compare', 'clear']) {
  elements[id] = {value: '', textContent: '', focus() {}};
}
vm.runInNewContext(scripts[0][1], {
  Etacs,
  document: {getElementById: id => elements[id]},
});

function reportOfLen(hex, byteLen) {
  return [
    'Diamond Controller 1.1.2',
    'Two matching reads. No changes made.',
    'Experimental · 620 → 504',
    'ETACS profile matched · 8637A644',
    'Diagnostic version · 19',
    'Software part · 8637A644-B',
    'Custom data · ' + byteLen + ' bytes',
    hex,
  ].join('\n');
}

for (const len of [8, 25, 32, 64]) {
  const rep = reportOfLen('AB'.repeat(len), len);
  elements.before.value = rep;
  elements.after.value = rep;
  elements.compare.onclick();
  check(elements.result.textContent === 'All ' + len + ' bytes match. No change observed.',
    'compare.html reported wrong matching byte count for ' + len + ' bytes: ' + elements.result.textContent);
}
elements.before.value = reportOfLen('00'.repeat(8), 8);
elements.after.value = reportOfLen('00'.repeat(32), 32);
elements.compare.onclick();
check(elements.result.textContent.includes('8 vs 32'),
  'compare.html did not surface unequal length error: ' + elements.result.textContent);

console.log('ETACS comparison and decode tests passed.');
