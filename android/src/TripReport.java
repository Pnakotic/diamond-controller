package app.asx.adaptercheck;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Pure-JVM multi-format Trip Report generator for TripRecorder.TripSummary.
 * Produces:
 *  1. Interactive HTML5 Trip Report (.html) — offline-ready vector Route Heatmap with optional OSM tile overlay,
 *     interactive metric switcher (Speed, Boost, RPM, Coolant, DPF, Rail, Load, EGR, Voltage, Altitude),
 *     synchronized multi-channel charts, timeline scrubber + live HUD, driving breakdown & all-sensor table.
 *  2. Native Vector PDF 1.4 Trip Report (.pdf) — embedded vector color-graded Route Heatmap(s), vector time-series
 *     charts, speed-zone/RPM-band bars, alert timeline & complete Min/Avg/Max sensor table.
 *  3. Markdown Trip Report (.md) — strictly escaped GFM summary, breakdown, alerts & all-sensor table.
 *  4. Merged OBD + GPS CSV (.csv) — RFC-4180 escaped full telemetry + GPS coordinates.
 *  5. Standard GPX 1.1 Track (.gpx) — XML track with elevation, UTC timestamps & OBD telemetry extensions.
 *  6. All-in-one compressed Trip Report Bundle (.zip) — packages all applicable report files in one action.
 */
final class TripReport {
    static final class BundleResult {
        final int fileCount;
        final long zipBytes;
        final List<String> entryNames;

        BundleResult(int fileCount, long zipBytes, List<String> entryNames) {
            this.fileCount = fileCount;
            this.zipBytes = zipBytes;
            this.entryNames = entryNames == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(entryNames));
        }
    }

    private static final String[] SPEED_ZONE_LABELS = {
            "Idle (< 1 km/h)", "City (1–50 km/h)", "Rural (50–90 km/h)", "Highway (90+ km/h)"
    };
    private static final String[] RPM_BAND_LABELS = {
            "Idle / Off (< 1000)", "Cruise (1000–2000)", "Mid (2000–3000)", "High (3000+)"
    };
    private static final float[][] ZONE_COLORS = {
            {0.45f, 0.54f, 0.59f},
            {0.06f, 0.55f, 0.44f},
            {0.14f, 0.45f, 0.78f},
            {0.85f, 0.42f, 0.12f}
    };

    private TripReport() {}

    static byte[] htmlBytes(TripRecorder.TripSummary trip) {
        return formatHtml(trip, null).getBytes(StandardCharsets.UTF_8);
    }

    static byte[] htmlBytes(TripRecorder.TripSummary trip, PdfReportWriter.MapBackgroundImage bgMap) {
        return formatHtml(trip, bgMap).getBytes(StandardCharsets.UTF_8);
    }

    static byte[] pdfBytes(TripRecorder.TripSummary trip) {
        return formatPdf(trip, null);
    }

    static byte[] pdfBytes(TripRecorder.TripSummary trip, PdfReportWriter.MapBackgroundImage bgMap) {
        return formatPdf(trip, bgMap);
    }

    static byte[] markdownBytes(TripRecorder.TripSummary trip) {
        return formatMarkdown(trip).getBytes(StandardCharsets.UTF_8);
    }

    static byte[] csvBytes(TripRecorder.TripSummary trip) {
        return formatCsv(trip).getBytes(StandardCharsets.UTF_8);
    }

    static byte[] gpxBytes(TripRecorder.TripSummary trip) {
        return formatGpx(trip).getBytes(StandardCharsets.UTF_8);
    }

    static String suggestedBundleZipName(TripRecorder.TripSummary trip) {
        if (trip == null) return "Diamond-Trip-Report.zip";
        return trip.suggestedFileName(".zip");
    }

    static byte[] bundleZipBytes(TripRecorder.TripSummary trip) throws IOException {
        return bundleZipBytes(trip, null);
    }

    static byte[] bundleZipBytes(TripRecorder.TripSummary trip,
                                 PdfReportWriter.MapBackgroundImage bgMap) throws IOException {
        if (trip == null) throw new IOException("No trip report available.");
        ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
        writeBundleZipToStream(trip, bgMap, baos);
        return baos.toByteArray();
    }

    /**
     * Atomically writes a compressed ZIP bundle containing all applicable formats of a single trip
     * report (.html, .pdf, .md, .csv, and .gpx when GPS track exists) directly to disk so Android
     * can stream it to SAF off the UI thread without duplicating the archive in heap.
     */
    static BundleResult writeBundleZip(TripRecorder.TripSummary trip,
                                       PdfReportWriter.MapBackgroundImage bgMap,
                                       File destFile) throws IOException {
        if (trip == null || destFile == null) {
            throw new IOException("Trip report or destination file missing.");
        }
        File parent = destFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Could not create cache directory.");
        }
        File tmp = new File(parent, "." + destFile.getName() + "." + System.nanoTime() + ".tmp");
        List<String> entries;
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp);
                 BufferedOutputStream bos = new BufferedOutputStream(fos, 8192)) {
                entries = writeBundleZipToStream(trip, bgMap, bos);
                bos.flush();
            }
            if (!tmp.renameTo(destFile)) {
                tmp.delete();
                throw new IOException("Could not finalize trip report archive.");
            }
            return new BundleResult(entries.size(), destFile.length(), entries);
        } catch (IOException | RuntimeException e) {
            if (tmp.exists()) tmp.delete();
            throw (e instanceof IOException) ? (IOException) e : new IOException(e.getMessage(), e);
        }
    }

    private static List<String> writeBundleZipToStream(TripRecorder.TripSummary trip,
                                                       PdfReportWriter.MapBackgroundImage bgMap,
                                                       OutputStream out) throws IOException {
        long entryTimeMs = TripRecorder.parseIsoEpochMs(trip.endedIso);
        if (entryTimeMs <= 0L) entryTimeMs = TripRecorder.parseIsoEpochMs(trip.startedIso);
        if (entryTimeMs <= 0L) entryTimeMs = System.currentTimeMillis();

        List<String> names = new ArrayList<>(5);
        ZipOutputStream zos = new ZipOutputStream(out);
        zos.setLevel(Deflater.DEFAULT_COMPRESSION);
        try {
            addBundleEntry(zos, trip.suggestedFileName(".html"), htmlBytes(trip, bgMap), entryTimeMs, names);
            addBundleEntry(zos, trip.suggestedFileName(".pdf"), pdfBytes(trip, bgMap), entryTimeMs, names);
            addBundleEntry(zos, trip.suggestedFileName(".md"), markdownBytes(trip), entryTimeMs, names);
            addBundleEntry(zos, trip.suggestedFileName(".csv"), csvBytes(trip), entryTimeMs, names);
            if (trip.hasGpsTrack()) {
                addBundleEntry(zos, trip.suggestedFileName(".gpx"), gpxBytes(trip), entryTimeMs, names);
            }
            zos.finish();
            zos.flush();
        } finally {
            zos.close();
        }
        return names;
    }

    private static void addBundleEntry(ZipOutputStream zos, String name, byte[] bytes,
                                       long timeMs, List<String> names) throws IOException {
        ZipEntry ze = new ZipEntry(name);
        ze.setTime(timeMs);
        zos.putNextEntry(ze);
        zos.write(bytes);
        zos.closeEntry();
        names.add(name);
    }

    // =========================================================================
    // 1. Native Vector PDF 1.4 Trip Report (.pdf)
    // =========================================================================

    static byte[] formatPdf(TripRecorder.TripSummary t) {
        return formatPdf(t, null);
    }

    static byte[] formatPdf(TripRecorder.TripSummary t, PdfReportWriter.MapBackgroundImage bgMap) {
        PdfReportWriter pdf = new PdfReportWriter();
        String kicker = "Diamond Controller " + t.appVersion + " · Continuous Trip Telemetry Report";
        String subtitle = t.startedIso + " · " + t.headline()
                + (t.adapterInfo.isEmpty() ? "" : " · " + t.adapterInfo);
        pdf.drawHeaderBanner(kicker, t.vehicleHeaderLabel(), subtitle);

        int sec = 1;
        // Section 1: Trip KPIs
        pdf.drawSectionHeader((sec++) + ". Trip Summary & Analytics");
        pdf.drawKeyValue("Started / Ended", t.startedIso + "  ->  " + t.endedIso);
        pdf.drawKeyValue("Stop reason", t.stopReason);
        pdf.drawKeyValue("Duration (Moving / Idle)", TripRecorder.formatDuration(t.durationMs)
                + "  (" + TripRecorder.formatDuration(t.movingTimeMs) + " moving · "
                + TripRecorder.formatDuration(t.idleTimeMs) + " idle)");
        String distDetail = !t.distanceSource.isEmpty() ? ("  [" + t.distanceSource + "]") : "";
        if (t.gpsDistanceKm > 0.01 && t.obdDistanceKm > 0.01) {
            distDetail += String.format(Locale.ROOT, "  (GPS %.2f km · OBD %.2f km)", t.gpsDistanceKm, t.obdDistanceKm);
        }
        pdf.drawKeyValue("Distance", String.format(Locale.ROOT, "%.2f km", t.distanceKm) + distDetail);
        pdf.drawKeyValue("Speed (Avg / Moving / Max)",
                String.format(Locale.ROOT, "%.1f km/h avg · %.1f km/h moving · %.0f km/h max",
                        t.avgSpeedKmh, t.avgMovingSpeedKmh, t.maxSpeedKmh));
        if (t.hasSpeedoOffset) {
            pdf.drawKeyValue("Speedometer vs GPS", String.format(Locale.ROOT, "%+.1f%% (OBD vs GPS >=25 km/h)", t.speedoOffsetPct));
        }
        if (t.hasAltitude) {
            pdf.drawKeyValue("Elevation", String.format(Locale.ROOT, "+%.0f m climb · -%.0f m descent · Range %.0f to %.0f m",
                    t.elevationGainM, t.elevationLossM, t.minAltitudeM, t.maxAltitudeM));
        }
        if (t.estimatedFuelLiters > 0.01) {
            String fuelTxt = String.format(Locale.ROOT, "%.2f L", t.estimatedFuelLiters);
            if (t.avgFuelL100Km > 0.1) {
                fuelTxt += String.format(Locale.ROOT, " (%.1f L/100 km)", t.avgFuelL100Km);
            }
            if (!t.fuelSource.isEmpty()) fuelTxt += " · " + t.fuelSource;
            pdf.drawKeyValue("Fuel consumption", fuelTxt);
        }
        int observedAlerts = Math.max(t.totalObservedAlerts, t.alertEvents.size());
        String capLine = String.format(Locale.ROOT, "%d samples (%.2f Hz) · %d unique GPS fixes · %d alerts",
                t.totalSamples, t.sampleRateHz, t.gpsFixCount, observedAlerts);
        if (observedAlerts > t.alertEvents.size()) {
            capLine += " (" + t.alertEvents.size() + " retained, critical prioritized)";
        }
        if (t.compacted) {
            capLine += " · thinned (" + t.samples.size() + " of " + t.totalSamples + " stored)";
        } else if (t.truncated) {
            capLine += " · TRUNCATED (" + t.samples.size() + " rows recovered)";
        }
        pdf.drawKeyValue("Telemetry capture", capLine);
        if (!t.startMilSummary.isEmpty()) {
            String milTxt = t.startMilSummary;
            if (!t.endMilSummary.isEmpty() && !t.endMilSummary.equals(t.startMilSummary)) {
                milTxt += "  ->  End: " + t.endMilSummary;
            }
            pdf.drawKeyValue("Engine monitor / MIL", milTxt);
        }
        String boostNote = t.boostMeasurementNote();
        if (!boostNote.isEmpty()) {
            pdf.drawKeyValue("Boost measurement note", boostNote);
        }
        if (!t.tags.isEmpty()) {
            pdf.drawKeyValue("Tags", t.tags);
        }
        if (!t.notes.isEmpty()) {
            pdf.drawKeyValue("Notes", t.notes);
        }

        // Route Heatmaps (Vector GPS Track + optional embedded OSM street background, #227)
        if (t.hasGpsTrack()) {
            TripRecorder.ChannelKey primaryKey = null;
            if (countGpsColocated(t, TripRecorder.ChannelKey.SPEED) >= 2) {
                primaryKey = TripRecorder.ChannelKey.SPEED;
            } else if (countGpsColocated(t, TripRecorder.ChannelKey.GPS_SPEED) >= 2) {
                primaryKey = TripRecorder.ChannelKey.GPS_SPEED;
            }

            TripRecorder.ChannelKey secondKey = null;
            if (countGpsColocated(t, TripRecorder.ChannelKey.BOOST) >= 2) {
                secondKey = TripRecorder.ChannelKey.BOOST;
            } else if (countGpsColocated(t, TripRecorder.ChannelKey.CATALYST_B1S1) >= 2) {
                secondKey = TripRecorder.ChannelKey.CATALYST_B1S1;
            } else if (countGpsColocated(t, TripRecorder.ChannelKey.RPM) >= 2) {
                secondKey = TripRecorder.ChannelKey.RPM;
            }
            if (secondKey == primaryKey) secondKey = null;

            if (primaryKey != null || secondKey != null) {
                pdf.drawSectionHeader((sec++) + ". GPS Route Heatmaps");
                List<double[]> alertPins = new ArrayList<>();
                for (TripRecorder.AlertEvent ae : t.alertEvents) {
                    if (ae.hasGps) alertPins.add(new double[]{ae.lat, ae.lon});
                }
                if (primaryKey != null) {
                    drawPdfHeatmapForKey(pdf, t, primaryKey, "Route Heatmap — Speed", alertPins, bgMap);
                }
                if (secondKey != null) {
                    String chName = t.channelNameFor(secondKey);
                    drawPdfHeatmapForKey(pdf, t, secondKey, "Route Heatmap — " + chName, alertPins, bgMap);
                }
            }
        }

        // Driving Breakdown & Vector Time-Series Charts
        pdf.drawSectionHeader((sec++) + ". Driving Breakdown & Telemetry Charts");
        pdf.drawHorizontalBars("Speed Zones", SPEED_ZONE_LABELS, t.speedZoneMs, ZONE_COLORS);
        pdf.drawHorizontalBars("Engine RPM Bands", RPM_BAND_LABELS, t.rpmBandMs, ZONE_COLORS);

        double durSec = Math.max(1.0, t.durationMs / 1000.0);
        drawPdfChartForKey(pdf, t, TripRecorder.ChannelKey.SPEED, "Vehicle Speed (OBD)", durSec, 0.05f, 0.45f, 0.42f);
        drawPdfChartForKey(pdf, t, TripRecorder.ChannelKey.RPM, "Engine Speed (RPM)", durSec, 0.16f, 0.40f, 0.72f);
        drawPdfChartForKey(pdf, t, TripRecorder.ChannelKey.BOOST, "Turbo Boost (Gauge)", durSec, 0.78f, 0.36f, 0.08f);
        drawPdfChartForKey(pdf, t, TripRecorder.ChannelKey.FUEL_RAIL, "Fuel Rail Pressure", durSec, 0.48f, 0.24f, 0.62f);
        drawPdfChartForKey(pdf, t, TripRecorder.ChannelKey.COOLANT, "Coolant Temperature", durSec, 0.10f, 0.54f, 0.34f);
        drawPdfChartForKey(pdf, t, TripRecorder.ChannelKey.CATALYST_B1S1, "Catalyst / DPF Temperature (B1S1)", durSec, 0.72f, 0.16f, 0.16f);
        drawPdfChartForKey(pdf, t, TripRecorder.ChannelKey.CATALYST_B1S2, "Catalyst / DPF Temperature (B1S2)", durSec, 0.56f, 0.20f, 0.42f);
        drawPdfChartForKey(pdf, t, TripRecorder.ChannelKey.VOLTAGE, "Battery / Alternator Voltage", durSec, 0.25f, 0.46f, 0.52f);
        if (t.hasAltitude) {
            drawPdfChartForKey(pdf, t, TripRecorder.ChannelKey.ALTITUDE, "GPS Elevation Profile", durSec, 0.32f, 0.42f, 0.48f);
        }

        // Threshold Alerts (severity-prioritized so critical alerts are never omitted, #133)
        if (!t.alertEvents.isEmpty()) {
            List<TripRecorder.AlertEvent> shownAlerts = t.prioritizedAlerts(60);
            String alertTitle = (observedAlerts > shownAlerts.size())
                    ? String.format(Locale.ROOT, "Threshold Alert Events (showing %d of %d observed; %d critical)",
                            shownAlerts.size(), observedAlerts, t.criticalAlertCount())
                    : ("Threshold Alert Events (" + shownAlerts.size() + ")");
            pdf.drawSectionHeader((sec++) + ". " + alertTitle);
            if (observedAlerts > shownAlerts.size()) {
                pdf.drawMutedParagraph(String.format(Locale.ROOT,
                        "All %d critical alert(s) prioritized; %d lower-severity event(s) omitted for PDF compactness.",
                        t.criticalAlertCount(), observedAlerts - shownAlerts.size()));
            }
            float[] wa = {62f, 115f, 88f, 250f};
            pdf.drawTableRow(new String[]{"Elapsed", "Sensor", "Reading", "Alert"}, wa, true, false, -1, PdfReportWriter.TONE_NONE);
            for (int i = 0; i < shownAlerts.size(); i++) {
                TripRecorder.AlertEvent ae = shownAlerts.get(i);
                int tone = ae.level == SensorAlerts.Level.CRITICAL ? PdfReportWriter.TONE_CRITICAL
                        : (ae.level == SensorAlerts.Level.WARN ? PdfReportWriter.TONE_WARN : PdfReportWriter.TONE_INFO);
                pdf.drawTableRow(new String[]{
                        TripRecorder.formatDuration(ae.elapsedMs),
                        ae.sensor,
                        ae.value,
                        ae.message
                }, wa, false, (i % 2) == 1, 3, tone);
            }
        }

        // Complete All-Sensor Summary Table
        pdf.drawSectionHeader((sec++) + ". Complete All-Sensor Readings (Min / Avg / Max)");
        if (!t.channels.isEmpty()) {
            float[] wc = {185f, 90f, 90f, 90f, 60f};
            pdf.drawTableRow(new String[]{"Channel", "Min", "Avg", "Max", "Samples"}, wc, true, false, -1, PdfReportWriter.TONE_NONE);
            int row = 0;
            for (TripRecorder.ChannelStats cs : t.channels.values()) {
                if (cs.count == 0) continue;
                pdf.drawTableRow(new String[]{
                        cs.name,
                        cs.formatVal(cs.min),
                        cs.formatVal(cs.avg()),
                        cs.formatVal(cs.max),
                        Integer.toString(cs.count)
                }, wc, false, (row++ % 2) == 1, -1, PdfReportWriter.TONE_NONE);
            }
        } else {
            pdf.drawMutedParagraph("No numeric sensor channels recorded.");
        }
        if (!t.supportedPids.isEmpty()) {
            pdf.drawSubHeader("Advertised Mode 01 PIDs");
            pdf.drawMonoBlock(t.supportedPids);
        }

        return pdf.build("Diamond Controller " + t.appVersion + " · Offline Trip Report (VIN masked)");
    }

    private static int countGpsColocated(TripRecorder.TripSummary t, TripRecorder.ChannelKey key) {
        int n = 0;
        for (TripRecorder.Sample s : t.samples) {
            if (s.gps == null || !s.gps.validCoords()) continue;
            Double val = s.numericFor(key);
            if (val != null && !Double.isNaN(val.doubleValue()) && !Double.isInfinite(val.doubleValue())) {
                n++;
            }
        }
        return n;
    }

    private static void drawPdfHeatmapForKey(PdfReportWriter pdf, TripRecorder.TripSummary t,
                                             TripRecorder.ChannelKey key, String title,
                                             List<double[]> alertPins, PdfReportWriter.MapBackgroundImage bgMap) {
        TripRecorder.ChannelStats cs = t.channelFor(key);
        List<double[]> pts = new ArrayList<>();
        double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
        int validMetricCount = 0;
        for (TripRecorder.Sample s : t.samples) {
            if (s.gps == null || !s.gps.validCoords()) continue;
            Double val = s.numericFor(key);
            if (val != null && !Double.isNaN(val.doubleValue()) && !Double.isInfinite(val.doubleValue())) {
                double v = val.doubleValue();
                pts.add(new double[]{s.gps.lat, s.gps.lon, v});
                if (v < minV) minV = v;
                if (v > maxV) maxV = v;
                validMetricCount++;
            } else {
                // #227: Preserve GPS road geometry with neutral-grey segment when slow-tier metric is absent on this sample.
                pts.add(new double[]{s.gps.lat, s.gps.lon, Double.NaN});
            }
        }
        if (pts.size() < 2 || validMetricCount < 2) return;
        String unit = cs != null ? cs.unit : "";
        pdf.drawRouteHeatmap(title, pts, minV, maxV, unit, alertPins, bgMap);
    }

    private static void drawPdfChartForKey(PdfReportWriter pdf, TripRecorder.TripSummary t,
                                           TripRecorder.ChannelKey key, String title, double durSec,
                                           float r, float g, float b) {
        TripRecorder.ChannelStats cs = t.channelFor(key);
        if (cs == null || cs.count < 2) return;
        List<double[]> pts = new ArrayList<>();
        for (TripRecorder.Sample s : t.samples) {
            Double v = s.numericFor(key);
            if (v != null) pts.add(new double[]{s.elapsedMs / 1000.0, v.doubleValue()});
        }
        if (pts.size() < 2) return;
        String stats = "Min " + cs.formatVal(cs.min) + " · Avg " + cs.formatVal(cs.avg()) + " · Max " + cs.formatVal(cs.max);
        pdf.drawLineChart(title, cs.unit, pts, durSec, r, g, b, stats);
    }

    // =========================================================================
    // 2. Interactive Self-Contained HTML5 Trip Report (.html)
    // =========================================================================

    static String formatHtml(TripRecorder.TripSummary t) {
        return formatHtml(t, null);
    }

    static String formatHtml(TripRecorder.TripSummary t, PdfReportWriter.MapBackgroundImage bgMap) {
        boolean hasEmbeddedMap = bgMap != null && bgMap.isValid();
        StringBuilder h = new StringBuilder(hasEmbeddedMap ? 65536 : 24576);
        String docTitle = "Diamond Controller Trip Report · " + t.profileKey + " · " + t.startedIso;
        h.append("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
         .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n")
         .append("<meta name=\"referrer\" content=\"no-referrer-when-downgrade\">\n")
         .append("<title>").append(InspectionReport.escapeHtml(docTitle)).append("</title>\n")
         .append("<style>\n")
         .append("*{box-sizing:border-box}body{margin:0 auto;padding:20px;max-width:1120px;font:14px/1.5 system-ui,-apple-system,sans-serif;color:#12242e;background:#f2f6f8}\n")
         .append("header{background:linear-gradient(135deg,#0b3b3c,#135254);color:#fff;padding:22px 26px;border-radius:16px;margin-bottom:16px}\n")
         .append("header small{display:block;letter-spacing:.08em;text-transform:uppercase;opacity:.82;font-weight:700}\n")
         .append("header h1{margin:4px 0 6px;font-size:24px}header p{margin:0;opacity:.92;font-size:13.5px}\n")
         .append(".kpis{display:grid;grid-template-columns:repeat(auto-fill,minmax(165px,1fr));gap:10px;margin-bottom:16px}\n")
         .append(".kpi{background:#fff;border:1px solid #d5e1e6;border-radius:12px;padding:12px 14px}\n")
         .append(".kpi .k{font-size:11px;text-transform:uppercase;letter-spacing:.05em;color:#546a76;font-weight:700}\n")
         .append(".kpi .v{font-size:20px;font-weight:800;color:#0b3b3c;margin-top:2px}.kpi .s{font-size:12px;color:#5b727e}\n")
         .append("section{background:#fff;border:1px solid #d5e1e6;border-radius:14px;padding:18px 20px;margin-bottom:16px}\n")
         .append("h2{margin:0 0 12px;font-size:16.5px;color:#0b3b3c;border-bottom:1px solid #e6eff2;padding-bottom:7px}\n")
         .append(".controls{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin-bottom:10px}\n")
         .append(".pill{border:1px solid #c6d6dc;background:#f6fafb;color:#17343e;border-radius:999px;padding:5px 12px;font-size:12px;font-weight:600;cursor:pointer}\n")
         .append(".pill.active{background:#0b3b3c;color:#fff;border-color:#0b3b3c}\n")
         .append(".map-wrap{position:relative;border:1px solid #cbdbe1;border-radius:12px;overflow:hidden;background:#e8f0f3}\n")
         .append("canvas.map{display:block;width:100%;height:420px;cursor:crosshair}\n")
         .append(".legend{display:flex;align-items:center;gap:10px;padding:8px 12px;background:#f7fafb;border-top:1px solid #e0eaee;font-size:12px;color:#354d58;flex-wrap:wrap}\n")
         .append(".grad{width:160px;height:10px;border-radius:5px;background:linear-gradient(90deg,#1f70d9,#0f9e6b,#eb9914,#d12424)}\n")
         .append(".scrubber{display:flex;align-items:center;gap:12px;margin-top:12px;padding:10px 14px;background:#f4f8fa;border:1px solid #d9e5ea;border-radius:10px}\n")
         .append(".scrubber input{flex:1;accent-color:#0b3b3c}\n")
         .append("#scrubTime{min-width:72px;font-variant-numeric:tabular-nums}\n")
         .append("#scrubMeta{min-width:190px;text-align:right;font-size:12px;color:#546a76;font-variant-numeric:tabular-nums;white-space:nowrap}\n")
         .append(".hud{display:grid;grid-template-columns:repeat(auto-fill,minmax(145px,1fr));gap:8px;margin-top:10px}\n")
         .append(".hud-item{background:#fafcfd;border:1px solid #e0eaee;border-radius:8px;padding:6px 10px;min-height:48px}\n")
         .append(".hud-item.held{background:#f4f7f9;border-color:#e5edf1}\n")
         .append(".hud-item .hk{font-size:10.5px;color:#546a76;font-weight:700;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}\n")
         .append(".hud-item .hv{font-size:14px;font-weight:700;color:#10252f;font-variant-numeric:tabular-nums;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}\n")
         .append(".hud-item.held .hv{color:#6a808c}\n")
         .append(".charts{display:grid;grid-template-columns:repeat(auto-fit,minmax(320px,1fr));gap:12px}\n")
         .append(".chart-card{border:1px solid #dce7ec;border-radius:10px;padding:10px 12px;background:#fafcfd}\n")
         .append(".chart-head{display:flex;justify-content:space-between;font-size:12px;margin-bottom:4px}\n")
         .append(".chart-head strong{color:#0b3b3c}.chart-head span{color:#5b727e}\n")
         .append("canvas.chart{display:block;width:100%;height:140px;cursor:crosshair}\n")
         .append(".bars{display:grid;grid-template-columns:repeat(auto-fit,minmax(280px,1fr));gap:16px}\n")
         .append(".bar-row{margin-bottom:8px}.bar-top{display:flex;justify-content:space-between;font-size:12.5px;margin-bottom:3px}\n")
         .append(".bar-bg{height:9px;background:#e8f0f3;border-radius:5px;overflow:hidden}.bar-fill{height:100%;border-radius:5px}\n")
         .append("table{width:100%;border-collapse:collapse;font-size:13px}\n")
         .append("th,td{text-align:left;padding:7px 9px;border-bottom:1px solid #edf3f5;vertical-align:top}\n")
         .append("th{color:#49616d;font-weight:700;background:#f7fafb}\n")
         .append(".badge{display:inline-block;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:700}\n")
         .append(".ok{background:#e1f5ee;color:#0a5c46}.warn{background:#fef3c7;color:#92400e}.err{background:#fde8e8;color:#9b1c1c}.info{background:#e0f2fe;color:#075985}\n")
         .append(".mono{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:12px;background:#f3f7f9;padding:8px 10px;border-radius:8px;overflow-wrap:anywhere}\n")
         .append("footer{font-size:12px;color:#5b727e;text-align:center;margin-top:16px}\n")
         .append("@media print{body{background:#fff;padding:0}.scrubber,.controls{display:none}}\n")
         .append("</style>\n</head>\n<body>\n");

        h.append("<header>\n<small>Diamond Controller ").append(InspectionReport.escapeHtml(t.appVersion))
         .append(" · Continuous Trip Report</small>\n<h1>").append(InspectionReport.escapeHtml(t.vehicleHeaderLabel()))
         .append("</h1>\n<p>").append(InspectionReport.escapeHtml(t.startedIso))
         .append(" → ").append(InspectionReport.escapeHtml(t.endedIso))
         .append(" · ").append(InspectionReport.escapeHtml(t.stopReason));
        if (!t.adapterInfo.isEmpty()) h.append(" · ").append(InspectionReport.escapeHtml(t.adapterInfo));
        h.append("</p>\n</header>\n");

        // KPI Grid
        h.append("<div class=\"kpis\">\n");
        appendKpi(h, "Distance", String.format(Locale.ROOT, "%.2f km", t.distanceKm),
                !t.distanceSource.isEmpty() ? t.distanceSource : (t.gpsDistanceKm > 0.01 ? "GPS track" : "OBD integrated"));
        appendKpi(h, "Duration", TripRecorder.formatDuration(t.durationMs),
                TripRecorder.formatDuration(t.movingTimeMs) + " moving · " + TripRecorder.formatDuration(t.idleTimeMs) + " idle");
        appendKpi(h, "Max / Avg Speed", String.format(Locale.ROOT, "%.0f / %.0f km/h", t.maxSpeedKmh, t.avgSpeedKmh),
                String.format(Locale.ROOT, "Moving avg %.0f km/h", t.avgMovingSpeedKmh));
        if (t.hasAltitude) {
            appendKpi(h, "Elevation", String.format(Locale.ROOT, "+%.0f / -%.0f m", t.elevationGainM, t.elevationLossM),
                    String.format(Locale.ROOT, "%.0f – %.0f m", t.minAltitudeM, t.maxAltitudeM));
        }
        if (t.estimatedFuelLiters > 0.01) {
            appendKpi(h, "Est. Fuel", String.format(Locale.ROOT, "%.2f L", t.estimatedFuelLiters),
                    t.avgFuelL100Km > 0.1
                            ? String.format(Locale.ROOT, "%.1f L/100 km · %s", t.avgFuelL100Km, t.fuelSource)
                            : t.fuelSource);
        }
        if (t.hasSpeedoOffset) {
            appendKpi(h, "Speedo vs GPS", String.format(Locale.ROOT, "%+.1f%%", t.speedoOffsetPct), "OBD vs GPS >=25 km/h");
        }
        int observedAlerts = Math.max(t.totalObservedAlerts, t.alertEvents.size());
        String capSub = String.format(Locale.ROOT, "%.2f Hz · %d unique GPS · %d alerts",
                t.sampleRateHz, t.gpsFixCount, observedAlerts);
        if (observedAlerts > t.alertEvents.size()) capSub += " (" + t.alertEvents.size() + " retained)";
        if (t.compacted) capSub += " · thinned (" + t.samples.size() + " stored)";
        if (t.truncated) capSub += " · TRUNCATED";
        appendKpi(h, "Data Captured", t.totalSamples + " samples", capSub);
        h.append("</div>\n");
        String boostNote = t.boostMeasurementNote();
        if (!boostNote.isEmpty()) {
            h.append("<div style=\"background:#fffbeb;border:1px solid #f59e0b;color:#78350f;border-radius:10px;padding:10px 14px;margin-bottom:14px;font-size:12.5px\"><strong>Boost measurement range note:</strong> ")
             .append(InspectionReport.escapeHtml(boostNote)).append("</div>\n");
        }
        if (!t.tags.isEmpty() || !t.notes.isEmpty()) {
            h.append("<div style=\"background:#fff;border:1px solid #d5e2e8;border-radius:10px;padding:10px 14px;margin-bottom:14px;font-size:13px;color:#17323d\">");
            if (!t.tags.isEmpty()) {
                h.append("<div><strong>Tags:</strong> ").append(InspectionReport.escapeHtml(t.tags)).append("</div>");
            }
            if (!t.notes.isEmpty()) {
                h.append("<div style=\"margin-top:4px;white-space:pre-wrap\"><strong>Notes:</strong> ")
                 .append(InspectionReport.escapeHtml(t.notes)).append("</div>");
            }
            h.append("</div>\n");
        }

        // Interactive Route Heatmap + Scrubber HUD
        h.append("<section>\n<h2>Route Map &amp; Metric Heatmaps</h2>\n");
        if (t.hasGpsTrack()) {
            h.append("<div class=\"controls\" id=\"metricPills\"></div>\n")
             .append("<div class=\"map-wrap\"><canvas id=\"routeMap\" class=\"map\"></canvas>\n")
             .append("<div class=\"legend\"><span id=\"legMin\">0</span><div class=\"grad\"></div><span id=\"legMax\">100</span>")
             .append("<span style=\"margin-left:auto\">A = Start · B = Finish · ◆ = Peak · ▲ = Alert</span>")
             .append("<button class=\"pill\" id=\"tileToggle\" type=\"button\">")
             .append(hasEmbeddedMap ? "OSM Road Map: On (Embedded Offline)" : "OSM Road Map: Off (Offline Vector)")
             .append("</button></div>")
             .append("<div style=\"font-size:11px;color:#546a76;padding:6px 12px\">")
             .append("<span id=\"osmNote\">")
             .append(hasEmbeddedMap
                     ? "Embedded OpenStreetMap road background (works 100% offline with zero browser tile requests)."
                     : "Offline vector map by default (zero external requests). Enabling OSM Road Map fetches route-area OpenStreetMap tiles.")
             .append("</span>")
             .append(" <span id=\"osmAttr\" style=\"display:").append(hasEmbeddedMap ? "inline" : "none")
             .append("\">Map data © <a href=\"https://www.openstreetmap.org/copyright\" target=\"_blank\" rel=\"noopener noreferrer\" style=\"color:#0b3b3c\">OpenStreetMap contributors (ODbL · openstreetmap.org/copyright)</a>.</span></div></div>\n");
        } else {
            h.append("<p>No GPS track recorded for this trip (OBD-only or fewer than 2 unique GPS fixes). Interactive charts and full sensor telemetry are shown below.</p>\n");
        }
        h.append("<div class=\"scrubber\"><strong id=\"scrubTime\">0s</strong>")
         .append("<input id=\"scrubRange\" type=\"range\" min=\"0\" max=\"0\" value=\"0\">")
         .append("<span id=\"scrubMeta\">Drag to inspect any second</span></div>\n")
         .append("<div class=\"hud\" id=\"hudGrid\"></div>\n</section>\n");

        // Multi-Channel Synchronized Graphs
        h.append("<section>\n<h2>Telemetry Graphs</h2>\n<div class=\"charts\" id=\"chartsGrid\"></div>\n</section>\n");

        // Driving Breakdown
        h.append("<section>\n<h2>Driving Breakdown</h2>\n<div class=\"bars\">\n");
        appendHtmlBars(h, "Speed Zones", SPEED_ZONE_LABELS, t.speedZoneMs,
                new String[]{"#738a96", "#0f8c70", "#2473c7", "#d96b1f"});
        appendHtmlBars(h, "Engine RPM Bands", RPM_BAND_LABELS, t.rpmBandMs,
                new String[]{"#738a96", "#0f8c70", "#2473c7", "#c92a2a"});
        h.append("</div>\n</section>\n");

        // Threshold Alerts (#133: show observed vs retained counts; all critical alerts preserved)
        if (!t.alertEvents.isEmpty()) {
            h.append("<section>\n<h2>Threshold Alert Events (");
            if (observedAlerts > t.alertEvents.size()) {
                h.append(t.alertEvents.size()).append(" retained of ").append(observedAlerts)
                 .append(" observed; ").append(t.criticalAlertCount()).append(" critical");
            } else {
                h.append(t.alertEvents.size());
            }
            h.append(")</h2>\n");
            if (observedAlerts > t.alertEvents.size()) {
                h.append("<p style=\"font-size:12px;color:#546a76;margin-top:0\">All critical alerts are retained; ")
                 .append(observedAlerts - t.alertEvents.size())
                 .append(" lower-severity event(s) were omitted by the per-trip retention cap.</p>\n");
            }
            h.append("<table><thead><tr><th>Elapsed</th><th>Time</th><th>Sensor</th><th>Reading</th><th>Alert</th></tr></thead><tbody>\n");
            for (TripRecorder.AlertEvent ae : t.alertEvents) {
                String cls = ae.level == SensorAlerts.Level.CRITICAL ? "err"
                        : (ae.level == SensorAlerts.Level.WARN ? "warn" : "info");
                h.append("<tr><td>").append(InspectionReport.escapeHtml(TripRecorder.formatDuration(ae.elapsedMs)))
                 .append("</td><td>").append(InspectionReport.escapeHtml(ae.isoTime))
                 .append("</td><td><strong>").append(InspectionReport.escapeHtml(ae.sensor))
                 .append("</strong></td><td>").append(InspectionReport.escapeHtml(ae.value))
                 .append("</td><td><span class=\"badge ").append(cls).append("\">")
                 .append(InspectionReport.escapeHtml(ae.message)).append("</span></td></tr>\n");
            }
            h.append("</tbody></table>\n</section>\n");
        }

        // Complete All-Sensor Table
        h.append("<section>\n<h2>All Discovered Sensor Readings</h2>\n");
        if (!t.channels.isEmpty()) {
            h.append("<table><thead><tr><th>Channel</th><th>Min</th><th>Avg</th><th>Max</th><th>Samples</th></tr></thead><tbody>\n");
            for (TripRecorder.ChannelStats cs : t.channels.values()) {
                if (cs.count == 0) continue;
                h.append("<tr><td><strong>").append(InspectionReport.escapeHtml(cs.name))
                 .append("</strong></td><td>").append(InspectionReport.escapeHtml(cs.formatVal(cs.min)))
                 .append("</td><td>").append(InspectionReport.escapeHtml(cs.formatVal(cs.avg())))
                 .append("</td><td>").append(InspectionReport.escapeHtml(cs.formatVal(cs.max)))
                 .append("</td><td>").append(cs.count).append("</td></tr>\n");
            }
            h.append("</tbody></table>\n");
        }
        if (!t.supportedPids.isEmpty()) {
            h.append("<h3 style=\"margin-top:14px;font-size:13.5px;color:#0b3b3c\">Advertised Mode 01 PIDs</h3>\n<div class=\"mono\">")
             .append(InspectionReport.escapeHtml(t.supportedPids)).append("</div>\n");
        }
        h.append("</section>\n");

        h.append("<footer>Generated locally by Diamond Controller (offline, VIN masked, read-only). Optional OSM road tiles load only when online.</footer>\n");

        // Embedded compact JSON payload + zero-dependency interactive Canvas renderer
        h.append("<script>\nconst TRIP = ");
        appendTripJson(h, t, bgMap);
        h.append(";\n")
         .append(INTERACTIVE_TRIP_JS)
         .append("\n</script>\n</body>\n</html>\n");
        return h.toString();
    }

    private static void appendKpi(StringBuilder h, String label, String val, String sub) {
        h.append("<div class=\"kpi\"><div class=\"k\">").append(InspectionReport.escapeHtml(label))
         .append("</div><div class=\"v\">").append(InspectionReport.escapeHtml(val))
         .append("</div><div class=\"s\">").append(InspectionReport.escapeHtml(sub)).append("</div></div>\n");
    }

    private static void appendHtmlBars(StringBuilder h, String title, String[] labels, long[] vals, String[] colors) {
        long total = 0L;
        for (long v : vals) total += Math.max(0L, v);
        h.append("<div><h3 style=\"margin:0 0 8px;font-size:14px;color:#0b3b3c\">").append(InspectionReport.escapeHtml(title)).append("</h3>\n");
        for (int i = 0; i < labels.length; i++) {
            double pct = total > 0L ? (Math.max(0L, vals[i]) * 100.0 / total) : 0.0;
            h.append("<div class=\"bar-row\"><div class=\"bar-top\"><span>").append(InspectionReport.escapeHtml(labels[i]))
             .append("</span><span>").append(String.format(Locale.ROOT, "%.0f%% (%s)", pct, TripRecorder.formatDuration(vals[i])))
             .append("</span></div><div class=\"bar-bg\"><div class=\"bar-fill\" style=\"width:")
             .append(String.format(Locale.ROOT, "%.1f%%;background:%s", pct, colors[i % colors.length]))
             .append("\"></div></div></div>\n");
        }
        h.append("</div>\n");
    }

    private static void appendTripJson(StringBuilder sb, TripRecorder.TripSummary t,
                                       PdfReportWriter.MapBackgroundImage bgMap) {
        List<String> metrics = t.availableHeatmapMetrics();
        int n = t.samples.size();
        boolean[] keep = new boolean[n];
        int step = Math.max(1, n / 1600);
        // Independent GPS index tracking so periodic GPS alignment (e.g. odd indices with stride 2)
        // never drops the GPS track from exported HTML (#132).
        int gpsCount = 0;
        int firstGpsIdx = -1;
        int lastGpsIdx = -1;
        for (int i = 0; i < n; i++) {
            TripRecorder.Sample s = t.samples.get(i);
            if (i == 0 || i == n - 1 || !s.alerts.isEmpty() || (i % step) == 0) {
                keep[i] = true;
            }
            if (s.gps != null && s.gps.validCoords()) {
                if (firstGpsIdx < 0) firstGpsIdx = i;
                lastGpsIdx = i;
                gpsCount++;
            }
        }
        if (gpsCount > 0) {
            keep[firstGpsIdx] = true;
            keep[lastGpsIdx] = true;
            int gpsStep = Math.max(1, gpsCount / 1600);
            int gpsSeen = 0;
            for (int i = 0; i < n; i++) {
                TripRecorder.Sample s = t.samples.get(i);
                if (s.gps != null && s.gps.validCoords()) {
                    if ((gpsSeen % gpsStep) == 0) keep[i] = true;
                    gpsSeen++;
                }
            }
        }
        sb.append("{\"hasGps\":").append(t.hasGpsTrack());
        if (bgMap != null && bgMap.isValid()) {
            MapProjection.Viewport vp = bgMap.viewport;
            sb.append(",\"bgMap\":{\"img\":\"data:image/jpeg;base64,");
            appendBase64(sb, bgMap.jpegBytes);
            sb.append("\",\"w\":").append(bgMap.widthPx)
              .append(",\"h\":").append(bgMap.heightPx)
              .append(",\"z\":").append(vp.zoom)
              .append(",\"ox\":").append(String.format(Locale.ROOT, "%.4f", vp.originWorldX))
              .append(",\"oy\":").append(String.format(Locale.ROOT, "%.4f", vp.originWorldY))
              .append(",\"zs\":").append(String.format(Locale.ROOT, "%.6f", vp.zoomScale))
              .append('}');
        }
        sb.append(",\"metrics\":[");
        for (int i = 0; i < metrics.size(); i++) {
            if (i > 0) sb.append(',');
            String m = metrics.get(i);
            TripRecorder.ChannelStats cs = t.channels.get(m);
            sb.append("{\"name\":\"").append(escapeJson(m))
              .append("\",\"unit\":\"").append(escapeJson(cs != null ? cs.unit : ""))
              .append("\",\"min\":").append(cs != null ? numJson(cs.min) : "0")
              .append(",\"avg\":").append(cs != null ? numJson(cs.avg()) : "0")
              .append(",\"max\":").append(cs != null ? numJson(cs.max) : "0").append('}');
        }
        sb.append("],\"alerts\":[");
        for (int i = 0; i < t.alertEvents.size(); i++) {
            if (i > 0) sb.append(',');
            TripRecorder.AlertEvent ae = t.alertEvents.get(i);
            sb.append("{\"t\":").append(numJson(ae.elapsedMs / 1000.0))
              .append(",\"s\":\"").append(escapeJson(ae.sensor))
              .append("\",\"m\":\"").append(escapeJson(ae.message))
              .append("\",\"g\":").append(ae.hasGps)
              .append(",\"lat\":").append(ae.hasGps ? coordJson(ae.lat) : "0")
              .append(",\"lon\":").append(ae.hasGps ? coordJson(ae.lon) : "0").append('}');
        }
        sb.append("],\"pts\":[");
        int emitted = 0;
        for (int i = 0; i < n; i++) {
            if (!keep[i]) continue;
            TripRecorder.Sample s = t.samples.get(i);
            if (emitted++ > 0) sb.append(',');
            sb.append("{\"t\":").append(numJson(s.elapsedMs / 1000.0));
            if (s.gps != null && s.gps.validCoords()) {
                sb.append(",\"lat\":").append(coordJson(s.gps.lat))
                  .append(",\"lon\":").append(coordJson(s.gps.lon));
            }
            sb.append(",\"v\":[");
            for (int mi = 0; mi < metrics.size(); mi++) {
                if (mi > 0) sb.append(',');
                Double val = s.numeric(metrics.get(mi));
                sb.append(val == null ? "null" : numJson(val.doubleValue()));
            }
            sb.append("]}");
        }
        sb.append("]}");
    }

    private static final char[] B64_ALPHA =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    /** API-23-compatible Base64 encoder (avoids java.util.Base64 which requires Android API 26+). */
    private static void appendBase64(StringBuilder sb, byte[] data) {
        if (data == null || data.length == 0) return;
        int len = data.length;
        sb.ensureCapacity(sb.length() + ((len + 2) / 3) * 4);
        int i = 0;
        while (i < len) {
            int b0 = data[i++] & 0xFF;
            int b1 = (i < len) ? (data[i++] & 0xFF) : -1;
            int b2 = (i < len) ? (data[i++] & 0xFF) : -1;
            sb.append(B64_ALPHA[b0 >> 2]);
            sb.append(B64_ALPHA[((b0 & 0x03) << 4) | (b1 >= 0 ? (b1 >> 4) : 0)]);
            sb.append(b1 >= 0 ? B64_ALPHA[((b1 & 0x0F) << 2) | (b2 >= 0 ? (b2 >> 6) : 0)] : '=');
            sb.append(b2 >= 0 ? B64_ALPHA[b2 & 0x3F] : '=');
        }
    }

    // =========================================================================
    // 3. Markdown Trip Report (.md)
    // =========================================================================

    static String formatMarkdown(TripRecorder.TripSummary t) {
        StringBuilder md = new StringBuilder(4096);
        md.append("# Diamond Controller — Trip Telemetry Report\n\n");
        md.append("| Field | Value |\n| --- | --- |\n");
        md.append("| App version | ").append(InspectionReport.escapeMd(t.appVersion)).append(" |\n");
        md.append("| Vehicle profile | **").append(InspectionReport.escapeMd(t.profileKey)).append("** |\n");
        if (!t.maskedVin.isEmpty() && !t.profileKey.contains(t.maskedVin)) {
            md.append("| VIN (masked) | ").append(InspectionReport.formatMdCode(t.maskedVin)).append(" |\n");
        }
        if (!t.adapterInfo.isEmpty()) md.append("| Adapter | ").append(InspectionReport.escapeMd(t.adapterInfo)).append(" |\n");
        md.append("| Started | ").append(InspectionReport.escapeMd(t.startedIso)).append(" |\n");
        md.append("| Ended | ").append(InspectionReport.escapeMd(t.endedIso)).append(" |\n");
        md.append("| Stop reason | ").append(InspectionReport.escapeMd(t.stopReason)).append(" |\n");
        md.append("| Distance | ").append(String.format(Locale.ROOT, "%.2f km", t.distanceKm));
        if (!t.distanceSource.isEmpty()) {
            md.append(" · ").append(InspectionReport.escapeMd(t.distanceSource));
        }
        if (t.gpsDistanceKm > 0.01 && t.obdDistanceKm > 0.01) {
            md.append(String.format(Locale.ROOT, " (GPS %.2f km · OBD %.2f km)", t.gpsDistanceKm, t.obdDistanceKm));
        }
        md.append(" |\n");
        md.append("| Duration | ").append(InspectionReport.escapeMd(TripRecorder.formatDuration(t.durationMs)))
          .append(" (").append(InspectionReport.escapeMd(TripRecorder.formatDuration(t.movingTimeMs))).append(" moving · ")
          .append(InspectionReport.escapeMd(TripRecorder.formatDuration(t.idleTimeMs))).append(" idle) |\n");
        md.append("| Speed (Avg / Moving / Max) | ")
          .append(String.format(Locale.ROOT, "%.1f / %.1f / %.0f km/h", t.avgSpeedKmh, t.avgMovingSpeedKmh, t.maxSpeedKmh)).append(" |\n");
        if (t.hasSpeedoOffset) {
            md.append("| Speedometer vs GPS | ").append(String.format(Locale.ROOT, "%+.1f%%", t.speedoOffsetPct)).append(" |\n");
        }
        if (t.hasAltitude) {
            md.append("| Elevation | ").append(String.format(Locale.ROOT, "+%.0f m / -%.0f m (%.0f–%.0f m)",
                    t.elevationGainM, t.elevationLossM, t.minAltitudeM, t.maxAltitudeM)).append(" |\n");
        }
        if (t.estimatedFuelLiters > 0.01) {
            md.append("| Fuel consumption | ").append(String.format(Locale.ROOT, "%.2f L", t.estimatedFuelLiters));
            if (t.avgFuelL100Km > 0.1) md.append(String.format(Locale.ROOT, " (%.1f L/100 km)", t.avgFuelL100Km));
            if (!t.fuelSource.isEmpty()) md.append(" · ").append(InspectionReport.escapeMd(t.fuelSource));
            md.append(" |\n");
        }
        int observedAlerts = Math.max(t.totalObservedAlerts, t.alertEvents.size());
        md.append("| Capture | ").append(t.totalSamples).append(" samples (")
          .append(String.format(Locale.ROOT, "%.2f Hz", t.sampleRateHz)).append(") · ")
          .append(t.gpsFixCount).append(" unique GPS fixes · ").append(observedAlerts).append(" alerts");
        if (observedAlerts > t.alertEvents.size()) {
            md.append(" (").append(t.alertEvents.size()).append(" retained, critical prioritized)");
        }
        if (t.compacted) {
            md.append(" · thinned (").append(t.samples.size()).append(" of ").append(t.totalSamples).append(" stored)");
        } else if (t.truncated) {
            md.append(" · **TRUNCATED** (").append(t.samples.size()).append(" rows recovered)");
        }
        md.append(" |\n");
        String boostNote = t.boostMeasurementNote();
        if (!boostNote.isEmpty()) {
            md.append("| Boost measurement note | ").append(InspectionReport.escapeMd(boostNote)).append(" |\n");
        }
        if (!t.tags.isEmpty()) {
            md.append("| Tags | ").append(InspectionReport.escapeMd(t.tags)).append(" |\n");
        }
        if (!t.notes.isEmpty()) {
            md.append("| Notes | ").append(InspectionReport.escapeMd(t.notes.replace('\n', ' '))).append(" |\n");
        }
        md.append('\n');

        // Driving breakdown
        md.append("## Driving Breakdown\n\n");
        appendMdZoneTable(md, "Speed Zone", SPEED_ZONE_LABELS, t.speedZoneMs);
        appendMdZoneTable(md, "RPM Band", RPM_BAND_LABELS, t.rpmBandMs);

        if (!t.alertEvents.isEmpty()) {
            if (observedAlerts > t.alertEvents.size()) {
                md.append("## Threshold Alert Events (").append(t.alertEvents.size())
                  .append(" retained of ").append(observedAlerts).append(" observed; ")
                  .append(t.criticalAlertCount()).append(" critical)\n\n");
            } else {
                md.append("## Threshold Alert Events\n\n");
            }
            md.append("| Elapsed | Sensor | Reading | Alert |\n| --- | --- | --- | --- |\n");
            for (TripRecorder.AlertEvent ae : t.alertEvents) {
                md.append("| ").append(InspectionReport.escapeMd(TripRecorder.formatDuration(ae.elapsedMs)))
                  .append(" | **").append(InspectionReport.escapeMd(ae.sensor))
                  .append("** | ").append(InspectionReport.escapeMd(ae.value))
                  .append(" | ").append(InspectionReport.escapeMd(ae.message)).append(" |\n");
            }
            md.append('\n');
        }

        md.append("## All Discovered Sensor Readings\n\n");
        md.append("| Channel | Min | Avg | Max | Samples |\n| --- | --- | --- | --- | --- |\n");
        for (TripRecorder.ChannelStats cs : t.channels.values()) {
            if (cs.count == 0) continue;
            md.append("| **").append(InspectionReport.escapeMd(cs.name))
              .append("** | ").append(InspectionReport.escapeMd(cs.formatVal(cs.min)))
              .append(" | ").append(InspectionReport.escapeMd(cs.formatVal(cs.avg())))
              .append(" | ").append(InspectionReport.escapeMd(cs.formatVal(cs.max)))
              .append(" | ").append(cs.count).append(" |\n");
        }
        md.append('\n');
        if (!t.supportedPids.isEmpty()) {
            md.append("**Advertised Mode 01 PIDs:** ").append(InspectionReport.formatMdCode(t.supportedPids)).append("\n\n");
        }
        md.append("---\n_Generated locally by Diamond Controller (offline, VIN masked, read-only)._\n");
        return md.toString();
    }

    private static void appendMdZoneTable(StringBuilder md, String colName, String[] labels, long[] vals) {
        long total = 0L;
        for (long v : vals) total += Math.max(0L, v);
        if (total <= 0L) return;
        md.append("| ").append(colName).append(" | Time | Share |\n| --- | --- | --- |\n");
        for (int i = 0; i < labels.length; i++) {
            double pct = Math.max(0L, vals[i]) * 100.0 / total;
            md.append("| ").append(InspectionReport.escapeMd(labels[i]))
              .append(" | ").append(InspectionReport.escapeMd(TripRecorder.formatDuration(vals[i])))
              .append(" | ").append(String.format(Locale.ROOT, "%.0f%%", pct)).append(" |\n");
        }
        md.append('\n');
    }

    // =========================================================================
    // 4. Merged OBD + GPS CSV (.csv)
    // =========================================================================

    static String formatCsv(TripRecorder.TripSummary t) {
        List<String> cols = TripRecorder.collectValueColumns(t.samples);
        StringBuilder sb = new StringBuilder(Math.max(512, t.samples.size() * 96));
        sb.append("sample,elapsed_s,timestamp,lat,lon,altitude_m,gps_speed_kmh,gps_accuracy_m");
        for (String c : cols) {
            sb.append(',').append(csvCell(c));
        }
        if (t.compacted || t.truncated) {
            sb.append(",sampling");
        }
        sb.append(",alerts\n");
        String samplingTag = t.truncated
                ? ("truncated (" + t.samples.size() + " of " + t.totalSamples + ")")
                : (t.compacted ? ("thinned (" + t.samples.size() + " of " + t.totalSamples + ")") : "");
        for (TripRecorder.Sample s : t.samples) {
            sb.append(s.index).append(',')
              .append(String.format(Locale.ROOT, "%.2f", s.elapsedMs / 1000.0)).append(',')
              .append(csvCell(s.isoTime)).append(',');
            if (s.gps != null && s.gps.validCoords()) {
                sb.append(coordJson(s.gps.lat)).append(',')
                  .append(coordJson(s.gps.lon)).append(',')
                  .append(s.gps.hasAltitude ? numJson(s.gps.altitudeM) : "").append(',')
                  .append(s.gps.hasSpeed ? numJson(s.gps.speedKmh) : "").append(',')
                  .append(s.gps.hasAccuracy ? numJson(s.gps.accuracyM) : "");
            } else {
                sb.append(",,,,");
            }
            for (String c : cols) {
                String v = s.values.get(c);
                sb.append(',').append(csvCell(v == null ? "" : v));
            }
            if (t.compacted || t.truncated) {
                sb.append(',').append(csvCell(samplingTag));
            }
            sb.append(',').append(csvCell(joinAlertList(s.alerts))).append('\n');
        }
        return sb.toString();
    }

    private static String csvCell(String s) {
        if (s == null || s.isEmpty()) return "";
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    // =========================================================================
    // 5. Standard GPX 1.1 Track (.gpx)
    // =========================================================================

    static String formatGpx(TripRecorder.TripSummary t) {
        SimpleDateFormat utcFmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
        utcFmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        StringBuilder g = new StringBuilder(Math.max(1024, t.samples.size() * 140));
        g.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
         .append("<gpx version=\"1.1\" creator=\"Diamond Controller ").append(escapeXml(t.appVersion)).append("\" ")
         .append("xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:dc=\"https://github.com/Pnakotic/diamond-controller\">\n")
         .append("  <metadata>\n")
         .append("    <name>").append(escapeXml("Diamond Trip · " + t.profileKey + " · " + t.startedIso)).append("</name>\n")
         .append("    <desc>").append(escapeXml(t.headline() + " · " + t.stopReason)).append("</desc>\n")
         .append("  </metadata>\n")
         .append("  <trk>\n")
         .append("    <name>").append(escapeXml(t.profileKey + " · " + t.startedIso)).append("</name>\n")
         .append("    <trkseg>\n");
        for (TripRecorder.Sample s : t.samples) {
            if (s.gps == null || !s.gps.validCoords()) continue;
            g.append("      <trkpt lat=\"").append(coordJson(s.gps.lat))
             .append("\" lon=\"").append(coordJson(s.gps.lon)).append("\">\n");
            if (s.gps.hasAltitude) {
                g.append("        <ele>").append(numJson(s.gps.altitudeM)).append("</ele>\n");
            }
            long fixTs = (s.gps.timestampMs > 0L) ? s.gps.timestampMs : s.timestampMs;
            if (fixTs > 0L) {
                g.append("        <time>").append(utcFmt.format(new Date(fixTs))).append("</time>\n");
            }
            Double spd = s.numericFor(TripRecorder.ChannelKey.SPEED);
            Double rpm = s.numericFor(TripRecorder.ChannelKey.RPM);
            Double boost = s.numericFor(TripRecorder.ChannelKey.BOOST);
            Double cool = s.numericFor(TripRecorder.ChannelKey.COOLANT);
            Double dpf1 = s.numericFor(TripRecorder.ChannelKey.CATALYST_B1S1);
            Double dpf2 = s.numericFor(TripRecorder.ChannelKey.CATALYST_B1S2);
            if (spd != null || rpm != null || boost != null || cool != null || dpf1 != null || dpf2 != null) {
                g.append("        <extensions>\n");
                if (spd != null) g.append("          <dc:obd_speed_kmh>").append(numJson(spd)).append("</dc:obd_speed_kmh>\n");
                if (rpm != null) g.append("          <dc:rpm>").append(numJson(rpm)).append("</dc:rpm>\n");
                if (boost != null) g.append("          <dc:boost_kpa>").append(numJson(boost)).append("</dc:boost_kpa>\n");
                if (cool != null) g.append("          <dc:coolant_c>").append(numJson(cool)).append("</dc:coolant_c>\n");
                if (dpf1 != null) g.append("          <dc:dpf_temp_c>").append(numJson(dpf1)).append("</dc:dpf_temp_c>\n");
                if (dpf2 != null) g.append("          <dc:dpf_temp_s2_c>").append(numJson(dpf2)).append("</dc:dpf_temp_s2_c>\n");
                g.append("        </extensions>\n");
            }
            g.append("      </trkpt>\n");
        }
        g.append("    </trkseg>\n  </trk>\n</gpx>\n");
        return g.toString();
    }

    private static String escapeXml(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder clean = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c < 0x20 && c != '\t' && c != '\n' && c != '\r') || c == 0xFFFE || c == 0xFFFF) {
                continue;
            }
            clean.append(c);
        }
        return InspectionReport.escapeHtml(clean.toString());
    }

    private static String escapeJson(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder out = new StringBuilder(s.length() + 12);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                case '<': out.append("\\u003c"); break;
                case '>': out.append("\\u003e"); break;
                case '&': out.append("\\u0026"); break;
                default:
                    if (c < 0x20) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else out.append(c);
            }
        }
        return out.toString();
    }

    private static String numJson(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "0";
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private static String coordJson(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "0";
        return String.format(Locale.ROOT, "%.6f", v);
    }

    private static String joinAlertList(List<String> list) {
        if (list == null || list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(" ; ");
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    // Zero-dependency interactive Canvas Route Heatmap (offline vector by default, embedded offline OSM when provided,
    // or file://-compatible OSM tile overlay) + Synchronized Time-Based Charts (#112) + Fixed-Slot Sample-and-Hold HUD
    private static final String INTERACTIVE_TRIP_JS =
            "(function(){\n"
            + "const pts = TRIP.pts || [], metrics = TRIP.metrics || [], alerts = TRIP.alerts || [];\n"
            + "const bgMap = TRIP.bgMap && TRIP.bgMap.img ? TRIP.bgMap : null;\n"
            + "const CHART_PL = 38, CHART_PR = 8, CHART_PT = 8, CHART_PB = 20;\n"
            + "let activeMetric = 0, selectedIdx = pts.length ? pts.length - 1 : 0, osmMode = false;\n"
            + "let bgImg = null;\n"
            + "if(bgMap){osmMode=true;bgImg=new Image();bgImg.onload=()=>{if(osmMode)renderMap();};bgImg.src=bgMap.img;}\n"
            + "const isFileProto = (typeof window!=='undefined' && window.location && window.location.protocol==='file:');\n"
            + "const tileTemplates = isFileProto\n"
            + "  ? ['https://tile.openstreetmap.de/{z}/{x}/{y}.png','https://a.tile.openstreetmap.fr/osmfr/{z}/{x}/{y}.png']\n"
            + "  : ['https://tile.openstreetmap.org/{z}/{x}/{y}.png','https://tile.openstreetmap.de/{z}/{x}/{y}.png'];\n"
            + "const tileCache = new Map();\n"
            + "let tileFailed = 0;\n"
            + "function fmtDur(s){s=Math.max(0,Math.round(s));const h=Math.floor(s/3600),m=Math.floor((s%3600)/60),r=s%60;return h?`${h}h ${String(m).padStart(2,'0')}m ${String(r).padStart(2,'0')}s`:m?`${m}m ${String(r).padStart(2,'0')}s`:`${r}s`;}\n"
            + "function heatRgb(t){t=Math.max(0,Math.min(1,t));let r,g,b;if(t<0.33){const u=t/0.33;r=31*(1-u)+15*u;g=112*(1-u)+158*u;b=217*(1-u)+107*u;}else if(t<0.67){const u=(t-0.33)/0.34;r=15*(1-u)+235*u;g=158*(1-u)+153*u;b=107*(1-u)+20*u;}else{const u=(t-0.67)/0.33;r=235*(1-u)+209*u;g=153*(1-u)+36*u;b=20*(1-u)+36*u;}return `rgb(${Math.round(r)},${Math.round(g)},${Math.round(b)})`;}\n"
            + "function lon2x(lon,z){return (lon+180)/360*Math.pow(2,z);}\n"
            + "function lat2y(lat,z){const c=Math.max(-85.05112878,Math.min(85.05112878,lat)),rad=c*Math.PI/180;return (1-Math.log(Math.tan(rad)+1/Math.cos(rad))/Math.PI)/2*Math.pow(2,z);}\n"
            + "function nearestLon(lon,ref){let d=lon-ref,w=((d+180)%360+360)%360-180;if(w===-180&&d>0)w=180;return ref+w;}\n"
            + "function nearestIdxByTime(targetT){\n"
            + "  if(!pts.length) return 0;\n"
            + "  let best=0, bestDiff=Math.abs((pts[0].t||0)-targetT);\n"
            + "  for(let i=1;i<pts.length;i++){const d=Math.abs((pts[i].t||0)-targetT);if(d<bestDiff){bestDiff=d;best=i;}}\n"
            + "  return best;\n"
            + "}\n"
            + "const scrub=document.getElementById('scrubRange'), scrubTime=document.getElementById('scrubTime'), scrubMeta=document.getElementById('scrubMeta'), hud=document.getElementById('hudGrid');\n"
            + "if(scrub && pts.length){scrub.max=String(pts.length-1);scrub.value=String(selectedIdx);scrub.addEventListener('input',()=>{selectedIdx=Number(scrub.value);renderAll();});}\n"
            + "const pills=document.getElementById('metricPills');\n"
            + "if(pills){metrics.forEach((m,idx)=>{const b=document.createElement('button');b.type='button';b.className='pill'+(idx===0?' active':'');b.textContent=m.name;b.onclick=()=>{activeMetric=idx;[...pills.children].forEach((c,j)=>c.classList.toggle('active',j===idx));renderAll();};pills.appendChild(b);});}\n"
            + "const tileBtn=document.getElementById('tileToggle'), osmAttr=document.getElementById('osmAttr'), osmNote=document.getElementById('osmNote');\n"
            + "function updateOsmUi(){\n"
            + "  if(tileBtn){\n"
            + "    tileBtn.textContent=osmMode?(bgMap?'OSM Road Map: On (Embedded Offline)':'OSM Road Map: On (External Tiles)'):'OSM Road Map: Off (Offline Vector)';\n"
            + "  }\n"
            + "  if(osmAttr) osmAttr.style.display=osmMode?'inline':'none';\n"
            + "  if(osmNote){\n"
            + "    if(!osmMode){osmNote.textContent=bgMap?'Offline vector map selected (toggle On to show embedded OSM road map).':'Offline vector map by default (zero external requests). Enabling OSM Road Map fetches route-area OpenStreetMap tiles.';}\n"
            + "    else if(bgMap){osmNote.textContent='Embedded OpenStreetMap road background (works 100% offline with zero browser tile requests).';}\n"
            + "    else if(tileFailed>0){osmNote.textContent='Some external road tiles could not load (offline or blocked by network) — vector route remains visible.';}\n"
            + "    else{osmNote.textContent='Showing live OpenStreetMap road tiles.';}\n"
            + "  }\n"
            + "}\n"
            + "if(tileBtn){tileBtn.onclick=()=>{osmMode=!osmMode;if(osmMode){for(const [k,e] of [...tileCache.entries()]){if(e && e.failed)tileCache.delete(k);}tileFailed=0;}updateOsmUi();renderMap();};}\n"
            + "updateOsmUi();\n"
            + "// Build fixed-slot HUD cards ONCE so box count and page height NEVER jump while scrubbing timelines\n"
            + "const hudCards=[];\n"
            + "if(hud){metrics.forEach(m=>{const d=document.createElement('div');d.className='hud-item';const hk=document.createElement('div');hk.className='hk';hk.textContent=m.name;const hv=document.createElement('div');hv.className='hv';hv.textContent='—';d.appendChild(hk);d.appendChild(hv);hud.appendChild(d);hudCards.push({el:d,hv,m});});}\n"
            + "// Precompute sample-and-hold values for slow-tier sensors so every box stays populated smoothly\n"
            + "const heldVals=new Array(pts.length);\n"
            + "if(pts.length && metrics.length){\n"
            + "  const lastV=new Array(metrics.length).fill(null), lastT=new Array(metrics.length).fill(0);\n"
            + "  for(let i=0;i<pts.length;i++){\n"
            + "    const p=pts[i], t=p.t||0, row=new Array(metrics.length);\n"
            + "    for(let mi=0;mi<metrics.length;mi++){\n"
            + "      const v=p.v[mi];\n"
            + "      if(v!=null){lastV[mi]=v;lastT[mi]=t;row[mi]={v,fresh:true,ageS:0};}\n"
            + "      else if(lastV[mi]!=null){row[mi]={v:lastV[mi],fresh:false,ageS:Math.max(0,Math.round(t-lastT[mi]))};}\n"
            + "      else{row[mi]={v:null,fresh:false,ageS:-1};}\n"
            + "    }\n"
            + "    heldVals[i]=row;\n"
            + "  }\n"
            + "}\n"
            + "const mapCanvas=document.getElementById('routeMap');\n"
            + "let mapProject=null;\n"
            + "function loadTile(key,z,wx,ty){\n"
            + "  let entry=tileCache.get(key);\n"
            + "  if(entry) return entry;\n"
            + "  entry={img:new Image(),idx:0,ok:false,failed:false};\n"
            + "  const tryLoad=()=>{\n"
            + "    if(entry.idx>=tileTemplates.length){entry.failed=true;tileFailed++;updateOsmUi();return;}\n"
            + "    const url=tileTemplates[entry.idx].replace('{z}',String(z)).replace('{x}',String(wx)).replace('{y}',String(ty));\n"
            + "    const im=new Image();\n"
            + "    im.referrerPolicy='no-referrer-when-downgrade';\n"
            + "    im.onload=()=>{if(im.naturalWidth>0){entry.img=im;entry.ok=true;if(osmMode)renderMap();}else{entry.idx++;tryLoad();}};\n"
            + "    im.onerror=()=>{entry.idx++;tryLoad();};\n"
            + "    im.src=url;\n"
            + "  };\n"
            + "  tileCache.set(key,entry);\n"
            + "  tryLoad();\n"
            + "  return entry;\n"
            + "}\n"
            + "function renderMap(){\n"
            + "  if(!mapCanvas || !TRIP.hasGps) return;\n"
            + "  const gpsPts=pts.map((p,i)=>({p,i})).filter(o=>typeof o.p.lat==='number');\n"
            + "  if(gpsPts.length<2) return;\n"
            + "  const dpr=window.devicePixelRatio||1, W=mapCanvas.clientWidth||800, H=mapCanvas.clientHeight||420;\n"
            + "  mapCanvas.width=Math.round(W*dpr); mapCanvas.height=Math.round(H*dpr);\n"
            + "  const ctx=mapCanvas.getContext('2d'); ctx.scale(dpr,dpr);\n"
            + "  ctx.fillStyle='#eef4f6'; ctx.fillRect(0,0,W,H);\n"
            + "  let minLat=90,maxLat=-90,prevLon=gpsPts[0].p.lon,minLon=prevLon,maxLon=prevLon;\n"
            + "  gpsPts.forEach(({p},idx)=>{if(p.lat<minLat)minLat=p.lat;if(p.lat>maxLat)maxLat=p.lat;const ul=idx===0?prevLon:nearestLon(p.lon,prevLon);prevLon=ul;if(ul<minLon)minLon=ul;if(ul>maxLon)maxLon=ul;});\n"
            + "  const centerLon=(minLon+maxLon)/2;\n"
            + "  const pad=34; let zoom=4;\n"
            + "  for(let z=17;z>=4;z--){const dx=Math.abs(lon2x(maxLon,z)-lon2x(minLon,z))*256, dy=Math.abs(lat2y(minLat,z)-lat2y(maxLat,z))*256; if(dx<=W-pad*2 && dy<=H-pad*2){zoom=z;break;}}\n"
            + "  const cx=(lon2x(minLon,zoom)+lon2x(maxLon,zoom))/2, cy=(lat2y(minLat,zoom)+lat2y(maxLat,zoom))/2;\n"
            + "  const proj=(lat,lon)=>({x:W/2+(lon2x(nearestLon(lon,centerLon),zoom)-cx)*256, y:H/2+(lat2y(lat,zoom)-cy)*256});\n"
            + "  mapProject=proj;\n"
            + "  ctx.strokeStyle='#dce6ea'; ctx.lineWidth=1;\n"
            + "  for(let gx=W/4;gx<W;gx+=W/4){ctx.beginPath();ctx.moveTo(gx,0);ctx.lineTo(gx,H);ctx.stroke();}\n"
            + "  for(let gy=H/4;gy<H;gy+=H/4){ctx.beginPath();ctx.moveTo(0,gy);ctx.lineTo(W,gy);ctx.stroke();}\n"
            + "  if(osmMode){\n"
            + "    if(bgMap && bgImg){\n"
            + "      if(bgImg.complete && bgImg.naturalWidth>0){\n"
            + "        const scaleF=Math.pow(2,zoom-bgMap.z);\n"
            + "        const bx=W/2+((bgMap.ox/256)*scaleF-cx)*256, by=H/2+((bgMap.oy/256)*scaleF-cy)*256;\n"
            + "        const bw=(bgMap.w/(bgMap.zs||1))*scaleF, bh=(bgMap.h/(bgMap.zs||1))*scaleF;\n"
            + "        ctx.drawImage(bgImg,bx,by,bw,bh);\n"
            + "      }\n"
            + "    } else {\n"
            + "      const x0=Math.floor(cx-W/512-1), x1=Math.ceil(cx+W/512+1), y0=Math.floor(cy-H/512-1), y1=Math.ceil(cy+H/512+1), maxT=Math.pow(2,zoom);\n"
            + "      for(let tx=x0;tx<=x1;tx++){for(let ty=y0;ty<=y1;ty++){\n"
            + "        if(ty<0||ty>=maxT) continue; const wx=((tx%maxT)+maxT)%maxT, key=`${zoom}/${wx}/${ty}`;\n"
            + "        const dx=W/2+(tx-cx)*256, dy=H/2+(ty-cy)*256;\n"
            + "        const entry=loadTile(key,zoom,wx,ty);\n"
            + "        if(entry.ok && entry.img.complete && entry.img.naturalWidth>0){ctx.globalAlpha=0.78;ctx.drawImage(entry.img,dx,dy,256,256);ctx.globalAlpha=1;}\n"
            + "      }}\n"
            + "    }\n"
            + "  }\n"
            + "  const m=metrics[activeMetric]||{name:'Speed',unit:'km/h',min:0,max:100};\n"
            + "  const span=Math.max(1e-6,(m.max-m.min));\n"
            + "  const legMin=document.getElementById('legMin'), legMax=document.getElementById('legMax');\n"
            + "  if(legMin) legMin.textContent=`${m.min.toFixed(1)} ${m.unit}`;\n"
            + "  if(legMax) legMax.textContent=`${m.max.toFixed(1)} ${m.unit}`;\n"
            + "  ctx.lineCap='round'; ctx.lineJoin='round';\n"
            + "  let peak=null;\n"
            + "  const v0=gpsPts[0].p.v[activeMetric];\n"
            + "  if(v0!=null) peak={val:v0,pt:proj(gpsPts[0].p.lat,gpsPts[0].p.lon)};\n"
            + "  for(let k=1;k<gpsPts.length;k++){\n"
            + "    const a=proj(gpsPts[k-1].p.lat,gpsPts[k-1].p.lon), b=proj(gpsPts[k].p.lat,gpsPts[k].p.lon);\n"
            + "    const val=gpsPts[k].p.v[activeMetric];\n"
            + "    if(val!=null && (!peak || val>peak.val)) peak={val,pt:b};\n"
            + "    ctx.strokeStyle='rgba(255,255,255,0.65)'; ctx.lineWidth=7; ctx.beginPath(); ctx.moveTo(a.x,a.y); ctx.lineTo(b.x,b.y); ctx.stroke();\n"
            + "    ctx.strokeStyle=(val==null)?'#8fa3ae':heatRgb((val-m.min)/span); ctx.lineWidth=4.5; ctx.beginPath(); ctx.moveTo(a.x,a.y); ctx.lineTo(b.x,b.y); ctx.stroke();\n"
            + "  }\n"
            + "  alerts.forEach(al=>{if(!al.g)return;const q=proj(al.lat,al.lon);ctx.fillStyle='#c92a2a';ctx.beginPath();ctx.moveTo(q.x,q.y-7);ctx.lineTo(q.x+6,q.y+5);ctx.lineTo(q.x-6,q.y+5);ctx.closePath();ctx.fill();});\n"
            + "  if(peak){ctx.fillStyle='#92400e';ctx.beginPath();ctx.moveTo(peak.pt.x,peak.pt.y-7);ctx.lineTo(peak.pt.x+6,peak.pt.y);ctx.lineTo(peak.pt.x,peak.pt.y+7);ctx.lineTo(peak.pt.x-6,peak.pt.y);ctx.closePath();ctx.fill();}\n"
            + "  const pA=proj(gpsPts[0].p.lat,gpsPts[0].p.lon), pB=proj(gpsPts[gpsPts.length-1].p.lat,gpsPts[gpsPts.length-1].p.lon);\n"
            + "  [[pA,'#0a6e4c','A'],[pB,'#b91c1c','B']].forEach(([q,col,txt])=>{ctx.fillStyle=col;ctx.beginPath();ctx.arc(q.x,q.y,10,0,Math.PI*2);ctx.fill();ctx.fillStyle='#fff';ctx.font='bold 11px system-ui';ctx.textAlign='center';ctx.textBaseline='middle';ctx.fillText(txt,q.x,q.y);});\n"
            + "  const cur=pts[selectedIdx];\n"
            + "  if(cur && typeof cur.lat==='number'){const q=proj(cur.lat,cur.lon);ctx.fillStyle='#0b3b3c';ctx.strokeStyle='#fff';ctx.lineWidth=3;ctx.beginPath();ctx.arc(q.x,q.y,8,0,Math.PI*2);ctx.fill();ctx.stroke();}\n"
            + "}\n"
            + "if(mapCanvas){mapCanvas.addEventListener('click',ev=>{if(!mapProject||!pts.length)return;const r=mapCanvas.getBoundingClientRect(), mx=ev.clientX-r.left, my=ev.clientY-r.top;let best=selectedIdx,bd=1e9;pts.forEach((p,i)=>{if(typeof p.lat!=='number')return;const q=mapProject(p.lat,p.lon),d=(q.x-mx)**2+(q.y-my)**2;if(d<bd){bd=d;best=i;}});selectedIdx=best;if(scrub)scrub.value=String(best);renderAll();});}\n"
            + "const chartsGrid=document.getElementById('chartsGrid');\n"
            + "const chartColors=['#0b6e66','#2563eb','#d97706','#dc2626','#059669','#7c3aed','#0284c7','#ea580c'];\n"
            + "const chartCanvases=[];\n"
            + "if(chartsGrid){metrics.slice(0,8).forEach((m,mi)=>{\n"
            + "  const card=document.createElement('div'); card.className='chart-card';\n"
            + "  const hd=document.createElement('div'); hd.className='chart-head';\n"
            + "  const st=document.createElement('strong'); st.textContent=m.name;\n"
            + "  const sp=document.createElement('span'); sp.textContent=`Min ${m.min.toFixed(1)} · Avg ${m.avg.toFixed(1)} · Max ${m.max.toFixed(1)} ${m.unit}`;\n"
            + "  hd.appendChild(st); hd.appendChild(sp); card.appendChild(hd);\n"
            + "  const cv=document.createElement('canvas'); cv.className='chart'; card.appendChild(cv);\n"
            + "  cv.addEventListener('mousemove',ev=>{if(!pts.length)return;const r=cv.getBoundingClientRect(),pw=Math.max(1,r.width-CHART_PL-CHART_PR),frac=Math.max(0,Math.min(1,(ev.clientX-r.left-CHART_PL)/pw)),maxT=Math.max(1,pts[pts.length-1].t||1);selectedIdx=nearestIdxByTime(frac*maxT);if(scrub)scrub.value=String(selectedIdx);renderAll();});\n"
            + "  chartsGrid.appendChild(card); chartCanvases.push({cv,mi,m,col:chartColors[mi%chartColors.length]});\n"
            + "});}\n"
            + "function renderCharts(){\n"
            + "  if(!pts.length) return;\n"
            + "  const maxT=Math.max(1,pts[pts.length-1].t||1);\n"
            + "  chartCanvases.forEach(({cv,mi,m,col})=>{\n"
            + "    const dpr=window.devicePixelRatio||1, W=cv.clientWidth||320, H=cv.clientHeight||140;\n"
            + "    cv.width=Math.round(W*dpr); cv.height=Math.round(H*dpr);\n"
            + "    const ctx=cv.getContext('2d'); ctx.scale(dpr,dpr);\n"
            + "    ctx.fillStyle='#ffffff'; ctx.fillRect(0,0,W,H);\n"
            + "    const pl=CHART_PL, pr=CHART_PR, pt=CHART_PT, pb=CHART_PB, pw=W-pl-pr, ph=H-pt-pb;\n"
            + "    let mn=m.min, mx=m.max; if(Math.abs(mx-mn)<1e-4){mn-=1;mx+=1;}\n"
            + "    ctx.strokeStyle='#e8f0f3'; ctx.fillStyle='#5b727e'; ctx.font='10px system-ui';\n"
            + "    [0,0.5,1].forEach(f=>{const y=pt+ph*(1-f);ctx.beginPath();ctx.moveTo(pl,y);ctx.lineTo(pl+pw,y);ctx.stroke();ctx.fillText((mn+(mx-mn)*f).toFixed(Math.abs(mx)>=100?0:1),2,y+3);});\n"
            + "    ctx.strokeStyle=col; ctx.lineWidth=1.8; ctx.beginPath(); let started=false;\n"
            + "    pts.forEach(p=>{const v=p.v[mi];if(v==null)return;const x=pl+(p.t/maxT)*pw, y=pt+ph*(1-(v-mn)/(mx-mn));if(!started){ctx.moveTo(x,y);started=true;}else ctx.lineTo(x,y);});\n"
            + "    ctx.stroke();\n"
            + "    const cur=pts[selectedIdx]; if(cur){const cx=pl+(cur.t/maxT)*pw;ctx.strokeStyle='rgba(11,59,60,0.45)';ctx.lineWidth=1;ctx.beginPath();ctx.moveTo(cx,pt);ctx.lineTo(cx,pt+ph);ctx.stroke();if(cur.v[mi]!=null){const cy=pt+ph*(1-(cur.v[mi]-mn)/(mx-mn));ctx.fillStyle=col;ctx.beginPath();ctx.arc(cx,cy,3.5,0,Math.PI*2);ctx.fill();}}\n"
            + "  });\n"
            + "}\n"
            + "function renderHud(){\n"
            + "  const cur=pts[selectedIdx]; if(!cur) return;\n"
            + "  if(scrubTime) scrubTime.textContent=fmtDur(cur.t);\n"
            + "  if(scrubMeta) scrubMeta.textContent=(typeof cur.lat==='number'?`${cur.lat.toFixed(5)}, ${cur.lon.toFixed(5)}`:'OBD sample') + ` · #${selectedIdx+1}/${pts.length}`;\n"
            + "  const row=heldVals[selectedIdx]; if(!row) return;\n"
            + "  for(let mi=0;mi<hudCards.length;mi++){\n"
            + "    const c=hudCards[mi], cell=row[mi];\n"
            + "    if(!cell || cell.v==null){c.hv.textContent='—';c.el.classList.add('held');c.el.title='Not sampled yet at this timestamp';}\n"
            + "    else{c.hv.textContent=`${cell.v.toFixed(Math.abs(cell.v)>=100?0:1)} ${c.m.unit}`;c.el.classList.toggle('held',!cell.fresh);c.el.title=cell.fresh?'Measured at this sample':`Held from ${cell.ageS}s earlier (slow-tier sensor)`;}\n"
            + "  }\n"
            + "}\n"
            + "function renderAll(){renderMap();renderCharts();renderHud();}\n"
            + "window.addEventListener('resize',renderAll);\n"
            + "renderAll();\n"
            + "})();";
}
