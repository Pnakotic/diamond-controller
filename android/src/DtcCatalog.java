package app.asx.adaptercheck;

import java.util.*;

/**
 * Offline diagnostic trouble code (DTC) catalog for Mitsubishi ASX / RVR / Outlander Sport
 * ETACS, CAN network, chassis, and OBD-II powertrain codes, with SAE J2012 fallback classification.
 */
final class DtcCatalog {
    private static final Map<String, String> DESCRIPTIONS = new HashMap<>();
    private static final Set<String> CODING_RELATED = new HashSet<>();

    static {
        // --- Coding / Configuration / VIN related (ETACS & sibling ECUs) ---
        putCoding("B222C", "ETACS coding incomplete or not finalized");
        putCoding("B2204", "ECU configuration / variant coding mismatch");
        putCoding("B2206", "Current VIN missing or mismatched");
        putCoding("B2207", "ECU internal ROM / EEPROM fault");
        putCoding("B222A", "Vehicle line / variant coding mismatch");
        putCoding("U1415", "Coding / variant data not configured or incomplete");
        putCoding("U1416", "Implausible coding data received");
        putCoding("U1417", "Implausible coding / variant data (check ESS or Variant compatibility)");
        putCoding("U1418", "Implausible coding data from ETACS");
        putCoding("U1419", "Implausible coding / sensor variant data");
        putCoding("U1190", "No receive fault detection signal / CAN bus coding error");

        // --- Power supply & ignition (ETACS / Body) ---
        put("B2100", "Battery voltage low (ECU power supply)");
        put("B2101", "Ignition switch (IG1) circuit low / stuck");
        put("B2102", "Ignition switch (IG1) circuit high");
        put("B2103", "Ignition switch (ACC) circuit fault");
        put("B2104", "Battery voltage high (ECU power supply)");
        put("B210A", "System voltage low");
        put("B210B", "System voltage high");
        put("B210D", "Battery voltage low");
        put("B210E", "Battery voltage high");

        // --- Lighting, DRL, Headlamps, Auto-leveling & RLS ---
        put("B1600", "Headlamp low beam (left) circuit fault");
        put("B1601", "Headlamp low beam (right) circuit fault");
        put("B1602", "Headlamp high beam circuit fault");
        put("B1603", "Tail / position lamp circuit fault");
        put("B1604", "Front fog lamp circuit fault");
        put("B1605", "Rear fog lamp circuit fault");
        put("B1606", "DRL (Daytime Running Lamp) circuit fault");
        put("B1607", "Stop / brake lamp circuit fault");
        put("B1608", "Turn signal lamp (left) circuit fault");
        put("B1609", "Turn signal lamp (right) circuit fault");
        put("B160A", "Hazard switch circuit fault");
        put("B160B", "Room / interior lamp circuit fault");
        put("B1610", "Headlamp washer circuit fault");
        put("B1614", "Auto lamp / light sensor circuit fault");
        put("B1615", "Rain / light sensor (RLS) communication fault");
        put("B1616", "Rain / light sensor (RLS) internal fault");
        put("B1620", "Headlamp auto-leveling front height sensor fault");
        put("B1621", "Headlamp auto-leveling rear height sensor fault");
        put("B1622", "Headlamp auto-leveling actuator fault");
        put("B1690", "Column switch (lighting / wiper) LIN communication error");

        // --- Wipers, Mirrors, Windows & Locks ---
        put("B1700", "Front wiper auto-stop / motor circuit fault");
        put("B1701", "Front wiper relay / control circuit fault");
        put("B1702", "Rear wiper circuit fault");
        put("B1703", "Washer motor circuit fault");
        put("B1720", "Door lock actuator / relay circuit fault");
        put("B1721", "Door unlock actuator / relay circuit fault");
        put("B1722", "Deadlock actuator circuit fault");
        put("B1723", "Tailgate / liftgate latch switch fault");
        put("B1730", "Power window switch / communication fault");
        put("B1731", "Sunroof control / communication fault");
        put("B1740", "Folding mirror motor / control circuit fault");
        put("B1761", "VIN not programmed / odometer mismatch");

        // --- Keyless Entry (RKE), KOS, WCM & Immobilizer ---
        put("B1A00", "Keyless / KOS key 1 internal error");
        put("B1A01", "Keyless / KOS key 2 internal error");
        put("B1A02", "Keyless / KOS key 3 internal error");
        put("B1A03", "Keyless / KOS key 4 internal error");
        put("B1A08", "Keyless / KOS key 1 rolling-code performance");
        put("B1A09", "Keyless / KOS key 2 rolling-code performance");
        put("B1A0A", "Keyless / KOS key 3 rolling-code performance");
        put("B1A0B", "Keyless / KOS key 4 rolling-code performance");
        put("B1A10", "Keyless / KOS key 1 battery low");
        put("B1A11", "Keyless / KOS key 2 battery low");
        put("B1A12", "Keyless / KOS key 3 battery low");
        put("B1A13", "Keyless / KOS key 4 battery low");
        put("B1A20", "Immobilizer / WCM antenna circuit fault");
        put("B1A24", "Key not programmed / transponder not registered");
        put("B1A25", "Key transponder authentication failed");
        put("B1A28", "ECM / Immobilizer authentication mismatch");
        put("B1A35", "Transponder communication error");
        put("B2400", "KOS interior antenna fault");
        put("B2401", "KOS exterior antenna (driver) fault");
        put("B2402", "KOS exterior antenna (passenger) fault");
        put("B2403", "KOS tailgate antenna fault");
        put("B240A", "Steering lock (ESCL) communication / actuator fault");
        put("B2410", "Security alarm siren communication / circuit fault");
        put("B2411", "Security alarm interior motion / tilt sensor fault");

        // --- A/C & Climate Control ---
        put("B1000", "A/C control panel communication error");
        put("B1003", "A/C mode dial switch error");
        put("B1011", "Cabin temperature sensor circuit fault");
        put("B1012", "Ambient outside air temperature sensor fault");
        put("B1013", "Evaporator temperature sensor fault");
        put("B1020", "A/C air mix damper actuator fault");
        put("B1021", "A/C mode damper actuator fault");
        put("B1030", "A/C refrigerant pressure sensor fault");

        // --- CAN Network & Inter-ECU Communication (U0xxx / U1xxx) ---
        put("U0001", "High-speed CAN bus off / communication fault");
        put("U0019", "Low-speed / body CAN-B bus off");
        put("U0100", "Lost communication with Engine ECU (ECM)");
        put("U0101", "Lost communication with Transmission ECU (TCM / CVT)");
        put("U0103", "Lost communication with Gear Shift Module");
        put("U0114", "Lost communication with 4WD / AWC ECU");
        put("U0121", "Lost communication with ABS / ASC ECU");
        put("U0126", "Lost communication with Steering Angle Sensor (SAS)");
        put("U0131", "Lost communication with Power Steering ECU (EPS)");
        put("U0141", "Lost communication with ETACS ECU");
        put("U0151", "Lost communication with SRS Airbag ECU");
        put("U0155", "Lost communication with Combination Meter (Cluster)");
        put("U0164", "Lost communication with A/C ECU");
        put("U0167", "Lost communication with Immobilizer / WCM / KOS");
        put("U0168", "Lost communication with Vehicle Security / KOS ECU");
        put("U0184", "Lost communication with Audio / Head Unit");
        put("U0195", "Lost communication with Hands-Free / Bluetooth Module");
        put("U0214", "Lost communication with Remote Function / OSS");
        put("U1073", "CAN bus off");
        put("U1100", "Engine ECU CAN timeout");
        put("U1101", "Transmission (TCM / CVT) CAN timeout");
        put("U1102", "ABS / ASC ECU CAN timeout");
        put("U1103", "4WD / AWC ECU CAN timeout");
        put("U1104", "Steering Angle Sensor (SAS) CAN timeout");
        put("U1105", "G / Yaw rate sensor CAN timeout");
        put("U1106", "EPS (Electric Power Steering) CAN timeout");
        put("U1108", "Combination Meter (Cluster) CAN timeout");
        put("U1109", "ETACS CAN timeout");
        put("U1110", "A/C ECU CAN timeout");
        put("U1111", "Display / Audio CAN timeout");
        put("U1112", "SRS Airbag ECU CAN timeout");
        put("U1113", "Display / Navigation / HFM CAN timeout");
        put("U1114", "TPMS / WCM CAN timeout");
        put("U1116", "KOS / Keyless ECU CAN timeout");
        put("U1117", "Immobilizer / WCM CAN timeout");
        put("U1120", "Engine ECU CAN message error");
        put("U1121", "TCM / CVT CAN message error");
        put("U1122", "ABS / ASC CAN message error");
        put("U1126", "EPS CAN message error");
        put("U1128", "Combination Meter CAN message error");
        put("U1129", "ETACS CAN message error");
        put("U1130", "AS&G (Auto Stop & Go) ECU CAN timeout");
        put("U1195", "Hands-Free Module (HFM) CAN timeout");
        put("U1200", "CAN-B bus communication error");
        put("U1411", "Implausible engine data over CAN");
        put("U1412", "Implausible vehicle speed signal over CAN");

        // --- Chassis: ABS / ASC / 4WD / EPS / TPMS ---
        put("C100A", "Front-left wheel speed sensor circuit");
        put("C1011", "Front-left wheel speed sensor signal");
        put("C1014", "Front-right wheel speed sensor circuit");
        put("C1015", "Front-right wheel speed sensor signal");
        put("C101C", "Rear-left wheel speed sensor circuit");
        put("C1020", "Rear-left wheel speed sensor signal");
        put("C1024", "Rear-right wheel speed sensor circuit");
        put("C1027", "Rear-left wheel speed sensor signal abnormal");
        put("C102A", "Wheel speed sensor mutual comparison fault");
        put("C1035", "ABS hydraulic unit / solenoid valve fault");
        put("C1041", "ABS pump motor circuit fault");
        put("C1200", "ABS/ASC stop lamp switch fault");
        put("C1219", "Steering angle sensor signal / calibration fault");
        put("C121C", "Torque request rejected / G-sensor fault");
        put("C1290", "CAN communication fault in ABS / ASC");
        put("C1600", "4WD coupling solenoid circuit fault");
        put("C1607", "4WD / AWC ECU internal fault");
        put("C1608", "4WD / AWC EEPROM fault");
        put("C1620", "EPS motor / torque sensor fault");
        put("C1900", "TPMS tire pressure sensor fault");
        put("C2100", "Battery voltage low (chassis ECU)");
        put("C2101", "Battery voltage high (chassis ECU)");
        put("C2104", "ABS/ASC valve relay power supply fault");
        put("C2114", "G / yaw rate sensor power supply voltage abnormal");
        put("C2116", "ABS pump motor voltage low");
        put("C2200", "ABS / ASC ECU internal fault");
        put("C2205", "Steering angle sensor internal fault");
        put("C2206", "Vehicle configuration mismatch (ABS / ASC)");

        // --- OBD-II & Mitsubishi Powertrain / 1.8L DI-DC Diesel ---
        put("P0011", "Camshaft position timing over-advanced (Bank 1)");
        put("P0016", "Crankshaft / camshaft position correlation");
        put("P0045", "Turbocharger / VGT boost control solenoid circuit");
        put("P0046", "Turbocharger / VGT boost control range/performance");
        put("P0087", "Fuel rail / system pressure too low");
        put("P0088", "Fuel rail / system pressure too high");
        put("P0089", "Fuel pressure regulator / suction control valve performance");
        put("P0093", "Fuel system large leak detected");
        put("P0100", "Mass Air Flow (MAF) sensor circuit");
        put("P0101", "Mass Air Flow (MAF) sensor range/performance");
        put("P0102", "Mass Air Flow (MAF) sensor circuit low");
        put("P0103", "Mass Air Flow (MAF) sensor circuit high");
        put("P0105", "Manifold Absolute Pressure (MAP) / boost sensor circuit");
        put("P0106", "Manifold Absolute Pressure (MAP) range/performance");
        put("P0107", "Manifold Absolute Pressure (MAP) circuit low");
        put("P0108", "Manifold Absolute Pressure (MAP) circuit high");
        put("P0110", "Intake Air Temperature (IAT) sensor circuit");
        put("P0112", "Intake Air Temperature (IAT) sensor low");
        put("P0113", "Intake Air Temperature (IAT) sensor high");
        put("P0115", "Engine Coolant Temperature (ECT) sensor circuit");
        put("P0117", "Engine Coolant Temperature (ECT) sensor low");
        put("P0118", "Engine Coolant Temperature (ECT) sensor high");
        put("P0120", "Throttle / pedal position sensor A circuit");
        put("P0128", "Coolant thermostat below regulating temperature");
        put("P0130", "O2 sensor circuit (Bank 1 Sensor 1)");
        put("P0131", "O2 sensor low voltage (Bank 1 Sensor 1)");
        put("P0133", "O2 sensor slow response (Bank 1 Sensor 1)");
        put("P0134", "O2 sensor no activity (Bank 1 Sensor 1)");
        put("P0135", "O2 sensor heater circuit (Bank 1 Sensor 1)");
        put("P0141", "O2 sensor heater circuit (Bank 1 Sensor 2)");
        put("P0171", "System too lean (Bank 1)");
        put("P0172", "System too rich (Bank 1)");
        put("P0190", "Fuel rail pressure sensor circuit");
        put("P0191", "Fuel rail pressure sensor range/performance");
        put("P0192", "Fuel rail pressure sensor circuit low");
        put("P0193", "Fuel rail pressure sensor circuit high");
        put("P0201", "Cylinder 1 injector circuit");
        put("P0202", "Cylinder 2 injector circuit");
        put("P0203", "Cylinder 3 injector circuit");
        put("P0204", "Cylinder 4 injector circuit");
        put("P0234", "Turbocharger overboost condition");
        put("P0299", "Turbocharger underboost condition");
        put("P0300", "Random / multiple cylinder misfire detected");
        put("P0301", "Cylinder 1 misfire detected");
        put("P0302", "Cylinder 2 misfire detected");
        put("P0303", "Cylinder 3 misfire detected");
        put("P0304", "Cylinder 4 misfire detected");
        put("P0335", "Crankshaft position sensor circuit");
        put("P0340", "Camshaft position sensor circuit");
        put("P0380", "Glow plug / heater circuit A");
        put("P0381", "Glow plug / heater indicator circuit");
        put("P0400", "Exhaust Gas Recirculation (EGR) flow fault");
        put("P0401", "EGR insufficient flow detected");
        put("P0402", "EGR excessive flow detected");
        put("P0403", "EGR control circuit fault");
        put("P0404", "EGR control circuit range/performance");
        put("P0405", "EGR position sensor A circuit low");
        put("P0406", "EGR position sensor A circuit high");
        put("P0420", "Catalyst system efficiency below threshold (Bank 1)");
        put("P0500", "Vehicle speed sensor A fault");
        put("P0504", "Brake switch A / B correlation");
        put("P0513", "Incorrect immobilizer key");
        put("P0544", "Exhaust gas temperature sensor 1 circuit (Bank 1)");
        put("P0545", "Exhaust gas temperature sensor 1 circuit low");
        put("P0546", "Exhaust gas temperature sensor 1 circuit high");
        put("P0560", "System voltage malfunction");
        put("P0562", "System voltage low");
        put("P0563", "System voltage high");
        put("P0606", "ECM / PCM processor fault");
        put("P062F", "ECM EEPROM error");
        put("P0630", "VIN not programmed or incompatible in ECM");
        put("P0638", "Throttle actuator control range/performance");
        put("P0683", "Glow plug control module communication circuit");
        put("P1496", "DPF soot accumulation / regeneration limit exceeded");
        put("P1497", "DPF system fault / differential pressure abnormal");
        put("P1498", "DPF overloaded / forced regeneration required");
        put("P1499", "DPF oil dilution / high exhaust temperature protection");
        put("P2002", "Diesel Particulate Filter (DPF) efficiency below threshold");
        put("P2031", "Exhaust gas temperature sensor 2 circuit");
        put("P2032", "Exhaust gas temperature sensor 2 circuit low");
        put("P2033", "Exhaust gas temperature sensor 2 circuit high");
        put("P2100", "Throttle actuator control motor circuit open");
        put("P2122", "Accelerator pedal position sensor D circuit low");
        put("P2123", "Accelerator pedal position sensor D circuit high");
        put("P2138", "Accelerator pedal position sensor D / E correlation");
        put("P2263", "Turbocharger / VGT boost system performance");
        put("P242F", "DPF restriction — ash accumulation");
        put("P2452", "DPF differential pressure sensor circuit");
        put("P2453", "DPF differential pressure sensor range/performance");
        put("P2454", "DPF differential pressure sensor circuit low");
        put("P2455", "DPF differential pressure sensor circuit high");
        put("P2458", "DPF regeneration duration exceeded");
        put("P2463", "DPF restriction — soot accumulation");
    }

    private DtcCatalog() {}

    private static void put(String code, String desc) {
        DESCRIPTIONS.put(code, desc);
    }

    private static void putCoding(String code, String desc) {
        DESCRIPTIONS.put(code, desc);
        CODING_RELATED.add(code);
    }

    static boolean isKnown(String code) {
        return code != null && DESCRIPTIONS.containsKey(code.trim().toUpperCase(Locale.ROOT));
    }

    static boolean isCodingRelated(String code) {
        return code != null && CODING_RELATED.contains(code.trim().toUpperCase(Locale.ROOT));
    }

    /**
     * Returns a human-readable description for any standard 5-character DTC (P/C/B/Uxxxx).
     * Uses exact Mitsubishi/OBD-II definitions when available, falling back to SAE J2012 subsystem decoding.
     */
    static String describe(String code) {
        if (code == null) return "Unknown trouble code";
        String key = code.trim().toUpperCase(Locale.ROOT);
        String exact = DESCRIPTIONS.get(key);
        if (exact != null) return exact;
        return fallbackDescription(key);
    }

    private static String fallbackDescription(String code) {
        if (code.length() != 5) return "Unlisted trouble code";
        char sys = code.charAt(0);
        char scope = code.charAt(1);
        char sub = code.charAt(2);

        String domain;
        switch (sys) {
            case 'P': domain = "Powertrain"; break;
            case 'C': domain = "Chassis"; break;
            case 'B': domain = "Body / ETACS"; break;
            case 'U': domain = "CAN / Network"; break;
            default: return "Unlisted trouble code";
        }

        String origin = (scope == '1' || scope == '3') ? "Mitsubishi-specific" : "Generic SAE";
        if (sys == 'P' && (scope == '0' || scope == '2')) {
            String group = powertrainGroup(sub);
            if (!group.isEmpty()) return origin + " " + domain + " — " + group;
        }
        if (sys == 'U') {
            if (scope == '0' && sub == '1') return "Lost CAN communication with vehicle module";
            if (scope == '1' && sub == '1') return "Mitsubishi ECU CAN timeout / message fault";
            if (scope == '1' && sub == '4') return "Mitsubishi CAN implausible / coding data";
        }
        return origin + " " + domain + " fault";
    }

    private static String powertrainGroup(char digit) {
        switch (digit) {
            case '0': return "Fuel, air metering & auxiliary emissions";
            case '1': return "Fuel & air metering";
            case '2': return "Fuel & air metering (injector / boost)";
            case '3': return "Ignition / glow system or misfire";
            case '4': return "Auxiliary emission controls (EGR / catalyst)";
            case '5': return "Vehicle speed, idle & auxiliary inputs";
            case '6': return "ECU / computer & output circuits";
            case '7': case '8': case '9': return "Transmission";
            default: return "";
        }
    }
}
