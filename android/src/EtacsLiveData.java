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
 * Strictly read-only ETACS (620 -> 504) M.U.T.-III Mode 21 Live Data List monitor
 * and Companion Body Modules (Combination Meter, A/C, TPMS, ABS/ASC) read-only snapshot.
 *
 * Safety & audit hardening (#152, #153, #157, #158, #159):
 * - Strictly read-only: only KWP2000/UDS session open/close (10 92/10 81, 10 03/10 01),
 *   identification (1A 87/9C/90, 22 F1 87), and ReadDataByLocalIdentifier (21 xx).
 * - Requires exact session positive echoes (50 92 / 50 03) and handles 7F 10 78 pending cleanly (#157).
 * - Tracks live freshness per ETACS PID, marks missed PIDs STALE with last good hex preserved,
 *   and auto-stops after sustained silence (#153).
 * - Retains newest bit toggles in a rolling ring buffer while counting all observed toggles (#159).
 * - Emits regular progress during ETACS 254-PID discovery inside body snapshots (#158).
 */
final class EtacsLiveData {
    enum ScanMode {
        ETACS_LIVE_WATCH("ETACS Live Switch & Input Monitor"),
        BODY_STATUS_SNAPSHOT("ETACS & Companion Body Modules Snapshot");

        final String title;
        ScanMode(String title) { this.title = title; }
    }

    enum ModuleStatus { OK, NO_DATA, NO_REPLY, SESSION_ERROR, SETUP_ERROR }

    interface UpdateListener {
        void onUpdate(Report report);
    }

    static final class PidSpec {
        final int pid;
        final String label;

        PidSpec(int pid, String label) {
            this.pid = pid & 0xFF;
            this.label = label;
        }

        String pidHex() {
            return String.format(Locale.ROOT, "21 %02X", pid);
        }

        String cmdHex() {
            return String.format(Locale.ROOT, "21%02X", pid);
        }
    }

    static final class ModuleSpec {
        final String name;
        final String txId;
        final String rxId;
        final String altTxId;
        final String altRxId;
        final boolean fullSweep;
        final List<PidSpec> pids;

        ModuleSpec(String name, String txId, String rxId, String altTxId, String altRxId,
                   boolean fullSweep, List<PidSpec> pids) {
            this.name = name;
            this.txId = txId;
            this.rxId = rxId;
            this.altTxId = altTxId;
            this.altRxId = altRxId;
            this.fullSweep = fullSweep;
            this.pids = pids == null
                    ? Collections.<PidSpec>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(pids));
        }
    }

    static final class LivePid {
        final int pid;
        final String pidHex;
        final String label;
        final byte[] rawBytes;
        final String rawHex;
        final int[] changedBytes;
        final String diffSummary;
        final int toggleCount;
        final boolean stale;
        final String staleReason;
        final long lastFreshElapsedMs;

        LivePid(int pid, String label, byte[] rawBytes, int[] changedBytes, String diffSummary, int toggleCount) {
            this(pid, label, rawBytes, changedBytes, diffSummary, toggleCount, false, "", 0L);
        }

        LivePid(int pid, String label, byte[] rawBytes, int[] changedBytes, String diffSummary, int toggleCount,
                boolean stale, String staleReason, long lastFreshElapsedMs) {
            this.pid = pid & 0xFF;
            this.pidHex = String.format(Locale.ROOT, "21 %02X", this.pid);
            this.label = label == null ? ("Local ID " + this.pidHex) : label;
            this.rawBytes = rawBytes == null ? new byte[0] : Arrays.copyOf(rawBytes, rawBytes.length);
            this.rawHex = EnhancedEngineScan.formatSpacedHex(this.rawBytes);
            this.changedBytes = changedBytes == null ? new int[0] : Arrays.copyOf(changedBytes, changedBytes.length);
            this.diffSummary = diffSummary == null ? "" : diffSummary;
            this.toggleCount = Math.max(0, toggleCount);
            this.stale = stale;
            this.staleReason = staleReason == null ? "" : staleReason;
            this.lastFreshElapsedMs = Math.max(0L, lastFreshElapsedMs);
        }

        int byteCount() { return rawBytes.length; }
        boolean changed() { return changedBytes.length > 0; }
    }

    static final class ToggleEvent {
        final long elapsedMs;
        final String moduleName;
        final int pid;
        final String pidHex;
        final int byteIndex;
        final int bitIndex;
        final int oldBit;
        final int newBit;
        final String summary;

        ToggleEvent(long elapsedMs, String moduleName, int pid, String pidHex,
                    int byteIndex, int bitIndex, int oldBit, int newBit, String summary) {
            this.elapsedMs = Math.max(0L, elapsedMs);
            this.moduleName = moduleName == null ? "ETACS" : moduleName;
            this.pid = pid & 0xFF;
            this.pidHex = pidHex == null ? "" : pidHex;
            this.byteIndex = byteIndex;
            this.bitIndex = bitIndex;
            this.oldBit = oldBit;
            this.newBit = newBit;
            this.summary = summary == null ? "" : summary;
        }
    }

    static final class ModuleBlock {
        final String name;
        final String txId;
        final String rxId;
        final ModuleStatus status;
        final String partNumber;
        final String softwareId;
        final String detail;
        final int probedCount;
        final List<LivePid> pids;

        ModuleBlock(String name, String txId, String rxId, ModuleStatus status,
                    String partNumber, String softwareId, String detail,
                    int probedCount, List<LivePid> pids) {
            this.name = name == null ? "" : name;
            this.txId = txId == null ? "" : txId;
            this.rxId = rxId == null ? "" : rxId;
            this.status = status;
            this.partNumber = partNumber == null ? "" : partNumber;
            this.softwareId = softwareId == null ? "" : softwareId;
            this.detail = detail == null ? "" : detail;
            this.probedCount = Math.max(0, probedCount);
            this.pids = pids == null
                    ? Collections.<LivePid>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(pids));
        }

        boolean responded() {
            return status == ModuleStatus.OK || status == ModuleStatus.NO_DATA || status == ModuleStatus.SESSION_ERROR;
        }

        int freshPidCount() {
            int n = 0;
            for (LivePid p : pids) {
                if (!p.stale) n++;
            }
            return n;
        }

        int stalePidCount() {
            int n = 0;
            for (LivePid p : pids) {
                if (p.stale) n++;
            }
            return n;
        }
    }

    static final class Report {
        final String timestamp;
        final String adapterInfo;
        final String maskedVin;
        final ScanMode mode;
        final int cycleCount;
        final int freshReplyCount;
        final boolean hadFreshReplies;
        final boolean liveActive;
        final boolean interrupted;
        final String statusNote;
        final List<ModuleBlock> modules;
        final List<ToggleEvent> toggles;
        final int totalObservedToggles;
        final String text;

        Report(String timestamp, String adapterInfo, String maskedVin, ScanMode mode,
               int cycleCount, boolean liveActive, boolean interrupted, String statusNote,
               List<ModuleBlock> modules, List<ToggleEvent> toggles) {
            this(timestamp, adapterInfo, maskedVin, mode, cycleCount, -1, liveActive, interrupted,
                    statusNote, modules, toggles, toggles == null ? 0 : toggles.size());
        }

        Report(String timestamp, String adapterInfo, String maskedVin, ScanMode mode,
               int cycleCount, int freshReplyCount, boolean liveActive, boolean interrupted, String statusNote,
               List<ModuleBlock> modules, List<ToggleEvent> toggles, int totalObservedToggles) {
            this.timestamp = timestamp == null ? "" : timestamp;
            this.adapterInfo = adapterInfo == null ? "" : adapterInfo;
            this.maskedVin = maskedVin == null ? "" : BackupLibrary.maskVin(maskedVin);
            this.mode = mode == null ? ScanMode.BODY_STATUS_SNAPSHOT : mode;
            this.cycleCount = Math.max(0, cycleCount);
            this.liveActive = liveActive;
            this.interrupted = interrupted;
            this.statusNote = statusNote == null ? "" : statusNote;
            this.modules = modules == null
                    ? Collections.<ModuleBlock>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(modules));
            this.toggles = toggles == null
                    ? Collections.<ToggleEvent>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(toggles));
            this.totalObservedToggles = Math.max(this.toggles.size(), totalObservedToggles);
            int freshCalc = 0;
            for (ModuleBlock m : this.modules) freshCalc += m.freshPidCount();
            this.freshReplyCount = freshReplyCount >= 0 ? freshReplyCount : freshCalc;
            this.hadFreshReplies = this.freshReplyCount > 0;
            this.text = formatTextReport();
        }

        Report stopped() {
            return stopped("Live monitor stopped (" + cycleCount + " cycles).");
        }

        Report stopped(String note) {
            return stopped(note, interrupted);
        }

        Report stopped(String note, boolean markInterrupted) {
            boolean effInterrupted = interrupted || markInterrupted;
            if (!liveActive && effInterrupted == interrupted && (note == null || note.isEmpty())) return this;
            String effNote = (note != null && !note.isEmpty()) ? note
                    : (statusNote.isEmpty() ? "Live monitor stopped (" + cycleCount + " cycles)." : statusNote);
            return new Report(timestamp, adapterInfo, maskedVin, mode, cycleCount, freshReplyCount,
                    false, effInterrupted, effNote, modules, toggles, totalObservedToggles);
        }

        int totalRespondingPids() {
            int n = 0;
            for (ModuleBlock m : modules) n += m.freshPidCount();
            return n;
        }

        int totalStalePids() {
            int n = 0;
            for (ModuleBlock m : modules) n += m.stalePidCount();
            return n;
        }

        int respondedModules() {
            int n = 0;
            for (ModuleBlock m : modules) {
                if (m.responded()) n++;
            }
            return n;
        }

        String headline() {
            StringBuilder sb = new StringBuilder();
            if (mode == ScanMode.ETACS_LIVE_WATCH) {
                sb.append(totalRespondingPids()).append(" fresh");
                int st = totalStalePids();
                if (st > 0) sb.append(" · ").append(st).append(" stale");
                sb.append(" ETACS live PIDs · ").append(cycleCount).append(cycleCount == 1 ? " cycle" : " cycles");
                if (totalObservedToggles > 0) {
                    sb.append(" · ").append(totalObservedToggles)
                      .append(totalObservedToggles == 1 ? " toggle" : " toggles");
                }
            } else {
                sb.append(respondedModules()).append(" / ").append(modules.size())
                  .append(" body ECUs responded · ").append(totalRespondingPids()).append(" Mode 21 blocks");
            }
            if (interrupted) sb.append(" · partial");
            return sb.toString();
        }

        String suggestedFileName() {
            String tsClean = timestamp.replaceAll("[^0-9]", "");
            if (tsClean.length() > 14) tsClean = tsClean.substring(0, 14);
            if (tsClean.isEmpty()) tsClean = "capture";
            String tag = mode == ScanMode.ETACS_LIVE_WATCH ? "ETACS_Live" : "Body_Status";
            return "Diamond_" + tag + "_" + tsClean + ".txt";
        }

        String formatTextReport() {
            StringBuilder sb = new StringBuilder();
            sb.append("Diamond Controller v").append(InspectionReport.APP_VERSION)
              .append(" — ").append(mode.title).append(" (Read-Only)\n");
            sb.append("Timestamp: ").append(timestamp).append('\n');
            if (!adapterInfo.isEmpty()) sb.append("Adapter:   ").append(adapterInfo).append('\n');
            if (!maskedVin.isEmpty()) sb.append("VIN:       ").append(maskedVin).append('\n');
            sb.append("Summary:   ").append(headline()).append('\n');
            if (!statusNote.isEmpty()) sb.append("Note:      ").append(statusNote).append('\n');
            sb.append("\nNOTE: Strictly read-only Mode 21 (ReadDataByLocalIdentifier) capture.\n");
            sb.append("ETACS coding blocks (21 B0 Variant / 21 B2 Custom) are excluded from live polling.\n");

            for (ModuleBlock m : modules) {
                sb.append("\n=== ").append(m.name).append(" (").append(m.txId).append(" -> ").append(m.rxId).append(") ===\n");
                sb.append("Status: ").append(m.status.name());
                if (!m.partNumber.isEmpty()) sb.append(" · Part ").append(m.partNumber);
                if (!m.softwareId.isEmpty()) sb.append(" · SW ").append(m.softwareId);
                sb.append('\n');
                if (!m.detail.isEmpty()) sb.append("Detail: ").append(m.detail).append('\n');
                if (m.pids.isEmpty()) {
                    if (m.responded() && m.status != ModuleStatus.SESSION_ERROR) {
                        sb.append("  (No Mode 21 live data blocks replied.)\n");
                    }
                } else {
                    for (LivePid p : m.pids) {
                        sb.append(String.format(Locale.ROOT, "  %s  %-30s (%2d B)  %s",
                                p.pidHex, p.label, p.byteCount(), p.rawHex));
                        if (p.stale) {
                            sb.append(String.format(Locale.ROOT, "   [STALE: %s · last good +%.1fs]",
                                    p.staleReason.isEmpty() ? "no reply" : p.staleReason,
                                    p.lastFreshElapsedMs / 1000.0));
                        }
                        if (!p.diffSummary.isEmpty()) {
                            sb.append("   | Δ ").append(p.diffSummary);
                        }
                        sb.append('\n');
                    }
                }
            }

            if (!toggles.isEmpty()) {
                sb.append("\n=== Live Switch / Bit Toggles (");
                if (totalObservedToggles > toggles.size()) {
                    sb.append("latest ").append(toggles.size()).append(" of ")
                      .append(totalObservedToggles).append(" observed");
                } else {
                    sb.append(toggles.size());
                }
                sb.append(") ===\n");
                for (ToggleEvent ev : toggles) {
                    sb.append(String.format(Locale.ROOT, "  +%6.1fs  %-10s %s  %s\n",
                            ev.elapsedMs / 1000.0, ev.moduleName, ev.pidHex, ev.summary));
                }
            }
            return sb.toString();
        }
    }

    static final int ETACS_VARIANT_PID = 0xB0;
    static final int ETACS_CUSTOM_PID = 0xB2;
    static final int MAX_TOGGLE_EVENTS = 200;
    static final int SILENT_STOP_CYCLES = 4;

    static final ModuleSpec ETACS_SPEC = new ModuleSpec(
            "ETACS", "620", "504", null, null, true, Collections.<PidSpec>emptyList());

    static final List<ModuleSpec> COMPANION_BODY_MODULES = Collections.unmodifiableList(Arrays.asList(
            new ModuleSpec("Combination Meter", "6A0", "514", "782", "783", false, Arrays.asList(
                    new PidSpec(0xA3, "Meter data block 21 A3"),
                    new PidSpec(0xAD, "Meter data block 21 AD"),
                    new PidSpec(0xAF, "Meter data block 21 AF"),
                    new PidSpec(0xBC, "Meter status block 21 BC")
            )),
            new ModuleSpec("A/C ECU", "688", "511", null, null, false, Arrays.asList(
                    new PidSpec(0x10, "A/C sensors block 21 10"),
                    new PidSpec(0x11, "A/C actuator block 21 11"),
                    new PidSpec(0x13, "A/C switch/clutch 21 13"),
                    new PidSpec(0x22, "A/C temp/sunload 21 22"),
                    new PidSpec(0x23, "A/C blower/mode 21 23"),
                    new PidSpec(0x70, "A/C status block 21 70")
            )),
            new ModuleSpec("TPMS", "600", "500", null, null, false, Arrays.asList(
                    new PidSpec(0x23, "TPMS wheel block 21 23"),
                    new PidSpec(0x24, "TPMS wheel block 21 24"),
                    new PidSpec(0x25, "TPMS wheel block 21 25"),
                    new PidSpec(0x26, "TPMS wheel block 21 26"),
                    new PidSpec(0x27, "TPMS status block 21 27")
            )),
            new ModuleSpec("ABS / ASC", "784", "785", null, null, false, Arrays.asList(
                    new PidSpec(0x01, "ABS wheel speeds 21 01"),
                    new PidSpec(0x54, "ABS / ASC switches 21 54")
            ))
    ));

    private final Etacs.Exchange link;
    private final Etacs.Exchange cleanupLink;
    private final Probe.Display display;
    private final Probe.Cancellation cancel;
    private final Etacs.Sleeper sleeper;
    private final VehicleCheck.MonotonicClock monoClock;
    private UpdateListener updateListener;

    EtacsLiveData(Etacs.Exchange link, Etacs.Exchange cleanupLink,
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

    Report run(ScanMode mode, String timestamp, String adapterInfo, String fallbackVin) throws IOException {
        ScanMode effective = mode == null ? ScanMode.BODY_STATUS_SNAPSHOT : mode;
        link.query("ATAL");
        if (effective == ScanMode.ETACS_LIVE_WATCH) {
            return runEtacsLiveWatch(timestamp, adapterInfo, fallbackVin);
        }
        return runBodyStatusSnapshot(timestamp, adapterInfo, fallbackVin);
    }

    private enum SessionState { OPENED_KWP, OPENED_UDS, NO_REPLY, DECLINED, UNCERTAIN }

    private static final class SessionResult {
        final SessionState state;
        final String detail;
        SessionResult(SessionState state, String detail) {
            this.state = state;
            this.detail = detail == null ? "" : detail;
        }
    }

    /**
     * Opens KWP2000 10 92 (requiring exact 50 92 echo), with optional UDS 10 03 fallback
     * (requiring exact 50 03 echo) ONLY on explicit non-pending NRC (#157, #174).
     * Never retransmits 10 92 / 10 03 after 7F 10 78 ResponsePending.
     */
    private SessionResult openModuleSession(String rxId, boolean allowUdsFallback) throws IOException {
        String kwpReply = queryIsoTp(link, rxId, "1092");
        if (kwpReply == null) {
            return new SessionResult(SessionState.NO_REPLY, "No reply on CAN (not fitted or asleep).");
        }
        if (kwpReply.startsWith("5092")) {
            return new SessionResult(SessionState.OPENED_KWP, "KWP2000");
        }
        if (IsoTp.isPending(kwpReply)) {
            return new SessionResult(SessionState.UNCERTAIN,
                    "Session 10 92 remained ResponsePending (7F 10 78); scan stopped safely.");
        }
        if (kwpReply.startsWith("50")) {
            return new SessionResult(SessionState.UNCERTAIN,
                    "Unexpected session echo (" + kwpReply + ") for 10 92; scan stopped safely.");
        }
        if (allowUdsFallback && kwpReply.startsWith("7F10")) {
            String udsReply = queryIsoTp(link, rxId, "1003");
            if (udsReply != null && udsReply.startsWith("5003")) {
                return new SessionResult(SessionState.OPENED_UDS, "UDS");
            }
            if (IsoTp.isPending(udsReply)) {
                return new SessionResult(SessionState.UNCERTAIN,
                        "UDS session 10 03 remained ResponsePending (7F 10 78); scan stopped safely.");
            }
            if (udsReply != null && udsReply.startsWith("50")) {
                return new SessionResult(SessionState.UNCERTAIN,
                        "Unexpected session echo (" + udsReply + ") for 10 03; scan stopped safely.");
            }
            return new SessionResult(SessionState.DECLINED,
                    "Module declined diagnostic session (10 92 -> " + kwpReply
                            + (udsReply != null ? ", 10 03 -> " + udsReply : "") + ").");
        }
        return new SessionResult(SessionState.DECLINED, "Module declined 10 92 (" + kwpReply + ").");
    }

    private Report runEtacsLiveWatch(String timestamp, String adapterInfo, String fallbackVin) throws IOException {
        String tx = ETACS_SPEC.txId;
        String rx = ETACS_SPEC.rxId;
        LinkedList<ToggleEvent> toggles = new LinkedList<>();
        int totalObservedToggles = 0;

        if (!configureChannel(tx, rx, true)) {
            ModuleBlock failed = new ModuleBlock("ETACS", tx, rx, ModuleStatus.SETUP_ERROR,
                    "", "", "Adapter rejected ETACS CAN setup (620 -> 504).", 0, Collections.<LivePid>emptyList());
            Report r = new Report(timestamp, adapterInfo, fallbackVin, ScanMode.ETACS_LIVE_WATCH,
                    0, 0, false, true, "ETACS CAN setup failed.", Collections.singletonList(failed), toggles, 0);
            emit(r);
            return r;
        }

        boolean openedKwp = false;
        String part = "";
        String sw = "";
        String vin = fallbackVin == null ? "" : fallbackVin;
        boolean interrupted = false;
        Report finalReport = null;
        Report lastEmittedReport = null;
        boolean userCancelled = false;
        boolean transportFailed = false;

        try {
            watchBody: {
            if (display != null) {
                display.update("ETACS Live Data (620 -> 504)\nOpening read-only diagnostic session (10 92)…");
            }
            SessionResult sr = openModuleSession(rx, false);
            if (sr.state != SessionState.OPENED_KWP) {
                ModuleStatus st = sr.state == SessionState.NO_REPLY
                        ? ModuleStatus.NO_REPLY : ModuleStatus.SESSION_ERROR;
                ModuleBlock errBlock = new ModuleBlock("ETACS", tx, rx, st,
                        "", "", sr.detail, 0, Collections.<LivePid>emptyList());
                finalReport = new Report(timestamp, adapterInfo, vin, ScanMode.ETACS_LIVE_WATCH,
                        0, 0, false, sr.state == SessionState.UNCERTAIN, sr.detail,
                        Collections.singletonList(errBlock), toggles, 0);
                break watchBody;
            }
            openedKwp = true;

            part = extractPart(queryIsoTp(link, rx, "1A87"));
            sw = extractSoftware(queryIsoTp(link, rx, "1A9C"));
            String liveVin = extractVin(queryIsoTp(link, rx, "1A90"));
            if (!liveVin.isEmpty()) vin = liveVin;

            Map<Integer, byte[]> baselineMap = new LinkedHashMap<>();
            Map<Integer, byte[]> prevMap = new LinkedHashMap<>();
            Map<Integer, Integer> toggleCounts = new LinkedHashMap<>();
            Map<Integer, Long> lastFreshElapsedMap = new LinkedHashMap<>();
            Map<Integer, LivePid> latestByPid = new LinkedHashMap<>();
            int probed = 0;

            for (int pid = 0x00; pid <= 0xFF; pid++) {
                if (cancel.cancelled()) {
                    interrupted = true;
                    break;
                }
                if (isEtacsCodingPid(pid)) continue;
                probed++;
                if (display != null && (pid % 16 == 0 || pid == 0xFF)) {
                    display.update("ETACS Live Data Discovery (620 -> 504)\n"
                            + String.format(Locale.ROOT, "Probing 21 %02X (%d / 254) · %d live PIDs found…",
                                    pid, probed, latestByPid.size()));
                }
                Mode21Reply reply = queryMode21Reply(rx, pid);
                if (reply.data != null) {
                    Integer key = Integer.valueOf(pid);
                    String label = describeEtacsPid(pid);
                    baselineMap.put(key, Arrays.copyOf(reply.data, reply.data.length));
                    prevMap.put(key, Arrays.copyOf(reply.data, reply.data.length));
                    toggleCounts.put(key, Integer.valueOf(0));
                    lastFreshElapsedMap.put(key, Long.valueOf(0L));
                    latestByPid.put(key, new LivePid(pid, label, reply.data, null, "", 0, false, "", 0L));
                }
            }

            if (interrupted || latestByPid.isEmpty()) {
                String detail = interrupted
                        ? "Discovery stopped after " + probed + " PIDs."
                        : "ETACS responded to 10 92, but no Mode 21 live data PIDs replied (21 B0/B2 coding skipped).";
                ModuleBlock block = new ModuleBlock("ETACS", tx, rx,
                        latestByPid.isEmpty() ? ModuleStatus.NO_DATA : ModuleStatus.OK,
                        part, sw, detail, probed, new ArrayList<>(latestByPid.values()));
                finalReport = new Report(timestamp, adapterInfo, vin, ScanMode.ETACS_LIVE_WATCH,
                        1, latestByPid.size(), false, interrupted, detail,
                        Collections.singletonList(block), toggles, totalObservedToggles);
                break watchBody;
            }

            link.query("ATST32");
            long startMono = monoClock.elapsedMs();
            int completedCycles = 1;
            int attemptedCycles = 1;
            int unusableCycles = 0;
            boolean stoppedMidCycle = false;
            ModuleBlock baseBlock = new ModuleBlock("ETACS", tx, rx, ModuleStatus.OK,
                    part, sw, "Baseline captured (" + latestByPid.size() + " live PIDs). Toggle a switch or open a door…",
                    probed, new ArrayList<>(latestByPid.values()));
            Report currentReport = new Report(timestamp, adapterInfo, vin, ScanMode.ETACS_LIVE_WATCH,
                    completedCycles, latestByPid.size(), true, false, baseBlock.detail,
                    Collections.singletonList(baseBlock), toggles, totalObservedToggles);
            lastEmittedReport = currentReport;
            emit(currentReport);

            String stopNote = "";
            while (!cancel.cancelled()) {
                attemptedCycles = completedCycles + 1;
                int freshThisCycle = 0;
                int refusedThisCycle = 0;
                int errorThisCycle = 0;
                String lastRefusalNrc = "";
                String lastErrorReason = "";
                boolean cycleCancelled = false;

                // Stage per-cycle updates so mid-cycle cancellation publishes a consistent last complete cycle (#179).
                Map<Integer, LivePid> stagedLatest = new LinkedHashMap<>();
                Map<Integer, byte[]> stagedPrev = new LinkedHashMap<>(prevMap);
                Map<Integer, Integer> stagedCounts = new LinkedHashMap<>(toggleCounts);
                Map<Integer, Long> stagedLastFresh = new LinkedHashMap<>(lastFreshElapsedMap);
                List<ToggleEvent> stagedToggles = new ArrayList<>();
                int stagedTotalToggles = totalObservedToggles;

                List<Integer> watchedKeys = new ArrayList<>(baselineMap.keySet());
                for (Integer key : watchedKeys) {
                    if (cancel.cancelled()) {
                        cycleCancelled = true;
                        break;
                    }
                    int pid = key.intValue();
                    long elapsed = Math.max(0L, monoClock.elapsedMs() - startMono);
                    Mode21Reply reply = queryMode21Reply(rx, pid);
                    byte[] baseBytes = baselineMap.get(key);
                    byte[] prevBytes = stagedPrev.get(key);
                    Integer countObj = stagedCounts.get(key);
                    int count = countObj == null ? 0 : countObj.intValue();

                    if (reply.data != null) {
                        freshThisCycle++;
                        stagedLastFresh.put(key, Long.valueOf(elapsed));
                        EnhancedEngineScan.ByteDiff stepDiff = EnhancedEngineScan.diffPayloads(prevBytes, reply.data);
                        if (stepDiff.hasChanges()) {
                            count++;
                            stagedCounts.put(key, Integer.valueOf(count));
                            stagedPrev.put(key, Arrays.copyOf(reply.data, reply.data.length));
                            String pidHex = String.format(Locale.ROOT, "21 %02X", pid);
                            if (!stepDiff.bitTransitions.isEmpty()) {
                                for (EnhancedEngineScan.BitTransition bt : stepDiff.bitTransitions) {
                                    stagedTotalToggles++;
                                    String desc;
                                    if (bt.byteIndex >= 0 && prevBytes != null
                                            && bt.byteIndex < prevBytes.length
                                            && bt.byteIndex < reply.data.length) {
                                        desc = String.format(Locale.ROOT, "B[%d] bit %d: %d→%d (%02X→%02X)",
                                                bt.byteIndex, bt.bitIndex, bt.oldBit, bt.newBit,
                                                prevBytes[bt.byteIndex] & 0xFF, reply.data[bt.byteIndex] & 0xFF);
                                    } else {
                                        desc = String.format(Locale.ROOT, "B[%d] bit %d: %d→%d",
                                                bt.byteIndex, bt.bitIndex, bt.oldBit, bt.newBit);
                                    }
                                    stagedToggles.add(new ToggleEvent(elapsed, "ETACS", pid, pidHex,
                                            bt.byteIndex, bt.bitIndex, bt.oldBit, bt.newBit, desc));
                                }
                            } else {
                                stagedTotalToggles++;
                                stagedToggles.add(new ToggleEvent(elapsed, "ETACS", pid, pidHex,
                                        stepDiff.changedIndices[0], -1, 0, 0, stepDiff.summary));
                            }
                        }

                        EnhancedEngineScan.ByteDiff baseDiff = EnhancedEngineScan.diffPayloads(baseBytes, reply.data);
                        stagedLatest.put(key, new LivePid(pid, describeEtacsPid(pid), reply.data,
                                baseDiff.changedIndices, baseDiff.summary, count, false, "", elapsed));
                    } else {
                        if (reply.refused) {
                            refusedThisCycle++;
                            lastRefusalNrc = reply.nrcHex;
                        } else if (!"NO DATA".equals(reply.failReason)) {
                            errorThisCycle++;
                            lastErrorReason = reply.failReason;
                        }
                        Long lastFreshObj = stagedLastFresh.get(key);
                        long lastFreshMs = lastFreshObj == null ? 0L : lastFreshObj.longValue();
                        EnhancedEngineScan.ByteDiff baseDiff = EnhancedEngineScan.diffPayloads(baseBytes, prevBytes);
                        stagedLatest.put(key, new LivePid(pid, describeEtacsPid(pid), prevBytes,
                                baseDiff.changedIndices, baseDiff.summary, count, true, reply.failReason, lastFreshMs));
                    }
                }
                if (cycleCancelled || cancel.cancelled()) {
                    stoppedMidCycle = (stagedLatest.size() > 0 && stagedLatest.size() < watchedKeys.size());
                    if (!stoppedMidCycle && stagedLatest.size() == watchedKeys.size()) {
                        completedCycles = attemptedCycles;
                        latestByPid.clear();
                        latestByPid.putAll(stagedLatest);
                        prevMap.clear();
                        prevMap.putAll(stagedPrev);
                        toggleCounts.clear();
                        toggleCounts.putAll(stagedCounts);
                        lastFreshElapsedMap.clear();
                        lastFreshElapsedMap.putAll(stagedLastFresh);
                        for (ToggleEvent te : stagedToggles) {
                            if (toggles.size() >= MAX_TOGGLE_EVENTS) toggles.removeFirst();
                            toggles.addLast(te);
                        }
                        totalObservedToggles = stagedTotalToggles;
                    }
                    break;
                }

                // Commit complete cycle atomically
                completedCycles = attemptedCycles;
                latestByPid.clear();
                latestByPid.putAll(stagedLatest);
                prevMap.clear();
                prevMap.putAll(stagedPrev);
                toggleCounts.clear();
                toggleCounts.putAll(stagedCounts);
                lastFreshElapsedMap.clear();
                lastFreshElapsedMap.putAll(stagedLastFresh);
                for (ToggleEvent te : stagedToggles) {
                    if (toggles.size() >= MAX_TOGGLE_EVENTS) toggles.removeFirst();
                    toggles.addLast(te);
                }
                totalObservedToggles = stagedTotalToggles;

                if (freshThisCycle == 0) {
                    unusableCycles++;
                    String warnNote;
                    if (refusedThisCycle > 0) {
                        warnNote = "ETACS refused live reads (NRC 0x" + lastRefusalNrc + ", " + unusableCycles
                                + "/" + SILENT_STOP_CYCLES + " cycles) — last good values marked STALE.";
                    } else if (errorThisCycle > 0) {
                        warnNote = "ETACS returned unusable replies (" + lastErrorReason + ", " + unusableCycles
                                + "/" + SILENT_STOP_CYCLES + " cycles) — last good values marked STALE.";
                    } else {
                        warnNote = "ETACS silent (" + unusableCycles + "/" + SILENT_STOP_CYCLES
                                + " cycles) — last good values marked STALE.";
                    }
                    ModuleBlock staleBlock = new ModuleBlock("ETACS", tx, rx, ModuleStatus.NO_DATA,
                            part, sw, warnNote, probed, new ArrayList<>(latestByPid.values()));
                    currentReport = new Report(timestamp, adapterInfo, vin, ScanMode.ETACS_LIVE_WATCH,
                            completedCycles, 0, true, false, warnNote,
                            Collections.singletonList(staleBlock), toggles, totalObservedToggles);
                    lastEmittedReport = currentReport;
                    emit(currentReport);
                    if (unusableCycles >= SILENT_STOP_CYCLES) {
                        if (refusedThisCycle > 0) {
                            stopNote = "Stopped: ETACS refused live reads (NRC 0x" + lastRefusalNrc + " across "
                                    + unusableCycles + " consecutive cycles). Last good values preserved as STALE.";
                        } else if (errorThisCycle > 0) {
                            stopNote = "Stopped: ETACS returned unusable replies (" + lastErrorReason + " across "
                                    + unusableCycles + " consecutive cycles). Last good values preserved as STALE.";
                        } else {
                            stopNote = "Stopped: ETACS stopped answering (" + unusableCycles
                                    + " consecutive silent cycles). Last good values preserved as STALE.";
                        }
                        break;
                    }
                } else {
                    unusableCycles = 0;
                    String liveNote = freshThisCycle < latestByPid.size()
                            ? ("Monitoring ETACS (" + freshThisCycle + "/" + latestByPid.size() + " fresh · "
                                + (latestByPid.size() - freshThisCycle) + " stale).")
                            : ("Monitoring " + latestByPid.size() + " live ETACS PIDs (tap Stop to freeze & export).");
                    ModuleBlock liveBlock = new ModuleBlock("ETACS", tx, rx, ModuleStatus.OK,
                            part, sw, liveNote, probed, new ArrayList<>(latestByPid.values()));
                    currentReport = new Report(timestamp, adapterInfo, vin, ScanMode.ETACS_LIVE_WATCH,
                            completedCycles, freshThisCycle, true, false, liveNote,
                            Collections.singletonList(liveBlock), toggles, totalObservedToggles);
                    lastEmittedReport = currentReport;
                    emit(currentReport);
                }

                try {
                    sleeper.pause(200L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }

            if (stopNote.isEmpty()) {
                if (stoppedMidCycle) {
                    stopNote = "Live monitor stopped after " + completedCycles + " completed cycle"
                            + (completedCycles == 1 ? "" : "s") + " (partial cycle " + attemptedCycles
                            + " discarded; " + totalObservedToggles + " toggles).";
                } else {
                    stopNote = "Live monitor stopped after " + completedCycles + " cycle"
                            + (completedCycles == 1 ? "" : "s") + " (" + totalObservedToggles + " toggles).";
                }
            }
            List<LivePid> finalPids = new ArrayList<>(latestByPid.values());
            int finalFresh = 0;
            for (LivePid p : finalPids) if (!p.stale) finalFresh++;
            ModuleBlock finalBlock = new ModuleBlock("ETACS", tx, rx,
                    finalFresh > 0 ? ModuleStatus.OK : ModuleStatus.NO_DATA,
                    part, sw, stopNote, probed, finalPids);
            finalReport = new Report(timestamp, adapterInfo, vin, ScanMode.ETACS_LIVE_WATCH,
                    completedCycles, finalFresh, false, stoppedMidCycle, stopNote,
                    Collections.singletonList(finalBlock), toggles, totalObservedToggles);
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
            if (openedKwp) {
                closedOk = closeSessionQuietly(rx, "1081");
            }
            if (finalReport != null) {
                if (!closedOk) {
                    String note = finalReport.statusNote.isEmpty()
                            ? "ETACS session close (10 81) unconfirmed."
                            : finalReport.statusNote + " ETACS session close (10 81) unconfirmed.";
                    finalReport = finalReport.stopped(note);
                }
                emit(finalReport);
            } else if (!closedOk || lastEmittedReport != null) {
                // #232, #246: Distinguish cooperative Stop from transport failures and mark interrupted=true on errors.
                boolean cooperativeStop = userCancelled || (cancel.cancelled() && !transportFailed);
                String baseNote;
                boolean markInterrupted;
                if (cooperativeStop) {
                    int cycles = lastEmittedReport != null ? lastEmittedReport.cycleCount : 0;
                    baseNote = "Live monitor stopped after " + cycles + " cycle" + (cycles == 1 ? "" : "s") + ".";
                    markInterrupted = false;
                } else {
                    baseNote = "Interrupted by transport error.";
                    markInterrupted = true;
                }
                String errNote = !closedOk
                        ? baseNote + " ETACS session close (10 81) unconfirmed."
                        : baseNote;
                if (lastEmittedReport != null) {
                    emit(lastEmittedReport.stopped(errNote, markInterrupted));
                } else {
                    ModuleBlock errBlock = new ModuleBlock("ETACS", tx, rx, ModuleStatus.NO_DATA,
                            part, sw, errNote, 0, Collections.<LivePid>emptyList());
                    emit(new Report(timestamp, adapterInfo, vin, ScanMode.ETACS_LIVE_WATCH,
                            0, 0, false, markInterrupted || !closedOk, errNote,
                            Collections.singletonList(errBlock), toggles, totalObservedToggles));
                }
            }
        }
        return finalReport;
    }

    private Report runBodyStatusSnapshot(String timestamp, String adapterInfo, String fallbackVin) throws IOException {
        List<ModuleSpec> allSpecs = new ArrayList<>();
        allSpecs.add(ETACS_SPEC);
        allSpecs.addAll(COMPANION_BODY_MODULES);

        List<ModuleBlock> results = new ArrayList<>();
        String vin = fallbackVin == null ? "" : fallbackVin;
        boolean interrupted = false;
        String stopReason = "";

        for (int i = 0; i < allSpecs.size(); i++) {
            if (cancel.cancelled()) {
                interrupted = true;
                stopReason = "Snapshot stopped early by user.";
                break;
            }
            ModuleSpec spec = allSpecs.get(i);
            if (display != null) {
                display.update("Body Status Snapshot (" + (i + 1) + " / " + allSpecs.size() + ")\n"
                        + "Scanning " + spec.name + " (" + spec.txId + " -> " + spec.rxId + ")…");
            }
            ModuleBlockHolder holder = scanModuleSnapshot(spec, i + 1, allSpecs.size());
            results.add(holder.block);
            if (!holder.vin.isEmpty()) vin = holder.vin;
            if (holder.transportLost) {
                // #173: Lost adapter prompt during session close — preserve prior results and send zero further commands.
                interrupted = true;
                stopReason = "Snapshot stopped: adapter prompt lost during " + spec.name
                        + " session close. Prior results preserved.";
                break;
            }
            if (holder.cancelledInModule) {
                // #179: Propagate cancellation even when it happened inside the final module.
                interrupted = true;
                stopReason = "Snapshot stopped early by user.";
                break;
            }
        }

        String note = interrupted
                ? (stopReason.isEmpty() ? "Snapshot stopped early by user." : stopReason)
                : "Read-only snapshot complete.";
        Report report = new Report(timestamp, adapterInfo, vin, ScanMode.BODY_STATUS_SNAPSHOT,
                1, -1, false, interrupted, note, results, Collections.<ToggleEvent>emptyList(), 0);
        emit(report);
        return report;
    }

    private static final class ModuleBlockHolder {
        final ModuleBlock block;
        final String vin;
        final boolean transportLost;
        final boolean cancelledInModule;
        ModuleBlockHolder(ModuleBlock block, String vin, boolean transportLost, boolean cancelledInModule) {
            this.block = block;
            this.vin = vin == null ? "" : vin;
            this.transportLost = transportLost;
            this.cancelledInModule = cancelledInModule;
        }
    }

    private ModuleBlockHolder scanModuleSnapshot(ModuleSpec spec, int stepIdx, int totalSteps) throws IOException {
        String activeTx = spec.txId;
        String activeRx = spec.rxId;
        if (!configureChannel(activeTx, activeRx, true)) {
            return new ModuleBlockHolder(new ModuleBlock(spec.name, activeTx, activeRx,
                    ModuleStatus.SETUP_ERROR, "", "", "Adapter rejected CAN setup.", 0, Collections.<LivePid>emptyList()),
                    "", false, false);
        }

        SessionResult sr = openModuleSession(activeRx, spec != ETACS_SPEC);
        if (sr.state == SessionState.NO_REPLY && spec.altTxId != null && spec.altRxId != null) {
            activeTx = spec.altTxId;
            activeRx = spec.altRxId;
            if (!configureChannel(activeTx, activeRx, true)) {
                return new ModuleBlockHolder(new ModuleBlock(spec.name, activeTx, activeRx,
                        ModuleStatus.SETUP_ERROR, "", "", "Adapter rejected alternate CAN setup.", 0, Collections.<LivePid>emptyList()),
                        "", false, false);
            }
            sr = openModuleSession(activeRx, true);
        }

        if (sr.state == SessionState.NO_REPLY) {
            return new ModuleBlockHolder(new ModuleBlock(spec.name, spec.txId, spec.rxId,
                    ModuleStatus.NO_REPLY, "", "", sr.detail, 0, Collections.<LivePid>emptyList()),
                    "", false, false);
        }
        if (sr.state == SessionState.DECLINED || sr.state == SessionState.UNCERTAIN) {
            return new ModuleBlockHolder(new ModuleBlock(spec.name, activeTx, activeRx,
                    ModuleStatus.SESSION_ERROR, "", "", sr.detail, 0, Collections.<LivePid>emptyList()),
                    "", false, false);
        }

        boolean openedKwp = (sr.state == SessionState.OPENED_KWP);
        boolean openedUds = (sr.state == SessionState.OPENED_UDS);
        String part = "";
        String sw = "";
        String vin = "";
        List<LivePid> pids = new ArrayList<>();
        int probed = 0;
        boolean closeConfirmed = true;
        boolean closeTransportLost = false;
        boolean cancelledInModule = false;
        IOException bodyEx = null;

        try {
            part = extractPart(queryIsoTp(link, activeRx, openedUds ? "22F187" : "1A87"));
            if (part.isEmpty()) {
                part = extractPart(queryIsoTp(link, activeRx, openedUds ? "1A87" : "22F187"));
            }
            if (spec == ETACS_SPEC) {
                sw = extractSoftware(queryIsoTp(link, activeRx, "1A9C"));
                vin = extractVin(queryIsoTp(link, activeRx, "1A90"));
            }

            if (spec.fullSweep) {
                for (int pid = 0x00; pid <= 0xFF; pid++) {
                    if (cancel.cancelled()) {
                        cancelledInModule = true;
                        break;
                    }
                    if (spec == ETACS_SPEC && isEtacsCodingPid(pid)) continue;
                    probed++;
                    if (display != null && (pid % 16 == 0 || pid == 0xFF)) {
                        display.update("Body Status Snapshot (" + stepIdx + " / " + totalSteps + ")\n"
                                + String.format(Locale.ROOT, "Probing %s 21 %02X (%d / 254) · %d blocks found…",
                                        spec.name, pid, probed, pids.size()));
                    }
                    Mode21Reply reply = queryMode21Reply(activeRx, pid);
                    if (reply.data != null) {
                        pids.add(new LivePid(pid, describeEtacsPid(pid), reply.data, null, "", 0));
                    }
                }
            } else {
                link.query("ATST32");
                for (PidSpec ps : spec.pids) {
                    if (cancel.cancelled()) {
                        cancelledInModule = true;
                        break;
                    }
                    probed++;
                    Mode21Reply reply = queryMode21Reply(activeRx, ps.pid);
                    if (reply.data != null) {
                        pids.add(new LivePid(ps.pid, ps.label, reply.data, null, "", 0));
                    }
                }
            }
        } catch (IOException ex) {
            bodyEx = ex;
            throw ex;
        } finally {
            String closeCmd = openedKwp ? "1081" : (openedUds ? "1001" : null);
            if (closeCmd != null) {
                if (bodyEx == null) {
                    // #173: Distinguish a valid prompt with unexpected/NRC reply from a lost transport prompt!
                    try {
                        closeConfirmed = closeSessionStrict(activeRx, closeCmd);
                    } catch (IOException closeEx) {
                        closeConfirmed = false;
                        closeTransportLost = true;
                    }
                } else if (bodyEx instanceof java.io.InterruptedIOException) {
                    closeConfirmed = closeSessionQuietly(activeRx, closeCmd);
                }
            }
        }

        ModuleStatus st = pids.isEmpty() ? ModuleStatus.NO_DATA : ModuleStatus.OK;
        String proto = openedUds ? "UDS" : "KWP2000";
        int planned = spec.fullSweep ? (spec == ETACS_SPEC ? 254 : 256) : spec.pids.size();
        String coverageSuffix = cancelledInModule
                ? (" (stopped early after " + probed + "/" + planned + ")") : "";
        String closeSuffix = closeTransportLost
                ? " (session close failed: transport lost)"
                : (closeConfirmed ? "" : " (session close unconfirmed)");
        String detail = proto + " · " + pids.size() + " / " + probed + " Mode 21 blocks replied"
                + coverageSuffix + closeSuffix;
        return new ModuleBlockHolder(new ModuleBlock(spec.name, activeTx, activeRx, st,
                part, sw, detail, probed, pids), vin, closeTransportLost, cancelledInModule);
    }

    private boolean configureChannel(String txId, String rxId, boolean fastTimeout) throws IOException {
        String[] cmds = {
                "ATSH" + txId,
                "ATCRA" + rxId,
                "ATCFC1",
                "ATFCSH" + txId,
                "ATFCSD30000A",
                "ATFCSM1",
                fastTimeout ? "ATST19" : "ATST32"
        };
        for (String cmd : cmds) {
            if (!"OK".equals(link.query(cmd))) {
                return false;
            }
        }
        return true;
    }

    private static final class Mode21Reply {
        final byte[] data;
        final String failReason;
        final boolean refused;
        final String nrcHex;
        Mode21Reply(byte[] data, String failReason, boolean refused, String nrcHex) {
            this.data = data;
            this.failReason = failReason == null ? "" : failReason;
            this.refused = refused;
            this.nrcHex = nrcHex == null ? "" : nrcHex;
        }
    }

    private Mode21Reply queryMode21Reply(String rxId, int pid) throws IOException {
        String cmd = String.format(Locale.ROOT, "21%02X", pid & 0xFF);
        String payload = queryIsoTp(link, rxId, cmd);
        if (payload == null || payload.isEmpty()) {
            return new Mode21Reply(null, "NO DATA", false, "");
        }
        String prefix = String.format(Locale.ROOT, "61%02X", pid & 0xFF);
        if (payload.startsWith(prefix)) {
            String bodyHex = payload.substring(4);
            byte[] data = EnhancedEngineScan.hexToBytes(bodyHex);
            if (data != null && data.length > 0) return new Mode21Reply(data, "", false, "");
            return new Mode21Reply(null, bodyHex.isEmpty() ? "empty data body" : "malformed payload", false, "");
        }
        if (payload.startsWith("7F21") && payload.length() >= 6) {
            String nrc = payload.substring(4, 6);
            return new Mode21Reply(null, "NRC 0x" + nrc, true, nrc);
        }
        return new Mode21Reply(null, "unexpected reply", false, "");
    }

    private String queryIsoTp(Etacs.Exchange ex, String rxId, String cmd) throws IOException {
        String raw = ex.query(cmd);
        if (raw == null || raw.isEmpty()) return null;
        return IsoTp.assembleOrRaw(raw, rxId, cmd);
    }

    private boolean closeSessionStrict(String rxId, String closeCmd) throws IOException {
        String reply = queryIsoTp(cleanupLink, rxId, closeCmd);
        String expectedSub = closeCmd.length() >= 4 ? closeCmd.substring(2, 4) : "";
        return reply != null && reply.startsWith("50" + expectedSub);
    }

    private boolean closeSessionQuietly(String rxId, String closeCmd) {
        try {
            return closeSessionStrict(rxId, closeCmd);
        } catch (IOException | SecurityException ignored) {
            return false;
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

    static boolean isEtacsCodingPid(int pid) {
        int p = pid & 0xFF;
        return p == ETACS_VARIANT_PID || p == ETACS_CUSTOM_PID;
    }

    static String describeEtacsPid(int pid) {
        int p = pid & 0xFF;
        return String.format(Locale.ROOT, "ETACS Data Block 21 %02X", p);
    }

    private static String extractPart(String payload) {
        if (payload == null) return "";
        // #231: Share MultiEcuScan tail-20 parsing so shorter 16-byte companion 5A87 records are not truncated.
        String shared = MultiEcuScan.extractPartNumber(payload);
        if (!shared.isEmpty()) return shared;
        if (payload.startsWith("62F187") && payload.length() > 6) {
            return hexToPrintableAscii(payload.substring(6));
        }
        if (payload.startsWith("5A87") && payload.length() >= 24) {
            return hexToPrintableAscii(payload.substring(payload.length() - 20));
        }
        return "";
    }

    private static String extractSoftware(String payload) {
        if (payload == null) return "";
        if (payload.startsWith("5A9C") && payload.length() >= 22) {
            String ascii = hexToPrintableAscii(payload.substring(22));
            if (!ascii.isEmpty()) return ascii;
        }
        return "";
    }

    private static String extractVin(String payload) {
        if (payload == null || !payload.startsWith("5A90") || payload.length() < 38) return "";
        String ascii = hexToPrintableAscii(payload.substring(4));
        return ascii.length() == 17 ? ascii : "";
    }

    private static String hexToPrintableAscii(String hex) {
        if (hex == null || hex.length() < 2) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 1 < hex.length(); i += 2) {
            int hi = Character.digit(hex.charAt(i), 16);
            int lo = Character.digit(hex.charAt(i + 1), 16);
            if (hi < 0 || lo < 0) continue;
            int ch = (hi << 4) | lo;
            if (ch == 0) break; // #231: stop at NUL terminator
            if (ch >= 0x20 && ch <= 0x7E) sb.append((char) ch);
        }
        return sb.toString().trim();
    }
}
