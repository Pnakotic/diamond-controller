package app.asx.adaptercheck;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Pure-JVM Continuous Trip Recorder, GPS + All-PID Telemetry Fusion, Driving Analytics,
 * and Local Trip Vault (.dctrip). Zero external dependencies, Android API 23+ compatible.
 */
final class TripRecorder {
    static final int MAX_RETAINED_SAMPLES = 12000;
    static final int MAX_ALERT_EVENTS = 200;
    static final long GPS_STALE_MS = 15_000L;
    static final String FILE_EXT = ".dctrip";
    static final String FORMAT_V1 = "#DCTRIP-1";
    static final String FORMAT_V2 = "#DCTRIP-2";
    static final String FORMAT_V3 = "#DCTRIP-3";
    static final long EGR_STREAK_MAX_GAP_MS = 10_000L;

    /**
     * Resolves the stable vehicle profile key for a new trip recording (#135).
     * Never inherits another adapter's remembered profile, an unverified moved adapter's old profile,
     * an unrelated offline capture, or private nicknames. Returns "OBD Vehicle" unless explicitly
     * selected by the user or verified live on the current connection.
     */
    static String resolveTripProfile(String explicitProfileKey, String verifiedLiveProfileKey) {
        String explicit = sanitizeStableProfileKey(explicitProfileKey);
        if (!explicit.isEmpty()) return explicit;
        String verified = sanitizeStableProfileKey(verifiedLiveProfileKey);
        if (!verified.isEmpty()) return verified;
        return "OBD Vehicle";
    }

    static String sanitizeStableProfileKey(String raw) {
        if (raw == null) return "";
        String t = raw.trim().replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').replace('|', '/');
        if (t.isEmpty() || "OBD Vehicle".equalsIgnoreCase(t)) return "";
        return t;
    }

    /** Formats a UI display label combining an optional local nickname with the stable profile key without mutating the key (#135). */
    static String formatVehicleDisplayLabel(String profileKey, String maskedVin, String localNickname) {
        String stable = (profileKey == null || profileKey.trim().isEmpty()) ? "OBD Vehicle" : profileKey.trim();
        String mv = BackupLibrary.maskVin(maskedVin);
        if (!mv.isEmpty() && !stable.contains(mv)) {
            stable = stable + " · " + mv;
        }
        String nick = localNickname == null ? "" : localNickname.trim();
        return nick.isEmpty() ? stable : (nick + " (" + stable + ")");
    }

    enum FuelType {
        UNKNOWN("unknown"),
        DIESEL("diesel"),
        PETROL("petrol");

        final String wire;
        FuelType(String wire) { this.wire = wire; }

        static FuelType fromWire(String s, boolean legacyDiesel) {
            if ("diesel".equalsIgnoreCase(s)) return DIESEL;
            if ("petrol".equalsIgnoreCase(s)) return PETROL;
            if ("unknown".equalsIgnoreCase(s)) return UNKNOWN;
            return legacyDiesel ? DIESEL : UNKNOWN;
        }
    }

    /**
     * Stable semantic channel identifiers independent of UI display labels (#107).
     * Catalyst Bank 1 Sensor 1 (B1S1) and Sensor 2 (B1S2) are kept strictly distinct.
     */
    enum ChannelKey {
        SPEED("Vehicle speed"),
        GPS_SPEED("GPS speed"),
        RPM("Engine speed"),
        BOOST("Boost (gauge)"),
        COOLANT("Coolant"),
        FUEL_RAIL("Fuel rail", "Fuel rail gauge pressure"),
        CATALYST_B1S1("Catalyst / DPF temp", "Catalyst temp, bank 1 sensor 1"),
        CATALYST_B1S2("Catalyst / DPF temp, B1S2"),
        MAF("Air mass flow"),
        FUEL_RATE("Engine fuel rate"),
        LOAD("Engine load"),
        COMMANDED_EGR("Commanded EGR"),
        EGR_ERROR("EGR error"),
        PEDAL_D("Pedal position D"),
        VOLTAGE("Adapter voltage", "ECU voltage"),
        ALTITUDE("Altitude");

        final String[] aliases;
        ChannelKey(String... aliases) { this.aliases = aliases; }

        boolean matches(String label) {
            if (label == null) return false;
            for (String a : aliases) {
                if (a.equals(label)) return true;
            }
            return false;
        }
    }

    static final class GpsFix {
        final long timestampMs;
        final double lat;
        final double lon;
        final double altitudeM;
        final boolean hasAltitude;
        final double speedKmh;
        final boolean hasSpeed;
        final float bearingDeg;
        final boolean hasBearing;
        final float accuracyM;
        final boolean hasAccuracy;
        final String provider;

        GpsFix(long timestampMs, double lat, double lon,
               double altitudeM, boolean hasAltitude,
               double speedKmh, boolean hasSpeed,
               float bearingDeg, boolean hasBearing,
               float accuracyM, boolean hasAccuracy,
               String provider) {
            this.timestampMs = timestampMs;
            this.lat = lat;
            this.lon = lon;
            this.altitudeM = altitudeM;
            this.hasAltitude = hasAltitude;
            this.speedKmh = speedKmh;
            this.hasSpeed = hasSpeed;
            this.bearingDeg = bearingDeg;
            this.hasBearing = hasBearing;
            this.accuracyM = accuracyM;
            this.hasAccuracy = hasAccuracy;
            this.provider = provider == null ? "" : provider;
        }

        boolean validCoords() {
            return !Double.isNaN(lat) && !Double.isNaN(lon)
                    && lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0
                    && !(Math.abs(lat) < 1e-6 && Math.abs(lon) < 1e-6);
        }
    }

    static final class Sample {
        final int index;
        final long elapsedMs;
        final long timestampMs;
        final String isoTime;
        final GpsFix gps;
        final Map<String, String> values;
        final Map<String, Double> numerics;
        final List<String> alerts;
        final boolean alertTransition;

        Sample(int index, long elapsedMs, long timestampMs, String isoTime, GpsFix gps,
               Map<String, String> values, Map<String, Double> numerics, List<String> alerts) {
            this(index, elapsedMs, timestampMs, isoTime, gps, values, numerics, alerts, false);
        }

        Sample(int index, long elapsedMs, long timestampMs, String isoTime, GpsFix gps,
               Map<String, String> values, Map<String, Double> numerics, List<String> alerts,
               boolean alertTransition) {
            this.index = index;
            this.elapsedMs = elapsedMs;
            this.timestampMs = timestampMs;
            this.isoTime = isoTime == null ? "" : isoTime;
            this.gps = gps;
            this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
            this.numerics = Collections.unmodifiableMap(new LinkedHashMap<>(numerics));
            this.alerts = alerts == null || alerts.isEmpty()
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(alerts));
            this.alertTransition = alertTransition;
        }

        Double numeric(String channel) {
            if ("GPS speed".equals(channel)) {
                return (gps != null && gps.hasSpeed) ? Double.valueOf(gps.speedKmh) : null;
            }
            if ("Altitude".equals(channel)) {
                return (gps != null && gps.hasAltitude) ? Double.valueOf(gps.altitudeM) : null;
            }
            return numerics.get(channel);
        }

        Double numericFor(ChannelKey key) {
            if (key == null) return null;
            for (String alias : key.aliases) {
                Double v = numeric(alias);
                if (v != null) return v;
            }
            return null;
        }
    }

    static final class AlertEvent {
        final long elapsedMs;
        final String isoTime;
        final String sensor;
        final String value;
        final SensorAlerts.Level level;
        final String message;
        final boolean hasGps;
        final double lat;
        final double lon;

        AlertEvent(long elapsedMs, String isoTime, String sensor, String value,
                   SensorAlerts.Level level, String message, boolean hasGps, double lat, double lon) {
            this.elapsedMs = elapsedMs;
            this.isoTime = isoTime == null ? "" : isoTime;
            this.sensor = sensor == null ? "" : sensor;
            this.value = value == null ? "" : value;
            this.level = level == null ? SensorAlerts.Level.WARN : level;
            this.message = message == null ? "" : message;
            this.hasGps = hasGps;
            this.lat = lat;
            this.lon = lon;
        }
    }

    static final class ChannelStats {
        final String name;
        final String unit;
        int count;
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        double sum;
        long minElapsedMs;
        long maxElapsedMs;
        boolean hasMaxGps;
        double maxLat;
        double maxLon;

        ChannelStats(String name, String unit) {
            this.name = name;
            this.unit = unit == null ? "" : unit;
        }

        void record(double val, long elapsedMs, GpsFix gps) {
            if (Double.isNaN(val) || Double.isInfinite(val)) return;
            count++;
            sum += val;
            if (val < min) {
                min = val;
                minElapsedMs = elapsedMs;
            }
            if (val > max) {
                max = val;
                maxElapsedMs = elapsedMs;
                if (gps != null && gps.validCoords()) {
                    hasMaxGps = true;
                    maxLat = gps.lat;
                    maxLon = gps.lon;
                }
            }
        }

        double avg() {
            return count > 0 ? sum / count : 0.0;
        }

        ChannelStats copy() {
            ChannelStats c = new ChannelStats(name, unit);
            c.count = count;
            c.min = min;
            c.max = max;
            c.sum = sum;
            c.minElapsedMs = minElapsedMs;
            c.maxElapsedMs = maxElapsedMs;
            c.hasMaxGps = hasMaxGps;
            c.maxLat = maxLat;
            c.maxLon = maxLon;
            return c;
        }

        String formatVal(double v) {
            String num;
            if (Math.abs(v - Math.rint(v)) < 0.05 && (unit.isEmpty() || unit.equals("rpm") || unit.equals("km/h") || unit.equals("kPa") || unit.equals("s") || unit.equals("km") || unit.equals("min"))) {
                num = Long.toString(Math.round(v));
            } else if (unit.equals("V") || unit.equals("L/h") || unit.equals("g/s")) {
                num = String.format(Locale.ROOT, "%.2f", v);
            } else {
                num = String.format(Locale.ROOT, "%.1f", v);
            }
            return unit.isEmpty() ? num : (num + " " + unit);
        }
    }

    static final class LiveState {
        final boolean running;
        final long elapsedMs;
        final int totalSamples;
        final int gpsFixCount;
        final double distanceKm;
        final double currentSpeedKmh;
        final boolean hasSpeed;
        final double currentRpm;
        final boolean hasRpm;
        final String gpsStatus;
        final String latestAlert;
        final int alertCount;
        final List<VehicleCheck.TelemetryItem> latestItems;

        LiveState(boolean running, long elapsedMs, int totalSamples, int gpsFixCount,
                  double distanceKm, double currentSpeedKmh, double currentRpm,
                  String gpsStatus, String latestAlert, int alertCount,
                  List<VehicleCheck.TelemetryItem> latestItems) {
            this(running, elapsedMs, totalSamples, gpsFixCount, distanceKm,
                    currentSpeedKmh, !Double.isNaN(currentSpeedKmh),
                    currentRpm, !Double.isNaN(currentRpm),
                    gpsStatus, latestAlert, alertCount, latestItems);
        }

        LiveState(boolean running, long elapsedMs, int totalSamples, int gpsFixCount,
                  double distanceKm, double currentSpeedKmh, boolean hasSpeed,
                  double currentRpm, boolean hasRpm,
                  String gpsStatus, String latestAlert, int alertCount,
                  List<VehicleCheck.TelemetryItem> latestItems) {
            this.running = running;
            this.elapsedMs = elapsedMs;
            this.totalSamples = totalSamples;
            this.gpsFixCount = gpsFixCount;
            this.distanceKm = distanceKm;
            this.hasSpeed = hasSpeed && !Double.isNaN(currentSpeedKmh);
            this.currentSpeedKmh = this.hasSpeed ? currentSpeedKmh : Double.NaN;
            this.hasRpm = hasRpm && !Double.isNaN(currentRpm);
            this.currentRpm = this.hasRpm ? currentRpm : Double.NaN;
            this.gpsStatus = gpsStatus == null ? "" : gpsStatus;
            this.latestAlert = latestAlert == null ? "" : latestAlert;
            this.alertCount = alertCount;
            this.latestItems = Collections.unmodifiableList(new ArrayList<>(latestItems));
        }

        String formattedSpeed() {
            return hasSpeed ? (Math.round(currentSpeedKmh) + " km/h") : "—";
        }

        String formattedRpm() {
            return hasRpm ? Long.toString(Math.round(currentRpm)) : "—";
        }

        String notificationLine() {
            StringBuilder sb = new StringBuilder();
            sb.append(formatDuration(elapsedMs))
              .append(" · ").append(String.format(Locale.ROOT, "%.1f km", distanceKm))
              .append(" · ").append(hasSpeed ? (Math.round(currentSpeedKmh) + " km/h") : "Speed —");
            if (!gpsStatus.isEmpty()) sb.append(" · ").append(gpsStatus);
            return sb.toString();
        }
    }

    static final class TripSummary {
        final String tripId;
        final String appVersion;
        final String startedIso;
        final String endedIso;
        final String stopReason;
        final String adapterInfo;
        final String profileKey;
        final String maskedVin;
        final String supportedPids;
        final String startMilSummary;
        final String endMilSummary;
        final FuelType fuelType;
        final boolean diesel;
        final long durationMs;
        final long movingTimeMs;
        final long idleTimeMs;
        final int totalSamples;
        final int gpsFixCount;
        final double sampleRateHz;
        final double gpsDistanceKm;
        final double obdDistanceKm;
        final double distanceKm;
        final String distanceSource;
        final double avgSpeedKmh;
        final double avgMovingSpeedKmh;
        final double maxSpeedKmh;
        final double maxGpsSpeedKmh;
        final boolean hasSpeedoOffset;
        final double speedoOffsetPct;
        final boolean hasAltitude;
        final double elevationGainM;
        final double elevationLossM;
        final double minAltitudeM;
        final double maxAltitudeM;
        final double estimatedFuelLiters;
        final double avgFuelL100Km;
        final String fuelSource;
        final int fuelCoveragePct;
        final int pairedFuelDistCoveragePct;
        final int gpsCoveragePct;
        final long[] speedZoneMs; // [idle, city 1-50, rural 50-90, highway 90+]
        final long[] rpmBandMs;   // [<1000, 1000-2000, 2000-3000, >=3000]
        final Map<String, ChannelStats> channels;
        final List<AlertEvent> alertEvents;
        final int totalObservedAlerts;
        final List<Sample> samples;
        final String savedFileName;
        final boolean compacted;
        final boolean truncated;
        final String notes;
        final String tags;
        final double pairedFuelLiters;
        final double pairedDistanceKm;
        final int dpfExcursionCount;

        TripSummary(String tripId, String appVersion, String startedIso, String endedIso, String stopReason,
                    String adapterInfo, String profileKey, String maskedVin, String supportedPids,
                    String startMilSummary, String endMilSummary, FuelType fuelType,
                    long durationMs, long movingTimeMs, long idleTimeMs,
                    int totalSamples, int gpsFixCount, double sampleRateHz,
                    double gpsDistanceKm, double obdDistanceKm, double distanceKm, String distanceSource,
                    double avgSpeedKmh, double avgMovingSpeedKmh, double maxSpeedKmh, double maxGpsSpeedKmh,
                    boolean hasSpeedoOffset, double speedoOffsetPct,
                    boolean hasAltitude, double elevationGainM, double elevationLossM,
                    double minAltitudeM, double maxAltitudeM,
                    double estimatedFuelLiters, double avgFuelL100Km, String fuelSource,
                    int fuelCoveragePct, int gpsCoveragePct,
                    long[] speedZoneMs, long[] rpmBandMs,
                    Map<String, ChannelStats> channels, List<AlertEvent> alertEvents,
                    List<Sample> samples, String savedFileName, boolean compacted, boolean truncated) {
            this(tripId, appVersion, startedIso, endedIso, stopReason,
                    adapterInfo, profileKey, maskedVin, supportedPids,
                    startMilSummary, endMilSummary, fuelType,
                    durationMs, movingTimeMs, idleTimeMs,
                    totalSamples, gpsFixCount, sampleRateHz,
                    gpsDistanceKm, obdDistanceKm, distanceKm, distanceSource,
                    avgSpeedKmh, avgMovingSpeedKmh, maxSpeedKmh, maxGpsSpeedKmh,
                    hasSpeedoOffset, speedoOffsetPct,
                    hasAltitude, elevationGainM, elevationLossM,
                    minAltitudeM, maxAltitudeM,
                    estimatedFuelLiters, avgFuelL100Km, fuelSource,
                    fuelCoveragePct, fuelCoveragePct, gpsCoveragePct,
                    speedZoneMs, rpmBandMs,
                    channels, alertEvents, alertEvents == null ? 0 : alertEvents.size(),
                    samples, savedFileName, compacted, truncated, "", "", 0.0, 0.0, -1);
        }

        TripSummary(String tripId, String appVersion, String startedIso, String endedIso, String stopReason,
                    String adapterInfo, String profileKey, String maskedVin, String supportedPids,
                    String startMilSummary, String endMilSummary, FuelType fuelType,
                    long durationMs, long movingTimeMs, long idleTimeMs,
                    int totalSamples, int gpsFixCount, double sampleRateHz,
                    double gpsDistanceKm, double obdDistanceKm, double distanceKm, String distanceSource,
                    double avgSpeedKmh, double avgMovingSpeedKmh, double maxSpeedKmh, double maxGpsSpeedKmh,
                    boolean hasSpeedoOffset, double speedoOffsetPct,
                    boolean hasAltitude, double elevationGainM, double elevationLossM,
                    double minAltitudeM, double maxAltitudeM,
                    double estimatedFuelLiters, double avgFuelL100Km, String fuelSource,
                    int fuelCoveragePct, int pairedFuelDistCoveragePct, int gpsCoveragePct,
                    long[] speedZoneMs, long[] rpmBandMs,
                    Map<String, ChannelStats> channels, List<AlertEvent> alertEvents, int totalObservedAlerts,
                    List<Sample> samples, String savedFileName, boolean compacted, boolean truncated) {
            this(tripId, appVersion, startedIso, endedIso, stopReason,
                    adapterInfo, profileKey, maskedVin, supportedPids,
                    startMilSummary, endMilSummary, fuelType,
                    durationMs, movingTimeMs, idleTimeMs,
                    totalSamples, gpsFixCount, sampleRateHz,
                    gpsDistanceKm, obdDistanceKm, distanceKm, distanceSource,
                    avgSpeedKmh, avgMovingSpeedKmh, maxSpeedKmh, maxGpsSpeedKmh,
                    hasSpeedoOffset, speedoOffsetPct,
                    hasAltitude, elevationGainM, elevationLossM,
                    minAltitudeM, maxAltitudeM,
                    estimatedFuelLiters, avgFuelL100Km, fuelSource,
                    fuelCoveragePct, pairedFuelDistCoveragePct, gpsCoveragePct,
                    speedZoneMs, rpmBandMs,
                    channels, alertEvents, totalObservedAlerts,
                    samples, savedFileName, compacted, truncated, "", "", 0.0, 0.0, -1);
        }

        TripSummary(String tripId, String appVersion, String startedIso, String endedIso, String stopReason,
                    String adapterInfo, String profileKey, String maskedVin, String supportedPids,
                    String startMilSummary, String endMilSummary, FuelType fuelType,
                    long durationMs, long movingTimeMs, long idleTimeMs,
                    int totalSamples, int gpsFixCount, double sampleRateHz,
                    double gpsDistanceKm, double obdDistanceKm, double distanceKm, String distanceSource,
                    double avgSpeedKmh, double avgMovingSpeedKmh, double maxSpeedKmh, double maxGpsSpeedKmh,
                    boolean hasSpeedoOffset, double speedoOffsetPct,
                    boolean hasAltitude, double elevationGainM, double elevationLossM,
                    double minAltitudeM, double maxAltitudeM,
                    double estimatedFuelLiters, double avgFuelL100Km, String fuelSource,
                    int fuelCoveragePct, int pairedFuelDistCoveragePct, int gpsCoveragePct,
                    long[] speedZoneMs, long[] rpmBandMs,
                    Map<String, ChannelStats> channels, List<AlertEvent> alertEvents, int totalObservedAlerts,
                    List<Sample> samples, String savedFileName, boolean compacted, boolean truncated,
                    String notes, String tags) {
            this(tripId, appVersion, startedIso, endedIso, stopReason,
                    adapterInfo, profileKey, maskedVin, supportedPids,
                    startMilSummary, endMilSummary, fuelType,
                    durationMs, movingTimeMs, idleTimeMs,
                    totalSamples, gpsFixCount, sampleRateHz,
                    gpsDistanceKm, obdDistanceKm, distanceKm, distanceSource,
                    avgSpeedKmh, avgMovingSpeedKmh, maxSpeedKmh, maxGpsSpeedKmh,
                    hasSpeedoOffset, speedoOffsetPct,
                    hasAltitude, elevationGainM, elevationLossM,
                    minAltitudeM, maxAltitudeM,
                    estimatedFuelLiters, avgFuelL100Km, fuelSource,
                    fuelCoveragePct, pairedFuelDistCoveragePct, gpsCoveragePct,
                    speedZoneMs, rpmBandMs,
                    channels, alertEvents, totalObservedAlerts,
                    samples, savedFileName, compacted, truncated, notes, tags, 0.0, 0.0, -1);
        }

        TripSummary(String tripId, String appVersion, String startedIso, String endedIso, String stopReason,
                    String adapterInfo, String profileKey, String maskedVin, String supportedPids,
                    String startMilSummary, String endMilSummary, FuelType fuelType,
                    long durationMs, long movingTimeMs, long idleTimeMs,
                    int totalSamples, int gpsFixCount, double sampleRateHz,
                    double gpsDistanceKm, double obdDistanceKm, double distanceKm, String distanceSource,
                    double avgSpeedKmh, double avgMovingSpeedKmh, double maxSpeedKmh, double maxGpsSpeedKmh,
                    boolean hasSpeedoOffset, double speedoOffsetPct,
                    boolean hasAltitude, double elevationGainM, double elevationLossM,
                    double minAltitudeM, double maxAltitudeM,
                    double estimatedFuelLiters, double avgFuelL100Km, String fuelSource,
                    int fuelCoveragePct, int pairedFuelDistCoveragePct, int gpsCoveragePct,
                    long[] speedZoneMs, long[] rpmBandMs,
                    Map<String, ChannelStats> channels, List<AlertEvent> alertEvents, int totalObservedAlerts,
                    List<Sample> samples, String savedFileName, boolean compacted, boolean truncated,
                    String notes, String tags, double pairedFuelLiters, double pairedDistanceKm, int dpfExcursionCount) {
            this.tripId = tripId == null ? "" : tripId;
            this.appVersion = appVersion == null ? InspectionReport.APP_VERSION : appVersion;
            this.startedIso = startedIso == null ? "" : startedIso;
            this.endedIso = endedIso == null ? "" : endedIso;
            this.stopReason = stopReason == null ? "" : stopReason;
            this.adapterInfo = adapterInfo == null ? "" : adapterInfo;
            this.profileKey = (profileKey == null || profileKey.isEmpty()) ? "OBD Vehicle" : profileKey;
            this.maskedVin = BackupLibrary.maskVin(maskedVin);
            this.supportedPids = supportedPids == null ? "" : supportedPids;
            this.startMilSummary = startMilSummary == null ? "" : startMilSummary;
            this.endMilSummary = endMilSummary == null ? "" : endMilSummary;
            this.fuelType = fuelType == null ? FuelType.UNKNOWN : fuelType;
            this.diesel = (this.fuelType == FuelType.DIESEL);
            this.durationMs = Math.max(0L, durationMs);
            this.movingTimeMs = Math.max(0L, movingTimeMs);
            this.idleTimeMs = Math.max(0L, idleTimeMs);
            this.totalSamples = totalSamples;
            this.gpsFixCount = gpsFixCount;
            this.sampleRateHz = sampleRateHz;
            this.gpsDistanceKm = gpsDistanceKm;
            this.obdDistanceKm = obdDistanceKm;
            this.distanceKm = distanceKm;
            this.distanceSource = distanceSource == null ? "" : distanceSource;
            this.avgSpeedKmh = avgSpeedKmh;
            this.avgMovingSpeedKmh = avgMovingSpeedKmh;
            this.maxSpeedKmh = maxSpeedKmh;
            this.maxGpsSpeedKmh = maxGpsSpeedKmh;
            this.hasSpeedoOffset = hasSpeedoOffset;
            this.speedoOffsetPct = speedoOffsetPct;
            this.hasAltitude = hasAltitude;
            this.elevationGainM = elevationGainM;
            this.elevationLossM = elevationLossM;
            this.minAltitudeM = minAltitudeM;
            this.maxAltitudeM = maxAltitudeM;
            this.estimatedFuelLiters = estimatedFuelLiters;
            this.avgFuelL100Km = avgFuelL100Km;
            this.fuelSource = fuelSource == null ? "" : fuelSource;
            this.fuelCoveragePct = Math.max(0, Math.min(100, fuelCoveragePct));
            this.pairedFuelDistCoveragePct = Math.max(0, Math.min(100, pairedFuelDistCoveragePct));
            this.gpsCoveragePct = Math.max(0, Math.min(100, gpsCoveragePct));
            this.speedZoneMs = speedZoneMs != null && speedZoneMs.length == 4 ? speedZoneMs.clone() : new long[4];
            this.rpmBandMs = rpmBandMs != null && rpmBandMs.length == 4 ? rpmBandMs.clone() : new long[4];
            Map<String, ChannelStats> chCopy = new LinkedHashMap<>();
            if (channels != null) {
                for (Map.Entry<String, ChannelStats> e : channels.entrySet()) {
                    chCopy.put(e.getKey(), e.getValue().copy());
                }
            }
            this.channels = Collections.unmodifiableMap(chCopy);
            this.alertEvents = alertEvents == null ? Collections.<AlertEvent>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(alertEvents));
            this.totalObservedAlerts = Math.max(this.alertEvents.size(), totalObservedAlerts);
            this.samples = samples == null ? Collections.<Sample>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(samples));
            this.savedFileName = savedFileName == null ? "" : savedFileName;
            this.compacted = compacted || (totalSamples > this.samples.size() && !truncated);
            this.truncated = truncated;
            this.notes = notes == null ? "" : notes.trim();
            this.tags = normalizeTags(tags);
            this.pairedFuelLiters = Math.max(0.0, pairedFuelLiters);
            this.pairedDistanceKm = Math.max(0.0, pairedDistanceKm);
            this.dpfExcursionCount = dpfExcursionCount >= 0 ? dpfExcursionCount : countDpfExcursions(this.samples);
        }

        TripSummary withSavedFileName(String fileName) {
            return new TripSummary(tripId, appVersion, startedIso, endedIso, stopReason,
                    adapterInfo, profileKey, maskedVin, supportedPids, startMilSummary, endMilSummary, fuelType,
                    durationMs, movingTimeMs, idleTimeMs, totalSamples, gpsFixCount, sampleRateHz,
                    gpsDistanceKm, obdDistanceKm, distanceKm, distanceSource, avgSpeedKmh, avgMovingSpeedKmh,
                    maxSpeedKmh, maxGpsSpeedKmh, hasSpeedoOffset, speedoOffsetPct,
                    hasAltitude, elevationGainM, elevationLossM, minAltitudeM, maxAltitudeM,
                    estimatedFuelLiters, avgFuelL100Km, fuelSource, fuelCoveragePct, pairedFuelDistCoveragePct, gpsCoveragePct,
                    speedZoneMs, rpmBandMs, channels, alertEvents, totalObservedAlerts, samples, fileName, compacted, truncated,
                    notes, tags, pairedFuelLiters, pairedDistanceKm, dpfExcursionCount);
        }

        TripSummary withNotesAndTags(String newNotes, String newTags) {
            return new TripSummary(tripId, appVersion, startedIso, endedIso, stopReason,
                    adapterInfo, profileKey, maskedVin, supportedPids, startMilSummary, endMilSummary, fuelType,
                    durationMs, movingTimeMs, idleTimeMs, totalSamples, gpsFixCount, sampleRateHz,
                    gpsDistanceKm, obdDistanceKm, distanceKm, distanceSource, avgSpeedKmh, avgMovingSpeedKmh,
                    maxSpeedKmh, maxGpsSpeedKmh, hasSpeedoOffset, speedoOffsetPct,
                    hasAltitude, elevationGainM, elevationLossM, minAltitudeM, maxAltitudeM,
                    estimatedFuelLiters, avgFuelL100Km, fuelSource, fuelCoveragePct, pairedFuelDistCoveragePct, gpsCoveragePct,
                    speedZoneMs, rpmBandMs, channels, alertEvents, totalObservedAlerts, samples, savedFileName, compacted, truncated,
                    newNotes, newTags, pairedFuelLiters, pairedDistanceKm, dpfExcursionCount);
        }

        List<String> tagList() {
            return splitTags(tags);
        }

        /** Formats vehicle title without duplicating maskedVin when profileKey already embeds it (#119). */
        String vehicleHeaderLabel() {
            if (maskedVin.isEmpty() || profileKey.contains(maskedVin)) return profileKey;
            return profileKey + " · " + maskedVin;
        }

        int criticalAlertCount() {
            int n = 0;
            for (AlertEvent ae : alertEvents) {
                if (ae.level == SensorAlerts.Level.CRITICAL) n++;
            }
            return n;
        }

        /**
         * Returns up to maxDisplay alerts while guaranteeing CRITICAL events are never crowded out
         * by earlier warnings (#133). Selected events are returned in chronological order.
         */
        List<AlertEvent> prioritizedAlerts(int maxDisplay) {
            if (maxDisplay <= 0 || alertEvents.isEmpty()) return Collections.emptyList();
            if (alertEvents.size() <= maxDisplay) return alertEvents;
            boolean[] pick = new boolean[alertEvents.size()];
            int picked = 0;
            // 1. All CRITICAL events first (chronological)
            for (int i = 0; i < alertEvents.size() && picked < maxDisplay; i++) {
                if (alertEvents.get(i).level == SensorAlerts.Level.CRITICAL) {
                    pick[i] = true;
                    picked++;
                }
            }
            // 2. Then WARN events
            for (int i = 0; i < alertEvents.size() && picked < maxDisplay; i++) {
                if (!pick[i] && alertEvents.get(i).level == SensorAlerts.Level.WARN) {
                    pick[i] = true;
                    picked++;
                }
            }
            // 3. Fill remaining slots with INFO events
            for (int i = 0; i < alertEvents.size() && picked < maxDisplay; i++) {
                if (!pick[i]) {
                    pick[i] = true;
                    picked++;
                }
            }
            List<AlertEvent> out = new ArrayList<>(picked);
            for (int i = 0; i < alertEvents.size(); i++) {
                if (pick[i]) out.add(alertEvents.get(i));
            }
            return out;
        }

        /**
         * Reports 1-byte OBD MAP (01 0B) boost measurement range limitations at the observed ambient
         * barometric pressure, plus whether MAP hit its 255 kPa ceiling during the trip (#140).
         */
        String boostMeasurementNote() {
            ChannelStats boostCs = channelFor(ChannelKey.BOOST);
            if (boostCs == null || boostCs.count == 0) return "";
            ChannelStats baroCs = channels.get("Barometric pressure");
            String rangeNote = "";
            if (baroCs != null && baroCs.count > 0) {
                rangeNote = SensorAlerts.boostRangeLimitationNote((int) Math.round(baroCs.avg()));
            }
            boolean hitCeiling = false;
            ChannelStats mapCs = channels.get("Manifold absolute pressure");
            if (mapCs != null && mapCs.count > 0 && mapCs.max >= SensorAlerts.MAP_1BYTE_MAX_KPA) {
                hitCeiling = true;
            }
            if (!hitCeiling) {
                for (Sample s : samples) {
                    String bv = s.values.get("Boost (gauge)");
                    if (bv != null && bv.contains("MAP 255 kPa ceiling")) {
                        hitCeiling = true;
                        break;
                    }
                }
            }
            if (hitCeiling && !rangeNote.isEmpty()) {
                return "MAP reached 255 kPa ceiling (" + rangeNote + ")";
            }
            if (hitCeiling) {
                return "1-byte OBD MAP (01 0B) reached 255 kPa ceiling during trip; actual peak boost may exceed displayed value";
            }
            return rangeNote;
        }

        ChannelStats channelFor(ChannelKey key) {
            if (key == null) return null;
            for (String alias : key.aliases) {
                ChannelStats cs = channels.get(alias);
                if (cs != null && cs.count > 0) return cs;
            }
            return null;
        }

        String channelNameFor(ChannelKey key) {
            ChannelStats cs = channelFor(key);
            return cs != null ? cs.name : null;
        }

        /** Requires at least 2 unique GPS fixes (#104). */
        boolean hasGpsTrack() {
            int unique = 0;
            long prevTs = Long.MIN_VALUE;
            double prevLat = Double.NaN, prevLon = Double.NaN;
            for (Sample s : samples) {
                if (s.gps != null && s.gps.validCoords()) {
                    boolean distinct = (s.gps.timestampMs > 0L && s.gps.timestampMs != prevTs)
                            || Double.isNaN(prevLat)
                            || Math.abs(s.gps.lat - prevLat) > 1e-7
                            || Math.abs(s.gps.lon - prevLon) > 1e-7;
                    if (distinct) {
                        unique++;
                        prevTs = s.gps.timestampMs;
                        prevLat = s.gps.lat;
                        prevLon = s.gps.lon;
                        if (unique >= 2) return true;
                    }
                }
            }
            return false;
        }

        List<String> availableHeatmapMetrics() {
            List<String> out = new ArrayList<>();
            ChannelKey[] preferred = {
                    ChannelKey.SPEED, ChannelKey.GPS_SPEED, ChannelKey.BOOST, ChannelKey.RPM,
                    ChannelKey.COOLANT, ChannelKey.CATALYST_B1S1, ChannelKey.CATALYST_B1S2,
                    ChannelKey.FUEL_RAIL, ChannelKey.LOAD, ChannelKey.EGR_ERROR,
                    ChannelKey.VOLTAGE, ChannelKey.ALTITUDE
            };
            for (ChannelKey k : preferred) {
                String name = channelNameFor(k);
                if (name != null) {
                    ChannelStats cs = channels.get(name);
                    if (cs != null && cs.count >= 2 && !out.contains(name)) out.add(name);
                }
            }
            for (Map.Entry<String, ChannelStats> e : channels.entrySet()) {
                if (e.getValue().count >= 2 && !out.contains(e.getKey())) {
                    out.add(e.getKey());
                }
            }
            return out;
        }

        String headline() {
            String base = String.format(Locale.ROOT, "%.1f km · %s · Avg %.0f / Max %.0f km/h",
                    distanceKm, formatDuration(durationMs), avgSpeedKmh, maxSpeedKmh);
            return truncated ? ("[Truncated] " + base) : base;
        }

        String suggestedFileName(String ext) {
            String stamp = startedIso.replaceAll("[^0-9]+", "");
            if (stamp.length() > 14) stamp = stamp.substring(0, 14);
            if (stamp.isEmpty()) stamp = tripId.replaceAll("[^A-Za-z0-9]+", "");
            if (stamp.isEmpty()) stamp = "trip";
            return "Diamond-Trip-" + stamp + ext;
        }
    }

    static final class SavedTripEntry {
        final File file;
        final String fileName;
        final String startedIso;
        final String profileKey;
        final String headline;
        final long durationMs;
        final double distanceKm;
        final int totalSamples;
        final int retainedSamples;
        final int gpsFixCount;
        final int alertCount;
        final boolean complete;
        final boolean truncated;
        final long lastModified;
        final String notes;
        final String tags;

        SavedTripEntry(File file, String startedIso, String profileKey, String headline,
                       long durationMs, double distanceKm, int totalSamples, int retainedSamples,
                       int gpsFixCount, int alertCount, boolean complete, boolean truncated) {
            this(file, startedIso, profileKey, headline, durationMs, distanceKm, totalSamples,
                    retainedSamples, gpsFixCount, alertCount, complete, truncated, "", "");
        }

        SavedTripEntry(File file, String startedIso, String profileKey, String headline,
                       long durationMs, double distanceKm, int totalSamples, int retainedSamples,
                       int gpsFixCount, int alertCount, boolean complete, boolean truncated,
                       String notes, String tags) {
            this.file = file;
            this.fileName = file.getName();
            this.startedIso = startedIso == null ? "" : startedIso;
            this.profileKey = (profileKey == null || profileKey.isEmpty()) ? "OBD Vehicle" : profileKey;
            this.headline = headline == null ? "" : headline;
            this.durationMs = durationMs;
            this.distanceKm = distanceKm;
            this.totalSamples = totalSamples;
            this.retainedSamples = retainedSamples;
            this.gpsFixCount = gpsFixCount;
            this.alertCount = alertCount;
            this.complete = complete;
            this.truncated = truncated;
            this.lastModified = file.lastModified();
            this.notes = notes == null ? "" : notes.trim();
            this.tags = normalizeTags(tags);
        }
    }

    private final String tripId;
    private final String appVersion;
    private final long startWallMs;
    private final long startMonoMs;
    private final String startedIso;
    private String adapterInfo = "";
    private String profileKey = "OBD Vehicle";
    private String maskedVin = "";
    private String supportedPids = "";
    private String startMilSummary = "";
    private String endMilSummary = "";
    private FuelType fuelType = FuelType.UNKNOWN;
    private boolean fuelTypeExplicit;

    private long firstSampleMonoMs = -1L;
    private long lastSampleMonoMs = -1L;
    private long lastElapsedMs = 0L;
    private int totalSamples;
    private int gpsFixCount;
    private long movingTimeMs;
    private long idleTimeMs;
    private long speedClassifiedTimeMs;
    private int liveDpfExcursions;
    private boolean inLiveDpfExcursion;
    private double gpsDistanceKm;
    private double obdDistanceKm;
    private double fusedDistanceKm;
    private long gpsCoveredTimeMs;
    private long obdFallbackTimeMs;
    private long distanceCoveredTimeMs;
    private double maxObdSpeedKmh;
    private double maxGpsSpeedKmh;
    private double speedoOffsetSum;
    private int speedoOffsetCount;
    private boolean hasAltitude;
    private double elevationGainM;
    private double elevationLossM;
    private double minAltitudeM = Double.POSITIVE_INFINITY;
    private double maxAltitudeM = Double.NEGATIVE_INFINITY;
    private double lastAnchorAltM = Double.NaN;
    private double estimatedFuelLiters;
    private boolean usedEcuFuelRate;
    private boolean usedMafFuel;
    private boolean usedLoadAdjustedDieselMaf;
    private long fuelCoveredTimeMs;
    private double pairedFuelLiters;
    private double pairedDistanceKm;
    private long pairedFuelDistTimeMs;
    private int egrAlertStreak;
    private long lastEgrEligibleElapsedMs = -1L;
    private final long[] speedZoneMs = new long[4];
    private final long[] rpmBandMs = new long[4];

    static boolean isGpsProvider(String provider) {
        if (provider == null) return false;
        String p = provider.trim().toLowerCase(Locale.ROOT);
        return "gps".equals(p) || "fused".equals(p);
    }

    static boolean isNetworkProvider(String provider) {
        if (provider == null) return false;
        String p = provider.trim().toLowerCase(Locale.ROOT);
        return "network".equals(p) || "passive".equals(p);
    }

    private GpsFix lastValidGps;
    private GpsFix pendingReanchorGps;
    private int pendingReanchorStreak;
    private long lastSeenGpsTimestampMs = Long.MIN_VALUE;
    private boolean gpsRealOutage;
    private long elapsedSinceLastGpsMs;
    private long pendingUnclassifiedSpeedMs;
    private double pendingHeldObdKm;
    private long pendingHeldObdMs;
    private double pendingHeldFuelLiters;
    private long pendingHeldFuelMs;
    private double pendingHeldObdPairedFuelLiters;
    private double pendingHeldObdPairedDistKm;
    private long pendingHeldObdPairedMs;
    private boolean compacted;
    private final Map<String, ChannelStats> channels = new LinkedHashMap<>();
    private final List<AlertEvent> alertEvents = new ArrayList<>();
    private int totalObservedAlerts;
    private final Map<String, Long> alertCooldownMs = new HashMap<>();
    private final Map<String, SensorAlerts.Level> lastAlertLevel = new HashMap<>();
    private final Map<String, SensorAlerts.Level> lastLoggedAlertLevel = new HashMap<>();
    private final List<Sample> samples = new ArrayList<>();
    private String latestAlert = "";

    TripRecorder(long startWallMs, String startedIso, String appVersion) {
        this(startWallMs, startWallMs, startedIso, appVersion);
    }

    TripRecorder(long startWallMs, long startMonoMs, String startedIso, String appVersion) {
        this.startWallMs = startWallMs;
        this.startMonoMs = startMonoMs;
        this.startedIso = startedIso == null ? formatIso(startWallMs) : startedIso;
        this.appVersion = appVersion == null ? InspectionReport.APP_VERSION : appVersion;
        this.tripId = String.format(Locale.ROOT, "T%d", startWallMs);
    }

    /** Legacy overload preserving existing callers; treats diesel=true as explicit DIESEL, false as UNKNOWN. */
    void setMetadata(String adapterInfo, String profileKey, String vin, String supportedPids, boolean diesel) {
        setMetadata(adapterInfo, profileKey, vin, supportedPids, diesel ? FuelType.DIESEL : FuelType.UNKNOWN, diesel);
    }

    void setMetadata(String adapterInfo, String profileKey, String vin, String supportedPids,
                     FuelType initialFuelType, boolean explicitFuelType) {
        if (adapterInfo != null) this.adapterInfo = adapterInfo;
        if (profileKey != null && !profileKey.trim().isEmpty()) this.profileKey = profileKey.trim();
        if (vin != null && !vin.trim().isEmpty()) this.maskedVin = BackupLibrary.maskVin(vin);
        if (supportedPids != null) this.supportedPids = supportedPids;
        if (initialFuelType != null && (!this.fuelTypeExplicit || explicitFuelType)) {
            this.fuelType = initialFuelType;
            this.fuelTypeExplicit = explicitFuelType && initialFuelType != FuelType.UNKNOWN;
        }
    }

    void setStartMilSummary(String mil) {
        if (mil != null && !mil.isEmpty()) {
            this.startMilSummary = mil;
            applyMonitorIgnitionType(mil);
        }
    }

    void setEndMilSummary(String mil) {
        if (mil != null && !mil.isEmpty()) {
            this.endMilSummary = mil;
            applyMonitorIgnitionType(mil);
        }
    }

    private void applyMonitorIgnitionType(String mil) {
        if (mil == null) return;
        String lower = mil.toLowerCase(Locale.ROOT);
        if (lower.contains("compression")) {
            this.fuelType = FuelType.DIESEL;
            this.fuelTypeExplicit = true;
        } else if (lower.contains("spark")) {
            this.fuelType = FuelType.PETROL;
            this.fuelTypeExplicit = true;
        }
    }

    private void clearPendingHeld() {
        pendingUnclassifiedSpeedMs = 0L;
        pendingHeldObdKm = 0.0;
        pendingHeldObdMs = 0L;
        pendingHeldFuelLiters = 0.0;
        pendingHeldFuelMs = 0L;
        pendingHeldObdPairedFuelLiters = 0.0;
        pendingHeldObdPairedDistKm = 0.0;
        pendingHeldObdPairedMs = 0L;
    }

    private void flushPendingHeldObdFallback() {
        if (pendingHeldObdMs > 0L) {
            fusedDistanceKm += pendingHeldObdKm;
            obdFallbackTimeMs += pendingHeldObdMs;
            distanceCoveredTimeMs += pendingHeldObdMs;
        }
        if (pendingHeldObdPairedMs > 0L) {
            pairedFuelLiters += pendingHeldObdPairedFuelLiters;
            pairedDistanceKm += pendingHeldObdPairedDistKm;
            pairedFuelDistTimeMs += pendingHeldObdPairedMs;
        }
        clearPendingHeld();
    }

    synchronized LiveState record(long nowMs, String isoTime, List<VehicleCheck.TelemetryItem> items, GpsFix gps) {
        return record(nowMs, nowMs, isoTime, items, gps);
    }

    synchronized LiveState record(long wallMs, long monoMs, String isoTime,
                                  List<VehicleCheck.TelemetryItem> items, GpsFix gps) {
        if (firstSampleMonoMs < 0L) firstSampleMonoMs = monoMs;
        long rawElapsed = Math.max(0L, monoMs - firstSampleMonoMs);
        long elapsedMs = Math.max(lastElapsedMs, rawElapsed);
        long dtMs = (lastSampleMonoMs >= 0L) ? Math.max(0L, Math.min(15000L, monoMs - lastSampleMonoMs)) : 0L;
        if (lastSampleMonoMs < 0L || monoMs > lastSampleMonoMs) {
            lastSampleMonoMs = monoMs;
        }
        lastElapsedMs = elapsedMs;
        totalSamples++;

        Map<String, String> valMap = new LinkedHashMap<>();
        Map<String, Double> numMap = new LinkedHashMap<>();
        List<String> activeAlerts = new ArrayList<>();
        boolean sampleAlertTransition = false;

        double obdSpeed = Double.NaN;
        double rpm = Double.NaN;
        double fuelRateLh = Double.NaN;
        double mafGs = Double.NaN;
        double engineLoadPct = Double.NaN;
        double pedalDPct = Double.NaN;
        double commandedEgrPct = Double.NaN;
        double dpfTempMaxC = Double.NaN;
        boolean sawMeasuredEgrErrorThisCycle = false;

        // Validate GPS freshness, trip boundary (#207), provider arbitration (#196), and uniqueness (#104, #130):
        GpsFix freshCandidate = null;
        boolean reusedRecentGps = false;
        if (gps != null && gps.validCoords()) {
            boolean beforeTrip = gps.timestampMs > 0L && startWallMs > 0L
                    && gps.timestampMs < (startWallMs - 1_000L);
            long ageMs = gps.timestampMs > 0L ? (wallMs - gps.timestampMs) : 0L;
            if (!beforeTrip && ageMs >= -5_000L && ageMs <= GPS_STALE_MS) {
                if (gps.timestampMs > lastSeenGpsTimestampMs) {
                    freshCandidate = gps;
                } else {
                    reusedRecentGps = true;
                }
            }
        }

        // Arbitrate coarse/NETWORK fixes against recent accurate GPS lock (#196), and allow
        // teleport re-anchoring when incoming GPS accuracy is markedly better or mutually consistent.
        GpsFix newValidGps = freshCandidate;
        if (newValidGps != null && lastValidGps != null) {
            long gapMs = newValidGps.timestampMs - lastValidGps.timestampMs;
            boolean rejectCoarseOverlay = gapMs >= 0L && gapMs < 10_000L
                    && ((isGpsProvider(lastValidGps.provider) && isNetworkProvider(newValidGps.provider))
                    || (lastValidGps.hasAccuracy && newValidGps.hasAccuracy
                            && lastValidGps.accuracyM <= 50f
                            && newValidGps.accuracyM > Math.max(80f, lastValidGps.accuracyM * 3f)));
            if (rejectCoarseOverlay) {
                newValidGps = null;
                reusedRecentGps = (lastValidGps.timestampMs > 0L
                        && (wallMs - lastValidGps.timestampMs) <= GPS_STALE_MS);
            } else {
                double jumpM = haversineMeters(lastValidGps.lat, lastValidGps.lon, newValidGps.lat, newValidGps.lon);
                long jumpDtMs = Math.max(250L, newValidGps.timestampMs - lastValidGps.timestampMs);
                double jumpKmh = (jumpM / (jumpDtMs / 1000.0)) * 3.6;
                if (jumpM > 500.0 && jumpKmh > 260.0) {
                    boolean muchMoreAccurate = newValidGps.hasAccuracy && newValidGps.accuracyM <= 50f
                            && (!lastValidGps.hasAccuracy || lastValidGps.accuracyM > 100f
                                    || lastValidGps.accuracyM >= newValidGps.accuracyM * 4f);
                    boolean gpsReplacingNetwork = isGpsProvider(newValidGps.provider)
                            && isNetworkProvider(lastValidGps.provider)
                            && (!newValidGps.hasAccuracy || newValidGps.accuracyM <= 50f);
                    if (muchMoreAccurate || gpsReplacingNetwork) {
                        // Re-anchor to accurate satellite fix without crediting the coarse jump as distance (#196).
                        gpsRealOutage = true;
                        pendingReanchorGps = null;
                        pendingReanchorStreak = 0;
                    } else {
                        if (pendingReanchorGps != null && newValidGps.timestampMs <= pendingReanchorGps.timestampMs) {
                            // Repeated held pending fix while OBD polls faster than GPS (#239):
                            // ignore without resetting pendingReanchorStreak or pendingReanchorGps.
                            newValidGps = null;
                        } else {
                            boolean consistentWithPending = false;
                            if (pendingReanchorGps != null) {
                                long pDt = newValidGps.timestampMs - pendingReanchorGps.timestampMs;
                                if (pDt > 0L && pDt <= 15_000L) {
                                    double pDist = haversineMeters(pendingReanchorGps.lat, pendingReanchorGps.lon,
                                            newValidGps.lat, newValidGps.lon);
                                    double pKmh = (pDist / (Math.max(250L, pDt) / 1000.0)) * 3.6;
                                    consistentWithPending = (pKmh <= 260.0);
                                }
                            }
                            if (consistentWithPending) {
                                pendingReanchorGps = newValidGps;
                                pendingReanchorStreak++;
                                if (pendingReanchorStreak >= 3) {
                                    // 3 consecutive mutually consistent fixes confirm real position shift (#196).
                                    gpsRealOutage = true;
                                    pendingReanchorGps = null;
                                    pendingReanchorStreak = 0;
                                } else {
                                    newValidGps = null;
                                }
                            } else {
                                pendingReanchorGps = newValidGps;
                                pendingReanchorStreak = 1;
                                newValidGps = null;
                            }
                        }
                    }
                } else {
                    pendingReanchorGps = null;
                    pendingReanchorStreak = 0;
                }
            }
        }

        // Pre-scan Engine monitor (ignition type) and Commanded EGR (to suppress closed-EGR transition math spikes).
        if (items != null) {
            for (VehicleCheck.TelemetryItem it : items) {
                if (it == null || it.label == null || it.value == null
                        || !InspectionReport.isMeasuredValue(it.value)) continue;
                if ("Engine monitor".equals(it.label)) {
                    applyMonitorIgnitionType(it.value);
                } else if (ChannelKey.COMMANDED_EGR.matches(it.label)) {
                    double v = SensorAlerts.parseLeadingNumber(it.value);
                    if (!Double.isNaN(v)) commandedEgrPct = v;
                }
            }
        }

        if (items != null) {
            for (VehicleCheck.TelemetryItem it : items) {
                if (it == null || it.label == null || it.value == null) continue;
                valMap.put(it.label, it.value);
                if (InspectionReport.isMeasuredValue(it.value)) {
                    double parsed = SensorAlerts.parseLeadingNumber(it.value);
                    if (!Double.isNaN(parsed)) {
                        numMap.put(it.label, parsed);
                        String unit = unitForChannel(it.label, it.value);
                        ChannelStats cs = channels.get(it.label);
                        if (cs == null) {
                            cs = new ChannelStats(it.label, unit);
                            channels.put(it.label, cs);
                        }
                        cs.record(parsed, elapsedMs, newValidGps);

                        if (ChannelKey.SPEED.matches(it.label)) {
                            obdSpeed = parsed;
                            if (parsed > maxObdSpeedKmh) maxObdSpeedKmh = parsed;
                        } else if (ChannelKey.RPM.matches(it.label)) {
                            rpm = parsed;
                        } else if (ChannelKey.FUEL_RATE.matches(it.label)) {
                            fuelRateLh = parsed;
                        } else if (ChannelKey.MAF.matches(it.label)) {
                            mafGs = parsed;
                        } else if (ChannelKey.LOAD.matches(it.label)) {
                            engineLoadPct = parsed;
                        } else if (ChannelKey.PEDAL_D.matches(it.label)) {
                            pedalDPct = parsed;
                        } else if (ChannelKey.CATALYST_B1S1.matches(it.label)
                                || ChannelKey.CATALYST_B1S2.matches(it.label)) {
                            if (Double.isNaN(dpfTempMaxC) || parsed > dpfTempMaxC) {
                                dpfTempMaxC = parsed;
                            }
                        }
                    }
                    SensorAlerts.Alert al = SensorAlerts.evaluate(it.label, it.value);
                    if (ChannelKey.EGR_ERROR.matches(it.label) && !Double.isNaN(parsed)) {
                        sawMeasuredEgrErrorThisCycle = true;
                        // On diesel ECUs, (Actual - Commanded) / Commanded blows up to ±100% during 1-sample transitions
                        // when Commanded EGR is near 0%. Gate on Commanded EGR >= 10%, >= 3 consecutive samples,
                        // and reset across prolonged polling gaps (#141).
                        boolean closedEgr = !Double.isNaN(commandedEgrPct) && commandedEgrPct < 10.0;
                        if (lastEgrEligibleElapsedMs >= 0L
                                && (elapsedMs - lastEgrEligibleElapsedMs) > EGR_STREAK_MAX_GAP_MS) {
                            egrAlertStreak = 0;
                        }
                        if (al.isActive() && !closedEgr) {
                            egrAlertStreak++;
                            lastEgrEligibleElapsedMs = elapsedMs;
                            if (egrAlertStreak < 3) {
                                al = SensorAlerts.Alert.NONE;
                            }
                        } else {
                            egrAlertStreak = 0;
                            lastEgrEligibleElapsedMs = -1L;
                            al = SensorAlerts.Alert.NONE;
                        }
                    }
                    if (al.isActive()) {
                        activeAlerts.add(it.label + ": " + al.message);
                        if (recordAlertEvent(elapsedMs, isoTime, it.label, it.value, al.level, al.message, newValidGps)) {
                            sampleAlertTransition = true;
                        }
                    } else {
                        if (lastAlertLevel.remove(it.label) != null) {
                            sampleAlertTransition = true;
                        }
                    }
                }
            }
        }
        // Track distinct >= 550 °C DPF excursions live so sample compaction never under-counts long drives (#229).
        if (!Double.isNaN(dpfTempMaxC)) {
            if (!inLiveDpfExcursion && dpfTempMaxC >= TripTrends.DPF_REGEN_TEMP_C) {
                inLiveDpfExcursion = true;
                liveDpfExcursions++;
            } else if (inLiveDpfExcursion && dpfTempMaxC < 500.0) {
                inLiveDpfExcursion = false;
            }
        }
        // Evaluate EGR debounce eligibility once per cycle: missing or invalid EGR error resets the streak (#141).
        if (!sawMeasuredEgrErrorThisCycle) {
            egrAlertStreak = 0;
            lastEgrEligibleElapsedMs = -1L;
        }

        // Per-interval fuel integration (#105, #106, #142): computed before distance pairing (#131).
        double dtHours = dtMs / 3600000.0;
        boolean fuelCoveredThisInterval = false;
        double intervalFuelLiters = 0.0;
        if (dtMs > 0L) {
            if (!Double.isNaN(fuelRateLh) && fuelRateLh >= 0.0) {
                intervalFuelLiters = fuelRateLh * dtHours;
                estimatedFuelLiters += intervalFuelLiters;
                usedEcuFuelRate = true;
                fuelCoveredTimeMs += dtMs;
                fuelCoveredThisInterval = true;
            } else if (!Double.isNaN(mafGs) && mafGs >= 0.0) {
                boolean useDieselFormula = (fuelType == FuelType.DIESEL);
                if (useDieselFormula) {
                    boolean zeroPedalMoving = !Double.isNaN(pedalDPct) && pedalDPct <= 1.0
                            && !Double.isNaN(obdSpeed) && obdSpeed > 10.0;
                    // Require positive measured load evidence before inferring diesel overrun fuel cut (#142).
                    boolean decelOverrun = zeroPedalMoving && !Double.isNaN(engineLoadPct) && engineLoadPct <= 5.0;
                    if (decelOverrun) {
                        intervalFuelLiters = 0.0;
                        usedLoadAdjustedDieselMaf = true;
                        usedMafFuel = true;
                        fuelCoveredTimeMs += dtMs;
                        fuelCoveredThisInterval = true;
                    } else if (!Double.isNaN(engineLoadPct)) {
                        double loadClamped = Math.max(0.0, Math.min(100.0, engineLoadPct));
                        double afr = Math.max(18.0, 58.0 - 0.55 * loadClamped);
                        double estLh = (mafGs * 3600.0) / (afr * 835.0);
                        intervalFuelLiters = estLh * dtHours;
                        estimatedFuelLiters += intervalFuelLiters;
                        usedLoadAdjustedDieselMaf = true;
                        usedMafFuel = true;
                        fuelCoveredTimeMs += dtMs;
                        fuelCoveredThisInterval = true;
                    } else if (!zeroPedalMoving) {
                        double estLh = (mafGs * 3600.0) / (22.0 * 835.0);
                        intervalFuelLiters = estLh * dtHours;
                        estimatedFuelLiters += intervalFuelLiters;
                        usedMafFuel = true;
                        fuelCoveredTimeMs += dtMs;
                        fuelCoveredThisInterval = true;
                    }
                    // else: zero pedal + moving + missing load is indeterminate (cruise control vs fuel cut);
                    // exclude from fuel coverage instead of falsely crediting 0.0 L at 100% coverage (#142).
                } else {
                    double estLh = (mafGs * 3600.0) / (14.7 * 745.0);
                    intervalFuelLiters = estLh * dtHours;
                    estimatedFuelLiters += intervalFuelLiters;
                    usedMafFuel = true;
                    fuelCoveredTimeMs += dtMs;
                    fuelCoveredThisInterval = true;
                }
            }
        }

        double obdSegKm = (!Double.isNaN(obdSpeed) && dtMs > 0L) ? (obdSpeed * dtHours) : 0.0;
        if (!Double.isNaN(obdSpeed) && dtMs > 0L) {
            obdDistanceKm += obdSegKm;
        }

        // GPS analytics: count ONLY unique fresh fixes (#104), integrate across held fixes (#130),
        // prevent tunnel double-counting (#101), and track paired fuel+distance intervals (#131).
        boolean gpsSegUsedThisInterval = false;
        long acceptedGpsUnclassifiedSpeedMs = 0L;
        double acceptedGpsSegImpliedKmh = Double.NaN;
        if (newValidGps != null) {
            lastSeenGpsTimestampMs = newValidGps.timestampMs;
            gpsFixCount++;
            if (newValidGps.hasSpeed) {
                if (newValidGps.speedKmh > maxGpsSpeedKmh) maxGpsSpeedKmh = newValidGps.speedKmh;
                ChannelStats gs = channels.get("GPS speed");
                if (gs == null) {
                    gs = new ChannelStats("GPS speed", "km/h");
                    channels.put("GPS speed", gs);
                }
                gs.record(newValidGps.speedKmh, elapsedMs, newValidGps);
            }
            if (newValidGps.hasAltitude) {
                hasAltitude = true;
                if (newValidGps.altitudeM < minAltitudeM) minAltitudeM = newValidGps.altitudeM;
                if (newValidGps.altitudeM > maxAltitudeM) maxAltitudeM = newValidGps.altitudeM;
                ChannelStats as = channels.get("Altitude");
                if (as == null) {
                    as = new ChannelStats("Altitude", "m");
                    channels.put("Altitude", as);
                }
                as.record(newValidGps.altitudeM, elapsedMs, newValidGps);
                if (Double.isNaN(lastAnchorAltM)) {
                    lastAnchorAltM = newValidGps.altitudeM;
                } else {
                    double dAlt = newValidGps.altitudeM - lastAnchorAltM;
                    if (Math.abs(dAlt) >= 3.0) {
                        if (dAlt > 0) elevationGainM += dAlt;
                        else elevationLossM += (-dAlt);
                        lastAnchorAltM = newValidGps.altitudeM;
                    }
                }
            }
            if (lastValidGps != null && !gpsRealOutage) {
                boolean goodAcc = (!newValidGps.hasAccuracy || newValidGps.accuracyM <= 50f)
                        && (!lastValidGps.hasAccuracy || lastValidGps.accuracyM <= 50f);
                long segDtMs = newValidGps.timestampMs - lastValidGps.timestampMs;
                if (goodAcc && segDtMs > 0L && segDtMs <= 15_000L) {
                    double segM = haversineMeters(lastValidGps.lat, lastValidGps.lon, newValidGps.lat, newValidGps.lon);
                    double impliedKmh = (segM / (Math.max(250L, segDtMs) / 1000.0)) * 3.6;
                    boolean parkedJitter = (!Double.isNaN(obdSpeed) && obdSpeed < 0.5)
                            && (!newValidGps.hasSpeed || newValidGps.speedKmh < 2.0) && segM < 5.0;
                    if (impliedKmh <= 260.0) {
                        double segKm = (segM >= 1.5 && !parkedJitter) ? (segM / 1000.0) : 0.0;
                        long segCoverageMs = elapsedSinceLastGpsMs + dtMs;
                        long segUnclassifiedMs = pendingUnclassifiedSpeedMs + dtMs;
                        gpsDistanceKm += segKm;
                        fusedDistanceKm += segKm;
                        gpsCoveredTimeMs += segCoverageMs;
                        distanceCoveredTimeMs += segCoverageMs;
                        long segFuelMs = pendingHeldFuelMs + (fuelCoveredThisInterval ? dtMs : 0L);
                        double segFuelLiters = pendingHeldFuelLiters + (fuelCoveredThisInterval ? intervalFuelLiters : 0.0);
                        if (segFuelMs > 0L && segCoverageMs > 0L) {
                            double frac = Math.min(1.0, (double) segFuelMs / (double) segCoverageMs);
                            pairedDistanceKm += segKm * frac;
                            pairedFuelLiters += segFuelLiters;
                            pairedFuelDistTimeMs += Math.min(segCoverageMs, segFuelMs);
                        }
                        clearPendingHeld();
                        gpsSegUsedThisInterval = true;
                        acceptedGpsUnclassifiedSpeedMs = segUnclassifiedMs;
                        acceptedGpsSegImpliedKmh = (segKm > 0.0) ? impliedKmh : 0.0;
                    }
                }
            }
            if (!gpsSegUsedThisInterval) {
                flushPendingHeldObdFallback();
                if (!Double.isNaN(obdSpeed) && dtMs > 0L) {
                    fusedDistanceKm += obdSegKm;
                    obdFallbackTimeMs += dtMs;
                    distanceCoveredTimeMs += dtMs;
                    if (fuelCoveredThisInterval) {
                        pairedFuelLiters += intervalFuelLiters;
                        pairedDistanceKm += obdSegKm;
                        pairedFuelDistTimeMs += dtMs;
                    }
                }
            }
            lastValidGps = newValidGps;
            gpsRealOutage = false;
            elapsedSinceLastGpsMs = 0L;
            pendingUnclassifiedSpeedMs = 0L;

            if (!Double.isNaN(obdSpeed) && newValidGps.hasSpeed
                    && obdSpeed >= 25.0 && newValidGps.speedKmh >= 25.0
                    && (!newValidGps.hasAccuracy || newValidGps.accuracyM <= 20f)) {
                speedoOffsetSum += ((obdSpeed - newValidGps.speedKmh) / newValidGps.speedKmh) * 100.0;
                speedoOffsetCount++;
            }
        } else if (reusedRecentGps && lastValidGps != null && !gpsRealOutage
                && (elapsedSinceLastGpsMs + dtMs) <= GPS_STALE_MS) {
            // Held recent GPS fix while OBD polls faster than GPS (#130): defer OBD fallback until next fix or real outage.
            if (dtMs > 0L) {
                elapsedSinceLastGpsMs += dtMs;
                if (fuelCoveredThisInterval) {
                    pendingHeldFuelLiters += intervalFuelLiters;
                    pendingHeldFuelMs += dtMs;
                }
                if (!Double.isNaN(obdSpeed)) {
                    pendingHeldObdKm += obdSegKm;
                    pendingHeldObdMs += dtMs;
                    if (fuelCoveredThisInterval) {
                        pendingHeldObdPairedFuelLiters += intervalFuelLiters;
                        pendingHeldObdPairedDistKm += obdSegKm;
                        pendingHeldObdPairedMs += dtMs;
                    }
                } else {
                    pendingUnclassifiedSpeedMs += dtMs;
                }
            }
        } else {
            // Real GPS outage or OBD-only mode: flush any held OBD fallback and mark outage (#101, #130).
            flushPendingHeldObdFallback();
            if (lastValidGps != null && dtMs > 0L) {
                gpsRealOutage = true;
            }
            elapsedSinceLastGpsMs = 0L;
            pendingUnclassifiedSpeedMs = 0L;
            if (!Double.isNaN(obdSpeed) && dtMs > 0L) {
                fusedDistanceKm += obdSegKm;
                obdFallbackTimeMs += dtMs;
                distanceCoveredTimeMs += dtMs;
                if (fuelCoveredThisInterval) {
                    pairedFuelLiters += intervalFuelLiters;
                    pairedDistanceKm += obdSegKm;
                    pairedFuelDistTimeMs += dtMs;
                }
            }
        }

        // Time-based zone/band integrations: use ONLY fresh current-sample values (no expired stale fallback, #100),
        // and when OBD speed is absent credit ONLY previously unclassified held-GPS time + current dtMs (#206, #240)
        // so intermittent OBD dropouts never double-count already-classified movingTimeMs/speedZoneMs.
        double effectiveSpeed = !Double.isNaN(obdSpeed) ? obdSpeed
                : (newValidGps != null && newValidGps.hasSpeed ? newValidGps.speedKmh : Double.NaN);
        double effectiveRpm = rpm;

        if (!Double.isNaN(obdSpeed)) {
            if (dtMs > 0L) {
                classifySpeedInterval(obdSpeed, dtMs);
            }
        } else if (gpsSegUsedThisInterval && acceptedGpsUnclassifiedSpeedMs > 0L) {
            double segSpd = (newValidGps != null && newValidGps.hasSpeed)
                    ? newValidGps.speedKmh : acceptedGpsSegImpliedKmh;
            if (!Double.isNaN(segSpd)) {
                classifySpeedInterval(segSpd, acceptedGpsUnclassifiedSpeedMs);
            }
        } else if (dtMs > 0L && newValidGps != null && newValidGps.hasSpeed) {
            classifySpeedInterval(newValidGps.speedKmh, dtMs);
        }

        if (dtMs > 0L && !Double.isNaN(effectiveRpm)) {
            if (effectiveRpm < 1000.0) rpmBandMs[0] += dtMs;
            else if (effectiveRpm < 2000.0) rpmBandMs[1] += dtMs;
            else if (effectiveRpm < 3000.0) rpmBandMs[2] += dtMs;
            else rpmBandMs[3] += dtMs;
        }

        Sample s = new Sample(totalSamples, elapsedMs, wallMs, isoTime, newValidGps, valMap, numMap,
                activeAlerts, sampleAlertTransition);
        samples.add(s);
        if (samples.size() > MAX_RETAINED_SAMPLES) {
            compactOldSamples();
        }

        double distKm = fusedDistanceKm + pendingHeldObdKm;
        String gpsStat;
        if (newValidGps != null) {
            gpsStat = String.format(Locale.ROOT, "GPS ±%.0fm", newValidGps.hasAccuracy ? newValidGps.accuracyM : 0f);
        } else if (reusedRecentGps && gps != null) {
            gpsStat = String.format(Locale.ROOT, "GPS ±%.0fm (held)", gps.hasAccuracy ? gps.accuracyM : 0f);
        } else {
            gpsStat = gpsFixCount > 0 ? "GPS searching…" : "OBD only (no GPS)";
        }
        boolean hasSpd = !Double.isNaN(effectiveSpeed);
        boolean hasRpmVal = !Double.isNaN(effectiveRpm);
        return new LiveState(true, elapsedMs, totalSamples, gpsFixCount, distKm,
                hasSpd ? effectiveSpeed : Double.NaN, hasSpd,
                hasRpmVal ? effectiveRpm : Double.NaN, hasRpmVal,
                gpsStat, latestAlert, totalObservedAlerts,
                items == null ? Collections.<VehicleCheck.TelemetryItem>emptyList() : items);
    }

    private void classifySpeedInterval(double speedKmh, long durationMs) {
        if (durationMs <= 0L || Double.isNaN(speedKmh) || Double.isInfinite(speedKmh)) return;
        speedClassifiedTimeMs += durationMs;
        if (speedKmh >= 1.0) {
            movingTimeMs += durationMs;
            if (speedKmh < 50.0) speedZoneMs[1] += durationMs;
            else if (speedKmh < 90.0) speedZoneMs[2] += durationMs;
            else speedZoneMs[3] += durationMs;
        } else {
            idleTimeMs += durationMs;
            speedZoneMs[0] += durationMs;
        }
    }

    /**
     * Returns true when a new deduplicated AlertEvent was recorded (escalation or 30s cooldown expiry).
     * Tracks lastLoggedAlertLevel separately from active state so a brief OK reading during cooldown
     * cannot suppress a subsequent CRITICAL escalation (#139), and evicts lower-severity events when
     * at MAX_ALERT_EVENTS so critical alerts are never crowded out (#133).
     */
    private boolean recordAlertEvent(long elapsedMs, String isoTime, String sensor, String value,
                                     SensorAlerts.Level level, String message, GpsFix gps) {
        SensorAlerts.Level prevActive = lastAlertLevel.get(sensor);
        SensorAlerts.Level prevLogged = lastLoggedAlertLevel.get(sensor);
        Long prevTime = alertCooldownMs.get(sensor);
        boolean cooledDown = prevTime == null || (elapsedMs - prevTime.longValue()) >= 30000L;
        boolean escalated = !cooledDown && prevLogged != null && level.ordinal() > prevLogged.ordinal();
        boolean changed = prevActive == null || prevActive != level;
        lastAlertLevel.put(sensor, level);
        latestAlert = sensor + ": " + message;
        if (escalated || cooledDown) {
            totalObservedAlerts++;
            alertCooldownMs.put(sensor, Long.valueOf(elapsedMs));
            lastLoggedAlertLevel.put(sensor, level);
            AlertEvent ev = new AlertEvent(elapsedMs, isoTime, sensor, value, level, message,
                    gps != null && gps.validCoords(),
                    gps != null ? gps.lat : 0.0, gps != null ? gps.lon : 0.0);
            if (alertEvents.size() < MAX_ALERT_EVENTS) {
                alertEvents.add(ev);
            } else {
                // Evict oldest strictly lower-severity event (preferring INFO then WARN) so CRITICAL is never dropped (#133).
                int evictIdx = -1;
                SensorAlerts.Level lowestLevel = level;
                for (int i = 0; i < alertEvents.size(); i++) {
                    SensorAlerts.Level lv = alertEvents.get(i).level;
                    if (lv.ordinal() < lowestLevel.ordinal()) {
                        lowestLevel = lv;
                        evictIdx = i;
                        if (lv == SensorAlerts.Level.INFO) break;
                    }
                }
                if (evictIdx >= 0) {
                    alertEvents.remove(evictIdx);
                    alertEvents.add(ev);
                }
            }
            return true;
        }
        return changed;
    }

    /**
     * Strictly bounds retained samples to <= MAX_RETAINED_SAMPLES regardless of sustained alerts (#99).
     * Always preserves start sample, recent window, alert state transitions (capped within budget),
     * and evenly thinned historical samples; cumulative ChannelStats and AlertEvents remain exact.
     */
    private void compactOldSamples() {
        compacted = true;
        int targetSize = MAX_RETAINED_SAMPLES * 3 / 4; // 9,000
        int keepRecent = MAX_RETAINED_SAMPLES / 3;     // 4,000
        int total = samples.size();
        int split = Math.max(1, total - keepRecent);
        int olderBudget = Math.max(1, targetSize - (total - split));

        boolean[] keep = new boolean[split];
        keep[0] = true;
        int kept = 1;

        // 1. Prioritize alert-transition rows (capped at 25% of olderBudget so sustained alternating alerts stay bounded).
        List<Integer> transitions = new ArrayList<>();
        for (int i = 1; i < split; i++) {
            if (samples.get(i).alertTransition) transitions.add(Integer.valueOf(i));
        }
        int transCap = Math.max(1, olderBudget / 4);
        if (!transitions.isEmpty()) {
            if (transitions.size() <= transCap) {
                for (Integer ti : transitions) {
                    if (!keep[ti.intValue()]) { keep[ti.intValue()] = true; kept++; }
                }
            } else {
                for (int k = 0; k < transCap; k++) {
                    int idx = transitions.get((int) ((long) k * transitions.size() / transCap)).intValue();
                    if (!keep[idx]) { keep[idx] = true; kept++; }
                }
            }
        }

        // 2. Fill remaining olderBudget uniformly across [1 .. split - 1]
        int remaining = olderBudget - kept;
        if (remaining > 0 && split > 1) {
            double step = (double) (split - 1) / remaining;
            if (step < 1.0) step = 1.0;
            for (double pos = 1.0; pos < split && kept < olderBudget; pos += step) {
                int idx = Math.min(split - 1, (int) Math.round(pos));
                if (!keep[idx]) {
                    keep[idx] = true;
                    kept++;
                }
            }
        }

        List<Sample> out = new ArrayList<>(targetSize);
        for (int i = 0; i < split; i++) {
            if (keep[i]) out.add(samples.get(i));
        }
        for (int i = split; i < total; i++) {
            out.add(samples.get(i));
        }
        samples.clear();
        samples.addAll(out);
    }

    synchronized TripSummary buildSummary(String stopReason, long endWallMs, String endedIso) {
        return buildSummary(stopReason, endWallMs, endWallMs, endedIso);
    }

    synchronized TripSummary buildSummary(String stopReason, long endWallMs, long endMonoMs, String endedIso) {
        long durationMs = (firstSampleMonoMs >= 0L && lastSampleMonoMs >= firstSampleMonoMs)
                ? Math.max(lastElapsedMs, lastSampleMonoMs - firstSampleMonoMs)
                : Math.max(0L, endMonoMs - startMonoMs);
        double sampleRateHz = (totalSamples >= 2 && durationMs > 0L)
                ? ((totalSamples - 1) * 1000.0 / durationMs) : 0.0;

        // Include any trailing held-GPS OBD fallback without mutating live recorder state (#130).
        double effFusedDistKm = fusedDistanceKm + pendingHeldObdKm;
        long effObdFallbackMs = obdFallbackTimeMs + pendingHeldObdMs;
        long effDistCoveredMs = distanceCoveredTimeMs + pendingHeldObdMs;
        double effPairedFuelL = pairedFuelLiters + pendingHeldObdPairedFuelLiters;
        double effPairedDistKm = pairedDistanceKm + pendingHeldObdPairedDistKm;
        long effPairedMs = pairedFuelDistTimeMs + pendingHeldObdPairedMs;

        int gpsCovPct = durationMs > 0L ? (int) Math.round(Math.min(100.0, gpsCoveredTimeMs * 100.0 / durationMs)) : 0;
        int distCovPct = durationMs > 0L ? (int) Math.round(Math.min(100.0, effDistCoveredMs * 100.0 / durationMs)) : 0;
        int speedCovPct = durationMs > 0L ? (int) Math.round(Math.min(100.0, speedClassifiedTimeMs * 100.0 / durationMs)) : 0;
        int fuelCovPct = durationMs > 0L ? (int) Math.round(Math.min(100.0, fuelCoveredTimeMs * 100.0 / durationMs)) : 0;
        int pairedCovPct = durationMs > 0L ? (int) Math.round(Math.min(100.0, effPairedMs * 100.0 / durationMs)) : 0;

        String distSource;
        if (gpsCoveredTimeMs > 0L && effObdFallbackMs > 0L) {
            distSource = String.format(Locale.ROOT, "Hybrid (GPS %d%% + OBD fallback)", gpsCovPct);
        } else if (gpsCoveredTimeMs > 0L) {
            distSource = distCovPct < 90 ? String.format(Locale.ROOT, "GPS (%d%% coverage)", distCovPct) : "GPS";
        } else if (effObdFallbackMs > 0L) {
            distSource = distCovPct < 90 ? String.format(Locale.ROOT, "OBD integrated (%d%% coverage)", distCovPct) : "OBD integrated";
        } else {
            distSource = "Unavailable";
        }

        double distKm = effFusedDistKm;
        double avgSpeed = (durationMs > 0L && distCovPct >= 50) ? (distKm / (durationMs / 3600000.0)) : 0.0;
        double avgMoving = (movingTimeMs > 0L && distCovPct >= 50 && speedCovPct >= 50)
                ? (distKm / (movingTimeMs / 3600000.0)) : 0.0;
        double maxSpeed = Math.max(maxObdSpeedKmh, maxGpsSpeedKmh);
        boolean hasSpdOff = speedoOffsetCount >= 5;
        double spdOff = hasSpdOff ? (speedoOffsetSum / speedoOffsetCount) : 0.0;

        String fSource = buildFuelSourceLabel(fuelCovPct, pairedCovPct);
        // Compute L/100 km strictly over paired intervals with BOTH fuel and distance coverage (#131).
        double avgFuel = (effPairedDistKm >= 0.2 && effPairedFuelL > 0.0 && pairedCovPct >= 50)
                ? (effPairedFuelL / effPairedDistKm) * 100.0 : 0.0;

        return new TripSummary(
                tripId, appVersion, startedIso,
                (endedIso == null || endedIso.isEmpty()) ? formatIso(endWallMs) : endedIso,
                stopReason == null ? "Stopped" : stopReason,
                adapterInfo, profileKey, maskedVin, supportedPids,
                startMilSummary, endMilSummary, fuelType,
                durationMs, movingTimeMs, idleTimeMs,
                totalSamples, gpsFixCount, sampleRateHz,
                gpsDistanceKm, obdDistanceKm, distKm, distSource,
                avgSpeed, avgMoving, maxSpeed, maxGpsSpeedKmh,
                hasSpdOff, spdOff,
                hasAltitude, elevationGainM, elevationLossM,
                hasAltitude ? minAltitudeM : 0.0, hasAltitude ? maxAltitudeM : 0.0,
                estimatedFuelLiters, avgFuel, fSource, fuelCovPct, pairedCovPct, gpsCovPct,
                speedZoneMs, rpmBandMs,
                channels, alertEvents, totalObservedAlerts, samples, "", compacted, false,
                "", "", effPairedFuelL, effPairedDistKm, liveDpfExcursions);
    }

    private String buildFuelSourceLabel(int fuelCovPct, int pairedCovPct) {
        String mafDesc = fuelType == FuelType.DIESEL
                ? (usedLoadAdjustedDieselMaf ? "MAF (diesel, load-adjusted AFR)" : "MAF (diesel, AFR 22:1)")
                : (fuelType == FuelType.PETROL
                ? "MAF (petrol, AFR 14.7:1)"
                : "MAF (fuel type unknown, petrol 14.7:1 assumed)");
        String base;
        if (usedEcuFuelRate && usedMafFuel) {
            base = "Mixed: ECU Fuel Rate (01 5E) + " + mafDesc;
        } else if (usedEcuFuelRate) {
            base = "ECU Fuel Rate (01 5E)";
        } else if (usedMafFuel) {
            base = "Estimated from " + mafDesc;
        } else {
            return "";
        }
        if (pairedCovPct < 90 && pairedCovPct != fuelCovPct) {
            return base + " (" + fuelCovPct + "% fuel, " + pairedCovPct + "% paired coverage)";
        }
        if (fuelCovPct > 0 && fuelCovPct < 90) {
            return base + " (" + fuelCovPct + "% coverage)";
        }
        return base;
    }

    synchronized int totalSampleCount() {
        return totalSamples;
    }

    // =========================================================================
    // Local Trip Vault (.dctrip) Persistence (#102, #113, #121)
    // =========================================================================

    static File saveToDirectory(File tripsDir, TripSummary trip) {
        if (tripsDir == null || trip == null) return null;
        if (!tripsDir.exists() && !tripsDir.mkdirs()) return null;
        if (!tripsDir.isDirectory()) return null;
        String baseName = trip.suggestedFileName("");
        File out = uniqueTripFile(tripsDir, baseName);
        if (out == null) return null;
        return writeTripFile(out, trip) ? out : null;
    }

    /**
     * Atomically updates notes and tags on an existing saved .dctrip file in place,
     * preserving the exact filename and every recorded sample, channel, and alert.
     */
    static boolean updateTripMetadata(File tripFile, String notes, String tags) {
        if (tripFile == null || !tripFile.isFile()) return false;
        TripSummary existing = loadFromFile(tripFile);
        if (existing == null || existing.truncated) return false;
        TripSummary updated = existing.withNotesAndTags(notes, tags);
        return writeTripFile(tripFile, updated);
    }

    private static boolean writeTripFile(File out, TripSummary trip) {
        if (out == null || trip == null) return false;
        File dir = out.getParentFile();
        if (dir == null) return false;
        File tmp = null;
        try {
            if (!dir.exists() && !dir.mkdirs()) return false;
            tmp = new File(dir, "." + out.getName() + "." + System.nanoTime() + ".tmp");
            try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8))) {
                w.write(FORMAT_V3 + "\n");
                writeMeta(w, "tripId", trip.tripId);
                writeMeta(w, "appVersion", trip.appVersion);
                writeMeta(w, "startedIso", trip.startedIso);
                writeMeta(w, "endedIso", trip.endedIso);
                writeMeta(w, "stopReason", trip.stopReason);
                writeMeta(w, "adapterInfo", trip.adapterInfo);
                writeMeta(w, "profileKey", trip.profileKey);
                writeMeta(w, "maskedVin", BackupLibrary.maskVin(trip.maskedVin));
                writeMeta(w, "supportedPids", trip.supportedPids);
                writeMeta(w, "startMil", trip.startMilSummary);
                writeMeta(w, "endMil", trip.endMilSummary);
                writeMeta(w, "fuelType", trip.fuelType.wire);
                writeMeta(w, "diesel", Boolean.toString(trip.diesel));
                writeMeta(w, "durationMs", Long.toString(trip.durationMs));
                writeMeta(w, "movingTimeMs", Long.toString(trip.movingTimeMs));
                writeMeta(w, "idleTimeMs", Long.toString(trip.idleTimeMs));
                writeMeta(w, "totalSamples", Integer.toString(trip.totalSamples));
                writeMeta(w, "retainedSamples", Integer.toString(trip.samples.size()));
                writeMeta(w, "compacted", Boolean.toString(trip.compacted));
                writeMeta(w, "gpsFixCount", Integer.toString(trip.gpsFixCount));
                writeMeta(w, "sampleRateHz", fmtD(trip.sampleRateHz));
                writeMeta(w, "gpsDistanceKm", fmtD(trip.gpsDistanceKm));
                writeMeta(w, "obdDistanceKm", fmtD(trip.obdDistanceKm));
                writeMeta(w, "distanceKm", fmtD(trip.distanceKm));
                writeMeta(w, "distanceSource", trip.distanceSource);
                writeMeta(w, "avgSpeedKmh", fmtD(trip.avgSpeedKmh));
                writeMeta(w, "avgMovingSpeedKmh", fmtD(trip.avgMovingSpeedKmh));
                writeMeta(w, "maxSpeedKmh", fmtD(trip.maxSpeedKmh));
                writeMeta(w, "maxGpsSpeedKmh", fmtD(trip.maxGpsSpeedKmh));
                writeMeta(w, "hasSpeedoOffset", Boolean.toString(trip.hasSpeedoOffset));
                writeMeta(w, "speedoOffsetPct", fmtD(trip.speedoOffsetPct));
                writeMeta(w, "hasAltitude", Boolean.toString(trip.hasAltitude));
                writeMeta(w, "elevationGainM", fmtD(trip.elevationGainM));
                writeMeta(w, "elevationLossM", fmtD(trip.elevationLossM));
                writeMeta(w, "minAltitudeM", fmtD(trip.minAltitudeM));
                writeMeta(w, "maxAltitudeM", fmtD(trip.maxAltitudeM));
                writeMeta(w, "estimatedFuelLiters", fmtD(trip.estimatedFuelLiters));
                writeMeta(w, "avgFuelL100Km", fmtD(trip.avgFuelL100Km));
                writeMeta(w, "pairedFuelLiters", fmtD(trip.pairedFuelLiters));
                writeMeta(w, "pairedDistanceKm", fmtD(trip.pairedDistanceKm));
                writeMeta(w, "dpfExcursionCount", Integer.toString(trip.dpfExcursionCount));
                writeMeta(w, "fuelSource", trip.fuelSource);
                writeMeta(w, "fuelCoveragePct", Integer.toString(trip.fuelCoveragePct));
                writeMeta(w, "pairedFuelDistCoveragePct", Integer.toString(trip.pairedFuelDistCoveragePct));
                writeMeta(w, "gpsCoveragePct", Integer.toString(trip.gpsCoveragePct));
                writeMeta(w, "totalObservedAlerts", Integer.toString(trip.totalObservedAlerts));
                writeMeta(w, "speedZoneMs", trip.speedZoneMs[0] + "," + trip.speedZoneMs[1] + "," + trip.speedZoneMs[2] + "," + trip.speedZoneMs[3]);
                writeMeta(w, "rpmBandMs", trip.rpmBandMs[0] + "," + trip.rpmBandMs[1] + "," + trip.rpmBandMs[2] + "," + trip.rpmBandMs[3]);
                if (!trip.tags.isEmpty()) {
                    writeMeta(w, "tags", trip.tags);
                }
                if (!trip.notes.isEmpty()) {
                    w.write("notes\t" + encodeMultilineMeta(trip.notes) + "\n");
                }

                w.write("#CHANNELS\n");
                for (ChannelStats cs : trip.channels.values()) {
                    w.write(cleanTab(cs.name) + "\t" + cleanTab(cs.unit) + "\t" + cs.count + "\t"
                            + fmtD(cs.min) + "\t" + fmtD(cs.max) + "\t" + fmtD(cs.sum) + "\t"
                            + cs.minElapsedMs + "\t" + cs.maxElapsedMs + "\t"
                            + cs.hasMaxGps + "\t" + fmtD(cs.maxLat) + "\t" + fmtD(cs.maxLon) + "\n");
                }

                w.write("#ALERTS\n");
                for (AlertEvent ae : trip.alertEvents) {
                    w.write(ae.elapsedMs + "\t" + cleanTab(ae.isoTime) + "\t" + cleanTab(ae.sensor) + "\t"
                            + cleanTab(ae.value) + "\t" + ae.level.name() + "\t" + cleanTab(ae.message) + "\t"
                            + ae.hasGps + "\t" + fmtD(ae.lat) + "\t" + fmtD(ae.lon) + "\n");
                }

                List<String> valCols = collectValueColumns(trip.samples);
                w.write("#SAMPLES");
                for (String col : valCols) {
                    w.write("\t" + cleanTab(col));
                }
                w.write("\n");
                for (Sample s : trip.samples) {
                    // Format v3 keeps original s.index (#113) AND persists GPS acquisition timestamp separately (#136).
                    w.write(s.index + "\t" + s.elapsedMs + "\t" + s.timestampMs + "\t" + cleanTab(s.isoTime) + "\t");
                    if (s.gps != null && s.gps.validCoords()) {
                        w.write(fmtCoord(s.gps.lat) + "\t" + fmtCoord(s.gps.lon) + "\t"
                                + (s.gps.hasAltitude ? fmtD(s.gps.altitudeM) : "") + "\t"
                                + (s.gps.hasSpeed ? fmtD(s.gps.speedKmh) : "") + "\t"
                                + (s.gps.hasAccuracy ? fmtD(s.gps.accuracyM) : "") + "\t"
                                + (s.gps.timestampMs > 0L ? Long.toString(s.gps.timestampMs) : "") + "\t");
                    } else {
                        w.write("\t\t\t\t\t\t");
                    }
                    w.write(cleanTab(joinAlerts(s.alerts)));
                    for (String col : valCols) {
                        String v = s.values.get(col);
                        w.write("\t" + cleanTab(v == null ? "" : v));
                    }
                    w.write("\n");
                }
                w.write("#END\t" + trip.samples.size() + "\n");
                w.flush();
            }

            if (!tmp.renameTo(out)) {
                tmp.delete();
                return false;
            }
            return true;
        } catch (IOException | RuntimeException e) {
            if (tmp != null && tmp.exists()) tmp.delete();
            return false;
        }
    }

    private static File uniqueTripFile(File tripsDir, String baseName) {
        File first = new File(tripsDir, baseName + FILE_EXT);
        if (!first.exists()) return first;
        for (int n = 2; n <= 999; n++) {
            File cand = new File(tripsDir, baseName + "-" + n + FILE_EXT);
            if (!cand.exists()) return cand;
        }
        return null;
    }

    static List<SavedTripEntry> listSaved(File tripsDir) {
        List<SavedTripEntry> out = new ArrayList<>();
        if (tripsDir == null || !tripsDir.isDirectory()) return out;
        File[] files = tripsDir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (!f.isFile() || f.getName().startsWith(".") || !f.getName().endsWith(FILE_EXT)) continue;
            SavedTripEntry e = readHeaderEntry(f);
            if (e != null) out.add(e);
        }
        Collections.sort(out, new Comparator<SavedTripEntry>() {
            @Override public int compare(SavedTripEntry a, SavedTripEntry b) {
                int c = compareTripTimestamp(b.startedIso, b.fileName, a.startedIso, a.fileName);
                if (c != 0) return c;
                return Long.compare(b.lastModified, a.lastModified);
            }
        });
        return out;
    }

    private static SavedTripEntry readHeaderEntry(File f) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String first = r.readLine();
            boolean isV3 = FORMAT_V3.equals(first);
            boolean isV2 = FORMAT_V2.equals(first);
            boolean isV1 = FORMAT_V1.equals(first);
            if (!isV3 && !isV2 && !isV1) return null;

            Map<String, String> meta = new HashMap<>();
            int section = 0; // 0=meta, 1=channels, 2=alerts, 3=samples, 4=end
            int alertCount = 0;
            int sampleRows = 0;
            boolean sawChannels = false;
            boolean sawAlerts = false;
            boolean sawSamples = false;
            boolean sawEnd = false;
            int endReportedRows = -1;
            int minSampleCols = (isV3 ? 10 : 9) + ((isV2 || isV3) ? 1 : 0);
            String line;
            while ((line = r.readLine()) != null) {
                if ("#CHANNELS".equals(line)) { section = 1; sawChannels = true; continue; }
                if ("#ALERTS".equals(line)) { section = 2; sawAlerts = true; continue; }
                if (line.startsWith("#SAMPLES")) { section = 3; sawSamples = true; continue; }
                if (line.startsWith("#END")) {
                    section = 4;
                    sawEnd = true;
                    int tab = line.indexOf('\t');
                    if (tab > 0) endReportedRows = (int) parseLong(line.substring(tab + 1), -1L);
                    break;
                }
                if (line.isEmpty()) continue;
                if (section == 0) {
                    int tab = line.indexOf('\t');
                    if (tab > 0) meta.put(line.substring(0, tab), line.substring(tab + 1));
                } else if (section == 2) {
                    alertCount++;
                } else if (section == 3) {
                    if (line.split("\t", -1).length >= minSampleCols) {
                        sampleRows++;
                    }
                }
                // section == 1 (#CHANNELS) intentionally skipped so channel rows never pollute meta (#121)!
            }

            if (meta.isEmpty() || !meta.containsKey("startedIso")) return null;
            int total = (int) parseLong(meta.get("totalSamples"), 0L);
            int expectedRetained = meta.containsKey("retainedSamples")
                    ? (int) parseLong(meta.get("retainedSamples"), -1L) : -1;
            boolean complete;
            if (isV3 || isV2) {
                complete = sawChannels && sawAlerts && sawSamples && sawEnd
                        && expectedRetained >= 0
                        && sampleRows == expectedRetained
                        && endReportedRows == expectedRetained;
            } else {
                // Legacy v1 files lack #END; require all sections and reasonable row count.
                complete = sawChannels && sawAlerts && sawSamples
                        && (total <= 0 || (total <= MAX_RETAINED_SAMPLES ? sampleRows == total : sampleRows >= MAX_RETAINED_SAMPLES / 3));
            }
            // Reject files truncated before #SAMPLES (corrupt header/channels/alerts) from the Vault list (#102).
            if (!sawSamples) return null;

            long dur = parseLong(meta.get("durationMs"), 0L);
            double dist = parseDouble(meta.get("distanceKm"), 0.0);
            double avgSpd = parseDouble(meta.get("avgSpeedKmh"), 0.0);
            double maxSpd = parseDouble(meta.get("maxSpeedKmh"), 0.0);
            int gpsN = (int) parseLong(meta.get("gpsFixCount"), 0L);
            int observedAlerts = Math.max(alertCount, (int) parseLong(meta.get("totalObservedAlerts"), alertCount));
            String head = String.format(Locale.ROOT, "%.1f km · %s · Avg %.0f / Max %.0f km/h",
                    dist, formatDuration(dur), avgSpd, maxSpd);
            if (!complete) {
                head = "[Partial / Truncated: " + sampleRows + " rows] " + head;
            }
            return new SavedTripEntry(f, meta.get("startedIso"), meta.get("profileKey"),
                    head, dur, dist, total, sampleRows, gpsN, observedAlerts, complete, !complete,
                    decodeMultilineMeta(meta.get("notes")), meta.get("tags"));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static TripSummary loadFromFile(File f) {
        return loadFromFileInternal(f, true);
    }

    /**
     * Streaming compact loader for TripTrends & vault indexing (#156): parses metadata, channels,
     * and alerts, validates exact sample row counts & #END integrity footer, and counts distinct
     * >= 550 °C DPF temperature excursions while streaming without retaining Sample objects in heap.
     */
    static TripSummary loadSummaryOnly(File f) {
        return loadFromFileInternal(f, false);
    }

    private static TripSummary loadFromFileInternal(File f, boolean retainSamples) {
        if (f == null || !f.isFile()) return null;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String first = r.readLine();
            boolean isV3 = FORMAT_V3.equals(first);
            boolean isV2 = FORMAT_V2.equals(first);
            boolean isV1 = FORMAT_V1.equals(first);
            if (!isV3 && !isV2 && !isV1) return null;

            Map<String, String> meta = new HashMap<>();
            Map<String, ChannelStats> chMap = new LinkedHashMap<>();
            List<AlertEvent> alerts = new ArrayList<>();
            List<Sample> loadedSamples = retainSamples ? new ArrayList<Sample>() : Collections.<Sample>emptyList();
            List<String> valCols = new ArrayList<>();
            int section = 0; // 0=meta, 1=channels, 2=alerts, 3=samples, 4=end
            boolean sawChannels = false;
            boolean sawAlerts = false;
            boolean sawSamples = false;
            boolean sawEnd = false;
            int endReportedRows = -1;
            int sampleRowCount = 0;
            int dpfCol1 = -1;
            int dpfCol2 = -1;
            int streamedDpfExcursions = 0;
            boolean inDpfExcursion = false;
            String line;
            int seqIdx = 0;
            while ((line = r.readLine()) != null) {
                if ("#CHANNELS".equals(line)) { section = 1; sawChannels = true; continue; }
                if ("#ALERTS".equals(line)) { section = 2; sawAlerts = true; continue; }
                if (line.startsWith("#SAMPLES")) {
                    section = 3;
                    sawSamples = true;
                    String[] hdr = line.split("\t", -1);
                    for (int i = 1; i < hdr.length; i++) {
                        valCols.add(hdr[i]);
                        if (ChannelKey.CATALYST_B1S1.matches(hdr[i])) dpfCol1 = i - 1;
                        else if (ChannelKey.CATALYST_B1S2.matches(hdr[i])) dpfCol2 = i - 1;
                    }
                    continue;
                }
                if (line.startsWith("#END")) {
                    section = 4;
                    sawEnd = true;
                    int tab = line.indexOf('\t');
                    if (tab > 0) endReportedRows = (int) parseLong(line.substring(tab + 1), -1L);
                    break;
                }
                if (line.isEmpty()) continue;
                if (section == 0) {
                    int tab = line.indexOf('\t');
                    if (tab > 0) meta.put(line.substring(0, tab), line.substring(tab + 1));
                } else if (section == 1) {
                    String[] p = line.split("\t", -1);
                    if (p.length >= 11) {
                        ChannelStats cs = new ChannelStats(p[0], p[1]);
                        cs.count = (int) Math.max(0L, parseLong(p[2], 0L));
                        cs.min = parseDouble(p[3], 0.0);
                        cs.max = parseDouble(p[4], 0.0);
                        cs.sum = parseDouble(p[5], 0.0);
                        cs.minElapsedMs = parseLong(p[6], 0L);
                        cs.maxElapsedMs = parseLong(p[7], 0L);
                        cs.hasMaxGps = Boolean.parseBoolean(p[8]);
                        cs.maxLat = parseDouble(p[9], 0.0);
                        cs.maxLon = parseDouble(p[10], 0.0);
                        chMap.put(cs.name, cs);
                    }
                } else if (section == 2) {
                    String[] p = line.split("\t", -1);
                    if (p.length >= 9) {
                        SensorAlerts.Level lv;
                        try { lv = SensorAlerts.Level.valueOf(p[4]); }
                        catch (IllegalArgumentException e) { lv = SensorAlerts.Level.WARN; }
                        alerts.add(new AlertEvent(parseLong(p[0], 0L), p[1], p[2], p[3], lv, p[5],
                                Boolean.parseBoolean(p[6]), parseDouble(p[7], 0.0), parseDouble(p[8], 0.0)));
                    }
                } else if (section == 3) {
                    String[] p = line.split("\t", -1);
                    boolean hasIdx = isV2 || isV3;
                    int base = hasIdx ? 1 : 0;
                    int minCols = (isV3 ? 10 : 9) + base;
                    if (p.length >= minCols) {
                        sampleRowCount++;
                        int alertsCol = base + (isV3 ? 9 : 8);
                        int valStart = alertsCol + 1;
                        if (!retainSamples) {
                            double dpfMax = Double.NaN;
                            if (dpfCol1 >= 0 && (valStart + dpfCol1) < p.length && !p[valStart + dpfCol1].isEmpty()) {
                                double v = SensorAlerts.parseLeadingNumber(p[valStart + dpfCol1]);
                                if (!Double.isNaN(v)) dpfMax = v;
                            }
                            if (dpfCol2 >= 0 && (valStart + dpfCol2) < p.length && !p[valStart + dpfCol2].isEmpty()) {
                                double v = SensorAlerts.parseLeadingNumber(p[valStart + dpfCol2]);
                                if (!Double.isNaN(v) && (Double.isNaN(dpfMax) || v > dpfMax)) dpfMax = v;
                            }
                            if (!Double.isNaN(dpfMax)) {
                                if (!inDpfExcursion && dpfMax >= TripTrends.DPF_REGEN_TEMP_C) {
                                    inDpfExcursion = true;
                                    streamedDpfExcursions++;
                                } else if (inDpfExcursion && dpfMax < 500.0) {
                                    inDpfExcursion = false;
                                }
                            }
                            continue;
                        }
                        seqIdx++;
                        int rowIdx = hasIdx ? (int) parseLong(p[0], seqIdx) : seqIdx;
                        long el = parseLong(p[base], 0L);
                        long ts = parseLong(p[base + 1], 0L);
                        String iso = p[base + 2];
                        GpsFix gps = null;
                        if (!p[base + 3].isEmpty() && !p[base + 4].isEmpty()) {
                            double lat = parseDouble(p[base + 3], Double.NaN);
                            double lon = parseDouble(p[base + 4], Double.NaN);
                            boolean hAlt = !p[base + 5].isEmpty();
                            double alt = hAlt ? parseDouble(p[base + 5], 0.0) : 0.0;
                            boolean hSpd = !p[base + 6].isEmpty();
                            double spd = hSpd ? parseDouble(p[base + 6], 0.0) : 0.0;
                            boolean hAcc = !p[base + 7].isEmpty();
                            float acc = hAcc ? (float) parseDouble(p[base + 7], 0.0) : 0f;
                            long gpsTs = isV3 ? parseLong(p[base + 8], ts) : ts;
                            if (gpsTs <= 0L) gpsTs = ts;
                            GpsFix cand = new GpsFix(gpsTs, lat, lon, alt, hAlt, spd, hSpd, 0f, false, acc, hAcc, "gps");
                            if (cand.validCoords()) gps = cand;
                        }
                        List<String> sAlerts = new ArrayList<>();
                        if (!p[alertsCol].isEmpty()) {
                            for (String a : p[alertsCol].split(" ; ")) {
                                if (!a.trim().isEmpty()) sAlerts.add(a.trim());
                            }
                        }
                        Map<String, String> vMap = new LinkedHashMap<>();
                        Map<String, Double> nMap = new LinkedHashMap<>();
                        for (int ci = 0; ci < valCols.size() && (valStart + ci) < p.length; ci++) {
                            String v = p[valStart + ci];
                            if (!v.isEmpty()) {
                                String col = valCols.get(ci);
                                vMap.put(col, v);
                                if (InspectionReport.isMeasuredValue(v)) {
                                    double num = SensorAlerts.parseLeadingNumber(v);
                                    if (!Double.isNaN(num)) nMap.put(col, Double.valueOf(num));
                                }
                            }
                        }
                        loadedSamples.add(new Sample(rowIdx, el, ts, iso, gps, vMap, nMap, sAlerts));
                    }
                }
            }

            // Files truncated before #SAMPLES cannot be safely loaded at all (#102).
            if (meta.isEmpty() || !sawChannels || !sawAlerts || !sawSamples) return null;

            int totalMeta = (int) parseLong(meta.get("totalSamples"), sampleRowCount);
            int expectedRetained = meta.containsKey("retainedSamples")
                    ? (int) parseLong(meta.get("retainedSamples"), -1L) : -1;
            boolean truncated;
            if (isV3 || isV2) {
                truncated = !sawEnd || expectedRetained < 0
                        || sampleRowCount != expectedRetained
                        || endReportedRows != expectedRetained;
            } else {
                truncated = (totalMeta > 0 && (totalMeta <= MAX_RETAINED_SAMPLES
                        ? sampleRowCount != totalMeta
                        : sampleRowCount < MAX_RETAINED_SAMPLES / 3));
            }

            FuelType loadedFuelType = FuelType.fromWire(meta.get("fuelType"), Boolean.parseBoolean(meta.get("diesel")));
            boolean wasCompacted = Boolean.parseBoolean(meta.get("compacted"))
                    || (!truncated && totalMeta > sampleRowCount);
            String stopReason = meta.get("stopReason");
            if (truncated) {
                String prefix = "Partial recovery (truncated file: " + sampleRowCount
                        + (expectedRetained >= 0 ? " of " + expectedRetained : "") + " stored rows)";
                stopReason = (stopReason == null || stopReason.isEmpty()) ? prefix : (prefix + " · " + stopReason);
            }
            int fuelCov = (int) parseLong(meta.get("fuelCoveragePct"), 100L);
            int pairedCov = (int) parseLong(meta.get("pairedFuelDistCoveragePct"), fuelCov);
            int observedAlerts = Math.max(alerts.size(), (int) parseLong(meta.get("totalObservedAlerts"), alerts.size()));
            double loadedPairedFuel = parseDouble(meta.get("pairedFuelLiters"), 0.0);
            double loadedPairedDist = parseDouble(meta.get("pairedDistanceKm"), 0.0);
            int loadedExcursions = meta.containsKey("dpfExcursionCount")
                    ? (int) parseLong(meta.get("dpfExcursionCount"), -1L)
                    : (retainSamples ? -1 : streamedDpfExcursions);

            return new TripSummary(
                    meta.get("tripId"), meta.get("appVersion"), meta.get("startedIso"), meta.get("endedIso"),
                    stopReason, meta.get("adapterInfo"), meta.get("profileKey"),
                    meta.get("maskedVin"), meta.get("supportedPids"),
                    meta.get("startMil"), meta.get("endMil"), loadedFuelType,
                    parseLong(meta.get("durationMs"), 0L), parseLong(meta.get("movingTimeMs"), 0L),
                    parseLong(meta.get("idleTimeMs"), 0L),
                    totalMeta,
                    (int) parseLong(meta.get("gpsFixCount"), 0L),
                    parseDouble(meta.get("sampleRateHz"), 0.0),
                    parseDouble(meta.get("gpsDistanceKm"), 0.0), parseDouble(meta.get("obdDistanceKm"), 0.0),
                    parseDouble(meta.get("distanceKm"), 0.0), meta.get("distanceSource"),
                    parseDouble(meta.get("avgSpeedKmh"), 0.0), parseDouble(meta.get("avgMovingSpeedKmh"), 0.0),
                    parseDouble(meta.get("maxSpeedKmh"), 0.0), parseDouble(meta.get("maxGpsSpeedKmh"), 0.0),
                    Boolean.parseBoolean(meta.get("hasSpeedoOffset")), parseDouble(meta.get("speedoOffsetPct"), 0.0),
                    Boolean.parseBoolean(meta.get("hasAltitude")),
                    parseDouble(meta.get("elevationGainM"), 0.0), parseDouble(meta.get("elevationLossM"), 0.0),
                    parseDouble(meta.get("minAltitudeM"), 0.0), parseDouble(meta.get("maxAltitudeM"), 0.0),
                    parseDouble(meta.get("estimatedFuelLiters"), 0.0), parseDouble(meta.get("avgFuelL100Km"), 0.0),
                    meta.get("fuelSource"),
                    fuelCov, pairedCov,
                    (int) parseLong(meta.get("gpsCoveragePct"), 0L),
                    parseLongArray4(meta.get("speedZoneMs")), parseLongArray4(meta.get("rpmBandMs")),
                    chMap, alerts, observedAlerts, loadedSamples, f.getName(), wasCompacted, truncated,
                    decodeMultilineMeta(meta.get("notes")), meta.get("tags"),
                    loadedPairedFuel, loadedPairedDist, loadedExcursions);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Counts distinct >= 550 °C Catalyst/DPF excursions (with 500 °C hysteresis) across samples (#165). */
    static int countDpfExcursions(List<Sample> sampleList) {
        if (sampleList == null || sampleList.isEmpty()) return 0;
        int count = 0;
        boolean inExcursion = false;
        for (Sample s : sampleList) {
            Double v1 = s.numericFor(ChannelKey.CATALYST_B1S1);
            Double v2 = s.numericFor(ChannelKey.CATALYST_B1S2);
            double peak = Double.NaN;
            if (v1 != null) peak = v1.doubleValue();
            if (v2 != null && (Double.isNaN(peak) || v2.doubleValue() > peak)) peak = v2.doubleValue();
            if (Double.isNaN(peak)) continue;
            if (!inExcursion && peak >= TripTrends.DPF_REGEN_TEMP_C) {
                inExcursion = true;
                count++;
            } else if (inExcursion && peak < 500.0) {
                inExcursion = false;
            }
        }
        return count;
    }

    /**
     * Parses a stored trip timestamp ("yyyy-MM-dd HH:mm:ss Z" or ISO-8601) into exact UTC epoch
     * milliseconds so DST fall-back and cross-timezone trips sort accurately (#168).
     * Returns Long.MIN_VALUE if unparseable.
     */
    static long parseIsoEpochMs(String iso) {
        if (iso == null) return Long.MIN_VALUE;
        String s = iso.trim();
        if (s.isEmpty()) return Long.MIN_VALUE;
        String[] patterns = {
                "yyyy-MM-dd HH:mm:ss Z",
                "yyyy-MM-dd'T'HH:mm:ssZ",
                "yyyy-MM-dd'T'HH:mm:ss'Z'"
        };
        for (int i = 0; i < patterns.length; i++) {
            try {
                SimpleDateFormat fmt = new SimpleDateFormat(patterns[i], Locale.ROOT);
                fmt.setLenient(false);
                if (i == 2) fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
                Date d = fmt.parse(s);
                if (d != null) return d.getTime();
            } catch (java.text.ParseException ignored) {
                // try next format
            }
        }
        // Fallback: handle RFC-3339 offsets with colon like +02:00 / -05:00
        if (s.length() >= 25 && (s.charAt(s.length() - 3) == ':')
                && (s.charAt(s.length() - 6) == '+' || s.charAt(s.length() - 6) == '-')) {
            String noColon = s.substring(0, s.length() - 3) + s.substring(s.length() - 2);
            try {
                SimpleDateFormat fmt = new SimpleDateFormat(
                        noColon.indexOf('T') >= 0 ? "yyyy-MM-dd'T'HH:mm:ssZ" : "yyyy-MM-dd HH:mm:ss Z", Locale.ROOT);
                fmt.setLenient(false);
                Date d = fmt.parse(noColon);
                if (d != null) return d.getTime();
            } catch (java.text.ParseException ignored) {}
        }
        return Long.MIN_VALUE;
    }

    /**
     * Strict total ordering for trip timestamps (oldest-first) (#185):
     * unknown/unparseable timestamps always sort strictly before known UTC instants,
     * followed by exact UTC epoch ms, raw ISO text, and a stable tie-breaker (tripId/fileName).
     */
    static int compareTripTimestamp(String isoA, String tieA, String isoB, String tieB) {
        long ea = parseIsoEpochMs(isoA);
        long eb = parseIsoEpochMs(isoB);
        boolean aKnown = ea != Long.MIN_VALUE;
        boolean bKnown = eb != Long.MIN_VALUE;
        if (aKnown != bKnown) return aKnown ? 1 : -1;
        if (aKnown) {
            int c = Long.compare(ea, eb);
            if (c != 0) return c;
        }
        String sa = isoA == null ? "" : isoA;
        String sb = isoB == null ? "" : isoB;
        int c = sa.compareTo(sb);
        if (c != 0) return c;
        String ta = tieA == null ? "" : tieA;
        String tb = tieB == null ? "" : tieB;
        return ta.compareTo(tb);
    }

    static boolean deleteTrip(File f) {
        return f != null && f.isFile() && f.delete();
    }

    static String normalizeTags(String raw) {
        List<String> list = splitTags(raw);
        if (list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    static List<String> splitTags(String raw) {
        if (raw == null || raw.trim().isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        Set<String> seenLower = new HashSet<>();
        for (String part : raw.split("[,;]")) {
            String t = cleanTab(part).trim();
            if (t.isEmpty()) continue;
            if (t.length() > 32) t = t.substring(0, 32).trim();
            String key = t.toLowerCase(Locale.ROOT);
            if (!t.isEmpty() && seenLower.add(key)) {
                out.add(t);
            }
        }
        return out;
    }

    static String encodeMultilineMeta(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') continue;
            else if (c == '\t') sb.append(' ');
            else sb.append(c);
        }
        return sb.toString();
    }

    static String decodeMultilineMeta(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char nxt = s.charAt(i + 1);
                if (nxt == 'n') { sb.append('\n'); i++; continue; }
                if (nxt == '\\') { sb.append('\\'); i++; continue; }
            }
            sb.append(c);
        }
        return sb.toString().trim();
    }

    // =========================================================================
    // Pure Math & Formatting Helpers
    // =========================================================================

    static double haversineMeters(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371000.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2.0) * Math.sin(dLat / 2.0)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2.0) * Math.sin(dLon / 2.0);
        return r * 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
    }

    static String formatDuration(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        if (h > 0) return String.format(Locale.ROOT, "%dh %02dm %02ds", h, m, s);
        if (m > 0) return String.format(Locale.ROOT, "%dm %02ds", m, s);
        return s + "s";
    }

    static String formatIso(long wallMs) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(new Date(wallMs));
    }

    private static String unitForChannel(String label, String value) {
        if (label.contains("Boost")) return "kPa";
        if (value.contains("km/h")) return "km/h";
        if (value.contains("rpm")) return "rpm";
        if (value.contains("°C")) return "°C";
        if (value.contains("kPa")) return "kPa";
        if (value.contains("L/h")) return "L/h";
        if (value.contains("g/s")) return "g/s";
        if (value.contains("%")) return "%";
        if (value.contains("V")) return "V";
        if (value.contains("min")) return "min";
        if (value.contains("km")) return "km";
        if (value.contains(" s")) return "s";
        if (value.contains("°")) return "°";
        return "";
    }

    static List<String> collectValueColumns(List<Sample> list) {
        List<String> cols = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Sample s : list) {
            for (String k : s.values.keySet()) {
                if (seen.add(k)) cols.add(k);
            }
        }
        return cols;
    }

    private static void writeMeta(BufferedWriter w, String k, String v) throws IOException {
        w.write(k + "\t" + cleanTab(v == null ? "" : v) + "\n");
    }

    private static String cleanTab(String s) {
        if (s == null) return "";
        return s.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    }

    private static String joinAlerts(List<String> list) {
        if (list == null || list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(" ; ");
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    private static String fmtD(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "0";
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private static String fmtCoord(double v) {
        return String.format(Locale.ROOT, "%.6f", v);
    }

    private static long parseLong(String s, long fallback) {
        if (s == null || s.isEmpty()) return fallback;
        try { return Long.parseLong(s.trim()); }
        catch (NumberFormatException e) { return fallback; }
    }

    private static double parseDouble(String s, double fallback) {
        if (s == null || s.isEmpty()) return fallback;
        try {
            double v = Double.parseDouble(s.trim());
            return (Double.isNaN(v) || Double.isInfinite(v)) ? fallback : v;
        } catch (NumberFormatException e) { return fallback; }
    }

    private static long[] parseLongArray4(String s) {
        long[] a = new long[4];
        if (s == null || s.isEmpty()) return a;
        String[] parts = s.split(",");
        for (int i = 0; i < Math.min(4, parts.length); i++) {
            a[i] = parseLong(parts[i], 0L);
        }
        return a;
    }
}
