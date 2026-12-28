package app.asx.adaptercheck;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Pure-JVM Complete Vehicle Inspection & Multi-ECU Health Report builder.
 * Renders 100% of available diagnostic data (Mode 09 + IPT ratios, all probed CAN modules
 * including silent/unscanned modules, Readiness metadata + Freeze Frame readings, grouped
 * Engine Sensor Snapshot + supported PID list) into Plain Text, Markdown (.md),
 * offline print-ready HTML5 (.html), and native vector PDF 1.4 (.pdf).
 * Always masks VINs and strictly escapes HTML/Markdown entities.
 */
final class InspectionReport {
    static final String APP_VERSION = "1.4.0";

    static final class SensorStatus {
        final String label;
        final int pdfTone;
        final String htmlBadgeClass;
        final boolean showTextTag;

        SensorStatus(String label, int pdfTone, String htmlBadgeClass, boolean showTextTag) {
            this.label = label;
            this.pdfTone = pdfTone;
            this.htmlBadgeClass = htmlBadgeClass;
            this.showTextTag = showTextTag;
        }
    }

    static final class Report {
        final boolean healthOnly;
        final boolean engineCodesOnly;
        final String timestamp;
        final String appVersion;
        final String adapterInfo;
        final String supportedPids;
        final String profileKey;
        final String maskedVin;
        final String vehicleId;
        final ObdVehicleInfo.Report vehicleInfo;
        final MultiEcuScan.Report health;
        final ObdReadiness.Report readiness;
        final VehicleCheck.TelemetryFrame snapshot;
        final int snapshotMeasuredCount;
        final int snapshotReceivedAdvertised;
        final int snapshotExpectedAdvertised;
        final boolean snapshotIncomplete;
        final String interruptionReason;
        final List<String> coverageGaps;
        final boolean partial;
        final String headline;
        final String text;
        final String markdown;
        final String html;

        Report(String timestamp, String appVersion, ObdVehicleInfo.Report vehicleInfo,
               MultiEcuScan.Report health, ObdReadiness.Report readiness,
               VehicleCheck.TelemetryFrame snapshot) {
            this(timestamp, appVersion, vehicleInfo, health, readiness, snapshot, -1, -1, false, "", "", "", false, "", "");
        }

        Report(String timestamp, String appVersion, ObdVehicleInfo.Report vehicleInfo,
               MultiEcuScan.Report health, ObdReadiness.Report readiness,
               VehicleCheck.TelemetryFrame snapshot,
               int snapshotReceivedAdvertised, int snapshotExpectedAdvertised,
               boolean snapshotPartialFlag, String interruptionReason) {
            this(timestamp, appVersion, vehicleInfo, health, readiness, snapshot,
                    snapshotReceivedAdvertised, snapshotExpectedAdvertised, snapshotPartialFlag,
                    interruptionReason, "", "", false, "", "");
        }

        Report(String timestamp, String appVersion, ObdVehicleInfo.Report vehicleInfo,
               MultiEcuScan.Report health, ObdReadiness.Report readiness,
               VehicleCheck.TelemetryFrame snapshot,
               int snapshotReceivedAdvertised, int snapshotExpectedAdvertised,
               boolean snapshotPartialFlag, String interruptionReason,
               String adapterInfo, String supportedPids) {
            this(timestamp, appVersion, vehicleInfo, health, readiness, snapshot,
                    snapshotReceivedAdvertised, snapshotExpectedAdvertised, snapshotPartialFlag,
                    interruptionReason, adapterInfo, supportedPids, false, "", "");
        }

        private Report(String timestamp, String appVersion, ObdVehicleInfo.Report vehicleInfo,
                       MultiEcuScan.Report health, ObdReadiness.Report readiness,
                       VehicleCheck.TelemetryFrame snapshot,
                       int snapshotReceivedAdvertised, int snapshotExpectedAdvertised,
                       boolean snapshotPartialFlag, String interruptionReason,
                       String adapterInfo, String supportedPids,
                       boolean healthOnly, String explicitMaskedVin, String explicitVehicleId) {
            this.healthOnly = healthOnly;
            this.engineCodesOnly = healthOnly && health != null && health.modules.size() == 1;
            this.timestamp = timestamp == null ? "" : timestamp;
            this.appVersion = appVersion == null ? "" : appVersion;
            this.adapterInfo = adapterInfo == null ? "" : adapterInfo.trim();
            this.supportedPids = supportedPids == null ? "" : supportedPids.trim();
            this.vehicleInfo = vehicleInfo;
            this.health = health;
            this.readiness = readiness;
            this.snapshot = snapshot;
            this.interruptionReason = interruptionReason == null ? "" : interruptionReason.trim();

            String vinForProfile = (vehicleInfo != null && vehicleInfo.vinState == ObdVehicleInfo.FieldState.OK)
                    ? vehicleInfo.vin : (explicitMaskedVin == null ? "" : explicitMaskedVin);
            this.maskedVin = BackupLibrary.maskVin(vinForProfile);
            this.vehicleId = (explicitVehicleId != null && !explicitVehicleId.trim().isEmpty())
                    ? explicitVehicleId.trim() : DiagnosticHistory.vehicleIdFromVin(vinForProfile);
            this.profileKey = DiagnosticHistory.deriveProfileKey(health, vinForProfile);

            this.snapshotMeasuredCount = countMeasuredSensors(snapshot);
            this.snapshotReceivedAdvertised = snapshotReceivedAdvertised;
            this.snapshotExpectedAdvertised = snapshotExpectedAdvertised;
            int missingAdvertised = computeMissingAdvertised(snapshot, snapshotReceivedAdvertised, snapshotExpectedAdvertised);
            this.snapshotIncomplete = !healthOnly && ((snapshot == null)
                    || snapshotMeasuredCount == 0
                    || snapshotPartialFlag
                    || missingAdvertised > 0);

            List<String> gaps = new ArrayList<>();
            if (!this.interruptionReason.isEmpty()) {
                gaps.add(this.interruptionReason);
            }
            if (!healthOnly) {
                evaluateMode09Coverage(vehicleInfo, gaps);
            }
            evaluateHealthCoverage(health, this.interruptionReason, this.engineCodesOnly, gaps);
            if (!healthOnly) {
                evaluateReadinessCoverage(readiness, gaps);
                evaluateSnapshotCoverage(snapshot, snapshotMeasuredCount, missingAdvertised, snapshotPartialFlag, gaps);
            }

            this.coverageGaps = Collections.unmodifiableList(gaps);
            this.partial = !this.coverageGaps.isEmpty();
            this.headline = buildHeadline();
            this.text = formatPlainText(this);
            this.markdown = formatMarkdown(this);
            this.html = formatHtml(this);
        }

        static Report forHealthScan(String appVersion, MultiEcuScan.Report health,
                                    String maskedVin, String vehicleId, String adapterInfo) {
            String ts = health == null ? "" : health.timestamp;
            return new Report(ts, appVersion, null, health, null, null,
                    -1, -1, false, "", adapterInfo, "", true, maskedVin, vehicleId);
        }

        byte[] htmlBytes() {
            return html.getBytes(StandardCharsets.UTF_8);
        }

        byte[] markdownBytes() {
            return markdown.getBytes(StandardCharsets.UTF_8);
        }

        byte[] pdfBytes() {
            return formatPdf(this);
        }

        String snapshotSummary() {
            if (snapshot == null) return "Unavailable";
            int missing = computeMissingAdvertised(snapshot, snapshotReceivedAdvertised, snapshotExpectedAdvertised);
            if (missing > 0) {
                return snapshotMeasuredCount + " measured (" + missing + " advertised missing)";
            }
            if (snapshotIncomplete) {
                return snapshotMeasuredCount + " measured (partial)";
            }
            return snapshotMeasuredCount + (snapshotMeasuredCount == 1 ? " sensor measured" : " sensors measured");
        }

        String suggestedFileName(String dateStamp, String ext) {
            String cleanProfile = profileKey.replaceAll("[^A-Za-z0-9._-]+", "_");
            if (cleanProfile.isEmpty()) cleanProfile = "Vehicle";
            if (cleanProfile.length() > 32) cleanProfile = cleanProfile.substring(0, 32);
            String prefix = engineCodesOnly ? "Diamond-EngineCodes-"
                    : (healthOnly ? "Diamond-HealthScan-" : "Diamond-Inspection-");
            return prefix + cleanProfile + "-" + dateStamp + ext;
        }

        private String buildHeadline() {
            StringBuilder sb = new StringBuilder();
            sb.append(profileKey);
            if (health != null) {
                sb.append(" · ").append(health.respondedCount)
                  .append(health.respondedCount == 1 ? " ECU" : " ECUs")
                  .append(" · ").append(health.totalDtcs)
                  .append(health.totalDtcs == 1 ? " DTC" : " DTCs");
            }
            if (!healthOnly && readiness != null && readiness.statusAvailable) {
                sb.append(" · ").append(readiness.readyCount).append(" Ready / ")
                  .append(readiness.incompleteCount).append(" Incomplete");
            }
            if (partial) sb.append(" · partial");
            return sb.toString();
        }
    }

    private InspectionReport() {}

    static SensorStatus evaluateSensorStatus(VehicleCheck.TelemetryItem it) {
        if (it == null || !isMeasuredValue(it.value)) {
            String lbl = (it != null && it.value != null && "No data".equalsIgnoreCase(it.value.trim()))
                    ? "No data" : "Unavailable";
            return new SensorStatus(lbl, PdfReportWriter.TONE_MUTED, "muted", false);
        }
        SensorAlerts.Alert al = SensorAlerts.evaluate(it.label, it.value);
        if (al.isActive()) {
            int tone = al.level == SensorAlerts.Level.CRITICAL ? PdfReportWriter.TONE_CRITICAL
                    : (al.level == SensorAlerts.Level.WARN ? PdfReportWriter.TONE_WARN : PdfReportWriter.TONE_INFO);
            String cls = al.level == SensorAlerts.Level.CRITICAL ? "err"
                    : (al.level == SensorAlerts.Level.WARN ? "warn" : "muted");
            return new SensorStatus(al.message, tone, cls, true);
        }
        if (it.warn) {
            return new SensorStatus("Warning", PdfReportWriter.TONE_WARN, "warn", true);
        }
        return new SensorStatus("OK", PdfReportWriter.TONE_OK, "ok", false);
    }

    private static String formatDtcState(EtacsDtc.Entry e) {
        if (e.status >= 0) {
            return String.format(Locale.ROOT, "%s, 0x%02X", e.stateLabel, e.status);
        }
        return e.stateLabel;
    }

    static boolean isMeasuredValue(String value) {
        if (value == null) return false;
        String t = value.trim();
        return !t.isEmpty()
                && !"Unavailable".equalsIgnoreCase(t)
                && !"No data".equalsIgnoreCase(t);
    }

    static int countMeasuredSensors(VehicleCheck.TelemetryFrame snapshot) {
        if (snapshot == null || snapshot.items.isEmpty()) return 0;
        int count = 0;
        for (VehicleCheck.TelemetryItem it : snapshot.items) {
            if (isMeasuredValue(it.value)) count++;
        }
        return count;
    }

    private static int computeMissingAdvertised(VehicleCheck.TelemetryFrame snapshot,
                                                int receivedAdvertised, int expectedAdvertised) {
        if (expectedAdvertised >= 0 && receivedAdvertised >= 0) {
            return Math.max(0, expectedAdvertised - receivedAdvertised);
        }
        if (snapshot == null) return 0;
        int missing = 0;
        for (VehicleCheck.TelemetryItem it : snapshot.items) {
            if (it.value != null && "No data".equalsIgnoreCase(it.value.trim())) {
                missing++;
            }
        }
        return missing;
    }

    private static boolean isFailedOrUnavailable(ObdVehicleInfo.FieldState st) {
        return st == ObdVehicleInfo.FieldState.UNAVAILABLE
                || st == ObdVehicleInfo.FieldState.DECLINED
                || st == ObdVehicleInfo.FieldState.INVALID;
    }

    private static void evaluateMode09Coverage(ObdVehicleInfo.Report vi, List<String> gaps) {
        if (vi == null) {
            gaps.add("Mode 09 ECU identification not run");
            return;
        }
        boolean anyFailed = isFailedOrUnavailable(vi.vinState)
                || isFailedOrUnavailable(vi.calIdState)
                || isFailedOrUnavailable(vi.cvnState)
                || isFailedOrUnavailable(vi.iptState);
        if (!vi.hasAnyData() && (vi.supportedInfoTypes.isEmpty() || anyFailed)) {
            gaps.add("Mode 09 ECU identification unavailable");
        } else if (anyFailed) {
            List<String> missingFields = new ArrayList<>();
            if (isFailedOrUnavailable(vi.vinState)) missingFields.add("VIN");
            if (isFailedOrUnavailable(vi.calIdState)) missingFields.add("CALID");
            if (isFailedOrUnavailable(vi.cvnState)) missingFields.add("CVN");
            if (isFailedOrUnavailable(vi.iptState)) missingFields.add("IPT");
            gaps.add("Mode 09 incomplete (" + join(missingFields) + ")");
        }
    }

    private static void evaluateHealthCoverage(MultiEcuScan.Report health, String interruptionReason,
                                               boolean engineCodesOnly, List<String> gaps) {
        String scanLabel = engineCodesOnly ? "Engine OBD-II code scan" : "Multi-ECU health scan";
        if (health == null) {
            if (interruptionReason.isEmpty()) {
                gaps.add(scanLabel + " not run");
            }
            return;
        }
        if (health.incomplete) {
            if (!health.interruptedReason.isEmpty()) {
                if (!health.interruptedReason.equals(interruptionReason)) {
                    gaps.add(scanLabel + " incomplete (" + health.interruptedReason + ")");
                }
            } else {
                String modeNote = describeIncompleteEngineModes(health);
                gaps.add(modeNote.isEmpty() ? scanLabel + " incomplete"
                        : scanLabel + " incomplete (" + modeNote + ")");
            }
        }
    }

    private static String describeIncompleteEngineModes(MultiEcuScan.Report health) {
        if (health == null) return "";
        for (MultiEcuScan.ModuleResult m : health.modules) {
            if (m.partialCoverage && !m.modeCoverage.isEmpty()) {
                List<String> unavail = new ArrayList<>();
                for (String part : m.modeCoverage.split(",")) {
                    String trimmed = part.trim();
                    if (trimmed.endsWith("=UNAVAILABLE") || trimmed.endsWith("=INVALID")) {
                        unavail.add(trimmed);
                    }
                }
                if (!unavail.isEmpty()) return "OBD " + join(unavail);
            }
        }
        return "";
    }

    private static void evaluateReadinessCoverage(ObdReadiness.Report rd, List<String> gaps) {
        if (rd == null) {
            gaps.add("Emissions readiness & freeze frame not run");
            return;
        }
        if (!rd.statusAvailable) {
            gaps.add("Emissions readiness (Mode 01 01) unavailable");
        }
        if (rd.freezeState == ObdReadiness.FreezeFrameState.UNAVAILABLE
                || rd.freezeState == ObdReadiness.FreezeFrameState.DECLINED
                || rd.freezeState == ObdReadiness.FreezeFrameState.INVALID) {
            gaps.add(rd.freezeHeadline());
        }
    }

    private static void evaluateSnapshotCoverage(VehicleCheck.TelemetryFrame snapshot, int measuredCount,
                                                 int missingAdvertised, boolean partialFlag, List<String> gaps) {
        if (snapshot == null) {
            gaps.add("Engine sensor snapshot not run");
            return;
        }
        if (measuredCount == 0) {
            gaps.add("Engine sensor snapshot returned no measurements");
        } else if (missingAdvertised > 0) {
            gaps.add("Engine sensor snapshot missing " + missingAdvertised
                    + (missingAdvertised == 1 ? " advertised sensor" : " advertised sensors"));
        } else if (partialFlag) {
            gaps.add("Engine sensor snapshot partial");
        }
    }

    private static Map<String, List<VehicleCheck.TelemetryItem>> groupSnapshot(VehicleCheck.TelemetryFrame snapshot) {
        Map<String, List<VehicleCheck.TelemetryItem>> groups = new LinkedHashMap<>();
        if (snapshot == null) return groups;
        for (VehicleCheck.TelemetryItem it : snapshot.items) {
            String g = (it.group == null || it.group.isEmpty()) ? "Other" : it.group;
            List<VehicleCheck.TelemetryItem> list = groups.get(g);
            if (list == null) {
                list = new ArrayList<>();
                groups.put(g, list);
            }
            list.add(it);
        }
        return groups;
    }

    private static String formatInfoTypes(Set<Integer> types) {
        if (types == null || types.isEmpty()) return "—";
        StringBuilder sb = new StringBuilder();
        for (Integer t : types) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(String.format(Locale.ROOT, "09 %02X", t));
        }
        return sb.toString();
    }

    private static List<MultiEcuScan.ModuleResult> filterModules(MultiEcuScan.Report health, boolean respondingOnly,
                                                                 boolean setupErrorOnly, boolean noReplyOnly) {
        List<MultiEcuScan.ModuleResult> out = new ArrayList<>();
        if (health == null) return out;
        for (MultiEcuScan.ModuleResult m : health.modules) {
            if (respondingOnly && m.responded()) out.add(m);
            else if (setupErrorOnly && m.status == MultiEcuScan.Status.SETUP_ERROR) out.add(m);
            else if (noReplyOnly && m.status == MultiEcuScan.Status.NO_REPLY) out.add(m);
        }
        return out;
    }

    // =========================================================================
    // 1. Plain Text Export (.txt)
    // =========================================================================

    static String formatPlainText(Report r) {
        StringBuilder sb = new StringBuilder();
        if (r.engineCodesOnly) {
            sb.append("DIAMOND CONTROLLER · ENGINE OBD-II TROUBLE CODES REPORT\n=======================================================\n");
        } else if (r.healthOnly) {
            sb.append("DIAMOND CONTROLLER · MULTI-ECU HEALTH SCAN REPORT\n=================================================\n");
        } else {
            sb.append("DIAMOND CONTROLLER · VEHICLE INSPECTION REPORT\n==============================================\n");
        }
        if (!r.appVersion.isEmpty()) sb.append("App version · ").append(r.appVersion).append('\n');
        if (!r.timestamp.isEmpty()) sb.append("Inspected · ").append(r.timestamp).append('\n');
        if (!r.adapterInfo.isEmpty()) sb.append("Adapter · ").append(r.adapterInfo).append('\n');
        sb.append("Vehicle profile · ").append(r.profileKey).append('\n');
        sb.append("Summary · ").append(r.headline).append('\n');
        sb.append("Coverage · ").append(r.partial ? "Partial" : (r.healthOnly ? "Complete" : "Complete (all 4 steps)")).append('\n');
        if (!r.interruptionReason.isEmpty()) {
            sb.append("Interruption · ").append(r.interruptionReason).append('\n');
        }
        if (!r.coverageGaps.isEmpty()) {
            sb.append("Coverage notes · ").append(join(r.coverageGaps)).append('\n');
        }

        if (!r.healthOnly) {
            sb.append("\n[1. ECU Identification (Mode 09)]\n");
            if (r.vehicleInfo != null) {
                sb.append(r.vehicleInfo.text).append('\n');
                if (!r.vehicleInfo.supportedInfoTypes.isEmpty()) {
                    sb.append("Supported InfoTypes (09 00) · ").append(formatInfoTypes(r.vehicleInfo.supportedInfoTypes)).append('\n');
                }
            } else {
                sb.append("Mode 09 ECU Info not run or unavailable.\n");
            }
        }

        sb.append(r.engineCodesOnly ? "\n[Engine ECU (OBD-II) Trouble Codes]\n"
                : (r.healthOnly ? "\n[Multi-ECU Health Scan]\n" : "\n[2. Multi-ECU Health Scan]\n"));
        if (r.health != null) {
            sb.append(r.health.text).append('\n');
        } else {
            sb.append("Multi-ECU Health Scan not run or unavailable.\n");
        }

        if (!r.healthOnly) {
            sb.append("\n[3. Emissions Readiness & Freeze Frame]\n");
            if (r.readiness != null) {
                sb.append(r.readiness.text).append('\n');
            } else {
                sb.append("Emissions Readiness not run or unavailable.\n");
            }

            sb.append("\n[4. Engine Sensor Snapshot]\n");
            if (r.snapshot != null && !r.snapshot.items.isEmpty()) {
                sb.append("Snapshot coverage · ").append(r.snapshotSummary()).append('\n');
                if (r.snapshot.voltageWarn) {
                    sb.append("Warning · Voltage outside 12–15 V. Verify with a meter.\n");
                }
                for (Map.Entry<String, List<VehicleCheck.TelemetryItem>> g : groupSnapshot(r.snapshot).entrySet()) {
                    sb.append("\n").append(g.getKey()).append(":\n");
                    for (VehicleCheck.TelemetryItem it : g.getValue()) {
                        SensorStatus st = evaluateSensorStatus(it);
                        sb.append("• ").append(it.label).append(" · ").append(it.value);
                        if (st.showTextTag) sb.append("  [").append(st.label).append(']');
                        sb.append('\n');
                    }
                }
                if (!r.supportedPids.isEmpty()) {
                    sb.append("\nAdvertised Mode 01 PIDs · ").append(r.supportedPids).append('\n');
                }
            } else {
                sb.append("Engine sensor snapshot unavailable.\n");
            }
        }
        return sb.toString();
    }

    // =========================================================================
    // 2. Markdown Export (.md)
    // =========================================================================

    static String formatMarkdown(Report r) {
        StringBuilder md = new StringBuilder(4096);
        if (r.engineCodesOnly) {
            md.append("# Diamond Controller — Engine OBD-II Trouble Codes Report\n\n");
        } else if (r.healthOnly) {
            md.append("# Diamond Controller — Multi-ECU Health Scan Report\n\n");
        } else {
            md.append("# Diamond Controller — Vehicle Inspection Report\n\n");
        }
        md.append("| Field | Value |\n| --- | --- |\n");
        if (!r.appVersion.isEmpty()) md.append("| App version | ").append(escapeMd(r.appVersion)).append(" |\n");
        if (!r.timestamp.isEmpty()) md.append("| Inspected | ").append(escapeMd(r.timestamp)).append(" |\n");
        if (!r.adapterInfo.isEmpty()) md.append("| Adapter | ").append(escapeMd(r.adapterInfo)).append(" |\n");
        md.append("| Vehicle profile | **").append(escapeMd(r.profileKey)).append("** |\n");
        md.append("| Summary | ").append(escapeMd(r.headline)).append(" |\n");
        md.append("| Coverage | ").append(r.partial ? "**Partial**" : (r.healthOnly ? "Complete" : "Complete (all 4 steps)")).append(" |\n");
        md.append('\n');

        if (r.partial && !r.coverageGaps.isEmpty()) {
            md.append("> **Partial coverage notice:** ").append(escapeMd(join(r.coverageGaps))).append("\n\n");
        }

        // Section 1: Mode 09 ECU Info
        if (!r.healthOnly) {
            md.append("## 1. ECU Identification (Mode 09)\n\n");
            if (r.vehicleInfo != null) {
                md.append("| Field | Value |\n| --- | --- |\n");
                if (!r.vehicleInfo.source.isEmpty()) {
                    md.append("| Engine ECU | ").append(formatMdCode(r.vehicleInfo.source)).append(" |\n");
                }
                if (!r.vehicleInfo.supportedInfoTypes.isEmpty()) {
                    md.append("| Supported InfoTypes (`09 00`) | ").append(formatMdCode(formatInfoTypes(r.vehicleInfo.supportedInfoTypes))).append(" |\n");
                }
                md.append("| VIN (masked · `09 02`) | ").append(escapeMd(
                        r.vehicleInfo.vinState == ObdVehicleInfo.FieldState.OK
                                ? r.vehicleInfo.maskedVin : stateLabel(r.vehicleInfo.vinState))).append(" |\n");
                md.append("| Calibration IDs (`09 04`) | ").append(escapeMd(
                        r.vehicleInfo.calIdState == ObdVehicleInfo.FieldState.OK
                                ? join(r.vehicleInfo.calibrationIds) : stateLabel(r.vehicleInfo.calIdState))).append(" |\n");
                md.append("| Calibration CVNs (`09 06`) | ").append(escapeMd(
                        r.vehicleInfo.cvnState == ObdVehicleInfo.FieldState.OK
                                ? join(r.vehicleInfo.cvns) : stateLabel(r.vehicleInfo.cvnState))).append(" |\n");
                if (r.vehicleInfo.ipt != null) {
                    md.append("| IPT Type | ").append(r.vehicleInfo.ipt.compression ? "Compression / Diesel (`09 0B`)" : "Spark / Petrol (`09 08`)").append(" |\n");
                    md.append("| OBD Monitoring Conditions | ").append(r.vehicleInfo.ipt.obdConditions).append(" |\n");
                    md.append("| Ignition Cycles | ").append(r.vehicleInfo.ipt.ignitionCycles).append(" |\n");
                    if (!r.vehicleInfo.ipt.ratios.isEmpty()) {
                        md.append("\n### In-Use Monitor Performance Ratios\n\n");
                        md.append("| Monitor | Completions / Conditions (Ratio) |\n| --- | --- |\n");
                        for (ObdVehicleInfo.IptRatio ratio : r.vehicleInfo.ipt.ratios) {
                            md.append("| ").append(escapeMd(ratio.monitor))
                              .append(" | ").append(escapeMd(ratio.formattedRatio())).append(" |\n");
                        }
                    }
                } else {
                    md.append("| In-Use Performance (`09 08`/`09 0B`) | ").append(escapeMd(stateLabel(r.vehicleInfo.iptState))).append(" |\n");
                }
                md.append('\n');
            } else {
                md.append("_Mode 09 ECU identification not run or unavailable._\n\n");
            }
        }

        // Section 2: Multi-ECU Health Scan
        md.append(r.engineCodesOnly ? "## Engine ECU (OBD-II) Trouble Codes\n\n"
                : (r.healthOnly ? "## Multi-ECU Health Scan\n\n" : "## 2. Multi-ECU Health Scan\n\n"));
        if (r.health != null) {
            md.append("**").append(escapeMd(r.health.headline())).append("**\n\n");
            if (r.health.interrupted && !r.health.interruptedReason.isEmpty()) {
                md.append("> **Interrupted:** ").append(escapeMd(r.health.interruptedReason)).append("\n\n");
            }
            if (r.health.hasCodingDtcs) {
                md.append("> **Note:** Codes marked `[coding]` are commonly triggered by ETACS Variant coding changes.\n\n");
            }

            List<MultiEcuScan.ModuleResult> responding = filterModules(r.health, true, false, false);
            List<MultiEcuScan.ModuleResult> unscanned = filterModules(r.health, false, true, false);
            List<MultiEcuScan.ModuleResult> silent = filterModules(r.health, false, false, true);

            if (!responding.isEmpty()) {
                md.append("### Responding Modules\n\n");
                md.append("| Module | CAN IDs | Part # | Status | Details & Trouble Codes |\n| --- | --- | --- | --- | --- |\n");
                for (MultiEcuScan.ModuleResult m : responding) {
                    StringBuilder det = new StringBuilder();
                    if (!m.detail.isEmpty()) {
                        det.append(escapeMd(m.detail));
                    }
                    if (!m.modeCoverage.isEmpty()) {
                        if (det.length() > 0) det.append(" · ");
                        det.append("OBD modes: ").append(escapeMd(m.modeCoverage));
                    }
                    if (!m.dtcs.isEmpty()) {
                        for (EtacsDtc.Entry e : m.dtcs) {
                            if (det.length() > 0) det.append("<br>");
                            det.append("• **").append(escapeMd(e.displayCode())).append("**");
                            if (!e.rawCodeHex.isEmpty()) {
                                det.append(' ').append(formatMdCode("[" + e.rawCodeHex + "]"));
                            }
                            if (e.codingRelated) det.append(" `[coding]`");
                            det.append(" (").append(escapeMd(formatDtcState(e))).append(") — ")
                               .append(escapeMd(e.fullDescription()));
                            if (!e.hint.isEmpty()) {
                                det.append(" _Hint: ").append(escapeMd(e.hint)).append('_');
                            }
                        }
                    }
                    md.append("| **").append(escapeMd(m.name)).append("** | ")
                      .append(formatMdCode(m.txId + " → " + m.rxId)).append(" | ")
                      .append(escapeMd(m.partNumber.isEmpty() ? "—" : m.partNumber)).append(" | ")
                      .append(escapeMd(m.status.name())).append(" | ")
                      .append(det).append(" |\n");
                }
                md.append('\n');
            }
            if (!unscanned.isEmpty()) {
                md.append("### Unscanned Modules (Adapter Setup Failed)\n\n");
                for (MultiEcuScan.ModuleResult m : unscanned) {
                    md.append("- **").append(escapeMd(m.name)).append("** (")
                      .append(formatMdCode(m.txId + "→" + m.rxId)).append(") — ")
                      .append(escapeMd(m.detail)).append('\n');
                }
                md.append('\n');
            }
            if (!silent.isEmpty()) {
                md.append("### Probed Modules — No Reply (Not Fitted or Asleep)\n\n");
                for (MultiEcuScan.ModuleResult m : silent) {
                    md.append("- ").append(escapeMd(m.name)).append(" (")
                      .append(formatMdCode(m.txId + "→" + m.rxId)).append(")\n");
                }
                md.append('\n');
            }
        } else {
            md.append("_Multi-ECU health scan not run or unavailable._\n\n");
        }

        // Section 3: Emissions Readiness & Freeze Frame
        if (!r.healthOnly) {
            md.append("## 3. Emissions Readiness & Freeze Frame\n\n");
            if (r.readiness != null) {
                if (r.readiness.statusAvailable) {
                    md.append("- **ECU:** ").append(formatMdCode(r.readiness.source)).append('\n');
                    md.append("- **Ignition type:** ").append(r.readiness.compression ? "Compression ignition (Diesel)" : "Spark ignition (Petrol)").append('\n');
                    md.append("- **MIL:** ").append(r.readiness.milOn ? "**ON**" : "Off")
                      .append(" · **Confirmed emissions DTCs:** ").append(r.readiness.dtcCount).append('\n');
                    md.append("- **Summary:** ").append(escapeMd(r.readiness.headline())).append("\n\n");
                    md.append("| Monitor | Type | Status |\n| --- | --- | --- |\n");
                    int shown = 0;
                    for (ObdReadiness.Monitor m : r.readiness.monitors) {
                        if (!m.available) continue;
                        shown++;
                        md.append("| ").append(escapeMd(m.name)).append(" | ")
                          .append(m.continuous ? "Continuous" : "Non-continuous").append(" | ")
                          .append(m.complete ? "READY" : "**INCOMPLETE**").append(" |\n");
                    }
                    if (shown == 0) {
                        md.append("| _No supported readiness monitors reported_ | — | — |\n");
                    }
                    md.append('\n');
                } else {
                    md.append("_Emissions readiness monitors unavailable (Mode 01 PID 01)._\n\n");
                }

                md.append("### Freeze Frame (Mode 02 · Frame 00)\n\n");
                if (r.readiness.freezeState == ObdReadiness.FreezeFrameState.PRESENT && !r.readiness.freezeDtc.isEmpty()) {
                    md.append("**Trigger DTC:** ").append(formatMdCode(r.readiness.freezeDtc));
                    if (!r.readiness.freezeDtcDesc.isEmpty()) {
                        md.append(" — ").append(escapeMd(r.readiness.freezeDtcDesc));
                    }
                    md.append("\n\n");
                    if (!r.readiness.freezeItems.isEmpty()) {
                        md.append("| Frozen Sensor | Value |\n| --- | --- |\n");
                        for (VehicleCheck.TelemetryItem fi : r.readiness.freezeItems) {
                            md.append("| ").append(escapeMd(fi.label)).append(" | ")
                              .append(escapeMd(fi.value)).append(" |\n");
                        }
                        md.append('\n');
                    } else {
                        md.append("_No additional freeze-frame sensor PIDs returned._\n\n");
                    }
                } else if (r.readiness.freezeState == ObdReadiness.FreezeFrameState.NONE_STORED) {
                    md.append("No freeze frame stored (confirmed `0000`).\n\n");
                } else {
                    String fd = r.readiness.freezeDetail.isEmpty() ? r.readiness.freezeHeadline() : r.readiness.freezeDetail;
                    md.append(escapeMd(fd)).append("\n\n");
                }
            } else {
                md.append("_Emissions readiness and freeze frame not run or unavailable._\n\n");
            }

            // Section 4: Engine Sensor Snapshot
            md.append("## 4. Engine Sensor Snapshot\n\n");
            if (r.snapshot != null && !r.snapshot.items.isEmpty()) {
                md.append("**Coverage:** ").append(escapeMd(r.snapshotSummary())).append("\n\n");
                if (r.snapshot.voltageWarn) {
                    md.append("> **Warning:** Voltage outside 12–15 V. Verify with a meter.\n\n");
                }
                for (Map.Entry<String, List<VehicleCheck.TelemetryItem>> g : groupSnapshot(r.snapshot).entrySet()) {
                    md.append("### ").append(escapeMd(g.getKey())).append("\n\n");
                    md.append("| Sensor | Reading | Status / Alert |\n| --- | --- | --- |\n");
                    for (VehicleCheck.TelemetryItem it : g.getValue()) {
                        SensorStatus st = evaluateSensorStatus(it);
                        md.append("| ").append(escapeMd(it.label))
                          .append(" | ").append(escapeMd(it.value))
                          .append(" | ").append(escapeMd(st.label)).append(" |\n");
                    }
                    md.append('\n');
                }
                if (!r.supportedPids.isEmpty()) {
                    md.append("**Advertised Mode 01 PIDs:** ").append(formatMdCode(r.supportedPids)).append("\n\n");
                }
            } else {
                md.append("_Engine sensor snapshot unavailable._\n\n");
            }
        }

        md.append("---\n_Generated locally by Diamond Controller (offline, VIN masked, read-only)._\n");
        return md.toString();
    }

    // =========================================================================
    // 3. Self-Contained Offline Print-Ready HTML5 Export (.html)
    // =========================================================================

    static String formatHtml(Report r) {
        StringBuilder h = new StringBuilder(6144);
        String docTitle = (r.engineCodesOnly ? "Diamond Controller Engine Codes · "
                : (r.healthOnly ? "Diamond Controller Health Scan · " : "Diamond Controller Inspection · ")) + r.profileKey;
        h.append("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
         .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n")
         .append("<title>").append(escapeHtml(docTitle)).append("</title>\n")
         .append("<style>\n")
         .append("*{box-sizing:border-box}body{margin:0 auto;padding:24px;max-width:920px;font:14px/1.5 system-ui,-apple-system,sans-serif;color:#12242e;background:#f5f8fa}\n")
         .append("header{background:#0b3b3c;color:#fff;padding:20px 24px;border-radius:14px;margin-bottom:18px}\n")
         .append("header small{display:block;letter-spacing:.08em;text-transform:uppercase;opacity:.8;font-weight:700}\n")
         .append("header h1{margin:4px 0 6px;font-size:22px}header p{margin:0;opacity:.92}\n")
         .append("section{background:#fff;border:1px solid #d5e1e6;border-radius:12px;padding:16px 20px;margin-bottom:14px}\n")
         .append("h2{margin:0 0 10px;font-size:16px;color:#0b3b3c;border-bottom:1px solid #e6eff2;padding-bottom:6px}\n")
         .append("h3{margin:14px 0 8px;font-size:13.5px;color:#0b3b3c}\n")
         .append("table{width:100%;border-collapse:collapse;font-size:13px}\n")
         .append("th,td{text-align:left;padding:7px 8px;border-bottom:1px solid #edf3f5;vertical-align:top}\n")
         .append("th{color:#49616d;font-weight:700;background:#f7fafb}\n")
         .append(".badge{display:inline-block;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:700}\n")
         .append(".ok{background:#e1f5ee;color:#0a5c46}.warn{background:#fef3c7;color:#92400e}.err{background:#fde8e8;color:#9b1c1c}.muted{background:#edf2f4;color:#49616d}\n")
         .append(".notice{background:#fef3c7;color:#92400e;border:1px solid #f6d365;border-radius:10px;padding:10px 14px;margin-bottom:14px}\n")
         .append(".dtc{margin:4px 0 0;padding-left:16px}.hint{display:block;color:#49616d;font-size:12px}\n")
         .append(".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(200px,1fr));gap:10px}\n")
         .append(".card{border:1px solid #d5e1e6;border-radius:10px;padding:10px 12px;background:#fafcfd}\n")
         .append(".card .k{font-size:11px;color:#546a76;font-weight:700}.card .v{font-size:16px;font-weight:700;margin-top:2px}\n")
         .append(".chips{display:flex;flex-wrap:wrap;gap:6px;margin-top:6px}.chip{background:#edf2f4;color:#354d58;border-radius:8px;padding:3px 9px;font-size:12px}\n")
         .append(".mono{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:12px;background:#f3f7f9;padding:8px 10px;border-radius:8px;overflow-wrap:anywhere}\n")
         .append("footer{font-size:12px;color:#5b727e;text-align:center;margin-top:16px}\n")
         .append("@media print{body{background:#fff;padding:0}section,header,.notice{break-inside:avoid}}\n")
         .append("</style>\n</head>\n<body>\n");

        h.append("<header>\n<small>Diamond Controller ")
         .append(escapeHtml(r.appVersion))
         .append(r.engineCodesOnly ? " · Read-Only Engine OBD-II Trouble Codes"
                 : (r.healthOnly ? " · Read-Only Multi-ECU Health Scan" : " · Read-Only Workshop Inspection"))
         .append("</small>\n<h1>").append(escapeHtml(r.profileKey)).append("</h1>\n<p>")
         .append(escapeHtml(r.timestamp)).append(" · ").append(escapeHtml(r.headline));
        if (!r.adapterInfo.isEmpty()) {
            h.append(" · ").append(escapeHtml(r.adapterInfo));
        }
        h.append("</p>\n</header>\n");

        if (r.partial && !r.coverageGaps.isEmpty()) {
            h.append("<div class=\"notice\"><strong>Partial coverage:</strong> ")
             .append(escapeHtml(join(r.coverageGaps))).append("</div>\n");
        }

        // Section 1: Mode 09 ECU Identification
        if (!r.healthOnly) {
            h.append("<section>\n<h2>1. ECU Identification (Mode 09)</h2>\n");
            if (r.vehicleInfo != null) {
                h.append("<table><tbody>\n");
                if (!r.vehicleInfo.source.isEmpty()) {
                    h.append("<tr><th>Engine ECU</th><td><code>").append(escapeHtml(r.vehicleInfo.source)).append("</code></td></tr>\n");
                }
                if (!r.vehicleInfo.supportedInfoTypes.isEmpty()) {
                    h.append("<tr><th>Supported InfoTypes (09 00)</th><td><code>")
                     .append(escapeHtml(formatInfoTypes(r.vehicleInfo.supportedInfoTypes))).append("</code></td></tr>\n");
                }
                h.append("<tr><th>VIN (masked · 09 02)</th><td>").append(escapeHtml(
                        r.vehicleInfo.vinState == ObdVehicleInfo.FieldState.OK
                                ? r.vehicleInfo.maskedVin : stateLabel(r.vehicleInfo.vinState))).append("</td></tr>\n");
                h.append("<tr><th>Calibration IDs (09 04)</th><td>").append(escapeHtml(
                        r.vehicleInfo.calIdState == ObdVehicleInfo.FieldState.OK
                                ? join(r.vehicleInfo.calibrationIds) : stateLabel(r.vehicleInfo.calIdState))).append("</td></tr>\n");
                h.append("<tr><th>Calibration Verification (CVN 09 06)</th><td>").append(escapeHtml(
                        r.vehicleInfo.cvnState == ObdVehicleInfo.FieldState.OK
                                ? join(r.vehicleInfo.cvns) : stateLabel(r.vehicleInfo.cvnState))).append("</td></tr>\n");
                if (r.vehicleInfo.ipt != null) {
                    h.append("<tr><th>In-Use Performance (")
                     .append(r.vehicleInfo.ipt.compression ? "09 0B · Diesel" : "09 08 · Spark")
                     .append(")</th><td>")
                     .append(escapeHtml("OBD monitoring conditions " + r.vehicleInfo.ipt.obdConditions
                             + " · Ignition cycles " + r.vehicleInfo.ipt.ignitionCycles))
                     .append("</td></tr>\n");
                } else {
                    h.append("<tr><th>In-Use Performance (IPT)</th><td>")
                     .append(escapeHtml(stateLabel(r.vehicleInfo.iptState))).append("</td></tr>\n");
                }
                h.append("</tbody></table>\n");
                if (r.vehicleInfo.ipt != null && !r.vehicleInfo.ipt.ratios.isEmpty()) {
                    h.append("<h3>In-Use Monitor Performance Ratios</h3>\n")
                     .append("<table><thead><tr><th>Monitor</th><th>Completions / Conditions (Ratio)</th></tr></thead><tbody>\n");
                    for (ObdVehicleInfo.IptRatio ratio : r.vehicleInfo.ipt.ratios) {
                        h.append("<tr><td>").append(escapeHtml(ratio.monitor)).append("</td><td>")
                         .append(escapeHtml(ratio.formattedRatio())).append("</td></tr>\n");
                    }
                    h.append("</tbody></table>\n");
                }
            } else {
                h.append("<p>Mode 09 ECU identification not run or unavailable.</p>\n");
            }
            h.append("</section>\n");
        }

        // Section 2: Multi-ECU Health Scan
        h.append("<section>\n<h2>")
         .append(r.engineCodesOnly ? "Engine ECU (OBD-II) Trouble Codes"
                 : (r.healthOnly ? "Multi-ECU Health Scan" : "2. Multi-ECU Health Scan"))
         .append("</h2>\n");
        if (r.health != null) {
            h.append("<p>").append(escapeHtml(r.health.headline())).append("</p>\n");
            if (r.health.interrupted && !r.health.interruptedReason.isEmpty()) {
                h.append("<p><span class=\"badge warn\">INTERRUPTED</span> ")
                 .append(escapeHtml(r.health.interruptedReason)).append("</p>\n");
            }
            if (r.health.hasCodingDtcs) {
                h.append("<p><span class=\"badge warn\">CODING NOTE</span> Codes marked <strong>[coding]</strong> are commonly triggered by ETACS Variant coding changes.</p>\n");
            }

            List<MultiEcuScan.ModuleResult> responding = filterModules(r.health, true, false, false);
            List<MultiEcuScan.ModuleResult> unscanned = filterModules(r.health, false, true, false);
            List<MultiEcuScan.ModuleResult> silent = filterModules(r.health, false, false, true);

            if (!responding.isEmpty() || !unscanned.isEmpty()) {
                h.append("<table><thead><tr><th>Module</th><th>Part #</th><th>Status</th><th>Details &amp; Trouble Codes</th></tr></thead><tbody>\n");
                for (MultiEcuScan.ModuleResult m : responding) {
                    appendHtmlModuleRow(h, m);
                }
                for (MultiEcuScan.ModuleResult m : unscanned) {
                    appendHtmlModuleRow(h, m);
                }
                h.append("</tbody></table>\n");
            }

            if (!silent.isEmpty()) {
                h.append("<h3>Probed Modules — No Reply (Not Fitted or Asleep)</h3>\n<div class=\"chips\">");
                for (MultiEcuScan.ModuleResult m : silent) {
                    h.append("<span class=\"chip\">").append(escapeHtml(m.name))
                     .append(" (").append(escapeHtml(m.txId + "→" + m.rxId)).append(")</span>");
                }
                h.append("</div>\n");
            }
        } else {
            h.append("<p>Multi-ECU health scan not run or unavailable.</p>\n");
        }
        h.append("</section>\n");

        // Section 3: Emissions Readiness & Freeze Frame
        if (!r.healthOnly) {
            h.append("<section>\n<h2>3. Emissions Readiness &amp; Freeze Frame</h2>\n");
            if (r.readiness != null) {
                if (r.readiness.statusAvailable) {
                    h.append("<p><strong>").append(escapeHtml(r.readiness.headline())).append("</strong> · ECU ")
                     .append(escapeHtml(r.readiness.source)).append(" · ")
                     .append(r.readiness.compression ? "Compression ignition (Diesel)" : "Spark ignition (Petrol)")
                     .append(" · Confirmed emissions DTCs: ").append(r.readiness.dtcCount).append("</p>\n");
                    h.append("<table><thead><tr><th>Monitor</th><th>Type</th><th>Status</th></tr></thead><tbody>\n");
                    int renderedMonitors = 0;
                    for (ObdReadiness.Monitor m : r.readiness.monitors) {
                        if (!m.available) continue;
                        renderedMonitors++;
                        h.append("<tr><td>").append(escapeHtml(m.name)).append("</td><td>")
                         .append(m.continuous ? "Continuous" : "Non-continuous")
                         .append("</td><td><span class=\"badge ")
                         .append(m.complete ? "ok\">READY" : "warn\">INCOMPLETE").append("</span></td></tr>\n");
                    }
                    if (renderedMonitors == 0) {
                        h.append("<tr><td colspan=\"3\">No supported readiness monitors reported.</td></tr>\n");
                    }
                    h.append("</tbody></table>\n");
                } else {
                    h.append("<p>Emissions readiness monitors unavailable (Mode 01 PID 01).</p>\n");
                }

                h.append("<h3>Freeze Frame (Mode 02 · Frame 00)</h3>\n");
                if (r.readiness.freezeState == ObdReadiness.FreezeFrameState.PRESENT && !r.readiness.freezeDtc.isEmpty()) {
                    h.append("<p><strong>Trigger DTC:</strong> ").append(escapeHtml(r.readiness.freezeDtc));
                    if (!r.readiness.freezeDtcDesc.isEmpty()) {
                        h.append(" — ").append(escapeHtml(r.readiness.freezeDtcDesc));
                    }
                    h.append("</p>\n");
                    if (!r.readiness.freezeItems.isEmpty()) {
                        h.append("<div class=\"grid\">\n");
                        for (VehicleCheck.TelemetryItem fi : r.readiness.freezeItems) {
                            h.append("<div class=\"card\"><div class=\"k\">").append(escapeHtml(fi.label))
                             .append("</div><div class=\"v\">").append(escapeHtml(fi.value)).append("</div></div>\n");
                        }
                        h.append("</div>\n");
                    } else {
                        h.append("<p>No additional freeze-frame sensor PIDs returned.</p>\n");
                    }
                } else if (r.readiness.freezeState == ObdReadiness.FreezeFrameState.NONE_STORED) {
                    h.append("<p>No freeze frame stored (confirmed 0000).</p>\n");
                } else {
                    String fd = r.readiness.freezeDetail.isEmpty() ? r.readiness.freezeHeadline() : r.readiness.freezeDetail;
                    h.append("<p>").append(escapeHtml(fd)).append("</p>\n");
                }
            } else {
                h.append("<p>Emissions readiness and freeze frame not run or unavailable.</p>\n");
            }
            h.append("</section>\n");

            // Section 4: Engine Sensor Snapshot (grouped by category + supported PID list)
            h.append("<section>\n<h2>4. Engine Sensor Snapshot</h2>\n");
            if (r.snapshot != null && !r.snapshot.items.isEmpty()) {
                h.append("<p>").append(escapeHtml(r.snapshotSummary())).append("</p>\n");
                if (r.snapshot.voltageWarn) {
                    h.append("<div class=\"notice\">Voltage outside 12–15 V. Verify with a meter.</div>\n");
                }
                for (Map.Entry<String, List<VehicleCheck.TelemetryItem>> g : groupSnapshot(r.snapshot).entrySet()) {
                    h.append("<h3>").append(escapeHtml(g.getKey())).append("</h3>\n<div class=\"grid\">\n");
                    for (VehicleCheck.TelemetryItem it : g.getValue()) {
                        SensorStatus st = evaluateSensorStatus(it);
                        h.append("<div class=\"card\"><div class=\"k\">").append(escapeHtml(it.label))
                         .append("</div><div class=\"v\">").append(escapeHtml(it.value)).append("</div>");
                        if (st.showTextTag) {
                            h.append("<span class=\"badge ").append(st.htmlBadgeClass).append("\">")
                             .append(escapeHtml(st.label)).append("</span>");
                        }
                        h.append("</div>\n");
                    }
                    h.append("</div>\n");
                }
                if (!r.supportedPids.isEmpty()) {
                    h.append("<h3>Advertised Mode 01 PIDs</h3>\n<div class=\"mono\">")
                     .append(escapeHtml(r.supportedPids)).append("</div>\n");
                }
            } else {
                h.append("<p>Engine sensor snapshot unavailable.</p>\n");
            }
            h.append("</section>\n");
        }

        h.append("<footer>Generated locally by Diamond Controller (offline, VIN masked, read-only).</footer>\n")
         .append("</body>\n</html>\n");
        return h.toString();
    }

    private static void appendHtmlModuleRow(StringBuilder h, MultiEcuScan.ModuleResult m) {
        String badgeCls = m.status == MultiEcuScan.Status.OK ? "ok"
                : (m.status == MultiEcuScan.Status.FAULT ? "err" : "warn");
        h.append("<tr><td><strong>").append(escapeHtml(m.name)).append("</strong><br><small>")
         .append(escapeHtml(m.txId + " → " + m.rxId)).append("</small></td><td>")
         .append(escapeHtml(m.partNumber.isEmpty() ? "—" : m.partNumber)).append("</td><td><span class=\"badge ")
         .append(badgeCls).append("\">").append(escapeHtml(m.status.name())).append("</span></td><td>")
         .append(escapeHtml(m.detail));
        if (!m.modeCoverage.isEmpty()) {
            h.append("<span class=\"hint\">OBD modes: ").append(escapeHtml(m.modeCoverage)).append("</span>");
        }
        if (!m.dtcs.isEmpty()) {
            h.append("<ul class=\"dtc\">");
            for (EtacsDtc.Entry e : m.dtcs) {
                h.append("<li><strong>").append(escapeHtml(e.displayCode())).append("</strong>");
                if (!e.rawCodeHex.isEmpty()) {
                    h.append(" <code>[").append(escapeHtml(e.rawCodeHex)).append("]</code>");
                }
                if (e.codingRelated) h.append(" <span class=\"badge warn\">coding</span>");
                h.append(" (").append(escapeHtml(formatDtcState(e))).append(") — ")
                 .append(escapeHtml(e.fullDescription()));
                if (!e.hint.isEmpty()) {
                    h.append("<span class=\"hint\">Hint: ").append(escapeHtml(e.hint)).append("</span>");
                }
                h.append("</li>");
            }
            h.append("</ul>");
        }
        h.append("</td></tr>\n");
    }

    // =========================================================================
    // 4. Native Zero-Dependency Vector PDF 1.4 Export (.pdf)
    // =========================================================================

    static byte[] formatPdf(Report r) {
        PdfReportWriter pdf = new PdfReportWriter();
        String kicker = "Diamond Controller " + r.appVersion
                + (r.engineCodesOnly ? " · Read-Only Engine OBD-II Trouble Codes"
                : (r.healthOnly ? " · Read-Only Multi-ECU Health Scan" : " · Read-Only Workshop Inspection"));
        String subtitle = r.timestamp + " · " + r.headline
                + (r.adapterInfo.isEmpty() ? "" : " · " + r.adapterInfo);
        pdf.drawHeaderBanner(kicker, r.profileKey, subtitle);

        if (r.partial && !r.coverageGaps.isEmpty()) {
            pdf.drawNoticeBox("Partial coverage", join(r.coverageGaps));
        }

        // Section 1: Mode 09 ECU Identification
        if (!r.healthOnly) {
            pdf.drawSectionHeader("1. ECU Identification (Mode 09)");
            if (r.vehicleInfo != null) {
                if (!r.vehicleInfo.source.isEmpty()) pdf.drawKeyValue("Engine ECU", r.vehicleInfo.source);
                if (!r.vehicleInfo.supportedInfoTypes.isEmpty()) {
                    pdf.drawKeyValue("Supported InfoTypes (09 00)", formatInfoTypes(r.vehicleInfo.supportedInfoTypes));
                }
                pdf.drawKeyValue("VIN (masked · 09 02)",
                        r.vehicleInfo.vinState == ObdVehicleInfo.FieldState.OK
                                ? r.vehicleInfo.maskedVin : stateLabel(r.vehicleInfo.vinState));
                pdf.drawKeyValue("Calibration IDs (09 04)",
                        r.vehicleInfo.calIdState == ObdVehicleInfo.FieldState.OK
                                ? join(r.vehicleInfo.calibrationIds) : stateLabel(r.vehicleInfo.calIdState));
                pdf.drawKeyValue("Calibration CVNs (09 06)",
                        r.vehicleInfo.cvnState == ObdVehicleInfo.FieldState.OK
                                ? join(r.vehicleInfo.cvns) : stateLabel(r.vehicleInfo.cvnState));
                if (r.vehicleInfo.ipt != null) {
                    pdf.drawKeyValue("In-Use Performance (" + (r.vehicleInfo.ipt.compression ? "09 0B Diesel" : "09 08 Spark") + ")",
                            "OBD monitoring conditions " + r.vehicleInfo.ipt.obdConditions
                                    + " · Ignition cycles " + r.vehicleInfo.ipt.ignitionCycles);
                    if (!r.vehicleInfo.ipt.ratios.isEmpty()) {
                        pdf.drawSubHeader("In-Use Monitor Performance Ratios");
                        float[] w2 = {260f, 255f};
                        pdf.drawTableRow(new String[]{"Monitor", "Completions / Conditions (Ratio)"}, w2, true, false, -1, PdfReportWriter.TONE_NONE);
                        for (int i = 0; i < r.vehicleInfo.ipt.ratios.size(); i++) {
                            ObdVehicleInfo.IptRatio ratio = r.vehicleInfo.ipt.ratios.get(i);
                            pdf.drawTableRow(new String[]{ratio.monitor, ratio.formattedRatio()}, w2, false, (i % 2) == 1, -1, PdfReportWriter.TONE_NONE);
                        }
                    }
                } else {
                    pdf.drawKeyValue("In-Use Performance (IPT)", stateLabel(r.vehicleInfo.iptState));
                }
            } else {
                pdf.drawMutedParagraph("Mode 09 ECU identification not run or unavailable.");
            }
        }

        // Section 2: Multi-ECU Health Scan
        pdf.drawSectionHeader(r.engineCodesOnly ? "Engine ECU (OBD-II) Trouble Codes"
                : (r.healthOnly ? "Multi-ECU Health Scan" : "2. Multi-ECU Health Scan"));
        if (r.health != null) {
            pdf.drawParagraph(r.health.headline(), true, 0.07f, 0.14f, 0.18f);
            if (r.health.interrupted && !r.health.interruptedReason.isEmpty()) {
                pdf.drawNoticeBox("Interrupted", r.health.interruptedReason);
            }
            if (r.health.hasCodingDtcs) {
                pdf.drawNoticeBox("Coding DTC Note", "Codes marked [coding] are commonly triggered by ETACS Variant coding changes.");
            }

            List<MultiEcuScan.ModuleResult> responding = filterModules(r.health, true, false, false);
            List<MultiEcuScan.ModuleResult> unscanned = filterModules(r.health, false, true, false);
            List<MultiEcuScan.ModuleResult> silent = filterModules(r.health, false, false, true);

            if (!responding.isEmpty() || !unscanned.isEmpty()) {
                float[] w4 = {140f, 75f, 75f, 225f};
                pdf.drawTableRow(new String[]{"Module (CAN IDs)", "Part #", "Status", "Details"}, w4, true, false, -1, PdfReportWriter.TONE_NONE);
                int rowIdx = 0;
                List<MultiEcuScan.ModuleResult> activeMods = new ArrayList<>();
                activeMods.addAll(responding);
                activeMods.addAll(unscanned);
                for (MultiEcuScan.ModuleResult m : activeMods) {
                    StringBuilder det = new StringBuilder(m.detail);
                    if (!m.modeCoverage.isEmpty()) {
                        if (det.length() > 0) det.append('\n');
                        det.append("OBD modes: ").append(m.modeCoverage);
                    }
                    int modTone = m.status == MultiEcuScan.Status.OK ? PdfReportWriter.TONE_OK
                            : (m.status == MultiEcuScan.Status.FAULT ? PdfReportWriter.TONE_CRITICAL
                            : PdfReportWriter.TONE_WARN);
                    pdf.drawTableRow(new String[]{
                            m.name + "\n" + m.txId + " -> " + m.rxId,
                            m.partNumber.isEmpty() ? "-" : m.partNumber,
                            m.status.name(),
                            det.toString()
                    }, w4, false, (rowIdx++ % 2) == 1, 2, modTone);

                    // Render each DTC and probable-cause hint as paginated bullets beneath the module row (#85, #91).
                    if (!m.dtcs.isEmpty()) {
                        pdf.spacer(2f);
                        for (EtacsDtc.Entry e : m.dtcs) {
                            StringBuilder line = new StringBuilder(e.displayCode());
                            if (!e.rawCodeHex.isEmpty()) line.append(" [").append(e.rawCodeHex).append(']');
                            if (e.codingRelated) line.append(" [coding]");
                            line.append(" (").append(formatDtcState(e)).append(") - ").append(e.fullDescription());
                            pdf.drawBullet(line.toString(), 10f, true, 0.45f, 0.10f, 0.10f);
                            if (!e.hint.isEmpty()) {
                                pdf.drawBullet("Hint: " + e.hint, 20f, false, 0.28f, 0.37f, 0.42f);
                            }
                        }
                        pdf.spacer(4f);
                    }
                }
            }
            if (!silent.isEmpty()) {
                pdf.drawSubHeader("Probed Modules - No Reply (Not Fitted or Asleep)");
                StringBuilder sList = new StringBuilder();
                for (int i = 0; i < silent.size(); i++) {
                    if (i > 0) sList.append("  ·  ");
                    MultiEcuScan.ModuleResult m = silent.get(i);
                    sList.append(m.name).append(" (").append(m.txId).append("->").append(m.rxId).append(')');
                }
                pdf.drawMutedParagraph(sList.toString());
            }
        } else {
            pdf.drawMutedParagraph("Multi-ECU health scan not run or unavailable.");
        }

        // Section 3: Emissions Readiness & Freeze Frame
        if (!r.healthOnly) {
            pdf.drawSectionHeader("3. Emissions Readiness & Freeze Frame");
            if (r.readiness != null) {
                if (r.readiness.statusAvailable) {
                    pdf.drawParagraph(r.readiness.headline() + " · ECU " + r.readiness.source + " · "
                            + (r.readiness.compression ? "Compression ignition (Diesel)" : "Spark ignition (Petrol)")
                            + " · Confirmed emissions DTCs: " + r.readiness.dtcCount, true, 0.07f, 0.14f, 0.18f);
                    float[] w3 = {255f, 130f, 130f};
                    pdf.drawTableRow(new String[]{"Monitor", "Type", "Status"}, w3, true, false, -1, PdfReportWriter.TONE_NONE);
                    int shown = 0;
                    for (ObdReadiness.Monitor m : r.readiness.monitors) {
                        if (!m.available) continue;
                        pdf.drawTableRow(new String[]{
                                m.name,
                                m.continuous ? "Continuous" : "Non-continuous",
                                m.complete ? "READY" : "INCOMPLETE"
                        }, w3, false, (shown++ % 2) == 1, 2,
                                m.complete ? PdfReportWriter.TONE_OK : PdfReportWriter.TONE_WARN);
                    }
                    if (shown == 0) {
                        pdf.drawMutedParagraph("No supported readiness monitors reported.");
                    }
                } else {
                    pdf.drawMutedParagraph("Emissions readiness monitors unavailable (Mode 01 PID 01).");
                }

                pdf.drawSubHeader("Freeze Frame (Mode 02 · Frame 00)");
                if (r.readiness.freezeState == ObdReadiness.FreezeFrameState.PRESENT && !r.readiness.freezeDtc.isEmpty()) {
                    String trig = "Trigger DTC: " + r.readiness.freezeDtc
                            + (r.readiness.freezeDtcDesc.isEmpty() ? "" : " - " + r.readiness.freezeDtcDesc);
                    pdf.drawParagraph(trig, true, 0.57f, 0.11f, 0.11f);
                    if (!r.readiness.freezeItems.isEmpty()) {
                        float[] wf = {260f, 255f};
                        pdf.drawTableRow(new String[]{"Frozen Sensor", "Value"}, wf, true, false, -1, PdfReportWriter.TONE_NONE);
                        for (int i = 0; i < r.readiness.freezeItems.size(); i++) {
                            VehicleCheck.TelemetryItem fi = r.readiness.freezeItems.get(i);
                            pdf.drawTableRow(new String[]{fi.label, fi.value}, wf, false, (i % 2) == 1, -1, PdfReportWriter.TONE_NONE);
                        }
                    } else {
                        pdf.drawMutedParagraph("No additional freeze-frame sensor PIDs returned.");
                    }
                } else if (r.readiness.freezeState == ObdReadiness.FreezeFrameState.NONE_STORED) {
                    pdf.drawMutedParagraph("No freeze frame stored (confirmed 0000).");
                } else {
                    String fd = r.readiness.freezeDetail.isEmpty() ? r.readiness.freezeHeadline() : r.readiness.freezeDetail;
                    pdf.drawMutedParagraph(fd);
                }
            } else {
                pdf.drawMutedParagraph("Emissions readiness and freeze frame not run or unavailable.");
            }

            // Section 4: Engine Sensor Snapshot
            pdf.drawSectionHeader("4. Engine Sensor Snapshot");
            if (r.snapshot != null && !r.snapshot.items.isEmpty()) {
                pdf.drawParagraph(r.snapshotSummary(), true, 0.07f, 0.14f, 0.18f);
                if (r.snapshot.voltageWarn) {
                    pdf.drawNoticeBox("Voltage Warning", "Voltage outside 12-15 V. Verify with a meter.");
                }
                float[] ws = {195f, 145f, 175f};
                for (Map.Entry<String, List<VehicleCheck.TelemetryItem>> g : groupSnapshot(r.snapshot).entrySet()) {
                    pdf.drawSubHeader(g.getKey());
                    pdf.drawTableRow(new String[]{"Sensor", "Reading", "Status / Alert"}, ws, true, false, -1, PdfReportWriter.TONE_NONE);
                    List<VehicleCheck.TelemetryItem> list = g.getValue();
                    for (int i = 0; i < list.size(); i++) {
                        VehicleCheck.TelemetryItem it = list.get(i);
                        SensorStatus st = evaluateSensorStatus(it);
                        pdf.drawTableRow(new String[]{
                                it.label, it.value, st.label
                        }, ws, false, (i % 2) == 1, 2, st.pdfTone);
                    }
                }
                if (!r.supportedPids.isEmpty()) {
                    pdf.drawSubHeader("Advertised Mode 01 PIDs");
                    pdf.drawMonoBlock(r.supportedPids);
                }
            } else {
                pdf.drawMutedParagraph("Engine sensor snapshot unavailable.");
            }
        }

        return pdf.build("Diamond Controller " + r.appVersion + " · Read-only offline report (VIN masked)");
    }

    static String escapeHtml(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': out.append("&amp;"); break;
                case '<': out.append("&lt;"); break;
                case '>': out.append("&gt;"); break;
                case '"': out.append("&quot;"); break;
                case '\'': out.append("&#39;"); break;
                default: out.append(c);
            }
        }
        return out.toString();
    }

    static String escapeMd(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': out.append("\\\\"); break;
                case '|': out.append("\\|"); break;
                case '<': out.append("&lt;"); break;
                case '>': out.append("&gt;"); break;
                case '*': out.append("\\*"); break;
                case '_': out.append("\\_"); break;
                case '`': out.append("\\`"); break;
                case '[': out.append("\\["); break;
                case ']': out.append("\\]"); break;
                case '\r':
                    if (i + 1 < s.length() && s.charAt(i + 1) == '\n') i++;
                    out.append(' ');
                    break;
                case '\n':
                    out.append(' ');
                    break;
                default:
                    out.append(c);
            }
        }
        return out.toString();
    }

    static String formatMdCode(String s) {
        if (s == null || s.isEmpty()) return "``";
        String clean = s.replace("\r\n", " ").replace("\n", " ").replace("\r", " ").replace("|", "\\|");
        int maxRun = 0, run = 0;
        for (int i = 0; i < clean.length(); i++) {
            if (clean.charAt(i) == '`') {
                run++;
                if (run > maxRun) maxRun = run;
            } else {
                run = 0;
            }
        }
        StringBuilder fence = new StringBuilder(maxRun + 1);
        for (int i = 0; i <= maxRun; i++) fence.append('`');
        boolean pad = clean.startsWith("`") || clean.endsWith("`")
                || (clean.startsWith(" ") && clean.endsWith(" ") && !clean.trim().isEmpty());
        return pad ? (fence + " " + clean + " " + fence) : (fence + clean + fence);
    }

    private static String stateLabel(ObdVehicleInfo.FieldState st) {
        if (st == null) return "Unavailable";
        switch (st) {
            case OK: return "OK";
            case UNSUPPORTED: return "Not supported by ECU";
            case DECLINED: return "Declined by ECU";
            case INVALID: return "Invalid reply";
            default: return "Unavailable";
        }
    }

    private static String join(List<String> items) {
        if (items == null || items.isEmpty()) return "—";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(items.get(i));
        }
        return sb.toString();
    }
}
