package app.asx.adaptercheck;

import java.util.*;

/**
 * Pure-JVM Emissions Drive-Cycle & Readiness Assistant.
 * Polls Mode 01 01 readiness monitors alongside warm-ups / distance since DTC clear
 * and live Coolant / Speed / RPM, highlighting Incomplete → Ready transitions live
 * and giving practical Mitsubishi / EOBD drive-cycle guidance per incomplete monitor.
 */
final class ReadinessAssistant {
    static final class Report {
        final String timestamp;
        final boolean running;
        final int pollCount;
        final ObdReadiness.Report latestReadiness;
        final List<String> newlyCompleted;
        final int warmupsSinceClear;    // -1 if unavailable
        final int distanceSinceClearKm; // -1 if unavailable
        final int distanceMilKm;        // -1 if unavailable
        final int coolantC;             // Integer.MIN_VALUE if unavailable
        final int speedKmh;             // -1 if unavailable
        final double rpm;               // -1 if unavailable
        final String headline;
        final String text;

        Report(String timestamp, boolean running, int pollCount, ObdReadiness.Report latestReadiness,
               List<String> newlyCompleted, int warmupsSinceClear, int distanceSinceClearKm,
               int distanceMilKm, int coolantC, int speedKmh, double rpm) {
            this.timestamp = timestamp == null ? "" : timestamp;
            this.running = running;
            this.pollCount = pollCount;
            this.latestReadiness = latestReadiness;
            this.newlyCompleted = newlyCompleted == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(newlyCompleted));
            this.warmupsSinceClear = warmupsSinceClear;
            this.distanceSinceClearKm = distanceSinceClearKm;
            this.distanceMilKm = distanceMilKm;
            this.coolantC = coolantC;
            this.speedKmh = speedKmh;
            this.rpm = rpm;
            this.headline = buildHeadline();
            this.text = buildText();
        }

        Report stopped() {
            if (!running) return this;
            return new Report(timestamp, false, pollCount, latestReadiness, newlyCompleted,
                    warmupsSinceClear, distanceSinceClearKm, distanceMilKm, coolantC, speedKmh, rpm);
        }

        boolean allReady() {
            return latestReadiness != null && latestReadiness.statusAvailable
                    && !latestReadiness.milOn && latestReadiness.incompleteCount == 0
                    && latestReadiness.readyCount > 0;
        }

        private String buildHeadline() {
            if (latestReadiness == null || !latestReadiness.statusAvailable) {
                return running ? "Waiting for Mode 01 01 readiness…" : "Readiness monitor status unavailable";
            }
            String base = latestReadiness.readyCount + " Ready · " + latestReadiness.incompleteCount + " Incomplete";
            if (!newlyCompleted.isEmpty()) {
                base += " · +" + newlyCompleted.size() + " just completed!";
            }
            if (latestReadiness.milOn) {
                base += " · MIL ON";
            }
            return base;
        }

        private String buildText() {
            StringBuilder sb = new StringBuilder();
            sb.append("Emissions Drive-Cycle & Readiness Assistant\n");
            sb.append("Status · ").append(running ? "LIVE MONITORING" : "STOPPED")
              .append(" (").append(pollCount).append(pollCount == 1 ? " poll" : " polls").append(")\n");
            if (latestReadiness != null && latestReadiness.statusAvailable) {
                sb.append("Ignition · ").append(latestReadiness.compression ? "Compression (Diesel)" : "Spark (Petrol)")
                  .append(" · MIL ").append(latestReadiness.milOn ? "ON" : "OFF")
                  .append(" (").append(latestReadiness.dtcCount).append(" DTCs)\n");
                sb.append("Monitors · ").append(latestReadiness.readyCount).append(" Ready · ")
                  .append(latestReadiness.incompleteCount).append(" Incomplete\n");
            } else {
                sb.append("Monitors · Mode 01 01 status unavailable\n");
            }

            List<String> drive = new ArrayList<>();
            if (warmupsSinceClear >= 0) drive.add("Warm-ups since clear: " + warmupsSinceClear);
            if (distanceSinceClearKm >= 0) drive.add("Distance since clear: " + distanceSinceClearKm + " km");
            if (distanceMilKm > 0) drive.add("Distance with MIL on: " + distanceMilKm + " km");
            if (!drive.isEmpty()) {
                sb.append("Since clear · ");
                for (int i = 0; i < drive.size(); i++) {
                    if (i > 0) sb.append(" · ");
                    sb.append(drive.get(i));
                }
                sb.append('\n');
            }

            List<String> live = new ArrayList<>();
            if (coolantC != Integer.MIN_VALUE) live.add("Coolant " + coolantC + " °C");
            if (speedKmh >= 0) live.add("Speed " + speedKmh + " km/h");
            if (rpm >= 0.0) live.add(String.format(Locale.ROOT, "RPM %.0f", rpm));
            if (!live.isEmpty()) {
                sb.append("Live drive · ");
                for (int i = 0; i < live.size(); i++) {
                    if (i > 0) sb.append(" · ");
                    sb.append(live.get(i));
                }
                sb.append('\n');
            }

            if (!newlyCompleted.isEmpty()) {
                sb.append("\nNewly completed this session:");
                for (String m : newlyCompleted) sb.append("\n✓ ").append(m);
                sb.append('\n');
            }

            if (latestReadiness != null && latestReadiness.statusAvailable) {
                List<ObdReadiness.Monitor> incomplete = new ArrayList<>();
                for (ObdReadiness.Monitor m : latestReadiness.monitors) {
                    if (m.available && !m.complete) incomplete.add(m);
                }
                if (incomplete.isEmpty()) {
                    sb.append("\nAll supported readiness monitors are READY for emissions inspection.");
                } else {
                    sb.append("\nIncomplete monitors & drive-cycle tips:");
                    for (ObdReadiness.Monitor m : incomplete) {
                        sb.append("\n• ").append(m.name).append(" — ").append(driveCycleTip(m.name));
                    }
                }
            }
            return sb.toString();
        }
    }

    private final String timestamp;
    private final Set<String> initiallyIncomplete = new LinkedHashSet<>();
    private final Set<String> newlyCompleted = new LinkedHashSet<>();
    private boolean baselineCaptured;
    private int pollCount;
    private ObdReadiness.Report latestReadiness;
    private int warmupsSinceClear = -1;
    private int distanceSinceClearKm = -1;
    private int distanceMilKm = -1;
    private int coolantC = Integer.MIN_VALUE;
    private int speedKmh = -1;
    private double rpm = -1.0;

    ReadinessAssistant(String timestamp) {
        this.timestamp = timestamp == null ? "" : timestamp;
    }

    void update(ObdReadiness.Report readiness, int warmups, int distClearKm, int distMilKm,
                int coolantC, int speedKmh, double rpm) {
        pollCount++;
        if (readiness != null) {
            this.latestReadiness = readiness;
            if (readiness.statusAvailable) {
                if (!baselineCaptured) {
                    baselineCaptured = true;
                    for (ObdReadiness.Monitor m : readiness.monitors) {
                        if (m.available && !m.complete) {
                            initiallyIncomplete.add(m.name);
                        }
                    }
                } else {
                    for (ObdReadiness.Monitor m : readiness.monitors) {
                        if (m.available && m.complete && initiallyIncomplete.contains(m.name)) {
                            newlyCompleted.add(m.name);
                        }
                    }
                }
            }
        }
        if (warmups >= 0) this.warmupsSinceClear = warmups;
        if (distClearKm >= 0) this.distanceSinceClearKm = distClearKm;
        if (distMilKm >= 0) this.distanceMilKm = distMilKm;
        if (coolantC != Integer.MIN_VALUE) this.coolantC = coolantC;
        if (speedKmh >= 0) this.speedKmh = speedKmh;
        if (rpm >= 0.0) this.rpm = rpm;
    }

    int pollCount() { return pollCount; }

    Report buildReport(boolean running) {
        return new Report(timestamp, running, pollCount, latestReadiness,
                new ArrayList<>(newlyCompleted), warmupsSinceClear, distanceSinceClearKm,
                distanceMilKm, coolantC, speedKmh, rpm);
    }

    static String driveCycleTip(String monitorName) {
        if (monitorName == null) return "Complete a warm steady-speed drive cycle.";
        String n = monitorName.toLowerCase(Locale.ROOT);
        if (n.contains("pm filter") || n.contains("dpf")) {
            return "Warm engine (>75 °C), then drive 15–25 min at steady 70–100 km/h (2,000–2,500 rpm) so differential pressure & regen checks complete.";
        }
        if (n.contains("egr") || n.contains("vvt")) {
            return "Warm engine, accelerate smoothly to 60–90 km/h, cruise 3–5 min, then coast in gear off-throttle for 5–10 s.";
        }
        if (n.contains("boost")) {
            return "Warm engine, perform several smooth mid-load accelerations (2,000–3,000 rpm) followed by steady cruise.";
        }
        if (n.contains("nmhc") || n.contains("catalyst")) {
            return "Warm engine thoroughly and cruise steadily at 70–90 km/h for 5–10 min without sudden throttle swings.";
        }
        if (n.contains("nox") || n.contains("scr")) {
            return "Sustained highway cruise at steady speed with warm exhaust (>250 °C).";
        }
        if (n.contains("exhaust gas") || n.contains("oxygen") || n.contains("o2")) {
            return "Idle 2 min after cold start, then steady cruise at 60–80 km/h for 5 min with light decel coasting.";
        }
        if (n.contains("evap")) {
            return "Fuel tank 25–75% full; requires a cold-soak start and gentle city/highway drive.";
        }
        if (n.contains("misfire") || n.contains("fuel") || n.contains("comprehensive")) {
            return "Continuous monitor — typically completes within minutes of normal idling and light driving.";
        }
        return "Warm engine (>75 °C) and complete a mixed city + steady highway drive cycle.";
    }
}
