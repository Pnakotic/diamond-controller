package app.asx.adaptercheck;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tracks live telemetry Min/Avg/Max peaks, rolling sparkline points, session duration/rate,
 * active threshold alerts, and timestamped CSV rows during Live sessions (capped in memory).
 */
final class LiveSessionLog {
    private static final int MAX_ROWS = 5000;
    private static final Pattern LEADING_NUMBER = Pattern.compile("^\\s*([+-]?\\d+(?:\\.\\d+)?)\\s*(.*)$");

    static final class Peak {
        final double min;
        final double max;
        final double sum;
        final String minText;
        final String maxText;
        final String unit;
        final int count;

        Peak(double min, double max, String minText, String maxText, int count) {
            this(min, max, (min + max) / 2.0 * Math.max(1, count), minText, maxText, "", count);
        }

        Peak(double min, double max, double sum, String minText, String maxText, String unit, int count) {
            this.min = min;
            this.max = max;
            this.sum = sum;
            this.minText = minText;
            this.maxText = maxText;
            this.unit = unit == null ? "" : unit;
            this.count = count;
        }

        double avg() {
            return count <= 0 ? 0.0 : sum / count;
        }

        String avgText() {
            double a = avg();
            String fmt = (Math.abs(a) >= 100.0 || Math.abs(a - Math.rint(a)) < 0.05)
                    ? String.format(Locale.ROOT, "%.0f", a)
                    : String.format(Locale.ROOT, "%.1f", a);
            if (unit.isEmpty()) return fmt;
            if (unit.equals("%")) return fmt + "%";
            return fmt + " " + unit;
        }

        String summary() {
            return "Min " + minText + "  ·  Max " + maxText;
        }

        String detailedSummary() {
            return "Min " + minText + "  ·  Avg " + avgText() + "  ·  Max " + maxText;
        }
    }

    private static final class Row {
        final String timestamp;
        final int sample;
        final Map<String, String> values;

        Row(String timestamp, int sample, Map<String, String> values) {
            this.timestamp = timestamp;
            this.sample = sample;
            this.values = values;
        }
    }

    private static final int MAX_SERIES_POINTS = 60;

    private final List<String> columns = new ArrayList<>();
    private final Set<String> columnSet = new LinkedHashSet<>();
    private final Map<String, Peak> peaks = new LinkedHashMap<>();
    private final Map<String, List<Double>> series = new LinkedHashMap<>();
    private final Map<String, SensorAlerts.Alert> worstAlerts = new LinkedHashMap<>();
    private final List<Row> rows = new ArrayList<>();
    private boolean extended;
    private boolean customPreset;
    private boolean dieselPreset;
    private int totalFrames;
    private boolean hasTimestamp;
    private long firstRecordMs;
    private long lastRecordMs;

    void setCustomPreset(boolean custom) {
        this.customPreset = custom;
        if (custom) this.dieselPreset = false;
    }

    boolean isCustomPreset() {
        return customPreset;
    }

    void setDieselPreset(boolean diesel) {
        this.dieselPreset = diesel;
        if (diesel) this.customPreset = false;
    }

    boolean isDieselPreset() {
        return dieselPreset;
    }

    void record(VehicleCheck.TelemetryFrame frame) {
        record(frame, System.nanoTime() / 1_000_000L);
    }

    void record(VehicleCheck.TelemetryFrame frame, long nowMs) {
        if (frame == null || !frame.live) return;
        extended = frame.extended;
        totalFrames++;
        if (!hasTimestamp) {
            hasTimestamp = true;
            firstRecordMs = nowMs;
            lastRecordMs = nowMs;
        } else if (nowMs > lastRecordMs) {
            lastRecordMs = nowMs;
        }
        Map<String, String> vals = new LinkedHashMap<>();
        for (VehicleCheck.TelemetryItem item : frame.items) {
            if (columnSet.add(item.label)) {
                columns.add(item.label);
            }
            vals.put(item.label, item.value);
            updatePeak(item.label, item.value);
            SensorAlerts.Alert alert = SensorAlerts.evaluate(item.label, item.value);
            if (alert.isActive()) {
                SensorAlerts.Alert prev = worstAlerts.get(item.label);
                if (prev == null || alert.level.ordinal() > prev.level.ordinal()) {
                    worstAlerts.put(item.label, alert);
                }
            }
        }
        if (rows.size() >= MAX_ROWS) {
            rows.remove(0);
        }
        rows.add(new Row(frame.timestamp, frame.sampleNumber, vals));
    }

    private void updatePeak(String label, String value) {
        if (value == null) return;
        Matcher m = LEADING_NUMBER.matcher(value);
        if (!m.matches()) return;
        double num;
        try {
            num = Double.parseDouble(m.group(1));
        } catch (NumberFormatException e) {
            return;
        }
        if (Double.isNaN(num) || Double.isInfinite(num)) return;
        List<Double> pts = series.get(label);
        if (pts == null) {
            pts = new ArrayList<>();
            series.put(label, pts);
        }
        if (pts.size() >= MAX_SERIES_POINTS) {
            pts.remove(0);
        }
        pts.add(num);

        String unit = extractUnit(m.group(2));
        String compact = compactDisplay(m.group(1), unit);
        Peak prev = peaks.get(label);
        if (prev == null) {
            peaks.put(label, new Peak(num, num, num, compact, compact, unit, 1));
        } else {
            double newMin = Math.min(prev.min, num);
            double newMax = Math.max(prev.max, num);
            String minText = num < prev.min ? compact : prev.minText;
            String maxText = num > prev.max ? compact : prev.maxText;
            peaks.put(label, new Peak(newMin, newMax, prev.sum + num, minText, maxText,
                    prev.unit.isEmpty() ? unit : prev.unit, prev.count + 1));
        }
    }

    private static String extractUnit(String tail) {
        if (tail == null) return "";
        String cleanTail = tail.trim();
        int paren = cleanTail.indexOf('(');
        if (paren > 0) cleanTail = cleanTail.substring(0, paren).trim();
        return cleanTail;
    }

    private static String compactDisplay(String numStr, String unit) {
        if (unit == null || unit.isEmpty()) return numStr;
        if (unit.equals("%")) return numStr + "%";
        return numStr + " " + unit;
    }

    Peak peakFor(String label) {
        return peaks.get(label);
    }

    Map<String, Peak> allPeaks() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(peaks));
    }

    Map<String, SensorAlerts.Alert> alertsSeen() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(worstAlerts));
    }

    List<Double> seriesFor(String label) {
        List<Double> pts = series.get(label);
        return pts == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(pts));
    }

    int rowCount() {
        return rows.size();
    }

    int totalFrameCount() {
        return totalFrames;
    }

    boolean isCapped() {
        return totalFrames > rows.size();
    }

    long durationMs() {
        if (!hasTimestamp || lastRecordMs <= firstRecordMs) return 0L;
        return lastRecordMs - firstRecordMs;
    }

    double sampleRateHz() {
        long dur = durationMs();
        if (dur <= 0L || totalFrames < 2) return 0.0;
        return ((totalFrames - 1) * 1000.0) / dur;
    }

    boolean isExtended() {
        return extended;
    }

    String presetLabel() {
        if (dieselPreset) return "1.8L DI-DC Diesel & Turbo";
        if (customPreset) return "Custom Watchlist";
        return extended ? "Extended Engine / Diesel" : "Core Live";
    }

    String formatSessionSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("Live Session Summary · ").append(presetLabel()).append('\n');
        sb.append("Samples · ").append(totalFrames);
        if (totalFrames > rows.size()) {
            int firstRetained = totalFrames - rows.size() + 1;
            sb.append(" total (CSV export retains latest ").append(rows.size())
              .append(" rows: #").append(firstRetained).append("–#").append(totalFrames).append(')');
        }
        long dur = durationMs();
        if (dur > 0L) {
            sb.append(String.format(Locale.ROOT, " · Duration %.1f s", dur / 1000.0));
            double hz = sampleRateHz();
            if (hz > 0.0) {
                sb.append(String.format(Locale.ROOT, " (%.2f Hz)", hz));
            }
        }
        if (!worstAlerts.isEmpty()) {
            sb.append("\n\nThreshold alerts observed:");
            for (Map.Entry<String, SensorAlerts.Alert> e : worstAlerts.entrySet()) {
                sb.append("\n! ").append(e.getKey()).append(" · ").append(e.getValue().message);
            }
        }
        if (!peaks.isEmpty()) {
            sb.append("\n\nSensor Min / Avg / Max:");
            for (Map.Entry<String, Peak> e : peaks.entrySet()) {
                sb.append("\n• ").append(e.getKey()).append(" · ").append(e.getValue().detailedSummary());
            }
        }
        return sb.toString();
    }

    String suggestedFileName(String dateStamp) {
        String tag = dieselPreset ? "live-diesel"
                : (customPreset ? "live-custom" : (extended ? "live-extended" : "live-core"));
        return "Diamond-" + tag + "-" + dateStamp + ".csv";
    }

    String toCsv() {
        StringBuilder sb = new StringBuilder();
        sb.append("Timestamp,Sample");
        for (String col : columns) {
            sb.append(',').append(csvEscape(col));
        }
        sb.append('\n');
        for (Row row : rows) {
            sb.append(csvEscape(row.timestamp)).append(',').append(row.sample);
            for (String col : columns) {
                String v = row.values.get(col);
                sb.append(',').append(csvEscape(v == null ? "" : v));
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    byte[] toCsvBytes() {
        return toCsv().getBytes(StandardCharsets.UTF_8);
    }

    private static String csvEscape(String value) {
        if (value == null) return "";
        if (value.indexOf(',') < 0 && value.indexOf('"') < 0
                && value.indexOf('\n') < 0 && value.indexOf('\r') < 0) {
            return value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }
}
