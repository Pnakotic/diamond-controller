package app.asx.adaptercheck;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Zero-dependency, pure-JVM PDF 1.4 vector report generator (A4 portrait, WinAnsi Helvetica/Courier).
 * Generates crisp, searchable, multi-page offline workshop PDFs on both JVM tests and Android API 23–35.
 */
final class PdfReportWriter {
    static final float PAGE_W = 595f;
    static final float PAGE_H = 842f;
    static final float MARGIN_X = 40f;
    static final float MARGIN_TOP = 42f;
    static final float MARGIN_BOTTOM = 48f;
    static final float CONTENT_W = PAGE_W - (MARGIN_X * 2f);
    private static final float MAX_USABLE_H = PAGE_H - MARGIN_TOP - MARGIN_BOTTOM;

    static final int TONE_AUTO = -1;
    static final int TONE_NONE = 0;
    static final int TONE_OK = 1;
    static final int TONE_WARN = 2;
    static final int TONE_CRITICAL = 3;
    static final int TONE_INFO = 4;
    static final int TONE_MUTED = 5;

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
        List<String> titleLines = wrapText(title, CONTENT_W - 28f, 16f, "F2");
        List<String> subLines = wrapText(subtitle, CONTENT_W - 28f, 9.5f, "F1");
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
        List<String> lines = wrapText(heading + ": " + body, CONTENT_W - 20f, 9.5f, "F2");
        if (lines.isEmpty()) return;
        int idx = 0;
        while (idx < lines.size()) {
            float avail = y - MARGIN_BOTTOM;
            float remH = 14f + ((lines.size() - idx) * 13f);
            if (idx == 0 && remH <= MAX_USABLE_H && remH + 8f > avail) {
                newPage();
                avail = y - MARGIN_BOTTOM;
            } else if (avail < 30f) {
                newPage();
                avail = y - MARGIN_BOTTOM;
            }
            int fit = Math.max(1, (int) Math.floor((avail - 16f) / 13f));
            int end = Math.min(lines.size(), idx + fit);
            float boxH = 14f + ((end - idx) * 13f);
            float bottomY = y - boxH;
            fillRect(MARGIN_X, bottomY, CONTENT_W, boxH, 0.996f, 0.953f, 0.780f);
            strokeRect(MARGIN_X, bottomY, CONTENT_W, boxH, 0.86f, 0.65f, 0.18f, 0.8f);
            float ty = y - 14f;
            for (int i = idx; i < end; i++) {
                drawText(MARGIN_X + 10f, ty, i == 0 ? "F2" : "F1", 9.5f, 0.54f, 0.29f, 0.0f, lines.get(i));
                ty -= 13f;
            }
            y = bottomY - (end >= lines.size() ? 10f : 4f);
            idx = end;
        }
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
        String font = bold ? "F2" : "F1";
        List<String> lines = wrapText(text, CONTENT_W, 9.5f, font);
        for (String line : lines) {
            ensureSpace(14f);
            drawText(MARGIN_X, y - 10f, font, 9.5f, r, g, b, line);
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
        List<String> keyLines = wrapText(key, keyW, 9f, "F2");
        List<String> valLines = wrapText(value == null || value.isEmpty() ? "—" : value, valW, 9f, "F1");
        int totalRows = Math.max(1, Math.max(keyLines.size(), valLines.size()));
        int start = 0;
        while (start < totalRows) {
            float avail = y - MARGIN_BOTTOM;
            int rem = totalRows - start;
            float remH = Math.max(16f, rem * 12.5f + 4f);
            if (start == 0 && remH <= MAX_USABLE_H && remH + 2f > avail) {
                newPage();
                avail = y - MARGIN_BOTTOM;
            } else if (avail < 20f) {
                newPage();
                avail = y - MARGIN_BOTTOM;
            }
            int fit = Math.max(1, (int) Math.floor((avail - 6f) / 12.5f));
            int end = Math.min(totalRows, start + fit);
            float chunkH = Math.max(16f, (end - start) * 12.5f + 4f);
            float ty = y - 11f;
            for (int i = start; i < end; i++) {
                float lineY = ty - ((i - start) * 12.5f);
                if (i < keyLines.size()) {
                    drawText(MARGIN_X + 4f, lineY, "F2", 9f, 0.28f, 0.37f, 0.42f, keyLines.get(i));
                }
                if (i < valLines.size()) {
                    drawText(MARGIN_X + keyW + 8f, lineY, "F1", 9f, 0.07f, 0.14f, 0.18f, valLines.get(i));
                }
            }
            y -= chunkH;
            if (end >= totalRows) {
                drawLine(MARGIN_X, y, MARGIN_X + CONTENT_W, y, 0.91f, 0.94f, 0.95f, 0.5f);
            }
            start = end;
        }
    }

    void drawTableRow(String[] cells, float[] widths, boolean header, boolean altRow) {
        int n = Math.min(cells.length, widths.length);
        int statusCol = (!header && (n == 3 || n == 4)) ? 2 : -1;
        drawTableRow(cells, widths, header, altRow, statusCol, TONE_AUTO);
    }

    void drawTableRow(String[] cells, float[] widths, boolean header, boolean altRow, int statusCol, int statusTone) {
        int n = Math.min(cells.length, widths.length);
        float fontSize = header ? 8.8f : 8.6f;
        String baseFont = header ? "F2" : "F1";
        List<List<String>> wrapped = new ArrayList<>(n);
        int maxLines = 1;
        for (int i = 0; i < n; i++) {
            String cellFont = (!header && i == statusCol) ? "F2" : baseFont;
            List<String> wl = wrapText(cells[i] == null ? "" : cells[i], Math.max(24f, widths[i] - 10f), fontSize, cellFont);
            if (wl.isEmpty()) wl.add("");
            wrapped.add(wl);
            if (wl.size() > maxLines) maxLines = wl.size();
        }

        int resolvedTone = TONE_NONE;
        if (!header && statusCol >= 0 && statusCol < n) {
            resolvedTone = statusTone != TONE_AUTO ? statusTone : inferStatusTone(cells[statusCol]);
        }

        int startLine = 0;
        while (startLine < maxLines) {
            float avail = y - MARGIN_BOTTOM;
            int remLines = maxLines - startLine;
            float remH = Math.max(17f, remLines * 11.5f + 6f);
            if (startLine == 0 && remH <= MAX_USABLE_H && remH + 2f > avail) {
                newPage();
                avail = y - MARGIN_BOTTOM;
            } else if (avail < 22f) {
                newPage();
                avail = y - MARGIN_BOTTOM;
            }
            int fitLines = Math.max(1, (int) Math.floor((avail - 8f) / 11.5f));
            int endLine = Math.min(maxLines, startLine + fitLines);
            float chunkH = Math.max(17f, (endLine - startLine) * 11.5f + 6f);
            float bottomY = y - chunkH;

            if (header) {
                fillRect(MARGIN_X, bottomY, CONTENT_W, chunkH, 0.92f, 0.95f, 0.96f);
            } else if (altRow) {
                fillRect(MARGIN_X, bottomY, CONTENT_W, chunkH, 0.975f, 0.985f, 0.990f);
            }

            float x = MARGIN_X;
            for (int i = 0; i < n; i++) {
                List<String> wl = wrapped.get(i);
                float ty = y - 11.5f;
                for (int li = startLine; li < endLine && li < wl.size(); li++) {
                    float r = header ? 0.16f : 0.07f;
                    float g = header ? 0.27f : 0.14f;
                    float b = header ? 0.32f : 0.18f;
                    String font = header ? "F2" : "F1";
                    if (!header && i == statusCol) {
                        if (resolvedTone == TONE_OK) { r = 0.04f; g = 0.36f; b = 0.27f; font = "F2"; }
                        else if (resolvedTone == TONE_CRITICAL) { r = 0.61f; g = 0.11f; b = 0.11f; font = "F2"; }
                        else if (resolvedTone == TONE_WARN) { r = 0.57f; g = 0.25f; b = 0.05f; font = "F2"; }
                        else if (resolvedTone == TONE_INFO) { r = 0.06f; g = 0.34f; b = 0.55f; font = "F2"; }
                        else if (resolvedTone == TONE_MUTED) { r = 0.42f; g = 0.49f; b = 0.54f; font = "F1"; }
                    }
                    drawText(x + 5f, ty - ((li - startLine) * 11.5f), font, fontSize, r, g, b, wl.get(li));
                }
                x += widths[i];
            }
            y = bottomY;
            if (endLine >= maxLines) {
                drawLine(MARGIN_X, y, MARGIN_X + CONTENT_W, y, header ? 0.78f : 0.90f, header ? 0.84f : 0.93f, header ? 0.86f : 0.94f, header ? 0.8f : 0.5f);
            }
            startLine = endLine;
        }
    }

    private static int inferStatusTone(String cell) {
        if (cell == null) return TONE_NONE;
        String up = cell.trim().toUpperCase(Locale.ROOT);
        if (up.isEmpty() || up.equals("—") || up.equals("-") || up.equals("UNAVAILABLE") || up.equals("NO DATA")) {
            return TONE_MUTED;
        }
        if (up.equals("OK") || up.equals("READY")) return TONE_OK;
        if (up.equals("FAULT") || up.contains("CRITICAL") || up.contains("OVERBOOST")
                || up.contains("OVERHEAT") || up.contains("OVERCHARG") || up.contains("LOW BATTERY")) {
            return TONE_CRITICAL;
        }
        if (up.equals("INCOMPLETE") || up.equals("WARNING") || up.equals("WARN")
                || up.contains("ERROR") || up.contains("PARTIAL") || up.contains("ALERT")
                || up.contains("MIL ON") || up.contains("HIGH ") || up.contains("LOW ")
                || up.contains("EGR ")) {
            return TONE_WARN;
        }
        if (up.contains("INFO") || up.contains("REGEN")) return TONE_INFO;
        return TONE_NONE;
    }

    void drawBullet(String text, float indent, boolean bold, float r, float g, float b) {
        if (text == null || text.trim().isEmpty()) return;
        float x = MARGIN_X + indent;
        String font = bold ? "F2" : "F1";
        List<String> lines = wrapText(text, CONTENT_W - indent - 14f, 8.8f, font);
        for (int i = 0; i < lines.size(); i++) {
            ensureSpace(13f);
            String prefix = i == 0 ? "• " : "  ";
            drawText(x, y - 10f, font, 8.8f, r, g, b, prefix + lines.get(i));
            y -= 12f;
        }
    }

    void drawMonoBlock(String text) {
        if (text == null || text.trim().isEmpty()) return;
        List<String> lines = wrapText(text, CONTENT_W - 14f, 8.5f, "F3");
        int idx = 0;
        while (idx < lines.size()) {
            float avail = y - MARGIN_BOTTOM;
            int rem = lines.size() - idx;
            float remH = 10f + (rem * 11.5f);
            if (idx == 0 && remH <= MAX_USABLE_H && remH + 4f > avail) {
                newPage();
                avail = y - MARGIN_BOTTOM;
            } else if (avail < 24f) {
                newPage();
                avail = y - MARGIN_BOTTOM;
            }
            int fit = Math.max(1, (int) Math.floor((avail - 12f) / 11.5f));
            int end = Math.min(lines.size(), idx + fit);
            float boxH = 10f + ((end - idx) * 11.5f);
            float bottomY = y - boxH;
            fillRect(MARGIN_X, bottomY, CONTENT_W, boxH, 0.95f, 0.97f, 0.98f);
            float ty = y - 12f;
            for (int i = idx; i < end; i++) {
                drawText(MARGIN_X + 7f, ty, "F3", 8.5f, 0.12f, 0.22f, 0.27f, lines.get(i));
                ty -= 11.5f;
            }
            y = bottomY - (end >= lines.size() ? 6f : 2f);
            idx = end;
        }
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

    static float measureTextPt(String s, float fontSize, String font) {
        if (s == null || s.isEmpty()) return 0f;
        if ("F3".equals(font)) {
            return s.length() * (fontSize * 0.60f);
        }
        boolean bold = "F2".equals(font);
        float em = 0f;
        for (int i = 0; i < s.length(); i++) {
            em += helveticaCharEm(s.charAt(i), bold);
        }
        // Small safety factor so proportional Helvetica/Helvetica-Bold never touches column edges.
        return em * fontSize * 1.03f;
    }

    private static float helveticaCharEm(char c, boolean bold) {
        if (c == ' ') return 0.28f;
        if (c == 'i' || c == 'l' || c == 'I' || c == 'j' || c == '!' || c == '|'
                || c == '.' || c == ',' || c == ':' || c == ';' || c == '\'' || c == '\u00B7') {
            return bold ? 0.30f : 0.28f;
        }
        if (c == 'f' || c == 'r' || c == 't' || c == '(' || c == ')' || c == '[' || c == ']' || c == '-') {
            return bold ? 0.37f : 0.34f;
        }
        if (c == 'M' || c == 'W') return bold ? 0.94f : 0.90f;
        if (c == 'm' || c == 'w') return bold ? 0.86f : 0.80f;
        if (c == '%' || c == '@' || c == '\u2014') return bold ? 0.98f : 0.94f;
        if (c == 'G' || c == 'O' || c == 'Q' || c == 'D' || c == 'H' || c == 'N' || c == 'U' || c == 'C') {
            return bold ? 0.78f : 0.74f;
        }
        if (c >= 'A' && c <= 'Z') return bold ? 0.72f : 0.68f;
        if ((c >= '0' && c <= '9') || c == '+' || c == '=' || c == '/' || c == '_' || c == '\u2013') {
            return bold ? 0.59f : 0.57f;
        }
        if (c == '&' || c == '#') return bold ? 0.74f : 0.68f;
        return bold ? 0.58f : 0.55f;
    }

    private static List<String> wrapText(String raw, float maxWidthPt, float fontSize, String font) {
        List<String> out = new ArrayList<>();
        String clean = normalizeText(raw);
        if (clean.isEmpty()) return out;
        float limit = Math.max(20f, maxWidthPt);

        for (String para : clean.split("\n", -1)) {
            String trimmed = para.trim();
            if (trimmed.isEmpty()) {
                out.add("");
                continue;
            }
            String[] words = trimmed.split("\\s+");
            StringBuilder line = new StringBuilder();
            for (String w : words) {
                if (measureTextPt(w, fontSize, font) > limit) {
                    if (line.length() > 0) {
                        out.add(line.toString());
                        line.setLength(0);
                    }
                    StringBuilder chunk = new StringBuilder();
                    for (int i = 0; i < w.length(); i++) {
                        char ch = w.charAt(i);
                        if (chunk.length() > 0 && measureTextPt(chunk.toString() + ch, fontSize, font) > limit) {
                            out.add(chunk.toString());
                            chunk.setLength(0);
                        }
                        chunk.append(ch);
                    }
                    if (chunk.length() > 0) out.add(chunk.toString());
                    continue;
                }
                if (line.length() == 0) {
                    line.append(w);
                } else {
                    String candidate = line.toString() + " " + w;
                    if (measureTextPt(candidate, fontSize, font) <= limit) {
                        line.append(' ').append(w);
                    } else {
                        out.add(line.toString());
                        line.setLength(0);
                        line.append(w);
                    }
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
