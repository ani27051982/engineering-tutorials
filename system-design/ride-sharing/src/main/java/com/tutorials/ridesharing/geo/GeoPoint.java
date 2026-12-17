package com.tutorials.ridesharing.geo;

/**
 * A position on Earth in decimal degrees (WGS 84, as phones report it).
 *
 * @param lat latitude, -90 to 90 (north positive)
 * @param lon longitude, -180 to 180 (east positive)
 *
 * @author Animesh Kumar Dubey
 */
public record GeoPoint(double lat, double lon) {

    /** Validates the range; NaN is rejected too. */
    public GeoPoint {
        if (!(lat >= -90 && lat <= 90)) {
            throw new IllegalArgumentException("lat must be between -90 and 90");
        }
        if (!(lon >= -180 && lon <= 180)) {
            throw new IllegalArgumentException("lon must be between -180 and 180");
        }
    }

    /** @return latitude in micro-degrees (1e-6 degree, about 11 cm), the integer unit used for distances */
    public long latE6() {
        return Math.round(lat * 1_000_000);
    }

    /** @return longitude in micro-degrees */
    public long lonE6() {
        return Math.round(lon * 1_000_000);
    }
}
