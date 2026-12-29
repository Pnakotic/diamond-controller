package app.asx.adaptercheck;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure-JVM process-scoped holder for stopped diagnostic view models (live CSV log + peaks,
 * last telemetry frame, health scan report, readiness report, Mode 09, battery test,
 * adapter profile, inspection report, readiness assistant, trip summary) so theme switching /
 * Activity recreation preserves unsaved logs and reports without leaking any Android Context (#37).
 *
 * Pending export cache files are published atomically (.tmp -> rename) with an explicit
 * length + request-binding header so truncated or mismatched cache files are never accepted (#114).
 */
final class RetainedDiagnostics {
    static final String PENDING_CSV_FILE = "pending_live_export.csv";
    static final String PENDING_UNAPPLIED_CUF_FILE = "pending_unapplied_custom.cuf";
    static final String PENDING_HTML_FILE = "pending_inspection_report.html";
    static final String PENDING_PDF_FILE = "pending_inspection_report.pdf";
    static final String PENDING_MD_FILE = "pending_inspection_report.md";
    static final String PENDING_GPX_FILE = "pending_trip_track.gpx";
    static final String PENDING_TXT_FILE = "pending_diag_export.txt";
    static final String PENDING_TRENDS_MD_FILE = "pending_trip_trends.md";
    static final String PENDING_ZIP_FILE = "pending_vault_backup.zip";
    static final String PENDING_TRIP_BUNDLE_ZIP_FILE = "pending_trip_bundle.zip";
    private static final String CACHE_MAGIC = "DC_CACHE_V1:";
    // #244: Process-scoped monotonic sequence so staged ZIP filenames never collide across Activity recreation.
    private static final AtomicLong ZIP_OP_SEQ = new AtomicLong();
    // #245: Track actively streaming staged ZIP filenames so stale-cache cleanup never deletes an in-flight stream.
    private static final Set<String> ACTIVE_STREAMING_ZIPS = new HashSet<>();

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
        final EnhancedEngineScan.Report enhancedEngine;
        final EtacsLiveData.Report etacsLive;

        Snapshot(long token, MultiEcuScan.Report health, ObdReadiness.Report readiness,
                 VehicleCheck.TelemetryFrame telemetry, LiveSessionLog liveLog,
                 ObdVehicleInfo.Report vehicleInfo, BatteryTest.Report battery,
                 AdapterProfiler.Report adapterProfile, InspectionReport.Report inspection,
                 ReadinessAssistant.Report readinessAssist, TripRecorder.TripSummary tripSummary,
                 EnhancedEngineScan.Report enhancedEngine, EtacsLiveData.Report etacsLive) {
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
            this.enhancedEngine = enhancedEngine;
            this.etacsLive = etacsLive;
        }
    }

    static final class PendingPdfExport {
        final long exportId;
        final String tripId;
        final String fileName;
        final byte[] pdfBytes;
        final boolean inProgress;
        final boolean ready;
        final boolean cancelled;

        PendingPdfExport(long exportId, String tripId, String fileName, byte[] pdfBytes,
                         boolean inProgress, boolean ready, boolean cancelled) {
            this.exportId = exportId;
            this.tripId = tripId == null ? "" : tripId;
            this.fileName = fileName == null ? "" : fileName;
            this.pdfBytes = pdfBytes;
            this.inProgress = inProgress;
            this.ready = ready;
            this.cancelled = cancelled;
        }
    }

    enum AsyncExportKind {
        HTML,
        BUNDLE_ZIP
    }

    /** Retained async HTML / Bundle ZIP export surviving rotation/backgrounding (#249, #259). */
    static final class PendingTripExport {
        final long exportId;
        final AsyncExportKind kind;
        final String tripId;
        final String fileName;
        final byte[] payloadBytes;
        final File stagedFile;
        final String readyStatus;
        final boolean inProgress;
        final boolean ready;
        final boolean cancelled;

        PendingTripExport(long exportId, AsyncExportKind kind, String tripId, String fileName,
                          byte[] payloadBytes, File stagedFile, String readyStatus,
                          boolean inProgress, boolean ready, boolean cancelled) {
            this.exportId = exportId;
            this.kind = kind;
            this.tripId = tripId == null ? "" : tripId;
            this.fileName = fileName == null ? "" : fileName;
            this.payloadBytes = payloadBytes;
            this.stagedFile = stagedFile;
            this.readyStatus = readyStatus == null ? "" : readyStatus;
            this.inProgress = inProgress;
            this.ready = ready;
            this.cancelled = cancelled;
        }
    }

    private static final RetainedDiagnostics SHARED = new RetainedDiagnostics();

    static RetainedDiagnostics shared() { return SHARED; }

    private long nextToken = 1L;
    private long nextPdfExportId = 1L;
    private long nextTripExportId = 1L;
    private Snapshot current;
    private TripRecorder.TripSummary unsavedTripRecovery;
    private PendingPdfExport pendingPdfExport;
    private PendingTripExport pendingTripExport;

    synchronized void setUnsavedTripRecovery(TripRecorder.TripSummary summary) {
        this.unsavedTripRecovery = (summary != null && summary.totalSamples > 0) ? summary : null;
    }

    synchronized TripRecorder.TripSummary unsavedTripRecovery() {
        return unsavedTripRecovery;
    }

    synchronized boolean hasUnsavedTripRecovery() {
        return unsavedTripRecovery != null;
    }

    synchronized void clearUnsavedTripRecovery() {
        unsavedTripRecovery = null;
    }

    /** Begins tracking an async trip PDF export independently of UI scan tokens (#147, #259). */
    synchronized long beginPendingPdfExport(String tripId, String fileName) {
        cancelPendingTripExportLocked(0L);
        long id = nextPdfExportId++;
        pendingPdfExport = new PendingPdfExport(id, tripId, fileName, null, true, false, false);
        return id;
    }

    /** Publishes generated PDF bytes for an active export if it has not been superseded or cancelled (#147). */
    synchronized boolean completePendingPdfExport(long exportId, byte[] pdfBytes) {
        if (pendingPdfExport == null || pendingPdfExport.exportId != exportId || pendingPdfExport.cancelled) {
            return false;
        }
        if (pdfBytes == null || pdfBytes.length == 0) {
            pendingPdfExport = null;
            return false;
        }
        pendingPdfExport = new PendingPdfExport(
                exportId, pendingPdfExport.tripId, pendingPdfExport.fileName,
                pdfBytes, false, true, false);
        return true;
    }

    /** Consumes a completed pending PDF export exactly once so the save picker resumes cleanly (#147). */
    synchronized PendingPdfExport consumeReadyPendingPdfExport() {
        if (pendingPdfExport == null || !pendingPdfExport.ready || pendingPdfExport.cancelled
                || pendingPdfExport.pdfBytes == null || pendingPdfExport.pdfBytes.length == 0) {
            return null;
        }
        PendingPdfExport ready = pendingPdfExport;
        pendingPdfExport = null;
        return ready;
    }

    synchronized PendingPdfExport peekPendingPdfExport() {
        return pendingPdfExport;
    }

    synchronized void cancelPendingPdfExport(long exportId) {
        if (pendingPdfExport == null) return;
        if (exportId <= 0L || pendingPdfExport.exportId == exportId) {
            pendingPdfExport = null;
        }
    }

    /** Begins tracking an async HTML or Bundle ZIP trip export across rotation/backgrounding (#249, #259). */
    synchronized long beginPendingTripExport(AsyncExportKind kind, String tripId, String fileName, File stagedFile) {
        pendingPdfExport = null;
        cancelPendingTripExportLocked(0L);
        long id = nextTripExportId++;
        pendingTripExport = new PendingTripExport(id, kind, tripId, fileName, null, stagedFile, "", true, false, false);
        return id;
    }

    synchronized boolean completePendingTripHtml(long exportId, byte[] htmlBytes, String readyStatus) {
        if (pendingTripExport == null || pendingTripExport.exportId != exportId
                || pendingTripExport.kind != AsyncExportKind.HTML || pendingTripExport.cancelled) {
            return false;
        }
        if (htmlBytes == null || htmlBytes.length == 0) {
            pendingTripExport = null;
            return false;
        }
        pendingTripExport = new PendingTripExport(
                exportId, AsyncExportKind.HTML, pendingTripExport.tripId, pendingTripExport.fileName,
                htmlBytes, null, readyStatus, false, true, false);
        return true;
    }

    synchronized boolean completePendingTripBundle(long exportId, File stagedFile, String readyStatus) {
        if (pendingTripExport == null || pendingTripExport.exportId != exportId
                || pendingTripExport.kind != AsyncExportKind.BUNDLE_ZIP || pendingTripExport.cancelled) {
            return false;
        }
        if (stagedFile == null || !stagedFile.isFile() || stagedFile.length() == 0L) {
            pendingTripExport = null;
            return false;
        }
        pendingTripExport = new PendingTripExport(
                exportId, AsyncExportKind.BUNDLE_ZIP, pendingTripExport.tripId, pendingTripExport.fileName,
                null, stagedFile, readyStatus, false, true, false);
        return true;
    }

    synchronized PendingTripExport consumeReadyPendingTripExport() {
        if (pendingTripExport == null || !pendingTripExport.ready || pendingTripExport.cancelled) {
            return null;
        }
        if (pendingTripExport.kind == AsyncExportKind.HTML
                && (pendingTripExport.payloadBytes == null || pendingTripExport.payloadBytes.length == 0)) {
            pendingTripExport = null;
            return null;
        }
        if (pendingTripExport.kind == AsyncExportKind.BUNDLE_ZIP
                && (pendingTripExport.stagedFile == null || !pendingTripExport.stagedFile.isFile())) {
            pendingTripExport = null;
            return null;
        }
        PendingTripExport ready = pendingTripExport;
        pendingTripExport = null;
        return ready;
    }

    synchronized PendingTripExport peekPendingTripExport() {
        return pendingTripExport;
    }

    synchronized boolean hasActiveAsyncTripExport() {
        return (pendingPdfExport != null && !pendingPdfExport.cancelled)
                || (pendingTripExport != null && !pendingTripExport.cancelled);
    }

    synchronized String activePendingTripExportFileName() {
        if (pendingTripExport != null && !pendingTripExport.cancelled && pendingTripExport.stagedFile != null) {
            return pendingTripExport.stagedFile.getName();
        }
        return null;
    }

    synchronized void cancelPendingTripExport(long exportId) {
        cancelPendingTripExportLocked(exportId);
    }

    private void cancelPendingTripExportLocked(long exportId) {
        if (pendingTripExport == null) return;
        if (exportId <= 0L || pendingTripExport.exportId == exportId) {
            File toDelete = (pendingTripExport.ready && pendingTripExport.stagedFile != null
                    && !isActiveStreamingZip(pendingTripExport.stagedFile))
                    ? pendingTripExport.stagedFile : null;
            pendingTripExport = null;
            if (toDelete != null) {
                deleteFileQuietly(toDelete);
            }
        }
    }

    /** Cancels all pending async trip exports (PDF, HTML, Bundle ZIP) (#249, #259). */
    synchronized void cancelAllPendingTripExports() {
        pendingPdfExport = null;
        cancelPendingTripExportLocked(0L);
    }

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
        return save(health, readiness, telemetry, liveLog, vehicleInfo, battery,
                adapterProfile, inspection, readinessAssist, tripSummary, null, null);
    }

    synchronized long save(MultiEcuScan.Report health, ObdReadiness.Report readiness,
                           VehicleCheck.TelemetryFrame telemetry, LiveSessionLog liveLog,
                           ObdVehicleInfo.Report vehicleInfo, BatteryTest.Report battery,
                           AdapterProfiler.Report adapterProfile, InspectionReport.Report inspection,
                           ReadinessAssistant.Report readinessAssist, TripRecorder.TripSummary tripSummary,
                           EnhancedEngineScan.Report enhancedEngine, EtacsLiveData.Report etacsLive) {
        if (health == null && readiness == null && telemetry == null && liveLog == null
                && vehicleInfo == null && battery == null && adapterProfile == null
                && inspection == null && readinessAssist == null && tripSummary == null
                && enhancedEngine == null && etacsLive == null) {
            current = null;
            return 0L;
        }
        long token = nextToken++;
        current = new Snapshot(token, health, readiness, telemetry, liveLog, vehicleInfo, battery,
                adapterProfile, inspection, readinessAssist, tripSummary, enhancedEngine, etacsLive);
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
        return writePendingCsv(cacheDir, csvBytes, 0);
    }
    static boolean writePendingCsv(File cacheDir, byte[] csvBytes, int reqCode) {
        return writeCacheFile(cacheDir, PENDING_CSV_FILE, csvBytes, reqCode);
    }
    static byte[] readPendingCsv(File cacheDir) {
        return readPendingCsv(cacheDir, 0);
    }
    static byte[] readPendingCsv(File cacheDir, int expectedReqCode) {
        return readCacheFile(cacheDir, PENDING_CSV_FILE, 8 * 1024 * 1024, expectedReqCode);
    }
    static void clearPendingCsv(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_CSV_FILE);
    }

    static boolean writePendingUnappliedCuf(File cacheDir, byte[] cufBytes) {
        return writePendingUnappliedCuf(cacheDir, cufBytes, 0);
    }
    static boolean writePendingUnappliedCuf(File cacheDir, byte[] cufBytes, int reqCode) {
        return writeCacheFile(cacheDir, PENDING_UNAPPLIED_CUF_FILE, cufBytes, reqCode);
    }
    static byte[] readPendingUnappliedCuf(File cacheDir) {
        return readPendingUnappliedCuf(cacheDir, 0);
    }
    static byte[] readPendingUnappliedCuf(File cacheDir, int expectedReqCode) {
        return readCacheFile(cacheDir, PENDING_UNAPPLIED_CUF_FILE, 1024 * 1024, expectedReqCode);
    }
    static void clearPendingUnappliedCuf(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_UNAPPLIED_CUF_FILE);
    }

    static boolean writePendingHtml(File cacheDir, byte[] htmlBytes) {
        return writePendingHtml(cacheDir, htmlBytes, 0);
    }
    static boolean writePendingHtml(File cacheDir, byte[] htmlBytes, int reqCode) {
        return writeCacheFile(cacheDir, PENDING_HTML_FILE, htmlBytes, reqCode);
    }
    static byte[] readPendingHtml(File cacheDir) {
        return readPendingHtml(cacheDir, 0);
    }
    static byte[] readPendingHtml(File cacheDir, int expectedReqCode) {
        return readCacheFile(cacheDir, PENDING_HTML_FILE, 8 * 1024 * 1024, expectedReqCode);
    }
    static void clearPendingHtml(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_HTML_FILE);
    }

    static boolean writePendingPdf(File cacheDir, byte[] pdfBytes) {
        return writePendingPdf(cacheDir, pdfBytes, 0);
    }
    static boolean writePendingPdf(File cacheDir, byte[] pdfBytes, int reqCode) {
        return writeCacheFile(cacheDir, PENDING_PDF_FILE, pdfBytes, reqCode);
    }
    static byte[] readPendingPdf(File cacheDir) {
        return readPendingPdf(cacheDir, 0);
    }
    static byte[] readPendingPdf(File cacheDir, int expectedReqCode) {
        return readCacheFile(cacheDir, PENDING_PDF_FILE, 8 * 1024 * 1024, expectedReqCode);
    }
    static void clearPendingPdf(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_PDF_FILE);
    }

    static boolean writePendingMarkdown(File cacheDir, byte[] mdBytes) {
        return writePendingMarkdown(cacheDir, mdBytes, 0);
    }
    static boolean writePendingMarkdown(File cacheDir, byte[] mdBytes, int reqCode) {
        return writeCacheFile(cacheDir, PENDING_MD_FILE, mdBytes, reqCode);
    }
    static byte[] readPendingMarkdown(File cacheDir) {
        return readPendingMarkdown(cacheDir, 0);
    }
    static byte[] readPendingMarkdown(File cacheDir, int expectedReqCode) {
        return readCacheFile(cacheDir, PENDING_MD_FILE, 4 * 1024 * 1024, expectedReqCode);
    }
    static void clearPendingMarkdown(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_MD_FILE);
    }

    static boolean writePendingGpx(File cacheDir, byte[] gpxBytes) {
        return writePendingGpx(cacheDir, gpxBytes, 0);
    }
    static boolean writePendingGpx(File cacheDir, byte[] gpxBytes, int reqCode) {
        return writeCacheFile(cacheDir, PENDING_GPX_FILE, gpxBytes, reqCode);
    }
    static byte[] readPendingGpx(File cacheDir) {
        return readPendingGpx(cacheDir, 0);
    }
    static byte[] readPendingGpx(File cacheDir, int expectedReqCode) {
        return readCacheFile(cacheDir, PENDING_GPX_FILE, 8 * 1024 * 1024, expectedReqCode);
    }
    static void clearPendingGpx(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_GPX_FILE);
    }

    static boolean writePendingText(File cacheDir, byte[] txtBytes, int reqCode) {
        return writeCacheFile(cacheDir, PENDING_TXT_FILE, txtBytes, reqCode);
    }
    static byte[] readPendingText(File cacheDir, int expectedReqCode) {
        return readCacheFile(cacheDir, PENDING_TXT_FILE, 8 * 1024 * 1024, expectedReqCode);
    }
    static void clearPendingText(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_TXT_FILE);
    }

    static boolean writePendingTrendsMarkdown(File cacheDir, byte[] mdBytes, int reqCode) {
        return writeCacheFile(cacheDir, PENDING_TRENDS_MD_FILE, mdBytes, reqCode);
    }
    static byte[] readPendingTrendsMarkdown(File cacheDir, int expectedReqCode) {
        return readCacheFile(cacheDir, PENDING_TRENDS_MD_FILE, 4 * 1024 * 1024, expectedReqCode);
    }
    static void clearPendingTrendsMarkdown(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_TRENDS_MD_FILE);
    }

    /**
     * Returns the cache file path used to stream trip vault ZIP backups directly to/from disk
     * without buffering the entire archive in memory or on the UI thread (#163).
     */
    static File pendingZipFile(File cacheDir) {
        if (cacheDir == null) return null;
        return new File(cacheDir, PENDING_ZIP_FILE);
    }
    static void clearPendingZip(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_ZIP_FILE);
    }

    /** Allocates a globally unique per-operation staged vault backup ZIP file across Activity recreations (#181, #244). */
    static File createPendingZipFile(File cacheDir) {
        if (cacheDir == null) return null;
        return new File(cacheDir, "pending_vault_backup_" + System.currentTimeMillis()
                + "_" + ZIP_OP_SEQ.incrementAndGet() + ".zip");
    }

    /** Allocates a unique per-operation staged vault backup ZIP file so overlapping exports never clobber (#181). */
    static File createPendingZipFile(File cacheDir, long opToken) {
        if (cacheDir == null) return null;
        return new File(cacheDir, "pending_vault_backup_" + opToken + ".zip");
    }

    /**
     * Returns the cache file path used to stream single-trip report bundles (.zip) directly to/from
     * disk off the UI thread, isolated from the multi-trip vault backup archive.
     */
    static File pendingTripBundleZipFile(File cacheDir) {
        if (cacheDir == null) return null;
        return new File(cacheDir, PENDING_TRIP_BUNDLE_ZIP_FILE);
    }
    static void clearPendingTripBundleZip(File cacheDir) {
        clearCacheFile(cacheDir, PENDING_TRIP_BUNDLE_ZIP_FILE);
    }

    /** Allocates a globally unique per-operation staged trip bundle ZIP file across Activity recreations (#181, #244). */
    static File createPendingTripBundleZipFile(File cacheDir) {
        if (cacheDir == null) return null;
        return new File(cacheDir, "pending_trip_bundle_" + System.currentTimeMillis()
                + "_" + ZIP_OP_SEQ.incrementAndGet() + ".zip");
    }

    /** Allocates a unique per-operation staged trip bundle ZIP file so overlapping exports never clobber (#181). */
    static File createPendingTripBundleZipFile(File cacheDir, long opToken) {
        if (cacheDir == null) return null;
        return new File(cacheDir, "pending_trip_bundle_" + opToken + ".zip");
    }

    /** Registers a staged ZIP currently streaming to SAF so stale-cache cleanup never deletes it (#245). */
    static void retainActiveStreamingZip(File f) {
        if (f == null) return;
        synchronized (ACTIVE_STREAMING_ZIPS) {
            ACTIVE_STREAMING_ZIPS.add(f.getName());
        }
    }

    /** Unregisters a staged ZIP after streaming finishes (before deleting the file) (#245). */
    static void releaseActiveStreamingZip(File f) {
        if (f == null) return;
        synchronized (ACTIVE_STREAMING_ZIPS) {
            ACTIVE_STREAMING_ZIPS.remove(f.getName());
        }
    }

    static boolean isActiveStreamingZip(File f) {
        if (f == null) return false;
        synchronized (ACTIVE_STREAMING_ZIPS) {
            return ACTIVE_STREAMING_ZIPS.contains(f.getName());
        }
    }

    static void deleteFileQuietly(File f) {
        if (f != null && f.isFile()) {
            try { f.delete(); } catch (RuntimeException ignored) {}
        }
    }

    /** Deletes orphaned staged ZIP files in cacheDir while preserving actively owned or streaming files (#181, #245). */
    static void cleanupStalePendingZips(File cacheDir, File keepVault, File keepBundle) {
        if (cacheDir == null || !cacheDir.isDirectory()) return;
        File[] files = cacheDir.listFiles();
        if (files == null) return;
        String keepV = keepVault != null ? keepVault.getName() : null;
        String keepB = keepBundle != null ? keepBundle.getName() : null;
        Set<String> protectedNames;
        synchronized (ACTIVE_STREAMING_ZIPS) {
            protectedNames = new HashSet<>(ACTIVE_STREAMING_ZIPS);
        }
        String retainedBundle = SHARED.activePendingTripExportFileName();
        if (retainedBundle != null) {
            protectedNames.add(retainedBundle);
        }
        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            String n = f.getName();
            if (!n.endsWith(".zip")) continue;
            boolean isStaged = n.equals(PENDING_ZIP_FILE) || n.equals(PENDING_TRIP_BUNDLE_ZIP_FILE)
                    || n.startsWith("pending_vault_backup_") || n.startsWith("pending_trip_bundle_");
            if (!isStaged) continue;
            if (n.equals(keepV) || n.equals(keepB) || protectedNames.contains(n)) continue;
            deleteFileQuietly(f);
        }
    }

    /**
     * Atomically writes a length-framed, request-bound cache entry (.tmp -> rename) so truncated
     * or interrupted writes are never returned as valid exports (#114).
     */
    private static boolean writeCacheFile(File cacheDir, String name, byte[] bytes, int reqCode) {
        if (cacheDir == null) return false;
        File out = new File(cacheDir, name);
        if (out.exists()) out.delete();
        if (bytes == null || bytes.length == 0) return false;
        File tmp = new File(cacheDir, "." + name + "." + System.nanoTime() + ".tmp");
        try {
            if (!cacheDir.exists() && !cacheDir.mkdirs()) return false;
            byte[] header = (CACHE_MAGIC + bytes.length + ":" + reqCode + "\n").getBytes(StandardCharsets.US_ASCII);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(header);
                fos.write(bytes);
                fos.flush();
            }
            if (!tmp.renameTo(out)) {
                tmp.delete();
                return false;
            }
            return true;
        } catch (IOException | RuntimeException e) {
            if (tmp.exists()) tmp.delete();
            if (out.exists()) out.delete();
            return false;
        }
    }

    private static byte[] readCacheFile(File cacheDir, String name, int maxBytes, int expectedReqCode) {
        if (cacheDir == null) return null;
        File f = new File(cacheDir, name);
        if (!f.isFile() || f.length() == 0 || f.length() > maxBytes + 64L) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > maxBytes + 64) return null;
                out.write(buf, 0, n);
            }
            byte[] raw = out.toByteArray();
            int nl = -1;
            int scanLim = Math.min(raw.length, 64);
            for (int i = 0; i < scanLim; i++) {
                if (raw[i] == '\n') { nl = i; break; }
            }
            if (nl <= 0) {
                f.delete();
                return null;
            }
            String hdr = new String(raw, 0, nl, StandardCharsets.US_ASCII);
            if (!hdr.startsWith(CACHE_MAGIC)) {
                f.delete();
                return null;
            }
            String rest = hdr.substring(CACHE_MAGIC.length());
            int colon = rest.indexOf(':');
            if (colon <= 0) {
                f.delete();
                return null;
            }
            int expectedLen = Integer.parseInt(rest.substring(0, colon));
            int storedReq = Integer.parseInt(rest.substring(colon + 1));
            int payloadOffset = nl + 1;
            int payloadLen = raw.length - payloadOffset;
            if (expectedLen <= 0 || payloadLen != expectedLen) {
                // Truncated or corrupted cache entry: reject and delete so caller falls back cleanly (#114).
                f.delete();
                return null;
            }
            if (expectedReqCode > 0 && storedReq > 0 && storedReq != expectedReqCode) {
                return null;
            }
            return Arrays.copyOfRange(raw, payloadOffset, raw.length);
        } catch (IOException | RuntimeException e) {
            f.delete();
            return null;
        }
    }

    private static void clearCacheFile(File cacheDir, String name) {
        if (cacheDir == null) return;
        File f = new File(cacheDir, name);
        if (f.exists()) f.delete();
    }
}
