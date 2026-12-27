package app.asx.adaptercheck;

import java.io.IOException;

final class Etacs {
    interface Exchange { String query(String command) throws IOException; }
    private static final String ASX_ID = "5A8704820013FF17013A020338363337413634342020";
    private static final String ASX_SOFTWARE = "5A9C0104820013FF3A020338363337413634342D42";
    private static final String[] SETUP = {
        "ATSH620", "ATCRA504", "ATCFC1", "ATFCSH620", "ATFCSD30000A", "ATFCSM1"
    };
    private final Exchange link;
    private final Probe.Display display;
    private final StringBuilder log = new StringBuilder();
    private String result = "Identification pending", mirror = "unread";

    Etacs(Exchange link, Probe.Display display) {
        this.link = link;
        this.display = display;
    }

    private void show() {
        display.update("Experimental · 620 → 504\n" + result + "\nMirror setting · " + mirror
                + "\n\nDiagnostic log\n" + log);
    }

    private String send(String command) throws IOException {
        log.append(command);
        show();
        String reply = link.query(command);
        log.append("  ");
        return reply;
    }

    private String read(String command) throws IOException {
        String raw = send(command);
        try {
            String reply = IsoTp.assemble(raw, "504", command);
            if (reply == null) log.append("No reply from 504\n");
            else if (reply.matches("7F" + command.substring(0, 2) + ".."))
                log.append("Negative reply · ").append(reply).append('\n');
            else if (command.equals("21B2") && reply.startsWith("61B2")
                    && reply.length() > 4 && reply.length() <= 132) return reply.substring(4);
            else if (command.startsWith("1A") && reply.startsWith("5A" + command.substring(2))
                    && reply.length() <= 44) return reply;
            else log.append("Unexpected service or length\n");
        } catch (IllegalArgumentException ex) {
            log.append(raw.matches("\\?|CAN ERROR|UNABLE TO CONNECT") ? raw : "Invalid or incomplete CAN frames")
               .append('\n');
        }
        return null;
    }

    private static String part(String reply) {
        StringBuilder text = new StringBuilder();
        for (int i = reply.length() - 20; i < reply.length(); i += 2)
            text.append((char)Integer.parseInt(reply.substring(i, i + 2), 16));
        return text.toString().trim();
    }

    String run(boolean custom) throws IOException {
        for (String cmd : SETUP) {
            if (!"OK".equals(send(cmd))) {
                log.append("Setup rejected");
                result = "Identification skipped";
                show();
                return "Adapter setup failed at " + cmd + ". No module request sent.";
            }
            log.append("OK\n");
        }
        String id = read("1A87");
        if (id == null || !id.matches("5A8704(82|9D)....FF.{10}38363337[0-9A-F]{8}2020")
                || !part(id).matches("8637[A-Z][0-9]{3}")) {
            if (id != null) log.append("Unrecognised record · ").append(id.length() / 2).append(" bytes");
            result = "ETACS identity unconfirmed";
            show();
            return "Identification inconclusive. No changes made.";
        }
        log.append("504 · ").append(id).append('\n');
        result = "ETACS candidate · " + part(id) + "\nDiagnostic version · "
                + Integer.parseInt(id.substring(8, 12), 16);
        String sw = read("1A9C");
        if (sw != null && sw.length() == 42 && sw.startsWith("5A9C01" + id.substring(4, 14))
                && part(sw).matches("8637[A-Z][0-9]{3}-[A-Z0-9]")) {
            log.append("504 · ").append(sw).append('\n');
            result += "\nSoftware part · " + part(sw);
        } else {
            if (sw != null) log.append("Unrecognised software record");
            result += "\nSoftware part · unavailable";
        }
        if (!custom) {
            show();
            return "Candidate module replied. No changes made.";
        }
        if (!ASX_ID.equals(id) || !ASX_SOFTWARE.equals(sw)) {
            result += "\nCustom read skipped · expected both 0.7.0 identification records.";
            show();
            return "Profile mismatch or incomplete ID. No custom data requested.";
        }
        return captureCustom();
    }

    private String captureCustom() throws IOException {
        result = result.replace("ETACS candidate", "ETACS profile matched");
        String a = read("21B2");
        if (a != null) {
            log.append("504 · 61B2 · ").append(a.length() / 2).append(" bytes\n");
            String b = read("21B2");
            if (a.equals(b)) {
                log.append("504 · 61B2 · matched");
                mirror = "undecoded";
                result += "\n\nCustom data · " + a.length() / 2 + " bytes\n" + a;
                show();
                return "Two matching reads. No changes made.";
            }
            if (b != null) log.append("Replies differ");
        }
        result += "\nCustom data unavailable";
        show();
        return "No matching pair of custom replies. No changes made.";
    }
}
