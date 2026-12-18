package com.tutorials.parking.model;

/**
 * A point on the map.
 *
 * @param lat latitude in degrees
 * @param lon longitude in degrees
 * @author Animesh Kumar Dubey
 */
public record GeoPoint(double lat, double lon) {

    /** Validates the range. */
    public GeoPoint {
        if (!(lat >= -90 && lat <= 90) || !(lon >= -180 && lon <= 180)) {
            throw new IllegalArgumentException("lat must be in [-90, 90] and lon in [-180, 180]");
        }
    }

    /**
     * Great-circle distance (haversine).
     *
     * @param o other point
     * @return kilometres
     */
    public double km(GeoPoint o) {
        double r = 6371.0;
        double dLat = Math.toRadians(o.lat - lat);
        double dLon = Math.toRadians(o.lon - lon);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(o.lat)) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    /**
     * A point a given number of kilometres east and north of this one (flat-earth offset, fine
     * inside one city).
     *
     * @param eastKm  kilometres east
     * @param northKm kilometres north
     * @return the point
     */
    public GeoPoint offsetKm(double eastKm, double northKm) {
        double dLat = northKm / 111.32;
        double dLon = eastKm / (111.32 * Math.cos(Math.toRadians(lat)));
        return new GeoPoint(lat + dLat, lon + dLon);
    }
}
