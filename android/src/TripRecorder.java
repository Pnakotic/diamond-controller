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
        final double currentRpm;
        final String gpsStatus;
        final String latestAlert;
        final int alertCount;
        final List<VehicleCheck.TelemetryItem> latestItems;

        LiveState(boolean running, long elapsedMs, int totalSamples, int gpsFixCount,
                  double distanceKm, double currentSpeedKmh, double currentRpm,
                  String gpsStatus, String latestAlert, int alertCount,
                  List<VehicleCheck.TelemetryItem> latestItems) {
            this.running = running;
            this.elapsedMs = elapsedMs;
            this.totalSamples = totalSamples;
            this.gpsFixCount = gpsFixCount;
            this.distanceKm = distanceKm;
            this.currentSpeedKmh = currentSpeedKmh;
            this.currentRpm = currentRpm;
            this.gpsStatus = gpsStatus == null ? "" : gpsStatus;
            this.latestAlert = latestAlert == null ? "" : latestAlert;
            this.alertCount = alertCount;
            this.latestItems = Collections.unmodifiableList(new ArrayList<>(latestItems));
        }

        String notificationLine() {
            StringBuilder sb = new StringBuilder();
            sb.append(formatDuration(elapsedMs))
              .append(" · ").append(String.format(Locale.ROOT, "%.1f km", distanceKm))
              .append(" · ").append(Math.round(currentSpeedKmh)).append(" km/h");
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
        final int gpsCoveragePct;
        final long[] speedZoneMs; // [idle, city 1-50, rural 50-90, highway 90+]
        final long[] rpmBandMs;   // [<1000, 1000-2000, 2000-3000, >=3000]
        final Map<String, ChannelStats> channels;
        final List<AlertEvent> alertEvents;
        final List<Sample> samples;
        final String savedFileName;
        final boolean compacted;
        final boolean truncated;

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
            this.samples = samples == null ? Collections.<Sample>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(samples));
            this.savedFileName = savedFileName == null ? "" : savedFileName;
            this.compacted = compacted || (totalSamples > this.samples.size() && !truncated);
            this.truncated = truncated;
        }

        TripSummary withSavedFileName(String fileName) {
            return new TripSummary(tripId, appVersion, startedIso, endedIso, stopReason,
                    adapterInfo, profileKey, maskedVin, supportedPids, startMilSummary, endMilSummary, fuelType,
                    durationMs, movingTimeMs, idleTimeMs, totalSamples, gpsFixCount, sampleRateHz,
                    gpsDistanceKm, obdDistanceKm, distanceKm, distanceSource, avgSpeedKmh, avgMovingSpeedKmh,
                    maxSpeedKmh, maxGpsSpeedKmh, hasSpeedoOffset, speedoOffsetPct,
                    hasAltitude, elevationGainM, elevationLossM, minAltitudeM, maxAltitudeM,
                    estimatedFuelLiters, avgFuelL100Km, fuelSource, fuelCoveragePct, gpsCoveragePct,
                    speedZoneMs, rpmBandMs, channels, alertEvents, samples, fileName, compacted, truncated);
        }

        /** Formats vehicle title without duplicating maskedVin when profileKey already embeds it (#119). */
        String vehicleHeaderLabel() {
            if (maskedVin.isEmpty() || profileKey.contains(maskedVin)) return profileKey;
            return profileKey + " · " + maskedVin;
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

        SavedTripEntry(File file, String startedIso, String profileKey, String headline,
                       long durationMs, double distanceKm, int totalSamples, int retainedSamples,
                       int gpsFixCount, int alertCount, boolean complete, boolean truncated) {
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
        }
    }

    private final String tripId;
    private final String appVersion;
    private final long startWallMs;
    private final String startedIso;
    private String adapterInfo = "";
    private String profileKey = "OBD Vehicle";
    private String maskedVin = "";
    private String supportedPids = "";
    private String startMilSummary = "";
    private String endMilSummary = "";
    private FuelType fuelType = FuelType.UNKNOWN;
    private boolean fuelTypeExplicit;

    private long firstSampleMs = -1L;
    private long lastSampleMs = -1L;
    private int totalSamples;
    private int gpsFixCount;
    private long movingTimeMs;
    private long idleTimeMs;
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
    private int egrAlertStreak;
    private final long[] speedZoneMs = new long[4];
    private final long[] rpmBandMs = new long[4];

    private GpsFix lastValidGps;
    private long lastSeenGpsTimestampMs = Long.MIN_VALUE;
    private boolean gpsDroppedSinceLastFix;
    private boolean compacted;
    private final Map<String, ChannelStats> channels = new LinkedHashMap<>();
    private final List<AlertEvent> alertEvents = new ArrayList<>();
    private final Map<String, Long> alertCooldownMs = new HashMap<>();
    private final Map<String, SensorAlerts.Level> lastAlertLevel = new HashMap<>();
    private final List<Sample> samples = new ArrayList<>();
    private String latestAlert = "";

    TripRecorder(long startWallMs, String startedIso, String appVersion) {
        this.startWallMs = startWallMs;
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

    synchronized LiveState record(long nowMs, String isoTime, List<VehicleCheck.TelemetryItem> items, GpsFix gps) {
        if (firstSampleMs < 0L) firstSampleMs = nowMs;
        long elapsedMs = Math.max(0L, nowMs - firstSampleMs);
        long dtMs = (lastSampleMs >= 0L) ? Math.max(0L, Math.min(15000L, nowMs - lastSampleMs)) : 0L;
        lastSampleMs = nowMs;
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

        // Validate GPS freshness and uniqueness (#104):
        //  - Reject fixes older than GPS_STALE_MS relative to sample time.
        //  - Separate display reuse (same timestampMs) from a genuinely new GPS fix.
        GpsFix freshCandidate = null;
        boolean reusedRecentGps = false;
        if (gps != null && gps.validCoords()) {
            long ageMs = gps.timestampMs > 0L ? (nowMs - gps.timestampMs) : 0L;
            if (ageMs >= -5_000L && ageMs <= GPS_STALE_MS) {
                if (gps.timestampMs > lastSeenGpsTimestampMs) {
                    freshCandidate = gps;
                } else {
                    reusedRecentGps = true;
                }
            }
        }

        // Reject GPS teleport spikes (> 500 m AND > 260 km/h) before recording coordinates.
        GpsFix newValidGps = freshCandidate;
        if (newValidGps != null && lastValidGps != null) {
            double jumpM = haversineMeters(lastValidGps.lat, lastValidGps.lon, newValidGps.lat, newValidGps.lon);
            long jumpDtMs = Math.max(250L, newValidGps.timestampMs - lastValidGps.timestampMs);
            double jumpKmh = (jumpM / (jumpDtMs / 1000.0)) * 3.6;
            if (jumpM > 500.0 && jumpKmh > 260.0) {
                newValidGps = null;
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
                        }
                    }
                    SensorAlerts.Alert al = SensorAlerts.evaluate(it.label, it.value);
                    if (ChannelKey.EGR_ERROR.matches(it.label)) {
                        // On diesel ECUs, (Actual - Commanded) / Commanded blows up to ±100% during 1-sample transitions
                        // when Commanded EGR is near 0%. Gate on Commanded EGR >= 10% (when present) and >= 3 consecutive samples.
                        boolean closedEgr = !Double.isNaN(commandedEgrPct) && commandedEgrPct < 10.0;
                        if (al.isActive() && !closedEgr) {
                            egrAlertStreak++;
                            if (egrAlertStreak < 3) {
                                al = SensorAlerts.Alert.NONE;
                            }
                        } else {
                            egrAlertStreak = 0;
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

        // GPS analytics: count ONLY unique fresh fixes (#104) and integrate disjoint intervals (#101).
        boolean gpsSegUsedThisInterval = false;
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
            if (lastValidGps != null && !gpsDroppedSinceLastFix) {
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
                        gpsDistanceKm += segKm;
                        fusedDistanceKm += segKm;
                        gpsCoveredTimeMs += dtMs;
                        distanceCoveredTimeMs += dtMs;
                        gpsSegUsedThisInterval = true;
                    }
                }
            }
            lastValidGps = newValidGps;
            gpsDroppedSinceLastFix = false;

            if (!Double.isNaN(obdSpeed) && newValidGps.hasSpeed
                    && obdSpeed >= 25.0 && newValidGps.speedKmh >= 25.0
                    && (!newValidGps.hasAccuracy || newValidGps.accuracyM <= 20f)) {
                speedoOffsetSum += ((obdSpeed - newValidGps.speedKmh) / newValidGps.speedKmh) * 100.0;
                speedoOffsetCount++;
            }
        } else if (lastValidGps != null && dtMs > 0L) {
            // Mark gap so tunnel recovery does not double-count the straight-line chord on top of OBD fallback (#101).
            gpsDroppedSinceLastFix = true;
        }

        // Time-based integrations: use ONLY fresh current-sample values (no expired stale fallback, #100).
        double effectiveSpeed = !Double.isNaN(obdSpeed) ? obdSpeed
                : (newValidGps != null && newValidGps.hasSpeed ? newValidGps.speedKmh : Double.NaN);
        double effectiveRpm = rpm;

        if (dtMs > 0L) {
            double dtHours = dtMs / 3600000.0;
            if (!Double.isNaN(obdSpeed)) {
                double obdSegKm = obdSpeed * dtHours;
                obdDistanceKm += obdSegKm;
                if (!gpsSegUsedThisInterval) {
                    // Disjoint OBD distance fallback whenever GPS was absent/dropped/in-tunnel (#101).
                    fusedDistanceKm += obdSegKm;
                    obdFallbackTimeMs += dtMs;
                    distanceCoveredTimeMs += dtMs;
                }
            }
            if (!Double.isNaN(effectiveSpeed)) {
                if (effectiveSpeed >= 1.0) {
                    movingTimeMs += dtMs;
                    if (effectiveSpeed < 50.0) speedZoneMs[1] += dtMs;
                    else if (effectiveSpeed < 90.0) speedZoneMs[2] += dtMs;
                    else speedZoneMs[3] += dtMs;
                } else {
                    idleTimeMs += dtMs;
                    speedZoneMs[0] += dtMs;
                }
            }
            if (!Double.isNaN(effectiveRpm)) {
                if (effectiveRpm < 1000.0) rpmBandMs[0] += dtMs;
                else if (effectiveRpm < 2000.0) rpmBandMs[1] += dtMs;
                else if (effectiveRpm < 3000.0) rpmBandMs[2] += dtMs;
                else rpmBandMs[3] += dtMs;
            }
            // Per-interval fuel integration (#105, #106): prefer ECU 01 5E when present, fall back to MAF per interval.
            if (!Double.isNaN(fuelRateLh) && fuelRateLh >= 0.0) {
                estimatedFuelLiters += fuelRateLh * dtHours;
                usedEcuFuelRate = true;
                fuelCoveredTimeMs += dtMs;
            } else if (!Double.isNaN(mafGs) && mafGs >= 0.0) {
                boolean useDieselFormula = (fuelType == FuelType.DIESEL);
                double estLh;
                if (useDieselFormula) {
                    // Diesels are unthrottled: airflow remains high during overrun/decel (zero fuel injected)
                    // and light cruise runs much leaner (~40-58:1) than full load (~18-22:1).
                    boolean decelOverrun = !Double.isNaN(pedalDPct) && pedalDPct <= 1.0
                            && !Double.isNaN(obdSpeed) && obdSpeed > 10.0
                            && (Double.isNaN(engineLoadPct) || engineLoadPct <= 5.0);
                    if (decelOverrun) {
                        estLh = 0.0;
                        usedLoadAdjustedDieselMaf = true;
                    } else if (!Double.isNaN(engineLoadPct)) {
                        double loadClamped = Math.max(0.0, Math.min(100.0, engineLoadPct));
                        double afr = Math.max(18.0, 58.0 - 0.55 * loadClamped);
                        estLh = (mafGs * 3600.0) / (afr * 835.0);
                        usedLoadAdjustedDieselMaf = true;
                    } else {
                        estLh = (mafGs * 3600.0) / (22.0 * 835.0);
                    }
                } else {
                    estLh = (mafGs * 3600.0) / (14.7 * 745.0);
                }
                estimatedFuelLiters += estLh * dtHours;
                usedMafFuel = true;
                fuelCoveredTimeMs += dtMs;
            }
        }

        Sample s = new Sample(totalSamples, elapsedMs, nowMs, isoTime, newValidGps, valMap, numMap,
                activeAlerts, sampleAlertTransition);
        samples.add(s);
        if (samples.size() > MAX_RETAINED_SAMPLES) {
            compactOldSamples();
        }

        double distKm = fusedDistanceKm;
        String gpsStat;
        if (newValidGps != null) {
            gpsStat = String.format(Locale.ROOT, "GPS ±%.0fm", newValidGps.hasAccuracy ? newValidGps.accuracyM : 0f);
        } else if (reusedRecentGps && gps != null) {
            gpsStat = String.format(Locale.ROOT, "GPS ±%.0fm (held)", gps.hasAccuracy ? gps.accuracyM : 0f);
        } else {
            gpsStat = gpsFixCount > 0 ? "GPS searching…" : "OBD only (no GPS)";
        }
        return new LiveState(true, elapsedMs, totalSamples, gpsFixCount, distKm,
                Double.isNaN(effectiveSpeed) ? 0.0 : effectiveSpeed,
                Double.isNaN(effectiveRpm) ? 0.0 : effectiveRpm,
                gpsStat, latestAlert, alertEvents.size(),
                items == null ? Collections.<VehicleCheck.TelemetryItem>emptyList() : items);
    }

    /** Returns true when a new deduplicated AlertEvent was recorded (escalation or 30s cooldown expiry). */
    private boolean recordAlertEvent(long elapsedMs, String isoTime, String sensor, String value,
                                     SensorAlerts.Level level, String message, GpsFix gps) {
        SensorAlerts.Level prevLevel = lastAlertLevel.get(sensor);
        Long prevTime = alertCooldownMs.get(sensor);
        // Only bypass the 30s cooldown on genuine severity escalation while active (never on 1-sample OK/WARN flicker).
        boolean escalated = prevLevel != null && level.ordinal() > prevLevel.ordinal();
        boolean changed = prevLevel == null || prevLevel != level;
        boolean cooledDown = prevTime == null || (elapsedMs - prevTime.longValue()) >= 30000L;
        lastAlertLevel.put(sensor, level);
        latestAlert = sensor + ": " + message;
        if ((escalated || cooledDown) && alertEvents.size() < MAX_ALERT_EVENTS) {
            alertCooldownMs.put(sensor, Long.valueOf(elapsedMs));
            alertEvents.add(new AlertEvent(elapsedMs, isoTime, sensor, value, level, message,
                    gps != null && gps.validCoords(),
                    gps != null ? gps.lat : 0.0, gps != null ? gps.lon : 0.0));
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
        long durationMs = (firstSampleMs >= 0L && lastSampleMs >= firstSampleMs)
                ? (lastSampleMs - firstSampleMs) : Math.max(0L, endWallMs - startWallMs);
        double sampleRateHz = (totalSamples >= 2 && durationMs > 0L)
                ? ((totalSamples - 1) * 1000.0 / durationMs) : 0.0;

        int gpsCovPct = durationMs > 0L ? (int) Math.round(Math.min(100.0, gpsCoveredTimeMs * 100.0 / durationMs)) : 0;
        int distCovPct = durationMs > 0L ? (int) Math.round(Math.min(100.0, distanceCoveredTimeMs * 100.0 / durationMs)) : 0;
        int fuelCovPct = durationMs > 0L ? (int) Math.round(Math.min(100.0, fuelCoveredTimeMs * 100.0 / durationMs)) : 0;

        String distSource;
        if (gpsCoveredTimeMs > 0L && obdFallbackTimeMs > 0L) {
            distSource = String.format(Locale.ROOT, "Hybrid (GPS %d%% + OBD fallback)", gpsCovPct);
        } else if (gpsCoveredTimeMs > 0L) {
            distSource = distCovPct < 90 ? String.format(Locale.ROOT, "GPS (%d%% coverage)", distCovPct) : "GPS";
        } else if (obdFallbackTimeMs > 0L) {
            distSource = distCovPct < 90 ? String.format(Locale.ROOT, "OBD integrated (%d%% coverage)", distCovPct) : "OBD integrated";
        } else {
            distSource = "Unavailable";
        }

        double distKm = fusedDistanceKm;
        double avgSpeed = (durationMs > 0L && distCovPct >= 50) ? (distKm / (durationMs / 3600000.0)) : 0.0;
        double avgMoving = (movingTimeMs > 0L && distCovPct >= 50) ? (distKm / (movingTimeMs / 3600000.0)) : 0.0;
        double maxSpeed = Math.max(maxObdSpeedKmh, maxGpsSpeedKmh);
        boolean hasSpdOff = speedoOffsetCount >= 5;
        double spdOff = hasSpdOff ? (speedoOffsetSum / speedoOffsetCount) : 0.0;

        String fSource = buildFuelSourceLabel(fuelCovPct);
        // Withhold derived L/100 km when distance or fuel coverage is below 50% (#101, #106).
        double avgFuel = (distKm >= 0.2 && estimatedFuelLiters > 0.0 && distCovPct >= 50 && fuelCovPct >= 50)
                ? (estimatedFuelLiters / distKm) * 100.0 : 0.0;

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
                estimatedFuelLiters, avgFuel, fSource, fuelCovPct, gpsCovPct,
                speedZoneMs, rpmBandMs,
                channels, alertEvents, samples, "", compacted, false);
    }

    private String buildFuelSourceLabel(int fuelCovPct) {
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
        File tmp = null;
        try {
            if (!tripsDir.exists() && !tripsDir.mkdirs()) return null;
            if (!tripsDir.isDirectory()) return null;

            String baseName = trip.suggestedFileName("");
            File out = uniqueTripFile(tripsDir, baseName);
            if (out == null) return null;

            tmp = new File(tripsDir, "." + out.getName() + "." + System.nanoTime() + ".tmp");
            try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8))) {
                w.write(FORMAT_V2 + "\n");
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
                writeMeta(w, "fuelSource", trip.fuelSource);
                writeMeta(w, "fuelCoveragePct", Integer.toString(trip.fuelCoveragePct));
                writeMeta(w, "gpsCoveragePct", Integer.toString(trip.gpsCoveragePct));
                writeMeta(w, "speedZoneMs", trip.speedZoneMs[0] + "," + trip.speedZoneMs[1] + "," + trip.speedZoneMs[2] + "," + trip.speedZoneMs[3]);
                writeMeta(w, "rpmBandMs", trip.rpmBandMs[0] + "," + trip.rpmBandMs[1] + "," + trip.rpmBandMs[2] + "," + trip.rpmBandMs[3]);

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
                    // Format v2 prepends original s.index so compacted trips never renumber on reload (#113).
                    w.write(s.index + "\t" + s.elapsedMs + "\t" + s.timestampMs + "\t" + cleanTab(s.isoTime) + "\t");
                    if (s.gps != null && s.gps.validCoords()) {
                        w.write(fmtCoord(s.gps.lat) + "\t" + fmtCoord(s.gps.lon) + "\t"
                                + (s.gps.hasAltitude ? fmtD(s.gps.altitudeM) : "") + "\t"
                                + (s.gps.hasSpeed ? fmtD(s.gps.speedKmh) : "") + "\t"
                                + (s.gps.hasAccuracy ? fmtD(s.gps.accuracyM) : "") + "\t");
                    } else {
                        w.write("\t\t\t\t\t");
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
                return null;
            }
            return out;
        } catch (IOException | RuntimeException e) {
            if (tmp != null && tmp.exists()) tmp.delete();
            return null;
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
                int c = b.startedIso.compareTo(a.startedIso);
                if (c != 0) return c;
                return Long.compare(b.lastModified, a.lastModified);
            }
        });
        return out;
    }

    private static SavedTripEntry readHeaderEntry(File f) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String first = r.readLine();
            boolean isV2 = FORMAT_V2.equals(first);
            boolean isV1 = FORMAT_V1.equals(first);
            if (!isV2 && !isV1) return null;

            Map<String, String> meta = new HashMap<>();
            int section = 0; // 0=meta, 1=channels, 2=alerts, 3=samples, 4=end
            int alertCount = 0;
            int sampleRows = 0;
            boolean sawChannels = false;
            boolean sawAlerts = false;
            boolean sawSamples = false;
            boolean sawEnd = false;
            int endReportedRows = -1;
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
                    sampleRows++;
                }
                // section == 1 (#CHANNELS) intentionally skipped so channel rows never pollute meta (#121)!
            }

            if (meta.isEmpty() || !meta.containsKey("startedIso")) return null;
            int total = (int) parseLong(meta.get("totalSamples"), 0L);
            int expectedRetained = meta.containsKey("retainedSamples")
                    ? (int) parseLong(meta.get("retainedSamples"), -1L) : -1;
            boolean complete;
            if (isV2) {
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
            String head = String.format(Locale.ROOT, "%.1f km · %s · Avg %.0f / Max %.0f km/h",
                    dist, formatDuration(dur), avgSpd, maxSpd);
            if (!complete) {
                head = "[Partial / Truncated: " + sampleRows + " rows] " + head;
            }
            return new SavedTripEntry(f, meta.get("startedIso"), meta.get("profileKey"),
                    head, dur, dist, total, sampleRows, gpsN, alertCount, complete, !complete);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static TripSummary loadFromFile(File f) {
        if (f == null || !f.isFile()) return null;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String first = r.readLine();
            boolean isV2 = FORMAT_V2.equals(first);
            boolean isV1 = FORMAT_V1.equals(first);
            if (!isV2 && !isV1) return null;

            Map<String, String> meta = new HashMap<>();
            Map<String, ChannelStats> chMap = new LinkedHashMap<>();
            List<AlertEvent> alerts = new ArrayList<>();
            List<Sample> loadedSamples = new ArrayList<>();
            List<String> valCols = new ArrayList<>();
            int section = 0; // 0=meta, 1=channels, 2=alerts, 3=samples, 4=end
            boolean sawChannels = false;
            boolean sawAlerts = false;
            boolean sawSamples = false;
            boolean sawEnd = false;
            int endReportedRows = -1;
            String line;
            int seqIdx = 0;
            while ((line = r.readLine()) != null) {
                if ("#CHANNELS".equals(line)) { section = 1; sawChannels = true; continue; }
                if ("#ALERTS".equals(line)) { section = 2; sawAlerts = true; continue; }
                if (line.startsWith("#SAMPLES")) {
                    section = 3;
                    sawSamples = true;
                    String[] hdr = line.split("\t", -1);
                    for (int i = 1; i < hdr.length; i++) valCols.add(hdr[i]);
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
                        cs.count = (int) parseLong(p[2], 0L);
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
                    int base = isV2 ? 1 : 0;
                    if (p.length >= 9 + base) {
                        seqIdx++;
                        int rowIdx = isV2 ? (int) parseLong(p[0], seqIdx) : seqIdx;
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
                            GpsFix cand = new GpsFix(ts, lat, lon, alt, hAlt, spd, hSpd, 0f, false, acc, hAcc, "gps");
                            if (cand.validCoords()) gps = cand;
                        }
                        List<String> sAlerts = new ArrayList<>();
                        if (!p[base + 8].isEmpty()) {
                            for (String a : p[base + 8].split(" ; ")) {
                                if (!a.trim().isEmpty()) sAlerts.add(a.trim());
                            }
                        }
                        Map<String, String> vMap = new LinkedHashMap<>();
                        Map<String, Double> nMap = new LinkedHashMap<>();
                        int valStart = base + 9;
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

            int totalMeta = (int) parseLong(meta.get("totalSamples"), loadedSamples.size());
            int expectedRetained = meta.containsKey("retainedSamples")
                    ? (int) parseLong(meta.get("retainedSamples"), -1L) : -1;
            boolean truncated;
            if (isV2) {
                truncated = !sawEnd || expectedRetained < 0
                        || loadedSamples.size() != expectedRetained
                        || endReportedRows != expectedRetained;
            } else {
                truncated = (totalMeta > 0 && (totalMeta <= MAX_RETAINED_SAMPLES
                        ? loadedSamples.size() != totalMeta
                        : loadedSamples.size() < MAX_RETAINED_SAMPLES / 3));
            }

            FuelType loadedFuelType = FuelType.fromWire(meta.get("fuelType"), Boolean.parseBoolean(meta.get("diesel")));
            boolean wasCompacted = Boolean.parseBoolean(meta.get("compacted"))
                    || (!truncated && totalMeta > loadedSamples.size());
            String stopReason = meta.get("stopReason");
            if (truncated) {
                String prefix = "Partial recovery (truncated file: " + loadedSamples.size()
                        + (expectedRetained >= 0 ? " of " + expectedRetained : "") + " stored rows)";
                stopReason = (stopReason == null || stopReason.isEmpty()) ? prefix : (prefix + " · " + stopReason);
            }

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
                    (int) parseLong(meta.get("fuelCoveragePct"), 100L),
                    (int) parseLong(meta.get("gpsCoveragePct"), 0L),
                    parseLongArray4(meta.get("speedZoneMs")), parseLongArray4(meta.get("rpmBandMs")),
                    chMap, alerts, loadedSamples, f.getName(), wasCompacted, truncated);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static boolean deleteTrip(File f) {
        return f != null && f.isFile() && f.delete();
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
        try { return Double.parseDouble(s.trim()); }
        catch (NumberFormatException e) { return fallback; }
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
