package com.tutorials.parking.alloc;

import com.tutorials.parking.core.Garage;
import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.model.Vehicle;
import java.util.ArrayList;
import java.util.List;

/**
 * Decorator over another strategy: an electric car whose driver asked to charge tries the EV
 * bays first (after an accessible bay, if it has a permit); everybody else is unchanged, so
 * EV bays stay the last resort for electric cars that do not charge and are never offered to
 * other vehicles at all (the fit rules).
 *
 * @author Animesh Kumar Dubey
 */
public final class EvFirstStrategy implements AllocationStrategy {

    private final AllocationStrategy inner;

    /**
     * @param inner the strategy that orders spots within a type
     */
    public EvFirstStrategy(AllocationStrategy inner) {
        this.inner = inner;
    }

    @Override
    public String name() {
        return "ev-first(" + inner.name() + ")";
    }

    @Override
    public List<SpotType> typeOrder(Vehicle v) {
        List<SpotType> base = new ArrayList<>(inner.typeOrder(v));
        if (v.wantsCharging() && base.remove(SpotType.EV)) {
            base.add(base.contains(SpotType.ACCESSIBLE) ? 1 : 0, SpotType.EV);
        }
        return base;
    }

    @Override
    public List<Integer> candidatesOfType(Garage g, SpotType t, int limit, long salt) {
        return inner.candidatesOfType(g, t, limit, salt);
    }
}
