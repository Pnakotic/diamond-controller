package app.asx.adaptercheck;

import java.util.Locale;

final class IsoTp {
    private IsoTp() {}

    // Accept an unpadded final frame or an eight-byte CAN frame with padding.
    static String assemble(String reply, String source, String request) {
        StringBuilder data = new StringBuilder();
        int expected = 0, sequence = 1;
        boolean echoed = false;
        for (String line : reply.toUpperCase(Locale.ROOT).split("[\\r\\n]+")) {
            String frame = line.replaceAll("\\s+", "");
            if (frame.startsWith(request)) {
                if (echoed || expected != 0) throw new IllegalArgumentException();
                frame = frame.substring(request.length());
                echoed = true;
            }
            if (frame.startsWith("SEARCHING...")) frame = frame.substring(12);
            if (frame.isEmpty()) continue;
            if (frame.equals("NODATA") && expected == 0) return null;
            String header = request.equals("03") ? "7E[89A-F]" : source;
            if (!frame.matches(header + "[0-9A-F]+")) throw new IllegalArgumentException();
            if (!frame.startsWith(source)) continue;
            String hex = frame.substring(3);
            if (hex.length() == 17 && hex.startsWith("8")) hex = hex.substring(1);
            if (hex.length() < 4 || hex.length() > 16 || hex.length() % 2 != 0)
                throw new IllegalArgumentException();
            int pci = Integer.parseInt(hex.substring(0, 2), 16);
            int start = 2;
            if (expected == 0) {
                if (pci > 0 && pci < 8) expected = pci * 2;
                else {
                    if (pci < 0x10 || pci > 0x12 || hex.length() != 16) throw new IllegalArgumentException();
                    expected = Integer.parseInt(hex.substring(1, 4), 16) * 2;
                    if (expected < 16 || expected > 1024) throw new IllegalArgumentException();
                    start = 4;
                }
            } else if (data.length() == expected || pci != 0x20 + (sequence++ % 16)) {
                throw new IllegalArgumentException();
            }
            int remaining = expected - data.length();
            if (hex.length() != 16 && hex.length() - start != remaining)
                throw new IllegalArgumentException();
            data.append(hex, start, Math.min(start + remaining, hex.length()));
        }
        if (expected == 0) return null;
        if (data.length() != expected) throw new IllegalArgumentException();
        return data.toString();
    }
}
