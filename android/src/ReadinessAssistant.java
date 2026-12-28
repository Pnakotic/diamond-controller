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
        final String stopReason;
        final int pollCount;
        final ObdReadiness.Report latestReadiness;
        /** Monitors that transitioned Incomplete → Ready during this session AND are still currently Ready. */
        final List<String> newlyCompleted;
        /** All monitors that transitioned Incomplete → Ready at any point during this session (past events). */
        final List<String> pastCompletions;
        final int warmupsSinceClear;    // -1 if unavailable on latest poll
        final int distanceSinceClearKm; // -1 if unavailable on latest poll
        final int distanceMilKm;        // -1 if unavailable on latest poll
        final int coolantC;             // Integer.MIN_VALUE if unavailable on latest poll
        final int speedKmh;             // -1 if unavailable on latest poll
        final double rpm;               // -1 if unavailable on latest poll
        final String headline;
        final String verdict;
        final String text;

        Report(String timestamp, boolean running, int pollCount, ObdReadiness.Report latestReadiness,
               List<String> newlyCompleted, int warmupsSinceClear, int distanceSinceClearKm,
               int distanceMilKm, int coolantC, int speedKmh, double rpm) {
            this(timestamp, running, "", pollCount, latestReadiness, newlyCompleted, newlyCompleted,
                    warmupsSinceClear, distanceSinceClearKm, distanceMilKm, coolantC, speedKmh, rpm);
        }

        Report(String timestamp, boolean running, String stopReason, int pollCount,
               ObdReadiness.Report latestReadiness,
               List<String> newlyCompleted, List<String> pastCompletions,
               int warmupsSinceClear, int distanceSinceClearKm,
               int distanceMilKm, int coolantC, int speedKmh, double rpm) {
            this.timestamp = timestamp == null ? "" : timestamp;
            this.running = running;
            this.stopReason = running || stopReason == null ? "" : stopReason.trim();
            this.pollCount = pollCount;
            this.latestReadiness = latestReadiness;
            this.newlyCompleted = newlyCompleted == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(newlyCompleted));
            this.pastCompletions = pastCompletions == null
                    ? this.newlyCompleted
                    : Collections.unmodifiableList(new ArrayList<>(pastCompletions));
            this.warmupsSinceClear = warmupsSinceClear;
            this.distanceSinceClearKm = distanceSinceClearKm;
            this.distanceMilKm = distanceMilKm;
            this.coolantC = coolantC;
            this.speedKmh = speedKmh;
            this.rpm = rpm;
            this.verdict = computeVerdict();
            this.headline = buildHeadline();
            this.text = buildText();
        }

        Report stopped() {
            return stopped("");
        }

        Report stopped(String reason) {
            String cleanReason = reason == null ? "" : reason.trim();
            if (!running && (cleanReason.isEmpty() || cleanReason.equals(this.stopReason))) return this;
            String useReason = !this.stopReason.isEmpty() ? this.stopReason : cleanReason;
            return new Report(timestamp, false, useReason, pollCount, latestReadiness,
                    newlyCompleted, pastCompletions,
                    warmupsSinceClear, distanceSinceClearKm, distanceMilKm, coolantC, speedKmh, rpm);
        }

        /** True when at least one monitor is supported and all supported monitors are currently complete. */
        boolean allSupportedMonitorsReady() {
            return latestReadiness != null && latestReadiness.statusAvailable
                    && latestReadiness.readyCount > 0 && latestReadiness.incompleteCount == 0;
        }

        /** Single predicate shared by UI and export for inspection eligibility: all supported monitors complete AND MIL off. */
        boolean allReady() {
            return allSupportedMonitorsReady() && !latestReadiness.milOn;
        }

        /** Monitors that completed earlier in this session but are NOT currently complete. */
        List<String> regressedCompletions() {
            if (pastCompletions.isEmpty()) return Collections.emptyList();
            List<String> out = new ArrayList<>();
            for (String m : pastCompletions) {
                if (!newlyCompleted.contains(m)) out.add(m);
            }
            return Collections.unmodifiableList(out);
        }

        private String computeVerdict() {
            if (latestReadiness == null || !latestReadiness.statusAvailable) {
                return running
                        ? "Waiting for Mode 01 01 readiness status…"
                        : "Readiness monitor status unavailable.";
            }
            int supportedCount = latestReadiness.readyCount + latestReadiness.incompleteCount;
            if (supportedCount == 0) {
                return latestReadiness.milOn
                        ? "No supported readiness monitors reported and MIL is ON — not eligible for emissions inspection."
                        : "No supported readiness monitors reported by this ECU — inspection readiness cannot be confirmed.";
            }
            if (latestReadiness.incompleteCount > 0) {
                return latestReadiness.milOn
                        ? (latestReadiness.incompleteCount + " monitor(s) incomplete and MIL is ON — resolve faults and complete drive cycle.")
                        : (latestReadiness.incompleteCount + " monitor(s) still incomplete — follow drive-cycle tips below.");
            }
            if (latestReadiness.milOn) {
                return "All supported readiness monitors are complete, but MIL is ON — NOT ready for emissions inspection.";
            }
            return "All supported readiness monitors are READY and MIL is off — eligible for emissions inspection.";
        }

        private String buildHeadline() {
            if (latestReadiness == null || !latestReadiness.statusAvailable) {
                return running ? "Waiting for Mode 01 01 readiness…" : "Readiness monitor status unavailable";
            }
            int supportedCount = latestReadiness.readyCount + latestReadiness.incompleteCount;
            if (supportedCount == 0) {
                return latestReadiness.milOn ? "0 supported monitors · MIL ON" : "0 supported monitors";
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
              .append(" (").append(pollCount).append(pollCount == 1 ? " poll" : " polls").append(")");
            if (!running && !stopReason.isEmpty()) {
                sb.append(" · ").append(stopReason);
            }
            sb.append('\n');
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
            } else if (pollCount > 0) {
                sb.append("Live drive · Unavailable on latest poll\n");
            }

            if (!newlyCompleted.isEmpty()) {
                sb.append("\nNewly completed this session:");
                for (String m : newlyCompleted) sb.append("\n✓ ").append(m);
                sb.append('\n');
            }
            List<String> regressed = regressedCompletions();
            if (!regressed.isEmpty()) {
                sb.append("\nPreviously completed earlier in session (currently incomplete):");
                for (String m : regressed) sb.append("\n↺ ").append(m);
                sb.append('\n');
            }

            sb.append('\n').append(verdict);

            if (latestReadiness != null && latestReadiness.statusAvailable) {
                List<ObdReadiness.Monitor> incomplete = new ArrayList<>();
                for (ObdReadiness.Monitor m : latestReadiness.monitors) {
                    if (m.available && !m.complete) incomplete.add(m);
                }
                if (!incomplete.isEmpty()) {
                    sb.append("\n\nIncomplete monitors & drive-cycle tips:");
                    for (ObdReadiness.Monitor m : incomplete) {
                        sb.append("\n• ").append(m.name).append(" — ").append(driveCycleTip(m.name));
                    }
                }
            }
            return sb.toString();
        }
    }

    static String monitorBadge(ObdReadiness.Monitor monitor, Report report) {
        if (monitor == null || !monitor.available) return "N/A";
        // Always reflect the latest monitor state first; never show READY for an incomplete monitor (#75).
        if (!monitor.complete) return "INCOMPLETE";
        if (report != null && report.newlyCompleted.contains(monitor.name)) return "READY ✓ NEW";
        return "READY";
    }

    private final String timestamp;
    private final Set<String> seenIncomplete = new LinkedHashSet<>();
    private final Set<String> pastCompletions = new LinkedHashSet<>();
    private final Set<String> currentlyNewlyCompleted = new LinkedHashSet<>();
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
        this.latestReadiness = readiness;
        currentlyNewlyCompleted.clear();
        if (readiness != null && readiness.statusAvailable) {
            if (!baselineCaptured) {
                baselineCaptured = true;
                for (ObdReadiness.Monitor m : readiness.monitors) {
                    if (m.available && !m.complete) {
                        seenIncomplete.add(m.name);
                    }
                }
            } else {
                for (ObdReadiness.Monitor m : readiness.monitors) {
                    if (!m.available) continue;
                    if (!m.complete) {
                        seenIncomplete.add(m.name);
                    } else if (seenIncomplete.contains(m.name)) {
                        pastCompletions.add(m.name);
                        currentlyNewlyCompleted.add(m.name);
                    }
                }
            }
        }
        // Always reflect the latest poll; clear unavailable values instead of retaining stale readings (#76).
        this.warmupsSinceClear = warmups >= 0 ? warmups : -1;
        this.distanceSinceClearKm = distClearKm >= 0 ? distClearKm : -1;
        this.distanceMilKm = distMilKm >= 0 ? distMilKm : -1;
        this.coolantC = coolantC;
        this.speedKmh = speedKmh >= 0 ? speedKmh : -1;
        this.rpm = rpm >= 0.0 ? rpm : -1.0;
    }

    int pollCount() { return pollCount; }

    Report buildReport(boolean running) {
        return buildReport(running, "");
    }

    Report buildReport(boolean running, String stopReason) {
        return new Report(timestamp, running, stopReason, pollCount, latestReadiness,
                new ArrayList<>(currentlyNewlyCompleted), new ArrayList<>(pastCompletions),
                warmupsSinceClear, distanceSinceClearKm, distanceMilKm, coolantC, speedKmh, rpm);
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
