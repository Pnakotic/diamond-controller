package app.asx.adaptercheck;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import static app.asx.adaptercheck.VehicleCheck.Mode;

public final class VehicleTest {
    private static final String ID = "5A8704820013FF17013A020338363337413634342020";
    private static final String SW = "5A9C0104820013FF3A020338363337413634342D42";
    private static final String DATA = "000102030405060708090A0B0C0D0E0F101112131415161718";
    private static final String INIT = "ELM327 v1.5>OBDII>AUTO>12.4V>OK>OK>OK>OK>OK>6>7E806410000180000>";
    private static final String PARK = INIT + "7E804410C0000>7E803410D00>";
    private static final String SETUP = PARK + "OK>OK>OK>OK>OK>OK>";
    private String report = "", commands = "", summary;

    private VehicleTest(Mode mode, String input) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        VehicleCheck check = new VehicleCheck(new ByteArrayInputStream(input.getBytes(StandardCharsets.US_ASCII)),
                out, text -> report = text, () -> false);
        summary = check.run(mode);
        commands = new String(out.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static String frames(String payload) {
        StringBuilder s = new StringBuilder(String.format(Locale.ROOT, "5041%03X", payload.length() / 2));
        s.append(payload, 0, 12);
        int sequence = 1;
        for (int i = 12; i < payload.length(); i += 14) {
            s.append("\r5042").append(sequence++).append(payload, i, Math.min(i + 14, payload.length()));
        }
        return s.toString();
    }

    public static void main(String[] args) throws Exception {
        String ack = frames(ID) + ">" + frames(SW) + ">";
        String custom = frames("61B2" + DATA) + ">";
        VehicleTest ok = new VehicleTest(Mode.CUSTOM, SETUP + ack + custom + custom + "OK>");
        assert ok.summary.equals("Two matching reads. No changes made.") : ok.summary;
        assert ok.report.contains(DATA) && ok.report.contains("Mirror setting · undecoded");
        assert ok.commands.equals("ATI\rAT@1\rATDP\rATRV\rATD\rATM0\rATTP6\rATCAF1\rATH1\rATDPN\r"
            + "0100\r010C\r010D\rATSH620\rATCRA504\rATCFC1\rATFCSH620\rATFCSD30000A\rATFCSM1\r"
            + "1A87\r1A9C\r21B2\r21B2\rATD\r") : ok.commands;
        assert CustomComparison.supported(ok.report) : ok.report;
        String old = ok.report.replace("\n21B2  504 · 61B2 · 25", "21B2  504 · 61B2 · 25");
        assert CustomComparison.compare(old, ok.report).contains("All 25 bytes match.");
        String edited = ok.report.replace(DATA, "81" + DATA.substring(2));
        assert CustomComparison.compare(ok.report, edited).contains("Byte 1 · 00 → 81");
        assert !CustomComparison.supported(ok.report + "\n" + ok.report);
        assert !CustomComparison.supported(ok.report.replace("version · 19", "version · 20"));

        for (String bad : new String[]{PARK.replace("0C0000", "0C0001"), PARK.replace("0D00>", "0D01>"),
                PARK.replace("7E8", "7E9"), PARK.replace("00180000", "00100000"),
                PARK.replace("7E803410D00", "NO DATA"), PARK.replace("6>7E8", "A6>7E8")}) {
            VehicleTest rejected = new VehicleTest(Mode.CUSTOM, bad + "OK>");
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
        System.out.println("Read-only vehicle checks passed");
    }
}
