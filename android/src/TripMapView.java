package app.asx.adaptercheck;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

import java.util.*;

/**
 * Zero-dependency native Android Canvas view rendering a color-graded GPS Route Heatmap
 * with optional opt-in OpenStreetMap road map tiles, proportional scale bar, Start (A),
 * Finish (B), alert pins, and color legend directly inside MainActivity.
 */
final class TripMapView extends View {
    private TripRecorder.TripSummary trip;
    private String metric = "Vehicle speed";
    private boolean darkTheme;
    private boolean showRoadMap;
    private boolean hasTileFailures;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tilePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint segPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pinPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final RectF frameRect = new RectF();
    private final RectF tileDst = new RectF();
    private final RectF pillRect = new RectF();
    private final Runnable invalidateSelf = new Runnable() {
        @Override public void run() { invalidate(); }
    };

    TripMapView(Context ctx) {
        super(ctx);
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeCap(Paint.Cap.ROUND);
        segPaint.setStyle(Paint.Style.STROKE);
        segPaint.setStrokeCap(Paint.Cap.ROUND);
        gridPaint.setStyle(Paint.Style.STROKE);
        setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (showRoadMap && hasTileFailures) {
                    hasTileFailures = false;
                    OsmTileCache.clearFailureBackoff();
                    invalidate();
                }
            }
        });
    }

    @Override protected void onDetachedFromWindow() {
        OsmTileCache.cancelListenersForOwner(this);
        super.onDetachedFromWindow();
    }

    void setData(TripRecorder.TripSummary trip, String metric, boolean darkTheme) {
        setData(trip, metric, darkTheme, false);
    }

    void setData(TripRecorder.TripSummary trip, String metric, boolean darkTheme, boolean showRoadMap) {
        this.trip = trip;
        this.metric = (metric == null || metric.isEmpty()) ? "Vehicle speed" : metric;
        this.darkTheme = darkTheme;
        this.showRoadMap = showRoadMap;
        this.hasTileFailures = false;
        if (!showRoadMap) {
            OsmTileCache.cancelListenersForOwner(this);
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float dp = getResources().getDisplayMetrics().density;
        float radius = 12f * dp;
        frameRect.set(0f, 0f, w, h);
        bgPaint.setColor(darkTheme ? 0xFF102027 : 0xFFEBF3F6);
        canvas.drawRoundRect(frameRect, radius, radius, bgPaint);

        if (trip == null || !trip.hasGpsTrack()) {
            textPaint.setColor(darkTheme ? 0xFF9EB5BE : 0xFF546A76);
            textPaint.setTextSize(13f * dp);
            textPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("No GPS route points recorded", w * 0.5f, h * 0.5f, textPaint);
            return;
        }

        List<double[]> pts = new ArrayList<>();
        double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
        for (TripRecorder.Sample s : trip.samples) {
            if (s.gps == null || !s.gps.validCoords()) continue;
            Double mv = s.numeric(metric);
            double v = mv != null ? mv.doubleValue() : Double.NaN;
            pts.add(new double[]{s.gps.lat, s.gps.lon, v});
            if (mv != null && !Double.isNaN(v)) {
                if (v < minV) minV = v;
                if (v > maxV) maxV = v;
            }
        }
        if (pts.size() < 2) return;
        boolean hasMeasured = !Double.isInfinite(minV);
        if (!hasMeasured) { minV = 0.0; maxV = 1.0; }

        float legendStripH = 30f * dp;
        float mapH = Math.max(60f * dp, h - legendStripH);
        float padPx = 22f * dp;
        // Fit route independently of tile budget (#143) with date-line shortest-arc unwrapping (#150).
        MapProjection.Viewport vp = MapProjection.Viewport.fitRoute(pts, w, mapH, padPx, 20);

        int saveCount = canvas.save();
        clipPath.reset();
        clipPath.addRoundRect(frameRect, radius, radius, Path.Direction.CW);
        canvas.clipPath(clipPath);

        int tilesLoaded = 0;
        int tilesPending = 0;
        int tilesFailed = 0;
        int tilesTotal = 0;
        if (showRoadMap) {
            float tileDrawPx = (float) vp.tileDrawSizePx();
            for (int tx = vp.tileX0; tx <= vp.tileX1; tx++) {
                for (int ty = vp.tileY0; ty <= vp.tileY1; ty++) {
                    tilesTotal++;
                    OsmTileCache.TileResult res = OsmTileCache.getTileOrFetch(
                            getContext(), vp.tileZoom, tx, ty, this, invalidateSelf);
                    if (res.status == TileCacheCore.RequestStatus.HIT
                            && res.bitmap != null && !res.bitmap.isRecycled()) {
                        float left = (float) vp.tileLeftPx(tx);
                        float top = (float) vp.tileTopPx(ty);
                        tileDst.set(left, top, left + tileDrawPx, top + tileDrawPx);
                        canvas.drawBitmap(res.bitmap, null, tileDst, tilePaint);
                        tilesLoaded++;
                    } else if (res.status == TileCacheCore.RequestStatus.LOADING) {
                        tilesPending++;
                    } else if (res.status == TileCacheCore.RequestStatus.FAILED) {
                        tilesFailed++;
                    }
                }
            }
            if (tilesLoaded > 0) {
                // Soften road map slightly so colored telemetry heatmap segments pop cleanly.
                bgPaint.setColor(darkTheme ? 0x550B1A22 : 0x22FFFFFF);
                canvas.drawRect(0f, 0f, w, mapH, bgPaint);
            }
        }
        hasTileFailures = showRoadMap && tilesPending == 0 && tilesFailed > 0;

        if (!showRoadMap || tilesLoaded == 0) {
            // Subtle offline vector grid
            gridPaint.setColor(darkTheme ? 0xFF1B333E : 0xFFD6E4EA);
            gridPaint.setStrokeWidth(1f * dp);
            for (int g = 1; g <= 3; g++) {
                float gx = w * g / 4f;
                float gy = mapH * g / 4f;
                canvas.drawLine(gx, 0f, gx, mapH, gridPaint);
                canvas.drawLine(0f, gy, w, gy, gridPaint);
            }
        }

        double vSpan = Math.max(1e-6, maxV - minV);
        outlinePaint.setColor(darkTheme ? 0xCC061318 : 0xDDFFFFFF);
        outlinePaint.setStrokeWidth(7.0f * dp);
        segPaint.setStrokeWidth(4.2f * dp);
        int missingColor = darkTheme ? 0xFF6B828E : 0xFF8FA3AE;

        int step = Math.max(1, pts.size() / 450);
        float prevX = 0f, prevY = 0f;
        boolean hasPrev = false;
        int lastDrawnIdx = -1;
        for (int i = 0; i < pts.size(); i += step) {
            double[] p = pts.get(i);
            float px = (float) vp.projectX(p[1]);
            float py = (float) vp.projectY(p[0]);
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
            float exFinal = (float) vp.projectX(pEnd[1]);
            float eyFinal = (float) vp.projectY(pEnd[0]);
            drawRouteSegment(canvas, prevX, prevY, exFinal, eyFinal, pEnd[2], hasMeasured, minV, vSpan, missingColor);
        }

        // Alert pins
        pinPaint.setStyle(Paint.Style.FILL);
        pinPaint.setColor(0xFFDC2626);
        for (TripRecorder.AlertEvent ae : trip.alertEvents) {
            if (!ae.hasGps) continue;
            float ax = (float) vp.projectX(ae.lon);
            float ay = (float) vp.projectY(ae.lat);
            canvas.drawCircle(ax, ay, 4f * dp, pinPaint);
        }

        // Start (A) & End (B) pins
        double[] p0 = pts.get(0);
        double[] pN = pts.get(pts.size() - 1);
        drawBadgePin(canvas, (float) vp.projectX(p0[1]), (float) vp.projectY(p0[0]), 0xFF0A6E4C, "A", dp);
        drawBadgePin(canvas, (float) vp.projectX(pN[1]), (float) vp.projectY(pN[0]), 0xFFB91C1C, "B", dp);

        // Top-left attribution / loading / retry badge when OSM road map is enabled (#145, #149)
        if (showRoadMap && tilesTotal > 0) {
            String badge;
            if (tilesPending > 0) {
                badge = tilesLoaded == 0
                        ? "Loading OSM road map…"
                        : "© OpenStreetMap contributors (ODbL) · loading…";
            } else if (tilesFailed > 0) {
                badge = tilesLoaded == 0
                        ? "OSM tiles unavailable — tap to retry"
                        : "© OpenStreetMap contributors (ODbL) · tap to retry";
            } else {
                badge = "© OpenStreetMap contributors (ODbL)";
            }
            textPaint.setTextSize(9.5f * dp);
            textPaint.setTextAlign(Paint.Align.LEFT);
            float tw = textPaint.measureText(badge);
            pillRect.set(8f * dp, 8f * dp, Math.min(w - 8f * dp, 18f * dp + tw), 24f * dp);
            bgPaint.setColor(darkTheme ? 0xCC0D2129 : 0xDDFFFFFF);
            canvas.drawRoundRect(pillRect, 6f * dp, 6f * dp, bgPaint);
            textPaint.setColor(hasTileFailures
                    ? (darkTheme ? 0xFFFCD34D : 0xFF92400E)
                    : (darkTheme ? 0xFFCDE1E8 : 0xFF28424D));
            canvas.drawText(badge, 13f * dp, 19.5f * dp, textPaint);
        }

        // Proportional metric scale bar at bottom-right of map area
        drawScaleBar(canvas, vp, w - 10f * dp, mapH - 10f * dp, dp);

        // Solid legend strip at bottom so text is always crisp over street tiles
        bgPaint.setColor(darkTheme ? 0xF0102027 : 0xF4EEF5F8);
        canvas.drawRect(0f, mapH, w, h, bgPaint);
        gridPaint.setColor(darkTheme ? 0xFF243F4C : 0xFFCDE0E7);
        gridPaint.setStrokeWidth(1f * dp);
        canvas.drawLine(0f, mapH, w, mapH, gridPaint);

        float legY = mapH + legendStripH * 0.56f;
        float legX = 12f * dp;
        float legW = 92f * dp;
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
        textPaint.setTextSize(10f * dp);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(String.format(Locale.ROOT, "%.1f–%.1f%s", minV, maxV, unit),
                legX + legW + 6f * dp, legY + 3f * dp, textPaint);
        textPaint.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText("A=Start · B=End", w - 12f * dp, legY + 3f * dp, textPaint);

        canvas.restoreToCount(saveCount);
    }

    private void drawScaleBar(Canvas c, MapProjection.Viewport vp, float rightX, float baseY, float dp) {
        double mPerPx = vp.metersPerPx();
        double targetM = mPerPx * (72.0 * dp);
        double[] steps = {10, 20, 25, 50, 100, 200, 250, 500, 1000, 2000, 5000, 10000, 20000, 50000};
        double chosenM = steps[0];
        for (double s : steps) {
            if (s <= targetM * 1.45) chosenM = s;
            else break;
        }
        float barPx = (float) (chosenM / Math.max(1e-6, mPerPx));
        if (barPx < 28f * dp) {
            barPx = 28f * dp;
            chosenM = barPx * mPerPx;
        } else if (barPx > 110f * dp) {
            barPx = 110f * dp;
            chosenM = barPx * mPerPx;
        }
        String label = chosenM >= 1000.0
                ? String.format(Locale.ROOT, "%.1f km", chosenM / 1000.0)
                : String.format(Locale.ROOT, "%.0f m", chosenM);
        textPaint.setTextSize(9f * dp);
        textPaint.setTextAlign(Paint.Align.RIGHT);
        float tw = textPaint.measureText(label);
        float totalW = barPx + tw + 14f * dp;
        pillRect.set(rightX - totalW, baseY - 14f * dp, rightX, baseY + 2f * dp);
        bgPaint.setColor(darkTheme ? 0xCC0D2129 : 0xDDFFFFFF);
        c.drawRoundRect(pillRect, 5f * dp, 5f * dp, bgPaint);

        float x1 = rightX - tw - 10f * dp - barPx;
        float x2 = x1 + barPx;
        float y = baseY - 5f * dp;
        gridPaint.setColor(darkTheme ? 0xFFCDE1E8 : 0xFF28424D);
        gridPaint.setStrokeWidth(1.5f * dp);
        c.drawLine(x1, y, x2, y, gridPaint);
        c.drawLine(x1, y - 3f * dp, x1, y + 3f * dp, gridPaint);
        c.drawLine(x2, y - 3f * dp, x2, y + 3f * dp, gridPaint);
        textPaint.setColor(darkTheme ? 0xFFCDE1E8 : 0xFF28424D);
        c.drawText(label, rightX - 5f * dp, baseY - 2f * dp, textPaint);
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
