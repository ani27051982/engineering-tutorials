package com.tutorials.parking.alloc;

import com.tutorials.parking.core.Garage;
import com.tutorials.parking.model.SpotType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Spread cars over floors: the floor with the most free spots of the type first, and within
 * it a spot picked by the request's salt among the first eight free ones. Two gates asking at
 * the same moment usually get different floors and different spots, so they rarely collide on
 * a compare-and-set or wait for the same floor lock; ramps and lifts share the load too. The
 * price is a slightly longer walk.
 *
 * @author Animesh Kumar Dubey
 */
public final class SpreadLoadStrategy implements AllocationStrategy {

    /** How many of the nearest free spots on a floor the salt chooses among. */
    static final int WINDOW = 8;

    @Override
    public String name() {
        return "spread";
    }

    @Override
    public List<Integer> candidatesOfType(Garage g, SpotType t, int limit, long salt) {
        List<Integer> floors = new ArrayList<>();
        for (int f = 0; f < g.layout().floors(); f++) {
            if (g.free(f, t) > 0) {
                floors.add(f);
            }
        }
        // most free first, counted in buckets of WINDOW spots so that floors within a few spots
        // of each other count as equal; the salt rotates equal floors so that requests arriving
        // together go to different floors (and to different floor locks)
        int rot = (int) Math.floorMod(salt, Math.max(1, floors.size()));
        floors.sort(Comparator.comparingInt((Integer f) -> -(g.free(f, t) / WINDOW))
                .thenComparingInt(f -> Math.floorMod(f - rot, Math.max(1, g.layout().floors()))));
        List<Integer> out = new ArrayList<>();
        for (int f : floors) {
            List<Integer> near = new ArrayList<>();
            AllocationStrategy.freeOnFloor(g, f, t, WINDOW, near);
            int start = near.isEmpty() ? 0 : (int) Math.floorMod(salt >>> 3, near.size());
            for (int k = 0; k < near.size() && out.size() < limit; k++) {
                out.add(near.get((start + k) % near.size()));
            }
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }
}
