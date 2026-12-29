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

    static final class MapBackgroundImage {
        final byte[] jpegBytes;
        final int widthPx;
        final int heightPx;
        final MapProjection.Viewport viewport;

        MapBackgroundImage(byte[] jpegBytes, int widthPx, int heightPx, MapProjection.Viewport viewport) {
            this.jpegBytes = jpegBytes;
            this.widthPx = widthPx;
            this.heightPx = heightPx;
            this.viewport = viewport;
        }

        boolean isValid() {
            return jpegBytes != null && jpegBytes.length > 0 && widthPx > 0 && heightPx > 0 && viewport != null;
        }
    }

    private final List<StringBuilder> pages = new ArrayList<>();
    private final List<MapBackgroundImage> images = new ArrayList<>();
    private StringBuilder cur;
    private float y;

    PdfReportWriter() {
        newPage();
    }

    private String registerImage(MapBackgroundImage img) {
        for (int i = 0; i < images.size(); i++) {
            if (images.get(i) == img) return "/Im" + (i + 1);
        }
        images.add(img);
        return "/Im" + images.size();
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

    /**
     * Draws a color-graded vector GPS route heatmap inside an A4 bordered map frame
     * with Start (A), Finish (B), optional alert pins, North indicator, scale bar, and color legend.
     * Each entry in pts is {lat, lon, metricVal}.
     */
    void drawRouteHeatmap(String title, List<double[]> pts, double minVal, double maxVal,
                          String unit, List<double[]> alertPins) {
        drawRouteHeatmap(title, pts, minVal, maxVal, unit, alertPins, null);
    }

    private static boolean isFinite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    void drawRouteHeatmap(String title, List<double[]> pts, double minVal, double maxVal,
                          String unit, List<double[]> alertPins, MapBackgroundImage bgMap) {
        if (pts == null || pts.size() < 2) return;
        List<double[]> validPts = new ArrayList<>(pts.size());
        for (double[] p : pts) {
            if (p != null && p.length >= 3 && isFinite(p[0]) && isFinite(p[1])) {
                validPts.add(p);
            }
        }
        if (validPts.size() < 2) return;
        if (!isFinite(minVal) || !isFinite(maxVal)) {
            minVal = 0.0;
            maxVal = 1.0;
        }
        float boxH = 220f;
        ensureSpace(boxH + 28f);
        drawSubHeader(title);

        float bottomY = y - boxH;
        float padB = 34f;
        float mapAreaH = boxH - padB;
        boolean hasBgMap = bgMap != null && bgMap.isValid();

        fillRect(MARGIN_X, bottomY, CONTENT_W, boxH, 0.965f, 0.980f, 0.985f);

        MapProjection.Bounds bounds = MapProjection.computeBounds(validPts);
        double minLat = bounds.minLat, maxLat = bounds.maxLat;
        double minLon = bounds.minLon, maxLon = bounds.maxLon;
        double centerLon = bounds.centerLon;
        double midLat = (minLat + maxLat) * 0.5;
        double cosLat = Math.max(0.2, Math.cos(Math.toRadians(midLat)));
        double spanLat = Math.max(0.0005, maxLat - minLat);
        double spanLonCorr = Math.max(0.0005, (maxLon - minLon) * cosLat);

        float padL = 16f, padR = 16f, padT = 16f;
        float plotW = CONTENT_W - padL - padR;
        float plotH = boxH - padT - padB;
        double scale = Math.min(plotW / spanLonCorr, plotH / spanLat);
        double drawW = spanLonCorr * scale;
        double drawH = spanLat * scale;
        float offX = MARGIN_X + padL + (float) ((plotW - drawW) * 0.5);
        float offY = bottomY + padB + (float) ((plotH - drawH) * 0.5);

        if (hasBgMap) {
            String imgName = registerImage(bgMap);
            cur.append(String.format(Locale.ROOT, "q %.2f 0 0 %.2f %.2f %.2f cm %s Do Q\n",
                    CONTENT_W, mapAreaH, MARGIN_X, bottomY + padB, imgName));
            drawLine(MARGIN_X, bottomY + padB, MARGIN_X + CONTENT_W, bottomY + padB, 0.78f, 0.85f, 0.88f, 0.7f);
        } else {
            // Subtle grid lines inside map frame
            for (int g = 1; g <= 3; g++) {
                float gx = MARGIN_X + (CONTENT_W * g / 4f);
                float gy = bottomY + padB + (plotH * g / 4f);
                drawLine(gx, bottomY + padB, gx, y - 4f, 0.90f, 0.93f, 0.94f, 0.4f);
                drawLine(MARGIN_X + 4f, gy, MARGIN_X + CONTENT_W - 4f, gy, 0.90f, 0.93f, 0.94f, 0.4f);
            }
        }
        strokeRect(MARGIN_X, bottomY, CONTENT_W, boxH, 0.78f, 0.85f, 0.88f, 0.8f);

        // Downsample to <= 500 segments for crisp compact vector PDF; draw missing-metric segments in grey (#227)
        int step = Math.max(1, validPts.size() / 500);
        double valSpan = Math.max(1e-6, maxVal - minVal);
        final float[] neutralGrey = {0.56f, 0.64f, 0.68f};
        float prevX = 0f, prevY = 0f;
        boolean hasPrev = false;
        for (int i = 0; i < validPts.size(); i += step) {
            double[] p = validPts.get(i);
            double uLon = MapProjection.nearestLon(p[1], centerLon);
            float px = hasBgMap
                    ? projectBgX(bgMap.viewport, p[1])
                    : offX + (float) (((uLon - minLon) * cosLat) * scale);
            float py = hasBgMap
                    ? projectBgY(bgMap.viewport, p[0], bottomY + padB, mapAreaH)
                    : offY + (float) ((p[0] - minLat) * scale);
            if (hasPrev) {
                float[] rgb = isFinite(p[2])
                        ? heatColor((float) Math.max(0.0, Math.min(1.0, (p[2] - minVal) / valSpan)))
                        : neutralGrey;
                if (hasBgMap) {
                    cur.append(String.format(Locale.ROOT, "q 4.00 w 1 J 1 1 1 RG %.2f %.2f m %.2f %.2f l S Q\n",
                            prevX, prevY, px, py));
                }
                cur.append(String.format(Locale.ROOT, "q 2.40 w 1 J %.3f %.3f %.3f RG %.2f %.2f m %.2f %.2f l S Q\n",
                        rgb[0], rgb[1], rgb[2], prevX, prevY, px, py));
            }
            prevX = px;
            prevY = py;
            hasPrev = true;
        }
        // Ensure last point connects
        double[] lastPt = validPts.get(validPts.size() - 1);
        double lastULon = MapProjection.nearestLon(lastPt[1], centerLon);
        float lastX = hasBgMap
                ? projectBgX(bgMap.viewport, lastPt[1])
                : offX + (float) (((lastULon - minLon) * cosLat) * scale);
        float lastY = hasBgMap
                ? projectBgY(bgMap.viewport, lastPt[0], bottomY + padB, mapAreaH)
                : offY + (float) ((lastPt[0] - minLat) * scale);
        if (hasPrev && (Math.abs(lastX - prevX) > 0.2f || Math.abs(lastY - prevY) > 0.2f)) {
            float[] rgb = isFinite(lastPt[2])
                    ? heatColor((float) Math.max(0.0, Math.min(1.0, (lastPt[2] - minVal) / valSpan)))
                    : neutralGrey;
            if (hasBgMap) {
                cur.append(String.format(Locale.ROOT, "q 4.00 w 1 J 1 1 1 RG %.2f %.2f m %.2f %.2f l S Q\n",
                        prevX, prevY, lastX, lastY));
            }
            cur.append(String.format(Locale.ROOT, "q 2.40 w 1 J %.3f %.3f %.3f RG %.2f %.2f m %.2f %.2f l S Q\n",
                    rgb[0], rgb[1], rgb[2], prevX, prevY, lastX, lastY));
        }

        // Alert pins (small amber/red squares)
        if (alertPins != null) {
            int maxPins = Math.min(alertPins.size(), 30);
            for (int i = 0; i < maxPins; i++) {
                double[] ap = alertPins.get(i);
                if (ap == null || ap.length < 2 || !isFinite(ap[0]) || !isFinite(ap[1])) continue;
                double apULon = MapProjection.nearestLon(ap[1], centerLon);
                float ax = hasBgMap
                        ? projectBgX(bgMap.viewport, ap[1])
                        : offX + (float) (((apULon - minLon) * cosLat) * scale);
                float ay = hasBgMap
                        ? projectBgY(bgMap.viewport, ap[0], bottomY + padB, mapAreaH)
                        : offY + (float) ((ap[0] - minLat) * scale);
                if (ax >= MARGIN_X + 4f && ax <= MARGIN_X + CONTENT_W - 4f && ay >= bottomY + padB && ay <= y - 4f) {
                    fillRect(ax - 2.5f, ay - 2.5f, 5f, 5f, 0.78f, 0.14f, 0.14f);
                }
            }
        }

        // Start (A, green) & End (B, crimson) markers
        double[] firstPt = validPts.get(0);
        double firstULon = MapProjection.nearestLon(firstPt[1], centerLon);
        float startX = hasBgMap
                ? projectBgX(bgMap.viewport, firstPt[1])
                : offX + (float) (((firstULon - minLon) * cosLat) * scale);
        float startY = hasBgMap
                ? projectBgY(bgMap.viewport, firstPt[0], bottomY + padB, mapAreaH)
                : offY + (float) ((firstPt[0] - minLat) * scale);
        fillRect(startX - 5f, startY - 5f, 10f, 10f, 0.05f, 0.45f, 0.30f);
        drawText(startX - 2.6f, startY - 2.6f, "F2", 7.2f, 1f, 1f, 1f, "A");
        fillRect(lastX - 5f, lastY - 5f, 10f, 10f, 0.68f, 0.12f, 0.12f);
        drawText(lastX - 2.6f, lastY - 2.6f, "F2", 7.2f, 1f, 1f, 1f, "B");

        // North indicator (top-right inside frame) & OSM license attribution (#149)
        float nx = MARGIN_X + CONTENT_W - 18f;
        float ny = y - 16f;
        if (hasBgMap) {
            fillRect(nx - 8f, ny - 12f, 16f, 22f, 0.98f, 0.99f, 0.99f);
            String attr = "Map (c) OpenStreetMap contributors (ODbL) - https://www.openstreetmap.org/copyright";
            float attrW = Math.min(CONTENT_W - 38f, measureTextPt(attr, 6.8f, "F1") + 8f);
            fillRect(MARGIN_X + 6f, y - 17f, attrW, 12f, 0.98f, 0.99f, 0.99f);
            drawText(MARGIN_X + 9f, y - 13.5f, "F1", 6.8f, 0.18f, 0.28f, 0.34f, attr);
        }
        drawText(nx - 2.5f, ny, "F2", 8f, 0.25f, 0.35f, 0.40f, "N");
        drawLine(nx, ny - 10f, nx, ny - 2f, 0.25f, 0.35f, 0.40f, 0.9f);

        // Legend bar + scale info in bottom strip
        float legY = bottomY + 10f;
        float legX = MARGIN_X + 12f;
        float legW = 140f;
        int swatches = 20;
        float sw = legW / swatches;
        for (int s = 0; s < swatches; s++) {
            float[] rgb = heatColor((float) s / (swatches - 1));
            fillRect(legX + s * sw, legY, sw + 0.4f, 6f, rgb[0], rgb[1], rgb[2]);
        }
        String u = (unit == null || unit.isEmpty()) ? "" : (" " + unit);
        drawText(legX, legY + 9f, "F1", 7.5f, 0.25f, 0.35f, 0.40f,
                String.format(Locale.ROOT, "%.1f%s", minVal, u));
        drawText(legX + legW - 34f, legY + 9f, "F1", 7.5f, 0.25f, 0.35f, 0.40f,
                String.format(Locale.ROOT, "%.1f%s", maxVal, u));

        // Proportionally accurate metric scale bar on bottom-right (#116)
        float refPlotW = hasBgMap ? CONTENT_W : plotW;
        double widthMeters = hasBgMap
                ? (bgMap.viewport.metersPerPx() * bgMap.viewport.widthPx)
                : ((plotW / scale) * 111320.0);
        double targetMeters = widthMeters * 0.14;
        double[] niceSteps = {5, 10, 20, 25, 50, 100, 200, 250, 500, 1000, 2000, 2500, 5000, 10000, 20000, 50000, 100000};
        double barMeters = niceSteps[0];
        for (double cand : niceSteps) {
            if (cand <= targetMeters * 1.45) barMeters = cand;
            else break;
        }
        float barW = (float) (refPlotW * (barMeters / Math.max(1.0, widthMeters)));
        if (barW < 24f) {
            barW = 24f;
            barMeters = widthMeters * (barW / refPlotW);
        } else if (barW > 90f) {
            barW = 90f;
            barMeters = widthMeters * (barW / refPlotW);
        }
        String scaleTxt = barMeters >= 1000.0
                ? String.format(Locale.ROOT, "~%.1f km", barMeters / 1000.0)
                : String.format(Locale.ROOT, "~%.0f m", barMeters);
        float txtW = measureTextPt(scaleTxt, 7.5f, "F1");
        float sbX = MARGIN_X + CONTENT_W - 12f - txtW - 6f - barW;
        drawLine(sbX, legY + 3f, sbX + barW, legY + 3f, 0.20f, 0.30f, 0.35f, 1.2f);
        drawLine(sbX, legY, sbX, legY + 6f, 0.20f, 0.30f, 0.35f, 1.0f);
        drawLine(sbX + barW, legY, sbX + barW, legY + 6f, 0.20f, 0.30f, 0.35f, 1.0f);
        drawText(sbX + barW + 6f, legY + 1f, "F1", 7.5f, 0.25f, 0.35f, 0.40f, scaleTxt);
        drawText(MARGIN_X + 168f, legY + 2f, "F1", 7.5f, 0.35f, 0.43f, 0.48f, "A=Start   B=Finish");

        y = bottomY - 10f;
    }

    private static float projectBgX(MapProjection.Viewport vp, double lon) {
        double frac = vp.projectX(lon) / Math.max(1.0, vp.widthPx);
        double clamped = Math.max(0.01, Math.min(0.99, frac));
        return MARGIN_X + (float) (clamped * CONTENT_W);
    }

    private static float projectBgY(MapProjection.Viewport vp, double lat, float mapBottomY, float mapAreaH) {
        double frac = vp.projectY(lat) / Math.max(1.0, vp.heightPx);
        double clamped = Math.max(0.02, Math.min(0.98, frac));
        return (mapBottomY + mapAreaH) - (float) (clamped * mapAreaH);
    }

    /**
     * Draws a crisp vector time-series line chart inside an A4 frame.
     * Each entry in series is {elapsedSec, value}.
     */
    void drawLineChart(String title, String unit, List<double[]> series, double durationSec,
                       float r, float g, float b, String statsText) {
        if (series == null || series.size() < 2) return;
        List<double[]> valid = new ArrayList<>(series.size());
        for (double[] pt : series) {
            if (pt != null && pt.length >= 2 && isFinite(pt[0]) && isFinite(pt[1])) {
                valid.add(pt);
            }
        }
        if (valid.size() < 2) return;
        float boxH = 112f;
        ensureSpace(boxH + 22f);

        float bottomY = y - boxH;
        fillRect(MARGIN_X, bottomY, CONTENT_W, boxH, 0.985f, 0.992f, 0.995f);
        strokeRect(MARGIN_X, bottomY, CONTENT_W, boxH, 0.82f, 0.88f, 0.90f, 0.7f);

        drawText(MARGIN_X + 8f, y - 12f, "F2", 8.8f, 0.08f, 0.22f, 0.26f, title);
        if (statsText != null && !statsText.isEmpty()) {
            float stW = measureTextPt(statsText, 7.8f, "F1");
            drawText(Math.max(MARGIN_X + 180f, MARGIN_X + CONTENT_W - stW - 8f), y - 12f,
                    "F1", 7.8f, 0.32f, 0.41f, 0.46f, statsText);
        }

        double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
        double maxT = Math.max(1.0, isFinite(durationSec) ? durationSec : 1.0);
        for (double[] pt : valid) {
            if (pt[1] < minV) minV = pt[1];
            if (pt[1] > maxV) maxV = pt[1];
            if (pt[0] > maxT) maxT = pt[0];
        }
        if (Math.abs(maxV - minV) < 1e-4) {
            minV -= 1.0;
            maxV += 1.0;
        }

        float plotX = MARGIN_X + 44f;
        float plotY = bottomY + 18f;
        float plotW = CONTENT_W - 54f;
        float plotH = boxH - 36f;

        // Horizontal gridlines & Y-axis ticks (min, mid, max)
        for (int gi = 0; gi <= 2; gi++) {
            float gy = plotY + (plotH * gi / 2f);
            drawLine(plotX, gy, plotX + plotW, gy, 0.88f, 0.92f, 0.94f, 0.5f);
            double vTick = minV + ((maxV - minV) * gi / 2.0);
            String lbl = Math.abs(vTick) >= 100 ? String.format(Locale.ROOT, "%.0f", vTick)
                    : String.format(Locale.ROOT, "%.1f", vTick);
            drawText(MARGIN_X + 6f, gy - 2.5f, "F1", 7.2f, 0.35f, 0.44f, 0.49f, lbl);
        }

        // X-axis labels (0, mid, end)
        drawText(plotX, bottomY + 6f, "F1", 7.2f, 0.38f, 0.46f, 0.50f, "0m");
        drawText(plotX + plotW * 0.47f, bottomY + 6f, "F1", 7.2f, 0.38f, 0.46f, 0.50f,
                TripRecorder.formatDuration((long) (maxT * 500.0)));
        String endLbl = TripRecorder.formatDuration((long) (maxT * 1000.0));
        float endW = measureTextPt(endLbl, 7.2f, "F1");
        drawText(plotX + plotW - endW, bottomY + 6f, "F1", 7.2f, 0.38f, 0.46f, 0.50f, endLbl);

        // Vector polyline (downsampled to <= 450 points)
        int step = Math.max(1, valid.size() / 450);
        StringBuilder path = new StringBuilder();
        boolean first = true;
        for (int i = 0; i < valid.size(); i += step) {
            double[] pt = valid.get(i);
            float px = plotX + (float) ((pt[0] / maxT) * plotW);
            float py = plotY + (float) (((pt[1] - minV) / (maxV - minV)) * plotH);
            path.append(String.format(Locale.ROOT, "%.2f %.2f %s ", px, py, first ? "m" : "l"));
            first = false;
        }
        double[] last = valid.get(valid.size() - 1);
        float lx = plotX + (float) ((last[0] / maxT) * plotW);
        float ly = plotY + (float) (((last[1] - minV) / (maxV - minV)) * plotH);
        path.append(String.format(Locale.ROOT, "%.2f %.2f l", lx, ly));
        cur.append(String.format(Locale.ROOT, "q 1.35 w 1 J %.3f %.3f %.3f RG %s S Q\n", r, g, b, path));

        y = bottomY - 8f;
    }

    /**
     * Draws a compact horizontal distribution bar list (e.g. Speed zones or RPM bands).
     */
    void drawHorizontalBars(String title, String[] labels, long[] valuesMs, float[][] colors) {
        long total = 0L;
        for (long v : valuesMs) total += Math.max(0L, v);
        if (total <= 0L) return;
        float rowH = 16f;
        float needed = 20f + labels.length * rowH + 8f;
        ensureSpace(needed);
        drawSubHeader(title);

        float labelW = 130f;
        float pctW = 95f;
        float barW = CONTENT_W - labelW - pctW - 12f;
        for (int i = 0; i < labels.length; i++) {
            float pct = (float) Math.max(0L, valuesMs[i]) / (float) total;
            float barY = y - 11f;
            drawText(MARGIN_X + 4f, barY, "F1", 8.4f, 0.14f, 0.24f, 0.28f, labels[i]);
            fillRect(MARGIN_X + labelW, barY - 1f, barW, 8f, 0.92f, 0.95f, 0.96f);
            float fillW = Math.max(pct > 0.005f ? 2f : 0f, barW * pct);
            float[] c = (colors != null && i < colors.length) ? colors[i] : new float[]{0.06f, 0.45f, 0.42f};
            if (fillW > 0f) {
                fillRect(MARGIN_X + labelW, barY - 1f, fillW, 8f, c[0], c[1], c[2]);
            }
            String rightTxt = String.format(Locale.ROOT, "%.0f%% (%s)", pct * 100f, TripRecorder.formatDuration(valuesMs[i]));
            drawText(MARGIN_X + labelW + barW + 8f, barY, "F1", 8.0f, 0.30f, 0.39f, 0.44f, rightTxt);
            y -= rowH;
        }
        y -= 6f;
    }

    /** Maps normalized heat value t in [0..1] to blue -> teal/green -> amber -> crimson RGB floats. */
    static float[] heatColor(float t) {
        float c = Math.max(0f, Math.min(1f, t));
        if (c < 0.33f) {
            float u = c / 0.33f;
            return new float[]{0.12f * (1f - u) + 0.06f * u, 0.44f * (1f - u) + 0.62f * u, 0.85f * (1f - u) + 0.42f * u};
        } else if (c < 0.67f) {
            float u = (c - 0.33f) / 0.34f;
            return new float[]{0.06f * (1f - u) + 0.92f * u, 0.62f * (1f - u) + 0.60f * u, 0.42f * (1f - u) + 0.08f * u};
        } else {
            float u = (c - 0.67f) / 0.33f;
            return new float[]{0.92f * (1f - u) + 0.82f * u, 0.60f * (1f - u) + 0.14f * u, 0.08f * (1f - u) + 0.14f * u};
        }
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
        // For image j (0..M-1): imgObj = 6 + 2*N + j
        int firstImageId = 6 + (pageCount * 2);
        int totalObjects = 5 + (pageCount * 2) + images.size();
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pageCount; i++) {
            if (i > 0) kids.append(' ');
            kids.append(7 + (2 * i)).append(" 0 R");
        }
        StringBuilder xobjRes = new StringBuilder();
        if (!images.isEmpty()) {
            xobjRes.append(" /XObject <<");
            for (int j = 0; j < images.size(); j++) {
                xobjRes.append(" /Im").append(j + 1).append(' ').append(firstImageId + j).append(" 0 R");
            }
            xobjRes.append(" >>");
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
                    + "/Resources << /Font << /F1 3 0 R /F2 4 0 R /F3 5 0 R >>" + xobjRes + " >> "
                    + "/Contents " + contentId + " 0 R >>\nendobj\n");
        }

        for (int j = 0; j < images.size(); j++) {
            int imgId = firstImageId + j;
            MapBackgroundImage img = images.get(j);
            offsets.add(out.size());
            writeAscii(out, imgId + " 0 obj\n<< /Type /XObject /Subtype /Image "
                    + "/Width " + img.widthPx + " /Height " + img.heightPx
                    + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length "
                    + img.jpegBytes.length + " >>\nstream\n");
            out.write(img.jpegBytes, 0, img.jpegBytes.length);
            writeAscii(out, "\nendstream\nendobj\n");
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
