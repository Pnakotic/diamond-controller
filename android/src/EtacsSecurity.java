package app.asx.adaptercheck;

import java.util.Locale;

/**
 * Mitsubishi ETACS KWP2000 SecurityAccess (service 27 01 / 27 02) seed-to-key calculator
 * scoped to the supported 8637A640-8637A647 / 8637A914 / 8637A915 / 8637A920 ETACS family.
 */
final class EtacsSecurity {
    private static final int ASX_ETACS_FAMILY = 1;
    private static final int MULT = 133;
    private static final int ADD = 9990;

    private EtacsSecurity() {}

    static int familyForEtacs(String partNumber) {
        return EtacsCatalog.supportsPart(partNumber) ? ASX_ETACS_FAMILY : 0;
    }

    static int computeKey(int family, int seed) {
        if (family != ASX_ETACS_FAMILY) {
            throw new IllegalArgumentException("Unsupported SecurityAccess family: " + family);
        }
        int hi = step((seed >>> 16) & 0xFFFF);
        int lo = step(seed & 0xFFFF);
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

    private static int step(int half) {
        long mixed = ((half & 0xFFFFL) * (MULT & 0xFFFFL)) + (ADD & 0xFFFFL);
        return (int) (mixed & 0xFFFFL);
    }
}
