package com.tutorials.parking.alloc;

import com.tutorials.parking.core.Garage;
import com.tutorials.parking.model.SpotType;
import java.util.ArrayList;
import java.util.List;

/**
 * Fill floor 0 completely, then floor 1, and so on (nearest first within a floor). Operators
 * use it to keep upper floors closed, unlit and unpatrolled until they are needed; it also
 * concentrates every gate on one floor, and so on one floor lock.
 *
 * @author Animesh Kumar Dubey
 */
public final class FillFloorStrategy implements AllocationStrategy {

    @Override
    public String name() {
        return "fill-floor";
    }

    @Override
    public List<Integer> candidatesOfType(Garage g, SpotType t, int limit, long salt) {
        List<Integer> out = new ArrayList<>();
        for (int f = 0; f < g.layout().floors() && out.size() < limit; f++) {
            AllocationStrategy.freeOnFloor(g, f, t, limit, out);
        }
        return out;
    }
}
