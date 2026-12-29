package app.asx.adaptercheck;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JVM multi-trip telemetry and DPF regeneration analytics across saved Trip Vault files.
 * Computes cumulative distance/time/fuel, paired fuel economy trends (L/100 km), DPF regen
 * intervals (>= 550 °C or active DPF regen alert), distance since last regen, and alert
 * breakdown with optional vehicle-profile and tag filtering.
 */
final class TripTrends {
    static final double DPF_REGEN_TEMP_C = 550.0;

    static final class TripPoint {
        final String tripId;
        final String startedIso;
        final String profileKey;
        final String tags;
        final double distanceKm;
        final long durationMs;
        final double avgFuelL100Km;
        final double estimatedFuelLiters;
        final double peakDpfTempC;
        final boolean hasDpfReading;
        final boolean dpfRegenDetected;
        final int alertCount;
        final int criticalAlertCount;

        TripPoint(String tripId, String startedIso, String profileKey, String tags,
                  double distanceKm, long durationMs, double avgFuelL100Km, double estimatedFuelLiters,
                  double peakDpfTempC, boolean hasDpfReading, boolean dpfRegenDetected,
                  int alertCount, int criticalAlertCount) {
            this.tripId = tripId == null ? "" : tripId;
            this.startedIso = startedIso == null ? "" : startedIso;
            this.profileKey = profileKey == null ? "" : profileKey;
            this.tags = tags == null ? "" : tags;
            this.distanceKm = distanceKm;
            this.durationMs = durationMs;
            this.avgFuelL100Km = avgFuelL100Km;
            this.estimatedFuelLiters = estimatedFuelLiters;
            this.peakDpfTempC = peakDpfTempC;
            this.hasDpfReading = hasDpfReading;
            this.dpfRegenDetected = dpfRegenDetected;
            this.alertCount = alertCount;
            this.criticalAlertCount = criticalAlertCount;
        }
    }

    static final class Report {
        final String profileFilter;
        final String tagFilter;
        final List<String> availableProfiles;
        final List<String> availableTags;
        final int tripCount;
        final double totalDistanceKm;
        final long totalDurationMs;
        final long totalMovingMs;
        final long totalIdleMs;
        final double totalFuelLiters;
        final double overallFuelL100Km;
        final double bestFuelL100Km;
        final double worstFuelL100Km;
        final double totalElevationGainM;
        final double maxSpeedKmh;
        final double[] fuelSeries;
        final int dpfTripsMonitored;
        final int dpfRegenCount;
        final double avgKmBetweenRegens;
        final double kmSinceLastRegen;
        final String lastRegenIso;
        final double peakDpfTempC;
        final int totalAlerts;
        final int criticalAlerts;
        final Map<String, Integer> alertsBySensor;
        final List<TripPoint> chronologicalTrips;

        Report(String profileFilter, String tagFilter,
               List<String> availableProfiles, List<String> availableTags,
               int tripCount, double totalDistanceKm, long totalDurationMs,
               long totalMovingMs, long totalIdleMs, double totalFuelLiters,
               double overallFuelL100Km, double bestFuelL100Km, double worstFuelL100Km,
               double totalElevationGainM, double maxSpeedKmh, double[] fuelSeries,
               int dpfTripsMonitored, int dpfRegenCount, double avgKmBetweenRegens,
               double kmSinceLastRegen, String lastRegenIso, double peakDpfTempC,
               int totalAlerts, int criticalAlerts, Map<String, Integer> alertsBySensor,
               List<TripPoint> chronologicalTrips) {
            this.profileFilter = profileFilter == null ? "" : profileFilter;
            this.tagFilter = tagFilter == null ? "" : tagFilter;
            this.availableProfiles = Collections.unmodifiableList(new ArrayList<>(availableProfiles));
            this.availableTags = Collections.unmodifiableList(new ArrayList<>(availableTags));
            this.tripCount = tripCount;
            this.totalDistanceKm = totalDistanceKm;
            this.totalDurationMs = totalDurationMs;
            this.totalMovingMs = totalMovingMs;
            this.totalIdleMs = totalIdleMs;
            this.totalFuelLiters = totalFuelLiters;
            this.overallFuelL100Km = overallFuelL100Km;
            this.bestFuelL100Km = bestFuelL100Km;
            this.worstFuelL100Km = worstFuelL100Km;
            this.totalElevationGainM = totalElevationGainM;
            this.maxSpeedKmh = maxSpeedKmh;
            this.fuelSeries = fuelSeries == null ? new double[0] : fuelSeries.clone();
            this.dpfTripsMonitored = dpfTripsMonitored;
            this.dpfRegenCount = dpfRegenCount;
            this.avgKmBetweenRegens = avgKmBetweenRegens;
            this.kmSinceLastRegen = kmSinceLastRegen;
            this.lastRegenIso = lastRegenIso == null ? "" : lastRegenIso;
            this.peakDpfTempC = peakDpfTempC;
            this.totalAlerts = totalAlerts;
            this.criticalAlerts = criticalAlerts;
            this.alertsBySensor = Collections.unmodifiableMap(new LinkedHashMap<>(alertsBySensor));
            this.chronologicalTrips = Collections.unmodifiableList(new ArrayList<>(chronologicalTrips));
        }

        String headline() {
            if (tripCount == 0) return "No matching saved trips";
            StringBuilder sb = new StringBuilder();
            sb.append(tripCount).append(tripCount == 1 ? " trip" : " trips")
              .append(String.format(Locale.ROOT, " · %.1f km · %s",
                      totalDistanceKm, TripRecorder.formatDuration(totalDurationMs)));
            if (overallFuelL100Km > 0.1) {
                sb.append(String.format(Locale.ROOT, " · %.1f L/100 km", overallFuelL100Km));
            }
            if (dpfRegenCount > 0) {
                sb.append(" · ").append(dpfRegenCount).append(dpfRegenCount == 1 ? " DPF regen" : " DPF regens");
            }
            return sb.toString();
        }

        String suggestedFileName() {
            return "Diamond_Trip_Trends.md";
        }

        String formatTextReport() {
            StringBuilder sb = new StringBuilder();
            sb.append("Diamond Controller v").append(InspectionReport.APP_VERSION)
              .append(" — Multi-Trip Trends & DPF Analytics\n");
            if (!profileFilter.isEmpty()) sb.append("Vehicle filter: ").append(profileFilter).append('\n');
            if (!tagFilter.isEmpty()) sb.append("Tag filter:     ").append(tagFilter).append('\n');
            sb.append("Summary:        ").append(headline()).append('\n');
            if (tripCount == 0) return sb.toString();

            sb.append(String.format(Locale.ROOT, "Driving time:   %s total (%s moving · %s idle)\n",
                    TripRecorder.formatDuration(totalDurationMs),
                    TripRecorder.formatDuration(totalMovingMs),
                    TripRecorder.formatDuration(totalIdleMs)));
            sb.append(String.format(Locale.ROOT, "Max speed:      %.0f km/h", maxSpeedKmh));
            if (totalElevationGainM > 0.5) {
                sb.append(String.format(Locale.ROOT, " · Total climb: +%.0f m", totalElevationGainM));
            }
            sb.append('\n');

            if (overallFuelL100Km > 0.1) {
                sb.append(String.format(Locale.ROOT,
                        "Fuel economy:   %.1f L/100 km avg (Best %.1f · Worst %.1f · %.1f L across %d trips)\n",
                        overallFuelL100Km, bestFuelL100Km, worstFuelL100Km, totalFuelLiters, fuelSeries.length));
            }

            sb.append("\n=== DPF Regeneration Analytics ===\n");
            if (dpfTripsMonitored == 0) {
                sb.append("  No Catalyst / DPF temperature channels recorded yet.\n");
            } else {
                sb.append("  Trips with DPF temp: ").append(dpfTripsMonitored)
                  .append(" · Peak temp: ").append(String.format(Locale.ROOT, "%.0f °C", peakDpfTempC)).append('\n');
                sb.append("  Regens detected:     ").append(dpfRegenCount)
                  .append(" (threshold >= ").append((int) DPF_REGEN_TEMP_C).append(" °C)\n");
                if (dpfRegenCount >= 2 && avgKmBetweenRegens > 0.1) {
                    sb.append(String.format(Locale.ROOT, "  Avg interval:        %.1f km between regens\n", avgKmBetweenRegens));
                }
                if (dpfRegenCount >= 1) {
                    sb.append(String.format(Locale.ROOT, "  Since last regen:    %.1f km (last: %s)\n",
                            kmSinceLastRegen, lastRegenIso));
                }
            }

            if (totalAlerts > 0) {
                sb.append("\n=== Alert Trends (").append(totalAlerts).append(" total, ")
                  .append(criticalAlerts).append(" critical) ===\n");
                for (Map.Entry<String, Integer> e : alertsBySensor.entrySet()) {
                    sb.append("  ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
                }
            }
            return sb.toString();
        }

        String formatMarkdownReport() {
            StringBuilder md = new StringBuilder(2048);
            md.append("# Diamond Controller — Multi-Trip Trends & DPF Analytics\n\n");
            md.append("| Metric | Value |\n| --- | --- |\n");
            if (!profileFilter.isEmpty()) {
                md.append("| Vehicle filter | ").append(InspectionReport.escapeMd(profileFilter)).append(" |\n");
            }
            if (!tagFilter.isEmpty()) {
                md.append("| Tag filter | ").append(InspectionReport.escapeMd(tagFilter)).append(" |\n");
            }
            md.append("| Trips analyzed | ").append(tripCount).append(" |\n");
            md.append("| Total distance | ").append(String.format(Locale.ROOT, "%.1f km", totalDistanceKm)).append(" |\n");
            md.append("| Total duration | ").append(InspectionReport.escapeMd(TripRecorder.formatDuration(totalDurationMs)))
              .append(" (").append(InspectionReport.escapeMd(TripRecorder.formatDuration(totalMovingMs))).append(" moving · ")
              .append(InspectionReport.escapeMd(TripRecorder.formatDuration(totalIdleMs))).append(" idle) |\n");
            if (overallFuelL100Km > 0.1) {
                md.append("| Fuel economy | ").append(String.format(Locale.ROOT, "%.1f L/100 km (Best %.1f · Worst %.1f · %.1f L)",
                        overallFuelL100Km, bestFuelL100Km, worstFuelL100Km, totalFuelLiters)).append(" |\n");
            }
            if (dpfTripsMonitored > 0) {
                md.append("| DPF regens detected | ").append(dpfRegenCount)
                  .append(" across ").append(dpfTripsMonitored).append(" monitored trips (Peak ")
                  .append(String.format(Locale.ROOT, "%.0f °C", peakDpfTempC)).append(") |\n");
                if (dpfRegenCount >= 2 && avgKmBetweenRegens > 0.1) {
                    md.append("| Avg km between regens | ").append(String.format(Locale.ROOT, "%.1f km", avgKmBetweenRegens)).append(" |\n");
                }
                if (dpfRegenCount >= 1) {
                    md.append("| Distance since last regen | ").append(String.format(Locale.ROOT, "%.1f km (%s)",
                            kmSinceLastRegen, InspectionReport.escapeMd(lastRegenIso))).append(" |\n");
                }
            }
            md.append("| Alerts | ").append(totalAlerts).append(" total (").append(criticalAlerts).append(" critical) |\n\n");

            if (!chronologicalTrips.isEmpty()) {
                md.append("## Trip History\n\n");
                md.append("| Started | Vehicle | Distance | Duration | Fuel | Peak DPF | Tags |\n");
                md.append("| --- | --- | ---: | ---: | ---: | ---: | --- |\n");
                for (TripPoint p : chronologicalTrips) {
                    md.append("| ").append(InspectionReport.escapeMd(p.startedIso))
                      .append(" | ").append(InspectionReport.escapeMd(p.profileKey))
                      .append(" | ").append(String.format(Locale.ROOT, "%.1f km", p.distanceKm))
                      .append(" | ").append(InspectionReport.escapeMd(TripRecorder.formatDuration(p.durationMs)))
                      .append(" | ").append(p.avgFuelL100Km > 0.1 ? String.format(Locale.ROOT, "%.1f L/100km", p.avgFuelL100Km) : "—")
                      .append(" | ").append(p.hasDpfReading
                              ? String.format(Locale.ROOT, "%.0f °C%s", p.peakDpfTempC, p.dpfRegenDetected ? " (REGEN)" : "")
                              : (p.dpfRegenDetected ? "REGEN" : "—"))
                      .append(" | ").append(InspectionReport.escapeMd(p.tags))
                      .append(" |\n");
                }
            }
            return md.toString();
        }
    }

    private TripTrends() {}

    static Report analyzeDirectory(File tripsDir, String profileFilter, String tagFilter) {
        List<TripRecorder.TripSummary> loaded = new ArrayList<>();
        for (TripRecorder.SavedTripEntry entry : TripRecorder.listSaved(tripsDir)) {
            TripRecorder.TripSummary s = TripRecorder.loadFromFile(entry.file);
            if (s != null) loaded.add(s);
        }
        return analyze(loaded, profileFilter, tagFilter);
    }

    static Report analyze(List<TripRecorder.TripSummary> trips, String profileFilter, String tagFilter) {
        String pFilter = profileFilter == null ? "" : profileFilter.trim();
        String tFilter = tagFilter == null ? "" : tagFilter.trim();

        Set<String> profiles = new LinkedHashSet<>();
        Set<String> tags = new LinkedHashSet<>();
        List<TripRecorder.TripSummary> filtered = new ArrayList<>();

        if (trips != null) {
            for (TripRecorder.TripSummary t : trips) {
                if (t == null) continue;
                if (!t.profileKey.isEmpty()) profiles.add(t.profileKey);
                for (String tg : t.tagList()) tags.add(tg);
                if (!pFilter.isEmpty() && !t.profileKey.equalsIgnoreCase(pFilter)) continue;
                if (!tFilter.isEmpty() && !hasTag(t, tFilter)) continue;
                filtered.add(t);
            }
        }

        Collections.sort(filtered, new Comparator<TripRecorder.TripSummary>() {
            @Override public int compare(TripRecorder.TripSummary a, TripRecorder.TripSummary b) {
                return a.startedIso.compareTo(b.startedIso);
            }
        });

        double totalDist = 0.0;
        long totalDur = 0L;
        long totalMoving = 0L;
        long totalIdle = 0L;
        double totalFuel = 0.0;
        double fuelWeightedDist = 0.0;
        double fuelWeightedLiters = 0.0;
        double bestFuel = Double.POSITIVE_INFINITY;
        double worstFuel = 0.0;
        double totalClimb = 0.0;
        double maxSpeed = 0.0;
        List<Double> fuelPts = new ArrayList<>();

        int dpfMonitored = 0;
        int regenCount = 0;
        double peakDpfOverall = Double.NEGATIVE_INFINITY;
        List<Double> regenCumulativeKm = new ArrayList<>();
        String lastRegenIso = "";

        int totalAlerts = 0;
        int criticalAlerts = 0;
        Map<String, Integer> sensorAlertCounts = new LinkedHashMap<>();
        List<TripPoint> points = new ArrayList<>();

        for (TripRecorder.TripSummary t : filtered) {
            totalDist += Math.max(0.0, t.distanceKm);
            totalDur += Math.max(0L, t.durationMs);
            totalMoving += Math.max(0L, t.movingTimeMs);
            totalIdle += Math.max(0L, t.idleTimeMs);
            totalFuel += Math.max(0.0, t.estimatedFuelLiters);
            if (t.hasAltitude && t.elevationGainM > 0.0) {
                totalClimb += t.elevationGainM;
            }
            if (t.maxSpeedKmh > maxSpeed) maxSpeed = t.maxSpeedKmh;

            if (t.avgFuelL100Km > 0.1 && t.distanceKm >= 0.2) {
                fuelPts.add(Double.valueOf(t.avgFuelL100Km));
                if (t.avgFuelL100Km < bestFuel) bestFuel = t.avgFuelL100Km;
                if (t.avgFuelL100Km > worstFuel) worstFuel = t.avgFuelL100Km;
                fuelWeightedDist += t.distanceKm;
                fuelWeightedLiters += (t.avgFuelL100Km * t.distanceKm) / 100.0;
            }

            // DPF regeneration detection: peak Catalyst/DPF B1S1 or B1S2 >= 550 °C or active DPF regen alert.
            double peakDpf = Double.NEGATIVE_INFINITY;
            boolean hasDpf = false;
            TripRecorder.ChannelStats dpf1 = t.channelFor(TripRecorder.ChannelKey.CATALYST_B1S1);
            if (dpf1 != null && dpf1.count > 0) {
                hasDpf = true;
                if (dpf1.max > peakDpf) peakDpf = dpf1.max;
            }
            TripRecorder.ChannelStats dpf2 = t.channelFor(TripRecorder.ChannelKey.CATALYST_B1S2);
            if (dpf2 != null && dpf2.count > 0) {
                hasDpf = true;
                if (dpf2.max > peakDpf) peakDpf = dpf2.max;
            }
            boolean dpfAlert = false;
            for (TripRecorder.AlertEvent ae : t.alertEvents) {
                String sensorLower = ae.sensor.toLowerCase(Locale.ROOT);
                String msgLower = ae.message.toLowerCase(Locale.ROOT);
                if (msgLower.contains("dpf regen") || (sensorLower.contains("dpf") && msgLower.contains("regen"))) {
                    dpfAlert = true;
                }
                Integer prev = sensorAlertCounts.get(ae.sensor);
                sensorAlertCounts.put(ae.sensor, Integer.valueOf((prev == null ? 0 : prev.intValue()) + 1));
            }
            boolean regenDetected = (hasDpf && peakDpf >= DPF_REGEN_TEMP_C) || dpfAlert;
            if (hasDpf || dpfAlert) {
                dpfMonitored++;
                if (hasDpf && peakDpf > peakDpfOverall) peakDpfOverall = peakDpf;
            }
            if (regenDetected) {
                regenCount++;
                regenCumulativeKm.add(Double.valueOf(totalDist));
                lastRegenIso = t.startedIso;
            }

            int tripAlerts = Math.max(t.totalObservedAlerts, t.alertEvents.size());
            int tripCrit = t.criticalAlertCount();
            totalAlerts += tripAlerts;
            criticalAlerts += tripCrit;

            points.add(new TripPoint(
                    t.tripId, t.startedIso, t.profileKey, t.tags,
                    t.distanceKm, t.durationMs, t.avgFuelL100Km, t.estimatedFuelLiters,
                    hasDpf ? peakDpf : 0.0, hasDpf, regenDetected, tripAlerts, tripCrit));
        }

        double overallFuel = (fuelWeightedDist >= 0.2 && fuelWeightedLiters > 0.0)
                ? (fuelWeightedLiters / fuelWeightedDist) * 100.0 : 0.0;
        if (Double.isInfinite(bestFuel)) bestFuel = 0.0;

        double[] fuelSeries = new double[fuelPts.size()];
        for (int i = 0; i < fuelPts.size(); i++) fuelSeries[i] = fuelPts.get(i).doubleValue();

        double avgBetween = 0.0;
        if (regenCumulativeKm.size() >= 2) {
            double first = regenCumulativeKm.get(0).doubleValue();
            double last = regenCumulativeKm.get(regenCumulativeKm.size() - 1).doubleValue();
            avgBetween = Math.max(0.0, last - first) / (regenCumulativeKm.size() - 1);
        }
        double sinceLast = regenCumulativeKm.isEmpty()
                ? 0.0
                : Math.max(0.0, totalDist - regenCumulativeKm.get(regenCumulativeKm.size() - 1).doubleValue());

        // Sort alert breakdown descending by count (API-23 safe Collections.sort).
        List<Map.Entry<String, Integer>> alertEntries = new ArrayList<>(sensorAlertCounts.entrySet());
        Collections.sort(alertEntries, new Comparator<Map.Entry<String, Integer>>() {
            @Override public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) {
                int c = Integer.compare(b.getValue().intValue(), a.getValue().intValue());
                if (c != 0) return c;
                return a.getKey().compareTo(b.getKey());
            }
        });
        Map<String, Integer> sortedAlerts = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : alertEntries) {
            sortedAlerts.put(e.getKey(), e.getValue());
        }

        List<String> profList = new ArrayList<>(profiles);
        Collections.sort(profList);
        List<String> tagList = new ArrayList<>(tags);
        Collections.sort(tagList);

        return new Report(
                pFilter, tFilter, profList, tagList,
                filtered.size(), totalDist, totalDur, totalMoving, totalIdle,
                totalFuel, overallFuel, bestFuel, worstFuel, totalClimb, maxSpeed, fuelSeries,
                dpfMonitored, regenCount, avgBetween, sinceLast, lastRegenIso,
                Double.isInfinite(peakDpfOverall) ? 0.0 : peakDpfOverall,
                totalAlerts, criticalAlerts, sortedAlerts, points);
    }

    private static boolean hasTag(TripRecorder.TripSummary t, String tagFilter) {
        for (String tg : t.tagList()) {
            if (tg.equalsIgnoreCase(tagFilter)) return true;
        }
        return false;
    }
}
