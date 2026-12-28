package app.asx.adaptercheck;

/**
 * Pure-JVM Web Mercator (EPSG:3857) Slippy Map projection matching OpenStreetMap 256x256 tiles.
 * Shared across TripMapView, OsmTileCache, and PdfReportWriter so GPS routes align pixel-for-pixel
 * with background street map tiles both on-screen and inside exported PDFs.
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

    static final class Viewport {
        final int zoom;
        final double widthPx;
        final double heightPx;
        final double centerWorldX;
        final double centerWorldY;
        final double originWorldX;
        final double originWorldY;
        final double midLat;
        final int tileX0;
        final int tileX1;
        final int tileY0;
        final int tileY1;

        Viewport(int zoom, double widthPx, double heightPx,
                 double centerWorldX, double centerWorldY, double midLat) {
            this.zoom = zoom;
            this.widthPx = widthPx;
            this.heightPx = heightPx;
            this.centerWorldX = centerWorldX;
            this.centerWorldY = centerWorldY;
            this.originWorldX = centerWorldX - widthPx * 0.5;
            this.originWorldY = centerWorldY - heightPx * 0.5;
            this.midLat = midLat;
            int maxT = 1 << zoom;
            this.tileX0 = (int) Math.floor(originWorldX / TILE_SIZE);
            this.tileX1 = (int) Math.floor((originWorldX + widthPx) / TILE_SIZE);
            this.tileY0 = Math.max(0, (int) Math.floor(originWorldY / TILE_SIZE));
            this.tileY1 = Math.min(maxT - 1, (int) Math.floor((originWorldY + heightPx) / TILE_SIZE));
        }

        /**
         * Selects the highest integer Web Mercator zoom where the route fits comfortably within
         * (widthPx - 2*padPx) x (heightPx - 2*padPx) and stays within a polite tile budget (<= maxTiles).
         */
        static Viewport fit(double minLat, double maxLat, double minLon, double maxLon,
                            double widthPx, double heightPx, double padPx, int maxTiles) {
            double cMinLat = clampLat(minLat);
            double cMaxLat = clampLat(maxLat);
            double midLat = (cMinLat + cMaxLat) * 0.5;
            double availW = Math.max(32.0, widthPx - padPx * 2.0);
            double availH = Math.max(32.0, heightPx - padPx * 2.0);
            int chosen = MIN_ZOOM;
            for (int z = MAX_ZOOM; z >= MIN_ZOOM; z--) {
                double dx = Math.abs(lonToWorldX(maxLon, z) - lonToWorldX(minLon, z));
                double dy = Math.abs(latToWorldY(cMinLat, z) - latToWorldY(cMaxLat, z));
                if (dx <= availW && dy <= availH) {
                    double cx = (lonToWorldX(minLon, z) + lonToWorldX(maxLon, z)) * 0.5;
                    double cy = (latToWorldY(cMinLat, z) + latToWorldY(cMaxLat, z)) * 0.5;
                    Viewport cand = new Viewport(z, widthPx, heightPx, cx, cy, midLat);
                    if (cand.tileCount() <= maxTiles || z == MIN_ZOOM) {
                        chosen = z;
                        return cand;
                    }
                }
            }
            double cx = (lonToWorldX(minLon, chosen) + lonToWorldX(maxLon, chosen)) * 0.5;
            double cy = (latToWorldY(cMinLat, chosen) + latToWorldY(cMaxLat, chosen)) * 0.5;
            return new Viewport(chosen, widthPx, heightPx, cx, cy, midLat);
        }

        int tileCount() {
            if (tileX1 < tileX0 || tileY1 < tileY0) return 0;
            return (tileX1 - tileX0 + 1) * (tileY1 - tileY0 + 1);
        }

        double projectX(double lon) {
            return lonToWorldX(lon, zoom) - originWorldX;
        }

        double projectY(double lat) {
            return latToWorldY(lat, zoom) - originWorldY;
        }

        double tileLeftPx(int tx) {
            return tx * (double) TILE_SIZE - originWorldX;
        }

        double tileTopPx(int ty) {
            return ty * (double) TILE_SIZE - originWorldY;
        }

        /** Ground resolution in meters per viewport pixel at midLat. */
        double metersPerPx() {
            double cosLat = Math.max(0.15, Math.cos(Math.toRadians(midLat)));
            return (156543.03392 * cosLat) / (double) (1 << zoom);
        }
    }
}
