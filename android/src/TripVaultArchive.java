package app.asx.adaptercheck;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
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
 * Security & integrity hardening (#154, #155, #163, #175, #176, #182, #185, #187, #195):
 * - Rejects zip-slip path traversal (any entry containing "..", "/", "\\", ":", or leading dot).
 * - Enforces a single cumulative uncompressed byte budget across ALL entries (including manifest and
 *   skipped entries) and breaks WITHOUT calling ZipInputStream.closeEntry() on limit violations (#195).
 * - Validates every candidate .dctrip file on export with the exact same streaming parser used on
 *   restore (#175) and orders newest-first with the shared total chronological comparator (#185).
 * - Verifies ZIP trailer completion (EOCD) and reconciles manifest trip counts, filenames, and
 *   export-time omissions (#176), guaranteeing temp-file cleanup on mid-stream EOF (#182).
 * - Checks both quarantine and replacement rename outcomes on damaged-file recovery, rolling back
 *   the original file if publication fails (#187).
 */
final class TripVaultArchive {
    static final int MAX_ENTRIES = 500;
    static final int MAX_NON_TRIP_ENTRIES = 32;
    static final long MAX_ENTRY_BYTES = 16L * 1024L * 1024L;
    static final long MAX_TOTAL_BYTES = 64L * 1024L * 1024L;
    static final long MAX_MANIFEST_BYTES = 1024L * 1024L;
    static final long MAX_TRAILER_SCAN_BYTES = 2L * 1024L * 1024L;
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
        final boolean manifestVerified;
        final int exportOmittedCount;
        final String summary;

        ImportResult(int importedCount, int skippedDuplicates, int rejectedInvalid, String summary) {
            this(importedCount, 0, skippedDuplicates, rejectedInvalid, false, false, 0, summary);
        }

        ImportResult(int importedCount, int recoveredDamagedCount, int skippedDuplicates,
                     int rejectedInvalid, boolean incomplete, String summary) {
            this(importedCount, recoveredDamagedCount, skippedDuplicates, rejectedInvalid, incomplete, false, 0, summary);
        }

        ImportResult(int importedCount, int recoveredDamagedCount, int skippedDuplicates,
                     int rejectedInvalid, boolean incomplete, boolean manifestVerified,
                     int exportOmittedCount, String summary) {
            this.importedCount = importedCount;
            this.recoveredDamagedCount = recoveredDamagedCount;
            this.skippedDuplicates = skippedDuplicates;
            this.rejectedInvalid = rejectedInvalid;
            this.incomplete = incomplete;
            this.manifestVerified = manifestVerified;
            this.exportOmittedCount = Math.max(0, exportOmittedCount);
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

    private static final class ExportCandidate {
        final File file;
        final String safeName;
        final long size;
        final TripRecorder.TripSummary summary;
        ExportCandidate(File file, String safeName, long size, TripRecorder.TripSummary summary) {
            this.file = file;
            this.safeName = safeName;
            this.size = size;
            this.summary = summary;
        }
    }

    static ExportResult exportZipToStream(File tripsDir, OutputStream out) throws IOException {
        if (tripsDir == null || !tripsDir.isDirectory()) {
            return new ExportResult(0, 0, 0, 0, 0L, "No saved trips in Trip Vault.");
        }
        File[] rawFiles = tripsDir.listFiles();
        if (rawFiles == null || rawFiles.length == 0) {
            return new ExportResult(0, 0, 0, 0, 0L, "No saved trips in Trip Vault.");
        }

        int skippedOversize = 0;
        int skippedDamaged = 0;
        List<ExportCandidate> valid = new ArrayList<>();
        // #175: Enumerate candidate .dctrip files directly (independently of listSaved) and validate
        // with the exact same streaming loadSummaryOnly() parser used during importZip().
        for (File f : rawFiles) {
            if (f == null || !f.isFile()) continue;
            String rawName = f.getName();
            if (rawName.startsWith(".") || !rawName.endsWith(TripRecorder.FILE_EXT)) continue;
            String safeName = sanitizeFlatFileName(rawName);
            if (safeName == null) continue;
            long size = f.length();
            if (size <= 0L) {
                skippedDamaged++;
                continue;
            }
            if (size > MAX_ENTRY_BYTES) {
                skippedOversize++;
                continue;
            }
            TripRecorder.TripSummary parsed = TripRecorder.loadSummaryOnly(f);
            if (parsed == null || parsed.truncated || parsed.startedIso.isEmpty()) {
                skippedDamaged++;
                continue;
            }
            valid.add(new ExportCandidate(f, safeName, size, parsed));
        }

        if (valid.isEmpty() && skippedDamaged == 0 && skippedOversize == 0) {
            return new ExportResult(0, 0, 0, 0, 0L, "No saved trips in Trip Vault.");
        }

        // #185: Order newest-first with the exact same total chronological comparator as Vault & Trends.
        Collections.sort(valid, new Comparator<ExportCandidate>() {
            @Override public int compare(ExportCandidate a, ExportCandidate b) {
                return TripRecorder.compareTripTimestamp(
                        b.summary.startedIso, b.safeName, a.summary.startedIso, a.safeName);
            }
        });

        int written = 0;
        int skippedExcess = 0;
        long totalUncompressed = 0L;
        StringBuilder manifest = new StringBuilder();
        manifest.append("Diamond Controller v").append(InspectionReport.APP_VERSION).append(" — Trip Vault Backup\n");
        manifest.append("Format: #DCTRIP-3 archive\n");
        StringBuilder manifestBody = new StringBuilder();
        // #241: Reserve exact manifest byte budget so totalUncompressed + manifestBytes <= MAX_TOTAL_BYTES on import.
        String maxHeader = manifest.toString()
                + "Trips: " + Math.min(MAX_ENTRIES, valid.size()) + "\n"
                + "Omitted: excess=" + valid.size()
                + ", oversize=" + skippedOversize
                + ", partial=" + skippedDamaged + "\n\n";
        long reservedHeaderBytes = maxHeader.getBytes(StandardCharsets.UTF_8).length + 32L;
        long manifestBodyBytes = 0L;

        byte[] buf = new byte[8192];
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            for (ExportCandidate c : valid) {
                String manifestLine = c.safeName + '\t' + c.summary.startedIso + '\t'
                        + c.summary.profileKey + '\t' + c.summary.headline() + '\n';
                long lineBytes = manifestLine.getBytes(StandardCharsets.UTF_8).length;
                long projectedManifestBytes = reservedHeaderBytes + manifestBodyBytes + lineBytes;
                if (written >= MAX_ENTRIES
                        || projectedManifestBytes > MAX_MANIFEST_BYTES
                        || (totalUncompressed + c.size + projectedManifestBytes) > MAX_TOTAL_BYTES) {
                    skippedExcess++;
                    continue;
                }

                ZipEntry ze = new ZipEntry(c.safeName);
                long lm = c.file.lastModified();
                ze.setTime(lm > 0L ? lm : System.currentTimeMillis());
                zos.putNextEntry(ze);
                try (FileInputStream fis = new FileInputStream(c.file)) {
                    int n;
                    while ((n = fis.read(buf)) != -1) {
                        zos.write(buf, 0, n);
                    }
                }
                zos.closeEntry();
                written++;
                totalUncompressed += c.size;
                manifestBody.append(manifestLine);
                manifestBodyBytes += lineBytes;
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
     * Tracks bytes read from the raw ZIP stream to detect ZIP End-of-Central-Directory (PK 05 06)
     * so truncated archives cut cleanly on an entry boundary cannot pass silently (#176).
     */
    private static final class ZipTrailerSnifferInputStream extends InputStream {
        private final InputStream delegate;
        private int s0 = -1, s1 = -1, s2 = -1;
        boolean sawEocd = false;

        ZipTrailerSnifferInputStream(InputStream delegate) {
            this.delegate = delegate;
        }

        private void observe(int b) {
            if (s0 == 0x50 && s1 == 0x4B && s2 == 0x05 && b == 0x06) {
                sawEocd = true;
            }
            s0 = s1;
            s1 = s2;
            s2 = b;
        }

        @Override public int read() throws IOException {
            int b = delegate.read();
            if (b >= 0) observe(b);
            return b;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            int n = delegate.read(b, off, len);
            if (n > 0) {
                for (int i = 0; i < n; i++) {
                    observe(b[off + i] & 0xFF);
                }
            }
            return n;
        }

        @Override public void close() throws IOException {
            delegate.close();
        }
    }

    private static final class ParsedManifest {
        int declaredTrips = -1;
        int omittedExcess = 0;
        int omittedOversize = 0;
        int omittedPartial = 0;
        final Set<String> tripNames = new LinkedHashSet<>();

        int totalOmitted() {
            return Math.max(0, omittedExcess) + Math.max(0, omittedOversize) + Math.max(0, omittedPartial);
        }
    }

    private static ParsedManifest parseManifest(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        ParsedManifest pm = new ParsedManifest();
        boolean inBody = false;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (!inBody) {
                    if (line.isEmpty()) {
                        inBody = true;
                        continue;
                    }
                    if (line.startsWith("Trips:")) {
                        try { pm.declaredTrips = Integer.parseInt(line.substring("Trips:".length()).trim()); }
                        catch (NumberFormatException ignored) {}
                    } else if (line.startsWith("Omitted:")) {
                        String rest = line.substring("Omitted:".length());
                        for (String part : rest.split(",")) {
                            String kv = part.trim();
                            int eq = kv.indexOf('=');
                            if (eq <= 0) continue;
                            String k = kv.substring(0, eq).trim();
                            int val = 0;
                            try { val = Integer.parseInt(kv.substring(eq + 1).trim()); }
                            catch (NumberFormatException ignored) {}
                            if ("excess".equals(k)) pm.omittedExcess = val;
                            else if ("oversize".equals(k)) pm.omittedOversize = val;
                            else if ("partial".equals(k)) pm.omittedPartial = val;
                        }
                    }
                } else {
                    int tab = line.indexOf('\t');
                    String fname = (tab > 0 ? line.substring(0, tab) : line).trim();
                    if (!fname.isEmpty() && fname.endsWith(TripRecorder.FILE_EXT)) {
                        pm.tripNames.add(fname);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return pm.declaredTrips >= 0 ? pm : null;
    }

    /**
     * Safely validates and imports .dctrip files from a ZIP archive stream into tripsDir.
     * Enforces zip-bomb-safe cumulative byte caps (#195), verifies archive EOCD and manifest
     * integrity (#176), guarantees temp-file cleanup on mid-stream EOF (#182), and validates
     * damaged-file recovery renames atomically (#187).
     */
    static ImportResult importZip(InputStream zipIn, File tripsDir) throws IOException {
        if (zipIn == null || tripsDir == null) {
            return new ImportResult(0, 0, 0, 1, false, false, 0, "Invalid archive or trip directory.");
        }
        if (!tripsDir.exists() && !tripsDir.mkdirs()) {
            return new ImportResult(0, 0, 0, 1, false, false, 0, "Could not create trip vault directory.");
        }

        // Index ONLY complete local trips for deduplication; track damaged local files separately (#155).
        Set<String> existingCompleteTripIds = new HashSet<>();
        Map<String, List<File>> damagedByTripId = new HashMap<>();
        File[] existingFiles = tripsDir.listFiles();
        if (existingFiles != null) {
            for (File f : existingFiles) {
                if (f == null || !f.isFile() || f.getName().startsWith(".")
                        || !f.getName().endsWith(TripRecorder.FILE_EXT)) continue;
                TripRecorder.TripSummary s = TripRecorder.loadSummaryOnly(f);
                if (s == null || s.tripId.isEmpty()) continue;
                if (!s.truncated) {
                    existingCompleteTripIds.add(s.tripId);
                } else {
                    List<File> list = damagedByTripId.get(s.tripId);
                    if (list == null) {
                        list = new ArrayList<>();
                        damagedByTripId.put(s.tripId, list);
                    }
                    list.add(f);
                }
            }
        }

        int imported = 0;
        int recoveredDamaged = 0;
        int duplicates = 0;
        int rejected = 0;
        int tripEntriesSeen = 0;
        int validTripEntries = 0;
        int nonTripEntriesSeen = 0;
        boolean hitLimit = false;
        boolean streamInterrupted = false;
        long totalBytes = 0L;
        byte[] buf = new byte[8192];
        Set<String> seenTripNames = new LinkedHashSet<>();
        ParsedManifest manifest = null;

        ZipTrailerSnifferInputStream sniffer = new ZipTrailerSnifferInputStream(zipIn);
        try (ZipInputStream zis = new ZipInputStream(sniffer)) {
            ZipEntry entry;
            while (true) {
                try {
                    entry = zis.getNextEntry();
                } catch (IOException e) {
                    streamInterrupted = true;
                    break;
                }
                if (entry == null) break;

                if (entry.isDirectory()) {
                    nonTripEntriesSeen++;
                    if (nonTripEntriesSeen > MAX_NON_TRIP_ENTRIES) {
                        hitLimit = true;
                        break; // #195: do NOT call zis.closeEntry() after limit break
                    }
                    long rem = Math.max(0L, MAX_TOTAL_BYTES - totalBytes);
                    long drained = drainBoundedCount(zis, buf, Math.min(4096L, rem));
                    if (drained < 0L) {
                        hitLimit = true;
                        break;
                    }
                    totalBytes += drained;
                    try { zis.closeEntry(); } catch (IOException e) { streamInterrupted = true; break; }
                    continue;
                }

                String rawName = entry.getName();
                if (MANIFEST_NAME.equals(rawName)) {
                    nonTripEntriesSeen++;
                    if (nonTripEntriesSeen > MAX_NON_TRIP_ENTRIES) {
                        hitLimit = true;
                        break;
                    }
                    long rem = Math.max(0L, MAX_TOTAL_BYTES - totalBytes);
                    long cap = Math.min(MAX_MANIFEST_BYTES, rem);
                    ByteArrayOutputStream mfOut = new ByteArrayOutputStream(4096);
                    boolean mfOk = true;
                    long mfBytes = 0L;
                    try {
                        int n;
                        while ((n = zis.read(buf)) != -1) {
                            mfBytes += n;
                            if (mfBytes > cap) {
                                mfOk = false;
                                break;
                            }
                            mfOut.write(buf, 0, n);
                        }
                    } catch (IOException e) {
                        streamInterrupted = true;
                        break;
                    }
                    if (!mfOk) {
                        // #195: Manifest exceeded cap — break immediately WITHOUT calling closeEntry().
                        hitLimit = true;
                        break;
                    }
                    totalBytes += mfBytes;
                    try { zis.closeEntry(); } catch (IOException e) { streamInterrupted = true; break; }
                    manifest = parseManifest(mfOut.toByteArray());
                    continue;
                }

                String safeName = sanitizeFlatFileName(rawName);
                if (safeName == null || !safeName.endsWith(TripRecorder.FILE_EXT)) {
                    nonTripEntriesSeen++;
                    rejected++;
                    if (nonTripEntriesSeen > MAX_NON_TRIP_ENTRIES) {
                        hitLimit = true;
                        break; // #195: do NOT call closeEntry()
                    }
                    long rem = Math.max(0L, MAX_TOTAL_BYTES - totalBytes);
                    long drained = drainBoundedCount(zis, buf, Math.min(MAX_ENTRY_BYTES, rem));
                    if (drained < 0L) {
                        // #195: Skipped/invalid entry exceeded byte cap — abort without inflating rest.
                        hitLimit = true;
                        break;
                    }
                    totalBytes += drained;
                    try { zis.closeEntry(); } catch (IOException e) { streamInterrupted = true; break; }
                    continue;
                }

                tripEntriesSeen++;
                if (tripEntriesSeen > MAX_ENTRIES) {
                    // #195: Break immediately on excess trip entries without inflating remaining entries.
                    hitLimit = true;
                    rejected++;
                    break;
                }

                File tmp = new File(tripsDir, ".import-" + System.nanoTime() + "-" + tripEntriesSeen + ".tmp");
                boolean okCopy = true;
                boolean limitExceededOnEntry = false;
                boolean ioFailedOnEntry = false;
                long entryBytes = 0L;
                try {
                    try (FileOutputStream fos = new FileOutputStream(tmp)) {
                        int n;
                        while ((n = zis.read(buf)) != -1) {
                            entryBytes += n;
                            if (entryBytes > MAX_ENTRY_BYTES || (totalBytes + entryBytes) > MAX_TOTAL_BYTES) {
                                okCopy = false;
                                limitExceededOnEntry = true;
                                break;
                            }
                            fos.write(buf, 0, n);
                        }
                        fos.flush();
                    } catch (IOException e) {
                        okCopy = false;
                        ioFailedOnEntry = true;
                    }

                    if (limitExceededOnEntry) {
                        // #195: Do NOT call zis.closeEntry() — break out to abort bomb immediately!
                        rejected++;
                        hitLimit = true;
                        break;
                    }
                    if (ioFailedOnEntry) {
                        // #182: Mid-stream EOF/corruption — do not let closeEntry() mask cleanup.
                        rejected++;
                        streamInterrupted = true;
                        break;
                    }
                    try {
                        zis.closeEntry();
                    } catch (IOException e) {
                        rejected++;
                        streamInterrupted = true;
                        break;
                    }

                    if (!okCopy || entryBytes == 0L) {
                        rejected++;
                        continue;
                    }
                    totalBytes += entryBytes;

                    // Validate using streaming summary loader (no Sample heap bloat, #156).
                    TripRecorder.TripSummary parsed = TripRecorder.loadSummaryOnly(tmp);
                    if (parsed == null || parsed.truncated || parsed.startedIso.isEmpty()) {
                        rejected++;
                        continue;
                    }

                    if (!parsed.tripId.isEmpty() && existingCompleteTripIds.contains(parsed.tripId)) {
                        // #255: Record verified manifest presence only after validation succeeds.
                        seenTripNames.add(safeName);
                        validTripEntries++;
                        duplicates++;
                        continue;
                    }

                    // #187: Quarantine damaged local copies and publish replacement atomically with rollback.
                    List<File> damagedList = parsed.tripId.isEmpty() ? null : damagedByTripId.get(parsed.tripId);
                    List<File[]> quarantined = new ArrayList<>();
                    boolean quarantineOk = true;
                    if (damagedList != null && !damagedList.isEmpty()) {
                        for (File dmg : damagedList) {
                            if (dmg == null || !dmg.isFile()) continue;
                            File target = uniqueDamagedFile(tripsDir, dmg);
                            if (target == null || !dmg.renameTo(target)) {
                                quarantineOk = false;
                                break;
                            }
                            quarantined.add(new File[]{dmg, target});
                        }
                        if (!quarantineOk) {
                            rollbackQuarantine(quarantined);
                            rejected++;
                            continue;
                        }
                    }

                    File dest = uniqueFile(tripsDir, safeName);
                    if (dest == null || !tmp.renameTo(dest)) {
                        // #187: Publication failed — restore quarantined damaged files back to their original paths.
                        rollbackQuarantine(quarantined);
                        rejected++;
                        continue;
                    }
                    // Confirmed success: update counters and maps only AFTER both filesystems operations succeed.
                    if (!quarantined.isEmpty()) {
                        damagedByTripId.remove(parsed.tripId);
                        recoveredDamaged++;
                    }
                    if (!parsed.tripId.isEmpty()) {
                        existingCompleteTripIds.add(parsed.tripId);
                    }
                    seenTripNames.add(safeName);
                    validTripEntries++;
                    imported++;
                } finally {
                    // #182: Guarantee temporary staging file is ALWAYS deleted on any exit path.
                    if (tmp.exists()) {
                        tmp.delete();
                    }
                }
            }

            // #176: Drain remaining ZIP Central Directory / EOCD trailer (bounded) when loop exited normally.
            if (!hitLimit && !streamInterrupted) {
                try {
                    long scanned = 0L;
                    int n;
                    while (scanned < MAX_TRAILER_SCAN_BYTES && (n = sniffer.read(buf)) != -1) {
                        scanned += n;
                    }
                } catch (IOException e) {
                    streamInterrupted = true;
                }
            }
        } catch (IOException e) {
            streamInterrupted = true;
        }

        // #176, #255: Verify archive completion (EOCD) and reconcile validated trips against manifest.txt.
        boolean truncatedZip = !hitLimit && !streamInterrupted && !sniffer.sawEocd;
        boolean manifestMismatch = false;
        int exportOmitted = 0;
        boolean manifestVerified = false;
        if (!hitLimit && !streamInterrupted && !truncatedZip && manifest != null) {
            exportOmitted = manifest.totalOmitted();
            boolean countOk = (manifest.declaredTrips == validTripEntries) && (rejected == 0);
            boolean namesOk = manifest.tripNames.isEmpty() || manifest.tripNames.equals(seenTripNames);
            if (!countOk || !namesOk) {
                manifestMismatch = true;
            } else {
                manifestVerified = (exportOmitted == 0);
            }
        }

        boolean incomplete = hitLimit || streamInterrupted || truncatedZip || manifestMismatch || exportOmitted > 0;
        boolean unverifiedLegacy = !incomplete && manifest == null;

        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT,
                "Imported %d %s · %d duplicate%s skipped · %d rejected",
                imported, imported == 1 ? "trip" : "trips",
                duplicates, duplicates == 1 ? "" : "s",
                rejected));
        if (recoveredDamaged > 0) {
            sb.append(" · ").append(recoveredDamaged).append(" damaged local copy preserved as .damaged");
        }
        if (streamInterrupted) {
            sb.append(" · INCOMPLETE (archive interrupted or corrupted mid-stream)");
        } else if (truncatedZip) {
            sb.append(" · INCOMPLETE (truncated ZIP archive — missing end-of-archive directory)");
        } else if (hitLimit) {
            sb.append(" · INCOMPLETE (archive exceeded import limits)");
        } else if (manifestMismatch) {
            sb.append(" · INCOMPLETE (archive contents do not match manifest)");
        } else if (exportOmitted > 0) {
            sb.append(" · INCOMPLETE (").append(exportOmitted)
              .append(exportOmitted == 1 ? " trip was omitted at backup export)" : " trips were omitted at backup export)");
        } else if (unverifiedLegacy) {
            sb.append(" · unverified (legacy archive without manifest)");
        }
        return new ImportResult(imported, recoveredDamaged, duplicates, rejected,
                incomplete, manifestVerified, exportOmitted, sb.toString());
    }

    private static File uniqueDamagedFile(File dir, File damaged) {
        if (damaged == null) return null;
        File target = new File(dir, damaged.getName() + ".damaged");
        for (int n = 2; target.exists() && n <= 999; n++) {
            target = new File(dir, damaged.getName() + "." + n + ".damaged");
        }
        return target.exists() ? null : target;
    }

    private static void rollbackQuarantine(List<File[]> quarantined) {
        for (int i = quarantined.size() - 1; i >= 0; i--) {
            File orig = quarantined.get(i)[0];
            File target = quarantined.get(i)[1];
            if (target.exists() && !orig.exists()) {
                target.renameTo(orig);
            }
        }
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

    /** Drains up to maxBytes from stream; returns total bytes read on EOF, or -1 if limit was exceeded (#195). */
    private static long drainBoundedCount(InputStream in, byte[] buf, long maxBytes) throws IOException {
        long total = 0L;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) return -1L;
        }
        return total;
    }
}
