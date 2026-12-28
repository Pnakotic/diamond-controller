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
