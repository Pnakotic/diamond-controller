package app.asx.adaptercheck;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Pure-JVM One-Tap Complete Vehicle Inspection Report builder.
 * Combines Mode 09 ECU Info, Multi-ECU Health Scan, Emissions Readiness & Freeze Frame,
 * and Engine Snapshot into both plain text and a self-contained, offline, print-ready HTML report.
 * Always masks VINs and strictly escapes all HTML entities.
 */
final class InspectionReport {
    static final class Report {
        final String timestamp;
        final String appVersion;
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
        final String html;

        Report(String timestamp, String appVersion, ObdVehicleInfo.Report vehicleInfo,
               MultiEcuScan.Report health, ObdReadiness.Report readiness,
               VehicleCheck.TelemetryFrame snapshot) {
            this(timestamp, appVersion, vehicleInfo, health, readiness, snapshot, -1, -1, false, "");
        }

        Report(String timestamp, String appVersion, ObdVehicleInfo.Report vehicleInfo,
               MultiEcuScan.Report health, ObdReadiness.Report readiness,
               VehicleCheck.TelemetryFrame snapshot,
               int snapshotReceivedAdvertised, int snapshotExpectedAdvertised,
               boolean snapshotPartialFlag, String interruptionReason) {
            this.timestamp = timestamp == null ? "" : timestamp;
            this.appVersion = appVersion == null ? "" : appVersion;
            this.vehicleInfo = vehicleInfo;
            this.health = health;
            this.readiness = readiness;
            this.snapshot = snapshot;
            this.interruptionReason = interruptionReason == null ? "" : interruptionReason.trim();
            String vinForProfile = (vehicleInfo != null && vehicleInfo.vinState == ObdVehicleInfo.FieldState.OK)
                    ? vehicleInfo.vin : "";
            this.maskedVin = BackupLibrary.maskVin(vinForProfile);
            this.vehicleId = DiagnosticHistory.vehicleIdFromVin(vinForProfile);
            this.profileKey = DiagnosticHistory.deriveProfileKey(health, vinForProfile);

            this.snapshotMeasuredCount = countMeasuredSensors(snapshot);
            this.snapshotReceivedAdvertised = snapshotReceivedAdvertised;
            this.snapshotExpectedAdvertised = snapshotExpectedAdvertised;
            int missingAdvertised = computeMissingAdvertised(snapshot, snapshotReceivedAdvertised, snapshotExpectedAdvertised);
            this.snapshotIncomplete = (snapshot == null)
                    || snapshotMeasuredCount == 0
                    || snapshotPartialFlag
                    || missingAdvertised > 0;

            List<String> gaps = new ArrayList<>();
            if (!this.interruptionReason.isEmpty()) {
                gaps.add(this.interruptionReason);
            }
            evaluateMode09Coverage(vehicleInfo, gaps);
            evaluateHealthCoverage(health, this.interruptionReason, gaps);
            evaluateReadinessCoverage(readiness, gaps);
            evaluateSnapshotCoverage(snapshot, snapshotMeasuredCount, missingAdvertised, snapshotPartialFlag, gaps);

            this.coverageGaps = Collections.unmodifiableList(gaps);
            this.partial = !this.coverageGaps.isEmpty();
            this.headline = buildHeadline();
            this.text = formatPlainText(this);
            this.html = formatHtml(this);
        }

        byte[] htmlBytes() {
            return html.getBytes(StandardCharsets.UTF_8);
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
            return "Diamond-Inspection-" + cleanProfile + "-" + dateStamp + ext;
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
            if (readiness != null && readiness.statusAvailable) {
                sb.append(" · ").append(readiness.readyCount).append(" Ready / ")
                  .append(readiness.incompleteCount).append(" Incomplete");
            }
            if (partial) sb.append(" · partial");
            return sb.toString();
        }
    }

    private InspectionReport() {}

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

    private static void evaluateHealthCoverage(MultiEcuScan.Report health, String interruptionReason, List<String> gaps) {
        if (health == null) {
            if (interruptionReason.isEmpty()) {
                gaps.add("Multi-ECU health scan not run");
            }
            return;
        }
        if (health.incomplete) {
            if (!health.interruptedReason.isEmpty()) {
                if (!health.interruptedReason.equals(interruptionReason)) {
                    gaps.add("Multi-ECU health scan incomplete (" + health.interruptedReason + ")");
                }
            } else {
                gaps.add("Multi-ECU health scan incomplete");
            }
        }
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

    static String formatPlainText(Report r) {
        StringBuilder sb = new StringBuilder();
        sb.append("DIAMOND CONTROLLER · VEHICLE INSPECTION REPORT\n");
        sb.append("==============================================\n");
        if (!r.appVersion.isEmpty()) sb.append("App version · ").append(r.appVersion).append('\n');
        if (!r.timestamp.isEmpty()) sb.append("Inspected · ").append(r.timestamp).append('\n');
        sb.append("Vehicle profile · ").append(r.profileKey).append('\n');
        sb.append("Summary · ").append(r.headline).append('\n');
        sb.append("Coverage · ").append(r.partial ? "Partial" : "Complete (all 4 steps)").append('\n');
        if (!r.interruptionReason.isEmpty()) {
            sb.append("Interruption · ").append(r.interruptionReason).append('\n');
        }
        if (!r.coverageGaps.isEmpty()) {
            sb.append("Coverage notes · ").append(join(r.coverageGaps)).append('\n');
        }

        sb.append("\n[1. ECU Identification (Mode 09)]\n");
        if (r.vehicleInfo != null) {
            sb.append(r.vehicleInfo.text).append('\n');
        } else {
            sb.append("Mode 09 ECU Info not run or unavailable.\n");
        }

        sb.append("\n[2. Multi-ECU Health Scan]\n");
        if (r.health != null) {
            sb.append(r.health.text).append('\n');
        } else {
            sb.append("Multi-ECU Health Scan not run or unavailable.\n");
        }

        sb.append("\n[3. Emissions Readiness & Freeze Frame]\n");
        if (r.readiness != null) {
            sb.append(r.readiness.text).append('\n');
        } else {
            sb.append("Emissions Readiness not run or unavailable.\n");
        }

        sb.append("\n[4. Engine Sensor Snapshot]\n");
        if (r.snapshot != null && !r.snapshot.items.isEmpty()) {
            sb.append("Snapshot coverage · ").append(r.snapshotSummary()).append('\n');
            for (VehicleCheck.TelemetryItem it : r.snapshot.items) {
                sb.append("• ").append(it.label).append(" · ").append(it.value);
                SensorAlerts.Alert al = SensorAlerts.evaluate(it.label, it.value);
                if (al.isActive()) sb.append("  [").append(al.message).append(']');
                sb.append('\n');
            }
        } else {
            sb.append("Engine sensor snapshot unavailable.\n");
        }
        return sb.toString();
    }

    static String formatHtml(Report r) {
        StringBuilder h = new StringBuilder(4096);
        h.append("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
         .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n")
         .append("<title>Diamond Controller Inspection · ").append(escapeHtml(r.profileKey)).append("</title>\n")
         .append("<style>\n")
         .append("*{box-sizing:border-box}body{margin:0 auto;padding:24px;max-width:920px;font:14px/1.5 system-ui,-apple-system,sans-serif;color:#12242e;background:#f5f8fa}\n")
         .append("header{background:#0b3b3c;color:#fff;padding:20px 24px;border-radius:14px;margin-bottom:18px}\n")
         .append("header small{display:block;letter-spacing:.08em;text-transform:uppercase;opacity:.8;font-weight:700}\n")
         .append("header h1{margin:4px 0 6px;font-size:22px}header p{margin:0;opacity:.92}\n")
         .append("section{background:#fff;border:1px solid #d5e1e6;border-radius:12px;padding:16px 20px;margin-bottom:14px}\n")
         .append("h2{margin:0 0 10px;font-size:16px;color:#0b3b3c;border-bottom:1px solid #e6eff2;padding-bottom:6px}\n")
         .append("h3{margin:14px 0 8px;font-size:14px;color:#0b3b3c}\n")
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
         .append("footer{font-size:12px;color:#5b727e;text-align:center;margin-top:16px}\n")
         .append("@media print{body{background:#fff;padding:0}section,header,.notice{break-inside:avoid}}\n")
         .append("</style>\n</head>\n<body>\n");

        h.append("<header>\n<small>Diamond Controller ")
         .append(escapeHtml(r.appVersion)).append(" · Read-Only Workshop Inspection</small>\n")
         .append("<h1>").append(escapeHtml(r.profileKey)).append("</h1>\n")
         .append("<p>").append(escapeHtml(r.timestamp)).append(" · ").append(escapeHtml(r.headline)).append("</p>\n")
         .append("</header>\n");

        if (r.partial && !r.coverageGaps.isEmpty()) {
            h.append("<div class=\"notice\"><strong>Partial inspection coverage:</strong> ")
             .append(escapeHtml(join(r.coverageGaps))).append("</div>\n");
        }

        // Section 1: Mode 09 ECU Identification
        h.append("<section>\n<h2>1. ECU Identification (Mode 09)</h2>\n");
        if (r.vehicleInfo != null) {
            h.append("<table><tbody>\n");
            h.append("<tr><th>VIN (masked)</th><td>").append(escapeHtml(
                    r.vehicleInfo.vinState == ObdVehicleInfo.FieldState.OK
                            ? r.vehicleInfo.maskedVin : stateLabel(r.vehicleInfo.vinState))).append("</td></tr>\n");
            h.append("<tr><th>Calibration IDs (09 04)</th><td>").append(escapeHtml(
                    r.vehicleInfo.calIdState == ObdVehicleInfo.FieldState.OK
                            ? join(r.vehicleInfo.calibrationIds) : stateLabel(r.vehicleInfo.calIdState))).append("</td></tr>\n");
            h.append("<tr><th>Calibration Verification (CVN 09 06)</th><td>").append(escapeHtml(
                    r.vehicleInfo.cvnState == ObdVehicleInfo.FieldState.OK
                            ? join(r.vehicleInfo.cvns) : stateLabel(r.vehicleInfo.cvnState))).append("</td></tr>\n");
            if (r.vehicleInfo.ipt != null) {
                h.append("<tr><th>In-Use Performance (IPT)</th><td>")
                 .append(escapeHtml("OBD conditions " + r.vehicleInfo.ipt.obdConditions
                         + " · Ignition cycles " + r.vehicleInfo.ipt.ignitionCycles))
                 .append("</td></tr>\n");
            } else {
                h.append("<tr><th>In-Use Performance (IPT)</th><td>")
                 .append(escapeHtml(stateLabel(r.vehicleInfo.iptState))).append("</td></tr>\n");
            }
            h.append("</tbody></table>\n");
        } else {
            h.append("<p>Mode 09 ECU identification not run or unavailable.</p>\n");
        }
        h.append("</section>\n");

        // Section 2: Multi-ECU Health Scan
        h.append("<section>\n<h2>2. Multi-ECU Health Scan</h2>\n");
        if (r.health != null) {
            h.append("<p>").append(escapeHtml(r.health.headline())).append("</p>\n");
            if (r.health.interrupted && !r.health.interruptedReason.isEmpty()) {
                h.append("<p><span class=\"badge warn\">INTERRUPTED</span> ")
                 .append(escapeHtml(r.health.interruptedReason)).append("</p>\n");
            }
            h.append("<table><thead><tr><th>Module</th><th>Part #</th><th>Status</th><th>Details &amp; Trouble Codes</th></tr></thead><tbody>\n");
            for (MultiEcuScan.ModuleResult m : r.health.modules) {
                if (m.status == MultiEcuScan.Status.NO_REPLY) continue;
                String badgeCls = m.status == MultiEcuScan.Status.OK ? "ok"
                        : (m.status == MultiEcuScan.Status.FAULT ? "err" : "warn");
                h.append("<tr><td><strong>").append(escapeHtml(m.name)).append("</strong><br><small>")
                 .append(escapeHtml(m.txId + " → " + m.rxId)).append("</small></td><td>")
                 .append(escapeHtml(m.partNumber.isEmpty() ? "—" : m.partNumber)).append("</td><td><span class=\"badge ")
                 .append(badgeCls).append("\">").append(escapeHtml(m.status.name())).append("</span></td><td>")
                 .append(escapeHtml(m.detail));
                if (!m.dtcs.isEmpty()) {
                    h.append("<ul class=\"dtc\">");
                    for (EtacsDtc.Entry e : m.dtcs) {
                        h.append("<li><strong>").append(escapeHtml(e.displayCode())).append("</strong> (")
                         .append(escapeHtml(e.stateLabel)).append(") — ")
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
            h.append("</tbody></table>\n");
        } else {
            h.append("<p>Multi-ECU health scan not run or unavailable.</p>\n");
        }
        h.append("</section>\n");

        // Section 3: Emissions Readiness & Freeze Frame (freeze frame rendered independently of readiness availability, #74)
        h.append("<section>\n<h2>3. Emissions Readiness &amp; Freeze Frame</h2>\n");
        if (r.readiness != null) {
            if (r.readiness.statusAvailable) {
                h.append("<p>").append(escapeHtml(r.readiness.headline())).append("</p>\n");
                h.append("<table><thead><tr><th>Monitor</th><th>Status</th></tr></thead><tbody>\n");
                int renderedMonitors = 0;
                for (ObdReadiness.Monitor m : r.readiness.monitors) {
                    if (!m.available) continue;
                    renderedMonitors++;
                    h.append("<tr><td>").append(escapeHtml(m.name)).append("</td><td><span class=\"badge ")
                     .append(m.complete ? "ok\">READY" : "warn\">INCOMPLETE").append("</span></td></tr>\n");
                }
                if (renderedMonitors == 0) {
                    h.append("<tr><td colspan=\"2\">No supported readiness monitors reported.</td></tr>\n");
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

        // Section 4: Engine Sensor Snapshot
        h.append("<section>\n<h2>4. Engine Sensor Snapshot</h2>\n");
        if (r.snapshot != null && !r.snapshot.items.isEmpty()) {
            h.append("<p>").append(escapeHtml(r.snapshotSummary())).append("</p>\n");
            h.append("<div class=\"grid\">\n");
            for (VehicleCheck.TelemetryItem it : r.snapshot.items) {
                SensorAlerts.Alert al = SensorAlerts.evaluate(it.label, it.value);
                h.append("<div class=\"card\"><div class=\"k\">").append(escapeHtml(it.label))
                 .append("</div><div class=\"v\">").append(escapeHtml(it.value)).append("</div>");
                if (al.isActive()) {
                    String cls = al.level == SensorAlerts.Level.CRITICAL ? "err"
                            : (al.level == SensorAlerts.Level.WARN ? "warn" : "muted");
                    h.append("<span class=\"badge ").append(cls).append("\">")
                     .append(escapeHtml(al.message)).append("</span>");
                }
                h.append("</div>\n");
            }
            h.append("</div>\n");
        } else {
            h.append("<p>Engine sensor snapshot unavailable.</p>\n");
        }
        h.append("</section>\n");

        h.append("<footer>Generated locally by Diamond Controller (offline, VIN masked, read-only inspection).</footer>\n")
         .append("</body>\n</html>\n");
        return h.toString();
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
