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
            if (frame.equals("NODATA")) {
                if (expected == 0) return null;
                if (expected == 6 && data.length() == 6 && isPending(data.toString())) return data.toString();
                throw new IllegalArgumentException();
            }
            if (frame.equals("STOPPED") && expected == 6 && data.length() == 6 && isPending(data.toString())) {
                return data.toString();
            }
            boolean obdMulti = request.equals("03") || request.equals("04")
                    || request.equals("07") || request.equals("0A") || request.startsWith("09");
            String header = obdMulti ? "7E[89A-F]" : source;
            if (!frame.matches(header + "[0-9A-F]+")) throw new IllegalArgumentException();
            if (!frame.startsWith(source)) continue;
            String hex = frame.substring(3);
            if (hex.length() >= 3 && hex.length() % 2 == 1
                    && hex.charAt(0) >= '1' && hex.charAt(0) <= '8'
                    && hex.length() == 1 + (hex.charAt(0) - '0') * 2) {
                hex = hex.substring(1);
            }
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
     * Assembles a headed ISO-TP reply, falling back to {@link #parseRawReply} ONLY when the reply
     * is headerless (no CAN ID headers for {@code source} present). Conflicting or truncated
     * headed multi-frame replies return {@code null} instead of silently recovering a stale frame (#216).
     */
    static String assembleOrRaw(String reply, String source, String request) {
        if (reply == null) return null;
        try {
            return assemble(reply, source, request);
        } catch (IllegalArgumentException ex) {
            if (containsHeadedCanFrame(reply, source, request)) {
                return null;
            }
            return parseRawReply(reply, source, request);
        }
    }

    static boolean containsHeadedCanFrame(String reply, String source, String request) {
        if (reply == null) return false;
        String srcClean = source == null ? "" : source.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        String reqClean = request == null ? "" : request.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        for (String line : reply.toUpperCase(Locale.ROOT).split("[\\r\\n]+")) {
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
            if (isHeadedTargetFrame(s, srcClean)) return true;
        }
        return false;
    }

    private static boolean isHeadedTargetFrame(String s, String srcClean) {
        if (srcClean.isEmpty() || !s.startsWith(srcClean)) return false;
        String rem = s.substring(srcClean.length());
        if (rem.length() >= 4 && rem.length() <= 16 && rem.length() % 2 == 0) return true;
        if (rem.length() >= 3 && rem.charAt(0) >= '1' && rem.charAt(0) <= '8'
                && rem.length() == 1 + (rem.charAt(0) - '0') * 2) return true;
        return false;
    }

    private static String[] cleanLineTokens(String line, String reqClean) {
        String cleaned = line.replace(">", "")
                .replace("SEARCHING...", "")
                .replace("SEARCHING", "")
                .trim();
        if (cleaned.isEmpty()) return new String[0];
        String[] tokens = cleaned.split("\\s+");
        if (!reqClean.isEmpty() && tokens.length >= 2) {
            StringBuilder acc = new StringBuilder();
            int k = 0;
            while (k < tokens.length && acc.length() < reqClean.length()) {
                acc.append(tokens[k]);
                k++;
            }
            if (acc.toString().equals(reqClean) && k < tokens.length) {
                return Arrays.copyOfRange(tokens, k, tokens.length);
            }
        }
        return tokens;
    }

    private static boolean isSpacedOtherCanHeader(String line, String srcClean, String reqClean) {
        if (srcClean.length() != 3) return false;
        String[] tokens = cleanLineTokens(line, reqClean);
        if (tokens.length < 2) return false;
        String first = tokens[0];
        if (first.length() != 3 || first.equals(srcClean) || !first.matches("[0-7][0-9A-F]{2}")) {
            return false;
        }
        int rem = tokens.length - 1;
        String second = tokens[1];
        if (second.length() == 1 && second.charAt(0) >= '1' && second.charAt(0) <= '8') {
            int dlc = second.charAt(0) - '0';
            if (rem - 1 != dlc) return false;
            for (int i = 2; i < tokens.length; i++) {
                if (!tokens[i].matches("[0-9A-F]{2}")) return false;
            }
            return true;
        }
        if (rem >= 1 && rem <= 8) {
            for (int i = 1; i < tokens.length; i++) {
                if (!tokens[i].matches("[0-9A-F]{2}")) return false;
            }
            return true;
        }
        return false;
    }

    private static boolean isSpacedHeaderlessBytes(String line, String reqClean) {
        String[] tokens = cleanLineTokens(line, reqClean);
        if (tokens.length < 2) return false;
        for (String tok : tokens) {
            if (!tok.matches("[0-9A-F]{2}")) return false;
        }
        return true;
    }

    private static boolean isOtherCanHeader(String s, String srcClean) {
        if (srcClean.length() != 3 || s.startsWith(srcClean)) return false;
        if (!s.matches("[0-7][0-9A-F]{2}[0-9A-F]+")) return false;
        if (s.length() % 2 == 1 && s.length() >= 7 && s.length() <= 19) return true;
        if (s.length() == 20 && s.charAt(3) == '8') return true;
        return s.matches("7E[89A-F][0-9A-F]{4,}");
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
     * Skips echoed requests, TesterPresent (3E/7E) frames, mismatched CAN headers (#40, #216, #235),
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
                if (isHeadedTargetFrame(s, srcClean)) {
                    s = s.substring(srcClean.length());
                    if (s.length() >= 3 && s.length() % 2 == 1
                            && s.charAt(0) >= '1' && s.charAt(0) <= '8'
                            && s.length() == 1 + (s.charAt(0) - '0') * 2) {
                        s = s.substring(1);
                    }
                } else if (isSpacedOtherCanHeader(line, srcClean, reqClean)
                        || (!isSpacedHeaderlessBytes(line, reqClean) && isOtherCanHeader(s, srcClean))) {
                    continue;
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
