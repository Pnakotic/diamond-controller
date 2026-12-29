package app.asx.adaptercheck;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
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
        final boolean integrityValid;
        final boolean fromLive;

        Capture(String part, String software, int diagVersion, String vin,
                byte[] variantData, byte[] variantTrailer, byte[] customData,
                EtacsDtc.Result dtcs, String sourceLabel) {
            this(part, software, diagVersion, vin, variantData, variantTrailer, customData,
                    dtcs, sourceLabel, true, true);
        }

        Capture(String part, String software, int diagVersion, String vin,
                byte[] variantData, byte[] variantTrailer, byte[] customData,
                EtacsDtc.Result dtcs, String sourceLabel, boolean integrityValid, boolean fromLive) {
            this.part = part == null ? "" : part.trim().toUpperCase(Locale.ROOT);
            this.software = software == null ? "" : software;
            this.diagVersion = diagVersion;
            this.vin = vin == null ? "" : vin.trim().toUpperCase(Locale.ROOT);
            this.variantData = variantData == null ? new byte[0] : Arrays.copyOf(variantData, variantData.length);
            this.variantTrailer = variantTrailer == null ? new byte[0] : Arrays.copyOf(variantTrailer, variantTrailer.length);
            this.customData = customData == null ? new byte[0] : Arrays.copyOf(customData, customData.length);
            this.dtcs = dtcs;
            this.sourceLabel = sourceLabel == null ? "" : sourceLabel;
            this.integrityValid = integrityValid;
            this.fromLive = fromLive;
        }

        boolean hasVariant() { return variantData.length > 0; }
        boolean hasCustom() { return customData.length > 0; }
        boolean hasCoding() { return hasVariant() || hasCustom(); }
        boolean hasKnownSupportedPart() { return !part.isEmpty() && EtacsCatalog.supportsPart(part); }
    }

    static final class WriteOutcome {
        final boolean ok;
        final boolean wrote;
        final boolean rebooted;
        final boolean verified;
        final boolean uncertain;
        final String summary;
        final Capture updatedCapture;

        WriteOutcome(boolean ok, boolean wrote, boolean rebooted, String summary, Capture updatedCapture) {
            this(ok, wrote, rebooted, ok && wrote, false, summary, updatedCapture);
        }

        WriteOutcome(boolean ok, boolean wrote, boolean rebooted, boolean verified, boolean uncertain,
                     String summary, Capture updatedCapture) {
            this.ok = ok;
            this.wrote = wrote;
            this.rebooted = rebooted;
            this.verified = verified;
            this.uncertain = uncertain;
            this.summary = summary;
            this.updatedCapture = updatedCapture;
        }
    }

    private static final class TransferResult {
        final String reply;
        final boolean formatRestored;
        final boolean transmitted;

        TransferResult(String reply, boolean formatRestored, boolean transmitted) {
            this.reply = reply;
            this.formatRestored = formatRestored;
            this.transmitted = transmitted;
        }
    }

    private static final String ASX_ID = "5A8704820013FF17013A020338363337413634342020";
    private static final String ASX_SOFTWARE = "5A9C0104820013FF3A020338363337413634342D42";
    static final String[] SETUP = {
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
    private boolean rawFormattingActive = false;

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

    private boolean recordPreWriteBackup(String vin, String part, EtacsCatalog.Bank bank, byte[] liveData) {
        if (backupSink == null) return true;
        if (liveData == null || liveData.length == 0) {
            log.append("Auto-backup error · missing live ").append(bank).append(" data\n");
            return false;
        }
        String saved = backupSink.savePreWrite(vin, part, bank, Arrays.copyOf(liveData, liveData.length));
        if (saved != null && !saved.isEmpty()) {
            log.append("Auto-backup saved (").append(bank).append(") · ").append(saved).append('\n');
            return true;
        }
        log.append("Auto-backup failed (").append(bank).append(") · write blocked\n");
        return false;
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
            } else if (command.equals("1092") && reply.startsWith("5092")) return reply;
            else if (command.equals("1081") && reply.startsWith("5081")) return reply;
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

    private static String checkStagedVehicleIdentity(boolean fullRestore,
                                                     String expectedVin, String expectedSoftware,
                                                     String liveVin, String liveSoftware) {
        if (fullRestore) return null;
        String liveV = liveVin == null ? "" : liveVin.trim().toUpperCase(Locale.ROOT);
        String liveSw = liveSoftware == null ? "" : liveSoftware.trim().toUpperCase(Locale.ROOT);
        if (expectedVin != null) {
            String reqV = expectedVin.trim().toUpperCase(Locale.ROOT);
            if (!reqV.equalsIgnoreCase(liveV)) {
                if (!reqV.isEmpty() && liveV.isEmpty()) {
                    return "Vehicle VIN unavailable on connected ECU (expected " + BackupLibrary.maskVin(reqV)
                            + "). Re-read ETACS before writing. Nothing written.";
                }
                if (reqV.isEmpty() && !liveV.isEmpty()) {
                    return "Vehicle VIN changed on connected ECU (original capture had no VIN, live ECU reports "
                            + BackupLibrary.maskVin(liveV) + "). Re-read ETACS before writing. Nothing written.";
                }
                return "Vehicle VIN mismatch (expected " + BackupLibrary.maskVin(reqV)
                        + ", connected ECU is " + BackupLibrary.maskVin(liveV)
                        + "). Re-read ETACS for this vehicle before writing. Nothing written.";
            }
        }
        if (expectedSoftware != null) {
            String reqSw = expectedSoftware.trim().toUpperCase(Locale.ROOT);
            if (!reqSw.isEmpty() && !reqSw.equalsIgnoreCase(liveSw)) {
                if (liveSw.isEmpty()) {
                    return "ETACS software part unavailable on connected ECU (expected " + reqSw
                            + "). Re-read ETACS before writing. Nothing written.";
                }
                return "ETACS software mismatch (expected " + reqSw + ", got " + liveSw
                        + "). Re-read ETACS before writing. Nothing written.";
            }
        }
        return null;
    }

    WriteOutcome writeCustom(String expectedPart, byte[] targetCustom) throws IOException {
        return writeCustom(expectedPart, targetCustom, null, true, null, null);
    }

    /**
     * Phase 2 Custom coding write (3B B2) with strict identity match (#21, #125), staged baseline drift check (#19),
     * mandatory pre-write backup (#16), verified formatting recovery (#23), and honest read-back verification (#17).
     */
    WriteOutcome writeCustom(String expectedPart, byte[] targetCustom,
                             byte[] expectedBaseline, boolean fullRestore) throws IOException {
        return writeCustom(expectedPart, targetCustom, expectedBaseline, fullRestore, null, null);
    }

    WriteOutcome writeCustom(String expectedPart, byte[] targetCustom,
                             byte[] expectedBaseline, boolean fullRestore,
                             String expectedVin, String expectedSoftware) throws IOException {
        if (targetCustom == null || targetCustom.length < EtacsCatalog.MIN_CUSTOM_BYTES) {
            return finishWrite(false, false, false, false, false, "Custom coding payload is missing or too short.", null);
        }
        String reqPart = expectedPart == null ? "" : expectedPart.trim().toUpperCase(Locale.ROOT);
        if (reqPart.isEmpty() || !EtacsCatalog.supportsPart(reqPart)) {
            return finishWrite(false, false, false, false, false,
                    "Missing or unsupported expected ETACS part number. Nothing written.", null);
        }
        if (!fullRestore && (expectedBaseline == null || expectedBaseline.length != targetCustom.length)) {
            return finishWrite(false, false, false, false, false,
                    "Missing reviewed Custom baseline. Re-read ETACS before writing.", null);
        }
        String setupError = setupChannel(true);
        if (setupError != null) return finishWrite(false, false, false, false, false, setupError, null);
        logAtReply(send("ATSTFF"));

        boolean extendedSession = false;
        try {
            if (!openExtendedSession()) {
                result = "ETACS session unavailable";
                return finishWrite(false, false, false, false, false,
                        "ETACS did not open diagnostic session 10 92. Nothing written.", null);
            }
            extendedSession = true;

            String id = read("1A87");
            if (id == null || id.length() < 32 || !part(id).matches("8637[A-Z][0-9]{3}")) {
                result = "ETACS identity unconfirmed";
                return finishWrite(false, false, false, false, false,
                        "Could not verify ETACS part number. Nothing written.", null);
            }
            String partNo = part(id);
            int diagVersion = Integer.parseInt(id.substring(8, 12), 16);
            log.append("504 · ").append(id).append('\n');
            if (!EtacsCatalog.supportsPart(partNo) || !reqPart.equalsIgnoreCase(partNo)) {
                result = "ETACS part mismatch · " + partNo;
                return finishWrite(false, false, false, false, false,
                        "ETACS part mismatch (expected " + reqPart + ", got " + partNo + "). Nothing written.", null);
            }
            String sw = read("1A9C");
            String swPart = (sw != null && sw.length() >= 32) ? part(sw) : "";
            if (sw != null) log.append("504 · ").append(sw).append('\n');
            String vinHex = read("1A90");
            String vin = vinHex != null ? ascii(vinHex, 0, vinHex.length()).toUpperCase(Locale.ROOT) : "";

            String identityError = checkStagedVehicleIdentity(fullRestore, expectedVin, expectedSoftware, vin, swPart);
            if (identityError != null) {
                result = "ETACS vehicle identity mismatch · " + partNo;
                return finishWrite(false, false, false, false, false, identityError, null);
            }

            result = "ETACS profile matched · " + partNo + "\nDiagnostic version · " + diagVersion
                    + "\nSoftware part · " + (swPart.isEmpty() ? "unavailable" : swPart);

            String freshHex = read("21B2");
            if (freshHex == null) {
                return finishWrite(false, false, false, false, false,
                        "Could not read current Custom coding before write. Nothing written.", null);
            }
            byte[] fresh = EtacsCatalog.parseHex(freshHex);
            log.append("504 · 61B2 · ").append(fresh.length).append(" bytes (live)\n");
            if (fresh.length != targetCustom.length) {
                return finishWrite(false, false, false, false, false,
                        "Custom length mismatch (unit has " + fresh.length + " bytes, staged has " + targetCustom.length + "). Nothing written.", null);
            }
            if (Arrays.equals(fresh, targetCustom)) {
                Capture same = new Capture(partNo, swPart, diagVersion, vin, null, null, fresh, null,
                        "Live Custom (unchanged)", true, true);
                result = formatCaptureSummary(result, new byte[0], new byte[0], fresh, null);
                return finishWrite(true, false, false, true, false,
                        "ETACS already has these Custom settings. No write needed.", same);
            }
            if (!fullRestore && !Arrays.equals(fresh, expectedBaseline)) {
                Capture drifted = new Capture(partNo, swPart, diagVersion, vin, null, null, fresh, null,
                        "Live Custom (refreshed after drift)", true, true);
                result = formatCaptureSummary(result, new byte[0], new byte[0], fresh, null);
                return finishWrite(false, false, false, false, false,
                        "Live Custom coding changed since your last read. Review the refreshed live settings and re-confirm before writing.", drifted);
            }

            if (!recordPreWriteBackup(vin, partNo, EtacsCatalog.Bank.CUSTOM, fresh)) {
                result = formatCaptureSummary(result, new byte[0], new byte[0], fresh, null);
                return finishWrite(false, false, false, false, false,
                        "Pre-write Custom backup failed. Write blocked — nothing written.", null);
            }

            byte[] message = join(new byte[]{0x3B, (byte) 0xB2}, targetCustom);
            log.append("Writing Custom · ").append(targetCustom.length)
               .append(" bytes (CRC ").append(CodingFile.crc16(EtacsCatalog.toHex(targetCustom))).append(")\n");
            TransferResult tx = sendSegmentedWrite(message, true);
            String reply = tx.reply;
            boolean ack = reply != null && reply.startsWith("7BB2");
            if (reply != null) log.append("Write reply · ").append(reply).append('\n');

            if (!tx.formatRestored) {
                extendedSession = false;
                return finishWrite(false, tx.transmitted, false, false, true,
                        "Adapter rejected CAN formatting recovery (ATCAF1/ATR1) after write attempt. Write state is uncertain — power-cycle the adapter and re-read ETACS.",
                        null);
            }

            // Always read back live Custom bytes to verify persistence. Never substitute target bytes as live.
            String verifyHex = read("21B2");
            byte[] after = verifyHex != null ? EtacsCatalog.parseHex(verifyHex) : new byte[0];
            boolean readBackPresent = verifyHex != null && after.length == targetCustom.length;
            boolean verified = readBackPresent && Arrays.equals(after, targetCustom);
            if (readBackPresent) {
                log.append("Read-back 61B2 · ").append(verified ? "VERIFIED MATCH\n" : "MISMATCH\n");
            } else {
                log.append("Read-back 61B2 · UNAVAILABLE\n");
            }

            String dtcRaw = read("1800FF00");
            EtacsDtc.Result dtcs = EtacsDtc.decodePayload(dtcRaw);

            if (verified) {
                result = formatCaptureSummary(result, new byte[0], new byte[0], after, dtcs);
                Capture updated = new Capture(partNo, swPart, diagVersion, vin, null, null, after, dtcs,
                        "Live Custom (verified write)", true, true);
                return finishWrite(true, true, false, true, false,
                        "Custom coding written and verified by read-back.", updated);
            }

            boolean definitiveNrc = reply != null && reply.startsWith("7F") && !IsoTp.isPending(reply);

            if (readBackPresent) {
                boolean changedOnEcu = !Arrays.equals(after, fresh);
                result = formatCaptureSummary(result, new byte[0], new byte[0], after, dtcs);
                Capture actual = new Capture(partNo, swPart, diagVersion, vin, null, null, after, dtcs,
                        "Live Custom (read-back mismatch)", true, true);
                if (ack) {
                    return finishWrite(false, changedOnEcu, false, false, false,
                            "Verification FAILED: ETACS accepted 3B B2, but live 21 B2 read-back does not match target bytes. Re-read ETACS before editing.",
                            actual);
                }
                if (changedOnEcu) {
                    String msg = definitiveNrc
                            ? "WARNING: ETACS rejected Custom write" + formatNrc(reply)
                                + ", but live 21 B2 read-back differs from both original and target bytes. Re-read ETACS before editing."
                            : "WARNING: Custom write was not confirmed" + formatNrc(reply)
                                + " and live 21 B2 read-back differs from both original and target bytes. Re-read ETACS before editing.";
                    return finishWrite(false, true, false, false, true, msg, actual);
                }
                String msg = definitiveNrc
                        ? "ETACS rejected Custom write" + formatNrc(reply) + " — live read-back confirmed Custom is unchanged."
                        : "ETACS did not confirm Custom write" + formatNrc(reply) + " — live read-back confirmed Custom is unchanged.";
                return finishWrite(false, false, false, false, false, msg, actual);
            }

            // Read-back unavailable: do NOT claim success and do NOT fabricate a live capture from target bytes.
            result = formatCaptureSummary(result, new byte[0], new byte[0], new byte[0], dtcs);
            String msg;
            if (ack) {
                msg = "Verification UNCERTAIN: ETACS accepted 3B B2, but live 21 B2 read-back was unavailable. Re-read ETACS before editing.";
            } else if (definitiveNrc) {
                msg = "ETACS rejected Custom write" + formatNrc(reply) + " and read-back was unavailable. Re-read ETACS to verify state.";
            } else {
                msg = "Verification UNCERTAIN: Custom write was transmitted without final confirmation" + formatNrc(reply)
                        + " and live 21 B2 read-back was unavailable. Re-read ETACS before editing.";
            }
            return finishWrite(false, ack || tx.transmitted, false, false, true, msg, null);
        } finally {
            if (extendedSession && !rawFormattingActive) closeExtendedSession();
        }
    }

    WriteOutcome writeVariant(String expectedPart, byte[] targetVariant) throws IOException {
        return writeVariant(expectedPart, targetVariant, null, true, null, null);
    }

    /**
     * Phase 2 Variant coding write (3B B0) with strict Mitsubishi safety sequence:
     * exact identity check (#21, #125) -> live Variant & Custom read (#15) -> baseline drift check (#19) ->
     * mandatory pre-write backups of BOTH live banks (#15/#16) -> disable DTC storage (85 02) ->
     * re-open 10 92 -> SecurityAccess (27 01 / 27 02) -> segmented 3B B0 + verified formatting recovery (#23) ->
     * verified DTC storage re-enable with cleanup retry (#18) -> checked ETACS reboot 11 01 (#22) ->
     * honest post-reboot Variant + Custom + DTC read-back (#17).
     */
    WriteOutcome writeVariant(String expectedPart, byte[] targetVariant,
                              byte[] expectedBaseline, boolean fullRestore) throws IOException {
        return writeVariant(expectedPart, targetVariant, expectedBaseline, fullRestore, null, null);
    }

    WriteOutcome writeVariant(String expectedPart, byte[] targetVariant,
                              byte[] expectedBaseline, boolean fullRestore,
                              String expectedVin, String expectedSoftware) throws IOException {
        if (targetVariant == null || targetVariant.length < EtacsCatalog.MIN_VARIANT_BYTES) {
            return finishWrite(false, false, false, false, false, "Variant coding payload is missing or too short.", null);
        }
        String reqPart = expectedPart == null ? "" : expectedPart.trim().toUpperCase(Locale.ROOT);
        if (reqPart.isEmpty() || !EtacsCatalog.supportsPart(reqPart)) {
            return finishWrite(false, false, false, false, false,
                    "Missing or unsupported expected ETACS part number. Nothing written.", null);
        }
        if (!fullRestore && (expectedBaseline == null || expectedBaseline.length != targetVariant.length)) {
            return finishWrite(false, false, false, false, false,
                    "Missing reviewed Variant baseline. Re-read ETACS before writing.", null);
        }
        String setupError = setupChannel(true);
        if (setupError != null) return finishWrite(false, false, false, false, false, setupError, null);
        logAtReply(send("ATSTFF"));

        boolean extendedSession = false;
        boolean dtcDisabled = false;
        boolean dtcCleanupTried = false;
        try {
            if (!openExtendedSession()) {
                result = "ETACS session unavailable";
                return finishWrite(false, false, false, false, false,
                        "ETACS did not open diagnostic session 10 92. Nothing written.", null);
            }
            extendedSession = true;

            String id = read("1A87");
            if (id == null || id.length() < 32 || !part(id).matches("8637[A-Z][0-9]{3}")) {
                result = "ETACS identity unconfirmed";
                return finishWrite(false, false, false, false, false,
                        "Could not verify ETACS part number. Nothing written.", null);
            }
            String partNo = part(id);
            int diagVersion = Integer.parseInt(id.substring(8, 12), 16);
            log.append("504 · ").append(id).append('\n');
            if (!EtacsCatalog.supportsPart(partNo) || !reqPart.equalsIgnoreCase(partNo)) {
                result = "ETACS part mismatch · " + partNo;
                return finishWrite(false, false, false, false, false,
                        "ETACS part mismatch (expected " + reqPart + ", got " + partNo + "). Nothing written.", null);
            }
            int family = EtacsSecurity.familyForEtacs(partNo);
            if (family == 0) {
                return finishWrite(false, false, false, false, false,
                        "Unknown SecurityAccess family for " + partNo + ". Nothing written.", null);
            }
            String sw = read("1A9C");
            String swPart = (sw != null && sw.length() >= 32) ? part(sw) : "";
            if (sw != null) log.append("504 · ").append(sw).append('\n');
            String vinHex = read("1A90");
            String vin = vinHex != null ? ascii(vinHex, 0, vinHex.length()).toUpperCase(Locale.ROOT) : "";

            String identityError = checkStagedVehicleIdentity(fullRestore, expectedVin, expectedSoftware, vin, swPart);
            if (identityError != null) {
                result = "ETACS vehicle identity mismatch · " + partNo;
                return finishWrite(false, false, false, false, false, identityError, null);
            }

            result = "ETACS profile matched · " + partNo + "\nDiagnostic version · " + diagVersion
                    + "\nSoftware part · " + (swPart.isEmpty() ? "unavailable" : swPart);

            String freshVarHex = read("21B0");
            if (freshVarHex == null) {
                return finishWrite(false, false, false, false, false,
                        "Could not read live Variant coding before write. Nothing written.", null);
            }
            byte[] freshWhole = EtacsCatalog.parseHex(freshVarHex);
            log.append("504 · 61B0 · ").append(freshWhole.length).append(" bytes (live)\n");
            if (freshWhole.length < EtacsCatalog.MIN_VARIANT_BYTES + 4
                    || freshWhole.length - 4 != targetVariant.length) {
                return finishWrite(false, false, false, false, false,
                        "Variant length mismatch (unit has " + Math.max(0, freshWhole.length - 4)
                                + " data bytes, staged has " + targetVariant.length + "). Nothing written.", null);
            }
            byte[] freshData = Arrays.copyOf(freshWhole, freshWhole.length - 4);
            byte[] liveTrailer = Arrays.copyOfRange(freshWhole, freshWhole.length - 4, freshWhole.length);
            byte[] desiredWhole = join(targetVariant, liveTrailer);
            if (Arrays.equals(freshWhole, desiredWhole)) {
                Capture same = new Capture(partNo, swPart, diagVersion, vin, freshData, liveTrailer, null, null,
                        "Live Variant (unchanged)", true, true);
                result = formatCaptureSummary(result, freshData, liveTrailer, new byte[0], null);
                return finishWrite(true, false, false, true, false,
                        "ETACS already has these Variant settings. No write needed.", same);
            }
            if (!fullRestore && !Arrays.equals(freshData, expectedBaseline)) {
                Capture drifted = new Capture(partNo, swPart, diagVersion, vin, freshData, liveTrailer, null, null,
                        "Live Variant (refreshed after drift)", true, true);
                result = formatCaptureSummary(result, freshData, liveTrailer, new byte[0], null);
                return finishWrite(false, false, false, false, false,
                        "Live Variant coding changed since your last read. Review the refreshed live settings and re-confirm before writing.", drifted);
            }

            // Always read live Custom (21 B2) from this connected ECU before modifying Variant (#15).
            String freshCusHex = read("21B2");
            if (freshCusHex == null) {
                return finishWrite(false, false, false, false, false,
                        "Could not read live Custom coding before Variant write. Nothing written.", null);
            }
            byte[] freshCustom = EtacsCatalog.parseHex(freshCusHex);
            log.append("504 · 61B2 · ").append(freshCustom.length).append(" bytes (live pre-write)\n");
            if (freshCustom.length < EtacsCatalog.MIN_CUSTOM_BYTES) {
                return finishWrite(false, false, false, false, false,
                        "Live Custom coding is too short (" + freshCustom.length + " bytes). Nothing written.", null);
            }

            // Both live banks must be backed up before disabling DTC storage or transmitting 3B B0 (#15, #16).
            if (!recordPreWriteBackup(vin, partNo, EtacsCatalog.Bank.VARIANT, freshData)
                    || !recordPreWriteBackup(vin, partNo, EtacsCatalog.Bank.CUSTOM, freshCustom)) {
                result = formatCaptureSummary(result, freshData, liveTrailer, freshCustom, null);
                return finishWrite(false, false, false, false, false,
                        "Could not save pre-write Variant and Custom backups. Write blocked — nothing written.", null);
            }

            // Disable DTC storage across CAN buses while writing Variant.
            dtcDisabled = true;
            DtcStorageResult disRes = setDtcStorage(false, false);
            if (!disRes.allOk()) {
                if (!disRes.filterRestored) extendedSession = false;
                return finishWrite(false, false, false, false, false,
                        "Adapter or CAN error during DTC suppression"
                                + (disRes.errorDetail.isEmpty() ? "" : " (" + disRes.errorDetail + ")")
                                + ". Nothing written.", null);
            }

            if (!openExtendedSession()) {
                return finishWrite(false, false, false, false, false,
                        "ETACS did not re-open session 10 92 before SecurityAccess. Nothing written.", null);
            }

            if (!unlock(family)) {
                return finishWrite(false, false, false, false, false,
                        "ETACS SecurityAccess denied. Variant was not written.", null);
            }

            byte[] message = join(new byte[]{0x3B, (byte) 0xB0}, desiredWhole);
            log.append("Writing Variant · ").append(targetVariant.length)
               .append(" bytes + 4-byte trailer (CRC ")
               .append(CodingFile.crc16(EtacsCatalog.toHex(targetVariant))).append(")\n");
            TransferResult tx = sendSegmentedWrite(message, false);
            String reply = tx.reply;
            if (reply != null) log.append("Write reply · ").append(reply).append('\n');

            if (!tx.formatRestored) {
                return finishWrite(false, tx.transmitted, false, false, true,
                        "Adapter rejected CAN formatting recovery (ATCAF1/ATR1) after Variant write attempt. Write state is uncertain — power-cycle the adapter and re-read ETACS.",
                        null);
            }

            boolean ack = reply != null && reply.startsWith("7BB0");
            boolean landed = false;
            String checkHex = null;
            byte[] checkBytes = null;
            if (!ack) {
                checkHex = read("21B0");
                if (checkHex != null) {
                    checkBytes = EtacsCatalog.parseHex(checkHex);
                    if (Arrays.equals(checkBytes, desiredWhole)) {
                        landed = true;
                        log.append("Read-back 61B0 · landed without write reply\n");
                    }
                }
            }
            if (!ack && !landed) {
                if (!tx.transmitted) {
                    return finishWrite(false, false, false, false, false,
                            "Adapter setup failed before Variant write was transmitted. Nothing written.", null);
                }
                if (checkBytes != null && checkBytes.length >= 4) {
                    if (Arrays.equals(checkBytes, freshWhole)) {
                        String msg = (reply != null && reply.startsWith("7F") && !IsoTp.isPending(reply))
                                ? "ETACS rejected Variant write" + formatNrc(reply) + " — live read-back confirmed Variant is unchanged."
                                : "ETACS did not confirm Variant write" + formatNrc(reply) + " — live read-back confirmed Variant is unchanged.";
                        return finishWrite(false, false, false, false, false, msg, null);
                    }
                    byte[] actualVar = Arrays.copyOf(checkBytes, checkBytes.length - 4);
                    byte[] actualTrailer = Arrays.copyOfRange(checkBytes, checkBytes.length - 4, checkBytes.length);
                    result = formatCaptureSummary(result, actualVar, actualTrailer, freshCustom, null);
                    Capture actual = new Capture(partNo, swPart, diagVersion, vin, actualVar, actualTrailer, freshCustom, null,
                            "Live Variant (read-back mismatch)", true, true);
                    String msg = "WARNING: Variant write was not confirmed" + formatNrc(reply)
                            + " and live 21 B0 read-back differs from both original and target bytes. Re-read ETACS before editing.";
                    return finishWrite(false, true, false, false, true, msg, actual);
                }
                boolean definitiveNrc = reply != null && reply.startsWith("7F") && !IsoTp.isPending(reply);
                if (definitiveNrc) {
                    return finishWrite(false, false, false, false, false,
                            "ETACS rejected Variant write" + formatNrc(reply) + ".", null);
                }
                String msg = "Verification UNCERTAIN: Variant write was transmitted without final confirmation"
                        + formatNrc(reply) + " and live 21 B0 read-back was unavailable. Re-read ETACS before editing.";
                return finishWrite(false, tx.transmitted, false, false, true, msg, null);
            }

            // Re-enable DTC storage before rebooting ETACS; retry on cleanup channel if normal path fails (#18, #59, #60).
            DtcStorageResult reRes = setDtcStorage(true, false);
            if (!reRes.allOk()) {
                log.append("Retrying DTC storage re-enable via cleanup channel\n");
                dtcCleanupTried = true;
                reRes = setDtcStorage(true, true);
            }
            boolean dtcReenabled = reRes.bus1Ok && reRes.bus2Ok;
            boolean etacsRouteConfirmed = reRes.filterRestored;
            if (dtcReenabled) {
                dtcDisabled = false;
            } else {
                log.append("WARNING: DTC storage re-enable could not be confirmed")
                   .append(reRes.errorDetail.isEmpty() ? "" : " (" + reRes.errorDetail + ")")
                   .append('\n');
            }
            boolean dtcUnresolved = !dtcReenabled;
            String dtcWarning = dtcUnresolved
                    ? " WARNING: DTC storage re-enable could not be confirmed"
                      + (reRes.errorDetail.isEmpty() ? "" : " (" + reRes.errorDetail + ")")
                      + " — cycle ignition OFF for 15 s and re-read ETACS."
                    : "";

            // Never send 11 01 reset, read-back verification, or 10 81 close on an unconfirmed CAN route (#59).
            if (!etacsRouteConfirmed) {
                extendedSession = false;
                log.append("WARNING: ETACS CAN route (620 → 504) could not be restored; suppressing reset, verification, and session close.\n");
                String msg = "Variant write accepted, but ETACS CAN header/filter could not be restored after DTC re-enable. "
                        + "Reset and verification were skipped for safety — reconnect on a fresh session, cycle ignition OFF for 15 s, and re-read ETACS."
                        + dtcWarning;
                return finishWrite(false, true, false, false, true, msg, null);
            }

            // Reboot ETACS (11 01) and inspect explicit rejection vs expected reboot silence (#22).
            pause(50L);
            log.append("Rebooting ETACS (11 01)\n");
            String resetRaw = send("1101");
            String resetReply;
            try {
                resetReply = IsoTp.assemble(resetRaw, "504", "1101");
            } catch (IllegalArgumentException ex) {
                resetReply = IsoTp.parseRawReply(resetRaw, "504", "1101");
            }
            boolean resetRejected = resetReply != null && resetReply.startsWith("7F11") && !IsoTp.isPending(resetReply);
            if (resetRejected) {
                log.append("ETACS rejected reboot (11 01)").append(formatNrc(resetReply)).append('\n');
            } else {
                log.append(resetReply == null ? "sent\n" : resetReply + "\n");
            }
            pause(50L);

            boolean cameBack = false;
            if (!resetRejected) {
                for (int attempt = 0; attempt < 6; attempt++) {
                    String sess = read("1092");
                    if (sess != null) {
                        log.append("ETACS online after reboot (").append(sess).append(")\n");
                        cameBack = true;
                        break;
                    }
                    pause(400L);
                }
            }

            boolean confirmedReboot = !resetRejected && cameBack;
            byte[] postVar = null;
            byte[] postTrailer = null;
            byte[] postCustom = new byte[0];
            EtacsDtc.Result dtcs = null;
            boolean verified = false;

            if (cameBack || resetRejected) {
                String postVarHex = read("21B0");
                if (postVarHex != null) {
                    byte[] postWhole = EtacsCatalog.parseHex(postVarHex);
                    if (postWhole.length >= EtacsCatalog.MIN_VARIANT_BYTES + 4) {
                        postVar = Arrays.copyOf(postWhole, postWhole.length - 4);
                        postTrailer = Arrays.copyOfRange(postWhole, postWhole.length - 4, postWhole.length);
                        verified = Arrays.equals(postVar, targetVariant);
                        log.append("Post-write 61B0 · ").append(verified ? "VERIFIED MATCH\n" : "DIFFERS\n");
                    }
                }
                String postCusHex = read("21B2");
                if (postCusHex != null) {
                    postCustom = EtacsCatalog.parseHex(postCusHex);
                    log.append("Post-write 61B2 · ").append(postCustom.length).append(" bytes\n");
                }
                String dtcRaw = read("1800FF00");
                dtcs = EtacsDtc.decodePayload(dtcRaw);
            } else {
                extendedSession = false;
                log.append("ETACS did not answer within reboot window\n");
            }

            // Never substitute targetVariant bytes as live ECU bytes (#17, #22).
            if (postVar == null) {
                result = formatCaptureSummary(result, new byte[0], new byte[0], postCustom, dtcs);
                String msg = resetRejected
                        ? "Variant write accepted, but ETACS rejected reboot (11 01)" + formatNrc(resetReply)
                          + " and read-back was unavailable. Cycle ignition and re-read ETACS." + dtcWarning
                        : (!cameBack
                          ? "Variant write accepted, but ETACS did not reconnect after reboot (11 01). Cycle ignition and re-read ETACS before editing." + dtcWarning
                          : "Variant write accepted and ETACS reconnected, but post-reboot Variant read-back was unavailable. Re-read ETACS before editing." + dtcWarning);
                return finishWrite(false, true, confirmedReboot, false, true, msg, null);
            }

            result = formatCaptureSummary(result, postVar, postTrailer, postCustom, dtcs);
            String label = confirmedReboot
                    ? (verified ? "Live ETACS (post-Variant reboot)" : "Live ETACS (post-Variant mismatch)")
                    : "Live ETACS (reboot unconfirmed)";
            Capture actual = new Capture(partNo, swPart, diagVersion, vin, postVar, postTrailer, postCustom, dtcs,
                    label, true, true);

            if (!verified) {
                String msg = "Verification FAILED: post-write Variant read-back does not match target bytes. Re-read ETACS before editing." + dtcWarning;
                return finishWrite(false, true, confirmedReboot, false, false, msg, actual);
            }

            if (resetRejected) {
                String msg = "Variant bytes matched, but ETACS rejected reboot (11 01)" + formatNrc(resetReply)
                        + ". Cycle ignition OFF for 15 s and re-read ETACS before restoring Custom coding." + dtcWarning;
                return finishWrite(false, true, false, true, false, msg, actual);
            }

            if (dtcUnresolved) {
                String msg = "Variant written, verified, and ETACS rebooted, but" + dtcWarning;
                return finishWrite(false, true, true, true, false, msg, actual);
            }

            String summary = "Variant written, verified, and ETACS rebooted. Custom coding in ETACS may have been reset — check or restore your .cuf backup.";
            return finishWrite(true, true, true, true, false, summary, actual);
        } finally {
            if (dtcDisabled && !dtcCleanupTried) {
                try {
                    DtcStorageResult cleanRes = setDtcStorage(true, true);
                    if (!cleanRes.bus1Ok || !cleanRes.bus2Ok) {
                        log.append("WARNING: DTC storage cleanup re-enable failed")
                           .append(cleanRes.errorDetail.isEmpty() ? "" : " (" + cleanRes.errorDetail + ")")
                           .append('\n');
                    } else {
                        dtcDisabled = false;
                    }
                    if (!cleanRes.filterRestored) {
                        extendedSession = false;
                        log.append("WARNING: ETACS CAN route could not be restored during cleanup; skipping session close\n");
                    }
                } catch (IOException ignored) {
                    extendedSession = false;
                    log.append("WARNING: could not re-enable DTC storage\n");
                }
            }
            if (extendedSession && !rawFormattingActive) closeExtendedSession();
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
            boolean pending = IsoTp.isPending(cleared);
            boolean definitiveNrc = cleared != null && cleared.startsWith("7F") && !pending;
            if (cleared != null) log.append("504 · ").append(cleared).append('\n');

            String dtcRaw = read("1800FF00");
            EtacsDtc.Result dtcs = EtacsDtc.decodePayload(dtcRaw);
            String summaryMsg;
            if (ok) {
                if (!dtcs.ok) {
                    summaryMsg = "ETACS accepted DTC clear, but verification read-back failed — re-read ETACS DTCs to confirm.";
                } else if (!dtcs.entries.isEmpty()) {
                    summaryMsg = "ETACS accepted DTC clear, but " + dtcs.entries.size()
                            + " trouble code" + (dtcs.entries.size() == 1 ? "" : "s") + " remain active.";
                } else {
                    summaryMsg = "ETACS trouble codes cleared.";
                }
            } else if (definitiveNrc) {
                summaryMsg = "ETACS rejected DTC clear" + formatNrc(cleared) + ".";
            } else if (pending) {
                summaryMsg = "ETACS DTC clear remained pending" + formatNrc(cleared)
                        + " — outcome unconfirmed. Re-read ETACS DTCs to verify.";
            } else {
                summaryMsg = "ETACS did not confirm DTC clear (no reply) — outcome unconfirmed. Re-read ETACS DTCs to verify.";
            }
            result = summaryMsg + "\n\n" + dtcs.summary;
            show();
            return summaryMsg;
        } finally {
            if (extendedSession) closeExtendedSession();
        }
    }

    private WriteOutcome finishWrite(boolean ok, boolean wrote, boolean rebooted,
                                     boolean verified, boolean uncertain, String summary, Capture updated) {
        if (updated != null) capture = updated;
        writeOutcome = new WriteOutcome(ok, wrote, rebooted, verified, uncertain, summary, updated);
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

    private static final class DtcStorageResult {
        final boolean bus1Ok;
        final boolean bus2Ok;
        final boolean filterRestored;
        final String errorDetail;

        DtcStorageResult(boolean bus1Ok, boolean bus2Ok, boolean filterRestored, String errorDetail) {
            this.bus1Ok = bus1Ok;
            this.bus2Ok = bus2Ok;
            this.filterRestored = filterRestored;
            this.errorDetail = errorDetail == null ? "" : errorDetail;
        }

        boolean allOk() {
            return bus1Ok && bus2Ok && filterRestored;
        }
    }

    private static boolean isExplicitBusError(String reply) {
        if (reply == null) return false;
        String upper = reply.trim().toUpperCase(Locale.ROOT);
        if (upper.isEmpty() || upper.equals("NO DATA") || upper.equals("OK")) return false;
        if (upper.contains("CAN ERROR") || upper.contains("BUS ERROR") || upper.contains("BUS INIT")
                || upper.contains("UNABLE TO CONNECT") || upper.contains("FB ERROR")
                || upper.contains("DATA ERROR") || upper.contains("BUFFER FULL")
                || upper.contains("STOPPED") || upper.contains("ACT ALERT")
                || upper.contains("LV RESET") || upper.contains("LP ALERT")
                || upper.equals("?") || upper.equals("ERROR") || upper.endsWith(" ERROR")) {
            return true;
        }
        return false;
    }

    private DtcStorageResult setDtcStorage(boolean enable, boolean cleanup) throws IOException {
        Exchange ex = cleanup ? cleanupLink : link;
        String cmd = enable ? "8502FF0001" : "8502FF0002";
        log.append(enable ? "Enabling DTC storage\n" : "Disabling DTC storage\n");
        List<String> errs = new ArrayList<>();

        // #190: If a prior segmented write left the adapter under ATCAF0 (formatting recovery failed),
        // explicitly restore ATCAF1 + ATR1 BEFORE transmitting 85 02 FF 00 01/02; if ATCAF1 is still
        // rejected, send an explicit 8-byte ISO-TP PCI-framed fallback and flag the unconfirmed state.
        boolean rawPciFallback = false;
        if (rawFormattingActive) {
            boolean cafOk = sendExpectOk(ex, "ATCAF1");
            boolean r1Ok = sendExpectOk(ex, "ATR1");
            if (cafOk && r1Ok) {
                rawFormattingActive = false;
            } else {
                rawPciFallback = !cafOk;
                errs.add("ATCAF1/ATR1 rejected before DTC " + (enable ? "re-enable" : "disable"));
                if (rawPciFallback) {
                    cmd = enable ? "058502FF00010000" : "058502FF00020000";
                    log.append("WARNING: ATCAF1 rejected; using explicit ISO-TP PCI-framed DTC command\n");
                }
            }
        }

        boolean bus1Ok = sendExpectOk(ex, "ATSH7DF");
        if (bus1Ok) {
            bus1Ok = sendExpectOk(ex, "ATCRA001");
        }
        if (bus1Ok) {
            String rep1 = sendWith(ex, cmd);
            if (isExplicitBusError(rep1)) {
                bus1Ok = false;
                log.append("ERROR: ").append(rep1).append('\n');
                errs.add("7DF: " + rep1);
            } else {
                log.append("sent\n");
                pause(1000L);
            }
        } else {
            log.append("Skipped 7DF ").append(enable ? "enable" : "disable").append(": header/filter rejected\n");
            errs.add("7DF setup rejected");
        }

        boolean bus2Ok = sendExpectOk(ex, "ATSH01C");
        if (bus2Ok) {
            bus2Ok = sendExpectOk(ex, "ATCRA001");
        }
        if (bus2Ok) {
            String rep2 = sendWith(ex, cmd);
            if (isExplicitBusError(rep2)) {
                bus2Ok = false;
                log.append("ERROR: ").append(rep2).append('\n');
                errs.add("01C: " + rep2);
            } else {
                log.append("sent\n");
                pause(1000L);
            }
        } else {
            log.append("Skipped 01C ").append(enable ? "enable" : "disable").append(": header/filter rejected\n");
            errs.add("01C setup rejected");
        }

        if (rawPciFallback) {
            // Do not claim DTC storage re-enable is confirmed while adapter formatting remains stuck in ATCAF0.
            bus1Ok = false;
            bus2Ok = false;
        }

        boolean restored = restoreEtacsFilter(cleanup);
        if (!restored) errs.add("ETACS filter restore failed");
        StringBuilder detail = new StringBuilder();
        for (int i = 0; i < errs.size(); i++) {
            if (i > 0) detail.append("; ");
            detail.append(errs.get(i));
        }
        return new DtcStorageResult(bus1Ok, bus2Ok, restored, detail.toString());
    }

    private boolean unlock(int family) throws IOException {
        log.append("2701  ");
        show();
        String seedRaw = link.query("2701");
        String seedReply = IsoTp.assembleOrRaw(seedRaw, "504", "2701");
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
        String keyReply = IsoTp.assembleOrRaw(keyRaw, "504", keyCmd);
        boolean granted = keyReply != null && keyReply.startsWith("6702")
                && keyReply.length() >= 6 && keyReply.substring(4, 6).equals("34");
        log.append(granted ? "access granted\n" : "access denied" + formatNrc(keyReply) + "\n");
        return granted;
    }

    private TransferResult sendSegmentedWrite(byte[] payload, boolean allowAutoFallback) throws IOException {
        List<String> frames = IsoTp.segmentFrames(payload);
        String answer = null;
        boolean transmitted = false;
        boolean formatRestored = false;
        try {
            logAtReply(send("ATAT0"));
            if (!sendExpectOk(link, "ATCAF0")) {
                log.append("Segmented TX aborted: adapter rejected ATCAF0\n");
            } else {
                rawFormattingActive = true;
                logAtReply(send("ATST03"));
                if (!sendExpectOk(link, "ATR0")) {
                    log.append("Segmented TX aborted: adapter rejected ATR0\n");
                } else {
                    send(frames.get(0));
                    transmitted = true;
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
                            if (parsed != null) {
                                answer = parsed;
                                if (!IsoTp.isPending(parsed)) {
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            formatRestored = restoreFormatting();
            if (formatRestored) {
                rawFormattingActive = false;
            }
        }

        if (!formatRestored) {
            log.append("Adapter formatting recovery failed — skipping unsegmented fallback\n");
            return new TransferResult(answer, false, transmitted);
        }

        if (answer == null && allowAutoFallback) {
            log.append("Retrying write with CAN auto-format\n");
            String hex = EtacsCatalog.toHex(payload);
            String raw = send(hex);
            transmitted = true;
            answer = IsoTp.parseRawReply(raw, "504", hex);
            if (IsoTp.isPending(answer)) {
                for (int tries = 0; tries < 6 && (answer == null || IsoTp.isPending(answer)); tries++) {
                    String pingRaw = send("3E02");
                    String parsed = IsoTp.parseRawReply(pingRaw, "504", "3E02");
                    log.append(parsed == null ? "waiting\n" : parsed + "\n");
                    if (parsed != null) {
                        answer = parsed;
                        if (!IsoTp.isPending(parsed)) {
                            break;
                        }
                    }
                }
            } else {
                log.append(answer == null ? "empty\n" : answer + "\n");
            }
        }
        return new TransferResult(answer, true, transmitted);
    }

    private boolean restoreFormatting() {
        boolean ok = true;
        for (String cmd : new String[]{"ATAT1", "ATFCSM1", "ATCAF1", "ATR1", "ATSTFF"}) {
            try {
                String reply = cleanupLink.query(cmd);
                boolean cmdOk = "OK".equals(reply);
                if (!cmdOk) {
                    log.append("Restore ").append(cmd).append(" failed (")
                       .append(reply.isEmpty() ? "empty" : reply).append(")\n");
                }
                if (cmd.equals("ATCAF1") || cmd.equals("ATR1")) {
                    ok &= cmdOk;
                }
            } catch (IOException e) {
                log.append("Restore ").append(cmd).append(" interrupted\n");
                ok = false;
            }
        }
        return ok;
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
