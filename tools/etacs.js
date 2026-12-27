// Compare and decode exported Diamond Controller ETACS reports locally. No vehicle transport.
'use strict';

const Etacs = (() => {
  // 8637A640-8637A647 ETACS family Custom coding (21 B2 -> 61 B2) field definitions.
  const CUSTOM_FIELDS = [
    {byte: 0, mask: 0x0F, name: 'Turn power source', values: {0: 'ACC or IG1', 1: 'IG1', 15: 'Cannot select'}},
    {byte: 0, mask: 0xF0, name: 'Comfort flasher', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 1, mask: 0x0F, name: 'Hazard answer back', values: {0: 'Lock:1, Unlock:2', 1: 'Lock:1, Unlock:0', 2: 'Lock:0, Unlock:2', 3: 'Lock:2, Unlock:1', 4: 'Lock:0, Unlock:1', 5: 'Lock:2, Unlock:0', 6: 'Lock:0, Unlock:0', 15: 'Cannot select'}},
    {byte: 1, mask: 0xF0, name: 'Front wiper operation', values: {0: 'Normal INT', 1: 'Variable INT', 2: 'Speed Sensitive', 3: 'Rain Sensitive', 15: 'Cannot select'}},
    {byte: 2, mask: 0x0F, name: 'Front/rear wiper washer', values: {0: 'Only Washer', 1: 'Washer&Wiper', 2: 'With after wipe', 15: 'Cannot select'}},
    {byte: 2, mask: 0xF0, name: 'Intermittent time of rear wiper', values: {0: '0 sec', 1: '4 sec', 2: '8 sec', 3: '16 sec', 15: 'Cannot select'}},
    {byte: 3, mask: 0x0F, name: 'Rear wiper Low speed mode', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 3, mask: 0xF0, name: 'Auto fold mirror', values: {0: 'Not Auto', 1: 'Open Vehicle SPD', 2: 'Open/Close by IG', 3: 'OPN/CLS Keyless', 15: 'Cannot select'}},
    {byte: 4, mask: 0x0F, name: 'Sensitivity for auto lamp', values: {0: 'Level1 bright', 1: 'Level2 bright', 2: 'Level3', 3: 'Level4 dark', 4: 'Level5 dark', 15: 'Cannot select'}},
    {byte: 4, mask: 0xF0, name: 'Auto lamp linked wiper', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 5, mask: 0x0F, name: 'Room lamp delay timer with door', values: {0: '0 sec', 1: '7.5 sec', 2: '15 sec', 3: '30 sec', 4: '60 sec', 5: '120 sec', 6: '180 sec', 15: 'Cannot select'}},
    {byte: 5, mask: 0xF0, name: 'Head lamp auto cut customize', values: {0: 'Disable', 1: 'Enable (A-spec.)', 2: 'Enable (B-spec.)', 3: 'Enable (C-spec.)', 4: 'Enable (D-spec)', 5: 'Enable (E-spec)', 15: 'Cannot select'}},
    {byte: 6, mask: 0x0F, name: 'Interior lamp auto cut timer', values: {0: 'Disable', 1: '3min', 2: '30min', 3: '60min', 15: 'Cannot select'}},
    {byte: 6, mask: 0xF0, name: 'Auto door lock by vehicle speed', values: {0: 'Disable', 1: 'Relock', 2: 'Not relock', 15: 'Cannot select'}},
    {byte: 7, mask: 0xF0, name: 'Auto door unlock', values: {0: 'Disable', 1: 'Always(P pos)', 2: 'P/W unlock (P)', 3: 'Always(Lock pos)', 4: 'P/W unlock(Lock)', 15: 'Cannot select'}},
    {byte: 8, mask: 0x0F, name: 'Door unlock mode', values: {0: 'All Doors Unlock', 1: 'Dr door Unlock', 15: 'Cannot select'}},
    {byte: 8, mask: 0xF0, name: 'Power Door Unlock by Knob', values: {0: 'Enable', 1: 'Disable', 15: 'Cannot select'}},
    {byte: 9, mask: 0x0F, name: 'Deadlock Button Operation', values: {0: 'Twice', 1: 'Once', 15: 'Cannot select'}},
    {byte: 9, mask: 0xF0, name: 'Horn chirp by keyless', values: {0: 'Not sound horn', 1: 'Lock any time', 2: 'Lock/auto ON', 3: 'W lock any time', 15: 'Cannot select'}},
    {byte: 10, mask: 0x0F, name: 'Buzzer answer back', values: {0: 'Not sound buzzer', 1: 'At KOS', 2: 'At keyless', 3: 'At Both', 15: 'Cannot select'}},
    {byte: 10, mask: 0xF0, name: 'Timer lock timer', values: {0: '30 sec', 1: '60 sec', 2: '120 sec', 3: '180 sec', 15: 'Cannot select'}},
    {byte: 11, mask: 0x0F, name: 'Alarm', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 11, mask: 0xF0, name: 'Power window key off timer', values: {0: '0 sec', 1: '30 sec', 2: '180 sec', 3: '600 sec', 15: 'Cannot select'}},
    {byte: 12, mask: 0x0F, name: 'Duration of pre-alarm', values: {0: '10 sec', 1: '6 sec', 15: 'Cannot select'}},
    {byte: 12, mask: 0xF0, name: 'Multi mode', values: {0: 'Disable', 1: 'P/W:O&C, D/M:O&C', 2: 'P/W:O&C', 3: 'P/W:C, D/M:O&C', 4: 'D/M:O&C', 5: 'P/W:C', 15: 'Cannot select'}},
    {byte: 13, mask: 0x0F, name: 'Panic alarm switch', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 13, mask: 0xF0, name: 'Duration of horn chirp', values: {0: 'Short', 1: 'Long', 15: 'Cannot select'}},
    {byte: 14, mask: 0xF0, name: 'KOS key detect out from window', values: {0: 'Enable', 1: 'Disable', 15: 'Cannot select'}},
    {byte: 15, mask: 0x0F, name: 'KOS feature', values: {0: 'Both enable', 1: 'DoorEntry enable', 2: 'ENG start enable', 3: 'Both disable', 15: 'Cannot select'}},
    {byte: 15, mask: 0xF0, name: 'KOS unlock disable time', values: {0: '0 sec', 1: '3 sec', 2: '5 sec', 15: 'Cannot select'}},
    {byte: 16, mask: 0x0F, name: 'Remote ENG starter answer back', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 16, mask: 0xF0, name: 'P/W down operation after IG OFF', values: {0: 'Enable', 1: 'Disable', 15: 'Cannot select'}},
    {byte: 17, mask: 0x0F, name: 'P/W main SW during P/W locked', values: {0: 'Enable', 1: 'Disable', 15: 'Cannot select'}},
    {byte: 17, mask: 0xF0, name: 'ACC power auto cut', values: {0: 'Disable', 1: '30min', 2: '60min', 15: 'Cannot select'}},
    {byte: 18, mask: 0xF0, name: 'Comfort flasher switch time', values: {0: 'Normal', 1: 'Long', 15: 'Cannot select'}},
    {byte: 19, mask: 0xF0, name: 'Inteligent/Comfort washer custom', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 20, mask: 0x0F, name: 'Interior illumination control', values: {0: 'Same EXT lights', 1: 'Independe.Normal', 2: 'Independent late', 15: 'Cannot select'}},
    {byte: 20, mask: 0xF0, name: 'Coming home light', values: {0: 'Disable', 1: '15 sec', 2: '30 sec', 3: '60 sec', 4: '180 sec', 15: 'Cannot select'}},
    {byte: 21, mask: 0x0F, name: 'Welcome light', values: {0: 'Disable', 1: 'Small lamp', 2: 'Head lamp', 15: 'Cannot select'}},
    {byte: 22, mask: 0x0F, name: 'Rear wiper(linked reverse gear)', values: {0: 'Enable(R wip.ON)', 1: 'Enable(R/F wip.)', 15: 'Cannot select'}},
  ];

  const SUPPORTED_PARTS = new Set([
    '8637A640', '8637A641', '8637A642', '8637A643', '8637A644',
    '8637A645', '8637A646', '8637A647', '8637A914', '8637A915', '8637A920'
  ]);

  function parse(report) {
    const lines = report.replace(/\r\n?/g, '\n').split('\n').map(line => line.trim());
    function field(prefix, expected) {
      const matches = lines.filter(line => line.startsWith(prefix));
      if (matches.length !== 1 || !expected.test(matches[0])) {
        throw new Error('Missing, duplicate or unexpected field — ' + prefix);
      }
      return matches[0];
    }
    const statusOk = lines.some(line =>
      /^(Two matching reads\. No changes made\.|Variant and Custom reads verified\. No changes made\.|Partial ETACS coding read\. No changes made\.|Custom coding written and verified by read-back\.|Custom coding accepted \(7B B2\).*|Variant written.*ETACS rebooted.*|ETACS already has these (Custom|Variant) settings\. No write needed\.)$/.test(line)
    );
    if (!statusOk) {
      throw new Error('Missing, duplicate or unexpected field — verified read/write status');
    }
    field('Experimental', /^Experimental\s*·\s*620\s*→\s*504$/);
    const partLine = field('ETACS profile', /^ETACS profile matched\s*·\s*(8637[A-Z][0-9]{3})$/);
    const part = partLine.match(/(8637[A-Z][0-9]{3})$/)[1];
    if (!SUPPORTED_PARTS.has(part)) {
      throw new Error('Unsupported ETACS part — ' + part);
    }
    field('Diagnostic version', /^Diagnostic version\s*·\s*[0-9]{1,5}$/);
    field('Software part', /^Software part\s*·\s*(8637[A-Z][0-9]{3}(?:-[A-Z0-9]+)?|unavailable)$/);
    const customHeader = field('Custom data', /^Custom data\s*·\s*([0-9]+) bytes(?:\s*\(CRC [0-9A-F]{4}\))?$/i);
    const declaredBytes = parseInt(customHeader.match(/([0-9]+) bytes/i)[1], 10);
    if (declaredBytes < 8 || declaredBytes > 64) {
      throw new Error('Unexpected Custom byte length — ' + declaredBytes);
    }
    const start = lines.findIndex(line => line.startsWith('Custom data'));
    const hex = lines[start + 1] || '';
    const hexPattern = new RegExp('^[\\da-f]{' + (declaredBytes * 2) + '}$', 'i');
    if (!hexPattern.test(hex)) {
      throw new Error('Expected a ' + declaredBytes + '-byte hex line immediately after Custom data.');
    }
    const strayHex = lines.some((line, idx) =>
      idx !== start + 1
      && /^[\da-f]{16,}$/i.test(line)
      && !(idx > 0 && lines[idx - 1].startsWith('Variant data'))
    );
    if (strayHex) {
      throw new Error('Unexpected extra raw hex line in report.');
    }
    return hex.match(/../g).map(pair => parseInt(pair, 16));
  }

  function parseHexOrReport(input) {
    const compact = String(input || '').replace(/\s+/g, '');
    if (/^[\da-f]{16,128}$/i.test(compact) && compact.length % 2 === 0) {
      return compact.match(/../g).map(pair => parseInt(pair, 16));
    }
    return parse(String(input || ''));
  }

  function readField(field, bytes) {
    const shift = field.mask === 0xF0 ? 4 : 0;
    const code = (bytes[field.byte] & field.mask) >>> shift;
    const label = Object.prototype.hasOwnProperty.call(field.values, code)
      ? field.values[code]
      : 'Unknown (0x' + code.toString(16).toUpperCase().padStart(2, '0') + ')';
    return {
      byte: field.byte,
      mask: field.mask,
      name: field.name,
      code,
      label,
    };
  }

  function decodeCustom(bytesOrReport) {
    const bytes = Array.isArray(bytesOrReport) ? bytesOrReport : parseHexOrReport(bytesOrReport);
    return CUSTOM_FIELDS.filter(f => f.byte < bytes.length).map(f => readField(f, bytes));
  }

  function compare(before, after) {
    const a = parse(before);
    const b = parse(after);
    if (a.length !== b.length) {
      throw new Error('Custom payload lengths differ (' + a.length + ' vs ' + b.length + ' bytes).');
    }
    const hex = n => n.toString(16).toUpperCase().padStart(2, '0');
    const changes = [];
    a.forEach((value, offset) => {
      const mask = value ^ b[offset];
      if (!mask) return;
      const bits = [];
      for (let bit = 0; bit < 8; bit++) {
        if (mask & (1 << bit)) bits.push(bit);
      }
      changes.push({offset, before: hex(value), after: hex(b[offset]), xor: hex(mask), bits});
    });
    return changes;
  }

  function compareDecoded(before, after) {
    const a = decodeCustom(before);
    const b = decodeCustom(after);
    const diffs = [];
    for (let i = 0; i < a.length; i++) {
      if (a[i].code !== b[i].code) {
        diffs.push({
          byte: a[i].byte,
          mask: a[i].mask,
          name: a[i].name,
          beforeCode: a[i].code,
          afterCode: b[i].code,
          beforeLabel: a[i].label,
          afterLabel: b[i].label,
        });
      }
    }
    return diffs;
  }

  return {CUSTOM_FIELDS, parse, parseHexOrReport, decodeCustom, compare, compareDecoded};
})();

if (typeof module !== 'undefined') module.exports = Etacs;
