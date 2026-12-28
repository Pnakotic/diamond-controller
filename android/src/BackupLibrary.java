package app.asx.adaptercheck;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.*;

/**
 * Indexes, validates, and organizes saved Mitsubishi ETACS .kon / .cuf backup files
 * by vehicle profile (ETACS part + masked VIN) for one-tap offline inspect, diff, or restore.
 */
final class BackupLibrary {
    static final class Entry {
        final String fileName;
        final String location;
        final EtacsCatalog.Bank bank;
        final String part;
        final String vin;
        final String timestamp;
        final String crc;
        final boolean valid;
        final boolean autoBackup;
        final long modifiedMs;
        final byte[] rawBytes;
        final byte[] codingBytes;

        Entry(String fileName, String location, EtacsCatalog.Bank bank, String part, String vin,
              String timestamp, String crc, boolean valid, boolean autoBackup, long modifiedMs,
              byte[] rawBytes, byte[] codingBytes) {
            this.fileName = fileName == null ? "" : fileName;
            this.location = location == null ? "" : location;
            this.bank = bank;
            this.part = part == null ? "" : part;
            this.vin = vin == null ? "" : vin;
            this.timestamp = timestamp == null ? "" : timestamp;
            this.crc = crc == null ? "" : crc;
            this.valid = valid;
            this.autoBackup = autoBackup;
            this.modifiedMs = modifiedMs;
            this.rawBytes = rawBytes == null ? new byte[0] : Arrays.copyOf(rawBytes, rawBytes.length);
            this.codingBytes = codingBytes == null ? new byte[0] : Arrays.copyOf(codingBytes, codingBytes.length);
        }

        String profileKey() {
            String p = part.isEmpty() ? "Unknown ETACS" : part;
            String v = maskVin(vin);
            return v.isEmpty() ? p : (p + " · " + v);
        }

        String bankLabel() {
            return bank == EtacsCatalog.Bank.VARIANT ? "Variant (.kon)" : "Custom (.cuf)";
        }

        String displayTitle() {
            String tag = autoBackup ? "Auto · " : "";
            return tag + bankLabel() + " · " + (part.isEmpty() ? "ETACS" : part);
        }

        String displaySubtitle() {
            StringBuilder sb = new StringBuilder();
            if (!timestamp.isEmpty()) sb.append(timestamp);
            else sb.append(fileName);
            if (!vin.isEmpty()) sb.append(" · ").append(maskVin(vin));
            sb.append(" · ").append(valid ? "CRC ✓" : "CRC INVALID");
            return sb.toString();
        }

        Etacs.Capture toCapture() {
            String label = "Backup Library (" + fileName + ")" + (valid ? "" : " · inspection only");
            if (bank == EtacsCatalog.Bank.VARIANT) {
                return new Etacs.Capture(part, "", -1, vin, codingBytes, null, null, null,
                        label, valid, false);
            }
            return new Etacs.Capture(part, "", -1, vin, null, null, codingBytes, null,
                    label, valid, false);
        }
    }

    private BackupLibrary() {}

    static String maskVin(String vin) {
        if (vin == null) return "";
        String clean = vin.trim().toUpperCase(Locale.ROOT);
        if (clean.length() <= 6) return clean;
        return clean.substring(0, clean.length() - 6) + "******";
    }

    /**
     * Parses a raw .kon or .cuf byte array into an indexed library Entry, or null if not a coding file.
     */
    static Entry parse(String fileName, String location, long modifiedMs, byte[] raw) {
        if (raw == null || !CodingFile.looksLikeCodingFile(raw)) return null;
        try {
            CodingFile.Record rec = CodingFile.decode(raw);
            String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
            boolean isVariant = lower.endsWith(".kon")
                    || (!lower.endsWith(".cuf") && rec.coding.length >= EtacsCatalog.MIN_VARIANT_BYTES);
            EtacsCatalog.Bank bank = isVariant ? EtacsCatalog.Bank.VARIANT : EtacsCatalog.Bank.CUSTOM;
            boolean valid = rec.crcValid && rec.copiesMatch && rec.coding.length > 0;
            boolean auto = lower.startsWith("auto-");
            return new Entry(fileName, location, bank, rec.part, rec.vin, rec.timestamp,
                    rec.computedCrc, valid, auto, modifiedMs, raw, rec.coding);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Mirrors a coding backup into a local library directory using a collision-safe filename derived
     * from the full file content (including VIN, timestamp, part, and coding bytes) so same-named
     * backups from different vehicles never overwrite each other (#35). Returns true only on success.
     */
    static boolean mirrorToDirectory(File dir, String originalName, byte[] data) {
        if (dir == null || data == null || data.length == 0) return false;
        String safeName = collisionSafeFileName(originalName, data);
        try {
            if (!dir.exists() && !dir.mkdirs()) return false;
            File target = new File(dir, safeName);
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(target)) {
                out.write(data);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    static String collisionSafeFileName(String originalName, byte[] data) {
        String raw = (originalName == null || originalName.trim().isEmpty()) ? "backup.cuf" : originalName.trim();
        String clean = raw.replace('/', '_').replace('\\', '_');
        int dot = clean.lastIndexOf('.');
        String stem = dot > 0 ? clean.substring(0, dot) : clean;
        String ext = dot > 0 ? clean.substring(dot) : "";
        String hash = shortContentHash(data);
        if (stem.endsWith("-" + hash)) return clean;
        return stem + "-" + hash + ext;
    }

    private static String shortContentHash(byte[] data) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(data);
            return String.format(Locale.ROOT, "%02x%02x%02x%02x",
                    digest[0] & 0xFF, digest[1] & 0xFF, digest[2] & 0xFF, digest[3] & 0xFF);
        } catch (java.security.NoSuchAlgorithmException e) {
            return String.format(Locale.ROOT, "%08x", Arrays.hashCode(data));
        }
    }

    /**
     * Scans one or more local directories for valid .kon / .cuf files, deduplicates only
     * genuinely equivalent backups (preserving distinct VINs, coding bytes, and timestamps),
     * and sorts newest first using API 23-compatible Collections.sort (#28, #35).
     */
    static List<Entry> scanDirectories(File... dirs) {
        List<Entry> list = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (dirs == null) return list;
        for (File dir : dirs) {
            if (dir == null || !dir.isDirectory()) continue;
            File[] files = dir.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (!f.isFile() || f.length() > 65536) continue;
                String name = f.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                if (!lower.endsWith(".kon") && !lower.endsWith(".cuf")) continue;
                try {
                    byte[] raw = readFile(f);
                    Entry e = parse(name, f.getAbsolutePath(), f.lastModified(), raw);
                    if (e != null && seen.add(dedupeKey(e))) {
                        list.add(e);
                    }
                } catch (IOException ignored) {
                }
            }
        }
        sortNewestFirst(list);
        return list;
    }

    /**
     * Deduplication key covering bank, part, full vehicle VIN (internal only — never shown unmasked),
     * embedded timestamp, integrity status, and exact coding bytes (#35).
     */
    static String dedupeKey(Entry e) {
        String vinNorm = e.vin == null ? "" : e.vin.trim().toUpperCase(Locale.ROOT);
        String partNorm = e.part == null ? "" : e.part.trim().toUpperCase(Locale.ROOT);
        return e.bank + "|" + partNorm + "|" + vinNorm + "|" + e.timestamp + "|"
                + e.valid + "|" + e.crc + "|" + EtacsCatalog.toHex(e.codingBytes);
    }

    static void sortNewestFirst(List<Entry> entries) {
        if (entries == null || entries.size() < 2) return;
        Collections.sort(entries, (a, b) -> {
            int t = Long.compare(b.modifiedMs, a.modifiedMs);
            if (t != 0) return t;
            int ts = b.timestamp.compareTo(a.timestamp);
            if (ts != 0) return ts;
            return a.fileName.compareToIgnoreCase(b.fileName);
        });
    }

    private static byte[] readFile(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
