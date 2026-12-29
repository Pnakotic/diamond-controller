package app.asx.adaptercheck;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Pure-JVM portable Trip Vault backup & restore archive (.zip) using standard java.util.zip.
 *
 * Security & integrity hardening:
 * - Rejects zip-slip path traversal (any entry containing "..", "/", "\\", ":", or leading dot).
 * - Enforces strict entry count (500), per-entry uncompressed size (16 MB), and total size (64 MB) caps.
 * - Validates every imported .dctrip file via TripRecorder.loadFromFile (rejecting corrupt/truncated files).
 * - Deduplicates against existing saved trips by tripId and publishes imported files atomically.
 */
final class TripVaultArchive {
    static final int MAX_ENTRIES = 500;
    static final long MAX_ENTRY_BYTES = 16L * 1024L * 1024L;
    static final long MAX_TOTAL_BYTES = 64L * 1024L * 1024L;
    static final String MANIFEST_NAME = "manifest.txt";

    static final class ImportResult {
        final int importedCount;
        final int skippedDuplicates;
        final int rejectedInvalid;
        final String summary;

        ImportResult(int importedCount, int skippedDuplicates, int rejectedInvalid, String summary) {
            this.importedCount = importedCount;
            this.skippedDuplicates = skippedDuplicates;
            this.rejectedInvalid = rejectedInvalid;
            this.summary = summary == null ? "" : summary;
        }
    }

    private TripVaultArchive() {}

    static String suggestedZipName(String timestamp) {
        String digits = timestamp == null ? "" : timestamp.replaceAll("[^0-9]", "");
        if (digits.length() > 14) digits = digits.substring(0, 14);
        if (digits.isEmpty()) digits = "backup";
        return "Diamond_Trip_Vault_" + digits + ".zip";
    }

    /**
     * Packages all saved .dctrip files in tripsDir into a flat, portable ZIP archive with a manifest.
     * Returns null if there are no saved trips to export.
     */
    static byte[] exportZip(File tripsDir) throws IOException {
        List<TripRecorder.SavedTripEntry> entries = TripRecorder.listSaved(tripsDir);
        if (entries.isEmpty()) return null;

        ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
        int written = 0;
        StringBuilder manifest = new StringBuilder();
        manifest.append("Diamond Controller v").append(InspectionReport.APP_VERSION).append(" — Trip Vault Backup\n");
        manifest.append("Format: #DCTRIP-3 archive\n");
        manifest.append("Trips: ").append(entries.size()).append("\n\n");

        byte[] buf = new byte[8192];
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (TripRecorder.SavedTripEntry e : entries) {
                if (e.file == null || !e.file.isFile()) continue;
                String name = sanitizeFlatFileName(e.fileName);
                if (name == null) continue;
                ZipEntry ze = new ZipEntry(name);
                ze.setTime(e.lastModified > 0L ? e.lastModified : System.currentTimeMillis());
                zos.putNextEntry(ze);
                try (FileInputStream fis = new FileInputStream(e.file)) {
                    int n;
                    while ((n = fis.read(buf)) != -1) {
                        zos.write(buf, 0, n);
                    }
                }
                zos.closeEntry();
                written++;
                manifest.append(name).append('\t').append(e.startedIso).append('\t')
                        .append(e.profileKey).append('\t').append(e.headline).append('\n');
            }
            if (written == 0) return null;

            ZipEntry mf = new ZipEntry(MANIFEST_NAME);
            zos.putNextEntry(mf);
            zos.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    /**
     * Safely validates and imports .dctrip files from a ZIP archive stream into tripsDir.
     */
    static ImportResult importZip(InputStream zipIn, File tripsDir) throws IOException {
        if (zipIn == null || tripsDir == null) {
            return new ImportResult(0, 0, 1, "Invalid archive or trip directory.");
        }
        if (!tripsDir.exists() && !tripsDir.mkdirs()) {
            return new ImportResult(0, 0, 1, "Could not create trip vault directory.");
        }

        // Collect existing tripIds for deduplication.
        Set<String> existingTripIds = new HashSet<>();
        for (TripRecorder.SavedTripEntry existing : TripRecorder.listSaved(tripsDir)) {
            TripRecorder.TripSummary s = TripRecorder.loadFromFile(existing.file);
            if (s != null && !s.tripId.isEmpty()) {
                existingTripIds.add(s.tripId);
            }
        }

        int imported = 0;
        int duplicates = 0;
        int rejected = 0;
        int entryCount = 0;
        long totalBytes = 0L;
        byte[] buf = new byte[8192];

        try (ZipInputStream zis = new ZipInputStream(zipIn)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ENTRIES) {
                    rejected++;
                    break;
                }
                if (entry.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                String rawName = entry.getName();
                if (MANIFEST_NAME.equals(rawName)) {
                    drainBounded(zis, buf, 1024 * 1024);
                    zis.closeEntry();
                    continue;
                }
                String safeName = sanitizeFlatFileName(rawName);
                if (safeName == null || !safeName.endsWith(TripRecorder.FILE_EXT)) {
                    rejected++;
                    zis.closeEntry();
                    continue;
                }

                File tmp = new File(tripsDir, ".import-" + System.nanoTime() + "-" + entryCount + ".tmp");
                boolean okCopy = true;
                long entryBytes = 0L;
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    int n;
                    while ((n = zis.read(buf)) != -1) {
                        entryBytes += n;
                        totalBytes += n;
                        if (entryBytes > MAX_ENTRY_BYTES || totalBytes > MAX_TOTAL_BYTES) {
                            okCopy = false;
                            break;
                        }
                        fos.write(buf, 0, n);
                    }
                    fos.flush();
                } catch (IOException e) {
                    okCopy = false;
                } finally {
                    zis.closeEntry();
                }

                if (!okCopy || entryBytes == 0L) {
                    if (tmp.exists()) tmp.delete();
                    rejected++;
                    if (totalBytes > MAX_TOTAL_BYTES) break;
                    continue;
                }

                TripRecorder.TripSummary parsed = TripRecorder.loadFromFile(tmp);
                if (parsed == null || parsed.truncated || parsed.startedIso.isEmpty()) {
                    tmp.delete();
                    rejected++;
                    continue;
                }

                if (!parsed.tripId.isEmpty() && existingTripIds.contains(parsed.tripId)) {
                    tmp.delete();
                    duplicates++;
                    continue;
                }

                File dest = uniqueFile(tripsDir, safeName);
                if (dest == null || !tmp.renameTo(dest)) {
                    tmp.delete();
                    rejected++;
                    continue;
                }
                if (!parsed.tripId.isEmpty()) {
                    existingTripIds.add(parsed.tripId);
                }
                imported++;
            }
        }

        String summary = String.format(Locale.ROOT,
                "Imported %d %s · %d duplicate%s skipped · %d rejected",
                imported, imported == 1 ? "trip" : "trips",
                duplicates, duplicates == 1 ? "" : "s",
                rejected);
        return new ImportResult(imported, duplicates, rejected, summary);
    }

    /**
     * Ensures entry name is strictly a flat filename with no directory separators, traversal, or drive prefixes.
     */
    static String sanitizeFlatFileName(String name) {
        if (name == null) return null;
        String trimmed = name.trim();
        if (trimmed.isEmpty() || trimmed.length() > 128) return null;
        if (trimmed.startsWith(".") || trimmed.contains("..")
                || trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains(":")) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x20 || c == 0x7F) return null;
        }
        return trimmed;
    }

    private static File uniqueFile(File dir, String fileName) {
        File first = new File(dir, fileName);
        if (!first.exists()) return first;
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        for (int n = 2; n <= 999; n++) {
            File cand = new File(dir, base + "-" + n + ext);
            if (!cand.exists()) return cand;
        }
        return null;
    }

    private static void drainBounded(InputStream in, byte[] buf, int maxBytes) throws IOException {
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) break;
        }
    }
}
