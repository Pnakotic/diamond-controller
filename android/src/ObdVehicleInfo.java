package app.asx.adaptercheck;

import java.util.*;

/**
 * Pure-JVM SAE J1979 OBD-II Mode 09 (Request Vehicle Information) decoder and report builder:
 *  - 09 00: Supported Mode 09 InfoType bitmap
 *  - 09 02: Vehicle Identification Number (VIN)
 *  - 09 04: Calibration IDs (CALID — 16 ASCII bytes each)
 *  - 09 06: Calibration Verification Numbers (CVN — 4 hex bytes each)
 *  - 09 08: In-Use Performance Tracking (Spark Ignition)
 *  - 09 0B: In-Use Performance Tracking (Compression / Diesel)
 */
final class ObdVehicleInfo {
    enum FieldState { OK, UNSUPPORTED, UNAVAILABLE, DECLINED, INVALID }

    static final class IptRatio {
        final String monitor;
        final int completions;
        final int conditions;

        IptRatio(String monitor, int completions, int conditions) {
            this.monitor = monitor;
            this.completions = completions;
            this.conditions = conditions;
        }

        String formattedRatio() {
            if (conditions <= 0) return completions + " / " + conditions + " (—)";
            double ratio = (double) completions / (double) conditions;
            return String.format(Locale.ROOT, "%d / %d (%.2f)", completions, conditions, ratio);
        }
    }

    static final class IptData {
        final boolean compression;
        final int obdConditions;
        final int ignitionCycles;
        final List<IptRatio> ratios;

        IptData(boolean compression, int obdConditions, int ignitionCycles, List<IptRatio> ratios) {
            this.compression = compression;
            this.obdConditions = obdConditions;
            this.ignitionCycles = ignitionCycles;
            this.ratios = Collections.unmodifiableList(new ArrayList<>(ratios));
        }
    }

    static final class Report {
        final String timestamp;
        final String source;
        final Set<Integer> supportedInfoTypes;
        final String vin;
        final String maskedVin;
        final FieldState vinState;
        final List<String> calibrationIds;
        final FieldState calIdState;
        final List<String> cvns;
        final FieldState cvnState;
        final IptData ipt;
        final FieldState iptState;
        final String text;

        Report(String timestamp, String source, Set<Integer> supportedInfoTypes,
               String vin, FieldState vinState,
               List<String> calibrationIds, FieldState calIdState,
               List<String> cvns, FieldState cvnState,
               IptData ipt, FieldState iptState) {
            this.timestamp = timestamp == null ? "" : timestamp;
            this.source = source == null ? "" : source;
            this.supportedInfoTypes = supportedInfoTypes == null
                    ? Collections.emptySet()
                    : Collections.unmodifiableSet(new TreeSet<>(supportedInfoTypes));
            this.vin = vin == null ? "" : vin;
            this.maskedVin = BackupLibrary.maskVin(this.vin);
            this.vinState = vinState == null ? FieldState.UNAVAILABLE : vinState;
            this.calibrationIds = calibrationIds == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(calibrationIds));
            this.calIdState = calIdState == null ? FieldState.UNAVAILABLE : calIdState;
            this.cvns = cvns == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(cvns));
            this.cvnState = cvnState == null ? FieldState.UNAVAILABLE : cvnState;
            this.ipt = ipt;
            this.iptState = iptState == null ? FieldState.UNAVAILABLE : iptState;
            this.text = formatText();
        }

        boolean hasAnyData() {
            return !vin.isEmpty() || !calibrationIds.isEmpty() || !cvns.isEmpty() || ipt != null;
        }

        String headline() {
            if (!hasAnyData()) return "Mode 09 ECU info unavailable";
            List<String> parts = new ArrayList<>();
            if (!calibrationIds.isEmpty()) {
                parts.add(calibrationIds.size() == 1
                        ? "CALID " + calibrationIds.get(0)
                        : calibrationIds.size() + " CALIDs");
            }
            if (!cvns.isEmpty()) {
                parts.add(cvns.size() == 1 ? "CVN " + cvns.get(0) : cvns.size() + " CVNs");
            }
            if (ipt != null) {
                parts.add(ipt.ignitionCycles + " ign cycles");
            }
            if (parts.isEmpty() && !maskedVin.isEmpty()) {
                parts.add("VIN " + maskedVin);
            }
            return joinWith(parts, " · ");
        }

        private String formatText() {
            StringBuilder sb = new StringBuilder();
            sb.append("Engine Mode 09 Vehicle & Calibration Info");
            if (!timestamp.isEmpty()) sb.append('\n').append(timestamp);
            if (!source.isEmpty()) sb.append("\nECU · ").append(source);

            sb.append("\n\nVIN (09 02) · ");
            if (!maskedVin.isEmpty()) {
                sb.append(maskedVin);
            } else {
                sb.append(stateLabel(vinState));
            }

            sb.append("\nCalibration ID (09 04) · ");
            if (!calibrationIds.isEmpty()) {
                sb.append(joinWith(calibrationIds, ", "));
            } else {
                sb.append(stateLabel(calIdState));
            }

            sb.append("\nCalibration CVN (09 06) · ");
            if (!cvns.isEmpty()) {
                sb.append(joinWith(cvns, ", "));
            } else {
                sb.append(stateLabel(cvnState));
            }

            if (ipt != null) {
                sb.append("\n\nIn-Use Monitor Performance (")
                  .append(ipt.compression ? "09 0B · Compression / Diesel" : "09 08 · Spark Ignition")
                  .append(")");
                sb.append("\n  OBD monitoring conditions · ").append(ipt.obdConditions);
                sb.append("\n  Ignition cycles · ").append(ipt.ignitionCycles);
                for (IptRatio r : ipt.ratios) {
                    sb.append("\n  ").append(r.monitor).append(" · ").append(r.formattedRatio());
                }
            } else {
                sb.append("\n\nIn-Use Monitor Performance (09 08 / 09 0B) · ").append(stateLabel(iptState));
            }
            return sb.toString();
        }
    }

    private static final String[] SPARK_IPT_LABELS = {
            "Catalyst Bank 1",
            "Catalyst Bank 2",
            "O2 Sensor Bank 1",
            "O2 Sensor Bank 2",
            "EGR / VVT System",
            "Secondary Air System",
            "Evaporative System",
            "Secondary O2 Bank 1",
            "Secondary O2 Bank 2"
    };

    private static final String[] DIESEL_IPT_LABELS = {
            "NMHC Catalyst",
            "NOx / SCR Catalyst",
            "NOx Adsorber",
            "PM Filter (DPF)",
            "Exhaust Gas Sensor",
            "EGR / VVT System",
            "Boost Pressure",
            "Fuel System"
    };

    private ObdVehicleInfo() {}

    static String stateLabel(FieldState state) {
        if (state == null) return "Unavailable";
        switch (state) {
            case OK: return "OK";
            case UNSUPPORTED: return "Not supported by ECU";
            case DECLINED: return "Declined by ECU";
            case INVALID: return "Malformed ECU reply";
            default: return "No data";
        }
    }

    /**
     * Parses Mode 09 InfoType 00 (0900 -> 49 00 [01] A B C D) supported PID bitmap.
     * Supports both 4-byte (49 00 A B C D) and 5-byte (49 00 01 A B C D) CAN replies.
     */
    static Set<Integer> parseSupportedInfoTypes(String assembledPayload) {
        Set<Integer> out = new TreeSet<>();
        if (assembledPayload == null) return out;
        String hex = assembledPayload.trim().toUpperCase(Locale.ROOT);
        if (!hex.startsWith("4900") || !hex.matches("[0-9A-F]+")) return out;
        String maskHex;
        if (hex.length() >= 14 && hex.substring(4, 6).equals("01")) {
            maskHex = hex.substring(6, 14);
        } else if (hex.length() >= 12) {
            maskHex = hex.substring(4, 12);
        } else {
            return out;
        }
        long bits = Long.parseLong(maskHex, 16);
        for (int pid = 1; pid <= 32; pid++) {
            if (((bits >>> (32 - pid)) & 1L) != 0L) {
                out.add(pid);
            }
        }
        return out;
    }

    /**
     * Decodes assembled Mode 09 02 payload (49 02 <count> <17 ASCII bytes>).
     */
    static String decodeVinPayload(String assembledPayload) {
        String dataHex = stripHeaderAndCount(assembledPayload, "4902");
        if (dataHex == null || dataHex.length() < 34) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 1 < dataHex.length(); i += 2) {
            int ch = Integer.parseInt(dataHex.substring(i, i + 2), 16);
            if (ch == 0) continue;
            if (ch >= 0x20 && ch <= 0x7E) sb.append((char) ch);
        }
        String vin = sb.toString().trim().toUpperCase(Locale.ROOT);
        return vin.matches("[A-HJ-NPR-Z0-9]{17}") ? vin : null;
    }

    /**
     * Decodes assembled Mode 09 04 payload (49 04 <count> [16 ASCII bytes]*).
     * Rejects truncated lists or partial trailing blocks (#67).
     */
    static List<String> decodeCalIdsPayload(String assembledPayload) {
        if (assembledPayload == null) return null;
        String hex = assembledPayload.trim().toUpperCase(Locale.ROOT);
        if (!hex.startsWith("4904") || hex.length() < 6 || hex.length() % 2 != 0 || !hex.matches("[0-9A-F]+")) {
            return null;
        }
        int count = Integer.parseInt(hex.substring(4, 6), 16);
        String body = hex.substring(6);
        if (count <= 0 || body.length() % 32 != 0) return null;
        int blocks = body.length() / 32;
        if (blocks != count) return null;
        List<String> ids = new ArrayList<>();
        for (int b = 0; b < blocks; b++) {
            String block = body.substring(b * 32, (b + 1) * 32);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 32; i += 2) {
                int ch = Integer.parseInt(block.substring(i, i + 2), 16);
                if (ch == 0) break;
                if (ch >= 0x20 && ch <= 0x7E) sb.append((char) ch);
            }
            String s = sb.toString().trim();
            if (s.isEmpty()) return null;
            ids.add(s);
        }
        return ids.size() == count ? ids : null;
    }

    /**
     * Decodes assembled Mode 09 06 payload (49 06 <count> [4 hex bytes]*).
     * Rejects truncated lists or partial trailing blocks (#67).
     */
    static List<String> decodeCvnsPayload(String assembledPayload) {
        if (assembledPayload == null) return null;
        String hex = assembledPayload.trim().toUpperCase(Locale.ROOT);
        if (!hex.startsWith("4906") || hex.length() < 6 || hex.length() % 2 != 0 || !hex.matches("[0-9A-F]+")) {
            return null;
        }
        int count = Integer.parseInt(hex.substring(4, 6), 16);
        String body = hex.substring(6);
        if (count <= 0 || body.length() % 8 != 0) return null;
        int blocks = body.length() / 8;
        if (blocks != count) return null;
        List<String> cvns = new ArrayList<>();
        for (int b = 0; b < blocks; b++) {
            cvns.add(body.substring(b * 8, (b + 1) * 8));
        }
        return cvns.size() == count ? cvns : null;
    }

    /**
     * Decodes assembled Mode 09 08 (Spark) or 09 0B (Compression/Diesel) In-Use Performance Tracking payload.
     * Format: 49 <08|0B> <dataItemCount> [uint16_be]*
     */
    static IptData decodeIptPayload(String assembledPayload, boolean compression) {
        String expectedPrefix = compression ? "490B" : "4908";
        if (assembledPayload == null) return null;
        String hex = assembledPayload.trim().toUpperCase(Locale.ROOT);
        if (!hex.startsWith(expectedPrefix) || hex.length() < 6 || hex.length() % 2 != 0 || !hex.matches("[0-9A-F]+")) {
            return null;
        }
        int itemCount = Integer.parseInt(hex.substring(4, 6), 16);
        String body = hex.substring(6);
        if (itemCount < 2 || body.length() % 4 != 0) return null;
        int availWords = body.length() / 4;
        if (availWords < itemCount) return null;
        int words = itemCount;
        int obdCond = Integer.parseInt(body.substring(0, 4), 16);
        int ignCntr = Integer.parseInt(body.substring(4, 8), 16);
        String[] labels = compression ? DIESEL_IPT_LABELS : SPARK_IPT_LABELS;
        List<IptRatio> ratios = new ArrayList<>();
        int pairIdx = 0;
        for (int w = 2; w + 1 < words; w += 2) {
            int num = Integer.parseInt(body.substring(w * 4, w * 4 + 4), 16);
            int den = Integer.parseInt(body.substring((w + 1) * 4, (w + 1) * 4 + 4), 16);
            String label = pairIdx < labels.length ? labels[pairIdx] : ("Monitor " + (pairIdx + 1));
            ratios.add(new IptRatio(label, num, den));
            pairIdx++;
        }
        return new IptData(compression, obdCond, ignCntr, ratios);
    }

    static boolean isNegativeResponse(String assembledPayload) {
        return assembledPayload != null && assembledPayload.trim().toUpperCase(Locale.ROOT).startsWith("7F09");
    }

    static boolean isUnsupportedNegative(String assembledPayload) {
        if (assembledPayload == null) return false;
        String upper = assembledPayload.trim().toUpperCase(Locale.ROOT);
        return upper.startsWith("7F0911") || upper.startsWith("7F0912");
    }

    private static String stripHeaderAndCount(String assembledPayload, String prefix) {
        if (assembledPayload == null) return null;
        String hex = assembledPayload.trim().toUpperCase(Locale.ROOT);
        if (!hex.startsWith(prefix) || hex.length() < 6 || hex.length() % 2 != 0 || !hex.matches("[0-9A-F]+")) {
            return null;
        }
        return hex.substring(6);
    }

    private static String joinWith(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(items.get(i));
        }
        return sb.toString();
    }
}
