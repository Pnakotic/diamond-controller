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

        ModuleResult(String name, String txId, String rxId, Status status,
                     String partNumber, String detail, List<EtacsDtc.Entry> dtcs) {
            this.name = name;
            this.txId = txId == null ? "" : txId;
            this.rxId = rxId == null ? "" : rxId;
            this.status = status;
            this.partNumber = partNumber == null ? "" : partNumber;
            this.detail = detail == null ? "" : detail;
            this.dtcs = dtcs == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(dtcs));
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
            for (ModuleResult m : this.modules) {
                if (m.responded()) responded++;
                if (m.status == Status.FAULT) faultMods++;
                if (m.status == Status.SETUP_ERROR) unscanned++;
                if (m.status == Status.ERROR) errors++;
                total += m.dtcs.size();
                if (m.hasCodingDtcs()) coding = true;
            }
            this.respondedCount = responded;
            this.faultModuleCount = faultMods;
            this.unscannedCount = unscanned;
            this.errorCount = errors;
            this.totalDtcs = total;
            this.hasCodingDtcs = coding;
            this.incomplete = interrupted || unscanned > 0 || errors > 0;
            this.text = formatReportText(this.timestamp, this.modules, responded, unscanned, errors,
                    total, coding, interrupted, this.interruptedReason);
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
            if (interrupted) {
                sb.append(" · scan incomplete");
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
            ModuleResult mod = scanModule(spec);
            lastCompleted.add(mod);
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

    private ModuleResult scanModule(ModuleSpec spec) throws IOException {
        String activeTx = spec.txId;
        String activeRx = spec.rxId;

        if (!configureChannel(activeTx, activeRx, true)) {
            return new ModuleResult(spec.name, activeTx, activeRx, Status.SETUP_ERROR,
                    "", "Adapter rejected CAN header/filter setup (not scanned).", Collections.emptyList());
        }

        String sessionReply = queryIsoTp(link, activeRx, "1092");
        if (sessionReply == null && spec.altTxId != null && spec.altRxId != null) {
            activeTx = spec.altTxId;
            activeRx = spec.altRxId;
            if (!configureChannel(activeTx, activeRx, true)) {
                return new ModuleResult(spec.name, activeTx, activeRx, Status.SETUP_ERROR,
                        "", "Adapter rejected alternate CAN header/filter setup (not scanned).", Collections.emptyList());
            }
            sessionReply = queryIsoTp(link, activeRx, "1092");
        }

        boolean openedKwp = false;
        boolean openedUds = false;
        boolean responded = false;

        if (sessionReply != null) {
            responded = true;
            if (sessionReply.startsWith("50")) {
                openedKwp = true;
            } else if (sessionReply.startsWith("7F10")) {
                // Module is present on CAN; try UDS extended session (10 03).
                String udsSess = queryIsoTp(link, activeRx, "1003");
                if (udsSess != null && udsSess.startsWith("50")) {
                    openedUds = true;
                }
            }
        }

        if (!responded) {
            return new ModuleResult(spec.name, spec.txId, spec.rxId, Status.NO_REPLY,
                    "", "No reply on CAN (not fitted or asleep).", Collections.emptyList());
        }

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
                } else if (kwpDtc == null || kwpDtc.startsWith("7F18")) {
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
                } else {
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
                return new ModuleResult(spec.name, activeTx, activeRx, Status.ERROR,
                        partNumber, protocol + " · " + reason, Collections.emptyList());
            }

            Status status = dtcResult.entries.isEmpty() ? Status.OK : Status.FAULT;
            String detail = dtcResult.entries.isEmpty()
                    ? protocol + " · No trouble codes"
                    : protocol + " · " + dtcResult.entries.size()
                    + (dtcResult.entries.size() == 1 ? " trouble code" : " trouble codes");
            return new ModuleResult(spec.name, activeTx, activeRx, status,
                    partNumber, detail, dtcResult.entries);
        } finally {
            if (openedKwp) {
                closeSessionQuietly(activeRx, "1081");
            } else if (openedUds) {
                closeSessionQuietly(activeRx, "1001");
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

    private void closeSessionQuietly(String rxId, String closeCmd) {
        try {
            queryIsoTp(cleanupLink, rxId, closeCmd);
        } catch (IOException ignored) {
        }
    }

    private static String queryIsoTp(Etacs.Exchange ex, String rxId, String command) throws IOException {
        String raw = ex.query(command);
        if (raw == null || raw.isEmpty()) return null;
        try {
            return IsoTp.assemble(raw, rxId, command);
        } catch (IllegalArgumentException e) {
            return IsoTp.parseRawReply(raw, rxId, command);
        }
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
                                           boolean hasCodingDtcs, boolean interrupted, String interruptedReason) {
        StringBuilder sb = new StringBuilder();
        sb.append("Multi-ECU Health Scan (read-only) · ").append(timestamp).append('\n');
        sb.append(responded).append(responded == 1 ? " ECU" : " ECUs").append(" responded · ")
          .append(totalDtcs).append(totalDtcs == 1 ? " trouble code" : " trouble codes");
        if (unscanned > 0) sb.append(" · ").append(unscanned).append(" unscanned");
        if (errors > 0) sb.append(" · ").append(errors).append(errors == 1 ? " read error" : " read errors");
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
        String sessReply;
        if (preferUds) {
            sessReply = queryIsoTp(link, rxId, "1003");
            if (sessReply != null && sessReply.startsWith("50")) {
                openedUds = true;
            } else {
                String kwp = queryIsoTp(link, rxId, "1092");
                if (kwp != null && kwp.startsWith("50")) openedKwp = true;
            }
        } else {
            sessReply = queryIsoTp(link, rxId, "1092");
            if (sessReply != null && sessReply.startsWith("50")) {
                openedKwp = true;
            } else if (sessReply != null && sessReply.startsWith("7F10")) {
                String uds = queryIsoTp(link, rxId, "1003");
                if (uds != null && uds.startsWith("50")) openedUds = true;
            }
        }

        if (!openedKwp && !openedUds) {
            String msg = label + " did not open a diagnostic session. Trouble codes were NOT cleared.";
            display.update(msg);
            return new ClearResult(false, false, msg, msg, Collections.emptyList());
        }

        try {
            String protocol = openedUds ? "UDS" : "KWP2000";
            String primaryCmd = openedUds ? "14FFFFFF" : "14FF00";
            String fallbackCmd = openedUds ? "14FF00" : "14FFFFFF";
            display.update("Sending " + protocol + " ClearDTC (" + primaryCmd + ") to " + label + "…");

            String clearReply = queryIsoTp(link, rxId, primaryCmd);
            String usedCmd = primaryCmd;
            if (clearReply == null || clearReply.startsWith("7F14")) {
                String altReply = queryIsoTp(link, rxId, fallbackCmd);
                if (altReply != null && altReply.startsWith("54")) {
                    clearReply = altReply;
                    usedCmd = fallbackCmd;
                    protocol = "14FFFFFF".equals(fallbackCmd) ? "UDS" : "KWP2000";
                } else if (clearReply == null) {
                    clearReply = altReply;
                }
            }

            if (clearReply == null || !clearReply.startsWith("54")) {
                String reason = clearReply == null ? "no response" : clearReply;
                String msg = label + " declined ClearDTC (" + reason + "). Trouble codes were NOT cleared.";
                display.update(msg);
                return new ClearResult(false, false, msg, msg, Collections.emptyList());
            }

            display.update(label + " accepted ClearDTC (" + usedCmd + " → 54). Re-reading DTCs to verify…");
            EtacsDtc.Result reread = null;
            if ("UDS".equals(protocol)) {
                String udsDtc = queryIsoTp(link, rxId, "1902FF");
                if (udsDtc != null && udsDtc.startsWith("5902")) {
                    reread = EtacsDtc.decodeUdsPayload(udsDtc, label);
                } else {
                    String kwpDtc = queryIsoTp(link, rxId, "1800FF00");
                    if (kwpDtc != null && kwpDtc.startsWith("58")) {
                        reread = EtacsDtc.decodePayload(kwpDtc, label);
                    }
                }
            } else {
                String kwpDtc = queryIsoTp(link, rxId, "1800FF00");
                if (kwpDtc != null && kwpDtc.startsWith("58")) {
                    reread = EtacsDtc.decodePayload(kwpDtc, label);
                } else {
                    String udsDtc = queryIsoTp(link, rxId, "1902FF");
                    if (udsDtc != null && udsDtc.startsWith("5902")) {
                        reread = EtacsDtc.decodeUdsPayload(udsDtc, label);
                    }
                }
            }

            StringBuilder report = new StringBuilder();
            report.append("Clear Trouble Codes · ").append(label)
                  .append(" (").append(txId).append(" → ").append(rxId).append(")\n")
                  .append("Protocol · ").append(protocol).append(" · Command ").append(usedCmd).append(" → 54 (accepted)\n\n");

            if (reread == null || !reread.ok) {
                report.append("Post-clear verification · Re-read unavailable.");
                String summary = label + " accepted ClearDTC, but post-clear verification could not read DTCs.";
                display.update(report.toString());
                return new ClearResult(true, false, summary, report.toString(), Collections.emptyList());
            }

            if (reread.entries.isEmpty()) {
                report.append("Post-clear verification · 0 trouble codes remaining.");
                String summary = label + " trouble codes cleared and verified (0 remaining).";
                display.update(report.toString());
                return new ClearResult(true, true, summary, report.toString(), Collections.emptyList());
            }

            report.append("Post-clear verification · ")
                  .append(reread.entries.size())
                  .append(reread.entries.size() == 1 ? " active fault remains:\n" : " active faults remain:\n");
            for (EtacsDtc.Entry e : reread.entries) {
                report.append("• ").append(e.formatLine()).append('\n');
                if (!e.hint.isEmpty()) report.append("    Check: ").append(e.hint).append('\n');
            }
            String summary = label + " ClearDTC accepted, but " + reread.entries.size()
                    + (reread.entries.size() == 1 ? " active fault remains." : " active faults remain.");
            display.update(report.toString().trim());
            return new ClearResult(true, true, summary, report.toString().trim(), reread.entries);
        } finally {
            if (openedKwp) {
                closeSessionQuietly(rxId, "1081");
            } else if (openedUds) {
                closeSessionQuietly(rxId, "1001");
            }
        }
    }
}
