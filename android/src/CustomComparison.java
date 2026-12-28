package app.asx.adaptercheck;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CustomComparison {
    private static final String MARKER = "\n\nETACS comparison\n";
    // Accept 0.8.0 (missing line break before 21B2), 0.8.1 ("undecoded"), and 0.9.0 decoded mirror lines.
    private static final Pattern RECORD = Pattern.compile(
            "(?m)^ETACS check · ([0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2} [+-][0-9]{4})\n" +
            "Experimental · 620 → 504\n" +
            "ETACS profile matched · 8637A644\n" +
            "Diagnostic version · 19\n" +
            "Software part · 8637A644-B\n" +
            "\n" +
            "Custom data · 25 bytes(?: \\(CRC [0-9A-F]{4}\\))?\n" +
            "([0-9A-F]{50})\n" +
            "Mirror setting · [^\n]+\n" +
            "\n" +
            "Diagnostic log\n" +
            "ATSH620  OK\n" +
            "ATCRA504  OK\n" +
            "ATCFC1  OK\n" +
            "ATFCSH620  OK\n" +
            "ATFCSD30000A  OK\n" +
            "ATFCSM1  OK\n" +
            "1A87  504 · 5A8704820013FF17013A020338363337413634342020\n" +
            "1A9C  504 · 5A9C0104820013FF3A020338363337413634342D42\n" +
            "?21B2  504 · 61B2 · 25 bytes\n" +
            "21B2  504 · 61B2 · matched$");
    private static final Pattern FLEX_PART = Pattern.compile(
            "(?m)^(?:ETACS profile matched|ETACS part|ETACS candidate|ETACS unsupported) · (8637[A-Z][0-9]{3})$");
    private static final Pattern FLEX_SW = Pattern.compile("(?m)^Software part · (8637[A-Z][0-9]{3}(?:-[A-Z0-9]+)?)$");
    private static final Pattern FLEX_DIAG = Pattern.compile("(?m)^Diagnostic version · ([0-9]{1,5})$");
    private static final Pattern FLEX_VARIANT = Pattern.compile(
            "(?m)^Variant data · ([0-9]+) bytes(?: \\(CRC ([0-9A-F]{4})\\))?[^\n]*\n([0-9A-F]{80,256})$");
    private static final Pattern FLEX_TRAILER = Pattern.compile("(?m)^Variant trailer · ([0-9A-F]{8})$");
    private static final Pattern FLEX_CUSTOM = Pattern.compile(
            "(?m)^Custom data · ([0-9]+) bytes(?: \\(CRC ([0-9A-F]{4})\\))?[^\n]*\n([0-9A-F]{16,128})$");
    private static final Pattern INTEGRITY_FAIL_MARKER = Pattern.compile(
            "(?i)(?:CRC mismatch|copies differ|inspection only|damaged file|Integrity\\s*·\\s*FAILED|CRC unverified)");

    private final String time, data;

    private CustomComparison(String time, String data) {
        this.time = time;
        this.data = data;
    }

    private static CustomComparison parse(String report) {
        if (report == null || report.length() > 16384) return null;
        String s = report.replace("\r\n", "\n").trim();
        if (s.indexOf("Custom data ·") != s.lastIndexOf("Custom data ·")
                || s.indexOf("ETACS check ·") != s.lastIndexOf("ETACS check ·")) return null;
        int split = s.indexOf(MARKER);
        if (split >= 0) s = s.substring(0, split);
        Matcher m = RECORD.matcher(s);
        return m.find() && m.end() == s.length() ? new CustomComparison(m.group(1), m.group(2)) : null;
    }

    static boolean supported(String report) { return parse(report) != null; }

    static String compare(String file, String current) {
        CustomComparison a = parse(file), b = parse(current);
        if (a == null || b == null) throw new IllegalArgumentException();
        int split = current.indexOf(MARKER);
        StringBuilder out = new StringBuilder(split < 0 ? current : current.substring(0, split));
        out.append(MARKER).append("File · ").append(a.time).append("\nCurrent · ").append(b.time);
        if (a.data.equals(b.data)) return out.append("\nAll 25 bytes match.").toString();
        out.append("\nFile → current · hex values\nByte numbers start at 1.");
        for (int i = 0; i < 50; i += 2) {
            String from = a.data.substring(i, i + 2), to = b.data.substring(i, i + 2);
            if (!from.equals(to)) out.append("\nByte ").append(i / 2 + 1)
                    .append(" · ").append(from).append(" → ").append(to);
        }
        String decoded = EtacsCatalog.formatDiff(
                EtacsCatalog.Bank.CUSTOM,
                EtacsCatalog.parseHex(a.data),
                EtacsCatalog.parseHex(b.data));
        return out.append("\n\n").append(decoded).toString();
    }

    /**
     * Loads a saved .kon (Variant), .cuf (Custom), or Diamond Controller text report into an offline Capture.
     * Preserves integrity status and original module identity without fabricating a default part number.
     */
    static Etacs.Capture loadSavedFile(byte[] rawBytes, String fileName) {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new IllegalArgumentException("Empty file.");
        }
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (CodingFile.looksLikeCodingFile(rawBytes)) {
            CodingFile.Record rec = CodingFile.decode(rawBytes);
            boolean isVariant = lower.endsWith(".kon")
                    || (!lower.endsWith(".cuf") && rec.coding.length >= EtacsCatalog.MIN_VARIANT_BYTES);
            boolean integrityOk = rec.crcValid && rec.copiesMatch;
            String note = "Loaded " + (isVariant ? "Variant (.kon)" : "Custom (.cuf)")
                    + (rec.crcValid ? " · CRC OK" : " · CRC mismatch (" + rec.declaredCrc + " vs " + rec.computedCrc + ")")
                    + (rec.copiesMatch ? "" : " · primary/backup copies differ")
                    + (integrityOk ? "" : " · inspection only");
            return new Etacs.Capture(
                    rec.part,
                    "",
                    -1,
                    rec.vin,
                    isVariant ? rec.coding : null,
                    null,
                    isVariant ? null : rec.coding,
                    null,
                    note,
                    integrityOk,
                    false);
        }
        String text = new String(rawBytes, StandardCharsets.UTF_8).replace("\r\n", "\n");
        String part = resolveUniquePart(text);
        String sw = matchGroup(FLEX_SW, text);
        String diagStr = matchGroup(FLEX_DIAG, text);
        int diag = diagStr.isEmpty() ? -1 : Integer.parseInt(diagStr);
        ParsedBank varBank = matchBank(FLEX_VARIANT, text);
        String trailerHex = matchGroup(FLEX_TRAILER, text);
        ParsedBank cusBank = matchBank(FLEX_CUSTOM, text);
        if (varBank == null && cusBank == null) {
            throw new IllegalArgumentException("File is neither a valid .kon/.cuf backup nor an ETACS report.");
        }
        boolean hasFailureMarker = INTEGRITY_FAIL_MARKER.matcher(text).find();
        boolean banksValid = (varBank == null || varBank.valid) && (cusBank == null || cusBank.valid);
        boolean integrityOk = !hasFailureMarker && banksValid;
        String label = !integrityOk
                ? "Loaded text report · integrity failed · inspection only"
                : (part.isEmpty() ? "Loaded text report (unknown ETACS part)" : "Loaded text report");
        return new Etacs.Capture(
                part,
                sw,
                diag,
                "",
                varBank == null ? null : EtacsCatalog.parseHex(varBank.hex),
                trailerHex.isEmpty() ? null : EtacsCatalog.parseHex(trailerHex),
                cusBank == null ? null : EtacsCatalog.parseHex(cusBank.hex),
                null,
                label,
                integrityOk,
                false);
    }

    private static final class ParsedBank {
        final String hex;
        final boolean valid;

        ParsedBank(String hex, boolean valid) {
            this.hex = hex;
            this.valid = valid;
        }
    }

    private static ParsedBank matchBank(Pattern p, String text) {
        Matcher m = p.matcher(text);
        if (!m.find()) return null;
        int declaredBytes = Integer.parseInt(m.group(1));
        String declaredCrc = m.group(2);
        String hex = m.group(3).toUpperCase(Locale.ROOT);
        boolean valid = (hex.length() % 2 == 0) && (hex.length() / 2 == declaredBytes);
        if (valid && declaredCrc != null && !declaredCrc.isEmpty()) {
            valid = declaredCrc.equalsIgnoreCase(CodingFile.crc16(hex));
        }
        return new ParsedBank(hex, valid);
    }

    /**
     * Extracts a single unambiguous ETACS part from a report. Returns "" if absent or conflicting.
     */
    private static String resolveUniquePart(String text) {
        String found = "";
        Matcher m = FLEX_PART.matcher(text);
        while (m.find()) {
            String candidate = m.group(1).toUpperCase(Locale.ROOT);
            if (found.isEmpty()) found = candidate;
            else if (!found.equals(candidate)) return "";
        }
        String sw = matchGroup(FLEX_SW, text);
        if (!sw.isEmpty()) {
            String swBase = sw.substring(0, 8).toUpperCase(Locale.ROOT);
            if (found.isEmpty()) found = swBase;
            else if (!found.equals(swBase)) return "";
        }
        return found;
    }

    private static String matchGroup(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : "";
    }
}
