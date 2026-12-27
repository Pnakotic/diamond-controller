package app.asx.adaptercheck;

import java.util.*;

/**
 * Decodes KWP2000 ReadDTCByStatus replies (18 00 FF 00 -> 58 <count> [hi lo status]*) from ETACS.
 */
final class EtacsDtc {
    static final class Entry {
        final String code;
        final boolean active;
        final int status;

        Entry(String code, boolean active, int status) {
            this.code = code;
            this.active = active;
            this.status = status;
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
        if (hexPayload == null || hexPayload.length() < 4 || hexPayload.length() % 2 != 0) {
            return new Result(false, "ETACS trouble codes unavailable.", Collections.emptyList());
        }
        String upper = hexPayload.toUpperCase(Locale.ROOT);
        if (!upper.matches("[0-9A-F]+")) {
            return new Result(false, "Invalid ETACS trouble code reply.", Collections.emptyList());
        }
        if (upper.startsWith("7F18")) {
            return new Result(false, "ETACS declined trouble code read (" + upper + ").", Collections.emptyList());
        }
        if (!upper.startsWith("58")) {
            return new Result(false, "Unexpected ETACS trouble code reply.", Collections.emptyList());
        }
        int count = Integer.parseInt(upper.substring(2, 4), 16);
        int expectedLen = 4 + count * 6;
        if (upper.length() < expectedLen) {
            return new Result(false, "Incomplete ETACS trouble code reply.", Collections.emptyList());
        }
        List<Entry> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int pos = 4 + i * 6;
            int b1 = Integer.parseInt(upper.substring(pos, pos + 2), 16);
            int b2 = Integer.parseInt(upper.substring(pos + 2, pos + 4), 16);
            int status = Integer.parseInt(upper.substring(pos + 4, pos + 6), 16);
            if (b1 == 0xFF && b2 == 0xFF) continue;
            String code = formatCode(b1, b2);
            list.add(new Entry(code, (status & 0x80) != 0, status));
        }
        if (list.isEmpty()) {
            return new Result(true, "No ETACS trouble codes reported.", list);
        }
        StringBuilder text = new StringBuilder("ETACS trouble codes · " + list.size());
        for (Entry e : list) {
            text.append('\n').append(e.code)
                .append(e.active ? " (active" : " (stored")
                .append(String.format(Locale.ROOT, ", 0x%02X)", e.status));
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
