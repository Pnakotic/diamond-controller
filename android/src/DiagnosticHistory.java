package app.asx.adaptercheck;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Pure-JVM local diagnostic history & vehicle-profile store with honest scan-to-scan comparison.
 * Stores compact plain-text snapshots (zero external JSON dependencies) in app-private storage,
 * grouped by masked vehicle profile key (never storing or displaying raw unmasked VINs).
 */
final class DiagnosticHistory {
    static final int MAX_RECORDS = 50;
    private static final String PREFIX = "scan-";
    private static final String EXT = ".dch";

    enum Kind { HEALTH, READINESS }

    static final class ModuleRecord {
        final String name;
        final String txId;
        final String rxId;
        final MultiEcuScan.Status status;
        final String partNumber;
        final List<String> dtcCodes; // displayCode() values (retains UDS FTB like C121C-11)

        ModuleRecord(String name, String txId, String rxId, MultiEcuScan.Status status,
                     String partNumber, List<String> dtcCodes) {
            this.name = name == null ? "" : name;
            this.txId = txId == null ? "" : txId;
            this.rxId = rxId == null ? "" : rxId;
            this.status = status == null ? MultiEcuScan.Status.NO_REPLY : status;
            this.partNumber = partNumber == null ? "" : partNumber;
            this.dtcCodes = dtcCodes == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(dtcCodes));
        }
    }

    static final class Record {
        final String id;
        final Kind kind;
        final String timestamp;
        final long savedAtMs;
        final String profileKey;
        final int respondedCount;
        final int unscannedCount;
        final int totalDtcs;
        final boolean incomplete;
        final String headline;
        final List<ModuleRecord> modules;
        final String freezeDtc;
        final int readyCount;
        final int incompleteMonitors;

        Record(String id, Kind kind, String timestamp, long savedAtMs, String profileKey,
               int respondedCount, int unscannedCount, int totalDtcs, boolean incomplete,
               String headline, List<ModuleRecord> modules,
               String freezeDtc, int readyCount, int incompleteMonitors) {
            this.id = id == null ? "" : id;
            this.kind = kind == null ? Kind.HEALTH : kind;
            this.timestamp = timestamp == null ? "" : timestamp;
            this.savedAtMs = savedAtMs;
            this.profileKey = (profileKey == null || profileKey.isEmpty()) ? "OBD Vehicle" : profileKey;
            this.respondedCount = respondedCount;
            this.unscannedCount = unscannedCount;
            this.totalDtcs = totalDtcs;
            this.incomplete = incomplete;
            this.headline = headline == null ? "" : headline;
            this.modules = modules == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(modules));
            this.freezeDtc = freezeDtc == null ? "" : freezeDtc;
            this.readyCount = readyCount;
            this.incompleteMonitors = incompleteMonitors;
        }

        String displayTitle(String nickname) {
            String tag = kind == Kind.HEALTH ? "Health Scan" : "Readiness";
            String vehicle = (nickname != null && !nickname.trim().isEmpty())
                    ? nickname.trim() : profileKey;
            return tag + " · " + vehicle;
        }

        String displaySubtitle() {
            StringBuilder sb = new StringBuilder();
            if (!timestamp.isEmpty()) sb.append(timestamp);
            if (!headline.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(headline);
            }
            return sb.toString();
        }
    }

    static final class DiffResult {
        final Record older;
        final Record newer;
        final List<String> newFaults;
        final List<String> recurringFaults;
        final List<String> resolvedFaults;
        final List<String> coverageNotes;
        final String text;

        DiffResult(Record older, Record newer,
                   List<String> newFaults, List<String> recurringFaults,
                   List<String> resolvedFaults, List<String> coverageNotes) {
            this.older = older;
            this.newer = newer;
            this.newFaults = Collections.unmodifiableList(new ArrayList<>(newFaults));
            this.recurringFaults = Collections.unmodifiableList(new ArrayList<>(recurringFaults));
            this.resolvedFaults = Collections.unmodifiableList(new ArrayList<>(resolvedFaults));
            this.coverageNotes = Collections.unmodifiableList(new ArrayList<>(coverageNotes));
            this.text = formatDiff();
        }

        private String formatDiff() {
            StringBuilder sb = new StringBuilder();
            sb.append("Diagnostic Scan Comparison\n");
            sb.append("Vehicle · ").append(newer.profileKey).append('\n');
            sb.append("Older  · ").append(older.timestamp).append(" (").append(older.headline).append(")\n");
            sb.append("Newer  · ").append(newer.timestamp).append(" (").append(newer.headline).append(")\n");

            if (newFaults.isEmpty() && recurringFaults.isEmpty() && resolvedFaults.isEmpty() && coverageNotes.isEmpty()) {
                sb.append("\nNo fault changes — both scans are clean across comparable modules.");
                return sb.toString();
            }

            sb.append("\nSummary · ").append(newFaults.size()).append(" new · ")
              .append(recurringFaults.size()).append(" recurring · ")
              .append(resolvedFaults.size()).append(" resolved");

            if (!newFaults.isEmpty()) {
                sb.append("\n\n=== NEW FAULTS ===");
                for (String s : newFaults) sb.append("\n+ ").append(s);
            }
            if (!recurringFaults.isEmpty()) {
                sb.append("\n\n=== RECURRING FAULTS ===");
                for (String s : recurringFaults) sb.append("\n= ").append(s);
            }
            if (!resolvedFaults.isEmpty()) {
                sb.append("\n\n=== RESOLVED FAULTS ===");
                for (String s : resolvedFaults) sb.append("\n- ").append(s);
            }
            if (!coverageNotes.isEmpty()) {
                sb.append("\n\n=== COVERAGE DIFFERENCES (NOT COMPARABLE) ===");
                for (String s : coverageNotes) sb.append("\n! ").append(s);
            }
            return sb.toString();
        }
    }

    private DiagnosticHistory() {}

    static String deriveProfileKey(MultiEcuScan.Report report, String maskedVin) {
        String etacsPart = "";
        if (report != null) {
            for (MultiEcuScan.ModuleResult m : report.modules) {
                if (m.name.startsWith("ETACS") && !m.partNumber.isEmpty()) {
                    etacsPart = m.partNumber;
                    break;
                }
            }
        }
        String vinTag = BackupLibrary.maskVin(maskedVin);
        if (!etacsPart.isEmpty() && !vinTag.isEmpty()) return etacsPart + " · " + vinTag;
        if (!etacsPart.isEmpty()) return "ETACS " + etacsPart;
        if (!vinTag.isEmpty()) return vinTag;
        return "OBD Vehicle";
    }

    static Record fromHealthReport(MultiEcuScan.Report report, String maskedVin, long nowMs) {
        if (report == null) return null;
        List<ModuleRecord> mods = new ArrayList<>();
        for (MultiEcuScan.ModuleResult m : report.modules) {
            List<String> codes = new ArrayList<>();
            for (EtacsDtc.Entry e : m.dtcs) {
                codes.add(e.displayCode());
            }
            mods.add(new ModuleRecord(m.name, m.txId, m.rxId, m.status, m.partNumber, codes));
        }
        String id = PREFIX + nowMs + "-health";
        return new Record(id, Kind.HEALTH, report.timestamp, nowMs,
                deriveProfileKey(report, maskedVin),
                report.respondedCount, report.unscannedCount, report.totalDtcs,
                report.incomplete, report.headline(), mods, "", 0, 0);
    }

    static Record fromReadinessReport(ObdReadiness.Report report, String profileKey, long nowMs) {
        if (report == null) return null;
        String id = PREFIX + nowMs + "-readiness";
        String key = (profileKey == null || profileKey.isEmpty()) ? "OBD Vehicle" : profileKey;
        return new Record(id, Kind.READINESS, report.timestamp, nowMs, key,
                report.statusAvailable ? 1 : 0, 0, report.dtcCount, !report.statusAvailable,
                report.headline(), Collections.emptyList(),
                report.freezeDtc, report.readyCount, report.incompleteCount);
    }

    static boolean save(File dir, Record record) {
        if (dir == null || record == null) return false;
        try {
            if (dir.exists() && !dir.isDirectory()) return false;
            if (!dir.exists() && !dir.mkdirs()) return false;
            String fileName = sanitizeFileName(record.id) + EXT;
            File tmp = new File(dir, fileName + ".tmp");
            File target = new File(dir, fileName);
            byte[] encoded = serialize(record).getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(encoded);
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream out = new FileOutputStream(target)) {
                    out.write(encoded);
                }
                tmp.delete();
            }
            pruneOld(dir, MAX_RECORDS);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    static List<Record> loadAll(File dir) {
        if (dir == null || !dir.isDirectory()) return Collections.emptyList();
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return Collections.emptyList();
        List<Record> out = new ArrayList<>();
        for (File f : files) {
            if (!f.isFile() || !f.getName().endsWith(EXT) || f.length() == 0 || f.length() > 131072) continue;
            try {
                String text = readUtf8(f);
                Record rec = parse(text);
                if (rec != null) out.add(rec);
            } catch (IOException | RuntimeException ignored) {}
        }
        // API-23-safe Collections.sort (newest first)
        Collections.sort(out, new Comparator<Record>() {
            @Override public int compare(Record a, Record b) {
                int c = Long.compare(b.savedAtMs, a.savedAtMs);
                if (c != 0) return c;
                return b.timestamp.compareTo(a.timestamp);
            }
        });
        return out;
    }

    static List<Record> filterByKind(List<Record> records, Kind kind) {
        List<Record> out = new ArrayList<>();
        if (records == null) return out;
        for (Record r : records) {
            if (r.kind == kind) out.add(r);
        }
        return out;
    }

    /**
     * Compares two HEALTH scan records honestly:
     * Only compares fault deltas for modules that completed a readable DTC query (OK or FAULT)
     * in BOTH scans. If a module was unscanned, errored, or absent in one scan, records an
     * explicit coverage difference instead of falsely marking faults as resolved.
     */
    static DiffResult compareHealth(Record older, Record newer) {
        if (older == null || newer == null) {
            throw new IllegalArgumentException("Two health scan records are required.");
        }
        Map<String, ModuleRecord> oldMap = new LinkedHashMap<>();
        for (ModuleRecord m : older.modules) oldMap.put(m.name, m);
        Map<String, ModuleRecord> newMap = new LinkedHashMap<>();
        for (ModuleRecord m : newer.modules) newMap.put(m.name, m);

        Set<String> allNames = new LinkedHashSet<>();
        allNames.addAll(oldMap.keySet());
        allNames.addAll(newMap.keySet());

        List<String> newFaults = new ArrayList<>();
        List<String> recurringFaults = new ArrayList<>();
        List<String> resolvedFaults = new ArrayList<>();
        List<String> coverageNotes = new ArrayList<>();

        for (String modName : allNames) {
            ModuleRecord om = oldMap.get(modName);
            ModuleRecord nm = newMap.get(modName);
            boolean oldReadable = om != null && (om.status == MultiEcuScan.Status.OK || om.status == MultiEcuScan.Status.FAULT);
            boolean newReadable = nm != null && (nm.status == MultiEcuScan.Status.OK || nm.status == MultiEcuScan.Status.FAULT);

            if (!oldReadable || !newReadable) {
                if ((om != null && !om.dtcCodes.isEmpty()) || (nm != null && !nm.dtcCodes.isEmpty())
                        || (om != null && om.status != (nm == null ? null : nm.status))) {
                    String oState = om == null ? "not in scan" : om.status.name();
                    String nState = nm == null ? "not in scan" : nm.status.name();
                    coverageNotes.add(modName + ": older=" + oState + ", newer=" + nState
                            + " — faults cannot be confirmed resolved or new");
                }
                continue;
            }

            Set<String> oldSet = new LinkedHashSet<>(om.dtcCodes);
            Set<String> newSet = new LinkedHashSet<>(nm.dtcCodes);

            for (String code : newSet) {
                String label = formatFaultLabel(modName, code);
                if (oldSet.contains(code)) {
                    recurringFaults.add(label);
                } else {
                    newFaults.add(label);
                }
            }
            for (String code : oldSet) {
                if (!newSet.contains(code)) {
                    resolvedFaults.add(formatFaultLabel(modName, code));
                }
            }
        }
        return new DiffResult(older, newer, newFaults, recurringFaults, resolvedFaults, coverageNotes);
    }

    private static String formatFaultLabel(String moduleName, String displayCode) {
        String base = displayCode.contains("-") ? displayCode.substring(0, displayCode.indexOf('-')) : displayCode;
        return moduleName + " · " + displayCode + " — " + DtcCatalog.describe(base);
    }

    private static String serialize(Record r) {
        StringBuilder sb = new StringBuilder();
        sb.append("v=1\n");
        sb.append("id=").append(clean(r.id)).append('\n');
        sb.append("kind=").append(r.kind.name()).append('\n');
        sb.append("ts=").append(clean(r.timestamp)).append('\n');
        sb.append("savedAt=").append(r.savedAtMs).append('\n');
        sb.append("profile=").append(clean(r.profileKey)).append('\n');
        sb.append("responded=").append(r.respondedCount).append('\n');
        sb.append("unscanned=").append(r.unscannedCount).append('\n');
        sb.append("totalDtcs=").append(r.totalDtcs).append('\n');
        sb.append("incomplete=").append(r.incomplete).append('\n');
        sb.append("headline=").append(clean(r.headline)).append('\n');
        sb.append("freezeDtc=").append(clean(r.freezeDtc)).append('\n');
        sb.append("readyCount=").append(r.readyCount).append('\n');
        sb.append("incompleteMon=").append(r.incompleteMonitors).append('\n');
        for (ModuleRecord m : r.modules) {
            sb.append("mod=").append(escPipe(m.name)).append('|')
              .append(escPipe(m.txId)).append('|')
              .append(escPipe(m.rxId)).append('|')
              .append(m.status.name()).append('|')
              .append(escPipe(m.partNumber)).append('|');
            for (int i = 0; i < m.dtcCodes.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(escPipe(m.dtcCodes.get(i)));
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    static Record parse(String text) {
        if (text == null || text.isEmpty()) return null;
        String id = "", ts = "", profile = "OBD Vehicle", headline = "", freezeDtc = "";
        Kind kind = Kind.HEALTH;
        long savedAt = 0L;
        int responded = 0, unscanned = 0, totalDtcs = 0, readyCount = 0, incompleteMon = 0;
        boolean incomplete = false;
        List<ModuleRecord> mods = new ArrayList<>();

        String[] lines = text.split("\n");
        for (String line : lines) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq);
            String v = line.substring(eq + 1);
            if (k.equals("id")) id = v;
            else if (k.equals("kind")) {
                try { kind = Kind.valueOf(v); } catch (IllegalArgumentException ignored) {}
            }
            else if (k.equals("ts")) ts = v;
            else if (k.equals("savedAt")) savedAt = parseLong(v, 0L);
            else if (k.equals("profile")) profile = v;
            else if (k.equals("responded")) responded = parseInt(v, 0);
            else if (k.equals("unscanned")) unscanned = parseInt(v, 0);
            else if (k.equals("totalDtcs")) totalDtcs = parseInt(v, 0);
            else if (k.equals("incomplete")) incomplete = Boolean.parseBoolean(v);
            else if (k.equals("headline")) headline = v;
            else if (k.equals("freezeDtc")) freezeDtc = v;
            else if (k.equals("readyCount")) readyCount = parseInt(v, 0);
            else if (k.equals("incompleteMon")) incompleteMon = parseInt(v, 0);
            else if (k.equals("mod")) {
                String[] parts = v.split("\\|", -1);
                if (parts.length >= 6) {
                    MultiEcuScan.Status st = MultiEcuScan.Status.NO_REPLY;
                    try { st = MultiEcuScan.Status.valueOf(parts[3]); } catch (IllegalArgumentException ignored) {}
                    List<String> codes = new ArrayList<>();
                    if (!parts[5].isEmpty()) {
                        for (String c : parts[5].split(",")) {
                            if (!c.trim().isEmpty()) codes.add(c.trim());
                        }
                    }
                    mods.add(new ModuleRecord(parts[0], parts[1], parts[2], st, parts[4], codes));
                }
            }
        }
        if (id.isEmpty() && ts.isEmpty()) return null;
        return new Record(id, kind, ts, savedAt, profile, responded, unscanned, totalDtcs,
                incomplete, headline, mods, freezeDtc, readyCount, incompleteMon);
    }

    private static void pruneOld(File dir, int maxKeep) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= maxKeep) return;
        List<File> dch = new ArrayList<>();
        for (File f : files) {
            if (f.isFile() && f.getName().endsWith(EXT)) dch.add(f);
        }
        if (dch.size() <= maxKeep) return;
        Collections.sort(dch, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        for (int i = maxKeep; i < dch.size(); i++) {
            dch.get(i).delete();
        }
    }

    private static String readUtf8(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String sanitizeFileName(String s) {
        if (s == null || s.isEmpty()) return "scan";
        return s.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\n', ' ').replace('\r', ' ').trim();
    }

    private static String escPipe(String s) {
        return clean(s).replace('|', '/');
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return def; }
    }

    private static long parseLong(String s, long def) {
        try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return def; }
    }
}
