package app.asx.adaptercheck;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight zero-dependency sparkline chart rendered directly via Android Canvas (API 23+).
 * Used for live telemetry sensor tiles and the Battery/Cranking/Alternator voltage curve.
 */
final class SparklineView extends View {
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();
    private final Path fillPath = new Path();
    private final List<Double> points = new ArrayList<>();

    SparklineView(Context ctx, List<Double> values, int strokeColor, int guideColor) {
        super(ctx);
        float density = ctx.getResources().getDisplayMetrics().density;
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(Math.max(1.5f, 1.8f * density));
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setColor(strokeColor);

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor((strokeColor & 0x00FFFFFF) | 0x22000000);

        guidePaint.setStyle(Paint.Style.STROKE);
        guidePaint.setStrokeWidth(Math.max(1f, density));
        guidePaint.setColor((guideColor & 0x00FFFFFF) | 0x44000000);

        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(strokeColor);

        if (values != null) {
            for (Double d : values) {
                if (d != null && !d.isNaN() && !d.isInfinite()) {
                    points.add(d);
                }
            }
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 4 || h <= 4 || points.size() < 2) return;

        float padX = 4f;
        float padY = 5f;
        float plotW = w - padX * 2f;
        float plotH = h - padY * 2f;

        // Subtle horizontal baseline + midline
        canvas.drawLine(padX, padY + plotH * 0.5f, w - padX, padY + plotH * 0.5f, guidePaint);
        canvas.drawLine(padX, h - padY, w - padX, h - padY, guidePaint);

        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (Double d : points) {
            if (d == null || d.isNaN()) continue;
            if (d < min) min = d;
            if (d > max) max = d;
        }
        if (min == Double.POSITIVE_INFINITY) return;
        double span = max - min;
        if (span < 1e-6) {
            min -= 1.0;
            max += 1.0;
            span = 2.0;
        }

        linePath.reset();
        fillPath.reset();
        int n = points.size();
        float lastX = padX;
        float lastY = padY + plotH * 0.5f;
        for (int i = 0; i < n; i++) {
            double v = points.get(i);
            float x = padX + (plotW * i) / (float) (n - 1);
            float norm = (float) ((v - min) / span);
            float y = padY + plotH * (1f - norm);
            if (i == 0) {
                linePath.moveTo(x, y);
                fillPath.moveTo(x, h - padY);
                fillPath.lineTo(x, y);
            } else {
                linePath.lineTo(x, y);
                fillPath.lineTo(x, y);
            }
            lastX = x;
            lastY = y;
        }
        fillPath.lineTo(lastX, h - padY);
        fillPath.close();

        canvas.drawPath(fillPath, fillPaint);
        canvas.drawPath(linePath, linePaint);
        canvas.drawCircle(lastX, lastY, Math.max(2.5f, linePaint.getStrokeWidth() * 1.4f), dotPaint);
    }
}
