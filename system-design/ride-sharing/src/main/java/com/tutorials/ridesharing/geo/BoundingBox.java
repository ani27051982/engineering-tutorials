package com.tutorials.ridesharing.geo;

/**
 * The rectangle a geohash cell covers.
 *
 * @param minLat south edge
 * @param minLon west edge
 * @param maxLat north edge
 * @param maxLon east edge
 *
 * @author Animesh Kumar Dubey
 */
public record BoundingBox(double minLat, double minLon, double maxLat, double maxLon) {

    /** @return the centre of the cell */
    public GeoPoint center() {
        return new GeoPoint((minLat + maxLat) / 2, (minLon + maxLon) / 2);
    }

    /** @return height in degrees of latitude */
    public double latSpan() {
        return maxLat - minLat;
    }

    /** @return width in degrees of longitude */
    public double lonSpan() {
        return maxLon - minLon;
    }

    /**
     * @param p a point
     * @return true if the point lies in the cell or on its edge
     */
    public boolean contains(GeoPoint p) {
        return p.lat() >= minLat && p.lat() <= maxLat && p.lon() >= minLon && p.lon() <= maxLon;
    }
}
