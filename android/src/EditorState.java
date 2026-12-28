package app.asx.adaptercheck;

import app.asx.adaptercheck.VehicleCheck.Mode;
import java.util.Arrays;

/**
 * Pure-JVM holder for the active ETACS capture, staged edits, backup-export flags,
 * and strict provenance/merge rules across offline loads and live vehicle writes (#17, #20, #21, #22, #25, #26).
 */
final class EditorState {
    static final class ApplyResult {
        final boolean invalidatedBaseline;
        final boolean preservedOtherBankEdits;
        final boolean droppedUnrelatedVariant;
        final byte[] unappliedCustomStaged;
        final byte[] unappliedCustomBaseline;

        ApplyResult(boolean invalidatedBaseline, boolean preservedOtherBankEdits,
                    boolean droppedUnrelatedVariant, byte[] unappliedCustomStaged,
                    byte[] unappliedCustomBaseline) {
            this.invalidatedBaseline = invalidatedBaseline;
            this.preservedOtherBankEdits = preservedOtherBankEdits;
            this.droppedUnrelatedVariant = droppedUnrelatedVariant;
            this.unappliedCustomStaged = unappliedCustomStaged == null ? null
                    : Arrays.copyOf(unappliedCustomStaged, unappliedCustomStaged.length);
            this.unappliedCustomBaseline = unappliedCustomBaseline == null ? null
                    : Arrays.copyOf(unappliedCustomBaseline, unappliedCustomBaseline.length);
        }

        boolean hasUnappliedCustomEdits() {
            return unappliedCustomStaged != null && unappliedCustomStaged.length > 0;
        }
    }

    Etacs.Capture activeCapture;
    boolean liveSessionCapture;
    boolean exportedKon;
    boolean exportedCuf;
    String captureAdapterAddress = "";
    byte[] stagedCustom = new byte[0];
    byte[] stagedVariant = new byte[0];

    void loadCapture(Etacs.Capture cap, boolean isLive, boolean resetBackupFlags) {
        loadCapture(cap, isLive, resetBackupFlags, "");
    }

    void loadCapture(Etacs.Capture cap, boolean isLive, boolean resetBackupFlags, String adapterAddress) {
        activeCapture = cap;
        liveSessionCapture = isLive && cap != null && cap.fromLive && cap.integrityValid;
        captureAdapterAddress = liveSessionCapture && adapterAddress != null ? adapterAddress.trim() : "";
        if (resetBackupFlags) {
            exportedKon = false;
            exportedCuf = false;
        }
        stagedCustom = (cap != null && cap.hasCustom())
                ? Arrays.copyOf(cap.customData, cap.customData.length) : new byte[0];
        stagedVariant = (cap != null && cap.hasVariant())
                ? Arrays.copyOf(cap.variantData, cap.variantData.length) : new byte[0];
    }

    void setCaptureAdapterAddress(String adapterAddress) {
        this.captureAdapterAddress = (liveSessionCapture && adapterAddress != null) ? adapterAddress.trim() : "";
    }

    /**
     * Invalidates direct-write eligibility and backup flags when the user switches to a different
     * Bluetooth adapter (#125), preventing staged edits from one vehicle from targeting another.
     */
    boolean onAdapterSelected(String newAdapterAddress) {
        if (!liveSessionCapture) return false;
        String next = newAdapterAddress == null ? "" : newAdapterAddress.trim();
        if (captureAdapterAddress.isEmpty()) {
            // Live capture without recorded adapter address: conservatively invalidate on explicit adapter switch
            if (!next.isEmpty()) {
                liveSessionCapture = false;
                exportedKon = false;
                exportedCuf = false;
                return true;
            }
            return false;
        }
        if (!captureAdapterAddress.equalsIgnoreCase(next)) {
            liveSessionCapture = false;
            captureAdapterAddress = "";
            exportedKon = false;
            exportedCuf = false;
            return true;
        }
        return false;
    }

    void resetStaged() {
        if (activeCapture == null) {
            stagedCustom = new byte[0];
            stagedVariant = new byte[0];
            return;
        }
        stagedCustom = activeCapture.hasCustom()
                ? Arrays.copyOf(activeCapture.customData, activeCapture.customData.length) : new byte[0];
        stagedVariant = activeCapture.hasVariant()
                ? Arrays.copyOf(activeCapture.variantData, activeCapture.variantData.length) : new byte[0];
    }

    boolean hasCoding() {
        return activeCapture != null && activeCapture.hasCoding();
    }

    boolean isDamagedCapture() {
        return activeCapture != null && !activeCapture.integrityValid;
    }

    boolean canEditOffline() {
        return activeCapture != null && activeCapture.hasCoding()
                && activeCapture.integrityValid && activeCapture.hasKnownSupportedPart();
    }

    boolean canExportCoding() {
        return activeCapture != null && activeCapture.hasCoding()
                && activeCapture.integrityValid && activeCapture.hasKnownSupportedPart();
    }

    boolean canDirectWrite(EtacsCatalog.Bank bank) {
        if (!liveSessionCapture || activeCapture == null) return false;
        if (!activeCapture.fromLive || !activeCapture.integrityValid || !activeCapture.hasKnownSupportedPart()) {
            return false;
        }
        return bank == EtacsCatalog.Bank.VARIANT ? activeCapture.hasVariant() : activeCapture.hasCustom();
    }

    boolean canDirectWriteForAdapter(EtacsCatalog.Bank bank, String selectedAdapterAddress) {
        if (!canDirectWrite(bank)) return false;
        if (!captureAdapterAddress.isEmpty()) {
            String sel = selectedAdapterAddress == null ? "" : selectedAdapterAddress.trim();
            if (!captureAdapterAddress.equalsIgnoreCase(sel)) return false;
        }
        return true;
    }

    static boolean canRestoreRecord(CodingFile.Record rec) {
        return rec != null && rec.crcValid && rec.copiesMatch
                && !rec.part.isEmpty() && EtacsCatalog.supportsPart(rec.part);
    }

    boolean hasCustomEdits() {
        return activeCapture != null && activeCapture.hasCustom()
                && stagedCustom.length == activeCapture.customData.length
                && !Arrays.equals(activeCapture.customData, stagedCustom);
    }

    boolean hasVariantEdits() {
        return activeCapture != null && activeCapture.hasVariant()
                && stagedVariant.length == activeCapture.variantData.length
                && !Arrays.equals(activeCapture.variantData, stagedVariant);
    }

    /**
     * Strict identity equivalence between two live captures from the same vehicle/ECU (#25, #125).
     * Offline captures, unknown/unsupported parts, differing parts, differing/vanished software,
     * or differing/one-sided VINs never match.
     */
    static boolean sameLiveVehicle(Etacs.Capture prev, Etacs.Capture next) {
        if (prev == null || next == null) return false;
        if (!prev.fromLive || !next.fromLive) return false;
        if (!prev.integrityValid || !next.integrityValid) return false;
        if (!prev.hasKnownSupportedPart() || !next.hasKnownSupportedPart()) return false;
        if (!prev.part.equalsIgnoreCase(next.part)) return false;
        if (!prev.vin.equalsIgnoreCase(next.vin)) return false;
        if (!prev.software.isEmpty() && !prev.software.equalsIgnoreCase(next.software)) {
            return false;
        }
        return true;
    }

    /**
     * Applies the result of a live session (read or write) while enforcing:
     * - #17/#22: uncertain or failed-without-readback writes invalidate the live baseline
     * - #25/#125: Custom writes only preserve previous Variant bytes & backup flags for the same live vehicle
     * - #26: writing one bank preserves staged edits in the other bank when still valid, or surfaces unapplied edits explicitly
     * - #65: confirmed preflight refusal before touching ETACS preserves baseline and staged edits
     */
    ApplyResult applySessionResult(Mode mode, Etacs.Capture cap, Etacs.WriteOutcome outcome, boolean transportConnected) {
        return applySessionResult(mode, cap, outcome, transportConnected, false, "");
    }

    ApplyResult applySessionResult(Mode mode, Etacs.Capture cap, Etacs.WriteOutcome outcome,
                                   boolean transportConnected, boolean preflightRefused) {
        return applySessionResult(mode, cap, outcome, transportConnected, preflightRefused, "");
    }

    ApplyResult applySessionResult(Mode mode, Etacs.Capture cap, Etacs.WriteOutcome outcome,
                                   boolean transportConnected, boolean preflightRefused, String adapterAddress) {
        boolean isCodingWrite = mode == Mode.WRITE_CUSTOM || mode == Mode.WRITE_VARIANT;
        if (!isCodingWrite) {
            if (cap != null && cap.hasCoding()) {
                loadCapture(cap, true, true, adapterAddress);
            }
            return new ApplyResult(false, false, false, null, null);
        }

        // Confirmed preflight refusal (e.g. battery voltage < 11.5 V, engine running) before any write started (#65):
        // preserve existing baseline and staged edits so the user can fix the condition and retry.
        if (preflightRefused && outcome == null && cap == null) {
            return new ApplyResult(false, false, false, null, null);
        }

        // Uncertain write or mid-write disconnect/force-cancel without confirmed read-back (#17, #22, #24):
        // invalidate baseline so stale or target bytes are never treated as live ECU state.
        boolean uncertainOutcome = outcome != null && !outcome.ok && (outcome.uncertain || (outcome.wrote && outcome.updatedCapture == null));
        boolean droppedMidWrite = transportConnected && outcome == null && cap == null;
        if (uncertainOutcome || droppedMidWrite) {
            loadCapture(null, false, true);
            return new ApplyResult(true, false, false, null, null);
        }

        if (cap == null || !cap.hasCoding()) {
            // Pre-write gate rejection (e.g., backup blocked, SecurityAccess denied) before any ECU write:
            // keep existing baseline and staged edits intact so the user can correct the condition and retry.
            return new ApplyResult(false, false, false, null, null);
        }

        Etacs.Capture prev = activeCapture;
        boolean prevLive = liveSessionCapture;
        String prevAdapter = captureAdapterAddress;
        String nextAdapter = (adapterAddress != null && !adapterAddress.trim().isEmpty())
                ? adapterAddress.trim() : (prevLive ? prevAdapter : "");
        byte[] prevStagedCus = Arrays.copyOf(stagedCustom, stagedCustom.length);
        byte[] prevStagedVar = Arrays.copyOf(stagedVariant, stagedVariant.length);
        boolean hadCusEdits = hasCustomEdits();
        boolean hadVarEdits = hasVariantEdits();
        boolean sameVehicle = prevLive && sameLiveVehicle(prev, cap);

        if (mode == Mode.WRITE_CUSTOM) {
            boolean droppedVariant = false;
            boolean preservedVariantEdits = false;
            Etacs.Capture merged = cap;
            if (prev != null && prev.hasVariant() && !cap.hasVariant()) {
                if (sameVehicle) {
                    merged = new Etacs.Capture(
                            cap.part, cap.software, cap.diagVersion, cap.vin,
                            prev.variantData, prev.variantTrailer,
                            cap.customData, cap.dtcs, cap.sourceLabel,
                            cap.integrityValid, true);
                } else {
                    droppedVariant = true;
                }
            }
            loadCapture(merged, true, !sameVehicle, nextAdapter);
            if (sameVehicle && hadVarEdits && merged.hasVariant() && prevStagedVar.length == merged.variantData.length) {
                stagedVariant = Arrays.copyOf(prevStagedVar, prevStagedVar.length);
                preservedVariantEdits = true;
            }
            return new ApplyResult(false, preservedVariantEdits, droppedVariant, null, null);
        }

        // Mode.WRITE_VARIANT
        boolean wrote = outcome == null || outcome.wrote;
        Etacs.Capture merged = cap;
        if (!wrote && sameVehicle && prev != null && prev.hasCustom() && !cap.hasCustom()) {
            // No-op or pre-write drift abort never modified or rebooted ETACS, so same-vehicle Custom baseline is still valid.
            merged = new Etacs.Capture(
                    cap.part, cap.software, cap.diagVersion, cap.vin,
                    cap.variantData, cap.variantTrailer,
                    prev.customData, cap.dtcs, cap.sourceLabel,
                    cap.integrityValid, true);
        }

        loadCapture(merged, true, !sameVehicle, nextAdapter);

        if (sameVehicle && hadCusEdits && prev != null && prev.hasCustom()) {
            if (merged.hasCustom()
                    && Arrays.equals(merged.customData, prev.customData)
                    && prevStagedCus.length == merged.customData.length) {
                stagedCustom = Arrays.copyOf(prevStagedCus, prevStagedCus.length);
                return new ApplyResult(false, true, false, null, null);
            }
            // Post-reboot Custom changed/reset (or was unavailable): do NOT silently discard staged Custom edits (#26).
            return new ApplyResult(false, false, false, prevStagedCus, prev.customData);
        }

        return new ApplyResult(false, false, false, null, null);
    }
}
