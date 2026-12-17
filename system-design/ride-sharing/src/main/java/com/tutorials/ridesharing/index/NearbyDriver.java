package com.tutorials.ridesharing.index;

import com.tutorials.ridesharing.geo.GeoPoint;

/**
 * One search hit.
 *
 * @param driverId       the driver
 * @param location       the driver's last reported position
 * @param distanceMetres straight-line distance from the query point
 *
 * @author Animesh Kumar Dubey
 */
public record NearbyDriver(String driverId, GeoPoint location, long distanceMetres) {
}
