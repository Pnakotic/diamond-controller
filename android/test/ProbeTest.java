package app.asx.adaptercheck;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class ProbeTest {
    static boolean simulate(String replies, String expected, StringBuilder report) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            return Probe.run(new ByteArrayInputStream(replies.getBytes(StandardCharsets.US_ASCII)), out,
                text -> {report.setLength(0); report.append(text);});
        } finally {
            if (!expected.equals(out.toString("US-ASCII"))) throw new AssertionError(out.toString());
        }
    }
    public static void main(String[] args) throws IOException {
        String all = "ATI\rAT@1\rATDP\rATRV\r";
        StringBuilder report = new StringBuilder();
        assert simulate("ATI\r\rELM327 v1.5\r\n>AT@1\rOBDII\r>AUTO\r>12.4V\r>", all, report);
        assert report.toString().contains("\nELM327 v1.5") && report.toString().endsWith("12.4V");
        assert !simulate("?>?>?>?>", all, report);
        assert simulate("STN1170 v4.0>?>AUTO, ISO 15765-4>12.8V>", all, report);
        char[] longLine = new char[512];
        Arrays.fill(longLine, 'A');
        for (String invalid : new String[]{"ELM327", "\u0001>", new String(longLine)+">"}) {
            try {simulate(invalid, "ATI\r", report); throw new AssertionError();}
            catch (IOException expected) { }
        }
        try {simulate("ELM327>partial", "ATI\rAT@1\r", report); throw new AssertionError();}
        catch (EOFException expected) {assert report.toString().endsWith("ELM327");}
        System.out.println("Probe tests passed");
    }
}
