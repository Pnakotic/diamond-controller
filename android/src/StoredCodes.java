package app.asx.adaptercheck;

import java.util.Locale;

final class StoredCodes {
    private StoredCodes() {}

    static String decode(String reply, String source) {
        String invalid = "Incomplete or invalid code response. Stored codes unknown.";
        try {
            String hex = IsoTp.assemble(reply, source, "03");
            if (hex == null) return "No reply from ECU " + source + ". Stored codes unknown.";
            if (hex.startsWith("7F03")) return "ECU declined the request. Stored codes unknown.";
            if (!hex.startsWith("43") || hex.length() < 4) return invalid;
            int count = Integer.parseInt(hex.substring(2, 4), 16);
            if (hex.length() != 4 + 4 * count) return invalid;
            if (count == 0) return "No stored emissions codes reported by ECU " + source + ".";
            StringBuilder result = new StringBuilder("Stored emissions codes · " + count);
            for (int i = 4; i < hex.length(); i += 4) {
                int code = Integer.parseInt(hex.substring(i, i + 4), 16);
                if (code == 0) return invalid;
                result.append('\n').append("PCBU".charAt(code >>> 14))
                      .append(String.format(Locale.ROOT, "%04X", code & 0x3fff));
            }
            return result.toString();
        } catch (IllegalArgumentException ex) {
            return invalid;
        }
    }
}
