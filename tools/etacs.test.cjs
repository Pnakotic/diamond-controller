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
for (const id of ['before', 'after', 'result', 'decode', 'compare', 'clear', 'bank', 'filter', 'fileBefore', 'fileAfter']) {
  elements[id] = {value: id === 'bank' ? 'AUTO' : '', textContent: '', files: [], focus() {}};
}
class FakeFileReader {
  readAsArrayBuffer(file) {
    this.result = file.bytes.buffer.slice(file.bytes.byteOffset, file.bytes.byteOffset + file.bytes.byteLength);
    if (this.onload) this.onload();
  }
}
vm.runInNewContext(scripts[0][1], {
  Etacs,
  FileReader: FakeFileReader,
  TextDecoder,
  Uint8Array,
  document: {getElementById: id => elements[id]},
});

function reportOfLen(hex, byteLen, opts = {}) {
  const crcPart = opts.noCrc ? '' : ' (CRC ' + (opts.crc || Etacs.crc16(hex)) + ')';
  const part = opts.part || '8637A644';
  return [
    'Diamond Controller 1.1.2',
    'Two matching reads. No changes made.',
    'Experimental · 620 → 504',
    'ETACS profile matched · ' + part,
    'Diagnostic version · 19',
    'Software part · ' + part + '-B',
    'Custom data · ' + byteLen + ' bytes' + crcPart,
    hex,
  ].join('\n');
}

function variantOnlyReport(hex, opts = {}) {
  const crcPart = opts.noCrc ? '' : ' (CRC ' + (opts.crc || Etacs.crc16(hex)) + ')';
  const part = opts.part || '8637A644';
  return [
    'Diamond Controller 1.3.0',
    'Partial ETACS coding read. No changes made.',
    'Experimental · 620 → 504',
    'ETACS profile matched · ' + part,
    'Diagnostic version · 19',
    'Software part · ' + part + '-B',
    'Variant data · ' + (hex.length / 2) + ' bytes' + crcPart,
    hex,
  ].join('\n');
}

for (const len of [8, 25, 32, 64]) {
  const rep = reportOfLen('AB'.repeat(len), len);
  elements.bank.value = 'AUTO';
  elements.before.value = rep;
  elements.after.value = rep;
  elements.compare.onclick();
  check(elements.result.textContent === 'All ' + len + ' CUSTOM bytes match. No change observed.',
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
elements.clear.onclick();
elements.bank.value = 'AUTO';
elements.before.value = konA.toString('utf8');
elements.after.value = konB.toString('utf8');
elements.compare.onclick();
check(elements.result.textContent.includes('DRL type') && elements.result.textContent.includes('Dimming DRL'),
  'compare.html .kon comparison failed: ' + elements.result.textContent);

// =========================================================================
// Regression #73: Offline Compare integrity & part warnings on equal/unequal
// payloads, CRC mismatch vs missing CRC vs copy disagreement, duplicate blocks
// =========================================================================

// #73 Repro 1 & 2: Two .cuf files with equal 25 zero primary bytes, parts 8637A644 vs 8637A645,
// redundant copy damaged on second file -> BOTH warnings MUST appear even though primary bytes match.
const cufZeroOk = encodeSyntheticCodingFile('JMBXNGA2WCZ000001', '8637A644', zero);
const cufZeroBadCopy = encodeSyntheticCodingFile('JMBXNGA2WCZ000002', '8637A645', zero, {secondHex: keylessHex});
elements.clear.onclick();
elements.bank.value = 'AUTO';
elements.fileBefore.files = [{name: 'ok.cuf', bytes: cufZeroOk}];
elements.fileBefore.onchange();
elements.fileAfter.files = [{name: 'badcopy.cuf', bytes: cufZeroBadCopy}];
elements.fileAfter.onchange();
check(elements.after.value.includes('Redundant copy disagrees'),
  '#73 file load indicator must flag copy disagreement: ' + elements.after.value);
elements.compare.onclick();
check(elements.result.textContent.includes('Redundant copy disagrees')
  && elements.result.textContent.includes('Different ETACS part numbers (8637A644 vs 8637A645)')
  && elements.result.textContent.includes('All 25 CUSTOM bytes match'),
  '#73 Compare hid copy/part warnings on equal primary bytes: ' + elements.result.textContent);

// Unequal damaged .cuf with different parts through both Decode and Compare
const cufKeylessBadCrc = encodeSyntheticCodingFile('JMBXNGA2WCZ000002', '8637A645', keylessHex, {crc: 'DEAD'});
elements.clear.onclick();
elements.fileBefore.files = [{name: 'badcrc.cuf', bytes: cufKeylessBadCrc}];
elements.fileBefore.onchange();
elements.decode.onclick();
check(elements.result.textContent.includes('CRC mismatch (declared DEAD'),
  '#73 Decode failed to flag bad .cuf CRC: ' + elements.result.textContent);
elements.fileAfter.files = [{name: 'ok.cuf', bytes: cufZeroOk}];
elements.fileAfter.onchange();
elements.compare.onclick();
check(elements.result.textContent.includes('CRC mismatch (declared DEAD')
  && elements.result.textContent.includes('Different ETACS part numbers (8637A645 vs 8637A644)')
  && elements.result.textContent.includes('Auto fold mirror'),
  '#73 Compare on unequal damaged .cuf failed: ' + elements.result.textContent);

// #73 Repro 3a: Equal pasted Custom reports with declared CRC FFFF instead of C996 -> BOTH Decode & Compare warn
const badCrcRep = reportOfLen(zero, 25, {crc: 'FFFF'});
elements.clear.onclick();
elements.before.value = badCrcRep;
elements.after.value = badCrcRep;
elements.decode.onclick();
check(elements.result.textContent.includes('CRC mismatch (declared FFFF, computed C996)'),
  '#73 Decode must report CRC mismatch on pasted report: ' + elements.result.textContent);
elements.compare.onclick();
check(elements.result.textContent.includes('WARNING (Before): CUSTOM CRC mismatch (declared FFFF, computed C996)')
  && elements.result.textContent.includes('WARNING (After): CUSTOM CRC mismatch (declared FFFF, computed C996)')
  && elements.result.textContent.includes('All 25 CUSTOM bytes match'),
  '#73 Compare must report CRC mismatch on equal pasted reports: ' + elements.result.textContent);

// #73: Missing CRC is distinguished from CRC mismatch and copy disagreement
const noCrcRep = reportOfLen(zero, 25, {noCrc: true});
elements.clear.onclick();
elements.before.value = noCrcRep;
elements.after.value = noCrcRep;
elements.decode.onclick();
check(elements.result.textContent.includes('UNVERIFIED: Missing CRC')
  && !elements.result.textContent.includes('CRC mismatch'),
  '#73 Decode must distinguish missing CRC from CRC mismatch: ' + elements.result.textContent);
elements.compare.onclick();
check(elements.result.textContent.includes('UNVERIFIED (Before): Missing CRC')
  && elements.result.textContent.includes('All 25 CUSTOM bytes match'),
  '#73 Compare must distinguish missing CRC on equal reports: ' + elements.result.textContent);

// #73 Repro 3b: Duplicate conflicting Custom block rejected by BOTH Decode and Compare
const dupCustomRep = reportOfLen(zero, 25) + '\nCustom data · 25 bytes (CRC ' + Etacs.crc16(keylessHex) + ')\n' + keylessHex;
elements.clear.onclick();
elements.before.value = dupCustomRep;
elements.after.value = reportOfLen(zero, 25);
elements.decode.onclick();
check(elements.result.textContent.includes('duplicate Custom data block'),
  '#73 Decode must reject duplicate Custom block: ' + elements.result.textContent);
elements.compare.onclick();
check(elements.result.textContent.includes('duplicate Custom data block'),
  '#73 Compare must reject duplicate Custom block: ' + elements.result.textContent);

// =========================================================================
// Regression #80: Offline Compare pasted raw hex in Auto/Custom/Variant modes,
// Variant-only reports, mixed file/paste comparisons, and malformed reports
// =========================================================================

// #80 Repro 1 & 2: Pasted 25-byte raw hex in Auto and Custom modes
for (const mode of ['AUTO', 'CUSTOM']) {
  elements.clear.onclick();
  elements.bank.value = mode;
  elements.before.value = zero;
  elements.after.value = keylessHex;
  elements.compare.onclick();
  check(elements.result.textContent.includes('UNVERIFIED (Before): Unverified raw hex')
    && elements.result.textContent.includes('Auto fold mirror · Not Auto → OPN/CLS Keyless')
    && elements.result.textContent.includes('Byte 3   00 → 30'),
    '#80 raw hex compare failed in ' + mode + ' mode: ' + elements.result.textContent);
}

// #80: Explicit bank selection for ambiguous 50-byte raw hex (AUTO -> VARIANT, explicit CUSTOM -> CUSTOM)
const raw50A = varHexA;
const raw50B = varHexB;
elements.clear.onclick();
elements.bank.value = 'AUTO';
elements.before.value = raw50A;
elements.after.value = raw50B;
elements.compare.onclick();
check(elements.result.textContent.includes('Decoded VARIANT setting changes')
  && elements.result.textContent.includes('DRL type'),
  '#80 50-byte raw hex AUTO should compare as VARIANT: ' + elements.result.textContent);
elements.bank.value = 'CUSTOM';
elements.compare.onclick();
check(elements.result.textContent.includes('Raw byte changes (1)')
  && elements.result.textContent.includes('UNVERIFIED'),
  '#80 explicit CUSTOM bank on 50-byte raw hex failed: ' + elements.result.textContent);

// #80: Variant-only report works in AUTO and VARIANT modes
elements.clear.onclick();
elements.bank.value = 'AUTO';
elements.before.value = variantOnlyReport(varHexA);
elements.after.value = variantOnlyReport(varHexB);
elements.compare.onclick();
check(elements.result.textContent.includes('DRL type · Normal DRL → Dimming DRL')
  && !elements.result.textContent.includes('WARNING') && !elements.result.textContent.includes('UNVERIFIED'),
  '#80 Variant-only report compare failed: ' + elements.result.textContent);

// #80: Mixed file (.cuf) + pasted report comparison
elements.clear.onclick();
elements.bank.value = 'AUTO';
elements.fileBefore.files = [{name: 'backup.cuf', bytes: cufZeroOk}];
elements.fileBefore.onchange();
elements.after.value = reportOfLen(keylessHex, 25);
elements.compare.onclick();
check(elements.result.textContent.includes('Auto fold mirror · Not Auto → OPN/CLS Keyless')
  && !elements.result.textContent.includes('WARNING'),
  '#80 mixed .cuf file + pasted report compare failed: ' + elements.result.textContent);

// #80: Malformed report is still strictly rejected by both Decode and Compare
const malformedRep = reportOfLen(zero, 25).replace('Two matching reads.', 'Mismatch.');
elements.clear.onclick();
elements.bank.value = 'AUTO';
elements.before.value = malformedRep;
elements.after.value = reportOfLen(zero, 25);
elements.decode.onclick();
check(elements.result.textContent.includes('verified read/write status'),
  '#80 Decode must reject malformed report: ' + elements.result.textContent);
elements.compare.onclick();
check(elements.result.textContent.includes('verified read/write status'),
  '#80 Compare must reject malformed report: ' + elements.result.textContent);

// #218: Multi-line text report whose hex spans byte offset 200 must NOT be classified as a .kon/.cuf coding file
const multiLineReport = [
  'Diamond Controller 1.5.0',
  'Variant and Custom reads verified. No changes made.',
  'Experimental · 620 → 504',
  'ETACS profile matched · 8637A644',
  'Diagnostic version · 19',
  'Software part · 8637A644-B',
  'Variant data · 50 bytes (CRC ' + Etacs.crc16(varHexA) + ')',
  varHexA,
  'Custom data · 25 bytes (CRC ' + Etacs.crc16(zero) + ')',
  zero,
  'Notes: ' + 'x'.repeat(1300),
].join('\n');
check(multiLineReport.length > 1500, '#218 fixture should exceed 1500 bytes');
check(!Etacs.looksLikeCodingFile(multiLineReport), '#218 multi-line report must not look like coding file');
const parsedMulti = Etacs.parseInput(multiLineReport);
check(parsedMulti.sourceType === 'report' && parsedMulti.integrityValid && parsedMulti.part === '8637A644',
  '#218 multi-line report must parse cleanly as report: ' + JSON.stringify(parsedMulti));

// #219(1): compareDecoded must throw on unequal Custom payload lengths in both directions
let threw219a = false;
try { Etacs.compareDecoded('00'.repeat(25), '00'.repeat(8)); } catch (e) { threw219a = /lengths differ/i.test(e.message); }
let threw219b = false;
try { Etacs.compareDecoded('00'.repeat(8), '00'.repeat(25)); } catch (e) { threw219b = /lengths differ/i.test(e.message); }
check(threw219a && threw219b, '#219 compareDecoded must reject unequal Custom lengths');

// #219(2): parseReportStructured aggregates Variant & Custom CRC mismatches; integrityForBank fails absent bank
const dualReportBadVar = [
  'Diamond Controller 1.5.0',
  'Variant and Custom reads verified. No changes made.',
  'Experimental · 620 → 504',
  'ETACS profile matched · 8637A644',
  'Diagnostic version · 19',
  'Software part · 8637A644-B',
  'Variant data · 50 bytes (CRC DEAD)',
  varHexA,
  'Custom data · 25 bytes (CRC ' + Etacs.crc16(zero) + ')',
  zero,
].join('\n');
const parsedDualBad = Etacs.parseInput(dualReportBadVar);
check(parsedDualBad.integrityStatus === 'FAILED' && !parsedDualBad.integrityValid
  && parsedDualBad.integrityIssues.some(i => i.includes('VARIANT CRC mismatch')),
  '#219 Variant CRC mismatch must fail overall report integrity: ' + JSON.stringify(parsedDualBad));
const varOnlyParsed = Etacs.parseInput(variantOnlyReport(varHexA));
const absentCustom = Etacs.integrityForBank(varOnlyParsed, 'CUSTOM');
check(absentCustom.status === 'FAILED' && absentCustom.issues.some(i => /absent/i.test(i)),
  '#219 integrityForBank must FAIL for absent bank: ' + JSON.stringify(absentCustom));

// #219(3): compare.html Compare must warn on unsupported ETACS part numbers (e.g., 8637A322)
const unsupKonA = encodeSyntheticCodingFile('JMBXNGA2WCZ000001', '8637A322', varHexA);
const unsupKonB = encodeSyntheticCodingFile('JMBXNGA2WCZ000001', '8637A322', varHexB);
elements.clear.onclick();
elements.bank.value = 'AUTO';
elements.fileBefore.files = [{name: 'a.kon', bytes: unsupKonA}];
elements.fileBefore.onchange();
elements.fileAfter.files = [{name: 'b.kon', bytes: unsupKonB}];
elements.fileAfter.onchange();
elements.compare.onclick();
check(elements.result.textContent.includes('WARNING (Before): Unsupported ETACS part 8637A322')
  && elements.result.textContent.includes('WARNING (After): Unsupported ETACS part 8637A322'),
  '#219 compare.html must show unsupported-part warning on Compare: ' + elements.result.textContent);

// #261: Valid-CRC .kon/.cuf with empty ETACS part number must still emit inspection-only & mismatch warnings
const blankPartKonA = encodeSyntheticCodingFile('JMBXNGA2WCZ000001', '', varHexA);
const blankPartKonB = encodeSyntheticCodingFile('JMBXNGA2WCZ000001', '', varHexB);
const decBlank = Etacs.decodeCodingFile(blankPartKonA, 'blank.kon');
check(decBlank.sourceType === 'coding_file' && decBlank.part === '' && !decBlank.supportedPart && decBlank.integrityValid,
  '#261 fixture must decode as valid-CRC coding_file with empty part');

elements.clear.onclick();
elements.bank.value = 'AUTO';
elements.fileBefore.files = [{name: 'blank.kon', bytes: blankPartKonA}];
elements.fileBefore.onchange();
elements.decode.onclick();
check(elements.result.textContent.includes('ETACS part: (MISSING — UNSUPPORTED / inspection only)'),
  '#261 Decode must warn on missing ETACS part: ' + elements.result.textContent);

elements.fileAfter.files = [{name: 'blank2.kon', bytes: blankPartKonB}];
elements.fileAfter.onchange();
elements.compare.onclick();
check(elements.result.textContent.includes('WARNING (Before): Missing ETACS part number')
  && elements.result.textContent.includes('WARNING (After): Missing ETACS part number'),
  '#261 Compare must warn on missing ETACS part for both files: ' + elements.result.textContent);

elements.clear.onclick();
elements.bank.value = 'AUTO';
elements.fileBefore.files = [{name: 'known.kon', bytes: konA}];
elements.fileBefore.onchange();
elements.fileAfter.files = [{name: 'blank.kon', bytes: blankPartKonA}];
elements.fileAfter.onchange();
elements.compare.onclick();
check(elements.result.textContent.includes('WARNING (After): Missing ETACS part number')
  && elements.result.textContent.includes('WARNING: ETACS part number mismatch (8637A644 vs missing)'),
  '#261 Compare must warn on known vs missing ETACS part mismatch: ' + elements.result.textContent);

console.log('ETACS comparison, .kon/.cuf CRC, 172-field Variant, and #73/#80/#218/#219/#261 audit tests passed.');
