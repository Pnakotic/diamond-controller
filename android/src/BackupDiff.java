package app.asx.adaptercheck;

import java.util.*;

/**
 * Pure-JVM interactive ETACS backup diff & selective setting cherry-picker.
 * Compares the currently staged Custom/Variant bytes against any valid backup from BackupLibrary
 * and allows staging individual settings without restoring an entire coding bank.
 */
final class BackupDiff {
    static final class FieldDiff {
        final EtacsCatalog.Field field;
        final int currentCode;
        final String currentLabel;
        final int backupCode;
        final String backupLabel;
        final boolean applicable;
        final String skipReason;

        FieldDiff(EtacsCatalog.Field field, int currentCode, String currentLabel,
                  int backupCode, String backupLabel, boolean applicable, String skipReason) {
            this.field = field;
            this.currentCode = currentCode;
            this.currentLabel = currentLabel;
            this.backupCode = backupCode;
            this.backupLabel = backupLabel;
            this.applicable = applicable;
            this.skipReason = skipReason == null ? "" : skipReason;
        }

        String summaryLine() {
            String line = field.name + ": " + currentLabel + " → " + backupLabel;
            if (!applicable && !skipReason.isEmpty()) {
                line += " (" + skipReason + ")";
            }
            return line;
        }
    }

    static final class ApplyOutcome {
        final int applied;
        final int skipped;
        final List<String> appliedNames;

        ApplyOutcome(int applied, int skipped, List<String> appliedNames) {
            this.applied = applied;
            this.skipped = skipped;
            this.appliedNames = Collections.unmodifiableList(appliedNames);
        }
    }

    private BackupDiff() {}

    /**
     * Computes all decoded ETACS catalog fields that differ between {@code currentBytes} and {@code backupBytes}.
     * Marks settings as non-applicable if the current value or backup target is "Cannot select" (0x0F on 4-bit fields)
     * or if the backup code is outside the catalog's known option codes.
     */
    static List<FieldDiff> diff(EtacsCatalog.Bank bank, byte[] currentBytes, byte[] backupBytes) {
        if (bank == null || currentBytes == null || backupBytes == null) return Collections.emptyList();
        EtacsCatalog.Field[] fields = EtacsCatalog.fieldsFor(bank);
        List<FieldDiff> diffs = new ArrayList<>();
        for (EtacsCatalog.Field f : fields) {
            if (!f.fits(currentBytes) || !f.fits(backupBytes)) continue;
            int cur = f.readCode(currentBytes);
            int bak = f.readCode(backupBytes);
            if (cur == bak) continue;
            String curLabel = f.labelFor(cur);
            String bakLabel = f.labelFor(bak);
            boolean applicable = true;
            String reason = "";
            if (isCannotSelect(f, cur)) {
                applicable = false;
                reason = "current is Cannot select";
            } else if (isCannotSelect(f, bak)) {
                applicable = false;
                reason = "backup is Cannot select";
            } else if (!hasOptionCode(f, bak)) {
                applicable = false;
                reason = "unrecognized option code";
            }
            diffs.add(new FieldDiff(f, cur, curLabel, bak, bakLabel, applicable, reason));
        }
        return diffs;
    }

    /**
     * Applies a selected subset of {@link FieldDiff} entries onto {@code stagedBytes} in place.
     * Refuses to write non-applicable entries.
     */
    static ApplyOutcome applySelected(List<FieldDiff> selected, byte[] stagedBytes) {
        if (selected == null || stagedBytes == null) {
            return new ApplyOutcome(0, 0, Collections.emptyList());
        }
        int applied = 0;
        int skipped = 0;
        List<String> names = new ArrayList<>();
        for (FieldDiff d : selected) {
            if (d == null || !d.applicable || !d.field.fits(stagedBytes)) {
                skipped++;
                continue;
            }
            int cur = d.field.readCode(stagedBytes);
            if (cur == d.backupCode) continue;
            d.field.writeCode(stagedBytes, d.backupCode);
            applied++;
            names.add(d.field.name);
        }
        return new ApplyOutcome(applied, skipped, names);
    }

    /**
     * Formats a direct setting-level and raw-byte comparison between two verified BackupLibrary entries
     * of the same coding bank without loading either into the active editor.
     */
    static String formatBackupComparison(BackupLibrary.Entry a, BackupLibrary.Entry b) {
        if (a == null || b == null) throw new IllegalArgumentException("Both backups are required.");
        if (!a.valid || !b.valid) throw new IllegalArgumentException("Both backups must pass CRC and copy integrity checks.");
        if (a.bank != b.bank) throw new IllegalArgumentException("Cannot compare Variant (.kon) with Custom (.cuf).");
        StringBuilder sb = new StringBuilder();
        sb.append("Direct Backup Comparison · ")
          .append(a.bank == EtacsCatalog.Bank.VARIANT ? "Variant (.kon)" : "Custom (.cuf)").append('\n');
        sb.append("File A · ").append(a.fileName);
        if (!a.part.isEmpty()) sb.append(" · ").append(a.part);
        sb.append(" (").append(a.codingBytes.length).append(" B, CRC ").append(a.crc).append(")\n");
        sb.append("File B · ").append(b.fileName);
        if (!b.part.isEmpty()) sb.append(" · ").append(b.part);
        sb.append(" (").append(b.codingBytes.length).append(" B, CRC ").append(b.crc).append(")\n");
        if (!a.part.isEmpty() && !b.part.isEmpty() && !a.part.equalsIgnoreCase(b.part)) {
            sb.append("Warning · Different ETACS part numbers (").append(a.part).append(" vs ").append(b.part)
              .append(") — for comparison only; never cross-restore between different ETACS parts.\n");
        }

        int minLen = Math.min(a.codingBytes.length, b.codingBytes.length);
        int rawDiffs = Math.abs(a.codingBytes.length - b.codingBytes.length);
        for (int i = 0; i < minLen; i++) {
            if (a.codingBytes[i] != b.codingBytes[i]) rawDiffs++;
        }
        List<FieldDiff> diffs = diff(a.bank, a.codingBytes, b.codingBytes);
        if (rawDiffs == 0) {
            sb.append("\nAll ").append(a.codingBytes.length).append(" coding bytes are identical.");
            return sb.toString();
        }
        sb.append("\nSummary · ").append(diffs.size()).append(diffs.size() == 1 ? " decoded setting differs" : " decoded settings differ")
          .append(" · ").append(rawDiffs).append(rawDiffs == 1 ? " raw byte differs" : " raw bytes differ").append('\n');
        if (!diffs.isEmpty()) {
            sb.append("\n=== Decoded Setting Changes (A → B) ===");
            for (FieldDiff d : diffs) {
                sb.append("\n• ").append(d.summaryLine());
            }
        }
        if (a.codingBytes.length == b.codingBytes.length) {
            sb.append("\n\n=== Raw Byte Changes ===");
            for (int i = 0; i < minLen; i++) {
                int va = a.codingBytes[i] & 0xFF;
                int vb = b.codingBytes[i] & 0xFF;
                if (va != vb) {
                    sb.append(String.format(Locale.ROOT, "\nB%d  %02X → %02X  (XOR %02X)", i, va, vb, va ^ vb));
                }
            }
        } else {
            sb.append("\n\nPayload lengths differ (").append(a.codingBytes.length)
              .append(" vs ").append(b.codingBytes.length).append(" bytes).");
        }
        return sb.toString();
    }

    /**
     * Formats the text report for Copy / Save. When a standalone direct backup-to-backup comparison
     * is displayed on the Summary tab, binds the exported report strictly to that comparison without
     * appending unrelated active editor captures or staged edits (#78).
     */
    static String formatReportExport(String version, String started, String reportStatus,
                                     String summaryText, String standaloneComparison,
                                     boolean showingSummaryTab,
                                     Etacs.Capture activeCapture,
                                     byte[] stagedCustom, byte[] stagedVariant) {
        StringBuilder sb = new StringBuilder();
        sb.append("Diamond Controller ").append(version == null ? "" : version)
          .append("\nStarted ").append(started == null ? "" : started)
          .append("\n").append(reportStatus == null ? "" : reportStatus);
        if (standaloneComparison != null && !standaloneComparison.isEmpty() && showingSummaryTab) {
            sb.append("\n").append(standaloneComparison);
            return sb.toString();
        }
        sb.append("\n").append(summaryText == null ? "" : summaryText);
        if (activeCapture != null && activeCapture.hasCustom()) {
            byte[] effCustom = (stagedCustom != null && stagedCustom.length == activeCapture.customData.length)
                    ? stagedCustom : activeCapture.customData;
            boolean edited = !Arrays.equals(activeCapture.customData, effCustom);
            sb.append(edited ? "\n\n=== Decoded Custom (STAGED EDITS — not yet written) ===\n"
                             : "\n\n=== Decoded Custom ===\n");
            if (edited) {
                sb.append(EtacsCatalog.formatDiff(EtacsCatalog.Bank.CUSTOM, activeCapture.customData, effCustom))
                  .append("\n\n");
            }
            sb.append(EtacsCatalog.formatDecoded(EtacsCatalog.Bank.CUSTOM, effCustom, ""));
        }
        if (activeCapture != null && activeCapture.hasVariant()) {
            byte[] effVariant = (stagedVariant != null && stagedVariant.length == activeCapture.variantData.length)
                    ? stagedVariant : activeCapture.variantData;
            boolean edited = !Arrays.equals(activeCapture.variantData, effVariant);
            sb.append(edited ? "\n\n=== Decoded Variant (STAGED EDITS — not yet written) ===\n"
                             : "\n\n=== Decoded Variant ===\n");
            if (edited) {
                sb.append(EtacsCatalog.formatDiff(EtacsCatalog.Bank.VARIANT, activeCapture.variantData, effVariant))
                  .append("\n\n");
            }
            sb.append(EtacsCatalog.formatDecoded(EtacsCatalog.Bank.VARIANT, effVariant, ""));
        }
        return sb.toString();
    }

    private static boolean isCannotSelect(EtacsCatalog.Field f, int code) {
        String label = f.labelFor(code);
        return label != null && label.toLowerCase(Locale.ROOT).contains("cannot select");
    }

    private static boolean hasOptionCode(EtacsCatalog.Field f, int code) {
        for (int c : f.codes) {
            if (c == code) return true;
        }
        return false;
    }
}
