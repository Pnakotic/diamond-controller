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
    // Modified Custom payload (byte[3] = 0x00 -> Auto fold mirror = 0 = Not Auto)
    private static final String DATA_NOT_AUTO = "000102000405060708090A0B0C0D0E0F101112131415161718";
    // Synthetic 50-byte Variant payload + 4-byte trailer (AABBCCDD)
    private static final String VARIANT_DATA =
            "86180303000100086B0000000000000000000004000020000000000000000000000000000000000000000000000000000000";
    private static final String VARIANT_EDITED =
            "86180303000100086B0000000000000000000000000020000000000000000000000000000000000000000000000000000000";
    private static final String VARIANT_TRAILER = "AABBCCDD";
    private static final String INIT = "ELM327 v1.5>OBDII>AUTO>12.4V>OK>OK>OK>OK>OK>OK>6>7E806410000180000>";
    private static final String PARK = INIT + "7E804410C0000>7E803410D00>";
    private static final String SETUP = PARK + "OK>OK>OK>OK>OK>OK>";
    private static final String SETUP_FULL = SETUP + "OK>";
    private static final String SETUP_WRITE = SETUP_FULL + "OK>"; // includes ATSTFF
    private static final String DTC_TOGGLE_OK = "OK>OK>NO DATA>OK>OK>NO DATA>OK>OK>OK>OK>OK>OK>OK>OK>";
    private static final String RESTORE_FMT_OK = "OK>OK>OK>OK>OK>";
    private static final Etacs.Sleeper NO_SLEEP = ms -> {};

    private String report = "", commands = "", summary;
    private Etacs.Capture capture;
    private Etacs.WriteOutcome writeOutcome;

    private VehicleTest(Mode mode, String input) {
        this(mode, input, null, () -> false);
    }

    private VehicleTest(Mode mode, String input, VehicleCheck.WriteRequest writeReq) {
        this(mode, input, writeReq, () -> false);
    }

    private VehicleTest(Mode mode, String input, VehicleCheck.WriteRequest writeReq, Probe.Cancellation cancel) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        VehicleCheck check = new VehicleCheck(
                new ByteArrayInputStream(input.getBytes(StandardCharsets.US_ASCII)),
                out, text -> report = text, cancel, writeReq, NO_SLEEP);
        summary = check.run(mode);
        capture = check.lastCapture();
        writeOutcome = check.lastWriteOutcome();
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

    private static String repeatOk(int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) sb.append("OK>");
        return sb.toString();
    }

    public static void main(String[] args) throws Exception {
        // 1. Existing Mode.CUSTOM read & report comparison checks
        String ack = frames(ID) + ">" + frames(SW) + ">";
        String custom = frames("61B2" + DATA) + ">";
        VehicleTest ok = new VehicleTest(Mode.CUSTOM, SETUP + ack + custom + custom + "OK>");
        assert ok.summary.equals("Two matching reads. No changes made.") : ok.summary;
        assert ok.report.contains(DATA) && ok.report.contains("OPN/CLS Keyless") : ok.report;
        assert ok.capture != null && ok.capture.hasCustom() && !ok.capture.hasVariant();
        assert ok.commands.equals("ATI\rAT@1\rATDP\rATRV\rATD\rATE0\rATM0\rATTP6\rATCAF1\rATH1\rATDPN\r"
            + "0100\r010C\r010D\rATSH620\rATCRA504\rATCFC1\rATFCSH620\rATFCSD30000A\rATFCSM1\r"
            + "1A87\r1A9C\r21B2\r21B2\rATD\r") : ok.commands;
        assert CustomComparison.supported(ok.report) : ok.report;
        String legacy080 = ok.report
                .replace("OPN/CLS Keyless (0x3 · B3 high nibble)", "undecoded")
                .replace("\n21B2  504 · 61B2 · 25", "21B2  504 · 61B2 · 25");
        assert CustomComparison.compare(legacy080, ok.report).contains("All 25 bytes match.");
        String edited = ok.report.replace(DATA, DATA_NOT_AUTO);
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

        // Unsupported ETACS part skips coding reads and still closes 1081
        String otherId = "5A8704820013FF17013A020338363337413332322020"; // 8637A322
        String otherSw = "5A9C0104820013FF3A020338363337413332322D41";
        VehicleTest unsup = new VehicleTest(Mode.ETACS_FULL, SETUP_FULL
                + singleFrame("5092") + ">"
                + frames(otherId) + ">" + frames(otherSw) + ">"
                + singleFrame("7F1A11") + ">"
                + singleFrame("5081") + ">OK>");
        assert unsup.summary.contains("Unsupported ETACS part 8637A322") : unsup.summary;
        assert !unsup.commands.contains("21B0") && !unsup.commands.contains("21B2") && unsup.commands.contains("1081");

        // 3. EtacsSecurity & IsoTp segmentation / raw reply parser checks
        assert EtacsSecurity.familyForEtacs("8637A644") == 1;
        assert EtacsSecurity.familyForEtacs("8637A644-B") == 1;
        assert EtacsSecurity.familyForEtacs("8637A322") == 0;
        assert EtacsSecurity.familyForEtacs("8637B545") == 0;
        assert EtacsSecurity.familyForEtacs("1860A001") == 0;
        // 0x0001 * 133 + 9990 = 10123 (0x278B); 0x0002 * 133 + 9990 = 10256 (0x2810)
        assert EtacsSecurity.computeKeyHex(1, "00010002").equals("278B2810");
        assert EtacsSecurity.computeKeyHex(1, "FFFF0000").equals("26812706");

        byte[] customWriteMsg = EtacsCatalog.parseHex("3BB2" + DATA_NOT_AUTO);
        List<String> cusFrames = IsoTp.segmentFrames(customWriteMsg);
        assert cusFrames.size() == 4 : cusFrames.size();
        assert cusFrames.get(0).equals("101B3BB200010200") : cusFrames.get(0);
        assert cusFrames.get(1).startsWith("21") && cusFrames.get(1).length() == 16;
        assert cusFrames.get(3).startsWith("23") && cusFrames.get(3).length() == 16;

        byte[] varWriteMsg = EtacsCatalog.parseHex("3BB0" + VARIANT_EDITED + VARIANT_TRAILER);
        List<String> varFrames = IsoTp.segmentFrames(varWriteMsg);
        assert varFrames.size() == 9 : varFrames.size(); // 56 bytes: 6 + 7*7 + 1 = 56
        assert varFrames.get(0).startsWith("10383BB0") : varFrames.get(0);
        assert varFrames.get(8).equals("28DD000000000000") : varFrames.get(8);

        assert "7BB2".equals(IsoTp.parseRawReply("504027BB2", "504"));
        assert "7BB0".equals(IsoTp.parseRawReply("027BB0", "504"));
        assert IsoTp.parseRawReply("504027E02", "504") == null;
        assert "7BB2".equals(IsoTp.parseRawReply("504037F3B78\r504027BB2", "504"));
        assert IsoTp.isPending(IsoTp.parseRawReply("504037F3B78", "504"));

        // 4. Phase 2 Mode.WRITE_CUSTOM happy path (segmented TX + read-back verified)
        String customWriteInput = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + custom // fresh 21B2 before write
                + repeatOk(4) // ATAT0, ATCAF0, ATST03, ATR0
                + repeatOk(4) // FF + 3 CFs under ATR0
                + singleFrame("7BB2") + ">" // ATR1 returns immediate 7BB2
                + RESTORE_FMT_OK
                + frames("61B2" + DATA_NOT_AUTO) + ">" // verified read-back
                + singleFrame("5800") + ">"
                + singleFrame("5081") + ">OK>";
        VehicleTest cwOk = new VehicleTest(Mode.WRITE_CUSTOM, customWriteInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)));
        assert cwOk.writeOutcome != null && cwOk.writeOutcome.ok && cwOk.writeOutcome.wrote && !cwOk.writeOutcome.rebooted
                : cwOk.summary;
        assert cwOk.summary.contains("written and verified") : cwOk.summary;
        assert cwOk.capture != null && EtacsCatalog.toHex(cwOk.capture.customData).equals(DATA_NOT_AUTO);
        assert cwOk.report.contains("Not Auto") : cwOk.report;
        assert cwOk.commands.contains("101B3BB200010200\r") : cwOk.commands;

        // 5. Phase 2 Mode.WRITE_CUSTOM unchanged short-circuit (must NOT send ATCAF0 / 3BB2)
        String customSameInput = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + custom
                + singleFrame("5081") + ">OK>";
        VehicleTest cwSame = new VehicleTest(Mode.WRITE_CUSTOM, customSameInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA)));
        assert cwSame.writeOutcome != null && cwSame.writeOutcome.ok && !cwSame.writeOutcome.wrote;
        assert !cwSame.commands.contains("ATCAF0") && !cwSame.commands.contains("3BB2");

        // 6. Phase 2 Mode.WRITE_CUSTOM auto-format fallback when segmented TX gets empty reply
        String customFallbackInput = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + custom
                + repeatOk(4) // ATAT0, ATCAF0, ATST03, ATR0
                + repeatOk(4) // 4 segmented frames
                + "OK>" // ATR1 empty
                + "OK>" // ATST73
                + "NO DATA>NO DATA>NO DATA>NO DATA>NO DATA>NO DATA>" // 6x 023E02 empty
                + RESTORE_FMT_OK
                + singleFrame("7BB2") + ">" // ATCAF1 direct fallback succeeds!
                + frames("61B2" + DATA_NOT_AUTO) + ">"
                + singleFrame("5800") + ">"
                + singleFrame("5081") + ">OK>";
        VehicleTest cwFallback = new VehicleTest(Mode.WRITE_CUSTOM, customFallbackInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)));
        assert cwFallback.writeOutcome != null && cwFallback.writeOutcome.ok && cwFallback.writeOutcome.wrote : cwFallback.summary;
        assert cwFallback.commands.contains("3BB2" + DATA_NOT_AUTO + "\r");

        // 7. Phase 2 Mode.WRITE_CUSTOM NRC 0x31 rejection
        String customNrcInput = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + custom
                + repeatOk(4) + repeatOk(4)
                + singleFrame("7F3B31") + ">"
                + RESTORE_FMT_OK
                + custom // unchanged read-back
                + singleFrame("5800") + ">"
                + singleFrame("5081") + ">OK>";
        VehicleTest cwNrc = new VehicleTest(Mode.WRITE_CUSTOM, customNrcInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)));
        assert cwNrc.writeOutcome != null && !cwNrc.writeOutcome.ok && !cwNrc.writeOutcome.wrote;
        assert cwNrc.summary.contains("NRC 0x31") : cwNrc.summary;

        // 8. Phase 2 Mode.WRITE_VARIANT full happy path (DTC off -> 1092 -> 2701/2702 -> 3BB0 + pending -> DTC on -> 1101 -> reconnect -> read-back)
        String varEditedReply = frames("61B0" + VARIANT_EDITED + VARIANT_TRAILER) + ">";
        String varWriteInput = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply // live 21B0 (50 data + 4 trailer AABBCCDD)
                + DTC_TOGGLE_OK // disable DTC storage on 7DF & 01C + restore filter
                + singleFrame("5092") + ">" // re-open 1092
                + singleFrame("670100010002") + ">" // 2701 seed
                + singleFrame("670234") + ">" // 2702 key accepted
                + repeatOk(4) // ATAT0, ATCAF0, ATST03, ATR0
                + repeatOk(9) // 9 segmented frames (FF + 8 CFs)
                + singleFrame("7F3B78") + ">" // ATR1 returns ResponsePending
                + "OK>" // ATST73
                + singleFrame("7BB0") + ">" // 023E02 poll receives 7BB0!
                + RESTORE_FMT_OK
                + DTC_TOGGLE_OK // re-enable DTC storage
                + "NO DATA>" // 1101 reboot
                + "NO DATA>" // 1st post-reboot 1092 attempt
                + singleFrame("5092") + ">" // 2nd attempt: ETACS back online!
                + varEditedReply // post-reboot 21B0 verified
                + custom // post-reboot 21B2
                + singleFrame("5800") + ">"
                + singleFrame("5081") + ">OK>";
        VehicleTest vwOk = new VehicleTest(Mode.WRITE_VARIANT, varWriteInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwOk.writeOutcome != null && vwOk.writeOutcome.ok && vwOk.writeOutcome.wrote && vwOk.writeOutcome.rebooted
                : vwOk.summary;
        assert vwOk.commands.contains("8502FF0002\r") && vwOk.commands.contains("8502FF0001\r");
        assert vwOk.commands.contains("2702278B2810\r") : vwOk.commands;
        assert !vwOk.report.contains("278B2810") : "Security key leaked into log!";
        assert vwOk.commands.contains("28DD000000000000\r") : "Live trailer not preserved!";
        assert vwOk.commands.contains("1101\r");
        assert vwOk.capture != null && EtacsCatalog.toHex(vwOk.capture.variantData).equals(VARIANT_EDITED);

        // 9. Phase 2 Mode.WRITE_VARIANT SecurityAccess denied must still re-enable DTC storage in finally & NOT reboot
        String varDeniedInput = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply
                + DTC_TOGGLE_OK // disable DTC
                + singleFrame("5092") + ">"
                + singleFrame("670100010002") + ">"
                + singleFrame("7F2735") + ">" // invalid key
                + DTC_TOGGLE_OK // finally MUST re-enable DTC!
                + singleFrame("5081") + ">OK>";
        VehicleTest vwDenied = new VehicleTest(Mode.WRITE_VARIANT, varDeniedInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwDenied.writeOutcome != null && !vwDenied.writeOutcome.ok && !vwDenied.writeOutcome.wrote;
        assert vwDenied.commands.contains("8502FF0001\r") : "DTC storage was not re-enabled after security denial!";
        assert !vwDenied.commands.contains("1101\r") && !vwDenied.commands.contains("10383BB0");

        // 10. Phase 2 Mode.CLEAR_ETACS_DTCS test
        String clearInput = SETUP_WRITE
                + singleFrame("5092") + ">"
                + singleFrame("54FF00") + ">"
                + singleFrame("5800") + ">"
                + singleFrame("5081") + ">OK>";
        VehicleTest clr = new VehicleTest(Mode.CLEAR_ETACS_DTCS, clearInput);
        assert clr.summary.equals("ETACS trouble codes cleared.") : clr.summary;
        assert clr.commands.contains("14FF00\r1800FF00\r1081\r");

        // 11. Voltage safety gate blocks writes when battery < 11.5V or > 15.5V
        VehicleTest lowVolt = new VehicleTest(Mode.WRITE_CUSTOM,
                INIT.replace("12.4V", "11.2V") + "OK>",
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)));
        assert lowVolt.summary.contains("outside safe write range") && !lowVolt.commands.contains("ATSH620") : lowVolt.summary;
        VehicleTest highVolt = new VehicleTest(Mode.WRITE_VARIANT,
                INIT.replace("12.4V", "16.1V") + "OK>",
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert highVolt.summary.contains("outside safe write range") && !highVolt.commands.contains("ATSH620") : highVolt.summary;

        // 12. Part number mismatch blocks write before 3BB2
        String id645 = "5A8704820013FF17013A020338363337413634352020";
        VehicleTest mismatch = new VehicleTest(Mode.WRITE_CUSTOM,
                SETUP_WRITE + singleFrame("5092") + ">" + frames(id645) + ">" + singleFrame("5081") + ">OK>",
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)));
        assert mismatch.summary.contains("part mismatch") && !mismatch.commands.contains("21B2") && !mismatch.commands.contains("3BB2");

        // 13. EtacsCatalog field table, bitfield read/write, warnings, and search checks
        assert EtacsCatalog.VARIANT_FIELDS.length == 172 : EtacsCatalog.VARIANT_FIELDS.length;
        assert EtacsCatalog.CUSTOM_FIELDS.length == 40 : EtacsCatalog.CUSTOM_FIELDS.length;
        assert EtacsCatalog.supportsPart("8637A644") && EtacsCatalog.supportsPart("8637A644-B");
        assert !EtacsCatalog.supportsPart("8637A322") && !EtacsCatalog.supportsPart("8637B545");
        assert EtacsCatalog.countChangedFields(EtacsCatalog.Bank.CUSTOM,
                EtacsCatalog.parseHex(DATA), EtacsCatalog.parseHex(DATA_NOT_AUTO)) == 1;

        byte[] cusBytes = EtacsCatalog.parseHex(DATA);
        EtacsCatalog.Field mirrorField = EtacsCatalog.findField(EtacsCatalog.Bank.CUSTOM, "Auto fold mirror");
        assert mirrorField != null && mirrorField.byteIndex == 3 && mirrorField.mask == 0xF0;
        assert mirrorField.readCode(cusBytes) == 3 && mirrorField.labelFor(3).equals("OPN/CLS Keyless");
        cusBytes[3] = (byte) 0x31;
        mirrorField.writeCode(cusBytes, 0);
        assert (cusBytes[3] & 0xFF) == 0x01;
        assert mirrorField.readCode(cusBytes) == 0 && mirrorField.labelFor(0).equals("Not Auto");

        byte[] varBytes = EtacsCatalog.parseHex(VARIANT_DATA);
        EtacsCatalog.Field circ = EtacsCatalog.findField(EtacsCatalog.Bank.VARIANT, "Tire circumference");
        assert circ != null && circ.mask == 0 && circ.readCode(varBytes) == 2155;
        circ.writeCode(varBytes, 2082);
        assert circ.readCode(varBytes) == 2082;
        assert EtacsCatalog.findField(EtacsCatalog.Bank.VARIANT, "Vehicle line").labelFor(
                EtacsCatalog.findField(EtacsCatalog.Bank.VARIANT, "Vehicle line").readCode(varBytes)
        ).equals("ASX/RVR/OUTLND S");

        // 14. CodingFile (.kon / .cuf) encoding, decoding, CRC-16, and offline loader checks
        byte[] kon = CodingFile.encode("JMBXNGA2WCZ000001", "8637A644", EtacsCatalog.parseHex(VARIANT_DATA));
        assert kon.length == CodingFile.FILE_SIZE;
        CodingFile.Record konRec = CodingFile.decode(kon);
        assert konRec.vin.equals("JMBXNGA2WCZ000001") && konRec.part.equals("8637A644");
        assert konRec.copiesMatch && konRec.crcValid;
        assert EtacsCatalog.toHex(konRec.coding).equals(VARIANT_DATA);
        byte[] noBom = Arrays.copyOfRange(kon, 3, kon.length);
        assert CodingFile.decode(noBom).crcValid;
        byte[] badCrc = Arrays.copyOf(kon, kon.length);
        badCrc[1227] = (badCrc[1227] == '0') ? (byte) '1' : (byte) '0';
        assert !CodingFile.decode(badCrc).crcValid;

        byte[] cuf = CodingFile.encode("JMBXNGA2WCZ000001", "8637A644", EtacsCatalog.parseHex(DATA));
        assert CustomComparison.loadSavedFile(cuf, "ETACS-8637A644.cuf").hasCustom();
        assert CustomComparison.loadSavedFile(kon, "ETACS-8637A644.kon").hasVariant();
        assert CustomComparison.loadSavedFile(full.report.getBytes(StandardCharsets.UTF_8), "report.txt").hasVariant();

        // 15. EtacsDtc decoder checks
        assert EtacsDtc.decodePayload("5800").entries.isEmpty();
        EtacsDtc.Result twoDtcs = EtacsDtc.decodePayload("5802A22C80C10040");
        assert twoDtcs.ok && twoDtcs.entries.size() == 2
                && twoDtcs.entries.get(0).code.equals("B222C") && twoDtcs.entries.get(0).active
                && twoDtcs.entries.get(1).code.equals("U0100") && !twoDtcs.entries.get(1).active;
        assert !EtacsDtc.decodePayload("7F1811").ok;

        // 16. Stationary & safety gate rejection checks for reads & writes
        for (String bad : new String[]{PARK.replace("0C0000", "0C0001"), PARK.replace("0D00>", "0D01>"),
                PARK.replace("7E8", "7E9"), PARK.replace("00180000", "00100000"),
                PARK.replace("7E803410D00", "NO DATA"), PARK.replace("6>7E8", "A6>7E8")}) {
            assert !new VehicleTest(Mode.ETACS_FULL, bad + "OK>").commands.contains("ATSH620");
            assert !new VehicleTest(Mode.WRITE_CUSTOM, bad + "OK>",
                    new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO))).commands.contains("ATSH620");
        }
        assert !new VehicleTest(Mode.CUSTOM, PARK + "?>OK>").commands.contains("1A87");
        assert !new VehicleTest(Mode.ETACS, SETUP + ack + "OK>").commands.contains("21B2");
        assert !new VehicleTest(Mode.CUSTOM, SETUP + frames(ID) + ">" +
                frames(SW.substring(0, 40) + "43") + ">OK>").commands.contains("21B2");
        VehicleTest different = new VehicleTest(Mode.CUSTOM, SETUP + ack + custom +
                frames("61B2FF" + DATA.substring(2)) + ">OK>");
        assert different.summary.startsWith("No matching pair") && !different.report.contains(DATA);
        assert !new VehicleTest(Mode.CUSTOM, SETUP + ack + custom + "50410").commands.endsWith("ATD\r");

        // 17. Existing ISO-TP, OBD Mode 03, Parameter, Snapshot & Probe checks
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

        // 18. v1.1.0 audit regression tests
        // 18a. Echo-enabled parseRawReply & inline ResponsePending IsoTp.assemble
        assert "7BB0".equals(IsoTp.parseRawReply("023E02\r504027BB0", "504", "023E02"));
        assert IsoTp.isPending(IsoTp.parseRawReply("023E02\r504037F3B78", "504", "023E02"));
        assert "7BB2".equals(IsoTp.parseRawReply("3BB2" + DATA_NOT_AUTO + "\r504027BB2", "504", "3BB2" + DATA_NOT_AUTO));
        assert "54FF00".equals(IsoTp.assemble("504037F1478\r5040354FF00", "504", "14FF00"));

        // 18b. Variant write with echoed 023E02 polling line succeeds
        String varEchoPollInput = varWriteInput.replace(
                "OK>" + singleFrame("7BB0") + ">",
                "OK>023E02\r" + singleFrame("7BB0") + ">");
        VehicleTest vwEcho = new VehicleTest(Mode.WRITE_VARIANT, varEchoPollInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwEcho.writeOutcome != null && vwEcho.writeOutcome.ok && vwEcho.writeOutcome.wrote : vwEcho.summary;

        // 18c. Custom ATCAF1 fallback with echoed 3BB2 command succeeds
        String customEchoFallbackInput = customFallbackInput.replace(
                RESTORE_FMT_OK + singleFrame("7BB2") + ">",
                RESTORE_FMT_OK + "3BB2" + DATA_NOT_AUTO + "\r" + singleFrame("7BB2") + ">");
        VehicleTest cwEchoFallback = new VehicleTest(Mode.WRITE_CUSTOM, customEchoFallbackInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)));
        assert cwEchoFallback.writeOutcome != null && cwEchoFallback.writeOutcome.ok && cwEchoFallback.writeOutcome.wrote
                : cwEchoFallback.summary;

        // 18d. Adapter rejecting ATCAF0 aborts raw segmented Variant TX without sending 10383BB0 or rebooting
        String varBadCaf0Input = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply
                + DTC_TOGGLE_OK
                + singleFrame("5092") + ">"
                + singleFrame("670100010002") + ">"
                + singleFrame("670234") + ">"
                + "OK>?>" // ATAT0 OK, ATCAF0 rejected with ?
                + RESTORE_FMT_OK
                + variantReply // read-back unchanged
                + DTC_TOGGLE_OK // finally re-enables DTC storage
                + singleFrame("5081") + ">OK>";
        VehicleTest vwBadCaf0 = new VehicleTest(Mode.WRITE_VARIANT, varBadCaf0Input,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwBadCaf0.writeOutcome != null && !vwBadCaf0.writeOutcome.ok && !vwBadCaf0.writeOutcome.wrote;
        assert !vwBadCaf0.commands.contains("10383BB0") && !vwBadCaf0.commands.contains("1101\r");
        assert vwBadCaf0.commands.contains("8502FF0001\r");

        // 18e. Adapter rejecting ATSH7DF during DTC suppression aborts before SecurityAccess
        String varBadDtcHeader = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply
                + "?>OK>OK>OK>NO DATA>OK>OK>OK>OK>OK>OK>OK>OK>" // ATSH7DF fails, ATSH01C runs, restore filter OK
                + DTC_TOGGLE_OK // finally re-enables DTC storage
                + singleFrame("5081") + ">OK>";
        VehicleTest vwBadDtc = new VehicleTest(Mode.WRITE_VARIANT, varBadDtcHeader,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwBadDtc.writeOutcome != null && !vwBadDtc.writeOutcome.ok && !vwBadDtc.writeOutcome.wrote;
        assert !vwBadDtc.commands.contains("2701\r") && vwBadDtc.commands.contains("8502FF0001\r");

        // 18f. Disconnect during 2702 SecurityAccess key must NOT leak key in error summary
        String varDropOnKey = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply
                + DTC_TOGGLE_OK
                + singleFrame("5092") + ">"
                + singleFrame("670100010002") + ">"
                + "50403"; // truncated EOF during 2702 reply
        VehicleTest vwDropKey = new VehicleTest(Mode.WRITE_VARIANT, varDropOnKey,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwDropKey.summary.contains("at 2702.") : vwDropKey.summary;
        assert !vwDropKey.summary.contains("278B2810") && !vwDropKey.report.contains("278B2810") : vwDropKey.summary;

        // 18g. Soft cancellation after DTC suppression still re-enables DTC storage in finally
        final boolean[] softCancel = {false};
        String varSoftCancelInput = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply
                + DTC_TOGGLE_OK
                + DTC_TOGGLE_OK // finally re-enables DTC storage despite softCancel=true
                + singleFrame("5081") + ">";
        ByteArrayOutputStream scOut = new ByteArrayOutputStream();
        VehicleCheck scCheck = new VehicleCheck(
                new ByteArrayInputStream(varSoftCancelInput.getBytes(StandardCharsets.US_ASCII)),
                new FilterOutputStream(scOut) {
                    private final StringBuilder seen = new StringBuilder();
                    @Override public void write(byte[] b, int off, int len) throws IOException {
                        out.write(b, off, len);
                        seen.append(new String(b, off, len, StandardCharsets.US_ASCII));
                        if (!softCancel[0] && seen.toString().contains("8502FF0002\r")
                                && seen.toString().endsWith("ATSTFF\r")) {
                            softCancel[0] = true;
                        }
                    }
                },
                text -> {}, () -> softCancel[0],
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)),
                NO_SLEEP);
        String scSummary = scCheck.run(Mode.WRITE_VARIANT);
        String scCmds = new String(scOut.toByteArray(), StandardCharsets.US_ASCII);
        assert scSummary.equals("Check cancelled.") : scSummary;
        assert scCmds.contains("8502FF0002\r") && scCmds.contains("8502FF0001\r") : scCmds;
        assert !scCmds.contains("2701\r");

        // 18h. Defensive codec edge cases (non-hex DTC, oversized VIN, oversized diag version)
        assert !EtacsDtc.decodePayload("58ZZ").ok;
        assert !EtacsDtc.decodePayload("5801GG0080").ok;
        String hugeVin = new String(new char[100]).replace('\0', 'A');
        byte[] hugeVinKon = CodingFile.encode(hugeVin, "8637A644", EtacsCatalog.parseHex(VARIANT_DATA));
        CodingFile.Record hugeVinRec = CodingFile.decode(hugeVinKon);
        assert hugeVinRec.crcValid && hugeVinRec.copiesMatch && hugeVinRec.part.equals("8637A644");
        Etacs.Capture badDiag = CustomComparison.loadSavedFile(
                full.report.replace("Diagnostic version · 19", "Diagnostic version · 999999999999")
                        .getBytes(StandardCharsets.UTF_8), "report.txt");
        assert badDiag.diagVersion == -1 && badDiag.hasVariant();

        // 18i. Pre-write BackupSink receives exact live ECU bytes on Custom & Variant writes (and skips when unchanged)
        List<String> backupEvents = new ArrayList<>();
        Etacs.BackupSink sink = (vin, part, bank, liveData) -> {
            backupEvents.add(part + ":" + bank + ":" + EtacsCatalog.toHex(liveData) + ":" + vin);
            return "Downloads/DiamondController/auto-" + part + (bank == EtacsCatalog.Bank.VARIANT ? ".kon" : ".cuf");
        };
        StringBuilder sinkReport = new StringBuilder();
        VehicleCheck cwSink = new VehicleCheck(
                new ByteArrayInputStream(customWriteInput.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> { sinkReport.setLength(0); sinkReport.append(text); },
                () -> false,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)),
                NO_SLEEP, sink);
        assert cwSink.run(Mode.WRITE_CUSTOM).contains("written and verified");
        assert backupEvents.size() == 1
                && backupEvents.get(0).equals("8637A644:CUSTOM:" + DATA + ":JMBXNGA2WCZ000001") : backupEvents;
        assert sinkReport.toString().contains("Auto-backup saved · Downloads/DiamondController/auto-8637A644.cuf") : sinkReport;

        VehicleCheck cwSameSink = new VehicleCheck(
                new ByteArrayInputStream(customSameInput.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA)),
                NO_SLEEP, sink);
        cwSameSink.run(Mode.WRITE_CUSTOM);
        assert backupEvents.size() == 1 : "Unchanged write should not create redundant backup";

        VehicleCheck vwSink = new VehicleCheck(
                new ByteArrayInputStream(varWriteInput.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> { sinkReport.setLength(0); sinkReport.append(text); },
                () -> false,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)),
                NO_SLEEP, sink);
        assert vwSink.run(Mode.WRITE_VARIANT).contains("Variant written, verified");
        assert backupEvents.size() == 2
                && backupEvents.get(1).equals("8637A644:VARIANT:" + VARIANT_DATA + ":JMBXNGA2WCZ000001") : backupEvents;
        assert sinkReport.toString().contains("Auto-backup saved · Downloads/DiamondController/auto-8637A644.kon") : sinkReport;

        // 19. v1.2.0 Deeper Diagnostics tests
        // 19a. DtcCatalog exact lookups, coding-related advisories, and SAE J2012 fallback
        assert DtcCatalog.isKnown("B222C") && DtcCatalog.isCodingRelated("B222C");
        assert DtcCatalog.isKnown("U1417") && DtcCatalog.isCodingRelated("U1417");
        assert DtcCatalog.isKnown("P2002") && !DtcCatalog.isCodingRelated("P2002");
        assert DtcCatalog.describe("P2002").toLowerCase(Locale.ROOT).contains("dpf");
        assert !DtcCatalog.isKnown("P0999") && DtcCatalog.describe("P0999").contains("Transmission");
        assert !DtcCatalog.isKnown("U1199") && DtcCatalog.describe("U1199").contains("CAN timeout");
        assert !DtcCatalog.isKnown("B2999") && DtcCatalog.describe("B2999").contains("Body");
        assert !DtcCatalog.isKnown("C1999") && DtcCatalog.describe("C1999").contains("Chassis");

        // 19b. Enriched KWP2000 & UDS EtacsDtc decoding
        EtacsDtc.Result codingDtcs = EtacsDtc.decodePayload("5803A22C80D41780000000", "ETACS");
        assert codingDtcs.ok && codingDtcs.entries.size() == 2 : codingDtcs.summary;
        assert codingDtcs.entries.get(0).codingRelated && codingDtcs.entries.get(1).code.equals("U1417")
                && codingDtcs.entries.get(1).codingRelated;
        assert codingDtcs.summary.contains("[coding]") && codingDtcs.summary.contains("Variant compatibility") : codingDtcs.summary;

        EtacsDtc.Result udsOk = EtacsDtc.decodeUdsPayload("5902FF521C0001C100000400000000", "ABS / ASC");
        assert udsOk.ok && udsOk.entries.size() == 2 : udsOk.summary;
        assert udsOk.entries.get(0).code.equals("C121C") && udsOk.entries.get(0).active
                && udsOk.entries.get(0).stateLabel.equals("active");
        assert udsOk.entries.get(1).code.equals("U0100") && !udsOk.entries.get(1).active
                && udsOk.entries.get(1).stateLabel.equals("pending");
        assert !EtacsDtc.decodeUdsPayload("7F1911", "ABS / ASC").ok;
        assert !EtacsDtc.decodeUdsPayload("5902FF1234", "ABS / ASC").ok;

        // 19c. StoredCodes Mode 03 / 07 / 0A decoding & graceful optional handling
        StoredCodes.Result m03 = StoredCodes.decodeMode("7E80443010401", "7E8", "03");
        assert m03.ok && m03.entries.size() == 1 && m03.entries.get(0).code.equals("P0401")
                && m03.entries.get(0).stateLabel.equals("stored")
                && m03.summary.toLowerCase(Locale.ROOT).contains("egr") : m03.summary;
        StoredCodes.Result m07 = StoredCodes.decodeMode("7E80447012002", "7E8", "07");
        assert m07.ok && m07.entries.size() == 1 && m07.entries.get(0).code.equals("P2002")
                && m07.entries.get(0).stateLabel.equals("pending") : m07.summary;
        StoredCodes.Result m0aNoData = StoredCodes.decodeMode("NO DATA", "7E8", "0A");
        assert m0aNoData.ok && m0aNoData.unsupported && m0aNoData.entries.isEmpty();
        StoredCodes.Result m0aPerm = StoredCodes.decodeMode("7E8044A010133", "7E8", "0A");
        assert m0aPerm.ok && !m0aPerm.unsupported && m0aPerm.entries.size() == 1
                && m0aPerm.entries.get(0).stateLabel.equals("permanent");

        // 19d. Mode.CODES end-to-end (0101 monitor + 03 + 07 + 0A)
        String initWithMon = INIT.replace("00180000", "80180000"); // PID 01 + 0C + 0D supported
        String codesInput = initWithMon
                + "7E806410181080000>" // 0101: MIL on, 1 stored code, compression ignition
                + "7E80443010401>"     // Mode 03: P0401
                + "7E80447012002>"     // Mode 07: P2002 pending
                + "NO DATA>"           // Mode 0A: unsupported/empty
                + "OK>";               // ATD
        ByteArrayOutputStream codesOut = new ByteArrayOutputStream();
        StringBuilder codesRep = new StringBuilder();
        VehicleCheck codesCheck = new VehicleCheck(
                new ByteArrayInputStream(codesInput.getBytes(StandardCharsets.US_ASCII)),
                codesOut, text -> { codesRep.setLength(0); codesRep.append(text); }, () -> false);
        String codesSummary = codesCheck.run(Mode.CODES);
        assert codesSummary.contains("2 trouble codes found") : codesSummary;
        assert codesCheck.lastObdDtcs().size() == 2;
        assert codesCheck.lastHealthReport() != null && codesCheck.lastHealthReport().totalDtcs == 2;
        assert codesRep.toString().contains("P0401") && codesRep.toString().contains("P2002")
                && codesRep.toString().contains("MIL on") : codesRep;

        // 19e. Mode.HEALTH_SCAN stationary gate blocks non-zero RPM / speed
        for (String bad : new String[]{PARK.replace("0C0000", "0C0001"), PARK.replace("0D00>", "0D01>")}) {
            VehicleTest blockedHealth = new VehicleTest(Mode.HEALTH_SCAN, bad + "OK>");
            assert blockedHealth.summary.contains("Zero RPM and zero speed required") : blockedHealth.summary;
            assert !blockedHealth.commands.contains("ATSH620");
        }

        // 19f. Mode.HEALTH_SCAN full read-only multi-ECU run:
        // Engine clean + ETACS (1 coding DTC U1417) + Meter fallback (6A0 silent -> 782/783 replies)
        // + ABS/ASC (7F1811 -> UDS 1902FF fallback with C121C) + 7 absent modules
        String meterId = "5A8704820001FF17013A020338313030423336312020"; // 8100B361
        String absId = "5A8704820001FF17013A020334363730413537392020";   // 4670A579
        String cfgOk = repeatOk(7); // ATSH, ATCRA, ATCFC1, ATFCSH, ATFCSD, ATFCSM1, ATST32
        StringBuilder healthIn = new StringBuilder();
        healthIn.append(PARK.replace("00180000", "80180000")); // 0100 + 010C=0 + 010D=0
        healthIn.append("7E806410100080000>");                 // 0101 MIL off
        healthIn.append("7E8024300>7E8024700>NO DATA>");       // 03 clean, 07 clean, 0A no data
        healthIn.append("OK>");                                // ATAL
        // 1. ETACS (620 -> 504): responds with 1 coding DTC U1417
        healthIn.append(cfgOk)
                .append(singleFrameFor("504", "5092")).append(">")
                .append("OK>") // ATSTFF
                .append(framesFor("504", ID)).append(">")
                .append(singleFrameFor("504", "5801D41780")).append(">")
                .append(singleFrameFor("504", "5081")).append(">");
        // 2. Combination Meter: primary 6A0->514 NO DATA, alt 782->783 responds clean
        healthIn.append(cfgOk).append("NO DATA>")
                .append(cfgOk)
                .append(singleFrameFor("783", "5092")).append(">")
                .append("OK>") // ATSTFF
                .append(framesFor("783", meterId)).append(">")
                .append(singleFrameFor("783", "5800")).append(">")
                .append(singleFrameFor("783", "5081")).append(">");
        // 3. ABS / ASC (784 -> 785): KWP 1800FF00 -> 7F1811, UDS 1902FF -> C121C active
        healthIn.append(cfgOk)
                .append(singleFrameFor("785", "5092")).append(">")
                .append("OK>") // ATSTFF
                .append(framesFor("785", absId)).append(">")
                .append(singleFrameFor("785", "7F1811")).append(">")
                .append(singleFrameFor("785", "5902FF521C0001")).append(">")
                .append(singleFrameFor("785", "5081")).append(">");
        // 4..10. Remaining 7 modules: NO DATA
        for (int m = 3; m < MultiEcuScan.MODULES.size(); m++) {
            healthIn.append(cfgOk).append("NO DATA>");
        }
        healthIn.append("OK>"); // final ATD

        ByteArrayOutputStream healthOut = new ByteArrayOutputStream();
        VehicleCheck healthCheck = new VehicleCheck(
                new ByteArrayInputStream(healthIn.toString().getBytes(StandardCharsets.US_ASCII)),
                healthOut, text -> {}, () -> false);
        String healthSummary = healthCheck.run(Mode.HEALTH_SCAN);
        String healthCmds = new String(healthOut.toByteArray(), StandardCharsets.US_ASCII);
        MultiEcuScan.Report hr = healthCheck.lastHealthReport();
        assert hr != null : healthSummary;
        assert hr.respondedCount == 4 : "Expected 4 responding ECUs, got " + hr.respondedCount + "\n" + hr.text;
        assert hr.totalDtcs == 2 : "Expected 2 total DTCs, got " + hr.totalDtcs + "\n" + hr.text;
        assert hr.hasCodingDtcs : hr.text;
        assert hr.modules.get(1).partNumber.equals("8637A644") : hr.modules.get(1).partNumber;
        assert hr.modules.get(2).partNumber.equals("8100B361") && hr.modules.get(2).txId.equals("782") : hr.modules.get(2).partNumber;
        assert hr.modules.get(3).partNumber.equals("4670A579") && hr.modules.get(3).dtcs.get(0).code.equals("C121C");
        assert healthSummary.contains("4 ECUs responded · 2 trouble codes") : healthSummary;
        assert healthCmds.contains("ATST32\r") && healthCmds.contains("1902FF\r") && healthCmds.endsWith("ATD\r");
        // Strictly read-only: zero write/clear/reboot/DTC-disable commands ever sent
        assert !healthCmds.contains("3BB0") && !healthCmds.contains("3BB2")
                && !healthCmds.contains("14FF00") && !healthCmds.contains("1101") && !healthCmds.contains("8502");

        // 19g. Snapshot & Live Extended TelemetryFrame + computed Boost (MAP - Baro) + warning flags
        // Page 0100: PIDs 05 (Coolant), 0B (MAP), 0C (RPM), 0D (Speed), 20 (next page) -> 0x08380001
        // Page 0120: PID 33 (Baro, bit 19 of page 2 -> 1<<(32-19) = 0x00002000) -> 0x00002000
        String boostInit = "ELM327 v1.5>OBDII>AUTO>11.8V>OK>OK>OK>OK>OK>OK>6>"
                + "7E806410008380001>"
                + "7E806412000002000>";
        String boostReadings = "11.8V>" // ATRV (< 12V -> warn)
                + "7E804410C0D4B>"      // RPM 850.75
                + "7E803410596>"        // Coolant 0x96 = 150 - 40 = 110 °C (>= 105 °C -> warn)
                + "7E803410D00>"        // Speed 0 km/h
                + "7E803410B78>"        // MAP 0x78 = 120 kPa
                + "7E803413365>"        // Baro 0x65 = 101 kPa -> Boost = +19 kPa (+0.19 bar)
                + "OK>";                // ATD
        List<VehicleCheck.TelemetryFrame> framesSeen = new ArrayList<>();
        StringBuilder boostReport = new StringBuilder();
        VehicleCheck boostCheck = new VehicleCheck(
                new ByteArrayInputStream((boostInit + boostReadings).getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> { boostReport.setLength(0); boostReport.append(text); }, () -> false);
        boostCheck.setTelemetryListener(framesSeen::add);
        String boostSummary = boostCheck.run(Mode.SNAPSHOT);
        assert boostSummary.contains("5 of 5") : boostSummary;
        assert boostReport.toString().contains("Boost (gauge)  +19 kPa (+0.19 bar)") : boostReport;
        VehicleCheck.TelemetryFrame tf = boostCheck.lastTelemetry();
        assert tf != null && !framesSeen.isEmpty() && tf.voltageWarn;
        boolean foundBoost = false, foundCoolantWarn = false;
        for (VehicleCheck.TelemetryItem item : tf.items) {
            if (item.label.equals("Boost (gauge)") && item.value.equals("+19 kPa (+0.19 bar)")) foundBoost = true;
            if (item.label.equals("Coolant") && item.warn) foundCoolantWarn = true;
        }
        assert foundBoost : "Boost card missing from TelemetryFrame";
        assert foundCoolantWarn : "Coolant overheat warning missing from TelemetryFrame";

        // Live Extended single sample cancelled cleanly after 1st frame
        final boolean[] stopLive = {false};
        List<VehicleCheck.TelemetryFrame> liveFrames = new ArrayList<>();
        VehicleCheck liveExt = new VehicleCheck(
                new ByteArrayInputStream((boostInit + boostReadings).getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> stopLive[0]);
        liveExt.setTelemetryListener(f -> {
            liveFrames.add(f);
            stopLive[0] = true;
        });
        String liveSummary = liveExt.run(Mode.LIVE_EXTENDED);
        assert liveSummary.equals("Live stopped.") : liveSummary;
        assert liveFrames.size() == 1 && liveFrames.get(0).live && liveFrames.get(0).extended
                && liveFrames.get(0).sampleNumber == 1;

        // 20. v1.2.0 Extended feature tests (Readiness/Freeze, CSV/Peaks, Presets, BackupLibrary)
        // 20a. ObdReadiness diesel & petrol monitor decoding
        // Diesel: MIL on + 1 DTC (0x81), B=0x0E (compression=1, fuel+comp avail, all complete),
        // C=0xE8 (Boost+EGS+DPF+EGR avail), D=0x40 (PM filter/DPF incomplete)
        ObdReadiness.MonitorStatus dieselMon = ObdReadiness.decodeMonitors("810EE840");
        assert dieselMon.milOn && dieselMon.dtcCount == 1 && dieselMon.compression;
        ObdReadiness.Report dieselRep = new ObdReadiness.Report("2026-12-28 09:00:00 +0000", "7E8", dieselMon, "", Collections.emptyList());
        assert dieselRep.readyCount == 5 && dieselRep.incompleteCount == 1 : dieselRep.text;
        assert dieselRep.text.contains("PM filter (DPF)  —  INCOMPLETE") && dieselRep.text.contains("Boost pressure  —  READY") : dieselRep.text;

        // Petrol: MIL off + 0 DTCs (0x00), B=0x07 (spark, misfire+fuel+comp avail & complete), C=0x25 (Cat+Evap+O2 avail), D=0x00
        ObdReadiness.MonitorStatus petrolMon = ObdReadiness.decodeMonitors("00072500");
        assert !petrolMon.milOn && !petrolMon.compression;
        ObdReadiness.Report petrolRep = new ObdReadiness.Report("2026-12-28 09:00:00 +0000", "7E8", petrolMon, "", Collections.emptyList());
        assert petrolRep.readyCount == 6 && petrolRep.incompleteCount == 0 && petrolRep.text.contains("Evaporative system");

        // 20b. Mode.READINESS end-to-end with Freeze Frame P0401 + frozen sensors + computed Boost
        StringBuilder readinessIn = new StringBuilder();
        readinessIn.append(initWithMon);          // 0100 advertises PID 01
        readinessIn.append("7E8064101810EE840>"); // 0101 diesel monitors (1 incomplete DPF)
        readinessIn.append("7E8054202000401>");   // 020200 freeze DTC = P0401
        // 10 FREEZE_PIDS: LOAD, COOLANT, MAP, BARO, RPM, SPEED, IAT, MAF, RAIL, EGR
        readinessIn.append("7E80442040080>");     // Load 50.2%
        readinessIn.append("7E80442050082>");     // Coolant 90 C
        readinessIn.append("7E804420B0082>");     // MAP 130 kPa
        readinessIn.append("7E80442330064>");     // Baro 100 kPa -> Boost +30 kPa (+0.30 bar)
        readinessIn.append("7E805420C001F40>");   // RPM 2000 rpm
        readinessIn.append("7E804420D0050>");     // Speed 80 km/h
        readinessIn.append("NO DATA>NO DATA>7E8054223000DAC>NO DATA>"); // IAT/MAF/EGR no data, Rail 35000 kPa
        readinessIn.append("OK>");                // ATD
        VehicleCheck rdCheck = new VehicleCheck(
                new ByteArrayInputStream(readinessIn.toString().getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String rdSummary = rdCheck.run(Mode.READINESS);
        ObdReadiness.Report rd = rdCheck.lastReadiness();
        assert rd != null && rd.freezeDtc.equals("P0401") && rd.milOn && rd.incompleteCount == 1 : rdSummary;
        assert rd.text.contains("Boost (gauge)  +30 kPa (+0.30 bar)") && rd.text.contains("2000 rpm") : rd.text;
        assert rdSummary.contains("Freeze frame: P0401") : rdSummary;

        // 20c. LiveSessionLog Min/Max peak tracking & CSV export
        LiveSessionLog liveLog = new LiveSessionLog();
        liveLog.record(new VehicleCheck.TelemetryFrame(1, "2026-12-28 09:10:00 +0000", true, true, false, Arrays.asList(
                new VehicleCheck.TelemetryItem("Engine speed", "850 rpm", "Engine", false),
                new VehicleCheck.TelemetryItem("Boost (gauge)", "-2 kPa (-0.02 bar)", "Air & Turbo", false),
                new VehicleCheck.TelemetryItem("ECU voltage", "14.100 V", "Power", false)
        )));
        liveLog.record(new VehicleCheck.TelemetryFrame(2, "2026-12-28 09:10:01 +0000", true, true, false, Arrays.asList(
                new VehicleCheck.TelemetryItem("Engine speed", "2400 rpm", "Engine", false),
                new VehicleCheck.TelemetryItem("Boost (gauge)", "+85 kPa (+0.85 bar)", "Air & Turbo", false),
                new VehicleCheck.TelemetryItem("ECU voltage", "13.850 V", "Power", false)
        )));
        assert liveLog.rowCount() == 2 && liveLog.isExtended();
        assert liveLog.peakFor("Engine speed").summary().equals("Min 850 rpm  ·  Max 2400 rpm")
                : liveLog.peakFor("Engine speed").summary();
        assert liveLog.peakFor("Boost (gauge)").summary().equals("Min -2 kPa  ·  Max +85 kPa")
                : liveLog.peakFor("Boost (gauge)").summary();
        String csv = liveLog.toCsv();
        assert csv.startsWith("Timestamp,Sample,Engine speed,Boost (gauge),ECU voltage\n")
                && csv.contains("2026-12-28 09:10:01 +0000,2,2400 rpm,+85 kPa (+0.85 bar),13.850 V") : csv;

        // 20d. EtacsPresets catalog integrity & safe apply (including skipping 0x0F Cannot select)
        for (EtacsPresets.Preset preset : EtacsPresets.ALL) {
            assert !preset.steps.isEmpty();
            for (EtacsPresets.Step s : preset.steps) {
                EtacsCatalog.Field f = EtacsCatalog.findField(preset.bank, s.fieldName);
                assert f != null : "Unknown preset field: " + s.fieldName;
                boolean validCode = false;
                for (int c : f.codes) if (c == s.targetCode) validCode = true;
                assert validCode : "Invalid code " + s.targetCode + " for " + s.fieldName;
            }
        }
        byte[] presetCus = EtacsCatalog.parseHex(DATA);
        EtacsPresets.Preset noFold = EtacsPresets.forBank(EtacsCatalog.Bank.CUSTOM).get(0);
        EtacsPresets.ApplyResult r1 = EtacsPresets.apply(noFold, presetCus);
        assert r1.changed == 1 && EtacsCatalog.findField(EtacsCatalog.Bank.CUSTOM, "Auto fold mirror").readCode(presetCus) == 0;
        EtacsPresets.ApplyResult r2 = EtacsPresets.apply(noFold, presetCus);
        assert r2.changed == 0 && r2.alreadyMatching == 1;
        // Mark Auto fold mirror as 0x0F (Cannot select) and verify preset skips it safely
        EtacsCatalog.findField(EtacsCatalog.Bank.CUSTOM, "Auto fold mirror").writeCode(presetCus, 0x0F);
        EtacsPresets.ApplyResult rSkip = EtacsPresets.apply(noFold, presetCus);
        assert rSkip.changed == 0 && rSkip.skipped.size() == 1
                && EtacsCatalog.findField(EtacsCatalog.Bank.CUSTOM, "Auto fold mirror").readCode(presetCus) == 0x0F;

        byte[] presetVar = EtacsCatalog.parseHex(VARIANT_DATA);
        EtacsPresets.ApplyResult rv = EtacsPresets.apply(EtacsPresets.forBank(EtacsCatalog.Bank.VARIANT).get(1), presetVar);
        assert rv.changed >= 2 : rv.summary();

        // 20e. BackupLibrary directory scan, VIN masking, embedded timestamp, and toCapture()
        assert BackupLibrary.maskVin("JMBXNGA2WCZ000001").equals("JMBXNGA2WCZ******");
        File tmpLib = java.nio.file.Files.createTempDirectory("dc-lib-test").toFile();
        try {
            File fKon = new File(tmpLib, "ETACS-8637A644-20261228.kon");
            File fAutoCuf = new File(tmpLib, "auto-8637A644-20261228.cuf");
            try (FileOutputStream os1 = new FileOutputStream(fKon)) { os1.write(kon); }
            try (FileOutputStream os2 = new FileOutputStream(fAutoCuf)) { os2.write(cuf); }
            fKon.setLastModified(1000L);
            fAutoCuf.setLastModified(2000L);
            List<BackupLibrary.Entry> libEntries = BackupLibrary.scanDirectories(tmpLib);
            assert libEntries.size() == 2 : libEntries.size();
            assert libEntries.get(0).autoBackup && libEntries.get(0).bank == EtacsCatalog.Bank.CUSTOM
                    && libEntries.get(0).valid && !libEntries.get(0).timestamp.isEmpty();
            assert !libEntries.get(1).autoBackup && libEntries.get(1).bank == EtacsCatalog.Bank.VARIANT
                    && libEntries.get(1).profileKey().equals("8637A644 · JMBXNGA2WCZ******") : libEntries.get(1).profileKey();
            assert libEntries.get(1).toCapture().hasVariant() && libEntries.get(0).toCapture().hasCustom();
        } finally {
            for (File f : tmpLib.listFiles()) f.delete();
            tmpLib.delete();
        }

        System.out.println("All Phase 1, Phase 2, v1.1.1 & v1.2.0 diagnostic/preset/library checks passed");
    }

    private static String singleFrameFor(String rxId, String payload) {
        return String.format(Locale.ROOT, "%s%02X%s", rxId, payload.length() / 2, payload);
    }

    private static String framesFor(String rxId, String payload) {
        if (payload.length() / 2 <= 7) return singleFrameFor(rxId, payload);
        StringBuilder s = new StringBuilder(String.format(Locale.ROOT, "%s1%03X", rxId, payload.length() / 2));
        s.append(payload, 0, 12);
        int sequence = 1;
        for (int i = 12; i < payload.length(); i += 14) {
            s.append(String.format(Locale.ROOT, "\r%s2%X", rxId, sequence++ % 16))
             .append(payload, i, Math.min(i + 14, payload.length()));
        }
        return s.toString();
    }
}
