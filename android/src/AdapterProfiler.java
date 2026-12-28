package app.asx.adaptercheck;

import java.io.IOException;
import java.util.*;

/**
 * Pure-JVM ELM327 Capability & Latency Profiler.
 * Exercises only local ELM327 AT commands (sends ZERO frames onto the vehicle CAN bus)
 * to measure round-trip command latency and grade whether an adapter supports
 * Diagnostics (read-only) and Safe ETACS Writing (manual ISO-TP + flow control).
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
        final String headline;
        final String text;

        Report(String timestamp, String adapterVersion, String deviceDescription, String voltage,
               List<ProbeStep> steps, long minLatencyMs, long avgLatencyMs, long maxLatencyMs,
               Grade diagGrade, Grade writeGrade,
               List<String> missingForDiag, List<String> missingForWrite) {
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
            this.headline = buildHeadline();
            this.text = buildText();
        }

        private String buildHeadline() {
            return "Diag: " + gradeLabel(diagGrade)
                    + " · ETACS Write: " + gradeLabel(writeGrade)
                    + " · Avg " + avgLatencyMs + " ms";
        }

        private String buildText() {
            StringBuilder sb = new StringBuilder();
            sb.append("ELM327 Capability & Latency Profile\n");
            if (!timestamp.isEmpty()) sb.append("Timestamp · ").append(timestamp).append('\n');
            sb.append("Firmware · ").append(adapterVersion.isEmpty() ? "Unknown" : adapterVersion).append('\n');
            if (!deviceDescription.isEmpty()) sb.append("Device · ").append(deviceDescription).append('\n');
            if (!voltage.isEmpty()) sb.append("Voltage · ").append(voltage).append('\n');
            sb.append(String.format(Locale.ROOT, "Latency · min %d ms · avg %d ms · max %d ms\n",
                    minLatencyMs, avgLatencyMs, maxLatencyMs));
            sb.append("Diagnostics grade · ").append(gradeLabel(diagGrade));
            if (!missingForDiag.isEmpty()) {
                sb.append(" (failed: ").append(join(missingForDiag)).append(')');
            }
            sb.append("\nSafe ETACS write grade · ").append(gradeLabel(writeGrade));
            if (!missingForWrite.isEmpty()) {
                sb.append(" (missing: ").append(join(missingForWrite)).append(')');
            }
            if (writeGrade != Grade.READY) {
                sb.append("\nNote · This adapter rejected one or more required ISO-TP framing/flow-control commands (common on cheap ELM327 v2.1 clones). Use for read-only checks only; do not attempt ETACS coding writes.");
            }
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

    private static final class Spec {
        final String command;
        final String purpose;
        final boolean expectOk;
        final boolean requiredForDiag;
        final boolean requiredForWrite;

        Spec(String command, String purpose, boolean expectOk, boolean requiredForDiag, boolean requiredForWrite) {
            this.command = command;
            this.purpose = purpose;
            this.expectOk = expectOk;
            this.requiredForDiag = requiredForDiag;
            this.requiredForWrite = requiredForWrite;
        }
    }

    private static final List<Spec> SPECS = Collections.unmodifiableList(Arrays.asList(
            new Spec("ATI", "Firmware ID", false, true, true),
            new Spec("AT@1", "Device description", false, false, false),
            new Spec("ATRV", "Battery voltage sense", false, true, true),
            new Spec("ATAL", "Allow long (>7 byte) messages", true, true, true),
            new Spec("ATST32", "Fast scan timeout (200 ms)", true, true, false),
            new Spec("ATSTFF", "Max write timeout (1 s)", true, false, true),
            new Spec("ATSH620", "Set CAN TX header (ETACS)", true, true, true),
            new Spec("ATCRA504", "Set CAN RX filter (ETACS)", true, true, true),
            new Spec("ATCAF0", "Raw ISO-TP TX framing", true, false, true),
            new Spec("ATCAF1", "Restore CAN auto-formatting", true, true, true),
            new Spec("ATR0", "Disable reply wait (multi-frame TX)", true, false, true),
            new Spec("ATR1", "Restore reply reception", true, true, true),
            new Spec("ATFCSH620", "ISO-TP flow-control TX header", true, false, true),
            new Spec("ATFCSD300000", "ISO-TP flow-control CTS data", true, false, true),
            new Spec("ATFCSM1", "ISO-TP flow-control user mode", true, false, true),
            new Spec("ATD", "Reset adapter defaults", true, true, true)
    ));

    private AdapterProfiler() {}

    static Report run(Etacs.Exchange link, String timestamp) throws IOException {
        return run(link, timestamp, System::currentTimeMillis);
    }

    static Report run(Etacs.Exchange link, String timestamp, Clock clock) throws IOException {
        Clock clk = clock == null ? System::currentTimeMillis : clock;
        List<ProbeStep> steps = new ArrayList<>();
        String version = "";
        String desc = "";
        String volts = "";
        long minMs = Long.MAX_VALUE;
        long maxMs = 0L;
        long sumMs = 0L;
        boolean needCleanup = false;

        try {
            for (Spec spec : SPECS) {
                if ("ATCAF0".equals(spec.command) || "ATR0".equals(spec.command) || "ATSH620".equals(spec.command)) {
                    needCleanup = true;
                }
                long t0 = clk.nowMs();
                String raw = link.query(spec.command);
                long dt = Math.max(0L, clk.nowMs() - t0);
                String clean = compactReply(raw);
                boolean ok = evaluateReply(spec, clean);
                if ("ATI".equals(spec.command) && ok) version = clean;
                if ("AT@1".equals(spec.command) && ok) desc = clean;
                if ("ATRV".equals(spec.command) && ok) volts = clean;
                if ("ATD".equals(spec.command) && ok) needCleanup = false;
                steps.add(new ProbeStep(spec.command, spec.purpose, spec.requiredForDiag, spec.requiredForWrite, ok, dt, clean));
                if (dt < minMs) minMs = dt;
                if (dt > maxMs) maxMs = dt;
                sumMs += dt;
            }
        } finally {
            if (needCleanup) {
                try { link.query("ATCAF1"); } catch (IOException ignored) {}
                try { link.query("ATR1"); } catch (IOException ignored) {}
                try { link.query("ATD"); } catch (IOException ignored) {}
            }
        }

        List<String> missDiag = new ArrayList<>();
        List<String> missWrite = new ArrayList<>();
        boolean atiOk = false;
        for (ProbeStep s : steps) {
            if ("ATI".equals(s.command)) atiOk = s.ok;
            if (s.requiredForDiag && !s.ok) missDiag.add(s.command);
            if (s.requiredForWrite && !s.ok) missWrite.add(s.command);
        }

        Grade diagGrade = !atiOk ? Grade.NOT_READY
                : (missDiag.isEmpty() ? Grade.READY : Grade.LIMITED);
        Grade writeGrade = (diagGrade == Grade.READY && missWrite.isEmpty())
                ? Grade.READY : Grade.NOT_READY;

        long avgMs = steps.isEmpty() ? 0L : Math.round((double) sumMs / steps.size());
        long finalMin = steps.isEmpty() ? 0L : minMs;
        return new Report(timestamp, version, desc, volts, steps, finalMin, avgMs, maxMs,
                diagGrade, writeGrade, missDiag, missWrite);
    }

    private static boolean evaluateReply(Spec spec, String clean) {
        if (clean.isEmpty()) return false;
        String upper = clean.toUpperCase(Locale.ROOT);
        if (upper.equals("?") || upper.contains("ERROR")) return false;
        if (spec.expectOk) {
            return upper.equals("OK") || upper.endsWith(" OK") || upper.startsWith("OK ");
        }
        if ("ATRV".equals(spec.command)) {
            return Probe.VOLTS.matcher(clean).matches();
        }
        return !upper.equals("NO DATA");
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
