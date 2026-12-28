package app.asx.adaptercheck;

import java.util.*;

/**
 * Pure-JVM Battery, Cranking & Alternator Health Test analyzer.
 * Records high-rate voltage + RPM samples and honestly classifies:
 *  - Resting voltage (engine off, RPM == 0 before cranking)
 *  - Cranking dip minimum (voltage drop during starter engagement)
 *  - Charging / Alternator voltage (engine running, RPM >= 400)
 * Never fabricates pass grades for phases that were not actually observed.
 */
final class BatteryTest {
    enum Grade { GOOD, BORDERLINE, WEAK, OVERCHARGING, NOT_OBSERVED }

    static final class Sample {
        final long elapsedMs;
        final double volts;
        final double rpm; // -1 if RPM unavailable

        Sample(long elapsedMs, double volts, double rpm) {
            this.elapsedMs = elapsedMs;
            this.volts = volts;
            this.rpm = rpm;
        }
    }

    static final class Report {
        final String timestamp;
        final boolean running;
        final int sampleCount;
        final long durationMs;
        final double latestVolts;
        final double latestRpm;
        final double restingVolts;
        final Grade restingGrade;
        final double crankMinVolts;
        final Grade crankGrade;
        final double chargingVolts;
        final double chargingMaxVolts;
        final Grade chargingGrade;
        final List<Double> voltageSeries;
        final String summary;
        final String text;

        Report(String timestamp, boolean running, int sampleCount, long durationMs,
               double latestVolts, double latestRpm,
               double restingVolts, Grade restingGrade,
               double crankMinVolts, Grade crankGrade,
               double chargingVolts, double chargingMaxVolts, Grade chargingGrade,
               List<Double> voltageSeries) {
            this.timestamp = timestamp == null ? "" : timestamp;
            this.running = running;
            this.sampleCount = sampleCount;
            this.durationMs = durationMs;
            this.latestVolts = latestVolts;
            this.latestRpm = latestRpm;
            this.restingVolts = restingVolts;
            this.restingGrade = restingGrade;
            this.crankMinVolts = crankMinVolts;
            this.crankGrade = crankGrade;
            this.chargingVolts = chargingVolts;
            this.chargingMaxVolts = chargingMaxVolts;
            this.chargingGrade = chargingGrade;
            this.voltageSeries = Collections.unmodifiableList(new ArrayList<>(voltageSeries));
            this.summary = buildSummary();
            this.text = buildText();
        }

        boolean hasWarning() {
            return restingGrade == Grade.WEAK || restingGrade == Grade.BORDERLINE
                    || crankGrade == Grade.WEAK || crankGrade == Grade.BORDERLINE
                    || chargingGrade == Grade.WEAK || chargingGrade == Grade.BORDERLINE
                    || chargingGrade == Grade.OVERCHARGING;
        }

        Report stopped() {
            if (!running) return this;
            return new Report(timestamp, false, sampleCount, durationMs,
                    latestVolts, latestRpm,
                    restingVolts, restingGrade,
                    crankMinVolts, crankGrade,
                    chargingVolts, chargingMaxVolts, chargingGrade,
                    voltageSeries);
        }

        String headline() {
            if (sampleCount == 0) return "No voltage readings captured";
            if (running) {
                return String.format(Locale.ROOT, "Live %.2f V · %d samples (start engine to test crank & alternator)",
                        latestVolts, sampleCount);
            }
            return summary;
        }

        private String buildSummary() {
            if (sampleCount == 0) return "Battery test: no valid voltage readings.";
            List<String> parts = new ArrayList<>();
            if (restingGrade != Grade.NOT_OBSERVED) {
                parts.add(String.format(Locale.ROOT, "Rest %.2f V (%s)", restingVolts, gradeLabel(restingGrade)));
            }
            if (crankGrade != Grade.NOT_OBSERVED) {
                parts.add(String.format(Locale.ROOT, "Crank min %.2f V (%s)", crankMinVolts, gradeLabel(crankGrade)));
            }
            if (chargingGrade != Grade.NOT_OBSERVED) {
                parts.add(String.format(Locale.ROOT, "Charge %.2f V (%s)", chargingVolts, gradeLabel(chargingGrade)));
            }
            if (parts.isEmpty()) {
                return String.format(Locale.ROOT, "Latest %.2f V (%d samples)", latestVolts, sampleCount);
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.size(); i++) {
                if (i > 0) sb.append(" · ");
                sb.append(parts.get(i));
            }
            return sb.toString();
        }

        private String buildText() {
            StringBuilder sb = new StringBuilder();
            sb.append("Battery, Cranking & Alternator Test");
            if (!timestamp.isEmpty()) sb.append('\n').append(timestamp);
            sb.append(String.format(Locale.ROOT, "\nSamples · %d (%.1f s)", sampleCount, durationMs / 1000.0));
            if (sampleCount > 0) {
                sb.append(String.format(Locale.ROOT, "\nLatest reading · %.2f V", latestVolts));
                if (latestRpm >= 0) sb.append(String.format(Locale.ROOT, " · %.0f rpm", latestRpm));
            }

            sb.append("\n\n1. Resting voltage (ignition ON, engine OFF)\n   ");
            if (restingGrade == Grade.NOT_OBSERVED) {
                sb.append("Not observed (engine was already running or no confirmed 0-RPM samples captured)");
            } else {
                sb.append(String.format(Locale.ROOT, "%.2f V — %s", restingVolts, restingAdvice(restingGrade)));
            }

            sb.append("\n\n2. Cranking dip minimum (starter load)\n   ");
            if (crankGrade == Grade.NOT_OBSERVED) {
                sb.append("Not observed — start engine during test to measure cranking dip");
            } else {
                sb.append(String.format(Locale.ROOT, "%.2f V — %s", crankMinVolts, crankAdvice(crankGrade)));
            }

            sb.append("\n\n3. Charging / Alternator voltage (engine running)\n   ");
            if (chargingGrade == Grade.NOT_OBSERVED) {
                sb.append("Not observed — engine was not started during test");
            } else {
                sb.append(String.format(Locale.ROOT, "%.2f V avg (peak %.2f V) — %s",
                        chargingVolts, chargingMaxVolts, chargingAdvice(chargingGrade)));
            }
            return sb.toString();
        }
    }

    static final int MAX_SERIES_POINTS = 90;

    private final List<Sample> samples = new ArrayList<>();
    private final String timestamp;

    BatteryTest(String timestamp) {
        this.timestamp = timestamp == null ? "" : timestamp;
    }

    void record(long elapsedMs, double volts, double rpm) {
        if (Double.isNaN(volts) || volts <= 0.0 || volts > 30.0) return;
        samples.add(new Sample(Math.max(0L, elapsedMs), volts, rpm));
    }

    int sampleCount() {
        return samples.size();
    }

    Report buildReport(boolean running) {
        if (samples.isEmpty()) {
            return new Report(timestamp, running, 0, 0L, 0.0, -1.0,
                    Double.NaN, Grade.NOT_OBSERVED,
                    Double.NaN, Grade.NOT_OBSERVED,
                    Double.NaN, Double.NaN, Grade.NOT_OBSERVED,
                    Collections.emptyList());
        }

        // First find if/when engine started running (RPM >= 400)
        int firstRunningIdx = -1;
        for (int i = 0; i < samples.size(); i++) {
            if (samples.get(i).rpm >= 400.0) {
                firstRunningIdx = i;
                break;
            }
        }

        // Resting baseline: confirmed low/zero-RPM samples (0 <= rpm <= 50) before engine starts or cranks (#42).
        // Never treat unavailable RPM (rpm < 0) as resting, and never discard genuinely weak (< 10.8 V) resting batteries.
        double restingSum = 0.0;
        int restingCount = 0;
        double initialPeak = Double.NEGATIVE_INFINITY;
        int preRunEnd = firstRunningIdx >= 0 ? firstRunningIdx : samples.size();
        for (int i = 0; i < preRunEnd; i++) {
            Sample s = samples.get(i);
            if (s.rpm < 0.0 || s.rpm > 50.0) continue;
            if (initialPeak == Double.NEGATIVE_INFINITY) {
                initialPeak = s.volts;
            }
            if (s.volts >= initialPeak - 0.6) {
                restingSum += s.volts;
                restingCount++;
                if (s.volts > initialPeak) initialPeak = s.volts;
            }
        }
        double restingVolts = restingCount > 0 ? restingSum / restingCount : Double.NaN;
        Grade restingGrade = restingCount > 0 ? gradeResting(restingVolts) : Grade.NOT_OBSERVED;

        // Cranking dip: only observed when there is cranking RPM (50..400), OR an actual voltage drop >= 0.8 V
        // below confirmed resting baseline, OR a dip <= 11.4 V strictly preceding a confirmed engine start (#42).
        double crankMin = Double.POSITIVE_INFINITY;
        boolean crankObserved = false;
        for (int i = 0; i < samples.size(); i++) {
            Sample s = samples.get(i);
            boolean crankingRpm = s.rpm > 50.0 && s.rpm < 400.0;
            boolean dropBelowResting = restingCount > 0 && (firstRunningIdx < 0 || i <= firstRunningIdx)
                    && s.volts <= restingVolts - 0.8;
            boolean preStartDip = restingCount == 0 && firstRunningIdx > 0 && i < firstRunningIdx
                    && s.volts <= 11.4;
            if (crankingRpm || dropBelowResting || preStartDip) {
                crankObserved = true;
                if (s.volts < crankMin) crankMin = s.volts;
            }
        }
        Grade crankGrade = crankObserved ? gradeCranking(crankMin) : Grade.NOT_OBSERVED;

        // Charging / Alternator: samples with RPM >= 400 (skip the very first transition sample if there are >= 3 running samples)
        double chargeSum = 0.0;
        double chargeMax = Double.NEGATIVE_INFINITY;
        int chargeCount = 0;
        int runningTotal = 0;
        for (Sample s : samples) {
            if (s.rpm >= 400.0) runningTotal++;
        }
        int skipped = 0;
        for (Sample s : samples) {
            if (s.rpm >= 400.0) {
                if (runningTotal >= 3 && skipped == 0) {
                    skipped++;
                    continue;
                }
                chargeSum += s.volts;
                chargeCount++;
                if (s.volts > chargeMax) chargeMax = s.volts;
            }
        }
        double chargingVolts = chargeCount > 0 ? chargeSum / chargeCount : Double.NaN;
        Grade chargingGrade = chargeCount > 0 ? gradeCharging(chargingVolts, chargeMax) : Grade.NOT_OBSERVED;

        List<Double> series = new ArrayList<>();
        int start = Math.max(0, samples.size() - MAX_SERIES_POINTS);
        for (int i = start; i < samples.size(); i++) {
            series.add(samples.get(i).volts);
        }

        Sample last = samples.get(samples.size() - 1);
        long duration = last.elapsedMs - samples.get(0).elapsedMs;
        return new Report(timestamp, running, samples.size(), Math.max(0L, duration),
                last.volts, last.rpm,
                restingVolts, restingGrade,
                crankObserved ? crankMin : Double.NaN, crankGrade,
                chargingVolts, chargeCount > 0 ? chargeMax : Double.NaN, chargingGrade,
                series);
    }

    static double parseVoltage(String raw) {
        if (raw == null) return Double.NaN;
        String cleaned = raw.trim().toUpperCase(Locale.ROOT);
        int idx = cleaned.indexOf('V');
        if (idx > 0) cleaned = cleaned.substring(0, idx).trim();
        try {
            double v = Double.parseDouble(cleaned);
            return (v > 0.0 && v < 30.0) ? v : Double.NaN;
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    static Grade gradeResting(double v) {
        if (v >= 12.4) return Grade.GOOD;
        if (v >= 12.0) return Grade.BORDERLINE;
        return Grade.WEAK;
    }

    static Grade gradeCranking(double v) {
        if (v >= 10.2) return Grade.GOOD;
        if (v >= 9.6) return Grade.BORDERLINE;
        return Grade.WEAK;
    }

    static Grade gradeCharging(double avg, double peak) {
        if (peak > 14.9 || avg > 14.8) return Grade.OVERCHARGING;
        if (avg >= 13.6) return Grade.GOOD;
        if (avg >= 13.2) return Grade.BORDERLINE;
        return Grade.WEAK;
    }

    static String gradeLabel(Grade g) {
        switch (g) {
            case GOOD: return "Good";
            case BORDERLINE: return "Borderline";
            case WEAK: return "Weak";
            case OVERCHARGING: return "Overcharging";
            default: return "Not observed";
        }
    }

    private static String restingAdvice(Grade g) {
        switch (g) {
            case GOOD: return "Healthy resting state of charge (≥ 12.4 V)";
            case BORDERLINE: return "Partially discharged (12.0–12.39 V) — consider charging before ETACS writes";
            default: return "Low resting voltage (< 12.0 V) — charge or test battery before ETACS writes";
        }
    }

    private static String crankAdvice(Grade g) {
        switch (g) {
            case GOOD: return "Strong cranking capacity (≥ 10.2 V under starter load)";
            case BORDERLINE: return "Marginal cranking dip (9.6–10.19 V) — battery aging or cold";
            default: return "Deep voltage sag (< 9.6 V) — weak battery or poor starter/ground connection";
        }
    }

    private static String chargingAdvice(Grade g) {
        switch (g) {
            case GOOD: return "Healthy alternator output (13.6–14.8 V)";
            case BORDERLINE: return "Slightly low charging output (13.2–13.59 V) — check under electrical load";
            case OVERCHARGING: return "Voltage too high (> 14.8 V) — check alternator voltage regulator";
            default: return "Undercharging (< 13.2 V) — check alternator, belt, and charging fuse/grounds";
        }
    }
}
