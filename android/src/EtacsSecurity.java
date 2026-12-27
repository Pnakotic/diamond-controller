package app.asx.adaptercheck;

import java.util.Locale;

/**
 * Mitsubishi ETACS KWP2000 SecurityAccess (service 27 01 / 27 02) seed-to-key calculator.
 */
final class EtacsSecurity {
    private static final int[] MULT = {0, 133, 247, 136, 132, 137, 137, 137, 33, 40, 103};
    private static final int[] ADD  = {0, 9990, 15498, 4617, 4354, 4627, 8210, 50025, 21089, 806, 16902};

    private EtacsSecurity() {}

    static int familyForEtacs(String partNumber) {
        if (partNumber == null) return 0;
        String upper = partNumber.trim().toUpperCase(Locale.ROOT);
        if (upper.contains("8637B2") || upper.contains("8637A99")) return 8;
        if (upper.contains("8637A")) return 1;
        if (upper.contains("8637B")) return 2;
        return 0;
    }

    static int computeKey(int family, int seed) {
        if (family < 1 || family >= MULT.length) {
            throw new IllegalArgumentException("Unsupported SecurityAccess family: " + family);
        }
        int hi = step(family, (seed >>> 16) & 0xFFFF);
        int lo = step(family, seed & 0xFFFF);
        return (hi << 16) | lo;
    }

    static String computeKeyHex(int family, String seedHex) {
        if (seedHex == null || !seedHex.matches("[0-9A-Fa-f]{8}")) {
            throw new IllegalArgumentException("Seed must be 4 bytes (8 hex chars).");
        }
        int seed = (int) Long.parseLong(seedHex, 16);
        int key = computeKey(family, seed);
        return String.format(Locale.ROOT, "%08X", key);
    }

    private static int step(int family, int half) {
        long mixed = ((half & 0xFFFFL) * (MULT[family] & 0xFFFFL)) + (ADD[family] & 0xFFFFL);
        return (int) (mixed & 0xFFFFL);
    }
}
