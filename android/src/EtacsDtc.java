package app.asx.adaptercheck;

import java.util.*;

/**
 * Decodes KWP2000 ReadDTCByStatus replies (18 00 FF 00 -> 58 <count> [hi lo status]*)
 * and UDS ReadDTCInformation replies (19 02 FF -> 59 02 <availMask> [hi lo ftb status]*).
 */
final class EtacsDtc {
    static final class Entry {
        final String code;
        final boolean active;
        final int status;
        final String stateLabel;
        final String description;
        final boolean codingRelated;

        Entry(String code, boolean active, int status) {
            this(code, active, status, active ? "active" : "stored");
        }

        Entry(String code, boolean active, int status, String stateLabel) {
            this.code = code;
            this.active = active;
            this.status = status;
            this.stateLabel = stateLabel == null ? (active ? "active" : "stored") : stateLabel;
            this.description = DtcCatalog.describe(code);
            this.codingRelated = DtcCatalog.isCodingRelated(code);
        }

        String formatLine() {
            StringBuilder sb = new StringBuilder(code);
            sb.append(" (").append(stateLabel);
            if (status >= 0) sb.append(String.format(Locale.ROOT, ", 0x%02X", status));
            sb.append(") — ").append(description);
            if (codingRelated) sb.append(" [coding]");
            return sb.toString();
        }
    }

    static final class Result {
        final boolean ok;
        final String summary;
        final List<Entry> entries;

        Result(boolean ok, String summary, List<Entry> entries) {
            this.ok = ok;
            this.summary = summary;
            this.entries = Collections.unmodifiableList(entries);
        }
    }

    private EtacsDtc() {}

    static Result decodePayload(String hexPayload) {
        return decodePayload(hexPayload, "ETACS");
    }

    static Result decodePayload(String hexPayload, String moduleName) {
        String label = (moduleName == null || moduleName.isEmpty()) ? "ECU" : moduleName;
        if (hexPayload == null || hexPayload.length() < 4 || hexPayload.length() % 2 != 0) {
            return new Result(false, label + " trouble codes unavailable.", Collections.emptyList());
        }
        String upper = hexPayload.toUpperCase(Locale.ROOT);
        if (!upper.matches("[0-9A-F]+")) {
            return new Result(false, "Invalid " + label + " trouble code reply.", Collections.emptyList());
        }
        if (upper.startsWith("7F18")) {
            return new Result(false, label + " declined trouble code read (" + upper + ").", Collections.emptyList());
        }
        if (!upper.startsWith("58")) {
            return new Result(false, "Unexpected " + label + " trouble code reply.", Collections.emptyList());
        }
        int count = Integer.parseInt(upper.substring(2, 4), 16);
        int expectedLen = 4 + count * 6;
        if (upper.length() < expectedLen) {
            return new Result(false, "Incomplete " + label + " trouble code reply.", Collections.emptyList());
        }
        List<Entry> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int pos = 4 + i * 6;
            int b1 = Integer.parseInt(upper.substring(pos, pos + 2), 16);
            int b2 = Integer.parseInt(upper.substring(pos + 2, pos + 4), 16);
            int status = Integer.parseInt(upper.substring(pos + 4, pos + 6), 16);
            if ((b1 == 0xFF && b2 == 0xFF) || (b1 == 0x00 && b2 == 0x00)) continue;
            String code = formatCode(b1, b2);
            boolean active = (status & 0x80) != 0;
            list.add(new Entry(code, active, status, active ? "active" : "stored"));
        }
        return formatResult(label, list);
    }

    /**
     * Decodes UDS Service 19 subfunction 02 (reportDTCByStatusMask) replies:
     * 59 02 <availabilityMask> [dtcHi dtcMid dtcLo status]* (4 bytes per DTC).
     */
    static Result decodeUdsPayload(String hexPayload, String moduleName) {
        String label = (moduleName == null || moduleName.isEmpty()) ? "ECU" : moduleName;
        if (hexPayload == null || hexPayload.length() < 6 || hexPayload.length() % 2 != 0) {
            return new Result(false, label + " trouble codes unavailable.", Collections.emptyList());
        }
        String upper = hexPayload.toUpperCase(Locale.ROOT);
        if (!upper.matches("[0-9A-F]+")) {
            return new Result(false, "Invalid " + label + " UDS trouble code reply.", Collections.emptyList());
        }
        if (upper.startsWith("7F19")) {
            return new Result(false, label + " declined UDS trouble code read (" + upper + ").", Collections.emptyList());
        }
        if (!upper.startsWith("5902")) {
            return new Result(false, "Unexpected " + label + " UDS trouble code reply.", Collections.emptyList());
        }
        int bodyLen = upper.length() - 6;
        if (bodyLen % 8 != 0) {
            return new Result(false, "Incomplete " + label + " UDS trouble code reply.", Collections.emptyList());
        }
        List<Entry> list = new ArrayList<>();
        for (int pos = 6; pos + 8 <= upper.length(); pos += 8) {
            int b1 = Integer.parseInt(upper.substring(pos, pos + 2), 16);
            int b2 = Integer.parseInt(upper.substring(pos + 2, pos + 4), 16);
            // pos+4..pos+6 is UDS failure type byte (FTB)
            int status = Integer.parseInt(upper.substring(pos + 6, pos + 8), 16);
            if ((b1 == 0xFF && b2 == 0xFF) || (b1 == 0x00 && b2 == 0x00)) continue;
            String code = formatCode(b1, b2);
            boolean active = (status & 0x01) != 0;
            String state = active ? "active" : ((status & 0x04) != 0 ? "pending" : "stored");
            list.add(new Entry(code, active, status, state));
        }
        return formatResult(label, list);
    }

    private static Result formatResult(String label, List<Entry> list) {
        if (list.isEmpty()) {
            return new Result(true, "No " + label + " trouble codes reported.", list);
        }
        StringBuilder text = new StringBuilder(label + " trouble codes · " + list.size());
        for (Entry e : list) {
            text.append('\n').append(e.formatLine());
        }
        return new Result(true, text.toString(), list);
    }

    static String formatCode(int b1, int b2) {
        char prefix = "PCBU".charAt((b1 >>> 6) & 3);
        int d1 = (b1 >>> 4) & 3;
        int d2 = b1 & 0xF;
        int d3 = (b2 >>> 4) & 0xF;
        int d4 = b2 & 0xF;
        return String.format(Locale.ROOT, "%c%X%X%X%X", prefix, d1, d2, d3, d4);
    }
}
