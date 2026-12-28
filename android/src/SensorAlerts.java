package app.asx.adaptercheck;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JVM automotive sensor threshold evaluator for Live / Diesel / Snapshot cards.
 * Flags out-of-range voltage, overheating coolant, overboost, high EGR deviation,
 * high fuel rail pressure, and DPF regeneration / excessive exhaust temperatures.
 */
final class SensorAlerts {
    enum Level { OK, INFO, WARN, CRITICAL }

    static final class Alert {
        static final Alert NONE = new Alert(Level.OK, "");

        final Level level;
        final String message;

        Alert(Level level, String message) {
            this.level = level == null ? Level.OK : level;
            this.message = message == null ? "" : message;
        }

        boolean isActive() {
            return level != Level.OK && !message.isEmpty();
        }
    }

    private static final Pattern LEADING_NUMBER = Pattern.compile("^\\s*([+-]?\\d+(?:\\.\\d+)?).*");

    private SensorAlerts() {}

    static double parseLeadingNumber(String value) {
        if (value == null) return Double.NaN;
        Matcher m = LEADING_NUMBER.matcher(value);
        if (!m.matches()) return Double.NaN;
        try {
            double num = Double.parseDouble(m.group(1));
            return (Double.isNaN(num) || Double.isInfinite(num)) ? Double.NaN : num;
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    static final int MAP_1BYTE_MAX_KPA = 255;
    static final int BOOST_WARN_KPA = 175;
    static final int BOOST_CRIT_KPA = 195;

    /**
     * Reports when 1-byte OBD-II PID 01 0B (MAP 0..255 kPa) cannot reach the boost warning or
     * critical thresholds at the given barometric pressure (#140). Returns "" when both are reachable.
     */
    static String boostRangeLimitationNote(int baroKpa) {
        int clampedBaro = Math.max(0, Math.min(MAP_1BYTE_MAX_KPA, baroKpa));
        int maxGauge = MAP_1BYTE_MAX_KPA - clampedBaro;
        if (maxGauge < BOOST_WARN_KPA) {
            return String.format(Locale.ROOT,
                    "1-byte OBD MAP (01 0B) max +%d kPa at %d kPa baro — +%d/+%d kPa overboost alerts unreachable",
                    maxGauge, clampedBaro, BOOST_WARN_KPA, BOOST_CRIT_KPA);
        }
        if (maxGauge < BOOST_CRIT_KPA) {
            return String.format(Locale.ROOT,
                    "1-byte OBD MAP (01 0B) max +%d kPa at %d kPa baro — +%d kPa critical overboost alert unreachable",
                    maxGauge, clampedBaro, BOOST_CRIT_KPA);
        }
        return "";
    }

    static Alert evaluate(String label, String value) {
        if (label == null || value == null) return Alert.NONE;
        double num = parseLeadingNumber(value);
        if (Double.isNaN(num)) return Alert.NONE;

        String lower = label.toLowerCase(Locale.ROOT);
        if (lower.equals("battery") || lower.contains("ecu voltage") || lower.contains("voltage")) {
            if (num < 11.5) return new Alert(Level.CRITICAL, "Low battery (<11.5 V)");
            if (num < 11.8) return new Alert(Level.WARN, "Weak battery (<11.8 V)");
            if (num > 15.2) return new Alert(Level.CRITICAL, "Overcharging (>15.2 V)");
            if (num > 14.9) return new Alert(Level.WARN, "High charging (>14.9 V)");
            return Alert.NONE;
        }
        if (lower.equals("coolant")) {
            if (num >= 108.0) return new Alert(Level.CRITICAL, "Overheating risk (>=108 °C)");
            if (num >= 102.0) return new Alert(Level.WARN, "High coolant temp (>=102 °C)");
            return Alert.NONE;
        }
        if (lower.contains("boost")) {
            if (num >= BOOST_CRIT_KPA) return new Alert(Level.CRITICAL, "Overboost (>=+195 kPa)");
            if (num >= BOOST_WARN_KPA) return new Alert(Level.WARN, "High boost (>=+175 kPa)");
            if (value.contains("MAP 255 kPa ceiling") || value.contains("saturated")) {
                return new Alert(Level.INFO,
                        String.format(Locale.ROOT,
                                "1-byte OBD MAP saturated at 255 kPa ceiling (actual boost >=+%d kPa; overboost limit unmeasurable)",
                                Math.round(num)));
            }
            return Alert.NONE;
        }
        if (lower.contains("egr error")) {
            if (Math.abs(num) >= 30.0) return new Alert(Level.WARN, "Large EGR deviation (>=30%)");
            return Alert.NONE;
        }
        if (lower.contains("catalyst") || lower.contains("exhaust")) {
            if (num >= 750.0) return new Alert(Level.CRITICAL, "High exhaust temp (>=750 °C)");
            if (num >= 550.0) return new Alert(Level.INFO, "Active DPF regen range (>=550 °C)");
            return Alert.NONE;
        }
        if (lower.contains("fuel rail")) {
            if (num >= 180000.0) return new Alert(Level.WARN, "High rail pressure (>=180 MPa)");
            return Alert.NONE;
        }
        return Alert.NONE;
    }
}
