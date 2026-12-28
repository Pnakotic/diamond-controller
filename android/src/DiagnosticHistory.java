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
        final List<String> dtcCodes; // displayCode() values (optionally tagged with @stored/@pending/@permanent for OBD)
        final String modeCoverage;   // e.g. "03=OK,07=INVALID,0A=UNAVAILABLE" for OBD Engine (#64)

        ModuleRecord(String name, String txId, String rxId, MultiEcuScan.Status status,
                     String partNumber, List<String> dtcCodes) {
            this(name, txId, rxId, status, partNumber, dtcCodes, "");
        }

        ModuleRecord(String name, String txId, String rxId, MultiEcuScan.Status status,
                     String partNumber, List<String> dtcCodes, String modeCoverage) {
            this.name = name == null ? "" : name;
            this.txId = txId == null ? "" : txId;
            this.rxId = rxId == null ? "" : rxId;
            this.status = status == null ? MultiEcuScan.Status.NO_REPLY : status;
            this.partNumber = partNumber == null ? "" : partNumber;
            this.dtcCodes = dtcCodes == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(dtcCodes));
            this.modeCoverage = modeCoverage == null ? "" : modeCoverage;
        }
    }

    enum IdentityMatch { CONFIRMED_SAME, AMBIGUOUS, DIFFERENT }

    static final class Record {
        final String id;
        final Kind kind;
        final String timestamp;
        final long savedAtMs;
        final String profileKey;
        final String vehicleId;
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
            this(id, kind, timestamp, savedAtMs, profileKey, "", respondedCount, unscannedCount,
                    totalDtcs, incomplete, headline, modules, freezeDtc, readyCount, incompleteMonitors);
        }

        Record(String id, Kind kind, String timestamp, long savedAtMs, String profileKey, String vehicleId,
               int respondedCount, int unscannedCount, int totalDtcs, boolean incomplete,
               String headline, List<ModuleRecord> modules,
               String freezeDtc, int readyCount, int incompleteMonitors) {
            this.id = id == null ? "" : id;
            this.kind = kind == null ? Kind.HEALTH : kind;
            this.timestamp = timestamp == null ? "" : timestamp;
            this.savedAtMs = savedAtMs;
            this.profileKey = (profileKey == null || profileKey.isEmpty()) ? "OBD Vehicle" : profileKey;
            this.vehicleId = vehicleId == null ? "" : vehicleId.trim();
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
        final IdentityMatch identityMatch;
        final boolean differentProfiles;
        final boolean ambiguousIdentity;
        final List<String> newFaults;
        final List<String> recurringFaults;
        final List<String> resolvedFaults;
        final List<String> coverageNotes;
        final String text;

        DiffResult(Record older, Record newer, IdentityMatch identityMatch,
                   List<String> newFaults, List<String> recurringFaults,
                   List<String> resolvedFaults, List<String> coverageNotes) {
            this.older = older;
            this.newer = newer;
            this.identityMatch = identityMatch == null ? IdentityMatch.AMBIGUOUS : identityMatch;
            this.differentProfiles = this.identityMatch != IdentityMatch.CONFIRMED_SAME;
            this.ambiguousIdentity = this.identityMatch == IdentityMatch.AMBIGUOUS;
            this.newFaults = Collections.unmodifiableList(new ArrayList<>(newFaults));
            this.recurringFaults = Collections.unmodifiableList(new ArrayList<>(recurringFaults));
            this.resolvedFaults = Collections.unmodifiableList(new ArrayList<>(resolvedFaults));
            this.coverageNotes = Collections.unmodifiableList(new ArrayList<>(coverageNotes));
            this.text = formatDiff();
        }

        private String formatDiff() {
            StringBuilder sb = new StringBuilder();
            if (identityMatch == IdentityMatch.DIFFERENT) {
                sb.append("Cross-Vehicle Diagnostic Comparison (Different Profiles)\n");
                sb.append("Vehicle A · ").append(older.profileKey).append(" · ").append(older.timestamp)
                  .append(" (").append(older.headline).append(")\n");
                sb.append("Vehicle B · ").append(newer.profileKey).append(" · ").append(newer.timestamp)
                  .append(" (").append(newer.headline).append(")\n");
                sb.append("Note · These scans belong to different vehicles; differences do not indicate repairs or regressions.\n");
            } else if (identityMatch == IdentityMatch.AMBIGUOUS) {
                sb.append("Diagnostic Comparison (Unconfirmed Vehicle Identity)\n");
                sb.append("Scan A · ").append(older.profileKey).append(" · ").append(older.timestamp)
                  .append(" (").append(older.headline).append(")\n");
                sb.append("Scan B · ").append(newer.profileKey).append(" · ").append(newer.timestamp)
                  .append(" (").append(newer.headline).append(")\n");
                sb.append("Note · Vehicle identity could not be uniquely confirmed across both scans (part-only, missing VIN, or conflicting identifiers). Showing neutral differences rather than new/resolved faults.\n");
            } else {
                sb.append("Diagnostic Scan Comparison\n");
                sb.append("Vehicle · ").append(newer.profileKey).append('\n');
                sb.append("Older  · ").append(older.timestamp).append(" (").append(older.headline).append(")\n");
                sb.append("Newer  · ").append(newer.timestamp).append(" (").append(newer.headline).append(")\n");
            }

            if (newFaults.isEmpty() && recurringFaults.isEmpty() && resolvedFaults.isEmpty() && coverageNotes.isEmpty()) {
                if (identityMatch == IdentityMatch.DIFFERENT) {
                    sb.append("\nNo fault differences — both vehicles are clean across comparable modules.");
                } else if (identityMatch == IdentityMatch.AMBIGUOUS) {
                    sb.append("\nNo fault differences — both scans are clean across comparable modules.");
                } else {
                    sb.append("\nNo fault changes — both scans are clean across comparable modules.");
                }
                return sb.toString();
            }

            if (identityMatch == IdentityMatch.DIFFERENT) {
                sb.append("\nSummary · ").append(newFaults.size()).append(" only in Vehicle B · ")
                  .append(recurringFaults.size()).append(" in both · ")
                  .append(resolvedFaults.size()).append(" only in Vehicle A");
            } else if (identityMatch == IdentityMatch.AMBIGUOUS) {
                sb.append("\nSummary · ").append(newFaults.size()).append(" only in Scan B · ")
                  .append(recurringFaults.size()).append(" in both · ")
                  .append(resolvedFaults.size()).append(" only in Scan A");
            } else {
                sb.append("\nSummary · ").append(newFaults.size()).append(" new · ")
                  .append(recurringFaults.size()).append(" recurring · ")
                  .append(resolvedFaults.size()).append(" resolved");
            }

            if (!newFaults.isEmpty()) {
                if (identityMatch == IdentityMatch.DIFFERENT) {
                    sb.append("\n\n=== ONLY IN VEHICLE B (").append(newer.profileKey).append(") ===");
                } else if (identityMatch == IdentityMatch.AMBIGUOUS) {
                    sb.append("\n\n=== ONLY IN SCAN B (").append(newer.profileKey).append(") ===");
                } else {
                    sb.append("\n\n=== NEW FAULTS ===");
                }
                for (String s : newFaults) sb.append("\n+ ").append(s);
            }
            if (!recurringFaults.isEmpty()) {
                if (identityMatch == IdentityMatch.DIFFERENT) {
                    sb.append("\n\n=== IN BOTH VEHICLES ===");
                } else if (identityMatch == IdentityMatch.AMBIGUOUS) {
                    sb.append("\n\n=== IN BOTH SCANS ===");
                } else {
                    sb.append("\n\n=== RECURRING FAULTS ===");
                }
                for (String s : recurringFaults) sb.append("\n= ").append(s);
            }
            if (!resolvedFaults.isEmpty()) {
                if (identityMatch == IdentityMatch.DIFFERENT) {
                    sb.append("\n\n=== ONLY IN VEHICLE A (").append(older.profileKey).append(") ===");
                } else if (identityMatch == IdentityMatch.AMBIGUOUS) {
                    sb.append("\n\n=== ONLY IN SCAN A (").append(older.profileKey).append(") ===");
                } else {
                    sb.append("\n\n=== RESOLVED FAULTS ===");
                }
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

    /**
     * Derives a non-reversible truncated SHA-256 fingerprint from a full 17-char VIN so distinct
     * vehicles sharing an ETACS part or masked VIN prefix are never merged, while raw VINs are
     * never persisted or exported (#77).
     */
    static String vehicleIdFromVin(String vin) {
        if (vin == null) return "";
        String t = vin.trim().toUpperCase(Locale.ROOT);
        if (t.length() != 17 || !t.matches("[A-HJ-NPR-Z0-9]{17}")) return "";
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(("dc-vehicle-id-v1:" + t).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("vin:");
            for (int i = 0; i < 8; i++) {
                hex.append(String.format(Locale.ROOT, "%02x", hash[i] & 0xFF));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            return "";
        }
    }

    private static String extractEtacsPart(Record r) {
        if (r == null) return "";
        for (ModuleRecord m : r.modules) {
            if (m.name.startsWith("ETACS") && !m.partNumber.isEmpty()) {
                return m.partNumber.trim().toUpperCase(Locale.ROOT);
            }
        }
        String pk = r.profileKey == null ? "" : r.profileKey.trim();
        if (pk.startsWith("ETACS ")) return pk.substring(6).trim().toUpperCase(Locale.ROOT);
        int dot = pk.indexOf(" · ");
        if (dot > 0) return pk.substring(0, dot).trim().toUpperCase(Locale.ROOT);
        return "";
    }

    private static String extractMaskedVinTag(Record r) {
        if (r == null || r.profileKey == null) return "";
        String pk = r.profileKey.trim();
        int dot = pk.indexOf(" · ");
        String cand = dot >= 0 ? pk.substring(dot + 3).trim() : pk;
        return cand.contains("*") ? cand.toUpperCase(Locale.ROOT) : "";
    }

    static IdentityMatch matchIdentity(Record a, Record b) {
        if (a == null || b == null) return IdentityMatch.AMBIGUOUS;
        String partA = extractEtacsPart(a);
        String partB = extractEtacsPart(b);
        boolean partsConflict = !partA.isEmpty() && !partB.isEmpty() && !partA.equalsIgnoreCase(partB);

        if (!a.vehicleId.isEmpty() && !b.vehicleId.isEmpty()) {
            if (!a.vehicleId.equals(b.vehicleId)) return IdentityMatch.DIFFERENT;
            if (partsConflict) return IdentityMatch.AMBIGUOUS;
            return IdentityMatch.CONFIRMED_SAME;
        }
        if (partsConflict) return IdentityMatch.DIFFERENT;
        String vinA = extractMaskedVinTag(a);
        String vinB = extractMaskedVinTag(b);
        if (!vinA.isEmpty() && !vinB.isEmpty() && !vinA.equals(vinB)) {
            return IdentityMatch.DIFFERENT;
        }
        // Part-only, missing VIN, or one-sided VIN records cannot uniquely confirm the same vehicle (#77).
        return IdentityMatch.AMBIGUOUS;
    }

    static boolean sameVehicleProfile(Record a, Record b) {
        return matchIdentity(a, b) == IdentityMatch.CONFIRMED_SAME;
    }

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

    static Record fromHealthReport(MultiEcuScan.Report report, String vinOrMasked, long nowMs) {
        return fromHealthReport(report, vinOrMasked, vehicleIdFromVin(vinOrMasked), nowMs);
    }

    static Record fromHealthReport(MultiEcuScan.Report report, String vinOrMasked, String vehicleId, long nowMs) {
        if (report == null) return null;
        List<ModuleRecord> mods = new ArrayList<>();
        for (MultiEcuScan.ModuleResult m : report.modules) {
            List<String> codes = new ArrayList<>();
            boolean tagObdMode = !m.modeCoverage.isEmpty();
            for (EtacsDtc.Entry e : m.dtcs) {
                if (tagObdMode && e.stateLabel != null && !e.stateLabel.isEmpty()) {
                    codes.add(e.displayCode() + "@" + e.stateLabel.toLowerCase(Locale.ROOT));
                } else {
                    codes.add(e.displayCode());
                }
            }
            mods.add(new ModuleRecord(m.name, m.txId, m.rxId, m.status, m.partNumber, codes, m.modeCoverage));
        }
        String id = PREFIX + nowMs + "-health";
        String resolvedVehicleId = (vehicleId != null && !vehicleId.trim().isEmpty())
                ? vehicleId.trim() : vehicleIdFromVin(vinOrMasked);
        return new Record(id, Kind.HEALTH, report.timestamp, nowMs,
                deriveProfileKey(report, vinOrMasked), resolvedVehicleId,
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

    static List<Record> filterByProfile(List<Record> records, String profileKey) {
        List<Record> out = new ArrayList<>();
        if (records == null || profileKey == null || profileKey.isEmpty()) return out;
        for (Record r : records) {
            if (profileKey.equalsIgnoreCase(r.profileKey)) out.add(r);
        }
        return out;
    }

    /**
     * Compares two HEALTH scan records honestly:
     * - #45: Reports coverage differences whenever either scan has ERROR/SETUP_ERROR or a module is
     *   missing/NO_REPLY on one side (skipping only modules that were NO_REPLY in both scans).
     * - #64: Compares OBD Mode 03/07/0A independently using persisted modeCoverage and per-code mode tags,
     *   so a malformed/unavailable pending or permanent read never falsely marks codes resolved or new.
     * - #69: Flags cross-profile comparisons with neutral two-vehicle wording instead of attributing resolutions.
     */
    static DiffResult compareHealth(Record older, Record newer) {
        if (older == null || newer == null) {
            throw new IllegalArgumentException("Two health scan records are required.");
        }
        IdentityMatch idMatch = matchIdentity(older, newer);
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

            // Skip only modules that were mutually absent (NO_REPLY in both scans) (#45).
            if (om != null && nm != null
                    && om.status == MultiEcuScan.Status.NO_REPLY
                    && nm.status == MultiEcuScan.Status.NO_REPLY) {
                continue;
            }

            boolean oldReadable = om != null && (om.status == MultiEcuScan.Status.OK || om.status == MultiEcuScan.Status.FAULT);
            boolean newReadable = nm != null && (nm.status == MultiEcuScan.Status.OK || nm.status == MultiEcuScan.Status.FAULT);

            if (!oldReadable || !newReadable) {
                String oState = om == null ? "not in scan" : om.status.name();
                String nState = nm == null ? "not in scan" : nm.status.name();
                coverageNotes.add(modName + ": older=" + oState + ", newer=" + nState
                        + " — faults cannot be confirmed resolved or new");
                continue;
            }

            // Per-mode OBD comparison when modeCoverage metadata is present (#64).
            if (!om.modeCoverage.isEmpty() || !nm.modeCoverage.isEmpty()) {
                compareObdByMode(modName, om, nm, newFaults, recurringFaults, resolvedFaults, coverageNotes);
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
        return new DiffResult(older, newer, idMatch, newFaults, recurringFaults, resolvedFaults, coverageNotes);
    }

    private static void compareObdByMode(String modName, ModuleRecord om, ModuleRecord nm,
                                         List<String> newFaults, List<String> recurringFaults,
                                         List<String> resolvedFaults, List<String> coverageNotes) {
        Map<String, String> oldCov = parseModeCoverage(om.modeCoverage);
        Map<String, String> newCov = parseModeCoverage(nm.modeCoverage);
        String[][] modes = {
                {"03", "stored", "Mode 03 (stored)"},
                {"07", "pending", "Mode 07 (pending)"},
                {"0A", "permanent", "Mode 0A (permanent)"}
        };
        for (String[] m : modes) {
            String key = m[0];
            String tag = m[1];
            String label = m[2];
            String os = oldCov.containsKey(key) ? oldCov.get(key) : "UNKNOWN";
            String ns = newCov.containsKey(key) ? newCov.get(key) : "UNKNOWN";

            boolean oOk = "OK".equals(os);
            boolean nOk = "OK".equals(ns);
            if (!oOk || !nOk) {
                boolean bothUnsupported = "UNSUPPORTED".equals(os) && "UNSUPPORTED".equals(ns);
                if (!bothUnsupported) {
                    coverageNotes.add(modName + " " + label + ": older=" + os + ", newer=" + ns
                            + " — cannot confirm " + tag + " faults resolved or new");
                }
                continue;
            }
            Set<String> oCodes = codesForMode(om.dtcCodes, tag);
            Set<String> nCodes = codesForMode(nm.dtcCodes, tag);
            for (String code : nCodes) {
                String fl = formatFaultLabel(modName, code) + " [" + tag + "]";
                if (oCodes.contains(code)) recurringFaults.add(fl);
                else newFaults.add(fl);
            }
            for (String code : oCodes) {
                if (!nCodes.contains(code)) {
                    resolvedFaults.add(formatFaultLabel(modName, code) + " [" + tag + "]");
                }
            }
        }
    }

    private static Map<String, String> parseModeCoverage(String cov) {
        Map<String, String> map = new LinkedHashMap<>();
        if (cov == null || cov.isEmpty()) return map;
        for (String pair : cov.split(",")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && eq + 1 < pair.length()) {
                map.put(pair.substring(0, eq).trim().toUpperCase(Locale.ROOT),
                        pair.substring(eq + 1).trim().toUpperCase(Locale.ROOT));
            }
        }
        return map;
    }

    private static Set<String> codesForMode(List<String> taggedCodes, String targetTag) {
        Set<String> out = new LinkedHashSet<>();
        for (String raw : taggedCodes) {
            int at = raw.indexOf('@');
            if (at > 0) {
                String code = raw.substring(0, at);
                String tag = raw.substring(at + 1).toLowerCase(Locale.ROOT);
                if (tag.equals(targetTag)) out.add(code);
            } else if ("stored".equals(targetTag)) {
                out.add(raw);
            }
        }
        return out;
    }

    private static String formatFaultLabel(String moduleName, String rawCode) {
        int at = rawCode.indexOf('@');
        String displayCode = at > 0 ? rawCode.substring(0, at) : rawCode;
        String base = displayCode.contains("-") ? displayCode.substring(0, displayCode.indexOf('-')) : displayCode;
        return moduleName + " · " + displayCode + " — " + DtcCatalog.describe(base);
    }

    private static String serialize(Record r) {
        StringBuilder sb = new StringBuilder();
        sb.append("v=3\n");
        sb.append("id=").append(clean(r.id)).append('\n');
        sb.append("kind=").append(r.kind.name()).append('\n');
        sb.append("ts=").append(clean(r.timestamp)).append('\n');
        sb.append("savedAt=").append(r.savedAtMs).append('\n');
        sb.append("profile=").append(clean(r.profileKey)).append('\n');
        if (!r.vehicleId.isEmpty()) sb.append("vehicleId=").append(clean(r.vehicleId)).append('\n');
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
            sb.append('|').append(escPipe(m.modeCoverage)).append('\n');
        }
        return sb.toString();
    }

    static Record parse(String text) {
        if (text == null || text.isEmpty()) return null;
        String id = "", ts = "", profile = "OBD Vehicle", vehicleId = "", headline = "", freezeDtc = "";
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
            else if (k.equals("vehicleId")) vehicleId = v;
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
                    String modeCov = parts.length >= 7 ? parts[6] : "";
                    mods.add(new ModuleRecord(parts[0], parts[1], parts[2], st, parts[4], codes, modeCov));
                }
            }
        }
        if (id.isEmpty() && ts.isEmpty()) return null;
        return new Record(id, kind, ts, savedAt, profile, vehicleId, responded, unscanned, totalDtcs,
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
