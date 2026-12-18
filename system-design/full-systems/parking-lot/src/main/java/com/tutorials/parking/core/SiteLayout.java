package com.tutorials.parking.core;

import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotType;
import java.util.Arrays;

/**
 * The static description of one garage (a site): where it is, how many floors, and how many
 * spots of each type on each floor. In the data model this is the {@code sites} and
 * {@code floors} tables plus the rows of {@code spots}.
 *
 * @param id               site id, also the partition key, e.g. {@code s1}
 * @param name             display name
 * @param location         map position
 * @param counts           {@code counts[floor][type.ordinal()]}
 * @param entryGates       number of entry lanes
 * @param exitGates        number of exit lanes
 * @param utcOffsetMinutes local time offset used by night pricing
 * @author Animesh Kumar Dubey
 */
public record SiteLayout(String id, String name, GeoPoint location, int[][] counts, int entryGates, int exitGates,
                         int utcOffsetMinutes) {

    /** Metres of ramp between two floors. */
    public static final int RAMP_M = 60;

    /** Validates. */
    public SiteLayout {
        if (id == null || !id.matches("[a-z0-9-]{1,32}")) {
            throw new IllegalArgumentException("site id must be 1 to 32 of a-z, 0-9 and dashes");
        }
        if (counts.length == 0) {
            throw new IllegalArgumentException("a site needs at least one floor");
        }
        for (int[] f : counts) {
            if (f.length != SpotType.values().length) {
                throw new IllegalArgumentException("one count per spot type per floor");
            }
        }
        counts = Arrays.stream(counts).map(int[]::clone).toArray(int[][]::new);
    }

    /**
     * A site with the same mix on every floor.
     *
     * @param id       id
     * @param name     name
     * @param location position
     * @param floors   floors
     * @param perFloor counts per type (motorcycle, compact, large, ev, accessible)
     * @return the layout with 2 entry lanes and 1 exit lane
     */
    public static SiteLayout uniform(String id, String name, GeoPoint location, int floors, int... perFloor) {
        int[][] c = new int[floors][];
        for (int f = 0; f < floors; f++) {
            c[f] = perFloor.clone();
        }
        return new SiteLayout(id, name, location, c, 2, 1, 0);
    }

    /**
     * @param entry entry lanes
     * @param exit  exit lanes
     * @return the same layout with another number of lanes
     */
    public SiteLayout withGates(int entry, int exit) {
        return new SiteLayout(id, name, location, counts, entry, exit, utcOffsetMinutes);
    }

    /** @return number of floors */
    public int floors() {
        return counts.length;
    }

    /** @return total spots */
    public int capacity() {
        int n = 0;
        for (int[] f : counts) {
            for (int c : f) {
                n += c;
            }
        }
        return n;
    }

    /**
     * @param t spot type
     * @return spots of that type on all floors
     */
    public int capacity(SpotType t) {
        int n = 0;
        for (int[] f : counts) {
            n += f[t.ordinal()];
        }
        return n;
    }

    /**
     * The standard floor used in the examples: 8 motorcycle, 60 compact, 10 large, 8 EV and
     * 4 accessible bays (90 spots).
     *
     * @return counts per type
     */
    public static int[] standardFloor() {
        return new int[] {8, 60, 10, 8, 4};
    }

    /**
     * Two layouts are equal if their fields are; records compare arrays by reference.
     *
     * @param o other
     * @return equality
     */
    @Override
    public boolean equals(Object o) {
        return o instanceof SiteLayout s && s.id.equals(id) && s.name.equals(name) && s.location.equals(location)
                && Arrays.deepEquals(s.counts, counts) && s.entryGates == entryGates && s.exitGates == exitGates
                && s.utcOffsetMinutes == utcOffsetMinutes;
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return "SiteLayout[" + id + ", " + floors() + " floors, " + capacity() + " spots]";
    }
}
