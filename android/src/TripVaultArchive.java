package app.asx.adaptercheck;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Pure-JVM portable Trip Vault backup & restore archive (.zip) using standard java.util.zip.
 *
 * Security & integrity hardening (#154, #155, #163):
 * - Rejects zip-slip path traversal (any entry containing "..", "/", "\\", ":", or leading dot).
 * - Enforces identical limits on export and import: MAX_ENTRIES (500 trips, manifest counted
 *   separately), MAX_ENTRY_BYTES (16 MiB per trip), and MAX_TOTAL_BYTES (64 MiB uncompressed total),
 *   and explicitly reports incomplete exports or imports instead of silently omitting trips (#154).
 * - Streams archives directly to/from files without buffering whole ZIPs in heap (#163).
 * - Deduplicates only against complete local trips; when restoring a verified complete copy over a
 *   damaged/truncated local copy with the same tripId, preserves the damaged file as .damaged (#155).
 */
final class TripVaultArchive {
    static final int MAX_ENTRIES = 500;
    static final int MAX_NON_TRIP_ENTRIES = 32;
    static final long MAX_ENTRY_BYTES = 16L * 1024L * 1024L;
    static final long MAX_TOTAL_BYTES = 64L * 1024L * 1024L;
    static final String MANIFEST_NAME = "manifest.txt";

    static final class ExportResult {
        final int exportedCount;
        final int skippedExcessCount;
        final int skippedOversizeCount;
        final int skippedDamagedCount;
        final long totalUncompressedBytes;
        final boolean incomplete;
        final String summary;

        ExportResult(int exportedCount, int skippedExcessCount, int skippedOversizeCount,
                     int skippedDamagedCount, long totalUncompressedBytes, String summary) {
            this.exportedCount = exportedCount;
            this.skippedExcessCount = skippedExcessCount;
            this.skippedOversizeCount = skippedOversizeCount;
            this.skippedDamagedCount = skippedDamagedCount;
            this.totalUncompressedBytes = totalUncompressedBytes;
            this.incomplete = skippedExcessCount > 0 || skippedOversizeCount > 0 || skippedDamagedCount > 0;
            this.summary = summary == null ? "" : summary;
        }
    }

    static final class ImportResult {
        final int importedCount;
        final int recoveredDamagedCount;
        final int skippedDuplicates;
        final int rejectedInvalid;
        final boolean incomplete;
        final String summary;

        ImportResult(int importedCount, int skippedDuplicates, int rejectedInvalid, String summary) {
            this(importedCount, 0, skippedDuplicates, rejectedInvalid, false, summary);
        }

        ImportResult(int importedCount, int recoveredDamagedCount, int skippedDuplicates,
                     int rejectedInvalid, boolean incomplete, String summary) {
            this.importedCount = importedCount;
            this.recoveredDamagedCount = recoveredDamagedCount;
            this.skippedDuplicates = skippedDuplicates;
            this.rejectedInvalid = rejectedInvalid;
            this.incomplete = incomplete;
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
     * Streams all eligible .dctrip files in tripsDir directly to destZip (atomic .tmp -> rename)
     * without buffering the compressed archive in memory (#163). Enforces matching import limits (#154).
     */
    static ExportResult exportZipToFile(File tripsDir, File destZip) throws IOException {
        if (tripsDir == null || destZip == null) {
            return new ExportResult(0, 0, 0, 0, 0L, "Invalid trip directory or destination.");
        }
        File parent = destZip.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create backup staging directory.");
        }
        File tmp = new File(parent != null ? parent : tripsDir,
                "." + destZip.getName() + "." + System.nanoTime() + ".tmp");
        ExportResult res;
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                res = exportZipToStream(tripsDir, fos);
                fos.flush();
            }
            if (res.exportedCount == 0) {
                if (tmp.exists()) tmp.delete();
                if (destZip.exists()) destZip.delete();
                return res;
            }
            if (destZip.exists()) destZip.delete();
            if (!tmp.renameTo(destZip)) {
                if (tmp.exists()) tmp.delete();
                throw new IOException("Failed to finalize backup archive.");
            }
            return res;
        } catch (IOException | RuntimeException e) {
            if (tmp.exists()) tmp.delete();
            throw e;
        }
    }

    /**
     * Packages eligible .dctrip files into an in-memory byte array (convenience helper for small vaults/tests).
     * Returns null if no trips were exported.
     */
    static byte[] exportZip(File tripsDir) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
        ExportResult res = exportZipToStream(tripsDir, baos);
        return res.exportedCount == 0 ? null : baos.toByteArray();
    }

    static ExportResult exportZipToStream(File tripsDir, OutputStream out) throws IOException {
        List<TripRecorder.SavedTripEntry> entries = TripRecorder.listSaved(tripsDir);
        if (entries.isEmpty()) {
            return new ExportResult(0, 0, 0, 0, 0L, "No saved trips in Trip Vault.");
        }

        int written = 0;
        int skippedExcess = 0;
        int skippedOversize = 0;
        int skippedDamaged = 0;
        long totalUncompressed = 0L;
        StringBuilder manifest = new StringBuilder();
        manifest.append("Diamond Controller v").append(InspectionReport.APP_VERSION).append(" — Trip Vault Backup\n");
        manifest.append("Format: #DCTRIP-3 archive\n");
        StringBuilder manifestBody = new StringBuilder();

        byte[] buf = new byte[8192];
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            for (TripRecorder.SavedTripEntry e : entries) {
                if (e.file == null || !e.file.isFile()) continue;
                if (e.truncated || !e.complete) {
                    skippedDamaged++;
                    continue;
                }
                String name = sanitizeFlatFileName(e.fileName);
                if (name == null) continue;
                long size = e.file.length();
                if (size <= 0L || size > MAX_ENTRY_BYTES) {
                    skippedOversize++;
                    continue;
                }
                if (written >= MAX_ENTRIES || (totalUncompressed + size) > MAX_TOTAL_BYTES) {
                    skippedExcess++;
                    continue;
                }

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
                totalUncompressed += size;
                manifestBody.append(name).append('\t').append(e.startedIso).append('\t')
                        .append(e.profileKey).append('\t').append(e.headline).append('\n');
            }
            if (written > 0) {
                manifest.append("Trips: ").append(written).append('\n');
                if (skippedExcess > 0 || skippedOversize > 0 || skippedDamaged > 0) {
                    manifest.append("Omitted: excess=").append(skippedExcess)
                            .append(", oversize=").append(skippedOversize)
                            .append(", partial=").append(skippedDamaged).append('\n');
                }
                manifest.append('\n').append(manifestBody);
                ZipEntry mf = new ZipEntry(MANIFEST_NAME);
                zos.putNextEntry(mf);
                zos.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }

        StringBuilder sum = new StringBuilder();
        sum.append("Packaged ").append(written).append(written == 1 ? " trip" : " trips");
        if (skippedExcess > 0) {
            sum.append(" · ").append(skippedExcess).append(" omitted (archive limit: ")
               .append(MAX_ENTRIES).append(" trips / ").append(MAX_TOTAL_BYTES / (1024L * 1024L)).append(" MiB)");
        }
        if (skippedOversize > 0) {
            sum.append(" · ").append(skippedOversize).append(" skipped (>16 MiB)");
        }
        if (skippedDamaged > 0) {
            sum.append(" · ").append(skippedDamaged).append(" partial/truncated omitted");
        }
        return new ExportResult(written, skippedExcess, skippedOversize, skippedDamaged,
                totalUncompressed, sum.toString());
    }

    /**
     * Safely validates and imports .dctrip files from a ZIP archive stream into tripsDir.
     * Manifest entries are counted separately from the 500-trip limit (#154), and damaged/truncated
     * local copies never block recovery of a verified complete backup (#155).
     */
    static ImportResult importZip(InputStream zipIn, File tripsDir) throws IOException {
        if (zipIn == null || tripsDir == null) {
            return new ImportResult(0, 0, 0, 1, false, "Invalid archive or trip directory.");
        }
        if (!tripsDir.exists() && !tripsDir.mkdirs()) {
            return new ImportResult(0, 0, 0, 1, false, "Could not create trip vault directory.");
        }

        // Index ONLY complete local trips for deduplication; track damaged local files separately (#155).
        Set<String> existingCompleteTripIds = new HashSet<>();
        Map<String, List<File>> damagedByTripId = new HashMap<>();
        for (TripRecorder.SavedTripEntry existing : TripRecorder.listSaved(tripsDir)) {
            TripRecorder.TripSummary s = TripRecorder.loadSummaryOnly(existing.file);
            if (s == null || s.tripId.isEmpty()) continue;
            if (!s.truncated) {
                existingCompleteTripIds.add(s.tripId);
            } else {
                List<File> list = damagedByTripId.get(s.tripId);
                if (list == null) {
                    list = new ArrayList<>();
                    damagedByTripId.put(s.tripId, list);
                }
                list.add(existing.file);
            }
        }

        int imported = 0;
        int recoveredDamaged = 0;
        int duplicates = 0;
        int rejected = 0;
        int tripEntriesSeen = 0;
        int nonTripEntriesSeen = 0;
        boolean incomplete = false;
        long totalBytes = 0L;
        byte[] buf = new byte[8192];

        try (ZipInputStream zis = new ZipInputStream(zipIn)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    nonTripEntriesSeen++;
                    zis.closeEntry();
                    if (nonTripEntriesSeen > MAX_NON_TRIP_ENTRIES) {
                        incomplete = true;
                        break;
                    }
                    continue;
                }
                String rawName = entry.getName();
                if (MANIFEST_NAME.equals(rawName)) {
                    nonTripEntriesSeen++;
                    drainBounded(zis, buf, 1024 * 1024);
                    zis.closeEntry();
                    if (nonTripEntriesSeen > MAX_NON_TRIP_ENTRIES) {
                        incomplete = true;
                        break;
                    }
                    continue;
                }

                String safeName = sanitizeFlatFileName(rawName);
                if (safeName == null || !safeName.endsWith(TripRecorder.FILE_EXT)) {
                    nonTripEntriesSeen++;
                    rejected++;
                    zis.closeEntry();
                    if (nonTripEntriesSeen > MAX_NON_TRIP_ENTRIES) {
                        incomplete = true;
                        break;
                    }
                    continue;
                }

                tripEntriesSeen++;
                if (tripEntriesSeen > MAX_ENTRIES) {
                    incomplete = true;
                    rejected++;
                    zis.closeEntry();
                    continue;
                }

                File tmp = new File(tripsDir, ".import-" + System.nanoTime() + "-" + tripEntriesSeen + ".tmp");
                boolean okCopy = true;
                boolean hitTotalLimit = false;
                long entryBytes = 0L;
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    int n;
                    while ((n = zis.read(buf)) != -1) {
                        entryBytes += n;
                        if (entryBytes > MAX_ENTRY_BYTES) {
                            okCopy = false;
                            break;
                        }
                        if (totalBytes + entryBytes > MAX_TOTAL_BYTES) {
                            okCopy = false;
                            hitTotalLimit = true;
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
                    if (hitTotalLimit) {
                        incomplete = true;
                    }
                    continue;
                }
                totalBytes += entryBytes;

                // Validate using streaming summary loader (no Sample heap bloat, #156).
                TripRecorder.TripSummary parsed = TripRecorder.loadSummaryOnly(tmp);
                if (parsed == null || parsed.truncated || parsed.startedIso.isEmpty()) {
                    tmp.delete();
                    rejected++;
                    continue;
                }

                if (!parsed.tripId.isEmpty() && existingCompleteTripIds.contains(parsed.tripId)) {
                    tmp.delete();
                    duplicates++;
                    continue;
                }

                // If a damaged/truncated local copy exists for this tripId, quarantine it as .damaged
                // so it is preserved separately while the verified complete copy takes its place (#155).
                List<File> damagedList = parsed.tripId.isEmpty() ? null : damagedByTripId.remove(parsed.tripId);
                if (damagedList != null && !damagedList.isEmpty()) {
                    for (File dmg : damagedList) {
                        preserveDamagedFile(tripsDir, dmg);
                    }
                    recoveredDamaged++;
                }

                File dest = uniqueFile(tripsDir, safeName);
                if (dest == null || !tmp.renameTo(dest)) {
                    tmp.delete();
                    rejected++;
                    continue;
                }
                if (!parsed.tripId.isEmpty()) {
                    existingCompleteTripIds.add(parsed.tripId);
                }
                imported++;
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT,
                "Imported %d %s · %d duplicate%s skipped · %d rejected",
                imported, imported == 1 ? "trip" : "trips",
                duplicates, duplicates == 1 ? "" : "s",
                rejected));
        if (recoveredDamaged > 0) {
            sb.append(" · ").append(recoveredDamaged).append(" damaged local copy preserved as .damaged");
        }
        if (incomplete) {
            sb.append(" · INCOMPLETE (archive exceeded import limits)");
        }
        return new ImportResult(imported, recoveredDamaged, duplicates, rejected, incomplete, sb.toString());
    }

    private static void preserveDamagedFile(File dir, File damaged) {
        if (damaged == null || !damaged.isFile()) return;
        String base = damaged.getName() + ".damaged";
        File target = new File(dir, base);
        for (int n = 2; target.exists() && n <= 999; n++) {
            target = new File(dir, damaged.getName() + "." + n + ".damaged");
        }
        damaged.renameTo(target);
    }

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
