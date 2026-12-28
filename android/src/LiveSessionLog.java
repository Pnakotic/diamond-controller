package app.asx.adaptercheck;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tracks live telemetry Min/Max peaks per sensor and records timestamped CSV rows
 * during Live / Live Extended sessions (capped in memory for safety).
 */
final class LiveSessionLog {
    private static final int MAX_ROWS = 5000;
    private static final Pattern LEADING_NUMBER = Pattern.compile("^\\s*([+-]?\\d+(?:\\.\\d+)?)\\s*(.*)$");

    static final class Peak {
        final double min;
        final double max;
        final String minText;
        final String maxText;
        final int count;

        Peak(double min, double max, String minText, String maxText, int count) {
            this.min = min;
            this.max = max;
            this.minText = minText;
            this.maxText = maxText;
            this.count = count;
        }

        String summary() {
            return "Min " + minText + "  ·  Max " + maxText;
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
    private final List<Row> rows = new ArrayList<>();
    private boolean extended;
    private boolean customPreset;

    void setCustomPreset(boolean custom) {
        this.customPreset = custom;
    }

    boolean isCustomPreset() {
        return customPreset;
    }

    void record(VehicleCheck.TelemetryFrame frame) {
        if (frame == null || !frame.live) return;
        extended = frame.extended;
        Map<String, String> vals = new LinkedHashMap<>();
        for (VehicleCheck.TelemetryItem item : frame.items) {
            if (columnSet.add(item.label)) {
                columns.add(item.label);
            }
            vals.put(item.label, item.value);
            updatePeak(item.label, item.value);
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
        List<Double> pts = series.get(label);
        if (pts == null) {
            pts = new ArrayList<>();
            series.put(label, pts);
        }
        if (pts.size() >= MAX_SERIES_POINTS) {
            pts.remove(0);
        }
        pts.add(num);

        String compact = compactDisplay(m.group(1), m.group(2));
        Peak prev = peaks.get(label);
        if (prev == null) {
            peaks.put(label, new Peak(num, num, compact, compact, 1));
        } else {
            double newMin = Math.min(prev.min, num);
            double newMax = Math.max(prev.max, num);
            String minText = num < prev.min ? compact : prev.minText;
            String maxText = num > prev.max ? compact : prev.maxText;
            peaks.put(label, new Peak(newMin, newMax, minText, maxText, prev.count + 1));
        }
    }

    private static String compactDisplay(String numStr, String tail) {
        if (tail == null) return numStr;
        String cleanTail = tail.trim();
        // Trim secondary parenthetical units like "(+0.19 bar)" to keep Min/Max compact on cards.
        int paren = cleanTail.indexOf('(');
        if (paren > 0) cleanTail = cleanTail.substring(0, paren).trim();
        if (cleanTail.isEmpty()) return numStr;
        if (cleanTail.equals("%")) return numStr + "%";
        return numStr + " " + cleanTail;
    }

    Peak peakFor(String label) {
        return peaks.get(label);
    }

    List<Double> seriesFor(String label) {
        List<Double> pts = series.get(label);
        return pts == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(pts));
    }

    int rowCount() {
        return rows.size();
    }

    boolean isExtended() {
        return extended;
    }

    String suggestedFileName(String dateStamp) {
        String tag = customPreset ? "live-custom" : (extended ? "live-extended" : "live-core");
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
