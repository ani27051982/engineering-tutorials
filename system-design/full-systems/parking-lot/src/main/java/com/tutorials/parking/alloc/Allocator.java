package com.tutorials.parking.alloc;

import com.tutorials.parking.core.Garage;
import com.tutorials.parking.model.SpotSlot;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.Vehicle;
import java.util.ArrayList;
import java.util.List;

/**
 * Claims a spot for a vehicle. Implementations differ only in how they make "find a free spot
 * and take it" safe when many gates do it at once:
 *
 * <ul>
 *   <li>{@link NaiveAllocator}: read, then write. Two gates that read before either writes
 *       both get the same spot.</li>
 *   <li>{@link FloorLockAllocator}: hold the floor's lock while reading and writing.</li>
 *   <li>{@link CasAllocator}: read, then compare-and-set on the spot's version; on a lost race
 *       try the next candidate.</li>
 * </ul>
 * The read ({@link #plan}) and the write ({@code commit}) are separate methods so that the
 * virtual-clock simulation can put a network or database round trip between them, which is
 * exactly where the race lives.
 *
 * @author Animesh Kumar Dubey
 */
public interface Allocator {

    /** @return short name for tables */
    String name();

    /** @return the strategy that proposes candidates */
    AllocationStrategy strategy();

    /**
     * Claims a spot now.
     *
     * @param g      garage
     * @param v      vehicle
     * @param holder ticket or reservation id that will hold the spot
     * @param target {@link SpotState#OCCUPIED} for a ticket, {@link SpotState#HELD} for a
     *               reservation or lease
     * @return the result
     */
    Allocation allocate(Garage g, Vehicle v, String holder, SpotState target);

    /**
     * Whether releases must be conditional (only the holder may free a spot). Only the naive
     * design frees spots unconditionally.
     *
     * @return true for the safe designs
     */
    default boolean conditionalRelease() {
        return true;
    }

    /**
     * A spot seen free at read time.
     *
     * @param spot spot index
     * @param seen the slot value read
     */
    record Observed(int spot, SpotSlot seen) {
    }

    /**
     * The read phase: free candidates and the exact values seen.
     *
     * @param g     garage
     * @param v     vehicle
     * @param limit candidates wanted
     * @param salt  per-request value
     * @return candidates, empty when the site has nothing that fits
     */
    default List<Observed> plan(Garage g, Vehicle v, int limit, long salt) {
        List<Observed> out = new ArrayList<>();
        for (int i : strategy().candidates(g, v, limit, salt)) {
            SpotSlot s = g.slot(i);
            if (s.state() == SpotState.FREE) {
                out.add(new Observed(i, s));
            }
        }
        return out;
    }

    /**
     * @param holder ticket or reservation id
     * @return a stable salt for the strategy
     */
    static long salt(String holder) {
        long h = 1125899906842597L;
        for (int i = 0; i < holder.length(); i++) {
            h = 31 * h + holder.charAt(i);
        }
        return h ^ (h >>> 29);
    }

    /**
     * Builds an allocator by name.
     *
     * @param mode     {@code naive}, {@code floor-lock} or {@code cas}
     * @param strategy the strategy
     * @return the allocator
     */
    static Allocator named(String mode, AllocationStrategy strategy) {
        return switch (mode) {
            case "naive" -> new NaiveAllocator(strategy);
            case "floor-lock" -> new FloorLockAllocator(strategy);
            case "cas" -> new CasAllocator(strategy);
            default -> throw new IllegalArgumentException("unknown allocator " + mode + " (naive, floor-lock, cas)");
        };
    }
}
