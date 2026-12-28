package app.asx.adaptercheck;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Pure-JVM process-scoped holder for stopped diagnostic view models (live CSV log + peaks,
 * last telemetry frame, health scan report, readiness report, Mode 09, battery test,
 * adapter profile, inspection report, readiness assistant) so theme switching / Activity
 * recreation preserves unsaved logs and reports without leaking any Android Context (#37).
 */
final class RetainedDiagnostics {
    static final String PENDING_CSV_FILE = "pending_live_export.csv";
    static final String PENDING_UNAPPLIED_CUF_FILE = "pending_unapplied_custom.cuf";
    static final String PENDING_HTML_FILE = "pending_inspection_report.html";
    static final String PENDING_PDF_FILE = "pending_inspection_report.pdf";
    static final String PENDING_MD_FILE = "pending_inspection_report.md";
    static final String PENDING_GPX_FILE = "pending_trip_track.gpx";

    static final class Snapshot {
        final long token;
        final MultiEcuScan.Report health;
        final ObdReadiness.Report readiness;
        final VehicleCheck.TelemetryFrame telemetry;
        final LiveSessionLog liveLog;
        final ObdVehicleInfo.Report vehicleInfo;
        final BatteryTest.Report battery;
        final AdapterProfiler.Report adapterProfile;
        final InspectionReport.Report inspection;
        final ReadinessAssistant.Report readinessAssist;
        final TripRecorder.TripSummary tripSummary;

        Snapshot(long token, MultiEcuScan.Report health, ObdReadiness.Report readiness,
                 VehicleCheck.TelemetryFrame telemetry, LiveSessionLog liveLog,
                 ObdVehicleInfo.Report vehicleInfo, BatteryTest.Report battery,
                 AdapterProfiler.Report adapterProfile, InspectionReport.Report inspection,
                 ReadinessAssistant.Report readinessAssist, TripRecorder.TripSummary tripSummary) {
            this.token = token;
            this.health = health;
            this.readiness = readiness;
            this.telemetry = telemetry;
            this.liveLog = liveLog;
            this.vehicleInfo = vehicleInfo;
            this.battery = battery;
            this.adapterProfile = adapterProfile;
            this.inspection = inspection;
            this.readinessAssist = readinessAssist;
            this.tripSummary = tripSummary;
        }
    }

    private static final RetainedDiagnostics SHARED = new RetainedDiagnostics();

    static RetainedDiagnostics shared() { return SHARED; }

    private long nextToken = 1L;
    private Snapshot current;

    synchronized long save(MultiEcuScan.Report health, ObdReadiness.Report readiness,
                           VehicleCheck.TelemetryFrame telemetry, LiveSessionLog liveLog) {
        return save(health, readiness, telemetry, liveLog, null, null, null, null, null, null);
    }

    synchronized long save(MultiEcuScan.Report health, ObdReadiness.Report readiness,
                           VehicleCheck.TelemetryFrame telemetry, LiveSessionLog liveLog,
                           ObdVehicleInfo.Report vehicleInfo, BatteryTest.Report battery) {
        return save(health, readiness, telemetry, liveLog, vehicleInfo, battery, null, null, null, null);
    }

    synchronized long save(MultiEcuScan.Report health, ObdReadiness.Report readiness,
                           VehicleCheck.TelemetryFrame telemetry, LiveSessionLog liveLog,
                           ObdVehicleInfo.Report vehicleInfo, BatteryTest.Report battery,
                           AdapterProfiler.Report adapterProfile, InspectionReport.Report inspection,
                           ReadinessAssistant.Report readinessAssist) {
        return save(health, readiness, telemetry, liveLog, vehicleInfo, battery,
                adapterProfile, inspection, readinessAssist, null);
    }

    synchronized long save(MultiEcuScan.Report health, ObdReadiness.Report readiness,
                           VehicleCheck.TelemetryFrame telemetry, LiveSessionLog liveLog,
                           ObdVehicleInfo.Report vehicleInfo, BatteryTest.Report battery,
                           AdapterProfiler.Report adapterProfile, InspectionReport.Report inspection,
                           ReadinessAssistant.Report readinessAssist, TripRecorder.TripSummary tripSummary) {
        if (health == null && readiness == null && telemetry == null && liveLog == null
                && vehicleInfo == null && battery == null && adapterProfile == null
                && inspection == null && readinessAssist == null && tripSummary == null) {
            current = null;
            return 0L;
        }
        long token = nextToken++;
        current = new Snapshot(token, health, readiness, telemetry, liveLog, vehicleInfo, battery,
                adapterProfile, inspection, readinessAssist, tripSummary);
        return token;
    }

    synchronized Snapshot restore(long token) {
        if (token <= 0L || current == null || current.token != token) return null;
        return current;
    }

    synchronized void clear() {
        current = null;
    }

    static boolean writePendingCsv(File cacheDir, byte[] csvBytes) {
        return writeCacheFile(cacheDir, PENDING_CSV_FILE, csvBytes);
    }

    static byte[] readPendingCsv(File cacheDir) {
        return readCacheFile(cacheDir, PENDING_CSV_FILE, 8 * 1024 * 1024);
    }

    static void clearPendingCsv(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_CSV_FILE);
    }

    static boolean writePendingUnappliedCuf(File cacheDir, byte[] cufBytes) {
        return writeCacheFile(cacheDir, PENDING_UNAPPLIED_CUF_FILE, cufBytes);
    }

    static byte[] readPendingUnappliedCuf(File cacheDir) {
        return readCacheFile(cacheDir, PENDING_UNAPPLIED_CUF_FILE, 1024 * 1024);
    }

    static void clearPendingUnappliedCuf(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_UNAPPLIED_CUF_FILE);
    }

    static boolean writePendingHtml(File cacheDir, byte[] htmlBytes) {
        return writeCacheFile(cacheDir, PENDING_HTML_FILE, htmlBytes);
    }

    static byte[] readPendingHtml(File cacheDir) {
        return readCacheFile(cacheDir, PENDING_HTML_FILE, 8 * 1024 * 1024);
    }

    static void clearPendingHtml(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_HTML_FILE);
    }

    static boolean writePendingPdf(File cacheDir, byte[] pdfBytes) {
        return writeCacheFile(cacheDir, PENDING_PDF_FILE, pdfBytes);
    }

    static byte[] readPendingPdf(File cacheDir) {
        return readCacheFile(cacheDir, PENDING_PDF_FILE, 8 * 1024 * 1024);
    }

    static void clearPendingPdf(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_PDF_FILE);
    }

    static boolean writePendingMarkdown(File cacheDir, byte[] mdBytes) {
        return writeCacheFile(cacheDir, PENDING_MD_FILE, mdBytes);
    }

    static byte[] readPendingMarkdown(File cacheDir) {
        return readCacheFile(cacheDir, PENDING_MD_FILE, 4 * 1024 * 1024);
    }

    static void clearPendingMarkdown(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_MD_FILE);
    }

    static boolean writePendingGpx(File cacheDir, byte[] gpxBytes) {
        return writeCacheFile(cacheDir, PENDING_GPX_FILE, gpxBytes);
    }

    static byte[] readPendingGpx(File cacheDir) {
        return readCacheFile(cacheDir, PENDING_GPX_FILE, 8 * 1024 * 1024);
    }

    static void clearPendingGpx(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_GPX_FILE);
    }

    private static boolean writeCacheFile(File cacheDir, String name, byte[] bytes) {
        if (cacheDir == null) return false;
        File out = new File(cacheDir, name);
        if (out.exists()) out.delete();
        if (bytes == null || bytes.length == 0) return false;
        try {
            if (!cacheDir.exists() && !cacheDir.mkdirs()) return false;
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(bytes);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            if (out.exists()) out.delete();
            return false;
        }
    }

    private static byte[] readCacheFile(File cacheDir, String name, int maxBytes) {
        if (cacheDir == null) return null;
        File f = new File(cacheDir, name);
        if (!f.isFile() || f.length() == 0 || f.length() > maxBytes) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void clearCacheFile(File cacheDir, String name) {
        if (cacheDir == null) return;
        File f = new File(cacheDir, name);
        if (f.exists()) f.delete();
    }
}
