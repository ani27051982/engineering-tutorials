package com.tutorials.ridesharing.dispatch;

import com.tutorials.ridesharing.geo.Distance;
import com.tutorials.ridesharing.geo.GeoPoint;
import java.util.Arrays;
import java.util.PriorityQueue;
import java.util.function.ToIntFunction;

/**
 * A coarse road graph for ETAs: the city as a grid of square cells, each with a typical
 * driving speed, and travel times between cell centres by Dijkstra.
 *
 * <p>A routing engine (OSRM, Valhalla, Google's or Uber's own) works on the real street
 * graph with live traffic and answers one origin-destination pair in milliseconds. Dispatch
 * asks for many pairs per request (every candidate driver to the pickup), so production
 * systems precompute or cache. This class keeps the same shape with a much smaller graph:
 * one Dijkstra from a pickup cell gives the driving time from <em>every</em> cell to that
 * pickup, which is exactly what ranking candidate drivers needs. Edges join the 8
 * neighbouring cells; an edge's time is half a step at each cell's speed, so a slow
 * downtown makes routes bend around it.
 *
 * @author Animesh Kumar Dubey
 */
public final class RoadGraph {

    private final double minLat;
    private final double minLon;
    private final double dLat;
    private final double dLon;
    private final int rows;
    private final int cols;
    private final long cellMetres;
    private final int[] speedKmh;

    /**
     * @param southWest  the grid's south-west corner
     * @param northEast  its north-east corner
     * @param cellMetres side of a cell, for example 500
     * @param speedModel typical speed at a cell centre, in km/h (at least 1)
     */
    public RoadGraph(GeoPoint southWest, GeoPoint northEast, long cellMetres, ToIntFunction<GeoPoint> speedModel) {
        if (cellMetres < 50) {
            throw new IllegalArgumentException("cellMetres must be >= 50");
        }
        this.cellMetres = cellMetres;
        this.minLat = southWest.lat();
        this.minLon = southWest.lon();
        double midLat = (southWest.lat() + northEast.lat()) / 2;
        this.dLat = cellMetres / (double) Distance.METRES_PER_DEGREE;
        this.dLon = dLat / StrictMath.cos(StrictMath.toRadians(midLat));
        this.rows = Math.max(1, (int) Math.ceil((northEast.lat() - minLat) / dLat));
        this.cols = Math.max(1, (int) Math.ceil((northEast.lon() - minLon) / dLon));
        this.speedKmh = new int[rows * cols];
        for (int i = 0; i < speedKmh.length; i++) {
            int s = speedModel.applyAsInt(center(i));
            if (s < 1) {
                throw new IllegalArgumentException("speeds must be >= 1 km/h");
            }
            this.speedKmh[i] = s;
        }
    }

    /**
     * @param p a position
     * @return its cell index, or -1 outside the grid
     */
    public int cellOf(GeoPoint p) {
        int r = (int) Math.floor((p.lat() - minLat) / dLat);
        int c = (int) Math.floor((p.lon() - minLon) / dLon);
        if (r < 0 || c < 0 || r >= rows || c >= cols) {
            return -1;
        }
        return r * cols + c;
    }

    /**
     * @param cell a cell index
     * @return the centre of the cell
     */
    public GeoPoint center(int cell) {
        int r = cell / cols;
        int c = cell % cols;
        return new GeoPoint(minLat + (r + 0.5) * dLat, minLon + (c + 0.5) * dLon);
    }

    /**
     * Driving seconds from every cell to {@code destination} (Dijkstra on the reversed
     * graph; the grid is symmetric, so it is the same graph).
     *
     * @param destination a cell index
     * @return seconds per origin cell
     */
    public int[] secondsTo(int destination) {
        int[] best = new int[rows * cols];
        Arrays.fill(best, Integer.MAX_VALUE);
        best[destination] = 0;
        PriorityQueue<long[]> queue = new PriorityQueue<>((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0])
                : Long.compare(a[1], b[1]));
        queue.add(new long[] {0, destination});
        while (!queue.isEmpty()) {
            long[] top = queue.poll();
            int u = (int) top[1];
            if (top[0] > best[u]) {
                continue;
            }
            int r = u / cols;
            int c = u % cols;
            for (int dr = -1; dr <= 1; dr++) {
                for (int dc = -1; dc <= 1; dc++) {
                    int nr = r + dr;
                    int nc = c + dc;
                    if ((dr == 0 && dc == 0) || nr < 0 || nc < 0 || nr >= rows || nc >= cols) {
                        continue;
                    }
                    int v = nr * cols + nc;
                    long metres = dr != 0 && dc != 0 ? cellMetres * 1414 / 1000 : cellMetres;
                    long t = best[u] + edgeSeconds(metres, speedKmh[u], speedKmh[v]);
                    if (t < best[v]) {
                        best[v] = (int) t;
                        queue.add(new long[] {t, v});
                    }
                }
            }
        }
        return best;
    }

    /** @return number of cells */
    public int cells() {
        return rows * cols;
    }

    /** @return the cell side in metres */
    public long cellMetres() {
        return cellMetres;
    }

    /**
     * @param cell a cell index
     * @return its speed in km/h
     */
    public int speedKmh(int cell) {
        return speedKmh[cell];
    }

    /** Half the edge at each end's speed, rounded up to whole seconds. */
    static long edgeSeconds(long metres, int speedA, int speedB) {
        long a = metres * 3_600 / 2;
        return (a + speedA * 1_000L - 1) / (speedA * 1_000L) + (a + speedB * 1_000L - 1) / (speedB * 1_000L);
    }
}
