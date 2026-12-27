package app.asx.adaptercheck;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static app.asx.adaptercheck.VehicleCheck.Mode;

public final class VehicleTest {
    private static final String ID = "5A8704820013FF17013A020338363337413634342020";
    private static final String SW = "5A9C0104820013FF3A020338363337413634342D42";
    private static final String VIN_HEX = "5A904A4D42584E47413257435A303030303031";
    // Synthetic 25-byte Custom payload (byte[3] = 0x30 -> Auto fold mirror = 3 = OPN/CLS Keyless)
    private static final String DATA = "000102300405060708090A0B0C0D0E0F101112131415161718";
    // Synthetic 40-byte Variant payload + 4-byte trailer (AABBCCDD)
    private static final String VARIANT_DATA =
            "86180303000100086B00000000000000000000040000200000000000000000000000000000000000";
    private static final String VARIANT_TRAILER = "AABBCCDD";
    private static final String INIT = "ELM327 v1.5>OBDII>AUTO>12.4V>OK>OK>OK>OK>OK>6>7E806410000180000>";
    private static final String PARK = INIT + "7E804410C0000>7E803410D00>";
    private static final String SETUP = PARK + "OK>OK>OK>OK>OK>OK>";
    private static final String SETUP_FULL = SETUP + "OK>";
    private String report = "", commands = "", summary;
    private Etacs.Capture capture;

    private VehicleTest(Mode mode, String input) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        VehicleCheck check = new VehicleCheck(new ByteArrayInputStream(input.getBytes(StandardCharsets.US_ASCII)),
                out, text -> report = text, () -> false);
        summary = check.run(mode);
        capture = check.lastCapture();
        commands = new String(out.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static String singleFrame(String payload) {
        return String.format(Locale.ROOT, "504%02X%s", payload.length() / 2, payload);
    }

    private static String frames(String payload) {
        if (payload.length() / 2 <= 7) return singleFrame(payload);
        StringBuilder s = new StringBuilder(String.format(Locale.ROOT, "5041%03X", payload.length() / 2));
        s.append(payload, 0, 12);
        int sequence = 1;
        for (int i = 12; i < payload.length(); i += 14) {
            s.append(String.format(Locale.ROOT, "\r5042%X", sequence++ % 16))
             .append(payload, i, Math.min(i + 14, payload.length()));
        }
        return s.toString();
    }

    public static void main(String[] args) throws Exception {
        // 1. Existing Mode.CUSTOM read & report comparison checks
        String ack = frames(ID) + ">" + frames(SW) + ">";
        String custom = frames("61B2" + DATA) + ">";
        VehicleTest ok = new VehicleTest(Mode.CUSTOM, SETUP + ack + custom + custom + "OK>");
        assert ok.summary.equals("Two matching reads. No changes made.") : ok.summary;
        assert ok.report.contains(DATA) && ok.report.contains("OPN/CLS Keyless") : ok.report;
        assert ok.capture != null && ok.capture.hasCustom() && !ok.capture.hasVariant();
        assert ok.commands.equals("ATI\rAT@1\rATDP\rATRV\rATD\rATM0\rATTP6\rATCAF1\rATH1\rATDPN\r"
            + "0100\r010C\r010D\rATSH620\rATCRA504\rATCFC1\rATFCSH620\rATFCSD30000A\rATFCSM1\r"
            + "1A87\r1A9C\r21B2\r21B2\rATD\r") : ok.commands;
        assert CustomComparison.supported(ok.report) : ok.report;
        String legacy080 = ok.report
                .replace("OPN/CLS Keyless (0x3 · B3 high nibble)", "undecoded")
                .replace("\n21B2  504 · 61B2 · 25", "21B2  504 · 61B2 · 25");
        assert CustomComparison.compare(legacy080, ok.report).contains("All 25 bytes match.");
        String edited = ok.report.replace(DATA, "00010200" + DATA.substring(8));
        String diff = CustomComparison.compare(ok.report, edited);
        assert diff.contains("Byte 4 · 30 → 00") && diff.contains("Auto fold mirror · OPN/CLS Keyless → Not Auto") : diff;
        assert !CustomComparison.supported(ok.report + "\n" + ok.report);
        assert !CustomComparison.supported(ok.report.replace("version · 19", "version · 20"));

        // 2. Phase 1 full Variant + Custom + VIN + ETACS DTCs read
        String variantReply = frames("61B0" + VARIANT_DATA + VARIANT_TRAILER) + ">";
        String fullInput = SETUP_FULL
                + singleFrame("5092") + ">"
                + ack
                + frames(VIN_HEX) + ">"
                + variantReply + variantReply
                + custom + custom
                + singleFrame("5800") + ">"
                + singleFrame("5081") + ">"
                + "OK>";
        VehicleTest full = new VehicleTest(Mode.ETACS_FULL, fullInput);
        assert full.summary.equals("Variant and Custom reads verified. No changes made.") : full.summary;
        assert full.capture != null && full.capture.hasVariant() && full.capture.hasCustom();
        assert full.capture.part.equals("8637A644") && full.capture.software.equals("8637A644-B");
        assert full.capture.diagVersion == 19;
        assert full.capture.vin.equals("JMBXNGA2WCZ000001") : full.capture.vin;
        assert EtacsCatalog.toHex(full.capture.variantData).equals(VARIANT_DATA);
        assert EtacsCatalog.toHex(full.capture.variantTrailer).equals(VARIANT_TRAILER);
        assert EtacsCatalog.toHex(full.capture.customData).equals(DATA);
        assert full.capture.dtcs != null && full.capture.dtcs.ok && full.capture.dtcs.entries.isEmpty();
        assert full.commands.contains("ATAL\r1092\r1A87\r1A9C\r1A90\r21B0\r21B0\r21B2\r21B2\r1800FF00\r1081\rATD\r")
                : full.commands;

        // Unsupported ETACS part must skip coding reads and still close 1081
        String otherId = "5A8704820013FF17013A020338363337413332322020"; // 8637A322
        String otherSw = "5A9C0104820013FF3A020338363337413332322D41";
        VehicleTest unsup = new VehicleTest(Mode.ETACS_FULL, SETUP_FULL
                + singleFrame("5092") + ">"
                + frames(otherId) + ">" + frames(otherSw) + ">"
                + singleFrame("7F1A11") + ">"
                + singleFrame("5081") + ">OK>");
        assert unsup.summary.contains("Unsupported ETACS part 8637A322") : unsup.summary;
        assert !unsup.commands.contains("21B0") && !unsup.commands.contains("21B2") && unsup.commands.contains("1081");

        // 3. EtacsCatalog field table, bitfield read/write, and search checks
        assert EtacsCatalog.VARIANT_FIELDS.length == 172 : EtacsCatalog.VARIANT_FIELDS.length;
        assert EtacsCatalog.CUSTOM_FIELDS.length == 40 : EtacsCatalog.CUSTOM_FIELDS.length;
        assert EtacsCatalog.supportsPart("8637A644") && EtacsCatalog.supportsPart("8637A644-B");
        assert !EtacsCatalog.supportsPart("8637A322") && !EtacsCatalog.supportsPart("8637B545");

        byte[] cusBytes = EtacsCatalog.parseHex(DATA);
        EtacsCatalog.Field mirrorField = EtacsCatalog.findField(EtacsCatalog.Bank.CUSTOM, "Auto fold mirror");
        assert mirrorField != null && mirrorField.byteIndex == 3 && mirrorField.mask == 0xF0;
        assert mirrorField.readCode(cusBytes) == 3 && mirrorField.labelFor(3).equals("OPN/CLS Keyless");
        cusBytes[3] = (byte) 0x31; // set low nibble = 1 as well
        mirrorField.writeCode(cusBytes, 0);
        assert (cusBytes[3] & 0xFF) == 0x01 : String.format("%02X", cusBytes[3] & 0xFF);
        assert mirrorField.readCode(cusBytes) == 0 && mirrorField.labelFor(0).equals("Not Auto");

        byte[] varBytes = EtacsCatalog.parseHex(VARIANT_DATA);
        EtacsCatalog.Field circ = EtacsCatalog.findField(EtacsCatalog.Bank.VARIANT, "Tire circumference");
        assert circ != null && circ.mask == 0 && circ.readCode(varBytes) == 2155;
        assert circ.labelFor(2155).equals("2155mm");
        circ.writeCode(varBytes, 2082);
        assert circ.readCode(varBytes) == 2082;
        assert EtacsCatalog.findField(EtacsCatalog.Bank.VARIANT, "Vehicle line").labelFor(
                EtacsCatalog.findField(EtacsCatalog.Bank.VARIANT, "Vehicle line").readCode(varBytes)
        ).equals("ASX/RVR/OUTLND S");
        assert EtacsCatalog.findField(EtacsCatalog.Bank.VARIANT, "Fold mirror").readCode(varBytes) == 1;
        assert EtacsCatalog.formatDecoded(EtacsCatalog.Bank.CUSTOM, EtacsCatalog.parseHex(DATA), "mirror")
                .contains("Auto fold mirror  =  OPN/CLS Keyless");

        // 4. CodingFile (.kon / .cuf) encoding, decoding, CRC-16, and offline loader checks
        byte[] kon = CodingFile.encode("JMBXNGA2WCZ000001", "8637A644", EtacsCatalog.parseHex(VARIANT_DATA));
        assert kon.length == CodingFile.FILE_SIZE;
        CodingFile.Record konRec = CodingFile.decode(kon);
        assert konRec.vin.equals("JMBXNGA2WCZ000001") && konRec.part.equals("8637A644");
        assert konRec.copiesMatch && konRec.crcValid;
        assert EtacsCatalog.toHex(konRec.coding).equals(VARIANT_DATA);
        // Test BOM-less file compatibility
        byte[] noBom = Arrays.copyOfRange(kon, 3, kon.length);
        assert CodingFile.decode(noBom).crcValid;
        // Test corrupted CRC detection
        byte[] badCrc = Arrays.copyOf(kon, kon.length);
        badCrc[1227] = (badCrc[1227] == '0') ? (byte) '1' : (byte) '0';
        assert !CodingFile.decode(badCrc).crcValid;

        byte[] cuf = CodingFile.encode("JMBXNGA2WCZ000001", "8637A644", EtacsCatalog.parseHex(DATA));
        Etacs.Capture loadedCuf = CustomComparison.loadSavedFile(cuf, "ETACS-8637A644.cuf");
        assert loadedCuf.hasCustom() && !loadedCuf.hasVariant();
        assert EtacsCatalog.toHex(loadedCuf.customData).equals(DATA);
        Etacs.Capture loadedKon = CustomComparison.loadSavedFile(kon, "ETACS-8637A644.kon");
        assert loadedKon.hasVariant() && !loadedKon.hasCustom();
        assert EtacsCatalog.toHex(loadedKon.variantData).equals(VARIANT_DATA);
        Etacs.Capture loadedTxt = CustomComparison.loadSavedFile(full.report.getBytes(StandardCharsets.UTF_8), "report.txt");
        assert loadedTxt.hasVariant() && loadedTxt.hasCustom();

        // 5. EtacsDtc decoder checks
        EtacsDtc.Result noDtc = EtacsDtc.decodePayload("5800");
        assert noDtc.ok && noDtc.entries.isEmpty();
        EtacsDtc.Result twoDtcs = EtacsDtc.decodePayload("5802A22C80C10040");
        assert twoDtcs.ok && twoDtcs.entries.size() == 2;
        assert twoDtcs.entries.get(0).code.equals("B222C") && twoDtcs.entries.get(0).active;
        assert twoDtcs.entries.get(1).code.equals("U0100") && !twoDtcs.entries.get(1).active;
        assert !EtacsDtc.decodePayload("7F1811").ok;

        // 6. Stationary & safety gate rejection checks
        for (String bad : new String[]{PARK.replace("0C0000", "0C0001"), PARK.replace("0D00>", "0D01>"),
                PARK.replace("7E8", "7E9"), PARK.replace("00180000", "00100000"),
                PARK.replace("7E803410D00", "NO DATA"), PARK.replace("6>7E8", "A6>7E8")}) {
            VehicleTest rejected = new VehicleTest(Mode.ETACS_FULL, bad + "OK>");
            assert !rejected.commands.contains("ATSH620") : rejected.commands;
        }
        assert !new VehicleTest(Mode.CUSTOM, PARK + "?>OK>").commands.contains("1A87");
        assert !new VehicleTest(Mode.ETACS, SETUP + ack + "OK>").commands.contains("21B2");
        assert !new VehicleTest(Mode.CUSTOM, SETUP + frames(ID) + ">" +
                frames(SW.substring(0, 40) + "43") + ">OK>").commands.contains("21B2");
        VehicleTest different = new VehicleTest(Mode.CUSTOM, SETUP + ack + custom +
                frames("61B2FF" + DATA.substring(2)) + ">OK>");
        assert different.summary.startsWith("No matching pair") && !different.report.contains(DATA);
        assert !new VehicleTest(Mode.CUSTOM, SETUP + ack + custom + "50410").commands.endsWith("ATD\r");

        // 7. Existing ISO-TP, OBD Mode 03, Parameter, Snapshot & Probe checks
        try {
            IsoTp.assemble(frames(ID).replace("50421", "50423"), "504", "1A87");
            throw new AssertionError("Skipped sequence accepted");
        } catch (IllegalArgumentException expected) { }
        assert StoredCodes.decode("7E8024300", "7E8").startsWith("No stored");
        assert StoredCodes.decode("7E80443010133", "7E8").contains("P0133");
        assert StoredCodes.decode("7E8024301", "7E8").contains("unknown");
        assert StoredCodes.decode("7E8037F0311", "7E8").contains("unknown");
        assert StoredCodes.decode("NO DATA", "7E8").contains("unknown");
        assert Parameter.values().length == 26;
        assert Parameter.MODULE.decode("3744").equals("14.148 V");
        assert Parameter.RPM.decode("0D4B").equals("850.75 rpm");
        assert Parameter.MONITORS.decode("00080000").contains("compression ignition");
        VehicleTest snapshot = new VehicleTest(Mode.SNAPSHOT, INIT + "14.4V>7E804410C0D4B>7E803410D00>OK>");
        assert snapshot.report.contains("850.75 rpm") && snapshot.report.contains("0 km/h");
        assert snapshot.summary.contains("2 of 2");
        ProbeTest.simulate("+CONNECTING<<>? >ATI\rELM327 v1.5>OBD>AUTO>12.4V>",
                "ATI\rAT@1\rATDP\rATRV\r");
        assert ProbeTest.simulate("ELM327>OBD>ATI ELM327>", "ATI\rAT@1\rATDP\r").outcome == Probe.Outcome.ORDER;
        System.out.println("Read-only vehicle & Phase 1 ETACS checks passed");
    }
}
