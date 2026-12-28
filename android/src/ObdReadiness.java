package app.asx.adaptercheck;

import java.util.*;

/**
 * Decodes SAE J1979 OBD-II Mode 01 PID 01 (emissions readiness monitors for both
 * compression-ignition diesel and spark-ignition petrol engines) and Mode 02
 * freeze-frame snapshot replies. Strictly read-only.
 */
final class ObdReadiness {
    static final class Monitor {
        final String name;
        final boolean continuous;
        final boolean available;
        final boolean complete;

        Monitor(String name, boolean continuous, boolean available, boolean complete) {
            this.name = name;
            this.continuous = continuous;
            this.available = available;
            this.complete = complete;
        }
    }

    static final class MonitorStatus {
        final boolean milOn;
        final int dtcCount;
        final boolean compression;
        final List<Monitor> monitors;

        MonitorStatus(boolean milOn, int dtcCount, boolean compression, List<Monitor> monitors) {
            this.milOn = milOn;
            this.dtcCount = dtcCount;
            this.compression = compression;
            this.monitors = Collections.unmodifiableList(monitors);
        }
    }

    static final class Report {
        final String timestamp;
        final String source;
        final boolean milOn;
        final int dtcCount;
        final boolean compression;
        final List<Monitor> monitors;
        final int readyCount;
        final int incompleteCount;
        final String freezeDtc;
        final String freezeDtcDesc;
        final List<VehicleCheck.TelemetryItem> freezeItems;
        final String text;

        Report(String timestamp, String source, MonitorStatus status,
               String freezeDtc, List<VehicleCheck.TelemetryItem> freezeItems) {
            this.timestamp = timestamp == null ? "" : timestamp;
            this.source = source == null ? "" : source;
            this.milOn = status != null && status.milOn;
            this.dtcCount = status == null ? 0 : status.dtcCount;
            this.compression = status != null && status.compression;
            this.monitors = status == null ? Collections.emptyList() : status.monitors;
            int ready = 0, inc = 0;
            for (Monitor m : this.monitors) {
                if (!m.available) continue;
                if (m.complete) ready++;
                else inc++;
            }
            this.readyCount = ready;
            this.incompleteCount = inc;
            this.freezeDtc = freezeDtc == null ? "" : freezeDtc;
            this.freezeDtcDesc = this.freezeDtc.isEmpty() ? "" : DtcCatalog.describe(this.freezeDtc);
            this.freezeItems = freezeItems == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(freezeItems));
            this.text = formatText();
        }

        String headline() {
            String mil = milOn ? "MIL ON" : "MIL off";
            String mon = incompleteCount == 0
                    ? readyCount + " monitors ready"
                    : readyCount + " ready · " + incompleteCount + " incomplete";
            return mil + " · " + mon;
        }

        private String formatText() {
            StringBuilder sb = new StringBuilder();
            sb.append("OBD-II Readiness & Freeze Frame · ").append(timestamp).append('\n');
            sb.append("ECU ").append(source)
              .append(" · ").append(compression ? "Compression ignition (Diesel)" : "Spark ignition (Petrol)").append('\n');
            sb.append("MIL ").append(milOn ? "ON" : "off")
              .append(" · Confirmed emissions DTCs: ").append(dtcCount).append('\n');

            sb.append("\nEmissions readiness monitors\n");
            if (monitors.isEmpty()) {
                sb.append("• Readiness status unavailable.\n");
            } else {
                for (Monitor m : monitors) {
                    if (!m.available) continue;
                    sb.append("• ").append(m.name)
                      .append(m.continuous ? " (continuous)" : "")
                      .append("  —  ").append(m.complete ? "READY" : "INCOMPLETE").append('\n');
                }
            }

            sb.append("\nFreeze Frame (Mode 02 · Frame 00)\n");
            if (freezeDtc.isEmpty()) {
                sb.append("No freeze frame stored.\n");
            } else {
                sb.append("Trigger DTC  ").append(freezeDtc).append(" — ").append(freezeDtcDesc).append('\n');
                if (freezeItems.isEmpty()) {
                    sb.append("No additional freeze-frame sensor PIDs returned.\n");
                } else {
                    for (VehicleCheck.TelemetryItem item : freezeItems) {
                        sb.append(item.label).append("  ").append(item.value).append('\n');
                    }
                }
            }
            return sb.toString().trim();
        }
    }

    static final Parameter[] FREEZE_PIDS = {
            Parameter.LOAD, Parameter.COOLANT, Parameter.INTAKE_PRESSURE, Parameter.BAROMETER,
            Parameter.RPM, Parameter.SPEED, Parameter.INTAKE_TEMP, Parameter.FLOW,
            Parameter.RAIL, Parameter.EGR
    };

    private ObdReadiness() {}

    /**
     * Decodes a 4-byte (8-hex-char) Mode 01 PID 01 payload into full readiness monitor status.
     */
    static MonitorStatus decodeMonitors(String hex) {
        if (hex == null || hex.length() != 8 || !hex.matches("[0-9A-Fa-f]{8}")) {
            throw new IllegalArgumentException("Expected 4-byte PID 01 payload.");
        }
        int a = Integer.parseInt(hex.substring(0, 2), 16);
        int b = Integer.parseInt(hex.substring(2, 4), 16);
        int c = Integer.parseInt(hex.substring(4, 6), 16);
        int d = Integer.parseInt(hex.substring(6, 8), 16);

        boolean milOn = (a & 0x80) != 0;
        int dtcCount = a & 0x7F;
        boolean compression = (b & 0x08) != 0;

        List<Monitor> list = new ArrayList<>();
        // Continuous monitors (Byte B: bits 0..2 available, bits 4..6 incomplete)
        list.add(new Monitor("Misfire", true, (b & 0x01) != 0, (b & 0x10) == 0));
        list.add(new Monitor("Fuel system", true, (b & 0x02) != 0, (b & 0x20) == 0));
        list.add(new Monitor("Components", true, (b & 0x04) != 0, (b & 0x40) == 0));

        // Non-continuous monitors (Byte C available, Byte D incomplete)
        if (compression) {
            addMonitor(list, "NMHC catalyst", c, d, 0);
            addMonitor(list, "NOx / SCR aftertreatment", c, d, 1);
            addMonitor(list, "Boost pressure", c, d, 3);
            addMonitor(list, "Exhaust gas sensor", c, d, 5);
            addMonitor(list, "PM filter (DPF)", c, d, 6);
            addMonitor(list, "EGR / VVT system", c, d, 7);
        } else {
            addMonitor(list, "Catalyst", c, d, 0);
            addMonitor(list, "Heated catalyst", c, d, 1);
            addMonitor(list, "Evaporative system", c, d, 2);
            addMonitor(list, "Secondary air system", c, d, 3);
            addMonitor(list, "Oxygen sensor", c, d, 5);
            addMonitor(list, "Oxygen sensor heater", c, d, 6);
            addMonitor(list, "EGR / VVT system", c, d, 7);
        }
        return new MonitorStatus(milOn, dtcCount, compression, list);
    }

    private static void addMonitor(List<Monitor> list, String name, int availMask, int incMask, int bit) {
        int flag = 1 << bit;
        boolean avail = (availMask & flag) != 0;
        boolean complete = (incMask & flag) == 0;
        list.add(new Monitor(name, false, avail, complete));
    }

    /**
     * Extracts the data bytes of a single-frame OBD-II Mode 02 (frame 00) CAN reply
     * (e.g. "7E8054202000401" for request "020200", count=2 -> "0401").
     * Returns null if NO DATA, negative response (7F02..), or not from source ECU.
     */
    static String parseMode02Reply(String reply, String source, String pidHex, int count) {
        if (reply == null || source == null || pidHex == null) return null;
        String command = "02" + pidHex.toUpperCase(Locale.ROOT) + "00";
        String expectedPrefix = String.format(Locale.ROOT, "0%X42%s00", count + 3, pidHex.toUpperCase(Locale.ROOT));
        int end = 8 + count * 2;
        for (String line : reply.toUpperCase(Locale.ROOT).split("[\\r\\n]+")) {
            String s = line.replaceAll("\\s+", "");
            if (s.startsWith(command)) s = s.substring(command.length());
            if (s.startsWith("SEARCHING...")) s = s.substring(12);
            if (s.isEmpty() || s.equals("NODATA")) continue;
            if (!s.matches("7E[89A-F][0-9A-F]+")) continue;
            String ecu = s.substring(0, 3);
            if (!ecu.equals(source)) continue;
            String hex = s.substring(3);
            if (hex.length() == 17 && hex.startsWith("8")) hex = hex.substring(1);
            if (hex.startsWith("037F02")) return null;
            if ((hex.length() == end || hex.length() == 16) && hex.startsWith(expectedPrefix)) {
                return hex.substring(8, end);
            }
        }
        return null;
    }

    static String decodeFreezeDtc(String hex4) {
        if (hex4 == null || hex4.length() != 4 || !hex4.matches("[0-9A-Fa-f]{4}")) return "";
        int raw = Integer.parseInt(hex4, 16);
        if (raw == 0) return "";
        return "" + "PCBU".charAt(raw >>> 14) + String.format(Locale.ROOT, "%04X", raw & 0x3FFF);
    }
}
