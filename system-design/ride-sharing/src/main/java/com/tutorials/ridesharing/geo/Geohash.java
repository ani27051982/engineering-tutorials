package com.tutorials.ridesharing.geo;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Geohash encoding, decoding and neighbouring cells (example 1).
 *
 * <p>A geohash halves the world again and again, alternating longitude and latitude
 * (longitude first), and writes the bits five at a time in a base-32 alphabet. Each
 * extra character narrows the cell by 5 bits, so:
 * <ul>
 *   <li>a shared prefix means a shared cell: {@code u33dc} contains {@code u33dc0};</li>
 *   <li>cells form a grid, so "nearby" becomes "this cell and its 8 neighbours";</li>
 *   <li>two points just either side of a cell edge can have completely different hashes,
 *       which is why a search must always look at the neighbours too.</li>
 * </ul>
 *
 * <p>Approximate cell sizes: precision 5 is about 4.9 km x 4.9 km, 6 about 1.2 km x 0.6 km,
 * 7 about 153 m x 153 m at the equator (widths shrink with cos(latitude)).
 *
 * @author Animesh Kumar Dubey
 */
public final class Geohash {

    /** The geohash alphabet: digits and letters without a, i, l and o. */
    public static final String BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz";

    /** Longest hash accepted: 12 characters = 60 bits, a cell of about 2 x 4 cm at the equator. */
    public static final int MAX_PRECISION = 12;

    private Geohash() {
    }

    /**
     * Encodes a point.
     *
     * @param p         the point
     * @param precision number of characters, 1 to 12
     * @return the geohash
     */
    public static String encode(GeoPoint p, int precision) {
        if (precision < 1 || precision > MAX_PRECISION) {
            throw new IllegalArgumentException("precision must be between 1 and " + MAX_PRECISION);
        }
        double minLat = -90;
        double maxLat = 90;
        double minLon = -180;
        double maxLon = 180;
        StringBuilder out = new StringBuilder(precision);
        boolean lonBit = true;
        int bits = 0;
        int value = 0;
        while (out.length() < precision) {
            // Each step keeps the half that contains the point and records which half it was.
            if (lonBit) {
                double mid = (minLon + maxLon) / 2;
                if (p.lon() >= mid) {
                    value = (value << 1) | 1;
                    minLon = mid;
                } else {
                    value <<= 1;
                    maxLon = mid;
                }
            } else {
                double mid = (minLat + maxLat) / 2;
                if (p.lat() >= mid) {
                    value = (value << 1) | 1;
                    minLat = mid;
                } else {
                    value <<= 1;
                    maxLat = mid;
                }
            }
            lonBit = !lonBit;
            if (++bits == 5) {
                out.append(BASE32.charAt(value));
                bits = 0;
                value = 0;
            }
        }
        return out.toString();
    }

    /**
     * Decodes a geohash into the cell it names.
     *
     * @param hash a geohash (lower case)
     * @return the cell's bounding box
     */
    public static BoundingBox decode(String hash) {
        validate(hash);
        double minLat = -90;
        double maxLat = 90;
        double minLon = -180;
        double maxLon = 180;
        boolean lonBit = true;
        for (int i = 0; i < hash.length(); i++) {
            int value = BASE32.indexOf(hash.charAt(i));
            for (int bit = 4; bit >= 0; bit--) {
                boolean one = ((value >> bit) & 1) == 1;
                if (lonBit) {
                    double mid = (minLon + maxLon) / 2;
                    if (one) {
                        minLon = mid;
                    } else {
                        maxLon = mid;
                    }
                } else {
                    double mid = (minLat + maxLat) / 2;
                    if (one) {
                        minLat = mid;
                    } else {
                        maxLat = mid;
                    }
                }
                lonBit = !lonBit;
            }
        }
        return new BoundingBox(minLat, minLon, maxLat, maxLon);
    }

    /**
     * The cell {@code dRow} cells north and {@code dCol} cells east of {@code hash}, at the
     * same precision. Longitude wraps around the antimeridian; latitude does not wrap.
     *
     * <p>Moving the cell centre by whole cell sizes is exact: cell edges are dyadic
     * fractions of 180 and 360 degrees, which doubles represent exactly.
     *
     * @param hash a geohash
     * @param dRow cells north (negative: south)
     * @param dCol cells east (negative: west)
     * @return the neighbouring cell, or empty beyond a pole
     */
    public static Optional<String> neighbour(String hash, int dRow, int dCol) {
        BoundingBox box = decode(hash);
        GeoPoint c = box.center();
        double lat = c.lat() + dRow * box.latSpan();
        if (lat <= -90 || lat >= 90) {
            return Optional.empty();
        }
        double lon = c.lon() + dCol * box.lonSpan();
        lon = ((lon + 180) % 360 + 360) % 360 - 180;
        return Optional.of(encode(new GeoPoint(lat, lon), hash.length()));
    }

    /**
     * The 8 cells around {@code hash} (fewer next to a pole), keyed by compass direction.
     *
     * @param hash a geohash
     * @return direction (n, ne, e, se, s, sw, w, nw) to cell
     */
    public static Map<String, String> neighbours(String hash) {
        Map<String, String> out = new LinkedHashMap<>();
        int[][] steps = {{1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}, {0, -1}, {1, -1}};
        String[] names = {"n", "ne", "e", "se", "s", "sw", "w", "nw"};
        for (int i = 0; i < steps.length; i++) {
            String name = names[i];
            neighbour(hash, steps[i][0], steps[i][1]).ifPresent(h -> out.put(name, h));
        }
        return out;
    }

    /**
     * Cell height and width in metres at the cell's own latitude (by {@link Distance}).
     *
     * @param hash a geohash
     * @return {height, width} in metres
     */
    public static long[] cellSizeMetres(String hash) {
        BoundingBox b = decode(hash);
        GeoPoint sw = new GeoPoint(b.minLat(), b.minLon());
        long height = Distance.metres(sw, new GeoPoint(b.maxLat(), b.minLon()));
        double midLat = (b.minLat() + b.maxLat()) / 2;
        long width = Distance.metres(new GeoPoint(midLat, b.minLon()), new GeoPoint(midLat, b.maxLon()));
        return new long[] {height, width};
    }

    private static void validate(String hash) {
        if (hash == null || hash.isEmpty() || hash.length() > MAX_PRECISION) {
            throw new IllegalArgumentException("geohash must have 1 to " + MAX_PRECISION + " characters");
        }
        for (int i = 0; i < hash.length(); i++) {
            if (BASE32.indexOf(hash.charAt(i)) < 0) {
                throw new IllegalArgumentException("invalid geohash character '" + hash.charAt(i) + "'");
            }
        }
    }
}
