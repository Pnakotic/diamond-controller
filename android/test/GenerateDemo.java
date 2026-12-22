package app.asx.adaptercheck;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

public final class GenerateDemo {
    public static void main(String[] args) throws Exception {
        Path path=Paths.get(args[0]);
        String page=new String(Files.readAllBytes(path),StandardCharsets.UTF_8);
        String demo=Simulation.populate(page);
        if(args.length==2 && args[1].equals("--update"))Files.write(path,demo.getBytes(StandardCharsets.UTF_8));
        else if(!page.equals(demo))throw new IllegalStateException("Refresh the standalone demo using ./test.sh --update");
    }
}
