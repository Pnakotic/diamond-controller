package app.asx.adaptercheck;

import java.io.IOException;
import java.util.*;

/**
 * Pure-JVM ELM327 Capability & Latency Profiler.
 * Exercises only local ELM327 AT commands (sends ZERO frames onto the vehicle CAN bus)
 * using the same mandatory local setup commands and identity validation as live VehicleCheck
 * and Etacs sessions.
 */
final class AdapterProfiler {
    interface Clock { long nowMs(); }

    enum Grade { READY, LIMITED, NOT_READY }

    static final class ProbeStep {
        final String command;
        final String purpose;
        final boolean requiredForDiag;
        final boolean requiredForWrite;
        final boolean ok;
        final long latencyMs;
        final String reply;

        ProbeStep(String command, String purpose, boolean requiredForDiag, boolean requiredForWrite,
                  boolean ok, long latencyMs, String reply) {
            this.command = command;
            this.purpose = purpose;
            this.requiredForDiag = requiredForDiag;
            this.requiredForWrite = requiredForWrite;
            this.ok = ok;
            this.latencyMs = Math.max(0L, latencyMs);
            this.reply = reply == null ? "" : reply;
        }
    }

    static final class Report {
        final String timestamp;
        final String adapterVersion;
        final String deviceDescription;
        final String voltage;
        final List<ProbeStep> steps;
        final long minLatencyMs;
        final long avgLatencyMs;
        final long maxLatencyMs;
        final Grade diagGrade;
        final Grade writeGrade;
        final List<String> missingForDiag;
        final List<String> missingForWrite;
        final boolean resetConfirmed;
        final String headline;
        final String text;

        Report(String timestamp, String adapterVersion, String deviceDescription, String voltage,
               List<ProbeStep> steps, long minLatencyMs, long avgLatencyMs, long maxLatencyMs,
               Grade diagGrade, Grade writeGrade,
               List<String> missingForDiag, List<String> missingForWrite) {
            this(timestamp, adapterVersion, deviceDescription, voltage, steps, minLatencyMs, avgLatencyMs, maxLatencyMs,
                    diagGrade, writeGrade, missingForDiag, missingForWrite, true);
        }

        Report(String timestamp, String adapterVersion, String deviceDescription, String voltage,
               List<ProbeStep> steps, long minLatencyMs, long avgLatencyMs, long maxLatencyMs,
               Grade diagGrade, Grade writeGrade,
               List<String> missingForDiag, List<String> missingForWrite, boolean resetConfirmed) {
            this.timestamp = timestamp == null ? "" : timestamp;
            this.adapterVersion = adapterVersion == null ? "" : adapterVersion;
            this.deviceDescription = deviceDescription == null ? "" : deviceDescription;
            this.voltage = voltage == null ? "" : voltage;
            this.steps = Collections.unmodifiableList(new ArrayList<>(steps));
            this.minLatencyMs = minLatencyMs;
            this.avgLatencyMs = avgLatencyMs;
            this.maxLatencyMs = maxLatencyMs;
            this.diagGrade = diagGrade;
            this.writeGrade = writeGrade;
            this.missingForDiag = Collections.unmodifiableList(new ArrayList<>(missingForDiag));
            this.missingForWrite = Collections.unmodifiableList(new ArrayList<>(missingForWrite));
            this.resetConfirmed = resetConfirmed;
            this.headline = buildHeadline();
            this.text = buildText();
        }

        private String buildHeadline() {
            String base = "Local Diag: " + gradeLabel(diagGrade)
                    + " · Local ETACS Write: " + gradeLabel(writeGrade)
                    + " · Avg " + avgLatencyMs + " ms";
            if (!resetConfirmed) base += " · reset unconfirmed";
            return base;
        }

        private String buildText() {
            StringBuilder sb = new StringBuilder();
            sb.append("ELM327 Local Capability & Latency Profile\n");
            if (!timestamp.isEmpty()) sb.append("Timestamp · ").append(timestamp).append('\n');
            sb.append("Firmware · ").append(adapterVersion.isEmpty() ? "Unrecognised / unavailable" : adapterVersion).append('\n');
            if (!deviceDescription.isEmpty()) sb.append("Device · ").append(deviceDescription).append('\n');
            if (!voltage.isEmpty()) sb.append("Voltage · ").append(voltage).append('\n');
            sb.append(String.format(Locale.ROOT, "Latency · min %d ms · avg %d ms · max %d ms\n",
                    minLatencyMs, avgLatencyMs, maxLatencyMs));
            sb.append("Local diagnostics capability · ").append(gradeLabel(diagGrade));
            if (!missingForDiag.isEmpty()) {
                sb.append(" (rejected: ").append(join(missingForDiag)).append(')');
            }
            sb.append("\nLocal ETACS write capability · ").append(gradeLabel(writeGrade));
            if (!missingForWrite.isEmpty()) {
                sb.append(" (rejected: ").append(join(missingForWrite)).append(')');
            }
            if (!resetConfirmed) {
                sb.append("\nWarning · Adapter reset (ATD) could not be confirmed. Power-cycle the adapter after use.");
            }
            if (writeGrade != Grade.READY) {
                sb.append("\nNote · This adapter rejected one or more mandatory setup/ISO-TP commands (common on cheap ELM327 v2.1 clones). Live ETACS writes will be blocked.");
            }
            sb.append("\nScope · Bench grades test local ELM327 AT command support only (zero CAN/OBD frames sent). Live sessions independently verify CAN 11/500 bus reply, battery voltage (11.5–15.5 V), stationary state, and ECU identity.");
            sb.append("\n\nAT Command Matrix:");
            for (ProbeStep s : steps) {
                sb.append("\n").append(s.ok ? "✓ " : "✗ ")
                  .append(s.command).append(" (").append(s.purpose).append(") · ")
                  .append(s.ok ? "OK" : "FAIL [\"" + s.reply + "\"]")
                  .append(" · ").append(s.latencyMs).append(" ms");
            }
            return sb.toString();
        }
    }

    static final class Spec {
        final String command;
        final String purpose;
        final boolean expectOk;
        final boolean requiredCore;
        final boolean requiredForDiag;
        final boolean requiredForWrite;

        Spec(String command, String purpose, boolean expectOk, boolean requiredCore,
             boolean requiredForDiag, boolean requiredForWrite) {
            this.command = command;
            this.purpose = purpose;
            this.expectOk = expectOk;
            this.requiredCore = requiredCore;
            this.requiredForDiag = requiredForDiag;
            this.requiredForWrite = requiredForWrite;
        }
    }

    static final List<Spec> SPECS = buildSpecs();

    private static List<Spec> buildSpecs() {
        List<Spec> list = new ArrayList<>();
        // Initialization commands shared with VehicleCheck.SETUP (ATD, ATE0, ATM0 first so echo/memory are off).
        list.add(new Spec("ATD", "Initial reset to defaults", true, true, true, true));
        list.add(new Spec("ATE0", "Disable command echo", true, true, true, true));
        list.add(new Spec("ATM0", "Disable protocol memory", true, true, true, true));
        // Identity & supply voltage (same validation as Probe).
        list.add(new Spec("ATI", "Recognised adapter firmware ID", false, true, true, true));
        list.add(new Spec("AT@1", "Device description (optional)", false, false, false, false));
        list.add(new Spec("ATRV", "Battery voltage sense", false, false, true, true));
        // Remaining mandatory local commands from VehicleCheck.SETUP.
        list.add(new Spec("ATTP6", "Select CAN 11/500 protocol (local)", true, true, true, true));
        list.add(new Spec("ATH1", "Enable CAN headers", true, true, true, true));
        list.add(new Spec("ATAL", "Allow long (>7 byte) messages", true, false, true, true));
        list.add(new Spec("ATST32", "Fast scan timeout (200 ms)", true, false, true, false));
        list.add(new Spec("ATSTFF", "Max write timeout (1 s)", true, false, false, true));
        // Exact mandatory ETACS / Multi-ECU channel setup commands shared with Etacs.SETUP.
        for (String cmd : Etacs.SETUP) {
            list.add(new Spec(cmd, etacsSetupPurpose(cmd), true, false, true, true));
        }
        // Raw multi-frame ISO-TP TX controls required for ETACS coding writes.
        list.add(new Spec("ATCAF0", "Raw ISO-TP TX framing", true, false, false, true));
        list.add(new Spec("ATCAF1", "Restore CAN auto-formatting", true, true, true, true));
        list.add(new Spec("ATR0", "Disable reply wait (multi-frame TX)", true, false, false, true));
        list.add(new Spec("ATR1", "Restore reply reception", true, true, true, true));
        // Final reset to restore clean default adapter state.
        list.add(new Spec("ATD", "Final reset to defaults", true, true, true, true));
        return Collections.unmodifiableList(list);
    }

    private static String etacsSetupPurpose(String cmd) {
        if ("ATSH620".equals(cmd)) return "Set CAN TX header (ETACS)";
        if ("ATCRA504".equals(cmd)) return "Set CAN RX filter (ETACS)";
        if ("ATCFC1".equals(cmd)) return "Enable ISO-TP CAN flow control";
        if ("ATFCSH620".equals(cmd)) return "ISO-TP flow-control TX header";
        if ("ATFCSD30000A".equals(cmd)) return "ISO-TP flow-control CTS data (ETACS)";
        if ("ATFCSM1".equals(cmd)) return "ISO-TP flow-control user mode";
        return "Mandatory ETACS channel setup";
    }

    private AdapterProfiler() {}

    static Report run(Etacs.Exchange link, String timestamp) throws IOException {
        return run(link, link, timestamp, System::currentTimeMillis);
    }

    static Report run(Etacs.Exchange link, String timestamp, Clock clock) throws IOException {
        return run(link, link, timestamp, clock);
    }

    static Report run(Etacs.Exchange link, Etacs.Exchange cleanupLink, String timestamp, Clock clock) throws IOException {
        Clock clk = clock == null ? System::currentTimeMillis : clock;
        List<ProbeStep> steps = new ArrayList<>();
        String version = "";
        String desc = "";
        String volts = "";
        long minMs = Long.MAX_VALUE;
        long maxMs = 0L;
        long sumMs = 0L;
        boolean formatDirty = false;
        boolean replyDirty = false;
        boolean stateDirty = false;
        boolean transportFailed = false;
        boolean resetConfirmed = false;

        try {
            for (int i = 0; i < SPECS.size(); i++) {
                Spec spec = SPECS.get(i);
                boolean isFinalReset = (i == SPECS.size() - 1) && "ATD".equals(spec.command);
                if ("ATCAF0".equals(spec.command)) formatDirty = true;
                if ("ATR0".equals(spec.command)) replyDirty = true;
                if (!"ATI".equals(spec.command) && !"AT@1".equals(spec.command) && !"ATRV".equals(spec.command)
                        && !isFinalReset) {
                    stateDirty = true;
                }

                long t0 = clk.nowMs();
                String raw;
                try {
                    raw = link.query(spec.command);
                } catch (IOException e) {
                    transportFailed = true;
                    throw e;
                }
                long dt = Math.max(0L, clk.nowMs() - t0);
                String clean = compactReply(raw);
                boolean ok = evaluateReply(spec, clean);

                if ("ATI".equals(spec.command) && ok) version = clean;
                if ("AT@1".equals(spec.command) && ok) desc = clean;
                if ("ATRV".equals(spec.command) && ok) volts = clean;
                if ("ATCAF1".equals(spec.command) && ok) formatDirty = false;
                if ("ATR1".equals(spec.command) && ok) replyDirty = false;
                if (isFinalReset) {
                    resetConfirmed = ok;
                    if (ok) {
                        stateDirty = false;
                        formatDirty = false;
                        replyDirty = false;
                    }
                }

                steps.add(new ProbeStep(spec.command, spec.purpose, spec.requiredForDiag, spec.requiredForWrite, ok, dt, clean));
                if (dt < minMs) minMs = dt;
                if (dt > maxMs) maxMs = dt;
                sumMs += dt;
            }
        } finally {
            // Only attempt cleanup when transport did NOT lose synchronization (prompt still available),
            // and strictly through the prompt-guarded cleanup channel (#79).
            if (!transportFailed && cleanupLink != null && (formatDirty || replyDirty)) {
                try {
                    if (formatDirty) {
                        cleanupLink.query("ATCAF1");
                    }
                    if (replyDirty) {
                        cleanupLink.query("ATR1");
                    }
                    if (stateDirty) {
                        String resetRaw = cleanupLink.query("ATD");
                        resetConfirmed = "OK".equals(compactReply(resetRaw).toUpperCase(Locale.ROOT));
                    }
                } catch (IOException ignored) {
                    resetConfirmed = false;
                }
            }
        }

        Set<String> missCore = new LinkedHashSet<>();
        Set<String> missDiag = new LinkedHashSet<>();
        Set<String> missWrite = new LinkedHashSet<>();
        for (int i = 0; i < steps.size(); i++) {
            ProbeStep s = steps.get(i);
            Spec spec = SPECS.get(i);
            if (!s.ok) {
                if (spec.requiredCore) missCore.add(s.command);
                if (s.requiredForDiag) missDiag.add(s.command);
                if (s.requiredForWrite) missWrite.add(s.command);
            }
        }

        Grade diagGrade = !missCore.isEmpty() ? Grade.NOT_READY
                : (missDiag.isEmpty() ? Grade.READY : Grade.LIMITED);
        Grade writeGrade = (missCore.isEmpty() && missWrite.isEmpty())
                ? Grade.READY : Grade.NOT_READY;

        long avgMs = steps.isEmpty() ? 0L : Math.round((double) sumMs / steps.size());
        long finalMin = steps.isEmpty() ? 0L : minMs;
        return new Report(timestamp, version, desc, volts, steps, finalMin, avgMs, maxMs,
                diagGrade, writeGrade, new ArrayList<>(missDiag), new ArrayList<>(missWrite), resetConfirmed);
    }

    private static boolean evaluateReply(Spec spec, String clean) {
        if (clean.isEmpty()) return false;
        String upper = clean.toUpperCase(Locale.ROOT);
        if (upper.equals("?") || upper.contains("ERROR") || upper.equals("NO DATA")
                || upper.equals("UNABLE TO CONNECT") || upper.equals("STOPPED") || upper.equals("BUS BUSY")) {
            return false;
        }
        if (spec.expectOk) {
            return "OK".equals(upper);
        }
        if ("ATI".equals(spec.command)) {
            return Probe.isRecognisedId(clean);
        }
        if ("ATRV".equals(spec.command)) {
            return Probe.VOLTS.matcher(upper).matches();
        }
        return true;
    }

    private static String compactReply(String raw) {
        if (raw == null) return "";
        String[] lines = raw.replace('\r', '\n').split("\n");
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty() || t.equals(">")) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(t);
        }
        return sb.toString();
    }

    static String gradeLabel(Grade g) {
        if (g == Grade.READY) return "READY";
        if (g == Grade.LIMITED) return "LIMITED";
        return "NOT READY";
    }

    private static String join(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(items.get(i));
        }
        return sb.toString();
    }
}
