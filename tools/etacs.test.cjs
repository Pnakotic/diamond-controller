'use strict';
const {compare} = require('./etacs.js');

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
for (const bad of [
  '', a + '\n' + b, a.replace('Two matching reads.', 'Mismatch.'),
  a.replace('620', '621'), a.replace('504', '505'),
  a.replace('A644', 'A645'), a.replace('19', '20'), a.replace('-B', '-C'),
  a.replace('25 bytes', '24 bytes'), report(zero.slice(2)), report(zero + '00'),
  report('61B2' + zero), report('GG' + zero.slice(2)), a + '\n' + zero
]) {
  let rejected = false;
  try { compare(a, bad); } catch (e) { rejected = e instanceof Error; }
  check(rejected, 'Invalid report accepted');
}
console.log('ETACS comparison tests passed.');
