package com.tutorials.parking.alloc;

import com.tutorials.parking.core.Garage;
import com.tutorials.parking.model.SpotType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The spot with the shortest drive from the entrance, ramps included: the far end of floor 0
 * loses to the near end of floor 1 once the aisle is longer than the ramp. Drivers like it;
 * concurrent gates hate it, because every gate wants the same next spot (see the contention
 * table in the concurrency example).
 *
 * @author Animesh Kumar Dubey
 */
public final class NearestEntranceStrategy implements AllocationStrategy {

    @Override
    public String name() {
        return "nearest";
    }

    @Override
    public List<Integer> candidatesOfType(Garage g, SpotType t, int limit, long salt) {
        List<Integer> all = new ArrayList<>();
        for (int f = 0; f < g.layout().floors(); f++) {
            // the nearest few of every floor: the far end of floor 0 may lose to floor 1
            List<Integer> floor = new ArrayList<>();
            AllocationStrategy.freeOnFloor(g, f, t, limit, floor);
            all.addAll(floor);
        }
        all.sort(Comparator.comparingInt((Integer i) -> g.info(i).distanceM()).thenComparingInt(i -> i));
        return all.size() > limit ? new ArrayList<>(all.subList(0, limit)) : all;
    }
}
