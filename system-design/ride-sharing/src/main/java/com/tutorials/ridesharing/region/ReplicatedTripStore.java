package com.tutorials.ridesharing.region;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A city's trip records in its home region, replicated asynchronously to the standby.
 *
 * <p>Writes commit in the home region and return at once; a replication stream ships them to
 * the standby later (cross-region round trips are 50 to 150 ms, too slow to wait for on every
 * driver action). The price is the <b>recovery point</b>: writes the standby has not received
 * when the home region dies are missing after a failover. {@link #failover} reports them, and
 * the rider and driver apps, which keep their current trip locally, re-send them to the new
 * home region (reconciliation), so an in-flight trip is late but not forgotten.
 *
 * <p>Every write carries the writer's epoch; a write with an epoch older than the city's
 * current epoch is refused (fencing).
 *
 * @author Animesh Kumar Dubey
 */
public final class ReplicatedTripStore {

    /**
     * One replicated write.
     *
     * @param seq    position in the city's log
     * @param epoch  the writer's epoch
     * @param tripId the trip
     * @param status its new state
     */
    public record Write(long seq, long epoch, String tripId, String status) {
    }

    /** A write refused because the writer's epoch is old. */
    public static final class FencedException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        FencedException(String message) {
            super(message);
        }
    }

    private final String city;
    private final CityRegionMap regions;
    private final Map<String, List<Write>> logByRegion = new TreeMap<>();
    private final Map<String, Map<String, String>> tripsByRegion = new TreeMap<>();

    /**
     * @param city    the city
     * @param regions the placement map
     */
    public ReplicatedTripStore(String city, CityRegionMap regions) {
        this.city = city;
        this.regions = regions;
        CityRegionMap.Placement p = regions.placement(city);
        for (String r : List.of(p.home(), p.standby())) {
            logByRegion.put(r, new ArrayList<>());
            tripsByRegion.put(r, new TreeMap<>());
        }
    }

    /**
     * A write in a region, by a writer that believes in {@code epoch}.
     *
     * @param region the region taking the write
     * @param epoch  the writer's epoch
     * @param tripId the trip
     * @param status its new state
     * @return the write
     * @throws FencedException if the region is not the home or the epoch is old
     */
    public synchronized Write write(String region, long epoch, String tripId, String status) {
        CityRegionMap.Placement p = regions.placement(city);
        if (!p.home().equals(region) || epoch != p.epoch()) {
            throw new FencedException(region + " with epoch " + epoch + " may not write " + city
                    + " (home " + p.home() + ", epoch " + p.epoch() + ")");
        }
        List<Write> log = logByRegion.get(region);
        Write w = new Write(log.size() + 1L, epoch, tripId, status);
        log.add(w);
        tripsByRegion.get(region).put(tripId, status);
        return w;
    }

    /**
     * Ships up to {@code max} writes from the home region's log to the standby.
     *
     * @param max writes to ship
     * @return writes shipped
     */
    public synchronized int replicate(int max) {
        CityRegionMap.Placement p = regions.placement(city);
        List<Write> from = logByRegion.get(p.home());
        List<Write> to = logByRegion.get(p.standby());
        int n = 0;
        while (n < max && to.size() < from.size()) {
            Write w = from.get(to.size());
            to.add(w);
            tripsByRegion.get(p.standby()).put(w.tripId(), w.status());
            n++;
        }
        return n;
    }

    /**
     * Fails the city over to its standby.
     *
     * @return the writes the standby never received (to reconcile from the phones)
     */
    public synchronized List<Write> failover() {
        CityRegionMap.Placement before = regions.placement(city);
        List<Write> home = logByRegion.get(before.home());
        List<Write> standby = logByRegion.get(before.standby());
        List<Write> lost = List.copyOf(home.subList(standby.size(), home.size()));
        regions.failover(city);
        // The new home's log continues from what it has; the old home's tail is abandoned.
        logByRegion.put(before.home(), new ArrayList<>(standby));
        tripsByRegion.put(before.home(), new TreeMap<>(tripsByRegion.get(before.standby())));
        return lost;
    }

    /**
     * @param region a region
     * @return that region's view of the trips, sorted
     */
    public synchronized Map<String, String> trips(String region) {
        return new TreeMap<>(tripsByRegion.get(region));
    }

    /**
     * @param region a region
     * @return writes in its log
     */
    public synchronized int logSize(String region) {
        return logByRegion.get(region).size();
    }

    /** @return writes the standby has not received yet */
    public synchronized int replicationLag() {
        CityRegionMap.Placement p = regions.placement(city);
        return logByRegion.get(p.home()).size() - logByRegion.get(p.standby()).size();
    }
}
