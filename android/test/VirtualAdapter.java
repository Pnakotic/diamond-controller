package app.asx.adaptercheck;

import java.io.*;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/**
 * Command-driven simulation of the serial endpoint behind a Classic Bluetooth socket.
 * No radios, pairing, OS permissions, vehicle bus or diagnostic sessions are involved.
 */
final class VirtualAdapter {
    enum Scenario {
        NORMAL("Normal replies"), LOW("Low supply voltage"), HIGH("High supply voltage"),
        PARTIAL("Unsupported description"), UNKNOWN("Unknown adapter"),
        BAD_VOLTAGE("Malformed voltage"), TIMEOUT("Missing prompt"),
        DROP("Connection lost"), BAD_BYTES("Corrupt serial data");

        final String label;
        Scenario(String label) {this.label=label;}
    }
    private final Scenario scenario;
    private final StringBuilder command=new StringBuilder();
    private ByteArrayInputStream pending=new ByteArrayInputStream(new byte[0]);
    private boolean stalled, disconnected;
    final StringBuilder writes=new StringBuilder();

    VirtualAdapter(Scenario scenario) {this.scenario=scenario;}

    final OutputStream requests=new OutputStream() {
        @Override public void write(int b) throws IOException {
            if (disconnected || stalled) throw new IOException("Session closed");
            if (pending.available()>0) throw new IOException("Unread reply");
            if (b=='\r') {
                if (command.length()==0) throw new IOException("Empty command");
                String cmd=command.toString();
                writes.append(cmd).append('\r');
                command.setLength(0);
                pending=new ByteArrayInputStream(reply(cmd).getBytes(StandardCharsets.US_ASCII));
            } else {
                if (b<32 || b>126 || command.length()>=16) throw new IOException("Invalid request");
                command.append((char)b);
            }
        }
    };
    final InputStream responses=new InputStream() {
        @Override public int read() throws IOException {
            if (pending.available()>0) return pending.read();
            if (disconnected) return -1;
            // A virtual timeout advances immediately, without sleeping or blocking a UI thread.
            if (stalled) throw new SocketTimeoutException("Virtual deadline reached");
            throw new IOException("No request pending");
        }
    };

    private String reply(String cmd) {
        String value;
        switch(cmd) {
            case "ATI":
                value=scenario==Scenario.UNKNOWN ? "Serial 2.0" : "ELM327 v1.5"; break;
            case "AT@1":
                if (scenario==Scenario.BAD_BYTES) return "AT@1\r\001>";
                value=scenario==Scenario.PARTIAL ? "?" : "Virtual OBD adapter"; break;
            case "ATDP":
                if (scenario==Scenario.TIMEOUT) {stalled=true;return "ATDP\rAUTO\r";}
                if (scenario==Scenario.DROP) {disconnected=true;return "ATDP\rAU";}
                value="AUTO"; break;
            case "ATRV":
                value=scenario==Scenario.LOW ? "11.4V" : scenario==Scenario.HIGH ? "15.8V" :
                    scenario==Scenario.BAD_VOLTAGE ? "12.xV" : "12.6V";break;
            default: value="?";
        }
        return cmd+"\r\n"+value+"\r\n>";
    }
}
