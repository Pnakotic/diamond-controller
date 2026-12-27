package app.asx.adaptercheck;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CustomComparison {
    private static final String MARKER = "\n\nETACS comparison\n";
    // Accept the missing line break before 21B2 in 0.8.0 exports.
    private static final Pattern RECORD = Pattern.compile(
            "(?m)^ETACS check · ([0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2} [+-][0-9]{4})\n" +
            "Experimental · 620 → 504\n" +
            "ETACS profile matched · 8637A644\n" +
            "Diagnostic version · 19\n" +
            "Software part · 8637A644-B\n" +
            "\n" +
            "Custom data · 25 bytes\n" +
            "([0-9A-F]{50})\n" +
            "Mirror setting · undecoded\n" +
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
    private final String time, data;

    private CustomComparison(String time, String data) {
        this.time = time;
        this.data = data;
    }

    private static CustomComparison parse(String report) {
        if (report.length() > 8192) return null;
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
        return out.append("\nChanges alone cannot identify the mirror setting.").toString();
    }
}
