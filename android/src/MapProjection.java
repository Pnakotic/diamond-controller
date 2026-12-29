package app.asx.adaptercheck;

import java.util.List;

/**
 * Pure-JVM Web Mercator (EPSG:3857) Slippy Map projection matching OpenStreetMap 256x256 tiles.
 * Shared across TripMapView, OsmTileCache, and PdfReportWriter so GPS routes align pixel-for-pixel
 * with background street map tiles both on-screen and inside exported PDFs.
 *
 * Hardening (#143, #150):
 *  - Fits route zoom strictly to viewport geometry independent of network tile budget, stepping down
 *    only tileZoom (upscaling lower-resolution background tiles over the exact same geographic extent)
 *    when wide/high-DPI viewports would otherwise exceed maxTiles.
 *  - Unwraps consecutive route longitudes along the shortest longitudinal arc so routes crossing the
 *    ±180° international date line remain centered and aligned in the viewport and with wrapped tiles.
 */
final class MapProjection {
    static final int TILE_SIZE = 256;
    static final int MIN_ZOOM = 4;
    static final int MAX_ZOOM = 17;
    private static final double MAX_LAT = 85.05112878;

    private MapProjection() {}

    static double clampLat(double lat) {
        return Math.max(-MAX_LAT, Math.min(MAX_LAT, lat));
    }

    static double lonToWorldX(double lon, int zoom) {
        double scale = TILE_SIZE * (double) (1 << zoom);
        return ((lon + 180.0) / 360.0) * scale;
    }

    static double latToWorldY(double lat, int zoom) {
        double c = clampLat(lat);
        double rad = Math.toRadians(c);
        double scale = TILE_SIZE * (double) (1 << zoom);
        double merc = Math.log(Math.tan(rad) + 1.0 / Math.cos(rad));
        return (1.0 - merc / Math.PI) * 0.5 * scale;
    }

    static int wrapTileX(int tx, int zoom) {
        int maxT = 1 << zoom;
        int m = tx % maxT;
        return m < 0 ? m + maxT : m;
    }

    /** Returns an equivalent longitude (lon + 360*k) within [-180, +180] of refLon (#150). */
    static double nearestLon(double lon, double refLon) {
        double diff = lon - refLon;
        double wrapped = ((diff + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        // Preserve exact +180 boundary sign only when diff is already ~+180
        if (wrapped == -180.0 && diff > 0.0) wrapped = 180.0;
        return refLon + wrapped;
    }

    static final class Bounds {
        final double minLat;
        final double maxLat;
        final double minLon;
        final double maxLon;
        final double centerLon;

        Bounds(double minLat, double maxLat, double minLon, double maxLon) {
            this.minLat = minLat;
            this.maxLat = maxLat;
            this.minLon = minLon;
            this.maxLon = maxLon;
            this.centerLon = (minLon + maxLon) * 0.5;
        }
    }

    /**
     * Computes geographic bounds over a route of {lat, lon, ...} points, unwrapping longitudes
     * along the shortest arc between consecutive points so date-line crossings stay compact (#150).
     */
    static Bounds computeBounds(List<double[]> latLonPts) {
        if (latLonPts == null || latLonPts.isEmpty()) {
            return new Bounds(0.0, 0.0, 0.0, 0.0);
        }
        double minLat = Double.POSITIVE_INFINITY, maxLat = Double.NEGATIVE_INFINITY;
        double firstLon = latLonPts.get(0)[1];
        double prevUnwrapped = firstLon;
        double minLon = firstLon, maxLon = firstLon;
        for (int i = 0; i < latLonPts.size(); i++) {
            double[] p = latLonPts.get(i);
            double lat = clampLat(p[0]);
            if (lat < minLat) minLat = lat;
            if (lat > maxLat) maxLat = lat;
            double uLon = (i == 0) ? firstLon : nearestLon(p[1], prevUnwrapped);
            prevUnwrapped = uLon;
            if (uLon < minLon) minLon = uLon;
            if (uLon > maxLon) maxLon = uLon;
        }
        return new Bounds(minLat, maxLat, minLon, maxLon);
    }

    static final class Viewport {
        final int zoom;
        final int tileZoom;
        final double zoomScale;
        final double widthPx;
        final double heightPx;
        final double centerWorldX;
        final double centerWorldY;
        final double originWorldX;
        final double originWorldY;
        final double midLat;
        final double centerLon;
        final int tileX0;
        final int tileX1;
        final int tileY0;
        final int tileY1;

        Viewport(int zoom, double widthPx, double heightPx,
                 double centerWorldX, double centerWorldY, double midLat) {
            this(zoom, zoom, 1.0, widthPx, heightPx, centerWorldX, centerWorldY, midLat,
                    (centerWorldX / (TILE_SIZE * (double) (1 << zoom))) * 360.0 - 180.0);
        }

        Viewport(int zoom, int tileZoom, double widthPx, double heightPx,
                 double centerWorldX, double centerWorldY, double midLat, double centerLon) {
            this(zoom, tileZoom, 1.0, widthPx, heightPx, centerWorldX, centerWorldY, midLat, centerLon);
        }

        Viewport(int zoom, int tileZoom, double zoomScale, double widthPx, double heightPx,
                 double centerWorldX, double centerWorldY, double midLat, double centerLon) {
            this.zoom = zoom;
            this.tileZoom = Math.max(MIN_ZOOM, Math.min(zoom, tileZoom));
            this.zoomScale = Math.max(0.5, Math.min(16.0, zoomScale));
            this.widthPx = widthPx;
            this.heightPx = heightPx;
            this.centerWorldX = centerWorldX;
            this.centerWorldY = centerWorldY;
            this.originWorldX = centerWorldX - (widthPx * 0.5) / this.zoomScale;
            this.originWorldY = centerWorldY - (heightPx * 0.5) / this.zoomScale;
            this.midLat = midLat;
            this.centerLon = centerLon;
            int maxT = 1 << this.tileZoom;
            double baseTileWorldPx = TILE_SIZE * (double) (1 << (this.zoom - this.tileZoom));
            this.tileX0 = (int) Math.floor(originWorldX / baseTileWorldPx);
            this.tileX1 = (int) Math.floor((originWorldX + widthPx / this.zoomScale) / baseTileWorldPx);
            this.tileY0 = Math.max(0, (int) Math.floor(originWorldY / baseTileWorldPx));
            this.tileY1 = Math.min(maxT - 1, (int) Math.floor((originWorldY + heightPx / this.zoomScale) / baseTileWorldPx));
        }

        /**
         * Fits a route of {lat, lon, ...} points with shortest-arc date-line unwrapping (#150)
         * and independent tile-budget zoom scaling (#143).
         */
        static Viewport fitRoute(List<double[]> latLonPts, double widthPx, double heightPx,
                                 double padPx, int maxTiles) {
            Bounds b = computeBounds(latLonPts);
            return fitUnwrapped(b.minLat, b.maxLat, b.minLon, b.maxLon, widthPx, heightPx, padPx, maxTiles);
        }

        /**
         * Fits geographic bounds into (widthPx - 2*padPx) x (heightPx - 2*padPx).
         * If raw minLon/maxLon span > 180° (e.g. a two-point date-line pair -179.999/+179.999),
         * unwraps across the antimeridian (#150). Fits route zoom independently of maxTiles and
         * lowers only tileZoom when needed to stay within maxTiles (#143).
         */
        static Viewport fit(double minLat, double maxLat, double minLon, double maxLon,
                            double widthPx, double heightPx, double padPx, int maxTiles) {
            double uMinLon = minLon;
            double uMaxLon = maxLon;
            if (uMaxLon - uMinLon > 180.0 && uMinLon >= -180.0 && uMaxLon <= 180.0) {
                double shiftedMin = uMinLon + 360.0;
                uMinLon = uMaxLon;
                uMaxLon = shiftedMin;
            }
            return fitUnwrapped(minLat, maxLat, uMinLon, uMaxLon, widthPx, heightPx, padPx, maxTiles);
        }

        private static Viewport fitUnwrapped(double minLat, double maxLat, double minLon, double maxLon,
                                             double widthPx, double heightPx, double padPx, int maxTiles) {
            double cMinLat = clampLat(minLat);
            double cMaxLat = clampLat(maxLat);
            double midLat = (cMinLat + cMaxLat) * 0.5;
            double centerLon = (minLon + maxLon) * 0.5;
            double availW = Math.max(32.0, widthPx - padPx * 2.0);
            double availH = Math.max(32.0, heightPx - padPx * 2.0);

            int routeZoom = MIN_ZOOM;
            for (int z = MAX_ZOOM; z >= MIN_ZOOM; z--) {
                double dx = Math.abs(lonToWorldX(maxLon, z) - lonToWorldX(minLon, z));
                double dy = Math.abs(latToWorldY(cMinLat, z) - latToWorldY(cMaxLat, z));
                if (dx <= availW && dy <= availH) {
                    routeZoom = z;
                    break;
                }
            }
            double cx = (lonToWorldX(minLon, routeZoom) + lonToWorldX(maxLon, routeZoom)) * 0.5;
            double cy = (latToWorldY(cMinLat, routeZoom) + latToWorldY(cMaxLat, routeZoom)) * 0.5;

            int budget = Math.max(1, maxTiles);
            int chosenTileZoom = routeZoom;
            Viewport best = new Viewport(routeZoom, chosenTileZoom, 1.0, widthPx, heightPx, cx, cy, midLat, centerLon);
            while (best.tileCount() > budget && chosenTileZoom > MIN_ZOOM) {
                chosenTileZoom--;
                best = new Viewport(routeZoom, chosenTileZoom, 1.0, widthPx, heightPx, cx, cy, midLat, centerLon);
            }
            return best;
        }

        /**
         * Applies interactive pinch-zoom (userScale in [1.0, 8.0]) and screen-pixel pan offset
         * (+panX shifts map right, +panY shifts map down) while stepping integer zoom and tileZoom
         * cleanly so high-detail street tiles load as the user zooms in.
         */
        Viewport transformed(double userScale, double panX, double panY, int maxTiles) {
            double clampedScale = Math.max(1.0, Math.min(8.0, userScale));
            if (Math.abs(clampedScale - 1.0) < 1e-4 && Math.abs(panX) < 1e-3 && Math.abs(panY) < 1e-3) {
                return this;
            }
            int extraZ = (int) Math.floor(Math.log(clampedScale) / Math.log(2.0));
            int newZoom = Math.min(MAX_ZOOM, zoom + Math.max(0, extraZ));
            double zFactor = (double) (1 << (newZoom - zoom));
            double remScale = clampedScale / zFactor;

            double worldSize = TILE_SIZE * (double) (1 << newZoom);
            double newCx = centerWorldX * zFactor - (panX / remScale);
            double newCy = Math.max(0.0, Math.min(worldSize, centerWorldY * zFactor - (panY / remScale)));

            double rawLon = (newCx / worldSize) * 360.0 - 180.0;
            double newCenterLon = nearestLon(rawLon, centerLon);
            double mercY = Math.PI * (1.0 - 2.0 * (newCy / worldSize));
            double newMidLat = clampLat(Math.toDegrees(Math.atan(Math.sinh(mercY))));

            int budget = Math.max(1, maxTiles);
            int chosenTileZoom = newZoom;
            Viewport best = new Viewport(newZoom, chosenTileZoom, remScale, widthPx, heightPx,
                    newCx, newCy, newMidLat, newCenterLon);
            while (best.tileCount() > budget && chosenTileZoom > MIN_ZOOM) {
                chosenTileZoom--;
                best = new Viewport(newZoom, chosenTileZoom, remScale, widthPx, heightPx,
                        newCx, newCy, newMidLat, newCenterLon);
            }
            return best;
        }

        /**
         * Returns the index of the route point {lat, lon, ...} closest to screen coordinates
         * (tapX, tapY) within maxDistPx, or -1 if no point lies within hit radius.
         */
        int nearestPointIndex(List<double[]> latLonPts, double tapX, double tapY, double maxDistPx) {
            if (latLonPts == null || latLonPts.isEmpty() || maxDistPx <= 0.0) return -1;
            double bestDistSq = maxDistPx * maxDistPx;
            int bestIdx = -1;
            for (int i = 0; i < latLonPts.size(); i++) {
                double[] p = latLonPts.get(i);
                double dx = projectX(p[1]) - tapX;
                double dy = projectY(p[0]) - tapY;
                double dSq = dx * dx + dy * dy;
                if (dSq <= bestDistSq) {
                    bestDistSq = dSq;
                    bestIdx = i;
                }
            }
            return bestIdx;
        }

        /** Viewport pixels spanned by one tile at tileZoom. */
        double tileDrawSizePx() {
            return TILE_SIZE * (double) (1 << (zoom - tileZoom)) * zoomScale;
        }

        int tileCount() {
            if (tileX1 < tileX0 || tileY1 < tileY0) return 0;
            return (tileX1 - tileX0 + 1) * (tileY1 - tileY0 + 1);
        }

        double projectX(double lon) {
            double adjLon = nearestLon(lon, centerLon);
            return (lonToWorldX(adjLon, zoom) - originWorldX) * zoomScale;
        }

        double projectY(double lat) {
            return (latToWorldY(lat, zoom) - originWorldY) * zoomScale;
        }

        double tileLeftPx(int tx) {
            double baseTileWorldPx = TILE_SIZE * (double) (1 << (zoom - tileZoom));
            return (tx * baseTileWorldPx - originWorldX) * zoomScale;
        }

        double tileTopPx(int ty) {
            double baseTileWorldPx = TILE_SIZE * (double) (1 << (zoom - tileZoom));
            return (ty * baseTileWorldPx - originWorldY) * zoomScale;
        }

        /** Ground resolution in meters per viewport pixel at midLat. */
        double metersPerPx() {
            double cosLat = Math.max(0.15, Math.cos(Math.toRadians(midLat)));
            return (156543.03392 * cosLat) / ((double) (1 << zoom) * zoomScale);
        }
    }
}
