package app.asx.adaptercheck;

import java.util.*;

final class StoredCodes {
    enum State { OK, UNSUPPORTED, UNAVAILABLE, INVALID }

    static final class Result {
        final boolean ok;
        final boolean unsupported;
        final State state;
        final String summary;
        final List<EtacsDtc.Entry> entries;

        Result(boolean ok, boolean unsupported, State state, String summary, List<EtacsDtc.Entry> entries) {
            this.ok = ok;
            this.unsupported = unsupported;
            this.state = state;
            this.summary = summary;
            this.entries = Collections.unmodifiableList(entries);
        }

        boolean confirmed() { return state == State.OK; }
        boolean failed() { return state == State.INVALID; }
        boolean unavailable() { return state == State.UNAVAILABLE; }
        boolean incomplete() { return state == State.INVALID || state == State.UNAVAILABLE; }
    }

    private StoredCodes() {}

    static String decode(String reply, String source) {
        return decodeMode(reply, source, "03").summary;
    }

    /**
     * Decodes OBD-II Mode 03 (stored / confirmed), Mode 07 (pending), or Mode 0A (permanent) DTC replies,
     * distinguishing confirmed empty, unsupported, unavailable (NO DATA), and malformed responses (#31).
     */
    static Result decodeMode(String reply, String source, String modeHex) {
        String mode = modeHex == null ? "03" : modeHex.trim().toUpperCase(Locale.ROOT);
        String positivePrefix;
        String heading;
        String emptyLabel;
        String stateLabel;
        boolean activeState;
        if ("07".equals(mode)) {
            positivePrefix = "47";
            heading = "Pending emissions codes";
            emptyLabel = "pending emissions";
            stateLabel = "pending";
            activeState = false;
        } else if ("0A".equals(mode)) {
            positivePrefix = "4A";
            heading = "Permanent emissions codes";
            emptyLabel = "permanent emissions";
            stateLabel = "permanent";
            activeState = true;
        } else {
            mode = "03";
            positivePrefix = "43";
            heading = "Stored emissions codes";
            emptyLabel = "stored emissions";
            stateLabel = "stored";
            activeState = true;
        }

        String invalid = "Incomplete or invalid code response. " + heading + " unknown.";
        try {
            String hex = IsoTp.assemble(reply, source, mode);
            if (hex == null) {
                boolean optional = !"03".equals(mode);
                String msg = optional
                        ? "No " + emptyLabel + " reply from ECU " + source + " (mode " + mode + " unavailable)."
                        : "No reply from ECU " + source + ". Stored codes unknown.";
                return new Result(optional, optional, optional ? State.UNAVAILABLE : State.INVALID,
                        msg, Collections.emptyList());
            }
            if (hex.startsWith("7F" + mode)) {
                boolean optional = !"03".equals(mode);
                boolean nrcUnsupported = hex.length() >= 6
                        && (hex.endsWith("11") || hex.endsWith("12"));
                if (optional && nrcUnsupported) {
                    return new Result(true, true, State.UNSUPPORTED,
                            "ECU " + source + " does not support mode " + mode + " (" + hex + ").",
                            Collections.emptyList());
                }
                String msg = optional
                        ? "ECU " + source + " declined mode " + mode + " (" + hex + ")."
                        : "ECU declined the request. Stored codes unknown.";
                return new Result(false, false, State.INVALID, msg, Collections.emptyList());
            }
            if (!hex.startsWith(positivePrefix) || hex.length() < 4) {
                return new Result(false, false, State.INVALID, invalid, Collections.emptyList());
            }
            int count = Integer.parseInt(hex.substring(2, 4), 16);
            if (hex.length() != 4 + 4 * count) {
                return new Result(false, false, State.INVALID, invalid, Collections.emptyList());
            }
            if (count == 0) {
                return new Result(true, false, State.OK,
                        "No " + emptyLabel + " codes reported by ECU " + source + ".",
                        Collections.emptyList());
            }
            List<EtacsDtc.Entry> list = new ArrayList<>();
            StringBuilder result = new StringBuilder(heading + " · " + count);
            for (int i = 4; i < hex.length(); i += 4) {
                int raw = Integer.parseInt(hex.substring(i, i + 4), 16);
                if (raw == 0) return new Result(false, false, State.INVALID, invalid, Collections.emptyList());
                String code = "" + "PCBU".charAt(raw >>> 14) + String.format(Locale.ROOT, "%04X", raw & 0x3fff);
                EtacsDtc.Entry entry = new EtacsDtc.Entry(code, activeState, -1, stateLabel);
                list.add(entry);
                result.append('\n').append(entry.formatLine());
            }
            return new Result(true, false, State.OK, result.toString(), list);
        } catch (IllegalArgumentException ex) {
            return new Result(false, false, State.INVALID, invalid, Collections.emptyList());
        }
    }
}
