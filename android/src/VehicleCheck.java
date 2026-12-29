package app.asx.adaptercheck;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

final class VehicleCheck {
    enum Mode {
        ADAPTER, ADAPTER_BENCH, SNAPSHOT, LIVE, LIVE_EXTENDED, LIVE_DIESEL, LIVE_CUSTOM, TRIP_RECORD,
        CODES, READINESS, READINESS_ASSIST, VEHICLE_INFO, BATTERY_TEST, HEALTH_SCAN,
        INSPECTION_REPORT,
        DIESEL_ENHANCED, DIESEL_ENHANCED_SWEEP, DIESEL_ENHANCED_LIVE,
        ETACS_LIVE_DATA, BODY_STATUS_SCAN,
        ETACS, CUSTOM, ETACS_FULL, WRITE_CUSTOM, WRITE_VARIANT, CLEAR_ETACS_DTCS, CLEAR_MODULE_DTCS
    }

    interface TelemetryListener {
        void onFrame(TelemetryFrame frame);
    }

    interface BatteryListener {
        void onBatteryUpdate(BatteryTest.Report report);
    }

    interface ReadinessAssistListener {
        void onReadinessUpdate(ReadinessAssistant.Report report);
    }

    interface TripListener {
        void onTripUpdate(TripRecorder.LiveState state);
    }

    interface GpsProvider {
        TripRecorder.GpsFix latestFix();
    }

    interface Clock {
        long nowMs();
    }

    interface MonotonicClock {
        long elapsedMs();
    }

    interface ExchangeObserver {
        void onExchangeStart(String command);
        void onExchangeEnd(String command);
    }

    static final long IGNITION_OFF_TIMEOUT_MS = 10_000L;
    static final int IGNITION_OFF_MIN_SILENT_CYCLES = 3;
    private static final long SLOW_TIER_INTERVAL_MS = 5_000L;

    static final class ClearRequest {
        final String moduleName;
        final String txId;
        final String rxId;
        final boolean engineObd;
        final boolean preferUds;

        ClearRequest(String moduleName, String txId, String rxId, boolean engineObd, boolean preferUds) {
            this.moduleName = moduleName == null ? "" : moduleName;
            this.txId = txId == null ? "" : txId.trim().toUpperCase(Locale.ROOT);
            this.rxId = rxId == null ? "" : rxId.trim().toUpperCase(Locale.ROOT);
            this.engineObd = engineObd;
            this.preferUds = preferUds;
        }
    }

    static final class TelemetryItem {
        final String label;
        final String value;
        final String group;
        final boolean warn;

        TelemetryItem(String label, String value, String group, boolean warn) {
            this.label = label;
            this.value = value;
            this.group = group == null ? "" : group;
            this.warn = warn;
        }
    }

    static final class TelemetryFrame {
        final int sampleNumber;
        final String timestamp;
        final boolean live;
        final boolean extended;
        final boolean voltageWarn;
        final List<TelemetryItem> items;

        TelemetryFrame(int sampleNumber, String timestamp, boolean live, boolean extended,
                       boolean voltageWarn, List<TelemetryItem> items) {
            this.sampleNumber = sampleNumber;
            this.timestamp = timestamp;
            this.live = live;
            this.extended = extended;
            this.voltageWarn = voltageWarn;
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
        }
    }

    static final class WriteRequest {
        final String expectedPart;
        final byte[] targetData;
        final byte[] expectedBaseline;
        final boolean fullRestore;
        final String expectedVin;
        final String expectedSoftware;

        WriteRequest(String expectedPart, byte[] targetData) {
            this(expectedPart, targetData, null, true, null, null);
        }

        WriteRequest(String expectedPart, byte[] targetData, byte[] expectedBaseline, boolean fullRestore) {
            this(expectedPart, targetData, expectedBaseline, fullRestore, null, null);
        }

        WriteRequest(String expectedPart, byte[] targetData, byte[] expectedBaseline, boolean fullRestore,
                     String expectedVin, String expectedSoftware) {
            this.expectedPart = expectedPart == null ? "" : expectedPart.trim().toUpperCase(Locale.ROOT);
            this.targetData = targetData == null ? new byte[0] : Arrays.copyOf(targetData, targetData.length);
            this.expectedBaseline = expectedBaseline == null ? null : Arrays.copyOf(expectedBaseline, expectedBaseline.length);
            this.fullRestore = fullRestore;
            this.expectedVin = expectedVin == null ? null : expectedVin.trim().toUpperCase(Locale.ROOT);
            this.expectedSoftware = expectedSoftware == null ? null : expectedSoftware.trim().toUpperCase(Locale.ROOT);
        }
    }

    private static final double MIN_WRITE_VOLTS = 11.5;
    private static final double MAX_WRITE_VOLTS = 15.5;
    static final String[] SETUP = {"ATD", "ATE0", "ATM0", "ATTP6", "ATCAF1", "ATH1"};
    private static final String[] PAGES = {"0100","0120","0140","0160","0180","01A0","01C0","01E0"};
    private static final Parameter[] LIVE_CORE = {
        Parameter.MODULE, Parameter.RPM, Parameter.COOLANT, Parameter.SPEED
    };
    private static final Parameter[] LIVE_EXTENDED = {
        Parameter.MODULE, Parameter.RPM, Parameter.COOLANT, Parameter.SPEED,
        Parameter.LOAD, Parameter.INTAKE_PRESSURE, Parameter.BAROMETER, Parameter.INTAKE_TEMP,
        Parameter.RAIL, Parameter.EGR, Parameter.CATALYST
    };
    private static final Parameter[] LIVE_DIESEL = {
        Parameter.MODULE, Parameter.RPM, Parameter.COOLANT,
        Parameter.INTAKE_PRESSURE, Parameter.BAROMETER,
        Parameter.RAIL, Parameter.EGR, Parameter.EGR_ERROR,
        Parameter.CATALYST, Parameter.INTAKE_TEMP, Parameter.LOAD
    };
    static final Parameter[] LIVE_CUSTOM_POOL = {
        Parameter.MODULE, Parameter.RPM, Parameter.COOLANT, Parameter.SPEED,
        Parameter.LOAD, Parameter.INTAKE_PRESSURE, Parameter.BAROMETER, Parameter.INTAKE_TEMP,
        Parameter.FLOW, Parameter.RAIL, Parameter.EGR, Parameter.EGR_ERROR, Parameter.CATALYST
    };
    private final InputStream input;
    private final OutputStream output;
    private final Probe.Display display;
    private final Probe.Cancellation cancel;
    private final WriteRequest writeRequest;
    private final Etacs.Sleeper sleeper;
    private final Etacs.BackupSink backupSink;
    private TelemetryListener telemetryListener;
    private BatteryListener batteryListener;
    private ReadinessAssistListener readinessAssistListener;
    private TripListener tripListener;
    private EnhancedEngineScan.UpdateListener enhancedEngineListener;
    private EtacsLiveData.UpdateListener etacsLiveListener;
    private GpsProvider gpsProvider;
    private Clock clock;
    private MonotonicClock monotonicClock;
    private ExchangeObserver exchangeObserver;
    private Probe.Cancellation timedOutCheck;
    private String tripProfileKey = "";
    private String tripMaskedVin = "";
    private List<Parameter> customLivePids = Collections.emptyList();
    private ClearRequest clearRequest;
    private final BitSet supported = new BitSet();
    private String current, source, heading, adapterInfo = "";
    private boolean changed, atPrompt, partial, preflightRefused;
    private double adapterVolts = -1;
    private Etacs.Capture capture;
    private Etacs.WriteOutcome writeOutcome;
    private MultiEcuScan.Report healthReport;
    private ObdReadiness.Report readinessReport;
    private ObdVehicleInfo.Report vehicleInfoReport;
    private BatteryTest.Report batteryReport;
    private AdapterProfiler.Report adapterProfileReport;
    private InspectionReport.Report inspectionReport;
    private ReadinessAssistant.Report readinessAssistReport;
    private TripRecorder.TripSummary tripSummary;
    private EnhancedEngineScan.Report enhancedEngineReport;
    private EtacsLiveData.Report etacsLiveReport;
    private TelemetryFrame lastTelemetry;
    private int lastSnapshotExpected;
    private int lastSnapshotReceived;
    private boolean lastSnapshotPartial;
    private String lastSnapshotRpmRaw;
    private String lastSnapshotSpeedRaw;
    private List<EtacsDtc.Entry> lastObdDtcs = Collections.emptyList();

    private static final class Failure extends IOException {
        Failure(String message) { super(message); }
    }

    VehicleCheck(InputStream input, OutputStream output, Probe.Display display, Probe.Cancellation cancel) {
        this(input, output, display, cancel, null, null, null);
    }

    VehicleCheck(InputStream input, OutputStream output, Probe.Display display, Probe.Cancellation cancel,
                 WriteRequest writeRequest, Etacs.Sleeper sleeper) {
        this(input, output, display, cancel, writeRequest, sleeper, null);
    }

    VehicleCheck(InputStream input, OutputStream output, Probe.Display display, Probe.Cancellation cancel,
                 WriteRequest writeRequest, Etacs.Sleeper sleeper, Etacs.BackupSink backupSink) {
        this.input = input;
        this.output = output;
        this.display = display;
        this.cancel = cancel;
        this.writeRequest = writeRequest;
        this.sleeper = sleeper;
        this.backupSink = backupSink;
    }

    void setTelemetryListener(TelemetryListener listener) { this.telemetryListener = listener; }
    void setBatteryListener(BatteryListener listener) { this.batteryListener = listener; }
    void setReadinessAssistListener(ReadinessAssistListener listener) { this.readinessAssistListener = listener; }
    void setTripListener(TripListener listener) { this.tripListener = listener; }
    void setEnhancedEngineListener(EnhancedEngineScan.UpdateListener listener) { this.enhancedEngineListener = listener; }
    void setEtacsLiveListener(EtacsLiveData.UpdateListener listener) { this.etacsLiveListener = listener; }
    void setGpsProvider(GpsProvider provider) { this.gpsProvider = provider; }
    void setClock(Clock clock) { this.clock = clock; }
    void setMonotonicClock(MonotonicClock monotonicClock) { this.monotonicClock = monotonicClock; }
    void setExchangeObserver(ExchangeObserver observer) { this.exchangeObserver = observer; }
    void setTimedOutCheck(Probe.Cancellation check) { this.timedOutCheck = check; }
    void setTripProfile(String profileKey, String vin) {
        this.tripProfileKey = profileKey == null ? "" : profileKey;
        this.tripMaskedVin = vin == null ? "" : BackupLibrary.maskVin(vin);
    }
    void setCustomLivePids(List<Parameter> pids) {
        this.customLivePids = pids == null ? Collections.emptyList() : new ArrayList<>(pids);
    }
    void setClearRequest(ClearRequest req) { this.clearRequest = req; }

    Etacs.Capture lastCapture() { return capture; }
    Etacs.WriteOutcome lastWriteOutcome() { return writeOutcome; }
    boolean wasPreflightRefused() { return preflightRefused; }
    MultiEcuScan.Report lastHealthReport() { return healthReport; }
    ObdReadiness.Report lastReadiness() { return readinessReport; }
    ObdVehicleInfo.Report lastVehicleInfo() { return vehicleInfoReport; }
    BatteryTest.Report lastBatteryReport() { return batteryReport; }
    AdapterProfiler.Report lastAdapterProfile() { return adapterProfileReport; }
    InspectionReport.Report lastInspectionReport() { return inspectionReport; }
    String lastAdapterInfo() { return adapterInfo; }
    ReadinessAssistant.Report lastReadinessAssist() { return readinessAssistReport; }
    TripRecorder.TripSummary lastTripSummary() { return tripSummary; }
    EnhancedEngineScan.Report lastEnhancedEngineReport() { return enhancedEngineReport; }
    EtacsLiveData.Report lastEtacsLiveReport() { return etacsLiveReport; }
    TelemetryFrame lastTelemetry() { return lastTelemetry; }
    List<EtacsDtc.Entry> lastObdDtcs() { return lastObdDtcs; }

    static String timestamp() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(new Date());
    }

    static String formatBoost(int kpa) {
        String sign = kpa > 0 ? "+" : "";
        return String.format(Locale.ROOT, "%s%d kPa (%s%.2f bar)", sign, kpa, sign, kpa / 100.0);
    }

    /**
     * Formats gauge boost from 1-byte OBD-II MAP (01 0B) and Barometric pressure (01 33),
     * flagging 255 kPa MAP ceiling saturation so saturated readings are not mistaken for normal OK boost (#140).
     */
    static String formatBoost(int mapKpa, int baroKpa) {
        String base = formatBoost(mapKpa - baroKpa);
        if (mapKpa >= SensorAlerts.MAP_1BYTE_MAX_KPA) {
            return base + " [MAP 255 kPa ceiling]";
        }
        return base;
    }

    private void publish(String body) { display.update(heading + "\n" + body); }

    private boolean isTimedOut() {
        return timedOutCheck != null && timedOutCheck.cancelled();
    }

    private String query(String command) throws IOException {
        if (cancel.cancelled() || isTimedOut()) throw new InterruptedIOException();
        return exchange(command);
    }

    private String queryCleanup(String command) throws IOException {
        if (!atPrompt || isTimedOut()) throw new InterruptedIOException();
        return exchange(command);
    }

    private String exchange(String command) throws IOException {
        current = command.startsWith("2702") ? "2702" : command;
        atPrompt = false;
        ExchangeObserver obs = exchangeObserver;
        if (obs != null) obs.onExchangeStart(current);
        try {
            output.write((command + "\r").getBytes(StandardCharsets.US_ASCII));
            output.flush();
            String reply = Probe.readReply(input, command);
            atPrompt = true;
            return reply.toUpperCase(Locale.ROOT);
        } finally {
            if (obs != null) obs.onExchangeEnd(current);
        }
    }

    private static double parseAdapterVolts(Probe.Result adapter) {
        for (Probe.Reading r : adapter.readings) {
            if ("ATRV".equals(r.command) && r.value != null) {
                String val = r.value.trim().toUpperCase(Locale.ROOT);
                if (Probe.VOLTS.matcher(val).matches()) {
                    try {
                        return Double.parseDouble(val.substring(0, val.length() - 1).trim());
                    } catch (NumberFormatException ignored) {}
                }
            }
        }
        return -1;
    }

    static boolean isWriteMode(Mode mode) {
        return mode == Mode.WRITE_CUSTOM || mode == Mode.WRITE_VARIANT
                || mode == Mode.CLEAR_ETACS_DTCS || mode == Mode.CLEAR_MODULE_DTCS;
    }

    String run(Mode mode) {
        if (mode == Mode.ADAPTER) throw new IllegalArgumentException();
        preflightRefused = false;
        if (mode == Mode.ADAPTER_BENCH) {
            return runAdapterBench();
        }
        ExchangeObserver obs = exchangeObserver;
        Probe.Result adapter;
        if (obs != null) obs.onExchangeStart("PROBE");
        try {
            adapter = Probe.run(input, output, display, () -> cancel.cancelled() || isTimedOut());
        } finally {
            if (obs != null) obs.onExchangeEnd("PROBE");
        }
        if (isTimedOut()) return "Communication timeout (adapter prompt missing).";
        if (cancel.cancelled()) return "Check cancelled.";
        if (!adapter.stoppedAt.isEmpty()) {
            if (isWriteMode(mode)) preflightRefused = true;
            return adapter.summary();
        }
        if (!adapter.recognised()) {
            if (isWriteMode(mode)) preflightRefused = true;
            return "Unknown adapter. Vehicle check skipped.";
        }
        heading = adapter.readings.get(0).value;
        adapterVolts = parseAdapterVolts(adapter);
        adapterInfo = heading + (adapterVolts > 0 ? String.format(Locale.ROOT, " · %.1f V", adapterVolts) : "");
        String result;
        try {
            result = execute(mode);
        } catch (Failure e) {
            result = e.getMessage();
        } catch (IOException e) {
            if (isTimedOut()) {
                result = "Communication timeout (adapter prompt missing at " + current + ").";
            } else if (cancel.cancelled()) {
                result = "Check cancelled.";
            } else {
                result = "Interrupted or invalid reply at " + current + ". Reconnect and retry.";
            }
        }
        // Never send another command while waiting for the previous prompt (#98),
        // but DO reset the adapter on cooperative Stop once back at a known prompt (#152, #177).
        if (changed && atPrompt && !isTimedOut()) {
            try {
                if (!queryCleanup("ATD").equals("OK")) result += " Power-cycle the adapter after use.";
            } catch (IOException | SecurityException e) {
                result += " Adapter cleanup interrupted.";
            }
        }
        return result;
    }

    private String execute(Mode mode) throws IOException {
        if (isWriteMode(mode)) {
            if (adapterVolts < MIN_WRITE_VOLTS || adapterVolts > MAX_WRITE_VOLTS) {
                preflightRefused = true;
                String shown = adapterVolts < 0 ? "unavailable" : String.format(Locale.ROOT, "%.1f V", adapterVolts);
                throw new Failure("Battery voltage " + shown + " is outside safe write range (11.5–15.5 V). Write blocked.");
            }
        }
        publish("Preparing CAN connection…");
        for (String command : SETUP) {
            if (!query(command).equals("OK")) {
                if (isWriteMode(mode)) preflightRefused = true;
                throw new Failure("Adapter setup failed at " + command + ". Vehicle check skipped.");
            }
            changed = true;
        }
        if (!query("ATDPN").equals("6")) {
            if (isWriteMode(mode)) preflightRefused = true;
            throw new Failure("Adapter did not confirm CAN 11/500. Check stopped.");
        }
        Map<String, String> first;
        try {
            first = read(PAGES[0], 4);
        } catch (Failure f) {
            if (isWriteMode(mode)) preflightRefused = true;
            throw f;
        }
        if (first.isEmpty()) {
            if (isWriteMode(mode)) preflightRefused = true;
            throw new Failure("No OBD reply. Turn ignition on and retry.");
        }
        source = first.keySet().iterator().next();
        for (String ecu : first.keySet()) {
            if (bitmap(first.get(ecu)).get(Parameter.RPM.pid)) {
                source = ecu;
                break;
            }
        }
        heading += "  ·  CAN 11/500  ·  ECU " + source;
        if (first.size() > 1) heading += "\nResponders " + first.keySet();
        if (mode == Mode.HEALTH_SCAN) {
            return runHealthScan(bitmap(first.get(source)));
        }
        if (mode == Mode.INSPECTION_REPORT) {
            return runInspectionReport(bitmap(first.get(source)), first.get(source));
        }
        if (mode == Mode.DIESEL_ENHANCED) {
            return runEnhancedEngine(EnhancedEngineScan.ProbeScope.CURATED_4N13);
        }
        if (mode == Mode.DIESEL_ENHANCED_SWEEP) {
            return runEnhancedEngine(EnhancedEngineScan.ProbeScope.FULL_SWEEP);
        }
        if (mode == Mode.DIESEL_ENHANCED_LIVE) {
            return runEnhancedEngine(EnhancedEngineScan.ProbeScope.LIVE_WATCH);
        }
        if (mode == Mode.ETACS_LIVE_DATA) {
            return runEtacsLiveData(bitmap(first.get(source)), EtacsLiveData.ScanMode.ETACS_LIVE_WATCH);
        }
        if (mode == Mode.BODY_STATUS_SCAN) {
            return runEtacsLiveData(bitmap(first.get(source)), EtacsLiveData.ScanMode.BODY_STATUS_SNAPSHOT);
        }
        if (mode == Mode.CLEAR_MODULE_DTCS) {
            return clearModuleDtcs(bitmap(first.get(source)));
        }
        if (mode == Mode.ETACS || mode == Mode.CUSTOM || mode == Mode.ETACS_FULL || isWriteMode(mode))
            return checkEtacs(bitmap(first.get(source)), mode);
        if (mode == Mode.CODES) {
            return readObdCodes(bitmap(first.get(source)));
        }
        if (mode == Mode.READINESS) {
            return readReadinessAndFreeze(bitmap(first.get(source)));
        }
        if (mode == Mode.READINESS_ASSIST) {
            return runReadinessAssist(bitmap(first.get(source)), first.get(source));
        }
        if (mode == Mode.VEHICLE_INFO) {
            return readVehicleInfo();
        }
        if (mode == Mode.BATTERY_TEST) {
            return runBatteryTest(bitmap(first.get(source)));
        }
        if (mode == Mode.TRIP_RECORD) {
            return runTripRecorder(bitmap(first.get(source)), first.get(source));
        }
        discover(first.get(source));
        return readValues(mode);
    }

    private String readReadinessAndFreeze(BitSet first) throws IOException {
        String ts = timestamp();
        publish("Reading emissions readiness (01 01) and freeze frame (Mode 02)…");
        ObdReadiness.MonitorStatus monStatus = null;
        if (first != null && first.get(Parameter.MONITORS.pid)) {
            String monRaw = read(Parameter.MONITORS.query, Parameter.MONITORS.size).get(source);
            if (monRaw != null) {
                monStatus = ObdReadiness.decodeMonitors(monRaw);
            }
        }
        ObdReadiness.FreezeDtcReply freezeReply = ObdReadiness.parseFreezeDtcReply(query("020200"), source);
        List<TelemetryItem> freezeItems = new ArrayList<>();
        if (freezeReply.state == ObdReadiness.FreezeFrameState.PRESENT && !freezeReply.dtc.isEmpty()) {
            publish("Freeze frame triggered by " + freezeReply.dtc + " · reading frozen sensors…");
            Integer mapKpa = null, baroKpa = null;
            boolean boostAdded = false;
            for (Parameter p : ObdReadiness.FREEZE_PIDS) {
                String pidHex = String.format(Locale.ROOT, "%02X", p.pid);
                String raw = ObdReadiness.parseMode02Reply(query("02" + pidHex + "00"), source, pidHex, p.size);
                if (raw == null) continue;
                int rawVal = (int) Long.parseLong(raw, 16);
                if (p == Parameter.INTAKE_PRESSURE) mapKpa = rawVal;
                if (p == Parameter.BAROMETER) baroKpa = rawVal;
                boolean itemWarn = (p == Parameter.COOLANT && (rawVal - 40) >= 105);
                freezeItems.add(new TelemetryItem(cardLabel(p), p.decode(raw), cardGroup(p), itemWarn));
                if (!boostAdded && mapKpa != null && baroKpa != null) {
                    boostAdded = true;
                    freezeItems.add(new TelemetryItem("Boost (gauge)", formatBoost(mapKpa, baroKpa), "Air & Turbo", false));
                }
            }
        }
        readinessReport = new ObdReadiness.Report(ts, source, monStatus, freezeReply, freezeItems);
        publish(readinessReport.text);
        if (monStatus == null) {
            return "Readiness status unavailable from ECU " + source + ". " + readinessReport.freezeHeadline() + ".";
        }
        return readinessReport.headline() + ". " + readinessReport.freezeHeadline() + ".";
    }

    private MultiEcuScan.ModuleResult buildEngineDtcResult(
            String monitorDetail, StoredCodes.Result stored,
            StoredCodes.Result pending, StoredCodes.Result permanent) {
        List<EtacsDtc.Entry> all = new ArrayList<>();
        all.addAll(stored.entries);
        all.addAll(pending.entries);
        all.addAll(permanent.entries);
        lastObdDtcs = Collections.unmodifiableList(all);

        boolean anyFailed = stored.failed() || pending.failed() || permanent.failed();
        boolean anyUnavailable = stored.unavailable() || pending.unavailable() || permanent.unavailable();
        boolean partialCoverage = anyFailed || anyUnavailable;
        MultiEcuScan.Status status;
        if (!all.isEmpty()) {
            status = MultiEcuScan.Status.FAULT;
        } else if (anyFailed) {
            status = MultiEcuScan.Status.ERROR;
        } else {
            status = MultiEcuScan.Status.OK;
        }

        StringBuilder detail = new StringBuilder();
        if (monitorDetail != null && !monitorDetail.isEmpty()) detail.append(monitorDetail);

        String modeSummary = summarizeObdModes(stored, pending, permanent, all.isEmpty());
        if (!modeSummary.isEmpty()) {
            if (detail.length() > 0) detail.append(" · ");
            detail.append(modeSummary);
        }
        String modeCoverage = "03=" + stored.state.name()
                + ",07=" + pending.state.name()
                + ",0A=" + permanent.state.name();
        return new MultiEcuScan.ModuleResult(
                "Engine ECU (OBD-II)", "7E0", source, status, "", detail.toString(),
                all, partialCoverage, modeCoverage);
    }

    private static String summarizeObdModes(StoredCodes.Result stored,
                                            StoredCodes.Result pending,
                                            StoredCodes.Result permanent,
                                            boolean noneFound) {
        List<String> failedModes = new ArrayList<>();
        if (stored.failed()) failedModes.add("stored invalid");
        if (pending.failed()) failedModes.add("pending invalid");
        if (permanent.failed()) failedModes.add("permanent invalid");

        List<String> nonConfirmed = new ArrayList<>();
        if (pending.state == StoredCodes.State.UNSUPPORTED) nonConfirmed.add("pending unsupported");
        else if (pending.state == StoredCodes.State.UNAVAILABLE) nonConfirmed.add("pending unavailable");
        if (permanent.state == StoredCodes.State.UNSUPPORTED) nonConfirmed.add("permanent unsupported");
        else if (permanent.state == StoredCodes.State.UNAVAILABLE) nonConfirmed.add("permanent unavailable");

        if (!failedModes.isEmpty()) {
            StringBuilder sb = new StringBuilder("Partial OBD coverage: ");
            sb.append(joinComma(failedModes));
            if (!nonConfirmed.isEmpty()) sb.append(", ").append(joinComma(nonConfirmed));
            if (!noneFound) {
                sb.append(" · decoded ")
                  .append(stored.entries.size()).append(" stored, ")
                  .append(pending.entries.size()).append(" pending, ")
                  .append(permanent.entries.size()).append(" permanent");
            }
            return sb.toString();
        }

        if (noneFound) {
            List<String> confirmed = new ArrayList<>();
            if (stored.confirmed()) confirmed.add("stored");
            if (pending.confirmed()) confirmed.add("pending");
            if (permanent.confirmed()) confirmed.add("permanent");
            String base;
            if (confirmed.size() == 3) {
                base = "No stored, pending, or permanent codes";
            } else if (confirmed.size() == 2) {
                base = "No " + confirmed.get(0) + " or " + confirmed.get(1) + " codes";
            } else if (confirmed.size() == 1) {
                base = "No " + confirmed.get(0) + " codes";
            } else {
                base = "OBD trouble code status unconfirmed";
            }
            if (!nonConfirmed.isEmpty()) {
                base += " (" + joinComma(nonConfirmed) + ")";
            }
            return base;
        }

        StringBuilder sb = new StringBuilder();
        sb.append(stored.entries.size()).append(" stored, ")
          .append(pending.entries.size()).append(" pending, ")
          .append(permanent.entries.size()).append(" permanent");
        if (!nonConfirmed.isEmpty()) {
            sb.append(" (").append(joinComma(nonConfirmed)).append(')');
        }
        return sb.toString();
    }

    private static String joinComma(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    private MultiEcuScan.ModuleResult queryEngineModule(BitSet first) throws IOException {
        String monitorDetail = "";
        if (first != null && first.get(Parameter.MONITORS.pid)) {
            try {
                String monRaw = read(Parameter.MONITORS.query, Parameter.MONITORS.size).get(source);
                if (monRaw != null) monitorDetail = Parameter.MONITORS.decode(monRaw);
            } catch (Failure ignored) {
                // Non-fatal: continue reading trouble codes even if 0101 is declined.
            }
        }
        StoredCodes.Result stored = StoredCodes.decodeMode(query("03"), source, "03");
        StoredCodes.Result pending = StoredCodes.decodeMode(query("07"), source, "07");
        StoredCodes.Result permanent = StoredCodes.decodeMode(query("0A"), source, "0A");
        return buildEngineDtcResult(monitorDetail, stored, pending, permanent);
    }

    private String readObdCodes(BitSet first) throws IOException {
        String ts = timestamp();
        publish("Reading OBD-II trouble codes (Mode 03 / 07 / 0A)…");
        String monitorLine = "";
        if (first != null && first.get(Parameter.MONITORS.pid)) {
            try {
                String monRaw = read(Parameter.MONITORS.query, Parameter.MONITORS.size).get(source);
                if (monRaw != null) monitorLine = "Engine monitor  " + Parameter.MONITORS.decode(monRaw);
            } catch (Failure ignored) {
            }
        }
        StoredCodes.Result stored = StoredCodes.decodeMode(query("03"), source, "03");
        StoredCodes.Result pending = StoredCodes.decodeMode(query("07"), source, "07");
        StoredCodes.Result permanent = StoredCodes.decodeMode(query("0A"), source, "0A");

        String monShort = monitorLine.isEmpty() ? "" : monitorLine.replace("Engine monitor  ", "");
        MultiEcuScan.ModuleResult engine = buildEngineDtcResult(monShort, stored, pending, permanent);
        healthReport = new MultiEcuScan.Report(ts, Collections.singletonList(engine));

        StringBuilder report = new StringBuilder("OBD-II trouble codes · ").append(ts);
        if (!monitorLine.isEmpty()) report.append('\n').append(monitorLine);
        report.append("\n\n").append(stored.summary);
        report.append("\n\n").append(pending.summary);
        report.append("\n\n").append(permanent.summary);
        publish(report.toString());

        boolean anyFailed = stored.failed() || pending.failed() || permanent.failed();
        if (!stored.ok && lastObdDtcs.isEmpty()) {
            return "Stored codes unavailable.";
        }
        if (anyFailed) {
            List<String> bad = new ArrayList<>();
            if (stored.failed()) bad.add("Mode 03");
            if (pending.failed()) bad.add("Mode 07");
            if (permanent.failed()) bad.add("Mode 0A");
            if (lastObdDtcs.isEmpty()) {
                return "Incomplete code check: invalid or declined reply for " + joinComma(bad) + ". Nothing cleared.";
            }
            return "Partial code check: " + lastObdDtcs.size()
                    + (lastObdDtcs.size() == 1 ? " trouble code" : " trouble codes")
                    + " found (" + joinComma(bad) + " failed). Nothing cleared.";
        }
        if (lastObdDtcs.isEmpty()) {
            if (pending.confirmed() && permanent.confirmed()) {
                return "Code check complete. No stored, pending, or permanent trouble codes reported. Nothing cleared.";
            }
            if (pending.unavailable() || permanent.unavailable()) {
                return "Partial code check. " + summarizeObdModes(stored, pending, permanent, true) + ". Nothing cleared.";
            }
            return "Code check complete. " + summarizeObdModes(stored, pending, permanent, true) + ". Nothing cleared.";
        }
        if (pending.unavailable() || permanent.unavailable()) {
            return "Partial code check: " + lastObdDtcs.size()
                    + (lastObdDtcs.size() == 1 ? " trouble code" : " trouble codes")
                    + " found (" + summarizeObdModes(stored, pending, permanent, false) + "). Nothing cleared.";
        }
        return "Code check complete. " + lastObdDtcs.size()
                + (lastObdDtcs.size() == 1 ? " trouble code" : " trouble codes") + " found. Nothing cleared.";
    }

    private String runHealthScan(BitSet first) throws IOException {
        String ts = timestamp();
        heading = heading.replace("ECU " + source, "OBD " + source) + "\nMulti-ECU Health Scan · " + ts;
        publish("Checking engine and road speed…");
        if (!"7E8".equals(source) || !first.get(Parameter.RPM.pid) || !first.get(Parameter.SPEED.pid))
            throw new Failure("Expected ASX engine response missing. Health scan skipped.");
        if (!"0000".equals(read("010C", 2).get(source)) || !"00".equals(read("010D", 1).get(source)))
            throw new Failure("Zero RPM and zero speed required. Health scan skipped.");

        publish("Reading Engine ECU (OBD-II Mode 03 / 07 / 0A)…");
        MultiEcuScan.ModuleResult engine = queryEngineModule(first);
        MultiEcuScan scanner = new MultiEcuScan(this::query, this::queryCleanup, this::publish);
        try {
            healthReport = scanner.run(engine, ts);
        } catch (IOException e) {
            if (cancel.cancelled()) throw e;
            // Preserve all already-scanned ECU results and clearly mark incomplete coverage (#32).
            String reason = "Interrupted or invalid reply at " + current + ".";
            healthReport = scanner.partialReport(ts, reason);
            publish(healthReport.text);
            return healthReport.headline() + ". " + reason + " Reconnect and retry.";
        }
        if (healthReport.incomplete) {
            if (!healthReport.partialCoverageNote.isEmpty()
                    && healthReport.unscannedCount == 0 && healthReport.errorCount == 0) {
                return healthReport.headline() + ". Incomplete coverage (" + healthReport.partialCoverageNote + ").";
            }
            return healthReport.headline() + ". Incomplete coverage — some modules could not be scanned or read.";
        }
        return healthReport.headline() + ". Read-only scan complete.";
    }

    private String checkEtacs(BitSet first, Mode mode) throws IOException {
        heading = heading.replace("ECU " + source, "OBD " + source) + "\nETACS check · " + timestamp();
        publish("Checking engine and road speed…");
        if (!"7E8".equals(source) || !first.get(Parameter.RPM.pid) || !first.get(Parameter.SPEED.pid)) {
            if (isWriteMode(mode)) preflightRefused = true;
            throw new Failure("Expected ASX engine response missing. ETACS check skipped.");
        }
        String rpmHex, speedHex;
        try {
            rpmHex = read("010C", 2).get(source);
            speedHex = read("010D", 1).get(source);
        } catch (Failure f) {
            if (isWriteMode(mode)) preflightRefused = true;
            throw f;
        }
        if (!"0000".equals(rpmHex) || !"00".equals(speedHex)) {
            if (isWriteMode(mode)) preflightRefused = true;
            throw new Failure("Zero RPM and zero speed required. ETACS check skipped.");
        }

        Etacs etacs = new Etacs(this::query, this::queryCleanup, this::publish, sleeper, backupSink);
        String summary;
        if (mode == Mode.ETACS_FULL) {
            summary = etacs.runFull();
        } else if (mode == Mode.WRITE_CUSTOM) {
            if (writeRequest == null) { preflightRefused = true; throw new Failure("No Custom coding staged."); }
            writeOutcome = etacs.writeCustom(writeRequest.expectedPart, writeRequest.targetData,
                    writeRequest.expectedBaseline, writeRequest.fullRestore,
                    writeRequest.expectedVin, writeRequest.expectedSoftware);
            summary = writeOutcome.summary;
        } else if (mode == Mode.WRITE_VARIANT) {
            if (writeRequest == null) { preflightRefused = true; throw new Failure("No Variant coding staged."); }
            writeOutcome = etacs.writeVariant(writeRequest.expectedPart, writeRequest.targetData,
                    writeRequest.expectedBaseline, writeRequest.fullRestore,
                    writeRequest.expectedVin, writeRequest.expectedSoftware);
            summary = writeOutcome.summary;
        } else if (mode == Mode.CLEAR_ETACS_DTCS) {
            summary = etacs.clearDtcs();
        } else {
            summary = etacs.run(mode == Mode.CUSTOM);
        }
        capture = etacs.capture();
        return summary;
    }

    private Map<String,String> read(String command, int count) throws IOException {
        Map<String,String> replies = new TreeMap<>();
        boolean noData = false;
        boolean sawOtherEcu = false;
        boolean sawSourcePending = false;
        for (String line : query(command).split("[\\r\\n]+")) {
            String s = line.replaceAll("\\s+", "");
            if (s.startsWith(command)) s = s.substring(command.length());
            if (s.startsWith("SEARCHING...")) s = s.substring(12);
            if (s.isEmpty()) continue;
            if (s.equals("NODATA")) { noData = true; continue; }
            if (s.matches("UNABLETOCONNECT|CANERROR|BUSERROR"))
                throw new Failure("CAN connection failed at " + command + ". Check ignition and adapter.");
            if (!s.matches("7E[89A-F][0-9A-F]+"))
                throw new Failure("Expected a CAN header and data at " + command + ". Check adapter support.");
            String ecu = s.substring(0, 3), hex = s.substring(3);
            if (hex.length() == 17 && hex.startsWith("8")) hex = hex.substring(1);
            if (hex.startsWith("037F01") && (hex.length() == 8 || hex.length() == 16)) {
                boolean isPending = hex.startsWith("037F0178");
                if (ecu.equals(source)) {
                    if (isPending) {
                        sawSourcePending = true;
                        continue;
                    }
                    throw new Failure("ECU declined " + command + ".");
                }
                sawOtherEcu = true;
                continue;
            }
            if (source != null && !ecu.equals(source)) {
                sawOtherEcu = true;
                continue;
            }
            int end = 6 + count * 2;
            if ((hex.length() != end && hex.length() != 16)
                    || !hex.startsWith("0" + (count + 2) + "41" + command.substring(2)))
                throw new Failure("Unexpected reply at " + command + ". Check stopped.");
            String value = hex.substring(6, end);
            String old = replies.put(ecu, value);
            if (old != null && !old.equals(value)) throw new Failure("Conflicting replies at " + command + ".");
        }
        if (noData && !replies.isEmpty()) throw new Failure("Mixed replies at " + command + ".");
        if (replies.isEmpty()) {
            if (sawSourcePending) throw new Failure("ECU response pending without final reply at " + command + ".");
            if (!noData && !sawOtherEcu) throw new Failure("No usable response at " + command + ". Check ignition.");
        }
        return replies;
    }

    private static BitSet bitmap(String hex) {
        long raw = Long.parseLong(hex, 16);
        BitSet bits = new BitSet(33);
        for (int i = 1; i <= 32; i++) if ((raw & (1L << (32 - i))) != 0) bits.set(i);
        return bits;
    }

    private void discover(String page) throws IOException {
        for (int i = 0; i < PAGES.length; i++) {
            if (i > 0) page = read(PAGES[i], 4).get(source);
            if (page == null) {
                partial = true;
                heading += "\nPID list incomplete at " + PAGES[i];
                break;
            }
            BitSet bits = bitmap(page);
            for (int n = 1; n < 32; n++) if (bits.get(n)) supported.set(i * 32 + n);
            if (!bits.get(32)) break;
        }
    }

    private String supportedPidHexList() {
        StringBuilder list = new StringBuilder();
        for (int i = supported.nextSetBit(1); i >= 0; i = supported.nextSetBit(i + 1))
            list.append(String.format(Locale.ROOT, "%02X ", i));
        return list.toString().trim();
    }

    private String pidList() {
        return "Supported PIDs · " + supported.cardinality() + "\n" + supportedPidHexList();
    }

    private static String cardLabel(Parameter p) {
        switch (p) {
            case INTAKE_PRESSURE: return "MAP (manifold)";
            case BAROMETER: return "Barometer";
            case RAIL: return "Fuel rail";
            case CATALYST: return "Catalyst / DPF temp";
            case DISTANCE_MIL: return "Dist. w/ MIL";
            case TIME_MIL: return "Time w/ MIL";
            case DISTANCE: return "Dist. since clear";
            case TIME_CLEAR: return "Time since clear";
            case WARMUPS: return "Warm-ups";
            default: return p.label;
        }
    }

    private static String cardGroup(Parameter p) {
        switch (p) {
            case MODULE: return "Power";
            case RPM: case COOLANT: case SPEED: case LOAD: case RUNTIME:
            case OIL_TEMP: case TIMING_ADV: return "Engine";
            case INTAKE_PRESSURE: case BAROMETER: case INTAKE_TEMP: case AMBIENT_TEMP: case FLOW:
            case THROTTLE: case RELATIVE: case ACTUATOR: return "Air & Turbo";
            case RAIL: case EGR: case EGR_ERROR: case CATALYST: case CATALYST_S2:
            case FUEL_LEVEL: case FUEL_RATE: return "Fuel & Emissions";
            default: return "Status";
        }
    }

    private String readValues(Mode mode) throws IOException {
        boolean live = mode == Mode.LIVE || mode == Mode.LIVE_EXTENDED || mode == Mode.LIVE_DIESEL || mode == Mode.LIVE_CUSTOM;
        boolean extended = mode == Mode.LIVE_EXTENDED || mode == Mode.LIVE_DIESEL;
        boolean diesel = mode == Mode.LIVE_DIESEL;
        boolean custom = mode == Mode.LIVE_CUSTOM;
        List<Parameter> poolList;
        if (!live) {
            poolList = Arrays.asList(Parameter.values());
        } else if (custom && !customLivePids.isEmpty()) {
            poolList = customLivePids;
        } else if (diesel) {
            poolList = Arrays.asList(LIVE_DIESEL);
        } else if (extended) {
            poolList = Arrays.asList(LIVE_EXTENDED);
        } else {
            poolList = Arrays.asList(LIVE_CORE);
        }
        List<Parameter> selected = new ArrayList<>();
        for (Parameter p : poolList) if (supported.get(p.pid)) selected.add(p);
        if (selected.isEmpty()) {
            if (!live) {
                lastSnapshotExpected = 0;
                lastSnapshotReceived = 0;
                lastSnapshotPartial = true;
                lastSnapshotRpmRaw = null;
                lastSnapshotSpeedRaw = null;
            }
            publish("No matching parameters advertised.\n" + pidList());
            return "OBD reply confirmed. No matching readings.";
        }
        long pollDelayMs = custom ? (selected.size() <= 4 ? 350L : (selected.size() <= 7 ? 650L : 1000L)) : 1000L;
        int sample = 0;
        while (!cancel.cancelled()) {
            int currentSample = live ? ++sample : 0;
            String ts = timestamp();
            String modeTitle = !live ? "Snapshot"
                    : (diesel ? "Live Diesel " + currentSample
                    : (custom ? "Live Custom " + currentSample
                    : (extended ? "Live Extended " + currentSample : "Live " + currentSample)));
            StringBuilder report = new StringBuilder(modeTitle).append(" · ").append(ts).append('\n');
            List<TelemetryItem> items = new ArrayList<>();

            String volts = query("ATRV");
            boolean valid = Probe.VOLTS.matcher(volts).matches();
            report.append("Adapter voltage  ").append(valid ? volts : "Unavailable").append('\n');
            boolean adapterWarn = false;
            if (valid) {
                double v = Double.parseDouble(volts.substring(0, volts.length() - 1).trim());
                adapterWarn = v < 12 || v > 15;
            }
            boolean warn = adapterWarn;
            items.add(new TelemetryItem("Adapter voltage", valid ? volts : "Unavailable", "Power", adapterWarn));

            if (!custom && !supported.get(Parameter.MODULE.pid)) {
                report.append("ECU voltage  Unavailable\n");
                items.add(new TelemetryItem("ECU voltage", "Unavailable", "Power", false));
            }
            int received = 0;
            Integer mapKpa = null;
            Integer baroKpa = null;
            boolean boostAdded = false;
            if (!live) {
                lastSnapshotRpmRaw = null;
                lastSnapshotSpeedRaw = null;
            }

            for (Parameter p : selected) {
                String raw = read(p.query, p.size).get(source);
                if (!live) {
                    if (p == Parameter.RPM) lastSnapshotRpmRaw = raw;
                    else if (p == Parameter.SPEED) lastSnapshotSpeedRaw = raw;
                }
                boolean itemWarn = false;
                String decoded = raw == null ? "No data" : p.decode(raw);
                String cLabel = cardLabel(p);
                if (raw != null) {
                    received++;
                    int rawVal = (int) Long.parseLong(raw, 16);
                    if (p == Parameter.MODULE) {
                        itemWarn = rawVal < 12000 || rawVal > 15000;
                        warn |= itemWarn;
                    } else if (p == Parameter.COOLANT) {
                        itemWarn = (rawVal - 40) >= 102;
                    } else if (p == Parameter.MONITORS) {
                        itemWarn = ((rawVal >>> 24) & 128) != 0;
                    } else if (p == Parameter.INTAKE_PRESSURE) {
                        mapKpa = rawVal;
                    } else if (p == Parameter.BAROMETER) {
                        baroKpa = rawVal;
                    }
                    SensorAlerts.Alert al = SensorAlerts.evaluate(cLabel, decoded);
                    if (al.level == SensorAlerts.Level.WARN || al.level == SensorAlerts.Level.CRITICAL) {
                        itemWarn = true;
                    }
                }
                report.append(p.label).append("  ").append(decoded).append('\n');
                items.add(new TelemetryItem(cLabel, decoded, cardGroup(p), itemWarn));

                if (!boostAdded && mapKpa != null && baroKpa != null) {
                    boostAdded = true;
                    String boostText = formatBoost(mapKpa, baroKpa);
                    SensorAlerts.Alert boostAl = SensorAlerts.evaluate("Boost (gauge)", boostText);
                    boolean boostWarn = boostAl.level == SensorAlerts.Level.WARN || boostAl.level == SensorAlerts.Level.CRITICAL;
                    report.append("Boost (gauge)  ").append(boostText).append('\n');
                    items.add(new TelemetryItem("Boost (gauge)", boostText, "Air & Turbo", boostWarn));
                }

                if (!live) {
                    publish(report.toString().trim());
                    emitTelemetry(new TelemetryFrame(0, ts, false, false, warn, items));
                }
            }
            if (warn) report.append("Voltage outside 12–15 V. Verify with a meter.\n");
            if (!live) {
                lastSnapshotExpected = selected.size();
                lastSnapshotReceived = received;
                lastSnapshotPartial = partial || received < selected.size() || !valid;
                report.append('\n').append(pidList());
            }
            publish(report.toString().trim());
            emitTelemetry(new TelemetryFrame(currentSample, ts, live, extended, warn, items));

            if (!live || received == 0)
                return "OBD reply confirmed. " + received + " of " + selected.size() + " readings received."
                    + (partial || received < selected.size() || !valid ? " Partial results." : "");
            if (cancel.cancelled()) break;
            try { sleepMs(pollDelayMs); }
            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); break; }
        }
        return live ? "Live stopped." : "Check cancelled.";
    }

    private String derivePhysicalObdTx() {
        if (source == null || !source.matches("7E[89A-F]")) return null;
        int rxNib = Integer.parseInt(source.substring(2), 16);
        return String.format(Locale.ROOT, "7E%X", rxNib - 8);
    }

    /**
     * Switches to physical OBD CAN addressing (e.g. ATSH7E0 / ATCRA7E8 / ATAL) so Mode 09 multi-frame
     * replies and Mode 04 clear target only the Engine ECU instead of broadcasting to TCM/other ECUs (#40).
     */
    private boolean configurePhysicalObdAddress() throws IOException {
        String tx = derivePhysicalObdTx();
        if (tx == null) return false;
        if (!"OK".equals(query("ATSH" + tx))) return false;
        if (!"OK".equals(query("ATCRA" + source))) return false;
        query("ATAL");
        return true;
    }

    private String queryIsoTpObd(String cmd) throws IOException {
        String raw = query(cmd);
        if (raw == null || raw.isEmpty()) return null;
        return IsoTp.assembleOrRaw(raw, source, cmd);
    }

    private String readVehicleInfo() throws IOException {
        String ts = timestamp();
        publish("Reading Mode 09 vehicle & calibration info (VIN, CALID, CVN, IPT)…");
        // Prefer physical Engine addressing (7E0 -> 7E8) so TCM/other responders do not interleave multi-frame ISO-TP (#40).
        configurePhysicalObdAddress();
        String supRaw = queryIsoTpObd("0900");
        Set<Integer> sup = ObdVehicleInfo.parseSupportedInfoTypes(supRaw);
        boolean hasBitmap = !sup.isEmpty();

        String vin = "";
        ObdVehicleInfo.FieldState vinState;
        if (hasBitmap && !sup.contains(0x02)) {
            vinState = ObdVehicleInfo.FieldState.UNSUPPORTED;
        } else {
            String raw = queryIsoTpObd("0902");
            if (raw == null) {
                vinState = ObdVehicleInfo.FieldState.UNAVAILABLE;
            } else if (ObdVehicleInfo.isNegativeResponse(raw)) {
                vinState = ObdVehicleInfo.isUnsupportedNegative(raw)
                        ? ObdVehicleInfo.FieldState.UNSUPPORTED : ObdVehicleInfo.FieldState.DECLINED;
            } else {
                String decoded = ObdVehicleInfo.decodeVinPayload(raw);
                if (decoded != null) {
                    vin = decoded;
                    vinState = ObdVehicleInfo.FieldState.OK;
                } else {
                    vinState = ObdVehicleInfo.FieldState.INVALID;
                }
            }
        }

        List<String> calIds = Collections.emptyList();
        ObdVehicleInfo.FieldState calState;
        if (hasBitmap && !sup.contains(0x04)) {
            calState = ObdVehicleInfo.FieldState.UNSUPPORTED;
        } else {
            String raw = queryIsoTpObd("0904");
            if (raw == null) {
                calState = ObdVehicleInfo.FieldState.UNAVAILABLE;
            } else if (ObdVehicleInfo.isNegativeResponse(raw)) {
                calState = ObdVehicleInfo.isUnsupportedNegative(raw)
                        ? ObdVehicleInfo.FieldState.UNSUPPORTED : ObdVehicleInfo.FieldState.DECLINED;
            } else {
                List<String> decoded = ObdVehicleInfo.decodeCalIdsPayload(raw);
                if (decoded != null) {
                    calIds = decoded;
                    calState = ObdVehicleInfo.FieldState.OK;
                } else {
                    calState = ObdVehicleInfo.FieldState.INVALID;
                }
            }
        }

        List<String> cvns = Collections.emptyList();
        ObdVehicleInfo.FieldState cvnState;
        if (hasBitmap && !sup.contains(0x06)) {
            cvnState = ObdVehicleInfo.FieldState.UNSUPPORTED;
        } else {
            String raw = queryIsoTpObd("0906");
            if (raw == null) {
                cvnState = ObdVehicleInfo.FieldState.UNAVAILABLE;
            } else if (ObdVehicleInfo.isNegativeResponse(raw)) {
                cvnState = ObdVehicleInfo.isUnsupportedNegative(raw)
                        ? ObdVehicleInfo.FieldState.UNSUPPORTED : ObdVehicleInfo.FieldState.DECLINED;
            } else {
                List<String> decoded = ObdVehicleInfo.decodeCvnsPayload(raw);
                if (decoded != null) {
                    cvns = decoded;
                    cvnState = ObdVehicleInfo.FieldState.OK;
                } else {
                    cvnState = ObdVehicleInfo.FieldState.INVALID;
                }
            }
        }

        ObdVehicleInfo.IptData ipt = null;
        ObdVehicleInfo.FieldState iptState = ObdVehicleInfo.FieldState.UNSUPPORTED;
        boolean tryDieselIpt = !hasBitmap || sup.contains(0x0B);
        boolean trySparkIpt = !hasBitmap || sup.contains(0x08);
        if (tryDieselIpt) {
            String raw = queryIsoTpObd("090B");
            if (raw != null && !ObdVehicleInfo.isNegativeResponse(raw)) {
                ObdVehicleInfo.IptData d = ObdVehicleInfo.decodeIptPayload(raw, true);
                if (d != null) {
                    ipt = d;
                    iptState = ObdVehicleInfo.FieldState.OK;
                } else {
                    iptState = ObdVehicleInfo.FieldState.INVALID;
                }
            } else if (raw != null) {
                iptState = ObdVehicleInfo.isUnsupportedNegative(raw)
                        ? ObdVehicleInfo.FieldState.UNSUPPORTED : ObdVehicleInfo.FieldState.DECLINED;
            } else {
                iptState = ObdVehicleInfo.FieldState.UNAVAILABLE;
            }
        }
        if (ipt == null && trySparkIpt) {
            String raw = queryIsoTpObd("0908");
            if (raw != null && !ObdVehicleInfo.isNegativeResponse(raw)) {
                ObdVehicleInfo.IptData d = ObdVehicleInfo.decodeIptPayload(raw, false);
                if (d != null) {
                    ipt = d;
                    iptState = ObdVehicleInfo.FieldState.OK;
                } else {
                    iptState = ObdVehicleInfo.FieldState.INVALID;
                }
            } else if (raw != null && iptState == ObdVehicleInfo.FieldState.UNSUPPORTED) {
                iptState = ObdVehicleInfo.isUnsupportedNegative(raw)
                        ? ObdVehicleInfo.FieldState.UNSUPPORTED : ObdVehicleInfo.FieldState.DECLINED;
            } else if (raw == null && (!tryDieselIpt || iptState == ObdVehicleInfo.FieldState.UNSUPPORTED)) {
                iptState = ObdVehicleInfo.FieldState.UNAVAILABLE;
            }
        }

        vehicleInfoReport = new ObdVehicleInfo.Report(
                ts, source, sup, vin, vinState, calIds, calState, cvns, cvnState, ipt, iptState);
        publish(vehicleInfoReport.text);
        if (!vehicleInfoReport.hasAnyData()) {
            return "Mode 09 ECU info unavailable from " + source + ".";
        }
        return vehicleInfoReport.headline() + ". Read-only Mode 09 check complete.";
    }

    private String runBatteryTest(BitSet first) throws IOException {
        String ts = timestamp();
        boolean hasRpm = first != null && first.get(Parameter.RPM.pid);
        BatteryTest test = new BatteryTest(ts);
        long startMs = System.currentTimeMillis();
        int maxSamples = 120; // ~30 s at 4 Hz (stops early when user taps Stop)
        publish("Battery & Alternator Test started…\nKeep ignition ON for 3 s, then start engine to measure cranking dip & charging.");

        for (int i = 0; i < maxSamples && !cancel.cancelled(); i++) {
            String voltsRaw;
            try {
                voltsRaw = query("ATRV");
            } catch (IOException e) {
                // Finalize captured samples on mid-query cancellation instead of dropping the report (#41).
                if (cancel.cancelled() && test.sampleCount() > 0) break;
                throw e;
            }
            double v = BatteryTest.parseVoltage(voltsRaw);
            double rpm = -1.0;
            if (hasRpm && !cancel.cancelled()) {
                try {
                    String rpmHex = read("010C", 2).get(source);
                    if (rpmHex != null && rpmHex.length() == 4) {
                        rpm = Integer.parseInt(rpmHex, 16) / 4.0;
                    }
                } catch (Failure ignored) {
                    // During starter cranking the Engine ECU may momentarily drop off CAN; keep logging ATRV!
                } catch (IOException e) {
                    if (cancel.cancelled() && test.sampleCount() > 0) {
                        if (!Double.isNaN(v)) {
                            long elapsed = sleeper != null ? (i * 250L) : (System.currentTimeMillis() - startMs);
                            test.record(elapsed, v, -1.0);
                        }
                        break;
                    }
                    throw e;
                }
            }
            long elapsed = sleeper != null ? (i * 250L) : (System.currentTimeMillis() - startMs);
            if (!Double.isNaN(v)) {
                test.record(elapsed, v, rpm);
                BatteryTest.Report liveRep = test.buildReport(true);
                emitBattery(liveRep);
                publish(liveRep.text);
            }
            if (cancel.cancelled()) break;
            if (i + 1 < maxSamples) {
                try { sleepMs(250L); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); break; }
            }
        }

        BatteryTest.Report finalRep = test.buildReport(false);
        emitBattery(finalRep);
        publish(finalRep.text);
        return finalRep.summary;
    }

    private String clearModuleDtcs(BitSet first) throws IOException {
        if (clearRequest == null) {
            preflightRefused = true;
            throw new Failure("No target module selected for DTC clear.");
        }
        String ts = timestamp();
        heading = heading.replace("ECU " + source, "OBD " + source) + "\nClear DTCs · " + clearRequest.moduleName + " · " + ts;
        publish("Checking engine and road speed…");
        if (!"7E8".equals(source) || !first.get(Parameter.RPM.pid) || !first.get(Parameter.SPEED.pid)) {
            preflightRefused = true;
            throw new Failure("Expected engine response missing. Clear DTCs skipped.");
        }
        if (!"0000".equals(read("010C", 2).get(source)) || !"00".equals(read("010D", 1).get(source))) {
            preflightRefused = true;
            throw new Failure("Zero RPM and zero speed required. Clear DTCs skipped.");
        }

        if (clearRequest.engineObd) {
            // Physically address Engine ECU (7E0 -> 7E8) so Mode 04 does not broadcast to TCM/other ECUs (#40).
            if (!configurePhysicalObdAddress()) {
                preflightRefused = true;
                throw new Failure("Adapter rejected physical Engine addressing for Mode 04. Clear skipped so other ECUs are not affected.");
            }
            publish("Sending OBD-II Mode 04 (Clear/Reset Emissions DTCs) to Engine ECU " + source + "…");
            String raw = query("04");
            String assembled = IsoTp.assembleOrRaw(raw, source, "04");

            boolean accepted = assembled != null && assembled.startsWith("44");
            boolean pendingLost = IsoTp.isPending(assembled);
            boolean silenceLost = (assembled == null);
            boolean definitiveReject = !accepted && !pendingLost && !silenceLost;

            if (definitiveReject) {
                String msg = "Engine ECU declined Mode 04 clear (" + assembled + "). Trouble codes were NOT cleared.";
                publish(msg);
                return msg;
            }

            String lostReason = pendingLost
                    ? "response pending (" + assembled + ") without final confirmation"
                    : "no response received";
            if (accepted) {
                publish("Engine ECU accepted Mode 04 (44). Re-reading Mode 03 / 07 / 0A to verify…");
            } else {
                publish("Engine Mode 04 outcome unknown (" + lostReason + "). Re-reading Mode 03 / 07 / 0A safely…");
            }

            String monitorDetail = "";
            if (first.get(Parameter.MONITORS.pid)) {
                try {
                    String monRaw = read(Parameter.MONITORS.query, Parameter.MONITORS.size).get(source);
                    if (monRaw != null) monitorDetail = Parameter.MONITORS.decode(monRaw);
                } catch (Failure ignored) {}
            }
            StoredCodes.Result stored = StoredCodes.decodeMode(query("03"), source, "03");
            StoredCodes.Result pending = StoredCodes.decodeMode(query("07"), source, "07");
            StoredCodes.Result permanent = StoredCodes.decodeMode(query("0A"), source, "0A");
            MultiEcuScan.ModuleResult engineAfter = buildEngineDtcResult(monitorDetail, stored, pending, permanent);

            StringBuilder rep = new StringBuilder();
            rep.append("Clear Trouble Codes · Engine ECU (OBD-II ").append(source).append(")\n")
               .append("Command · Mode 04 → ").append(accepted ? "44 (accepted)" : "UNKNOWN (" + lostReason + ")").append('\n');
            if (accepted) {
                rep.append("Note · MIL, freeze-frame data, and readiness monitors have been reset.\n");
            }
            rep.append("\nPost-clear verification · ").append(engineAfter.detail);
            for (EtacsDtc.Entry e : engineAfter.dtcs) {
                rep.append("\n• ").append(e.formatLine());
                if (!e.hint.isEmpty()) rep.append("\n    Check: ").append(e.hint);
            }
            publish(rep.toString());

            boolean anyFailed = stored.failed() || pending.failed() || permanent.failed();
            boolean allConfirmed = stored.confirmed() && pending.confirmed() && permanent.confirmed();
            String prefix = accepted
                    ? "Engine ECU accepted Mode 04"
                    : "Engine Mode 04 outcome unknown (" + lostReason + ")";

            if (!engineAfter.dtcs.isEmpty()) {
                String rem = engineAfter.dtcs.size() + (engineAfter.dtcs.size() == 1 ? " code remains" : " codes remain");
                if (anyFailed) return prefix + ", " + rem + " (partial read-back error).";
                return prefix + ", " + rem + ".";
            }
            if (anyFailed) {
                return prefix + ", but post-clear verification had a read error (" + summarizeObdModes(stored, pending, permanent, true) + ").";
            }
            if (accepted && allConfirmed) {
                return "Engine OBD-II trouble codes cleared and verified (0 remaining).";
            }
            // Report acceptance separately from partial read-back coverage (#63).
            return prefix + ": " + summarizeObdModes(stored, pending, permanent, true) + ".";
        }

        MultiEcuScan scanner = new MultiEcuScan(this::query, this::queryCleanup, this::publish);
        MultiEcuScan.ClearResult res = scanner.clearModuleDtcs(
                clearRequest.moduleName, clearRequest.txId, clearRequest.rxId, clearRequest.preferUds);
        publish(res.reportText);
        return res.summary;
    }

    private String runAdapterBench() {
        String ts = timestamp();
        heading = "ELM327 Adapter Bench";
        try {
            publish("Resetting adapter and profiling local AT capabilities & latency…");
            Etacs.Exchange benchLink = cmd -> {
                changed = true;
                return query(cmd);
            };
            adapterProfileReport = AdapterProfiler.run(benchLink, this::queryCleanup, ts, System::currentTimeMillis);
            publish(adapterProfileReport.text);
            if (!adapterProfileReport.resetConfirmed) {
                return adapterProfileReport.headline
                        + ". Adapter reset could not be confirmed; power-cycle the adapter after use.";
            }
            return adapterProfileReport.headline + ".";
        } catch (IOException e) {
            if (cancel.cancelled()) return "Check cancelled.";
            String suffix = (changed && !atPrompt)
                    ? " Adapter reset could not be confirmed; power-cycle the adapter after use."
                    : " Reconnect and retry.";
            return "Interrupted or invalid reply at " + current + "." + suffix;
        }
    }

    private String runReadinessAssist(BitSet first, String page0) throws IOException {
        String ts = timestamp();
        discover(page0);
        ReadinessAssistant assistant = new ReadinessAssistant(ts);
        publish("Emissions Drive-Cycle & Readiness Assistant started…\nPolling Mode 01 01 monitors and drive conditions.");

        while (!cancel.cancelled()) {
            ObdReadiness.MonitorStatus monStatus = null;
            int warmups = -1, distClear = -1, distMil = -1, coolant = Integer.MIN_VALUE, speed = -1;
            double rpm = -1.0;
            try {
                if (first != null && first.get(Parameter.MONITORS.pid)) {
                    String monRaw = read(Parameter.MONITORS.query, Parameter.MONITORS.size).get(source);
                    if (monRaw != null) monStatus = ObdReadiness.decodeMonitors(monRaw);
                }
                if (supported.get(Parameter.WARMUPS.pid)) {
                    String raw = read(Parameter.WARMUPS.query, Parameter.WARMUPS.size).get(source);
                    if (raw != null && raw.length() == 2) warmups = Integer.parseInt(raw, 16);
                }
                if (supported.get(Parameter.DISTANCE.pid)) {
                    String raw = read(Parameter.DISTANCE.query, Parameter.DISTANCE.size).get(source);
                    if (raw != null && raw.length() == 4) distClear = Integer.parseInt(raw, 16);
                }
                if (supported.get(Parameter.DISTANCE_MIL.pid)) {
                    String raw = read(Parameter.DISTANCE_MIL.query, Parameter.DISTANCE_MIL.size).get(source);
                    if (raw != null && raw.length() == 4) distMil = Integer.parseInt(raw, 16);
                }
                if (supported.get(Parameter.COOLANT.pid)) {
                    String raw = read(Parameter.COOLANT.query, Parameter.COOLANT.size).get(source);
                    if (raw != null && raw.length() == 2) coolant = Integer.parseInt(raw, 16) - 40;
                }
                if (supported.get(Parameter.SPEED.pid)) {
                    String raw = read(Parameter.SPEED.query, Parameter.SPEED.size).get(source);
                    if (raw != null && raw.length() == 2) speed = Integer.parseInt(raw, 16);
                }
                if (supported.get(Parameter.RPM.pid)) {
                    String raw = read(Parameter.RPM.query, Parameter.RPM.size).get(source);
                    if (raw != null && raw.length() == 4) rpm = Integer.parseInt(raw, 16) / 4.0;
                }
            } catch (Failure f) {
                if (cancel.cancelled() && assistant.pollCount() > 0) break;
                ReadinessAssistant.Report stopped = assistant.buildReport(false, f.getMessage());
                emitReadinessAssist(stopped);
                publish(stopped.text);
                throw f;
            } catch (IOException e) {
                if (cancel.cancelled()) break;
                String reason = "Interrupted or invalid reply at " + current + ".";
                ReadinessAssistant.Report stopped = assistant.buildReport(false, reason);
                emitReadinessAssist(stopped);
                publish(stopped.text);
                throw e;
            }
            ObdReadiness.Report rdSnap = new ObdReadiness.Report(
                    ts, source, monStatus,
                    new ObdReadiness.FreezeDtcReply(ObdReadiness.FreezeFrameState.UNAVAILABLE, "", ""),
                    Collections.emptyList());
            assistant.update(rdSnap, warmups, distClear, distMil, coolant, speed, rpm);
            ReadinessAssistant.Report liveRep = assistant.buildReport(true);
            emitReadinessAssist(liveRep);
            publish(liveRep.text);
            if (cancel.cancelled()) break;
            try { sleepMs(1500L); }
            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); break; }
        }
        ReadinessAssistant.Report finalRep = assistant.buildReport(false,
                cancel.cancelled() ? "Stopped by user." : "");
        emitReadinessAssist(finalRep);
        publish(finalRep.text);
        return "Readiness assistant stopped. " + finalRep.headline + ".";
    }

    private String checkStationaryPair(String rpmRaw, String speedRaw, String stageLabel) {
        if (rpmRaw == null || speedRaw == null) {
            return stageLabel + ": RPM or vehicle speed reading from ECU " + source
                    + " was unavailable (0 rpm and 0 km/h required). Multi-ECU CAN scan skipped.";
        }
        if (!"0000".equals(rpmRaw) || !"00".equals(speedRaw)) {
            String rpmDesc = rpmRaw.matches("[0-9A-Fa-f]{4}") ? Parameter.RPM.decode(rpmRaw) : rpmRaw;
            String spdDesc = speedRaw.matches("[0-9A-Fa-f]{2}") ? Parameter.SPEED.decode(speedRaw) : speedRaw;
            return stageLabel + ": vehicle motion or running engine detected (" + rpmDesc + ", " + spdDesc
                    + "; 0 rpm and 0 km/h required). Multi-ECU CAN scan skipped.";
        }
        return null;
    }

    private String recheckStationaryBeforeModuleScan() throws IOException {
        if (!"7E8".equals(source)) {
            return "Pre-scan stationary recheck failed: unexpected engine ECU " + source + ". Multi-ECU CAN scan skipped.";
        }
        String rpmNow;
        String spdNow;
        try {
            rpmNow = read("010C", 2).get(source);
            spdNow = read("010D", 1).get(source);
        } catch (Failure f) {
            return "Pre-scan stationary recheck failed (" + f.getMessage() + "). Multi-ECU CAN scan skipped.";
        }
        return checkStationaryPair(rpmNow, spdNow, "Pre-scan stationary recheck failed");
    }

    private String runInspectionReport(BitSet first, String page0) throws IOException {
        String ts = timestamp();
        heading = heading.replace("ECU " + source, "OBD " + source) + "\nComplete Vehicle Inspection · " + ts;
        publish("Step 1/4 · Checking stationary safety (0 RPM, 0 km/h)…");
        if (!"7E8".equals(source) || !first.get(Parameter.RPM.pid) || !first.get(Parameter.SPEED.pid)) {
            throw new Failure("Expected ASX engine response missing. Inspection report skipped.");
        }
        if (!"0000".equals(read("010C", 2).get(source)) || !"00".equals(read("010D", 1).get(source))) {
            throw new Failure("Zero RPM and zero speed required. Inspection report skipped.");
        }

        publish("Step 1/4 · Reading Engine Sensor Snapshot…");
        discover(page0);
        readValues(Mode.SNAPSHOT);

        // Stop immediately if snapshot contradicted the initial stationary check (#71).
        String snapReason = checkStationaryPair(lastSnapshotRpmRaw, lastSnapshotSpeedRaw, "Stopped after snapshot");
        if (snapReason != null) {
            inspectionReport = new InspectionReport.Report(
                    ts, InspectionReport.APP_VERSION, null, null, null, lastTelemetry,
                    lastSnapshotReceived, lastSnapshotExpected, lastSnapshotPartial, snapReason,
                    adapterInfo, supportedPidHexList());
            publish(inspectionReport.text);
            return inspectionReport.headline + ". " + snapReason;
        }

        MultiEcuScan.ModuleResult engine = null;
        try {
            if (cancel.cancelled()) return "Check cancelled.";
            publish("Step 2/4 · Reading Emissions Readiness & Freeze Frame…");
            readReadinessAndFreeze(first);

            if (cancel.cancelled()) return "Check cancelled.";
            publish("Step 3/4 · Reading Mode 09 ECU Info (VIN, CALID, CVN, IPT)…");
            readVehicleInfo();

            if (cancel.cancelled()) return "Check cancelled.";
            publish("Step 4/4 · Reading Engine OBD-II & verifying stationary state before CAN module scan…");
            engine = queryEngineModule(first);

            // Recheck RPM and speed from Engine ECU 7E8 immediately before opening CAN module sessions (#71).
            String preScanReason = recheckStationaryBeforeModuleScan();
            if (preScanReason != null) {
                healthReport = new MultiEcuScan.Report(ts, Collections.singletonList(engine), true, preScanReason);
                inspectionReport = new InspectionReport.Report(
                        ts, InspectionReport.APP_VERSION, vehicleInfoReport, healthReport, readinessReport, lastTelemetry,
                        lastSnapshotReceived, lastSnapshotExpected, lastSnapshotPartial, preScanReason,
                        adapterInfo, supportedPidHexList());
                publish(inspectionReport.text);
                return inspectionReport.headline + ". " + preScanReason;
            }
        } catch (IOException e) {
            if (cancel.cancelled()) throw e;
            // Retain all completed inspection steps in an exportable partial report without sending further commands (#95).
            String reason = "Interrupted or invalid reply at " + current + ".";
            if (engine != null && healthReport == null) {
                healthReport = new MultiEcuScan.Report(ts, Collections.singletonList(engine), true, reason);
            }
            inspectionReport = new InspectionReport.Report(
                    ts, InspectionReport.APP_VERSION, vehicleInfoReport, healthReport, readinessReport, lastTelemetry,
                    lastSnapshotReceived, lastSnapshotExpected, lastSnapshotPartial, reason,
                    adapterInfo, supportedPidHexList());
            publish(inspectionReport.text);
            return inspectionReport.headline + ". " + reason + " Reconnect and retry.";
        }

        publish("Step 4/4 · Scanning all Mitsubishi CAN modules…");
        MultiEcuScan scanner = new MultiEcuScan(this::query, this::queryCleanup, this::publish);
        try {
            healthReport = scanner.run(engine, ts);
        } catch (IOException e) {
            if (cancel.cancelled()) throw e;
            String reason = "Interrupted or invalid reply at " + current + ".";
            healthReport = scanner.partialReport(ts, reason);
        }

        inspectionReport = new InspectionReport.Report(
                ts, InspectionReport.APP_VERSION, vehicleInfoReport, healthReport, readinessReport, lastTelemetry,
                lastSnapshotReceived, lastSnapshotExpected, lastSnapshotPartial, "",
                adapterInfo, supportedPidHexList());
        publish(inspectionReport.text);
        return inspectionReport.headline
                + (inspectionReport.partial ? ". Partial inspection report." : ". Inspection report complete.");
    }

    private static boolean isFastTripPid(Parameter p) {
        switch (p) {
            case SPEED:
            case RPM:
            case INTAKE_PRESSURE:
            case LOAD:
            case THROTTLE:
            case FLOW:
            case RAIL:
            case EGR:
            case EGR_ERROR:
            case FUEL_RATE:
            case PEDAL_D:
            case RELATIVE:
            case TIMING_ADV:
                return true;
            default:
                return false;
        }
    }

    private enum PollStatus { OK, NO_DATA, BUS_OFF, ECU_REFUSED, INVALID_FRAME }

    private static final class PollReply {
        final PollStatus status;
        final String hex;

        PollReply(PollStatus status, String hex) {
            this.status = status;
            this.hex = hex;
        }
    }

    /**
     * Mode 01 PID reader for continuous trip recording that preserves distinct outcomes
     * (OK, NO_DATA, BUS_OFF, ECU_REFUSED, INVALID_FRAME) so explicit ECU declines are never
     * misclassified as ignition-OFF silence (#103).
     */
    private PollReply readTripPid(String command, int count) throws IOException {
        String sourceHex = null;
        boolean sawNoData = false;
        boolean sawBusOff = false;
        boolean sawOtherEcu = false;
        boolean sawSourcePending = false;
        boolean sawSourceRefused = false;
        for (String line : query(command).split("[\\r\\n]+")) {
            String s = line.replaceAll("\\s+", "");
            if (s.startsWith(command)) s = s.substring(command.length());
            if (s.startsWith("SEARCHING...")) s = s.substring(12);
            if (s.isEmpty()) continue;
            if (s.equals("NODATA")) { sawNoData = true; continue; }
            if (s.matches("UNABLETOCONNECT|CANERROR|BUSERROR")) { sawBusOff = true; continue; }
            if (!s.matches("7E[89A-F][0-9A-F]+")) {
                return new PollReply(PollStatus.INVALID_FRAME, null);
            }
            String ecu = s.substring(0, 3), hex = s.substring(3);
            if (hex.length() == 17 && hex.startsWith("8")) hex = hex.substring(1);
            // #211: Skip non-target ECUs BEFORE format validation so secondary-ECU frames (e.g. 7E9)
            // never discard a valid target response or trigger INVALID_FRAME.
            if (!ecu.equals(source)) {
                sawOtherEcu = true;
                continue;
            }
            if (hex.startsWith("037F01") && (hex.length() == 8 || hex.length() == 16)) {
                if (hex.startsWith("037F0178")) {
                    sawSourcePending = true;
                    continue;
                }
                sawSourceRefused = true;
                continue;
            }
            int end = 6 + count * 2;
            if ((hex.length() != end && hex.length() != 16)
                    || !hex.startsWith("0" + (count + 2) + "41" + command.substring(2))) {
                return new PollReply(PollStatus.INVALID_FRAME, null);
            }
            String value = hex.substring(6, end);
            if (sourceHex != null && !sourceHex.equals(value)) {
                return new PollReply(PollStatus.INVALID_FRAME, null);
            }
            sourceHex = value;
        }
        if (sourceHex != null) {
            if (sawNoData || sawBusOff) return new PollReply(PollStatus.INVALID_FRAME, null);
            return new PollReply(PollStatus.OK, sourceHex);
        }
        if (sawSourceRefused) return new PollReply(PollStatus.ECU_REFUSED, null);
        if (sawBusOff) return new PollReply(PollStatus.BUS_OFF, null);
        if (sawNoData || sawOtherEcu || sawSourcePending) return new PollReply(PollStatus.NO_DATA, null);
        return new PollReply(PollStatus.INVALID_FRAME, null);
    }

    private String runTripRecorder(BitSet first, String page0) throws IOException {
        publish("Discovering all supported Mode 01 PIDs for continuous trip recording…");
        discover(page0);

        List<Parameter> fastTier = new ArrayList<>();
        List<Parameter> slowTier = new ArrayList<>();
        for (Parameter p : Parameter.values()) {
            if (!supported.get(p.pid)) continue;
            if (isFastTripPid(p)) fastTier.add(p);
            else slowTier.add(p);
        }
        if (fastTier.isEmpty() && !slowTier.isEmpty()) {
            fastTier.addAll(slowTier);
            slowTier.clear();
        }
        if (fastTier.isEmpty()) {
            throw new Failure("No supported Mode 01 sensor PIDs discovered. Trip recording skipped.");
        }

        long startWallMs = nowMs();
        long startMonoMs = monoMs();
        String startIso = TripRecorder.formatIso(startWallMs);
        TripRecorder recorder = new TripRecorder(startWallMs, startMonoMs, startIso, InspectionReport.APP_VERSION);
        String prof = (tripProfileKey == null || tripProfileKey.isEmpty()) ? ("OBD " + source) : tripProfileKey;
        // Start with UNKNOWN fuel type; explicit Mode 01 01 monitor sets DIESEL or PETROL (#105).
        recorder.setMetadata(adapterInfo, prof, tripMaskedVin, supportedPidHexList(), TripRecorder.FuelType.UNKNOWN, false);

        Map<Parameter, String> cachedSlowDecoded = new LinkedHashMap<>();
        Map<Parameter, Boolean> cachedSlowWarn = new HashMap<>();
        Map<Parameter, Long> cachedSlowAcquiredMonoMs = new HashMap<>();
        String cachedVolts = null;
        boolean cachedVoltsWarn = false;
        long cachedVoltsAcquiredMonoMs = -1L;
        Integer cachedBaroKpa = null;
        long cachedBaroAcquiredMonoMs = -1L;
        Parameter lastResponsiveSlowPid = null;
        long lastSlowPollMonoMs = startMonoMs - SLOW_TIER_INTERVAL_MS - 1L;
        long firstSilentMonoMs = -1L;
        int silentCycles = 0;
        int errorCycles = 0;
        String stopReason = "Stopped by user";
        int sampleIndex = 0;

        try {
            while (!cancel.cancelled() && !isTimedOut()) {
                long cycleWallMs = nowMs();
                long cycleMonoMs = monoMs();
                String ts = TripRecorder.formatIso(cycleWallMs);
                boolean pollSlow = (sampleIndex == 0) || ((cycleMonoMs - lastSlowPollMonoMs) >= SLOW_TIER_INTERVAL_MS);

                int obdReplies = 0;
                int ecuRefusals = 0;
                int invalidFrames = 0;
                Integer mapKpa = null;
                boolean freshVoltsThisCycle = false;

                // Poll adapter voltage on slow-tier cadence while ECU is awake (ATRV is local to ELM327; not counted as ECU reply).
                if (pollSlow && silentCycles == 0) {
                    String volts = query("ATRV");
                    if (Probe.VOLTS.matcher(volts).matches()) {
                        cachedVolts = volts;
                        double v = Double.parseDouble(volts.substring(0, volts.length() - 1).trim());
                        cachedVoltsWarn = v < 12.0 || v > 15.0;
                        cachedVoltsAcquiredMonoMs = cycleMonoMs;
                        freshVoltsThisCycle = true;
                    } else {
                        cachedVolts = null;
                        cachedVoltsWarn = false;
                        cachedVoltsAcquiredMonoMs = -1L;
                    }
                }

                // 1. Fast-tier OBD Mode 01 PIDs (every cycle)
                Map<Parameter, String> fastDecoded = new LinkedHashMap<>();
                Map<Parameter, Boolean> fastWarn = new HashMap<>();
                for (Parameter p : fastTier) {
                    if (cancel.cancelled() || isTimedOut()) break;
                    PollReply pr = readTripPid(p.query, p.size);
                    if (pr.status == PollStatus.OK && pr.hex != null) {
                        obdReplies++;
                        int rawVal = (int) Long.parseLong(pr.hex, 16);
                        String dec = p.decode(pr.hex);
                        boolean iw = false;
                        if (p == Parameter.INTAKE_PRESSURE) {
                            mapKpa = rawVal;
                        } else if (p == Parameter.MODULE) {
                            iw = rawVal < 12000 || rawVal > 15000;
                        } else if (p == Parameter.COOLANT) {
                            iw = (rawVal - 40) >= 102;
                        } else if (p == Parameter.MONITORS) {
                            iw = ((rawVal >>> 24) & 128) != 0;
                            if (sampleIndex == 0) recorder.setStartMilSummary(dec);
                            recorder.setEndMilSummary(dec);
                        } else if (p == Parameter.BAROMETER) {
                            cachedBaroKpa = Integer.valueOf(rawVal);
                            cachedBaroAcquiredMonoMs = cycleMonoMs;
                        }
                        SensorAlerts.Alert al = SensorAlerts.evaluate(cardLabel(p), dec);
                        if (al.level == SensorAlerts.Level.WARN || al.level == SensorAlerts.Level.CRITICAL) iw = true;
                        fastDecoded.put(p, dec);
                        fastWarn.put(p, Boolean.valueOf(iw));
                    } else {
                        if (p == Parameter.BAROMETER) {
                            cachedBaroKpa = null;
                            cachedBaroAcquiredMonoMs = -1L;
                        }
                        if (pr.status == PollStatus.ECU_REFUSED) {
                            ecuRefusals++;
                        } else if (pr.status == PollStatus.INVALID_FRAME) {
                            invalidFrames++;
                        }
                    }
                }
                if (cancel.cancelled() || isTimedOut()) break;

                // 2. Slow-tier OBD Mode 01 PIDs (first cycle + every ~5 s).
                //    When fast PIDs are silent, probe a previously responsive slow PID independently (and
                //    again before declaring ignition OFF); if it answers, poll remaining slow PIDs too (#129).
                Set<Parameter> freshSlowThisCycle = new HashSet<>();
                boolean preIgnitionOffSlowCheck = (obdReplies == 0 && ecuRefusals == 0 && invalidFrames == 0
                        && !slowTier.isEmpty()
                        && (silentCycles + 1) >= IGNITION_OFF_MIN_SILENT_CYCLES
                        && firstSilentMonoMs >= 0L
                        && (cycleMonoMs - firstSilentMonoMs) >= IGNITION_OFF_TIMEOUT_MS);
                if (!slowTier.isEmpty() && (pollSlow || preIgnitionOffSlowCheck)) {
                    boolean silentProbeOnly = (obdReplies == 0 && sampleIndex > 0);
                    List<Parameter> slowToQuery;
                    if (silentProbeOnly) {
                        Parameter probePid = lastResponsiveSlowPid != null ? lastResponsiveSlowPid : slowTier.get(0);
                        slowToQuery = new ArrayList<>(slowTier.size());
                        slowToQuery.add(probePid);
                        for (Parameter sp : slowTier) {
                            if (sp != probePid) slowToQuery.add(sp);
                        }
                    } else {
                        slowToQuery = slowTier;
                    }
                    boolean probeReplied = false;
                    for (int si = 0; si < slowToQuery.size(); si++) {
                        Parameter p = slowToQuery.get(si);
                        if (cancel.cancelled() || isTimedOut()) break;
                        PollReply pr = readTripPid(p.query, p.size);
                        if (pr.status == PollStatus.OK && pr.hex != null) {
                            obdReplies++;
                            probeReplied = true;
                            lastResponsiveSlowPid = p;
                            int rawVal = (int) Long.parseLong(pr.hex, 16);
                            String dec = p.decode(pr.hex);
                            boolean iw = false;
                            if (p == Parameter.MODULE) {
                                iw = rawVal < 12000 || rawVal > 15000;
                            } else if (p == Parameter.COOLANT) {
                                iw = (rawVal - 40) >= 102;
                            } else if (p == Parameter.MONITORS) {
                                iw = ((rawVal >>> 24) & 128) != 0;
                                if (sampleIndex == 0) recorder.setStartMilSummary(dec);
                                recorder.setEndMilSummary(dec);
                            } else if (p == Parameter.BAROMETER) {
                                cachedBaroKpa = Integer.valueOf(rawVal);
                                cachedBaroAcquiredMonoMs = cycleMonoMs;
                            }
                            SensorAlerts.Alert al = SensorAlerts.evaluate(cardLabel(p), dec);
                            if (al.level == SensorAlerts.Level.WARN || al.level == SensorAlerts.Level.CRITICAL) iw = true;
                            cachedSlowDecoded.put(p, dec);
                            cachedSlowWarn.put(p, Boolean.valueOf(iw));
                            cachedSlowAcquiredMonoMs.put(p, Long.valueOf(cycleMonoMs));
                            freshSlowThisCycle.add(p);
                        } else {
                            // Failed scheduled refresh: invalidate cached reading & dependent Boost immediately (#100).
                            cachedSlowDecoded.remove(p);
                            cachedSlowWarn.remove(p);
                            cachedSlowAcquiredMonoMs.remove(p);
                            if (p == Parameter.BAROMETER) {
                                cachedBaroKpa = null;
                                cachedBaroAcquiredMonoMs = -1L;
                            }
                            if (pr.status == PollStatus.ECU_REFUSED) ecuRefusals++;
                            else if (pr.status == PollStatus.INVALID_FRAME) invalidFrames++;
                            if (silentProbeOnly && !probeReplied) {
                                // Targeted silence probe also got no reply; stop probing remaining slow PIDs this cycle.
                                break;
                            }
                        }
                    }
                    lastSlowPollMonoMs = cycleMonoMs;
                }
                if (cancel.cancelled() || isTimedOut()) break;

                // 3. Smart Ignition-OFF vs ECU-refusal handling (#103, #129, #134):
                //    - Genuine silence (NO_DATA / BUS_OFF only) advances the monotonic 10 s ignition-OFF timer.
                //    - Explicit ECU refusals (7F 01 xx) or invalid frames NEVER claim Ignition OFF.
                //    - Valid 0 RPM / 0 km/h (AS&G) or any responsive slow PID counts as obdReplies > 0 and keeps recording cleanly.
                if (obdReplies == 0) {
                    if (ecuRefusals > 0 || invalidFrames > 0) {
                        firstSilentMonoMs = -1L;
                        silentCycles = 0;
                        errorCycles++;
                        String errNote = ecuRefusals > 0
                                ? "ECU declined queried OBD PIDs"
                                : "Unexpected OBD reply format";
                        publish("Trip warning · " + errNote + " (attempt " + errorCycles + "/3)…");
                        if (errorCycles >= 3) {
                            stopReason = errNote;
                            break;
                        }
                    } else {
                        errorCycles = 0;
                        silentCycles++;
                        if (firstSilentMonoMs < 0L) firstSilentMonoMs = cycleMonoMs;
                        long silentMs = Math.max(0L, cycleMonoMs - firstSilentMonoMs);
                        publish("Trip paused · ECU silent (" + (silentMs / 1000L) + "s / "
                                + (IGNITION_OFF_TIMEOUT_MS / 1000L) + "s) — auto-stopping if ignition is OFF…");
                        if (silentCycles >= IGNITION_OFF_MIN_SILENT_CYCLES && silentMs >= IGNITION_OFF_TIMEOUT_MS) {
                            stopReason = "Ignition OFF detected (ECU silent for " + (silentMs / 1000L) + " s)";
                            break;
                        }
                    }
                    try { sleepMs(1000); }
                    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); break; }
                    continue;
                }
                firstSilentMonoMs = -1L;
                silentCycles = 0;
                errorCycles = 0;
                sampleIndex++;

                // Barometric pressure is valid only when recently acquired and not invalidated by a failed refresh (#100).
                boolean baroValid = cachedBaroKpa != null
                        && cachedBaroAcquiredMonoMs >= 0L
                        && (cycleMonoMs - cachedBaroAcquiredMonoMs) <= (SLOW_TIER_INTERVAL_MS * 2L);
                boolean voltsHeldValid = cachedVolts != null
                        && cachedVoltsAcquiredMonoMs >= 0L
                        && (cycleMonoMs - cachedVoltsAcquiredMonoMs) <= (SLOW_TIER_INTERVAL_MS * 2L);

                // Assemble:
                //  - recordItems: ONLY freshly acquired measurements + valid derived Boost (prevents stale channel counts & repeat alerts, #100)
                //  - displayItems: fresh + intentionally held valid slow-tier channels for live dashboard display
                List<TelemetryItem> recordItems = new ArrayList<>();
                List<TelemetryItem> displayItems = new ArrayList<>();
                boolean voltageWarn = false;
                if (freshVoltsThisCycle && cachedVolts != null) {
                    TelemetryItem vi = new TelemetryItem("Adapter voltage", cachedVolts, "Power", cachedVoltsWarn);
                    recordItems.add(vi);
                    displayItems.add(vi);
                    voltageWarn |= cachedVoltsWarn;
                } else if (voltsHeldValid) {
                    displayItems.add(new TelemetryItem("Adapter voltage", cachedVolts, "Power", cachedVoltsWarn));
                    voltageWarn |= cachedVoltsWarn;
                }

                boolean boostAdded = false;
                for (Parameter p : fastTier) {
                    String dec = fastDecoded.get(p);
                    if (dec != null) {
                        Boolean w = fastWarn.get(p);
                        TelemetryItem item = new TelemetryItem(cardLabel(p), dec, cardGroup(p), w != null && w.booleanValue());
                        recordItems.add(item);
                        displayItems.add(item);
                    }
                    if (!boostAdded && mapKpa != null && baroValid && p == Parameter.INTAKE_PRESSURE) {
                        boostAdded = true;
                        String boostText = formatBoost(mapKpa.intValue(), cachedBaroKpa.intValue());
                        SensorAlerts.Alert bal = SensorAlerts.evaluate("Boost (gauge)", boostText);
                        boolean bw = bal.level == SensorAlerts.Level.WARN || bal.level == SensorAlerts.Level.CRITICAL;
                        TelemetryItem bi = new TelemetryItem("Boost (gauge)", boostText, "Air & Turbo", bw);
                        recordItems.add(bi);
                        displayItems.add(bi);
                    }
                }
                for (Parameter p : slowTier) {
                    String dec = cachedSlowDecoded.get(p);
                    Long acq = cachedSlowAcquiredMonoMs.get(p);
                    boolean validSlow = dec != null && acq != null
                            && (cycleMonoMs - acq.longValue()) <= (SLOW_TIER_INTERVAL_MS * 2L);
                    if (validSlow) {
                        Boolean w = cachedSlowWarn.get(p);
                        boolean isWarn = w != null && w.booleanValue();
                        TelemetryItem item = new TelemetryItem(cardLabel(p), dec, cardGroup(p), isWarn);
                        displayItems.add(item);
                        if (freshSlowThisCycle.contains(p)) {
                            recordItems.add(item);
                        }
                        if (p == Parameter.MODULE) voltageWarn |= isWarn;
                    }
                }
                if (!boostAdded && mapKpa != null && baroValid) {
                    String boostText = formatBoost(mapKpa.intValue(), cachedBaroKpa.intValue());
                    SensorAlerts.Alert bal = SensorAlerts.evaluate("Boost (gauge)", boostText);
                    boolean bw = bal.level == SensorAlerts.Level.WARN || bal.level == SensorAlerts.Level.CRITICAL;
                    TelemetryItem bi = new TelemetryItem("Boost (gauge)", boostText, "Air & Turbo", bw);
                    recordItems.add(bi);
                    displayItems.add(bi);
                }

                TripRecorder.GpsFix gps = gpsProvider != null ? gpsProvider.latestFix() : null;
                TripRecorder.LiveState liveRaw = recorder.record(cycleWallMs, cycleMonoMs, ts, recordItems, gps);
                TripRecorder.LiveState liveDisplay = new TripRecorder.LiveState(
                        liveRaw.running, liveRaw.elapsedMs, liveRaw.totalSamples, liveRaw.gpsFixCount,
                        liveRaw.distanceKm, liveRaw.currentSpeedKmh, liveRaw.hasSpeed,
                        liveRaw.currentRpm, liveRaw.hasRpm,
                        liveRaw.gpsStatus, liveRaw.latestAlert, liveRaw.alertCount, displayItems);
                emitTripUpdate(liveDisplay);
                emitTelemetry(new TelemetryFrame(sampleIndex, ts, true, true, voltageWarn, displayItems));
                publish("Trip recording · " + liveDisplay.notificationLine() + "\nSamples: " + liveDisplay.totalSamples
                        + " · GPS fixes: " + liveDisplay.gpsFixCount + " · Alerts: " + liveDisplay.alertCount);

                if (cancel.cancelled() || isTimedOut()) break;
                try { sleepMs(250); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); break; }
            }
        } catch (IOException e) {
            if (isTimedOut()) {
                stopReason = "Communication timeout (adapter prompt missing)";
            } else if (cancel.cancelled()) {
                stopReason = "Stopped by user";
            } else {
                stopReason = "Bluetooth connection lost (ignition off or adapter disconnected)";
            }
        } catch (SecurityException e) {
            stopReason = "Bluetooth permission revoked during recording";
        }

        if (isTimedOut() && "Stopped by user".equals(stopReason)) {
            stopReason = "Communication timeout (adapter prompt missing)";
        }

        long endWallMs = nowMs();
        long endMonoMs = monoMs();
        tripSummary = recorder.buildSummary(stopReason, endWallMs, endMonoMs, TripRecorder.formatIso(endWallMs));
        publish("Trip finished · " + tripSummary.headline() + "\nStop reason: " + stopReason
                + "\nSamples: " + tripSummary.totalSamples + " · GPS fixes: " + tripSummary.gpsFixCount);
        // Never claim "Trip saved" here before TripSessionHost actually persists the file (#97).
        return "Trip finished: " + tripSummary.headline() + " (" + stopReason + ")";
    }

    private String runEnhancedEngine(EnhancedEngineScan.ProbeScope scope) throws IOException {
        String ts = timestamp();
        EnhancedEngineScan scanner = new EnhancedEngineScan(
                this::query, this::queryCleanup, display,
                () -> cancel.cancelled() || isTimedOut(),
                sleeper, this::monoMs);
        scanner.setUpdateListener(report -> {
            enhancedEngineReport = report;
            EnhancedEngineScan.UpdateListener l = enhancedEngineListener;
            if (l != null) l.onUpdate(report);
        });
        enhancedEngineReport = scanner.run(scope, ts, adapterInfo, tripMaskedVin);
        return enhancedEngineReport.scope.title + ": " + enhancedEngineReport.headline() + ".";
    }

    private String runEtacsLiveData(BitSet first, EtacsLiveData.ScanMode scanMode) throws IOException {
        publish("Checking engine and road speed…");
        if (!"7E8".equals(source) || first == null || !first.get(Parameter.RPM.pid) || !first.get(Parameter.SPEED.pid)) {
            throw new Failure("Expected ASX engine response missing. ETACS / body scan skipped.");
        }
        if (!"0000".equals(read("010C", 2).get(source)) || !"00".equals(read("010D", 1).get(source))) {
            throw new Failure("Zero RPM and zero speed required. ETACS / body scan skipped.");
        }
        String ts = timestamp();
        EtacsLiveData scanner = new EtacsLiveData(
                this::query, this::queryCleanup, display,
                () -> cancel.cancelled() || isTimedOut(),
                sleeper, this::monoMs);
        scanner.setUpdateListener(report -> {
            etacsLiveReport = report;
            EtacsLiveData.UpdateListener l = etacsLiveListener;
            if (l != null) l.onUpdate(report);
        });
        etacsLiveReport = scanner.run(scanMode, ts, adapterInfo, tripMaskedVin);
        return etacsLiveReport.mode.title + ": " + etacsLiveReport.headline() + ".";
    }

    private long nowMs() {
        return clock != null ? clock.nowMs() : System.currentTimeMillis();
    }

    private long monoMs() {
        if (monotonicClock != null) return monotonicClock.elapsedMs();
        if (clock != null) return clock.nowMs();
        return System.nanoTime() / 1_000_000L;
    }

    private void sleepMs(long ms) throws InterruptedException {
        if (sleeper != null) {
            sleeper.pause(ms);
        } else {
            Thread.sleep(ms);
        }
    }

    private void emitTelemetry(TelemetryFrame frame) {
        lastTelemetry = frame;
        TelemetryListener listener = telemetryListener;
        if (listener != null) listener.onFrame(frame);
    }

    private void emitBattery(BatteryTest.Report report) {
        batteryReport = report;
        BatteryListener listener = batteryListener;
        if (listener != null) listener.onBatteryUpdate(report);
    }

    private void emitReadinessAssist(ReadinessAssistant.Report report) {
        readinessAssistReport = report;
        ReadinessAssistListener listener = readinessAssistListener;
        if (listener != null) listener.onReadinessUpdate(report);
    }

    private void emitTripUpdate(TripRecorder.LiveState state) {
        TripListener listener = tripListener;
        if (listener != null) listener.onTripUpdate(state);
    }
}
