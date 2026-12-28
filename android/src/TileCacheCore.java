package app.asx.adaptercheck;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Pure-JVM OpenStreetMap tile cache & HTTP fetch coordinator (#144, #145, #146, #148).
 *
 * Design guarantees:
 *  - Strictly opt-in: disabling road maps cancels queued worker tasks and rechecks the active
 *    preference immediately before opening any HTTP connection in both async view fetches and
 *    synchronous PDF export loops (#144).
 *  - Multi-listener per-tile fan-out with owner-scoped detach cleanup and completion callbacks on
 *    both success and failure (#145).
 *  - Shared IN_FLIGHT deduplication and FAILED_AT retry backoff across async view fetches and
 *    synchronous PDF exports, plus an overall export deadline clamping per-tile timeouts (#146).
 *  - HTTP freshness metadata (Cache-Control / Expires) and conditional validators (ETag /
 *    Last-Modified) stored in sidecar .meta files separately from access history, with 7-day
 *    fallback retention, 304 Not Modified revalidation, and expired-first bounded disk pruning (#148).
 */
final class TileCacheCore {
    static final String USER_AGENT =
            "DiamondController/" + InspectionReport.APP_VERSION
                    + " (+https://github.com/Pnakotic/diamond-controller)";
    static final String TILE_DIR_NAME = "osm_tiles";
    static final int DEFAULT_MAX_DISK_TILES = 600;
    static final long DEFAULT_MAX_DISK_BYTES = 16L * 1024L * 1024L;
    static final long DEFAULT_FALLBACK_TTL_MS = 7L * 24L * 3600L * 1000L;
    static final long DEFAULT_RETRY_BACKOFF_MS = 30_000L;
    static final long DEFAULT_PDF_EXPORT_DEADLINE_MS = 10_000L;
    static final int CONNECT_TIMEOUT_MS = 5000;
    static final int READ_TIMEOUT_MS = 6000;
    static final int MAX_TILE_BYTES = 512 * 1024;
    static final int MIN_TILE_BYTES = 16;

    interface Clock {
        long nowMs();
        long monoMs();
    }

    static final Clock SYSTEM_CLOCK = new Clock() {
        @Override public long nowMs() { return System.currentTimeMillis(); }
        @Override public long monoMs() { return System.nanoTime() / 1_000_000L; }
    };

    static final class FetchResponse {
        final int statusCode;
        final byte[] body;
        final String cacheControl;
        final String expiresHeader;
        final String etag;
        final String lastModified;

        FetchResponse(int statusCode, byte[] body, String cacheControl, String expiresHeader,
                      String etag, String lastModified) {
            this.statusCode = statusCode;
            this.body = body;
            this.cacheControl = cacheControl == null ? "" : cacheControl;
            this.expiresHeader = expiresHeader == null ? "" : expiresHeader;
            this.etag = etag == null ? "" : etag;
            this.lastModified = lastModified == null ? "" : lastModified;
        }
    }

    interface TileFetcher {
        FetchResponse fetch(int z, int x, int y, String etag, String lastModified,
                            int connectTimeoutMs, int readTimeoutMs) throws IOException;
    }

    interface TileCallback {
        void onTileComplete(String key, boolean success, TileData data);
    }

    enum RequestStatus {
        HIT,
        LOADING,
        FAILED,
        DISABLED
    }

    static final class TileData {
        final byte[] bytes;
        final long storedAtMs;
        final long expiresAtMs;
        final String etag;
        final String lastModified;

        TileData(byte[] bytes, long storedAtMs, long expiresAtMs, String etag, String lastModified) {
            this.bytes = bytes;
            this.storedAtMs = storedAtMs;
            this.expiresAtMs = expiresAtMs;
            this.etag = etag == null ? "" : etag;
            this.lastModified = lastModified == null ? "" : lastModified;
        }

        boolean isFresh(long nowMs) {
            return nowMs < expiresAtMs;
        }
    }

    static final class TileMeta {
        final long storedAtMs;
        final long expiresAtMs;
        final String etag;
        final String lastModified;

        TileMeta(long storedAtMs, long expiresAtMs, String etag, String lastModified) {
            this.storedAtMs = storedAtMs;
            this.expiresAtMs = expiresAtMs;
            this.etag = etag == null ? "" : etag;
            this.lastModified = lastModified == null ? "" : lastModified;
        }
    }

    static final class AsyncLookup {
        final RequestStatus status;
        final TileData data;

        AsyncLookup(RequestStatus status, TileData data) {
            this.status = status;
            this.data = data;
        }
    }

    private static final class ListenerReg {
        final Object owner;
        final TileCallback callback;

        ListenerReg(Object owner, TileCallback callback) {
            this.owner = owner;
            this.callback = callback;
        }
    }

    private static final class InFlightEntry {
        final String key;
        final long generation;
        final CountDownLatch done = new CountDownLatch(1);
        final List<ListenerReg> listeners = new ArrayList<>();
        volatile Future<?> future;
        volatile boolean started;
        volatile boolean cancelled;
        volatile TileData result;

        InFlightEntry(String key, long generation) {
            this.key = key;
            this.generation = generation;
        }

        void addListener(Object owner, TileCallback cb) {
            if (cb == null) return;
            for (ListenerReg r : listeners) {
                if (r.owner == owner && r.callback == cb) return;
            }
            listeners.add(new ListenerReg(owner, cb));
        }

        void finish(TileData data) {
            this.result = data;
            this.done.countDown();
        }
    }

    static final TileFetcher DEFAULT_FETCHER = new TileFetcher() {
        @Override
        public FetchResponse fetch(int z, int x, int y, String etag, String lastModified,
                                   int connectTimeoutMs, int readTimeoutMs) throws IOException {
            HttpURLConnection conn = null;
            try {
                String urlStr = String.format(Locale.ROOT, "https://tile.openstreetmap.org/%d/%d/%d.png", z, x, y);
                conn = (HttpURLConnection) URI.create(urlStr).toURL().openConnection();
                conn.setConnectTimeout(Math.max(100, connectTimeoutMs));
                conn.setReadTimeout(Math.max(100, readTimeoutMs));
                conn.setRequestProperty("User-Agent", USER_AGENT);
                conn.setRequestProperty("Accept", "image/png,image/*;q=0.8");
                if (etag != null && !etag.isEmpty()) {
                    conn.setRequestProperty("If-None-Match", etag);
                }
                if (lastModified != null && !lastModified.isEmpty()) {
                    conn.setRequestProperty("If-Modified-Since", lastModified);
                }
                int code = conn.getResponseCode();
                String cc = conn.getHeaderField("Cache-Control");
                String exp = conn.getHeaderField("Expires");
                String respEtag = conn.getHeaderField("ETag");
                String respLm = conn.getHeaderField("Last-Modified");
                if (code == 304) {
                    return new FetchResponse(304, null, cc, exp, respEtag, respLm);
                }
                if (code != 200) {
                    return new FetchResponse(code, null, cc, exp, respEtag, respLm);
                }
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                try (InputStream in = conn.getInputStream()) {
                    byte[] chunk = new byte[4096];
                    int n;
                    while ((n = in.read(chunk)) != -1) {
                        if (buf.size() + n > MAX_TILE_BYTES) {
                            return new FetchResponse(413, null, cc, exp, respEtag, respLm);
                        }
                        buf.write(chunk, 0, n);
                    }
                }
                return new FetchResponse(200, buf.toByteArray(), cc, exp, respEtag, respLm);
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
    };

    private static final TileCacheCore SHARED = new TileCacheCore(
            DEFAULT_FETCHER, SYSTEM_CLOCK, Executors.newFixedThreadPool(2),
            DEFAULT_MAX_DISK_TILES, DEFAULT_MAX_DISK_BYTES,
            DEFAULT_FALLBACK_TTL_MS, DEFAULT_RETRY_BACKOFF_MS);

    static TileCacheCore shared() { return SHARED; }

    private final Object lock = new Object();
    private final TileFetcher fetcher;
    private final Clock clock;
    private final ExecutorService executor;
    private final int maxDiskTiles;
    private final long maxDiskBytes;
    private final long fallbackTtlMs;
    private final long retryBackoffMs;

    private final Map<String, InFlightEntry> inFlight = new HashMap<>();
    private final Map<String, Long> failedAtMono = new LinkedHashMap<>();
    // Access history tracked separately from HTTP expiry metadata (#148).
    private final LinkedHashMap<String, Long> accessHistoryMono = new LinkedHashMap<>(256, 0.75f, true);
    private volatile boolean roadMapEnabled = false;
    private long optOutGeneration = 0L;

    TileCacheCore(TileFetcher fetcher, Clock clock, ExecutorService executor,
                  int maxDiskTiles, long maxDiskBytes, long fallbackTtlMs, long retryBackoffMs) {
        this.fetcher = fetcher != null ? fetcher : DEFAULT_FETCHER;
        this.clock = clock != null ? clock : SYSTEM_CLOCK;
        this.executor = executor != null ? executor : Executors.newFixedThreadPool(2);
        this.maxDiskTiles = Math.max(1, maxDiskTiles);
        this.maxDiskBytes = Math.max(4096L, maxDiskBytes);
        this.fallbackTtlMs = Math.max(1000L, fallbackTtlMs);
        this.retryBackoffMs = Math.max(0L, retryBackoffMs);
    }

    static String keyFor(int z, int x, int y) {
        return z + "_" + x + "_" + y;
    }

    long monoMs() {
        return clock.monoMs();
    }

    long nowMs() {
        return clock.nowMs();
    }

    boolean isRoadMapEnabled() {
        return roadMapEnabled;
    }

    /**
     * Enables or disables external OpenStreetMap tile requests (#144).
     * Switching road maps off immediately cancels queued worker tasks, increments the opt-out
     * generation so running loops abort before opening any new connection, and releases waiters.
     */
    void setRoadMapEnabled(boolean enabled) {
        List<ListenerReg> toNotify = null;
        List<String> notifyKeys = null;
        synchronized (lock) {
            if (this.roadMapEnabled == enabled) return;
            this.roadMapEnabled = enabled;
            if (!enabled) {
                optOutGeneration++;
                Iterator<Map.Entry<String, InFlightEntry>> it = inFlight.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, InFlightEntry> me = it.next();
                    InFlightEntry entry = me.getValue();
                    entry.cancelled = true;
                    Future<?> f = entry.future;
                    if (f != null) {
                        f.cancel(false);
                    }
                    if (!entry.listeners.isEmpty()) {
                        if (toNotify == null) {
                            toNotify = new ArrayList<>();
                            notifyKeys = new ArrayList<>();
                        }
                        for (ListenerReg reg : entry.listeners) {
                            toNotify.add(reg);
                            notifyKeys.add(entry.key);
                        }
                        entry.listeners.clear();
                    }
                    if (!entry.started) {
                        entry.finish(null);
                        it.remove();
                    }
                }
            }
        }
        if (toNotify != null) {
            for (int i = 0; i < toNotify.size(); i++) {
                toNotify.get(i).callback.onTileComplete(notifyKeys.get(i), false, null);
            }
        }
    }

    void cancelListenersForOwner(Object owner) {
        if (owner == null) return;
        synchronized (lock) {
            for (InFlightEntry entry : inFlight.values()) {
                Iterator<ListenerReg> it = entry.listeners.iterator();
                while (it.hasNext()) {
                    if (it.next().owner == owner) it.remove();
                }
            }
        }
    }

    void clearFailureBackoff() {
        synchronized (lock) {
            failedAtMono.clear();
        }
    }

    boolean isInFailureBackoff(String key) {
        synchronized (lock) {
            Long ts = failedAtMono.get(key);
            return ts != null && (clock.monoMs() - ts.longValue()) < retryBackoffMs;
        }
    }

    /**
     * Checks fresh disk cache synchronously (returns null if missing or stale) without mutating
     * HTTP expiry metadata (#148).
     */
    TileData readFreshDiskTile(File cacheDir, int z, int rawX, int y) {
        if (cacheDir == null || z < MapProjection.MIN_ZOOM || z > MapProjection.MAX_ZOOM) return null;
        int maxT = 1 << z;
        if (y < 0 || y >= maxT) return null;
        int x = MapProjection.wrapTileX(rawX, z);
        String key = keyFor(z, x, y);
        TileData cached = readDiskTile(cacheDir, key);
        if (cached != null && cached.isFresh(clock.nowMs())) {
            recordAccess(key);
            return cached;
        }
        return null;
    }

    /**
     * Asynchronous lookup/fetch for interactive map views (#144, #145, #146, #148).
     * Never blocks on network I/O. If a fetch is already in flight for this tile, attaches
     * (owner, callback) instead of dropping it or duplicating the HTTP request.
     */
    AsyncLookup requestAsync(final File cacheDir, final int z, final int rawX, final int y,
                             final Object owner, final TileCallback callback) {
        if (cacheDir == null || z < MapProjection.MIN_ZOOM || z > MapProjection.MAX_ZOOM) {
            return new AsyncLookup(RequestStatus.FAILED, null);
        }
        int maxT = 1 << z;
        if (y < 0 || y >= maxT) return new AsyncLookup(RequestStatus.FAILED, null);
        final int x = MapProjection.wrapTileX(rawX, z);
        final String key = keyFor(z, x, y);

        final InFlightEntry entry;
        synchronized (lock) {
            if (!roadMapEnabled) {
                return new AsyncLookup(RequestStatus.DISABLED, null);
            }
            InFlightEntry existing = inFlight.get(key);
            if (existing != null && !existing.cancelled) {
                existing.addListener(owner, callback);
                return new AsyncLookup(RequestStatus.LOADING, null);
            }
            Long failMono = failedAtMono.get(key);
            if (failMono != null && (clock.monoMs() - failMono.longValue()) < retryBackoffMs) {
                return new AsyncLookup(RequestStatus.FAILED, null);
            }
            entry = new InFlightEntry(key, optOutGeneration);
            entry.addListener(owner, callback);
            inFlight.put(key, entry);
        }

        Future<?> future = executor.submit(new Runnable() {
            @Override public void run() {
                TileData data = null;
                boolean abortedByOptOut = false;
                try {
                    synchronized (lock) {
                        if (entry.cancelled || !roadMapEnabled || entry.generation != optOutGeneration) {
                            abortedByOptOut = true;
                        } else {
                            entry.started = true;
                        }
                    }
                    if (!abortedByOptOut) {
                        data = loadOrFetchInternal(cacheDir, key, z, x, y, true,
                                entry.generation, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
                    }
                } finally {
                    finishInFlightEntry(entry, data, abortedByOptOut);
                }
            }
        });
        synchronized (lock) {
            entry.future = future;
            if (entry.cancelled) {
                future.cancel(false);
            }
        }
        return new AsyncLookup(RequestStatus.LOADING, null);
    }

    /**
     * Synchronous tile fetch for PDF report generation (#144, #146, #148).
     * Shares IN_FLIGHT deduplication and FAILED_AT retry backoff with async map views,
     * honors an overall export monotonic deadline, and aborts immediately on road-map opt-out.
     */
    TileData fetchTileSync(File cacheDir, int z, int rawX, int y, boolean allowNetwork, long deadlineMonoMs) {
        if (cacheDir == null || z < MapProjection.MIN_ZOOM || z > MapProjection.MAX_ZOOM) return null;
        int maxT = 1 << z;
        if (y < 0 || y >= maxT) return null;
        int x = MapProjection.wrapTileX(rawX, z);
        String key = keyFor(z, x, y);

        TileData cached = readDiskTile(cacheDir, key);
        if (cached != null && cached.isFresh(clock.nowMs())) {
            recordAccess(key);
            return cached;
        }
        if (!allowNetwork) return null;

        InFlightEntry existingToWait = null;
        InFlightEntry ownedEntry = null;
        long gen;
        synchronized (lock) {
            if (!roadMapEnabled) return null;
            if (deadlineMonoMs > 0L && clock.monoMs() >= deadlineMonoMs) return null;
            InFlightEntry cur = inFlight.get(key);
            if (cur != null && !cur.cancelled) {
                existingToWait = cur;
                gen = cur.generation;
            } else {
                Long failMono = failedAtMono.get(key);
                if (failMono != null && (clock.monoMs() - failMono.longValue()) < retryBackoffMs) {
                    return null;
                }
                gen = optOutGeneration;
                ownedEntry = new InFlightEntry(key, gen);
                ownedEntry.started = true;
                inFlight.put(key, ownedEntry);
            }
        }

        if (existingToWait != null) {
            try {
                if (deadlineMonoMs > 0L) {
                    long rem = deadlineMonoMs - clock.monoMs();
                    if (rem <= 0L) return null;
                    if (!existingToWait.done.await(rem, TimeUnit.MILLISECONDS)) return null;
                } else {
                    existingToWait.done.await();
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return null;
            }
            if (!roadMapEnabled) return null;
            return existingToWait.result;
        }

        TileData result = null;
        boolean abortedByOptOut = false;
        try {
            if (!roadMapEnabled || ownedEntry.cancelled || gen != currentGeneration()) {
                abortedByOptOut = true;
            } else {
                int connectMs = CONNECT_TIMEOUT_MS;
                int readMs = READ_TIMEOUT_MS;
                if (deadlineMonoMs > 0L) {
                    long rem = deadlineMonoMs - clock.monoMs();
                    if (rem <= 0L) return null;
                    connectMs = (int) Math.min(CONNECT_TIMEOUT_MS, Math.max(100L, rem));
                    readMs = (int) Math.min(READ_TIMEOUT_MS, Math.max(100L, rem));
                }
                result = loadOrFetchInternal(cacheDir, key, z, x, y, true, gen, connectMs, readMs);
            }
            return result;
        } finally {
            finishInFlightEntry(ownedEntry, result, abortedByOptOut);
        }
    }

    private long currentGeneration() {
        synchronized (lock) {
            return optOutGeneration;
        }
    }

    private void finishInFlightEntry(InFlightEntry entry, TileData data, boolean abortedByOptOut) {
        List<ListenerReg> toNotify;
        boolean success = data != null && !entry.cancelled && roadMapEnabled;
        synchronized (lock) {
            if (inFlight.get(entry.key) == entry) {
                inFlight.remove(entry.key);
            }
            if (success) {
                failedAtMono.remove(entry.key);
            } else if (!abortedByOptOut && !entry.cancelled) {
                failedAtMono.put(entry.key, Long.valueOf(clock.monoMs()));
            }
            toNotify = new ArrayList<>(entry.listeners);
            entry.listeners.clear();
            entry.finish(success ? data : null);
        }
        for (ListenerReg reg : toNotify) {
            reg.callback.onTileComplete(entry.key, success, success ? data : null);
        }
    }

    private TileData loadOrFetchInternal(File cacheDir, String key, int z, int x, int y,
                                         boolean allowNetwork, long expectedGen,
                                         int connectTimeoutMs, int readTimeoutMs) {
        long now = clock.nowMs();
        TileData cached = readDiskTile(cacheDir, key);
        if (cached != null && cached.isFresh(now)) {
            recordAccess(key);
            return cached;
        }
        if (!allowNetwork) return null;
        if (!roadMapEnabled || expectedGen != currentGeneration()) return null;

        String reqEtag = (cached != null && !cached.etag.isEmpty()) ? cached.etag : null;
        String reqLm = (cached != null && !cached.lastModified.isEmpty()) ? cached.lastModified : null;

        try {
            FetchResponse resp = fetcher.fetch(z, x, y, reqEtag, reqLm, connectTimeoutMs, readTimeoutMs);
            if (resp == null) return null;
            long respNow = clock.nowMs();
            File tileDir = new File(cacheDir, TILE_DIR_NAME);
            File pngFile = new File(tileDir, key + ".png");
            File metaFile = new File(tileDir, key + ".meta");

            if (resp.statusCode == 304 && cached != null) {
                long newExpires = computeExpiresAtMs(respNow, resp.cacheControl, resp.expiresHeader, fallbackTtlMs);
                String newEtag = !resp.etag.isEmpty() ? resp.etag : cached.etag;
                String newLm = !resp.lastModified.isEmpty() ? resp.lastModified : cached.lastModified;
                TileMeta refreshedMeta = new TileMeta(respNow, newExpires, newEtag, newLm);
                writeMetaAtomic(tileDir, metaFile, refreshedMeta);
                recordAccess(key);
                return new TileData(cached.bytes, respNow, newExpires, newEtag, newLm);
            }
            if (resp.statusCode == 200 && resp.body != null
                    && resp.body.length >= MIN_TILE_BYTES && resp.body.length <= MAX_TILE_BYTES) {
                long expiresAt = computeExpiresAtMs(respNow, resp.cacheControl, resp.expiresHeader, fallbackTtlMs);
                TileMeta meta = new TileMeta(respNow, expiresAt, resp.etag, resp.lastModified);
                writeTileAndMetaAtomic(tileDir, pngFile, metaFile, resp.body, meta);
                recordAccess(key);
                pruneDiskCacheIfNeeded(tileDir);
                return new TileData(resp.body, respNow, expiresAt, meta.etag, meta.lastModified);
            }
            return null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void recordAccess(String key) {
        synchronized (lock) {
            accessHistoryMono.put(key, Long.valueOf(clock.monoMs()));
        }
    }

    private long accessTimeFor(String key, long fallbackMs) {
        synchronized (lock) {
            Long v = accessHistoryMono.get(key);
            return v != null ? v.longValue() : fallbackMs;
        }
    }

    TileData readDiskTile(File cacheDir, String key) {
        if (cacheDir == null || key == null) return null;
        File tileDir = new File(cacheDir, TILE_DIR_NAME);
        File pngFile = new File(tileDir, key + ".png");
        if (!pngFile.isFile() || pngFile.length() < MIN_TILE_BYTES || pngFile.length() > MAX_TILE_BYTES) {
            return null;
        }
        byte[] bytes = readAllBytes(pngFile, MAX_TILE_BYTES);
        if (bytes == null || bytes.length < MIN_TILE_BYTES) {
            pngFile.delete();
            return null;
        }
        File metaFile = new File(tileDir, key + ".meta");
        TileMeta meta = readMeta(metaFile);
        if (meta == null) {
            long stored = pngFile.lastModified();
            if (stored <= 0L) stored = clock.nowMs();
            meta = new TileMeta(stored, stored + fallbackTtlMs, "", "");
        }
        // Explicitly do NOT touch pngFile.setLastModified() here so reads preserve HTTP expiry (#148).
        return new TileData(bytes, meta.storedAtMs, meta.expiresAtMs, meta.etag, meta.lastModified);
    }

    static long computeExpiresAtMs(long nowMs, String cacheControl, String expiresHeader, long fallbackTtlMs) {
        if (cacheControl != null && !cacheControl.isEmpty()) {
            String lower = cacheControl.toLowerCase(Locale.ROOT);
            String[] parts = lower.split(",");
            for (String rawPart : parts) {
                String p = rawPart.trim();
                if (p.equals("no-cache") || p.equals("no-store")) {
                    return nowMs;
                }
                if (p.startsWith("max-age=")) {
                    String num = p.substring("max-age=".length()).trim();
                    if (num.startsWith("\"") && num.endsWith("\"") && num.length() >= 2) {
                        num = num.substring(1, num.length() - 1);
                    }
                    try {
                        long secs = Long.parseLong(num);
                        if (secs <= 0L) return nowMs;
                        return nowMs + secs * 1000L;
                    } catch (NumberFormatException ignored) {}
                }
            }
        }
        if (expiresHeader != null && !expiresHeader.trim().isEmpty()) {
            long parsed = parseHttpDateMs(expiresHeader.trim());
            if (parsed >= 0L) return parsed;
        }
        return nowMs + fallbackTtlMs;
    }

    static long parseHttpDateMs(String header) {
        if (header == null || header.isEmpty()) return -1L;
        String[] patterns = {
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM d HH:mm:ss yyyy"
        };
        for (String pat : patterns) {
            SimpleDateFormat fmt = new SimpleDateFormat(pat, Locale.US);
            fmt.setTimeZone(TimeZone.getTimeZone("GMT"));
            fmt.setLenient(false);
            try {
                Date d = fmt.parse(header);
                if (d != null) return d.getTime();
            } catch (ParseException ignored) {}
        }
        return -1L;
    }

    private static byte[] readAllBytes(File f, int maxBytes) {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(maxBytes, f.length()));
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > maxBytes) return null;
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static TileMeta readMeta(File metaFile) {
        if (metaFile == null || !metaFile.isFile()) return null;
        long storedAt = -1L;
        long expiresAt = -1L;
        String etag = "";
        String lastMod = "";
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(metaFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq);
                String v = line.substring(eq + 1);
                if (k.equals("storedAtMs")) storedAt = Long.parseLong(v);
                else if (k.equals("expiresAtMs")) expiresAt = Long.parseLong(v);
                else if (k.equals("etag")) etag = v;
                else if (k.equals("lastModified")) lastMod = v;
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        if (storedAt < 0L || expiresAt < 0L) return null;
        return new TileMeta(storedAt, expiresAt, etag, lastMod);
    }

    private static void writeTileAndMetaAtomic(File tileDir, File pngFile, File metaFile,
                                               byte[] png, TileMeta meta) {
        try {
            if (!tileDir.exists() && !tileDir.mkdirs()) return;
            writeBytesAtomic(tileDir, pngFile, png);
            writeMetaAtomic(tileDir, metaFile, meta);
        } catch (RuntimeException ignored) {}
    }

    private static void writeMetaAtomic(File tileDir, File metaFile, TileMeta meta) {
        StringBuilder sb = new StringBuilder(128);
        sb.append("storedAtMs=").append(meta.storedAtMs).append('\n');
        sb.append("expiresAtMs=").append(meta.expiresAtMs).append('\n');
        if (!meta.etag.isEmpty()) sb.append("etag=").append(meta.etag.replace('\n', ' ').replace('\r', ' ')).append('\n');
        if (!meta.lastModified.isEmpty()) sb.append("lastModified=").append(meta.lastModified.replace('\n', ' ').replace('\r', ' ')).append('\n');
        writeBytesAtomic(tileDir, metaFile, sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytesAtomic(File dir, File dest, byte[] bytes) {
        try {
            if (!dir.exists() && !dir.mkdirs()) return;
            File tmp = new File(dir, "." + dest.getName() + "." + System.nanoTime() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
                fos.flush();
            }
            if (!tmp.renameTo(dest)) {
                tmp.delete();
            }
        } catch (IOException | RuntimeException ignored) {}
    }

    private static final class DiskCandidate {
        final String key;
        final File png;
        final File meta;
        final long bytes;
        final boolean expired;
        final long expiresAtMs;
        final long lastAccessKey;

        DiskCandidate(String key, File png, File meta, long bytes, boolean expired,
                      long expiresAtMs, long lastAccessKey) {
            this.key = key;
            this.png = png;
            this.meta = meta;
            this.bytes = bytes;
            this.expired = expired;
            this.expiresAtMs = expiresAtMs;
            this.lastAccessKey = lastAccessKey;
        }
    }

    /**
     * Enforces bounded tile count and byte budget on disk (#148).
     * Never evicts fresh tiles while below limits; when limits are exceeded, removes expired tiles
     * first and then trims oldest-accessed tiles strictly back down to the configured bounds.
     */
    void pruneDiskCacheIfNeeded(File tileDir) {
        if (tileDir == null || !tileDir.isDirectory()) return;
        File[] all = tileDir.listFiles();
        if (all == null) return;
        List<DiskCandidate> tiles = new ArrayList<>();
        long totalBytes = 0L;
        long now = clock.nowMs();
        for (File f : all) {
            String name = f.getName();
            if (!name.endsWith(".png") || name.startsWith(".")) continue;
            String key = name.substring(0, name.length() - 4);
            File metaFile = new File(tileDir, key + ".meta");
            TileMeta meta = readMeta(metaFile);
            long storedAt = meta != null ? meta.storedAtMs : f.lastModified();
            long expiresAt = meta != null ? meta.expiresAtMs : (storedAt + fallbackTtlMs);
            boolean expired = now >= expiresAt;
            long sz = f.length() + (metaFile.isFile() ? metaFile.length() : 0L);
            totalBytes += sz;
            long access = accessTimeFor(key, storedAt);
            tiles.add(new DiskCandidate(key, f, metaFile, sz, expired, expiresAt, access));
        }
        int count = tiles.size();
        if (count <= maxDiskTiles && totalBytes <= maxDiskBytes) return;

        DiskCandidate[] arr = tiles.toArray(new DiskCandidate[0]);
        Arrays.sort(arr, new Comparator<DiskCandidate>() {
            @Override public int compare(DiskCandidate a, DiskCandidate b) {
                if (a.expired != b.expired) return a.expired ? -1 : 1;
                if (a.expired) {
                    return Long.compare(a.expiresAtMs, b.expiresAtMs);
                }
                int cmp = Long.compare(a.lastAccessKey, b.lastAccessKey);
                return cmp != 0 ? cmp : Long.compare(a.expiresAtMs, b.expiresAtMs);
            }
        });

        for (DiskCandidate c : arr) {
            if (count <= maxDiskTiles && totalBytes <= maxDiskBytes) break;
            c.png.delete();
            if (c.meta.exists()) c.meta.delete();
            synchronized (lock) {
                accessHistoryMono.remove(c.key);
            }
            count--;
            totalBytes -= c.bytes;
        }
    }
}
