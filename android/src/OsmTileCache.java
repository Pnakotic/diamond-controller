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
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Zero-dependency OpenStreetMap PNG tile fetcher & bounded memory/disk LRU cache.
 * Strictly opt-in: no network requests are ever made unless the user enables the road map overlay.
 */
final class OsmTileCache {
    private static final String USER_AGENT =
            "DiamondController/" + InspectionReport.APP_VERSION
                    + " (+https://github.com/Pnakotic/diamond-controller)";
    private static final String TILE_DIR_NAME = "osm_tiles";
    private static final int MAX_MEM_TILES = 64;
    private static final int MAX_DISK_TILES = 300;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 6000;
    private static final int MAX_TILE_BYTES = 512 * 1024;
    private static final long RETRY_BACKOFF_MS = 30_000L;

    private static final Object LOCK = new Object();
    private static final LinkedHashMap<String, Bitmap> MEM =
            new LinkedHashMap<String, Bitmap>(MAX_MEM_TILES + 8, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
                    return size() > MAX_MEM_TILES;
                }
            };
    private static final Set<String> IN_FLIGHT = new HashSet<>();
    private static final Map<String, Long> FAILED_AT = new LinkedHashMap<>();
    private static final ExecutorService EXEC = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private OsmTileCache() {}

    static String keyFor(int z, int x, int y) {
        return z + "_" + x + "_" + y;
    }

    /**
     * Returns a cached tile immediately if available in memory (or fast disk decode);
     * otherwise schedules an async HTTPS fetch from tile.openstreetmap.org and invokes
     * onReady on the main thread when complete.
     */
    static Bitmap getTileOrFetch(Context ctx, final int z, final int rawX, final int y, final Runnable onReady) {
        if (ctx == null || z < MapProjection.MIN_ZOOM || z > MapProjection.MAX_ZOOM) return null;
        int maxT = 1 << z;
        if (y < 0 || y >= maxT) return null;
        final int x = MapProjection.wrapTileX(rawX, z);
        final String key = keyFor(z, x, y);
        final File cacheDir = ctx.getApplicationContext().getCacheDir();

        synchronized (LOCK) {
            Bitmap mem = MEM.get(key);
            if (mem != null && !mem.isRecycled()) return mem;
            if (IN_FLIGHT.contains(key)) return null;
            Long failTs = FAILED_AT.get(key);
            if (failTs != null && (System.currentTimeMillis() - failTs.longValue()) < RETRY_BACKOFF_MS) {
                return null;
            }
            IN_FLIGHT.add(key);
        }

        EXEC.execute(new Runnable() {
            @Override public void run() {
                Bitmap bmp = null;
                try {
                    bmp = loadOrDownloadTile(cacheDir, z, x, y, true);
                } finally {
                    synchronized (LOCK) {
                        IN_FLIGHT.remove(key);
                        if (bmp != null) {
                            MEM.put(key, bmp);
                            FAILED_AT.remove(key);
                        } else {
                            FAILED_AT.put(key, Long.valueOf(System.currentTimeMillis()));
                        }
                    }
                }
                if (bmp != null && onReady != null) {
                    MAIN.post(onReady);
                }
            }
        });
        return null;
    }

    /**
     * Builds a composite JPEG background map matching the trip's GPS bounding box for embedding
     * inside exported Vector PDF reports (runs on a background thread; falls back to null if offline).
     */
    static PdfReportWriter.MapBackgroundImage buildPdfMapImage(Context ctx,
                                                               TripRecorder.TripSummary trip,
                                                               boolean fetchMissing) {
        if (ctx == null || trip == null || !trip.hasGpsTrack()) return null;
        double minLat = Double.POSITIVE_INFINITY, maxLat = Double.NEGATIVE_INFINITY;
        double minLon = Double.POSITIVE_INFINITY, maxLon = Double.NEGATIVE_INFINITY;
        int count = 0;
        for (TripRecorder.Sample s : trip.samples) {
            if (s.gps == null || !s.gps.validCoords()) continue;
            if (s.gps.lat < minLat) minLat = s.gps.lat;
            if (s.gps.lat > maxLat) maxLat = s.gps.lat;
            if (s.gps.lon < minLon) minLon = s.gps.lon;
            if (s.gps.lon > maxLon) maxLon = s.gps.lon;
            count++;
        }
        if (count < 2) return null;

        // Match PdfReportWriter.drawRouteHeatmap aspect ratio (CONTENT_W ~= 511pt, map plot height = 186pt -> 1022 x 372 px at 2x).
        final int outW = 1022;
        final int outH = 372;
        MapProjection.Viewport vp = MapProjection.Viewport.fit(minLat, maxLat, minLon, maxLon, outW, outH, 32.0, 24);
        File cacheDir = ctx.getApplicationContext().getCacheDir();

        Bitmap composite = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(composite);
        c.drawColor(0xFFEEF4F6);

        int drawn = 0;
        Paint tilePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        for (int tx = vp.tileX0; tx <= vp.tileX1; tx++) {
            int wx = MapProjection.wrapTileX(tx, vp.zoom);
            for (int ty = vp.tileY0; ty <= vp.tileY1; ty++) {
                Bitmap tile = loadOrDownloadTile(cacheDir, vp.zoom, wx, ty, fetchMissing);
                if (tile != null) {
                    int left = (int) Math.round(vp.tileLeftPx(tx));
                    int top = (int) Math.round(vp.tileTopPx(ty));
                    c.drawBitmap(tile, null,
                            new Rect(left, top, left + MapProjection.TILE_SIZE, top + MapProjection.TILE_SIZE),
                            tilePaint);
                    drawn++;
                }
            }
        }
        if (drawn == 0) {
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

    private static Bitmap loadOrDownloadTile(File cacheDir, int z, int x, int y, boolean allowNetwork) {
        String key = keyFor(z, x, y);
        synchronized (LOCK) {
            Bitmap mem = MEM.get(key);
            if (mem != null && !mem.isRecycled()) return mem;
        }
        File tileDir = new File(cacheDir, TILE_DIR_NAME);
        File diskFile = new File(tileDir, key + ".png");
        if (diskFile.isFile() && diskFile.length() > 100 && diskFile.length() <= MAX_TILE_BYTES) {
            Bitmap decoded = BitmapFactory.decodeFile(diskFile.getAbsolutePath());
            if (decoded != null) {
                diskFile.setLastModified(System.currentTimeMillis());
                synchronized (LOCK) {
                    MEM.put(key, decoded);
                }
                return decoded;
            }
            diskFile.delete();
        }
        if (!allowNetwork) return null;

        HttpURLConnection conn = null;
        try {
            String urlStr = String.format(Locale.ROOT, "https://tile.openstreetmap.org/%d/%d/%d.png", z, x, y);
            conn = (HttpURLConnection) URI.create(urlStr).toURL().openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "image/png,image/*;q=0.8");
            if (conn.getResponseCode() != 200) return null;

            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                byte[] chunk = new byte[4096];
                int n;
                while ((n = in.read(chunk)) != -1) {
                    if (buf.size() + n > MAX_TILE_BYTES) return null;
                    buf.write(chunk, 0, n);
                }
            }
            byte[] png = buf.toByteArray();
            Bitmap decoded = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (decoded == null) return null;

            writeDiskTileAtomic(tileDir, diskFile, png);
            synchronized (LOCK) {
                MEM.put(key, decoded);
            }
            return decoded;
        } catch (IOException | RuntimeException e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void writeDiskTileAtomic(File tileDir, File dest, byte[] png) {
        try {
            if (!tileDir.exists() && !tileDir.mkdirs()) return;
            File tmp = new File(tileDir, "." + dest.getName() + "." + System.nanoTime() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(png);
                fos.flush();
            }
            if (!tmp.renameTo(dest)) {
                tmp.delete();
                return;
            }
            pruneDiskCacheIfNeeded(tileDir);
        } catch (IOException | RuntimeException ignored) {}
    }

    private static void pruneDiskCacheIfNeeded(File tileDir) {
        File[] files = tileDir.listFiles();
        if (files == null || files.length <= MAX_DISK_TILES) return;
        Arrays.sort(files, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        int toRemove = files.length - (MAX_DISK_TILES * 3 / 4);
        for (int i = 0; i < toRemove; i++) {
            files[i].delete();
        }
    }
}
