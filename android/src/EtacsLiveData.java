package app.asx.adaptercheck;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Strictly read-only ETACS (620 -> 504) M.U.T.-III Mode 21 Live Data List monitor
 * and Companion Body Modules (Combination Meter, A/C, TPMS, ABS/ASC) read-only snapshot.
 *
 * Safety & honesty discipline:
 * - Strictly read-only: only KWP2000/UDS session open/close (10 92/10 81, 10 03/10 01),
 *   identification (1A 87/9C/90, 22 F1 87), and ReadDataByLocalIdentifier (21 xx).
 * - Never sends write (3B/2E), actuator/IO control (30/31), or SecurityAccess (27) commands.
 * - Explicitly skips ETACS coding tables (21 B0 Variant, 21 B2 Custom) during live polling.
 * - Reports raw bytes and real-time byte/bit transitions verbatim (VIN always masked).
 */
final class EtacsLiveData {
    enum ScanMode {
        ETACS_LIVE_WATCH("ETACS Live Switch & Input Monitor"),
        BODY_STATUS_SNAPSHOT("ETACS & Companion Body Modules Snapshot");

        final String title;
        ScanMode(String title) { this.title = title; }
    }

    enum ModuleStatus { OK, NO_DATA, NO_REPLY, SETUP_ERROR }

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

        LivePid(int pid, String label, byte[] rawBytes, int[] changedBytes, String diffSummary, int toggleCount) {
            this.pid = pid & 0xFF;
            this.pidHex = String.format(Locale.ROOT, "21 %02X", this.pid);
            this.label = label == null ? ("Local ID " + this.pidHex) : label;
            this.rawBytes = rawBytes == null ? new byte[0] : Arrays.copyOf(rawBytes, rawBytes.length);
            this.rawHex = EnhancedEngineScan.formatSpacedHex(this.rawBytes);
            this.changedBytes = changedBytes == null ? new int[0] : Arrays.copyOf(changedBytes, changedBytes.length);
            this.diffSummary = diffSummary == null ? "" : diffSummary;
            this.toggleCount = Math.max(0, toggleCount);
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
            return status == ModuleStatus.OK || status == ModuleStatus.NO_DATA;
        }
    }

    static final class Report {
        final String timestamp;
        final String adapterInfo;
        final String maskedVin;
        final ScanMode mode;
        final int cycleCount;
        final boolean liveActive;
        final boolean interrupted;
        final String statusNote;
        final List<ModuleBlock> modules;
        final List<ToggleEvent> toggles;
        final String text;

        Report(String timestamp, String adapterInfo, String maskedVin, ScanMode mode,
               int cycleCount, boolean liveActive, boolean interrupted, String statusNote,
               List<ModuleBlock> modules, List<ToggleEvent> toggles) {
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
            this.text = formatTextReport();
        }

        Report stopped() {
            if (!liveActive) return this;
            return new Report(timestamp, adapterInfo, maskedVin, mode, cycleCount,
                    false, interrupted, "Live monitor stopped (" + cycleCount + " cycles).", modules, toggles);
        }

        int totalRespondingPids() {
            int n = 0;
            for (ModuleBlock m : modules) n += m.pids.size();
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
                sb.append(totalRespondingPids()).append(" ETACS Mode 21 live PIDs");
                sb.append(" · ").append(cycleCount).append(cycleCount == 1 ? " cycle" : " cycles");
                if (!toggles.isEmpty()) {
                    sb.append(" · ").append(toggles.size()).append(toggles.size() == 1 ? " toggle" : " toggles");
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
                    if (m.responded()) sb.append("  (No Mode 21 live data blocks replied.)\n");
                } else {
                    for (LivePid p : m.pids) {
                        sb.append(String.format(Locale.ROOT, "  %s  %-30s (%2d B)  %s",
                                p.pidHex, p.label, p.byteCount(), p.rawHex));
                        if (!p.diffSummary.isEmpty()) {
                            sb.append("   | Δ ").append(p.diffSummary);
                        }
                        sb.append('\n');
                    }
                }
            }

            if (!toggles.isEmpty()) {
                sb.append("\n=== Live Switch / Bit Toggles (").append(toggles.size()).append(") ===\n");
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

    static final ModuleSpec ETACS_SPEC = new ModuleSpec(
            "ETACS", "620", "504", null, null, true, Collections.<PidSpec>emptyList());

    /**
     * Read-only Companion Body Modules for Mitsubishi ASX / GS-platform CAN (500 kbit/s).
     */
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

    private Report runEtacsLiveWatch(String timestamp, String adapterInfo, String fallbackVin) throws IOException {
        String tx = ETACS_SPEC.txId;
        String rx = ETACS_SPEC.rxId;
        List<ToggleEvent> toggles = new ArrayList<>();

        if (!configureChannel(tx, rx, true)) {
            ModuleBlock failed = new ModuleBlock("ETACS", tx, rx, ModuleStatus.SETUP_ERROR,
                    "", "", "Adapter rejected ETACS CAN setup (620 -> 504).", 0, Collections.<LivePid>emptyList());
            Report r = new Report(timestamp, adapterInfo, fallbackVin, ScanMode.ETACS_LIVE_WATCH,
                    0, false, true, "ETACS CAN setup failed.", Collections.singletonList(failed), toggles);
            emit(r);
            return r;
        }

        boolean openedKwp = false;
        String part = "";
        String sw = "";
        String vin = fallbackVin == null ? "" : fallbackVin;
        boolean interrupted = false;

        try {
            if (display != null) {
                display.update("ETACS Live Data (620 -> 504)\nOpening read-only diagnostic session (10 92)…");
            }
            String sess = queryIsoTp(link, rx, "1092");
            if (sess == null || !sess.startsWith("50")) {
                ModuleBlock noReply = new ModuleBlock("ETACS", tx, rx,
                        sess == null ? ModuleStatus.NO_REPLY : ModuleStatus.NO_DATA,
                        "", "", sess == null ? "No reply from ETACS on 620 -> 504." : "ETACS declined 10 92 (" + sess + ").",
                        0, Collections.<LivePid>emptyList());
                Report r = new Report(timestamp, adapterInfo, vin, ScanMode.ETACS_LIVE_WATCH,
                        0, false, false, noReply.detail, Collections.singletonList(noReply), toggles);
                emit(r);
                return r;
            }
            openedKwp = true;

            part = extractPart(queryIsoTp(link, rx, "1A87"));
            sw = extractSoftware(queryIsoTp(link, rx, "1A9C"));
            String liveVin = extractVin(queryIsoTp(link, rx, "1A90"));
            if (!liveVin.isEmpty()) vin = liveVin;

            // Discover read-only ETACS Mode 21 live data blocks (skipping coding tables 21 B0 / 21 B2).
            Map<Integer, byte[]> baselineMap = new LinkedHashMap<>();
            Map<Integer, byte[]> prevMap = new LinkedHashMap<>();
            Map<Integer, Integer> toggleCounts = new LinkedHashMap<>();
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
                byte[] data = queryMode21Data(rx, pid);
                if (data != null) {
                    Integer key = Integer.valueOf(pid);
                    String label = describeEtacsPid(pid);
                    baselineMap.put(key, Arrays.copyOf(data, data.length));
                    prevMap.put(key, Arrays.copyOf(data, data.length));
                    toggleCounts.put(key, Integer.valueOf(0));
                    latestByPid.put(key, new LivePid(pid, label, data, null, "", 0));
                }
            }

            if (interrupted || latestByPid.isEmpty()) {
                String detail = interrupted
                        ? "Discovery stopped after " + probed + " PIDs."
                        : "ETACS responded to 10 92, but no Mode 21 live data PIDs replied (21 B0/B2 coding skipped).";
                ModuleBlock block = new ModuleBlock("ETACS", tx, rx,
                        latestByPid.isEmpty() ? ModuleStatus.NO_DATA : ModuleStatus.OK,
                        part, sw, detail, probed, new ArrayList<>(latestByPid.values()));
                Report r = new Report(timestamp, adapterInfo, vin, ScanMode.ETACS_LIVE_WATCH,
                        1, false, interrupted, detail, Collections.singletonList(block), toggles);
                emit(r);
                return r;
            }

            // Enter live toggle monitoring loop on discovered ETACS live PIDs.
            link.query("ATST32");
            long startMono = monoClock.elapsedMs();
            int cycle = 1;
            ModuleBlock baseBlock = new ModuleBlock("ETACS", tx, rx, ModuleStatus.OK,
                    part, sw, "Baseline captured (" + latestByPid.size() + " live PIDs). Toggle a switch or open a door…",
                    probed, new ArrayList<>(latestByPid.values()));
            Report currentReport = new Report(timestamp, adapterInfo, vin, ScanMode.ETACS_LIVE_WATCH,
                    cycle, true, false, baseBlock.detail, Collections.singletonList(baseBlock), toggles);
            emit(currentReport);

            while (!cancel.cancelled()) {
                cycle++;
                for (Integer key : new ArrayList<>(baselineMap.keySet())) {
                    if (cancel.cancelled()) break;
                    int pid = key.intValue();
                    byte[] data = queryMode21Data(rx, pid);
                    if (data == null) continue;
                    byte[] baseBytes = baselineMap.get(key);
                    byte[] prevBytes = prevMap.get(key);
                    Integer countObj = toggleCounts.get(key);
                    int count = countObj == null ? 0 : countObj.intValue();

                    EnhancedEngineScan.ByteDiff stepDiff = EnhancedEngineScan.diffPayloads(prevBytes, data);
                    if (stepDiff.hasChanges()) {
                        count++;
                        toggleCounts.put(key, Integer.valueOf(count));
                        prevMap.put(key, Arrays.copyOf(data, data.length));
                        long elapsed = Math.max(0L, monoClock.elapsedMs() - startMono);
                        String pidHex = String.format(Locale.ROOT, "21 %02X", pid);
                        if (!stepDiff.bitTransitions.isEmpty()) {
                            for (EnhancedEngineScan.BitTransition bt : stepDiff.bitTransitions) {
                                if (toggles.size() >= MAX_TOGGLE_EVENTS) break;
                                String desc = String.format(Locale.ROOT, "B[%d] bit %d: %d→%d (%s)",
                                        bt.byteIndex, bt.bitIndex, bt.oldBit, bt.newBit, stepDiff.summary);
                                toggles.add(new ToggleEvent(elapsed, "ETACS", pid, pidHex,
                                        bt.byteIndex, bt.bitIndex, bt.oldBit, bt.newBit, desc));
                            }
                        } else if (toggles.size() < MAX_TOGGLE_EVENTS) {
                            toggles.add(new ToggleEvent(elapsed, "ETACS", pid, pidHex,
                                    stepDiff.changedIndices[0], -1, 0, 0, stepDiff.summary));
                        }
                    }

                    EnhancedEngineScan.ByteDiff baseDiff = EnhancedEngineScan.diffPayloads(baseBytes, data);
                    latestByPid.put(key, new LivePid(pid, describeEtacsPid(pid), data,
                            baseDiff.changedIndices, baseDiff.summary, count));
                }
                if (cancel.cancelled()) break;

                ModuleBlock liveBlock = new ModuleBlock("ETACS", tx, rx, ModuleStatus.OK,
                        part, sw, "Monitoring " + latestByPid.size() + " live ETACS PIDs (tap Stop to freeze & export).",
                        probed, new ArrayList<>(latestByPid.values()));
                currentReport = new Report(timestamp, adapterInfo, vin, ScanMode.ETACS_LIVE_WATCH,
                        cycle, true, false, liveBlock.detail, Collections.singletonList(liveBlock), toggles);
                emit(currentReport);

                try {
                    sleeper.pause(200L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }

            ModuleBlock finalBlock = new ModuleBlock("ETACS", tx, rx, ModuleStatus.OK,
                    part, sw, "Live monitor stopped after " + cycle + " cycles (" + toggles.size() + " toggles).",
                    probed, new ArrayList<>(latestByPid.values()));
            Report finalReport = new Report(timestamp, adapterInfo, vin, ScanMode.ETACS_LIVE_WATCH,
                    cycle, false, false, finalBlock.detail, Collections.singletonList(finalBlock), toggles);
            emit(finalReport);
            return finalReport;
        } finally {
            if (openedKwp) {
                closeSessionQuietly("1081");
            }
        }
    }

    private Report runBodyStatusSnapshot(String timestamp, String adapterInfo, String fallbackVin) throws IOException {
        List<ModuleSpec> allSpecs = new ArrayList<>();
        allSpecs.add(ETACS_SPEC);
        allSpecs.addAll(COMPANION_BODY_MODULES);

        List<ModuleBlock> results = new ArrayList<>();
        String vin = fallbackVin == null ? "" : fallbackVin;
        boolean interrupted = false;

        for (int i = 0; i < allSpecs.size(); i++) {
            if (cancel.cancelled()) {
                interrupted = true;
                break;
            }
            ModuleSpec spec = allSpecs.get(i);
            if (display != null) {
                display.update("Body Status Snapshot (" + (i + 1) + " / " + allSpecs.size() + ")\n"
                        + "Scanning " + spec.name + " (" + spec.txId + " -> " + spec.rxId + ")…");
            }
            ModuleBlockHolder holder = scanModuleSnapshot(spec);
            results.add(holder.block);
            if (!holder.vin.isEmpty()) vin = holder.vin;
        }

        String note = interrupted ? "Snapshot stopped early by user." : "Read-only snapshot complete.";
        Report report = new Report(timestamp, adapterInfo, vin, ScanMode.BODY_STATUS_SNAPSHOT,
                1, false, interrupted, note, results, Collections.<ToggleEvent>emptyList());
        emit(report);
        return report;
    }

    private static final class ModuleBlockHolder {
        final ModuleBlock block;
        final String vin;
        ModuleBlockHolder(ModuleBlock block, String vin) {
            this.block = block;
            this.vin = vin == null ? "" : vin;
        }
    }

    private ModuleBlockHolder scanModuleSnapshot(ModuleSpec spec) throws IOException {
        String activeTx = spec.txId;
        String activeRx = spec.rxId;
        if (!configureChannel(activeTx, activeRx, true)) {
            return new ModuleBlockHolder(new ModuleBlock(spec.name, activeTx, activeRx,
                    ModuleStatus.SETUP_ERROR, "", "", "Adapter rejected CAN setup.", 0, Collections.<LivePid>emptyList()), "");
        }

        String sessReply = queryIsoTp(link, activeRx, "1092");
        if (sessReply == null && spec.altTxId != null && spec.altRxId != null) {
            activeTx = spec.altTxId;
            activeRx = spec.altRxId;
            if (!configureChannel(activeTx, activeRx, true)) {
                return new ModuleBlockHolder(new ModuleBlock(spec.name, activeTx, activeRx,
                        ModuleStatus.SETUP_ERROR, "", "", "Adapter rejected alternate CAN setup.", 0, Collections.<LivePid>emptyList()), "");
            }
            sessReply = queryIsoTp(link, activeRx, "1092");
        }

        boolean openedKwp = false;
        boolean openedUds = false;
        boolean responded = false;

        if (sessReply != null) {
            responded = true;
            if (sessReply.startsWith("50")) {
                openedKwp = true;
            } else if (sessReply.startsWith("7F10")) {
                String udsSess = queryIsoTp(link, activeRx, "1003");
                if (udsSess != null && udsSess.startsWith("50")) {
                    openedUds = true;
                }
            }
        }

        if (!responded) {
            return new ModuleBlockHolder(new ModuleBlock(spec.name, spec.txId, spec.rxId,
                    ModuleStatus.NO_REPLY, "", "", "No reply on CAN (not fitted or asleep).",
                    0, Collections.<LivePid>emptyList()), "");
        }

        String part = "";
        String sw = "";
        String vin = "";
        List<LivePid> pids = new ArrayList<>();
        int probed = 0;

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
                    if (cancel.cancelled()) break;
                    if (spec == ETACS_SPEC && isEtacsCodingPid(pid)) continue;
                    probed++;
                    byte[] data = queryMode21Data(activeRx, pid);
                    if (data != null) {
                        pids.add(new LivePid(pid, describeEtacsPid(pid), data, null, "", 0));
                    }
                }
            } else {
                link.query("ATST32");
                for (PidSpec ps : spec.pids) {
                    if (cancel.cancelled()) break;
                    probed++;
                    byte[] data = queryMode21Data(activeRx, ps.pid);
                    if (data != null) {
                        pids.add(new LivePid(ps.pid, ps.label, data, null, "", 0));
                    }
                }
            }

            ModuleStatus st = pids.isEmpty() ? ModuleStatus.NO_DATA : ModuleStatus.OK;
            String proto = openedUds ? "UDS" : "KWP2000";
            String detail = proto + " · " + pids.size() + " / " + probed + " Mode 21 blocks replied";
            return new ModuleBlockHolder(new ModuleBlock(spec.name, activeTx, activeRx, st,
                    part, sw, detail, probed, pids), vin);
        } finally {
            if (openedKwp) {
                closeSessionQuietly("1081");
            } else if (openedUds) {
                closeSessionQuietly("1001");
            }
        }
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

    private byte[] queryMode21Data(String rxId, int pid) throws IOException {
        String cmd = String.format(Locale.ROOT, "21%02X", pid & 0xFF);
        String payload = queryIsoTp(link, rxId, cmd);
        String prefix = String.format(Locale.ROOT, "61%02X", pid & 0xFF);
        if (payload == null || !payload.startsWith(prefix)) return null;
        return EnhancedEngineScan.hexToBytes(payload.substring(4));
    }

    private String queryIsoTp(Etacs.Exchange ex, String rxId, String cmd) throws IOException {
        String raw = ex.query(cmd);
        if (raw == null) return null;
        String upper = raw.toUpperCase(Locale.ROOT);
        if (upper.contains("NO DATA") || upper.contains("STOPPED") || upper.contains("UNABLE")) {
            return null;
        }
        try {
            return IsoTp.assemble(raw, rxId, cmd);
        } catch (IllegalArgumentException e) {
            return IsoTp.parseRawReply(raw, rxId, cmd);
        }
    }

    private void closeSessionQuietly(String closeCmd) {
        try {
            cleanupLink.query(closeCmd);
        } catch (IOException | SecurityException ignored) {
            // Best-effort cleanup; ATD follows in VehicleCheck.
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
        if (payload.startsWith("5A87") && payload.length() >= 24) {
            String ascii = hexToPrintableAscii(payload.substring(24));
            if (!ascii.isEmpty()) return ascii;
        }
        if (payload.startsWith("62F187") && payload.length() > 6) {
            return hexToPrintableAscii(payload.substring(6));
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
            if (ch >= 0x20 && ch <= 0x7E) sb.append((char) ch);
        }
        return sb.toString().trim();
    }
}
