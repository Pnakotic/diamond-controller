package app.asx.adaptercheck;

import java.util.*;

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
            boolean obdMulti = request.equals("03") || request.equals("04")
                    || request.equals("07") || request.equals("0A") || request.startsWith("09");
            String header = obdMulti ? "7E[89A-F]" : source;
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
            } else if (expected == 6 && data.length() == 6 && isPending(data.toString())) {
                data.setLength(0);
                expected = 0;
                sequence = 1;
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

    /**
     * Splits a multi-byte diagnostic payload into 8-byte ISO-TP CAN frames
     * (First Frame 10 LL + 6 bytes, Consecutive Frames 21..2F, 20.. + 7 bytes each, zero-padded to 8 bytes).
     */
    static List<String> segmentFrames(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > 4095) {
            throw new IllegalArgumentException("Payload length out of ISO-TP range.");
        }
        List<String> frames = new ArrayList<>();
        if (payload.length <= 7) {
            byte[] sf = new byte[8];
            sf[0] = (byte) payload.length;
            System.arraycopy(payload, 0, sf, 1, payload.length);
            frames.add(EtacsCatalog.toHex(sf));
            return frames;
        }
        byte[] ff = new byte[8];
        ff[0] = (byte) (0x10 | ((payload.length >>> 8) & 0x0F));
        ff[1] = (byte) (payload.length & 0xFF);
        int take = Math.min(6, payload.length);
        System.arraycopy(payload, 0, ff, 2, take);
        frames.add(EtacsCatalog.toHex(ff));

        int offset = take;
        int seq = 1;
        while (offset < payload.length) {
            byte[] cf = new byte[8];
            cf[0] = (byte) (0x20 | (seq & 0x0F));
            int n = Math.min(7, payload.length - offset);
            System.arraycopy(payload, offset, cf, 1, n);
            frames.add(EtacsCatalog.toHex(cf));
            offset += n;
            seq = (seq + 1) & 0x0F;
        }
        return frames;
    }

    /**
     * Parses a raw single-frame CAN reply returned under ATCAF0 (with or without the 3-char CAN header).
     * Skips echoed requests, TesterPresent (3E/7E) frames, mismatched CAN headers (#40),
     * and ResponsePending (7F xx 78) frames when a final reply follows.
     * Returns null if no frame is present, or "7Fxx78" if only ResponsePending was seen.
     */
    static String parseRawReply(String raw, String source) {
        return parseRawReply(raw, source, null);
    }

    static String parseRawReply(String raw, String source, String request) {
        if (raw == null) return null;
        String srcClean = source == null ? "" : source.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        String reqClean = request == null ? "" : request.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        String pending = null;
        for (String line : raw.toUpperCase(Locale.ROOT).split("[\\r\\n]+")) {
            String s = line.replaceAll("\\s+", "")
                    .replace(">", "")
                    .replace("SEARCHING...", "")
                    .replace("SEARCHING", "");
            if (!reqClean.isEmpty()) {
                if (s.equals(reqClean)) continue;
                if (s.startsWith(reqClean) && (srcClean.isEmpty() || !s.startsWith(srcClean))) {
                    s = s.substring(reqClean.length());
                }
            }
            if (s.isEmpty() || s.equals("OK") || s.equals("NODATA") || s.equals("STOPPED")
                    || s.equals("?") || s.contains("ERROR") || s.contains("UNABLE")) {
                continue;
            }
            if (!srcClean.isEmpty()) {
                if (s.startsWith(srcClean) && s.length() >= srcClean.length() + 4) {
                    s = s.substring(srcClean.length());
                } else if (srcClean.length() == 3) {
                    // Reject frames from other CAN IDs (standard odd-length 3+even, ATD1 3+1+16=20, or OBD 7E8..7EF) (#40).
                    boolean hasOtherCanHeader = (s.length() % 2 == 1 && s.length() >= 7 && s.matches("[0-7][0-9A-F]{2}[0-9A-F]+"))
                            || (s.length() == 20 && s.matches("[0-7][0-9A-F]{2}8[0-9A-F]{16}"))
                            || s.matches("7E[89A-F][0-9A-F]{4,}");
                    if (hasOtherCanHeader) continue;
                }
            }
            if (s.length() == 17 && s.startsWith("8")) s = s.substring(1);
            if (!s.matches("[0-9A-F]+") || s.length() < 4 || s.length() % 2 != 0) continue;
            int pci = Integer.parseInt(s.substring(0, 2), 16);
            String body;
            if (pci > 0 && pci <= 7 && s.length() >= (pci + 1) * 2) {
                body = s.substring(2, (pci + 1) * 2);
            } else {
                body = s;
            }
            if (body.startsWith("7E02") || body.equals("7E") || body.startsWith("3E02") || body.equals("3E")) {
                continue;
            }
            if (body.length() >= 6 && body.startsWith("7F") && body.substring(4, 6).equals("78")) {
                pending = body.substring(0, 6);
                continue;
            }
            return body;
        }
        return pending;
    }

    static boolean isPending(String payload) {
        return payload != null && payload.length() >= 6
                && payload.startsWith("7F") && payload.substring(4, 6).equals("78");
    }
}
