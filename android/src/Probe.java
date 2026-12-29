package app.asx.adaptercheck;

import java.io.*;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Never repeat a bare CR. */
final class Probe {
    interface Display { void update(String text); }
    private static final String[] QUERIES = {"ATI", "AT@1", "ATDP", "ATRV"};
    private static final String[] FIELDS = {"Identity", "Description", "Protocol setting", "Supply voltage"};
    private static final Pattern ID = Pattern.compile(
        "^(ELM32[0-9]|STN[0-9]+|OBDLINK)(\\b|V[0-9]).*", Pattern.CASE_INSENSITIVE);

    enum Outcome {
        COMPLETE("Adapter replied", "All four queries returned usable replies."),
        LIMITED("Limited replies", "Review the flagged queries. A missing optional field alone does not establish incompatibility."),
        UNKNOWN("Unrecognised identity", "Confirm the paired device and check whether it supports the ELM serial interface."),
        LOW("Low voltage reading", "Below the 12.0 V screening threshold. Verify independently with a meter before further testing. This reading alone cannot diagnose the battery."),
        HIGH("High voltage reading", "Above the 15.0 V screening threshold. Verify the supply and adapter accuracy before further testing."),
        TIMEOUT("Timed out", "No complete prompt arrived. Check power and close other OBD apps before retrying."),
        DISCONNECTED("Connection lost", "Check adapter power and Bluetooth range. Reconnect before retrying."),
        ORDER("Replies out of sequence", "Wait for the Bluetooth link to settle and retry. The mismatched reply was discarded."),
        INVALID("Invalid serial reply", "Unexpected bytes or an oversized reply. Check the selected device and serial compatibility.");
        final String title, advice;
        Outcome(String title, String advice) {this.title=title; this.advice=advice;}
    }

    static final class Reading {
        final String command, field, value, note;
        Reading(int index, String value, String note) {
            command=QUERIES[index]; field=FIELDS[index]; this.value=ADDRESS.matcher(value).replaceAll("[address]"); this.note=note;
        }
    }

    static boolean isRecognisedId(String value) {
        return value != null && ID.matcher(value.trim()).matches();
    }

    static final class Result {
        final List<Reading> readings = new ArrayList<>();
        Outcome outcome;
        String stoppedAt = "";

        boolean recognised() {
            return !readings.isEmpty() && readings.get(0).note.isEmpty()
                    && isRecognisedId(readings.get(0).value);
        }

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
        return run(in, out, display, () -> false);
    }

    interface Cancellation { boolean cancelled(); }

    static Result run(InputStream in, OutputStream out, Display display, Cancellation cancel) {
        Result result = new Result();
        boolean known = false, limited = false;
        Outcome voltageWarning = null;
        for (int i=0; i<QUERIES.length; i++) {
            String cmd=QUERIES[i];
            String reply;
            try {
                if (cancel.cancelled()) throw new InterruptedIOException();
                out.write((cmd+"\r").getBytes(StandardCharsets.US_ASCII));
                out.flush();
                reply=readReply(in,cmd);
            } catch (IOException ex) {
                result.stoppedAt=cmd;
                result.outcome = ex instanceof SocketTimeoutException ? Outcome.TIMEOUT :
                    ex instanceof OutOfSequence ? Outcome.ORDER :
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
                if (VOLTS.matcher(upper).matches()) {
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
    private static final class OutOfSequence extends IOException {}
    private static final Pattern ADDRESS = Pattern.compile("(?i)(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}");
    private static final Pattern STARTUP = Pattern.compile(
            "(?i)(?:[+]?(?:CONNECTING|CONNECTED|NNECTED)\\b|<<)");
    static final Pattern VOLTS = Pattern.compile("[0-9]{1,2}(\\.[0-9]{1,3})? ?V", Pattern.CASE_INSENSITIVE);

    static void settle(InputStream in) throws IOException, InterruptedException {
        Thread.sleep(1100);
        byte[] chunk = new byte[256];
        int total = 0;
        for (int attempt = 0; attempt < 6; attempt++) {
            int ready;
            while ((ready = in.available()) > 0) {
                int n = in.read(chunk, 0, Math.min(ready, chunk.length));
                if (n <= 0) throw new EOFException();
                total += n;
                if (total > 2048) throw new IOException("Excessive startup traffic");
            }
            Thread.sleep(150);
            if (in.available() == 0) return;
        }
        throw new IOException("Serial input did not settle");
    }

    static int replyCharLimit(String cmd) {
        if (cmd == null) return 512;
        String upper = cmd.trim().toUpperCase(Locale.ROOT);
        if (upper.equals("03") || upper.equals("07") || upper.equals("0A")
                || upper.startsWith("09")
                || upper.startsWith("18") || upper.startsWith("19")
                || upper.startsWith("1A") || upper.startsWith("21")
                || upper.startsWith("22")) {
            return 16384;
        }
        return 512;
    }

    static String readReply(InputStream in, String cmd) throws IOException {
        boolean diagnostic = !cmd.startsWith("AT");
        boolean startup = false;
        int limit = replyCharLimit(cmd);
        StringBuilder buf = new StringBuilder();
        for (int i = 0; i < limit; i++) {
            int b = in.read();
            if (b < 0) throw new EOFException();
            if (b != '>') {
                if (b != 13 && b != 10 && b != 9 && (b < 32 || b > 126)) throw new InvalidFrame();
                buf.append((char)b);
                continue;
            }
            String raw = buf.toString().trim();
            buf.setLength(0);
            String text = raw.replaceAll("\\s+", " ");
            if (STARTUP.matcher(text).find()) {
                if (diagnostic) throw new OutOfSequence();
                startup = true;
                int echo = text.toUpperCase(Locale.ROOT).lastIndexOf(cmd + " ");
                if (echo < 0) continue;
                text = text.substring(echo);
                if (STARTUP.matcher(text).find()) throw new OutOfSequence();
            }
            if ((startup || cmd.equals("ATI")) && text.isEmpty()) continue;
            if (startup && text.equals("?")) continue;
            if (diagnostic) return raw;
            String upper = text.toUpperCase(Locale.ROOT);
            for (String other : QUERIES) {
                if (!other.equals(cmd) && (upper.equals(other) || upper.startsWith(other + " ")))
                    throw new OutOfSequence();
            }
            if (upper.startsWith(cmd)) text = text.substring(cmd.length()).trim();
            if ((!cmd.equals("ATRV") && VOLTS.matcher(text.toUpperCase(Locale.ROOT)).matches())
                    || (cmd.equals("ATDP") && ID.matcher(text).matches())) throw new OutOfSequence();
            return text;
        }
        throw new InvalidFrame();
    }
}
