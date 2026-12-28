package app.asx.adaptercheck;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Pure-JVM process-scoped holder for stopped diagnostic view models (live CSV log + peaks,
 * last telemetry frame, health scan report, readiness report) so theme switching / Activity
 * recreation preserves unsaved logs and peaks without leaking any Android Context (#37).
 */
final class RetainedDiagnostics {
    static final String PENDING_CSV_FILE = "pending_live_export.csv";
    static final String PENDING_UNAPPLIED_CUF_FILE = "pending_unapplied_custom.cuf";

    static final class Snapshot {
        final long token;
        final MultiEcuScan.Report health;
        final ObdReadiness.Report readiness;
        final VehicleCheck.TelemetryFrame telemetry;
        final LiveSessionLog liveLog;
        final ObdVehicleInfo.Report vehicleInfo;
        final BatteryTest.Report battery;

        Snapshot(long token, MultiEcuScan.Report health, ObdReadiness.Report readiness,
                 VehicleCheck.TelemetryFrame telemetry, LiveSessionLog liveLog,
                 ObdVehicleInfo.Report vehicleInfo, BatteryTest.Report battery) {
            this.token = token;
            this.health = health;
            this.readiness = readiness;
            this.telemetry = telemetry;
            this.liveLog = liveLog;
            this.vehicleInfo = vehicleInfo;
            this.battery = battery;
        }
    }

    private static final RetainedDiagnostics SHARED = new RetainedDiagnostics();

    static RetainedDiagnostics shared() { return SHARED; }

    private long nextToken = 1L;
    private Snapshot current;

    synchronized long save(MultiEcuScan.Report health, ObdReadiness.Report readiness,
                           VehicleCheck.TelemetryFrame telemetry, LiveSessionLog liveLog) {
        return save(health, readiness, telemetry, liveLog, null, null);
    }

    synchronized long save(MultiEcuScan.Report health, ObdReadiness.Report readiness,
                           VehicleCheck.TelemetryFrame telemetry, LiveSessionLog liveLog,
                           ObdVehicleInfo.Report vehicleInfo, BatteryTest.Report battery) {
        if (health == null && readiness == null && telemetry == null && liveLog == null
                && vehicleInfo == null && battery == null) {
            current = null;
            return 0L;
        }
        long token = nextToken++;
        current = new Snapshot(token, health, readiness, telemetry, liveLog, vehicleInfo, battery);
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
        if (cacheDir == null || csvBytes == null || csvBytes.length == 0) return false;
        try {
            if (!cacheDir.exists() && !cacheDir.mkdirs()) return false;
            File out = new File(cacheDir, PENDING_CSV_FILE);
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(csvBytes);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    static byte[] readPendingCsv(File cacheDir) {
        if (cacheDir == null) return null;
        File f = new File(cacheDir, PENDING_CSV_FILE);
        if (!f.isFile() || f.length() == 0 || f.length() > 8 * 1024 * 1024) return null;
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

    static void clearPendingCsv(File cacheDir) {
        if (cacheDir == null) return;
        File f = new File(cacheDir, PENDING_CSV_FILE);
        if (f.exists()) f.delete();
    }

    static boolean writePendingUnappliedCuf(File cacheDir, byte[] cufBytes) {
        if (cacheDir == null || cufBytes == null || cufBytes.length == 0) return false;
        try {
            if (!cacheDir.exists() && !cacheDir.mkdirs()) return false;
            File out = new File(cacheDir, PENDING_UNAPPLIED_CUF_FILE);
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(cufBytes);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    static byte[] readPendingUnappliedCuf(File cacheDir) {
        if (cacheDir == null) return null;
        File f = new File(cacheDir, PENDING_UNAPPLIED_CUF_FILE);
        if (!f.isFile() || f.length() == 0 || f.length() > 1024 * 1024) return null;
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

    static void clearPendingUnappliedCuf(File cacheDir) {
        if (cacheDir == null) return;
        File f = new File(cacheDir, PENDING_UNAPPLIED_CUF_FILE);
        if (f.exists()) f.delete();
    }
}
