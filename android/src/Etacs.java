package app.asx.adaptercheck;

import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;

final class Etacs {
    interface Exchange { String query(String command) throws IOException; }

    static final class Capture {
        final String part;
        final String software;
        final int diagVersion;
        final String vin;
        final byte[] variantData;
        final byte[] variantTrailer;
        final byte[] customData;
        final EtacsDtc.Result dtcs;
        final String sourceLabel;

        Capture(String part, String software, int diagVersion, String vin,
                byte[] variantData, byte[] variantTrailer, byte[] customData,
                EtacsDtc.Result dtcs, String sourceLabel) {
            this.part = part == null ? "" : part;
            this.software = software == null ? "" : software;
            this.diagVersion = diagVersion;
            this.vin = vin == null ? "" : vin;
            this.variantData = variantData == null ? new byte[0] : Arrays.copyOf(variantData, variantData.length);
            this.variantTrailer = variantTrailer == null ? new byte[0] : Arrays.copyOf(variantTrailer, variantTrailer.length);
            this.customData = customData == null ? new byte[0] : Arrays.copyOf(customData, customData.length);
            this.dtcs = dtcs;
            this.sourceLabel = sourceLabel == null ? "" : sourceLabel;
        }

        boolean hasVariant() { return variantData.length > 0; }
        boolean hasCustom() { return customData.length > 0; }
        boolean hasCoding() { return hasVariant() || hasCustom(); }
    }

    private static final String ASX_ID = "5A8704820013FF17013A020338363337413634342020";
    private static final String ASX_SOFTWARE = "5A9C0104820013FF3A020338363337413634342D42";
    private static final String[] SETUP = {
        "ATSH620", "ATCRA504", "ATCFC1", "ATFCSH620", "ATFCSD30000A", "ATFCSM1"
    };
    private final Exchange link;
    private final Probe.Display display;
    private final StringBuilder log = new StringBuilder();
    private String result = "Identification pending", mirror = "unread";
    private Capture capture;

    Etacs(Exchange link, Probe.Display display) {
        this.link = link;
        this.display = display;
    }

    Capture capture() { return capture; }

    private void show() {
        display.update("Experimental · 620 → 504\n" + result + "\nMirror setting · " + mirror
                + "\n\nDiagnostic log\n" + log);
    }

    private String send(String command) throws IOException {
        log.append(command);
        show();
        String reply = link.query(command);
        log.append("  ");
        return reply;
    }

    private String read(String command) throws IOException {
        String raw = send(command);
        try {
            String reply = IsoTp.assemble(raw, "504", command);
            if (reply == null) log.append("No reply from 504\n");
            else if (reply.matches("7F" + command.substring(0, 2) + "..")) {
                log.append("Negative reply · ").append(reply).append('\n');
                if (command.equals("1800FF00")) return reply;
            } else if (command.equals("1092") && reply.startsWith("50")) return reply;
            else if (command.equals("1081") && reply.startsWith("50")) return reply;
            else if (command.equals("21B0") && reply.startsWith("61B0")
                    && reply.length() > 12 && reply.length() <= 256) return reply.substring(4);
            else if (command.equals("21B2") && reply.startsWith("61B2")
                    && reply.length() > 4 && reply.length() <= 132) return reply.substring(4);
            else if (command.equals("1A90") && reply.startsWith("5A90")
                    && reply.length() >= 8 && reply.length() <= 60) return reply.substring(4);
            else if (command.equals("1800FF00") && reply.startsWith("58")
                    && reply.length() >= 4) return reply;
            else if (command.startsWith("1A") && reply.startsWith("5A" + command.substring(2))
                    && reply.length() <= 44) return reply;
            else log.append("Unexpected service or length\n");
        } catch (IllegalArgumentException ex) {
            log.append(raw.matches("\\?|CAN ERROR|UNABLE TO CONNECT") ? raw : "Invalid or incomplete CAN frames")
               .append('\n');
        }
        return null;
    }

    private static String part(String reply) {
        return ascii(reply, reply.length() - 20, reply.length());
    }

    private static String ascii(String hex, int startHex, int endHex) {
        StringBuilder text = new StringBuilder();
        for (int i = Math.max(0, startHex); i + 1 < Math.min(hex.length(), endHex); i += 2) {
            int ch = Integer.parseInt(hex.substring(i, i + 2), 16);
            if (ch == 0) break;
            if (ch >= 32 && ch < 127) text.append((char) ch);
        }
        return text.toString().trim();
    }

    private String setupChannel(boolean allowLong) throws IOException {
        for (String cmd : SETUP) {
            if (!"OK".equals(send(cmd))) {
                log.append("Setup rejected");
                result = "Identification skipped";
                show();
                return "Adapter setup failed at " + cmd + ". No module request sent.";
            }
            log.append("OK\n");
        }
        if (allowLong) {
            String al = send("ATAL");
            log.append("OK".equals(al) ? "OK\n" : al + "\n");
        }
        return null;
    }

    String run(boolean custom) throws IOException {
        String setupError = setupChannel(false);
        if (setupError != null) return setupError;
        String id = read("1A87");
        if (id == null || !id.matches("5A8704(82|9D)....FF.{10}38363337[0-9A-F]{8}2020")
                || !part(id).matches("8637[A-Z][0-9]{3}")) {
            if (id != null) log.append("Unrecognised record · ").append(id.length() / 2).append(" bytes");
            result = "ETACS identity unconfirmed";
            show();
            return "Identification inconclusive. No changes made.";
        }
        String partNo = part(id);
        int diagVersion = Integer.parseInt(id.substring(8, 12), 16);
        log.append("504 · ").append(id).append('\n');
        result = "ETACS candidate · " + partNo + "\nDiagnostic version · " + diagVersion;
        String sw = read("1A9C");
        String swPart = "";
        if (sw != null && sw.length() == 42 && sw.startsWith("5A9C01" + id.substring(4, 14))
                && part(sw).matches("8637[A-Z][0-9]{3}-[A-Z0-9]")) {
            swPart = part(sw);
            log.append("504 · ").append(sw).append('\n');
            result += "\nSoftware part · " + swPart;
        } else {
            if (sw != null) log.append("Unrecognised software record");
            result += "\nSoftware part · unavailable";
        }
        if (!custom) {
            capture = new Capture(partNo, swPart, diagVersion, "", null, null, null, null, "Live ETACS ID");
            show();
            return "Candidate module replied. No changes made.";
        }
        if (!ASX_ID.equals(id) || !ASX_SOFTWARE.equals(sw)) {
            result += "\nCustom read skipped · expected both 0.7.0 identification records.";
            show();
            return "Profile mismatch or incomplete ID. No custom data requested.";
        }
        return captureCustom(partNo, swPart, diagVersion);
    }

    private String captureCustom(String partNo, String swPart, int diagVersion) throws IOException {
        result = result.replace("ETACS candidate", "ETACS profile matched");
        String a = read("21B2");
        if (a != null) {
            log.append("504 · 61B2 · ").append(a.length() / 2).append(" bytes\n");
            String b = read("21B2");
            if (a.equals(b)) {
                log.append("504 · 61B2 · matched");
                byte[] customBytes = EtacsCatalog.parseHex(a);
                mirror = EtacsCatalog.decodeMirrorSetting(customBytes);
                capture = new Capture(partNo, swPart, diagVersion, "", null, null, customBytes, null, "Live Custom read");
                result += "\n\nCustom data · " + customBytes.length + " bytes\n" + a;
                show();
                return "Two matching reads. No changes made.";
            }
            if (b != null) log.append("Replies differ");
        }
        result += "\nCustom data unavailable";
        show();
        return "No matching pair of custom replies. No changes made.";
    }

    /**
     * Phase 1 read-only full ETACS capture: opens extended session 10 92, identifies ETACS,
     * reads VIN (1A 90), compares duplicate Variant (21 B0) and Custom (21 B2) reads,
     * checks ETACS trouble codes (18 00 FF 00), and closes back to default session (10 81).
     */
    String runFull() throws IOException {
        String setupError = setupChannel(true);
        if (setupError != null) return setupError;

        boolean extendedSession = false;
        try {
            String sess = read("1092");
            if (sess == null) {
                log.append("Retrying extended session\n");
                sess = read("1092");
            }
            if (sess != null) {
                extendedSession = true;
                log.append("504 · ").append(sess).append('\n');
            } else {
                result = "ETACS session unavailable";
                show();
                return "ETACS did not open diagnostic session 10 92. No changes made.";
            }

            String id = read("1A87");
            if (id == null || id.length() < 32 || !part(id).matches("8637[A-Z][0-9]{3}")) {
                if (id != null) log.append("Unrecognised record · ").append(id.length() / 2).append(" bytes\n");
                result = "ETACS identity unconfirmed";
                show();
                return "Identification inconclusive. No changes made.";
            }
            String partNo = part(id);
            int diagVersion = Integer.parseInt(id.substring(8, 12), 16);
            log.append("504 · ").append(id).append('\n');
            boolean supported = EtacsCatalog.supportsPart(partNo);
            result = (supported ? "ETACS profile matched · " : "ETACS unsupported · ") + partNo
                    + "\nDiagnostic version · " + diagVersion;

            String sw = read("1A9C");
            String swPart = "";
            if (sw != null && sw.length() >= 32 && part(sw).matches("8637[A-Z][0-9]{3}(-[A-Z0-9]+)?")) {
                swPart = part(sw);
                log.append("504 · ").append(sw).append('\n');
                result += "\nSoftware part · " + swPart;
            } else {
                if (sw != null) log.append("Unrecognised software record\n");
                result += "\nSoftware part · unavailable";
            }

            String vinHex = read("1A90");
            String vin = "";
            if (vinHex != null) {
                vin = ascii(vinHex, 0, vinHex.length()).toUpperCase(Locale.ROOT);
                log.append("504 · 5A90 · VIN read (").append(vin.length()).append(" chars)\n");
            }

            if (!supported) {
                capture = new Capture(partNo, swPart, diagVersion, vin, null, null, null, null, "Live ETACS ID");
                result += "\n\nCoding decode skipped · " + partNo + " is outside the 8637A640–8637A647 catalog.";
                show();
                return "Unsupported ETACS part " + partNo + ". No coding read.";
            }

            // Read Variant (21 B0) twice and verify exact match; keep last 4 bytes as trailer.
            byte[] variantData = new byte[0];
            byte[] variantTrailer = new byte[0];
            String varA = read("21B0");
            if (varA != null) {
                log.append("504 · 61B0 · ").append(varA.length() / 2).append(" bytes\n");
                String varB = read("21B0");
                if (varA.equals(varB)) {
                    byte[] whole = EtacsCatalog.parseHex(varA);
                    if (whole.length >= EtacsCatalog.MIN_VARIANT_BYTES + 4) {
                        variantData = Arrays.copyOf(whole, whole.length - 4);
                        variantTrailer = Arrays.copyOfRange(whole, whole.length - 4, whole.length);
                        log.append("504 · 61B0 · matched (").append(variantData.length)
                           .append(" data + 4 trailer)\n");
                    } else {
                        log.append("504 · 61B0 · shorter than expected (").append(whole.length).append(" bytes)\n");
                    }
                } else if (varB != null) {
                    log.append("504 · 61B0 · replies differ\n");
                }
            }

            // Read Custom (21 B2) twice and verify exact match.
            byte[] customData = new byte[0];
            String cusA = read("21B2");
            if (cusA != null) {
                log.append("504 · 61B2 · ").append(cusA.length() / 2).append(" bytes\n");
                String cusB = read("21B2");
                if (cusA.equals(cusB)) {
                    byte[] parsed = EtacsCatalog.parseHex(cusA);
                    if (parsed.length >= EtacsCatalog.MIN_CUSTOM_BYTES) {
                        customData = parsed;
                        log.append("504 · 61B2 · matched\n");
                    } else {
                        log.append("504 · 61B2 · shorter than expected (").append(parsed.length).append(" bytes)\n");
                    }
                } else if (cusB != null) {
                    log.append("504 · 61B2 · replies differ\n");
                }
            }

            // Read ETACS DTCs (18 00 FF 00).
            String dtcRaw = read("1800FF00");
            EtacsDtc.Result dtcs = EtacsDtc.decodePayload(dtcRaw);
            if (dtcRaw != null) {
                log.append("504 · ").append(dtcRaw.startsWith("58") ? "58 · " + dtcs.entries.size() + " DTCs\n" : dtcRaw + "\n");
            }

            StringBuilder summary = new StringBuilder(result);
            if (variantData.length > 0) {
                String varHex = EtacsCatalog.toHex(variantData);
                summary.append("\n\nVariant data · ").append(variantData.length).append(" bytes (CRC ")
                       .append(CodingFile.crc16(varHex)).append(")\n").append(varHex)
                       .append("\nVariant trailer · ").append(EtacsCatalog.toHex(variantTrailer));
            } else {
                summary.append("\n\nVariant data · unavailable");
            }
            if (customData.length > 0) {
                String cusHex = EtacsCatalog.toHex(customData);
                mirror = EtacsCatalog.decodeMirrorSetting(customData);
                summary.append("\n\nCustom data · ").append(customData.length).append(" bytes (CRC ")
                       .append(CodingFile.crc16(cusHex)).append(")\n").append(cusHex);
            } else {
                summary.append("\n\nCustom data · unavailable");
            }
            summary.append("\n\n").append(dtcs.summary);
            result = summary.toString();

            capture = new Capture(partNo, swPart, diagVersion, vin, variantData, variantTrailer, customData, dtcs, "Live ETACS capture");
            show();

            if (variantData.length > 0 && customData.length > 0) {
                return "Variant and Custom reads verified. No changes made.";
            }
            if (variantData.length > 0 || customData.length > 0) {
                return "Partial ETACS coding read. No changes made.";
            }
            return "No matching ETACS coding reads. No changes made.";
        } finally {
            if (extendedSession) {
                try {
                    String closed = read("1081");
                    if (closed != null) log.append("504 · ").append(closed).append('\n');
                } catch (IOException ignored) {
                    log.append("Session close skipped\n");
                }
                show();
            }
        }
    }
}
