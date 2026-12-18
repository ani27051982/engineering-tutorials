package com.tutorials.parking.alloc;

import com.tutorials.parking.core.FitRules;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.model.Vehicle;
import java.util.ArrayList;
import java.util.List;

/**
 * Strategy pattern: which free spot a vehicle should get. The strategy only proposes
 * candidates from a read of the current state; the {@link Allocator} decides how to claim one
 * safely. Keeping the two apart means a new policy (fill the shaded floor first, keep the top
 * floor closed at night) never touches the concurrency code.
 *
 * <p>Candidates are tried type by type in {@link #typeOrder(Vehicle)} order, so a car takes a
 * compact bay on floor 3 before a large bay on floor 0. Within a type the strategy decides.
 *
 * @author Animesh Kumar Dubey
 */
public interface AllocationStrategy {

    /** @return short name used in tables and JSON */
    String name();

    /**
     * Free spots of one type in preference order.
     *
     * @param g     the garage
     * @param t     spot type
     * @param limit at most this many
     * @param salt  per-request value (spreads concurrent requests across candidates)
     * @return spot indices
     */
    List<Integer> candidatesOfType(Garage g, SpotType t, int limit, long salt);

    /**
     * @param v vehicle
     * @return the spot types to try, in order
     */
    default List<SpotType> typeOrder(Vehicle v) {
        return FitRules.preference(v);
    }

    /**
     * Free spots the vehicle may use, in preference order.
     *
     * @param g     garage
     * @param v     vehicle
     * @param limit at most this many
     * @param salt  per-request value
     * @return spot indices
     */
    default List<Integer> candidates(Garage g, Vehicle v, int limit, long salt) {
        List<Integer> out = new ArrayList<>();
        for (SpotType t : typeOrder(v)) {
            if (out.size() >= limit) {
                break;
            }
            out.addAll(candidatesOfType(g, t, limit - out.size(), salt));
        }
        return out;
    }

    /**
     * Free spots the vehicle may use on one floor, nearest first, type by type (used by the
     * per-floor lock allocator once it holds that floor's lock).
     *
     * @param g     garage
     * @param v     vehicle
     * @param floor floor
     * @param limit at most this many
     * @return spot indices
     */
    default List<Integer> candidatesOnFloor(Garage g, Vehicle v, int floor, int limit) {
        List<Integer> out = new ArrayList<>();
        for (SpotType t : typeOrder(v)) {
            for (int i : g.spotsOn(floor, t)) {
                if (out.size() >= limit) {
                    return out;
                }
                if (g.slot(i).state() == SpotState.FREE) {
                    out.add(i);
                }
            }
        }
        return out;
    }

    /**
     * Floors in the order this strategy would try them for a vehicle (per-floor lock
     * allocator).
     *
     * @param g    garage
     * @param v    vehicle
     * @param salt per-request value
     * @return floor numbers, every floor exactly once
     */
    default List<Integer> floorOrder(Garage g, Vehicle v, long salt) {
        List<Integer> out = new ArrayList<>();
        for (int i : candidates(g, v, 8, salt)) {
            int f = g.info(i).floor();
            if (!out.contains(f)) {
                out.add(f);
            }
        }
        for (int f = 0; f < g.layout().floors(); f++) {
            if (!out.contains(f)) {
                out.add(f);
            }
        }
        return out;
    }

    /**
     * Free spots of a type on one floor, nearest first.
     *
     * @param g     garage
     * @param floor floor
     * @param t     type
     * @param limit at most this many
     * @param out   where to add them
     */
    static void freeOnFloor(Garage g, int floor, SpotType t, int limit, List<Integer> out) {
        for (int i : g.spotsOn(floor, t)) {
            if (out.size() >= limit) {
                return;
            }
            if (g.slot(i).state() == SpotState.FREE) {
                out.add(i);
            }
        }
    }

    /**
     * The same strategy without some spot types: used at entry while bookings due soon need
     * the last free bays of a type (protected capacity).
     *
     * @param base     strategy
     * @param excluded types a walk-in may not take now
     * @return the restricted strategy
     */
    static AllocationStrategy excluding(AllocationStrategy base, java.util.Set<SpotType> excluded) {
        return new AllocationStrategy() {
            @Override
            public String name() {
                return base.name();
            }

            @Override
            public List<Integer> candidatesOfType(Garage g, SpotType t, int limit, long salt) {
                return excluded.contains(t) ? List.of() : base.candidatesOfType(g, t, limit, salt);
            }

            @Override
            public List<SpotType> typeOrder(Vehicle v) {
                List<SpotType> out = new ArrayList<>(base.typeOrder(v));
                out.removeAll(excluded);
                return out;
            }
        };
    }

    /**
     * The four strategies of the lesson, by name.
     *
     * @param name {@code nearest}, {@code fill-floor}, {@code ev-first} or {@code spread}
     * @return the strategy
     */
    static AllocationStrategy named(String name) {
        return switch (name) {
            case "nearest" -> new NearestEntranceStrategy();
            case "fill-floor" -> new FillFloorStrategy();
            case "ev-first" -> new EvFirstStrategy(new NearestEntranceStrategy());
            case "spread" -> new SpreadLoadStrategy();
            default -> throw new IllegalArgumentException("unknown strategy " + name
                    + " (nearest, fill-floor, ev-first, spread)");
        };
    }
}
