package app.asx.adaptercheck;

import java.io.*;
import java.util.Arrays;
import static app.asx.adaptercheck.Probe.Outcome.*;

public final class ProbeTest {
    private static final String ALL="ATI\rAT@1\rATDP\rATRV\r";
    static Probe.Result simulate(String replies, String expected) {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        StringBuilder latest=new StringBuilder();
        Probe.Result r=Probe.run(new ByteArrayInputStream(replies.getBytes(java.nio.charset.StandardCharsets.US_ASCII)),
            out, text->{latest.setLength(0); latest.append(text);});
        assert expected.equals(out.toString()) : out;
        assert r.report().equals(latest.toString());
        return r;
    }
    static void scenario(VirtualAdapter.Scenario s, Probe.Outcome outcome, String stop) {
        VirtualAdapter adapter=new VirtualAdapter(s);
        Probe.Result r=Probe.run(adapter.responses,adapter.requests,t->{});
        assert r.outcome==outcome : s;
        assert r.stoppedAt.equals(stop) : s;
        String expected=stop.isEmpty()?ALL:ALL.substring(0,ALL.indexOf(stop)+stop.length()+1);
        assert adapter.writes.toString().equals(expected) : s;
        assert r.readings.size()==(stop.isEmpty()?4:stop.equals("ATDP")?2:1);
    }
    public static void main(String[] args) throws IOException {
        Probe.Result r=simulate("ati\r\rELM327 v1.5\r\n>AT@1\rOBDII\r>AUTO\r>12.4V\r>",ALL);
        assert r.outcome==COMPLETE && r.report().contains("\nELM327 v1.5") && r.report().endsWith("12.4V");
        assert simulate("?>?>?>?>",ALL).outcome==UNKNOWN;
        assert simulate("STN1170 v4.0>?>AUTO, ISO 15765-4>12.8V>",ALL).outcome==LIMITED;
        assert simulate("OBDLink MX>OBD>NO DATA>12.7V>",ALL).outcome==LIMITED;
        assert simulate("ELM327>OBD>AUTO>12.0 V>",ALL).outcome==COMPLETE;
        assert simulate("ELM327>OBD>AUTO>15.0v>",ALL).outcome==COMPLETE;
        assert simulate("ELM327>OBD>AUTO>11.99v>",ALL).outcome==LOW;
        assert simulate("ELM327>OBD>AUTO>15.1v>",ALL).outcome==HIGH;
        assert simulate("ELM327>OBD>AUTO>12x5V>",ALL).outcome==LIMITED;
        assert simulate("ELM327>OBD>AUTO>>",ALL).outcome==LIMITED;
        assert simulate("NOT ELM327>OBD>AUTO>12V>",ALL).outcome==UNKNOWN;
        assert simulate("", "ATI\r").outcome==DISCONNECTED;
        char[] line=new char[512];Arrays.fill(line,'A');
        for(String invalid:new String[]{"\001>",new String(line)+">"})
            assert simulate(invalid,"ATI\r").outcome==INVALID;
        r=simulate("ELM327>partial","ATI\rAT@1\r");
        assert r.outcome==DISCONNECTED && r.report().endsWith("ELM327");
        scenario(VirtualAdapter.Scenario.NORMAL,COMPLETE,"");
        scenario(VirtualAdapter.Scenario.PARTIAL,LIMITED,"");
        scenario(VirtualAdapter.Scenario.BAD_VOLTAGE,LIMITED,"");
        scenario(VirtualAdapter.Scenario.UNKNOWN,UNKNOWN,"");
        scenario(VirtualAdapter.Scenario.LOW,LOW,"");
        scenario(VirtualAdapter.Scenario.HIGH,HIGH,"");
        scenario(VirtualAdapter.Scenario.DROP,DISCONNECTED,"ATDP");
        scenario(VirtualAdapter.Scenario.TIMEOUT,TIMEOUT,"ATDP");
        scenario(VirtualAdapter.Scenario.BAD_BYTES,INVALID,"AT@1");
        VirtualAdapter adapter=new VirtualAdapter(VirtualAdapter.Scenario.NORMAL);
        try {adapter.requests.write('\r');throw new AssertionError();}
        catch(IOException expected) {assert adapter.writes.length()==0;}
        adapter.requests.write('A');adapter.requests.write('T');
        assert adapter.writes.length()==0;
        adapter.requests.write('I');adapter.requests.write('\r');
        assert adapter.responses.read()=='A';
        try {adapter.requests.write('A');throw new AssertionError();}
        catch(IOException expected) {assert adapter.writes.toString().equals("ATI\r");}
        System.out.println("Serial parser and all 9 virtual adapter cases passed");
    }
}
