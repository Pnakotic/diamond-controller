package app.asx.adaptercheck;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Zero-dependency, pure-JVM PDF 1.4 vector report generator (A4 portrait, WinAnsi Helvetica/Courier).
 * Generates crisp, searchable, multi-page offline workshop PDFs on both JVM tests and Android API 23–35.
 */
final class PdfReportWriter {
    private static final float PAGE_W = 595f;
    private static final float PAGE_H = 842f;
    private static final float MARGIN_X = 40f;
    private static final float MARGIN_TOP = 42f;
    private static final float MARGIN_BOTTOM = 48f;
    private static final float CONTENT_W = PAGE_W - (MARGIN_X * 2f);

    private final List<StringBuilder> pages = new ArrayList<>();
    private StringBuilder cur;
    private float y;

    PdfReportWriter() {
        newPage();
    }

    private void newPage() {
        cur = new StringBuilder(2048);
        pages.add(cur);
        y = PAGE_H - MARGIN_TOP;
    }

    private void ensureSpace(float neededPt) {
        if (y - neededPt < MARGIN_BOTTOM) {
            newPage();
        }
    }

    void drawHeaderBanner(String kicker, String title, String subtitle) {
        List<String> titleLines = wrapText(title, CONTENT_W - 28f, 16f, true);
        List<String> subLines = wrapText(subtitle, CONTENT_W - 28f, 9.5f, false);
        float boxH = 22f + (titleLines.size() * 20f) + (subLines.size() * 13f) + 12f;
        ensureSpace(boxH + 10f);
        float bottomY = y - boxH;

        fillRect(MARGIN_X, bottomY, CONTENT_W, boxH, 0.043f, 0.231f, 0.235f);
        float ty = y - 18f;
        drawText(MARGIN_X + 14f, ty, "F2", 8.5f, 0.72f, 0.90f, 0.87f, safeUpper(kicker));
        ty -= 18f;
        for (String line : titleLines) {
            drawText(MARGIN_X + 14f, ty, "F2", 16f, 1f, 1f, 1f, line);
            ty -= 20f;
        }
        for (String line : subLines) {
            drawText(MARGIN_X + 14f, ty, "F1", 9.5f, 0.88f, 0.95f, 0.94f, line);
            ty -= 13f;
        }
        y = bottomY - 12f;
    }

    void drawNoticeBox(String heading, String body) {
        List<String> lines = wrapText(heading + ": " + body, CONTENT_W - 20f, 9.5f, false);
        float boxH = 14f + (lines.size() * 13f);
        ensureSpace(boxH + 8f);
        float bottomY = y - boxH;
        fillRect(MARGIN_X, bottomY, CONTENT_W, boxH, 0.996f, 0.953f, 0.780f);
        strokeRect(MARGIN_X, bottomY, CONTENT_W, boxH, 0.86f, 0.65f, 0.18f, 0.8f);
        float ty = y - 14f;
        for (int i = 0; i < lines.size(); i++) {
            drawText(MARGIN_X + 10f, ty, i == 0 ? "F2" : "F1", 9.5f, 0.54f, 0.29f, 0.0f, lines.get(i));
            ty -= 13f;
        }
        y = bottomY - 10f;
    }

    void drawSectionHeader(String title) {
        ensureSpace(46f);
        y -= 6f;
        drawText(MARGIN_X, y - 12f, "F2", 12f, 0.043f, 0.231f, 0.235f, title);
        y -= 17f;
        drawLine(MARGIN_X, y, MARGIN_X + CONTENT_W, y, 0.80f, 0.86f, 0.88f, 0.9f);
        y -= 8f;
    }

    void drawSubHeader(String title) {
        ensureSpace(28f);
        y -= 3f;
        drawText(MARGIN_X, y - 10f, "F2", 10f, 0.07f, 0.26f, 0.31f, title);
        y -= 16f;
    }

    void drawParagraph(String text, boolean bold, float r, float g, float b) {
        if (text == null || text.trim().isEmpty()) return;
        List<String> lines = wrapText(text, CONTENT_W, 9.5f, bold);
        for (String line : lines) {
            ensureSpace(14f);
            drawText(MARGIN_X, y - 10f, bold ? "F2" : "F1", 9.5f, r, g, b, line);
            y -= 13f;
        }
        y -= 3f;
    }

    void drawMutedParagraph(String text) {
        drawParagraph(text, false, 0.30f, 0.39f, 0.44f);
    }

    void drawKeyValue(String key, String value) {
        float keyW = 165f;
        float valW = CONTENT_W - keyW - 8f;
        List<String> keyLines = wrapText(key, keyW, 9f, true);
        List<String> valLines = wrapText(value == null || value.isEmpty() ? "—" : value, valW, 9f, false);
        int rows = Math.max(keyLines.size(), valLines.size());
        float rowH = Math.max(16f, rows * 12.5f + 4f);
        ensureSpace(rowH + 2f);

        float ty = y - 11f;
        for (int i = 0; i < keyLines.size(); i++) {
            drawText(MARGIN_X + 4f, ty - (i * 12.5f), "F2", 9f, 0.28f, 0.37f, 0.42f, keyLines.get(i));
        }
        for (int i = 0; i < valLines.size(); i++) {
            drawText(MARGIN_X + keyW + 8f, ty - (i * 12.5f), "F1", 9f, 0.07f, 0.14f, 0.18f, valLines.get(i));
        }
        y -= rowH;
        drawLine(MARGIN_X, y, MARGIN_X + CONTENT_W, y, 0.91f, 0.94f, 0.95f, 0.5f);
    }

    void drawTableRow(String[] cells, float[] widths, boolean header, boolean altRow) {
        int n = Math.min(cells.length, widths.length);
        float fontSize = header ? 8.8f : 8.6f;
        List<List<String>> wrapped = new ArrayList<>(n);
        int maxLines = 1;
        for (int i = 0; i < n; i++) {
            List<String> wl = wrapText(cells[i] == null ? "" : cells[i], Math.max(24f, widths[i] - 10f), fontSize, header);
            if (wl.isEmpty()) wl.add("");
            wrapped.add(wl);
            if (wl.size() > maxLines) maxLines = wl.size();
        }
        float rowH = Math.max(17f, maxLines * 11.5f + 6f);
        ensureSpace(rowH + 2f);
        float bottomY = y - rowH;

        if (header) {
            fillRect(MARGIN_X, bottomY, CONTENT_W, rowH, 0.92f, 0.95f, 0.96f);
        } else if (altRow) {
            fillRect(MARGIN_X, bottomY, CONTENT_W, rowH, 0.975f, 0.985f, 0.990f);
        }

        float x = MARGIN_X;
        for (int i = 0; i < n; i++) {
            List<String> wl = wrapped.get(i);
            float ty = y - 11.5f;
            for (int li = 0; li < wl.size(); li++) {
                float r = header ? 0.16f : 0.07f;
                float g = header ? 0.27f : 0.14f;
                float b = header ? 0.32f : 0.18f;
                String font = header ? "F2" : "F1";
                if (!header && i == 2 && n == 4) {
                    String up = wl.get(li).trim().toUpperCase(Locale.ROOT);
                    if (up.equals("OK") || up.equals("READY")) { r = 0.04f; g = 0.36f; b = 0.27f; font = "F2"; }
                    else if (up.equals("FAULT")) { r = 0.61f; g = 0.11f; b = 0.11f; font = "F2"; }
                    else if (up.contains("ERROR") || up.equals("INCOMPLETE")) { r = 0.57f; g = 0.25f; b = 0.05f; font = "F2"; }
                }
                drawText(x + 5f, ty - (li * 11.5f), font, fontSize, r, g, b, wl.get(li));
            }
            x += widths[i];
        }
        y = bottomY;
        drawLine(MARGIN_X, y, MARGIN_X + CONTENT_W, y, header ? 0.78f : 0.90f, header ? 0.84f : 0.93f, header ? 0.86f : 0.94f, header ? 0.8f : 0.5f);
    }

    void drawBullet(String text, float indent, boolean bold, float r, float g, float b) {
        if (text == null || text.trim().isEmpty()) return;
        float x = MARGIN_X + indent;
        List<String> lines = wrapText(text, CONTENT_W - indent - 10f, 8.8f, bold);
        for (int i = 0; i < lines.size(); i++) {
            ensureSpace(13f);
            String prefix = i == 0 ? "• " : "  ";
            drawText(x, y - 10f, bold ? "F2" : "F1", 8.8f, r, g, b, prefix + lines.get(i));
            y -= 12f;
        }
    }

    void drawMonoBlock(String text) {
        if (text == null || text.trim().isEmpty()) return;
        List<String> lines = wrapText(text, CONTENT_W - 14f, 8.5f, false);
        float boxH = 10f + lines.size() * 11.5f;
        ensureSpace(boxH + 4f);
        float bottomY = y - boxH;
        fillRect(MARGIN_X, bottomY, CONTENT_W, boxH, 0.95f, 0.97f, 0.98f);
        float ty = y - 12f;
        for (String line : lines) {
            drawText(MARGIN_X + 7f, ty, "F3", 8.5f, 0.12f, 0.22f, 0.27f, line);
            ty -= 11.5f;
        }
        y = bottomY - 6f;
    }

    void spacer(float pt) {
        y -= pt;
        if (y < MARGIN_BOTTOM) newPage();
    }

    byte[] build(String footerLeft) {
        int pageCount = pages.size();
        for (int i = 0; i < pageCount; i++) {
            StringBuilder pg = pages.get(i);
            appendLine(pg, MARGIN_X, 34f, MARGIN_X + CONTENT_W, 34f, 0.84f, 0.88f, 0.90f, 0.6f);
            String foot = (footerLeft == null ? "Diamond Controller · Read-only offline report (VIN masked)" : footerLeft)
                    + "   |   Page " + (i + 1) + " of " + pageCount;
            appendText(pg, MARGIN_X, 22f, "F1", 8f, 0.40f, 0.49f, 0.54f, foot);
        }

        // Assemble valid PDF 1.4 byte stream with exact byte offsets in xref table.
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        List<Integer> offsets = new ArrayList<>();
        writeAscii(out, "%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n");

        // Object layout:
        // 1: Catalog
        // 2: Pages
        // 3: Font F1 (Helvetica)
        // 4: Font F2 (Helvetica-Bold)
        // 5: Font F3 (Courier)
        // For page i (0..N-1): contentObj = 6 + 2*i, pageObj = 7 + 2*i
        int totalObjects = 5 + (pageCount * 2);
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pageCount; i++) {
            if (i > 0) kids.append(' ');
            kids.append(7 + (2 * i)).append(" 0 R");
        }

        // 1: Catalog
        offsets.add(out.size());
        writeAscii(out, "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");

        // 2: Pages
        offsets.add(out.size());
        writeAscii(out, "2 0 obj\n<< /Type /Pages /Kids [ " + kids + " ] /Count " + pageCount + " >>\nendobj\n");

        // 3..5: Standard Type1 Fonts with WinAnsiEncoding
        offsets.add(out.size());
        writeAscii(out, "3 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n");
        offsets.add(out.size());
        writeAscii(out, "4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>\nendobj\n");
        offsets.add(out.size());
        writeAscii(out, "5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Courier /Encoding /WinAnsiEncoding >>\nendobj\n");

        for (int i = 0; i < pageCount; i++) {
            int contentId = 6 + (2 * i);
            int pageId = 7 + (2 * i);
            byte[] streamBytes = pages.get(i).toString().getBytes(StandardCharsets.US_ASCII);

            offsets.add(out.size());
            writeAscii(out, contentId + " 0 obj\n<< /Length " + streamBytes.length + " >>\nstream\n");
            out.write(streamBytes, 0, streamBytes.length);
            writeAscii(out, "\nendstream\nendobj\n");

            offsets.add(out.size());
            writeAscii(out, pageId + " 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
                    + "/Resources << /Font << /F1 3 0 R /F2 4 0 R /F3 5 0 R >> >> "
                    + "/Contents " + contentId + " 0 R >>\nendobj\n");
        }

        int xrefStart = out.size();
        writeAscii(out, "xref\n0 " + (totalObjects + 1) + "\n");
        writeAscii(out, "0000000000 65535 f \n");
        for (int off : offsets) {
            writeAscii(out, String.format(Locale.ROOT, "%010d 00000 n \n", off));
        }
        writeAscii(out, "trailer\n<< /Size " + (totalObjects + 1) + " /Root 1 0 R >>\nstartxref\n" + xrefStart + "\n%%EOF\n");
        return out.toByteArray();
    }

    private void fillRect(float x, float yBottom, float w, float h, float r, float g, float b) {
        cur.append(String.format(Locale.ROOT, "q %.3f %.3f %.3f rg %.2f %.2f %.2f %.2f re f Q\n",
                r, g, b, x, yBottom, w, h));
    }

    private void strokeRect(float x, float yBottom, float w, float h, float r, float g, float b, float lw) {
        cur.append(String.format(Locale.ROOT, "q %.2f w %.3f %.3f %.3f RG %.2f %.2f %.2f %.2f re S Q\n",
                lw, r, g, b, x, yBottom, w, h));
    }

    private void drawLine(float x1, float y1, float x2, float y2, float r, float g, float b, float lw) {
        appendLine(cur, x1, y1, x2, y2, r, g, b, lw);
    }

    private static void appendLine(StringBuilder sb, float x1, float y1, float x2, float y2,
                                   float r, float g, float b, float lw) {
        sb.append(String.format(Locale.ROOT, "q %.2f w %.3f %.3f %.3f RG %.2f %.2f m %.2f %.2f l S Q\n",
                lw, r, g, b, x1, y1, x2, y2));
    }

    private void drawText(float x, float yBase, String font, float size, float r, float g, float b, String text) {
        appendText(cur, x, yBase, font, size, r, g, b, text);
    }

    private static void appendText(StringBuilder sb, float x, float yBase, String font, float size,
                                   float r, float g, float b, String text) {
        sb.append(String.format(Locale.ROOT, "BT /%s %.2f Tf %.3f %.3f %.3f rg %.2f %.2f Td (",
                font, size, r, g, b, x, yBase));
        sb.append(encodeWinAnsiLiteral(text));
        sb.append(") Tj ET\n");
    }

    static String normalizeText(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\u2192': sb.append("->"); break;
                case '\u2713': sb.append("[OK]"); break;
                case '\u2717': sb.append("[X]"); break;
                case '\u21BA': sb.append("[!]"); break;
                case '\u2026': sb.append("..."); break;
                case '\u2018': case '\u2019': sb.append('\''); break;
                case '\u201C': case '\u201D': sb.append('"'); break;
                case '\r': break;
                case '\t': sb.append("  "); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String encodeWinAnsiLiteral(String raw) {
        String s = normalizeText(raw);
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int code = toWinAnsiByte(c);
            if (code == '\\' || code == '(' || code == ')') {
                out.append('\\').append((char) code);
            } else if (code >= 32 && code <= 126) {
                out.append((char) code);
            } else if (code >= 128 && code <= 255) {
                out.append(String.format(Locale.ROOT, "\\%03o", code));
            } else {
                out.append(' ');
            }
        }
        return out.toString();
    }

    private static int toWinAnsiByte(char c) {
        if (c >= 32 && c <= 126) return c;
        if (c >= 160 && c <= 255) return c; // Latin-1 Supplement (incl. ° = 0xB0, · = 0xB7, ÅÄÖåäö)
        switch (c) {
            case '\u2022': return 0x95; // bullet
            case '\u2013': return 0x96; // en-dash
            case '\u2014': return 0x97; // em-dash
            default: return '?';
        }
    }

    private static List<String> wrapText(String raw, float maxWidthPt, float fontSize, boolean bold) {
        List<String> out = new ArrayList<>();
        String clean = normalizeText(raw);
        if (clean.isEmpty()) return out;
        // Conservative average glyph width for Helvetica / Helvetica-Bold
        float avgCharW = fontSize * (bold ? 0.56f : 0.52f);
        int maxChars = Math.max(8, (int) Math.floor(maxWidthPt / avgCharW));

        for (String para : clean.split("\n", -1)) {
            String trimmed = para.trim();
            if (trimmed.isEmpty()) {
                out.add("");
                continue;
            }
            String[] words = trimmed.split("\\s+");
            StringBuilder line = new StringBuilder();
            for (String w : words) {
                if (w.length() > maxChars) {
                    if (line.length() > 0) {
                        out.add(line.toString());
                        line.setLength(0);
                    }
                    for (int pos = 0; pos < w.length(); pos += maxChars) {
                        out.add(w.substring(pos, Math.min(w.length(), pos + maxChars)));
                    }
                    continue;
                }
                if (line.length() == 0) {
                    line.append(w);
                } else if (line.length() + 1 + w.length() <= maxChars) {
                    line.append(' ').append(w);
                } else {
                    out.add(line.toString());
                    line.setLength(0);
                    line.append(w);
                }
            }
            if (line.length() > 0) out.add(line.toString());
        }
        return out;
    }

    private static String safeUpper(String s) {
        return s == null ? "" : s.toUpperCase(Locale.ROOT);
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.ISO_8859_1);
        out.write(b, 0, b.length);
    }
}
