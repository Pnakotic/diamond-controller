package app.asx.adaptercheck;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Strictly read-only Mitsubishi 4N13 / ASX Engine ECU (7E0 -> 7E8) Mode 21
 * (ReadDataByLocalIdentifier) diagnostic scanner and live byte/bit-diff monitor.
 *
 * Honesty & safety discipline:
 * - Never sends write (3B/2E), routine/actuator (30/31), or SecurityAccess (27) commands.
 * - Reports exact raw payload bytes, byte lengths, and ISO-14229/KWP2000 NRC codes without
 *   fabricating unverified unit scalings for the target ECU calibration.
 * - Highlights live byte and bit transitions against baseline so switches, pedals, boost,
 *   EGR, rail, and DPF blocks can be verified directly on the vehicle and exported VIN-masked.
 */
final class EnhancedEngineScan {
    enum ProbeScope {
        CURATED_4N13("Curated 4N13 Diesel Blocks"),
        FULL_SWEEP("Full Read-Only Discovery (21 00–21 FF)"),
        LIVE_WATCH("4N13 Live Byte/Bit Watch");

        final String title;
        ProbeScope(String title) { this.title = title; }
    }

    enum PidStatus { OK, NRC, NO_DATA, ERROR }

    interface UpdateListener {
        void onUpdate(Report report);
    }

    static final class PidSpec {
        final int pid;
        final String group;
        final String name;
        final String hint;

        PidSpec(int pid, String group, String name, String hint) {
            this.pid = pid & 0xFF;
            this.group = group;
            this.name = name;
            this.hint = hint == null ? "" : hint;
        }

        String pidHex() {
            return String.format(Locale.ROOT, "21 %02X", pid);
        }

        String cmdHex() {
            return String.format(Locale.ROOT, "21%02X", pid);
        }
    }

    static final class BitTransition {
        final int byteIndex;
        final int bitIndex;
        final int oldBit;
        final int newBit;

        BitTransition(int byteIndex, int bitIndex, int oldBit, int newBit) {
            this.byteIndex = byteIndex;
            this.bitIndex = bitIndex;
            this.oldBit = oldBit;
            this.newBit = newBit;
        }

        String describe() {
            return "b" + bitIndex + ":" + oldBit + "→" + newBit;
        }
    }

    static final class ByteDiff {
        final int[] changedIndices;
        final List<BitTransition> bitTransitions;
        final String summary;

        ByteDiff(int[] changedIndices, List<BitTransition> bitTransitions, String summary) {
            this.changedIndices = changedIndices == null ? new int[0] : changedIndices;
            this.bitTransitions = bitTransitions == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(bitTransitions));
            this.summary = summary == null ? "" : summary;
        }

        boolean hasChanges() {
            return changedIndices.length > 0;
        }
    }

    static final class ChangeEvent {
        final long elapsedMs;
        final int pid;
        final String pidHex;
        final String name;
        final String detail;

        ChangeEvent(long elapsedMs, int pid, String pidHex, String name, String detail) {
            this.elapsedMs = Math.max(0L, elapsedMs);
            this.pid = pid & 0xFF;
            this.pidHex = pidHex == null ? "" : pidHex;
            this.name = name == null ? "" : name;
            this.detail = detail == null ? "" : detail;
        }
    }

    static final class PidReading {
        final int pid;
        final String pidHex;
        final String group;
        final String name;
        final PidStatus status;
        final byte[] rawBytes;
        final String rawHex;
        final String nrcHex;
        final String nrcDescription;
        final int[] changedBytes;
        final String diffSummary;
        final int changeCount;

        PidReading(int pid, String group, String name, PidStatus status,
                   byte[] rawBytes, String nrcHex, int[] changedBytes, String diffSummary, int changeCount) {
            this.pid = pid & 0xFF;
            this.pidHex = String.format(Locale.ROOT, "21 %02X", this.pid);
            this.group = group == null ? "Discovery" : group;
            this.name = name == null ? ("Local ID 0x" + String.format(Locale.ROOT, "%02X", this.pid)) : name;
            this.status = status;
            this.rawBytes = rawBytes == null ? new byte[0] : Arrays.copyOf(rawBytes, rawBytes.length);
            this.rawHex = formatSpacedHex(this.rawBytes);
            this.nrcHex = nrcHex == null ? "" : nrcHex.toUpperCase(Locale.ROOT);
            this.nrcDescription = this.nrcHex.isEmpty() ? "" : describeNrc(this.nrcHex);
            this.changedBytes = changedBytes == null ? new int[0] : Arrays.copyOf(changedBytes, changedBytes.length);
            this.diffSummary = diffSummary == null ? "" : diffSummary;
            this.changeCount = Math.max(0, changeCount);
        }

        int byteCount() {
            return rawBytes.length;
        }

        boolean ok() {
            return status == PidStatus.OK;
        }

        boolean changed() {
            return changedBytes.length > 0;
        }
    }

    static final class Report {
        final String timestamp;
        final String adapterInfo;
        final String maskedVin;
        final String txId;
        final String rxId;
        final ProbeScope scope;
        final String sessionUsed;
        final int totalProbed;
        final int respondingCount;
        final int nrcCount;
        final int cycleCount;
        final boolean liveActive;
        final boolean interrupted;
        final String statusNote;
        final List<PidReading> readings;
        final List<ChangeEvent> changeLog;
        final String text;

        Report(String timestamp, String adapterInfo, String maskedVin,
               String txId, String rxId, ProbeScope scope, String sessionUsed,
               int totalProbed, int cycleCount, boolean liveActive, boolean interrupted,
               String statusNote, List<PidReading> readings, List<ChangeEvent> changeLog) {
            this.timestamp = timestamp == null ? "" : timestamp;
            this.adapterInfo = adapterInfo == null ? "" : adapterInfo;
            this.maskedVin = maskedVin == null ? "" : BackupLibrary.maskVin(maskedVin);
            this.txId = txId == null ? "7E0" : txId;
            this.rxId = rxId == null ? "7E8" : rxId;
            this.scope = scope == null ? ProbeScope.CURATED_4N13 : scope;
            this.sessionUsed = sessionUsed == null ? "Default" : sessionUsed;
            this.totalProbed = Math.max(0, totalProbed);
            this.cycleCount = Math.max(0, cycleCount);
            this.liveActive = liveActive;
            this.interrupted = interrupted;
            this.statusNote = statusNote == null ? "" : statusNote;
            this.readings = readings == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(readings));
            this.changeLog = changeLog == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(changeLog));
            int ok = 0;
            int nrc = 0;
            for (PidReading r : this.readings) {
                if (r.status == PidStatus.OK) ok++;
                else if (r.status == PidStatus.NRC) nrc++;
            }
            this.respondingCount = ok;
            this.nrcCount = nrc;
            this.text = formatTextReport();
        }

        Report stopped() {
            if (!liveActive) return this;
            return new Report(timestamp, adapterInfo, maskedVin, txId, rxId, scope, sessionUsed,
                    totalProbed, cycleCount, false, interrupted,
                    "Live watch stopped (" + cycleCount + " cycles).", readings, changeLog);
        }

        List<PidReading> respondingReadings() {
            List<PidReading> out = new ArrayList<>();
            for (PidReading r : readings) {
                if (r.status == PidStatus.OK) out.add(r);
            }
            return out;
        }

        String headline() {
            StringBuilder sb = new StringBuilder();
            sb.append(respondingCount).append(" / ").append(totalProbed).append(" Mode 21 blocks responded");
            if (scope == ProbeScope.LIVE_WATCH) {
                sb.append(" · ").append(cycleCount).append(cycleCount == 1 ? " cycle" : " cycles");
                if (!changeLog.isEmpty()) {
                    sb.append(" · ").append(changeLog.size()).append(changeLog.size() == 1 ? " change" : " changes");
                }
            }
            if (interrupted) sb.append(" · partial");
            return sb.toString();
        }

        String suggestedFileName() {
            String tsClean = timestamp.replaceAll("[^0-9]", "");
            if (tsClean.length() > 14) tsClean = tsClean.substring(0, 14);
            if (tsClean.isEmpty()) tsClean = "capture";
            String tag = scope == ProbeScope.FULL_SWEEP ? "sweep"
                    : (scope == ProbeScope.LIVE_WATCH ? "live" : "4n13");
            return "Diamond_4N13_Mode21_" + tag + "_" + tsClean + ".txt";
        }

        String formatTextReport() {
            StringBuilder sb = new StringBuilder();
            sb.append("Diamond Controller v").append(InspectionReport.APP_VERSION)
              .append(" — Mitsubishi 4N13 Enhanced Mode 21 Capture (Read-Only)\n");
            sb.append("Timestamp: ").append(timestamp).append('\n');
            if (!adapterInfo.isEmpty()) sb.append("Adapter:   ").append(adapterInfo).append('\n');
            if (!maskedVin.isEmpty()) sb.append("VIN:       ").append(maskedVin).append('\n');
            sb.append("ECU CAN:   ").append(txId).append(" -> ").append(rxId)
              .append("  (Session: ").append(sessionUsed).append(")\n");
            sb.append("Scope:     ").append(scope.title).append('\n');
            sb.append("Summary:   ").append(headline()).append('\n');
            if (!statusNote.isEmpty()) sb.append("Note:      ").append(statusNote).append('\n');
            sb.append("\nNOTE: Raw payload bytes are reported verbatim (header 61 <PID> stripped).\n");
            sb.append("No write, actuator, or security commands were transmitted.\n");

            List<PidReading> okList = respondingReadings();
            if (okList.isEmpty()) {
                sb.append("\nNo Mode 21 blocks returned positive (61 xx) replies.\n");
            } else {
                sb.append("\n=== Responding Mode 21 Blocks (").append(okList.size()).append(") ===\n");
                String lastGroup = "";
                for (PidReading r : okList) {
                    if (!r.group.equals(lastGroup)) {
                        sb.append("\n[").append(r.group).append("]\n");
                        lastGroup = r.group;
                    }
                    sb.append(String.format(Locale.ROOT, "  %s  %-34s (%2d B)  %s",
                            r.pidHex, r.name, r.byteCount(), r.rawHex));
                    if (!r.diffSummary.isEmpty()) {
                        sb.append("   | Δ ").append(r.diffSummary);
                    }
                    sb.append('\n');
                }
            }

            if (!changeLog.isEmpty()) {
                sb.append("\n=== Live Byte/Bit Transitions (").append(changeLog.size()).append(") ===\n");
                for (ChangeEvent ev : changeLog) {
                    sb.append(String.format(Locale.ROOT, "  +%6.1fs  %s  %-26s  %s\n",
                            ev.elapsedMs / 1000.0, ev.pidHex, ev.name, ev.detail));
                }
            }

            if (nrcCount > 0) {
                sb.append("\n=== ECU Negative Responses (").append(nrcCount).append(") ===\n");
                for (PidReading r : readings) {
                    if (r.status == PidStatus.NRC) {
                        sb.append("  ").append(r.pidHex).append("  ").append(r.name)
                          .append("  -> NRC 0x").append(r.nrcHex);
                        if (!r.nrcDescription.isEmpty()) {
                            sb.append(" (").append(r.nrcDescription).append(')');
                        }
                        sb.append('\n');
                    }
                }
            }
            return sb.toString();
        }
    }

    /**
     * Curated read-only Mitsubishi 4N13 / ASX Engine ECU Mode 21 local identifiers.
     * Functional groupings guide on-car verification; raw payload bytes are always shown verbatim.
     */
    static final List<PidSpec> CURATED_4N13_PIDS = Collections.unmodifiableList(Arrays.asList(
            // DPF & Exhaust aftertreatment
            new PidSpec(0x10, "DPF & Exhaust", "Exhaust / DPF block 21 10", "DPF temperatures & status"),
            new PidSpec(0x11, "DPF & Exhaust", "Exhaust / DPF block 21 11", "DPF pressure / soot group"),
            new PidSpec(0x15, "DPF & Exhaust", "DPF regen / ash block 21 15", "Regen state / distance group"),
            new PidSpec(0x16, "DPF & Exhaust", "Exhaust sensor block 21 16", "Exhaust thermal / O2 group"),
            new PidSpec(0x17, "DPF & Exhaust", "DPF load / diff block 21 17", "Differential pressure group"),
            new PidSpec(0x18, "DPF & Exhaust", "DPF counter block 21 18", "Regen counter group"),
            new PidSpec(0x19, "DPF & Exhaust", "Aftertreatment block 21 19", "Aftertreatment status group"),
            // Air, Boost & EGR
            new PidSpec(0x02, "Air, Boost & EGR", "Air & boost block 21 02", "Intake / boost / MAF group"),
            new PidSpec(0x03, "Air, Boost & EGR", "Turbo / EGR block 21 03", "VGT & EGR group"),
            new PidSpec(0x47, "Air, Boost & EGR", "Boost / intake block 21 47", "Intake actuator / MAP group"),
            new PidSpec(0xC3, "Air, Boost & EGR", "Boost / EGR control 21 C3", "Control loop group A"),
            new PidSpec(0xC4, "Air, Boost & EGR", "Boost / EGR control 21 C4", "Control loop group B"),
            // Injectors & Common Rail
            new PidSpec(0x42, "Injectors & Rail", "Fuel rail block 21 42", "Rail pressure & target group"),
            new PidSpec(0x43, "Injectors & Rail", "Fuel injection block 21 43", "Injection quantity group"),
            new PidSpec(0x49, "Injectors & Rail", "Injector trim block 21 49", "Per-cylinder correction A"),
            new PidSpec(0x4B, "Injectors & Rail", "Injector trim block 21 4B", "Per-cylinder correction B"),
            new PidSpec(0x4C, "Injectors & Rail", "Injector learning 21 4C", "Small-injection learning"),
            new PidSpec(0x51, "Injectors & Rail", "Fuel SCV / pump block 21 51", "Suction control valve group"),
            new PidSpec(0xC2, "Injectors & Rail", "Injection status 21 C2", "Fuel system status group"),
            // Switches, Relays & Engine Status
            new PidSpec(0x01, "Switches & Status", "Engine general block 21 01", "Primary engine state block"),
            new PidSpec(0x1A, "Switches & Status", "Pedal / clutch switches 21 1A", "Brake, clutch & switch bits"),
            new PidSpec(0x1D, "Switches & Status", "Glow & relay status 21 1D", "Glow plugs & relay outputs"),
            new PidSpec(0x1E, "Switches & Status", "Fan / A/C / alt status 21 1E", "Load & charging requests"),
            new PidSpec(0x46, "Switches & Status", "Throttle / pedal block 21 46", "Accelerator & cruise inputs"),
            new PidSpec(0x4A, "Switches & Status", "Engine operating block 21 4A", "Runtime & state counters"),
            new PidSpec(0x4E, "Switches & Status", "Thermal / glow block 21 4E", "Glow & coolant control"),
            new PidSpec(0xA8, "Switches & Status", "Extended flags block 21 A8", "Auxiliary status flags")
    ));

    static final int MAX_CHANGE_LOG = 150;
    private static final String ENGINE_TX = "7E0";
    private static final String ENGINE_RX = "7E8";

    private final Etacs.Exchange link;
    private final Etacs.Exchange cleanupLink;
    private final Probe.Display display;
    private final Probe.Cancellation cancel;
    private final Etacs.Sleeper sleeper;
    private final VehicleCheck.MonotonicClock monoClock;
    private UpdateListener updateListener;

    EnhancedEngineScan(Etacs.Exchange link, Etacs.Exchange cleanupLink,
                       Probe.Display display, Probe.Cancellation cancel,
                       Etacs.Sleeper sleeper, VehicleCheck.MonotonicClock monoClock) {
        this.link = link;
        this.cleanupLink = cleanupLink == null ? link : cleanupLink;
        this.display = display;
        this.cancel = cancel == null ? () -> false : cancel;
        this.sleeper = sleeper == null ? Thread::sleep : sleeper;
        this.monoClock = monoClock == null ? System::currentTimeMillis : monoClock;
    }

    void setUpdateListener(UpdateListener listener) {
        this.updateListener = listener;
    }

    /**
     * Runs either a single curated 4N13 snapshot, a full 21 00–21 FF read-only discovery sweep,
     * or a continuous live byte/bit-diff watch across responding 4N13 Mode 21 blocks.
     */
    Report run(ProbeScope scope, String timestamp, String adapterInfo, String vin) throws IOException {
        ProbeScope effectiveScope = scope == null ? ProbeScope.CURATED_4N13 : scope;
        if (!configureEngineChannel(effectiveScope == ProbeScope.FULL_SWEEP)) {
            Report fail = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                    effectiveScope, "Default", 0, 0, false, true,
                    "Adapter rejected physical Engine CAN setup (7E0 -> 7E8).",
                    Collections.<PidReading>emptyList(), Collections.<ChangeEvent>emptyList());
            emit(fail);
            return fail;
        }

        String openedCloseCmd = null;
        String sessionLabel = "Default";
        List<PidSpec> targets = buildTargetList(effectiveScope);
        List<PidReading> readings = new ArrayList<>();
        List<ChangeEvent> changeLog = new ArrayList<>();
        boolean interrupted = false;
        String statusNote = "";

        try {
            // Probe first target in default session; if ECU explicitly asks for an extended session
            // (NRC 7E / 22 / 11), try read-only UDS 10 03 or KWP 10 92 and always close in finally.
            boolean triedExtended = false;
            int total = targets.size();
            for (int i = 0; i < total; i++) {
                if (cancel.cancelled()) {
                    interrupted = true;
                    statusNote = "Stopped by user after " + i + " of " + total + " PIDs.";
                    break;
                }
                PidSpec spec = targets.get(i);
                if (display != null && (effectiveScope != ProbeScope.FULL_SWEEP || (i % 8 == 0) || i == total - 1)) {
                    display.update("4N13 Mode 21 (" + effectiveScope.title + ")\n"
                            + "Probing " + spec.pidHex() + " (" + (i + 1) + " / " + total + ") · "
                            + countOk(readings) + " responding…");
                }
                PidReading r = probePid(spec, null, 0);
                if (!triedExtended && r.status == PidStatus.NRC && isSessionRequiredNrc(r.nrcHex)) {
                    triedExtended = true;
                    String opened = tryOpenReadOnlySession();
                    if (opened != null) {
                        openedCloseCmd = "1003".equals(opened) ? "1001" : "1081";
                        sessionLabel = "1003".equals(opened) ? "UDS Extended (10 03)" : "KWP Extended (10 92)";
                        r = probePid(spec, null, 0);
                    }
                }
                readings.add(r);
            }

            if (effectiveScope != ProbeScope.LIVE_WATCH || interrupted) {
                Report report = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                        effectiveScope, sessionLabel, readings.size(), 1, false, interrupted,
                        statusNote, readings, changeLog);
                emit(report);
                return report;
            }

            // Live watch phase: monitor all responding Mode 21 PIDs and highlight byte/bit transitions.
            Map<Integer, PidSpec> watchSpecs = new LinkedHashMap<>();
            Map<Integer, byte[]> baselineMap = new LinkedHashMap<>();
            Map<Integer, byte[]> prevMap = new LinkedHashMap<>();
            Map<Integer, Integer> changeCounts = new LinkedHashMap<>();
            Map<Integer, PidReading> latestByPid = new LinkedHashMap<>();

            for (int i = 0; i < readings.size(); i++) {
                PidReading r = readings.get(i);
                if (r.status == PidStatus.OK) {
                    PidSpec spec = findSpec(targets, r.pid);
                    watchSpecs.put(Integer.valueOf(r.pid), spec);
                    baselineMap.put(Integer.valueOf(r.pid), Arrays.copyOf(r.rawBytes, r.rawBytes.length));
                    prevMap.put(Integer.valueOf(r.pid), Arrays.copyOf(r.rawBytes, r.rawBytes.length));
                    changeCounts.put(Integer.valueOf(r.pid), Integer.valueOf(0));
                    latestByPid.put(Integer.valueOf(r.pid), r);
                }
            }

            if (watchSpecs.isEmpty()) {
                Report none = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                        effectiveScope, sessionLabel, readings.size(), 1, false, false,
                        "No curated 4N13 Mode 21 blocks responded. Try Full Discovery (21 00–21 FF).",
                        readings, changeLog);
                emit(none);
                return none;
            }

            // Switch to normal timeout for steady multi-frame live reads.
            link.query("ATST64");
            long startMono = monoClock.elapsedMs();
            int cycle = 1;
            Report latestReport = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                    effectiveScope, sessionLabel, targets.size(), cycle, true, false,
                    "Baseline captured (" + watchSpecs.size() + " blocks). Watching live changes…",
                    new ArrayList<>(latestByPid.values()), changeLog);
            emit(latestReport);

            while (!cancel.cancelled()) {
                cycle++;
                for (Map.Entry<Integer, PidSpec> entry : watchSpecs.entrySet()) {
                    if (cancel.cancelled()) break;
                    int pid = entry.getKey().intValue();
                    PidSpec spec = entry.getValue();
                    byte[] baseBytes = baselineMap.get(entry.getKey());
                    byte[] prevBytes = prevMap.get(entry.getKey());
                    Integer prevCountObj = changeCounts.get(entry.getKey());
                    int count = prevCountObj == null ? 0 : prevCountObj.intValue();

                    PidReading cur = probePid(spec, baseBytes, count);
                    if (cur.status == PidStatus.OK) {
                        ByteDiff stepDiff = diffPayloads(prevBytes, cur.rawBytes);
                        if (stepDiff.hasChanges()) {
                            count++;
                            changeCounts.put(entry.getKey(), Integer.valueOf(count));
                            prevMap.put(entry.getKey(), Arrays.copyOf(cur.rawBytes, cur.rawBytes.length));
                            long elapsed = Math.max(0L, monoClock.elapsedMs() - startMono);
                            if (changeLog.size() < MAX_CHANGE_LOG) {
                                changeLog.add(new ChangeEvent(elapsed, pid, spec.pidHex(), spec.name, stepDiff.summary));
                            }
                            // Rebuild with updated cumulative diff & changeCount
                            ByteDiff baseDiff = diffPayloads(baseBytes, cur.rawBytes);
                            cur = new PidReading(pid, spec.group, spec.name, PidStatus.OK,
                                    cur.rawBytes, "", baseDiff.changedIndices, baseDiff.summary, count);
                        }
                        latestByPid.put(entry.getKey(), cur);
                    }
                }
                if (cancel.cancelled()) break;

                latestReport = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                        effectiveScope, sessionLabel, targets.size(), cycle, true, false,
                        "Live watch running (" + watchSpecs.size() + " blocks · tap Stop to freeze & export).",
                        new ArrayList<>(latestByPid.values()), changeLog);
                emit(latestReport);

                try {
                    sleeper.pause(250L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }

            Report finalReport = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                    effectiveScope, sessionLabel, targets.size(), cycle, false, false,
                    "Live watch stopped after " + cycle + " cycles.",
                    new ArrayList<>(latestByPid.values()), changeLog);
            emit(finalReport);
            return finalReport;
        } finally {
            if (openedCloseCmd != null) {
                closeSessionQuietly(openedCloseCmd);
            }
        }
    }

    private boolean configureEngineChannel(boolean fastSweep) throws IOException {
        link.query("ATAL");
        String[] cmds = {
                "ATSH" + ENGINE_TX,
                "ATCRA" + ENGINE_RX,
                "ATCFC1",
                "ATFCSH" + ENGINE_TX,
                "ATFCSD30000A",
                "ATFCSM1",
                fastSweep ? "ATST19" : "ATST32"
        };
        for (String cmd : cmds) {
            String r = link.query(cmd);
            if (!"OK".equals(r)) {
                return false;
            }
        }
        return true;
    }

    private String tryOpenReadOnlySession() throws IOException {
        String r1 = queryIsoTp(link, "1003");
        if (r1 != null && r1.startsWith("50")) return "1003";
        String r2 = queryIsoTp(link, "1092");
        if (r2 != null && r2.startsWith("50")) return "1092";
        return null;
    }

    private void closeSessionQuietly(String closeCmd) {
        try {
            cleanupLink.query(closeCmd);
        } catch (IOException | SecurityException ignored) {
            // Best-effort cleanup; ATD follows in VehicleCheck.
        }
    }

    private PidReading probePid(PidSpec spec, byte[] baseline, int existingChanges) throws IOException {
        String cmd = spec.cmdHex();
        String payload = queryIsoTp(link, cmd);
        if (payload == null || payload.isEmpty()) {
            return new PidReading(spec.pid, spec.group, spec.name, PidStatus.NO_DATA,
                    null, "", null, "", existingChanges);
        }
        String expectedPrefix = String.format(Locale.ROOT, "61%02X", spec.pid);
        if (payload.startsWith(expectedPrefix)) {
            String bodyHex = payload.substring(4);
            byte[] data = hexToBytes(bodyHex);
            if (data == null) {
                return new PidReading(spec.pid, spec.group, spec.name, PidStatus.ERROR,
                        null, "", null, "", existingChanges);
            }
            ByteDiff diff = baseline == null ? new ByteDiff(null, null, "") : diffPayloads(baseline, data);
            return new PidReading(spec.pid, spec.group, spec.name, PidStatus.OK,
                    data, "", diff.changedIndices, diff.summary, existingChanges);
        }
        if (payload.startsWith("7F21") && payload.length() >= 6) {
            String nrc = payload.substring(4, 6);
            return new PidReading(spec.pid, spec.group, spec.name, PidStatus.NRC,
                    null, nrc, null, "", existingChanges);
        }
        return new PidReading(spec.pid, spec.group, spec.name, PidStatus.ERROR,
                null, "", null, "", existingChanges);
    }

    private String queryIsoTp(Etacs.Exchange ex, String cmd) throws IOException {
        String raw = ex.query(cmd);
        if (raw == null) return null;
        String upper = raw.toUpperCase(Locale.ROOT);
        if (upper.contains("NO DATA") || upper.contains("STOPPED") || upper.contains("UNABLE")) {
            return null;
        }
        try {
            return IsoTp.assemble(raw, ENGINE_RX, cmd);
        } catch (IllegalArgumentException e) {
            // Fallback to single-frame parser in case adapter emitted an unpadded short frame.
            return IsoTp.parseRawReply(raw, ENGINE_RX, cmd);
        }
    }

    private void emit(Report report) {
        if (display != null) {
            display.update(report.text);
        }
        if (updateListener != null) {
            updateListener.onUpdate(report);
        }
    }

    static List<PidSpec> buildTargetList(ProbeScope scope) {
        if (scope != ProbeScope.FULL_SWEEP) {
            return CURATED_4N13_PIDS;
        }
        Map<Integer, PidSpec> curatedByPid = new LinkedHashMap<>();
        for (PidSpec s : CURATED_4N13_PIDS) {
            curatedByPid.put(Integer.valueOf(s.pid), s);
        }
        List<PidSpec> all = new ArrayList<>(256);
        for (int pid = 0; pid <= 0xFF; pid++) {
            PidSpec known = curatedByPid.get(Integer.valueOf(pid));
            if (known != null) {
                all.add(known);
            } else {
                all.add(new PidSpec(pid, "Discovery Sweep",
                        String.format(Locale.ROOT, "Engine Local ID 21 %02X", pid), ""));
            }
        }
        return all;
    }

    private static PidSpec findSpec(List<PidSpec> list, int pid) {
        for (PidSpec s : list) {
            if (s.pid == (pid & 0xFF)) return s;
        }
        return new PidSpec(pid, "Discovery", String.format(Locale.ROOT, "Engine Local ID 21 %02X", pid & 0xFF), "");
    }

    private static int countOk(List<PidReading> list) {
        int n = 0;
        for (PidReading r : list) {
            if (r.status == PidStatus.OK) n++;
        }
        return n;
    }

    static boolean isSessionRequiredNrc(String nrcHex) {
        return "7E".equalsIgnoreCase(nrcHex)
                || "7F".equalsIgnoreCase(nrcHex)
                || "22".equalsIgnoreCase(nrcHex)
                || "11".equalsIgnoreCase(nrcHex);
    }

    /**
     * Pure-JVM byte and bit-level comparator between a baseline payload and a current payload.
     */
    static ByteDiff diffPayloads(byte[] baseline, byte[] current) {
        if (baseline == null || current == null) {
            return new ByteDiff(new int[0], Collections.<BitTransition>emptyList(), "");
        }
        int maxLen = Math.max(baseline.length, current.length);
        List<Integer> idxList = new ArrayList<>();
        List<BitTransition> bits = new ArrayList<>();
        StringBuilder summary = new StringBuilder();

        for (int i = 0; i < maxLen; i++) {
            if (i >= baseline.length || i >= current.length) {
                idxList.add(Integer.valueOf(i));
                if (summary.length() > 0) summary.append("; ");
                summary.append("B[").append(i).append("]: len ")
                       .append(baseline.length).append("→").append(current.length);
                break;
            }
            int oldVal = baseline[i] & 0xFF;
            int newVal = current[i] & 0xFF;
            if (oldVal == newVal) continue;
            idxList.add(Integer.valueOf(i));
            int xor = oldVal ^ newVal;
            List<BitTransition> byteBits = new ArrayList<>();
            for (int b = 7; b >= 0; b--) {
                if (((xor >>> b) & 1) != 0) {
                    int ob = (oldVal >>> b) & 1;
                    int nb = (newVal >>> b) & 1;
                    BitTransition bt = new BitTransition(i, b, ob, nb);
                    bits.add(bt);
                    byteBits.add(bt);
                }
            }
            if (summary.length() > 0) summary.append("; ");
            summary.append(String.format(Locale.ROOT, "B[%d]: %02X→%02X", i, oldVal, newVal));
            if (byteBits.size() <= 3 && !byteBits.isEmpty()) {
                summary.append(" (");
                for (int k = 0; k < byteBits.size(); k++) {
                    if (k > 0) summary.append(',');
                    summary.append(byteBits.get(k).describe());
                }
                summary.append(')');
            }
        }
        int[] indices = new int[idxList.size()];
        for (int i = 0; i < idxList.size(); i++) indices[i] = idxList.get(i).intValue();
        return new ByteDiff(indices, bits, summary.toString());
    }

    static String formatSpacedHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "(empty)";
        StringBuilder sb = new StringBuilder(bytes.length * 3);
        for (int i = 0; i < bytes.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format(Locale.ROOT, "%02X", bytes[i] & 0xFF));
        }
        return sb.toString();
    }

    static byte[] hexToBytes(String hex) {
        if (hex == null) return null;
        String clean = hex.replaceAll("\\s+", "");
        if (clean.length() % 2 != 0) return null;
        int len = clean.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            int hi = Character.digit(clean.charAt(i * 2), 16);
            int lo = Character.digit(clean.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    static String describeNrc(String nrcHex) {
        if (nrcHex == null) return "";
        String code = nrcHex.trim().toUpperCase(Locale.ROOT);
        if ("10".equals(code)) return "GeneralReject";
        if ("11".equals(code)) return "ServiceNotSupported";
        if ("12".equals(code)) return "SubFunctionNotSupported";
        if ("13".equals(code)) return "IncorrectMessageLength";
        if ("22".equals(code)) return "ConditionsNotCorrect";
        if ("31".equals(code)) return "RequestOutOfRange";
        if ("33".equals(code)) return "SecurityAccessDenied";
        if ("78".equals(code)) return "ResponsePending";
        if ("7E".equals(code)) return "SubFunctionNotSupportedInActiveSession";
        if ("7F".equals(code)) return "ServiceNotSupportedInActiveSession";
        return "NRC " + code;
    }
}
