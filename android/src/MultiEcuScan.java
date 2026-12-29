package app.asx.adaptercheck;

import java.io.IOException;
import java.util.*;

/**
 * Strictly read-only multi-ECU health scanner for Mitsubishi ASX / GS-platform CAN modules.
 * Probes each verified CAN diagnostic TX->RX pair with a fast timeout, reads identification
 * (1A 87 / 22 F1 87) and trouble codes (KWP2000 18 00 FF 00 with UDS 19 02 FF fallback),
 * and always closes any opened diagnostic session before moving on.
 */
final class MultiEcuScan {
    enum Status { OK, FAULT, NO_REPLY, ERROR, SETUP_ERROR }

    static final class ModuleSpec {
        final String name;
        final String txId;
        final String rxId;
        final String altTxId;
        final String altRxId;

        ModuleSpec(String name, String txId, String rxId) {
            this(name, txId, rxId, null, null);
        }

        ModuleSpec(String name, String txId, String rxId, String altTxId, String altRxId) {
            this.name = name;
            this.txId = txId;
            this.rxId = rxId;
            this.altTxId = altTxId;
            this.altRxId = altRxId;
        }
    }

    static final class ModuleResult {
        final String name;
        final String txId;
        final String rxId;
        final Status status;
        final String partNumber;
        final String detail;
        final List<EtacsDtc.Entry> dtcs;
        final boolean partialCoverage;
        final String modeCoverage;

        ModuleResult(String name, String txId, String rxId, Status status,
                     String partNumber, String detail, List<EtacsDtc.Entry> dtcs) {
            this(name, txId, rxId, status, partNumber, detail, dtcs, false, "");
        }

        ModuleResult(String name, String txId, String rxId, Status status,
                     String partNumber, String detail, List<EtacsDtc.Entry> dtcs,
                     boolean partialCoverage, String modeCoverage) {
            this.name = name;
            this.txId = txId == null ? "" : txId;
            this.rxId = rxId == null ? "" : rxId;
            this.status = status;
            this.partNumber = partNumber == null ? "" : partNumber;
            this.detail = detail == null ? "" : detail;
            this.dtcs = dtcs == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(dtcs));
            this.partialCoverage = partialCoverage;
            this.modeCoverage = modeCoverage == null ? "" : modeCoverage;
        }

        /**
         * Returns true only when an actual CAN/OBD response was observed from this module (#29).
         * Adapter setup failures (SETUP_ERROR) and silent modules (NO_REPLY) are never counted as responding.
         */
        boolean responded() {
            return status == Status.OK || status == Status.FAULT || status == Status.ERROR;
        }

        boolean hasCodingDtcs() {
            for (EtacsDtc.Entry e : dtcs) {
                if (e.codingRelated) return true;
            }
            return false;
        }

        boolean isUds() {
            return detail.startsWith("UDS");
        }

        boolean isEngineObd() {
            return "7E0".equalsIgnoreCase(txId) || name.startsWith("Engine");
        }
    }

    static final class ClearResult {
        final boolean ok;
        final boolean verified;
        final String summary;
        final String reportText;
        final List<EtacsDtc.Entry> remaining;

        ClearResult(boolean ok, boolean verified, String summary, String reportText, List<EtacsDtc.Entry> remaining) {
            this.ok = ok;
            this.verified = verified;
            this.summary = summary == null ? "" : summary;
            this.reportText = reportText == null ? "" : reportText;
            this.remaining = remaining == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(remaining));
        }
    }

    static final class Report {
        final String timestamp;
        final List<ModuleResult> modules;
        final int respondedCount;
        final int faultModuleCount;
        final int unscannedCount;
        final int errorCount;
        final int totalDtcs;
        final boolean hasCodingDtcs;
        final boolean interrupted;
        final String interruptedReason;
        final String partialCoverageNote;
        final boolean incomplete;
        final String text;

        Report(String timestamp, List<ModuleResult> modules) {
            this(timestamp, modules, false, "");
        }

        Report(String timestamp, List<ModuleResult> modules, boolean interrupted, String interruptedReason) {
            this.timestamp = timestamp == null ? "" : timestamp;
            this.modules = Collections.unmodifiableList(new ArrayList<>(modules));
            this.interrupted = interrupted;
            this.interruptedReason = interruptedReason == null ? "" : interruptedReason;
            int responded = 0;
            int faultMods = 0;
            int unscanned = 0;
            int errors = 0;
            int total = 0;
            boolean coding = false;
            boolean anyPartial = false;
            List<String> partialNotes = new ArrayList<>();
            for (ModuleResult m : this.modules) {
                if (m.responded()) responded++;
                if (m.status == Status.FAULT) faultMods++;
                if (m.status == Status.SETUP_ERROR) unscanned++;
                if (m.status == Status.ERROR) errors++;
                if (m.partialCoverage) {
                    anyPartial = true;
                    String note = describePartialModes(m.modeCoverage);
                    if (!note.isEmpty()) partialNotes.add(note);
                }
                total += m.dtcs.size();
                if (m.hasCodingDtcs()) coding = true;
            }
            this.respondedCount = responded;
            this.faultModuleCount = faultMods;
            this.unscannedCount = unscanned;
            this.errorCount = errors;
            this.totalDtcs = total;
            this.hasCodingDtcs = coding;
            this.partialCoverageNote = joinCommaList(partialNotes);
            this.incomplete = interrupted || unscanned > 0 || errors > 0 || anyPartial;
            this.text = formatReportText(this.timestamp, this.modules, responded, unscanned, errors,
                    total, coding, interrupted, this.interruptedReason, this.partialCoverageNote);
        }

        String headline() {
            StringBuilder sb = new StringBuilder();
            sb.append(respondedCount).append(respondedCount == 1 ? " ECU" : " ECUs").append(" responded · ")
              .append(totalDtcs).append(totalDtcs == 1 ? " trouble code" : " trouble codes");
            if (unscannedCount > 0) {
                sb.append(" · ").append(unscannedCount).append(" unscanned");
            }
            if (errorCount > 0) {
                sb.append(" · ").append(errorCount).append(errorCount == 1 ? " read error" : " read errors");
            }
            if (!partialCoverageNote.isEmpty()) {
                sb.append(" · ").append(partialCoverageNote);
            }
            if (interrupted) {
                sb.append(" · scan incomplete");
            }
            return sb.toString();
        }

        private static String describePartialModes(String modeCoverage) {
            if (modeCoverage == null || modeCoverage.isEmpty()) return "";
            List<String> unavail = new ArrayList<>();
            List<String> invalid = new ArrayList<>();
            for (String token : modeCoverage.split(",")) {
                String t = token.trim();
                int eq = t.indexOf('=');
                if (eq <= 0) continue;
                String mode = t.substring(0, eq).trim();
                String state = t.substring(eq + 1).trim();
                if ("UNAVAILABLE".equals(state)) unavail.add(mode);
                else if ("INVALID".equals(state)) invalid.add(mode);
            }
            List<String> parts = new ArrayList<>();
            if (!invalid.isEmpty()) parts.add("OBD " + joinSlashList(invalid) + " invalid");
            if (!unavail.isEmpty()) parts.add("OBD " + joinSlashList(unavail) + " unavailable");
            return joinCommaList(parts);
        }

        private static String joinSlashList(List<String> items) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) sb.append('/');
                sb.append(items.get(i));
            }
            return sb.toString();
        }

        private static String joinCommaList(List<String> items) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(items.get(i));
            }
            return sb.toString();
        }
    }

    /**
     * Verified Mitsubishi ASX / GS-platform CAN diagnostic module list (11-bit, 500 kbit/s).
     * Engine ECU (7E0 -> 7E8) is scanned via OBD-II Mode 03/07/0A prior to these modules.
     */
    static final List<ModuleSpec> MODULES = Collections.unmodifiableList(Arrays.asList(
            new ModuleSpec("ETACS", "620", "504"),
            new ModuleSpec("Combination Meter", "6A0", "514", "782", "783"),
            new ModuleSpec("ABS / ASC", "784", "785"),
            new ModuleSpec("4WD / AWC", "787", "78F"),
            new ModuleSpec("KOS / WCM / Immo", "703", "70B"),
            new ModuleSpec("EPS (Power Steering)", "796", "797"),
            new ModuleSpec("OSS (One-Touch Start)", "773", "774"),
            new ModuleSpec("AS&G (Auto Stop & Go)", "758", "759"),
            new ModuleSpec("SAS (Steering Angle)", "622", "484"),
            new ModuleSpec("Transmission (CVT / AT)", "7E1", "7E9")
    ));

    private final Etacs.Exchange link;
    private final Etacs.Exchange cleanupLink;
    private final Probe.Display display;
    private final List<ModuleResult> lastCompleted = new ArrayList<>();

    MultiEcuScan(Etacs.Exchange link, Etacs.Exchange cleanupLink, Probe.Display display) {
        this.link = link;
        this.cleanupLink = cleanupLink == null ? link : cleanupLink;
        this.display = display;
    }

    Report partialReport(String timestamp, String reason) {
        return new Report(timestamp, lastCompleted, true, reason);
    }

    Report run(ModuleResult engineResult, String timestamp) throws IOException {
        lastCompleted.clear();
        if (engineResult != null) {
            lastCompleted.add(engineResult);
        }

        // Allow long ISO-TP frames when supported by the adapter.
        link.query("ATAL");

        int totalSteps = MODULES.size();
        for (int i = 0; i < totalSteps; i++) {
            ModuleSpec spec = MODULES.get(i);
            publishProgress(lastCompleted, i + 1, totalSteps, spec.name);
            scanModule(spec);
        }

        Report report = new Report(timestamp, lastCompleted);
        display.update(report.text);
        return report;
    }

    private void publishProgress(List<ModuleResult> completed, int step, int total, String currentName) {
        StringBuilder sb = new StringBuilder();
        sb.append("Scanning ECU ").append(step).append(" of ").append(total)
          .append(" · ").append(currentName).append("…\n");
        for (ModuleResult m : completed) {
            sb.append('\n').append(formatModuleLine(m));
        }
        display.update(sb.toString().trim());
    }

    private void scanModule(ModuleSpec spec) throws IOException {
        String activeTx = spec.txId;
        String activeRx = spec.rxId;

        if (!configureChannel(activeTx, activeRx, true)) {
            lastCompleted.add(new ModuleResult(spec.name, activeTx, activeRx, Status.SETUP_ERROR,
                    "", "Adapter rejected CAN header/filter setup (not scanned).", Collections.emptyList()));
            return;
        }

        String sessionReply = queryIsoTp(link, activeRx, "1092");
        if (sessionReply == null && spec.altTxId != null && spec.altRxId != null) {
            activeTx = spec.altTxId;
            activeRx = spec.altRxId;
            if (!configureChannel(activeTx, activeRx, true)) {
                lastCompleted.add(new ModuleResult(spec.name, activeTx, activeRx, Status.SETUP_ERROR,
                        "", "Adapter rejected alternate CAN header/filter setup (not scanned).", Collections.emptyList()));
                return;
            }
            sessionReply = queryIsoTp(link, activeRx, "1092");
        }

        boolean openedKwp = false;
        boolean openedUds = false;
        boolean responded = false;

        if (sessionReply != null) {
            responded = true;
            if (sessionReply.startsWith("5092")) {
                openedKwp = true;
            } else if (sessionReply.startsWith("7F10") && !IsoTp.isPending(sessionReply)) {
                // Module explicitly rejected KWP 10 92; try UDS extended session (10 03).
                String udsSess = queryIsoTp(link, activeRx, "1003");
                if (udsSess != null && udsSess.startsWith("5003")) {
                    openedUds = true;
                }
            }
        }

        if (!responded) {
            lastCompleted.add(new ModuleResult(spec.name, spec.txId, spec.rxId, Status.NO_REPLY,
                    "", "No reply on CAN (not fitted or asleep).", Collections.emptyList()));
            return;
        }

        IOException bodyEx = null;
        try {
            // Switch to full timeout for multi-frame ID and DTC reads.
            link.query("ATSTFF");

            // Prefer UDS 22 F1 87 when a UDS session was opened; otherwise try KWP 1A 87 with bounded fallback to 22 F1 87 (#34).
            String partNumber = readModulePartNumber(activeRx, openedUds);

            EtacsDtc.Result dtcResult = null;
            String protocol = openedUds ? "UDS" : "KWP2000";

            if (!openedUds) {
                String kwpDtc = queryIsoTp(link, activeRx, "1800FF00");
                if (kwpDtc != null && kwpDtc.startsWith("58")) {
                    dtcResult = EtacsDtc.decodePayload(kwpDtc, spec.name);
                } else if (kwpDtc == null || (kwpDtc.startsWith("7F18") && !IsoTp.isPending(kwpDtc))) {
                    // Fallback to UDS ReadDTCInformation (19 02 FF).
                    String udsDtc = queryIsoTp(link, activeRx, "1902FF");
                    if (udsDtc != null && udsDtc.startsWith("5902")) {
                        protocol = "UDS";
                        dtcResult = EtacsDtc.decodeUdsPayload(udsDtc, spec.name);
                    } else if (kwpDtc != null) {
                        dtcResult = EtacsDtc.decodePayload(kwpDtc, spec.name);
                    } else if (udsDtc != null) {
                        dtcResult = EtacsDtc.decodeUdsPayload(udsDtc, spec.name);
                    }
                }
            } else {
                String udsDtc = queryIsoTp(link, activeRx, "1902FF");
                if (udsDtc != null && udsDtc.startsWith("5902")) {
                    dtcResult = EtacsDtc.decodeUdsPayload(udsDtc, spec.name);
                } else if (udsDtc == null || !IsoTp.isPending(udsDtc)) {
                    String kwpDtc = queryIsoTp(link, activeRx, "1800FF00");
                    if (kwpDtc != null && kwpDtc.startsWith("58")) {
                        protocol = "KWP2000";
                        dtcResult = EtacsDtc.decodePayload(kwpDtc, spec.name);
                    } else if (udsDtc != null) {
                        dtcResult = EtacsDtc.decodeUdsPayload(udsDtc, spec.name);
                    }
                }
            }

            if (dtcResult == null || !dtcResult.ok) {
                String reason = dtcResult == null ? "DTC read unavailable." : dtcResult.summary;
                lastCompleted.add(new ModuleResult(spec.name, activeTx, activeRx, Status.ERROR,
                        partNumber, protocol + " · " + reason, Collections.emptyList()));
            } else {
                Status status = dtcResult.entries.isEmpty() ? Status.OK : Status.FAULT;
                String detail = dtcResult.entries.isEmpty()
                        ? protocol + " · No trouble codes"
                        : protocol + " · " + dtcResult.entries.size()
                        + (dtcResult.entries.size() == 1 ? " trouble code" : " trouble codes");
                lastCompleted.add(new ModuleResult(spec.name, activeTx, activeRx, status,
                        partNumber, detail, dtcResult.entries));
            }
        } catch (IOException ex) {
            bodyEx = ex;
            throw ex;
        } finally {
            String closeCmd = openedKwp ? "1081" : (openedUds ? "1001" : null);
            if (closeCmd != null) {
                if (bodyEx == null) {
                    // Propagate transport IOException on session close so MultiEcuScan.run() halts
                    // immediately instead of sending ATSH to the next module on a desynchronized link (#214).
                    closeSession(activeRx, closeCmd);
                } else if (bodyEx instanceof java.io.InterruptedIOException) {
                    // Cooperative stop while transport is still healthy: best-effort close without masking cancellation.
                    closeSessionQuietly(activeRx, closeCmd);
                }
            }
        }
    }

    private String readModulePartNumber(String rxId, boolean preferUds) throws IOException {
        if (preferUds) {
            String udsId = queryIsoTp(link, rxId, "22F187");
            if (udsId != null && udsId.startsWith("62F187")) {
                return extractPartNumber(udsId);
            }
            String kwpId = queryIsoTp(link, rxId, "1A87");
            if (kwpId != null && kwpId.startsWith("5A87")) {
                return extractPartNumber(kwpId);
            }
            return "";
        }
        String idReply = queryIsoTp(link, rxId, "1A87");
        if (idReply != null && idReply.startsWith("5A87")) {
            return extractPartNumber(idReply);
        }
        if (idReply == null || idReply.startsWith("7F1A")) {
            String udsId = queryIsoTp(link, rxId, "22F187");
            if (udsId != null && udsId.startsWith("62F187")) {
                return extractPartNumber(udsId);
            }
        }
        return "";
    }

    private boolean configureChannel(String txId, String rxId, boolean fastTimeout) throws IOException {
        String[] cmds = {
                "ATSH" + txId,
                "ATCRA" + rxId,
                "ATCFC1",
                "ATFCSH" + txId,
                "ATFCSD30000A",
                "ATFCSM1"
        };
        for (String cmd : cmds) {
            if (!"OK".equals(link.query(cmd))) {
                return false;
            }
        }
        link.query(fastTimeout ? "ATST32" : "ATSTFF");
        return true;
    }

    private void closeSession(String rxId, String closeCmd) throws IOException {
        queryIsoTp(cleanupLink, rxId, closeCmd);
    }

    private void closeSessionQuietly(String rxId, String closeCmd) {
        try {
            queryIsoTp(cleanupLink, rxId, closeCmd);
        } catch (IOException ignored) {
        }
    }

    private static String queryIsoTp(Etacs.Exchange ex, String rxId, String command) throws IOException {
        String raw = ex.query(command);
        if (raw == null || raw.isEmpty()) return null;
        return IsoTp.assembleOrRaw(raw, rxId, command);
    }

    static String extractPartNumber(String hex) {
        if (hex == null || hex.length() < 12) return "";
        String upper = hex.toUpperCase(Locale.ROOT);
        if (upper.startsWith("62F187") && upper.length() > 6) {
            String text = asciiRange(upper, 6, upper.length());
            return text.matches("[A-Z0-9][A-Z0-9 _.-]{3,}") ? text : "";
        }
        if (upper.startsWith("5A87") && upper.length() >= 24) {
            String tail = asciiRange(upper, upper.length() - 20, upper.length());
            if (tail.matches("[A-Z0-9]{4,}[A-Z0-9-]*")) return tail;
            // Fallback: scan printable alphanumeric runs after service header 5A87.
            String best = "";
            StringBuilder run = new StringBuilder();
            for (int i = 4; i + 1 < upper.length(); i += 2) {
                int ch = Integer.parseInt(upper.substring(i, i + 2), 16);
                if ((ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') || ch == '-') {
                    run.append((char) ch);
                } else {
                    if (run.length() >= 6) best = run.toString();
                    run.setLength(0);
                }
            }
            if (run.length() >= 6) best = run.toString();
            return best;
        }
        return "";
    }

    private static String asciiRange(String hex, int startHex, int endHex) {
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, startHex); i + 1 < Math.min(hex.length(), endHex); i += 2) {
            int ch = Integer.parseInt(hex.substring(i, i + 2), 16);
            if (ch == 0) break;
            if (ch >= 32 && ch < 127) sb.append((char) ch);
        }
        return sb.toString().trim();
    }

    private static String formatModuleLine(ModuleResult m) {
        StringBuilder sb = new StringBuilder();
        sb.append(m.name);
        if (!m.txId.isEmpty() && !m.rxId.isEmpty()) {
            sb.append(" (").append(m.txId).append(" → ").append(m.rxId).append(')');
        }
        if (!m.partNumber.isEmpty()) {
            sb.append(" · ").append(m.partNumber);
        }
        sb.append("  —  ");
        switch (m.status) {
            case OK:
                sb.append("OK");
                break;
            case FAULT:
                sb.append(m.dtcs.size()).append(m.dtcs.size() == 1 ? " FAULT" : " FAULTS");
                break;
            case NO_REPLY:
                sb.append("No reply");
                break;
            case SETUP_ERROR:
                sb.append("UNSCANNED (adapter setup failed)");
                break;
            case ERROR:
                sb.append("Responded (read error)");
                break;
        }
        return sb.toString();
    }

    private static String formatReportText(String timestamp, List<ModuleResult> modules,
                                           int responded, int unscanned, int errors, int totalDtcs,
                                           boolean hasCodingDtcs, boolean interrupted, String interruptedReason,
                                           String partialCoverageNote) {
        StringBuilder sb = new StringBuilder();
        sb.append("Multi-ECU Health Scan (read-only) · ").append(timestamp).append('\n');
        sb.append(responded).append(responded == 1 ? " ECU" : " ECUs").append(" responded · ")
          .append(totalDtcs).append(totalDtcs == 1 ? " trouble code" : " trouble codes");
        if (unscanned > 0) sb.append(" · ").append(unscanned).append(" unscanned");
        if (errors > 0) sb.append(" · ").append(errors).append(errors == 1 ? " read error" : " read errors");
        if (partialCoverageNote != null && !partialCoverageNote.isEmpty()) {
            sb.append(" · ").append(partialCoverageNote);
        }
        if (interrupted) sb.append(" · INCOMPLETE");
        sb.append('\n');
        if (interrupted && !interruptedReason.isEmpty()) {
            sb.append("Incomplete scan: ").append(interruptedReason).append('\n');
        }
        if (hasCodingDtcs) {
            sb.append("Note: [coding] marks trouble codes commonly seen after ETACS Variant coding changes.\n");
        }

        sb.append("\nResponding modules\n");
        for (ModuleResult m : modules) {
            if (!m.responded()) continue;
            sb.append("• ").append(formatModuleLine(m)).append('\n');
            if (!m.detail.isEmpty()) {
                sb.append("    ").append(m.detail).append('\n');
            }
            if (!m.modeCoverage.isEmpty() && !m.detail.contains(m.modeCoverage)) {
                sb.append("    Coverage: ").append(m.modeCoverage).append('\n');
            }
            for (EtacsDtc.Entry dtc : m.dtcs) {
                sb.append("    ").append(dtc.formatLine()).append('\n');
                if (!dtc.hint.isEmpty()) {
                    sb.append("      Check: ").append(dtc.hint).append('\n');
                }
            }
        }

        List<ModuleResult> setupFailed = new ArrayList<>();
        List<String> absent = new ArrayList<>();
        for (ModuleResult m : modules) {
            if (m.status == Status.SETUP_ERROR) {
                setupFailed.add(m);
            } else if (m.status == Status.NO_REPLY) {
                absent.add(m.name + " (" + m.txId + "→" + m.rxId + ")");
            }
        }
        if (!setupFailed.isEmpty()) {
            sb.append("\nUnscanned modules (adapter setup failed)\n");
            for (ModuleResult m : setupFailed) {
                sb.append("• ").append(m.name).append(" (").append(m.txId).append("→").append(m.rxId)
                  .append(") — ").append(m.detail).append('\n');
            }
        }
        if (!absent.isEmpty()) {
            sb.append("\nNo reply (not fitted or asleep)\n");
            for (String a : absent) {
                sb.append("• ").append(a).append('\n');
            }
        }
        return sb.toString().trim();
    }

    /**
     * Clears trouble codes on a specific CAN module (KWP 14 FF 00 or UDS 14 FF FF FF),
     * then immediately re-reads trouble codes to verify the post-clear state.
     * Supports default-session modules (#56), never re-sends a second state-changing clear
     * while the first outcome is pending/unknown (#62), and reports remaining counts neutrally (#66).
     */
    ClearResult clearModuleDtcs(String moduleName, String txId, String rxId, boolean preferUds) throws IOException {
        String label = (moduleName == null || moduleName.isEmpty()) ? ("ECU " + txId) : moduleName;
        display.update("Configuring CAN channel for " + label + " (" + txId + " → " + rxId + ")…");
        link.query("ATAL");
        if (!configureChannel(txId, rxId, false)) {
            String msg = "Adapter rejected CAN header/filter setup for " + label + ". Nothing cleared.";
            display.update(msg);
            return new ClearResult(false, false, msg, msg, Collections.emptyList());
        }

        boolean openedKwp = false;
        boolean openedUds = false;
        boolean respondedOnCan = false;
        boolean sessionAmbiguous = false;
        String ambiguousReply = null;
        String sessReply;
        if (preferUds) {
            sessReply = queryIsoTp(link, rxId, "1003");
            if (sessReply != null) {
                respondedOnCan = true;
                if (sessReply.startsWith("5003")) {
                    openedUds = true;
                } else if (IsoTp.isPending(sessReply) || sessReply.startsWith("50")) {
                    sessionAmbiguous = true;
                    ambiguousReply = sessReply;
                } else if (sessReply.startsWith("7F10")) {
                    String kwp = queryIsoTp(link, rxId, "1092");
                    if (kwp != null) {
                        respondedOnCan = true;
                        if (kwp.startsWith("5092")) {
                            openedKwp = true;
                        } else if (IsoTp.isPending(kwp) || kwp.startsWith("50")) {
                            sessionAmbiguous = true;
                            ambiguousReply = kwp;
                        }
                    }
                }
            } else {
                String kwp = queryIsoTp(link, rxId, "1092");
                if (kwp != null) {
                    respondedOnCan = true;
                    if (kwp.startsWith("5092")) {
                        openedKwp = true;
                    } else if (IsoTp.isPending(kwp) || kwp.startsWith("50")) {
                        sessionAmbiguous = true;
                        ambiguousReply = kwp;
                    }
                }
            }
        } else {
            sessReply = queryIsoTp(link, rxId, "1092");
            if (sessReply != null) {
                respondedOnCan = true;
                if (sessReply.startsWith("5092")) {
                    openedKwp = true;
                } else if (IsoTp.isPending(sessReply) || sessReply.startsWith("50")) {
                    sessionAmbiguous = true;
                    ambiguousReply = sessReply;
                } else if (sessReply.startsWith("7F10")) {
                    String uds = queryIsoTp(link, rxId, "1003");
                    if (uds != null) {
                        respondedOnCan = true;
                        if (uds.startsWith("5003")) {
                            openedUds = true;
                        } else if (IsoTp.isPending(uds) || uds.startsWith("50")) {
                            sessionAmbiguous = true;
                            ambiguousReply = uds;
                        }
                    }
                }
            }
        }

        if (sessionAmbiguous) {
            String detail = IsoTp.isPending(ambiguousReply)
                    ? "unresolved ResponsePending (" + ambiguousReply + ")"
                    : "unexpected session reply (" + ambiguousReply + ")";
            String msg = label + " returned an unconfirmed session state: " + detail
                    + ". Aborted before sending ClearDTC — trouble codes were NOT cleared.";
            display.update(msg);
            return new ClearResult(false, false, msg, msg, Collections.emptyList());
        }

        if (!openedKwp && !openedUds && !respondedOnCan) {
            String msg = label + " did not respond on CAN. Trouble codes were NOT cleared.";
            display.update(msg);
            return new ClearResult(false, false, msg, msg, Collections.emptyList());
        }

        try {
            boolean useUds = openedUds || (!openedKwp && preferUds);
            String protocol = useUds ? "UDS" : "KWP2000";
            String sessionNote = (openedKwp || openedUds) ? "" : " (default session)";
            String primaryCmd = useUds ? "14FFFFFF" : "14FF00";
            String fallbackCmd = useUds ? "14FF00" : "14FFFFFF";
            display.update("Sending " + protocol + " ClearDTC (" + primaryCmd + ") to " + label + "…");

            String clearReply = queryIsoTp(link, rxId, primaryCmd);
            String usedCmd = primaryCmd;

            // Only attempt alternate clear format on a definitive format/service rejection (11/12/13/31),
            // NEVER on NRC 0x78 (Response Pending) or NO DATA where the first clear may already be in progress (#62).
            if (isDefinitiveClearFormatReject(clearReply)) {
                String altReply = queryIsoTp(link, rxId, fallbackCmd);
                usedCmd = fallbackCmd;
                protocol = "14FFFFFF".equals(fallbackCmd) ? "UDS" : "KWP2000";
                clearReply = altReply;
            }

            boolean pendingLost = IsoTp.isPending(clearReply);
            boolean silenceLost = (clearReply == null);
            boolean accepted = clearReply != null && clearReply.startsWith("54");
            boolean definitiveReject = !accepted && !pendingLost && !silenceLost;

            if (definitiveReject) {
                String msg = label + " declined ClearDTC (" + clearReply + "). Trouble codes were NOT cleared.";
                display.update(msg);
                return new ClearResult(false, false, msg, msg, Collections.emptyList());
            }

            boolean outcomeUnknown = pendingLost || silenceLost;
            String statusReason = pendingLost
                    ? "response pending (" + clearReply + ") without final confirmation"
                    : "no final response received";
            if (outcomeUnknown) {
                display.update(label + " ClearDTC outcome unknown (" + statusReason + "). Re-reading DTCs safely…");
            } else {
                display.update(label + " accepted ClearDTC (" + usedCmd + " → 54). Re-reading DTCs to verify…");
            }

            EtacsDtc.Result reread = readBackModuleDtcs(rxId, label, "UDS".equals(protocol));

            StringBuilder report = new StringBuilder();
            report.append("Clear Trouble Codes · ").append(label)
                  .append(" (").append(txId).append(" → ").append(rxId).append(")\n")
                  .append("Protocol · ").append(protocol).append(sessionNote)
                  .append(" · Command ").append(usedCmd).append(" → ");
            if (accepted) {
                report.append("54 (accepted)\n\n");
            } else {
                report.append("UNKNOWN (").append(statusReason).append(")\n\n");
            }

            if (reread == null || !reread.ok) {
                report.append("Post-clear verification · Re-read unavailable.");
                String summary = accepted
                        ? label + " accepted ClearDTC, but post-clear verification could not read DTCs."
                        : label + " ClearDTC outcome unknown (" + statusReason + "); re-read unavailable.";
                display.update(report.toString());
                return new ClearResult(accepted, false, summary, report.toString(), Collections.emptyList());
            }

            if (reread.entries.isEmpty()) {
                report.append("Post-clear verification · 0 trouble codes remaining.");
                String summary = accepted
                        ? label + " trouble codes cleared and verified (0 remaining)."
                        : label + " ClearDTC confirmation was lost (" + statusReason + "), but re-read shows 0 trouble codes remaining.";
                display.update(report.toString());
                return new ClearResult(accepted, true, summary, report.toString(), Collections.emptyList());
            }

            String remDesc = formatRemainingCount(reread.entries);
            report.append("Post-clear verification · ").append(remDesc).append(":\n");
            for (EtacsDtc.Entry e : reread.entries) {
                report.append("• ").append(e.formatLine()).append('\n');
                if (!e.hint.isEmpty()) report.append("    Check: ").append(e.hint).append('\n');
            }
            String summary = accepted
                    ? label + " ClearDTC accepted, but " + remDesc + "."
                    : label + " ClearDTC outcome unknown (" + statusReason + "); re-read shows " + remDesc + ".";
            display.update(report.toString().trim());
            return new ClearResult(accepted, true, summary, report.toString().trim(), reread.entries);
        } finally {
            if (openedKwp) {
                closeSessionQuietly(rxId, "1081");
            } else if (openedUds) {
                closeSessionQuietly(rxId, "1001");
            }
        }
    }

    private EtacsDtc.Result readBackModuleDtcs(String rxId, String label, boolean preferUds) throws IOException {
        if (preferUds) {
            String udsDtc = queryIsoTp(link, rxId, "1902FF");
            if (udsDtc != null && udsDtc.startsWith("5902")) {
                return EtacsDtc.decodeUdsPayload(udsDtc, label);
            }
            String kwpDtc = queryIsoTp(link, rxId, "1800FF00");
            if (kwpDtc != null && kwpDtc.startsWith("58")) {
                return EtacsDtc.decodePayload(kwpDtc, label);
            }
            return null;
        }
        String kwpDtc = queryIsoTp(link, rxId, "1800FF00");
        if (kwpDtc != null && kwpDtc.startsWith("58")) {
            return EtacsDtc.decodePayload(kwpDtc, label);
        }
        String udsDtc = queryIsoTp(link, rxId, "1902FF");
        if (udsDtc != null && udsDtc.startsWith("5902")) {
            return EtacsDtc.decodeUdsPayload(udsDtc, label);
        }
        return null;
    }

    private static boolean isDefinitiveClearFormatReject(String reply) {
        if (reply == null || reply.length() < 6) return false;
        String u = reply.toUpperCase(Locale.ROOT);
        if (!u.startsWith("7F14")) return false;
        String nrc = u.substring(4, 6);
        return nrc.equals("11") || nrc.equals("12") || nrc.equals("13") || nrc.equals("31");
    }

    static String formatRemainingCount(List<EtacsDtc.Entry> entries) {
        int total = entries.size();
        int active = 0;
        for (EtacsDtc.Entry e : entries) {
            if (e.active) active++;
        }
        String base = total + (total == 1 ? " code remains" : " codes remain");
        if (active == 0) {
            return base + " (stored/pending; 0 active)";
        }
        if (active == total) {
            return base + " (" + active + " active)";
        }
        return base + " (" + active + " active, " + (total - active) + " stored/pending)";
    }
}
