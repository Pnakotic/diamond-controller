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

        // 8. Phase 2 Mode.WRITE_VARIANT full happy path (live 21B0 + live 21B2 -> DTC off -> 1092 -> 2701/2702 -> 3BB0 + pending -> DTC on -> 1101 -> reconnect -> read-back)
        String varEditedReply = frames("61B0" + VARIANT_EDITED + VARIANT_TRAILER) + ">";
        String varWriteInput = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply // live 21B0 (50 data + 4 trailer AABBCCDD)
                + custom // live pre-write 21B2 (#15)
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
        assert vwOk.writeOutcome != null && vwOk.writeOutcome.ok && vwOk.writeOutcome.wrote && vwOk.writeOutcome.rebooted && vwOk.writeOutcome.verified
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
                + custom // live pre-write 21B2 (#15)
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
        assert Parameter.values().length == 32;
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
                + custom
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

        // 18e. Adapter rejecting ATSH7DF during DTC suppression skips 8502FF0002 on 7DF & aborts before SecurityAccess (#18)
        String varBadDtcHeader = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply
                + custom
                + "?>OK>OK>NO DATA>" + repeatOk(8) // ATSH7DF fails (bus1 skipped), ATSH01C+ATCRA001+8502FF0002 runs, restore filter OK
                + DTC_TOGGLE_OK // finally re-enables DTC storage
                + singleFrame("5081") + ">OK>";
        VehicleTest vwBadDtc = new VehicleTest(Mode.WRITE_VARIANT, varBadDtcHeader,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwBadDtc.writeOutcome != null && !vwBadDtc.writeOutcome.ok && !vwBadDtc.writeOutcome.wrote;
        assert !vwBadDtc.commands.contains("2701\r") && vwBadDtc.commands.contains("8502FF0001\r");
        assert !vwBadDtc.commands.contains("ATSH7DF\rATCRA001\r8502FF0002\r") : "Must not send 8502FF0002 after ATSH7DF rejection!";

        // 18f. Disconnect during 2702 SecurityAccess key must NOT leak key in error summary
        String varDropOnKey = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply
                + custom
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
                + custom
                + DTC_TOGGLE_OK
                + DTC_TOGGLE_OK // finally re-enables DTC storage despite softCancel=true
                + singleFrame("5081") + ">OK>";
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
        assert scCmds.contains("8502FF0002\r") && scCmds.contains("8502FF0001\r") && scCmds.endsWith("ATD\r") : scCmds;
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

        // 18i. Pre-write BackupSink receives exact live ECU bytes on Custom & Variant writes (BOTH Variant + live Custom on Variant write #15)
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
        assert sinkReport.toString().contains("Auto-backup saved (CUSTOM) · Downloads/DiamondController/auto-8637A644.cuf") : sinkReport;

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
        assert backupEvents.size() == 3
                && backupEvents.get(1).equals("8637A644:VARIANT:" + VARIANT_DATA + ":JMBXNGA2WCZ000001")
                && backupEvents.get(2).equals("8637A644:CUSTOM:" + DATA + ":JMBXNGA2WCZ000001") : backupEvents;
        assert sinkReport.toString().contains("Auto-backup saved (VARIANT) · Downloads/DiamondController/auto-8637A644.kon") : sinkReport;
        assert sinkReport.toString().contains("Auto-backup saved (CUSTOM) · Downloads/DiamondController/auto-8637A644.cuf") : sinkReport;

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

        // =========================================================================
        // 21. v1.1.2 Astra Audit Hardening Regression Suite (#15 - #26)
        // =========================================================================

        // 19a (#15): Variant write aborts before 8502 if live pre-write 21B2 Custom read is unavailable
        String varNoPreCustom = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply
                + "NO DATA>" // live 21B2 unavailable
                + singleFrame("5081") + ">OK>";
        VehicleTest vwNoCus = new VehicleTest(Mode.WRITE_VARIANT, varNoPreCustom,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwNoCus.writeOutcome != null && !vwNoCus.writeOutcome.ok && !vwNoCus.writeOutcome.wrote : vwNoCus.summary;
        assert vwNoCus.summary.contains("live Custom coding before Variant write") : vwNoCus.summary;
        assert !vwNoCus.commands.contains("8502FF0002") && !vwNoCus.commands.contains("2701");

        // 19b (#16): Failed pre-write backup blocks both Custom and Variant writes before touching ECU
        Etacs.BackupSink failAll = (vin, part, bank, liveData) -> null;
        ByteArrayOutputStream failCusOut = new ByteArrayOutputStream();
        VehicleCheck failCusCheck = new VehicleCheck(
                new ByteArrayInputStream((SETUP_WRITE + singleFrame("5092") + ">" + ack + frames(VIN_HEX) + ">" + custom
                        + singleFrame("5081") + ">OK>").getBytes(StandardCharsets.US_ASCII)),
                failCusOut, text -> {}, () -> false,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)),
                NO_SLEEP, failAll);
        String failCusSummary = failCusCheck.run(Mode.WRITE_CUSTOM);
        String failCusCmds = new String(failCusOut.toByteArray(), StandardCharsets.US_ASCII);
        assert failCusSummary.contains("backup failed") && !failCusCmds.contains("ATCAF0") && !failCusCmds.contains("3BB2") : failCusSummary;
        assert failCusCheck.lastWriteOutcome() != null && !failCusCheck.lastWriteOutcome().ok && !failCusCheck.lastWriteOutcome().wrote;

        // Variant backup fails on Variant save -> blocked before 8502
        ByteArrayOutputStream failVarOut1 = new ByteArrayOutputStream();
        VehicleCheck failVarCheck1 = new VehicleCheck(
                new ByteArrayInputStream((SETUP_WRITE + singleFrame("5092") + ">" + ack + frames(VIN_HEX) + ">"
                        + variantReply + custom + singleFrame("5081") + ">OK>").getBytes(StandardCharsets.US_ASCII)),
                failVarOut1, text -> {}, () -> false,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)),
                NO_SLEEP, failAll);
        assert failVarCheck1.run(Mode.WRITE_VARIANT).contains("Write blocked");
        assert !new String(failVarOut1.toByteArray(), StandardCharsets.US_ASCII).contains("8502FF0002");

        // Variant backup succeeds on VARIANT but fails on companion CUSTOM -> still blocked before 8502!
        Etacs.BackupSink failCustomOnly = (vin, part, bank, liveData) ->
                bank == EtacsCatalog.Bank.VARIANT ? "ok.kon" : null;
        ByteArrayOutputStream failVarOut2 = new ByteArrayOutputStream();
        VehicleCheck failVarCheck2 = new VehicleCheck(
                new ByteArrayInputStream((SETUP_WRITE + singleFrame("5092") + ">" + ack + frames(VIN_HEX) + ">"
                        + variantReply + custom + singleFrame("5081") + ">OK>").getBytes(StandardCharsets.US_ASCII)),
                failVarOut2, text -> {}, () -> false,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)),
                NO_SLEEP, failCustomOnly);
        assert failVarCheck2.run(Mode.WRITE_VARIANT).contains("Write blocked");
        assert !new String(failVarOut2.toByteArray(), StandardCharsets.US_ASCII).contains("8502FF0002");

        // 19c (#17): Conflicting or unavailable write read-backs are NEVER marked successful or shown as target bytes
        // Custom 7BB2 ack + stale DATA read-back -> ok=false, verified=false, actual DATA kept (NOT DATA_NOT_AUTO)
        String customMismatchInput = customWriteInput.replace(
                frames("61B2" + DATA_NOT_AUTO) + ">", custom);
        VehicleTest cwMismatch = new VehicleTest(Mode.WRITE_CUSTOM, customMismatchInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)));
        assert cwMismatch.writeOutcome != null && !cwMismatch.writeOutcome.ok && !cwMismatch.writeOutcome.verified && !cwMismatch.writeOutcome.uncertain
                : cwMismatch.summary;
        assert cwMismatch.summary.contains("Verification FAILED") : cwMismatch.summary;
        assert cwMismatch.capture != null && EtacsCatalog.toHex(cwMismatch.capture.customData).equals(DATA) : "Must keep actual read-back, not staged bytes!";

        // Custom 7BB2 ack + unavailable read-back -> ok=false, uncertain=true, capture=null
        String customNoReadbackInput = customWriteInput.replace(
                frames("61B2" + DATA_NOT_AUTO) + ">", "NO DATA>");
        VehicleTest cwNoRb = new VehicleTest(Mode.WRITE_CUSTOM, customNoReadbackInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)));
        assert cwNoRb.writeOutcome != null && !cwNoRb.writeOutcome.ok && !cwNoRb.writeOutcome.verified && cwNoRb.writeOutcome.uncertain
                : cwNoRb.summary;
        assert cwNoRb.capture == null && cwNoRb.writeOutcome.updatedCapture == null : "Must not fabricate live capture on missing read-back!";

        // Variant 7BB0 ack + reboot + stale VARIANT_DATA read-back -> ok=false, verified=false, actual VARIANT_DATA kept
        String varMismatchInput = varWriteInput.replace(varEditedReply, variantReply);
        VehicleTest vwMismatch = new VehicleTest(Mode.WRITE_VARIANT, varMismatchInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwMismatch.writeOutcome != null && !vwMismatch.writeOutcome.ok && !vwMismatch.writeOutcome.verified
                : vwMismatch.summary;
        assert vwMismatch.summary.contains("Verification FAILED") : vwMismatch.summary;
        assert vwMismatch.capture != null && EtacsCatalog.toHex(vwMismatch.capture.variantData).equals(VARIANT_DATA);

        // 19d (#18): Variant write checks DTC storage re-enable, retries via cleanup channel, never sends 8502FF0001 on rejected route
        String dtcFailBus1 = "?>OK>OK>NO DATA>" + repeatOk(8);
        // Normal re-enable fails ATSH7DF -> cleanup retry succeeds -> overall write succeeds!
        String varDtcRetryOkInput = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply + custom
                + DTC_TOGGLE_OK // disable OK
                + singleFrame("5092") + ">"
                + singleFrame("670100010002") + ">"
                + singleFrame("670234") + ">"
                + repeatOk(4) + repeatOk(9)
                + singleFrame("7F3B78") + ">OK>" + singleFrame("7BB0") + ">"
                + RESTORE_FMT_OK
                + dtcFailBus1 // normal re-enable fails ATSH7DF
                + DTC_TOGGLE_OK // cleanup retry succeeds!
                + "NO DATA>NO DATA>" + singleFrame("5092") + ">"
                + varEditedReply + custom + singleFrame("5800") + ">" + singleFrame("5081") + ">OK>";
        VehicleTest vwDtcRetryOk = new VehicleTest(Mode.WRITE_VARIANT, varDtcRetryOkInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwDtcRetryOk.writeOutcome != null && vwDtcRetryOk.writeOutcome.ok && vwDtcRetryOk.writeOutcome.rebooted
                : vwDtcRetryOk.summary;
        assert vwDtcRetryOk.report.contains("Retrying DTC storage re-enable via cleanup channel") : vwDtcRetryOk.report;

        // Both normal & cleanup DTC re-enable fail -> ok=false with prominent warning!
        String varDtcUnresolvedInput = varDtcRetryOkInput.replace(
                dtcFailBus1 + DTC_TOGGLE_OK,
                dtcFailBus1 + dtcFailBus1);
        VehicleTest vwDtcUnresolved = new VehicleTest(Mode.WRITE_VARIANT, varDtcUnresolvedInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwDtcUnresolved.writeOutcome != null && !vwDtcUnresolved.writeOutcome.ok && vwDtcUnresolved.writeOutcome.verified
                : vwDtcUnresolved.summary;
        assert vwDtcUnresolved.summary.contains("WARNING: DTC storage re-enable could not be confirmed") : vwDtcUnresolved.summary;

        // 19e (#19): Live baseline drift check blocks staged edits if live ECU changed since reviewed read
        // Case 1: unrelated byte 0 drifted (00 -> FF)
        String driftedByte0 = "FF" + DATA.substring(2);
        String driftCusInput1 = SETUP_WRITE + singleFrame("5092") + ">" + ack + frames(VIN_HEX) + ">"
                + frames("61B2" + driftedByte0) + ">" + singleFrame("5081") + ">OK>";
        VehicleTest cwDrift1 = new VehicleTest(Mode.WRITE_CUSTOM, driftCusInput1,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO),
                        EtacsCatalog.parseHex(DATA), false));
        assert cwDrift1.writeOutcome != null && !cwDrift1.writeOutcome.ok && !cwDrift1.writeOutcome.wrote;
        assert cwDrift1.summary.contains("changed since your last read") : cwDrift1.summary;
        assert !cwDrift1.commands.contains("ATCAF0") && !cwDrift1.commands.contains("3BB2");
        assert cwDrift1.capture != null && EtacsCatalog.toHex(cwDrift1.capture.customData).equals(driftedByte0);

        // Case 2: unrelated low nibble in edited byte 3 drifted (30 -> 31)
        String driftedNibble = DATA.substring(0, 6) + "31" + DATA.substring(8);
        String driftCusInput2 = SETUP_WRITE + singleFrame("5092") + ">" + ack + frames(VIN_HEX) + ">"
                + frames("61B2" + driftedNibble) + ">" + singleFrame("5081") + ">OK>";
        VehicleTest cwDrift2 = new VehicleTest(Mode.WRITE_CUSTOM, driftCusInput2,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO),
                        EtacsCatalog.parseHex(DATA), false));
        assert cwDrift2.writeOutcome != null && !cwDrift2.writeOutcome.ok && !cwDrift2.writeOutcome.wrote;
        assert !cwDrift2.commands.contains("3BB2");

        // Case 3: Variant baseline drift aborts before reading Custom / disabling DTCs
        String driftedVar = "8619" + VARIANT_DATA.substring(4);
        String driftVarInput = SETUP_WRITE + singleFrame("5092") + ">" + ack + frames(VIN_HEX) + ">"
                + frames("61B0" + driftedVar + VARIANT_TRAILER) + ">" + singleFrame("5081") + ">OK>";
        VehicleTest vwDrift = new VehicleTest(Mode.WRITE_VARIANT, driftVarInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED),
                        EtacsCatalog.parseHex(VARIANT_DATA), false));
        assert vwDrift.writeOutcome != null && !vwDrift.writeOutcome.ok && !vwDrift.writeOutcome.wrote;
        assert !vwDrift.commands.contains("21B2") && !vwDrift.commands.contains("8502FF0002");
        assert vwDrift.capture != null && EtacsCatalog.toHex(vwDrift.capture.variantData).equals(driftedVar);

        // 19f (#20): Damaged coding files are inspection-only; valid offline files cannot direct-write without live baseline
        byte[] badCrcCuf = Arrays.copyOf(cuf, cuf.length);
        badCrcCuf[1227] = (badCrcCuf[1227] == '0') ? (byte) '1' : (byte) '0';
        Etacs.Capture badCrcCap = CustomComparison.loadSavedFile(badCrcCuf, "damaged.cuf");
        assert !badCrcCap.integrityValid && !badCrcCap.fromLive && badCrcCap.sourceLabel.contains("inspection only");

        byte[] diffCopiesCuf = Arrays.copyOf(cuf, cuf.length);
        diffCopiesCuf[715] = (diffCopiesCuf[715] == '0') ? (byte) '1' : (byte) '0';
        Etacs.Capture diffCopiesCap = CustomComparison.loadSavedFile(diffCopiesCuf, "diffcopy.cuf");
        assert !diffCopiesCap.integrityValid && !diffCopiesCap.fromLive && diffCopiesCap.sourceLabel.contains("inspection only");

        EditorState edGate = new EditorState();
        edGate.loadCapture(badCrcCap, false, true);
        assert edGate.isDamagedCapture() && !edGate.canEditOffline() && !edGate.canExportCoding()
                && !edGate.canDirectWrite(EtacsCatalog.Bank.CUSTOM);
        Etacs.Capture validOfflineCuf = CustomComparison.loadSavedFile(cuf, "valid.cuf");
        assert validOfflineCuf.integrityValid && !validOfflineCuf.fromLive;
        edGate.loadCapture(validOfflineCuf, false, true);
        assert edGate.canEditOffline() && edGate.canExportCoding() && !edGate.canDirectWrite(EtacsCatalog.Bank.CUSTOM);

        // 19g (#21): Missing/unknown part blocked everywhere; non-8637A644 text reports preserve true part (never default to 8637A644)
        VehicleTest emptyPartCus = new VehicleTest(Mode.WRITE_CUSTOM, PARK + "OK>",
                new VehicleCheck.WriteRequest("", EtacsCatalog.parseHex(DATA_NOT_AUTO)));
        assert emptyPartCus.writeOutcome != null && !emptyPartCus.writeOutcome.ok && !emptyPartCus.commands.contains("ATSH620");
        VehicleTest emptyPartVar = new VehicleTest(Mode.WRITE_VARIANT, PARK + "OK>",
                new VehicleCheck.WriteRequest("", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert emptyPartVar.writeOutcome != null && !emptyPartVar.writeOutcome.ok && !emptyPartVar.commands.contains("ATSH620");

        String text645 = "Loaded Variant (.kon) · CRC OK\nFile · ETACS-8637A645.kon\nETACS part · 8637A645\n\nCustom data · 25 bytes (CRC 1234)\n" + DATA;
        Etacs.Capture parsed645 = CustomComparison.loadSavedFile(text645.getBytes(StandardCharsets.UTF_8), "summary.txt");
        assert "8637A645".equals(parsed645.part) && !parsed645.fromLive : parsed645.part;

        String textNoPart = "Loaded file\nCustom data · 25 bytes\n" + DATA;
        Etacs.Capture parsedNoPart = CustomComparison.loadSavedFile(textNoPart.getBytes(StandardCharsets.UTF_8), "nopart.txt");
        assert parsedNoPart.part.isEmpty() && !parsedNoPart.hasKnownSupportedPart() : "Must never default missing part to 8637A644!";

        String textConflict = "ETACS part · 8637A644\nSoftware part · 8637A645-A\nCustom data · 25 bytes\n" + DATA;
        assert CustomComparison.loadSavedFile(textConflict.getBytes(StandardCharsets.UTF_8), "conflict.txt").part.isEmpty();

        byte[] noPartCuf = CodingFile.encode("JMBXNGA2WCZ000001", "", EtacsCatalog.parseHex(DATA));
        CodingFile.Record noPartRec = CodingFile.decode(noPartCuf);
        assert noPartRec.crcValid && noPartRec.copiesMatch && noPartRec.part.isEmpty();
        assert !EditorState.canRestoreRecord(noPartRec) : "Restore must reject coding files with empty part!";

        // 19h (#22): Explicit 11 01 rejection (7F1122) or failed reconnect never reports rebooted or fabricates Variant bytes
        String varResetRejectedInput = varWriteInput.replace(
                "NO DATA>NO DATA>" + singleFrame("5092") + ">",
                singleFrame("7F1122") + ">"); // 1101 rejected -> skips 1092 polling, reads 21B0/21B2 directly
        VehicleTest vwResetRej = new VehicleTest(Mode.WRITE_VARIANT, varResetRejectedInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwResetRej.writeOutcome != null && !vwResetRej.writeOutcome.ok && !vwResetRej.writeOutcome.rebooted && vwResetRej.writeOutcome.verified
                : vwResetRej.summary;
        assert vwResetRej.summary.contains("rejected reboot") && vwResetRej.summary.contains("0x22") : vwResetRej.summary;

        String varNoReconnectInput = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply + custom
                + DTC_TOGGLE_OK
                + singleFrame("5092") + ">"
                + singleFrame("670100010002") + ">"
                + singleFrame("670234") + ">"
                + repeatOk(4) + repeatOk(9)
                + singleFrame("7F3B78") + ">OK>" + singleFrame("7BB0") + ">"
                + RESTORE_FMT_OK
                + DTC_TOGGLE_OK
                + "NO DATA>" // 1101
                + "NO DATA>NO DATA>NO DATA>NO DATA>NO DATA>NO DATA>" // all 6 reconnect polls fail
                + "OK>";
        VehicleTest vwNoReconn = new VehicleTest(Mode.WRITE_VARIANT, varNoReconnectInput,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwNoReconn.writeOutcome != null && !vwNoReconn.writeOutcome.ok && !vwNoReconn.writeOutcome.rebooted
                && vwNoReconn.writeOutcome.uncertain && vwNoReconn.capture == null : vwNoReconn.summary;
        assert vwNoReconn.summary.contains("did not reconnect") : vwNoReconn.summary;

        // 19i (#23): Rejected ATCAF1 or ATR1 in restoreFormatting() aborts without unsegmented Custom retry
        String customBadCaf1 = customFallbackInput.replace(
                RESTORE_FMT_OK + singleFrame("7BB2") + ">",
                "OK>OK>?>OK>OK>"); // ATAT1 OK, ATSTFF OK, ATCAF1 -> ?, ATR1 OK, ATAL OK
        VehicleTest cwBadCaf1 = new VehicleTest(Mode.WRITE_CUSTOM, customBadCaf1,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)));
        assert cwBadCaf1.writeOutcome != null && !cwBadCaf1.writeOutcome.ok && cwBadCaf1.writeOutcome.uncertain && cwBadCaf1.capture == null
                : cwBadCaf1.summary;
        assert !cwBadCaf1.commands.contains("3BB2" + DATA_NOT_AUTO + "\r") : "Must NOT send unsegmented fallback after ATCAF1 failure!";

        String customBadAtr1 = customFallbackInput.replace(
                RESTORE_FMT_OK + singleFrame("7BB2") + ">",
                "OK>OK>OK>?>OK>"); // ATR1 -> ?
        VehicleTest cwBadAtr1 = new VehicleTest(Mode.WRITE_CUSTOM, customBadAtr1,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)));
        assert cwBadAtr1.writeOutcome != null && !cwBadAtr1.writeOutcome.ok && cwBadAtr1.writeOutcome.uncertain && cwBadAtr1.capture == null
                : cwBadAtr1.summary;
        assert !cwBadAtr1.commands.contains("3BB2" + DATA_NOT_AUTO + "\r") : "Must NOT send unsegmented fallback after ATR1 failure!";

        // 19j (#24): WriteSessionHost survives Activity detach() mid-Variant-write without closing socket or racing DTC cleanup
        WriteSessionHost host = new WriteSessionHost();
        final java.util.concurrent.CountDownLatch inFlight = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch allowResume = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch workerDone = new java.util.concurrent.CountDownLatch(1);
        final boolean[] closedEarly = {false};
        final ByteArrayOutputStream bgCmds = new ByteArrayOutputStream();
        final WriteSessionHost.Transport bgTransport = new WriteSessionHost.Transport() {
            private final ByteArrayInputStream in = new ByteArrayInputStream(varWriteInput.getBytes(StandardCharsets.US_ASCII));
            private final OutputStream out = new FilterOutputStream(bgCmds) {
                private final StringBuilder seen = new StringBuilder();
                @Override public void write(byte[] b, int off, int len) throws IOException {
                    out.write(b, off, len);
                    seen.append(new String(b, off, len, StandardCharsets.US_ASCII));
                    if (seen.toString().contains("10383BB0") && inFlight.getCount() > 0) {
                        inFlight.countDown();
                        try { allowResume.await(5, java.util.concurrent.TimeUnit.SECONDS); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }
                }
            };
            @Override public void connect() {}
            @Override public InputStream input() { return in; }
            @Override public OutputStream output() { return out; }
            @Override public void settle(InputStream s) {}
            @Override public void close() {
                if (allowResume.getCount() > 0) closedEarly[0] = true;
                workerDone.countDown();
            }
        };
        WriteSessionHost.Listener ui1 = new WriteSessionHost.Listener() {
            @Override public void onStatus(String text) {}
            @Override public void onProgress(String summary) {}
            @Override public void onCompleted(WriteSessionHost.Completion c) {
                throw new AssertionError("Detached listener must not receive completion!");
            }
        };
        assert host.start(Mode.WRITE_VARIANT, "2026-12-28 10:00:00 +0000", bgTransport,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)),
                NO_SLEEP, sink, 10000L, ui1);
        assert inFlight.await(5, java.util.concurrent.TimeUnit.SECONDS) : "Write never reached segmented TX";
        // Simulate Activity onStop(): detach UI while write is mid-frame!
        host.detach(ui1);
        assert !closedEarly[0] && host.isRunning() : "detach() must NOT close transport or cancel active write!";
        // Overlapping write start while running must be rejected
        assert !host.start(Mode.WRITE_CUSTOM, "now", bgTransport,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)),
                NO_SLEEP, null, 10000L, ui1);
        // Release transport to finish write + DTC re-enable + reboot while backgrounded
        allowResume.countDown();
        assert workerDone.await(5, java.util.concurrent.TimeUnit.SECONDS) : "Background write did not finish";
        // Wait briefly for finishJob to store pendingCompletion
        long deadline = System.currentTimeMillis() + 2000L;
        while (host.isRunning() && System.currentTimeMillis() < deadline) Thread.sleep(10L);
        assert !host.isRunning() && !closedEarly[0];
        // Simulate Activity onResume(): reattach and receive buffered completion!
        WriteSessionHost.Snapshot resumedSnap = host.attach(new WriteSessionHost.Listener() {
            @Override public void onStatus(String text) {}
            @Override public void onProgress(String summary) {}
            @Override public void onCompleted(WriteSessionHost.Completion c) {}
        });
        assert resumedSnap != null && !resumedSnap.running && resumedSnap.pendingCompletion != null;
        assert resumedSnap.pendingCompletion.outcome != null
                && resumedSnap.pendingCompletion.outcome.ok
                && resumedSnap.pendingCompletion.outcome.rebooted
                && resumedSnap.pendingCompletion.outcome.verified : resumedSnap.pendingCompletion.message;
        assert new String(bgCmds.toByteArray(), StandardCharsets.US_ASCII).contains("8502FF0001\r");

        // 19k (#25): Custom write NEVER relabels offline or different-vehicle Variant bytes as live
        byte[] varBytesArr = EtacsCatalog.parseHex(VARIANT_DATA);
        byte[] trBytesArr = EtacsCatalog.parseHex(VARIANT_TRAILER);
        byte[] cusBytesArr = EtacsCatalog.parseHex(DATA);
        byte[] cusEditedArr = EtacsCatalog.parseHex(DATA_NOT_AUTO);
        byte[] varEditedArr = EtacsCatalog.parseHex(VARIANT_EDITED);

        Etacs.Capture offline645Var = new Etacs.Capture("8637A645", "", -1, "VIN_OTHER",
                varBytesArr, null, null, null, "Loaded Variant (.kon)", true, false);
        Etacs.Capture live644Cus = new Etacs.Capture("8637A644", "8637A644-B", 19, "JMBXNGA2WCZ000001",
                null, null, cusEditedArr, null, "Live Custom (verified write)", true, true);
        Etacs.WriteOutcome okCusOut = new Etacs.WriteOutcome(true, true, false, true, false, "OK", live644Cus);

        EditorState ed25a = new EditorState();
        ed25a.loadCapture(offline645Var, false, true);
        ed25a.exportedKon = true;
        EditorState.ApplyResult r25a = ed25a.applySessionResult(Mode.WRITE_CUSTOM, live644Cus, okCusOut, true);
        assert r25a.droppedUnrelatedVariant && !ed25a.activeCapture.hasVariant() && !ed25a.exportedKon;

        // Same part, different VIN -> still drops unrelated Variant & resets backup flags
        Etacs.Capture live644VinB = new Etacs.Capture("8637A644", "8637A644-B", 19, "JMBXNGA2WCZ999999",
                varBytesArr, trBytesArr, cusBytesArr, null, "Live ETACS", true, true);
        EditorState ed25b = new EditorState();
        ed25b.loadCapture(live644VinB, true, true);
        ed25b.exportedKon = true;
        ed25b.exportedCuf = true;
        EditorState.ApplyResult r25b = ed25b.applySessionResult(Mode.WRITE_CUSTOM, live644Cus, okCusOut, true);
        assert r25b.droppedUnrelatedVariant && !ed25b.activeCapture.hasVariant() && !ed25b.exportedKon && !ed25b.exportedCuf;

        // Same part + same VIN, but previous Variant was OFFLINE -> still must NOT relabel as live!
        Etacs.Capture offline644SameVin = new Etacs.Capture("8637A644", "", -1, "JMBXNGA2WCZ000001",
                varBytesArr, null, null, null, "Offline", true, false);
        EditorState ed25c = new EditorState();
        ed25c.loadCapture(offline644SameVin, false, true);
        EditorState.ApplyResult r25c = ed25c.applySessionResult(Mode.WRITE_CUSTOM, live644Cus, okCusOut, true);
        assert r25c.droppedUnrelatedVariant && !ed25c.activeCapture.hasVariant();

        // 19l (#26): Completing a write preserves staged edits in the other bank (or surfaces unapplied edits explicitly)
        Etacs.Capture liveBoth = new Etacs.Capture("8637A644", "8637A644-B", 19, "JMBXNGA2WCZ000001",
                varBytesArr, trBytesArr, cusBytesArr, null, "Live ETACS", true, true);
        EditorState ed26a = new EditorState();
        ed26a.loadCapture(liveBoth, true, true);
        ed26a.exportedKon = true;
        ed26a.exportedCuf = true;
        ed26a.stagedCustom = Arrays.copyOf(cusEditedArr, cusEditedArr.length);
        ed26a.stagedVariant = Arrays.copyOf(varEditedArr, varEditedArr.length);
        // Write Custom -> preserves live Variant baseline, backup flags, AND pending stagedVariant edits!
        EditorState.ApplyResult r26a = ed26a.applySessionResult(Mode.WRITE_CUSTOM, live644Cus, okCusOut, true);
        assert r26a.preservedOtherBankEdits && ed26a.activeCapture.hasVariant()
                && ed26a.hasVariantEdits() && !ed26a.hasCustomEdits() && ed26a.exportedKon && ed26a.exportedCuf;

        // Write Variant when post-reboot Custom is unchanged -> preserves pending stagedCustom edits!
        EditorState ed26b = new EditorState();
        ed26b.loadCapture(liveBoth, true, true);
        ed26b.stagedCustom = Arrays.copyOf(cusEditedArr, cusEditedArr.length);
        ed26b.stagedVariant = Arrays.copyOf(varEditedArr, varEditedArr.length);
        Etacs.Capture postVarSameCus = new Etacs.Capture("8637A644", "8637A644-B", 19, "JMBXNGA2WCZ000001",
                varEditedArr, trBytesArr, cusBytesArr, null, "Live ETACS (post-Variant reboot)", true, true);
        Etacs.WriteOutcome okVarOut = new Etacs.WriteOutcome(true, true, true, true, false, "OK", postVarSameCus);
        EditorState.ApplyResult r26b = ed26b.applySessionResult(Mode.WRITE_VARIANT, postVarSameCus, okVarOut, true);
        assert r26b.preservedOtherBankEdits && ed26b.hasCustomEdits() && !ed26b.hasVariantEdits();

        // Write Variant when post-reboot Custom was reset by ETACS -> surfaces unapplied Custom edits explicitly (never silently discarded)
        EditorState ed26c = new EditorState();
        ed26c.loadCapture(liveBoth, true, true);
        ed26c.stagedCustom = Arrays.copyOf(cusEditedArr, cusEditedArr.length);
        ed26c.stagedVariant = Arrays.copyOf(varEditedArr, varEditedArr.length);
        byte[] resetCustom = new byte[cusBytesArr.length];
        Etacs.Capture postVarResetCus = new Etacs.Capture("8637A644", "8637A644-B", 19, "JMBXNGA2WCZ000001",
                varEditedArr, trBytesArr, resetCustom, null, "Live ETACS (post-Variant reboot)", true, true);
        EditorState.ApplyResult r26c = ed26c.applySessionResult(Mode.WRITE_VARIANT, postVarResetCus, okVarOut, true);
        assert r26c.hasUnappliedCustomEdits() && Arrays.equals(r26c.unappliedCustomStaged, cusEditedArr)
                && Arrays.equals(r26c.unappliedCustomBaseline, cusBytesArr);

        // Uncertain write outcome invalidates baseline in EditorState (#17, #22)
        EditorState edUncertain = new EditorState();
        edUncertain.loadCapture(liveBoth, true, true);
        EditorState.ApplyResult rUnc = edUncertain.applySessionResult(Mode.WRITE_CUSTOM, null, cwNoRb.writeOutcome, true);
        assert rUnc.invalidatedBaseline && edUncertain.activeCapture == null && !edUncertain.liveSessionCapture;

        // =========================================================================
        // 22. v1.2.0 Astra Audit Hardening Regression Suite (#28 - #38)
        // =========================================================================

        // 22a (#28): BackupLibrary.sortNewestFirst works on empty and populated lists without List.sort (API 24+)
        List<BackupLibrary.Entry> emptyLib = new ArrayList<>();
        BackupLibrary.sortNewestFirst(emptyLib);
        assert emptyLib.isEmpty();

        // 22b (#29): Adapter setup failures (? on ATSH) are marked SETUP_ERROR (unscanned), NEVER responding ECUs
        StringBuilder setupFailIn = new StringBuilder();
        setupFailIn.append(PARK.replace("00180000", "80180000"));
        setupFailIn.append("7E806410100080000>");             // 0101 MIL off
        setupFailIn.append("7E8024300>7E8024700>7E8024A00>");  // Engine clean across 03/07/0A
        setupFailIn.append("OK>");                             // ATAL
        for (int m = 0; m < MultiEcuScan.MODULES.size(); m++) {
            setupFailIn.append("?>");                          // ATSH rejected on every module
        }
        setupFailIn.append("OK>");                             // final ATD
        VehicleCheck setupFailCheck = new VehicleCheck(
                new ByteArrayInputStream(setupFailIn.toString().getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String setupFailSummary = setupFailCheck.run(Mode.HEALTH_SCAN);
        MultiEcuScan.Report sfHr = setupFailCheck.lastHealthReport();
        assert sfHr != null && sfHr.respondedCount == 1 && sfHr.unscannedCount == MultiEcuScan.MODULES.size()
                && sfHr.incomplete && sfHr.totalDtcs == 0 : sfHr == null ? setupFailSummary : sfHr.text;
        assert !setupFailSummary.contains("11 ECUs responded") && !setupFailSummary.contains("Read-only scan complete")
                && setupFailSummary.contains("1 ECU responded") && setupFailSummary.contains("10 unscanned")
                : setupFailSummary;
        assert sfHr.text.contains("Unscanned modules (adapter setup failed)") : sfHr.text;

        // 22c (#30): Unavailable readiness (no PID 01) and unavailable/declined Mode 02 freeze-frame are reported honestly
        // Case 1: PID 01 unsupported + Mode 02 NO DATA
        VehicleCheck rdUnavailCheck = new VehicleCheck(
                new ByteArrayInputStream((INIT + "NO DATA>OK>").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String rdUnavailSum = rdUnavailCheck.run(Mode.READINESS);
        ObdReadiness.Report rdUnavail = rdUnavailCheck.lastReadiness();
        assert rdUnavail != null && !rdUnavail.statusAvailable
                && rdUnavail.freezeState == ObdReadiness.FreezeFrameState.UNAVAILABLE : rdUnavailSum;
        assert !rdUnavail.text.contains("Spark ignition") && !rdUnavail.text.contains("MIL off")
                && !rdUnavail.text.contains("Confirmed emissions DTCs: 0")
                && !rdUnavail.text.contains("No freeze frame stored") : rdUnavail.text;
        assert rdUnavail.headline().contains("unavailable") && !rdUnavailSum.contains("0 incomplete")
                && !rdUnavailSum.contains("No freeze frame stored") : rdUnavailSum;

        // Case 2: Valid 0101 + Mode 02 negative response 7F 02 11
        VehicleCheck rdDeclCheck = new VehicleCheck(
                new ByteArrayInputStream((initWithMon + "7E806410100072500>7E8037F0211>OK>").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String rdDeclSum = rdDeclCheck.run(Mode.READINESS);
        ObdReadiness.Report rdDecl = rdDeclCheck.lastReadiness();
        assert rdDecl != null && rdDecl.statusAvailable
                && rdDecl.freezeState == ObdReadiness.FreezeFrameState.DECLINED : rdDeclSum;
        assert rdDecl.text.contains("7F0211") && !rdDecl.text.contains("No freeze frame stored") : rdDecl.text;

        // Case 3: Valid 0101 + confirmed 0000 freeze frame DTC -> explicitly confirmed NONE_STORED
        VehicleCheck rdNoneCheck = new VehicleCheck(
                new ByteArrayInputStream((initWithMon + "7E806410100072500>7E8054202000000>OK>").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        rdNoneCheck.run(Mode.READINESS);
        ObdReadiness.Report rdNone = rdNoneCheck.lastReadiness();
        assert rdNone != null && rdNone.freezeState == ObdReadiness.FreezeFrameState.NONE_STORED
                && rdNone.text.contains("No freeze frame stored (confirmed 0000)") : rdNone.text;

        // 22d (#31): Malformed Mode 07 or Mode 0A replies fail honestly instead of producing OK / "No codes"
        VehicleCheck bad07Check = new VehicleCheck(
                new ByteArrayInputStream((INIT + "7E8024300>7E8024701>NO DATA>OK>").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String bad07Sum = bad07Check.run(Mode.CODES);
        assert bad07Check.lastHealthReport() != null
                && bad07Check.lastHealthReport().modules.get(0).status == MultiEcuScan.Status.ERROR
                && bad07Check.lastHealthReport().incomplete : bad07Sum;
        assert !bad07Sum.contains("No trouble codes reported") && bad07Sum.contains("Mode 07") : bad07Sum;

        VehicleCheck bad0ACheck = new VehicleCheck(
                new ByteArrayInputStream((INIT + "7E8024300>7E8024700>7E8024A01>OK>").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String bad0ASum = bad0ACheck.run(Mode.CODES);
        assert bad0ACheck.lastHealthReport() != null
                && bad0ACheck.lastHealthReport().modules.get(0).status == MultiEcuScan.Status.ERROR
                && bad0ASum.contains("Mode 0A") && !bad0ASum.contains("No trouble codes reported") : bad0ASum;

        // Valid stored fault P0401 + malformed pending 07 preserves P0401 AND surfaces Mode 07 partial-coverage failure
        VehicleCheck partial07Check = new VehicleCheck(
                new ByteArrayInputStream((INIT + "7E80443010401>7E8024701>NO DATA>OK>").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String partial07Sum = partial07Check.run(Mode.CODES);
        assert partial07Check.lastHealthReport() != null
                && partial07Check.lastHealthReport().modules.get(0).status == MultiEcuScan.Status.FAULT
                && partial07Check.lastHealthReport().totalDtcs == 1
                && partial07Sum.contains("Mode 07") : partial07Sum;

        // Health scan with malformed Mode 07 marks Engine ERROR + incomplete (never "No stored, pending, or permanent codes")
        StringBuilder badHealth07 = new StringBuilder();
        badHealth07.append(PARK.replace("00180000", "80180000"))
                .append("7E806410100080000>")
                .append("7E8024300>7E8024701>NO DATA>")
                .append("OK>");
        for (int m = 0; m < MultiEcuScan.MODULES.size(); m++) {
            badHealth07.append(cfgOk).append("NO DATA>");
            if (MultiEcuScan.MODULES.get(m).altTxId != null) badHealth07.append(cfgOk).append("NO DATA>");
        }
        badHealth07.append("OK>");
        VehicleCheck badH07Check = new VehicleCheck(
                new ByteArrayInputStream(badHealth07.toString().getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        badH07Check.run(Mode.HEALTH_SCAN);
        MultiEcuScan.Report badH07Rep = badH07Check.lastHealthReport();
        assert badH07Rep != null && badH07Rep.modules.get(0).status == MultiEcuScan.Status.ERROR
                && badH07Rep.incomplete
                && !badH07Rep.text.contains("No stored, pending, or permanent codes") : badH07Rep.text;

        // 22e (#32): Large valid multi-frame UDS 1902FF (48 records = 559+ chars) and Mode 07/0A succeed; mid-scan failure preserves partial report
        StringBuilder uds48Payload = new StringBuilder("5902FF");
        for (int i = 0; i < 48; i++) {
            uds48Payload.append(String.format(Locale.ROOT, "52%02X1101", i + 1));
        }
        String uds48Wire = framesFor("785", uds48Payload.toString()) + ">";
        assert uds48Wire.length() > 512 : "Test payload should exceed legacy 512-char limit: " + uds48Wire.length();
        String uds48Raw = Probe.readReply(new ByteArrayInputStream(uds48Wire.getBytes(StandardCharsets.US_ASCII)), "1902FF");
        String uds48Asm = IsoTp.assemble(uds48Raw, "785", "1902FF");
        EtacsDtc.Result uds48Res = EtacsDtc.decodeUdsPayload(uds48Asm, "ABS / ASC");
        assert uds48Res.ok && uds48Res.entries.size() == 48 : uds48Res.summary + " size=" + uds48Res.entries.size();

        // Mode 07 and 0A multi-frame > 512 chars succeed with elevated reply budget
        StringBuilder bigObd07 = new StringBuilder("4760");
        for (int i = 0; i < 96; i++) bigObd07.append(String.format(Locale.ROOT, "01%02X", i));
        String big07Wire = framesFor("7E8", bigObd07.toString()) + ">";
        assert big07Wire.length() > 512;
        assert Probe.readReply(new ByteArrayInputStream(big07Wire.getBytes(StandardCharsets.US_ASCII)), "07").contains("7E81");
        assert Probe.readReply(new ByteArrayInputStream(big07Wire.replace("4760", "4A60").getBytes(StandardCharsets.US_ASCII)), "0A").contains("7E81");

        // Short command > 512 chars still fails closed, and > 16384 chars on 1902FF fails closed
        char[] overShort = new char[600];
        Arrays.fill(overShort, 'A');
        boolean shortThrew = false;
        try {
            Probe.readReply(new ByteArrayInputStream((new String(overShort) + ">").getBytes(StandardCharsets.US_ASCII)), "010C");
        } catch (IOException e) { shortThrew = true; }
        assert shortThrew : "Short command >512 chars must throw IOException/InvalidFrame";

        char[] overLong = new char[17000];
        Arrays.fill(overLong, 'A');
        boolean longThrew = false;
        try {
            Probe.readReply(new ByteArrayInputStream((new String(overLong) + ">").getBytes(StandardCharsets.US_ASCII)), "1902FF");
        } catch (IOException e) { longThrew = true; }
        assert longThrew : "Long command >16384 chars must throw IOException/InvalidFrame";

        // Mid-scan transport drop after ETACS + Meter preserves completed partial health report
        StringBuilder midDropIn = new StringBuilder();
        midDropIn.append(PARK.replace("00180000", "80180000"))
                .append("7E806410100080000>")
                .append("7E8024300>7E8024700>NO DATA>")
                .append("OK>")
                .append(cfgOk).append(singleFrameFor("504", "5092")).append(">OK>")
                .append(framesFor("504", ID)).append(">")
                .append(singleFrameFor("504", "5801D41780")).append(">")
                .append(singleFrameFor("504", "5081")).append(">")
                .append(cfgOk).append("NO DATA>")
                .append(cfgOk).append(singleFrameFor("783", "5092")).append(">OK>")
                .append(framesFor("783", meterId)).append(">")
                .append(singleFrameFor("783", "5800")).append(">")
                .append(singleFrameFor("783", "5081")).append(">")
                .append("OK>OK>"); // stream cuts off mid-config on ABS/ASC (EOF)
        VehicleCheck midDropCheck = new VehicleCheck(
                new ByteArrayInputStream(midDropIn.toString().getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String midDropSum = midDropCheck.run(Mode.HEALTH_SCAN);
        MultiEcuScan.Report partialHr = midDropCheck.lastHealthReport();
        assert partialHr != null && partialHr.interrupted && partialHr.incomplete
                && partialHr.respondedCount == 3 && partialHr.totalDtcs == 1 : midDropSum;
        assert midDropSum.contains("incomplete") && partialHr.text.contains("U1417") && partialHr.text.contains("8100B361")
                : partialHr.text;

        // 22f (#33): EtacsDtc.decodeUdsPayload retains the 3rd byte (FTB) and distinguishes 521C11 vs 521C12
        EtacsDtc.Result ftbRes = EtacsDtc.decodeUdsPayload("5902FF521C1101521C1201", "ABS / ASC");
        assert ftbRes.ok && ftbRes.entries.size() == 2 : ftbRes.summary;
        EtacsDtc.Entry e11 = ftbRes.entries.get(0);
        EtacsDtc.Entry e12 = ftbRes.entries.get(1);
        assert e11.rawCodeHex.equals("521C11") && e11.failureTypeByte == 0x11 && e11.displayCode().equals("C121C-11")
                && e11.fullDescription().toLowerCase(Locale.ROOT).contains("short to ground") : e11.formatLine();
        assert e12.rawCodeHex.equals("521C12") && e12.failureTypeByte == 0x12 && e12.displayCode().equals("C121C-12")
                && e12.fullDescription().toLowerCase(Locale.ROOT).contains("short to battery") : e12.formatLine();
        assert !e11.formatLine().equals(e12.formatLine());

        // 22g (#34): UDS session (1003 -> 5003) queries 22F187 directly for part number; KWP falls back to 22F187 when 1A87 returns NO DATA
        List<String> uds34Cmds = new ArrayList<>();
        final String[] uds34Tx = {""};
        Etacs.Exchange uds34Ex = cmd -> {
            if (cmd.startsWith("ATSH")) { uds34Tx[0] = cmd.substring(4); return "OK"; }
            if (cmd.startsWith("AT")) return "OK";
            if (!"784".equals(uds34Tx[0])) return "NO DATA";
            uds34Cmds.add(cmd);
            if (cmd.equals("1092")) return singleFrameFor("785", "7F1012");
            if (cmd.equals("1003")) return singleFrameFor("785", "5003");
            if (cmd.equals("22F187")) return framesFor("785", "62F1873436373041353739"); // "4670A579"
            if (cmd.equals("1902FF")) return singleFrameFor("785", "5902FF");
            if (cmd.equals("1001")) return singleFrameFor("785", "5001");
            return "NO DATA";
        };
        MultiEcuScan uds34Scan = new MultiEcuScan(uds34Ex, uds34Ex, text -> {});
        MultiEcuScan.ModuleResult uds34Mod = uds34Scan.run(
                new MultiEcuScan.ModuleResult("Engine", "7DF", "7E8", MultiEcuScan.Status.OK, "", "OK", Collections.emptyList()),
                "2026-12-28 10:00:00 +0000").modules.get(3); // ABS / ASC (784 -> 785)
        assert uds34Mod.status == MultiEcuScan.Status.OK && uds34Mod.partNumber.equals("4670A579") : uds34Mod.partNumber + " " + uds34Mod.detail;
        assert uds34Cmds.contains("22F187") : uds34Cmds;
        int idx1003 = uds34Cmds.indexOf("1003");
        int idx22f187 = uds34Cmds.indexOf("22F187");
        assert idx1003 >= 0 && idx22f187 > idx1003 && !uds34Cmds.subList(idx1003, idx22f187).contains("1A87")
                : "UDS session should query 22F187 directly before 1A87: " + uds34Cmds;

        // KWP module where 1A87 returns NO DATA falls back to 22F187
        final String[] kwp34Tx = {""};
        Etacs.Exchange kwpFallbackEx = cmd -> {
            if (cmd.startsWith("ATSH")) { kwp34Tx[0] = cmd.substring(4); return "OK"; }
            if (cmd.startsWith("AT")) return "OK";
            if (!"620".equals(kwp34Tx[0])) return "NO DATA";
            if (cmd.equals("1092")) return singleFrameFor("504", "5092");
            if (cmd.equals("1A87")) return "NO DATA";
            if (cmd.equals("22F187")) return framesFor("504", "62F1873836333741363434"); // "8637A644"
            if (cmd.equals("1800FF00")) return singleFrameFor("504", "5800");
            if (cmd.equals("1081")) return singleFrameFor("504", "5081");
            return "NO DATA";
        };
        MultiEcuScan kwpFallbackScan = new MultiEcuScan(kwpFallbackEx, kwpFallbackEx, text -> {});
        MultiEcuScan.ModuleResult kwpMod = kwpFallbackScan.run(
                new MultiEcuScan.ModuleResult("Engine", "7DF", "7E8", MultiEcuScan.Status.OK, "", "OK", Collections.emptyList()),
                "2026-12-28 10:00:00 +0000").modules.get(1); // ETACS
        assert kwpMod.status == MultiEcuScan.Status.OK && kwpMod.partNumber.equals("8637A644") : kwpMod.partNumber;

        // 22h (#35): Collision-safe mirroring, VIN/coding-aware dedupe, honest mirror boolean, and no raw VIN leak
        File tmpMirror = java.nio.file.Files.createTempDirectory("dc-mirror-test").toFile();
        File tmpDirA = java.nio.file.Files.createTempDirectory("dc-dedupe-a").toFile();
        File tmpDirB = java.nio.file.Files.createTempDirectory("dc-dedupe-b").toFile();
        File notADir = java.nio.file.Files.createTempFile("dc-not-a-dir", ".tmp").toFile();
        try {
            byte[] car1Cuf = CodingFile.encode("JMBXNGA2WCZ111111", "8637A644", EtacsCatalog.parseHex(DATA));
            byte[] car2Cuf = CodingFile.encode("JMBXNGA2WCZ222222", "8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO));
            assert BackupLibrary.mirrorToDirectory(tmpMirror, "original.cuf", car1Cuf);
            assert BackupLibrary.mirrorToDirectory(tmpMirror, "original.cuf", car2Cuf);
            assert !BackupLibrary.mirrorToDirectory(notADir, "original.cuf", car1Cuf) : "Mirror to non-directory must return false";

            List<BackupLibrary.Entry> mirrored = BackupLibrary.scanDirectories(tmpMirror);
            assert mirrored.size() == 2 : "Both same-named original.cuf exports must be preserved, got " + mirrored.size();

            // Same filename, same coding/part/timestamp, DIFFERENT VIN -> must NOT deduplicate together!
            byte[] sameCodingVinA = CodingFile.encode("JMBXNGA2WCZ333333", "8637A644", EtacsCatalog.parseHex(DATA));
            byte[] sameCodingVinB = CodingFile.encode("JMBXNGA2WCZ444444", "8637A644", EtacsCatalog.parseHex(DATA));
            try (FileOutputStream os = new FileOutputStream(new File(tmpDirA, "backup.cuf"))) { os.write(sameCodingVinA); }
            try (FileOutputStream os = new FileOutputStream(new File(tmpDirB, "backup.cuf"))) { os.write(sameCodingVinB); }
            List<BackupLibrary.Entry> deduped = BackupLibrary.scanDirectories(tmpDirA, tmpDirB);
            assert deduped.size() == 2 : "Different VINs with same coding must NOT collapse into 1 entry, got " + deduped.size();
            for (BackupLibrary.Entry e : deduped) {
                assert !e.displayTitle().contains("333333") && !e.displayTitle().contains("444444")
                        && !e.displaySubtitle().contains("333333") && !e.displaySubtitle().contains("444444")
                        : "Raw VIN leaked in UI label: " + e.displayTitle() + " / " + e.displaySubtitle();
            }
        } finally {
            for (File d : new File[]{tmpMirror, tmpDirA, tmpDirB}) {
                File[] files = d.listFiles();
                if (files != null) for (File f : files) f.delete();
                d.delete();
            }
            notADir.delete();
        }

        // 22i (#36, #37, #38): RetainedDiagnostics preserves LiveSessionLog/peaks/CSV & telemetry across recreate(), and clears cleanly
        RetainedDiagnostics retained = new RetainedDiagnostics();
        long tok = retained.save(hr, rd, tf, liveLog);
        assert tok > 0L;
        assert retained.restore(tok + 999L) == null : "Wrong token must not restore stale snapshot";
        RetainedDiagnostics.Snapshot snap37 = retained.restore(tok);
        assert snap37 != null && snap37.liveLog == liveLog && snap37.liveLog.rowCount() == 2
                && snap37.liveLog.peakFor("Engine speed").summary().equals("Min 850 rpm  ·  Max 2400 rpm")
                && snap37.telemetry == tf && snap37.health == hr && snap37.readiness == rd;
        retained.clear();
        assert retained.restore(tok) == null : "clear() must wipe stale diagnostic view models (#36)";

        File tmpCache = java.nio.file.Files.createTempDirectory("dc-csv-cache").toFile();
        try {
            byte[] csvBytes = liveLog.toCsvBytes();
            assert RetainedDiagnostics.writePendingCsv(tmpCache, csvBytes);
            byte[] readBack = RetainedDiagnostics.readPendingCsv(tmpCache);
            assert readBack != null && Arrays.equals(csvBytes, readBack) : "Pending CSV cache round-trip failed";
            RetainedDiagnostics.clearPendingCsv(tmpCache);
            assert RetainedDiagnostics.readPendingCsv(tmpCache) == null;
        } finally {
            File[] files = tmpCache.listFiles();
            if (files != null) for (File f : files) f.delete();
            tmpCache.delete();
        }

        // =========================================================================
        // 23. v1.2.0 Extended Diagnostics & Workshop Features Suite (7 features)
        // =========================================================================

        // 23a. Mode 09 ECU Info (VIN, CALID, CVN, Diesel IPT) + honest unavailable/declined handling
        String calIdHex = "490401" + "31383630423537383031000000000000"; // "1860B57801"
        String vin09Hex = "490201" + "4A4D42584E47413257435A303030303031"; // JMBXNGA2WCZ000001
        String cvn09Hex = "490601A1B2C3D4";
        // Diesel IPT (090B): count=10 words: OBDCOND=250 (00FA), IGNCNTR=412 (019C),
        // pair0 NMHC=10/250, pair1 NOx=0/250, pair2 NOxAds=0/250, pair3 PM/DPF=180/250 (00B4/00FA)
        String ipt09BHex = "490B0A00FA019C000A00FA000000FA000000FA00B400FA";
        // 0900 bitmap advertising 02, 04, 06, 0B -> bits 30,28,26,21 -> 0x54200000
        String mode09In = INIT
                + "OK>OK>OK>" // physical Engine addressing ATSH7E0 / ATCRA7E8 / ATAL (#40)
                + singleFrameFor("7E8", "49000154200000") + ">"
                + framesFor("7E8", vin09Hex) + ">"
                + framesFor("7E8", calIdHex) + ">"
                + singleFrameFor("7E8", cvn09Hex) + ">"
                + framesFor("7E8", ipt09BHex) + ">"
                + "OK>";
        VehicleCheck vInfoCheck = new VehicleCheck(
                new ByteArrayInputStream(mode09In.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String vInfoSum = vInfoCheck.run(Mode.VEHICLE_INFO);
        ObdVehicleInfo.Report vi = vInfoCheck.lastVehicleInfo();
        assert vi != null && vi.hasAnyData()
                && vi.maskedVin.equals("JMBXNGA2WCZ******")
                && !vi.text.contains("000001") // raw VIN must never leak in report text
                && vi.calibrationIds.size() == 1 && vi.calibrationIds.get(0).equals("1860B57801")
                && vi.cvns.size() == 1 && vi.cvns.get(0).equals("A1B2C3D4")
                && vi.ipt != null && vi.ipt.compression && vi.ipt.obdConditions == 250 && vi.ipt.ignitionCycles == 412
                && vi.text.contains("PM Filter (DPF) · 180 / 250 (0.72)") : vi == null ? vInfoSum : vi.text;

        // Mode 09 unavailable / declined handling
        String mode09FailIn = INIT
                + "OK>OK>OK>" // physical Engine addressing ATSH7E0 / ATCRA7E8 / ATAL (#40)
                + "NO DATA>"                           // 0900
                + singleFrameFor("7E8", "7F0911") + ">" // 0902 unsupported
                + singleFrameFor("7E8", "7F0922") + ">" // 0904 declined
                + "NO DATA>"                           // 0906 unavailable
                + "NO DATA>NO DATA>"                   // 090B, 0908 unavailable
                + "OK>";
        VehicleCheck vInfoFailCheck = new VehicleCheck(
                new ByteArrayInputStream(mode09FailIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        vInfoFailCheck.run(Mode.VEHICLE_INFO);
        ObdVehicleInfo.Report viFail = vInfoFailCheck.lastVehicleInfo();
        assert viFail != null && !viFail.hasAnyData()
                && viFail.vinState == ObdVehicleInfo.FieldState.UNSUPPORTED
                && viFail.calIdState == ObdVehicleInfo.FieldState.DECLINED
                && viFail.cvnState == ObdVehicleInfo.FieldState.UNAVAILABLE : viFail.text;

        // 23b. Live Sparkline series tracking + Custom PID Watchlist (Mode.LIVE_CUSTOM)
        LiveSessionLog sparkLog = new LiveSessionLog();
        sparkLog.setCustomPreset(true);
        for (int s = 1; s <= 75; s++) {
            sparkLog.record(new VehicleCheck.TelemetryFrame(s, "2026-12-28 11:00:00 +0000", true, false, false,
                    Collections.singletonList(new VehicleCheck.TelemetryItem("Engine speed", (800 + s * 10) + " rpm", "Engine", false))));
        }
        List<Double> rpmSeries = sparkLog.seriesFor("Engine speed");
        assert rpmSeries.size() == 60 && rpmSeries.get(0) == 960.0 && rpmSeries.get(59) == 1550.0 : rpmSeries.size();
        assert sparkLog.suggestedFileName("20261228").equals("Diamond-live-custom-20261228.csv");

        final boolean[] stopCustomLive = {false};
        ByteArrayOutputStream customLiveCmds = new ByteArrayOutputStream();
        List<VehicleCheck.TelemetryFrame> customFrames = new ArrayList<>();
        VehicleCheck customLiveCheck = new VehicleCheck(
                new ByteArrayInputStream((boostInit + "12.4V>7E804410C0D4B>7E803410B78>7E803413365>OK>").getBytes(StandardCharsets.US_ASCII)),
                customLiveCmds, text -> {}, () -> stopCustomLive[0], null, NO_SLEEP);
        customLiveCheck.setCustomLivePids(Arrays.asList(Parameter.RPM, Parameter.INTAKE_PRESSURE, Parameter.BAROMETER));
        customLiveCheck.setTelemetryListener(f -> { customFrames.add(f); stopCustomLive[0] = true; });
        String customLiveSum = customLiveCheck.run(Mode.LIVE_CUSTOM);
        String customSent = new String(customLiveCmds.toByteArray(), StandardCharsets.US_ASCII);
        assert customLiveSum.equals("Live stopped.") && customFrames.size() == 1 : customLiveSum;
        assert !customSent.contains("0105\r") && !customSent.contains("010D\r") : "Unselected PIDs should not be polled: " + customSent;
        boolean customHasBoost = false;
        for (VehicleCheck.TelemetryItem it : customFrames.get(0).items) {
            if (it.label.equals("Boost (gauge)") && it.value.equals("+19 kPa (+0.19 bar)")) customHasBoost = true;
        }
        assert customHasBoost : "Custom PID watchlist with MAP+Baro must auto-compute Boost";

        // 23c. Battery, Cranking & Alternator Health Test (end-to-end Mode.BATTERY_TEST + edge grades)
        StringBuilder batIn = new StringBuilder(INIT);
        // 3 resting samples (12.6V, 0 RPM)
        batIn.append("12.6V>7E804410C0000>12.6V>7E804410C0000>12.5V>7E804410C0000>");
        // 2 cranking dip samples (10.4V with ECU NO DATA during crank + 10.5V @ 220 RPM)
        batIn.append("10.4V>NO DATA>10.5V>7E804410C0370>");
        // 3 running charging samples (14.2V @ 800 RPM -> 3200 = 0x0C80)
        batIn.append("14.1V>7E804410C0C80>14.2V>7E804410C0C80>14.2V>7E804410C0C80>");
        batIn.append("OK>");
        final int[] batUpdates = {0};
        final boolean[] stopBat = {false};
        VehicleCheck batCheck = new VehicleCheck(
                new ByteArrayInputStream(batIn.toString().getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> stopBat[0], null, NO_SLEEP);
        batCheck.setBatteryListener(rep -> {
            batUpdates[0]++;
            if (rep.sampleCount >= 8) stopBat[0] = true;
        });
        String batSum = batCheck.run(Mode.BATTERY_TEST);
        BatteryTest.Report batRep = batCheck.lastBatteryReport();
        assert batRep != null && batUpdates[0] >= 8 && batRep.sampleCount == 8
                && batRep.restingGrade == BatteryTest.Grade.GOOD
                && batRep.crankGrade == BatteryTest.Grade.GOOD && Math.abs(batRep.crankMinVolts - 10.4) < 0.01
                && batRep.chargingGrade == BatteryTest.Grade.GOOD && Math.abs(batRep.chargingVolts - 14.2) < 0.05
                && !batRep.hasWarning() && batRep.voltageSeries.size() == 8 : batRep == null ? batSum : batRep.text;

        // BatteryTest honest NOT_OBSERVED when engine never started + weak/overcharging grades
        BatteryTest restOnly = new BatteryTest("2026-12-28 11:05:00 +0000");
        restOnly.record(0, 12.5, 0);
        restOnly.record(250, 12.5, 0);
        BatteryTest.Report restOnlyRep = restOnly.buildReport(false);
        assert restOnlyRep.restingGrade == BatteryTest.Grade.GOOD
                && restOnlyRep.crankGrade == BatteryTest.Grade.NOT_OBSERVED
                && restOnlyRep.chargingGrade == BatteryTest.Grade.NOT_OBSERVED
                && restOnlyRep.text.contains("Not observed") : restOnlyRep.text;
        assert BatteryTest.gradeResting(11.7) == BatteryTest.Grade.WEAK
                && BatteryTest.gradeCranking(9.2) == BatteryTest.Grade.WEAK
                && BatteryTest.gradeCharging(12.8, 12.9) == BatteryTest.Grade.WEAK
                && BatteryTest.gradeCharging(15.2, 15.3) == BatteryTest.Grade.OVERCHARGING;

        // 23d. Expanded Mitsubishi DTC dictionary & probable-cause hints
        assert DtcCatalog.isKnown("P1272") && DtcCatalog.isKnown("P1276")
                && DtcCatalog.isKnown("P0868") && DtcCatalog.isKnown("C1261") && DtcCatalog.isKnown("P2563");
        assert !DtcCatalog.hint("P0401").isEmpty() && DtcCatalog.hint("P0401").contains("EGR");
        assert !DtcCatalog.hint("P1496").isEmpty() && !DtcCatalog.hint("U1417").isEmpty();
        assert !DtcCatalog.hint("U0100").isEmpty() && !DtcCatalog.hint("B2100").isEmpty();
        assert !new EtacsDtc.Entry("P0401", true, -1, "stored").hint.isEmpty();

        // 23e. Per-Module DTC Clear (Engine Mode 04 + UDS CAN + KWP persistent fault + voltage gate)
        String engClearOkIn = PARK.replace("00180000", "80180000")
                + "OK>OK>OK>"                              // physical Engine addressing ATSH7E0/ATCRA7E8/ATAL (#40)
                + singleFrameFor("7E8", "44") + ">"        // Mode 04 accepted
                + "7E806410100080000>"                     // 0101 MIL off after clear
                + "7E8024300>7E8024700>7E8024A00>"         // 03/07/0A all clean
                + "OK>";
        VehicleCheck engClearCheck = new VehicleCheck(
                new ByteArrayInputStream(engClearOkIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        engClearCheck.setClearRequest(new VehicleCheck.ClearRequest("Engine ECU (OBD-II)", "7E0", "7E8", true, false));
        String engClearSum = engClearCheck.run(Mode.CLEAR_MODULE_DTCS);
        assert engClearSum.contains("cleared and verified (0 remaining)") : engClearSum;

        // Engine Mode 04 declined (7F0422)
        String engClearDeclIn = PARK + "OK>OK>OK>" + singleFrameFor("7E8", "7F0422") + ">OK>";
        VehicleCheck engDeclCheck = new VehicleCheck(
                new ByteArrayInputStream(engClearDeclIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        engDeclCheck.setClearRequest(new VehicleCheck.ClearRequest("Engine ECU (OBD-II)", "7E0", "7E8", true, false));
        String engDeclSum = engDeclCheck.run(Mode.CLEAR_MODULE_DTCS);
        assert engDeclSum.contains("declined Mode 04") && engDeclSum.contains("NOT cleared") : engDeclSum;

        // UDS CAN module clear (ABS/ASC 784 -> 785) with 14FFFFFF -> 54 -> 1902FF -> 5902FF (0 remaining)
        String udsClearIn = PARK
                + "OK>" // ATAL
                + cfgOk // ATSH784..ATSTFF
                + singleFrameFor("785", "5003") + ">"
                + singleFrameFor("785", "54") + ">"
                + singleFrameFor("785", "5902FF") + ">"
                + singleFrameFor("785", "5001") + ">"
                + "OK>";
        ByteArrayOutputStream udsClearOut = new ByteArrayOutputStream();
        VehicleCheck udsClearCheck = new VehicleCheck(
                new ByteArrayInputStream(udsClearIn.getBytes(StandardCharsets.US_ASCII)),
                udsClearOut, text -> {}, () -> false);
        udsClearCheck.setClearRequest(new VehicleCheck.ClearRequest("ABS / ASC", "784", "785", false, true));
        String udsClearSum = udsClearCheck.run(Mode.CLEAR_MODULE_DTCS);
        String udsClearSent = new String(udsClearOut.toByteArray(), StandardCharsets.US_ASCII);
        assert udsClearSum.contains("cleared and verified (0 remaining)") : udsClearSum;
        assert udsClearSent.contains("14FFFFFF\r") && udsClearSent.contains("1902FF\r") && udsClearSent.contains("1001\r");

        // KWP CAN module clear with 1 persistent fault remaining
        String kwpPersistIn = PARK
                + "OK>" + cfgOk
                + singleFrameFor("504", "5092") + ">"
                + singleFrameFor("504", "54") + ">"
                + singleFrameFor("504", "5801D41780") + ">"
                + singleFrameFor("504", "5081") + ">"
                + "OK>";
        VehicleCheck kwpPersistCheck = new VehicleCheck(
                new ByteArrayInputStream(kwpPersistIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        kwpPersistCheck.setClearRequest(new VehicleCheck.ClearRequest("ETACS", "620", "504", false, false));
        String kwpPersistSum = kwpPersistCheck.run(Mode.CLEAR_MODULE_DTCS);
        assert kwpPersistSum.contains("1 code remains") && kwpPersistSum.contains("1 active") : kwpPersistSum;

        // Low battery voltage blocks CLEAR_MODULE_DTCS before touching CAN
        VehicleCheck lowVoltClear = new VehicleCheck(
                new ByteArrayInputStream(PARK.replace("12.4V", "11.1V").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        lowVoltClear.setClearRequest(new VehicleCheck.ClearRequest("ABS / ASC", "784", "785", false, true));
        assert lowVoltClear.run(Mode.CLEAR_MODULE_DTCS).contains("outside safe write range");
        assert lowVoltClear.wasPreflightRefused() : "Low-voltage clear block must set preflightRefused";

        // 23f. Interactive Backup Diff & Selective Setting Cherry-Pick (BackupDiff)
        byte[] curCustom = EtacsCatalog.parseHex(DATA);
        byte[] bakCustom = EtacsCatalog.parseHex(DATA_NOT_AUTO);
        List<BackupDiff.FieldDiff> cDiffs = BackupDiff.diff(EtacsCatalog.Bank.CUSTOM, curCustom, bakCustom);
        assert cDiffs.size() == 1 && cDiffs.get(0).applicable
                && cDiffs.get(0).field.name.equals("Auto fold mirror") : cDiffs.size();
        BackupDiff.ApplyOutcome cpOut = BackupDiff.applySelected(cDiffs, curCustom);
        assert cpOut.applied == 1 && Arrays.equals(curCustom, bakCustom);
        // "Cannot select" (0x0F) in backup is flagged non-applicable and refused by applySelected
        byte[] badBak = EtacsCatalog.parseHex(DATA);
        EtacsCatalog.findField(EtacsCatalog.Bank.CUSTOM, "Auto fold mirror").writeCode(badBak, 0x0F);
        List<BackupDiff.FieldDiff> skipDiffs = BackupDiff.diff(EtacsCatalog.Bank.CUSTOM, curCustom, badBak);
        assert skipDiffs.size() == 1 && !skipDiffs.get(0).applicable
                && skipDiffs.get(0).skipReason.contains("Cannot select");
        BackupDiff.ApplyOutcome refusedOut = BackupDiff.applySelected(skipDiffs, curCustom);
        assert refusedOut.applied == 0 && refusedOut.skipped == 1 && Arrays.equals(curCustom, bakCustom);

        // 23g. DiagnosticHistory persistence, vehicle profile grouping, and honest scan-to-scan diff
        File tmpHist = java.nio.file.Files.createTempDirectory("dc-hist-test").toFile();
        try {
            MultiEcuScan.Report olderScan = new MultiEcuScan.Report("2026-12-01 09:00:00 +0000", Arrays.asList(
                    new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8", MultiEcuScan.Status.FAULT, "", "2 stored",
                            Arrays.asList(new EtacsDtc.Entry("P0401", true, -1, "stored"), new EtacsDtc.Entry("P2002", true, -1, "stored"))),
                    new MultiEcuScan.ModuleResult("ETACS (Body Control)", "620", "504", MultiEcuScan.Status.OK, "8637A644", "OK", Collections.emptyList()),
                    new MultiEcuScan.ModuleResult("ABS / ASC", "784", "785", MultiEcuScan.Status.FAULT, "4670A579", "UDS",
                            Collections.singletonList(new EtacsDtc.Entry("C121C", true, 0x01, "active", 0x11, "521C11")))
            ));
            MultiEcuScan.Report newerScan = new MultiEcuScan.Report("2026-12-28 09:00:00 +0000", Arrays.asList(
                    new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8", MultiEcuScan.Status.FAULT, "", "2 stored",
                            Arrays.asList(new EtacsDtc.Entry("P2002", true, -1, "stored"), new EtacsDtc.Entry("P0101", true, -1, "stored"))),
                    new MultiEcuScan.ModuleResult("ETACS (Body Control)", "620", "504", MultiEcuScan.Status.OK, "8637A644", "OK", Collections.emptyList()),
                    new MultiEcuScan.ModuleResult("ABS / ASC", "784", "785", MultiEcuScan.Status.SETUP_ERROR, "", "Adapter rejected setup", Collections.emptyList())
            ));
            DiagnosticHistory.Record hOld = DiagnosticHistory.fromHealthReport(olderScan, "JMBXNGA2WCZ000001", 1000L);
            DiagnosticHistory.Record hNew = DiagnosticHistory.fromHealthReport(newerScan, "JMBXNGA2WCZ000001", 2000L);
            DiagnosticHistory.Record rHist = DiagnosticHistory.fromReadinessReport(rd, hNew.profileKey, 3000L);
            assert DiagnosticHistory.save(tmpHist, hOld);
            assert DiagnosticHistory.save(tmpHist, hNew);
            assert DiagnosticHistory.save(tmpHist, rHist);

            List<DiagnosticHistory.Record> loadedHist = DiagnosticHistory.loadAll(tmpHist);
            assert loadedHist.size() == 3 && loadedHist.get(0).kind == DiagnosticHistory.Kind.READINESS
                    && loadedHist.get(1).profileKey.equals("8637A644 · JMBXNGA2WCZ******") : loadedHist.size();
            assert !loadedHist.get(1).profileKey.contains("000001"); // no raw VIN stored

            List<DiagnosticHistory.Record> healthOnly = DiagnosticHistory.filterByKind(loadedHist, DiagnosticHistory.Kind.HEALTH);
            DiagnosticHistory.DiffResult hDiff = DiagnosticHistory.compareHealth(healthOnly.get(1), healthOnly.get(0));
            assert hDiff.newFaults.size() == 1 && hDiff.newFaults.get(0).contains("P0101") : hDiff.text;
            assert hDiff.recurringFaults.size() == 1 && hDiff.recurringFaults.get(0).contains("P2002") : hDiff.text;
            assert hDiff.resolvedFaults.size() == 1 && hDiff.resolvedFaults.get(0).contains("P0401") : hDiff.text;
            // ABS/ASC was SETUP_ERROR in newer scan -> C121C-11 must NOT be falsely listed as resolved!
            assert hDiff.coverageNotes.size() == 1 && hDiff.coverageNotes.get(0).contains("ABS / ASC")
                    && !hDiff.text.contains("- ABS / ASC") : hDiff.text;
        } finally {
            File[] files = tmpHist.listFiles();
            if (files != null) for (File f : files) f.delete();
            tmpHist.delete();
        }

        // RetainedDiagnostics 6-arg preserves Mode 09 VehicleInfo and BatteryTest across recreate()
        long tok6 = retained.save(hr, rd, tf, liveLog, vi, batRep);
        RetainedDiagnostics.Snapshot snap6 = retained.restore(tok6);
        assert snap6 != null && snap6.vehicleInfo == vi && snap6.battery == batRep;

        // =========================================================================
        // 24. v1.2.0 Audit Hardening Regression Suite (#40–#69)
        // =========================================================================

        // 24a (#40): Physical Engine addressing + ISO-TP multi-ECU CAN header filtering (7E8 vs 7E9)
        String interleavedVin = "7E9101449020154434D303030\r"
                + framesFor("7E8", vin09Hex)
                + "\r7E92130303030303030\r7E92230303030";
        String assembledVin = IsoTp.assemble(interleavedVin, "7E8", "0902");
        assert vin09Hex.equals(assembledVin) : "Interleaved 7E9 frames must be ignored for 7E8 VIN: " + assembledVin;
        String interleavedCal = "7E9101349040154434D43414C\r" + framesFor("7E8", calIdHex) + "\r7E92131323334353637";
        assert calIdHex.equals(IsoTp.assemble(interleavedCal, "7E8", "0904"));
        // ATD1-style 20-char frame from 7E9 before 7E80144 must NOT fool parseRawReply("7E8")
        assert "44".equals(IsoTp.parseRawReply("7E980144000000000000\r7E80144", "7E8"));
        assert IsoTp.parseRawReply("7E980144000000000000", "7E8") == null;
        // Mode 09 falls back gracefully if ATSH7E0 returns '?' and still extracts 7E8 VIN from interleaved replies
        String mode09FallbackIn = INIT
                + "?>"                                 // ATSH7E0 rejected -> graceful fallback
                + singleFrameFor("7E8", "49000140000000") + ">" // only 0902 advertised
                + interleavedVin + ">"
                + "OK>";
        VehicleCheck vInfoFb = new VehicleCheck(
                new ByteArrayInputStream(mode09FallbackIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        vInfoFb.run(Mode.VEHICLE_INFO);
        assert vInfoFb.lastVehicleInfo() != null && vInfoFb.lastVehicleInfo().vinState == ObdVehicleInfo.FieldState.OK
                && vInfoFb.lastVehicleInfo().maskedVin.equals("JMBXNGA2WCZ******");
        // Engine Mode 04 MUST refuse to broadcast if physical addressing (ATSH7E0) fails
        ByteArrayOutputStream engNoBroadOut = new ByteArrayOutputStream();
        VehicleCheck engNoBroadCheck = new VehicleCheck(
                new ByteArrayInputStream((PARK + "?>OK>").getBytes(StandardCharsets.US_ASCII)),
                engNoBroadOut, text -> {}, () -> false);
        engNoBroadCheck.setClearRequest(new VehicleCheck.ClearRequest("Engine ECU (OBD-II)", "7E0", "7E8", true, false));
        String engNoBroadSum = engNoBroadCheck.run(Mode.CLEAR_MODULE_DTCS);
        String engNoBroadSent = new String(engNoBroadOut.toByteArray(), StandardCharsets.US_ASCII);
        assert engNoBroadCheck.wasPreflightRefused() && !engNoBroadSent.contains("\r04\r")
                && engNoBroadSum.contains("Clear skipped") : engNoBroadSum;

        // 24b (#41): BatteryTest.Report.stopped() & mid-query cancel still finalizes captured readings
        BatteryTest liveBat = new BatteryTest("2026-12-28 12:00:00 +0000");
        liveBat.record(0, 12.6, 0);
        liveBat.record(250, 12.6, 0);
        BatteryTest.Report runningRep = liveBat.buildReport(true);
        BatteryTest.Report stoppedRep = runningRep.stopped();
        assert runningRep.running && !stoppedRep.running
                && stoppedRep.restingGrade == BatteryTest.Grade.GOOD
                && stoppedRep.sampleCount == 2;
        // Simulate mid-query cancel (EOF/IOException right as cancel flag flips after 3 samples)
        final boolean[] midBatCancel = {false};
        VehicleCheck midBatCheck = new VehicleCheck(
                new ByteArrayInputStream((INIT + "12.6V>7E804410C0000>12.5V>7E804410C0000>12.5V>7E804410C0000>").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> midBatCancel[0], null, NO_SLEEP);
        midBatCheck.setBatteryListener(rep -> { if (rep.sampleCount >= 3) midBatCancel[0] = true; });
        String midBatSum = midBatCheck.run(Mode.BATTERY_TEST);
        assert midBatCheck.lastBatteryReport() != null && !midBatCheck.lastBatteryReport().running
                && midBatCheck.lastBatteryReport().sampleCount == 3
                && midBatCheck.lastBatteryReport().restingGrade == BatteryTest.Grade.GOOD
                && midBatSum.contains("Rest") : midBatSum;

        // 24c (#42): BatteryTest weak resting voltage != crank dip, unconfirmed RPM != resting, BORDERLINE charging = warning
        BatteryTest weakRest = new BatteryTest("2026-12-28 12:01:00 +0000");
        weakRest.record(0, 10.5, 0);
        weakRest.record(250, 10.5, 0);
        weakRest.record(500, 10.5, 0);
        BatteryTest.Report weakRestRep = weakRest.buildReport(false);
        assert weakRestRep.restingGrade == BatteryTest.Grade.WEAK
                && weakRestRep.crankGrade == BatteryTest.Grade.NOT_OBSERVED
                && weakRestRep.hasWarning() : weakRestRep.text;

        BatteryTest unknownRpm = new BatteryTest("2026-12-28 12:02:00 +0000");
        unknownRpm.record(0, 14.3, -1);
        unknownRpm.record(250, 14.3, -1);
        BatteryTest.Report unknownRpmRep = unknownRpm.buildReport(false);
        assert unknownRpmRep.restingGrade == BatteryTest.Grade.NOT_OBSERVED : unknownRpmRep.text;

        BatteryTest borderAlt = new BatteryTest("2026-12-28 12:03:00 +0000");
        borderAlt.record(0, 12.6, 0);
        borderAlt.record(500, 13.4, 800);
        borderAlt.record(1000, 13.4, 800);
        BatteryTest.Report borderAltRep = borderAlt.buildReport(false);
        assert borderAltRep.chargingGrade == BatteryTest.Grade.BORDERLINE && borderAltRep.hasWarning() : borderAltRep.text;

        // 24d (#45): DiagnosticHistory.compareHealth flags mutual ERROR/SETUP_ERROR and missing-in-older modules
        MultiEcuScan.Report scan45Old = new MultiEcuScan.Report("2026-12-01 10:00:00 +0000", Arrays.asList(
                new MultiEcuScan.ModuleResult("ETACS (Body Control)", "620", "504", MultiEcuScan.Status.OK, "8637A644", "OK", Collections.emptyList()),
                new MultiEcuScan.ModuleResult("ABS / ASC", "784", "785", MultiEcuScan.Status.SETUP_ERROR, "", "Adapter failed", Collections.emptyList())
        ));
        MultiEcuScan.Report scan45New = new MultiEcuScan.Report("2026-12-02 10:00:00 +0000", Arrays.asList(
                new MultiEcuScan.ModuleResult("ETACS (Body Control)", "620", "504", MultiEcuScan.Status.OK, "8637A644", "OK", Collections.emptyList()),
                new MultiEcuScan.ModuleResult("ABS / ASC", "784", "785", MultiEcuScan.Status.ERROR, "", "Malformed", Collections.emptyList()),
                new MultiEcuScan.ModuleResult("4WD / AWC", "786", "787", MultiEcuScan.Status.OK, "8631A001", "OK", Collections.emptyList())
        ));
        DiagnosticHistory.DiffResult diff45 = DiagnosticHistory.compareHealth(
                DiagnosticHistory.fromHealthReport(scan45Old, "", 1000L),
                DiagnosticHistory.fromHealthReport(scan45New, "", 2000L));
        assert diff45.coverageNotes.size() == 2 && !diff45.text.contains("No fault changes")
                && diff45.text.contains("ABS / ASC") && diff45.text.contains("4WD / AWC") : diff45.text;

        // 24e (#49): RetainedDiagnostics pending unapplied CUF cache round-trip
        File tmpCufCache = java.nio.file.Files.createTempDirectory("dc-cuf-cache").toFile();
        try {
            byte[] stagedCuf = CodingFile.encode("JMBXNGA2WCZ000001", "8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO));
            assert RetainedDiagnostics.writePendingUnappliedCuf(tmpCufCache, stagedCuf);
            byte[] cufBack = RetainedDiagnostics.readPendingUnappliedCuf(tmpCufCache);
            assert cufBack != null && Arrays.equals(stagedCuf, cufBack);
            RetainedDiagnostics.clearPendingUnappliedCuf(tmpCufCache);
            assert RetainedDiagnostics.readPendingUnappliedCuf(tmpCufCache) == null;
        } finally {
            File[] files = tmpCufCache.listFiles();
            if (files != null) for (File f : files) f.delete();
            tmpCufCache.delete();
        }

        // 24f (#50): ObdReadiness.parseMode02Reply skips 7F 02 78 (Response Pending)
        assert "82".equals(ObdReadiness.parseMode02Reply("7E8037F0278\r7E80442050082", "7E8", "05", 1));

        // 24g (#53): EtacsDtc.decodeUdsPayload prioritizes confirmedDTC (0x08 -> stored) over pendingDTC (0x04 -> pending)
        EtacsDtc.Result uds53 = EtacsDtc.decodeUdsPayload("5902FF521C110C521C122C521C1304", "ABS / ASC");
        assert uds53.ok && uds53.entries.size() == 3
                && uds53.entries.get(0).stateLabel.equals("stored")
                && uds53.entries.get(1).stateLabel.equals("stored")
                && uds53.entries.get(2).stateLabel.equals("pending") : uds53.summary;

        // 24h (#56): MultiEcuScan.clearModuleDtcs succeeds in default session when 1003 & 1092 are unsupported
        List<String> defClrCmds = new ArrayList<>();
        Etacs.Exchange defClrEx = cmd -> {
            defClrCmds.add(cmd);
            if (cmd.startsWith("AT")) return "OK";
            if (cmd.equals("1003")) return singleFrameFor("785", "7F1012");
            if (cmd.equals("1092")) return singleFrameFor("785", "7F1011");
            if (cmd.equals("14FFFFFF")) return singleFrameFor("785", "54");
            if (cmd.equals("1902FF")) return singleFrameFor("785", "5902FF");
            return "NO DATA";
        };
        MultiEcuScan.ClearResult defClrRes = new MultiEcuScan(defClrEx, defClrEx, t -> {})
                .clearModuleDtcs("ABS / ASC", "784", "785", true);
        assert defClrRes.ok && defClrRes.verified && defClrRes.remaining.isEmpty() : defClrRes.summary;
        assert !defClrCmds.contains("1001") && !defClrCmds.contains("1081") : defClrCmds;

        // 24i (#59 & #60): Variant write refuses 1101/1081 if restoreEtacsFilter fails (#59), and detects CAN ERROR on DTC storage re-enable (#60)
        String dtcRestoreFail = "OK>OK>NO DATA>OK>OK>NO DATA>?>" + repeatOk(7);
        String varRestoreFailIn = SETUP_WRITE
                + singleFrame("5092") + ">"
                + ack + frames(VIN_HEX) + ">"
                + variantReply + custom
                + DTC_TOGGLE_OK // disable OK
                + singleFrame("5092") + ">"
                + singleFrame("670100010002") + ">"
                + singleFrame("670234") + ">"
                + repeatOk(4) + repeatOk(9)
                + singleFrame("7F3B78") + ">OK>" + singleFrame("7BB0") + ">"
                + RESTORE_FMT_OK
                + dtcRestoreFail // normal re-enable fails ATSH620
                + dtcRestoreFail // cleanup retry also fails ATSH620
                + "OK>";
        VehicleTest vwRestoreFail = new VehicleTest(Mode.WRITE_VARIANT, varRestoreFailIn,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwRestoreFail.writeOutcome != null && !vwRestoreFail.writeOutcome.ok
                && vwRestoreFail.writeOutcome.uncertain && !vwRestoreFail.writeOutcome.verified
                && !vwRestoreFail.writeOutcome.rebooted : vwRestoreFail.summary;
        assert !vwRestoreFail.commands.contains("\r1101\r") && !vwRestoreFail.commands.contains("\r1081\r")
                : "Must NOT send 1101 or 1081 when ETACS routing is unconfirmed: " + vwRestoreFail.commands;

        // #60: CAN ERROR on 8502FF0001 triggers cleanup retry (succeeds when retry OK, warns loudly when retry also CAN ERROR)
        String dtcCanErrBus1 = "OK>OK>CAN ERROR>OK>OK>NO DATA>" + repeatOk(8);
        String dtcCanErrBoth = "OK>OK>CAN ERROR>OK>OK>CAN ERROR>" + repeatOk(8);
        String varCanErrRetryOkIn = varDtcRetryOkInput.replace(dtcFailBus1 + DTC_TOGGLE_OK, dtcCanErrBus1 + DTC_TOGGLE_OK);
        VehicleTest vwCanErrOk = new VehicleTest(Mode.WRITE_VARIANT, varCanErrRetryOkIn,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwCanErrOk.writeOutcome != null && vwCanErrOk.writeOutcome.ok && vwCanErrOk.writeOutcome.rebooted : vwCanErrOk.summary;
        assert vwCanErrOk.report.contains("CAN ERROR") && vwCanErrOk.report.contains("Retrying DTC storage re-enable") : vwCanErrOk.report;

        String varCanErrBothIn = varDtcRetryOkInput.replace(dtcFailBus1 + DTC_TOGGLE_OK, dtcCanErrBoth + dtcCanErrBoth);
        VehicleTest vwCanErrFail = new VehicleTest(Mode.WRITE_VARIANT, varCanErrBothIn,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED)));
        assert vwCanErrFail.writeOutcome != null && !vwCanErrFail.writeOutcome.ok
                && vwCanErrFail.summary.contains("WARNING: DTC storage re-enable could not be confirmed") : vwCanErrFail.summary;

        // 24j (#61 & #68): Damaged text-report round-trip & blank/unsupported offline files are strictly inspection-only
        String damagedReportText = "Saved Custom file\nIntegrity · FAILED (inspection only — do not restore)\n"
                + "ETACS part · 8637A644\n\nCustom data · 25 bytes (CRC unverified — damaged source)\n" + DATA;
        Etacs.Capture dmgRepCap = CustomComparison.loadSavedFile(damagedReportText.getBytes(StandardCharsets.UTF_8), "damaged.txt");
        assert !dmgRepCap.integrityValid : "Damaged text report must keep integrityValid=false";
        String badCrcReportText = "ETACS part · 8637A644\n\nCustom data · 25 bytes (CRC DEAD)\n" + DATA;
        assert !CustomComparison.loadSavedFile(badCrcReportText.getBytes(StandardCharsets.UTF_8), "badcrc.txt").integrityValid;
        String badLenReportText = "ETACS part · 8637A644\n\nCustom data · 99 bytes (CRC " + CodingFile.crc16(DATA) + ")\n" + DATA;
        assert !CustomComparison.loadSavedFile(badLenReportText.getBytes(StandardCharsets.UTF_8), "badlen.txt").integrityValid;

        // #68: Blank-part and unsupported-part .cuf files cannot be edited offline or exported
        Etacs.Capture blankPartCap = CustomComparison.loadSavedFile(CodingFile.encode("", "", EtacsCatalog.parseHex(DATA)), "blank.cuf");
        EditorState ed68Blank = new EditorState();
        ed68Blank.loadCapture(blankPartCap, false, true);
        assert blankPartCap.integrityValid && !ed68Blank.canEditOffline() && !ed68Blank.canExportCoding()
                && !ed68Blank.canDirectWrite(EtacsCatalog.Bank.CUSTOM);

        Etacs.Capture unsupPartCap = CustomComparison.loadSavedFile(CodingFile.encode("", "8637A999", EtacsCatalog.parseHex(DATA)), "unsup.cuf");
        EditorState ed68Unsup = new EditorState();
        ed68Unsup.loadCapture(unsupPartCap, false, true);
        assert unsupPartCap.integrityValid && !ed68Unsup.canEditOffline() && !ed68Unsup.canExportCoding()
                && !ed68Unsup.canDirectWrite(EtacsCatalog.Bank.CUSTOM);

        Etacs.Capture supPartCap = CustomComparison.loadSavedFile(CodingFile.encode("", "8637A644", EtacsCatalog.parseHex(DATA)), "ok.cuf");
        EditorState ed68Sup = new EditorState();
        ed68Sup.loadCapture(supPartCap, false, true);
        assert ed68Sup.canEditOffline() && ed68Sup.canExportCoding() && !ed68Sup.canDirectWrite(EtacsCatalog.Bank.CUSTOM);

        // 24k (#62, #63, #66): Ambiguous clear outcomes (7F1478 / NO DATA), partial OBD read-back, & neutral DTC state wording
        List<String> pendClrCmds = new ArrayList<>();
        Etacs.Exchange pendClrEx = cmd -> {
            pendClrCmds.add(cmd);
            if (cmd.startsWith("AT")) return "OK";
            if (cmd.equals("1003")) return singleFrameFor("785", "5003");
            if (cmd.equals("14FFFFFF")) return singleFrameFor("785", "7F1478");
            if (cmd.equals("1902FF")) return singleFrameFor("785", "5902FF");
            if (cmd.equals("1001")) return singleFrameFor("785", "5001");
            return "NO DATA";
        };
        MultiEcuScan.ClearResult pendClrRes = new MultiEcuScan(pendClrEx, pendClrEx, t -> {})
                .clearModuleDtcs("ABS / ASC", "784", "785", true);
        assert !pendClrCmds.contains("14FF00") : "7F1478 must NOT trigger 14FF00 fallback: " + pendClrCmds;
        assert !pendClrRes.ok && !pendClrRes.summary.contains("NOT cleared")
                && pendClrRes.summary.contains("confirmation was lost") && pendClrCmds.contains("1902FF") : pendClrRes.summary;

        // Engine Mode 04 returning NO DATA -> outcome unknown (not "NOT cleared") + runs read-back
        String parkWith01 = PARK.replace("00180000", "80180000");
        String engNoDataClrIn = parkWith01 + "OK>OK>OK>" + "NO DATA>"
                + "7E806410100080000>7E8024300>7E8024700>7E8024A00>OK>";
        VehicleCheck engNoDataClr = new VehicleCheck(
                new ByteArrayInputStream(engNoDataClrIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        engNoDataClr.setClearRequest(new VehicleCheck.ClearRequest("Engine ECU (OBD-II)", "7E0", "7E8", true, false));
        String engNoDataSum = engNoDataClr.run(Mode.CLEAR_MODULE_DTCS);
        assert !engNoDataSum.contains("NOT cleared") && engNoDataSum.contains("outcome unknown") : engNoDataSum;

        // #63: Engine Mode 04 accepted, Mode 03 clean, Mode 07 & 0A NO DATA -> MUST NOT claim verified (0 remaining)
        String engPartialClrIn = parkWith01 + "OK>OK>OK>"
                + singleFrameFor("7E8", "44") + ">"
                + "7E806410100080000>"
                + "7E8024300>NO DATA>NO DATA>OK>";
        VehicleCheck engPartialClr = new VehicleCheck(
                new ByteArrayInputStream(engPartialClrIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        engPartialClr.setClearRequest(new VehicleCheck.ClearRequest("Engine ECU (OBD-II)", "7E0", "7E8", true, false));
        String engPartialSum = engPartialClr.run(Mode.CLEAR_MODULE_DTCS);
        assert !engPartialSum.contains("verified (0 remaining)")
                && engPartialSum.contains("accepted Mode 04")
                && engPartialSum.contains("pending unavailable")
                && engPartialSum.contains("permanent unavailable") : engPartialSum;

        // #63: Mode 07 explicitly unsupported (7F0711) & Mode 0A malformed (7E8024A01)
        String engBadReadbackIn = parkWith01 + "OK>OK>OK>"
                + singleFrameFor("7E8", "44") + ">"
                + "7E806410100080000>"
                + "7E8024300>" + singleFrameFor("7E8", "7F0711") + ">7E8024A01>OK>";
        VehicleCheck engBadRb = new VehicleCheck(
                new ByteArrayInputStream(engBadReadbackIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        engBadRb.setClearRequest(new VehicleCheck.ClearRequest("Engine ECU (OBD-II)", "7E0", "7E8", true, false));
        String engBadRbSum = engBadRb.run(Mode.CLEAR_MODULE_DTCS);
        assert !engBadRbSum.contains("verified (0 remaining)")
                && engBadRbSum.contains("pending unsupported")
                && engBadRbSum.contains("permanent invalid") : engBadRbSum;

        // #66: Post-clear pending-only (0x04), stored-only (0x08), and mixed (0x01 + 0x04) UDS DTCs never call non-active codes "active"
        Etacs.Exchange pendOnlyEx = cmd -> {
            if (cmd.startsWith("AT")) return "OK";
            if (cmd.equals("1003")) return singleFrameFor("785", "5003");
            if (cmd.equals("14FFFFFF")) return singleFrameFor("785", "54");
            if (cmd.equals("1902FF")) return singleFrameFor("785", "5902FF521C1104"); // pending only
            if (cmd.equals("1001")) return singleFrameFor("785", "5001");
            return "NO DATA";
        };
        MultiEcuScan.ClearResult pendOnlyRes = new MultiEcuScan(pendOnlyEx, pendOnlyEx, t -> {})
                .clearModuleDtcs("ABS / ASC", "784", "785", true);
        assert pendOnlyRes.summary.contains("1 code remains") && pendOnlyRes.summary.contains("0 active")
                && !pendOnlyRes.summary.contains("1 active") : pendOnlyRes.summary;

        Etacs.Exchange mixedRemEx = cmd -> {
            if (cmd.startsWith("AT")) return "OK";
            if (cmd.equals("1003")) return singleFrameFor("785", "5003");
            if (cmd.equals("14FFFFFF")) return singleFrameFor("785", "54");
            if (cmd.equals("1902FF")) return framesFor("785", "5902FF521C1101521C1208"); // 1 active + 1 stored
            if (cmd.equals("1001")) return singleFrameFor("785", "5001");
            return "NO DATA";
        };
        MultiEcuScan.ClearResult mixedRemRes = new MultiEcuScan(mixedRemEx, mixedRemEx, t -> {})
                .clearModuleDtcs("ABS / ASC", "784", "785", true);
        assert mixedRemRes.summary.contains("2 codes remain") && mixedRemRes.summary.contains("1 active")
                && mixedRemRes.summary.contains("1 stored/pending") : mixedRemRes.summary;

        // 24l (#64): Per-mode OBD coverage prevents false "resolved" or "new" when Mode 07 fails in one scan
        MultiEcuScan.Report scan64Old = new MultiEcuScan.Report("2026-12-01 09:00:00 +0000", Arrays.asList(
                new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8", MultiEcuScan.Status.FAULT, "", "1 stored, 1 pending",
                        Arrays.asList(new EtacsDtc.Entry("P0401", true, -1, "stored"), new EtacsDtc.Entry("P2002", true, -1, "pending")),
                        false, "03=OK,07=OK,0A=OK"),
                new MultiEcuScan.ModuleResult("ETACS (Body Control)", "620", "504", MultiEcuScan.Status.OK, "8637A644", "OK", Collections.emptyList())
        ));
        MultiEcuScan.Report scan64New = new MultiEcuScan.Report("2026-12-02 09:00:00 +0000", Arrays.asList(
                new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8", MultiEcuScan.Status.FAULT, "", "1 stored · Mode 07 invalid",
                        Collections.singletonList(new EtacsDtc.Entry("P0401", true, -1, "stored")),
                        true, "03=OK,07=INVALID,0A=OK"),
                new MultiEcuScan.ModuleResult("ETACS (Body Control)", "620", "504", MultiEcuScan.Status.OK, "8637A644", "OK", Collections.emptyList())
        ));
        assert scan64New.incomplete : "Partial OBD mode coverage must mark report incomplete";
        DiagnosticHistory.Record rec64Old = DiagnosticHistory.fromHealthReport(scan64Old, "", 1000L);
        DiagnosticHistory.Record rec64New = DiagnosticHistory.fromHealthReport(scan64New, "", 2000L);
        DiagnosticHistory.DiffResult diff64Fwd = DiagnosticHistory.compareHealth(rec64Old, rec64New);
        assert diff64Fwd.recurringFaults.size() == 1 && diff64Fwd.recurringFaults.get(0).contains("P0401")
                && diff64Fwd.resolvedFaults.isEmpty() // P2002 must NOT be marked resolved!
                && diff64Fwd.coverageNotes.size() == 1 && diff64Fwd.coverageNotes.get(0).contains("Mode 07") : diff64Fwd.text;
        DiagnosticHistory.DiffResult diff64Rev = DiagnosticHistory.compareHealth(rec64New, rec64Old);
        assert diff64Rev.newFaults.isEmpty() // P2002 must NOT be marked new in reverse order!
                && diff64Rev.coverageNotes.size() == 1 && diff64Rev.coverageNotes.get(0).contains("Mode 07") : diff64Rev.text;

        // 24m (#65): Preflight refusal preserves staged Custom edits, whereas genuine mid-write disconnect invalidates baseline
        VehicleCheck preflightLowV = new VehicleCheck(
                new ByteArrayInputStream(PARK.replace("12.4V", "11.0V").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false,
                new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO)), NO_SLEEP);
        assert preflightLowV.run(Mode.WRITE_CUSTOM).contains("outside safe write range");
        assert preflightLowV.wasPreflightRefused() && preflightLowV.lastWriteOutcome() == null;

        EditorState ed65 = new EditorState();
        ed65.loadCapture(new Etacs.Capture("8637A644", "8637A644-B", 19, "JMBXNGA2WCZ000001",
                EtacsCatalog.parseHex(VARIANT_DATA), EtacsCatalog.parseHex(VARIANT_TRAILER),
                EtacsCatalog.parseHex(DATA), null, "Live ETACS read", true, true), true, true);
        EtacsCatalog.findField(EtacsCatalog.Bank.CUSTOM, "Auto fold mirror").writeCode(ed65.stagedCustom, 0x01);
        assert ed65.hasCustomEdits();
        EditorState.ApplyResult r65Pre = ed65.applySessionResult(Mode.WRITE_CUSTOM, null, null, true, true);
        assert !r65Pre.invalidatedBaseline && ed65.liveSessionCapture && ed65.hasCustomEdits()
                : "Preflight refusal must preserve baseline and staged edits";
        EditorState.ApplyResult r65Drop = ed65.applySessionResult(Mode.WRITE_CUSTOM, null, null, true, false);
        assert r65Drop.invalidatedBaseline && !ed65.liveSessionCapture
                : "Genuine mid-write drop must invalidate live baseline";

        // 24n (#67): Mode 09 strict declared-count & exact-width parsing
        String shortCvnIn = INIT + "OK>OK>OK>"
                + singleFrameFor("7E8", "49000104000000") + ">" // 0906 only
                + singleFrameFor("7E8", "490602A1B2C3D4") + ">" // declares 2 CVNs, provides only 1!
                + "OK>";
        VehicleCheck shortCvnCheck = new VehicleCheck(
                new ByteArrayInputStream(shortCvnIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        shortCvnCheck.run(Mode.VEHICLE_INFO);
        assert shortCvnCheck.lastVehicleInfo() != null
                && shortCvnCheck.lastVehicleInfo().cvnState == ObdVehicleInfo.FieldState.INVALID;
        assert ObdVehicleInfo.decodeCalIdsPayload("490402" + "31383630423537383031000000000000") == null;
        assert ObdVehicleInfo.decodeCalIdsPayload("490401" + "31383630423537383031000000000000" + "FF") == null;
        assert ObdVehicleInfo.decodeCvnsPayload("490602A1B2C3D400112233").size() == 2;
        assert ObdVehicleInfo.decodeCalIdsPayload("490402"
                + "31383630423537383031000000000000"
                + "31383630423537383032000000000000").size() == 2;

        // 24o (#69): Cross-vehicle comparison uses neutral wording and names both profiles (never "RESOLVED FAULTS")
        MultiEcuScan.Report carAScan = new MultiEcuScan.Report("2026-12-01 09:00:00 +0000", Arrays.asList(
                new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8", MultiEcuScan.Status.FAULT, "", "1 stored",
                        Collections.singletonList(new EtacsDtc.Entry("P0401", true, -1, "stored"))),
                new MultiEcuScan.ModuleResult("ETACS (Body Control)", "620", "504", MultiEcuScan.Status.OK, "8637A644", "OK", Collections.emptyList())
        ));
        MultiEcuScan.Report carBScan = new MultiEcuScan.Report("2026-12-02 09:00:00 +0000", Arrays.asList(
                new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8", MultiEcuScan.Status.OK, "", "0 codes", Collections.emptyList()),
                new MultiEcuScan.ModuleResult("ETACS (Body Control)", "620", "504", MultiEcuScan.Status.OK, "8637A643", "OK", Collections.emptyList())
        ));
        DiagnosticHistory.DiffResult crossDiff = DiagnosticHistory.compareHealth(
                DiagnosticHistory.fromHealthReport(carAScan, "", 1000L),
                DiagnosticHistory.fromHealthReport(carBScan, "", 2000L));
        assert crossDiff.differentProfiles
                && crossDiff.text.contains("ETACS 8637A644") && crossDiff.text.contains("ETACS 8637A643")
                && crossDiff.text.contains("ONLY IN VEHICLE A")
                && !crossDiff.text.contains("RESOLVED FAULTS") : crossDiff.text;

        MultiEcuScan.Report carAScan2 = new MultiEcuScan.Report("2026-12-02 09:00:00 +0000", Arrays.asList(
                new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8", MultiEcuScan.Status.OK, "", "0 codes", Collections.emptyList()),
                new MultiEcuScan.ModuleResult("ETACS (Body Control)", "620", "504", MultiEcuScan.Status.OK, "8637A644", "OK", Collections.emptyList())
        ));
        DiagnosticHistory.DiffResult sameDiff = DiagnosticHistory.compareHealth(
                DiagnosticHistory.fromHealthReport(carAScan, "JMBXNGA2WCZ000001", 1000L),
                DiagnosticHistory.fromHealthReport(carAScan2, "JMBXNGA2WCZ000001", 2000L));
        assert !sameDiff.differentProfiles && sameDiff.text.contains("RESOLVED FAULTS") : sameDiff.text;

        // =========================================================================
        // 25. v1.3.0 Workshop & Inspection Suite (5 features)
        // =========================================================================

        // 25a. One-Tap Complete Vehicle Inspection Report (Mode.INSPECTION_REPORT) + HTML escaping + RetainedDiagnostics
        StringBuilder inspIn = new StringBuilder();
        // PARK with PID 01 + 0C + 0D advertised -> 0100 = 80180000 (bits 1=MONITORS, 12=RPM, 13=SPEED -> 0x80180000)
        inspIn.append(PARK.replace("00180000", "80180000"));
        // Step 1/4: Snapshot reads ATRV + RPM (010C) + SPEED (010D) + MONITORS (0101) (Parameter.values() order)
        inspIn.append("12.6V>7E804410C0000>7E803410D00>7E806410100080000>");
        // Step 2/4: Readiness & Freeze Frame (0101 + 020200 confirmed none)
        inspIn.append("7E806410100080000>7E8054202000000>");
        // Step 3/4: Mode 09 ECU Info (physical ATSH7E0/ATCRA7E8/ATAL + 0900 + 0902 + 0904 + 0906 + 090B)
        inspIn.append("OK>OK>OK>");
        inspIn.append(singleFrameFor("7E8", "49000154200000")).append(">");
        inspIn.append(framesFor("7E8", vin09Hex)).append(">");
        inspIn.append(framesFor("7E8", calIdHex)).append(">");
        inspIn.append(singleFrameFor("7E8", cvn09Hex)).append(">");
        inspIn.append(framesFor("7E8", ipt09BHex)).append(">");
        // Step 4/4: Engine OBD-II (0101, 03, 07, 0A) + immediate pre-scan stationary recheck (010C, 010D) + ATAL + 10 CAN modules
        inspIn.append("7E806410100080000>7E8024300>7E8024700>7E8024A00>");
        inspIn.append("7E804410C0000>7E803410D00>"); // pre-scan stationary recheck (#71)
        inspIn.append("OK>"); // ATAL
        inspIn.append(cfgOk)
              .append(singleFrameFor("504", "5092")).append(">")
              .append("OK>") // ATSTFF
              .append(framesFor("504", "5A8738363337413634342020")).append(">") // ETACS 8637A644
              .append(singleFrameFor("504", "5800")).append(">")
              .append(singleFrameFor("504", "5081")).append(">");
        // Remaining 9 CAN modules: Combination Meter has 2 tx/rx pairs, rest have 1 each -> single NO DATA per probe
        for (int m = 1; m < MultiEcuScan.MODULES.size(); m++) {
            MultiEcuScan.ModuleSpec spec = MultiEcuScan.MODULES.get(m);
            inspIn.append(cfgOk).append("NO DATA>");
            if (spec.altTxId != null && !spec.altTxId.isEmpty()) {
                inspIn.append(cfgOk).append("NO DATA>");
            }
        }
        inspIn.append("OK>"); // final ATD
        ByteArrayOutputStream inspOut = new ByteArrayOutputStream();
        VehicleCheck inspCheck = new VehicleCheck(
                new ByteArrayInputStream(inspIn.toString().getBytes(StandardCharsets.US_ASCII)),
                inspOut, text -> {}, () -> false);
        String inspSum = inspCheck.run(Mode.INSPECTION_REPORT);
        InspectionReport.Report inspRep = inspCheck.lastInspectionReport();
        assert inspRep != null && !inspRep.partial
                && inspRep.profileKey.equals("8637A644 · JMBXNGA2WCZ******")
                && !inspRep.vehicleId.isEmpty()
                && inspRep.vehicleInfo != null && inspRep.health != null && inspRep.readiness != null && inspRep.snapshot != null
                && !inspRep.text.contains("000001") && !inspRep.html.contains("000001") // raw VIN must NEVER leak!
                && inspRep.html.contains("<!doctype html>") && inspRep.html.contains("8637A644")
                && inspRep.html.contains("1860B57801") && inspSum.contains("Inspection report complete")
                && new String(inspOut.toByteArray(), StandardCharsets.US_ASCII).contains("1092\r")
                : inspRep == null ? inspSum : inspRep.text;
        assert InspectionReport.escapeHtml("<script>alert(\"x&y\")</script>")
                .equals("&lt;script&gt;alert(&quot;x&amp;y&quot;)&lt;/script&gt;");

        // Non-stationary check blocks Mode.INSPECTION_REPORT
        VehicleCheck inspMoving = new VehicleCheck(
                new ByteArrayInputStream(PARK.replace("7E804410C0000>", "7E804410C0C80>").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        assert inspMoving.run(Mode.INSPECTION_REPORT).contains("Zero RPM and zero speed required");

        // RetainedDiagnostics 9-arg + pending HTML cache round-trip
        File tmpHtmlCache = java.nio.file.Files.createTempDirectory("dc-html-cache").toFile();
        try {
            byte[] htmlBytes = inspRep.htmlBytes();
            assert RetainedDiagnostics.writePendingHtml(tmpHtmlCache, htmlBytes);
            byte[] htmlBack = RetainedDiagnostics.readPendingHtml(tmpHtmlCache);
            assert htmlBack != null && Arrays.equals(htmlBytes, htmlBack);
            RetainedDiagnostics.clearPendingHtml(tmpHtmlCache);
            assert RetainedDiagnostics.readPendingHtml(tmpHtmlCache) == null;
        } finally {
            File[] files = tmpHtmlCache.listFiles();
            if (files != null) for (File f : files) f.delete();
            tmpHtmlCache.delete();
        }

        // 25b. ELM327 Capability & Latency Profiler (genuine full-write vs clone missing ATCAF0/ATFC)
        final long[] fakeNow = {1000L};
        List<String> profCmds = new ArrayList<>();
        Etacs.Exchange fullElmEx = cmd -> {
            profCmds.add(cmd);
            fakeNow[0] += 12L;
            if (cmd.equals("ATI")) return "ELM327 v1.5";
            if (cmd.equals("AT@1")) return "OBDII to RS232 Interpreter";
            if (cmd.equals("ATRV")) return "12.6V";
            return "OK";
        };
        AdapterProfiler.Report fullProf = AdapterProfiler.run(fullElmEx, "2026-12-28 12:00:00 +0000", () -> fakeNow[0]);
        assert fullProf.diagGrade == AdapterProfiler.Grade.READY
                && fullProf.writeGrade == AdapterProfiler.Grade.READY
                && fullProf.resetConfirmed
                && fullProf.adapterVersion.equals("ELM327 v1.5")
                && fullProf.avgLatencyMs == 12L && fullProf.minLatencyMs == 12L && fullProf.maxLatencyMs == 12L
                && fullProf.missingForWrite.isEmpty() : fullProf.text;
        for (String c : profCmds) {
            assert c.startsWith("AT") : "AdapterProfiler must send ZERO OBD/CAN bus frames: " + c;
        }

        Etacs.Exchange cloneElmEx = cmd -> {
            if (cmd.equals("ATI")) return "ELM327 v2.1";
            if (cmd.equals("AT@1")) return "?";
            if (cmd.equals("ATRV")) return "12.4V";
            if (cmd.equals("ATCAF0") || cmd.startsWith("ATFC")) return "?";
            return "OK";
        };
        AdapterProfiler.Report cloneProf = AdapterProfiler.run(cloneElmEx, "2026-12-28 12:01:00 +0000", () -> 0L);
        assert cloneProf.diagGrade == AdapterProfiler.Grade.LIMITED
                && cloneProf.writeGrade == AdapterProfiler.Grade.NOT_READY
                && cloneProf.missingForWrite.contains("ATCAF0")
                && cloneProf.missingForWrite.contains("ATFCSH620")
                && cloneProf.missingForWrite.contains("ATFCSD30000A") : cloneProf.text;

        // End-to-end Mode.ADAPTER_BENCH through VehicleCheck (works without ignition / OBD!)
        // 22 specs: ATD, ATE0, ATM0, ATI, AT@1, ATRV, then 16 OK replies
        String benchStream = "OK>OK>OK>ELM327 v1.5>OBDII>12.5V>" + repeatOk(16);
        ByteArrayOutputStream benchOut = new ByteArrayOutputStream();
        VehicleCheck benchCheck = new VehicleCheck(
                new ByteArrayInputStream(benchStream.getBytes(StandardCharsets.US_ASCII)),
                benchOut, text -> {}, () -> false);
        String benchSum = benchCheck.run(Mode.ADAPTER_BENCH);
        assert benchCheck.lastAdapterProfile() != null
                && benchCheck.lastAdapterProfile().writeGrade == AdapterProfiler.Grade.READY
                && benchCheck.lastAdapterProfile().resetConfirmed
                && benchSum.contains("Local ETACS Write: READY") : benchSum;
        for (String sentLine : new String(benchOut.toByteArray(), StandardCharsets.US_ASCII).split("\r")) {
            if (!sentLine.isEmpty()) assert sentLine.startsWith("AT") : "Bench must send zero vehicle frames: " + sentLine;
        }

        // 25c. SensorAlerts + LiveSessionLog Min/Avg/Max/Hz + Mode.LIVE_DIESEL
        assert SensorAlerts.evaluate("Adapter voltage", "11.2V").level == SensorAlerts.Level.CRITICAL;
        assert SensorAlerts.evaluate("Adapter voltage", "11.6V").level == SensorAlerts.Level.WARN;
        assert SensorAlerts.evaluate("Adapter voltage", "15.4V").level == SensorAlerts.Level.CRITICAL;
        assert SensorAlerts.evaluate("Adapter voltage", "12.6V").level == SensorAlerts.Level.OK;
        assert SensorAlerts.evaluate("Coolant", "109 °C").level == SensorAlerts.Level.CRITICAL;
        assert SensorAlerts.evaluate("Coolant", "88 °C").level == SensorAlerts.Level.OK;
        assert SensorAlerts.evaluate("Boost (gauge)", "+155 kPa (+1.55 bar)").level == SensorAlerts.Level.OK;
        assert SensorAlerts.evaluate("Boost (gauge)", "+180 kPa (+1.80 bar)").level == SensorAlerts.Level.WARN;
        assert SensorAlerts.evaluate("Boost (gauge)", "+200 kPa (+2.00 bar)").level == SensorAlerts.Level.CRITICAL;
        assert SensorAlerts.evaluate("EGR error", "-35.0%").level == SensorAlerts.Level.WARN;
        assert SensorAlerts.evaluate("Catalyst / DPF temp", "620.0 °C").level == SensorAlerts.Level.INFO;
        assert SensorAlerts.evaluate("Catalyst / DPF temp", "780.0 °C").level == SensorAlerts.Level.CRITICAL;

        LiveSessionLog dieselLog = new LiveSessionLog();
        dieselLog.setDieselPreset(true);
        dieselLog.record(new VehicleCheck.TelemetryFrame(1, "2026-12-28 12:10:00 +0000", true, true, false,
                Arrays.asList(
                        new VehicleCheck.TelemetryItem("Coolant", "90 °C", "Engine", false),
                        new VehicleCheck.TelemetryItem("Boost (gauge)", "+100 kPa (+1.00 bar)", "Air & Turbo", false),
                        new VehicleCheck.TelemetryItem("Catalyst / DPF temp", "610.0 °C", "Fuel & Emissions", false))), 1000L);
        dieselLog.record(new VehicleCheck.TelemetryFrame(2, "2026-12-28 12:10:01 +0000", true, true, false,
                Arrays.asList(
                        new VehicleCheck.TelemetryItem("Coolant", "104 °C", "Engine", true),
                        new VehicleCheck.TelemetryItem("Boost (gauge)", "+180 kPa (+1.80 bar)", "Air & Turbo", true),
                        new VehicleCheck.TelemetryItem("Catalyst / DPF temp", "630.0 °C", "Fuel & Emissions", false))), 2000L);
        dieselLog.record(new VehicleCheck.TelemetryFrame(3, "2026-12-28 12:10:02 +0000", true, true, false,
                Arrays.asList(
                        new VehicleCheck.TelemetryItem("Coolant", "94 °C", "Engine", false),
                        new VehicleCheck.TelemetryItem("Boost (gauge)", "+110 kPa (+1.10 bar)", "Air & Turbo", false),
                        new VehicleCheck.TelemetryItem("Catalyst / DPF temp", "620.0 °C", "Fuel & Emissions", false))), 3000L);
        assert dieselLog.durationMs() == 2000L && Math.abs(dieselLog.sampleRateHz() - 1.0) < 0.01;
        assert Math.abs(dieselLog.peakFor("Coolant").avg() - 96.0) < 0.01;
        assert dieselLog.peakFor("Boost (gauge)").detailedSummary().contains("Avg 130 kPa");
        assert dieselLog.suggestedFileName("20261228").equals("Diamond-live-diesel-20261228.csv");
        String dieselSummary = dieselLog.formatSessionSummary();
        assert dieselSummary.contains("1.8L DI-DC Diesel & Turbo")
                && dieselSummary.contains("1.00 Hz")
                && dieselSummary.contains("Threshold alerts observed")
                && dieselSummary.contains("High boost") : dieselSummary;

        // End-to-end Mode.LIVE_DIESEL triggers boost warning on +185 kPa (MAP 285 -> 0xFF=255 vs Baro 70 -> +185 kPa!)
        final boolean[] stopDiesel = {false};
        List<VehicleCheck.TelemetryFrame> dieselFrames = new ArrayList<>();
        // boostInit advertises 05 (Coolant), 0B (MAP), 0C (RPM), 0D (Speed), 33 (Baro) -> LIVE_DIESEL reads RPM, Coolant, MAP, Baro
        VehicleCheck dieselCheck = new VehicleCheck(
                new ByteArrayInputStream((boostInit + "12.5V>7E804410C0C80>7E803410582>7E803410BFF>7E803413346>OK>").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> stopDiesel[0], null, NO_SLEEP);
        dieselCheck.setTelemetryListener(f -> { dieselFrames.add(f); stopDiesel[0] = true; });
        assert dieselCheck.run(Mode.LIVE_DIESEL).equals("Live stopped.");
        boolean foundOverboostWarn = false;
        for (VehicleCheck.TelemetryItem it : dieselFrames.get(0).items) {
            if (it.label.equals("Boost (gauge)") && it.warn && it.value.contains("+185 kPa")) foundOverboostWarn = true;
        }
        assert foundOverboostWarn : "LIVE_DIESEL must flag +185 kPa overboost as warn";

        // 25d. Direct Backup-to-Backup Diff (BackupDiff.formatBackupComparison)
        File tmpDirDiff = java.nio.file.Files.createTempDirectory("dc-b2b-diff").toFile();
        try {
            byte[] cufA = CodingFile.encode("JMBXNGA2WCZ000001", "8637A644", EtacsCatalog.parseHex(DATA));
            byte[] cufB = CodingFile.encode("JMBXNGA2WCZ000001", "8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO));
            byte[] cufOtherPart = CodingFile.encode("JMBXNGA2WCZ000002", "8637A645", EtacsCatalog.parseHex(DATA_NOT_AUTO));
            try (FileOutputStream os = new FileOutputStream(new File(tmpDirDiff, "a.cuf"))) { os.write(cufA); }
            try (FileOutputStream os = new FileOutputStream(new File(tmpDirDiff, "b.cuf"))) { os.write(cufB); }
            try (FileOutputStream os = new FileOutputStream(new File(tmpDirDiff, "c.cuf"))) { os.write(cufOtherPart); }
            List<BackupLibrary.Entry> libDiff = BackupLibrary.scanDirectories(tmpDirDiff);
            BackupLibrary.Entry ea = null, eb = null, ec = null;
            for (BackupLibrary.Entry e : libDiff) {
                if (e.fileName.equals("a.cuf")) ea = e;
                else if (e.fileName.equals("b.cuf")) eb = e;
                else if (e.fileName.equals("c.cuf")) ec = e;
            }
            String cmpAB = BackupDiff.formatBackupComparison(ea, eb);
            assert cmpAB.contains("Auto fold mirror: OPN/CLS Keyless → Not Auto")
                    && cmpAB.contains("B3  30 → 00") : cmpAB;
            assert BackupDiff.formatBackupComparison(ea, ea).contains("All 25 coding bytes are identical.");
            assert BackupDiff.formatBackupComparison(ea, ec).contains("Different ETACS part numbers (8637A644 vs 8637A645)");
        } finally {
            File[] files = tmpDirDiff.listFiles();
            if (files != null) for (File f : files) f.delete();
            tmpDirDiff.delete();
        }

        // 25e. Emissions Drive-Cycle & Readiness Assistant (Mode.READINESS_ASSIST: Incomplete -> Ready live transition)
        // Page 0 advertises 01 (MONITORS), 05 (COOLANT), 0C (RPM), 0D (SPEED), 20 (next page) -> 0x88180001
        // Page 1 (0120) advertises 30 (WARMUPS, bit 16 = 0x00010000) + 31 (DISTANCE, bit 17 = 0x00008000) -> 0x00018000
        String assistInit = INIT
                .replace("7E806410000180000>", "7E806410088180001>")
                + "7E806412000018000>";
        // Poll 1: Diesel (B=0x08), C=0x40 (PM Filter available), D=0x40 (PM Filter INCOMPLETE), warmups=2, dist=45 km, coolant=85C (0x7D), speed=80 (0x50), rpm=2200 (0x2260)
        String assistPoll1 = "7E806410100084040>7E803413002>7E8044131002D>7E80341057D>7E803410D50>7E804410C2260>";
        // Poll 2: Diesel (B=0x08), C=0x40 (PM Filter available), D=0x00 (PM Filter READY!!), warmups=2, dist=62 km (0x003E), coolant=88C (0x80), speed=85 (0x55), rpm=2250 (0x2328)
        String assistPoll2 = "7E806410100084000>7E803413002>7E8044131003E>7E803410580>7E803410D55>7E804410C2328>";
        final boolean[] stopAssist = {false};
        final int[] assistUpdates = {0};
        VehicleCheck assistCheck = new VehicleCheck(
                new ByteArrayInputStream((assistInit + assistPoll1 + assistPoll2 + "OK>").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> stopAssist[0], null, NO_SLEEP);
        assistCheck.setReadinessAssistListener(rep -> {
            assistUpdates[0]++;
            if (rep.pollCount >= 2) stopAssist[0] = true;
        });
        String assistSum = assistCheck.run(Mode.READINESS_ASSIST);
        ReadinessAssistant.Report assistRep = assistCheck.lastReadinessAssist();
        assert assistRep != null && !assistRep.running && assistRep.pollCount == 2
                && assistRep.allReady()
                && assistRep.newlyCompleted.size() == 1
                && assistRep.newlyCompleted.get(0).contains("PM filter")
                && assistRep.warmupsSinceClear == 2 && assistRep.distanceSinceClearKm == 62
                && assistRep.coolantC == 88 && assistRep.speedKmh == 85
                && assistRep.text.contains("Newly completed this session")
                && assistSum.contains("just completed") : assistRep == null ? assistSum : assistRep.text;
        assert ReadinessAssistant.driveCycleTip("PM filter (DPF)").contains("70–100 km/h");
        assert !new ReadinessAssistant("ts").buildReport(true).stopped().running;

        // RetainedDiagnostics 9-arg preserves all v1.3 reports across recreate()
        long tok9 = retained.save(hr, rd, tf, dieselLog, vi, batRep, fullProf, inspRep, assistRep);
        RetainedDiagnostics.Snapshot snap9 = retained.restore(tok9);
        assert snap9 != null && snap9.adapterProfile == fullProf && snap9.inspection == inspRep
                && snap9.readinessAssist == assistRep;

        // =========================================================================
        // 26. v1.3.0 Audit Hardening Regression Suite (#71–#81)
        // =========================================================================

        // 26a. #71: Contradictory snapshot motion stops inspection & sends ZERO module sessions (1092)
        StringBuilder inspMotionSnap = new StringBuilder();
        inspMotionSnap.append(PARK.replace("00180000", "80180000"));
        // Snapshot returns 1000 rpm (0x0FA0) and 50 km/h (0x32)
        inspMotionSnap.append("12.6V>7E804410C0FA0>7E803410D32>7E806410100080000>OK>");
        ByteArrayOutputStream motionSnapOut = new ByteArrayOutputStream();
        VehicleCheck motionSnapCheck = new VehicleCheck(
                new ByteArrayInputStream(inspMotionSnap.toString().getBytes(StandardCharsets.US_ASCII)),
                motionSnapOut, text -> {}, () -> false);
        String motionSnapSum = motionSnapCheck.run(Mode.INSPECTION_REPORT);
        String motionSnapSent = new String(motionSnapOut.toByteArray(), StandardCharsets.US_ASCII);
        InspectionReport.Report motionSnapRep = motionSnapCheck.lastInspectionReport();
        assert motionSnapRep != null && motionSnapRep.partial
                && motionSnapRep.snapshot != null && motionSnapRep.health == null
                && !motionSnapSent.contains("1092\r")
                && !motionSnapSum.contains("Inspection report complete")
                && motionSnapRep.interruptionReason.contains("vehicle motion") : motionSnapSum;

        // 26a(ii). #71: Loss of required RPM/speed reading on pre-scan stationary recheck skips CAN module sessions
        StringBuilder inspRecheckLost = new StringBuilder();
        inspRecheckLost.append(PARK.replace("00180000", "80180000"));
        inspRecheckLost.append("12.6V>7E804410C0000>7E803410D00>7E806410100080000>"); // stationary snapshot
        inspRecheckLost.append("7E806410100080000>7E8054202000000>"); // readiness + freeze none
        inspRecheckLost.append("OK>OK>OK>");
        inspRecheckLost.append(singleFrameFor("7E8", "49000154200000")).append(">");
        inspRecheckLost.append(framesFor("7E8", vin09Hex)).append(">");
        inspRecheckLost.append(framesFor("7E8", calIdHex)).append(">");
        inspRecheckLost.append(singleFrameFor("7E8", cvn09Hex)).append(">");
        inspRecheckLost.append(framesFor("7E8", ipt09BHex)).append(">");
        inspRecheckLost.append("7E806410100080000>7E8024300>7E8024700>7E8024A00>"); // Engine OBD-II
        inspRecheckLost.append("NO DATA>7E803410D00>OK>"); // Pre-scan recheck loses RPM (010C -> NO DATA) + final ATD
        ByteArrayOutputStream recheckLostOut = new ByteArrayOutputStream();
        VehicleCheck recheckLostCheck = new VehicleCheck(
                new ByteArrayInputStream(inspRecheckLost.toString().getBytes(StandardCharsets.US_ASCII)),
                recheckLostOut, text -> {}, () -> false);
        String recheckLostSum = recheckLostCheck.run(Mode.INSPECTION_REPORT);
        String recheckLostSent = new String(recheckLostOut.toByteArray(), StandardCharsets.US_ASCII);
        InspectionReport.Report recheckLostRep = recheckLostCheck.lastInspectionReport();
        assert recheckLostRep != null && recheckLostRep.partial
                && recheckLostRep.vehicleInfo != null && recheckLostRep.readiness != null
                && recheckLostRep.health != null && recheckLostRep.health.interrupted
                && !recheckLostSent.contains("1092\r")
                && recheckLostRep.interruptionReason.contains("Pre-scan stationary recheck failed")
                && !recheckLostSum.contains("Inspection report complete") : recheckLostSum;

        // 26b. #72: Adapter Bench checks EVERY mandatory local command individually (incl. ATCFC1 & ATFCSD30000A) + identity
        // Rejecting ATCFC1 and ATFCSD30000A must NEVER produce ETACS Write READY
        Etacs.Exchange rejectCfcAndFcsd = cmd -> {
            if (cmd.equals("ATI")) return "ELM327 v1.5";
            if (cmd.equals("AT@1")) return "OBDII";
            if (cmd.equals("ATRV")) return "12.4V";
            if (cmd.equals("ATCFC1") || cmd.equals("ATFCSD30000A")) return "?";
            return "OK";
        };
        AdapterProfiler.Report cfcProf = AdapterProfiler.run(rejectCfcAndFcsd, "2026-12-28 12:00:00 +0000", () -> 0L);
        assert cfcProf.writeGrade == AdapterProfiler.Grade.NOT_READY
                && cfcProf.diagGrade == AdapterProfiler.Grade.LIMITED
                && cfcProf.missingForWrite.contains("ATCFC1")
                && cfcProf.missingForWrite.contains("ATFCSD30000A") : cfcProf.text;

        // Test every required command failing individually
        for (int specIdx = 0; specIdx < AdapterProfiler.SPECS.size(); specIdx++) {
            final int failIdx = specIdx;
            AdapterProfiler.Spec targetSpec = AdapterProfiler.SPECS.get(specIdx);
            if (!targetSpec.requiredForDiag && !targetSpec.requiredForWrite) continue;
            final int[] callCounter = {0};
            List<String> sentCmds = new ArrayList<>();
            Etacs.Exchange singleFailEx = cmd -> {
                sentCmds.add(cmd);
                int idx = callCounter[0]++;
                if (idx == failIdx) return "ATI".equals(cmd) ? "UNKNOWN CHIP" : "?";
                if (cmd.equals("ATI")) return "ELM327 v1.5";
                if (cmd.equals("AT@1")) return "OBDII";
                if (cmd.equals("ATRV")) return "12.4V";
                return "OK";
            };
            AdapterProfiler.Report rSingle = AdapterProfiler.run(singleFailEx, "2026-12-28 12:00:00 +0000", () -> 0L);
            for (String c : sentCmds) assert c.startsWith("AT") : "Bench sent non-AT frame: " + c;
            if (targetSpec.requiredCore) {
                assert rSingle.diagGrade == AdapterProfiler.Grade.NOT_READY
                        && rSingle.writeGrade == AdapterProfiler.Grade.NOT_READY
                        && rSingle.missingForDiag.contains(targetSpec.command)
                        : "Core failure at " + targetSpec.command + " was not NOT_READY: " + rSingle.text;
            }
            if (targetSpec.requiredForDiag) {
                assert rSingle.diagGrade != AdapterProfiler.Grade.READY
                        && rSingle.missingForDiag.contains(targetSpec.command)
                        : "Diag failure at " + targetSpec.command + " did not downgrade diag: " + rSingle.text;
            }
            if (targetSpec.requiredForWrite) {
                assert rSingle.writeGrade == AdapterProfiler.Grade.NOT_READY
                        && rSingle.missingForWrite.contains(targetSpec.command)
                        : "Write failure at " + targetSpec.command + " did not block write: " + rSingle.text;
            }
        }

        // 26c. #79: Adapter Bench stops immediately on incomplete serial prompt (EOF during ATR1 & during init ATE0)
        // 22 specs: index 0=ATD, 1=ATE0, 2=ATM0, 3=ATI, 4=AT@1, 5=ATRV, 6..19 (14 cmds thru ATR0), 20=ATR1, 21=ATD
        String benchDropAtAtr1 = "OK>OK>OK>ELM327 v1.5>OBDII>12.5V>" + repeatOk(14) + "OK"; // no '>' terminator on ATR1!
        ByteArrayOutputStream dropAtr1Out = new ByteArrayOutputStream();
        VehicleCheck dropAtr1Check = new VehicleCheck(
                new ByteArrayInputStream(benchDropAtAtr1.getBytes(StandardCharsets.US_ASCII)),
                dropAtr1Out, text -> {}, () -> false);
        String dropAtr1Sum = dropAtr1Check.run(Mode.ADAPTER_BENCH);
        String dropAtr1Sent = new String(dropAtr1Out.toByteArray(), StandardCharsets.US_ASCII);
        assert dropAtr1Sum.contains("at ATR1")
                && dropAtr1Sum.contains("reset could not be confirmed")
                && dropAtr1Sent.endsWith("ATR1\r") : "Extra commands sent after incomplete ATR1: " + dropAtr1Sent + " / " + dropAtr1Sum;

        // Incomplete prompt during initialization (ATE0) stops immediately with zero subsequent commands
        String benchDropAtInit = "OK>O"; // ATD completes, ATE0 drops before '>'
        ByteArrayOutputStream dropInitOut = new ByteArrayOutputStream();
        VehicleCheck dropInitCheck = new VehicleCheck(
                new ByteArrayInputStream(benchDropAtInit.getBytes(StandardCharsets.US_ASCII)),
                dropInitOut, text -> {}, () -> false);
        String dropInitSum = dropInitCheck.run(Mode.ADAPTER_BENCH);
        String dropInitSent = new String(dropInitOut.toByteArray(), StandardCharsets.US_ASCII);
        assert dropInitSum.contains("at ATE0")
                && dropInitSum.contains("reset could not be confirmed")
                && dropInitSent.equals("ATD\rATE0\r") : "Extra commands sent after init drop: " + dropInitSent;

        // Completed negative reply ('?' + '>') on final ATD preserves matrix and flags unconfirmed reset
        String benchBadFinalAtd = "OK>OK>OK>ELM327 v1.5>OBDII>12.5V>" + repeatOk(15) + "?>";
        VehicleCheck badFinalAtdCheck = new VehicleCheck(
                new ByteArrayInputStream(benchBadFinalAtd.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String badFinalAtdSum = badFinalAtdCheck.run(Mode.ADAPTER_BENCH);
        assert badFinalAtdCheck.lastAdapterProfile() != null
                && !badFinalAtdCheck.lastAdapterProfile().resetConfirmed
                && badFinalAtdSum.contains("reset could not be confirmed") : badFinalAtdSum;

        // 26d. #74: Inspection coverage tracks all 4 steps, excludes placeholders, and renders freeze frame in HTML independently
        // Case 1: Mode 09 returns NO DATA for all queries -> partial MUST be true!
        StringBuilder inspNoMode09 = new StringBuilder();
        inspNoMode09.append(PARK.replace("00180000", "80180000"));
        inspNoMode09.append("12.6V>7E804410C0000>7E803410D00>7E806410100080000>");
        inspNoMode09.append("7E806410100080000>7E8054202000000>");
        // Mode 09 physical setup + NO DATA for 0900, 0902, 0904, 0906, 090B, 0908
        inspNoMode09.append("OK>OK>OK>NO DATA>NO DATA>NO DATA>NO DATA>NO DATA>NO DATA>");
        inspNoMode09.append("7E806410100080000>7E8024300>7E8024700>7E8024A00>");
        inspNoMode09.append("7E804410C0000>7E803410D00>OK>");
        inspNoMode09.append(cfgOk).append(singleFrameFor("504", "5092")).append(">OK>")
                .append(framesFor("504", "5A8738363337413634342020")).append(">")
                .append(singleFrameFor("504", "5800")).append(">")
                .append(singleFrameFor("504", "5081")).append(">");
        for (int m = 1; m < MultiEcuScan.MODULES.size(); m++) {
            MultiEcuScan.ModuleSpec spec = MultiEcuScan.MODULES.get(m);
            inspNoMode09.append(cfgOk).append("NO DATA>");
            if (spec.altTxId != null && !spec.altTxId.isEmpty()) inspNoMode09.append(cfgOk).append("NO DATA>");
        }
        inspNoMode09.append("OK>");
        VehicleCheck noM09Check = new VehicleCheck(
                new ByteArrayInputStream(inspNoMode09.toString().getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String noM09Sum = noM09Check.run(Mode.INSPECTION_REPORT);
        assert noM09Check.lastInspectionReport() != null && noM09Check.lastInspectionReport().partial
                && !noM09Sum.contains("Inspection report complete")
                && noM09Check.lastInspectionReport().text.contains("Mode 09 ECU identification unavailable")
                : noM09Sum;

        // Case 2: Valid Mode 09 + missing advertised sensor (Coolant PID 05 -> NO DATA) -> partial == true, excludes placeholders
        StringBuilder inspMissSnap = new StringBuilder();
        // Advertise 01 (MONITORS), 05 (COOLANT), 0C (RPM), 0D (SPEED) -> 0x88180000
        inspMissSnap.append(PARK.replace("00180000", "88180000"));
        // Snapshot order: ATRV, RPM (0000), COOLANT (NO DATA!), SPEED (00), MONITORS (00080000)
        inspMissSnap.append("12.6V>7E804410C0000>NO DATA>7E803410D00>7E806410100080000>");
        inspMissSnap.append("7E806410100080000>7E8054202000000>");
        inspMissSnap.append("OK>OK>OK>");
        inspMissSnap.append(singleFrameFor("7E8", "49000154200000")).append(">");
        inspMissSnap.append(framesFor("7E8", vin09Hex)).append(">");
        inspMissSnap.append(framesFor("7E8", calIdHex)).append(">");
        inspMissSnap.append(singleFrameFor("7E8", cvn09Hex)).append(">");
        inspMissSnap.append(framesFor("7E8", ipt09BHex)).append(">");
        inspMissSnap.append("7E806410100080000>7E8024300>7E8024700>7E8024A00>");
        inspMissSnap.append("7E804410C0000>7E803410D00>OK>");
        inspMissSnap.append(cfgOk).append(singleFrameFor("504", "5092")).append(">OK>")
                .append(framesFor("504", "5A8738363337413634342020")).append(">")
                .append(singleFrameFor("504", "5800")).append(">")
                .append(singleFrameFor("504", "5081")).append(">");
        for (int m = 1; m < MultiEcuScan.MODULES.size(); m++) {
            MultiEcuScan.ModuleSpec spec = MultiEcuScan.MODULES.get(m);
            inspMissSnap.append(cfgOk).append("NO DATA>");
            if (spec.altTxId != null && !spec.altTxId.isEmpty()) inspMissSnap.append(cfgOk).append("NO DATA>");
        }
        inspMissSnap.append("OK>");
        VehicleCheck missSnapCheck = new VehicleCheck(
                new ByteArrayInputStream(inspMissSnap.toString().getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String missSnapSum = missSnapCheck.run(Mode.INSPECTION_REPORT);
        InspectionReport.Report missSnapRep = missSnapCheck.lastInspectionReport();
        assert missSnapRep != null && missSnapRep.partial
                && missSnapRep.snapshotMeasuredCount == 4 // Adapter voltage, RPM, Speed, Monitor (excludes ECU voltage Unavailable & Coolant No data!)
                && missSnapRep.snapshotSummary().contains("1 advertised missing")
                && !missSnapSum.contains("Inspection report complete") : missSnapRep.text;

        // Case 3: Freeze frame with frozen Coolant 83 °C renders in BOTH text and HTML even when readiness is unavailable
        ObdReadiness.Report ffWithoutReadiness = new ObdReadiness.Report(
                "2026-12-28 12:00:00 +0000", "7E8", null,
                new ObdReadiness.FreezeDtcReply(ObdReadiness.FreezeFrameState.PRESENT, "P0401", ""),
                Collections.singletonList(new VehicleCheck.TelemetryItem("Coolant", "83 °C", "Engine", false)));
        InspectionReport.Report ffInspRep = new InspectionReport.Report(
                "2026-12-28 12:00:00 +0000", "1.3.0", vi, hr, ffWithoutReadiness, tf);
        assert ffInspRep.partial
                && ffInspRep.text.contains("P0401") && ffInspRep.text.contains("83 °C")
                && ffInspRep.html.contains("P0401") && ffInspRep.html.contains("83 °C") : ffInspRep.html;

        // 26e. #75: Readiness Assistant latest-state badge & single readiness/eligibility predicate
        ReadinessAssistant ra75 = new ReadinessAssistant("2026-12-28 12:00:00 +0000");
        ObdReadiness.Report rdInc = new ObdReadiness.Report("ts", "7E8", ObdReadiness.decodeMonitors("00084040"),
                new ObdReadiness.FreezeDtcReply(ObdReadiness.FreezeFrameState.NONE_STORED, "", ""), Collections.emptyList());
        ObdReadiness.Report rdDone = new ObdReadiness.Report("ts", "7E8", ObdReadiness.decodeMonitors("00084000"),
                new ObdReadiness.FreezeDtcReply(ObdReadiness.FreezeFrameState.NONE_STORED, "", ""), Collections.emptyList());
        ra75.update(rdInc, 1, 10, 0, 80, 60, 2000);
        ra75.update(rdDone, 1, 20, 0, 85, 80, 2200);
        ReadinessAssistant.Report ra75Poll2 = ra75.buildReport(true);
        assert ra75Poll2.allReady() && ra75Poll2.newlyCompleted.size() == 1
                && ReadinessAssistant.monitorBadge(rdDone.monitors.stream().filter(m -> m.available).findFirst().get(), ra75Poll2)
                    .equals("READY ✓ NEW");
        // Regress back to Incomplete on poll 3 -> badge MUST be INCOMPLETE (not READY ✓ NEW!)
        ra75.update(rdInc, 1, 25, 0, 86, 75, 2100);
        ReadinessAssistant.Report ra75Poll3 = ra75.buildReport(true);
        assert !ra75Poll3.allReady() && ra75Poll3.newlyCompleted.isEmpty()
                && ra75Poll3.pastCompletions.size() == 1 && ra75Poll3.regressedCompletions().size() == 1
                && ReadinessAssistant.monitorBadge(rdInc.monitors.stream().filter(m -> m.available).findFirst().get(), ra75Poll3)
                    .equals("INCOMPLETE") : ra75Poll3.text;

        // 0 supported monitors (00080000) and MIL ON (81084000) -> allReady() is false & text must NOT claim inspection ready
        ReadinessAssistant raZeroMon = new ReadinessAssistant("ts");
        raZeroMon.update(new ObdReadiness.Report("ts", "7E8", ObdReadiness.decodeMonitors("00080000"),
                new ObdReadiness.FreezeDtcReply(ObdReadiness.FreezeFrameState.NONE_STORED, "", ""), Collections.emptyList()),
                0, 0, 0, 80, 0, 800);
        ReadinessAssistant.Report zeroMonRep = raZeroMon.buildReport(false);
        assert !zeroMonRep.allReady() && !zeroMonRep.allSupportedMonitorsReady()
                && zeroMonRep.text.contains("No supported readiness monitors") : zeroMonRep.text;

        ReadinessAssistant raMilOn = new ReadinessAssistant("ts");
        raMilOn.update(new ObdReadiness.Report("ts", "7E8", ObdReadiness.decodeMonitors("81084000"),
                new ObdReadiness.FreezeDtcReply(ObdReadiness.FreezeFrameState.NONE_STORED, "", ""), Collections.emptyList()),
                2, 50, 50, 85, 70, 2000);
        ReadinessAssistant.Report milOnRep = raMilOn.buildReport(false);
        assert milOnRep.allSupportedMonitorsReady() && !milOnRep.allReady()
                && milOnRep.text.contains("NOT ready for emissions inspection") : milOnRep.text;

        // 26f. #76: Readiness Assistant finalizes STOPPED on disconnect/malformed/timeout & clears stale readings
        // Disconnection during poll 2 0101
        VehicleCheck assistDropCheck = new VehicleCheck(
                new ByteArrayInputStream((assistInit + assistPoll1 + "7E8064101").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false, null, NO_SLEEP);
        String assistDropSum = assistDropCheck.run(Mode.READINESS_ASSIST);
        ReadinessAssistant.Report assistDropRep = assistDropCheck.lastReadinessAssist();
        assert assistDropRep != null && !assistDropRep.running
                && assistDropRep.stopReason.contains("0101")
                && assistDropRep.text.contains("STOPPED")
                && assistDropSum.contains("Interrupted or invalid reply") : assistDropSum + "\n" + (assistDropRep == null ? "null" : assistDropRep.text);

        // Malformed reply during poll 2
        VehicleCheck assistBadCheck = new VehicleCheck(
                new ByteArrayInputStream((assistInit + assistPoll1 + "7E80641FF00000000>OK>").getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false, null, NO_SLEEP);
        String assistBadSum = assistBadCheck.run(Mode.READINESS_ASSIST);
        ReadinessAssistant.Report assistBadRep = assistBadCheck.lastReadinessAssist();
        assert assistBadRep != null && !assistBadRep.running
                && !assistBadRep.stopReason.isEmpty()
                && assistBadRep.text.contains("STOPPED") : assistBadSum;

        // Missing speed on poll 2 clears stale 85 km/h reading instead of retaining it
        ReadinessAssistant raStale = new ReadinessAssistant("ts");
        raStale.update(rdInc, 2, 40, 0, 85, 85, 2200);
        assert raStale.buildReport(true).speedKmh == 85;
        raStale.update(rdInc, 2, 40, 0, 86, -1, -1.0);
        ReadinessAssistant.Report raCleared = raStale.buildReport(true);
        assert raCleared.speedKmh == -1 && raCleared.rpm < 0
                && !raCleared.text.contains("85 km/h") : raCleared.text;
        // Timeout finalization preserves reason
        ReadinessAssistant.Report timedOutRep = raCleared.stopped("Timed out.");
        assert !timedOutRep.running && timedOutRep.stopReason.equals("Timed out.")
                && timedOutRep.text.contains("Timed out.") : timedOutRep.text;

        // 26g. #77: Inspection history identity — distinct vehicles sharing ETACS part & colliding VIN prefixes never merge
        DiagnosticHistory.Record recCar1 = DiagnosticHistory.fromHealthReport(carAScan, "JMBXNGA2WCZ000001", 1000L);
        DiagnosticHistory.Record recCar2DiffPrefix = DiagnosticHistory.fromHealthReport(carAScan2, "JMBXNGA2WDZ000002", 2000L);
        DiagnosticHistory.Record recCar2SamePrefix = DiagnosticHistory.fromHealthReport(carAScan2, "JMBXNGA2WCZ000002", 3000L);
        assert !DiagnosticHistory.sameVehicleProfile(recCar1, recCar2DiffPrefix);
        assert !DiagnosticHistory.sameVehicleProfile(recCar1, recCar2SamePrefix)
                : "Colliding 11-char VIN prefix with distinct serial must NOT merge!";
        DiagnosticHistory.DiffResult collidingDiff = DiagnosticHistory.compareHealth(recCar1, recCar2SamePrefix);
        assert collidingDiff.differentProfiles && !collidingDiff.text.contains("RESOLVED FAULTS")
                && collidingDiff.text.contains("ONLY IN VEHICLE A") : collidingDiff.text;

        // Legacy part-only records (empty VIN) & absent-identifier records use neutral AMBIGUOUS wording
        DiagnosticHistory.Record legacyPart1 = DiagnosticHistory.fromHealthReport(carAScan, "", 1000L);
        DiagnosticHistory.Record legacyPart2 = DiagnosticHistory.fromHealthReport(carAScan2, "", 2000L);
        assert DiagnosticHistory.matchIdentity(legacyPart1, legacyPart2) == DiagnosticHistory.IdentityMatch.AMBIGUOUS;
        DiagnosticHistory.DiffResult legacyDiff = DiagnosticHistory.compareHealth(legacyPart1, legacyPart2);
        assert legacyDiff.ambiguousIdentity && legacyDiff.differentProfiles
                && !legacyDiff.text.contains("RESOLVED FAULTS")
                && legacyDiff.text.contains("ONLY IN SCAN A") : legacyDiff.text;

        MultiEcuScan.Report noIdScan1 = new MultiEcuScan.Report("2026-12-01 09:00:00 +0000", Collections.singletonList(
                new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8", MultiEcuScan.Status.FAULT, "", "1 code",
                        Collections.singletonList(new EtacsDtc.Entry("P0401", true, -1, "stored")))));
        MultiEcuScan.Report noIdScan2 = new MultiEcuScan.Report("2026-12-02 09:00:00 +0000", Collections.singletonList(
                new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8", MultiEcuScan.Status.OK, "", "0 codes", Collections.emptyList())));
        DiagnosticHistory.DiffResult absentIdDiff = DiagnosticHistory.compareHealth(
                DiagnosticHistory.fromHealthReport(noIdScan1, "", 1000L),
                DiagnosticHistory.fromHealthReport(noIdScan2, "", 2000L));
        assert absentIdDiff.ambiguousIdentity && !absentIdDiff.text.contains("RESOLVED FAULTS") : absentIdDiff.text;

        // Persisted history round-trip preserves SHA-256 vehicleId without ever writing raw VIN to disk
        File tmpHist77 = java.nio.file.Files.createTempDirectory("dc-hist-77").toFile();
        try {
            DiagnosticHistory.Record recCar1Later = DiagnosticHistory.fromHealthReport(carAScan2, "JMBXNGA2WCZ000001", 4000L);
            assert DiagnosticHistory.save(tmpHist77, recCar1);
            assert DiagnosticHistory.save(tmpHist77, recCar1Later);
            for (File f : tmpHist77.listFiles()) {
                String raw = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                assert !raw.contains("000001") : "Full VIN leaked into persisted history file!";
            }
            List<DiagnosticHistory.Record> loaded77 = DiagnosticHistory.loadAll(tmpHist77);
            assert loaded77.size() == 2 && DiagnosticHistory.sameVehicleProfile(loaded77.get(1), loaded77.get(0));
            DiagnosticHistory.DiffResult persistedSame = DiagnosticHistory.compareHealth(loaded77.get(1), loaded77.get(0));
            assert !persistedSame.differentProfiles && persistedSame.text.contains("RESOLVED FAULTS") : persistedSame.text;
        } finally {
            File[] files = tmpHist77.listFiles();
            if (files != null) for (File f : files) f.delete();
            tmpHist77.delete();
        }

        // 26h. #78: Direct backup comparison export excludes unrelated editor capture C while preserving C's staged edits
        byte[] capCBase = EtacsCatalog.parseHex(DATA_NOT_AUTO);
        byte[] capCStaged = EtacsCatalog.parseHex(DATA); // distinctive staged edit on C: Auto fold mirror -> OPN/CLS Keyless
        Etacs.Capture captureC = new Etacs.Capture("8637A644", "8637A644-B", 19, "",
                new byte[0], new byte[0], capCBase, null, "Capture C", true, false);
        String b2bDiffAB = BackupDiff.formatBackupComparison(
                new BackupLibrary.Entry("backupA.cuf", "dir", EtacsCatalog.Bank.CUSTOM, "8637A644", "JMBXNGA2WCZ******",
                        "2026-12-28 12:00:00", "C996", true, false, 1000L, new byte[0], EtacsCatalog.parseHex(DATA_NOT_AUTO)),
                new BackupLibrary.Entry("backupB.cuf", "dir", EtacsCatalog.Bank.CUSTOM, "8637A644", "JMBXNGA2WCZ******",
                        "2026-12-28 12:05:00", "C996", true, false, 2000L, new byte[0], EtacsCatalog.parseHex(DATA_NOT_AUTO)));
        String exportedCmpWithC = BackupDiff.formatReportExport(
                "1.3.0", "2026-12-28 12:00:00 +0000", "Direct backup-to-backup comparison.",
                b2bDiffAB, b2bDiffAB, true, captureC, capCStaged, new byte[0]);
        assert exportedCmpWithC.contains("backupA.cuf") && exportedCmpWithC.contains("backupB.cuf")
                && !exportedCmpWithC.contains("Decoded Custom") && !exportedCmpWithC.contains("STAGED EDITS")
                && !exportedCmpWithC.contains("OPN/CLS Keyless") : exportedCmpWithC;
        // Capture C's staged changes remain intact and normal editor export still works when leaving comparison
        assert Arrays.equals(capCStaged, EtacsCatalog.parseHex(DATA));
        String normalEditorExportC = BackupDiff.formatReportExport(
                "1.3.0", "2026-12-28 12:00:00 +0000", "Loaded Capture C.",
                "Summary C", "", true, captureC, capCStaged, new byte[0]);
        assert normalEditorExportC.contains("STAGED EDITS") && normalEditorExportC.contains("OPN/CLS Keyless") : normalEditorExportC;
        // Standalone comparison with empty editor
        String exportedCmpEmptyEd = BackupDiff.formatReportExport(
                "1.3.0", "2026-12-28 12:00:00 +0000", "Direct backup-to-backup comparison.",
                b2bDiffAB, b2bDiffAB, true, null, null, null);
        assert exportedCmpEmptyEd.contains("backupA.cuf") && exportedCmpEmptyEd.contains("backupB.cuf");

        // 26i. #81: LiveSessionLog sample rate stays accurate beyond 5,000-row CSV buffer cap
        int[] testCounts = {1, 4999, 5000, 5001, 10001};
        for (int nFrames : testCounts) {
            LiveSessionLog rateLog = new LiveSessionLog();
            for (int i = 0; i < nFrames; i++) {
                rateLog.record(new VehicleCheck.TelemetryFrame(i + 1, "ts", true, false, false,
                        Collections.singletonList(new VehicleCheck.TelemetryItem("Coolant", "90 °C", "Engine", false))),
                        i * 1000L);
            }
            assert rateLog.totalFrameCount() == nFrames : "Expected totalFrameCount=" + nFrames + ", got " + rateLog.totalFrameCount();
            assert rateLog.rowCount() == Math.min(nFrames, 5000);
            assert rateLog.peakFor("Coolant").count == nFrames;
            if (nFrames == 1) {
                assert rateLog.sampleRateHz() == 0.0;
            } else {
                assert Math.abs(rateLog.sampleRateHz() - 1.0) < 0.0001
                        : "Rate drifted at " + nFrames + " frames: " + rateLog.sampleRateHz();
            }
            if (nFrames > 5000) {
                String sum81 = rateLog.formatSessionSummary();
                assert rateLog.isCapped()
                        && sum81.contains(nFrames + " total")
                        && sum81.contains("latest 5000 rows")
                        && sum81.contains("1.00 Hz") : sum81;
            }
        }

        // =========================================================================
        // 27. v1.3.1 Complete Health & Inspection Reports + PDF & Markdown Export
        // =========================================================================

        // 27a. Full 100%-complete Inspection Report across Text, Markdown, HTML, and PDF
        Set<Integer> fullInfoTypes = new TreeSet<>(Arrays.asList(0x02, 0x04, 0x06, 0x0B));
        ObdVehicleInfo.IptData fullIpt = new ObdVehicleInfo.IptData(true, 180, 420, Arrays.asList(
                new ObdVehicleInfo.IptRatio("NMHC Catalyst", 120, 180),
                new ObdVehicleInfo.IptRatio("PM Filter (DPF)", 95, 180),
                new ObdVehicleInfo.IptRatio("EGR / VVT System", 160, 180)));
        ObdVehicleInfo.Report fullVi = new ObdVehicleInfo.Report(
                "2026-12-28 14:15:00 +0000", "7E8", fullInfoTypes,
                "JMBXNGA2WCZ987654", ObdVehicleInfo.FieldState.OK,
                Collections.singletonList("1860B64201"), ObdVehicleInfo.FieldState.OK,
                Collections.singletonList("A1B2C3D4"), ObdVehicleInfo.FieldState.OK,
                fullIpt, ObdVehicleInfo.FieldState.OK);

        MultiEcuScan.Report fullHealth = new MultiEcuScan.Report("2026-12-28 14:15:05 +0000", Arrays.asList(
                new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8", MultiEcuScan.Status.FAULT,
                        "", "1 fault code",
                        Collections.singletonList(new EtacsDtc.Entry("P0401", true, -1, "stored")),
                        false, "Modes 03 + 07 + 0A"),
                new MultiEcuScan.ModuleResult("ETACS-ECU", "620", "504", MultiEcuScan.Status.FAULT,
                        "8637A644", "1 fault code",
                        Collections.singletonList(new EtacsDtc.Entry("B222C", true, 0x2F, "active"))),
                new MultiEcuScan.ModuleResult("ABS / ASC", "784", "785", MultiEcuScan.Status.SETUP_ERROR,
                        "", "ATSH failed", Collections.emptyList()),
                new MultiEcuScan.ModuleResult("Transmission (CVT / AT)", "7E1", "7E9", MultiEcuScan.Status.NO_REPLY,
                        "", "No reply", Collections.emptyList())));

        ObdReadiness.MonitorStatus fullMonStatus = new ObdReadiness.MonitorStatus(true, 1, true, Arrays.asList(
                new ObdReadiness.Monitor("Fuel system", true, true, true),
                new ObdReadiness.Monitor("PM filter (DPF)", false, true, false)));
        ObdReadiness.Report fullReadiness = new ObdReadiness.Report(
                "2026-12-28 14:15:08 +0000", "7E8", fullMonStatus,
                "P0401", Arrays.asList(
                        new VehicleCheck.TelemetryItem("Engine speed", "1850 rpm", "Engine", false),
                        new VehicleCheck.TelemetryItem("Coolant", "88 °C", "Engine", false)));

        VehicleCheck.TelemetryFrame fullSnap = new VehicleCheck.TelemetryFrame(1, "2026-12-28 14:15:10 +0000",
                false, false, true, Arrays.asList(
                        new VehicleCheck.TelemetryItem("Adapter voltage", "11.2V", "Power", true),
                        new VehicleCheck.TelemetryItem("Engine speed", "0 rpm", "Engine", false),
                        new VehicleCheck.TelemetryItem("Coolant", "88 °C", "Engine", false),
                        new VehicleCheck.TelemetryItem("Boost (gauge)", "+185 kPa (+1.85 bar)", "Air & Turbo", true),
                        new VehicleCheck.TelemetryItem("Rail pressure", "31.2 MPa", "Fuel & Emissions", false),
                        new VehicleCheck.TelemetryItem("MIL / DTCs", "MIL ON · 1 DTC", "Status", true)));

        InspectionReport.Report fullReport = new InspectionReport.Report(
                "2026-12-28 14:15:10 +0000", "1.3.1", fullVi, fullHealth, fullReadiness, fullSnap,
                6, 6, false, "", "ELM327 v1.5 · 11.2 V", "01, 05, 0B, 0C, 0D, 23, 33");

        // Verify ALL rich data appears in Plain Text, Markdown, HTML, AND PDF, with ZERO unmasked VIN leak
        byte[] fullPdf = fullReport.pdfBytes();
        String fullPdfText = assertValidPdf(fullPdf, 1);
        String[] requiredTokens = {
                "ELM327 v1.5", "JMBXNGA2WCZ******", "1860B64201", "A1B2C3D4",
                "PM Filter (DPF)", "95 / 180", "NMHC Catalyst",
                "Modes 03 + 07 + 0A", "P0401", "B222C", "[coding]", "8637A644",
                "ABS / ASC", "Transmission (CVT / AT)",
                "Fuel system", "PM filter (DPF)", "1850 rpm",
                "Air & Turbo", "Fuel & Emissions", "31.2 MPa", "01, 05, 0B, 0C, 0D, 23, 33"
        };
        for (String reqTok : requiredTokens) {
            assert fullReport.text.contains(reqTok) : "Plain text missing: " + reqTok + "\n" + fullReport.text;
            String mdTok = "[coding]".equals(reqTok) ? reqTok : InspectionReport.escapeMd(reqTok);
            assert fullReport.markdown.contains(mdTok) : "Markdown missing: " + mdTok + "\n" + fullReport.markdown;
            assert fullReport.html.contains(reqTok.replace("&", "&amp;")) : "HTML missing: " + reqTok;
            assert fullPdfText.contains(reqTok) : "PDF stream missing: " + reqTok;
        }
        assert fullReport.text.contains("(continuous)")
                && fullReport.markdown.contains("Continuous") && fullReport.markdown.contains("Non-continuous")
                && fullReport.html.contains("Continuous") && fullReport.html.contains("Non-continuous")
                && fullPdfText.contains("Continuous") && fullPdfText.contains("Non-continuous");
        assert !fullReport.text.contains("987654") && !fullReport.markdown.contains("987654")
                && !fullReport.html.contains("987654") && !fullPdfText.contains("987654")
                : "Raw VIN leaked into one of the 4 report formats!";
        assert fullReport.markdown.startsWith("# Diamond Controller")
                && fullReport.markdown.contains("| Monitor | Completions / Conditions (Ratio) |")
                && fullReport.markdown.contains("| Module | CAN IDs | Part # | Status | Details & Trouble Codes |");
        assert Arrays.equals(fullReport.markdownBytes(), fullReport.markdown.getBytes(StandardCharsets.UTF_8));
        assert fullReport.suggestedFileName("20261228", ".pdf").startsWith("Diamond-Inspection-")
                && fullReport.suggestedFileName("20261228", ".pdf").endsWith(".pdf");
        assert fullReport.suggestedFileName("20261228", ".md").endsWith(".md");

        // Independent Freeze Frame rendering even when Mode 01 01 readiness status is unavailable
        ObdReadiness.Report ffOnly = new ObdReadiness.Report(
                "2026-12-28 14:16:00 +0000", "7E8", null,
                "P0401", Collections.singletonList(new VehicleCheck.TelemetryItem("Coolant", "91 °C", "Engine", false)));
        InspectionReport.Report ffOnlyRep = new InspectionReport.Report(
                "2026-12-28 14:16:00 +0000", "1.3.1", null, fullHealth, ffOnly, null);
        assert ffOnlyRep.text.contains("P0401") && ffOnlyRep.text.contains("91")
                && ffOnlyRep.markdown.contains("P0401") && ffOnlyRep.markdown.contains("91")
                && ffOnlyRep.html.contains("P0401") && ffOnlyRep.html.contains("91")
                && assertValidPdf(ffOnlyRep.pdfBytes(), 1).contains("P0401");

        // 27b. Standalone Multi-ECU Health Scan report (InspectionReport.Report.forHealthScan)
        InspectionReport.Report healthOnlyRep = InspectionReport.Report.forHealthScan(
                "1.3.1", fullHealth, "JMBXNGA2WCZ987654", "", "ELM327 v1.5 · 12.5 V");
        assert healthOnlyRep.healthOnly;
        assert healthOnlyRep.suggestedFileName("20261228", ".pdf").startsWith("Diamond-HealthScan-")
                && healthOnlyRep.suggestedFileName("20261228", ".md").startsWith("Diamond-HealthScan-");
        byte[] healthOnlyPdfBytes = healthOnlyRep.pdfBytes();
        assertValidPdf(healthOnlyPdfBytes, 1);
        String healthPdfText = extractPdfText(healthOnlyPdfBytes);
        for (String hTok : new String[]{"Multi-ECU Health", "ELM327 v1.5", "8637A644", "P0401", "B222C", "[coding]", "ABS / ASC", "Transmission (CVT / AT)"}) {
            assert healthOnlyRep.text.contains(hTok) : "Health text missing: " + hTok;
            assert healthOnlyRep.markdown.contains(hTok) : "Health markdown missing: " + hTok;
            assert healthOnlyRep.html.contains(hTok) : "Health html missing: " + hTok;
            assert healthPdfText.contains(hTok) : "Health PDF missing: " + hTok;
        }
        assert !healthOnlyRep.text.contains("987654") && !healthOnlyRep.markdown.contains("987654")
                && !healthOnlyRep.html.contains("987654") && !healthPdfText.contains("987654");
        assert !healthOnlyRep.text.contains("Mode 09") && !healthOnlyRep.markdown.contains("Mode 09")
                && !healthOnlyRep.html.contains("Engine Sensor Snapshot");

        // 27c. PdfReportWriter multi-page pagination & special WinAnsi escaping
        PdfReportWriter multiPagePdf = new PdfReportWriter();
        multiPagePdf.drawHeaderBanner("TEST SUITE", "Multi-Page Test (WinAnsi) — 88 °C → OK", "Subtitle · 12.6 V");
        multiPagePdf.drawSectionHeader("1. Long Sensor Table");
        float[] colWidths = new float[]{220f, 195f, 100f};
        multiPagePdf.drawTableRow(new String[]{"Sensor", "Reading", "State"}, colWidths, true, false);
        for (int i = 1; i <= 55; i++) {
            multiPagePdf.drawTableRow(new String[]{
                    "Sensor #" + i + " (test\\path)",
                    i + " °C → " + (i * 2) + " kPa",
                    i % 5 == 0 ? "WARN" : "OK"
            }, colWidths, false, (i % 2) == 0);
        }
        byte[] multiPageBytes = multiPagePdf.build("Diamond Controller v1.3.1");
        String multiPageText = assertValidPdf(multiPageBytes, 2);
        assert multiPageText.contains("Page 1 of ") && multiPageText.contains("Page 2 of ") : "Expected multi-page footer";

        // 27d. RetainedDiagnostics pending PDF & Markdown cache round-trip
        File tmpCache27 = java.nio.file.Files.createTempDirectory("dc-cache-27").toFile();
        try {
            assert RetainedDiagnostics.writePendingPdf(tmpCache27, fullPdf);
            assert Arrays.equals(RetainedDiagnostics.readPendingPdf(tmpCache27), fullPdf);
            RetainedDiagnostics.clearPendingPdf(tmpCache27);
            assert RetainedDiagnostics.readPendingPdf(tmpCache27) == null;

            byte[] mdBytes = fullReport.markdownBytes();
            assert RetainedDiagnostics.writePendingMarkdown(tmpCache27, mdBytes);
            assert Arrays.equals(RetainedDiagnostics.readPendingMarkdown(tmpCache27), mdBytes);
            RetainedDiagnostics.clearPendingMarkdown(tmpCache27);
            assert RetainedDiagnostics.readPendingMarkdown(tmpCache27) == null;
        } finally {
            File[] files = tmpCache27.listFiles();
            if (files != null) for (File f : files) f.delete();
            tmpCache27.delete();
        }

        // 27e. End-to-end VehicleCheck inspection report captures adapterInfo & supportedPids
        assert inspRep.adapterInfo.contains("ELM327") && !inspRep.supportedPids.isEmpty()
                : "Expected adapterInfo & supportedPids on live inspection: " + inspRep.adapterInfo + " / " + inspRep.supportedPids;
        assertValidPdf(inspRep.pdfBytes(), 1);

        // =========================================================================
        // 28. v1.3.1 Audit Regression Suite (#85–#96)
        // =========================================================================

        // 28a. #85: Multi-DTC module (35 DTCs with hints) + tall table row never overlap PDF footer (y >= 40) or clip off bottom
        List<EtacsDtc.Entry> manyDtcs = new ArrayList<>();
        String[] sampleCodes = {"P0401", "P0402", "P0234", "P0299", "P0087", "P0088", "P0404"};
        for (int i = 1; i <= 35; i++) {
            String code = sampleCodes[(i - 1) % sampleCodes.length];
            manyDtcs.add(new EtacsDtc.Entry(code, true, 0x89, "active", i, String.format(Locale.ROOT, "04%02X%02X", i, i)));
        }
        MultiEcuScan.Report heavyHealth = new MultiEcuScan.Report("2026-12-28 14:30:00 +0000", Arrays.asList(
                new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8", MultiEcuScan.Status.FAULT,
                        "", "35 fault codes", manyDtcs, false, "03=OK,07=OK,0A=OK"),
                new MultiEcuScan.ModuleResult("ETACS", "620", "504", MultiEcuScan.Status.OK,
                        "8637A644", "0 codes", Collections.emptyList())));
        InspectionReport.Report heavyRep = InspectionReport.Report.forHealthScan(
                InspectionReport.APP_VERSION, heavyHealth, "", "", "ELM327 v1.5 · 12.6 V");
        byte[] heavyPdf = heavyRep.pdfBytes();
        String heavyPdfText = assertValidPdf(heavyPdf, 2);
        assertPdfBodyWithinBounds(heavyPdf);
        for (int i = 1; i <= 35; i++) {
            String rawTag = String.format(Locale.ROOT, "[04%02X%02X]", i, i);
            assert heavyPdfText.contains(rawTag) : "35-DTC PDF missing " + rawTag;
        }
        // Also verify PdfReportWriter splits an artificially huge single table row cleanly across pages
        PdfReportWriter tallRowPdf = new PdfReportWriter();
        StringBuilder ninetyLines = new StringBuilder();
        for (int i = 1; i <= 90; i++) {
            if (i > 1) ninetyLines.append('\n');
            ninetyLines.append("TallCellLine #").append(i);
        }
        tallRowPdf.drawTableRow(new String[]{"Row", ninetyLines.toString()}, new float[]{120f, 395f}, false, false, -1, PdfReportWriter.TONE_NONE);
        byte[] tallRowBytes = tallRowPdf.build("Tall row test");
        String tallRowText = assertValidPdf(tallRowBytes, 2);
        assertPdfBodyWithinBounds(tallRowBytes);
        assert tallRowText.contains("TallCellLine #1") && tallRowText.contains("TallCellLine #90");

        // 28b. #86: PdfReportWriter.drawMonoBlock wraps Courier F3 strictly within box & A4 right margin (45 PIDs)
        StringBuilder pids45 = new StringBuilder();
        for (int i = 1; i <= 45; i++) {
            if (i > 1) pids45.append(", ");
            pids45.append(String.format(Locale.ROOT, "%02X", i));
        }
        InspectionReport.Report pid45Rep = new InspectionReport.Report(
                "2026-12-28 14:31:00 +0000", InspectionReport.APP_VERSION, null, fullHealth, null, fullSnap,
                6, 6, false, "", "ELM327 v1.5 · 12.5 V", pids45.toString());
        byte[] pid45Pdf = pid45Rep.pdfBytes();
        assertValidPdf(pid45Pdf, 1);
        assertPdfBodyWithinBounds(pid45Pdf);
        String pid45Raw = new String(pid45Pdf, StandardCharsets.ISO_8859_1);
        java.util.regex.Matcher f3Matcher = java.util.regex.Pattern.compile(
                "BT /F3 ([0-9.]+) Tf [0-9.]+ [0-9.]+ [0-9.]+ rg ([0-9.]+) ([0-9.]+) Td \\(([^)]*)\\) Tj ET").matcher(pid45Raw);
        int f3Count = 0;
        while (f3Matcher.find()) {
            f3Count++;
            float sz = Float.parseFloat(f3Matcher.group(1));
            float xPos = Float.parseFloat(f3Matcher.group(2));
            String literal = f3Matcher.group(4).replace("\\(", "(").replace("\\)", ")").replace("\\\\", "\\");
            float endX = xPos + (literal.length() * sz * 0.60f);
            assert endX <= PdfReportWriter.MARGIN_X + PdfReportWriter.CONTENT_W
                    : "Courier F3 overflowed right box boundary: endX=" + endX + " line=" + literal;
        }
        assert f3Count >= 2 : "Expected 45 PIDs to wrap onto >=2 Courier lines, got " + f3Count;

        // 28c. #87: PDF status highlighting works on 3-column Readiness & Snapshot tables (READY=green, INCOMPLETE=amber)
        ObdReadiness.MonitorStatus mon87 = ObdReadiness.decodeMonitors("0007FFFF");
        ObdReadiness.Report rd87 = new ObdReadiness.Report("2026-12-28 14:32:00 +0000", "7E8", mon87, "", Collections.emptyList());
        InspectionReport.Report rep87 = new InspectionReport.Report(
                "2026-12-28 14:32:00 +0000", InspectionReport.APP_VERSION, null, fullHealth, rd87, fullSnap);
        String raw87 = new String(rep87.pdfBytes(), StandardCharsets.ISO_8859_1);
        assert raw87.contains("/F2 8.60 Tf 0.570 0.250 0.050 rg") && raw87.contains("(INCOMPLETE) Tj ET")
                : "Expected bold amber styling on INCOMPLETE readiness row";
        assert raw87.contains("0.570 0.250 0.050 rg") : "Expected amber warning color";
        String rawFull87 = new String(fullReport.pdfBytes(), StandardCharsets.ISO_8859_1);
        assert rawFull87.contains("/F2 8.60 Tf 0.040 0.360 0.270 rg") && rawFull87.contains("(READY) Tj ET")
                : "Expected bold green styling on READY readiness row";

        // 28d. #88: Single-ECU Mode.CODES report exports honestly as Engine OBD-II Trouble Codes (not Multi-ECU Health Scan)
        MultiEcuScan.Report singleEngine = new MultiEcuScan.Report("2026-12-28 14:33:00 +0000",
                Collections.singletonList(new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8",
                        MultiEcuScan.Status.OK, "", "No stored, pending, or permanent codes",
                        Collections.emptyList(), false, "03=OK,07=OK,0A=OK")));
        InspectionReport.Report singleEngineRep = InspectionReport.Report.forHealthScan(
                InspectionReport.APP_VERSION, singleEngine, "", "", "ELM327 v1.5 · 12.6 V");
        assert singleEngineRep.engineCodesOnly;
        assert singleEngineRep.suggestedFileName("20261228", ".pdf").startsWith("Diamond-EngineCodes-");
        assert singleEngineRep.text.contains("ENGINE OBD-II TROUBLE CODES REPORT")
                && !singleEngineRep.text.contains("MULTI-ECU HEALTH SCAN REPORT");
        assert singleEngineRep.markdown.contains("Engine OBD-II Trouble Codes Report")
                && !singleEngineRep.markdown.contains("Multi-ECU Health Scan Report");
        assert singleEngineRep.html.contains("Engine OBD-II Trouble Codes")
                && !singleEngineRep.html.contains("Multi-ECU Health Scan");
        String singleEnginePdf = assertValidPdf(singleEngineRep.pdfBytes(), 1);
        assert singleEnginePdf.contains("ENGINE OBD-II TROUBLE CODES")
                && singleEnginePdf.contains("Engine ECU (OBD-II) Trouble Codes")
                && !singleEnginePdf.toUpperCase(Locale.ROOT).contains("MULTI-ECU HEALTH SCAN");

        // 28e. #89: formatMarkdown escapes raw HTML, backslashes, pipes, and backticks per value
        MultiEcuScan.Report xssHealth = new MultiEcuScan.Report("2026-12-28 14:34:00 +0000", Arrays.asList(
                new MultiEcuScan.ModuleResult("Engine ECU (OBD-II)", "7E0", "7E8", MultiEcuScan.Status.ERROR,
                        "", "Bad <script>alert(1)</script> \\| *star* _us_ `tick` reply",
                        Collections.emptyList()),
                new MultiEcuScan.ModuleResult("ETACS", "620", "504", MultiEcuScan.Status.OK,
                        "8637A644", "0 codes", Collections.emptyList())));
        InspectionReport.Report xssRep = InspectionReport.Report.forHealthScan(
                InspectionReport.APP_VERSION, xssHealth, "", "", "<img src=x onerror=alert(1)>");
        assert !xssRep.markdown.contains("<script>") && !xssRep.markdown.contains("<img ")
                && xssRep.markdown.contains("&lt;script&gt;")
                && xssRep.markdown.contains("&lt;img src=x onerror=alert(1)&gt;")
                && xssRep.markdown.contains("\\\\\\|")
                && xssRep.markdown.contains("\\*star\\*")
                && xssRep.markdown.contains("\\_us\\_")
                && xssRep.markdown.contains("\\`tick\\`") : xssRep.markdown;

        // 28f. #90: RetainedDiagnostics.writePending* deletes stale file when subsequent write receives empty/null bytes
        File tmpCache90 = java.nio.file.Files.createTempDirectory("dc-cache-90").toFile();
        try {
            assert RetainedDiagnostics.writePendingPdf(tmpCache90, fullPdf);
            assert RetainedDiagnostics.readPendingPdf(tmpCache90) != null;
            assert !RetainedDiagnostics.writePendingPdf(tmpCache90, new byte[0]);
            assert RetainedDiagnostics.readPendingPdf(tmpCache90) == null : "Stale pending PDF was not cleared!";
        } finally {
            File[] files = tmpCache90.listFiles();
            if (files != null) for (File f : files) f.delete();
            tmpCache90.delete();
        }

        // 28g. #91: HTML, Markdown, and PDF include DTC raw 3-byte hex and status byte (0x89) matching plain text
        EtacsDtc.Entry udsEntry91 = new EtacsDtc.Entry("B121C", true, 0x89, "active", 0x11, "521C11");
        MultiEcuScan.Report health91 = new MultiEcuScan.Report("2026-12-28 14:35:00 +0000", Arrays.asList(
                new MultiEcuScan.ModuleResult("ETACS", "620", "504", MultiEcuScan.Status.FAULT,
                        "8637A644", "1 fault code", Collections.singletonList(udsEntry91)),
                new MultiEcuScan.ModuleResult("ABS / ASC", "784", "785", MultiEcuScan.Status.OK,
                        "", "0 codes", Collections.emptyList())));
        InspectionReport.Report rep91 = InspectionReport.Report.forHealthScan(
                InspectionReport.APP_VERSION, health91, "", "", "");
        String pdf91 = assertValidPdf(rep91.pdfBytes(), 1);
        for (String tok91 : new String[]{"B121C-11", "[521C11]", "0x89"}) {
            assert rep91.text.contains(tok91) : "Text missing " + tok91;
            assert rep91.markdown.contains(tok91) : "Markdown missing " + tok91;
            assert rep91.html.contains(tok91) : "HTML missing " + tok91;
            assert pdf91.contains(tok91) : "PDF missing " + tok91;
        }

        // 28h. #93: Shared APP_VERSION constant matches InspectionReport output
        assert InspectionReport.APP_VERSION.equals("1.5.1")
                && inspRep.appVersion.equals(InspectionReport.APP_VERSION);

        // 28i. #94: PDF and Markdown never label missing sensors or active warnings (11.9V, MIL ON) as OK
        // Simulated stationary INSPECTION_REPORT with bitmap 88180000 (01 MONITORS, 05 COOLANT, 0C RPM, 0D SPEED),
        // voltage 11.9V (voltageWarn + item.warn), coolant NO DATA, monitor 81084000 (MIL ON, 1 DTC, item.warn), ECU voltage unadvertised
        StringBuilder insp94 = new StringBuilder();
        insp94.append(PARK.replace("00180000", "88180000"));
        // Snapshot: ATRV=11.9V, 010C=0000, 0105=NO DATA, 010D=00, 0101=MIL ON 1 DTC (81084000)
        insp94.append("11.9V>7E804410C0000>NO DATA>7E803410D00>7E806410181084000>");
        // Step 2: Readiness + Freeze Frame none
        insp94.append("7E806410181084000>7E8054202000000>");
        // Step 3: Mode 09 (ATSH7E0, ATCRA7E8, ATCAF0 -> 0900 NO DATA -> 0902/04/06/08/0B NO DATA)
        insp94.append("OK>OK>OK>NO DATA>NO DATA>NO DATA>NO DATA>NO DATA>NO DATA>");
        // Step 4: Engine OBD (0101, 03, 07, 0A) + pre-scan stationary recheck (010C, 010D) + 10 CAN modules NO DATA + ATD
        insp94.append("7E806410181084000>7E8024300>7E8024700>7E8024A00>");
        insp94.append("7E804410C0000>7E803410D00>");
        insp94.append("OK>"); // ATST32
        for (int mi = 0; mi < 11; mi++) {
            insp94.append("OK>OK>OK>OK>NO DATA>"); // ATSH/ATCRA/ATCAF0/ATFCSD or probe NO DATA
        }
        insp94.append("OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>OK>");
        VehicleCheck check94 = new VehicleCheck(
                new ByteArrayInputStream(insp94.toString().getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        check94.run(Mode.INSPECTION_REPORT);
        InspectionReport.Report rep94 = check94.lastInspectionReport();
        assert rep94 != null && rep94.snapshot != null && rep94.snapshot.voltageWarn : "Expected voltageWarn on 11.9V";
        String md94 = rep94.markdown;
        String pdf94 = assertValidPdf(rep94.pdfBytes(), 1);
        assert md94.contains("| Adapter voltage | 11.9V | Warning |") : md94;
        assert md94.contains("| ECU voltage | Unavailable | Unavailable |") : md94;
        assert md94.contains("| Coolant | No data | No data |") : md94;
        assert md94.contains("| Engine monitor | MIL on, stored codes 1, compression ignition | Warning |") : md94;
        assert md94.contains("| Engine speed | 0 rpm | OK |") : "Normal control reading should be OK:\n" + md94;
        assert !pdf94.contains("(11.9V) Tj ET\nBT /F2 8.60 Tf 0.040 0.360 0.270 rg") : "11.9V must not be green OK in PDF";
        assert pdf94.contains("(Warning) Tj ET") && pdf94.contains("(Unavailable) Tj ET")
                && pdf94.contains("(No data) Tj ET") && pdf94.contains("(OK) Tj ET");

        // 28j. #95: Transport disconnects after snapshot retain all completed steps in partial InspectionReport with ZERO post-EOF commands
        // Case 1: Disconnect during Readiness (0101 EOF)
        String discReadinessIn = PARK.replace("00180000", "80180000")
                + "12.6V>7E804410C0000>7E803410D00>7E806410100080000>"; // snapshot complete, then EOF on Step 2 0101!
        ByteArrayOutputStream discRdOut = new ByteArrayOutputStream();
        VehicleCheck discRdCheck = new VehicleCheck(
                new ByteArrayInputStream(discReadinessIn.getBytes(StandardCharsets.US_ASCII)),
                discRdOut, text -> {}, () -> false);
        String discRdSum = discRdCheck.run(Mode.INSPECTION_REPORT);
        String discRdSent = new String(discRdOut.toByteArray(), StandardCharsets.US_ASCII);
        InspectionReport.Report discRdRep = discRdCheck.lastInspectionReport();
        assert discRdRep != null && discRdRep.partial && discRdRep.snapshot != null
                && discRdRep.readiness == null && discRdRep.vehicleInfo == null && discRdRep.health == null
                && discRdRep.interruptionReason.contains("0101")
                && discRdRep.text.contains("Emissions Readiness not run")
                && discRdSent.endsWith("0101\r") : "Expected EOF at 0101 with zero trailing commands: " + discRdSent + " / " + discRdSum;

        // Case 2: Disconnect at Mode 09 (0900 EOF after completed Readiness)
        String disc09In = PARK.replace("00180000", "80180000")
                + "12.6V>7E804410C0000>7E803410D00>7E806410100080000>"
                + "7E806410100080000>7E8054202000000>"
                + "OK>OK>OK>"; // ATSH7E0, ATCRA7E8, ATCAF0 -> then EOF on 0900!
        ByteArrayOutputStream disc09Out = new ByteArrayOutputStream();
        VehicleCheck disc09Check = new VehicleCheck(
                new ByteArrayInputStream(disc09In.getBytes(StandardCharsets.US_ASCII)),
                disc09Out, text -> {}, () -> false);
        disc09Check.run(Mode.INSPECTION_REPORT);
        String disc09Sent = new String(disc09Out.toByteArray(), StandardCharsets.US_ASCII);
        InspectionReport.Report disc09Rep = disc09Check.lastInspectionReport();
        assert disc09Rep != null && disc09Rep.partial && disc09Rep.snapshot != null
                && disc09Rep.readiness != null && disc09Rep.vehicleInfo == null && disc09Rep.health == null
                && disc09Rep.interruptionReason.contains("0900")
                && disc09Sent.endsWith("0900\r") : "Expected EOF at 0900 with zero trailing commands: " + disc09Sent;

        // Case 3: Disconnect at Engine 0101 (after completed Mode 09)
        String discEngIn = PARK.replace("00180000", "80180000")
                + "12.6V>7E804410C0000>7E803410D00>7E806410100080000>"
                + "7E806410100080000>7E8054202000000>"
                + "OK>OK>OK>"
                + singleFrameFor("7E8", "49000154200000") + ">"
                + framesFor("7E8", vin09Hex) + ">"
                + framesFor("7E8", calIdHex) + ">"
                + singleFrameFor("7E8", cvn09Hex) + ">"
                + framesFor("7E8", ipt09BHex) + ">"; // Mode 09 complete -> then EOF on Engine 0101!
        ByteArrayOutputStream discEngOut = new ByteArrayOutputStream();
        VehicleCheck discEngCheck = new VehicleCheck(
                new ByteArrayInputStream(discEngIn.getBytes(StandardCharsets.US_ASCII)),
                discEngOut, text -> {}, () -> false);
        discEngCheck.run(Mode.INSPECTION_REPORT);
        String discEngSent = new String(discEngOut.toByteArray(), StandardCharsets.US_ASCII);
        InspectionReport.Report discEngRep = discEngCheck.lastInspectionReport();
        assert discEngRep != null && discEngRep.partial && discEngRep.snapshot != null
                && discEngRep.readiness != null && discEngRep.vehicleInfo != null && discEngRep.health == null
                && discEngRep.interruptionReason.contains("0101")
                && discEngSent.endsWith("0101\r") : "Expected EOF at Engine 0101 with zero trailing commands: " + discEngSent;

        // 28k. #96: Health scan qualifies Mode 07/0A NO DATA as incomplete while keeping UNSUPPORTED distinct & preserving faults
        StringBuilder canSilentTail = new StringBuilder("OK>"); // ATAL
        for (MultiEcuScan.ModuleSpec spec : MultiEcuScan.MODULES) {
            canSilentTail.append("OK>OK>OK>OK>OK>OK>OK>NO DATA>"); // configureChannel (7) + 1092
            if (spec.altTxId != null && spec.altRxId != null) {
                canSilentTail.append("OK>OK>OK>OK>OK>OK>OK>NO DATA>"); // alt configureChannel (7) + 1092
            }
        }
        canSilentTail.append("OK>"); // final ATD

        // 28k(i): 03=OK, 07=NO DATA, 0A=NO DATA -> incomplete + partial!
        String hsNoDataIn = PARK + "7E8024300>NO DATA>NO DATA>" + canSilentTail;
        VehicleCheck hsNoData = new VehicleCheck(
                new ByteArrayInputStream(hsNoDataIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String hsNoDataSum = hsNoData.run(Mode.HEALTH_SCAN);
        MultiEcuScan.Report hsNoDataHr = hsNoData.lastHealthReport();
        InspectionReport.Report hsNoDataExp = InspectionReport.Report.forHealthScan(
                InspectionReport.APP_VERSION, hsNoDataHr, "", "", "ELM327 v1.5");
        assert hsNoDataHr != null && hsNoDataHr.incomplete
                && hsNoDataHr.headline().contains("OBD 07/0A unavailable")
                && !hsNoDataSum.contains("Read-only scan complete")
                && hsNoDataExp.partial && hsNoDataExp.markdown.contains("**Partial**") : hsNoDataSum + "\n" + hsNoDataExp.markdown;

        // 28k(ii): 03=OK, 07=UNSUPPORTED (7F0711), 0A=UNSUPPORTED (7F0A11) -> complete (not partial)!
        String hsUnsupIn = PARK + "7E8024300>" + singleFrameFor("7E8", "7F0711") + ">" + singleFrameFor("7E8", "7F0A11") + ">" + canSilentTail;
        VehicleCheck hsUnsup = new VehicleCheck(
                new ByteArrayInputStream(hsUnsupIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String hsUnsupSum = hsUnsup.run(Mode.HEALTH_SCAN);
        MultiEcuScan.Report hsUnsupHr = hsUnsup.lastHealthReport();
        InspectionReport.Report hsUnsupExp = InspectionReport.Report.forHealthScan(
                InspectionReport.APP_VERSION, hsUnsupHr, "", "", "ELM327 v1.5");
        assert hsUnsupHr != null && !hsUnsupHr.incomplete
                && hsUnsupSum.contains("Read-only scan complete")
                && !hsUnsupExp.partial : hsUnsupSum + "\n" + hsUnsupExp.text;

        // 28k(iii): 03=OK (P0401), 07=NO DATA, 0A=OK -> preserves P0401 AND marks OBD 07 unavailable + partial!
        String hsMixedIn = PARK + "7E80443010401>NO DATA>7E8024A00>" + canSilentTail;
        VehicleCheck hsMixed = new VehicleCheck(
                new ByteArrayInputStream(hsMixedIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        String hsMixedSum = hsMixed.run(Mode.HEALTH_SCAN);
        MultiEcuScan.Report hsMixedHr = hsMixed.lastHealthReport();
        InspectionReport.Report hsMixedExp = InspectionReport.Report.forHealthScan(
                InspectionReport.APP_VERSION, hsMixedHr, "", "", "ELM327 v1.5");
        assert hsMixedHr != null && hsMixedHr.incomplete && hsMixedHr.totalDtcs == 1
                && hsMixedHr.modules.get(0).dtcs.get(0).code.equals("P0401")
                && hsMixedHr.headline().contains("OBD 07 unavailable")
                && !hsMixedSum.contains("Read-only scan complete")
                && hsMixedExp.partial : hsMixedSum;

        // 28k(iv): 03=OK, 07=OK, 0A=NO DATA -> marks OBD 0A unavailable + partial!
        String hs0aIn = PARK + "7E8024300>7E8024700>NO DATA>" + canSilentTail;
        VehicleCheck hs0a = new VehicleCheck(
                new ByteArrayInputStream(hs0aIn.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false);
        hs0a.run(Mode.HEALTH_SCAN);
        assert hs0a.lastHealthReport() != null && hs0a.lastHealthReport().incomplete
                && hs0a.lastHealthReport().headline().contains("OBD 0A unavailable");

        // =========================================================================
        // 29. v1.4.0 Continuous Trip Recorder, GPS Telemetry Fusion & Trip Reports
        // =========================================================================

        // 29a. Extended Mode 01 PIDs (TIMING_ADV, FUEL_LEVEL, CATALYST_S2, AMBIENT_TEMP, OIL_TEMP, FUEL_RATE)
        assert Parameter.TIMING_ADV.decode("90").equals("8.0°") : Parameter.TIMING_ADV.decode("90");
        assert Parameter.FUEL_LEVEL.decode("80").equals("50.2%") : Parameter.FUEL_LEVEL.decode("80");
        assert Parameter.CATALYST_S2.decode("1900").equals("600.0 °C") : Parameter.CATALYST_S2.decode("1900");
        assert Parameter.AMBIENT_TEMP.decode("3C").equals("20 °C") : Parameter.AMBIENT_TEMP.decode("3C");
        assert Parameter.OIL_TEMP.decode("82").equals("90 °C") : Parameter.OIL_TEMP.decode("82");
        assert Parameter.FUEL_RATE.decode("0078").equals("6.00 L/h") : Parameter.FUEL_RATE.decode("0078");

        // 29b. TripRecorder analytics: GPS distance + jump/jitter rejection, elevation hysteresis,
        //      speedo vs GPS offset, fuel consumption (01 5E & MAF diesel), zones/bands, alert cooldown & compaction
        long t0 = 1766920000000L;
        TripRecorder rec = new TripRecorder(t0, "2026-12-28 11:00:00 +0000", InspectionReport.APP_VERSION);
        rec.setMetadata("ELM327 v1.5 · 14.2V", "ETACS 8637A644", "JMBXNGA2WCZ999888", "01 05 0B 0C 0D 10 33 5E", true);
        rec.setStartMilSummary("MIL off, stored codes 0, compression ignition");
        rec.setEndMilSummary("MIL off, stored codes 0, compression ignition");

        // Build 12 samples over 66 seconds: idle -> city -> rural -> highway + elevation climb/descent + overboost alert + GPS jump filter
        double[] lats = {59.32930, 59.32931, 59.33020, 59.33150, 59.33320, 59.33550, 59.33820, 59.34120, 59.34420, 59.34720, 59.35020, 59.35320};
        double[] lons = {18.06860, 18.06861, 18.06860, 18.06860, 18.06860, 18.06860, 18.06860, 18.06860, 18.06860, 18.06860, 18.06860, 18.06860};
        double[] alts = {20.0, 21.0, 26.0, 35.0, 48.0, 62.0, 58.0, 52.0, 45.0, 40.0, 36.0, 35.0};
        double[] obdSpds = {0, 0, 32, 48, 66, 84, 105, 108, 104, 82, 54, 0};
        double[] gpsSpds = {0, 0, 30, 45, 62, 80, 100, 103, 99, 78, 52, 0};
        int[] rpms = {820, 820, 1650, 1950, 2250, 2500, 3150, 3200, 3050, 2350, 1800, 810};
        int[] boosts = {4, 5, 45, 78, 110, 145, 190, 188, 120, 85, 40, 3};

        for (int i = 0; i < lats.length; i++) {
            long tsMs = t0 + i * 6000L;
            List<VehicleCheck.TelemetryItem> items = Arrays.asList(
                    new VehicleCheck.TelemetryItem("Adapter voltage", "14.2V", "Power", false),
                    new VehicleCheck.TelemetryItem("Vehicle speed", ((int) obdSpds[i]) + " km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Engine speed", rpms[i] + " rpm", "Engine", false),
                    new VehicleCheck.TelemetryItem("Coolant", (75 + i * 2) + " °C", "Engine", false),
                    new VehicleCheck.TelemetryItem("Boost (gauge)", "+" + boosts[i] + " kPa (+0.00 bar)", "Air & Turbo", boosts[i] >= 180),
                    new VehicleCheck.TelemetryItem("Engine fuel rate", "6.00 L/h", "Fuel & Emissions", false)
            );
            TripRecorder.GpsFix gps = new TripRecorder.GpsFix(
                    tsMs, lats[i], lons[i], alts[i], true, gpsSpds[i], true, 0f, true, 5f, true, "gps");
            rec.record(tsMs, "2026-12-28 11:00:" + String.format(Locale.ROOT, "%02d", (i * 6) % 60) + " +0000", items, gps);
        }
        // Inject an unrealistic 50 km GPS teleport jump -> must be rejected by Haversine jump filter!
        rec.record(t0 + 70_000L, "2026-12-28 11:01:10 +0000",
                Collections.singletonList(new VehicleCheck.TelemetryItem("Vehicle speed", "0 km/h", "Engine", false)),
                new TripRecorder.GpsFix(t0 + 70_000L, 59.95000, 18.06860, 35.0, true, 0.0, true, 0f, false, 5f, true, "gps"));

        TripRecorder.TripSummary tripSum = rec.buildSummary("Stopped by user", t0 + 70_000L, "2026-12-28 11:01:10 +0000");
        assert tripSum.totalSamples == 13 && tripSum.gpsFixCount == 12 : "samples=" + tripSum.totalSamples + " gps=" + tripSum.gpsFixCount;
        assert tripSum.maskedVin.contains("***") && !tripSum.maskedVin.contains("JMBXNGA2WCZ999888") : tripSum.maskedVin;
        assert tripSum.gpsDistanceKm > 2.0 && tripSum.gpsDistanceKm < 4.0 : "Jump filter failed: gpsKm=" + tripSum.gpsDistanceKm;
        assert tripSum.obdDistanceKm > 0.5 && tripSum.maxSpeedKmh >= 108.0 : "obdKm=" + tripSum.obdDistanceKm;
        assert tripSum.hasSpeedoOffset && tripSum.speedoOffsetPct > 3.0 && tripSum.speedoOffsetPct < 8.0 : "speedoOffset=" + tripSum.speedoOffsetPct;
        assert tripSum.hasAltitude && tripSum.elevationGainM > 35.0 && tripSum.elevationLossM > 20.0
                && tripSum.minAltitudeM == 20.0 && tripSum.maxAltitudeM == 62.0 : "elev=" + tripSum.elevationGainM + "/" + tripSum.elevationLossM;
        assert tripSum.estimatedFuelLiters > 0.08 && tripSum.fuelSource.equals("ECU Fuel Rate (01 5E)") : tripSum.fuelSource;
        assert tripSum.speedZoneMs[0] > 0 && tripSum.speedZoneMs[1] > 0 && tripSum.speedZoneMs[2] > 0 && tripSum.speedZoneMs[3] > 0;
        assert tripSum.rpmBandMs[0] > 0 && tripSum.rpmBandMs[1] > 0 && tripSum.rpmBandMs[2] > 0 && tripSum.rpmBandMs[3] > 0;
        // Overboost at i=6 (+190 kPa) and i=7 (+188 kPa, 6 s later) must deduplicate to 1 episode via 30 s cooldown!
        int boostAlertCount = 0;
        for (TripRecorder.AlertEvent ae : tripSum.alertEvents) {
            if ("Boost (gauge)".equals(ae.sensor)) boostAlertCount++;
        }
        assert boostAlertCount == 1 : "Expected 1 deduplicated boost alert, got " + boostAlertCount;

        // MAF diesel fuel estimation fallback (when 01 5E is absent)
        TripRecorder mafRec = new TripRecorder(t0, "2026-12-28 11:05:00 +0000", InspectionReport.APP_VERSION);
        mafRec.setMetadata("ELM327", "ASX", "", "0C 0D 10", true);
        List<VehicleCheck.TelemetryItem> mafItems = Arrays.asList(
                new VehicleCheck.TelemetryItem("Vehicle speed", "80 km/h", "Engine", false),
                new VehicleCheck.TelemetryItem("Air mass flow", "30.00 g/s", "Air & Turbo", false));
        for (int i = 0; i <= 60; i++) {
            mafRec.record(t0 + i * 10_000L, "2026-12-28 11:05:00 +0000", mafItems, null);
        }
        TripRecorder.TripSummary mafSum = mafRec.buildSummary("Stopped", t0 + 600_000L, "2026-12-28 11:15:00 +0000");
        assert mafSum.fuelSource.contains("MAF (diesel") && mafSum.estimatedFuelLiters > 0.90 && mafSum.estimatedFuelLiters < 1.10 : mafSum.fuelSource + " / " + mafSum.estimatedFuelLiters;

        // Memory-safe compaction beyond MAX_RETAINED_SAMPLES preserves totalSamples and exact peaks
        TripRecorder bigRec = new TripRecorder(t0, "2026-12-28 11:10:00 +0000", InspectionReport.APP_VERSION);
        List<VehicleCheck.TelemetryItem> steady = Collections.singletonList(new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false));
        for (int i = 0; i < TripRecorder.MAX_RETAINED_SAMPLES + 50; i++) {
            bigRec.record(t0 + i * 100L, "ts", steady, null);
        }
        TripRecorder.TripSummary bigSum = bigRec.buildSummary("Done", t0 + 2_000_000L, "end");
        assert bigSum.totalSamples == TripRecorder.MAX_RETAINED_SAMPLES + 50
                && bigSum.samples.size() <= TripRecorder.MAX_RETAINED_SAMPLES : "compaction size=" + bigSum.samples.size();

        // Local Trip Vault (.dctrip) save / list / load / delete round-trip + zero raw VIN persisted
        File tmpTrips = java.nio.file.Files.createTempDirectory("dc-trip-vault").toFile();
        try {
            File savedTripFile = TripRecorder.saveToDirectory(tmpTrips, tripSum);
            assert savedTripFile != null && savedTripFile.isFile() && savedTripFile.getName().endsWith(".dctrip");
            String rawDctrip = new String(java.nio.file.Files.readAllBytes(savedTripFile.toPath()), StandardCharsets.UTF_8);
            assert rawDctrip.startsWith("#DCTRIP-3\n") && !rawDctrip.contains("JMBXNGA2WCZ999888") : "Raw VIN leaked into .dctrip";

            List<TripRecorder.SavedTripEntry> vaultList = TripRecorder.listSaved(tmpTrips);
            assert vaultList.size() == 1 && vaultList.get(0).totalSamples == 13 && vaultList.get(0).gpsFixCount == 12;

            TripRecorder.TripSummary reloaded = TripRecorder.loadFromFile(savedTripFile);
            assert reloaded != null
                    && reloaded.totalSamples == tripSum.totalSamples
                    && reloaded.gpsFixCount == tripSum.gpsFixCount
                    && Math.abs(reloaded.distanceKm - tripSum.distanceKm) < 0.01
                    && reloaded.alertEvents.size() == tripSum.alertEvents.size()
                    && reloaded.channels.size() == tripSum.channels.size()
                    && reloaded.samples.size() == tripSum.samples.size()
                    && reloaded.hasGpsTrack();

            assert TripRecorder.deleteTrip(savedTripFile) && TripRecorder.listSaved(tmpTrips).isEmpty();
        } finally {
            File[] rem = tmpTrips.listFiles();
            if (rem != null) for (File rf : rem) rf.delete();
            tmpTrips.delete();
        }

        // 29c. End-to-end VehicleCheck(Mode.TRIP_RECORD):
        //      (i) Fast/slow two-tier polling + Boost derivation + AS&G 0 RPM immunity + 10s Ignition-OFF auto-stop
        //      boostInit advertises: 05 (Coolant, slow), 0B (MAP, fast), 0C (RPM, fast), 0D (Speed, fast), 33 (Baro, slow)
        //      Cycle 1 (t=0, pollSlow=true): ATRV, fast(0C,0D,0B), slow(05,33) -> Boost derived!
        //      Cycle 2 (t=2s, AS&G stop at traffic light: 0 RPM, 0 km/h, MAP=100kPa -> NOT silent, must keep recording!)
        //      Cycle 3 (t=4s, driving again: 2000 rpm, 50 km/h, MAP=150kPa)
        //      Cycles 4..6 (t=6s, 11.5s, 17s -> ALL fast PIDs return NO DATA / CAN ERROR, spanning 11s >= 10s & 3 silent cycles -> AUTO-STOP!)
        final long[] tripClockMs = {t0};
        final int[] tripCycleStep = {0};
        String tripStream = boostInit
                // Cycle 1 (pollSlow=true): ATRV, fast(0C=1500rpm, 0D=40km/h, 0B=150kPa), slow(05=85C, 33=100kPa)
                + "14.1V>7E804410C1770>7E803410D28>7E803410B96>7E80341057D>7E803413364>"
                // Cycle 2 (AS&G 0 RPM, 0 km/h, pollSlow=false): fast(0C=0rpm, 0D=0km/h, 0B=100kPa)
                + "7E804410C0000>7E803410D00>7E803410B64>"
                // Cycle 3 (driving again, pollSlow=false): fast(0C=2000rpm, 0D=50km/h, 0B=160kPa)
                + "7E804410C1F40>7E803410D32>7E803410BA0>"
                // Cycle 4 (ignition turned OFF -> t=6s polls ATRV first, then silent cycle 1: fast x3 + slow probe x1):
                + "12.4V>NO DATA>NO DATA>NO DATA>NO DATA>"
                // Cycle 5 (silent cycle 2 at t0+11.5s, 5.5s silent: fast x3 + slow probe x1):
                + "CAN ERROR>NO DATA>NO DATA>NO DATA>"
                // Cycle 6 (silent cycle 3 at t0+17s, 11s silent >= 10s -> AUTO-STOP!: fast x3 + slow probe x1):
                + "NO DATA>NO DATA>NO DATA>NO DATA>"
                + "OK>"; // final ATD
        List<TripRecorder.LiveState> tripLiveStates = new ArrayList<>();
        VehicleCheck tripCheck = new VehicleCheck(
                new ByteArrayInputStream(tripStream.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false, null, ms -> {
            // Advance fake clock deterministically on each inter-cycle sleep
            int s = tripCycleStep[0]++;
            if (s < 3) tripClockMs[0] += 2000L; // cycles 1->2->3->4 (t=0, 2s, 4s, 6s)
            else tripClockMs[0] += 5500L;       // silence cycles (t=6s -> 11.5s -> 17s => 11s elapsed >= 10s)
        });
        tripCheck.setClock(() -> tripClockMs[0]);
        tripCheck.setTripProfile("ASX 1.8 DI-D", "JMBXNGA2WCZ112233");
        tripCheck.setGpsProvider(() -> new TripRecorder.GpsFix(
                tripClockMs[0], 59.330 + tripCycleStep[0] * 0.001, 18.068, 30.0, true, 45.0, true, 0f, false, 6f, true, "gps"));
        tripCheck.setTripListener(tripLiveStates::add);
        String tripMsg = tripCheck.run(Mode.TRIP_RECORD);
        TripRecorder.TripSummary autoStopSum = tripCheck.lastTripSummary();
        assert autoStopSum != null
                && autoStopSum.totalSamples == 3
                && autoStopSum.stopReason.contains("Ignition OFF detected")
                && autoStopSum.channels.containsKey("Boost (gauge)")
                && Math.abs(autoStopSum.channels.get("Boost (gauge)").max - 60.0) < 0.1
                && Math.abs(autoStopSum.channels.get("Engine speed").min - 0.0) < 0.1 // AS&G 0 RPM captured!
                && tripLiveStates.size() == 3
                && tripMsg.contains("Ignition OFF detected") : tripMsg;

        // 29c(ii). Mid-trip Bluetooth disconnect (EOF / IOException) preserves all prior samples cleanly!
        String dropStream = boostInit
                + "14.0V>7E804410C1388>7E803410D1E>7E803410B8C>7E803410578>7E803413364>"; // 1 sample then EOF!
        VehicleCheck dropCheck = new VehicleCheck(
                new ByteArrayInputStream(dropStream.getBytes(StandardCharsets.US_ASCII)),
                new ByteArrayOutputStream(), text -> {}, () -> false, null, NO_SLEEP);
        dropCheck.run(Mode.TRIP_RECORD);
        assert dropCheck.lastTripSummary() != null
                && dropCheck.lastTripSummary().totalSamples == 1
                && dropCheck.lastTripSummary().stopReason.contains("Bluetooth connection lost");

        // 29d. TripSessionHost background execution + GPS fusion + auto-save + RetainedDiagnostics 10-arg + GPX cache
        File hostTripsDir = java.nio.file.Files.createTempDirectory("dc-trip-host").toFile();
        try {
            final TripSessionHost.Completion[] hostDone = {null};
            final java.util.concurrent.CountDownLatch hostLatch = new java.util.concurrent.CountDownLatch(1);
            TripSessionHost tripHost = new TripSessionHost();
            WriteSessionHost.Transport fakeTripTr = new WriteSessionHost.Transport() {
                @Override public void connect() {
                    tripHost.updateGpsFix(new TripRecorder.GpsFix(System.currentTimeMillis(), 59.331, 18.069, 25.0, true, 30.0, true, 0f, false, 5f, true, "gps"));
                }
                @Override public InputStream input() {
                    return new ByteArrayInputStream(dropStream.getBytes(StandardCharsets.US_ASCII));
                }
                @Override public OutputStream output() { return new ByteArrayOutputStream(); }
                @Override public void settle(InputStream in) {}
                @Override public void close() {}
            };
            boolean startedHost = tripHost.start(fakeTripTr, hostTripsDir, "Host Car", "JMBXNGA2WCZ555666", new TripSessionHost.Listener() {
                @Override public void onTripStatus(String text) {}
                @Override public void onTripProgress(TripRecorder.LiveState state, String summary) {}
                @Override public void onTripCompleted(TripSessionHost.Completion completion) {
                    hostDone[0] = completion;
                    hostLatch.countDown();
                }
            });
            assert startedHost && hostLatch.await(5, java.util.concurrent.TimeUnit.SECONDS);
            assert hostDone[0] != null && hostDone[0].summary != null && hostDone[0].savedFile != null
                    && hostDone[0].savedFile.isFile()
                    && hostDone[0].persisted && !hostDone[0].saveFailed
                    && hostDone[0].summary.gpsFixCount >= 1
                    && !tripHost.isRunning();

            // RetainedDiagnostics 10-arg + PENDING_GPX_FILE
            long tok10 = retained.save(hr, rd, tf, dieselLog, vi, batRep, fullProf, inspRep, assistRep, tripSum);
            RetainedDiagnostics.Snapshot snap10 = retained.restore(tok10);
            assert snap10 != null && snap10.tripSummary == tripSum;
            byte[] gpxSample = "<gpx/>".getBytes(StandardCharsets.UTF_8);
            assert RetainedDiagnostics.writePendingGpx(hostTripsDir, gpxSample);
            assert Arrays.equals(RetainedDiagnostics.readPendingGpx(hostTripsDir), gpxSample);
            RetainedDiagnostics.clearPendingGpx(hostTripsDir);
            assert RetainedDiagnostics.readPendingGpx(hostTripsDir) == null;
        } finally {
            File[] rem = hostTripsDir.listFiles();
            if (rem != null) for (File rf : rem) rf.delete();
            hostTripsDir.delete();
        }

        // 29e. All 5 TripReport export formats (HTML5, Vector PDF 1.4, Markdown, CSV, GPX 1.1) + XSS & VIN masking
        // Create an adversarial trip with XSS payloads in profileKey / adapterInfo to verify escaping across all formats
        TripRecorder xssTripRec = new TripRecorder(t0, "2026-12-28 11:20:00 +0000", InspectionReport.APP_VERSION);
        xssTripRec.setMetadata("</script><img src=x onerror=alert(1)>", "ASX | <script>evil()</script>", "JMBXNGA2WCZ777888", "0B 0C 0D", true);
        xssTripRec.record(t0, "2026-12-28 11:20:00 +0000",
                Arrays.asList(new VehicleCheck.TelemetryItem("Vehicle speed", "40 km/h", "Engine", false),
                        new VehicleCheck.TelemetryItem("Engine speed", "1800 rpm", "Engine", false),
                        new VehicleCheck.TelemetryItem("Boost (gauge)", "+80 kPa (+0.80 bar)", "Air & Turbo", false)),
                new TripRecorder.GpsFix(t0, 59.330, 18.068, 22.0, true, 39.0, true, 0f, true, 4f, true, "gps"));
        xssTripRec.record(t0 + 5000L, "2026-12-28 11:20:05 +0000",
                Arrays.asList(new VehicleCheck.TelemetryItem("Vehicle speed", "80 km/h", "Engine", false),
                        new VehicleCheck.TelemetryItem("Engine speed", "2400 rpm", "Engine", false),
                        new VehicleCheck.TelemetryItem("Boost (gauge)", "+140 kPa (+1.40 bar)", "Air & Turbo", false)),
                new TripRecorder.GpsFix(t0 + 5000L, 59.332, 18.070, 30.0, true, 78.0, true, 0f, true, 4f, true, "gps"));
        TripRecorder.TripSummary xssTrip = xssTripRec.buildSummary("Stopped", t0 + 5000L, "2026-12-28 11:20:05 +0000");

        // (1) Vector PDF 1.4 Trip Report (with route heatmaps, vector charts, speed zones, alert log, all-sensor table)
        byte[] tripPdfBytes = TripReport.pdfBytes(tripSum);
        String tripPdfRaw = assertValidPdf(tripPdfBytes, 2);
        assertPdfBodyWithinBounds(tripPdfBytes);
        String tripPdfText = extractPdfText(tripPdfBytes);
        assert tripPdfText.contains("CONTINUOUS TRIP TELEMETRY REPORT")
                && tripPdfText.contains("2. GPS Route Heatmaps")
                && tripPdfText.contains("Route Heatmap")
                && tripPdfText.contains("3. Driving Breakdown & Telemetry Charts")
                && tripPdfText.contains("Threshold Alert Events (1)")
                && tripPdfText.contains("Complete All-Sensor Readings")
                && !tripPdfText.contains("~43.") // Teleport jump excluded from map bounding box!
                && !tripPdfRaw.contains("JMBXNGA2WCZ999888") : tripPdfText;

        // (2) Interactive HTML5 Trip Report (map, heatmaps, OSM toggle, charts, scrubber, XSS-hardened)
        String tripHtml = new String(TripReport.htmlBytes(tripSum), StandardCharsets.UTF_8);
        assert tripHtml.startsWith("<!doctype html>")
                && tripHtml.contains("const TRIP =")
                && tripHtml.contains("tile.openstreetmap.org")
                && tripHtml.contains("mapCanvas")
                && tripHtml.contains("scrub")
                && tripHtml.contains("Boost (gauge)")
                && !tripHtml.contains("JMBXNGA2WCZ999888");
        String xssTripHtml = new String(TripReport.htmlBytes(xssTrip), StandardCharsets.UTF_8);
        assert !xssTripHtml.contains("<script>evil()</script>")
                && !xssTripHtml.contains("<img src=x onerror=alert(1)>")
                && !xssTripHtml.contains("JMBXNGA2WCZ777888") : "HTML XSS or VIN leak detected";

        // (3) Markdown Trip Report
        String tripMd = new String(TripReport.markdownBytes(tripSum), StandardCharsets.UTF_8);
        assert tripMd.contains("# Diamond Controller — Trip Telemetry Report")
                && tripMd.contains("## Driving Breakdown")
                && tripMd.contains("## Threshold Alert Events")
                && tripMd.contains("## All Discovered Sensor Readings")
                && !tripMd.contains("JMBXNGA2WCZ999888") : tripMd;
        String xssTripMd = new String(TripReport.markdownBytes(xssTrip), StandardCharsets.UTF_8);
        assert !xssTripMd.contains("JMBXNGA2WCZ777888") && xssTripMd.contains("\\|");

        // (4) Merged OBD + GPS CSV
        String tripCsv = new String(TripReport.csvBytes(tripSum), StandardCharsets.UTF_8);
        assert tripCsv.startsWith("sample,elapsed_s,timestamp,lat,lon,altitude_m,gps_speed_kmh,gps_accuracy_m,")
                && tripCsv.contains(",alerts\n")
                && tripCsv.contains("59.329300,18.068600")
                && tripCsv.contains("Boost (gauge)")
                && !tripCsv.contains("JMBXNGA2WCZ999888") : tripCsv;

        // (5) Standard GPX 1.1 Track with OBD telemetry extensions
        String tripGpx = new String(TripReport.gpxBytes(tripSum), StandardCharsets.UTF_8);
        assert tripGpx.contains("<gpx version=\"1.1\"")
                && tripGpx.contains("<trkpt lat=\"59.329300\" lon=\"18.068600\">")
                && tripGpx.contains("<ele>20.00</ele>")
                && tripGpx.contains("<dc:obd_speed_kmh>")
                && tripGpx.contains("<dc:boost_kpa>")
                && !tripGpx.contains("59.950000") // Teleport spike excluded from GPX!
                && !tripGpx.contains("JMBXNGA2WCZ999888") : tripGpx;

        runV140AuditTests(t0, boostInit, dropStream, tripSum, tripPdfText, tripHtml);
        runV141CalibrationAndMapTests(t0, tripSum);
        runV141AuditTests(t0);
        runV150FeatureTests(t0);
        runV150AuditTests(t0);
        runV151TripBundleTests(t0);
        runV151AuditTests(t0);
        runV151PostMergeAuditTests(t0);
        System.out.println("All Phase 1, Phase 2, v1.1.2, v1.2.0 (#28-#69), v1.3.0 features, v1.3 audit (#71-#81), v1.3.1 reports & audit (#85-#96), v1.4.0 Trip Recorder + audit (#97-#122), v1.4.1 calibrations, map & audit (#125-#150), v1.5.0 features + audit (#151-#171), v1.5.1 Trip Report ZIP bundle, and v1.5.1 full audit (#173-#261) checks passed");
    }

    // ========================================================================================================
    // 30. v1.4.0 Audit Regression Suite (#97-#122)
    // ========================================================================================================
    private static void runV140AuditTests(long t0, String boostInit, String dropStream,
                                          TripRecorder.TripSummary tripSum,
                                          String tripPdfText, String tripHtml) throws Exception {

        // 30a (#97). TripSessionHost must NOT report "Trip saved" when vault directory write fails,
        //           and must preserve in-memory summary + set persisted=false, saveFailed=true.
        File blockerFile = java.nio.file.Files.createTempFile("dc-not-a-dir", ".tmp").toFile();
        try {
            final TripSessionHost.Completion[] failDone = {null};
            final java.util.concurrent.CountDownLatch failLatch = new java.util.concurrent.CountDownLatch(1);
            TripSessionHost failHost = new TripSessionHost();
            WriteSessionHost.Transport tr97 = new WriteSessionHost.Transport() {
                @Override public void connect() {}
                @Override public InputStream input() {
                    return new ByteArrayInputStream(dropStream.getBytes(StandardCharsets.US_ASCII));
                }
                @Override public OutputStream output() { return new ByteArrayOutputStream(); }
                @Override public void settle(InputStream in) {}
                @Override public void close() {}
            };
            assert failHost.start(tr97, blockerFile, "ASX", "", new TripSessionHost.Listener() {
                @Override public void onTripStatus(String text) {}
                @Override public void onTripProgress(TripRecorder.LiveState state, String summary) {}
                @Override public void onTripCompleted(TripSessionHost.Completion c) {
                    failDone[0] = c;
                    failLatch.countDown();
                }
            });
            assert failLatch.await(5, java.util.concurrent.TimeUnit.SECONDS);
            assert failDone[0] != null
                    && failDone[0].summary != null && failDone[0].summary.totalSamples == 1
                    && failDone[0].savedFile == null
                    && !failDone[0].persisted
                    && failDone[0].saveFailed
                    && !failDone[0].message.contains("Trip saved")
                    && failDone[0].message.contains("UNSAVED") : failDone[0].message;

            // Zero-sample run: persisted=false, saveFailed=false (nothing to save)
            final TripSessionHost.Completion[] zeroDone = {null};
            final java.util.concurrent.CountDownLatch zeroLatch = new java.util.concurrent.CountDownLatch(1);
            TripSessionHost zeroHost = new TripSessionHost();
            WriteSessionHost.Transport trZero = new WriteSessionHost.Transport() {
                @Override public void connect() {}
                @Override public InputStream input() {
                    return new ByteArrayInputStream(boostInit.getBytes(StandardCharsets.US_ASCII));
                }
                @Override public OutputStream output() { return new ByteArrayOutputStream(); }
                @Override public void settle(InputStream in) {}
                @Override public void close() {}
            };
            assert zeroHost.start(trZero, blockerFile, "ASX", "", new TripSessionHost.Listener() {
                @Override public void onTripStatus(String text) {}
                @Override public void onTripProgress(TripRecorder.LiveState state, String summary) {}
                @Override public void onTripCompleted(TripSessionHost.Completion c) {
                    zeroDone[0] = c;
                    zeroLatch.countDown();
                }
            });
            assert zeroLatch.await(5, java.util.concurrent.TimeUnit.SECONDS);
            assert zeroDone[0] != null && !zeroDone[0].persisted && !zeroDone[0].saveFailed;
        } finally {
            blockerFile.delete();
        }

        // 30b (#98). Missing adapter prompt ('>') stalls mid-trip or startup -> watchdog closes transport once,
        //           preserves completed samples, never sends ATD while prompt missing, and auto-saves!
        File dir98 = java.nio.file.Files.createTempDirectory("dc-stall-98").toFile();
        try {
            final java.util.concurrent.atomic.AtomicInteger closeCount = new java.util.concurrent.atomic.AtomicInteger(0);
            final ByteArrayOutputStream tx98 = new ByteArrayOutputStream();
            final byte[] prefix98 = (boostInit
                    + "14.1V>7E804410C1388>7E803410D1E>7E803410B8C>7E803410578>7E803413364>"
                    + "7E804410C1388").getBytes(StandardCharsets.US_ASCII); // missing '>' on cycle 2!
            final java.util.concurrent.CountDownLatch unblock98 = new java.util.concurrent.CountDownLatch(1);
            final InputStream blockingIn = new InputStream() {
                int pos = 0;
                @Override public int read() throws IOException {
                    if (pos < prefix98.length) return prefix98[pos++] & 0xFF;
                    try { unblock98.await(); } catch (InterruptedException e) { throw new IOException("interrupted"); }
                    throw new IOException("socket closed by watchdog");
                }
            };
            WriteSessionHost.Transport stallTr = new WriteSessionHost.Transport() {
                @Override public void connect() {}
                @Override public InputStream input() { return blockingIn; }
                @Override public OutputStream output() { return tx98; }
                @Override public void settle(InputStream in) {}
                @Override public void close() {
                    closeCount.incrementAndGet();
                    unblock98.countDown();
                }
            };
            final TripSessionHost.Completion[] done98 = {null};
            final java.util.concurrent.CountDownLatch latch98 = new java.util.concurrent.CountDownLatch(1);
            TripSessionHost host98 = new TripSessionHost();
            host98.setExchangeTimeoutMs(200L);
            assert host98.start(stallTr, dir98, "Stall Car", "", new TripSessionHost.Listener() {
                @Override public void onTripStatus(String text) {}
                @Override public void onTripProgress(TripRecorder.LiveState state, String summary) {}
                @Override public void onTripCompleted(TripSessionHost.Completion c) {
                    done98[0] = c;
                    latch98.countDown();
                }
            });
            assert latch98.await(5, java.util.concurrent.TimeUnit.SECONDS) : "Watchdog did not unblock stalled trip";
            String sent98 = new String(tx98.toByteArray(), StandardCharsets.US_ASCII);
            assert done98[0] != null
                    && done98[0].summary != null
                    && done98[0].summary.totalSamples == 1
                    && done98[0].persisted && done98[0].savedFile != null && done98[0].savedFile.isFile()
                    && done98[0].summary.stopReason.toLowerCase(Locale.ROOT).contains("timeout")
                    && !sent98.endsWith("ATD\r")
                    && !host98.isRunning() : "stopReason=" + (done98[0] == null ? "null" : done98[0].summary.stopReason) + " sent=" + sent98;
            assert closeCount.get() >= 1 && closeCount.get() <= 2;

            // Delayed valid reply (80ms < 600ms watchdog) completes normally without false timeout
            final byte[] slowValid = (boostInit
                    + "14.1V>7E804410C1388>7E803410D1E>7E803410B8C>7E803410578>7E803413364>").getBytes(StandardCharsets.US_ASCII);
            final InputStream delayedIn = new InputStream() {
                int pos = 0;
                boolean slept = false;
                @Override public int read() throws IOException {
                    if (!slept && pos == boostInit.length()) {
                        slept = true;
                        try { Thread.sleep(80L); } catch (InterruptedException ignored) {}
                    }
                    return pos < slowValid.length ? (slowValid[pos++] & 0xFF) : -1;
                }
            };
            final TripSessionHost.Completion[] doneDelayed = {null};
            final java.util.concurrent.CountDownLatch latchDelayed = new java.util.concurrent.CountDownLatch(1);
            host98.setExchangeTimeoutMs(600L);
            assert host98.start(new WriteSessionHost.Transport() {
                @Override public void connect() {}
                @Override public InputStream input() { return delayedIn; }
                @Override public OutputStream output() { return new ByteArrayOutputStream(); }
                @Override public void settle(InputStream in) {}
                @Override public void close() {}
            }, dir98, "Delayed Car", "", new TripSessionHost.Listener() {
                @Override public void onTripStatus(String text) {}
                @Override public void onTripProgress(TripRecorder.LiveState state, String summary) {}
                @Override public void onTripCompleted(TripSessionHost.Completion c) {
                    doneDelayed[0] = c;
                    latchDelayed.countDown();
                }
            });
            assert latchDelayed.await(5, java.util.concurrent.TimeUnit.SECONDS);
            assert doneDelayed[0] != null && doneDelayed[0].summary != null
                    && doneDelayed[0].summary.totalSamples == 1
                    && !doneDelayed[0].summary.stopReason.toLowerCase(Locale.ROOT).contains("timeout");
        } finally {
            File[] rem = dir98.listFiles();
            if (rem != null) for (File rf : rem) rf.delete();
            dir98.delete();
        }

        // 30c (#99). Sustained continuous alerts & alternating alerts must NEVER bypass MAX_RETAINED_SAMPLES (12,000)
        {
            TripRecorder alertRec = new TripRecorder(t0, "2026-12-28 12:00:00 +0000", InspectionReport.APP_VERSION);
            List<VehicleCheck.TelemetryItem> hotDpf = Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "90 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Catalyst temp, bank 1 sensor 1", "560.0 °C", "Emissions", false));
            List<VehicleCheck.TelemetryItem> highCoolant = Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "90 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Coolant", "110 °C", "Engine", true));
            for (int i = 0; i < 25_000; i++) {
                // First 15k continuous INFO (DPF regen), next 10k alternating INFO/WARN
                List<VehicleCheck.TelemetryItem> cur = (i < 15_000 || (i % 2 == 0)) ? hotDpf : highCoolant;
                alertRec.record(t0 + i * 250L, "ts", cur, null);
                if ((i % 2000) == 1999) {
                    TripRecorder.TripSummary mid = alertRec.buildSummary("mid", t0 + i * 250L, "mid");
                    assert mid.samples.size() <= TripRecorder.MAX_RETAINED_SAMPLES
                            : "Bypassed sample cap at i=" + i + ": " + mid.samples.size();
                }
            }
            TripRecorder.TripSummary s99 = alertRec.buildSummary("Done", t0 + 25_000L * 250L, "end");
            assert s99.totalSamples == 25_000
                    && s99.compacted
                    && s99.samples.size() <= TripRecorder.MAX_RETAINED_SAMPLES
                    && s99.alertEvents.size() <= 200 : "99 failed: samples=" + s99.samples.size() + " alerts=" + s99.alertEvents.size();
        }

        // 30d (#100). Failed sensor refreshes must NOT keep stale coolant/baro/boost/speed/RPM readings active!
        {
            // Serial repro: Cycle 1 returns Coolant 110°C & Baro 100kPa; cycles 2..13 spaced 5s apart return NO DATA for 0105 & 0133;
            // cycle 14 recovers Coolant 85°C & Baro 101kPa -> Coolant count=2 (110 + 85), alerts=1 (NOT repeated!), Boost absent during Baro drop, recovered on cycle 14!
            final long[] clk100 = {t0};
            StringBuilder sb100 = new StringBuilder(boostInit);
            // Cycle 1 (pollSlow=true): ATRV, 0C=2000, 0D=60, 0B=150, 05=110°C(0x96), 33=100kPa(0x64)
            sb100.append("14.1V>7E804410C1F40>7E803410D3C>7E803410B96>7E803410596>7E803413364>");
            // Cycles 2..13 (each +5s so pollSlow=true every cycle): ATRV ok, 0C/0D/0B ok, 05=NO DATA, 33=NO DATA
            for (int c = 0; c < 12; c++) {
                sb100.append("14.1V>7E804410C1F40>7E803410D3C>7E803410B96>NO DATA>NO DATA>");
            }
            // Cycle 14 (+5s, recovery): 05=85°C(0x7D), 33=101kPa(0x65)
            sb100.append("14.1V>7E804410C1F40>7E803410D3C>7E803410B96>7E80341057D>7E803413365>");
            VehicleCheck vc100 = new VehicleCheck(
                    new ByteArrayInputStream(sb100.toString().getBytes(StandardCharsets.US_ASCII)),
                    new ByteArrayOutputStream(), s -> {}, () -> false, null, ms -> clk100[0] += 5000L);
            vc100.setClock(() -> clk100[0]);
            vc100.run(Mode.TRIP_RECORD);
            TripRecorder.TripSummary sum100 = vc100.lastTripSummary();
            assert sum100 != null && sum100.totalSamples == 14 : "total=" + (sum100 == null ? -1 : sum100.totalSamples);
            assert sum100.channels.get("Coolant").count == 2 : "Stale coolant carried over! count=" + sum100.channels.get("Coolant").count;
            assert sum100.channels.get("Barometer").count == 2 : "Stale baro carried over! count=" + sum100.channels.get("Barometer").count;
            assert sum100.channels.get("Boost (gauge)").count == 2 : "Stale boost derived from stale baro! count=" + sum100.channels.get("Boost (gauge)").count;
            assert sum100.alertEvents.size() == 1 : "Stale coolant re-triggered alerts! alerts=" + sum100.alertEvents.size();

            // Recorder side: load-only frames after 60 km/h / 2400 rpm must add 0s to moving/speed-zone/RPM bands
            TripRecorder r100 = new TripRecorder(t0, "2026-12-28 12:10:00 +0000", InspectionReport.APP_VERSION);
            r100.record(t0, "t0", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Engine speed", "2400 rpm", "Engine", false)), null);
            List<VehicleCheck.TelemetryItem> loadOnly = Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Engine load", "40.0%", "Engine", false));
            for (int i = 1; i <= 10; i++) {
                r100.record(t0 + i * 2000L, "t" + i, loadOnly, null);
            }
            TripRecorder.TripSummary sLoadOnly = r100.buildSummary("Done", t0 + 20_000L, "end");
            assert sLoadOnly.movingTimeMs == 0L && sLoadOnly.obdDistanceKm == 0.0
                    && sLoadOnly.speedZoneMs[1] == 0L && sLoadOnly.rpmBandMs[1] == 0L
                    : "Stale speed/RPM leaked into zones: moving=" + sLoadOnly.movingTimeMs + " dist=" + sLoadOnly.obdDistanceKm;
        }

        // 30e (#101). GPS dropout must fuse OBD fallback distance per interval without understating distance or double-counting tunnel chords!
        {
            // Scenario A: 61 samples at 60 km/h & 6 L/h (1s apart = 60s = 1.00 km, 0.10 L -> 10.0 L/100 km).
            // GPS present for first 12s (0.20 km), then drops out for 48s (0.80 km via OBD).
            TripRecorder r101 = new TripRecorder(t0, "2026-12-28 12:20:00 +0000", InspectionReport.APP_VERSION);
            List<VehicleCheck.TelemetryItem> drive60 = Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Engine fuel rate", "6.00 L/h", "Fuel", false));
            // 1 degree lat ~= 111.32 km -> 60 km/h = 16.6667 m/s ~= 0.00014972 deg/s
            for (int i = 0; i <= 60; i++) {
                long ts = t0 + i * 1000L;
                TripRecorder.GpsFix g = (i <= 12)
                        ? new TripRecorder.GpsFix(ts, 59.3000 + i * 0.00014972, 18.0686, 20.0, true, 60.0, true, 0f, false, 5f, true, "gps")
                        : null;
                r101.record(ts, "t" + i, drive60, g);
            }
            TripRecorder.TripSummary s101 = r101.buildSummary("Done", t0 + 60_000L, "end");
            assert s101.distanceKm > 0.95 && s101.distanceKm < 1.05 : "GPS dropout understated distance: " + s101.distanceKm;
            assert s101.avgSpeedKmh > 57.0 && s101.avgSpeedKmh < 63.0 : "avgSpeed=" + s101.avgSpeedKmh;
            assert s101.avgFuelL100Km > 9.5 && s101.avgFuelL100Km < 10.5 : "Inflated L/100km: " + s101.avgFuelL100Km;
            assert s101.distanceSource.contains("Hybrid") : s101.distanceSource;

            // Scenario B: Tunnel recovery — GPS active 0..10s, dropped 11..50s (OBD integrates 40s), GPS resumes 51..60s at exact exit position.
            // Must NOT double-count the 40s tunnel chord on top of OBD distance!
            TripRecorder tunnelRec = new TripRecorder(t0, "2026-12-28 12:25:00 +0000", InspectionReport.APP_VERSION);
            for (int i = 0; i <= 60; i++) {
                long ts = t0 + i * 1000L;
                TripRecorder.GpsFix g = (i <= 10 || i >= 51)
                        ? new TripRecorder.GpsFix(ts, 59.3000 + i * 0.00014972, 18.0686, 20.0, true, 60.0, true, 0f, false, 5f, true, "gps")
                        : null;
                tunnelRec.record(ts, "t" + i, drive60, g);
            }
            TripRecorder.TripSummary sTunnel = tunnelRec.buildSummary("Done", t0 + 60_000L, "end");
            assert sTunnel.distanceKm > 0.95 && sTunnel.distanceKm < 1.06 : "Tunnel chord double-counted! dist=" + sTunnel.distanceKm;
        }

        // 30f (#102, #121). Truncated .dctrip files, same-second filename collision, and #CHANNELS meta pollution
        File dir102 = java.nio.file.Files.createTempDirectory("dc-vault-102").toFile();
        try {
            // Same-second collision -> second save must create -2.dctrip (no overwrite!)
            File f1 = TripRecorder.saveToDirectory(dir102, tripSum);
            File f2 = TripRecorder.saveToDirectory(dir102, tripSum);
            assert f1 != null && f2 != null && !f1.getName().equals(f2.getName())
                    && f2.getName().endsWith("-2.dctrip") && f1.isFile() && f2.isFile()
                    : "Collision overwrite: f1=" + f1 + " f2=" + f2;

            // Truncated before #SAMPLES -> unlisted and loadFromFile returns null
            String fullRaw = new String(java.nio.file.Files.readAllBytes(f1.toPath()), StandardCharsets.UTF_8);
            int chIdx = fullRaw.indexOf("#CHANNELS\n");
            int sampIdx = fullRaw.indexOf("#SAMPLES");
            assert chIdx > 0 && sampIdx > chIdx;
            File headerTrunc = new File(dir102, "trip-header-trunc.dctrip");
            java.nio.file.Files.write(headerTrunc.toPath(), fullRaw.substring(0, chIdx + 20).getBytes(StandardCharsets.UTF_8));
            assert TripRecorder.loadFromFile(headerTrunc) == null : "Header-truncated file must return null";

            // Truncated mid-#SAMPLES (missing #END footer and trailing samples) -> flagged truncated=true, complete=false!
            int sampHeaderEnd = fullRaw.indexOf('\n', sampIdx);
            int midSampleEnd = fullRaw.indexOf('\n', sampHeaderEnd + 1);
            File midTrunc = new File(dir102, "trip-mid-trunc.dctrip");
            java.nio.file.Files.write(midTrunc.toPath(), fullRaw.substring(0, midSampleEnd + 1).getBytes(StandardCharsets.UTF_8));
            TripRecorder.TripSummary loadedTrunc = TripRecorder.loadFromFile(midTrunc);
            assert loadedTrunc != null && loadedTrunc.truncated : "Mid-sample truncated trip must be flagged truncated";

            List<TripRecorder.SavedTripEntry> entries102 = TripRecorder.listSaved(dir102);
            boolean sawHeaderTrunc = false, sawMidTrunc = false;
            for (TripRecorder.SavedTripEntry e : entries102) {
                if (e.fileName.equals("trip-header-trunc.dctrip")) sawHeaderTrunc = true;
                if (e.fileName.equals("trip-mid-trunc.dctrip")) {
                    sawMidTrunc = true;
                    assert e.truncated && !e.complete : "SavedTripEntry must mark mid-truncated trip";
                }
            }
            assert !sawHeaderTrunc && sawMidTrunc : "Header-truncated must be hidden; mid-truncated must be marked";

            // #121: Verify #CHANNELS row with a key colliding with a metadata key (e.g., "profileKey") never corrupts meta
            String polluted = fullRaw.replace("#CHANNELS\n", "#CHANNELS\nprofileKey\tunit\t1\t0\t0\t0\t0\n");
            File pollFile = new File(dir102, "trip-polluted-hdr.dctrip");
            java.nio.file.Files.write(pollFile.toPath(), polluted.getBytes(StandardCharsets.UTF_8));
            List<TripRecorder.SavedTripEntry> listPoll = TripRecorder.listSaved(dir102);
            for (TripRecorder.SavedTripEntry e : listPoll) {
                if (e.fileName.equals("trip-polluted-hdr.dctrip")) {
                    assert !e.profileKey.equals("unit") : "#CHANNELS polluted meta.profileKey!";
                }
            }
        } finally {
            File[] rem = dir102.listFiles();
            if (rem != null) for (File rf : rem) rf.delete();
            dir102.delete();
        }

        // 30g (#103). Explicit ECU negative responses (7F 01 xx) & malformed replies must NEVER report "Ignition OFF detected"
        {
            // 3 cycles of 7E8037F0112 (subfunction/PID not supported) across 3 fast PIDs
            final long[] clk103 = {t0};
            String refusedStream = boostInit
                    + "14.1V>7E8037F0112>7E8037F0112>7E8037F0112>7E8037F0112>7E8037F0112>"
                    + "14.1V>7E8037F0112>7E8037F0112>7E8037F0112>7E8037F0112>7E8037F0112>"
                    + "14.1V>7E8037F0112>7E8037F0112>7E8037F0112>7E8037F0112>7E8037F0112>"
                    + "OK>";
            VehicleCheck vc103 = new VehicleCheck(
                    new ByteArrayInputStream(refusedStream.getBytes(StandardCharsets.US_ASCII)),
                    new ByteArrayOutputStream(), s -> {}, () -> false, null, ms -> clk103[0] += 5000L);
            vc103.setClock(() -> clk103[0]);
            String msg103 = vc103.run(Mode.TRIP_RECORD);
            assert msg103.contains("ECU declined") && !msg103.contains("Ignition OFF")
                    : "7F 01 12 misclassified as ignition off: " + msg103;
            assert vc103.lastTripSummary() != null
                    && vc103.lastTripSummary().stopReason.contains("ECU declined")
                    && !vc103.lastTripSummary().stopReason.contains("Ignition OFF");

            // Malformed non-OBD frames
            String garbageStream = boostInit
                    + "14.1V>GARBAGE>GARBAGE>GARBAGE>GARBAGE>GARBAGE>"
                    + "14.1V>GARBAGE>GARBAGE>GARBAGE>GARBAGE>GARBAGE>"
                    + "14.1V>GARBAGE>GARBAGE>GARBAGE>GARBAGE>GARBAGE>"
                    + "OK>";
            VehicleCheck vcGarbage = new VehicleCheck(
                    new ByteArrayInputStream(garbageStream.getBytes(StandardCharsets.US_ASCII)),
                    new ByteArrayOutputStream(), s -> {}, () -> false, null, NO_SLEEP);
            String msgGarbage = vcGarbage.run(Mode.TRIP_RECORD);
            assert msgGarbage.contains("Unexpected OBD reply") && !msgGarbage.contains("Ignition OFF") : msgGarbage;
        }

        // 30h (#104). Reusing a single GPS fix across samples must NOT create a GPS track or speedo offset,
        //           and back-to-back TripSessionHost trips must clear previous trip's GPS fix.
        {
            TripRecorder r104 = new TripRecorder(t0, "2026-12-28 12:30:00 +0000", InspectionReport.APP_VERSION);
            TripRecorder.GpsFix singleFix = new TripRecorder.GpsFix(t0, 59.330, 18.068, 25.0, true, 50.0, true, 0f, false, 5f, true, "gps");
            List<VehicleCheck.TelemetryItem> spd55 = Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "55 km/h", "Engine", false));
            for (int i = 0; i < 6; i++) {
                r104.record(t0 + i * 1000L, "t" + i, spd55, singleFix);
            }
            // Stale GPS fix (>15s old) must be rejected completely
            TripRecorder.GpsFix staleFix = new TripRecorder.GpsFix(t0 - 20_000L, 59.331, 18.069, 25.0, true, 50.0, true, 0f, false, 5f, true, "gps");
            r104.record(t0 + 6000L, "t6", spd55, staleFix);

            TripRecorder.TripSummary s104 = r104.buildSummary("Done", t0 + 6000L, "end");
            assert s104.gpsFixCount == 1 : "Reused GPS fix overcounted: " + s104.gpsFixCount;
            assert !s104.hasGpsTrack() : "Single GPS fix must not form a GPS track";
            assert !s104.hasSpeedoOffset : "Reused GPS fix must not compute speedo offset";
            String gpx104 = new String(TripReport.gpxBytes(s104), StandardCharsets.UTF_8);
            int trkptCount = gpx104.split("<trkpt ").length - 1;
            assert trkptCount == 1 : "Expected 1 <trkpt> for 1 unique GPS fix, got " + trkptCount;

            // Back-to-back TripSessionHost runs: Trip 1 gets GPS, Trip 2 gets NO GPS -> Trip 2 must have gpsFixCount == 0
            File dir104 = java.nio.file.Files.createTempDirectory("dc-gps-104").toFile();
            try {
                TripSessionHost host104 = new TripSessionHost();
                for (int run = 1; run <= 2; run++) {
                    final int runNo = run;
                    final TripSessionHost.Completion[] res = {null};
                    final java.util.concurrent.CountDownLatch l = new java.util.concurrent.CountDownLatch(1);
                    assert host104.start(new WriteSessionHost.Transport() {
                        @Override public void connect() {
                            if (runNo == 1) {
                                host104.updateGpsFix(new TripRecorder.GpsFix(System.currentTimeMillis(), 59.331, 18.069, 25.0, true, 30.0, true, 0f, false, 5f, true, "gps"));
                            }
                        }
                        @Override public InputStream input() { return new ByteArrayInputStream(dropStream.getBytes(StandardCharsets.US_ASCII)); }
                        @Override public OutputStream output() { return new ByteArrayOutputStream(); }
                        @Override public void settle(InputStream in) {}
                        @Override public void close() {}
                    }, dir104, "Car", "", new TripSessionHost.Listener() {
                        @Override public void onTripStatus(String text) {}
                        @Override public void onTripProgress(TripRecorder.LiveState state, String summary) {}
                        @Override public void onTripCompleted(TripSessionHost.Completion c) { res[0] = c; l.countDown(); }
                    });
                    assert l.await(5, java.util.concurrent.TimeUnit.SECONDS);
                    if (runNo == 1) assert res[0].summary.gpsFixCount == 1;
                    else assert res[0].summary.gpsFixCount == 0 : "Stale GPS leaked from trip 1 into trip 2!";
                }
            } finally {
                File[] rem = dir104.listFiles();
                if (rem != null) for (File rf : rem) rf.delete();
                dir104.delete();
            }
        }

        // 30i (#105). Spark-ignition vehicle with PID 23 (direct-injection petrol) must NOT use diesel MAF formula!
        {
            // Bitmap 0100=80090001 (01 monitor, 0D speed, 10 MAF, 20 next), 0120=20000000 (23 rail pressure)
            // Fast tier: SPEED (0D), FLOW (10). Slow tier: MONITORS (01), RAIL (23).
            String gdiInit = "ELM327 v1.5>OBDII>AUTO>14.0V>OK>OK>OK>OK>OK>OK>6>"
                    + "7E806410080090001>"
                    + "7E806412020000000>";
            // Spark ignition: 41 01 00 00 40 00 (byte B bit 3 == 0 -> spark)
            // Compression ignition: 41 01 00 08 40 00 (byte B bit 3 == 1 -> compression)
            // 10 intervals of 10s (100s total) at 80 km/h (0x50) and MAF = 30.00 g/s (0x0BB8)
            StringBuilder sparkSb = new StringBuilder(gdiInit);
            StringBuilder dieselSb = new StringBuilder(gdiInit);
            StringBuilder unknownSb = new StringBuilder(gdiInit);
            for (int c = 0; c <= 10; c++) {
                // Every 10s pollSlow=true -> ATRV, fast(0D, 10, 23), slow(01)
                sparkSb.append("14.0V>7E803410D50>7E80441100BB8>7E80441230FA0>7E806410100004000>");
                dieselSb.append("14.0V>7E803410D50>7E80441100BB8>7E80441230FA0>7E806410100084000>");
                unknownSb.append("14.0V>7E803410D50>7E80441100BB8>7E80441230FA0>NO DATA>");
            }
            final long[] cSpark = {t0}, cDiesel = {t0}, cUnk = {t0};
            VehicleCheck vcSpark = new VehicleCheck(new ByteArrayInputStream(sparkSb.toString().getBytes(StandardCharsets.US_ASCII)),
                    new ByteArrayOutputStream(), s -> {}, () -> false, null, ms -> cSpark[0] += 10_000L);
            vcSpark.setClock(() -> cSpark[0]);
            vcSpark.run(Mode.TRIP_RECORD);

            VehicleCheck vcDiesel = new VehicleCheck(new ByteArrayInputStream(dieselSb.toString().getBytes(StandardCharsets.US_ASCII)),
                    new ByteArrayOutputStream(), s -> {}, () -> false, null, ms -> cDiesel[0] += 10_000L);
            vcDiesel.setClock(() -> cDiesel[0]);
            vcDiesel.run(Mode.TRIP_RECORD);

            VehicleCheck vcUnk = new VehicleCheck(new ByteArrayInputStream(unknownSb.toString().getBytes(StandardCharsets.US_ASCII)),
                    new ByteArrayOutputStream(), s -> {}, () -> false, null, ms -> cUnk[0] += 10_000L);
            vcUnk.setClock(() -> cUnk[0]);
            vcUnk.run(Mode.TRIP_RECORD);

            TripRecorder.TripSummary sSpark = vcSpark.lastTripSummary();
            TripRecorder.TripSummary sDiesel = vcDiesel.lastTripSummary();
            TripRecorder.TripSummary sUnk = vcUnk.lastTripSummary();
            // 30 g/s for 100s = 3000 g air:
            // Petrol (AFR 14.7, 745 g/L) -> 3000 / 14.7 / 745 = 0.2739 L
            // Diesel (AFR 22.0, 835 g/L) -> 3000 / 22.0 / 835 = 0.1633 L
            assert sSpark.fuelSource.contains("MAF (petrol") && !sSpark.fuelSource.contains("unknown") && !sSpark.fuelSource.contains("diesel")
                    && sSpark.estimatedFuelLiters > 0.25 && sSpark.estimatedFuelLiters < 0.30
                    : "Spark GDI used wrong fuel math: " + sSpark.fuelSource + " L=" + sSpark.estimatedFuelLiters;
            assert sDiesel.fuelSource.contains("MAF (diesel")
                    && sDiesel.estimatedFuelLiters > 0.14 && sDiesel.estimatedFuelLiters < 0.18
                    : "Diesel compression failed: " + sDiesel.fuelSource + " L=" + sDiesel.estimatedFuelLiters;
            assert sUnk.fuelSource.contains("unknown") && sUnk.fuelSource.contains("assumed")
                    : "Unknown fuel type must disclose assumption: " + sUnk.fuelSource;
        }

        // 30j (#106). Per-interval fuel integration: ECU 01 5E -> MAF fallback -> ECU 01 5E -> 0.0 L/h decel cut (NOT replaced by MAF!) -> complete dropout
        {
            TripRecorder r106 = new TripRecorder(t0, "2026-12-28 12:40:00 +0000", InspectionReport.APP_VERSION);
            r106.setMetadata("ELM327", "Test", "", "0D 10 5E", TripRecorder.FuelType.DIESEL, false);
            List<VehicleCheck.TelemetryItem> ecuRate6 = Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Engine fuel rate", "6.00 L/h", "Fuel", false));
            List<VehicleCheck.TelemetryItem> mafOnly = Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Air mass flow", "18.25 g/s", "Air & Turbo", false));
            List<VehicleCheck.TelemetryItem> decelCut = Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Engine fuel rate", "0.00 L/h", "Fuel", false),
                    new VehicleCheck.TelemetryItem("Air mass flow", "18.25 g/s", "Air & Turbo", false));
            // Anchor at t=0
            r106.record(t0, "t0", ecuRate6, null);
            // Phase 1 (6 x 10s = 60s): ECU fuel rate 6.00 L/h => 0.100 L
            for (int i = 1; i <= 6; i++) r106.record(t0 + i * 10_000L, "p1_" + i, ecuRate6, null);
            // Phase 2 (6 x 10s = 60s): ECU fuel rate drops out, MAF = 18.25 g/s (diesel: 18.25*60 / (22*835) = 0.0596 L)
            for (int i = 7; i <= 12; i++) r106.record(t0 + i * 10_000L, "p2_" + i, mafOnly, null);
            // Phase 3 (6 x 10s = 60s): Decel fuel cut — ECU fuel rate explicitly 0.00 L/h with MAF still 18.25 g/s -> MUST use 0.00 L/h (NOT MAF!)
            for (int i = 13; i <= 18; i++) r106.record(t0 + i * 10_000L, "p3_" + i, decelCut, null);
            TripRecorder.TripSummary s106 = r106.buildSummary("Done", t0 + 180_000L, "end");
            // Total expected: 0.100 + 0.0596 + 0.000 = 0.1596 L
            assert s106.estimatedFuelLiters > 0.15 && s106.estimatedFuelLiters < 0.17
                    : "Per-interval mixed fuel wrong: " + s106.estimatedFuelLiters;
            assert s106.fuelSource.contains("Mixed") : "Expected Mixed fuel source, got: " + s106.fuelSource;

            // Partial coverage (<50% of moving time has fuel data) must withhold misleading avgFuelL100Km
            TripRecorder rPartial = new TripRecorder(t0, "2026-12-28 12:45:00 +0000", InspectionReport.APP_VERSION);
            rPartial.record(t0, "t0", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Engine fuel rate", "6.00 L/h", "Fuel", false)), null);
            rPartial.record(t0 + 10_000L, "t1", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Engine fuel rate", "6.00 L/h", "Fuel", false)), null);
            for (int i = 2; i <= 10; i++) {
                rPartial.record(t0 + i * 10_000L, "t" + i, Collections.singletonList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false)), null);
            }
            TripRecorder.TripSummary sPartial = rPartial.buildSummary("Done", t0 + 100_000L, "end");
            assert sPartial.fuelCoveragePct < 50 && sPartial.avgFuelL100Km == 0.0
                    : "Partial fuel coverage should withhold avgFuelL100Km: cov=" + sPartial.fuelCoveragePct + " avg=" + sPartial.avgFuelL100Km;
        }

        // 30k (#107, #119, #122). Fuel rail (01 23) + Catalyst B1S1 (01 3C) + Catalyst B1S2 (01 3E) via serial path ->
        //                        vault round-trip -> PDF has all 3 charts distinctly + sequential sections + NO duplicate VIN + GPX has both DPF tags!
        File dir107 = java.nio.file.Files.createTempDirectory("dc-107").toFile();
        try {
            // 0100=00080001 (0D speed, 20 next), 0120=20000014 (23 rail = bit3=0x20000000, 3C cat1 = bit28=0x00000010, 3E cat2 = bit30=0x00000004)
            String dpfInit = "ELM327 v1.5>OBDII>AUTO>14.0V>OK>OK>OK>OK>OK>OK>6>"
                    + "7E806410000080001>"
                    + "7E806412020000014>";
            final long[] clk107 = {t0};
            final int[] step107 = {0};
            StringBuilder sb107 = new StringBuilder(dpfInit);
            // 4 cycles spaced 5s apart so slow PIDs (23, 3C, 3E) poll every cycle!
            // 23: rail 45000 kPa -> 4500 (0x1194); 3C: 320.0°C -> (320+40)*10=3600 (0x0E10); 3E: 305.0°C -> 3450 (0x0D7A)
            String[] railHex = {"1194", "1770", "1F40", "1388"};
            String[] c1Hex = {"0E10", "1388", "1770", "1194"};
            String[] c2Hex = {"0D7A", "12C0", "16A8", "10CC"};
            for (int i = 0; i < 4; i++) {
                sb107.append("14.0V>7E803410D50>7E8044123").append(railHex[i])
                     .append(">7E804413C").append(c1Hex[i])
                     .append(">7E804413E").append(c2Hex[i]).append(">");
            }
            VehicleCheck vc107 = new VehicleCheck(new ByteArrayInputStream(sb107.toString().getBytes(StandardCharsets.US_ASCII)),
                    new ByteArrayOutputStream(), s -> {}, () -> false, null, ms -> {
                step107[0]++;
                clk107[0] += 5000L;
            });
            vc107.setClock(() -> clk107[0]);
            // #119: profileKey already contains the masked VIN!
            vc107.setTripProfile("8637A644 · JMBXNGA6W12******", "JMBXNGA6W12******");
            vc107.setGpsProvider(() -> new TripRecorder.GpsFix(
                    clk107[0], 59.330 + step107[0] * 0.002, 18.068 + step107[0] * 0.002, 25.0, true, 80.0, true, 0f, false, 4f, true, "gps"));
            vc107.run(Mode.TRIP_RECORD);
            TripRecorder.TripSummary orig107 = vc107.lastTripSummary();
            assert orig107 != null && orig107.totalSamples == 4;
            File saved107 = TripRecorder.saveToDirectory(dir107, orig107);
            TripRecorder.TripSummary sum107 = TripRecorder.loadFromFile(saved107);
            assert sum107 != null && sum107.samples.size() == 4;

            // PDF must contain Fuel Rail + Catalyst B1S1 + Catalyst B1S2 charts, sequential sections, and NO duplicate VIN
            byte[] pdf107 = TripReport.pdfBytes(sum107);
            assertValidPdf(pdf107, 1);
            assertPdfBodyWithinBounds(pdf107);
            String pdfText107 = extractPdfText(pdf107);
            assert pdfText107.contains("Fuel rail")
                    && pdfText107.contains("Catalyst / DPF temp")
                    && pdfText107.contains("Catalyst / DPF temp, B1S2") : "Missing PDF charts (#107): " + pdfText107;
            // #119: masked VIN must appear at most once in vehicleHeaderLabel (no "JMBXNGA6W12****** (JMBXNGA6W12******)")
            assert !sum107.vehicleHeaderLabel().contains("JMBXNGA6W12****** (JMBXNGA6W12******)") : sum107.vehicleHeaderLabel();
            assert !pdfText107.contains("JMBXNGA6W12****** (JMBXNGA6W12******)");
            String html107 = new String(TripReport.htmlBytes(sum107), StandardCharsets.UTF_8);
            assert !html107.contains("JMBXNGA6W12****** (JMBXNGA6W12******)");
            String md107 = new String(TripReport.markdownBytes(sum107), StandardCharsets.UTF_8);
            assert !md107.contains("JMBXNGA6W12****** (JMBXNGA6W12******)");

            // #107: GPX must emit all 4 B1S1 <dc:dpf_temp_c> AND B1S2 <dc:dpf_temp_s2_c> readings!
            String gpx107 = new String(TripReport.gpxBytes(sum107), StandardCharsets.UTF_8);
            int dpf1Count = gpx107.split("<dc:dpf_temp_c>").length - 1;
            int dpf2Count = gpx107.split("<dc:dpf_temp_s2_c>").length - 1;
            assert dpf1Count == 4 && dpf2Count == 4 : "Expected 4 B1S1 & 4 B1S2 GPX tags, got " + dpf1Count + "/" + dpf2Count;

            // #122: PDF section numbering must be strictly sequential:
            //   - With alerts (sum107 has 1 DPF regen alert): 1., 2., 3., 4. Threshold Alert Events (1), 5. Complete All-Sensor Readings
            assert pdfText107.contains("1. Trip Summary & Analytics")
                    && pdfText107.contains("2. GPS Route Heatmaps")
                    && pdfText107.contains("3. Driving Breakdown & Telemetry Charts")
                    && pdfText107.contains("4. Threshold Alert Events (1)")
                    && pdfText107.contains("5. Complete All-Sensor Readings") : "Section numbering mismatch (with alerts): " + pdfText107;
            //   - Without alerts & without GPS (no-alert OBD-only): 1., 2., 3. Complete All-Sensor Readings (no gaps!)
            TripRecorder noAlertRec = new TripRecorder(t0, "2026-12-28 12:55:00 +0000", InspectionReport.APP_VERSION);
            noAlertRec.record(t0, "t0", Collections.singletonList(new VehicleCheck.TelemetryItem("Vehicle speed", "50 km/h", "Engine", false)), null);
            noAlertRec.record(t0 + 5000L, "t1", Collections.singletonList(new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false)), null);
            String noAlertPdfText = extractPdfText(TripReport.pdfBytes(noAlertRec.buildSummary("Done", t0 + 5000L, "end")));
            assert noAlertPdfText.contains("1. Trip Summary & Analytics")
                    && noAlertPdfText.contains("2. Driving Breakdown & Telemetry Charts")
                    && noAlertPdfText.contains("3. Complete All-Sensor Readings")
                    && !noAlertPdfText.contains("4. ") && !noAlertPdfText.contains("5. ") : "Section numbering skipped (no GPS, no alerts): " + noAlertPdfText;
            // And when alerts > 0 (tripSum has 1 alert + GPS), sections are 1., 2., 3., 4., 5.
            assert tripPdfText.contains("4. Threshold Alert Events (1)")
                    && tripPdfText.contains("5. Complete All-Sensor Readings") : tripPdfText;
        } finally {
            File[] rem = dir107.listFiles();
            if (rem != null) for (File rf : rem) rf.delete();
            dir107.delete();
        }

        // 30l (#108, #112, #120). HTML privacy-first OSM opt-in, time-based hover lookup, and peak marker including gpsPts[0]
        {
            assert tripHtml.contains("osmMode = false;")
                    && tripHtml.contains("tile.openstreetmap.org")
                    && tripHtml.contains("Offline vector map by default (zero external requests)")
                    && tripHtml.contains("function nearestIdxByTime(")
                    && tripHtml.contains("const v0=gpsPts[0].p.v[activeMetric];")
                    : "Missing HTML fixes (#108, #112, #120)";
        }

        // 30m (#113). Compacted trip CSV preserves original sample indices before & after .dctrip reload + marks thinned + #DCTRIP-1 backwards compat
        File dir113 = java.nio.file.Files.createTempDirectory("dc-113").toFile();
        try {
            TripRecorder r113 = new TripRecorder(t0, "2026-12-28 13:00:00 +0000", InspectionReport.APP_VERSION);
            for (int i = 0; i < 12_050; i++) {
                r113.record(t0 + i * 250L, "t" + i,
                        Collections.singletonList(new VehicleCheck.TelemetryItem("Vehicle speed", (40 + (i % 60)) + " km/h", "Engine", false)), null);
            }
            TripRecorder.TripSummary s113 = r113.buildSummary("Done", t0 + 12_050L * 250L, "end");
            assert s113.compacted && s113.totalSamples == 12_050 && s113.samples.size() <= TripRecorder.MAX_RETAINED_SAMPLES;
            String csvBefore = new String(TripReport.csvBytes(s113), StandardCharsets.UTF_8);
            File f113 = TripRecorder.saveToDirectory(dir113, s113);
            TripRecorder.TripSummary s113Reload = TripRecorder.loadFromFile(f113);
            assert s113Reload != null && s113Reload.compacted && s113Reload.samples.size() == s113.samples.size();
            String csvAfter = new String(TripReport.csvBytes(s113Reload), StandardCharsets.UTF_8);
            assert csvBefore.equals(csvAfter) : "CSV sample indices changed after .dctrip reload (#113)";
            assert csvBefore.contains(",sampling,alerts\n") && csvBefore.contains("thinned (");
            // Verify last sample row preserves original 1-based sample index 12050 (not compacted count!)
            assert csvAfter.contains("\n12050,") : "Original sample index 12050 not preserved in CSV";

            // Legacy #DCTRIP-1 file still loads cleanly
            String legacyV1 = "#DCTRIP-1\n"
                    + "version\t1.4.0\nprofileKey\tLegacy Car\nstartedMs\t" + t0 + "\nendedMs\t" + (t0 + 5000L) + "\n"
                    + "startedIso\t2026-12-28 13:00:00 +0000\nendedIso\t2026-12-28 13:00:05 +0000\n"
                    + "totalSamples\t2\n#CHANNELS\nVehicle speed\tkm/h\t2\t40\t60\t100\t60\n#ALERTS\n#SAMPLES\n"
                    + "0\t2026-12-28 13:00:00 +0000\t\t\t\t\t\t\t40.0\n"
                    + "5000\t2026-12-28 13:00:05 +0000\t\t\t\t\t\t\t60.0\n";
            File v1File = new File(dir113, "legacy-v1.dctrip");
            java.nio.file.Files.write(v1File.toPath(), legacyV1.getBytes(StandardCharsets.UTF_8));
            TripRecorder.TripSummary v1Loaded = TripRecorder.loadFromFile(v1File);
            assert v1Loaded != null && v1Loaded.samples.size() == 2 && !v1Loaded.truncated : "Legacy #DCTRIP-1 load failed";
        } finally {
            File[] rem = dir113.listFiles();
            if (rem != null) for (File rf : rem) rf.delete();
            dir113.delete();
        }

        // 30n (#114). Export cache rejects & deletes truncated 64-byte files & mismatched request codes across all 6 cache files
        File dir114 = java.nio.file.Files.createTempDirectory("dc-cache-114").toFile();
        try {
            byte[] validPayload = "COMPLETE_PAYLOAD_1234567890_ABCDEFGHIJKLMNOPQRSTUVWXYZ_0123456789_END".getBytes(StandardCharsets.UTF_8);
            assert RetainedDiagnostics.writePendingPdf(dir114, validPayload, 101);
            assert Arrays.equals(RetainedDiagnostics.readPendingPdf(dir114, 101), validPayload);
            // Request code mismatch rejected!
            assert RetainedDiagnostics.readPendingPdf(dir114, 999) == null : "Mismatched request code accepted";

            // Truncate each of the 6 cache files to 64 bytes -> readPending* MUST return null and delete the file!
            String[] cacheFiles = {
                    RetainedDiagnostics.PENDING_PDF_FILE, RetainedDiagnostics.PENDING_HTML_FILE,
                    RetainedDiagnostics.PENDING_MD_FILE, RetainedDiagnostics.PENDING_GPX_FILE,
                    RetainedDiagnostics.PENDING_CSV_FILE, RetainedDiagnostics.PENDING_UNAPPLIED_CUF_FILE
            };
            byte[] fullPdfPayload = new byte[200];
            Arrays.fill(fullPdfPayload, (byte) 'X');
            RetainedDiagnostics.writePendingPdf(dir114, fullPdfPayload, 101);
            RetainedDiagnostics.writePendingHtml(dir114, fullPdfPayload, 102);
            RetainedDiagnostics.writePendingMarkdown(dir114, fullPdfPayload, 103);
            RetainedDiagnostics.writePendingGpx(dir114, fullPdfPayload, 104);
            RetainedDiagnostics.writePendingCsv(dir114, fullPdfPayload, 105);
            RetainedDiagnostics.writePendingUnappliedCuf(dir114, fullPdfPayload, 106);
            for (String cf : cacheFiles) {
                File f = new File(dir114, cf);
                byte[] orig = java.nio.file.Files.readAllBytes(f.toPath());
                java.nio.file.Files.write(f.toPath(), Arrays.copyOf(orig, 64));
            }
            assert RetainedDiagnostics.readPendingPdf(dir114, 101) == null && !new File(dir114, RetainedDiagnostics.PENDING_PDF_FILE).exists();
            assert RetainedDiagnostics.readPendingHtml(dir114, 102) == null && !new File(dir114, RetainedDiagnostics.PENDING_HTML_FILE).exists();
            assert RetainedDiagnostics.readPendingMarkdown(dir114, 103) == null && !new File(dir114, RetainedDiagnostics.PENDING_MD_FILE).exists();
            assert RetainedDiagnostics.readPendingGpx(dir114, 104) == null && !new File(dir114, RetainedDiagnostics.PENDING_GPX_FILE).exists();
            assert RetainedDiagnostics.readPendingCsv(dir114, 105) == null && !new File(dir114, RetainedDiagnostics.PENDING_CSV_FILE).exists();
            assert RetainedDiagnostics.readPendingUnappliedCuf(dir114, 106) == null && !new File(dir114, RetainedDiagnostics.PENDING_UNAPPLIED_CUF_FILE).exists();
        } finally {
            File[] rem = dir114.listFiles();
            if (rem != null) for (File rf : rem) rf.delete();
            dir114.delete();
        }

        // 30o (#116). PDF drawRouteHeatmap scale bar printed distance must match drawn bar width proportionally (not >2x overstated!)
        {
            List<double[]> pts116 = Arrays.asList(
                    new double[]{59.330, 18.000, 50.0},
                    new double[]{59.330, 18.040, 90.0});
            PdfReportWriter pw116 = new PdfReportWriter();
            pw116.drawRouteHeatmap("Speed", pts116, 50.0, 90.0, "km/h", null);
            byte[] pdf116 = pw116.build("Scale Bar Test");
            String raw116 = new String(pdf116, StandardCharsets.ISO_8859_1);
            // Match the 1.20 w scale bar horizontal line followed by scale label "(~... m)" or "(~... km)"
            java.util.regex.Matcher sm = java.util.regex.Pattern.compile(
                    "1\\.20 w [0-9.]+ [0-9.]+ [0-9.]+ RG ([0-9.]+) ([0-9.]+) m ([0-9.]+) ([0-9.]+) l S.*?Td \\((~[^)]+)\\) Tj",
                    java.util.regex.Pattern.DOTALL).matcher(raw116);
            assert sm.find() : "Scale bar not found in PDF stream";
            double barW = Double.parseDouble(sm.group(3)) - Double.parseDouble(sm.group(1));
            String label = sm.group(5).replace("~", "").trim();
            double labelMeters = label.endsWith(" km")
                    ? Double.parseDouble(label.replace(" km", "").trim()) * 1000.0
                    : Double.parseDouble(label.replace(" m", "").trim());
            double expectedWidthMeters = 0.04 * Math.cos(Math.toRadians(59.330)) * 111320.0;
            double plotW = PdfReportWriter.CONTENT_W - 32f;
            double actualMetersAtBarW = expectedWidthMeters * (barW / plotW);
            double ratio = labelMeters / actualMetersAtBarW;
            assert ratio > 0.90 && ratio < 1.10 : "Scale bar inaccurate (#116): label=" + label
                    + " barW=" + barW + "pt expected=" + actualMetersAtBarW + "m ratio=" + ratio;
        }

        // 30p (#111). Concurrent TripSessionHost lock stress test (isRunning + start/stop + completion)
        File dir111 = java.nio.file.Files.createTempDirectory("dc-lock-111").toFile();
        try {
            TripSessionHost host111 = new TripSessionHost();
            final java.util.concurrent.atomic.AtomicBoolean readerFailed = new java.util.concurrent.atomic.AtomicBoolean(false);
            final java.util.concurrent.atomic.AtomicBoolean stopReader = new java.util.concurrent.atomic.AtomicBoolean(false);
            Thread reader = new Thread(() -> {
                while (!stopReader.get()) {
                    try {
                        host111.isRunning();
                        host111.latestSummaryText();
                        host111.latestLiveState();
                    } catch (Throwable t) {
                        readerFailed.set(true);
                    }
                }
            });
            reader.start();
            for (int iter = 0; iter < 10; iter++) {
                final java.util.concurrent.CountDownLatch l = new java.util.concurrent.CountDownLatch(1);
                assert host111.start(new WriteSessionHost.Transport() {
                    @Override public void connect() {}
                    @Override public InputStream input() { return new ByteArrayInputStream(dropStream.getBytes(StandardCharsets.US_ASCII)); }
                    @Override public OutputStream output() { return new ByteArrayOutputStream(); }
                    @Override public void settle(InputStream in) {}
                    @Override public void close() {}
                }, dir111, "Car", "", new TripSessionHost.Listener() {
                    @Override public void onTripStatus(String text) {}
                    @Override public void onTripProgress(TripRecorder.LiveState state, String summary) {}
                    @Override public void onTripCompleted(TripSessionHost.Completion c) { l.countDown(); }
                });
                assert l.await(5, java.util.concurrent.TimeUnit.SECONDS);
                assert !host111.isRunning();
            }
            stopReader.set(true);
            reader.join(2000L);
            assert !readerFailed.get();
        } finally {
            File[] rem = dir111.listFiles();
            if (rem != null) for (File rf : rem) rf.delete();
            dir111.delete();
        }
    }

    // ========================================================================================================
    // 31. v1.4.1 Real-World 4N13 Calibrations & Background Road Map Suite
    // ========================================================================================================
    private static void runV141CalibrationAndMapTests(long t0, TripRecorder.TripSummary tripSum) {
        // 31a. 4N13 boost thresholds: stock +155 kPa is OK, +175 kPa is WARN, +195 kPa is CRITICAL
        assert SensorAlerts.evaluate("Boost (gauge)", "+155 kPa (+1.55 bar)").level == SensorAlerts.Level.OK;
        assert SensorAlerts.evaluate("Boost (gauge)", "+174 kPa (+1.74 bar)").level == SensorAlerts.Level.OK;
        assert SensorAlerts.evaluate("Boost (gauge)", "+175 kPa (+1.75 bar)").level == SensorAlerts.Level.WARN;
        assert SensorAlerts.evaluate("Boost (gauge)", "+194 kPa (+1.94 bar)").level == SensorAlerts.Level.WARN;
        assert SensorAlerts.evaluate("Boost (gauge)", "+195 kPa (+1.95 bar)").level == SensorAlerts.Level.CRITICAL;

        // 31b. Closed-EGR (<10%) transition spikes & 1-2 sample spikes suppressed; sustained (>=3) fires & respects 30s cooldown even when flickering
        {
            TripRecorder egrRec = new TripRecorder(t0, "2026-12-28 17:48:08 +0100", InspectionReport.APP_VERSION);
            // 10 samples of Commanded EGR 0.4%..3.5% with EGR error -100% / +99.2% (exact real-world ASX transition spikes) -> MUST emit 0 alerts!
            for (int i = 0; i < 10; i++) {
                egrRec.record(t0 + i * 1000L, "t" + i, Arrays.asList(
                        new VehicleCheck.TelemetryItem("Commanded EGR", (i % 2 == 0 ? "0.8%" : "3.5%"), "Fuel & Emissions", false),
                        new VehicleCheck.TelemetryItem("EGR error", (i % 2 == 0 ? "-100.0%" : "99.2%"), "Fuel & Emissions", true)), null);
            }
            // 2 consecutive samples with Commanded EGR = 25% & EGR error = -45% followed by OK -> debounced, still 0 alerts!
            egrRec.record(t0 + 11_000L, "t11", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Commanded EGR", "25.0%", "Fuel & Emissions", false),
                    new VehicleCheck.TelemetryItem("EGR error", "-45.0%", "Fuel & Emissions", true)), null);
            egrRec.record(t0 + 12_000L, "t12", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Commanded EGR", "25.0%", "Fuel & Emissions", false),
                    new VehicleCheck.TelemetryItem("EGR error", "-45.0%", "Fuel & Emissions", true)), null);
            egrRec.record(t0 + 13_000L, "t13", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Commanded EGR", "25.0%", "Fuel & Emissions", false),
                    new VehicleCheck.TelemetryItem("EGR error", "2.0%", "Fuel & Emissions", false)), null);
            assert egrRec.buildSummary("mid", t0 + 13_000L, "mid").alertEvents.isEmpty()
                    : "Closed-EGR or <3-sample transient spikes must emit 0 alerts";

            // 3 consecutive samples with Commanded EGR = 25% & EGR error = -50% (t=14..16s) -> fires 1st alert at t=16s!
            for (int s = 14; s <= 16; s++) {
                egrRec.record(t0 + s * 1000L, "t" + s, Arrays.asList(
                        new VehicleCheck.TelemetryItem("Commanded EGR", "25.0%", "Fuel & Emissions", false),
                        new VehicleCheck.TelemetryItem("EGR error", "-50.0%", "Fuel & Emissions", true)), null);
            }
            // Dip to OK at t=17s, then another 3-sample burst at t=18..20s (only 4s after first alert!) -> MUST NOT bypass 30s cooldown!
            egrRec.record(t0 + 17_000L, "t17", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Commanded EGR", "25.0%", "Fuel & Emissions", false),
                    new VehicleCheck.TelemetryItem("EGR error", "0.0%", "Fuel & Emissions", false)), null);
            for (int s = 18; s <= 20; s++) {
                egrRec.record(t0 + s * 1000L, "t" + s, Arrays.asList(
                        new VehicleCheck.TelemetryItem("Commanded EGR", "25.0%", "Fuel & Emissions", false),
                        new VehicleCheck.TelemetryItem("EGR error", "-50.0%", "Fuel & Emissions", true)), null);
            }
            // After 30s cooldown (t=47..49s), sustained burst fires 2nd alert!
            egrRec.record(t0 + 46_000L, "t46", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Commanded EGR", "25.0%", "Fuel & Emissions", false),
                    new VehicleCheck.TelemetryItem("EGR error", "0.0%", "Fuel & Emissions", false)), null);
            for (int s = 47; s <= 49; s++) {
                egrRec.record(t0 + s * 1000L, "t" + s, Arrays.asList(
                        new VehicleCheck.TelemetryItem("Commanded EGR", "25.0%", "Fuel & Emissions", false),
                        new VehicleCheck.TelemetryItem("EGR error", "-50.0%", "Fuel & Emissions", true)), null);
            }
            TripRecorder.TripSummary egrSum = egrRec.buildSummary("Done", t0 + 49_000L, "end");
            assert egrSum.alertEvents.size() == 2 : "Expected 2 deduplicated EGR alerts (cooldown respected across flicker), got " + egrSum.alertEvents.size();
        }

        // 31c. Load- & overrun-aware diesel MAF fuel model + integer unitless channel formatting (Warm-ups = 255, not 255.0)
        {
            TripRecorder fuelRec = new TripRecorder(t0, "2026-12-28 17:48:08 +0100", InspectionReport.APP_VERSION);
            fuelRec.setMetadata("ELM327", "ASX", "", "04 0D 10 30 49", TripRecorder.FuelType.DIESEL, true);
            // Anchor at t=0
            fuelRec.record(t0, "t0", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Engine load", "20.0%", "Engine", false),
                    new VehicleCheck.TelemetryItem("Pedal position D", "18.0%", "Engine", false),
                    new VehicleCheck.TelemetryItem("Air mass flow", "28.00 g/s", "Air & Turbo", false),
                    new VehicleCheck.TelemetryItem("Warm-ups", "255", "Status", false)), null);
            // 30s of overrun/coasting decel (Pedal D = 0%, Load = 0%, Speed = 60 km/h, MAF = 20 g/s) -> MUST integrate 0.00 L!
            for (int i = 1; i <= 6; i++) {
                fuelRec.record(t0 + i * 5000L, "ov" + i, Arrays.asList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                        new VehicleCheck.TelemetryItem("Engine load", "0.0%", "Engine", false),
                        new VehicleCheck.TelemetryItem("Pedal position D", "0.0%", "Engine", false),
                        new VehicleCheck.TelemetryItem("Air mass flow", "20.00 g/s", "Air & Turbo", false),
                        new VehicleCheck.TelemetryItem("Warm-ups", "255", "Status", false)), null);
            }
            TripRecorder.TripSummary ovSum = fuelRec.buildSummary("ov", t0 + 30_000L, "ov");
            assert ovSum.estimatedFuelLiters == 0.0 : "Overrun decel should integrate 0.0 L, got " + ovSum.estimatedFuelLiters;
            assert ovSum.channels.get("Warm-ups").formatVal(255.0).equals("255") : ovSum.channels.get("Warm-ups").formatVal(255.0);

            // Next 60s of steady 60 km/h light cruise (Load = 20%, Pedal = 18%, MAF = 28 g/s -> AFR = 58 - 11 = 47:1 -> 0.0428 L for 1.0 km => ~4.3 L/100km)
            for (int i = 7; i <= 18; i++) {
                fuelRec.record(t0 + i * 5000L, "cr" + i, Arrays.asList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                        new VehicleCheck.TelemetryItem("Engine load", "20.0%", "Engine", false),
                        new VehicleCheck.TelemetryItem("Pedal position D", "18.0%", "Engine", false),
                        new VehicleCheck.TelemetryItem("Air mass flow", "28.00 g/s", "Air & Turbo", false)), null);
            }
            TripRecorder.TripSummary crSum = fuelRec.buildSummary("Done", t0 + 90_000L, "end");
            assert crSum.fuelSource.contains("load-adjusted AFR")
                    && crSum.estimatedFuelLiters > 0.038 && crSum.estimatedFuelLiters < 0.050
                    : "Load-adjusted diesel fuel wrong: " + crSum.fuelSource + " L=" + crSum.estimatedFuelLiters;
        }

        // 31d. MapProjection Web Mercator math & PdfReportWriter JPEG XObject background map embedding + exact xref validation
        {
            // Real Umea route bounding box from on-car test drive
            MapProjection.Viewport vp = MapProjection.Viewport.fit(63.832, 63.848, 20.304, 20.330, 1022.0, 372.0, 32.0, 24);
            assert vp.zoom >= 11 && vp.zoom <= 16 && vp.tileCount() > 0 && vp.tileCount() <= 24
                    : "Bad viewport zoom=" + vp.zoom + " tiles=" + vp.tileCount();
            double xMin = vp.projectX(20.304), xMax = vp.projectX(20.330);
            double yTop = vp.projectY(63.848), yBot = vp.projectY(63.832);
            assert xMin >= 20.0 && xMax <= 1002.0 && xMax > xMin : "X out of bounds: " + xMin + ".." + xMax;
            assert yTop >= 20.0 && yBot <= 352.0 && yBot > yTop : "Y out of bounds: " + yTop + ".." + yBot;
            assert MapProjection.wrapTileX(-1, 4) == 15 && MapProjection.wrapTileX(16, 4) == 0;
            assert vp.metersPerPx() > 0.5 && vp.metersPerPx() < 50.0;

            // Embed a synthetic valid JPEG stub into TripReport.pdfBytes(tripSum, bgMap) using tripSum's Stockholm bounds and verify PDF 1.4 structure & xref offsets!
            MapProjection.Viewport vpTrip = MapProjection.Viewport.fit(59.329, 59.354, 18.068, 18.095, 1022.0, 372.0, 32.0, 24);
            byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10,
                    'J', 'F', 'I', 'F', 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, (byte) 0xFF, (byte) 0xD9};
            PdfReportWriter.MapBackgroundImage bgImg = new PdfReportWriter.MapBackgroundImage(fakeJpeg, 1022, 372, vpTrip);
            byte[] mappedPdf = TripReport.pdfBytes(tripSum, bgImg);
            String mappedRaw = assertValidPdf(mappedPdf, 2);
            assertPdfBodyWithinBounds(mappedPdf);
            assert mappedRaw.contains("/Subtype /Image")
                    && mappedRaw.contains("/Filter /DCTDecode")
                    && mappedRaw.contains("/XObject << /Im1 ")
                    && !mappedRaw.contains("/Im2 ") // Deduplicated: shared across both Speed & Boost heatmaps!
                    && mappedRaw.contains("Map (c) OpenStreetMap") : "PDF background map XObject validation failed";
        }
    }

    // ========================================================================================================
    // 32. v1.4.1 Audit Regression Suite (#125-#150)
    // ========================================================================================================
    private static void runV141AuditTests(long t0) throws Exception {
        // 32a (#125). Cross-vehicle staged write guard (EditorState adapter switch + Etacs VIN/software check before backup/DTC/transfer)
        {
            byte[] customBytes = EtacsCatalog.parseHex(DATA);
            byte[] variantBytes = EtacsCatalog.parseHex(VARIANT_DATA);
            Etacs.Capture cap125 = new Etacs.Capture("8637A644", "8637A644-B", 0, "JMBXNGA2WCZ000001",
                    variantBytes, EtacsCatalog.parseHex(VARIANT_TRAILER), customBytes, null, "live");
            EditorState ed = new EditorState();
            ed.loadCapture(cap125, true, false, "AA:BB:CC:DD:EE:01");
            ed.exportedCuf = true;
            ed.exportedKon = true;
            assert ed.canDirectWriteForAdapter(EtacsCatalog.Bank.CUSTOM, "AA:BB:CC:DD:EE:01");
            assert !ed.canDirectWriteForAdapter(EtacsCatalog.Bank.CUSTOM, "AA:BB:CC:DD:EE:02")
                    : "Direct write must be rejected for a different adapter address";
            assert ed.onAdapterSelected("AA:BB:CC:DD:EE:02") : "Switching adapters must invalidate live capture";
            assert !ed.liveSessionCapture && !ed.exportedCuf && !ed.exportedKon;
            assert !ed.canDirectWriteForAdapter(EtacsCatalog.Bank.CUSTOM, "AA:BB:CC:DD:EE:02");

            // Etacs staged write on mismatched VIN (Vehicle B: JMBXNGA2WCZ000002) MUST abort BEFORE coding read (21B2), backup, 8502, 2705, or 3BB2!
            String vinBHex = "5A904A4D42584E47413257435A303030303032";
            String readIdentMismatch = SETUP_WRITE + singleFrame("5092") + ">"
                    + frames(ID) + ">" + frames(SW) + ">" + frames(vinBHex) + ">"
                    + singleFrame("5081") + ">OK>";
            VehicleTest cwMismatch = new VehicleTest(Mode.WRITE_CUSTOM, readIdentMismatch,
                    new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(DATA_NOT_AUTO),
                            customBytes, false, "JMBXNGA2WCZ000001", "8637A644-B"));
            assert cwMismatch.writeOutcome != null && !cwMismatch.writeOutcome.ok && !cwMismatch.writeOutcome.wrote
                    : "Staged Custom write must fail on VIN mismatch: " + cwMismatch.summary;
            assert cwMismatch.summary.toLowerCase(Locale.ROOT).contains("mismatch")
                    || cwMismatch.summary.toLowerCase(Locale.ROOT).contains("vin") : cwMismatch.summary;
            assert !cwMismatch.commands.contains("21B2") && !cwMismatch.commands.contains("8502")
                    && !cwMismatch.commands.contains("2705") && !cwMismatch.commands.contains("3BB2")
                    : "No coding read/DTC/unlock/write frames may be sent on VIN mismatch: " + cwMismatch.commands;

            // Variant staged write when live VIN is missing (7F 1A 12) MUST also block before 21B0/backup/DTC/unlock/3BB0!
            String readIdentMissingVin = SETUP_WRITE + singleFrame("5092") + ">"
                    + frames(ID) + ">" + frames(SW) + ">" + singleFrame("7F1A12") + ">"
                    + singleFrame("5081") + ">OK>";
            VehicleTest vwMissing = new VehicleTest(Mode.WRITE_VARIANT, readIdentMissingVin,
                    new VehicleCheck.WriteRequest("8637A644", EtacsCatalog.parseHex(VARIANT_EDITED),
                            variantBytes, false, "JMBXNGA2WCZ000001", "8637A644-B"));
            assert vwMissing.writeOutcome != null && !vwMissing.writeOutcome.ok && !vwMissing.writeOutcome.wrote
                    : "Staged Variant write must fail when live VIN vanishes: " + vwMissing.summary;
            assert !vwMissing.commands.contains("21B0") && !vwMissing.commands.contains("8502")
                    && !vwMissing.commands.contains("2705") && !vwMissing.commands.contains("3BB0")
                    : "No coding read/DTC/unlock/write frames may be sent when live VIN vanishes: " + vwMissing.commands;
        }

        // 32b (#126). Unsaved trip recovery persists across RetainedDiagnostics.clear() until explicitly saved or discarded
        {
            TripRecorder r126 = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            r126.record(t0, "t0", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "40 km/h", "Engine", false)), null);
            TripRecorder.TripSummary unsaved = r126.buildSummary("Stopped", t0 + 1000L, "t1");
            RetainedDiagnostics rd = RetainedDiagnostics.shared();
            try {
                rd.setUnsavedTripRecovery(unsaved);
                assert rd.hasUnsavedTripRecovery() && rd.unsavedTripRecovery() == unsaved;
                rd.clear(); // Simulates viewing another trip, clearing diagnostics, or recreating UI
                assert rd.hasUnsavedTripRecovery() && rd.unsavedTripRecovery() == unsaved
                        : "Unsaved trip recovery must survive RetainedDiagnostics.clear()";
                rd.clearUnsavedTripRecovery();
                assert !rd.hasUnsavedTripRecovery();
            } finally {
                rd.clearUnsavedTripRecovery();
            }
        }

        // 32c (#127). ForegroundState banner honesty + TripSessionHost keeps running/SAVING until vault save finishes
        {
            String unavail = TripSessionHost.foregroundBannerText(TripSessionHost.ForegroundState.UNAVAILABLE);
            assert unavail.toLowerCase(Locale.ROOT).contains("screen") && !unavail.toLowerCase(Locale.ROOT).contains("safe to lock")
                    : "UNAVAILABLE banner must never promise safe screen-off recording: " + unavail;
            String obdOnly = TripSessionHost.foregroundBannerText(TripSessionHost.ForegroundState.ACTIVE_OBD_ONLY);
            assert obdOnly.toLowerCase(Locale.ROOT).contains("obd-only") : obdOnly;

            // Verify SAVING state fires and ServiceBridge.onTripEnded() is invoked ONLY AFTER vault save completes
            File dir127 = new File(System.getProperty("java.io.tmpdir"), "dc_127_" + System.nanoTime());
            dir127.mkdirs();
            try {
                TripSessionHost host127 = new TripSessionHost();
                final List<String> order = Collections.synchronizedList(new ArrayList<String>());
                final java.util.concurrent.CountDownLatch endedLatch = new java.util.concurrent.CountDownLatch(1);
                final java.util.concurrent.CountDownLatch attachedLatch = new java.util.concurrent.CountDownLatch(1);
                String quickStream = "ELM327 v1.5>OBDII>AUTO>13.8V>OK>OK>OK>OK>OK>OK>6>7E806410008180000>"
                        + "13.8V>7E804410C0FA0>7E803410D28>7E80341055A>";
                final java.util.concurrent.CountDownLatch compLatch = new java.util.concurrent.CountDownLatch(1);
                assert host127.start(new WriteSessionHost.Transport() {
                    @Override public void connect() {
                        try { attachedLatch.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
                    }
                    @Override public InputStream input() { return new ByteArrayInputStream(quickStream.getBytes(StandardCharsets.US_ASCII)); }
                    @Override public OutputStream output() { return new ByteArrayOutputStream(); }
                    @Override public void settle(InputStream in) {}
                    @Override public void close() {}
                }, dir127, "OBD Vehicle", "", new TripSessionHost.Listener() {
                    @Override public void onTripStatus(String text) {}
                    @Override public void onTripProgress(TripRecorder.LiveState state, String summary) {}
                    @Override public void onForegroundStateChanged(TripSessionHost.ForegroundState state) {
                        order.add("fg:" + state.name());
                    }
                    @Override public void onTripCompleted(TripSessionHost.Completion c) {
                        order.add("completed:saved=" + (c.savedFile != null));
                        compLatch.countDown();
                    }
                });
                host127.attachService(new TripSessionHost.ServiceBridge() {
                    @Override public void onNotificationUpdate(String line) {}
                    @Override public void onTripEnded() {
                        order.add("onTripEnded:running=" + host127.isRunning());
                        endedLatch.countDown();
                    }
                });
                attachedLatch.countDown();
                assert compLatch.await(5, java.util.concurrent.TimeUnit.SECONDS);
                assert endedLatch.await(5, java.util.concurrent.TimeUnit.SECONDS);
                assert order.contains("fg:SAVING") : "Expected SAVING state transition: " + order;
                int idxSaving = order.indexOf("fg:SAVING");
                int idxEnded = -1;
                for (int i = 0; i < order.size(); i++) {
                    if (order.get(i).startsWith("onTripEnded")) idxEnded = i;
                }
                assert idxEnded > idxSaving && order.get(idxEnded).equals("onTripEnded:running=false")
                        : "onTripEnded must fire after SAVING completes: " + order;
            } finally {
                File[] rem = dir127.listFiles();
                if (rem != null) for (File rf : rem) rf.delete();
                dir127.delete();
            }
        }

        // 32d (#128). SecurityException during connect saves nothing; mid-trip SecurityException preserves partial samples
        {
            File dir128 = new File(System.getProperty("java.io.tmpdir"), "dc_128_" + System.nanoTime());
            dir128.mkdirs();
            try {
                // Pre-loop SecurityException on connect()
                TripSessionHost hostPre = new TripSessionHost();
                final java.util.concurrent.CountDownLatch lPre = new java.util.concurrent.CountDownLatch(1);
                final TripSessionHost.Completion[] cPre = new TripSessionHost.Completion[1];
                assert hostPre.start(new WriteSessionHost.Transport() {
                    @Override public void connect() { throw new SecurityException("BLUETOOTH_CONNECT revoked"); }
                    @Override public InputStream input() { return new ByteArrayInputStream(new byte[0]); }
                    @Override public OutputStream output() { return new ByteArrayOutputStream(); }
                    @Override public void settle(InputStream in) {}
                    @Override public void close() {}
                }, dir128, "OBD Vehicle", "", new TripSessionHost.Listener() {
                    @Override public void onTripStatus(String text) {}
                    @Override public void onTripProgress(TripRecorder.LiveState state, String summary) {}
                    @Override public void onTripCompleted(TripSessionHost.Completion c) { cPre[0] = c; lPre.countDown(); }
                });
                assert lPre.await(5, java.util.concurrent.TimeUnit.SECONDS);
                assert cPre[0] != null && cPre[0].savedFile == null && cPre[0].summary == null
                        && cPre[0].message.toLowerCase(Locale.ROOT).contains("permission") : cPre[0].message;
                assert dir128.listFiles().length == 0 : "No empty trip file should be saved on connect SecurityException";

                // Mid-trip SecurityException after 1 valid cycle MUST preserve partial summary and save to vault
                final byte[] initAndFirst = ("ELM327 v1.5>OBDII>AUTO>13.8V>OK>OK>OK>OK>OK>OK>6>7E806410008180000>"
                        + "13.8V>7E804410C0FA0>7E803410D32>7E80341055A>").getBytes(StandardCharsets.US_ASCII);
                TripSessionHost hostMid = new TripSessionHost();
                final java.util.concurrent.CountDownLatch lMid = new java.util.concurrent.CountDownLatch(1);
                final TripSessionHost.Completion[] cMid = new TripSessionHost.Completion[1];
                assert hostMid.start(new WriteSessionHost.Transport() {
                    @Override public void connect() {}
                    @Override public InputStream input() {
                        return new InputStream() {
                            int pos = 0;
                            @Override public int read() {
                                if (pos < initAndFirst.length) return initAndFirst[pos++] & 0xFF;
                                throw new SecurityException("Bluetooth permission revoked mid-trip");
                            }
                        };
                    }
                    @Override public OutputStream output() { return new ByteArrayOutputStream(); }
                    @Override public void settle(InputStream in) {}
                    @Override public void close() {}
                }, dir128, "OBD Vehicle", "", new TripSessionHost.Listener() {
                    @Override public void onTripStatus(String text) {}
                    @Override public void onTripProgress(TripRecorder.LiveState state, String summary) {}
                    @Override public void onTripCompleted(TripSessionHost.Completion c) { cMid[0] = c; lMid.countDown(); }
                });
                assert lMid.await(5, java.util.concurrent.TimeUnit.SECONDS);
                assert cMid[0] != null && cMid[0].summary != null && cMid[0].summary.totalSamples >= 1
                        && cMid[0].savedFile != null && cMid[0].savedFile.isFile()
                        && cMid[0].summary.stopReason.toLowerCase(Locale.ROOT).contains("permission")
                        : "Mid-trip SecurityException must save partial trip";
            } finally {
                File[] rem = dir128.listFiles();
                if (rem != null) for (File rf : rem) rf.delete();
                dir128.delete();
            }
        }

        // 32e (#129). Slow-tier coolant responsiveness keeps recording alive while fast-tier RPM/Speed drop out
        {
            final long[] mono = {100_000L};
            StringBuilder s129 = new StringBuilder();
            // Init + Mode 01 00 advertising Coolant (05), RPM (0C), Speed (0D) -> bit 5,12,13 -> 0x08180000
            s129.append("ELM327 v1.5>OBDII>AUTO>14.0V>OK>OK>OK>OK>OK>OK>6>7E806410008180000>");
            // Cycle 1 (t=0): ATRV (14.0V), RPM=1000, Speed=40, Coolant=85 C (0x7D)
            s129.append("14.0V>7E804410C0FA0>7E803410D28>7E80341057D>");
            // Next 4 cycles (+5s each -> 20s): ATRV + RPM & Speed NO DATA, but targeted slow probe (Coolant 01 05) STILL responds!
            for (int c = 0; c < 4; c++) {
                s129.append("14.0V>NO DATA>NO DATA>7E80341057D>");
            }
            // Silent cycle 1 (silentCycles==0 -> ATRV + fast x2 + slow probe x1), then silent cycles 2 & 3 (fast x2 + slow probe x1, >=10s silent) -> Ignition OFF
            s129.append("12.4V>NO DATA>NO DATA>NO DATA>");
            s129.append("NO DATA>NO DATA>NO DATA>");
            s129.append("NO DATA>NO DATA>NO DATA>");
            s129.append("OK>"); // final ATD
            VehicleCheck vc129 = new VehicleCheck(
                    new ByteArrayInputStream(s129.toString().getBytes(StandardCharsets.US_ASCII)),
                    new ByteArrayOutputStream(), text -> {}, () -> false, null, ms -> mono[0] += 5_000L);
            vc129.setClock(() -> t0 + mono[0]);
            vc129.setMonotonicClock(() -> mono[0]);
            vc129.setTripProfile("OBD Vehicle", "");
            vc129.run(Mode.TRIP_RECORD);
            TripRecorder.TripSummary sum129 = vc129.lastTripSummary();
            assert sum129 != null && sum129.totalSamples >= 5
                    : "Coolant responsiveness should keep trip recording past 10s of RPM/Speed silence, got samples=" + (sum129 == null ? 0 : sum129.totalSamples);
            assert sum129.stopReason.contains("Ignition OFF")
                    : "Full fast+slow silence should still trigger Ignition OFF, got: " + sum129.stopReason;
        }

        // 32f (#130). Held GPS fixes at 2 Hz / 4 Hz never erase GPS distance or double-count across tunnels
        {
            // 61 unique 1-Hz GPS fixes moving north ~10 m/s (~600 m total), no OBD speed
            double dLatPerSec = 10.0 / 111_320.0;
            double[] distAtHz = new double[3];
            int[] rates = {1, 2, 4};
            for (int ri = 0; ri < rates.length; ri++) {
                int hz = rates[ri];
                TripRecorder rec = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
                int totalSteps = 60 * hz;
                for (int k = 0; k <= totalSteps; k++) {
                    int fixSec = k / hz;
                    long sampleMs = t0 + (k * 1000L) / hz;
                    long fixMs = t0 + fixSec * 1000L;
                    TripRecorder.GpsFix fix = gpsFix(fixMs, 59.330 + fixSec * dLatPerSec, 18.070, 20.0, 36.0, 5.0f);
                    rec.record(sampleMs, "t" + k, Collections.singletonList(
                            new VehicleCheck.TelemetryItem("Engine speed", "1800 rpm", "Engine", false)), fix);
                }
                TripRecorder.TripSummary s = rec.buildSummary("Done", t0 + 60_000L, "end");
                distAtHz[ri] = s.distanceKm;
                assert s.distanceKm >= 0.58 && s.distanceKm <= 0.62
                        : "Rate " + hz + " Hz distance wrong: " + s.distanceKm;
                assert s.distanceSource.equals("GPS") || s.distanceSource.contains("GPS 100%")
                        : "Expected pure GPS source at " + hz + " Hz, got: " + s.distanceSource;
            }
            assert Math.abs(distAtHz[0] - distAtHz[1]) < 0.005 && Math.abs(distAtHz[0] - distAtHz[2]) < 0.005;

            // Real tunnel GPS outage (10s gap) with OBD speed 36 km/h (=10 m/s) -> must NOT double-count when GPS returns!
            TripRecorder tunnel = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            for (int sec = 0; sec <= 20; sec++) {
                // GPS valid at sec 0..5 and sec 15..20; held old fix from sec 5 during tunnel sec 6..14
                int gpsSec = (sec <= 5) ? sec : (sec < 15 ? 5 : sec);
                TripRecorder.GpsFix fix = gpsFix(t0 + gpsSec * 1000L, 59.330 + gpsSec * dLatPerSec, 18.070, 20.0, 36.0, 5.0f);
                tunnel.record(t0 + sec * 1000L, "s" + sec, Collections.singletonList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "36 km/h", "Engine", false)), fix);
            }
            TripRecorder.TripSummary tunSum = tunnel.buildSummary("Done", t0 + 20_000L, "end");
            // Total true distance is 20s * 10 m/s = 0.200 km (never ~0.300 km from double-counting tunnel!)
            assert tunSum.distanceKm >= 0.18 && tunSum.distanceKm <= 0.22
                    : "Tunnel outage must not double-count distance: got " + tunSum.distanceKm + " km";
        }

        // 32g (#131). Paired fuel+distance economy never understates L/100 km on partial fuel coverage
        {
            // Full drive: 60 km/h + 6.0 L/h for 60s -> 1.0 km, 0.10 L -> 10.0 L/100 km
            TripRecorder full = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            for (int s = 0; s <= 60; s += 5) {
                full.record(t0 + s * 1000L, "f" + s, Arrays.asList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                        new VehicleCheck.TelemetryItem("Engine fuel rate", "6.00 L/h", "Fuel & Emissions", false)), null);
            }
            TripRecorder.TripSummary fullSum = full.buildSummary("Done", t0 + 60_000L, "end");
            assert Math.abs(fullSum.avgFuelL100Km - 10.0) < 0.2 : "Full drive expected 10.0 L/100km, got " + fullSum.avgFuelL100Km;

            // Half fuel coverage: 60 km/h for 120s (2.0 km), fuel rate 6.0 L/h only in first 60s (1.0 km) -> MUST report ~10.0 L/100 km (NOT 5.0!)
            TripRecorder half = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            for (int s = 0; s <= 120; s += 5) {
                List<VehicleCheck.TelemetryItem> its = new ArrayList<>();
                its.add(new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false));
                if (s <= 60) its.add(new VehicleCheck.TelemetryItem("Engine fuel rate", "6.00 L/h", "Fuel & Emissions", false));
                half.record(t0 + s * 1000L, "h" + s, its, null);
            }
            TripRecorder.TripSummary halfSum = half.buildSummary("Done", t0 + 120_000L, "end");
            assert Math.abs(halfSum.distanceKm - 2.0) < 0.05;
            assert Math.abs(halfSum.estimatedFuelLiters - 0.10) < 0.005;
            assert Math.abs(halfSum.avgFuelL100Km - 10.0) < 0.3
                    : "Partial fuel coverage must compute paired 10.0 L/100km, never 5.0: got " + halfSum.avgFuelL100Km;

            // Disjoint fuel (idle only) and distance (moving without fuel) -> avgFuelL100Km MUST be 0.0 (withheld)
            TripRecorder disj = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            for (int s = 0; s <= 30; s += 5) {
                disj.record(t0 + s * 1000L, "d" + s, Arrays.asList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "0 km/h", "Engine", false),
                        new VehicleCheck.TelemetryItem("Engine fuel rate", "1.20 L/h", "Fuel & Emissions", false)), null);
            }
            for (int s = 35; s <= 95; s += 5) {
                disj.record(t0 + s * 1000L, "d" + s, Collections.singletonList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false)), null);
            }
            TripRecorder.TripSummary disjSum = disj.buildSummary("Done", t0 + 95_000L, "end");
            assert disjSum.estimatedFuelLiters > 0.005 && disjSum.distanceKm > 0.9;
            assert disjSum.avgFuelL100Km == 0.0 : "Disjoint fuel and distance must withhold L/100km, got " + disjSum.avgFuelL100Km;
        }

        // 32h (#132). HTML JSON downsampling independently preserves GPS fixes even when aligned to odd indices
        {
            TripRecorder rec132 = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            for (int i = 0; i < 3201; i++) {
                TripRecorder.GpsFix fix = (i % 2 == 1)
                        ? gpsFix(t0 + i * 500L, 59.300 + i * 0.00001, 18.050 + i * 0.00001, 10.0, 50.0, 4.0f)
                        : null;
                rec132.record(t0 + i * 500L, "s" + i, Collections.singletonList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "50 km/h", "Engine", false)), fix);
            }
            TripRecorder.TripSummary sum132 = rec132.buildSummary("Done", t0 + 3201 * 500L, "end");
            String html132 = TripReport.formatHtml(sum132);
            assert html132.contains("\"hasGps\":true");
            // First GPS fix is at i=1 (59.300010), last GPS fix is at i=3199 (59.331990)
            assert html132.contains("59.300010") && html132.contains("59.331990")
                    : "HTML JSON must retain odd-indexed GPS route endpoints";
        }

        // 32i (#133). Late critical alerts survive MAX_ALERT_EVENTS cap, vault round-trip, and PDF/HTML/MD reports
        {
            TripRecorder rec133 = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            for (int i = 0; i < 200; i++) {
                long ts = t0 + i * 35_000L; // >30s apart so every warning logs
                rec133.record(ts, "w" + i, Collections.singletonList(
                        new VehicleCheck.TelemetryItem("Coolant", "103 °C", "Engine", true)), null);
                rec133.record(ts + 1000L, "ok" + i, Collections.singletonList(
                        new VehicleCheck.TelemetryItem("Coolant", "90 °C", "Engine", false)), null);
            }
            long critTs = t0 + 200 * 35_000L;
            rec133.record(critTs, "crit", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Coolant", "112 °C", "Engine", true)), null);
            TripRecorder.TripSummary sum133 = rec133.buildSummary("Done", critTs + 1000L, "end");
            assert sum133.totalObservedAlerts == 201 : "Expected 201 observed alerts, got " + sum133.totalObservedAlerts;
            assert sum133.criticalAlertCount() == 1 : "Critical alert must never be dropped at cap";
            List<TripRecorder.AlertEvent> top25 = sum133.prioritizedAlerts(25);
            boolean critIn25 = false;
            for (TripRecorder.AlertEvent ae : top25) if (ae.level == SensorAlerts.Level.CRITICAL) critIn25 = true;
            assert critIn25 : "Critical alert must appear in top-25 prioritized alerts";

            File dir133 = new File(System.getProperty("java.io.tmpdir"), "dc_133_" + System.nanoTime());
            dir133.mkdirs();
            try {
                File f133 = TripRecorder.saveToDirectory(dir133, sum133);
                TripRecorder.TripSummary reloaded133 = TripRecorder.loadFromFile(f133);
                assert reloaded133.totalObservedAlerts == 201 && reloaded133.criticalAlertCount() == 1;
                String pdf133 = extractPdfText(TripReport.pdfBytes(reloaded133));
                assert pdf133.contains("112") && pdf133.contains("201") : "PDF must include late critical alert and observed count";
                String html133 = TripReport.formatHtml(reloaded133);
                assert html133.contains("112") && html133.contains("201 observed");
                String md133 = TripReport.formatMarkdown(reloaded133);
                assert md133.contains("112") && md133.contains("201 observed");
            } finally {
                File[] rem = dir133.listFiles();
                if (rem != null) for (File rf : rem) rf.delete();
                dir133.delete();
            }
        }

        // 32j (#134). Monotonic clock keeps elapsed/duration/movingTime/cooldown intact across backward & forward wall-clock jumps
        {
            long mono0 = 500_000L;
            TripRecorder rec134 = new TripRecorder(t0, mono0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            // Sample 0 at wall t0, mono0
            rec134.record(t0, mono0, "2026-12-28 18:00:00 +0100", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false)), null);
            // Sample 1: wall jumps BACKWARD 1 hour, mono advances +5s
            rec134.record(t0 - 3_600_000L, mono0 + 5_000L, "2026-12-28 17:00:05 +0100", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Coolant", "103 °C", "Engine", true)), null);
            // Sample 2: wall jumps FORWARD 2 hours, mono advances +10s (still within 30s cooldown -> must NOT duplicate WARN!)
            rec134.record(t0 + 7_200_000L, mono0 + 10_000L, "2026-12-28 20:00:10 +0100", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Coolant", "103 °C", "Engine", true)), null);
            TripRecorder.TripSummary sum134 = rec134.buildSummary("Done", t0 + 7_200_000L, mono0 + 10_000L, "2026-12-28 20:00:10 +0100");
            assert sum134.durationMs == 10_000L : "Expected monotonic duration 10s, got " + sum134.durationMs;
            assert sum134.movingTimeMs <= sum134.durationMs && sum134.movingTimeMs == 10_000L;
            assert sum134.samples.get(1).elapsedMs == 5_000L && sum134.samples.get(2).elapsedMs == 10_000L;
            assert sum134.alertEvents.size() == 1 : "Wall-clock jump must not bypass monotonic 30s cooldown";
            assert sum134.samples.get(1).isoTime.contains("17:00:05") : "Wall-clock timestamp preserved for export";
        }

        // 32k (#135). Neutral profile key by default; explicit profile preserved; local nickname kept out of .dctrip and GPX
        {
            assert TripRecorder.resolveTripProfile(null, null).equals("OBD Vehicle");
            assert TripRecorder.resolveTripProfile("", "").equals("OBD Vehicle");
            assert TripRecorder.resolveTripProfile("My ASX 4N13", "").equals("My ASX 4N13");
            String disp = TripRecorder.formatVehicleDisplayLabel("JMBX****0001", "JMBX****0001", "Family Daily");
            assert disp.contains("Family Daily") && disp.contains("JMBX****0001");

            TripRecorder rec135 = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            rec135.setMetadata("ELM327", TripRecorder.resolveTripProfile(null, null), "", "", TripRecorder.FuelType.UNKNOWN, false);
            TripRecorder.GpsFix g135 = gpsFix(t0, 59.33, 18.07, 15.0, 30.0, 5.0f);
            rec135.record(t0, "t0", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "30 km/h", "Engine", false)), g135);
            TripRecorder.TripSummary sum135 = rec135.buildSummary("Done", t0 + 1000L, "t1");
            assert sum135.profileKey.equals("OBD Vehicle");
            File dir135 = new File(System.getProperty("java.io.tmpdir"), "dc_135_" + System.nanoTime());
            dir135.mkdirs();
            try {
                File f135 = TripRecorder.saveToDirectory(dir135, sum135);
                String raw135 = new String(java.nio.file.Files.readAllBytes(f135.toPath()), StandardCharsets.UTF_8);
                assert !raw135.contains("Family Daily");
                assert !TripReport.formatGpx(sum135).contains("Family Daily");
            } finally {
                File[] rem = dir135.listFiles();
                if (rem != null) for (File rf : rem) rf.delete();
                dir135.delete();
            }
        }

        // 32l (#136). GPX emits actual GPS fix timestamp across #DCTRIP-3 round-trip + legacy #DCTRIP-1/2 load compatibility
        {
            long fixTime = 1766908800_000L; // 2025-12-28T08:00:00Z
            long sampleTime = fixTime + 4_000L; // 4s later -> 08:00:04Z
            TripRecorder rec136 = new TripRecorder(fixTime, "2025-12-28 08:00:00 +0000", InspectionReport.APP_VERSION);
            rec136.record(sampleTime, "2025-12-28 08:00:04 +0000", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "40 km/h", "Engine", false)),
                    gpsFix(fixTime, 59.330, 18.070, 20.0, 40.0, 4.0f));
            TripRecorder.TripSummary sum136 = rec136.buildSummary("Done", sampleTime + 1000L, "end");
            String gpxBefore = TripReport.formatGpx(sum136);
            assert gpxBefore.contains("<time>2025-12-28T08:00:00Z</time>") : gpxBefore;

            File dir136 = new File(System.getProperty("java.io.tmpdir"), "dc_136_" + System.nanoTime());
            dir136.mkdirs();
            try {
                File f136 = TripRecorder.saveToDirectory(dir136, sum136);
                TripRecorder.TripSummary reload136 = TripRecorder.loadFromFile(f136);
                String gpxAfter = TripReport.formatGpx(reload136);
                assert gpxAfter.contains("<time>2025-12-28T08:00:00Z</time>") : gpxAfter;

                // Legacy #DCTRIP-2 file without gpsTs column must still load cleanly
                File legacyV2 = new File(dir136, "legacy_v2.dctrip");
                String v2Content = "#DCTRIP-2\n"
                        + "tripId\tleg2\n"
                        + "startedMs\t1766908800000\n"
                        + "endedMs\t1766908805000\n"
                        + "startedIso\t2025-12-28 08:00:00 +0000\n"
                        + "endedIso\t2025-12-28 08:00:05 +0000\n"
                        + "appVersion\t1.4.0\n"
                        + "profileKey\tASX\n"
                        + "stopReason\tStopped\n"
                        + "totalSamples\t1\n"
                        + "retainedSamples\t1\n"
                        + "#CHANNELS\n"
                        + "#ALERTS\n"
                        + "#SAMPLES\tVehicle speed\n"
                        + "1\t0\t1766908800000\t2025-12-28 08:00:00 +0000\t59.330000\t18.070000\t20.0\t36.0\t5.0\t36 km/h\t\n"
                        + "#END\t1\n";
                java.nio.file.Files.write(legacyV2.toPath(), v2Content.getBytes(StandardCharsets.UTF_8));
                TripRecorder.TripSummary loadedV2 = TripRecorder.loadFromFile(legacyV2);
                assert loadedV2 != null && loadedV2.samples.size() == 1 && loadedV2.samples.get(0).gps != null;
            } finally {
                File[] rem = dir136.listFiles();
                if (rem != null) for (File rf : rem) rf.delete();
                dir136.delete();
            }
        }

        // 32m (#137). LiveState distinguishes missing speed/RPM from measured zero
        {
            TripRecorder rec137 = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            // Load-only sample -> both speed and RPM absent
            TripRecorder.LiveState ls1 = rec137.record(t0, "t0", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Engine load", "22.0%", "Engine", false)), null);
            assert !ls1.hasSpeed && Double.isNaN(ls1.currentSpeedKmh) && ls1.formattedSpeed().equals("—");
            assert !ls1.hasRpm && Double.isNaN(ls1.currentRpm) && ls1.formattedRpm().equals("—");
            assert ls1.notificationLine().contains("Speed —") : ls1.notificationLine();

            // Valid speed & RPM followed by dropout -> reverts to absent
            TripRecorder.LiveState ls2 = rec137.record(t0 + 1000L, "t1", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "52 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Engine speed", "1950 rpm", "Engine", false)), null);
            assert ls2.hasSpeed && ls2.currentSpeedKmh == 52.0 && ls2.hasRpm && ls2.currentRpm == 1950.0;
            TripRecorder.LiveState ls3 = rec137.record(t0 + 2000L, "t2", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Engine load", "18.0%", "Engine", false)), null);
            assert !ls3.hasSpeed && !ls3.hasRpm && ls3.formattedSpeed().equals("—") && ls3.formattedRpm().equals("—");

            // Measured stationary zeros -> hasSpeed=true, 0 km/h, hasRpm=true, 0
            TripRecorder.LiveState ls4 = rec137.record(t0 + 3000L, "t3", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "0 km/h", "Engine", false),
                    new VehicleCheck.TelemetryItem("Engine speed", "0 rpm", "Engine", false)), null);
            assert ls4.hasSpeed && ls4.formattedSpeed().equals("0 km/h") && ls4.hasRpm && ls4.formattedRpm().equals("0");

            // Fresh GPS speed fallback when OBD speed absent
            TripRecorder.LiveState ls5 = rec137.record(t0 + 4000L, "t4", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Engine load", "30.0%", "Engine", false)),
                    gpsFix(t0 + 4000L, 59.33, 18.07, 10.0, 64.0, 5.0f));
            assert ls5.hasSpeed && Math.abs(ls5.currentSpeedKmh - 64.0) < 0.1;
        }

        // 32n (#138). Android 12+ precise location request includes BOTH ACCESS_FINE_LOCATION and ACCESS_COARSE_LOCATION
        {
            List<String> initial = TripSessionHost.buildTripPermissionRequest(false, false, false, true);
            assert initial.contains("android.permission.ACCESS_FINE_LOCATION")
                    && initial.contains("android.permission.ACCESS_COARSE_LOCATION")
                    && initial.contains("android.permission.POST_NOTIFICATIONS") : initial;
            List<String> upgrade = TripSessionHost.buildTripPermissionRequest(false, true, true, false);
            assert upgrade.contains("android.permission.ACCESS_FINE_LOCATION")
                    && upgrade.contains("android.permission.ACCESS_COARSE_LOCATION")
                    && upgrade.size() == 2 : upgrade;
            List<String> keepApprox = TripSessionHost.buildTripPermissionRequest(false, true, false, false);
            assert keepApprox.isEmpty() : keepApprox;
        }

        // 32o (#139). WARN -> OK -> CRITICAL during 30s cooldown still logs CRITICAL; WARN -> OK -> WARN stays deduplicated
        {
            TripRecorder rec139 = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            // 103 -> 99 -> 110 C at 5s intervals
            rec139.record(t0, "t0", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Coolant", "103 °C", "Engine", true)), null);
            rec139.record(t0 + 5_000L, "t5", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Coolant", "99 °C", "Engine", false)), null);
            rec139.record(t0 + 10_000L, "t10", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Coolant", "110 °C", "Engine", true)), null);
            // Also check battery escalation: 11.7V (WARN) -> 13.8V (OK) -> 10.9V (CRITICAL) within 10s
            rec139.record(t0, "b0", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("ECU voltage", "11.70 V", "Electrical", true)), null);
            rec139.record(t0 + 5_000L, "b5", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("ECU voltage", "13.80 V", "Electrical", false)), null);
            rec139.record(t0 + 10_000L, "b10", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("ECU voltage", "10.90 V", "Electrical", true)), null);
            TripRecorder.TripSummary sum139 = rec139.buildSummary("Done", t0 + 15_000L, "end");
            int coolWarn = 0, coolCrit = 0, batCrit = 0;
            for (TripRecorder.AlertEvent ae : sum139.alertEvents) {
                if (ae.sensor.equals("Coolant") && ae.level == SensorAlerts.Level.WARN) coolWarn++;
                if (ae.sensor.equals("Coolant") && ae.level == SensorAlerts.Level.CRITICAL) coolCrit++;
                if (ae.sensor.equals("ECU voltage") && ae.level == SensorAlerts.Level.CRITICAL) batCrit++;
            }
            assert coolWarn == 1 && coolCrit == 1 && batCrit == 1
                    : "Escalation across brief normal sample must log CRITICAL: " + sum139.alertEvents.size();

            // Control: WARN -> OK -> WARN within 30s remains deduplicated (1 WARN)
            TripRecorder dedup139 = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            dedup139.record(t0, "t0", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Coolant", "103 °C", "Engine", true)), null);
            dedup139.record(t0 + 5_000L, "t5", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Coolant", "99 °C", "Engine", false)), null);
            dedup139.record(t0 + 10_000L, "t10", Collections.singletonList(
                    new VehicleCheck.TelemetryItem("Coolant", "103 °C", "Engine", true)), null);
            assert dedup139.buildSummary("Done", t0 + 15_000L, "end").alertEvents.size() == 1
                    : "Same-severity WARN->OK->WARN within 30s must stay deduplicated";
        }

        // 32p (#140). Complete 1-byte MAP (01 0B) / Baro (01 33) boost decode & saturation/range limitation checks
        {
            int[] baros = {101, 100, 81, 80, 61, 60};
            for (int baro : baros) {
                String mapStr = Parameter.INTAKE_PRESSURE.decode("FF"); // 255 kPa ceiling
                String baroStr = Parameter.BAROMETER.decode(String.format(Locale.ROOT, "%02X", baro));
                int mapVal = Integer.parseInt(mapStr.split(" ")[0]);
                int baroVal = Integer.parseInt(baroStr.split(" ")[0]);
                assert mapVal == 255 && baroVal == baro;
                String formatted = VehicleCheck.formatBoost(mapVal, baroVal);
                assert formatted.contains("MAP 255 kPa ceiling") : formatted;
                SensorAlerts.Alert al = SensorAlerts.evaluate("Boost (gauge)", formatted);
                int gauge = mapVal - baroVal;
                if (baro > 80) {
                    // +154 / +155 / +174 kPa -> saturation INFO (unreachable +175 WARN)
                    assert gauge < 175 && al.level == SensorAlerts.Level.INFO : "baro=" + baro + " al=" + al.level;
                    assert !SensorAlerts.boostRangeLimitationNote(baro).isEmpty();
                } else if (baro > 60) {
                    // baro 80 -> +175 WARN; baro 61 -> +194 WARN (unreachable +195 CRITICAL)
                    assert al.level == SensorAlerts.Level.WARN : "baro=" + baro + " al=" + al.level;
                    assert !SensorAlerts.boostRangeLimitationNote(baro).isEmpty();
                } else {
                    // baro 60 -> +195 CRITICAL representable!
                    assert gauge == 195 && al.level == SensorAlerts.Level.CRITICAL : "baro=" + baro + " al=" + al.level;
                    assert SensorAlerts.boostRangeLimitationNote(baro).isEmpty();
                }
            }
            // Verify report communication of boost range limitation
            TripRecorder rec140 = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            rec140.record(t0, "t0", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Barometric pressure", "100 kPa", "Air & Turbo", false),
                    new VehicleCheck.TelemetryItem("Boost (gauge)", VehicleCheck.formatBoost(255, 100), "Air & Turbo", false)), null);
            TripRecorder.TripSummary sum140 = rec140.buildSummary("Done", t0 + 1000L, "t1");
            assert !sum140.boostMeasurementNote().isEmpty();
            assert extractPdfText(TripReport.pdfBytes(sum140)).contains("255 kPa");
            assert TripReport.formatHtml(sum140).contains("255 kPa");
            assert TripReport.formatMarkdown(sum140).contains("255 kPa");
        }

        // 32q (#141). EGR debounce resets on absent error, closed command, or polling gap > 10s
        {
            TripRecorder alt = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            // Exact issue fixture: Commanded EGR 25%, 0%, 25%, 0%, 25% with EGR error -45% on 1,3,5 and absent on 2,4
            double[] cmds = {25.0, 0.0, 25.0, 0.0, 25.0};
            for (int i = 0; i < cmds.length; i++) {
                List<VehicleCheck.TelemetryItem> its = new ArrayList<>();
                its.add(new VehicleCheck.TelemetryItem("Commanded EGR", cmds[i] + "%", "Fuel & Emissions", false));
                if (i % 2 == 0) its.add(new VehicleCheck.TelemetryItem("EGR error", "-45.0%", "Fuel & Emissions", true));
                alt.record(t0 + i * 1000L, "e" + i, its, null);
            }
            assert alt.buildSummary("Done", t0 + 5000L, "end").alertEvents.isEmpty()
                    : "Alternating isolated EGR spikes across absent/closed readings must produce 0 events";

            // Gap > 10s between 2nd and 3rd eligible readings resets streak -> 0 events
            TripRecorder gap = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            long[] times = {t0, t0 + 1000L, t0 + 15_000L};
            for (int i = 0; i < times.length; i++) {
                gap.record(times[i], "g" + i, Arrays.asList(
                        new VehicleCheck.TelemetryItem("Commanded EGR", "25.0%", "Fuel & Emissions", false),
                        new VehicleCheck.TelemetryItem("EGR error", "-45.0%", "Fuel & Emissions", true)), null);
            }
            assert gap.buildSummary("Done", t0 + 16_000L, "end").alertEvents.isEmpty()
                    : "Prolonged polling gap >10s must interrupt EGR streak";
        }

        // 32r (#142). Missing diesel load cannot establish zero fuel with 100% coverage; direct ECU 01 5E takes precedence
        {
            // Compare missing load, 0% load, 4% load, 20% load at 60 km/h, 1800 RPM, 0% pedal, 28 g/s MAF
            String[] loads = {null, "0.0%", "4.0%", "20.0%"};
            TripRecorder.TripSummary[] sums = new TripRecorder.TripSummary[loads.length];
            for (int li = 0; li < loads.length; li++) {
                TripRecorder r = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
                r.setMetadata("ELM327", "ASX", "", "04 0D 10 49", TripRecorder.FuelType.DIESEL, true);
                for (int s = 0; s <= 60; s += 5) {
                    List<VehicleCheck.TelemetryItem> its = new ArrayList<>();
                    its.add(new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false));
                    its.add(new VehicleCheck.TelemetryItem("Engine speed", "1800 rpm", "Engine", false));
                    its.add(new VehicleCheck.TelemetryItem("Pedal position D", "0.0%", "Engine", false));
                    its.add(new VehicleCheck.TelemetryItem("Air mass flow", "28.00 g/s", "Air & Turbo", false));
                    if (loads[li] != null) its.add(new VehicleCheck.TelemetryItem("Engine load", loads[li], "Engine", false));
                    r.record(t0 + s * 1000L, "s" + s, its, null);
                }
                sums[li] = r.buildSummary("Done", t0 + 60_000L, "end");
            }
            // Missing load: excluded from coverage (0% coverage), never 100%!
            assert sums[0].fuelCoveragePct == 0 && sums[0].estimatedFuelLiters == 0.0
                    : "Missing load must not claim covered zero fuel: cov=" + sums[0].fuelCoveragePct + " src=" + sums[0].fuelSource;
            // 0% and 4% load: confirmed overrun fuel cut -> 0.0 L with 100% coverage
            assert sums[1].estimatedFuelLiters == 0.0 && sums[1].fuelCoveragePct == 100 : "cov=" + sums[1].fuelCoveragePct;
            assert sums[2].estimatedFuelLiters == 0.0 && sums[2].fuelCoveragePct == 100 : "cov=" + sums[2].fuelCoveragePct;
            // 20% load: ~0.0428 L with 100% coverage
            assert sums[3].estimatedFuelLiters > 0.038 && sums[3].estimatedFuelLiters < 0.050 && sums[3].fuelCoveragePct == 100;

            // Direct ECU 01 5E takes precedence even when pedal=0% and load=0%
            TripRecorder direct = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
            direct.setMetadata("ELM327", "ASX", "", "04 0D 10 49 5E", TripRecorder.FuelType.DIESEL, true);
            for (int s = 0; s <= 60; s += 5) {
                direct.record(t0 + s * 1000L, "d" + s, Arrays.asList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false),
                        new VehicleCheck.TelemetryItem("Engine load", "0.0%", "Engine", false),
                        new VehicleCheck.TelemetryItem("Pedal position D", "0.0%", "Engine", false),
                        new VehicleCheck.TelemetryItem("Engine fuel rate", "3.60 L/h", "Fuel & Emissions", false)), null);
            }
            TripRecorder.TripSummary directSum = direct.buildSummary("Done", t0 + 60_000L, "end");
            assert Math.abs(directSum.estimatedFuelLiters - 0.06) < 0.005
                    && directSum.fuelSource.contains("ECU Fuel Rate (01 5E)") : directSum.fuelSource;
        }

        // 32s (#143). Native map 20-tile budget fits route zoom independently and scales tileZoom cleanly
        {
            MapProjection.Viewport vp143 = MapProjection.Viewport.fit(45.000, 45.016, 10.000, 10.026, 1280.0, 920.0, 88.0, 20);
            assert vp143.zoom == 15 : "Route zoom must remain 15 independent of 20-tile budget, got " + vp143.zoom;
            double spanX = Math.abs(vp143.projectX(10.026) - vp143.projectX(10.000));
            double spanY = Math.abs(vp143.projectY(45.000) - vp143.projectY(45.016));
            assert spanX > 590.0 && spanX < 620.0 && spanY > 510.0 && spanY < 540.0
                    : "Route must span ~606x527 px, got " + spanX + "x" + spanY;
            assert vp143.tileCount() <= 20 : "Tile count must respect 20-tile budget, got " + vp143.tileCount();
            assert vp143.tileZoom < vp143.zoom && vp143.tileDrawSizePx() == 256.0 * (1 << (vp143.zoom - vp143.tileZoom));
            // Verify tile pixel grid aligns with geographic world coordinates at both zooms
            double worldTileLeft = vp143.tileLeftPx(vp143.tileX0);
            double worldTileRight = vp143.tileLeftPx(vp143.tileX1 + 1);
            assert worldTileLeft <= 0.5 && worldTileRight >= 1279.5 : "Tiles must cover full viewport width";
        }

        // 32t (#144). Opting out of OSM road maps cancels queued requests and stops PDF loop from opening connections
        {
            File dir144 = new File(System.getProperty("java.io.tmpdir"), "dc_144_" + System.nanoTime());
            dir144.mkdirs();
            java.util.concurrent.ExecutorService ex144 = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                final java.util.concurrent.CountDownLatch twoStarted = new java.util.concurrent.CountDownLatch(2);
                final java.util.concurrent.CountDownLatch releaseWorkers = new java.util.concurrent.CountDownLatch(1);
                final java.util.concurrent.atomic.AtomicInteger connections = new java.util.concurrent.atomic.AtomicInteger(0);
                final byte[] validTile = new byte[64];
                Arrays.fill(validTile, (byte) 0x55);
                System.arraycopy(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}, 0, validTile, 0, 8);

                TileCacheCore core144 = new TileCacheCore(new TileCacheCore.TileFetcher() {
                    @Override
                    public TileCacheCore.FetchResponse fetch(int z, int x, int y, String etag, String lm, int ct, int rt) {
                        connections.incrementAndGet();
                        twoStarted.countDown();
                        try { releaseWorkers.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
                        return new TileCacheCore.FetchResponse(200, validTile, "max-age=3600", "", "\"e1\"", "");
                    }
                }, TileCacheCore.SYSTEM_CLOCK, ex144, 600, 16L * 1024 * 1024, 7L * 86400_000L, 30_000L);

                core144.setRoadMapEnabled(true);
                Object owner = new Object();
                for (int i = 0; i < 5; i++) {
                    core144.requestAsync(dir144, 14, 100 + i, 200, owner, null);
                }
                assert twoStarted.await(5, java.util.concurrent.TimeUnit.SECONDS);
                // Switch road maps OFF while 2 are in flight and 3 are queued
                core144.setRoadMapEnabled(false);
                releaseWorkers.countDown();
                ex144.shutdown();
                assert ex144.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
                assert connections.get() == 2 : "Queued 3 requests must NOT open connections after opt-out, got " + connections.get();
                // Sync PDF fetch after opt-out must open 0 connections
                assert core144.fetchTileSync(dir144, 14, 500, 200, true, 0L) == null;
                assert connections.get() == 2 : "Sync PDF fetch must open 0 connections after opt-out";
            } finally {
                ex144.shutdownNow();
                deleteDirRecursive(dir144);
            }
        }

        // 32u (#145). Multi-listener fan-out, detach cleanup, single download per tile, and failure callbacks
        {
            File dir145 = new File(System.getProperty("java.io.tmpdir"), "dc_145_" + System.nanoTime());
            dir145.mkdirs();
            java.util.concurrent.ExecutorService ex145 = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                final java.util.concurrent.CountDownLatch gate = new java.util.concurrent.CountDownLatch(1);
                final java.util.concurrent.atomic.AtomicInteger reqCount = new java.util.concurrent.atomic.AtomicInteger(0);
                final java.util.concurrent.atomic.AtomicBoolean failMode = new java.util.concurrent.atomic.AtomicBoolean(false);
                final byte[] tileBytes = new byte[64];
                Arrays.fill(tileBytes, (byte) 0x22);
                System.arraycopy(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}, 0, tileBytes, 0, 8);

                TileCacheCore core145 = new TileCacheCore(new TileCacheCore.TileFetcher() {
                    @Override
                    public TileCacheCore.FetchResponse fetch(int z, int x, int y, String etag, String lm, int ct, int rt) {
                        reqCount.incrementAndGet();
                        try { gate.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
                        if (failMode.get()) return new TileCacheCore.FetchResponse(503, null, "", "", "", "");
                        return new TileCacheCore.FetchResponse(200, tileBytes, "max-age=3600", "", "\"v\"", "");
                    }
                }, TileCacheCore.SYSTEM_CLOCK, ex145, 600, 16L * 1024 * 1024, 7L * 86400_000L, 30_000L);
                core145.setRoadMapEnabled(true);

                Object view1 = new Object(), view2 = new Object();
                final java.util.concurrent.atomic.AtomicInteger v1Cbs = new java.util.concurrent.atomic.AtomicInteger(0);
                final java.util.concurrent.atomic.AtomicInteger v2Ok = new java.util.concurrent.atomic.AtomicInteger(0);
                final java.util.concurrent.CountDownLatch v2Done = new java.util.concurrent.CountDownLatch(5);
                for (int i = 0; i < 5; i++) {
                    core145.requestAsync(dir145, 13, 10 + i, 20, view1, (k, ok, d) -> v1Cbs.incrementAndGet());
                    core145.requestAsync(dir145, 13, 10 + i, 20, view2, (k, ok, d) -> {
                        if (ok) v2Ok.incrementAndGet();
                        v2Done.countDown();
                    });
                }
                core145.cancelListenersForOwner(view1);
                gate.countDown();
                assert v2Done.await(5, java.util.concurrent.TimeUnit.SECONDS);
                assert v2Ok.get() == 5 && v1Cbs.get() == 0 && reqCount.get() == 5
                        : "v2Ok=" + v2Ok.get() + " v1=" + v1Cbs.get() + " reqs=" + reqCount.get();

                // Failure notification test (503) -> replacement view gets 5 failure callbacks, detached gets 0
                failMode.set(true);
                final java.util.concurrent.atomic.AtomicInteger v2Fail = new java.util.concurrent.atomic.AtomicInteger(0);
                final java.util.concurrent.CountDownLatch failDone = new java.util.concurrent.CountDownLatch(5);
                for (int i = 0; i < 5; i++) {
                    core145.requestAsync(dir145, 13, 50 + i, 20, view2, (k, ok, d) -> {
                        if (!ok) v2Fail.incrementAndGet();
                        failDone.countDown();
                    });
                }
                assert failDone.await(5, java.util.concurrent.TimeUnit.SECONDS);
                assert v2Fail.get() == 5 : "Expected 5 failure notifications, got " + v2Fail.get();
            } finally {
                ex145.shutdownNow();
                deleteDirRecursive(dir145);
            }
        }

        // 32v (#146). Shared IN_FLIGHT dedup, 503 retry backoff across consecutive PDF exports, and overall deadline
        {
            File dir146 = new File(System.getProperty("java.io.tmpdir"), "dc_146_" + System.nanoTime());
            dir146.mkdirs();
            java.util.concurrent.ExecutorService ex146 = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                final long[] clockMs = {1_700_000_000_000L, 10_000L};
                final java.util.concurrent.atomic.AtomicInteger req503 = new java.util.concurrent.atomic.AtomicInteger(0);
                TileCacheCore core146 = new TileCacheCore(new TileCacheCore.TileFetcher() {
                    @Override
                    public TileCacheCore.FetchResponse fetch(int z, int x, int y, String etag, String lm, int ct, int rt) {
                        req503.incrementAndGet();
                        return new TileCacheCore.FetchResponse(503, null, "", "", "", "");
                    }
                }, new TileCacheCore.Clock() {
                    @Override public long nowMs() { return clockMs[0]; }
                    @Override public long monoMs() { return clockMs[1]; }
                }, ex146, 600, 16L * 1024 * 1024, 7L * 86400_000L, 30_000L);
                core146.setRoadMapEnabled(true);

                // Export 1: 10 tiles -> 10 requests (all 503)
                long deadline = clockMs[1] + 10_000L;
                for (int i = 0; i < 10; i++) {
                    assert core146.fetchTileSync(dir146, 12, i, 5, true, deadline) == null;
                }
                assert req503.get() == 10;
                // Immediate Export 2 (within 30s backoff): 0 requests!
                for (int i = 0; i < 10; i++) {
                    assert core146.fetchTileSync(dir146, 12, i, 5, true, deadline) == null;
                }
                assert req503.get() == 10 : "Second export within 30s must make 0 HTTP requests, got " + req503.get();

                // Expired overall deadline: 0 requests even for fresh tile keys!
                clockMs[1] += 35_000L;
                assert core146.fetchTileSync(dir146, 12, 99, 5, true, clockMs[1] - 1L) == null;
                assert req503.get() == 10 : "Expired overall deadline must make 0 HTTP requests";
            } finally {
                ex146.shutdownNow();
                deleteDirRecursive(dir146);
            }
        }

        // 32w (#147). PendingPdfExport survives RetainedDiagnostics.clear() / trip switch and resumes exactly once
        {
            RetainedDiagnostics rd147 = RetainedDiagnostics.shared();
            try {
                long eid = rd147.beginPendingPdfExport("trip-A", "Trip-A.pdf");
                rd147.clear(); // Simulates backgrounding/recreation/switching trip
                byte[] pdfBytes = "%PDF-1.4\nstub".getBytes(StandardCharsets.US_ASCII);
                assert rd147.completePendingPdfExport(eid, pdfBytes);
                RetainedDiagnostics.PendingPdfExport ready = rd147.consumeReadyPendingPdfExport();
                assert ready != null && ready.tripId.equals("trip-A") && ready.fileName.equals("Trip-A.pdf")
                        && Arrays.equals(ready.pdfBytes, pdfBytes);
                assert rd147.consumeReadyPendingPdfExport() == null : "Must consume pending PDF export exactly once";
            } finally {
                rd147.cancelPendingPdfExport(0L);
            }
        }

        // 32x (#148). HTTP expiry preservation across reads, conditional 304 revalidation, 7-day fallback, and no premature 25% eviction
        {
            File dir148 = new File(System.getProperty("java.io.tmpdir"), "dc_148_" + System.nanoTime());
            dir148.mkdirs();
            java.util.concurrent.ExecutorService ex148 = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                final long[] now = {1_700_000_000_000L, 1_000L};
                final List<String> seenIfNoneMatch = new ArrayList<>();
                final List<String> seenIfModSince = new ArrayList<>();
                final java.util.concurrent.atomic.AtomicInteger fetches = new java.util.concurrent.atomic.AtomicInteger(0);
                final byte[] tilePng = new byte[64];
                Arrays.fill(tilePng, (byte) 0x7A);
                System.arraycopy(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}, 0, tilePng, 0, 8);

                TileCacheCore core148 = new TileCacheCore(new TileCacheCore.TileFetcher() {
                    @Override
                    public TileCacheCore.FetchResponse fetch(int z, int x, int y, String etag, String lm, int ct, int rt) {
                        fetches.incrementAndGet();
                        if (etag != null && !etag.isEmpty()) seenIfNoneMatch.add(etag);
                        if (lm != null && !lm.isEmpty()) seenIfModSince.add(lm);
                        if (etag != null && etag.equals("\"abc\"")) {
                            return new TileCacheCore.FetchResponse(304, null, "max-age=7200", "", "\"abc\"", lm);
                        }
                        if (x == 1) {
                            return new TileCacheCore.FetchResponse(200, tilePng, "max-age=3600", "", "\"abc\"", "Wed, 21 Oct 2025 07:28:00 GMT");
                        }
                        // Missing expiry metadata -> 7-day fallback
                        return new TileCacheCore.FetchResponse(200, tilePng, "", "", "", "");
                    }
                }, new TileCacheCore.Clock() {
                    @Override public long nowMs() { return now[0]; }
                    @Override public long monoMs() { return now[1]; }
                }, ex148, 350, 16L * 1024 * 1024, TileCacheCore.DEFAULT_FALLBACK_TTL_MS, 30_000L);
                core148.setRoadMapEnabled(true);

                // Initial fetch with Cache-Control: max-age=3600 & ETag/Last-Modified
                TileCacheCore.TileData d1 = core148.fetchTileSync(dir148, 12, 1, 1, true, 0L);
                assert d1 != null && d1.expiresAtMs == now[0] + 3_600_000L;
                long origExp = d1.expiresAtMs;
                // Repeated read 1000s later MUST preserve expiry without network
                now[0] += 1_000_000L;
                now[1] += 1_000_000L;
                TileCacheCore.TileData d2 = core148.fetchTileSync(dir148, 12, 1, 1, true, 0L);
                assert d2 != null && d2.expiresAtMs == origExp && fetches.get() == 1
                        : "Repeated read must preserve expiry without re-fetching";
                // Advance past expiry -> triggers conditional request with If-None-Match & If-Modified-Since and honors 304
                now[0] += 3_000_000L;
                now[1] += 3_000_000L;
                TileCacheCore.TileData d3 = core148.fetchTileSync(dir148, 12, 1, 1, true, 0L);
                assert d3 != null && fetches.get() == 2 && d3.expiresAtMs == now[0] + 7_200_000L;
                assert seenIfNoneMatch.contains("\"abc\"") && seenIfModSince.contains("Wed, 21 Oct 2025 07:28:00 GMT");

                // Missing expiry uses 7-day fallback; inserting 301 fresh tiles keeps ALL 301 (not 225!)
                File dir301 = new File(dir148, "sub301");
                dir301.mkdirs();
                for (int i = 0; i < 301; i++) {
                    TileCacheCore.TileData td = core148.fetchTileSync(dir301, 14, 10 + i, 50, true, 0L);
                    assert td != null && td.expiresAtMs == now[0] + TileCacheCore.DEFAULT_FALLBACK_TTL_MS;
                }
                File tileDir301 = new File(dir301, TileCacheCore.TILE_DIR_NAME);
                int pngCount = 0;
                for (File f : tileDir301.listFiles()) if (f.getName().endsWith(".png")) pngCount++;
                assert pngCount == 301 : "301 fresh tiles must NOT be prematurely evicted to 225, got " + pngCount;
                // Exceeding maxDiskTiles (350) bounds disk storage strictly to <= 350
                for (int i = 301; i < 365; i++) {
                    core148.fetchTileSync(dir301, 14, 10 + i, 50, true, 0L);
                }
                int boundedCount = 0;
                for (File f : tileDir301.listFiles()) if (f.getName().endsWith(".png")) boundedCount++;
                assert boundedCount <= 350 && boundedCount >= 349 : "Cache must stay bounded at 350, got " + boundedCount;
            } finally {
                ex148.shutdownNow();
                deleteDirRecursive(dir148);
            }
        }

        // 32y (#149) & 32z (#150). OSM license URL in PDF/HTML + antimeridian date-line crossing in both directions
        {
            for (int dir = 0; dir < 2; dir++) {
                double lonA = (dir == 0) ? -179.999 : 179.999;
                double lonB = (dir == 0) ? 179.999 : -179.999;
                List<double[]> dlPts = Arrays.asList(new double[]{0.0, lonA, 60.0}, new double[]{0.0, lonB, 65.0});
                MapProjection.Viewport vpDl = MapProjection.Viewport.fitRoute(dlPts, 1022.0, 372.0, 32.0, 24);
                double xA = vpDl.projectX(lonA);
                double xB = vpDl.projectX(lonB);
                assert xA >= 30.0 && xA <= 992.0 && xB >= 30.0 && xB <= 992.0
                        : "Date-line dir=" + dir + " endpoints must stay inside viewport: xA=" + xA + " xB=" + xB;
                assert vpDl.zoom >= 15 && vpDl.tileCount() <= 24 : "Date-line zoom=" + vpDl.zoom + " tiles=" + vpDl.tileCount();

                // Verify direct 2-point Viewport.fit also unwraps antimeridian
                MapProjection.Viewport vpFit = MapProjection.Viewport.fit(0.0, 0.0, -179.999, 179.999, 1022.0, 372.0, 32.0, 24);
                assert vpFit.projectX(-179.999) >= 30.0 && vpFit.projectX(179.999) <= 992.0;

                // Verify PDF (offline vector AND road-map bgMap with #149 license URL) + HTML (#149 + #150)
                TripRecorder dlRec = new TripRecorder(t0, "2026-12-28 18:00:00 +0100", InspectionReport.APP_VERSION);
                dlRec.record(t0, "t0", Collections.singletonList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "Engine", false)),
                        gpsFix(t0, 0.0, lonA, 5.0, 60.0, 4.0f));
                dlRec.record(t0 + 10_000L, "t10", Collections.singletonList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "65 km/h", "Engine", false)),
                        gpsFix(t0 + 10_000L, 0.0, lonB, 5.0, 65.0, 4.0f));
                TripRecorder.TripSummary dlSum = dlRec.buildSummary("Done", t0 + 10_000L, "end");
                byte[] offlinePdf = TripReport.pdfBytes(dlSum);
                assertValidPdf(offlinePdf, 1);
                assertPdfBodyWithinBounds(offlinePdf);
                assert !extractPdfText(offlinePdf).contains("openstreetmap.org/copyright")
                        : "Offline vector PDF should not claim OSM tile attribution";

                byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10,
                        'J', 'F', 'I', 'F', 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, (byte) 0xFF, (byte) 0xD9};
                PdfReportWriter.MapBackgroundImage dlBg = new PdfReportWriter.MapBackgroundImage(fakeJpeg, 1022, 372, vpDl);
                byte[] roadPdf = TripReport.pdfBytes(dlSum, dlBg);
                assertValidPdf(roadPdf, 1);
                assertPdfBodyWithinBounds(roadPdf);
                String roadText = extractPdfText(roadPdf);
                assert roadText.contains("OpenStreetMap contributors")
                        && roadText.contains("https://www.openstreetmap.org/copyright")
                        : "Road-map PDF must print contributor credit and full license URL: " + roadText;

                String dlHtml = TripReport.formatHtml(dlSum);
                assert dlHtml.contains("https://www.openstreetmap.org/copyright")
                        && dlHtml.contains("id=\"osmAttr\" style=\"display:none\"")
                        && dlHtml.contains("function nearestLon(")
                        : "HTML must include hidden-when-offline OSM copyright link and date-line nearestLon";
            }
        }
    }

    private static TripRecorder.GpsFix gpsFix(long tsMs, double lat, double lon, double altM, double speedKmh, float accM) {
        return new TripRecorder.GpsFix(tsMs, lat, lon, altM, true, speedKmh, true, 0f, false, accM, true, "gps");
    }

    private static void deleteDirRecursive(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File c : children) {
                if (c.isDirectory()) deleteDirRecursive(c);
                else c.delete();
            }
        }
        dir.delete();
    }

    /**
     * Extracts and joins all rendered PDF literal strings ((...) Tj) with spaces so wrapped phrases can be asserted cleanly.
     */
    private static String extractPdfText(byte[] pdf) {
        String raw = new String(pdf, StandardCharsets.ISO_8859_1);
        StringBuilder sb = new StringBuilder();
        int idx = 0;
        while ((idx = raw.indexOf(" Td (", idx)) != -1) {
            int p = idx + 5;
            if (sb.length() > 0) sb.append(' ');
            while (p < raw.length()) {
                char c = raw.charAt(p++);
                if (c == '\\' && p < raw.length()) {
                    char next = raw.charAt(p++);
                    if (next >= '0' && next <= '7' && p + 1 < raw.length()) {
                        int oct = Integer.parseInt("" + next + raw.charAt(p) + raw.charAt(p + 1), 8);
                        p += 2;
                        sb.append((char) oct);
                    } else {
                        sb.append(next);
                    }
                } else if (c == ')') {
                    break;
                } else {
                    sb.append(c);
                }
            }
            idx = p;
        }
        return sb.toString();
    }

    // ========================================================================================================
    // Section 33: v1.5.0 Features (4N13 Mode 21, ETACS Live & Body Status, Interactive Map, Notes/Tags, Trends, Vault ZIP)
    // ========================================================================================================
    private static void runV150FeatureTests(long t0) throws Exception {
        // 33a. EnhancedEngineScan curated 4N13 scan: extended session fallback (7F 21 7E -> 10 03 -> 61 10 multi-frame),
        //      strict read-only command discipline, guaranteed 10 01 cleanup, and VIN masking
        final List<String> engTx = new ArrayList<>();
        final boolean[] engExtOpen = {false};
        Etacs.Exchange engMock = cmd -> {
            engTx.add(cmd);
            if (cmd.startsWith("AT")) return "OK";
            if ("1003".equals(cmd)) { engExtOpen[0] = true; return singleFrameFor("7E8", "5003"); }
            if ("1001".equals(cmd)) { engExtOpen[0] = false; return singleFrameFor("7E8", "5001"); }
            if ("2110".equals(cmd)) {
                if (!engExtOpen[0]) return singleFrameFor("7E8", "7F217E");
                return framesFor("7E8", "61100102030405060708090A");
            }
            if ("2102".equals(cmd)) return singleFrameFor("7E8", "6102123456");
            if ("211A".equals(cmd)) return singleFrameFor("7E8", "611A0010");
            if (cmd.startsWith("21")) return singleFrameFor("7E8", "7F2131");
            return "NO DATA";
        };
        EnhancedEngineScan engScan = new EnhancedEngineScan(engMock, engMock, null, () -> false, ms -> {}, () -> 1000L);
        EnhancedEngineScan.Report engRep = engScan.run(
                EnhancedEngineScan.ProbeScope.CURATED_4N13, "2026-12-29 10:00:00 +0000",
                "ELM327 v1.5 · 12.6 V", "JMBXNGA2WCZ000001");
        assert engRep.respondingCount == 3 : "Expected 3 responding curated 4N13 blocks, got " + engRep.respondingCount;
        assert engRep.nrcCount == EnhancedEngineScan.CURATED_4N13_PIDS.size() - 3 : "Unexpected NRC count: " + engRep.nrcCount;
        assert engRep.sessionUsed.contains("10 03") : "Expected UDS 10 03 fallback: " + engRep.sessionUsed;
        assert !engExtOpen[0] && engTx.contains("1001") : "Expected guaranteed 10 01 session close";
        assert engRep.text.contains("01 02 03 04 05 06 07 08 09 0A") : "Multi-frame 21 10 payload missing";
        assert !engRep.text.contains("JMBXNGA2WCZ000001") && engRep.text.contains("JMBXNGA2WCZ******")
                : "VIN must be masked in Mode 21 export";
        for (String c : engTx) {
            assert !c.startsWith("3B") && !c.startsWith("2E") && !c.startsWith("27")
                    && !c.startsWith("30") && !c.startsWith("31") : "Forbidden write/security cmd in read-only scan: " + c;
        }

        // 33b. EnhancedEngineScan live byte/bit watch detects bit transition (0x10 -> 0x18, bit 3: 0->1)
        final int[] engCycle = {0};
        final long[] engMono = {0L};
        final boolean[] engStop = {false};
        Etacs.Exchange engLiveMock = cmd -> {
            if (cmd.startsWith("AT")) return "OK";
            if ("211A".equals(cmd)) {
                engCycle[0]++;
                if (engCycle[0] == 1) return singleFrameFor("7E8", "611A0010");
                engMono[0] += 500L;
                engStop[0] = true;
                return singleFrameFor("7E8", "611A0018");
            }
            return "NO DATA";
        };
        EnhancedEngineScan liveEng = new EnhancedEngineScan(engLiveMock, engLiveMock, null,
                () -> engStop[0], ms -> {}, () -> engMono[0]);
        EnhancedEngineScan.Report liveEngRep = liveEng.run(
                EnhancedEngineScan.ProbeScope.LIVE_WATCH, "2026-12-29 10:05:00 +0000", "ELM327 v1.5", "");
        assert !liveEngRep.liveActive : "Final live report must not remain liveActive";
        assert liveEngRep.changeLog.size() == 1 : "Expected 1 live change event, got " + liveEngRep.changeLog.size();
        assert liveEngRep.changeLog.get(0).detail.contains("B[1]: 10→18")
                && liveEngRep.changeLog.get(0).detail.contains("b3:0→1")
                : "Expected bit 3 transition detail, got: " + liveEngRep.changeLog.get(0).detail;

        // 33c. EtacsLiveData ETACS Live Switch Monitor: opens 10 92, skips 21 B0 / 21 B2, detects bit toggle, closes 10 81
        final List<String> etacsTx = new ArrayList<>();
        final int[] etacsPoll2105 = {0};
        final boolean[] etacsStop = {false};
        final long[] etacsMono = {0L};
        Etacs.Exchange etacsLiveMock = cmd -> {
            etacsTx.add(cmd);
            if (cmd.startsWith("AT")) return "OK";
            if ("1092".equals(cmd)) return singleFrameFor("504", "5092");
            if ("1081".equals(cmd)) return singleFrameFor("504", "5081");
            if ("1A87".equals(cmd)) return framesFor("504", ID);
            if ("1A9C".equals(cmd)) return framesFor("504", SW);
            if ("1A90".equals(cmd)) return framesFor("504", VIN_HEX);
            if ("2105".equals(cmd)) {
                etacsPoll2105[0]++;
                if (etacsPoll2105[0] == 1) return singleFrameFor("504", "61050000");
                etacsMono[0] += 400L;
                etacsStop[0] = true;
                return singleFrameFor("504", "61050004"); // byte[1] bit 2: 0 -> 1
            }
            if (cmd.startsWith("21")) return singleFrameFor("504", "7F2112");
            return "NO DATA";
        };
        EtacsLiveData etacsLive = new EtacsLiveData(etacsLiveMock, etacsLiveMock, null,
                () -> etacsStop[0], ms -> {}, () -> etacsMono[0]);
        EtacsLiveData.Report etacsRep = etacsLive.run(
                EtacsLiveData.ScanMode.ETACS_LIVE_WATCH, "2026-12-29 10:10:00 +0000", "ELM327 v1.5", "");
        assert !etacsTx.contains("21B0") && !etacsTx.contains("21B2")
                : "ETACS coding tables 21 B0 and 21 B2 must be excluded from live data watch";
        assert etacsTx.contains("1081") : "ETACS session 10 81 close missing";
        assert etacsRep.modules.size() == 1 && "8637A644".equals(etacsRep.modules.get(0).partNumber)
                : "Expected ETACS part 8637A644, got " + etacsRep.modules.get(0).partNumber;
        assert etacsRep.toggles.size() == 1 : "Expected 1 bit toggle, got " + etacsRep.toggles.size();
        assert etacsRep.toggles.get(0).byteIndex == 1 && etacsRep.toggles.get(0).bitIndex == 2
                && etacsRep.toggles.get(0).oldBit == 0 && etacsRep.toggles.get(0).newBit == 1
                : "Unexpected toggle details: " + etacsRep.toggles.get(0).summary;
        assert !etacsRep.text.contains("JMBXNGA2WCZ000001") && etacsRep.text.contains("JMBXNGA2WCZ******")
                : "VIN must be masked in ETACS live report";

        // 33d. EtacsLiveData Companion Body Modules Snapshot (ETACS + Meter + A/C + silent TPMS + ABS)
        final String[] curTx = {""};
        final List<String> bodyClosed = new ArrayList<>();
        Etacs.Exchange bodyMock = cmd -> {
            if (cmd.startsWith("ATSH")) { curTx[0] = cmd.substring(4); return "OK"; }
            if (cmd.startsWith("AT")) return "OK";
            if ("1092".equals(cmd)) {
                if ("620".equals(curTx[0])) return singleFrameFor("504", "5092");
                if ("6A0".equals(curTx[0])) return singleFrameFor("514", "5092");
                if ("688".equals(curTx[0])) return singleFrameFor("511", "5092");
                if ("784".equals(curTx[0])) return singleFrameFor("785", "5092");
                return "NO DATA"; // TPMS 600 silent
            }
            if ("1081".equals(cmd)) { bodyClosed.add(curTx[0]); return "OK"; }
            if ("1A87".equals(cmd) && "620".equals(curTx[0])) return framesFor("504", ID);
            if ("2101".equals(cmd) && "620".equals(curTx[0])) return singleFrameFor("504", "6101AA55");
            if ("21A3".equals(cmd) && "6A0".equals(curTx[0])) return singleFrameFor("514", "61A3112233");
            if ("2110".equals(cmd) && "688".equals(curTx[0])) return singleFrameFor("511", "61104455");
            if ("2101".equals(cmd) && "784".equals(curTx[0])) return singleFrameFor("785", "610100000000");
            return "NO DATA";
        };
        EtacsLiveData bodyScan = new EtacsLiveData(bodyMock, bodyMock, null, () -> false, ms -> {}, () -> 0L);
        EtacsLiveData.Report bodyRep = bodyScan.run(
                EtacsLiveData.ScanMode.BODY_STATUS_SNAPSHOT, "2026-12-29 10:15:00 +0000", "ELM327 v1.5", "");
        assert bodyRep.modules.size() == 5 : "Expected 5 body modules (ETACS + 4 companions)";
        assert bodyRep.respondedModules() == 4 : "Expected 4 responding modules (TPMS silent), got " + bodyRep.respondedModules();
        assert bodyRep.totalRespondingPids() == 4 : "Expected 4 total Mode 21 blocks across body modules";
        assert bodyClosed.contains("620") && bodyClosed.contains("6A0") && bodyClosed.contains("688") && bodyClosed.contains("784")
                : "All opened body module sessions must close cleanly: " + bodyClosed;

        // 33e. MapProjection interactive transformed(scale, panX, panY, maxTiles) & nearestPointIndex hit-testing
        List<double[]> routePts = Arrays.asList(
                new double[]{59.3293, 18.0686, 50.0},
                new double[]{59.3350, 18.0750, 65.0},
                new double[]{59.3410, 18.0820, 80.0}
        );
        MapProjection.Viewport baseVp = MapProjection.Viewport.fitRoute(routePts, 800.0, 500.0, 32.0, 20);
        MapProjection.Viewport zoom2Vp = baseVp.transformed(2.0, 0.0, 0.0, 20);
        assert zoom2Vp.zoom >= baseVp.zoom : "2x zoom should increase integer zoom";
        assert Math.abs((baseVp.metersPerPx() / zoom2Vp.metersPerPx()) - 2.0) < 0.05
                : "2x zoom should halve metersPerPx";
        assert zoom2Vp.tileCount() <= 20 : "Transformed viewport must honor maxTiles budget: " + zoom2Vp.tileCount();
        MapProjection.Viewport panVp = baseVp.transformed(2.0, 45.0, -30.0, 20);
        double midLat = 59.3350, midLon = 18.0750;
        assert Math.abs((panVp.projectX(midLon) - zoom2Vp.projectX(midLon)) - 45.0) < 0.5
                : "panX=+45 must shift projected X right by 45 px";
        assert Math.abs((panVp.projectY(midLat) - zoom2Vp.projectY(midLat)) - (-30.0)) < 0.5
                : "panY=-30 must shift projected Y up by 30 px";
        double tapX = panVp.projectX(routePts.get(1)[1]) + 3.0;
        double tapY = panVp.projectY(routePts.get(1)[0]) - 2.0;
        assert panVp.nearestPointIndex(routePts, tapX, tapY, 24.0) == 1 : "Expected hit on middle route point";
        assert panVp.nearestPointIndex(routePts, -500.0, -500.0, 24.0) == -1 : "Far tap must return -1";
        // Date-line route survives zoom & pan cleanly
        List<double[]> dlPts = Arrays.asList(
                new double[]{10.0, 179.99, 60.0},
                new double[]{10.01, -179.99, 70.0}
        );
        MapProjection.Viewport dlBase = MapProjection.Viewport.fitRoute(dlPts, 600.0, 400.0, 24.0, 20);
        MapProjection.Viewport dlVp = dlBase.transformed(2.5, 20.0, 10.0, 20);
        double dlBaseDx = Math.abs(dlBase.projectX(179.99) - dlBase.projectX(-179.99));
        double dlZoomDx = Math.abs(dlVp.projectX(179.99) - dlVp.projectX(-179.99));
        assert dlBaseDx < 600.0 && Math.abs(dlZoomDx - dlBaseDx * 2.5) < 1.0
                : "Date-line route must stay compact and scale 2.5x cleanly: base=" + dlBaseDx + " zoom=" + dlZoomDx;

        // 33f. TripRecorder notes & tags (#DCTRIP-3), atomic updateTripMetadata, backward compatibility & report exports
        File v150Dir = java.nio.file.Files.createTempDirectory("dc-v150-trips").toFile();
        try {
            TripRecorder tr1 = new TripRecorder(t0, t0, "2026-12-20 08:00:00 +0000", "1.5.0");
            tr1.setMetadata("ELM327 v1.5", "ETACS 8637A644", "JMBXNGA2WCZ000001", "01 05 0C 0D 3C 5E",
                    TripRecorder.FuelType.DIESEL, true);
            tr1.record(t0, t0, "2026-12-20 08:00:00 +0000", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "72 km/h", "Driving", false),
                    new VehicleCheck.TelemetryItem("Engine speed", "1850 rpm", "Engine", false),
                    new VehicleCheck.TelemetryItem("Engine fuel rate", "4.3 L/h", "Fuel", false),
                    new VehicleCheck.TelemetryItem("Catalyst / DPF temp", "612.0 °C", "Exhaust", false)
            ), new TripRecorder.GpsFix(t0, 59.3293, 18.0686, 20.0, true, 72.0, true, 0f, false, 5f, true, "gps"));
            tr1.record(t0 + 600_000L, t0 + 600_000L, "2026-12-20 08:10:00 +0000", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "72 km/h", "Driving", false),
                    new VehicleCheck.TelemetryItem("Engine speed", "1850 rpm", "Engine", false),
                    new VehicleCheck.TelemetryItem("Engine fuel rate", "4.3 L/h", "Fuel", false),
                    new VehicleCheck.TelemetryItem("Catalyst / DPF temp", "620.0 °C", "Exhaust", false)
            ), new TripRecorder.GpsFix(t0 + 600_000L, 59.4370, 18.0686, 35.0, true, 72.0, true, 0f, false, 5f, true, "gps"));
            TripRecorder.TripSummary sum1 = tr1.buildSummary("Stopped by user", t0 + 600_000L, t0 + 600_000L, "2026-12-20 08:10:00 +0000");
            File saved1 = TripRecorder.saveToDirectory(v150Dir, sum1);
            assert saved1 != null && saved1.isFile() : "Failed to save trip 1";

            String rawNotes = "Highway commute\nDPF regen observed <script>x</script> \\ ok";
            String rawTags = "commute, highway, DPF-Regen, commute ";
            assert TripRecorder.updateTripMetadata(saved1, rawNotes, rawTags) : "updateTripMetadata failed";
            TripRecorder.TripSummary reloaded1 = TripRecorder.loadFromFile(saved1);
            assert reloaded1 != null && !reloaded1.truncated : "Reload after updateTripMetadata failed";
            assert reloaded1.notes.equals(rawNotes) : "Multiline notes mismatch: [" + reloaded1.notes + "]";
            assert reloaded1.tags.equals("commute, highway, DPF-Regen") : "Normalized tags mismatch: " + reloaded1.tags;
            assert reloaded1.samples.size() == sum1.samples.size() : "Sample count changed after metadata rewrite";
            List<TripRecorder.SavedTripEntry> listed = TripRecorder.listSaved(v150Dir);
            assert listed.size() == 1 && listed.get(0).tags.equals("commute, highway, DPF-Regen")
                    : "SavedTripEntry missing tags";

            // Verify tags & notes render safely in PDF, HTML (XSS-escaped), and Markdown
            String html1 = TripReport.formatHtml(reloaded1);
            assert html1.contains("commute, highway, DPF-Regen") && !html1.contains("<script>x</script>")
                    && html1.contains("&lt;script&gt;x&lt;/script&gt;") : "HTML notes/tags missing or unescaped";
            String md1 = TripReport.formatMarkdown(reloaded1);
            assert md1.contains("| Tags | commute, highway, DPF-Regen |") && md1.contains("| Notes |") : "MD missing tags/notes";
            String pdf1 = assertValidPdf(TripReport.pdfBytes(reloaded1), 1);
            assert pdf1.contains("commute, highway, DPF-Regen") && pdf1.contains("Highway commute") : "PDF missing tags/notes";

            // 33g. TripTrends multi-trip analytics & DPF regeneration intervals
            TripRecorder.TripSummary tA = makeSyntheticTrendTrip("T1", "2026-12-01 08:00:00 +0000",
                    "ETACS 8637A644", "commute, dpf-regen", 100.0, 3_600_000L, 6.0, 6.0, 610.0);
            TripRecorder.TripSummary tB = makeSyntheticTrendTrip("T2", "2026-12-05 08:00:00 +0000",
                    "ETACS 8637A644", "commute", 120.0, 4_200_000L, 5.5, 6.6, 340.0);
            TripRecorder.TripSummary tC = makeSyntheticTrendTrip("T3", "2026-12-10 08:00:00 +0000",
                    "ETACS 8637A644", "highway, dpf-regen", 100.0, 3_000_000L, 5.0, 5.0, 635.0);
            TripRecorder.TripSummary tD = makeSyntheticTrendTrip("T4", "2026-12-15 08:00:00 +0000",
                    "ETACS 8637A644", "commute", 85.0, 3_200_000L, 6.2, 5.27, 310.0);
            TripTrends.Report trendAll = TripTrends.analyze(Arrays.asList(tD, tB, tA, tC), "", "");
            assert trendAll.tripCount == 4 : "Expected 4 trips";
            assert Math.abs(trendAll.totalDistanceKm - 405.0) < 0.01 : "Total distance mismatch: " + trendAll.totalDistanceKm;
            assert trendAll.dpfTripsMonitored == 4 && trendAll.dpfRegenCount == 2
                    : "Expected 2 DPF regens, got " + trendAll.dpfRegenCount;
            assert Math.abs(trendAll.avgKmBetweenRegens - 220.0) < 0.01
                    : "Expected 220.0 km between regens (120 + 100), got " + trendAll.avgKmBetweenRegens;
            assert Math.abs(trendAll.kmSinceLastRegen - 85.0) < 0.01
                    : "Expected 85.0 km since last regen, got " + trendAll.kmSinceLastRegen;
            assert trendAll.fuelSeries.length == 4 && Math.abs(trendAll.bestFuelL100Km - 5.0) < 0.01
                    && Math.abs(trendAll.worstFuelL100Km - 6.2) < 0.01 : "Fuel series stats mismatch";
            TripTrends.Report trendTag = TripTrends.analyze(Arrays.asList(tA, tB, tC, tD), "", "commute");
            assert trendTag.tripCount == 3 : "Expected 3 trips tagged commute, got " + trendTag.tripCount;
            assert trendAll.formatMarkdownReport().contains("220.0 km") && trendAll.formatMarkdownReport().contains("85.0 km")
                    : "Trends Markdown missing DPF interval metrics";

            // 33h. TripVaultArchive ZIP export/import round-trip, deduplication, and zip-slip / corrupt rejection
            File saved2 = TripRecorder.saveToDirectory(v150Dir, tB);
            assert saved2 != null && saved2.isFile() : "Failed to save trip 2";
            byte[] zipBytes = TripVaultArchive.exportZip(v150Dir);
            assert zipBytes != null && zipBytes.length > 100 : "Vault ZIP export failed";

            File importDir = java.nio.file.Files.createTempDirectory("dc-v150-import").toFile();
            try {
                TripVaultArchive.ImportResult imp1 = TripVaultArchive.importZip(new ByteArrayInputStream(zipBytes), importDir);
                assert imp1.importedCount == 2 && imp1.skippedDuplicates == 0 && imp1.rejectedInvalid == 0
                        : "First import mismatch: " + imp1.summary;
                // Re-import must deduplicate cleanly by tripId
                TripVaultArchive.ImportResult imp2 = TripVaultArchive.importZip(new ByteArrayInputStream(zipBytes), importDir);
                assert imp2.importedCount == 0 && imp2.skippedDuplicates == 2 && imp2.rejectedInvalid == 0
                        : "Duplicate import mismatch: " + imp2.summary;

                // Malicious ZIP with zip-slip traversal, nested path, non-.dctrip, and truncated .dctrip
                ByteArrayOutputStream badZip = new ByteArrayOutputStream();
                try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(badZip)) {
                    for (String badName : new String[]{"../escape.dctrip", "sub/nested.dctrip", "evil.sh", "corrupt.dctrip"}) {
                        zos.putNextEntry(new java.util.zip.ZipEntry(badName));
                        zos.write("#DCTRIP-3\ntripId\tBAD\n".getBytes(StandardCharsets.UTF_8));
                        zos.closeEntry();
                    }
                }
                TripVaultArchive.ImportResult badRes = TripVaultArchive.importZip(
                        new ByteArrayInputStream(badZip.toByteArray()), importDir);
                assert badRes.importedCount == 0 && badRes.rejectedInvalid == 4
                        : "All 4 malicious/corrupt entries must be rejected: " + badRes.summary;
                assert !new File(importDir.getParentFile(), "escape.dctrip").exists()
                        : "Zip-slip file escaped destination directory!";
            } finally {
                deleteRec(importDir);
            }
        } finally {
            deleteRec(v150Dir);
        }
    }

    private static TripRecorder.TripSummary makeSyntheticTrendTrip(
            String tripId, String startedIso, String profileKey, String tags,
            double distKm, long durMs, double avgFuelL100, double estFuelL, double peakDpfC) {
        Map<String, TripRecorder.ChannelStats> ch = new LinkedHashMap<>();
        TripRecorder.ChannelStats dpf = new TripRecorder.ChannelStats("Catalyst / DPF temp", "°C");
        dpf.record(240.0, 0L, null);
        dpf.record(peakDpfC, durMs / 2, null);
        ch.put("Catalyst / DPF temp", dpf);
        return new TripRecorder.TripSummary(
                tripId, "1.5.0", startedIso, startedIso, "Stopped by user",
                "ELM327 v1.5", profileKey, "JMBXNGA2WCZ000001", "", "", "", TripRecorder.FuelType.DIESEL,
                durMs, durMs, 0L, 2, 0, 1.0,
                distKm, distKm, distKm, "GPS", 60.0, 60.0, 110.0, 110.0,
                false, 0.0, false, 0.0, 0.0, 0.0, 0.0,
                estFuelL, avgFuelL100, "ECU Fuel Rate (01 5E)", 100, 100, 100,
                new long[]{0L, 0L, durMs, 0L}, new long[]{0L, durMs, 0L, 0L},
                ch, Collections.<TripRecorder.AlertEvent>emptyList(), 0,
                Collections.<TripRecorder.Sample>emptyList(), "", false, false, "", tags);
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) deleteRec(k);
            }
        }
        f.delete();
    }

    /**
     * Verifies no body text (Td) or shaded rectangle (re) in any PDF page stream drops into the footer zone or negative Y (#85).
     */
    private static void assertPdfBodyWithinBounds(byte[] pdf) {
        String raw = new String(pdf, StandardCharsets.ISO_8859_1);
        java.util.regex.Matcher td = java.util.regex.Pattern.compile("([\\-0-9.]+) ([\\-0-9.]+) Td \\(").matcher(raw);
        while (td.find()) {
            float y = Float.parseFloat(td.group(2));
            // Footer baseline sits at y=22.00; all body text must stay >= 40.00 (never overlapping footer or < 0).
            boolean isFooter = Math.abs(y - 22f) < 0.05f;
            assert isFooter || (y >= 40f && y <= PdfReportWriter.PAGE_H)
                    : "PDF Td Y coordinate out of body bounds: y=" + y;
        }
        java.util.regex.Matcher re = java.util.regex.Pattern.compile("([\\-0-9.]+) ([\\-0-9.]+) ([\\-0-9.]+) ([\\-0-9.]+) re ").matcher(raw);
        while (re.find()) {
            float y = Float.parseFloat(re.group(2));
            assert y >= 40f && y <= PdfReportWriter.PAGE_H : "PDF rect Y coordinate out of body bounds: y=" + y;
        }
    }

    /**
     * Validates PDF 1.4 header, exact xref object byte offsets, trailer, page count, and returns decoded content text.
     */
    private static String assertValidPdf(byte[] pdf, int minPages) {
        assert pdf != null && pdf.length > 200 : "PDF too small";
        String raw = new String(pdf, StandardCharsets.ISO_8859_1);
        assert raw.startsWith("%PDF-1.4\n") : "Missing PDF-1.4 header";
        assert raw.endsWith("%%EOF\n") : "Missing %%EOF trailer";
        int startXrefIdx = raw.lastIndexOf("startxref\n");
        assert startXrefIdx > 0 : "Missing startxref";
        int eofIdx = raw.indexOf("%%EOF", startXrefIdx);
        int xrefOffset = Integer.parseInt(raw.substring(startXrefIdx + 10, eofIdx).trim());
        assert raw.startsWith("xref\n", xrefOffset) : "startxref offset does not point to xref table: " + xrefOffset;
        int trailerIdx = raw.indexOf("trailer\n", xrefOffset);
        assert trailerIdx > xrefOffset : "Missing trailer";
        String xrefBody = raw.substring(xrefOffset, trailerIdx);
        String[] lines = xrefBody.split("\n");
        int objNum = 0;
        for (int i = 2; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.length() < 18) continue;
            if (line.endsWith("n")) {
                int off = Integer.parseInt(line.substring(0, 10));
                String expected = objNum + " 0 obj\n";
                assert raw.startsWith(expected, off)
                        : "Object " + objNum + " xref offset mismatch at " + off + ": found '" + raw.substring(off, Math.min(raw.length(), off + 16)) + "'";
            }
            objNum++;
        }
        int countIdx = raw.indexOf("/Count ");
        assert countIdx > 0 : "Missing /Pages /Count";
        int countEnd = countIdx + 7;
        while (countEnd < raw.length() && Character.isDigit(raw.charAt(countEnd))) countEnd++;
        int pages = Integer.parseInt(raw.substring(countIdx + 7, countEnd));
        assert pages >= minPages : "Expected >= " + minPages + " PDF pages, got " + pages;
        // Unescape basic PDF literal escapes so substring checks match visible text
        return raw.replace("\\(", "(").replace("\\)", ")").replace("\\\\", "\\");
    }

    // ========================================================================================================
    // Section 34: v1.5.0 Audit Hardening Regression Tests (#151-#171)
    // ========================================================================================================
    private static void runV150AuditTests(long t0) throws Exception {
        // 34a (#151). ETACS_LIVE_DATA and BODY_STATUS_SCAN enforce stationary preflight (7E8, RPM=0, Speed=0)
        //             BEFORE sending any physical CAN setup (ATSH620) or diagnostic session (1092).
        String wrongSrcInit = "ELM327 v1.5>OBDII>AUTO>12.4V>OK>OK>OK>OK>OK>OK>6>7E906410000180000>";
        VehicleTest etacsWrongSrc = new VehicleTest(Mode.ETACS_LIVE_DATA, wrongSrcInit + "OK>");
        assert !etacsWrongSrc.commands.contains("ATSH620") && !etacsWrongSrc.commands.contains("1092")
                : "#151 wrong responder must block ETACS_LIVE_DATA before ATSH620/1092: " + etacsWrongSrc.commands;
        VehicleTest bodyWrongSrc = new VehicleTest(Mode.BODY_STATUS_SCAN, wrongSrcInit + "OK>");
        assert !bodyWrongSrc.commands.contains("ATSH620") && !bodyWrongSrc.commands.contains("1092")
                : "#151 wrong responder must block BODY_STATUS_SCAN before ATSH620/1092: " + bodyWrongSrc.commands;

        // Missing speed PID (0100 advertises only 0C = 0x00100000, omits 0D)
        String noSpeedInit = "ELM327 v1.5>OBDII>AUTO>12.4V>OK>OK>OK>OK>OK>OK>6>7E806410000100000>";
        VehicleTest etacsNoSpeed = new VehicleTest(Mode.ETACS_LIVE_DATA, noSpeedInit + "OK>");
        assert !etacsNoSpeed.commands.contains("ATSH620") && !etacsNoSpeed.commands.contains("1092")
                : "#151 missing speed PID must block ETACS_LIVE_DATA: " + etacsNoSpeed.commands;

        // Moving vehicle (010C=0000, 010D=1E = 30 km/h)
        String movingInit = INIT + "7E804410C0000>7E803410D1E>";
        VehicleTest etacsMoving = new VehicleTest(Mode.ETACS_LIVE_DATA, movingInit + "OK>");
        assert !etacsMoving.commands.contains("ATSH620") && !etacsMoving.commands.contains("1092")
                : "#151 nonzero speed must block ETACS_LIVE_DATA: " + etacsMoving.commands;
        VehicleTest bodyMoving = new VehicleTest(Mode.BODY_STATUS_SCAN, movingInit + "OK>");
        assert !bodyMoving.commands.contains("ATSH620") && !bodyMoving.commands.contains("1092")
                : "#151 nonzero speed must block BODY_STATUS_SCAN: " + bodyMoving.commands;

        // Running engine (010C=0BB8 = 750 rpm, 010D=00)
        String runningRpmInit = INIT + "7E804410C0BB8>7E803410D00>";
        VehicleTest etacsRunningRpm = new VehicleTest(Mode.ETACS_LIVE_DATA, runningRpmInit + "OK>");
        assert !etacsRunningRpm.commands.contains("ATSH620") && !etacsRunningRpm.commands.contains("1092")
                : "#151 nonzero RPM must block ETACS_LIVE_DATA: " + etacsRunningRpm.commands;
        assert etacsRunningRpm.summary.toLowerCase(Locale.ROOT).contains("parked")
                || etacsRunningRpm.summary.toLowerCase(Locale.ROOT).contains("engine off")
                || etacsRunningRpm.summary.toLowerCase(Locale.ROOT).contains("zero rpm")
                : "#151 refusal summary should explain stationary requirement: " + etacsRunningRpm.summary;

        // 34b (#152). Cooperative cancellation closes 10 81 / 10 01 BEFORE final ATD, and unconfirmed close is disclosed
        final boolean[] coopEtacsCancel = {false};
        final int[] coopEtacs2105 = {0};
        final List<String> coopEtacsCmds = new ArrayList<>();
        ByteArrayOutputStream coopEtacsOut = new ByteArrayOutputStream();
        // Build a stream-driven mock via PipedInputStream/OutputStream? Even cleaner: test VehicleCheck end-to-end
        // with pre-fed responses matching exact command sequence when parked + cancel flips after first 2105 poll!
        final StringBuilder coopEtacsFeed = new StringBuilder();
        coopEtacsFeed.append(PARK);
        // ATAL, ATSH620, ATCRA504, ATCFC1, ATFCSH620, ATFCSD30000A, ATFCSM1, ATST19 -> 8 OKs
        coopEtacsFeed.append(repeatOk(8));
        // 1092 -> 5092
        coopEtacsFeed.append(singleFrameFor("504", "5092")).append('>');
        // 1A87, 1A9C, 1A90
        coopEtacsFeed.append(framesFor("504", ID)).append('>');
        coopEtacsFeed.append(framesFor("504", SW)).append('>');
        coopEtacsFeed.append(framesFor("504", VIN_HEX)).append('>');
        // 2100..21FF discovery (254 PIDs: 0x00..0xFF skipping 0xB0 and 0xB2); respond on 2105 only
        for (int pid = 0x00; pid <= 0xFF; pid++) {
            if (pid == 0xB0 || pid == 0xB2) continue;
            if (pid == 0x05) coopEtacsFeed.append(singleFrameFor("504", "61050000")).append('>');
            else coopEtacsFeed.append(singleFrameFor("504", "7F2112")).append('>');
        }
        // ATST32 before live polling
        coopEtacsFeed.append("OK>");
        // Live poll #1 (cycle 2) of 2105 -> 61050004 (listener flips cancel = true!)
        coopEtacsFeed.append(singleFrameFor("504", "61050004")).append('>');
        // Cooperative teardown: 1081 -> 5081, then final ATD -> OK
        coopEtacsFeed.append(singleFrameFor("504", "5081")).append('>');
        coopEtacsFeed.append("OK>");
        VehicleCheck coopEtacsCheck = new VehicleCheck(
                new ByteArrayInputStream(coopEtacsFeed.toString().getBytes(StandardCharsets.US_ASCII)),
                coopEtacsOut, text -> {}, () -> coopEtacsCancel[0], null, NO_SLEEP);
        coopEtacsCheck.setEtacsLiveListener(rep -> {
            if (rep.liveActive && rep.cycleCount >= 2) {
                coopEtacs2105[0]++;
                coopEtacsCancel[0] = true;
            }
        });
        String coopEtacsRes = coopEtacsCheck.run(Mode.ETACS_LIVE_DATA);
        String coopEtacsWire = new String(coopEtacsOut.toByteArray(), StandardCharsets.US_ASCII);
        int idx1081 = coopEtacsWire.lastIndexOf("1081\r");
        int idxFinalAtd = coopEtacsWire.lastIndexOf("ATD\r");
        assert coopEtacs2105[0] >= 1 : "#152 expected at least 1 live ETACS poll before cooperative stop (res=" + coopEtacsRes + " tail=" + coopEtacsWire.substring(Math.max(0, coopEtacsWire.length() - 120)).replace("\r", "|") + ")";
        assert idx1081 > 0 && idxFinalAtd > idx1081
                : "#152 cooperative stop must send 1081 BEFORE final ATD: idx1081=" + idx1081 + " idxAtd=" + idxFinalAtd;
        assert coopEtacsCheck.lastEtacsLiveReport() != null && !coopEtacsCheck.lastEtacsLiveReport().liveActive
                : "#152 final ETACS report must have liveActive=false";

        // Unconfirmed close (1081 returns NO DATA -> disclosed in statusNote; 1001 returns NO DATA -> disclosed)
        final boolean[] unconfEtacsStop = {false};
        Etacs.Exchange unconfEtacsMock = cmd -> {
            if (cmd.startsWith("AT")) return "OK";
            if ("1092".equals(cmd)) return singleFrameFor("504", "5092");
            if ("1081".equals(cmd)) return "NO DATA";
            if ("2105".equals(cmd)) { unconfEtacsStop[0] = true; return singleFrameFor("504", "61050000"); }
            return "NO DATA";
        };
        EtacsLiveData.Report unconfEtacsRep = new EtacsLiveData(
                unconfEtacsMock, unconfEtacsMock, null, () -> unconfEtacsStop[0], NO_SLEEP, () -> 0L)
                .run(EtacsLiveData.ScanMode.ETACS_LIVE_WATCH, "2026-12-29 11:00:00 +0000", "ELM327", "");
        assert unconfEtacsRep.statusNote.toLowerCase(Locale.ROOT).contains("unconfirmed")
                || unconfEtacsRep.statusNote.toLowerCase(Locale.ROOT).contains("not confirmed")
                : "#152 unconfirmed 10 81 close must be disclosed: " + unconfEtacsRep.statusNote;

        Etacs.Exchange unconfEngMock = cmd -> {
            if (cmd.startsWith("AT")) return "OK";
            if ("1003".equals(cmd)) return singleFrameFor("7E8", "5003");
            if ("1001".equals(cmd)) return "NO DATA";
            if ("2110".equals(cmd)) return singleFrameFor("7E8", "7F217E");
            return "NO DATA";
        };
        EnhancedEngineScan.Report unconfEngRep = new EnhancedEngineScan(
                unconfEngMock, unconfEngMock, null, () -> false, NO_SLEEP, () -> 0L)
                .run(EnhancedEngineScan.ProbeScope.CURATED_4N13, "2026-12-29 11:00:00 +0000", "ELM327", "");
        assert unconfEngRep.statusNote.toLowerCase(Locale.ROOT).contains("unconfirmed")
                || unconfEngRep.statusNote.toLowerCase(Locale.ROOT).contains("not confirmed")
                : "#152 unconfirmed 10 01 close must be disclosed: " + unconfEngRep.statusNote;

        // 34c (#153). Live monitors mark missed PIDs STALE (preserving last-good payload), set hadFreshReplies=false,
        //             auto-stop after SILENT_STOP_CYCLES, and recover back to OK when ECU replies again.
        final int[] staleEngPoll = {0};
        final long[] staleEngMono = {0L};
        final List<EnhancedEngineScan.Report> staleEngUpdates = new ArrayList<>();
        Etacs.Exchange staleEngMock = cmd -> {
            if (cmd.startsWith("AT")) return "OK";
            if ("211A".equals(cmd)) {
                staleEngPoll[0]++;
                staleEngMono[0] += 300L;
                if (staleEngPoll[0] == 1) return singleFrameFor("7E8", "611A00AA");
                return "NO DATA"; // 4 consecutive silent cycles -> auto-stop!
            }
            return "NO DATA";
        };
        EnhancedEngineScan staleEng = new EnhancedEngineScan(
                staleEngMock, staleEngMock, null, () -> false, NO_SLEEP, () -> staleEngMono[0]);
        staleEng.setUpdateListener(staleEngUpdates::add);
        EnhancedEngineScan.Report staleEngFinal = staleEng.run(
                EnhancedEngineScan.ProbeScope.LIVE_WATCH, "2026-12-29 11:05:00 +0000", "ELM327", "");
        assert !staleEngFinal.liveActive && !staleEngFinal.hadFreshReplies
                : "#153 silent engine live watch must auto-stop with hadFreshReplies=false";
        assert staleEngFinal.readings.size() == 1
                && staleEngFinal.readings.get(0).status == EnhancedEngineScan.PidStatus.STALE
                && "00 AA".equals(staleEngFinal.readings.get(0).rawHex)
                : "#153 missed PID must be marked STALE while preserving last-good hex 00 AA: " + staleEngFinal.readings.get(0).rawHex;
        assert staleEngFinal.statusNote.toLowerCase(Locale.ROOT).contains("silent")
                : "#153 auto-stop note must explain ECU silence: " + staleEngFinal.statusNote;
        assert staleEngUpdates.size() >= 4 && !staleEngUpdates.get(staleEngUpdates.size() - 1).hadFreshReplies
                : "#153 silent updates must expose hadFreshReplies=false";

        // Engine recovery: fresh -> NO DATA (STALE) -> fresh (OK again)
        final int[] recEngPoll = {0};
        final boolean[] recEngStop = {false};
        final List<EnhancedEngineScan.PidStatus> recEngStates = new ArrayList<>();
        Etacs.Exchange recEngMock = cmd -> {
            if (cmd.startsWith("AT")) return "OK";
            if ("211A".equals(cmd)) {
                recEngPoll[0]++;
                if (recEngPoll[0] == 1) return singleFrameFor("7E8", "611A0010");
                if (recEngPoll[0] == 2) return "NO DATA";
                recEngStop[0] = true;
                return singleFrameFor("7E8", "611A0011");
            }
            return "NO DATA";
        };
        EnhancedEngineScan recEng = new EnhancedEngineScan(
                recEngMock, recEngMock, null, () -> recEngStop[0], NO_SLEEP, () -> recEngPoll[0] * 250L);
        recEng.setUpdateListener(r -> {
            if (!r.readings.isEmpty()) recEngStates.add(r.readings.get(0).status);
        });
        EnhancedEngineScan.Report recEngFinal = recEng.run(
                EnhancedEngineScan.ProbeScope.LIVE_WATCH, "2026-12-29 11:06:00 +0000", "ELM327", "");
        assert recEngStates.contains(EnhancedEngineScan.PidStatus.STALE)
                && recEngFinal.readings.get(0).status == EnhancedEngineScan.PidStatus.OK
                && recEngFinal.hadFreshReplies
                : "#153 engine live PID must transition OK -> STALE -> OK on recovery: " + recEngStates;

        // ETACS silent auto-stop & stale marking
        final int[] staleEtacsPoll = {0};
        final long[] staleEtacsMono = {0L};
        Etacs.Exchange staleEtacsMock = cmd -> {
            if (cmd.startsWith("AT")) return "OK";
            if ("1092".equals(cmd)) return singleFrameFor("504", "5092");
            if ("1081".equals(cmd)) return singleFrameFor("504", "5081");
            if ("2105".equals(cmd)) {
                staleEtacsPoll[0]++;
                staleEtacsMono[0] += 300L;
                if (staleEtacsPoll[0] == 1) return singleFrameFor("504", "61051234");
                return "NO DATA";
            }
            return "NO DATA";
        };
        EtacsLiveData.Report staleEtacsFinal = new EtacsLiveData(
                staleEtacsMock, staleEtacsMock, null, () -> false, NO_SLEEP, () -> staleEtacsMono[0])
                .run(EtacsLiveData.ScanMode.ETACS_LIVE_WATCH, "2026-12-29 11:07:00 +0000", "ELM327", "");
        assert !staleEtacsFinal.liveActive && !staleEtacsFinal.hadFreshReplies
                : "#153 silent ETACS live monitor must auto-stop with hadFreshReplies=false";
        assert staleEtacsFinal.totalStalePids() == 1
                && staleEtacsFinal.modules.get(0).pids.get(0).stale
                && "12 34".equals(staleEtacsFinal.modules.get(0).pids.get(0).rawHex)
                : "#153 missed ETACS PID must be STALE with preserved 12 34 payload";

        // 34g (#157). Exact diagnostic session echo (50 92 / 50 03) and 7F 10 78 ResponsePending handling
        // 1) ETACS 1092 -> 5081 (wrong session echo): SESSION_ERROR, ZERO 21xx probes
        final List<String> wrongEchoTx = new ArrayList<>();
        Etacs.Exchange wrongEchoMock = cmd -> {
            wrongEchoTx.add(cmd);
            if (cmd.startsWith("AT")) return "OK";
            if ("1092".equals(cmd)) return singleFrameFor("504", "5081");
            return "NO DATA";
        };
        EtacsLiveData.Report wrongEchoRep = new EtacsLiveData(
                wrongEchoMock, wrongEchoMock, null, () -> false, NO_SLEEP, () -> 0L)
                .run(EtacsLiveData.ScanMode.ETACS_LIVE_WATCH, "2026-12-29 11:10:00 +0000", "ELM327", "");
        assert wrongEchoRep.modules.get(0).status == EtacsLiveData.ModuleStatus.SESSION_ERROR
                : "#157 wrong session echo 5081 must report SESSION_ERROR, got " + wrongEchoRep.modules.get(0).status;
        for (String c : wrongEchoTx) {
            assert !c.startsWith("21") : "#157 must not send Mode 21 probes after mismatched session echo: " + c;
        }

        // 2) Companion module 1092 -> persistent 7F 10 78 (ResponsePending): must NOT fall back to 1003 or send 21xx!
        final List<String> pendTx = new ArrayList<>();
        final String[] pendCur = {""};
        Etacs.Exchange pendMock = cmd -> {
            if (cmd.startsWith("ATSH")) { pendCur[0] = cmd.substring(4); return "OK"; }
            if (cmd.startsWith("AT")) return "OK";
            if ("6A0".equals(pendCur[0])) {
                pendTx.add(cmd);
                if ("1092".equals(cmd)) return singleFrameFor("514", "7F1078");
            }
            return "NO DATA";
        };
        EtacsLiveData.Report pendRep = new EtacsLiveData(
                pendMock, pendMock, null, () -> false, NO_SLEEP, () -> 0L)
                .run(EtacsLiveData.ScanMode.BODY_STATUS_SNAPSHOT, "2026-12-29 11:11:00 +0000", "ELM327", "");
        assert pendRep.modules.get(1).status == EtacsLiveData.ModuleStatus.SESSION_ERROR
                : "#157 unresolved 7F 10 78 must be SESSION_ERROR, got " + pendRep.modules.get(1).status;
        assert !pendTx.contains("1003") : "#157 must not fall back to 1003 on 7F 10 78 pending: " + pendTx;
        for (String c : pendTx) {
            assert !c.startsWith("21") : "#157 must not probe 21xx after unresolved 7F 10 78: " + c;
        }

        // 3) 1092 -> inline 7F 10 78 then 50 92 succeeds cleanly; explicit 7F 10 12 falls back to 1003 -> 5003 (#157, #174)
        final String[] okCur = {""};
        Etacs.Exchange pendThenOkMock = cmd -> {
            if (cmd.startsWith("ATSH")) { okCur[0] = cmd.substring(4); return "OK"; }
            if (cmd.startsWith("AT")) return "OK";
            if ("620".equals(okCur[0])) {
                if ("1092".equals(cmd)) {
                    return singleFrameFor("504", "7F1078") + "\r" + singleFrameFor("504", "5092");
                }
                if ("1081".equals(cmd)) return singleFrameFor("504", "5081");
                if ("2101".equals(cmd)) return singleFrameFor("504", "6101AA");
            } else if ("6A0".equals(okCur[0])) {
                if ("1092".equals(cmd)) return singleFrameFor("514", "7F1012"); // explicit non-pending NRC
                if ("1003".equals(cmd)) return singleFrameFor("514", "5003");
                if ("1001".equals(cmd)) return singleFrameFor("514", "5001");
                if ("21A3".equals(cmd)) return singleFrameFor("514", "61A31122");
            }
            return "NO DATA";
        };
        EtacsLiveData.Report pendThenOkRep = new EtacsLiveData(
                pendThenOkMock, pendThenOkMock, null, () -> false, NO_SLEEP, () -> 0L)
                .run(EtacsLiveData.ScanMode.BODY_STATUS_SNAPSHOT, "2026-12-29 11:12:00 +0000", "ELM327", "");
        assert pendThenOkRep.modules.get(0).status == EtacsLiveData.ModuleStatus.OK
                && pendThenOkRep.modules.get(0).pids.size() == 1
                : "#157 ETACS 7F 10 78 -> 50 92 must succeed";
        assert pendThenOkRep.modules.get(1).status == EtacsLiveData.ModuleStatus.OK
                && pendThenOkRep.modules.get(1).detail.contains("UDS")
                && pendThenOkRep.modules.get(1).pids.size() == 1
                : "#157 companion 7F 10 12 -> 10 03 -> 50 03 fallback must succeed: " + pendThenOkRep.modules.get(1).detail;

        // 4) EnhancedEngineScan: 1003 -> 5001 mismatch rejected & stops scan; 1003 -> inline 7F1078 + 5003 succeeds (#157, #174)
        final List<String> engBadEchoTx = new ArrayList<>();
        Etacs.Exchange engBadEchoMock = cmd -> {
            engBadEchoTx.add(cmd);
            if (cmd.startsWith("AT")) return "OK";
            if ("2110".equals(cmd)) return singleFrameFor("7E8", "7F217E");
            if ("1003".equals(cmd)) return singleFrameFor("7E8", "5001"); // wrong session echo!
            if ("1092".equals(cmd)) return singleFrameFor("7E8", "5081"); // wrong session echo!
            return "NO DATA";
        };
        EnhancedEngineScan.Report engBadEchoRep = new EnhancedEngineScan(
                engBadEchoMock, engBadEchoMock, null, () -> false, NO_SLEEP, () -> 0L)
                .run(EnhancedEngineScan.ProbeScope.CURATED_4N13, "2026-12-29 11:13:00 +0000", "ELM327", "");
        assert !engBadEchoRep.sessionUsed.contains("10 03") && !engBadEchoRep.sessionUsed.contains("10 92")
                && engBadEchoRep.sessionUsed.contains("Unconfirmed")
                && engBadEchoRep.interrupted
                : "#157/#174 mismatched 5001 echo must stop scan with Unconfirmed session: " + engBadEchoRep.sessionUsed;

        final boolean[] engOpened = {false};
        Etacs.Exchange engPendOkMock = cmd -> {
            if (cmd.startsWith("AT")) return "OK";
            if ("1003".equals(cmd)) {
                engOpened[0] = true;
                return singleFrameFor("7E8", "7F1078") + "\r" + singleFrameFor("7E8", "5003");
            }
            if ("1001".equals(cmd)) return singleFrameFor("7E8", "5001");
            if ("2110".equals(cmd)) {
                return engOpened[0] ? singleFrameFor("7E8", "6110ABCD") : singleFrameFor("7E8", "7F217E");
            }
            return "NO DATA";
        };
        EnhancedEngineScan.Report engPendOkRep = new EnhancedEngineScan(
                engPendOkMock, engPendOkMock, null, () -> false, NO_SLEEP, () -> 0L)
                .run(EnhancedEngineScan.ProbeScope.CURATED_4N13, "2026-12-29 11:14:00 +0000", "ELM327", "");
        assert engPendOkRep.sessionUsed.contains("10 03") && engPendOkRep.respondingCount == 1
                : "#157 engine 7F 10 78 -> 50 03 must open cleanly and read 2110";

        // 34h (#158). BODY_STATUS_SNAPSHOT emits periodic progress updates during ETACS 254-PID sweep
        final int[] bodyProgressCount = {0};
        Etacs.Exchange bodyProgMock = cmd -> {
            if (cmd.startsWith("AT")) return "OK";
            if ("1092".equals(cmd)) return singleFrameFor("504", "5092");
            if ("1081".equals(cmd)) return singleFrameFor("504", "5081");
            return "NO DATA";
        };
        new EtacsLiveData(bodyProgMock, bodyProgMock, txt -> bodyProgressCount[0]++, () -> false, NO_SLEEP, () -> 0L)
                .run(EtacsLiveData.ScanMode.BODY_STATUS_SNAPSHOT, "2026-12-29 11:15:00 +0000", "ELM327", "");
        assert bodyProgressCount[0] >= 15
                : "#158 BODY_STATUS_SNAPSHOT must emit periodic progress during ETACS sweep, got " + bodyProgressCount[0];

        // 34i (#159). Rolling ring buffers retain LATEST 150 (Engine) / 200 (ETACS) events while tracking exact totals
        final int[] engTogglePoll = {0};
        final boolean[] engToggleStop = {false};
        Etacs.Exchange engRingMock = cmd -> {
            if (cmd.startsWith("AT")) return "OK";
            if ("211A".equals(cmd)) {
                int n = engTogglePoll[0]++;
                if (n >= 205) engToggleStop[0] = true;
                int val = n & 0xFF; // changes every cycle for 205 transitions!
                return singleFrameFor("7E8", String.format(Locale.ROOT, "611A%02X%02X", (n >> 8) & 0xFF, val));
            }
            return "NO DATA";
        };
        EnhancedEngineScan.Report engRingRep = new EnhancedEngineScan(
                engRingMock, engRingMock, null, () -> engToggleStop[0], NO_SLEEP, () -> engTogglePoll[0] * 100L)
                .run(EnhancedEngineScan.ProbeScope.LIVE_WATCH, "2026-12-29 11:20:00 +0000", "ELM327", "");
        assert engRingRep.totalObservedChanges == 205
                : "#159 expected 205 total engine changes, got " + engRingRep.totalObservedChanges;
        assert engRingRep.changeLog.size() == EnhancedEngineScan.MAX_CHANGE_LOG
                : "#159 expected rolling cap of " + EnhancedEngineScan.MAX_CHANGE_LOG + ", got " + engRingRep.changeLog.size();
        // Last transition is 204 (0xCC) -> 205 (0xCD)
        assert engRingRep.changeLog.get(engRingRep.changeLog.size() - 1).detail.contains("CC→CD")
                : "#159 rolling buffer must contain latest transition CC→CD, got "
                + engRingRep.changeLog.get(engRingRep.changeLog.size() - 1).detail;

        final int[] etacsTogglePoll = {0};
        final boolean[] etacsToggleStop = {false};
        Etacs.Exchange etacsRingMock = cmd -> {
            if (cmd.startsWith("AT")) return "OK";
            if ("1092".equals(cmd)) return singleFrameFor("504", "5092");
            if ("1081".equals(cmd)) return singleFrameFor("504", "5081");
            if ("2105".equals(cmd)) {
                int n = etacsTogglePoll[0]++;
                if (n >= 205) etacsToggleStop[0] = true;
                // Flip bit 0 on every cycle -> 205 single-bit toggle events!
                int bit0 = (n & 1);
                return singleFrameFor("504", String.format(Locale.ROOT, "610500%02X", bit0));
            }
            return "NO DATA";
        };
        EtacsLiveData.Report etacsRingRep = new EtacsLiveData(
                etacsRingMock, etacsRingMock, null, () -> etacsToggleStop[0], NO_SLEEP, () -> etacsTogglePoll[0] * 100L)
                .run(EtacsLiveData.ScanMode.ETACS_LIVE_WATCH, "2026-12-29 11:21:00 +0000", "ELM327", "");
        assert etacsRingRep.totalObservedToggles == 205
                : "#159 expected 205 total ETACS toggles, got " + etacsRingRep.totalObservedToggles;
        assert etacsRingRep.toggles.size() == EtacsLiveData.MAX_TOGGLE_EVENTS
                : "#159 expected rolling cap of " + EtacsLiveData.MAX_TOGGLE_EVENTS + ", got " + etacsRingRep.toggles.size();
        // Transition #205 is 204(0)->205(1) at timestamp 20600ms (strictly newer than transition #200!)
        assert etacsRingRep.toggles.get(etacsRingRep.toggles.size() - 1).elapsedMs
                > etacsRingRep.toggles.get(0).elapsedMs
                && etacsRingRep.toggles.get(etacsRingRep.toggles.size() - 1).newBit == 1
                : "#159 ETACS rolling buffer must retain latest toggle #205";

        // 34j (#160, #162). Stopped live report finalization & isolated Trends Markdown cache binding
        EnhancedEngineScan.Report fakeLiveEng = new EnhancedEngineScan.Report(
                "2026-12-29 11:25:00 +0000", "ELM327", "", "7E0", "7E8",
                EnhancedEngineScan.ProbeScope.LIVE_WATCH, "Default", 1, 5, 1, true, false,
                "Live", Collections.<EnhancedEngineScan.PidReading>emptyList(),
                Collections.<EnhancedEngineScan.ChangeEvent>emptyList(), 0);
        EnhancedEngineScan.Report finalizedEng = fakeLiveEng.stopped("Live watch stopped when the screen closed.");
        assert !finalizedEng.liveActive && finalizedEng.statusNote.contains("screen closed")
                && finalizedEng.text.contains("screen closed")
                : "#160 stopped(reason) must clear liveActive and record reason";

        EtacsLiveData.Report fakeLiveEtacs = new EtacsLiveData.Report(
                "2026-12-29 11:25:00 +0000", "ELM327", "", EtacsLiveData.ScanMode.ETACS_LIVE_WATCH,
                5, 1, true, false, "Live", Collections.<EtacsLiveData.ModuleBlock>emptyList(),
                Collections.<EtacsLiveData.ToggleEvent>emptyList(), 0);
        EtacsLiveData.Report finalizedEtacs = fakeLiveEtacs.stopped("Live watch stopped when the screen closed.");
        assert !finalizedEtacs.liveActive && finalizedEtacs.statusNote.contains("screen closed")
                : "#160 ETACS stopped(reason) must clear liveActive and record reason";

        File cacheDir = java.nio.file.Files.createTempDirectory("dc-v150-cache").toFile();
        try {
            byte[] trendMd = "# Trip Trends & DPF\n".getBytes(StandardCharsets.UTF_8);
            byte[] reportMd = "# Single Trip Report\n".getBytes(StandardCharsets.UTF_8);
            assert RetainedDiagnostics.writePendingMarkdown(cacheDir, reportMd, 12);
            assert RetainedDiagnostics.writePendingTrendsMarkdown(cacheDir, trendMd, 17);
            assert Arrays.equals(trendMd, RetainedDiagnostics.readPendingTrendsMarkdown(cacheDir, 17))
                    : "#162 Trends Markdown must round-trip with request code 17";
            assert RetainedDiagnostics.readPendingTrendsMarkdown(cacheDir, 12) == null
                    : "#162 Trends Markdown must reject mismatched request code 12";
            assert Arrays.equals(reportMd, RetainedDiagnostics.readPendingMarkdown(cacheDir, 12))
                    : "#162 Generic Markdown cache must stay isolated from Trends cache";
            RetainedDiagnostics.clearPendingTrendsMarkdown(cacheDir);
            assert RetainedDiagnostics.readPendingTrendsMarkdown(cacheDir, 17) == null
                    : "#162 clearPendingTrendsMarkdown must remove cached file";
        } finally {
            deleteRec(cacheDir);
        }

        // 34d, 34e, 34f, 34k, 34l, 34m, 34n, 34o: TripRecorder streaming loader, TripTrends analytics, TripVaultArchive
        File auditDir = java.nio.file.Files.createTempDirectory("dc-v150-audit").toFile();
        try {
            // 34f (#156). TripRecorder.loadSummaryOnly streaming loader: zero Sample allocations, exact integrity & excursions
            TripRecorder trStream = new TripRecorder(t0, t0, "2026-12-21 08:00:00 +0000", "1.5.0");
            trStream.setMetadata("ELM327 v1.5", "ETACS 8637A644", "JMBXNGA2WCZ000001", "01 05 0C 0D 3C 5E",
                    TripRecorder.FuelType.DIESEL, true);
            for (int i = 0; i < 50; i++) {
                // Two distinct DPF excursions: i in [5..10] (>=550C), drop to 420C (<500C), i in [30..35] (>=550C)
                double dpfC = (i >= 5 && i <= 10) ? 605.0 : ((i >= 30 && i <= 35) ? 615.0 : 420.0);
                long ts = t0 + i * 2000L;
                trStream.record(ts, ts, "2026-12-21 08:00:00 +0000", Arrays.asList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "72 km/h", "Driving", false),
                        new VehicleCheck.TelemetryItem("Engine speed", "1900 rpm", "Engine", false),
                        new VehicleCheck.TelemetryItem("Engine fuel rate", "4.5 L/h", "Fuel", false),
                        new VehicleCheck.TelemetryItem("Catalyst / DPF temp", String.format(Locale.ROOT, "%.1f °C", dpfC), "Exhaust", false)
                ), new TripRecorder.GpsFix(ts, 59.30 + i * 0.0005, 18.06, 20.0, true, 72.0, true, 0f, false, 5f, true, "gps"));
            }
            TripRecorder.TripSummary fullBuilt = trStream.buildSummary("Stopped by user", t0 + 100_000L, t0 + 100_000L, "2026-12-21 08:01:40 +0000");
            File streamFile = TripRecorder.saveToDirectory(auditDir, fullBuilt);
            assert streamFile != null && streamFile.isFile();
            TripRecorder.TripSummary loadedFull = TripRecorder.loadFromFile(streamFile);
            TripRecorder.TripSummary loadedSumOnly = TripRecorder.loadSummaryOnly(streamFile);
            assert loadedFull != null && loadedSumOnly != null && !loadedSumOnly.truncated;
            assert loadedFull.samples.size() == 50 && loadedSumOnly.samples.isEmpty()
                    : "#156 loadSummaryOnly must retain 0 Sample objects in memory";
            assert loadedSumOnly.totalSamples == 50 && loadedSumOnly.dpfExcursionCount == 2
                    : "#156 loadSummaryOnly expected 50 samples & 2 DPF excursions, got "
                    + loadedSumOnly.totalSamples + " / " + loadedSumOnly.dpfExcursionCount;
            assert Math.abs(loadedSumOnly.pairedFuelLiters - loadedFull.pairedFuelLiters) < 1e-6
                    && Math.abs(loadedSumOnly.pairedDistanceKm - loadedFull.pairedDistanceKm) < 1e-6
                    && loadedSumOnly.pairedDistanceKm > 0.0
                    : "#156/#167 persisted pairedFuelLiters & pairedDistanceKm must match";

            // Truncate a copy (drop #END) -> both loadFromFile and loadSummaryOnly must flag truncated=true
            File truncFile = new File(auditDir, "trip_truncated_test.dctrip");
            String origText = new String(java.nio.file.Files.readAllBytes(streamFile.toPath()), StandardCharsets.UTF_8);
            int endPos = origText.lastIndexOf("#END");
            java.nio.file.Files.write(truncFile.toPath(), origText.substring(0, endPos).getBytes(StandardCharsets.UTF_8));
            assert TripRecorder.loadFromFile(truncFile).truncated && TripRecorder.loadSummaryOnly(truncFile).truncated
                    : "#156 truncated file must be detected identically by loadSummaryOnly";

            // 34o (#169). analyzeDirectory excludes truncated/partial trips by default & discloses excludedPartialCount
            TripTrends.Report dirRep = TripTrends.analyzeDirectory(auditDir, "", "");
            assert dirRep.tripCount == 1 && dirRep.excludedPartialCount == 1
                    : "#169 analyzeDirectory must exclude 1 truncated trip, got trips=" + dirRep.tripCount
                    + " excl=" + dirRep.excludedPartialCount;
            assert dirRep.formatMarkdownReport().contains("1 partial/truncated excluded")
                    && dirRep.formatTextReport().contains("1 partial/truncated trip excluded")
                    : "#169 Markdown/text must disclose excluded partial trip count";
            truncFile.delete();

            // 34e (#155) & 34j (#163). Streamed exportZipToFile + damaged local trip recovery
            File recoverDir = java.nio.file.Files.createTempDirectory("dc-v150-recover").toFile();
            File streamedZip = new File(auditDir, "streamed_backup.zip");
            try {
                TripVaultArchive.ExportResult expRes = TripVaultArchive.exportZipToFile(auditDir, streamedZip);
                assert expRes.exportedCount == 1 && !expRes.incomplete && streamedZip.isFile() && streamedZip.length() > 100
                        : "#163 exportZipToFile failed: " + expRes.summary;
                // Write a corrupted/truncated local copy with the SAME tripId into recoverDir
                File brokenLocal = new File(recoverDir, streamFile.getName());
                java.nio.file.Files.write(brokenLocal.toPath(), origText.substring(0, endPos).getBytes(StandardCharsets.UTF_8));
                assert TripRecorder.loadSummaryOnly(brokenLocal).truncated;
                // Import valid backup over damaged local copy -> MUST recover and preserve damaged copy as .damaged!
                TripVaultArchive.ImportResult recImp;
                try (InputStream zin = new FileInputStream(streamedZip)) {
                    recImp = TripVaultArchive.importZip(zin, recoverDir);
                }
                assert recImp.importedCount == 1 && recImp.recoveredDamagedCount == 1 && recImp.skippedDuplicates == 0
                        : "#155 damaged local trip must NOT block valid backup restore: " + recImp.summary;
                File preservedDamaged = new File(recoverDir, streamFile.getName() + ".damaged");
                assert preservedDamaged.isFile() : "#155 damaged local file must be preserved as .damaged";
                List<TripRecorder.TripSummary> recoveredTrips = TripTrends.loadDirectorySummaries(recoverDir);
                assert recoveredTrips.size() == 1 && !recoveredTrips.get(0).truncated
                        : "#155 restored trip must load cleanly as complete";
                // Re-importing same backup now deduplicates cleanly (0 imported, 1 duplicate)
                TripVaultArchive.ImportResult recImp2;
                try (InputStream zin = new FileInputStream(streamedZip)) {
                    recImp2 = TripVaultArchive.importZip(zin, recoverDir);
                }
                assert recImp2.importedCount == 0 && recImp2.skippedDuplicates == 1 && recImp2.recoveredDamagedCount == 0
                        : "#155 second import after recovery must deduplicate cleanly: " + recImp2.summary;
            } finally {
                deleteRec(recoverDir);
            }

            // 34d (#154). Vault archive symmetric 500-trip boundary (manifest.txt doesn't consume slot 500)
            File bigVaultSrc = java.nio.file.Files.createTempDirectory("dc-v150-502-src").toFile();
            File bigVaultDst = java.nio.file.Files.createTempDirectory("dc-v150-502-dst").toFile();
            File bigZip = new File(auditDir, "vault_502.zip");
            try {
                // Create 502 minimal valid #DCTRIP-3 files
                for (int i = 0; i < 502; i++) {
                    String tid = String.format(Locale.ROOT, "TRIP-%04d", i);
                    String body = "#DCTRIP-3\n"
                            + "tripId\t" + tid + "\n"
                            + "appVersion\t1.5.0\n"
                            + "startedIso\t2026-12-01 08:00:00 +0000\n"
                            + "endedIso\t2026-12-01 08:05:00 +0000\n"
                            + "stopReason\tStopped by user\n"
                            + "profileKey\tETACS 8637A644\n"
                            + "fuelType\tDIESEL\n"
                            + "durationMs\t300000\n"
                            + "distanceKm\t5.000\n"
                            + "totalSamples\t0\n"
                            + "retainedSamples\t0\n"
                            + "#CHANNELS\n"
                            + "#ALERTS\n"
                            + "#SAMPLES\n"
                            + "#END\t0\n";
                    java.nio.file.Files.write(new File(bigVaultSrc, String.format(Locale.ROOT, "trip_%04d.dctrip", i)).toPath(),
                            body.getBytes(StandardCharsets.UTF_8));
                }
                TripVaultArchive.ExportResult exp502 = TripVaultArchive.exportZipToFile(bigVaultSrc, bigZip);
                assert exp502.exportedCount == TripVaultArchive.MAX_ENTRIES
                        && exp502.skippedExcessCount == 2 && exp502.incomplete
                        : "#154 502 trips must export 500 and report 2 skipped/incomplete: " + exp502.summary;
                // Importing the 500-trip ZIP (which has 501 ZIP entries including manifest.txt!) MUST restore all 500!
                TripVaultArchive.ImportResult imp500;
                try (InputStream zin = new FileInputStream(bigZip)) {
                    imp500 = TripVaultArchive.importZip(zin, bigVaultDst);
                }
                assert imp500.importedCount == TripVaultArchive.MAX_ENTRIES && imp500.rejectedInvalid == 0
                        && imp500.incomplete && imp500.exportOmittedCount == 2 && !imp500.manifestVerified
                        : "#154/#176 502-trip capped archive must restore all 500 trips and disclose 2 omitted at export: " + imp500.summary;

                // Intact 500-trip vault (0 omitted) MUST round-trip with incomplete=false and manifestVerified=true (#154/#176)
                new File(bigVaultSrc, "trip_0500.dctrip").delete();
                new File(bigVaultSrc, "trip_0501.dctrip").delete();
                File exact500Zip = new File(auditDir, "vault_exact500.zip");
                File exact500Dst = java.nio.file.Files.createTempDirectory("dc-v150-exact500-dst").toFile();
                try {
                    TripVaultArchive.ExportResult expExact500 = TripVaultArchive.exportZipToFile(bigVaultSrc, exact500Zip);
                    assert expExact500.exportedCount == TripVaultArchive.MAX_ENTRIES && !expExact500.incomplete
                            : "#154 exact 500-trip export must succeed cleanly: " + expExact500.summary;
                    TripVaultArchive.ImportResult impExact500;
                    try (InputStream zin = new FileInputStream(exact500Zip)) {
                        impExact500 = TripVaultArchive.importZip(zin, exact500Dst);
                    }
                    assert impExact500.importedCount == TripVaultArchive.MAX_ENTRIES && impExact500.rejectedInvalid == 0
                            && !impExact500.incomplete && impExact500.manifestVerified && impExact500.exportOmittedCount == 0
                            : "#154/#176 intact 500-trip archive + manifest.txt must restore all 500 cleanly: " + impExact500.summary;
                } finally {
                    deleteRec(exact500Dst);
                }

                // Handcrafted archive with 501 .dctrip entries + manifest.txt -> must cap at 500 and flag incomplete=true!
                File zip501 = new File(auditDir, "vault_501_raw.zip");
                try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(new FileOutputStream(zip501))) {
                    zos.putNextEntry(new java.util.zip.ZipEntry("manifest.txt"));
                    zos.write("manifest\n".getBytes(StandardCharsets.UTF_8));
                    zos.closeEntry();
                    for (int i = 0; i < 501; i++) {
                        String body = "#DCTRIP-3\ntripId\tRAW-" + i + "\nappVersion\t1.5.0\n"
                                + "startedIso\t2026-12-01 08:00:00 +0000\nendedIso\t2026-12-01 08:05:00 +0000\n"
                                + "totalSamples\t0\nretainedSamples\t0\n#CHANNELS\n#ALERTS\n#SAMPLES\n#END\t0\n";
                        zos.putNextEntry(new java.util.zip.ZipEntry(String.format(Locale.ROOT, "raw_%04d.dctrip", i)));
                        zos.write(body.getBytes(StandardCharsets.UTF_8));
                        zos.closeEntry();
                    }
                }
                File rawDst = java.nio.file.Files.createTempDirectory("dc-v150-501-dst").toFile();
                try (InputStream zin = new FileInputStream(zip501)) {
                    TripVaultArchive.ImportResult imp501 = TripVaultArchive.importZip(zin, rawDst);
                    assert imp501.importedCount == 500 && imp501.incomplete && imp501.rejectedInvalid >= 1
                            : "#154 501-trip archive must cap at 500 and report incomplete: " + imp501.summary;
                } finally {
                    deleteRec(rawDst);
                }
            } finally {
                deleteRec(bigVaultSrc);
                deleteRec(bigVaultDst);
            }

            // 34k (#165). Fuel-type DPF isolation + excursion count (petrol excluded, unknown separated)
            TripRecorder.TripSummary petrolHot = makeSyntheticTrendTripEx(
                    "P1", "2026-12-01 08:00:00 +0000", "2026-12-01 09:00:00 +0000",
                    "Petrol Car", "", TripRecorder.FuelType.PETROL,
                    50.0, 3_600_000L, 7.0, 3.5, 3.5, 50.0, 620.0, 2, false);
            TripRecorder.TripSummary unknownHot = makeSyntheticTrendTripEx(
                    "U1", "2026-12-02 08:00:00 +0000", "2026-12-02 09:00:00 +0000",
                    "Unknown Car", "", TripRecorder.FuelType.UNKNOWN,
                    60.0, 3_600_000L, 6.5, 3.9, 3.9, 60.0, 595.0, 1, false);
            TripRecorder.TripSummary dieselTwoExc = makeSyntheticTrendTripEx(
                    "D1", "2026-12-03 08:00:00 +0000", "2026-12-03 09:00:00 +0000",
                    "ETACS 8637A644", "", TripRecorder.FuelType.DIESEL,
                    80.0, 3_600_000L, 5.5, 4.4, 4.4, 80.0, 610.0, 2, false);
            TripTrends.Report fuelIsoRep = TripTrends.analyze(Arrays.asList(petrolHot, unknownHot, dieselTwoExc), "", "");
            assert fuelIsoRep.dpfTripsMonitored == 1 && fuelIsoRep.dpfRegenCount == 1
                    && fuelIsoRep.dpfExcursionTotal == 2 && fuelIsoRep.unknownFuelDpfCandidates == 1
                    : "#165 petrol must be excluded & unknown separated from diesel DPF stats: mon="
                    + fuelIsoRep.dpfTripsMonitored + " reg=" + fuelIsoRep.dpfRegenCount
                    + " exc=" + fuelIsoRep.dpfExcursionTotal + " unk=" + fuelIsoRep.unknownFuelDpfCandidates;

            // 34l (#166). Multi-vehicle DPF ambiguity + tag-filtered pre-tag chronology + endedIso
            TripRecorder.TripSummary vA1 = makeSyntheticTrendTripEx(
                    "VA1", "2026-12-01 08:00:00 +0000", "2026-12-01 09:15:00 +0000",
                    "ETACS A", "commute", TripRecorder.FuelType.DIESEL,
                    100.0, 4_500_000L, 6.0, 6.0, 6.0, 100.0, 610.0, 1, false);
            TripRecorder.TripSummary vB1 = makeSyntheticTrendTripEx(
                    "VB1", "2026-12-02 08:00:00 +0000", "2026-12-02 08:20:00 +0000",
                    "ETACS B", "", TripRecorder.FuelType.DIESEL,
                    10.0, 1_200_000L, 5.0, 0.5, 0.5, 10.0, 320.0, 0, false);
            TripRecorder.TripSummary vA2 = makeSyntheticTrendTripEx(
                    "VA2", "2026-12-03 08:00:00 +0000", "2026-12-03 09:30:00 +0000",
                    "ETACS A", "", TripRecorder.FuelType.DIESEL, // untagged intermediate trip!
                    150.0, 5_400_000L, 5.5, 8.25, 8.25, 150.0, 330.0, 0, false);
            TripRecorder.TripSummary vA3 = makeSyntheticTrendTripEx(
                    "VA3", "2026-12-04 08:00:00 +0000", "2026-12-04 09:45:00 +0000",
                    "ETACS A", "commute", TripRecorder.FuelType.DIESEL,
                    100.0, 6_300_000L, 5.8, 5.8, 5.8, 100.0, 625.0, 1, false);
            TripRecorder.TripSummary vA4 = makeSyntheticTrendTripEx(
                    "VA4", "2026-12-05 08:00:00 +0000", "2026-12-05 08:40:00 +0000",
                    "ETACS A", "", TripRecorder.FuelType.DIESEL,
                    50.0, 2_400_000L, 5.2, 2.6, 2.6, 50.0, 310.0, 0, false);

            // All-vehicle view mixes ETACS A & ETACS B -> dpfIntervalsAmbiguous=true, intervals omitted (0.0)
            TripTrends.Report multiVehRep = TripTrends.analyze(Arrays.asList(vA1, vB1, vA2, vA3, vA4), "", "");
            assert multiVehRep.dpfIntervalsAmbiguous && multiVehRep.avgKmBetweenRegens == 0.0
                    && multiVehRep.kmSinceLastRegen == 0.0
                    : "#166 multi-vehicle unfiltered view must flag dpfIntervalsAmbiguous and omit blended km";

            // Vehicle A + tagFilter="commute": tripCount=2, YET DPF intervals use Vehicle A's full chronology!
            // Between VA1 and VA3: VA2 (150 km) + VA3 (100 km) = 250.0 km; since VA3: VA4 = 50.0 km; lastRegenIso = VA3.endedIso!
            TripTrends.Report vehATagRep = TripTrends.analyze(Arrays.asList(vA1, vB1, vA2, vA3, vA4), "ETACS A", "commute");
            assert vehATagRep.tripCount == 2 && !vehATagRep.dpfIntervalsAmbiguous
                    && Math.abs(vehATagRep.avgKmBetweenRegens - 250.0) < 0.01
                    && Math.abs(vehATagRep.kmSinceLastRegen - 50.0) < 0.01
                    && "2026-12-04 09:45:00 +0000".equals(vehATagRep.lastRegenIso)
                    : "#166 tag-filtered view must compute intervals from full vehicle chronology & use endedIso: avg="
                    + vehATagRep.avgKmBetweenRegens + " since=" + vehATagRep.kmSinceLastRegen + " last=" + vehATagRep.lastRegenIso;

            // 34m (#167). Distance-weighted fuel aggregation uses persisted pairedFuelLiters & pairedDistanceKm
            TripRecorder.TripSummary f1 = makeSyntheticTrendTripEx(
                    "F1", "2026-12-01 08:00:00 +0000", "2026-12-01 08:10:00 +0000",
                    "ETACS 8637A644", "", TripRecorder.FuelType.DIESEL,
                    2.0, 600_000L, 5.0, 0.05, 0.05, 1.0, 300.0, 0, false); // 1 km paired @ 5 L/100
            TripRecorder.TripSummary f2 = makeSyntheticTrendTripEx(
                    "F2", "2026-12-02 08:00:00 +0000", "2026-12-02 08:10:00 +0000",
                    "ETACS 8637A644", "", TripRecorder.FuelType.DIESEL,
                    2.0, 600_000L, 10.0, 0.20, 0.20, 2.0, 300.0, 0, false); // 2 km paired @ 10 L/100
            TripTrends.Report fuelExactRep = TripTrends.analyze(Arrays.asList(f1, f2), "", "");
            assert !fuelExactRep.fuelAggregateEstimated
                    && Math.abs(fuelExactRep.overallFuelL100Km - (0.25 / 3.0 * 100.0)) < 0.02
                    : "#167 expected exact paired weighted avg 8.33 L/100km (not 7.50), got " + fuelExactRep.overallFuelL100Km;

            // Legacy trip with partial paired coverage (60%) and no persisted paired totals sets fuelAggregateEstimated=true
            TripRecorder.TripSummary fLegacy = new TripRecorder.TripSummary(
                    "FL1", "1.4.1", "2026-12-03 08:00:00 +0000", "2026-12-03 08:10:00 +0000", "Stopped by user",
                    "ELM327 v1.5", "ETACS 8637A644", "JMBXNGA2WCZ000001", "", "", "", TripRecorder.FuelType.DIESEL,
                    600_000L, 600_000L, 0L, 2, 0, 1.0,
                    20.0, 20.0, 20.0, "GPS", 60.0, 60.0, 110.0, 110.0,
                    false, 0.0, false, 0.0, 0.0, 0.0, 0.0,
                    1.2, 6.0, "ECU Fuel Rate (01 5E)", 60, 60, 100,
                    new long[]{0L, 0L, 600_000L, 0L}, new long[]{0L, 600_000L, 0L, 0L},
                    Collections.<String, TripRecorder.ChannelStats>emptyMap(), Collections.<TripRecorder.AlertEvent>emptyList(), 0,
                    Collections.<TripRecorder.Sample>emptyList(), "", false, false, "", "",
                    0.0, 0.0, 0);
            TripTrends.Report fuelLegacyRep = TripTrends.analyze(Collections.singletonList(fLegacy), "", "");
            assert fuelLegacyRep.fuelAggregateEstimated
                    : "#167 legacy partial-coverage trip without paired totals must set fuelAggregateEstimated=true";

            // 34n (#168). Timezone & DST fall-back chronological sorting (UTC epoch millis, not lexicographic)
            long dstBefore = TripRecorder.parseIsoEpochMs("2025-11-02 01:55:00 -0400"); // 05:55 UTC
            long dstAfter = TripRecorder.parseIsoEpochMs("2025-11-02 01:05:00 -0500");  // 06:05 UTC
            assert dstBefore > 0 && dstAfter > dstBefore && (dstAfter - dstBefore) == 600_000L
                    : "#168 DST fall-back epoch diff must be +600s, got " + (dstAfter - dstBefore);
            TripRecorder.TripSummary dst1 = makeSyntheticTrendTripEx(
                    "DST1", "2025-11-02 01:55:00 -0400", "2025-11-02 01:59:00 -0400",
                    "ETACS 8637A644", "", TripRecorder.FuelType.DIESEL,
                    10.0, 240_000L, 5.0, 0.5, 0.5, 10.0, 300.0, 0, false);
            TripRecorder.TripSummary dst2 = makeSyntheticTrendTripEx(
                    "DST2", "2025-11-02 01:05:00 -0500", "2025-11-02 01:15:00 -0500",
                    "ETACS 8637A644", "", TripRecorder.FuelType.DIESEL,
                    12.0, 600_000L, 8.0, 0.96, 0.96, 12.0, 300.0, 0, false);
            // Pass out of order -> must sort DST1 (5.0 L/100) BEFORE DST2 (8.0 L/100)
            TripTrends.Report dstRep = TripTrends.analyze(Arrays.asList(dst2, dst1), "", "");
            assert dstRep.fuelSeries.length == 2
                    && Math.abs(dstRep.fuelSeries[0] - 5.0) < 0.01
                    && Math.abs(dstRep.fuelSeries[1] - 8.0) < 0.01
                    : "#168 DST fall-back trips must sort chronologically in UTC (5.0 then 8.0), got "
                    + Arrays.toString(dstRep.fuelSeries);
        } finally {
            deleteRec(auditDir);
        }
    }

    private static TripRecorder.TripSummary makeSyntheticTrendTripEx(
            String tripId, String startedIso, String endedIso, String profileKey, String tags,
            TripRecorder.FuelType fuelType, double distKm, long durMs,
            double avgFuelL100, double estFuelL, double pairedFuelL, double pairedDistKm,
            double peakDpfC, int dpfExcursionCount, boolean truncated) {
        Map<String, TripRecorder.ChannelStats> ch = new LinkedHashMap<>();
        TripRecorder.ChannelStats dpf = new TripRecorder.ChannelStats("Catalyst / DPF temp", "°C");
        dpf.record(240.0, 0L, null);
        dpf.record(peakDpfC, durMs / 2, null);
        ch.put("Catalyst / DPF temp", dpf);
        return new TripRecorder.TripSummary(
                tripId, "1.5.0", startedIso, endedIso, "Stopped by user",
                "ELM327 v1.5", profileKey, "JMBXNGA2WCZ000001", "", "", "", fuelType,
                durMs, durMs, 0L, 2, 0, 1.0,
                distKm, distKm, distKm, "GPS", 60.0, 60.0, 110.0, 110.0,
                false, 0.0, false, 0.0, 0.0, 0.0, 0.0,
                estFuelL, avgFuelL100, "ECU Fuel Rate (01 5E)", 100, 100, 100,
                new long[]{0L, 0L, durMs, 0L}, new long[]{0L, durMs, 0L, 0L},
                ch, Collections.<TripRecorder.AlertEvent>emptyList(), 0,
                Collections.<TripRecorder.Sample>emptyList(), "", false, truncated, "", tags,
                pairedFuelL, pairedDistKm, dpfExcursionCount);
    }

    // ========================================================================================================
    // Section 35: v1.5.1 Trip Report Compressed All-Files Bundle (.zip)
    // ========================================================================================================
    private static void runV151TripBundleTests(long t0) throws Exception {
        File tmpDir = java.nio.file.Files.createTempDirectory("dc-v151-bundle").toFile();
        try {
            // 35a. GPS trip -> compressed ZIP containing all 5 files (.html, .pdf, .md, .csv, .gpx)
            TripRecorder trGps = new TripRecorder(t0, t0, "2026-12-29 08:00:00 +0000", "1.5.1");
            trGps.setMetadata("ELM327 v1.5", "ETACS 8637A644", "JMBXNGA2WCZ000001", "01 05 0C 0D 3C 5E",
                    TripRecorder.FuelType.DIESEL, true);
            for (int i = 0; i < 6; i++) {
                long ts = t0 + i * 5_000L;
                trGps.record(ts, ts, "2026-12-29 08:00:00 +0000", Arrays.asList(
                        new VehicleCheck.TelemetryItem("Vehicle speed", "68 km/h", "Driving", false),
                        new VehicleCheck.TelemetryItem("Engine speed", "1850 rpm", "Engine", false),
                        new VehicleCheck.TelemetryItem("Engine fuel rate", "4.2 L/h", "Fuel", false),
                        new VehicleCheck.TelemetryItem("Catalyst / DPF temp", "580.0 °C", "Exhaust", false)
                ), new TripRecorder.GpsFix(ts, 59.3293 + i * 0.002, 18.0686 + i * 0.001,
                        24.0 + i, true, 68.0, true, 0f, false, 4f, true, "gps"));
            }
            TripRecorder.TripSummary gpsTrip = trGps.buildSummary("Stopped by user",
                    t0 + 25_000L, t0 + 25_000L, "2026-12-29 08:00:25 +0000")
                    .withNotesAndTags("Morning drive\nDPF regen active", "commute, dpf-regen");

            File bundleZip = new File(tmpDir, TripReport.suggestedBundleZipName(gpsTrip));
            TripReport.BundleResult res5 = TripReport.writeBundleZip(gpsTrip, null, bundleZip);
            assert res5.fileCount == 5 && res5.entryNames.size() == 5 && res5.zipBytes == bundleZip.length()
                    : "Expected 5 files in GPS trip bundle, got " + res5.fileCount;
            assert bundleZip.getName().endsWith(".zip") && !bundleZip.getName().contains("/")
                    : "Invalid bundle zip filename: " + bundleZip.getName();

            Map<String, byte[]> extracted = new LinkedHashMap<>();
            long totalUncompressed = 0L;
            try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(new FileInputStream(bundleZip))) {
                java.util.zip.ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    String name = ze.getName();
                    assert !name.contains("/") && !name.contains("\\") && !name.contains("..")
                            : "Bundle entry must be a flat safe filename: " + name;
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = zis.read(buf)) != -1) baos.write(buf, 0, n);
                    byte[] data = baos.toByteArray();
                    extracted.put(name, data);
                    totalUncompressed += data.length;
                    zis.closeEntry();
                }
            }
            assert extracted.size() == 5 : "Expected 5 extracted ZIP entries, got " + extracted.size();
            assert res5.zipBytes < totalUncompressed
                    : "Bundle ZIP should compress report files (" + res5.zipBytes + " vs " + totalUncompressed + ")";

            byte[] expHtml = TripReport.htmlBytes(gpsTrip);
            byte[] expPdf = TripReport.pdfBytes(gpsTrip);
            byte[] expMd = TripReport.markdownBytes(gpsTrip);
            byte[] expCsv = TripReport.csvBytes(gpsTrip);
            byte[] expGpx = TripReport.gpxBytes(gpsTrip);
            assert Arrays.equals(expHtml, extracted.get(gpsTrip.suggestedFileName(".html"))) : "HTML entry mismatch";
            assert Arrays.equals(expPdf, extracted.get(gpsTrip.suggestedFileName(".pdf"))) : "PDF entry mismatch";
            assert Arrays.equals(expMd, extracted.get(gpsTrip.suggestedFileName(".md"))) : "Markdown entry mismatch";
            assert Arrays.equals(expCsv, extracted.get(gpsTrip.suggestedFileName(".csv"))) : "CSV entry mismatch";
            assert Arrays.equals(expGpx, extracted.get(gpsTrip.suggestedFileName(".gpx"))) : "GPX entry mismatch";
            assertValidPdf(extracted.get(gpsTrip.suggestedFileName(".pdf")), 1);

            for (Map.Entry<String, byte[]> e : extracted.entrySet()) {
                String s = new String(e.getValue(), StandardCharsets.ISO_8859_1);
                assert !s.contains("JMBXNGA2WCZ000001") : "Raw VIN leaked in bundle entry " + e.getKey();
            }

            // 35b. OBD-only trip (no GPS track) -> compressed ZIP with 4 files (.html, .pdf, .md, .csv) and no empty .gpx
            TripRecorder trNoGps = new TripRecorder(t0, t0, "2026-12-29 09:00:00 +0000", "1.5.1");
            trNoGps.setMetadata("ELM327 v1.5", "ETACS 8637A644", "JMBXNGA2WCZ000001", "01 05 0C 0D",
                    TripRecorder.FuelType.DIESEL, false);
            trNoGps.record(t0, t0, "2026-12-29 09:00:00 +0000", Arrays.asList(
                    new VehicleCheck.TelemetryItem("Vehicle speed", "50 km/h", "Driving", false),
                    new VehicleCheck.TelemetryItem("Engine speed", "1600 rpm", "Engine", false)
            ), null);
            TripRecorder.TripSummary noGpsTrip = trNoGps.buildSummary("Stopped by user",
                    t0 + 10_000L, t0 + 10_000L, "2026-12-29 09:00:10 +0000");
            File bundle4Zip = new File(tmpDir, "no_gps_bundle.zip");
            TripReport.BundleResult res4 = TripReport.writeBundleZip(noGpsTrip, null, bundle4Zip);
            assert res4.fileCount == 4 && res4.entryNames.size() == 4
                    : "OBD-only trip without GPS track should package 4 files, got " + res4.fileCount;
            assert !res4.entryNames.contains(noGpsTrip.suggestedFileName(".gpx"))
                    : "OBD-only trip bundle should not include empty .gpx";

            // 35c. Cache isolation between Trip Vault ZIP and Trip Report Bundle ZIP
            File vaultCache = RetainedDiagnostics.pendingZipFile(tmpDir);
            File bundleCache = RetainedDiagnostics.pendingTripBundleZipFile(tmpDir);
            assert !vaultCache.getName().equals(bundleCache.getName()) : "Bundle & Vault ZIP cache files must be distinct";
            java.nio.file.Files.write(vaultCache.toPath(), new byte[]{1, 2, 3});
            TripReport.writeBundleZip(gpsTrip, null, bundleCache);
            assert vaultCache.isFile() && bundleCache.isFile();
            RetainedDiagnostics.clearPendingTripBundleZip(tmpDir);
            assert !bundleCache.exists() && vaultCache.isFile()
                    : "Clearing trip bundle cache must not remove vault backup cache";

            // 35d. Interactive HTML5 embedded offline OSM map (single HTML + ZIP bundle) & API-23 Base64 mod-3 round-trip
            MapProjection.Viewport vpHtml = MapProjection.Viewport.fit(
                    59.329, 59.340, 18.068, 18.074, 1022.0, 372.0, 32.0, 24);
            byte[] jpegMod1 = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10,
                    'J', 'F', 'I', 'F', 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, (byte) 0xFF, (byte) 0xD9};
            byte[] jpegMod0 = Arrays.copyOf(jpegMod1, 21);
            byte[] jpegMod2 = Arrays.copyOf(jpegMod1, 23);
            jpegMod2[22] = (byte) 0xAB;
            for (byte[] sampleJpeg : new byte[][]{jpegMod0, jpegMod1, jpegMod2}) {
                PdfReportWriter.MapBackgroundImage bgHtml = new PdfReportWriter.MapBackgroundImage(sampleJpeg, 1022, 372, vpHtml);
                String mappedHtml = TripReport.formatHtml(gpsTrip, bgHtml);
                String expectedB64 = java.util.Base64.getEncoder().encodeToString(sampleJpeg);
                String needle = "\"bgMap\":{\"img\":\"data:image/jpeg;base64," + expectedB64 + "\",\"w\":1022,\"h\":372,\"z\":" + vpHtml.zoom;
                assert mappedHtml.contains(needle)
                        : "HTML missing exact embedded bgMap payload for len=" + sampleJpeg.length;
                assert mappedHtml.contains(",\"ox\":") && mappedHtml.contains(",\"oy\":") && mappedHtml.contains(",\"zs\":")
                        : "HTML bgMap missing viewport coordinates";
            }
            PdfReportWriter.MapBackgroundImage bgBundle = new PdfReportWriter.MapBackgroundImage(jpegMod1, 1022, 372, vpHtml);
            File mappedBundleZip = new File(tmpDir, "mapped_bundle.zip");
            TripReport.BundleResult mappedRes = TripReport.writeBundleZip(gpsTrip, bgBundle, mappedBundleZip);
            assert mappedRes.fileCount == 5 : "Expected 5 entries in mapped bundle, got " + mappedRes.fileCount;
            Map<String, byte[]> mappedEntries = new LinkedHashMap<>();
            try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(new FileInputStream(mappedBundleZip))) {
                java.util.zip.ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = zis.read(buf)) != -1) baos.write(buf, 0, n);
                    mappedEntries.put(ze.getName(), baos.toByteArray());
                    zis.closeEntry();
                }
            }
            String bundledMappedHtml = new String(mappedEntries.get(gpsTrip.suggestedFileName(".html")), StandardCharsets.UTF_8);
            String bundledMappedPdf = assertValidPdf(mappedEntries.get(gpsTrip.suggestedFileName(".pdf")), 2);
            assert bundledMappedHtml.contains("\"bgMap\":{\"img\":\"data:image/jpeg;base64,"
                    + java.util.Base64.getEncoder().encodeToString(jpegMod1) + "\"")
                    : "Bundled HTML should embed offline bgMap";
            assert bundledMappedPdf.contains("/Subtype /Image") && bundledMappedPdf.contains("/Filter /DCTDecode")
                    : "Bundled PDF should embed offline bgMap";

            // 35e. Interactive HTML5 OSM policy compatibility & fixed-slot HUD layout invariants
            String standaloneHtml = TripReport.formatHtml(gpsTrip);
            assert !standaloneHtml.contains("\"bgMap\":") : "Standalone HTML without bgMap must omit bgMap JSON";
            assert standaloneHtml.contains("<meta name=\"referrer\" content=\"no-referrer-when-downgrade\">")
                    : "HTML missing referrer policy meta tag";
            assert !standaloneHtml.contains("crossOrigin='anonymous'") && !standaloneHtml.contains("crossOrigin=\"anonymous\"")
                    : "HTML tile loader must not set crossOrigin='anonymous' (triggers Origin: null 403 on file://)";
            assert standaloneHtml.contains("tile.openstreetmap.de")
                    && standaloneHtml.contains("tile.openstreetmap.fr/osmfr")
                    && standaloneHtml.contains("OSM Road Map: On (Embedded Offline)")
                    : "HTML missing file:// OSM tile provider fallback or embedded offline mode";
            assert standaloneHtml.contains("hudCards")
                    && standaloneHtml.contains("heldVals")
                    && standaloneHtml.contains(".hud-item.held")
                    && standaloneHtml.contains("min-height:48px")
                    && standaloneHtml.contains("min-width:72px")
                    && standaloneHtml.contains("min-width:190px")
                    : "HTML missing fixed-slot HUD layout and sample-and-hold stabilization";
        } finally {
            deleteRec(tmpDir);
        }
    }

    // ========================================================================================================
    // 36. v1.5.1 Comprehensive Post-Merge Audit Regression Suite (#173-#233)
    // ========================================================================================================
    private static void runV151AuditTests(long t0) throws Exception {
        // 36a (#218). CodingFile.decode rejects oversized files and embedded CR/LF before CRC
        {
            byte[] validCustom = new byte[120];
            validCustom[0] = 0x11;
            byte[] encoded = CodingFile.encode("JMBXNGA2WCZ000001", "8637A644", validCustom);
            CodingFile.Record okRec = CodingFile.decode(encoded);
            assert okRec != null && okRec.crcValid && okRec.copiesMatch : "#218 valid coding file must decode";

            byte[] oversized = Arrays.copyOf(encoded, encoded.length + 500);
            boolean threwOversize = false;
            try { CodingFile.decode(oversized); } catch (IllegalArgumentException e) { threwOversize = true; }
            assert threwOversize : "#218 oversized coding file (> shift + 1240) must be rejected";

            byte[] withCr = Arrays.copyOf(encoded, encoded.length);
            withCr[20] = '\n';
            boolean threwNewline = false;
            try { CodingFile.decode(withCr); } catch (IllegalArgumentException e) { threwNewline = true; }
            assert threwNewline : "#218 embedded newline before CRC must be rejected";
        }

        // 36b (#210, #212). Case-insensitive ATRV voltage & MAC redaction when adapter mentions ADDRESS
        {
            String macStream = "ELM327 v1.5>"
                    + "BT ADDRESS 00:1D:A5:68:98:8B>"
                    + "AUTO>"
                    + "12.6v>";
            Probe.Result pr = Probe.run(
                    new ByteArrayInputStream(macStream.getBytes(StandardCharsets.US_ASCII)),
                    new ByteArrayOutputStream(), text -> {}, () -> false);
            String pRep = pr.report();
            assert pr.recognised() && pr.readings.size() >= 4 && pr.readings.get(3).note.isEmpty()
                    && "12.6v".equalsIgnoreCase(pr.readings.get(3).value)
                    : "#210 Probe must accept lowercase 12.6v: " + pRep + " | " + pr.summary();
            assert !pRep.contains("00:1D:A5:68:98:8B") && pRep.contains("[address]")
                    : "#212 MAC address in AT@1 containing ADDRESS must be redacted: " + pRep;
        }

        // 36c (#191, #216). IsoTp preserves 7F xx 78 before trailing NO DATA, and assembleOrRaw rejects truncated headed MF
        {
            String pendingThenNoData = "504 03 7F 21 78\rNO DATA";
            String pend = IsoTp.assemble(pendingThenNoData, "504", "21");
            assert "7F2178".equals(pend)
                    : "#191 IsoTp.assemble must preserve 7F xx 78 before trailing NO DATA, got " + pend;

            String truncatedHeaded = "504 10 14 61 B2 11 22 33 44\r504 21 55 66 77 88 99 AA BB";
            assert IsoTp.assembleOrRaw(truncatedHeaded, "504", "21") == null
                    : "#216 truncated headed multi-frame must NOT fall back to parseRawReply";

            String tpmsHeaderless = IsoTp.parseRawReply("50 03 00 32 01 F4", "500", "10");
            assert "5003003201F4".equals(tpmsHeaderless)
                    : "#216 headerless 50 03 on TPMS 500 must not be mis-stripped as CAN header, got " + tpmsHeaderless;
        }

        // 36d (#180, #178, #186). Compact per-bit EtacsLiveData events (200-byte flip stays small) + empty Mode 21 rejected
        {
            byte[] blockA = new byte[200];
            byte[] blockB = new byte[200];
            for (int i = 0; i < 200; i++) {
                blockA[i] = 0x00;
                blockB[i] = 0x01; // 1 bit flipped in every byte (200 bit transitions!)
            }
            final String frameA = framesFor("504", "6105" + EtacsCatalog.toHex(blockA));
            final String frameB = framesFor("504", "6105" + EtacsCatalog.toHex(blockB));
            final int[] poll05 = {0};
            final boolean[] stop180 = {false};
            final long[] mono180 = {1000L};
            Etacs.Exchange mock180 = cmd -> {
                if (cmd.startsWith("AT")) return "OK";
                if ("1092".equals(cmd)) return singleFrameFor("504", "5092");
                if ("1081".equals(cmd)) return singleFrameFor("504", "5081");
                if ("2105".equals(cmd)) {
                    poll05[0]++;
                    if (poll05[0] == 1) return frameA;
                    mono180[0] += 500L;
                    stop180[0] = true;
                    return frameB;
                }
                if ("2106".equals(cmd)) return singleFrameFor("504", "6106"); // Empty Mode 21 body (#178!)
                if (cmd.startsWith("21")) return singleFrameFor("504", "7F2112");
                return "NO DATA";
            };
            EtacsLiveData eld = new EtacsLiveData(mock180, mock180, null,
                    () -> stop180[0], ms -> {}, () -> mono180[0]);
            EtacsLiveData.Report rep180 = eld.run(
                    EtacsLiveData.ScanMode.ETACS_LIVE_WATCH, "2026-12-29 12:00:00 +0000", "ELM327 v1.5", "");
            assert rep180 != null && rep180.toggles.size() == 200
                    : "#180 expected 200 bit toggles, got " + (rep180 == null ? -1 : rep180.toggles.size());
            assert rep180.text.length() < 40_000
                    : "#180 compact per-bit ToggleEvents must keep report far below 1 MiB Binder cap, got " + rep180.text.length();
            for (EtacsLiveData.LivePid lp : rep180.modules.get(0).pids) {
                assert lp.pid != 0x06 : "#178 empty Mode 21 body (61 06) must be rejected";
            }
        }

        // 36e (#201, #203, #225). MapProjection unwrapped pan + TileCacheCore Cache-Control & PNG validation
        {
            MapProjection.Viewport vp = MapProjection.Viewport.fitRoute(
                    Arrays.asList(new double[]{59.33, 179.5}, new double[]{59.34, -179.5}), 400, 300, 20, 17);
            MapProjection.Viewport panned = vp.transformed(1.0, -500.0, 0.0, 17);
            assert Math.abs(panned.projectX(panned.centerLon) - 200.0) < 1.0
                    : "#201 centerLon must stay aligned with worldX after large pan";

            File cacheDir = java.nio.file.Files.createTempDirectory("dc-v151-tile").toFile();
            java.util.concurrent.ExecutorService ex151 = java.util.concurrent.Executors.newSingleThreadExecutor();
            try {
                final byte[] pngBytes = new byte[64];
                System.arraycopy(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}, 0, pngBytes, 0, 8);
                final byte[] htmlErr = "<html><body>503 Service Unavailable - tile server error</body></html>".getBytes(StandardCharsets.UTF_8);
                TileCacheCore core = new TileCacheCore(
                        (z, x, y, etag, ims, ct, rt) -> {
                            if (x == 1) return new TileCacheCore.FetchResponse(200, pngBytes, "max-age=3600, no-store", "", "", "");
                            if (x == 2) return new TileCacheCore.FetchResponse(200, htmlErr, "max-age=3600", "", "", "");
                            return new TileCacheCore.FetchResponse(200, pngBytes, "max-age=999999999999999999", "", "\"e\"", "");
                        },
                        new TileCacheCore.Clock() {
                            @Override public long nowMs() { return 1_700_000_000_000L; }
                            @Override public long monoMs() { return 10_000L; }
                        },
                        ex151, 600, 16L * 1024 * 1024, 7L * 86400_000L, 30_000L);
                core.setRoadMapEnabled(true);
                File tileDir = new File(cacheDir, TileCacheCore.TILE_DIR_NAME);
                core.fetchTileSync(cacheDir, 10, 1, 1, true, 13_000L);
                assert !new File(tileDir, "10_1_1.png").exists() && !new File(tileDir, "10_1_1.meta").exists()
                        : "#203 Cache-Control: max-age=3600, no-store must NOT persist to disk";
                TileCacheCore.TileData badTile = core.fetchTileSync(cacheDir, 10, 2, 1, true, 13_000L);
                assert badTile == null && !new File(tileDir, "10_2_1.png").exists()
                        : "#193 non-PNG response bytes must be rejected";
                TileCacheCore.TileData okTile = core.fetchTileSync(cacheDir, 10, 3, 1, true, 13_000L);
                assert okTile != null && new File(tileDir, "10_3_1.png").exists()
                        : "#203 overflowing max-age must clamp safely and cache valid PNG";
            } finally {
                ex151.shutdownNow();
                deleteRec(cacheDir);
            }
        }

        // 36f (#175, #176, #182, #185). Vault export/import consistency, EOCD truncation, temp cleanup, total ordering
        {
            // #185: All 6 permutations of DST fall-back + unparseable timestamp MUST yield identical sorted order
            String[][] raw = {
                    {"2025-11-02 01:55:00 -0400", "A"}, // 05:55 UTC (earlier!)
                    {"2025-11-02 01:05:00 -0500", "B"}, // 06:05 UTC (later!)
                    {"2025-11-02 01:30:00", "C"}        // unknown offset -> strictly before known instants
            };
            int[][] perms = {{0,1,2},{0,2,1},{1,0,2},{1,2,0},{2,0,1},{2,1,0}};
            for (int[] perm : perms) {
                List<String[]> list = new ArrayList<>();
                for (int idx : perm) list.add(raw[idx]);
                Collections.sort(list, (x, y) -> TripRecorder.compareTripTimestamp(x[0], x[1], y[0], y[1]));
                assert "C".equals(list.get(0)[1]) && "A".equals(list.get(1)[1]) && "B".equals(list.get(2)[1])
                        : "#185 comparator must be a strict total order across all permutations";
            }

            File tmp = java.nio.file.Files.createTempDirectory("dc-v151-vault").toFile();
            try {
                File src = new File(tmp, "src");
                src.mkdirs();
                String goodTrip = "#DCTRIP-3\ntripId\tGOOD-1\nappVersion\t1.5.1\nstartedIso\t2026-12-01 08:00:00 +0000\n"
                        + "endedIso\t2026-12-01 08:05:00 +0000\nstopReason\tStopped\nprofileKey\tETACS 8637A644\n"
                        + "fuelType\tdiesel\ndurationMs\t300000\ndistanceKm\t5.000\ntotalSamples\t1\nretainedSamples\t1\n"
                        + "#CHANNELS\n#ALERTS\n#SAMPLES\tVehicle speed\n"
                        + "1\t1000\t1764576001000\t2026-12-01 08:00:01 +0000\t\t\t\t\t\t\t\t50 km/h\n#END\t1\n";
                String badRowTrip = "#DCTRIP-3\ntripId\tBAD-1\nappVersion\t1.5.1\nstartedIso\t2026-12-01 09:00:00 +0000\n"
                        + "endedIso\t2026-12-01 09:05:00 +0000\nstopReason\tStopped\nprofileKey\tETACS 8637A644\n"
                        + "fuelType\tdiesel\ndurationMs\t300000\ndistanceKm\t5.000\ntotalSamples\t1\nretainedSamples\t1\n"
                        + "#CHANNELS\n#ALERTS\n#SAMPLES\tVehicle speed\n"
                        + "incomplete\n#END\t1\n";
                java.nio.file.Files.write(new File(src, "good.dctrip").toPath(), goodTrip.getBytes(StandardCharsets.UTF_8));
                java.nio.file.Files.write(new File(src, "bad.dctrip").toPath(), badRowTrip.getBytes(StandardCharsets.UTF_8));

                File zipOut = new File(tmp, "export.zip");
                TripVaultArchive.ExportResult exp = TripVaultArchive.exportZipToFile(src, zipOut);
                assert exp.exportedCount == 1 && exp.skippedDamagedCount == 1 && exp.incomplete
                        : "#175 damaged sample row must be excluded at export and reported: " + exp.summary;

                // #176: Truncating EOCD off the ZIP must be detected as incomplete!
                byte[] fullZip = java.nio.file.Files.readAllBytes(zipOut.toPath());
                byte[] noEocd = Arrays.copyOf(fullZip, Math.max(0, fullZip.length - 30));
                File dstTrunc = new File(tmp, "dst_trunc");
                TripVaultArchive.ImportResult impTrunc = TripVaultArchive.importZip(new ByteArrayInputStream(noEocd), dstTrunc);
                assert impTrunc.incomplete : "#176 ZIP missing EOCD trailer must report incomplete=true: " + impTrunc.summary;

                // #182: Cutting mid-entry must return partial ImportResult and leave zero .tmp files
                byte[] midCut = Arrays.copyOf(fullZip, Math.min(fullZip.length, 64));
                File dstCut = new File(tmp, "dst_cut");
                TripVaultArchive.ImportResult impCut = TripVaultArchive.importZip(new ByteArrayInputStream(midCut), dstCut);
                assert impCut.incomplete : "#182 mid-stream cut must report incomplete=true";
                File[] remCut = dstCut.listFiles();
                if (remCut != null) {
                    for (File f : remCut) assert !f.getName().endsWith(".tmp") : "#182 leftover .tmp file: " + f.getName();
                }
            } finally {
                deleteRec(tmp);
            }
        }

        // 36g (#183, #184, #205, #206, #209, #228, #229, #230). TripRecorder analytics, NaN guard, live DPF, TripTrends, GPX/HTML
        {
            // #206: 2 Hz OBD without speed + 1 Hz GPS at 60 km/h -> movingTimeMs ~ durationMs, avgMoving ~ 60 km/h
            long baseWall = t0;
            TripRecorder rec206 = new TripRecorder(baseWall, baseWall, "2026-12-29 08:00:00 +0000", "1.5.1");
            double lat = 59.330000;
            for (int step = 0; step <= 120; step++) { // 60 s at 2 Hz
                long ts = baseWall + step * 500L;
                boolean newFix = (step % 2 == 0);
                if (newFix && step > 0) {
                    // 60 km/h = 16.6667 m/s -> ~0.0001499 deg lat per second
                    lat += 0.0001499;
                }
                long gpsTs = baseWall + (step / 2) * 1000L;
                TripRecorder.GpsFix fix = gpsFix(gpsTs, lat, 18.070, 20.0, 60.0, 4.0f);
                rec206.record(ts, ts, "2026-12-29 08:00:00 +0000",
                        Collections.singletonList(new VehicleCheck.TelemetryItem("Engine speed", "1800 rpm", "Engine", false)),
                        fix);
            }
            TripRecorder.TripSummary sum206 = rec206.buildSummary("Done", baseWall + 60_000L, baseWall + 60_000L, "2026-12-29 08:01:00 +0000");
            assert sum206.movingTimeMs >= 58_000L && sum206.avgMovingSpeedKmh > 50.0 && sum206.avgMovingSpeedKmh < 70.0
                    : "#206 GPS-only speed classification must credit full segCoverageMs: moving="
                    + sum206.movingTimeMs + " avgMoving=" + sum206.avgMovingSpeedKmh;

            // #205: NaN in .dctrip must NOT poison TripTrends totals or PdfReportWriter
            File dir205 = java.nio.file.Files.createTempDirectory("dc-v151-nan").toFile();
            try {
                String nanTrip = "#DCTRIP-3\ntripId\tNAN-1\nappVersion\t1.5.1\nstartedIso\t2026-12-01 08:00:00 +0000\n"
                        + "endedIso\t2026-12-01 08:05:00 +0000\nstopReason\tStopped\nprofileKey\tETACS 8637A644\n"
                        + "fuelType\tdiesel\ndurationMs\t300000\ndistanceKm\tNaN\npairedDistanceKm\tInfinity\n"
                        + "totalSamples\t0\nretainedSamples\t0\n#CHANNELS\nSpeed\tkm/h\t-5\t0\t100\t50\t0\t0\tfalse\t0\t0\n"
                        + "#ALERTS\n#SAMPLES\n#END\t0\n";
                File nf = new File(dir205, "nan.dctrip");
                java.nio.file.Files.write(nf.toPath(), nanTrip.getBytes(StandardCharsets.UTF_8));
                TripRecorder.TripSummary loadedNan = TripRecorder.loadSummaryOnly(nf);
                assert loadedNan != null && !Double.isNaN(loadedNan.distanceKm) && loadedNan.channels.get("Speed").count == 0
                        : "#205 parseDouble must reject NaN/Infinity and clamp negative channel count";
                TripTrends.Report trNan = TripTrends.analyze(Arrays.asList(loadedNan, sum206), "", "");
                assert !Double.isNaN(trNan.totalDistanceKm) && trNan.totalDistanceKm > 0.5
                        : "#205 TripTrends totalDistanceKm must not be poisoned by NaN";
            } finally {
                deleteRec(dir205);
            }

            // #183, #209, #228: Unassigned "OBD Vehicle" DPF ambiguity, tag case dedup, and tag-filtered vehicle DPF count
            TripRecorder.TripSummary obdDpf1 = new TripRecorder.TripSummary(
                    "U1", "1.5.1", "2026-12-01 08:00:00 +0000", "2026-12-01 08:30:00 +0000", "Done",
                    "ELM", "OBD Vehicle", "", "", "", "", TripRecorder.FuelType.DIESEL,
                    1_800_000L, 1_500_000L, 300_000L, 100, 100, 1.0, 20.0, 20.0, 20.0, "GPS",
                    40.0, 48.0, 90.0, 90.0, false, 0.0, false, 0, 0, 0, 0,
                    1.2, 6.0, "MAF", 100, 100, 100, new long[4], new long[4],
                    Collections.<String, TripRecorder.ChannelStats>emptyMap(), Collections.<TripRecorder.AlertEvent>emptyList(),
                    0, Collections.<TripRecorder.Sample>emptyList(), "", false, false, "", "Commute", 1.2, 20.0, 1);
            TripRecorder.TripSummary obdDpf2 = new TripRecorder.TripSummary(
                    "U2", "1.5.1", "2026-12-02 08:00:00 +0000", "2026-12-02 08:30:00 +0000", "Done",
                    "ELM", "OBD Vehicle", "", "", "", "", TripRecorder.FuelType.DIESEL,
                    1_800_000L, 1_500_000L, 300_000L, 100, 100, 1.0, 25.0, 25.0, 25.0, "GPS",
                    50.0, 60.0, 100.0, 100.0, false, 0.0, false, 0, 0, 0, 0,
                    0.0, 0.0, "MAF", 100, 100, 100, new long[4], new long[4],
                    Collections.<String, TripRecorder.ChannelStats>emptyMap(), Collections.<TripRecorder.AlertEvent>emptyList(),
                    0, Collections.<TripRecorder.Sample>emptyList(), "", false, false, "", "commute", 0.0, 25.0, 1);
            TripTrends.Report trUnassigned = TripTrends.analyze(Arrays.asList(obdDpf1, obdDpf2), "", "");
            assert trUnassigned.dpfIntervalsAmbiguous && trUnassigned.dpfIntervalsUnassigned
                    : "#183 generic OBD Vehicle DPF intervals must be marked ambiguous/unassigned";
            assert trUnassigned.availableTags.size() == 1
                    : "#228 tags differing only in case must be deduplicated: " + trUnassigned.availableTags;
            assert trUnassigned.hasFuelEconomy && Math.abs(trUnassigned.overallFuelL100Km - (1.2 / 45.0) * 100.0) < 0.05
                    : "#184 recorded 0.0 L overrun distance must be included in fleet L/100 km: " + trUnassigned.overallFuelL100Km;

            // #230: HTML fallback zoom=4 and GPX control char stripping
            String html230 = TripReport.formatHtml(sum206);
            assert html230.contains("let zoom=4;") : "#230 HTML map fallback zoom must initialize to 4";
            TripRecorder.TripSummary ctrlTrip = new TripRecorder.TripSummary(
                    "C1", "1.5.1\u0007", "2026-12-01 08:00:00 +0000", "2026-12-01 08:01:00 +0000", "Done\u0000\u001F",
                    "ELM", "ETACS\u0008 8637A644", "", "", "", "", TripRecorder.FuelType.DIESEL,
                    60_000L, 60_000L, 0L, 0, 0, 0, 0, 0, 0, "GPS", 0, 0, 0, 0,
                    false, 0, false, 0, 0, 0, 0, 0, 0, "", 0, 0, 0, new long[4], new long[4],
                    Collections.<String, TripRecorder.ChannelStats>emptyMap(), Collections.<TripRecorder.AlertEvent>emptyList(),
                    0, Collections.<TripRecorder.Sample>emptyList(), "", false, false, "", "", 0, 0, 0);
            String gpx230 = TripReport.formatGpx(ctrlTrip);
            assert !gpx230.contains("\u0000") && !gpx230.contains("\u0007") && !gpx230.contains("\u0008") && !gpx230.contains("\u001F")
                    : "#230 GPX escapeXml must strip illegal XML 1.0 control characters";
        }

        // 36h (#196, #207). Pre-trip GPS rejection, NETWORK overlay filtering, and cold-start GPS re-anchor
        {
            long startMs = t0 + 100_000L;
            TripRecorder rec196 = new TripRecorder(startMs, startMs, "2026-12-29 09:00:00 +0000", "1.5.1");
            // Pre-trip cached fix from 12s before start must be rejected (#207)
            rec196.record(startMs + 1000L, startMs + 1000L, "2026-12-29 09:00:01 +0000",
                    Collections.<VehicleCheck.TelemetryItem>emptyList(),
                    new TripRecorder.GpsFix(startMs - 12_000L, 59.300, 18.070, 20.0, true, 100.0, true, 0f, false, 5f, true, "gps"));
            assert rec196.buildSummary("check", startMs + 1000L, startMs + 1000L, "").gpsFixCount == 0
                    : "#207 pre-trip getLastKnownLocation fix must be rejected";

            // Cold start anchored by coarse 1500m NETWORK fix, then 4m GPS fixes 2 km away must re-anchor (#196)
            rec196.record(startMs + 2000L, startMs + 2000L, "2026-12-29 09:00:02 +0000",
                    Collections.<VehicleCheck.TelemetryItem>emptyList(),
                    new TripRecorder.GpsFix(startMs + 2000L, 59.300, 18.070, 20.0, true, 0.0, false, 0f, false, 1500f, true, "network"));
            rec196.record(startMs + 3000L, startMs + 3000L, "2026-12-29 09:00:03 +0000",
                    Collections.<VehicleCheck.TelemetryItem>emptyList(),
                    new TripRecorder.GpsFix(startMs + 3000L, 59.320, 18.070, 20.0, true, 50.0, true, 0f, false, 4f, true, "gps"));
            // Subsequent 200m NETWORK fix 1s later during active GPS lock must be ignored (#196)
            rec196.record(startMs + 4000L, startMs + 4000L, "2026-12-29 09:00:04 +0000",
                    Collections.<VehicleCheck.TelemetryItem>emptyList(),
                    new TripRecorder.GpsFix(startMs + 4000L, 59.350, 18.100, 20.0, true, 0.0, false, 0f, false, 200f, true, "network"));
            TripRecorder.TripSummary sum196 = rec196.buildSummary("Done", startMs + 4000L, startMs + 4000L, "");
            assert sum196.gpsFixCount == 2 && sum196.gpsDistanceKm < 0.01
                    : "#196 must re-anchor from coarse network fix to 4m GPS (without counting 2km jump) and reject subsequent coarse network overlay: count="
                    + sum196.gpsFixCount + " dist=" + sum196.gpsDistanceKm;
        }

        // 36i (#181, #197, #198, #208). Unique staged ZIP files + RuntimeException resilience + deferCompletion handoff
        {
            File tmpZipDir = java.nio.file.Files.createTempDirectory("dc-v151-zipop").toFile();
            try {
                File zA = RetainedDiagnostics.createPendingZipFile(tmpZipDir, 1L);
                File zB = RetainedDiagnostics.createPendingZipFile(tmpZipDir, 2L);
                assert !zA.getName().equals(zB.getName()) : "#181 distinct ops must get unique ZIP paths";
                java.nio.file.Files.write(zA.toPath(), new byte[]{1, 2});
                java.nio.file.Files.write(zB.toPath(), new byte[]{3, 4});
                RetainedDiagnostics.cleanupStalePendingZips(tmpZipDir, zB, null);
                assert !zA.exists() && zB.exists() : "#181 cleanup must preserve actively owned ZIP B";
            } finally {
                deleteRec(tmpZipDir);
            }

            // #197 + #198: WriteSessionHost recovers from RuntimeException and hands off deferCompletion to new listener
            WriteSessionHost wsh = new WriteSessionHost();
            final java.util.concurrent.CountDownLatch done197 = new java.util.concurrent.CountDownLatch(1);
            final WriteSessionHost.Completion[] got197 = {null};
            WriteSessionHost.Listener lOld = new WriteSessionHost.Listener() {
                @Override public void onStatus(String t) {}
                @Override public void onProgress(String s) {}
                @Override public void onCompleted(WriteSessionHost.Completion c) {
                    got197[0] = c;
                    done197.countDown();
                }
            };
            WriteSessionHost.Transport boomTransport = new WriteSessionHost.Transport() {
                @Override public void connect() { throw new IllegalStateException("simulated binder crash"); }
                @Override public InputStream input() { return null; }
                @Override public OutputStream output() { return null; }
                @Override public void settle(InputStream in) {}
                @Override public void close() {}
            };
            assert wsh.start(VehicleCheck.Mode.WRITE_CUSTOM, "now", boomTransport, null, null, null, 2000L, lOld);
            assert done197.await(3, java.util.concurrent.TimeUnit.SECONDS) && !wsh.isRunning() && got197[0] != null
                    : "#197 RuntimeException in WriteSessionHost must never wedge isRunning()";

            // #198: deferCompletion from old listener hands off immediately to newer attached listener
            final WriteSessionHost.Completion[] handedOff = {null};
            WriteSessionHost.Listener lNew = new WriteSessionHost.Listener() {
                @Override public void onStatus(String t) {}
                @Override public void onProgress(String s) {}
                @Override public void onCompleted(WriteSessionHost.Completion c) { handedOff[0] = c; }
            };
            wsh.attach(lNew);
            wsh.deferCompletion(lOld, got197[0]);
            assert handedOff[0] == got197[0] : "#198 deferCompletion must deliver immediately to newer attached listener";

            // #197 + #198 + #208: TripSessionHost recovers from RuntimeException and hands off deferCompletion
            TripSessionHost tsh = new TripSessionHost();
            final java.util.concurrent.CountDownLatch tripDone = new java.util.concurrent.CountDownLatch(1);
            final TripSessionHost.Completion[] tripComp = {null};
            TripSessionHost.Listener tlOld = new TripSessionHost.Listener() {
                @Override public void onTripStatus(String t) {}
                @Override public void onTripProgress(TripRecorder.LiveState s, String sum) {}
                @Override public void onTripCompleted(TripSessionHost.Completion c) {
                    tripComp[0] = c;
                    tripDone.countDown();
                }
            };
            assert tsh.start(boomTransport, new File(System.getProperty("java.io.tmpdir")), "ETACS 8637A644", "", tlOld);
            assert tripDone.await(3, java.util.concurrent.TimeUnit.SECONDS) && !tsh.isRunning() && tripComp[0] != null
                    : "#197 RuntimeException in TripSessionHost must never wedge isRunning()";
            final TripSessionHost.Completion[] tripHanded = {null};
            TripSessionHost.Listener tlNew = new TripSessionHost.Listener() {
                @Override public void onTripStatus(String t) {}
                @Override public void onTripProgress(TripRecorder.LiveState s, String sum) {}
                @Override public void onTripCompleted(TripSessionHost.Completion c) { tripHanded[0] = c; }
            };
            tsh.attach(tlNew);
            tsh.deferCompletion(tlOld, tripComp[0]);
            assert tripHanded[0] == tripComp[0] : "#198 TripSessionHost.deferCompletion must hand off to newer listener";
        }
    }

    // ========================================================================================================
    // 37. v1.5.1 Post-Merge Audit Regression Suite (#235-#260)
    // ========================================================================================================
    private static void runV151PostMergeAuditTests(long t0) throws Exception {
        // 37a (#235, #236). IsoTp headerless Mode 21 replies preserved; short ATD1 DLC 1..7 assembled; other CAN IDs dropped
        {
            assert "6101AA".equals(IsoTp.assembleOrRaw("61 01 AA", "7E8", "2101")) : "#235 61 01 AA";
            assert "61021234".equals(IsoTp.assembleOrRaw("61 02 12 34", "7E8", "2102")) : "#235 61 02 12 34";
            assert "6103123456".equals(IsoTp.assembleOrRaw("61 03 12 34 56", "7E8", "2103")) : "#235 61 03 12 34 56";
            assert "61081122334455667788".equals(
                    IsoTp.assembleOrRaw("61 08 11 22 33 44 55 66 77 88", "7E8", "2108")) : "#235 61 08 8B";
            assert "50021234".equals(IsoTp.assembleOrRaw("50 02 12 34", "504", "1002")) : "#235 50 02";
            assert "6101AA".equals(IsoTp.assembleOrRaw("6101AA", "7E8", "2101")) : "#235 ATS0 6101AA";
            assert IsoTp.parseRawReply("7E9 3 02 50 92", "7E8", "1092") == null : "#235 spaced ATD1 other ECU dropped";
            assert IsoTp.parseRawReply("505 4 03 7F 21 31", "504", "2110") == null : "#235 spaced ATD1 505 dropped";
            assert IsoTp.parseRawReply("50580250920000000000", "504", "1092") == null : "#235 ATS0 ATD1-8 505 dropped";

            assert "5092".equals(IsoTp.assembleOrRaw("504 3 02 50 92", "504", "1092"))
                    : "#236 ATD1 DLC 3 short frame must assemble";
            assert "7F2131".equals(IsoTp.assembleOrRaw("7E8 4 03 7F 21 31", "7E8", "2110"))
                    : "#236 ATD1 DLC 4 short frame must assemble";
        }

        // 37b (#237, #256). Etacs.writeCustom: no unframed 1081 on ATCAF0 recovery failure; honest uncertain reporting on lost confirmation + mutation
        {
            byte[] targetCus = EtacsCatalog.parseHex(DATA_NOT_AUTO);
            byte[] freshCus = EtacsCatalog.parseHex(DATA);
            final List<String> sent237 = new ArrayList<>();
            Etacs.Exchange mock237 = cmd -> {
                sent237.add(cmd);
                if ("ATCAF1".equals(cmd) && sent237.contains("ATCAF0")) return "ERROR";
                if (cmd.startsWith("AT")) return "OK";
                if ("1092".equals(cmd)) return singleFrameFor("504", "5092");
                if ("1A87".equals(cmd)) return framesFor("504", ID);
                if ("1A9C".equals(cmd)) return framesFor("504", SW);
                if ("1A90".equals(cmd)) return framesFor("504", VIN_HEX);
                if ("21B2".equals(cmd)) return framesFor("504", "61B2" + DATA);
                if (cmd.startsWith("10")) return "5040230000000000000";
                if (cmd.startsWith("2")) return "504027BB20000000000";
                return "OK";
            };
            Etacs et237 = new Etacs(mock237, mock237, s -> {}, NO_SLEEP, (v, p, bk, d) -> "backup.bin");
            Etacs.WriteOutcome out237 = et237.writeCustom("8637A644", targetCus, freshCus, true);
            assert !out237.ok && out237.uncertain : "#237 format recovery failure must be uncertain: " + out237.summary;
            assert !sent237.contains("1081") : "#237 must NOT send raw 1081 under ATCAF0: " + sent237;

            // #256: Lost/pending confirmation on 3B B2 + mutated 21 B2 read-back must set uncertain=true and not say rejected
            final String mutatedHex = "000102100405060708090A0B0C0D0E0F101112131415161718";
            final int[] b2Count = {0};
            Etacs.Exchange mock256 = cmd -> {
                if (cmd.startsWith("AT")) return "OK";
                if ("1092".equals(cmd)) return singleFrameFor("504", "5092");
                if ("1081".equals(cmd)) return singleFrameFor("504", "5081");
                if ("1A87".equals(cmd)) return framesFor("504", ID);
                if ("1A9C".equals(cmd)) return framesFor("504", SW);
                if ("1A90".equals(cmd)) return framesFor("504", VIN_HEX);
                if ("21B2".equals(cmd)) {
                    b2Count[0]++;
                    return framesFor("504", "61B2" + (b2Count[0] == 1 ? DATA : mutatedHex));
                }
                if ("1800FF00".equals(cmd)) return singleFrameFor("504", "5800");
                if ("023E02".equals(cmd) || "3E02".equals(cmd)) return "504 03 7F 3B 78\rNO DATA";
                return "NO DATA";
            };
            Etacs et256 = new Etacs(mock256, mock256, s -> {}, NO_SLEEP, (v, p, bk, d) -> "backup.bin");
            Etacs.WriteOutcome out256 = et256.writeCustom("8637A644", targetCus, freshCus, true);
            assert !out256.ok && out256.wrote && out256.uncertain
                    && !out256.summary.contains("ETACS rejected")
                    : "#256 mutated read-back with 7F 3B 78 must be uncertain and not 'rejected': " + out256.summary;
        }

        // 37c (#238). Etacs.writeVariant must NOT treat 7F 11 78 on 11 01 reboot as definitive reboot rejection
        {
            byte[] targetVar = EtacsCatalog.parseHex(VARIANT_EDITED);
            byte[] freshVar = EtacsCatalog.parseHex(VARIANT_DATA);
            final boolean[] rebooted = {false};
            final int[] postSessCalls = {0};
            Etacs.Exchange mock238 = cmd -> {
                if (cmd.startsWith("AT")) return "OK";
                if ("1092".equals(cmd)) {
                    if (rebooted[0]) {
                        postSessCalls[0]++;
                        return postSessCalls[0] == 1 ? "NO DATA" : singleFrameFor("504", "5092");
                    }
                    return singleFrameFor("504", "5092");
                }
                if ("1081".equals(cmd)) return singleFrameFor("504", "5081");
                if ("1A87".equals(cmd)) return framesFor("504", ID);
                if ("1A9C".equals(cmd)) return framesFor("504", SW);
                if ("1A90".equals(cmd)) return framesFor("504", VIN_HEX);
                if ("21B0".equals(cmd)) {
                    return framesFor("504", "61B0" + (rebooted[0] ? VARIANT_EDITED : VARIANT_DATA) + VARIANT_TRAILER);
                }
                if ("21B2".equals(cmd)) return framesFor("504", "61B2" + DATA);
                if ("8502FF0002".equals(cmd) || "8502FF0001".equals(cmd)) return "NO DATA";
                if ("2701".equals(cmd)) return singleFrameFor("504", "670111223344");
                if (cmd.startsWith("2702")) return singleFrameFor("504", "670234");
                if ("023E02".equals(cmd)) return "504 02 7B B0";
                if ("1101".equals(cmd)) {
                    rebooted[0] = true;
                    return "504 03 7F 11 78\rNO DATA";
                }
                if ("1800FF00".equals(cmd)) return singleFrameFor("504", "5800");
                return "NO DATA";
            };
            Etacs et238 = new Etacs(mock238, mock238, s -> {}, NO_SLEEP, (v, p, bk, d) -> "backup.bin");
            Etacs.WriteOutcome out238 = et238.writeVariant("8637A644", targetVar, freshVar, true, null, null);
            assert out238.ok && out238.rebooted && out238.verified && postSessCalls[0] >= 2
                    : "#238 7F 11 78 on 11 01 must proceed to reboot reconnect loop: " + out238.summary;
        }

        // 37d (#247). MultiEcuScan.clearModuleDtcs aborts without sending 14 xx on unresolved 7F 10 78 or mismatched 50 xx
        {
            for (String badSess : new String[]{"7F1078", "5001"}) {
                final List<String> sent247 = new ArrayList<>();
                Etacs.Exchange ex247 = cmd -> {
                    sent247.add(cmd);
                    if (cmd.startsWith("AT")) return "OK";
                    if ("1003".equals(cmd) || "1092".equals(cmd)) return singleFrameFor("7E8", badSess);
                    return "NO DATA";
                };
                MultiEcuScan mes = new MultiEcuScan(ex247, ex247, s -> {});
                MultiEcuScan.ClearResult cr = mes.clearModuleDtcs("Engine", "7E0", "7E8", true);
                assert !cr.ok : "#247 must fail clear on " + badSess;
                for (String c : sent247) {
                    assert !c.startsWith("14") : "#247 must NOT send 14 xx after " + badSess + ", sent: " + sent247;
                }
            }
        }

        // 37e (#246). EnhancedEngineScan & EtacsLiveData live-watch finally distinguishes cooperative Stop vs real transport IOException
        {
            final boolean[] cancel246a = {false};
            final int[] polls246a = {0};
            final EnhancedEngineScan.Report[] lastEng = {null};
            Etacs.Exchange engStopEx = cmd -> {
                if (cmd.startsWith("AT")) return "OK";
                if ("2101".equals(cmd)) {
                    polls246a[0]++;
                    if (polls246a[0] == 1) return singleFrameFor("7E8", "61011234");
                    cancel246a[0] = true;
                    throw new java.io.InterruptedIOException("cancelled");
                }
                return "NO DATA";
            };
            EnhancedEngineScan engStop = new EnhancedEngineScan(engStopEx, engStopEx, s -> {},
                    () -> cancel246a[0], ms -> {}, () -> 1000L);
            engStop.setUpdateListener(r -> lastEng[0] = r);
            try { engStop.run(EnhancedEngineScan.ProbeScope.LIVE_WATCH, "2026-12-29", "ELM", ""); }
            catch (java.io.InterruptedIOException expected) {}
            assert lastEng[0] != null && !lastEng[0].liveActive && !lastEng[0].interrupted
                    && !lastEng[0].statusNote.toLowerCase(Locale.ROOT).contains("transport error")
                    : "#246 cooperative Stop in EnhancedEngineScan must not report transport error: "
                    + (lastEng[0] == null ? "null" : lastEng[0].statusNote);

            final int[] polls246b = {0};
            final EnhancedEngineScan.Report[] lastEngErr = {null};
            Etacs.Exchange engErrEx = cmd -> {
                if (cmd.startsWith("AT")) return "OK";
                if ("2101".equals(cmd)) {
                    polls246b[0]++;
                    if (polls246b[0] == 1) return singleFrameFor("7E8", "61011234");
                    throw new IOException("BT drop");
                }
                return "NO DATA";
            };
            EnhancedEngineScan engErr = new EnhancedEngineScan(engErrEx, engErrEx, s -> {},
                    () -> false, ms -> {}, () -> 1000L);
            engErr.setUpdateListener(r -> lastEngErr[0] = r);
            try { engErr.run(EnhancedEngineScan.ProbeScope.LIVE_WATCH, "2026-12-29", "ELM", ""); }
            catch (IOException expected) {}
            assert lastEngErr[0] != null && !lastEngErr[0].liveActive && lastEngErr[0].interrupted
                    && lastEngErr[0].statusNote.contains("Interrupted by transport error")
                    : "#246 transport IOException in EnhancedEngineScan must set interrupted=true";

            final boolean[] cancel246c = {false};
            final int[] etPolls = {0};
            final EtacsLiveData.Report[] lastEtStop = {null};
            EtacsLiveData etStop = new EtacsLiveData(cmd -> {
                if (cmd.startsWith("AT")) return "OK";
                if ("1092".equals(cmd)) return singleFrameFor("504", "5092");
                if ("1081".equals(cmd)) return singleFrameFor("504", "5081");
                if ("2105".equals(cmd)) {
                    etPolls[0]++;
                    if (etPolls[0] == 1) return singleFrameFor("504", "6105AABB");
                    cancel246c[0] = true;
                    throw new java.io.InterruptedIOException("cancelled");
                }
                return "NO DATA";
            }, cmd -> "1081".equals(cmd) ? singleFrameFor("504", "5081") : "OK",
                    s -> {}, () -> cancel246c[0], ms -> {}, () -> 1000L);
            etStop.setUpdateListener(r -> lastEtStop[0] = r);
            try { etStop.run(EtacsLiveData.ScanMode.ETACS_LIVE_WATCH, "2026-12-29", "ELM", ""); }
            catch (java.io.InterruptedIOException expected) {}
            assert lastEtStop[0] != null && !lastEtStop[0].liveActive && !lastEtStop[0].interrupted
                    && !lastEtStop[0].statusNote.toLowerCase(Locale.ROOT).contains("transport error")
                    : "#246 cooperative Stop in EtacsLiveData must not report transport error";

            final int[] etPollsErr = {0};
            final EtacsLiveData.Report[] lastEtErr = {null};
            EtacsLiveData etErr = new EtacsLiveData(cmd -> {
                if (cmd.startsWith("AT")) return "OK";
                if ("1092".equals(cmd)) return singleFrameFor("504", "5092");
                if ("1081".equals(cmd)) return singleFrameFor("504", "5081");
                if ("2105".equals(cmd)) {
                    etPollsErr[0]++;
                    if (etPollsErr[0] == 1) return singleFrameFor("504", "6105AABB");
                    throw new IOException("BT drop");
                }
                return "NO DATA";
            }, cmd -> "1081".equals(cmd) ? singleFrameFor("504", "5081") : "OK",
                    s -> {}, () -> false, ms -> {}, () -> 1000L);
            etErr.setUpdateListener(r -> lastEtErr[0] = r);
            try { etErr.run(EtacsLiveData.ScanMode.ETACS_LIVE_WATCH, "2026-12-29", "ELM", ""); }
            catch (IOException expected) {}
            assert lastEtErr[0] != null && !lastEtErr[0].liveActive && lastEtErr[0].interrupted
                    && lastEtErr[0].statusNote.contains("Interrupted by transport error")
                    : "#246 transport IOException in EtacsLiveData must set interrupted=true";
        }

        // 37f (#239, #240). TripRecorder 3-fix GPS teleport re-anchor under 2 Hz OBD + no movingTimeMs double-count
        {
            // #239: Start at 59.330, jump ~2 km north (59.348, same 10m acc), feed 20 2Hz OBD polls with 10 1Hz GPS fixes
            TripRecorder rec239 = new TripRecorder(t0, t0, "2026-12-29 10:00:00 +0000", "1.5.1");
            rec239.record(t0, t0, "2026-12-29 10:00:00 +0000",
                    Collections.singletonList(new VehicleCheck.TelemetryItem("Vehicle speed", "50 km/h", "", false)),
                    gpsFix(t0, 59.3300, 18.0700, 20.0, 50.0, 10.0f));
            for (int i = 1; i <= 20; i++) {
                long pollMs = t0 + i * 500L;
                int gpsSec = (i + 1) / 2; // 1 Hz GPS held across pairs of 2 Hz OBD polls
                long fixMs = t0 + gpsSec * 1000L;
                double lat = 59.3480 + gpsSec * 0.00012; // ~13 m/s north
                rec239.record(pollMs, pollMs, "2026-12-29 10:00:01 +0000",
                        Collections.singletonList(new VehicleCheck.TelemetryItem("Vehicle speed", "50 km/h", "", false)),
                        gpsFix(fixMs, lat, 18.0700, 20.0, 50.0, 10.0f));
            }
            TripRecorder.TripSummary sum239 = rec239.buildSummary("Done", t0 + 10_000L, t0 + 10_000L, "end");
            assert sum239.gpsFixCount >= 8 : "#239 3-fix re-anchor deadlocked under 2Hz OBD, gpsFixCount=" + sum239.gpsFixCount;

            // #240: 3 samples at 60 km/h; sample 2 has OBD speed absent on new GPS fix F1 (16.7 m ahead)
            TripRecorder rec240 = new TripRecorder(t0, t0, "2026-12-29 10:00:00 +0000", "1.5.1");
            TripRecorder.GpsFix f0 = gpsFix(t0, 59.330000, 18.070000, 20.0, 60.0, 5.0f);
            TripRecorder.GpsFix f1 = gpsFix(t0 + 1000L, 59.330150, 18.070000, 20.0, 60.0, 5.0f); // ~16.68 m north
            rec240.record(t0, t0, "2026-12-29 10:00:00 +0000",
                    Collections.singletonList(new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "", false)), f0);
            rec240.record(t0 + 500L, t0 + 500L, "2026-12-29 10:00:00 +0000",
                    Collections.singletonList(new VehicleCheck.TelemetryItem("Vehicle speed", "60 km/h", "", false)), f0);
            rec240.record(t0 + 1000L, t0 + 1000L, "2026-12-29 10:00:01 +0000",
                    Collections.<VehicleCheck.TelemetryItem>emptyList(), f1);
            TripRecorder.TripSummary sum240 = rec240.buildSummary("Done", t0 + 1000L, t0 + 1000L, "end");
            assert sum240.durationMs == 1000L && sum240.movingTimeMs == 1000L
                    && sum240.movingTimeMs + sum240.idleTimeMs <= sum240.durationMs
                    && sum240.avgMovingSpeedKmh > 55.0 && sum240.avgMovingSpeedKmh < 65.0
                    : "#240 movingTimeMs double-counted: dur=" + sum240.durationMs
                    + " moving=" + sum240.movingTimeMs + " avg=" + sum240.avgMovingSpeedKmh;
        }

        // 37g (#241, #255). TripVaultArchive manifest budget near 64 MiB & corrupt manifest-listed trip rejection
        {
            File dir255Src = java.nio.file.Files.createTempDirectory("dc-v255-src").toFile();
            File dir255Dst = java.nio.file.Files.createTempDirectory("dc-v255-dst").toFile();
            try {
                for (int i = 0; i < 2; i++) {
                    long ts = t0 + i * 60_000L;
                    TripRecorder r = new TripRecorder(ts, ts, "2026-12-29 10:0" + i + ":00 +0000", "1.5.1");
                    r.record(ts, ts, "2026-12-29 10:0" + i + ":00 +0000",
                            Collections.singletonList(new VehicleCheck.TelemetryItem("Vehicle speed", "50 km/h", "", false)), null);
                    TripRecorder.TripSummary s = r.buildSummary("Done", ts + 1000L, ts + 1000L, "end");
                    TripRecorder.saveToDirectory(dir255Src, s);
                }
                File expZip = new File(dir255Src, "vault.zip");
                TripVaultArchive.ExportResult expRes = TripVaultArchive.exportZipToFile(dir255Src, expZip);
                assert expRes.exportedCount == 2 && !expRes.incomplete;

                // Rewrite zip replacing 2nd .dctrip with truncated #DCTRIP-3 missing #END
                ByteArrayOutputStream tampered = new ByteArrayOutputStream();
                int tripIdx = 0;
                try (java.util.zip.ZipInputStream zin = new java.util.zip.ZipInputStream(new FileInputStream(expZip));
                     java.util.zip.ZipOutputStream zout = new java.util.zip.ZipOutputStream(tampered)) {
                    java.util.zip.ZipEntry ze;
                    byte[] buf = new byte[4096];
                    while ((ze = zin.getNextEntry()) != null) {
                        zout.putNextEntry(new java.util.zip.ZipEntry(ze.getName()));
                        if (ze.getName().endsWith(TripRecorder.FILE_EXT) && (++tripIdx) == 2) {
                            zout.write("#DCTRIP-3\n#META\tstartedIso\t2026-12-29 10:01:00 +0000\n"
                                    .getBytes(StandardCharsets.UTF_8));
                        } else {
                            int n;
                            while ((n = zin.read(buf)) != -1) zout.write(buf, 0, n);
                        }
                        zout.closeEntry();
                    }
                }
                TripVaultArchive.ImportResult imp255 = TripVaultArchive.importZip(
                        new ByteArrayInputStream(tampered.toByteArray()), dir255Dst);
                assert imp255.importedCount == 1 && imp255.rejectedInvalid == 1
                        && !imp255.manifestVerified && imp255.incomplete
                        : "#255 corrupt manifest-listed trip must NOT report manifestVerified=true / incomplete=false: "
                        + imp255.summary;
            } finally {
                deleteRec(dir255Src);
                deleteRec(dir255Dst);
            }

            // #241: Self-exported archive near 64 MiB MAX_TOTAL_BYTES must reserve manifest.txt bytes so importZip never hits MAX_TOTAL_BYTES
            File dir241Src = java.nio.file.Files.createTempDirectory("dc-v241-src").toFile();
            File dir241Dst = java.nio.file.Files.createTempDirectory("dc-v241-dst").toFile();
            try {
                // Build 4 valid #DCTRIP-3 files each 16 MiB - 64 B -> 4 files = 64 MiB - 256 B (< 64 MiB, but + manifest > 64 MiB!)
                StringBuilder padChunk = new StringBuilder(65536);
                for (int i = 0; i < 65536; i++) padChunk.append('A');
                padChunk.append('\n');
                byte[] padLine = padChunk.toString().getBytes(StandardCharsets.UTF_8);
                for (int k = 0; k < 4; k++) {
                    long ts = t0 + (k + 10) * 60_000L;
                    TripRecorder r = new TripRecorder(ts, ts, "2026-12-29 10:" + (10 + k) + ":00 +0000", "1.5.1");
                    r.record(ts, ts, "2026-12-29 10:" + (10 + k) + ":00 +0000",
                            Collections.singletonList(new VehicleCheck.TelemetryItem("Vehicle speed", "50 km/h", "", false)), null);
                    File saved = TripRecorder.saveToDirectory(dir241Src, r.buildSummary("Done", ts + 1000L, ts + 1000L, "end"));
                    String text = new String(java.nio.file.Files.readAllBytes(saved.toPath()), StandardCharsets.UTF_8);
                    int chIdx = text.indexOf("\n#CHANNELS\n");
                    assert chIdx > 0 : "#241 expected #CHANNELS marker";
                    byte[] head = text.substring(0, chIdx + 1).getBytes(StandardCharsets.UTF_8);
                    byte[] tail = text.substring(chIdx + 1).getBytes(StandardCharsets.UTF_8);
                    long targetSize = (16L * 1024L * 1024L) - 64L;
                    long needPad = targetSize - head.length - tail.length;
                    try (FileOutputStream fos = new FileOutputStream(saved)) {
                        fos.write(head);
                        long rem = needPad;
                        while (rem >= padLine.length) {
                            fos.write(padLine);
                            rem -= padLine.length;
                        }
                        if (rem > 1) {
                            byte[] small = new byte[(int) rem];
                            Arrays.fill(small, (byte) 'A');
                            small[small.length - 1] = '\n';
                            fos.write(small);
                        }
                        fos.write(tail);
                    }
                }
                File zip241 = new File(dir241Src, "near64m.zip");
                TripVaultArchive.ExportResult exp241 = TripVaultArchive.exportZipToFile(dir241Src, zip241);
                // Because 4 files + manifest.txt would exceed 64 MiB, #241 must cap at 3 files + manifest.txt
                assert exp241.exportedCount == 3 : "#241 expected 3 exported to preserve manifest budget, got " + exp241.exportedCount;
                TripVaultArchive.ImportResult imp241 = TripVaultArchive.importZip(new FileInputStream(zip241), dir241Dst);
                assert imp241.importedCount == 3
                        && !imp241.summary.contains("archive exceeded import limits")
                        : "#241 self-exported archive near 64 MiB must not hit import limit on manifest.txt: " + imp241.summary;
            } finally {
                deleteRec(dir241Src);
                deleteRec(dir241Dst);
            }
        }

        // 37h (#250, #257, #258). TripReport.writeBundleZip atomic preservation + HTML lat2y clamp & OSM tile retry
        {
            File dir250 = java.nio.file.Files.createTempDirectory("dc-v250").toFile();
            try {
                File dest = new File(dir250, "existing.zip");
                try (FileOutputStream fos = new FileOutputStream(dest)) {
                    fos.write("KEEP-EXISTING-ARCHIVE".getBytes(StandardCharsets.UTF_8));
                }
                boolean threw250 = false;
                try {
                    TripReport.writeBundleZip(null, null, dest);
                } catch (IOException expected) {
                    threw250 = true;
                }
                assert threw250 && dest.isFile() && dest.length() == "KEEP-EXISTING-ARCHIVE".length()
                        : "#250 failed writeBundleZip must preserve existing destFile";
            } finally {
                deleteRec(dir250);
            }

            TripRecorder rHtml = new TripRecorder(t0, t0, "2026-12-29 10:00:00 +0000", "1.5.1");
            rHtml.record(t0, t0, "2026-12-29 10:00:00 +0000", Collections.<VehicleCheck.TelemetryItem>emptyList(),
                    gpsFix(t0, 90.0, 18.0, 0.0, 0.0, 5.0f));
            rHtml.record(t0 + 1000L, t0 + 1000L, "2026-12-29 10:00:01 +0000", Collections.<VehicleCheck.TelemetryItem>emptyList(),
                    gpsFix(t0 + 1000L, -90.0, 18.0, 0.0, 0.0, 5.0f));
            String html257 = new String(
                    TripReport.htmlBytes(rHtml.buildSummary("Done", t0 + 1000L, t0 + 1000L, "end")),
                    StandardCharsets.UTF_8);
            assert html257.contains("Math.max(-85.05112878,Math.min(85.05112878,lat))")
                    : "#258 lat2y must clamp latitude to Web Mercator bounds";
            assert html257.contains("if(e && e.failed)tileCache.delete(k)") && html257.contains("tileFailed=0")
                    : "#257 tileBtn.onclick must clear failed tileCache entries and reset tileFailed on Off->On";
        }

        // 37i (#242, #243, #252, #253, #254, #260). TileCacheCore concurrency, opt-out, RFC 9111 Expires, multi-CC, no-store 304
        {
            long now = 1_700_000_000_000L;
            long fb = TileCacheCore.DEFAULT_FALLBACK_TTL_MS;
            assert TileCacheCore.computeExpiresAtMs(now, null, "0", fb) <= now : "#252 Expires: 0 must be expired";
            assert TileCacheCore.computeExpiresAtMs(now, null, "-1", fb) <= now : "#252 Expires: -1 must be expired";
            assert TileCacheCore.computeExpiresAtMs(now, null, "not-a-date", fb) <= now : "#252 malformed Expires must be expired";
            assert TileCacheCore.computeExpiresAtMs(now, null, "Wed, 31 Dec 1969 23:59:59 GMT", fb) <= now
                    : "#252 pre-1970 Expires must be expired";
            assert TileCacheCore.computeExpiresAtMs(now, null, "", fb) == now + fb : "#252 empty Expires uses fallback";

            Map<String, List<String>> hdrs = new LinkedHashMap<>();
            hdrs.put("Cache-Control", Collections.singletonList("no-store"));
            hdrs.put("cache-control", Collections.singletonList("max-age=3600"));
            String joinedCc = TileCacheCore.joinHeaderValues(hdrs, "Cache-Control");
            assert TileCacheCore.hasNoStoreDirective(joinedCc)
                    && TileCacheCore.computeExpiresAtMs(now, joinedCc, null, fb) == now
                    : "#253 multi-line Cache-Control must preserve earlier no-store: " + joinedCc;

            File cacheDir = java.nio.file.Files.createTempDirectory("dc-v242-tile").toFile();
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
            try {
                final byte[] pngBytes = new byte[64];
                System.arraycopy(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}, 0, pngBytes, 0, 8);

                // #243: Opting out mid-fetch must return null and write nothing to disk
                final TileCacheCore[] ref243 = {null};
                TileCacheCore core243 = new TileCacheCore(
                        (z, x, y, etag, ims, ct, rt) -> {
                            ref243[0].setRoadMapEnabled(false);
                            return new TileCacheCore.FetchResponse(200, pngBytes, "max-age=3600", "", "\"v1\"", "");
                        },
                        new TileCacheCore.Clock() {
                            @Override public long nowMs() { return now; }
                            @Override public long monoMs() { return 1000L; }
                        }, pool, 50, 1024L * 1024L, fb, 30_000L);
                ref243[0] = core243;
                core243.setRoadMapEnabled(true);
                TileCacheCore.TileData td243 = core243.fetchTileSync(cacheDir, 10, 1, 1, true, 5000L);
                File tileDir = new File(cacheDir, TileCacheCore.TILE_DIR_NAME);
                assert td243 == null && !new File(tileDir, "10_1_1.png").exists() && !new File(tileDir, "10_1_1.meta").exists()
                        : "#243 mid-fetch opt-out must return null and write nothing to disk";

                // #260: HTTP 304 with Cache-Control: no-store must delete existing .png and .meta
                final long[] fakeNow = {now};
                final int[] calls260 = {0};
                TileCacheCore core260 = new TileCacheCore(
                        (z, x, y, etag, ims, ct, rt) -> {
                            calls260[0]++;
                            if (calls260[0] == 1) {
                                return new TileCacheCore.FetchResponse(200, pngBytes, "max-age=10", "", "\"e1\"", "");
                            }
                            return new TileCacheCore.FetchResponse(304, null, "no-store", "", "\"e1\"", "");
                        },
                        new TileCacheCore.Clock() {
                            @Override public long nowMs() { return fakeNow[0]; }
                            @Override public long monoMs() { return fakeNow[0] - now; }
                        }, pool, 50, 1024L * 1024L, fb, 30_000L);
                core260.setRoadMapEnabled(true);
                assert core260.fetchTileSync(cacheDir, 10, 2, 2, true, 0L) != null;
                assert new File(tileDir, "10_2_2.png").isFile() && new File(tileDir, "10_2_2.meta").isFile();
                fakeNow[0] += 20_000L; // expire first tile
                assert core260.fetchTileSync(cacheDir, 10, 2, 2, true, 0L) != null;
                assert !new File(tileDir, "10_2_2.png").exists() && !new File(tileDir, "10_2_2.meta").exists()
                        : "#260 HTTP 304 no-store must evict existing disk .png and .meta";

                // #242 + #254: Concurrent first-run writes + pruning leave zero orphaned .meta files
                File freshCache = java.nio.file.Files.createTempDirectory("dc-v242-conc").toFile();
                try {
                    TileCacheCore coreConc = new TileCacheCore(
                            (z, x, y, etag, ims, ct, rt) ->
                                    new TileCacheCore.FetchResponse(200, pngBytes, "max-age=3600", "", "\"c" + x + "\"", ""),
                            new TileCacheCore.Clock() {
                                @Override public long nowMs() { return now; }
                                @Override public long monoMs() { return System.nanoTime() / 1_000_000L; }
                            }, pool, 4, 1024L * 1024L, fb, 30_000L);
                    coreConc.setRoadMapEnabled(true);
                    List<java.util.concurrent.Future<TileCacheCore.TileData>> futs = new ArrayList<>();
                    for (int i = 0; i < 16; i++) {
                        final int tx = i;
                        futs.add(pool.submit(() -> coreConc.fetchTileSync(freshCache, 10, tx, 1, true, 0L)));
                    }
                    for (java.util.concurrent.Future<TileCacheCore.TileData> f : futs) {
                        assert f.get() != null : "#242/#254 concurrent tile fetch must succeed";
                    }
                    File concDir = new File(freshCache, TileCacheCore.TILE_DIR_NAME);
                    coreConc.pruneDiskCacheIfNeeded(concDir);
                    File[] rem = concDir.listFiles();
                    int pngCnt = 0, metaCnt = 0;
                    if (rem != null) {
                        for (File rf : rem) {
                            if (rf.getName().endsWith(".png")) pngCnt++;
                            if (rf.getName().endsWith(".meta")) {
                                metaCnt++;
                                String k = rf.getName().substring(0, rf.getName().length() - 5);
                                assert new File(concDir, k + ".png").isFile()
                                        : "#242 orphaned .meta found after concurrent writes/prunes: " + rf.getName();
                            }
                        }
                    }
                    assert pngCnt > 0 && pngCnt <= 4 && metaCnt == pngCnt
                            : "#242/#254 expected <=4 paired tiles, got png=" + pngCnt + " meta=" + metaCnt;
                } finally {
                    deleteRec(freshCache);
                }
            } finally {
                pool.shutdownNow();
                deleteRec(cacheDir);
            }
        }

        // 37j (#244, #245, #249, #259). RetainedDiagnostics unique ZIP naming, active streaming protection, retained HTML/Bundle exports & cancellation
        {
            File dir244 = java.nio.file.Files.createTempDirectory("dc-v244").toFile();
            try {
                File z1 = RetainedDiagnostics.createPendingZipFile(dir244);
                File z2 = RetainedDiagnostics.createPendingZipFile(dir244);
                File b1 = RetainedDiagnostics.createPendingTripBundleZipFile(dir244);
                File b2 = RetainedDiagnostics.createPendingTripBundleZipFile(dir244);
                assert !z1.getName().equals(z2.getName()) && !b1.getName().equals(b2.getName())
                        : "#244 process-scoped staged ZIP filenames must never collide";

                // #245: Active streaming ZIP is preserved across cleanupStalePendingZips(dir, null, null)
                try (FileOutputStream fos = new FileOutputStream(b1)) {
                    fos.write("STREAMING-ZIP".getBytes(StandardCharsets.UTF_8));
                }
                try (FileOutputStream fos = new FileOutputStream(b2)) {
                    fos.write("STALE-ZIP".getBytes(StandardCharsets.UTF_8));
                }
                RetainedDiagnostics.retainActiveStreamingZip(b1);
                try {
                    RetainedDiagnostics.cleanupStalePendingZips(dir244, null, null);
                    assert b1.isFile() && !b2.exists()
                            : "#245 active streaming ZIP must survive cleanup while stale ZIP is deleted";
                } finally {
                    RetainedDiagnostics.releaseActiveStreamingZip(b1);
                }
                RetainedDiagnostics.cleanupStalePendingZips(dir244, null, null);
                assert !b1.exists() : "#245 released ZIP must be cleaned up";

                // #249 + #259: Retained async HTML & Bundle ZIP exports cancel superseded PendingPdfExport and vice versa
                RetainedDiagnostics rd = new RetainedDiagnostics();
                long pdfId = rd.beginPendingPdfExport("T1", "trip.pdf");
                long htmlId = rd.beginPendingTripExport(RetainedDiagnostics.AsyncExportKind.HTML, "T1", "trip.html", null);
                assert !rd.completePendingPdfExport(pdfId, new byte[]{1, 2, 3})
                        : "#259 starting HTML export must cancel superseded PendingPdfExport";
                assert rd.completePendingTripHtml(htmlId, "<html>ok</html>".getBytes(StandardCharsets.UTF_8), "Ready");
                RetainedDiagnostics.PendingTripExport readyHtml = rd.consumeReadyPendingTripExport();
                assert readyHtml != null && readyHtml.kind == RetainedDiagnostics.AsyncExportKind.HTML
                        && "trip.html".equals(readyHtml.fileName) && rd.consumeReadyPendingTripExport() == null
                        : "#249 retained HTML export must be consumed once on resume";

                File stagedBundle = RetainedDiagnostics.createPendingTripBundleZipFile(dir244);
                try (FileOutputStream fos = new FileOutputStream(stagedBundle)) {
                    fos.write("BUNDLE-BYTES".getBytes(StandardCharsets.UTF_8));
                }
                long bunId = rd.beginPendingTripExport(
                        RetainedDiagnostics.AsyncExportKind.BUNDLE_ZIP, "T1", "trip.zip", stagedBundle);
                assert rd.completePendingTripBundle(bunId, stagedBundle, "Ready (5 files)");
                rd.cancelAllPendingTripExports();
                assert rd.consumeReadyPendingTripExport() == null && !stagedBundle.exists()
                        : "#249/#259 cancelAllPendingTripExports must clear ready bundle and delete staged file";
            } finally {
                deleteRec(dir244);
            }
        }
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
