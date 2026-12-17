package com.tutorials.ridesharing.region;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.TreeMap;

/**
 * Which region serves which city, with an epoch per city that fences the old region.
 *
 * <p>A ride never crosses cities, and riders and drivers of one city are close to one
 * region, so the natural unit of placement is the city: all of a city's dispatch, location
 * and trip state live in its <b>home region</b>, and a <b>standby region</b> holds an
 * asynchronously replicated copy of the trips. The map itself is small and strongly
 * consistent (a few hundred rows in a consensus store such as etcd, ZooKeeper or Spanner).
 *
 * <p>A failover moves a city to its standby and increments the city's <b>epoch</b>. Every
 * write a region makes for a city carries the epoch it believes in, and the trip store
 * refuses a write with an older epoch, so a home region that was only cut off (not dead)
 * and comes back cannot keep accepting trips for a city it no longer owns (split brain).
 *
 * @author Animesh Kumar Dubey
 */
public final class CityRegionMap {

    /**
     * Where a city lives.
     *
     * @param city    the city
     * @param home    the region serving it
     * @param standby the region with the replica
     * @param epoch   incremented by every failover
     */
    public record Placement(String city, String home, String standby, long epoch) {
    }

    private final Map<String, Placement> cities = new TreeMap<>();

    /**
     * Places a city.
     *
     * @param city    the city
     * @param home    its home region
     * @param standby its standby region
     */
    public synchronized void place(String city, String home, String standby) {
        if (home.equals(standby)) {
            throw new IllegalArgumentException("home and standby must differ");
        }
        cities.put(city, new Placement(city, home, standby, 1));
    }

    /**
     * @param city the city
     * @return its placement
     */
    public synchronized Placement placement(String city) {
        Placement p = cities.get(city);
        if (p == null) {
            throw new NoSuchElementException("no city " + city);
        }
        return p;
    }

    /**
     * Moves a city to its standby (the home region failed its health checks).
     *
     * @param city the city
     * @return the new placement (home and standby swapped, epoch + 1)
     */
    public synchronized Placement failover(String city) {
        Placement p = placement(city);
        Placement next = new Placement(city, p.standby(), p.home(), p.epoch() + 1);
        cities.put(city, next);
        return next;
    }

    /**
     * @param region a region
     * @return the cities whose home it is, sorted
     */
    public synchronized java.util.List<String> citiesIn(String region) {
        return cities.values().stream().filter(p -> p.home().equals(region)).map(Placement::city).toList();
    }
}
