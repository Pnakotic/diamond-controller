package app.asx.adaptercheck;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Strictly read-only Mitsubishi 4N13 / ASX Engine ECU (7E0 -> 7E8) Mode 21
 * (ReadDataByLocalIdentifier) diagnostic scanner and live byte/bit-diff monitor.
 *
 * Honesty & safety discipline:
 * - Never sends write (3B/2E), routine/actuator (30/31), or SecurityAccess (27) commands.
 * - Requires exact session positive echoes (50 03 / 50 92) and handles 7F 10 78 pending cleanly (#157).
 * - Reports exact raw payload bytes, byte lengths, and ISO-14229/KWP2000 NRC codes verbatim.
 * - Tracks live freshness per block, marks missed blocks STALE with last good hex preserved, and
 *   auto-stops after sustained ECU silence (#153).
 * - Retains the newest transitions in a rolling ring buffer while counting all observed changes (#159).
 */
final class EnhancedEngineScan {
    enum ProbeScope {
        CURATED_4N13("Curated 4N13 Diesel Blocks"),
        FULL_SWEEP("Full Read-Only Discovery (21 00–21 FF)"),
        LIVE_WATCH("4N13 Live Byte/Bit Watch");

        final String title;
        ProbeScope(String title) { this.title = title; }
    }

    enum PidStatus { OK, STALE, NRC, NO_DATA, ERROR }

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
                    ? Collections.<BitTransition>emptyList()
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
        final String staleReason;
        final long lastFreshElapsedMs;

        PidReading(int pid, String group, String name, PidStatus status,
                   byte[] rawBytes, String nrcHex, int[] changedBytes, String diffSummary, int changeCount) {
            this(pid, group, name, status, rawBytes, nrcHex, changedBytes, diffSummary, changeCount, "", 0L);
        }

        PidReading(int pid, String group, String name, PidStatus status,
                   byte[] rawBytes, String nrcHex, int[] changedBytes, String diffSummary, int changeCount,
                   String staleReason, long lastFreshElapsedMs) {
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
            this.staleReason = staleReason == null ? "" : staleReason;
            this.lastFreshElapsedMs = Math.max(0L, lastFreshElapsedMs);
        }

        int byteCount() {
            return rawBytes.length;
        }

        boolean ok() {
            return status == PidStatus.OK;
        }

        boolean stale() {
            return status == PidStatus.STALE;
        }

        boolean hasData() {
            return status == PidStatus.OK || status == PidStatus.STALE;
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
        final int staleCount;
        final int nrcCount;
        final int cycleCount;
        final int freshReplyCount;
        final boolean hadFreshReplies;
        final boolean liveActive;
        final boolean interrupted;
        final String statusNote;
        final List<PidReading> readings;
        final List<ChangeEvent> changeLog;
        final int totalObservedChanges;
        final String text;

        Report(String timestamp, String adapterInfo, String maskedVin,
               String txId, String rxId, ProbeScope scope, String sessionUsed,
               int totalProbed, int cycleCount, boolean liveActive, boolean interrupted,
               String statusNote, List<PidReading> readings, List<ChangeEvent> changeLog) {
            this(timestamp, adapterInfo, maskedVin, txId, rxId, scope, sessionUsed,
                    totalProbed, cycleCount, -1, liveActive, interrupted, statusNote,
                    readings, changeLog, changeLog == null ? 0 : changeLog.size());
        }

        Report(String timestamp, String adapterInfo, String maskedVin,
               String txId, String rxId, ProbeScope scope, String sessionUsed,
               int totalProbed, int cycleCount, int freshReplyCount, boolean liveActive, boolean interrupted,
               String statusNote, List<PidReading> readings, List<ChangeEvent> changeLog,
               int totalObservedChanges) {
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
                    ? Collections.<PidReading>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(readings));
            this.changeLog = changeLog == null
                    ? Collections.<ChangeEvent>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(changeLog));
            this.totalObservedChanges = Math.max(this.changeLog.size(), totalObservedChanges);
            int ok = 0;
            int stale = 0;
            int nrc = 0;
            for (PidReading r : this.readings) {
                if (r.status == PidStatus.OK) ok++;
                else if (r.status == PidStatus.STALE) stale++;
                else if (r.status == PidStatus.NRC) nrc++;
            }
            this.respondingCount = ok;
            this.staleCount = stale;
            this.nrcCount = nrc;
            this.freshReplyCount = freshReplyCount >= 0 ? freshReplyCount : ok;
            this.hadFreshReplies = this.freshReplyCount > 0;
            this.text = formatTextReport();
        }

        Report stopped() {
            return stopped("Live watch stopped (" + cycleCount + " cycles).");
        }

        Report stopped(String note) {
            return stopped(note, interrupted);
        }

        Report stopped(String note, boolean markInterrupted) {
            boolean effInterrupted = interrupted || markInterrupted;
            if (!liveActive && effInterrupted == interrupted && (note == null || note.isEmpty())) return this;
            String effNote = (note != null && !note.isEmpty()) ? note
                    : (statusNote.isEmpty() ? "Live watch stopped (" + cycleCount + " cycles)." : statusNote);
            return new Report(timestamp, adapterInfo, maskedVin, txId, rxId, scope, sessionUsed,
                    totalProbed, cycleCount, freshReplyCount, false, effInterrupted, effNote,
                    readings, changeLog, totalObservedChanges);
        }

        /** Returns both currently OK and STALE (previously responding) readings for display/export. */
        List<PidReading> respondingReadings() {
            List<PidReading> out = new ArrayList<>();
            for (PidReading r : readings) {
                if (r.hasData()) out.add(r);
            }
            return out;
        }

        String headline() {
            StringBuilder sb = new StringBuilder();
            if (scope == ProbeScope.LIVE_WATCH) {
                sb.append(respondingCount).append(" fresh");
                if (staleCount > 0) sb.append(" · ").append(staleCount).append(" stale");
                sb.append(" Mode 21 blocks · ").append(cycleCount).append(cycleCount == 1 ? " cycle" : " cycles");
                if (totalObservedChanges > 0) {
                    sb.append(" · ").append(totalObservedChanges)
                      .append(totalObservedChanges == 1 ? " change" : " changes");
                }
            } else {
                sb.append(respondingCount).append(" / ").append(totalProbed).append(" Mode 21 blocks responded");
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

            List<PidReading> dataList = respondingReadings();
            if (dataList.isEmpty()) {
                sb.append("\nNo Mode 21 blocks returned positive (61 xx) replies.\n");
            } else {
                sb.append("\n=== Mode 21 Blocks (").append(respondingCount).append(" fresh");
                if (staleCount > 0) sb.append(", ").append(staleCount).append(" stale");
                sb.append(") ===\n");
                String lastGroup = "";
                for (PidReading r : dataList) {
                    if (!r.group.equals(lastGroup)) {
                        sb.append("\n[").append(r.group).append("]\n");
                        lastGroup = r.group;
                    }
                    sb.append(String.format(Locale.ROOT, "  %s  %-34s (%2d B)  %s",
                            r.pidHex, r.name, r.byteCount(), r.rawHex));
                    if (r.stale()) {
                        sb.append(String.format(Locale.ROOT, "   [STALE: %s · last good +%.1fs]",
                                r.staleReason.isEmpty() ? "no reply" : r.staleReason,
                                r.lastFreshElapsedMs / 1000.0));
                    }
                    if (!r.diffSummary.isEmpty()) {
                        sb.append("   | Δ ").append(r.diffSummary);
                    }
                    sb.append('\n');
                }
            }

            if (!changeLog.isEmpty()) {
                sb.append("\n=== Live Byte/Bit Transitions (");
                if (totalObservedChanges > changeLog.size()) {
                    sb.append("latest ").append(changeLog.size()).append(" of ")
                      .append(totalObservedChanges).append(" observed");
                } else {
                    sb.append(changeLog.size());
                }
                sb.append(") ===\n");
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

    static final List<PidSpec> CURATED_4N13_PIDS = Collections.unmodifiableList(Arrays.asList(
            new PidSpec(0x10, "DPF & Exhaust", "Exhaust / DPF block 21 10", "DPF temperatures & status"),
            new PidSpec(0x11, "DPF & Exhaust", "Exhaust / DPF block 21 11", "DPF pressure / soot group"),
            new PidSpec(0x15, "DPF & Exhaust", "DPF regen / ash block 21 15", "Regen state / distance group"),
            new PidSpec(0x16, "DPF & Exhaust", "Exhaust sensor block 21 16", "Exhaust thermal / O2 group"),
            new PidSpec(0x17, "DPF & Exhaust", "DPF load / diff block 21 17", "Differential pressure group"),
            new PidSpec(0x18, "DPF & Exhaust", "DPF counter block 21 18", "Regen counter group"),
            new PidSpec(0x19, "DPF & Exhaust", "Aftertreatment block 21 19", "Aftertreatment status group"),
            new PidSpec(0x02, "Air, Boost & EGR", "Air & boost block 21 02", "Intake / boost / MAF group"),
            new PidSpec(0x03, "Air, Boost & EGR", "Turbo / EGR block 21 03", "VGT & EGR group"),
            new PidSpec(0x47, "Air, Boost & EGR", "Boost / intake block 21 47", "Intake actuator / MAP group"),
            new PidSpec(0xC3, "Air, Boost & EGR", "Boost / EGR control 21 C3", "Control loop group A"),
            new PidSpec(0xC4, "Air, Boost & EGR", "Boost / EGR control 21 C4", "Control loop group B"),
            new PidSpec(0x42, "Injectors & Rail", "Fuel rail block 21 42", "Rail pressure & target group"),
            new PidSpec(0x43, "Injectors & Rail", "Fuel injection block 21 43", "Injection quantity group"),
            new PidSpec(0x49, "Injectors & Rail", "Injector trim block 21 49", "Per-cylinder correction A"),
            new PidSpec(0x4B, "Injectors & Rail", "Injector trim block 21 4B", "Per-cylinder correction B"),
            new PidSpec(0x4C, "Injectors & Rail", "Injector learning 21 4C", "Small-injection learning"),
            new PidSpec(0x51, "Injectors & Rail", "Fuel SCV / pump block 21 51", "Suction control valve group"),
            new PidSpec(0xC2, "Injectors & Rail", "Injection status 21 C2", "Fuel system status group"),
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
    static final int SILENT_STOP_CYCLES = 4;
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

    Report run(ProbeScope scope, String timestamp, String adapterInfo, String vin) throws IOException {
        ProbeScope effectiveScope = scope == null ? ProbeScope.CURATED_4N13 : scope;
        if (!configureEngineChannel(effectiveScope == ProbeScope.FULL_SWEEP)) {
            Report fail = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                    effectiveScope, "Default", 0, 0, 0, false, true,
                    "Adapter rejected physical Engine CAN setup (7E0 -> 7E8).",
                    Collections.<PidReading>emptyList(), Collections.<ChangeEvent>emptyList(), 0);
            emit(fail);
            return fail;
        }

        String openedCloseCmd = null;
        String sessionLabel = "Default";
        List<PidSpec> targets = buildTargetList(effectiveScope);
        List<PidReading> readings = new ArrayList<>();
        LinkedList<ChangeEvent> changeLog = new LinkedList<>();
        int totalObservedChanges = 0;
        boolean interrupted = false;
        String statusNote = "";
        Report finalReport = null;
        Report lastEmittedReport = null;
        boolean userCancelled = false;
        boolean transportFailed = false;

        try {
            scanBody: {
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
                PidReading r = probePid(spec, null, 0, 0L);
                if (!triedExtended && r.status == PidStatus.NRC && isSessionRequiredNrc(r.nrcHex)) {
                    triedExtended = true;
                    SessionAttempt sa = tryOpenReadOnlySession();
                    if (sa.openedCmd != null) {
                        openedCloseCmd = "1003".equals(sa.openedCmd) ? "1001" : "1081";
                        sessionLabel = "1003".equals(sa.openedCmd) ? "UDS Extended (10 03)" : "KWP Extended (10 92)";
                        r = probePid(spec, null, 0, 0L);
                    } else if (sa.unresolved) {
                        // #174: Unresolved session transition (pending-only or mismatched echo) — stop scanning
                        // rather than sending further Mode 21 reads on an unknown ECU session state.
                        readings.add(r);
                        sessionLabel = "Unconfirmed (" + sa.sessionTag + ")";
                        statusNote = sa.note;
                        interrupted = true;
                        break;
                    } else if (!sa.note.isEmpty()) {
                        statusNote = sa.note;
                    }
                }
                readings.add(r);
            }

            if (effectiveScope != ProbeScope.LIVE_WATCH || interrupted) {
                finalReport = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                        effectiveScope, sessionLabel, readings.size(), 1, countOk(readings),
                        false, interrupted, statusNote, readings, changeLog, totalObservedChanges);
                break scanBody;
            }

            Map<Integer, PidSpec> watchSpecs = new LinkedHashMap<>();
            Map<Integer, byte[]> baselineMap = new LinkedHashMap<>();
            Map<Integer, byte[]> prevMap = new LinkedHashMap<>();
            Map<Integer, Integer> changeCounts = new LinkedHashMap<>();
            Map<Integer, Long> lastFreshElapsedMap = new LinkedHashMap<>();
            Map<Integer, PidReading> latestByPid = new LinkedHashMap<>();

            for (int i = 0; i < readings.size(); i++) {
                PidReading r = readings.get(i);
                if (r.status == PidStatus.OK) {
                    PidSpec spec = findSpec(targets, r.pid);
                    Integer key = Integer.valueOf(r.pid);
                    watchSpecs.put(key, spec);
                    baselineMap.put(key, Arrays.copyOf(r.rawBytes, r.rawBytes.length));
                    prevMap.put(key, Arrays.copyOf(r.rawBytes, r.rawBytes.length));
                    changeCounts.put(key, Integer.valueOf(0));
                    lastFreshElapsedMap.put(key, Long.valueOf(0L));
                    latestByPid.put(key, r);
                }
            }

            if (watchSpecs.isEmpty()) {
                finalReport = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                        effectiveScope, sessionLabel, readings.size(), 1, 0, false, false,
                        statusNote.isEmpty()
                                ? "No curated 4N13 Mode 21 blocks responded. Try Full Discovery (21 00–21 FF)."
                                : statusNote,
                        readings, changeLog, totalObservedChanges);
                break scanBody;
            }

            link.query("ATST64");
            long startMono = monoClock.elapsedMs();
            int completedCycles = 1;
            int attemptedCycles = 1;
            int unusableCycles = 0;
            boolean stoppedMidCycle = false;
            Report latestReport = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                    effectiveScope, sessionLabel, targets.size(), completedCycles, watchSpecs.size(), true, false,
                    "Baseline captured (" + watchSpecs.size() + " blocks). Watching live changes…",
                    new ArrayList<>(latestByPid.values()), changeLog, totalObservedChanges);
            lastEmittedReport = latestReport;
            emit(latestReport);

            String stopNote = "";
            while (!cancel.cancelled()) {
                attemptedCycles = completedCycles + 1;
                int freshThisCycle = 0;
                int refusedThisCycle = 0;
                int errorThisCycle = 0;
                String lastRefusalNrc = "";
                String lastErrorReason = "";
                boolean cycleCancelled = false;

                // Stage per-cycle updates so stopping partway through a cycle never mixes
                // fresh cycle-N values with unpolled cycle-(N-1) values (#179).
                Map<Integer, PidReading> stagedReadings = new LinkedHashMap<>();
                Map<Integer, byte[]> stagedPrev = new LinkedHashMap<>(prevMap);
                Map<Integer, Integer> stagedCounts = new LinkedHashMap<>(changeCounts);
                Map<Integer, Long> stagedLastFresh = new LinkedHashMap<>(lastFreshElapsedMap);
                List<ChangeEvent> stagedEvents = new ArrayList<>();
                int stagedTotalChanges = totalObservedChanges;

                for (Map.Entry<Integer, PidSpec> entry : watchSpecs.entrySet()) {
                    if (cancel.cancelled()) {
                        cycleCancelled = true;
                        break;
                    }
                    Integer key = entry.getKey();
                    int pid = key.intValue();
                    PidSpec spec = entry.getValue();
                    byte[] baseBytes = baselineMap.get(key);
                    byte[] prevBytes = stagedPrev.get(key);
                    Integer prevCountObj = stagedCounts.get(key);
                    int count = prevCountObj == null ? 0 : prevCountObj.intValue();
                    long elapsed = Math.max(0L, monoClock.elapsedMs() - startMono);

                    PidReading cur = probePid(spec, baseBytes, count, elapsed);
                    if (cur.status == PidStatus.OK) {
                        freshThisCycle++;
                        stagedLastFresh.put(key, Long.valueOf(elapsed));
                        ByteDiff stepDiff = diffPayloads(prevBytes, cur.rawBytes);
                        if (stepDiff.hasChanges()) {
                            count++;
                            stagedCounts.put(key, Integer.valueOf(count));
                            stagedPrev.put(key, Arrays.copyOf(cur.rawBytes, cur.rawBytes.length));
                            stagedTotalChanges++;
                            stagedEvents.add(new ChangeEvent(elapsed, pid, spec.pidHex(), spec.name, stepDiff.summary));
                            ByteDiff baseDiff = diffPayloads(baseBytes, cur.rawBytes);
                            cur = new PidReading(pid, spec.group, spec.name, PidStatus.OK,
                                    cur.rawBytes, "", baseDiff.changedIndices, baseDiff.summary, count, "", elapsed);
                        }
                        stagedReadings.put(key, cur);
                    } else {
                        String reason;
                        if (cur.status == PidStatus.NRC) {
                            refusedThisCycle++;
                            lastRefusalNrc = cur.nrcHex;
                            reason = "NRC 0x" + cur.nrcHex;
                        } else if (cur.status == PidStatus.NO_DATA) {
                            reason = "NO DATA";
                        } else {
                            errorThisCycle++;
                            reason = cur.staleReason.isEmpty() ? "invalid reply" : cur.staleReason;
                            lastErrorReason = reason;
                        }
                        Long lastFreshObj = stagedLastFresh.get(key);
                        long lastFreshMs = lastFreshObj == null ? 0L : lastFreshObj.longValue();
                        ByteDiff baseDiff = diffPayloads(baseBytes, prevBytes);
                        stagedReadings.put(key, new PidReading(pid, spec.group, spec.name, PidStatus.STALE,
                                prevBytes, cur.nrcHex, baseDiff.changedIndices, baseDiff.summary, count,
                                reason, lastFreshMs));
                    }
                }
                if (cycleCancelled || cancel.cancelled()) {
                    stoppedMidCycle = (stagedReadings.size() > 0 && stagedReadings.size() < watchSpecs.size());
                    if (!stoppedMidCycle && stagedReadings.size() == watchSpecs.size()) {
                        // Full cycle completed before stop was observed; commit it cleanly.
                        completedCycles = attemptedCycles;
                        latestByPid.clear();
                        latestByPid.putAll(stagedReadings);
                        prevMap.clear();
                        prevMap.putAll(stagedPrev);
                        changeCounts.clear();
                        changeCounts.putAll(stagedCounts);
                        lastFreshElapsedMap.clear();
                        lastFreshElapsedMap.putAll(stagedLastFresh);
                        for (ChangeEvent ev : stagedEvents) {
                            if (changeLog.size() >= MAX_CHANGE_LOG) changeLog.removeFirst();
                            changeLog.addLast(ev);
                        }
                        totalObservedChanges = stagedTotalChanges;
                    }
                    break;
                }

                // Commit complete cycle atomically
                completedCycles = attemptedCycles;
                latestByPid.clear();
                latestByPid.putAll(stagedReadings);
                prevMap.clear();
                prevMap.putAll(stagedPrev);
                changeCounts.clear();
                changeCounts.putAll(stagedCounts);
                lastFreshElapsedMap.clear();
                lastFreshElapsedMap.putAll(stagedLastFresh);
                for (ChangeEvent ev : stagedEvents) {
                    if (changeLog.size() >= MAX_CHANGE_LOG) changeLog.removeFirst();
                    changeLog.addLast(ev);
                }
                totalObservedChanges = stagedTotalChanges;

                if (freshThisCycle == 0) {
                    unusableCycles++;
                    String warnNote;
                    if (refusedThisCycle > 0) {
                        warnNote = "ECU refused live reads (NRC 0x" + lastRefusalNrc + ", " + unusableCycles
                                + "/" + SILENT_STOP_CYCLES + " cycles) — last good values marked STALE.";
                    } else if (errorThisCycle > 0) {
                        warnNote = "ECU returned unusable replies (" + lastErrorReason + ", " + unusableCycles
                                + "/" + SILENT_STOP_CYCLES + " cycles) — last good values marked STALE.";
                    } else {
                        warnNote = "ECU silent (" + unusableCycles + "/" + SILENT_STOP_CYCLES
                                + " cycles) — last good values marked STALE.";
                    }
                    latestReport = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                            effectiveScope, sessionLabel, targets.size(), completedCycles, 0, true, false,
                            warnNote, new ArrayList<>(latestByPid.values()), changeLog, totalObservedChanges);
                    lastEmittedReport = latestReport;
                    emit(latestReport);
                    if (unusableCycles >= SILENT_STOP_CYCLES) {
                        if (refusedThisCycle > 0) {
                            stopNote = "Stopped: ECU refused live reads (NRC 0x" + lastRefusalNrc + " across "
                                    + unusableCycles + " consecutive cycles). Last good values preserved as STALE.";
                        } else if (errorThisCycle > 0) {
                            stopNote = "Stopped: ECU returned unusable replies (" + lastErrorReason + " across "
                                    + unusableCycles + " consecutive cycles). Last good values preserved as STALE.";
                        } else {
                            stopNote = "Stopped: ECU stopped answering (" + unusableCycles
                                    + " consecutive silent cycles). Last good values preserved as STALE.";
                        }
                        break;
                    }
                } else {
                    unusableCycles = 0;
                    String liveNote = freshThisCycle < watchSpecs.size()
                            ? ("Live watch (" + freshThisCycle + "/" + watchSpecs.size() + " fresh · "
                                + (watchSpecs.size() - freshThisCycle) + " stale).")
                            : ("Live watch running (" + watchSpecs.size() + " blocks · tap Stop to freeze & export).");
                    latestReport = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                            effectiveScope, sessionLabel, targets.size(), completedCycles, freshThisCycle, true, false,
                            liveNote, new ArrayList<>(latestByPid.values()), changeLog, totalObservedChanges);
                    lastEmittedReport = latestReport;
                    emit(latestReport);
                }

                try {
                    sleeper.pause(250L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }

            if (stopNote.isEmpty()) {
                if (stoppedMidCycle) {
                    stopNote = "Live watch stopped after " + completedCycles + " completed cycle"
                            + (completedCycles == 1 ? "" : "s") + " (partial cycle " + attemptedCycles + " discarded).";
                } else {
                    stopNote = "Live watch stopped after " + completedCycles + " cycle"
                            + (completedCycles == 1 ? "" : "s") + ".";
                }
            }
            int finalFresh = countOk(new ArrayList<>(latestByPid.values()));
            finalReport = new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                    effectiveScope, sessionLabel, targets.size(), completedCycles, finalFresh, false, stoppedMidCycle,
                    stopNote, new ArrayList<>(latestByPid.values()), changeLog, totalObservedChanges);
            }
        } catch (IOException ex) {
            if (cancel.cancelled() && ex instanceof InterruptedIOException) {
                userCancelled = true;
            } else {
                transportFailed = true;
            }
            throw ex;
        } finally {
            boolean closedOk = true;
            if (openedCloseCmd != null) {
                closedOk = closeSessionQuietly(openedCloseCmd);
            }
            if (finalReport != null) {
                if (!closedOk) {
                    String note = finalReport.statusNote.isEmpty()
                            ? "ECU session close (" + openedCloseCmd + ") unconfirmed."
                            : finalReport.statusNote + " ECU session close (" + openedCloseCmd + ") unconfirmed.";
                    finalReport = finalReport.stopped(note);
                }
                emit(finalReport);
            } else if (!closedOk || lastEmittedReport != null) {
                // #232, #246: Distinguish cooperative Stop from transport failures and mark interrupted=true on errors.
                boolean cooperativeStop = userCancelled || (cancel.cancelled() && !transportFailed);
                String baseNote;
                boolean markInterrupted;
                if (cooperativeStop) {
                    if (effectiveScope == ProbeScope.LIVE_WATCH) {
                        int cycles = lastEmittedReport != null ? lastEmittedReport.cycleCount : 0;
                        baseNote = "Live watch stopped after " + cycles + " cycle" + (cycles == 1 ? "" : "s") + ".";
                        markInterrupted = false;
                    } else {
                        baseNote = "Stopped by user.";
                        markInterrupted = true;
                    }
                } else {
                    baseNote = "Interrupted by transport error.";
                    markInterrupted = true;
                }
                String errNote = !closedOk
                        ? baseNote + " ECU session close (" + openedCloseCmd + ") unconfirmed."
                        : baseNote;
                if (lastEmittedReport != null) {
                    emit(lastEmittedReport.stopped(errNote, markInterrupted));
                } else {
                    emit(new Report(timestamp, adapterInfo, vin, ENGINE_TX, ENGINE_RX,
                            effectiveScope, sessionLabel, readings.size(), 1, countOk(readings),
                            false, markInterrupted || !closedOk, errNote, readings, changeLog, totalObservedChanges));
                }
            }
        }
        return finalReport;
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

    static final class SessionAttempt {
        final String openedCmd;
        final boolean unresolved;
        final String sessionTag;
        final String note;
        SessionAttempt(String openedCmd, boolean unresolved, String sessionTag, String note) {
            this.openedCmd = openedCmd;
            this.unresolved = unresolved;
            this.sessionTag = sessionTag == null ? "" : sessionTag;
            this.note = note == null ? "" : note;
        }
    }

    /**
     * Attempts read-only extended session (10 03 -> 50 03, fallback 10 92 -> 50 92 ONLY on explicit
     * non-pending refusal or silence). Never retransmits 10 03 / 10 92 after 7F 10 78 ResponsePending;
     * flags pending-only and mismatched 50 xx echoes as unresolved so the caller halts (#157, #174).
     */
    private SessionAttempt tryOpenReadOnlySession() throws IOException {
        String r1 = queryIsoTp(link, "1003");
        if (r1 != null && r1.startsWith("5003")) return new SessionAttempt("1003", false, "", "");
        if (IsoTp.isPending(r1)) {
            return new SessionAttempt(null, true, "10 03 pending",
                    "Extended session 10 03 stayed ResponsePending (7F 10 78) without final confirmation; scan stopped because ECU session state is unconfirmed.");
        }
        if (r1 != null && r1.startsWith("50")) {
            return new SessionAttempt(null, true, "echo " + r1,
                    "Unexpected session echo (" + r1 + ") for 10 03; scan stopped because ECU session state is unconfirmed.");
        }
        if (r1 == null || r1.startsWith("7F10")) {
            String r2 = queryIsoTp(link, "1092");
            if (r2 != null && r2.startsWith("5092")) return new SessionAttempt("1092", false, "", "");
            if (IsoTp.isPending(r2)) {
                return new SessionAttempt(null, true, "10 92 pending",
                        "Extended session 10 92 stayed ResponsePending (7F 10 78) without final confirmation; scan stopped because ECU session state is unconfirmed.");
            }
            if (r2 != null && r2.startsWith("50")) {
                return new SessionAttempt(null, true, "echo " + r2,
                        "Unexpected session echo (" + r2 + ") for 10 92; scan stopped because ECU session state is unconfirmed.");
            }
        }
        return new SessionAttempt(null, false, "", "");
    }

    private boolean closeSessionQuietly(String closeCmd) {
        try {
            String reply = queryIsoTp(cleanupLink, closeCmd);
            String expectedSub = closeCmd.length() >= 4 ? closeCmd.substring(2, 4) : "";
            return reply != null && reply.startsWith("50" + expectedSub);
        } catch (IOException | SecurityException ignored) {
            return false;
        }
    }

    private PidReading probePid(PidSpec spec, byte[] baseline, int existingChanges, long elapsedMs) throws IOException {
        String cmd = spec.cmdHex();
        String payload = queryIsoTp(link, cmd);
        if (payload == null || payload.isEmpty()) {
            return new PidReading(spec.pid, spec.group, spec.name, PidStatus.NO_DATA,
                    null, "", null, "", existingChanges, "NO DATA", elapsedMs);
        }
        String expectedPrefix = String.format(Locale.ROOT, "61%02X", spec.pid);
        if (payload.startsWith(expectedPrefix)) {
            String bodyHex = payload.substring(4);
            byte[] data = hexToBytes(bodyHex);
            if (data == null || data.length == 0) {
                return new PidReading(spec.pid, spec.group, spec.name, PidStatus.ERROR,
                        null, "", null, "", existingChanges,
                        bodyHex.isEmpty() ? "empty data body" : "malformed payload", elapsedMs);
            }
            ByteDiff diff = baseline == null ? new ByteDiff(null, null, "") : diffPayloads(baseline, data);
            return new PidReading(spec.pid, spec.group, spec.name, PidStatus.OK,
                    data, "", diff.changedIndices, diff.summary, existingChanges, "", elapsedMs);
        }
        if (payload.startsWith("7F21") && payload.length() >= 6) {
            String nrc = payload.substring(4, 6);
            return new PidReading(spec.pid, spec.group, spec.name, PidStatus.NRC,
                    null, nrc, null, "", existingChanges, "NRC 0x" + nrc, elapsedMs);
        }
        return new PidReading(spec.pid, spec.group, spec.name, PidStatus.ERROR,
                null, "", null, "", existingChanges, "unexpected reply", elapsedMs);
    }

    private String queryIsoTp(Etacs.Exchange ex, String cmd) throws IOException {
        String raw = ex.query(cmd);
        if (raw == null || raw.isEmpty()) return null;
        return IsoTp.assembleOrRaw(raw, ENGINE_RX, cmd);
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
