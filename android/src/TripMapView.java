package app.asx.adaptercheck;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

import java.util.*;

/**
 * Zero-dependency native Android Canvas view rendering a color-graded GPS Route Heatmap
 * with Start (A), Finish (B), alert pins, and color legend directly inside MainActivity.
 */
final class TripMapView extends View {
    private TripRecorder.TripSummary trip;
    private String metric = "Vehicle speed";
    private boolean darkTheme;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint segPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pinPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    TripMapView(Context ctx) {
        super(ctx);
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeCap(Paint.Cap.ROUND);
        segPaint.setStyle(Paint.Style.STROKE);
        segPaint.setStrokeCap(Paint.Cap.ROUND);
        gridPaint.setStyle(Paint.Style.STROKE);
    }

    void setData(TripRecorder.TripSummary trip, String metric, boolean darkTheme) {
        this.trip = trip;
        this.metric = (metric == null || metric.isEmpty()) ? "Vehicle speed" : metric;
        this.darkTheme = darkTheme;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float dp = getResources().getDisplayMetrics().density;
        bgPaint.setColor(darkTheme ? 0xFF102027 : 0xFFEBF3F6);
        canvas.drawRoundRect(0, 0, w, h, 12f * dp, 12f * dp, bgPaint);

        if (trip == null || !trip.hasGpsTrack()) {
            textPaint.setColor(darkTheme ? 0xFF9EB5BE : 0xFF546A76);
            textPaint.setTextSize(13f * dp);
            textPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("No GPS route points recorded", w * 0.5f, h * 0.5f, textPaint);
            return;
        }

        List<double[]> pts = new ArrayList<>();
        double minLat = Double.POSITIVE_INFINITY, maxLat = Double.NEGATIVE_INFINITY;
        double minLon = Double.POSITIVE_INFINITY, maxLon = Double.NEGATIVE_INFINITY;
        double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
        for (TripRecorder.Sample s : trip.samples) {
            if (s.gps == null || !s.gps.validCoords()) continue;
            Double mv = s.numeric(metric);
            double v = mv != null ? mv.doubleValue() : Double.NaN;
            pts.add(new double[]{s.gps.lat, s.gps.lon, v});
            if (s.gps.lat < minLat) minLat = s.gps.lat;
            if (s.gps.lat > maxLat) maxLat = s.gps.lat;
            if (s.gps.lon < minLon) minLon = s.gps.lon;
            if (s.gps.lon > maxLon) maxLon = s.gps.lon;
            if (mv != null && !Double.isNaN(v)) {
                if (v < minV) minV = v;
                if (v > maxV) maxV = v;
            }
        }
        if (pts.size() < 2) return;
        boolean hasMeasured = !Double.isInfinite(minV);
        if (!hasMeasured) { minV = 0.0; maxV = 1.0; }

        // Subtle grid
        gridPaint.setColor(darkTheme ? 0xFF1B333E : 0xFFD6E4EA);
        gridPaint.setStrokeWidth(1f * dp);
        float padT = 16f * dp, padB = 34f * dp, padX = 18f * dp;
        float plotW = w - (padX * 2f);
        float plotH = h - padT - padB;
        for (int g = 1; g <= 3; g++) {
            float gx = padX + (plotW * g / 4f);
            float gy = padT + (plotH * g / 4f);
            canvas.drawLine(gx, padT, gx, h - padB, gridPaint);
            canvas.drawLine(padX, gy, w - padX, gy, gridPaint);
        }

        double cosLat = Math.max(0.2, Math.cos(Math.toRadians((minLat + maxLat) * 0.5)));
        double spanLat = Math.max(0.0004, maxLat - minLat);
        double spanLon = Math.max(0.0004, (maxLon - minLon) * cosLat);
        double scale = Math.min(plotW / spanLon, plotH / spanLat);
        float offX = padX + (float) ((plotW - spanLon * scale) * 0.5);
        float offY = padT + (float) ((plotH - spanLat * scale) * 0.5);
        double vSpan = Math.max(1e-6, maxV - minV);

        outlinePaint.setColor(darkTheme ? 0x99000000 : 0xBBFFFFFF);
        outlinePaint.setStrokeWidth(6.5f * dp);
        segPaint.setStrokeWidth(4.0f * dp);
        int missingColor = darkTheme ? 0xFF6B828E : 0xFF8FA3AE;

        int step = Math.max(1, pts.size() / 450);
        float prevX = 0f, prevY = 0f;
        boolean hasPrev = false;
        int lastDrawnIdx = -1;
        for (int i = 0; i < pts.size(); i += step) {
            double[] p = pts.get(i);
            float px = offX + (float) (((p[1] - minLon) * cosLat) * scale);
            float py = offY + (float) ((maxLat - p[0]) * scale);
            if (hasPrev) {
                drawRouteSegment(canvas, prevX, prevY, px, py, p[2], hasMeasured, minV, vSpan, missingColor);
            }
            prevX = px;
            prevY = py;
            hasPrev = true;
            lastDrawnIdx = i;
        }
        // Always connect the closing segment to Finish pin B on >450-point trips (#117).
        int endIdx = pts.size() - 1;
        if (hasPrev && lastDrawnIdx < endIdx) {
            double[] pEnd = pts.get(endIdx);
            float exFinal = offX + (float) (((pEnd[1] - minLon) * cosLat) * scale);
            float eyFinal = offY + (float) ((maxLat - pEnd[0]) * scale);
            drawRouteSegment(canvas, prevX, prevY, exFinal, eyFinal, pEnd[2], hasMeasured, minV, vSpan, missingColor);
        }

        // Alert pins
        pinPaint.setStyle(Paint.Style.FILL);
        pinPaint.setColor(0xFFDC2626);
        for (TripRecorder.AlertEvent ae : trip.alertEvents) {
            if (!ae.hasGps) continue;
            float ax = offX + (float) (((ae.lon - minLon) * cosLat) * scale);
            float ay = offY + (float) ((maxLat - ae.lat) * scale);
            canvas.drawCircle(ax, ay, 4f * dp, pinPaint);
        }

        // Start (A) & End (B) pins
        double[] p0 = pts.get(0);
        double[] pN = pts.get(pts.size() - 1);
        float sx = offX + (float) (((p0[1] - minLon) * cosLat) * scale);
        float sy = offY + (float) ((maxLat - p0[0]) * scale);
        float ex = offX + (float) (((pN[1] - minLon) * cosLat) * scale);
        float ey = offY + (float) ((maxLat - pN[0]) * scale);
        drawBadgePin(canvas, sx, sy, 0xFF0A6E4C, "A", dp);
        drawBadgePin(canvas, ex, ey, 0xFFB91C1C, "B", dp);

        // Bottom legend strip
        float legY = h - 14f * dp;
        float legX = padX;
        float legW = 110f * dp;
        int swCount = 16;
        float sw = legW / swCount;
        for (int s = 0; s < swCount; s++) {
            float[] rgb = PdfReportWriter.heatColor((float) s / (swCount - 1));
            pinPaint.setColor(Color.rgb((int) (rgb[0] * 255), (int) (rgb[1] * 255), (int) (rgb[2] * 255)));
            canvas.drawRect(legX + s * sw, legY - 4f * dp, legX + (s + 1) * sw + 1f, legY + 3f * dp, pinPaint);
        }
        TripRecorder.ChannelStats cs = trip.channels.get(metric);
        String unit = (cs != null && !cs.unit.isEmpty()) ? (" " + cs.unit) : "";
        textPaint.setColor(darkTheme ? 0xFFB8CFD7 : 0xFF2E4752);
        textPaint.setTextSize(10.5f * dp);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(String.format(Locale.ROOT, "%.1f – %.1f%s", minV, maxV, unit),
                legX + legW + 8f * dp, legY + 3f * dp, textPaint);
        textPaint.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText("A=Start · B=End", w - padX, legY + 3f * dp, textPaint);
    }

    private void drawRouteSegment(Canvas canvas, float x1, float y1, float x2, float y2,
                                  double val, boolean hasMeasured, double minV, double vSpan, int missingColor) {
        if (!hasMeasured || Double.isNaN(val)) {
            segPaint.setColor(missingColor);
        } else {
            float t = (float) Math.max(0.0, Math.min(1.0, (val - minV) / vSpan));
            float[] rgb = PdfReportWriter.heatColor(t);
            segPaint.setColor(Color.rgb((int) (rgb[0] * 255), (int) (rgb[1] * 255), (int) (rgb[2] * 255)));
        }
        canvas.drawLine(x1, y1, x2, y2, outlinePaint);
        canvas.drawLine(x1, y1, x2, y2, segPaint);
    }

    private void drawBadgePin(Canvas c, float x, float y, int color, String label, float dp) {
        pinPaint.setColor(0xFFFFFFFF);
        c.drawCircle(x, y, 9.5f * dp, pinPaint);
        pinPaint.setColor(color);
        c.drawCircle(x, y, 8f * dp, pinPaint);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(9.5f * dp);
        textPaint.setTextAlign(Paint.Align.CENTER);
        c.drawText(label, x, y + 3.2f * dp, textPaint);
    }
}
