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

// v1.3.0: .kon/.cuf CRC-16/X25 codec, 172-field Variant decoding (incl. u16 Tire circumference), and compareBank
function encodeSyntheticCodingFile(vin, part, hex, opts = {}) {
  const buf = Buffer.alloc(1233, 0x20);
  buf[0] = 0xEF; buf[1] = 0xBB; buf[2] = 0xBF;
  buf.write(vin, 5, 'ascii');
  buf.write('2026/12/28 12:00:00', 83, 'ascii');
  buf.write('23030103000000D82', 135, 'ascii');
  buf.write(part, 165, 'ascii');
  buf.write(hex, 203, 'ascii');
  buf.write(opts.secondHex || hex, 715, 'ascii');
  buf.write(opts.crc || Etacs.crc16(hex), 1227, 'ascii');
  return opts.noBom ? buf.subarray(3) : buf;
}

check(Etacs.VARIANT_FIELDS.length === 172, 'Expected 172 Variant fields, got ' + Etacs.VARIANT_FIELDS.length);

// Build 50-byte synthetic Variant payload: byte 0 = 0x86 (ASX/RVR/OUTLND S), bytes 7-8 = 0x0822 (2082mm tire), byte 10 = 0x01 (Normal DRL)
const varBytesA = new Array(50).fill(0);
varBytesA[0] = 0x86;
varBytesA[2] = 0x23; // EUR (3) + 6MT (2)
varBytesA[7] = 0x08; varBytesA[8] = 0x22; // 2082 mm
varBytesA[10] = 0x01; // Normal DRL
const varHexA = varBytesA.map(b => b.toString(16).toUpperCase().padStart(2, '0')).join('');
const varBytesB = varBytesA.slice();
varBytesB[10] = 0x02; // Dimming DRL
const varHexB = varBytesB.map(b => b.toString(16).toUpperCase().padStart(2, '0')).join('');

const konA = encodeSyntheticCodingFile('JMBXNGA2WCZ000001', '8637A644', varHexA);
const konB = encodeSyntheticCodingFile('JMBXNGA2WCZ000001', '8637A644', varHexB, {noBom: true});
check(Etacs.looksLikeCodingFile(konA) && Etacs.looksLikeCodingFile(konB), 'Must recognize .kon with/without BOM');

const decKonA = Etacs.decodeCodingFile(konA, 'backupA.kon');
check(decKonA.bank === 'VARIANT' && decKonA.part === '8637A644' && decKonA.supportedPart
  && decKonA.integrityValid && decKonA.copiesMatch && decKonA.crcValid
  && decKonA.maskedVin === 'JMBXNGA2WCZ******', 'Valid .kon decode failed');

const varDecoded = Etacs.decodeVariant(konA);
check(varDecoded.length === 172, 'Expected 172 decoded Variant entries');
check(varDecoded.find(f => f.name === 'Vehicle line').label === 'ASX/RVR/OUTLND S', 'Vehicle line decode failed');
check(varDecoded.find(f => f.name === 'Tire circumference').label === '2082mm', 'u16 Tire circumference decode failed');
check(varDecoded.find(f => f.name === 'DRL type').label === 'Normal DRL', 'DRL type decode failed');

// Damaged .kon (bad CRC and copy mismatch) must flag integrityValid = false
const badCrcKon = encodeSyntheticCodingFile('JMBXNGA2WCZ000001', '8637A644', varHexA, {crc: 'DEAD'});
check(!Etacs.decodeCodingFile(badCrcKon, 'bad.kon').integrityValid, 'Bad CRC .kon must fail integrity');
const mismatchCopyKon = encodeSyntheticCodingFile('JMBXNGA2WCZ000001', '8637A644', varHexA, {secondHex: varHexB});
const decMismatch = Etacs.decodeCodingFile(mismatchCopyKon, 'mismatch.kon');
check(!decMismatch.copiesMatch && !decMismatch.integrityValid, 'Copy mismatch .kon must fail integrity');

// Variant bank diff
const varCmp = Etacs.compareBank('VARIANT', decKonA.bytes, Etacs.decodeCodingFile(konB, 'backupB.kon').bytes);
check(varCmp.rawChanges.length === 1 && varCmp.decodedChanges.length === 1
  && varCmp.decodedChanges[0].name === 'DRL type'
  && varCmp.decodedChanges[0].beforeLabel === 'Normal DRL'
  && varCmp.decodedChanges[0].afterLabel === 'Dimming DRL', 'Variant bank diff failed');

// Simulated-DOM compare.html handles pasted .kon files directly
elements.before.value = konA.toString('utf8');
elements.after.value = konB.toString('utf8');
elements.compare.onclick();
check(elements.result.textContent.includes('DRL type') && elements.result.textContent.includes('Dimming DRL'),
  'compare.html .kon comparison failed: ' + elements.result.textContent);

console.log('ETACS comparison, .kon/.cuf CRC, and 172-field Variant decode tests passed.');
