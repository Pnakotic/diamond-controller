package app.asx.adaptercheck;

import java.util.*;

/**
 * Offline diagnostic trouble code (DTC) catalog for Mitsubishi ASX / RVR / Outlander Sport
 * ETACS, CAN network, chassis, and OBD-II powertrain codes, with SAE J2012 fallback classification.
 */
final class DtcCatalog {
    private static final Map<String, String> DESCRIPTIONS = new HashMap<>();
    private static final Set<String> CODING_RELATED = new HashSet<>();
    private static final Map<String, String> HINTS = new HashMap<>();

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

        // --- Additional Mitsubishi 4N13 Diesel, 4B11/4A92 Petrol, CVT, 4WD, KOS & Chassis ---
        put("P0014", "Exhaust camshaft position timing over-advanced (Bank 1)");
        put("P0017", "Crankshaft / exhaust camshaft position correlation");
        put("P0069", "MAP / barometric pressure correlation");
        put("P0090", "Fuel pressure regulator 1 (SCV) control circuit");
        put("P0091", "Fuel pressure regulator 1 (SCV) control circuit low");
        put("P0092", "Fuel pressure regulator 1 (SCV) control circuit high");
        put("P0122", "Throttle / pedal position sensor A circuit low");
        put("P0123", "Throttle / pedal position sensor A circuit high");
        put("P0180", "Fuel temperature sensor A circuit");
        put("P0183", "Fuel temperature sensor A circuit high");
        put("P0217", "Engine coolant over-temperature condition");
        put("P0236", "Turbocharger boost sensor A range/performance");
        put("P0237", "Turbocharger boost sensor A circuit low");
        put("P0238", "Turbocharger boost sensor A circuit high");
        put("P0336", "Crankshaft position sensor A range/performance");
        put("P0409", "EGR sensor A circuit");
        put("P0487", "EGR throttle control circuit A open");
        put("P0488", "EGR throttle control range/performance");
        put("P0489", "EGR control circuit low");
        put("P0490", "EGR control circuit high");
        put("P0515", "Battery temperature sensor circuit");
        put("P0603", "ECM keep-alive memory (KAM) error");
        put("P0615", "Starter relay circuit");
        put("P0641", "Sensor reference voltage A (5V) circuit open");
        put("P0651", "Sensor reference voltage B (5V) circuit open");
        put("P0700", "Transmission control system (MIL request)");
        put("P0705", "Transmission range / inhibitor switch circuit");
        put("P0710", "Transmission fluid temperature sensor circuit");
        put("P0715", "CVT primary / input speed sensor circuit");
        put("P0720", "CVT secondary / output speed sensor circuit");
        put("P0730", "Incorrect gear / CVT ratio");
        put("P0741", "Torque converter clutch solenoid stuck off");
        put("P0746", "CVT line pressure solenoid A performance / stuck off");
        put("P0776", "CVT secondary pressure solenoid B stuck off");
        put("P0840", "CVT primary pressure sensor circuit");
        put("P0845", "CVT secondary pressure sensor circuit");
        put("P0868", "CVT secondary fluid pressure low");
        put("P1203", "Injector boost / EDU high-voltage circuit (4N13)");
        put("P1272", "Fuel pressure limiter valve open / relief activated");
        put("P1273", "Supply pump / SCV flow abnormal (4N13)");
        put("P1274", "Supply pump protection / fuel pressure drop");
        put("P1275", "Supply pump / SCV replacement or learning required");
        put("P1276", "Fuel filter clogged / restriction detected");
        put("P1474", "DPF differential pressure sensor hose / line fault");
        put("P1475", "DPF regeneration incomplete / frequent aborts");
        put("P1542", "AS&G (Auto Stop & Go) battery sensor / system fault");
        put("P1543", "AS&G DC-DC converter / starter monitor fault");
        put("P1625", "Injection quantity learning not completed (4N13)");
        put("P1773", "CVT fluid degradation / step-motor / ratio fault");
        put("P2009", "Intake manifold runner / swirl control circuit low");
        put("P2010", "Intake manifold runner / swirl control circuit high");
        put("P2080", "Exhaust gas temperature sensor 1 range/performance");
        put("P2146", "Fuel injector group A supply voltage circuit");
        put("P2149", "Fuel injector group B supply voltage circuit");
        put("P2227", "Barometric pressure sensor range/performance");
        put("P2299", "Brake pedal / accelerator pedal position incompatible");
        put("P242A", "Exhaust gas temperature sensor 3 (post-DPF) circuit");
        put("P242B", "Exhaust gas temperature sensor 3 range/performance");
        put("P242C", "Exhaust gas temperature sensor 3 circuit low");
        put("P242D", "Exhaust gas temperature sensor 3 circuit high");
        put("P2563", "Turbocharger VGT position sensor range/performance");
        put("P2564", "Turbocharger VGT position sensor circuit low");
        put("P2565", "Turbocharger VGT position sensor circuit high");
        put("C1073", "ABS motor / hydraulic drive circuit fault");
        put("C121D", "Brake pressure sensor circuit / zero-point fault");
        put("C1222", "Wheel speed sensor / tire diameter mismatch");
        put("C1261", "Steering angle sensor not calibrated / center lost");
        put("C1606", "4WD / AWC ECU RAM / internal fault");
        put("C1640", "4WD mode selector switch circuit fault");
        put("C1641", "4WD coupling overheat protection active");
        put("C1505", "EPS steering angle / torque sensor zero-point not learned");
        put("C1541", "EPS motor overheat / high current protection");
        put("B1A26", "KOS / Immobilizer key registration count mismatch");
        put("B2404", "KOS push-start switch (OSS) circuit fault");

        // --- Probable Causes / What to check hints ---
        putHint("P0087", "Check fuel filter restriction, SCV (suction control valve), rail pressure sensor, and injector return leak-off.");
        putHint("P0088", "Check SCV sticking, fuel rail pressure sensor bias, or clogged fuel return line.");
        putHint("P0089", "Inspect/clean or replace suction control valve (SCV) and perform small-injection learning.");
        putHint("P0093", "Inspect high-pressure fuel lines, injector seals, and relief valve for leaks.");
        putHint("P0101", "Check MAF sensor contamination, air filter, and split intercooler/turbo intake hoses.");
        putHint("P0106", "Compare MAP vs Baro with ignition ON / engine OFF (should match within ~3 kPa); check MAP hose.");
        putHint("P0128", "Thermostat stuck open; verify coolant reaches ~85–90 °C on highway drive.");
        putHint("P0171", "Check vacuum/intake leaks, MAF contamination, fuel pressure, or O2 sensor bias.");
        putHint("P0234", "Check VGT turbo vanes sticking, boost solenoid/vacuum hoses, or MAP sensor reading.");
        putHint("P0299", "Inspect split intercooler hoses, boost leak, VGT actuator linkage, or stuck-open EGR valve.");
        putHint("P0300", "Inspect spark plugs/coils (petrol) or injector balance/compression/EGR sticking (diesel).");
        putHint("P0380", "Test glow plug resistance (~0.5–1.5 Ω each), glow relay, and fusible link.");
        putHint("P0401", "Clean carbon buildup from EGR valve, cooler passages, and intake manifold; check EGR position.");
        putHint("P0402", "EGR valve likely stuck partially open; inspect actuator and valve seat carbon.");
        putHint("P0403", "Check EGR stepper/motor connector, wiring harness, and seized valve shaft.");
        putHint("P0404", "Check sticking EGR pintle/carbon buildup and verify commanded vs actual EGR movement.");
        putHint("P0420", "Check exhaust leaks before rear O2 sensor and compare upstream vs downstream O2 switching.");
        putHint("P0562", "Run Battery/Alternator test; check battery health, ground straps, and alternator charging voltage.");
        putHint("P0683", "Check glow plug controller power/ground, communication wire to ECM, and individual glow plugs.");
        putHint("P0868", "Check CVT fluid level/condition (DiaQueen CVTF-J4), cooler lines, and line pressure.");
        putHint("P1272", "Fuel pressure limiter opened; inspect SCV, rail pressure sensor, and perform pump relearn.");
        putHint("P1275", "Perform supply pump / SCV learning after SCV or fuel pump service.");
        putHint("P1276", "Replace diesel fuel filter and bleed air from fuel system.");
        putHint("P1496", "Check DPF soot load, oil level (dilution), differential pressure hoses, and highway regen conditions.");
        putHint("P1497", "Inspect cracked/blocked rubber hoses to DPF differential pressure sensor and sensor zero offset.");
        putHint("P1498", "Check engine oil level for diesel dilution before attempting service DPF regeneration.");
        putHint("P1499", "Check dipstick for elevated oil level (diesel dilution) and verify EGT sensors.");
        putHint("P2002", "Inspect DPF differential pressure hoses/sensor, EGT sensors, and check for cracked DPF substrate.");
        putHint("P2263", "Check boost hoses for splits, VGT actuator movement, and MAP vs Baro reading.");
        putHint("P242F", "High DPF ash load; verify differential pressure at idle/2500 rpm and consider DPF cleaning.");
        putHint("P2452", "Check DPF differential pressure sensor wiring, 5V supply, and sensor plug.");
        putHint("P2453", "Verify DPF diff-pressure reads near 0 kPa with ignition ON / engine OFF; inspect rubber hoses.");
        putHint("P2458", "Check thermostat (coolant must reach operating temp), glow plugs, EGT sensors, and oil level.");
        putHint("P2463", "Inspect split boost hoses, stuck EGR, or short-trip driving preventing DPF regeneration.");
        putHint("P2563", "Inspect turbo VGT position sensor connector and check for sticking VGT vanes.");
        putHint("C100A", "Inspect front-left ABS wheel speed sensor wiring, connector, and magnetic tone ring.");
        putHint("C1014", "Inspect front-right ABS wheel speed sensor wiring, connector, and magnetic tone ring.");
        putHint("C101C", "Inspect rear-left ABS wheel speed sensor wiring, connector, and magnetic tone ring.");
        putHint("C1024", "Inspect rear-right ABS wheel speed sensor wiring, connector, and magnetic tone ring.");
        putHint("C1219", "Check wheel alignment and steering angle sensor (SAS) zero-point calibration.");
        putHint("C121C", "Usually a secondary ABS/ASC code triggered by an Engine DTC or low voltage; check Engine ECU first.");
        putHint("C1261", "Center steering wheel straight and perform SAS zero-point calibration.");
        putHint("C1600", "Inspect rear differential 4WD coupling solenoid connector and underbody harness.");
        putHint("C2100", "Check battery voltage and charging system; low voltage during cranking often sets C2100.");
        putHint("B1A10", "Replace CR2032 coin battery in KOS / keyless fob #1.");
        putHint("B1A11", "Replace CR2032 coin battery in KOS / keyless fob #2.");
        putHint("B2100", "Battery voltage dropped low; run Battery/Alternator test and check terminals/grounds.");
        putHint("B222C", "ETACS coding incomplete; verify Variant/Custom coding against saved backup.");
        putHint("U1415", "ETACS coding incomplete; check Variant coding compatibility or restore backup.");
        putHint("U1417", "Implausible Variant coding (often ESS or unsupported option); compare against your original .kon backup.");
    }

    private DtcCatalog() {}

    private static void put(String code, String desc) {
        DESCRIPTIONS.put(code, desc);
    }

    private static void putCoding(String code, String desc) {
        DESCRIPTIONS.put(code, desc);
        CODING_RELATED.add(code);
    }

    private static void putHint(String code, String hint) {
        HINTS.put(code, hint);
    }

    static boolean isKnown(String code) {
        return code != null && DESCRIPTIONS.containsKey(code.trim().toUpperCase(Locale.ROOT));
    }

    static boolean isCodingRelated(String code) {
        return code != null && CODING_RELATED.contains(code.trim().toUpperCase(Locale.ROOT));
    }

    /**
     * Returns a concise probable-cause / "what to check" hint for a known DTC, or empty string if none.
     */
    static String hint(String code) {
        if (code == null) return "";
        String key = code.trim().toUpperCase(Locale.ROOT);
        String exact = HINTS.get(key);
        if (exact != null) return exact;
        if (CODING_RELATED.contains(key)) {
            return "Compare active ETACS Variant/Custom coding against your saved backup.";
        }
        if (key.startsWith("U01") || key.startsWith("U11")) {
            return "Check battery voltage, fuses/grounds for the target ECU, and CAN bus wiring; transient codes often follow low voltage or ECU reboots.";
        }
        if (key.startsWith("B21") || key.startsWith("C21")) {
            return "Check battery state of charge, terminals, and alternator charging voltage.";
        }
        return "";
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
