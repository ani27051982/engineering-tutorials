package com.tutorials.ridesharing.index;

import com.tutorials.ridesharing.geo.BoundingBox;
import com.tutorials.ridesharing.geo.Distance;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.geo.Geohash;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Driver locations bucketed by geohash cell, with a nearest-k search (example 2).
 *
 * <p>Location updates arrive every few seconds per driver, so an update must be O(1):
 * remove the driver from its old cell, add it to the new one. A query looks at the
 * query point's cell, then ring after ring of neighbouring cells, and stops only when
 * it can <em>prove</em> no unseen driver is closer:
 * <pre>
 *   after ring r, every unseen driver is at least r x (smallest cell side) away,
 *   so stop once k candidates are found and the k-th is within that distance.
 * </pre>
 * Stopping as soon as k drivers are found would be wrong: the query point may sit next
 * to the cell's edge, with a closer driver just across it (see the regression tests).
 *
 * <p>Methods are synchronized; a production index (Redis GEO, an in-memory grid sharded
 * by city) would shard by region to spread the update load.
 *
 * @author Animesh Kumar Dubey
 */
public final class DriverIndex {

    /** After this many rings (about 30 km at precision 6) one pass over all cells in use is cheaper. */
    private static final int MAX_RINGS = 50;

    private final int precision;
    private final Map<String, TreeSet<String>> cells = new HashMap<>();
    private final Map<String, GeoPoint> locations = new HashMap<>();
    private final Map<String, String> cellOf = new HashMap<>();

    /**
     * Creates an empty index.
     *
     * @param precision geohash length of a bucket; 6 (about 1.2 x 0.6 km at the equator) suits city traffic
     */
    public DriverIndex(int precision) {
        if (precision < 1 || precision > Geohash.MAX_PRECISION) {
            throw new IllegalArgumentException("precision must be between 1 and " + Geohash.MAX_PRECISION);
        }
        this.precision = precision;
    }

    /**
     * Adds a driver or moves it.
     *
     * @param driverId the driver
     * @param location its new position
     */
    public synchronized void upsert(String driverId, GeoPoint location) {
        String cell = Geohash.encode(location, precision);
        String old = cellOf.put(driverId, cell);
        if (old != null && !old.equals(cell)) {
            removeFromCell(old, driverId);
        }
        cells.computeIfAbsent(cell, c -> new TreeSet<>()).add(driverId);
        locations.put(driverId, location);
    }

    /**
     * Removes a driver (went offline).
     *
     * @param driverId the driver
     */
    public synchronized void remove(String driverId) {
        String cell = cellOf.remove(driverId);
        if (cell != null) {
            removeFromCell(cell, driverId);
        }
        locations.remove(driverId);
    }

    private void removeFromCell(String cell, String driverId) {
        Set<String> members = cells.get(cell);
        members.remove(driverId);
        if (members.isEmpty()) {
            cells.remove(cell); // keep the map from growing with every cell ever visited
        }
    }

    /**
     * @param driverId the driver
     * @return its last position, if indexed
     */
    public synchronized Optional<GeoPoint> location(String driverId) {
        return Optional.ofNullable(locations.get(driverId));
    }

    /**
     * @param driverId the driver
     * @return the cell it is filed under, if indexed
     */
    public synchronized Optional<String> cellOf(String driverId) {
        return Optional.ofNullable(cellOf.get(driverId));
    }

    /**
     * Drivers whose cell starts with {@code prefix}: a coarser cell contains all finer
     * cells that share its prefix.
     *
     * @param prefix a geohash no longer than the index precision
     * @return driver ids, sorted
     */
    public synchronized List<String> driversIn(String prefix) {
        List<String> out = new ArrayList<>();
        new TreeMap<>(cells).forEach((cell, ids) -> {
            if (cell.startsWith(prefix)) {
                out.addAll(ids);
            }
        });
        out.sort(null);
        return out;
    }

    /** @return number of indexed drivers */
    public synchronized int size() {
        return locations.size();
    }

    /** @return the bucket precision */
    public int precision() {
        return precision;
    }

    /**
     * The k nearest eligible drivers.
     *
     * @param point       query point (the pickup)
     * @param k           how many, at least 1
     * @param eligible    filter, for example "status is AVAILABLE and not declined"
     * @param maxDistance ignore drivers farther than this, in metres
     * @return nearest first, ties by driver id, plus how much was searched
     */
    public synchronized SearchResult nearest(GeoPoint point, int k, Predicate<String> eligible, long maxDistance) {
        if (k < 1) {
            throw new IllegalArgumentException("k must be >= 1");
        }
        String center = Geohash.encode(point, precision);
        long minSide = minCellSideMetres(center);
        List<NearbyDriver> found = new ArrayList<>();
        Set<String> scanned = new HashSet<>();
        Comparator<NearbyDriver> order = Comparator.comparingLong(NearbyDriver::distanceMetres)
                .thenComparing(NearbyDriver::driverId);
        int ring = 0;
        for (; ring <= MAX_RINGS; ring++) {
            for (String cell : ring(center, ring)) {
                if (!scanned.add(cell)) {
                    continue; // near a pole or the antimeridian rings can overlap
                }
                collect(cell, point, eligible, maxDistance, found);
            }
            found.sort(order);
            long proven = ring * minSide; // nothing unseen can be closer than this
            boolean enough = found.size() >= k && found.get(k - 1).distanceMetres() <= proven;
            if (enough || proven > maxDistance) {
                break;
            }
        }
        if (ring > MAX_RINGS) {
            // Small cells (precision 7 and up, or near a pole) and a wide search: a driver within
            // maxDistance may be farther out than the rings went. Look at every cell in use once.
            for (String cell : cells.keySet()) {
                if (scanned.add(cell)) {
                    collect(cell, point, eligible, maxDistance, found);
                }
            }
            found.sort(order);
        }
        List<NearbyDriver> top = found.size() > k ? List.copyOf(found.subList(0, k)) : List.copyOf(found);
        return new SearchResult(top, Math.min(ring, MAX_RINGS) + 1, scanned.size());
    }

    private void collect(String cell, GeoPoint point, Predicate<String> eligible, long maxDistance,
                         List<NearbyDriver> found) {
        for (String id : cells.getOrDefault(cell, new TreeSet<>())) {
            if (!eligible.test(id)) {
                continue;
            }
            long d = Distance.metres(point, locations.get(id));
            if (d <= maxDistance) {
                found.add(new NearbyDriver(id, locations.get(id), d));
            }
        }
    }

    /** Cells at Chebyshev distance exactly r from the centre cell (ring 0 is the centre). */
    private static List<String> ring(String center, int r) {
        List<String> out = new ArrayList<>();
        for (int dRow = -r; dRow <= r; dRow++) {
            for (int dCol = -r; dCol <= r; dCol++) {
                if (Math.max(Math.abs(dRow), Math.abs(dCol)) == r) {
                    Geohash.neighbour(center, dRow, dCol).ifPresent(out::add);
                }
            }
        }
        return out;
    }

    /**
     * The smaller of cell height and width, measured on the poleward edge where cells are
     * narrowest, so the "proven" radius is never overstated.
     */
    private static long minCellSideMetres(String cell) {
        BoundingBox b = Geohash.decode(cell);
        double poleward = Math.abs(b.minLat()) > Math.abs(b.maxLat()) ? b.minLat() : b.maxLat();
        long height = Distance.metres(new GeoPoint(b.minLat(), 0), new GeoPoint(b.maxLat(), 0));
        long width = Distance.metres(new GeoPoint(poleward, 0), new GeoPoint(poleward, b.lonSpan()));
        return Math.max(1, Math.min(height, width));
    }
}
