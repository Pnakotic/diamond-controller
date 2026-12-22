package app.asx.adaptercheck;

import java.io.*;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Shared by Bluetooth SPP and the offline serial simulator. Never repeat a bare CR. */
final class Probe {
    interface Display { void update(String text); }
    private static final String[] QUERIES = {"ATI", "AT@1", "ATDP", "ATRV"};
    private static final String[] FIELDS = {"Identity", "Description", "Protocol setting", "Supply voltage"};
    private static final Pattern ID = Pattern.compile(
        "^(ELM32[0-9]|STN[0-9]+|OBDLINK)(\\b|V[0-9]).*", Pattern.CASE_INSENSITIVE);

    enum Outcome {
        COMPLETE("Adapter replied", "All four queries returned usable replies. The ID is self-reported. ETACS access remains untested."),
        LIMITED("Limited replies", "Review the flagged queries. A missing optional field alone does not establish incompatibility."),
        UNKNOWN("Unrecognised identity", "Confirm the paired device and check whether it supports the ELM serial interface."),
        LOW("Low voltage reading", "Below the 12.0 V screening threshold. Verify independently with a meter before further testing. This reading alone cannot diagnose the battery."),
        HIGH("High voltage reading", "Above the 15.0 V screening threshold. Verify the supply and adapter accuracy before further testing."),
        TIMEOUT("Timed out", "No complete prompt arrived. Check power and close other OBD apps before retrying."),
        DISCONNECTED("Connection lost", "Check adapter power and Bluetooth range. Reconnect before retrying."),
        INVALID("Invalid serial reply", "Unexpected bytes or an oversized reply. Check the selected device and serial compatibility.");
        final String title, advice;
        Outcome(String title, String advice) {this.title=title; this.advice=advice;}
    }

    static final class Reading {
        final String command, field, value, note;
        Reading(int index, String value, String note) {
            command=QUERIES[index]; field=FIELDS[index]; this.value=value; this.note=note;
        }
    }

    static final class Result {
        final List<Reading> readings = new ArrayList<>();
        Outcome outcome;
        String stoppedAt = "";

        String summary() {
            return outcome.title + (stoppedAt.isEmpty() ? "" : " at " + stoppedAt) + ". " + outcome.advice;
        }

        String report() {
            StringBuilder text = new StringBuilder();
            for (Reading r : readings) {
                if (text.length() > 0) text.append("\n\n");
                text.append(r.field).append("  ·  ").append(r.command).append("\n").append(r.value);
                if (!r.note.isEmpty()) text.append("\n").append(r.note);
            }
            return text.toString();
        }
    }

    static Result run(InputStream in, OutputStream out, Display display) {
        Result result = new Result();
        boolean known = false, limited = false;
        Outcome voltageWarning = null;
        for (int i=0; i<QUERIES.length; i++) {
            String cmd=QUERIES[i];
            String reply;
            try {
                out.write((cmd+"\r").getBytes(StandardCharsets.US_ASCII));
                out.flush();
                reply=readReply(in,cmd);
            } catch (IOException ex) {
                result.stoppedAt=cmd;
                result.outcome = ex instanceof SocketTimeoutException ? Outcome.TIMEOUT :
                    ex instanceof InvalidFrame ? Outcome.INVALID : Outcome.DISCONNECTED;
                return result;
            }
            String note="";
            String upper=reply.toUpperCase(Locale.ROOT);
            if (reply.isEmpty()) {reply="(empty reply)"; note="No value";}
            else if (upper.equals("?")) note="Unsupported query";
            else if (upper.matches("NO DATA|UNABLE TO CONNECT|STOPPED|BUS BUSY|.*ERROR.*"))
                note="Adapter error";
            else if (i==0) {
                known=ID.matcher(reply).matches();
                if (!known) note="Unknown identity";
            } else if (i==3) {
                if (upper.matches("[0-9]{1,2}(\\.[0-9]{1,3})? ?V")) {
                    double volts=Double.parseDouble(upper.substring(0,upper.length()-1).trim());
                    if (volts<12) voltageWarning=Outcome.LOW;
                    if (volts>15) voltageWarning=Outcome.HIGH;
                    if (voltageWarning!=null) note=voltageWarning.title;
                } else note="Invalid voltage format";
            }
            limited |= !note.isEmpty();
            result.readings.add(new Reading(i,reply,note));
            display.update(result.report());
        }
        result.outcome=voltageWarning!=null ? voltageWarning :
            !known ? Outcome.UNKNOWN : limited ? Outcome.LIMITED : Outcome.COMPLETE;
        return result;
    }

    private static final class InvalidFrame extends IOException {}
    private static String readReply(InputStream in, String cmd) throws IOException {
        StringBuilder buf = new StringBuilder();
        for (int i=0; i<512; i++) {
            int b=in.read();
            if (b<0) throw new EOFException();
            if (b=='>') {
                String text=buf.toString().trim().replaceAll("\\s+", " ");
                if (text.regionMatches(true,0,cmd,0,cmd.length()))
                    text=text.substring(cmd.length()).trim();
                return text;
            }
            if (b==13 || b==10 || b==9) buf.append(' ');
            else if (b>=32 && b<=126) buf.append((char)b);
            else throw new InvalidFrame();
        }
        throw new InvalidFrame();
    }
}
