package app.asx.adaptercheck;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Android Bitmap wrapper over pure-JVM {@link TileCacheCore} (#143, #144, #145, #146, #148, #150).
 * Strictly opt-in: no network requests are ever made unless the user enables the road map overlay.
 */
final class OsmTileCache {
    private static final int MAX_MEM_TILES = 64;
    // #193: Minimum monotonic cooldown before revalidating an immediately-expired tile from onDraw().
    private static final long MIN_MEM_REVALIDATE_COOLDOWN_MS = 5_000L;

    private static final class MemEntry {
        final Bitmap bitmap;
        final long storedAtMs;
        final long expiresAtMs;
        final long minNextFetchMonoMs;

        MemEntry(Bitmap bitmap, long storedAtMs, long expiresAtMs, long minNextFetchMonoMs) {
            this.bitmap = bitmap;
            this.storedAtMs = storedAtMs;
            this.expiresAtMs = expiresAtMs;
            this.minNextFetchMonoMs = minNextFetchMonoMs;
        }
    }

    static final class TileResult {
        final TileCacheCore.RequestStatus status;
        final Bitmap bitmap;

        TileResult(TileCacheCore.RequestStatus status, Bitmap bitmap) {
            this.status = status;
            this.bitmap = bitmap;
        }
    }

    private static final Object MEM_LOCK = new Object();
    private static final LinkedHashMap<String, MemEntry> MEM =
            new LinkedHashMap<String, MemEntry>(MAX_MEM_TILES + 8, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, MemEntry> eldest) {
                    return size() > MAX_MEM_TILES;
                }
            };
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private OsmTileCache() {}

    static String keyFor(int z, int x, int y) {
        return TileCacheCore.keyFor(z, x, y);
    }

    static void setRoadMapEnabled(boolean enabled) {
        TileCacheCore.shared().setRoadMapEnabled(enabled);
    }

    static boolean isRoadMapEnabled() {
        return TileCacheCore.shared().isRoadMapEnabled();
    }

    static void cancelListenersForOwner(Object owner) {
        TileCacheCore.shared().cancelListenersForOwner(owner);
    }

    static void clearFailureBackoff() {
        TileCacheCore.shared().clearFailureBackoff();
    }

    /**
     * Returns a fresh memory-cached tile immediately if available; otherwise coordinates an async
     * disk/HTTPS load through {@link TileCacheCore} with multi-listener fan-out, owner detach
     * cleanup, and completion callbacks on both success and failure (#144, #145, #148, #193, #194).
     */
    static TileResult getTileOrFetch(Context ctx, final int z, final int rawX, final int y,
                                     final Object owner, final Runnable onUpdate) {
        if (ctx == null || z < MapProjection.MIN_ZOOM || z > MapProjection.MAX_ZOOM) {
            return new TileResult(TileCacheCore.RequestStatus.FAILED, null);
        }
        int maxT = 1 << z;
        if (y < 0 || y >= maxT) return new TileResult(TileCacheCore.RequestStatus.FAILED, null);
        final TileCacheCore core = TileCacheCore.shared();
        if (!core.isRoadMapEnabled()) {
            return new TileResult(TileCacheCore.RequestStatus.DISABLED, null);
        }
        final int x = MapProjection.wrapTileX(rawX, z);
        final String key = keyFor(z, x, y);
        final long nowMs = core.nowMs();
        final long monoMs = core.monoMs();

        synchronized (MEM_LOCK) {
            MemEntry entry = MEM.get(key);
            if (entry != null && entry.bitmap != null && !entry.bitmap.isRecycled()
                    && (nowMs < entry.expiresAtMs || monoMs < entry.minNextFetchMonoMs)) {
                return new TileResult(TileCacheCore.RequestStatus.HIT, entry.bitmap);
            }
        }

        final File cacheDir = ctx.getApplicationContext().getCacheDir();
        TileCacheCore.AsyncLookup lookup = core.requestAsync(cacheDir, z, x, y, owner,
                new TileCacheCore.TileCallback() {
                    @Override public void onTileComplete(String k, boolean success, TileCacheCore.TileData data) {
                        if (success && data != null && data.bytes != null) {
                            // #194: Skip redundant decode if another listener already cached this exact tile payload.
                            boolean alreadyCached = false;
                            synchronized (MEM_LOCK) {
                                MemEntry existing = MEM.get(k);
                                if (existing != null && existing.bitmap != null && !existing.bitmap.isRecycled()
                                        && existing.storedAtMs == data.storedAtMs
                                        && existing.expiresAtMs == data.expiresAtMs) {
                                    alreadyCached = true;
                                }
                            }
                            if (!alreadyCached) {
                                Bitmap decoded = BitmapFactory.decodeByteArray(data.bytes, 0, data.bytes.length);
                                if (decoded != null) {
                                    long cooldownUntil = core.monoMs() + MIN_MEM_REVALIDATE_COOLDOWN_MS;
                                    synchronized (MEM_LOCK) {
                                        MEM.put(k, new MemEntry(decoded, data.storedAtMs, data.expiresAtMs, cooldownUntil));
                                    }
                                } else {
                                    // #193: Remove corrupt disk tile and record failure backoff so onDraw() never spins.
                                    core.invalidateCorruptDiskTile(cacheDir, k);
                                }
                            }
                        }
                        if (onUpdate != null) {
                            MAIN.post(onUpdate);
                        }
                    }
                });
        return new TileResult(lookup.status, null);
    }

    /**
     * Builds a composite JPEG background map matching the trip's GPS route for embedding inside
     * exported Vector PDF reports (runs on a background thread; falls back to null if offline,
     * opted out, or deadline exceeded). Shares in-flight dedup, failure backoff, date-line
     * unwrapping, and tileZoom upscaling with the interactive map (#143, #144, #146, #148, #150, #226).
     */
    static PdfReportWriter.MapBackgroundImage buildPdfMapImage(Context ctx,
                                                               TripRecorder.TripSummary trip,
                                                               boolean fetchMissing) {
        if (ctx == null || trip == null || !trip.hasGpsTrack()) return null;
        TileCacheCore core = TileCacheCore.shared();
        if (fetchMissing && !core.isRoadMapEnabled()) return null;

        List<double[]> pts = new ArrayList<>();
        for (TripRecorder.Sample s : trip.samples) {
            if (s.gps == null || !s.gps.validCoords()) continue;
            pts.add(new double[]{s.gps.lat, s.gps.lon});
        }
        if (pts.size() < 2) return null;

        // #226: Match PdfReportWriter.drawRouteHeatmap exact aspect ratio (CONTENT_W = 515pt, height = 186pt -> 1030 x 372 px at 2x).
        final int outW = Math.round(PdfReportWriter.CONTENT_W * 2f);
        final int outH = 372;
        MapProjection.Viewport vp = MapProjection.Viewport.fitRoute(pts, outW, outH, 32.0, 24);
        File cacheDir = ctx.getApplicationContext().getCacheDir();
        long deadlineMono = core.monoMs() + TileCacheCore.DEFAULT_PDF_EXPORT_DEADLINE_MS;

        Bitmap composite = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(composite);
        c.drawColor(0xFFEEF4F6);

        int drawn = 0;
        int tileDrawPx = (int) Math.round(vp.tileDrawSizePx());
        Paint tilePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        for (int tx = vp.tileX0; tx <= vp.tileX1; tx++) {
            int wx = MapProjection.wrapTileX(tx, vp.tileZoom);
            for (int ty = vp.tileY0; ty <= vp.tileY1; ty++) {
                if (fetchMissing && !core.isRoadMapEnabled()) {
                    composite.recycle();
                    return null;
                }
                Bitmap tile = loadOrFetchBitmapSync(core, cacheDir, vp.tileZoom, wx, ty, fetchMissing, deadlineMono);
                if (tile != null) {
                    int left = (int) Math.round(vp.tileLeftPx(tx));
                    int top = (int) Math.round(vp.tileTopPx(ty));
                    c.drawBitmap(tile, null,
                            new Rect(left, top, left + tileDrawPx, top + tileDrawPx),
                            tilePaint);
                    drawn++;
                }
            }
        }
        if (drawn == 0 || (fetchMissing && !core.isRoadMapEnabled())) {
            composite.recycle();
            return null;
        }
        // Subtle 14% light wash so colored route heatmaps pop crisply on printed paper.
        c.drawColor(0x24FFFFFF);

        ByteArrayOutputStream jpegOut = new ByteArrayOutputStream();
        boolean ok = composite.compress(Bitmap.CompressFormat.JPEG, 82, jpegOut);
        composite.recycle();
        if (!ok || jpegOut.size() < 200) return null;
        return new PdfReportWriter.MapBackgroundImage(jpegOut.toByteArray(), outW, outH, vp);
    }

    private static Bitmap loadOrFetchBitmapSync(TileCacheCore core, File cacheDir, int z, int x, int y,
                                                boolean allowNetwork, long deadlineMono) {
        String key = keyFor(z, x, y);
        long nowMs = core.nowMs();
        long monoMs = core.monoMs();
        synchronized (MEM_LOCK) {
            MemEntry entry = MEM.get(key);
            if (entry != null && entry.bitmap != null && !entry.bitmap.isRecycled()
                    && (nowMs < entry.expiresAtMs || monoMs < entry.minNextFetchMonoMs)) {
                return entry.bitmap;
            }
        }
        TileCacheCore.TileData data = core.fetchTileSync(cacheDir, z, x, y, allowNetwork, deadlineMono);
        if (data == null || data.bytes == null) return null;
        Bitmap decoded = BitmapFactory.decodeByteArray(data.bytes, 0, data.bytes.length);
        if (decoded == null) {
            core.invalidateCorruptDiskTile(cacheDir, key);
            return null;
        }
        long cooldownUntil = core.monoMs() + MIN_MEM_REVALIDATE_COOLDOWN_MS;
        synchronized (MEM_LOCK) {
            MEM.put(key, new MemEntry(decoded, data.storedAtMs, data.expiresAtMs, cooldownUntil));
        }
        return decoded;
    }
}
