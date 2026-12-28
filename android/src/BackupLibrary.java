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
            if (bank == EtacsCatalog.Bank.VARIANT) {
                return new Etacs.Capture(part, "", -1, vin, codingBytes, null, null, null,
                        "Backup Library (" + fileName + ")");
            }
            return new Etacs.Capture(part, "", -1, vin, null, null, codingBytes, null,
                    "Backup Library (" + fileName + ")");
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
     * Scans one or more local directories for valid .kon / .cuf files, deduplicates by
     * filename+CRC, and sorts newest first.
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

    static String dedupeKey(Entry e) {
        return e.bank + ":" + e.part + ":" + e.crc + ":" + e.fileName.toLowerCase(Locale.ROOT);
    }

    static void sortNewestFirst(List<Entry> entries) {
        entries.sort((a, b) -> {
            int t = Long.compare(b.modifiedMs, a.modifiedMs);
            if (t != 0) return t;
            return b.timestamp.compareTo(a.timestamp);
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
