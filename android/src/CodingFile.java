package app.asx.adaptercheck;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Codec for Mitsubishi ETACS coding backup files (.kon for Variant, .cuf for Custom).
 * Uses the standard 1,233-byte UTF-8 BOM fixed-offset ASCII hex layout with CRC-16/X25.
 */
final class CodingFile {
    static final int FILE_SIZE = 1233;
    private static final int MAX_FILE_SIZE = 1240;
    private static final int VIN_OFFSET = 5;
    private static final int YEAR_OFFSET = 68;
    private static final int DATE_OFFSET = 83;
    private static final int MARK_OFFSET = 135;
    private static final int PART_OFFSET = 165;
    private static final int CODING_OFFSET = 203;
    private static final int CODING_COPY_OFFSET = 715;
    private static final int CRC_OFFSET = 1227;
    private static final String MARK_VALUE = "23030103000000D82";

    static final class Record {
        final String vin;
        final String part;
        final String timestamp;
        final byte[] coding;
        final boolean copiesMatch;
        final boolean crcValid;
        final String declaredCrc;
        final String computedCrc;

        Record(String vin, String part, byte[] coding, boolean copiesMatch,
               boolean crcValid, String declaredCrc, String computedCrc) {
            this(vin, part, "", coding, copiesMatch, crcValid, declaredCrc, computedCrc);
        }

        Record(String vin, String part, String timestamp, byte[] coding, boolean copiesMatch,
               boolean crcValid, String declaredCrc, String computedCrc) {
            this.vin = vin;
            this.part = part;
            this.timestamp = timestamp == null ? "" : timestamp;
            this.coding = coding;
            this.copiesMatch = copiesMatch;
            this.crcValid = crcValid;
            this.declaredCrc = declaredCrc;
            this.computedCrc = computedCrc;
        }
    }

    private CodingFile() {}

    static byte[] encode(String vin, String part, byte[] coding) {
        if (coding == null || coding.length == 0 || coding.length > 256) {
            throw new IllegalArgumentException("Coding length must be between 1 and 256 bytes.");
        }
        String hex = EtacsCatalog.toHex(coding);
        byte[] out = new byte[FILE_SIZE];
        Arrays.fill(out, (byte) ' ');
        out[0] = (byte) 0xEF;
        out[1] = (byte) 0xBB;
        out[2] = (byte) 0xBF;
        writeAscii(out, VIN_OFFSET, YEAR_OFFSET - VIN_OFFSET - 1, vin == null ? "" : vin.trim().toUpperCase(Locale.ROOT));
        writeAscii(out, YEAR_OFFSET, DATE_OFFSET - YEAR_OFFSET - 1, modelYearCode(vin));
        writeAscii(out, DATE_OFFSET, MARK_OFFSET - DATE_OFFSET - 1, new SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.ROOT).format(new Date()));
        writeAscii(out, MARK_OFFSET, PART_OFFSET - MARK_OFFSET - 1, MARK_VALUE);
        writeAscii(out, PART_OFFSET, CODING_OFFSET - PART_OFFSET - 1, part == null ? "" : part.trim().toUpperCase(Locale.ROOT));
        writeAscii(out, CODING_OFFSET, CODING_COPY_OFFSET - CODING_OFFSET, hex);
        writeAscii(out, CODING_COPY_OFFSET, CRC_OFFSET - CODING_COPY_OFFSET, hex);
        writeAscii(out, CRC_OFFSET, 4, crc16(hex));
        return out;
    }

    static Record decode(byte[] file) {
        if (file == null) throw new IllegalArgumentException("Empty coding file.");
        int shift = hasUtf8Bom(file) ? 0 : -3;
        int crcPos = shift + CRC_OFFSET;
        if (file.length < crcPos) {
            throw new IllegalArgumentException("Coding file is too short.");
        }
        if (file.length > shift + MAX_FILE_SIZE) {
            throw new IllegalArgumentException("Coding file is too long.");
        }
        for (int i = 0; i < crcPos; i++) {
            byte b = file[i];
            if (b == '\n' || b == '\r') {
                throw new IllegalArgumentException("Coding file cannot contain line breaks before CRC.");
            }
        }
        String vin = readToken(file, shift + VIN_OFFSET);
        String part = readToken(file, shift + PART_OFFSET);
        String timestamp = readFixed(file, shift + DATE_OFFSET, 19);
        String primary = readToken(file, shift + CODING_OFFSET);
        String secondary = readToken(file, shift + CODING_COPY_OFFSET);
        byte[] coding = EtacsCatalog.parseHex(primary);
        if (coding.length < 2) throw new IllegalArgumentException("Coding payload is too short.");
        String computed = crc16(primary);
        String declared = "";
        if (crcPos + 4 <= file.length) {
            declared = new String(file, crcPos, 4, StandardCharsets.US_ASCII).trim().toUpperCase(Locale.ROOT);
        }
        boolean crcValid = !declared.isEmpty() && declared.equals(computed);
        return new Record(vin, part, timestamp, coding, primary.equalsIgnoreCase(secondary), crcValid, declared, computed);
    }

    static boolean looksLikeCodingFile(byte[] file) {
        if (file == null) return false;
        int shift = hasUtf8Bom(file) ? 0 : -3;
        if (file.length < shift + CRC_OFFSET) return false;
        try {
            decode(file);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    static String crc16(String codingHex) {
        StringBuilder padded = new StringBuilder(512);
        padded.append(codingHex == null ? "" : codingHex.toUpperCase(Locale.ROOT));
        while (padded.length() < 512) padded.append(' ');
        byte[] bytes = padded.toString().getBytes(StandardCharsets.UTF_8);
        int crc = 0xFFFF;
        for (byte b : bytes) {
            crc ^= (b & 0xFF);
            for (int bit = 0; bit < 8; bit++) {
                if ((crc & 1) != 0) crc = ((crc >>> 1) ^ 0x8408) & 0xFFFF;
                else crc = (crc >>> 1) & 0xFFFF;
            }
        }
        return String.format(Locale.ROOT, "%04X", (~crc) & 0xFFFF);
    }

    private static boolean hasUtf8Bom(byte[] file) {
        return file.length >= 3
                && (file[0] & 0xFF) == 0xEF
                && (file[1] & 0xFF) == 0xBB
                && (file[2] & 0xFF) == 0xBF;
    }

    private static String readFixed(byte[] file, int offset, int maxLen) {
        if (offset < 0 || offset >= file.length) return "";
        int end = Math.min(file.length, offset + maxLen);
        StringBuilder sb = new StringBuilder();
        for (int i = offset; i < end; i++) {
            int c = file[i] & 0xFF;
            if (c < 0x20 || c > 0x7E) break;
            sb.append((char) c);
        }
        return sb.toString().trim();
    }

    private static String readToken(byte[] file, int offset) {
        if (offset < 0 || offset >= file.length) return "";
        StringBuilder out = new StringBuilder();
        for (int i = offset; i < file.length && out.length() < 512; i++) {
            int ch = file[i] & 0xFF;
            if (ch == ' ' || ch == 0 || ch == '\r' || ch == '\n') break;
            out.append((char) ch);
        }
        return out.toString().trim();
    }

    private static void writeAscii(byte[] dst, int offset, int maxLen, String value) {
        if (value == null) return;
        int limit = Math.min(value.length(), Math.max(0, maxLen));
        for (int i = 0; i < limit && offset + i < dst.length; i++) {
            dst[offset + i] = (byte) value.charAt(i);
        }
    }

    private static String modelYearCode(String vin) {
        if (vin == null || vin.length() < 10) return "10";
        char c = Character.toUpperCase(vin.charAt(9));
        int year;
        if (c >= '1' && c <= '9') year = c - '0';
        else if (c >= 'A' && c <= 'H') year = 10 + (c - 'A');
        else if (c >= 'J' && c <= 'N') year = 18 + (c - 'J');
        else if (c == 'P') year = 23;
        else if (c >= 'R' && c <= 'T') year = 24 + (c - 'R');
        else if (c >= 'V' && c <= 'Y') year = 27 + (c - 'V');
        else year = 10;
        return String.format(Locale.ROOT, "%02d", year);
    }
}
