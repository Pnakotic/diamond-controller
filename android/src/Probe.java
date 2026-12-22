package app.asx.adaptercheck;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Adapter-only queries. No bare carriage returns (ELM can repeat the last command). */
final class Probe {
    interface Display { void update(String text); }
    private static final String[] QUERIES = {"ATI", "AT@1", "ATDP", "ATRV"};
    private static final String[] FIELDS = {"Identity", "Description", "Protocol setting", "Supply voltage"};

    static boolean run(InputStream in, OutputStream out, Display display) throws IOException {
        boolean identity = false;
        StringBuilder report = new StringBuilder();
        for (int i = 0; i < QUERIES.length; i++) {
            String cmd = QUERIES[i];
            out.write((cmd + "\r").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            String reply = readReply(in, cmd);
            if (i == 0) identity = reply.toUpperCase(Locale.ROOT).matches(".*(ELM32[0-9]|STN[0-9]+|OBDLINK).*");
            if (i > 0) report.append("\n\n");
            report.append(FIELDS[i]).append("  ·  ").append(cmd).append("\n").append(reply);
            display.update(report.toString());
        }
        return identity;
    }

    private static String readReply(InputStream in, String cmd) throws IOException {
        StringBuilder buf = new StringBuilder();
        for (int i = 0; i < 512; i++) {
            int b = in.read();
            if (b < 0) throw new EOFException("Disconnected");
            if (b == '>') {
                String result = buf.toString().trim().replaceAll("\\s+", " ");
                if (result.regionMatches(true, 0, cmd, 0, cmd.length())) {
                    result = result.substring(cmd.length()).trim();
                }
                return result.isEmpty() ? "(empty reply)" : result;
            }
            if (b == 13 || b == 10 || b == 9) buf.append(' ');
            else if (b >= 32 && b <= 126) buf.append((char)b);
            else throw new IOException("Unexpected serial data");
        }
        throw new IOException("No prompt");
    }
}
