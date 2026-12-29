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
 *
 * Audit hardening (#156, #165, #166, #167, #168, #169):
 * - Streams compact summaries via TripRecorder.loadSummaryOnly without retaining Sample lists (#156).
 * - Excludes partial/truncated trips by default and reports excludedPartialCount (#169).
 * - Sorts trips by parsed UTC epoch milliseconds with deterministic fallback (#168).
 * - Aggregates exact persisted pairedFuelLiters / pairedDistanceKm and flags legacy estimates (#167).
 * - Excludes PETROL trips from diesel DPF stats, separates UNKNOWN-fuel candidates, tracks
 *   multi-excursion counts, and labels temperature-based detections as candidate trips (#165).
 * - Computes per-vehicle DPF distance intervals over full vehicle chronology before tag filtering
 *   and omits ambiguous multi-vehicle interval numbers (#166).
 */
final class TripTrends {
    static final double DPF_REGEN_TEMP_C = 550.0;

    static final class TripPoint {
        final String tripId;
        final String startedIso;
        final String endedIso;
        final String profileKey;
        final TripRecorder.FuelType fuelType;
        final String tags;
        final double distanceKm;
        final long durationMs;
        final double avgFuelL100Km;
        final double estimatedFuelLiters;
        final double peakDpfTempC;
        final boolean hasDpfReading;
        final boolean dpfRegenDetected;
        final int dpfExcursions;
        final int alertCount;
        final int criticalAlertCount;

        TripPoint(String tripId, String startedIso, String endedIso, String profileKey,
                  TripRecorder.FuelType fuelType, String tags,
                  double distanceKm, long durationMs, double avgFuelL100Km, double estimatedFuelLiters,
                  double peakDpfTempC, boolean hasDpfReading, boolean dpfRegenDetected, int dpfExcursions,
                  int alertCount, int criticalAlertCount) {
            this.tripId = tripId == null ? "" : tripId;
            this.startedIso = startedIso == null ? "" : startedIso;
            this.endedIso = (endedIso == null || endedIso.isEmpty()) ? this.startedIso : endedIso;
            this.profileKey = profileKey == null ? "" : profileKey;
            this.fuelType = fuelType == null ? TripRecorder.FuelType.UNKNOWN : fuelType;
            this.tags = tags == null ? "" : tags;
            this.distanceKm = distanceKm;
            this.durationMs = durationMs;
            this.avgFuelL100Km = avgFuelL100Km;
            this.estimatedFuelLiters = estimatedFuelLiters;
            this.peakDpfTempC = peakDpfTempC;
            this.hasDpfReading = hasDpfReading;
            this.dpfRegenDetected = dpfRegenDetected;
            this.dpfExcursions = Math.max(0, dpfExcursions);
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
        final int excludedPartialCount;
        final double totalDistanceKm;
        final long totalDurationMs;
        final long totalMovingMs;
        final long totalIdleMs;
        final double totalFuelLiters;
        final double overallFuelL100Km;
        final boolean hasFuelEconomy;
        final double fuelCoveredDistanceKm;
        final boolean fuelAggregateEstimated;
        final double bestFuelL100Km;
        final double worstFuelL100Km;
        final double totalElevationGainM;
        final double maxSpeedKmh;
        final double[] fuelSeries;
        final int dpfTripsMonitored;
        final int dpfRegenCount;
        final int vehicleDpfRegenCount;
        final int dpfExcursionTotal;
        final int unknownFuelDpfCandidates;
        final boolean dpfIntervalsAmbiguous;
        final boolean dpfIntervalsUnassigned;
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
               int tripCount, int excludedPartialCount,
               double totalDistanceKm, long totalDurationMs,
               long totalMovingMs, long totalIdleMs, double totalFuelLiters,
               double overallFuelL100Km, boolean hasFuelEconomy, double fuelCoveredDistanceKm,
               boolean fuelAggregateEstimated,
               double bestFuelL100Km, double worstFuelL100Km,
               double totalElevationGainM, double maxSpeedKmh, double[] fuelSeries,
               int dpfTripsMonitored, int dpfRegenCount, int vehicleDpfRegenCount, int dpfExcursionTotal,
               int unknownFuelDpfCandidates, boolean dpfIntervalsAmbiguous, boolean dpfIntervalsUnassigned,
               double avgKmBetweenRegens, double kmSinceLastRegen,
               String lastRegenIso, double peakDpfTempC,
               int totalAlerts, int criticalAlerts, Map<String, Integer> alertsBySensor,
               List<TripPoint> chronologicalTrips) {
            this.profileFilter = profileFilter == null ? "" : profileFilter;
            this.tagFilter = tagFilter == null ? "" : tagFilter;
            this.availableProfiles = Collections.unmodifiableList(new ArrayList<>(availableProfiles));
            this.availableTags = Collections.unmodifiableList(new ArrayList<>(availableTags));
            this.tripCount = tripCount;
            this.excludedPartialCount = Math.max(0, excludedPartialCount);
            this.totalDistanceKm = totalDistanceKm;
            this.totalDurationMs = totalDurationMs;
            this.totalMovingMs = totalMovingMs;
            this.totalIdleMs = totalIdleMs;
            this.totalFuelLiters = totalFuelLiters;
            this.overallFuelL100Km = overallFuelL100Km;
            this.hasFuelEconomy = hasFuelEconomy;
            this.fuelCoveredDistanceKm = Math.max(0.0, fuelCoveredDistanceKm);
            this.fuelAggregateEstimated = fuelAggregateEstimated;
            this.bestFuelL100Km = bestFuelL100Km;
            this.worstFuelL100Km = worstFuelL100Km;
            this.totalElevationGainM = totalElevationGainM;
            this.maxSpeedKmh = maxSpeedKmh;
            this.fuelSeries = fuelSeries == null ? new double[0] : fuelSeries.clone();
            this.dpfTripsMonitored = dpfTripsMonitored;
            this.dpfRegenCount = dpfRegenCount;
            this.vehicleDpfRegenCount = Math.max(0, vehicleDpfRegenCount);
            this.dpfExcursionTotal = Math.max(dpfRegenCount, dpfExcursionTotal);
            this.unknownFuelDpfCandidates = Math.max(0, unknownFuelDpfCandidates);
            this.dpfIntervalsAmbiguous = dpfIntervalsAmbiguous;
            this.dpfIntervalsUnassigned = dpfIntervalsUnassigned;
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
            if (tripCount == 0) {
                return excludedPartialCount > 0
                        ? ("No complete trips (" + excludedPartialCount + " partial excluded)")
                        : "No matching saved trips";
            }
            StringBuilder sb = new StringBuilder();
            sb.append(tripCount).append(tripCount == 1 ? " trip" : " trips")
              .append(String.format(Locale.ROOT, " · %.1f km · %s",
                      totalDistanceKm, TripRecorder.formatDuration(totalDurationMs)));
            if (hasFuelEconomy) {
                sb.append(String.format(Locale.ROOT, " · %.1f L/100 km", overallFuelL100Km));
                if (fuelAggregateEstimated) sb.append(" (est.)");
            }
            if (dpfRegenCount > 0) {
                sb.append(" · ").append(dpfRegenCount)
                  .append(dpfRegenCount == 1 ? " DPF candidate trip" : " DPF candidate trips");
            }
            if (excludedPartialCount > 0) {
                sb.append(" · ").append(excludedPartialCount).append(" partial excluded");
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
            if (excludedPartialCount > 0) {
                sb.append("Excluded:       ").append(excludedPartialCount)
                  .append(excludedPartialCount == 1 ? " partial/truncated trip excluded.\n" : " partial/truncated trips excluded.\n");
            }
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

            if (hasFuelEconomy) {
                sb.append(String.format(Locale.ROOT,
                        "Fuel economy:   %.1f L/100 km avg%s (%.1f / %.1f km measured · %.1f L total",
                        overallFuelL100Km, fuelAggregateEstimated ? " [includes legacy estimate]" : "",
                        fuelCoveredDistanceKm, totalDistanceKm, totalFuelLiters));
                if (fuelSeries.length > 0) {
                    sb.append(String.format(Locale.ROOT, " · Best %.1f · Worst %.1f across %d ranked trips",
                            bestFuelL100Km, worstFuelL100Km, fuelSeries.length));
                }
                sb.append(")\n");
            }

            sb.append("\n=== Diesel DPF High-Temp Candidate Analytics ===\n");
            if (dpfTripsMonitored == 0 && vehicleDpfRegenCount == 0) {
                sb.append("  No diesel trips with Catalyst / DPF temperature recorded yet.\n");
            } else {
                if (dpfTripsMonitored > 0) {
                    sb.append("  Diesel trips w/ DPF temp: ").append(dpfTripsMonitored)
                      .append(" · Peak temp: ").append(String.format(Locale.ROOT, "%.0f °C", peakDpfTempC)).append('\n');
                    sb.append("  Qualifying candidate trips: ").append(dpfRegenCount)
                      .append(" (threshold >= ").append((int) DPF_REGEN_TEMP_C).append(" °C");
                    if (dpfExcursionTotal > dpfRegenCount) {
                        sb.append(", ").append(dpfExcursionTotal).append(" separate excursions");
                    }
                    sb.append(")\n");
                }
                if (dpfIntervalsAmbiguous) {
                    if (dpfIntervalsUnassigned) {
                        sb.append("  Distance intervals: omitted for unassigned \"OBD Vehicle\" trips — assign a vehicle profile when starting a trip to enable per-vehicle mileage.\n");
                    } else {
                        sb.append("  Distance intervals: omitted across multiple vehicles (filter to one vehicle).\n");
                    }
                } else {
                    String scopeLbl = tagFilter.isEmpty() ? "full vehicle mileage" : "full vehicle mileage across all tags";
                    if (vehicleDpfRegenCount >= 2 && avgKmBetweenRegens > 0.1) {
                        sb.append(String.format(Locale.ROOT, "  Avg interval (%s): %.1f km between qualifying trips\n",
                                scopeLbl, avgKmBetweenRegens));
                    }
                    if (vehicleDpfRegenCount >= 1 && !lastRegenIso.isEmpty()) {
                        sb.append(String.format(Locale.ROOT, "  Distance since last qualifying trip (%s): %.1f km (ended: %s)\n",
                                scopeLbl, kmSinceLastRegen, lastRegenIso));
                    }
                }
            }
            if (unknownFuelDpfCandidates > 0) {
                sb.append("  Note: ").append(unknownFuelDpfCandidates)
                  .append(" unknown-fuel trip(s) with >= 550 °C catalyst temp excluded from diesel DPF metrics.\n");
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
            md.append("| Complete trips analyzed | ").append(tripCount);
            if (excludedPartialCount > 0) {
                md.append(" (").append(excludedPartialCount).append(" partial/truncated excluded)");
            }
            md.append(" |\n");
            md.append("| Total distance | ").append(String.format(Locale.ROOT, "%.1f km", totalDistanceKm)).append(" |\n");
            md.append("| Total duration | ").append(InspectionReport.escapeMd(TripRecorder.formatDuration(totalDurationMs)))
              .append(" (").append(InspectionReport.escapeMd(TripRecorder.formatDuration(totalMovingMs))).append(" moving · ")
              .append(InspectionReport.escapeMd(TripRecorder.formatDuration(totalIdleMs))).append(" idle) |\n");
            if (hasFuelEconomy) {
                md.append("| Fuel economy | ").append(String.format(Locale.ROOT, "%.1f L/100 km%s (%.1f / %.1f km measured · %.1f L",
                        overallFuelL100Km, fuelAggregateEstimated ? " *(est.)*" : "",
                        fuelCoveredDistanceKm, totalDistanceKm, totalFuelLiters));
                if (fuelSeries.length > 0) {
                    md.append(String.format(Locale.ROOT, " · Best %.1f · Worst %.1f", bestFuelL100Km, worstFuelL100Km));
                }
                md.append(") |\n");
            }
            if (dpfTripsMonitored > 0 || vehicleDpfRegenCount > 0) {
                if (dpfTripsMonitored > 0) {
                    md.append("| Diesel DPF candidate trips (>= 550 °C) | ").append(dpfRegenCount);
                    if (dpfExcursionTotal > dpfRegenCount) {
                        md.append(" (").append(dpfExcursionTotal).append(" excursions)");
                    }
                    md.append(" across ").append(dpfTripsMonitored).append(" diesel trips (Peak ")
                      .append(String.format(Locale.ROOT, "%.0f °C", peakDpfTempC)).append(") |\n");
                }
                if (dpfIntervalsAmbiguous) {
                    if (dpfIntervalsUnassigned) {
                        md.append("| DPF distance intervals | Omitted (unassigned \"OBD Vehicle\"; assign a vehicle profile to enable per-vehicle mileage) |\n");
                    } else {
                        md.append("| DPF distance intervals | Omitted (multiple vehicles; select one vehicle) |\n");
                    }
                } else {
                    String scopeSuffix = tagFilter.isEmpty() ? "" : " (full vehicle across all tags)";
                    if (vehicleDpfRegenCount >= 2 && avgKmBetweenRegens > 0.1) {
                        md.append("| Avg km between qualifying trips").append(scopeSuffix).append(" | ")
                          .append(String.format(Locale.ROOT, "%.1f km", avgKmBetweenRegens)).append(" |\n");
                    }
                    if (vehicleDpfRegenCount >= 1 && !lastRegenIso.isEmpty()) {
                        md.append("| Distance since last qualifying trip").append(scopeSuffix).append(" | ")
                          .append(String.format(Locale.ROOT, "%.1f km (ended %s)",
                                  kmSinceLastRegen, InspectionReport.escapeMd(lastRegenIso))).append(" |\n");
                    }
                }
            }
            if (unknownFuelDpfCandidates > 0) {
                md.append("| Unknown-fuel >= 550 °C trips | ").append(unknownFuelDpfCandidates)
                  .append(" (excluded from diesel DPF stats) |\n");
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
                              ? String.format(Locale.ROOT, "%.0f °C%s", p.peakDpfTempC,
                                      p.dpfRegenDetected ? (p.dpfExcursions > 1 ? " (DPF " + p.dpfExcursions + "×)" : " (DPF)") : "")
                              : (p.dpfRegenDetected ? "DPF" : "—"))
                      .append(" | ").append(InspectionReport.escapeMd(p.tags))
                      .append(" |\n");
                }
            }
            return md.toString();
        }
    }

    private TripTrends() {}

    static boolean isUnassignedVehicleProfile(String profileKey) {
        if (profileKey == null) return true;
        String trimmed = profileKey.trim();
        if (trimmed.isEmpty()) return true;
        if (trimmed.equalsIgnoreCase("OBD Vehicle")) return true;
        return trimmed.toUpperCase(Locale.ROOT).startsWith("OBD ");
    }

    private static double finiteNonNeg(double v) {
        return (Double.isNaN(v) || Double.isInfinite(v) || v < 0.0) ? 0.0 : v;
    }

    /** Streams compact summaries from tripsDir without retaining per-sample arrays (#156). */
    static List<TripRecorder.TripSummary> loadDirectorySummaries(File tripsDir) {
        List<TripRecorder.TripSummary> loaded = new ArrayList<>();
        for (TripRecorder.SavedTripEntry entry : TripRecorder.listSaved(tripsDir)) {
            TripRecorder.TripSummary s = TripRecorder.loadSummaryOnly(entry.file);
            if (s != null) loaded.add(s);
        }
        return loaded;
    }

    static Report analyzeDirectory(File tripsDir, String profileFilter, String tagFilter) {
        return analyze(loadDirectorySummaries(tripsDir), profileFilter, tagFilter);
    }

    static Report analyze(List<TripRecorder.TripSummary> trips, String profileFilter, String tagFilter) {
        String pFilter = profileFilter == null ? "" : profileFilter.trim();
        String tFilter = tagFilter == null ? "" : tagFilter.trim();

        // #228: Deduplicate availableProfiles and availableTags case-insensitively (preserving first-seen casing).
        Map<String, String> profilesByLower = new LinkedHashMap<>();
        Map<String, String> tagsByLower = new LinkedHashMap<>();
        List<TripRecorder.TripSummary> allComplete = new ArrayList<>();
        int excludedPartial = 0;

        if (trips != null) {
            for (TripRecorder.TripSummary t : trips) {
                if (t == null) continue;
                // Exclude partial/truncated trips by default (#169).
                if (t.truncated) {
                    excludedPartial++;
                    continue;
                }
                if (!t.profileKey.isEmpty()) {
                    String pkLower = t.profileKey.toLowerCase(Locale.ROOT);
                    if (!profilesByLower.containsKey(pkLower)) {
                        profilesByLower.put(pkLower, t.profileKey);
                    }
                }
                for (String tg : t.tagList()) {
                    String tgLower = tg.toLowerCase(Locale.ROOT);
                    if (!tagsByLower.containsKey(tgLower)) {
                        tagsByLower.put(tgLower, tg);
                    }
                }
                allComplete.add(t);
            }
        }

        // #185: Sort complete trips with total chronological ordering (unknown timestamps partitioned deterministically).
        Collections.sort(allComplete, CHRONOLOGICAL);

        List<TripRecorder.TripSummary> filtered = new ArrayList<>();
        Set<String> matchedProfiles = new LinkedHashSet<>();
        for (TripRecorder.TripSummary t : allComplete) {
            if (!pFilter.isEmpty() && !t.profileKey.equalsIgnoreCase(pFilter)) continue;
            if (!tFilter.isEmpty() && !hasTag(t, tFilter)) continue;
            filtered.add(t);
            matchedProfiles.add(t.profileKey.toLowerCase(Locale.ROOT));
        }

        double totalDist = 0.0;
        long totalDur = 0L;
        long totalMoving = 0L;
        long totalIdle = 0L;
        double totalFuel = 0.0;
        double pairedFuelSum = 0.0;
        double pairedDistSum = 0.0;
        boolean hasMeasuredFuelDist = false;
        boolean fuelEstimated = false;
        double bestFuel = Double.POSITIVE_INFINITY;
        double worstFuel = 0.0;
        double totalClimb = 0.0;
        double maxSpeed = 0.0;
        List<Double> fuelPts = new ArrayList<>();

        int dpfMonitored = 0;
        int regenCount = 0;
        int dpfExcursionTotal = 0;
        int unknownFuelCandidates = 0;
        double peakDpfOverall = Double.NEGATIVE_INFINITY;

        int totalAlerts = 0;
        int criticalAlerts = 0;
        Map<String, Integer> sensorAlertCounts = new LinkedHashMap<>();
        List<TripPoint> points = new ArrayList<>();

        for (TripRecorder.TripSummary t : filtered) {
            double tripDistKm = finiteNonNeg(t.distanceKm);
            totalDist += tripDistKm;
            totalDur += Math.max(0L, t.durationMs);
            totalMoving += Math.max(0L, t.movingTimeMs);
            totalIdle += Math.max(0L, t.idleTimeMs);
            totalFuel += finiteNonNeg(t.estimatedFuelLiters);
            if (t.hasAltitude && finiteNonNeg(t.elevationGainM) > 0.0) {
                totalClimb += finiteNonNeg(t.elevationGainM);
            }
            double tripMaxSpd = finiteNonNeg(t.maxSpeedKmh);
            if (tripMaxSpd > maxSpeed) maxSpeed = tripMaxSpd;

            // #167 & #184: Exact paired fuel/distance aggregation including recorded zero-flow trips,
            // while gating per-trip Best/Worst rankings consistently on >= 50% paired coverage.
            double pDist = finiteNonNeg(t.pairedDistanceKm);
            double pFuel = finiteNonNeg(t.pairedFuelLiters);
            boolean hasRecordedPaired = pDist >= 0.2 && (pFuel > 0.0
                    || t.pairedFuelDistCoveragePct > 0
                    || (t.fuelSource != null && !t.fuelSource.isEmpty()
                        && !"Unavailable".equalsIgnoreCase(t.fuelSource)));
            if (hasRecordedPaired) {
                pairedFuelSum += pFuel;
                pairedDistSum += pDist;
                hasMeasuredFuelDist = true;
                if (t.pairedFuelDistCoveragePct >= 50) {
                    double tripRate = (pFuel / pDist) * 100.0;
                    fuelPts.add(Double.valueOf(tripRate));
                    if (tripRate < bestFuel) bestFuel = tripRate;
                    if (tripRate > worstFuel) worstFuel = tripRate;
                }
            } else if (finiteNonNeg(t.avgFuelL100Km) > 0.1 && tripDistKm >= 0.2) {
                double legRate = finiteNonNeg(t.avgFuelL100Km);
                pairedDistSum += tripDistKm;
                pairedFuelSum += (legRate * tripDistKm) / 100.0;
                hasMeasuredFuelDist = true;
                if (t.pairedFuelDistCoveragePct >= 50 || t.pairedFuelDistCoveragePct == 0) {
                    fuelPts.add(Double.valueOf(legRate));
                    if (legRate < bestFuel) bestFuel = legRate;
                    if (legRate > worstFuel) worstFuel = legRate;
                }
                if (t.pairedFuelDistCoveragePct < 100) {
                    fuelEstimated = true;
                }
            }

            DpfEval dpf = evaluateDpf(t);
            if (t.fuelType == TripRecorder.FuelType.DIESEL) {
                if (dpf.hasTemp || dpf.hasAlert) {
                    dpfMonitored++;
                    if (dpf.hasTemp && dpf.peakTempC > peakDpfOverall) peakDpfOverall = dpf.peakTempC;
                }
                if (dpf.qualifying) {
                    regenCount++;
                    dpfExcursionTotal += dpf.excursions;
                }
            } else if (t.fuelType == TripRecorder.FuelType.UNKNOWN && dpf.qualifying) {
                unknownFuelCandidates++;
            }

            for (TripRecorder.AlertEvent ae : t.alertEvents) {
                Integer prev = sensorAlertCounts.get(ae.sensor);
                sensorAlertCounts.put(ae.sensor, Integer.valueOf((prev == null ? 0 : prev.intValue()) + 1));
            }
            int tripAlerts = Math.max(t.totalObservedAlerts, t.alertEvents.size());
            int tripCrit = t.criticalAlertCount();
            totalAlerts += tripAlerts;
            criticalAlerts += tripCrit;

            boolean displayDpfRegen = (t.fuelType == TripRecorder.FuelType.DIESEL) && dpf.qualifying;
            points.add(new TripPoint(
                    t.tripId, t.startedIso, t.endedIso, t.profileKey, t.fuelType, t.tags,
                    tripDistKm, t.durationMs, finiteNonNeg(t.avgFuelL100Km), finiteNonNeg(t.estimatedFuelLiters),
                    dpf.hasTemp ? dpf.peakTempC : 0.0, dpf.hasTemp, displayDpfRegen,
                    displayDpfRegen ? dpf.excursions : 0, tripAlerts, tripCrit));
        }

        // #166, #183, #209: Per-vehicle DPF distance intervals over full vehicle chronology before tag filtering.
        // Treat unassigned default "OBD Vehicle" / "OBD ..." labels as ambiguous so two cars never blend mileage.
        boolean dpfUnassigned = (matchedProfiles.size() == 1
                && isUnassignedVehicleProfile(matchedProfiles.iterator().next()));
        boolean intervalsAmbiguous = matchedProfiles.size() > 1 || dpfUnassigned;
        double avgBetween = 0.0;
        double sinceLast = 0.0;
        String lastRegenIso = "";
        int vehicleDpfRegenCount = 0;
        if (!intervalsAmbiguous && matchedProfiles.size() == 1) {
            String singleVehicleLower = matchedProfiles.iterator().next();
            double vehCumKm = 0.0;
            List<Double> vehRegenKm = new ArrayList<>();
            for (TripRecorder.TripSummary t : allComplete) {
                if (!t.profileKey.toLowerCase(Locale.ROOT).equals(singleVehicleLower)) continue;
                vehCumKm += finiteNonNeg(t.distanceKm);
                if (t.fuelType == TripRecorder.FuelType.DIESEL && evaluateDpf(t).qualifying) {
                    vehRegenKm.add(Double.valueOf(vehCumKm));
                    lastRegenIso = (t.endedIso != null && !t.endedIso.isEmpty()) ? t.endedIso : t.startedIso;
                }
            }
            vehicleDpfRegenCount = vehRegenKm.size();
            if (vehRegenKm.size() >= 2) {
                double first = vehRegenKm.get(0).doubleValue();
                double last = vehRegenKm.get(vehRegenKm.size() - 1).doubleValue();
                avgBetween = Math.max(0.0, last - first) / (vehRegenKm.size() - 1);
            }
            if (!vehRegenKm.isEmpty()) {
                sinceLast = Math.max(0.0, vehCumKm - vehRegenKm.get(vehRegenKm.size() - 1).doubleValue());
            }
        }

        boolean hasFuelEcon = hasMeasuredFuelDist && pairedDistSum >= 0.2;
        double overallFuel = hasFuelEcon ? (pairedFuelSum / pairedDistSum) * 100.0 : 0.0;
        if (Double.isInfinite(bestFuel)) bestFuel = 0.0;

        double[] fuelSeries = new double[fuelPts.size()];
        for (int i = 0; i < fuelPts.size(); i++) fuelSeries[i] = fuelPts.get(i).doubleValue();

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

        List<String> profList = new ArrayList<>(profilesByLower.values());
        Collections.sort(profList, String.CASE_INSENSITIVE_ORDER);
        List<String> tagList = new ArrayList<>(tagsByLower.values());
        Collections.sort(tagList, String.CASE_INSENSITIVE_ORDER);

        return new Report(
                pFilter, tFilter, profList, tagList,
                filtered.size(), excludedPartial,
                totalDist, totalDur, totalMoving, totalIdle,
                totalFuel, overallFuel, hasFuelEcon, pairedDistSum, fuelEstimated,
                bestFuel, worstFuel, totalClimb, maxSpeed, fuelSeries,
                dpfMonitored, regenCount, vehicleDpfRegenCount, dpfExcursionTotal,
                unknownFuelCandidates, intervalsAmbiguous, dpfUnassigned,
                avgBetween, sinceLast, lastRegenIso,
                Double.isInfinite(peakDpfOverall) ? 0.0 : peakDpfOverall,
                totalAlerts, criticalAlerts, sortedAlerts, points);
    }

    private static final class DpfEval {
        final boolean hasTemp;
        final double peakTempC;
        final boolean hasAlert;
        final boolean qualifying;
        final int excursions;
        DpfEval(boolean hasTemp, double peakTempC, boolean hasAlert, boolean qualifying, int excursions) {
            this.hasTemp = hasTemp;
            this.peakTempC = peakTempC;
            this.hasAlert = hasAlert;
            this.qualifying = qualifying;
            this.excursions = excursions;
        }
    }

    private static DpfEval evaluateDpf(TripRecorder.TripSummary t) {
        double peakDpf = Double.NEGATIVE_INFINITY;
        boolean hasDpf = false;
        TripRecorder.ChannelStats dpf1 = t.channelFor(TripRecorder.ChannelKey.CATALYST_B1S1);
        if (dpf1 != null && dpf1.count > 0 && !Double.isNaN(dpf1.max) && !Double.isInfinite(dpf1.max)) {
            hasDpf = true;
            if (dpf1.max > peakDpf) peakDpf = dpf1.max;
        }
        TripRecorder.ChannelStats dpf2 = t.channelFor(TripRecorder.ChannelKey.CATALYST_B1S2);
        if (dpf2 != null && dpf2.count > 0 && !Double.isNaN(dpf2.max) && !Double.isInfinite(dpf2.max)) {
            hasDpf = true;
            if (dpf2.max > peakDpf) peakDpf = dpf2.max;
        }
        boolean dpfAlert = false;
        for (TripRecorder.AlertEvent ae : t.alertEvents) {
            String sensorLower = ae.sensor.toLowerCase(Locale.ROOT);
            String msgLower = ae.message.toLowerCase(Locale.ROOT);
            if (msgLower.contains("dpf regen") || (sensorLower.contains("dpf") && msgLower.contains("regen"))) {
                dpfAlert = true;
                break;
            }
        }
        boolean qualifying = (hasDpf && peakDpf >= DPF_REGEN_TEMP_C) || dpfAlert;
        int excursions = qualifying ? Math.max(1, t.dpfExcursionCount) : 0;
        return new DpfEval(hasDpf, hasDpf ? peakDpf : 0.0, dpfAlert, qualifying, excursions);
    }

    private static final Comparator<TripRecorder.TripSummary> CHRONOLOGICAL =
            new Comparator<TripRecorder.TripSummary>() {
                @Override public int compare(TripRecorder.TripSummary a, TripRecorder.TripSummary b) {
                    return TripRecorder.compareTripTimestamp(a.startedIso, a.tripId, b.startedIso, b.tripId);
                }
            };

    private static boolean hasTag(TripRecorder.TripSummary t, String tagFilter) {
        for (String tg : t.tagList()) {
            if (tg.equalsIgnoreCase(tagFilter)) return true;
        }
        return false;
    }
}
