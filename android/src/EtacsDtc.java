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
        final int failureTypeByte;
        final String rawCodeHex;
        final String failureTypeDesc;
        final String hint;

        Entry(String code, boolean active, int status) {
            this(code, active, status, active ? "active" : "stored", -1, "");
        }

        Entry(String code, boolean active, int status, String stateLabel) {
            this(code, active, status, stateLabel, -1, "");
        }

        Entry(String code, boolean active, int status, String stateLabel,
              int failureTypeByte, String rawCodeHex) {
            this.code = code;
            this.active = active;
            this.status = status;
            this.stateLabel = stateLabel == null ? (active ? "active" : "stored") : stateLabel;
            this.description = DtcCatalog.describe(code);
            this.codingRelated = DtcCatalog.isCodingRelated(code);
            this.failureTypeByte = failureTypeByte;
            this.rawCodeHex = rawCodeHex == null ? "" : rawCodeHex.toUpperCase(Locale.ROOT);
            this.failureTypeDesc = failureTypeByte >= 0 ? describeFtb(failureTypeByte) : "";
            this.hint = DtcCatalog.hint(code);
        }

        String displayCode() {
            return failureTypeByte >= 0
                    ? String.format(Locale.ROOT, "%s-%02X", code, failureTypeByte)
                    : code;
        }

        String fullDescription() {
            if (failureTypeByte > 0 && !failureTypeDesc.isEmpty()) {
                return description + " · " + failureTypeDesc;
            }
            return description;
        }

        String formatLine() {
            StringBuilder sb = new StringBuilder(displayCode());
            if (!rawCodeHex.isEmpty()) sb.append(" [").append(rawCodeHex).append(']');
            sb.append(" (").append(stateLabel);
            if (status >= 0) sb.append(String.format(Locale.ROOT, ", 0x%02X", status));
            sb.append(") — ").append(fullDescription());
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
     * Retains the full 3-byte identifier (rawCodeHex) and failure type byte (FTB) (#33).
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
            int ftb = Integer.parseInt(upper.substring(pos + 4, pos + 6), 16);
            int status = Integer.parseInt(upper.substring(pos + 6, pos + 8), 16);
            if ((b1 == 0xFF && b2 == 0xFF && ftb == 0xFF)
                    || (b1 == 0x00 && b2 == 0x00 && ftb == 0x00)) continue;
            String code = formatCode(b1, b2);
            String rawHex = upper.substring(pos, pos + 6);
            boolean active = (status & 0x01) != 0;
            String state = active ? "active"
                    : ((status & 0x08) != 0 ? "stored"
                    : ((status & 0x04) != 0 ? "pending" : "stored"));
            list.add(new Entry(code, active, status, state, ftb, rawHex));
        }
        return formatResult(label, list);
    }

    /**
     * Standard ISO 15031-6 / SAE J2012-DA failure type byte (FTB) labels for UDS 3-byte DTCs.
     */
    static String describeFtb(int ftb) {
        switch (ftb & 0xFF) {
            case 0x00: return "No subtype information (FTB 0x00)";
            case 0x01: return "General electrical failure (FTB 0x01)";
            case 0x02: return "General signal failure (FTB 0x02)";
            case 0x04: return "System internal failure (FTB 0x04)";
            case 0x07: return "Mechanical failure (FTB 0x07)";
            case 0x08: return "Bus signal / message failure (FTB 0x08)";
            case 0x09: return "Component failure (FTB 0x09)";
            case 0x11: return "Circuit short to ground (FTB 0x11)";
            case 0x12: return "Circuit short to battery (FTB 0x12)";
            case 0x13: return "Circuit open (FTB 0x13)";
            case 0x14: return "Circuit short to ground or open (FTB 0x14)";
            case 0x15: return "Circuit short to battery or open (FTB 0x15)";
            case 0x16: return "Circuit voltage below threshold (FTB 0x16)";
            case 0x17: return "Circuit voltage above threshold (FTB 0x17)";
            case 0x18: return "Circuit current below threshold (FTB 0x18)";
            case 0x19: return "Circuit current above threshold (FTB 0x19)";
            case 0x1C: return "Circuit voltage out of range (FTB 0x1C)";
            case 0x29: return "Signal invalid (FTB 0x29)";
            case 0x2F: return "Signal erratic (FTB 0x2F)";
            case 0x49: return "Internal electronic failure (FTB 0x49)";
            case 0x54: return "Missing calibration (FTB 0x54)";
            case 0x55: return "Not configured (FTB 0x55)";
            case 0x62: return "Signal compare failure (FTB 0x62)";
            case 0x64: return "Signal plausibility failure (FTB 0x64)";
            case 0x71: return "Actuator stuck (FTB 0x71)";
            case 0x87: return "Missing message (FTB 0x87)";
            case 0x88: return "Bus off (FTB 0x88)";
            default: return String.format(Locale.ROOT, "Failure subtype FTB 0x%02X", ftb & 0xFF);
        }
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
