package app.asx.adaptercheck;

import java.util.Locale;

/** Runs fresh sessions for the Android page. The standalone page embeds the same JVM output. */
final class Simulation {
    static final String BEGIN="<!-- serial-cases -->", END="<!-- /serial-cases -->";

    static String populate(String html) {
        int start=html.indexOf(BEGIN),end=html.indexOf(END);
        if(start<0 || end<start)throw new IllegalArgumentException("Missing simulator slot");
        return html.substring(0,start+BEGIN.length())+"\n<script type=\"application/json\" id=\"cases\">\n"
            +json()+"\n</script>\n"+html.substring(end);
    }

    private static String quote(String text) {
        StringBuilder out=new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            if(c=='"' || c=='\\')out.append('\\').append(c);
            else if(c<32 || c=='<' || c>126)out.append(String.format(Locale.ROOT,"\\u%04x",(int)c));
            else out.append(c);
        }
        return out.append('"').toString();
    }

    private static String json() {
        StringBuilder out=new StringBuilder("[");
        for (VirtualAdapter.Scenario s: VirtualAdapter.Scenario.values()) {
            VirtualAdapter adapter=new VirtualAdapter(s);
            Probe.Result r=Probe.run(adapter.responses,adapter.requests,ignored->{});
            if(out.length()>1)out.append(",\n");
            out.append("{\"id\":").append(quote(s.name()))
               .append(",\"name\":").append(quote(s.label))
               .append(",\"status\":").append(quote(r.outcome.name()))
               .append(",\"title\":").append(quote(r.outcome.title))
               .append(",\"advice\":").append(quote(r.outcome.advice))
               .append(",\"stop\":").append(quote(r.stoppedAt))
               .append(",\"readings\":[");
            for(int i=0;i<r.readings.size();i++) {
                Probe.Reading v=r.readings.get(i);
                if(i>0)out.append(',');
                out.append('[').append(quote(v.command)).append(',').append(quote(v.field)).append(',')
                    .append(quote(v.value)).append(',').append(quote(v.note)).append(']');
            }
            out.append("]}");
        }
        return out.append(']').toString();
    }
}
