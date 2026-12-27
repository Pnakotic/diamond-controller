// Compare exported Diamond Controller ETACS reports locally. No vehicle transport.
'use strict';

const Etacs = (() => {
  function parse(report) {
    const lines = report.replace(/\r\n?/g, '\n').split('\n').map(line => line.trim());
    function field(prefix, expected) {
      const matches = lines.filter(line => line.startsWith(prefix));
      if (matches.length !== 1 || !expected.test(matches[0])) {
        throw new Error('Missing, duplicate or unexpected field — ' + prefix);
      }
    }
    field('Two matching reads', /^Two matching reads\. No changes made\.$/);
    field('Experimental', /^Experimental\s*·\s*620\s*→\s*504$/);
    field('ETACS profile', /^ETACS profile matched\s*·\s*8637A644$/);
    field('Diagnostic version', /^Diagnostic version\s*·\s*19$/);
    field('Software part', /^Software part\s*·\s*8637A644-B$/);
    field('Custom data', /^Custom data\s*·\s*25 bytes$/);
    const start = lines.findIndex(line => line.startsWith('Custom data'));
    const hex = lines[start + 1] || '';
    if (!/^[\da-f]{50}$/i.test(hex) ||
        lines.filter(line => /^[\da-f]{50}$/i.test(line)).length !== 1) {
      throw new Error('Expected exactly one 25-byte hex line after Custom data.');
    }
    return hex.match(/../g).map(pair => parseInt(pair, 16));
  }

  function compare(before, after) {
    const a = parse(before);
    const b = parse(after);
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

  return {parse, compare};
})();

if (typeof module !== 'undefined') module.exports = Etacs;
