package app.asx.adaptercheck;

import java.util.*;

/**
 * ETACS Variant (21 B0) and Custom (21 B2) field catalog and bitfield codec
 * for the Mitsubishi ASX / Outlander / Delica D:5 ETACS family (8637A640-8637A647, etc.).
 */
final class EtacsCatalog {
    enum Bank { VARIANT, CUSTOM }

    static final int MIN_VARIANT_BYTES = 40;
    static final int MIN_CUSTOM_BYTES = 8;

    private static final String[] SUPPORTED_PARTS = {
        "8637A640", "8637A641", "8637A642", "8637A643", "8637A644", "8637A645", "8637A646", "8637A647", "8637A914", "8637A915", "8637A920"
    };

    static final class Field {
        final Bank bank;
        final int byteIndex;
        final int mask;
        final String name;
        final int[] codes;
        final String[] labels;
        final String warning;

        Field(Bank bank, int byteIndex, int mask, String name, int[] codes, String[] labels, String warning) {
            this.bank = bank;
            this.byteIndex = byteIndex;
            this.mask = mask;
            this.name = name;
            this.codes = codes;
            this.labels = labels;
            this.warning = warning == null ? "" : warning;
        }

        boolean fits(byte[] data) {
            if (data == null) return false;
            return mask == 0 ? data.length >= byteIndex + 2 : data.length > byteIndex;
        }

        int readCode(byte[] data) {
            if (!fits(data)) throw new IllegalArgumentException("Payload too short for " + name);
            if (mask == 0) {
                return ((data[byteIndex] & 0xFF) << 8) | (data[byteIndex + 1] & 0xFF);
            }
            int shift = Integer.numberOfTrailingZeros(mask);
            return (data[byteIndex] & mask) >>> shift;
        }

        void writeCode(byte[] data, int code) {
            if (!fits(data)) throw new IllegalArgumentException("Payload too short for " + name);
            if (mask == 0) {
                data[byteIndex] = (byte) ((code >>> 8) & 0xFF);
                data[byteIndex + 1] = (byte) (code & 0xFF);
            } else {
                int shift = Integer.numberOfTrailingZeros(mask);
                int current = data[byteIndex] & 0xFF;
                data[byteIndex] = (byte) ((current & ~mask) | ((code << shift) & mask));
            }
        }

        String labelFor(int code) {
            for (int i = 0; i < codes.length; i++) {
                if (codes[i] == code) return labels[i];
            }
            if (mask == 0) return code + " mm";
            return String.format(Locale.ROOT, "Unknown (0x%02X)", code);
        }

        boolean isUnavailable(int code) {
            return bank == Bank.CUSTOM && code == 0x0F;
        }

        String positionTag() {
            if (mask == 0) {
                return "B" + byteIndex + "-" + (byteIndex + 1) + " u16";
            }
            return String.format(Locale.ROOT, "B%d &0x%02X", byteIndex, mask);
        }
    }

    static final class Decoded {
        final Field field;
        final int code;
        final String label;

        Decoded(Field field, int code, String label) {
            this.field = field;
            this.code = code;
            this.label = label;
        }
    }

    private static Field field(Bank bank, int byteIndex, int mask, String name,
                               int[] codes, String[] labels, String warning) {
        return new Field(bank, byteIndex, mask, name, codes, labels, warning);
    }

    static final Field[] VARIANT_FIELDS = {
        field(Bank.VARIANT, 0, 0xFF, "Vehicle line", new int[]{128, 129, 130, 131, 132, 133, 134, 160, 192, 193}, new String[]{"LANCER", "LANCER EVO", "-", "LANCER SPORTBACK", "OUTLANDER", "DELICA", "ASX/RVR/OUTLND S", "PEUG4007/CITROEN", "PAJERO", "PEUG4008/CITR C4"}, ""),
        field(Bank.VARIANT, 1, 0x7F, "Model year", new int[]{12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37}, new String[]{"06", "06.5", "07", "07.5", "08", "08.5", "09", "09.5", "10", "10.5", "11", "11.5", "12", "12.5", "13", "13.5", "14", "14.5", "15", "15.5", "16", "16.5", "17", "17.5", "18", "18.5"}, ""),
        field(Bank.VARIANT, 1, 0x80, "SST oil cooling fan", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 2, 0x0F, "Destination", new int[]{0, 1, 2, 3, 4, 5}, new String[]{"JAPAN", "EXP", "U.S.", "EUR", "MMAL", "GCC"}, ""),
        field(Bank.VARIANT, 2, 0xF0, "Transmission", new int[]{1, 2, 3, 4, 5, 6}, new String[]{"5MT", "6MT", "CVT", "6AT", "TC-SST", "4AT"}, ""),
        field(Bank.VARIANT, 3, 0xFF, "Engine type", new int[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 255}, new String[]{"3.0L S4 MIVEC", "BSY or BWC", "1.8L MPI D4/S4", "2.0L MPI D4/S4", "2.4L D4 MPI VVT", "1.5L D4 MPI VVT", "2.0L D4 VVT T/C", "2.2L DI I/C T/C", "1.8L DI-DC MIVEC", "2.2L DI-DC MIVEC", "1.6L D4 MPI VVT", "-", "1.6L DI I/C T/C", "-"}, ""),
        field(Bank.VARIANT, 4, 0x03, "Engine power", new int[]{0, 1, 2}, new String[]{"Normal", "Low power", "High power"}, ""),
        field(Bank.VARIANT, 4, 0x04, "Handle side", new int[]{0, 1}, new String[]{"LHD", "RHD"}, ""),
        field(Bank.VARIANT, 4, 0x78, "Chassis Type for A.S.C.", new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15}, new String[]{"Undefined", "Type 1", "Type 2", "Type 3", "Type 4", "Type 5", "Type 6", "Type 7", "Type 8", "Type 9", "Type 10", "Type 11", "Type 12", "Type 13", "Type 14", "Type 15"}, ""),
        field(Bank.VARIANT, 4, 0x80, "OSS", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 5, 0x07, "Final drive", new int[]{1, 2, 3, 4}, new String[]{"Front Drive", "Rear Drive", "4WD FF Base", "4WD FR Base"}, ""),
        field(Bank.VARIANT, 5, 0x78, "Transfer", new int[]{1, 2, 3, 4, 5}, new String[]{"2WD", "ECC", "Center Diff+VCU", "ACD", "SS4-3"}, ""),
        field(Bank.VARIANT, 5, 0x80, "IG off delay control", new int[]{0, 1}, new String[]{"Disable", "Enable"}, ""),
        field(Bank.VARIANT, 6, 0x30, "Dead Lock Operation Customize", new int[]{0, 1, 2}, new String[]{"Disable", "Enable", "Enable"}, ""),
        field(Bank.VARIANT, 6, 0xC0, "After wipe customize", new int[]{0, 1, 2}, new String[]{"Disable", "Enable(def.D)", "Enable(def.E)"}, ""),
        field(Bank.VARIANT, 7, 0, "Tire circumference", new int[]{2015, 2026, 2066, 2073, 2082, 2124, 2155, 2185}, new String[]{"2015mm", "2026mm", "2066mm", "2073mm", "2082mm", "2124mm", "2155mm", "2185mm"}, ""),
        field(Bank.VARIANT, 9, 0xFF, "Fuel tank", new int[]{0, 19, 21, 22, 23, 24, 26, 27, 30, 34, 255}, new String[]{"Not used", "55L", "57L", "58L", "59L", "60L", "62L", "63L", "66L", "70L", "Initial value"}, ""),
        field(Bank.VARIANT, 10, 0x07, "DRL type", new int[]{0, 1, 2, 4, 5, 6, 7}, new String[]{"DRL not present", "Normal DRL", "Dimming DRL", "Independent DRL", "Dimming DRL w/ P", "IndependentDRL/P", "Normal DRL w/P"}, "Dimming DRL options require a dedicated DRL dimming relay and ETACS dimmer circuit."),
        field(Bank.VARIANT, 10, 0x18, "Smart entry system", new int[]{0, 1, 2, 3}, new String[]{"Not present", "Type A", "Type B", "Type C"}, ""),
        field(Bank.VARIANT, 10, 0x20, "TPMS", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 10, 0x40, "RKE Keyless entry", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 10, 0x80, "Airbag Auto Hazard", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 11, 0x03, "Immobilizer", new int[]{0, 1, 2}, new String[]{"Not present", "Type A", "Type B"}, ""),
        field(Bank.VARIANT, 11, 0x08, "Corner sensor", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 11, 0x10, "Head lamp auto leveling device", new int[]{0, 1}, new String[]{"Not present", "Present"}, "Requires physical height sensors and auto-leveling unit."),
        field(Bank.VARIANT, 11, 0x20, "Oil level warning", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 11, 0x40, "Fuel filter warning", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 11, 0x80, "Speed meter scale", new int[]{0, 1}, new String[]{"Not used", "Not used"}, ""),
        field(Bank.VARIANT, 12, 0x01, "Idle neutral control", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 12, 0x02, "Security alarm sensor", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 12, 0x0C, "T/M oil cooler", new int[]{0, 1, 2, 3}, new String[]{"Not present", "Present(A)", "Present(B)", "Present(C)"}, ""),
        field(Bank.VARIANT, 12, 0x40, "Side air bag", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 12, 0x80, "ACC power auto cut", new int[]{0, 1}, new String[]{"Default disabled", "Default enabled"}, ""),
        field(Bank.VARIANT, 13, 0x0F, "Number of speaker", new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15}, new String[]{"Premium original", "Speaker less", "2 speakers", "3 speakers", "4 speakers", "5 speakers", "6 speakers", "7 speakers", "8 speakers", "9 speakers", "10 speakers", "11 speakers", "12 speakers", "13 speakers", "14 speakers", "15 speakers"}, ""),
        field(Bank.VARIANT, 13, 0x10, "Seat material", new int[]{0, 1}, new String[]{"Fabric/Leather", "Fabric/Leather"}, ""),
        field(Bank.VARIANT, 13, 0xE0, "Auto lamp control", new int[]{0, 1, 2, 3, 4, 5}, new String[]{"No/Chg Ok", "No/Chg Ng", "Lo ANLG/Chg Ok", "Lo RLS/Chg Ok", "Hi ANLG/Chg Ng", "Hi RLS/Chg Ng"}, "RLS options require a windshield rain/light sensor."),
        field(Bank.VARIANT, 14, 0x0F, "Front differential", new int[]{1, 2, 3}, new String[]{"Open", "Helical", "ELSD"}, ""),
        field(Bank.VARIANT, 14, 0xF0, "Rear differential", new int[]{0, 1, 2, 3}, new String[]{"Undefined", "Open", "AYC", "LOM"}, ""),
        field(Bank.VARIANT, 15, 0x0F, "Power window type", new int[]{0, 1, 2, 3, 4, 5, 6}, new String[]{"Not present", "Type P1", "Type P2", "Type P3", "Type P4", "Type P3 MMAL", "Type P4 MMAL"}, ""),
        field(Bank.VARIANT, 15, 0xF0, "Sun roof type", new int[]{0, 1, 2, 3, 4, 5}, new String[]{"Not present", "Type S1", "Type S2", "Type S3", "Type S4", "Type S3 MMAL"}, ""),
        field(Bank.VARIANT, 16, 0x01, "WCM", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 16, 0x02, "OCM", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 16, 0x04, "ORC", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 16, 0x08, "A/C", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 16, 0x10, "AUDIO", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 16, 0x20, "AND", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 16, 0xC0, "Siren answer", new int[]{0, 1, 2}, new String[]{"Disable", "Enable(def.D)", "Enable(def.E)"}, ""),
        field(Bank.VARIANT, 17, 0x01, "Security alarm siren", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 17, 0x02, "CAMERA", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 17, 0x04, "Corner sensor control unit", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 17, 0x08, "Electric Slide door (Left)", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 17, 0x10, "Electric Slide door (Right)", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 17, 0x20, "ETG", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 17, 0x40, "ESS ECU", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 17, 0x80, "HFM", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 18, 0x03, "Inteligent/Comfort washer custom", new int[]{0, 1, 2}, new String[]{"Disable", "Enable(def.D)", "Enable(def.E)"}, ""),
        field(Bank.VARIANT, 18, 0x0C, "Head Lamp Leveling system type", new int[]{0, 1, 2, 3}, new String[]{"Type1/No present", "Type 2", "Type 3", "Type 4"}, ""),
        field(Bank.VARIANT, 18, 0x10, "Rear wiper mode", new int[]{0, 1}, new String[]{"Without Lo cntl", "With Lo control"}, ""),
        field(Bank.VARIANT, 18, 0x20, "KOS door entry type", new int[]{0, 1}, new String[]{"Sensor & Switch", "Switch"}, ""),
        field(Bank.VARIANT, 18, 0xC0, "Rear wiper by reverse customize", new int[]{0, 1, 2}, new String[]{"Disable", "Enable(def.RR)", "Enable(d.FR/RR)"}, ""),
        field(Bank.VARIANT, 19, 0x01, "ABS", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 19, 0x02, "A.S.C.", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 19, 0x04, "Auto fold mirror", new int[]{0, 1}, new String[]{"SPD/Not present", "Keyless/KOS"}, ""),
        field(Bank.VARIANT, 19, 0x08, "SAS", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 19, 0x10, "4WD/AWC", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 19, 0x20, "TCM", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 19, 0x40, "ACTV_STB", new int[]{0, 1}, new String[]{"Not used", "Not used"}, ""),
        field(Bank.VARIANT, 19, 0x80, "Door unlock by IG lock customize", new int[]{0, 1}, new String[]{"Disable", "Enable(def.D)"}, ""),
        field(Bank.VARIANT, 20, 0x01, "Shift lock", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 20, 0x02, "EPS", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 20, 0x04, "ACDAYC", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 20, 0x18, "Coming home light customize", new int[]{0, 1, 2}, new String[]{"Disable", "Enable(def.D)", "Enable(def.E)"}, ""),
        field(Bank.VARIANT, 20, 0x60, "Welcome light customize", new int[]{0, 1, 2, 3}, new String[]{"Disable", "Enable(def.D)", "Enable(d.Small)", "Enable(d.Head)"}, ""),
        field(Bank.VARIANT, 20, 0x80, "Indirect lamp", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 21, 0x01, "Power window Dr", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 21, 0x02, "Power window As", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 21, 0x04, "Power window RR", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 21, 0x08, "Power window RL", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 21, 0x10, "ESS by stop lamp", new int[]{0, 1}, new String[]{"Not present", "Present"}, "GEN2 note: older ABS modules may not support ESS (check for U1417 after enabling)."),
        field(Bank.VARIANT, 21, 0x20, "Sun roof", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 21, 0x40, "RLS", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 22, 0x03, "IG key illumination", new int[]{0, 1, 2}, new String[]{"Disable", "W/o getting off", "W/ getting off"}, ""),
        field(Bank.VARIANT, 22, 0x0C, "Turn signal bulb", new int[]{0, 1, 2, 3}, new String[]{"21W+21W+5W", "21W+16W+5W", "21/21/21/21/0.36", "21/16/21/16/0.36"}, ""),
        field(Bank.VARIANT, 22, 0x10, "Rear wiper", new int[]{0, 1}, new String[]{"Disable", "Enable"}, ""),
        field(Bank.VARIANT, 22, 0x20, "Fold mirror", new int[]{0, 1}, new String[]{"Disable", "Enable"}, ""),
        field(Bank.VARIANT, 22, 0x40, "Head lamp", new int[]{0, 1}, new String[]{"2 beams", "4 beams"}, ""),
        field(Bank.VARIANT, 22, 0x80, "KOS function customize by Disp.", new int[]{0, 1}, new String[]{"Enable", "Disable"}, ""),
        field(Bank.VARIANT, 23, 0x0F, "Head lamp washer", new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8}, new String[]{"Disable", "Popup 1", "Popup1 w/ washer", "Non popup 1", "Non popup1 w/wsh", "Popup2", "Popup2 w/ washer", "Non popup2", "Non popup2 w/wsh"}, ""),
        field(Bank.VARIANT, 23, 0x10, "Front fog lamp mode", new int[]{0, 1}, new String[]{"A-spec.", "B-spec."}, ""),
        field(Bank.VARIANT, 23, 0x20, "Front fog lamp", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 23, 0xC0, "Rear fog lamp", new int[]{0, 1, 2}, new String[]{"NotPresent/ChgOk", "Present/Chg Ok", "Present/Chg Ng"}, ""),
        field(Bank.VARIANT, 24, 0x01, "Room lamp delay timer/door & H/L", new int[]{0, 1}, new String[]{"Short", "Long"}, ""),
        field(Bank.VARIANT, 24, 0x06, "Room lamp by H/L", new int[]{0, 1, 2}, new String[]{"Disable", "In dimming", "Full"}, ""),
        field(Bank.VARIANT, 24, 0x18, "Gate/Trunk lamp", new int[]{0, 1, 2, 3}, new String[]{"Mode-1 (trunk)", "Mode-2 (cargo)", "Mode-3 (cabin)", "Mode4"}, ""),
        field(Bank.VARIANT, 24, 0x60, "Head lamp auto cut mode", new int[]{0, 1, 2, 3}, new String[]{"E-spec.", "B-spec.", "C-spec.", "D-spec."}, ""),
        field(Bank.VARIANT, 24, 0x80, "Head lamp auto cut", new int[]{0, 1}, new String[]{"Disable", "Enable"}, ""),
        field(Bank.VARIANT, 25, 0x07, "Door lock system", new int[]{0, 1, 2, 3, 4, 5}, new String[]{"Not present", "A-spec(NAS)", "B-Spec/exceptUSH", "C-spec/exceptUSL", "D-spec/dead lock", "E-spec/exceptDLH"}, ""),
        field(Bank.VARIANT, 25, 0x18, "Auto door lock/unlock", new int[]{0, 1, 2, 3}, new String[]{"Disable", "Crash unlock", "Crash + speed", "Speed lock"}, ""),
        field(Bank.VARIANT, 25, 0x60, "Key reminder unlock", new int[]{0, 1, 2}, new String[]{"Disable", "A-spec/Dr only", "B-spec/Dr and As"}, ""),
        field(Bank.VARIANT, 25, 0x80, "Horn type", new int[]{0, 1}, new String[]{"Single horn", "Dual horn"}, ""),
        field(Bank.VARIANT, 26, 0x03, "Gate/trunk opener mode", new int[]{0, 1, 2}, new String[]{"Not present", "Present(Type 1)", "Present(Type 2)"}, ""),
        field(Bank.VARIANT, 26, 0x04, "Cooling fan", new int[]{0, 1}, new String[]{"Relay control", "PWM control"}, ""),
        field(Bank.VARIANT, 26, 0x60, "Security alarm function", new int[]{0, 1, 2, 3}, new String[]{"NotPresent/ChgOk", "NotPresent/ChgNg", "Present/Chg Ok", "Present/Chg Ng"}, ""),
        field(Bank.VARIANT, 26, 0x80, "Pre-alarm", new int[]{0, 1}, new String[]{"Present", "Not present"}, ""),
        field(Bank.VARIANT, 27, 0x01, "Multi mode RKE", new int[]{0, 1}, new String[]{"Disable", "Enable"}, ""),
        field(Bank.VARIANT, 27, 0x02, "Gate/Trunk", new int[]{0, 1}, new String[]{"Gate type", "Trunk type"}, ""),
        field(Bank.VARIANT, 27, 0x0C, "Manner Switch", new int[]{0, 1, 2}, new String[]{"NotPresent/ChgNg", "NotPresent/ChgOk", "Present/Chg Ok"}, ""),
        field(Bank.VARIANT, 27, 0x30, "Remote engine starter", new int[]{0, 1, 2}, new String[]{"NotPresent/ChgNg", "NotPresent/ChgOk", "Present/Chg Ok"}, "Requires the physical factory remote engine starter module."),
        field(Bank.VARIANT, 27, 0x40, "Panic Alarm", new int[]{0, 1}, new String[]{"Disable", "Enable"}, ""),
        field(Bank.VARIANT, 27, 0x80, "Right side view camera", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 28, 0x03, "Front wiper", new int[]{0, 1, 2, 3}, new String[]{"Normal INT", "Variable INT", "Speed Sensitive", "Rain Sensitive"}, "Rain Sensitive mode requires a physical rain/light sensor."),
        field(Bank.VARIANT, 28, 0x0C, "Comfort flasher type", new int[]{0, 1, 2}, new String[]{"NotPresent/ChgNg", "NotPresent/ChgOk", "Present/Chg Ok"}, ""),
        field(Bank.VARIANT, 28, 0x10, "Room lamp center switch", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 28, 0x20, "Wiper washer check valve", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 28, 0xC0, "AUDIO/S.RADIO type", new int[]{0, 1, 2, 3}, new String[]{"PEUG4008/CITR C4", "AM MW/LW", "AM 1kHz step", "Other"}, ""),
        field(Bank.VARIANT, 29, 0x07, "H/L leveling type", new int[]{0, 1, 2, 3, 4, 7}, new String[]{"Not present", "Com less/static", "Com less/dynamic", "CAN com/static", "CAN com/dynamic", "SNA"}, ""),
        field(Bank.VARIANT, 29, 0x38, "AFS/ACL type", new int[]{0, 1, 2, 3, 4}, new String[]{"Not present", "Swivel RHD type", "Swivel LHD type", "Fix bending lamp", "Cornering lamp"}, "Requires AFS/ACL headlights and control module."),
        field(Bank.VARIANT, 29, 0x40, "ESS by turn lamp", new int[]{0, 1}, new String[]{"Not present", "Present"}, "GEN2 note: older ABS modules may not support ESS (check for U1417 after enabling)."),
        field(Bank.VARIANT, 30, 0x07, "Compressor type", new int[]{0, 1, 2}, new String[]{"No compressor", "Scroll 60cc", "Scroll 90cc"}, ""),
        field(Bank.VARIANT, 30, 0x08, "Temperature type", new int[]{0, 1}, new String[]{"Celsius", "Fahrenheit"}, ""),
        field(Bank.VARIANT, 30, 0x10, "Rear view camera", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 30, 0x20, "Nose view camera", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 30, 0x40, "Left side view camera", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 30, 0x80, "Average speed", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 31, 0x0F, "Vehicle language status", new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13}, new String[]{"No request", "Japanese", "English", "French", "Spanish", "German", "Portuguese", "Dutch", "Italian", "Swedish", "Danish", "Russian", "Chinese", "Arabic"}, ""),
        field(Bank.VARIANT, 31, 0x30, "Fuel amount", new int[]{0, 1, 2}, new String[]{"Not used", "Not used", "Not used"}, ""),
        field(Bank.VARIANT, 31, 0xC0, "Fuel consumption scale", new int[]{0, 1, 2, 3}, new String[]{"km/L", "L/100km", "MPG (US)", "MPG (UK)"}, ""),
        field(Bank.VARIANT, 32, 0x01, "Seat belt reminder logic", new int[]{0, 1}, new String[]{"EU", "Except EU"}, ""),
        field(Bank.VARIANT, 32, 0x02, "Coolant temp gauge threshold", new int[]{0, 1}, new String[]{"Normal", "Hot"}, ""),
        field(Bank.VARIANT, 32, 0x1C, "Frost warning threshold", new int[]{0, 1, 2, 3, 4, 5}, new String[]{"Japan", "EUR", "U.S.", "Australia", "GCC", "EXP"}, ""),
        field(Bank.VARIANT, 32, 0x20, "Distance to empty", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 32, 0x40, "Average fuel consumption", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 32, 0x80, "Instant fuel consumption", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 33, 0x01, "Time travelled", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 33, 0x02, "Distance travelled", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 33, 0x04, "Fuel used", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 33, 0x08, "Trip autoreset IG OFF", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 26, 0x18, "Security alarm mode", new int[]{0, 1, 3}, new String[]{"Not present", "A-spec.", "C-spec."}, ""),
        field(Bank.VARIANT, 33, 0x10, "Variable Speed Alarm", new int[]{0, 1}, new String[]{"Not available", "Available"}, "Not supported by all early instrument cluster / ETACS revisions."),
        field(Bank.VARIANT, 33, 0x20, "Rest reminder", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 33, 0x40, "Instant speed", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 33, 0x80, "Seat belt reminder control type", new int[]{0, 1}, new String[]{"Non_AABT", "AABT"}, ""),
        field(Bank.VARIANT, 34, 0x01, "Seat belt reminder flashing", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 34, 0x06, "Seat belt reminder indicator", new int[]{0, 1, 2}, new String[]{"D&P independent", "D&P integrate", "Not available"}, ""),
        field(Bank.VARIANT, 34, 0x08, "Reverse alarm", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 34, 0x10, "Key reminder", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 34, 0x20, "Lighting monitor", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 34, 0x40, "GCC speed alarm", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 34, 0x80, "Condition buzzer", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 35, 0x01, "Rent-a-car mode IG-OFF always", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 35, 0x02, "Fuel tank type", new int[]{0, 1}, new String[]{"Small", "Normal"}, ""),
        field(Bank.VARIANT, 35, 0x7C, "Service reminder schedule table", new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 31}, new String[]{"Not available", "JPN 10", "JPN 11", "JPN 20", "JPN 30", "JPN 31", "JPN 40", "Reserved 1", "GCC/EXP 10", "AUS", "Reserved 2", "NAS 10", "NAS 11", "NAS 20", "NAS 21", "Reserved 3", "EU 10", "EU 11", "Optional", "EU 20", "GCC/EXP 20", "Function OFF"}, ""),
        field(Bank.VARIANT, 36, 0x0F, "TPMS information", new int[]{0, 1, 2, 3, 4, 5, 6, 7}, new String[]{"N/A", "190/260 kPa", "200/270 kPa", "210/280 kPa", "220kPa", "230kPa", "240kPa", "250kPa"}, ""),
        field(Bank.VARIANT, 36, 0x30, "Horn chirp by keyless", new int[]{0, 1, 2}, new String[]{"NotPresent/ChgNg", "NotPresent/ChgOk", "Present/Chg Ok"}, ""),
        field(Bank.VARIANT, 36, 0x40, "Rear S/R Unlock Output", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 36, 0x80, "Trailer turn detection", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 37, 0x01, "Shift Lever", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 37, 0x02, "AFS/ACL/Leveling", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 37, 0x04, "Satellite Radio", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 37, 0x08, "Auto Stop & Go (AS&G)", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 37, 0x70, "Display opening type", new int[]{0, 1, 2, 3, 4}, new String[]{"Not opening disp", "MMC", "OEM1", "OEM2", "Reserved"}, ""),
        field(Bank.VARIANT, 37, 0x80, "GSI system", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 38, 0x03, "DRL function", new int[]{0, 1, 2, 3}, new String[]{"Present/Chg Ng", "NotPresent/ChgNg", "Present/Chg Ok", "NotPresent/ChgOk"}, ""),
        field(Bank.VARIANT, 38, 0x04, "FACU", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 38, 0x08, "S-AWC Control display", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 38, 0x10, "Diesel particulate filter", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 38, 0x20, "Language mode", new int[]{0, 1}, new String[]{"Not available", "Available"}, ""),
        field(Bank.VARIANT, 38, 0x40, "WSS", new int[]{0, 1}, new String[]{"Not present", "Present"}, ""),
        field(Bank.VARIANT, 38, 0x80, "Door Unlock Mode Customize", new int[]{0, 1}, new String[]{"Disable", "Customize Enable"}, ""),
        field(Bank.VARIANT, 39, 0x07, "RLS overwipe type", new int[]{0, 1, 2, 3, 4, 5, 6, 7}, new String[]{"Type 1", "Type 2", "Type 3", "Type 4", "Type 5", "Type 6", "Type 7", "Type 8"}, ""),
        field(Bank.VARIANT, 39, 0x18, "RLS WS type", new int[]{0, 1, 2, 3}, new String[]{"Type 1 (Clear)", "Type 2 (Green)", "Type 3", "Type 4"}, ""),
        field(Bank.VARIANT, 40, 0x1F, "Security sensor gain setting", new int[]{0, 1, 2, 3, 4, 5, 6, 7, 31}, new String[]{"Type 1", "Type 2", "Type 3", "Type 4", "Type 5", "Type 6", "Type 7", "Type 8", "SNA"}, ""),
    };

    static final Field[] CUSTOM_FIELDS = {
        field(Bank.CUSTOM, 0, 0x0F, "Turn power source", new int[]{0, 1, 15}, new String[]{"ACC or IG1", "IG1", "Cannot select"}, ""),
        field(Bank.CUSTOM, 0, 0xF0, "Comfort flasher", new int[]{0, 1, 15}, new String[]{"Disable", "Enable", "Cannot select"}, ""),
        field(Bank.CUSTOM, 1, 0x0F, "Hazard answer back", new int[]{0, 1, 2, 3, 4, 5, 6, 15}, new String[]{"Lock:1, Unlock:2", "Lock:1, Unlock:0", "Lock:0, Unlock:2", "Lock:2, Unlock:1", "Lock:0, Unlock:1", "Lock:2, Unlock:0", "Lock:0, Unlock:0", "Cannot select"}, ""),
        field(Bank.CUSTOM, 1, 0xF0, "Front wiper operation", new int[]{0, 1, 2, 3, 15}, new String[]{"Normal INT", "Variable INT", "Speed Sensitive", "Rain Sensitive", "Cannot select"}, "Rain Sensitive mode requires a physical rain/light sensor."),
        field(Bank.CUSTOM, 2, 0x0F, "Front/rear wiper washer", new int[]{0, 1, 2, 15}, new String[]{"Only Washer", "Washer&Wiper", "With after wipe", "Cannot select"}, ""),
        field(Bank.CUSTOM, 2, 0xF0, "Intermittent time of rear wiper", new int[]{0, 1, 2, 3, 15}, new String[]{"0 sec", "4 sec", "8 sec", "16 sec", "Cannot select"}, ""),
        field(Bank.CUSTOM, 3, 0x0F, "Rear wiper Low speed mode", new int[]{0, 1, 15}, new String[]{"Disable", "Enable", "Cannot select"}, ""),
        field(Bank.CUSTOM, 3, 0xF0, "Auto fold mirror", new int[]{0, 1, 2, 3, 15}, new String[]{"Not Auto", "Open Vehicle SPD", "Open/Close by IG", "OPN/CLS Keyless", "Cannot select"}, ""),
        field(Bank.CUSTOM, 4, 0x0F, "Sensitivity for auto lamp", new int[]{0, 1, 2, 3, 4, 15}, new String[]{"Level1 bright", "Level2 bright", "Level3", "Level4 dark", "Level5 dark", "Cannot select"}, ""),
        field(Bank.CUSTOM, 4, 0xF0, "Auto lamp linked wiper", new int[]{0, 1, 15}, new String[]{"Disable", "Enable", "Cannot select"}, ""),
        field(Bank.CUSTOM, 5, 0x0F, "Room lamp delay timer with door", new int[]{0, 1, 2, 3, 4, 5, 6, 15}, new String[]{"0 sec", "7.5 sec", "15 sec", "30 sec", "60 sec", "120 sec", "180 sec", "Cannot select"}, ""),
        field(Bank.CUSTOM, 5, 0xF0, "Head lamp auto cut customize", new int[]{0, 1, 2, 3, 4, 5, 15}, new String[]{"Disable", "Enable (A-spec.)", "Enable (B-spec.)", "Enable (C-spec.)", "Enable (D-spec)", "Enable (E-spec)", "Cannot select"}, ""),
        field(Bank.CUSTOM, 6, 0x0F, "Interior lamp auto cut timer", new int[]{0, 1, 2, 3, 15}, new String[]{"Disable", "3min", "30min", "60min", "Cannot select"}, ""),
        field(Bank.CUSTOM, 6, 0xF0, "Auto door lock by vehicle speed", new int[]{0, 1, 2, 15}, new String[]{"Disable", "Relock", "Not relock", "Cannot select"}, ""),
        field(Bank.CUSTOM, 7, 0xF0, "Auto door unlock", new int[]{0, 1, 2, 3, 4, 15}, new String[]{"Disable", "Always(P pos)", "P/W unlock (P)", "Always(Lock pos)", "P/W unlock(Lock)", "Cannot select"}, ""),
        field(Bank.CUSTOM, 8, 0x0F, "Door unlock mode", new int[]{0, 1, 15}, new String[]{"All Doors Unlock", "Dr door Unlock", "Cannot select"}, ""),
        field(Bank.CUSTOM, 8, 0xF0, "Power Door Unlock by Knob", new int[]{0, 1, 15}, new String[]{"Enable", "Disable", "Cannot select"}, ""),
        field(Bank.CUSTOM, 9, 0x0F, "Deadlock Button Operation", new int[]{0, 1, 15}, new String[]{"Twice", "Once", "Cannot select"}, ""),
        field(Bank.CUSTOM, 9, 0xF0, "Horn chirp by keyless", new int[]{0, 1, 2, 3, 15}, new String[]{"Not sound horn", "Lock any time", "Lock/auto ON", "W lock any time", "Cannot select"}, ""),
        field(Bank.CUSTOM, 10, 0x0F, "Buzzer answer back", new int[]{0, 1, 2, 3, 15}, new String[]{"Not sound buzzer", "At KOS", "At keyless", "At Both", "Cannot select"}, ""),
        field(Bank.CUSTOM, 10, 0xF0, "Timer lock timer", new int[]{0, 1, 2, 3, 15}, new String[]{"30 sec", "60 sec", "120 sec", "180 sec", "Cannot select"}, ""),
        field(Bank.CUSTOM, 11, 0x0F, "Alarm", new int[]{0, 1, 15}, new String[]{"Disable", "Enable", "Cannot select"}, ""),
        field(Bank.CUSTOM, 11, 0xF0, "Power window key off timer", new int[]{0, 1, 2, 3, 15}, new String[]{"0 sec", "30 sec", "180 sec", "600 sec", "Cannot select"}, ""),
        field(Bank.CUSTOM, 12, 0x0F, "Duration of pre-alarm", new int[]{0, 1, 15}, new String[]{"10 sec", "6 sec", "Cannot select"}, ""),
        field(Bank.CUSTOM, 12, 0xF0, "Multi mode", new int[]{0, 1, 2, 3, 4, 5, 15}, new String[]{"Disable", "P/W:O&C, D/M:O&C", "P/W:O&C", "P/W:C, D/M:O&C", "D/M:O&C", "P/W:C", "Cannot select"}, ""),
        field(Bank.CUSTOM, 13, 0x0F, "Panic alarm switch", new int[]{0, 1, 15}, new String[]{"Disable", "Enable", "Cannot select"}, ""),
        field(Bank.CUSTOM, 13, 0xF0, "Duration of horn chirp", new int[]{0, 1, 15}, new String[]{"Short", "Long", "Cannot select"}, ""),
        field(Bank.CUSTOM, 14, 0xF0, "KOS key detect out from window", new int[]{0, 1, 15}, new String[]{"Enable", "Disable", "Cannot select"}, ""),
        field(Bank.CUSTOM, 15, 0x0F, "KOS feature", new int[]{0, 1, 2, 3, 15}, new String[]{"Both enable", "DoorEntry enable", "ENG start enable", "Both disable", "Cannot select"}, ""),
        field(Bank.CUSTOM, 15, 0xF0, "KOS unlock disable time", new int[]{0, 1, 2, 15}, new String[]{"0 sec", "3 sec", "5 sec", "Cannot select"}, ""),
        field(Bank.CUSTOM, 16, 0x0F, "Remote ENG starter answer back", new int[]{0, 1, 15}, new String[]{"Disable", "Enable", "Cannot select"}, ""),
        field(Bank.CUSTOM, 16, 0xF0, "P/W down operation after IG OFF", new int[]{0, 1, 15}, new String[]{"Enable", "Disable", "Cannot select"}, ""),
        field(Bank.CUSTOM, 17, 0x0F, "P/W main SW during P/W locked", new int[]{0, 1, 15}, new String[]{"Enable", "Disable", "Cannot select"}, ""),
        field(Bank.CUSTOM, 17, 0xF0, "ACC power auto cut", new int[]{0, 1, 2, 15}, new String[]{"Disable", "30min", "60min", "Cannot select"}, ""),
        field(Bank.CUSTOM, 18, 0xF0, "Comfort flasher switch time", new int[]{0, 1, 15}, new String[]{"Normal", "Long", "Cannot select"}, ""),
        field(Bank.CUSTOM, 19, 0xF0, "Inteligent/Comfort washer custom", new int[]{0, 1, 15}, new String[]{"Disable", "Enable", "Cannot select"}, ""),
        field(Bank.CUSTOM, 20, 0x0F, "Interior illumination control", new int[]{0, 1, 2, 15}, new String[]{"Same EXT lights", "Independe.Normal", "Independent late", "Cannot select"}, ""),
        field(Bank.CUSTOM, 20, 0xF0, "Coming home light", new int[]{0, 1, 2, 3, 4, 15}, new String[]{"Disable", "15 sec", "30 sec", "60 sec", "180 sec", "Cannot select"}, ""),
        field(Bank.CUSTOM, 21, 0x0F, "Welcome light", new int[]{0, 1, 2, 15}, new String[]{"Disable", "Small lamp", "Head lamp", "Cannot select"}, ""),
        field(Bank.CUSTOM, 22, 0x0F, "Rear wiper(linked reverse gear)", new int[]{0, 1, 15}, new String[]{"Enable(R wip.ON)", "Enable(R/F wip.)", "Cannot select"}, ""),
    };

    private EtacsCatalog() {}

    static boolean supportsPart(String part) {
        if (part == null || part.isEmpty()) return false;
        String upper = part.trim().toUpperCase(Locale.ROOT);
        for (String prefix : SUPPORTED_PARTS) {
            if (upper.startsWith(prefix)) return true;
        }
        return false;
    }

    static Field[] fieldsFor(Bank bank) {
        return bank == Bank.VARIANT ? VARIANT_FIELDS : CUSTOM_FIELDS;
    }

    static Field findField(Bank bank, String name) {
        for (Field f : fieldsFor(bank)) {
            if (f.name.equalsIgnoreCase(name)) return f;
        }
        return null;
    }

    static List<Decoded> decode(Bank bank, byte[] data) {
        List<Decoded> list = new ArrayList<>();
        if (data == null || data.length == 0) return list;
        for (Field f : fieldsFor(bank)) {
            if (!f.fits(data)) continue;
            int code = f.readCode(data);
            list.add(new Decoded(f, code, f.labelFor(code)));
        }
        return list;
    }

    static String decodeMirrorSetting(byte[] customData) {
        Field f = findField(Bank.CUSTOM, "Auto fold mirror");
        if (f == null || !f.fits(customData)) return "unavailable";
        int code = f.readCode(customData);
        return f.labelFor(code) + String.format(Locale.ROOT, " (0x%X · B%d high nibble)", code, f.byteIndex);
    }

    static String formatDecoded(Bank bank, byte[] data, String filter) {
        List<Decoded> items = decode(bank, data);
        if (items.isEmpty()) return "No decoded fields available.";
        String needle = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);
        String[] terms = needle.isEmpty() ? new String[0] : needle.split("\\s+");
        StringBuilder out = new StringBuilder();
        int shown = 0;
        for (Decoded d : items) {
            String row = d.field.name + "  =  " + d.label
                    + "  [" + d.field.positionTag()
                    + String.format(Locale.ROOT, " = 0x%X]", d.code);
            String haystack = (row + " " + d.field.warning).toLowerCase(Locale.ROOT);
            boolean match = true;
            for (String term : terms) {
                if (!haystack.contains(term)) {
                    match = false;
                    break;
                }
            }
            if (!match) continue;
            if (shown > 0) out.append('\n');
            out.append(row);
            if (!d.field.warning.isEmpty()) {
                out.append("\n  ! ").append(d.field.warning);
            }
            shown++;
        }
        if (shown == 0) return "No settings match \"" + filter.trim() + "\".";
        return (bank == Bank.VARIANT ? "Variant" : "Custom") + " settings · "
                + shown + " of " + items.size() + "\n\n" + out;
    }

    static String formatDiff(Bank bank, byte[] before, byte[] after) {
        if (before == null || after == null) return "Cannot compare missing coding data.";
        StringBuilder out = new StringBuilder();
        int changes = 0;
        for (Field f : fieldsFor(bank)) {
            if (!f.fits(before) || !f.fits(after)) continue;
            int a = f.readCode(before);
            int b = f.readCode(after);
            if (a != b) {
                if (changes > 0) out.append('\n');
                out.append(f.name).append(" · ")
                   .append(f.labelFor(a)).append(" → ").append(f.labelFor(b))
                   .append(" [").append(f.positionTag())
                   .append(String.format(Locale.ROOT, ": 0x%X → 0x%X]", a, b));
                changes++;
            }
        }
        int maxLen = Math.max(before.length, after.length);
        int rawDiffs = 0;
        StringBuilder raw = new StringBuilder();
        for (int i = 0; i < maxLen; i++) {
            int a = i < before.length ? (before[i] & 0xFF) : -1;
            int b = i < after.length ? (after[i] & 0xFF) : -1;
            if (a != b) {
                raw.append("\nByte ").append(i).append(" (1-based ").append(i + 1).append(") · ")
                   .append(a < 0 ? "--" : String.format(Locale.ROOT, "%02X", a))
                   .append(" → ")
                   .append(b < 0 ? "--" : String.format(Locale.ROOT, "%02X", b));
                rawDiffs++;
            }
        }
        if (rawDiffs == 0) return "All " + before.length + " bytes match.";
        StringBuilder result = new StringBuilder();
        if (changes > 0) {
            result.append("Decoded setting changes · ").append(changes).append('\n').append(out).append("\n\n");
        }
        result.append("Raw byte changes · ").append(rawDiffs).append(raw);
        return result.toString();
    }

    static int countChangedFields(Bank bank, byte[] before, byte[] after) {
        if (before == null || after == null) return 0;
        int count = 0;
        for (Field f : fieldsFor(bank)) {
            if (!f.fits(before) || !f.fits(after)) continue;
            if (f.readCode(before) != f.readCode(after)) count++;
        }
        return count;
    }

    static List<String> collectModifiedWarnings(Bank bank, byte[] before, byte[] after) {
        List<String> warnings = new ArrayList<>();
        if (before == null || after == null) return warnings;
        for (Field f : fieldsFor(bank)) {
            if (f.warning.isEmpty() || !f.fits(before) || !f.fits(after)) continue;
            if (f.readCode(before) != f.readCode(after)) {
                warnings.add(f.name + ": " + f.warning);
            }
        }
        return warnings;
    }

    static byte[] parseHex(String hex) {
        if (hex == null) throw new IllegalArgumentException("Null hex string.");
        String clean = hex.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (clean.isEmpty() || clean.length() % 2 != 0 || !clean.matches("[0-9A-F]+")) {
            throw new IllegalArgumentException("Invalid hex data.");
        }
        byte[] out = new byte[clean.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    static String toHex(byte[] data) {
        if (data == null || data.length == 0) return "";
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(String.format(Locale.ROOT, "%02X", b & 0xFF));
        }
        return sb.toString();
    }
}
