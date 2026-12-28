package app.asx.adaptercheck;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

final class VehicleCheck {
    enum Mode { ADAPTER, SNAPSHOT, LIVE, CODES, ETACS, CUSTOM, ETACS_FULL, WRITE_CUSTOM, WRITE_VARIANT, CLEAR_ETACS_DTCS }

    static final class WriteRequest {
        final String expectedPart;
        final byte[] targetData;
        final byte[] expectedBaseline;
        final boolean fullRestore;

        WriteRequest(String expectedPart, byte[] targetData) {
            this(expectedPart, targetData, null, true);
        }

        WriteRequest(String expectedPart, byte[] targetData, byte[] expectedBaseline, boolean fullRestore) {
            this.expectedPart = expectedPart == null ? "" : expectedPart.trim().toUpperCase(Locale.ROOT);
            this.targetData = targetData == null ? new byte[0] : Arrays.copyOf(targetData, targetData.length);
            this.expectedBaseline = expectedBaseline == null ? null : Arrays.copyOf(expectedBaseline, expectedBaseline.length);
            this.fullRestore = fullRestore;
        }
    }

    private static final double MIN_WRITE_VOLTS = 11.5;
    private static final double MAX_WRITE_VOLTS = 15.5;
    private static final String[] SETUP = {"ATD", "ATE0", "ATM0", "ATTP6", "ATCAF1", "ATH1"};
    private static final String[] PAGES = {"0100","0120","0140","0160","0180","01A0","01C0","01E0"};
    private static final Parameter[] LIVE = {Parameter.MODULE, Parameter.RPM, Parameter.COOLANT, Parameter.SPEED};
    private final InputStream input;
    private final OutputStream output;
    private final Probe.Display display;
    private final Probe.Cancellation cancel;
    private final WriteRequest writeRequest;
    private final Etacs.Sleeper sleeper;
    private final Etacs.BackupSink backupSink;
    private final BitSet supported = new BitSet();
    private String current, source, heading;
    private boolean changed, atPrompt, partial;
    private double adapterVolts = -1;
    private Etacs.Capture capture;
    private Etacs.WriteOutcome writeOutcome;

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

    Etacs.Capture lastCapture() { return capture; }
    Etacs.WriteOutcome lastWriteOutcome() { return writeOutcome; }

    static String timestamp() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(new Date());
    }

    private void publish(String body) { display.update(heading + "\n" + body); }

    private String query(String command) throws IOException {
        if (cancel.cancelled()) throw new InterruptedIOException();
        return exchange(command);
    }

    private String queryCleanup(String command) throws IOException {
        if (!atPrompt) throw new InterruptedIOException();
        return exchange(command);
    }

    private String exchange(String command) throws IOException {
        current = command.startsWith("2702") ? "2702" : command;
        atPrompt = false;
        output.write((command + "\r").getBytes(StandardCharsets.US_ASCII));
        output.flush();
        String reply = Probe.readReply(input, command);
        atPrompt = true;
        return reply.toUpperCase(Locale.ROOT);
    }

    private static double parseAdapterVolts(Probe.Result adapter) {
        for (Probe.Reading r : adapter.readings) {
            if ("ATRV".equals(r.command) && Probe.VOLTS.matcher(r.value).matches()) {
                try {
                    return Double.parseDouble(r.value.substring(0, r.value.length() - 1).trim());
                } catch (NumberFormatException ignored) {}
            }
        }
        return -1;
    }

    static boolean isWriteMode(Mode mode) {
        return mode == Mode.WRITE_CUSTOM || mode == Mode.WRITE_VARIANT || mode == Mode.CLEAR_ETACS_DTCS;
    }

    String run(Mode mode) {
        if (mode == Mode.ADAPTER) throw new IllegalArgumentException();
        Probe.Result adapter = Probe.run(input, output, display, cancel);
        if (cancel.cancelled()) return "Check cancelled.";
        if (!adapter.stoppedAt.isEmpty()) return adapter.summary();
        if (!adapter.recognised()) return "Unknown adapter. Vehicle check skipped.";
        heading = adapter.readings.get(0).value;
        adapterVolts = parseAdapterVolts(adapter);
        String result;
        try {
            result = execute(mode);
        } catch (Failure e) {
            result = e.getMessage();
        } catch (IOException e) {
            if (cancel.cancelled()) return "Check cancelled.";
            result = "Interrupted or invalid reply at " + current + ". Reconnect and retry.";
        }
        // Never send another command while waiting for the previous prompt.
        if (changed && atPrompt && !cancel.cancelled()) {
            try {
                if (!query("ATD").equals("OK")) result += " Power-cycle the adapter after use.";
            } catch (IOException e) {
                result += " Adapter cleanup interrupted.";
            }
        }
        return result;
    }

    private String execute(Mode mode) throws IOException {
        if (isWriteMode(mode)) {
            if (adapterVolts < MIN_WRITE_VOLTS || adapterVolts > MAX_WRITE_VOLTS) {
                String shown = adapterVolts < 0 ? "unavailable" : String.format(Locale.ROOT, "%.1f V", adapterVolts);
                throw new Failure("Battery voltage " + shown + " is outside safe write range (11.5–15.5 V). Write blocked.");
            }
        }
        publish("Preparing CAN connection…");
        for (String command : SETUP) {
            if (!query(command).equals("OK"))
                throw new Failure("Adapter setup failed at " + command + ". Vehicle check skipped.");
            changed = true;
        }
        if (!query("ATDPN").equals("6")) throw new Failure("Adapter did not confirm CAN 11/500. Check stopped.");
        Map<String,String> first = read(PAGES[0], 4);
        if (first.isEmpty()) throw new Failure("No OBD reply. Turn ignition on and retry.");
        source = first.keySet().iterator().next();
        for (String ecu : first.keySet()) {
            if (bitmap(first.get(ecu)).get(Parameter.RPM.pid)) {
                source = ecu;
                break;
            }
        }
        heading += "  ·  CAN 11/500  ·  ECU " + source;
        if (first.size() > 1) heading += "\nResponders " + first.keySet();
        if (mode == Mode.ETACS || mode == Mode.CUSTOM || mode == Mode.ETACS_FULL || isWriteMode(mode))
            return checkEtacs(bitmap(first.get(source)), mode);
        if (mode == Mode.CODES) {
            String codes = StoredCodes.decode(query("03"), source);
            publish("Stored codes · " + timestamp() + "\n" + codes);
            return codes.contains("unknown") ? "Stored codes unavailable." : "Code check complete. Nothing cleared.";
        }
        discover(first.get(source));
        return readValues(mode);
    }

    private String checkEtacs(BitSet first, Mode mode) throws IOException {
        heading = heading.replace("ECU " + source, "OBD " + source) + "\nETACS check · " + timestamp();
        publish("Checking engine and road speed…");
        if (!"7E8".equals(source) || !first.get(Parameter.RPM.pid) || !first.get(Parameter.SPEED.pid))
            throw new Failure("Expected ASX engine response missing. ETACS check skipped.");
        if (!"0000".equals(read("010C", 2).get(source)) || !"00".equals(read("010D", 1).get(source)))
            throw new Failure("Zero RPM and zero speed required. ETACS check skipped.");

        Etacs etacs = new Etacs(this::query, this::queryCleanup, this::publish, sleeper, backupSink);
        String summary;
        if (mode == Mode.ETACS_FULL) {
            summary = etacs.runFull();
        } else if (mode == Mode.WRITE_CUSTOM) {
            if (writeRequest == null) throw new Failure("No Custom coding staged.");
            writeOutcome = etacs.writeCustom(writeRequest.expectedPart, writeRequest.targetData,
                    writeRequest.expectedBaseline, writeRequest.fullRestore);
            summary = writeOutcome.summary;
        } else if (mode == Mode.WRITE_VARIANT) {
            if (writeRequest == null) throw new Failure("No Variant coding staged.");
            writeOutcome = etacs.writeVariant(writeRequest.expectedPart, writeRequest.targetData,
                    writeRequest.expectedBaseline, writeRequest.fullRestore);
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
                if (ecu.equals(source)) throw new Failure("ECU declined " + command + ".");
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
        if (!noData && replies.isEmpty()) throw new Failure("No usable response at " + command + ". Check ignition.");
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

    private String pidList() {
        StringBuilder list = new StringBuilder();
        for (int i = supported.nextSetBit(1); i >= 0; i = supported.nextSetBit(i + 1))
            list.append(String.format(Locale.ROOT, "%02X ", i));
        return "Supported PIDs · " + supported.cardinality() + "\n" + list.toString().trim();
    }

    private String readValues(Mode mode) throws IOException {
        boolean live = mode == Mode.LIVE;
        List<Parameter> selected = new ArrayList<>();
        for (Parameter p : (live ? LIVE : Parameter.values())) if (supported.get(p.pid)) selected.add(p);
        if (selected.isEmpty()) {
            publish("No matching parameters advertised.\n" + pidList());
            return "OBD reply confirmed. No matching readings.";
        }
        int sample = 0;
        while (!cancel.cancelled()) {
            StringBuilder report = new StringBuilder(live ? "Live " + (++sample) : "Snapshot");
            report.append(" · ").append(timestamp()).append('\n');
            String volts = query("ATRV");
            boolean valid = Probe.VOLTS.matcher(volts).matches();
            report.append("Adapter voltage  ").append(valid ? volts : "Unavailable").append('\n');
            boolean warn = false;
            if (valid) {
                double v = Double.parseDouble(volts.substring(0, volts.length() - 1).trim());
                warn = v < 12 || v > 15;
            }
            if (!supported.get(Parameter.MODULE.pid)) report.append("ECU voltage  Unavailable\n");
            int received = 0;
            for (Parameter p : selected) {
                String raw = read(p.query, p.size).get(source);
                if (raw != null) {
                    received++;
                    if (p == Parameter.MODULE) {
                        int mv = Integer.parseInt(raw, 16);
                        warn |= mv < 12000 || mv > 15000;
                    }
                }
                report.append(p.label).append("  ").append(raw == null ? "No data" : p.decode(raw)).append('\n');
                if (!live) publish(report.toString().trim());
            }
            if (warn) report.append("Voltage outside 12–15 V. Verify with a meter.\n");
            if (!live) report.append('\n').append(pidList());
            publish(report.toString().trim());
            if (!live || received == 0)
                return "OBD reply confirmed. " + received + " of " + selected.size() + " readings received."
                    + (partial || received < selected.size() || !valid ? " Partial results." : "");
            if (cancel.cancelled()) break;
            try { Thread.sleep(1000); }
            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); break; }
        }
        return live ? "Live stopped." : "Check cancelled.";
    }
}
