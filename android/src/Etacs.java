package app.asx.adaptercheck;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

final class Etacs {
    interface Exchange { String query(String command) throws IOException; }
    interface Sleeper { void pause(long ms) throws InterruptedException; }
    interface BackupSink { String savePreWrite(String vin, String part, EtacsCatalog.Bank bank, byte[] liveData); }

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

    static final class WriteOutcome {
        final boolean ok;
        final boolean wrote;
        final boolean rebooted;
        final String summary;
        final Capture updatedCapture;

        WriteOutcome(boolean ok, boolean wrote, boolean rebooted, String summary, Capture updatedCapture) {
            this.ok = ok;
            this.wrote = wrote;
            this.rebooted = rebooted;
            this.summary = summary;
            this.updatedCapture = updatedCapture;
        }
    }

    private static final String ASX_ID = "5A8704820013FF17013A020338363337413634342020";
    private static final String ASX_SOFTWARE = "5A9C0104820013FF3A020338363337413634342D42";
    private static final String[] SETUP = {
        "ATSH620", "ATCRA504", "ATCFC1", "ATFCSH620", "ATFCSD30000A", "ATFCSM1"
    };
    private final Exchange link;
    private final Exchange cleanupLink;
    private final Probe.Display display;
    private final Sleeper sleeper;
    private final BackupSink backupSink;
    private final StringBuilder log = new StringBuilder();
    private String result = "Identification pending", mirror = "unread";
    private Capture capture;
    private WriteOutcome writeOutcome;

    Etacs(Exchange link, Probe.Display display) {
        this(link, link, display, Thread::sleep, null);
    }

    Etacs(Exchange link, Probe.Display display, Sleeper sleeper) {
        this(link, link, display, sleeper, null);
    }

    Etacs(Exchange link, Exchange cleanupLink, Probe.Display display, Sleeper sleeper) {
        this(link, cleanupLink, display, sleeper, null);
    }

    Etacs(Exchange link, Exchange cleanupLink, Probe.Display display, Sleeper sleeper, BackupSink backupSink) {
        this.link = link;
        this.cleanupLink = cleanupLink == null ? link : cleanupLink;
        this.display = display;
        this.sleeper = sleeper == null ? Thread::sleep : sleeper;
        this.backupSink = backupSink;
    }

    Capture capture() { return capture; }
    WriteOutcome writeOutcome() { return writeOutcome; }

    private void recordPreWriteBackup(String vin, String part, EtacsCatalog.Bank bank, byte[] liveData) {
        if (backupSink == null || liveData == null || liveData.length == 0) return;
        String saved = backupSink.savePreWrite(vin, part, bank, Arrays.copyOf(liveData, liveData.length));
        if (saved != null && !saved.isEmpty()) {
            log.append("Auto-backup saved · ").append(saved).append('\n');
        } else {
            log.append("Auto-backup warning · could not save automatic backup\n");
        }
    }

    private void pause(long ms) throws IOException {
        try {
            sleeper.pause(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
    }

    private void show() {
        display.update("Experimental · 620 → 504\n" + result + "\nMirror setting · " + mirror
                + "\n\nDiagnostic log\n" + log);
    }

    private String send(String command) throws IOException {
        return sendWith(link, command);
    }

    private String sendWith(Exchange ex, String command) throws IOException {
        log.append(command);
        show();
        String reply = ex.query(command);
        log.append("  ");
        return reply;
    }

    private boolean sendExpectOk(Exchange ex, String command) throws IOException {
        String reply = sendWith(ex, command);
        boolean ok = "OK".equals(reply);
        log.append(ok ? "OK\n" : (reply.isEmpty() ? "(empty)\n" : reply + "\n"));
        return ok;
    }

    private void logAtReply(String reply) {
        log.append("OK".equals(reply) ? "OK\n" : (reply.isEmpty() ? "(empty)\n" : reply + "\n"));
    }

    private String read(String command) throws IOException {
        return readWith(link, command);
    }

    private String readWith(Exchange ex, String command) throws IOException {
        String raw = sendWith(ex, command);
        try {
            String reply = IsoTp.assemble(raw, "504", command);
            if (reply == null) log.append("No reply from 504\n");
            else if (reply.matches("7F" + command.substring(0, 2) + "..")) {
                log.append("Negative reply · ").append(reply).append('\n');
                if (command.equals("1800FF00") || command.equals("14FF00")) return reply;
            } else if (command.equals("1092") && reply.startsWith("50")) return reply;
            else if (command.equals("1081") && reply.startsWith("50")) return reply;
            else if (command.equals("1101") && reply.startsWith("51")) return reply;
            else if (command.equals("14FF00") && reply.startsWith("54")) return reply;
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
        } catch (IllegalArgumentException exn) {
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
            logAtReply(send("ATAL"));
        }
        return null;
    }

    private boolean restoreEtacsFilter(boolean cleanup) throws IOException {
        Exchange ex = cleanup ? cleanupLink : link;
        boolean ok = true;
        for (String cmd : SETUP) {
            ok &= sendExpectOk(ex, cmd);
        }
        ok &= sendExpectOk(ex, "ATCAF1");
        logAtReply(sendWith(ex, "ATSTFF"));
        return ok;
    }

    private boolean openExtendedSession() throws IOException {
        String sess = read("1092");
        if (sess == null) {
            log.append("Retrying extended session\n");
            sess = read("1092");
        }
        if (sess != null) {
            log.append("504 · ").append(sess).append('\n');
            return true;
        }
        return false;
    }

    private void closeExtendedSession() {
        try {
            String closed = readWith(cleanupLink, "1081");
            if (closed != null) log.append("504 · ").append(closed).append('\n');
        } catch (IOException ignored) {
            log.append("Session close skipped\n");
        }
        show();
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

    String runFull() throws IOException {
        String setupError = setupChannel(true);
        if (setupError != null) return setupError;

        boolean extendedSession = false;
        try {
            if (!openExtendedSession()) {
                result = "ETACS session unavailable";
                show();
                return "ETACS did not open diagnostic session 10 92. No changes made.";
            }
            extendedSession = true;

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

            String dtcRaw = read("1800FF00");
            EtacsDtc.Result dtcs = EtacsDtc.decodePayload(dtcRaw);
            if (dtcRaw != null) {
                log.append("504 · ").append(dtcRaw.startsWith("58") ? "58 · " + dtcs.entries.size() + " DTCs\n" : dtcRaw + "\n");
            }

            result = formatCaptureSummary(result, variantData, variantTrailer, customData, dtcs);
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
            if (extendedSession) closeExtendedSession();
        }
    }

    /**
     * Phase 2 Custom coding write (3B B2) with live profile check, exact length check,
     * segmented ISO-TP TX (+ ATCAF1 fallback), mandatory read-back verification, and ETACS DTC check.
     */
    WriteOutcome writeCustom(String expectedPart, byte[] targetCustom) throws IOException {
        if (targetCustom == null || targetCustom.length < EtacsCatalog.MIN_CUSTOM_BYTES) {
            return finishWrite(false, false, false, "Custom coding payload is missing or too short.", null);
        }
        String setupError = setupChannel(true);
        if (setupError != null) return finishWrite(false, false, false, setupError, null);
        logAtReply(send("ATSTFF"));

        boolean extendedSession = false;
        try {
            if (!openExtendedSession()) {
                result = "ETACS session unavailable";
                return finishWrite(false, false, false, "ETACS did not open diagnostic session 10 92. Nothing written.", null);
            }
            extendedSession = true;

            String id = read("1A87");
            if (id == null || id.length() < 32 || !part(id).matches("8637[A-Z][0-9]{3}")) {
                result = "ETACS identity unconfirmed";
                return finishWrite(false, false, false, "Could not verify ETACS part number. Nothing written.", null);
            }
            String partNo = part(id);
            int diagVersion = Integer.parseInt(id.substring(8, 12), 16);
            log.append("504 · ").append(id).append('\n');
            if (!EtacsCatalog.supportsPart(partNo)
                    || (expectedPart != null && !expectedPart.isEmpty() && !expectedPart.equalsIgnoreCase(partNo))) {
                result = "ETACS part mismatch · " + partNo;
                return finishWrite(false, false, false,
                        "ETACS part mismatch (expected " + expectedPart + ", got " + partNo + "). Nothing written.", null);
            }
            String sw = read("1A9C");
            String swPart = (sw != null && sw.length() >= 32) ? part(sw) : "";
            if (sw != null) log.append("504 · ").append(sw).append('\n');
            String vinHex = read("1A90");
            String vin = vinHex != null ? ascii(vinHex, 0, vinHex.length()).toUpperCase(Locale.ROOT) : "";

            result = "ETACS profile matched · " + partNo + "\nDiagnostic version · " + diagVersion
                    + "\nSoftware part · " + (swPart.isEmpty() ? "unavailable" : swPart);

            String freshHex = read("21B2");
            if (freshHex == null) {
                return finishWrite(false, false, false, "Could not read current Custom coding before write. Nothing written.", null);
            }
            byte[] fresh = EtacsCatalog.parseHex(freshHex);
            log.append("504 · 61B2 · ").append(fresh.length).append(" bytes (live)\n");
            if (fresh.length != targetCustom.length) {
                return finishWrite(false, false, false,
                        "Custom length mismatch (unit has " + fresh.length + " bytes, staged has " + targetCustom.length + "). Nothing written.", null);
            }
            if (Arrays.equals(fresh, targetCustom)) {
                Capture same = new Capture(partNo, swPart, diagVersion, vin, null, null, fresh, null, "Live Custom (unchanged)");
                result = formatCaptureSummary(result, new byte[0], new byte[0], fresh, null);
                return finishWrite(true, false, false, "ETACS already has these Custom settings. No write needed.", same);
            }

            recordPreWriteBackup(vin, partNo, EtacsCatalog.Bank.CUSTOM, fresh);

            byte[] message = join(new byte[]{0x3B, (byte) 0xB2}, targetCustom);
            log.append("Writing Custom · ").append(targetCustom.length)
               .append(" bytes (CRC ").append(CodingFile.crc16(EtacsCatalog.toHex(targetCustom))).append(")\n");
            String reply = sendSegmentedWrite(message, true);
            boolean ack = reply != null && reply.startsWith("7BB2");
            if (reply != null) log.append("Write reply · ").append(reply).append('\n');

            // Always read back live Custom bytes to verify persistence.
            String verifyHex = read("21B2");
            byte[] after = verifyHex != null ? EtacsCatalog.parseHex(verifyHex) : new byte[0];
            boolean verified = Arrays.equals(after, targetCustom);
            if (verifyHex != null) {
                log.append("Read-back 61B2 · ").append(verified ? "VERIFIED MATCH\n" : "MISMATCH\n");
            }

            String dtcRaw = read("1800FF00");
            EtacsDtc.Result dtcs = EtacsDtc.decodePayload(dtcRaw);

            if (ack || verified) {
                byte[] finalCustom = verified ? after : targetCustom;
                result = formatCaptureSummary(result, new byte[0], new byte[0], finalCustom, dtcs);
                Capture updated = new Capture(partNo, swPart, diagVersion, vin, null, null, finalCustom, dtcs, "Live Custom (verified write)");
                String msg = verified
                        ? "Custom coding written and verified by read-back."
                        : "Custom coding accepted (7B B2), but read-back could not be confirmed. Re-read ETACS to verify.";
                return finishWrite(true, true, false, msg, updated);
            }

            result = formatCaptureSummary(result, new byte[0], new byte[0], fresh, dtcs);
            return finishWrite(false, false, false,
                    "ETACS rejected Custom write" + formatNrc(reply) + ".", null);
        } finally {
            if (extendedSession) closeExtendedSession();
        }
    }

    /**
     * Phase 2 Variant coding write (3B B0) with strict Mitsubishi safety sequence:
     * live ID & length check -> preserve 4-byte trailer -> disable DTC storage (85 02) ->
     * re-open 10 92 -> SecurityAccess (27 01 / 27 02) -> segmented 3B B0 ->
     * always re-enable DTC storage in finally -> ETACS reboot (11 01) -> reconnect ->
     * post-reboot Variant + Custom + DTC read-back.
     */
    WriteOutcome writeVariant(String expectedPart, byte[] targetVariant) throws IOException {
        if (targetVariant == null || targetVariant.length < EtacsCatalog.MIN_VARIANT_BYTES) {
            return finishWrite(false, false, false, "Variant coding payload is missing or too short.", null);
        }
        String setupError = setupChannel(true);
        if (setupError != null) return finishWrite(false, false, false, setupError, null);
        logAtReply(send("ATSTFF"));

        boolean extendedSession = false;
        boolean dtcDisabled = false;
        try {
            if (!openExtendedSession()) {
                result = "ETACS session unavailable";
                return finishWrite(false, false, false, "ETACS did not open diagnostic session 10 92. Nothing written.", null);
            }
            extendedSession = true;

            String id = read("1A87");
            if (id == null || id.length() < 32 || !part(id).matches("8637[A-Z][0-9]{3}")) {
                result = "ETACS identity unconfirmed";
                return finishWrite(false, false, false, "Could not verify ETACS part number. Nothing written.", null);
            }
            String partNo = part(id);
            int diagVersion = Integer.parseInt(id.substring(8, 12), 16);
            log.append("504 · ").append(id).append('\n');
            if (!EtacsCatalog.supportsPart(partNo)
                    || (expectedPart != null && !expectedPart.isEmpty() && !expectedPart.equalsIgnoreCase(partNo))) {
                result = "ETACS part mismatch · " + partNo;
                return finishWrite(false, false, false,
                        "ETACS part mismatch (expected " + expectedPart + ", got " + partNo + "). Nothing written.", null);
            }
            int family = EtacsSecurity.familyForEtacs(partNo);
            if (family == 0) {
                return finishWrite(false, false, false,
                        "Unknown SecurityAccess family for " + partNo + ". Nothing written.", null);
            }
            String sw = read("1A9C");
            String swPart = (sw != null && sw.length() >= 32) ? part(sw) : "";
            if (sw != null) log.append("504 · ").append(sw).append('\n');
            String vinHex = read("1A90");
            String vin = vinHex != null ? ascii(vinHex, 0, vinHex.length()).toUpperCase(Locale.ROOT) : "";

            result = "ETACS profile matched · " + partNo + "\nDiagnostic version · " + diagVersion
                    + "\nSoftware part · " + (swPart.isEmpty() ? "unavailable" : swPart);

            String freshVarHex = read("21B0");
            if (freshVarHex == null) {
                return finishWrite(false, false, false, "Could not read live Variant coding before write. Nothing written.", null);
            }
            byte[] freshWhole = EtacsCatalog.parseHex(freshVarHex);
            log.append("504 · 61B0 · ").append(freshWhole.length).append(" bytes (live)\n");
            if (freshWhole.length < EtacsCatalog.MIN_VARIANT_BYTES + 4
                    || freshWhole.length - 4 != targetVariant.length) {
                return finishWrite(false, false, false,
                        "Variant length mismatch (unit has " + Math.max(0, freshWhole.length - 4)
                                + " data bytes, staged has " + targetVariant.length + "). Nothing written.", null);
            }
            byte[] freshData = Arrays.copyOf(freshWhole, freshWhole.length - 4);
            byte[] liveTrailer = Arrays.copyOfRange(freshWhole, freshWhole.length - 4, freshWhole.length);
            byte[] desiredWhole = join(targetVariant, liveTrailer);
            if (Arrays.equals(freshWhole, desiredWhole)) {
                Capture same = new Capture(partNo, swPart, diagVersion, vin, freshData, liveTrailer, null, null, "Live Variant (unchanged)");
                result = formatCaptureSummary(result, freshData, liveTrailer, new byte[0], null);
                return finishWrite(true, false, false, "ETACS already has these Variant settings. No write needed.", same);
            }

            recordPreWriteBackup(vin, partNo, EtacsCatalog.Bank.VARIANT, freshData);

            // Disable DTC storage across CAN buses while writing Variant.
            dtcDisabled = true;
            if (!setDtcStorage(false, false)) {
                return finishWrite(false, false, false,
                        "Adapter rejected CAN header/filter setup during DTC suppression. Nothing written.", null);
            }

            if (!openExtendedSession()) {
                return finishWrite(false, false, false, "ETACS did not re-open session 10 92 before SecurityAccess. Nothing written.", null);
            }

            if (!unlock(family)) {
                return finishWrite(false, false, false, "ETACS SecurityAccess denied. Variant was not written.", null);
            }

            byte[] message = join(new byte[]{0x3B, (byte) 0xB0}, desiredWhole);
            log.append("Writing Variant · ").append(targetVariant.length)
               .append(" bytes + 4-byte trailer (CRC ")
               .append(CodingFile.crc16(EtacsCatalog.toHex(targetVariant))).append(")\n");
            String reply = sendSegmentedWrite(message, false);
            if (reply != null) log.append("Write reply · ").append(reply).append('\n');

            boolean ack = reply != null && reply.startsWith("7BB0");
            boolean landed = false;
            if (!ack) {
                String checkHex = read("21B0");
                if (checkHex != null && Arrays.equals(EtacsCatalog.parseHex(checkHex), desiredWhole)) {
                    landed = true;
                    log.append("Read-back 61B0 · landed without write reply\n");
                }
            }
            if (!ack && !landed) {
                return finishWrite(false, false, false,
                        "ETACS rejected Variant write" + formatNrc(reply) + ".", null);
            }

            // Re-enable DTC storage before rebooting ETACS.
            setDtcStorage(true, false);
            dtcDisabled = false;

            pause(50L);
            log.append("Rebooting ETACS (11 01)\n");
            send("1101");
            log.append("sent\n");
            pause(50L);

            boolean cameBack = false;
            for (int attempt = 0; attempt < 6; attempt++) {
                String sess = read("1092");
                if (sess != null) {
                    log.append("ETACS online after reboot (").append(sess).append(")\n");
                    cameBack = true;
                    break;
                }
                pause(400L);
            }

            byte[] finalVar = targetVariant;
            byte[] finalTrailer = liveTrailer;
            byte[] postCustom = new byte[0];
            EtacsDtc.Result dtcs = null;
            boolean verified = false;
            if (cameBack) {
                String postVarHex = read("21B0");
                if (postVarHex != null) {
                    byte[] postWhole = EtacsCatalog.parseHex(postVarHex);
                    if (postWhole.length >= EtacsCatalog.MIN_VARIANT_BYTES + 4) {
                        finalVar = Arrays.copyOf(postWhole, postWhole.length - 4);
                        finalTrailer = Arrays.copyOfRange(postWhole, postWhole.length - 4, postWhole.length);
                        verified = Arrays.equals(finalVar, targetVariant);
                        log.append("Post-reboot 61B0 · ").append(verified ? "VERIFIED MATCH\n" : "DIFFERS\n");
                    }
                }
                String postCusHex = read("21B2");
                if (postCusHex != null) {
                    postCustom = EtacsCatalog.parseHex(postCusHex);
                    log.append("Post-reboot 61B2 · ").append(postCustom.length).append(" bytes\n");
                }
                String dtcRaw = read("1800FF00");
                dtcs = EtacsDtc.decodePayload(dtcRaw);
            } else {
                extendedSession = false;
                log.append("ETACS did not answer within reboot window\n");
            }

            result = formatCaptureSummary(result, finalVar, finalTrailer, postCustom, dtcs);
            Capture updated = new Capture(partNo, swPart, diagVersion, vin, finalVar, finalTrailer, postCustom, dtcs,
                    "Live ETACS (post-Variant reboot)");
            String summary = verified
                    ? "Variant written, verified, and ETACS rebooted. Custom coding in ETACS may have been reset — check or restore your .cuf backup."
                    : "Variant written and ETACS rebooted. Re-read ETACS and restore your .cuf Custom backup if needed.";
            return finishWrite(true, true, true, summary, updated);
        } finally {
            if (dtcDisabled) {
                try {
                    setDtcStorage(true, true);
                } catch (IOException ignored) {
                    log.append("Warning: could not re-enable DTC storage\n");
                }
            }
            if (extendedSession) closeExtendedSession();
        }
    }

    /**
     * Clears stored ETACS trouble codes (service 14 FF 00) and immediately re-reads 18 00 FF 00.
     */
    String clearDtcs() throws IOException {
        String setupError = setupChannel(true);
        if (setupError != null) return setupError;
        logAtReply(send("ATSTFF"));

        boolean extendedSession = false;
        try {
            if (!openExtendedSession()) {
                result = "ETACS session unavailable";
                show();
                return "ETACS did not open diagnostic session 10 92. DTCs not cleared.";
            }
            extendedSession = true;
            String cleared = read("14FF00");
            boolean ok = cleared != null && cleared.startsWith("54");
            if (cleared != null) log.append("504 · ").append(cleared).append('\n');

            String dtcRaw = read("1800FF00");
            EtacsDtc.Result dtcs = EtacsDtc.decodePayload(dtcRaw);
            result = (ok ? "ETACS trouble codes cleared.\n\n" : "ETACS did not confirm DTC clear.\n\n") + dtcs.summary;
            show();
            return ok ? "ETACS trouble codes cleared." : "ETACS rejected DTC clear" + formatNrc(cleared) + ".";
        } finally {
            if (extendedSession) closeExtendedSession();
        }
    }

    private WriteOutcome finishWrite(boolean ok, boolean wrote, boolean rebooted, String summary, Capture updated) {
        if (updated != null) capture = updated;
        writeOutcome = new WriteOutcome(ok, wrote, rebooted, summary, updated);
        show();
        return writeOutcome;
    }

    private String formatCaptureSummary(String header, byte[] variantData, byte[] variantTrailer,
                                        byte[] customData, EtacsDtc.Result dtcs) {
        StringBuilder summary = new StringBuilder(header);
        if (variantData.length > 0) {
            String varHex = EtacsCatalog.toHex(variantData);
            summary.append("\n\nVariant data · ").append(variantData.length).append(" bytes (CRC ")
                   .append(CodingFile.crc16(varHex)).append(")\n").append(varHex);
            if (variantTrailer.length > 0) {
                summary.append("\nVariant trailer · ").append(EtacsCatalog.toHex(variantTrailer));
            }
        }
        if (customData.length > 0) {
            String cusHex = EtacsCatalog.toHex(customData);
            mirror = EtacsCatalog.decodeMirrorSetting(customData);
            summary.append("\n\nCustom data · ").append(customData.length).append(" bytes (CRC ")
                   .append(CodingFile.crc16(cusHex)).append(")\n").append(cusHex);
        }
        if (dtcs != null) {
            summary.append("\n\n").append(dtcs.summary);
        }
        return summary.toString();
    }

    private boolean setDtcStorage(boolean enable, boolean cleanup) throws IOException {
        Exchange ex = cleanup ? cleanupLink : link;
        String cmd = enable ? "8502FF0001" : "8502FF0002";
        log.append(enable ? "Enabling DTC storage\n" : "Disabling DTC storage\n");
        boolean ok = true;
        ok &= sendExpectOk(ex, "ATSH7DF");
        ok &= sendExpectOk(ex, "ATCRA001");
        if (ok || enable) {
            sendWith(ex, cmd);
            log.append("sent\n");
            pause(1000L);
        }

        boolean ok2 = sendExpectOk(ex, "ATSH01C");
        ok2 &= sendExpectOk(ex, "ATCRA001");
        if (ok2 || enable) {
            sendWith(ex, cmd);
            log.append("sent\n");
            pause(1000L);
        }

        boolean restored = restoreEtacsFilter(cleanup);
        return ok && ok2 && restored;
    }

    private boolean unlock(int family) throws IOException {
        log.append("2701  ");
        show();
        String seedRaw = link.query("2701");
        String seedReply;
        try {
            seedReply = IsoTp.assemble(seedRaw, "504", "2701");
        } catch (IllegalArgumentException ex) {
            seedReply = IsoTp.parseRawReply(seedRaw, "504", "2701");
        }
        if (seedReply == null || !seedReply.startsWith("6701") || seedReply.length() < 12) {
            log.append("Seed rejected").append(formatNrc(seedReply)).append('\n');
            return false;
        }
        log.append("seed received\n");
        String seedHex = seedReply.substring(4, 12);
        String keyHex = EtacsSecurity.computeKeyHex(family, seedHex);

        log.append("2702  ");
        show();
        String keyCmd = "2702" + keyHex;
        String keyRaw = link.query(keyCmd);
        String keyReply;
        try {
            keyReply = IsoTp.assemble(keyRaw, "504", keyCmd);
        } catch (IllegalArgumentException ex) {
            keyReply = IsoTp.parseRawReply(keyRaw, "504", keyCmd);
        }
        boolean granted = keyReply != null && keyReply.startsWith("6702")
                && keyReply.length() >= 6 && keyReply.substring(4, 6).equals("34");
        log.append(granted ? "access granted\n" : "access denied" + formatNrc(keyReply) + "\n");
        return granted;
    }

    private String sendSegmentedWrite(byte[] payload, boolean allowAutoFallback) throws IOException {
        List<String> frames = IsoTp.segmentFrames(payload);
        String answer = null;
        try {
            logAtReply(send("ATAT0"));
            if (!sendExpectOk(link, "ATCAF0")) {
                log.append("Segmented TX aborted: adapter rejected ATCAF0\n");
            } else {
                logAtReply(send("ATST03"));
                if (!sendExpectOk(link, "ATR0")) {
                    log.append("Segmented TX aborted: adapter rejected ATR0\n");
                } else {
                    send(frames.get(0));
                    log.append("FF\n");
                    pause(10L);
                    for (int i = 1; i < frames.size(); i++) {
                        send(frames.get(i));
                        log.append("CF").append(i).append('\n');
                    }

                    String atr1Raw = send("ATR1");
                    log.append("OK\n");
                    answer = IsoTp.parseRawReply(atr1Raw, "504", "ATR1");
                    if (answer == null || IsoTp.isPending(answer)) {
                        logAtReply(send("ATST73"));
                        for (int tries = 0; tries < 6 && (answer == null || IsoTp.isPending(answer)); tries++) {
                            String pingRaw = send("023E02");
                            String parsed = IsoTp.parseRawReply(pingRaw, "504", "023E02");
                            log.append(parsed == null ? "waiting\n" : parsed + "\n");
                            if (parsed != null && !IsoTp.isPending(parsed)) {
                                answer = parsed;
                                break;
                            }
                        }
                    }
                }
            }
        } finally {
            restoreFormatting();
        }

        if (answer == null && allowAutoFallback) {
            log.append("Retrying write with CAN auto-format\n");
            String hex = EtacsCatalog.toHex(payload);
            String raw = send(hex);
            answer = IsoTp.parseRawReply(raw, "504", hex);
            if (IsoTp.isPending(answer)) {
                for (int tries = 0; tries < 6 && (answer == null || IsoTp.isPending(answer)); tries++) {
                    String pingRaw = send("3E02");
                    String parsed = IsoTp.parseRawReply(pingRaw, "504", "3E02");
                    log.append(parsed == null ? "waiting\n" : parsed + "\n");
                    if (parsed != null && !IsoTp.isPending(parsed)) {
                        answer = parsed;
                        break;
                    }
                }
            } else {
                log.append(answer == null ? "empty\n" : answer + "\n");
            }
        }
        return answer;
    }

    private void restoreFormatting() {
        for (String cmd : new String[]{"ATAT1", "ATFCSM1", "ATCAF1", "ATR1", "ATSTFF"}) {
            try {
                cleanupLink.query(cmd);
            } catch (IOException ignored) {}
        }
    }

    private static byte[] join(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static String formatNrc(String reply) {
        if (reply == null || reply.length() < 6 || !reply.startsWith("7F")) return "";
        String nrc = reply.substring(4, 6).toUpperCase(Locale.ROOT);
        if (nrc.equals("11")) return " (NRC 0x11: service not supported)";
        if (nrc.equals("12")) return " (NRC 0x12: sub-function not supported)";
        if (nrc.equals("13")) return " (NRC 0x13: incorrect message length)";
        if (nrc.equals("22")) return " (NRC 0x22: conditions not correct)";
        if (nrc.equals("31")) return " (NRC 0x31: value not supported by ETACS)";
        if (nrc.equals("33")) return " (NRC 0x33: security access denied)";
        if (nrc.equals("35")) return " (NRC 0x35: invalid key)";
        if (nrc.equals("36")) return " (NRC 0x36: exceeded attempts)";
        if (nrc.equals("37")) return " (NRC 0x37: required time delay not expired)";
        return " (NRC 0x" + nrc + ")";
    }
}
