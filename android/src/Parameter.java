package app.asx.adaptercheck;

import java.util.Locale;

enum Parameter {
    MODULE(0x42, 2, "ECU voltage"),
    RPM(0x0C, 2, "Engine speed"),
    COOLANT(0x05, 1, "Coolant"),
    SPEED(0x0D, 1, "Vehicle speed"),
    MONITORS(0x01, 4, "Engine monitor"),
    LOAD(0x04, 1, "Engine load"),
    INTAKE_PRESSURE(0x0B, 1, "Manifold absolute pressure"),
    INTAKE_TEMP(0x0F, 1, "Intake air"),
    FLOW(0x10, 2, "Air mass flow"),
    THROTTLE(0x11, 1, "Throttle position"),
    STANDARD(0x1C, 1, "OBD standard"),
    RUNTIME(0x1F, 2, "Engine run time"),
    DISTANCE_MIL(0x21, 2, "Distance with engine light on"),
    RAIL(0x23, 2, "Fuel rail gauge pressure"),
    EGR(0x2C, 1, "Commanded EGR"),
    EGR_ERROR(0x2D, 1, "EGR error"),
    WARMUPS(0x30, 1, "Warm-ups since codes cleared"),
    DISTANCE(0x31, 2, "Distance since codes cleared"),
    BAROMETER(0x33, 1, "Barometric pressure"),
    CATALYST(0x3C, 2, "Catalyst temp, bank 1 sensor 1"),
    RELATIVE(0x45, 1, "Relative throttle"),
    PEDAL_D(0x49, 1, "Pedal position D"),
    PEDAL_E(0x4A, 1, "Pedal position E"),
    ACTUATOR(0x4C, 1, "Commanded throttle"),
    TIME_MIL(0x4D, 2, "Run time with engine light on"),
    TIME_CLEAR(0x4E, 2, "Time since codes cleared"),
    TIMING_ADV(0x0E, 1, "Timing advance"),
    FUEL_LEVEL(0x2F, 1, "Fuel tank level"),
    CATALYST_S2(0x3E, 2, "Catalyst / DPF temp, B1S2"),
    AMBIENT_TEMP(0x46, 1, "Ambient air temp"),
    OIL_TEMP(0x5C, 1, "Engine oil temp"),
    FUEL_RATE(0x5E, 2, "Engine fuel rate");

    final int pid, size;
    final String label, query;

    Parameter(int pid, int size, String label) {
        this.pid = pid;
        this.size = size;
        this.label = label;
        query = String.format(Locale.ROOT, "01%02X", pid);
    }

    private static String format(String pattern, double value) {
        return String.format(Locale.ROOT, pattern, value);
    }

    String decode(String hex) {
        if (hex.length() != size * 2 || !hex.matches("[A-Fa-f0-9]+")) throw new IllegalArgumentException();
        int raw = (int)Long.parseLong(hex, 16);
        switch (this) {
            case MODULE: return format("%.3f V", raw / 1000.0);
            case RPM: return (raw % 4 == 0 ? Integer.toString(raw / 4) : Double.toString(raw / 4.0)) + " rpm";
            case COOLANT: case INTAKE_TEMP: case AMBIENT_TEMP: case OIL_TEMP: return (raw - 40) + " °C";
            case SPEED: return raw + " km/h";
            case MONITORS:
                int a = raw >>> 24, b = raw >>> 16 & 255;
                return "MIL " + ((a & 128) != 0 ? "on" : "off") + ", stored codes " + (a & 127)
                    + ", " + ((b & 8) != 0 ? "compression" : "spark") + " ignition";
            case LOAD: case THROTTLE: case RELATIVE: case EGR:
            case PEDAL_D: case PEDAL_E: case ACTUATOR: case FUEL_LEVEL:
                return format("%.1f%%", raw * 100.0 / 255);
            case INTAKE_PRESSURE: case BAROMETER: return raw + " kPa";
            case FLOW: return format("%.2f g/s", raw / 100.0);
            case STANDARD:
                String[] names = {"Unspecified", "OBD-II (CARB)", "OBD (EPA)", "OBD and OBD-II",
                    "OBD-I", "No OBD compliance", "EOBD", "EOBD and OBD-II", "EOBD and OBD",
                    "EOBD, OBD and OBD-II", "JOBD", "JOBD and OBD-II", "JOBD and EOBD", "JOBD, EOBD and OBD-II"};
                return (raw < names.length ? names[raw] : "Standard identifier") + " (0x" + hex + ")";
            case RUNTIME: return raw + " s";
            case DISTANCE: case DISTANCE_MIL: return raw + " km";
            case RAIL: return raw * 10 + " kPa";
            case EGR_ERROR: return format("%.1f%%", (raw - 128) * 100.0 / 128);
            case WARMUPS: return Integer.toString(raw);
            case CATALYST: case CATALYST_S2: return format("%.1f °C", raw / 10.0 - 40);
            case TIME_CLEAR: case TIME_MIL: return raw + " min";
            case TIMING_ADV: return format("%.1f°", raw / 2.0 - 64.0);
            case FUEL_RATE: return format("%.2f L/h", raw / 20.0);
            default: throw new AssertionError(this);
        }
    }
}
